package nous.ui;

import nous.Dirs;
import nous.tuya.TuyaClient;
import nous.video.StreamPlayer;

import javax.imageio.ImageIO;
import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.function.Consumer;

/**
 * Live video of a camera, plus the PTZ pad for the direction data points.
 *
 * <p>Tuya gives out an HLS playlist and an RTSP address, so the frames are decoded by ffmpeg
 * through {@link StreamPlayer}; this panel receives the decoded pictures on a background
 * thread and paints them scaled to the panel. <b>Старт</b> and <b>Стоп</b> are separate
 * buttons, and the start button is disabled while a stream runs, so stopping is never a
 * mystery.
 *
 * <p>Pressing a direction button sends {@code ptz_control}, releasing sends
 * {@code ptz_stop} — the way the Smart Life app does it, since the camera moves only while
 * the DP is held.
 *
 * <p>The Tuya mapping of {@code ptz_control} is official
 * (<a href="https://developer.tuya.com/en/docs/iot/smart-camera-sp?id=K9gf48qapbl1n">
 * Standard Status Set</a>): 0 up, 1 upper right, 2 right, 3 lower right, 4 down,
 * 5 lower left, 6 left, 7 upper left. This camera pans and tilts along the two axes, so the
 * pad has the four straight directions (0, 2, 4, 6) and the diagonals are not on it.
 */
public final class VideoPanel extends JPanel {

    /** Official Tuya direction names of ptz_control, index = value. */
    private static final String[] DIRECTIONS = {
            "вверх", "вправо-вверх", "вправо", "вправо-вниз",
            "вниз", "влево-вниз", "влево", "влево-вверх",
    };

    private final TuyaClient client;
    private final String deviceId;
    private final String deviceName;
    private final Consumer<String> log;
    private final StreamPlayer player;
    private final VideoView view = new VideoView();
    private final JButton start = new JButton("▶ Старт стрима");
    private final JButton stop = new JButton("■ Стоп стрима");
    private final JComboBox<String> protocol = new JComboBox<>(new String[]{"HLS", "RTSP"});
    private final JComboBox<String> size = new JComboBox<>(new String[]{"480 px", "720p", "1080p · native"});
    private final JLabel status = new JLabel(" ");
    private final javax.swing.Timer rate;
    private int lastFrames;

    public VideoPanel(TuyaClient client, String deviceId, String deviceName,
                      String ffmpeg, boolean hasPtz, Consumer<String> log) {
        this.client = client;
        this.deviceId = deviceId;
        this.deviceName = deviceName;
        this.log = log;
        this.player = new StreamPlayer(client, deviceId, ffmpeg,
                image -> SwingUtilities.invokeLater(() -> view.show(image)), this::logLine);
        // Tuya signs the HLS playlist for one short session, and its reader stops when the
        // camera stops pushing, so the live preview uses the RTSP address, which streams
        // continuously. HLS stays in the box as the higher-resolution rendition.
        player.setProtocol("rtsp");
        protocol.setSelectedIndex(1);

        setLayout(new BorderLayout(0, 8));
        setBackground(Color.WHITE);

        // start and stop are separate buttons: a toggle whose pressed state is hard to read
        // leaves no way to tell the user how to stop a stream that is already running
        start.setToolTipText("ffmpeg читает живой адрес Tuya (RTSP или HLS) и рисует кадры в окне");
        start.addActionListener(e -> {
            player.start();
            start.setEnabled(false);
            stop.setEnabled(true);
        });
        stop.setToolTipText("Останавливает чтение: ffmpeg убивается, кадры в окно больше не приходят");
        stop.addActionListener(e -> {
            player.stop();
            stop.setEnabled(false);
            start.setEnabled(true);
        });
        stop.setEnabled(false);

        JButton snapshot = new JButton("Снимок кадра");
        snapshot.setToolTipText("Сохранить последний кадр в папку данных приложения");
        snapshot.addActionListener(e -> saveSnapshot());

        // Tuya's live stream API officially takes only the protocol (HLS or RTSP) and gives
        // back one address, so the size box is what ffmpeg decodes at, not a Tuya quality mode
        protocol.setToolTipText("Протокол стрима: type=hls или type=rtsp (IoT Video Live Stream)");
        protocol.addActionListener(e -> player.setProtocol(
                protocol.getSelectedIndex() == 1 ? "rtsp" : "hls"));

        size.setToolTipText("Размер кадра, который читает ffmpeg (Tuya отдаёт один поток 1080p)");
        size.addActionListener(e -> player.setQuality(scaled(size.getSelectedIndex())));

        JPanel bar = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        bar.add(start);
        bar.add(stop);
        bar.add(protocol);
        bar.add(size);
        bar.add(snapshot);
        bar.add(status);
        add(bar, BorderLayout.NORTH);

        add(view, BorderLayout.CENTER);

        if (hasPtz) {
            add(ptzPad(), BorderLayout.SOUTH);
        }

        status.setText("ffmpeg: " + (ffmpeg == null || ffmpeg.isBlank() ? "не найден" : ffmpeg));
        rate = new javax.swing.Timer(1000, e -> updateStatus());
        rate.setRepeats(true);
        rate.start();
    }

    /** Decode sizes: 480 px width, 720p height, and the native frame of the stream. */
    private static int scaled(int index) {
        return switch (index) {
            case 0 -> 480;
            case 1 -> -720;
            default -> 0;
        };
    }

    /** Starts decoding without a mouse click, so the panel can be checked offscreen. */
    public void startStream() {
        player.start();
        SwingUtilities.invokeLater(() -> {
            start.setEnabled(false);
            stop.setEnabled(true);
        });
    }

    /** Stops decoding without a mouse click. */
    public void stopStream() {
        player.stop();
        SwingUtilities.invokeLater(() -> {
            stop.setEnabled(false);
            start.setEnabled(true);
        });
    }

    public int frames() {
        return player.frames();
    }

    /** Stops decoding; called when the device panel is replaced. */
    public void shutdown() {
        rate.stop();
        player.stop();
    }

    // ------------------------------------------------------------------ ptz

    private JPanel ptzPad() {
        JPanel wrap = new JPanel(new FlowLayout(FlowLayout.CENTER, 8, 4));
        wrap.setBackground(Color.WHITE);
        JPanel grid = new JPanel(new GridLayout(3, 3, 4, 4));
        grid.setBackground(Color.WHITE);

        // the camera pans and tilts along the two axes only: up, down, left, right, so the
        // diagonal corners are left empty. Tuya's DP range does have diagonals (0..7), and
        // the mode ptz <направление> can still send them for testing
        String[] glyphs = {"", "↑", "", "←", "■", "→", "", "↓", ""};
        int[] values = {-1, 0, -1, 6, -2, 2, -1, 4, -1};
        for (int i = 0; i < glyphs.length; i++) {
            int value = values[i];
            if (value == -1) {
                // empty corner: the camera has no diagonal movement
                JLabel blank = new JLabel("");
                grid.add(blank);
                continue;
            }
            JButton button = new JButton(glyphs[i]);
            button.setMargin(new Insets(6, 16, 6, 16));
            if (value == -2) {
                button.setToolTipText("Стоп (ptz_stop)");
                button.addActionListener(e -> send("ptz_stop", true));
            } else {
                button.setToolTipText("PTZ: " + DIRECTIONS[value] + " (ptz_control=" + value + ")");
                button.addMouseListener(new java.awt.event.MouseAdapter() {
                    @Override
                    public void mousePressed(java.awt.event.MouseEvent e) {
                        send("ptz_control", String.valueOf(value));
                    }

                    @Override
                    public void mouseReleased(java.awt.event.MouseEvent e) {
                        send("ptz_stop", true);
                    }
                });
            }
            grid.add(button);
        }
        wrap.add(grid);
        JLabel note = new JLabel("держите кнопку — камера движется, отпускаете — stop");
        note.setForeground(new Color(0x777777));
        wrap.add(note);
        return wrap;
    }

    // ------------------------------------------------------------------ frames

    private void saveSnapshot() {
        BufferedImage image = view.frame();
        if (image == null) {
            logLine("кадра ещё нет — снимок не сохранён");
            return;
        }
        try {
            Path dir = Dirs.snapshots();
            Files.createDirectories(dir);
            Path file = dir.resolve(deviceId + "-"
                    + DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").format(LocalDateTime.now()) + ".png");
            ImageIO.write(image, "png", file.toFile());
            logLine("снимок сохранён: " + file);
        } catch (Exception e) {
            logLine("снимок не сохранён: " + e);
        }
    }

    private void updateStatus() {
        int frames = player.frames();
        int perSecond = frames - lastFrames;
        lastFrames = frames;
        StringBuilder text = new StringBuilder("  кадров: " + frames);
        text.append("  ·  ").append(player.protocol().toUpperCase());
        if (player.frameWidth() > 0) {
            text.append("  ·  ").append(player.frameWidth()).append("×").append(player.frameHeight());
        }
        if (player.nativeWidth() > 0) {
            text.append("  ·  native ").append(player.nativeWidth());
        }
        String running = player.isRunning() ? "  ·  " + Math.max(0, perSecond) + " кадр/с" : "  ·  остановлено";
        text.append(running);
        status.setText(text.toString());
        SwingUtilities.invokeLater(() -> {
            start.setEnabled(!player.isRunning());
            stop.setEnabled(player.isRunning());
        });
    }

    private void logLine(String message) {
        SwingUtilities.invokeLater(() -> log.accept(deviceName + ": " + message));
    }

    private void send(String code, Object value) {
        log.accept(deviceName + " ← " + code + " = " + value);
        new SwingWorker<Void, Void>() {
            String error;

            @Override
            protected Void doInBackground() {
                try {
                    client.command(deviceId, code, value);
                } catch (Exception e) {
                    error = e.toString();
                }
                return null;
            }

            @Override
            protected void done() {
                if (error != null) {
                    log.accept(deviceName + ": ошибка команды " + code + ": " + error);
                }
            }
        }.execute();
    }

    /** The picture area: paints the newest decoded frame, scaled and centered. */
    private static final class VideoView extends JComponent {
        private volatile BufferedImage frame;

        void show(BufferedImage image) {
            frame = image;
            repaint();
        }

        BufferedImage frame() {
            return frame;
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setColor(new Color(0x202020));
            g2.fillRect(0, 0, getWidth(), getHeight());
            BufferedImage image = frame;
            if (image == null) {
                g2.setColor(new Color(0x999999));
                g2.setFont(getFont().deriveFont(15f));
                String text = "стрим не запущен";
                FontMetrics fm = g2.getFontMetrics();
                g2.drawString(text, (getWidth() - fm.stringWidth(text)) / 2,
                        (getHeight() - fm.getHeight()) / 2 + fm.getAscent());
            } else {
                double scale = Math.min((double) getWidth() / image.getWidth(),
                        (double) getHeight() / image.getHeight());
                int w = Math.max(1, (int) (image.getWidth() * scale));
                int h = Math.max(1, (int) (image.getHeight() * scale));
                g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                        RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                g2.drawImage(image, (getWidth() - w) / 2, (getHeight() - h) / 2, w, h, null);
            }
            g2.dispose();
        }
    }
}
