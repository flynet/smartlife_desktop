package nous.ui;

import nous.history.UsageBuckets;

import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseEvent;
import java.awt.event.MouseMotionAdapter;
import java.util.List;

/**
 * Bar chart of measured energy per bucket (hour, day or month).
 *
 * <p>Painting is a static function of the buckets, the period and the canvas size, so
 * the same drawing can be rendered offscreen (headless checks) and inside the panel.
 * Bucket values are already in real units (кВт·ч, W), using the scales the device
 * declares, so nothing here knows about Tuya's raw encoding.
 */
public final class UsageChart extends JPanel {

    private static final int LEFT = 76;
    private static final int BOTTOM = 36;
    private static final int TOP = 24;

    private List<UsageBuckets.Bucket> buckets = List.of();
    private UsageBuckets.Period period = UsageBuckets.Period.DAYS_30;
    /** Which series the current buckets are drawn from, so the tooltip says the same thing. */
    private String series = "интеграл мощности";

    public UsageChart() {
        setBackground(Color.WHITE);
        addMouseMotionListener(new MouseMotionAdapter() {
            @Override
            public void mouseMoved(MouseEvent e) {
                int index = indexAt(e.getX(), getWidth(), buckets.size());
                if (index < 0) {
                    setToolTipText(null);
                } else {
                    UsageBuckets.Bucket bucket = buckets.get(index);
                    setToolTipText(bucket.label() + ": " + UsageBuckets.formatKwh(bucket.shown())
                            + " (" + series + ")"
                            + " · Tuya " + UsageBuckets.formatKwh(bucket.officialKwh())
                            + " · по счётчику " + UsageBuckets.formatKwh(bucket.kwh())
                            + " · интеграл " + UsageBuckets.formatKwh(bucket.estKwh())
                            + " · ср. " + UsageBuckets.formatPower(bucket.avgPower())
                            + " · пик " + UsageBuckets.formatPower(bucket.maxPower()));
                }
            }
        });
    }

    /**
     * The bar series. Tuya's aggregated numbers are the real statistics, so they win when
     * the service has any; the power integral fills every bucket when Tuya has nothing;
     * the device's own counter is the last choice, so the chart is never empty when real
     * counter data exists.
     */
    private static String seriesName(List<UsageBuckets.Bucket> buckets) {
        boolean counter = false;
        for (UsageBuckets.Bucket bucket : buckets) {
            if (bucket.officialKwh() > 0) {
                return "статистика Tuya";
            }
            if (bucket.estKwh() > 0) {
                return "интеграл мощности";
            }
            if (bucket.kwh() > 0) {
                counter = true;
            }
        }
        return counter ? "счётчик" : "интеграл мощности";
    }

    public void setBuckets(List<UsageBuckets.Bucket> buckets, UsageBuckets.Period period) {
        this.buckets = buckets;
        this.period = period;
        series = seriesName(buckets);
    }

    @Override
    protected void paintComponent(Graphics g0) {
        super.paintComponent(g0);
        paint(g0, buckets, period, getWidth(), getHeight());
    }

    /** Draws the chart on {@code g} into a canvas of {@code width} × {@code height}. */
    public static void paint(Graphics g, List<UsageBuckets.Bucket> buckets, UsageBuckets.Period period,
                             int width, int height) {
        Graphics2D g2 = (Graphics2D) g;
        g2.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING,
                java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setFont(g2.getFont().deriveFont(11f));

        int w = width;
        int h = height;
        int bottom = h - BOTTOM;

        double max = 0;
        for (UsageBuckets.Bucket bucket : buckets) {
            max = Math.max(max, bucket.shown());
        }

        g2.setColor(new Color(0xAAAAAA));
        g2.drawLine(LEFT, TOP - 6, LEFT, bottom);
        g2.drawLine(LEFT, bottom, w - 10, bottom);

        if (buckets.isEmpty() || max <= 0) {
            g2.setColor(new Color(0x999999));
            g2.drawString("Нет измеренного потребления за этот период.", LEFT + 6, h / 2);
            g2.drawString("0", 10, bottom - 2);
            return;
        }

        int plotH = Math.max(20, bottom - TOP);
        int slot = slotWidth(w, buckets.size());
        int barW = Math.max(4, Math.min(slot - 4, 44));
        int step = period.labelStep();

        g2.setColor(new Color(0xEEEEEE));
        for (int line = 1; line <= 4; line++) {
            int y = bottom - (int) Math.round(plotH * line / 4.0);
            g2.drawLine(LEFT, y, w - 10, y);
        }

        g2.setColor(new Color(0x666666));
        g2.drawString(UsageBuckets.formatKwh(max), 4, TOP + 4);
        g2.drawString("0", 10, bottom - 2);

        int peak = 0;
        for (int i = 1; i < buckets.size(); i++) {
            if (buckets.get(i).shown() > buckets.get(peak).shown()) {
                peak = i;
            }
        }

        for (int i = 0; i < buckets.size(); i++) {
            UsageBuckets.Bucket bucket = buckets.get(i);
            double shown = bucket.shown();
            int barH = (int) Math.round(plotH * (shown / max));
            int x = LEFT + i * slot + (slot - barW) / 2;

            g2.setColor(shown > 0 ? new Color(0x2E7D32) : new Color(0xE0E0E0));
            g2.fillRect(x, bottom - barH, barW, Math.max(barH, shown > 0 ? 2 : 1));

            boolean labeled = (buckets.size() - 1 - i) % step == 0;
            if (!labeled) {
                continue;
            }
            g2.setColor(new Color(0x777777));
            String label = bucket.label();
            int labelWidth = g2.getFontMetrics().stringWidth(label);
            g2.drawString(label, x + barW / 2 - labelWidth / 2, h - 12);

            // the number over the bar is drawn only when it fits the slot, so labels never
            // run into each other; the unit is on the axis, not on every bar. The peak bar
            // gets its value from the bold label at the top, so it is skipped here.
            String value = UsageBuckets.valueLabel(shown, max);
            int valueWidth = g2.getFontMetrics().stringWidth(value);
            if (i != peak && shown > 0 && barH > 14 && valueWidth + 2 <= slot) {
                g2.setColor(new Color(0x333333));
                g2.drawString(value, x + barW / 2 - valueWidth / 2, bottom - barH - 4);
            }
        }

        // the biggest bar is labelled in bold above the plot, even when its slot is too
        // narrow for a label over the bar
        String peakValue = UsageBuckets.valueLabel(buckets.get(peak).shown(), max);
        int peakX = LEFT + peak * slot + (slot - barW) / 2 + barW / 2;
        g2.setColor(new Color(0x222222));
        g2.setFont(g2.getFont().deriveFont(Font.BOLD));
        g2.drawString(peakValue, peakX - g2.getFontMetrics().stringWidth(peakValue) / 2, TOP - 6);
        g2.setFont(g2.getFont().deriveFont(11f));
    }

    private static int slotWidth(int width, int count) {
        return count == 0 ? 0 : Math.max(6, (width - LEFT - 12) / count);
    }

    private static int indexAt(int x, int width, int count) {
        int slot = slotWidth(width, count);
        if (slot <= 0 || x < LEFT) {
            return -1;
        }
        int index = (x - LEFT) / slot;
        return index < count ? index : count - 1;
    }
}
