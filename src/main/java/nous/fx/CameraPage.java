package nous.fx;

import java.awt.image.BufferedImage;
import java.io.IOException;

/**
 * The page a camera card loads from {@link UiServer}: the live frame fills the card, and
 * the status line sits in a glass bar over it. Glass over live video is the one place
 * blur is meaningful here, and it is drawn by the WebView, not by JavaFX.
 *
 * <p>The page asks the server for the frame counter every 180 ms and, when it changed,
 * loads the new JPEG into the hidden {@code <img>}; when that image is decoded, the two
 * images swap and the old frame stays visible until the new one is ready. Two stacked
 * images make the picture swap without a white flash, and the swap is 120 ms, in the
 * motion range of the design rules.
 *
 * <p>The page is served by the same localhost as its images, so page and stream share one
 * origin: a page from {@code loadContent} is not allowed to fetch {@code http://127.0.0.1}
 * images.
 */
final class CameraPage {

    private static final String PAGE = """
            <!DOCTYPE html>
            <html><head><meta charset="utf-8"><style>
              html, body { margin: 0; height: 100%; overflow: hidden;
                           font-family: "Segoe UI", system-ui; }
              .stage { position: relative; height: 100%; background: #14181C; }
              /* JavaFX WebKit ignores object-fit, so the frame is centered by hand:
                 max sizes keep it inside the card and the transform puts it in the middle */
              .frame { position: absolute; left: 50%; top: 50%;
                       max-width: 100%; max-height: 100%;
                       transform: translate(-50%, -50%);
                       opacity: 0; transition: opacity 120ms; }
              .frame.show { opacity: 1; }
              /* the first frame fades in; after that a swap is instant, because a 120 ms fade
                 on every frame of a 6 fps stream hides the picture most of the time */
              body.live .frame { transition: none; }
              .placeholder { position: absolute; top: 0; left: 0; right: 0; bottom: 0;
                             z-index: 2; display: flex; align-items: center;
                             justify-content: center; color: #8A9098; font-size: 15px; }
              body.live .placeholder { display: none; }
              .glass { position: absolute; left: 12px; right: 12px; bottom: 12px; z-index: 3;
                       backdrop-filter: blur(20px) saturate(150%);
                       background: __FILL__; border: 1px solid __EDGE__;
                       border-radius: 12px; padding: 10px 14px;
                       color: __INK__; font-size: 13px; }
            </style></head>
            <body>
            <div class="stage">
              <img id="front" class="frame show" alt="">
              <img id="back" class="frame" alt="">
              <div class="placeholder">стрим не запущен</div>
              <div class="glass"><span id="line">остановлено</span></div>
            </div>
            <script>
              var last = 0;
              var front = document.getElementById('front');
              var back = document.getElementById('back');
              function poll() {
                fetch('/serial?n=' + Date.now())
                  .then(function (r) { return r.text(); })
                  .then(function (text) {
                    var n = parseInt(text, 10);
                    if (!n || n === last) { return; }
                    last = n;
                    back.onload = function () {
                      front.classList.remove('show');
                      back.classList.add('show');
                      var swap = front; front = back; back = swap;
                      document.body.classList.add('live');
                    };
                    back.src = '/frame.jpg?n=' + n;
                  })
                  .catch(function () { /* the server closed: the stream is stopped */ });
              }
              setInterval(poll, 180);
              function line(text) { document.getElementById('line').textContent = text; }
            </script>
            </body></html>
            """;

    private final UiServer server;

    CameraPage() throws IOException {
        server = new UiServer(CameraPage::html);
    }

    /** The address the WebView loads for a theme. */
    String url(String theme) {
        return server.url(Themes.normalize(theme));
    }

    /** The newest decoded frame, published to the page. */
    void push(BufferedImage frame) {
        server.push(frame);
    }

    /** Frames published so far, for the status line. */
    long serial() {
        return server.serial();
    }

    void close() {
        server.close();
    }

    /** The page with the glass colours of the theme: light glass in aqua, dark in graphite. */
    private static String html(String theme) {
        String fill = Themes.GRAPHITE.equals(theme) ? "rgba(255,255,255,.10)" : "rgba(255,255,255,.62)";
        String edge = Themes.GRAPHITE.equals(theme) ? "rgba(255,255,255,.14)" : "rgba(255,255,255,.35)";
        String ink = Themes.GRAPHITE.equals(theme) ? "#E8E8EC" : "#141A1E";
        return PAGE.replace("__FILL__", fill).replace("__EDGE__", edge).replace("__INK__", ink);
    }
}
