package me.champdev.weblock;

import android.app.AlertDialog;
import android.content.Context;
import android.net.Uri;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Converts Cloudstream plugin metadata into ordinary StreamHub website entries.
 * This imports only website origins extracted from iconUrl; it does not execute .cs3 plugins.
 */
final class CloudstreamImport {
    private static final String DEFAULT_MANIFEST =
        "https://raw.githubusercontent.com/phisher98/cloudstream-extensions-phisher/refs/heads/builds/plugins.json";

    private CloudstreamImport() { }

    static void show(Home home) {
        EditText input = WebActivity.field(home, "URL plugins.json", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        input.setText(DEFAULT_MANIFEST);
        AlertDialog dialog = new AlertDialog.Builder(home)
            .setTitle("Impor website dari Cloudstream")
            .setMessage("Masukkan URL plugins.json. StreamHub akan mengambil domain dari iconUrl dan menampilkan daftar website yang bisa dipilih. File .cs3 tidak dijalankan.")
            .setView(WebActivity.box(home, input))
            .setPositiveButton("Baca daftar", null)
            .setNegativeButton(android.R.string.cancel, null)
            .create();
        dialog.setOnShowListener(v -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
            String manifest = input.getText().toString().trim();
            if (!manifest.matches("(?i)^https?://.+")) {
                input.setError("Masukkan URL manifest HTTP/HTTPS");
                return;
            }
            dialog.dismiss();
            load(home, manifest);
        }));
        dialog.show();
    }

    private static void load(Home home, String manifest) {
        Toast.makeText(home, "Membaca daftar plugin Cloudstream…", Toast.LENGTH_SHORT).show();
        App.io.execute(() -> {
            List<Entry> entries;
            String error = null;
            try { entries = readManifest(manifest); }
            catch (Exception e) { entries = new ArrayList<>(); error = e.getMessage(); }
            final List<Entry> result = entries;
            final String problem = error;
            home.runOnUiThread(() -> {
                if (home.isFinishing()) return;
                if (problem != null) {
                    new AlertDialog.Builder(home).setTitle("Gagal membaca manifest")
                        .setMessage(problem).setPositiveButton("OK", null).show();
                } else if (result.isEmpty()) {
                    new AlertDialog.Builder(home).setTitle("Tidak ada website yang bisa dikonversi")
                        .setMessage("Manifest terbaca, tetapi tidak ditemukan domain website yang valid di iconUrl.")
                        .setPositiveButton("OK", null).show();
                } else choose(home, result);
            });
        });
    }

    private static List<Entry> readManifest(String address) throws Exception {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(address).openConnection();
            c.setInstanceFollowRedirects(true);
            c.setConnectTimeout(12000);
            c.setReadTimeout(20000);
            c.setRequestProperty("Accept", "application/json");
            c.setRequestProperty("User-Agent", "StreamHub-Cloudstream-Importer");
            int code = c.getResponseCode();
            if (code < 200 || code >= 300) throw new Exception("Manifest mengembalikan HTTP " + code + ".");
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (InputStream in = c.getInputStream()) {
                byte[] b = new byte[8192]; int n, total = 0;
                while ((n = in.read(b)) > 0) {
                    total += n;
                    if (total > 4 * 1024 * 1024) throw new Exception("Ukuran manifest melebihi batas 4 MB.");
                    out.write(b, 0, n);
                }
            }
            JSONArray array = new JSONArray(out.toString("UTF-8"));
            Map<String, Entry> unique = new LinkedHashMap<>();
            for (int i = 0; i < array.length(); i++) {
                JSONObject plugin = array.optJSONObject(i);
                if (plugin == null || plugin.optInt("status", 1) != 1) continue;
                String domain = domainFromIcon(plugin.optString("iconUrl", ""));
                if (domain.isEmpty()) continue;
                String url = "https://" + domain;
                Entry entry = new Entry();
                entry.name = plugin.optString("name", plugin.optString("internalName", domain));
                if (entry.name.trim().isEmpty()) entry.name = domain;
                entry.url = url;
                entry.language = plugin.optString("language", "");
                entry.description = plugin.optString("description", "");
                JSONArray types = plugin.optJSONArray("tvTypes");
                if (types != null) {
                    List<String> labels = new ArrayList<>();
                    for (int j = 0; j < types.length(); j++) labels.add(types.optString(j));
                    entry.types = join(labels, " · ");
                }
                if (!unique.containsKey(url)) unique.put(url, entry);
            }
            return new ArrayList<>(unique.values());
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static String domainFromIcon(String raw) {
        if (raw == null || raw.trim().isEmpty()) return "";
        try {
            Uri icon = Uri.parse(raw.trim());
            String host = icon.getHost();
            if (host == null) return "";
            host = host.toLowerCase(Locale.ROOT);
            String target = "";
            if (host.equals("t2.gstatic.com") || host.endsWith(".gstatic.com") ||
                    host.equals("google.com") || host.equals("www.google.com")) {
                target = first(icon.getQueryParameter("url"), icon.getQueryParameter("domain"),
                    icon.getQueryParameter("site"));
                if (target.isEmpty()) return "";
                return normalizeHost(target);
            }
            if (host.equals("a.favicon.im") || host.endsWith(".favicon.im")) {
                String path = icon.getLastPathSegment();
                return normalizeHost(path);
            }
            if (host.equals("raw.githubusercontent.com") || host.equals("github.com") ||
                    host.endsWith(".githubusercontent.com") || host.equals("favicon.yandex.net")) return "";
            return normalizeHost(host);
        } catch (Exception ignored) { return ""; }
    }

    private static String normalizeHost(String value) {
        if (value == null || value.trim().isEmpty()) return "";
        String v = value.trim();
        try {
            if (v.startsWith("//")) v = "https:" + v;
            if (v.matches("(?i)^https?://.*")) {
                Uri u = Uri.parse(v);
                v = u.getHost() == null ? "" : u.getHost();
            } else {
                int slash = v.indexOf('/');
                if (slash >= 0) v = v.substring(0, slash);
                int query = v.indexOf('?');
                if (query >= 0) v = v.substring(0, query);
            }
            v = v.toLowerCase(Locale.ROOT).replaceFirst("^www\\.", "");
            if (!v.matches("(?i)^[a-z0-9](?:[a-z0-9.-]*[a-z0-9])?\\.[a-z]{2,63}$")) return "";
            if (v.contains("..") || v.startsWith(".") || v.endsWith(".")) return "";
            return v;
        } catch (Exception e) { return ""; }
    }

    private static String first(String... values) {
        for (String v : values) if (v != null && !v.trim().isEmpty()) return v.trim();
        return "";
    }

    private static String join(List<String> values, String separator) {
        StringBuilder b = new StringBuilder();
        for (String value : values) {
            if (value == null || value.isEmpty()) continue;
            if (b.length() > 0) b.append(separator);
            b.append(value);
        }
        return b.toString();
    }

    private static void choose(Home home, List<Entry> entries) {
        LinearLayout root = new LinearLayout(home);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(Home.dp(home, 12), Home.dp(home, 8), Home.dp(home, 12), Home.dp(home, 8));
        TextView info = new TextView(home);
        info.setText(entries.size() + " website unik ditemukan. Centang yang ingin ditambahkan. Website akan diindeks setelah dipilih.");
        info.setTextColor(Home.MUTED);
        info.setTextSize(13);
        root.addView(info);

        EditText search = WebActivity.field(home, "Cari nama atau domain…", InputType.TYPE_CLASS_TEXT);
        search.setSingleLine(true);
        LinearLayout.LayoutParams searchLp = new LinearLayout.LayoutParams(-1, -2);
        searchLp.topMargin = Home.dp(home, 8);
        searchLp.bottomMargin = Home.dp(home, 8);
        root.addView(search, searchLp);

        ScrollView scroll = new ScrollView(home);
        LinearLayout list = new LinearLayout(home);
        list.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(list, new ScrollView.LayoutParams(-1, -2));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, Home.dp(home, 390)));

        Map<String, Boolean> selected = new LinkedHashMap<>();
        for (Entry e : entries) selected.put(e.url, false);
        Runnable render = () -> {
            list.removeAllViews();
            String q = search.getText().toString().trim().toLowerCase(Locale.ROOT);
            for (Entry e : entries) {
                if (!q.isEmpty() && !(e.name.toLowerCase(Locale.ROOT).contains(q) ||
                    e.url.toLowerCase(Locale.ROOT).contains(q) || e.language.toLowerCase(Locale.ROOT).contains(q))) continue;
                CheckBox check = new CheckBox(home);
                check.setText(e.name + "\\n" + e.url +
                    (e.language.isEmpty() ? "" : "  ·  " + e.language) +
                    (e.types.isEmpty() ? "" : "  ·  " + e.types));
                check.setTextColor(Home.TEXT);
                check.setTextSize(13);
                check.setPadding(Home.dp(home, 4), Home.dp(home, 5), Home.dp(home, 4), Home.dp(home, 5));
                check.setChecked(Boolean.TRUE.equals(selected.get(e.url)));
                check.setOnCheckedChangeListener((button, value) -> selected.put(e.url, value));
                list.addView(check);
            }
        };
        render.run();
        search.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { render.run(); }
            @Override public void afterTextChanged(android.text.Editable s) { }
        });

        AlertDialog dialog = new AlertDialog.Builder(home)
            .setTitle("Pilih website Cloudstream")
            .setView(root)
            .setPositiveButton("Tambahkan terpilih", null)
            .setNegativeButton("Batal", null)
            .create();
        dialog.setOnShowListener(v -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
            List<Entry> picked = new ArrayList<>();
            for (Entry e : entries) if (Boolean.TRUE.equals(selected.get(e.url))) picked.add(e);
            if (picked.isEmpty()) {
                Toast.makeText(home, "Pilih minimal satu website.", Toast.LENGTH_SHORT).show();
                return;
            }
            dialog.dismiss();
            confirmImport(home, picked);
        }));
        dialog.show();
    }

    private static void confirmImport(Home home, List<Entry> picked) {
        new AlertDialog.Builder(home).setTitle("Tambahkan " + picked.size() + " website?")
            .setMessage("Setiap website akan masuk ke Website Saya dan dipindai untuk membuat indeks. Proses beberapa website dapat memerlukan waktu.")
            .setPositiveButton("Mulai impor", (d, w) -> importSelected(home, picked))
            .setNegativeButton("Batal", null).show();
    }

    private static void importSelected(Home home, List<Entry> picked) {
        Toast.makeText(home, "Mengimpor " + picked.size() + " website…", Toast.LENGTH_LONG).show();
        AtomicInteger completed = new AtomicInteger();
        AtomicInteger added = new AtomicInteger();
        for (Entry e : picked) {
            CustomSites.add(home, e.url, e.name, message -> {
                added.incrementAndGet();
                int done = completed.incrementAndGet();
                if (done == picked.size()) {
                    Toast.makeText(home, "Impor selesai: " + added.get() + " website diproses.", Toast.LENGTH_LONG).show();
                    home.rebuild();
                }
            });
        }
    }

    private static final class Entry {
        String name, url, language = "", description = "", types = "";
    }
}
