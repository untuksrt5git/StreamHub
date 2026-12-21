package me.champdev.weblock;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Message;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.ConsoleMessage;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

/**
 * Manual-only Gemini WebView parity test.
 *
 * Intentionally contains no prompt injection, DOM automation, send-button
 * detection, JavaScript bridge, or subtitle processing. It is isolated from
 * GeminiSubtitleActivity so the existing translation flow remains untouched.
 */
public final class GeminiWebViewTestActivity extends Activity {
    private static final String TAG = "StreamHubGeminiManual";
    private static final String HOME = "https://gemini.google.com/app";
    private static final String WEBMINI_UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36";

    private FrameLayout webContainer;
    private WebView mainWeb;
    private WebView popupWeb;
    private TextView status;
    private ProgressBar progress;
    private boolean signInContext;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(Color.BLACK);
        getWindow().setNavigationBarColor(Color.BLACK);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.rgb(18, 20, 25));

        LinearLayout toolbar = new LinearLayout(this);
        toolbar.setOrientation(LinearLayout.HORIZONTAL);
        toolbar.setGravity(android.view.Gravity.CENTER_VERTICAL);

        Button back = new Button(this);
        back.setText("Kembali");
        back.setOnClickListener(v -> {
            if (popupWeb != null && popupWeb.getVisibility() == View.VISIBLE) {
                closePopup(false);
            } else if (mainWeb != null && mainWeb.canGoBack()) {
                mainWeb.goBack();
            } else {
                finish();
            }
        });
        toolbar.addView(back, new LinearLayout.LayoutParams(0, -2, 1));

        Button reload = new Button(this);
        reload.setText("Muat ulang");
        reload.setOnClickListener(v -> {
            if (popupWeb != null && popupWeb.getVisibility() == View.VISIBLE) popupWeb.reload();
            else if (mainWeb != null) mainWeb.reload();
        });
        toolbar.addView(reload, new LinearLayout.LayoutParams(0, -2, 1));

        Button close = new Button(this);
        close.setText("Tutup popup");
        close.setOnClickListener(v -> closePopup(true));
        toolbar.addView(close, new LinearLayout.LayoutParams(0, -2, 1));
        root.addView(toolbar, new LinearLayout.LayoutParams(-1, -2));

        status = new TextView(this);
        status.setTextColor(0xffdddddd);
        status.setTextSize(12);
        status.setPadding(dp(8), dp(3), dp(8), dp(3));
        status.setText("Mode manual Webmini: ketik dan kirim sendiri. Otomatisasi dinonaktifkan.");
        root.addView(status, new LinearLayout.LayoutParams(-1, -2));

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        root.addView(progress, new LinearLayout.LayoutParams(-1, dp(3)));

        webContainer = new FrameLayout(this);
        root.addView(webContainer, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);

        CookieManager cookies = CookieManager.getInstance();
        cookies.setAcceptCookie(true);

        mainWeb = createWebView(false);
        webContainer.addView(mainWeb, new FrameLayout.LayoutParams(-1, -1));
        mainWeb.loadUrl(HOME, java.util.Collections.singletonMap("X-Requested-With", ""));
        log("stage=manual_webview_started provider=" + providerInfo());
    }

    private WebView createWebView(boolean popup) {
        WebView view = new WebView(this);
        WebSettings s = view.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setSupportMultipleWindows(true);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        s.setMediaPlaybackRequiresUserGesture(true);
        s.setUserAgentString(WEBMINI_UA);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        if (android.os.Build.VERSION.SDK_INT >= 21) {
            s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
            CookieManager.getInstance().setAcceptThirdPartyCookies(view, true);
        }
        view.setBackgroundColor(Color.rgb(18, 20, 25));
        view.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onCreateWindow(WebView source, boolean isDialog,
                    boolean isUserGesture, Message resultMsg) {
                return createLoginPopup(resultMsg);
            }

            @Override public void onProgressChanged(WebView v, int value) {
                if (progress != null) progress.setProgress(value);
            }

            @Override public boolean onConsoleMessage(ConsoleMessage cm) {
                if (cm != null && cm.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                    log("console_error source=" + safeHost(cm.sourceId()) + " line=" + cm.lineNumber());
                }
                return true;
            }
        });
        view.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest request) {
                if (request == null || !request.isForMainFrame()) return false;
                return routeTopLevel(v, request.getUrl());
            }

            @Override public boolean shouldOverrideUrlLoading(WebView v, String url) {
                Uri uri = Uri.parse(url == null ? "" : url);
                return routeTopLevel(v, uri);
            }

            @Override public void onPageStarted(WebView v, String url, android.graphics.Bitmap icon) {
                super.onPageStarted(v, url, icon);
                String host = safeHost(url);
                if ("accounts.google.com".equals(host) || host.endsWith(".accounts.google.com")) {
                    signInContext = true;
                }
                log("stage=page_started popup=" + (v != mainWeb) + " host=" + host);
                setStatus("Memuat " + host + " …");
            }

            @Override public void onPageFinished(WebView v, String url) {
                super.onPageFinished(v, url);
                String host = safeHost(url);
                log("stage=page_finished popup=" + (v != mainWeb) + " host=" + host);
                if ("gemini.google.com".equals(host)) {
                    signInContext = false;
                    setStatus("Gemini siap. Silakan uji ketik dan tombol Submit secara manual.");
                } else {
                    setStatus("Halaman terbuka: " + host);
                }
                CookieManager.getInstance().flush();
            }

            @Override public void onReceivedError(WebView v, WebResourceRequest req, WebResourceError error) {
                if (req != null && req.isForMainFrame() && error != null) {
                    log("main_frame_error code=" + error.getErrorCode() + " host=" + safeHost(req.getUrl().toString()));
                    setStatus("Gagal memuat halaman. Periksa koneksi atau log.");
                }
                super.onReceivedError(v, req, error);
            }

            @Override public void onReceivedHttpError(WebView v, WebResourceRequest req,
                    android.webkit.WebResourceResponse response) {
                if (req != null && req.isForMainFrame() && response != null) {
                    log("main_frame_http_error status=" + response.getStatusCode()
                        + " host=" + safeHost(req.getUrl().toString()));
                }
                super.onReceivedHttpError(v, req, response);
            }

            @Override public boolean onRenderProcessGone(WebView v, RenderProcessGoneDetail detail) {
                log("renderer_gone popup=" + (v != mainWeb));
                if (v == popupWeb) {
                    destroyPopup();
                } else {
                    webContainer.removeView(mainWeb);
                    mainWeb.destroy();
                    mainWeb = createWebView(false);
                    webContainer.addView(mainWeb, 0, new FrameLayout.LayoutParams(-1, -1));
                    mainWeb.loadUrl(HOME, java.util.Collections.singletonMap("X-Requested-With", ""));
                }
                return true;
            }
        });
        return view;
    }

    private boolean createLoginPopup(Message resultMsg) {
        if (resultMsg == null || !(resultMsg.obj instanceof WebView.WebViewTransport)) return false;
        destroyPopup();
        popupWeb = createWebView(true);
        popupWeb.setVisibility(View.VISIBLE);
        webContainer.addView(popupWeb, new FrameLayout.LayoutParams(-1, -1));
        WebView.WebViewTransport transport = (WebView.WebViewTransport) resultMsg.obj;
        transport.setWebView(popupWeb);
        resultMsg.sendToTarget();
        log("stage=login_popup_created");
        return true;
    }

    private boolean routeTopLevel(WebView source, Uri uri) {
        if (uri == null) return true;
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(java.util.Locale.ROOT);
        if ("about".equals(scheme) || "blob".equals(scheme) || "data".equals(scheme)) return false;
        if (!"https".equals(scheme) && !"http".equals(scheme)) return true;

        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(java.util.Locale.ROOT);
        boolean gemini = "gemini.google.com".equals(host);
        boolean accounts = "accounts.google.com".equals(host) || "accounts.youtube.com".equals(host);
        boolean download = "contribution.usercontent.google.com".equals(host)
            || "lh3.googleusercontent.com".equals(host);
        boolean challenge = ("google.com".equals(host) || "www.google.com".equals(host))
            && uri.getPath() != null && uri.getPath().startsWith("/sorry/");
        boolean googleDuringLogin = signInContext && (host.equals("google.com") || host.endsWith(".google.com")
            || host.equals("gstatic.com") || host.endsWith(".gstatic.com")
            || host.equals("googleusercontent.com") || host.endsWith(".googleusercontent.com"));
        if (gemini || accounts || download || challenge || googleDuringLogin) return false;

        try {
            startActivity(new Intent(Intent.ACTION_VIEW, uri));
        } catch (Exception e) {
            log("external_navigation_unavailable host=" + host);
        }
        log("stage=external_navigation host=" + host);
        return true;
    }

    private void closePopup(boolean reloadMain) {
        if (popupWeb == null) return;
        destroyPopup();
        log("stage=login_popup_closed");
        if (reloadMain && signInContext && mainWeb != null) {
            signInContext = false;
            mainWeb.loadUrl(HOME, java.util.Collections.singletonMap("X-Requested-With", ""));
        }
    }

    private void destroyPopup() {
        if (popupWeb == null) return;
        try {
            webContainer.removeView(popupWeb);
            popupWeb.stopLoading();
            popupWeb.setWebChromeClient(null);
            popupWeb.setWebViewClient(null);
            popupWeb.destroy();
        } catch (Exception ignored) {}
        popupWeb = null;
    }

    private void setStatus(String value) {
        if (status != null) status.setText(value);
    }

    private void log(String message) {
        Log.i(TAG, message);
    }

    private String providerInfo() {
        try {
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                android.content.pm.PackageInfo p = WebView.getCurrentWebViewPackage();
                if (p != null) return p.packageName + "/" + p.versionName;
            }
        } catch (Exception ignored) {}
        return "unknown";
    }

    private String safeHost(String raw) {
        try {
            String h = Uri.parse(raw).getHost();
            return h == null ? "unknown" : h.toLowerCase(java.util.Locale.ROOT);
        } catch (Exception e) {
            return "unknown";
        }
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    @Override public void onBackPressed() {
        if (popupWeb != null && popupWeb.getVisibility() == View.VISIBLE) {
            closePopup(false);
        } else if (mainWeb != null && mainWeb.canGoBack()) {
            mainWeb.goBack();
        } else {
            super.onBackPressed();
        }
    }

    @Override protected void onDestroy() {
        destroyPopup();
        if (mainWeb != null) {
            try {
                mainWeb.stopLoading();
                mainWeb.setWebChromeClient(null);
                mainWeb.setWebViewClient(null);
                mainWeb.destroy();
            } catch (Exception ignored) {}
            mainWeb = null;
        }
        super.onDestroy();
    }
}
