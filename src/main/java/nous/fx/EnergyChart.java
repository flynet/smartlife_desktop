package nous.fx;

import javafx.scene.chart.AreaChart;
import javafx.scene.chart.CategoryAxis;
import javafx.scene.chart.NumberAxis;
import javafx.scene.chart.XYChart;
import javafx.scene.control.Label;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import nous.tuya.DeviceStatistics;

import java.util.List;

/**
 * The energy card of a socket: an AreaChart of the last two weeks, read from Tuya's Device
 * Data Statistics service (the same source the Smart Life app charts use), and the total the
 * socket has counted since it was installed.
 *
 * <p>The chart is styled by the theme through CSS classes ({@code .chart-plot-background},
 * {@code .axis}) and by the colour of the series, so a theme change repaints it without
 * rebuilding the card. The series colour is the accent of the theme.
 */
public final class EnergyChart extends VBox {

    private final CategoryAxis days = new CategoryAxis();
    private final NumberAxis kwh = new NumberAxis();
    private final XYChart.Series<String, Number> series = new XYChart.Series<>();
    private final Label total = new Label(" ");
    private String theme = Themes.AQUA;

    public EnergyChart() {
        days.setTickLabelGap(8);
        kwh.setForceZeroInRange(true);
        kwh.setLabel("кВт·ч");
        kwh.setTickLabelRotation(0);

        AreaChart<String, Number> chart = new AreaChart<>(days, kwh);
        chart.setLegendVisible(false);
        chart.setAnimated(false);
        chart.setMinWidth(320);
        chart.setMinHeight(140);
        chart.setPrefHeight(180);
        chart.setMaxWidth(Double.MAX_VALUE);
        chart.getStyleClass().add("energy-chart");
        chart.getData().add(series);

        Label heading = new Label("Энергия за 14 дней");
        heading.getStyleClass().add("section");
        total.getStyleClass().add("muted");
        total.setText("всего: —");

        getChildren().addAll(heading, chart, total);
        setSpacing(8);
        applyTheme(Themes.AQUA);
    }

    /** The daily values, oldest first. Keys are Tuya's yyyyMMdd, labels are shown as дд.мм. */
    public void setDays(List<DeviceStatistics.Point> points) {
        series.getData().clear();
        for (DeviceStatistics.Point point : points) {
            String time = point.time();
            // Tuya writes the day as yyyyMMdd, so the label is дд.мм
            String label = time.length() == 8
                    ? time.substring(6, 8) + "." + time.substring(4, 6) : time;
            series.getData().add(new XYChart.Data<>(label, point.kwh()));
        }
    }

    public void setTotal(double kwhTotal) {
        total.setText(String.format("всего с установки: %.1f кВт·ч", kwhTotal));
    }

    /**
     * Selects the theme of the card. The series colour is painted by the theme stylesheet
     * (the {@code .chart-series-area-*} rules), so a stylesheet swap repaints the chart and
     * nothing has to be set on the chart nodes here. In particular the series node is a
     * {@code Group} owned by the chart and does not exist until the first data point is
     * laid out, so touching it from a constructor would fail.
     */
    public void applyTheme(String theme) {
        this.theme = Themes.normalize(theme);
    }

    public void setStatus(String message) {
        total.setText(message);
    }

    /** A Region that keeps the chart in the card without letting it push the layout. */
    public Region chart() {
        return (Region) getChildren().get(1);
    }
}
