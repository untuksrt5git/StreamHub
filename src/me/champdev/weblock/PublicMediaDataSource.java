package me.champdev.weblock;

import android.content.Context;
import android.net.Uri;
import android.util.Log;
import android.webkit.CookieManager;
import androidx.media3.common.C;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.TransferListener;
import java.io.IOException;
import java.io.InputStream;
import java.io.ByteArrayInputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Public-media transport for ordinary StreamHub sources. Unlike HttpURLConnection's
 * automatic redirects, this validates every redirect destination before opening it.
 * Credentials/cookies are scoped to their original host; byte ranges remain enabled.
 */
final class PublicMediaDataSource implements DataSource {
    private final Context context;
    private final String userAgent;
    private final Map<String, String> defaultHeaders;
    private HttpURLConnection connection;
    private InputStream input;
    private Uri openedUri;
    private long bytesRemaining = C.LENGTH_UNSET;
    private static final String TAG = "StreamHubMedia";
    private static final Object XDRAMA_DIAG_LOCK = new Object();
    private static final java.util.concurrent.atomic.AtomicLong XDRAMA_DIAG_SEQ =
        new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong XDRAMA_REQUEST_SEQ =
        new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong XDRAMA_LAST_OPEN_ELAPSED =
        new java.util.concurrent.atomic.AtomicLong();
    private final boolean xdramaDiagnostic;
    // Bounded, process-local diagnostics keyed by the exact initial media URL.
    // Values contain presence flags only; never store credential values.
    private static final java.util.concurrent.ConcurrentHashMap<String, String> COOKIE_DIAGNOSTICS =
        new java.util.concurrent.ConcurrentHashMap<>();

    static String cookieDiagnosticFor(String mediaUrl) {
        if (mediaUrl == null) return null;
        return COOKIE_DIAGNOSTICS.get(mediaUrl);
    }

    private static void recordCookieDiagnostic(String originalUrl, URL target,
            boolean scopeEligible, boolean cookieAvailable, boolean cookieAttached) {
        if (originalUrl == null) return;
        String value = "CookieManager=" + (cookieAvailable ? "ada" : "tidak")
            + "; scopeAsal=" + (scopeEligible ? "sesuai" : "tidak")
            + "; cookieTerkirim=" + (cookieAttached ? "ya" : "tidak")
            + "; hostPermintaan=" + safeHost(target);
        COOKIE_DIAGNOSTICS.put(originalUrl, value);
        if (COOKIE_DIAGNOSTICS.size() > 32) {
            java.util.Iterator<String> it = COOKIE_DIAGNOSTICS.keySet().iterator();
            if (it.hasNext()) COOKIE_DIAGNOSTICS.remove(it.next());
        }
    }

    PublicMediaDataSource(Context context, String userAgent, Map<String, String> headers, boolean xdramaDiagnostic) {
        this.context = context.getApplicationContext();
        this.userAgent = userAgent == null ? "StreamHub/1.0" : userAgent;
        this.defaultHeaders = headers == null ? Collections.emptyMap() : new java.util.HashMap<>(headers);
        this.xdramaDiagnostic = xdramaDiagnostic;
    }

    static final class Factory implements DataSource.Factory {
        private final Context context;
        private final String userAgent;
        private final Map<String, String> headers;
        private final boolean xdramaDiagnostic;
        Factory(Context context, String userAgent, Map<String, String> headers, boolean xdramaDiagnostic) {
            this.context = context.getApplicationContext();
            this.userAgent = userAgent;
            this.headers = headers == null ? Collections.emptyMap() : new java.util.HashMap<>(headers);
            this.xdramaDiagnostic = xdramaDiagnostic;
        }
        @Override public DataSource createDataSource() {
            return new PublicMediaDataSource(context, userAgent, headers, xdramaDiagnostic);
        }
    }

    @Override public void addTransferListener(TransferListener listener) { }

    @Override public long open(DataSpec spec) throws IOException {
        closeQuietly();
        URL original = new URL(spec.uri.toString());
        URL target = original;
        String requestKind = requestKind(original);
        Log.d(TAG, "open kind=" + requestKind + " initialHost=" + safeHost(original)
            + " range=" + rangeLabel(spec));
        int method = spec.httpMethod;
        byte[] body = spec.httpBody;
        final long xdramaRequestId = xdramaDiagnostic ? XDRAMA_REQUEST_SEQ.incrementAndGet() : 0;
        final long xdramaOpenElapsed = xdramaDiagnostic ? android.os.SystemClock.elapsedRealtime() : 0;
        final long xdramaPreviousOpenElapsed = xdramaDiagnostic
            ? XDRAMA_LAST_OPEN_ELAPSED.getAndSet(xdramaOpenElapsed) : 0;
        final long xdramaRetryGapMs = !xdramaDiagnostic || xdramaPreviousOpenElapsed == 0
            ? -1 : Math.max(0, xdramaOpenElapsed - xdramaPreviousOpenElapsed);
        final String xdramaCaller = xdramaDiagnostic ? xdramaCallerSummary() : "";
        for (int hop = 0; ; hop++) {
            try {
                java.net.Proxy mediaProxy = Warp.proxyFor(target.getHost());
                NuvioNetworkGuard.validateForProxy(target, mediaProxy);
                connection = Warp.connect(target.toExternalForm(), mediaProxy, 15000, 30000);
                connection.setInstanceFollowRedirects(false);
                connection.setConnectTimeout(15000);
                connection.setReadTimeout(30000);
                connection.setRequestMethod(method == DataSpec.HTTP_METHOD_HEAD ? "HEAD"
                    : method == DataSpec.HTTP_METHOD_POST ? "POST" : "GET");
                connection.setRequestProperty("User-Agent", userAgent);
                connection.setRequestProperty("Accept-Encoding", "identity");
                boolean sameOrigin = sameOrigin(original, target);
                applyHeaders(connection, defaultHeaders, sameOrigin);
                applyHeaders(connection, spec.httpRequestHeaders, sameOrigin);
                // WebView cookies are session credentials. Keep them on the original
                // media origin only; a redirect to a different host must not gain
                // access to cookies already stored for that destination.
                boolean cookieScopeEligible = Downloads.shouldAttachWebViewCookies(original, target);
                String cookie = CookieManager.getInstance().getCookie(target.toExternalForm());
                boolean cookieAvailable = cookie != null && !cookie.isEmpty();
                boolean cookieAttached = cookieScopeEligible && cookieAvailable;
                if (cookieAttached) connection.setRequestProperty("Cookie", cookie);
                recordCookieDiagnostic(original.toExternalForm(), target, cookieScopeEligible,
                    cookieAvailable, cookieAttached && hasRequestHeader(connection, "Cookie"));
                Log.d(TAG, "request kind=" + requestKind + " initialHost=" + safeHost(original)
                    + " targetHost=" + safeHost(target) + " cookieScopeEligible=" + cookieScopeEligible
                    + " cookieAvailable=" + cookieAvailable + " cookieAttached=" + cookieAttached);
                if (spec.position > 0 || spec.length != C.LENGTH_UNSET) {
                    String range = "bytes=" + spec.position + "-";
                    if (spec.length != C.LENGTH_UNSET) {
                        if (spec.length <= 0 || spec.length - 1 > Long.MAX_VALUE - spec.position)
                            throw new IOException("Invalid or overflowing media byte range");
                        range += Long.toString(spec.position + spec.length - 1);
                    }
                    connection.setRequestProperty("Range", range);
                }
                // Record only whether browser-context headers reached the outgoing connection.
                // Never log their values: Referer/Origin and other headers can carry session data.
                if (xdramaDiagnostic) {
                    recordXDramaDiagnostic("requestId=" + xdramaRequestId + " event=request"
                        + " dataSource=PublicMediaDataSource caller=" + xdramaCaller
                        + " retryGapMs=" + xdramaRetryGapMs
                        + " method=" + connection.getRequestMethod()
                        + " host=" + safeHost(target) + " path=" + safePath(target)
                        + " range=" + hasRequestHeader(connection, "Range")
                        + " position=" + spec.position
                        + " length=" + (spec.length == C.LENGTH_UNSET ? "unset" : Long.toString(spec.length))
                        + " referer=" + hasRequestHeader(connection, "Referer")
                        + " origin=" + hasRequestHeader(connection, "Origin")
                        + " cookie=" + hasRequestHeader(connection, "Cookie")
                        + " userAgent=" + hasRequestHeader(connection, "User-Agent"));
                }
                Log.d(TAG, "requestHeaders kind=" + requestKind
                    + " referer=" + hasRequestHeader(connection, "Referer")
                    + " origin=" + hasRequestHeader(connection, "Origin")
                    + " userAgent=" + hasRequestHeader(connection, "User-Agent")
                    + " accept=" + hasRequestHeader(connection, "Accept")
                    + " acceptLanguage=" + hasRequestHeader(connection, "Accept-Language")
                    + " secFetchDest=" + hasRequestHeader(connection, "Sec-Fetch-Dest")
                    + " secFetchMode=" + hasRequestHeader(connection, "Sec-Fetch-Mode")
                    + " secFetchSite=" + hasRequestHeader(connection, "Sec-Fetch-Site")
                    + " authorization=" + hasRequestHeader(connection, "Authorization")
                    + " range=" + hasRequestHeader(connection, "Range"));
                if (method == DataSpec.HTTP_METHOD_POST && body != null) {
                    connection.setDoOutput(true);
                    if (spec.httpBody != null) {
                        try (OutputStream out = connection.getOutputStream()) { out.write(body); }
                    }
                }
                int status = connection.getResponseCode();
                if (xdramaDiagnostic) {
                    recordXDramaDiagnostic("requestId=" + xdramaRequestId + " event=response method=" + connection.getRequestMethod()
                        + " host=" + safeHost(target) + " path=" + safePath(target)
                        + " status=" + status
                        + " contentType=" + safeHeader(connection.getHeaderField("Content-Type"))
                        + " contentLength=" + connection.getHeaderFieldLong("Content-Length", -1)
                        + " acceptRanges=" + safeHeader(connection.getHeaderField("Accept-Ranges"))
                        + " rangeSent=" + hasRequestHeader(connection, "Range"));
                }
                if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                    String location = connection.getHeaderField("Location");
                    URL nextForLog = location == null ? null : new URL(target, location);
                    Log.d(TAG, "redirect kind=" + requestKind + " fromHost=" + safeHost(target)
                        + " toHost=" + safeHost(nextForLog) + " status=" + status);
                    connection.disconnect();
                    connection = null;
                    if (location == null || location.trim().isEmpty() || hop >= 5)
                        throw new IOException("Invalid or excessive media redirect");
                    URL next = new URL(target, location);
                    if ("https".equalsIgnoreCase(target.getProtocol()) && !"https".equalsIgnoreCase(next.getProtocol()))
                        throw new SecurityException("Media redirect from HTTPS to HTTP is blocked");
                    if (method == DataSpec.HTTP_METHOD_POST && !sameOrigin(target, next))
                        throw new SecurityException("Cross-origin media POST redirect is blocked");
                    if ((status == 303 || ((status == 301 || status == 302) && method == DataSpec.HTTP_METHOD_POST))) {
                        method = DataSpec.HTTP_METHOD_GET;
                        body = null;
                    }
                    target = next;
                    continue;
                }
                if (status < 200 || status >= 300) {
                    String retryAfter = connection.getHeaderField("Retry-After");
                    Log.w(TAG, "httpFailure kind=" + requestKind + " initialHost=" + safeHost(original)
                        + " effectiveHost=" + safeHost(target) + " status=" + status
                        + " retryAfter=" + safeLogValue(retryAfter));
                    // Preserve Media3's structured HTTP failure so PlayerActivity can report
                    // the actual redirected host, status and Retry-After for playlists and segments.
                    Map<String, List<String>> responseHeaders = connection.getHeaderFields();
                    String responseMessage;
                    try { responseMessage = connection.getResponseMessage(); }
                    catch (IOException ignored) { responseMessage = null; }
                    DataSpec failedRequest = spec.withUri(Uri.parse(target.toExternalForm()));
                    if (xdramaDiagnostic) {
                        recordXDramaDiagnostic("requestId=" + xdramaRequestId
                            + " event=error-body " + readXDramaErrorSummary(connection));
                    }
                    throw new androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException(
                        status, responseMessage, null, responseHeaders, failedRequest, null);
                }
                if (method == DataSpec.HTTP_METHOD_HEAD) {
                    input = new ByteArrayInputStream(new byte[0]);
                } else if (spec.position > 0 && status == HttpURLConnection.HTTP_OK) {
                    input = connection.getInputStream();
                    long skipped = 0;
                    while (skipped < spec.position) {
                        long n = input.skip(spec.position - skipped);
                        if (n <= 0) {
                            if (input.read() == -1) throw new IOException("Server ignored byte range and stream ended before seek position");
                            n = 1;
                        }
                        skipped += n;
                    }
                } else {
                    input = connection.getInputStream();
                }
                openedUri = Uri.parse(target.toExternalForm());
                long responseLength = connection.getHeaderFieldLong("Content-Length", C.LENGTH_UNSET);
                bytesRemaining = spec.length != C.LENGTH_UNSET ? spec.length : responseLength;
                return bytesRemaining;
            } catch (SecurityException e) {
                closeQuietly();
                throw new IOException("Media network policy blocked the request: " + e.getMessage(), e);
            } catch (IOException e) {
                closeQuietly();
                throw e;
            } catch (Exception e) {
                closeQuietly();
                throw new IOException("Unable to open public media source", e);
            }
        }
    }

    // Identify the Media3 load component that entered this data-source open. Class names only:
    // no URLs, request values, headers, or credentials are taken from stack frames.
    private static String xdramaCallerSummary() {
        try {
            StackTraceElement[] frames = Thread.currentThread().getStackTrace();
            StringBuilder out = new StringBuilder();
            int kept = 0;
            for (StackTraceElement frame : frames) {
                String name = frame.getClassName();
                if (name == null || name.equals(Thread.class.getName())
                        || name.equals(PublicMediaDataSource.class.getName())) continue;
                if (!(name.startsWith("androidx.media3.")
                        || name.startsWith("me.champdev.weblock."))) continue;
                if (out.length() > 0) out.append(">");
                out.append(name.replaceAll("[^A-Za-z0-9_.$]", ""));
                if (++kept >= 5) break;
            }
            return out.length() == 0 ? "stack-unavailable" : out.toString();
        } catch (Exception ignored) {
            return "stack-unavailable";
        }
    }

    static void resetXDramaDiagnosticClock() {
        XDRAMA_LAST_OPEN_ELAPSED.set(0);
    }


    // Read only the separate HTTP error stream, only for an XDrama diagnostic session.
    // The response body is never logged; only bounded, sanitized GCS XML fields are retained.
    private static String readXDramaErrorSummary(HttpURLConnection connection) {
        InputStream error = null;
        try {
            error = connection.getErrorStream();
            if (error == null) return "xmlBytes=0 xmlParse=unavailable";
            byte[] bytes = new byte[1024];
            int count = 0;
            while (count < bytes.length) {
                int n = error.read(bytes, count, bytes.length - count);
                if (n < 0) break;
                if (n == 0) {
                    int one = error.read();
                    if (one < 0) break;
                    bytes[count++] = (byte) one;
                } else {
                    count += n;
                }
            }
            String xml = new String(bytes, 0, count, java.nio.charset.StandardCharsets.UTF_8);
            String code = extractXDramaXmlField(xml, "Code");
            String message = extractXDramaXmlField(xml, "Message");
            return "xmlBytes=" + count + (count == bytes.length ? "+" : "")
                + " xmlCode=" + sanitizeXDramaXmlField(code, 80)
                + " xmlMessage=" + sanitizeXDramaXmlField(message, 180);
        } catch (Exception ignored) {
            return "xmlParse=unavailable";
        } finally {
            if (error != null) try { error.close(); } catch (IOException ignored) { }
        }
    }

    private static String extractXDramaXmlField(String xml, String field) {
        try {
            java.util.regex.Matcher matcher = java.util.regex.Pattern.compile(
                "(?is)<(?:[A-Za-z0-9_]+:)?" + field
                    + "\\b[^>]*>(.*?)</(?:[A-Za-z0-9_]+:)?" + field + "\\s*>"
            ).matcher(xml);
            if (!matcher.find()) return "absent";
            String value = matcher.group(1).replaceAll("(?is)^\\s*<!\\[CDATA\\[(.*?)\\]\\]>\\s*$", "$1");
            return value.replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\\\"").replace("&apos;", "'").replace("&amp;", "&");
        } catch (Exception ignored) {
            return "unavailable";
        }
    }

    private static String sanitizeXDramaXmlField(String value, int maxLength) {
        if (value == null || value.isEmpty()) return "absent";
        String clean = value.replaceAll("(?is)<[^>]*>", " ")
            .replaceAll("[\\r\\n\\t\\p{Cntrl}]", " ").trim();
        clean = clean.replaceAll("(?i)https?://[^\\s<>\\\"']+", "{url-redacted}");
        clean = clean.replaceAll("(?i)([?&][A-Za-z0-9_.~-]+=)[^&\\s<>\\\"']+", "$1{redacted}");
        clean = clean.replaceAll("(?i)((?:token|signature|credential|authorization|key)=)[^&\\s<>\\\"']+", "$1{redacted}");
        clean = clean.replaceAll("[A-Za-z0-9_+/=-]{48,}", "{value-redacted}");
        clean = clean.replaceAll("\\s+", " ").trim();
        if (clean.isEmpty()) return "empty";
        return clean.length() > maxLength ? clean.substring(0, maxLength) : clean;
    }

    static void recordXDramaDiagnostic(String line) {
        long seq = XDRAMA_DIAG_SEQ.incrementAndGet();
        String entry = "seq=" + seq + " wallMs=" + System.currentTimeMillis()
            + " elapsedMs=" + android.os.SystemClock.elapsedRealtime() + " " + line;
        synchronized (XDRAMA_DIAG_LOCK) {
            String previous = App.prefs.getString("xdrama_native_diag", "");
            if (previous.length() > 7000) previous = previous.substring(previous.length() - 7000);
            App.prefs.edit().putString("xdrama_native_diag", previous + entry + "\n").apply();
        }
        Log.i("XDramaDiag", entry);
    }

    private static String safePath(URL url) {
        if (url == null || url.getPath() == null) return "/";
        StringBuilder out = new StringBuilder();
        for (String part : url.getPath().split("/")) {
            out.append('/');
            if (part.matches("\\d{10,}") || part.matches("[A-Za-z0-9_-]{8,}") || part.length() > 72)
                out.append("{redacted}");
            else out.append(part.replaceAll("[^A-Za-z0-9._~-]", ""));
        }
        return out.length() > 240 ? out.substring(0, 240) : out.toString();
    }

    private static String safeHeader(String value) {
        if (value == null) return "absent";
        String clean = value.replaceAll("[^A-Za-z0-9_.,; /+-]", "");
        return clean.length() > 100 ? clean.substring(0, 100) : clean;
    }

    private static boolean hasRequestHeader(HttpURLConnection connection, String name) {
        try {
            String value = connection.getRequestProperty(name);
            return value != null && !value.trim().isEmpty();
        } catch (IllegalStateException ignored) {
            return false;
        }
    }

    private static String safeHost(URL url) {
        return url == null || url.getHost() == null ? "unknown" : url.getHost().toLowerCase(java.util.Locale.ROOT);
    }

    private static String rangeLabel(DataSpec spec) {
        return "position=" + spec.position + ",length=" + (spec.length == C.LENGTH_UNSET ? "unset" : Long.toString(spec.length));
    }

    private static String requestKind(URL url) {
        String path = url == null ? "" : url.getPath().toLowerCase(java.util.Locale.ROOT);
        if (path.endsWith(".m3u8") || path.endsWith(".mpd")) return "manifest";
        if (path.endsWith(".ts") || path.endsWith(".m4s")) return "media-segment";
        if (path.endsWith(".mp4") || path.endsWith(".m4v") || path.endsWith(".aac") || path.endsWith(".mp3")) return "media-file";
        return "media";
    }

    private static String safeLogValue(String value) {
        if (value == null || value.trim().isEmpty()) return "absent";
        String clean = value.replaceAll("[\\r\\n\\t]", " ").trim();
        return clean.length() > 120 ? clean.substring(0, 120) : clean;
    }

    private static void applyHeaders(HttpURLConnection connection, Map<String, String> headers, boolean sameOrigin) {
        if (headers == null) return;
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            String key = entry.getKey();
            String value = entry.getValue();
            if (key == null || value == null || key.length() > 128 || value.length() > 8192
                    || !key.matches("[!#$%&'*+.^_|~0-9A-Za-z-]+")
                    || value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0) continue;
            String lower = key.toLowerCase(java.util.Locale.ROOT);
            // Never allow a website/provider to control HTTP framing, proxy
            // routing, connection reuse, cookies, or content decoding. In
            // particular, preserve the identity encoding used for byte ranges.
            if (lower.equals("host") || lower.equals("content-length") || lower.equals("connection")
                    || lower.equals("keep-alive") || lower.equals("proxy-connection")
                    || lower.startsWith("proxy-") || lower.equals("transfer-encoding")
                    || lower.equals("te") || lower.equals("trailer") || lower.equals("upgrade")
                    || lower.equals("expect") || lower.equals("accept-encoding")
                    || lower.equals("cookie")) continue;
            boolean safe = lower.equals("user-agent") || lower.equals("accept") || lower.equals("accept-language");
            // Browser media requests commonly carry Fetch Metadata and cache directives.
            // A CDN/WAF may use these to distinguish a real embedded-player request
            // from a bare native-player request. Forward only the small standard
            // headers observed from this WebView session; never forward arbitrary
            // cross-origin provider headers.
            boolean fetchMetadata = lower.equals("sec-fetch-dest") || lower.equals("sec-fetch-mode")
                    || lower.equals("sec-fetch-site") || lower.equals("sec-fetch-user");
            boolean cacheHint = lower.equals("cache-control") || lower.equals("pragma");
            if (sameOrigin || safe || fetchMetadata || cacheHint) {
                connection.setRequestProperty(key, value);
            } else if (lower.equals("referer") || lower.equals("origin")) {
                // Keep the actual embedding page path for anti-hotlink checks, but
                // never disclose its query (which may contain signed/session tokens)
                // or fragment to a different media origin.
                try {
                    URL ref = new URL(value);
                    if (ref.getUserInfo() == null && ("http".equalsIgnoreCase(ref.getProtocol())
                            || "https".equalsIgnoreCase(ref.getProtocol()))) {
                        String origin = ref.getProtocol() + "://" + ref.getAuthority();
                        String referer = origin + (ref.getPath() == null || ref.getPath().isEmpty() ? "/" : ref.getPath());
                        connection.setRequestProperty(key, lower.equals("referer") ? referer : origin);
                    }
                } catch (Exception ignored) { }
            }
        }
    }

    private static boolean sameOrigin(URL a, URL b) {
        int ap = a.getPort() >= 0 ? a.getPort() : a.getDefaultPort();
        int bp = b.getPort() >= 0 ? b.getPort() : b.getDefaultPort();
        return a.getProtocol().equalsIgnoreCase(b.getProtocol())
            && a.getHost().equalsIgnoreCase(b.getHost()) && ap == bp;
    }

    @Override public int read(byte[] buffer, int offset, int length) throws IOException {
        if (length == 0) return 0;
        if (input == null) throw new IOException("Media data source is not open");
        if (bytesRemaining == 0) return C.RESULT_END_OF_INPUT;
        int requested = bytesRemaining == C.LENGTH_UNSET ? length : (int) Math.min(length, bytesRemaining);
        int count = input.read(buffer, offset, requested);
        if (count == -1) {
            if (bytesRemaining != C.LENGTH_UNSET && bytesRemaining > 0)
                throw new IOException("Media response ended before the requested range was complete");
            return C.RESULT_END_OF_INPUT;
        }
        if (bytesRemaining != C.LENGTH_UNSET) bytesRemaining -= count;
        return count;
    }

    @Override public Uri getUri() { return openedUri; }

    @Override public Map<String, List<String>> getResponseHeaders() {
        return connection == null ? Collections.emptyMap() : connection.getHeaderFields();
    }

    @Override public void close() throws IOException {
        IOException failure = null;
        try { if (input != null) input.close(); } catch (IOException e) { failure = e; }
        input = null;
        if (connection != null) connection.disconnect();
        connection = null;
        openedUri = null;
        bytesRemaining = C.LENGTH_UNSET;
        if (failure != null) throw failure;
    }

    private void closeQuietly() {
        try { close(); } catch (IOException ignored) { }
    }
}
