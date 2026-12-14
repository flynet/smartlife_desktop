package nous;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Where the app keeps its files: {@code config.properties} and {@code history/*.jsonl}.
 *
 * <p>Running from the project folder ({@code java -jar target\nous-desktop.jar}, the
 * headless modes) the files stay where they always were, next to the jar. A packaged
 * {@code .exe} is launched by double-click, its working directory is the installation
 * folder, which may be read-only, so its files go to the user's own data directory
 * ({@code %LOCALAPPDATA%\Nous}). The environment variable {@code NOUS_HOME} overrides
 * both, which is what {@code run.cmd} uses.
 */
public final class Dirs {

    private static final Path DATA = resolve();

    /** The folder holding {@code config.properties}. */
    public static Path data() {
        return DATA;
    }

    /** The folder holding the per-device {@code .jsonl} stores. */
    public static Path history() {
        return DATA.resolve("history");
    }

    /** The folder the camera snapshots are written to. */
    public static Path snapshots() {
        return DATA.resolve("snapshots");
    }

    private static Path resolve() {
        String override = System.getenv("NOUS_HOME");
        if (override != null && !override.isBlank()) {
            return Path.of(override);
        }
        if (Files.isRegularFile(Path.of("config.properties"))) {
            // the app is run from the project folder: keep the files where they already are
            return Path.of(".");
        }
        String local = System.getenv("LOCALAPPDATA");
        return local == null || local.isBlank()
                ? Path.of(System.getProperty("user.home"), ".nous")
                : Path.of(local, "Nous");
    }

    private Dirs() {
    }
}
