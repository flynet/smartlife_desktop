package nous.fx;

import com.fasterxml.jackson.databind.JsonNode;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.control.ScrollPane;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.PixelReader;
import javafx.scene.image.WritableImage;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.stage.Stage;
import javafx.util.Duration;
import nous.Config;
import nous.tuya.TuyaClient;

import java.awt.image.BufferedImage;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import javax.imageio.ImageIO;

/**
 * The JavaFX window: device list on the left, cards on the right, one status line at
 * the bottom. Styling is one CSS file per theme ({@code theme-aqua.css},
 * {@code theme-graphite.css}), and the toggle in the sidebar switches the window between
 * the light «aqua glass» and the dark «graphite» theme; the choice is stored in
 * {@code config.properties}.
 *
 * <p>The Tuya client, ffmpeg decoding and the local MJPEG page of the camera are the same
 * code the Swing window used; this class only replaces the widgets.
 */
public final class FxApp extends Application {

    private final Config config = Config.load();
    private TuyaClient client;
    private Scene scene;
    private final ListView<JsonNode> deviceList = new ListView<>();
    private final VBox content = new VBox(12);
    private final Label status = new Label("Готово");
    private final Label deviceCount = new Label(" ");
    private final Timeline poll = new Timeline();
    private ScrollPane scroll;

    private DeviceView current;
    private Stage stage;
    private String theme = Themes.normalize(config.theme);

    @Override
    public void start(Stage stage) {
        this.stage = stage;
        BorderPane root = new BorderPane();
        root.getStyleClass().add("app");

        root.setLeft(sidebar());
        root.setCenter(center());
        root.setBottom(bar());

        scene = new Scene(root, 1080, 700);
        scene.getStylesheets().add(Themes.css(theme));
        // Ctrl+T = theme, Ctrl+S = save a snapshot of the scene: the screenshot script
        // needs deterministic captures of both themes, without window coordinates.
        scene.addEventHandler(KeyEvent.KEY_PRESSED, e -> {
            if (!e.isControlDown()) {
                return;
            }
            if (e.getCode() == KeyCode.T) {
                setTheme(Themes.GRAPHITE.equals(theme) ? Themes.AQUA : Themes.GRAPHITE);
            } else if (e.getCode() == KeyCode.S) {
                save("fx-app-" + theme + ".png");
            }
        });
        stage.setScene(scene);
        stage.setTitle("Nous Desktop");
        stage.setMinWidth(900);
        stage.setMinHeight(560);
        stage.show();

        poll.setCycleCount(Timeline.INDEFINITE);
        poll.getKeyFrames().add(new KeyFrame(Duration.seconds(7), e -> {
            if (current != null) {
                current.refreshStatusAsync();
            }
        }));
        poll.play();

        startup();

        // --shots: save a snapshot of both themes and exit. A screenshot script cannot rely
        // on keystrokes (the window may not hold keyboard focus), and scene snapshots do not
        // need window coordinates, so the checks are driven from inside the app.
        if (getParameters().getNamed().get("shots") != null) {
            final SettingsView[] dialog = new SettingsView[1];
            Timeline shots = new Timeline(
                    new KeyFrame(Duration.seconds(10), e -> setTheme(Themes.AQUA)),
                    new KeyFrame(Duration.seconds(13), e -> save("fx-app-aqua.png")),
                    // the settings dialog is its own window with its own scene, so it is
                    // captured by its scene; once per theme
                    new KeyFrame(Duration.seconds(13.5), e -> {
                        dialog[0] = new SettingsView(stage, config, theme);
                        dialog[0].show(null);
                    }),
                    new KeyFrame(Duration.seconds(14.5), e ->
                            saveScene(dialog[0].stage().getScene(), "fx-app-settings-aqua.png")),
                    new KeyFrame(Duration.seconds(15), e -> dialog[0].stage().close()),
                    new KeyFrame(Duration.seconds(15.5), e -> setTheme(Themes.GRAPHITE)),
                    new KeyFrame(Duration.seconds(17.5), e -> save("fx-app-graphite.png")),
                    new KeyFrame(Duration.seconds(18), e -> {
                        dialog[0] = new SettingsView(stage, config, theme);
                        dialog[0].show(null);
                    }),
                    new KeyFrame(Duration.seconds(19), e ->
                            saveScene(dialog[0].stage().getScene(), "fx-app-settings-graphite.png")),
                    new KeyFrame(Duration.seconds(19.5), e -> {
                        dialog[0].stage().close();
                        System.out.println("page state: " + current.diagnostics());
                    }),
                    new KeyFrame(Duration.seconds(20), e -> {
                        scroll.setVvalue(0.0);
                        stage.toFront();
                    }),
                    new KeyFrame(Duration.seconds(21), e -> saveScreen("fx-app-screen-video.png")),
                    // the PTZ pad sits under the live frame, so the check needs the content
                    // scrolled a third of the way down
                    new KeyFrame(Duration.seconds(22), e -> scroll.setVvalue(0.35)),
                    new KeyFrame(Duration.seconds(23), e -> saveScreen("fx-app-screen-pad.png")),
                    // the rows of controls are below the video card, so a check of their
                    // labels needs the content scrolled to them
                    new KeyFrame(Duration.seconds(24), e -> scroll.setVvalue(1.0)),
                    new KeyFrame(Duration.seconds(25), e -> saveScreen("fx-app-screen-controls.png")),
                    new KeyFrame(Duration.seconds(27), e -> Platform.exit()));
            shots.play();
        }
    }

    private Node sidebar() {
        Label appTitle = new Label("Nous");
        appTitle.getStyleClass().add("title");
        Label devices = new Label("Устройства");
        devices.getStyleClass().add("section");

        deviceList.getStyleClass().add("list-view");
        deviceList.setPrefWidth(300);
        VBox.setVgrow(deviceList, javafx.scene.layout.Priority.ALWAYS);
        deviceList.setCellFactory(view -> new ListCell<>() {
            @Override
            protected void updateItem(JsonNode item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setText("");
                    setGraphic(null);
                    return;
                }
                Label name = new Label(item.path("name").asText("Устройство"));
                name.getStyleClass().add("device-name");
                Label meta = new Label(item.path("product_name").asText(
                        item.path("category").asText("")) + (item.path("online").asBoolean(false)
                        ? "" : " · offline"));
                meta.getStyleClass().add("muted");
                Label dot = new Label(item.path("online").asBoolean(false) ? "●" : "○");
                dot.getStyleClass().add(item.path("online").asBoolean(false) ? "dot-on" : "dot-off");
                setGraphic(new HBox(8, dot, new VBox(2, name, meta)));
            }
        });
        deviceList.getSelectionModel().selectedItemProperty().addListener((obs, old, now) -> {
            if (now != null) {
                openSelected(now);
            }
        });

        Button refresh = new Button("Обновить список");
        refresh.getStyleClass().add("button-plain");
        refresh.setOnAction(e -> refreshDevices());

        Button settings = new Button("Настройки");
        settings.getStyleClass().add("button-plain");
        settings.setOnAction(e -> openSettings());

        Button themeButton = new Button("Тема: aqua ⇄ graphite");
        themeButton.getStyleClass().add("button-plain");
        themeButton.setOnAction(e -> setTheme(Themes.GRAPHITE.equals(theme) ? Themes.AQUA : Themes.GRAPHITE));

        Label dataCenter = new Label(config.dataCenterName());
        dataCenter.getStyleClass().add("muted");

        Region spacer = new Region();
        VBox.setVgrow(spacer, javafx.scene.layout.Priority.ALWAYS);

        VBox sidebar = new VBox(12, appTitle, devices, deviceList, refresh, settings, themeButton, spacer, dataCenter);
        sidebar.getStyleClass().add("sidebar");
        // the sidebar is fixed: the video card sizes itself from the window width, so the
        // width the window gives the card must not depend on the labels of the list
        sidebar.setPrefWidth(300);
        sidebar.setMinWidth(300);
        sidebar.setMaxWidth(300);
        return sidebar;
    }

    private Node center() {
        content.getStyleClass().add("content");
        content.setPadding(new Insets(16));

        Label placeholder = new Label("Выберите устройство слева");
        placeholder.getStyleClass().add("placeholder");
        content.getChildren().add(placeholder);

        ScrollPane scroll = new ScrollPane(content);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.getStyleClass().add("content-scroll");
        this.scroll = scroll;
        return scroll;
    }

    private Node bar() {
        status.getStyleClass().add("muted");
        deviceCount.getStyleClass().add("muted");
        FlowPane bar = new FlowPane(16, 0, status, deviceCount);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.getStyleClass().add("statusbar");
        BorderPane.setMargin(bar, new Insets(10, 16, 12, 16));
        return bar;
    }

    // ------------------------------------------------------------- startup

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
        SettingsView view = new SettingsView(scene == null ? null : (Stage) scene.getWindow(), config, theme);
        view.show(() -> {
            if (config.isComplete()) {
                rebuildClient();
                refreshDevices();
            }
            setTheme(Themes.normalize(config.theme));
        });
    }

    private void refreshDevices() {
        if (client == null) {
            return;
        }
        status.setText("Загружаю устройства…");
        async(() -> client.listDevices(config.accountUid), result -> {
            List<JsonNode> items = new ArrayList<>();
            for (JsonNode d : (JsonNode) result) {
                items.add(d);
            }
            JsonNode selected = deviceList.getSelectionModel().getSelectedItem();
            deviceList.getItems().setAll(items);
            long online = items.stream().filter(d -> d.path("online").asBoolean(false)).count();
            deviceCount.setText("устройств: " + items.size() + " · онлайн: " + online
                    + " · " + config.dataCenterName());
            status.setText("Список устройств загружен");
            if (selected != null) {
                for (int i = 0; i < items.size(); i++) {
                    if (items.get(i).path("id").asText("").equals(selected.path("id").asText(""))) {
                        deviceList.getSelectionModel().select(i);
                        return;
                    }
                }
            }
            if (!items.isEmpty()) {
                // --select=PTZ picks the camera for the screenshot checks; a normal launch
                // has no such argument and selects the first device
                String wanted = getParameters().getNamed().get("select");
                int index = 0;
                if (wanted != null) {
                    // a number is the position in the list, which is how a check picks a
                    // device whose name is Cyrillic: command-line arguments do not survive
                    // that spelling, so the position is the reliable key
                    if (wanted.matches("\\d+")) {
                        index = Math.min(items.size() - 1, Integer.parseInt(wanted));
                    } else {
                        for (int i = 0; i < items.size(); i++) {
                            if (items.get(i).path("name").asText("").contains(wanted)
                                    || items.get(i).path("id").asText("").contains(wanted)) {
                                index = i;
                                break;
                            }
                        }
                    }
                }
                deviceList.getSelectionModel().select(index);
            }
        }, error -> status.setText("Ошибка: " + error + "  —  проверьте ключи в «Настройки»."));
    }

    private void openSelected(JsonNode device) {
        if (current != null) {
            current.shutdown();
            current = null;
        }
        content.getChildren().clear();
        current = new DeviceView(client, device, config.ffmpeg, this::setStatus);
        current.applyTheme(theme);
        content.getChildren().add(current);
        current.loadAsync();
        current.bindVideoWidth(scene.widthProperty());
        if (getParameters().getNamed().get("stream") != null) {
            current.startStream();
        }
    }

    // ---------------------------------------------------------------- theme

    private void setTheme(String newTheme) {
        theme = Themes.normalize(newTheme);
        scene.getStylesheets().setAll(Themes.css(theme));
        config.theme = theme;
        try {
            config.save();
        } catch (Exception e) {
            setStatus("Не удалось сохранить тему: " + e.getMessage());
        }
        if (current != null) {
            current.applyTheme(theme);
        }
    }

    /**
     * Captures the real pixels of the window, not the scene. The WebView paints through
     * WebKit's compositing layers, which {@code scene.snapshot} can miss, so a check of the
     * live picture needs a screen grab: JavaFX reports window bounds in scaled units, so
     * the system DPI factor converts them to the screen rectangle.
     */
    private void saveScreen(String name) {
        try {
            double scale = java.awt.Toolkit.getDefaultToolkit().getScreenResolution() / 96.0;
            java.awt.Rectangle rect = new java.awt.Rectangle(
                    (int) Math.round(stage.getX() * scale),
                    (int) Math.round(stage.getY() * scale),
                    (int) Math.round(stage.getWidth() * scale),
                    (int) Math.round(stage.getHeight() * scale));
            BufferedImage screen = new java.awt.Robot().createScreenCapture(rect);
            File out = new File(System.getProperty("java.io.tmpdir"), name);
            ImageIO.write(screen, "png", out);
            System.out.println("screen shot " + out.getAbsolutePath()
                    + " rect=" + rect + " scale=" + scale);
        } catch (Exception e) {
            System.out.println("screen shot failed: " + e);
        }
    }

    private void setStatus(String text) {
        Platform.runLater(() -> status.setText(text));
    }

    /** Writes the scene to a PNG in the temp dir, no screen coordinates involved. */
    private void save(String name) {
        saveScene(scene, name);
    }

    /** The same snapshot for any scene, e.g. the settings dialog's own. */
    private void saveScene(Scene target, String name) {
        int w = (int) target.getWidth();
        int h = (int) target.getHeight();
        WritableImage img = target.snapshot(null);
        PixelReader reader = img.getPixelReader();
        int[] pixels = new int[w * h];
        reader.getPixels(0, 0, w, h, PixelFormat.getIntArgbPreInstance(), pixels, 0, w);
        BufferedImage image = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, w, h, pixels, 0, w);
        File out = new File(System.getProperty("java.io.tmpdir"), name);
        try {
            ImageIO.write(image, "png", out);
            System.out.println("saved " + out.getAbsolutePath());
        } catch (Exception e) {
            System.out.println("snapshot failed: " + e);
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

    public static void main(String[] args) {
        launch(args);
    }
}
