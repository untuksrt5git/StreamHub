package me.champdev.weblock;

import android.net.Uri;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/** Spots the video stream a page starts (HLS/DASH manifest, subtitle files) from the WebView's requests, so it can play natively. */
final class Sniffer {
    static final class Hit {
        final String url;
        final boolean dash, master, mp4;
        final Map<String, String> headers;

        Hit(String url, boolean dash, Map<String, String> headers, boolean confirmedMp4) {
            this.url = url;
            this.dash = dash;
            this.mp4 = confirmedMp4 || isMp4(url);
            // by the file's name, not the whole address: a show called "MasterChef" in the folder made every quality a "master"
            String p = path(url);
            this.master = !dash && p.substring(p.lastIndexOf('/') + 1).contains("master");
            this.headers = headers == null ? Collections.emptyMap() : new HashMap<>(headers);
        }
    }

    private final List<Hit> manifests = new CopyOnWriteArrayList<>();
    private final List<String> subs = new CopyOnWriteArrayList<>();
    final Map<String, String> subLabels = new java.util.concurrent.ConcurrentHashMap<>();
    // Request headers are keyed by the exact subtitle URL; they stay scoped to that host/track.
    final Map<String, Map<String, String>> subHeaders = new java.util.concurrent.ConcurrentHashMap<>();
    interface GenerationCallback { void run(int generation); }
    private final GenerationCallback onSeen, onFound;
    private volatile boolean armed = true, pending;
    private volatile int generation;
    private volatile String handed = "";   // folder of the stream last given to the player
    private String key = "";
    // The stream being left behind when another episode is picked: its requests must not be mistaken for the new one
    private final List<String> stale = new CopyOnWriteArrayList<>();
    private volatile long staleAt;

    /** @param onSeen runs on the main thread when a stream first shows up; @param onFound runs there shortly after, to hand it over */
    Sniffer(GenerationCallback onSeen, GenerationCallback onFound) {
        this.onSeen = onSeen;
        this.onFound = onFound;
    }

    int generation() { return generation; }

    /** Invalidate callbacks already queued for a document that has begun navigating. */
    synchronized void invalidateCallbacks() {
        generation++;
        pending = false;
    }

    /**
     * A new page (host or path changed) starts over; the same page keeps what it has. Main thread.
     * After a hand-off the site's player is still alive while the next episode loads, so the stream just watched stays ignored until a different one shows up.
     */
    synchronized void page(String url) {
        String k = path(url);
        if (k.equals(key)) return;
        key = k;
        if (handed.isEmpty()) fresh(); else switching();
    }

    /** A deliberate reload starts a clean scan; the same signed media URL must be eligible again. */
    synchronized void reload(String url) {
        key = path(url);
        stale.clear();
        fresh();
    }

    /** A same-path main-frame load is a reload: allow the same media URL to be captured again. */
    synchronized void navigate(String url) {
        String k = path(url);
        boolean same = k.equals(key);
        key = k;
        if (same) {
            // switching() deliberately marks the previous stream stale for SPA episode changes.
            // A main-frame reload of this same page must not reject that exact stream URL.
            stale.clear();
            fresh();
        } else if (handed.isEmpty()) fresh();
        else switching();
    }

    /** Forget what was seen and watch for the next stream (new page, or another server picked). */
    synchronized void fresh() {
        generation++;
        // A queued callback from the previous generation may return early without
        // clearing pending. Always reopen callback scheduling for the new scan.
        pending = false;
        manifests.clear();
        since = 0;
        last = null;
        latestHtml5 = null;
        requestSerial = 0;
        handedSerial = -1;
        subs.clear();
        subLabels.clear();
        subHeaders.clear();
        observedAuthorization.clear();
        armed = true;
        handed = "";
    }

    /** Another episode is coming: forget the current stream but ignore it (its playlists, its folder) until a different one shows up. */
    synchronized void switching() {
        stale.clear();
        // Remember exact requests, including their query strings. A server switch may reuse
        // the same CDN path with a fresh signed token; path-only matching rejects that new stream.
        for (Hit h : manifests) stale.add(h.url);
        if (last != null) stale.add(last.url);
        staleAt = System.currentTimeMillis();
        fresh();
    }

    private boolean isStale(String url) {
        if (stale.isEmpty()) return false;
        if (System.currentTimeMillis() - staleAt > 90000) { stale.clear(); return false; }
        // Block only the exact old signed URL. Do not treat a new token on the same
        // host/path as the old stream, and do not block an entirely different server.
        for (String old : stale) if (old.equals(url)) return true;
        return false;
    }

    /** This stream went to the player: stay quiet about it (and its own variants) until a different one shows up. */
    synchronized void handedOff(Hit h) {
        stale.clear();
        armed = false;
        handed = folder(h.url);
        since = manifests.size();
        handedSerial = requestSerial;
        latestHtml5 = null;
    }

    // Only streams requested after the last hand-off belong to the next page selection.
    // Keep a request serial too: a repeated URL can be requested again without adding
    // another entry to manifests, while an old cached stream must never be reused.
    private volatile int since;
    private volatile long requestSerial;
    private volatile long handedSerial = -1;

    // Same host and one folder inside the other = the same stream's playlists; anything else is another server
    private static boolean related(String a, String b) {
        return a.startsWith(b) || b.startsWith(a);
    }

    private static String safeHost(String address) {
        try { return new java.net.URL(address).getHost(); }
        catch (Exception ignored) { return "invalid"; }
    }

    static String folder(String url) {
        String p = path(url);
        return p.substring(0, p.lastIndexOf('/') + 1);
    }

    /** Any WebView thread. */
    // A site's own clip before the video (one site's 12 s "/promo/" bumper): never the stream to hand over
    static final java.util.regex.Pattern PROMO = java.util.regex.Pattern.compile("/(promo|promos|preroll|pre-roll|bumper|bumpers)/");

    private final Map<String, Map<String, String>> mediaHeaders = new java.util.concurrent.ConcurrentHashMap<>();
    // Authorization observed on the exact subresource URL, retained briefly for extensionless HTML5 media.
    // Never log values; PublicMediaDataSource drops it automatically on cross-origin redirects.
    private final Map<String, String> observedAuthorization = new java.util.concurrent.ConcurrentHashMap<>();

    void captureAuthorization(String url, Map<String, String> headers, int expectedGeneration) {
        if (url == null || headers == null || generation != expectedGeneration) return;
        String authorization = null;
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase("Authorization")) {
                authorization = entry.getValue();
                break;
            }
        }
        if (authorization == null || authorization.isEmpty() || authorization.length() > 8192
                || authorization.indexOf('\r') >= 0 || authorization.indexOf('\n') >= 0) return;
        observedAuthorization.put(url, authorization);
        if (observedAuthorization.size() > 64) {
            java.util.Iterator<String> keys = observedAuthorization.keySet().iterator();
            while (observedAuthorization.size() > 64 && keys.hasNext()) {
                String key = keys.next();
                if (!url.equals(key)) observedAuthorization.remove(key);
            }
        }
    }

    Map<String, String> headersFor(String url) {
        Map<String, String> h = mediaHeaders.get(url);
        Map<String, String> result = h == null ? new HashMap<>() : new HashMap<>(h);
        String authorization = observedAuthorization.get(url);
        if (authorization != null) result.put("Authorization", authorization);
        return result.isEmpty() ? Collections.emptyMap() : result;
    }

    private final java.util.Set<String> probed = java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<>());
    // HTML5 bridge confirmation and player-referer request confirmation are keyed by the complete signed URL.
    private final java.util.Set<String> html5Confirmed = java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<>());
    private final java.util.Set<String> confirmedMp4 = java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<>());
    private final Map<String, Object> probeLocks = new java.util.concurrent.ConcurrentHashMap<>();

    void request(String url, Map<String, String> headers) {
        request(url, headers, generation);
    }

    void request(String url, Map<String, String> headers, int expectedGeneration) {
        String p = path(url);
        if (generation != expectedGeneration) return;
        boolean mp4 = isMp4(url);
        if (mp4 && headers != null && !headers.isEmpty()) mediaHeaders.put(url, new HashMap<>(headers));

        // LuluStream can publish a JWPlayer playlist as /master.txt instead of .m3u8.
        boolean hls = p.endsWith(".m3u8") || p.endsWith("/master.txt") || p.endsWith("master.txt");
        boolean dash = p.endsWith(".mpd"), flv = p.endsWith(".flv");
        if (hls || dash || flv) manifest(url, dash, headers, expectedGeneration);
        // NetShort identifies its opaque progressive URL explicitly in the query. It is already a real media request,
        // so do not issue a separate Range probe (which can race the signed URL/cache request).
        else if (hasMp4Mime(url)) {
            confirmedMp4.add(url);
            manifest(url, false, headers, expectedGeneration);
        } else if (isOpaquePlayerVideoRequest(url, headers)) {
            // Dood/Lulu may use an extensionless CDN URL after their player resolves a token.
            // Only a video/range request carrying a token and a trusted provider-page Referer is eligible.
            confirmedMp4.add(url);
            html5Confirmed.add(url);
            if (headers != null && !headers.isEmpty()) mediaHeaders.put(url, new HashMap<>(headers));
            String referer = header(headers, "Referer");
            String refHost = "";
            try { refHost = new java.net.URL(referer).getHost().toLowerCase(java.util.Locale.ROOT); }
            catch (Exception ignored) { }
            android.util.Log.i("StreamHubMedia", "opaque source accepted provider="
                + (isLuluPlayerHost(refHost) ? "LuluStream" : "DoodStream")
                + " mediaHost=" + safeHost(url));
            manifest(url, false, headers, expectedGeneration);
        } else if (p.endsWith(".mp4") && probed.add(url)) App.io.execute(() -> {
            if (wholeMovie(url, headers) && generation == expectedGeneration)
                manifest(url, false, headers, expectedGeneration);
        });
        else if (p.endsWith(".vtt") || p.endsWith(".srt")) subtitle(url, null, headers, expectedGeneration);
    }

    /** A real HTML5 video source is sufficient evidence; never probe that same signed URL. */
    void html5(String url, Map<String, String> headers) {
        html5(url, headers, isMp4(url));
    }

    /** Preserve the explicit media type reported by HTMLMediaElement, including extensionless MP4 and DASH. */
    void html5(String url, Map<String, String> headers, boolean progressiveMp4) {
        html5(url, headers, progressiveMp4, false);
    }

    /**
     * Register the exact source selected by a live HTML5 video element.
     * This is kept separately from the network candidate ranking: pages often request an ad MP4
     * and the episode HLS/DASH playlist in the same browsing session.
     */
    void html5(String url, Map<String, String> headers, boolean progressiveMp4, boolean dash) {
        if (url == null) return;
        Object lock = probeLocks.computeIfAbsent(url, ignored -> new Object());
        synchronized (lock) {
            html5Confirmed.add(url);
            if (progressiveMp4) confirmedMp4.add(url);
            synchronized (this) {
                long before = requestSerial;
                manifest(url, dash, headers, generation);
                // Only promote a candidate accepted in the current generation. Never replace
                // the active source with a stale, blocked, or otherwise rejected URL.
                if (requestSerial > before && last != null && url.equals(last.url))
                    latestHtml5 = last;
            }
        }
    }

    boolean isHtml5Confirmed(String url) {
        return html5Confirmed.contains(url);
    }

    /**
     * Some servers give the page's player a plain MP4 (".../video.mp4"), so no playlist goes by to hand over. A whole movie
     * (over 100 MB, by the size its server reports) goes to the player; a short ad does not.
     */
    private boolean wholeMovie(String url, Map<String, String> headers) {
        Object lock = probeLocks.computeIfAbsent(url, ignored -> new Object());
        synchronized (lock) {
            // Re-check at the last possible point before opening the socket. html5()
            // records its confirmation under the same per-URL lock, closing the queued-task race.
            if (isHtml5Confirmed(url)) return false;
            return probeWholeMovie(url, headers);
        }
    }

    private static boolean probeWholeMovie(String url, Map<String, String> headers) {
        java.net.HttpURLConnection c = null;
        try {
            java.net.Proxy proxy = Warp.proxyFor(Uri.parse(url).getHost());
            NuvioNetworkGuard.validateForProxy(new java.net.URL(url), proxy);
            c = Warp.connect(url, proxy, 8000, 8000);
            c.setInstanceFollowRedirects(false);
            if (headers != null) for (Map.Entry<String, String> h : headers.entrySet()) c.setRequestProperty(h.getKey(), h.getValue());
            c.setRequestProperty("Range", "bytes=0-0");
            c.getResponseCode();
            String range = c.getHeaderField("Content-Range");
            long size = range != null && range.contains("/") ? Long.parseLong(range.substring(range.lastIndexOf('/') + 1).trim()) : c.getContentLengthLong();
            return size > 100_000_000L;
        } catch (Exception e) {
            return false;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** A subtitle file exposed by the page player's own track/settings menu. Any thread. */
    void subtitle(String url, String label) {
        subtitle(url, label, null);
    }

    /** A subtitle exposed by a <track> element or a subtitle request. Keep its own headers for authenticated CDNs. */
    void subtitle(String url, String label, Map<String, String> headers) {
        subtitle(url, label, headers, generation);
    }

    private synchronized void subtitle(String url, String label, Map<String, String> headers, int expectedGeneration) {
        if (generation != expectedGeneration || url == null || !url.matches("(?i)https?://.+")) return;
        if (label != null && !label.trim().isEmpty()) subLabels.put(url, label.trim());
        if (headers != null && !headers.isEmpty()) {
            Map<String, String> safe = new HashMap<>();
            for (Map.Entry<String, String> h : headers.entrySet()) {
                String key = h.getKey();
                if (key == null || h.getValue() == null) continue;
                if (key.equalsIgnoreCase("Host") || key.equalsIgnoreCase("Content-Length") ||
                    key.equalsIgnoreCase("Connection") || key.equalsIgnoreCase("Accept-Encoding")) continue;
                safe.put(key, h.getValue());
            }
            if (!safe.isEmpty()) subHeaders.put(url, safe);
        }
        if (subs.size() < 12 && !subs.contains(url)) subs.add(url);
    }

    /** A playlist the page downloaded under a URL with no .m3u8 in it (found by its first bytes). Any thread. */
    void manifest(String url, boolean dash, Map<String, String> headers) {
        manifest(url, dash, headers, generation);
    }

    private synchronized void manifest(String url, boolean dash, Map<String, String> headers, int expectedGeneration) {
        if (generation != expectedGeneration || PROMO.matcher(path(url)).find()) return;
        int callbackGeneration = expectedGeneration;
        String host = Uri.parse(url).getHost();
        boolean diagnosticCandidate = confirmedMp4.contains(url) || html5Confirmed.contains(url)
            || path(url).endsWith("/master.txt") || hasMp4Mime(url);
        if (host == null) {
            if (diagnosticCandidate) android.util.Log.w("StreamHubMedia", "candidate rejected: missing host");
            return;
        }
        if (AdBlock.enabled() && AdBlock.blocked(host)) {
            if (diagnosticCandidate) android.util.Log.w("StreamHubMedia", "candidate rejected by adblock host=" + host);
            return;
        }
        if (manifests.size() >= 20) {
            if (diagnosticCandidate) android.util.Log.w("StreamHubMedia", "candidate rejected: source limit reached");
            return;
        }
        if (isStale(url)) {
            if (diagnosticCandidate) android.util.Log.w("StreamHubMedia", "candidate rejected as stale host=" + host);
            return;
        }
        // After Back, a stream from somewhere else (the user picked another server on the page) goes native again.
        // Reset first, then record this request as the first stream of the new hand-off window.
        if (!armed && !handed.isEmpty() && !related(handed, folder(url))) {
            fresh();
            callbackGeneration = generation;
        }
        final int notifyGeneration = callbackGeneration;
        Hit hit = new Hit(url, dash, headers, confirmedMp4.contains(url));
        if (diagnosticCandidate) android.util.Log.i("StreamHubMedia", "candidate accepted type="
            + (hit.mp4 ? "MP4" : dash ? "DASH" : "HLS") + " host=" + host);
        last = hit;
        requestSerial++;
        // A repeated URL may be requested again for a new Shorts clip; refresh last/serial even
        // when the URL is already in the unique manifest list.
        for (Hit h : manifests) if (h.url.equals(url)) return;
        manifests.add(hit);
        // Wait a moment: a master playlist usually follows the variant that was asked for first
        if (armed && !pending) {
            pending = true;
            App.main.post(() -> {
                if (generation == notifyGeneration && armed) onSeen.run(notifyGeneration);
            });
            App.main.postDelayed(() -> {
                if (generation != notifyGeneration) return;
                pending = false;
                if (armed) onFound.run(notifyGeneration);
            }, 700);
        }
    }

    boolean has() {
        return !manifests.isEmpty();
    }

    private volatile Hit last;   // the newest stream the page asked for, even one held back as the old one
    private volatile Hit latestHtml5; // exact source most recently selected by a live HTML5 video element

    /** Immutable resolver view of the current best candidate; does not change candidate selection. */
    ResolvedStream bestResolved(String sourcePage, String sourceFrame) {
        return bestResolved(best(), sourcePage, sourceFrame);
    }

    /** Adapter for the exact candidate selected by the existing handoff path. */
    ResolvedStream bestResolved(Hit selected, String sourcePage, String sourceFrame) {
        return selected == null ? null : ResolvedStream.fromSnifferHit(selected, sourcePage, sourceFrame);
    }

    /** What the page plays right now, also when it was held back (a switch that did not happen): for the AnantPlayer button. */
    Hit lastSeen() {
        // The HTML5 selection is current only while it is still the newest media candidate.
        // A later network-discovered playlist may be the post-ad episode (including MSE players
        // whose video.currentSrc is blob:). Do not let the earlier ad HTML5 URL pin the handoff.
        Hit activeHtml5 = latestHtml5;
        if (activeHtml5 != null && activeHtml5 == last) return activeHtml5;
        // The most recently accepted media request is stronger than a global MP4-first ranking:
        // pages commonly request an ad MP4, then the actual episode HLS/DASH manifest.
        if (requestSerial > handedSerial && last != null) return last;
        Hit b = best();
        if (b != null) return b;
        return null;
    }

    /** A switch that did not happen: the stream the page still plays is the one to hand over again. */
    synchronized void unswitch() {
        stale.clear();
        Hit h = last;
        fresh();
        if (h != null) manifest(h.url, h.dash, h.headers, generation);
    }

    /** HLS before DASH; among HLS the newest master playlist, else the first one asked for. */
    Hit best() {
        Hit latestMp4 = null, firstHls = null, masterHls = null, firstDash = null;
        Hit[] all = manifests.toArray(new Hit[0]);
        // An empty window means there is no new stream yet. Never fall back to the
        // previous window: that is how a Shorts page can replay the first clip forever.
        int start = Math.max(0, Math.min(since, all.length));
        for (int i = start; i < all.length; i++) {
            Hit h = all[i];
            if (h.mp4) {
                latestMp4 = h;
                continue;
            }
            if (h.dash) {
                if (firstDash == null) firstDash = h;
                continue;
            }
            if (firstHls == null) firstHls = h;
            if (h.master) masterHls = h;
        }
        // A MIME-confirmed progressive MP4 (including NetShort's opaque CDN URL) is an exact file stream.
        // Prefer it over secondary manifests requested by the same page; retain the established HLS/DASH order otherwise.
        return latestMp4 != null ? latestMp4
            : masterHls != null ? masterHls : firstHls != null ? firstHls : firstDash;
    }

    List<String> subtitles() {
        return subs;
    }

    // A proxy carries the real address in its query (/proxy/hls?url=https%3A%2F%2Fcdn/.../master.m3u8): that address is the stream
    static final java.util.regex.Pattern CARRIED = java.util.regex.Pattern.compile("[?&][^=&]+=(https?(?::|%3A)[^&]+)", java.util.regex.Pattern.CASE_INSENSITIVE);

    static final java.util.regex.Pattern MEDIA = java.util.regex.Pattern.compile("(?i)\\.(m3u8|mpd|flv|mp4|vtt|srt)$|/master\\.txt$");

    /** Detect Streamtape's direct media endpoint only when it is used on the Streamtape host. */
    static boolean isStreamtapeGetVideo(String url) {
        if (url == null) return false;
        try {
            String host = Uri.parse(url).getHost();
            return host != null
                && (host.equalsIgnoreCase("streamtape.com") || host.toLowerCase(java.util.Locale.ROOT).endsWith(".streamtape.com"))
                && path(url).endsWith("/get_video");
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    /** Detect progressive MP4 by its path, explicit MIME query, or Streamtape's direct get_video endpoint. */
    static boolean isMp4(String url) {
        return url != null && (path(url).endsWith(".mp4") || hasMp4Mime(url) || isStreamtapeGetVideo(url));
    }

    private static String header(Map<String, String> headers, String name) {
        if (headers == null || name == null) return null;
        for (Map.Entry<String, String> entry : headers.entrySet())
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(name)) return entry.getValue();
        return null;
    }

    static boolean isLuluPlayerHost(String host) {
        if (host == null) return false;
        String h = host.toLowerCase(java.util.Locale.ROOT);
        for (String domain : new String[]{"lulustream.com", "luluvdo.com", "luluvdoo.com", "luluvid.com", "lulu.st", "kinoger.pw"})
            if (h.equals(domain) || h.endsWith("." + domain)) return true;
        return false;
    }

    static boolean isDoodPlayerHost(String host) {
        if (host == null) return false;
        String h = host.toLowerCase(java.util.Locale.ROOT);
        for (String domain : new String[]{"dood.la", "doods.pro", "dsvplay.com", "d0000d.com", "d000d.com",
                "doodstream.com", "dooood.com", "dood.wf", "dood.cx", "dood.sh", "dood.watch", "dood.pm",
                "dood.to", "dood.so", "dood.ws", "dood.yt", "dood.li", "ds2play.com", "ds2video.com",
                "vide0.net", "myvidplay.com", "playmogo.com"})
            if (h.equals(domain) || h.endsWith("." + domain)) return true;
        return false;
    }

    /** True only for tokenized video/range requests referred by a known LuluStream or DoodStream player page. */
    static boolean isOpaquePlayerVideoRequest(String url, Map<String, String> headers) {
        if (url == null || headers == null) return false;
        String referer = header(headers, "Referer");
        if (referer == null || referer.isEmpty()) return false;
        try {
            String refHost = new java.net.URL(referer).getHost();
            if (!isLuluPlayerHost(refHost) && !isDoodPlayerHost(refHost)) return false;
            String token = Uri.parse(url).getQueryParameter("token");
            if (token == null || token.trim().isEmpty()) return false;
            String destination = header(headers, "Sec-Fetch-Dest");
            String range = header(headers, "Range");
            String accept = header(headers, "Accept");
            boolean videoDestination = destination != null && destination.equalsIgnoreCase("video");
            boolean ranged = range != null && range.toLowerCase(java.util.Locale.ROOT).startsWith("bytes=");
            boolean videoAccept = accept != null && accept.toLowerCase(java.util.Locale.ROOT).contains("video/");
            return videoDestination || ranged || videoAccept;
        } catch (Exception ignored) {
            return false;
        }
    }

    static boolean hasMp4Mime(String url) {
        if (url == null) return false;
        try {
            String mime = Uri.parse(url).getQueryParameter("mime_type");
            return mime != null && ("video_mp4".equalsIgnoreCase(mime.trim())
                || "video/mp4".equalsIgnoreCase(mime.trim()));
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    static String path(String url) {
        java.util.regex.Matcher m = CARRIED.matcher(url);
        // not when the address itself is the stream (master.m3u8?ref=https://site): that query only says where it was asked from
        if (!MEDIA.matcher(plain(url)).find() && m.find()) {
            try {
                String inner = java.net.URLDecoder.decode(m.group(1), "UTF-8");
                if (inner.startsWith("http")) url = inner;
            } catch (Exception ignored) { }
        }
        return plain(url).toLowerCase(java.util.Locale.ROOT);
    }

    /** The address without its query and fragment. */
    static String plain(String url) {
        int q = url.length();
        for (char c : new char[]{'?', '#'}) {
            int i = url.indexOf(c);
            if (i >= 0 && i < q) q = i;
        }
        return url.substring(0, q);
    }
}
