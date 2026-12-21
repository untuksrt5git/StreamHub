package me.champdev.weblock;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.util.Log;
import android.graphics.Bitmap;
import android.net.Uri;
import android.text.InputType;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.ConsoleMessage;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.WebResourceRequest;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Uses the user's Gemini Chat session in a dedicated WebView; no API key or scripted sign-in. */
public final class GeminiSubtitleActivity extends Activity {
    static final String EXTRA_INPUT = "subtitle_input_path";
    static final String EXTRA_OUTPUT = "subtitle_output_path";
    private static final int MAX_BYTES = 30 * 1024 * 1024;
    private static final int BATCH_SIZE = 24;
    private static final long ANSWER_TIMEOUT_MS = 150000L;
    private static final String DEFAULT_PROMPT =
        "Terjemahkan VALUE (\"t\") dari JSON berikut dari {BAHASA_ASLI_SUBTITLE} ke Bahasa Indonesia yang sangat natural, sensual, menggoda, penuh hasrat, dan ekspresif (konteks film dewasa JAV). Gunakan bahasa informal sehari-hari yang intim, BUKAN bahasa baku yang kaku. Terjemahan harus ringkas seperti subtitle.\n" +
        "\n" +
        "ATURAN KHUSUS KONTEKS & AUDIO:\n" +
        "- Jika ada teks hasil Whisper yang terdengar seperti salah tangkap/kata ngawur/nama benda aneh (karena kesalahan dengar audio AI, misal nama makanan/tempat yang tidak nyambung dengan adegan), abaikan arti harfiahnya dan sesuaikan terjemahannya agar tetap masuk akal dengan konteks percintaan/desahan/suasana intim, atau buat sekecil/sesenatural mungkin.\n" +
        "\n" +
        "IKUTI ATURAN KETAT BERIKUT TANPA KECUALI:\n" +
        "1. JUMLAH OBJEK HARUS SAMA PERSIS: Array JSON hasil WAJIB memiliki jumlah objek yang sama persis dengan array input. Dilarang keras menambah, menghapus, menggabungkan, atau memisahkan objek.\n" +
        "2. URUTAN HARUS SAMA PERSIS: Urutan objek pada hasil WAJIB identik dengan urutan pada input, berdasarkan nilai \"i\" masing-masing.\n" +
        "3. JANGAN UBAH \"i\": Nilai properti \"i\" pada setiap objek wajib dibiarkan utuh dan sama persis seperti aslinya.\n" +
        "4. TERJEMAHKAN SEMUA & JANGAN KOSONG: Setiap satu pun nilai \"t\" WAJIB diterjemahkan secara individual. Dilarang membiarkan ada teks yang kosong. Jika berupa interjeksi/desahan, sesuaikan ke padanan natural Bahasa Indonesia.\n" +
        "5. STRUKTUR JSON: Kembalikan seluruh data dalam format array of objects yang identik strukturnya dengan input, dibungkus dalam satu blok kode \u0060\u0060\u0060javascript.\n" +
        "6. HANYA JSON SAJA: Di dalam blok kode, berikan hanya array JSON hasil akhir. Dilarang menyisipkan teks lain, penjelasan, atau catatan.\n" +
        "7. PANJANG BARIS: Jaga agar tiap baris maksimal sekitar 40 karakter dan maksimal 2 baris. Jika perlu 2 baris, pisahkan dengan \\n di dalam nilai \"t\".\n" +
        "8. KONTEKS: Dialog film, pembicara bisa laki-laki atau perempuan.\n" +
        "9. TANDA BACA: Jika teks hanya berupa tanda baca/simbol murni, pertahankan apa adanya.";

    private WebView web;
    private LinearLayout popupPanel;
    private WebView authPopup;
    private boolean popupOnSignIn;
    private EditText promptEditor;
    private TextView status;
    private ProgressBar progress;
    private Button startButton;
    private final List<Cue> cues = new ArrayList<>();
    private final List<String> translated = new ArrayList<>();
    private int batchAt;
    private boolean started, waiting, finished, pageCommitted;
    private final Handler geminiWatchHandler = new Handler(Looper.getMainLooper());
    private final Runnable geminiWatchRunnable = new Runnable() {
        @Override public void run() { pollGeminiPage(); }
    };
    private int geminiWatchTicks;
    private int geminiWatchHeartbeatTicks;
    private boolean geminiWatchActive;
    private int invalidAttempts;
    private File inputFile;

    private static final class Cue {
        final String time;
        final String text;
        Cue(String time, String text) { this.time = time; this.text = text; }
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(Color.BLACK);
        getWindow().setNavigationBarColor(Color.BLACK);
        inputFile = new File(getIntent().getStringExtra(EXTRA_INPUT) == null ? "" : getIntent().getStringExtra(EXTRA_INPUT));
        try {
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                android.content.pm.PackageInfo provider = WebView.getCurrentWebViewPackage();
                Log.i("StreamHubGeminiFlow", "stage=webview_provider package=" + (provider == null ? "unknown" : safeLogToken(provider.packageName)) + " version=" + (provider == null ? "unknown" : safeLogToken(provider.versionName)));
            } else logGeminiFlow("webview_provider", -1);
        } catch (Exception ignored) { logGeminiFlow("webview_provider", -1); }
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(12), dp(8), dp(12), dp(8));
        root.setBackgroundColor(Color.rgb(18, 20, 25));

        TextView heading = new TextView(this);
        heading.setText("Terjemahkan subtitle dengan Gemini");
        heading.setTextColor(Color.WHITE);
        heading.setTextSize(18);
        root.addView(heading, new LinearLayout.LayoutParams(-1, -2));

        Button manualWebViewButton = new Button(this);
        manualWebViewButton.setText("Uji WebView Gemini manual (Webmini)");
        manualWebViewButton.setOnClickListener(v ->
            startActivity(new android.content.Intent(this, GeminiWebViewTestActivity.class)));
        root.addView(manualWebViewButton, new LinearLayout.LayoutParams(-1, -2));

        promptEditor = new EditText(this);
        promptEditor.setText(DEFAULT_PROMPT);
        promptEditor.setTextColor(Color.WHITE);
        promptEditor.setHintTextColor(0xffaaaaaa);
        promptEditor.setHint("Prompt terjemahan (bisa diedit)");
        promptEditor.setTextSize(14);
        promptEditor.setMinLines(3);
        promptEditor.setMaxLines(6);
        promptEditor.setGravity(android.view.Gravity.TOP);
        promptEditor.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        root.addView(promptEditor, new LinearLayout.LayoutParams(-1, dp(126)));

        LinearLayout actions = new LinearLayout(this);
        actions.setGravity(android.view.Gravity.CENTER_VERTICAL);
        startButton = new Button(this);
        startButton.setText("Mulai terjemahkan otomatis");
        actions.addView(startButton, new LinearLayout.LayoutParams(0, -2, 1));
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        progress.setVisibility(View.GONE);
        actions.addView(progress, new LinearLayout.LayoutParams(dp(90), dp(5)));
        root.addView(actions);

        status = new TextView(this);
        status.setTextColor(0xffdddddd);
        status.setTextSize(13);
        status.setText("Periksa prompt, lalu mulai. Gemini akan dibuka di bawah.");
        root.addView(status, new LinearLayout.LayoutParams(-1, -2));

        web = new WebView(this);
        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setSupportMultipleWindows(true);
        settings.setJavaScriptCanOpenWindowsAutomatically(true);
        settings.setMediaPlaybackRequiresUserGesture(true);
        // Match Webmini's Gemini-compatible cookie policy.
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);
        // Match Webmini's tested Gemini guest-chat User-Agent exactly.
        // Merely removing "; wv" from this device's WebView UA did not match
        // Webmini's browser identity and did not prevent the send-time sign-in wall.
        settings.setUserAgentString(
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
        );
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        web.addJavascriptInterface(new GeminiBridge(), "StreamHubGemini");
        web.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture, Message resultMsg) {
                return createAuthPopup(resultMsg);
            }
            @Override public void onProgressChanged(WebView view, int newProgress) {
                // Resource loading can remain below 100% indefinitely; it is not chat readiness.
                // Stop replacing automation status once the main document is visible.
                if (started && !finished && !pageCommitted && newProgress < 100)
                    setStatus("Memuat halaman Gemini… " + newProgress + "%");
            }
            @Override public boolean onConsoleMessage(ConsoleMessage message) {
                if (message != null && message.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                    Log.w("StreamHubGeminiNet", "console error source=" + safeDiagnosticUrl(message.sourceId())
                        + " line=" + message.lineNumber() + " message=" + redactDiagnosticText(message.message()));
                }
                return true;
            }
        });
        web.setWebViewClient(new WebViewClient() {
            @Override public void onReceivedHttpError(WebView view, WebResourceRequest request, android.webkit.WebResourceResponse response) {
                if (request != null && response != null) {
                    java.util.Map<String, String> headers = request.getRequestHeaders();
                    String origin = headerOrigin(headers, "Origin");
                    String referer = headerOrigin(headers, "Referer");
                    boolean cookie = hasHeader(headers, "Cookie");
                    boolean authorization = hasHeader(headers, "Authorization");
                    Log.w("StreamHubGeminiNet", "http_error status=" + response.getStatusCode()
                        + " reason=" + safeLogToken(response.getReasonPhrase())
                        + " method=" + request.getMethod()
                        + " mainFrame=" + request.isForMainFrame()
                        + " url=" + safeDiagnosticUrl(request.getUrl().toString())
                        + " origin=" + origin + " referer=" + referer
                        + " cookiePresent=" + cookie + " authorizationPresent=" + authorization
                        + " mime=" + safeLogToken(response.getMimeType()));
                }
                super.onReceivedHttpError(view, request, response);
            }
            @Override public void onReceivedError(WebView view, WebResourceRequest request, android.webkit.WebResourceError error) {
                if (request != null && error != null) {
                    Log.w("StreamHubGeminiNet", "network_error code=" + error.getErrorCode()
                        + " description=" + redactDiagnosticText(error.getDescription().toString())
                        + " method=" + request.getMethod()
                        + " mainFrame=" + request.isForMainFrame()
                        + " url=" + safeDiagnosticUrl(request.getUrl().toString()));
                }
                super.onReceivedError(view, request, error);
            }
            @Override public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                super.onPageStarted(view, url, favicon);
                pageCommitted = false;
                stopGeminiWatch();
                logGeminiFlow("page_started", -1);
                if (isGoogleAccountsUrl(url)) {
                    if (started && !finished) setStatus("Google Sign in terbuka. Selesaikan prosesnya di WebView ini…");
                } else if (started && !finished) setStatus("Membuka halaman Chat Gemini…");
            }
            @Override public void onPageCommitVisible(WebView view, String url) {
                super.onPageCommitVisible(view, url);
                pageCommitted = true;
                if (url != null && url.startsWith("https://gemini.google.com/") && started && !finished) {
                    view.evaluateJavascript(AUTOMATION_JS, result -> Log.i("StreamHubGeminiFlow", "stage=automation_injected source=page_loaded result=" + safeLogToken(result)));
                    logGeminiFlow("page_loaded", -1);
                    startGeminiWatch();
                    setStatus("Chat Gemini siap dimuat. Mencari kolom pesan…");
                }
            }
            @Override public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                pageCommitted = true;
                if (url == null || !(isGeminiUrl(url) || isAllowedGeminiAuthUrl(url))) {
                    fail("Navigasi di luar Gemini dan alur autentikasi Google dihentikan demi keamanan.");
                    return;
                }
                if (isGoogleAccountsUrl(url) || url.contains("accounts.youtube.com")) {
                    if (started && !finished) setStatus("Selesaikan Google Sign in. Setelah kembali ke Gemini, penerjemahan akan dilanjutkan.");
                    return;
                }
                if (isGeminiUrl(url)) {
                    view.evaluateJavascript(AUTOMATION_JS, null);
                    logGeminiFlow("page_loaded", -1);
                    startGeminiWatch();
                    setStatus("Gemini terbuka. Menunggu kolom chat siap…");
                }
            }
            @Override public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return url == null || !isAllowedGeminiAuthUrl(url);
            }
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return !isAllowedGeminiAuthUrl(request.getUrl().toString());
            }
        });
        root.addView(web, new LinearLayout.LayoutParams(-1, 0, 1));
        popupPanel = new LinearLayout(this);
        popupPanel.setOrientation(LinearLayout.VERTICAL);
        popupPanel.setVisibility(View.GONE);
        Button closePopup = new Button(this);
        closePopup.setText("Kembali ke Gemini");
        closePopup.setOnClickListener(v -> closeAuthPopup(true));
        popupPanel.addView(closePopup, new LinearLayout.LayoutParams(-1, -2));
        root.addView(popupPanel, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);

        startButton.setOnClickListener(v -> begin());
        try {
            if (!inputFile.isFile() || inputFile.length() <= 0 || inputFile.length() > MAX_BYTES)
                throw new IllegalArgumentException("File subtitle tidak ditemukan atau melebihi 30 MB.");
            String ext = inputFile.getName().toLowerCase(Locale.ROOT);
            if (!(ext.endsWith(".srt") || ext.endsWith(".vtt")))
                throw new IllegalArgumentException("Terjemahan otomatis saat ini menerima SRT dan VTT. ASS/SSA belum didukung.");
            String allowed = new File(getCacheDir(), "external-subs").getCanonicalPath() + File.separator;
            String allowedZ = new File(getCacheDir(), "zimubaba-subs").getCanonicalPath() + File.separator;
            String actual = inputFile.getCanonicalPath();
            if (!actual.startsWith(allowed) && !actual.startsWith(allowedZ))
                throw new IllegalArgumentException("Lokasi file subtitle tidak diizinkan.");
            parseSrt(inputFile);
            if (cues.isEmpty()) throw new IllegalArgumentException("Tidak ditemukan cue subtitle SRT/VTT yang valid.");
            translated.clear();
            for (int i = 0; i < cues.size(); i++) translated.add(null);
            progress.setMax(cues.size());
            progress.setProgress(0);
        } catch (Exception e) {
            fail(e.getMessage() == null ? "Subtitle tidak dapat dibaca." : e.getMessage());
            startButton.setEnabled(false);
        }
    }

    private void startGeminiWatch() {
        if (!started || finished || web == null || geminiWatchActive) return;
        geminiWatchActive = true;
        geminiWatchTicks = 0;
        geminiWatchHeartbeatTicks = 0;
        geminiWatchHandler.removeCallbacks(geminiWatchRunnable);
        geminiWatchHandler.post(geminiWatchRunnable);
    }

    private void stopGeminiWatch() {
        geminiWatchActive = false;
        geminiWatchHandler.removeCallbacks(geminiWatchRunnable);
    }

    private void pollGeminiPage() {
        if (!geminiWatchActive || !started || finished || web == null || !pageCommitted) return;
        web.evaluateJavascript("(function(){try{return window.__shGeminiProbe?window.__shGeminiProbe():({state:'boot'});}catch(e){return {state:'error',message:String(e)};}})()", value -> {
            if (!geminiWatchActive || finished || web == null) return;
            try {
                geminiWatchHeartbeatTicks++;
                if (geminiWatchHeartbeatTicks % 5 == 0) logGeminiFlow("watcher_tick", geminiWatchHeartbeatTicks);
                Object decoded = new org.json.JSONTokener(value == null ? "null" : value).nextValue();
                JSONObject state = decoded instanceof JSONObject ? (JSONObject) decoded
                    : new JSONObject(decoded == null ? "{}" : String.valueOf(decoded));
                String stage = state.optString("state", "boot");
                if ("ready".equals(stage)) {
                    geminiWatchTicks = 0;
                    if (!waiting) { logGeminiFlow("page_ready", -1); sendBatch(); }
                } else if ("answer".equals(stage)) {
                    String answer = state.optString("answer", "");
                    if (!answer.isEmpty()) acceptAnswer(answer);
                } else if ("auth".equals(stage)) {
                    fail("Gemini menampilkan permintaan autentikasi wajib saat mengirim atau memproses pesan. Selesaikan secara manual di halaman Gemini, lalu mulai ulang terjemahan.");
                } else if ("send_unconfirmed".equals(stage)) {
                    fail("Gemini belum mengonfirmasi pengiriman pesan. Batch tidak dikirim ulang otomatis.");
                } else if ("timeout".equals(stage)) {
                    fail("Waktu tunggu jawaban Gemini habis. Periksa halaman Gemini sebelum mencoba lagi.");
                } else if ("error".equals(stage)) {
                    fail("Pemeriksaan halaman Gemini gagal: " + state.optString("message", "kesalahan JavaScript tidak diketahui"));
                } else if ("waiting".equals(stage) || "boot".equals(stage)) {
                    geminiWatchTicks++;
                    if ("waiting".equals(stage) && geminiWatchTicks % 5 == 0) {
                        logGeminiFlow("editor_scan", state.optInt("editors", 0));
                        setStatus("Gemini terbuka; mencari kolom chat (" + geminiWatchTicks + " detik, elemen editor: " + state.optInt("editors", 0) + ")…");
                    }
                    if (geminiWatchTicks >= 60) fail("Skrip penerjemah atau kolom chat Gemini belum siap setelah 60 detik. Muat ulang halaman Gemini lalu mulai lagi.");
                } else if ("sending".equals(stage) || "receiving".equals(stage)) {
                    geminiWatchTicks = 0;
                }
            } catch (Exception e) {
                logGeminiFlow("watcher_error", geminiWatchTicks);
                Log.w("StreamHubGeminiFlow", "native_probe_error=" + safeLogToken(e.getMessage()));
            }
            if (geminiWatchActive && !finished) geminiWatchHandler.postDelayed(geminiWatchRunnable, 1000L);
        });
    }

    private int dp(float n) { return (int)(n * getResources().getDisplayMetrics().density + .5f); }

    private static void logGeminiFlow(String stage, int value) {
        if (!("webview_provider".equals(stage) || "page_started".equals(stage) || "page_loaded".equals(stage) || "page_ready".equals(stage) || "batch_prepared".equals(stage) || "editor_found".equals(stage) || "text_inserted".equals(stage) || "send_button_found".equals(stage) || "send_clicked".equals(stage) || "send_button_missing".equals(stage) || "send_confirmed".equals(stage) || "answer_received".equals(stage) || "auth_blocked".equals(stage) || "automation_error".equals(stage) || "automation_injected".equals(stage) || "watcher_started".equals(stage) || "watcher_tick".equals(stage) || "editor_scan".equals(stage) || "bridge_probe".equals(stage) || "watcher_duplicate".equals(stage) || "watcher_error".equals(stage) || "watcher_document".equals(stage))) return;
        Log.i("StreamHubGeminiFlow", "stage=" + stage + (value >= 0 ? " value=" + value : ""));
    }

    // Network diagnostics deliberately omit query strings, fragments, cookie values,
    // authorization values, and long opaque path segments.
    private static String safeDiagnosticUrl(String raw) {
        try {
            Uri u = Uri.parse(raw);
            String host = u.getHost() == null ? "unknown-host" : u.getHost();
            String path = u.getPath() == null ? "" : u.getPath();
            StringBuilder clean = new StringBuilder();
            for (String part : path.split("/")) {
                if (part.isEmpty()) continue;
                clean.append('/');
                clean.append(part.length() > 32 ? "[opaque]" : part.replaceAll("[^A-Za-z0-9._~-]", "_"));
            }
            return (u.getScheme() == null ? "" : u.getScheme() + "://") + host + clean;
        } catch (Exception e) { return "[invalid-url]"; }
    }

    private static String headerOrigin(java.util.Map<String, String> headers, String name) {
        if (headers == null) return "absent";
        for (java.util.Map.Entry<String, String> entry : headers.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(name)) {
                try {
                    Uri u = Uri.parse(entry.getValue());
                    return (u.getScheme() == null ? "" : u.getScheme() + "://") +
                        (u.getHost() == null ? "[invalid]" : u.getHost());
                } catch (Exception e) { return "[invalid]"; }
            }
        }
        return "absent";
    }

    private static boolean hasHeader(java.util.Map<String, String> headers, String name) {
        if (headers == null) return false;
        for (String key : headers.keySet()) if (key != null && key.equalsIgnoreCase(name)) return true;
        return false;
    }

    private static String safeLogToken(String value) {
        if (value == null) return "unknown";
        String clean = value.replaceAll("[^A-Za-z0-9 _.-]", "_");
        return clean.substring(0, Math.min(80, clean.length()));
    }

    private static String redactDiagnosticText(String value) {
        if (value == null) return "unknown";
        String clean = value.replaceAll("https?://[^\\s\\\"']+", "[url]")
            .replaceAll("(?i)(cookie|authorization|token|session)=?[^\\s,;]*", "$1=[redacted]");
        return clean.substring(0, Math.min(240, clean.length()));
    }


    private boolean createAuthPopup(Message resultMsg) {
        WebView.WebViewTransport transport = resultMsg.obj instanceof WebView.WebViewTransport
            ? (WebView.WebViewTransport) resultMsg.obj : null;
        if (transport == null) return false;
        if (authPopup != null) closeAuthPopup(false);
        WebView popup = new WebView(this);
        authPopup = popup;
        popupOnSignIn = false;
        WebSettings ps = popup.getSettings();
        ps.setJavaScriptEnabled(true);
        ps.setDomStorageEnabled(true);
        ps.setDatabaseEnabled(true);
        ps.setSupportMultipleWindows(true);
        ps.setJavaScriptCanOpenWindowsAutomatically(true);
        ps.setUserAgentString(web.getSettings().getUserAgentString());
        ps.setAllowFileAccess(false);
        ps.setAllowContentAccess(false);
        CookieManager.getInstance().setAcceptThirdPartyCookies(popup, true);
        popupPanel.addView(popup, new LinearLayout.LayoutParams(-1, 0, 1));
        web.setVisibility(View.GONE);
        popupPanel.setVisibility(View.VISIBLE);
        popup.setWebViewClient(new WebViewClient() {
            @Override public void onPageStarted(WebView view, String url, Bitmap favicon) {
                super.onPageStarted(view, url, favicon);
                if (isGoogleAccountsUrl(url)) popupOnSignIn = true;
            }
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return !isAllowedGeminiAuthUrl(request.getUrl().toString());
            }
            @SuppressWarnings("deprecation")
            @Override public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return !isAllowedGeminiAuthUrl(url);
            }
            @Override public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                CookieManager.getInstance().flush();
                if (isGeminiUrl(url) && popupOnSignIn) {
                    web.post(() -> {
                        CookieManager.getInstance().flush();
                        web.setVisibility(View.VISIBLE);
                        web.loadUrl("https://gemini.google.com/app",
                            java.util.Collections.singletonMap("X-Requested-With", ""));
                        closeAuthPopup(false);
                    });
                }
            }
        });
        popup.setWebChromeClient(new WebChromeClient() {
            @Override public void onCloseWindow(WebView window) { closeAuthPopup(true); }
        });
        transport.setWebView(popup);
        resultMsg.sendToTarget();
        return true;
    }

    private boolean isGoogleAccountsUrl(String url) {
        try {
            Uri u = Uri.parse(url);
            String h = u.getHost();
            return "https".equalsIgnoreCase(u.getScheme()) && h != null &&
                (h.equals("accounts.google.com") || isGoogleCountryAccountsHost(h));
        } catch (Exception e) { return false; }
    }

    private boolean isGoogleCountryAccountsHost(String host) {
        if (host == null || !host.startsWith("accounts.google.")) return false;
        String suffix = host.substring("accounts.google.".length());
        return java.util.Arrays.asList(("ad ae al am as at az ba be bf bg bi bj bs bt by ca cat cd cf cg ch ci cl cm cn co.ao co.bw co.ck co.cr co.id co.il co.in co.jp co.ke co.kr co.ls co.ma co.mz co.nz co.th co.tz co.ug co.uk co.uz co.ve co.vi co.za co.zm co.zw com.af com.ag com.ar com.au com.bd com.bh com.bn com.bo com.br com.bz com.co com.cu com.cy com.do com.ec com.eg com.et com.fj com.gh com.gi com.gt com.hk com.jm com.kh com.kw com.lb com.ly com.mm com.mt com.mx com.my com.na com.ng com.ni com.np com.om com.pa com.pe com.pg com.ph com.pk com.pr com.py com.qa com.sa com.sb com.sg com.sl com.sv com.tj com.tr com.tw com.ua com.uy com.vc com.vn cv cz de dj dk dm dz ee es fi fm fr ga ge gg gl gm gr gy hn hr ht hu ie im iq is it je jo kg ki kz la li lk lt lu lv md me mg mk ml mn mu mv mw ne nl no nr nu pl pn ps pt ro rs ru rw sc se sh si sk sm sn so sr st td tg tl tm tn to tt vu ws").split(" ")).contains(suffix);
    }

    private boolean isGeminiUrl(String url) {
        try {
            Uri u = Uri.parse(url);
            return "https".equalsIgnoreCase(u.getScheme()) && "gemini.google.com".equalsIgnoreCase(u.getHost())
                && (u.getPath() == null || !u.getPath().contains("/auth/"));
        } catch (Exception e) { return false; }
    }

    private boolean isAllowedGeminiAuthUrl(String url) {
        try {
            Uri u = Uri.parse(url);
            if (!"https".equalsIgnoreCase(u.getScheme())) return false;
            String h = u.getHost();
            if (h == null) return false;
            if (h.equals("gemini.google.com") || h.equals("accounts.google.com") ||
                isGoogleCountryAccountsHost(h) || h.equals("accounts.youtube.com") || h.equals("gstatic.com") ||
                h.endsWith(".gstatic.com") || h.equals("googleusercontent.com") ||
                h.endsWith(".googleusercontent.com")) return true;
            return (h.equals("www.google.com") || h.equals("google.com")) &&
                u.getPath() != null && u.getPath().startsWith("/sorry/");
        } catch (Exception e) { return false; }
    }

    private void closeAuthPopup(boolean reloadIfSigningIn) {
        WebView old = authPopup;
        authPopup = null;
        if (old != null) {
            popupPanel.removeView(old);
            old.stopLoading();
            if (web != null) web.post(() -> { try { old.destroy(); } catch (Throwable ignored) { } }); else { try { old.destroy(); } catch (Throwable ignored) { } }
        }
        if (popupPanel != null) popupPanel.setVisibility(View.GONE);
        if (web != null) web.setVisibility(View.VISIBLE);
        if (reloadIfSigningIn && popupOnSignIn && web != null) {
            CookieManager.getInstance().flush();
            web.loadUrl("https://gemini.google.com/app",
                java.util.Collections.singletonMap("X-Requested-With", ""));
        }
        popupOnSignIn = false;
    }

    private void begin() {
        if (started || finished || cues.isEmpty()) return;
        String prompt = promptEditor.getText().toString().trim();
        if (prompt.isEmpty()) { setStatus("Prompt tidak boleh kosong."); return; }
        String sourceLanguage = detectSourceLanguage();
        if (sourceLanguage == null) {
            final String[] languages = {"Inggris", "Jepang", "Korea", "Mandarin", "Spanyol", "Prancis", "Jerman", "Portugis", "Italia", "Indonesia", "Bahasa lain"};
            new AlertDialog.Builder(this).setTitle("Pilih bahasa asli subtitle")
                .setItems(languages, (dialog, which) -> beginWithLanguage(languages[which]))
                .setNegativeButton("Batal", null).show();
            return;
        }
        beginWithLanguage(sourceLanguage);
    }

    private void beginWithLanguage(String sourceLanguage) {
        if (started || finished) return;
        String prompt = promptEditor.getText().toString().trim();
        if (prompt.isEmpty()) { setStatus("Prompt tidak boleh kosong."); return; }
        promptEditor.setText(prompt.replace("{BAHASA_ASLI_SUBTITLE}", sourceLanguage));
        started = true;
        startButton.setEnabled(false);
        promptEditor.setEnabled(false);
        progress.setVisibility(View.VISIBLE);
        setStatus("Membuka Chat Gemini…");
        // Match Webmini: do not expose the app package via X-Requested-With.
        java.util.Map<String, String> headers = new java.util.HashMap<>();
        headers.put("X-Requested-With", "");
        web.loadUrl("https://gemini.google.com/app", headers);
    }

    private String detectSourceLanguage() {
        StringBuilder sample = new StringBuilder();
        for (Cue cue : cues) {
            if (sample.length() >= 12000) break;
            sample.append(' ').append(cue.text);
        }
        String s = sample.toString();
        int kana = 0, hangul = 0, han = 0, latin = 0, cyrillic = 0, arabic = 0;
        for (int i = 0; i < s.length(); i++) {
            Character.UnicodeBlock b = Character.UnicodeBlock.of(s.charAt(i));
            if (b == Character.UnicodeBlock.HIRAGANA || b == Character.UnicodeBlock.KATAKANA) kana++;
            else if (b == Character.UnicodeBlock.HANGUL_SYLLABLES || b == Character.UnicodeBlock.HANGUL_JAMO || b == Character.UnicodeBlock.HANGUL_COMPATIBILITY_JAMO) hangul++;
            else if (b == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS || b == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A) han++;
            else if (b == Character.UnicodeBlock.BASIC_LATIN || b == Character.UnicodeBlock.LATIN_1_SUPPLEMENT || b == Character.UnicodeBlock.LATIN_EXTENDED_A || b == Character.UnicodeBlock.LATIN_EXTENDED_B) {
                if (Character.isLetter(s.charAt(i))) latin++;
            } else if (b == Character.UnicodeBlock.CYRILLIC) cyrillic++;
            else if (b == Character.UnicodeBlock.ARABIC) arabic++;
        }
        if (kana > 0) return "bahasa Jepang";
        if (hangul > 0) return "bahasa Korea";
        if (han > 0 && latin == 0) return "bahasa Mandarin";
        if (cyrillic > 0) return "bahasa Rusia";
        if (arabic > 0) return "bahasa Arab";
        String lower = s.toLowerCase(Locale.ROOT);
        if (latin > 0) {
            if (lower.matches("(?s).*\\b(el|la|los|las|que|una|pero|para)\\b.*")) return "bahasa Spanyol";
            if (lower.matches("(?s).*\\b(le|les|des|une|est|pas|vous|nous)\\b.*")) return "bahasa Prancis";
            if (lower.matches("(?s).*\\b(der|die|das|und|nicht|ich|ist)\\b.*")) return "bahasa Jerman";
            if (lower.matches("(?s).*\\b(o|os|as|uma|não|voce|vocês)\\b.*")) return "bahasa Portugis";
            if (lower.matches("(?s).*\\b(il|lo|gli|che|non|una)\\b.*")) return "bahasa Italia";
            if (lower.matches("(?s).*\\b(the|you|and|what|this|that|is|are|don't|can't)\\b.*")) return "bahasa Inggris";
        }
        return null;
    }

    private void parseSrt(File file) throws Exception {
        StringBuilder all = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            char[] buf = new char[8192]; int n;
            while ((n = reader.read(buf)) != -1) all.append(buf, 0, n);
        }
        String raw = all.toString().replace("\ufeff", "").replace("\r\n", "\n").replace('\r', '\n');
        String[] blocks = raw.split("\n\\s*\n");
        Pattern time = Pattern.compile("(?m)^\\s*(\\d{2}:\\d{2}:\\d{2}[,.]\\d{3})\\s*-->\\s*(\\d{2}:\\d{2}:\\d{2}[,.]\\d{3})(?:.*)?$");
        for (String block : blocks) {
            String[] lines = block.trim().split("\n");
            int at = -1; Matcher m = time.matcher(block);
            if (m.find()) {
                String stamp = m.group(1).replace('.', ',') + " --> " + m.group(2).replace('.', ',');
                String[] bLines = block.split("\n");
                int timeLine = -1;
                for (int i = 0; i < bLines.length; i++) if (bLines[i].matches("(?s).*\\d{2}:\\d{2}:\\d{2}[,.]\\d{3}\\s*-->.*")) { timeLine = i; break; }
                if (timeLine < 0) continue;
                StringBuilder text = new StringBuilder();
                for (int i = timeLine + 1; i < bLines.length; i++) {
                    if (text.length() > 0) text.append('\n');
                    text.append(bLines[i]);
                }
                String body = text.toString().trim();
                if (!body.isEmpty()) cues.add(new Cue(stamp, body));
            }
        }
    }

    private void sendBatch() {
        if (finished || waiting) return;
        if (batchAt >= cues.size()) { complete(); return; }
        int end = Math.min(cues.size(), batchAt + BATCH_SIZE);
        JSONArray payload = new JSONArray();
        try {
            for (int i = batchAt; i < end; i++) {
                JSONObject item = new JSONObject();
                item.put("i", i + 1);
                item.put("t", cues.get(i).text);
                payload.put(item);
            }
            String instruction = promptEditor.getText().toString().trim()
                + "\n\nBatch " + (batchAt / BATCH_SIZE + 1) + ". Terjemahkan semua objek berikut.\n"
                + payload.toString();
            waiting = true;
            invalidAttempts = 0;
            logGeminiFlow("batch_prepared", end - batchAt);
            setStatus("Mengirim bagian " + (batchAt + 1) + "–" + end + " dari " + cues.size() + "…");
            web.evaluateJavascript("window.__shGeminiSend(" + JSONObject.quote(instruction) + "," + ANSWER_TIMEOUT_MS + ")", null);
        } catch (Exception e) { fail("Gagal menyiapkan batch: " + e.getMessage()); }
    }

    private void acceptAnswer(String answer) {
        if (finished || !waiting) return;
        try {
            JSONArray arr = extractArray(answer);
            int count = Math.min(BATCH_SIZE, cues.size() - batchAt);
            if (arr.length() != count) throw new IllegalArgumentException("Jumlah baris jawaban tidak sama dengan input.");
            List<String> values = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                JSONObject obj = arr.getJSONObject(i);
                if (obj.getInt("i") != batchAt + i + 1) throw new IllegalArgumentException("Nilai i atau urutan subtitle berubah.");
                String text = obj.getString("t").trim();
                if (text.isEmpty() || text.length() > 5000) throw new IllegalArgumentException("Teks terjemahan kosong/tidak valid.");
                values.add(text);
            }
            for (int i = 0; i < count; i++) translated.set(batchAt + i, values.get(i));
            batchAt += count;
            waiting = false;
            progress.setProgress(batchAt);
            setStatus("Tersimpan sementara: " + batchAt + "/" + cues.size() + " baris.");
            sendBatch();
        } catch (Exception e) {
            if (invalidAttempts++ == 0) {
                waiting = true;
                String retry = "Jawaban sebelumnya tidak valid: " + e.getMessage()
                    + ". Ulangi batch yang sama. Kembalikan hanya array JSON valid dengan properti i dan t yang persis sama.";
                web.evaluateJavascript("window.__shGeminiSend(" + JSONObject.quote(retry + "\n\n" + currentPayload()) + "," + ANSWER_TIMEOUT_MS + ")", null);
                setStatus("Format jawaban tidak cocok. Meminta Gemini mengulang sekali…");
            } else fail("Terjemahan dihentikan karena jawaban Gemini tidak valid: " + e.getMessage());
        }
    }

    private String currentPayload() {
        JSONArray arr = new JSONArray();
        try {
            int end = Math.min(cues.size(), batchAt + BATCH_SIZE);
            for (int i = batchAt; i < end; i++) {
                JSONObject o = new JSONObject(); o.put("i", i + 1); o.put("t", cues.get(i).text); arr.put(o);
            }
        } catch (Exception ignored) {}
        return arr.toString();
    }

    private JSONArray extractArray(String raw) throws Exception {
        if (raw == null) throw new IllegalArgumentException("Jawaban kosong.");
        String s = raw.trim();
        int start = s.indexOf('[');
        while (start >= 0) {
            int depth = 0; boolean quoted = false, escaped = false;
            for (int i = start; i < s.length(); i++) {
                char c = s.charAt(i);
                if (quoted) { if (escaped) escaped = false; else if (c == '\\') escaped = true; else if (c == '"') quoted = false; }
                else if (c == '"') quoted = true;
                else if (c == '[') depth++;
                else if (c == ']' && --depth == 0) {
                    try { return new JSONArray(s.substring(start, i + 1)); } catch (Exception ignored) { break; }
                }
            }
            start = s.indexOf('[', start + 1);
        }
        throw new IllegalArgumentException("JSON array tidak ditemukan.");
    }

    private void complete() {
        if (finished) return;
        try {
            StringBuilder out = new StringBuilder();
            for (int i = 0; i < cues.size(); i++) {
                if (translated.get(i) == null) throw new IllegalStateException("Ada baris subtitle yang belum diterjemahkan.");
                out.append(i + 1).append('\n').append(cues.get(i).time).append('\n').append(translated.get(i)).append("\n\n");
            }
            File dir = new File(getCacheDir(), "translated-subs");
            if (!dir.exists() && !dir.mkdirs()) throw new IllegalStateException("Folder hasil tidak dapat dibuat.");
            File result = new File(dir, "subtitle_id_" + System.currentTimeMillis() + ".srt");
            try (java.io.FileOutputStream stream = new java.io.FileOutputStream(result)) {
                stream.write(out.toString().getBytes(StandardCharsets.UTF_8));
                stream.getFD().sync();
            }
            finished = true;
            setStatus("Selesai. Memasang subtitle Indonesia…");
            getIntent().putExtra(EXTRA_OUTPUT, result.getAbsolutePath());
            setResult(RESULT_OK, getIntent());
            finish();
        } catch (Exception e) { fail("Gagal menyimpan hasil: " + e.getMessage()); }
    }

    private void fail(String message) {
        if (finished) return;
        finished = true;
        runOnUiThread(() -> {
            setStatus(message == null ? "Proses gagal." : message);
            new AlertDialog.Builder(this).setTitle("Terjemahan Gemini")
                .setMessage(message == null ? "Proses gagal." : message)
                .setPositiveButton("Tutup", (d, w) -> { setResult(RESULT_CANCELED); finish(); }).show();
        });
    }

    private void setStatus(String message) { runOnUiThread(() -> { if (status != null) status.setText(message); }); }

    private final class GeminiBridge {
        @JavascriptInterface public void onReady() {
            logGeminiFlow("page_ready", -1);
            runOnUiThread(() -> { if (started && !waiting && !finished) sendBatch(); });
        }
        @JavascriptInterface public void onStage(String stage, int value) { logGeminiFlow(stage, value); }
        @JavascriptInterface public void onDiagnostic(String value) {
            if (value == null) return;
            String clean = value.replaceAll("[\\r\\n]", " ");
            int chunkSize = 3000;
            int total = (clean.length() + chunkSize - 1) / chunkSize;
            for (int i = 0; i < total; i++) {
                int from = i * chunkSize;
                int to = Math.min(clean.length(), from + chunkSize);
                Log.w("StreamHubGeminiFlow", "stage=send_button_diagnostic part=" + (i + 1) + "/" + total + " data=" + clean.substring(from, to));
            }
        }
        @JavascriptInterface public void onAnswer(String value) {
            logGeminiFlow("answer_received", value == null ? 0 : value.length());
            runOnUiThread(() -> acceptAnswer(value));
        }
        @JavascriptInterface public void onBlocked(String reason) {
            logGeminiFlow("auth_blocked", -1);
            runOnUiThread(() -> fail("Gemini menampilkan permintaan autentikasi: " + reason + " StreamHub menghentikan batch dan tidak akan melakukan login otomatis."));
        }
        @JavascriptInterface public void onError(String reason) {
            logGeminiFlow("automation_error", -1);
            runOnUiThread(() -> fail("Gemini: " + reason));
        }
        @JavascriptInterface public void onProgress(String message) { setStatus(message); }
    }

    private static final String AUTOMATION_JS =
        "(function(){if(window.__shGeminiInstalled){try{StreamHubGemini.onStage('watcher_duplicate',1);}catch(e){}return;}window.__shGeminiInstalled=true;try{StreamHubGemini.onStage('watcher_started',-1);StreamHubGemini.onStage('bridge_probe',typeof StreamHubGemini.onReady==='function'?1:0);StreamHubGemini.onStage('watcher_document',Math.floor((performance.timeOrigin||Date.now())%2147483647));}catch(e){}"
      + "const sleep=ms=>new Promise(r=>setTimeout(r,ms));"
      + "const visible=e=>!!e&&!e.hidden&&e.getClientRects().length>0&&getComputedStyle(e).visibility!=='hidden';"
      + "const deepAll=sel=>{const roots=[document],seen=new Set();for(let i=0;i<roots.length;i++){let nodes=[];try{nodes=roots[i].querySelectorAll('*');}catch(x){}for(const n of nodes)if(n.shadowRoot&&!seen.has(n.shadowRoot)){seen.add(n.shadowRoot);roots.push(n.shadowRoot);}}const out=[];for(const r of roots)try{out.push(...r.querySelectorAll(sel));}catch(x){}return out;};"
      + "const editor=()=>{const selectors=['rich-textarea [contenteditable=true]','[contenteditable=true][role=textbox]','[role=textbox]','textarea'];const candidates=[];for(const sel of selectors)for(const el of deepAll(sel))if(!candidates.includes(el))candidates.push(el);return candidates.find(e=>visible(e)&&(e.isContentEditable||e.tagName==='TEXTAREA')&&!e.disabled&&!e.readOnly&&e.getAttribute('aria-disabled')!=='true'&&e.getAttribute('aria-readonly')!=='true'&&e.getAttribute('contenteditable')!=='false')||null;};"
      + "const answer=()=>{const sels=['model-response','message-content',\"[data-test-id*='model-response']\",'.model-response-text','.response-container','.markdown-main-panel'];let a=[];"
      + "for(const s of sels)for(const e of deepAll(s))if(visible(e)&&(e.innerText||'').trim())a.push(e);"
      + "a.sort((x,y)=>x.compareDocumentPosition(y)&Node.DOCUMENT_POSITION_FOLLOWING?-1:1);return a.length?(a[a.length-1].innerText||'').trim():''};"
      + "const generating=()=>deepAll('button').some(b=>visible(b)&&/stop generating|stop generation|stop response|berhenti membuat|hentikan pembuatan|hentikan respons|menghentikan respons/i.test((b.getAttribute('aria-label')||'')+' '+(b.innerText||'')));"
      + "const norm=s=>(s||'').replace(/\\u00a0/g,' ').replace(/\\s+/g,' ').trim();"
      + "const sendButton=()=>{const ok=b=>b&&visible(b)&&!b.disabled&&b.getAttribute('aria-disabled')!=='true'&&b.isConnected;const ed=editor();if(ed){const root=ed.closest('.input-area,input-area-v2,form,[data-test-id=\\\"input-area\\\"]')||ed.parentElement;const form=ed.closest('form')||(root&&root.querySelector('form'));const scope=form||root;const submits=scope?[...scope.querySelectorAll('[type=\\\"submit\\\"]')].filter(ok):[];const submit=submits.find(b=>b.tagName==='BUTTON'||b.tagName==='INPUT'||b.getAttribute('role')==='button');if(submit)return submit;const candidates=scope?[...scope.querySelectorAll('button,[role=button],gem-icon-button')].filter(ok):[];const labelOf=b=>[b.getAttribute('aria-label')||'',b.getAttribute('arialabel')||'',b.getAttribute('data-tooltip')||'',b.getAttribute('title')||'',b.getAttribute('data-test-id')||'',b.getAttribute('data-testid')||'',b.getAttribute('icon')||'',b.getAttribute('iconname')||'',b.getAttribute('name')||'',b.className||'',b.innerText||'',b.textContent||'',b.querySelector('mat-icon')?.textContent||'',b.querySelector('svg')?.getAttribute('aria-label')||'',b.querySelector('svg')?.getAttribute('data-icon')||''].join(' ');const matched=candidates.find(b=>{const label=labelOf(b);return /send|submit|kirim|arrow[_ -]?up|arrow-upward|north|send-button|send_button/i.test(label)&&!/stop|voice|mic|dictate|attach|upload|search/i.test(label);});if(matched){const inner=matched.shadowRoot?.querySelector('button,[role=button]')||matched.querySelector('button,[role=button]');return inner&&ok(inner)?inner:matched;}}const selectors=['[data-test-id=\\\"send-button-container\\\"] button','button[data-test-id=\\\"send-button\\\"]','button[data-testid=\\\"send-button\\\"]','button.send-button','.send-button-container button','button[aria-label=\\\"Send message\\\"]','button[aria-label*=\\\"Send\\\" i]','button[aria-label*=\\\"发送\\\"]'];for(const sel of selectors){const btn=deepAll(sel).find(ok);if(btn)return btn;}return null;};"
      + "const sendDiagnostics=()=>{const ed=editor();const roots=[document],seen=new Set();for(let i=0;i<roots.length;i++){let ns=[];try{ns=roots[i].querySelectorAll('*');}catch(e){}for(const n of ns)if(n.shadowRoot&&!seen.has(n.shadowRoot)){seen.add(n.shadowRoot);roots.push(n.shadowRoot);}}const all=[];for(const r of roots)try{all.push(...r.querySelectorAll('button,[role=button],gem-icon-button'));}catch(e){}const meta=e=>({tag:e.tagName,role:e.getAttribute('role'),aria:e.getAttribute('aria-label'),arialabel:e.getAttribute('arialabel'),title:e.getAttribute('title'),icon:e.getAttribute('icon'),iconname:e.getAttribute('iconname'),testid:e.getAttribute('data-testid'),test:e.getAttribute('data-test-id'),tooltip:e.getAttribute('data-tooltip'),cls:typeof e.className==='string'?e.className.slice(0,180):'',disabled:!!e.disabled,ariaDisabled:e.getAttribute('aria-disabled'),visible:visible(e),text:(e.innerText||e.textContent||'').trim().slice(0,100),html:(e.outerHTML||'').slice(0,1000)});let chain=[];if(ed){let n=ed;for(let i=0;n&&i<9;i++,n=n.parentElement)chain.push(meta(n));}const visibleButtons=all.filter(visible).slice(0,60).map(meta);const submitElements=deepAll('[type=\\\"submit\\\"]').filter(visible).map(meta);const trailing=ed?(ed.closest('.input-area')?.querySelector('.trailing-actions-wrapper')||ed.closest('.input-area')?.querySelector('[class*=trailing-actions]')):null;const data={url:location.origin+location.pathname,ready:document.readyState,editor:ed?meta(ed):null,editorAncestors:chain,buttonCount:all.length,visibleButtonCount:all.filter(visible).length,visibleSubmitCount:submitElements.length,visibleSubmitElements:submitElements,trailingActions:trailing?(trailing.outerHTML||'').slice(0,5000):null,visibleButtons:visibleButtons};try{StreamHubGemini.onDiagnostic(JSON.stringify(data));}catch(e){}};"
      + "const isFeaturePromo=d=>/sign in to connect to google apps,\\s*create images,\\s*and more/i.test(norm(d.innerText||''));"
      + "const requiredAuthText=/(sign in to continue|sign in to keep chatting|sign in to use gemini|please sign in to continue|masuk untuk melanjutkan chat)/i;"
      + "const authGate=()=>{for(const d of deepAll('dialog,[role=dialog],[aria-modal=true]')){const t=norm(d.innerText||'');if(visible(d)&&!isFeaturePromo(d)&&requiredAuthText.test(t))return true;}return false;};"
      + "window.__shGeminiSend=function(text,timeout){const ed=editor();if(!ed){StreamHubGemini.onError('Kolom pesan Gemini hilang sebelum batch dikirim.');return false;}"
      + "StreamHubGemini.onStage('editor_found',-1);const before=answer();let inserted=false;ed.focus();"
      + "try{if(ed.tagName==='TEXTAREA'){const setter=Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype,'value');if(setter&&setter.set)setter.set.call(ed,text);else ed.value=text;ed.dispatchEvent(new InputEvent('input',{bubbles:true,inputType:'insertText',data:text}));}"
      + "else{const sel=window.getSelection();const range=document.createRange();range.selectNodeContents(ed);if(sel){sel.removeAllRanges();sel.addRange(range);}const nativeInsert=document.execCommand('insertText',false,text);if(!nativeInsert||norm(ed.innerText||ed.textContent)!==norm(text)){ed.textContent=text;ed.dispatchEvent(new InputEvent('input',{bubbles:true,inputType:'insertText',data:text}));}}ed.dispatchEvent(new Event('change',{bubbles:true}));inserted=norm(ed.innerText||ed.value||ed.textContent)===norm(text);}catch(e){StreamHubGemini.onError('Gagal mengisi kolom chat Gemini: '+String(e));return false;}"
      + "if(!inserted){StreamHubGemini.onError('Gemini tidak menerima input melalui editor.');return false;}StreamHubGemini.onStage('text_inserted',text.length);const btn=sendButton();"
      + "if(!btn){StreamHubGemini.onStage('send_button_missing',-1);sendDiagnostics();StreamHubGemini.onError('Teks sudah masuk, tetapi tombol Kirim Gemini tidak ditemukan. Diagnostik elemen halaman dicatat; Enter otomatis tidak dijalankan.');return false;}"
      + "window.__shGeminiJob={before:before,sentAt:Date.now(),startedAt:Date.now(),timeout:timeout,last:'',stable:0,accepted:false};"
      + "StreamHubGemini.onStage('send_button_found',-1);StreamHubGemini.onStage('send_clicked',-1);btn.click();return true;};"
      + "window.__shGeminiProbe=function(){try{if(authGate())return {state:'auth'};const job=window.__shGeminiJob;"
      + "if(job){const current=editor(),now=answer();if(!job.accepted&&((!current||norm(current.innerText||current.value||'')==='')||(now&&now!==job.before)))job.accepted=true;"
      + "if(!job.accepted){if(Date.now()-job.sentAt>12000){window.__shGeminiJob=null;return {state:'send_unconfirmed'};}return {state:'sending'};}"
      + "if(Date.now()-job.startedAt>job.timeout){window.__shGeminiJob=null;return {state:'timeout'};}"
      + "if(now&&now!==job.before){if(now===job.last)job.stable++;else{job.last=now;job.stable=0;}if(job.stable>=3&&!generating()){window.__shGeminiJob=null;return {state:'answer',answer:now};}}return {state:'receiving'};}"
      + "const ed=editor();if(ed)return {state:'ready'};const count=deepAll('[contenteditable=true],[role=textbox],textarea').filter(visible).length;return {state:'waiting',editors:count};"
      + "}catch(e){return {state:'error',message:String(e)};}};})();";

    @Override protected void onDestroy() {
        stopGeminiWatch();
        closeAuthPopup(false);
        if (web != null) { web.stopLoading(); web.removeJavascriptInterface("StreamHubGemini"); web.destroy(); web = null; }
        super.onDestroy();
    }
}
