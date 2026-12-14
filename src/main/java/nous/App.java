package nous;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import nous.history.EnergyStore;
import nous.history.Sample;
import nous.history.UsageBuckets;
import nous.tuya.DeviceStatistics;
import nous.tuya.TuyaClient;
import nous.tuya.TuyaException;
import nous.ui.MainFrame;
import nous.ui.UsageChart;

import javax.swing.*;
import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Entry point. Run with {@code check} for a headless credentials/device test. */
public final class App {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    public static void main(String[] args) {
        String mode = args.length > 0 ? args[0].toLowerCase() : "gui";
        if (mode.equals("gui")) {
            try {
                UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
            } catch (Exception ignored) {
                // default look and feel is fine
            }
            UIManager.put("Button.showMnemonics", Boolean.TRUE);
            SwingUtilities.invokeLater(() -> new MainFrame().setVisible(true));
            return;
        }

        int code;
        try {
            switch (mode) {
                case "check" -> code = check();
                case "probe" -> code = probe(args);
                case "history" -> code = history(args);
                case "render" -> code = render(args);
                case "energy" -> code = energy(args);
                case "stats" -> code = stats(args);
                case "compare" -> code = compare(args);
                case "perms" -> code = perms();
                default -> {
                    System.out.println("неизвестный режим: " + mode);
                    System.out.println("режимы: check, probe, history, render, energy, stats, compare, perms");
                    code = 2;
                }
            }
        } catch (TuyaException e) {
            System.out.println(mode + ": " + e);
            code = 1;
        }
        System.exit(code);
    }

    /** A call that can throw, used by {@link #attempt}. */
    interface ThrowingCall {
        String get() throws Exception;
    }

    /** Runs one diagnostic call on its own, so a refusal does not stop the rest of the run. */
    private static void attempt(TuyaClient client, String label, ThrowingCall call) {
        System.out.println("--> " + label);
        try {
            System.out.println("    " + call.get());
        } catch (Exception e) {
            System.out.println("    " + e);
        }
    }

    /**
     * The device the headless modes work with: the first device of the account whose
     * specification reports power telemetry ({@code cur_power}) — the same condition by
     * which the History tab appears in the window. Nothing here names a particular
     * device, so the modes run for any account. Pass a device id as the second command
     * line argument ({@code energy <device-id>}) to pick another one.
     */
    private static String device(TuyaClient client, Config config, String[] args) throws TuyaException {
        if (args.length > 1) {
            System.out.println("устройство по аргументу: " + args[1]);
            return args[1];
        }
        for (JsonNode device : client.listDevices(config.accountUid)) {
            String id = device.path("id").asText("");
            if (id.isEmpty()) {
                continue;
            }
            for (JsonNode st : client.specifications(id).path("status")) {
                if ("cur_power".equals(st.path("code").asText(""))) {
                    System.out.println("устройство: " + device.path("name").asText("?") + " [" + id + "]");
                    return id;
                }
            }
        }
        System.out.println("ни одно устройство не сообщает cur_power. Укажите устройство вторым аргументом:"
                + " java -jar nous-desktop.jar <режим> <device-id>");
        return "";
    }

    /**
     * Temporary diagnostic: sweep candidate endpoints for device history and energy
     * statistics, so the UI is built on calls that actually answer. Tuya answers
     * {@code 1108} for a path that does not exist and {@code 28841101} for a path that
     * exists but whose service is not subscribed, so this prints the real endpoint map.
     * The Power Management candidates were swept here and are known dead: every one of
     * them answers {@code 60009001} ("API not in the permission package"), so they are
     * not in the list.
     */
    private static int probe(String[] args) throws TuyaException {
        Config config = Config.load();
        if (!config.isComplete()) {
            System.out.println("config.properties не найден или пуст.");
            return 2;
        }
        TuyaClient client = new TuyaClient(config.baseUrl, config.clientId, config.clientSecret);
        String socketId = device(client, config, args);
        if (socketId.isEmpty()) {
            return 1;
        }

        long end = System.currentTimeMillis();
        java.time.LocalDate now = java.time.LocalDate.now();
        String today = day(now);
        String fromDay = day(now.minusMonths(13));
        String lastYear = String.valueOf(now.getYear() - 1);
        String week = String.format("%d%02d", now.get(java.time.temporal.WeekFields.ISO.weekBasedYear()),
                now.get(java.time.temporal.WeekFields.ISO.weekOfWeekBasedYear()));
        String uid = config.accountUid;

        String[] candidates = {
                // the real statistics source: Device Data Statistics, service "Beta APIs",
                // documented at https://developer.tuya.com/en/docs/cloud/device-data-statistic
                "/v1.0/devices/{id}/all-statistic-type",
                "/v1.0/devices/{id}/statistics/total?code=add_ele",
                "/v1.0/devices/{id}/statistics/months?code=add_ele&start_month={sy}01&end_month={sy}12",
                "/v1.0/devices/{id}/statistics/days?code=add_ele&stat_type=sum&start_day={sd}&end_day={ed}",
                "/v1.0/devices/{id}/statistics/hours?code=add_ele&stat_type=sum&start_hour={ed}00&end_hour={ed}23",
                "/v1.0/devices/{id}/statistics/quarters?code=add_ele&start_minute={ed}0000&end_minute={ed}2359",
                "/v1.0/devices/{id}/statistics/weeks?code=add_ele&start_week={sw}&end_week={sw}",
                // what the project is actually allowed to do (permission list)
                "/v2.0/cloud/iam/permission/list?lastRowKey=0&pageSize=100",
                // the home the devices live in, and the event log that seeds the chart
                "/v1.0/users/{uid}/homes?page_no=1&page_size=100",
                "/v1.0/devices/{id}/logs?end_time={end}&size=100&start_time={s7}&type=7",
        };

        for (String candidate : candidates) {
            String path = candidate
                    .replace("{id}", socketId)
                    .replace("{uid}", uid)
                    .replace("{sy}", lastYear)
                    .replace("{sw}", week)
                    .replace("{s7}", String.valueOf(end - 7L * 24 * 3600 * 1000))
                    .replace("{sd}", fromDay)
                    .replace("{ed}", today)
                    .replace("{end}", String.valueOf(end));
            System.out.println();
            System.out.println("--> " + path);
            try {
                JsonNode result = client.get(path);
                String text = result.toString();
                System.out.println("    OK " + (text.length() > 260 ? text.substring(0, 260) + "…" : text));
            } catch (TuyaException e) {
                System.out.println("    " + e);
            }
        }
        return 0;
    }

    /**
     * Prints the raw answers of the Device Data Statistics service, the endpoints the Smart
     * Life app reads for the socket's energy charts: {@code /v1.0/devices/{id}/all-statistic-type},
     * {@code statistics/total|days|weeks|months|hours|quarters}. The parameter names come from
     * Tuya's own page
     * <a href="https://developer.tuya.com/en/docs/cloud/device-data-statistic?id=Ka7g7nvnad1rm">Device
     * Data Statistics</a>, and {@link DeviceStatistics} uses the same calls, so this mode shows
     * the raw JSON the chart is built from: two years of days, a year of months, today's
     * hours and 15-minute slots.
     */
    private static int stats(String[] args) throws TuyaException {
        Config config = Config.load();
        if (!config.isComplete()) {
            System.out.println("config.properties не найден или пуст.");
            return 2;
        }
        TuyaClient client = new TuyaClient(config.baseUrl, config.clientId, config.clientSecret);
        String socketId = device(client, config, args);
        if (socketId.isEmpty()) {
            return 1;
        }

        attempt(client, "all-statistic-type", () ->
                client.get("/v1.0/devices/" + socketId + "/all-statistic-type").toString());

        // Device Data Statistics (service "Beta APIs", documented at
        // https://developer.tuya.com/en/docs/cloud/device-data-statistic?id=Ka7g7nvnad1rm):
        //   total   ?code=add_ele
        //   days    ?code=add_ele&start_day=yyyyMMdd&end_day=yyyyMMdd&stat_type=sum
        //   months  ?code=add_ele&start_month=yyyyMM&end_month=yyyyMM   (same year!)
        //   weeks   ?code=add_ele&start_week=yyyyWW&end_week=yyyyWW
        //   hours   ?code=add_ele&start_hour=yyyyMMddHH&end_hour=yyyyMMddHH (same day!)
        //   quarters?code=add_ele&start_minute=yyyyMMddHHmm&end_minute=yyyyMMddHHmm (same day!)
        LocalDate today = LocalDate.now();
        int year = today.getYear();

        attempt(client, "statistics/total", () ->
                client.get("/v1.0/devices/" + socketId + "/statistics/total?code=add_ele").toString());

        for (int y = year - 1; y <= year; y++) {
            String from = String.format("%d01", y);
            String to = String.format("%d12", y);
            attempt(client, "statistics/months " + y, () ->
                    client.get("/v1.0/devices/" + socketId
                            + "/statistics/months?code=add_ele&start_month=" + from + "&end_month=" + to).toString());
        }

        System.out.println();
        System.out.println("== дни: два года подряд, окна по 30 дней");
        for (int y = year - 1; y <= year; y++) {
            LocalDate first = LocalDate.of(y, 1, 1);
            LocalDate last = y == year ? today : LocalDate.of(y, 12, 31);
            for (LocalDate d = first; !d.isAfter(last); d = d.plusDays(30)) {
                final LocalDate startDay = d;
                LocalDate windowEnd = d.plusDays(29).isAfter(last) ? last : d.plusDays(29);
                final LocalDate endDay = windowEnd;
                attempt(client, "statistics/days " + startDay, () ->
                        client.get("/v1.0/devices/" + socketId + "/statistics/days?code=add_ele&stat_type=sum"
                                + "&start_day=" + day(startDay) + "&end_day=" + day(endDay)).toString());
            }
        }

        System.out.println();
        System.out.println("== часы за сегодня");
        attempt(client, "statistics/hours", () ->
                client.get("/v1.0/devices/" + socketId + "/statistics/hours?code=add_ele&stat_type=sum"
                        + "&start_hour=" + day(today) + "00&end_hour=" + day(today) + "23").toString());

        System.out.println();
        System.out.println("== четверти за сегодня");
        attempt(client, "statistics/quarters", () ->
                client.get("/v1.0/devices/" + socketId + "/statistics/quarters?code=add_ele"
                        + "&start_minute=" + day(today) + "0000&end_minute=" + day(today) + "2359").toString());

        System.out.println();
        System.out.println("== недели за два года");
        for (int y = year - 1; y <= year; y++) {
            final int weekYear = y;
            attempt(client, "statistics/weeks " + weekYear, () ->
                    client.get("/v1.0/devices/" + socketId + "/statistics/weeks?code=add_ele"
                            + "&start_week=" + weekYear + "01&end_week=" + weekYear + "52").toString());
        }
        return 0;
    }

    /** yyyyMMdd for a date. */
    private static String day(LocalDate d) {
        return d.format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd"));
    }

    private static void summarizeLogs(java.util.List<JsonNode> logs) {
        java.util.Map<String, Integer> codes = new java.util.TreeMap<>();
        long min = Long.MAX_VALUE;
        long max = 0;
        for (JsonNode item : logs) {
            codes.merge(item.path("code").asText("?"), 1, Integer::sum);
            long when = item.path("event_time").asLong(0);
            min = Math.min(min, when);
            max = Math.max(max, when);
        }
        System.out.println("    событий=" + logs.size()
                + (logs.isEmpty() ? "" : " from=" + java.time.Instant.ofEpochMilli(min) + " to=" + java.time.Instant.ofEpochMilli(max)));
        System.out.println("    codes=" + codes);
    }

    /**
     * Headless check of the history math: the same store, the same scales and the same
     * bucket builder the history tab uses, so the numbers shown in the chart can be read
     * in the terminal.
     */
    private static int history(String[] args) throws TuyaException {
        Config config = Config.load();
        if (!config.isComplete()) {
            System.out.println("config.properties не найден или пуст.");
            return 2;
        }
        TuyaClient client = new TuyaClient(config.baseUrl, config.clientId, config.clientSecret);
        String socketId = device(client, config, args);
        if (socketId.isEmpty()) {
            return 1;
        }

        int energyScale = 3;
        int powerScale = 1;
        try {
            JsonNode statusSpec = client.specifications(socketId).path("status");
            for (JsonNode st : statusSpec) {
                String code = st.path("code").asText("");
                JsonNode values = st.path("values");
                JsonNode parsed = values.isTextual() ? MAPPER.readTree(values.asText()) : values;
                if ("add_ele".equals(code)) {
                    energyScale = parsed.path("scale").asInt(3);
                }
                if ("cur_power".equals(code)) {
                    powerScale = parsed.path("scale").asInt(1);
                }
            }
        } catch (Exception e) {
            System.out.println("спецификация: " + e);
        }
        System.out.println("scale add_ele=" + energyScale + ", scale cur_power=" + powerScale);

        EnergyStore store = new EnergyStore(socketId);
        List<Sample> samples = store.samples();
        System.out.println("точек в базе: " + samples.size());

        for (UsageBuckets.Period period : UsageBuckets.Period.values()) {
            System.out.println();
            System.out.println("== " + period.caption());
            double counter = 0;
            double estimate = 0;
            for (UsageBuckets.Bucket bucket : UsageBuckets.build(period, samples, energyScale, powerScale)) {
                counter += bucket.kwh();
                estimate += bucket.estKwh();
                System.out.println("  " + bucket.label() + ": интеграл " + UsageBuckets.formatKwh(bucket.estKwh())
                        + " | по счётчику " + UsageBuckets.formatKwh(bucket.kwh())
                        + " | ср. " + UsageBuckets.formatPower(bucket.avgPower())
                        + " | пик " + UsageBuckets.formatPower(bucket.maxPower()));
            }
            System.out.println("  ИТОГО: интеграл " + UsageBuckets.formatKwh(estimate)
                    + " | по счётчику " + UsageBuckets.formatKwh(counter));
        }
        return 0;
    }

    /**
     * Renders the chart for each period into PNG files from the stored samples, so the
     * painting can be checked without opening the window. The scales match the socket's
     * specification (add_ele scale 3, cur_power scale 1).
     */
    private static int render(String[] args) throws TuyaException {
        Config config = Config.load();
        if (!config.isComplete()) {
            System.out.println("config.properties не найден или пуст.");
            return 2;
        }
        TuyaClient client = new TuyaClient(config.baseUrl, config.clientId, config.clientSecret);
        String socketId = device(client, config, args);
        if (socketId.isEmpty()) {
            return 1;
        }
        EnergyStore store = new EnergyStore(socketId);
        List<Sample> samples = store.samples();
        System.out.println("точек в базе: " + samples.size());
        writeCharts(Map.of(), samples);
        return 0;
    }

    /**
     * Official Tuya statistics for the socket, merged with the local database. This prints
     * the three windows the History panel uses (12 months, 30 days, last 24 hours) and
     * renders exactly the PNGs the window draws, so the chart can be checked against the
     * numbers Tuya reports in the Smart Life app.
     */
    private static int energy(String[] args) throws TuyaException {
        Config config = Config.load();
        if (!config.isComplete()) {
            System.out.println("config.properties не найден или пуст.");
            return 2;
        }
        TuyaClient client = new TuyaClient(config.baseUrl, config.clientId, config.clientSecret);
        String socketId = device(client, config, args);
        if (socketId.isEmpty()) {
            return 1;
        }
        DeviceStatistics stats = new DeviceStatistics(client, socketId, "add_ele");

        System.out.println("статистические точки устройства: " + stats.codes());
        System.out.println("всего счётчика: " + UsageBuckets.formatKwh(stats.total()));

        List<Sample> samples = new EnergyStore(socketId).samples();
        System.out.println("точек в базе: " + samples.size());

        Map<UsageBuckets.Period, List<DeviceStatistics.Point>> official = new LinkedHashMap<>();
        official.put(UsageBuckets.Period.HOURS_24, stats.hours(2));
        official.put(UsageBuckets.Period.DAYS_30, stats.days(30));
        official.put(UsageBuckets.Period.MONTHS_12, stats.monthsFromDays(12));

        for (UsageBuckets.Period period : UsageBuckets.Period.values()) {
            System.out.println();
            System.out.println("== " + period.caption() + " (точек API: "
                    + official.get(period).size() + ")");
            Map<String, Double> byLabel = labelsFor(period, official.get(period));
            double tuya = 0;
            double estimate = 0;
            double counter = 0;
            double shown = 0;
            for (UsageBuckets.Bucket bucket : UsageBuckets.applyOfficial(
                    UsageBuckets.build(period, samples, 3, 1), byLabel)) {
                tuya += bucket.officialKwh();
                estimate += bucket.estKwh();
                counter += bucket.kwh();
                shown += bucket.shown();
                System.out.println("  " + bucket.label() + ": Tuya " + UsageBuckets.formatKwh(bucket.officialKwh())
                        + " | интеграл " + UsageBuckets.formatKwh(bucket.estKwh())
                        + " | по счётчику " + UsageBuckets.formatKwh(bucket.kwh())
                        + " | ср. " + UsageBuckets.formatPower(bucket.avgPower())
                        + " | пик " + UsageBuckets.formatPower(bucket.maxPower()));
            }
            System.out.println("  ИТОГО: Tuya " + UsageBuckets.formatKwh(tuya)
                    + " | интеграл " + UsageBuckets.formatKwh(estimate)
                    + " | по счётчику " + UsageBuckets.formatKwh(counter)
                    + " | на графике " + UsageBuckets.formatKwh(shown));
        }

        writeCharts(official, samples);
        return 0;
    }

    /**
     * Tuya's monthly aggregate compared with the sum of Tuya's own daily values, month by
     * month. The Smart Life app shows a month as the sum of its days, so this prints where
     * the two series agree and where the monthly aggregate lags behind the days.
     */
    private static int compare(String[] args) throws TuyaException {
        Config config = Config.load();
        if (!config.isComplete()) {
            System.out.println("config.properties не найден или пуст.");
            return 2;
        }
        TuyaClient client = new TuyaClient(config.baseUrl, config.clientId, config.clientSecret);
        String socketId = device(client, config, args);
        if (socketId.isEmpty()) {
            return 1;
        }
        DeviceStatistics stats = new DeviceStatistics(client, socketId, "add_ele");

        Map<String, Double> byMonth = new java.util.TreeMap<>();
        int dayPoints = 0;
        for (DeviceStatistics.Point day : stats.days(400)) {
            byMonth.merge(day.time().substring(0, 6), day.kwh(), Double::sum);
            dayPoints++;
        }

        System.out.println("месяц | months | сумма дней | months − сумма");
        double monthsTotal = 0;
        double daysTotal = 0;
        for (DeviceStatistics.Point month : stats.months(24)) {
            Double sum = byMonth.get(month.time());
            monthsTotal += month.kwh();
            System.out.println("  " + month.time() + ": months=" + String.format("%.2f", month.kwh())
                    + (sum == null ? " | дней нет"
                            : " | дней=" + String.format("%.2f", sum)
                              + " | разница=" + String.format("%+.2f", month.kwh() - sum)));
            if (sum != null) {
                daysTotal += sum;
            }
        }
        System.out.println("итого: months=" + String.format("%.2f", monthsTotal)
                + " | дни по тем же месяцам=" + String.format("%.2f", daysTotal)
                + " | дневных точек=" + dayPoints
                + " | всего счётчика=" + String.format("%.2f", stats.total()));
        return 0;
    }

    /**
     * The permission package the project has: prints every permission Tuya granted, so
     * the missing write permission for the energy space APIs can be seen directly.
     */
    private static int perms() throws TuyaException {
        Config config = Config.load();
        if (!config.isComplete()) {
            System.out.println("config.properties не найден или пуст.");
            return 2;
        }
        TuyaClient client = new TuyaClient(config.baseUrl, config.clientId, config.clientSecret);

        long row = 0;
        int printed = 0;
        for (int page = 0; page < 10; page++) {
            JsonNode result = client.get("/v2.0/cloud/iam/permission/list?pageSize=100&lastRowKey=" + row);
            JsonNode list = result.path("permission_list");
            if (!list.isArray() || list.isEmpty()) {
                break;
            }
            for (JsonNode permission : list) {
                System.out.println("  " + permission.path("permission_id").asLong() + "  "
                        + permission.path("name").asText(""));
                printed++;
            }
            long next = result.path("last_row_key").asLong(0);
            if (next <= row) {
                break;
            }
            row = next;
        }
        System.out.println("всего прав: " + printed);
        return 0;
    }

    /** Tuya's time keys (yyyyMM, yyyyMMdd, yyyyMMddHH) turned into the period's axis labels. */
    private static Map<String, Double> labelsFor(UsageBuckets.Period period, List<DeviceStatistics.Point> points) {
        Map<String, Double> byLabel = new LinkedHashMap<>();
        for (DeviceStatistics.Point point : points) {
            String label = UsageBuckets.labelFor(period, point.time());
            if (label != null) {
                byLabel.put(label, point.kwh());
            }
        }
        return byLabel;
    }

    /** Writes one PNG per period, from the same code the window paints with. */
    private static void writeCharts(Map<UsageBuckets.Period, List<DeviceStatistics.Point>> official, List<Sample> samples) {
        for (UsageBuckets.Period period : UsageBuckets.Period.values()) {
            List<UsageBuckets.Bucket> buckets = UsageBuckets.applyOfficial(
                    UsageBuckets.build(period, samples, 3, 1),
                    labelsFor(period, official.getOrDefault(period, List.of())));
            int w = 800;
            int h = 260;
            BufferedImage image = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = image.createGraphics();
            g.setColor(java.awt.Color.WHITE);
            g.fillRect(0, 0, w, h);
            UsageChart.paint(g, buckets, period, w, h);
            g.dispose();
            File out = new File("chart-" + period.name() + ".png");
            try {
                ImageIO.write(image, "png", out);
                System.out.println(period.caption() + " → " + out.getName());
            } catch (IOException e) {
                System.out.println(period.caption() + ": " + e);
            }
        }
    }

    /** Headless smoke test: login, list devices, print what they can do. */
    private static int check() {
        Config config = Config.load();
        if (!config.isComplete()) {
            System.out.println("config.properties не найден или пуст.");
            System.out.println("Запустите приложение без аргументов и заполните «Настройки».");
            return 2;
        }
        System.out.println("Data Center: " + config.dataCenterName() + " (" + config.baseUrl + ")");
        TuyaClient client = new TuyaClient(config.baseUrl, config.clientId, config.clientSecret);
        try {
            client.login();
            System.out.println("Токен получен: ключи верные.");

            JsonNode devices = client.listDevices(config.accountUid);
            System.out.println("Устройств: " + devices.size());
            for (JsonNode device : devices) {
                String id = device.path("id").asText();
                System.out.println();
                System.out.println("- " + device.path("name").asText("?")
                        + " [" + id + "]"
                        + " product=" + device.path("product_name").asText("-")
                        + " online=" + device.path("online").asBoolean());
                try {
                    JsonNode spec = client.specifications(id);
                    for (JsonNode fn : spec.path("functions")) {
                        System.out.println("    " + fn.path("code").asText()
                                + "  (" + fn.path("type").asText() + ")  " + fn.path("name").asText(""));
                    }
                    for (JsonNode st : spec.path("status")) {
                        System.out.println("    ~ " + st.path("code").asText()
                                + "  " + st.path("name").asText("")
                                + "  " + st.path("values").asText(""));
                    }
                } catch (TuyaException e) {
                    System.out.println("    спецификация недоступна: " + e);
                }
                try {
                    JsonNode st = client.status(id);
                    StringBuilder line = new StringBuilder();
                    for (JsonNode item : st) {
                        if (line.length() > 0) {
                            line.append(", ");
                        }
                        line.append(item.path("code").asText()).append('=')
                                .append(item.path("value").asText(""));
                    }
                    System.out.println("    статус: " + line);
                } catch (TuyaException e) {
                    System.out.println("    статус недоступен: " + e);
                }
            }
            return 0;
        } catch (TuyaException e) {
            System.out.println("Ошибка: " + e);
            if (e.code() == 1004) {
                System.out.println("Подсказка: 1004 = неверная подпись. Проверьте Access ID/Secret и Data Center.");
            }
            return 1;
        }
    }
}
