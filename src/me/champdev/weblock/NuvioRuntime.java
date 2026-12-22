package me.champdev.weblock;

import android.app.Activity;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;

/**
 * Nuvio-compatible local scraper runner. Plugin code is isolated in a WebView JS context;
 * the only native bridge exposed to it is bounded HTTP fetch and result capture.
 */
final class NuvioRuntime {
    interface Callback { void onComplete(List<JSONObject> streams, String summary, int nextOffset, int totalProviders); default void onProgress(List<JSONObject> streams, String provider, int completed, int total) {} default void onCheckpoint(List<JSONObject> streams, String provider, int nextOffset, int totalProviders) {} }
    interface SettingsCallback { void onComplete(JSONArray layout, String error); }
    private static final int MAX_SCRIPT = 5 * 1024 * 1024;
    private static final int MAX_BODY = 1024 * 1024;
    private static final int MAX_RESULT_JSON = 512 * 1024;
    private static final int MAX_STREAMS_PER_PROVIDER = 100;
    private static final int MAX_TOTAL_STREAMS = 500;
    private static final int MAX_FETCH_REQUESTS_PER_RUN = 400;
    private static final int MAX_CONCURRENT_FETCH_REQUESTS = 8;
    private static final int MAX_REQUEST_BODY = 256 * 1024;
    private static final int MAX_REQUEST_HEADERS = 16 * 1024;
    private static final int MAX_REQUEST_URL = 8192;
    private static final long PLUGIN_TIMEOUT = 18000L;
    private final Activity activity;
    private final Callback callback;
    private final List<NuvioRepos.Provider> providers = new ArrayList<>();
    private final List<JSONObject> streams = new ArrayList<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private WebView web;
    private FrameLayout host;
    private int index, completed, failed, skipped, runSerial, activeRunId;
    private final List<String> failureDetails = new ArrayList<>();
    private final Object scriptLock = new Object();
    private final Map<Integer, ScriptResult> scriptCache = new HashMap<>();
    private final java.util.Set<Integer> scriptLoading = new java.util.HashSet<>();
    private final Map<Integer, List<ScriptCallback>> scriptWaiters = new HashMap<>();
    private static final class ScriptResult { final String code, error; ScriptResult(String c, String e) { code=c; error=e; } }
    private interface ScriptCallback { void done(ScriptResult result); }
    private volatile String lastHttpFailure = "";
    private volatile String providerConsoleLog = "";
    private boolean done, waiting;
    private boolean settingsMode;
    private SettingsCallback settingsCallback;

    static void search(Activity activity, ViewGroup parent, String tmdbId, String mediaType,
                       int season, int episode, int offset, Callback callback) {
        search(activity, parent, tmdbId, mediaType, "", "", season, episode, offset, callback);
    }

    static void search(Activity activity, ViewGroup parent, String mediaId, String mediaType,
                       String title, String year, int season, int episode, int offset, Callback callback) {
        search(activity, parent, mediaId, "", mediaType, title, year, season, episode, offset, callback);
    }

    static void search(Activity activity, ViewGroup parent, String mediaId, String tmdbId, String mediaType,
                       String title, String year, int season, int episode, int offset, Callback callback) {
        NuvioRuntime runner = new NuvioRuntime(activity, parent, mediaId, tmdbId, mediaType, title, year, season, episode, offset, callback);
        runner.start();
    }

    private final ViewGroup parent;
    private final String imdbId, tmdbId, mediaType, title, year;
    private final int season, episode, requestedOffset;
    private volatile String resolvedTmdbIdCache;
    private int nextOffset, totalProviders;

    private NuvioRuntime(Activity a, ViewGroup p, String id, String secondaryId, String type, String title, String year,
                         int s, int e, int offset, Callback cb) {
        activity=a; parent=p; imdbId=isValidImdbId(id) ? id : ""; tmdbId=secondaryId != null && secondaryId.matches("\\d+") ? secondaryId : (id != null && id.matches("\\d+") ? id : ""); mediaType=type; this.title=title == null ? "" : title;
        this.year=year == null ? "" : year; season=s; episode=e; requestedOffset=Math.max(0,offset); callback=cb;
    }

    static void loadSettings(Activity activity, NuvioRepos.Provider provider, SettingsCallback callback) {
        if (activity == null || provider == null || callback == null) return;
        View content = activity.findViewById(android.R.id.content);
        if (!(content instanceof ViewGroup)) {
            callback.onComplete(new JSONArray(), "Tampilan pengaturan tidak tersedia.");
            return;
        }
        NuvioRuntime runner = new NuvioRuntime(activity, (ViewGroup) content, "", "", "movie",
                "", "", 0, 0, 0, null);
        runner.settingsMode = true;
        runner.settingsCallback = callback;
        runner.activeProvider = provider;
        runner.activeReturned = new boolean[]{false};
        runner.activeRunId = ++runner.runSerial;
        runner.waiting = true;
        runner.startSettings();
    }

    /** Run the provider's optional onSettings() in the same restricted WebView/network sandbox. */
    private void startSettings() {
        host = new FrameLayout(activity);
        host.setBackgroundColor(Color.TRANSPARENT);
        web = new WebView(activity);
        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(false);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setAllowFileAccessFromFileURLs(false);
        settings.setAllowUniversalAccessFromFileURLs(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setBlockNetworkLoads(true);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);
        settings.setSupportMultipleWindows(false);
        settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
        web.setBackgroundColor(Color.TRANSPARENT);
        web.setWebChromeClient(new WebChromeClient());
        web.addJavascriptInterface(new Bridge(), "StreamHubNative");
        host.addView(web, new FrameLayout.LayoutParams(1, 1));
        parent.addView(host, new ViewGroup.LayoutParams(1, 1));
        web.setWebViewClient(new WebViewClient() {
            @Override public void onPageFinished(WebView view, String url) { downloadSettingsScript(); }
            @Override public boolean shouldOverrideUrlLoading(WebView view, String url) { return true; }
            @Override public boolean shouldOverrideUrlLoading(WebView view, android.webkit.WebResourceRequest request) { return true; }
            @Override public android.webkit.WebResourceResponse shouldInterceptRequest(WebView view, android.webkit.WebResourceRequest request) {
                String scheme = request.getUrl().getScheme();
                if ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                    return new android.webkit.WebResourceResponse("text/plain", "UTF-8",
                            new java.io.ByteArrayInputStream(new byte[0]));
                return null;
            }
            @Override public android.webkit.WebResourceResponse shouldInterceptRequest(WebView view, String url) {
                try {
                    String scheme = new URL(url).getProtocol();
                    if ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                        return new android.webkit.WebResourceResponse("text/plain", "UTF-8",
                                new java.io.ByteArrayInputStream(new byte[0]));
                } catch (Exception ignored) {}
                return null;
            }
        });
        web.loadDataWithBaseURL("https://streamhub.invalid/",
                "<!doctype html><html><head><meta charset=utf-8></head><body></body></html>",
                "text/html", "UTF-8", null);
        main.postDelayed(() -> {
            if (settingsMode && !done && !activeReturned[0])
                finishSettings(new JSONArray(), "Provider tidak merespons onSettings() dalam batas waktu.");
        }, 30000L);
    }

    private void downloadSettingsScript() {
        if (!settingsMode || done || activeProvider == null) return;
        final NuvioRepos.Provider provider = activeProvider;
        App.io.execute(() -> {
            String code = null, error = null;
            try { code = NuvioRepos.downloadScript(provider.scriptUrl, MAX_SCRIPT); }
            catch (Exception e) { error = e.getMessage(); }
            final String source = code;
            final String failure = error;
            main.post(() -> {
                if (!settingsMode || done || web == null || activeProvider != provider) return;
                if (failure != null || source == null || source.isEmpty()) {
                    finishSettings(new JSONArray(), failure == null ? "Skrip provider kosong." : failure);
                    return;
                }
                evaluateSettings(source);
            });
        });
    }

    private void evaluateSettings(String code) {
        final int runId = activeRunId;
        String id = JSONObject.quote(activeProvider.id);
        String settingsJson = activeProvider.settings == null ? "{}" : activeProvider.settings.toString();
        String wrapper = "(function(){try{" +
                "window.global=window;window.self=window;window.__streamhubRunToken=" + runId + ";" +
                "window.SCRAPER_ID=" + id + ";window.SCRAPER_SETTINGS=" + settingsJson + ";" +
                "window.console={log:function(){try{StreamHubNative.log(" + id + ",Array.prototype.join.call(arguments,' '));}catch(e){}},warn:function(){try{StreamHubNative.log(" + id + ",Array.prototype.join.call(arguments,' '));}catch(e){}},error:function(){try{StreamHubNative.log(" + id + ",Array.prototype.join.call(arguments,' '));}catch(e){}}};" +
                "var __module={exports:{}};var __exports=__module.exports;" +
                "var __require=function(n){if(n==='cheerio'||n==='cheerio-without-node-native'||n==='react-native-cheerio')return window.__streamhubCheerio;if(n==='axios')return window.__streamhubAxios;if(n==='node-fetch')return window.fetch;if(n==='crypto-js'){if(!window.CryptoJS){var cr=JSON.parse(StreamHubNative.fetch('https://cdnjs.cloudflare.com/ajax/libs/crypto-js/4.2.0/crypto-js.min.js','GET','{}','','follow'));if(!cr.ok)throw new Error('Gagal memuat crypto-js');(0,eval)(cr.body);}return window.CryptoJS;}throw new Error('Module '+n+' tidak tersedia di StreamHub');};" +
                "var __code=" + JSONObject.quote(code) + ";" +
                "var __globalSettings=(new Function('module','exports','require',__code+';return typeof onSettings===\\'function\\'?onSettings:null;'))(__module,__exports,__require);" +
                "var __exp=__module.exports;var __fn=__exp&&__exp.onSettings?__exp.onSettings:__globalSettings||window.onSettings;" +
                "if(typeof __fn!=='function'){StreamHubNative.settingsComplete(" + id + ",'[]'," + runId + ");return;}" +
                "Promise.resolve(__fn()).then(function(v){StreamHubNative.settingsComplete(" + id + ",JSON.stringify(v||[])," + runId + ");}).catch(function(e){StreamHubNative.settingsFail(" + id + ",String(e&&e.message||e)," + runId + ");});" +
                "}catch(e){StreamHubNative.settingsFail(" + id + ",String(e&&e.message||e)," + runId + ");}})();";
        web.evaluateJavascript(bootstrapJs() + wrapper, null);
    }

    private void finishSettings(JSONArray layout, String error) {
        if (!settingsMode || done) return;
        done = true;
        settingsMode = false;
        if (web != null) {
            web.stopLoading();
            web.removeJavascriptInterface("StreamHubNative");
            web.destroy();
            web = null;
        }
        if (host != null && host.getParent() instanceof ViewGroup)
            ((ViewGroup) host.getParent()).removeView(host);
        SettingsCallback callback = settingsCallback;
        settingsCallback = null;
        if (callback != null) callback.onComplete(layout == null ? new JSONArray() : layout, error);
    }

    private void start() {
        String type = mediaType == null ? "movie" : mediaType.toLowerCase(java.util.Locale.ROOT);
        List<NuvioRepos.Provider> eligible = new ArrayList<>();
        for (NuvioRepos.Provider p : NuvioRepos.providers()) {
            if (!p.enabled || p.scriptUrl == null || p.scriptUrl.isEmpty()) continue;
            boolean supports = p.types.length == 0;
            for (String t : p.types) if (t.equalsIgnoreCase(type) || (type.equals("tv") && t.equalsIgnoreCase("series"))) supports=true;
            if (supports) eligible.add(p);
        }
        // Put high-priority sources in the first batch. KissKH is especially useful for
        // Asian dramas and must not be hidden behind multiple "continue" batches.
        List<NuvioRepos.Provider> priorityFirst = new ArrayList<>(), remaining = new ArrayList<>();
        for (NuvioRepos.Provider p : eligible) {
            if ("xpass".equalsIgnoreCase(p.id) || "yflix".equalsIgnoreCase(p.id)
                    || "kisskh".equalsIgnoreCase(p.id)) priorityFirst.add(p);
            else remaining.add(p);
        }
        eligible.clear(); eligible.addAll(priorityFirst); eligible.addAll(remaining);
        totalProviders = eligible.size();
        int from = Math.min(requestedOffset, totalProviders);
        int to = Math.min(totalProviders, from + 20); // larger batches reduce repeated Continue taps while keeping execution bounded
        nextOffset = to;
        skipped = Math.max(0, totalProviders - to);
        for (int i=from;i<to;i++) providers.add(eligible.get(i));
        if (providers.isEmpty()) { finish("Semua scraper yang aktif sudah diperiksa."); return; }
        host = new FrameLayout(activity);
        host.setBackgroundColor(Color.TRANSPARENT);
        web = new WebView(activity);
        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(false);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setAllowFileAccessFromFileURLs(false);
        settings.setAllowUniversalAccessFromFileURLs(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        // Provider scripts use only the bounded native StreamHubNative.fetch() bridge.
        // Block every WebView-originated network load (XHR, EventSource, images, CSS,
        // scripts, frames and any API not explicitly adapted) to close sandbox bypasses.
        settings.setBlockNetworkLoads(true);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);
        settings.setSupportMultipleWindows(false);
        settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
        web.setBackgroundColor(Color.TRANSPARENT);
        web.setWebChromeClient(new WebChromeClient());
        web.addJavascriptInterface(new Bridge(), "StreamHubNative");
        host.addView(web, new FrameLayout.LayoutParams(1,1));
        parent.addView(host, new ViewGroup.LayoutParams(1,1));
        web.setWebViewClient(new WebViewClient() {
            @Override public void onPageFinished(WebView view, String url) { runNext(); }
            @Override public boolean shouldOverrideUrlLoading(WebView view, String url) { return true; }
            @Override public boolean shouldOverrideUrlLoading(WebView view, android.webkit.WebResourceRequest request) { return true; }
            // All scraper networking must pass through StreamHubNative.fetch(), where destinations
            // and redirects are validated. Do not let plugin JavaScript bypass that guard with XHR,
            // images, scripts, WebSockets, or other native WebView resource requests.
            @Override public android.webkit.WebResourceResponse shouldInterceptRequest(WebView view, android.webkit.WebResourceRequest request) {
                String scheme = request.getUrl().getScheme();
                if ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                    return new android.webkit.WebResourceResponse("text/plain", "UTF-8",
                        new java.io.ByteArrayInputStream(new byte[0]));
                return null;
            }
            @Override public android.webkit.WebResourceResponse shouldInterceptRequest(WebView view, String url) {
                try {
                    String scheme = new URL(url).getProtocol();
                    if ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                        return new android.webkit.WebResourceResponse("text/plain", "UTF-8",
                            new java.io.ByteArrayInputStream(new byte[0]));
                } catch (Exception ignored) { }
                return null;
            }
        });
        web.loadDataWithBaseURL("https://streamhub.invalid/", "<!doctype html><html><head><meta charset=utf-8></head><body></body></html>", "text/html", "UTF-8", null);
    }

    private void runNext() {
        if (done || waiting) return;
        if (index >= providers.size()) { finish("Pencarian selesai: " + (completed + failed) + " scraper diperiksa, " + streams.size() + " link, " + failed + " gagal." +
            (skipped > 0 ? " Masih ada " + skipped + " scraper aktif. Tekan Lanjutkan untuk mencari sumber lain." : " Semua scraper aktif sudah diperiksa.") + diagnosticSummary()); return; }
        final int providerIndex = index++;
        NuvioRepos.Provider provider = providers.get(providerIndex);
        waiting = true;
        requestScript(providerIndex, result -> {
            synchronized (scriptLock) { scriptCache.remove(providerIndex); }
            if (done || activity.isFinishing()) return;
            if (result.error != null || result.code == null) {
                failed++;
                addFailure(provider.name, result.error == null ? "script kosong" : result.error);
                waiting=false;
                notifyCheckpoint(provider.name);
                runNext();
                return;
            }
            execute(provider, result.code);
        });
        // Fetch the next three provider scripts while this provider's JavaScript is running.
        prefetchUpcoming();
    }

    private void prefetchUpcoming() {
        int end = Math.min(providers.size(), index + 3);
        for (int i = index; i < end; i++) requestScript(i, result -> { /* retained in the small cache */ });
    }

    private void requestScript(int providerIndex, ScriptCallback callback) {
        ScriptResult ready = null;
        boolean startDownload = false;
        synchronized (scriptLock) {
            ready = scriptCache.remove(providerIndex);
            if (ready == null) {
                List<ScriptCallback> waiters = scriptWaiters.get(providerIndex);
                if (waiters == null) { waiters = new ArrayList<>(); scriptWaiters.put(providerIndex, waiters); }
                waiters.add(callback);
                startDownload = scriptLoading.add(providerIndex);
            }
        }
        if (ready != null) {
            callback.done(ready);
            return;
        }
        if (!startDownload) return;
        NuvioRepos.Provider provider = providers.get(providerIndex);
        App.io.execute(() -> {
            String code = null, error = null;
            try { code = NuvioRepos.downloadScript(provider.scriptUrl, MAX_SCRIPT); }
            catch (Exception e) { error = e.getMessage(); }
            ScriptResult result = new ScriptResult(code, error);
            List<ScriptCallback> callbacks;
            synchronized (scriptLock) {
                scriptCache.put(providerIndex, result);
                scriptLoading.remove(providerIndex);
                callbacks = scriptWaiters.remove(providerIndex);
            }
            main.post(() -> {
                if (callbacks != null) for (ScriptCallback waiter : callbacks) waiter.done(result);
            });
        });
    }

    private void execute(NuvioRepos.Provider provider, String code) {
        final String runtimeCode = adaptVidLinkFileQualities(provider, adaptYoruMovieBoxMatcher(provider, code));
        lastHttpFailure = "";
        providerConsoleLog = "";
        // Nuvio's standard getStreams(id, type, season, episode, settings) contract
        // is provider-specific: several providers require a numeric TMDB ID while others
        // accept IMDb IDs or search by title. Resolve TMDB once only for providers that
        // demonstrably consume TMDB API IDs; never force it on every scraper.
        if (requiresNumericTmdbId(provider, runtimeCode)
                && !(tmdbId != null && tmdbId.matches("\\d+"))) {
            App.io.execute(() -> {
                String resolved = resolveProviderTmdbId();
                main.post(() -> {
                    if (done || !waiting) return;
                    if (resolved == null || !resolved.matches("\\d+")) {
                        failed++;
                        addFailure(provider.name, lastHttpFailure.isEmpty()
                                ? "TMDB ID numerik untuk provider ini tidak berhasil dipetakan dari judul/tahun"
                                : lastHttpFailure);
                        waiting = false;
                        notifyCheckpoint(provider.name);
                        runNext();
                        return;
                    }
                    executeResolved(provider, runtimeCode, resolved);
                });
            });
            return;
        }
        String declaredIdType = provider.idType == null ? "" : provider.idType.trim().toLowerCase(java.util.Locale.ROOT);
        if ((declaredIdType.equals("imdb") || declaredIdType.equals("imdb_id") || declaredIdType.equals("imdbid"))
                && !isValidImdbId(imdbId)) {
            failed++;
            addFailure(provider.name, "Manifest mewajibkan IMDb ID valid (format tt diikuti digit), tetapi IMDb ID tidak tersedia; tidak mengirim TMDB ID sebagai pengganti.");
            waiting = false;
            notifyCheckpoint(provider.name);
            runNext();
            return;
        }
        executeResolved(provider, runtimeCode, "");
    }

    /**
     * Identify providers whose source explicitly calls TMDB's v3 title endpoint using
     * the first getStreams argument. Manifest metadata is preferred when present; the
     * source signature is the compatibility fallback for older community manifests.
     */
    private static boolean isValidImdbId(String value) {
        return value != null && value.matches("^tt\\d+$");
    }

    /**
     * Applies only to the exact Yoru repository + MovieBox provider identity.
     * The upstream TMDB lookup, subjectId detail request and play-info flow remain untouched.
     */
    private String adaptYoruMovieBoxMatcher(NuvioRepos.Provider provider, String source) {
        if (provider == null || source == null
                || !NuvioRepos.YORU_MANIFEST.equals(provider.repositoryUrl)
                || !"moviebox".equalsIgnoreCase(provider.id)) return source;
        String start = "function findBestMatch(";
        String end = "function getStreamLinks(";
        int a = source.indexOf(start);
        int b = a < 0 ? -1 : source.indexOf(end, a);
        if (a < 0 || b < 0) {
            providerConsoleLog = "MovieBox adapter: versi script tidak dikenal; matcher asli dipertahankan";
            return source;
        }
        String replacement =
            "function findBestMatch(subjects, tmdbTitle, tmdbYear, mediaType) {\n" +
            "  const norm = (s) => String(s || '').toLowerCase().replace(/\\[[^\\]]*\\]/g, ' ').replace(/\\([^)]*\\)/g, ' ').replace(/\\b(dub|dubbed|hd|4k|hindi|tamil|telugu|dual audio)\\b/gi, ' ').replace(/[^a-z0-9]+/g, ' ').trim().replace(/\\s+/g, ' ');\n" +
            "  const wanted = norm(tmdbTitle); if (!wanted) return null;\n" +
            "  const targetType = mediaType === 'movie' ? 1 : 2;\n" +
            "  const targetYear = /^\\d{4}$/.test(String(tmdbYear || '')) ? Number(tmdbYear) : 0;\n" +
            "  const tokens = s => Array.from(new Set(s.split(' ').filter(Boolean)));\n" +
            "  let best = null, bestScore = -1, bestYearDelta = 99;\n" +
            "  for (const subject of (Array.isArray(subjects) ? subjects : [])) {\n" +
            "    if (Number(subject.subjectType) !== targetType) continue;\n" +
            "    const candidate = norm(subject.title); if (!candidate) continue;\n" +
            "    const rawYear = subject.year || (subject.releaseDate ? String(subject.releaseDate).slice(0,4) : '');\n" +
            "    const candidateYear = /^\\d{4}$/.test(String(rawYear)) ? Number(rawYear) : 0;\n" +
            "    const delta = targetYear && candidateYear ? Math.abs(candidateYear-targetYear) : 99;\n" +
            "    if (targetYear && candidateYear && delta > 1) continue;\n" +
            "    let titleScore = 0;\n" +
            "    if (candidate === wanted) titleScore = 1;\n" +
            "    else { const aa=tokens(wanted), bb=tokens(candidate); const setB=new Set(bb); const common=aa.filter(x=>setB.has(x)).length; const dice=(2*common)/(aa.length+bb.length); const containment=(candidate.includes(wanted)||wanted.includes(candidate)) ? Math.min(wanted.length,candidate.length)/Math.max(wanted.length,candidate.length) : 0; titleScore=Math.max(dice,containment); }\n" +
            "    const threshold = targetYear && candidateYear && delta === 0 ? 0.75 : 0.85;\n" +
            "    if (titleScore < threshold) continue;\n" +
            "    const yearPriority = targetYear && candidateYear ? delta : 2;\n" +
            "    if (yearPriority < bestYearDelta || (yearPriority === bestYearDelta && titleScore > bestScore)) { best=subject; bestScore=titleScore; bestYearDelta=yearPriority; }\n" +
            "  }\n" +
            "  return best;\n" +
            "}\n" +
            "const __streamHubSearchMovieBox = searchMovieBox;\n" +
            "searchMovieBox = async function(query) {\n" +
            "  const subjects = await __streamHubSearchMovieBox(query);\n" +
            "  const list = Array.isArray(subjects) ? subjects : [];\n" +
            "  const preview = list.slice(0, 8).map(s => ({title:s.title||'', year:s.year||(s.releaseDate?String(s.releaseDate).slice(0,4):''), type:s.subjectType, id:s.subjectId}));\n" +
            "  console.log('[MovieBox][diag] search query=' + query + ' candidateCount=' + list.length + ' candidates=' + JSON.stringify(preview));\n" +
            "  return subjects;\n" +
            "};\n";
        return source.substring(0, a) + replacement + source.substring(b);
    }


    /**
     * VidLink's current movie API returns stream.qualities[*].url (direct files),
     * while the upstream scraper only understands the older stream.playlist HLS shape.
     * Preserve the upstream playlist path; add a bounded compatibility path for file
     * qualities only when the exact known upstream code marker is present.
     */
    private String adaptVidLinkFileQualities(NuvioRepos.Provider provider, String source) {
        if (provider == null || source == null || !"vidlink".equalsIgnoreCase(provider.id)) return source;
        String earlyReturn = "if(!_0x38acbb)return console['log']('[Vidlink]\\x20No\\x20playlist\\x20in\\x20response'),[];";
        if (source.contains(earlyReturn)) source = source.replace(earlyReturn, "");
        String start = "_0x564c88(_0x497e5e(0x1a8),_0x38acbb);try{const _0x514053=";
        String end = "}catch(_0x3658a5){console['warn'](_0x497e5e(_0x27610a._0x5d5f56)+_0x38acbb);}return _0x5de6a0";
        if (!source.contains(start) || !source.contains(end)) {
            providerConsoleLog = "VidLink adapter: upstream script version tidak cocok; parser asli dipertahankan";
            return source;
        }
        String replacementStart = "if(_0x38acbb){_0x564c88(_0x497e5e(0x1a8),_0x38acbb);try{const _0x514053=";
        String replacementEnd =
            "}catch(_0x3658a5){console['warn'](_0x497e5e(_0x27610a._0x5d5f56)+_0x38acbb);}}else{" +
            "const __q=_0x172337&&_0x172337.stream&&_0x172337.stream.qualities;" +
            "const __items=Array.isArray(__q)?__q:(__q&&typeof __q==='object'?Object.keys(__q).map(function(k){const v=__q[k];return Object.assign({quality:k},v&&typeof v==='object'?v:{url:v});}):[]);" +
            "__items.forEach(function(v,i){" +
            "if(!v||typeof v!=='object')return;" +
            "const raw=String(v.url||v.src||v.file||'').trim();if(!raw)return;" +
            "let u;try{u=new URL(raw,VIDLINK_API+'/').href;}catch(e){return;}" +
            "if(!/^https?:\\/\\//i.test(u))return;" +
            "const label=String(v.quality||v.label||v.name||v.resolution||('Source '+(i+1)));" +
            "const digits=label.match(/\\d{3,4}/);const q=digits?digits[0]+'p':(label.toLowerCase()==='4k'?'2160p':label);" +
            "const h=Object.assign({},HEADERS,v.headers||{});" +
            "const kind=String(v.type||v.mimeType||v.mime||'');" +
            "_0x5de6a0.push({name:'VidLink | '+q,title:'🎬 '+_0x3b42a1.name+' ('+_0x3b42a1.year+') | '+q,url:u,quality:q,type:/m3u8|mpegurl|hls/i.test(kind)||/\\.m3u8(?:$|[?#])/i.test(u)?'m3u8':'mp4',headers:h,provider:'vidlink'});" +
            "});" +
            "console.log('[Vidlink] File qualities fallback: '+_0x5de6a0.length+' direct qualities');" +
            "}return _0x5de6a0";
        String patched=source.replace(start,replacementStart).replace(end,replacementEnd);
        if (patched.equals(source)) {
            providerConsoleLog = "VidLink adapter: pola penggantian tidak cocok; parser asli dipertahankan";
            return source;
        }
        return patched;
    }

    private boolean requiresNumericTmdbId(NuvioRepos.Provider provider, String code) {
        if (provider == null) return false;
        String declared = provider.idType == null ? "" : provider.idType;
        if (declared.equals("tmdb") || declared.equals("tmdb_id") || declared.equals("tmdbid")) return true;
        if (declared.equals("imdb") || declared.equals("imdb_id") || declared.equals("imdbid") || declared.equals("title") || declared.equals("slug")) return false;
        String id = provider.id == null ? "" : provider.id.toLowerCase(java.util.Locale.ROOT);
        if (id.equals("yflix") || id.equals("kisskh") || id.equals("hydrahd") || id.equals("laroza")
                || id.equals("moviesmod") || id.equals("dahmermovies")
                || id.equals("netmirror") || id.equals("streamflix")
                || id.equals("4khdhub") || id.equals("uhdmovies")
                || id.equals("animepahe") || id.equals("flystream") || id.equals("movy")
                || id.equals("7movies") || id.equals("vidlink") || id.equals("vidnest")
                || id.equals("vixsrc") || id.equals("dooflix")) return true;
        if (code == null) return false;
        String lower = code.toLowerCase(java.util.Locale.ROOT);
        boolean tmdbApi = lower.contains("api.themoviedb.org/3/")
                || lower.contains("api.themoviedb.org\\/3\\/")
                || lower.contains("tmdb_api_key") || lower.contains("tmdb_key");
        boolean takesTmdbFirstArg = java.util.regex.Pattern.compile(
                "(?:function\\s+getstreams\\s*\\(\\s*tmdbid\\b|(?:const|let|var)\\s+getstreams\\s*=\\s*(?:async\\s*)?\\(?\\s*tmdbid\\b)",
                java.util.regex.Pattern.CASE_INSENSITIVE).matcher(code).find();
        return tmdbApi && takesTmdbFirstArg;
    }

    private String resolveProviderTmdbId() {
        String cached = resolvedTmdbIdCache;
        if (cached != null) return "0".equals(cached) ? "" : cached;
        if (title == null || title.trim().isEmpty()) { resolvedTmdbIdCache = "0"; return ""; }
        try {
            String type = ("tv".equalsIgnoreCase(mediaType) || "series".equalsIgnoreCase(mediaType)) ? "tv" : "movie";
            String query = java.net.URLEncoder.encode(title.trim(), "UTF-8");
            String yearParam = year == null || !year.matches("\\d{4}") ? "" :
                    "&" + ("tv".equals(type) ? "first_air_date_year=" : "year=") + year;
            String base = "https://api.themoviedb.org/3/search/" + type
                    + "?api_key=1865f43a0549ca50d341dd9ab8b29f49&query=" + query;
            JSONObject payload = lookupTmdbTitle(base + yearParam);
            JSONArray results = payload == null ? null : payload.optJSONArray("results");
            // If a year-filtered lookup yielded no candidates, retry title-only like
            // AnantPlay's metadata matching flow; title input may omit/contain a wrong year.
            if ((results == null || results.length() == 0) && !yearParam.isEmpty()) {
                payload = lookupTmdbTitle(base);
                results = payload == null ? null : payload.optJSONArray("results");
            }
            if (results == null) {
                resolvedTmdbIdCache = "0";
                return "";
            }
            String wanted = normalizeTitle(title);
            JSONObject best = null;
            double bestScore = 0.0;
            boolean bestYearMatch = false;
            for (int i=0;i<results.length();i++) {
                JSONObject item = results.optJSONObject(i);
                if (item == null) continue;
                String candidate = item.optString("name",
                        item.optString("title", item.optString("original_name",
                                item.optString("original_title", ""))));
                String normalized = normalizeTitle(candidate);
                if (normalized.isEmpty()) continue;
                double score;
                if (wanted.equals(normalized)) score = 1.0;
                else if (normalized.contains(wanted) || wanted.contains(normalized)) score = 0.88;
                else score = titleTokenSimilarity(wanted, normalized);
                String date = item.optString("first_air_date",
                        item.optString("release_date", ""));
                String foundYear = date.length() >= 4 ? date.substring(0,4) : "";
                boolean yearMatch = year != null && year.matches("\\d{4}")
                        && year.equals(foundYear);
                if (year != null && year.matches("\\d{4}") && !foundYear.isEmpty()
                        && !year.equals(foundYear)) score -= 0.12;
                if (score > bestScore || (Math.abs(score-bestScore) < 0.0001 && yearMatch && !bestYearMatch)) {
                    bestScore = score;
                    bestYearMatch = yearMatch;
                    best = item;
                }
            }
            // Require a meaningful title similarity to avoid mapping to unrelated content.
            if (best != null && bestScore >= 0.72) {
                int id = best.optInt("id", 0);
                if (id > 0) {
                    resolvedTmdbIdCache = String.valueOf(id);
                    return resolvedTmdbIdCache;
                }
            }
            lastHttpFailure = "TMDB title lookup: no sufficiently close title/year match";
            resolvedTmdbIdCache = "0";
        } catch (Exception e) {
            lastHttpFailure = "TMDB title lookup: " + e.getClass().getSimpleName();
            resolvedTmdbIdCache = "0";
        }
        return "";
    }

    private JSONObject lookupTmdbTitle(String address) throws Exception {
        JSONObject response = new JSONObject(fetchJson(address, "GET", "{}", "", "follow"));
        if (!response.optBoolean("ok")) {
            lastHttpFailure = "TMDB title lookup HTTP " + response.optInt("status");
            return null;
        }
        return new JSONObject(response.optString("body", "{}"));
    }

    private double titleTokenSimilarity(String a, String b) {
        if (a == null || b == null || a.isEmpty() || b.isEmpty()) return 0.0;
        int[] previous = new int[b.length() + 1];
        int[] current = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) previous[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            current[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                current[j] = Math.min(Math.min(current[j - 1] + 1, previous[j] + 1),
                        previous[j - 1] + cost);
            }
            int[] swap = previous; previous = current; current = swap;
        }
        return 1.0 - ((double) previous[b.length()] / (double) Math.max(a.length(), b.length()));
    }

    private String normalizeTitle(String value) {
        return value == null ? "" : value.toLowerCase(java.util.Locale.ROOT)
                .replaceAll("[^\\p{L}\\p{N}]", "");
    }

    private boolean providerExpectsSettingsAsFifthArg(String code) {
        if (code == null) return false;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                "(?:function\\s+getStreams\\s*\\([^)]*,\\s*([A-Za-z_$][\\w$]*)|(?:const|let|var)\\s+getStreams\\s*=\\s*(?:async\\s*)?\\([^)]*,\\s*([A-Za-z_$][\\w$]*))",
                java.util.regex.Pattern.CASE_INSENSITIVE | java.util.regex.Pattern.DOTALL).matcher(code);
        if (!m.find()) return false;
        String arg = m.group(1) != null ? m.group(1) : m.group(2);
        arg = arg == null ? "" : arg.toLowerCase(java.util.Locale.ROOT);
        return arg.contains("setting") || arg.equals("opts") || arg.equals("options")
                || arg.equals("config") || arg.equals("configuration");
    }

    private void executeResolved(NuvioRepos.Provider provider, String code, String resolvedTmdbId) {
        final boolean[] returned = {false};
        final int runId = ++runSerial;
        activeRunId = runId;
        // Select the first argument according to the scraper's actual contract.
        // TMDB-backed providers receive a numeric TMDB ID; other providers retain the
        // canonical IMDb/TMDB ID supplied by the title record.
        boolean needsTmdb = requiresNumericTmdbId(provider, code);
        String declaredIdType = provider.idType == null ? "" : provider.idType.trim().toLowerCase(java.util.Locale.ROOT);
        String providerContentId;
        if (needsTmdb) {
            providerContentId = tmdbId.matches("\\d+") ? tmdbId
                    : (resolvedTmdbId != null && resolvedTmdbId.matches("\\d+") ? resolvedTmdbId : "");
        } else if (declaredIdType.equals("imdb") || declaredIdType.equals("imdb_id") || declaredIdType.equals("imdbid")) {
            providerContentId = isValidImdbId(imdbId) ? imdbId : "";
        } else if (declaredIdType.equals("title")) {
            providerContentId = title;
        } else if (declaredIdType.equals("slug")) {
            providerContentId = title == null ? "" : title.trim().toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-|-$", "");
        } else {
            providerContentId = isValidImdbId(imdbId) ? imdbId : tmdbId;
        }
        // VidLink distinguishes movies from TV by a null season argument.
        // StreamHub's general runtime uses 0/0 for movies, which makes the upstream
        // VidLink script incorrectly route a movie through /api/b/tv/{id}/0/0.
        // Keep the standard 0/0 contract for every other provider.
        String seasonArg = "vidlink".equalsIgnoreCase(provider.id) && "movie".equalsIgnoreCase(mediaType)
                ? "null" : String.valueOf(season);
        String episodeArg = "vidlink".equalsIgnoreCase(provider.id) && "movie".equalsIgnoreCase(mediaType)
                ? "null" : String.valueOf(episode);
        String wrapper = "(function(){try{" +
            "window.global=window;window.self=window;window.__streamhubRunToken=" + runId + ";window.SCRAPER_ID=" + JSONObject.quote(provider.id) + ";window.console={log:function(){try{StreamHubNative.log(" + JSONObject.quote(provider.id) + ",Array.prototype.join.call(arguments,' '));}catch(e){}},warn:function(){try{StreamHubNative.log(" + JSONObject.quote(provider.id) + ",Array.prototype.join.call(arguments,' '));}catch(e){}},error:function(){try{StreamHubNative.log(" + JSONObject.quote(provider.id) + ",Array.prototype.join.call(arguments,' '));}catch(e){}}};window.SCRAPER_SETTINGS=" + (provider.settings == null ? "{}" : provider.settings.toString()) + ";window.SCRAPER_TITLE=" + JSONObject.quote(title) + ";window.SCRAPER_YEAR=" + JSONObject.quote(year) + ";window.IMDB_ID=" + JSONObject.quote(isValidImdbId(imdbId) ? imdbId : "") + ";window.TMDB_ID=" + JSONObject.quote(tmdbId.matches("\\d+") ? tmdbId : (resolvedTmdbId != null && resolvedTmdbId.matches("\\d+") ? resolvedTmdbId : "")) + ";" +
            "var __module={exports:{}};var __exports=__module.exports;" +
            "var __require=function(n){if(n==='cheerio'||n==='cheerio-without-node-native'||n==='react-native-cheerio')return window.__streamhubCheerio;if(n==='axios')return window.__streamhubAxios;if(n==='node-fetch')return window.fetch;" +
            "if(n==='crypto-js'){if(!window.CryptoJS){var cr=JSON.parse(StreamHubNative.fetch('https://cdnjs.cloudflare.com/ajax/libs/crypto-js/4.2.0/crypto-js.min.js','GET','{}','','follow'));if(!cr.ok)throw new Error('Gagal memuat crypto-js');(0,eval)(cr.body);}return window.CryptoJS;}" +
            "throw new Error('Module '+n+' tidak tersedia di StreamHub');};" +
            "var __code=" + JSONObject.quote(code) + ";" +
            "var __globalFn=(new Function('module','exports','require',__code+';return typeof getStreams===\\'function\\'?getStreams:null;'))(__module,__exports,__require);" +
            "var __exp=__module.exports;var __fn=typeof __exp==='function'?__exp:(__exp&&(__exp.getStreams||(__exp.default&&(__exp.default.getStreams||__exp.default)))||__globalFn);" +
            "if(typeof __fn!=='function')throw new Error('Scraper tidak mengekspor getStreams()');" +
            // Adapt the fifth argument to the provider's declared function signature:
            // legacy providers receive title/year; Nuvio providers declaring opts/settings
            // receive the provider settings object. Shared metadata remains available globally.
            "Promise.resolve(__fn(" + JSONObject.quote(providerContentId) + "," +
            JSONObject.quote(mediaType) + "," + seasonArg + "," + episodeArg + "," +
            (providerExpectsSettingsAsFifthArg(code)
                    ? (provider.settings == null ? "{}" : provider.settings.toString())
                    : JSONObject.quote(title)) + "," + JSONObject.quote(year) +
            ")).then(function(v){StreamHubNative.complete(" +
            JSONObject.quote(provider.id) + ",JSON.stringify(v||[])," + runId + ");}).catch(function(e){StreamHubNative.fail(" +
            JSONObject.quote(provider.id) + ",String(e&&e.message||e)," + runId + ");});" +
            "}catch(e){StreamHubNative.fail(" + JSONObject.quote(provider.id) + ",String(e&&e.message||e)," + runId + ");}})();";
        activeProvider = provider;
        activeReturned = returned;
        String bootstrap = bootstrapJs();
        web.evaluateJavascript(bootstrap + wrapper, null);
        // Short, bounded budgets prevent one dead host from serially blocking the whole batch.
        // The two audited keyless providers get a modest allowance above the default.
        long providerBudget = "kisskh".equalsIgnoreCase(provider.id) ? 30000L
                : "7movies".equalsIgnoreCase(provider.id) ? 24000L
                : "desiflix".equalsIgnoreCase(provider.id) ? 22000L
                : "uhdmovies".equalsIgnoreCase(provider.id) ? 22000L
                : "yflix".equalsIgnoreCase(provider.id) ? 22000L
                : "xpass".equalsIgnoreCase(provider.id) ? 22000L
                : NuvioRepos.DIRECT_STREAMS_MANIFEST.equals(provider.repositoryUrl)
                    || NuvioRepos.KASSRA_PROVIDERS_MANIFEST.equals(provider.repositoryUrl)
                        ? 12000L
                        : NuvioRepos.COMMUNITY_SCRAPERS_MANIFEST.equals(provider.repositoryUrl)
                            ? 18000L : PLUGIN_TIMEOUT;
        main.postDelayed(() -> {
            if (activeRunId == runId && !returned[0] && !done) {
                returned[0]=true; failed++; addFailure(provider.name, "timeout" + (lastHttpFailure.isEmpty()?"":"; HTTP terakhir: "+lastHttpFailure) + diagnosticLogSuffix()); waiting=false; notifyCheckpoint(provider.name); runNext();
            }
        }, providerBudget + 500L);
    }

    private NuvioRepos.Provider activeProvider;
    private boolean[] activeReturned;
    private final java.util.concurrent.atomic.AtomicInteger fetchRequests = new java.util.concurrent.atomic.AtomicInteger();
    private final java.util.concurrent.atomic.AtomicInteger activeFetchRequests = new java.util.concurrent.atomic.AtomicInteger();

    private String diagnosticLogSuffix() {
        if (providerConsoleLog == null || providerConsoleLog.isEmpty()) return "";
        return "; log scraper: " + providerConsoleLog;
    }

    private final class Bridge {
        @JavascriptInterface public void log(String id, String message) {
            if (id == null || id.length() > 128 || activeProvider == null || !activeProvider.id.equals(id) || message == null) return;
            if (message.length() > 1024) message = message.substring(0, 1024);
            String clean = message.replace('\n', ' ').replace('\r', ' ')
                    .replaceAll("https?://[^\\s]+", "[URL]");
            if (clean.length() > 240) clean = clean.substring(0, 240);
            providerConsoleLog = (providerConsoleLog + " | " + clean);
            if (providerConsoleLog.length() > 900)
                providerConsoleLog = providerConsoleLog.substring(providerConsoleLog.length() - 900);
        }
        private void recordNetworkDiagnostic(String url, String responseJson) {
            if (activeProvider == null) return;
            String id = activeProvider.id == null ? "" : activeProvider.id.toLowerCase(java.util.Locale.ROOT);
            if (!id.equals("kisskh") && !id.equals("xpass") && !id.equals("moviebox")
                    && !id.equals("vidlink") && !id.equals("vidnest") && !id.equals("vidnestanime")
                    && !id.equals("vixsrc") && !id.equals("castle") && !id.equals("cinevibe")
                    && !id.equals("dooflix") && !id.equals("hdhub4u")) return;
            try {
                JSONObject response = new JSONObject(responseJson);
                URL parsed = new URL(url);
                String path = parsed.getHost() + parsed.getPath();
                JSONObject headers = response.optJSONObject("headers");
                String contentType = headers == null ? "" : headers.optString("content-type", "");
                String contentEncoding = headers == null ? "" : headers.optString("content-encoding", "identity");
                String contentLength = headers == null ? "" : headers.optString("content-length", "");
                String body = response.optString("body", "");
                String error = response.optString("error", "");
                String bodyPreview = body.replaceAll("<[^>]*>", " ")
                        .replaceAll("[\\r\\n\\t]+", " ").replaceAll("\\s+", " ").trim();
                if (bodyPreview.length() > 90) bodyPreview = bodyPreview.substring(0, 90);
                String line = "[HTTP] " + path + " status=" + response.optInt("status")
                        + " type=" + contentType + " encoding=" + contentEncoding
                        + (contentLength.isEmpty() ? "" : " length=" + contentLength)
                        + " body=" + (bodyPreview.isEmpty() ? "[empty]" : bodyPreview)
                        + (error.isEmpty() ? "" : " error=" + error.replaceAll("https?://[^\\s]+", "[URL]"));
                providerConsoleLog = (providerConsoleLog + " | " + line);
                if (providerConsoleLog.length() > 1100)
                    providerConsoleLog = providerConsoleLog.substring(providerConsoleLog.length() - 1100);
            } catch (Exception ignored) {}
        }
        @JavascriptInterface public String fetch(String url, String method, String headers, String body, String redirect) {
            if (fetchRequests.incrementAndGet() > MAX_FETCH_REQUESTS_PER_RUN)
                return "{\"ok\":false,\"status\":429,\"body\":\"\",\"error\":\"Provider request budget exceeded\",\"headers\":{}}";
            if (activeFetchRequests.incrementAndGet() > MAX_CONCURRENT_FETCH_REQUESTS) {
                activeFetchRequests.decrementAndGet();
                return "{\"ok\":false,\"status\":429,\"body\":\"\",\"error\":\"Too many concurrent provider requests\",\"headers\":{}}";
            }
            long startedAt = System.currentTimeMillis();
            try {
                String response = fetchJson(url, method, headers, body, redirect);
                recordNetworkDiagnostic(url, response);
                if (activeProvider != null) {
                    String id = activeProvider.id == null ? "" : activeProvider.id.toLowerCase(java.util.Locale.ROOT);
                    if (id.equals("castle") || id.equals("cinevibe") || id.equals("dooflix") || id.equals("hdhub4u")) {
                        try {
                            JSONObject measured = new JSONObject(response);
                            providerConsoleLog += " [HTTP timing] " + id + " " + measured.optInt("status")
                                    + " in " + (System.currentTimeMillis() - startedAt) + "ms"
                                    + (measured.optString("body", "").isEmpty() ? " empty-body" : "");
                        } catch (Exception ignored) {}
                    }
                }
                return response;
            } catch (Exception e) {
                String detail = e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
                lastHttpFailure = "HTTP 0 transport/read failure @" + safeHost(url) + " (" + detail + ")";
                JSONObject out=new JSONObject();
                try {
                    out.put("ok",false);out.put("status",0);out.put("body","");
                    out.put("error",detail);out.put("headers",new JSONObject());
                } catch(Exception ignored){}
                String response = out.toString();
                recordNetworkDiagnostic(url, response);
                return response;
            } finally {
                activeFetchRequests.decrementAndGet();
            }
        }
        private String safeHost(String address) {
            try { return new URL(address).getHost(); }
            catch (Exception ignored) { return "unknown-host"; }
        }
        @JavascriptInterface public void settingsComplete(String id, String json, int runId) {
            if (id == null || json == null || json.length() > 64 * 1024) return;
            main.post(() -> {
                if (!settingsMode || done || runId != activeRunId || activeProvider == null
                        || !activeProvider.id.equals(id) || activeReturned == null || activeReturned[0]) return;
                activeReturned[0] = true;
                JSONArray layout;
                try {
                    Object parsed = new org.json.JSONTokener(json).nextValue();
                    layout = parsed instanceof JSONArray ? (JSONArray) parsed : new JSONArray();
                    JSONArray safe = new JSONArray();
                    for (int i = 0; i < layout.length() && i < 80; i++) {
                        JSONObject field = layout.optJSONObject(i);
                        if (field == null) continue;
                        String type = field.optString("type", "info");
                        if (!("header".equals(type) || "info".equals(type) || "text".equals(type)
                                || "select".equals(type) || "toggle".equals(type))) continue;
                        String key = field.optString("key", "");
                        if (key.length() > 96 || field.optString("label", "").length() > 240) continue;
                        safe.put(field);
                    }
                    layout = safe;
                } catch (Exception e) {
                    finishSettings(new JSONArray(), "Format pengaturan provider tidak valid.");
                    return;
                }
                finishSettings(layout, null);
            });
        }
        @JavascriptInterface public void settingsFail(String id, String message, int runId) {
            if (id == null || id.length() > 128) return;
            final String detail = message == null ? "onSettings gagal." :
                    (message.length() > 240 ? message.substring(0, 240) : message);
            main.post(() -> {
                if (!settingsMode || done || runId != activeRunId || activeProvider == null
                        || !activeProvider.id.equals(id)) return;
                finishSettings(new JSONArray(), detail);
            });
        }
        @JavascriptInterface public void complete(String id, String json, int runId) {
            if (id == null || id.length() > 128) return;
            if (json == null || json.length() > MAX_RESULT_JSON) {
                main.post(() -> {
                    if (done || runId != activeRunId || activeProvider == null
                            || !activeProvider.id.equals(id) || activeReturned == null || activeReturned[0]) return;
                    activeReturned[0] = true;
                    failed++;
                    addFailure(activeProvider.name, "hasil scraper kosong atau melebihi batas 512 KB");
                    waiting = false;
                    notifyCheckpoint(activeProvider.name);
                    runNext();
                });
                return;
            }
            main.post(() -> {
                if (done || runId != activeRunId || activeProvider == null || !activeProvider.id.equals(id) || activeReturned == null || activeReturned[0]) return;
                activeReturned[0]=true; completed++;
                int streamCountBefore = streams.size();
                try {
                    JSONArray a=normalizeStreams(new org.json.JSONTokener(json).nextValue());
                    for(int i=0;i<a.length() && i<MAX_STREAMS_PER_PROVIDER && streams.size()<MAX_TOTAL_STREAMS;i++){
                        JSONObject item=a.optJSONObject(i); if(item==null)continue;
                        String url=item.optString("url","").trim();
                        if(!url.matches("(?i)^https?://.+") || isAdOrRedirectUrl(url))continue;
                        // Provider output is untrusted just like provider fetch() requests.
                        // Validate every playable URL before handing it to Media3/native networking.
                        try {
                            validateProviderRoute(new URL(url));
                        } catch (Exception blockedDestination) {
                            providerConsoleLog = (providerConsoleLog + " | stream URL blocked: "
                                    + safeHost(url) + " (" + blockedDestination.getClass().getSimpleName() + ")");
                            continue;
                        }
                        item.put("_nuvioProvider",activeProvider.name);
                        if(item.optString("name","").isEmpty())item.put("name",activeProvider.name);
                        if(item.optString("title","").isEmpty())item.put("title",item.optString("name",activeProvider.name));
                        streams.add(item);
                    }
                }catch(Exception ignored){}
                if (streams.size() == streamCountBefore) addFailure(activeProvider.name, "0 link langsung" + (lastHttpFailure.isEmpty()?"":"; HTTP terakhir: "+lastHttpFailure) + diagnosticLogSuffix());
                waiting=false;
                if(callback!=null) callback.onProgress(new ArrayList<>(streams), activeProvider.name, completed, providers.size());
                notifyCheckpoint(activeProvider.name);
                runNext();
            });
        }
        @JavascriptInterface public void fail(String id, String message, int runId) {
            if (id == null || id.length() > 128) return;
            if (message != null && message.length() > 512) message = message.substring(0, 512);
            final String safeMessage = message;
            main.post(() -> {
                if (done || runId != activeRunId || activeProvider == null || !activeProvider.id.equals(id) || activeReturned == null || activeReturned[0]) return;
                activeReturned[0]=true; failed++; addFailure(activeProvider.name, safeMessage); waiting=false; notifyCheckpoint(activeProvider.name); runNext();
            });
        }
    }

    /** Accept common stream result shapes used by community Nuvio providers. */
    private JSONArray normalizeStreams(Object parsed) throws Exception {
        JSONArray input = null;
        if (parsed instanceof JSONArray) input = (JSONArray) parsed;
        else if (parsed instanceof JSONObject) {
            JSONObject root = (JSONObject) parsed;
            String[] keys = {"streams", "results", "sources", "links", "data"};
            for (String key : keys) {
                Object value = root.opt(key);
                if (value instanceof JSONArray) { input = (JSONArray) value; break; }
            }
            if (input == null) {
                input = new JSONArray();
                if (root.has("url") || root.has("streamUrl") || root.has("link") || root.has("file")) input.put(root);
            }
        }
        JSONArray out = new JSONArray();
        if (input == null) return out;
        int limit = Math.min(input.length(), MAX_STREAMS_PER_PROVIDER);
        for (int i=0;i<limit && streams.size()+out.length()<MAX_TOTAL_STREAMS;i++) {
            Object value = input.opt(i);
            JSONObject item;
            if (value instanceof JSONObject) item = new JSONObject(value.toString());
            else if (value instanceof String) { item = new JSONObject(); item.put("url", value); }
            else continue;
            String url = item.optString("url", "").trim();
            if (url.isEmpty()) url = item.optString("streamUrl", item.optString("link", item.optString("file", item.optString("src", "")))).trim();
            if (url.isEmpty() && item.opt("data") instanceof JSONObject) {
                JSONObject nested = item.optJSONObject("data");
                url = nested.optString("url", nested.optString("link", "")).trim();
            }
            if (!url.isEmpty()) { item.put("url", url); out.put(item); }
        }
        return out;
    }

    private void notifyCheckpoint(String provider) {
        if (callback != null) callback.onCheckpoint(new ArrayList<>(streams), provider, requestedOffset + index, totalProviders);
    }

    /** Reject obvious advertising/interstitial URLs before exposing a scraper result as playable. */
    private boolean isAdOrRedirectUrl(String address) {
        try {
            URL u = new URL(address);
            String host = u.getHost().toLowerCase(java.util.Locale.ROOT);
            String path = (u.getPath() == null ? "" : u.getPath()).toLowerCase(java.util.Locale.ROOT);
            String query = (u.getQuery() == null ? "" : u.getQuery()).toLowerCase(java.util.Locale.ROOT);
            if (host.contains("doubleclick") || host.contains("adservice") || host.contains("adserver") || host.contains("popads") || host.contains("propellerads") || host.contains("adsterra") || host.contains("trafficjunky") || host.contains("exoclick") || host.contains("adf.ly") || host.contains("linkvertise") || host.contains("shorte.st")) return true;
            if (path.contains("/ads/") || path.contains("/redirect/") || path.contains("/out/") || path.contains("/click/") || path.contains("/go/") || path.contains("/interstitial/")) return true;
            if (query.contains("redirect_url=") || query.contains("adurl=") || query.contains("destination=") || query.contains("click=")) return true;
        } catch (Exception ignored) {}
        return false;
    }

    private static boolean sameOrigin(URL a, URL b) {
        int ap = a.getPort() >= 0 ? a.getPort() : ("https".equalsIgnoreCase(a.getProtocol()) ? 443 : 80);
        int bp = b.getPort() >= 0 ? b.getPort() : ("https".equalsIgnoreCase(b.getProtocol()) ? 443 : 80);
        return a.getProtocol().equalsIgnoreCase(b.getProtocol())
            && a.getHost().equalsIgnoreCase(b.getHost()) && ap == bp;
    }

    /** Scraper-supplied credentials and session headers belong only to the original origin. */
    private static String headersForHop(String headersJson, URL original, URL current) throws Exception {
        if (headersJson == null || headersJson.isEmpty() || sameOrigin(original, current)) return headersJson;
        JSONObject source = new JSONObject(headersJson), safe = new JSONObject();
        Iterator<String> keys = source.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            if (key.equalsIgnoreCase("User-Agent") || key.equalsIgnoreCase("Accept")
                    || key.equalsIgnoreCase("Accept-Language"))
                safe.put(key, source.optString(key, ""));
        }
        return safe.toString();
    }

    private HttpURLConnection openFetchConnection(URL u, String method, String headersJson, String body, String redirect, java.net.Proxy proxy) throws Exception {
        HttpURLConnection c=(HttpURLConnection)u.openConnection(proxy);
        c.setConnectTimeout(7000);c.setReadTimeout(10000);c.setInstanceFollowRedirects(false);
        c.setRequestMethod(method==null||method.isEmpty()?"GET":method.toUpperCase(java.util.Locale.ROOT));
        c.setRequestProperty("User-Agent","Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36");
        if(headersJson!=null&&!headersJson.isEmpty()){
            JSONObject h=new JSONObject(headersJson);Iterator<String> keys=h.keys();
            while(keys.hasNext()){
                String k=keys.next(), v=h.optString(k,"");
                String lower=k.toLowerCase(java.util.Locale.ROOT);
                // Provider code is untrusted. Never let it control HTTP framing,
                // proxy routing, connection reuse, or hop-by-hop transport headers.
                if (!k.matches("[!#$%&'*+.^_`|~0-9A-Za-z-]{1,80}")
                        || lower.equals("host") || lower.equals("content-length")
                        || lower.equals("accept-encoding") || lower.equals("connection")
                        || lower.equals("keep-alive") || lower.equals("proxy-connection")
                        || lower.startsWith("proxy-")
                        || lower.equals("transfer-encoding") || lower.equals("te")
                        || lower.equals("trailer") || lower.equals("upgrade")
                        || lower.equals("expect")) continue;
                if (v.length() > 8192 || v.indexOf('\r') >= 0 || v.indexOf('\n') >= 0)
                    throw new SecurityException("Invalid provider HTTP header value");
                c.setRequestProperty(k,v);
            }
        }
        // Scraper providers often request gzip/deflate as if running in Node. HttpURLConnection
        // does not consistently negotiate/decode every encoding; request identity to keep JSON bytes intact.
        c.setRequestProperty("Accept-Encoding","identity");
        if(body!=null&&!body.isEmpty()&&!"GET".equalsIgnoreCase(c.getRequestMethod())&&!"HEAD".equalsIgnoreCase(c.getRequestMethod())){
            c.setDoOutput(true);byte[] bytes=body.getBytes(StandardCharsets.UTF_8);try(java.io.OutputStream output=c.getOutputStream()){output.write(bytes);}
        }
        return c;
    }

    /** Prefer direct networking when its DNS answer is valid; use tunnel DNS only when direct resolution fails. */
    private java.net.Proxy validateProviderRoute(URL target) throws Exception {
        java.net.Proxy warpProxy = Warp.providerProxyFor(target.getHost());
        try {
            NuvioNetworkGuard.validate(target);
            return java.net.Proxy.NO_PROXY;
        } catch (SecurityException directValidationFailure) {
            if (warpProxy == null || warpProxy.type() == java.net.Proxy.Type.DIRECT)
                throw directValidationFailure;
            // This still rejects private/reserved answers when device DNS resolves them.
            // Only an unresolved public hostname may be delegated to the WARP tunnel resolver.
            NuvioNetworkGuard.validateForProxy(target, warpProxy);
            return warpProxy;
        }
    }

    private String fetchJson(String address, String method, String headersJson, String body, String redirect) throws Exception {
        if (address == null || address.length() > MAX_REQUEST_URL || address.trim().isEmpty())
            throw new SecurityException("Scraper request URL is missing or too long");
        if (headersJson != null && headersJson.length() > MAX_REQUEST_HEADERS)
            throw new SecurityException("Scraper request headers are too large");
        if (body != null && body.getBytes(StandardCharsets.UTF_8).length > MAX_REQUEST_BODY)
            throw new SecurityException("Scraper request body exceeds 256 KB");
        String requestMethod = method == null || method.trim().isEmpty() ? "GET" : method.trim().toUpperCase(java.util.Locale.ROOT);
        if (!requestMethod.matches("GET|POST|PUT|PATCH|DELETE|HEAD|OPTIONS"))
            throw new SecurityException("Unsupported scraper HTTP method");
        if (redirect != null && !redirect.trim().isEmpty()
                && !"manual".equalsIgnoreCase(redirect) && !"follow".equalsIgnoreCase(redirect))
            throw new SecurityException("Unsupported scraper redirect mode");
        URL original = new URL(address);
        URL current = original;
        String requestBody = body;
        boolean followRedirects = !"manual".equalsIgnoreCase(redirect);
        HttpURLConnection c = null;
        boolean viaWarp = false;
        int status = 0;
        try {
            for (int hop = 0; hop <= 5; hop++) {
                java.net.Proxy warpProxy = Warp.providerProxyFor(current.getHost());
                java.net.Proxy selectedProxy = validateProviderRoute(current);
                viaWarp = selectedProxy != null && selectedProxy.type() != java.net.Proxy.Type.DIRECT;
                if (viaWarp) {
                    c = openFetchConnection(current, requestMethod, headersForHop(headersJson, original, current), requestBody, "manual", selectedProxy);
                    status = c.getResponseCode();
                } else {
                    try {
                        c = openFetchConnection(current, requestMethod, headersForHop(headersJson, original, current), requestBody, "manual", java.net.Proxy.NO_PROXY);
                        status = c.getResponseCode();
                    } catch (java.io.IOException directError) {
                        if (c != null) c.disconnect();
                        if (warpProxy == null || warpProxy.type() == java.net.Proxy.Type.DIRECT) throw directError;
                        NuvioNetworkGuard.validateForProxy(current, warpProxy);
                        c = openFetchConnection(current, requestMethod, headersForHop(headersJson, original, current), requestBody, "manual", warpProxy);
                        viaWarp = true;
                        status = c.getResponseCode();
                    }
                }
                if (status == 403 && !viaWarp && warpProxy != null
                        && warpProxy.type() != java.net.Proxy.Type.DIRECT) {
                    c.disconnect();
                    NuvioNetworkGuard.validateForProxy(current, warpProxy);
                    c = openFetchConnection(current, requestMethod, headersForHop(headersJson, original, current), requestBody, "manual", warpProxy);
                    viaWarp = true;
                    status = c.getResponseCode();
                }
                boolean redirectStatus = status == 301 || status == 302 || status == 303 || status == 307 || status == 308;
                String location = c.getHeaderField("Location");
                if (!followRedirects || !redirectStatus || location == null || location.trim().isEmpty()) break;
                if (hop == 5) throw new java.io.IOException("Too many scraper redirects");
                URL next = new URL(current, location);
                if ("https".equalsIgnoreCase(current.getProtocol()) && "http".equalsIgnoreCase(next.getProtocol()))
                    throw new SecurityException("Scraper redirect from HTTPS to HTTP is blocked");
                c.disconnect();
                // Never replay a provider POST payload to a different origin, even when
                // the redirect uses 307/308 (which normally preserves the method/body).
                // Provider credentials are independently filtered by headersForHop().
                if (!sameOrigin(current, next) || status == 303 || ((status == 301 || status == 302)
                        && !"GET".equals(requestMethod) && !"HEAD".equals(requestMethod))) {
                    requestMethod = "GET";
                    requestBody = "";
                }
                current = next;
                viaWarp = false;
            }
            if (status >= 400) {
                String retryAfter = "";
                String retryValue = c.getHeaderField("Retry-After");
                if (status == 429 && retryValue != null && !retryValue.trim().isEmpty())
                    retryAfter = "; Retry-After: " + retryValue.trim();
                lastHttpFailure = "HTTP " + status + " @ " + current.getHost()
                        + (viaWarp ? " via WARP" : " direct") + retryAfter;
            }
            long declaredLength = c.getContentLengthLong();
            if (declaredLength > MAX_BODY)
                throw new Exception("Respons scraper melebihi batas 1 MB");
            InputStream in = status >= 400 ? c.getErrorStream() : c.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            if (in != null) {
                String contentEncoding = c.getHeaderField("Content-Encoding");
                InputStream decoded = in;
                if (contentEncoding != null) {
                    String[] encodings = contentEncoding.toLowerCase(java.util.Locale.ROOT).split(",");
                    for (int i = encodings.length - 1; i >= 0; i--) {
                        String encoding = encodings[i].trim();
                        if ("gzip".equals(encoding) || "x-gzip".equals(encoding)) decoded = new GZIPInputStream(decoded);
                        else if ("deflate".equals(encoding)) decoded = new InflaterInputStream(decoded);
                    }
                }
                try (InputStream stream = decoded) {
                    byte[] b = new byte[8192]; int n, total = 0;
                    while ((n = stream.read(b)) != -1) {
                        total += n;
                        if (total > MAX_BODY) throw new Exception("Respons scraper setelah dekompresi melebihi 1 MB");
                        out.write(b, 0, n);
                    }
                }
            }
            JSONObject result = new JSONObject(), responseHeaders = new JSONObject();
            Map<String,List<String>> fields = c.getHeaderFields();
            if (fields != null) for (Map.Entry<String,List<String>> e : fields.entrySet())
                if (e.getKey() != null && !e.getValue().isEmpty())
                    responseHeaders.put(e.getKey().toLowerCase(java.util.Locale.ROOT), e.getValue().get(0));
            String finalUrl = c.getURL() == null ? current.toString() : c.getURL().toString();
            result.put("ok", status >= 200 && status < 300).put("status", status)
                .put("body", new String(out.toByteArray(), StandardCharsets.UTF_8))
                .put("headers", responseHeaders).put("url", finalUrl)
                .put("redirected", !address.equals(finalUrl)).put("route", viaWarp ? "warp" : "direct");
            return result.toString();
        } finally {
            if (c != null) c.disconnect();
        }
    }
    private String bootstrapJs() {
        // WebSocket and WebRTC do not pass through WebViewClient.shouldInterceptRequest.
        // Disable socket/worker APIs in this isolated scraper WebView so providers cannot
        // bypass the guarded StreamHubNative.fetch() network path.
        return "try{var __shBlockedSocket=function(){throw new Error('WebSocket disabled in provider sandbox');};Object.defineProperty(window,'WebSocket',{value:__shBlockedSocket,writable:false,configurable:false});}catch(e){}" +
        "try{var __shBlockedRtc=function(){throw new Error('WebRTC disabled in provider sandbox');};Object.defineProperty(window,'RTCPeerConnection',{value:__shBlockedRtc,writable:false,configurable:false});Object.defineProperty(window,'webkitRTCPeerConnection',{value:__shBlockedRtc,writable:false,configurable:false});}catch(e){}" +
        "try{var __shBlockedWorker=function(){throw new Error('Workers disabled in provider sandbox');};Object.defineProperty(window,'Worker',{value:__shBlockedWorker,writable:false,configurable:false});Object.defineProperty(window,'SharedWorker',{value:__shBlockedWorker,writable:false,configurable:false});Object.defineProperty(window,'EventSource',{value:__shBlockedWorker,writable:false,configurable:false});Object.defineProperty(window,'WebTransport',{value:__shBlockedWorker,writable:false,configurable:false});if(navigator.serviceWorker)Object.defineProperty(navigator,'serviceWorker',{value:undefined,writable:false,configurable:false});if(navigator.sendBeacon)Object.defineProperty(navigator,'sendBeacon',{value:function(){return false;},writable:false,configurable:false});}catch(e){}" +
        "window.fetch=async function(u,o){o=o||{};var r=JSON.parse(StreamHubNative.fetch(String(u),o.method||'GET',JSON.stringify(o.headers||{}),o.body||'',o.redirect||'follow'));return {ok:r.ok,status:r.status,statusText:'',url:r.url||String(u),redirected:!!r.redirected,headers:{get:function(n){return r.headers[String(n).toLowerCase()]||null;},has:function(n){return Object.prototype.hasOwnProperty.call(r.headers,String(n).toLowerCase());},forEach:function(fn){Object.keys(r.headers).forEach(function(k){fn(r.headers[k],k);});}},text:function(){return Promise.resolve(r.body||'');},json:function(){var b=r.body||'',ct=r.headers[String('content-type').toLowerCase()]||'';try{if(!b.trim())throw new Error('empty response body');return Promise.resolve(JSON.parse(b));}catch(e){var p=b.replace(/[\\r\\n\\t]+/g,' ').slice(0,150);return Promise.reject(new Error('JSON parse failed; HTTP '+r.status+'; Content-Type '+ct+'; body preview: '+(p||'[empty]')+'; '+String(e&&e.message||e)));}},clone:function(){return this;}};};" +
        "window.__streamhubAxios=(function(){function merge(a,b){var o={},k;for(k in (a||{}))o[k]=a[k];for(k in (b||{}))o[k]=b[k];o.headers=Object.assign({},(a&&a.headers)||{},(b&&b.headers)||{});return o;}function request(cfg){cfg=cfg||{};var method=String(cfg.method||'GET').toUpperCase(),url=String(cfg.url||'');if(cfg.baseURL&&!/^https?:/i.test(url))url=new URL(url,cfg.baseURL).toString();if(cfg.params){var u=new URL(url,location.href);Object.keys(cfg.params).forEach(function(k){var v=cfg.params[k];if(v===undefined||v===null)return;(Array.isArray(v)?v:[v]).forEach(function(x){u.searchParams.append(k,String(x));});});url=u.toString();}var data=cfg.data,form=typeof URLSearchParams!=='undefined'&&data instanceof URLSearchParams,body=data==null?'':(typeof data==='string'?data:(form?data.toString():JSON.stringify(data))),headers=cfg.headers||{};if(form&&!headers['Content-Type']&&!headers['content-type'])headers=Object.assign({'Content-Type':'application/x-www-form-urlencoded'},headers);else if(data!=null&&!headers['Content-Type']&&!headers['content-type']&&typeof data!=='string')headers=Object.assign({'Content-Type':'application/json'},headers);return new Promise(function(resolve,reject){try{var raw=JSON.parse(StreamHubNative.fetch(url,method,JSON.stringify(headers),body,cfg.redirect||'follow')),rh=raw.headers||{},outHeaders={};Object.keys(rh).forEach(function(k){outHeaders[k.toLowerCase()]=rh[k];});var responseData=raw.body||'';if(cfg.responseType!=='text'&&(/json/i.test(outHeaders['content-type']||'')||/^\\s*[\\[{]/.test(responseData))){try{responseData=JSON.parse(responseData);}catch(ignore){}}var response={data:responseData,status:raw.status||0,statusText:'',headers:outHeaders,config:cfg,request:{responseURL:raw.url||url},url:raw.url||url};var valid=typeof cfg.validateStatus==='function'?cfg.validateStatus(response.status):(response.status>=200&&response.status<300);if(raw.ok&&valid)resolve(response);else{var error=new Error('Request failed with status code '+response.status);error.response=response;error.config=cfg;reject(error);}}catch(e){reject(e);}});}var ax=function(c){return request(c);};ax.request=request;ax.get=function(url,c){return request(merge(c,{url:url,method:'GET'}));};ax.delete=function(url,c){return request(merge(c,{url:url,method:'DELETE'}));};ax.head=function(url,c){return request(merge(c,{url:url,method:'HEAD'}));};ax.options=function(url,c){return request(merge(c,{url:url,method:'OPTIONS'}));};ax.post=function(url,data,c){return request(merge(c,{url:url,method:'POST',data:data}));};ax.put=function(url,data,c){return request(merge(c,{url:url,method:'PUT',data:data}));};ax.patch=function(url,data,c){return request(merge(c,{url:url,method:'PATCH',data:data}));};ax.create=function(base){var inst=function(c){return request(merge(base,c));};['get','delete','head','options'].forEach(function(m){inst[m]=function(url,c){return request(merge(base,merge(c,{url:url,method:m})));};});['post','put','patch'].forEach(function(m){inst[m]=function(url,data,c){return request(merge(base,merge(c,{url:url,method:m,data:data})));};});inst.request=inst;inst.defaults=base||{};return inst;};ax.all=function(a){return Promise.all(a);};ax.spread=function(fn){return function(a){return fn.apply(null,a);};};ax.isAxiosError=function(e){return !!(e&&e.response);};ax.defaults={headers:{common:{}}};ax.default=ax;return ax;})();" +
        "window.__streamhubCheerio={load:function(html){var doc=new DOMParser().parseFromString(String(html||''),'text/html');" +
        "try{var patchContains=function(proto){if(!proto||proto.__streamhubContainsPatched||!proto.querySelectorAll)return;var nativeQSA=proto.querySelectorAll;proto.querySelectorAll=function(selector){if(typeof selector!=='string'||selector.indexOf(':contains(')<0)return nativeQSA.call(this,selector);var m=selector.match(/^(.*?)\\s*:contains\\((['\\\"])(.*?)\\2\\)\\s*$/);if(!m)throw new Error('Selector :contains tidak didukung: '+selector);var base=m[1].trim()||'*',needle=m[3];var nodes=Array.prototype.filter.call(nativeQSA.call(this,base),function(n){return (n.textContent||'').indexOf(needle)>=0;});nodes.item=function(i){return nodes[i]||null;};return nodes;};proto.__streamhubContainsPatched=true;};patchContains(window.Element&&Element.prototype);patchContains(window.Document&&Document.prototype);}catch(ignore){}" +
        "function C(nodes){this.nodes=nodes||[];this.length=this.nodes.length;}" +
        "C.prototype.each=function(fn){this.nodes.forEach(function(n,i){fn.call(n,i,n);});return this;};" +
        "C.prototype.get=function(i){return i===undefined?this.nodes:this.nodes[i<0?this.nodes.length+i:i];};" +
        "C.prototype.toArray=function(){return this.nodes.slice();};" +
        "C.prototype.eq=function(i){var n=this.get(i);return new C(n?[n]:[]);};C.prototype.first=function(){return this.eq(0);};C.prototype.last=function(){return this.eq(-1);};" +
        "C.prototype.text=function(){return this.nodes.map(function(n){return n.textContent||'';}).join('');};" +
        "C.prototype.html=function(){return this.nodes.length?this.nodes[0].innerHTML:null;};" +
        "C.prototype.attr=function(k){return this.nodes.length?this.nodes[0].getAttribute(k):undefined;};" +
        "C.prototype.find=function(s){var a=[];this.nodes.forEach(function(n){a=a.concat(Array.from(n.querySelectorAll(s)));});return new C(a);};" +
        "C.prototype.children=function(){var a=[];this.nodes.forEach(function(n){a=a.concat(Array.from(n.children||[]));});return new C(a);};" +
        "C.prototype.parent=function(){var a=[];this.nodes.forEach(function(n){if(n.parentElement&&a.indexOf(n.parentElement)<0)a.push(n.parentElement);});return new C(a);};" +
        "C.prototype.next=function(){return new C(this.nodes.map(function(n){return n.nextElementSibling;}).filter(Boolean));};C.prototype.prev=function(){return new C(this.nodes.map(function(n){return n.previousElementSibling;}).filter(Boolean));};" +
        "C.prototype.filter=function(fn){return new C(this.nodes.filter(function(n,i){return fn.call(n,i,n);}));};" +
        "C.prototype.map=function(fn){var a=this.nodes.map(function(n,i){return fn.call(n,i,n);});return {get:function(){return a;},toArray:function(){return a;}};};" +
        "function $(s,ctx){if(s instanceof C)return s;if(s&&s.nodeType)return new C([s]);if(typeof s!=='string')return new C([]);" +
        "var root=ctx instanceof C?(ctx.nodes[0]||doc):(ctx&&ctx.nodeType?ctx:doc);" +
        "var m=s.match(/^(.*?)\\s*:contains\\((['\"])(.*?)\\2\\)\\s*$/);var q=m?m[1]:s;var a=Array.from(root.querySelectorAll(q||'*'));if(m)a=a.filter(function(n){return (n.textContent||'').indexOf(m[3])>=0;});return new C(a);}" +
        "$.html=function(n){return n?n.outerHTML:doc.documentElement.outerHTML;};return $;}};";
    }


    private void addFailure(String provider, String reason) {
        if (reason == null || reason.trim().isEmpty()) reason = "gagal tanpa detail";
        String line = provider + ": " + reason.replace('\n', ' ').replace('\r', ' ');
        if (failureDetails.size() < 20) failureDetails.add(line);
    }

    private String diagnosticSummary() {
        if (failureDetails.isEmpty()) return "";
        StringBuilder out = new StringBuilder(" Diagnostik provider: ");
        for (int i=0;i<failureDetails.size();i++) {
            if (i>0) out.append(" | ");
            out.append(failureDetails.get(i));
        }
        return out.toString();
    }

    private void finish(String summary) {
        if(done)return;done=true;
        if(web!=null){web.stopLoading();web.removeJavascriptInterface("StreamHubNative");web.destroy();web=null;}
        if(host!=null&&host.getParent() instanceof ViewGroup)((ViewGroup)host.getParent()).removeView(host);
        if(callback!=null)callback.onComplete(streams,summary,nextOffset,totalProviders);
    }
}
