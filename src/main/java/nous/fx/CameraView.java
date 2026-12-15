package nous.fx;

import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.Tooltip;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.web.WebView;
import javafx.util.Duration;
import nous.Dirs;
import nous.tuya.TuyaClient;
import nous.video.StreamPlayer;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.function.Consumer;

/**
 * Live video of a camera, plus the PTZ pad, in JavaFX.
 *
 * <p>The picture is shown by a WebView that loads a page from {@link CameraPage}, which
 * publishes the decoded frames as an MJPEG stream on localhost. This is where the
 * "aqua glass" look gets its blur: the status bar is glass over the live frame, and
 * blur is only real inside the WebView.
 *
 * <p><b>Старт</b> and <b>Стоп</b> are separate buttons and the start button is disabled
 * while a stream runs, so stopping a stream is never a mystery. Pressing a direction
 * sends {@code ptz_control}, releasing sends {@code ptz_stop}: the camera moves only
 * while the DP is held, as in the Smart Life app. Only the four straight directions are
 * on the pad (0 up, 2 right, 4 down, 6 left), since the camera pans and tilts along the
 * two axes.
 */
public final class CameraView extends VBox {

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
    private final WebView web = new WebView();
    private final Button start = new Button("▶ Старт стрима");
    private final Button stop = new Button("■ Стоп стрима");
    private final Label status = new Label(" ");
    private final Timeline rate = new Timeline();

    private CameraPage page;
    private GridPane ptzPad;
    private String theme = Themes.AQUA;
    private int lastFrames;

    public CameraView(TuyaClient client, String deviceId, String deviceName, String ffmpeg,
                      boolean hasPtz, Consumer<String> log) {
        this.client = client;
        this.deviceId = deviceId;
        this.deviceName = deviceName;
        this.log = log;
        this.player = new StreamPlayer(client, deviceId, ffmpeg, this::push,
                message -> Platform.runLater(() -> log.accept(deviceName + ": " + message)));
        // Tuya signs the HLS playlist for one short session and its reader stops when the
        // camera stops pushing, so the live preview uses the continuously streaming RTSP
        player.setProtocol("rtsp");

        getStyleClass().add("card");
        setSpacing(12);

        start.getStyleClass().add("button-primary");
        start.setTooltip(new Tooltip("ffmpeg читает живой адрес Tuya (RTSP или HLS) и публикует кадры в WebView"));
        start.setOnAction(e -> {
            player.start();
            start.setDisable(true);
            stop.setDisable(false);
        });
        stop.getStyleClass().add("button-plain");
        stop.setTooltip(new Tooltip("Останавливает чтение: ffmpeg убивается, кадры в окно больше не приходят"));
        stop.setOnAction(e -> {
            player.stop();
            stop.setDisable(true);
            start.setDisable(false);
        });
        stop.setDisable(true);

        Button snapshot = new Button("Снимок кадра");
        snapshot.getStyleClass().add("button-plain");
        snapshot.setTooltip(new Tooltip("Сохранить последний кадр в папку данных приложения"));
        snapshot.setOnAction(e -> saveSnapshot());

        ComboBox<String> protocol = new ComboBox<>();
        protocol.getItems().addAll("RTSP", "HLS");
        protocol.getSelectionModel().select(0);
        protocol.setPrefWidth(90);
        protocol.setTooltip(new Tooltip("Протокол стрима: type=hls или type=rtsp (IoT Video Live Stream)"));
        protocol.setOnAction(e -> player.setProtocol(
                protocol.getSelectionModel().getSelectedIndex() == 0 ? "rtsp" : "hls"));

        ComboBox<String> size = new ComboBox<>();
        size.getItems().addAll("480 px", "720p", "1080p · native");
        size.getSelectionModel().select(0);
        size.setPrefWidth(140);
        size.setTooltip(new Tooltip("Размер кадра, который читает ffmpeg (Tuya отдаёт один поток 1080p)"));
        size.setOnAction(e -> player.setQuality(scaled(size.getSelectionModel().getSelectedIndex())));

        status.getStyleClass().add("muted");
        FlowPane bar = new FlowPane(10, 10);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.getChildren().addAll(start, stop, protocol, size, snapshot, status);

        Label live = new Label("RTSP · живой кадр");
        live.getStyleClass().addAll("chip", "chip-live");
        Label note = new Label("держите кнопку — камера движется, отпускаете — stop");
        note.getStyleClass().add("muted");
        FlowPane chips = new FlowPane(10, 10);
        chips.getChildren().addAll(live, note);

        // A WebView reports its preferred and minimum size from the page it loads, so a
        // ScrollPane (and the Scene, whose minimum size follows its content) inflates the page
        // in a feedback loop until the window grows and the frame is centered off-screen.
        // The minimum is pinned to zero, and the width comes from the scene, outside the loop.
        web.setMinWidth(0);
        web.setMaxWidth(Double.MAX_VALUE);
        web.setPrefWidth(640);
        web.setPrefHeight(340);
        web.setMinHeight(340);
        try {
            page = new CameraPage();
            web.getEngine().load(page.url(theme));
        } catch (Exception e) {
            log.accept(deviceName + ": локальный сервер видео не поднялся: " + e);
        }

        getChildren().addAll(bar, web, chips);
        ptzPad = hasPtz ? buildPtzPad() : null;

        status.setText("ffmpeg: " + (ffmpeg == null || ffmpeg.isBlank() ? "не найден" : ffmpeg));

        rate.setCycleCount(Timeline.INDEFINITE);
        rate.getKeyFrames().add(new KeyFrame(Duration.seconds(1), e -> updateStatus()));
        rate.play();
    }

    /** Decode sizes: 480 px width, 720p height, and the native frame of the stream. */
    private static int scaled(int index) {
        return switch (index) {
            case 0 -> 480;
            case 1 -> -720;
            default -> 0;
        };
    }

    /** The computed state of the page, for the checks: where the frame is and why it shows. */
    /**
     * Makes the video card as wide as the window gives it. The width source is the scene, not
     * the ScrollPane: a WebView reports its preferred size from the page it loads, and a
     * ScrollPane reports its preferred size from its content, so binding the page to the
     * ScrollPane feeds the width back into itself until the frame is centered outside the
     * window. The scene width comes from the window, outside that chain, so the page follows
     * the window. The offset is the sidebar (300) plus the padding of the card and the scroll.
     */
    public void bindWidth(javafx.beans.value.ObservableValue<Number> sceneWidth) {
        web.prefWidthProperty().bind(javafx.beans.binding.Bindings.createDoubleBinding(
                () -> Math.max(320, sceneWidth.getValue().doubleValue() - 348), sceneWidth));
        web.maxWidthProperty().bind(web.prefWidthProperty());
    }

    /**
     * The PTZ pad, kept as a node of its own. The video card has a fixed size, and a pad
     * inside it would make the card taller than the window, so the device card places the pad
     * under the live frame, in the part of the card that scrolls.
     */
    public javafx.scene.Node ptzPad() {
        return ptzPad;
    }

    public String diagnostics() {
        Object state = web.getEngine().executeScript("""
                (function () {
                  var f = document.getElementById('front');
                  var b = document.getElementById('back');
                  var s = document.querySelector('.stage');
                  return 'front src=' + (f.currentSrc || 'none')
                        + ' class=' + f.className
                        + ' size=' + getComputedStyle(f).width + 'x' + getComputedStyle(f).height
                        + ' opacity=' + getComputedStyle(f).opacity
                        + ' | back size=' + getComputedStyle(b).width + 'x' + getComputedStyle(b).height
                        + ' | body=' + document.body.className
                        + ' | stage=' + getComputedStyle(s).width + 'x' + getComputedStyle(s).height
                        + ' | inner=' + window.innerWidth + 'x' + window.innerHeight
                        + ' | dpr=' + window.devicePixelRatio
                        + ' | rect=' + Math.round(f.getBoundingClientRect().left) + ','
                        + Math.round(f.getBoundingClientRect().top) + ' '
                        + Math.round(f.getBoundingClientRect().width) + 'x'
                        + Math.round(f.getBoundingClientRect().height);
                })()""");
        return "web=" + Math.round(web.getWidth()) + "x" + Math.round(web.getHeight())
                + " bounds=" + Math.round(web.getLayoutBounds().getWidth()) + "x"
                + Math.round(web.getLayoutBounds().getHeight()) + " | " + state;
    }

    /** Starts decoding without a mouse click, so the stream can be checked offscreen. */
    public void startStream() {
        player.start();
        start.setDisable(true);
        stop.setDisable(false);
    }

    /** Called with the theme of the window: the glass colours of the page follow it. */
    public void applyTheme(String theme) {
        this.theme = Themes.normalize(theme);
        if (page != null) {
            web.getEngine().load(page.url(this.theme));
        }
    }

    /** Stops decoding and closes the local server, called when the device panel is replaced. */
    public void shutdown() {
        rate.stop();
        player.stop();
        web.prefWidthProperty().unbind();
        web.maxWidthProperty().unbind();
        if (page != null) {
            page.close();
            page = null;
        }
    }

    private void push(BufferedImage frame) {
        if (page != null) {
            page.push(frame);
        }
    }

    private void updateStatus() {
        int frames = player.frames();
        int perSecond = frames - lastFrames;
        lastFrames = frames;
        StringBuilder text = new StringBuilder("кадров: ").append(frames);
        text.append(" · ").append(player.protocol().toUpperCase());
        if (player.frameWidth() > 0) {
            text.append(" · ").append(player.frameWidth()).append("×").append(player.frameHeight());
        }
        if (player.nativeWidth() > 0) {
            text.append(" · native ").append(player.nativeWidth());
        }
        text.append(player.isRunning() ? " · " + Math.max(0, perSecond) + " кадр/с" : " · остановлено");
        status.setText(text.toString());
        start.setDisable(player.isRunning());
        stop.setDisable(!player.isRunning());
        if (page != null) {
            try {
                web.getEngine().executeScript("line('" + text + "')");
            } catch (Exception ignored) {
                // the page is not loaded yet
            }
        }
    }

    private void saveSnapshot() {
        BufferedImage image = player.lastFrame();
        if (image == null) {
            log.accept(deviceName + ": кадра ещё нет — снимок не сохранён");
            return;
        }
        try {
            Path dir = Dirs.snapshots();
            Files.createDirectories(dir);
            Path file = dir.resolve(deviceId + "-"
                    + DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").format(LocalDateTime.now()) + ".png");
            ImageIO.write(image, "png", file.toFile());
            log.accept(deviceName + ": снимок сохранён: " + file);
        } catch (Exception e) {
            log.accept(deviceName + ": снимок не сохранён: " + e);
        }
    }

    private void send(String code, Object value) {
        log.accept(deviceName + " ← " + code + " = " + value);
        new Thread(() -> {
            try {
                client.command(deviceId, code, value);
            } catch (Exception e) {
                Platform.runLater(() ->
                        log.accept(deviceName + ": ошибка команды " + code + ": " + e));
            }
        }, "ptz-" + code).start();
    }

    private GridPane buildPtzPad() {
        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(10);
        grid.setAlignment(Pos.CENTER);
        String[] glyphs = {"", "↑", "", "←", "■", "→", "", "↓", ""};
        int[] values = {-1, 0, -1, 6, -2, 2, -1, 4, -1};
        for (int i = 0; i < glyphs.length; i++) {
            int value = values[i];
            int row = i / 3, col = i % 3;
            if (value == -1) {
                // empty corner: the camera has no diagonal movement
                grid.add(new Region(), col, row);
                continue;
            }
            Button button = new Button(glyphs[i]);
            button.setPrefSize(56, 44);
            if (value == -2) {
                button.getStyleClass().add("ptz-stop");
                button.setTooltip(new Tooltip("Стоп (ptz_stop)"));
                button.setOnAction(e -> send("ptz_stop", true));
            } else {
                button.getStyleClass().add("ptz");
                button.setTooltip(new Tooltip(
                        "PTZ: " + DIRECTIONS[value] + " (ptz_control=" + value + ")"));
                button.addEventFilter(MouseEvent.MOUSE_PRESSED, e -> send("ptz_control", String.valueOf(value)));
                button.addEventFilter(MouseEvent.MOUSE_RELEASED, e -> send("ptz_stop", true));
            }
            grid.add(button, col, row);
        }
        return grid;
    }
}
