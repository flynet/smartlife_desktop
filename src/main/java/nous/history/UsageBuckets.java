package nous.history;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Buckets of measured consumption and average/max power, computed from stored samples.
 *
 * <p>Energy comes from the device's cumulative counter: the positive difference
 * between two consecutive readings is the energy consumed in that interval, attributed
 * to the bucket of the newer reading. A negative difference means the counter was
 * reset, so it is ignored and the new value becomes the baseline.
 *
 * <p>All results are in real units (кВт·ч, W), using the {@code scale} the device
 * declares, so nothing downstream has to know about Tuya's raw encoding.
 */
public final class UsageBuckets {

    public enum Period {
        HOURS_24("Сутки", "HH:00", 24, ChronoUnit.HOURS, "за час"),
        DAYS_30("30 дней", "dd.MM", 30, ChronoUnit.DAYS, "за день"),
        MONTHS_12("12 месяцев", "MM.yy", 12, ChronoUnit.MONTHS, "за месяц");

        private final String caption;
        private final DateTimeFormatter label;
        private final int count;
        private final ChronoUnit unit;
        private final String perBucket;

        Period(String caption, String pattern, int count, ChronoUnit unit, String perBucket) {
            this.caption = caption;
            this.label = DateTimeFormatter.ofPattern(pattern);
            this.count = count;
            this.unit = unit;
            this.perBucket = perBucket;
        }

        public String caption() {
            return caption;
        }

        public int count() {
            return count;
        }

        /** "за день" and friends, used in the summary line. */
        public String perBucket() {
            return perBucket;
        }

        /** Label every {@code n}-th bucket, counted from the newest, so labels never collide. */
        public int labelStep() {
            return count <= 12 ? 1 : count <= 24 ? 3 : 5;
        }
    }

    /**
     * @param label      axis label of the bucket
     * @param kwh        energy reported by the device's counter in this bucket, кВт·ч
     * @param estKwh     energy estimated by integrating power over the sample intervals, кВт·ч
     * @param avgPower   mean power over the samples in the bucket, in W
     * @param maxPower   peak power seen in the bucket, in W
     * @param officialKwh Tuya's own aggregated value for this bucket, кВт·ч, 0 when the
     *                     service has nothing for it
     */
    public record Bucket(String label, double kwh, double estKwh, double avgPower, double maxPower,
                         double officialKwh) {

        /** The value the bar is drawn from: Tuya's aggregate, then the integral, then the counter. */
        public double shown() {
            return officialKwh > 0 ? officialKwh : (estKwh > 0 ? estKwh : kwh);
        }

        /** Name of the series this bucket contributes, used in the tooltip and summary. */
        public String source() {
            if (officialKwh > 0) {
                return "статистика Tuya";
            }
            return estKwh > 0 ? "интеграл мощности" : "счётчик";
        }
    }

    /**
     * Puts Tuya's aggregated values into the buckets built from local samples. Values are
     * matched by the axis label, which is the same formatted date both sides produce, so
     * the official numbers land in the same slot the local ones occupy.
     */
    public static List<Bucket> applyOfficial(List<Bucket> buckets, Map<String, Double> byLabel) {
        List<Bucket> merged = new ArrayList<>();
        for (Bucket bucket : buckets) {
            Double official = byLabel.get(bucket.label());
            merged.add(official == null ? bucket
                    : new Bucket(bucket.label(), bucket.kwh(), bucket.estKwh(), bucket.avgPower(),
                            bucket.maxPower(), official));
        }
        return merged;
    }

    /**
     * The label Tuya's time key (yyyyMM, yyyyMMdd, yyyyMMddHH) gets on this period's axis.
     * Tuya's keys are not ISO dates, so they are parsed with the matching pattern; keys
     * that do not belong to the period return null.
     */
    public static String labelFor(Period period, String time) {
        try {
            switch (period) {
                case MONTHS_12:
                    return period.label.format(
                            java.time.YearMonth.parse(time, DateTimeFormatter.ofPattern("yyyyMM")).atDay(1));
                case DAYS_30:
                    return period.label.format(LocalDate.parse(time, DateTimeFormatter.ofPattern("yyyyMMdd")));
                case HOURS_24:
                    return time.substring(time.length() - 2) + ":00";
            }
        } catch (RuntimeException e) {
            return null;
        }
        return null;
    }

    /** Builds {@code period.count()} buckets ending at the current hour/day/month. */
    public static List<Bucket> build(Period period, List<Sample> samples, int energyScale, int powerScale) {
        ZoneId zone = ZoneId.systemDefault();
        LocalDateTime now = LocalDateTime.now(zone);
        LocalDateTime anchor = switch (period) {
            case HOURS_24 -> now.truncatedTo(ChronoUnit.HOURS);
            case DAYS_30 -> now.truncatedTo(ChronoUnit.DAYS);
            case MONTHS_12 -> now.truncatedTo(ChronoUnit.DAYS).withDayOfMonth(1);
        };

        List<LocalDateTime> starts = new ArrayList<>();
        for (int i = period.count() - 1; i >= 0; i--) {
            starts.add(anchor.minus(i, period.unit));
        }

        double[] kwh = new double[period.count()];
        double[] estKwh = new double[period.count()];
        double[] powerSum = new double[period.count()];
        double[] powerMax = new double[period.count()];
        int[] powerCount = new int[period.count()];

        double energyDivisor = Math.pow(10, energyScale);
        double powerDivisor = Math.pow(10, powerScale);

        List<Sample> energySamples = samples.stream().filter(sample -> sample.energy() != null).toList();
        for (int i = 1; i < energySamples.size(); i++) {
            double delta = energySamples.get(i).energy() - energySamples.get(i - 1).energy();
            if (delta > 0) {
                int index = indexOf(energySamples.get(i).ts(), starts, zone);
                if (index >= 0) {
                    kwh[index] += delta / energyDivisor;
                }
            }
            // a negative delta means the counter was reset; the new value becomes the
            // baseline, so the total does not drift
        }

        // The counter is coarse: these sockets report it a few times an hour, so the
        // power integral is the series that fills every bucket.
        List<Sample> powerSamples = samples.stream().filter(sample -> sample.power() != null).toList();
        for (int i = 1; i < powerSamples.size(); i++) {
            Sample prev = powerSamples.get(i - 1);
            Sample cur = powerSamples.get(i);
            long gapMs = cur.ts() - prev.ts();
            if (gapMs <= 0 || gapMs > MAX_GAP_MS) {
                continue; // a gap that long is not a measurement, so it is skipped
            }
            int index = indexOf(cur.ts(), starts, zone);
            if (index >= 0) {
                // watts × hours, and watts × hours is watt-hours, so divide by 1000 for кВт·ч
                estKwh[index] += (prev.power() / powerDivisor) * gapMs / 3_600_000_000.0;
            }
        }

        for (Sample sample : samples) {
            if (sample.power() == null) {
                continue;
            }
            int index = indexOf(sample.ts(), starts, zone);
            if (index >= 0) {
                powerSum[index] += sample.power();
                powerMax[index] = Math.max(powerMax[index], sample.power());
                powerCount[index]++;
            }
        }

        List<Bucket> buckets = new ArrayList<>();
        for (int i = 0; i < period.count(); i++) {
            double average = powerCount[i] == 0 ? 0 : powerSum[i] / powerCount[i] / powerDivisor;
            buckets.add(new Bucket(period.label.format(starts.get(i)), kwh[i], estKwh[i], average,
                    powerMax[i] / powerDivisor, 0));
        }
        return buckets;
    }

    /** Intervals longer than this are treated as "the app was not running", not as load. */
    private static final long MAX_GAP_MS = 30L * 60 * 1000;

    /** Bucket index for a timestamp, or -1 when it falls before the first bucket. */
    private static int indexOf(long ts, List<LocalDateTime> starts, ZoneId zone) {
        LocalDateTime at = Instant.ofEpochMilli(ts).atZone(zone).toLocalDateTime();
        int index = -1;
        for (int i = 0; i < starts.size(); i++) {
            if (at.isBefore(starts.get(i))) {
                break;
            }
            index = i;
        }
        return index;
    }

    /** Energy in real кВт·ч, formatted with the natural unit. */
    public static String formatKwh(double kwh) {
        if (kwh >= 10) {
            return String.format("%.1f кВт·ч", kwh);
        }
        if (kwh >= 1) {
            return String.format("%.2f кВт·ч", kwh);
        }
        return String.format("%.0f Вт·ч", kwh * 1000);
    }

    /**
     * The number drawn over a bar: the unit is written once on the axis, so the bars carry
     * only the value, in the unit the chart's biggest bar uses.
     */
    public static String valueLabel(double kwh, double max) {
        if (max >= 10) {
            return String.format("%.1f", kwh);
        }
        if (max >= 1) {
            return String.format("%.2f", kwh);
        }
        return String.format("%.0f", kwh * 1000);
    }

    /** Power in real W, switching to kW when it is large. */
    public static String formatPower(double watts) {
        if (watts >= 1000) {
            return String.format("%.2f kW", watts / 1000);
        }
        return String.format("%.1f W", watts);
    }
}
