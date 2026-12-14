package nous.ui;

import com.fasterxml.jackson.databind.JsonNode;
import nous.history.EnergyStore;
import nous.history.Sample;
import nous.history.UsageBuckets;
import nous.tuya.DeviceStatistics;
import nous.tuya.TuyaClient;
import nous.tuya.TuyaException;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Consumption history for a device with power telemetry.
 *
 * <p>The bars come from three sources, in order of trust:
 * <ul>
 *   <li>Tuya's own aggregation for the device, read from the Device Data Statistics service
 *       that the Smart Life app uses: 12 months, 30 days, the last 24 hours. Tuya answers
 *       two years of daily values, so this is the real history, not an estimate;</li>
 *   <li>the power integral over locally stored samples, which fills every bucket while the
 *       app runs and is the only source for periods Tuya does not cover;</li>
 *   <li>the device's cumulative counter {@code add_ele}. On the A8 socket it is sparse
 *       and clearly undercounts: 76 Wh across a day in which power averaged ~300 W.</li>
 * </ul>
 * The tooltip and the summary line show all three, so an estimate is never mistaken for
 * a measured number.
 */
public final class HistoryPanel extends JPanel {

    private final TuyaClient client;
    private final String deviceId;
    private final EnergyStore store;
    private final Map<String, JsonNode> valuesByCode;
    private final Consumer<String> log;
    private final int energyScale;
    private final int powerScale;
    private final DeviceStatistics stats;

    private final UsageChart chart = new UsageChart();
    private final JLabel summary = new JLabel(" ");
    private final JLabel live = new JLabel(" ");
    private UsageBuckets.Period period = UsageBuckets.Period.DAYS_30;
    private boolean backfillStarted;

    /** Tuya's aggregated values, kept as raw points so any period can label them. */
    private List<DeviceStatistics.Point> officialMonths = List.of();
    private List<DeviceStatistics.Point> officialDays = List.of();
    private List<DeviceStatistics.Point> officialHours = List.of();
    private String officialNote = "статистика Tuya: запрос…";
    private double lifetimeKwh;
    private boolean officialStarted;

    public HistoryPanel(TuyaClient client, String deviceId, EnergyStore store,
                        Map<String, JsonNode> valuesByCode, Consumer<String> log) {
        this.client = client;
        this.deviceId = deviceId;
        this.store = store;
        this.valuesByCode = valuesByCode;
        this.log = log;
        this.energyScale = scale("add_ele");
        this.powerScale = scale("cur_power");
        this.stats = new DeviceStatistics(client, deviceId, "add_ele");

        setLayout(new BorderLayout(0, 8));
        setBorder(new EmptyBorder(12, 16, 12, 16));

        add(periodBar(), BorderLayout.NORTH);
        add(chart, BorderLayout.CENTER);

        JPanel south = new JPanel();
        south.setLayout(new BoxLayout(south, BoxLayout.Y_AXIS));
        summary.setFont(summary.getFont().deriveFont(Font.BOLD, 13f));
        live.setFont(live.getFont().deriveFont(Font.PLAIN, 12f));
        live.setForeground(new Color(0x666666));
        south.add(summary);
        south.add(Box.createVerticalStrut(4));
        south.add(live);
        add(south, BorderLayout.SOUTH);

        refresh();
        startBackfill();
        startOfficial();
    }

    /** Recomputes the chart. Called after every status poll, a log import and an API read. */
    public void refresh() {
        List<Sample> samples = store.samples();
        List<UsageBuckets.Bucket> buckets =
                UsageBuckets.applyOfficial(UsageBuckets.build(period, samples, energyScale, powerScale),
                        officialLabels(period));
        chart.setBuckets(buckets, period);

        double counter = 0;
        double estimate = 0;
        double official = 0;
        double shown = 0;
        UsageBuckets.Bucket peak = null;
        for (UsageBuckets.Bucket bucket : buckets) {
            counter += bucket.kwh();
            estimate += bucket.estKwh();
            official += bucket.officialKwh();
            shown += bucket.shown();
            if (peak == null || bucket.shown() > peak.shown()) {
                peak = bucket;
            }
        }

        StringBuilder text = new StringBuilder("За период: ")
                .append(UsageBuckets.formatKwh(shown))
                .append(" · статистика Tuya: ").append(UsageBuckets.formatKwh(official))
                .append(" · интеграл мощности: ").append(UsageBuckets.formatKwh(estimate))
                .append(" · по счётчику: ").append(UsageBuckets.formatKwh(counter))
                .append(" · в среднем ").append(period.perBucket()).append(": ")
                .append(UsageBuckets.formatKwh(shown / period.count()));
        if (peak != null && peak.shown() > 0) {
            text.append(" · максимум (").append(peak.label()).append("): ")
                    .append(UsageBuckets.formatKwh(peak.shown()));
        }
        List<Sample> energy = samples.stream().filter(sample -> sample.energy() != null).toList();
        if (!energy.isEmpty()) {
            String since = DateTimeFormatter.ofPattern("dd.MM.yyyy")
                    .format(Instant.ofEpochMilli(energy.get(0).ts()).atZone(ZoneId.systemDefault()));
            text.append(" · локальные данные с ").append(since);
        }
        text.append(" · точек: ").append(samples.size());
        summary.setText(text.toString());

        Sample last = newestReading(samples);
        if (last == null) {
            live.setText(officialNote + "   ·   Пока нет накопленных данных. Приложение записывает "
                    + "измерения, пока окно открыто и устройство выбрано в списке.");
        } else {
            live.setText(officialNote + "   ·   Сейчас: " + reading("cur_power", last.power())
                    + "   ·   " + reading("cur_voltage", last.voltage())
                    + "   ·   " + reading("cur_current", last.current())
                    + "   ·   счётчик: " + reading("add_ele", last.energy()));
        }
        chart.repaint();
    }

    /** Tuya's aggregated values for the current period, keyed by the axis label. */
    private Map<String, Double> officialLabels(UsageBuckets.Period period) {
        List<DeviceStatistics.Point> points = switch (period) {
            case MONTHS_12 -> officialMonths;
            case DAYS_30 -> officialDays;
            case HOURS_24 -> officialHours;
        };
        Map<String, Double> byLabel = new LinkedHashMap<>();
        for (DeviceStatistics.Point point : points) {
            String label = UsageBuckets.labelFor(period, point.time());
            if (label != null) {
                byLabel.put(label, point.kwh());
            }
        }
        return byLabel;
    }

    // ---------------------------------------------------------------- Tuya statistics

    /**
     * Reads the official aggregation once per open: 12 months, 30 days, the last 24 hours.
     * These are the sums Tuya keeps for the device's energy counter, so they are the same
     * numbers the Smart Life app shows, and they reach back further than the local database.
     */
    private void startOfficial() {
        if (officialStarted) {
            return;
        }
        officialStarted = true;
        new SwingWorker<Void, Void>() {
            @Override
            protected Void doInBackground() {
                try {
                    officialMonths = stats.monthsFromDays(12);
                    officialDays = stats.days(30);
                    officialHours = stats.hours(2);
                    lifetimeKwh = stats.total();
                    officialNote = "статистика Tuya: " + officialMonths.size() + " мес., "
                            + officialDays.size() + " дн., " + officialHours.size() + " ч."
                            + " · всего счётчика: " + UsageBuckets.formatKwh(lifetimeKwh);
                } catch (TuyaException e) {
                    officialNote = "статистика Tuya недоступна: " + e;
                }
                return null;
            }

            @Override
            protected void done() {
                refresh();
            }
        }.execute();
    }

    private int scale(String code) {
        JsonNode values = valuesByCode.get(code);
        return values == null ? 0 : values.path("scale").asInt(0);
    }

    /** A raw device value turned into its real unit using the device's own scale. */
    private String reading(String code, Double raw) {
        if (raw == null) {
            return "—";
        }
        JsonNode values = valuesByCode.get(code);
        int scale = scale(code);
        String unit = values == null ? "" : values.path("unit").asText("");
        double shown = raw / Math.pow(10, scale);
        String number = scale > 0
                ? String.format("%." + Math.min(scale, 3) + "f", shown)
                : String.valueOf((long) shown);
        return number + (unit.isBlank() ? "" : " " + unit);
    }

    private static Sample newestReading(List<Sample> samples) {
        for (int i = samples.size() - 1; i >= 0; i--) {
            Sample sample = samples.get(i);
            if (sample.power() != null || sample.energy() != null) {
                return sample;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------- backfill

    /** Imports the recent Tuya event log so the chart is not empty on the first open. */
    private void startBackfill() {
        if (backfillStarted) {
            return;
        }
        backfillStarted = true;
        new SwingWorker<Integer, Void>() {
            String error;

            @Override
            protected Integer doInBackground() {
                try {
                    long end = System.currentTimeMillis();
                    List<JsonNode> events =
                            client.logEvents(deviceId, end - 7L * 24 * 3600 * 1000, end, 10);
                    return store.merge(fromLog(events));
                } catch (TuyaException e) {
                    error = e.toString();
                    return 0;
                }
            }

            @Override
            protected void done() {
                if (error != null) {
                    log.accept("История: события недоступны: " + error);
                }
                refresh();
            }
        }.execute();
    }

    /** Turns log events (one DP per row) into per-timestamp samples. */
    private static List<Sample> fromLog(List<JsonNode> events) {
        Map<Long, Sample> byTs = new LinkedHashMap<>();
        for (JsonNode event : events) {
            long ts = event.path("event_time").asLong(0);
            String code = event.path("code").asText("");
            String text = event.path("value").asText("");
            if (ts <= 0) {
                continue;
            }
            double value;
            try {
                value = Double.parseDouble(text.trim());
            } catch (NumberFormatException e) {
                continue;
            }
            Sample old = byTs.get(ts);
            Double energy = code.equals("add_ele") ? value : (old == null ? null : old.energy());
            Double power = code.equals("cur_power") ? value : (old == null ? null : old.power());
            Double voltage = code.equals("cur_voltage") ? value : (old == null ? null : old.voltage());
            Double current = code.equals("cur_current") ? value : (old == null ? null : old.current());
            if (energy == null && power == null && voltage == null && current == null) {
                continue;
            }
            byTs.put(ts, new Sample(ts, energy, power, voltage, current));
        }
        return new ArrayList<>(byTs.values());
    }

    // ---------------------------------------------------------------------- pieces

    private JPanel periodBar() {
        JPanel bar = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        ButtonGroup group = new ButtonGroup();
        for (UsageBuckets.Period option : UsageBuckets.Period.values()) {
            JRadioButton button = new JRadioButton(option.caption(), option == period);
            button.addActionListener(e -> {
                period = option;
                refresh();
            });
            group.add(button);
            bar.add(button);
        }
        JButton reload = new JButton("Обновить из Tuya");
        reload.addActionListener(e -> {
            officialStarted = false;
            startOfficial();
        });
        bar.add(Box.createHorizontalStrut(12));
        bar.add(reload);
        return bar;
    }
}
