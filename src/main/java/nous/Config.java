package nous;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * Application settings. In the project folder they are in {@code config.properties}
 * next to the jar; a packaged app keeps them in its data directory (see {@link Dirs}).
 */
public final class Config {

    public static final String[][] DATA_CENTERS = {
            {"Central Europe", "https://openapi.tuyaeu.com"},
            {"Western Europe", "https://openapi-weaz.tuyaeu.com"},
            {"Western America", "https://openapi.tuyaus.com"},
            {"Eastern America", "https://openapi-ueaz.tuyaus.com"},
            {"China", "https://openapi.tuyacn.com"},
            {"India", "https://openapi.tuyain.com"},
    };

    public String clientId = "";
    public String clientSecret = "";
    public String baseUrl = DATA_CENTERS[0][1];
    /** UID of the linked app account, e.g. eu1234567890abcdXYZ. Optional. */
    public String accountUid = "";
    /** ffmpeg used to decode the camera stream. Optional: the app also looks in PATH. */
    public String ffmpeg = "";
    /** UI theme: {@code aqua} (light) or {@code graphite} (dark). */
    public String theme = "aqua";

    /** Where the settings are read from: the data directory, then the project folder. */
    private static Path existing() {
        Path inData = Dirs.data().resolve("config.properties");
        if (Files.isRegularFile(inData)) {
            return inData;
        }
        Path inProject = Path.of("config.properties");
        return Files.isRegularFile(inProject) ? inProject : inData;
    }

    public static Config load() {
        Config c = new Config();
        Path file = existing();
        if (!Files.isRegularFile(file)) {
            return c;
        }
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(file)) {
            p.load(in);
        } catch (IOException e) {
            return c;
        }
        c.clientId = p.getProperty("clientId", "");
        c.clientSecret = p.getProperty("clientSecret", "");
        c.baseUrl = p.getProperty("baseUrl", DATA_CENTERS[0][1]);
        c.accountUid = p.getProperty("accountUid", "");
        c.ffmpeg = p.getProperty("ffmpeg", "");
        c.theme = p.getProperty("theme", "aqua");
        return c;
    }

    public void save() throws IOException {
        Properties p = new Properties();
        p.setProperty("clientId", clientId);
        p.setProperty("clientSecret", clientSecret);
        p.setProperty("baseUrl", baseUrl);
        p.setProperty("accountUid", accountUid);
        p.setProperty("ffmpeg", ffmpeg);
        p.setProperty("theme", theme);
        Path dir = Dirs.data();
        Files.createDirectories(dir);
        try (OutputStream out = Files.newOutputStream(dir.resolve("config.properties"))) {
            p.store(out, "Nous Desktop - Tuya Cloud credentials. Keep this file private.");
        }
    }

    public boolean isComplete() {
        return !clientId.isBlank() && !clientSecret.isBlank();
    }

    public String dataCenterName() {
        for (String[] dc : DATA_CENTERS) {
            if (dc[1].equals(baseUrl)) {
                return dc[0];
            }
        }
        return baseUrl;
    }
}
