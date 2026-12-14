package nous.history;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import nous.Dirs;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Append-only local store of device readings: one JSON line per sample in
 * {@code history/<device-id>.jsonl}, in the app's data directory (see {@link Dirs}).
 *
 * <p>Tuya keeps device event logs for a short window, so monthly statistics are
 * accumulated on this machine: every status poll appends a sample, and the event log is
 * imported when a panel is opened to fill the recent gap.
 */
public final class EnergyStore {

    private static final Path DIR = Dirs.history();
    private static final ObjectMapper MAPPER = new ObjectMapper();
    /** At most one stored sample per minute, unless the energy counter moved. */
    private static final long MIN_GAP_MS = 60_000L;

    private final Path file;
    private final Map<Long, Sample> byTs = new LinkedHashMap<>();
    private Double lastEnergy;
    private long lastWrittenTs;

    public EnergyStore(String deviceId) {
        file = DIR.resolve(deviceId + ".jsonl");
        for (Sample sample : read(file)) {
            byTs.put(sample.ts(), sample);
        }
        if (!byTs.isEmpty()) {
            lastWrittenTs = Collections.max(byTs.keySet());
        }
    }

    /** All stored samples, oldest first. */
    public List<Sample> samples() {
        List<Sample> list = new ArrayList<>(byTs.values());
        list.sort((a, b) -> Long.compare(a.ts(), b.ts()));
        return list;
    }

    /** Records one status response. Called on every cloud status poll. */
    public synchronized void record(JsonNode status, long ts) {
        Double energy = num(status, "add_ele");
        Double power = num(status, "cur_power");
        Double voltage = num(status, "cur_voltage");
        Double current = num(status, "cur_current");
        if (energy == null && power == null) {
            return;
        }
        boolean energyMoved = energy != null && !energy.equals(lastEnergy);
        if (!energyMoved && ts - lastWrittenTs < MIN_GAP_MS) {
            return;
        }
        Sample sample = new Sample(ts, energy, power, voltage, current);
        byTs.put(ts, sample);
        lastWrittenTs = ts;
        if (energy != null) {
            lastEnergy = energy;
        }
        write(sample);
    }

    /** Merges readings imported from the Tuya event log; returns how many were new. */
    public synchronized int merge(List<Sample> incoming) {
        int added = 0;
        for (Sample sample : incoming) {
            Sample existing = byTs.get(sample.ts());
            if (existing == null) {
                byTs.put(sample.ts(), sample);
                added++;
            } else {
                byTs.put(sample.ts(), new Sample(sample.ts(),
                        sample.energy() != null ? sample.energy() : existing.energy(),
                        sample.power() != null ? sample.power() : existing.power(),
                        sample.voltage() != null ? sample.voltage() : existing.voltage(),
                        sample.current() != null ? sample.current() : existing.current()));
            }
        }
        if (added > 0) {
            persist();
        }
        return added;
    }

    private void write(Sample sample) {
        try {
            Files.createDirectories(DIR);
            Files.writeString(file, toJson(sample) + System.lineSeparator(), StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ignored) {
            // sampling is not critical: the in-memory copy stays usable
        }
    }

    private void persist() {
        try {
            Files.createDirectories(DIR);
            StringBuilder sb = new StringBuilder();
            for (Sample sample : samples()) {
                sb.append(toJson(sample)).append(System.lineSeparator());
            }
            Files.writeString(file, sb.toString(), StandardCharsets.UTF_8);
        } catch (IOException ignored) {
            // keep working from memory
        }
    }

    private static String toJson(Sample sample) {
        var node = MAPPER.createObjectNode();
        node.put("ts", sample.ts());
        if (sample.energy() != null) {
            node.put("add_ele", sample.energy());
        }
        if (sample.power() != null) {
            node.put("cur_power", sample.power());
        }
        if (sample.voltage() != null) {
            node.put("cur_voltage", sample.voltage());
        }
        if (sample.current() != null) {
            node.put("cur_current", sample.current());
        }
        return node.toString();
    }

    private static List<Sample> read(Path file) {
        if (!Files.isRegularFile(file)) {
            return List.of();
        }
        List<Sample> out = new ArrayList<>();
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                if (line.isBlank()) {
                    continue;
                }
                try {
                    JsonNode node = MAPPER.readTree(line);
                    out.add(new Sample(node.path("ts").asLong(0),
                            value(node, "add_ele"), value(node, "cur_power"),
                            value(node, "cur_voltage"), value(node, "cur_current")));
                } catch (Exception ignored) {
                    // skip a damaged line
                }
            }
        } catch (IOException ignored) {
            // unreadable file, start empty
        }
        out.removeIf(sample -> sample.ts() <= 0);
        return out;
    }

    private static Double value(JsonNode node, String code) {
        JsonNode value = node.path(code);
        return value.isNumber() ? value.asDouble() : null;
    }

    private static Double num(JsonNode status, String code) {
        for (JsonNode item : status) {
            if (code.equals(item.path("code").asText(""))) {
                JsonNode value = item.path("value");
                if (value.isNumber()) {
                    return value.asDouble();
                }
                if (value.isTextual()) {
                    try {
                        return Double.parseDouble(value.asText().trim());
                    } catch (NumberFormatException e) {
                        return null;
                    }
                }
                return null;
            }
        }
        return null;
    }
}
