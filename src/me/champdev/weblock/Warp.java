package me.champdev.weblock;

import android.util.Log;

import androidx.webkit.ProxyConfig;
import androidx.webkit.ProxyController;
import androidx.webkit.WebViewFeature;

import java.io.BufferedReader;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/** Runs the bundled WARP helper (libwarp.so) and points the app's WebViews and HTTP calls at it. */
final class Warp {
    enum State { OFF, CONNECTING, ON, FAILED }

    static volatile State state = State.OFF;
    static volatile String detail = "";
    static volatile int port;
    static Process proc;
    static final List<Runnable> listeners = new ArrayList<>();
    private static final java.util.ArrayDeque<String> history = new java.util.ArrayDeque<>();   // last lines, for Settings, WARP log

    /** Keeps a line for the WARP log (200 at most) and sends it to logcat. */
    static void log(String line) {
        Log.i("warp", line);
        String stamp = new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.ROOT).format(new java.util.Date());
        synchronized (history) {
            history.addLast(stamp + "  " + line);
            while (history.size() > 200) history.removeFirst();
        }
    }

    /** The WARP log as text, oldest line first, with the app version and device for a bug report. */
    static String logText() {
        StringBuilder b = new StringBuilder("StreamHub " + Update.installed() + ", Android " + android.os.Build.VERSION.RELEASE + ", "
            + android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL + "\nWARP " + state + (detail.isEmpty() ? "" : ": " + detail) + "\n\n");
        synchronized (history) {
            for (String l : history) b.append(l).append('\n');
        }
        return b.toString();
    }

    // One helper at a time: every start gets a generation number, and only the current generation may touch shared state.
    // Without it a helper that is being stopped could reset the port of the one that replaced it.
    static int gen;
    static boolean running;

    static void start() {
        final int mine;
        synchronized (Warp.class) {
            if (running) return;
            running = true;
            mine = ++gen;
        }
        set(State.CONNECTING, "");
        // Its own thread: it reads the helper's output for as long as WARP runs, and would hold one of the shared pool's few threads
        new Thread(() -> {
            Process p = null;
            try {
                String bin = App.app.getApplicationInfo().nativeLibraryDir + "/libwarp.so";
                ProcessBuilder pb = new ProcessBuilder(bin, App.app.getFilesDir().getPath()).redirectErrorStream(true);
                String dns = App.prefs.getString("warpDns", "").trim();
                if (!dns.isEmpty()) {
                    pb.environment().put("WARP_DNS", dns);       // DNS for WARP bootstrap registration
                    pb.environment().put("WARP_TUN_DNS", dns);    // DNS advertised inside the active WARP tunnel
                }
                p = pb.start();
                synchronized (Warp.class) {
                    if (gen != mine) { p.destroy(); return; }
                    proc = p;
                }
                BufferedReader out = new BufferedReader(new InputStreamReader(p.getInputStream()));
                String line;
                while ((line = out.readLine()) != null && line.startsWith("LOG ")) log(line.substring(4));
                if (line == null || !line.startsWith("READY ")) {
                    if (end(mine)) set(State.FAILED, line == null ? "helper exited" : line.replaceFirst("^FAIL ", ""));
                    p.destroy();
                    return;
                }
                synchronized (Warp.class) {
                    if (gen != mine) { p.destroy(); return; }
                    port = Integer.parseInt(line.substring(6).trim());
                }
                // The web engine is loaded (and pointed at WARP) only once a site is opened: Home, the catalog, IPTV and the player
                // don't use it, and it costs tens of MB. A site screen sets the route itself before its first page (WebActivity).
                App.main.post(() -> { if (gen != mine) return; if (web) applyProxy(() -> { if (gen == mine) set(State.ON, ""); }); else set(State.ON, ""); });
                // Keep draining output so the helper never blocks on a full pipe
                while ((line = out.readLine()) != null) log(line.startsWith("LOG ") ? line.substring(4) : line);
                if (end(mine)) set(State.FAILED, "helper stopped");
            } catch (IOException | RuntimeException e) {
                if (p != null) p.destroy();
                if (end(mine)) set(State.FAILED, String.valueOf(e.getMessage()));
            }
        }, "warp").start();
    }

    /** Marks generation `mine` finished; false if it was already replaced or stopped, so the caller must stay quiet. */
    static boolean end(int mine) {
        synchronized (Warp.class) {
            if (gen != mine) return false;
            running = false;
            proc = null;
            port = 0;
            return true;
        }
    }

    static void stop() {
        synchronized (Warp.class) {
            gen++;
            running = false;
            port = 0;
            if (proc != null) proc.destroy();
            proc = null;
        }
        if (web && WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE))
            ProxyController.getInstance().clearProxyOverride(App.main::post, () -> { });
        set(State.OFF, "");
    }

    /** Idle stop: same as turning WARP off, but the setting stays on so it restarts when the app comes back. */
    static void pause() {
        stop();
    }

    /** True while a site that can't use WARP is on screen: the WebView goes direct, the helper keeps running. */
    static volatile boolean direct;

    /** Routes the WebView through WARP (true) or straight out (false), without touching the helper. */
    static void route(boolean viaWarp) {
        route(viaWarp, () -> { });
    }

    /** Same, and runs `then` once the WebView really uses the new route (a reload before that would still go the old way). */
    static volatile boolean web;   // a site has been opened: the web engine is in use

    static void route(boolean viaWarp, Runnable then) {
        web = true;
        direct = !viaWarp;
        App.main.post(() -> {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE) || state != State.ON) { then.run(); return; }
            if (viaWarp) applyProxy(then);
            else ProxyController.getInstance().clearProxyOverride(App.main::post, then);
        });
    }

    /** Sites on this list load direct: Cloudflare hard-blocks WARP's shared addresses on some of them. */
    static boolean bypassed(String site) {
        return App.prefs.getString("nowarp", "|").contains("|" + site + "|");
    }

    static void setBypassed(String site, boolean on) {
        String list = App.prefs.getString("nowarp", "|").replace("|" + site + "|", "|");
        App.prefs.edit().putString("nowarp", on ? list + site + "|" : list).apply();
    }

    static void applyProxy(Runnable done) {
        if (direct) { done.run(); return; }
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
            synchronized (Warp.class) {
                gen++;
                running = false;
                port = 0;
                if (proc != null) proc.destroy();
                proc = null;
            }
            set(State.FAILED, "WebView too old for app-only proxy");
            return;
        }
        // Your own network never goes through WARP (it can't reach it): routers, NAS, local media servers
        ProxyConfig cfg = new ProxyConfig.Builder().addProxyRule("127.0.0.1:" + port).bypassSimpleHostnames()
            .addBypassRule("localhost").addBypassRule("127.0.0.0/8").addBypassRule("10.0.0.0/8")
            .addBypassRule("172.16.0.0/12").addBypassRule("192.168.0.0/16").addBypassRule("169.254.0.0/16").addBypassRule("*.local").build();
        ProxyController.getInstance().setProxyOverride(cfg, App.main::post, done);
    }

    static void set(State s, String d) {
        log("state " + s + (d.isEmpty() ? "" : ": " + d));
        if (s == State.ON) NuvioNetworkGuard.setWarpDnsResolver(Warp::resolveHostViaWarp);
        else NuvioNetworkGuard.setWarpDnsResolver(null);
        state = s;
        detail = d;
        App.main.post(() -> { for (Runnable r : new ArrayList<>(listeners)) r.run(); });
    }

    /** Runs when WARP is usable or definitely not (on, off or failed). */
    static void whenSettled(Runnable r) {
        if (state != State.CONNECTING) { App.main.post(r); return; }
        listeners.add(new Runnable() {
            @Override public void run() {
                if (state == State.CONNECTING) return;
                listeners.remove(this);
                r.run();
            }
        });
    }

    /**
     * WARP must never receive a hostname that currently resolves to a private,
     * loopback, link-local, reserved, or otherwise blocked address. Checking
     * resolved addresses here also covers IPv6 and private DNS names that the
     * old IPv4-only hostname regex missed. This is a defense-in-depth gate;
     * it does not pin the proxy's later DNS resolution.
     */
    private static boolean isPublicProxyHost(String host) {
        if (host == null || host.trim().isEmpty()) return false;
        try {
            NuvioNetworkGuard.validateForWarp(new URL("https://" + host + "/"));
            return true;
        } catch (Exception blocked) {
            return false;
        }
    }

    /** The proxy the native player uses for validated public hosts only. */
    static Proxy proxyFor(String host) {
        int p = port;
        return state == State.ON && p > 0 && !direct && isPublicProxyHost(host)
            ? new Proxy(Proxy.Type.HTTP, new InetSocketAddress("127.0.0.1", p)) : Proxy.NO_PROXY;
    }

    /** Provider requests may test WARP as a fallback even while a website WebView is temporarily routed direct. */
    static Proxy providerProxyFor(String host) {
        int p = port;
        return state == State.ON && p > 0 && isPublicProxyHost(host)
            ? new Proxy(Proxy.Type.HTTP, new InetSocketAddress("127.0.0.1", p)) : Proxy.NO_PROXY;
    }

    /**
     * Resolves a public host using Cloudflare DNS-over-HTTPS through the active
     * local WARP proxy. The resolver endpoint itself is a fixed trusted service;
     * answers are re-checked by NuvioNetworkGuard before a target is proxied.
     */
    static NuvioNetworkGuard.WarpDnsResult resolveHostViaWarp(String host) throws Exception {
        int p = port;
        if (state != State.ON || p <= 0) throw new IOException("WARP tunnel is not ready for DNS");
        Proxy proxy = new Proxy(Proxy.Type.HTTP, new InetSocketAddress("127.0.0.1", p));
        java.util.LinkedHashMap<String, java.net.InetAddress> found = new java.util.LinkedHashMap<>();
        long[] minTtl = {Long.MAX_VALUE};
        queryWarpDns(host, 1, proxy, found, minTtl);
        queryWarpDns(host, 28, proxy, found, minTtl);
        if (found.isEmpty()) throw new java.net.UnknownHostException(host + " has no A or AAAA records through WARP DNS");
        long ttl = minTtl[0] == Long.MAX_VALUE ? 0L : minTtl[0];
        return new NuvioNetworkGuard.WarpDnsResult(found.values().toArray(new java.net.InetAddress[0]), ttl);
    }

    private static void queryWarpDns(String host, int type, Proxy proxy,
            java.util.Map<String, java.net.InetAddress> found, long[] minTtl) throws IOException {
        String encoded;
        try { encoded = java.net.URLEncoder.encode(host, java.nio.charset.StandardCharsets.UTF_8.name()); }
        catch (java.io.UnsupportedEncodingException impossible) { throw new IOException(impossible); }
        URL endpoint = new URL("https://cloudflare-dns.com/dns-query?name=" + encoded + "&type=" + type);
        HttpURLConnection connection = (HttpURLConnection) endpoint.openConnection(proxy);
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(8000);
        connection.setReadTimeout(8000);
        connection.setRequestProperty("Accept", "application/dns-json");
        connection.setRequestProperty("User-Agent", "StreamHub-WARP-DNS/1.0");
        try {
            int http = connection.getResponseCode();
            if (http != HttpURLConnection.HTTP_OK) throw new IOException("WARP DNS HTTP " + http);
            byte[] body;
            try (InputStream input = connection.getInputStream();
                 java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream()) {
                byte[] buffer = new byte[4096];
                int n;
                int total = 0;
                while ((n = input.read(buffer)) != -1) {
                    total += n;
                    if (total > 32768) throw new IOException("WARP DNS response exceeds 32 KB");
                    output.write(buffer, 0, n);
                }
                body = output.toByteArray();
            }
            org.json.JSONObject json = new org.json.JSONObject(
                new String(body, java.nio.charset.StandardCharsets.UTF_8));
            int dnsStatus = json.optInt("Status", -1);
            if (dnsStatus == 3) return; // NXDOMAIN for this record family/query
            if (dnsStatus != 0) throw new IOException("WARP DNS resolver status " + dnsStatus);
            org.json.JSONArray answers = json.optJSONArray("Answer");
            if (answers == null) return;
            for (int i = 0; i < answers.length(); i++) {
                org.json.JSONObject answer = answers.optJSONObject(i);
                if (answer == null || answer.optInt("type", -1) != type) continue;
                String data = answer.optString("data", "").trim();
                if (type == 1 && !isCanonicalIpv4Address(data))
                    throw new IOException("Invalid IPv4 answer from WARP DNS");
                if (type == 28 && (!data.contains(":") || !data.matches("[0-9A-Fa-f:.]+")))
                    throw new IOException("Invalid IPv6 answer from WARP DNS");
                java.net.InetAddress address;
                try { address = java.net.InetAddress.getByName(data); }
                catch (java.net.UnknownHostException invalidRecord) { throw new IOException("Invalid WARP DNS address record", invalidRecord); }
                found.put(address.getHostAddress(), address);
                long recordTtl = answer.optLong("TTL", 0L);
                minTtl[0] = Math.min(minTtl[0], Math.max(0L, recordTtl));
            }
        } catch (org.json.JSONException malformed) {
            throw new IOException("Malformed WARP DNS response", malformed);
        } finally {
            connection.disconnect();
        }
    }

    private static boolean isCanonicalIpv4Address(String value) {
        if (value == null) return false;
        String[] parts = value.split("\\\\.", -1);
        if (parts.length != 4) return false;
        for (String part : parts) {
            if (part.isEmpty() || (part.length() > 1 && part.charAt(0) == '0')) return false;
            try {
                int octet = Integer.parseInt(part);
                if (octet < 0 || octet > 255) return false;
            } catch (NumberFormatException invalid) {
                return false;
            }
        }
        return true;
    }

    /** Plain HTTP for the app's own fetches (site list, blocklist, icons), through WARP when it's on. */
    static HttpURLConnection open(String url) throws IOException {
        URL target = new URL(url);
        Proxy proxy = proxyFor(target.getHost());
        try {
            if (proxy.type() == Proxy.Type.DIRECT) NuvioNetworkGuard.validate(target);
            else NuvioNetworkGuard.validateForWarp(target);
        } catch (Exception blocked) {
            throw new IOException("Blocked unsafe public request destination", blocked);
        }
        return connect(url, proxy, 15000, 30000);
    }

    static HttpURLConnection connect(String url, Proxy proxy, int connectMs, int readMs) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection(proxy);
        // All callers must opt into manual redirect handling; default-follow is unsafe for credentials and SSRF boundaries.
        c.setInstanceFollowRedirects(false);
        c.setConnectTimeout(connectMs);
        c.setReadTimeout(readMs);
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Mobile Safari/537.36");
        return c;
    }

    /**
     * For open public services (Cinemeta, Kitsu, poster servers): straight out first, so nothing waits for WARP to connect;
     * WARP only when the direct try fails and it is on (a network that blocks them).
     */
    static InputStream openPublic(String url, int connectMs, int readMs) throws IOException {
        return openPublic(url, connectMs, readMs, "");
    }

    /** Fetches hotlink-protected public site artwork with the page URL and that WebView's cookies. */
    static InputStream openPublic(String url, int connectMs, int readMs, String referer) throws IOException {
        IOException directError;
        try {
            return openPublicWithProxy(url, connectMs, readMs, referer, Proxy.NO_PROXY);
        } catch (IOException direct) {
            directError = direct;
        }
        final URL target;
        try {
            target = new URL(url);
            NuvioNetworkGuard.validateForWarp(target);
        } catch (Exception blockedOrInvalid) {
            throw directError;
        }
        if (state != State.ON || port <= 0 || !isPublicProxyHost(target.getHost())) throw directError;
        try {
            return openPublicWithProxy(url, connectMs, readMs, referer,
                new Proxy(Proxy.Type.HTTP, new InetSocketAddress("127.0.0.1", port)));
        } catch (IOException viaWarp) {
            viaWarp.addSuppressed(directError);
            throw viaWarp;
        }
    }

    /** Manually follow redirects so cookies and Referer never leak to a different origin. */
    private static final long MAX_PUBLIC_RESPONSE_BYTES = 64L * 1024L * 1024L;

    private static InputStream openPublicWithProxy(String address, int connectMs, int readMs,
            String initialReferer, Proxy proxy) throws IOException {
        URL current = new URL(address);
        String referer = initialReferer;
        // Only public destinations are allowed; private and LAN addresses are always blocked.
        URL initialOrigin = current;
        for (int hop = 0; hop <= 5; hop++) {
            if (!("http".equalsIgnoreCase(current.getProtocol()) || "https".equalsIgnoreCase(current.getProtocol()))
                    || current.getHost() == null || current.getHost().isEmpty() || current.getUserInfo() != null
                    || current.toExternalForm().length() > 8192)
                throw new IOException("unsafe public resource URL");
            try {
                if (proxy.type() == Proxy.Type.DIRECT) NuvioNetworkGuard.validate(current);
                else NuvioNetworkGuard.validateForWarp(current);
            } catch (Exception blocked) {
                throw new IOException("Blocked public resource destination", blocked);
            }
            HttpURLConnection c = connect(current.toString(), proxy, connectMs, readMs);
            c.setInstanceFollowRedirects(false);
            // Keep WebView cookies on the original image origin only. A redirect
            // destination may have an unrelated CookieManager session.
            applyPageHeaders(c, current.toString(), referer, sameHttpOrigin(initialOrigin, current));
            final int code;
            try {
                code = c.getResponseCode();
            } catch (IOException error) {
                c.disconnect();
                throw error;
            }
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String location = c.getHeaderField("Location");
                if (location == null || location.trim().isEmpty() || hop == 5) {
                    c.disconnect();
                    throw new IOException("invalid or excessive public resource redirect");
                }
                URL next = new URL(current, location);
                if ("https".equalsIgnoreCase(current.getProtocol()) && !"https".equalsIgnoreCase(next.getProtocol())) {
                    c.disconnect();
                    throw new IOException("blocked HTTPS to HTTP resource redirect");
                }
                boolean same = sameHttpOrigin(current, next);
                c.disconnect();
                current = next;
                if (!same) referer = "";
                continue;
            }
            if (code < 200 || code >= 300) {
                c.disconnect();
                throw new IOException("public resource HTTP " + code);
            }
            long declaredLength = c.getContentLengthLong();
            if (declaredLength > MAX_PUBLIC_RESPONSE_BYTES) {
                c.disconnect();
                throw new IOException("public resource exceeds the 64 MB response limit");
            }
            try {
                InputStream input = c.getInputStream();
                return new FilterInputStream(input) {
                    private long received;
                    private void count(int n) throws IOException {
                        if (n <= 0) return;
                        received += n;
                        if (received > MAX_PUBLIC_RESPONSE_BYTES) {
                            try { close(); } catch (IOException ignored) { }
                            throw new IOException("public resource exceeds the 64 MB response limit");
                        }
                    }
                    @Override public int read() throws IOException {
                        int value = super.read();
                        if (value >= 0) count(1);
                        return value;
                    }
                    @Override public int read(byte[] buffer, int offset, int length) throws IOException {
                        int n = super.read(buffer, offset, length);
                        count(n);
                        return n;
                    }
                    @Override public void close() throws IOException {
                        try { super.close(); } finally { c.disconnect(); }
                    }
                };
            } catch (IOException error) {
                c.disconnect();
                throw error;
            }
        }
        throw new IOException("too many public resource redirects");
    }

    private static boolean sameHttpOrigin(URL a, URL b) {
        int ap = a.getPort() >= 0 ? a.getPort() : a.getDefaultPort();
        int bp = b.getPort() >= 0 ? b.getPort() : b.getDefaultPort();
        return a.getProtocol().equalsIgnoreCase(b.getProtocol())
            && a.getHost().equalsIgnoreCase(b.getHost()) && ap == bp;
    }

    /**
     * Image hosts often use a different subdomain from the page (Supjav uses img.supjav.com).
     * Cookies are looked up for the IMAGE URL, so CookieManager applies its domain/path rules.
     */
    private static void applyPageHeaders(HttpURLConnection c, String imageUrl, String referer, boolean allowCookies) {
        c.setRequestProperty("Accept", "image/webp,image/apng,image/svg+xml,image/jpeg,image/*,*/*;q=0.8");
        c.setRequestProperty("Accept-Language", "id-ID,id;q=0.9,en-US;q=0.8,en;q=0.7");
        c.setRequestProperty("Cache-Control", "no-cache");
        if (referer != null && !referer.trim().isEmpty() && referer.length() <= 8192) {
            try {
                URL r = new URL(referer);
                if (("http".equalsIgnoreCase(r.getProtocol()) || "https".equalsIgnoreCase(r.getProtocol()))
                        && r.getHost() != null && !r.getHost().isEmpty() && r.getUserInfo() == null)
                    c.setRequestProperty("Referer", r.toExternalForm());
            } catch (Exception ignored) { }
        }
        if (allowCookies) {
            try {
                android.webkit.CookieManager cookies = android.webkit.CookieManager.getInstance();
                String cookie = imageUrl == null ? null : cookies.getCookie(imageUrl);
                if (cookie != null && !cookie.isEmpty()) c.setRequestProperty("Cookie", cookie);
            } catch (RuntimeException ignored) { }
        }
    }
}
