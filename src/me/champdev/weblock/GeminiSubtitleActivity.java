package me.champdev.weblock;

import android.app.Activity;
import android.app.Dialog;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.Window;
import android.view.WindowManager;
import android.os.Bundle;
import android.os.Environment;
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
import android.widget.ScrollView;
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
    static final int BATCH_SIZE = 200;
    private int adaptiveBatchSize = BATCH_SIZE;
    static final int MAX_AUTOMATIC_CORRECTIONS = 2;
    static final String GEMINI_URL = "https://gemini.google.com/app";

    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Cue> cues = new ArrayList<>();
    private WebView web;
    private TextView status;
    private ProgressBar progress;
    private Button correctionButton;
    private Dialog promptDialog;
    private String pendingPromptTitle, pendingPromptText;
    private PromptSendListener pendingPromptListener;
    private String translationPrompt;
    private String correctionPrompt;
    private String sourceFileName = "subtitle";
    private boolean promptConfigured;
    private interface PromptSendListener { void onSend(String value); }
    private int batchStart, batchEnd;
    private int nextCueIndex;
    private final List<Integer> retryCueIndexes = new ArrayList<>();
    private final List<Integer> activeBatchIndexes = new ArrayList<>();
    private String activeTaskId;
    private String lastInvalidAnswer = "";
    private String lastValidationError = "";
    private int correctionAttempts;
    private int automaticSendFailures;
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
        correctionButton = new Button(this);
        correctionButton.setText("Coba ulangi/perbaiki batch ini");
        correctionButton.setAllCaps(false);
        correctionButton.setTextSize(12);
        correctionButton.setVisibility(View.GONE);
        correctionButton.setOnClickListener(v -> {
            correctionButton.setVisibility(View.GONE);
            if (!promptConfigured && pendingPromptListener != null && pendingPromptText != null) {
                showPromptEditor(pendingPromptTitle, pendingPromptText, pendingPromptListener);
            } else {
                correctionAttempts = 0;
                prepareCorrectionPrompt();
            }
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
                cues.addAll(parsedCues);
                String requestedLabel = getIntent().getStringExtra(EXTRA_LABEL);
                // PlayerActivity may copy the selected subtitle into a generic cache filename.
                // Prefer its original display name so the translated file keeps the release name.
                String labelLower = requestedLabel == null ? "" : requestedLabel.toLowerCase(Locale.ROOT);
                boolean hasSubtitleExtension = labelLower.endsWith(".srt")
                    || labelLower.endsWith(".vtt") || labelLower.endsWith(".ass")
                    || labelLower.endsWith(".ssa");
                sourceFileName = hasSubtitleExtension
                    ? new File(requestedLabel).getName() : parsedFile.getName();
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
                String scheme = uri == null ? "" : String.valueOf(uri.getScheme());
                String host = uri == null || uri.getHost() == null ? "" : uri.getHost();
                String path = uri == null || uri.getPath() == null ? "" : uri.getPath();
                if ("https".equalsIgnoreCase(scheme)
                        && "gemini.google.com".equalsIgnoreCase(host)) {
                    Log.i("StreamHubGeminiFlow", "stage=main_frame_navigation_allowed host=gemini.google.com");
                    return false;
                }
                // Record only destination metadata. Never log query/fragment values because
                // Google navigation URLs may contain transient session or authorization data.
                Log.e("StreamHubGeminiFlow", "stage=main_frame_navigation_blocked"
                    + " scheme=" + scheme
                    + " host=" + host
                    + " port=" + (uri == null ? -1 : uri.getPort())
                    + " path=" + (path.length() > 180 ? path.substring(0, 180) : path)
                    + " mainFrame=" + request.isForMainFrame());
                String destination = host.isEmpty() ? "(host tidak diketahui)" : host;
                fail("Gemini mencoba membuka halaman di luar gemini.google.com (host tujuan: "
                    + destination + "). Navigasi diblokir; tidak ada proses login yang dijalankan.");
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
            if ("true".equals(value)) {
                Log.i("StreamHubGeminiFlow", "stage=bridge_ready");
                diagnoseGeminiEditor("bridge_ready");
                dispatchBatch();
            }
            else main.postDelayed(() -> waitForBridge(attempt + 1), 500);
        });
    }


    private int promptDp(float v) {
        return (int)(v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void showInitialPromptSetup(JSONObject task, JSONArray items) {
        if (isFinishing() || isDestroyed() || promptConfigured) return;
        if (promptDialog != null && promptDialog.isShowing()) promptDialog.dismiss();
        Dialog d = new Dialog(this);
        promptDialog = d;
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(promptDp(10), promptDp(8), promptDp(10), promptDp(8));
        panel.setBackgroundColor(0xF21B2632);

        TextView heading = new TextView(this);
        heading.setText("KONFIGURASI PROMPT GEMINI");
        heading.setTextColor(-1); heading.setTextSize(15);
        heading.setTypeface(null, android.graphics.Typeface.BOLD);
        heading.setPadding(promptDp(8), promptDp(8), promptDp(8), promptDp(8));
        panel.addView(heading, new LinearLayout.LayoutParams(-1, -2));

        TextView note = new TextView(this);
        note.setText("Edit kedua prompt sebelum mulai. Setelah tombol Mulai ditekan, semua batch dan perbaikan dikirim otomatis tanpa input atau klik Kirim Gemini lagi.");
        note.setTextColor(0xFFDCE4EA); note.setTextSize(11);
        panel.addView(note, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout fields = new LinearLayout(this);
        fields.setOrientation(LinearLayout.VERTICAL);
        EditText translationEdit = createPromptEdit(buildTranslationPrompt());
        EditText correctionEdit = createPromptEdit(buildCorrectionPrompt());
        TextView translationLabel = promptFieldLabel("PROMPT TERJEMAHAN");
        TextView correctionLabel = promptFieldLabel("PROMPT PERBAIKAN OTOMATIS");
        fields.addView(translationLabel);
        fields.addView(translationEdit, new LinearLayout.LayoutParams(-1, promptDp(190)));
        fields.addView(correctionLabel);
        LinearLayout.LayoutParams correctionParams = new LinearLayout.LayoutParams(-1, promptDp(190));
        correctionParams.topMargin = promptDp(8);
        fields.addView(correctionEdit, correctionParams);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(false);
        scroll.addView(fields);
        panel.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));

        LinearLayout buttons = new LinearLayout(this);
        buttons.setGravity(Gravity.END);
        Button cancel = new Button(this); cancel.setText("Batal"); cancel.setAllCaps(false);
        Button start = new Button(this); start.setText("Mulai terjemahan otomatis"); start.setAllCaps(false);
        buttons.addView(cancel, new LinearLayout.LayoutParams(0, -2, 1f));
        buttons.addView(start, new LinearLayout.LayoutParams(0, -2, 2f));
        panel.addView(buttons);
        d.setContentView(panel);
        d.setCancelable(false);
        d.setCanceledOnTouchOutside(false);
        d.show();
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawableResource(android.R.color.transparent);
            WindowManager.LayoutParams p = w.getAttributes();
            p.width = (int)(getResources().getDisplayMetrics().widthPixels * .94f);
            p.height = (int)(getResources().getDisplayMetrics().heightPixels * .88f);
            p.gravity = Gravity.CENTER; p.dimAmount = .12f;
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND); w.setAttributes(p);
        }
        cancel.setOnClickListener(v -> {
            d.dismiss(); if (promptDialog == d) promptDialog = null;
            finished = true;
            setResult(RESULT_CANCELED);
            finish();
        });
        start.setOnClickListener(v -> {
            String translated = translationEdit.getText() == null ? "" : translationEdit.getText().toString().trim();
            String corrected = correctionEdit.getText() == null ? "" : correctionEdit.getText().toString().trim();
            if (translated.isEmpty()) { translationEdit.setError("Prompt terjemahan tidak boleh kosong"); return; }
            if (corrected.isEmpty()) { correctionEdit.setError("Prompt perbaikan tidak boleh kosong"); return; }
            start.setEnabled(false);
            translationPrompt = translated;
            correctionPrompt = corrected;
            promptConfigured = true;
            d.dismiss(); if (promptDialog == d) promptDialog = null;
            Log.i("StreamHubGeminiFlow", "stage=initial_prompts_configured translationChars="
                + translationPrompt.length() + " correctionChars=" + correctionPrompt.length());
            if (status != null) status.setText("Konfigurasi tersimpan. Memulai batch pertama secara otomatis…");
            sendTranslationBatch(task, items, translationPrompt);
        });
    }

    private TextView promptFieldLabel(String value) {
        TextView label = new TextView(this);
        label.setText(value);
        label.setTextColor(0xFFEAF2F8);
        label.setTextSize(12);
        label.setTypeface(null, android.graphics.Typeface.BOLD);
        label.setPadding(promptDp(6), promptDp(10), promptDp(6), promptDp(4));
        return label;
    }

    private EditText createPromptEdit(String initial) {
        EditText edit = new EditText(this);
        edit.setText(initial);
        edit.setTextColor(-1);
        edit.setTextSize(12);
        edit.setGravity(Gravity.TOP | Gravity.START);
        edit.setInputType(android.text.InputType.TYPE_CLASS_TEXT
            | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
            | android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        edit.setBackgroundColor(0xFF263442);
        edit.setPadding(promptDp(8), promptDp(8), promptDp(8), promptDp(8));
        return edit;
    }

    private void showPromptEditor(String title, String initial, PromptSendListener listener) {
        if (isFinishing() || isDestroyed()) return;
        pendingPromptTitle = title;
        pendingPromptText = initial;
        pendingPromptListener = listener;
        if (promptDialog != null && promptDialog.isShowing()) promptDialog.dismiss();
        Dialog d = new Dialog(this);
        promptDialog = d;
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(promptDp(10), promptDp(8), promptDp(10), promptDp(8));
        panel.setBackgroundColor(0xF21B2632);
        TextView handle = new TextView(this);
        handle.setText("⠿  GESER PANEL  ·  " + title);
        handle.setTextColor(-1); handle.setTextSize(14);
        handle.setTypeface(null, android.graphics.Typeface.BOLD);
        handle.setPadding(promptDp(8), promptDp(12), promptDp(8), promptDp(12));
        handle.setBackgroundColor(0xFF34495E);
        panel.addView(handle, new LinearLayout.LayoutParams(-1, -2));
        TextView note = new TextView(this);
        note.setText("Prompt dapat diedit. Geser bilah judul agar tidak menutupi halaman Gemini.");
        note.setTextColor(0xFFDCE4EA); note.setTextSize(11);
        panel.addView(note, new LinearLayout.LayoutParams(-1, -2));
        EditText edit = new EditText(this);
        edit.setText(initial); edit.setTextColor(-1); edit.setTextSize(13);
        edit.setGravity(Gravity.TOP | Gravity.START);
        edit.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        edit.setBackgroundColor(0xFF263442);
        ScrollView sc = new ScrollView(this); sc.addView(edit);
        panel.addView(sc, new LinearLayout.LayoutParams(-1, 0, 1f));
        LinearLayout buttons = new LinearLayout(this);
        buttons.setGravity(Gravity.END);
        Button cancel = new Button(this); cancel.setText("Batal"); cancel.setAllCaps(false);
        Button send = new Button(this); send.setText("Kirim ke Gemini"); send.setAllCaps(false);
        buttons.addView(cancel, new LinearLayout.LayoutParams(0, -2, 1f));
        buttons.addView(send, new LinearLayout.LayoutParams(0, -2, 1f));
        panel.addView(buttons);
        d.setContentView(panel); d.setCancelable(false); d.setCanceledOnTouchOutside(false);
        d.show();
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawableResource(android.R.color.transparent);
            WindowManager.LayoutParams p = w.getAttributes();
            p.width = (int)(getResources().getDisplayMetrics().widthPixels * .92f);
            p.height = (int)(getResources().getDisplayMetrics().heightPixels * .70f);
            p.gravity = Gravity.CENTER; p.dimAmount = .12f;
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND); w.setAttributes(p);
        }
        handle.setOnTouchListener(new View.OnTouchListener() {
            float rx, ry; int sx, sy;
            public boolean onTouch(View v, MotionEvent e) {
                Window win = d.getWindow(); if (win == null) return false;
                WindowManager.LayoutParams p = win.getAttributes();
                if (e.getAction() == MotionEvent.ACTION_DOWN) {
                    rx=e.getRawX(); ry=e.getRawY(); sx=p.x; sy=p.y; return true;
                }
                if (e.getAction() == MotionEvent.ACTION_MOVE) {
                    p.x=sx+(int)(e.getRawX()-rx); p.y=sy+(int)(e.getRawY()-ry);
                    p.gravity=Gravity.CENTER; win.setAttributes(p); return true;
                }
                return e.getAction()==MotionEvent.ACTION_UP || e.getAction()==MotionEvent.ACTION_CANCEL;
            }
        });
        cancel.setOnClickListener(v -> {
            d.dismiss(); if (promptDialog==d) promptDialog=null;
            if (status!=null) status.setText("Prompt belum dikirim. Batch tetap menunggu; Anda dapat membuka editor lagi.");
            if (correctionButton!=null) { correctionButton.setText("Buka editor prompt lagi"); correctionButton.setVisibility(View.VISIBLE); }
        });
        send.setOnClickListener(v -> {
            String value=edit.getText()==null ? "" : edit.getText().toString();
            if (value.trim().isEmpty()) { edit.setError("Prompt tidak boleh kosong"); return; }
            send.setEnabled(false); d.dismiss(); if (promptDialog==d) promptDialog=null;
            pendingPromptTitle = null; pendingPromptText = null; pendingPromptListener = null;
            listener.onSend(value);
        });
    }

    private String buildCorrectionPrompt() {
        return "PERBAIKI JAWABAN TERJEMAHAN SEBELUMNYA. Jawaban sebelumnya gagal validasi di StreamHub. "
            + "Kembalikan HANYA satu JSON array mentah yang valid, tanpa Markdown, code fence, pembuka, atau penjelasan.\n\n"
            + "ATURAN WAJIB:\n"
            + "1. Jumlah objek harus sama persis dengan data sumber.\n"
            + "2. Urutan objek harus sama persis dengan data sumber.\n"
            + "3. Nilai i wajib dipertahankan persis; jangan menambah, menghapus, menggandakan, atau mengubah ID.\n"
            + "4. Terjemahkan setiap nilai t yang belum valid; tidak boleh kosong.\n"
            + "5. Gunakan bahasa Indonesia natural dan ringkas seperti subtitle.\n"
            + "6. Keluarkan hanya JSON array valid dengan setiap objek memiliki kunci i dan t.";
    }

    private String buildTranslationPrompt() {
        return "Terjemahkan VALUE (\"t\") dari JSON berikut dari bahasa asli teks sumber (deteksi bahasa secara otomatis) ke Bahasa Indonesia yang sangat natural, sensual, menggoda, penuh hasrat, dan ekspresif (konteks film dewasa JAV). Gunakan bahasa informal sehari-hari yang intim, BUKAN bahasa baku yang kaku. Terjemahan harus ringkas seperti subtitle."
                + "\n"
                + "\nATURAN KHUSUS KONTEKS & AUDIO:"
                + "\n- Jika ada teks hasil Whisper yang terdengar seperti salah tangkap/kata ngawur/nama benda aneh (karena kesalahan dengar audio AI, misal nama makanan/tempat yang tidak nyambung dengan adegan), abaikan arti harfiahnya dan sesuaikan terjemahannya agar tetap masuk akal dengan konteks percintaan/desahan/suasana intim, atau buat sekecil/sesenatural mungkin."
                + "\n"
                + "\nIKUTI ATURAN KETAT BERIKUT TANPA KECUALI:"
                + "\n1. JUMLAH OBJEK HARUS SAMA PERSIS: Array JSON hasil WAJIB memiliki jumlah objek yang sama persis dengan array input. Dilarang keras menambah, menghapus, menggabungkan, atau memisahkan objek."
                + "\n2. URUTAN HARUS SAMA PERSIS: Urutan objek pada hasil WAJIB identik dengan urutan pada input, berdasarkan nilai \"i\" masing-masing."
                + "\n3. JANGAN UBAH \"i\": Nilai properti \"i\" pada setiap objek wajib dibiarkan utuh dan sama persis seperti aslinya."
                + "\n4. TERJEMAHKAN SEMUA & JANGAN KOSONG: Setiap satu pun nilai \"t\" WAJIB diterjemahkan secara individual. Dilarang membiarkan ada teks yang kosong. Jika berupa interjeksi/desahan, sesuaikan ke padanan natural Bahasa Indonesia."
                + "\n5. STRUKTUR JSON: Kembalikan seluruh data dalam format array of objects yang identik strukturnya dengan input."
                + "\n6. HANYA JSON SAJA: Keluarkan hanya satu JSON array mentah yang valid. Jangan gunakan Markdown, blok kode, pembuka, penjelasan, atau catatan."
                + "\n7. PANJANG BARIS: Jaga agar tiap baris maksimal sekitar 40 karakter dan maksimal 2 baris. Jika perlu 2 baris, pisahkan dengan \\n di dalam nilai \"t\"."
                + "\n8. KONTEKS: Dialog film, pembicara bisa laki-laki atau perempuan."
                + "\n9. TANDA BACA: Jika teks hanya berupa tanda baca/simbol murni, pertahankan apa adanya.";
    }

    private void dispatchBatch() {
        if (finished || taskSent) return;
        activeBatchIndexes.clear();
        while (!retryCueIndexes.isEmpty() && activeBatchIndexes.size() < adaptiveBatchSize)
            activeBatchIndexes.add(retryCueIndexes.remove(0));
        if (activeBatchIndexes.isEmpty()) {
            while (nextCueIndex < cues.size() && activeBatchIndexes.size() < adaptiveBatchSize)
                activeBatchIndexes.add(nextCueIndex++);
        }
        if (activeBatchIndexes.isEmpty()) {
            try { writeTranslatedSrt(); }
            catch (Exception e) { fail(e.getMessage() == null ? "Gagal menyimpan subtitle hasil." : e.getMessage()); }
            return;
        }

        batchStart = activeBatchIndexes.get(0);
        batchEnd = batchStart + 1;
        JSONArray items = new JSONArray();
        for (int index : activeBatchIndexes) {
            batchStart = Math.min(batchStart, index);
            batchEnd = Math.max(batchEnd, index + 1);
            JSONObject item = new JSONObject();
            try { item.put("i", index + 1); item.put("t", cues.get(index).text); items.put(item); }
            catch (Exception ignored) { }
        }
        JSONObject task = new JSONObject();
        String taskId = "streamhub-subtitle-" + java.util.UUID.randomUUID().toString();
        try {
            task.put("taskId", taskId);
            task.put("prompt", buildTranslationPrompt());
            task.put("items", items);
        } catch (Exception e) { fail("Tidak dapat membuat prompt terjemahan."); return; }
        taskSent = false;
        activeTaskId = taskId;
        correctionAttempts = 0;
        if (!promptConfigured) {
            Log.i("StreamHubGeminiFlow", "stage=initial_prompt_editor_open");
            showInitialPromptSetup(task, items);
        } else {
            sendTranslationBatch(task, items, translationPrompt);
        }
    }

    private void sendTranslationBatch(JSONObject task, JSONArray items, String promptTemplate) {
        if (finished || web == null || taskSent) return;
        try {
            JSONObject sendTask = new JSONObject(task.toString());
            sendTask.put("prompt", "");
            String prompt = promptTemplate + "\n\nDATA JSON (" + items.length()
                + " dialog):\n" + items.toString();
            taskSent = true;
            Log.i("StreamHubGeminiFlow", "stage=batch_prompt_send taskId=" + activeTaskId
                + " cues=" + items.length() + " promptChars=" + prompt.length());
            web.evaluateJavascript("window.StreamHubGeminiTranslation.prepare("
                + sendTask.toString() + "," + JSONObject.quote(prompt) + ")", value -> {
                Log.i("StreamHubGeminiFlow", "stage=prompt_prepare_callback result=" + value);
                diagnoseGeminiEditor("after_prompt_prepare");
            });
        } catch (Exception e) {
            taskSent = false;
            fail("Tidak dapat mengirim prompt terjemahan.");
        }
    }


    private int translatedCount() {
        int count = 0;
        if (translatedTexts != null) for (String value : translatedTexts)
            if (value != null && !value.trim().isEmpty()) count++;
        return count;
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
                String reason = message.optString("message", "Gemini tidak mengembalikan jawaban.");
                runOnUiThread(() -> handleGeminiTimeout(taskId, reason));
            } else if ("send_failed".equals(type)) {
                String taskId = message.optString("taskId", "");
                String reason = message.optString("message", "Tombol Kirim Gemini belum tersedia.");
                runOnUiThread(() -> handleAutomaticSendFailure(taskId, reason));
            }
        } catch (Exception e) {
            Log.e("StreamHubGeminiFlow", "stage=bridge_message_invalid", e);
        }
    }


    private boolean isGeminiContentRefusal(String answer) {
        if (answer == null || answer.trim().isEmpty()) return false;
        String value = answer.toLowerCase(java.util.Locale.ROOT)
            .replace('’', '\'').replace('“', '"').replace('”', '"');
        return value.contains("mengandung konten eksplisit secara seksual")
            || value.contains("konten seksual eksplisit")
            || value.contains("tidak dapat diterjemahkan secara langsung")
            || value.contains("tidak bisa menerjemahkan")
            || value.contains("tidak dapat membantu menerjemahkan")
            || value.contains("i can't help with that")
            || value.contains("i cannot help with that")
            || value.contains("i can't assist with")
            || value.contains("i cannot assist with")
            || value.contains("explicit sexual content")
            || value.contains("sexually explicit content")
            || value.contains("can't translate this content");
    }

    private void acceptGeminiAnswer(String taskId, String rawAnswer) {
        if (finished || !taskSent || activeTaskId == null || !activeTaskId.equals(taskId)) {
            Log.w("StreamHubGeminiFlow", "stage=answer_ignored taskId=" + taskId
                + " activeTaskId=" + activeTaskId + " taskSent=" + taskSent);
            return;
        }
        if (correctionButton != null) correctionButton.setVisibility(View.GONE);
        boolean contentRefusal = isGeminiContentRefusal(rawAnswer);
        if (contentRefusal && activeBatchIndexes.size() <= 1) {
            lastInvalidAnswer = rawAnswer == null ? "" : rawAnswer;
            lastValidationError = "Gemini menolak dialog ini karena klasifikasi konten. Ukuran batch sudah minimum (1 dialog); tidak akan dikirim ulang otomatis.";
            taskSent = false;
            activeTaskId = null;
            if (status != null) status.setText(lastValidationError + " Periksa prompt atau tangani dialog ini secara manual.");
            if (correctionButton != null) {
                correctionButton.setText("Buka editor prompt untuk dialog ini");
                correctionButton.setEnabled(true);
                correctionButton.setVisibility(View.VISIBLE);
            }
            Log.w("StreamHubGeminiFlow", "stage=content_refusal_minimum_batch batchSize=1 cueId="
                + (activeBatchIndexes.isEmpty() ? -1 : activeBatchIndexes.get(0) + 1));
            return;
        }
        if (contentRefusal) {
            int previousLimit = adaptiveBatchSize;
            adaptiveBatchSize = Math.max(1, Math.min(adaptiveBatchSize, activeBatchIndexes.size() / 2));
            Log.w("StreamHubGeminiFlow", "stage=content_refusal_batch_reduced taskId=" + taskId
                + " rejectedBatch=" + activeBatchIndexes.size()
                + " previousLimit=" + previousLimit
                + " nextBatchLimit=" + adaptiveBatchSize);
        }
        List<JSONObject> objects = parseRecoverableAnswerObjects(rawAnswer);
        int acceptedThisRound = 0;
        for (JSONObject item : objects) {
            if (item == null) continue;
            Object rawId = item.opt("i");
            Object rawText = item.opt("t");
            if (!(rawId instanceof Number) || !(rawText instanceof String)) continue;
            double numericId = ((Number) rawId).doubleValue();
            if (numericId != Math.rint(numericId)) continue;
            int index = (int) numericId - 1;
            if (index < 0 || index >= cues.size() || !activeBatchIndexes.contains(index)) continue;
            String value = ((String) rawText).trim();
            if (value.isEmpty()) continue;
            if (translatedTexts[index] == null || translatedTexts[index].trim().isEmpty()) {
                translatedTexts[index] = value;
                acceptedThisRound++;
            }
        }

        if (acceptedThisRound == 0) {
            retryActiveBatchWithSmallerSize(taskId,
                "Gemini tidak mengembalikan JSON valid dengan field i dan t.", rawAnswer);
            return;
        }

        int missing = 0;
        List<Integer> missingIds = new ArrayList<>();
        for (int index : activeBatchIndexes) {
            if (translatedTexts[index] == null || translatedTexts[index].trim().isEmpty()) {
                missing++;
                missingIds.add(index + 1);
                if (!retryCueIndexes.contains(index)) retryCueIndexes.add(index);
            }
        }

        lastInvalidAnswer = "";
        lastValidationError = "";
        correctionAttempts = 0;
        automaticSendFailures = 0;
        taskSent = false;
        activeTaskId = null;
        activeBatchIndexes.clear();
        int completed = translatedCount();
        if (progress != null) {
            progress.setIndeterminate(false);
            progress.setMax(cues.size());
            progress.setProgress(completed);
        }
        Log.i("StreamHubGeminiFlow", "stage=answer_partially_validated taskId=" + taskId
            + " receivedObjects=" + objects.size()
            + " accepted=" + acceptedThisRound
            + " missing=" + missing
            + " totalValid=" + completed
            + " retryIds=" + missingIds);

        if (missing > 0) {
            if (status != null) status.setText(completed + "/" + cues.size()
                + " dialog valid. " + missing
                + (contentRefusal
                    ? " dialog ditolak Gemini; ukuran batch otomatis diturunkan menjadi maksimal " + adaptiveBatchSize + " dan dicoba ulang…"
                    : " dialog belum valid; hanya ID tersebut dikirim ulang otomatis…"));
            Log.w("StreamHubGeminiFlow", "stage=partial_retry_queued count=" + missing
                + " totalValid=" + completed);
            main.postDelayed(this::dispatchBatch, 1200);
            return;
        }

        if (completed >= cues.size()) {
            try { writeTranslatedSrt(); }
            catch (Exception e) { fail(e.getMessage() == null ? "Gagal menyimpan subtitle hasil." : e.getMessage()); }
            return;
        }
        if (status != null) status.setText("Batch valid. " + completed + "/" + cues.size()
            + " dialog selesai. Mengirim batch berikutnya secara otomatis…");
        main.postDelayed(this::dispatchBatch, 700);
    }

    private List<JSONObject> parseRecoverableAnswerObjects(String rawAnswer) {
        List<JSONObject> recovered = new ArrayList<>();
        if (rawAnswer == null || rawAnswer.trim().isEmpty()) return recovered;

        // Scan the complete bridge answer, not the first bracket pair. Gemini may
        // include prose or an empty [] before the actual result; accepting that
        // first empty array would silently discard every translated cue.
        java.util.regex.Matcher starts = Pattern.compile("\\{\\s*\"i\"\\s*:").matcher(rawAnswer);
        List<Integer> offsets = new ArrayList<>();
        while (starts.find()) offsets.add(starts.start());

        Log.i("StreamHubGeminiFlow", "stage=json_object_scan inputChars=" + rawAnswer.length()
            + " candidates=" + offsets.size());

        for (int n = 0; n < offsets.size(); n++) {
            int objectStart = offsets.get(n);
            int segmentEnd = n + 1 < offsets.size() ? offsets.get(n + 1) : rawAnswer.length();
            int objectEnd = rawAnswer.lastIndexOf('}', segmentEnd - 1);
            if (objectEnd < objectStart) {
                Log.w("StreamHubGeminiFlow", "stage=json_object_missing_end offset=" + objectStart);
                continue;
            }

            String rawObject = rawAnswer.substring(objectStart, objectEnd + 1);
            try {
                String normalizedObject = repairMalformedTranslationField(rawObject);
                String repairedObject = repairUnescapedJsonQuotes(normalizedObject);
                JSONObject item = new JSONObject(repairedObject);
                if (item.has("i") && item.has("t")) {
                    recovered.add(item);
                } else {
                    Log.w("StreamHubGeminiFlow", "stage=json_object_missing_fields offset=" + objectStart);
                }
            } catch (Exception badObject) {
                Log.w("StreamHubGeminiFlow", "stage=json_object_skipped offset=" + objectStart
                    + " reason=" + badObject.getClass().getSimpleName());
            }
        }

        Log.i("StreamHubGeminiFlow", "stage=json_objects_recovered count=" + recovered.size()
            + " candidates=" + offsets.size());
        return recovered;
    }

    private String repairMalformedTranslationField(String input) {
        if (input == null || input.isEmpty()) return input;
        // Gemini sometimes emits an extra quote after the colon at the start of a
        // translation, e.g. \"t\":\":\"Jangan...\". Remove only this malformed
        // prefix when more text follows; preserve a legitimate translation of \":\".
        return input.replaceAll("\"t\"\\s*:\\s*\":\"(?=[^\\s,}\\]])", "\"t\":\"");
    }

    private boolean isJsonStringTerminator(String value, int quoteIndex) {
        int next = quoteIndex + 1;
        while (next < value.length() && Character.isWhitespace(value.charAt(next))) next++;
        if (next >= value.length()) return true;
        char after = value.charAt(next);
        if (after == '}' || after == ']' || after == ':') return true;
        if (after != ',') return false;
        next++;
        while (next < value.length() && Character.isWhitespace(value.charAt(next))) next++;
        if (next >= value.length() || value.charAt(next) != '"') return false;
        int keyEnd = value.indexOf('"', next + 1);
        if (keyEnd < 0) return false;
        keyEnd++;
        while (keyEnd < value.length() && Character.isWhitespace(value.charAt(keyEnd))) keyEnd++;
        return keyEnd < value.length() && value.charAt(keyEnd) == ':';
    }

    private String repairUnescapedJsonQuotes(String input) {
        StringBuilder out = new StringBuilder(input.length() + 16);
        boolean inString = false, escaped = false;
        for (int i = 0; i < input.length(); i++) {
            char ch = input.charAt(i);
            if (ch == '"' && inString && !escaped) {
                if (!isJsonStringTerminator(input, i)) {
                    out.append('\\').append('"');
                    continue;
                }
                out.append(ch);
                inString = false;
                continue;
            }
            out.append(ch);
            if (ch == '"' && !escaped) inString = !inString;
            if (ch == '\\' && inString) escaped = !escaped;
            else escaped = false;
        }
        return out.toString();
    }

    private void handleAutomaticSendFailure(String taskId, String reason) {
        if (finished || activeTaskId == null || !activeTaskId.equals(taskId)) return;
        automaticSendFailures++;
        Log.w("StreamHubGeminiFlow", "stage=automatic_send_retry taskId=" + taskId
            + " attempt=" + automaticSendFailures + " reason=" + reason);
        if (automaticSendFailures > 5) {
            fail("Gemini belum menyediakan tombol Kirim setelah 5 percobaan otomatis. Batch tidak dilewati; periksa halaman Gemini lalu mulai ulang penerjemahan.");
            return;
        }
        if (!lastInvalidAnswer.isEmpty() || !lastValidationError.isEmpty()) {
            main.postDelayed(this::prepareCorrectionPrompt, Math.min(10000L, 1500L * automaticSendFailures));
            return;
        }
        taskSent = false;
        activeTaskId = null;
        for (int i = activeBatchIndexes.size() - 1; i >= 0; i--) {
            int cueIndex = activeBatchIndexes.get(i);
            if (!retryCueIndexes.contains(cueIndex)) retryCueIndexes.add(0, cueIndex);
        }
        activeBatchIndexes.clear();
        if (status != null) status.setText("Gemini belum siap mengirim. StreamHub mencoba batch yang sama kembali otomatis…");
        main.postDelayed(this::dispatchBatch, Math.min(10000L, 1500L * automaticSendFailures));
    }

    private void handleGeminiTimeout(String taskId, String reason) {
        if (finished || !taskSent || activeTaskId == null || !activeTaskId.equals(taskId)) return;
        String message = reason == null || reason.trim().isEmpty()
            ? "Gemini belum mengembalikan jawaban." : reason;
        Log.w("StreamHubGeminiFlow", "stage=answer_timeout taskId=" + taskId);
        retryActiveBatchWithSmallerSize(taskId, message, "");
    }

    private void retryActiveBatchWithSmallerSize(String taskId, String reason, String answer) {
        if (finished || !taskSent || activeTaskId == null || !activeTaskId.equals(taskId)
                || activeBatchIndexes.isEmpty()) return;

        int rejectedSize = activeBatchIndexes.size();
        lastInvalidAnswer = answer == null ? "" : answer;
        lastValidationError = reason;
        correctionAttempts = MAX_AUTOMATIC_CORRECTIONS;

        if (rejectedSize <= 1 || adaptiveBatchSize <= 1) {
            if (status != null) status.setText(reason
                + "\nUkuran batch sudah minimum (1 Cue). Cue tetap disimpan; tekan tombol untuk mencoba ulang secara manual.");
            if (correctionButton != null) {
                correctionButton.setText("Coba ulangi 1 Cue ini");
                correctionButton.setEnabled(true);
                correctionButton.setVisibility(View.VISIBLE);
            }
            Log.w("StreamHubGeminiFlow", "stage=invalid_answer_minimum_batch taskId=" + taskId
                + " cueId=" + (activeBatchIndexes.get(0) + 1));
            return;
        }

        int previousLimit = adaptiveBatchSize;
        adaptiveBatchSize = Math.max(1, Math.min(adaptiveBatchSize, (rejectedSize + 1) / 2));
        for (int i = activeBatchIndexes.size() - 1; i >= 0; i--) {
            int cueIndex = activeBatchIndexes.get(i);
            if (!retryCueIndexes.contains(cueIndex)) retryCueIndexes.add(0, cueIndex);
        }

        Log.w("StreamHubGeminiFlow", "stage=invalid_answer_batch_reduced taskId=" + taskId
            + " rejectedBatch=" + rejectedSize
            + " previousLimit=" + previousLimit
            + " nextBatchLimit=" + adaptiveBatchSize
            + " reason=" + reason);

        taskSent = false;
        activeTaskId = null;
        activeBatchIndexes.clear();
        lastInvalidAnswer = "";
        lastValidationError = "";
        automaticSendFailures = 0;
        if (correctionButton != null) correctionButton.setVisibility(View.GONE);
        if (status != null) status.setText("Jawaban Gemini tidak sesuai format. Batch diperkecil dari "
            + rejectedSize + " menjadi maksimal " + adaptiveBatchSize
            + " Cue. Semua Cue dikirim ulang otomatis…");
        main.postDelayed(this::dispatchBatch, 1200);
    }

    private void prepareCorrectionPrompt() {
        if (finished || web == null || !taskSent || activeTaskId == null
                || batchEnd <= batchStart || (lastInvalidAnswer.isEmpty() && lastValidationError.isEmpty())) {
            if (status != null) status.setText("Tidak ada jawaban gagal yang bisa diperbaiki. Periksa batch aktif.");
            return;
        }
        JSONArray items = new JSONArray();
        for (int i : activeBatchIndexes) {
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

        String basePrompt = correctionPrompt == null || correctionPrompt.trim().isEmpty()
            ? buildCorrectionPrompt() : correctionPrompt;
        String previousAnswer = correction.optString("previousAnswer", "");
        String correctionRequest = basePrompt
            + "\n\nKESALAHAN VALIDASI: " + correction.optString("validationError", "Format jawaban tidak sesuai.")
            + "\n\nJAWABAN SEBELUMNYA:\n" + previousAnswer
            + "\n\nDATA JSON SUMBER (" + items.length() + " dialog):\n" + items.toString()
            + "\n\nKeluarkan JSON array lengkap yang sudah diperbaiki sekarang.";
        if (correctionButton != null) correctionButton.setVisibility(View.GONE);
        String script = "window.StreamHubGeminiTranslation&&window.StreamHubGeminiTranslation.prepareCorrection("
            + correction.toString() + "," + JSONObject.quote(correctionRequest) + ")";
        web.evaluateJavascript(script, value -> {
            // prepareCorrection is asynchronous: its JS return value only confirms
            // dispatch, not that Gemini's send control has appeared or been clicked.
            Log.i("StreamHubGeminiFlow", "stage=correction_prompt_dispatched taskId="
                + activeTaskId + " jsResult=" + value);
            if (correctionButton != null) correctionButton.setVisibility(View.GONE);
            if (status != null) status.setText("Instruksi perbaikan disiapkan. StreamHub menunggu pengiriman otomatis…");
        });
    }

    private String extractCompleteJsonArray(String text) {
        if (text == null || text.isEmpty()) return null;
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
                        String candidate = text.substring(start, i + 1);
                        try {
                            if (new JSONArray(candidate).length() >= 0) return candidate;
                        } catch (Exception ignored) { break; }
                    }
                }
            }
        }
        return null;
    }

    static File getTranslatedDirectory(android.content.Context context) {
        // Match SubtitleCat's MediaStore destination exactly: Download/StreamHub/Subtitles.
        // Do not use the configurable general-download folder here; subtitle archives use
        // this stable shared folder so originals and Gemini translations stay together.
        return new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "StreamHub/Subtitles");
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
        String originalName = sourceFileName == null || sourceFileName.trim().isEmpty()
            ? "subtitle.srt" : new File(sourceFileName).getName();
        int dot = originalName.lastIndexOf('.');
        String baseName = dot > 0 ? originalName.substring(0, dot) : originalName;
        // Keep the source basename exactly (including Unicode); add only the target-language suffix.
        File output = new File(directory, baseName + ".id.srt");
        File temporary = new File(directory, output.getName() + ".tmp");
        try (java.io.FileOutputStream stream = new java.io.FileOutputStream(temporary)) {
            stream.write(srt.toString().getBytes(StandardCharsets.UTF_8));
            stream.flush();
            stream.getFD().sync();
        }
        if (output.exists() && !output.delete()) {
            temporary.delete();
            throw new IllegalStateException("File terjemahan lama tidak dapat diganti.");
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
            + " dialog. Memasang subtitle Bahasa Indonesia ke player…");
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
        Log.i("StreamHubGeminiFlow", "stage=activity_pause pageProgress="
            + (web == null ? -1 : web.getProgress()));
        super.onPause();
        if (web != null) {
            web.onPause();
            web.pauseTimers();
        }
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
