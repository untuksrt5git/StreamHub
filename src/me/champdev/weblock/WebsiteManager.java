package me.champdev.weblock;

import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/** Local visibility and ordering controls for the user's registered websites. */
final class WebsiteManager {
    private WebsiteManager() {}

    static boolean adult(Sites.Site s) {
        // User classification takes precedence over the automatic name/URL heuristic.
        try {
            JSONObject map = new JSONObject(App.prefs.getString("customAdultSites", "{}"));
            if (map.has(s.url)) return map.optBoolean(s.url, false);
        } catch (Exception ignored) {}
        String v = ((s.name == null ? "" : s.name) + " " + (s.url == null ? "" : s.url)).toLowerCase(java.util.Locale.ROOT);
        return v.matches("(?s).*\\b(adult|xxx|porn|sex|hentai|nsfw|supjav|omg\\.xxx|reelfren)\\b.*");
    }

    static void setAdult(Sites.Site s, boolean adult) {
        try {
            JSONObject map = new JSONObject(App.prefs.getString("customAdultSites", "{}"));
            map.put(s.url, adult);
            App.prefs.edit().putString("customAdultSites", map.toString()).apply();
        } catch (Exception ignored) {}
    }

    static boolean visible(Sites.Site s) {
        // The global Adult switch is a master filter: an old per-site "shown" override
        // must never make an adult source reappear while the whole Adult category is off.
        boolean isAdult = adult(s);
        if (isAdult && !App.prefs.getBoolean("showAdultSites", false)) return false;

        // Per-site visibility remains available after the global category is enabled.
        try {
            JSONObject map = new JSONObject(App.prefs.getString("customSiteVisibility", "{}"));
            if (map.has(s.url)) return !map.optBoolean(s.url, false);
        } catch (Exception ignored) {}
        return true;
    }

    static void setVisible(Sites.Site s, boolean visible) {
        try {
            JSONObject map = new JSONObject(App.prefs.getString("customSiteVisibility", "{}"));
            map.put(s.url, !visible);
            App.prefs.edit().putString("customSiteVisibility", map.toString()).apply();
        } catch (Exception ignored) {}
    }

    static List<Sites.Site> ordered(List<Sites.Site> input) {
        List<Sites.Site> out = new ArrayList<>(input);
        JSONArray order;
        try { order = new JSONArray(App.prefs.getString("customSiteOrder", "[]")); }
        catch (Exception e) { order = new JSONArray(); }
        final JSONArray saved = order;
        Collections.sort(out, (a,b) -> {
            int ai = position(saved, a.url), bi = position(saved, b.url);
            if (ai < 0 && bi < 0) return 0;
            if (ai < 0) return 1;
            if (bi < 0) return -1;
            return Integer.compare(ai, bi);
        });
        return out;
    }

    static int position(JSONArray a, String url) {
        for (int i=0;i<a.length();i++) if (url.equals(a.optString(i))) return i;
        return -1;
    }

    static void move(Sites.Site site, int direction, List<Sites.Site> all) {
        List<String> urls = new ArrayList<>();
        for (Sites.Site s : ordered(all)) urls.add(s.url);
        int at = urls.indexOf(site.url), next = at + direction;
        if (at < 0 || next < 0 || next >= urls.size()) return;
        Collections.swap(urls, at, next);
        JSONArray a = new JSONArray();
        for (String u : urls) a.put(u);
        App.prefs.edit().putString("customSiteOrder", a.toString()).apply();
    }
}
