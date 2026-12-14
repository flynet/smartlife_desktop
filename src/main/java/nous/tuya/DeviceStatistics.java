package nous.tuya;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The official energy history of a socket, read from Tuya's Device Data Statistics service,
 * the same service the Smart Life app reads for its charts. The service is documented at
 * <a href="https://developer.tuya.com/en/docs/cloud/device-data-statistic?id=Ka7g7nvnad1rm">Device
 * Data Statistics</a>, and the endpoints are:
 *
 * <pre>
 * GET /v1.0/devices/{id}/statistics/total?code=add_ele
 * GET /v1.0/devices/{id}/statistics/days?code=add_ele&amp;start_day=yyyyMMdd&amp;end_day=yyyyMMdd&amp;stat_type=sum
 * GET /v1.0/devices/{id}/statistics/months?code=add_ele&amp;start_month=yyyyMM&amp;end_month=yyyyMM
 * GET /v1.0/devices/{id}/statistics/weeks?code=add_ele&amp;start_week=yyyyWW&amp;end_week=yyyyWW
 * GET /v1.0/devices/{id}/statistics/hours?code=add_ele&amp;start_hour=yyyyMMddHH&amp;end_hour=yyyyMMddHH
 * GET /v1.0/devices/{id}/statistics/quarters?code=add_ele&amp;start_minute=yyyyMMddHHmm&amp;end_minute=yyyyMMddHHmm
 * </pre>
 *
 * <p>Tuya documents three limits that shape the requests below: months must be taken inside
 * one year, and the hours and quarters windows must stay on one day. Everything is summed for
 * {@code stat_type=sum}, which is what an energy counter is.
 *
 * <p>Tuya returns the values already in кВт·ч, so no device scale is applied here, and the
 * time keys (yyyyMM / yyyyMMdd / yyyyMMddHH) are kept exactly as Tuya writes them, which is
 * what {@code UsageBuckets.labelFor} parses.
 */
public final class DeviceStatistics {

    /** One aggregated value: Tuya's time key (yyyyMM / yyyyMMdd / yyyyMMddHH) and кВт·ч. */
    public record Point(String time, double kwh) {
    }

    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("yyyyMM");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyyMMdd");

    private final TuyaClient client;
    private final String deviceId;
    private final String code;

    /**
     * @param code the data point the device reports statistics for. {@code all-statistic-type}
     *             answers it for the device; for an energy socket that is {@code add_ele}.
     */
    public DeviceStatistics(TuyaClient client, String deviceId, String code) {
        this.client = client;
        this.deviceId = deviceId;
        this.code = code;
    }

    /** The data points this device reports statistics for, e.g. {@code add_ele}. */
    public List<String> codes() throws TuyaException {
        JsonNode result = client.get("/v1.0/devices/" + deviceId + "/all-statistic-type");
        List<String> found = new ArrayList<>();
        if (result.isArray()) {
            for (JsonNode item : result) {
                found.add(item.path("code").asText(""));
            }
        }
        return found;
    }

    /** Everything the socket has counted since it was installed, in кВт·ч. */
    public double total() throws TuyaException {
        return client.get("/v1.0/devices/" + deviceId + "/statistics/total?code=" + code)
                .path("total").asDouble(0);
    }

    /** The last {@code count} months, oldest first, taken a year at a time. */
    public List<Point> months(int count) throws TuyaException {
        LocalDate last = LocalDate.now();
        LocalDate first = last.minusMonths(count - 1).withDayOfMonth(1);
        Map<String, Double> byMonth = new TreeMap<>();
        for (int year = first.getYear(); year <= last.getYear(); year++) {
            String from = year + "01";
            String to = year + "12";
            byMonth.putAll(window("months", "start_month", from, "end_month", to, null));
        }
        String firstKey = MONTH.format(first);
        List<Point> points = new ArrayList<>();
        for (Map.Entry<String, Double> entry : byMonth.entrySet()) {
            if (entry.getKey().compareTo(firstKey) >= 0) {
                points.add(new Point(entry.getKey(), entry.getValue()));
            }
        }
        return points;
    }

    /**
     * Monthly values, matching what the Smart Life app shows. Completed months come from
     * Tuya's monthly aggregate. The running month comes from the sum of Tuya's daily
     * values, because the monthly aggregate lags there: measured on this socket,
     * {@code months} answered 97,03 for 202612 while its days summed to 106,31, and the
     * app shows 106,30. If the daily data does not reach the first day of the running
     * month, Tuya's aggregate is kept, so the month is not understated.
     */
    public List<Point> monthsFromDays(int count) throws TuyaException {
        LocalDate last = LocalDate.now();
        LocalDate first = last.minusMonths(count - 1).withDayOfMonth(1);
        String runningMonth = MONTH.format(last);
        Map<String, Double> byMonth = new TreeMap<>();
        Map<String, String> earliestDay = new java.util.HashMap<>();
        for (Point day : days((int) ChronoUnit.DAYS.between(first, last) + 1)) {
            String month = day.time().substring(0, 6);
            byMonth.merge(month, day.kwh(), Double::sum);
            String earliest = earliestDay.get(month);
            if (earliest == null || day.time().compareTo(earliest) < 0) {
                earliestDay.put(month, day.time());
            }
        }
        List<Point> points = new ArrayList<>();
        for (Point month : months(count)) {
            String key = month.time();
            String earliest = earliestDay.get(key);
            if (key.equals(runningMonth) && earliest != null && earliest.compareTo(key + "01") <= 0) {
                points.add(new Point(key, byMonth.get(key)));
            } else {
                points.add(month);
            }
        }
        return points;
    }

    /** The last {@code count} days, oldest first, collected in windows of 30 days. */
    public List<Point> days(int count) throws TuyaException {
        LocalDate last = LocalDate.now();
        LocalDate first = last.minusDays(count - 1);
        Map<String, Double> byDay = new TreeMap<>();
        for (LocalDate from = first; !from.isAfter(last); from = from.plusDays(30)) {
            LocalDate to = from.plusDays(29).isAfter(last) ? last : from.plusDays(29);
            byDay.putAll(window("days", "start_day", DAY.format(from), "end_day", DAY.format(to),
                    "stat_type=sum"));
        }
        return points(byDay);
    }

    /** The last {@code days} days, hour by hour, oldest first: the window must stay on one day. */
    public List<Point> hours(int days) throws TuyaException {
        LocalDate last = LocalDate.now();
        Map<String, Double> byHour = new TreeMap<>();
        for (int i = days - 1; i >= 0; i--) {
            String key = DAY.format(last.minusDays(i));
            byHour.putAll(window("hours", "start_hour", key + "00", "end_hour", key + "23",
                    "stat_type=sum"));
        }
        return points(byHour);
    }

    /** The last {@code days} days in 15-minute slots, oldest first, one request per day. */
    public List<Point> quarters(int days) throws TuyaException {
        LocalDate last = LocalDate.now();
        Map<String, Double> byQuarter = new TreeMap<>();
        for (int i = days - 1; i >= 0; i--) {
            String key = DAY.format(last.minusDays(i));
            byQuarter.putAll(window("quarters", "start_minute", key + "0000",
                    "end_minute", key + "2359", null));
        }
        return points(byQuarter);
    }

    /**
     * One window, answered as an object of time key to value. Tuya gives every unit its own
     * key in the response ({@code months}, {@code days}, {@code hours}, {@code quarters}),
     * so the key is the unit name.
     */
    private Map<String, Double> window(String unit, String fromKey, String fromValue,
                                       String toKey, String toValue, String extra)
            throws TuyaException {
        String query = "code=" + code + "&" + fromKey + "=" + fromValue + "&" + toKey + "=" + toValue
                + (extra == null ? "" : "&" + extra);
        JsonNode result = client.get("/v1.0/devices/" + deviceId + "/statistics/" + unit + "?" + query);
        Map<String, Double> values = new TreeMap<>();
        Iterator<Map.Entry<String, JsonNode>> fields = result.path(unit).fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            values.put(entry.getKey(), entry.getValue().asDouble(0));
        }
        return values;
    }

    private static List<Point> points(Map<String, Double> values) {
        List<Point> points = new ArrayList<>();
        for (Map.Entry<String, Double> entry : values.entrySet()) {
            points.add(new Point(entry.getKey(), entry.getValue()));
        }
        return points;
    }
}
