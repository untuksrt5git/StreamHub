package me.champdev.weblock;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.net.URL;

/** Validates downloaded source payloads before they can replace the last usable cache. */
final class SourcePayloadValidator {
    private static final String[] SITE_ROWS = {"movies", "tv", "sports", "anime", "live", "more"};
    private static final String[] DEEPLINK_TEMPLATES = {"movie", "tv", "episode", "anime"};

    private SourcePayloadValidator() { }

    /** Removes a UTF-8 BOM that would otherwise make JSONObject reject an otherwise valid JSON file. */
    static String normalize(String text) {
        if (text == null) return null;
        return text.startsWith("\uFEFF") ? text.substring(1) : text;
    }

    static boolean isValid(String type, String text) {
        if (type == null || text == null) return false;
        String value = normalize(text).trim();
        if (value.isEmpty()) return false;
        if ("playlist".equals(type)) return hasPlaylistEntry(value);
        if ("index".equals(type)) return IndexManifest.parse(value).valid();
        if (!"sites".equals(type) && !"deeplinks".equals(type)) return false;
        try {
            JSONObject root = new JSONObject(value);
            return "sites".equals(type) ? hasSiteEntry(root) : hasDeeplinkEntry(root);
        } catch (JSONException invalid) {
            return false;
        }
    }

    private static boolean hasSiteEntry(JSONObject root) {
        JSONObject rows = root.optJSONObject("rows");
        for (String key : SITE_ROWS) {
            if (rows != null && hasSiteArray(rows.optJSONArray(key))) return true;
        }
        JSONObject languages = root.optJSONObject("languages");
        for (java.util.Iterator<String> it = languages == null ? null : languages.keys();
             it != null && it.hasNext();) {
            if (hasSiteArray(languages.optJSONArray(it.next()))) return true;
        }
        return false;
    }

    private static boolean hasSiteArray(JSONArray items) {
        for (int i = 0; items != null && i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null) continue;
            String name = item.optString("name", "").trim();
            String address = item.optString("url", "").trim();
            if (!name.isEmpty() && isHttpUrl(address)) return true;
        }
        return false;
    }

    private static boolean hasDeeplinkEntry(JSONObject root) {
        for (java.util.Iterator<String> it = root.keys(); it.hasNext();) {
            String host = it.next();
            if (host == null || host.trim().isEmpty() || host.startsWith("@")) continue;
            JSONObject templates = root.optJSONObject(host);
            if (templates == null) continue;
            for (String key : DEEPLINK_TEMPLATES) {
                String value = templates.optString(key, "").trim();
                if (!value.isEmpty() && !"null".equalsIgnoreCase(value)) return true;
            }
        }
        return false;
    }

    private static boolean isHttpUrl(String value) {
        if (value == null || value.trim().isEmpty()) return false;
        try {
            URL url = new URL(value.trim());
            return ("http".equalsIgnoreCase(url.getProtocol()) || "https".equalsIgnoreCase(url.getProtocol()))
                && url.getHost() != null && !url.getHost().isEmpty() && url.getUserInfo() == null;
        } catch (Exception invalid) {
            return false;
        }
    }

    /** Mirrors the playlist parser's requirement: a named EXTINF record followed by a usable media URL. */
    private static boolean hasPlaylistEntry(String text) {
        String pendingName = null;
        for (String raw : text.split("\\r?\\n")) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("#EXTINF")) {
                pendingName = displayName(line);
                continue;
            }
            if (pendingName == null || line.startsWith("#")) continue;
            boolean named = pendingName.codePoints().anyMatch(Character::isLetter);
            // Match Iptv.parse(): ordinary HTTP(S) lines or the app's "stalker:" pseudo-URL.
            boolean media = (line.startsWith("http") && isHttpUrl(line)) || line.startsWith("stalker:");
            if (named && media) return true;
            pendingName = null;
        }
        return false;
    }

    /** Use the last comma outside quotes, matching Iptv.name(). */
    private static String displayName(String line) {
        boolean quoted = false;
        int comma = -1;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '"') quoted = !quoted;
            else if (c == ',' && !quoted) comma = i;
        }
        return comma < 0 ? "" : line.substring(comma + 1).trim();
    }
}
