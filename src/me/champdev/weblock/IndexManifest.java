package me.champdev.weblock;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.net.URL;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Parser for the JSON and legacy text source-index formats. Does not perform network access. */
final class IndexManifest {
    static final String SITES = "sites";
    static final String PLAYLIST = "playlist";
    static final String DEEPLINKS = "deeplinks";
    static final String EVENTS = "events";

    static final class Entry {
        String id = "";
        String name = "";
        String description = "";
        String type = "";
        String url = "";
        String languages = "";
        boolean adult;
        boolean isDefault;

        boolean supported() {
            return SITES.equals(type) || PLAYLIST.equals(type) || DEEPLINKS.equals(type);
        }

        boolean isEvents() {
            return EVENTS.equals(type);
        }
    }

    static final class Document {
        final List<Entry> sources = new ArrayList<>();
        String scriptsBase = "";
        String errorCode = "";
        String errorDetail = "";

        boolean valid() {
            return errorCode.isEmpty() && !sources.isEmpty();
        }
    }

    private IndexManifest() { }

    static Document parse(String text) {
        Document out = new Document();
        if (text == null || text.trim().isEmpty()) {
            fail(out, "EMPTY_RESPONSE", "Server returned an empty body");
            return out;
        }

        String value = text.trim();
        if (value.startsWith("{")) {
            parseJson(value, out);
            return out;
        }
        parseLegacy(value, out);
        return out;
    }

    private static void parseJson(String text, Document out) {
        try {
            JSONObject root = new JSONObject(text);
            Object rawSources = root.opt("sources");
            if (!(rawSources instanceof JSONArray)) {
                fail(out, "MISSING_SOURCES", "JSON index must contain a sources array");
                return;
            }

            // The scripts base is optional. An invalid optional value is ignored rather
            // than making otherwise valid source entries unavailable.
            out.scriptsBase = safeScriptsBase(root.optString("scripts", ""));
            JSONArray array = (JSONArray) rawSources;
            Set<String> seen = new LinkedHashSet<>();
            Set<String> seenIds = new LinkedHashSet<>();
            for (int i = 0; i < array.length(); i++) {
                JSONObject object = array.optJSONObject(i);
                if (object == null) continue;
                Entry entry = new Entry();
                entry.url = object.optString("url", "").trim();
                if (!isHttpUrl(entry.url) || !seen.add(entry.url)) continue;
                String id = object.optString("id", entry.url);
                if (id == null || id.trim().isEmpty()) id = entry.url;
                entry.id = id.trim();
                if (!seenIds.add(entry.id)) {
                    fail(out, "DUPLICATE_SOURCE_ID",
                        "JSON index contains duplicate source IDs; each source ID must identify one URL");
                    return;
                }
                entry.name = object.optString("name", "");
                entry.description = object.optString("description", "");
                entry.type = object.optString("type", "");
                entry.languages = object.optString("languages", "").trim();
                entry.adult = object.optBoolean("adult", false);
                entry.isDefault = object.optBoolean("default", false);
                out.sources.add(entry);
            }
            if (out.sources.isEmpty()) {
                fail(out, "EMPTY_SOURCES", "JSON index contains no valid HTTP/HTTPS source entries");
            }
        } catch (JSONException invalid) {
            fail(out, "INVALID_JSON", "Downloaded body is not a valid source-index JSON document");
        }
    }

    private static void parseLegacy(String text, Document out) {
        Set<String> seen = new LinkedHashSet<>();
        for (String raw : text.split("\\n")) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] fields = line.split("\\|", 3);
            if (fields.length < 2) continue;
            String label = fields[0].trim();
            String url = fields[1].trim();
            if (!isHttpUrl(url) || label.startsWith("@") && !"@deeplinks".equals(label)) continue;
            if (!seen.add(url)) continue;

            Entry entry = new Entry();
            entry.url = url;
            entry.id = url;
            entry.isDefault = true;
            if ("@deeplinks".equals(label)) {
                entry.type = DEEPLINKS;
            } else {
                entry.type = PLAYLIST;
                entry.name = label;
                entry.adult = fields.length > 2 && "18".equals(fields[2].trim());
            }
            out.sources.add(entry);
        }
        if (out.sources.isEmpty()) {
            fail(out, "EMPTY_SOURCES", "Legacy source index contains no valid entries");
        }
    }

    private static boolean isHttpUrl(String value) {
        return value != null && value.matches("(?i)^https?://.+");
    }

    private static String safeScriptsBase(String value) {
        if (value == null || value.trim().isEmpty()) return "";
        try {
            URL url = new URL(value.trim());
            if (!"https".equalsIgnoreCase(url.getProtocol())
                    || url.getHost() == null || url.getHost().isEmpty()
                    || url.getUserInfo() != null || url.getQuery() != null || url.getRef() != null) return "";
            String normalized = url.toExternalForm();
            return normalized.endsWith("/") ? normalized : normalized + "/";
        } catch (Exception invalid) {
            return "";
        }
    }

    private static void fail(Document out, String code, String detail) {
        out.errorCode = code;
        out.errorDetail = detail;
        out.sources.clear();
    }
}
