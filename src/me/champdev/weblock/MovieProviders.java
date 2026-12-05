package me.champdev.weblock;

import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/** CUTAD MovieBox adapter. The API key stays in local app preferences and is sent as a header. */
final class MovieProviders {
    static final String BASE = "https://www.cutad.web.id/api/public";
    static final String PREF_KEY = "moviebox_cutad_key";
    private MovieProviders() { }

    static JSONObject request(String action, String id, String query) throws Exception {
        StringBuilder address = new StringBuilder(BASE).append("/moviebox?action=").append(Uri.encode(action));
        if (id != null && !id.isEmpty()) address.append("&id=").append(Uri.encode(id));
        if (query != null && !query.isEmpty()) address.append("&q=").append(Uri.encode(query));
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(address.toString()).openConnection();
            c.setRequestMethod("GET");
            c.setConnectTimeout(10000);
            c.setReadTimeout(18000);
            c.setRequestProperty("Accept", "application/json");
            c.setRequestProperty("User-Agent", "StreamHub/1.0");
            c.setRequestProperty("x-api-key", App.prefs.getString(PREF_KEY, ""));
            int code = c.getResponseCode();
            InputStream in = code >= 200 && code < 300 ? c.getInputStream() : c.getErrorStream();
            if (in == null) throw new Exception("HTTP " + code);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int total = 0, n;
            while ((n = in.read(buf)) != -1) {
                total += n;
                if (total > 2 * 1024 * 1024) throw new Exception("Respons API terlalu besar.");
                out.write(buf, 0, n);
            }
            in.close();
            JSONObject result = new JSONObject(new String(out.toByteArray(), "UTF-8"));
            if (code < 200 || code >= 300 || !result.optBoolean("status", code >= 200 && code < 300)) {
                String error = result.optString("error", "HTTP " + code);
                if (code == 401) error = "API key tidak valid atau sudah kedaluwarsa.";
                if (code == 404) error = "Provider MovieBox tidak tersedia pada layanan API.";
                if (code == 429) error = "Batas permintaan API tercapai. Coba lagi nanti.";
                throw new Exception(error);
            }
            return result;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    static JSONArray array(JSONObject response) {
        Object data = response.opt("data");
        if (data instanceof JSONArray) return (JSONArray) data;
        if (data instanceof JSONObject) {
            JSONArray one = new JSONArray();
            one.put(data);
            return one;
        }
        return new JSONArray();
    }

    static String text(JSONObject o, String... keys) {
        for (String key : keys) {
            String v = o.optString(key, "");
            if (!v.isEmpty() && !"null".equalsIgnoreCase(v)) return v;
        }
        return "";
    }

    static List<String> subtitles(JSONObject data) {
        List<String> out = new ArrayList<>();
        JSONArray a = data.optJSONArray("subtitles");
        if (a == null) return out;
        for (int i = 0; i < a.length(); i++) {
            JSONObject s = a.optJSONObject(i);
            if (s == null) continue;
            String u = text(s, "url", "src");
            if (u.startsWith("/")) u = "https://www.cutad.web.id" + u;
            if (!u.isEmpty()) out.add(u);
        }
        return out;
    }
}
