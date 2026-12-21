package me.champdev.weblock;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.text.TextUtils;
import android.text.format.DateUtils;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Start screen: Continue watching, then the sources' streaming sites by category, then the user's own sites. */
public class Home extends Activity {
    // One accent, kept for play and progress; everything else is ink, two card tones and two text tones
    static final int BG = 0xFF08111F, CARD = 0xFF111E31, CARD_HI = 0xFF1B2C46, NAV = 0xFF0B1728, ACCENT = 0xFF28B8FF, TEXT = 0xFFF2F7FF, MUTED = 0xFF9AAAC0;
    static final int PURPLE = 0xFF8B5CF6;
    // Decoded pictures: a sixth of the app's memory (it was a fixed 24 MB, about 17 posters, so scrolling back decoded them all again)
    static final LruCache<String, Bitmap> images = new LruCache<String, Bitmap>((int) Math.min(Runtime.getRuntime().maxMemory() / 6, 64L << 20)) {
        @Override protected int sizeOf(String k, Bitmap b) { return b.getAllocationByteCount(); }
    };
    // Pictures load on their own threads (the shared pool is busy with catalogs and WARP), one download per picture however many cards ask
    static final java.util.concurrent.ExecutorService imagePool = java.util.concurrent.Executors.newFixedThreadPool(6);
    static final Map<String, List<java.util.function.Consumer<Bitmap>>> loading = new HashMap<>();
    static final Map<String, Long> failed = new java.util.concurrent.ConcurrentHashMap<>();   // address -> when it failed: not asked again for a while
    static final long IMAGE_DISK_MAX = 200L << 20;

    ScrollView page;
    LinearLayout col;
    static final int GREEN = 0xFF6EE7A0, AMBER = 0xFFFFC857;
    int side, slack, cardW = 220, cardH = 92, gapDp = 14;

    /** TV value on a TV, tighter value on a phone (dp / sp). */
    int u(float tv, float phone) { return dp(App.tv ? tv : phone); }
    float sp(float tv, float phone) { return App.tv ? tv : phone; }
    TextView warpChip;
    View firstCard;
    final Runnable warpChanged = this::updateChips;

    static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    int dp(float v) {
        return dp(this, v);
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (GifView.on()) GifView.prefetch();   // the loading cats (Settings, Loading screen), fetched once
        else App.io.execute(() -> {   // cats off: nothing kept, so the folder goes and this is one look from then on
            java.io.File dir = new java.io.File(getFilesDir(), "gif");
            java.io.File[] old = dir.listFiles();
            if (old != null) { for (java.io.File f : old) f.delete(); dir.delete(); }
        });
        android.view.ViewTreeObserver seen = getWindow().getDecorView().getViewTreeObserver();
        seen.addOnScrollChangedListener(this::checkLazy);
        seen.addOnGlobalLayoutListener(this::checkLazy);
        if (state == null && getClass() == Home.class) App.io.execute(Home::trimImages);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        ScrollView sv = page = new ScrollView(this);
        sv.setBackgroundColor(BG);
        sv.setFillViewport(true);
        col = new LinearLayout(this) {
            /** RIGHT at the end of a row stays there: the nearest thing further right sits in another row (the remote jumped up to a chip). */
            @Override public View focusSearch(View focused, int direction) {
                View next = super.focusSearch(focused, direction);
                if (direction != View.FOCUS_RIGHT || next == null || focused == null || !inside(next, this)) return next;
                int[] a = new int[2], b = new int[2];
                focused.getLocationOnScreen(a);
                next.getLocationOnScreen(b);
                return b[1] < a[1] + focused.getHeight() && a[1] < b[1] + next.getHeight() ? next : focused;
            }
        };
        col.setOrientation(LinearLayout.VERTICAL);
        // One margin on every side; rows get a little slack past it so the grown focus ring never clips
        side = u(16, 10);
        slack = u(10, 6);
        cardW = App.tv ? 220 : 156;
        cardH = App.tv ? 92 : 62;
        gapDp = App.tv ? 14 : 8;
        col.setPadding(side, App.tv ? (tabs() ? dp(18) : side) : dp(6), side, App.tv ? side : dp(12));
        col.setClipToPadding(false);
        col.setClipChildren(false);   // grown cards and their rings draw past their rows
        sv.addView(col);
        sv.setOnScrollChangeListener((v, x, y, ox, oy) -> nearEnd());
        if (App.tv) sv.getViewTreeObserver().addOnGlobalFocusChangeListener((old, now) -> { if (now != null && now != col && inside(now, col)) lastCard = now; });
        if (!App.tv && tabs()) {
            // Pull down at the top of a tab to load it again
            float[] from = {-1};
            sv.setOnTouchListener((v, e) -> {
                int a = e.getActionMasked();
                if (a == android.view.MotionEvent.ACTION_MOVE && sv.getScrollY() == 0 && !refreshing) {
                    if (from[0] < 0) from[0] = e.getRawY();
                    col.setTranslationY(Math.max(0, Math.min((e.getRawY() - from[0]) / 3, dp(64))));
                } else if (a == android.view.MotionEvent.ACTION_UP || a == android.view.MotionEvent.ACTION_CANCEL) {
                    boolean go = a == android.view.MotionEvent.ACTION_UP && col.getTranslationY() >= dp(48);
                    col.animate().translationY(0).setDuration(150).start();
                    from[0] = -1;
                    if (go) refresh();
                } else from[0] = -1;
                return false;
            });
        }
        if (tabs() && state == null) tab = 0;
        setContentView(withNav(sv));
        Warp.listeners.add(warpChanged);
        CustomSites.refresh(this);   // quietly refresh user website indexes and follow working redirects

        // Startup work may finish after the user has moved away from Home; never redraw a different tab.
        final int startupTab = tab;
        // Once per install: an update from a version with built-in sources gets them added (Sources.migrate), then a notice
        if (!App.prefs.contains("sourcesVersion")) Warp.whenSettled(() -> App.io.execute(() -> {
            if (Sources.migrate()) runOnUiThread(() -> { if (uiAlive() && tab == startupTab) build(); });
        }));
        // The sources (sites, channels, title links) refresh whenever the app starts and they are older than 12 hours
        if (Sources.stale() || Iptv.stale()) Warp.whenSettled(() -> App.io.execute(() -> {
            boolean sources = Sources.stale() && Sources.refresh(null);
            boolean iptv = Iptv.stale() && Iptv.refresh();
            if (sources || iptv) runOnUiThread(() -> { if (uiAlive() && tab == startupTab) build(); });
        }));
        Warp.whenSettled(() -> App.io.execute(Sources::refreshLinks));
        // Test the channels that were not checked lately (a few at a time, in the background)
        Warp.whenSettled(() -> App.io.execute(Iptv::sweep));
        // A newer release on GitHub shows as a line on Home
        if (Update.due()) App.io.execute(() -> {
            if (Update.check()) runOnUiThread(() -> { if (uiAlive() && tab == startupTab) build(); });
        });   // GitHub's API is open: no waiting for WARP
    }

    boolean resumed;

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        boolean back = App.tv && (focusKey != null || focusPath != null) && savedTab == tab;   // coming back from a video or a page
        skipFocus = back;
        if (back) {   // the page holds the focus (unseen) while it is redrawn, so it never flashes on the rail's first button
            col.setFocusable(true);
            col.setDefaultFocusHighlightEnabled(false);
            col.requestFocus();
        }
        build();
        skipFocus = false;
        if (back) restoreFocus(15);
        else if (savedTab == tab && savedScroll > 0) restoreScroll(savedScroll);   // a phone, or a TV whose remote sat on the rail
    }

    // ---- TV: the remote's place is kept. Coming back to a screen puts it on the card it left from, not on the first button ----

    String focusKey;   // the card's own key (a title, channel or site), when it has one
    int[] focusPath;   // where it sat in the page: child numbers from the page down to it
    int savedScroll, savedTab = -1;
    View lastCard;   // TV: the card in the page the remote was on last (it is on the rail when a tab is pressed)
    final java.util.Map<Integer, Object[]> places = new java.util.HashMap<>();   // tab > {focusKey, focusPath, scroll}: where each tab was left

    @Override protected void onPause() {
        resumed = false;
        col.removeCallbacks(heroTick);
        super.onPause();
        heroGeneration = -1;   // invalidate a tick already leaving the queue
        View f = getCurrentFocus();
        focusKey = null;
        focusPath = null;
        savedScroll = page.getScrollY();
        savedTab = tab;
        if (!App.tv || f == null || !inside(f, col)) return;
        rememberPlace(f);
    }

    /**
     * The page is redrawn (back from another screen, or a tab picked again) and scrolls back to where it was. The redrawn page is
     * measured a moment later and lists arrive later still (a long list's next page loads when the scroll reaches its end), so the
     * place is put back until it has held for 3 looks in a row, for 2.5 seconds at most; a touch ends it.
     */
    void restoreScroll(int y, int at, int tries, int held) {
        if (!uiActive() || !page.isAttachedToWindow() || at != built + touches || tries <= 0) return;
        boolean there = page.getScrollY() == y;
        if (!there) page.scrollTo(0, y);
        if (!there || held < 3) col.postDelayed(() -> restoreScroll(y, at, tries - 1, there ? held + 1 : 0), 100);
    }

    void restoreScroll(int y) {
        restoreScroll(y, built + touches, 25, 0);
    }

    int touches;   // counts presses on the screen: one ends a restoreScroll in progress

    @Override public boolean dispatchTouchEvent(android.view.MotionEvent e) {
        if (e.getAction() == android.view.MotionEvent.ACTION_DOWN) touches++;   // the user moves the page: nothing late may move it back
        return super.dispatchTouchEvent(e);
    }

    /** The card the remote is on (its key and its place in the page), with the scroll and the tab, for restoreFocus. */
    void rememberPlace(View f) {
        focusKey = f.getTag() instanceof String ? (String) f.getTag() : null;
        List<Integer> path = new ArrayList<>();
        for (View v = f; v != col; v = (View) v.getParent()) path.add(0, ((android.view.ViewGroup) v.getParent()).indexOfChild(v));
        focusPath = new int[path.size()];
        for (int i = 0; i < focusPath.length; i++) focusPath[i] = path.get(i);
        savedScroll = page.getScrollY();
        savedTab = tab;
    }

    /**
     * build() again with the scroll and the remote where they were: a setting changed, so the page is redrawn but the user stays on the
     * row (a plain build() starts at the top and the remote lands on the first card, so every change meant scrolling back down).
     */
    void rebuild() {
        if (!uiAlive()) return;
        View f = getCurrentFocus();
        int y = page.getScrollY();
        boolean keep = App.tv && f != null && inside(f, col);
        if (keep) {
            rememberPlace(f);
            col.setFocusable(true);   // the page holds the focus (unseen) while it is redrawn, as in onResume
            col.setDefaultFocusHighlightEnabled(false);
            col.requestFocus();
        }
        skipFocus = keep;
        build();
        skipFocus = false;
        if (keep) restoreFocus(15);
        else {
            final int expectedBuild = built;
            page.post(() -> { if (uiActive() && expectedBuild == built && page.isAttachedToWindow()) page.scrollTo(0, y); });
        }
    }

    // ---- Infinite scroll: the next page of a long list arrives when the page is scrolled to within a screen of its end ----

    Runnable nextPage;   // loads it; run once, the page that arrives sets the next one
    boolean focusFirst;  // TV: the remote opens on the first poster when its list arrives

    void nearEnd() {
        View content = page.getChildAt(0);
        Runnable r = nextPage;
        if (r == null || content == null || page.getScrollY() + 3 * page.getHeight() < content.getBottom()) return;
        nextPage = null;
        r.run();
    }

    /** TV: when a list arrives, the remote opens on its first card (or the Retry button) unless it already moved into the page. */
    void focusContent(View first) {
        if (firstCard == null) firstCard = first;
        if (!uiActive() || !first.isAttachedToWindow() || !inside(first, col) || !focusFirst) return;
        focusFirst = false;
        if (!inside(getCurrentFocus(), col)) { firstCard.requestFocus(); autoFocus = firstCard; col.setFocusable(false); }
    }

    View autoFocus;   // the card focusContent chose: a row that turns up above it takes the focus while the remote has not moved

    /** Whether `a` is higher on the page than `b` (rows arrive in any order; only one above may take the focus). */
    static boolean above(View a, View b) {
        int[] pa = new int[2], pb = new int[2];
        a.getLocationInWindow(pa);
        b.getLocationInWindow(pb);
        return pa[1] < pb[1];
    }

    static boolean inside(View v, View root) {
        for (android.view.ViewParent p = v == null ? null : v.getParent(); p != null; p = p.getParent()) if (p == root) return true;
        return false;
    }

    /** The card at the remembered place if it is the same card, else the first card with its key, else whatever sits at the place. Rows that fill in late are waited for. */
    void restoreFocus(int tries) {
        restoreFocus(tries, built);
    }

    void restoreFocus(int tries, int expectedBuild) {
        if (!uiActive() || expectedBuild != built || focusKey == null && focusPath == null) return;
        View at = col;
        for (int i = 0; focusPath != null && at != null && i < focusPath.length; i++)
            at = at instanceof android.view.ViewGroup && focusPath[i] < ((android.view.ViewGroup) at).getChildCount() ? ((android.view.ViewGroup) at).getChildAt(focusPath[i]) : null;
        if (at == col || (at != null && !at.isFocusable())) at = null;
        View pick = at != null && (focusKey == null || focusKey.equals(at.getTag())) ? at : focusKey != null ? keyed(col, focusKey) : null;
        if (pick == null && tries <= 0) pick = at;   // the card is gone (watched to the end, removed): the same spot
        if (pick == null && tries > 0) { col.postDelayed(() -> restoreFocus(tries - 1, expectedBuild), 100); return; }
        focusKey = null;
        focusPath = null;
        if (pick == null) pick = firstCard;
        if (pick != null && pick.isAttachedToWindow() && inside(pick, col)) {
            page.scrollTo(0, savedScroll);
            pick.requestFocus();
        }
        col.setFocusable(false);
    }

    static View keyed(View v, String key) {
        if (v.isFocusable() && key.equals(v.getTag())) return v;
        if (v instanceof android.view.ViewGroup) for (int i = 0; i < ((android.view.ViewGroup) v).getChildCount(); i++) {
            View hit = keyed(((android.view.ViewGroup) v).getChildAt(i), key);
            if (hit != null) return hit;
        }
        return null;
    }

    View railView;

    @Override public boolean dispatchKeyEvent(android.view.KeyEvent e) {
        if (holdBack(this, e)) return true;
        // TV: Up and Down stay where they are, in the page or in the rail. (Android picks the nearest button anywhere on screen,
        // so Down at the end of a page jumped into the rail.) Left and Right cross between the two.
        int k = e.getKeyCode();
        View f = getCurrentFocus();
        if (App.tv && f != null && (k == android.view.KeyEvent.KEYCODE_DPAD_UP || k == android.view.KeyEvent.KEYCODE_DPAD_DOWN) && !(f instanceof EditText)) {
            android.view.ViewGroup zone = inside(f, page) ? page : railView != null && inside(f, railView) ? (android.view.ViewGroup) railView : null;
            if (zone != null) {
                if (e.getAction() == android.view.KeyEvent.ACTION_DOWN) {
                    View n = android.view.FocusFinder.getInstance().findNextFocus(zone, f, k == android.view.KeyEvent.KEYCODE_DPAD_UP ? View.FOCUS_UP : View.FOCUS_DOWN);
                    if (n != null) n.requestFocus();
                    else if (zone == page) page.arrowScroll(k == android.view.KeyEvent.KEYCODE_DPAD_UP ? View.FOCUS_UP : View.FOCUS_DOWN);   // text past the last card
                }
                return true;
            }
        }
        return super.dispatchKeyEvent(e);
    }

    @Override public boolean onKeyUp(int k, android.view.KeyEvent e) {
        View f = getCurrentFocus();
        if (k != android.view.KeyEvent.KEYCODE_MENU || f == null) return super.onKeyUp(k, e);
        f.performLongClick();
        return true;
    }

    @Override protected void onDestroy() {
        resumed = false;
        col.removeCallbacks(heroTick);
        heroGeneration = -1;
        Warp.listeners.remove(warpChanged);
        for (android.os.Handler handler : new java.util.ArrayList<>(pollingHandlers)) handler.removeCallbacksAndMessages(null);
        pollingHandlers.clear();
        super.onDestroy();
    }

    boolean refreshing;
    // The user's indexed-video catalog keeps its filters while Home is redrawn.
    String indexedOriginFilter = "";
    String indexedCategoryFilter = "";
    int indexedCatalogPage = 0;
    int indexedCatalogPageSize = 20;
    String indexedSearchQuery = "";
    int indexedSortMode = 0; // 0 = urutan sumber, 1 = A-Z, 2 = Z-A

    /** Refresh only the data source owned by the selected tab, then redraw that tab if it is still visible. */
    void refresh() {
        if (refreshing) return;
        Catalog.expire();
        final int t = tab;
        if (t != 0 && t != 4 && t != 6) {
            build(); // Movie, TV, Anime and indexed catalogs reload through their normal page loaders.
            return;
        }

        refreshing = true;
        final int requestBuild = built;
        View spin = new Spinner(this);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(28), dp(28));
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        lp.setMargins(0, dp(8), 0, dp(8));
        col.addView(spin, 0, lp);
        App.io.execute(() -> {
            if (t == 6) Iptv.refresh();
            else Sources.refresh(Sources.SITES); // Home websites and Sports/Live site groups.
            runOnUiThread(() -> {
                refreshing = false;
                if (uiAlive() && tab == t && built == requestBuild) build();
            });
        });
    }

    /**
     * A screen's content with the navigation around it, on every screen: a TV has the rail down the left side (one Left press from any row),
     * a phone the tabs along the bottom, and on the tab screens the top bar. A page on top of the tabs (title, search, a list) goes Home on a tab press.
     */
    View withNav(View content) {
        tabViews.clear();
        tabBar = tabBar();
        LinearLayout root = new LinearLayout(this);
        root.setBackgroundColor(BG);
        if (App.tv) {
            root.addView(rail(), new LinearLayout.LayoutParams(dp(RAIL), -1));
            root.addView(content, new LinearLayout.LayoutParams(0, -1, 1));
        } else {
            root.setOrientation(LinearLayout.VERTICAL);
            if (tabs()) root.addView(topBar());
            root.addView(content, new LinearLayout.LayoutParams(-1, 0, 1));
            View line = new View(this);
            line.setBackgroundColor(0x14FFFFFF);
            root.addView(line, new LinearLayout.LayoutParams(-1, 1));
            root.addView(tabBar);
            getWindow().setNavigationBarColor(NAV);
        }
        styleTabs();
        return root;
    }

    /** Draws the selected tab. Subclasses (search, category, title) replace this whole method. */
    void build() {
        if (!uiAlive()) return;
        col.removeAllViews();
        firstCard = null;
        nextPage = null;
        stepCards = 0;
        focusFirst = false;
        col.removeCallbacks(heroTick);
        heroGeneration = -1;
        heroBox = null;
        heroImg = heroPending = null;
        heroAt = 0;
        heroFilms.clear();
        heroShows.clear();
        heroItems.clear();
        built++;
        cardW = App.tv ? 220 : 156;   // a site grid on another tab resizes the shared card width
        cardH = App.tv ? 92 : 62;
        styleTabs();
        switch (tab) {
            case 0: buildHome(); sourcesNotice(); break;
            case 1: buildContinueWatching(); break;
            case 2: catalogTab("movie", Cats.MOVIES, ""); break;
            case 3: catalogTab("series", Cats.TV, ""); break;
            case 4: sportsTab(); break;
            case 5: catalogTab("series", Cats.ANIME, Catalog.POPULAR_ANIME); break;
            case 6: iptvTab(); break;
            case 7: indexedCatalogTab(); break;
            case 8: buildAddonHub(); break;
            default: settingsTab();
        }
        View first = firstCard;
        // at once (a wait showed the focus on the rail for a moment), and again after layout in case it could not take it yet
        if (App.tv && first != null && !skipFocus) {
            final int expectedBuild = built, expectedTab = tab;
            if (!first.requestFocus()) col.post(() -> {
                if (uiActive() && expectedBuild == built && expectedTab == tab && first.isAttachedToWindow() && inside(first, col)) first.requestFocus();
            });
            col.setFocusable(false);   // it only held the focus while the page was empty (selectTab)
        }
    }

    /** StreamHub identity panel: a distinct blue-violet welcome area and a direct website action. */
    View homeIdentity() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(20), dp(18), dp(20), dp(18));
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
            new int[]{0xFF12345B, 0xFF38266E});
        bg.setCornerRadius(dp(20));
        panel.setBackground(bg);
        TextView brand = text("STREAMHUB", sp(25, 22), Color.WHITE, true);
        TextView tagline = text("Website streaming pilihan Anda, dalam satu aplikasi.",
            sp(13, 12), 0xFFDCE8FF, false);
        tagline.setPadding(0, dp(4), 0, dp(12));
        TextView add = text("+  TAMBAH WEBSITE", sp(13, 12), Color.WHITE, true);
        add.setGravity(Gravity.CENTER);
        add.setPadding(dp(16), dp(10), dp(16), dp(10));
        add.setBackground(rounded(ACCENT, dp(24)));
        add.setOnClickListener(v -> addSiteDialog());
        focusable(add, dp(24));
        panel.addView(brand);
        panel.addView(tagline);
        LinearLayout.LayoutParams actionLp = new LinearLayout.LayoutParams(-2, -2);
        actionLp.topMargin = dp(2);
        panel.addView(add, actionLp);
        TextView search = text("⌕  CARI FILM DI INTERNET", sp(13, 12), Color.WHITE, true);
        search.setGravity(Gravity.CENTER);
        search.setPadding(dp(16), dp(10), dp(16), dp(10));
        search.setBackground(rounded(PURPLE, dp(24)));
        search.setOnClickListener(v -> startActivity(new Intent(this, SearchWebActivity.class)));
        focusable(search, dp(24));
        LinearLayout.LayoutParams searchLp = new LinearLayout.LayoutParams(-2, -2);
        searchLp.topMargin = dp(8);
        panel.addView(search, searchLp);
        // The experimental Gemini probe is visible only in TEST_EXPORT/debug builds.
        if ((getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            TextView geminiProbe = text("UJI GEMINI GUEST MODE (EKSPERIMENTAL)", sp(12, 11), Color.WHITE, true);
            geminiProbe.setGravity(Gravity.CENTER);
            geminiProbe.setPadding(dp(14), dp(9), dp(14), dp(9));
            geminiProbe.setBackground(rounded(0xFF46536A, dp(20)));
            geminiProbe.setOnClickListener(v -> startActivity(new Intent(this, GeminiGuestProbeActivity.class)));
            focusable(geminiProbe, dp(20));
            LinearLayout.LayoutParams probeLp = new LinearLayout.LayoutParams(-2, -2);
            probeLp.topMargin = dp(8);
            panel.addView(geminiProbe, probeLp);
        }
        return panel;
    }

    /** Separate Stremio and Nuvio source engines; both hand playback to StreamHub Player. */
    void buildAddonHub() {
        col.addView(heading("STREAMING ADD-ONS"));
        col.addView(note("Pilih mesin sumber. Stremio dan Nuvio memiliki repository, pengaturan, serta daftar plugin masing-masing; keduanya tidak mencampur data."));
        TextView stremio = text("STREMIO  ·  ADD-ONS", sp(16, 14), Color.WHITE, true);
        stremio.setGravity(Gravity.CENTER);
        stremio.setPadding(dp(16), dp(18), dp(16), dp(18));
        stremio.setBackground(rounded(ACCENT, dp(14)));
        focusable(stremio, dp(14));
        stremio.setOnClickListener(v -> startActivity(new Intent(this, AddonActivity.class)));
        col.addView(stremio, new LinearLayout.LayoutParams(-1, -2));
        col.addView(note("Manifest Stremio · katalog · pencarian · metadata · stream provider. Contoh: Cinemeta + Torrentio."));
        TextView nuvio = text("NUVIO  ·  KATALOG & STREAMING", sp(16, 14), Color.WHITE, true);
        nuvio.setGravity(Gravity.CENTER);
        nuvio.setPadding(dp(16), dp(18), dp(16), dp(18));
        nuvio.setBackground(rounded(0xFF23834D, dp(14)));
        focusable(nuvio, dp(14));
        nuvio.setOnClickListener(v -> startActivity(new Intent(this, NuvioCatalogActivity.class)));
        LinearLayout.LayoutParams nuvioLp = new LinearLayout.LayoutParams(-1, -2);
        nuvioLp.topMargin = dp(10);
        col.addView(nuvio, nuvioLp);
        TextView manageNuvio = text("KELOLA NUVIO REPOSITORY & SCRAPER", sp(13, 12), TEXT, true);
        manageNuvio.setGravity(Gravity.CENTER);
        manageNuvio.setPadding(dp(12), dp(12), dp(12), dp(12));
        manageNuvio.setBackground(rounded(CARD, dp(12)));
        focusable(manageNuvio, dp(12));
        manageNuvio.setOnClickListener(v -> startActivity(new Intent(this, NuvioActivity.class)));
        col.addView(manageNuvio);
        col.addView(note("Katalog Nuvio terpisah dari StreamHub dan Stremio. Pilih film/serial, cari judul, buka detail, lalu jalankan scraper aktif ke StreamHub Player."));
        TextView cloudstream = text("CLOUDSTREAM · REPOSITORY PLUGINS", sp(16, 14), Color.WHITE, true);
        cloudstream.setGravity(Gravity.CENTER);
        cloudstream.setPadding(dp(16), dp(18), dp(16), dp(18));
        cloudstream.setBackground(rounded(0xFF6750A4, dp(14)));
        focusable(cloudstream, dp(14));
        cloudstream.setOnClickListener(v -> startActivity(new Intent(this, CloudStreamActivity.class)));
        LinearLayout.LayoutParams cloudstreamLp = new LinearLayout.LayoutParams(-1, -2);
        cloudstreamLp.topMargin = dp(10);
        col.addView(cloudstream, cloudstreamLp);
        col.addView(note("Repository CloudStream dan metadata .cs3 dikelola pada tab terpisah. Tahap awal membaca plugins.json; runtime provider akan dikembangkan tanpa mengubah Stremio, Nuvio, atau player."));
    }


    void buildHome() {
        col.addView(homeIdentity(), new LinearLayout.LayoutParams(-1, -2));
        if (!Update.available().isEmpty()) col.addView(updateLine(Update.available()));

        // Continue Watching now has its own navigation tab; Home stays focused on sites and discovery.
        // StreamHub starts with the websites the viewer chose, not a pre-filled catalog from another app.
        List<Sites.Site> sites = WebsiteManager.ordered(Sites.favorites());
        sites.removeIf(site -> !WebsiteManager.visible(site));
        col.addView(heading("WEBSITE SAYA  ·  " + sites.size()));
        if (sites.isEmpty()) {
            TextView empty = text("Belum ada website. Tekan Tambah Website untuk memasukkan alamat situs streaming pilihan Anda.",
                sp(14, 12), MUTED, false);
            empty.setPadding(0, dp(2), 0, dp(12));
            col.addView(empty);
        } else {
            // Search filters the local list immediately; cards are laid out in a responsive vertical grid.
            EditText search = new EditText(this);
            search.setSingleLine(true);
            search.setTextSize(sp(14, 12));
            search.setTextColor(TEXT);
            search.setHintTextColor(MUTED);
            search.setHint("Cari nama atau alamat website…");
            search.setCompoundDrawablePadding(dp(8));
            search.setPadding(dp(14), dp(8), dp(14), dp(8));
            search.setBackground(rounded(CARD, dp(12)));
            search.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_AUTO_CORRECT);
            LinearLayout.LayoutParams searchLp = new LinearLayout.LayoutParams(-1, dp(46));
            searchLp.bottomMargin = dp(10);
            col.addView(search, searchLp);

            final String[] selectedCategory = {"all"};
            HorizontalScrollView categoryScroll = new HorizontalScrollView(this);
            categoryScroll.setHorizontalScrollBarEnabled(false);
            LinearLayout categoryChips = new LinearLayout(this);
            categoryChips.setGravity(Gravity.CENTER_VERTICAL);
            categoryChips.setPadding(0, 0, 0, dp(8));
            categoryScroll.addView(categoryChips);
            LinearLayout websiteGrid = new LinearLayout(this);
            websiteGrid.setOrientation(LinearLayout.VERTICAL);
            websiteGrid.setClipChildren(false);
            int widthDp = winW() / Math.max(1, (int) getResources().getDisplayMetrics().density);
            final int columns = App.tv ? (widthDp >= 1100 ? 6 : 5) : (widthDp >= 600 ? 4 : (widthDp >= 360 ? 3 : 2));
            cardH = App.tv ? 88 : 66;
            final Grid grid = new Grid(websiteGrid, columns);
            cardW = grid.cell;
            java.util.LinkedHashMap<String, String> categoryLabels = new java.util.LinkedHashMap<>();
            categoryLabels.put("website", "Website"); categoryLabels.put("movie", "Film");
            categoryLabels.put("series", "Serial TV"); categoryLabels.put("drama", "Drama");
            categoryLabels.put("anime", "Anime"); categoryLabels.put("adult", "Adult");
            java.util.LinkedHashSet<String> availableCategories = new java.util.LinkedHashSet<>();
            for (Sites.Site site : sites) availableCategories.addAll(site.categories);
            if (availableCategories.isEmpty()) availableCategories.add("website");
            Runnable[] renderLater = new Runnable[1];
            TextView allChip = categoryChip("Semua", true);
            allChip.setTag("all");
            allChip.setOnClickListener(v -> { selectedCategory[0] = "all"; updateCategoryChips(categoryChips, categoryLabels, selectedCategory[0]); renderLater[0].run(); });
            categoryChips.addView(allChip);
            for (String category : categoryLabels.keySet()) {
                if (!availableCategories.contains(category)) continue;
                TextView chip = categoryChip(categoryLabels.get(category), false);
                chip.setTag(category);
                chip.setOnClickListener(v -> { selectedCategory[0] = category; updateCategoryChips(categoryChips, categoryLabels, selectedCategory[0]); renderLater[0].run(); });
                categoryChips.addView(chip);
            }
            col.addView(categoryScroll);
            col.addView(websiteGrid, new LinearLayout.LayoutParams(-1, -2));
            Runnable[] render = new Runnable[1];
            render[0] = () -> {
                websiteGrid.removeAllViews();
                grid.breakRow();
                String q = search.getText().toString().trim().toLowerCase(java.util.Locale.ROOT);
                int shown = 0;
                for (Sites.Site site : sites) {
                    String haystack = (site.name + " " + site.url).toLowerCase(java.util.Locale.ROOT);
                    if (!q.isEmpty() && !haystack.contains(q)) continue;
                    if (!"all".equals(selectedCategory[0]) && !site.categories.contains(selectedCategory[0])) continue;
                    grid.add(siteCard(site, false));
                    shown++;
                }
                grid.add(addCard());
                if (shown == 0) {
                    TextView none = text("Website tidak ditemukan.", sp(13, 12), MUTED, false);
                    none.setPadding(0, dp(8), 0, dp(12));
                    websiteGrid.addView(none);
                }
            };
            renderLater[0] = render[0];
            search.addTextChangedListener(new android.text.TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) { render[0].run(); }
                @Override public void afterTextChanged(android.text.Editable s) { }
            });
            render[0].run();
        }

        List<Catalog.Title> mine = Catalog.mine();
        if (!mine.isEmpty()) {
            col.addView(heading(App.t(R.string.home_my_list)));
            posterRow(row(), App.t(R.string.home_my_list), mine);
        }
    }

    TextView categoryChip(String label, boolean active) {
        TextView chip = text(label, sp(12, 11), active ? Color.WHITE : MUTED, true);
        chip.setGravity(Gravity.CENTER); chip.setPadding(dp(13), dp(8), dp(13), dp(8));
        chip.setBackground(rounded(active ? ACCENT : CARD, dp(20)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2); lp.setMargins(0, 0, dp(7), 0); chip.setLayoutParams(lp);
        return chip;
    }

    void updateCategoryChips(LinearLayout row, Map<String, String> labels, String selected) {
        for (int i = 0; i < row.getChildCount(); i++) {
            View v = row.getChildAt(i);
            String key = v.getTag() instanceof String ? (String) v.getTag() : "all";
            boolean active = key.equals(selected);
            if (v instanceof TextView) {
                TextView t = (TextView) v; t.setTextColor(active ? Color.WHITE : MUTED);
                t.setBackground(rounded(active ? ACCENT : CARD, dp(20)));
            }
        }
    }

    /** Dedicated Continue Watching screen, reachable from the phone bottom bar and Android TV rail. */
    void buildContinueWatching() {
        col.addView(heading(App.t(R.string.home_continue_watching)));
        List<History.Entry> history = new ArrayList<>();
        for (History.Entry entry : History.list()) if (!entry.done) history.add(entry);
        if (history.isEmpty()) {
            TextView empty = text("Belum ada film atau episode yang dilanjutkan. Putar video dan StreamHub akan menyimpan posisi terakhirnya di sini.",
                sp(15, 13), MUTED, false);
            empty.setPadding(dp(4), dp(12), dp(4), dp(12));
            col.addView(empty);
            return;
        }
        // row() creates and attaches its HorizontalScrollView to col itself.
        // Add the history cards to the returned inner row; do not attach that row a second time.
        LinearLayout continueRow = row();
        for (History.Entry e : history) continueRow.addView(historyCard(e));
    }

    void lowerHome(String movies, String shows, String anime) {
        // Each kind: what just came out, then what everyone watches (anime: Kitsu's trending)
        String fresh = App.t(R.string.home_new), popular = App.t(R.string.home_popular);
        platformRow("movie");
        brandRow(App.t(R.string.home_studios), "studios", null);
        titleRow(movies, fresh, "movie", "genre=" + Catalog.NEW, 1);
        titleRow(movies, popular, "movie", "", 1);
        titleRow(shows, fresh, "series", "genre=" + Catalog.NEW, 2);
        titleRow(shows, popular, "series", "", 2);
        String kids = App.t(R.string.home_kids);   // the brands children know, then family titles (More opens the tab on its Family chip)
        brandRow(kids, null, KIDS);
        titleRow(kids, movies, "movie", "genre=Family", 1);
        titleRow(kids, shows, "series", "genre=Family", 2);
        titleRow(anime, fresh, "series", Catalog.NEW_ANIME, 4);
        titleRow(anime, popular, "series", Catalog.TRENDING_ANIME, 4);

        sourcesNote(Sources.SITES);
        List<Sites.Site> more = Sites.load().get(Cats.MORE);
        if (more != null) {
            col.addView(heading(App.t(R.string.home_more)));
            siteRow(Cats.MORE, more);
        }

        Map<String, List<Sites.Site>> langs = Sites.languages();
        if (!langs.isEmpty()) {
            col.addView(heading(App.t(R.string.home_other_languages)));
            LinearLayout row = row();
            for (Map.Entry<String, List<Sites.Site>> l : langs.entrySet()) row.addView(languageCard(l.getKey(), l.getValue().size()));
        }
    }

    FrameLayout heroBox;

    // ---- Home's opening picture: the top 5 films and series, one after the other every 20 seconds ----

    static final long HERO_MS = 20000;
    final List<Catalog.Title> heroFilms = new ArrayList<>(), heroShows = new ArrayList<>(), heroItems = new ArrayList<>();
    int heroAt, heroPicW;
    ImageView heroImg, heroPending;
    LinearLayout heroInfo, heroDots;
    TextView heroName, heroLine, heroAbout;
    ImageView heroPlay;
    int heroGeneration = -1;
    final Runnable heroTick = new Runnable() {
        @Override public void run() {
            if (!uiActive() || heroGeneration != built || tab != 0 || heroBox == null || !heroBox.isAttachedToWindow()) {
                heroGeneration = -1;
                return;
            }
            if (heroItems.size() > 1 && heroBox.getVisibility() == View.VISIBLE) showHero((heroAt + 1) % heroItems.size());
            col.postDelayed(this, HERO_MS);
        }
    };

    /** The picture's titles are the world's most popular films and series (not the viewer's country's): from disk at once, else when the catalog answers. */
    void loadHero() {
        final int id = built;
        for (String type : new String[]{"movie", "series"}) {
            boolean film = type.equals("movie");
            List<Catalog.Title> hit = Catalog.cached(type, "");
            if (hit != null && !hit.isEmpty()) { addHero(hit, film); continue; }
            App.io.execute(() -> {
                List<Catalog.Title> list = Catalog.list(type, "");
                runOnUiThread(() -> { if (uiAlive() && id == built && list != null) addHero(list, film); });
            });
        }
    }

    /**
     * The top films and the top series feed the picture, taken in turns, five in all. It opens on the first one
     * as soon as that has a picture; the rest join the rotation as their rows arrive. Shown once its picture is here.
     */
    void addHero(List<Catalog.Title> list, boolean film) {
        if (!uiActive() || tab != 0 || heroBox == null) return;
        List<Catalog.Title> into = film ? heroFilms : heroShows;
        for (Catalog.Title t : list) {
            if (into.size() >= 5) break;
            if (!Catalog.backdrop(t).isEmpty() && !into.contains(t)) into.add(t);
        }
        heroItems.clear();
        for (int i = 0; heroItems.size() < 5 && (i < heroFilms.size() || i < heroShows.size()); i++) {
            if (i < heroFilms.size() && heroItems.size() < 5) heroItems.add(heroFilms.get(i));
            if (i < heroShows.size() && heroItems.size() < 5) heroItems.add(heroShows.get(i));
        }
        if (heroItems.isEmpty()) return;
        if (heroBox.getChildCount() == 0) {
            buildHero();
            showHero(0);
            col.removeCallbacks(heroTick);
            heroGeneration = built;
            col.postDelayed(heroTick, HERO_MS);
        } else {
            drawDots();
        }
    }

    /** The frame of the picture: band, fades, the words, the play button and the dots. What is in them is showHero's. */
    void buildHero() {
        FrameLayout box = heroBox;
        int heroH = u(205, 200);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, heroH);
        lp.setMargins(-side, -col.getPaddingTop(), -side, 0);   // edge to edge, up to the bar
        box.setLayoutParams(lp);
        // A wide screen is much wider than the picture (16:9): filling the band cropped most of it away. There the picture keeps its own
        // shape on the right, the words sit on the page's colour on the left and the picture's left edge melts into it.
        boolean wide = getResources().getDisplayMetrics().widthPixels > heroH * 2.4f;
        heroPicW = wide ? heroH * 16 / 9 : -1;
        int clear = BG & 0xFFFFFF;
        View fade = new View(this);
        fade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{clear | 0x66000000, clear | 0x33000000, BG}));
        box.addView(fade, new FrameLayout.LayoutParams(-1, -1));   // the pictures go under this, as they come
        if (wide || App.tv) {   // the words sit on a darker left side (wide: over the picture's faded edge)
            View left = new View(this);
            left.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, wide ? new int[]{BG, clear | 0x59000000, clear} : new int[]{clear | 0xD9000000, clear | 0x59000000, clear}));
            box.addView(left, wide ? new FrameLayout.LayoutParams(heroPicW, -1, Gravity.END) : new FrameLayout.LayoutParams(-1, -1));
        }
        heroInfo = new LinearLayout(this);
        heroInfo.setOrientation(LinearLayout.VERTICAL);
        heroInfo.setPadding(side, 0, side, u(10, 8));
        heroInfo.setClipToPadding(false);   // the play button grows and draws its ring when focused: not cut off at the padding or the edge
        heroInfo.setClipChildren(false);
        box.setClipChildren(false);
        heroName = text("", sp(30, 24), Color.WHITE, true);
        heroName.setMaxLines(2);
        heroName.setEllipsize(TextUtils.TruncateAt.END);
        heroName.setShadowLayer(dp(6), 0, dp(1), 0x99000000);
        heroInfo.addView(heroName);
        heroLine = text("", sp(14, 12), 0xFFDAD5E3, false);
        heroLine.setSingleLine();
        heroLine.setEllipsize(TextUtils.TruncateAt.END);
        heroLine.setPadding(0, dp(4), 0, 0);
        heroInfo.addView(heroLine);
        if (App.tv) {
            heroAbout = text("", 14, 0xFFDAD5E3, false);
            heroAbout.setMaxLines(2);
            heroAbout.setEllipsize(TextUtils.TruncateAt.END);
            heroAbout.setMaxWidth(dp(520));
            heroAbout.setPadding(0, dp(6), 0, 0);
            heroInfo.addView(heroAbout, new LinearLayout.LayoutParams(-2, -2));
        }
        heroPlay = new ImageView(this);
        heroPlay.setImageResource(R.drawable.ic_pb_play);
        heroPlay.setColorFilter(Color.WHITE);
        int pad = u(11, 10);
        heroPlay.setPadding(pad, pad, pad, pad);
        heroPlay.setBackground(rounded(ACCENT, dp(24)));
        focusable(heroPlay, dp(24));
        heroPlay.setOnClickListener(v -> openTitle(heroItems.get(heroAt)));
        LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(u(46, 42), u(46, 42));
        pl.topMargin = u(12, 10);
        heroInfo.addView(heroPlay, pl);
        box.addView(heroInfo, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        box.setOnClickListener(v -> openTitle(heroItems.get(heroAt)));
        heroDots = new LinearLayout(this);   // which of the five this is
        heroDots.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout.LayoutParams dl = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
        dl.setMargins(0, 0, side, u(14, 12));
        box.addView(heroDots, dl);
    }

    void drawDots() {
        if (heroDots == null) return;
        heroDots.removeAllViews();
        if (heroItems.size() < 2) return;
        for (int i = 0; i < heroItems.size(); i++) {
            View d = new View(this);
            d.setBackground(rounded(i == heroAt ? ACCENT : 0x66FFFFFF, dp(3)));
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(dp(i == heroAt ? 16 : 6), dp(6));
            p.leftMargin = dp(5);
            heroDots.addView(d, p);
        }
    }

    /** The picture and words of heroItems[i]: the new picture fades in over the old one once it is here, and the words change with it. */
    void showHero(int i) {
        if (!uiActive() || tab != 0 || heroBox == null || !heroBox.isAttachedToWindow() || i < 0 || i >= heroItems.size()) return;
        final int expectedBuild = built;
        Catalog.Title t = heroItems.get(i);
        String art = Catalog.backdrop(t);
        if (art.isEmpty()) return;
        FrameLayout box = heroBox;
        ImageView old = heroImg, next = new ImageView(this);
        next.setScaleType(ImageView.ScaleType.CENTER_CROP);
        next.setCropToPadding(true);   // the box lets its children draw past it (the play button's ring): the cropped picture must not, or it covers the row below
        if (heroPending != null) box.removeView(heroPending);   // a picture that never came: it is not waited for any more
        if (old != null) next.setAlpha(0f);
        heroPending = next;
        box.addView(next, old == null ? 0 : box.indexOfChild(old) + 1, new FrameLayout.LayoutParams(heroPicW, -1, Gravity.END));
        // shown once the picture is here (from memory at once): an empty band would only push the page down
        View arrived = new View(this) {
            @Override public void setVisibility(int v) {
                if (!uiActive() || expectedBuild != built || tab != 0 || heroBox != box || !box.isAttachedToWindow() || heroPending != next) return;
                heroPending = null;
                box.setVisibility(View.VISIBLE);
                heroImg = next;
                heroAt = i;
                if (old == null) { words(t); return; }
                next.animate().alpha(1f).setDuration(600).withEndAction(() -> {
                    if (uiActive() && expectedBuild == built && heroBox == box && box.isAttachedToWindow()) box.removeView(old);
                }).start();
                heroInfo.animate().alpha(0f).setDuration(220).withEndAction(() -> {
                    if (!uiActive() || expectedBuild != built || heroBox != box || !box.isAttachedToWindow()) return;
                    words(t);
                    heroInfo.animate().alpha(1f).setDuration(380).start();
                }).start();
            }
        };
        // loaded at once, not when "near the screen": the box is hidden until this very picture is here
        String key = art + "@1280";
        next.setTag(key);
        Bitmap hit = images.get(key);
        if (hit != null) show(next, hit, arrived); else startLoad(next, art, arrived, 1280, key, "");
    }

    /** The words of one title in the picture's frame. */
    void words(Catalog.Title t) {
        heroName.setText(t.name);
        List<String> meta = new ArrayList<>();
        if (!t.year.isEmpty()) meta.add(t.year);
        if (!t.rating.isEmpty()) meta.add("\u2605 " + t.rating);
        if (!t.genres.isEmpty()) meta.add(t.genres);
        heroLine.setText(TextUtils.join("    ", meta));
        if (heroAbout != null) {
            heroAbout.setText(t.overview);
            heroAbout.setVisibility(t.overview.isEmpty() ? View.GONE : View.VISIBLE);
        }
        heroPlay.setContentDescription(t.name);
        drawDots();
    }

    void openTitle(Catalog.Title t) {
        startActivity(new Intent(this, TitleActivity.class).putExtra("id", t.id).putExtra("type", t.type).putExtra("name", t.name).putExtra("year", t.year)
            .putExtra("poster", t.poster).putExtra("anime", t.anime).putExtra("tmdb", t.tmdb));
    }

    /** One row of site cards. Picks come first; a long category shows its first batch and an "All" card for the rest. */
    void siteRow(String category, List<Sites.Site> sites) {
        LinearLayout row = row();
        boolean more = sites.size() > Sites.ROW_MAX + 2;
        for (Sites.Site s : more ? sites.subList(0, Sites.ROW_MAX) : sites) row.addView(siteCard(s, true));
        if (more) row.addView(allCard(category, sites.size()));
    }

    void confirmClearFavorites(int n) {
        confirm(App.t(R.string.home_clear_favorites_title), App.t(n == 1 ? R.string.home_clear_favorites_msg_one : R.string.home_clear_favorites_msg_many, n),
            App.t(R.string.home_clear_all), () -> { if (!uiAlive()) return; Sites.clearFavorites(); build(); toast(App.t(R.string.home_favorites_cleared)); });
    }

    // ---- voice input: the device's own speech recognizer (Google TV voice on a TV, the Google app on a phone) ----

    static final int REQ_VOICE = 77;
    java.util.function.Consumer<String> voiceDone;

    void listen(java.util.function.Consumer<String> then) {
        Intent i = new Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, App.t(R.string.home_voice_prompt))
            .putExtra(android.speech.RecognizerIntent.EXTRA_MAX_RESULTS, 1);
        voiceDone = then;
        try {
            startActivityForResult(i, REQ_VOICE);
        } catch (android.content.ActivityNotFoundException e) {
            voiceDone = null;
            toast(App.t(R.string.home_no_voice));
        }
    }

    static final int REQ_ANILIST = 78, REQ_MAL = 79;

    /** AniList / MyAnimeList: their own sign-in page in a small browser; what it ends on comes back to onActivityResult. */
    void signIn(String url, String redirect, int req) {
        startActivityForResult(new Intent(this, AuthActivity.class).putExtra("url", url).putExtra("redirect", redirect), req);
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_ANILIST || req == REQ_MAL) {
            android.net.Uri back = res == RESULT_OK && data != null ? data.getData() : null;
            if (back == null) return;   // closed with Back
            App.io.execute(() -> {
                boolean ok = req == REQ_ANILIST ? AniList.accept(back) : Mal.accept(back);
                runOnUiThread(() -> {
                    if (!uiAlive()) return;
                    toast(App.t(ok ? (req == REQ_ANILIST ? R.string.anilist_connected : R.string.mal_connected) : R.string.tracker_signin_failed));
                    if (ok) rebuild();
                });
            });
            return;
        }
        if (req != REQ_VOICE) return;
        java.util.function.Consumer<String> done = voiceDone;
        voiceDone = null;   // one result (or cancellation) consumes the callback
        if (res != RESULT_OK || data == null || done == null) return;
        java.util.ArrayList<String> said = data.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS);
        if (said != null && !said.isEmpty()) done.accept(said.get(0));
    }

    /** A mic-only chip next to Search. */
    TextView voiceChip(View.OnClickListener click) {
        TextView t = chip(click);
        iconize(t, R.drawable.ic_mic, TEXT);
        t.setCompoundDrawablePadding(0);
        t.setContentDescription(App.t(R.string.home_voice_search));
        return t;
    }

    void confirm(String title, String message, String yes, Runnable then) {
        final int requestTab = tab, requestBuild = built;
        Subs.ask(this, title, new int[]{R.drawable.ic_info}, new String[]{message}, R.drawable.ic_p_check, yes, () -> {
            if (!requestUiAlive(requestTab, requestBuild)) return;
            then.run();
        });
    }

    /** The words without the symbol some translations put in front of them ("▶  Watch on X", "+  My list"): the icon says it. */
    static String bare(String s) {
        return s.replaceFirst("^[\\u25B6\\u2713+]\\s*", "");
    }

    /** An icon before a chip's text, in the text's colour. */
    void icon(TextView t, int icon) {
        android.graphics.drawable.Drawable d = getDrawable(icon).mutate();
        d.setTint(t.getCurrentTextColor());
        d.setBounds(0, 0, dp(18), dp(18));
        t.setCompoundDrawablesRelative(d, null, null, null);
        t.setCompoundDrawablePadding(dp(8));
        t.setGravity(Gravity.CENTER_VERTICAL);
    }

    // ---- tabs ----

    static final int[] TABS = {R.string.home_tab_home, R.string.home_continue_watching, R.string.home_tab_movies, R.string.home_tab_tv, R.string.home_tab_sports, R.string.home_tab_anime,
        R.string.home_tab_iptv, R.string.home_tab_iptv, R.string.home_tab_iptv};
    static final int SETTINGS = 9;
    final List<TextView> tabViews = new ArrayList<>();
    static final int[] TAB_ICONS = {R.drawable.ic_home, R.drawable.ic_pb_play, R.drawable.ic_movie, R.drawable.ic_tv, R.drawable.ic_trophy, R.drawable.ic_sparkle, R.drawable.ic_live, R.drawable.ic_movie, R.drawable.ic_sparkle};
    static int tab;
    static final Map<Integer, String> genres = new HashMap<>();
    static String focusGenre;
    LinearLayout tabBar;
    ImageView gear;
    int built;
    boolean skipFocus;
    final java.util.Set<android.os.Handler> pollingHandlers = new java.util.HashSet<>();

    /** Search, category and title screens are pages on top of the tabs and have no tab bar. */
    boolean tabs() { return true; }

    /** Posters say Movie, TV Series or Anime (Search, where the kinds are mixed). */
    boolean kindBadges() { return false; }

    LinearLayout tabBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER);
        if (App.tv) bar.setOrientation(LinearLayout.VERTICAL);
        else bar.setBackgroundColor(NAV);
        for (int i = 0; i < SETTINGS; i++) {   // Settings is the gear (top bar on a phone, foot of the rail on a TV)
            final int n = i;
            TextView t = text(i == 7 ? "Katalog" : i == 8 ? "Add-ons" : App.t(TABS[i]), 11, MUTED, true);
            t.setContentDescription(t.getText());
            tabViews.add(t);
            t.setGravity(Gravity.CENTER);
            t.setSingleLine(true);
            t.setPadding(0, dp(App.tv ? 6 : 8), 0, dp(App.tv ? 5 : 7));
            LinearLayout.LayoutParams lp = App.tv ? new LinearLayout.LayoutParams(-1, -2) : new LinearLayout.LayoutParams(0, -2, 1);
            if (App.tv) lp.setMargins(0, dp(1), 0, dp(1));
            t.setLayoutParams(lp);
            // One line: a long name ("Configuración") gets a smaller font instead of wrapping
            t.addOnLayoutChangeListener((v, l, top, r, b, ol, ot, or, ob) -> {
                float room = r - l - dp(App.tv ? 6 : 14);   // clear of the neighbours and of a rounded screen corner
                if (room > 0 && t.getPaint().measureText(t.getText().toString()) > room && t.getTextSize() > dp(8))
                    t.post(() -> { if (uiActive() && t.isAttachedToWindow() && tabViews.contains(t)) t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, t.getTextSize() * room / t.getPaint().measureText(t.getText().toString())); });
            });
            t.setBackground(rounded(0, dp(12)));
            focusable(t, dp(12));
            if (App.tv) t.setForeground(null);   // the focus ring is in the background (styleTabs): the shared one does not draw on these
            t.setOnClickListener(v -> selectTab(n));
            bar.addView(t);
        }
        return bar;
    }

    static final int RAIL = 72;   // dp

    /** The app's name, written like the project banner: Stream in white, Hub in the accent blue. */
    TextView brand(float size) {
        TextView name = text("", size, TEXT, true);
        android.text.SpannableString s = new android.text.SpannableString("StreamHub");
        s.setSpan(new android.text.style.ForegroundColorSpan(ACCENT), 6, 9, 0);
        name.setText(s);
        name.setSingleLine();
        return name;
    }

    /** TV: logo, Search, the tabs, and at the foot WARP's state and Settings, down the left edge of every tab. */
    View rail() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.VERTICAL);
        r.setGravity(Gravity.CENTER_HORIZONTAL);
        r.setPadding(dp(7), dp(14), dp(7), dp(10));
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.ic_logo);
        LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(dp(30), dp(30));
        r.addView(logo, ll);
        TextView name = brand(10);
        name.setGravity(Gravity.CENTER);
        name.setPadding(0, dp(2), 0, dp(8));
        r.addView(name);
        ImageView search = iconButton(R.drawable.ic_search, App.t(R.string.home_search), v -> startActivity(new Intent(this, SearchActivity.class)));
        search.setColorFilter(TEXT);
        search.setBackground(rounded(CARD, dp(22)));
        ((LinearLayout.LayoutParams) search.getLayoutParams()).setMargins(0, 0, 0, dp(6));
        r.addView(search);
        r.addView(tabBar, new LinearLayout.LayoutParams(-1, -2));
        r.addView(new View(this), new LinearLayout.LayoutParams(1, 0, 1));
        warpChip = chip(v -> toggleWarp());
        warpChip.setLayoutParams(new LinearLayout.LayoutParams(-2, -2));
        r.addView(warpChip);
        updateChips();
        gear = iconButton(R.drawable.ic_settings, App.t(R.string.home_tab_settings), v -> selectTab(SETTINGS));
        ((LinearLayout.LayoutParams) gear.getLayoutParams()).setMargins(0, dp(6), 0, 0);
        r.addView(gear);
        ScrollView fit = new ScrollView(this);   // a short screen or big fonts: the rail scrolls instead of losing its foot
        fit.setFillViewport(true);
        fit.setVerticalScrollBarEnabled(false);
        fit.setBackgroundColor(NAV);
        fit.addView(r);
        railView = fit;
        return fit;
    }

    /** On at once; off only after a yes (one stray press on the shield would show sites the real address). */
    void toggleWarp() {
        if (!uiAlive()) return;
        if (Warp.state != Warp.State.ON && Warp.state != Warp.State.CONNECTING) {
            App.prefs.edit().putBoolean("warp", true).apply();
            Warp.start();
        } else confirm(App.t(R.string.home_warp_off_title), App.t(R.string.home_warp_off_msg), App.t(R.string.home_turn_off), () -> {
            if (!uiAlive()) return;
            App.prefs.edit().putBoolean("warp", false).apply();
            Warp.stop();
        });
    }

    /** Every site's cookies (so logins), saved data and cached pages. */
    void clearWebData() {
        if (!uiAlive()) return;
        android.webkit.CookieManager.getInstance().removeAllCookies(null);
        android.webkit.WebStorage.getInstance().deleteAllData();
        android.webkit.WebView w = new android.webkit.WebView(getApplicationContext());   // the cache is cleared through any WebView
        w.clearCache(true);
        w.destroy();
        toast(App.t(R.string.home_web_cleared));
    }

    /** The open tab is bright; the others stay quiet. */
    void styleTabs() {
        if (tabBar == null) return;
        if (gear != null) {
            gear.setColorFilter(tab == SETTINGS ? TEXT : MUTED);
            gear.setBackground(rounded(tab == SETTINGS ? CARD_HI : CARD, dp(22)));
        }
        for (int i = 0; i < tabViews.size(); i++) {
            TextView t = tabViews.get(i);
            boolean on = i == tab;
            t.setTextColor(on ? TEXT : MUTED);
            android.graphics.drawable.Drawable d = getDrawable(TAB_ICONS[i]).mutate();
            d.setBounds(0, 0, dp(22), dp(22));
            d.setTint(on ? TEXT : MUTED);
            t.setCompoundDrawablesRelative(null, d, null, null);
            t.setCompoundDrawablePadding(dp(3));
            if (App.tv) {
                GradientDrawable idle = rounded(on ? CARD_HI : 0, dp(12)), focused = rounded(CARD_HI, dp(12));
                focused.setStroke(dp(2), Color.WHITE);
                StateListDrawable bg = new StateListDrawable();
                bg.addState(new int[]{android.R.attr.state_focused}, focused);
                bg.addState(new int[0], idle);
                t.setBackground(bg);
            }
        }
    }

    void selectTab(int n) {
        if (!tabs()) {   // from a page on top of the tabs: Home, on that tab
            tab = n;
            goHome(this);
            return;
        }
        if (n == tab) {   // the tab that is showing, pressed again: back to its top
            page.smoothScrollTo(0, 0);
            if (App.tv && firstCard != null) firstCard.requestFocus();
            return;
        }
        // Where this tab is left: coming back to it later returns there, not to its top
        focusKey = null;
        focusPath = null;
        if (App.tv && lastCard != null && inside(lastCard, col)) rememberPlace(lastCard);
        places.put(tab, new Object[]{focusKey, focusPath, page.getScrollY()});
        focusKey = null;
        focusPath = null;
        lastCard = null;
        tab = n;
        // The pressed tab lights up and the old page goes at once; the new page is drawn on the next frame
        styleTabs();
        col.removeAllViews();
        page.scrollTo(0, 0);
        if (App.tv) {   // the focus leaves the rail at this press: the page holds it, unseen, until its first card is there
            col.setFocusable(true);
            col.setDefaultFocusHighlightEnabled(false);
            col.requestFocus();
        }
        final int requestBuild = built;
        col.post(() -> {
            if (!uiActive() || built != requestBuild || tab != n) return;
            col.setAlpha(0f);   // the new page fades in and rises a little
            col.setTranslationY(dp(14));
            Object[] place = places.remove(n);
            boolean card = place != null && App.tv && (place[0] != null || place[1] != null);
            if (card) { focusKey = (String) place[0]; focusPath = (int[]) place[1]; savedScroll = (Integer) place[2]; }
            skipFocus = card;
            build();   // on a TV the remote lands on the tab's first card (build does it), or on the card it left this tab from
            skipFocus = false;
            if (card) restoreFocus(15);
            else if (place != null && (Integer) place[2] > 0) restoreScroll((Integer) place[2]);
            col.animate().alpha(1f).translationY(0).setDuration(220).start();
        });
    }

    @Override public void onBackPressed() {
        if (tabs() && tab != 0) selectTab(0);
        else super.onBackPressed();
    }

    /** Poster width in dp for a row of posters. */
    int posterW() { return App.tv ? 150 : 124; }

    /** Posters across the screen in a grid of titles. */
    int posterCols() { return App.tv ? 6 : 3; }

    View note(String s) {
        TextView t = text(s, sp(15, 13), MUTED, false);
        t.setPadding(dp(4), dp(10), dp(4), dp(10));
        return t;
    }

    /** A poster-sized tile with a spinner and "Loading...": it sits where the next titles will go. Not focusable, so the remote walks past it. */
    View loadingTile(Grid grid) {
        LinearLayout tile = new LinearLayout(this);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setGravity(Gravity.CENTER);
        tile.setBackground(rounded(CARD, dp(10)));
        tile.setLayoutParams(cardParams(grid.cell, grid.cell * 3 / 2));
        tile.addView(new Spinner(this), new LinearLayout.LayoutParams(dp(36), dp(36)));
        TextView label = text(App.t(R.string.home_loading), sp(14, 12), MUTED, false);
        label.setPadding(0, dp(10), 0, 0);
        label.setGravity(Gravity.CENTER);
        tile.addView(label);
        return tile;
    }

    /** A phone's top bar on every tab: the logo, Search filling the middle, voice, WARP's state and Settings. Nothing in it can grow past the screen. */
    View topBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(BG);
        bar.setPadding(dp(10), 0, dp(4), dp(8));   // the status bar above already leaves room; below, a gap before the page starts
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.ic_logo);
        LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(dp(28), dp(28));
        ll.rightMargin = dp(6);
        bar.addView(logo, ll);
        TextView name = brand(17);
        name.setPadding(0, 0, dp(10), 0);
        bar.addView(name);
        // One search for everything, from every tab: movies, series, IPTV channels and sites
        TextView search = chip(v -> startActivity(new Intent(this, SearchActivity.class)));
        search.setText(App.t(R.string.home_search));
        search.setSingleLine(true);
        search.setEllipsize(TextUtils.TruncateAt.END);
        iconize(search, R.drawable.ic_search, MUTED);
        LinearLayout.LayoutParams sl = (LinearLayout.LayoutParams) search.getLayoutParams();
        sl.width = 0;
        sl.weight = 1;   // whatever the icons leave
        bar.addView(search);
        bar.addView(voiceChip(v -> startActivity(new Intent(this, SearchActivity.class).putExtra("voice", true))));
        warpChip = chip(v -> toggleWarp());
        bar.addView(warpChip);
        updateChips();
        gear = iconButton(R.drawable.ic_settings, App.t(R.string.home_tab_settings), v -> selectTab(SETTINGS));
        ((LinearLayout.LayoutParams) gear.getLayoutParams()).setMargins(0, 0, dp(6), 0);
        bar.addView(gear);
        for (int i = 0; i < bar.getChildCount(); i++) {   // chips keep 2 dp above and below here, not their usual 4
            LinearLayout.LayoutParams p = (LinearLayout.LayoutParams) bar.getChildAt(i).getLayoutParams();
            p.topMargin = p.bottomMargin = dp(2);
        }
        return bar;
    }

    /** A poster row that draws at once from disk if it can, else fills in when the catalog answers. */
    void titleRow(String head, String sub, String type, String extra, int moreTab) {
        View h = heading(head, sub);
        col.addView(h);
        LinearLayout row = row();
        final int id = built;
        boolean local = extra.startsWith("local=") || extra.startsWith("rank=");   // a bonus row: gone when its source is down, no error line
        List<Catalog.Title> hit = Catalog.cached(type, extra);
        if (hit != null && !(local && hit.isEmpty())) { fillPosters(row, hit, extra, moreTab); return; }
        skeleton(row, posterW());
        App.io.execute(() -> {
            List<Catalog.Title> list = Catalog.list(type, extra);
            runOnUiThread(() -> {
                if (!uiAlive() || id != built) return;
                row.removeAllViews();
                if (list != null && !list.isEmpty()) fillPosters(row, list, extra, moreTab);
                else if (local) {
                    col.removeView(h);
                    View wrapper = row.getParent() instanceof View ? (View) row.getParent() : null;
                    if (wrapper != null && wrapper.getParent() instanceof android.view.ViewGroup)
                        ((android.view.ViewGroup) wrapper.getParent()).removeView(wrapper);
                    else if (wrapper instanceof android.view.ViewGroup)
                        ((android.view.ViewGroup) wrapper).removeView(row);
                }
                else row.addView(note(App.t(R.string.home_catalog_offline)));
            });
        });
    }

    /** The streaming services of the viewer's country as tiles: each opens what is popular on it (movies or series first, by `kind`) and its brands. */
    void platformRow(String kind) {
        col.addView(heading(App.t(R.string.home_platforms)));
        LinearLayout row = row();
        for (String[] s : Catalog.services(App.region()))
            row.addView(platformTile(s[1], s[2], v -> startActivity(new Intent(this, PlatformActivity.class).putExtra("platform", s[0]).putExtra("kind", kind))));
    }

    /** The Kids tiles: {list, brand} in the brand file. */
    static final String[][] KIDS = {{"dnp", "disney"}, {"dnp", "pixar"}, {"studios", "dreamworks"}, {"studios", "illumination"}, {"kids", "nickelodeon"}, {"kids", "cartoonnetwork"}};

    /**
     * A heading and a row of brand tiles: every brand of one of the brand file's lists, or the picked ones. The file arrives a moment
     * later (kept for 6 hours), so the row keeps its room; without any brand the heading and the row go.
     */
    void brandRow(String name, String list, String[][] only) {
        View h = heading(name);
        col.addView(h);
        LinearLayout row = row();
        row.setMinimumHeight(dp(App.tv ? 64 : 54));
        final int id = built;
        App.io.execute(() -> {
            List<String[]> tiles = new ArrayList<>();   // {list, brand, name, color}
            if (only == null) for (Catalog.Brand b : Catalog.brands(list)) tiles.add(new String[]{list, b.id, b.name, b.color});
            else for (String[] o : only) for (Catalog.Brand b : Catalog.brands(o[0])) if (b.id.equals(o[1])) tiles.add(new String[]{o[0], b.id, b.name, b.color});
            runOnUiThread(() -> {
                if (!uiAlive() || id != built) return;
                if (tiles.isEmpty()) {
                    col.removeView(h);
                    View wrapper = row.getParent() instanceof View ? (View) row.getParent() : null;
                    if (wrapper != null && wrapper.getParent() instanceof android.view.ViewGroup)
                        ((android.view.ViewGroup) wrapper.getParent()).removeView(wrapper);
                    else if (wrapper instanceof android.view.ViewGroup)
                        ((android.view.ViewGroup) wrapper).removeView(row);
                    return;
                }
                for (String[] t : tiles)
                    row.addView(platformTile(t[2], t[3], v -> startActivity(new Intent(this, PlatformActivity.class).putExtra("platform", t[0]).putExtra("brand", t[1]))));
            });
        });
    }

    /** A service or brand: its name in its own color (no logos: they are trademarks). */
    View platformTile(String name, String color, View.OnClickListener click) {
        int c = TEXT;
        try { c = Color.parseColor(color); } catch (RuntimeException ignored) { }
        TextView t = text(name, sp(17, 15), c, true);
        t.setGravity(Gravity.CENTER);
        t.setMaxLines(1);   // not setSingleLine(): it scrolls the text inside the view, and the focus ring is drawn scrolled away with it
        LinearLayout.LayoutParams lp = cardParams(App.tv ? 160 : 124, App.tv ? 64 : 54);
        lp.width = -2;   // as wide as its name ("National Geographic"), never narrower than the others
        t.setMinWidth(dp(App.tv ? 160 : 124));
        t.setPadding(dp(18), 0, dp(18), 0);
        t.setLayoutParams(lp);
        t.setBackground(rounded(CARD, dp(14)));
        t.setTag("platform:" + name);
        focusable(t, dp(14));
        t.setOnClickListener(click);
        return t;
    }

    /** Quiet blocks where a row's posters will be, so the page does not jump when they arrive. */
    void skeleton(LinearLayout row, int w) {
        for (int i = 0; i < 8; i++) {
            View v = new View(this);
            LinearLayout.LayoutParams lp = cardParams(w, w * 3 / 2);
            lp.bottomMargin = u(40, 36);   // the caption's room
            v.setLayoutParams(lp);
            v.setBackground(rounded(CARD, dp(10)));
            row.addView(v);
        }
    }

    /** `extra` "genre=X": More opens the tab on that genre chip. moreTab -1: no More (the row is on that tab already). */
    void fillPosters(LinearLayout row, List<Catalog.Title> list, String extra, int moreTab) {
        if (extra.startsWith("rank=")) {   // a language's New or Popular: 15 and a More that opens all of it as a grid
            String[] r = extra.substring(5).split(":", 2);
            posterRow(row, App.t(r[0].equals("new") ? R.string.home_new : R.string.home_popular) + "  " + r[1], list);
            View top = row.getChildAt(0);
            if (App.tv && top != null && autoFocus != null && getCurrentFocus() == autoFocus && above(top, autoFocus)) { top.requestFocus(); autoFocus = top; }
            return;
        }
        for (Catalog.Title t : list.subList(0, Math.min(14, list.size()))) row.addView(posterCard(t, posterW()));
        if (moreTab < 0) return;
        row.addView(moreCard(v -> {
            if (extra.isEmpty() || extra.startsWith("genre=")) genres.put(moreTab, extra.replaceFirst("^genre=", ""));
            else if (extra.startsWith("local=")) genres.put(moreTab, Catalog.LANG + Catalog.languages(extra.substring(6))[0]);
            selectTab(moreTab);
        }));
    }

    /** The card a row of posters ends in when there is more than it shows. */
    View moreCard(View.OnClickListener click) {
        TextView more = text(App.t(R.string.home_more_arrow), sp(17, 15), TEXT, true);
        more.setGravity(Gravity.CENTER);
        more.setLayoutParams(cardParams(posterW(), posterW() * 3 / 2));
        more.setBackground(rounded(CARD, dp(10)));
        focusable(more, dp(10));
        more.setOnClickListener(click);
        return more;
    }

    /** A sideways row of titles shows 15; a longer list ends in a More card that opens all of it as a grid, in the same order. */
    void posterRow(LinearLayout row, String name, List<Catalog.Title> list) {
        for (Catalog.Title t : list.subList(0, Math.min(15, list.size()))) row.addView(posterCard(t, posterW()));
        if (list.size() > 15) row.addView(moreCard(v -> ListActivity.open(this, name, list)));
    }

    /** Movies, TV and Anime: the sites that carry them, then the native catalog (genre chips, posters, load more). */
    void catalogTab(String type, String category, String fixedGenre) {
        List<Sites.Site> sites = Sites.load().get(category);
        sourcesNote(Sources.SITES);
        if (sites != null) {
            // One slim line of sites (icon, name and its tags: 4K, Dual Audio...), so the posters start high on the screen
            cardW = App.tv ? 210 : 150;
            cardH = App.tv ? 62 : 54;
            siteRow(category, sites);
            cardW = App.tv ? 220 : 156;
            cardH = App.tv ? 92 : 62;
        }
        firstCard = null;   // the remote opens on the first poster, not on a site or a language chip (focusContent)
        if (category.equals(Cats.ANIME)) titleRow(App.t(R.string.home_new_anime), "", "series", Catalog.NEW_ANIME, -1);
        String genre = fixedGenre.isEmpty() ? genres.getOrDefault(tab, firstList()) : fixedGenre;
        if (fixedGenre.isEmpty()) platformRow(type);
        // The chips say which list this is; only the Anime tab has one fixed list, under its own heading
        col.addView(fixedGenre.isEmpty() ? genreChips() : heading(App.t(R.string.home_popular_animation)));
        if (genre.startsWith(Catalog.LANG)) languageRows(type, genre.substring(Catalog.LANG.length()));
        LinearLayout holder = new LinearLayout(this);
        holder.setOrientation(LinearLayout.VERTICAL);
        col.addView(holder);
        loadPage(type, genre, 0, holder, new Grid(holder, posterCols()), built);
        focusFirst = App.tv && firstCard == null && !skipFocus;   // the list is not here yet: showPage hands the remote over
    }

    /** Under a language's chip: its New and Popular rows (left out while the scraper's file is not there), then All, the full list below. */
    void languageRows(String type, String language) {
        titleRow(App.t(R.string.home_new), language, type, "rank=new:" + language, -1);
        titleRow(App.t(R.string.home_popular), language, type, "rank=popular:" + language, -1);
        col.addView(heading(App.t(R.string.home_all), language));
    }

    /** What Movies and TV open on: the viewer's own first language when their country has lists, else New. */
    static String firstList() {
        String[] langs = Catalog.languages(App.region());
        return langs.length > 0 && !localDown ? Catalog.LANG + langs[0] : Catalog.NEW;
    }

    static boolean localDown;   // the language lists could not be reached: open on New until the app restarts

    View genreChips() {
        LinearLayout chips = new LinearLayout(this);
        chips.setClipChildren(false);
        String now = genres.getOrDefault(tab, firstList());
        // The viewer's own languages first, then New, Popular and the genres (Cinemeta's own keys, as they are)
        List<String> all = new ArrayList<>();
        for (String l : Catalog.languages(App.region())) all.add(Catalog.LANG + l);
        all.add(Catalog.NEW);
        all.add("");
        all.addAll(java.util.Arrays.asList(Catalog.GENRES));
        for (String g : all) {
            TextView c = chip(v -> { genres.put(tab, g); focusGenre = g; build(); });
            c.setText(g.isEmpty() ? App.t(R.string.home_popular) : g.equals(Catalog.NEW) ? App.t(R.string.home_new) : g.startsWith(Catalog.LANG) ? g.substring(Catalog.LANG.length()) : g);
            c.setTextColor(g.equals(now) ? BG : TEXT);
            c.setBackground(rounded(g.equals(now) ? TEXT : CARD, dp(22)));
            focusable(c, dp(22));
            if (App.tv && g.equals(focusGenre)) {
                focusGenre = null;
                final int expectedBuild = built;
                c.post(() -> { if (uiActive() && expectedBuild == built && c.isAttachedToWindow() && inside(c, col)) c.requestFocus(); });
            }
            chips.addView(c);
        }
        HorizontalScrollView sc = new HorizontalScrollView(this);
        sc.setHorizontalScrollBarEnabled(false);
        sc.setClipToPadding(false);
        sc.setClipChildren(false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(-slack, 0, -slack, 0);
        sc.setLayoutParams(lp);
        sc.setPadding(slack, u(12, 6), slack, u(6, 4));
        sc.addView(chips);
        return sc;
    }

    /** Adds one page of posters to the grid; the next one (or more, for small pages) follows as the page is scrolled (nextPage). `id` drops answers for a screen that was rebuilt. */
    void loadPage(String type, String genre, int skip, LinearLayout holder, Grid grid, int id) {
        String extra = (genre.isEmpty() ? "" : "genre=" + genre) + (genre.isEmpty() || skip == 0 ? "" : "&") + (skip == 0 ? "" : "skip=" + skip);
        List<Catalog.Title> hit = Catalog.cached(type, extra);
        if (hit != null) { showPage(type, genre, skip, holder, grid, id, hit); return; }
        View loading = loadingTile(grid);   // a tile at the end of the grid while the page is on its way
        grid.add(loading);
        App.io.execute(() -> {
            List<Catalog.Title> list = Catalog.list(type, extra);
            runOnUiThread(() -> {
                if (!uiAlive() || id != built) return;
                grid.remove(loading);
                if (list == null && genre.startsWith(Catalog.LANG) && !genres.containsKey(tab) && !localDown) {
                    localDown = true;   // the default list is down: New instead of an error on the tab's first screen
                    build();
                    return;
                }
                if (list == null || list.isEmpty()) {
                    TextView retry = text(App.t(list == null ? R.string.home_catalog_retry : R.string.home_nothing_here), sp(15, 13), TEXT, true);
                    retry.setPadding(dp(14), dp(12), dp(14), dp(12));
                    retry.setBackground(rounded(CARD, dp(14)));
                    focusable(retry, dp(14));
                    retry.setOnClickListener(v -> { holder.removeView(retry); loadPage(type, genre, skip, holder, grid, id); });
                    holder.addView(retry);
                    focusContent(retry);
                } else showPage(type, genre, skip, holder, grid, id, list);
            });
        });
    }

    void showPage(String type, String genre, int skip, LinearLayout holder, Grid grid, int id, List<Catalog.Title> list) {
        // Kitsu lists each season on its own under one IMDb id: a page of 20 can come back shorter, and a show can come again
        boolean anime = genre.equals(Catalog.POPULAR_ANIME);
        @SuppressWarnings("unchecked") java.util.Set<String> seen = holder.getTag() instanceof java.util.Set ? (java.util.Set<String>) holder.getTag() : new java.util.HashSet<>();
        holder.setTag(seen);
        for (Catalog.Title t : list) if (seen.add(t.id)) { grid.add(posterCard(t, grid.cell)); stepCards++; }
        if (firstCard != null) focusContent(firstCard);
        if (list.isEmpty() || (!anime && list.size() < 20) || genre.equals(Catalog.NEW) || genre.startsWith(Catalog.PLATFORM)) return;   // New and a platform are one list
        // No "Load more" button: pressing it removed the card the remote was on, so the focus went back to the tabs
        Runnable next = () -> loadPage(type, genre, skip + (anime ? 20 : list.size()), holder, grid, id);
        if (stepCards < STEP_CARDS) { next.run(); return; }   // a source with pages of 20: several at once, the grid is compact
        nextPage = () -> { stepCards = 0; next.run(); };
        final int expectedBuild = built, expectedTab = tab;
        page.postDelayed(() -> { if (uiActive() && expectedBuild == built && expectedTab == tab && page.isAttachedToWindow()) nearEnd(); }, 300);   // a first page shorter than the screen asks for the next one at once
    }

    static final int STEP_CARDS = 48;   // posters added per scroll step (a TV row is 8 across)
    int stepCards;                      // added in this step so far

    void sportsTab() {
        sourcesNote(Sources.SITES);
        for (String cat : new String[]{Cats.SPORTS, Cats.LIVE}) {
            List<Sites.Site> sites = Sites.load().get(cat);
            if (sites == null) continue;
            col.addView(heading(App.t(cat.equals(Cats.LIVE) ? R.string.home_live_tv_count : R.string.home_sports_sites_count, sites.size())));
            Grid grid = new Grid(col);
            for (Sites.Site s : sites) grid.add(s);
        }
    }

    /** The channels hidden as offline: Restore all, or one of them. A restored channel is never hidden again. */
    void restoreChannels(List<Iptv.Channel> hidden) {
        String[] names = new String[hidden.size() + 1];
        names[0] = App.t(R.string.iptv_restore_all, hidden.size());
        for (int i = 0; i < hidden.size(); i++) names[i + 1] = hidden.get(i).name;
        new AlertDialog.Builder(this).setTitle(App.t(R.string.iptv_restore_title)).setItems(names, (d, i) -> {
            List<String> urls = new ArrayList<>();
            if (i == 0) for (Iptv.Channel c : hidden) urls.add(c.url); else urls.add(hidden.get(i - 1).url);
            Iptv.restore(urls);
            toast(App.t(i == 0 ? R.string.iptv_restored_all : R.string.iptv_restored, i == 0 ? String.valueOf(urls.size()) : hidden.get(i - 1).name));
            rebuild();
        }).show();
    }

    /**
     * IPTV, in the order people reach for channels: what you watched, your stars, your own playlists and pins,
     * your country's channels, then every category and country as a compact list.
     */
    void iptvTab() {
        LinearLayout h = new LinearLayout(this);
        h.setGravity(Gravity.CENTER_VERTICAL);
        List<Iptv.Channel> all = Iptv.all();
        String status = all.isEmpty() ? App.t(Iptv.loading ? R.string.home_loading_channels : R.string.home_no_channels) : Iptv.statusLine();
        if (status.isEmpty() && App.tv && !Iptv.history().isEmpty()) status = App.t(R.string.home_hint_hold_channel);
        TextView note = text(status, sp(13, 12), MUTED, false);
        h.addView(note, new LinearLayout.LayoutParams(0, -2, 1));
        List<Iptv.Channel> hidden = all.isEmpty() || Iptv.sweeping ? new ArrayList<>() : Iptv.hidden();
        if (!hidden.isEmpty()) {   // the offline ones can be brought back, one by one or all
            TextView show = chip(v -> restoreChannels(hidden));
            show.setText(App.t(R.string.iptv_restore_chip));
            show.setBackground(rounded(CARD, dp(22)));
            h.addView(show);
        }
        TextView add = chip(v -> addPlaylistDialog());   // channels are in Search, with movies and sites
        add.setText(App.t(R.string.home_add_playlist_chip));
        add.setBackground(rounded(CARD, dp(22)));
        h.addView(add);
        col.addView(h);
        if (all.isEmpty() && Iptv.mine().isEmpty()) sourcesNote(Sources.PLAYLIST);
        if (all.isEmpty()) {
            final int requestBuild = built;
            if (!Iptv.loading) Warp.whenSettled(() -> App.io.execute(() -> {
                boolean ok = Iptv.refresh();
                runOnUiThread(() -> {
                    if (ok && uiAlive() && tab == 6 && built == requestBuild) build();
                });
            }));
            return;
        }
        int cols = App.tv ? 6 : 3;
        channelRow(App.t(R.string.home_continue_watching), Iptv.history(), cols, "history", 99, null);
        channelRow(App.t(R.string.home_favorites), Iptv.favorites(), cols, "fav", 14, v -> openIptv("fav", "", App.t(R.string.home_favorites), false));
        // What you added yourself: a row per playlist under the name you gave it, single stream links together
        List<String> keys = new ArrayList<>(Iptv.mine());
        keys.add(Iptv.STREAMS);
        for (String key : keys) {
            String title = key.equals(Iptv.STREAMS) ? groupName(key) : Iptv.playlistName(key);
            List<Iptv.Channel> own = Iptv.list("mine", key);
            if (!key.equals(Iptv.STREAMS)) own.removeIf(c -> c.group.equals(Iptv.STREAMS));
            channelRow(title, own, cols, "mine", 14, v -> openIptv("mine", key, title, false));
        }
        // Pinned lists (a country or category with its chips), each with an All tile that opens it filtered
        for (Iptv.Pin p : Iptv.pins()) {
            String title = p.title + (p.cat.isEmpty() ? "" : ", " + groupName(p.cat)) + (p.lang.isEmpty() ? "" : ", " + p.lang);
            channelRow("\uD83D\uDCCC  " + title, Iptv.filter(Iptv.list(p.type, p.key), p.cat, p.lang), cols, "pin", 0,
                v -> startActivity(new Intent(this, IptvActivity.class).putExtra("type", p.type).putExtra("key", p.key)
                    .putExtra("title", p.title).putExtra("cat", p.cat).putExtra("lang", p.lang)));
        }
        // The viewer's own country, as on Home
        String region = App.region(), country = region.isEmpty() ? "" : Iptv.country(region.toLowerCase(java.util.Locale.ROOT));
        if (!country.isEmpty()) channelRow(Iptv.flag(country) + "  " + country, Iptv.list("country", country), cols, "country", 0, v -> openIptv("country", country, country, false));
        // Categories and countries (a few hundred cards) come a frame later, so the tab shows up at once
        final int id = built;
        col.post(() -> { if (uiActive() && id == built && tab == 6) iptvGroups(country); });
    }

    /** A row of channel tiles under its name and count. The All tile shows from `allFrom` channels up (0: always), when there is somewhere to go. */
    void channelRow(String title, List<Iptv.Channel> list, int cols, String kind, int allFrom, View.OnClickListener all) {
        if (list.isEmpty()) return;
        col.addView(heading(title, String.valueOf(list.size())));
        LinearLayout r = row();
        for (Iptv.Channel c : list.subList(0, Math.min(kind.equals("history") ? list.size() : 14, list.size()))) r.addView(channelCard(c, cols, kind));
        if (all == null || list.size() <= allFrom) return;
        TextView more = text(App.t(R.string.home_all_count, list.size()), sp(14, 13), TEXT, true);
        more.setGravity(Gravity.CENTER);
        more.setLayoutParams(cardParams(squareDp(cols), squareDp(cols)));
        more.setBackground(rounded(CARD, dp(14)));
        focusable(more, dp(14));
        more.setOnClickListener(all);
        r.addView(more);
    }

    /** The viewer's country by category (under its channel row), then every country, then every category, as slim cards: icon, name, how many. */
    void iptvGroups(String own) {
        int cols = App.tv ? 5 : 2;
        Map<String, List<Iptv.Channel>> byCat = Iptv.groups("cat"), by = Iptv.groups("country");
        List<Iptv.Channel> mine = by.get(own);
        if (mine != null) {
            Grid local = new Grid(col, cols);
            for (String cat : byCat.keySet()) {   // the categories' own order
                int n = 0;
                for (Iptv.Channel c : mine) if (java.util.Arrays.asList(c.cats).contains(cat)) n++;
                if (n == 0) continue;
                View card = groupCard(local.cell, Iptv.emoji(cat), groupName(cat), n, "country", own);
                card.setOnClickListener(v -> startActivity(new Intent(this, IptvActivity.class).putExtra("type", "country").putExtra("key", own)
                    .putExtra("title", own).putExtra("cat", cat)));
                local.add(card);
            }
        }
        col.addView(heading(App.t(R.string.home_countries)));
        Grid countries = new Grid(col, cols);
        if (mine != null) countries.add(groupCard(countries.cell, Iptv.flag(own), own, mine.size(), "country", own));
        for (Map.Entry<String, List<Iptv.Channel>> e : by.entrySet()) if (!e.getKey().equals(own)) countries.add(groupCard(countries.cell, Iptv.flag(e.getKey()), e.getKey(), e.getValue().size(), "country", e.getKey()));
        col.addView(heading(App.t(R.string.home_categories)));
        Grid cats = new Grid(col, cols);
        int working = Iptv.working().size();
        if (working > 0) cats.add(groupCard(cats.cell, "\u2705", App.t(R.string.home_working_channels), working, "working", ""));
        for (Map.Entry<String, List<Iptv.Channel>> e : byCat.entrySet()) cats.add(groupCard(cats.cell, Iptv.emoji(e.getKey()), groupName(e.getKey()), e.getValue().size(), "cat", e.getKey()));
    }

    View groupCard(int w, String icon, String label, int n, String type, String key) {
        LinearLayout card = new LinearLayout(this);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setLayoutParams(cardParams(w, App.tv ? 48 : 46));
        card.setPadding(u(14, 12), 0, u(14, 12), 0);
        card.addView(text(icon, sp(19, 18), TEXT, false));
        TextView name = text(label, sp(14, 13), TEXT, true);
        name.setSingleLine();
        name.setEllipsize(TextUtils.TruncateAt.END);
        name.setPadding(u(12, 10), 0, dp(8), 0);
        card.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
        card.addView(text(String.valueOf(n), sp(12, 11), MUTED, false));
        card.setBackground(rounded(CARD, dp(12)));
        focusable(card, dp(12));
        card.setTag("g" + type + key);
        if (firstCard == null) firstCard = card;
        card.setOnClickListener(v -> openIptv(type, key, label, false));
        return card;
    }

    /** Tile edge in dp for a row of `cols` square tiles. */
    int squareDp(int cols) {
        int gap = dp(gapDp);
        return Math.round((winW() - 2 * side - gap * (cols - 1)) / (float) cols / getResources().getDisplayMetrics().density) - 1;
    }

    int builtW;   // the window width the tiles were last sized for

    /** The width the page has: the window's, less the rail on a TV. */
    int winW() {
        builtW = getResources().getDisplayMetrics().widthPixels;
        return builtW - (App.tv ? dp(RAIL) : 0);
    }

    /**
     * The phone turned (a fullscreen video, a page in landscape): tiles sized for the old width are drawn again. Coming back from a
     * landscape player, onResume can draw while the window is still landscape, and the turn back to portrait arrives after it.
     */
    @Override public void onConfigurationChanged(android.content.res.Configuration c) {
        super.onConfigurationChanged(c);
        if (builtW != 0 && col != null && getResources().getDisplayMetrics().widthPixels != builtW) build();
    }

    /** Back to Home from any screen in one step: everything above it closes (the position is saved as each one stops). */
    static Runnable holdRun;
    static boolean held;   // a Back hold already sent us Home: the release must not go back one more screen

    /**
     * Holding Back for 3 seconds goes Home from any screen (a remote has no Home button on screen). Call it first in dispatchKeyEvent;
     * true means the key is used up (the release that ends a hold). A normal press is left to the screen.
     */
    static boolean holdBack(Activity a, android.view.KeyEvent e) {
        if (e.getKeyCode() != android.view.KeyEvent.KEYCODE_BACK) return false;
        if (e.getAction() == android.view.KeyEvent.ACTION_DOWN) {
            if (e.getRepeatCount() == 0 && a.getClass() != Home.class) {
                App.main.removeCallbacks(holdRun);
                held = false;
                holdRun = () -> { if (a.isFinishing() || a.isDestroyed()) return; held = true; Toast.makeText(App.app, App.t(R.string.home_going), Toast.LENGTH_SHORT).show(); goHome(a); };
                App.main.postDelayed(holdRun, 3000);
            }
            return held;
        }
        App.main.removeCallbacks(holdRun);
        boolean was = held;
        held = false;
        return was;
    }

    static void goHome(Activity a) {
        a.startActivity(new Intent(a, Home.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
    }

    View channelCard(Iptv.Channel c, int cols, String row) {
        int px = dp(squareDp(cols));
        View t = channelTile(c, null, px);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(px, px);
        lp.setMargins(0, 0, dp(gapDp), 0);
        t.setLayoutParams(lp);
        focusable(t, dp(14));
        t.setTag("c" + c.url);
        if (firstCard == null) firstCard = t;
        t.setOnClickListener(v -> Iptv.play(this, c));
        // Hold OK (or press Menu): take it off this row, or star it
        t.setOnLongClickListener(v -> {
            List<String> items = new ArrayList<>();
            List<Runnable> actions = new ArrayList<>();
            if (row.equals("history")) { items.add(App.t(R.string.home_remove_continue)); actions.add(() -> Iptv.removeFromHistory(c.url)); }
            if (row.equals("working")) { items.add(App.t(R.string.home_remove_working)); actions.add(() -> Iptv.forgetWorking(c.url)); }
            items.add(App.t(Iptv.isFavorite(c) ? R.string.home_remove_favorite : R.string.home_add_favorite));
            actions.add(() -> Iptv.toggleFavorite(c));
            new AlertDialog.Builder(this).setTitle(c.name).setItems(items.toArray(new String[0]), (d, i) -> { actions.get(i).run(); build(); }).show();
            return true;
        });
        return t;
    }

    /** A square channel tile: logo (or its first letter) over the name and group. Reused by the channel grid. */
    View channelTile(Iptv.Channel c, View reuse, int size) {
        FrameLayout t, box;
        LinearLayout info;
        TextView letter, name, sub;
        ImageView logo;
        if (reuse == null) {
            t = new FrameLayout(this);
            t.setBackground(rounded(CARD, dp(14)));
            box = new FrameLayout(this);
            letter = text("", sp(26, 24), MUTED, true);
            letter.setGravity(Gravity.CENTER);
            box.addView(letter, new FrameLayout.LayoutParams(-1, -1));
            logo = new ImageView(this);
            logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
            logo.setPadding(dp(14), dp(12), dp(14), dp(4));
            box.addView(logo, new FrameLayout.LayoutParams(-1, -1));
            t.addView(box, new FrameLayout.LayoutParams(-1, size * 11 / 20, Gravity.TOP));
            info = new LinearLayout(this);
            info.setOrientation(LinearLayout.VERTICAL);
            info.setGravity(Gravity.CENTER_HORIZONTAL);
            info.setPadding(dp(8), 0, dp(8), dp(8));
            name = text("", sp(14, 12), TEXT, true);
            name.setMaxLines(2);
            name.setEllipsize(TextUtils.TruncateAt.END);
            name.setGravity(Gravity.CENTER);
            sub = text("", sp(11, 10), MUTED, false);
            sub.setSingleLine();
            sub.setEllipsize(TextUtils.TruncateAt.END);
            info.addView(name);
            info.addView(sub);
            t.addView(info, new FrameLayout.LayoutParams(-1, size * 9 / 20, Gravity.BOTTOM));
        } else {
            t = (FrameLayout) reuse;
            box = (FrameLayout) t.getChildAt(0);
            letter = (TextView) box.getChildAt(0);
            logo = (ImageView) box.getChildAt(1);
            info = (LinearLayout) t.getChildAt(1);
            name = (TextView) info.getChildAt(0);
            sub = (TextView) info.getChildAt(1);
        }
        box.setBackground(rounded(CARD_HI, dp(14)));   // logos sit on one quiet tone, not a colour per channel
        String channelName = c.name == null ? "" : c.name.trim();
        letter.setText(channelName.isEmpty() ? "?" : channelName.substring(0, 1).toUpperCase(java.util.Locale.ROOT));
        letter.setVisibility(View.VISIBLE);
        logo.setImageDrawable(null);
        logo.setTag(null);
        if (c.logo.startsWith("http")) loadImage(logo, c.logo, letter, 200);
        name.setText((Iptv.isFavorite(c) ? "\u2665 " : "") + channelName);
        List<String> cats = new ArrayList<>();
        if (c.cats != null) for (String k : c.cats) if (k != null && !k.isEmpty()) cats.add(groupName(k));
        StringBuilder s = new StringBuilder(TextUtils.join(", ", cats));
        if (c.adult && c.source != null && !c.source.isEmpty()) s = new StringBuilder(c.source);   // adult channels: which list they came from
        else if (c.cats != null && c.cats.length > 0 && Iptv.MINE.equals(c.cats[0]) && c.group != null && !c.group.isEmpty())
            s = new StringBuilder(groupName(c.group));   // your own playlists: their own group names
        else if (c.country != null && !c.country.isEmpty()) s.append("  \u00B7  ").append(c.country);
        sub.setText(s);
        return t;
    }

    /** IPTV group keys the app makes up itself, in the viewer's language (the key stays English); playlist group names pass through. */
    static String groupName(String key) {
        switch (key) {
            case Iptv.ADULT_NAME: return App.t(R.string.home_group_mature);
            case Iptv.MINE: return App.t(R.string.home_group_my_playlists);
            case Iptv.STREAMS: return App.t(R.string.home_my_streams);
            case "Other": return App.t(R.string.home_group_other);
            case "Live": return App.t(R.string.home_group_live);
            default: return key;
        }
    }

    /** Ask for an M3U link and a name, download it, and give its channels their own row on the IPTV tab. */
    void addPlaylistDialog() {
        final int requestTab = tab, requestBuild = built;
        EditText in = WebActivity.field(this, "https://example.com/playlist.m3u", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        EditText name = WebActivity.field(this, App.t(R.string.home_playlist_name_hint), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        TextView stalker = chip(null);   // the dialog's three buttons are taken: Stalker sits under the fields
        stalker.setText(App.t(R.string.stalker_button));
        AlertDialog dlg = new AlertDialog.Builder(this).setTitle(App.t(R.string.home_add_playlist_title)).setMessage(App.t(R.string.home_add_playlist_msg)).setView(WebActivity.box(this, in, name, stalker))
            .setPositiveButton(App.t(R.string.home_add), (d, w) -> {
                String url = in.getText().toString().trim(), label = name.getText().toString();
                if (url.isEmpty() || !requestUiAlive(requestTab, requestBuild)) return;
                toast(App.t(R.string.home_downloading_playlist));
                Warp.whenSettled(() -> runOnUiThread(() -> {
                    if (!requestUiAlive(requestTab, requestBuild)) return;
                    App.io.execute(() -> {
                        String err = Iptv.addPlaylist(url, label);
                        runOnUiThread(() -> {
                            if (!requestUiAlive(requestTab, requestBuild)) return;
                            toast(err == null ? App.t(R.string.home_added_iptv) : err);
                            build();
                            if (err == null) Iptv.sweep();
                        });
                    });
                }));
            })
            .setNeutralButton(App.t(R.string.home_xtream_login), (d, w) -> xtreamDialog())
            .setNegativeButton(android.R.string.cancel, null)
            .show();
        stalker.setOnClickListener(v -> { dlg.dismiss(); stalkerDialog(); });
    }

    /** A Stalker (Ministra) portal: its address and the MAC address the provider registered. Its live channels get their own row. */
    void stalkerDialog() {
        final int requestTab = tab, requestBuild = built;
        EditText name = WebActivity.field(this, App.t(R.string.home_xtream_name_hint), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        EditText portal = WebActivity.field(this, App.t(R.string.stalker_portal_hint), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        EditText mac = WebActivity.field(this, App.t(R.string.stalker_mac_hint), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        mac.setText("00:1A:79:");   // MAG boxes' prefix, which most providers register
        AlertDialog dlg = new AlertDialog.Builder(this).setTitle(App.t(R.string.stalker_title)).setMessage(App.t(R.string.stalker_msg))
            .setView(WebActivity.box(this, name, portal, mac))
            .setPositiveButton(App.t(R.string.home_add), null)
            .setNegativeButton(android.R.string.cancel, null)
            .show();
        // Set here so a wrong MAC keeps the dialog (and what was typed) open
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (portal.getText().toString().trim().isEmpty()) { portal.requestFocus(); return; }
            String url = Stalker.account(portal.getText().toString(), mac.getText().toString());
            if (url == null) { mac.setError(App.t(R.string.stalker_bad_mac)); mac.requestFocus(); return; }
            if (!requestUiAlive(requestTab, requestBuild)) { dlg.dismiss(); return; }
            dlg.dismiss();
            toast(App.t(R.string.home_signing_in));
            Warp.whenSettled(() -> runOnUiThread(() -> {
                if (!requestUiAlive(requestTab, requestBuild)) return;
                App.io.execute(() -> {
                    String err = Iptv.addPlaylist(url, name.getText().toString());
                    runOnUiThread(() -> {
                        if (!requestUiAlive(requestTab, requestBuild)) return;
                        toast(err == null ? App.t(R.string.home_channels_added) : err);
                        build();
                    });
                });
            }));
        });
    }

    /** A named WARP DNS profile. Built-ins are read-only; user profiles are stored locally. */
    static final class WarpDnsProfile {
        final String name, addresses;
        final boolean builtin;
        WarpDnsProfile(String name, String addresses, boolean builtin) {
            this.name = name; this.addresses = addresses; this.builtin = builtin;
        }
    }

    /** Built-in resolvers plus user-created profiles. The previous single-list setting is migrated in memory. */
    List<WarpDnsProfile> warpDnsProfiles() {
        List<WarpDnsProfile> profiles = new ArrayList<>();
        profiles.add(new WarpDnsProfile("Automatic (WARP default)", "", true));
        profiles.add(new WarpDnsProfile("uBlockDNS (Ad blocking)", "", true));
        profiles.add(new WarpDnsProfile("Cloudflare DNS", "1.1.1.1,1.0.0.1", true));
        profiles.add(new WarpDnsProfile("Google DNS", "8.8.8.8,8.8.4.4", true));
        profiles.add(new WarpDnsProfile("Quad9 DNS", "9.9.9.9,149.112.112.112", true));
        profiles.add(new WarpDnsProfile("AdGuard DNS", "94.140.14.14,94.140.15.15", true));
        try {
            org.json.JSONArray saved = new org.json.JSONArray(App.prefs.getString("warpDnsProfiles", "[]"));
            for (int i = 0; i < saved.length(); i++) {
                org.json.JSONObject item = saved.optJSONObject(i);
                if (item == null) continue;
                String name = item.optString("name", "").trim();
                String addresses = item.optString("addresses", "").trim();
                if (!name.isEmpty() && !addresses.isEmpty() && validDnsList(addresses) && !hasDnsProfile(profiles, name))
                    profiles.add(new WarpDnsProfile(name, normalizeDnsList(addresses), false));
            }
        } catch (Exception ignored) { }
        String legacy = App.prefs.getString("warpDns", "").trim();
        if (!legacy.isEmpty() && !hasDnsProfile(profiles, "Custom DNS") && App.prefs.getString("warpDnsProfile", "").isEmpty())
            profiles.add(new WarpDnsProfile("Custom DNS", normalizeDnsList(legacy), false));
        return profiles;
    }

    static boolean hasDnsProfile(List<WarpDnsProfile> profiles, String name) {
        for (WarpDnsProfile profile : profiles) if (profile.name.equalsIgnoreCase(name)) return true;
        return false;
    }

    /** Only globally routable unicast literal IPs may be used as custom DNS resolvers. */
    static boolean validDnsIp(String value) {
        if (value == null || value.isEmpty() || value.indexOf('%') >= 0) return false;
        boolean ipv6 = value.indexOf(':') >= 0;
        if (ipv6) {
            if (!value.matches("[0-9a-fA-F:.]+")) return false;
        } else {
            String[] octets = value.split("\\.", -1);
            if (octets.length != 4) return false;
            for (String octet : octets) {
                if (octet.isEmpty() || octet.length() > 3) return false;
                try { int n = Integer.parseInt(octet); if (n < 0 || n > 255) return false; }
                catch (NumberFormatException e) { return false; }
            }
        }
        try {
            java.net.InetAddress address = java.net.InetAddress.getByName(value);
            byte[] bytes = address.getAddress();
            if (ipv6 && bytes.length != 16) return false;
            if (!ipv6 && bytes.length != 4) return false;
            if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                    || address.isSiteLocalAddress() || address.isMulticastAddress()) return false;
            if (bytes.length == 4) {
                String[] blocked = {"0.0.0.0/8", "100.64.0.0/10", "192.0.0.0/24", "192.0.2.0/24",
                    "192.31.196.0/24", "192.52.193.0/24", "192.88.99.0/24", "192.175.48.0/24",
                    "198.18.0.0/15", "198.51.100.0/24", "203.0.113.0/24", "224.0.0.0/4", "240.0.0.0/4"};
                for (String prefix : blocked) if (matchesDnsPrefix(bytes, prefix)) return false;
                return true;
            }
            if (bytes.length == 16) {
                if (!matchesDnsPrefix(bytes, "2000::/3")) return false;
                String[] blocked = {"fc00::/7", "2001::/23", "2001:db8::/32", "2002::/16",
                    "3fff::/20", "5f00::/16", "2620:4f:8000::/48", "::ffff:0:0/96"};
                for (String prefix : blocked) if (matchesDnsPrefix(bytes, prefix)) return false;
                // IPv6 link-local, site-local, unique-local and multicast are never public resolvers.
                return !(matchesDnsPrefix(bytes, "fe80::/10") || matchesDnsPrefix(bytes, "fec0::/10")
                    || matchesDnsPrefix(bytes, "ff00::/8") || matchesDnsPrefix(bytes, "::/128"));
            }
            return false;
        } catch (Exception e) { return false; }
    }

    static boolean matchesDnsPrefix(byte[] address, String cidr) throws Exception {
        String[] parts = cidr.split("/");
        byte[] network = java.net.InetAddress.getByName(parts[0]).getAddress();
        if (network.length != address.length) return false;
        int bits = Integer.parseInt(parts[1]);
        for (int i = 0; i < address.length; i++) {
            int remaining = bits - i * 8;
            if (remaining <= 0) break;
            int mask = remaining >= 8 ? 255 : (255 << (8 - remaining)) & 255;
            if ((address[i] & mask) != (network[i] & mask)) return false;
        }
        return true;
    }

    static boolean validDnsList(String typed) {
        if (typed == null || typed.trim().isEmpty()) return false;
        for (String ip : typed.trim().split("[,;\\s]+")) if (!ip.isEmpty() && !validDnsIp(ip)) return false;
        return true;
    }

    static String normalizeDnsList(String typed) {
        java.util.LinkedHashSet<String> addresses = new java.util.LinkedHashSet<>();
        for (String ip : typed.trim().split("[,;\\s]+")) if (!ip.isEmpty()) addresses.add(ip);
        StringBuilder value = new StringBuilder();
        for (String ip : addresses) value.append(value.length() > 0 ? "," : "").append(ip);
        return value.toString();
    }

    void warpDnsDialog() {
        List<WarpDnsProfile> profiles = warpDnsProfiles();
        String[] labels = new String[profiles.size()];
        int selected = 0;
        String selectedName = App.prefs.getString("warpDnsProfile", App.prefs.getString("warpDns", "").isEmpty() ? "Automatic (WARP default)" : "Custom DNS");
        for (int i = 0; i < profiles.size(); i++) {
            WarpDnsProfile profile = profiles.get(i);
            labels[i] = profile.name + (profile.addresses.isEmpty() ? "" : "  ·  " + profile.addresses);
            if (profile.name.equals(selectedName)) selected = i;
        }
        new AlertDialog.Builder(this).setTitle(App.t(R.string.warp_dns_title))
            // Do not setMessage() here: AlertController would show the message panel
            // instead of the single-choice list on Android.
            .setSingleChoiceItems(labels, selected, (dialog, which) -> {
                dialog.dismiss();
                selectWarpDnsProfile(profiles.get(which));
            })
            .setPositiveButton("Tambah DNS manual", (dialog, which) -> editWarpDnsProfile(null))
            .setNegativeButton("Kelola DNS manual", (dialog, which) -> manageWarpDnsProfiles())
            .setNeutralButton(android.R.string.cancel, null)
            .show();
    }

    void selectWarpDnsProfile(WarpDnsProfile profile) {
        if (!uiAlive()) return;
        App.prefs.edit().putString("warpDnsProfile", profile.name).putString("warpDns", profile.addresses).apply();
        if (App.prefs.getBoolean("warp", true)) { Warp.stop(); Warp.start(); }
        rebuild();
    }

    void manageWarpDnsProfiles() {
        List<WarpDnsProfile> custom = new ArrayList<>();
        for (WarpDnsProfile profile : warpDnsProfiles()) if (!profile.builtin) custom.add(profile);
        String[] labels = new String[custom.size()];
        for (int i = 0; i < custom.size(); i++) labels[i] = custom.get(i).name + "  ·  " + custom.get(i).addresses;
        AlertDialog.Builder builder = new AlertDialog.Builder(this).setTitle("Kelola DNS manual");
        if (custom.isEmpty()) builder.setMessage("Belum ada profil DNS manual. Tambahkan profil dengan nama dan alamat IPv4/IPv6.");
        else builder.setItems(labels, (dialog, which) -> { if (uiAlive()) editWarpDnsProfile(custom.get(which)); });
        builder.setPositiveButton("Tambah DNS", (dialog, which) -> { if (uiAlive()) editWarpDnsProfile(null); })
            .setNegativeButton("Selesai", null).show();
    }

    void editWarpDnsProfile(WarpDnsProfile existing) {
        EditText name = WebActivity.field(this, "Nama profil, misalnya Forge DNS", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        EditText addresses = WebActivity.field(this, App.t(R.string.warp_dns_hint), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        if (existing != null) { name.setText(existing.name); addresses.setText(existing.addresses); }
        AlertDialog.Builder builder = new AlertDialog.Builder(this)
            .setTitle(existing == null ? "Tambah DNS manual" : "Edit " + existing.name)
            .setMessage("Masukkan satu atau beberapa alamat DNS IPv4/IPv6, pisahkan dengan koma. Nama profil hanya label pilihan.")
            .setView(WebActivity.box(this, name, addresses))
            .setPositiveButton(App.t(R.string.warp_dns_save), null)
            .setNegativeButton(android.R.string.cancel, null);
        if (existing != null) builder.setNeutralButton("Hapus", (dialog, which) -> deleteWarpDnsProfile(existing));
        AlertDialog dialog = builder.create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (!uiAlive()) { dialog.dismiss(); return; }
            String profileName = name.getText().toString().trim();
            String list = addresses.getText().toString().trim();
            if (profileName.isEmpty()) { name.setError("Nama profil wajib diisi"); name.requestFocus(); return; }
            if (!validDnsList(list)) { addresses.setError("Masukkan alamat IPv4/IPv6 yang valid"); addresses.requestFocus(); return; }
            for (WarpDnsProfile profile : warpDnsProfiles()) {
                if (profile.name.equalsIgnoreCase(profileName) && (existing == null || !profile.name.equalsIgnoreCase(existing.name))) {
                    name.setError("Nama profil sudah digunakan"); name.requestFocus(); return;
                }
            }
            saveCustomWarpDnsProfiles(existing, profileName, normalizeDnsList(list));
            dialog.dismiss();
        }));
        dialog.show();
    }

    void saveCustomWarpDnsProfiles(WarpDnsProfile old, String name, String addresses) {
        if (!uiAlive()) return;
        org.json.JSONArray saved = new org.json.JSONArray();
        for (WarpDnsProfile profile : warpDnsProfiles()) {
            if (profile.builtin || (old != null && profile.name.equals(old.name))) continue;
            org.json.JSONObject item = new org.json.JSONObject();
            try { item.put("name", profile.name); item.put("addresses", profile.addresses); saved.put(item); }
            catch (org.json.JSONException ignored) { }
        }
        org.json.JSONObject added = new org.json.JSONObject();
        try { added.put("name", name); added.put("addresses", addresses); saved.put(added); }
        catch (org.json.JSONException ignored) { }
        App.prefs.edit().putString("warpDnsProfiles", saved.toString()).apply();
        selectWarpDnsProfile(new WarpDnsProfile(name, addresses, false));
    }

    void deleteWarpDnsProfile(WarpDnsProfile profile) {
        if (!uiAlive()) return;
        org.json.JSONArray saved = new org.json.JSONArray();
        for (WarpDnsProfile item : warpDnsProfiles()) {
            if (item.builtin || item.name.equals(profile.name)) continue;
            org.json.JSONObject json = new org.json.JSONObject();
            try { json.put("name", item.name); json.put("addresses", item.addresses); saved.put(json); }
            catch (org.json.JSONException ignored) { }
        }
        android.content.SharedPreferences.Editor edit = App.prefs.edit().putString("warpDnsProfiles", saved.toString());
        if (App.prefs.getString("warpDnsProfile", "").equals(profile.name))
            edit.putString("warpDnsProfile", "Automatic (WARP default)").putString("warpDns", "");
        edit.apply();
        if (App.prefs.getBoolean("warp", true)) { Warp.stop(); Warp.start(); }
        rebuild();
    }

    /** An IPTV provider's Xtream Codes login (server, username, password): its live channels get their own row. */
    void xtreamDialog() {
        final int requestTab = tab, requestBuild = built;
        EditText name = WebActivity.field(this, App.t(R.string.home_xtream_name_hint), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        EditText server = WebActivity.field(this, App.t(R.string.home_xtream_server_hint), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        EditText user = WebActivity.field(this, App.t(R.string.home_username), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        EditText pass = WebActivity.field(this, App.t(R.string.home_password), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        new AlertDialog.Builder(this).setTitle(App.t(R.string.home_xtream_login)).setMessage(App.t(R.string.home_xtream_msg))
            .setView(WebActivity.box(this, name, server, user, pass))
            .setPositiveButton(App.t(R.string.home_add), (d, w) -> {
                if (server.getText().toString().trim().isEmpty() || user.getText().toString().trim().isEmpty()
                        || !requestUiAlive(requestTab, requestBuild)) return;
                String url = Iptv.xtreamUrl(server.getText().toString(), user.getText().toString(), pass.getText().toString());
                toast(App.t(R.string.home_signing_in));
                Warp.whenSettled(() -> runOnUiThread(() -> {
                    if (!requestUiAlive(requestTab, requestBuild)) return;
                    App.io.execute(() -> {
                        String err = Iptv.addPlaylist(url, name.getText().toString());
                        runOnUiThread(() -> {
                            if (!requestUiAlive(requestTab, requestBuild)) return;
                            toast(err == null ? App.t(R.string.home_channels_added) : err);
                            build();
                        });
                    });
                }));
            })
            .setNegativeButton(android.R.string.cancel, null)
            .show();
    }

    void openIptv(String type, String key, String title, boolean typing) {
        openIptv(type, key, title, typing, false);
    }

    void openIptv(String type, String key, String title, boolean typing, boolean voice) {
        startActivity(new Intent(this, IptvActivity.class).putExtra("type", type).putExtra("key", key).putExtra("title", title).putExtra("typing", typing).putExtra("voice", voice));
    }

    /** One line: a newer version exists, with Install and Later. */
    View updateLine(String version) {
        LinearLayout line = new LinearLayout(this);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setPadding(u(18, 14), u(6, 4), u(8, 6), u(6, 4));
        line.setBackground(rounded(CARD, dp(14)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(8);
        line.setLayoutParams(lp);
        line.addView(text(App.t(R.string.home_update_available, version), sp(15, 13), TEXT, true), new LinearLayout.LayoutParams(0, -2, 1));
        TextView install = chip(null);
        TextView news = chip(v -> whatsNew(version, () -> { if (install.isEnabled()) install.performClick(); }));
        news.setText(App.t(R.string.home_whats_new));
        install.setText(App.t(R.string.home_install));
        install.setBackground(rounded(ACCENT, dp(22)));
        install.setOnClickListener(v -> {
            install.setEnabled(false);
            Update.install(status -> {
                boolean failed = status.startsWith(App.t(R.string.update_failed, ""));
                install.setText(failed ? App.t(R.string.home_install) : status);
                install.setEnabled(failed);
                if (failed) toast(status);
            });
        });
        TextView later = chip(v -> { Update.skip(version); build(); });
        later.setText(App.t(R.string.home_later));
        later.setTextColor(MUTED);
        if (!Update.notes().isEmpty()) line.addView(news);
        line.addView(install);
        line.addView(later);
        if (firstCard == null) firstCard = install;
        return line;
    }

    void settingsTab() {
        single(R.drawable.ic_folder);   // first: where the sites and channels come from
        TextView sourcesValue = new TextView(this);
        secBox.addView(settingRow(R.drawable.ic_folder, App.t(R.string.sources_title), App.t(R.string.sources_settings_help), sourcesValue, v -> openSources()));
        int nSources = 0;
        for (Sources.Source src : Sources.added()) if (!src.adult || App.prefs.getBoolean("adult", false)) nSources++;   // 18+ ones only count once they show
        sourcesValue.setText(nSources == 0 ? App.t(R.string.home_none) : App.t(R.string.sources_count, nSources));
        sourcesValue.setTextColor(nSources == 0 ? ACCENT : GREEN);
        single(R.drawable.ic_home);
        TextView regionValue = new TextView(this);
        secBox.addView(settingRow(R.drawable.ic_home, App.t(R.string.home_region), App.t(R.string.home_region_help), regionValue, v -> regionDialog()));
        String region = App.region();
        boolean local = Catalog.languages(region).length > 0;
        regionValue.setText(local ? new java.util.Locale("", region).getDisplayCountry() : App.t(App.prefs.getString("region", "").equals("-") ? R.string.home_off : R.string.warp_dns_auto));
        regionValue.setTextColor(local ? GREEN : MUTED);
        section(App.t(R.string.home_connection), R.drawable.ic_shield);
        warpValue = new TextView(this);
        secBox.addView(settingRow(R.drawable.ic_shield_check, "WARP", App.t(R.string.home_warp_help), warpValue, v -> toggleWarp()));
        TextView dnsValue = new TextView(this);
        String savedDns = App.prefs.getString("warpDns", "");
        String savedDnsProfile = App.prefs.getString("warpDnsProfile", savedDns.isEmpty() ? "Automatic (WARP default)" : "Custom DNS");
        secBox.addView(settingRow(R.drawable.ic_p_servers, App.t(R.string.warp_dns_title), "Pilih DNS bawaan atau buat profil manual sendiri.", dnsValue, v -> warpDnsDialog()));
        dnsValue.setText(savedDnsProfile.isEmpty() ? (savedDns.isEmpty() ? "Automatic (WARP default)" : "Custom DNS") : savedDnsProfile);
        dnsValue.setTextColor(savedDns.isEmpty() ? MUTED : GREEN);
        adValue = new TextView(this);
        secBox.addView(settingRow(R.drawable.ic_block, App.t(R.string.home_ad_block), App.t(R.string.home_ad_block_help), adValue, v -> {
            if (!uiAlive()) return;
            App.prefs.edit().putBoolean("adblock", !AdBlock.enabled()).apply();
            updateChips();
        }));
        if (App.tv) {
            // Casts from phones open the player by themselves only with "Display over other apps" (Android blocks a closed app otherwise)
            TextView castValue = new TextView(this);
            boolean ready = Cast.canOpen(this);
            secBox.addView(settingRow(R.drawable.ic_p_cast, App.t(R.string.home_cast_title), App.t(ready ? R.string.home_cast_help_ready : R.string.home_cast_help_allow, Cast.tvName(this)), castValue, v -> {
                try {
                    startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName())));
                } catch (Exception e) {
                    startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())));
                }
            }));
            castValue.setText(App.t(ready ? R.string.home_ready : R.string.home_allow));
            castValue.setTextColor(ready ? GREEN : ACCENT);
        }
        TextView urlValue = new TextView(this);
        secBox.addView(settingRow(R.drawable.ic_language, App.t(R.string.home_address_bar), App.t(App.tv ? R.string.home_address_bar_help_tv : R.string.home_address_bar_help_phone), urlValue, v -> {
            if (!uiAlive()) return;
            App.prefs.edit().putBoolean("urlbar", !App.prefs.getBoolean("urlbar", false)).apply();
            rebuild();
        }));
        urlValue.setText(App.t(App.prefs.getBoolean("urlbar", false) ? R.string.home_on : R.string.home_off));
        urlValue.setTextColor(App.prefs.getBoolean("urlbar", false) ? GREEN : MUTED);
        if (App.tv) {
            TextView cursor = new TextView(this);
            secBox.addView(settingRow(R.drawable.ic_cursor, App.t(R.string.home_cursor_on_sites), App.t(R.string.home_cursor_help), cursor, v -> {
                if (!uiAlive()) return;
                App.prefs.edit().putBoolean("pointer", !App.prefs.getBoolean("pointer", true)).apply();
                rebuild();
            }));
            boolean on = App.prefs.getBoolean("pointer", true);
            cursor.setText(App.t(on ? R.string.home_on : R.string.home_off));
            cursor.setTextColor(on ? GREEN : MUTED);
            TextView lookValue = new TextView(this);
            secBox.addView(settingRow(R.drawable.ic_sparkle, App.t(R.string.home_cursor_look), App.t(R.string.home_cursor_look_help), lookValue, v -> {
                String[] items = new String[Pointer.LOOKS.length];
                for (int i = 0; i < items.length; i++)
                    items[i] = Pointer.lookIcon(i) + "   " + Pointer.lookLabel(i) + (Pointer.LOOKS[i].equals(Pointer.look()) ? "  \u2713" : "");
                new AlertDialog.Builder(this).setTitle(App.t(R.string.home_cursor_look)).setItems(items, (d, i) -> {
                    if (!uiAlive()) return;
                    App.prefs.edit().putString("cursorLook", Pointer.LOOKS[i]).apply();
                    rebuild();
                }).show();
            }));
            lookValue.setText(Pointer.lookName());
            lookValue.setTextColor(TEXT);
            TextView sizeValue = new TextView(this);
            secBox.addView(settingRow(R.drawable.ic_p_zoom, App.t(R.string.home_cursor_size), App.t(R.string.home_cursor_size_help), sizeValue, v -> {
                if (!uiAlive()) return;
                int next = Pointer.SIZES[0];
                for (int i = 0; i < Pointer.SIZES.length - 1; i++) if (Pointer.SIZES[i] == Pointer.size()) next = Pointer.SIZES[i + 1];
                App.prefs.edit().putInt("cursorSize", next).apply();
                sizeValue.setText(next + "%");
            }));
            sizeValue.setText(Pointer.size() + "%");
            sizeValue.setTextColor(TEXT);
        }
        secBox.addView(settingRow(R.drawable.ic_info, App.t(R.string.home_warp_log), App.t(R.string.home_warp_log_help), null, v -> warpLog()));

        section(App.t(R.string.home_your_data), R.drawable.ic_delete);
        List<Sites.Site> favs = Sites.favorites();
        secBox.addView(settingRow(R.drawable.ic_heart, App.t(R.string.home_clear_favorites), App.t(favs.size() == 1 ? R.string.home_sites_one : R.string.home_sites_many, favs.size()), null, v -> confirmClearFavorites(favs.size())));
        int seen = History.list().size();
        secBox.addView(settingRow(R.drawable.ic_p_replay, App.t(R.string.home_clear_history), App.t(seen == 1 ? R.string.home_history_count_one : R.string.home_history_count_many, seen), null, v ->
            confirm(App.t(R.string.home_clear_history_title), App.t(R.string.home_clear_history_msg), App.t(R.string.home_clear), () -> { History.save(new ArrayList<>()); rebuild(); toast(App.t(R.string.home_history_cleared)); })));
        int searched = SearchActivity.recent().size();
        secBox.addView(settingRow(R.drawable.ic_search, App.t(R.string.home_clear_searches), App.t(R.string.home_searches_count, searched), null, v ->
            confirm(App.t(R.string.home_clear_searches) + "?", App.t(R.string.home_clear_searches_msg), App.t(R.string.home_clear), () -> { App.prefs.edit().remove("searches").apply(); rebuild(); toast(App.t(R.string.home_searches_cleared)); })));
        int watched = Iptv.history().size();
        secBox.addView(settingRow(R.drawable.ic_live, App.t(R.string.home_clear_iptv_history), App.t(watched == 1 ? R.string.home_iptv_history_count_one : R.string.home_iptv_history_count_many, watched), null, v ->
            confirm(App.t(R.string.home_clear_iptv_history_title), App.t(R.string.home_clear_iptv_history_msg), App.t(R.string.home_clear), () -> { App.prefs.edit().remove("iptvhist").apply(); rebuild(); toast(App.t(R.string.home_iptv_history_cleared)); })));
        secBox.addView(settingRow(R.drawable.ic_language, App.t(R.string.home_clear_web), App.t(R.string.home_clear_web_help), null, v ->
            confirm(App.t(R.string.home_clear_web) + "?", App.t(R.string.home_clear_web_help), App.t(R.string.home_clear), this::clearWebData)));
        int listed = Catalog.mine().size();
        secBox.addView(settingRow(R.drawable.ic_movie, App.t(R.string.home_clear_mylist), App.t(listed == 1 ? R.string.home_titles_one : R.string.home_titles_many, listed), null, v ->
            confirm(App.t(R.string.home_clear_mylist_title), App.t(R.string.home_clear_mylist_msg, listed), App.t(R.string.home_clear), () -> { App.prefs.edit().remove("mylist").apply(); rebuild(); toast(App.t(R.string.home_mylist_cleared)); })));

        section("IPTV", R.drawable.ic_live);
        if (Iptv.adultAvailable()) {
            TextView adultValue = new TextView(this);
            secBox.addView(settingRow(R.drawable.ic_p_lock, App.t(R.string.home_adult), App.t(R.string.home_adult_help), adultValue, v -> {
                if (!uiAlive()) return;
                App.prefs.edit().putBoolean("adult", !Iptv.adultOn()).apply();
                rebuild();
            }));
            adultValue.setText(App.t(Iptv.adultOn() ? R.string.home_on : R.string.home_off));
            adultValue.setTextColor(Iptv.adultOn() ? GREEN : MUTED);
        }
        secBox.addView(settingRow(R.drawable.ic_add, App.t(R.string.home_add_playlist_title), App.t(R.string.home_add_playlist_help), null, v -> addPlaylistDialog()));
        for (String url : Iptv.mine()) {
            int n = Iptv.parse(Iptv.read(Iptv.mineFile(url)), false).size();
            String name = Iptv.playlistName(url);
            secBox.addView(settingRow(R.drawable.ic_live, name, App.t(n == 1 ? R.string.home_playlist_channels_one : R.string.home_playlist_channels_many, n), null, v ->
                confirm(App.t(R.string.home_remove_playlist_title), name, App.t(R.string.home_remove), () -> { Iptv.removePlaylist(url); rebuild(); toast(App.t(R.string.home_playlist_removed)); })));
        }
        TextView deadValue = new TextView(this);
        secBox.addView(settingRow(R.drawable.ic_p_close, App.t(R.string.home_hide_offline), App.t(R.string.home_hide_offline_help), deadValue, v -> {
            if (!uiAlive()) return;
            App.prefs.edit().putBoolean("hideDead", !Iptv.hideDead()).apply();
            rebuild();
        }));
        deadValue.setText(App.t(Iptv.hideDead() ? R.string.home_on : R.string.home_off));
        deadValue.setTextColor(Iptv.hideDead() ? GREEN : MUTED);
        secBox.addView(settingRow(R.drawable.ic_refresh, App.t(R.string.home_check_channels), Iptv.sweeping ? App.t(R.string.home_checking_progress, Iptv.sweepDone, Iptv.sweepTotal) : App.t(R.string.home_offline_now, Iptv.deadCount()), null, v -> {
            if (!uiAlive()) return;
            if (Iptv.sweeping) { toast(App.t(R.string.home_already_checking)); return; }
            Iptv.health.clear();
            toast(App.t(R.string.home_checking_background));
            Iptv.sweep();
        }));
        secBox.addView(settingRow(R.drawable.ic_download, App.t(R.string.home_refresh_iptv), App.t(R.string.home_refresh_iptv_help), null, v -> {
            toast(App.t(R.string.home_downloading_channels));
            App.io.execute(() -> {
                boolean ok = Iptv.refresh();
                runOnUiThread(() -> {
                    if (!uiAlive()) return;
                    toast(App.t(ok ? R.string.home_channels_updated : R.string.home_github_offline_warp));
                });
            });
        }));

        section(App.t(R.string.home_player), R.drawable.ic_pb_play);
        TextView subValue = new TextView(this);
        secBox.addView(settingRow(R.drawable.ic_p_subs, App.t(R.string.home_subtitles), App.t(R.string.home_subtitles_help), subValue, v ->
            Subs.panel(this, false, () -> { if (uiAlive() && subValue.isAttachedToWindow()) subValue.setText(Subs.sizeLabel() + " \u00B7 " + Subs.offsetLabel()); }, this::rebuild)));
        subValue.setText(Subs.sizeLabel() + " \u00B7 " + Subs.offsetLabel());
        subValue.setTextColor(Subs.size() == 100 && Subs.offset() == 0 && Subs.background() == 50 && Subs.colorIndex() == 0 ? MUTED : GREEN);
        TextView qualityValue = new TextView(this);
        int cap = App.prefs.getInt("maxQuality", 0);
        secBox.addView(settingRow(R.drawable.ic_p_quality, App.t(R.string.home_max_quality), App.t(R.string.home_max_quality_help), qualityValue, v -> qualityDialog()));
        qualityValue.setText(cap == 0 ? App.t(R.string.home_auto_value, PlayerActivity.heightLabel(PlayerActivity.autoMaxHeight(this))) : PlayerActivity.heightLabel(cap));
        qualityValue.setTextColor(cap == 0 ? MUTED : GREEN);
        TextView audioValue = new TextView(this);
        secBox.addView(settingRow(R.drawable.ic_p_audio, App.t(R.string.home_audio_language), App.t(R.string.home_audio_language_help), audioValue, v -> audioLanguageDialog()));
        audioValue.setText(audioLanguageName(App.prefs.getString("audioLang", "")));
        audioValue.setTextColor(App.prefs.getString("audioLang", "").isEmpty() ? MUTED : GREEN);
        if (!App.tv) {   // a TV has no touch
            TextView swipeValue = new TextView(this);
            secBox.addView(settingRow(R.drawable.ic_p_sun, App.t(R.string.home_swipe_controls), App.t(R.string.home_swipe_controls_help), swipeValue, v -> {
                if (!uiAlive()) return;
                App.prefs.edit().putBoolean("swipeControls", !PlayerActivity.swipeOn()).apply();
                rebuild();
            }));
            swipeValue.setText(App.t(PlayerActivity.swipeOn() ? R.string.home_on : R.string.home_off));
            swipeValue.setTextColor(PlayerActivity.swipeOn() ? GREEN : MUTED);
        }
        TextView boostValue = new TextView(this);
        secBox.addView(settingRow(R.drawable.ic_p_volume, App.t(R.string.home_volume_boost), App.t(R.string.home_volume_boost_help), boostValue, v -> audioPanel()));
        boostValue.setText(PlayerActivity.boostLabel(PlayerActivity.boostDb()));
        boostValue.setTextColor(PlayerActivity.boostDb() == 0 ? MUTED : GREEN);
        TextView voiceValue = new TextView(this);
        secBox.addView(settingRow(R.drawable.ic_p_voice, App.t(R.string.home_dialog_boost), App.t(R.string.home_dialog_boost_help), voiceValue, v -> audioPanel()));
        voiceValue.setText(PlayerActivity.dialogLevel() == 0 ? App.t(R.string.home_off) : String.valueOf(PlayerActivity.dialogLevel()));
        voiceValue.setTextColor(PlayerActivity.dialogLevel() == 0 ? MUTED : GREEN);
        TextView autoSub = new TextView(this);
        secBox.addView(settingRow(R.drawable.ic_p_language, App.t(R.string.home_auto_subs), App.t(R.string.home_auto_subs_help, Subs.language(Subs.preferred())), autoSub, v -> {
            if (!uiAlive()) return;
            App.prefs.edit().putBoolean("subAuto", !Subs.auto()).apply();
            rebuild();
        }));
        autoSub.setText(App.t(Subs.auto() ? R.string.home_on : R.string.home_off));
        autoSub.setTextColor(Subs.auto() ? GREEN : MUTED);
        TextView addonValue = new TextView(this);
        secBox.addView(settingRow(R.drawable.ic_p_subs, App.t(R.string.subs_addon), App.t(R.string.subs_addon_help), addonValue, v ->
            Subs.editAddonUrl(this, u -> { if (!uiAlive()) return; App.prefs.edit().putString("subAddonUrl", u).apply(); rebuild(); })));
        addonValue.setText(Subs.addonLabel());
        addonValue.setTextColor(Subs.addonUrl().isEmpty() ? MUTED : GREEN);
        TextView autoSkip = new TextView(this);
        boolean skipOn = App.prefs.getBoolean("autoSkip", false);
        secBox.addView(settingRow(R.drawable.ic_p_next, App.t(R.string.home_auto_skip), App.t(R.string.home_auto_skip_help), autoSkip, v -> {
            if (!uiAlive()) return;
            App.prefs.edit().putBoolean("autoSkip", !skipOn).apply();
            rebuild();
        }));
        autoSkip.setText(App.t(skipOn ? R.string.home_on : R.string.home_off));
        autoSkip.setTextColor(skipOn ? GREEN : MUTED);
        TextView simklValue = new TextView(this);
        secBox.addView(settingRow(R.drawable.ic_movie, "Simkl", App.t(R.string.home_simkl_help), simklValue, v -> {
            if (Simkl.signedIn()) confirm(App.t(R.string.home_simkl_disconnect_title), App.t(R.string.home_simkl_disconnect_msg), App.t(R.string.home_disconnect), () -> { Simkl.signOut(); rebuild(); });
            else simklDialog();
        }));
        simklValue.setText(App.t(Simkl.signedIn() ? R.string.home_connected : R.string.home_connect));
        simklValue.setTextColor(Simkl.signedIn() ? GREEN : ACCENT);
        TextView ppValue = new TextView(this);
        secBox.addView(settingRow(R.drawable.ic_tv, "PunchPlay", App.t(R.string.punchplay_help), ppValue, v -> {
            if (PunchPlay.signedIn()) confirm(App.t(R.string.punchplay_disconnect_title), App.t(R.string.punchplay_disconnect_msg), App.t(R.string.home_disconnect), () -> { PunchPlay.signOut(); rebuild(); });
            else punchPlayDialog();
        }));
        ppValue.setText(App.t(PunchPlay.signedIn() ? R.string.home_connected : R.string.home_connect));
        ppValue.setTextColor(PunchPlay.signedIn() ? GREEN : ACCENT);
        // a tracker with no client id yet (not registered) has no row
        TextView traktValue = new TextView(this);
        if (!Trakt.CLIENT_ID.isEmpty()) secBox.addView(settingRow(R.drawable.ic_movie, "Trakt", App.t(R.string.trakt_help), traktValue, v -> {
            if (Trakt.signedIn()) confirm(App.t(R.string.trakt_disconnect_title), App.t(R.string.trakt_disconnect_msg), App.t(R.string.home_disconnect), () -> { Trakt.signOut(); rebuild(); });
            else traktDialog();
        }));
        traktValue.setText(App.t(Trakt.signedIn() ? R.string.home_connected : R.string.home_connect));
        traktValue.setTextColor(Trakt.signedIn() ? GREEN : ACCENT);
        TextView aniValue = new TextView(this);
        if (!AniList.CLIENT_ID.isEmpty()) secBox.addView(settingRow(R.drawable.ic_movie, "AniList", App.t(R.string.anilist_help), aniValue, v -> {
            if (AniList.signedIn()) confirm(App.t(R.string.anilist_disconnect_title), App.t(R.string.anilist_disconnect_msg), App.t(R.string.home_disconnect), () -> { AniList.signOut(); rebuild(); });
            else signIn(AniList.LOGIN, AniList.REDIRECT, REQ_ANILIST);
        }));
        aniValue.setText(App.t(AniList.signedIn() ? R.string.home_connected : R.string.home_connect));
        aniValue.setTextColor(AniList.signedIn() ? GREEN : ACCENT);
        TextView malValue = new TextView(this);
        if (!Mal.CLIENT_ID.isEmpty()) secBox.addView(settingRow(R.drawable.ic_movie, "MyAnimeList", App.t(R.string.mal_help), malValue, v -> {
            if (Mal.signedIn()) confirm(App.t(R.string.mal_disconnect_title), App.t(R.string.mal_disconnect_msg), App.t(R.string.home_disconnect), () -> { Mal.signOut(); rebuild(); });
            else signIn(Mal.loginUrl(), Mal.REDIRECT, REQ_MAL);
        }));
        malValue.setText(App.t(Mal.signedIn() ? R.string.home_connected : R.string.home_connect));
        malValue.setTextColor(Mal.signedIn() ? GREEN : ACCENT);

        section(App.t(R.string.dl_title), R.drawable.ic_download);
        TextView dlValue = new TextView(this);
        secBox.addView(settingRow(R.drawable.ic_download, App.t(R.string.dl_open_settings), App.t(R.string.dl_open_help), dlValue, v -> startActivity(new Intent(this, DownloadsActivity.class))));
        int dlRunning = Downloads.active();
        dlValue.setText(dlRunning > 0 ? App.t(R.string.dl_active_count, dlRunning) : String.valueOf(Downloads.list().size()));
        dlValue.setTextColor(dlRunning > 0 ? GREEN : MUTED);
        TextView connValue = new TextView(this);
        secBox.addView(settingRow(R.drawable.ic_p_speed, App.t(R.string.dl_connections), App.t(R.string.dl_connections_help), connValue, v -> connectionsPanel()));
        connValue.setText(String.valueOf(Downloads.connections()));
        connValue.setTextColor(TEXT);
        TextView folderValue = new TextView(this);
        secBox.addView(settingRow(R.drawable.ic_folder, App.t(R.string.dl_folder), App.t(R.string.dl_folder_help), folderValue, v -> folderDialog()));
        folderValue.setText(Downloads.folderPath());
        folderValue.setTextColor(TEXT);

        section(App.t(R.string.home_updates), R.drawable.ic_refresh);
        String newer = Update.latest();
        TextView updValue = new TextView(this);
        secBox.addView(settingRow(R.drawable.ic_refresh, App.t(R.string.home_check_updates), App.t(R.string.home_check_updates_help, Update.installed()), updValue, v -> checkUpdate(updValue)));
        updValue.setText(newer.isEmpty() ? App.t(R.string.home_up_to_date) : App.t(R.string.home_version_available, newer));
        updValue.setTextColor(newer.isEmpty() ? MUTED : GREEN);
        TextView autoValue = new TextView(this);
        secBox.addView(settingRow(R.drawable.ic_p_restart, App.t(R.string.home_check_at_start), App.t(R.string.home_check_at_start_help), autoValue, v -> {
            if (!uiAlive()) return;
            App.prefs.edit().putBoolean("updateCheck", !Update.auto()).apply();
            rebuild();
        }));
        autoValue.setText(App.t(Update.auto() ? R.string.home_on : R.string.home_off));
        autoValue.setTextColor(Update.auto() ? GREEN : MUTED);

        section(App.t(R.string.home_sites), R.drawable.ic_language);
        secBox.addView(settingRow(R.drawable.ic_add, App.t(R.string.home_add_site), App.t(R.string.home_add_site_help), null, v -> addSiteDialog()));
        secBox.addView(settingRow(R.drawable.ic_code, "Impor website Cloudstream", "Baca plugins.json, ambil domain dari iconUrl, lalu pilih website yang ingin ditambahkan ke StreamHub.", null, v -> CloudstreamImport.show(this)));
        secBox.addView(settingRow(R.drawable.ic_folder, "Kelola website", "Sembunyikan website, atur urutan, dan kendalikan kategori adult.", null, v -> manageWebsites()));
        secBox.addView(settingRow(R.drawable.ic_code, "Backup website ke GitHub", "Sinkronkan daftar website antara HP dan PC melalui repo Private streamhub-websites.", null, v -> GitHubSync.panel(this)));
        TextView catsValue = new TextView(this);
        secBox.addView(settingRow(R.drawable.ic_movie, App.t(R.string.home_loading_screen), App.t(R.string.home_loading_screen_help), catsValue, v -> {
            if (!uiAlive()) return;
            App.prefs.edit().putBoolean("cats", !App.prefs.getBoolean("cats", false)).apply();
            GifView.prefetch();
            rebuild();
        }));
        boolean cats = App.prefs.getBoolean("cats", false);
        catsValue.setText(App.t(cats ? R.string.home_loading_cats : R.string.home_loading_spinner));
        catsValue.setTextColor(cats ? GREEN : MUTED);
        secBox.addView(settingRow(R.drawable.ic_refresh, App.t(R.string.sources_refresh), App.t(R.string.sources_refresh_help), null, v -> {
            toast(App.t(R.string.sources_checking));
            App.io.execute(() -> {
                boolean changed = Sources.refresh(null);
                runOnUiThread(() -> {
                    if (!uiAlive()) return;
                    toast(App.t(changed ? R.string.sources_updated : R.string.sources_current));
                    if (changed && tab == SETTINGS) build();
                });
            });
        }));

        // Which build is this? (the TV and phone APKs share a package, so say it on screen)
        String ver = "";
        try { ver = getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Exception ignored) { }
        section("PENGEMBANGAN STREAMHUB", R.drawable.ic_code, true);
        View why = note("StreamHub dikembangkan secara independen. Kode sumber, pembaruan, dan pelaporan masalah tersedia di repositori resmi.");
        why.setPadding(u(52, 50), 0, dp(14), dp(8));
        why.setVisibility(secOpen ? View.VISIBLE : View.GONE);
        secBox.addView(why);
        secBox.addView(settingRow(R.drawable.ic_code, "GitHub StreamHub", "github.com/untuksrt5git/StreamHub", null, v -> openLink("https://github.com/untuksrt5git/StreamHub")));

        section(App.t(R.string.home_about), R.drawable.ic_info, true);
        secBox.addView(settingRow(R.drawable.ic_language, App.t(R.string.home_about_site), "github.com/untuksrt5git/StreamHub", null, v -> openLink("https://github.com/untuksrt5git/StreamHub")));
        secBox.addView(settingRow(R.drawable.ic_code, App.t(R.string.home_about_source), "github.com/untuksrt5git/StreamHub", null, v -> openLink("https://github.com/untuksrt5git/StreamHub")));
        secBox.addView(settingRow(R.drawable.ic_info, App.t(R.string.home_about_bug), "github.com/untuksrt5git/StreamHub/issues", null, v -> openLink("https://github.com/untuksrt5git/StreamHub/issues")));
        TextView about = text(App.t(App.tv ? R.string.home_about_tv : R.string.home_about_phone, ver), sp(12, 11), MUTED, false);
        about.setPadding(u(52, 50), dp(6), dp(14), dp(12));
        about.setVisibility(secOpen ? View.VISIBLE : View.GONE);
        secBox.addView(about);
        secOpen = true;
        updateChips();
    }

    /** Settings, Downloads: how many connections a download uses (1-8). */
    void connectionsPanel() {
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        List<Runnable> refresh = new ArrayList<>();
        Runnable after = () -> { for (Runnable r : refresh) r.run(); };
        Subs.row(this, body, refresh, App.t(R.string.dl_connections), () -> String.valueOf(Downloads.connections()),
            by -> App.prefs.edit().putInt("dlConns", Math.max(1, Math.min(Downloads.MAX_CONNS, Downloads.connections() + by))).apply(), after);
        Subs.show(this, App.t(R.string.dl_connections_title), body, App.t(R.string.dl_connections_help), () -> { App.prefs.edit().remove("dlConns").apply(); after.run(); }, this::rebuild);
    }

    /** Settings, Downloads: the folder (under Download, Movies or Documents): a preset, or one of your own. */
    void folderDialog() {
        Subs.pickFolder(this, this::rebuild);
    }

    /** Settings: Volume boost and Dialog boost, 0-20 each; every video starts with them. */
    void audioPanel() {
        PlayerActivity.audioPanel(this, PlayerActivity::boostDb, v -> { if (uiAlive()) App.prefs.edit().putInt("boost", v).apply(); },
            PlayerActivity::dialogLevel, v -> { if (uiAlive()) App.prefs.edit().putInt("dialogLevel", v).apply(); }, this::rebuild);
    }

    /** Whose movies and series lead Home: found by itself, picked from the countries we have lists for, or off. */
    void regionDialog() {
        final int requestTab = tab, requestBuild = built;
        List<String> codes = new ArrayList<>(), names = new ArrayList<>();
        for (String row : Catalog.LOCAL) codes.add(row.substring(0, 2));
        codes.sort(java.util.Comparator.comparing(c -> new java.util.Locale("", c).getDisplayCountry()));
        codes.add(0, "");
        codes.add(1, "-");
        for (String c : codes) names.add(c.isEmpty() ? App.t(R.string.warp_dns_auto) : c.equals("-") ? App.t(R.string.home_off) : new java.util.Locale("", c).getDisplayCountry());
        new AlertDialog.Builder(this).setTitle(App.t(R.string.home_region)).setItems(names.toArray(new String[0]), (d, i) -> {
            if (!requestUiAlive(requestTab, requestBuild)) return;
            App.prefs.edit().putString("region", codes.get(i)).apply();
            rebuild();
        }).show();
    }

    void qualityDialog() {
        final int requestTab = tab, requestBuild = built;
        int[] caps = PlayerActivity.QUALITY_CAPS;
        String[] names = new String[caps.length];
        for (int i = 0; i < caps.length; i++) names[i] = caps[i] == 0 ? App.t(R.string.home_auto_value, PlayerActivity.heightLabel(PlayerActivity.autoMaxHeight(this))) : PlayerActivity.heightLabel(caps[i]);
        new AlertDialog.Builder(this).setTitle(App.t(R.string.home_max_quality)).setItems(names, (d, i) -> {
            if (!requestUiAlive(requestTab, requestBuild)) return;
            App.prefs.edit().putInt("maxQuality", caps[i]).apply();
            rebuild();
        }).show();
    }

    // The languages dubs most often come in; the rest still work through the player's Audio button, which remembers its pick too
    static final String[] AUDIO_LANGS = {"en", "hi", "ta", "te", "ml", "kn", "bn", "mr", "es", "pt", "fr", "de", "it", "ru", "tr", "ar", "id", "ja", "ko", "zh"};

    static String audioLanguageName(String code) {
        return code.isEmpty() ? App.t(R.string.home_auto_value, new java.util.Locale(java.util.Locale.getDefault().getLanguage()).getDisplayLanguage())
            : code.equals(PlayerActivity.ORIGINAL) ? App.t(R.string.home_audio_original) : new java.util.Locale(code).getDisplayLanguage();
    }

    /** The audio language every video starts in when it has it (the same choice the player's Audio button remembers). */
    void audioLanguageDialog() {
        final int requestTab = tab, requestBuild = built;
        List<String> codes = new ArrayList<>(java.util.Arrays.asList("", PlayerActivity.ORIGINAL));
        codes.addAll(java.util.Arrays.asList(AUDIO_LANGS));
        String now = App.prefs.getString("audioLang", "");
        if (!codes.contains(now)) codes.add(2, now);   // a language picked in the player that is not in the list
        String[] names = new String[codes.size()];
        for (int i = 0; i < names.length; i++) names[i] = audioLanguageName(codes.get(i)) + (codes.get(i).equals(now) ? "  \u2713" : "");
        new AlertDialog.Builder(this).setTitle(App.t(R.string.home_audio_language)).setItems(names, (d, i) -> {
            if (!requestUiAlive(requestTab, requestBuild)) return;
            App.prefs.edit().putString("audioLang", codes.get(i)).apply();
            rebuild();
        }).show();
    }

    /** Shows a code to enter at simkl.com/pin (where you can also make the free account) and waits for it. */
    void simklDialog() {
        final android.os.Handler pollHandler = pollingHandler();
        TextView steps = text(App.t(R.string.home_getting_code), sp(17, 15), TEXT, false), code = text("", sp(40, 32), TEXT, true);
        code.setLetterSpacing(0.15f);
        code.setPadding(0, dp(14), 0, dp(6));
        AlertDialog d = new AlertDialog.Builder(this).setTitle(App.t(R.string.home_connect_simkl)).setView(WebActivity.box(this, steps, code)).setNegativeButton(android.R.string.cancel, null).create();
        boolean[] open = {true};
        d.setOnDismissListener(x -> { open[0] = false; stopPolling(pollHandler); });
        d.show();
        App.io.execute(() -> {
            Simkl.Code c = Simkl.newCode();
            runOnUiThread(() -> {
                if (!uiAlive() || !open[0]) { stopPolling(pollHandler); return; }
                if (c == null) { stopPolling(pollHandler); steps.setText(App.t(R.string.home_simkl_offline)); return; }
                steps.setText(App.t(R.string.home_simkl_steps, c.page.replaceFirst("^https?://", "")));
                code.setText(c.user);
                waitForSimkl(c, safePollSeconds(c.interval), d, open, steps, pollHandler);
            });
        });
    }

    void waitForSimkl(Simkl.Code c, int every, AlertDialog d, boolean[] open, TextView steps, android.os.Handler pollHandler) {
        if (!uiAlive() || !open[0]) { stopPolling(pollHandler); return; }
        pollHandler.postDelayed(() -> {
            if (!uiAlive() || !open[0]) { stopPolling(pollHandler); return; }
            App.io.execute(() -> {
                String r = Simkl.check(c);
                runOnUiThread(() -> {
                    if (!uiAlive() || !open[0]) { stopPolling(pollHandler); return; }
                    switch (r) {
                        case "ok": d.dismiss(); toast(App.t(R.string.home_simkl_connected)); if (uiAlive()) rebuild(); break;
                        case "expired": stopPolling(pollHandler); steps.setText(App.t(R.string.home_simkl_expired)); break;
                        case "error": stopPolling(pollHandler); steps.setText(App.t(R.string.home_simkl_refused)); break;
                        default: waitForSimkl(c, safePollSeconds(r.equals("slow") ? every + 5 : every), d, open, steps, pollHandler);
                    }
                });
            });
        }, safePollSeconds(every) * 1000L);
    }

    /** Shows a code to enter at trakt.tv/activate (where you can also make the free account) and waits for it, as for Simkl. */
    void traktDialog() {
        final android.os.Handler pollHandler = pollingHandler();
        TextView steps = text(App.t(R.string.home_getting_code), sp(17, 15), TEXT, false), code = text("", sp(40, 32), TEXT, true);
        code.setLetterSpacing(0.15f);
        code.setPadding(0, dp(14), 0, dp(6));
        AlertDialog d = new AlertDialog.Builder(this).setTitle(App.t(R.string.trakt_connect)).setView(WebActivity.box(this, steps, code)).setNegativeButton(android.R.string.cancel, null).create();
        boolean[] open = {true};
        d.setOnDismissListener(x -> { open[0] = false; stopPolling(pollHandler); });
        d.show();
        App.io.execute(() -> {
            Trakt.Code c = Trakt.newCode();
            runOnUiThread(() -> {
                if (!uiAlive() || !open[0]) { stopPolling(pollHandler); return; }
                if (c == null) { stopPolling(pollHandler); steps.setText(App.t(R.string.trakt_offline)); return; }
                steps.setText(App.t(R.string.home_simkl_steps, c.page.replaceFirst("^https?://", "")));
                code.setText(c.user);
                int[] every = {safePollSeconds(c.interval)};
                Runnable[] poll = new Runnable[1];
                poll[0] = () -> {
                    if (!uiAlive() || !open[0]) { stopPolling(pollHandler); return; }
                    App.io.execute(() -> {
                        String r = Trakt.check(c);
                        runOnUiThread(() -> {
                            if (!uiAlive() || !open[0]) { stopPolling(pollHandler); return; }
                            switch (r) {
                                case "ok": d.dismiss(); toast(App.t(R.string.trakt_connected)); if (uiAlive()) rebuild(); break;
                                case "expired": stopPolling(pollHandler); steps.setText(App.t(R.string.trakt_expired)); break;
                                case "error": stopPolling(pollHandler); steps.setText(App.t(R.string.trakt_refused)); break;
                                default: if (r.equals("slow")) every[0] = safePollSeconds(every[0] + 5); pollHandler.postDelayed(poll[0], every[0] * 1000L);
                            }
                        });
                    });
                };
                pollHandler.postDelayed(poll[0], every[0] * 1000L);
            });
        });
    }

    /** Shows a code to enter at punchplay.tv/link (where you can also make the free account) and waits for it, as for Simkl. */
    void punchPlayDialog() {
        final android.os.Handler pollHandler = pollingHandler();
        TextView steps = text(App.t(R.string.home_getting_code), sp(17, 15), TEXT, false), code = text("", sp(40, 32), TEXT, true);
        code.setLetterSpacing(0.15f);
        code.setPadding(0, dp(14), 0, dp(6));
        AlertDialog d = new AlertDialog.Builder(this).setTitle(App.t(R.string.punchplay_connect)).setView(WebActivity.box(this, steps, code)).setNegativeButton(android.R.string.cancel, null).create();
        boolean[] open = {true};
        d.setOnDismissListener(x -> { open[0] = false; stopPolling(pollHandler); });
        d.show();
        App.io.execute(() -> {
            PunchPlay.Code c = PunchPlay.newCode();
            runOnUiThread(() -> {
                if (!uiAlive() || !open[0]) { stopPolling(pollHandler); return; }
                if (c == null) { stopPolling(pollHandler); steps.setText(App.t(R.string.punchplay_offline)); return; }
                steps.setText(App.t(R.string.home_simkl_steps, c.page.replaceFirst("^https?://", "")));
                code.setText(c.user);
                Runnable[] poll = new Runnable[1];
                poll[0] = () -> {
                    if (!uiAlive() || !open[0]) { stopPolling(pollHandler); return; }
                    App.io.execute(() -> {
                        String r = PunchPlay.check(c);
                        runOnUiThread(() -> {
                            if (!uiAlive() || !open[0]) { stopPolling(pollHandler); return; }
                            switch (r) {
                                case "ok": d.dismiss(); toast(App.t(R.string.punchplay_connected)); if (uiAlive()) rebuild(); break;
                                case "expired": stopPolling(pollHandler); steps.setText(App.t(R.string.punchplay_expired)); break;
                                case "error": stopPolling(pollHandler); steps.setText(App.t(R.string.punchplay_refused)); break;
                                default: pollHandler.postDelayed(poll[0], safePollSeconds(c.interval) * 1000L);
                            }
                        });
                    });
                };
                pollHandler.postDelayed(poll[0], safePollSeconds(c.interval) * 1000L);
            });
        });
    }

    /** Update `version`: what's new since this one, then Install runs `install`. */
    void whatsNew(String version, Runnable install) {
        String notes = Update.notes();
        new AlertDialog.Builder(this).setTitle(App.t(R.string.home_update_title, version))
            .setMessage((notes.isEmpty() ? "" : App.t(R.string.home_whats_new) + "\n\n" + notes + "\n\n") + App.t(R.string.home_update_ask, Update.installed()))
            .setPositiveButton(App.t(R.string.home_install), (d, w) -> install.run())
            .setNegativeButton(App.t(R.string.home_later), null).show();
    }

    /** The WARP log in a scrolling box, with Share and Copy. */
    void warpLog() {
        String log = Warp.logText();
        TextView body = text(log, sp(13, 12), TEXT, false);
        body.setTypeface(android.graphics.Typeface.MONOSPACE);
        body.setPadding(dp(20), dp(8), dp(20), dp(8));
        android.widget.ScrollView sc = new android.widget.ScrollView(this);
        sc.addView(body);
        new AlertDialog.Builder(this).setTitle(App.t(R.string.home_warp_log)).setView(sc)
            .setPositiveButton(App.t(R.string.home_share), (d, w) -> {
                try {
                    startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, log), App.t(R.string.home_share_warp_log)));
                } catch (android.content.ActivityNotFoundException e) {
                    toast(App.t(R.string.home_no_share_app));
                }
            })
            .setNeutralButton(android.R.string.copy, (d, w) -> {
                ((android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(android.content.ClipData.newPlainText("WARP log", log));
                toast(App.t(R.string.home_copied));
            })
            .setNegativeButton(App.t(R.string.home_close), null).show();
    }

    /** Settings: ask GitHub now, then offer the install. */
    void checkUpdate(TextView value) {
        if (!uiAlive() || value == null || !value.isAttachedToWindow()) return;
        final int requestTab = tab, requestBuild = built;
        value.setText(App.t(R.string.home_checking));
        App.io.execute(() -> {
            boolean ok = Update.check();
            runOnUiThread(() -> {
                if (!requestUiAlive(requestTab, requestBuild) || !value.isAttachedToWindow()) return;
                String v = Update.latest();
                if (!ok) { value.setText(App.t(R.string.home_github_offline)); toast(App.t(R.string.home_github_offline_warp)); return; }
                if (v.isEmpty()) { value.setText(App.t(R.string.home_up_to_date)); toast(App.t(R.string.home_is_latest, Update.installed())); return; }
                value.setText(App.t(R.string.home_version_available, v));
                whatsNew(v, () -> {
                    if (requestUiAlive(requestTab, requestBuild) && value.isAttachedToWindow())
                        Update.install(status -> {
                            if (requestUiAlive(requestTab, requestBuild) && value.isAttachedToWindow())
                                value.setText(status);
                        });
                });
            });
        });
    }

    TextView warpValue, adValue;

    /** A full-width settings row: title and a line of help on the left, current state on the right. */
    static final java.util.Set<String> openSections = new java.util.HashSet<>();
    static String focusSection;
    boolean secOpen = true;   // whether the rows being added now are shown

    /** A Settings group: one line that opens and closes its rows, so the tab starts as a short list. */
    void section(String title, int icon) {
        section(title, icon, false);
    }

    /** `fixed`: always open, its heading is a label and not a switch (Donate, About). */
    void section(String title, int icon, boolean fixed) {
        secOpen = fixed || openSections.contains(title);
        secBox = new LinearLayout(this);   // one card per group: its heading, then its rows with a hairline between them
        secBox.setOrientation(LinearLayout.VERTICAL);
        secBox.setBackground(rounded(CARD, dp(14)));
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-1, -2);
        bl.bottomMargin = dp(5);
        col.addView(secBox, bl);
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(u(16, 14), u(8, 8), u(18, 16), u(8, 8));
        ImageView ic = new ImageView(this);
        ic.setImageResource(icon);
        ic.setColorFilter(secOpen ? ACCENT : MUTED);
        LinearLayout.LayoutParams il = new LinearLayout.LayoutParams(dp(22), dp(22));
        il.rightMargin = dp(14);
        row.addView(ic, il);
        row.addView(text(title, sp(15, 14), TEXT, true), new LinearLayout.LayoutParams(0, -2, 1));
        secBox.addView(row);
        if (fixed) return;
        row.addView(text(secOpen ? "\u2212" : "+", sp(20, 19), MUTED, false));
        row.setBackground(rounded(0, dp(14)));
        focusable(row, dp(14));
        row.setOnClickListener(v -> {
            if (!openSections.remove(title)) openSections.add(title);
            focusSection = title;
            skipFocus = true;   // focus stays on this line, not back at the top
            build();
            skipFocus = false;
        });
        if (firstCard == null) firstCard = row;
        if (App.tv && title.equals(focusSection)) {
            focusSection = null;
            final int expectedBuild = built;
            row.post(() -> { if (uiActive() && expectedBuild == built && row.isAttachedToWindow() && inside(row, col)) row.requestFocus(); });
        }
    }

    LinearLayout secBox;
    int rowIcon;   // the next setting row stands alone in its own card, with this icon

    /** A group of one: the setting itself is the card, nothing to open. */
    void single(int icon) {
        secOpen = true;
        rowIcon = icon;
        secBox = new LinearLayout(this);
        secBox.setOrientation(LinearLayout.VERTICAL);
        secBox.setBackground(rounded(CARD, dp(14)));
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-1, -2);
        bl.bottomMargin = dp(5);
        col.addView(secBox, bl);
    }

    /** A link: always the device's own browser, never the app's. A device with none (most TVs) shows the address to open elsewhere. */
    void openLink(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (android.content.ActivityNotFoundException e) {
            new AlertDialog.Builder(this).setMessage(url.replaceFirst("^https://", "")).setPositiveButton(android.R.string.ok, null).show();
        }
    }

    View settingRow(int icon, String title, String help, TextView value, View.OnClickListener click) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        boolean alone = rowIcon != 0;   // a card of its own: the icon it was given with single()
        row.setPadding(u(16, 14), u(alone ? 8 : 5, alone ? 8 : 5), u(18, 14), u(alone ? 8 : 5, alone ? 8 : 5));
        ImageView ic = new ImageView(this);   // every row: its icon, then the text (the text lines up under the section's own heading)
        ic.setImageResource(alone ? rowIcon : icon);
        ic.setColorFilter(MUTED);
        LinearLayout.LayoutParams il = new LinearLayout.LayoutParams(dp(22), dp(22));
        il.rightMargin = dp(14);
        row.addView(ic, il);
        rowIcon = 0;
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.addView(text(title, sp(14, 14), TEXT, true));
        TextView h = text(help, sp(11, 11), MUTED, false);
        h.setPadding(0, dp(1), 0, 0);
        h.setMaxLines(2);   // compact: a long help is cut after two lines
        h.setEllipsize(TextUtils.TruncateAt.END);
        left.addView(h);
        row.addView(left, new LinearLayout.LayoutParams(0, -2, 1));
        if (value != null) {
            value.setTextSize(sp(14, 13));
            value.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            value.setPadding(dp(12), 0, 0, 0);
            row.addView(value);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        row.setLayoutParams(lp);
        row.setBackground(rounded(0, dp(12)));
        focusable(row, dp(12));
        row.setOnClickListener(click);
        if (firstCard == null && secOpen) firstCard = row;
        // the row under a hairline that lines up with the text
        LinearLayout both = new LinearLayout(this);
        both.setOrientation(LinearLayout.VERTICAL);
        View line = new View(this);
        line.setBackgroundColor(0x14FFFFFF);
        LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(-1, 1);
        dl.setMargins(u(52, 50), 0, u(18, 14), 0);
        if (!alone) both.addView(line, dl);
        both.addView(row);
        both.setVisibility(secOpen ? View.VISIBLE : View.GONE);
        return both;
    }

    /** A poster with its name and year under it. The picture is the part that takes focus and clicks. */
    View posterCard(Catalog.Title t, int w) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setClipChildren(false);
        card.setLayoutParams(cardParams(w, 0));
        FrameLayout art = new FrameLayout(this);
        ImageView img = new ImageView(this);
        img.setScaleType(ImageView.ScaleType.CENTER_CROP);
        art.addView(img, new FrameLayout.LayoutParams(-1, -1));
        TextView letter = text(t.name.isEmpty() ? "?" : t.name.substring(0, 1).toUpperCase(), sp(40, 30), 0x55FFFFFF, true);
        letter.setGravity(Gravity.CENTER);
        art.addView(letter, new FrameLayout.LayoutParams(-1, -1));
        if (!t.poster.isEmpty()) loadImage(img, t.poster, letter, dp(w));
        if (kindBadges()) {
            TextView kind = text(App.t(t.anime ? R.string.home_tab_anime : t.series() ? R.string.home_kind_series : R.string.home_kind_movie), sp(11, 10), Color.WHITE, true);
            kind.setPadding(u(8, 6), u(3, 2), u(8, 6), u(3, 2));
            kind.setBackground(rounded(0xCC0E0C13, dp(6)));
            FrameLayout.LayoutParams kp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
            kp.setMargins(u(7, 5), u(7, 5), 0, 0);
            art.addView(kind, kp);
        }
        art.setBackground(rounded(colorFor(t.name), dp(10)));
        art.setClipToOutline(true);
        art.setContentDescription(t.name);
        art.setTag("t" + t.id);
        focusable(art, dp(10));
        art.setOnClickListener(v -> openTitle(t));
        art.setOnLongClickListener(v -> {
            toast(App.t(Catalog.toggleMine(t) ? R.string.home_added_mylist : R.string.home_removed_mylist));
            if (tab == 0 && tabs()) build();
            return true;
        });
        card.addView(art, new LinearLayout.LayoutParams(-1, dp(w * 3 / 2)));
        TextView name = text(t.name, 12, TEXT, false);
        name.setSingleLine();
        name.setEllipsize(TextUtils.TruncateAt.END);
        name.setPadding(dp(2), u(8, 6), dp(2), 0);
        card.addView(name);
        // always there, also empty, so every card in a row is the same height
        card.addView(text((t.year.isEmpty() ? "" : t.year) + (t.rating.isEmpty() ? "" : (t.year.isEmpty() ? "" : "    ") + "\u2605 " + t.rating), sp(11, 10), MUTED, false));
        ((TextView) card.getChildAt(2)).setPadding(dp(2), dp(1), dp(2), 0);
        if (firstCard == null) firstCard = art;
        return card;
    }

    /** Refreshes the WARP and ad block state shown on the Home chips and in Settings (whichever is on screen). */
    void updateChips() {
        if (!uiAlive()) return;
        // Icon and text share one colour: green = working, amber = starting, red = failed, grey = off
        String label, word;   // the chip's "WARP on" and Settings' "On"
        int color, icon = R.drawable.ic_shield;
        switch (Warp.state) {
            case ON: label = App.t(R.string.home_warp_on); word = App.t(R.string.home_on); color = GREEN; icon = R.drawable.ic_shield_check; break;
            case CONNECTING: label = App.t(R.string.home_warp_connecting); word = App.t(R.string.home_connecting); color = AMBER; break;
            case FAILED: label = App.t(R.string.home_warp_failed); word = App.t(R.string.home_failed_retry); color = ACCENT; break;
            default: label = App.t(R.string.home_warp_off); word = App.t(R.string.home_off); color = MUTED;
        }
        boolean ads = AdBlock.enabled();
        if (warpChip != null) {
            warpChip.setText("");   // the icon's colour says it; words would push the bar's other buttons off the screen
            warpChip.setTooltipText(label);
            warpChip.setContentDescription(label);
            iconize(warpChip, icon, color);
            warpChip.setCompoundDrawablePadding(0);
            if (App.tv) warpChip.setPadding(dp(12), dp(10), dp(12), dp(10));
        }
        if (warpValue != null) { warpValue.setText(word); warpValue.setTextColor(color); }
        if (adValue != null) { adValue.setText(App.t(ads ? R.string.home_on : R.string.home_off)); adValue.setTextColor(ads ? GREEN : MUTED); }
    }

    /** Puts a tinted icon in front of a chip's text and colours the text to match. */
    void iconize(TextView t, int res, int color) {
        android.graphics.drawable.Drawable d = getDrawable(res).mutate();
        int size = u(20, 17);
        d.setBounds(0, 0, size, size);
        d.setTint(color);
        t.setCompoundDrawablesRelative(d, null, null, null);
        t.setCompoundDrawablePadding(u(10, 7));
        t.setTextColor(color);
    }

    /** A round icon-only button (with a spoken label for screen readers). */
    ImageView iconButton(int res, String label, View.OnClickListener click) {
        ImageView b = new ImageView(this);
        b.setImageResource(res);
        b.setColorFilter(MUTED);
        b.setContentDescription(label);
        int pad = u(10, 8);
        b.setPadding(pad, pad, pad, pad);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(u(44, 36), u(44, 36));
        lp.topMargin = u(14, 6);
        b.setLayoutParams(lp);
        focusable(b, dp(22));
        b.setOnClickListener(click);
        return b;
    }

    TextView chip(View.OnClickListener click) {
        TextView t = text("", sp(15, 13), TEXT, true);
        t.setPadding(u(16, 12), u(9, 6), u(16, 12), u(9, 6));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.setMargins(0, dp(4), u(10, 6), dp(4));
        t.setLayoutParams(lp);
        focusable(t, dp(22));
        t.setOnClickListener(click);
        return t;
    }

    TextView heading(String s) {
        return heading(s, "");
    }

    /** A row's name, with what narrows it ("Movies  New", "TV  India") quieter beside it. */
    TextView heading(String s, String sub) {
        TextView t = text(s, sp(18, 16), TEXT, true);
        if (!sub.isEmpty()) {
            android.text.SpannableString both = new android.text.SpannableString(s + "   " + sub);
            both.setSpan(new android.text.style.ForegroundColorSpan(MUTED), s.length(), both.length(), 0);
            both.setSpan(new android.text.style.RelativeSizeSpan(0.82f), s.length(), both.length(), 0);
            t.setText(both);
        }
        t.setPadding(0, u(12, 10), 0, u(2, 4));   // a gap before the cards, also on a phone (tile grids have none of their own)
        return t;
    }

    LinearLayout row() {
        return row(col);
    }

    LinearLayout row(LinearLayout parent) {
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setClipToPadding(false);
        hs.setClipChildren(false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(-slack, 0, -slack, 0);
        hs.setLayoutParams(lp);
        hs.setPadding(slack, u(8, 3), slack, u(8, 3));
        LinearLayout row = new LinearLayout(this);
        row.setClipChildren(false);
        hs.addView(row);
        parent.addView(hs);
        return row;
    }

    /** Site cards in whole rows across the screen (4 on a TV, 2 on a phone) inside `into`. */
    class Grid {
        final LinearLayout into;
        final int cols, gap = dp(gapDp), cell;   // cell = card width in dp
        LinearLayout row;
        int inRow;

        /** Site cards: 4 across on a TV, 2 on a phone. */
        Grid(LinearLayout into) {
            this(into, App.tv ? 5 : 2);
            cardW = cell;
        }

        Grid(LinearLayout into, int cols) {
            this.into = into;
            this.cols = cols;
            int width = winW() - 2 * side;
            cell = (int) Math.floor((width - gap * (cols - 1)) / (float) cols / getResources().getDisplayMetrics().density) - 1;
        }

        /** The next card starts a fresh row (after a heading). */
        void breakRow() {
            row = null;
            inRow = 0;
        }

        void add(Sites.Site s) {
            add(siteCard(s, true));
        }

        /** Takes the card added last (the loading tile) out again, so the next card fills its place. */
        void remove(View card) {
            if (card.getParent() != row) return;
            row.removeView(card);
            if (--inRow == 0) { into.removeView(row); row = null; }
        }

        void add(View card) {
            if (row == null || inRow == cols) {
                row = new LinearLayout(Home.this);
                row.setClipChildren(false);
                into.setClipChildren(false);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
                lp.bottomMargin = gap;
                row.setLayoutParams(lp);
                into.addView(row);
                inRow = 0;
            }
            ((LinearLayout.LayoutParams) card.getLayoutParams()).setMargins(0, 0, inRow == cols - 1 ? 0 : gap, 0);
            row.addView(card);
            inRow++;
        }
    }

    View historyCard(History.Entry e) {
        FrameLayout card = new FrameLayout(this);
        card.setLayoutParams(cardParams(App.tv ? 168 : 190, App.tv ? 94 : 108));
        ImageView img = new ImageView(this);
        img.setScaleType(ImageView.ScaleType.CENTER_CROP);
        card.addView(img, new FrameLayout.LayoutParams(-1, -1));
        TextView letter = text(e.title.isEmpty() ? "?" : e.title.substring(0, 1).toUpperCase(), sp(44, 32), 0x55FFFFFF, true);
        letter.setGravity(Gravity.CENTER);
        card.addView(letter, new FrameLayout.LayoutParams(-1, -1));
        // Many streaming sites reject poster hotlinks unless the detail page is sent as Referer.
        if (!e.image.isEmpty()) loadImage(img, e.image, letter, dp(196), e.url);

        View shade = new View(this);
        shade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0x00000000, 0xE0000000}));
        card.addView(shade, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setPadding(u(12, 9), 0, u(12, 9), u(10, 7));
        TextView title = text(e.title, sp(14, 14), Color.WHITE, true);
        title.setMaxLines(App.tv ? 1 : 2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(title);
        long now = System.currentTimeMillis();   // under a minute reads "1 minute ago", not "0 minutes ago"
        String ago = DateUtils.getRelativeTimeSpanString(Math.min(e.time, now - 60000), now, DateUtils.MINUTE_IN_MILLIS).toString();
        info.addView(text((e.episode.isEmpty() ? "" : e.episode + "  ·  ") + e.site + "  ·  " + ago, 12, 0xFFD8D0E2, false));
        card.addView(info, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        if (e.pos > 0 && e.dur > 0) {   // how much is watched: the player carries on from there
            info.setPadding(u(12, 9), 0, u(12, 9), u(18, 14));
            float done = (float) Math.min(1.0, (double) e.pos / e.dur);
            LinearLayout track = new LinearLayout(this);
            track.setBackground(rounded(0x55FFFFFF, dp(2)));
            track.setClipToOutline(true);
            View fill = new View(this);
            fill.setBackgroundColor(ACCENT);
            track.addView(fill, new LinearLayout.LayoutParams(0, -1, done));
            track.addView(new View(this), new LinearLayout.LayoutParams(0, -1, 1 - done));
            FrameLayout.LayoutParams tp = new FrameLayout.LayoutParams(-1, dp(3), Gravity.BOTTOM);
            tp.setMargins(u(12, 9), 0, u(12, 9), u(9, 7));
            card.addView(track, tp);
        }

        card.setBackground(rounded(colorFor(e.site), dp(12)));
        card.setClipToOutline(true);
        card.setTag("h" + e.url);
        focusable(card, dp(12));
        // Resume: the episode's own page, with the backdrop up while the app presses play and hands over to the player
        card.setOnClickListener(v -> startActivity(WebActivity.open(this, e.site, e.siteUrl, e.url)
            .putExtra("play", true).putExtra("name", e.title).putExtra("historyCatalogId", e.catalogId)));
        card.setOnLongClickListener(v -> {
            new AlertDialog.Builder(this).setTitle(e.title)
                .setItems(new String[]{App.t(R.string.home_open_site_home, e.site), App.t(R.string.home_remove_continue)}, (d, i) -> {
                    if (i == 0) startActivity(WebActivity.open(this, e.site, e.siteUrl, e.siteUrl));
                    else { History.remove(e); build(); }
                }).show();
            return true;
        });
        if (firstCard == null) firstCard = card;
        return card;
    }

    View siteCard(Sites.Site s, boolean markFavorite) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setLayoutParams(cardParams(cardW, cardH));
        boolean compactSiteCard = !markFavorite && cardW <= 130;
        card.setPadding(u(16, 10), u(10, 6), u(16, 10), u(10, 6));
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        // Letter tile until (or unless) the site's icon loads
        FrameLayout tile = new FrameLayout(this);
        tile.setBackground(rounded(colorFor(s.name), dp(6)));
        TextView letter = text(s.name.isEmpty() ? "?" : s.name.substring(0, 1).toUpperCase(), sp(14, 12), 0xCCFFFFFF, true);
        letter.setGravity(Gravity.CENTER);
        tile.addView(letter, new FrameLayout.LayoutParams(-1, -1));
        ImageView icon = new ImageView(this);
        String siteUrl = s.url == null ? "" : s.url.trim();
        String host = "";
        try {
            Uri siteUri = Uri.parse(siteUrl);
            String scheme = siteUri.getScheme();
            String parsedHost = siteUri.getHost();
            if (("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                    && parsedHost != null && !parsedHost.trim().isEmpty()) host = parsedHost;
        } catch (RuntimeException ignored) { }
        tile.addView(icon, new FrameLayout.LayoutParams(-1, -1));
        if (!host.isEmpty())
            loadImage(icon, "https://www.google.com/s2/favicons?domain=" + Uri.encode(host) + "&sz=64", letter);
        top.addView(tile, new LinearLayout.LayoutParams(compactSiteCard ? dp(22) : u(26, 22), compactSiteCard ? dp(22) : u(26, 22)));
        TextView name = text(s.name, compactSiteCard ? sp(13, 11) : sp(17, 15), TEXT, true);
        if (markFavorite && Sites.isFavorite(s.url)) {
            android.text.SpannableString star = new android.text.SpannableString("\u2665  " + s.name);
            star.setSpan(new android.text.style.ForegroundColorSpan(ACCENT), 0, 1, 0);
            name.setText(star);
        }
        name.setSingleLine();
        name.setEllipsize(TextUtils.TruncateAt.END);
        name.setPadding(compactSiteCard ? dp(5) : u(10, 8), 0, 0, 0);
        if (!markFavorite) {
            name.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1f));
            top.addView(name);
            TextView grip = text("⠿", compactSiteCard ? sp(17, 15) : sp(19, 17), MUTED, true);
            grip.setGravity(Gravity.CENTER);
            grip.setContentDescription("Tekan dan tahan untuk mengatur urutan website");
            grip.setPadding(compactSiteCard ? dp(2) : dp(5), 0, 0, 0);
            top.addView(grip, new LinearLayout.LayoutParams(compactSiteCard ? dp(22) : dp(28), dp(30)));
            grip.setOnLongClickListener(v -> {
                android.content.ClipData data = android.content.ClipData.newPlainText("home-site-url", s.url);
                if (android.os.Build.VERSION.SDK_INT >= 24)
                    v.startDragAndDrop(data, new View.DragShadowBuilder(card), s.url, 0);
                else
                    v.startDrag(data, new View.DragShadowBuilder(card), s.url, 0);
                return true;
            });
        } else {
            top.addView(name);
        }
        card.addView(top);
        String siteHint = !s.indexFile.isEmpty() ? "Indeks lokal siap · " + host : (s.tags.isEmpty() ? host : s.tags);
        TextView tags = text(siteHint, compactSiteCard ? sp(10, 9) : sp(12, 11), MUTED, false);
        tags.setSingleLine();
        tags.setEllipsize(TextUtils.TruncateAt.END);
        tags.setPadding(0, u(6, 2), 0, 0);
        if (cardH < 70) { tags.setTextSize(sp(11, 10)); tags.setPadding(0, u(2, 1), 0, 0); }   // the slim card: smaller, close under the name
        if (cardH >= 52) card.addView(tags);

        GradientDrawable fill = rounded(picked(s) ? CARD_HI : CARD, dp(14));
        if (picked(s)) fill.setStroke(dp(2), ACCENT);   // the site Watch will use
        card.setBackground(fill);
        focusable(card, dp(14));
        card.setTag("s" + s.url);
        card.setOnClickListener(v -> openSite(s));
        if (!markFavorite) {
            card.setOnDragListener((v, event) -> {
                if (event.getAction() == android.view.DragEvent.ACTION_DRAG_ENTERED) {
                    card.setBackground(rounded(CARD_HI, dp(14)));
                } else if (event.getAction() == android.view.DragEvent.ACTION_DRAG_EXITED
                        || event.getAction() == android.view.DragEvent.ACTION_DRAG_ENDED) {
                    GradientDrawable normal = rounded(picked(s) ? CARD_HI : CARD, dp(14));
                    if (picked(s)) normal.setStroke(dp(2), ACCENT);
                    card.setBackground(normal);
                } else if (event.getAction() == android.view.DragEvent.ACTION_DROP) {
                    Object local = event.getLocalState();
                    if (local instanceof String) {
                        List<Sites.Site> ordered = WebsiteManager.ordered(Sites.favorites());
                        int from = -1, to = -1;
                        for (int i = 0; i < ordered.size(); i++) {
                            if (((String) local).equals(ordered.get(i).url)) from = i;
                            if (s.url.equals(ordered.get(i).url)) to = i;
                        }
                        if (from >= 0 && to >= 0 && from != to) {
                            Sites.Site moving = ordered.remove(from);
                            ordered.add(to, moving);
                            org.json.JSONArray saved = new org.json.JSONArray();
                            for (Sites.Site site : ordered) saved.put(site.url);
                            App.prefs.edit().putString("customSiteOrder", saved.toString()).apply();
                            build();
                        }
                    }
                }
                return true;
            });
        }
        // Hold OK (or press Menu) for: favorite, mirrors, remove
        card.setOnLongClickListener(v -> {
            List<String> items = new ArrayList<>();
            List<Runnable> actions = new ArrayList<>();
            items.add(App.t(Sites.isFavorite(s.url) ? R.string.home_remove_favorite : R.string.home_add_favorite));
            actions.add(() -> { Sites.toggleFavorite(s); build(); });
            File indexFile = new File(getFilesDir(), s.indexFile.isEmpty() ? WebsiteIndexer.fileName(CustomSites.id(s.url)) : s.indexFile);
            if (indexFile.exists()) {
                items.add("Lihat hasil indeks website");
                actions.add(() -> showSiteIndex(s));
            }
            items.add(indexFile.exists() ? "Pindai ulang website (HTML)" : "Pindai website (HTML)");
            actions.add(() -> CustomSites.add(this, s.url, message -> { toast(message); build(); }));
            items.add("Pindai katalog JavaScript");
            actions.add(() -> startActivity(new Intent(this, SiteScanActivity.class)
                .putExtra("url", s.currentUrl == null || s.currentUrl.isEmpty() ? s.url : s.currentUrl)
                .putExtra("name", s.name)
                .putExtra("siteId", CustomSites.id(s.url))
                .putExtra("indexFile", s.indexFile.isEmpty() ? WebsiteIndexer.fileName(CustomSites.id(s.url)) : s.indexFile)
                .putExtra("siteRootUrl", s.url)));
            for (String m : s.mirrors) {
                items.add(App.t(R.string.home_open_mirror, Uri.parse(m).getHost()));
                actions.add(() -> startActivity(WebActivity.open(this, s.name, m, m)));
            }
            new AlertDialog.Builder(this).setTitle(s.name)
                .setItems(items.toArray(new String[0]), (d, i) -> actions.get(i).run()).show();
            return true;
        });
        if (firstCard == null) firstCard = card;
        return card;
    }

    /** Opens the local JSON index as a browsable list of pages found on the user's site. */
    /** Catalog built from locally indexed websites. Only one filtered page is attached at a time. */
    void indexedCatalogTab() {
        col.addView(heading("KATALOG VIDEO"));
        TextView intro = text("Pilih kelompok sumber atau jenis video. Katalog dibagi menjadi beberapa halaman agar ratusan kartu tidak dimuat sekaligus.", sp(14, 12), MUTED, false);
        intro.setPadding(0, 0, 0, dp(10));
        col.addView(intro);

        // Include the authoritative custom-site registry as well as favorites.
        // This prevents a valid JS index being hidden when the favorite entry is stale.
        Map<String, Sites.Site> registered = new java.util.LinkedHashMap<>();
        for (Sites.Site favorite : Sites.favorites()) registered.put(favorite.url, favorite);
        try {
            org.json.JSONObject registry = new org.json.JSONObject(Sources.read(new File(getFilesDir(), "custom-sites.json")));
            org.json.JSONArray entries = registry.optJSONArray("sites");
            for (int i = 0; entries != null && i < entries.length(); i++) {
                org.json.JSONObject entry = entries.optJSONObject(i);
                if (entry == null) continue;
                String url = entry.optString("url", "");
                if (!url.matches("(?i)^https?://.+")) continue;
                Sites.Site site = registered.get(url);
                if (site == null) site = new Sites.Site();
                site.url = url;
                site.name = entry.optString("name", Uri.parse(url).getHost());
                site.currentUrl = entry.optString("currentUrl", url);
                site.indexFile = entry.optString("indexFile", WebsiteIndexer.fileName(entry.optString("id", CustomSites.id(url))));
                registered.put(url, site);
            }
        } catch (Exception ignored) { }
        List<Sites.Site> sites = WebsiteManager.ordered(new ArrayList<>(registered.values()));
        sites.removeIf(site -> !WebsiteManager.visible(site));
        if (sites.isEmpty()) {
            col.addView(note("Belum ada website. Tambahkan website dari tab Beranda."));
            return;
        }

        Map<String, List<org.json.JSONObject>> byOrigin = new java.util.LinkedHashMap<>();
        for (Sites.Site site : sites) {
            String fileName = site.indexFile.isEmpty() ? WebsiteIndexer.fileName(CustomSites.id(site.url)) : site.indexFile;
            try {
                org.json.JSONObject root = new org.json.JSONObject(Sources.read(new File(getFilesDir(), fileName)));
                org.json.JSONArray videos = root.optJSONArray("videos");
                for (int i = 0; videos != null && i < videos.length(); i++) {
                    org.json.JSONObject video = videos.optJSONObject(i);
                    if (video == null) continue;
                    // Group by the website the user added, not the third-party embed/player host.
                    String origin = site.name == null || site.name.isEmpty() ? Uri.parse(site.url).getHost() : site.name;
                    if (!byOrigin.containsKey(origin)) byOrigin.put(origin, new ArrayList<>());
                    byOrigin.get(origin).add(video);
                }
            } catch (Exception ignored) { }
        }

        List<String> origins = new ArrayList<>(byOrigin.keySet());
        List<String> categories = new ArrayList<>();
        categories.add("Semua jenis");
        for (List<org.json.JSONObject> group : byOrigin.values()) for (org.json.JSONObject v : group) {
            String c = v.optString("category", "video");
            if (c.isEmpty()) c = "video";
            if (!categories.contains(c)) categories.add(c);
        }
        if (!indexedOriginFilter.isEmpty() && !byOrigin.containsKey(indexedOriginFilter)) indexedOriginFilter = "";
        if (!categories.contains(indexedCategoryFilter) && !indexedCategoryFilter.isEmpty()) indexedCategoryFilter = "";

        LinearLayout filters = new LinearLayout(this);
        filters.setOrientation(LinearLayout.HORIZONTAL);
        filters.setGravity(Gravity.CENTER_VERTICAL);
        filters.setPadding(0, 0, 0, dp(8));
        TextView groupButton = text("Kelompok: " + (indexedOriginFilter.isEmpty() ? "Semua" : indexedOriginFilter) + " ▾", sp(13, 11), TEXT, true);
        groupButton.setPadding(dp(10), dp(10), dp(10), dp(10));
        groupButton.setBackground(rounded(CARD_HI, dp(9)));
        groupButton.setOnClickListener(v -> {
            List<String> choices = new ArrayList<>(); choices.add("Semua kelompok"); choices.addAll(origins);
            new AlertDialog.Builder(this).setTitle("Pilih kelompok sumber").setItems(choices.toArray(new String[0]), (d, which) -> {
                indexedOriginFilter = which == 0 ? "" : origins.get(which - 1); indexedCatalogPage = 0; build();
            }).show();
        });
        filters.addView(groupButton, new LinearLayout.LayoutParams(0, -2, 1));
        TextView typeButton = text("Jenis: " + (indexedCategoryFilter.isEmpty() ? "Semua" : indexedCategoryFilter) + " ▾", sp(13, 11), TEXT, true);
        typeButton.setPadding(dp(10), dp(10), dp(10), dp(10));
        typeButton.setBackground(rounded(CARD_HI, dp(9)));
        LinearLayout.LayoutParams typeLp = new LinearLayout.LayoutParams(0, -2, 1);
        typeLp.leftMargin = dp(6);
        typeButton.setOnClickListener(v -> new AlertDialog.Builder(this).setTitle("Pilih jenis video")
            .setItems(categories.toArray(new String[0]), (d, which) -> {
                indexedCategoryFilter = which == 0 ? "" : categories.get(which); indexedCatalogPage = 0; build();
            }).show());
        filters.addView(typeButton, typeLp);
        col.addView(filters);

        LinearLayout searchTools = new LinearLayout(this);
        searchTools.setOrientation(LinearLayout.HORIZONTAL);
        searchTools.setGravity(Gravity.CENTER_VERTICAL);
        searchTools.setPadding(0, 0, 0, dp(8));
        TextView searchButton = text(indexedSearchQuery.isEmpty() ? "Cari video  ⌕" : "Cari: " + indexedSearchQuery + "  ✕", sp(12, 10), TEXT, true);
        searchButton.setPadding(dp(10), dp(9), dp(10), dp(9));
        searchButton.setSingleLine();
        searchButton.setEllipsize(TextUtils.TruncateAt.END);
        searchButton.setBackground(rounded(CARD_HI, dp(9)));
        searchButton.setOnClickListener(v -> {
            EditText query = new EditText(this);
            query.setSingleLine(true);
            query.setHint("Judul, nama situs, atau kata kunci");
            query.setInputType(InputType.TYPE_CLASS_TEXT);
            query.setText(indexedSearchQuery);
            query.setSelection(query.length());
            new AlertDialog.Builder(this).setTitle("Cari di katalog video").setView(query)
                .setPositiveButton("Terapkan", (d, w) -> { indexedSearchQuery = query.getText().toString().trim(); indexedCatalogPage = 0; build(); })
                .setNeutralButton("Hapus", (d, w) -> { indexedSearchQuery = ""; indexedCatalogPage = 0; build(); })
                .setNegativeButton(android.R.string.cancel, null).show();
        });
        searchTools.addView(searchButton, new LinearLayout.LayoutParams(0, -2, 1));
        TextView sortButton = text("Urut: " + (indexedSortMode == 1 ? "A–Z" : indexedSortMode == 2 ? "Z–A" : "Asli") + " ▾", sp(12, 10), TEXT, true);
        sortButton.setPadding(dp(10), dp(9), dp(10), dp(9));
        sortButton.setBackground(rounded(CARD_HI, dp(9)));
        LinearLayout.LayoutParams sortLp = new LinearLayout.LayoutParams(-2, -2);
        sortLp.leftMargin = dp(6);
        sortButton.setOnClickListener(v -> new AlertDialog.Builder(this).setTitle("Urutkan katalog")
            .setItems(new String[]{"Urutan sumber", "Judul A–Z", "Judul Z–A"}, (d, which) -> { indexedSortMode = which; indexedCatalogPage = 0; build(); }).show());
        searchTools.addView(sortButton, sortLp);
        col.addView(searchTools);

        List<org.json.JSONObject> filtered = new ArrayList<>();
        Map<org.json.JSONObject, String> videoOrigins = new java.util.IdentityHashMap<>();
        for (Map.Entry<String, List<org.json.JSONObject>> group : byOrigin.entrySet()) {
            if (!indexedOriginFilter.isEmpty() && !indexedOriginFilter.equals(group.getKey())) continue;
            for (org.json.JSONObject video : group.getValue()) {
                String category = video.optString("category", "video");
                if (!indexedCategoryFilter.isEmpty() && !indexedCategoryFilter.equals(category)) continue;
                filtered.add(video);
                videoOrigins.put(video, group.getKey());
            }
        }
        if (!indexedSearchQuery.isEmpty()) {
            String q = indexedSearchQuery.toLowerCase(java.util.Locale.ROOT);
            filtered.removeIf(video -> !(video.optString("title").toLowerCase(java.util.Locale.ROOT).contains(q)
                || video.optString("brand").toLowerCase(java.util.Locale.ROOT).contains(q)
                || video.optString("description").toLowerCase(java.util.Locale.ROOT).contains(q)
                || videoOrigins.getOrDefault(video, "").toLowerCase(java.util.Locale.ROOT).contains(q)));
        }
        if (indexedSortMode != 0) filtered.sort((a, b) -> {
            int order = a.optString("title", "").compareToIgnoreCase(b.optString("title", ""));
            return indexedSortMode == 1 ? order : -order;
        });
        // Keep the catalog compact: show at most seven videos in each subcategory.
        // A subcategory's "Lihat semua" opens that category with seven items per page.
        final int SUBCATEGORY_LIMIT = 7;
        int total = filtered.size();
        int screenWidthDp = Math.round(getResources().getDisplayMetrics().widthPixels / getResources().getDisplayMetrics().density);
        int usableWidth = Math.max(240, screenWidthDp - 2 * side);
        int minCardWidth = App.tv ? 190 : (getResources().getConfiguration().orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE ? 150 : 142);
        int columns = Math.max(2, Math.min(App.tv ? 6 : 5, usableWidth / minCardWidth));
        // Match Movie Series posters: portrait 2:3 (posterCard uses width x width*3/2).
        // Catalog cards fill their grid cell, so derive the height from that cell's available width.
        int indexedPosterHeight = posterW() * 3 / 2;

        if (total == 0) {
            col.addView(note("Tidak ada video untuk filter ini. Pilih kelompok atau jenis lain."));
            return;
        }

        if (indexedCategoryFilter.isEmpty()) {
            // All categories: render independent compact groups, preserving source order.
            Map<String, List<org.json.JSONObject>> byCategory = new java.util.LinkedHashMap<>();
            for (org.json.JSONObject video : filtered) {
                String category = video.optString("category", "video");
                if (category.isEmpty()) category = "video";
                if (!byCategory.containsKey(category)) byCategory.put(category, new ArrayList<>());
                byCategory.get(category).add(video);
            }
            int shownTotal = 0;
            for (Map.Entry<String, List<org.json.JSONObject>> group : byCategory.entrySet()) {
                String category = group.getKey();
                List<org.json.JSONObject> videos = group.getValue();
                int shown = Math.min(SUBCATEGORY_LIMIT, videos.size());
                shownTotal += shown;
                TextView subheading = heading(category + "  ·  " + videos.size());
                col.addView(subheading);
                LinearLayout row = null;
                int inRow = 0;
                for (int i = 0; i < shown; i++) {
                    org.json.JSONObject video = videos.get(i);
                    String title = video.optString("title", "Video");
                    String poster = video.optString("poster", "");
                    String embedUrl = video.optString("embedUrl", "");
                    String pageUrl = video.optString("pageUrl", "");
                    String posterReferer = video.optString("posterReferer", pageUrl);
                    String playUrl = embedUrl.matches("(?i)^https?://.+") ? embedUrl : pageUrl;
                    if (playUrl.isEmpty()) continue;
                    if (row == null || inRow >= columns) {
                        row = new LinearLayout(this);
                        row.setOrientation(LinearLayout.HORIZONTAL);
                        row.setGravity(Gravity.TOP);
                        col.addView(row);
                        inRow = 0;
                    }
                    row.addView(indexedVideoCard(title, poster, playUrl, pageUrl, posterReferer,
                        video.optString("brand", ""), video.optString("logo", ""), video.optString("description", ""), indexedPosterHeight),
                        new LinearLayout.LayoutParams(0, -2, 1));
                    inRow++;
                }
                if (row != null && inRow > 0 && inRow < columns)
                    while (inRow++ < columns) row.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));

                if (videos.size() > SUBCATEGORY_LIMIT) {
                    TextView more = text("Lihat semua " + category + "  ·  " + videos.size() + " video  ›",
                        sp(12, 11), TEXT, true);
                    more.setPadding(dp(12), dp(9), dp(12), dp(9));
                    more.setBackground(rounded(CARD_HI, dp(9)));
                    more.setOnClickListener(v -> {
                        indexedCategoryFilter = category;
                        indexedCatalogPageSize = SUBCATEGORY_LIMIT;
                        indexedCatalogPage = 0;
                        build();
                    });
                    focusable(more, dp(9));
                    LinearLayout.LayoutParams moreLp = new LinearLayout.LayoutParams(-2, -2);
                    moreLp.bottomMargin = dp(12);
                    col.addView(more, moreLp);
                }
            }
            col.addView(text(shownTotal + " poster ditampilkan dari " + total + " video • maksimal 7 per subkategori",
                sp(12, 10), MUTED, false));
            return;
        }

        // One selected subcategory: keep all its entries reachable, seven per page.
        indexedCatalogPageSize = SUBCATEGORY_LIMIT;
        int pages = Math.max(1, (total + SUBCATEGORY_LIMIT - 1) / SUBCATEGORY_LIMIT);
        indexedCatalogPage = Math.max(0, Math.min(indexedCatalogPage, pages - 1));
        int from = indexedCatalogPage * SUBCATEGORY_LIMIT;
        int to = Math.min(total, from + SUBCATEGORY_LIMIT);
        col.addView(text(total + " video • " + pages + " halaman • 7 per halaman",
            sp(12, 10), MUTED, false));
        LinearLayout row = null;
        int inRow = 0;
        for (int i = from; i < to; i++) {
            org.json.JSONObject video = filtered.get(i);
            String title = video.optString("title", "Video");
            String poster = video.optString("poster", "");
            String embedUrl = video.optString("embedUrl", "");
            String pageUrl = video.optString("pageUrl", "");
            String posterReferer = video.optString("posterReferer", pageUrl);
            String playUrl = embedUrl.matches("(?i)^https?://.+") ? embedUrl : pageUrl;
            if (playUrl.isEmpty()) continue;
            if (row == null || inRow >= columns) {
                row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.TOP);
                col.addView(row);
                inRow = 0;
            }
            row.addView(indexedVideoCard(title, poster, playUrl, pageUrl, posterReferer,
                video.optString("brand", ""), video.optString("logo", ""), video.optString("description", ""), indexedPosterHeight),
                new LinearLayout.LayoutParams(0, -2, 1));
            inRow++;
        }
        if (row != null && inRow > 0 && inRow < columns)
            while (inRow++ < columns) row.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));

        LinearLayout pager = new LinearLayout(this);
        pager.setGravity(Gravity.CENTER);
        pager.setPadding(0, dp(12), 0, dp(20));
        TextView previous = text("‹ Sebelumnya", sp(14, 12), indexedCatalogPage == 0 ? MUTED : TEXT, true);
        previous.setPadding(dp(16), dp(10), dp(16), dp(10));
        previous.setBackground(rounded(CARD_HI, dp(9)));
        previous.setOnClickListener(v -> { if (indexedCatalogPage > 0) { indexedCatalogPage--; build(); } });
        pager.addView(previous);
        TextView pageLabel = text((indexedCatalogPage + 1) + " / " + pages, sp(13, 11), MUTED, true);
        pageLabel.setPadding(dp(16), dp(10), dp(16), dp(10));
        pager.addView(pageLabel);
        TextView next = text("Berikutnya ›", sp(14, 12), indexedCatalogPage + 1 >= pages ? MUTED : TEXT, true);
        next.setPadding(dp(16), dp(10), dp(16), dp(10));
        next.setBackground(rounded(CARD_HI, dp(9)));
        next.setOnClickListener(v -> { if (indexedCatalogPage + 1 < pages) { indexedCatalogPage++; build(); } });
        pager.addView(next);
        col.addView(pager);
    }

    View indexedVideoCard(String title, String poster, String playUrl, String pageUrl, String posterReferer, String brand, String logo, String description, int posterHeight) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(5), dp(5), dp(5), dp(12));
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(-1, -2);
        cp.setMargins(0, 0, dp(7), dp(8));
        card.setLayoutParams(cp);
        card.setBackground(rounded(CARD, dp(12)));
        FrameLayout frame = new FrameLayout(this);
        int imageHeight = posterHeight;
        ImageView image = new ImageView(this);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        FrameLayout.LayoutParams posterLp = new FrameLayout.LayoutParams(dp(posterW()), dp(imageHeight), Gravity.CENTER);
        frame.addView(image, posterLp);
        TextView placeholder = text("▶", 28, MUTED, true);
        placeholder.setGravity(Gravity.CENTER);
        placeholder.setBackground(rounded(CARD_HI, dp(9)));
        frame.addView(placeholder, new FrameLayout.LayoutParams(dp(posterW()), dp(imageHeight), Gravity.CENTER));
        card.addView(frame);
        if (poster.startsWith("http")) loadImage(image, poster, placeholder, App.tv ? 480 : 240, posterReferer.isEmpty() ? pageUrl : posterReferer);
        TextView name = text(title, sp(14, 12), TEXT, true);
        name.setMaxLines(2);
        name.setEllipsize(TextUtils.TruncateAt.END);
        name.setPadding(dp(5), dp(8), dp(5), 0);
        card.addView(name);
        LinearLayout sourceRow = new LinearLayout(this);
        sourceRow.setGravity(Gravity.CENTER_VERTICAL);
        sourceRow.setPadding(dp(5), dp(5), dp(5), 0);
        if (logo.matches("(?i)^https?://.+")) {
            ImageView brandLogo = new ImageView(this);
            brandLogo.setScaleType(ImageView.ScaleType.FIT_CENTER);
            sourceRow.addView(brandLogo, new LinearLayout.LayoutParams(dp(22), dp(22)));
            loadImage(brandLogo, logo, null, 96);
        }
        String cardHost = Uri.parse(playUrl).getHost();
        String label = !brand.isEmpty() ? brand : cardHost == null ? "Sumber video" : cardHost.replaceFirst("^www\\.", "");
        TextView source = text(label, sp(10, 9), MUTED, true);
        source.setMaxLines(1);
        source.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams sourceLp = new LinearLayout.LayoutParams(0, -2, 1);
        sourceLp.leftMargin = dp(5);
        sourceRow.addView(source, sourceLp);
        card.addView(sourceRow);
        if (!description.isEmpty()) {
            TextView summary = text(description, sp(11, 10), MUTED, false);
            summary.setMaxLines(2);
            summary.setEllipsize(TextUtils.TruncateAt.END);
            summary.setPadding(dp(5), dp(4), dp(5), 0);
            card.addView(summary);
        }
        focusable(card, dp(12));
        // One tap is the default path: open the actual detail page and let WebActivity
        // detect the real stream, then hand it to the native player automatically.
        // A listing iframe is not assumed to be a playable media URL.
        card.setOnClickListener(v -> {
            String sourcePage = pageUrl.matches("(?i)^https?://.+") ? pageUrl : playUrl;
            String playbackHost = Uri.parse(sourcePage).getHost();
            if (playbackHost == null || playbackHost.isEmpty()) playbackHost = title;
            String sourceHostLower = playbackHost.toLowerCase(java.util.Locale.ROOT).replaceFirst("^www\\.", "");
            boolean pornx11Source = sourceHostLower.equals("pornx11.com") || sourceHostLower.endsWith(".pornx11.com");
            if (pornx11Source && !isDirectMediaUrl(playUrl)) {
                // pornx11.com lists LuluStream in an iframe. Resolve that embed in a real
                // WebView first so its scripts, cookies and media request headers are available.
                Map<String, String> headers = new HashMap<>();
                headers.put("Referer", sourcePage);
                String resolverUrl = playUrl.matches("(?i)^https?://.+") ? playUrl : sourcePage;
                if (resolverUrl.equals(sourcePage)) headers.put("Origin", "https://pornx11.com");
                startActivity(NuvioResolverActivity.open(this, resolverUrl, "", headers, title));
            } else if (isDirectMediaUrl(playUrl)) {
                Map<String, String> headers = new HashMap<>();
                headers.put("Referer", sourcePage);
                String lower = playUrl.toLowerCase(java.util.Locale.ROOT);
                boolean dash = lower.matches(".*\\.mpd(?:[?#].*)?$");
                startActivity(PlayerActivity.open(this, playUrl, dash, headers, new ArrayList<>(), title)
                    .putExtra("mime", mediaMime(playUrl)).putExtra("pageTitle", title)
                    .putExtra("pageUrl", sourcePage).putExtra("site", playbackHost).putExtra("siteUrl", sourcePage)
                    .putExtra("image", poster));
            } else {
                startActivity(WebActivity.open(this, playbackHost, sourcePage, sourcePage)
                    .putExtra("name", title).putExtra("poster", poster));
            }
        });
        // Keep manual alternatives available without interrupting normal one-tap playback.
        card.setOnLongClickListener(v -> {
            String sourcePage = pageUrl.matches("(?i)^https?://.+") ? pageUrl : playUrl;
            String embedPage = playUrl.matches("(?i)^https?://.+") ? playUrl : sourcePage;
            String playbackHost = Uri.parse(sourcePage).getHost();
            if (playbackHost == null || playbackHost.isEmpty()) playbackHost = title;
            final String hostForPlayback = playbackHost;
            new AlertDialog.Builder(this).setTitle(title)
                .setItems(new String[]{"Putar otomatis di StreamHub", "Buka embed/player sumber", "Coba player native"},
                    (dialog, choice) -> {
                        if (choice == 0) startActivity(WebActivity.open(this, hostForPlayback, sourcePage, sourcePage)
                            .putExtra("name", title).putExtra("poster", poster));
                        else if (choice == 1) startActivity(WebActivity.open(this, hostForPlayback, sourcePage, embedPage)
                            .putExtra("name", title).putExtra("poster", poster));
                        else if (isDirectMediaUrl(embedPage)) {
                            Map<String, String> headers = new HashMap<>();
                            headers.put("Referer", sourcePage);
                            String lower = embedPage.toLowerCase(java.util.Locale.ROOT);
                            boolean dash = lower.matches(".*\\.mpd(?:[?#].*)?$");
                            startActivity(PlayerActivity.open(this, embedPage, dash, headers, new ArrayList<>(), title)
                                .putExtra("mime", mediaMime(embedPage)).putExtra("pageTitle", title)
                                .putExtra("pageUrl", sourcePage).putExtra("site", hostForPlayback).putExtra("siteUrl", sourcePage)
                                .putExtra("image", poster));
                        } else {
                            Toast.makeText(this, "Belum ada URL media langsung. Buka halaman sumber agar StreamHub mencoba mendeteksi videonya.", Toast.LENGTH_LONG).show();
                            startActivity(WebActivity.open(this, hostForPlayback, sourcePage, sourcePage));
                        }
                    }).show();
            return true;
        });
        return card;
    }


    /** Only direct media manifests/files belong in Media3; HTML pages and iframe wrappers must stay in WebView. */

    String mediaMime(String address) {
        String path;
        try { path = Uri.parse(address).getPath(); } catch (Exception e) { return ""; }
        if (path == null) return "";
        String p = path.toLowerCase(java.util.Locale.ROOT);
        if (p.endsWith(".m3u8")) return "application/x-mpegURL";
        if (p.endsWith(".mpd")) return "application/dash+xml";
        if (p.endsWith(".mp4") || p.endsWith(".m4v")) return "video/mp4";
        if (p.endsWith(".webm")) return "video/webm";
        if (p.endsWith(".mov")) return "video/quicktime";
        if (p.endsWith(".mkv")) return "video/x-matroska";
        if (p.endsWith(".ts")) return "video/mp2t";
        if (p.endsWith(".m4a")) return "audio/mp4";
        if (p.endsWith(".mp3")) return "audio/mpeg";
        if (p.endsWith(".aac")) return "audio/aac";
        if (p.endsWith(".ogg")) return "audio/ogg";
        return "";
    }

    boolean isDirectMediaUrl(String address) {
        if (address == null || !address.matches("(?i)^https?://.+")) return false;
        String path;
        try { path = Uri.parse(address).getPath(); } catch (Exception e) { return false; }
        if (path == null) return false;
        String p = path.toLowerCase(java.util.Locale.ROOT);
        return p.matches(".*\\.(m3u8|mpd|mp4|m4v|webm|mov|mkv|ts|m4a|mp3|aac|ogg)$");
    }

    void showSiteIndex(Sites.Site site) {
        File file = new File(getFilesDir(), site.indexFile.isEmpty() ? WebsiteIndexer.fileName(CustomSites.id(site.url)) : site.indexFile);
        org.json.JSONObject root;
        try { root = new org.json.JSONObject(Sources.read(file)); }
        catch (Exception e) { root = new org.json.JSONObject(); }
        org.json.JSONArray pages = root.optJSONArray("pages");
        if (pages == null || pages.length() == 0) {
            new AlertDialog.Builder(this).setTitle("Indeks website")
                .setMessage("Belum ada halaman yang berhasil dipindai. Coba Pindai ulang; beberapa situs membutuhkan JavaScript atau login.")
                .setPositiveButton(android.R.string.ok, null).show();
            return;
        }
        List<String> labels = new ArrayList<>();
        List<String> urls = new ArrayList<>();
        for (int i = 0; i < pages.length(); i++) {
            org.json.JSONObject p = pages.optJSONObject(i);
            if (p == null) continue;
            String title = p.optString("title", p.optString("url"));
            String kind = p.optString("kind", "page");
            labels.add(title + "  ·  " + kind);
            urls.add(p.optString("url"));
        }
        org.json.JSONArray embedLinks = root.optJSONArray("embeds");
        for (int i = 0; embedLinks != null && i < embedLinks.length(); i++) {
            String embed = embedLinks.optString(i);
            if (embed.startsWith("http")) {
                labels.add("Buka pemutar video  ·  " + Uri.parse(embed).getHost());
                urls.add(embed);
            }
        }
        int media = root.optJSONArray("media") == null ? 0 : root.optJSONArray("media").length();
        int embeds = embedLinks == null ? 0 : embedLinks.length();
        new AlertDialog.Builder(this).setTitle("Indeks: " + site.name)
            .setMessage(labels.size() + " halaman · " + media + " file media · " + embeds + " embed video")
            .setItems(labels.toArray(new String[0]), (dialog, which) -> {
                if (which >= 0 && which < urls.size() && !urls.get(which).isEmpty())
                    startActivity(WebActivity.open(this, site.name, site.url, urls.get(which)));
            }).setNeutralButton("Buka beranda", (dialog, which) -> openSite(site))
            .setPositiveButton(android.R.string.ok, null).show();
    }

    /** What tapping a site card does; the title page overrides it to search for the title there. */
    void openSite(Sites.Site s) {
        Intent intent = WebActivity.open(this, s.name, s.url, s.currentUrl.isEmpty() ? s.url : s.currentUrl);
        intent.putExtra("siteId", CustomSites.id(s.url))
            .putExtra("indexFile", s.indexFile.isEmpty() ? WebsiteIndexer.fileName(CustomSites.id(s.url)) : s.indexFile)
            .putExtra("siteRootUrl", s.url);
        startActivity(intent);
    }

    /** True for the site card that is the title page's current pick (it gets an outline). */
    boolean picked(Sites.Site s) { return false; }

    View languageCard(String language, int count) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setLayoutParams(cardParams(cardW, cardH));
        card.setPadding(u(16, 10), u(10, 6), u(16, 10), u(10, 6));
        TextView name = text(language, sp(17, 15), TEXT, true);
        name.setSingleLine();
        name.setEllipsize(TextUtils.TruncateAt.END);
        card.addView(name);
        TextView n = text(App.t(count == 1 ? R.string.home_sites_one : R.string.home_sites_many, count), sp(12, 11), MUTED, false);
        n.setPadding(0, u(6, 2), 0, 0);
        card.addView(n);
        card.setBackground(rounded(CARD, dp(14)));
        focusable(card, dp(14));
        card.setOnClickListener(v -> startActivity(new Intent(this, CategoryActivity.class).putExtra("language", language)));
        return card;
    }

    View allCard(String category, int count) {
        TextView card = text(App.t(R.string.home_all_count, count), sp(17, 15), TEXT, true);
        card.setGravity(Gravity.CENTER);
        card.setLayoutParams(cardParams(cardW, cardH));
        card.setBackground(rounded(CARD_HI, dp(14)));
        focusable(card, dp(14));
        card.setOnClickListener(v -> startActivity(new Intent(this, CategoryActivity.class).putExtra("category", category)));
        return card;
    }

    View addCard() {
        TextView card = text(App.t(R.string.home_add_site_card), sp(17, 15), TEXT, true);
        card.setGravity(Gravity.CENTER);
        card.setLayoutParams(cardParams(cardW, cardH));
        card.setBackground(rounded(CARD_HI, dp(14)));
        focusable(card, dp(14));
        card.setOnClickListener(v -> addSiteDialog());
        return card;
    }

    void openSources() {
        startActivity(new android.content.Intent(this, SourcesActivity.class));
    }

    /** Where sites or channels would be while no source of that kind is added: a line and a button to Settings, Sources. */
    void sourcesNote(String type) {
        if (!Sources.added(type).isEmpty()) return;
        LinearLayout h = new LinearLayout(this);
        h.setGravity(Gravity.CENTER_VERTICAL);
        h.setPadding(0, dp(4), 0, dp(10));
        h.addView(text(App.t(R.string.sources_none), sp(13, 12), MUTED, false), new LinearLayout.LayoutParams(0, -2, 1));
        TextView add = chip(v -> openSources());
        add.setText(App.t(R.string.sources_add_chip));
        add.setTextColor(0xFFFFFFFF);
        add.setBackground(rounded(ACCENT, dp(22)));
        focusable(add, dp(22));
        h.addView(add);
        col.addView(h);
    }

    /** Once, after an update from StreamHub: the new name, and where the sites and channels went. */
    void sourcesNotice() {
        if (!App.prefs.getBoolean("sourcesNotice", false) || !uiAlive()) return;
        AlertDialog dialog = new AlertDialog.Builder(this)
            .setTitle(App.t(R.string.sources_notice_title)).setMessage(App.t(R.string.sources_notice_msg))
            .setPositiveButton(android.R.string.ok, null)
            .setNeutralButton(App.t(R.string.sources_notice_open), (d, w) -> openSources())
            .create();
        try {
            dialog.show();
            // Consume the one-time notice only after its window was successfully shown.
            App.prefs.edit().putBoolean("sourcesNotice", false).apply();
        } catch (android.view.WindowManager.BadTokenException | IllegalStateException ignored) {
            dialog.dismiss();
        }
    }

    void manageWebsites() {
        java.util.LinkedHashMap<String, Sites.Site> unique = new java.util.LinkedHashMap<>();
        for (Sites.Site s : Sites.favorites()) unique.put(s.url, s);
        try {
            org.json.JSONObject registry = new org.json.JSONObject(Sources.read(new File(getFilesDir(), "custom-sites.json")));
            org.json.JSONArray entries = registry.optJSONArray("sites");
            for (int i = 0; entries != null && i < entries.length(); i++) {
                org.json.JSONObject e = entries.optJSONObject(i);
                if (e == null) continue;
                String url = e.optString("url", "");
                if (!url.matches("(?i)^https?://.+")) continue;
                Sites.Site s = unique.get(url);
                if (s == null) s = new Sites.Site();
                s.url = url;
                s.name = e.optString("name", Uri.parse(url).getHost());
                s.currentUrl = e.optString("currentUrl", url);
                s.indexFile = e.optString("indexFile", WebsiteIndexer.fileName(e.optString("id", CustomSites.id(url))));
                unique.put(url, s);
            }
        } catch (Exception ignored) {}
        List<Sites.Site> all = WebsiteManager.ordered(new ArrayList<>(unique.values()));
        if (all.isEmpty()) {
            new AlertDialog.Builder(this).setTitle("Kelola website")
                .setMessage("Belum ada website tersimpan. Tambahkan website terlebih dahulu.")
                .setPositiveButton(android.R.string.ok, null).show();
            return;
        }

        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(12), dp(8), dp(12), dp(8));
        TextView help = text("Tekan dan tahan ikon ☰, lalu seret website ke posisi yang diinginkan. Ketuk baris untuk hide/show.",
            sp(13, 12), MUTED, false);
        help.setPadding(dp(4), dp(4), dp(4), dp(10));
        list.addView(help);
        // A ScrollView is required here: with many websites the plain LinearLayout
        // was clipped by AlertDialog, hiding entries near the bottom of the list.
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(true);
        scroll.addView(list, new android.widget.ScrollView.LayoutParams(-1, -2));
        final AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Kelola website")
            .setView(scroll)
            .setNeutralButton(App.prefs.getBoolean("showAdultSites", false) ? "Hide Adult" : "Tampilkan Adult", (d, w) -> {
                App.prefs.edit().putBoolean("showAdultSites", !App.prefs.getBoolean("showAdultSites", false)).apply();
                build();
                manageWebsites();
            })
            .setPositiveButton(android.R.string.ok, null).create();

        final Runnable[] render = new Runnable[1];
        render[0] = () -> {
            list.removeAllViews();
            for (int i = 0; i < all.size(); i++) {
                final Sites.Site site = all.get(i);
                final int index = i;
                LinearLayout item = new LinearLayout(this);
                item.setGravity(Gravity.CENTER_VERTICAL);
                item.setPadding(dp(10), dp(8), dp(8), dp(8));
                item.setBackground(rounded(CARD, dp(10)));
                LinearLayout.LayoutParams itemLp = new LinearLayout.LayoutParams(-1, -2);
                itemLp.bottomMargin = dp(6);
                list.addView(item, itemLp);

                TextView grip = text("☰", sp(22, 20), MUTED, true);
                grip.setGravity(Gravity.CENTER);
                grip.setContentDescription("Tekan dan tahan untuk drag");
                item.addView(grip, new LinearLayout.LayoutParams(dp(42), dp(42)));

                LinearLayout labels = new LinearLayout(this);
                labels.setOrientation(LinearLayout.VERTICAL);
                labels.setPadding(dp(8), 0, dp(6), 0);
                labels.setGravity(Gravity.CENTER_VERTICAL);
                TextView name = text(site.name + (WebsiteManager.adult(site) ? " · ADULT" : ""),
                    sp(15, 13), TEXT, true);
                name.setSingleLine();
                name.setEllipsize(TextUtils.TruncateAt.END);
                labels.addView(name);
                TextView state = text(WebsiteManager.visible(site) ? "TAMPIL" : "TERSEMBUNYI",
                    sp(11, 10), WebsiteManager.visible(site) ? GREEN : MUTED, false);
                labels.addView(state);
                item.addView(labels, new LinearLayout.LayoutParams(0, -2, 1f));

                TextView adultToggle = text(WebsiteManager.adult(site) ? "ADULT ✓" : "+ ADULT",
                    sp(11, 10), WebsiteManager.adult(site) ? AMBER : MUTED, true);
                adultToggle.setGravity(Gravity.CENTER);
                adultToggle.setPadding(dp(8), dp(8), dp(8), dp(8));
                adultToggle.setBackground(rounded(CARD_HI, dp(8)));
                adultToggle.setOnClickListener(v -> {
                    WebsiteManager.setAdult(site, !WebsiteManager.adult(site));
                    render[0].run();
                    build();
                });
                item.addView(adultToggle, new LinearLayout.LayoutParams(-2, dp(42)));

                grip.setOnLongClickListener(v -> {
                    android.content.ClipData data = android.content.ClipData.newPlainText("website-url", site.url);
                    if (android.os.Build.VERSION.SDK_INT >= 24)
                        v.startDragAndDrop(data, new View.DragShadowBuilder(item), site.url, 0);
                    else
                        v.startDrag(data, new View.DragShadowBuilder(item), site.url, 0);
                    return true;
                });
                item.setOnDragListener((v, event) -> {
                    if (event.getAction() == android.view.DragEvent.ACTION_DRAG_ENTERED) {
                        item.setBackground(rounded(CARD_HI, dp(10)));
                    } else if (event.getAction() == android.view.DragEvent.ACTION_DRAG_EXITED) {
                        item.setBackground(rounded(CARD, dp(10)));
                    } else if (event.getAction() == android.view.DragEvent.ACTION_DROP) {
                        Object local = event.getLocalState();
                        if (local instanceof String) {
                            int from = -1;
                            for (int k = 0; k < all.size(); k++) if (((String)local).equals(all.get(k).url)) { from = k; break; }
                            if (from >= 0 && from != index) {
                                Sites.Site moving = all.remove(from);
                                all.add(index, moving);
                                org.json.JSONArray order = new org.json.JSONArray();
                                for (Sites.Site s : all) order.put(s.url);
                                App.prefs.edit().putString("customSiteOrder", order.toString()).apply();
                                render[0].run();
                                build();
                            }
                        }
                    } else if (event.getAction() == android.view.DragEvent.ACTION_DRAG_ENDED) {
                        item.setBackground(rounded(CARD, dp(10)));
                    }
                    return true;
                });
                item.setOnClickListener(v -> {
                    WebsiteManager.setVisible(site, !WebsiteManager.visible(site));
                    render[0].run();
                    build();
                });
            }
        };
        render[0].run();
        dialog.show();
    }

    void addSiteDialog() {
        EditText in = WebActivity.field(this, "https://example.com", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        AlertDialog dlg = new AlertDialog.Builder(this).setTitle("Tambah website ke StreamHub")
            .setMessage("Masukkan alamat website. StreamHub akan mengambil metadata, memindai hingga 18 halaman HTML di domain tersebut, lalu menyimpan daftar halaman dan tautan media ke JSON lokal. Situs yang hanya memuat katalog melalui JavaScript atau login mungkin tidak terbaca.")
            .setView(WebActivity.box(this, in))
            .setPositiveButton(App.t(R.string.home_add), null)
            .setNegativeButton(android.R.string.cancel, null).create();
        dlg.setOnShowListener(v -> dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
            String raw = in.getText().toString().trim();
            if (raw.isEmpty()) { in.setError("Masukkan alamat website"); return; }
            dlg.dismiss();
            toast("Menambahkan website dan membuat indeks…");
            CustomSites.add(this, raw, message -> { toast(message); build(); });
        }));
        dlg.show();
    }

    LinearLayout.LayoutParams cardParams(int w, int h) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(w), h > 0 ? dp(h) : -2);   // h 0: as tall as its content
        lp.setMargins(0, 0, dp(gapDp), 0);
        return lp;
    }

    // Focus = a white ring and a lift; cards also grow a little (rows keep slack for it), wide rows only get the ring
    void focusable(View v, int radius) {
        v.setFocusable(true);
        v.setClickable(true);
        GradientDrawable ring = new GradientDrawable();
        ring.setCornerRadius(radius);
        ring.setStroke(dp(App.tv ? 3 : 2), ACCENT);
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_focused}, ring);
        v.setForeground(new RippleDrawable(ColorStateList.valueOf(0x332368A8), states, rounded(ACCENT, radius)));
        v.setOnFocusChangeListener((view, has) -> {
            if (!uiActive() || !view.isAttachedToWindow()) return;
            // not a text box, and not a view focused before it has a size (width 0 passed as "small": the search box grew off the screen)
            // only cards on the page grow: the rail's buttons keep their size (grown, the rail cut their rings)
            boolean card = false;
            for (android.view.ViewParent q = view.getParent(); q != null && !card; q = q.getParent()) card = q == col;
            float s = has && card && !(view instanceof EditText) && view.getWidth() > 0 && view.getWidth() < dp(330) ? 1.05f : 1f;
            view.animate().scaleX(s).scaleY(s).translationZ(has ? dp(8) : 0).setDuration(120).start();
            if (has && inside(view, col)) {
                final int expectedBuild = built;
                view.post(() -> { if (uiActive() && expectedBuild == built && view.isAttachedToWindow() && inside(view, col)) reveal(view, expectedBuild); });
            }
        });
        if (!(v.getBackground() instanceof GradientDrawable) && !(v instanceof FrameLayout)) v.setBackground(rounded(CARD, radius));
    }

    // Keep the focused card (grown + ring) fully on screen with a margin, and its row heading visible
    void reveal(View v) {
        reveal(v, built);
    }

    void reveal(View v, int expectedBuild) {
        if (!uiActive() || expectedBuild != built || v == null || !v.isAttachedToWindow() || !inside(v, col)) return;
        // A delayed focus callback can outlive its card when the rows are rebuilt; the top bar is not part of the page
        View up = v;
        HorizontalScrollView hs = null;
        while (up != null && up != page) {
            up = up.getParent() instanceof View ? (View) up.getParent() : null;
            if (hs == null && up instanceof HorizontalScrollView) hs = (HorizontalScrollView) up;
        }
        if (up == null) return;
        Rect r = new Rect();
        if (hs != null) {
            v.getDrawingRect(r);
            hs.offsetDescendantRectToMyCoords(v, r);
            int x = hs.getScrollX(), w = hs.getWidth();
            if (r.left - x < slack) hs.smoothScrollTo(r.left - slack, 0);
            else if (r.right - x > w - slack) hs.smoothScrollTo(r.right - w + slack, 0);
        }
        v.getDrawingRect(r);
        page.offsetDescendantRectToMyCoords(v, r);
        int y = page.getScrollY(), h = page.getHeight();
        if (r.top - dp(64) < y) page.smoothScrollTo(0, Math.max(0, r.top - dp(64)));
        else if (r.bottom + dp(48) > y + h) page.smoothScrollTo(0, r.bottom + dp(48) - h);
    }

    /** A turning arc, drawn frame by frame from the clock. The stock ProgressBar stands still where the system's animations are off (Mi TV), which looks like a hang. */
    static class Spinner extends View {
        final android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);

        Spinner(Context c) {
            super(c);
            paint.setStyle(android.graphics.Paint.Style.STROKE);
            paint.setStrokeCap(android.graphics.Paint.Cap.ROUND);
            paint.setColor(ACCENT);
        }

        @Override protected void onDraw(android.graphics.Canvas cv) {
            float side = Math.min(getWidth(), getHeight()), w = side / 9;
            float x = (getWidth() - side) / 2 + w, y = (getHeight() - side) / 2 + w;
            paint.setStrokeWidth(w);
            cv.rotate(android.os.SystemClock.uptimeMillis() % 900 * 0.4f, getWidth() / 2f, getHeight() / 2f);   // a turn in 0.9 s
            cv.drawArc(x, y, x + side - 2 * w, y + side - 2 * w, 0, 270, false, paint);
            postInvalidateOnAnimation();   // only while it is drawn: hidden, it stops
        }
    }

    static GradientDrawable rounded(int color, int radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(radius);
        return g;
    }

    TextView text(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }

    static int colorFor(String s) {
        float[] hsv = {Math.abs(s.hashCode()) % 360, 0.45f, 0.35f};
        return Color.HSVToColor(hsv);
    }

    // Small image loader: memory + disk cache, fetched through WARP
    void loadImage(ImageView into, String url, View placeholder) {
        loadImage(into, url, placeholder, 480);
    }

    /** `min`: the least width in pixels the picture is kept at (the card's own width; backdrops more). Decoded once per size, shared by every card that shows it. */
    void loadImage(ImageView into, String url, View placeholder, int min) {
        loadImage(into, url, placeholder, min, "");
    }

    /** Website posters may be protected against hotlinking: fetch them with the catalog page as Referer. */
    void loadImage(ImageView into, String url, View placeholder, int min, String referer) {
        if (!uiAlive() || into == null) return;
        String key = url + "@" + min;
        into.setTag(key);
        Bitmap hit = images.get(key);
        if (hit != null) { show(into, hit, placeholder); return; }
        if (lazyImages()) {   // fetched and decoded when the card is on screen or close to it, not for a whole page of rows at once
            lazy.add(new Object[]{into, (Runnable) () -> startLoad(into, url, placeholder, min, key, referer)});
            if (lazy.size() == 1) into.post(this::checkLazy);
            return;
        }
        startLoad(into, url, placeholder, min, key, referer);
    }

    /** Whether this screen loads pictures as they come near the screen (a recycling grid loads its own way). */
    boolean lazyImages() { return true; }

    final List<Object[]> lazy = new ArrayList<>();   // {the picture's view, what starts its load}

    /** Starts the pictures whose views are on screen or within half a screen of it. Runs after every layout and scroll. */
    void checkLazy() {
        if (!uiActive()) { lazy.clear(); return; }
        if (lazy.isEmpty()) return;
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        int[] at = new int[2];
        for (java.util.Iterator<Object[]> it = lazy.iterator(); it.hasNext(); ) {
            Object[] o = it.next();
            ImageView v = (ImageView) o[0];
            if (!v.isAttachedToWindow()) { it.remove(); continue; }   // its card is gone (the page was rebuilt)
            if (v.getWidth() == 0 || !v.isShown()) continue;
            v.getLocationOnScreen(at);
            if (at[0] > dm.widthPixels * 3 / 2 || at[0] + v.getWidth() < -dm.widthPixels / 2
                || at[1] > dm.heightPixels * 3 / 2 || at[1] + v.getHeight() < -dm.heightPixels / 2) continue;
            it.remove();
            ((Runnable) o[1]).run();
        }
    }

    void startLoad(ImageView into, String url, View placeholder, int min, String key, String referer) {
        java.util.function.Consumer<Bitmap> done = b -> {
            if (b == null || !uiActive() || !into.isAttachedToWindow() || !key.equals(into.getTag())) return;   // failed, dead screen, detached card, or recycled view
            boolean had = into.getDrawable() != null;   // another size already shows: swapped in place, no fade from nothing
            show(into, b, placeholder);
            if (had) return;
            into.setAlpha(0f);
            into.animate().alpha(1).setDuration(180).start();
        };
        synchronized (loading) {
            List<java.util.function.Consumer<Bitmap>> waiting = loading.get(key);
            if (waiting != null) { waiting.add(done); return; }   // already on its way
            loading.put(key, new ArrayList<>(java.util.Collections.singletonList(done)));
        }
        imagePool.execute(() -> {
            Bitmap b = fetch(url, min, referer);
            if (b != null) images.put(key, b);
            List<java.util.function.Consumer<Bitmap>> waiting;
            synchronized (loading) { waiting = loading.remove(key); }
            for (java.util.function.Consumer<Bitmap> c : waiting) App.main.post(() -> c.accept(b));
        });
    }

    /** The same picture at any size already in memory (a card shows a poster smaller than a title page does); null when none is. */
    static Bitmap anySize(String url) {
        for (Map.Entry<String, Bitmap> e : images.snapshot().entrySet()) if (e.getKey().startsWith(url + "@")) return e.getValue();
        return null;
    }

    void show(ImageView into, Bitmap b, View placeholder) {
        if (!uiAlive() || into == null || b == null) return;
        into.setImageBitmap(b);
        if (placeholder != null) placeholder.setVisibility(View.GONE);
    }

    static Bitmap fetch(String url) {
        return fetch(url, 480, "");
    }

    /** Pictures nobody has looked at for 60 days leave the disk (reading one counts as looking), and the oldest go first when the folder passes 200 MB. */
    static void trimImages() {
        File[] all = new File(App.app.getFilesDir(), "img").listFiles();
        if (all == null) return;
        long old = System.currentTimeMillis() - 60L * 24 * 3600 * 1000, total = 0;
        java.util.Arrays.sort(all, java.util.Comparator.comparingLong(File::lastModified).reversed());   // newest first
        for (File f : all) {
            total += f.length();
            boolean stale = f.getName().endsWith(".tmp") && System.currentTimeMillis() - f.lastModified() > 3600000;   // not one being written now
            if (f.lastModified() < old || total > IMAGE_DISK_MAX || stale) f.delete();
        }
    }

    static Bitmap fetch(String url, int min) {
        return fetch(url, min, "");
    }

    static Bitmap fetch(String url, int min, String referer) {
        Long bad = failed.get(url);
        if (bad != null && System.currentTimeMillis() - bad < 90 * 1000) return null;   // short cooldown: transient host failures can recover quickly
        try {
            byte[] sha = MessageDigest.getInstance("SHA-1").digest(url.getBytes("UTF-8"));
            StringBuilder name = new StringBuilder();
            for (byte x : sha) name.append(String.format("%02x", x));
            // Kept in app storage (not cache) so Continue watching posters survive cache clears
            File dir = new File(App.app.getFilesDir(), "img");
            dir.mkdirs();
            File f = new File(dir, name.toString());
            if (!f.exists()) {
                File tmp = new File(dir, name + "." + Thread.currentThread().getId() + ".tmp");   // two sizes of one picture can load at once
                Exception downloadError = null;
                for (int attempt = 0; attempt < 2; attempt++) {
                    try (InputStream in = Warp.openPublic(url, 7000, 22000, referer); FileOutputStream out = new FileOutputStream(tmp)) {
                        byte[] buf = new byte[16384];
                        for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
                        downloadError = null;
                        break;
                    } catch (Exception e) {
                        downloadError = e;
                        tmp.delete();
                        if (attempt == 0) {
                            try { Thread.sleep(450); } catch (InterruptedException interrupted) {
                                Thread.currentThread().interrupt();
                                throw new IOException("Image retry interrupted", interrupted);
                            }
                        }
                    }
                }
                if (downloadError != null) throw downloadError;
                if (!tmp.renameTo(f)) return null;
            } else if (System.currentTimeMillis() - f.lastModified() > 24L * 3600 * 1000) f.setLastModified(System.currentTimeMillis());
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getPath(), o);
            if (o.outWidth <= 0 || o.outHeight <= 0) {
                android.util.Log.w("StreamHubPoster", "Invalid image bounds; mime=" + o.outMimeType
                    + ", bytes=" + f.length() + ", host=" + android.net.Uri.parse(url).getHost());
            } else {
                android.util.Log.d("StreamHubPoster", "Image bounds=" + o.outWidth + "x" + o.outHeight
                    + ", mime=" + o.outMimeType + ", host=" + android.net.Uri.parse(url).getHost());
            }
            o.inSampleSize = 1;
            while (o.outWidth / (o.inSampleSize * 2) >= min) o.inSampleSize *= 2;
            o.inJustDecodeBounds = false;
            // No bigger than it is shown: a 500 px poster on a 280 px card was four times the memory it needed
            int w = o.outWidth / o.inSampleSize;
            if (w > min * 1.2f) { o.inScaled = true; o.inDensity = w; o.inTargetDensity = min; }
            // Photos on cards need no see-through layer: half the memory (big backdrops keep full colour for their soft shades)
            if (min <= 400 && "image/jpeg".equals(o.outMimeType)) o.inPreferredConfig = Bitmap.Config.RGB_565;
            Bitmap b = BitmapFactory.decodeFile(f.getPath(), o);
            if (b != null) b.setDensity(Bitmap.DENSITY_NONE);   // the scaling above was ours, not a screen density
            if (b == null) {
                android.util.Log.w("StreamHubPoster", "Bitmap decode failed; mime=" + o.outMimeType
                    + ", bounds=" + o.outWidth + "x" + o.outHeight + ", bytes=" + f.length()
                    + ", host=" + android.net.Uri.parse(url).getHost());
                f.delete();
                failed.put(url, System.currentTimeMillis());
            }
            return b;
        } catch (Exception e) {
            android.util.Log.w("StreamHubPoster", "Poster fetch failed; host=" + android.net.Uri.parse(url).getHost()
                + ", reason=" + e.getClass().getSimpleName() + ": " + e.getMessage());
            failed.put(url, System.currentTimeMillis());
            return null;
        } catch (OutOfMemoryError e) {
            images.evictAll();
            return null;
        }
    }

    boolean uiAlive() {
        return !isFinishing() && !isDestroyed();
    }

    boolean uiActive() {
        return uiAlive() && resumed;
    }

    boolean requestUiAlive(int expectedTab, int expectedBuild) {
        return uiAlive() && tab == expectedTab && built == expectedBuild;
    }

    android.os.Handler pollingHandler() {
        android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
        pollingHandlers.add(handler);
        return handler;
    }

    void stopPolling(android.os.Handler handler) {
        handler.removeCallbacksAndMessages(null);
        pollingHandlers.remove(handler);
    }

    static int safePollSeconds(int seconds) {
        return Math.max(5, Math.min(60, seconds));
    }

    void toast(String s) {
        if (!uiAlive()) return;
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }
}
