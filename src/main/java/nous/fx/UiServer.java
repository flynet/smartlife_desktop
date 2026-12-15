package nous.fx;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.function.Function;
import javax.imageio.ImageIO;

/**
 * The localhost server a WebView camera card loads.
 *
 * <p>Endpoints: {@code GET /} is the page, {@code GET /serial} is the number of decoded
 * frames published so far, {@code GET /frame.jpg} is the newest frame as one JPEG. The
 * page polls the serial and then fetches the frame, so a new picture appears as soon as
 * ffmpeg decodes it.
 *
 * <p>Poll-and-fetch, not MJPEG: JavaFX's WebKit does not display
 * {@code multipart/x-mixed-replace} in an {@code <img>}, while a plain JPEG response
 * always shows. One JPEG per request costs about the same as MJPEG parts, and the page
 * keeps the previous frame on screen while the next one downloads, so the picture does
 * not flicker.
 *
 * <p>Java has no H.264 decoder, so frames come from
 * {@link nous.video.StreamPlayer}; a {@code BufferedImage} cannot be shown in HTML, so it
 * is encoded to JPEG here, once per frame.
 *
 * <p>Serving the page from the same host keeps page and images on one origin: a page
 * loaded with {@code loadContent} may not fetch {@code http://127.0.0.1} images. Raw
 * sockets, because the app is not allowed to open a listening HTTP server library at
 * random ports without a handler thread.
 *
 * <p>Loopback only, on a free port. The UI loads
 * {@code http://127.0.0.1:<port>/?theme=aqua} and reloads the page when the theme
 * changes, since the glass colours of the card follow the theme.
 */
public final class UiServer implements AutoCloseable {

    /** theme name → the page that shows the live frame. */
    private final Function<String, String> page;
    private final ServerSocket server;
    private final int port;

    /** the newest frame as JPEG, and how many frames have been published */
    private volatile byte[] latest;
    private volatile long serial;

    public UiServer(Function<String, String> page) throws IOException {
        this.page = page;
        server = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
        port = server.getLocalPort();
        Thread accept = new Thread(this::accept, "ui-accept");
        accept.setDaemon(true);
        accept.start();
    }

    /** The address the WebView loads for a theme, e.g. {@code http://127.0.0.1:5311/?theme=aqua}. */
    public String url(String theme) {
        return "http://127.0.0.1:" + port + "/?theme=" + theme;
    }

    /** The port the server listens on, for probes and tests. */
    public int port() {
        return port;
    }

    /**
     * Publishes a decoded frame: encode once, bump the serial, so the page notices it
     * on its next poll.
     */
    public void push(BufferedImage frame) {
        try {
            latest = encode(frame);
            serial++;
        } catch (IOException e) {
            // a frame that cannot be encoded is skipped, the stream continues
        }
    }

    /** The newest frame as JPEG, for the snapshot button. */
    public byte[] lastJpeg() {
        return latest;
    }

    /** How many frames have been published, for status and tests. */
    public long serial() {
        return serial;
    }

    private void accept() {
        while (!server.isClosed()) {
            try {
                Socket client = server.accept();
                Thread handler = new Thread(() -> handle(client), "ui-client");
                handler.setDaemon(true);
                handler.start();
            } catch (IOException e) {
                return; // the server is closed
            }
        }
    }

    private void handle(Socket client) {
        try (Socket s = client) {
            s.setTcpNoDelay(true);
            String path = readRequest(s.getInputStream());
            OutputStream out = s.getOutputStream();
            if (path.startsWith("/serial")) {
                send(out, "text/plain; charset=utf-8",
                        Long.toString(serial).getBytes(StandardCharsets.UTF_8));
            } else if (path.startsWith("/frame")) {
                byte[] jpeg = latest;
                if (jpeg == null) {
                    notFound(out);
                } else {
                    send(out, "image/jpeg", jpeg);
                }
            } else {
                String theme = path.contains("graphite") ? "graphite" : "aqua";
                send(out, "text/html; charset=utf-8", page.apply(theme).getBytes(StandardCharsets.UTF_8));
            }
        } catch (IOException e) {
            // the page closed the connection: the usual way a WebView ends a request
        } catch (Exception e) {
            // nothing on the local page is worth crashing the app
        }
    }

    /** Consumes the request line and headers, and returns the request path. */
    private String readRequest(InputStream in) throws IOException {
        StringBuilder head = new StringBuilder();
        int c;
        int newlines = 0;
        while (newlines < 2 && (c = in.read()) != -1) {
            head.append((char) c);
            if (c == '\n') {
                newlines++;
            }
        }
        String text = head.toString();
        int firstSpace = text.indexOf(' ');
        if (firstSpace < 0) {
            return "/";
        }
        int next = text.indexOf(' ', firstSpace + 1);
        return next < 0 ? "/" : text.substring(firstSpace + 1, next);
    }

    /** One response with its length, always closing: no keep-alive, so a page fetch is one socket. */
    private static void send(OutputStream out, String type, byte[] body) throws IOException {
        out.write(("HTTP/1.0 200 OK\r\n"
                + "Content-Type: " + type + "\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Cache-Control: no-store, no-cache, must-revalidate\r\n"
                + "Pragma: no-cache\r\n"
                + "Connection: close\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(body);
        out.flush();
    }

    private static void notFound(OutputStream out) throws IOException {
        byte[] body = "no frame decoded yet".getBytes(StandardCharsets.UTF_8);
        out.write(("HTTP/1.0 404 Not Found\r\n"
                + "Content-Type: text/plain; charset=utf-8\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Connection: close\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(body);
        out.flush();
    }

    /** JPEG needs RGB, so frames with alpha (or grayscale) are converted before encoding. */
    private static byte[] encode(BufferedImage frame) throws IOException {
        BufferedImage rgb = frame;
        if (frame.getColorModel().hasAlpha()
                || frame.getType() != BufferedImage.TYPE_INT_RGB) {
            rgb = new BufferedImage(frame.getWidth(), frame.getHeight(), BufferedImage.TYPE_INT_RGB);
            rgb.createGraphics().drawImage(frame, 0, 0, null);
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(120_000);
        ImageIO.write(rgb, "jpg", bytes);
        return bytes.toByteArray();
    }

    @Override
    public void close() {
        try {
            server.close();
        } catch (IOException ignored) {
            // already gone
        }
    }
}
