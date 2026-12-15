package nous.fx;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.ColorPicker;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.Slider;
import javafx.scene.control.ToggleButton;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import nous.history.EnergyStore;
import nous.tuya.TuyaClient;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.function.Consumer;

/**
 * The card of one device: controls built from the device's own specification (functions
 * and their value ranges) and the readings the device reports. Commands go back to the
 * cloud on a background thread, so the window stays responsive.
 *
 * <p>Control types follow the Tuya data point types: {@code Boolean} is a toggle,
 * {@code Integer} a slider with the unit and scale of the specification, {@code Enum} a
 * combo of the declared range, {@code Json} colour data points get a colour picker.
 * Anything the device reports but cannot be set is listed under «Показания».
 */
public final class DeviceView extends VBox {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final TuyaClient client;
    private final JsonNode device;
    private final String ffmpeg;
    private final Consumer<String> log;
    private final EnergyStore store;

    private final Label title = new Label(" ");
    private final Label subtitle = new Label(" ");
    private final Label online = new Label(" ");
    private final VBox controls = new VBox(8);
    private final VBox readings = new VBox(6);
    private final Label hint = new Label(" ");

    /** code → updater that applies a status value without sending a command */
    private final Map<String, Consumer<JsonNode>> updaters = new LinkedHashMap<>();
    private boolean applyingStatus;
    private CameraView camera;
    private EnergyChart energy;
    private boolean startPending;
    private javafx.beans.value.ObservableValue<Number> sceneWidth;
    private String theme = Themes.AQUA;

    public DeviceView(TuyaClient client, JsonNode device, String ffmpeg, Consumer<String> log) {
        this.client = client;
        this.device = device;
        this.ffmpeg = ffmpeg;
        this.log = log;
        this.store = new EnergyStore(device.path("id").asText());

        setSpacing(12);

        title.getStyleClass().add("section");
        subtitle.getStyleClass().add("muted");
        online.getStyleClass().addAll("chip", "chip-off");

        title.setText(device.path("name").asText("Устройство"));
        subtitle.setText(device.path("id").asText("") + "  ·  "
                + device.path("product_name").asText(device.path("category").asText("")));
        online.setText(device.path("online").asBoolean(false) ? "online" : "offline");
        online.getStyleClass().setAll("chip",
                device.path("online").asBoolean(false) ? "chip-on" : "chip-off");

        HBox header = new HBox(10, title, online);
        header.setAlignment(Pos.CENTER_LEFT);
        hint.getStyleClass().add("muted");

        controls.getStyleClass().add("row-list");
        readings.getStyleClass().add("row-list");

        getChildren().addAll(header, subtitle, controls, readings, hint);
    }

    public String deviceId() {
        return device.path("id").asText();
    }

    public String deviceName() {
        return device.path("name").asText("Устройство");
    }

    public void loadAsync() {
        hint.setText("Загрузка возможностей устройства…");
        async(() -> {
            JsonNode spec = client.specifications(deviceId());
            return new Object[]{spec.path("functions"), spec.path("status"), client.status(deviceId())};
        }, result -> {
            if (result == null) {
                return;
            }
            Object[] parts = (Object[]) result;
            JsonNode functions = (JsonNode) parts[0];
            JsonNode statusSpec = (JsonNode) parts[1];
            JsonNode status = (JsonNode) parts[2];
            buildRows(functions, statusSpec);
            buildCamera(functions, statusSpec);
            store.record(status, System.currentTimeMillis());
            applyStatus(status);
            hint.setText("Команды отправляются в Tuya Cloud и применяются на устройстве.");
        }, error -> hint.setText("Ошибка: " + error));
    }

    public void refreshStatusAsync() {
        async(() -> client.status(deviceId()), result -> {
            JsonNode status = (JsonNode) result;
            applyStatus(status);
            store.record(status, System.currentTimeMillis());
        }, error -> hint.setText("Ошибка статуса: " + error));
    }

    /** Stops decoding; called when this card is taken out of the window. */
    public void shutdown() {
        if (camera != null) {
            camera.shutdown();
        }
    }

    /** The page state of the camera card, printed by the checks. */
    public String diagnostics() {
        return camera != null ? camera.diagnostics() : "камеры ещё нет";
    }

    /** Starts the camera stream, used by the `--stream` check. */
    public void startStream() {
        if (camera != null) {
            camera.startStream();
        } else {
            // the specification is still loading, so the camera card does not exist yet
            startPending = true;
        }
    }

    public void applyTheme(String theme) {
        this.theme = Themes.normalize(theme);
        if (camera != null) {
            camera.applyTheme(theme);
        }
        if (energy != null) {
            energy.applyTheme(theme);
        }
    }

    // ------------------------------------------------------------- building

    private void buildRows(JsonNode functions, JsonNode statusSpec) {
        controls.getChildren().clear();
        readings.getChildren().clear();
        updaters.clear();

        // Every declared function is handled here (even when it has no control yet,
        // e.g. scene_data), so it never shows up again as a read-only reading.
        Set<String> declared = new HashSet<>();

        if (functions != null && functions.isArray()) {
            for (JsonNode fn : functions) {
                String code = fn.path("code").asText("");
                String type = fn.path("type").asText("");
                String name = fn.path("name").asText(code);
                if (code.isBlank() || type.isBlank()) {
                    continue;
                }
                declared.add(code);
                JsonNode values = parseValues(fn.path("values"));
                Node control = switch (type) {
                    case "Boolean" -> booleanControl(code);
                    case "Integer" -> integerControl(code, values);
                    case "Enum" -> enumControl(code, values);
                    case "Json" -> jsonControl(code);
                    default -> null;
                };
                if (control != null) {
                    controls.getChildren().add(row(name, code, control));
                }
            }
        }

        Label heading = new Label(controls.getChildren().isEmpty()
                ? "Устройство не сообщило управляемых параметров." : "Контролы");
        heading.getStyleClass().add(controls.getChildren().isEmpty() ? "muted" : "section");
        controls.getChildren().add(0, heading);

        // Read-only telemetry: anything the device reports but cannot be set
        // (power, voltage, current, energy, ...).
        boolean any = false;
        if (statusSpec != null && statusSpec.isArray()) {
            for (JsonNode st : statusSpec) {
                String code = st.path("code").asText("");
                if (code.isBlank() || declared.contains(code) || code.endsWith("_coe")) {
                    continue;
                }
                JsonNode values = parseValues(st.path("values"));
                String name = st.path("name").asText(code);
                Label reading = new Label("—");
                reading.getStyleClass().add("reading");
                updaters.put(code, value -> reading.setText(formatReading(values, value)));
                readings.getChildren().add(row(name, code, reading));
                any = true;
            }
        }
        if (any) {
            Label header = new Label("Показания");
            header.getStyleClass().add("section");
            readings.getChildren().add(0, header);
        }
    }

    private void buildCamera(JsonNode functions, JsonNode statusSpec) {
        Set<String> codes = new HashSet<>();
        for (JsonNode fn : functions) {
            codes.add(fn.path("code").asText(""));
        }
        for (JsonNode st : statusSpec) {
            codes.add(st.path("code").asText(""));
        }
        boolean isCamera = codes.contains("ptz_control") || codes.contains("basic_flip")
                || codes.contains("basic_osd") || codes.contains("motion_sensitivity");
        if (codes.contains("add_ele")) {
            buildEnergy();
        }
        if (!isCamera || camera != null) {
            return;
        }
        camera = new CameraView(client, deviceId(), deviceName(), ffmpeg,
                codes.contains("ptz_control"), log);
        // The live frame is the first thing a camera is used for, so the card goes under the
        // device header. Its WebView is a fixed 640×340, which keeps the page from growing:
        // the ScrollPane and the window lay out normally around a fixed-size card
        getChildren().add(2, camera);
        if (camera.ptzPad() != null) {
            getChildren().add(3, camera.ptzPad());
        }
        if (startPending) {
            startPending = false;
            camera.startStream();
        }
        if (sceneWidth != null) {
            camera.bindWidth(sceneWidth);
        }
    }

    /**
     * The energy card of a socket, built from Tuya's Device Data Statistics service. It goes
     * under the controls, above the readings, and fills in when the statistics answer.
     */
    private void buildEnergy() {
        if (energy != null) {
            return;
        }
        energy = new EnergyChart();
        energy.applyTheme(theme);
        int at = getChildren().indexOf(readings);
        getChildren().add(at < 0 ? getChildren().size() : at, energy);
        async(() -> {
            nous.tuya.DeviceStatistics stats =
                    new nous.tuya.DeviceStatistics(client, deviceId(), "add_ele");
            return new Object[]{stats.days(14), stats.total()};
        }, result -> {
            Object[] parts = (Object[]) result;
            energy.setDays((java.util.List<nous.tuya.DeviceStatistics.Point>) parts[0]);
            energy.setTotal((Double) parts[1]);
        }, error -> energy.setStatus("статистика недоступна: " + error));
    }

    /** Lets the video card take the width the window gives the card. */
    public void bindVideoWidth(javafx.beans.value.ObservableValue<Number> sceneWidth) {
        this.sceneWidth = sceneWidth;
        if (camera != null) {
            camera.bindWidth(sceneWidth);
        }
    }

    private Node row(String name, String code, Node control) {
        Label label = new Label(name);
        label.setTooltip(new javafx.scene.control.Tooltip(code));
        label.setMinWidth(190);
        HBox row = new HBox(12, label, control);
        row.setAlignment(Pos.CENTER_LEFT);
        row.getStyleClass().add("row");
        return row;
    }

    private JsonNode parseValues(JsonNode values) {
        if (values == null || values.isMissingNode() || values.isNull()) {
            return MAPPER.createObjectNode();
        }
        if (values.isTextual()) {
            try {
                return MAPPER.readTree(values.asText());
            } catch (Exception e) {
                return MAPPER.createObjectNode();
            }
        }
        return values;
    }

    /** Renders a read-only value using the unit/scale declared in the specification. */
    private static String formatReading(JsonNode values, JsonNode value) {
        if (value == null || value.isNull() || value.isMissingNode()) {
            return "—";
        }
        if (value.isBoolean()) {
            return value.asBoolean() ? "вкл" : "выкл";
        }
        if (value.isObject() || value.isArray()) {
            return value.toString();
        }
        String unit = values.path("unit").asText("");
        int scale = values.path("scale").asInt(0);
        String number;
        if (value.isNumber()) {
            if (values.path("label").isArray() && value.asInt() == 0) {
                // bitfield-style readings (e.g. fault) report 0 when nothing is wrong
                return unit.isBlank() ? "нет" : "нет " + unit;
            }
            if (scale > 0) {
                number = String.format("%." + Math.min(scale, 3) + "f", value.asDouble() / Math.pow(10, scale));
            } else {
                number = String.valueOf(value.asLong());
            }
        } else {
            number = value.asText("");
        }
        return unit.isBlank() ? number : number + " " + unit;
    }

    // ------------------------------------------------------------- controls

    private Node booleanControl(String code) {
        ToggleButton toggle = new ToggleButton("Выключено");
        toggle.getStyleClass().add("toggle");
        toggle.setOnAction(e -> {
            boolean on = toggle.isSelected();
            toggle.setText(on ? "Включено" : "Выключено");
            if (!applyingStatus) {
                send(code, on);
            }
        });
        updaters.put(code, value -> {
            boolean on = asBoolean(value);
            if (toggle.isSelected() != on) {
                toggle.setSelected(on);
                toggle.setText(on ? "Включено" : "Выключено");
            }
        });
        return toggle;
    }

    private Node integerControl(String code, JsonNode values) {
        int minValue = values.path("min").asInt(0);
        int maxValue = values.path("max").asInt(100);
        final int min = minValue;
        final int max = maxValue > minValue ? maxValue : minValue + 1;
        int scale = values.path("scale").asInt(0);
        String unit = values.path("unit").asText("");
        boolean percent = code.contains("bright") || code.contains("temp");

        Slider slider = new Slider(min, max, min);
        slider.setPrefWidth(320);
        slider.getStyleClass().add("slider");
        Label value = new Label(" ");
        value.getStyleClass().add("reading");

        Runnable sync = () -> {
            double shown = slider.getValue() / Math.pow(10, scale);
            String text;
            if (percent) {
                text = Math.round(slider.getValue() / 10.0) + " %";
            } else if (scale > 0) {
                text = String.format("%.1f %s", shown, unit).trim();
            } else {
                text = slider.getValue() + (unit.isBlank() ? "" : " " + unit);
            }
            value.setText(text);
        };
        slider.valueProperty().addListener((obs, old, now) -> sync.run());
        slider.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_RELEASED, e -> {
            if (!applyingStatus) {
                send(code, (int) slider.getValue());
            }
        });
        slider.setOnKeyReleased(e -> {
            switch (e.getCode()) {
                case LEFT, RIGHT, UP, DOWN -> {
                    if (!applyingStatus) {
                        send(code, (int) slider.getValue());
                    }
                }
                default -> {
                }
            }
        });

        updaters.put(code, value2 -> {
            int v = value2.isNumber() ? value2.asInt() : parseIntSafe(value2.asText(), (int) slider.getValue());
            slider.setValue(Math.max(min, Math.min(max, v)));
            sync.run();
        });

        HBox wrap = new HBox(10, slider, value);
        wrap.setAlignment(Pos.CENTER_LEFT);
        return wrap;
    }

    private Node enumControl(String code, JsonNode values) {
        ComboBox<String> combo = new ComboBox<>();
        for (JsonNode option : values.path("range")) {
            combo.getItems().add(option.asText());
        }
        combo.setPrefWidth(220);
        combo.setOnAction(e -> {
            String selected = combo.getSelectionModel().getSelectedItem();
            if (!applyingStatus && selected != null) {
                send(code, selected);
            }
        });
        updaters.put(code, value -> {
            String v = value.asText();
            if (!v.isBlank() && !v.equals(combo.getSelectionModel().getSelectedItem())) {
                combo.getSelectionModel().select(v);
            }
        });
        return combo;
    }

    /** Colour data points (colour_data / colour_data_v2) get a colour picker. */
    private Node jsonControl(String code) {
        if (!code.toLowerCase().contains("colour") && !code.toLowerCase().contains("color")) {
            return null;
        }
        ColorPicker picker = new ColorPicker(Color.web("#0BB4C9"));
        picker.setPrefWidth(170);
        picker.setOnAction(e -> {
            Color c = picker.getValue();
            ObjectNode data = MAPPER.createObjectNode();
            float[] hsb = java.awt.Color.RGBtoHSB(
                    (int) (c.getRed() * 255), (int) (c.getGreen() * 255), (int) (c.getBlue() * 255), null);
            data.put("h", Math.round(hsb[0] * 360f));
            data.put("s", Math.round(hsb[1] * 1000f));
            data.put("v", Math.round(hsb[2] * 1000f));
            send(code, data.toString());
        });
        updaters.put(code, value -> {
            JsonNode node = value;
            if (value.isTextual()) {
                try {
                    node = MAPPER.readTree(value.asText());
                } catch (Exception ignored) {
                    return;
                }
            }
            if (node.has("h") && node.has("s") && node.has("v")) {
                double h = node.path("h").asInt() / 360.0;
                double s = node.path("s").asInt() / 1000.0;
                double v = Math.max(0.05, node.path("v").asInt() / 1000.0);
                java.awt.Color c = java.awt.Color.getHSBColor((float) h, (float) s, (float) v);
                picker.setValue(Color.rgb(c.getRed(), c.getGreen(), c.getBlue()));
            }
        });
        return picker;
    }

    // -------------------------------------------------------------- actions

    private void send(String code, Object value) {
        log.accept(deviceName() + " ← " + code + " = " + value);
        new Thread(() -> {
            try {
                client.command(deviceId(), code, value);
            } catch (Exception e) {
                Platform.runLater(() -> {
                    hint.setText("Ошибка команды: " + e);
                    log.accept(deviceName() + ": ошибка команды " + code + ": " + e);
                });
            }
        }, "command-" + code).start();
    }

    private void applyStatus(JsonNode status) {
        if (status == null) {
            return;
        }
        applyingStatus = true;
        try {
            for (JsonNode item : status) {
                Consumer<JsonNode> updater = updaters.get(item.path("code").asText(""));
                if (updater != null) {
                    updater.accept(item.path("value"));
                }
            }
        } finally {
            applyingStatus = false;
        }
    }

    /** Runs a cloud call off the UI thread and hands the result back to the window. */
    private void async(Callable<Object> call, Consumer<Object> onDone, Consumer<String> onError) {
        new Thread(() -> {
            try {
                Object result = call.call();
                Platform.runLater(() -> onDone.accept(result));
            } catch (Exception e) {
                Platform.runLater(() -> onError.accept(String.valueOf(e)));
            }
        }, "nous-net").start();
    }

    private static boolean asBoolean(JsonNode value) {
        if (value.isBoolean()) {
            return value.asBoolean();
        }
        String s = value.asText("").trim();
        return s.equalsIgnoreCase("true") || s.equals("1");
    }

    private static int parseIntSafe(String s, int fallback) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Exception e) {
            return fallback;
        }
    }
}
