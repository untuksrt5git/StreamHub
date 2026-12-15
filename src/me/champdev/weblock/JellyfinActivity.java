package me.champdev.weblock;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

/** Jellyfin server connection, library browsing and native playback. */
public final class JellyfinActivity extends Activity {
    String server, token, userId;
    LinearLayout list;
    TextView status;
    final String deviceId = "StreamHub-Jellyfin-Android";

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        android.content.SharedPreferences p = getSharedPreferences("jellyfin", MODE_PRIVATE);
        server = p.getString("server", "");
        token = p.getString("token", "");
        userId = p.getString("userId", "");
        build();
        if (!token.isEmpty() && !userId.isEmpty()) loadLibrary();
        else connectionDialog();
    }

    int dp(float n) { return Math.round(n * getResources().getDisplayMetrics().density); }
    TextView text(String s, int size) {
        TextView v = new TextView(this); v.setText(s); v.setTextSize(size); v.setTextColor(Home.TEXT);
        v.setPadding(dp(14), dp(12), dp(14), dp(12)); return v;
    }
    void build() {
        LinearLayout root = new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL); root.setBackgroundColor(Home.BG);
        root.addView(text("Jellyfin", 22));
        LinearLayout bar = new LinearLayout(this); bar.setOrientation(LinearLayout.HORIZONTAL);
        TextView connect = text("Server / Login", 14); connect.setBackground(Home.rounded(Home.CARD, dp(12)));
        connect.setOnClickListener(v -> connectionDialog()); bar.addView(connect, new LinearLayout.LayoutParams(0, -2, 1));
        TextView refresh = text("Refresh", 14); refresh.setBackground(Home.rounded(Home.CARD, dp(12)));
        refresh.setOnClickListener(v -> loadLibrary()); bar.addView(refresh, new LinearLayout.LayoutParams(0, -2, 1));
        root.addView(bar);
        status = text("Enter your Jellyfin server address to connect.", 13); status.setTextColor(Home.MUTED); root.addView(status);
        ScrollView sc = new ScrollView(this); list = new LinearLayout(this); list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(10), dp(4), dp(10), dp(18)); sc.addView(list); root.addView(sc, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);
    }

    EditText field(String hint, String value, boolean password) {
        EditText e = new EditText(this); e.setSingleLine(true); e.setHint(hint); e.setText(value);
        e.setTextColor(Home.TEXT); e.setHintTextColor(Home.MUTED);
        if (password) e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        else e.setInputType(InputType.TYPE_CLASS_TEXT | (hint.toLowerCase().contains("address") ? InputType.TYPE_TEXT_VARIATION_URI : InputType.TYPE_TEXT_VARIATION_NORMAL));
        return e;
    }

    void connectionDialog() {
        LinearLayout form = new LinearLayout(this); form.setOrientation(LinearLayout.VERTICAL); form.setPadding(dp(18), dp(8), dp(18), dp(4));
        EditText address = field("Server address (e.g. http://192.168.1.10:8096)", server, false);
        EditText username = field("Username", getSharedPreferences("jellyfin", MODE_PRIVATE).getString("username", ""), false);
        EditText password = field("Password", "", true);
        form.addView(address); form.addView(username); form.addView(password);
        new AlertDialog.Builder(this).setTitle("Connect to Jellyfin").setView(form)
            .setNegativeButton("Cancel", (d,w) -> { if (token.isEmpty()) finish(); })
            .setNeutralButton("Disconnect", (d,w) -> {
                getSharedPreferences("jellyfin", MODE_PRIVATE).edit().clear().apply();
                server = token = userId = ""; list.removeAllViews(); status.setText("Disconnected.");
            })
            .setPositiveButton("Connect", (d,w) -> {
                server = address.getText().toString().trim().replaceAll("/+$", "");
                if (!server.matches("(?i)^https?://.*")) server = "http://" + server;
                String u = username.getText().toString().trim(), pw = password.getText().toString();
                if (server.isEmpty() || u.isEmpty() || pw.isEmpty()) { toast("Enter server, username and password."); return; }
                status.setText("Signing in…");
                App.io.execute(() -> {
                    try {
                        JSONObject body = new JSONObject().put("Username", u).put("Pw", pw);
                        JSONObject auth = request("POST", "/Users/AuthenticateByName", body, null);
                        String newToken = auth.optString("AccessToken");
                        JSONObject user = auth.optJSONObject("User");
                        String newUser = user == null ? "" : user.optString("Id");
                        if (newToken.isEmpty() || newUser.isEmpty()) throw new Exception("Authentication response missing token/user");
                        token = newToken; userId = newUser;
                        getSharedPreferences("jellyfin", MODE_PRIVATE).edit().putString("server", server)
                            .putString("username", u).putString("token", token).putString("userId", userId).apply();
                        runOnUiThread(this::loadLibrary);
                    } catch (Exception e) { runOnUiThread(() -> status.setText("Login failed: " + e.getMessage())); }
                });
            }).show();
    }

    JSONObject request(String method, String path, JSONObject body, String extraQuery) throws Exception {
        String url = server + path + (extraQuery == null || extraQuery.isEmpty() ? "" : "?" + extraQuery);
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod(method); c.setConnectTimeout(9000); c.setReadTimeout(15000);
        c.setRequestProperty("Accept", "application/json");
        String authHeader = "MediaBrowser Client=\"StreamHub\", Device=\"Android\", DeviceId=\"" + deviceId + "\", Version=\"1.0\"";
        if (token != null && !token.isEmpty()) authHeader += ", Token=\"" + token + "\"";
        // Jellyfin requires client identity in Authorization even before a token is issued.
        c.setRequestProperty("Authorization", authHeader);
        if (body != null) {
            c.setDoOutput(true); c.setRequestProperty("Content-Type", "application/json");
            try (OutputStream os = c.getOutputStream()) { os.write(body.toString().getBytes(StandardCharsets.UTF_8)); }
        }
        int code = c.getResponseCode();
        InputStream in = code >= 200 && code < 400 ? c.getInputStream() : c.getErrorStream();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (in != null) { byte[] buf = new byte[8192]; int n; while ((n = in.read(buf)) > 0) { if (out.size() > 2_000_000) throw new Exception("Response too large"); out.write(buf,0,n); } in.close(); }
        String response = new String(out.toByteArray(), StandardCharsets.UTF_8);
        c.disconnect();
        if (code < 200 || code >= 300) throw new Exception("HTTP " + code + (response.isEmpty() ? "" : ": " + response.substring(0, Math.min(180, response.length()))));
        return response.isEmpty() ? new JSONObject() : new JSONObject(response);
    }

    void loadLibrary() {
        if (token.isEmpty() || userId.isEmpty()) { connectionDialog(); return; }
        status.setText("Loading Jellyfin library…"); list.removeAllViews();
        App.io.execute(() -> {
            try {
                JSONObject result = request("GET", "/Users/" + userId + "/Items", null,
                    "Recursive=true&IncludeItemTypes=Movie%2CSeries&SortBy=SortName&SortOrder=Ascending&Limit=250&Fields=Overview%2CPrimaryImageAspectRatio%2CProductionYear");
                JSONArray items = result.optJSONArray("Items");
                runOnUiThread(() -> {
                    status.setText((items == null ? 0 : items.length()) + " movies and series · " + server);
                    if (items == null || items.length() == 0) addRow("No items found. Check library permissions.", null);
                    else for (int i=0;i<items.length();i++) {
                        JSONObject item = items.optJSONObject(i); if (item == null) continue;
                        String id = item.optString("Id"), name = item.optString("Name"), type = item.optString("Type");
                        String year = item.optString("ProductionYear");
                        addRow((type.equals("Series") ? "▣  " : "▶  ") + name + (year.isEmpty() ? "" : "  (" + year + ")"),
                            () -> { if (type.equals("Series")) loadSeasons(id, name); else play(id, name); });
                    }
                });
            } catch (Exception e) { runOnUiThread(() -> status.setText("Jellyfin error: " + e.getMessage())); }
        });
    }

    void loadSeasons(String seriesId, String seriesName) {
        status.setText("Loading seasons…"); list.removeAllViews();
        App.io.execute(() -> {
            try {
                JSONObject r = request("GET", "/Shows/" + seriesId + "/Seasons", null, "UserId=" + userId);
                JSONArray a = r.optJSONArray("Items");
                runOnUiThread(() -> {
                    addRow("‹  Back to library", this::loadLibrary);
                    if (a != null) for (int i=0;i<a.length();i++) {
                        JSONObject season = a.optJSONObject(i); if (season == null) continue;
                        String sid = season.optString("Id"), title = season.optString("Name");
                        addRow("Season  " + title, () -> loadEpisodes(seriesId, sid, seriesName));
                    }
                    status.setText(seriesName);
                });
            } catch (Exception e) { runOnUiThread(() -> status.setText("Season error: " + e.getMessage())); }
        });
    }

    void loadEpisodes(String seriesId, String seasonId, String seriesName) {
        status.setText("Loading episodes…"); list.removeAllViews();
        App.io.execute(() -> {
            try {
                JSONObject r = request("GET", "/Shows/" + seriesId + "/Episodes", null, "UserId=" + userId + "&SeasonId=" + seasonId + "&Fields=Overview");
                JSONArray a = r.optJSONArray("Items");
                runOnUiThread(() -> {
                    addRow("‹  Back to seasons", () -> loadSeasons(seriesId, seriesName));
                    if (a != null) for (int i=0;i<a.length();i++) {
                        JSONObject ep = a.optJSONObject(i); if (ep == null) continue;
                        String id = ep.optString("Id"), name = ep.optString("Name");
                        int sn = ep.optInt("ParentIndexNumber"), en = ep.optInt("IndexNumber");
                        addRow("▶  S" + sn + "E" + en + "  " + name, () -> play(id, seriesName + " · S" + sn + "E" + en + " " + name));
                    }
                    status.setText(seriesName + " · Episodes");
                });
            } catch (Exception e) { runOnUiThread(() -> status.setText("Episode error: " + e.getMessage())); }
        });
    }

    void play(String itemId, String title) {
        status.setText("Preparing playback…");
        App.io.execute(() -> {
            try {
                JSONObject r = request("POST", "/Items/" + itemId + "/PlaybackInfo", new JSONObject().put("UserId", userId).put("StartTimeTicks", 0), "");
                JSONArray sources = r.optJSONArray("MediaSources");
                if (sources == null || sources.length() == 0) throw new Exception("Jellyfin returned no media source");
                JSONObject source = sources.optJSONObject(0);
                String url = source == null ? "" : source.optString("DirectPlayUrl");
                if (url.isEmpty() && source != null) {
                    String sourceId = source.optString("Id");
                    url = server + "/Videos/" + itemId + "/stream?static=true&MediaSourceId=" + android.net.Uri.encode(sourceId);
                } else if (!url.startsWith("http")) url = server + (url.startsWith("/") ? "" : "/") + url;
                if (url.isEmpty()) throw new Exception("No playable URL");
                Map<String,String> headers = new HashMap<>();
                headers.put("Authorization", "MediaBrowser Token=" + token);
                headers.put("X-Emby-Token", token);
                final String streamUrl = url;
                runOnUiThread(() -> startActivity(PlayerActivity.open(this, streamUrl, "", headers, new ArrayList<>(), title)));
            } catch (Exception e) { runOnUiThread(() -> status.setText("Playback error: " + e.getMessage())); }
        });
    }

    void addRow(String label, Runnable action) {
        TextView row = text(label, 15); row.setBackground(Home.rounded(Home.CARD, dp(12)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2); lp.bottomMargin = dp(7); list.addView(row, lp);
        if (action != null) { row.setFocusable(true); row.setClickable(true); row.setOnClickListener(v -> action.run()); }
    }
    void toast(String message) { Toast.makeText(this, message, Toast.LENGTH_SHORT).show(); }
}