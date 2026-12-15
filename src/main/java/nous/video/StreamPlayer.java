package nous.video;

import nous.tuya.TuyaClient;

import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.Comparator;
import java.util.function.Consumer;
import javax.imageio.ImageIO;

/**
 * Live frames of a camera. Tuya hands out an HLS playlist whose segments are encrypted
 * MPEG-TS, and Java has no H.264 decoder, so ffmpeg is run as a child process:
 * {@code ffmpeg -i <url> -an -vf fps=6,scale=480:-2 -c:v bmp -f image2 -update 1 frame.bmp}.
 * ffmpeg reloads the live playlist itself, so it keeps writing the newest picture into one
 * file; this class polls that file and hands every new picture to the caller.
 *
 * <p>BMP, not PNG: encoding a 1080p PNG costs about 0.3 s per frame, which throttles ffmpeg
 * to a tenth of realtime speed, while BMP is a plain memcpy. ImageIO reads both.
 *
 * <p>Writing pictures to a file (not to a pipe) is deliberate: ffmpeg buffers its stdout,
 * and the first frames reach a pipe only after a megabyte has piled up, which is exactly
 * the delay a live preview cannot afford.
 *
 * <p>Tuya signs the playlist for one session, so {@link #start()} re-allocates the address
 * and every restart of ffmpeg inside the running session asks for a fresh address.
 */
public final class StreamPlayer {

    /**
     * Tuya's streaming host answers ffmpeg's default agent ({@code Lavf/…}) with an error
     * body, and ffmpeg reports it as "invalid data". The app's own HTTP requests pass, so
     * ffmpeg is given a normal browser agent.
     */
    private static final String USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36";

    private final TuyaClient client;
    private final String deviceId;
    private final String ffmpeg;
    private final Consumer<BufferedImage> onFrame;
    private final Consumer<String> onLog;

    private volatile boolean running;
    private volatile int frames;
    private volatile int width;
    private volatile int height;
    private volatile int nativeWidth;
    private volatile int scaleWidth = 480;
    private volatile String type = "hls";
    private volatile BufferedImage last;
    private volatile Process process;

    /**
     * @param ffmpeg path to ffmpeg, or {@code null} to look it up with {@link Ffmpeg#find}.
     */
    public StreamPlayer(TuyaClient client, String deviceId, String ffmpeg,
                        Consumer<BufferedImage> onFrame, Consumer<String> onLog) {
        this.client = client;
        this.deviceId = deviceId;
        this.ffmpeg = ffmpeg;
        this.onFrame = onFrame;
        this.onLog = onLog;
    }

    public boolean isRunning() {
        return running;
    }

    /** Frames read so far, so the panel can show the real rate. */
    public int frames() {
        return frames;
    }

    public int frameWidth() {
        return width;
    }

    public int frameHeight() {
        return height;
    }

    /** The width of the stream ffmpeg reports when it decodes with no scaling. */
    public int nativeWidth() {
        return nativeWidth;
    }

    /** The newest decoded picture, so a caller can compare frames. */
    public BufferedImage lastFrame() {
        return last;
    }

    public int quality() {
        return scaleWidth;
    }

    /** The protocol Tuya's address is asked for: {@code hls} or {@code rtsp}. */
    public String protocol() {
        return type;
    }

    /**
     * Changes the protocol of the address ffmpeg reads. Tuya's official values are
     * {@code hls} and {@code rtsp}; the running ffmpeg is killed and the session loop asks
     * Tuya for the address of the new protocol.
     */
    public void setProtocol(String protocol) {
        if (protocol.equalsIgnoreCase(type)) {
            return;
        }
        type = protocol;
        Process p = process;
        if (p != null) {
            p.destroyForcibly();
        }
    }

    /**
     * Changes the decode size. 0 is the native frame of the stream, a positive width scales
     * to that width, a negative number is a height ({@code -720} is 720p). The running
     * ffmpeg is killed, and the session loop starts it again with the new filter.
     */
    public void setQuality(int pixels) {
        if (pixels == scaleWidth) {
            return;
        }
        scaleWidth = pixels;
        Process p = process;
        if (p != null) {
            p.destroyForcibly();
        }
    }

    public void start() {
        if (running) {
            return;
        }
        running = true;
        frames = 0;
        Thread worker = new Thread(this::session, "stream-" + deviceId);
        worker.setDaemon(true);
        worker.start();
    }

    public void stop() {
        running = false;
        Process p = process;
        if (p != null) {
            p.destroyForcibly();
        }
    }

    /** One reader session: ffmpeg is started, watched, and restarted as long as running. */
    private void session() {
        String executable = ffmpeg != null && !ffmpeg.isBlank() ? ffmpeg : Ffmpeg.find(null);
        if (executable == null) {
            onLog.accept("ffmpeg не найден: стрим не читается. Укажите путь к ffmpeg.exe в ffmpeg= (Настройки).");
            running = false;
            return;
        }
        while (running) {
            Path folder = null;
            Process p = null;
            try {
                folder = Files.createTempDirectory("nous-stream");
                Path frame = folder.resolve("frame.bmp");
                String url = client.streamUrl(deviceId, type);
                // the stream URL carries the playback password, so it goes to ffmpeg, not to
                // the status bar: the line says which protocol and which decode size is running
                onLog.accept("стрим:" + scaleNote());
                p = start(executable, url, frame);
                process = p;
                drain(p.getErrorStream());
                watch(p, frame);
            } catch (Exception e) {
                onLog.accept("стрим: " + e);
            } finally {
                process = null;
                if (p != null) {
                    p.destroyForcibly();
                }
                if (folder != null) {
                    delete(folder);
                }
            }
            if (running) {
                sleep(500); // the address is re-allocated for the next session
            }
        }
    }

    private Process start(String executable, String url, Path frame) throws java.io.IOException {
        java.util.List<String> command = new java.util.ArrayList<>();
        command.add(executable);
        command.add("-hide_banner");
        command.add("-loglevel");
        command.add("warning");
        command.add("-nostdin");
        command.add("-user_agent");
        command.add(USER_AGENT);
        if (url.startsWith("rtsp")) {
            // RTSP over UDP loses packets on the internet; TCP keeps the live picture intact.
            // Tuya gives rtsp:// and rtsps:// (RTSP over TLS on port 443, with a password)
            command.add("-rtsp_transport");
            command.add("tcp");
        } else {
            command.add("-reconnect");
            command.add("1");
            command.add("-reconnect_streamed");
            command.add("1");
            command.add("-reconnect_delay_max");
            command.add("4");
        }
        command.add("-i");
        command.add(url);
        command.add("-an");
        command.add("-vf");
        command.add(filter());
        command.add("-c:v");
        command.add("bmp");
        command.add("-f");
        command.add("image2");
        command.add("-update");
        command.add("1");
        command.add(frame.toString());
        return new ProcessBuilder(command).start();
    }

    /**
     * The frame rate ffmpeg is asked for. PNG (and BMP) encoding of a 1080p picture is the
     * slowest part of the pipeline, so the native size is read at a lower rate than the
     * scaled preview.
     */
    private int fps() {
        return scaleWidth == 0 ? 4 : 6;
    }

    private String filter() {
        int fps = fps();
        if (scaleWidth == 0) {
            return "fps=" + fps;
        }
        if (scaleWidth < 0) {
            return "fps=" + fps + ",scale=-2:" + Math.abs(scaleWidth);
        }
        return "fps=" + fps + ",scale=" + scaleWidth + ":-2";
    }

    private String scaleNote() {
        String size = scaleWidth == 0 ? "native"
                : scaleWidth < 0 ? Math.abs(scaleWidth) + "p" : scaleWidth + " px";
        return " · " + type + " · " + size;
    }

    /** ffmpeg writes its warnings to stderr; they are forwarded, so the pipe never fills up. */
    private void drain(InputStream stderr) {
        Thread reader = new Thread(() -> {
            try (var in = new java.io.BufferedReader(
                    new java.io.InputStreamReader(stderr, StandardCharsets.UTF_8))) {
                String line;
                while (running && (line = in.readLine()) != null) {
                    if (!line.isBlank()) {
                        onLog.accept("ffmpeg: " + line);
                    }
                }
            } catch (Exception ignored) {
                // the process is gone
            }
        }, "stream-stderr");
        reader.setDaemon(true);
        reader.start();
    }

    /**
     * Watches the PNG ffmpeg keeps overwriting. The file's timestamp is the signal that a
     * new picture is there; a picture caught mid-write is skipped, the next poll reads it.
     * The loop ends when ffmpeg exits, so the session loop can start a new address.
     */
    private void watch(Process p, Path frame) {
        long lastTime = 0;
        while (running && p.isAlive()) {
            try {
                if (Files.exists(frame)) {
                    long time = Files.getLastModifiedTime(frame).toMillis();
                    if (time != lastTime) {
                        BufferedImage image = ImageIO.read(frame.toFile());
                        if (image != null) {
                            lastTime = time;
                            width = image.getWidth();
                            height = image.getHeight();
                            if (scaleWidth == 0) {
                                nativeWidth = width;
                            }
                            last = image;
                            frames++;
                            onFrame.accept(image);
                        }
                    }
                }
                Thread.sleep(60);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (Exception e) {
                // a half-written picture; keep polling while ffmpeg writes the next one
            }
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void delete(Path dir) {
        try (var files = Files.walk(dir)) {
            files.sorted(Comparator.reverseOrder()).forEach(f -> {
                try {
                    Files.deleteIfExists(f);
                } catch (Exception ignored) {
                    // ffmpeg may still be closing the file
                }
            });
        } catch (Exception ignored) {
            // nothing to clean
        }
    }
}
