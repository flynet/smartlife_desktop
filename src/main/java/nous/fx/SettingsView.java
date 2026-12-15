package nous.fx;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.stage.Modality;
import javafx.stage.Stage;
import nous.Config;

/**
 * Credentials editor in JavaFX: Access ID / Secret, Data Center, the account UID,
 * ffmpeg, and the theme. The fields are the same as the Swing dialog; the theme token
 * is written to {@code config.properties} so the window opens in the theme the user chose.
 */
public final class SettingsView {

    private final Config config;
    private final Stage stage;

    private final ComboBox<String> dataCenter = new ComboBox<>();
    private final TextField clientId = new TextField();
    private final TextField clientSecret = new TextField();
    private final TextField accountUid = new TextField();
    private final TextField ffmpeg = new TextField();
    private final ComboBox<String> theme = new ComboBox<>();
    private final Label hint = new Label();
    /** Whether the secret field shows the real secret, not the dots. */
    private boolean secretVisible;

    public SettingsView(Stage owner, Config config, String currentTheme) {
        this.config = config;

        for (String[] dc : Config.DATA_CENTERS) {
            dataCenter.getItems().add(dc[0] + "  —  " + dc[1]);
        }
        for (int i = 0; i < Config.DATA_CENTERS.length; i++) {
            if (Config.DATA_CENTERS[i][1].equals(config.baseUrl)) {
                dataCenter.getSelectionModel().select(i);
                break;
            }
        }
        if (dataCenter.getSelectionModel().isEmpty()) {
            dataCenter.getSelectionModel().select(0);
        }
        clientId.setText(config.clientId);
        // the secret stays masked until «Показать секрет» is ticked
        clientSecret.setText(masked(config.clientSecret));
        accountUid.setText(config.accountUid);
        ffmpeg.setText(config.ffmpeg);
        theme.getItems().addAll("Aqua glass (светлая)", "Графит (тёмная)");
        theme.getSelectionModel().select(Themes.GRAPHITE.equals(currentTheme) ? 1 : 0);
        theme.setPrefWidth(220);

        CheckBox show = new CheckBox("Показать секрет");
        clientSecret.setPrefColumnCount(24);
        show.setOnAction(e -> {
            secretVisible = show.isSelected();
            clientSecret.setText(secretVisible ? config.clientSecret : masked(config.clientSecret));
        });
        GridPane form = new GridPane();
        form.getStyleClass().add("form");
        form.setHgap(12);
        form.setVgap(10);
        form.setPadding(new Insets(0));
        int row = 0;
        form.addRow(row++, label("Data Center"), dataCenter);
        form.addRow(row++, label("Access ID"), clientId);
        form.addRow(row++, label("Access Secret"), clientSecret);
        form.addRow(row++, label(""), show);
        form.addRow(row++, label("UID аккаунта"), accountUid);
        form.addRow(row++, label("ffmpeg"), ffmpeg);
        form.addRow(row++, label("Тема"), theme);

        hint.setText("Access ID / Secret: консоль Tuya → Cloud → ваш проект → Overview."
                + "   UID аккаунта — необязательно, нужен если список устройств проекта пуст."
                + "   ffmpeg — путь к ffmpeg.exe, если он не в PATH и не рядом с Nous.exe.");
        hint.getStyleClass().add("muted");
        hint.setWrapText(true);
        hint.setPrefWidth(520);

        Button save = new Button("Сохранить");
        save.getStyleClass().add("button-primary");
        Button cancel = new Button("Отмена");
        cancel.getStyleClass().add("button-plain");

        HBox buttons = new HBox(10, cancel, save);
        buttons.setAlignment(Pos.CENTER_RIGHT);
        buttons.getStyleClass().add("form-buttons");

        var root = new javafx.scene.layout.VBox(12, form, hint, buttons);
        root.getStyleClass().add("app");
        root.setPadding(new Insets(16));

        stage = new Stage();
        stage.initModality(Modality.APPLICATION_MODAL);
        if (owner != null) {
            stage.initOwner(owner);
        }
        stage.setTitle("Nous Desktop settings");
        stage.setScene(new Scene(root));
        // the dialog is a separate window, so it needs the stylesheet of the theme itself;
        // the main window's stylesheets do not reach it
        stage.getScene().getStylesheets().add(Themes.css(Themes.normalize(currentTheme)));
        stage.setResizable(false);
        save.setOnAction(e -> onSave());
        cancel.setOnAction(e -> stage.close());
    }

    private static Label label(String text) {
        Label l = new Label(text);
        l.setMinWidth(110);
        return l;
    }

    /** The secret with dots, so it is not shown on screen by default. */
    private static String masked(String secret) {
        return secret.isEmpty() ? "" : "•".repeat(Math.max(1, secret.length()));
    }

    private void onSave() {
        String id = clientId.getText().trim();
        // the masked field means "keep the stored secret"; the real value is only in the
        // field while «Показать секрет» is ticked
        String secret = secretVisible || !masked(config.clientSecret).equals(clientSecret.getText())
                ? clientSecret.getText().trim() : config.clientSecret;
        if (id.isBlank() || secret.isBlank()) {
            clientSecret.setText(config.clientSecret);
            hint.setText("Access ID и Access Secret обязательны: без них приложение не работает.");
            return;
        }
        config.clientId = id;
        config.clientSecret = secret;
        config.baseUrl = Config.DATA_CENTERS[dataCenter.getSelectionModel().getSelectedIndex()][1];
        config.accountUid = accountUid.getText().trim();
        config.ffmpeg = ffmpeg.getText().trim();
        config.theme = theme.getSelectionModel().getSelectedIndex() == 1 ? Themes.GRAPHITE : Themes.AQUA;
        try {
            config.save();
            stage.close();
        } catch (Exception e) {
            hint.setText("Не удалось сохранить config.properties: " + e.getMessage());
        }
    }

    /** Opens the dialog; onSaved runs after the fields are applied to the Config. */
    public void show(Runnable onSaved) {
        stage.show();
        if (onSaved != null) {
            onSaved.run();
        }
    }

    /** The dialog window, so the screenshot check can capture it. */
    public Stage stage() {
        return stage;
    }
}
