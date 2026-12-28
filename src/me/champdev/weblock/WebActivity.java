package me.champdev.weblock;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ContentValues;
import android.content.DialogInterface;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Message;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.text.InputType;
import android.util.Base64;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.KeyEvent;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.GeolocationPermissions;
import android.webkit.HttpAuthHandler;
import android.webkit.JavascriptInterface;
import android.webkit.JsPromptResult;
import android.webkit.JsResult;
import android.webkit.PermissionRequest;
import android.webkit.URLUtil;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.WebViewDatabase;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** One streaming site, full screen, with downloads, uploads, permissions, ad and pop-up blocking. */
public class WebActivity extends Activity {
    static final int REQ_FILE = 1, REQ_STORAGE = 5, REQ_PLAY = 6;
    // A quality label mistakenly exposed as an audio language is not a Sub / Dub option.
    static final java.util.regex.Pattern NOT_AUDIO = java.util.regex.Pattern.compile("(?i)^(auto|\\d{3,4}p?|[248]k|[fuq]?hd|sd|hq|cam)\\b");
    // The chip that takes you back to the native player after Back
    // The Native player button: on the site's own player (the biggest video, else the biggest frame), top left, scrolling with it;
    // a tab on the right edge when there is no player to sit on
    // It carries the app's icon (drawn inline, so a site's image rules can't block it) and the name StreamHub Player.
    static final String ICON_SVG = "<svg width=\"20\" height=\"20\" viewBox=\"0 0 108 108\" style=\"display:block\"><defs>"
        + "<linearGradient id=\"fpbg\" x1=\"0\" y1=\"0\" x2=\"1\" y2=\"1\"><stop offset=\"0\" stop-color=\"#0B1728\"/><stop offset=\"1\" stop-color=\"#08111F\"/></linearGradient>"
        + "<linearGradient id=\"fppl\" x1=\"0\" y1=\"0\" x2=\"1\" y2=\"1\"><stop offset=\"0\" stop-color=\"#28B8FF\"/><stop offset=\"1\" stop-color=\"#8B5CF6\"/></linearGradient></defs>"
        + "<rect width=\"108\" height=\"108\" rx=\"26\" fill=\"url(#fpbg)\"/><circle cx=\"54\" cy=\"54\" r=\"30\" fill=\"none\" stroke=\"#28B8FF\" stroke-opacity=\".4\" stroke-width=\"2.5\"/>"
        + "<path d=\"M46 38V70L72 54Z\" fill=\"url(#fppl)\" stroke=\"#FF3B5C\" stroke-width=\"6\" stroke-linejoin=\"round\"/></svg>";
    static final String CHIP = "(()=>{if(document.getElementById('fp-native'))return;const b=document.createElement('button');b.id='fp-native';b.title='StreamHub Player';"
        + "try{b.innerHTML=" + JSONObject.quote(ICON_SVG) + "+'<span>StreamHub Player</span>'}catch(x){b.textContent='\\u25B6 StreamHub Player'}"
        + "b.style.cssText='z-index:2147483647;display:flex;align-items:center;gap:7px;padding:5px 11px 5px 6px;font:600 13px sans-serif;color:#fff;background:rgba(11,23,40,.96);border:1px solid #ff3b5c;border-radius:9px;box-shadow:0 2px 8px rgba(0,0,0,.45)';"
        + "const big=sel=>{let best=null,area=0;for(const e of document.querySelectorAll(sel)){const r=e.getBoundingClientRect();if(r.width>=160&&r.height>=90&&r.width*r.height>area){area=r.width*r.height;best=r}}return best};"
        + "const place=()=>{const r=big('video')||big('iframe');const s=b.style;"
        + "if(r){s.position='absolute';s.top=(r.top+scrollY+8)+'px';s.left=(r.left+scrollX+8)+'px';s.right='';s.transform='';s.borderRadius='8px'}"
        + "else{s.position='fixed';s.top='50%';s.left='';s.right='0';s.transform='translateY(-50%)';s.borderRadius='10px 0 0 10px'}};"
        + "place();const t=setInterval(()=>{if(!document.contains(b))clearInterval(t);else place()},1000);"
        + "b.onclick=e=>{e.stopPropagation();location.href='streamhub://open-native'};document.documentElement.appendChild(b)})()";
    private static final String WEB_BRIDGE_HOOK =
        "(function(){'use strict';" +
        "function send(name,args){args=Array.prototype.slice.call(args||[]);var m={__streamhubBridge:1,name:name,args:args,token:window.__streamhubNativeToken||'',page:location.href};" +
        "if(window===top){try{if(m.token&&window.StreamHubNativeBridge)window.StreamHubNativeBridge.postMessage(JSON.stringify(m));}catch(e){}}" +
        "else{try{parent.postMessage(m,'*');}catch(e){}}}" +
        "window.AnantPlay={" +
        "servers:function(){send('servers',arguments);},subtitle:function(){send('subtitle',arguments);}," +
        "html5:function(){send('html5',arguments);},stream:function(){send('stream',arguments);}," +
        "episodeFound:function(){send('episodeFound',arguments);},scanDone:function(){send('scanDone',arguments);}," +
        "searched:function(){send('searched',arguments);},picked:function(){send('picked',arguments);}," +
        "poster:function(){send('poster',arguments);},videoPlaying:function(){send('videoPlaying',arguments);}" +
        "};" +
        "addEventListener('message',function(e){var m=e.data;" +
        "var child=false;for(var i=0;i<window.frames.length;i++)if(e.source===window.frames[i]){child=true;break;}if(!child)return;" +
        "if(m&&m.__streamhubBlobName===1){if(typeof m.id!=='string'||m.id.length>2048||typeof m.fileName!=='string'||m.fileName.length>512)return;" +
        "if(window!==top){try{parent.postMessage(m,'*');}catch(x){}return;}" +
        "var bn={__streamhubBridge:1,name:'blobName',args:[m.id,m.fileName],token:window.__streamhubNativeToken||'',page:location.href};" +
        "try{if(bn.token&&window.StreamHubNativeBridge)window.StreamHubNativeBridge.postMessage(JSON.stringify(bn));}catch(x){}return;}" +
        "if(m&&m.__streamhubBlob===1){if(typeof m.id!=='string'||m.id.length>2048||typeof m.chunk!=='string'||m.chunk.length>32768)return;" +
        "if(window!==top){try{parent.postMessage(m,'*');}catch(x){}return;}" +
        "var blobArgs=[m.id,m.index,m.total,m.chunk];if(typeof m.fileName==='string'&&m.fileName.length<=512)blobArgs.push(m.fileName);" +
        "var bm={__streamhubBridge:1,name:'blobChunk',args:blobArgs,token:window.__streamhubNativeToken||'',page:location.href};" +
        "try{if(bm.token&&window.StreamHubNativeBridge)window.StreamHubNativeBridge.postMessage(JSON.stringify(bm));}catch(x){}return;}" +
        "if(!m||m.__streamhubBridge!==1||!Array.isArray(m.args))return;" +
        "if(['stream','subtitle','html5','xdramaFrame'].indexOf(m.name)<0)return;" +
        "if(window!==top){try{parent.postMessage(m,'*');}catch(x){}return;}" +
        "m.token=window.__streamhubNativeToken||'';m.page=location.href;try{if(m.token&&window.StreamHubNativeBridge)window.StreamHubNativeBridge.postMessage(JSON.stringify(m));}catch(x){}" +
        "},true);" +
        "})();";
    // Remember <a download="name"> so blob downloads keep the page's filename
    static final String DL_HOOK = "if(!window.__wl){window.__wl=1;const remember=a=>{if(!a)return;window.__dl=a.download||'';"
        + "window.__dlText=(a.getAttribute('data-filename')||a.getAttribute('title')||a.getAttribute('aria-label')||a.innerText||a.textContent||'').trim();"
        + "window.__dlUrl=a.href||''};const c=HTMLAnchorElement.prototype.click;"
        + "HTMLAnchorElement.prototype.click=function(){remember(this);return c.call(this)};"
        + "addEventListener('click',e=>{const a=e.target.closest&&e.target.closest('a');if(a)remember(a)},true);"
        // On any click, report the TMDB artwork of what was clicked (its card, or the hero it sits in), because
        // player pages often only carry the site logo
        + "const tm=s=>/image\\.tmdb\\.org|\\/t\\/p\\//.test(s);addEventListener('click',e=>{let src='';"
        + "for(let el=e.target,i=0;el&&el.querySelector&&i<6&&!src;el=el.parentElement,i++){const im=[...el.querySelectorAll('img')].find(m=>tm(m.currentSrc||m.src));"
        + "if(im)src=im.currentSrc||im.src;else{const u=/url\\([\"']?([^\"')]+)/.exec(getComputedStyle(el).backgroundImage);if(u&&tm(u[1]))src=u[1]}}"
        + "if(!src){let best=0;for(const m of document.images){const r=m.getBoundingClientRect(),s2=m.currentSrc||m.src;"
        + "if(tm(s2)&&r.bottom>0&&r.top<innerHeight&&r.width*r.height>best){best=r.width*r.height;src=s2}}}"
        + "if(src)AnantPlay.poster(new URL(src,location.href).href)},true)}";
    // Page title and its poster for Continue watching: a TMDB poster/backdrop (what these sites use) wins,
    // then the biggest picture or CSS background on screen, then og:image
    static final String CAPTURE = "(()=>{const m=n=>(document.querySelector(`meta[property=\"${n}\"],meta[name=\"${n}\"]`)||{}).content||'';"
        + "let img='',best=0;const consider=(s,r)=>{if(!/^https?:/.test(s)||r.width<120||r.height<80)return;"
        + "const a=r.width*r.height*(/image\\.tmdb\\.org|\\/t\\/p\\//.test(s)?20:1);if(a>best){best=a;img=s}};"
        + "for(const i of document.images)consider(i.currentSrc||i.src,i.getBoundingClientRect());"
        + "for(const e of document.querySelectorAll('[style*=background]')){const u=/url\\([\"']?([^\"')]+)/.exec(e.style.backgroundImage||'');if(u)consider(new URL(u[1],location.href).href,e.getBoundingClientRect())}"
        + "const og=m('og:image')||m('twitter:image');if(og&&/tmdb/.test(og)&&!/tmdb/.test(img))img=og;"
        + "return JSON.stringify({title:document.title||m('og:title'),image:img||og})})()";

    WebView web;
    TextView nativePlayButton;
    ProgressBar progress;
    TextView status;
    String site, siteUrl;
    volatile String lastClicked, lastPoster;
    volatile long lastPosterAt;
    volatile long lastClickedAt;
    // Native hand-off is allowed only shortly after an actual touch/key interaction with the WebView.
    volatile long userGestureAt;
    ValueCallback<Uri[]> fileCb;
    WebChromeClient.FileChooserParams fileParams;
    WebView fileWeb;
    String fileUrl;
    int fileNavigationGeneration, fileEpisodeGeneration, pageEpisodeGeneration;
    PendingDownload pendingDownload;
    private boolean storagePermissionRequestActive, storagePermissionResultReady, storagePermissionGranted;
    private boolean blobCaptureEnabled;
    private static final int MAX_CAPTURED_BLOB_BYTES = 30 * 1024 * 1024;
    private static final int MAX_BLOB_CHUNK_CHARS = 32768;
    private final Map<String, BlobChunkTransfer> blobChunkTransfers = new HashMap<>();
    private final Map<String, byte[]> capturedSubtitleBlobs = new java.util.LinkedHashMap<>();
    private final Map<String, String> capturedSubtitleBlobNames = new java.util.LinkedHashMap<>();
    private final Map<String, PendingDownload> pendingBlobDownloads = new HashMap<>();
    private final Map<String, String> pendingBlobDownloadNames = new HashMap<>();

    private static final class BlobChunkTransfer {
        final StringBuilder encoded = new StringBuilder();
        final int total;
        int next;
        String fileName = "";
        long touchedAt = SystemClock.uptimeMillis();
        BlobChunkTransfer(int count) { total = count; }
    }

    final class PendingDownload {
        final WebView expectedWeb;
        final int navigation, episode;
        final String pageUrl, url, ua, disposition, mime;
        final long length;
        PendingDownload(WebView view, int nav, int ep, String page, String target, String agent,
                String contentDisposition, String contentType, long contentLength) {
            expectedWeb = view; navigation = nav; episode = ep; pageUrl = page;
            url = target; ua = agent; disposition = contentDisposition; mime = contentType; length = contentLength;
        }
        boolean active() {
            return pageContextActive(expectedWeb, navigation, episode, pageUrl);
        }
    }
    Uri[] pendingFileUris;
    boolean pendingFileResultReady;
    final List<PendingPageDialog> pageDialogs = new ArrayList<>();
    final List<WebView> popupProbes = new ArrayList<>();
    final List<Runnable> popupCallbacks = new ArrayList<>();
    // Delayed page-capture work belongs to this Activity and is canceled when its page/lifecycle changes.
    final List<Runnable> captureCallbacks = new ArrayList<>();
    // Page actions are shorter-lived than capture work: cancel them on navigation, pause and teardown.
    final List<PageAction> pageActionCallbacks = new ArrayList<>();
    View fullscreen;
    WebChromeClient.CustomViewCallback fullscreenCb;
    String spatnav;
    Pointer pointer;
    final Sniffer sniffer = new Sniffer(this::onSeen, this::onStream);
    private int xdramaDiagNavigation = -1, xdramaDiagRequestCount;
    private volatile boolean xdramaDiagPage;
    private final Object xdramaDiagLock = new Object();
    private final StringBuilder xdramaDiagReport = new StringBuilder();
    private String xdramaFrameLatest = "";
    private String xdramaFrameMedia = "";
    private boolean xdramaDiagReportShown;
    volatile boolean resumed, destroying;
    volatile int episodeRequestGeneration, navigationGeneration;
    String bridgeToken = "", bridgeUrl = "";
    int bridgeTokenSnifferGeneration = -1;
    // The native player lists these (found on the page when a stream starts) and asks us to press one
    static WebActivity active;
    final java.util.Map<String, String[]> servers = new java.util.LinkedHashMap<>(), qualities = new java.util.LinkedHashMap<>(), audios = new java.util.LinkedHashMap<>();
    String audiosAt;   // the page the Sub / Dub list belongs to
    String audioNoop = "";   // the language a press changed nothing for here: the site keeps it from episode to episode, so the next ones skip the press
    String audioTriedAt = "";   // the page address the remembered Sub / Dub pick was last applied on
    String pendingServer;
    int[] pendingEpisode;      // {season, episode} picked in the player's Episodes list, opened when the page is back
    private static final String STATE_WEBVIEW = "streamhub.webview.state";
    private Bundle pendingWebRestoreState;
    private String initialPageUrl;
    private boolean initialRouteReady, initialPageStarted, pageReady, deferredPageFinished;
    private String deferredPageFinishedUrl;
    private int deferredPageFinishedNavigation;
    private boolean episodeResolutionPending, episodeResolutionResume;
    private int episodeResolutionSeason, episodeResolutionNumber;
    private String episodeResolutionFallback;
    private boolean awaitingPlayerResult, pendingPlayerResult, pendingPlayerResume;
    private String playerReturnUrl;
    private int playerReturnSeason, playerReturnEpisode;
    View opening;              // the backdrop (poster, title, what the app is doing now) while it drives the page
    TextView openingText;
    GifView openingGif;        // the cats (Settings, Loading screen), null for the spinner
    boolean pageError;         // the page just loaded was an error page
    boolean okOnScreen;        // an OK press began while the backdrop was up: its release takes the backdrop down
    boolean dismissed;         // you looked at the page (or it gave up, or the player took over): the backdrop stays down until the app starts something new
    Runnable openingGiveUp = () -> { };   // never null: Handler.removeCallbacks(null) would drop every message without a callback
    String openingGiveUpNote;
    boolean openingFailurePending;
    int[] episodeAfterLoad;    // the episode to press on the page once it has loaded (a site without an episode address)
    boolean playAfterLoad;     // an episode page opened from the app: press its Play once it has loaded
    volatile boolean episodeFound;
    boolean holdForEpisode;    // the page plays its first episode by itself while ours is being picked: don't hand that one over
    Catalog.Title show;        // the series or anime being watched (from the catalog, or found by the player from the page's title)
    volatile boolean scanDone;
    // Title to type into the site's own search box (set when you tap Watch on a movie or episode); cleared once typed
    volatile String pendingQuery;
    volatile String pendingPick;   // searched for this title: press it among the results when they come (cleared once pressed)
    int searchTries;

    static Intent open(Context c, String site, String siteUrl, String url) {
        return new Intent(c, WebActivity.class).putExtra("site", site).putExtra("siteUrl", siteUrl).putExtra("url", url);
    }

    final Runnable capture = () -> {
        final WebView expectedWeb = web;
        if (!webCallbackActive(expectedWeb)) return;
        final int expectedNavigation = navigationGeneration;
        final String expectedUrl = expectedWeb.getUrl();
        expectedWeb.evaluateJavascript(CAPTURE, json -> {
        if (!webCallbackActive(expectedWeb) || navigationGeneration != expectedNavigation
                || !java.util.Objects.equals(expectedUrl, expectedWeb.getUrl())) return;
        try {
            JSONObject o = new JSONObject(new JSONArray("[" + json + "]").getString(0));
            String image = o.optString("image");
            if (!History.isTmdb(image) && lastPoster != null && SystemClock.uptimeMillis() - lastPosterAt < 180000) image = lastPoster;
            // Opened from the catalog: its poster, while the page is that title (some sites have none of their own)
            String name = getIntent().getStringExtra("name"), poster = getIntent().getStringExtra("poster");
            if (!History.isTmdb(image) && name != null && poster != null && poster.startsWith("http")
                && History.same(History.titleOf(o.optString("title"), site)).equals(History.same(name))) image = poster;
            Intent pageIntent = getIntent();
            String catalogId = History.catalogId(pageIntent.getStringExtra("imdb"), pageIntent.getStringExtra("tmdb"),
                pageIntent.getStringExtra("historyCatalogId"));
            String pageTitle = History.withEpisode(o.optString("title"), pageIntent.getIntExtra("season", 0),
                pageIntent.getIntExtra("episode", 0));
            History.record(site, siteUrl, expectedUrl, pageTitle, image, catalogId);
        } catch (Exception ignored) { }
        });
    };

    final WebChromeClient chrome = new WebChromeClient() {
        @Override public void onProgressChanged(WebView v, int p) {
            if (!webCallbackActive(v) || !resumed || progress == null) return;
            progress.setProgress(p);
            progress.setVisibility(p < 100 ? View.VISIBLE : View.GONE);
        }

        @Override public void onReceivedTitle(WebView v, String title) {
            if (!webCallbackActive(v) || !resumed || !java.util.Objects.equals(v.getUrl(), web.getUrl())) return;
            scheduleCapture(v);
        }

        @Override public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
            if (!webCallbackActive(v) || !resumed || cb == null || p == null) {
                if (cb != null) cb.onReceiveValue(null);
                return true;
            }
            cancelFileChooser();
            fileCb = cb;
            fileParams = p;
            fileWeb = v;
            fileUrl = v.getUrl();
            fileNavigationGeneration = navigationGeneration;
            fileEpisodeGeneration = pageEpisodeGeneration;
            openChooser();
            return true;
        }

        // A streaming app has no use for location, camera or microphone: sites asking for them are told no
        @Override public void onGeolocationPermissionsShowPrompt(String origin, GeolocationPermissions.Callback cb) {
            cb.invoke(origin, false, false);
        }

        @Override public void onPermissionRequest(PermissionRequest r) {
            // Streaming sites may need the protected-media identifier for DRM.
            // Deny stale requests and unknown future capabilities by default.
            WebView v = web;
            if (!webCallbackActive(v) || !resumed || !sameOrigin(r.getOrigin().toString(), v.getUrl())) {
                r.deny();
                return;
            }
            List<String> ok = new ArrayList<>();
            for (String res : r.getResources())
                if (PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID.equals(res)) ok.add(res);
            if (ok.isEmpty()) r.deny(); else r.grant(ok.toArray(new String[0]));
        }

        // JS dialogs are bound to the exact page and are canceled on navigation/pause/teardown.
        @Override public boolean onJsAlert(WebView v, String url, String message, JsResult r) {
            PendingPageDialog pending = newPageDialog(v, url, r::cancel,
                new AlertDialog.Builder(WebActivity.this).setMessage(message).create());
            if (pending == null) return true;
            pending.dialog.setButton(DialogInterface.BUTTON_POSITIVE, getString(android.R.string.ok),
                (d, w) -> { if (pending.resolve()) r.confirm(); });
            pending.show();
            return true;
        }

        @Override public boolean onJsConfirm(WebView v, String url, String message, JsResult r) {
            PendingPageDialog pending = newPageDialog(v, url, r::cancel,
                new AlertDialog.Builder(WebActivity.this).setMessage(message).create());
            if (pending == null) return true;
            pending.dialog.setButton(DialogInterface.BUTTON_POSITIVE, getString(android.R.string.ok),
                (d, w) -> { if (pending.resolve()) r.confirm(); });
            pending.dialog.setButton(DialogInterface.BUTTON_NEGATIVE, getString(android.R.string.cancel),
                (d, w) -> pending.cancel());
            pending.show();
            return true;
        }

        @Override public boolean onJsPrompt(WebView v, String url, String message, String def, JsPromptResult r) {
            EditText in = field(WebActivity.this, "", InputType.TYPE_CLASS_TEXT);
            in.setText(def);
            PendingPageDialog pending = newPageDialog(v, url, r::cancel,
                new AlertDialog.Builder(WebActivity.this).setMessage(message).setView(box(WebActivity.this, in)).create());
            if (pending == null) return true;
            pending.dialog.setButton(DialogInterface.BUTTON_POSITIVE, getString(android.R.string.ok),
                (d, w) -> { if (pending.resolve()) r.confirm(in.getText().toString()); });
            pending.dialog.setButton(DialogInterface.BUTTON_NEGATIVE, getString(android.R.string.cancel),
                (d, w) -> pending.cancel());
            pending.show();
            return true;
        }

        @Override public boolean onJsBeforeUnload(WebView v, String url, String message, JsResult r) {
            if (webCallbackActive(v) && resumed && samePage(v, url)) r.confirm(); else r.cancel();
            return true;
        }

        // Pop-ups (sports sites open their channels this way): the new window's address is caught in a throwaway WebView,
        // then dropped when it looks like an ad (see popupIsAd) and otherwise opened in this view, so Back comes back here
        @Override public boolean onCreateWindow(WebView v, boolean dialog, boolean gesture, Message msg) {
            if (!webCallbackActive(v) || !resumed) return false;
            final int expectedNavigation = navigationGeneration, expectedEpisode = episodeRequestGeneration;
            final String expectedPage = v.getUrl();
            String link = clickedLink();
            if (gesture && link != null && sameSite(link, v.getUrl())) { openHere(v, link); return false; }
            if (!gesture) { toast(App.t(R.string.web_popup_blocked)); return false; }
            long asked = SystemClock.uptimeMillis();
            WebView probe = new WebView(WebActivity.this);
            popupProbes.add(probe);
            boolean[] state = {false, false};   // decided, destroyed
            Runnable dispose = () -> {
                if (!state[1]) {
                    state[1] = true;
                    popupProbes.remove(probe);
                    try { probe.stopLoading(); probe.setWebViewClient(null); probe.destroy(); } catch (Exception ignored) { }
                }
            };
            java.util.function.BooleanSupplier currentPopup = () ->
                pageContextActive(v, expectedNavigation, expectedEpisode, expectedPage);
            probe.setWebViewClient(new WebViewClient() {
                void decide(String url) {
                    if (!currentPopup.getAsBoolean()) { dispose.run(); return; }
                    if (state[0] || url == null || url.startsWith("about:")) return;   // window.open() then a later address
                    state[0] = true;
                    App.main.post(dispose);
                    // Wait a moment: if the same click also moves this page, the pop-up was the ad
                    postPopupCallback(() -> {
                        if (!currentPopup.getAsBoolean()) { dispose.run(); return; }
                        boolean ad = popupIsAd(url, asked, link);
                        android.util.Log.i("web", "pop-up " + (ad ? "dropped " : "opened here ") + url);
                        if (!ad) { openHere(v, url); return; }
                        toast(App.t(R.string.web_popup_blocked));
                        // A pop-under also swallows the tap: open the link that was tapped (unless the page already went somewhere)
                        if (link != null && link.matches("(?i)https?://.+") && mainNavAt <= asked - 800 && !link.equals(v.getUrl())
                            && !(AdBlock.enabled() && AdBlock.blocked(String.valueOf(Uri.parse(link).getHost())))) {
                            android.util.Log.i("web", "tapped link opened instead " + link);
                            openHere(v, link);
                        }
                    }, Math.max(0, 700 - (SystemClock.uptimeMillis() - asked)));
                }

                @Override public boolean shouldOverrideUrlLoading(WebView w, WebResourceRequest r) { decide(r.getUrl().toString()); return true; }

                @Override public void onPageStarted(WebView w, String url, Bitmap f) { decide(url); w.stopLoading(); }
            });
            // A window that never gets a real address (about:blank only) is dropped
            postPopupCallback(() -> {
                if (!currentPopup.getAsBoolean()) { dispose.run(); return; }
                if (!state[0]) { state[0] = true; toast(App.t(R.string.web_popup_blocked)); }
                dispose.run();
            }, 4000);
            ((WebView.WebViewTransport) msg.obj).setWebView(probe);
            msg.sendToTarget();
            return true;
        }

        // WebView draws a gray play-icon poster on <video> by default; Chrome shows nothing
        @Override public Bitmap getDefaultVideoPoster() {
            return Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
        }

        @Override public void onShowCustomView(View v, CustomViewCallback cb) {
            if (!webCallbackActive(web) || !resumed) { cb.onCustomViewHidden(); return; }
            if (fullscreen != null) { cb.onCustomViewHidden(); return; }
            fullscreen = v;
            fullscreenCb = cb;
            v.setBackgroundColor(Color.BLACK);
            decor().addView(v, new FrameLayout.LayoutParams(-1, -1));
            if (pointer != null) pointer.raise();
            decor().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        }

        @Override public void onHideCustomView() {
            if (fullscreen == null) return;
            View old = fullscreen;
            CustomViewCallback callback = fullscreenCb;
            fullscreen = null;
            fullscreenCb = null;
            try { decor().removeView(old); } catch (Exception ignored) { }
            if (!isFinishing() && !isDestroyed()) decor().setSystemUiVisibility(0);
            if (callback != null) callback.onCustomViewHidden();
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        active = this;
        site = getIntent().getStringExtra("site");
        siteUrl = getIntent().getStringExtra("siteUrl");
        pendingQuery = getIntent().getStringExtra("q");
        pendingPick = pendingQuery;
        pendingServer = getIntent().getStringExtra("streamhub_pending_server");
        if (state != null) {
            pendingWebRestoreState = state.getBundle(STATE_WEBVIEW);
            pendingQuery = state.getString("streamhub_pending_query");
            pendingPick = state.getString("streamhub_pending_pick");
            searchTries = state.getInt("streamhub_search_tries", 0);
            pageError = state.getBoolean("streamhub_page_error", false);
            dismissed = state.getBoolean("streamhub_dismissed", false);
            scanGen = state.getInt("streamhub_scan_generation", 0);
            listsGen = state.getInt("streamhub_lists_generation", 0);
            audiosAt = state.getString("streamhub_audios_at");
            restoreChoices(servers, state.getString("streamhub_servers"));
            restoreChoices(qualities, state.getString("streamhub_qualities"));
            restoreChoices(audios, state.getString("streamhub_audios"));
            episodeResolutionPending = state.getBoolean("streamhub_episode_resolution_pending", false);
            episodeResolutionResume = episodeResolutionPending;
            episodeResolutionSeason = state.getInt("streamhub_episode_resolution_season", 0);
            episodeResolutionNumber = state.getInt("streamhub_episode_resolution_number", 0);
            episodeResolutionFallback = state.getString("streamhub_episode_resolution_fallback");
            episodeAfterLoad = state.getIntArray("streamhub_episode_after_load");
            holdForEpisode = state.getBoolean("streamhub_hold_for_episode", false);
            awaitingPlayerResult = state.getBoolean("streamhub_awaiting_player_result", false);
            pendingPlayerResult = state.getBoolean("streamhub_pending_player_result", false);
            pendingPlayerResume = state.getBoolean("streamhub_pending_player_resume", false);
            playerReturnUrl = state.getString("streamhub_player_return_url");
            playerReturnSeason = state.getInt("streamhub_player_return_season", 0);
            playerReturnEpisode = state.getInt("streamhub_player_return_episode", 0);
        }
        int pendingSeason = getIntent().getIntExtra("streamhub_pending_season", 0);
        int pendingEpisodeNumber = getIntent().getIntExtra("streamhub_pending_episode", 0);
        if (pendingSeason > 0 && pendingEpisodeNumber > 0)
            pendingEpisode = new int[]{pendingSeason, pendingEpisodeNumber};
        playAfterLoad = getIntent().getBooleanExtra("play", false);   // the title's own page, opened from the catalog
        String imdb = getIntent().getStringExtra("imdb");
        if (imdb != null && !imdb.isEmpty()) {
            show = new Catalog.Title();
            show.id = imdb;
            show.type = getIntent().getBooleanExtra("series", false) ? "series" : "movie";
            show.name = String.valueOf(getIntent().getStringExtra("name"));
            show.tmdb = String.valueOf(getIntent().getStringExtra("tmdb")).replace("null", "");
            show.anime = getIntent().getBooleanExtra("anime", false);
        }

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Home.BG);
        // Application context on purpose: Android's UiModeManager (which Chromium asks for) keeps whatever context it
        // was created from alive forever, and an activity context would leak the whole screen on every site visit.
        // Dialogs the page triggers are shown by our own client below, on this activity.
        web = new WebView(new android.view.ContextThemeWrapper(getApplicationContext(), R.style.AppTheme));
        web.setOnTouchListener((view, event) -> {
            if (event.getActionMasked() == android.view.MotionEvent.ACTION_DOWN)
                userGestureAt = SystemClock.uptimeMillis();
            return false;
        });
        FrameLayout.LayoutParams wl = new FrameLayout.LayoutParams(-1, -1);
        // Settings, Address bar: the page's address on top; tap it (or click it with the cursor) to type another one
        if (App.prefs.getBoolean("urlbar", false)) {
            urlBar = new TextView(this);
            urlBar.setSingleLine(true);
            urlBar.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            urlBar.setTextColor(Home.TEXT);
            urlBar.setTextSize(App.tv ? 13 : 12);
            urlBar.setGravity(Gravity.CENTER_VERTICAL);
            int h = Home.dp(this, App.tv ? 30 : 28), pad = Home.dp(this, 10);   // slim: the page keeps the room
            urlBar.setPadding(pad, 0, pad, 0);
            urlBar.setBackgroundColor(Home.CARD);
            urlBar.setOnClickListener(v -> editAddress());
            urlBar.setText(getIntent().getStringExtra("url"));   // until the page reports where it really is
            root.addView(urlBar, new FrameLayout.LayoutParams(-1, h, Gravity.TOP));
            wl.topMargin = h;
        }
        root.addView(web, wl);
        if (subtitleReturnMode() && "SubtitleCat".equalsIgnoreCase(getIntent().getStringExtra("site"))) {
            subtitleCatAction = new TextView(this);
            subtitleCatAction.setText("SubtitleCat  ⋮");
            subtitleCatAction.setTextColor(Color.WHITE);
            subtitleCatAction.setTextSize(12);
            subtitleCatAction.setGravity(Gravity.CENTER);
            subtitleCatAction.setPadding(Home.dp(this, 12), Home.dp(this, 7), Home.dp(this, 12), Home.dp(this, 7));
            android.graphics.drawable.GradientDrawable subtitleCatBg = new android.graphics.drawable.GradientDrawable();
            subtitleCatBg.setColor(Color.rgb(20, 75, 110));
            subtitleCatBg.setCornerRadius(Home.dp(this, 18));
            subtitleCatAction.setBackground(subtitleCatBg);
            subtitleCatAction.setElevation(Home.dp(this, 6));
            subtitleCatAction.setOnClickListener(v -> showSubtitleCatActions());
            FrameLayout.LayoutParams subtitleCatLp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
            subtitleCatLp.topMargin = Home.dp(this, App.prefs.getBoolean("urlbar", false) ? 36 : 10);
            subtitleCatLp.rightMargin = Home.dp(this, 10);
            root.addView(subtitleCatAction, subtitleCatLp);
            FloatingButtonDrag.attach(subtitleCatAction, root, "subtitlecat_action");
        }
        // Keep a compact icon-only fallback action. The in-page chip already carries
        // Keep a compact icon-only fallback action. The in-page chip already carries
        // the player label; a wide text banner covered site controls and video content.
        nativePlayButton = new TextView(this);
        nativePlayButton.setText("▶");
        nativePlayButton.setContentDescription("StreamHub Player");
        nativePlayButton.setTextColor(Color.WHITE);
        nativePlayButton.setTextSize(21);
        nativePlayButton.setTypeface(null, Typeface.BOLD);
        nativePlayButton.setGravity(Gravity.CENTER);
        nativePlayButton.setPadding(0, 0, 0, 0);
        android.graphics.drawable.GradientDrawable playBg = new android.graphics.drawable.GradientDrawable();
        playBg.setColor(Color.rgb(20, 75, 110));
        playBg.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        nativePlayButton.setBackground(playBg);
        nativePlayButton.setElevation(Home.dp(this, 5));
        nativePlayButton.setVisibility(View.GONE);
        nativePlayButton.setOnClickListener(v -> playNative());
        int playSize = Home.dp(this, 46);
        FrameLayout.LayoutParams playLp = new FrameLayout.LayoutParams(playSize, playSize,
            Gravity.BOTTOM | Gravity.END);
        playLp.bottomMargin = Home.dp(this, 18);
        playLp.rightMargin = Home.dp(this, 14);
        root.addView(nativePlayButton, playLp);
        // Let the user move the StreamHub Player shortcut away from website controls
        // (notably the embedded player's fullscreen button); persist its position.
        FloatingButtonDrag.attach(nativePlayButton, root, "streamhub_player");
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setProgressTintList(ColorStateList.valueOf(Home.ACCENT));
        FrameLayout.LayoutParams pl = new FrameLayout.LayoutParams(-1, Home.dp(this, 4), Gravity.TOP);
        pl.topMargin = wl.topMargin;   // under the address bar when there is one
        root.addView(progress, pl);
        status = new TextView(this);
        status.setTextColor(Color.WHITE);
        status.setTextSize(18);
        status.setGravity(Gravity.CENTER);
        root.addView(status, new FrameLayout.LayoutParams(-1, -1));
        // The backdrop while the app drives the page (load, search, episode, play): the page flashing through its screens is not for watching
        LinearLayout wait = new LinearLayout(this);
        wait.setOrientation(LinearLayout.VERTICAL);
        wait.setGravity(Gravity.CENTER);
        wait.setBackgroundColor((Home.BG & 0xFFFFFF) | 0xCC000000);   // translucent: the page is faintly there
        wait.setClickable(true);   // a tap shows the page (and the touches don't reach it meanwhile)
        wait.setOnClickListener(v -> hideOpening());
        String name = getIntent().getStringExtra("name");
        TextView head = new TextView(this);
        head.setTextColor(Home.TEXT);
        head.setTextSize(App.tv ? 24 : 20);
        head.setTypeface(null, android.graphics.Typeface.BOLD);
        head.setGravity(Gravity.CENTER);
        head.setPadding(Home.dp(this, 24), 0, Home.dp(this, 24), Home.dp(this, 20));
        head.setText(name == null || name.isEmpty() ? String.valueOf(site) : name);
        wait.addView(head);
        View spin = new Home.Spinner(this);   // until the picture of the state is here, or always without the cats
        wait.addView(spin, new LinearLayout.LayoutParams(Home.dp(this, 44), Home.dp(this, 44)));
        if (GifView.on()) {
            openingGif = new GifView(this, spin);
            int box = Home.dp(this, App.tv ? 190 : 140);   // every cat the same square, whatever the picture's shape
            wait.addView(openingGif, new LinearLayout.LayoutParams(box, box));
        }
        openingText = new TextView(this);
        openingText.setTextColor(Home.TEXT);
        openingText.setTextSize(App.tv ? 20 : 17);
        openingText.setGravity(Gravity.CENTER);
        openingText.setPadding(Home.dp(this, 24), Home.dp(this, 16), Home.dp(this, 24), Home.dp(this, 4));
        wait.addView(openingText);
        TextView hint = new TextView(this);
        hint.setTextColor(Home.MUTED);
        hint.setTextSize(App.tv ? 15 : 13);
        hint.setText(App.t(R.string.web_opening_hint));
        hint.setGravity(Gravity.CENTER);
        wait.addView(hint);
        wait.setVisibility(View.GONE);
        opening = wait;
        root.addView(wait, new FrameLayout.LayoutParams(-1, -1));
        // Anything the app drives from the start (the title's own page, a search for it, an episode) is behind the backdrop from the first frame
        if (playAfterLoad || pendingQuery != null || (show != null && show.series() && getIntent().getIntExtra("episode", 0) > 0))
            step(App.t(Warp.state == Warp.State.CONNECTING ? R.string.web_connecting_warp : R.string.web_step_loading), null);
        if (!App.tv) {
            addHomeButton(root);   // top right, where the player has it too
            addRefreshButton(root); // reload the current website page
            addCatalogScanButton(root);   // scan the currently open website page into its local catalog
            addCurrentPageButton(root);   // add the directly opened movie page as a website source
        }
        setContentView(root);
        // 90/120 Hz phones would repaint an animated page twice as often for no visible gain: ask for 60 (less heat)
        android.view.WindowManager.LayoutParams wp = getWindow().getAttributes();
        wp.preferredRefreshRate = 60f;
        getWindow().setAttributes(wp);
        if (App.tv) pointer = new Pointer(this, new Pointer.Host() {
            @Override public View target() { return fullscreen != null ? fullscreen : web; }
            @Override public WebView web() { return web; }
            @Override public boolean deliver(KeyEvent e) { return WebActivity.super.dispatchKeyEvent(e); }
            @Override public boolean tapAt(float x, float y) {
                if (urlBar == null || fullscreen != null) return false;
                int[] at = new int[2];
                urlBar.getLocationInWindow(at);
                if (x < at[0] || y < at[1] || x > at[0] + urlBar.getWidth() || y > at[1] + urlBar.getHeight()) return false;
                editAddress();
                return true;
            }
        });
        if (pointer != null && pointer.on && !App.prefs.getBoolean("pointerHint", false)) {
            App.prefs.edit().putBoolean("pointerHint", true).apply();
            Toast.makeText(this, App.t(R.string.web_cursor_hint), Toast.LENGTH_LONG).show();
        }

        WebSettings s = web.getSettings();
        // These pages are untrusted Internet content. JavaScript remains enabled for playback,
        // but pages must not be able to read app-private files or content-provider URIs.
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setAllowFileAccessFromFileURLs(false);
        s.setAllowUniversalAccessFromFileURLs(false);
        if (Build.VERSION.SDK_INT >= 26) s.setSafeBrowsingEnabled(true);
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setSupportMultipleWindows(true);
        // Only in the emulator test build (it is marked debuggable): lets Chrome DevTools attach to the page
        if ((getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) WebView.setWebContentsDebuggingEnabled(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        // Dark pages: API 29-32 force dark, 33+ algorithmic darkening (needs the dark AppTheme on the WebView's context, see below)
        if (android.os.Build.VERSION.SDK_INT >= 33) s.setAlgorithmicDarkeningAllowed(true);
        else if (android.os.Build.VERSION.SDK_INT >= 29) s.setForceDark(WebSettings.FORCE_DARK_ON);
        // Look like plain Chrome so sites don't block the embedded browser
        s.setUserAgentString(s.getUserAgentString().replace("; wv", "").replace(" Version/4.0", ""));
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);

        web.setWebViewClient(new WebViewClient() {
            // Redirect ads: leaving the site needs a real click on a link to it; script jumps are blocked
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                String url = r.getUrl().toString(), link = clickedLink();
                String scheme = String.valueOf(r.getUrl().getScheme()).toLowerCase();
                // In Zimubaba return mode, a directly opened subtitle file is a hand-off, not a page to render as text.
                if (r.isForMainFrame() && subtitleReturnMode() && hasSubtitleExtension(url)) {
                    download(url, v.getSettings().getUserAgentString(), "", "application/octet-stream", -1L);
                    return true;
                }
                if ("streamhub".equals(scheme)) {
                    if (r.isForMainFrame() && "open-native".equalsIgnoreCase(r.getUrl().getHost())
                            && SystemClock.uptimeMillis() - userGestureAt <= 3000L)
                        playNative();
                    return true;
                }
                if (scheme.matches("about|data|blob|javascript")) return false;
                if (scheme.matches("https?")) {
                    String host = r.getUrl().getHost();
                    // senvarasa's track endpoint is used as a playback handoff by some website embeds.
                    // Let this exact host navigate instead of treating it as an unwanted external redirect.
                    boolean playbackHandoff = host != null && (host.equalsIgnoreCase("track.senvarasa.com")
                        || host.toLowerCase(java.util.Locale.ROOT).endsWith(".track.senvarasa.com"));
                    if (playbackHandoff || !r.isForMainFrame() || r.isRedirect() || sameSite(url, v.getUrl()) || sameSite(url, link)) return false;
                    toast(App.t(R.string.web_blocked, host));
                } else if (url.equals(link)) {
                    openExternal(url);
                } else {
                    toast(App.t(R.string.web_blocked_link, scheme));
                }
                return true;
            }

            @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                final int requestNavigation = navigationGeneration;
                final int requestEpisode = episodeRequestGeneration;
                final int requestSnifferGeneration = sniffer.generation();
                String requestUrl = r.getUrl().toString();
                logXDramaRequest(r);
                String requestScheme = String.valueOf(r.getUrl().getScheme()).toLowerCase(java.util.Locale.ROOT);
                if (requestScheme.equals("http") || requestScheme.equals("https")) {
                    try { NuvioNetworkGuard.validate(new java.net.URL(requestUrl)); }
                    catch (Exception blockedPrivateDestination) {
                        android.util.Log.w("WebActivity", "Blocked private/LAN WebView request: " + r.getUrl().getHost());
                        return new WebResourceResponse("text/plain", "utf-8", new ByteArrayInputStream(new byte[0]));
                    }
                }
                if (!destroying && v == web && requestNavigation == navigationGeneration
                        && requestEpisode == episodeRequestGeneration) {
                    if (!r.isForMainFrame())
                        sniffer.captureAuthorization(requestUrl, r.getRequestHeaders(), requestSnifferGeneration);
                    sniffer.request(requestUrl, r.getRequestHeaders(), requestSnifferGeneration);
                }
                String host = r.getUrl().getHost();
                boolean playbackHandoff = host != null && (host.equalsIgnoreCase("track.senvarasa.com")
                    || host.toLowerCase(java.util.Locale.ROOT).endsWith(".track.senvarasa.com"));
                if (host == null || playbackHandoff || r.isForMainFrame() || !AdBlock.enabled() || !AdBlock.blocked(host) || sameSite("https://" + host, siteUrl)) return null;
                return new WebResourceResponse("text/plain", "utf-8", new ByteArrayInputStream(new byte[0]));
            }

            @Override public void onPageStarted(WebView v, String url, Bitmap f) {
                if (!webCallbackActive(v)) return;
                cancelCaptureCallbacks();
                cancelPageActionCallbacks();
                cancelOpeningGiveUp();
                if (opening != null && opening.getVisibility() == View.VISIBLE && !dismissed) {
                    openingFailurePending = false;
                    scheduleOpeningGiveUp(40000);
                }
                App.main.removeCallbacks(waitedHandoff);
                handoffWaiting = false;
                disposePopupProbes();
                navigationGeneration++;
                xdramaDiagNavigation = -1;
                xdramaDiagPage = isXDramaUrl(url);
                synchronized (xdramaDiagLock) {
                    xdramaDiagRequestCount = 0;
                    xdramaDiagReportShown = false;
                    xdramaDiagReport.setLength(0);
                    xdramaFrameLatest = "";
                    xdramaFrameMedia = "";
                    if (xdramaDiagPage) xdramaDiagReport.append("StreamHub XDrama diagnostic report\nPage: ")
                        .append(xdramaSafePath(url)).append("\n\n");
                }
                pageReady = false;
                deferredPageFinished = false;
                deferredPageFinishedUrl = null;
                pendingDownload = null;
                pendingBlobDownloads.clear();
                pendingBlobDownloadNames.clear();
                blobChunkTransfers.clear();
                capturedSubtitleBlobs.clear();
                capturedSubtitleBlobNames.clear();
                storagePermissionRequestActive = false;
                storagePermissionResultReady = false;
                storagePermissionGranted = false;
                sniffer.navigate(url);
                if (fullscreen != null) chrome.onHideCustomView();
                cancelFileChooser();
                cancelPageDialogs();
                episodeFound = false;
                bridgeUrl = url;
                rotateBridgeToken(v, url);
                mainNavAt = SystemClock.uptimeMillis();
                pageError = false;
                if (resumed && nativePlayButton != null) nativePlayButton.setVisibility(View.GONE);
            }

            @Override public void doUpdateVisitedHistory(WebView v, String url, boolean reload) {
                if (!webCallbackActive(v) || !java.util.Objects.equals(url, v.getUrl())) return;
                if (reload) {
                    // A deliberate page refresh is a new capture window, not an episode/server switch.
                    // Re-allow the same media URL so the native-player shortcut can return.
                    sniffer.reload(url);
                    rotateBridgeToken(web, url);
                } else if (!java.util.Objects.equals(bridgeUrl, url)) {
                    cancelCaptureCallbacks();
                    cancelPageActionCallbacks();
                    cancelOpeningGiveUp();
                    if (opening != null && opening.getVisibility() == View.VISIBLE && !dismissed) {
                        openingFailurePending = false;
                        scheduleOpeningGiveUp(40000);
                    }
                    App.main.removeCallbacks(waitedHandoff);
                    handoffWaiting = false;
                    disposePopupProbes();
                    navigationGeneration++;
                    sniffer.navigate(url);
                    bridgeUrl = url;
                    rotateBridgeToken(v, url);
                }
                mainNavAt = SystemClock.uptimeMillis();
                if (!Sniffer.path(url).equals(Sniffer.path(String.valueOf(audiosAt)))) { audios.clear(); servers.clear(); qualities.clear(); }   // another episode or title
                audiosAt = url;
                if (resumed && urlBar != null) urlBar.setText(url);
                sniffer.page(url);
                scheduleCapture();
            }

            @Override public void onPageFinished(WebView v, String url) {
                final int expectedNavigation = navigationGeneration;
                if (!webCallbackActive(v) || !isCurrentPage(v, url, expectedNavigation)) return;
                pageReady = true;
                if (!resumed) {
                    deferredPageFinished = true;
                    deferredPageFinishedUrl = url;
                    deferredPageFinishedNavigation = expectedNavigation;
                    return;
                }
                processPageFinished(v, url, expectedNavigation, episodeRequestGeneration);
            }

            // The page the app is driving did not load (no network, timed out, no route): say so now, not after 40 seconds. An abort is not an error (a redirect).
            @Override public void onReceivedError(WebView v, WebResourceRequest r, android.webkit.WebResourceError e) {
                final int errorNavigation = navigationGeneration;
                final int errorEpisode = episodeRequestGeneration;
                final String errorUrl = v == null ? null : v.getUrl();
                if (!webCallbackActive(v) || !r.isForMainFrame()
                        || errorUrl == null || !java.util.Objects.equals(r.getUrl().toString(), errorUrl)
                        || String.valueOf(e.getDescription()).contains("ERR_ABORTED")
                        || navigationGeneration != errorNavigation || episodeRequestGeneration != errorEpisode
                        || !java.util.Objects.equals(errorUrl, v.getUrl())) return;
                pageError = true;
                if (resumed && opening != null && opening.getVisibility() == View.VISIBLE) fail(sorry());
            }

            @SuppressWarnings("deprecation")
            @Override public void onReceivedError(WebView v, int errorCode, String description, String failingUrl) {
                if (!webCallbackActive(v) || failingUrl == null
                        || !java.util.Objects.equals(failingUrl, v.getUrl())
                        || "ERR_ABORTED".equals(description)) return;
                final int expectedNavigation = navigationGeneration, expectedEpisode = episodeRequestGeneration;
                final String expectedUrl = v.getUrl();
                if (navigationGeneration != expectedNavigation || episodeRequestGeneration != expectedEpisode
                        || !java.util.Objects.equals(expectedUrl, v.getUrl())) return;
                pageError = true;
                if (resumed && opening != null && opening.getVisibility() == View.VISIBLE) fail(sorry());
            }

            @Override public void onReceivedHttpAuthRequest(WebView v, HttpAuthHandler h, String host, String realm) {
                if (!webCallbackActive(v) || !resumed || host == null || v.getUrl() == null) { h.cancel(); return; }
                final int authNavigation = navigationGeneration, authEpisode = episodeRequestGeneration;
                final String authUrl = v.getUrl();
                httpAuth(v, h, host, realm, authNavigation, authEpisode, authUrl);
            }
        });
        web.setWebChromeClient(chrome);
        web.setDownloadListener(this::download);

        // The native bridge is exposed only in the main frame. Iframes may relay only
        // passive media metadata through postMessage; they cannot invoke native methods.
        boolean secureBridge = WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER);
        if (secureBridge) {
            WebViewCompat.addWebMessageListener(web, "StreamHubNativeBridge", Collections.singleton("*"),
                (view, message, sourceOrigin, isMainFrame, replyProxy) -> {
                    // The listener must support arbitrary streaming-site origins, but a wildcard
                    // rule is not permission to accept messages from a different/stale origin.
                    if (!webCallbackActive(view) || !isTrustedBridgeOrigin(view, sourceOrigin, isMainFrame)) return;
                    handleWebBridgeMessage(message == null ? null : message.getData(), true, view);
                });
        }

        // assets/frame.js: pauses the page's players and finds its server list, in every frame.
        // If the installed WebView provider lacks WebMessageListener, do not fall back to the
        // unsafe all-frame JavascriptInterface. The page remains usable, but native hand-off
        // metadata is disabled on that obsolete provider.
        try {
            String bridgeHook = secureBridge ? WEB_BRIDGE_HOOK : "window.AnantPlay=window.AnantPlay||{};";
            String frameHook = bridgeHook + "\nwindow.__apLate=" + Sites.lateHosts() + ";" + Sites.readAll(getAssets().open("frame.js"))
                + "\n" + Sites.readAll(getAssets().open("media_probe.js"))
                + "\n" + Sites.readAll(getAssets().open("xdrama_probe.js"));
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT))
                WebViewCompat.addDocumentStartJavaScript(web, frameHook, Collections.singleton("*"));
            if (subtitleReturnMode() && secureBridge
                    && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                String blobHook = Sites.readAll(getAssets().open("blob_capture.js"));
                if ("Zimubaba.xyz".equalsIgnoreCase(getIntent().getStringExtra("site")))
                    blobHook = "window.__streamhubZimubabaFilenameCapture=true;\n" + blobHook;
                WebViewCompat.addDocumentStartJavaScript(web, blobHook, Collections.singleton("*"));
                blobCaptureEnabled = true;
            }
        } catch (IOException ignored) { }
        if (App.tv) {
            try {
                // roles.js (what things are) goes first; spatnav.js (what to do about them) uses it
                spatnav = Sites.readAll(getAssets().open("roles.js")) + "\n" + Sites.readAll(getAssets().open("spatnav.js"));
            } catch (IOException ignored) { }
            if (spatnav != null && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT))
                WebViewCompat.addDocumentStartJavaScript(web, spatnav, Collections.singleton("*"));
        }

        initialPageUrl = getIntent().getStringExtra("url");
        if (Warp.state == Warp.State.CONNECTING) status.setText(App.t(R.string.web_connecting_warp));
        final WebView initialWeb = web;
        Warp.whenSettled(() -> {
            if (!webCallbackActive(initialWeb)) return;
            if (resumed && status != null) status.setVisibility(View.GONE);
            if (resumed && opening != null && opening.getVisibility() == View.VISIBLE)
                step(App.t(R.string.web_step_loading), null);
            if (Warp.state == Warp.State.FAILED && resumed) toast(App.t(R.string.web_warp_failed));
            Warp.route(!Warp.bypassed(siteOf(String.valueOf(Uri.parse(siteUrl).getHost()))), () -> {
                if (!webCallbackActive(initialWeb)) return;
                initialRouteReady = true;
                if (resumed) {
                    startInitialPage(initialWeb);
                    resumePageCallbacks();
                }
            });
        });
    }

    // Sites fill in the poster (og:image) a few seconds after the title, so look twice
    void scheduleCapture() { scheduleCapture(web); }

    void scheduleCapture(WebView expected) {
        if (!webCallbackActive(expected) || !resumed) return;
        final int expectedNavigation = navigationGeneration, expectedEpisode = episodeRequestGeneration;
        final String expectedUrl = expected.getUrl();
        postCapture(expected, expectedNavigation, expectedEpisode, expectedUrl, 2500);
        postCapture(expected, expectedNavigation, expectedEpisode, expectedUrl, 9000);
    }

    private void postCapture(WebView expected, int nav, int episode, String url, long delay) {
        Runnable delayed = new Runnable() {
            @Override public void run() {
                captureCallbacks.remove(this);
                if (!pageContextActive(expected, nav, episode, url)) return;
                capture.run();
            }
        };
        captureCallbacks.add(delayed);
        App.main.postDelayed(delayed, delay);
    }

    private void cancelCaptureCallbacks() {
        for (Runnable callback : new ArrayList<>(captureCallbacks)) App.main.removeCallbacks(callback);
        captureCallbacks.clear();
    }

    private final class PageAction implements Runnable {
        final WebView expectedWeb;
        final int navigation, episode;
        final String url;
        final Runnable action, onCancel;
        boolean finished;
        PageAction(WebView view, int nav, int ep, String page, Runnable run, Runnable cancel) {
            expectedWeb = view; navigation = nav; episode = ep; url = page; action = run; onCancel = cancel;
        }
        @Override public void run() {
            if (finished) return;
            finished = true;
            pageActionCallbacks.remove(this);
            if (pageContextActive(expectedWeb, navigation, episode, url)) action.run();
            else if (onCancel != null) onCancel.run();
        }
        void cancel() {
            if (finished) return;
            finished = true;
            App.main.removeCallbacks(this);
            pageActionCallbacks.remove(this);
            if (onCancel != null) onCancel.run();
        }
    }

    private void postPageAction(WebView expectedWeb, int nav, int episode, String url,
            long delay, Runnable action, Runnable onCancel) {
        PageAction callback = new PageAction(expectedWeb, nav, episode, url, action, onCancel);
        pageActionCallbacks.add(callback);
        App.main.postDelayed(callback, Math.max(0L, delay));
    }

    private void cancelPageActionCallbacks() {
        for (PageAction callback : new ArrayList<>(pageActionCallbacks)) callback.cancel();
        pageActionCallbacks.clear();
    }


    // XDrama-only observation. This deliberately records no query strings, cookies, authorization,
    // request bodies, or response contents, and never changes the request/response path.
    private static boolean isXDramaUrl(String value) {
        try {
            String host = Uri.parse(value).getHost();
            return host != null && (host.equalsIgnoreCase("xdrama.stream")
                || host.toLowerCase(java.util.Locale.ROOT).endsWith(".xdrama.stream"));
        } catch (Exception ignored) { return false; }
    }

    private static String xdramaSafePath(String value) {
        try {
            String path = Uri.parse(value).getEncodedPath();
            if (path == null || path.isEmpty()) return "/";
            String[] parts = path.split("/");
            StringBuilder safe = new StringBuilder();
            for (String part : parts) {
                safe.append('/');
                if (part.length() > 72 || part.matches("(?i)[a-f0-9]{24,}")
                        || part.matches("[A-Za-z0-9_-]{48,}")) safe.append("{redacted}");
                else safe.append(part);
            }
            return safe.length() > 240 ? safe.substring(0, 240) : safe.toString();
        } catch (Exception ignored) { return "/"; }
    }

    private static String xdramaMediaHostPath(String value) {
        try {
            Uri uri = Uri.parse(value);
            String host = uri.getHost();
            if (host == null) return "unknown /";
            return host.toLowerCase(java.util.Locale.ROOT) + xdramaSafePath(value);
        } catch (Exception ignored) { return "unknown /"; }
    }

    private static boolean xdramaSameMedia(String left, String right) {
        if (left == null || right == null || left.isEmpty() || right.isEmpty()) return false;
        try {
            Uri a = Uri.parse(left), b = Uri.parse(right);
            return a.getHost() != null && b.getHost() != null
                && a.getHost().equalsIgnoreCase(b.getHost())
                && String.valueOf(a.getEncodedPath()).equals(String.valueOf(b.getEncodedPath()));
        } catch (Exception ignored) { return false; }
    }

    private static boolean xdramaHasHeader(Map<String, String> headers, String name) {
        if (headers == null) return false;
        for (String key : headers.keySet())
            if (key != null && key.equalsIgnoreCase(name)) return true;
        return false;
    }

    private static String xdramaHeaderHost(Map<String, String> headers, String name) {
        String value = null;
        if (headers != null) for (Map.Entry<String, String> entry : headers.entrySet())
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(name)) { value = entry.getValue(); break; }
        if (value == null || value.isEmpty()) return "none";
        try {
            String host = Uri.parse(value).getHost();
            return host == null ? "present-unparsed" : host.toLowerCase(java.util.Locale.ROOT);
        } catch (Exception ignored) { return "present-unparsed"; }
    }

    private static String xdramaHeader(Map<String, String> headers, String name, int max) {
        if (headers == null) return "";
        String value = null;
        for (Map.Entry<String, String> entry : headers.entrySet())
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(name)) { value = entry.getValue(); break; }
        if (value == null) return "";
        value = value.replaceAll("[^A-Za-z0-9_.,; */=:+-]", "");
        return value.length() > max ? value.substring(0, max) : value;
    }

    // Called by WebView's request thread: never read WebView state or mutate UI here.
    private void logXDramaRequest(WebResourceRequest request) {
        if (request == null || !xdramaDiagPage) return;
        Uri uri = request.getUrl();
        Map<String, String> headers = request.getRequestHeaders();
        String refererHost = "";
        try { refererHost = Uri.parse(xdramaHeader(headers, "Referer", 512)).getHost(); }
        catch (Exception ignored) { }
        String line;
        synchronized (xdramaDiagLock) {
            int number = ++xdramaDiagRequestCount;
            if (number > 160) return;
            line = "request#" + number
                + " method=" + request.getMethod()
                + " mainFrame=" + request.isForMainFrame()
                + " host=" + String.valueOf(uri.getHost())
                + " path=" + xdramaSafePath(uri.toString())
                + " accept=" + xdramaHeader(headers, "Accept", 120)
                + " fetchDest=" + xdramaHeader(headers, "Sec-Fetch-Dest", 32)
                + " range=" + (!xdramaHeader(headers, "Range", 80).isEmpty())
                + " refererHost=" + String.valueOf(refererHost);
            appendXDramaReportLocked(line);
        }
        android.util.Log.i("XDramaDiag", line);
    }

    private void appendXDramaReportLocked(String line) {
        if (xdramaDiagReport.length() < 18000)
            xdramaDiagReport.append(line).append('\n');
    }

    private void appendXDramaSnapshot(long delay, String result) {
        synchronized (xdramaDiagLock) {
            appendXDramaReportLocked("snapshot delayMs=" + delay + " data=" + String.valueOf(result));
        }
    }

    private void appendXDramaFrameDiagnostic(String frameUrl, String payload) {
        if (!xdramaDiagPage || frameUrl == null || payload == null || payload.length() > 9000) return;
        try {
            Uri frame = Uri.parse(frameUrl);
            String host = frame.getHost();
            if (host == null || !(host.equalsIgnoreCase("abyssplayer.com")
                    || host.toLowerCase(java.util.Locale.ROOT).endsWith(".abyssplayer.com"))) return;
            JSONObject data = new JSONObject(payload);
            JSONArray videos = data.optJSONArray("videos");
            if (data.optBoolean("heartbeat", false)) {
                String latest = "capturedAtEpochMs=" + data.optLong("capturedAtEpochMs", 0)
                    + " frameElapsedMs=" + data.optLong("frameElapsedMs", -1)
                    + " videoCount=" + data.optInt("videoCount", -1)
                    + " videos=" + (videos == null ? "[]" : videos.toString());
                synchronized (xdramaDiagLock) { xdramaFrameLatest = latest; }
                return;
            }
            String observedFrameMedia = "";
            if (videos != null) for (int i = 0; i < videos.length(); i++) {
                JSONObject video = videos.optJSONObject(i);
                if (video == null) continue;
                String candidate = video.optString("src", "");
                if (candidate.isEmpty()) candidate = video.optString("currentSrc", "");
                if (!candidate.isEmpty() && !"about:blank".equals(candidate)) {
                    observedFrameMedia = candidate;
                    break;
                }
            }
            synchronized (xdramaDiagLock) {
                if (!observedFrameMedia.isEmpty()) xdramaFrameMedia = observedFrameMedia;
            }
            JSONArray events = data.optJSONArray("events");
            JSONArray requests = data.optJSONArray("requests");
            String line = "iframeProbe delayMs=" + data.optInt("delayMs", -1)
                + " frame=" + xdramaSafePath(frameUrl)
                + " videoCount=" + data.optInt("videoCount", -1)
                + " mediaSourceAvailable=" + data.optBoolean("mediaSourceAvailable", false)
                + " videos=" + (videos == null ? "[]" : videos.toString())
                + " events=" + (events == null ? "[]" : events.toString())
                + " requests=" + (requests == null ? "[]" : requests.toString());
            synchronized (xdramaDiagLock) {
                if (xdramaDiagPage) appendXDramaReportLocked(line);
            }
        } catch (Exception ignored) { }
    }


    private void showXDramaDiagnosticReport() {
        final String report;
        synchronized (xdramaDiagLock) {
            if (xdramaDiagReportShown || !xdramaDiagPage) return;
            xdramaDiagReportShown = true;
            report = xdramaDiagReport.toString();
        }
        runOnUiThread(() -> {
            if (isFinishing() || (android.os.Build.VERSION.SDK_INT >= 17 && isDestroyed())) return;
            TextView reportView = new TextView(WebActivity.this);
            reportView.setText(report);
            reportView.setTextIsSelectable(true);
            reportView.setTextSize(12);
            reportView.setPadding(
                (int) (16 * getResources().getDisplayMetrics().density),
                (int) (12 * getResources().getDisplayMetrics().density),
                (int) (16 * getResources().getDisplayMetrics().density),
                (int) (12 * getResources().getDisplayMetrics().density));
            reportView.setHorizontallyScrolling(false);
            reportView.setSingleLine(false);
            android.widget.ScrollView reportScroll = new android.widget.ScrollView(WebActivity.this);
            reportScroll.setFillViewport(true);
            reportScroll.addView(reportView, new android.widget.ScrollView.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT));
            new AlertDialog.Builder(WebActivity.this)
                .setTitle("Laporan diagnostik XDrama")
                .setView(reportScroll)
                .setPositiveButton("Salin", (dialog, which) -> {
                    android.content.ClipboardManager clipboard =
                        (android.content.ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    if (clipboard != null) {
                        clipboard.setPrimaryClip(ClipData.newPlainText("XDrama diagnostic report", report));
                        toast("Laporan diagnostik disalin.");
                    }
                })
                .setNeutralButton("Bagikan", (dialog, which) -> {
                    Intent share = new Intent(Intent.ACTION_SEND);
                    share.setType("text/plain");
                    share.putExtra(Intent.EXTRA_TEXT, report);
                    startActivity(Intent.createChooser(share, "Bagikan laporan XDrama"));
                })
                .setNegativeButton("Tutup", null)
                .show();
        });
    }

    private static final String XDRAMA_SNAPSHOT =
        "(function(){try{" +
        "function clean(u){try{var x=new URL(u,location.href);var p=x.pathname.split('/').map(function(s){return s.length>72?'[redacted]':s}).join('/');return x.protocol+'//'+x.host+p}catch(e){return String(u||'').split(/[?#]/)[0].slice(0,180)}}" +
        "var videos=[].slice.call(document.querySelectorAll('video')).slice(0,8).map(function(v){var o=v.srcObject;return{" +
        "src:clean(v.getAttribute('src')||''),currentSrc:clean(v.currentSrc||''),srcScheme:(v.currentSrc||v.src||'').split(':')[0]," +
        "srcObject:o?(o.constructor&&o.constructor.name||'object'):'none',readyState:v.readyState,networkState:v.networkState," +
        "paused:v.paused,ended:v.ended,duration:isFinite(v.duration)?Math.round(v.duration):null," +
        "width:v.videoWidth,height:v.videoHeight,error:v.error?v.error.code:0," +
        "canHls:v.canPlayType('application/vnd.apple.mpegurl'),canDash:v.canPlayType('application/dash+xml'),canMp4:v.canPlayType('video/mp4')}" +
        "});" +
        "var frames=[].slice.call(document.querySelectorAll('iframe')).slice(0,12).map(function(f){return{src:clean(f.src||''),title:(f.title||'').slice(0,80),width:Math.round(f.getBoundingClientRect().width),height:Math.round(f.getBoundingClientRect().height)}});" +
        "var resources=[];try{resources=performance.getEntriesByType('resource').filter(function(e){var p='';try{p=new URL(e.name).pathname}catch(x){}return /\\.(m3u8|mpd|mp4|m4s|ts|m4v|webm|flv)(?:$|\\/)/i.test(p)||/(stream|video|media|manifest|playlist|source|segment)/i.test(p)||e.initiatorType==='video'||e.initiatorType==='iframe'}).slice(-40).map(function(e){var status=typeof e.responseStatus==='number'?e.responseStatus:null;return{url:clean(e.name),initiator:e.initiatorType||'',duration:Math.round(e.duration||0),responseStatus:status}})}catch(x){}" +
        "return JSON.stringify({page:clean(location.href),title:(document.title||'').slice(0,120),videoCount:document.querySelectorAll('video').length,iframeCount:document.querySelectorAll('iframe').length," +
        "mediaSourceAvailable:typeof MediaSource!=='undefined',mediaSourceIsTypeSupported:typeof MediaSource!=='undefined'&&typeof MediaSource.isTypeSupported==='function'," +
        "videos:videos,frames:frames,mediaResources:resources})" +
        "}catch(e){return JSON.stringify({snapshotError:String(e).slice(0,160)})}})()";

    private void scheduleXDramaDiagnostics(WebView expectedWeb, String url, int expectedNavigation, int expectedEpisode) {
        if (!isXDramaUrl(url) || xdramaDiagNavigation == expectedNavigation) return;
        xdramaDiagNavigation = expectedNavigation;
        android.util.Log.i("XDramaDiag", "page host=" + Uri.parse(url).getHost()
            + " path=" + xdramaSafePath(url) + " observation=started");
        for (long delay : new long[]{2500L, 8000L, 20000L}) {
            postPageAction(expectedWeb, expectedNavigation, expectedEpisode, url, delay, () -> {
                expectedWeb.evaluateJavascript(XDRAMA_SNAPSHOT, result -> {
                    if (!webCallbackActive(expectedWeb) || navigationGeneration != expectedNavigation
                            || episodeRequestGeneration != expectedEpisode
                            || !java.util.Objects.equals(url, expectedWeb.getUrl())) return;
                    appendXDramaSnapshot(delay, result);
                    if (delay == 20000L) showXDramaDiagnosticReport();
                    android.util.Log.i("XDramaDiag", "snapshot delayMs=" + delay + " data=" + result);
                });
            }, null);
        }
    }

    // A stream started on the page: hand it to the native player unless the user turned that off
    // A stream just appeared: look for the page's server list now, while the page is still awake
    boolean isLuluCdn(Sniffer.Hit hit) {
        if (hit == null || hit.url == null) return false;
        String host = Uri.parse(hit.url).getHost();
        return host != null && (host.equalsIgnoreCase("tnmr.org") || host.toLowerCase(java.util.Locale.ROOT).endsWith(".tnmr.org"));
    }

    void keepLuluPageControlsClear() {
        // Keep the page's own gear/settings controls unobstructed by removing the in-page chip,
        // but leave the separate native-player shortcut available for the user.
        if (nativePlayButton != null) nativePlayButton.setVisibility(View.VISIBLE);
        web.evaluateJavascript("var b=document.getElementById('fp-native');if(b)b.remove()", null);
    }

    void onSeen(int expectedSnifferGeneration) {
        if (!webCallbackActive(web) || !resumed || sniffer.generation() != expectedSnifferGeneration) return;
        rotateBridgeToken(web, web.getUrl());
        Sniffer.Hit hit = sniffer.best();
        if (isLuluCdn(hit)) {
            keepLuluPageControlsClear();
            android.util.Log.i("StreamHubMedia", "native player button shown for Lulu CDN");
        } else {
            if (nativePlayButton != null && hit != null) nativePlayButton.setVisibility(View.VISIBLE);
            if (hit != null) android.util.Log.i("StreamHubMedia", "native player button shown");
            web.evaluateJavascript(CHIP, null);
        }
        // the lists are not emptied here: a site that starts two streams (Bingr) emptied them after the first scan answered, and the
        // second answer came after the player had paused the page. The first answer to this scan replaces them instead (Bridge.servers)
        scanDone = false;
        scanGen++;
        web.evaluateJavascript("postMessage({fp:'servers',gen:" + scanGen + "},'*')", null);
    }

    // Hand the stream over, but let the server scan finish first (it needs the page awake; the player pauses it), at most 3 s (a Servers menu takes a second to open)
    void onStream(int expectedSnifferGeneration) {
        if (!webCallbackActive(web) || !resumed || sniffer.generation() != expectedSnifferGeneration) return;
        Sniffer.Hit hit = sniffer.best();
        if (isLuluCdn(hit)) {
            keepLuluPageControlsClear();
            android.util.Log.i("StreamHubMedia", "native player button retained for Lulu CDN");
            hideOpening();
            return;
        }
        if (nativePlayButton != null && hit != null) nativePlayButton.setVisibility(View.VISIBLE);
        if (hit != null) android.util.Log.i("StreamHubMedia", "native player button retained");
        // Do not auto-handoff the first detected stream: many sites play a pre-roll ad
        // through the same player before replacing it with the actual movie. Keep the page
        // alive, let Sniffer observe the post-ad source, and let the user tap StreamHub Player.
        handoffWaiting = false;
        App.main.removeCallbacks(waitedHandoff);
        if (holdForEpisode) return;   // picking the episode on the page: its stream comes next
        if (playAfterLoad) {
            playAfterLoad = false;
            getIntent().removeExtra("play");
        }
        hideOpening();
        web.evaluateJavascript(CHIP, null);
    }

    // (not Handler.hasCallbacks: it needs Android 10 and the app runs on 8 and 9)
    volatile boolean handoffWaiting;
    int scanGen, listsGen;   // the newest scan asked for, and the scan the Servers / Quality lists come from
    final Runnable waitedHandoff = () -> { handoffWaiting = false; if (webCallbackActive(web) && resumed && !holdForEpisode && sniffer.best() != null) playNative(); };

    void playNative() {
        Sniffer.Hit h = sniffer.lastSeen();   // also the stream held back by a switch that did not happen
        if (!webCallbackActive(web) || !resumed) return;
        if (h == null) { toast(App.t(R.string.web_no_video)); return; }
        // Some LuluStream tnmr.org manifests are signed against the exact browser User-Agent and Accept-Language.
        // WebResourceRequest may not expose the latter, so obtain the page's actual navigator language list as a fallback.
        if (isLuluCdn(h) && header(h.headers, "Accept-Language") == null) {
            final WebView expectedWeb = web;
            final int expectedGeneration = sniffer.generation();
            expectedWeb.evaluateJavascript("JSON.stringify(Array.from(navigator.languages||[navigator.language||'']))", value -> {
                if (!webCallbackActive(expectedWeb) || !resumed || sniffer.generation() != expectedGeneration
                        || sniffer.lastSeen() != h) return;
                playNative(h, acceptLanguageFromNavigator(value));
            });
            return;
        }
        playNative(h, null);
    }

    private static String acceptLanguageFromNavigator(String value) {
        if (value == null || value.trim().isEmpty() || "null".equals(value)) return null;
        try {
            String json = new JSONArray("[" + value + "]").getString(0);
            JSONArray languages = new JSONArray(json);
            java.util.LinkedHashSet<String> unique = new java.util.LinkedHashSet<>();
            for (int i = 0; i < languages.length() && unique.size() < 10; i++) {
                String tag = languages.optString(i, "").trim();
                if (tag.matches("(?i)(?:[a-z]{1,8})(?:-[a-z0-9]{1,8})*")) unique.add(tag);
            }
            if (unique.isEmpty()) return null;
            StringBuilder header = new StringBuilder();
            int i = 0;
            for (String tag : unique) {
                if (header.length() > 0) header.append(", ");
                header.append(tag);
                if (i > 0) {
                    float quality = Math.max(0.1f, 1.0f - (i * 0.1f));
                    header.append(";q=").append(String.format(java.util.Locale.US, "%.1f", quality));
                }
                i++;
            }
            return header.toString();
        } catch (Exception ignored) { return null; }
    }

    /**
     * Passive resolver observation for the already-selected legacy handoff candidate.
     * Never allow diagnostics to delay or prevent PlayerActivity from launching.
     */
    private void logShadowHandoff(Sniffer.Hit selected) {
        try {
            ResolvedStream resolved = sniffer.bestResolved(selected, web == null ? null : web.getUrl(), null);
            if (resolved == null) {
                android.util.Log.i("StreamHubResolver", "shadow handoff candidate=none");
                return;
            }
            Uri media = Uri.parse(resolved.url);
            String host = safeShadowHost(media.getHost());
            String path = safeShadowPath(media.getPath());
            int headerCount = resolved.requestHeaders == null ? 0 : resolved.requestHeaders.size();
            boolean cookie = hasShadowHeader(resolved.requestHeaders, "Cookie");
            boolean authorization = hasShadowHeader(resolved.requestHeaders, "Authorization");
            boolean protocolHeader = hasShadowHeader(resolved.requestHeaders, "Proxy-Authorization");
            String pageHost = "none";
            try {
                Uri page = Uri.parse(resolved.sourcePage == null ? "" : resolved.sourcePage);
                pageHost = safeShadowHost(page.getHost());
            } catch (Throwable ignored) { }
            android.util.Log.i("StreamHubResolver", "shadow handoff"
                + " protocol=" + resolved.protocol
                + " host=" + host
                + " path=" + path
                + " sourcePageHost=" + pageHost
                + " discovery=" + (resolved.discoveryMethod == null ? "unknown" : resolved.discoveryMethod)
                + " headers=" + headerCount
                + " cookiePresent=" + cookie
                + " authorizationPresent=" + authorization
                + " proxyAuthorizationPresent=" + protocolHeader);
        } catch (Throwable ignored) {
            // Shadow diagnostics are deliberately fail-open: legacy playback owns the handoff.
        }
    }

    private static boolean hasWebViewCookie(String mediaUrl) {
        try {
            String cookie = android.webkit.CookieManager.getInstance().getCookie(mediaUrl);
            return cookie != null && !cookie.trim().isEmpty();
        } catch (Exception ignored) {
            return false;
        }
    }

    private static boolean hasShadowHeader(Map<String, String> headers, String name) {
        if (headers == null || name == null) return false;
        for (String key : headers.keySet())
            if (key != null && key.equalsIgnoreCase(name)) return true;
        return false;
    }

    private static String safeShadowHost(String host) {
        if (host == null || host.isEmpty()) return "unknown";
        return host.matches("(?i)[a-z0-9.-]{1,253}") ? host : "redacted";
    }

    /** Keep useful path context while removing query strings and token-like path segments. */
    private static String safeShadowPath(String path) {
        if (path == null || path.isEmpty()) return "/";
        StringBuilder safe = new StringBuilder();
        String[] segments = path.split("/", -1);
        for (String segment : segments) {
            safe.append('/');
            if (segment.isEmpty()) continue;
            String lower = segment.toLowerCase(java.util.Locale.ROOT);
            if (segment.length() > 48 || lower.matches("[a-f0-9]{24,}")
                    || lower.matches("[a-z0-9_-]{32,}")) safe.append("[redacted]");
            else safe.append(segment.replaceAll("[^A-Za-z0-9._~-]", "_"));
        }
        String value = safe.toString();
        return value.length() > 240 ? value.substring(0, 240) : value;
    }

    private void playNative(Sniffer.Hit h, String acceptLanguageFallback) {
        if (!webCallbackActive(web) || !resumed || h == null || sniffer.lastSeen() != h) return;
        logShadowHandoff(h);
        if (isLuluCdn(h)) keepLuluPageControlsClear();
        if (nativePlayButton != null) nativePlayButton.setVisibility(View.GONE);
        sniffer.handedOff(h);
        if (fullscreen != null) chrome.onHideCustomView();
        // Match the WebView request identity so Lulu's signed manifest sees the same browser context.
        Map<String, String> hd = new HashMap<>();
        String observedUserAgent = header(h.headers, "User-Agent");
        hd.put("User-Agent", observedUserAgent == null ? web.getSettings().getUserAgentString() : observedUserAgent);
        // Reuse the browser-like headers observed on the actual manifest request.
        // Some CDN/WAF configurations reject a bare ExoPlayer request even when
        // Referer and cookies are present. Only copy ordinary representation and
        // Fetch Metadata headers; never forward hop-by-hop or browser-controlled headers.
        if (h.headers != null) for (Map.Entry<String, String> entry : h.headers.entrySet()) {
            String key = entry.getKey(), value = entry.getValue();
            if (key == null || value == null) continue;
            String lower = key.toLowerCase(java.util.Locale.ROOT);
            if (lower.equals("accept") || lower.equals("accept-language") ||
                lower.equals("sec-fetch-dest") || lower.equals("sec-fetch-mode") ||
                lower.equals("sec-fetch-site") || lower.equals("sec-fetch-user") ||
                lower.equals("cache-control") || lower.equals("pragma") ||
                lower.equals("authorization")) {
                // Authorization is retained only when WebView observed it on this exact media URL.
                // PublicMediaDataSource will not forward it to a different redirect origin.
                hd.put(key, value);
            }
        }
        String ref = header(h.headers, "Referer"), origin = header(h.headers, "Origin");
        if (ref == null) ref = web.getUrl();
        if (ref != null) hd.put("Referer", ref);
        if (origin == null && ref != null && !originOf(ref).equals(originOf(h.url))) origin = originOf(ref);
        if (origin != null) hd.put("Origin", origin);
        String observedAcceptLanguage = header(h.headers, "Accept-Language");
        if (observedAcceptLanguage == null && acceptLanguageFallback != null)
            hd.put("Accept-Language", acceptLanguageFallback);
        // Some LuluStream CDN hosts require the session cookies that WebView sends
        // with its media request. The sniffer records Referer / Origin, but cookies
        // are not exposed in WebResourceRequest headers, so read them from CookieManager.
        String streamCookie = CookieManager.getInstance().getCookie(h.url);
        if (streamCookie != null && !streamCookie.trim().isEmpty()) hd.put("Cookie", streamCookie);
        if (header(h.headers, "Accept") == null) hd.put("Accept", "*/*");
        if (xdramaDiagPage) {
            final String frameMedia;
            synchronized (xdramaDiagLock) { frameMedia = xdramaFrameMedia; }
            String line = "xdrama-handoff source=Sniffer"
                + " mediaType=" + (h.mp4 ? "progressive-mp4" : h.dash ? "dash" : "hls-or-other")
                + " frameMedia=" + (frameMedia.isEmpty() ? "unobserved" : xdramaMediaHostPath(frameMedia))
                + " nativeMedia=" + xdramaMediaHostPath(h.url)
                + " sameHostPathAsIframe=" + xdramaSameMedia(frameMedia, h.url)
                + " outgoingHeaders{userAgent=" + xdramaHasHeader(hd, "User-Agent")
                + ",accept=" + xdramaHasHeader(hd, "Accept")
                + ",acceptLanguage=" + xdramaHasHeader(hd, "Accept-Language")
                + ",refererHost=" + xdramaHeaderHost(hd, "Referer")
                + ",originHost=" + xdramaHeaderHost(hd, "Origin")
                + ",cookie=" + xdramaHasHeader(hd, "Cookie")
                + ",range=" + xdramaHasHeader(hd, "Range") + "}";
            synchronized (xdramaDiagLock) { appendXDramaReportLocked(line); }
            android.util.Log.i("XDramaDiag", line);
        }
        if (isLuluCdn(h)) android.util.Log.i("StreamHubMedia", "Lulu handoff header parity userAgent="
            + (observedUserAgent == null ? "webview" : "captured") + " acceptLanguage="
            + (observedAcceptLanguage != null ? "captured" : acceptLanguageFallback != null ? "navigator-fallback" : "missing")
            + " referer=" + (ref != null) + " origin=" + (origin != null) + " cookie=" + (streamCookie != null && !streamCookie.trim().isEmpty()));
        // Keep the page's own player quiet underneath
        web.evaluateJavascript("postMessage({fp:'pause',hold:1},'*');document.querySelectorAll('video,audio').forEach(m=>m.pause());var c=document.getElementById('fp-native');c&&c.remove()", null);
        Intent in = getIntent();
        String streamPath = Sniffer.path(h.url);
        // HLS.js/FV Player can expose a valid HLS playlist through extensionless PHP endpoints
        // (for example stream-loader.php?stream_loader=...); the URL suffix alone is not enough.
        String streamMime = h.dash ? androidx.media3.common.MimeTypes.APPLICATION_MPD
            : h.mp4 ? androidx.media3.common.MimeTypes.VIDEO_MP4
            : streamPath.endsWith(".flv") ? androidx.media3.common.MimeTypes.VIDEO_FLV
            : streamPath.endsWith(".mp4") ? "" : androidx.media3.common.MimeTypes.APPLICATION_M3U8;
        awaitingPlayerResult = true;
        pendingPlayerResult = false;
        playerReturnUrl = web.getUrl();
        playerReturnSeason = in.getIntExtra("season", 0);
        playerReturnEpisode = in.getIntExtra("episode", 0);
        if (xdramaDiagPage) App.prefs.edit().putString("xdrama_native_diag", "").apply();
        startActivityForResult(PlayerActivity.open(this, h.url, streamMime, hd, sniffer.subtitles(), String.valueOf(web.getTitle()))
            .putExtra("subLabels", new JSONObject(sniffer.subLabels).toString())
            .putExtra("subHeaders", new JSONObject(sniffer.subHeaders).toString())
            .putExtra("pageTitle", String.valueOf(web.getTitle())).putExtra("pageUrl", String.valueOf(web.getUrl())).putExtra("site", site)
            .putExtra("siteUrl", siteUrl).putExtra("image", lastPoster)
            .putExtra("handoffAuthObserved", hasShadowHeader(hd, "Authorization"))
            // Android WebResourceRequest does not expose Cookie. Query WebView's
            // cookie store for this exact media URL without copying cookie values.
            .putExtra("handoffCookieManagerPresent", hasWebViewCookie(h.url))
            .putExtra("handoffRefererPresent", hasShadowHeader(hd, "Referer"))
            .putExtra("handoffOriginPresent", hasShadowHeader(hd, "Origin"))
            .putExtra("imdb", in.getStringExtra("imdb")).putExtra("tmdb", in.getStringExtra("tmdb"))
            .putExtra("historyCatalogId", in.getStringExtra("historyCatalogId"))
            .putExtra("series", in.getBooleanExtra("series", false))
            .putExtra("season", in.getIntExtra("season", 0)).putExtra("episode", in.getIntExtra("episode", 0))
            .putExtra("xdramaDiagnostic", xdramaDiagPage), REQ_PLAY);
    }

    /** The Sub / Dub (or language) picked in the player's Servers list is remembered per site and used on the next pages. */
    void rememberAudio(String label) {
        audioNoop = "";
        App.prefs.edit().putString("siteAudio:" + siteKey(), label).apply();
    }

    /**
     * A site that offers Sub and Dub (a language to pick before the server) starts in its own default: if you picked another one
     * before, press it now, before the stream goes to the player. If the stream does not change in a few seconds, put it back.
     */
    boolean tryPreferredAudio() {
        String picked = App.prefs.getString("siteAudio:" + siteKey(), ""), url = String.valueOf(web.getUrl());
        // never picked on this site: the audio language from Settings (a site's English / Hindi / ... list)
        if (picked.isEmpty()) for (String[] v : audios.values()) if (PlayerActivity.preferredLanguage(v[0])) { picked = v[0]; break; }
        final String want = picked;
        if (want.isEmpty() || audios.size() < 2 || url.equals(audioTriedAt) || want.equals(audioNoop) || PlayerActivity.current != null) return false;
        audioTriedAt = url;
        String wantKey = null, nowKey = null;
        for (Map.Entry<String, String[]> e : audios.entrySet()) {
            if (e.getValue()[0].equalsIgnoreCase(want)) wantKey = e.getKey();
            if (!e.getValue()[1].isEmpty()) nowKey = e.getKey();
        }
        if (wantKey == null || wantKey.equals(nowKey)) return false;
        App.main.removeCallbacks(waitedHandoff);
        handoffWaiting = false;
        sniffer.switching();
        rotateBridgeToken(web, url);
        web.evaluateJavascript(clickJs(wantKey), null);
        final String back = nowKey, expectedUrl = url;
        final int expectedNavigation = navigationGeneration;
        final int expectedEpisode = episodeRequestGeneration;
        final int expectedSnifferGeneration = sniffer.generation();
        postPageAction(web, expectedNavigation, expectedEpisode, expectedUrl, 3500, () -> {
            if (sniffer.generation() != expectedSnifferGeneration || sniffer.has()) return;
            // no new stream: it was playing already (a site whose buttons don't say which is on), the episode has no such
            // audio, or the press missed. Go back when we know where back is, and hand over what plays
            if (back != null) web.evaluateJavascript(clickJs(back), null);
            else audioNoop = want;
            sniffer.unswitch();
            rotateBridgeToken(web, expectedUrl);
        }, () -> { if (sniffer.generation() == expectedSnifferGeneration) sniffer.unswitch(); });   // a real switch brings its stream in about a second; a press that changes nothing (the page was in that language already) is not worth more waiting
        return true;
    }

    /**
     * One episode: the site's own page for it when its address pattern is known (deeplinks "episode", or "anime" with Sub / Dub),
     * else the page it is on (or `fallback`) and the episode pressed in its list. The stream that starts goes to the player as usual.
     */
    void openEpisode(int season, int episode, String fallback) {
        if (season < 1 || episode < 1 || !webCallbackActive(web) || !resumed) return;
        pageEpisodeGeneration++;
        App.main.removeCallbacks(waitedHandoff);
        handoffWaiting = false;
        disposePopupProbes();
        cancelOpeningGiveUp();
        final WebView expectedWeb = web;
        final int expectedRequest = ++episodeRequestGeneration;
        sniffer.switching();
        rotateBridgeToken(expectedWeb, expectedWeb.getUrl());
        playAfterLoad = false;
        getIntent().removeExtra("play");
        episodeAfterLoad = null;
        holdForEpisode = false;
        getIntent().putExtra("season", season).putExtra("episode", episode);
        episodeResolutionPending = true;
        episodeResolutionResume = false;
        episodeResolutionSeason = season;
        episodeResolutionNumber = episode;
        episodeResolutionFallback = fallback;
        dismissed = false;   // a new episode: the backdrop again
        step(App.t(R.string.web_opening_episode, season, episode), App.t(R.string.web_pick_episode, season, episode));
        Catalog.Title t = show;
        String here = expectedWeb.getUrl(), hereTitle = String.valueOf(expectedWeb.getTitle());   // read here: the lookup below runs off the main thread
        String audio = App.prefs.getString("siteAudio:" + siteKey(), "").toLowerCase(java.util.Locale.ROOT).contains("dub") ? "dub" : "sub";
        App.io.execute(() -> {
            String link = null;
            if (t != null) {
                Map<String, String> v = new HashMap<>();
                v.put("tmdb", t.tmdb);
                v.put("imdb", t.id.startsWith("tt") ? t.id : "");
                v.put("season", String.valueOf(season));
                v.put("episode", String.valueOf(episode));
                v.put("audio", audio);
                if (t.anime && Sites.hasLink(siteUrl, "anime")) {
                    if (t.episodes.isEmpty()) Catalog.fill(t);
                    v.putAll(Catalog.animeEntry(t, season, episode));   // the anime sites' own episode number replaces the season's
                    link = Sites.link(siteUrl, "anime", v);
                }
                if (link == null) link = Sites.link(siteUrl, "episode", v);
            }
            // No address from the catalog (a resumed title, or one it does not know as anime): the page's own address with the episode swapped
            if (link == null) link = History.episodeUrl(here, History.episodeNumber(here, hereTitle), episode);
            String go = link;
            runOnUiThread(() -> {
                if (episodeRequestGeneration != expectedRequest || !resumed
                        || !webCallbackActive(expectedWeb) || !java.util.Objects.equals(here, expectedWeb.getUrl())) return;
                episodeResolutionPending = false;
                episodeResolutionResume = false;
                episodeResolutionSeason = episodeResolutionNumber = 0;
                episodeResolutionFallback = null;
                if (go != null) {
                    pendingQuery = pendingPick = null;   // the episode's own page: no search for the name on it
                    playAfterLoad = true;
                    expectedWeb.loadUrl(go);
                }
                else if (fallback != null) { holdForEpisode = true; episodeAfterLoad = new int[]{season, episode}; expectedWeb.loadUrl(fallback); }
                else { holdForEpisode = true; pressEpisode(season, episode); }
            });
        });
    }

    /** Press the episode in the page's own list (assets/frame.js); say so when no frame found it. */
    void pressEpisode(int season, int episode) {
        if (!resumed || !webCallbackActive(web) || season < 1 || episode < 1) return;
        final WebView expectedWeb = web;
        final int expectedRequest = episodeRequestGeneration;
        final int expectedNavigation = navigationGeneration;
        final String expectedUrl = expectedWeb.getUrl();
        episodeFound = false;
        expectedWeb.evaluateJavascript("postMessage({fp:'episode',s:" + season + ",e:" + episode
            + ",g:" + expectedRequest + "},'*')", null);
        postPageAction(expectedWeb, expectedNavigation, expectedRequest, expectedUrl, 30000, () -> {
            if (episodeFound) return;
            fail(App.t(R.string.web_pick_episode, season, episode));
            holdForEpisode = false;
            if (sniffer.has()) onStream(sniffer.generation());   // hand over only the current scan window
        }, null);   // a player that first looks for a source (P-Stream) shows its Episodes button late
    }

    /** Press a listed choice on the page; its name and kind go along, so frame.js can find it again if the page was redrawn. */
    String clickJs(String key) {
        String[] v = audios.containsKey(key) ? audios.get(key) : servers.containsKey(key) ? servers.get(key) : qualities.get(key);
        String kind = audios.containsKey(key) ? "a" : qualities.containsKey(key) ? "q" : "s";
        return "postMessage({fp:'click',k:" + JSONObject.quote(key) + ",kind:'" + kind + "',label:" + JSONObject.quote(v == null ? "" : v[0]) + "},'*')";
    }

    /** Keep the handoff across WebActivity recreation while PlayerActivity is on top. */
    boolean queueEpisode(int season, int episode) {
        if (season < 1 || episode < 1 || destroying || isFinishing() || isDestroyed()) return false;
        pendingEpisode = new int[]{season, episode};
        getIntent().putExtra("streamhub_pending_season", season).putExtra("streamhub_pending_episode", episode);
        return true;
    }

    /** From the native player's Servers list: leave the player, press that button on the page, and go native again when its stream starts. */
    void switchServer(String key) {
        if (key == null || key.isEmpty()) return;
        pendingServer = key;
        getIntent().putExtra("streamhub_pending_server", key);
    }

    static String header(Map<String, String> m, String name) {
        for (Map.Entry<String, String> e : m.entrySet()) if (e.getKey().equalsIgnoreCase(name) && !e.getValue().isEmpty()) return e.getValue();
        return null;
    }

    static String originOf(String url) {
        Uri u = Uri.parse(url);
        return u.getScheme() + "://" + u.getAuthority();
    }

    long mainNavAt;   // when this view last started or changed page
    String lastOpened;
    long lastOpenedAt;

    /** Loads a pop-up's address or a tapped link here, once (the link's own new window may ask for it too). */
    void openHere(WebView v, String url) {
        if (!webCallbackActive(v) || !resumed || url == null) return;
        if (url.equals(lastOpened) && SystemClock.uptimeMillis() - lastOpenedAt < 3000) return;
        lastOpened = url;
        lastOpenedAt = SystemClock.uptimeMillis();
        v.loadUrl(url);
    }

    /**
     * A pop-up is an ad when it is not a web page, goes somewhere other than the link that was tapped (pop-under scripts open
     * their ad on any tap), its host is on the ad blocklist, or this page moved on after the same tap.
     */
    boolean popupIsAd(String url, long asked, String link) {
        Uri u = Uri.parse(url);
        if (!String.valueOf(u.getScheme()).matches("https?") || u.getHost() == null) return true;
        String popupHost = u.getHost().toLowerCase(java.util.Locale.ROOT);
        // This host is a known video handoff used by some embeds. It is cross-site by design,
        // so do not classify it as an ad solely because it differs from the tapped page.
        if (popupHost.equals("track.senvarasa.com") || popupHost.endsWith(".track.senvarasa.com")) return false;
        // A popup opened from a video-area tap often has no anchor URL to compare.
        // In that case only allow it when it stays on the source site; this stops
        // ad/pop-under destinations without blocking a real tapped link.
        if (link == null && !sameSite(url, siteUrl)) return true;
        if (link != null && !sameSite(url, link)) return true;
        if (mainNavAt > asked - 800) return true;
        return AdBlock.enabled() && AdBlock.blocked(u.getHost());
    }

    String clickedLink() {
        if (lastClicked != null && SystemClock.uptimeMillis() - lastClickedAt < 3000) return lastClicked;
        WebView.HitTestResult h = web.getHitTestResult();
        return h.getType() == WebView.HitTestResult.SRC_ANCHOR_TYPE ? h.getExtra() : null;
    }

    // ponytail: "site" = last two host labels, so example.co.uk counts every *.co.uk as one site
    static boolean sameSite(String a, String b) {
        if (a == null || b == null) return false;
        String ha = Uri.parse(a).getHost(), hb = Uri.parse(b).getHost();
        return ha != null && hb != null && siteOf(ha).equals(siteOf(hb));
    }

    static String siteOf(String host) {
        if (host.matches("[\\d.:\\[\\]]+")) return host;
        String[] p = host.split("\\.");
        return p.length < 2 ? host : p[p.length - 2] + "." + p[p.length - 1];
    }

    // tel:, mailto:, intent://, market:// etc. go to the matching app, like Chrome does
    void openExternal(String url) {
        Intent i;
        try { i = Intent.parseUri(url, Intent.URI_INTENT_SCHEME); } catch (Exception e) { return; }
        // A page may ask to open an external link after a physical tap, but it must
        // never turn that gesture into access to app/device files or a script/data URI.
        Uri target = i.getData();
        String scheme = target == null || target.getScheme() == null
            ? "" : target.getScheme().toLowerCase(java.util.Locale.ROOT);
        if (scheme.equals("file") || scheme.equals("content") || scheme.equals("javascript")
                || scheme.equals("data") || scheme.equals("blob") || scheme.equals("streamhub"))
            return;
        i.addCategory(Intent.CATEGORY_BROWSABLE);
        i.setComponent(null);
        i.setSelector(null);
        // Do not honor URI-grant flags supplied by an untrusted page. Keep ordinary
        // task/navigation flags so legitimate browsable deep links continue to work.
        i.setFlags(i.getFlags() & ~(Intent.FLAG_GRANT_READ_URI_PERMISSION
            | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION));
        try {
            startActivity(i);
        } catch (ActivityNotFoundException e) {
            String fallback = i.getStringExtra("browser_fallback_url");
            if (fallback != null && fallback.matches("(?i)https?://.*")) web.loadUrl(fallback);
            else toast(App.t(R.string.web_no_app, url));
        }
    }

    void httpAuth(WebView expectedWeb, HttpAuthHandler h, String host, String realm,
            int expectedNavigation, int expectedEpisode, String expectedUrl) {
        if (!pageContextActive(expectedWeb, expectedNavigation, expectedEpisode, expectedUrl)
                || host == null || Uri.parse(expectedUrl).getHost() == null) { h.cancel(); return; }
        WebViewDatabase db = WebViewDatabase.getInstance(this);
        String[] saved = db.getHttpAuthUsernamePassword(host, realm);
        if (saved != null && h.useHttpAuthUsernamePassword()) {
            if (pageContextActive(expectedWeb, expectedNavigation, expectedEpisode, expectedUrl)) h.proceed(saved[0], saved[1]);
            else h.cancel();
            return;
        }
        EditText user = field(this, App.t(R.string.web_username), InputType.TYPE_CLASS_TEXT);
        EditText pass = field(this, App.t(R.string.web_password), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        PendingPageDialog pending = newPageDialog(expectedWeb, expectedUrl, h::cancel,
            new AlertDialog.Builder(this).setTitle(App.t(R.string.web_sign_in_to, host)).setView(box(this, user, pass)).create());
        if (pending != null && (pending.expectedNavigation != expectedNavigation
                || pending.expectedEpisode != expectedEpisode)) { pending.cancel(); h.cancel(); return; }
        if (pending == null) return;
        pending.dialog.setButton(DialogInterface.BUTTON_POSITIVE, getString(R.string.web_sign_in), (d, w) -> {
            if (!pending.resolve()) return;
            String u = user.getText().toString(), p = pass.getText().toString();
            db.setHttpAuthUsernamePassword(host, realm, u, p);
            h.proceed(u, p);
        });
        pending.dialog.setButton(DialogInterface.BUTTON_NEGATIVE, getString(android.R.string.cancel), (d, w) -> pending.cancel());
        pending.show();
    }

    private boolean subtitleReturnMode() {
        return getIntent().getBooleanExtra("subtitle_download_return", false);
    }

    private static boolean hasSubtitleExtension(String value) {
        if (value == null) return false;
        try {
            String path = new java.net.URL(value).getPath().toLowerCase(java.util.Locale.ROOT);
            return path.matches("(?s).*\\.(srt|vtt|ass|ssa)$");
        } catch (Exception ignored) { return false; }
    }

    /**
     * Zimubaba's direct download endpoint embeds the actual release filename in its final
     * path segment. URLUtil.guessFileName() can reduce that endpoint to "subtitle.srt";
     * recover the decoded release name from the original request URL before using any
     * generic WebView label or guessed fallback.
     */
    private static String zimubabaReleaseName(String value) {
        if (value == null || value.isEmpty()) return null;
        try {
            java.net.URL url = new java.net.URL(value);
            String host = url.getHost();
            if (host == null || !(host.equalsIgnoreCase("zimubaba.xyz")
                    || host.toLowerCase(java.util.Locale.ROOT).endsWith(".zimubaba.xyz"))) return null;
            String path = url.getPath();
            if (path == null || path.isEmpty()) return null;
            int slash = path.lastIndexOf('/');
            if (slash < 0 || slash == path.length() - 1) return null;
            String segment = path.substring(slash + 1);
            String decoded = java.net.URLDecoder.decode(segment.replace("+", "%2B"), "UTF-8");
            if (!decoded.matches("(?is).+\\.(srt|vtt|ass|ssa)$")) return null;
            String normalized = SubtitleFilename.normalize(decoded, null, "srt");
            return normalized.equals("subtitle.srt") ? null : normalized;
        } catch (Exception ignored) { return null; }
    }

    private static boolean isSubtitleDownloadCandidate(String url, String name, String mime) {
        String n = String.valueOf(name).toLowerCase(java.util.Locale.ROOT);
        String m = String.valueOf(mime).toLowerCase(java.util.Locale.ROOT);
        if (n.matches("(?s).*\\.(srt|vtt|ass|ssa)$") || hasSubtitleExtension(url)) return true;
        if (m.contains("subrip") || m.contains("text/vtt") || m.contains("x-ssa") || m.contains("x-ass")) return true;
        // Zimubaba may send generated captions as text/plain or generic binary attachments.
        return m.startsWith("text/plain") || m.contains("octet-stream");
    }

    void download(String url, String ua, String disposition, String mime, long length) {
        WebView expectedWeb = web;
        if (!webCallbackActive(expectedWeb) || !resumed || url == null || url.isEmpty()) return;
        PendingDownload request = new PendingDownload(expectedWeb, navigationGeneration, episodeRequestGeneration,
            expectedWeb.getUrl(), url, ua, disposition, mime, length);
        if (!request.active()) return;
        String guessedName = URLUtil.guessFileName(url, disposition, mime);
        if (subtitleReturnMode() && isSubtitleDownloadCandidate(url, guessedName, mime)) {
            startSubtitleDownload(request);
            return;
        }
        if (Build.VERSION.SDK_INT < 29 && !granted(Manifest.permission.WRITE_EXTERNAL_STORAGE)) {
            pendingDownload = request;
            storagePermissionRequestActive = true;
            storagePermissionResultReady = false;
            try {
                requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_STORAGE);
                toast(App.t(R.string.web_allow_storage));
            } catch (Exception e) {
                pendingDownload = null;
                storagePermissionRequestActive = false;
                storagePermissionResultReady = false;
                toast(App.t(R.string.web_download_failed, e.getMessage()));
            }
            return;
        }
        startDownload(request);
    }

    private void acceptSubtitleBlobName(String url, String fileName) {
        if (!"Zimubaba.xyz".equalsIgnoreCase(getIntent().getStringExtra("site"))
                || url == null || !url.startsWith("blob:") || url.length() > 2048
                || fileName == null || fileName.trim().isEmpty() || fileName.length() > 512) return;
        String name = fileName.trim();
        capturedSubtitleBlobNames.put(url, name);
        while (capturedSubtitleBlobNames.size() > 4) {
            String oldest = capturedSubtitleBlobNames.keySet().iterator().next();
            capturedSubtitleBlobNames.remove(oldest);
        }
        BlobChunkTransfer transfer = blobChunkTransfers.get(url);
        if (transfer != null) transfer.fileName = name;
        if (pendingBlobDownloads.containsKey(url)) pendingBlobDownloadNames.put(url, name);
    }

    private void acceptSubtitleBlobChunk(String url, int index, int total, String chunk, String fileName) {
        if (url == null || !url.startsWith("blob:") || url.length() > 2048
                || index < 0 || total < 1 || total > 1400 || index >= total
                || chunk == null || chunk.length() > MAX_BLOB_CHUNK_CHARS
                || (fileName != null && fileName.length() > 512)) return;
        long now = SystemClock.uptimeMillis();
        java.util.Iterator<Map.Entry<String, BlobChunkTransfer>> it = blobChunkTransfers.entrySet().iterator();
        while (it.hasNext()) if (now - it.next().getValue().touchedAt > 30000L) it.remove();
        BlobChunkTransfer transfer = blobChunkTransfers.get(url);
        if (transfer == null) {
            if (index != 0 || blobChunkTransfers.size() >= 1) return;
            transfer = new BlobChunkTransfer(total);
            blobChunkTransfers.put(url, transfer);
        }
        if (transfer.total != total || transfer.next != index
                || transfer.encoded.length() + chunk.length() > 40 * 1024 * 1024) {
            blobChunkTransfers.remove(url);
            return;
        }
        if ("Zimubaba.xyz".equalsIgnoreCase(getIntent().getStringExtra("site"))) {
            String earlyName = capturedSubtitleBlobNames.get(url);
            if (earlyName != null && !earlyName.trim().isEmpty()) transfer.fileName = earlyName.trim();
            if (fileName != null && !fileName.trim().isEmpty()) transfer.fileName = fileName.trim();
        }
        transfer.encoded.append(chunk);
        transfer.next++;
        transfer.touchedAt = now;
        if (transfer.next != transfer.total) return;
        blobChunkTransfers.remove(url);
        try {
            byte[] bytes = Base64.decode(transfer.encoded.toString(), Base64.DEFAULT);
            if (bytes.length == 0 || bytes.length > MAX_CAPTURED_BLOB_BYTES) return;
            PendingDownload request = pendingBlobDownloads.remove(url);
            String pendingName = pendingBlobDownloadNames.remove(url);
            if (request != null && request.active()) {
                capturedSubtitleBlobNames.remove(url);
                String fallbackName = URLUtil.guessFileName(url, request.disposition, request.mime);
                String name = SubtitleFilename.normalize(transfer.fileName, pendingName, fallbackName,
                    SubtitleFilename.extensionOf(fallbackName, "srt"));
                writeSubtitleBytes(request, name, bytes);
            } else {
                capturedSubtitleBlobs.put(url, bytes);
                if ("Zimubaba.xyz".equalsIgnoreCase(getIntent().getStringExtra("site"))
                        && transfer.fileName != null && !transfer.fileName.trim().isEmpty())
                    capturedSubtitleBlobNames.put(url, transfer.fileName.trim());
                while (capturedSubtitleBlobs.size() > 1) {
                    String oldest = capturedSubtitleBlobs.keySet().iterator().next();
                    capturedSubtitleBlobs.remove(oldest);
                    capturedSubtitleBlobNames.remove(oldest);
                }
            }
        } catch (IllegalArgumentException ignored) { }
    }

    /** Capture a subtitle download from any supported website and return it to the active native player. */
    private void startSubtitleDownload(PendingDownload request) {
        if (request == null || !request.active()) return;
        String fallbackName = URLUtil.guessFileName(request.url, request.disposition, request.mime);
        String script = "(function(){try{const u=" + JSONObject.quote(request.url) + ";"
            + "const same=v=>{try{return !!v&&new URL(v,location.href).href===new URL(u,location.href).href}catch(e){return false}};"
            + "let a=null;for(const x of document.querySelectorAll('a')){if(same(x.href)){a=x;break}}"
            + "const tracked=same(window.__dlUrl);"
            + "return JSON.stringify({name:tracked?(window.__dl||''):'',label:(a&&(a.getAttribute('data-filename')||"
            + "a.getAttribute('title')||a.getAttribute('aria-label')||a.innerText||a.textContent)||"
            + "(tracked?(window.__dlText||''):'') )})"
            + "}catch(e){return JSON.stringify({name:'',label:''})}})()";
        request.expectedWeb.evaluateJavascript(script, value -> {
            if (!request.active()) return;
            String pageName = "", pageLabel = "";
            try {
                if (value != null && !"null".equals(value)) {
                    JSONObject metadata = new JSONObject(new JSONArray("[" + value + "]").getString(0));
                    pageName = metadata.optString("name", "");
                    pageLabel = metadata.optString("label", "");
                }
            } catch (Exception ignored) { }
            String zimubabaName = "Zimubaba.xyz".equalsIgnoreCase(getIntent().getStringExtra("site"))
                ? zimubabaReleaseName(request.url) : null;
            String name = zimubabaName != null ? SubtitleFilename.normalize(zimubabaName, pageName,
                fallbackName, SubtitleFilename.extensionOf(zimubabaName, "srt"))
                : SubtitleFilename.normalize(pageName, pageLabel, fallbackName,
                    SubtitleFilename.extensionOf(fallbackName, "srt"));
            startSubtitleDownloadResolved(request, name);
        });
    }

    private void startSubtitleDownloadResolved(PendingDownload request, String name) {
        if (request == null || !request.active()) return;
        if (request.url.startsWith("blob:") && blobCaptureEnabled) {
            byte[] captured = capturedSubtitleBlobs.remove(request.url);
            if (captured != null) {
                // Zimubaba's iframe may own the download anchor, so retain its name with the blob bytes.
                boolean zimubaba = "Zimubaba.xyz".equalsIgnoreCase(getIntent().getStringExtra("site"));
                String frameName = zimubaba ? capturedSubtitleBlobNames.get(request.url) : null;
                Runnable resolveCaptured = () -> {
                    if (!request.active()) return;
                    String capturedName = zimubaba ? capturedSubtitleBlobNames.remove(request.url) : frameName;
                    request.expectedWeb.evaluateJavascript(
                        "(function(){return window.__dl||''})()",
                        value -> {
                            if (!request.active()) return;
                            String pageName = "";
                            try {
                                if (value != null && !"null".equals(value))
                                    pageName = new JSONArray("[" + value + "]").getString(0);
                            } catch (Exception ignored) { }
                            String sourceName = SubtitleFilename.normalize(capturedName, pageName, name,
                                SubtitleFilename.extensionOf(name, "srt"));
                            writeSubtitleBytes(request, sourceName, captured);
                        });
                };
                if (zimubaba && (frameName == null || frameName.trim().isEmpty()))
                    request.expectedWeb.postDelayed(resolveCaptured, 350L);
                else resolveCaptured.run();
                return;
            }
            pendingBlobDownloads.put(request.url, request);
            pendingBlobDownloadNames.put(request.url, name);
            request.expectedWeb.postDelayed(() -> {
                PendingDownload waiting = pendingBlobDownloads.get(request.url);
                if (waiting == request) {
                    pendingBlobDownloads.remove(request.url);
                    pendingBlobDownloadNames.remove(request.url);
                    if (request.active()) readSubtitleBlobFallback(request, name);
                }
            }, 9000L);
            return;
        }
        if (request.url.startsWith("blob:") || request.url.startsWith("data:")) {
            request.expectedWeb.evaluateJavascript("(async()=>{try{const r=await fetch(" + JSONObject.quote(request.url)
                + ");if(!r.ok)throw new Error('HTTP '+r.status);const b=await r.blob();if(b.size>31457280)throw new Error('File melebihi 30 MB');"
                + "const f=new FileReader();return await new Promise((resolve,reject)=>{f.onload=()=>resolve(JSON.stringify({data:f.result,name:window.__dl||"
                + JSONObject.quote(name) + "}));f.onerror=reject;f.readAsDataURL(b)})}catch(e){return JSON.stringify({error:String(e)})}})()",
                value -> {
                    if (!request.active() || value == null || "null".equals(value)) return;
                    try {
                        JSONObject result = new JSONObject(new JSONArray("[" + value + "]").getString(0));
                        if (result.has("error")) {
                            toast(App.t(R.string.web_download_failed, result.optString("error")));
                            return;
                        }
                        String data = result.optString("data", "");
                        int comma = data.indexOf(',');
                        if (comma < 0 || !data.substring(0, comma).toLowerCase(java.util.Locale.ROOT).contains(";base64"))
                            throw new IOException("Data subtitle tidak valid");
                        byte[] bytes = Base64.decode(data.substring(comma + 1), Base64.DEFAULT);
                        if (bytes.length > 30 * 1024 * 1024) throw new IOException("Subtitle melebihi 30 MB");
                        String fileName = SubtitleFilename.normalize(result.optString("name", name), name,
                            SubtitleFilename.extensionOf(name, "srt"));
                        writeSubtitleBytes(request, fileName, bytes);
                    } catch (Exception e) {
                        if (request.active()) toast(App.t(R.string.web_download_failed, e.getMessage()));
                    }
                });
            return;
        }

        App.io.execute(() -> {
            File temp = null;
            androidx.media3.datasource.DataSource source = null;
            try {
                File dir = new File(getCacheDir(), "zimubaba-subs");
                if (!dir.exists() && !dir.mkdirs()) throw new IOException("Folder cache subtitle tidak dapat dibuat");
                temp = new File(dir, "pending_" + System.currentTimeMillis() + ".tmp");
                Map<String, String> headers = new HashMap<>();
                if (request.ua != null && !request.ua.trim().isEmpty()) headers.put("User-Agent", request.ua);
                if (request.pageUrl != null && request.pageUrl.matches("(?i)^https?://.+")) {
                    headers.put("Referer", request.pageUrl);
                    try {
                        Uri page = Uri.parse(request.pageUrl);
                        headers.put("Origin", page.getScheme() + "://" + page.getAuthority());
                    } catch (Exception ignored) { }
                }
                source = new PublicMediaDataSource.Factory(WebActivity.this, request.ua, headers, false).createDataSource();
                androidx.media3.datasource.DataSpec spec = new androidx.media3.datasource.DataSpec.Builder()
                    .setUri(Uri.parse(request.url)).setHttpRequestHeaders(headers).build();
                source.open(spec);
                try (FileOutputStream out = new FileOutputStream(temp)) {
                    byte[] buffer = new byte[16384];
                    int count;
                    long total = 0;
                    while ((count = source.read(buffer, 0, buffer.length)) != -1) {
                        total += count;
                        if (total > 30L * 1024L * 1024L) throw new IOException("Subtitle melebihi 30 MB");
                        out.write(buffer, 0, count);
                    }
                }
                source.close();
                source = null;
                finishSubtitleFile(request, temp, name, request.mime);
            } catch (Exception e) {
                if (source != null) try { source.close(); } catch (Exception ignored) { }
                if (temp != null) temp.delete();
                String message = e.getMessage() == null ? "Unduhan subtitle gagal" : e.getMessage();
                runOnUiThread(() -> { if (request.active()) toast(App.t(R.string.web_download_failed, message)); });
            }
        });
    }

    private void readSubtitleBlobFallback(PendingDownload request, String name) {
        if (request == null || !request.active()) return;
        request.expectedWeb.evaluateJavascript("(async()=>{try{const r=await fetch(" + JSONObject.quote(request.url)
            + ");if(!r.ok)throw new Error('HTTP '+r.status);const b=await r.blob();if(b.size>31457280)throw new Error('File melebihi 30 MB');"
            + "const f=new FileReader();return await new Promise((resolve,reject)=>{f.onload=()=>resolve(JSON.stringify({data:f.result,name:window.__dl||"
            + JSONObject.quote(name) + "}));f.onerror=reject;f.readAsDataURL(b)})}catch(e){return JSON.stringify({error:String(e)})}})()",
            value -> {
                if (!request.active() || value == null || "null".equals(value)) return;
                try {
                    JSONObject result = new JSONObject(new JSONArray("[" + value + "]").getString(0));
                    if (result.has("error")) { toast(App.t(R.string.web_download_failed, result.optString("error"))); return; }
                    String data = result.optString("data", "");
                    int comma = data.indexOf(',');
                    if (comma < 0 || !data.substring(0, comma).toLowerCase(java.util.Locale.ROOT).contains(";base64"))
                        throw new IOException("Data subtitle tidak valid");
                    byte[] bytes = Base64.decode(data.substring(comma + 1), Base64.DEFAULT);
                    if (bytes.length > MAX_CAPTURED_BLOB_BYTES) throw new IOException("Subtitle melebihi 30 MB");
                    String fileName = SubtitleFilename.normalize(result.optString("name", name), name,
                        SubtitleFilename.extensionOf(name, "srt"));
                    writeSubtitleBytes(request, fileName, bytes);
                } catch (Exception e) {
                    if (request.active()) toast(App.t(R.string.web_download_failed, e.getMessage()));
                }
            });
    }

    private void writeSubtitleBytes(PendingDownload request, String name, byte[] bytes) {
        App.io.execute(() -> {
            File temp = null;
            try {
                File dir = new File(getCacheDir(), "zimubaba-subs");
                if (!dir.exists() && !dir.mkdirs()) throw new IOException("Folder cache subtitle tidak dapat dibuat");
                temp = new File(dir, "pending_" + System.currentTimeMillis() + ".tmp");
                try (FileOutputStream out = new FileOutputStream(temp)) { out.write(bytes); }
                finishSubtitleFile(request, temp, name, request.mime);
            } catch (Exception e) {
                if (temp != null) temp.delete();
                String message = e.getMessage() == null ? "File subtitle tidak valid" : e.getMessage();
                runOnUiThread(() -> { if (request.active()) toast(App.t(R.string.web_download_failed, message)); });
            }
        });
    }

    private void finishSubtitleFile(PendingDownload request, File temp, String name, String mime) throws IOException {
        if (temp == null || !temp.isFile() || temp.length() <= 0 || temp.length() > 30L * 1024L * 1024L)
            throw new IOException("Ukuran subtitle tidak valid");
        byte[] prefix = new byte[(int) Math.min(8192L, temp.length())];
        int read;
        try (java.io.FileInputStream in = new java.io.FileInputStream(temp)) { read = in.read(prefix); }
        if (read <= 0) throw new IOException("File subtitle kosong");
        String text;
        if (read >= 2 && (prefix[0] & 255) == 0xFF && (prefix[1] & 255) == 0xFE)
            text = new String(prefix, 2, read - 2, java.nio.charset.StandardCharsets.UTF_16LE);
        else if (read >= 2 && (prefix[0] & 255) == 0xFE && (prefix[1] & 255) == 0xFF)
            text = new String(prefix, 2, read - 2, java.nio.charset.StandardCharsets.UTF_16BE);
        else text = new String(prefix, 0, read, java.nio.charset.StandardCharsets.UTF_8);
        String clean = text.replace("\uFEFF", "").replace("\u0000", "").trim();
        String lower = clean.toLowerCase(java.util.Locale.ROOT);
        String fileLower = String.valueOf(name).toLowerCase(java.util.Locale.ROOT);
        String ext = fileLower.matches("(?s).*\\.(srt|vtt|ass|ssa)$")
            ? fileLower.substring(fileLower.lastIndexOf('.') + 1) : "";
        String type = String.valueOf(mime).toLowerCase(java.util.Locale.ROOT);
        if (lower.startsWith("webvtt")) ext = "vtt";
        else if (lower.startsWith("[script info]") || lower.contains("\n[events]")) {
            if (!ext.equals("ssa")) ext = "ass";
        } else if (clean.contains("-->")) {
            if (!ext.equals("vtt") && !type.contains("vtt")) ext = "srt";
            else ext = "vtt";
        } else throw new IOException("Unduhan bukan subtitle SRT/VTT/ASS/SSA");

        String fallbackName = URLUtil.guessFileName(request.url, request.disposition, request.mime);
        final String resultName = SubtitleFilename.normalize(name, fallbackName, ext);
        // Keep the validated cache file for the active player, and additionally publish
        // a separate user-visible copy for Vivaldi / srthtml.
        String sourcePrefix = getIntent().getStringExtra("site");
        if (sourcePrefix == null || sourcePrefix.trim().isEmpty()) sourcePrefix = "website";
        sourcePrefix = sourcePrefix.replaceAll("[^A-Za-z0-9_-]", "_");
        boolean archived = saveWebSubtitleCopy(temp, resultName, ext, sourcePrefix);
        // Keep the release basename in the player cache for every website. A per-download
        // directory prevents equal release names from overwriting a file still used by the player.
        File handoffDir = new File(temp.getParentFile(), "handoff_" + System.currentTimeMillis());
        if (!handoffDir.isDirectory() && !handoffDir.mkdirs())
            throw new IOException("Folder handoff subtitle tidak dapat dibuat");
        File ready = new File(handoffDir, resultName);
        if (!temp.renameTo(ready)) {
            try (java.io.FileInputStream in = new java.io.FileInputStream(temp);
                 FileOutputStream out = new FileOutputStream(ready)) {
                byte[] buffer = new byte[8192]; int n;
                while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
            }
            temp.delete();
        }
        runOnUiThread(() -> {
            if (!request.active()) { ready.delete(); return; }
            setResult(RESULT_OK, new Intent().putExtra("subtitle_file", ready.getAbsolutePath())
                .putExtra("subtitle_name", resultName));
            Toast.makeText(this, archived
                ? "Subtitle disimpan di Download/StreamHub/Subtitles dan siap dipasang"
                : "Subtitle siap dipasang; salinan lokal tidak berhasil disimpan",
                Toast.LENGTH_LONG).show();
            finish();
        });
    }

    /**
     * Publish a second copy in shared Downloads after a website subtitle has passed validation.
     * This shared path serves Zimubaba, SubtitleCat, and future subtitle websites using
     * subtitle_download_return; it does not alter the underlying download transport.
     */
    private boolean saveWebSubtitleCopy(File source, String originalName, String ext, String sourcePrefix) {
        if (source == null || !source.isFile()) return false;
        String mime = "vtt".equals(ext) ? "text/vtt"
            : "srt".equals(ext) ? "application/x-subrip" : "text/plain";
        // Preserve the exact filename supplied by the subtitle download source for both providers.
        String displayName = originalName;
        Uri inserted = null;
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues values = new ContentValues();
                values.put(MediaStore.MediaColumns.DISPLAY_NAME, displayName);
                values.put(MediaStore.MediaColumns.MIME_TYPE, mime);
                values.put(MediaStore.MediaColumns.RELATIVE_PATH,
                    Environment.DIRECTORY_DOWNLOADS + "/StreamHub/Subtitles");
                values.put(MediaStore.MediaColumns.IS_PENDING, 1);
                inserted = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                if (inserted == null) return false;
                try (java.io.InputStream in = new java.io.FileInputStream(source);
                     OutputStream out = getContentResolver().openOutputStream(inserted, "w")) {
                    if (out == null) throw new IOException("Lokasi penyimpanan tidak tersedia");
                    byte[] buffer = new byte[16384];
                    int count;
                    while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
                }
                ContentValues ready = new ContentValues();
                ready.put(MediaStore.MediaColumns.IS_PENDING, 0);
                getContentResolver().update(inserted, ready, null, null);
                return true;
            }
            if (!granted(Manifest.permission.WRITE_EXTERNAL_STORAGE)) return false;
            File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "StreamHub/Subtitles");
            if (!dir.exists() && !dir.mkdirs()) return false;
            File target = new File(dir, displayName);
            try (java.io.InputStream in = new java.io.FileInputStream(source);
                 OutputStream out = new FileOutputStream(target)) {
                byte[] buffer = new byte[16384];
                int count;
                while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
            }
            return true;
        } catch (Exception e) {
            if (inserted != null) {
                try { getContentResolver().delete(inserted, null, null); } catch (Exception ignored) { }
            }
            android.util.Log.w("StreamHubSubtitle", "local Zimubaba copy failed: " + e.getClass().getSimpleName());
            return false;
        }
    }

    private void startDownload(PendingDownload request) {
        if (request == null || !request.active()) return;
        String url = request.url, ua = request.ua, disposition = request.disposition, mime = request.mime;
        String name = URLUtil.guessFileName(url, disposition, mime);
        if (url.startsWith("blob:") || url.startsWith("data:")) {
            WebView expectedWeb = request.expectedWeb;
            expectedWeb.evaluateJavascript("(async()=>{try{const r=await fetch(" + JSONObject.quote(url)
                + ");if(!r.ok)throw new Error('HTTP '+r.status);const b=await r.blob();if(b.size>31457280)throw new Error('File melebihi 30 MB');"
                + "const f=new FileReader();return await new Promise((resolve,reject)=>{f.onload=()=>resolve(JSON.stringify({data:f.result,name:window.__dl||"
                + JSONObject.quote(name) + "}));f.onerror=reject;f.readAsDataURL(b)})}catch(e){return JSON.stringify({error:String(e)})}})()",
                value -> {
                    if (!request.active() || value == null || "null".equals(value)) return;
                    try {
                        JSONObject result = new JSONObject(new JSONArray("[" + value + "]").getString(0));
                        if (result.has("error")) { toast(App.t(R.string.web_download_failed, result.optString("error"))); return; }
                        String data = result.optString("data", "");
                        int comma = data.indexOf(',');
                        if (comma < 0 || !data.substring(0, comma).toLowerCase(java.util.Locale.ROOT).contains(";base64"))
                            throw new IOException("Data unduhan tidak valid");
                        byte[] bytes = Base64.decode(data.substring(comma + 1), Base64.DEFAULT);
                        if (bytes.length > 30 * 1024 * 1024) throw new IOException("File melebihi 30 MB");
                        String fileName = result.optString("name", name).replaceAll("[\\\\/:*?\"<>|]", "_");
                        if (fileName.trim().isEmpty()) fileName = name;
                        try (OutputStream out = openDownload(fileName, mime == null ? "application/octet-stream" : mime)) {
                            if (out == null) throw new IOException("Lokasi unduhan tidak tersedia");
                            out.write(bytes);
                        }
                        if (request.active()) toast(App.t(R.string.web_downloading, fileName));
                    } catch (Exception e) {
                        if (request.active()) toast(App.t(R.string.web_download_failed, e.getMessage()));
                    }
                });
            return;
        }
        try {
            // DownloadManager follows redirects internally. Do not attach WebView session
            // cookies here: they may be replayed to a different host by the system downloader.
            DownloadManager.Request r = new DownloadManager.Request(Uri.parse(url))
                .setMimeType(mime)
                .addRequestHeader("User-Agent", ua)
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name);
            if (!request.active()) return;
            ((DownloadManager) getSystemService(DOWNLOAD_SERVICE)).enqueue(r);
            if (request.active()) toast(App.t(R.string.web_downloading, name));
        } catch (Exception e) {
            if (request.active()) toast(App.t(R.string.web_download_failed, e.getMessage()));
        }
    }

    @Override public void onRequestPermissionsResult(int req, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(req, permissions, results);
        if (req != REQ_STORAGE) return;
        storagePermissionRequestActive = false;
        storagePermissionResultReady = true;
        storagePermissionGranted = results != null && results.length > 0
            && results[0] == PackageManager.PERMISSION_GRANTED
            && granted(Manifest.permission.WRITE_EXTERNAL_STORAGE);
        finishStoragePermissionResult();
    }

    private void finishStoragePermissionResult() {
        if (!storagePermissionResultReady || !resumed) return;
        storagePermissionResultReady = false;
        boolean allowed = storagePermissionGranted;
        storagePermissionGranted = false;
        PendingDownload request = pendingDownload;
        pendingDownload = null;
        if (request == null || !request.active()) return;
        if (allowed && granted(Manifest.permission.WRITE_EXTERNAL_STORAGE))
            startDownload(request);
        else toast(App.t(R.string.web_download_failed, "Izin penyimpanan ditolak"));
    }

    /** Types the title into the site's search box (assets/autosearch.js); the page calls AnantPlay.searched() once it has. */
    void autosearch(WebView v, String q, boolean pickOnly) {
        java.util.regex.Matcher y = java.util.regex.Pattern.compile("\\d{4}").matcher(String.valueOf(getIntent().getStringExtra("year")));
        try {
            v.evaluateJavascript(Sites.readAll(getAssets().open("autosearch.js")) + "(" + JSONObject.quote(q) + "," + JSONObject.quote(y.find() ? y.group() : "") + "," + pickOnly + ")", null);
        } catch (IOException ignored) { }
    }

    private static boolean safeBridgeUrl(String value) {
        if (value == null || value.length() > 8192 || !value.equals(value.trim())) return false;
        try {
            java.net.URL u = new java.net.URL(value);
            String scheme = u.getProtocol();
            return ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                && u.getHost() != null && !u.getHost().isEmpty() && u.getUserInfo() == null;
        } catch (Exception ignored) { return false; }
    }

    /** Resolve and validate page-discovered media URLs off the WebView UI thread. */
    private void validateMediaUrlAsync(String value, Bridge context, Runnable accepted) {
        if (!safeBridgeUrl(value) || context == null || !context.active()) return;
        App.io.execute(() -> {
            boolean allowed;
            try {
                NuvioNetworkGuard.validate(new java.net.URL(value));
                allowed = true;
            } catch (Exception blocked) {
                allowed = false;
                android.util.Log.w("StreamHubMedia", "candidate blocked by network guard host="
                    + safeMediaHost(value) + " reason=" + blocked.getClass().getSimpleName());
            }
            if (allowed) App.main.post(() -> {
                if (context.active()) accepted.run();
            });
        });
    }

    private static String safeMediaHost(String value) {
        try { return new java.net.URL(value).getHost(); }
        catch (Exception ignored) { return "invalid"; }
    }

    private static boolean isTrustedBridgeOrigin(WebView view, Uri sourceOrigin, boolean isMainFrame) {
        if (!isMainFrame || view == null || sourceOrigin == null) return false;
        try {
            Uri page = Uri.parse(view.getUrl());
            String pageScheme = page.getScheme(), sourceScheme = sourceOrigin.getScheme();
            String pageHost = page.getHost(), sourceHost = sourceOrigin.getHost();
            if (pageScheme == null || sourceScheme == null || pageHost == null || sourceHost == null) return false;
            if (!(pageScheme.equalsIgnoreCase("http") || pageScheme.equalsIgnoreCase("https"))) return false;
            if (!pageScheme.equalsIgnoreCase(sourceScheme) || !pageHost.equalsIgnoreCase(sourceHost)) return false;
            int pagePort = page.getPort() >= 0 ? page.getPort() : ("https".equalsIgnoreCase(pageScheme) ? 443 : 80);
            int sourcePort = sourceOrigin.getPort() >= 0 ? sourceOrigin.getPort() : ("https".equalsIgnoreCase(sourceScheme) ? 443 : 80);
            return pagePort == sourcePort;
        } catch (Exception ignored) {
            return false;
        }
    }

    private void handleWebBridgeMessage(String raw, boolean isMainFrame, WebView view) {
        if (!isMainFrame || !webCallbackActive(view) || !resumed || raw == null || raw.length() > 65536) return;
        try {
            JSONObject message = new JSONObject(raw);
            if (message.optInt("__streamhubBridge", 0) != 1) return;
            String token = message.optString("token", "");
            String messagePage = message.optString("page", "");
            String expectedUrl = view.getUrl();
            if (token.isEmpty() || !token.equals(bridgeToken) || messagePage.isEmpty()
                    || !java.util.Objects.equals(messagePage, expectedUrl)) return;
            int expectedNavigation = navigationGeneration, expectedEpisode = episodeRequestGeneration;
            Bridge bridge = new Bridge(view, expectedNavigation, expectedEpisode, expectedUrl, token);
            if (!bridge.active()) return;
            String name = message.optString("name", "");
            JSONArray args = message.optJSONArray("args");
            if (args == null || args.length() > 5) return;
            if ("blobName".equals(name)) {
                if (subtitleReturnMode() && args.length() == 2)
                    acceptSubtitleBlobName(args.optString(0), args.optString(1));
                return;
            }
            if ("blobChunk".equals(name)) {
                if (subtitleReturnMode() && (args.length() == 4 || args.length() == 5))
                    acceptSubtitleBlobChunk(args.optString(0), args.optInt(1, -1), args.optInt(2, -1),
                        args.optString(3), args.length() == 5 ? args.optString(4) : "");
                return;
            }
            // Only media metadata can be forwarded from an iframe by WEB_BRIDGE_HOOK.
            // State-changing UI actions remain callable only by the top-level document.
            switch (name) {
                case "servers":
                    if (args.length() >= 2) bridge.servers(args.optString(0), args.optInt(1));
                    break;
                case "subtitle":
                    if (args.length() >= 3) bridge.subtitle(args.optString(0), args.optString(1), args.optString(2));
                    break;
                case "html5":
                    if (args.length() >= 3) bridge.html5(args.optString(0), args.optString(1), args.optString(2));
                    break;
                case "stream":
                    if (args.length() >= 4) bridge.stream(args.optString(0), args.optBoolean(1), args.optString(2), args.optString(3));
                    break;
                case "episodeFound": if (args.length() >= 1) bridge.episodeFound(args.optInt(0, -1)); break;
                case "scanDone": if (args.length() >= 1) bridge.scanDone(args.optInt(0, -1)); break;
                case "searched": bridge.searched(); break;
                case "picked": bridge.picked(); break;
                case "poster": if (args.length() >= 1) bridge.poster(args.optString(0)); break;
                case "videoPlaying": bridge.videoPlaying(); break;
                case "xdramaFrame":
                    if (args.length() >= 2) appendXDramaFrameDiagnostic(args.optString(0), args.optString(1));
                    break;
                default: break;
            }
        } catch (Exception ignored) { }
    }

    public class Bridge {
        private final WebView expectedWeb;
        private final int expectedNavigation, expectedEpisode, expectedSnifferGeneration;
        private final String expectedUrl, expectedToken;

        Bridge(WebView view, int nav, int episode, String url, String token) {
            expectedWeb = view;
            expectedNavigation = nav;
            expectedEpisode = episode;
            expectedSnifferGeneration = sniffer.generation();
            expectedUrl = url;
            expectedToken = token;
        }

        boolean active() {
            return bridgeContextActive(expectedWeb, expectedNavigation, expectedEpisode, expectedUrl, expectedToken)
                && sniffer.generation() == expectedSnifferGeneration;
        }

        // A frame found server buttons: keep them for the native player's Servers list
        @JavascriptInterface public void servers(String json, int gen) {
            if (json == null || json.length() > 65536) return;
            try {
                JSONArray a = new JSONArray(json);
                App.main.post(() -> {
                    try {
                        if (!active() || gen != scanGen || gen < listsGen) return;   // an answer to an older scan
                        if (gen > listsGen) { servers.clear(); qualities.clear(); listsGen = gen; }   // the first answer to a newer one starts the lists afresh
                        int limit = Math.min(a.length(), 100);
                        for (int i = 0; i < limit; i++) {
                            JSONObject item = a.optJSONObject(i);
                            if (item != null && "a".equals(item.optString("kind"))) { audios.clear(); break; }
                        }
                        for (int i = 0; i < limit; i++) {
                            JSONObject o = a.optJSONObject(i);
                            if (o == null) continue;
                            String kind = o.optString("kind", "");
                            if (!"q".equals(kind) && !"a".equals(kind) && !"s".equals(kind)) continue;
                            String key = o.optString("k", ""), label = o.optString("label", "");
                            if (key.isEmpty() || key.length() > 256 || label.length() > 256) continue;
                            if ("a".equals(kind) && NOT_AUDIO.matcher(label).find()) continue;   // a quality menu read as languages: no Sub / Dub on a movie
                            ("q".equals(kind) ? qualities : "a".equals(kind) ? audios : servers)
                                .put(key, new String[]{label, o.optBoolean("on") ? "1" : ""});
                        }
                    } catch (Exception ignored) { }
                });
            } catch (Exception ignored) { }
        }

        // A frame's player exposes a subtitle file it has not downloaded yet (a <track> or its settings).
        @JavascriptInterface public void subtitle(String url, String label, String page) {
            if (!active() || !safeBridgeUrl(url)) return;
            if (label != null && label.length() > 160) label = label.substring(0, 160);
            final String subtitleLabel = label;
            Map<String, String> h = new HashMap<>();
            try {
                if (safeBridgeUrl(page)) {
                    android.net.Uri p = android.net.Uri.parse(page);
                    h.put("Referer", page);
                    h.put("Origin", p.getScheme() + "://" + p.getAuthority());
                }
            } catch (Exception ignored) { }
            validateMediaUrlAsync(url, this, () -> sniffer.subtitle(url, subtitleLabel, h));
        }

        // A real HTML5 <video> element selected this MP4 source. Preserve the signed URL and page origin.
        @JavascriptInterface public void html5(String url, String type, String page) {
            if (!active() || !safeBridgeUrl(url)) return;
            android.util.Log.i("StreamHubMedia", "HTML5 source received type="
                + (type == null ? "unknown" : type.toLowerCase(java.util.Locale.ROOT))
                + " host=" + safeMediaHost(url));
            String clean = url.toLowerCase(java.util.Locale.ROOT);
            boolean hls = (type != null && type.matches("(?i).*(application/x-mpegurl|application/vnd\\.apple\\.mpegurl|application/mpegurl).*"))
                || clean.contains("stream-loader.php") && clean.contains("pl=2")
                || clean.contains("stream_optim=");
            boolean mp4 = type != null && type.matches("(?i).*video/mp4.*");
            boolean dash = type != null && type.matches("(?i).*application/dash\\+xml.*");
            if (!Sniffer.isMp4(url) && !mp4 && !hls && !dash) return;
            Map<String, String> h = new HashMap<>(sniffer.headersFor(url));
            if (safeBridgeUrl(page)) {
                h.put("Referer", page);
                try {
                    android.net.Uri p = android.net.Uri.parse(page);
                    if (p.getHost() != null) h.put("Origin", p.getScheme() + "://" + p.getAuthority());
                } catch (Exception ignored) { }
            }
            validateMediaUrlAsync(url, this, () ->
                sniffer.html5(url, h, mp4, dash));
        }

        // A frame saw a playlist go by (found by its content): treat it like a .m3u8 / .mpd request
        @JavascriptInterface public void stream(String url, boolean dash, String referer, String origin) {
            if (!active() || !safeBridgeUrl(url)) return;
            android.util.Log.i("StreamHubMedia", "playlist source received type="
                + (dash ? "DASH" : "HLS") + " host=" + safeMediaHost(url));
            Map<String, String> h = new HashMap<>();
            if (safeBridgeUrl(referer)) h.put("Referer", referer);
            if (safeBridgeUrl(origin)) h.put("Origin", origin);
            validateMediaUrlAsync(url, this, () -> sniffer.manifest(url, dash, h));
        }

        // The page's own frame has finished looking for servers
        @JavascriptInterface public void episodeFound(int requestGeneration) {
            if (!active() || requestGeneration != expectedEpisode) return;
            episodeFound = true;
            runOnUiThread(() -> {
                if (!active()) return;
                step(App.t(R.string.web_step_play), sorry());
                if (!holdForEpisode) return;
                holdForEpisode = false;
                sniffer.switching();
                rotateBridgeToken(expectedWeb, expectedUrl);   // the first episode's stream is not the one: wait for the picked one's
            });
        }

        @JavascriptInterface public void scanDone(int requestGeneration) {
            if (!active() || requestGeneration != scanGen) return;
            final WebView expectedWeb = web;
            final int nav = navigationGeneration, episode = episodeRequestGeneration;
            final String url = expectedWeb == null ? null : expectedWeb.getUrl();
            postPageAction(expectedWeb, nav, episode, url, 250, () -> {
                if (requestGeneration != scanGen) return;
                scanDone = true;
                if (tryPreferredAudio()) return;   // the page restarts in your language: the hand-off follows with that stream
                if (handoffWaiting) { App.main.removeCallbacks(waitedHandoff); waitedHandoff.run(); }
            }, null);
        }

        // Native player hand-off uses a main-frame-only custom URL handled by WebViewClient.
        // It is deliberately not exposed as a JavascriptInterface callable by arbitrary iframes.

        @JavascriptInterface public void searched() {
            if (active()) pendingQuery = null;
        }

        // The title was pressed among the results: its page is next (a single-page site shows it without a new load)
        @JavascriptInterface public void picked() {
            if (!active()) return;
            pendingPick = null;
            runOnUiThread(() -> {
                if (!active()) return;
                int[] ep = episodeAfterLoad;
                if (ep == null) { hideOpening(); return; }
                step(App.t(R.string.web_opening_episode, ep[0], ep[1]), App.t(R.string.web_pick_episode, ep[0], ep[1]));
                final WebView expectedWeb = web;
                final int nav = navigationGeneration, episode = episodeRequestGeneration;
                final String url = expectedWeb == null ? null : expectedWeb.getUrl();
                postPageAction(expectedWeb, nav, episode, url, 4000, () -> {
                    if (episodeAfterLoad == ep) {
                        episodeAfterLoad = null;
                        pressEpisode(ep[0], ep[1]);
                    }
                }, null);
            });
        }

        // Blob writes are intentionally not exposed to page JavaScript. No in-repository
        // page script uses this legacy method; normal downloads go through DownloadManager
        // and the user-visible WebView download flow.

        @JavascriptInterface public void poster(String src) {
            if (!active() || !safeBridgeUrl(src)) return;
            lastPoster = src;
            lastPosterAt = SystemClock.uptimeMillis();
        }

        // Clean video mode: hide page layers over a playing video (a big stutter fix for 4K on weak TV chips)
        /** Called every second while a big video plays on the page (any frame). */
        @JavascriptInterface public void videoPlaying() {
            if (active()) Pointer.videoAt = SystemClock.uptimeMillis();
        }

        @JavascriptInterface public boolean cleanVideo() {
            return App.prefs.getBoolean("cleanvideo", true);
        }

        // Pointer mode: the page's remote-control highlight stays off
        @JavascriptInterface public boolean pointer() {
            return pointer != null && pointer.on;
        }

        // Remote-control clicks aren't touches, so the page tells us which link was clicked
        @JavascriptInterface public void clicked(String href) {
            if (!active() || !safeBridgeUrl(href)) return;
            lastClicked = href;
            lastClickedAt = SystemClock.uptimeMillis();
        }
    }

    OutputStream openDownload(String name, String mime) throws IOException {
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            cv.put(MediaStore.MediaColumns.MIME_TYPE, mime);
            return getContentResolver().openOutputStream(getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv));
        }
        return new FileOutputStream(new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), name));
    }

    void openChooser() {
        if (fileCb == null || !fileContextActive()) { cancelFileChooser(); return; }
        try {
            Intent intent = fileParams.createIntent();
            startActivityForResult(Intent.createChooser(intent, null), REQ_FILE);
        } catch (Exception e) {
            finishFile(null);
        }
    }

    boolean fileContextActive() {
        return fileCb != null && fileWeb != null && webCallbackActive(fileWeb)
            && fileNavigationGeneration == navigationGeneration
            && fileEpisodeGeneration == pageEpisodeGeneration
            && java.util.Objects.equals(fileUrl, fileWeb.getUrl());
    }

    void cancelFileChooser() {
        ValueCallback<Uri[]> callback = fileCb;
        fileCb = null;
        fileParams = null;
        fileWeb = null;
        fileUrl = null;
        pendingFileUris = null;
        pendingFileResultReady = false;
        if (callback != null) {
            try { callback.onReceiveValue(null); } catch (Exception ignored) { }
        }
    }

    void finishFile(Uri[] out) {
        if (fileCb == null) return;
        if (!resumed && !destroying) {
            pendingFileUris = out;
            pendingFileResultReady = true;
            return;
        }
        ValueCallback<Uri[]> callback = fileCb;
        boolean valid = fileContextActive();
        fileCb = null;
        fileParams = null;
        fileWeb = null;
        fileUrl = null;
        if (callback != null) {
            try { callback.onReceiveValue(valid ? out : null); } catch (Exception ignored) { }
        }
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_PLAY) {
            if (xdramaDiagPage) {
                String nativeReport = App.prefs.getString("xdrama_native_diag", "");
                boolean addedNativeReport = nativeReport != null && !nativeReport.trim().isEmpty();
                synchronized (xdramaDiagLock) {
                    if (addedNativeReport) {
                        appendXDramaReportLocked("nativePlayerRequests\n" + nativeReport);
                        // The first page-only report may already have been shown before handoff.
                        // Reopen it once so the native 403 details are available to copy.
                        xdramaDiagReportShown = false;
                    } else {
                        appendXDramaReportLocked("nativePlayerRequests: no request diagnostics captured");
                    }
                }
                if (addedNativeReport) showXDramaDiagnosticReport();
            }
            if (!webCallbackActive(web) || !awaitingPlayerResult) return;
            pendingPlayerResult = true;
            pendingPlayerResume = data != null && data.getBooleanExtra("streamhub_browser_resume", false);
            if (resumed) resumePageCallbacks();
            return;
        }
        if (req != REQ_FILE || fileCb == null) return;
        if (!fileContextActive()) { finishFile(null); return; }
        Uri[] out = null;
        if (res == RESULT_OK) {
            ClipData clip = data == null ? null : data.getClipData();
            if (clip != null) {
                out = new Uri[clip.getItemCount()];
                for (int i = 0; i < out.length; i++) out[i] = clip.getItemAt(i).getUri();
            } else if (data != null && data.getData() != null) out = new Uri[]{data.getData()};
        }
        finishFile(out);
    }

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        if (e.getAction() == KeyEvent.ACTION_DOWN)
            userGestureAt = SystemClock.uptimeMillis();
        if (Home.holdBack(this, e)) return true;
        int k = e.getKeyCode();
        // OK on the remote while the "Opening" screen is up shows the page (and is not pressed on the page behind it). Only a press that
        // started on the screen counts: the release of the OK that pressed Next episode in the player arrives here after the player
        // closed, and must not take the screen down the moment it goes up
        if (k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER) {
            boolean up = e.getAction() == KeyEvent.ACTION_UP;
            if (opening != null && opening.getVisibility() == View.VISIBLE) {
                if (!up && e.getRepeatCount() == 0) okOnScreen = true;
                if (up && okOnScreen) hideOpening();
                if (up) okOnScreen = false;
                return true;
            }
            if (up && okOnScreen) { okOnScreen = false; return true; }
        }
        if ((k == KeyEvent.KEYCODE_MEDIA_PLAY || k == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) && sniffer.has()) {
            if (e.getAction() == KeyEvent.ACTION_UP) playNative();
            return true;
        }
        return pointer != null ? pointer.dispatch(e) : super.dispatchKeyEvent(e);
    }

    // Menu on the remote: reload, WARP for this site, pointer / focus mode
    @Override public boolean onKeyUp(int k, KeyEvent e) {
        if (k != KeyEvent.KEYCODE_MENU) return super.onKeyUp(k, e);
        String key = siteKey();
        boolean off = Warp.bypassed(key);
        List<String> items = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        items.add(App.t(R.string.web_reload));
        acts.add(web::reload);
        if (sniffer.has()) { items.add(App.t(R.string.web_play_native)); acts.add(this::playNative); }
        boolean nat = App.prefs.getBoolean("native", true);
        items.add(App.t(nat ? R.string.web_native_auto : R.string.web_native_off));
        acts.add(() -> { App.prefs.edit().putBoolean("native", !nat).apply(); toast(App.t(nat ? R.string.web_native_off_toast : R.string.web_native_on_toast)); });
        items.add(App.t(off ? R.string.web_use_warp : R.string.web_no_warp, key));
        acts.add(() -> { Warp.setBypassed(key, !off); Warp.route(off, web::reload); toast(App.t(off ? R.string.web_warp_on_site : R.string.web_site_direct)); });
        if (pointer != null) {
            items.add(App.t(pointer.on ? R.string.web_to_focus : R.string.web_to_pointer));
            acts.add(() -> { pointer.okSwitched = false; pointer.switchMode(); });
        }
        boolean clean = App.prefs.getBoolean("cleanvideo", true);
        items.add(App.t(clean ? R.string.web_smooth_on : R.string.web_smooth_off));
        acts.add(() -> { App.prefs.edit().putBoolean("cleanvideo", !clean).apply(); toast(App.t(clean ? R.string.web_smooth_off_toast : R.string.web_smooth_on_toast)); });
        items.add(App.t(R.string.web_back_home));
        acts.add(() -> Home.goHome(this));
        final PendingPageDialog[] pendingRef = new PendingPageDialog[1];
        AlertDialog menu = new AlertDialog.Builder(this).setTitle(site)
            .setItems(items.toArray(new String[0]), (d, i) -> {
                if (pendingRef[0] != null && pendingRef[0].resolve()) acts.get(i).run();
            }).create();
        pendingRef[0] = newPageDialog(web, web.getUrl(), () -> { }, menu);
        if (pendingRef[0] != null) pendingRef[0].show();
        return true;
    }

    String siteKey() {
        return siteOf(String.valueOf(Uri.parse(siteUrl).getHost()));
    }

    // Cloudflare's "Attention Required" is a hard block of WARP's shared address: retry this site direct, once, and remember it
    void cloudflareCheck(WebView v) {
        String title = String.valueOf(v.getTitle());
        String key = siteKey();
        if (title.startsWith("Attention Required") && !Warp.bypassed(key) && Warp.state == Warp.State.ON) {
            Warp.setBypassed(key, true);
            toast(App.t(R.string.web_cf_blocked, key));
            Warp.route(false, v::reload);
        } else if (title.startsWith("Just a moment")) {
            toast(App.t(App.tv ? R.string.web_cf_check_tv : R.string.web_cf_check));
        }
    }

    @Override public void onBackPressed() {
        if (fullscreen != null) chrome.onHideCustomView();
        else if (opening.getVisibility() == View.VISIBLE) hideOpening();   // see the page
        else closePopupOrGoBack();
    }

    /**
     * The backdrop goes up (or says the next thing the app is doing) and the 40 s wait starts over; if nothing moves on it comes down
     * by itself, with `giveUp` as a note. Not after you looked at the page, until the app starts something new.
     */
    private void cancelOpeningGiveUp() {
        App.main.removeCallbacks(openingGiveUp);
        openingGiveUp = () -> { };
    }

    private void scheduleOpeningGiveUp(long delayMillis) {
        App.main.removeCallbacks(openingGiveUp);
        openingGiveUp = () -> {
            if (destroying || opening == null || dismissed) return;
            if (openingFailurePending) hideOpening();
            else fail(openingGiveUpNote);
        };
        App.main.postDelayed(openingGiveUp, Math.max(0L, delayMillis));
    }

    void step(String text, String giveUp) {
        step("load", text, giveUp);
    }

    /** `gif`: the cat for this moment, load | done (ignored without the cats). */
    void step(String gif, String text, String giveUp) {
        if (dismissed || opening == null) return;
        if (openingGif != null && !gif.equals(openingGif.want)) openingGif.play(gif);
        openingText.setText(text);
        opening.setVisibility(View.VISIBLE);
        openingGiveUpNote = giveUp;
        openingFailurePending = false;
        scheduleOpeningGiveUp(40000);
    }

    /** Stuck: the backdrop says so for a few seconds, then the page is yours (the note is also a toast when no backdrop is up). */
    void fail(String note) {
        if (isFinishing() || opening == null) return;
        if (opening.getVisibility() != View.VISIBLE) { if (note != null) toast(note); return; }
        if (openingGif != null) openingGif.play("fail");
        openingText.setText(note != null ? note : App.t(R.string.web_step_failed));
        openingFailurePending = true;
        scheduleOpeningGiveUp(4000);
    }

    /** What to tell when playing never started: the episode to pick by hand, if one was asked for. */
    String sorry() {
        int e = getIntent().getIntExtra("episode", 0);
        return e > 0 ? App.t(R.string.web_pick_episode, Math.max(1, getIntent().getIntExtra("season", 0)), e) : null;
    }

    void hideOpening() {
        dismissed = true;
        openingFailurePending = false;
        if (opening != null) opening.setVisibility(View.GONE);
        cancelOpeningGiveUp();
    }

    /** A round Home button over the page (phones), top right where the player has it too. */
    void addCatalogScanButton(FrameLayout root) {
        int size = Home.dp(this, 40);
        TextView b = new TextView(this);
        b.setText("▦");
        b.setTextColor(Home.ACCENT);
        b.setTextSize(22);
        b.setGravity(Gravity.CENTER);
        b.setBackground(new android.graphics.drawable.GradientDrawable() {{
            setShape(android.graphics.drawable.GradientDrawable.OVAL);
            setColor(0x99000000);
        }});
        b.setContentDescription("Pindai katalog halaman ini");
        b.setOnClickListener(v -> {
            String current = web == null ? null : web.getUrl();
            if (current == null || !current.matches("(?i)^https?://.+")) current = siteUrl;
            String rootUrl = getIntent().getStringExtra("siteRootUrl");
            if (rootUrl == null || rootUrl.isEmpty()) rootUrl = siteUrl;
            String id = getIntent().getStringExtra("siteId");
            if (id == null || id.isEmpty()) id = CustomSites.id(rootUrl);
            String file = getIntent().getStringExtra("indexFile");
            if (file == null || file.isEmpty()) file = WebsiteIndexer.fileName(id);
            Intent scan = new Intent(this, SiteScanActivity.class)
                .putExtra("url", current).putExtra("name", site)
                .putExtra("siteId", id).putExtra("indexFile", file).putExtra("siteRootUrl", rootUrl);
            startActivity(scan);
        });
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(size, size, Gravity.TOP | Gravity.END);
        lp.setMargins(0, Home.dp(this, 10) + (urlBar == null ? 0 : urlBar.getLayoutParams().height), Home.dp(this, 154), 0);
        root.addView(b, lp);
        FloatingButtonDrag.attach(b, root, "catalog_scan");
    }

    void addCurrentPageButton(FrameLayout root) {
        int size = Home.dp(this, 40);
        TextView b = new TextView(this);
        b.setText("+");
        b.setTextColor(Home.ACCENT);
        b.setTextSize(30);
        b.setTypeface(null, Typeface.BOLD);
        b.setGravity(Gravity.CENTER);
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        bg.setColor(0x99000000);
        b.setBackground(bg);
        b.setContentDescription("Tambah halaman film ke katalog website");
        b.setOnClickListener(v -> {
            String current = web == null ? null : web.getUrl();
            if (current == null || !current.matches("(?i)^https?://.+")) {
                toast("Halaman website belum siap.");
                return;
            }
            EditText input = field(this, "Alamat halaman film", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
            // Prefill the editable value, not the hint; hint-only URLs are submitted as empty strings.
            input.setText(current);
            input.setSingleLine(true);
            input.setSelectAllOnFocus(true);
            input.requestFocus();
            String expectedUrl = web.getUrl();
            int expectedNavigation = navigationGeneration, expectedEpisode = episodeRequestGeneration;
            AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Tambah halaman ke website")
                .setMessage("Simpan halaman film yang sedang dibuka sebagai sumber katalog website? StreamHub akan mencoba mengambil judul, poster, dan tautan video.")
                .setView(box(this, input)).create();
            PendingPageDialog pending = newPageDialog(web, expectedUrl, () -> { }, dialog);
            if (pending == null) return;
            dialog.setButton(DialogInterface.BUTTON_POSITIVE, "Tambah", (d, w) -> {
                if (!pending.resolve()) return;
                String address = input.getText().toString().trim();
                CustomSites.add(this, address, message -> App.main.post(() -> {
                    if (pageContextActive(web, expectedNavigation, expectedEpisode, expectedUrl))
                        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
                }));
            });
            dialog.setButton(DialogInterface.BUTTON_NEGATIVE, getString(android.R.string.cancel), (d, w) -> pending.cancel());
            pending.show();
        });
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(size, size, Gravity.TOP | Gravity.END);
        lp.setMargins(0, Home.dp(this, 10) + (urlBar == null ? 0 : urlBar.getLayoutParams().height), Home.dp(this, 108), 0);
        root.addView(b, lp);
        FloatingButtonDrag.attach(b, root, "add_page");
    }

    void addHomeButton(FrameLayout root) {
        int size = Home.dp(this, 40);
        ImageView b = new ImageView(this);
        b.setImageResource(R.drawable.ic_p_home);
        b.setColorFilter(Home.ACCENT);   // the player's house is the same
        b.setPadding(size / 6, size / 6, size / 6, size / 6);
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        bg.setColor(0x99000000);   // darker than the player's: pages are bright
        b.setBackground(bg);
        b.setContentDescription(App.t(R.string.player_home));
        b.setOnClickListener(v -> Home.goHome(this));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(size, size, Gravity.TOP | Gravity.END);
        lp.setMargins(0, Home.dp(this, 10) + (urlBar == null ? 0 : urlBar.getLayoutParams().height), Home.dp(this, 16), 0);
        root.addView(b, lp);
        FloatingButtonDrag.attach(b, root, "home");
    }

    void addRefreshButton(FrameLayout root) {
        int size = Home.dp(this, 40);
        TextView b = new TextView(this);
        b.setText("↻");
        b.setTextColor(Home.ACCENT);
        b.setTextSize(29);
        b.setTypeface(null, Typeface.BOLD);
        b.setGravity(Gravity.CENTER);
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        bg.setColor(0x99000000);
        b.setBackground(bg);
        b.setContentDescription("Muat ulang halaman");
        b.setOnClickListener(v -> {
            if (web == null) return;
            hideOpening();
            sniffer.fresh();
            rotateBridgeToken(web, web.getUrl());
            web.stopLoading();
            web.reload();
        });
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(size, size, Gravity.TOP | Gravity.END);
        lp.setMargins(0, Home.dp(this, 10) + (urlBar == null ? 0 : urlBar.getLayoutParams().height), Home.dp(this, 62), 0);
        root.addView(b, lp);
        FloatingButtonDrag.attach(b, root, "refresh");
    }

    // An open pop-up on the page gets closed first (the page script knows); otherwise Back leaves as usual.
    // The answer comes back asynchronously, so a stuck page can't make Back dead: after 400 ms we go back anyway.
    void closePopupOrGoBack() {
        if (!webCallbackActive(web) || !resumed) return;
        if (spatnav == null) { goBackOrFinish(); return; }
        final boolean[] answered = {false};
        final WebView expectedWeb = web;
        final int expectedNavigation = navigationGeneration, expectedEpisode = episodeRequestGeneration;
        final String expectedUrl = expectedWeb.getUrl();
        Runnable finishBack = () -> {
            if (answered[0]) return;
            answered[0] = true;
            if (pageContextActive(expectedWeb, expectedNavigation, expectedEpisode, expectedUrl)) goBackOrFinish();
        };
        expectedWeb.evaluateJavascript("window.__fpBack ? __fpBack() : false", v -> {
            if (answered[0]) return;
            if (!pageContextActive(expectedWeb, expectedNavigation, expectedEpisode, expectedUrl)) {
                answered[0] = true;
                return;
            }
            answered[0] = true;
            if (!"true".equals(v)) goBackOrFinish();
        });
        postPageAction(expectedWeb, expectedNavigation, expectedEpisode, expectedUrl, 400, finishBack, () -> answered[0] = true);
    }

    void goBackOrFinish() {
        if (web.canGoBack()) web.goBack(); else finish();
    }

    @Override protected void onStop() {
        hideOpening();   // the player is on screen now: the page is what you find when you come back
        super.onStop();
    }

    private static String encodeChoices(Map<String, String[]> choices) {
        JSONObject encoded = new JSONObject();
        try {
            for (Map.Entry<String, String[]> entry : choices.entrySet()) {
                String[] value = entry.getValue();
                if (entry.getKey() == null || value == null || value.length < 2) continue;
                JSONArray pair = new JSONArray();
                pair.put(value[0] == null ? "" : value[0]);
                pair.put(value[1] == null ? "" : value[1]);
                encoded.put(entry.getKey(), pair);
            }
        } catch (Exception ignored) { }
        return encoded.toString();
    }

    private static void restoreChoices(Map<String, String[]> target, String raw) {
        target.clear();
        if (raw == null || raw.length() > 65536) return;
        try {
            JSONObject encoded = new JSONObject(raw);
            JSONArray names = encoded.names();
            if (names == null) return;
            for (int i = 0; i < Math.min(names.length(), 100); i++) {
                String key = names.optString(i, "");
                JSONArray pair = encoded.optJSONArray(key);
                if (key.isEmpty() || key.length() > 256 || pair == null || pair.length() < 2) continue;
                String label = pair.optString(0, ""), selected = pair.optString(1, "");
                if (label.length() > 256 || selected.length() > 1) continue;
                target.put(key, new String[]{label, selected});
            }
        } catch (Exception ignored) { }
    }

    @Override protected void onSaveInstanceState(Bundle outState) {
        if (web != null && !destroying && web.getParent() != null) {
            Bundle webState = new Bundle();
            try {
                android.webkit.WebBackForwardList history = web.saveState(webState);
                if (history != null && history.getSize() > 0) outState.putBundle(STATE_WEBVIEW, webState);
            } catch (Exception ignored) { }
        }
        outState.putString("streamhub_pending_query", pendingQuery);
        outState.putString("streamhub_pending_pick", pendingPick);
        outState.putInt("streamhub_search_tries", searchTries);
        outState.putBoolean("streamhub_page_error", pageError);
        outState.putBoolean("streamhub_dismissed", dismissed);
        outState.putInt("streamhub_scan_generation", scanGen);
        outState.putInt("streamhub_lists_generation", listsGen);
        outState.putString("streamhub_audios_at", audiosAt);
        outState.putString("streamhub_servers", encodeChoices(servers));
        outState.putString("streamhub_qualities", encodeChoices(qualities));
        outState.putString("streamhub_audios", encodeChoices(audios));
        outState.putBoolean("streamhub_episode_resolution_pending", episodeResolutionPending);
        outState.putInt("streamhub_episode_resolution_season", episodeResolutionSeason);
        outState.putInt("streamhub_episode_resolution_number", episodeResolutionNumber);
        outState.putString("streamhub_episode_resolution_fallback", episodeResolutionFallback);
        if (episodeAfterLoad != null) outState.putIntArray("streamhub_episode_after_load", episodeAfterLoad);
        outState.putBoolean("streamhub_hold_for_episode", holdForEpisode);
        outState.putBoolean("streamhub_awaiting_player_result", awaitingPlayerResult);
        outState.putBoolean("streamhub_pending_player_result", pendingPlayerResult);
        outState.putBoolean("streamhub_pending_player_resume", pendingPlayerResume);
        outState.putString("streamhub_player_return_url", playerReturnUrl);
        outState.putInt("streamhub_player_return_season", playerReturnSeason);
        outState.putInt("streamhub_player_return_episode", playerReturnEpisode);
        super.onSaveInstanceState(outState);
    }

    private void startInitialPage(WebView expected) {
        if (!initialRouteReady || initialPageStarted || !resumed || !webCallbackActive(expected)) return;
        initialPageStarted = true;
        boolean restored = false;
        if (pendingWebRestoreState != null) {
            try {
                android.webkit.WebBackForwardList history = expected.restoreState(pendingWebRestoreState);
                restored = history != null && history.getSize() > 0 && history.getCurrentItem() != null;
            } catch (Exception ignored) { }
            pendingWebRestoreState = null;
        }
        if (!restored) {
            pageReady = false;
            int season = getIntent().getIntExtra("season", 0);
            int episode = getIntent().getIntExtra("episode", 0);
            if (show != null && show.series() && episode > 0 && pendingEpisode == null)
                openEpisode(Math.max(1, season), episode, initialPageUrl);
            else expected.loadUrl(initialPageUrl);
        } else {
            pageReady = expected.getProgress() >= 100;
            rotateBridgeToken(expected, expected.getUrl());
            if (pageReady && !deferredPageFinished) {
                deferredPageFinished = true;
                deferredPageFinishedUrl = expected.getUrl();
                deferredPageFinishedNavigation = navigationGeneration;
            }
        }
        expected.requestFocus();
    }

    private void processPageFinished(WebView expectedWeb, String url, int expectedNavigation, int expectedEpisodeRequest) {
        if (!resumed || !webCallbackActive(expectedWeb) || !isCurrentPage(expectedWeb, url, expectedNavigation)
                || episodeRequestGeneration != expectedEpisodeRequest) return;
        pageReady = true;
        scheduleXDramaDiagnostics(expectedWeb, url, expectedNavigation, expectedEpisodeRequest);
        if (urlBar != null) urlBar.setText(url);
        injectSubtitleCatOriginalLinks(expectedWeb, url, expectedNavigation);
        if (subtitleReturnMode() && "SubtitleCat".equalsIgnoreCase(getIntent().getStringExtra("site"))
                && getIntent().getBooleanExtra("subtitlecat_auto_original", false)
                && !subtitleCatAutoDownloadStarted && isSubtitleCatDetail(url)) {
            String original = subtitleCatOriginalUrl(url);
            if (original != null) {
                subtitleCatAutoDownloadStarted = true;
                download(original, expectedWeb.getSettings().getUserAgentString(), "", "application/x-subrip", -1L);
            }
        }
        if (pageError) { resumePendingEpisode(); return; }
        cloudflareCheck(expectedWeb);
        expectedWeb.evaluateJavascript(DL_HOOK, null);
        if (spatnav != null && !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT))
            expectedWeb.evaluateJavascript(spatnav, null);
        if (pointer != null && pointer.on) expectedWeb.evaluateJavascript("window.__fpClear&&__fpClear()", null);
        String q = pendingQuery;
        if (q != null && searchTries++ < 4) { step(App.t(R.string.web_step_search), null); autosearch(expectedWeb, q, false); }
        else if (pendingPick != null && searchTries++ < 8) {
            step(App.t(R.string.web_step_search), null);
            autosearch(expectedWeb, pendingPick, true);
        }
        if (playAfterLoad) {
            step(App.t(R.string.web_step_play), sorry());
            for (long at : new long[]{2500, 6000}) postPageAction(expectedWeb, expectedNavigation,
                    expectedEpisodeRequest, url, at, () -> {
                if (!sniffer.has() && playAfterLoad) {
                    expectedWeb.evaluateJavascript("postMessage({fp:'play'},'*')", null);
                    if (at == 6000) {
                        playAfterLoad = false;
                        getIntent().removeExtra("play");
                    }
                }
            }, null);
        }
        if (episodeAfterLoad != null && pendingPick == null) {
            int[] ep = episodeAfterLoad;
            postPageAction(expectedWeb, expectedNavigation, expectedEpisodeRequest, url, 2500, () -> {
                if (episodeAfterLoad == ep) {
                    episodeAfterLoad = null;
                    pressEpisode(ep[0], ep[1]);
                }
            }, null);
        }
        scheduleCapture(expectedWeb);
        resumePendingEpisode();
    }

    private void resumePageCallbacks() {
        if (!resumed || !pageReady || !webCallbackActive(web)) return;
        if (deferredPageFinished) {
            String url = deferredPageFinishedUrl;
            int navigation = deferredPageFinishedNavigation;
            deferredPageFinished = false;
            deferredPageFinishedUrl = null;
            if (navigation == navigationGeneration && samePage(web, url)) {
                processPageFinished(web, url, navigation, episodeRequestGeneration);
                return;
            }
        }
        resumePendingEpisode();
    }

    private void resumePendingEpisode() {
        if (!resumed || !pageReady || !webCallbackActive(web)) return;
        if (pendingEpisode != null || pendingServer != null)
            web.evaluateJavascript("postMessage({fp:'release'},'*')", null);
        if (pendingEpisode != null) {
            int[] episode = pendingEpisode;
            pendingEpisode = null;
            awaitingPlayerResult = pendingPlayerResult = false;
            pendingPlayerResume = false;
            playerReturnUrl = null;
            pendingServer = null;
            getIntent().removeExtra("streamhub_pending_server");
            getIntent().removeExtra("streamhub_pending_season");
            getIntent().removeExtra("streamhub_pending_episode");
            openEpisode(episode[0], episode[1], null);
            return;
        }
        if (episodeResolutionResume && episodeResolutionSeason > 0 && episodeResolutionNumber > 0) {
            int season = episodeResolutionSeason, episode = episodeResolutionNumber;
            String fallback = episodeResolutionFallback;
            episodeResolutionResume = false;
            awaitingPlayerResult = pendingPlayerResult = false;
            pendingPlayerResume = false;
            playerReturnUrl = null;
            pendingServer = null;
            getIntent().removeExtra("streamhub_pending_server");
            openEpisode(season, episode, fallback);
            return;
        }
        if (pendingServer != null) {
            String key = pendingServer;
            pendingServer = null;
            getIntent().removeExtra("streamhub_pending_server");
            awaitingPlayerResult = pendingPlayerResult = pendingPlayerResume = false;
            playerReturnUrl = null;
            playerReturnSeason = playerReturnEpisode = 0;
            dismissed = false;
            step(App.t(R.string.web_step_play), null);
            sniffer.fresh();
            rotateBridgeToken(web, web.getUrl());
            web.evaluateJavascript(clickJs(key), null);
            return;
        }
        handlePlayerReturn();
    }

    private void handlePlayerReturn() {
        if (!pendingPlayerResult || !resumed || !pageReady || !webCallbackActive(web)) return;
        boolean sameReturnPage = awaitingPlayerResult && playerReturnUrl != null
            && samePage(web, playerReturnUrl);
        boolean valid = sameReturnPage
            && playerReturnSeason == getIntent().getIntExtra("season", 0)
            && playerReturnEpisode == getIntent().getIntExtra("episode", 0)
            && !pageError;
        boolean resumeSitePlayer = pendingPlayerResume;
        awaitingPlayerResult = pendingPlayerResult = pendingPlayerResume = false;
        playerReturnUrl = null;
        playerReturnSeason = playerReturnEpisode = 0;
        if (sameReturnPage && sniffer.has() && nativePlayButton != null)
            nativePlayButton.setVisibility(View.VISIBLE);
        if (!valid) return;
        getIntent().removeExtra("season");
        getIntent().removeExtra("episode");
        web.evaluateJavascript(CHIP, null);
        if (resumeSitePlayer) {
            web.evaluateJavascript("postMessage({fp:'play'},'*')", null);
            toast("Mencoba melanjutkan video melalui player situs.");
        } else {
            web.evaluateJavascript("postMessage({fp:'pause'},'*')", null);
        }
    }

    @Override protected void onPause() {
        resumed = false;
        cancelCaptureCallbacks();
        cancelPageActionCallbacks();
        cancelOpeningGiveUp();
        App.main.removeCallbacks(waitedHandoff);
        handoffWaiting = false;
        if (pageReady && (playAfterLoad || episodeAfterLoad != null) && web != null
                && web.getUrl() != null) {
            deferredPageFinished = true;
            deferredPageFinishedUrl = web.getUrl();
            deferredPageFinishedNavigation = navigationGeneration;
        }
        if (episodeResolutionPending) episodeResolutionResume = true;
        PendingDownload permissionDownload = storagePermissionRequestActive ? pendingDownload : null;
        episodeRequestGeneration++;
        if (permissionDownload != null && permissionDownload.expectedWeb == web
                && java.util.Objects.equals(permissionDownload.pageUrl, web.getUrl())) {
            pendingDownload = new PendingDownload(web, navigationGeneration, episodeRequestGeneration,
                permissionDownload.pageUrl, permissionDownload.url, permissionDownload.ua,
                permissionDownload.disposition, permissionDownload.mime, permissionDownload.length);
        } else if (!storagePermissionRequestActive) {
            pendingDownload = null;
        }
        cancelPageDialogs();
        disposePopupProbes();
        if (fullscreen != null) chrome.onHideCustomView();
        bridgeToken = "";
        sniffer.invalidateCallbacks();
        App.main.removeCallbacks(capture);
        capture.run();
        super.onPause();
        if (xdramaDiagPage) {
            synchronized (xdramaDiagLock) {
                if (!xdramaFrameLatest.isEmpty())
                    appendXDramaReportLocked("iframeStatusAtHandoff " + xdramaFrameLatest);
            }
        }
        web.onPause();
        web.pauseTimers();       // a page that isn't on screen must not keep running its scripts and ads
        CookieManager.getInstance().flush();
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        web.onResume();
        web.resumeTimers();
        rotateBridgeToken(web, web.getUrl());
        if (initialRouteReady) {
            if (status != null) status.setVisibility(View.GONE);
            startInitialPage(web);
        }
        if (pageReady && urlBar != null) urlBar.setText(web.getUrl());
        if (pageReady) scheduleCapture(web);
        if (pageReady && progress != null) {
            progress.setProgress(web.getProgress());
            progress.setVisibility(web.getProgress() < 100 ? View.VISIBLE : View.GONE);
        }
        if (opening != null && opening.getVisibility() == View.VISIBLE && !dismissed) {
            scheduleOpeningGiveUp(openingFailurePending ? 4000 : 40000);
        }
        resumePageCallbacks();
        finishStoragePermissionResult();
        if (pendingFileResultReady) {
            Uri[] result = pendingFileUris;
            pendingFileUris = null;
            pendingFileResultReady = false;
            if (pendingEpisode == null && pendingServer == null && fileContextActive()) finishFile(result);
            else cancelFileChooser();
        }
    }

    private void rotateBridgeToken(WebView expected, String url) {
        bridgeTokenSnifferGeneration = sniffer.generation();
        bridgeToken = navigationGeneration + ":" + episodeRequestGeneration + ":" + bridgeTokenSnifferGeneration
            + ":" + SystemClock.elapsedRealtime();
        if (expected != null && expected == web && !destroying && !isFinishing() && !isDestroyed())
            expected.evaluateJavascript("window.__streamhubNativeToken=" + JSONObject.quote(bridgeToken) + ";", null);
        bridgeUrl = url;
    }

    final class PendingPageDialog {
        final AlertDialog dialog;
        final WebView expectedWeb;
        final String expectedUrl;
        final int expectedNavigation, expectedEpisode;
        final Runnable cancelAction;
        boolean completed;

        PendingPageDialog(AlertDialog dialog, WebView view, String url, int nav, int episode, Runnable cancel) {
            this.dialog = dialog;
            expectedWeb = view;
            expectedUrl = url;
            expectedNavigation = nav;
            expectedEpisode = episode;
            cancelAction = cancel;
        }

        boolean resolve() {
            if (completed) return false;
            if (!pageContextActive(expectedWeb, expectedNavigation, expectedEpisode, expectedUrl)) {
                cancel();
                return false;
            }
            completed = true;
            pageDialogs.remove(this);
            return true;
        }

        void cancel() {
            if (completed) return;
            completed = true;
            pageDialogs.remove(this);
            try { cancelAction.run(); } catch (Exception ignored) { }
            try { if (dialog.isShowing()) dialog.dismiss(); } catch (Exception ignored) { }
        }

        void show() {
            dialog.setOnCancelListener(d -> cancel());
            dialog.setOnDismissListener(d -> {
                if (!completed) cancel();
                pageDialogs.remove(this);
            });
            try { dialog.show(); }
            catch (android.view.WindowManager.BadTokenException | IllegalStateException e) { cancel(); }
        }
    }

    private PendingPageDialog newPageDialog(WebView view, String url, Runnable cancel, AlertDialog dialog) {
        if (!webCallbackActive(view) || !resumed || !samePage(view, url)) {
            try { cancel.run(); } catch (Exception ignored) { }
            return null;
        }
        PendingPageDialog pending = new PendingPageDialog(dialog, view, url,
            navigationGeneration, episodeRequestGeneration, cancel);
        pageDialogs.add(pending);
        return pending;
    }

    private void cancelPageDialogs() {
        for (PendingPageDialog pending : new ArrayList<>(pageDialogs)) pending.cancel();
        pageDialogs.clear();
    }

    private void postPopupCallback(Runnable action, long delay) {
        final WebView expectedWeb = web;
        final int nav = navigationGeneration, episode = episodeRequestGeneration;
        final String url = expectedWeb == null ? null : expectedWeb.getUrl();
        final Runnable[] self = new Runnable[1];
        self[0] = () -> {
            popupCallbacks.remove(self[0]);
            if (pageContextActive(expectedWeb, nav, episode, url)) action.run();
        };
        popupCallbacks.add(self[0]);
        App.main.postDelayed(self[0], Math.max(0L, delay));
    }

    private void disposePopupProbes() {
        for (Runnable callback : new ArrayList<>(popupCallbacks)) App.main.removeCallbacks(callback);
        popupCallbacks.clear();
        for (WebView probe : new ArrayList<>(popupProbes)) {
            try { probe.stopLoading(); probe.setWebViewClient(null); probe.destroy(); } catch (Exception ignored) { }
        }
        popupProbes.clear();
    }

    private boolean pageContextActive(WebView expected, int nav, int episode, String url) {
        return resumed && webCallbackActive(expected) && navigationGeneration == nav
            && episodeRequestGeneration == episode && samePage(expected, url);
    }

    private boolean samePage(WebView expected, String url) {
        return expected != null && url != null && java.util.Objects.equals(url, expected.getUrl());
    }

    private boolean sameOrigin(String first, String second) {
        try {
            Uri a = Uri.parse(first), b = Uri.parse(second);
            return a.getScheme() != null && b.getScheme() != null
                && a.getScheme().equalsIgnoreCase(b.getScheme())
                && a.getHost() != null && b.getHost() != null
                && a.getHost().equalsIgnoreCase(b.getHost()) && a.getPort() == b.getPort();
        } catch (Exception ignored) { return false; }
    }

    private boolean bridgeContextActive(WebView expected, int expectedNavigation, int expectedEpisode,
            String expectedUrl, String expectedToken) {
        return resumed && webCallbackActive(expected) && navigationGeneration == expectedNavigation
            && episodeRequestGeneration == expectedEpisode && java.util.Objects.equals(expectedUrl, expected.getUrl())
            && bridgeTokenSnifferGeneration == sniffer.generation()
            && expectedToken != null && !expectedToken.isEmpty() && expectedToken.equals(bridgeToken);
    }

    private boolean webCallbackActive(WebView expected) {
        return !destroying && !isFinishing() && !isDestroyed() && active == this && expected != null
            && expected == web && expected.isAttachedToWindow();
    }

    private boolean isCurrentPage(WebView expected, String url, int generation) {
        return navigationGeneration == generation && url != null
            && java.util.Objects.equals(url, expected.getUrl());
    }

    // A WebView still attached to the window can't be destroyed: Chromium keeps it, and with it this activity.
    // Detach first, drop every callback that points back here, then destroy.
    @Override protected void onDestroy() {
        destroying = true;
        resumed = false;
        cancelCaptureCallbacks();
        cancelPageActionCallbacks();
        episodeRequestGeneration++;
        navigationGeneration++;
        sniffer.invalidateCallbacks();
        bridgeToken = "";
        bridgeTokenSnifferGeneration = -1;
        bridgeUrl = "";
        if (active == this) active = null;
        Warp.route(true);
        App.main.removeCallbacks(capture);
        cancelOpeningGiveUp();
        App.main.removeCallbacks(waitedHandoff);
        handoffWaiting = false;
        pendingDownload = null;
        pendingBlobDownloads.clear();
        pendingBlobDownloadNames.clear();

        blobChunkTransfers.clear();

        capturedSubtitleBlobs.clear();

        capturedSubtitleBlobNames.clear();
        storagePermissionRequestActive = false;
        storagePermissionResultReady = false;
        storagePermissionGranted = false;
        cancelFileChooser();
        cancelPageDialogs();
        disposePopupProbes();
        if (fullscreen != null) chrome.onHideCustomView();
        if (pointer != null) pointer.release();
        web.stopLoading();
        web.removeJavascriptInterface("AnantPlay");
        web.setWebChromeClient(null);
        web.setWebViewClient(new WebViewClient());
        web.setDownloadListener(null);
        ViewGroup parent = (ViewGroup) web.getParent();
        if (parent != null) parent.removeView(web);
        web.removeAllViews();
        web.destroy();
        super.onDestroy();
    }

    boolean granted(String perm) {
        return checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED;
    }

    FrameLayout decor() {
        return (FrameLayout) getWindow().getDecorView();
    }

    TextView urlBar;   // null unless Settings, Address bar is on
    TextView subtitleCatAction; // SubtitleCat actions, only in the Player subtitle hand-off flow
    boolean subtitleCatAutoDownloadStarted;

    private boolean isSubtitleCatDetail(String address) {
        if (address == null) return false;
        try {
            java.net.URL parsed = new java.net.URL(address);
            return "https".equalsIgnoreCase(parsed.getProtocol())
                && "www.subtitlecat.com".equalsIgnoreCase(parsed.getHost())
                && parsed.getPath().matches("(?i).+\\.html$") && parsed.getUserInfo() == null;
        } catch (Exception ignored) { return false; }
    }

    private String subtitleCatOriginalUrl(String detailUrl) {
        if (!isSubtitleCatDetail(detailUrl)) return null;
        try {
            java.net.URL parsed = new java.net.URL(detailUrl);
            String path = parsed.getPath();
            path = path.substring(0, path.length() - 5) + "-orig.srt";
            return new java.net.URL(parsed.getProtocol(), parsed.getHost(), parsed.getPort(), path).toString();
        } catch (Exception ignored) { return null; }
    }

    /** Add a direct Original SRT link beside each release on SubtitleCat search results. */
    private void injectSubtitleCatOriginalLinks(WebView expectedWeb, String pageUrl, int expectedNavigation) {
        if (!subtitleReturnMode() || !"SubtitleCat".equalsIgnoreCase(getIntent().getStringExtra("site"))
                || expectedWeb == null || !webCallbackActive(expectedWeb)
                || pageUrl == null || !pageUrl.startsWith("https://www.subtitlecat.com/")
                || !pageUrl.contains("index.php?search=")) return;
        final String script = "(function(){try{"
            + "document.querySelectorAll(\"a[href*='/subs/']\").forEach(function(a){"
            + "var u=new URL(a.href,location.href);if(u.host!=='www.subtitlecat.com'||!/\\.html$/i.test(u.pathname)||a.dataset.streamhubOrig)return;"
            + "a.dataset.streamhubOrig='1';var p=u.pathname.replace(/\\.html$/i,'-orig.srt');"
            + "var b=document.createElement('a');b.href=u.origin+p;b.textContent='Download Original SRT';"
            + "b.style.cssText='display:inline-block;margin:4px 8px;padding:5px 9px;border-radius:5px;background:#164b6e;color:white;font-size:12px;text-decoration:none';"
            + "a.insertAdjacentElement('afterend',b);});}catch(e){}})();";
        expectedWeb.evaluateJavascript(script, null);
    }

    private void showSubtitleCatActions() {
        if (!webCallbackActive(web) || !resumed) return;
        String currentUrl = web.getUrl();
        boolean detail = isSubtitleCatDetail(currentUrl);
        ArrayList<String> choices = new ArrayList<>();
        ArrayList<Runnable> actions = new ArrayList<>();
        choices.add(detail ? "Pilih bahasa / unduh dari halaman ini" : "Hasil pencarian SubtitleCat");
        actions.add(() -> { });
        if (detail) {
            choices.add("Download Original SRT");
            actions.add(() -> {
                String original = subtitleCatOriginalUrl(web.getUrl());
                if (original == null) { toast("URL Original SRT tidak valid"); return; }
                download(original, web.getSettings().getUserAgentString(), "", "application/x-subrip", -1L);
            });
        }
        choices.add("Ubah / masukkan URL SubtitleCat");
        actions.add(this::editAddress);
        final PendingPageDialog[] pending = new PendingPageDialog[1];
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("SubtitleCat")
            .setItems(choices.toArray(new String[0]), (d, which) -> {
                if (which >= 0 && which < actions.size()
                        && pending[0] != null && pending[0].resolve()) actions.get(which).run();
            }).create();
        pending[0] = newPageDialog(web, currentUrl, () -> { }, dialog);
        if (pending[0] != null) pending[0].show();
    }

    /** Type an address (or words to search for) and go there. */

    /** Type an address (or words to search for) and go there. */
    void editAddress() {
        EditText in = field(this, App.t(R.string.web_address), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        in.setText(web.getUrl());
        in.selectAll();
        String expectedUrl = web.getUrl();
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(App.t(R.string.web_go_to)).setView(box(this, in)).create();
        PendingPageDialog pending = newPageDialog(web, expectedUrl, () -> { }, dialog);
        if (pending == null) return;
        dialog.setButton(DialogInterface.BUTTON_POSITIVE, App.t(R.string.web_go), (d, w) -> {
            if (!pending.resolve()) return;
            String s = in.getText().toString().trim();
            if (s.isEmpty()) return;
            if (!s.matches("(?i)^[a-z][a-z0-9+.-]*://.*")) s = s.contains(".") && !s.contains(" ") ? "https://" + s : "https://duckduckgo.com/?q=" + Uri.encode(s);
            if (webCallbackActive(web)) web.loadUrl(s);
        });
        dialog.setButton(DialogInterface.BUTTON_NEGATIVE, getString(android.R.string.cancel), (d, w) -> pending.cancel());
        pending.show();
        in.requestFocus();
    }

    static EditText field(Context c, String hint, int type) {
        EditText e = new EditText(c);
        e.setHint(hint);
        e.setInputType(type);
        e.setTypeface(Typeface.DEFAULT);
        return e;
    }

    static LinearLayout box(Context c, View... views) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        int pad = Home.dp(c, 20);
        l.setPadding(pad, pad / 2, pad, 0);
        for (View v : views) l.addView(v);
        return l;
    }

    void toast(String s) {
        if (!resumed || destroying || isFinishing() || isDestroyed()) return;
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }
}
