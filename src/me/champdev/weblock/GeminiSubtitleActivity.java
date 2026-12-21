package me.champdev.weblock;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.net.Uri;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.WebChromeClient;
import android.webkit.ConsoleMessage;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.Button;
import android.widget.EditText;
import android.text.InputType;
import android.widget.TextView;
import android.widget.Toast;

import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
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
    static final int MAX_BATCH_SIZE = 500;
    static final int MIN_BATCH_SIZE = 1;
    static final int MAX_AUTOMATIC_CORRECTIONS = 1;
    static final int MAX_MINIMUM_BATCH_CORRECTIONS = 3;
    static final String GEMINI_URL = "https://gemini.google.com/app";

    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Cue> cues = new ArrayList<>();
    private WebView web;
    private TextView status;
    private ProgressBar progress;
    private Button correctionButton;
    private EditText batchSizeInput;
    private Button applyBatchSizeButton;
    private Button startTranslationButton;
    private boolean bridgeReady;
    private boolean batchStarted;
    private File inputFile;
    private int batchStart, batchEnd;
    private int currentBatchSize = BATCH_SIZE;
    private String activeTaskId;
    private String lastInvalidAnswer = "";
    private String lastValidationError = "";
    private int correctionAttempts;
    private int transportRetries;
    private int preparationRetries;
    private int correctionTransportRetries;
    private String[] translatedTexts;
    private boolean taskSent, finished, bridgeInstalled, bridgePollStarted;

    private static final class Cue {
        final String number, timing, text;
        Cue(String number, String timing, String text) {
            this.number = number; this.timing = timing; this.text = text;
        }
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        GeminiTranslationService.start(this);
        // Keep the page at the full available width/height. The small native status strip
        // overlays the WebView instead of shrinking the responsive Gemini viewport.
        android.widget.FrameLayout root = new android.widget.FrameLayout(this);
        root.setBackgroundColor(Home.BG);
        web = new WebView(new android.view.ContextThemeWrapper(
            getApplicationContext(), R.style.AppTheme));
        root.addView(web, new android.widget.FrameLayout.LayoutParams(-1, -1));

        LinearLayout statusPanel = new LinearLayout(this);
        statusPanel.setOrientation(LinearLayout.VERTICAL);
        statusPanel.setPadding(12, 6, 12, 4);
        statusPanel.setBackgroundColor(0xCC101820);
        status = new TextView(this);
        status.setText("Menyiapkan subtitle…");
        status.setTextSize(13);
        status.setTextColor(android.graphics.Color.WHITE);
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setIndeterminate(true);
        statusPanel.addView(status, new LinearLayout.LayoutParams(-1, -2));
        statusPanel.addView(progress, new LinearLayout.LayoutParams(-1, 5));

        LinearLayout batchSizeRow = new LinearLayout(this);
        batchSizeRow.setOrientation(LinearLayout.HORIZONTAL);
        batchSizeInput = new EditText(this);
        batchSizeInput.setSingleLine(true);
        batchSizeInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        batchSizeInput.setText(String.valueOf(BATCH_SIZE));
        batchSizeInput.setHint("Jumlah dialog per batch (1–500)");
        batchSizeInput.setTextColor(android.graphics.Color.WHITE);
        batchSizeInput.setHintTextColor(0xFFB0BEC5);
        batchSizeInput.setSelectAllOnFocus(true);
        batchSizeRow.addView(batchSizeInput, new LinearLayout.LayoutParams(0, -2, 1f));
        applyBatchSizeButton = new Button(this);
        applyBatchSizeButton.setText("Gunakan");
        applyBatchSizeButton.setAllCaps(false);
        applyBatchSizeButton.setOnClickListener(v -> applyBatchSizeSelection());
        batchSizeRow.addView(applyBatchSizeButton, new LinearLayout.LayoutParams(-2, -2));
        statusPanel.addView(batchSizeRow, new LinearLayout.LayoutParams(-1, -2));

        startTranslationButton = new Button(this);
        startTranslationButton.setText("Mulai / Siapkan Batch Pertama");
        startTranslationButton.setAllCaps(false);
        startTranslationButton.setEnabled(false);
        startTranslationButton.setOnClickListener(v -> {
            if (!bridgeReady || batchStarted || finished) return;
            if (!applyBatchSizeSelection()) return;
            dispatchBatch();
        });
        statusPanel.addView(startTranslationButton, new LinearLayout.LayoutParams(-1, -2));

        correctionButton = new Button(this);
        correctionButton.setText("Coba ulangi/perbaiki batch ini");
        correctionButton.setAllCaps(false);
        correctionButton.setTextSize(12);
        correctionButton.setVisibility(View.GONE);
        correctionButton.setOnClickListener(v -> {
            correctionAttempts = 0;
            correctionButton.setVisibility(View.GONE);
            prepareCorrectionPrompt();
        });
        statusPanel.addView(correctionButton, new LinearLayout.LayoutParams(-1, -2));
        android.widget.FrameLayout.LayoutParams statusParams =
            new android.widget.FrameLayout.LayoutParams(-1, -2, android.view.Gravity.TOP);
        root.addView(statusPanel, statusParams);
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
                parsedCues = parseSubtitleFile(parsedFile);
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
                translatedTexts = new String[cues.size()];
                if (progress != null) {
                    progress.setIndeterminate(false);
                    progress.setMax(cues.size());
                    progress.setProgress(0);
                }
                status.setText("Menyiapkan Gemini… · " + cues.size() + " dialog");
                initializeGeminiWebView();
            });
        });
        return;
    }

    private boolean applyBatchSizeSelection() {
        if (batchStarted) return false;
        String raw = batchSizeInput == null ? "" : batchSizeInput.getText().toString().trim();
        int selected;
        try { selected = Integer.parseInt(raw); }
        catch (Exception e) {
            Toast.makeText(this, "Masukkan jumlah dialog antara 1 sampai 500.", Toast.LENGTH_LONG).show();
            return false;
        }
        if (selected < 1 || selected > MAX_BATCH_SIZE) {
            Toast.makeText(this, "Ukuran batch harus antara 1 sampai 500 dialog.", Toast.LENGTH_LONG).show();
            return false;
        }
        currentBatchSize = selected;
        if (status != null) status.setText("Ukuran batch awal: " + currentBatchSize
            + " dialog. Bisa diubah sampai batch pertama dimulai.");
        Log.i("StreamHubGeminiFlow", "stage=batch_size_selected size=" + currentBatchSize);
        Toast.makeText(this, "Ukuran batch diatur: " + currentBatchSize + " dialog.", Toast.LENGTH_SHORT).show();
        return true;
    }

    private int nextSmallerBatchSize(int current) {
        int[] steps = new int[] {250, 150, 100, 50, 30, 20, 10, 5, 1};
        for (int step : steps) if (step < current) return step;
        return 1;
    }

    private void lockBatchSizeSelection() {
        if (batchStarted) return;
        batchStarted = true;
        if (batchSizeInput != null) batchSizeInput.setEnabled(false);
        if (applyBatchSizeButton != null) applyBatchSizeButton.setEnabled(false);
        Log.i("StreamHubGeminiFlow", "stage=batch_size_locked size=" + currentBatchSize);
    }

    private void initializeGeminiWebView() {
        Log.i("StreamHubGeminiFlow", "stage=webview_init_begin");
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)
                || !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            fail("Android System WebView belum mendukung bridge aman yang diperlukan.");
            return;
        }

        WebSettings settings = web.getSettings();
        // Match the working Favorites WebView's responsive rendering and Chrome-like UA.
        // Keep file/content access disabled and mixed content blocked for this isolated page.
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setAllowFileAccessFromFileURLs(false);
        settings.setAllowUniversalAccessFromFileURLs(false);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(true);
        settings.setBuiltInZoomControls(true);
        settings.setDisplayZoomControls(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setSupportMultipleWindows(true);
        if (android.os.Build.VERSION.SDK_INT >= 26) settings.setSafeBrowsingEnabled(true);
        if (android.os.Build.VERSION.SDK_INT >= 33) settings.setAlgorithmicDarkeningAllowed(true);
        else if (android.os.Build.VERSION.SDK_INT >= 29) settings.setForceDark(WebSettings.FORCE_DARK_ON);
        settings.setUserAgentString(settings.getUserAgentString()
            .replace("; wv", "").replace(" Version/4.0", ""));
        CookieManager cookies = CookieManager.getInstance();
        cookies.setAcceptCookie(true);
        cookies.setAcceptThirdPartyCookies(web, true);
        logWebViewProfile(settings, cookies);
        if ((getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0)
            WebView.setWebContentsDebuggingEnabled(true);

        try {
            String script = readAsset("gemini_subtitle_translation.js");
            WebViewCompat.addWebMessageListener(web, "StreamHubGeminiBridge",
                Collections.singleton("https://gemini.google.com"), (view, message, origin, isMainFrame, reply) -> {
                    if (view != web || !isMainFrame || origin == null
                            || !"https".equalsIgnoreCase(origin.getScheme())
                            || !"gemini.google.com".equalsIgnoreCase(origin.getHost())
                            || message == null || message.getData() == null
                            || message.getData().length() > 262144) return;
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
                logWebViewState("page_started");
                startBridgePolling(url, "page_started");
            }
            @Override public boolean onRenderProcessGone(WebView view, android.webkit.RenderProcessGoneDetail detail) {
                Log.e("StreamHubGeminiFlow", "stage=render_process_gone didCrash=" + detail.didCrash()
                    + " priority=" + detail.rendererPriorityAtExit());
                return false;
            }
            @Override public void onReceivedError(WebView view, WebResourceRequest request,
                    android.webkit.WebResourceError error) {
                Uri failedUrl = request.getUrl();
                Log.e("StreamHubGeminiFlow", "stage=webview_resource_error mainFrame="
                    + request.isForMainFrame() + " code=" + error.getErrorCode()
                    + " description=" + error.getDescription()
                    + " resource=" + safeResourceLocation(failedUrl));
                if (request.isForMainFrame()) {
                    runOnUiThread(() -> {
                        if (!finished) status.setText("Gemini gagal dimuat: " + error.getDescription());
                    });
                }
            }
            @Override public void onReceivedHttpError(WebView view, WebResourceRequest request,
                    android.webkit.WebResourceResponse errorResponse) {
                if (errorResponse == null) return;
                int code = errorResponse.getStatusCode();
                if (code >= 400) {
                    Log.e("StreamHubGeminiFlow", "stage=webview_http_error mainFrame="
                        + request.isForMainFrame() + " status=" + code
                        + " reason=" + errorResponse.getReasonPhrase()
                        + " resource=" + safeResourceLocation(request.getUrl()));
                }
            }
            @Override public void onReceivedSslError(WebView view,
                    android.webkit.SslErrorHandler handler, android.net.http.SslError error) {
                Log.e("StreamHubGeminiFlow", "stage=webview_ssl_error primary="
                    + (error == null ? "unknown" : error.getPrimaryError())
                    + " resource=" + safeResourceLocation(error == null || error.getUrl() == null ? null : Uri.parse(error.getUrl()))
                    + " action=cancel");
                handler.cancel();
            }
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                if (!request.isForMainFrame()) return false;
                Uri uri = request.getUrl();
                if ("https".equalsIgnoreCase(uri.getScheme())
                        && "gemini.google.com".equalsIgnoreCase(uri.getHost())) return false;
                fail("Gemini mencoba membuka halaman di luar gemini.google.com. Tidak ada proses login yang dijalankan.");
                return true;
            }
            @Override public void onPageCommitVisible(WebView view, String url) {
                Log.i("StreamHubGeminiFlow", "stage=page_commit_visible url=" + safeResourceLocation(Uri.parse(url)));
                logWebViewState("page_commit_visible");
            }
            @Override public void onPageFinished(WebView view, String url) {
                Log.i("StreamHubGeminiFlow", "stage=page_finished url=" + url);
                logWebViewState("page_finished");
                diagnoseGeminiEditor("page_finished");
                scheduleEditorDiagnostics();
                // Fallback only: normally polling starts as soon as Gemini's main frame starts.
                startBridgePolling(url, "page_finished");
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override public void onProgressChanged(WebView view, int newProgress) {
                Log.i("StreamHubGeminiFlow", "stage=web_progress value=" + newProgress);
            }
            @Override public boolean onConsoleMessage(ConsoleMessage message) {
                if (message != null) {
                    Log.w("StreamHubGeminiFlow", "stage=web_console level=" + message.messageLevel()
                        + " line=" + message.lineNumber() + " source=" + message.sourceId()
                        + " message=" + message.message());
                    return true;
                }
                return false;
            }
            @Override public boolean onCreateWindow(WebView view, boolean dialog, boolean userGesture,
                    android.os.Message resultMsg) {
                Log.w("StreamHubGeminiFlow", "stage=popup_requested dialog=" + dialog
                    + " userGesture=" + userGesture + " action=not_opened");
                return false;
            }
            @Override public void onPermissionRequest(android.webkit.PermissionRequest request) {
                Log.w("StreamHubGeminiFlow", "stage=web_permission_requested origin="
                    + request.getOrigin() + " resources=" + java.util.Arrays.toString(request.getResources())
                    + " action=denied");
                request.deny();
            }
            @Override public boolean onJsAlert(WebView view, String url, String message,
                    android.webkit.JsResult result) {
                Log.w("StreamHubGeminiFlow", "stage=js_alert url=" + safeResourceLocation(Uri.parse(url))
                    + " messageLength=" + (message == null ? 0 : message.length()));
                return false;
            }
            @Override public boolean onJsConfirm(WebView view, String url, String message,
                    android.webkit.JsResult result) {
                Log.w("StreamHubGeminiFlow", "stage=js_confirm url=" + safeResourceLocation(Uri.parse(url))
                    + " messageLength=" + (message == null ? 0 : message.length()));
                return false;
            }
            @Override public boolean onJsPrompt(WebView view, String url, String message,
                    String defaultValue, android.webkit.JsPromptResult result) {
                Log.w("StreamHubGeminiFlow", "stage=js_prompt url=" + safeResourceLocation(Uri.parse(url))
                    + " messageLength=" + (message == null ? 0 : message.length()));
                return false;
            }
        });
        web.loadUrl(GEMINI_URL);
        Log.i("StreamHubGeminiFlow", "stage=webview_load_requested url=" + GEMINI_URL);
        logWebViewState("load_requested");
    }

    private void startBridgePolling(String url, String trigger) {
        if (finished || !bridgeInstalled || bridgePollStarted || !isGeminiUrl(url)) return;
        bridgePollStarted = true;
        Log.i("StreamHubGeminiFlow", "stage=guest_bridge_poll_begin trigger=" + trigger);
        if (status != null) status.setText("Gemini terbuka. Memeriksa akses tamu…");
        main.postDelayed(() -> waitForBridge(0), 700);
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
        String lowerName = file.getName().toLowerCase(Locale.ROOT);
        if (!lowerName.endsWith(".srt") && !lowerName.endsWith(".vtt"))
            throw new IllegalArgumentException("Format masukan Gemini hanya mendukung SRT dan WebVTT.");
        return file;
    }

    private List<Cue> parseSubtitleFile(File file) throws Exception {
        String raw;
        try (FileInputStream in = new FileInputStream(file); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[16384]; int n;
            while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
            raw = new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
        raw = raw.replace("\uFEFF", "").replace("\r\n", "\n").replace('\r', '\n');
        List<Cue> parsed = new ArrayList<>();
        Pattern timingPattern = Pattern.compile("^((?:\\d{2}:)?\\d{2}:\\d{2}[,.]\\d{3})\\s+-->\\s+((?:\\d{2}:)?\\d{2}:\\d{2}[,.]\\d{3})(?:\\s+.*)?$");
        for (String block : raw.split("\\n[ \\t]*\\n+")) {
            String trimmedBlock = block.trim();
            if (trimmedBlock.isEmpty() || trimmedBlock.startsWith("WEBVTT")
                    || trimmedBlock.startsWith("NOTE") || trimmedBlock.startsWith("STYLE")
                    || trimmedBlock.startsWith("REGION")) continue;
            String[] lines = trimmedBlock.split("\\n");
            int timingAt = -1;
            java.util.regex.Matcher timingMatcher = null;
            for (int i = 0; i < lines.length; i++) {
                java.util.regex.Matcher candidate = timingPattern.matcher(lines[i].trim());
                if (candidate.matches()) { timingAt = i; timingMatcher = candidate; break; }
            }
            if (timingAt < 0 || timingAt + 1 >= lines.length || timingMatcher == null) continue;
            String number = timingAt > 0 ? lines[timingAt - 1].trim() : String.valueOf(parsed.size() + 1);
            if (!number.matches("\\d+")) number = String.valueOf(parsed.size() + 1);
            String startTime = toSrtTimestamp(timingMatcher.group(1));
            String endTime = toSrtTimestamp(timingMatcher.group(2));
            StringBuilder text = new StringBuilder();
            for (int i = timingAt + 1; i < lines.length; i++) {
                if (text.length() > 0) text.append('\n');
                text.append(lines[i]);
            }
            if (text.toString().trim().isEmpty()) continue;
            parsed.add(new Cue(number, startTime + " --> " + endTime, text.toString()));
        }
        return parsed;
    }

    private String toSrtTimestamp(String value) {
        String normalized = value.replace('.', ',');
        if (normalized.length() == 9) normalized = "00:" + normalized;
        return normalized;
    }

    private void waitForBridge(int attempt) {
        if (finished || taskSent || web == null) return;
        if (attempt > 60) { Log.e("StreamHubGeminiFlow", "stage=bridge_timeout"); fail("Gemini belum siap menerima pesan. Periksa koneksi atau status akses tamu."); return; }
        if (attempt == 0 || attempt % 10 == 0) Log.i("StreamHubGeminiFlow", "stage=bridge_wait attempt=" + attempt);
        web.evaluateJavascript("!!(window.__STREAMHUB_GEMINI_TRANSLATION_READY__&&window.StreamHubGeminiTranslation)", value -> {
            if (finished || taskSent) return;
            if ("true".equals(value)) {
                Log.i("StreamHubGeminiFlow", "stage=bridge_ready");
                bridgeReady = true;
                diagnoseGeminiEditor("bridge_ready");
                if (startTranslationButton != null) startTranslationButton.setEnabled(true);
                if (status != null) status.setText("Gemini siap. Atur jumlah dialog per batch (maksimal 500), lalu tekan Mulai. Batch akan dikirim otomatis.");
            }
            else main.postDelayed(() -> waitForBridge(attempt + 1), 500);
        });
    }

    private void dispatchBatch() {
        if (finished || taskSent) return;
        lockBatchSizeSelection();
        int end = Math.min(cues.size(), batchStart + currentBatchSize);
        JSONArray items = new JSONArray();
        for (int i = batchStart; i < end; i++) {
            JSONObject item = new JSONObject();
            try { item.put("i", i + 1); item.put("t", cues.get(i).text); items.put(item); }
            catch (Exception ignored) { }
        }
        JSONObject task = new JSONObject();
        String taskId = "streamhub-subtitle-" + java.util.UUID.randomUUID().toString();
        try {
            task.put("taskId", taskId);
            task.put("prompt", "Terjemahkan semua dialog subtitle berikut ke Bahasa Indonesia yang alami dan ringkas. Pertahankan nama tokoh, makna, konteks, dan gaya percakapan. Jangan menambah atau menghapus dialog. Balas HANYA JSON array valid dengan format [{\"i\":1,\"t\":\"hasil terjemahan\"}]. Nilai i wajib sama persis dengan ID input. Jangan sertakan Markdown atau penjelasan.");
            task.put("items", items);
        } catch (Exception e) { fail("Tidak dapat membuat prompt terjemahan."); return; }
        taskSent = true;
        batchEnd = end;
        activeTaskId = taskId;
        correctionAttempts = 0;
        Log.i("StreamHubGeminiFlow", "stage=automatic_batch_prepare start=" + batchStart + " end=" + end
            + " taskId=" + activeTaskId);
        if (startTranslationButton != null) startTranslationButton.setEnabled(false);
        status.setText("Menyiapkan dan mengirim batch " + (batchStart + 1) + "–" + end + " secara otomatis ke Gemini.");
        Log.i("StreamHubGeminiFlow", "stage=automatic_prompt_call start=" + batchStart + " end=" + end);
        // prepare() is async. evaluateJavascript does not await its Promise, so its
        // callback value is not the eventual boolean result. Treating that value as
        // false caused a retry (and batch reduction) before Gemini had even received
        // the first prompt. All real outcomes arrive through the verified JS bridge.
        web.evaluateJavascript("window.StreamHubGeminiTranslation.prepare(" + task.toString() + ")", value -> {
            Log.i("StreamHubGeminiFlow", "stage=prompt_prepare_started callbackValue="
                + (value == null ? "null" : value));
            diagnoseGeminiEditor("after_prompt_prepare");
        });
    }

    private String safeResourceLocation(Uri uri) {
        if (uri == null) return "unknown";
        String scheme = uri.getScheme() == null ? "" : uri.getScheme() + "://";
        String host = uri.getHost() == null ? "" : uri.getHost();
        String path = uri.getPath() == null ? "" : uri.getPath();
        String safe = scheme + host + path;
        return safe.length() > 240 ? safe.substring(0, 240) : safe;
    }

    private void logWebViewProfile(WebSettings settings, CookieManager cookies) {
        String ua = settings.getUserAgentString();
        String providerName = "unknown";
        String providerVersion = "unknown";
        try {
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                android.content.pm.PackageInfo info = WebView.getCurrentWebViewPackage();
                if (info != null) {
                    providerName = info.packageName;
                    providerVersion = info.versionName == null ? "unknown" : info.versionName;
                }
            }
        } catch (Exception ignored) { }
        Log.i("StreamHubGeminiFlow", "stage=webview_profile provider=" + providerName
            + " providerVersion=" + providerVersion
            + " js=" + settings.getJavaScriptEnabled()
            + " domStorage=" + settings.getDomStorageEnabled()
            + " database=" + settings.getDatabaseEnabled()
            + " cacheMode=" + settings.getCacheMode()
            + " mixedContent=" + (android.os.Build.VERSION.SDK_INT >= 21
                ? settings.getMixedContentMode() : -1)
            + " wideViewport=" + settings.getUseWideViewPort()
            + " overview=" + settings.getLoadWithOverviewMode()
            + " multipleWindows=" + settings.supportMultipleWindows()
            + " mediaGestureRequired=" + settings.getMediaPlaybackRequiresUserGesture()
            + " fileAccess=" + settings.getAllowFileAccess()
            + " contentAccess=" + settings.getAllowContentAccess()
            + " acceptCookies=" + cookies.acceptCookie()
            + " thirdPartyCookies=" + cookies.acceptThirdPartyCookies(web)
            + " uaHasWv=" + (ua != null && ua.contains("; wv"))
            + " uaHasVersion40=" + (ua != null && ua.contains("Version/4.0"))
            + " uaLength=" + (ua == null ? 0 : ua.length()));
    }

    private void scheduleEditorDiagnostics() {
        // Snapshot once per second for 15 seconds after the document's onPageFinished callback.
        for (int second = 1; second <= 15; second++) {
            final int elapsedSeconds = second;
            main.postDelayed(() -> {
                if (finished || web == null || isFinishing() || isDestroyed()) return;
                diagnoseGeminiEditor("after_page_finished_" + elapsedSeconds + "s");
            }, second * 1000L);
        }
    }

    private void logWebViewState(String stage) {
        if (web == null) return;
        web.post(() -> {
            if (web == null) return;
            android.graphics.drawable.Drawable bg = web.getBackground();
            int windowFlags = getWindow().getAttributes().flags;
            boolean windowHardwareAccelerated = (windowFlags
                & android.view.WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED) != 0;
            android.view.View parent = web.getParent() instanceof android.view.View
                ? (android.view.View) web.getParent() : null;
            Log.i("StreamHubGeminiFlow", "stage=webview_state point=" + stage
                + " width=" + web.getWidth() + " height=" + web.getHeight()
                + " visibility=" + web.getVisibility() + " attached=" + web.isAttachedToWindow()
                + " alpha=" + web.getAlpha() + " progress=" + web.getProgress()
                + " hardwareAccelerated=" + web.isHardwareAccelerated()
                + " windowHardwareAccelerated=" + windowHardwareAccelerated
                + " layerType=" + web.getLayerType()
                + " background=" + (bg == null ? "null" : bg.getClass().getSimpleName())
                + " parentWidth=" + (parent == null ? -1 : parent.getWidth())
                + " parentHeight=" + (parent == null ? -1 : parent.getHeight())
                + " statusWidth=" + (status == null ? -1 : status.getWidth())
                + " statusHeight=" + (status == null ? -1 : status.getHeight())
                + " x=" + web.getX() + " y=" + web.getY());
        });
    }

    private void diagnoseGeminiEditor(String point) {
        if (web == null || finished) return;
        final String js = "(()=>{const all=[...document.querySelectorAll('[contenteditable=true],textarea,input,[role=textbox]')];"
            + "const visible=all.filter(e=>{const r=e.getBoundingClientRect(),s=getComputedStyle(e);"
            + "return r.width>0&&r.height>0&&s.display!=='none'&&s.visibility!=='hidden'});"
            + "const enabled=visible.filter(e=>!e.disabled&&e.getAttribute('aria-disabled')!=='true');"
            + "const bodyText=(document.body&&document.body.innerText)||'';"
            + "const controls=[...document.querySelectorAll('button,a,[role=button]')];"
            + "const signInControls=controls.filter(e=>{const t=(e.innerText||e.getAttribute('aria-label')||'').trim();"
            + "return /sign in|log in|masuk/i.test(t)&&e.getClientRects().length>0}).length;"
            + "const resources=performance.getEntriesByType('resource');"
            + "const types={};resources.forEach(r=>{const k=r.initiatorType||'other';types[k]=(types[k]||0)+1});"
            + "const nav=performance.getEntriesByType('navigation')[0];"
            + "return JSON.stringify({readyState:document.readyState,body:!!document.body,"
            + "bodyTextLength:bodyText.length,signInText:/sign in|log in|masuk/i.test(bodyText),"
            + "signInControls:signInControls,candidates:all.length,visible:visible.length,enabled:enabled.length,"
            + "contenteditable:document.querySelectorAll('[contenteditable=true]').length,"
            + "textareas:document.querySelectorAll('textarea').length,"
            + "roleTextboxes:document.querySelectorAll('[role=textbox]').length,"
            + "resourceCount:resources.length,resourceTypes:types,"
            + "domContentLoaded:nav?Math.round(nav.domContentLoadedEventEnd):0,"
            + "loadEventEnd:nav?Math.round(nav.loadEventEnd):0,"
            + "visibility:document.visibilityState})})()";
        web.evaluateJavascript(js, value -> Log.i("StreamHubGeminiFlow",
            "stage=editor_diagnostic point=" + point + " pageProgress="
                + (web == null ? -1 : web.getProgress()) + " result=" + value));
    }

    private void onBridgeMessage(String raw) {
        Log.i("StreamHubGeminiFlow", "stage=bridge_message bytes=" + (raw == null ? 0 : raw.length()));
        try {
            JSONObject message = new JSONObject(raw);
            String type = message.optString("type", "");
            if ("status".equals(type)) {
                String value = message.optString("message", "Menyiapkan Gemini…");
                runOnUiThread(() -> { if (!finished && status != null) status.setText(value); });
            } else if ("answer".equals(type)) {
                String taskId = message.optString("taskId", "");
                String answer = message.optString("text", "");
                runOnUiThread(() -> acceptGeminiAnswer(taskId, answer));
            } else if ("timeout".equals(type)) {
                String taskId = message.optString("taskId", "");
                String phase = message.optString("phase", "initial");
                String reason = message.optString("message", "Gemini tidak mengembalikan jawaban.");
                runOnUiThread(() -> {
                    if ("correction".equals(phase)) handleCorrectionPreparationFailure(taskId, reason);
                    else handleGeminiTimeout(taskId, reason);
                });
            } else if ("send_failed".equals(type)) {
                String taskId = message.optString("taskId", "");
                String phase = message.optString("phase", "initial");
                String reason = message.optString("message", "Prompt belum berhasil dikirim.");
                runOnUiThread(() -> {
                    if ("correction".equals(phase)) handleCorrectionPreparationFailure(taskId, reason);
                    else handleGeminiPreparationFailure(taskId, reason);
                });
            }
        } catch (Exception e) {
            Log.e("StreamHubGeminiFlow", "stage=bridge_message_invalid", e);
        }
    }

    private void acceptGeminiAnswer(String taskId, String rawAnswer) {
        if (finished || !taskSent || activeTaskId == null || !activeTaskId.equals(taskId)) {
            Log.w("StreamHubGeminiFlow", "stage=answer_ignored taskId=" + taskId
                + " activeTaskId=" + activeTaskId + " taskSent=" + taskSent);
            return;
        }
        try {
            if (correctionButton != null) correctionButton.setVisibility(View.GONE);
            String json = extractCompleteJsonArray(rawAnswer, batchStart + 1, batchEnd - batchStart);
            if (json == null) throw new IllegalArgumentException("Gemini tidak mengembalikan JSON array lengkap.");
            JSONArray result = new JSONArray(json);
            int expectedCount = batchEnd - batchStart;
            if (expectedCount <= 0 || result.length() != expectedCount)
                throw new IllegalArgumentException("Jumlah dialog hasil tidak sesuai. Diharapkan "
                    + expectedCount + ", diterima " + result.length() + ".");

            String[] batchValues = new String[expectedCount];
            boolean[] seen = new boolean[expectedCount];
            for (int i = 0; i < result.length(); i++) {
                JSONObject item = result.optJSONObject(i);
                if (item == null) throw new IllegalArgumentException("Item hasil ke-" + (i + 1) + " bukan objek JSON.");
                int id = item.optInt("i", -1);
                if (id < batchStart + 1 || id > batchEnd)
                    throw new IllegalArgumentException("ID dialog di luar batch: " + id + ".");
                int slot = id - batchStart - 1;
                if (seen[slot]) throw new IllegalArgumentException("ID dialog duplikat: " + id + ".");
                String value = item.optString("t", "")
                    .replace("\\\\r\\\\n", "\\n")
                    .replace("\\\\n", "\\n")
                    .replace("\\\\r", "\\n")
                    .trim();
                if (value.isEmpty()) throw new IllegalArgumentException("Terjemahan dialog " + id + " kosong.");
                seen[slot] = true;
                batchValues[slot] = value;
            }
            for (int i = 0; i < expectedCount; i++) {
                if (!seen[i]) throw new IllegalArgumentException("Terjemahan dialog "
                    + (batchStart + i + 1) + " tidak ditemukan.");
            }

            System.arraycopy(batchValues, 0, translatedTexts, batchStart, expectedCount);
            lastInvalidAnswer = "";
            lastValidationError = "";
            correctionAttempts = 0;
            transportRetries = 0;
            preparationRetries = 0;
            correctionTransportRetries = 0;
            if (correctionButton != null) correctionButton.setVisibility(View.GONE);
            int completed = batchEnd;
            if (progress != null) {
                progress.setIndeterminate(false);
                progress.setMax(cues.size());
                progress.setProgress(completed);
            }
            Log.i("StreamHubGeminiFlow", "stage=answer_validated taskId=" + taskId
                + " start=" + batchStart + " end=" + batchEnd + " count=" + expectedCount);

            if (batchEnd < cues.size()) {
                batchStart = batchEnd;
                taskSent = false;
                activeTaskId = null;
                status.setText("Batch valid: " + completed + "/" + cues.size()
                    + " dialog. Mengirim batch berikutnya secara otomatis…");
                main.postDelayed(this::dispatchBatch, 700);
                return;
            }
            try {
                writeTranslatedSrt();
            } catch (Exception storageError) {
                // The Gemini answer is already validated and retained in translatedTexts.
                // A storage failure must never be misclassified as a bad model answer.
                Log.e("StreamHubGeminiFlow", "stage=translated_file_write_failed validated=true", storageError);
                fail("Terjemahan Gemini sudah valid, tetapi file SRT gagal disimpan: "
                    + (storageError.getMessage() == null ? "kesalahan penyimpanan" : storageError.getMessage())
                    + ". Tidak ada permintaan terjemahan ulang yang dikirim. Periksa ruang penyimpanan dan izin folder.");
            }
        } catch (Exception e) {
            lastInvalidAnswer = rawAnswer == null ? "" : rawAnswer;
            lastValidationError = e.getMessage() == null ? "Format jawaban tidak dikenali." : e.getMessage();
            Log.e("StreamHubGeminiFlow", "stage=answer_rejected taskId=" + taskId
                + " message=" + lastValidationError);
            int correctionLimit = currentBatchSize <= MIN_BATCH_SIZE
                ? MAX_MINIMUM_BATCH_CORRECTIONS : MAX_AUTOMATIC_CORRECTIONS;
            if (correctionAttempts < correctionLimit) {
                correctionAttempts++;
                if (correctionButton != null) correctionButton.setVisibility(View.GONE);
                if (status != null) status.setText("Jawaban batch " + (batchStart + 1) + "–" + batchEnd
                    + " belum valid: " + lastValidationError
                    + "\nMeminta Gemini memperbaiki otomatis (" + correctionAttempts + "/"
                    + correctionLimit + "). Batch tidak dilewati.");
                Log.w("StreamHubGeminiFlow", "stage=automatic_correction_retry attempt="
                    + correctionAttempts + " taskId=" + taskId);
                main.postDelayed(this::prepareCorrectionPrompt, 5000);
            } else if (currentBatchSize > MIN_BATCH_SIZE) {
                int previousSize = currentBatchSize;
                currentBatchSize = nextSmallerBatchSize(currentBatchSize);
                correctionAttempts = 0;
                taskSent = false;
                activeTaskId = null;
                preparationRetries = 0;
                lastInvalidAnswer = "";
                lastValidationError = "";
                if (correctionButton != null) correctionButton.setVisibility(View.GONE);
                Log.w("StreamHubGeminiFlow", "stage=adaptive_batch_reduce from=" + previousSize
                    + " to=" + currentBatchSize + " retryStart=" + batchStart);
                if (status != null) status.setText("Gemini belum berhasil menjawab batch "
                    + (batchStart + 1) + "–" + batchEnd + ". Ukuran batch otomatis diturunkan dari "
                    + previousSize + " menjadi " + currentBatchSize
                    + " dialog. StreamHub mengulang dari dialog yang sama; tidak ada dialog dilewati.");
                main.postDelayed(this::dispatchBatch, 1200);
            } else {
                String message = "Gemini masih menghasilkan jawaban tidak valid pada batch terkecil ("
                    + currentBatchSize + " dialog) setelah " + MAX_MINIMUM_BATCH_CORRECTIONS
                    + " perbaikan otomatis. Proses dihentikan agar tidak mengulang tanpa batas. "
                    + "Batch tetap aman dan tidak ada dialog dilewati.";
                if (correctionButton != null) correctionButton.setVisibility(View.GONE);
                fail(message);
            }
        }
    }

    // A preparation failure means no prompt was confirmed as submitted.
    // Preserve the selected batch size and the current cue range; never treat this
    // as a transport timeout or trigger adaptive batch reduction.
    private void handleGeminiPreparationFailure(String taskId, String reason) {
        if (finished || !taskSent || activeTaskId == null || !activeTaskId.equals(taskId)) return;
        Log.w("StreamHubGeminiFlow", "stage=prompt_not_submitted taskId=" + taskId
            + " batchSize=" + currentBatchSize + " batchStart=" + batchStart
            + " reason=" + reason);
        taskSent = false;
        activeTaskId = null;
        if (correctionButton != null) correctionButton.setVisibility(View.GONE);
        preparationRetries++;
        Log.w("StreamHubGeminiFlow", "stage=preparation_retry_same_batch attempt="
            + preparationRetries + " batchSize=" + currentBatchSize + " range="
            + (batchStart + 1) + "-" + batchEnd);
        if (preparationRetries <= 3) {
            if (status != null) status.setText("Gemini belum siap menerima prompt. StreamHub mencoba ulang persiapan "
                + preparationRetries + "/3 dengan ukuran batch tetap " + currentBatchSize
                + "; tidak ada prompt ganda atau dialog yang dilewati. " + (reason == null ? "" : reason));
            main.postDelayed(this::dispatchBatch, 5000L * preparationRetries);
        } else {
            fail("Persiapan Gemini gagal 3 kali. Batch " + (batchStart + 1) + "–" + batchEnd
                + " tetap aman dan belum dikirim. Periksa halaman Gemini, lalu mulai ulang penerjemahan.");
        }
    }

    private void handleGeminiTimeout(String taskId, String reason) {
        if (finished || !taskSent || activeTaskId == null || !activeTaskId.equals(taskId)) return;
        Log.w("StreamHubGeminiFlow", "stage=automatic_transport_retry taskId=" + taskId
            + " batchSize=" + currentBatchSize + " retry=" + transportRetries);
        scheduleAutomaticTransportRetry(reason);
    }

    private void handleGeminiSendFailure(String reason) {
        if (finished || !taskSent) return;
        handleGeminiPreparationFailure(activeTaskId, reason);
    }

    private void handleCorrectionPreparationFailure(String taskId, String reason) {
        if (finished || !taskSent || activeTaskId == null || !activeTaskId.equals(taskId)) return;
        correctionTransportRetries++;
        Log.w("StreamHubGeminiFlow", "stage=correction_prepare_retry taskId=" + taskId
            + " attempt=" + correctionTransportRetries + " reason=" + reason);
        if (correctionTransportRetries <= 3) {
            if (status != null) status.setText("Instruksi perbaikan belum terkirim. StreamHub mencoba ulang otomatis "
                + correctionTransportRetries + "/3 tanpa mengubah ukuran batch…");
            main.postDelayed(this::prepareCorrectionPrompt, 5000L * correctionTransportRetries);
        } else {
            correctionTransportRetries = 0;
            // Keep the same cue range and batch size. Only an invalid model answer,
            // not a composer/transport preparation error, may trigger adaptive sizing.
            taskSent = false;
            activeTaskId = null;
            fail("Instruksi perbaikan Gemini gagal dikirim setelah 3 percobaan. Batch "
                + (batchStart + 1) + "–" + batchEnd + " tetap aman; ukuran batch tidak diubah.");
        }
    }

    private void scheduleAutomaticTransportRetry(String reason) {
        lastInvalidAnswer = "";
        lastValidationError = reason == null || reason.trim().isEmpty()
            ? "Pengiriman atau respons Gemini gagal." : reason;
        correctionAttempts = 0;
        taskSent = false;
        activeTaskId = null;
        if (correctionButton != null) correctionButton.setVisibility(View.GONE);
        transportRetries++;
        if (transportRetries <= 2) {
            Log.w("StreamHubGeminiFlow", "stage=transport_retry_same_batch attempt="
                + transportRetries + " batchSize=" + currentBatchSize + " start=" + batchStart);
            if (status != null) status.setText("Gemini belum menjawab. Mencoba ulang batch yang sama "
                + transportRetries + "/2; ukuran batch tetap " + currentBatchSize + " dialog…");
            main.postDelayed(this::dispatchBatch, 8000L + 5000L * (transportRetries - 1));
            return;
        }
        if (currentBatchSize > MIN_BATCH_SIZE) {
            int previousSize = currentBatchSize;
            currentBatchSize = nextSmallerBatchSize(currentBatchSize);
            transportRetries = 0;
            Log.w("StreamHubGeminiFlow", "stage=automatic_transport_batch_reduce from="
                + previousSize + " to=" + currentBatchSize + " retryStart=" + batchStart);
            if (status != null) status.setText("Pengiriman/jawaban Gemini gagal. Ukuran batch otomatis diturunkan dari "
                + previousSize + " menjadi " + currentBatchSize + ". Mengulang batch yang sama tanpa melewati dialog…");
            main.postDelayed(this::dispatchBatch, 8000);
            return;
        }
        fail("Penerjemahan dihentikan setelah 2 percobaan ulang pada batch terkecil. Batch "
            + (batchStart + 1) + "–" + batchEnd + " tetap aman dan belum dilewati. Periksa koneksi atau sesi Gemini, lalu mulai ulang proses.");
    }

    private void prepareCorrectionPrompt() {
        if (finished || web == null || !taskSent || activeTaskId == null
                || batchEnd <= batchStart || (lastInvalidAnswer.isEmpty() && lastValidationError.isEmpty())) {
            if (status != null) status.setText("Tidak ada jawaban gagal yang bisa diperbaiki. Periksa batch aktif.");
            return;
        }
        JSONArray items = new JSONArray();
        for (int i = batchStart; i < batchEnd; i++) {
            JSONObject item = new JSONObject();
            try {
                item.put("i", i + 1);
                item.put("t", cues.get(i).text);
                items.put(item);
            } catch (Exception e) {
                Log.e("StreamHubGeminiFlow", "stage=correction_payload_failed", e);
                return;
            }
        }

        JSONObject correction = new JSONObject();
        try {
            correction.put("taskId", activeTaskId);
            correction.put("items", items);
            correction.put("validationError", lastValidationError);
            // Keep the correction prompt bounded; original source cues are always included in full.
            String answerExcerpt = lastInvalidAnswer.length() > 60000
                ? lastInvalidAnswer.substring(0, 60000) + "\n[Jawaban sebelumnya dipotong; gunakan data sumber di atas sebagai acuan.]"
                : lastInvalidAnswer;
            correction.put("previousAnswer", answerExcerpt);
        } catch (Exception e) {
            Log.e("StreamHubGeminiFlow", "stage=correction_payload_failed", e);
            if (status != null) status.setText("Tidak dapat menyiapkan instruksi perbaikan.");
            return;
        }

        if (correctionButton != null) {
            correctionButton.setEnabled(false);
            correctionButton.setVisibility(View.GONE);
        }
        status.setText("Mengirim instruksi perbaikan otomatis untuk batch " + (batchStart + 1)
            + "–" + batchEnd + "…");
        String script = "window.StreamHubGeminiTranslation"
            + "&&window.StreamHubGeminiTranslation.prepareCorrection("
            + correction.toString() + ")";
        web.evaluateJavascript(script, value -> {
            boolean prepared = "true".equals(value);
            if (correctionButton != null) {
                correctionButton.setEnabled(true);
                correctionButton.setText("Coba perbaiki batch ini lagi");
            }
            if (prepared) {
                correctionTransportRetries = 0;
                Log.i("StreamHubGeminiFlow", "stage=correction_prompt_prepare_started taskId=" + activeTaskId
                    + " attempt=" + correctionAttempts);
                if (status != null) status.setText("Gemini sedang memperbaiki jawaban batch "
                    + (batchStart + 1) + "–" + batchEnd + ". Menunggu hasil otomatis…");
            } else {
                Log.w("StreamHubGeminiFlow", "stage=correction_async_prepare_pending callbackValue=" + value
                    + " taskId=" + activeTaskId);
                // prepareCorrection() is async and reports its real result through the bridge.
                // Its immediate JS return value is not evidence of send success or failure.
            }
        });
    }

    // Gemini's rendered code blocks occasionally contain literal line breaks
    // inside a quoted JSON value. Escape only raw control characters in strings;
    // preserve existing JSON escape sequences such as \\n and \\".
    private String escapeRawJsonStringControls(String value) {
        StringBuilder out = new StringBuilder(value.length() + 16);
        boolean inString = false, escaped = false;
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (inString) {
                if (escaped) { out.append(ch); escaped = false; continue; }
                if (ch == '\\') { out.append(ch); escaped = true; continue; }
                if (ch == '"') { out.append(ch); inString = false; continue; }
                if (ch == '\n') { out.append("\\n"); continue; }
                if (ch == '\r') { out.append("\\r"); continue; }
                if (ch == '\t') { out.append("\\t"); continue; }
            } else if (ch == '"') {
                inString = true;
            }
            out.append(ch);
        }
        return out.toString();
    }

    // Gemini can include quoted examples or previous JSON before the actual
    // result. Search every complete array and prefer the one matching this batch.
    private String extractCompleteJsonArray(String text, int firstId, int expectedCount) {
        if (text == null || text.isEmpty() || expectedCount <= 0) return null;
        for (int start = 0; start < text.length(); start++) {
            if (text.charAt(start) != '[') continue;
            int depth = 0;
            boolean inString = false, escaped = false;
            for (int i = start; i < text.length(); i++) {
                char ch = text.charAt(i);
                if (inString) {
                    if (escaped) escaped = false;
                    else if (ch == '\\') escaped = true;
                    else if (ch == '"') inString = false;
                    continue;
                }
                if (ch == '"') inString = true;
                else if (ch == '[') depth++;
                else if (ch == ']') {
                    depth--;
                    if (depth == 0) {
                        String candidate = escapeRawJsonStringControls(text.substring(start, i + 1));
                        try {
                            JSONArray array = new JSONArray(candidate);
                            if (array.length() != expectedCount) break;
                            boolean[] seen = new boolean[expectedCount];
                            boolean matches = true;
                            for (int n = 0; n < array.length(); n++) {
                                JSONObject item = array.optJSONObject(n);
                                if (item == null) { matches = false; break; }
                                Object rawId = item.opt("i");
                                int id;
                                try {
                                    if (rawId instanceof Number) id = ((Number) rawId).intValue();
                                    else id = Integer.parseInt(String.valueOf(rawId).trim());
                                } catch (Exception invalidId) { matches = false; break; }
                                if (id < firstId || id >= firstId + expectedCount) { matches = false; break; }
                                int slot = id - firstId;
                                if (seen[slot] || item.optString("t", "").trim().isEmpty()) {
                                    matches = false; break;
                                }
                                seen[slot] = true;
                            }
                            if (matches) {
                                for (boolean found : seen) if (!found) { matches = false; break; }
                            }
                            if (matches) return candidate;
                        } catch (Exception ignored) { break; }
                    }
                }
            }
        }
        return null;
    }

    static File getTranslatedDirectory(android.content.Context context) {
        File documents = context.getExternalFilesDir(android.os.Environment.DIRECTORY_DOCUMENTS);
        File base = documents != null
            ? new File(documents, "StreamHub/Translated")
            : new File(context.getFilesDir(), "translated-subtitles");
        return base;
    }

    private void writeTranslatedSrt() throws Exception {
        if (translatedTexts == null || translatedTexts.length != cues.size())
            throw new IllegalStateException("Data terjemahan belum lengkap.");
        StringBuilder srt = new StringBuilder();
        for (int i = 0; i < cues.size(); i++) {
            String translated = translatedTexts[i];
            if (translated == null || translated.trim().isEmpty())
                throw new IllegalStateException("Dialog " + (i + 1) + " belum diterjemahkan.");
            if (i > 0) srt.append("\n\n");
            Cue cue = cues.get(i);
            srt.append(cue.number).append('\n')
                .append(cue.timing).append('\n')
                .append(translated.replace("\r\n", "\n").replace('\r', '\n').trim());
        }

        File directory = getTranslatedDirectory(this);
        if (!directory.isDirectory() && !directory.mkdirs())
            throw new IllegalStateException("Folder hasil terjemahan tidak dapat dibuat.");
        File output = new File(directory, "subtitle_id_" + System.currentTimeMillis() + ".srt");
        File temporary = new File(directory, output.getName() + ".tmp");
        try (java.io.FileOutputStream stream = new java.io.FileOutputStream(temporary)) {
            stream.write(srt.toString().getBytes(StandardCharsets.UTF_8));
            stream.flush();
            stream.getFD().sync();
        }
        if (!temporary.renameTo(output)) {
            temporary.delete();
            throw new IllegalStateException("File SRT hasil tidak dapat diselesaikan.");
        }
        if (!output.isFile() || output.length() <= 0 || output.length() > 30L * 1024L * 1024L) {
            output.delete();
            throw new IllegalStateException("Ukuran file SRT hasil tidak valid.");
        }

        finished = true;
        setResult(RESULT_OK, new android.content.Intent().putExtra(RESULT_FILE, output.getAbsolutePath()));
        if (progress != null) progress.setProgress(cues.size());
        if (status != null) status.setText("Terjemahan selesai: " + cues.size()
            + " dialog. Tersimpan di Dokumen/StreamHub/Translated; memasang subtitle ke player…");
        Log.i("StreamHubGeminiFlow", "stage=translated_srt_saved file=" + output.getName()
            + " bytes=" + output.length() + " cues=" + cues.size());
        main.postDelayed(this::finish, 900);
    }

    private void fail(String message) {
        Log.e("StreamHubGeminiFlow", "stage=failed message=" + message);
        if (finished) return;
        finished = true;
        if (status != null) status.setText(message + "\nTekan Back untuk kembali ke player.");
        if (progress != null) {
            progress.setIndeterminate(false);
            progress.setProgress(web == null ? 0 : web.getProgress());
        }
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
        setResult(RESULT_CANCELED);
        Log.w("StreamHubGeminiFlow", "stage=activity_kept_open_after_failure");
    }

    @Override public void onBackPressed() {
        if (web != null && web.canGoBack()) { web.goBack(); return; }
        super.onBackPressed();
    }

    @Override protected void onPause() {
        Log.i("StreamHubGeminiFlow", "stage=activity_pause_background_webview_kept pageProgress="
            + (web == null ? -1 : web.getProgress()));
        super.onPause();
        // Keep Gemini page timers active while the Activity is behind another app.
        // The foreground service raises process importance; Android may still throttle WebView work.
        CookieManager.getInstance().flush();
    }

    @Override protected void onResume() {
        super.onResume();
        if (web != null) {
            web.onResume();
            web.resumeTimers();
        }
        Log.i("StreamHubGeminiFlow", "stage=activity_resume pageProgress="
            + (web == null ? -1 : web.getProgress()));
    }

    @Override protected void onDestroy() {
        Log.i("StreamHubGeminiFlow", "stage=activity_destroy pageProgress="
            + (web == null ? -1 : web.getProgress())
            + " attached=" + (web != null && web.isAttachedToWindow()));
        main.removeCallbacksAndMessages(null);
        GeminiTranslationService.stop(this);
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
