package nous.ui;

import nous.Config;

import javax.swing.*;
import java.awt.*;

/** Credentials editor. */
public final class SettingsDialog extends JDialog {

    private final Config config;
    private boolean saved;

    private final JComboBox<String> dataCenter = new JComboBox<>();
    private final JTextField clientId = new JTextField(28);
    private final JPasswordField clientSecret = new JPasswordField(28);
    private final JTextField accountUid = new JTextField(28);
    private final JTextField ffmpeg = new JTextField(28);

    public SettingsDialog(Window owner, Config config) {
        super(owner, "Настройки подключения", ModalityType.APPLICATION_MODAL);
        this.config = config;

        for (String[] dc : Config.DATA_CENTERS) {
            dataCenter.addItem(dc[0] + "  —  " + dc[1]);
        }
        for (int i = 0; i < Config.DATA_CENTERS.length; i++) {
            if (Config.DATA_CENTERS[i][1].equals(config.baseUrl)) {
                dataCenter.setSelectedIndex(i);
                break;
            }
        }
        clientId.setText(config.clientId);
        clientSecret.setText(config.clientSecret);
        accountUid.setText(config.accountUid);
        ffmpeg.setText(config.ffmpeg);

        JPanel form = new JPanel(new GridBagLayout());
        form.setBorder(BorderFactory.createEmptyBorder(16, 16, 8, 16));
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(4, 0, 4, 8);
        c.anchor = GridBagConstraints.WEST;
        c.fill = GridBagConstraints.HORIZONTAL;
        c.weightx = 1;

        addRow(form, c, 0, "Data Center", dataCenter);
        addRow(form, c, 1, "Access ID", clientId);
        addRow(form, c, 2, "Access Secret", clientSecret);
        addRow(form, c, 3, "UID аккаунта", accountUid);
        addRow(form, c, 4, "ffmpeg", ffmpeg);

        JCheckBox show = new JCheckBox("Показать секрет");
        show.addActionListener(e -> {
            if (show.isSelected()) {
                clientSecret.setEchoChar((char) 0);
            } else {
                clientSecret.setEchoChar('\u2022');
            }
        });
        c.gridy = 5;
        c.gridx = 1;
        c.weightx = 0;
        form.add(show, c);

        JLabel hint = new JLabel("<html><span style='color:#666'>Access ID / Secret: консоль Tuya &rarr; Cloud &rarr; ваш проект &rarr; Overview.<br>"
                + "UID аккаунта — необязательно, нужен если список устройств проекта пуст.<br>"
                + "ffmpeg — путь к ffmpeg.exe, если он не в PATH; нужен для окна видео.</span></html>");
        c.gridy = 6;
        c.gridx = 0;
        c.gridwidth = 2;
        c.weightx = 1;
        form.add(hint, c);

        JButton save = new JButton("Сохранить");
        JButton cancel = new JButton("Отмена");
        save.addActionListener(e -> onSave());
        cancel.addActionListener(e -> dispose());

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 8));
        buttons.add(cancel);
        buttons.add(save);
        getRootPane().setDefaultButton(save);

        setLayout(new BorderLayout());
        add(form, BorderLayout.CENTER);
        add(buttons, BorderLayout.SOUTH);
        pack();
        setLocationRelativeTo(owner);
    }

    private void addRow(JPanel form, GridBagConstraints c, int row, String label, JComponent field) {
        c.gridy = row;
        c.gridx = 0;
        c.gridwidth = 1;
        c.weightx = 0;
        form.add(new JLabel(label), c);
        c.gridx = 1;
        c.weightx = 1;
        form.add(field, c);
    }

    private void onSave() {
        String id = clientId.getText().trim();
        String secret = new String(clientSecret.getPassword()).trim();
        if (id.isBlank() || secret.isBlank()) {
            JOptionPane.showMessageDialog(this, "Access ID и Access Secret обязательны.",
                    "Проверьте данные", JOptionPane.WARNING_MESSAGE);
            return;
        }
        config.clientId = id;
        config.clientSecret = secret;
        config.baseUrl = Config.DATA_CENTERS[dataCenter.getSelectedIndex()][1];
        config.accountUid = accountUid.getText().trim();
        config.ffmpeg = ffmpeg.getText().trim();
        try {
            config.save();
            saved = true;
            dispose();
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, "Не удалось сохранить config.properties:\n" + ex.getMessage(),
                    "Ошибка", JOptionPane.ERROR_MESSAGE);
        }
    }

    public boolean saved() {
        return saved;
    }
}
