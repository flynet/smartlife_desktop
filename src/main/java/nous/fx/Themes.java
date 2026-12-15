package nous.fx;

/**
 * The two themes of the UI: {@code aqua} (light, "aqua glass") and {@code graphite}
 * (dark). A theme is one CSS file in the resources ({@code theme-aqua.css},
 * {@code theme-graphite.css}), and the same names are used in {@code config.properties}
 * and in the camera page's URL, so a token maps 1:1 between JavaFX CSS and the WebView.
 */
public final class Themes {

    public static final String AQUA = "aqua";
    public static final String GRAPHITE = "graphite";

    /** Any value that is not {@code graphite} is the light theme. */
    public static String normalize(String theme) {
        return GRAPHITE.equals(theme) ? GRAPHITE : AQUA;
    }

    /** The stylesheet of a theme, as a URL the Scene can add. */
    public static String css(String theme) {
        return Themes.class.getResource("/theme-" + normalize(theme) + ".css").toExternalForm();
    }

    private Themes() {
    }
}
