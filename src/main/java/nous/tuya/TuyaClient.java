package nous.tuya;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Minimal Tuya Cloud client: HMAC-SHA256 signing, access-token caching,
 * device listing, specifications, status and commands.
 */
public final class TuyaClient {

    private final String baseUrl;
    private final String clientId;
    private final String secret;
    private final HttpClient http;
    private final ObjectMapper mapper = new ObjectMapper();

    private String token;
    private long tokenExpiresAtMs;
    /** Difference between the Tuya server clock and the local clock, in milliseconds. */
    private long timeOffsetMs;

    private String spaceId;

    public TuyaClient(String baseUrl, String clientId, String secret) {
        this.baseUrl = stripSlash(baseUrl);
        this.clientId = clientId;
        this.secret = secret;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(15))
                .build();
    }

    // ---------------------------------------------------------------- token

    /** Obtains a fresh token; also used as a credentials check. */
    public synchronized void login() throws TuyaException {
        token = null;
        tokenExpiresAtMs = 0;
        fetchToken();
    }

    private void fetchToken() throws TuyaException {
        JsonNode result = call("GET", "/v1.0/token?grant_type=1", null, false, false);
        String t = result.path("access_token").asText(null);
        if (t == null || t.isBlank()) {
            throw new TuyaException(-1, "Token response has no access_token: " + result);
        }
        token = t;
        long expireSec = result.path("expire_time").asLong(7200);
        tokenExpiresAtMs = System.currentTimeMillis() + expireSec * 1000L;
    }

    private void ensureToken() throws TuyaException {
        if (token == null || System.currentTimeMillis() > tokenExpiresAtMs - 60_000L) {
            fetchToken();
        }
    }

    // ------------------------------------------------------------- devices

    /**
     * Returns the device array. Devices linked from an app account are not part of
     * the project's own device list, so the linked account's UID is queried first:
     * {@code /v1.3/iot-03/devices?source_type=tuyaUser&source_id=uid}, then the
     * legacy per-user endpoint. The project-wide list is the last resort.
     */
    public JsonNode listDevices(String accountUid) throws TuyaException {
        if (accountUid != null && !accountUid.isBlank()) {
            try {
                JsonNode page = call("GET", "/v1.3/iot-03/devices?page_size=75&source_id=" + accountUid
                        + "&source_type=tuyaUser", null, true, true);
                JsonNode list = page.path("list");
                if (list.isArray() && !list.isEmpty()) {
                    return list;
                }
            } catch (TuyaException ignored) {
                // endpoint unavailable on this account, fall through
            }
            try {
                JsonNode byUser = call("GET", "/v1.0/users/" + accountUid + "/devices", null, true, true);
                if (byUser.isArray() && !byUser.isEmpty()) {
                    return byUser;
                }
            } catch (TuyaException ignored) {
                // fall through
            }
        }
        JsonNode all = call("GET", "/v1.0/iot-01/associated-users/devices?size=50", null, true, true);
        JsonNode devices = all.path("devices");
        return devices.isArray() ? devices : mapper.createArrayNode();
    }

    /**
     * Functions (writable data points) and their value ranges. Returns an object with
     * a {@code functions} array plus a {@code status} array, whatever the underlying
     * endpoint calls them.
     */
    public JsonNode specifications(String deviceId) throws TuyaException {
        try {
            JsonNode r = call("GET", "/v1.1/iot-03/devices/" + deviceId + "/specification", null, true, true);
            JsonNode inner = r.has("specification") ? r.path("specification") : r;
            if (inner.path("functions").isArray()) {
                return inner;
            }
        } catch (TuyaException ignored) {
            // try the classic endpoint below
        }
        return call("GET", "/v1.0/devices/" + deviceId + "/specifications", null, true, true);
    }

    /** Current values of the device data points. */
    public JsonNode status(String deviceId) throws TuyaException {
        return call("GET", "/v1.0/iot-03/devices/" + deviceId + "/status", null, true, true);
    }

    /** Raw authenticated GET, for endpoints that are not wrapped yet. */
    public JsonNode get(String path) throws TuyaException {
        return call("GET", path, null, true, true);
    }

    /** Raw authenticated POST, for endpoints that are not wrapped yet. */
    public JsonNode post(String path, String jsonBody) throws TuyaException {
        return call("POST", path, jsonBody, true, true);
    }

    /**
     * Space-scoped APIs (the energy ones among them) work on a space that the token is
     * bound to, so Tuya wants the space id in the {@code X-Des-Space-Id} header. It is not
     * part of the signature, so setting it does not change the signed request.
     */
    public void setSpaceId(String spaceId) {
        this.spaceId = spaceId;
    }

    /**
     * Device event log (DP reports), newest events first. Tuya ignores the row-key
     * parameters on this endpoint, so pages are walked by moving {@code end_time} back
     * to just before the oldest event of the previous page.
     */
    public List<JsonNode> logEvents(String deviceId, long startMs, long endMs, int maxPages) throws TuyaException {
        List<JsonNode> events = new ArrayList<>();
        long pageEnd = endMs;
        for (int page = 0; page < maxPages && pageEnd > startMs; page++) {
            String path = "/v1.0/devices/" + deviceId + "/logs?end_time=" + pageEnd
                    + "&size=100&start_time=" + startMs + "&type=7";
            JsonNode result = call("GET", path, null, true, true);
            JsonNode logs = result.path("logs");
            if (!logs.isArray() || logs.isEmpty()) {
                break;
            }
            long oldest = pageEnd;
            for (JsonNode item : logs) {
                events.add(item);
                oldest = Math.min(oldest, item.path("event_time").asLong(pageEnd));
            }
            if (oldest >= pageEnd) {
                break; // no progress, stop instead of looping
            }
            pageEnd = oldest - 1;
        }
        return events;
    }

    /** Sends one command, e.g. code = "switch_led", value = Boolean.TRUE. */
    public void command(String deviceId, String code, Object value) throws TuyaException {
        ObjectNode root = mapper.createObjectNode();
        ArrayNode commands = root.putArray("commands");
        ObjectNode cmd = commands.addObject();
        cmd.put("code", code);
        cmd.set("value", mapper.valueToTree(value));
        call("POST", "/v1.0/iot-03/devices/" + deviceId + "/commands",
                root.toString(), true, true);
    }

    /**
     * Live video address of a camera, from the IoT Video Live Stream service
     * (POST /v1.0/devices/{id}/stream/actions/allocate, {"type":"hls"}). The address is
     * signed, valid for a few minutes, and points at an m3u8 playlist whose segments are
     * encrypted MPEG-TS with an AES-128 key that Tuya serves from the same host.
     */
    public String streamUrl(String deviceId) throws TuyaException {
        return streamUrl(deviceId, "hls");
    }

    /**
     * Live video address of a camera. The official body of
     * {@code POST /v1.0/devices/{device_id}/stream/actions/allocate} takes one parameter,
     * {@code type}, whose only valid values are {@code hls} and {@code rtsp}
     * (<a href="https://developer.tuya.com/en/docs/cloud/2ccd66883c?id=Kam7q5a9ug8b1">
     * Get Live Streaming Address</a>). The API has no quality parameter, so the picture is
     * whatever the camera sends; quality can only be chosen when the frames are decoded.
     */
    public String streamUrl(String deviceId, String type) throws TuyaException {
        JsonNode answer = post("/v1.0/devices/" + deviceId + "/stream/actions/allocate",
                "{\"type\":\"" + type + "\"}");
        String url = answer.path("url").asText(answer.path("result").path("url").asText(""));
        if (url.isEmpty()) {
            throw new TuyaException("stream/actions/allocate не вернул url: " + answer);
        }
        return url;
    }

    // ------------------------------------------------------------- plumbing

    /**
     * Sorts the query parameters alphabetically, which is how Tuya builds the canonical
     * request for the signature. Sending {@code start_time} before {@code end_time} gets
     * {@code 1004 sign invalid}, because the server signs the sorted form.
     */
    private static String normalizePath(String path) {
        int q = path.indexOf('?');
        if (q < 0) {
            return path;
        }
        java.util.TreeMap<String, String> sorted = new java.util.TreeMap<>();
        for (String pair : path.substring(q + 1).split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int eq = pair.indexOf('=');
            sorted.put(eq < 0 ? pair : pair.substring(0, eq), eq < 0 ? "" : pair.substring(eq + 1));
        }
        StringBuilder sb = new StringBuilder(path.substring(0, q)).append('?');
        boolean first = true;
        for (var entry : sorted.entrySet()) {
            if (!first) {
                sb.append('&');
            }
            sb.append(entry.getKey()).append('=').append(entry.getValue());
            first = false;
        }
        return sb.toString();
    }

    private JsonNode call(String method, String path, String body, boolean business, boolean retry)
            throws TuyaException {
        path = normalizePath(path);
        try {
            if (business) {
                ensureToken();
            }
            long t = System.currentTimeMillis() + timeOffsetMs;
            String bodyText = body == null ? "" : body;
            String sign = hmacSha256(canonicalRequest(method, path, bodyText, body != null, business, t));

            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(baseUrl + path))
                    .timeout(Duration.ofSeconds(25))
                    .header("client_id", clientId)
                    .header("sign", sign)
                    .header("t", String.valueOf(t))
                    .header("sign_method", "HMAC-SHA256")
                    .header("mode", "cors");
            if (business) {
                b.header("access_token", token);
            }
            if (spaceId != null && !spaceId.isEmpty()) {
                b.header("X-Des-Space-Id", spaceId);
            }
            if (body != null) {
                b.header("Signature-Headers", "Content-type");
                b.header("Content-type", "application/json");
                b.method(method, HttpRequest.BodyPublishers.ofString(bodyText, StandardCharsets.UTF_8));
            } else {
                b.method(method, HttpRequest.BodyPublishers.noBody());
            }

            HttpResponse<String> resp = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
            JsonNode root = mapper.readTree(resp.body());
            if (!root.path("success").asBoolean(false)) {
                int code = root.path("code").asInt();
                String msg = root.path("msg").asText(resp.body());

                // 1004 with a known server time usually means the local clock is off:
                // correct the offset and retry once (retry=false stops any loop).
                long serverTime = root.path("t").asLong(0);
                if (code == 1004 && serverTime > 0 && Math.abs(serverTime - t) > 2_000) {
                    timeOffsetMs += serverTime - t;
                    return call(method, path, body, business, false);
                }
                // token invalid / expired -> refresh once and repeat
                if (business && retry && (code == 1010 || code == 1011)) {
                    token = null;
                    return call(method, path, body, business, false);
                }
                throw new TuyaException(code, msg);
            }
            return root.path("result");
        } catch (TuyaException e) {
            throw e;
        } catch (Exception e) {
            throw new TuyaException("Request failed: " + e.getMessage(), e);
        }
    }

    /**
     * Tuya "new sign algorithm" (in use since June 2021). The HMAC input is not just
     * the key and timestamp, it is a canonical request:
     *
     * <pre>
     * client_id + access_token + t + nonce + stringToSign
     *
     * stringToSign = HTTPMethod + "\n"
     *              + sha256_hex(body) + "\n"
     *              + Optional_Signature_Key + "\n"
     *              + URL
     * </pre>
     *
     * <p>{@code URL} is the path plus the query string, with parameters sorted
     * alphabetically and <em>not</em> URL-encoded. {@code Optional_Signature_Key} is
     * {@code Content-type:application/json\n} when a JSON body is sent (the header is
     * then announced in {@code Signature-Headers}), and empty otherwise. Because the
     * key block already ends with a newline, an empty {@code Optional_Signature_Key}
     * produces the blank line that the Tuya docs describe.
     *
     * <p>{@code nonce} is optional and omitted here, which is what the Tuya SDKs and
     * the reference implementations do.
     */
    private String canonicalRequest(String method, String path, String bodyText, boolean hasBody,
                                    boolean business, long t) throws Exception {
        StringBuilder sb = new StringBuilder(256);
        sb.append(clientId);
        if (business) {
            sb.append(token);
        }
        sb.append(t)
                .append(method).append('\n')
                .append(sha256Hex(bodyText)).append('\n');
        if (hasBody) {
            sb.append("Content-type:application/json\n");
        }
        sb.append('\n').append(path);
        return sb.toString();
    }

    private static String sha256Hex(String data) throws Exception {
        java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
        byte[] out = digest.digest(data.getBytes(StandardCharsets.UTF_8));
        return hex(out);
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    private String hmacSha256(String data) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        byte[] out = mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder(out.length * 2);
        for (byte b : out) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString().toUpperCase();
    }

    private static String stripSlash(String s) {
        return s.endsWith("/") ? s.substring(0, s.length() - 1) : s;
    }
}
