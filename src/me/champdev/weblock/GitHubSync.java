package me.champdev.weblock;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.util.Base64;
import android.widget.EditText;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Public GitHub website-list restore; token is required only to upload edits. */
final class GitHubSync {
    private static final String OWNER = "untuksrt5git";
    private static final String REPO = "streamhub-websites";
    private static final String PATH = "websites.json";
    private static final String KEY_ALIAS = "streamhub.github.website.sync";
    private static final String PREF_TOKEN = "githubWebsiteToken";
    private static final String API = "https://api.github.com/repos/" + OWNER + "/" + REPO + "/contents/" + PATH;

    private GitHubSync() {}

    static boolean connected(Context c) { return !token(c).isEmpty(); }

    static void panel(Activity a) {
        boolean hasToken = connected(a);
        String state = hasToken ? "Token tersimpan di perangkat ini. Backup ke GitHub tersedia." :
            "Repo website bersifat publik: Pulihkan GitHub → HP bisa tanpa token. Token hanya dibutuhkan untuk Backup HP → GitHub.";
        String[] actions = new String[]{
            "Masukkan/Ganti token GitHub",
            "Tes koneksi GitHub",
            "Backup HP → GitHub (perlu token)",
            "Pulihkan GitHub → HP (tanpa token)",
            "Hapus token dari HP",
            "Buka repo di browser"
        };
        Toast.makeText(a, state + " Repo tujuan: " + OWNER + "/" + REPO, Toast.LENGTH_LONG).show();
        new AlertDialog.Builder(a).setTitle("Backup Website GitHub" + (hasToken ? " — Terhubung" : " — Belum terhubung"))
            .setItems(actions, (d, which) -> {
                if (which == 0) {
                    tokenDialog(a);
                } else if (which == 1) {
                    if (!connected(a)) {
                        new AlertDialog.Builder(a).setTitle("Token belum dimasukkan")
                            .setMessage("Pilih Masukkan/Ganti token GitHub terlebih dahulu.")
                            .setPositiveButton("OK", null).show();
                        return;
                    }
                    Toast.makeText(a, "Menguji koneksi GitHub…", Toast.LENGTH_SHORT).show();
                    App.io.execute(() -> {
                        String error = test(a);
                        a.runOnUiThread(() -> {
                            if (a.isFinishing()) return;
                            new AlertDialog.Builder(a).setTitle(error == null ? "GitHub terhubung" : "Tes koneksi gagal")
                                .setMessage(error == null ? "Token valid dan repo " + REPO + " dapat diakses." : error)
                                .setPositiveButton("OK", null).show();
                        });
                    });
                } else if (which == 2) {
                    run(a, true);
                } else if (which == 3) {
                    run(a, false);
                } else if (which == 4) {
                    new AlertDialog.Builder(a).setTitle("Hapus token?")
                        .setMessage("Daftar website lokal tidak dihapus. Hanya token GitHub yang dihapus dari perangkat.")
                        .setPositiveButton("Hapus", (x, y) -> {
                            App.prefs.edit().remove(PREF_TOKEN).apply();
                            Toast.makeText(a, "Token dihapus dari perangkat.", Toast.LENGTH_SHORT).show();
                        }).setNegativeButton("Batal", null).show();
                } else {
                    openRepo(a);
                }
            }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private static void tokenDialog(Activity a) {
        EditText field = WebActivity.field(a, "github_pat_...", android.text.InputType.TYPE_CLASS_TEXT |
            android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        field.setSingleLine(true);
        new AlertDialog.Builder(a).setTitle("Hubungkan GitHub")
            .setMessage("Buat Fine-grained token di GitHub dengan akses hanya ke " + REPO +
                " dan izin Contents: Read and write. Tempel token di sini. Jangan kirim token lewat chat.")
            .setView(WebActivity.box(a, field))
            .setPositiveButton("Simpan & tes koneksi", (d, w) -> {
                String value = field.getText().toString().trim();
                if (value.isEmpty()) return;
                saveToken(a, value);
                Toast.makeText(a, "Menguji akses GitHub…", Toast.LENGTH_SHORT).show();
                App.io.execute(() -> {
                    String error = test(a);
                    a.runOnUiThread(() -> {
                        if (a.isFinishing()) return;
                        if (error == null) Toast.makeText(a, "GitHub terhubung. Token tersimpan aman di perangkat.", Toast.LENGTH_LONG).show();
                        else {
                            saveToken(a, "");
                            new AlertDialog.Builder(a).setTitle("Koneksi gagal").setMessage(error)
                                .setPositiveButton("OK", null).show();
                        }
                    });
                });
            }).setNegativeButton("Batal", null).show();
    }

    private static void openRepo(Activity a) {
        try { a.startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse("https://github.com/" + OWNER + "/" + REPO))); }
        catch (Exception ignored) {}
    }

    private static void run(Activity a, boolean push) {
        Toast.makeText(a, push ? "Mengirim daftar website ke GitHub…" : "Mengambil daftar website dari GitHub…", Toast.LENGTH_SHORT).show();
        App.io.execute(() -> {
            String message;
            try {
                if (push) upload(a); else download(a);
                message = push ? "Backup website berhasil dikirim ke GitHub." : "Daftar website berhasil dipulihkan dari GitHub.";
            } catch (Exception e) {
                message = "Sinkronisasi gagal: " + safe(e.getMessage());
            }
            final String result = message;
            a.runOnUiThread(() -> {
                if (a.isFinishing()) return;
                Toast.makeText(a, result, Toast.LENGTH_LONG).show();
                if (push || result.startsWith("Daftar website berhasil")) {
                    if (a instanceof Home) ((Home) a).rebuild();
                }
            });
        });
    }

    private static String test(Context c) {
        try {
            HttpURLConnection h = request("GET", token(c));
            int code = h.getResponseCode();
            String body = read(h);
            h.disconnect();
            if (code == 200) return null;
            if (code == 401 || code == 403) return "GitHub menolak token. Periksa izin Contents: Read and write dan akses repo.";
            if (code == 404) return "Repo atau file belum ditemukan. Periksa akses token ke repo " + REPO + ".";
            return "GitHub HTTP " + code + ": " + safe(body);
        } catch (Exception e) { return safe(e.getMessage()); }
    }

    private static void upload(Context c) throws Exception {
        String access = token(c);
        if (access.isEmpty()) throw new Exception("Token GitHub belum disimpan.");
        JSONObject local = exportLocal(c);
        HttpURLConnection get = request("GET", access);
        int status = get.getResponseCode();
        String body = read(get);
        String sha = "";
        if (status == 200) sha = new JSONObject(body).optString("sha");
        else if (status != 404) throw new Exception("GitHub HTTP " + status + ": " + safe(body));
        get.disconnect();

        JSONObject payload = new JSONObject();
        payload.put("message", "Update StreamHub website list");
        payload.put("content", Base64.encodeToString(local.toString(2).getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP));
        if (!sha.isEmpty()) payload.put("sha", sha);
        HttpURLConnection put = request("PUT", access);
        put.setDoOutput(true);
        put.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        try (OutputStream out = put.getOutputStream()) { out.write(payload.toString().getBytes(StandardCharsets.UTF_8)); }
        int code = put.getResponseCode();
        String response = read(put);
        put.disconnect();
        if (code < 200 || code >= 300) throw new Exception("GitHub HTTP " + code + ": " + safe(response));
    }

    private static void download(Context c) throws Exception {
        // The repository is public: restore directly from raw.githubusercontent.com without PAT.
        String rawUrl = "https://raw.githubusercontent.com/" + OWNER + "/" + REPO + "/main/" + PATH;
        HttpURLConnection get = (HttpURLConnection) new URL(rawUrl).openConnection();
        get.setRequestMethod("GET");
        get.setConnectTimeout(12000);
        get.setReadTimeout(15000);
        get.setRequestProperty("Accept", "application/json");
        get.setRequestProperty("User-Agent", "StreamHub-Website-Sync");
        int code = get.getResponseCode();
        String body = read(get);
        get.disconnect();
        if (code == 404) throw new Exception("websites.json belum ada di repository publik.");
        if (code != 200) throw new Exception("GitHub HTTP " + code + ": " + safe(body));
        JSONObject data = new JSONObject(body);
        if (data.optInt("version", 0) < 1 || data.optJSONArray("sites") == null)
            throw new Exception("Format websites.json tidak dikenal. Dibutuhkan version: 1 dan sites: [].");
        importLocal(c, data);
    }

    private static HttpURLConnection request(String method, String access) throws Exception {
        HttpURLConnection h = (HttpURLConnection) new URL(API).openConnection();
        h.setRequestMethod(method);
        h.setConnectTimeout(12000);
        h.setReadTimeout(15000);
        h.setRequestProperty("Accept", "application/vnd.github+json");
        h.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
        h.setRequestProperty("Authorization", "Bearer " + access);
        h.setRequestProperty("User-Agent", "StreamHub-Website-Sync");
        return h;
    }

    private static String read(HttpURLConnection h) throws Exception {
        InputStream in = h.getResponseCode() >= 400 ? h.getErrorStream() : h.getInputStream();
        if (in == null) return "";
        try (InputStream src = in; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] b = new byte[8192]; int n;
            while ((n = src.read(b)) > 0 && out.size() < 2 * 1024 * 1024) out.write(b, 0, n);
            return out.toString("UTF-8");
        }
    }

    private static JSONObject exportLocal(Context c) throws Exception {
        File registryFile = new File(c.getFilesDir(), "custom-sites.json");
        JSONObject registry = readJson(registryFile);
        JSONArray stored = registry.optJSONArray("sites");
        JSONArray favs = new JSONArray(App.prefs.getString("favs", "[]"));
        java.util.LinkedHashMap<String, JSONObject> all = new java.util.LinkedHashMap<>();
        for (int i = 0; stored != null && i < stored.length(); i++) {
            JSONObject item = stored.optJSONObject(i);
            if (item != null && validUrl(item.optString("url"))) all.put(item.optString("url"), new JSONObject(item.toString()));
        }
        for (int i = 0; i < favs.length(); i++) {
            JSONObject fav = favs.optJSONObject(i);
            if (fav == null || !validUrl(fav.optString("url"))) continue;
            JSONObject item = all.containsKey(fav.optString("url")) ? all.get(fav.optString("url")) : new JSONObject();
            item.put("url", fav.optString("url"));
            if (!fav.optString("name").isEmpty()) item.put("name", fav.optString("name"));
            if (!fav.optString("currentUrl").isEmpty()) item.put("currentUrl", fav.optString("currentUrl"));
            if (!fav.optString("indexFile").isEmpty()) item.put("indexFile", fav.optString("indexFile"));
            if (!fav.optString("tags").isEmpty()) item.put("tags", new JSONArray().put(fav.optString("tags")));
            item.put("id", item.optString("id", CustomSites.id(fav.optString("url"))));
            all.put(fav.optString("url"), item);
        }
        JSONArray order = new JSONArray(App.prefs.getString("customSiteOrder", "[]"));
        JSONObject visibility = new JSONObject(App.prefs.getString("customSiteVisibility", "{}"));
        JSONObject adult = new JSONObject(App.prefs.getString("customAdultSites", "{}"));
        JSONArray sites = new JSONArray();
        for (JSONObject item : all.values()) {
            String url = item.optString("url");
            item.put("visible", !visibility.optBoolean(url, false));
            item.put("adult", adult.has(url) ? adult.optBoolean(url) : WebsiteManager.adult(site(url, item.optString("name"))));
            int pos = WebsiteManager.position(order, url);
            if (pos >= 0) item.put("order", pos); else item.remove("order");
            item.remove("indexFile"); // indexes are device-local and can be rebuilt; do not export stale local filenames
            sites.put(item);
        }
        return new JSONObject().put("version", 1).put("updatedAt", System.currentTimeMillis())
            .put("app", "StreamHub").put("sites", sites);
    }

    private static Sites.Site site(String url, String name) {
        Sites.Site s = new Sites.Site(); s.url = url; s.name = name; return s;
    }

    private static void importLocal(Context c, JSONObject data) throws Exception {
        JSONArray incoming = data.optJSONArray("sites");
        JSONArray favorites = new JSONArray(), order = new JSONArray();
        JSONObject visibility = new JSONObject(), adult = new JSONObject();
        JSONArray existingFavs = new JSONArray(App.prefs.getString("favs", "[]"));
        JSONObject oldRegistry = readJson(new File(c.getFilesDir(), "custom-sites.json"));
        JSONArray oldSites = oldRegistry.optJSONArray("sites");
        java.util.HashMap<String, JSONObject> localByUrl = new java.util.HashMap<>();
        for (int i = 0; oldSites != null && i < oldSites.length(); i++) {
            JSONObject o = oldSites.optJSONObject(i); if (o != null) localByUrl.put(o.optString("url"), o);
        }
        int count = 0;
        for (int i = 0; i < incoming.length(); i++) {
            JSONObject remote = incoming.optJSONObject(i);
            if (remote == null) continue;
            String url = remote.optString("url").trim();
            if (!validUrl(url)) continue;
            String name = remote.optString("name", Uri.parse(url).getHost());
            JSONObject item = new JSONObject(remote.toString());
            JSONObject local = localByUrl.get(url);
            if (local != null) {
                String index = local.optString("indexFile");
                if (!index.isEmpty()) item.put("indexFile", index);
                if (local.optJSONArray("tags") != null && item.optJSONArray("tags") == null) item.put("tags", local.optJSONArray("tags"));
                if (local.optString("lastIndexedAt").length() > 0) item.put("lastIndexedAt", local.optLong("lastIndexedAt"));
                if (local.optString("indexStatus").length() > 0) item.put("indexStatus", local.optString("indexStatus"));
            }
            item.put("id", item.optString("id", CustomSites.id(url)))
                .put("name", name).put("url", url)
                .put("currentUrl", item.optString("currentUrl", url))
                .put("indexFile", item.optString("indexFile", WebsiteIndexer.fileName(CustomSites.id(url))));
            item.remove("order"); item.remove("visible"); item.remove("adult");
            // Only HTTP(S) URLs are imported. Remote metadata never imports local filesystem paths.
            item.remove("indexFile");
            // Recreate a local deterministic index filename rather than trusting a path edited on GitHub.
            item.put("indexFile", WebsiteIndexer.fileName(CustomSites.id(url)));
            item.put("autoUpdate", item.optBoolean("autoUpdate", true));
            JSONArray categories = item.optJSONArray("categories");
            if (categories == null || categories.length() == 0) categories = categoriesFromTvTypes(item.optJSONArray("tvTypes"));
            if (categories.length() == 0 && !item.optString("category").isEmpty()) categories.put(item.optString("category"));
            item.put("categories", categories);
            if (item.optString("category").isEmpty() && categories.length() > 0) item.put("category", categories.optString(0));
            favorites.put(new JSONObject().put("name", name).put("url", url)
                .put("currentUrl", item.optString("currentUrl")).put("indexFile", item.optString("indexFile"))
                .put("tags", tagsText(item.optJSONArray("tags"))).put("categories", categories));
            int pos = remote.optInt("order", i);
            order.put(new JSONObject().put("url", url).put("order", pos));
            visibility.put(url, !remote.optBoolean("visible", true));
            if (remote.has("adult")) adult.put(url, remote.optBoolean("adult"));
            // Store all editable metadata; local scanner will regenerate index pages separately.
            localByUrl.put(url, item);
            count++;
        }
        if (count == 0 && incoming.length() > 0) throw new Exception("Tidak ada alamat website HTTP/HTTPS yang valid dalam file.");
        JSONArray mergedRegistry = new JSONArray();
        List<JSONObject> sorted = new ArrayList<>(localByUrl.values());
        // Keep only sites present in the GitHub list: deletion on PC is reflected on the phone.
        java.util.HashMap<String, Integer> positions = new java.util.HashMap<>();
        for (int i = 0; i < incoming.length(); i++) {
            JSONObject o = incoming.optJSONObject(i);
            if (o != null && validUrl(o.optString("url"))) positions.put(o.optString("url"), o.optInt("order", i));
        }
        sorted.removeIf(o -> !positions.containsKey(o.optString("url")));
        sorted.sort((a,b) -> Integer.compare(positions.get(a.optString("url")), positions.get(b.optString("url"))));
        for (JSONObject o : sorted) mergedRegistry.put(o);
        atomicWrite(new File(c.getFilesDir(), "custom-sites.json"),
            new JSONObject().put("version", 1).put("updatedAt", System.currentTimeMillis()).put("sites", mergedRegistry).toString(2));
        App.prefs.edit().putString("favs", favorites.toString())
            .putString("customSiteOrder", orderUrls(mergedRegistry).toString())
            .putString("customSiteVisibility", visibility.toString())
            .putString("customAdultSites", adult.toString()).apply();
    }

    private static JSONArray orderUrls(JSONArray sites) throws Exception {
        JSONArray a = new JSONArray();
        for (int i=0;i<sites.length();i++) a.put(sites.getJSONObject(i).optString("url"));
        return a;
    }

    /** Cloudstream tvTypes -> StreamHub category slugs. A plugin can belong to several categories. */
    private static JSONArray categoriesFromTvTypes(JSONArray types) {
        JSONArray out = new JSONArray();
        for (int i = 0; types != null && i < types.length(); i++) {
            String t = types.optString(i).trim().toLowerCase(java.util.Locale.ROOT);
            String c = null;
            if (t.equals("anime") || t.equals("animemovie") || t.equals("ova")) c = "anime";
            else if (t.equals("movie")) c = "movie";
            else if (t.equals("tvseries") || t.equals("series")) c = "series";
            else if (t.equals("asiandrama")) c = "drama";
            else if (t.equals("live")) c = "live";
            else if (t.equals("cartoon")) c = "cartoon";
            else if (t.equals("nsfw")) c = "adult";
            if (c != null && !contains(out, c)) out.put(c);
        }
        return out;
    }

    private static boolean contains(JSONArray a, String value) {
        for (int i = 0; i < a.length(); i++) if (value.equalsIgnoreCase(a.optString(i))) return true;
        return false;
    }

    private static String tagsText(JSONArray tags) {
        if (tags == null) return "";
        List<String> out = new ArrayList<>();
        for (int i=0;i<tags.length();i++) if (!tags.optString(i).isEmpty()) out.add(tags.optString(i));
        return android.text.TextUtils.join(" · ", out);
    }

    private static boolean validUrl(String s) {
        try {
            Uri u = Uri.parse(s);
            return ("http".equalsIgnoreCase(u.getScheme()) || "https".equalsIgnoreCase(u.getScheme()))
                && u.getHost() != null && !u.getHost().isEmpty() && u.getUserInfo() == null;
        } catch (Exception e) { return false; }
    }

    private static JSONObject readJson(File f) {
        try (InputStream in = new FileInputStream(f); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] b = new byte[8192]; int n; while ((n=in.read(b))>0) out.write(b,0,n);
            return new JSONObject(out.toString("UTF-8"));
        } catch (Exception e) { return new JSONObject(); }
    }

    private static void atomicWrite(File f, String value) throws Exception {
        File tmp = new File(f.getParentFile(), f.getName()+".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) { out.write(value.getBytes(StandardCharsets.UTF_8)); out.getFD().sync(); }
        if (f.exists() && !f.delete()) throw new java.io.IOException("Tidak bisa mengganti daftar website lokal.");
        if (!tmp.renameTo(f)) throw new java.io.IOException("Tidak bisa menyimpan daftar website lokal.");
    }

    private static String token(Context c) {
        try {
            String packed = App.prefs.getString(PREF_TOKEN, "");
            if (packed.isEmpty()) return "";
            byte[] all = Base64.decode(packed, Base64.NO_WRAP);
            byte[] iv = new byte[12];
            System.arraycopy(all, 0, iv, 0, iv.length);
            byte[] encrypted = new byte[all.length - iv.length];
            System.arraycopy(all, iv.length, encrypted, 0, encrypted.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, iv));
            return new String(cipher.doFinal(encrypted), StandardCharsets.UTF_8);
        } catch (Exception e) { return ""; }
    }

    private static void saveToken(Context c, String value) {
        try {
            if (value.isEmpty()) { App.prefs.edit().remove(PREF_TOKEN).apply(); return; }
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key());
            byte[] iv = cipher.getIV(), encrypted = cipher.doFinal(value.getBytes(StandardCharsets.UTF_8));
            byte[] all = new byte[iv.length + encrypted.length];
            System.arraycopy(iv,0,all,0,iv.length); System.arraycopy(encrypted,0,all,iv.length,encrypted.length);
            App.prefs.edit().putString(PREF_TOKEN, Base64.encodeToString(all, Base64.NO_WRAP)).apply();
        } catch (Exception e) { throw new IllegalStateException("Tidak dapat menyimpan token secara terenkripsi.", e); }
    }

    private static SecretKey key() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (store.containsAlias(KEY_ALIAS)) return (SecretKey) store.getKey(KEY_ALIAS, null);
        KeyGenerator gen = KeyGenerator.getInstance("AES", "AndroidKeyStore");
        android.security.keystore.KeyGenParameterSpec spec = new android.security.keystore.KeyGenParameterSpec.Builder(
            KEY_ALIAS, android.security.keystore.KeyProperties.PURPOSE_ENCRYPT | android.security.keystore.KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true).build();
        gen.init(spec);
        return gen.generateKey();
    }

    private static String safe(String s) {
        if (s == null || s.isEmpty()) return "Tidak ada rincian.";
        return s.length() > 500 ? s.substring(0,500) : s;
    }
}
