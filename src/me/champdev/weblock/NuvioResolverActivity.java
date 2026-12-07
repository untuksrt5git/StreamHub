package me.champdev.weblock;

import android.annotation.TargetApi;
import android.app.Activity;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.TextView;

import androidx.media3.common.MimeTypes;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;

/**
 * Resolves embed-style Nuvio sources in a real WebView. It lets the provider page execute its
 * normal scripts, observes media requests, then hands the discovered URL and request headers
 * to the native player. It does not attempt to defeat DRM or access controls.
 */
public final class NuvioResolverActivity extends Activity {
    private WebView web;
    private TextView status;
    private boolean handedOff;
    private boolean directMediaFallback;
    private View fullScreenView;
    private WebChromeClient.CustomViewCallback fullScreenCallback;
    private String title = "StreamHub";
    private String initialUrl = "";
    private String initialMime = "";
    private final Map<String,String> initialHeaders = new HashMap<>();
    private String pageReferer = "";
    private String resolverUserAgent = "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 Chrome/120.0.0.0 Mobile Safari/537.36";

    public static android.content.Intent open(android.content.Context context, String url, String mime,
                                                Map<String,String> headers, String title) {
        return new android.content.Intent(context, NuvioResolverActivity.class)
            .putExtra("url", url)
            .putExtra("mime", mime == null ? "" : mime)
            .putExtra("headers", new JSONObject(headers == null ? new HashMap<String,String>() : headers).toString())
            .putExtra("title", title == null ? "LuluStream" : title);
    }

    /** In-app WebView fallback for Nuvio direct media URLs Media3 cannot sniff/read. */
    public static android.content.Intent openDirectMedia(android.content.Context context, String url,
                                                         Map<String,String> headers, String title) {
        return new android.content.Intent(context, NuvioResolverActivity.class)
            .putExtra("url", url)
            .putExtra("mime", "")
            .putExtra("headers", new JSONObject(headers == null ? new HashMap<String,String>() : headers).toString())
            .putExtra("title", title == null ? "Nuvio" : title)
            .putExtra("directMediaFallback", true);
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        initialUrl = getIntent().getStringExtra("url");
        initialMime = getIntent().getStringExtra("mime");
        title = getIntent().getStringExtra("title");
        directMediaFallback = getIntent().getBooleanExtra("directMediaFallback", false);
        if (initialUrl == null || !initialUrl.matches("(?i)^https?://.+")) { finish(); return; }
        if (title == null) title = "StreamHub";
        try {
            JSONObject h = new JSONObject(getIntent().getStringExtra("headers"));
            Iterator<String> keys = h.keys();
            while (keys.hasNext()) { String k = keys.next(); initialHeaders.put(k, h.optString(k, "")); }
        } catch (Exception ignored) { }

        FrameLayout root = new FrameLayout(this);
        web = new WebView(this);
        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(false);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setJavaScriptCanOpenWindowsAutomatically(true);
        settings.setSupportMultipleWindows(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        settings.setUserAgentString("Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36");
        CookieManager cookies = CookieManager.getInstance();
        cookies.setAcceptCookie(true);
        if (Build.VERSION.SDK_INT >= 21) cookies.setAcceptThirdPartyCookies(web, true);
        root.addView(web, new FrameLayout.LayoutParams(-1, -1));

        status = new TextView(this);
        status.setText(directMediaFallback
            ? "StreamHub · mode WebView untuk link Nuvio yang tidak terbaca player native. Ketuk untuk menyembunyikan pesan."
            : "StreamHub: memuat halaman dan mencari video…  •  Ketuk halaman jika perlu menekan Play");
        status.setTextColor(Color.WHITE);
        status.setTextSize(12);
        status.setGravity(Gravity.CENTER_VERTICAL);
        status.setPadding(dp(12), dp(8), dp(12), dp(8));
        status.setBackgroundColor(0xDD17212B);
        FrameLayout.LayoutParams banner = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        root.addView(status, banner);
        status.setOnClickListener(v -> status.setVisibility(View.GONE));
        setContentView(root);

        web.setWebChromeClient(new WebChromeClient() {
            @Override public void onShowCustomView(View view, CustomViewCallback callback) {
                if (fullScreenView != null) { callback.onCustomViewHidden(); return; }
                fullScreenView = view;
                fullScreenCallback = callback;
                view.setBackgroundColor(Color.BLACK);
                root.addView(view, new FrameLayout.LayoutParams(-1, -1));
                root.setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
            }
            @Override public void onHideCustomView() {
                if (fullScreenView == null) return;
                root.removeView(fullScreenView);
                fullScreenView = null;
                root.setSystemUiVisibility(0);
                if (fullScreenCallback != null) fullScreenCallback.onCustomViewHidden();
                fullScreenCallback = null;
            }
        });
        web.setWebViewClient(new WebViewClient() {
            @Override public void onPageStarted(WebView view, String url, android.graphics.Bitmap icon) {
                pageReferer = url == null ? initialUrl : url;
            }
            @Override public void onPageFinished(WebView view, String url) {
                pageReferer = url == null ? initialUrl : url;
                if (!directMediaFallback) inspectVideoElements();
            }
            @Override public boolean shouldOverrideUrlLoading(WebView view, String url) {
                if (url != null && (url.startsWith("http://") || url.startsWith("https://"))) {
                    pageReferer = view.getUrl() == null ? initialUrl : view.getUrl();
                    return false;
                }
                return true;
            }
            @TargetApi(21)
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri u = request.getUrl();
                return u == null || (!"http".equalsIgnoreCase(u.getScheme()) && !"https".equalsIgnoreCase(u.getScheme()));
            }
            @Override public android.webkit.WebResourceResponse shouldInterceptRequest(WebView view, String url) {
                if (!directMediaFallback) observeMedia(url, null);
                return null;
            }
            @TargetApi(21)
            @Override public android.webkit.WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                Map<String,String> headers = new HashMap<>();
                try { headers.putAll(request.getRequestHeaders()); } catch (Exception ignored) { }
                if (!directMediaFallback) observeMedia(request.getUrl() == null ? "" : request.getUrl().toString(), headers);
                return null;
            }
        });
        if (Build.VERSION.SDK_INT >= 21 && !initialHeaders.isEmpty()) web.loadUrl(initialUrl, initialHeaders);
        else web.loadUrl(initialUrl);
    }

    private int dp(float n) { return (int)(n * getResources().getDisplayMetrics().density + 0.5f); }

    private boolean isMedia(String raw) {
        if (raw == null || raw.isEmpty()) return false;
        String u = raw.toLowerCase(Locale.ROOT);
        int q = u.indexOf('?'); if (q >= 0) u = u.substring(0, q);
        int h = u.indexOf('#'); if (h >= 0) u = u.substring(0, h);
        return u.endsWith(".m3u8") || u.endsWith(".mpd") || u.endsWith(".mp4")
            || u.endsWith(".m4v") || u.endsWith(".webm") || u.endsWith(".mkv")
            || u.endsWith(".mov") || u.endsWith(".flv");
    }

    private String mimeFor(String url) {
        String u = url.toLowerCase(Locale.ROOT);
        if (u.contains(".m3u8")) return MimeTypes.APPLICATION_M3U8;
        if (u.contains(".mpd")) return MimeTypes.APPLICATION_MPD;
        if (u.contains(".webm") || u.contains(".mkv")) return MimeTypes.VIDEO_WEBM;
        if (u.contains(".mp4") || u.contains(".m4v") || u.contains(".mov")) return MimeTypes.VIDEO_MP4;
        return initialMime == null ? "" : initialMime;
    }

    private static String header(Map<String,String> headers, String name) {
        if (headers == null) return "";
        for (Map.Entry<String,String> e : headers.entrySet())
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(name)) return e.getValue() == null ? "" : e.getValue();
        return "";
    }

    private static void putHeader(Map<String,String> headers, String name, String value) {
        if (value == null || value.trim().isEmpty()) return;
        String old = null;
        for (String key : headers.keySet()) if (key.equalsIgnoreCase(name)) { old = key; break; }
        if (old != null) headers.remove(old);
        headers.put(name, value);
    }

    private void observeMedia(String url, Map<String,String> requestHeaders) {
        if (handedOff || !isMedia(url)) return;
        final String mediaUrl = url;

        // Use the headers of the actual media request first. The initial Referer belongs to
        // the pornx11 page that opened the embed; it is not necessarily the Referer LuluStream
        // requires for its CDN playlist and segments.
        final Map<String,String> headers = new HashMap<>();
        if (requestHeaders != null) headers.putAll(requestHeaders);
        String referer = header(headers, "Referer");
        if (referer.isEmpty()) referer = pageReferer.isEmpty() ? initialUrl : pageReferer;
        putHeader(headers, "Referer", referer);

        // Never replace a real Origin supplied by the page with an Origin guessed from a
        // different parent page. Only synthesize it when the media request did not send one.
        if (header(headers, "Origin").isEmpty() && referer != null && !referer.isEmpty()) {
            try {
                Uri r = Uri.parse(referer);
                if (r.getScheme() != null && r.getHost() != null)
                    putHeader(headers, "Origin", r.getScheme() + "://" + r.getHost() + (r.getPort() > 0 ? ":" + r.getPort() : ""));
            } catch (Exception ignored) { }
        }
        String ua = header(headers, "User-Agent");
        if (ua.isEmpty()) putHeader(headers, "User-Agent", resolverUserAgent);

        // Cookies must be read for the CDN host, not copied from the parent website.
        try {
            String cookie = CookieManager.getInstance().getCookie(mediaUrl);
            if (cookie != null && !cookie.isEmpty()) putHeader(headers, "Cookie", cookie);
        } catch (Exception ignored) { }

        final String mime = mimeFor(mediaUrl);
        runOnUiThread(() -> {
            if (handedOff || isFinishing()) return;
            handedOff = true;
            if (status != null) status.setText("Video ditemukan. Membuka StreamHub Player…");
            startActivity(PlayerActivity.open(this, mediaUrl, mime, headers, new ArrayList<String>(), title));
            finish();
        });
    }

    private void inspectVideoElements() {
        if (web == null || handedOff) return;
        String script = "(function(){try{var a=[];document.querySelectorAll('video,video source,audio source').forEach(function(n){var u=n.currentSrc||n.src||n.getAttribute('src');if(u&&/^https?:/i.test(u))a.push(u);});" +
            "try{performance.getEntriesByType('resource').forEach(function(e){if(e.name&&/^https?:/i.test(e.name))a.push(e.name);});}catch(e){}" +
            "return JSON.stringify(a);}catch(e){return '[]';}})();";
        web.evaluateJavascript(script, value -> {
            if (handedOff || value == null) return;
            try {
                String decoded = value;
                if (decoded.startsWith("\"") && decoded.endsWith("\"")) decoded = new org.json.JSONArray("[" + decoded + "]").optString(0, "[]");
                org.json.JSONArray urls = new org.json.JSONArray(decoded);
                for (int i=0;i<urls.length() && !handedOff;i++) {
                    String u = urls.optString(i, "");
                    if (isMedia(u)) observeMedia(u, null);
                }
            } catch (Exception ignored) { }
        });
    }

    @Override public void onBackPressed() {
        if (fullScreenView != null) {
            if (fullScreenView.getParent() instanceof android.view.ViewGroup)
                ((android.view.ViewGroup) fullScreenView.getParent()).removeView(fullScreenView);
            fullScreenView = null;
            getWindow().getDecorView().setSystemUiVisibility(0);
            if (fullScreenCallback != null) fullScreenCallback.onCustomViewHidden();
            fullScreenCallback = null;
            return;
        }
        if (web != null && web.canGoBack() && !handedOff) web.goBack();
        else super.onBackPressed();
    }

    @Override protected void onDestroy() {
        if (web != null) { web.stopLoading(); web.loadUrl("about:blank"); web.destroy(); web = null; }
        super.onDestroy();
    }
}
