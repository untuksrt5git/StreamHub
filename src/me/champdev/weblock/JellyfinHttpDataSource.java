package me.champdev.weblock;

import android.content.Context;
import android.net.Uri;
import androidx.media3.common.C;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.TransferListener;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Jellyfin-only HTTP transport. Automatic redirects are disabled; every
 * redirect is checked against the configured origin and current Wi-Fi before
 * a socket is opened. Range requests are retained for seeking and HLS/DASH.
 */
final class JellyfinHttpDataSource implements DataSource {
    private final Context context;
    private final String server;
    private final String token;
    private HttpURLConnection connection;
    private InputStream input;
    private Uri openedUri;
    private long bytesRemaining = C.LENGTH_UNSET;

    JellyfinHttpDataSource(Context context, String server, String token) {
        this.context = context.getApplicationContext();
        this.server = server;
        this.token = token == null ? "" : token;
    }

    static final class Factory implements DataSource.Factory {
        private final Context context;
        private final String server;
        private final String token;
        Factory(Context context, String server, String token) {
            this.context = context.getApplicationContext();
            this.server = server;
            this.token = token;
        }
        @Override public DataSource createDataSource() {
            return new JellyfinHttpDataSource(context, server, token);
        }
    }

    @Override public void addTransferListener(TransferListener listener) { }

    @Override public long open(DataSpec spec) throws IOException {
        closeQuietly();
        if (token.isEmpty()) throw new IOException("Missing Jellyfin playback credential");
        URL target = new URL(spec.uri.toString());
        for (int redirects = 0; ; redirects++) {
            try {
                JellyfinNetworkPolicy.validateMedia(context, server, target.toExternalForm());
                connection = JellyfinNetworkPolicy.openConnection(context, target);
                connection.setInstanceFollowRedirects(false);
                connection.setConnectTimeout(12000);
                connection.setReadTimeout(20000);
                connection.setRequestMethod("GET");
                connection.setRequestProperty("Accept-Encoding", "identity");
                connection.setRequestProperty("User-Agent", "JellyLokal/0.1");
                if (!token.isEmpty()) connection.setRequestProperty("X-Emby-Token", token);
                for (Map.Entry<String, String> h : spec.httpRequestHeaders.entrySet()) {
                    String key = h.getKey();
                    if (!"host".equalsIgnoreCase(key) && !"cookie".equalsIgnoreCase(key)
                            && !"authorization".equalsIgnoreCase(key)
                            && !"x-emby-token".equalsIgnoreCase(key))
                        connection.setRequestProperty(key, h.getValue());
                }
                long position = spec.position;
                if (position > 0 || spec.length != C.LENGTH_UNSET) {
                    String range = "bytes=" + position + "-";
                    if (spec.length != C.LENGTH_UNSET)
                        range += Long.toString(position + spec.length - 1);
                    connection.setRequestProperty("Range", range);
                }
                int code = connection.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String location = connection.getHeaderField("Location");
                    connection.disconnect();
                    connection = null;
                    if (location == null || redirects >= 4)
                        throw new IOException("Jellyfin redirect is missing or exceeds the limit");
                    target = new URL(target, location);
                    // Validate the destination before the next connection attempt.
                    JellyfinNetworkPolicy.validateMedia(context, server, target.toExternalForm());
                    continue;
                }
                if (code < 200 || code >= 300)
                    throw new IOException("Jellyfin HTTP error " + code);
                if (position > 0 && code == HttpURLConnection.HTTP_OK) {
                    input = connection.getInputStream();
                    long skipped = 0;
                    while (skipped < position) {
                        long n = input.skip(position - skipped);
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
                throw new IOException("Jellyfin network policy blocked the request: " + e.getMessage(), e);
            } catch (IOException e) {
                closeQuietly();
                throw e;
            } catch (Exception e) {
                closeQuietly();
                throw new IOException("Unable to connect to Jellyfin over the active Wi-Fi", e);
            }
        }
    }

    @Override public int read(byte[] buffer, int offset, int length) throws IOException {
        if (length == 0) return 0;
        if (input == null) throw new IOException("Jellyfin data source is not open");
        if (bytesRemaining == 0) return C.RESULT_END_OF_INPUT;
        int requested = bytesRemaining == C.LENGTH_UNSET ? length : (int) Math.min(length, bytesRemaining);
        int count = input.read(buffer, offset, requested);
        if (count == -1) {
            if (bytesRemaining != C.LENGTH_UNSET && bytesRemaining > 0)
                throw new IOException("Jellyfin response ended before the requested range was complete");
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
