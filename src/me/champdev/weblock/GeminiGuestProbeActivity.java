package me.champdev.weblock;

import android.app.Activity;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.webkit.JavascriptInterface;
import android.webkit.SafeBrowsingResponse;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;

public final class GeminiGuestProbeActivity extends Activity {
    private WebView web;
    private TextView status, answer;
    private EditText prompt;
    private boolean destroyed;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(Home.BG);
        getWindow().setNavigationBarColor(Home.BG);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(Home.dp(this, 10), Home.dp(this, 8), Home.dp(this, 10), Home.dp(this, 8));
        root.setBackgroundColor(Home.BG);

        TextView title = new TextView(this);
        title.setText("UJI GEMINI GUEST MODE");
        title.setTextColor(Color.WHITE);
        title.setTextSize(18);
        title.setTypeface(null, 1);
        root.addView(title);

        status = new TextView(this);
        status.setText("Membuka Gemini tanpa melakukan login…");
        status.setTextColor(Home.MUTED);
        status.setTextSize(12);
        status.setPadding(0, Home.dp(this, 6), 0, Home.dp(this, 6));
        root.addView(status);

        prompt = new EditText(this);
        prompt.setText("Balas persis dengan teks: STREAMHUB_GUEST_OK");
        prompt.setTextColor(Color.WHITE);
        prompt.setHintTextColor(Home.MUTED);
        prompt.setTextSize(14);
        prompt.setMinLines(2);
        prompt.setMaxLines(3);
        prompt.setPadding(Home.dp(this, 10), Home.dp(this, 8), Home.dp(this, 10), Home.dp(this, 8));
        prompt.setBackgroundColor(Home.CARD);
        root.addView(prompt, new LinearLayout.LayoutParams(-1, -2));

        Button send = new Button(this);
        send.setText("Kirim prompt uji sebagai tamu");
        send.setAllCaps(false);
        send.setOnClickListener(v -> sendPrompt());
        root.addView(send, new LinearLayout.LayoutParams(-1, -2));

        answer = new TextView(this);
        answer.setText("Jawaban Gemini akan muncul di sini.");
        answer.setTextColor(Home.TEXT);
        answer.setTextSize(13);
        answer.setPadding(Home.dp(this, 8), Home.dp(this, 8), Home.dp(this, 8), Home.dp(this, 8));
        ScrollView resultScroll = new ScrollView(this);
        resultScroll.setBackgroundColor(Home.CARD);
        resultScroll.addView(answer);
        LinearLayout.LayoutParams resultLp = new LinearLayout.LayoutParams(-1, Home.dp(this, 104));
        resultLp.topMargin = Home.dp(this, 6);
        root.addView(resultScroll, resultLp);

        web = new WebView(this);
        LinearLayout.LayoutParams webLp = new LinearLayout.LayoutParams(-1, 0, 1);
        webLp.topMargin = Home.dp(this, 8);
        root.addView(web, webLp);
        setContentView(root);

        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setSupportMultipleWindows(false);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        if (Build.VERSION.SDK_INT >= 26) settings.setSafeBrowsingEnabled(true);
        web.addJavascriptInterface(new ProbeBridge(), "StreamHubGeminiProbe");
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return gateMainFrame(url);
            }
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                if (request != null && !request.isForMainFrame()) return false;
                return gateMainFrame(request == null ? null : request.getUrl().toString());
            }
            private boolean gateMainFrame(String address) {
                if (address == null) return true;
                android.net.Uri uri = android.net.Uri.parse(address);
                String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(java.util.Locale.ROOT);
                String path = uri.getPath() == null ? "" : uri.getPath().toLowerCase(java.util.Locale.ROOT);
                if ("gemini.google.com".equals(host) && !path.startsWith("/signin") && !path.startsWith("/auth")) return false;
                runOnUiThread(() -> setStatus("Pengalihan ke halaman login/host lain diblokir. Guest-mode tidak tersedia pada sesi ini."));
                return true;
            }
            @Override public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                super.onPageStarted(view, url, favicon);
                if (url != null && url.startsWith("https://gemini.google.com/")) setStatus("Halaman Gemini sedang dimuat…");
            }
            @Override public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                if (url == null || !url.startsWith("https://gemini.google.com/")) return;
                injectProbe();
            }
            @Override public void onReceivedError(WebView view, WebResourceRequest request, android.webkit.WebResourceError error) {
                super.onReceivedError(view, request, error);
                if (request != null && request.isForMainFrame()) setStatus("Gagal memuat Gemini: " + error.getDescription());
            }
        });
        web.loadUrl("https://gemini.google.com/app");
    }

    private void injectProbe() {
        if (destroyed || web == null) return;
        try (InputStream in = getAssets().open("gemini_guest_probe.js");
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int n;
            while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
            String script = out.toString("UTF-8");
            web.evaluateJavascript(script, value -> {
                if (!destroyed) web.evaluateJavascript("window.__streamHubGeminiProbe&&window.__streamHubGeminiProbe.inspect()", null);
            });
        } catch (Exception e) {
            setStatus("Gagal menyiapkan penguji: " + e.getMessage());
        }
    }

    private void sendPrompt() {
        if (web == null) return;
        String value = prompt.getText().toString().trim();
        if (value.isEmpty()) { prompt.setError("Prompt tidak boleh kosong"); return; }
        setStatus("Menjalankan uji guest-mode…");
        web.evaluateJavascript("window.__streamHubGeminiProbe&&window.__streamHubGeminiProbe.run(" + JSONObject.quote(value) + ")", null);
    }

    private void setStatus(String value) {
        if (status != null) runOnUiThread(() -> { if (status != null) status.setText(value); });
    }

    public final class ProbeBridge {
        @JavascriptInterface public void onStatus(String value) { setStatus(value); }
        @JavascriptInterface public void onAnswer(String value) {
            if (answer != null) runOnUiThread(() -> {
                if (answer != null) answer.setText(value == null ? "" : value);
            });
        }
    }

    @Override protected void onPause() {
        if (web != null) web.onPause();
        super.onPause();
    }

    @Override protected void onResume() {
        super.onResume();
        if (web != null) web.onResume();
    }

    @Override protected void onDestroy() {
        destroyed = true;
        if (web != null) {
            web.stopLoading();
            web.removeJavascriptInterface("StreamHubGeminiProbe");
            web.setWebViewClient(new WebViewClient());
            android.view.ViewGroup parent = (android.view.ViewGroup) web.getParent();
            if (parent != null) parent.removeView(web);
            web.removeAllViews();
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }
}
