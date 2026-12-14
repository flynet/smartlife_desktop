package nous.ui;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import nous.history.EnergyStore;
import nous.tuya.TuyaClient;
import nous.tuya.TuyaException;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Right-hand panel: builds controls from the device's own specification
 * (functions + value ranges) and pushes commands back to the cloud.
 */
public final class DeviceControlPanel extends JPanel {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final int LABEL_WIDTH = 150;

    private final TuyaClient client;
    private final Consumer<String> log;
    private final JsonNode device;
    private final String ffmpeg;

    private final JLabel title = new JLabel(" ");
    private final JLabel subtitle = new JLabel(" ");
    private final JPanel rows = new JPanel();
    private final JLabel hint = new JLabel(" ");
    private final JTabbedPane tabs = new JTabbedPane();
    private final EnergyStore store;
    private HistoryPanel historyPanel;
    private VideoPanel videoPanel;

    /** code -> updater that applies a status value without sending a command */
    private final Map<String, Consumer<JsonNode>> updaters = new LinkedHashMap<>();
    private boolean applyingStatus;

    public DeviceControlPanel(TuyaClient client, JsonNode device, String ffmpeg, Consumer<String> log) {
        this.client = client;
        this.device = device;
        this.ffmpeg = ffmpeg;
        this.log = log;
        this.store = new EnergyStore(device.path("id").asText());

        setLayout(new BorderLayout(0, 8));
        setBorder(new EmptyBorder(12, 16, 12, 16));

        title.setFont(title.getFont().deriveFont(Font.BOLD, 18f));
        subtitle.setFont(subtitle.getFont().deriveFont(Font.PLAIN, 12f));
        subtitle.setForeground(new Color(0x666666));
        hint.setFont(hint.getFont().deriveFont(Font.PLAIN, 12f));
        hint.setForeground(new Color(0x888888));

        JPanel header = new JPanel();
        header.setLayout(new BoxLayout(header, BoxLayout.Y_AXIS));
        header.add(title);
        header.add(Box.createVerticalStrut(2));
        header.add(subtitle);
        add(header, BorderLayout.NORTH);

        rows.setLayout(new BoxLayout(rows, BoxLayout.Y_AXIS));
        JScrollPane scroll = new JScrollPane(rows);
        scroll.setBorder(null);
        scroll.getVerticalScrollBar().setUnitIncrement(16);

        JPanel controlTab = new JPanel(new BorderLayout(0, 8));
        controlTab.add(scroll, BorderLayout.CENTER);
        controlTab.add(hint, BorderLayout.SOUTH);

        tabs.addTab("Управление", controlTab);
        add(tabs, BorderLayout.CENTER);

        title.setText(device.path("name").asText("Устройство"));
        subtitle.setText(device.path("id").asText("") + "   •   "
                + device.path("product_name").asText(device.path("category").asText("")));
    }

    public String deviceId() {
        return device.path("id").asText();
    }

    public String deviceName() {
        return device.path("name").asText("Устройство");
    }

    public void loadAsync() {
        hint.setText("Загрузка возможностей устройства…");
        new SwingWorker<Void, Void>() {
            JsonNode functions;
            JsonNode statusSpec;
            JsonNode status;
            String error;

            @Override
            protected Void doInBackground() {
                try {
                    JsonNode spec = client.specifications(deviceId());
                    functions = spec.path("functions");
                    statusSpec = spec.path("status");
                    status = client.status(deviceId());
                } catch (TuyaException e) {
                    error = e.toString();
                }
                return null;
            }

            @Override
            protected void done() {
                if (error != null) {
                    hint.setText("Ошибка: " + error);
                    log.accept("Не удалось загрузить " + deviceName() + ": " + error);
                    return;
                }
                buildRows(functions, statusSpec, status);
                buildHistory(statusSpec);
                buildVideo(functions, statusSpec);
                store.record(status, System.currentTimeMillis());
                hint.setText("Команды отправляются в Tuya Cloud и применяются на устройстве.");
            }
        }.execute();
    }

    public void refreshStatusAsync() {
        new SwingWorker<JsonNode, Void>() {
            String error;

            @Override
            protected JsonNode doInBackground() {
                try {
                    return client.status(deviceId());
                } catch (TuyaException e) {
                    error = e.toString();
                    return null;
                }
            }

            @Override
            protected void done() {
                if (error != null) {
                    hint.setText("Ошибка статуса: " + error);
                    return;
                }
                try {
                    JsonNode status = get();
                    applyStatus(status);
                    if (historyPanel != null) {
                        store.record(status, System.currentTimeMillis());
                        historyPanel.refresh();
                    }
                } catch (Exception ignored) {
                    // cancelled
                }
            }
        }.execute();
    }

    // ------------------------------------------------------------- building

    private void buildRows(JsonNode functions, JsonNode statusSpec, JsonNode status) {
        rows.removeAll();
        updaters.clear();

        // Every declared function is handled here (even when it has no control yet,
        // e.g. scene_data), so it never shows up again as a read-only reading.
        Set<String> declared = new HashSet<>();
        int controls = 0;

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
                JComponent control = switch (type) {
                    case "Boolean" -> booleanControl(code);
                    case "Integer" -> integerControl(code, values);
                    case "Enum" -> enumControl(code, values);
                    case "Json" -> jsonControl(code);
                    default -> null;
                };
                if (control != null) {
                    rows.add(row(name, code, control));
                    rows.add(Box.createVerticalStrut(6));
                    controls++;
                }
            }
        }

        if (controls == 0) {
            JLabel empty = new JLabel("Устройство не сообщило управляемых параметров.");
            empty.setForeground(new Color(0x777777));
            rows.add(empty);
        }

        // Read-only telemetry: anything the device reports but cannot be set
        // (power, voltage, current, energy, ...).
        int readings = 0;
        if (statusSpec != null && statusSpec.isArray()) {
            for (JsonNode st : statusSpec) {
                String code = st.path("code").asText("");
                if (code.isBlank() || declared.contains(code) || code.endsWith("_coe")) {
                    continue;
                }
                if (readings == 0) {
                    JLabel header = new JLabel("Показания");
                    header.setFont(header.getFont().deriveFont(Font.BOLD, 12f));
                    header.setForeground(new Color(0x555555));
                    header.setBorder(new EmptyBorder(14, 0, 6, 0));
                    rows.add(header);
                    JSeparator sep = new JSeparator();
                    sep.setMaximumSize(new Dimension(Integer.MAX_VALUE, 2));
                    rows.add(sep);
                    rows.add(Box.createVerticalStrut(6));
                }
                JsonNode values = parseValues(st.path("values"));
                String name = st.path("name").asText(code);
                JLabel reading = new JLabel("—");
                reading.setForeground(new Color(0x333333));
                updaters.put(code, v -> reading.setText(formatReading(values, v)));
                rows.add(row(name, code, reading));
                rows.add(Box.createVerticalStrut(4));
                readings++;
            }
        }

        rows.revalidate();
        rows.repaint();
        applyStatus(status);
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

    /** Adds the history tab for devices that report power and/or a cumulative energy counter. */
    private void buildHistory(JsonNode statusSpec) {
        if (historyPanel != null || statusSpec == null || !statusSpec.isArray()) {
            return;
        }
        Map<String, JsonNode> values = new LinkedHashMap<>();
        boolean reportable = false;
        for (JsonNode st : statusSpec) {
            String code = st.path("code").asText("");
            values.put(code, parseValues(st.path("values")));
            if ("add_ele".equals(code) || "cur_power".equals(code)) {
                reportable = true;
            }
        }
        if (!reportable) {
            return;
        }
        historyPanel = new HistoryPanel(client, deviceId(), store, values, log);
        tabs.addTab("История", historyPanel);
    }

    /**
     * Adds the video tab for cameras. The camera data points (flip, OSD, motion
     * sensitivity, PTZ) are what a camera declares, so the tab appears without naming a
     * particular device; the PTZ pad is added when the device has {@code ptz_control}.
     *
     * <p>The W5 camera declares its control points in {@code status}, not
     * {@code functions}, so both lists are collected.
     */
    private void buildVideo(JsonNode functions, JsonNode statusSpec) {
        if (videoPanel != null) {
            return;
        }
        Set<String> codes = new HashSet<>();
        for (JsonNode fn : functions) {
            codes.add(fn.path("code").asText(""));
        }
        for (JsonNode st : statusSpec) {
            codes.add(st.path("code").asText(""));
        }
        boolean camera = codes.contains("ptz_control") || codes.contains("basic_flip")
                || codes.contains("basic_osd") || codes.contains("motion_sensitivity");
        if (!camera) {
            return;
        }
        videoPanel = new VideoPanel(client, deviceId(), deviceName(), ffmpeg,
                codes.contains("ptz_control"), log);
        tabs.addTab("Видео", videoPanel);
    }

    /** Called when this panel is taken out of the window: the stream must stop decoding. */
    public void shutdown() {
        if (videoPanel != null) {
            videoPanel.shutdown();
        }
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

    private JPanel row(String name, String code, JComponent control) {
        JPanel row = new JPanel(new BorderLayout(12, 0));
        row.setBorder(new EmptyBorder(2, 0, 2, 0));
        JLabel label = new JLabel(name);
        label.setToolTipText(code);
        label.setPreferredSize(new Dimension(LABEL_WIDTH, 28));
        row.add(label, BorderLayout.WEST);
        row.add(control, BorderLayout.CENTER);
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 40));
        return row;
    }

    // ------------------------------------------------------------- controls

    private JComponent booleanControl(String code) {
        JToggleButton toggle = new JToggleButton("Выключено");
        toggle.setPreferredSize(new Dimension(160, 30));
        toggle.addActionListener(e -> {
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

    private JComponent integerControl(String code, JsonNode values) {
        int minValue = values.path("min").asInt(0);
        int maxValue = values.path("max").asInt(100);
        final int min = minValue;
        final int max = maxValue > minValue ? maxValue : minValue + 1;
        int scale = values.path("scale").asInt(0);
        String unit = values.path("unit").asText("");
        boolean percent = code.contains("bright") || code.contains("temp");

        JSlider slider = new JSlider(min, max);
        slider.setPreferredSize(new Dimension(320, 32));
        JLabel valueLabel = new JLabel(" ");
        valueLabel.setPreferredSize(new Dimension(90, 28));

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
            valueLabel.setText(text);
        };
        slider.addChangeListener(e -> sync.run());
        slider.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override
            public void mouseReleased(java.awt.event.MouseEvent e) {
                if (!applyingStatus) {
                    send(code, slider.getValue());
                }
            }
        });
        slider.addKeyListener(new java.awt.event.KeyAdapter() {
            @Override
            public void keyReleased(java.awt.event.KeyEvent e) {
                if (!applyingStatus && (e.getKeyCode() == java.awt.event.KeyEvent.VK_LEFT
                        || e.getKeyCode() == java.awt.event.KeyEvent.VK_RIGHT
                        || e.getKeyCode() == java.awt.event.KeyEvent.VK_UP
                        || e.getKeyCode() == java.awt.event.KeyEvent.VK_DOWN)) {
                    send(code, slider.getValue());
                }
            }
        });

        updaters.put(code, value -> {
            int v = value.isNumber() ? value.asInt() : parseIntSafe(value.asText(), slider.getValue());
            slider.setValue(Math.max(min, Math.min(max, v)));
            sync.run();
        });

        JPanel wrap = new JPanel(new BorderLayout(8, 0));
        wrap.add(slider, BorderLayout.CENTER);
        wrap.add(valueLabel, BorderLayout.EAST);
        return wrap;
    }

    private JComponent enumControl(String code, JsonNode values) {
        JComboBox<String> combo = new JComboBox<>();
        for (JsonNode option : values.path("range")) {
            combo.addItem(option.asText());
        }
        combo.setPreferredSize(new Dimension(220, 30));
        combo.addActionListener(e -> {
            Object selected = combo.getSelectedItem();
            if (!applyingStatus && selected != null) {
                send(code, selected.toString());
            }
        });
        updaters.put(code, value -> {
            String v = value.asText();
            if (!v.isBlank() && !v.equals(combo.getSelectedItem())) {
                combo.setSelectedItem(v);
            }
        });
        return combo;
    }

    /** Colour data points (colour_data / colour_data_v2) get a colour picker. */
    private JComponent jsonControl(String code) {
        if (!code.toLowerCase().contains("colour") && !code.toLowerCase().contains("color")) {
            return null;
        }
        JButton pick = new JButton("Выбрать цвет…");
        JPanel preview = new JPanel();
        preview.setPreferredSize(new Dimension(40, 24));
        preview.setBorder(BorderFactory.createLineBorder(new Color(0xCCCCCC)));

        pick.addActionListener(e -> {
            Color initial = preview.getBackground() == null ? Color.WHITE : preview.getBackground();
            Color chosen = JColorChooser.showDialog(this, "Цвет лампы", initial);
            if (chosen == null) {
                return;
            }
            preview.setBackground(chosen);
            sendColour(code, chosen);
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
                Color c = hsvToColor(node.path("h").asInt(), node.path("s").asInt(), node.path("v").asInt());
                preview.setBackground(c);
            }
        });

        JPanel wrap = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        wrap.add(pick);
        wrap.add(preview);
        return wrap;
    }

    private void sendColour(String code, Color c) {
        float[] hsv = Color.RGBtoHSB(c.getRed(), c.getGreen(), c.getBlue(), null);
        ObjectNode data = MAPPER.createObjectNode();
        data.put("h", Math.round(hsv[0] * 360f));
        data.put("s", Math.round(hsv[1] * 1000f));
        data.put("v", Math.round(hsv[2] * 1000f));
        send(code, data.toString());
    }

    private static Color hsvToColor(int h, int s, int v) {
        return Color.getHSBColor(
                Math.max(0f, Math.min(1f, h / 360f)),
                Math.max(0f, Math.min(1f, s / 1000f)),
                Math.max(0.05f, Math.min(1f, v / 1000f)));
    }

    // -------------------------------------------------------------- actions

    private void send(String code, Object value) {
        log.accept(deviceName() + " ← " + code + " = " + value);
        new SwingWorker<Void, Void>() {
            String error;

            @Override
            protected Void doInBackground() {
                try {
                    client.command(deviceId(), code, value);
                } catch (TuyaException e) {
                    error = e.toString();
                }
                return null;
            }

            @Override
            protected void done() {
                if (error != null) {
                    hint.setText("Ошибка команды: " + error);
                    log.accept("Ошибка команды " + code + ": " + error);
                }
            }
        }.execute();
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
