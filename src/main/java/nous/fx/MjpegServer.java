package nous.fx;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import javax.imageio.ImageIO;

/**
 * Live frames of the camera as an MJPEG stream on 127.0.0.1, for a {@code <img>} in the
 * WebView. The WebView cannot show a {@code BufferedImage}, so the frames produced by
 * {@link nous.video.StreamPlayer} are published here as multipart JPEG parts, the same
 * way an IP camera serves a preview.
 *
 * <p>Raw socket rather than {@code com.sun.net.httpserver}: an MJPEG response has no
 * Content-Length and must be flushed part by part, which the JDK http server makes
 * awkward. The server listens on loopback only, on a free port, and the UI loads
 * {@code http://127.0.0.1:<port>/}.
 */
public final class MjpegServer implements AutoCloseable {

    private static final String BOUNDARY = "nousframe";

    private final ServerSocket server;
    private final int port;

    private volatile BufferedImage latest;
    private volatile long serial;

    public MjpegServer() throws IOException {
        server = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"));
        port = server.getLocalPort();
        Thread accept = new Thread(this::accept, "mjpeg-accept");
        accept.setDaemon(true);
        accept.start();
    }

    /** The port the UI loads: {@code http://127.0.0.1:<port>/}. */
    public int port() {
        return port;
    }

    /** The newest decoded frame; every push bumps the serial so connected clients send it. */
    public void push(BufferedImage frame) {
        latest = frame;
        serial++;
    }

    private void accept() {
        while (!server.isClosed()) {
            try {
                Socket client = server.accept();
                Thread handler = new Thread(() -> handle(client), "mjpeg-client");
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
            readRequest(s.getInputStream());
            OutputStream out = s.getOutputStream();
            out.write(("HTTP/1.0 200 OK\r\n"
                    + "Content-Type: multipart/x-mixed-replace;boundary=" + BOUNDARY + "\r\n"
                    + "Cache-Control: no-cache, no-store\r\n"
                    + "Connection: close\r\n\r\n").getBytes());
            out.flush();

            long sent = -1;
            while (!Thread.currentThread().isInterrupted()) {
                long now = serial;
                BufferedImage frame = latest;
                if (frame != null && now != sent) {
                    sent = now;
                    byte[] jpeg = encode(frame);
                    writePart(out, jpeg);
                }
                try {
                    Thread.sleep(60);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        } catch (IOException e) {
            // the page closed the stream: the usual way an <img> stops
        } catch (Exception e) {
            // nothing on the stream is worth crashing the app
        }
    }

    /** Consumes the request line and headers so the request is well formed. */
    private void readRequest(InputStream in) throws IOException {
        StringBuilder head = new StringBuilder();
        int c;
        int newlines = 0;
        while (newlines < 2 && (c = in.read()) != -1) {
            head.append((char) c);
            if (c == '\n') {
                newlines++;
            }
        }
    }

    private byte[] encode(BufferedImage frame) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(120_000);
        ImageIO.write(frame, "jpg", bytes);
        return bytes.toByteArray();
    }

    private void writePart(OutputStream out, byte[] jpeg) throws IOException {
        out.write(("--" + BOUNDARY + "\r\n"
                + "Content-Type: image/jpeg\r\n"
                + "Content-Length: " + jpeg.length + "\r\n\r\n").getBytes());
        out.write(jpeg);
        out.write("\r\n".getBytes());
        out.flush();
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
