package nous.video;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

/**
 * The ffmpeg that decodes the camera stream. Java has no H.264/MPEG-TS decoder, so the
 * frames are taken from ffmpeg as a child process:
 * {@code ffmpeg -i <url> -an -vf fps=6,scale=480:-2 -c:v bmp -f image2 -update 1 frame.bmp},
 * which keeps the newest decoded picture in one BMP file that {@link StreamPlayer} polls.
 *
 * Lookup order: the {@code ffmpeg=} line in config.properties, {@code NOUS_FFMPEG},
 * ffmpeg next to the app, ffmpeg on PATH, the usual install folders, and the static build
 * that Python's imageio_ffmpeg ships.
 *
 * The process is started with the app folder as its working directory, so an ffmpeg that
 * outlives the app keeps that folder locked — {@code build.cmd} kills ffmpeg before it
 * removes {@code dist\Nous}.
 */
public final class Ffmpeg {

    private static final String[] KNOWN = {
            "D:/ffmpeg/bin/ffmpeg.exe",
            "C:/Program Files/PySceneDetect/ffmpeg.exe",
            "C:/Program Files/ffmpeg/bin/ffmpeg.exe",
            "/usr/bin/ffmpeg",
            "/usr/local/bin/ffmpeg",
    };

    private Ffmpeg() {
    }

    /** The first ffmpeg that exists, or {@code null} when there is none on this machine. */
    public static String find(String configured) {
        String direct = check(configured);
        if (direct != null) {
            return direct;
        }
        direct = check(System.getenv("NOUS_FFMPEG"));
        if (direct != null) {
            return direct;
        }
        String name = isWindows() ? "ffmpeg.exe" : "ffmpeg";
        Path nextToApp = Path.of(System.getProperty("user.dir"), name);
        if (Files.isExecutable(nextToApp)) {
            return nextToApp.toString();
        }
        String path = System.getenv("PATH");
        if (path != null) {
            for (String dir : path.split(File.pathSeparator)) {
                if (dir.isBlank()) {
                    continue;
                }
                Path candidate = Path.of(dir, name);
                if (Files.isExecutable(candidate)) {
                    return candidate.toString();
                }
            }
        }
        for (String hint : KNOWN) {
            Path candidate = Path.of(hint);
            if (Files.isExecutable(candidate)) {
                return candidate.toString();
            }
        }
        Path python = Path.of(System.getProperty("user.home"), "AppData", "Roaming", "Python");
        if (Files.isDirectory(python)) {
            try (Stream<Path> files = Files.walk(python, 7)) {
                for (Path f : files.filter(p -> p.getFileName().toString().startsWith("ffmpeg-win"))
                        .filter(p -> p.getFileName().toString().endsWith(".exe"))
                        .filter(Files::isExecutable)
                        .toList()) {
                    return f.toString();
                }
            } catch (Exception ignored) {
                // no python tree readable, keep looking
            }
        }
        return null;
    }

    private static String check(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        Path p = Path.of(value.trim());
        return Files.isExecutable(p) ? p.toString() : null;
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase().contains("win");
    }
}
