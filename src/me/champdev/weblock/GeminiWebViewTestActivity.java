package me.champdev.weblock;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Message;
import android.util.Log;
import android.view.View;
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

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Manual Gemini WebView parity test, following Webmini's navigation and popup flow.
 * No prompt injection, DOM automation, send-button detection, JS bridge, or subtitle processing.
 */
public final class GeminiWebViewTestActivity extends Activity {
    private static final String TAG = "StreamHubGeminiManual";
    private static final String HOME = "https://gemini.google.com/app";
    private static final String WEBMINI_UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36";

    private static final Set<String> ALLOWED_DOMAINS = new HashSet<>(Arrays.asList(
        "google.com", "gstatic.com", "googleusercontent.com"
    ));
    private static final Set<String> MAIN_FRAME_HOSTS = new HashSet<>(Arrays.asList(
        "gemini.google.com", "accounts.google.com",
        "contribution.usercontent.google.com", "lh3.googleusercontent.com"
    ));
    // Google's confirmed session-sync redirect during some sign-in flows.
    // Kept separate from the general allowlist; allowed only as a login hop.
    private static final Set<String> LOGIN_HOP_HOSTS = new HashSet<>(Arrays.asList(
        "accounts.youtube.com"
    ));
    private static final Set<String> GOOGLE_COUNTRY_SUFFIXES = new HashSet<>(Arrays.asList(
        ("ad ae al am as at az ba be bf bg bi bj bs bt by ca cat cd cf cg ch ci cl cm cn " +
         "co.ao co.bw co.ck co.cr co.id co.il co.in co.jp co.ke co.kr co.ls co.ma co.mz " +
         "co.nz co.th co.tz co.ug co.uk co.uz co.ve co.vi co.za co.zm co.zw com.af com.ag " +
         "com.ar com.au com.bd com.bh com.bn com.bo com.br com.bz com.co com.cu com.cy " +
         "com.do com.ec com.eg com.et com.fj com.gh com.gi com.gt com.hk com.jm com.kh " +
         "com.kw com.lb com.ly com.mm com.mt com.mx com.my com.na com.ng com.ni com.np " +
         "com.om com.pa com.pe com.pg com.ph com.pk com.pr com.py com.qa com.sa com.sb " +
         "com.sg com.sl com.sv com.tj com.tr com.tw com.ua com.uy com.vc com.vn cv cz de " +
         "dj dk dm dz ee es fi fm fr ga ge gg gl gm gr gy hn hr ht hu ie im iq is it je " +
         "jo kg ki kz la li lk lt lu lv md me mg mk ml mn mu mv mw ne nl no nr nu pl pn " +
         "ps pt ro rs ru rw sc se sh si sk sm sn so sr st td tg tl tm tn to tt vu ws")
            .split(" ")
    ));

    private FrameLayout webContainer;
    private WebView mainWeb;
    private WebView popupWeb;
    private boolean popupLoginChain;
    private TextView status;
    private ProgressBar progress;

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
            if (popupWeb != null && popupWeb.getParent() != null) closePopup(false);
            else if (mainWeb != null && mainWeb.canGoBack()) mainWeb.goBack();
            else finish();
        });
        toolbar.addView(back, new LinearLayout.LayoutParams(0, -2, 1));

        Button reload = new Button(this);
        reload.setText("Muat ulang");
        reload.setOnClickListener(v -> {
            if (popupWeb != null && popupWeb.getParent() != null) popupWeb.reload();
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

        CookieManager.getInstance().setAcceptCookie(true);
        mainWeb = createWebView(false);
        webContainer.addView(mainWeb, new FrameLayout.LayoutParams(-1, -1));
        loadSiteUrl(mainWeb, HOME);
        log("stage=manual_webview_started provider=" + providerInfo()
            + " parity=navigation_popup_cookie");
    }

    private WebView createWebView(boolean popup) {
        WebView view = new WebView(this);
        WebSettings s = view.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setSupportMultipleWindows(true);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        s.setUserAgentString(WEBMINI_UA);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        if (!popup) {
            s.setBlockNetworkImage(false);
            s.setMediaPlaybackRequiresUserGesture(false);
            s.setUseWideViewPort(true);
            s.setLoadWithOverviewMode(true);
            s.setBuiltInZoomControls(true);
            s.setSupportZoom(true);
            s.setDisplayZoomControls(false);
            if (Build.VERSION.SDK_INT >= 21) {
                s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
            }
            if (Build.VERSION.SDK_INT >= 26) {
                s.setSafeBrowsingEnabled(true);
            }
        }
        if (Build.VERSION.SDK_INT >= 21) {
            // WebGPT's tested privacy/login split: main page blocks third-party
            // cookies; Google sign-in popup keeps them. Both WebViews share the
            // same first-party CookieManager jar.
            CookieManager.getInstance().setAcceptThirdPartyCookies(view, popup);
        }
        view.setBackgroundColor(Color.rgb(18, 20, 25));
        if (!popup) view.requestFocusFromTouch();

        view.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onCreateWindow(WebView source, boolean isDialog,
                    boolean isUserGesture, Message resultMsg) {
                return createLoginPopup(resultMsg);
            }

            @Override public void onProgressChanged(WebView v, int value) {
                if (v == mainWeb && progress != null) progress.setProgress(value);
            }

            @Override public boolean onConsoleMessage(ConsoleMessage cm) {
                if (cm != null && cm.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                    log("console_error sourceHost=" + safeHost(cm.sourceId())
                        + " line=" + cm.lineNumber());
                }
                return true;
            }

            @Override public void onCloseWindow(WebView window) {
                if (window == popupWeb) {
                    log("stage=popup_on_close loginChain=" + popupLoginChain);
                    closePopup(true);
                }
            }
        });

        view.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest request) {
                if (request == null) return false;
                String url = request.getUrl().toString();
                boolean mainFrame = request.isForMainFrame();
                Decision decision;
                if (!mainFrame) {
                    decision = decideFrame(url);
                } else if (v == mainWeb) {
                    decision = decideMainFrame(url, isSignInContext(v.getUrl()));
                } else {
                    if (isLoginChainUrl(url)) popupLoginChain = true;
                    decision = decideMainFrame(url,
                        popupLoginChain || isSignInContext(v.getUrl()));
                }
                logNavigation(v, mainFrame, decision, url);
                return applyDecision(v, decision, url);
            }

            @SuppressWarnings("deprecation")
            @Override public boolean shouldOverrideUrlLoading(WebView v, String url) {
                // Webmini intentionally uses the frame policy for the legacy callback,
                // because it can be invoked for iframe navigations too.
                Decision decision = decideFrame(url);
                if (v == popupWeb && isLoginChainUrl(url)) popupLoginChain = true;
                logNavigation(v, false, decision, url);
                return applyDecision(v, decision, url);
            }

            @Override public void onPageStarted(WebView v, String url, android.graphics.Bitmap icon) {
                super.onPageStarted(v, url, icon);
                if (v == popupWeb) {
                    if (isLoginChainUrl(url)) popupLoginChain = true;
                    attachPopupOnce(v);
                }
                log("stage=page_started popup=" + (v != mainWeb)
                    + " host=" + safeHost(url) + " path=" + safePath(url)
                    + (v == popupWeb ? " loginChain=" + popupLoginChain : ""));
                setStatus("Memuat " + safeHost(url) + " …");
            }

            @Override public void onPageFinished(WebView v, String url) {
                super.onPageFinished(v, url);
                CookieManager.getInstance().flush();
                log("stage=page_finished popup=" + (v != mainWeb)
                    + " host=" + safeHost(url) + " path=" + safePath(url)
                    + (v == popupWeb ? " loginChain=" + popupLoginChain : ""));
                if (v == popupWeb && isLoginFinishedUrl(url)) {
                    log("stage=login_finished_popup_to_main host=" + safeHost(url)
                        + " path=" + safePath(url));
                    popupLoginChain = false;
                    if (mainWeb != null) loadSiteUrl(mainWeb, url);
                    removePopup(v, false);
                    return;
                }
                if (v == mainWeb && isSiteHost(safeHost(url))) {
                    setStatus("Gemini siap. Silakan uji ketik dan tombol Submit secara manual.");
                } else {
                    setStatus("Halaman terbuka: " + safeHost(url));
                }
            }

            @Override public void onReceivedError(WebView v, WebResourceRequest req, WebResourceError error) {
                if (req != null && req.isForMainFrame() && error != null) {
                    log("main_frame_error popup=" + (v != mainWeb)
                        + " code=" + error.getErrorCode() + " host=" + safeHost(req.getUrl().toString())
                        + " path=" + safePath(req.getUrl().toString()));
                    if (v == mainWeb) setStatus("Gagal memuat halaman. Periksa koneksi atau log.");
                }
                super.onReceivedError(v, req, error);
            }

            @Override public boolean onRenderProcessGone(WebView v, RenderProcessGoneDetail detail) {
                log("stage=renderer_gone popup=" + (v != mainWeb));
                if (v == popupWeb) {
                    boolean wasLogin = popupLoginChain;
                    removePopup(v, false);
                    if (wasLogin && mainWeb != null) loadSiteUrl(mainWeb, HOME);
                    return true;
                }
                if (v == mainWeb) {
                    WebView dead = mainWeb;
                    webContainer.removeView(dead);
                    webContainer.post(() -> {
                        try { dead.destroy(); }
                        catch (Exception e) {
                            log("stage=main_deferred_destroy_error type=" + e.getClass().getSimpleName());
                        }
                    });
                    mainWeb = createWebView(false);
                    webContainer.addView(mainWeb, 0, new FrameLayout.LayoutParams(-1, -1));
                    loadSiteUrl(mainWeb, HOME);
                }
                return true;
            }
        });
        return view;
    }

    private boolean createLoginPopup(Message resultMsg) {
        if (resultMsg == null || !(resultMsg.obj instanceof WebView.WebViewTransport)) return false;
        // Match Webmini: create detached; attach only when an in-app page is about to render.
        if (popupWeb != null) removePopup(popupWeb, false);
        popupLoginChain = false;
        popupWeb = createWebView(true);
        WebView.WebViewTransport transport = (WebView.WebViewTransport) resultMsg.obj;
        transport.setWebView(popupWeb);
        resultMsg.sendToTarget();
        log("stage=login_popup_created detached=true");
        return true;
    }

    private void attachPopupOnce(WebView popup) {
        if (popup != popupWeb || popup.getParent() != null || webContainer == null) return;
        try {
            webContainer.addView(popup, new FrameLayout.LayoutParams(-1, -1));
            log("stage=popup_attached");
        } catch (Exception e) {
            log("stage=popup_attach_failed type=" + e.getClass().getSimpleName());
        }
    }

    private void closePopup(boolean reloadMain) {
        WebView popup = popupWeb;
        boolean wasLogin = popupLoginChain;
        if (popup == null) return;
        removePopup(popup, false);
        log("stage=login_popup_closed loginChain=" + wasLogin + " reloadMain=" + reloadMain);
        if (reloadMain && wasLogin && mainWeb != null) {
            CookieManager.getInstance().flush();
            loadSiteUrl(mainWeb, HOME);
        }
    }

    private void removePopup(WebView popup, boolean immediate) {
        if (popup == null) return;
        if (popup == popupWeb) {
            popupWeb = null;
            popupLoginChain = false;
        }
        try {
            if (popup.getParent() instanceof android.view.ViewGroup) {
                ((android.view.ViewGroup) popup.getParent()).removeView(popup);
            }
            popup.stopLoading();
            popup.setWebChromeClient(null);
            popup.setWebViewClient(null);
            if (immediate) {
                popup.destroy();
            } else {
                // Webmini defers destroy() to the next UI-loop pass from WebView callbacks.
                webContainer.post(() -> {
                    try { popup.destroy(); }
                    catch (Exception e) {
                        log("stage=popup_deferred_destroy_error type=" + e.getClass().getSimpleName());
                    }
                });
            }
        } catch (Exception e) {
            log("stage=popup_remove_error type=" + e.getClass().getSimpleName());
        }
    }

    private Decision decideMainFrame(String raw, boolean signInContext) {
        Uri uri = parse(raw);
        if (uri == null) return Decision.LOAD;
        String scheme = lower(uri.getScheme());
        if ("http".equals(scheme) || "https".equals(scheme)) {
            String host = lower(uri.getHost());
            if (host.isEmpty()) return Decision.LOAD;
            if (MAIN_FRAME_HOSTS.contains(host) || isLoginHop(uri) || isChallenge(uri)) return Decision.LOAD;
            if (signInContext && isAllowedHost(host)) return Decision.LOAD;
            return Decision.EXTERNAL;
        }
        if ("mailto".equals(scheme) || "tel".equals(scheme) || "sms".equals(scheme)
                || "geo".equals(scheme) || "intent".equals(scheme) || "market".equals(scheme)) {
            return Decision.EXTERNAL;
        }
        if ("file".equals(scheme) || "content".equals(scheme)) return Decision.BLOCK;
        return Decision.LOAD;
    }

    private Decision decideFrame(String raw) {
        Uri uri = parse(raw);
        if (uri == null || uri.getHost() == null) return Decision.LOAD;
        String host = lower(uri.getHost());
        return isAllowedHost(host) || isLoginHop(uri) ? Decision.LOAD : Decision.EXTERNAL;
    }

    private boolean applyDecision(WebView source, Decision decision, String url) {
        if (decision == Decision.LOAD) {
            if (source == popupWeb) attachPopupOnce(source);
            return false;
        }
        if (decision == Decision.BLOCK) return true;
        openExternal(url);
        if (source == popupWeb) {
            boolean wasLogin = popupLoginChain;
            removePopup(source, false);
            if (wasLogin && mainWeb != null) {
                CookieManager.getInstance().flush();
                loadSiteUrl(mainWeb, HOME);
            }
        }
        return true;
    }

    private boolean isAllowedHost(String host) {
        for (String domain : ALLOWED_DOMAINS) if (hostIs(host, domain)) return true;
        return false;
    }

    private boolean isSiteHost(String host) {
        return hostIs(host, "gemini.google.com");
    }

    private boolean isLoginChainUrl(String raw) {
        Uri uri = parse(raw);
        return uri != null && "https".equalsIgnoreCase(uri.getScheme())
            && hostIs(lower(uri.getHost()), "accounts.google.com");
    }

    private boolean isLoginHop(Uri uri) {
        if (uri == null || !"https".equalsIgnoreCase(uri.getScheme())) return false;
        String host = lower(uri.getHost());
        if (LOGIN_HOP_HOSTS.contains(host)) return true;
        String prefix = "accounts.google.";
        if (!host.startsWith(prefix)) return false;
        return GOOGLE_COUNTRY_SUFFIXES.contains(host.substring(prefix.length()));
    }

    private boolean isSignInContext(String raw) {
        Uri uri = parse(raw);
        return uri != null && (isLoginChainUrl(raw) || isLoginHop(uri));
    }

    private boolean isChallenge(Uri uri) {
        if (uri == null || !"https".equalsIgnoreCase(uri.getScheme())) return false;
        String host = lower(uri.getHost());
        String path = uri.getPath() == null ? "" : uri.getPath();
        return ("google.com".equals(host) || "www.google.com".equals(host))
            && path.startsWith("/sorry/");
    }

    private boolean isLoginFinishedUrl(String raw) {
        Uri uri = parse(raw);
        if (uri == null || !isSiteHost(lower(uri.getHost()))) return false;
        String path = uri.getPath() == null ? "" : uri.getPath();
        return !path.contains("/auth/");
    }

    private boolean hostIs(String host, String domain) {
        return host != null && (host.equals(domain) || host.endsWith("." + domain));
    }

    private Uri parse(String raw) {
        try { return raw == null ? null : Uri.parse(raw); }
        catch (Exception e) { return null; }
    }

    private String lower(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT);
    }

    private void loadSiteUrl(WebView view, String url) {
        view.loadUrl(url, Collections.singletonMap("X-Requested-With", ""));
    }

    private void openExternal(String raw) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(raw)));
            log("stage=external_navigation host=" + safeHost(raw) + " path=" + safePath(raw));
        } catch (Exception e) {
            log("stage=external_navigation_unavailable host=" + safeHost(raw));
        }
    }

    private void logNavigation(WebView view, boolean mainFrame, Decision decision, String raw) {
        log("stage=navigation_decision source=" + (view == mainWeb ? "main" : "popup")
            + " frame=" + (mainFrame ? "main" : "sub")
            + " decision=" + decision.name().toLowerCase(Locale.ROOT)
            + " host=" + safeHost(raw) + " path=" + safePath(raw));
    }

    private enum Decision { LOAD, EXTERNAL, BLOCK }

    private void setStatus(String value) {
        if (status != null) status.setText(value);
    }

    private void log(String message) {
        Log.i(TAG, message);
    }

    private String providerInfo() {
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                android.content.pm.PackageInfo p = WebView.getCurrentWebViewPackage();
                if (p != null) return p.packageName + "/" + p.versionName;
            }
        } catch (Exception ignored) {}
        return "unknown";
    }

    private String safeHost(String raw) {
        Uri uri = parse(raw);
        String host = uri == null ? null : uri.getHost();
        return host == null ? "unknown" : lower(host);
    }

    private String safePath(String raw) {
        Uri uri = parse(raw);
        String path = uri == null ? null : uri.getPath();
        if (path == null || path.isEmpty()) return "/";
        return path.length() > 100 ? path.substring(0, 100) : path;
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    @Override public void onBackPressed() {
        if (popupWeb != null && popupWeb.getParent() != null) closePopup(false);
        else if (mainWeb != null && mainWeb.canGoBack()) mainWeb.goBack();
        else super.onBackPressed();
    }

    @Override protected void onDestroy() {
        if (popupWeb != null) removePopup(popupWeb, true);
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
