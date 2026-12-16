package me.champdev.weblock;

import android.net.Uri;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.IOException;

/** Shared Jellyfin source negotiation for library playback and in-player recommendations. */
final class JellyfinPlayback {
    private JellyfinPlayback() { }

    static JSONObject selectSource(JSONArray sources) throws IOException {
        if (sources == null || sources.length() == 0) throw new IOException("Jellyfin returned no media source");
        JSONObject best = null;
        int bestScore = -1;
        for (int i = 0; i < sources.length(); i++) {
            JSONObject source = sources.optJSONObject(i);
            if (source == null) continue;
            boolean directPlay = source.optBoolean("SupportsDirectPlay", false);
            boolean directStream = source.optBoolean("SupportsDirectStream", false);
            boolean transcoding = source.optBoolean("SupportsTranscoding", false);
            String directUrl = source.optString("DirectPlayUrl", "");
            String transcodeUrl = source.optString("TranscodingUrl", "");
            int score = !directUrl.isEmpty() && directPlay ? 5
                : !transcodeUrl.isEmpty() ? 4
                : directStream ? 3
                : transcoding ? 2
                : directPlay ? 1 : -1;
            if (score > bestScore) {
                best = source;
                bestScore = score;
            }
        }
        if (best == null || bestScore < 0) throw new IOException("Jellyfin has no supported playback route");
        return best;
    }

    static String playMethod(JSONObject source) {
        if (source.optBoolean("SupportsDirectPlay", false) && !source.optString("DirectPlayUrl", "").isEmpty())
            return "DirectPlay";
        if (!source.optString("TranscodingUrl", "").isEmpty()) return "Transcode";
        if (source.optBoolean("SupportsDirectStream", false)) return "DirectStream";
        if (source.optBoolean("SupportsTranscoding", false)) return "Transcode";
        if (source.optBoolean("SupportsDirectPlay", false)) return "DirectPlay";
        return "";
    }

    static String streamUrl(String server, String itemId, String token, JSONObject source) throws IOException {
        String direct = source.optString("DirectPlayUrl", "");
        String transcode = source.optString("TranscodingUrl", "");
        String method = playMethod(source);
        String url;
        if ("DirectPlay".equals(method) && !direct.isEmpty()) {
            url = direct;
        } else if ("Transcode".equals(method) && !transcode.isEmpty()) {
            url = transcode;
        } else {
            StringBuilder endpoint = new StringBuilder(trimSlash(server))
                .append("/Videos/").append(Uri.encode(itemId)).append("/stream?");
            String sourceId = source.optString("Id", "");
            if (!sourceId.isEmpty()) endpoint.append("MediaSourceId=").append(Uri.encode(sourceId)).append("&");
            endpoint.append("api_key=").append(Uri.encode(token));
            if ("DirectStream".equals(method) || "DirectPlay".equals(method)) endpoint.append("&static=true");
            url = endpoint.toString();
        }
        if (url == null || url.trim().isEmpty()) throw new IOException("Jellyfin returned an empty playback URL");
        if (!url.startsWith("http://") && !url.startsWith("https://"))
            url = trimSlash(server) + (url.startsWith("/") ? "" : "/") + url;
        return url;
    }

    private static String trimSlash(String value) {
        String out = value == null ? "" : value.trim();
        while (out.endsWith("/")) out = out.substring(0, out.length() - 1);
        return out;
    }
}
