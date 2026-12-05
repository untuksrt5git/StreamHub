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
        int catalogs;
    }

    private Addons() { }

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
            connection = (HttpURLConnection) url.openConnection();
            connection.setConnectTimeout(9000);
            connection.setReadTimeout(9000);
            connection.setInstanceFollowRedirects(true);
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("User-Agent", "StreamHub/1.0 StremioAddonManager");
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) return "Manifest tidak dapat dibaca (HTTP " + status + ").";
            InputStream in = connection.getInputStream();
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int total = 0, n;
            while ((n = in.read(buffer)) != -1) {
                total += n;
                if (total > MAX_MANIFEST_BYTES) return "Manifest terlalu besar (maksimum 512 KB).";
                bytes.write(buffer, 0, n);
            }
            in.close();
            JSONObject manifest = new JSONObject(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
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
        } catch (java.net.SocketTimeoutException e) {
            return "Waktu pemeriksaan manifest habis. Coba lagi atau periksa koneksi.";
        } catch (Exception e) {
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

    static void remove(Context context, String address) {
        synchronized (Addons.class) {
            JSONArray next = new JSONArray();
            for (Entry e : list(context)) if (!e.url.equals(address)) next.put(toJson(e));
            App.prefs.edit().putString(PREF, next.toString()).apply();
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
            o.put("catalogs", e.catalogs);
        } catch (Exception ignored) { }
        return o;
    }
}
