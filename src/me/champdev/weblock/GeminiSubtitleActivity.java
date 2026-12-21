package me.champdev.weblock;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.net.Uri;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Isolated, guest-only Gemini subtitle translator. The native side owns subtitle
 * parsing, batching, ID validation and file writing; Gemini only translates text.
 */
public final class GeminiSubtitleActivity extends Activity {
    static final String EXTRA_FILE = "gemini_subtitle_file";
    static final String EXTRA_LABEL = "gemini_subtitle_label";
    static final String RESULT_FILE = "gemini_translated_file";
    static final int BATCH_SIZE = 20;
    static final String GEMINI_URL = "https://gemini.google.com/app";

    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Cue> cues = new ArrayList<>();
    private final List<String> translated = new ArrayList<>();
    private WebView web;
    private TextView status;
    private ProgressBar progress;
    private File inputFile;
    private int batchStart;
    private boolean taskSent, finished, bridgeInstalled;

    private static final class Cue {
        final String number, timing, text;
        Cue(String number, String timing, String text) {
            this.number = number; this.timing = timing; this.text = text;
        }
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(18, 14, 18, 10);
        status = new TextView(this);
        status.setText("Menyiapkan subtitle…");
        status.setTextSize(15);
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setIndeterminate(true);
        root.addView(status, new LinearLayout.LayoutParams(-1, -2));
        root.addView(progress, new LinearLayout.LayoutParams(-1, 8));
        web = new WebView(this);
        root.addView(web, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);

        final String inputPath = getIntent().getStringExtra(EXTRA_FILE);
        Log.i("StreamHubGeminiFlow", "stage=activity_created pathPresent=" + (inputPath != null));
        status.setText("Memeriksa file subtitle…");
        App.io.execute(() -> {
            final File parsedFile;
            final List<Cue> parsedCues;
            long started = android.os.SystemClock.elapsedRealtime();
            try {
                Log.i("StreamHubGeminiFlow", "stage=validate_begin");
                parsedFile = validateInput(inputPath);
                Log.i("StreamHubGeminiFlow", "stage=validate_ok bytes=" + parsedFile.length());
                Log.i("StreamHubGeminiFlow", "stage=parse_begin");
                parsedCues = parseSrt(parsedFile);
                if (parsedCues.isEmpty())
                    throw new IllegalArgumentException("Tidak ada dialog SRT yang dapat diterjemahkan.");
                Log.i("StreamHubGeminiFlow", "stage=parse_ok cues=" + parsedCues.size()
                    + " elapsedMs=" + (android.os.SystemClock.elapsedRealtime() - started));
            } catch (Exception e) {
                Log.e("StreamHubGeminiFlow", "stage=prepare_failed", e);
                runOnUiThread(() -> fail(e.getMessage() == null
                    ? "File subtitle tidak valid." : e.getMessage()));
                return;
            }
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || finished) return;
                inputFile = parsedFile;
                cues.addAll(parsedCues);
                for (Cue cue : cues) translated.add(null);
                status.setText("Menyiapkan Gemini… · " + cues.size() + " dialog");
                initializeGeminiWebView();
            });
        });
        return;
    }

    private void initializeGeminiWebView() {
        Log.i("StreamHubGeminiFlow", "stage=webview_init_begin");
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)
                || !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            fail("Android System WebView belum mendukung bridge aman yang diperlukan.");
            return;
        }

        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setAllowFileAccessFromFileURLs(false);
        settings.setAllowUniversalAccessFromFileURLs(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setMediaPlaybackRequiresUserGesture(true);
        settings.setSupportMultipleWindows(false);
        if (android.os.Build.VERSION.SDK_INT >= 26) settings.setSafeBrowsingEnabled(true);
        CookieManager cookies = CookieManager.getInstance();
        cookies.setAcceptCookie(true);
        cookies.setAcceptThirdPartyCookies(web, true);

        try {
            String script = readAsset("gemini_subtitle_translation.js");
            WebViewCompat.addWebMessageListener(web, "StreamHubGeminiBridge",
                Collections.singleton("https://gemini.google.com"), (view, message, origin, isMainFrame, reply) -> {
                    if (view != web || !isMainFrame || origin == null
                            || !"https".equalsIgnoreCase(origin.getScheme())
                            || !"gemini.google.com".equalsIgnoreCase(origin.getHost())
                            || message == null || message.getData() == null
                            || message.getData().length() > 65536) return;
                    onBridgeMessage(message.getData());
                });
            WebViewCompat.addDocumentStartJavaScript(web, script,
                Collections.singleton("https://gemini.google.com"));
            bridgeInstalled = true;
        } catch (Exception e) {
            fail("Bridge Gemini tidak dapat dipasang: " + e.getMessage());
            return;
        }

        web.setWebViewClient(new WebViewClient() {
            @Override public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                Log.i("StreamHubGeminiFlow", "stage=page_started url=" + url);
            }
            @Override public void onReceivedError(WebView view, WebResourceRequest request,
                    android.webkit.WebResourceError error) {
                if (request.isForMainFrame()) {
                    Log.e("StreamHubGeminiFlow", "stage=webview_main_frame_error code="
                        + error.getErrorCode() + " description=" + error.getDescription()
                        + " url=" + request.getUrl());
                    runOnUiThread(() -> {
                        if (!finished) status.setText("Gemini gagal dimuat: " + error.getDescription());
                    });
                }
            }
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                if (!request.isForMainFrame()) return false;
                Uri uri = request.getUrl();
                if ("https".equalsIgnoreCase(uri.getScheme())
                        && "gemini.google.com".equalsIgnoreCase(uri.getHost())) return false;
                fail("Gemini mencoba membuka halaman di luar gemini.google.com. Tidak ada proses login yang dijalankan.");
                return true;
            }
            @Override public void onPageFinished(WebView view, String url) {
                Log.i("StreamHubGeminiFlow", "stage=page_finished url=" + url);
                if (finished || !bridgeInstalled || !isGeminiUrl(url)) return;
                Log.i("StreamHubGeminiFlow", "stage=guest_bridge_poll_begin");
                status.setText("Gemini terbuka. Memeriksa akses tamu…");
                main.postDelayed(() -> waitForBridge(0), 700);
            }
        });
        web.loadUrl(GEMINI_URL);
        Log.i("StreamHubGeminiFlow", "stage=webview_load_requested url=" + GEMINI_URL);
    }

    private boolean isGeminiUrl(String value) {
        try { return "https".equalsIgnoreCase(Uri.parse(value).getScheme())
            && "gemini.google.com".equalsIgnoreCase(Uri.parse(value).getHost()); }
        catch (Exception e) { return false; }
    }

    private String readAsset(String name) throws Exception {
        try (InputStream in = getAssets().open(name); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192]; int n;
            while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
            return out.toString("UTF-8");
        }
    }

    private File validateInput(String path) throws Exception {
        if (path == null || path.trim().isEmpty()) throw new IllegalArgumentException("File subtitle tidak ditemukan.");
        File file = new File(path).getCanonicalFile();
        File cache = getCacheDir().getCanonicalFile();
        if (!file.isFile() || !file.getPath().startsWith(cache.getPath() + File.separator))
            throw new SecurityException("File subtitle bukan file cache StreamHub yang valid.");
        if (file.length() <= 0 || file.length() > 30L * 1024L * 1024L)
            throw new IllegalArgumentException("Ukuran subtitle kosong atau melebihi 30 MB.");
        if (!file.getName().toLowerCase(Locale.ROOT).endsWith(".srt"))
            throw new IllegalArgumentException("Uji terjemahan otomatis saat ini dibatasi ke SRT; file asli tidak diubah.");
        return file;
    }

    private List<Cue> parseSrt(File file) throws Exception {
        String raw;
        try (FileInputStream in = new FileInputStream(file); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[16384]; int n;
            while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
            raw = new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
        raw = raw.replace("\uFEFF", "").replace("\r\n", "\n").replace('\r', '\n');
        List<Cue> parsed = new ArrayList<>();
        String[] blocks = raw.split("\\n[ \\t]*\\n+");
        Pattern timingPattern = Pattern.compile("^(\\d{2}:\\d{2}:\\d{2},\\d{3}\\s+-->\\s+\\d{2}:\\d{2}:\\d{2},\\d{3}.*)$");
        for (String block : blocks) {
            String[] lines = block.trim().split("\\n");
            int timingAt = -1;
            for (int i = 0; i < lines.length; i++) if (timingPattern.matcher(lines[i].trim()).matches()) { timingAt = i; break; }
            if (timingAt < 0 || timingAt + 1 >= lines.length) continue;
            String number = timingAt > 0 ? lines[timingAt - 1].trim() : String.valueOf(parsed.size() + 1);
            if (!number.matches("\\d+")) number = String.valueOf(parsed.size() + 1);
            StringBuilder text = new StringBuilder();
            for (int i = timingAt + 1; i < lines.length; i++) {
                if (text.length() > 0) text.append('\n');
                text.append(lines[i]);
            }
            if (text.toString().trim().isEmpty()) continue;
            parsed.add(new Cue(number, lines[timingAt].trim(), text.toString()));
        }
        return parsed;
    }

    private void waitForBridge(int attempt) {
        if (finished || taskSent || web == null) return;
        if (attempt > 60) { Log.e("StreamHubGeminiFlow", "stage=bridge_timeout"); fail("Gemini belum siap menerima pesan. Periksa koneksi atau status akses tamu."); return; }
        if (attempt == 0 || attempt % 10 == 0) Log.i("StreamHubGeminiFlow", "stage=bridge_wait attempt=" + attempt);
        web.evaluateJavascript("!!(window.__STREAMHUB_GEMINI_TRANSLATION_READY__&&window.StreamHubGeminiTranslation)", value -> {
            if (finished || taskSent) return;
            if ("true".equals(value)) { Log.i("StreamHubGeminiFlow", "stage=bridge_ready"); dispatchBatch(); }
            else main.postDelayed(() -> waitForBridge(attempt + 1), 500);
        });
    }

    private void dispatchBatch() {
        if (finished || taskSent) return;
        int end = Math.min(cues.size(), batchStart + BATCH_SIZE);
        JSONArray items = new JSONArray();
        for (int i = batchStart; i < end; i++) {
            JSONObject item = new JSONObject();
            try { item.put("i", i + 1); item.put("t", cues.get(i).text); items.put(item); }
            catch (Exception ignored) { }
        }
        JSONObject task = new JSONObject();
        try {
            task.put("taskId", "streamhub-subtitle-" + batchStart);
            task.put("prompt", "Terjemahkan semua dialog subtitle berikut ke Bahasa Indonesia yang alami dan ringkas. Pertahankan nama tokoh, makna, konteks, dan gaya percakapan. Jangan menambah atau menghapus dialog. Balas HANYA JSON array valid dengan format [{\\"i\\":1,\\"t\\":\\"hasil terjemahan\\"}]. Nilai i wajib sama persis dengan ID input. Jangan sertakan Markdown atau penjelasan.");
            task.put("items", items);
        } catch (Exception e) { fail("Tidak dapat membuat prompt terjemahan."); return; }
        taskSent = true;
        Log.i("StreamHubGeminiFlow", "stage=manual_prompt_prepare start=" + batchStart + " end=" + end);
        status.setText("Menyiapkan prompt pertama · dialog " + (batchStart + 1) + "–" + end
            + " dari " + cues.size() + ". Setelah terisi, tekan Kirim secara manual di Gemini.");
        web.evaluateJavascript("window.StreamHubGeminiTranslation.prepare(" + task.toString() + ")", null);
    }

    private void onBridgeMessage(String raw) {
        Log.i("StreamHubGeminiFlow", "stage=bridge_message bytes=" + (raw == null ? 0 : raw.length()));
        try {
            JSONObject message = new JSONObject(raw);
            String type = message.optString("type", "");
            if ("status".equals(type)) {
                String value = message.optString("message", "Gemini sedang bekerja…");
                runOnUiThread(() -> { if (!finished && status != null) status.setText(value); });
                return;
            }
            if (!"finished".equals(type)) return;
            String result = message.optString("result", "");
            String state = message.optString("status", "");
            String error = message.optString("error", "");
            runOnUiThread(() -> {
                if (finished) return;
                taskSent = false;
                if (!"completed".equals(state)) {
                    fail(error.isEmpty() ? "Gemini gagal menyelesaikan terjemahan (" + state + ")." : error);
                    return;
                }
                if (!acceptBatch(result)) { fail("Jawaban Gemini tidak valid: ID dialog atau jumlah hasil tidak cocok. File asli tetap aman."); return; }
                batchStart = Math.min(cues.size(), batchStart + BATCH_SIZE);
                if (batchStart < cues.size()) dispatchBatch(); else saveTranslated();
            });
        } catch (Exception ignored) { }
    }

    private boolean acceptBatch(String raw) {
        try {
            JSONArray array = new JSONArray(raw);
            int expected = Math.min(BATCH_SIZE, cues.size() - batchStart);
            if (array.length() != expected) return false;
            boolean[] seen = new boolean[expected];
            for (int i = 0; i < array.length(); i++) {
                JSONObject item = array.getJSONObject(i);
                int id = item.optInt("i", -1);
                String text = item.optString("t", "").trim();
                if (id <= batchStart || id > batchStart + expected || text.isEmpty()) return false;
                int local = id - batchStart - 1;
                if (seen[local]) return false;
                seen[local] = true;
                translated.set(id - 1, text);
            }
            for (boolean value : seen) if (!value) return false;
            return true;
        } catch (Exception e) { return false; }
    }

    private void saveTranslated() {
        try {
            StringBuilder output = new StringBuilder();
            for (int i = 0; i < cues.size(); i++) {
                Cue cue = cues.get(i);
                if (i > 0) output.append("\n\n");
                output.append(cue.number).append('\n').append(cue.timing).append('\n').append(translated.get(i));
            }
            File dir = new File(getCacheDir(), "gemini-translated");
            if (!dir.exists() && !dir.mkdirs()) throw new IllegalStateException("Folder hasil terjemahan tidak dapat dibuat.");
            String base = inputFile.getName().replaceFirst("(?i)\\.srt$", "");
            File out = new File(dir, base + ".id.srt");
            try (FileOutputStream stream = new FileOutputStream(out)) {
                stream.write(output.toString().getBytes(StandardCharsets.UTF_8));
                stream.flush();
                stream.getFD().sync();
            }
            finished = true;
            status.setText("Terjemahan selesai · " + cues.size() + " dialog. Memasang subtitle…");
            setResult(RESULT_OK, getIntent().putExtra(RESULT_FILE, out.getCanonicalPath()));
            main.postDelayed(this::finish, 700);
        } catch (Exception e) { fail(e.getMessage() == null ? "Gagal menyimpan subtitle terjemahan." : e.getMessage()); }
    }

    private void fail(String message) {
        Log.e("StreamHubGeminiFlow", "stage=failed message=" + message);
        if (finished) return;
        finished = true;
        if (status != null) status.setText(message);
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
        setResult(RESULT_CANCELED);
        main.postDelayed(this::finish, 1800);
    }

    @Override public void onBackPressed() {
        if (web != null && web.canGoBack()) { web.goBack(); return; }
        super.onBackPressed();
    }

    @Override protected void onDestroy() {
        Log.i("StreamHubGeminiFlow", "stage=activity_destroy");
        main.removeCallbacksAndMessages(null);
        if (web != null) {
            WebView oldWeb = web;
            web = null;
            oldWeb.stopLoading();
            oldWeb.setWebViewClient(null);
            oldWeb.setWebChromeClient(null);
            ViewGroup parent = (ViewGroup) oldWeb.getParent();
            if (parent != null) parent.removeView(oldWeb);
            oldWeb.removeAllViews();
            oldWeb.destroy();
        }
        super.onDestroy();
    }
}
