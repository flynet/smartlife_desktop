package nous.ui;

import com.fasterxml.jackson.databind.JsonNode;
import nous.Config;
import nous.tuya.TuyaClient;
import nous.tuya.TuyaException;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;

/** Main window: device list on the left, controls on the right. */
public final class MainFrame extends JFrame {

    private final Config config = Config.load();
    private TuyaClient client;

    private final DefaultListModel<DeviceItem> model = new DefaultListModel<>();
    private final JList<DeviceItem> deviceList = new JList<>(model);
    private final JPanel right = new JPanel(new BorderLayout());
    private final JLabel status = new JLabel("Готово");

    private DeviceControlPanel current;

    public MainFrame() {
        super("Nous Desktop — управление устройствами");
        setDefaultCloseOperation(EXIT_ON_CLOSE);
        setMinimumSize(new Dimension(900, 560));
        setSize(1060, 640);
        setLocationRelativeTo(null);

        deviceList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        deviceList.setFixedCellHeight(56);
        deviceList.setCellRenderer(new DeviceRenderer());
        deviceList.addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) {
                openSelected();
            }
        });

        JScrollPane listScroll = new JScrollPane(deviceList);
        listScroll.setPreferredSize(new Dimension(330, 0));
        listScroll.setBorder(null);

        JPanel left = new JPanel(new BorderLayout());
        JLabel leftTitle = new JLabel("Устройства");
        leftTitle.setFont(leftTitle.getFont().deriveFont(Font.BOLD, 14f));
        leftTitle.setBorder(new EmptyBorder(12, 14, 8, 14));
        left.add(leftTitle, BorderLayout.NORTH);
        left.add(listScroll, BorderLayout.CENTER);
        left.setBorder(BorderFactory.createMatteBorder(0, 0, 0, 1, new Color(0xDDDDDD)));

        right.setBackground(Color.WHITE);
        right.add(placeholder(), BorderLayout.CENTER);

        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, left, right);
        split.setDividerLocation(330);
        split.setContinuousLayout(true);

        add(toolbar(), BorderLayout.NORTH);
        add(split, BorderLayout.CENTER);

        status.setBorder(new EmptyBorder(4, 12, 4, 12));
        status.setFont(status.getFont().deriveFont(Font.PLAIN, 12f));
        status.setForeground(new Color(0x555555));
        add(status, BorderLayout.SOUTH);

        Timer refresh = new Timer(7000, e -> {
            if (current != null) {
                current.refreshStatusAsync();
            }
        });
        refresh.start();

        SwingUtilities.invokeLater(this::startup);
    }

    private JComponent toolbar() {
        JPanel bar = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 8));
        bar.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, new Color(0xDDDDDD)));

        JLabel title = new JLabel("Nous Desktop");
        title.setFont(title.getFont().deriveFont(Font.BOLD, 16f));
        bar.add(title);
        bar.add(Box.createHorizontalStrut(10));

        JButton refresh = new JButton("Обновить");
        refresh.addActionListener(e -> refreshDevices());
        bar.add(refresh);

        JButton settings = new JButton("Настройки");
        settings.addActionListener(e -> openSettings());
        bar.add(settings);

        JLabel dc = new JLabel(config.dataCenterName());
        dc.setForeground(new Color(0x777777));
        dc.setBorder(new EmptyBorder(0, 12, 0, 0));
        bar.add(dc);
        return bar;
    }

    private JComponent placeholder() {
        JPanel p = new JPanel(new GridBagLayout());
        p.setBackground(Color.WHITE);
        JLabel l = new JLabel("Выберите устройство слева");
        l.setForeground(new Color(0x999999));
        l.setFont(l.getFont().deriveFont(15f));
        p.add(l);
        return p;
    }

    private void startup() {
        if (!config.isComplete()) {
            openSettings();
            if (!config.isComplete()) {
                status.setText("Без Access ID и Secret работать не получится: Настройки → введите ключи проекта.");
                return;
            }
        }
        rebuildClient();
        refreshDevices();
    }

    private void rebuildClient() {
        client = new TuyaClient(config.baseUrl, config.clientId, config.clientSecret);
    }

    private void openSettings() {
        SettingsDialog dialog = new SettingsDialog(this, config);
        dialog.setVisible(true);
        if (dialog.saved()) {
            rebuildClient();
            refreshDevices();
        }
    }

    private void refreshDevices() {
        if (client == null) {
            return;
        }
        status.setText("Загружаю устройства…");
        new SwingWorker<List<DeviceItem>, Void>() {
            String error;

            @Override
            protected List<DeviceItem> doInBackground() {
                try {
                    JsonNode devices = client.listDevices(config.accountUid);
                    List<DeviceItem> items = new ArrayList<>();
                    for (JsonNode d : devices) {
                        items.add(new DeviceItem(d));
                    }
                    return items;
                } catch (TuyaException e) {
                    error = e.toString();
                    return List.of();
                }
            }

            @Override
            protected void done() {
                if (error != null) {
                    status.setText("Ошибка: " + error + "  —  проверьте ключи в «Настройки».");
                    return;
                }
                List<DeviceItem> items;
                try {
                    items = get();
                } catch (Exception e) {
                    status.setText("Ошибка загрузки списка: " + e.getMessage());
                    return;
                }
                DeviceItem selected = deviceList.getSelectedValue();
                model.clear();
                items.forEach(model::addElement);

                long online = items.stream().filter(DeviceItem::online).count();
                status.setText("Устройств: " + items.size() + ", онлайн: " + online
                        + "   •   " + config.dataCenterName());

                if (selected != null) {
                    for (int i = 0; i < model.size(); i++) {
                        if (model.get(i).id().equals(selected.id())) {
                            deviceList.setSelectedIndex(i);
                            break;
                        }
                    }
                } else if (!model.isEmpty()) {
                    deviceList.setSelectedIndex(0);
                }
            }
        }.execute();
    }

    private void openSelected() {
        DeviceItem item = deviceList.getSelectedValue();
        if (item == null) {
            return;
        }
        if (current != null) {
            current.shutdown();
        }
        current = new DeviceControlPanel(client, item.json(), config.ffmpeg, status::setText);
        right.removeAll();
        right.add(current, BorderLayout.CENTER);
        right.revalidate();
        right.repaint();
        current.loadAsync();
    }

    // ------------------------------------------------------------- records

    public record DeviceItem(JsonNode json) {
        public String id() {
            return json.path("id").asText("");
        }

        public String name() {
            return json.path("name").asText("Устройство");
        }

        public String product() {
            String p = json.path("product_name").asText("");
            if (p.isBlank()) {
                p = json.path("category").asText("");
            }
            return p;
        }

        public boolean online() {
            return json.path("online").asBoolean(false);
        }
    }

    private static final class DeviceRenderer extends DefaultListCellRenderer {
        @Override
        public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                      boolean isSelected, boolean cellHasFocus) {
            JLabel label = (JLabel) super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus);
            DeviceItem item = (DeviceItem) value;
            String dot = item.online() ? "●" : "○";
            String color = isSelected ? "#FFFFFF" : (item.online() ? "#2E7D32" : "#999999");
            label.setText("<html><div style='width:270px'><span style='color:" + color + "'>" + dot + "</span> "
                    + "<b>" + escape(item.name()) + "</b><br>"
                    + "<span style='color:" + (isSelected ? "#E8E8E8" : "#888888") + ";font-size:10px'>"
                    + escape(item.product()) + (item.online() ? "" : " · offline") + "</span></div></html>");
            label.setBorder(new EmptyBorder(4, 10, 4, 6));
            return label;
        }

        private static String escape(String s) {
            return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
        }
    }
}
