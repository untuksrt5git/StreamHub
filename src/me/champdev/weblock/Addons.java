package me.champdev.weblock;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Storage and manifest validation for the separate Nuvio / Stremio-compatible add-ons tab.
 * Add-ons are opt-in and never modify StreamHub's built-in sites/catalog.
 */
final class Addons {
    private static final String PREF = "stremio_addons";
    private static final int MAX_MANIFEST_BYTES = 512 * 1024;

    static final class Entry {
        String id = "", name = "", description = "", url = "";
        boolean enabled = true;
        String countryCode = "AUTO";
        int catalogs;
    }

    private Addons() { }

    /** Install the standard catalog + stream providers once, without overwriting user settings. */
    static void ensureDefaults(Context context) {
        synchronized (Addons.class) {
            List<Entry> current = list(context);
            boolean hasCinemeta = false, hasTorrentio = false;
            boolean hasNuvioHttp = false, hasHdHub = false, hasDirtyPink = false;
            for (Entry e : current) {
                String host = e.url.toLowerCase(java.util.Locale.ROOT);
                if (host.contains("v3-cinemeta.strem.io")) hasCinemeta = true;
                if (host.contains("torrentio.strem.fun")) hasTorrentio = true;
                if (host.contains("nuviostreams.hayd.uk")) hasNuvioHttp = true;
                if (host.contains("hdhub.thevolecitor.qzz.io")) hasHdHub = true;
                if (host.contains("dirty-pink.ers.pw")) hasDirtyPink = true;
            }
            JSONArray next = new JSONArray();
            boolean enableTorrentioForTest = !App.prefs.getBoolean("torrentio_test_enabled_v1", false);
            for (Entry e : current) {
                String host = e.url.toLowerCase(java.util.Locale.ROOT);
                if (enableTorrentioForTest && host.contains("torrentio.strem.fun")) e.enabled = true;
                next.put(toJson(e));
            }
            if (!hasCinemeta) {
                Entry e = new Entry();
                e.id = "com.linvo.cinemeta"; e.name = "Cinemeta"; e.description = "Katalog dan metadata film/serial";
                e.url = "https://v3-cinemeta.strem.io/manifest.json"; e.enabled = true;
                next.put(toJson(e));
            }
            if (!hasNuvioHttp) {
                Entry e = new Entry();
                e.id = "community.nuvio.http"; e.name = "Nuvio Streams (HTTP)";
                e.description = "Sumber HTTP langsung, tanpa torrent/P2P";
                e.url = "https://nuviostreams.hayd.uk/manifest.json"; e.enabled = true;
                next.put(toJson(e));
            }
            if (!hasHdHub) {
                Entry e = new Entry();
                e.id = "com.stremio.HdHub"; e.name = "HdHub";
                e.description = "Provider streaming film dan serial melalui URL langsung";
                e.url = "https://hdhub.thevolecitor.qzz.io/eyJ0b3Jib3giOiJ1bnNldCIsInF1YWxpdGllcyI6IjIxNjBwLDEwODBwLDcyMHAiLCJzb3J0IjoiZGVzYyJ9/manifest.json";
                e.enabled = true;
                next.put(toJson(e));
            }
            if (!hasTorrentio) {
                Entry e = new Entry();
                e.id = "com.stremio.torrentio.addon"; e.name = "Torrentio (opsional)";
                e.description = "Sumber torrent/P2P; uji peer dan metadata torrent";
                e.url = "https://torrentio.strem.fun/manifest.json"; e.enabled = true;
                next.put(toJson(e));
            }
            if (!hasDirtyPink) {
                Entry e = new Entry();
                e.id = "community.porn.tube"; e.name = "Porn Tube (Debrid, opsional)";
                e.description = "Provider premium yang terutama mengembalikan torrent/debrid; tidak menjamin URL MP4/HLS langsung. Aktifkan manual bila memang digunakan.";
                e.url = "https://dirty-pink.ers.pw/manifest.json"; e.enabled = false;
                next.put(toJson(e));
            }
            App.prefs.edit().putString(PREF, next.toString())
                .putBoolean("torrentio_test_enabled_v1", true).apply();
        }
    }

    static List<Entry> list(Context context) {
        List<Entry> out = new ArrayList<>();
        try {
            JSONArray all = new JSONArray(App.prefs.getString(PREF, "[]"));
            for (int i = 0; i < all.length(); i++) {
                JSONObject o = all.optJSONObject(i);
                if (o == null) continue;
                Entry e = new Entry();
                e.id = o.optString("id", "");
                e.name = o.optString("name", e.id);
                e.description = o.optString("description", "");
                e.url = o.optString("url", "");
                e.enabled = o.optBoolean("enabled", true);
                e.countryCode = o.optString("countryCode", "AUTO");
                e.catalogs = o.optInt("catalogs", 0);
                if (!e.url.isEmpty()) out.add(e);
            }
        } catch (Exception ignored) { }
        return out;
    }

    /** Fetch and validate a public Stremio manifest before storing it. Called on App.io, never the UI thread. */
    static String add(Context context, String address) {
        HttpURLConnection connection = null;
        try {
            URL url = new URL(address);
            String scheme = url.getProtocol();
            if (!"https".equalsIgnoreCase(scheme) && !"http".equalsIgnoreCase(scheme))
                return "URL manifest harus menggunakan HTTP atau HTTPS.";
            if (url.getHost() == null || url.getHost().isEmpty())
                return "Alamat manifest tidak valid.";
            JSONObject manifest;
            try {
                manifest = readJson(address);
            } catch (Exception networkError) {
                String message = networkError.getMessage();
                return "Manifest tidak dapat dibaca: " + (message == null ? networkError.getClass().getSimpleName() : message);
            }
            String id = manifest.optString("id", "").trim();
            String name = manifest.optString("name", "").trim();
            if (id.isEmpty() || name.isEmpty())
                return "Manifest tidak lengkap: properti id dan name wajib ada.";
            JSONArray catalogs = manifest.optJSONArray("catalogs");
            Entry entry = new Entry();
            entry.id = id;
            entry.name = name;
            entry.description = manifest.optString("description", "");
            entry.url = address;
            entry.catalogs = catalogs == null ? 0 : catalogs.length();

            synchronized (Addons.class) {
                List<Entry> current = list(context);
                JSONArray next = new JSONArray();
                boolean replaced = false;
                for (Entry old : current) {
                    if (old.url.equalsIgnoreCase(address) || old.id.equals(id)) {
                        if (!replaced) {
                            JSONObject item = toJson(entry);
                            item.put("enabled", old.enabled);
                            next.put(item);
                            replaced = true;
                        }
                    } else next.put(toJson(old));
                }
                if (!replaced) next.put(toJson(entry));
                App.prefs.edit().putString(PREF, next.toString()).commit();
            }
            return null;
        } catch (Exception e) {
            if (e instanceof java.net.SocketTimeoutException)
                return "Waktu pemeriksaan manifest habis. Coba lagi atau periksa koneksi.";
            return "Gagal memeriksa manifest: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    static void setEnabled(Context context, String address, boolean enabled) {
        synchronized (Addons.class) {
            JSONArray next = new JSONArray();
            for (Entry e : list(context)) {
                if (e.url.equals(address)) e.enabled = enabled;
                next.put(toJson(e));
            }
            App.prefs.edit().putString(PREF, next.toString()).apply();
        }
    }

    static void setCountry(Context context, String address, String countryCode) {
        synchronized (Addons.class) {
            JSONArray next = new JSONArray();
            for (Entry e : list(context)) {
                if (e.url.equals(address)) e.countryCode = countryCode == null ? "AUTO" : countryCode;
                next.put(toJson(e));
            }
            App.prefs.edit().putString(PREF, next.toString()).apply();
        }
    }

    static void remove(Context context, String address) {
        synchronized (Addons.class) {
            JSONArray next = new JSONArray();
            for (Entry e : list(context)) if (!e.url.equals(address)) next.put(toJson(e));
            App.prefs.edit().putString(PREF, next.toString()).apply();
        }
    }


    /** JSON backup for transferring the user's Stremio add-on list between installs/devices. */
    static String exportBackup(Context context) {
        JSONObject backup = new JSONObject();
        JSONArray items = new JSONArray();
        try {
            backup.put("format", "streamhub-stremio-addons");
            backup.put("version", 1);
            backup.put("exportedAt", System.currentTimeMillis());
            for (Entry e : list(context)) items.put(toJson(e));
            backup.put("addons", items);
        } catch (Exception ignored) { }
        return backup.toString();
    }

    /** Merge imported entries by manifest URL or add-on id; imported enabled flags are retained. */
    static String importBackup(Context context, String raw) {
        try {
            JSONObject backup = new JSONObject(raw);
            if (!"streamhub-stremio-addons".equals(backup.optString("format", ""))
                    || backup.optInt("version", 0) != 1)
                return "Format backup StreamHub tidak dikenal.";
            JSONArray imported = backup.optJSONArray("addons");
            if (imported == null || imported.length() == 0) return "File backup tidak berisi add-on.";
            synchronized (Addons.class) {
                java.util.LinkedHashMap<String, Entry> merged = new java.util.LinkedHashMap<>();
                for (Entry old : list(context)) merged.put(old.url.toLowerCase(java.util.Locale.ROOT), old);
                int valid = 0;
                for (int i = 0; i < imported.length(); i++) {
                    JSONObject o = imported.optJSONObject(i);
                    if (o == null) continue;
                    String id = o.optString("id", "").trim();
                    String name = o.optString("name", "").trim();
                    String address = o.optString("url", "").trim();
                    if (id.isEmpty() || name.isEmpty() || address.isEmpty()) continue;
                    URL parsed = new URL(address);
                    if (!"http".equalsIgnoreCase(parsed.getProtocol()) && !"https".equalsIgnoreCase(parsed.getProtocol())) continue;
                    Entry e = new Entry();
                    e.id = id; e.name = name; e.description = o.optString("description", "");
                    e.url = address; e.enabled = o.optBoolean("enabled", true); e.countryCode = o.optString("countryCode", "AUTO"); e.catalogs = o.optInt("catalogs", 0);
                    String key = address.toLowerCase(java.util.Locale.ROOT);
                    // Same ID at a changed URL should replace its previous entry rather than duplicate it.
                    String idKey = null;
                    for (java.util.Map.Entry<String, Entry> current : merged.entrySet())
                        if (current.getValue().id.equalsIgnoreCase(id)) { idKey = current.getKey(); break; }
                    if (idKey != null && !idKey.equals(key)) merged.remove(idKey);
                    merged.put(key, e);
                    valid++;
                }
                if (valid == 0) return "Tidak ditemukan add-on valid dalam backup.";
                JSONArray next = new JSONArray();
                for (Entry e : merged.values()) next.put(toJson(e));
                App.prefs.edit().putString(PREF, next.toString()).commit();
                return "Impor selesai: " + valid + " add-on dipulihkan. Add-on yang cocok diperbarui tanpa duplikasi.";
            }
        } catch (Exception error) {
            return "File backup gagal dibaca: " + (error.getMessage() == null ? "JSON tidak valid" : error.getMessage());
        }
    }

    // Stremio protocol transport used by AddonActivity. All network calls run on App.io.
    private static final long MANIFEST_CACHE_MS = 10L * 60L * 1000L;
    private static final java.util.HashMap<String, ManifestCache> MANIFEST_CACHE = new java.util.HashMap<>();
    private static final class ManifestCache {
        final JSONObject value;
        final long savedAt;
        ManifestCache(JSONObject value,long savedAt){this.value=value;this.savedAt=savedAt;}
    }

    /** Cache manifests briefly: stream/subtitle checks should not refetch the same manifest repeatedly. */
    static JSONObject manifest(String address) throws Exception {
        String key=normalizeManifest(address);
        ManifestCache cached;
        synchronized(MANIFEST_CACHE){cached=MANIFEST_CACHE.get(key);}
        long now=System.currentTimeMillis();
        if(cached!=null&&now-cached.savedAt<MANIFEST_CACHE_MS)return new JSONObject(cached.value.toString());
        try{
            JSONObject value=getJson(key);
            synchronized(MANIFEST_CACHE){MANIFEST_CACHE.put(key,new ManifestCache(new JSONObject(value.toString()),now));}
            return value;
        }catch(Exception error){
            // A temporarily unavailable provider may still have a recent known-good manifest.
            if(cached!=null&&now-cached.savedAt<60L*60L*1000L)return new JSONObject(cached.value.toString());
            throw error;
        }
    }

    static JSONArray catalogs(Entry entry) throws Exception {
        JSONArray a = manifest(entry.url).optJSONArray("catalogs");
        return a == null ? new JSONArray() : a;
    }

    static JSONArray metas(Entry entry, String type, String catalogId, String extra) throws Exception {
        return metas(entry, type, catalogId, extra, entry == null ? "AUTO" : entry.countryCode);
    }

    static JSONArray metas(Entry entry, String type, String catalogId, String extra, String countryCode) throws Exception {
        String path = "/catalog/" + pathPart(type) + "/" + pathPart(catalogId);
        if (extra != null && !extra.trim().isEmpty()) {
            String x = extra.trim();
            if (x.startsWith("{") && x.endsWith("}")) x = x.substring(1, x.length()-1);
            path += "/" + extraPath(x);
        }
        String address = endpoint(entry.url, path + ".json");
        if (countryCode != null && !"AUTO".equalsIgnoreCase(countryCode) && !countryCode.trim().isEmpty())
            address = appendQuery(address, "countryCode", countryCode.trim().toUpperCase(java.util.Locale.ROOT));
        JSONObject response = getJson(address);
        JSONArray a = response.optJSONArray("metas");
        return a == null ? new JSONArray() : a;
    }

    static JSONObject meta(Entry entry, String type, String id) throws Exception {
        JSONObject response = getJson(endpoint(entry.url, "/meta/" + pathPart(type) + "/" + pathPart(id) + ".json"));
        JSONObject value = response.optJSONObject("meta");
        if (value == null) throw new Exception("Respons add-on tidak memiliki objek meta.");
        return value;
    }

    static JSONArray streams(Entry entry, String type, String id) throws Exception {
        JSONObject response = getJson(endpoint(entry.url, "/stream/" + pathPart(type) + "/" + pathPart(id) + ".json"));
        JSONArray a = response.optJSONArray("streams");
        return a == null ? new JSONArray() : a;
    }

    /** Fetch the dedicated Stremio subtitles resource (separate from inline stream.subtitles). */
    static JSONArray subtitles(Entry entry, String type, String id) throws Exception {
        JSONObject response = getJson(endpoint(entry.url, "/subtitles/" + pathPart(type) + "/" + pathPart(id) + ".json"));
        JSONArray a = response.optJSONArray("subtitles");
        return a == null ? new JSONArray() : a;
    }

    private static String normalizeManifest(String address) throws Exception {
        URL u = new URL(address);
        String path = u.getPath();
        if (path == null || path.isEmpty()) path = "/";
        if (!path.endsWith("/manifest.json")) {
            if (path.endsWith("/")) path += "manifest.json";
            else path += "/manifest.json";
        }
        return new URL(u.getProtocol(), u.getHost(), u.getPort(), path + (u.getQuery() == null ? "" : "?" + u.getQuery())).toString();
    }

    private static String appendQuery(String address, String name, String value) throws Exception {
        URL u = new URL(address);
        String query = u.getQuery();
        String pair = java.net.URLEncoder.encode(name, "UTF-8") + "=" + java.net.URLEncoder.encode(value, "UTF-8");
        return new URL(u.getProtocol(), u.getHost(), u.getPort(), u.getPath()
                + (query == null || query.isEmpty() ? "?" : "?" + query + "&") + pair).toString();
    }

    private static String endpoint(String address, String route) throws Exception {
        URL u = new URL(address);
        String path = u.getPath();
        if (path == null || path.isEmpty()) path = "/";
        int cut = path.lastIndexOf("/manifest.json");
        if (cut >= 0 && cut + "/manifest.json".length() == path.length()) path = path.substring(0, cut);
        else if (path.endsWith("/")) path = path.substring(0, path.length()-1);
        path += route;
        // Keep query-based add-on configuration/API keys when building resource URLs.
        return new URL(u.getProtocol(), u.getHost(), u.getPort(), path + (u.getQuery() == null ? "" : "?" + u.getQuery())).toString();
    }

    private static String extraPath(String value) throws Exception {
        String[] pairs=value.split("&");
        StringBuilder out=new StringBuilder();
        for(String pair:pairs){
            if(pair.isEmpty())continue;
            int equals=pair.indexOf('=');
            if(out.length()>0)out.append("&");
            if(equals<0)out.append(pathPart(pair));
            else out.append(pathPart(pair.substring(0,equals))).append("=")
                    .append(pathPart(pair.substring(equals+1)));
        }
        return out.toString();
    }

    private static String pathPart(String value) throws Exception {
        return java.net.URLEncoder.encode(value == null ? "" : value, "UTF-8").replace("+", "%20");
    }

    private static JSONObject getJson(String address) throws Exception {
        return readJson(address);
    }

    /** Try direct first, then WARP. Every hop is checked before connecting; redirects are never automatic. */
    private static JSONObject readJson(String address) throws Exception {
        Exception directError;
        try {
            return readJsonConnection(openAddonConnection(address, java.net.Proxy.NO_PROXY));
        } catch (Exception e) {
            directError = e;
        }
        try {
            return readJsonConnection(openAddonConnection(address, Warp.providerProxyFor(new URL(address).getHost())));
        } catch (Exception e) {
            e.addSuppressed(directError);
            throw e;
        }
    }

    private static HttpURLConnection openAddonConnection(String address, java.net.Proxy proxy) throws Exception {
        URL current = new URL(address);
        for (int hop = 0; hop <= 5; hop++) {
            // Add-on manifests are public endpoints; private, loopback, link-local,
            // reserved and special-use destinations are never valid here.
            NuvioNetworkGuard.validate(current);
            HttpURLConnection connection = Warp.connect(current.toString(), proxy, 10000, 12000);
            connection.setInstanceFollowRedirects(false);
            final int status;
            try {
                status = connection.getResponseCode();
            } catch (Exception failure) {
                connection.disconnect();
                throw failure;
            }
            if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                String location = connection.getHeaderField("Location");
                connection.disconnect();
                if (location == null || location.trim().isEmpty() || hop == 5)
                    throw new java.io.IOException("Redirect add-on tidak valid atau terlalu banyak.");
                URL next = new URL(current, location);
                if ("https".equalsIgnoreCase(current.getProtocol()) && !"https".equalsIgnoreCase(next.getProtocol()))
                    throw new SecurityException("Redirect add-on menurunkan HTTPS ke HTTP.");
                current = next;
                continue;
            }
            if (status < 200 || status >= 300) {
                connection.disconnect();
                throw new java.io.IOException("HTTP " + status + " saat mengakses add-on.");
            }
            return connection;
        }
        throw new java.io.IOException("Terlalu banyak redirect add-on.");
    }

    private static JSONObject readJsonConnection(HttpURLConnection connection) throws Exception {
        try {
            connection.setConnectTimeout(10000);
            connection.setReadTimeout(12000);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("User-Agent", "StreamHub/1.0 Stremio");
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) throw new Exception("HTTP " + status + " saat mengakses add-on.");
            InputStream in = connection.getInputStream();
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int total = 0, n;
            while ((n = in.read(buffer)) != -1) {
                total += n;
                if (total > MAX_MANIFEST_BYTES) throw new Exception("Respons add-on terlalu besar.");
                bytes.write(buffer, 0, n);
            }
            in.close();
            return new JSONObject(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
        } finally {
            connection.disconnect();
        }
    }

    private static JSONObject toJson(Entry e) {
        JSONObject o = new JSONObject();
        try {
            o.put("id", e.id);
            o.put("name", e.name);
            o.put("description", e.description);
            o.put("url", e.url);
            o.put("enabled", e.enabled);
            o.put("countryCode", e.countryCode == null ? "AUTO" : e.countryCode);
            o.put("catalogs", e.catalogs);
        } catch (Exception ignored) { }
        return o;
    }
}
