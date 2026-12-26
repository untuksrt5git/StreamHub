package me.champdev.weblock;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.media.AudioManager;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.TrackGroup;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.Tracks;
import androidx.media3.common.VideoSize;
import androidx.media3.common.text.Cue;
import androidx.media3.common.text.CueGroup;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.datasource.ResolvingDataSource;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy;
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;

import org.json.JSONObject;

import java.io.IOException;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.net.URL;
import java.net.HttpURLConnection;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/** Plays the stream a site started in a real ExoPlayer (hardware decoder, no web page painted over it). Remote: OK pause, left/right seek, up controls, down settings. */
public class PlayerActivity extends Activity {
    static final String TAG = "player";
    // Where each stream was left, so Back to the page and "Play natively" again picks up there (until the app is closed)
    static final Map<String, Long> resume = new HashMap<>();
    // A server/quality switch happens on the page and starts a new stream: keep the position across it
    static long carryMs, carryAt;
    static String carryIdentity = "";
    static PlayerActivity current;   // the open player, for casts to this TV (Cast)
    static final int REQ_CAST = 7, REQ_SUBTITLE = 8, REQ_ZIMUBABA = 9, REQ_GEMINI_TRANSLATE = 10, REQ_SUBTITLECAT = 11;
    String casting;                  // the TV this video was sent to, while the phone is its remote
    static final float[] SPEEDS = {0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f, 2.25f, 2.5f, 2.75f, 3f};
    static final int GESTURE_BAR_DP = 140;

    ExoPlayer player;
    // Invalidates delayed work when the active media item is replaced or reconfigured.
    int playbackGeneration;
    int zimubabaGeneration = -1;
    int subtitleCatGeneration = -1;
    boolean sessionEnding;
    long historySessionToken;
    int subtitleRequestGeneration, syncGeneration = -1, castRequest;
    int remoteCastRequest, remotePlaybackGeneration;
    SurfaceView surface;
    android.view.TextureView texture;   // Crop and Stretch draw here (see fit)
    boolean onTexture;
    TextView subtitle, title, time, timeTotal, notice;
    TextView wallClock;   // device-local time, independent of the auto-hiding playback controls
    final Runnable wallClockTick = new Runnable() {
        @Override public void run() {
            if (wallClock == null || isFinishing() || isDestroyed()) return;
            wallClock.setText(new java.text.SimpleDateFormat("HH:mm", Locale.getDefault()).format(new java.util.Date()));
            long untilNextMinute = 60000L - (System.currentTimeMillis() % 60000L);
            App.main.postDelayed(this, Math.max(1000L, untilNextMinute));
        }
    };
    View spinner;
    ImageView playPause;
    SeekBar seek, miniSeek;
    View controls;
    FrameLayout scrubHud;
    TextView scrubLabel;
    boolean centerScrubbing;
    long centerScrubStart, centerScrubTarget;
    String base;
    ProxySelector previousProxy;
    boolean dragging;
    long pending = -1; // where the last seek key press is heading; the real seek happens once the key rests
    float videoRatio;
    long hideAt;
    LinearLayout chipRow;
    final List<LinearLayout> chips = new ArrayList<>();
    LinearLayout chipCast, chipRotate, chipEpisodes, chipPrev, chipNext, chipDub, chipServers, chipQuality, chipAudio, chipSubs, chipDownload, chipMore;
    Catalog.Title seriesInfo;   // the series playing, with its episodes (for Episodes and Next)
    View panel;                 // the Episodes list, over the video
    boolean shelfOpen;          // the panel is the strip of cards along the bottom (the controls stay on with it)
    TextView skipBtn;           // Skip intro / Skip recap / Next episode, over the picture
    TextView tip;               // the name of the button the remote is on (icons only otherwise)
    View tipFor;                // the button the label above is showing the name of
    LinearLayout speedRow;
    final TextView[] speedButtons = new TextView[4];
    static final float[] QUICK_SPEEDS = {1f, 1.5f, 2f, 3f};
    final SpeechMeter meter = new SpeechMeter();   // how loud the dialogue is, every 0.1 s (subtitle auto-sync)
    List<long[]> syncCues;      // the downloaded subtitle file's lines, to line up with the speech
    int syncTries;
    long syncSet;               // the timing auto-sync last set (a different one means you set it yourself: then it stops)
    List<Skips.Part> skips = new ArrayList<>();
    final java.util.Set<Skips.Part> skipDone = new java.util.HashSet<>();   // skipped, or the next episode was refused by seeking back
    Skips.Part skipShown;
    boolean skipsAsked;
    Skips.Part tail;            // the last 30 s, when no credits are known for this copy
    int cutTop, cutRight;       // the camera cutout's room at the top and right (the Episodes list keeps clear of it)
    String chipLayoutKey = "";
    LinearLayout topBar, bottomBar;      // padded for notches; the centre buttons stay centred
    View rew, fwd;                       // the -10 / +10 buttons beside play
    TextView epLine;                     // "Season 1 · Episode 3" under the title
    LinearLayout gesture;                // brightness / volume swipe indicator
    ImageView gestureIcon;
    View gestureFill;                    // the filled part of the indicator's vertical bar
    TextView gestureText;
    int zoom = 0;   // Fit at the start of every playback (the choice is not remembered)
    static final int[] ZOOMS = {R.string.player_zoom_fit, R.string.player_zoom_fill, R.string.player_zoom_stretch};
    android.media.audiofx.LoudnessEnhancer booster;   // Volume boost, on the player's audio session
    android.media.audiofx.Equalizer voices;           // Dialog boost, same session
    // Every video starts with the Settings defaults; the Audio button changes them for this video only
    int boost = boostDb();
    int voice = dialogLevel();
    boolean subsTried;   // the remembered or automatic subtitles were looked at for this video
    MediaItem.Builder mediaItem;   // kept so an OpenSubtitles pick can be added to the playing stream
    List<MediaItem.SubtitleConfiguration> subList;
    java.io.File activeSubtitleFile;   // last local subtitle downloaded or selected; original is retained when Gemini adds a translated track
    String activeSubtitleLabel = "";
    boolean geminiCaptureActive;
    long geminiCaptureStartMs = -1;
    String geminiCaptureText = "";
    final List<EmbeddedGeminiCue> geminiCapturedCues = new ArrayList<>();
    private static final class EmbeddedGeminiCue {
        final long startMs, endMs; final String text;
        EmbeddedGeminiCue(long startMs,long endMs,String text){this.startMs=startMs;this.endMs=endMs;this.text=text;}
    }

    private float shownFps;

    long startedAt;   // where this video was resumed (0: from the start)
    int saveTicks;
    final Runnable tick = new Runnable() {
        @Override public void run() {
            update();
            checkSkip();
            if (++saveTicks >= 10) { saveTicks = 0; if (player != null && player.isPlaying()) savePosition(); }   // every 5 s: persist progress while playing
            if (Math.round(measuredFps) != Math.round(shownFps)) { shownFps = measuredFps; refreshChips(); }
            App.main.postDelayed(this, 500);
        }
    };

    static android.content.Intent open(android.content.Context c, String url, boolean dash, Map<String, String> headers, List<String> subs, String title) {
        return open(c, url, dash ? MimeTypes.APPLICATION_MPD : "", headers, subs, title);
    }

    static android.content.Intent open(android.content.Context c, String url, String contentMime, Map<String, String> headers, List<String> subs, String title) {
        android.content.Intent intent = new android.content.Intent(c, PlayerActivity.class).putExtra("url", url)
            .putExtra("headers", new JSONObject(headers).toString()).putStringArrayListExtra("subs", new ArrayList<>(subs)).putExtra("title", title);
        if (contentMime != null && !contentMime.isEmpty()) intent.putExtra("contentMime", contentMime);
        return intent;
    }

    /** The IPTV channel's own address for its records; a Stalker channel plays from a link made for this one play. */
    String channel() {
        String c = getIntent().getStringExtra("channel");
        return c != null ? c : getIntent().getStringExtra("url");
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        current = this;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        String url = getIntent().getStringExtra("url");
        if (url == null) { finish(); return; }
        validateInitialMediaUrlAsync(url);
    }

    /**
     * URL policy performs DNS checks. Run it off the UI thread: Android 14
     * throws NetworkOnMainThreadException when InetAddress is called from
     * Activity.onCreate(), even when WARP's own tunnel DNS is healthy.
     */
    private void validateInitialMediaUrlAsync(String url) {
        new Thread(() -> {
            Exception failure = null;
            try {
                validateMediaDestination(new URL(url));
            } catch (Exception error) {
                failure = error;
            }
            final Exception validationError = failure;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (validationError != null) {
                    networkFailure("INITIAL_URL", url, validationError);
                    String reason = validationError.getMessage();
                    if (reason == null || reason.trim().isEmpty())
                        reason = validationError.getClass().getSimpleName();
                    Toast.makeText(this, "StreamHub rejected media URL (INITIAL_URL): " + reason,
                        Toast.LENGTH_LONG).show();
                    finish();
                    return;
                }
                initializePlayerAfterUrlValidation(url);
            });
        }, "StreamHub-URL-validation").start();
    }

    private void initializePlayerAfterUrlValidation(String url) {
        base = Sniffer.path(url);
        Subs.delayMs = 0;   // timing belongs to one video
        // The manifest says fullUser: a phone opens the player the way it is held (no landscape flash), a TV is landscape anyway.
        // The Full screen button turns a phone by hand.
        if (getIntent().hasExtra("mime")) sibs = Iptv.siblings(channel());   // a live channel: its neighbours
        buildUi();
        routeThroughWarp();
        startPlayer(url);
    }

    List<Iptv.Channel> sibs = new ArrayList<>();   // a live channel's category and then the country's other ones, for Channels and the +/- keys

    /** The channel `dir` places on in its category (wraps round); null when this is not a listed channel. */
    Iptv.Channel channelStep(int dir) {
        for (int i = 0; i < sibs.size() && sibs.size() > 1; i++)
            if (sibs.get(i).url.equals(channel())) return sibs.get(((i + dir) % sibs.size() + sibs.size()) % sibs.size());
        return null;
    }

    void playChannel(Iptv.Channel c) {
        if (c == null) return;
        say(c.name);
        Iptv.play(this, c);
        finish();
    }

    /** The channels of this one's category, then the country's other categories, as a strip of cards along the bottom (a window of them around the one playing). */
    void channelsShelf() {
        int at = 0;
        for (int i = 0; i < sibs.size(); i++) if (sibs.get(i).url.equals(channel())) at = i;
        int from = Math.max(0, at - 20);
        List<Iptv.Channel> list = sibs.subList(from, sibs.size());   // this category, then the country's other ones; the strip adds cards as it is scrolled
        Iptv.Channel me = sibs.get(at);
        shelf(App.t(R.string.player_channels) + "  \u00B7  " + Home.groupName(me.cats[0]) + (me.country.isEmpty() ? "" : "  \u00B7  " + me.country), list.size(), 0,
            i -> new String[]{list.get(i).name, list.get(i).logo}, i -> { if (list.get(i) != me) playChannel(list.get(i)); }, at - from);
    }

    /** Show recommendations from the StreamHub catalog. */
    void moreShelf() {
        String region = App.region();
        List<Catalog.Title> hit = Catalog.languages(region).length > 0 ? Catalog.cached("movie", "local=" + region) : null;
        if (hit == null || hit.isEmpty()) hit = Catalog.cached("movie", "genre=" + Catalog.NEW);
        if (hit == null || hit.isEmpty()) hit = Catalog.cached("movie", "");
        if (hit == null || hit.isEmpty()) {   // nothing on disk (a first run, or the lists ran out): ask, then open
            say(App.t(R.string.home_loading));
            App.io.execute(() -> {
                List<Catalog.Title> got = Catalog.list("movie", "");
                runOnUiThread(() -> { if (isFinishing()) return; if (got == null || got.isEmpty()) say(App.t(R.string.home_catalog_offline)); else moreShelf(got); });
            });
            return;
        }
        moreShelf(hit);
    }

    void moreShelf(List<Catalog.Title> l) {
        String playing = String.valueOf(getIntent().getStringExtra("imdb"));
        List<Catalog.Title> list = new ArrayList<>();
        for (Catalog.Title t : l) if (!t.id.equals(playing) && list.size() < 40) list.add(t);
        shelf(App.t(R.string.player_more_watch), list.size(), 1, i -> new String[]{list.get(i).name, list.get(i).poster}, i -> {
            Catalog.Title t = list.get(i);
            startActivity(new Intent(this, TitleActivity.class).putExtra("id", t.id).putExtra("type", t.type).putExtra("name", t.name)
                .putExtra("year", t.year).putExtra("poster", t.poster).putExtra("tmdb", t.tmdb));
            finish();
        }, -1);
    }

    /**
     * A strip of cards along the bottom, over the picture (the video keeps playing): `n` cards, each {name, picture} from `item`;
     * `kind`: 0 = wide tiles with a logo, 1 = upright posters, 2 = wide pictures. The buttons move up and sit above it. Left/Right move, OK picks, Back or a tap outside closes. `current` is marked.
     */
    void shelf(String title, int n, int kind, java.util.function.IntFunction<String[]> item, java.util.function.IntConsumer pick, int current) {
        boolean posters = kind == 1;
        FrameLayout root = (FrameLayout) controls.getParent();
        if (panel != null) root.removeView(panel);
        // The title and the buttons (Previous, Next...) stay on screen: they move up and the strip takes the bottom edge
        showControls();
        rowFocus(false);
        controls.setVisibility(View.VISIBLE);
        tip.setVisibility(View.GONE);
        hideAt = Long.MAX_VALUE;
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);
        p.setClickable(true);   // a tap on the strip is not a tap on the picture
        p.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0x73000000, 0x99000000}));   // see-through: the picture shows behind the cards
        p.setPadding(0, dp(8), 0, dp(12));
        p.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> bottomBar.setTranslationY(t - b));   // the buttons ride on top of it
        // One shade from the buttons down: the bar's fade ends where the strip's begins (no darker band between them)
        bottomBar.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0x00000000, 0x73000000}));
        TextView head = new TextView(this);
        head.setText(title);
        head.setTextColor(Color.WHITE);
        head.setTextSize(15);
        head.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        head.setPadding(dp(24), 0, dp(24), dp(6));
        head.setShadowLayer(dp(3), 0, dp(1), 0xCC000000);
        p.addView(head);
        android.widget.HorizontalScrollView hs = new android.widget.HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setClipChildren(false);
        LinearLayout row = new LinearLayout(this);
        row.setClipChildren(false);
        row.setPadding(dp(20), dp(6), dp(20), dp(4));
        int w = dp(posters ? 92 : 128), h = dp(posters ? 138 : 72);
        View[] start = {null};
        int[] built = {0};
        java.util.function.IntConsumer[] grow = new java.util.function.IntConsumer[1];
        // The cards are built a batch at a time: the next batch is added when the remote gets near the last one (a long list stays light)
        grow[0] = to -> {
            for (int i = built[0]; i < to; i++) {
                final int at = i;
                String[] it = item.apply(i);
                LinearLayout card = new LinearLayout(this);
                card.setOrientation(LinearLayout.VERTICAL);
                FrameLayout art = new FrameLayout(this);
                art.setBackground(Home.rounded(0xFF282431, dp(10)));
                art.setClipToOutline(true);
                ImageView img = new ImageView(this);
                img.setScaleType(kind == 0 ? ImageView.ScaleType.FIT_CENTER : ImageView.ScaleType.CENTER_CROP);
                if (kind == 0) img.setPadding(dp(14), dp(10), dp(14), dp(10));
                art.addView(img, new FrameLayout.LayoutParams(-1, -1));
                if (it[1] != null && it[1].startsWith("http")) loadStill(img, it[1], w);
                card.addView(art, new LinearLayout.LayoutParams(w, h));
                TextView name = new TextView(this);
                name.setText(it[0]);
                name.setTextColor(i == current ? Home.ACCENT : Color.WHITE);
                name.setTextSize(12);
                name.setSingleLine();
                name.setEllipsize(android.text.TextUtils.TruncateAt.END);
                name.setPadding(dp(2), dp(5), dp(2), 0);
                name.setShadowLayer(dp(3), 0, dp(1), 0xCC000000);   // readable over a bright picture
                card.addView(name, new LinearLayout.LayoutParams(w, -2));
                GradientDrawable ring = Home.rounded(0, dp(10));
                ring.setStroke(dp(i == current ? 2 : 3), i == current ? Home.ACCENT : Color.WHITE);
                if (i == current) art.setForeground(ring);
                card.setFocusable(true);
                card.setFocusableInTouchMode(App.tv);
                card.setDefaultFocusHighlightEnabled(false);
                GradientDrawable white = Home.rounded(0, dp(10));
                white.setStroke(dp(3), Color.WHITE);
                card.setOnFocusChangeListener((v, has) -> {
                    art.setForeground(has ? white : at == current ? ring : null);
                    if (has) hs.smoothScrollTo(Math.max(0, v.getLeft() - hs.getWidth() / 2 + w / 2), 0);
                    if (has && at >= built[0] - 8 && built[0] < n) grow[0].accept(Math.min(n, built[0] + 60));
                });
                card.setOnClickListener(v -> { closePanel(); pick.accept(at); });
                LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(-2, -2);
                cp.rightMargin = dp(10);
                row.addView(card, cp);
                if (start[0] == null || i == current) start[0] = card;
            }
            built[0] = to;
        };
        grow[0].accept(Math.min(n, Math.max(80, current + 40)));
        hs.addView(row);
        p.addView(hs);
        root.addView(p, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        panel = p;
        shelfOpen = true;
        if (start[0] != null) { View f = start[0]; f.post(() -> { hs.scrollTo(Math.max(0, f.getLeft() - hs.getWidth() / 2 + w / 2), 0); f.requestFocus(); }); }
    }

    int dp(float v) { return Home.dp(this, v); }

    /** A round, semi-transparent icon button (back, play, +/-10). */
    ImageView circle(int icon, int sizeDp, Runnable click) {
        ImageView b = new ImageView(this);
        b.setImageResource(icon);
        b.setColorFilter(Color.WHITE);
        int pad = dp(sizeDp / 6f);   // a big icon in a tight, faint disc
        b.setPadding(pad, pad, pad, pad);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(0x40000000);
        b.setBackground(bg);
        b.setFocusable(false);
        b.setOnClickListener(v -> click.run());
        b.setLayoutParams(new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)));
        return b;
    }

    /** -10 / +10 (the icon carries the number). */
    View skip(int icon, long ms) {
        ImageView b = circle(icon, 52, () -> seekBy(ms));
        LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(dp(52), dp(52));
        ll.setMargins(dp(20), 0, dp(20), 0);
        b.setLayoutParams(ll);
        return b;
    }

    void showCues(CueGroup group) {
        if (!playerUiActive() || subtitle == null || group == null) return;
        StringBuilder sb = new StringBuilder();
        for (Cue c : group.cues) {
            if (c.text == null) continue;
            if (sb.length() > 0) sb.append('\n');
            int at = sb.length();
            sb.append(c.text);
            // The file's own line breaks (made for narrow screens) become spaces and the width cap wraps instead; "- " lines are two speakers, kept apart
            for (int i = at; i < sb.length() - 1; i++)
                if (sb.charAt(i) == '\n' && sb.charAt(i + 1) != '-' && sb.charAt(i + 1) != '\u2013') sb.setCharAt(i, ' ');
        }
        if (sb.length() != 0) {
            boolean sinhala = sb.chars().anyMatch(c -> c >= 0x0d80 && c <= 0x0dff);
            if (sinhala != styledSinhala) styleSubtitle(sinhala);
        }
        subtitle.setText(sb);
        subtitle.setVisibility(sb.length() == 0 ? View.GONE : View.VISIBLE);
    }

    private android.graphics.Typeface sinTypeface;
    private boolean sinFontAttempted, styledSinhala;
    private int subtitleRequest;   // the newest subtitle download: an older one (or a retry of it) is dropped when you pick something else

    private boolean playerUiActive() {
        return player != null && !sessionEnding && !isFinishing() && !isDestroyed() && !offScreen;
    }

    private boolean currentPlayerUi(ExoPlayer expected) {
        return expected != null && player == expected && playerUiActive();
    }

    private void styleSubtitle(boolean sinhala) {
        if (sinhala && !sinFontAttempted) {
            sinFontAttempted = true;
            try { sinTypeface = android.graphics.Typeface.createFromAsset(getAssets(), "NotoSansSinhala-Regular.ttf"); }
            catch (RuntimeException ignored) { /* Keep the system font. */ }
        }
        styledSinhala = sinhala;
        subtitle.setTypeface(sinhala ? sinTypeface : null);
        subtitle.setTextSize((sinhala ? 20f : 22f) * Subs.size() / 100);
    }

    /** Subtitle size, background and distance from the bottom: 22 sp and 20 dp, changed by the Subtitles panel. */
    void placeSubtitle() {
        styleSubtitle(styledSinhala);
        subtitle.setBackgroundColor((Subs.background() * 255 / 100) << 24);
        subtitle.setTextColor(Subs.color());
        ((FrameLayout.LayoutParams) subtitle.getLayoutParams()).bottomMargin = dp(Math.max(0, 20 + Subs.offset()));
        subtitle.requestLayout();
    }

    /** The subtitle panel (size, position, timing), with a sample line on screen when nothing is being said right now. */
    void subtitleStyle() {
        if (subtitle.getVisibility() != View.VISIBLE) { subtitle.setText(App.t(R.string.player_subs_sample)); subtitle.setVisibility(View.VISIBLE); }
        Subs.panel(this, true, this::placeSubtitle, () -> showCues(player.getCurrentCues()));
    }

    void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        root.setDefaultFocusHighlightEnabled(false);   // a remote key would grey out the whole picture
        surface = new SurfaceView(this);
        root.addView(surface, new FrameLayout.LayoutParams(-1, -1));
        texture = new android.view.TextureView(this);
        texture.setVisibility(View.GONE);
        root.addView(texture, new FrameLayout.LayoutParams(-1, -1));
        root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            fit();
            if (r - l != or - ol) {
                subtitle.setMaxWidth((r - l) * 3 / 4);   // long lines wrap in two instead of running edge to edge
                debug.setMaxWidth((r - l) * 3 / 5);      // the panel never takes more than 60% of the width
            }
        });

        subtitle = new TextView(this);
        subtitle.setGravity(Gravity.CENTER);
        subtitle.setShadowLayer(6, 0, 0, Color.BLACK);
        subtitle.setPadding(dp(10), dp(4), dp(10), dp(4));
        subtitle.setVisibility(View.GONE);
        root.addView(subtitle, new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));
        placeSubtitle();

        spinner = new Home.Spinner(this);
        root.addView(spinner, new FrameLayout.LayoutParams(dp(56), dp(56), Gravity.CENTER));

        notice = new TextView(this);
        notice.setTextColor(Color.WHITE);
        notice.setTextSize(18);
        notice.setBackgroundColor(0xAA000000);
        notice.setPadding(dp(14), dp(6), dp(14), dp(6));
        notice.setVisibility(View.GONE);
        FrameLayout.LayoutParams np = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        np.topMargin = dp(80);
        root.addView(notice, np);

        // Swipe indicator (brightness on the left half, volume on the right half)
        gesture = new LinearLayout(this);
        gesture.setOrientation(LinearLayout.VERTICAL);
        gesture.setGravity(Gravity.CENTER_HORIZONTAL);
        gesture.setPadding(dp(16), dp(14), dp(16), dp(12));
        GradientDrawable gbg = new GradientDrawable();
        gbg.setCornerRadius(dp(18));
        gbg.setColor(0xB0000000);
        gesture.setBackground(gbg);
        gestureIcon = new ImageView(this);
        gestureIcon.setColorFilter(Color.WHITE);
        gesture.addView(gestureIcon, new LinearLayout.LayoutParams(dp(28), dp(28)));
        // A vertical bar that fills from the bottom, like the finger's up and down
        FrameLayout track = new FrameLayout(this);
        track.setBackground(Home.rounded(0x40FFFFFF, dp(4)));
        gestureFill = new View(this);
        gestureFill.setBackground(Home.rounded(Home.ACCENT, dp(4)));
        track.addView(gestureFill, new FrameLayout.LayoutParams(-1, 0, Gravity.BOTTOM));
        LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(dp(8), dp(GESTURE_BAR_DP));
        gp.topMargin = dp(10);
        gesture.addView(track, gp);
        gestureText = new TextView(this);
        gestureText.setTextColor(Color.WHITE);
        gestureText.setTextSize(13);
        gestureText.setPadding(0, dp(6), 0, 0);
        gestureText.setSingleLine(true);
        gestureText.setGravity(Gravity.CENTER);
        gesture.addView(gestureText, new LinearLayout.LayoutParams(dp(48), -2));   // fixed: "100%" fits and the "%" never wraps away
        gesture.setVisibility(View.GONE);
        root.addView(gesture, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));

        // Everything that hides after a few seconds lives in one overlay
        FrameLayout overlay = new FrameLayout(this);

        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        int pad = dp(16);
        top.setPadding(dp(4), dp(10), pad, dp(26));
        topBar = top;
        top.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0xCC000000, 0x00000000}));
        ImageView back = circle(R.drawable.ic_p_back, 48, this::finish);
        top.addView(back);
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(dp(4), 0, 0, 0);
        title = new TextView(this);
        title.setTextColor(Color.WHITE);
        title.setTextSize(18);
        title.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        title.setSingleLine();
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        // A page's title carries the site name ("Game of Thrones | SiteName"): show just the title
        String shown = getIntent().getStringExtra("title");
        if (getIntent().hasExtra("pageTitle")) {
            String clean = History.cleanTitle(String.valueOf(getIntent().getStringExtra("pageTitle")), String.valueOf(getIntent().getStringExtra("site")));
            if (!clean.isEmpty()) shown = clean;
            // The show's own name when the page came from the catalog (a page title may be just the site's name)
            WebActivity pg = WebActivity.active;
            if (pg != null && pg.show != null && !pg.show.name.isEmpty() && !pg.show.name.equals("null")) shown = pg.show.name;
        }
        title.setText(shown);
        titles.addView(title);
        epLine = new TextView(this);
        epLine.setTextColor(0xCCFFFFFF);
        epLine.setTextSize(13);
        epLine.setSingleLine();
        epLine.setEllipsize(android.text.TextUtils.TruncateAt.END);
        epLine.setPadding(0, dp(2), 0, 0);
        epLine.setVisibility(View.GONE);
        titles.addView(epLine);
        top.addView(titles, new LinearLayout.LayoutParams(0, -2, 1));
        if (!App.tv) {   // a TV has More, Home
            ImageView house = circle(R.drawable.ic_p_home, 40, () -> Home.goHome(this));
            top.addView(house);
        }
        overlay.addView(top, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));

        // -10  PLAY  +10
        LinearLayout cluster = new LinearLayout(this);
        cluster.setGravity(Gravity.CENTER);
        rew = skip(R.drawable.ic_p_replay, -10000);
        playPause = circle(R.drawable.ic_p_play, 68, this::toggle);
        playPause.setColorFilter(Color.WHITE);
        fwd = skip(R.drawable.ic_p_forward, 10000);
        cluster.addView(rew);
        cluster.addView(playPause);
        cluster.addView(fwd);
        overlay.addView(cluster, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setPadding(pad, dp(30), pad, dp(10));
        bottomBar = bar;
        bar.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0x00000000, 0xCC000000}));
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        seek = new SeekBar(this);
        // A proper scrubbable timeline: finger-sized on phones and reachable with a TV remote.
        seek.setFocusable(App.tv);
        seek.setFocusableInTouchMode(false);
        seek.setMinimumHeight(dp(42));
        seek.setPadding(dp(10), dp(10), dp(10), dp(10));
        seek.setProgressTintList(android.content.res.ColorStateList.valueOf(Home.ACCENT));
        seek.setThumbTintList(android.content.res.ColorStateList.valueOf(Home.ACCENT));
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean user) {
                if (user) pending = p;
            }

            @Override public void onStartTrackingTouch(SeekBar s) { dragging = true; }

            @Override public void onStopTrackingTouch(SeekBar s) { dragging = false; commitSeek(); }
        });
        seek.setOnKeyListener((v, key, event) -> {
            if (key != KeyEvent.KEYCODE_DPAD_LEFT && key != KeyEvent.KEYCODE_DPAD_RIGHT) return false;
            if (event.getAction() == KeyEvent.ACTION_UP) commitSeek();
            return false;
        });
        time = new TextView(this);
        time.setTextColor(Color.WHITE);
        time.setTextSize(14);
        time.setPadding(0, 0, dp(10), 0);
        row.addView(time);
        LinearLayout.LayoutParams seekParams = new LinearLayout.LayoutParams(0, dp(46), 1);
        row.addView(seek, seekParams);
        timeTotal = new TextView(this);
        timeTotal.setTextColor(Color.WHITE);
        timeTotal.setTextSize(14);
        timeTotal.setPadding(dp(10), 0, 0, 0);
        row.addView(timeTotal);
        bar.addView(row);
        // One row of icon buttons: Previous / Next episode, Quality, Audio, Sub / Dub, Episodes, Servers, Subtitles, More (speed,
        // boosts, zoom, from the start), Cast, Full screen. What each is set to shows under the title. Down puts the remote on them.
        chipRow = new LinearLayout(this);
        chipRow.setGravity(Gravity.CENTER);
        chipRow.setPadding(0, dp(4), 0, dp(4));   // room for the focus ring, top and bottom
        chipRow.setClipChildren(false);
        chipRow.setClipToPadding(false);
        bar.setClipChildren(false);
        chipPrev = chip(R.drawable.ic_p_prev, () -> { int[] n = episodeStep(-1); if (n != null) playEpisode(n[0], n[1]); else playChannel(channelStep(-1)); });
        chipNext = chip(R.drawable.ic_p_next, () -> { int[] n = episodeStep(1); if (n != null) playEpisode(n[0], n[1]); else playChannel(channelStep(1)); });
        chipQuality = chip(R.drawable.ic_p_quality, this::pickQuality);
        chipAudio = chip(R.drawable.ic_p_language, () -> pickTrack(player.getCurrentTracks(), C.TRACK_TYPE_AUDIO, App.t(R.string.player_audio), false));
        chipDub = chip(R.drawable.ic_p_language, this::pickSubDub);
        chipEpisodes = chip(R.drawable.ic_p_episodes, () -> {
            if (shelfOpen) { closePanel(); return; }   // pressed again: the strip closes
            if (sibs.size() > 1) channelsShelf(); else if (seriesInfo != null) episodesPanel(); else moreShelf();
        });
        chipServers = chip(R.drawable.ic_p_servers, () -> pickServer());
        chipSubs = chip(R.drawable.ic_p_subs, () -> pickTrack(player.getCurrentTracks(), C.TRACK_TYPE_TEXT, App.t(R.string.player_subtitles), true));
        chipDownload = chip(R.drawable.ic_download, this::confirmDownload);
        chipMore = chip(R.drawable.ic_p_tune, this::more);
        chipCast = chip(R.drawable.ic_p_cast, () -> { if (casting != null) openRemote(); else pickTv(); });
        chipRotate = chip(R.drawable.ic_p_fullscreen, () -> setRequestedOrientation(landscape()
            ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE));
        // Quick playback speeds sit directly above the main control buttons for easy thumb access.
        speedRow = new LinearLayout(this);
        speedRow.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        speedRow.setPadding(0, dp(2), dp(4), dp(2));
        for (int i = 0; i < QUICK_SPEEDS.length; i++) {
            final int speedIndex = i;
            final float speed = QUICK_SPEEDS[i];
            TextView button = new TextView(this);
            button.setText(speedLabel(speed));
            button.setTextSize(13);
            button.setGravity(Gravity.CENTER);
            button.setMinWidth(dp(52));
            button.setMinHeight(dp(48));
            button.setPadding(dp(11), dp(10), dp(11), dp(10));
            button.setFocusable(App.tv);
            button.setFocusableInTouchMode(false);
            button.setClickable(true);
            button.setContentDescription("Kecepatan " + speedLabel(speed));
            button.setOnClickListener(v -> {
                if (playerUiActive()) {
                    player.setPlaybackSpeed(speed);
                    showControls();
                    refreshSpeedButtons();
                }
            });
            button.setOnFocusChangeListener((v, focused) -> styleSpeedButton(speedIndex));
            speedButtons[i] = button;
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-2, -2);
            bp.leftMargin = dp(4);
            speedRow.addView(button, bp);
        }
        LinearLayout.LayoutParams speedRowParams = new LinearLayout.LayoutParams(-1, -2);
        speedRowParams.bottomMargin = dp(4);
        bar.addView(speedRow, speedRowParams);
        bar.addView(chipRow, new LinearLayout.LayoutParams(-1, -2));
        refreshSpeedButtons();
        overlay.addView(bar, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        controls = overlay;
        root.addView(overlay, new FrameLayout.LayoutParams(-1, -1));

        // Persistent edge timeline: like the system brightness/volume slider, it stays
        // visible when the full player controls fade away.
        miniSeek = new SeekBar(this);
        miniSeek.setMax(1000);
        miniSeek.setProgress(0);
        miniSeek.setFocusable(App.tv);
        miniSeek.setFocusableInTouchMode(false);
        miniSeek.setPadding(dp(8), 0, dp(8), 0);
        miniSeek.setMinimumHeight(dp(20));
        // A slim rounded track and a compact circular thumb, close to Android's
        // brightness/volume control rather than the large default media SeekBar.
        GradientDrawable timelineTrack = new GradientDrawable();
        timelineTrack.setShape(GradientDrawable.RECTANGLE);
        timelineTrack.setCornerRadius(dp(2));
        timelineTrack.setColor(0x80FFFFFF);
        timelineTrack.setSize(-1, dp(3));
        GradientDrawable filled = new GradientDrawable();
        filled.setShape(GradientDrawable.RECTANGLE);
        filled.setCornerRadius(dp(2));
        filled.setColor(Home.ACCENT);
        filled.setSize(-1, dp(3));
        android.graphics.drawable.ClipDrawable clipped = new android.graphics.drawable.ClipDrawable(
            filled, Gravity.LEFT, android.view.Gravity.HORIZONTAL_GRAVITY_MASK);
        android.graphics.drawable.LayerDrawable timeline = new android.graphics.drawable.LayerDrawable(
            new android.graphics.drawable.Drawable[]{timelineTrack, clipped});
        timeline.setId(0, android.R.id.background);
        timeline.setId(1, android.R.id.progress);
        miniSeek.setProgressDrawable(timeline);
        GradientDrawable knob = new GradientDrawable();
        knob.setShape(GradientDrawable.OVAL);
        knob.setColor(Color.WHITE);
        knob.setStroke(dp(2), Home.ACCENT);
        knob.setSize(dp(12), dp(12));
        miniSeek.setThumb(knob);
        miniSeek.setThumbOffset(dp(6));
        // Minimal seek indicator: no center capsule or text over the video.
        // Keep the interactive slider close to the lower edge, on a transparent track.
        scrubHud = new FrameLayout(this);
        scrubHud.setBackgroundColor(Color.TRANSPARENT);
        scrubHud.setPadding(0, 0, 0, 0);
        scrubLabel = new TextView(this);
        scrubLabel.setVisibility(View.GONE);
        scrubHud.addView(scrubLabel, new FrameLayout.LayoutParams(0, 0));
        final Runnable hideScrubHud = () -> { if (!dragging && !App.tv) scrubHud.setVisibility(View.GONE); };
        miniSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar b, int value, boolean fromUser) {
                if (fromUser && player != null) {
                    long duration = player.getDuration();
                    if (duration > 0 && duration != C.TIME_UNSET) {
                        pending = duration * value / 1000L;
                        time.setText(clock(pending));
                        if (seek != null) seek.setProgress((int) pending);
                        if (scrubLabel != null) scrubLabel.setText(clock(pending) + " / " + clock(duration));
                    }
                }
            }
            @Override public void onStartTrackingTouch(SeekBar b) {
                dragging = true;
                scrubHud.setVisibility(View.VISIBLE);
                App.main.removeCallbacks(hideScrubHud);
                // Avoid popping the full control panel up while using this slim slider.
            }
            @Override public void onStopTrackingTouch(SeekBar b) {
                dragging = false;
                commitSeek();
                if (!App.tv) App.main.postDelayed(hideScrubHud, 1800);
            }
        });
        miniSeek.setOnKeyListener((v, key, event) -> {
            if (key != KeyEvent.KEYCODE_DPAD_LEFT && key != KeyEvent.KEYCODE_DPAD_RIGHT) return false;
            if (event.getAction() == KeyEvent.ACTION_UP) commitSeek();
            return false;
        });
        miniSeek.setOnFocusChangeListener((v, focused) -> {
            if (focused) {
                scrubHud.setVisibility(View.VISIBLE);
                App.main.removeCallbacks(hideScrubHud);
            } else if (!App.tv && !dragging) App.main.postDelayed(hideScrubHud, 1800);
        });
        FrameLayout.LayoutParams hudTrack = new FrameLayout.LayoutParams(-1, dp(18), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        scrubHud.addView(miniSeek, hudTrack);
        FrameLayout.LayoutParams hudParams = new FrameLayout.LayoutParams(-1, dp(22), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        hudParams.leftMargin = dp(12);
        hudParams.rightMargin = dp(12);
        hudParams.bottomMargin = dp(8);
        overlay.addView(scrubHud, hudParams);
        scrubHud.setVisibility(App.tv ? View.VISIBLE : View.GONE);
        tip = new TextView(this);
        tip.setTextColor(Color.WHITE);
        tip.setTextSize(14);
        tip.setSingleLine();
        tip.setPadding(dp(12), dp(6), dp(12), dp(6));
        GradientDrawable tbg = new GradientDrawable();
        tbg.setCornerRadius(dp(8));
        tbg.setColor(0xFF16131C);   // solid: it can sit over the LIVE mark
        tip.setBackground(tbg);
        tip.setVisibility(View.GONE);
        overlay.addView(tip, new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START));

        // Skip intro / Skip recap / Next episode: bottom right, over the picture, also while the controls are hidden
        skipBtn = new TextView(this);
        skipBtn.setTextColor(Color.WHITE);
        skipBtn.setTextSize(15);
        skipBtn.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        skipBtn.setPadding(dp(18), dp(9), dp(18), dp(9));
        skipBtn.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_p_next, 0, 0, 0);
        skipBtn.setCompoundDrawablePadding(dp(6));
        skipBtn.setCompoundDrawableTintList(android.content.res.ColorStateList.valueOf(Color.WHITE));
        GradientDrawable sbg = new GradientDrawable(), sfocus = new GradientDrawable();   // the same faint dark backdrop as the play buttons, with a thin edge
        sbg.setCornerRadius(dp(22));
        sbg.setColor(0x73000000);
        sbg.setStroke(dp(1), 0x59FFFFFF);
        sfocus.setCornerRadius(dp(22));
        sfocus.setColor(0x73000000);
        sfocus.setStroke(dp(2), Color.WHITE);   // the remote is on it
        android.graphics.drawable.StateListDrawable sstates = new android.graphics.drawable.StateListDrawable();
        sstates.addState(new int[]{android.R.attr.state_focused}, sfocus);
        sstates.addState(new int[0], sbg);
        skipBtn.setBackground(sstates);
        skipBtn.setFocusable(true);
        skipBtn.setDefaultFocusHighlightEnabled(false);
        skipBtn.setVisibility(View.GONE);
        skipBtn.setOnClickListener(v -> pressSkip());
        FrameLayout.LayoutParams skp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
        skp.setMargins(0, 0, dp(24), dp(150));
        root.addView(skipBtn, skp);

        // The debug overlay: monospace, a panel down the whole right edge, never takes a touch (the controls under it still work)
        debug = new TextView(this);
        debug.setTypeface(android.graphics.Typeface.MONOSPACE);
        debug.setTextSize(App.tv ? 13 : 10.5f);
        debug.setTextColor(0xFFE8E8E8);
        debug.setBackgroundColor(0x99000000);
        debug.setPadding(dp(8), dp(5), dp(8), dp(5));
        debug.setClickable(false);
        debug.setFocusable(false);
        debug.setVisibility(View.GONE);
        root.addView(debug, new FrameLayout.LayoutParams(-2, -1, Gravity.END));

        // Keep the device-local clock visible even when playback controls fade out.
        wallClock = new TextView(this);
        wallClock.setTextColor(Color.WHITE);
        wallClock.setTextSize(14);
        wallClock.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        wallClock.setGravity(Gravity.CENTER);
        wallClock.setPadding(dp(10), dp(5), dp(10), dp(5));
        wallClock.setBackground(Home.rounded(0x99000000, dp(8)));
        wallClock.setClickable(false);
        wallClock.setFocusable(false);
        wallClock.setElevation(dp(24));
        wallClock.setVisibility(View.VISIBLE);
        wallClock.setAlpha(1f);
        wallClock.setText(new java.text.SimpleDateFormat("HH:mm", Locale.getDefault()).format(new java.util.Date()));
        FrameLayout.LayoutParams clockParams = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
        clockParams.setMargins(0, dp(12), dp(16), 0);
        root.addView(wallClock, clockParams);

        if (android.os.Build.VERSION.SDK_INT >= 28) getWindow().getAttributes().layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        root.setOnApplyWindowInsetsListener((v, in) -> {
            int l = 0, t = 0, r = 0, bt = 0;
            if (android.os.Build.VERSION.SDK_INT >= 28 && in.getDisplayCutout() != null) {
                l = in.getDisplayCutout().getSafeInsetLeft();
                t = in.getDisplayCutout().getSafeInsetTop();
                r = in.getDisplayCutout().getSafeInsetRight();
                bt = in.getDisplayCutout().getSafeInsetBottom();
            }
            cutTop = t;
            cutRight = r;
            debug.setPadding(dp(8), dp(10) + t, dp(8) + r, dp(10) + bt);   // clear of a camera cutout and the bottom edge
            FrameLayout.LayoutParams insetClockParams = (FrameLayout.LayoutParams) wallClock.getLayoutParams();
            insetClockParams.setMargins(0, dp(12) + t, dp(16) + r, 0);
            wallClock.setLayoutParams(insetClockParams);
            int pad2 = dp(16);
            topBar.setPadding(dp(4) + l, dp(10) + t, pad2 + r, dp(26));
            bottomBar.setPadding(pad2 + l, dp(30), pad2 + r, dp(10) + bt);
            return in;
        });
        root.setOnClickListener(v -> { if (panel != null) closePanel(); else if (controls.getVisibility() == View.VISIBLE) hideControls(); else showControls(); });
        root.setOnTouchListener(this::swipe);
        setContentView(root);
        // Start the clock only after buildUi() has created and attached it; onStart may have run earlier.
        if (wallClock != null) {
            wallClock.setVisibility(View.VISIBLE);
            wallClock.setAlpha(1f);
            wallClockTick.run();
            wallClock.bringToFront();
        }
        root.setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }

    // ---- swipe: up/down on the left half = brightness, on the right half = volume ----

    float downX, downY, startLevel;
    int swipeKind;   // 0 undecided, 1 brightness, 2 volume, -1 not a vertical swipe

    /** Settings, Player: swiping up and down on the picture changes the brightness (left half) and the volume (right half). On unless turned off. */
    static boolean swipeOn() {
        return App.prefs.getBoolean("swipeControls", true);
    }

    float brightnessNow() {
        float b = getWindow().getAttributes().screenBrightness;
        if (b >= 0) return b;
        try {
            return android.provider.Settings.System.getInt(getContentResolver(), android.provider.Settings.System.SCREEN_BRIGHTNESS) / 255f;
        } catch (android.provider.Settings.SettingNotFoundException e) {
            return 0.5f;
        }
    }

    float volumeNow() {
        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        return am.getStreamVolume(AudioManager.STREAM_MUSIC) / (float) am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
    }

    private android.view.GestureDetector taps;

    int holding;          // 1 = 2x forward, -1 = 2x back, 0 = not held
    float heldSpeed;
    long backTo;

    final Runnable backStep = new Runnable() {
        @Override public void run() {
            if (holding != -1 || player == null) return;
            backTo = Math.max(0, backTo - 500);   // half a second back every quarter second: 2x
            player.seekTo(backTo);
            if (backTo > 0) App.main.postDelayed(this, 250);
        }
    };

    void holdStart(boolean forward) {
        holding = forward ? 1 : -1;
        hideControls();   // just the picture and the 2x label while held
        notice.setText(forward ? "2x  \u25B6\u25B6" : "\u25C0\u25C0  2x");
        notice.setVisibility(View.VISIBLE);
        App.main.removeCallbacks(hideNotice);
        if (forward) {
            heldSpeed = player.getPlaybackParameters().speed;
            player.setPlaybackSpeed(2f);
        } else {
            backTo = player.getCurrentPosition();
            App.main.post(backStep);
        }
    }

    void holdEnd() {
        if (holding == 1) player.setPlaybackSpeed(heldSpeed);
        App.main.removeCallbacks(backStep);
        holding = 0;
        notice.setVisibility(View.GONE);
    }

    boolean swipe(View v, MotionEvent ev) {
        if (taps == null) taps = new android.view.GestureDetector(this, new android.view.GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return true; }

            // Hold: the right half plays at 2x, the left half goes back at 2x, until you let go
            @Override public void onLongPress(MotionEvent e) {
                if (swipeKind != 0 || player == null || player.isCurrentMediaItemLive()) return;
                MotionEvent c = MotionEvent.obtain(e);   // not a tap any more: the controls stay as they are
                c.setAction(MotionEvent.ACTION_CANCEL);
                v.onTouchEvent(c);
                c.recycle();
                holdStart(e.getX() > v.getWidth() / 2f);
            }

            @Override public boolean onDoubleTap(MotionEvent e) {
                float third = v.getWidth() / 3f;
                if (e.getX() < third) seekBy(-10000);
                else if (e.getX() > 2 * third) seekBy(10000);
                else toggle();
                return true;
            }
        });
        taps.onTouchEvent(ev);
        if (holding != 0) {
            if (ev.getActionMasked() == MotionEvent.ACTION_UP || ev.getActionMasked() == MotionEvent.ACTION_CANCEL) holdEnd();
            return true;
        }
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = ev.getX();
                downY = ev.getY();
                swipeKind = 0;
                centerScrubbing = false;
                return false;
            case MotionEvent.ACTION_MOVE: {
                if (centerScrubbing) {
                    if (player == null || player.isCurrentMediaItemLive()) return true;
                    long duration = player.getDuration();
                    if (duration <= 0 || duration == C.TIME_UNSET) return true;
                    float dx = ev.getX() - downX;
                    long delta = Math.round(duration * dx / (v.getWidth() * 1.5f));
                    centerScrubTarget = Math.max(0, Math.min(duration, centerScrubStart + delta));
                    pending = centerScrubTarget;
                    miniSeek.setProgress((int) (pending * 1000L / duration));
                    if (seek != null) seek.setProgress((int) pending);
                    time.setText(clock(pending));
                    scrubLabel.setText((delta >= 0 ? "+" : "−") + clock(Math.abs(delta)) + "   " + clock(pending) + " / " + clock(duration));
                    scrubLabel.bringToFront();
                    scrubHud.setVisibility(View.VISIBLE);
                    return true;
                }
                if (swipeKind < 0) return false;
                float dx = ev.getX() - downX, dy = ev.getY() - downY;
                if (swipeKind == 0) {
                    float slop = dp(14);
                    if (Math.abs(dx) > slop && Math.abs(dx) > Math.abs(dy)) {
                        if (!App.tv && player != null && !player.isCurrentMediaItemLive()
                            && Math.abs(dy) < slop && downX > v.getWidth() * 0.22f && downX < v.getWidth() * 0.78f
                            && downY > v.getHeight() * 0.22f && downY < v.getHeight() * 0.78f) {
                            long duration = player.getDuration();
                            if (duration > 0 && duration != C.TIME_UNSET) {
                                centerScrubbing = true;
                                centerScrubStart = player.getCurrentPosition();
                                centerScrubTarget = centerScrubStart;
                                dragging = true;
                                pending = centerScrubStart;
                                scrubHud.setVisibility(View.VISIBLE);
                                scrubLabel.setText("±00:00   " + clock(centerScrubStart) + " / " + clock(duration));
                                scrubLabel.bringToFront();
                                MotionEvent c = MotionEvent.obtain(ev);
                                c.setAction(MotionEvent.ACTION_CANCEL);
                                v.onTouchEvent(c);
                                c.recycle();
                                return true;
                            }
                        }
                        swipeKind = -1; return false;
                    }
                    if (Math.abs(dy) < slop) return false;
                    if (!swipeOn() || downX < dp(28) || downX > v.getWidth() - dp(28)) { swipeKind = -1; return false; }   // off in Settings, or the screen's edge (the system's back swipe)
                    swipeKind = downX < v.getWidth() / 2f ? 1 : 2;
                    startLevel = swipeKind == 1 ? brightnessNow() : volumeNow();
                    MotionEvent c = MotionEvent.obtain(ev);   // the view saw a press: end it so it does not count as a tap
                    c.setAction(MotionEvent.ACTION_CANCEL);
                    v.onTouchEvent(c);
                    c.recycle();
                }
                float level = Math.max(swipeKind == 1 ? 0.02f : 0f, Math.min(1f, startLevel - dy / (v.getHeight() * 0.7f)));
                if (swipeKind == 1) {
                    WindowManager.LayoutParams lp = getWindow().getAttributes();
                    lp.screenBrightness = level;
                    getWindow().setAttributes(lp);
                } else {
                    AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, Math.round(level * am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)), 0);
                }
                gestureIcon.setImageResource(swipeKind == 1 ? R.drawable.ic_p_sun : R.drawable.ic_p_volume);
                gestureFill.getLayoutParams().height = Math.round(level * dp(GESTURE_BAR_DP));
                gestureFill.requestLayout();
                gestureText.setText(Math.round(level * 100) + "%");
                FrameLayout.LayoutParams gl = (FrameLayout.LayoutParams) gesture.getLayoutParams();
                gl.gravity = (swipeKind == 1 ? Gravity.START : Gravity.END) | Gravity.CENTER_VERTICAL;
                gl.setMargins(dp(48), 0, dp(48), 0);
                gesture.setLayoutParams(gl);
                gesture.setVisibility(View.VISIBLE);
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                if (centerScrubbing) {
                    centerScrubbing = false;
                    dragging = false;
                    commitSeek();
                    miniSeek.bringToFront();
                    if (!App.tv) App.main.postDelayed(() -> { if (!dragging && scrubHud != null) scrubHud.setVisibility(View.GONE); }, 1800);
                    return true;
                }
                boolean was = swipeKind > 0;
                swipeKind = 0;
                if (was) App.main.postDelayed(() -> gesture.setVisibility(View.GONE), 600);
                return was;
            }
            default:
                return swipeKind > 0;
        }
    }

    /** A round icon button. Its name shows on a long press (phone) and is read out by TalkBack. */
    LinearLayout chip(int icon, Runnable action) {
        LinearLayout t = new LinearLayout(this);
        t.setGravity(Gravity.CENTER);
        ImageView img = new ImageView(this);
        img.setImageResource(icon);
        img.setColorFilter(Color.WHITE);
        t.addView(img, new LinearLayout.LayoutParams(dp(24), dp(24)));
        android.graphics.drawable.StateListDrawable bg = new android.graphics.drawable.StateListDrawable();
        GradientDrawable focused = new GradientDrawable(), pressed = new GradientDrawable();
        focused.setShape(GradientDrawable.OVAL);
        pressed.setShape(GradientDrawable.OVAL);
        focused.setColor(0x40FFFFFF);   // the remote's place: the app's white ring
        focused.setStroke(dp(2), Color.WHITE);
        pressed.setColor(0x33FFFFFF);
        bg.addState(new int[]{android.R.attr.state_focused}, focused);
        bg.addState(new int[]{android.R.attr.state_pressed}, pressed);
        t.setBackground(bg);
        t.setClickable(true);
        t.setFocusable(false);
        t.setOnClickListener(v -> { showControls(); action.run(); });
        t.setOnFocusChangeListener((v, has) -> { if (has) showTip(v); else if (!inRow()) tip.setVisibility(View.GONE); });
        chips.add(t);
        return t;
    }

    /** A white rounded badge with the letters cut out of it, like the CC icon: "SUB", "DUB". */
    android.graphics.drawable.Drawable badge(String text) {
        int w = dp(30), h = dp(20);
        android.graphics.Bitmap b = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888);
        android.graphics.Canvas c = new android.graphics.Canvas(b);
        android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.WHITE);
        c.drawRoundRect(0, 0, w, h, dp(4), dp(4), p);
        p.setXfermode(new android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR));
        p.setTypeface(android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD));
        p.setTextSize(dp(11));
        p.setTextAlign(android.graphics.Paint.Align.CENTER);
        p.setLetterSpacing(0.04f);
        android.graphics.Paint.FontMetrics fm = p.getFontMetrics();
        c.drawText(text, w / 2f, h / 2f - (fm.ascent + fm.descent) / 2, p);
        return new android.graphics.drawable.BitmapDrawable(getResources(), b);
    }

    /** Show or hide a button and give it its name (long press, TalkBack). What it is set to shows in the line under the title. */
    void show(LinearLayout t, boolean visible, String label) {
        t.setVisibility(visible ? View.VISIBLE : View.GONE);
        t.setContentDescription(label);
        t.setTooltipText(label);
        if (t == tipFor && tip.getVisibility() == View.VISIBLE) showTip(t);   // the state changed under the remote (subtitles off): the label above follows
    }

    static void show(TextView t, boolean visible, String text) {
        t.setVisibility(visible ? View.VISIBLE : View.GONE);
        t.setText(text);
    }

    /** "German", "English 5.1", "English · Commentary": the language first; a stream's own name only when it says more ("stream_4" doesn't). */
    static String labelOf(androidx.media3.common.Format f, int numbered, int n) {
        String lang = f.language != null && !f.language.equals("und") ? new Locale(f.language).getDisplayLanguage() : null;
        String label = f.label == null || f.label.matches("(?i)(stream|audio|track|subtitles?|text)[ _-]?\\d*") ? null : f.label;
        String name = lang == null ? (label != null ? label : App.t(numbered, n))
            : label == null || label.toLowerCase(Locale.ROOT).contains(lang.toLowerCase(Locale.ROOT)) ? (label != null ? label : lang) : lang + " \u00B7 " + label;
        return f.channelCount > 2 ? name + " " + (f.channelCount == 6 ? "5.1" : f.channelCount == 8 ? "7.1" : f.channelCount + "ch") : name;
    }

    /** "1080p" for 1080, "4K" for 2160 and up, "" when unknown. */
    static String heightLabel(int h) {
        return h <= 0 ? "" : h >= 2160 ? "4K" : h + "p";
    }

    // ---- defaults: the tallest picture Auto plays, and the audio language ----

    static final int[] QUALITY_CAPS = {0, 2160, 1440, 1080, 720, 480};   // Settings, Highest quality; 0 = this device decides
    static final String ORIGINAL = "orig";                                 // audioLang: the stream's own default track

    /**
     * What this device plays smoothly: its screen's height, and no more than 1080p with under 3 GB of memory or a player heap under
     * 256 MB (a 2.4 GB TV dropped frames at 4K), 720p under 1.5 GB or with a heap under 128 MB (an 80 MB one skipped frames at 1080p).
     */
    static int autoMaxHeight(Context c) {
        int screen = 0;
        try {
            for (android.view.Display.Mode m : c.getSystemService(android.hardware.display.DisplayManager.class).getDisplay(android.view.Display.DEFAULT_DISPLAY).getSupportedModes())
                screen = Math.max(screen, Math.min(m.getPhysicalWidth(), m.getPhysicalHeight()));
        } catch (RuntimeException ignored) { }
        android.app.ActivityManager am = c.getSystemService(android.app.ActivityManager.class);
        android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
        am.getMemoryInfo(mi);
        long mb = mi.totalMem >> 20;
        int memory = am.isLowRamDevice() || mb < 1536 || am.getMemoryClass() < 128 ? 720 : mb < 3072 || am.getMemoryClass() < 256 ? 1080 : Integer.MAX_VALUE;
        return Math.min(screen > 0 ? screen : 1080, memory);
    }

    static int maxHeight(Context c) {
        int set = App.prefs.getInt("maxQuality", 0);
        return set > 0 ? set : autoMaxHeight(c);
    }

    static String[] audioLanguages() {
        String set = App.prefs.getString("audioLang", ""), device = Locale.getDefault().getLanguage();
        return set.equals(ORIGINAL) ? new String[0] : set.isEmpty() || set.equals(device) ? new String[]{device} : new String[]{set, device};
    }

    /** A site's audio choice ("Hindi", "हिन्दी", "Hindi Dub") is the language set in Settings (Auto: the device's). */
    static boolean preferredLanguage(String label) {
        String set = App.prefs.getString("audioLang", "");
        if (set.equals(ORIGINAL)) return false;
        Locale l = new Locale(set.isEmpty() ? Locale.getDefault().getLanguage() : set);
        String have = label.trim().toLowerCase(Locale.ROOT);
        for (String name : new String[]{l.getDisplayLanguage(Locale.ENGLISH), l.getDisplayLanguage(l), l.getDisplayLanguage()}) {
            String n = name.toLowerCase(Locale.ROOT);
            if (!n.isEmpty() && (have.equals(n) || have.startsWith(n + " ") || have.startsWith(n + "("))) return true;
        }
        return false;
    }

    /** "1080p60": the height and, when the frame rate is known, the rate rounded (23.976 is 24, 59.94 is 60). */
    static String qualityLabel(int h, float fps) {
        String base = heightLabel(h);
        return base.isEmpty() || fps <= 0 ? base : base + Math.round(fps);
    }

    // The stream's frame rate, read off the frames' own timestamps: the shortest gap between two frames in a row. A slow decoder that
    // drops frames makes the gaps longer, never shorter, so the shortest gap is still the true frame duration.
    volatile float measuredFps;

    // The debug overlay (More, Debug overlay): PlayerStats keeps the numbers, the text refreshes once a second while it is on
    final PlayerStats stats = new PlayerStats();
    TextView debug;
    boolean debugOn;
    final long createdAt = SystemClock.elapsedRealtime();
    long readyAt;   // the first time the video was ready to play, for "opened in"
    static final long[] RETRY_WAIT = {2000, 4000, 8000, 15000, 30000};
    int retries;
    long lastRetryAt;
    final Runnable debugTick = new Runnable() {
        @Override public void run() {
            if (!debugOn || player == null || isFinishing() || offScreen) return;
            debug.setText(stats.text(player, PlayerActivity.this));
            App.main.postDelayed(this, 1000);
        }
    };

    void setDebug(boolean on) {
        debugOn = on;
        App.prefs.edit().putBoolean("playerDebug", on).apply();
        debug.setVisibility(on && !inPip ? View.VISIBLE : View.GONE);
        App.main.removeCallbacks(debugTick);
        if (on) debugTick.run();
    }
    private long fpsLastUs = -1, fpsMinGapUs = Long.MAX_VALUE;
    private int fpsFrames;
    static final float[] RATES = {23.976f, 24, 25, 29.97f, 30, 48, 50, 59.94f, 60, 100, 119.88f, 120};
    final androidx.media3.exoplayer.video.VideoFrameMetadataListener fpsMeter = (ptsUs, releaseNs, format, media) -> {
        long gap = ptsUs - fpsLastUs;
        fpsLastUs = ptsUs;
        if (gap > 4000 && gap < 200000) fpsMinGapUs = Math.min(fpsMinGapUs, gap);   // 5 to 250 frames a second; seeks and splices give odd gaps
        if (++fpsFrames < 40 || fpsMinGapUs == Long.MAX_VALUE) return;
        float fps = 1_000_000f / fpsMinGapUs, best = fps;
        for (float r : RATES) if (Math.abs(r - fps) / r < 0.03f) best = r;   // snap to a standard rate
        measuredFps = Math.max(measuredFps, best);   // a decoder that falls behind only ever reads low: keep the highest reading for this quality
        fpsMinGapUs = Long.MAX_VALUE;
        fpsFrames = 0;
    };

    // What each button shows right now: the actual quality, audio, subtitles, speed, zoom, server and episode
    void refreshChips() {
        if (player == null) return;
        Tracks t = player.getCurrentTracks();
        WebActivity page = WebActivity.active;
        String cur = "";
        if (page != null) for (String[] v : page.servers.values()) if (!v[1].isEmpty()) cur = v[0];
        show(chipServers, page != null && !page.servers.isEmpty(), cur.isEmpty() ? App.t(R.string.player_servers) : App.t(R.string.player_servers_now, cur));
        int video = 0, audio = 0, text = 0;
        String audioNow = "", textNow = null;
        for (Tracks.Group g : t.getGroups()) {
            for (int i = 0; i < g.length; i++) {
                if (!g.isTrackSupported(i)) continue;
                if (g.getType() == C.TRACK_TYPE_VIDEO) video++;
                else if (g.getType() == C.TRACK_TYPE_AUDIO) { audio++; if (g.isTrackSelected(i)) audioNow = labelOf(g.getTrackFormat(i), R.string.player_audio_n, audio); }
                else if (g.getType() == C.TRACK_TYPE_TEXT) { text++; if (g.isTrackSelected(i)) textNow = labelOf(g.getTrackFormat(i), R.string.player_subs_n, text); }
            }
        }
        boolean manual = false;
        for (TrackSelectionOverride o : player.getTrackSelectionParameters().overrides.values()) if (o.getType() == C.TRACK_TYPE_VIDEO) manual = true;
        androidx.media3.common.Format vf = player.getVideoFormat();
        float rate = vf != null && vf.frameRate > 0 ? vf.frameRate : measuredFps;
        String h = vf == null ? "" : qualityLabel(vf.height, rate);
        String pq = "";
        if (page != null) for (String[] v : page.qualities.values()) if (!v[1].isEmpty()) pq = v[0];
        if (video <= 1 && page != null && !page.qualities.isEmpty()) {
            // The page's own quality list
            show(chipQuality, true, App.t(R.string.player_quality_now, pq.isEmpty() ? (h.isEmpty() ? App.t(R.string.player_auto) : h) : pq));
        } else show(chipQuality, video > 1, App.t(R.string.player_quality_now, manual ? h : h.isEmpty() ? App.t(R.string.player_auto) : App.t(R.string.player_auto_quality, h)));
        show(chipAudio, audio > 1, App.t(R.string.player_audio_now, audioNow));
        boolean subsOn = textNow != null;
        String off = App.t(R.string.player_off);
        show(chipSubs, text > 0 || canSearchSubs(), App.t(R.string.player_subs_now, subsOn ? textNow : off));
        float sp = player.getPlaybackParameters().speed;
        refreshSpeedButtons();
        show(chipDownload, canDownload(), App.t(R.string.player_download));
        show(chipMore, true, App.t(R.string.player_more));
        int[] next = episodeStep(1), prev = episodeStep(-1);
        Iptv.Channel up = channelStep(1), dn = channelStep(-1);   // a live channel: the same three buttons move through its category
        show(chipPrev, prev != null || dn != null, prev != null ? App.t(R.string.player_prev_episode, prev[0], prev[1]) : dn != null ? dn.name : "");
        boolean movie = seriesInfo == null && !getIntent().hasExtra("mime");   // a movie: the same button offers other movies
        show(chipEpisodes, seriesInfo != null || up != null || movie, App.t(up != null ? R.string.player_channels : movie ? R.string.player_more_watch : R.string.player_episodes));
        show(chipNext, next != null || up != null, next != null ? App.t(R.string.player_next_episode, next[0], next[1]) : up != null ? up.name : "");
        String sd = subDubNow();
        show(chipDub, subDub().size() >= 2, App.t(R.string.player_sub_dub, sd));
        if (!sd.equals(chipDub.getTag())) {   // its icon says which: SUB or DUB (or the first letters of another, like HIN)
            chipDub.setTag(sd);
            ImageView img = (ImageView) chipDub.getChildAt(0);
            img.setImageDrawable(badge(sd.isEmpty() ? "SUB" : sd.substring(0, Math.min(3, sd.length())).toUpperCase(Locale.ROOT)));
            img.getLayoutParams().width = dp(30);
            img.requestLayout();
        }
        show(chipCast, !App.tv && (casting != null || Cast.any()), casting != null ? App.t(R.string.cast_playing_on, casting) : App.t(R.string.cast_to_tv));
        // Under the title: the episode, then what is picked (quality, audio, Sub / Dub, subtitles, server)
        List<String> info = new ArrayList<>();
        if (!epText.isEmpty()) info.add(epText);
        String q = !pq.isEmpty() ? pq : h;
        if (!q.isEmpty()) info.add(q);
        if (audio > 1 && !audioNow.isEmpty()) info.add(audioNow);   // only when there is a choice ("Audio 1" says nothing)
        if (subDub().size() >= 2) info.add(sd);
        if (subsOn) info.add("CC " + textNow);
        if (!cur.isEmpty()) info.add(cur);
        if (sp != 1f) info.add(speedLabel(sp));
        epLine.setText(String.join("  \u00B7  ", info));
        epLine.setVisibility(info.isEmpty() ? View.GONE : View.VISIBLE);
        ((ImageView) chipRotate.getChildAt(0)).setImageResource(landscape() ? R.drawable.ic_p_fullscreen_exit : R.drawable.ic_p_fullscreen);
        show(chipRotate, !App.tv, App.t(landscape() ? R.string.player_portrait : R.string.player_full_screen));
        fitChips();
    }

    private void styleSpeedButton(int index) {
        if (index < 0 || index >= speedButtons.length || speedButtons[index] == null) return;
        TextView button = speedButtons[index];
        boolean selected = player != null && Math.abs(player.getPlaybackParameters().speed - QUICK_SPEEDS[index]) < 0.001f;
        boolean focused = button.hasFocus();
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(9));
        bg.setColor(selected ? Home.ACCENT : 0xB31B1822);
        bg.setStroke(dp(focused ? 2 : 1), focused ? Color.WHITE : selected ? Home.ACCENT : 0x66888888);
        button.setBackground(bg);
        button.setTextColor(selected ? Color.BLACK : Color.WHITE);
        button.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
    }

    private void refreshSpeedButtons() {
        for (int i = 0; i < speedButtons.length; i++) styleSpeedButton(i);
    }

    // One compact centred row of icon buttons; on a narrow screen they shrink to fit, never wrapping.
    // Rebuilt only when what is shown changes, so the remote keeps its place.
    void fitChips() {
        StringBuilder key = new StringBuilder(landscape() ? "L" : "P");
        for (LinearLayout c : chips) key.append(c.getVisibility() == View.VISIBLE ? '1' : '0');
        if (key.toString().equals(chipLayoutKey)) return;
        chipLayoutKey = key.toString();
        View had = getCurrentFocus();
        chipRow.removeAllViews();
        int n = 0;
        for (LinearLayout c : chips) if (c.getVisibility() == View.VISIBLE) n++;
        int max = getResources().getDisplayMetrics().widthPixels - 2 * dp(24);
        int size = n == 0 ? dp(48) : Math.min(dp(48), max / n);
        // Left: what moves between videos (Previous, Next, Episodes or Channels). Right: how this one plays (quality, audio, subtitles, More...)
        List<LinearLayout> order = new ArrayList<>(java.util.Arrays.asList(chipPrev, chipNext, chipEpisodes));
        for (LinearLayout c : chips) if (!order.contains(c)) order.add(c);
        for (int i = 0; i < order.size(); i++) {
            LinearLayout c = order.get(i);
            if (c.getParent() instanceof android.view.ViewGroup) ((android.view.ViewGroup) c.getParent()).removeView(c);
            if (i == 3) chipRow.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));   // the gap between the two groups
            if (c.getVisibility() == View.VISIBLE) chipRow.addView(c, new LinearLayout.LayoutParams(size, size));
        }
        if (had != null && chips.contains(had)) had.requestFocus();
    }

    /** The focused button's name in a small label just above it (a remote has no long press for the tooltip). */
    void showTip(View v) {
        CharSequence name = v.getContentDescription();
        if (name == null || name.length() == 0) { tip.setVisibility(View.GONE); return; }
        tipFor = v;
        tip.setText(name);
        tip.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int[] at = new int[2], base = new int[2];
        v.getLocationInWindow(at);
        controls.getLocationInWindow(base);
        int w = tip.getMeasuredWidth(), x = at[0] - base[0] + v.getWidth() / 2 - w / 2;
        tip.setTranslationX(Math.max(dp(8), Math.min(controls.getWidth() - w - dp(8), x)));
        tip.setTranslationY(at[1] - base[1] - tip.getMeasuredHeight() - dp(6));
        tip.setVisibility(View.VISIBLE);
    }

    // Put the remote on the action row (on) or give it back to play/seek (off)
    void rowFocus(boolean on) {
        LinearLayout first = null;
        for (LinearLayout c : chips) {
            c.setFocusableInTouchMode(on);   // the emulator/phone may be in touch mode; focus must still work
            c.setFocusable(on);
            if (on && first == null && c.getVisibility() == View.VISIBLE) first = c;
        }
        if (on) { showControls(); if (first != null) first.requestFocus(); }
    }

    boolean inRow() {
        View f = getCurrentFocus();
        return controls.getVisibility() == View.VISIBLE && f != null && chips.contains(f);
    }

    // The stream's own requests go through WARP like the page's did (and straight out for LAN or a site on the bypass list)
    void routeThroughWarp() {
        previousProxy = ProxySelector.getDefault();
        ProxySelector.setDefault(new ProxySelector() {
            @Override public List<Proxy> select(URI uri) {
                String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
                // LuluStream's tnmr.org CDN rejects the WARP egress with HTTP 403 in some cases,
                // although its embed is playable in WebView. Request these media hosts directly.
                if (host.equals("tnmr.org") || host.endsWith(".tnmr.org"))
                    return Collections.singletonList(Proxy.NO_PROXY);
                return Collections.singletonList(Warp.proxyFor(uri.getHost()));
            }

            @Override public void connectFailed(URI uri, SocketAddress a, IOException e) { }
        });
    }

    static final class Unwrapped implements DataSource {
        final DataSource up;
        byte[] buf = new byte[0];   // the answer's first bytes, or the whole unpacked piece
        int pos;
        boolean whole;

        Unwrapped(DataSource up) { this.up = up; }

        @Override public long open(androidx.media3.datasource.DataSpec spec) throws IOException {
            long length = up.open(spec);
            byte[] head = new byte[Unpng.SIG.length];
            int got = 0;
            for (int r; got < head.length && (r = up.read(head, got, head.length - got)) > 0; ) got += r;
            pos = 0;
            whole = false;
            buf = java.util.Arrays.copyOf(head, got);
            if (!Unpng.png(head, got)) return length;
            java.io.ByteArrayOutputStream all = new java.io.ByteArrayOutputStream(1 << 21);
            all.write(head, 0, got);
            byte[] chunk = new byte[1 << 16];
            for (int r; all.size() < Unpng.MAX && (r = up.read(chunk, 0, chunk.length)) > 0; ) all.write(chunk, 0, r);
            byte[] stream = Unpng.unwrap(all.toByteArray());
            buf = stream != null ? stream : all.toByteArray();   // a real picture stays what it was
            whole = true;
            return buf.length;
        }

        @Override public int read(byte[] to, int offset, int length) throws IOException {
            if (pos < buf.length) {
                int n = Math.min(length, buf.length - pos);
                System.arraycopy(buf, pos, to, offset, n);
                pos += n;
                return n;
            }
            return whole ? C.RESULT_END_OF_INPUT : up.read(to, offset, length);
        }

        @Override public void addTransferListener(androidx.media3.datasource.TransferListener l) { up.addTransferListener(l); }
        @Override public android.net.Uri getUri() { return up.getUri(); }
        @Override public Map<String, List<String>> getResponseHeaders() { return up.getResponseHeaders(); }
        @Override public void close() throws IOException { buf = new byte[0]; up.close(); }
    }


    private static String safeHost(String address) {
        try { return new URL(address).getHost(); }
        catch (Exception ignored) { return "unknown"; }
    }

    private static String responseHeaderValue(Map<String, List<String>> headers, String name) {
        if (headers == null || name == null) return "";
        for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
            if (entry.getKey() != null && name.equalsIgnoreCase(entry.getKey())
                    && entry.getValue() != null && !entry.getValue().isEmpty()) {
                String value = entry.getValue().get(0);
                return value == null ? "" : value.trim();
            }
        }
        return "";
    }

    private static String mediaRequestKind(android.net.Uri uri) {
        if (uri == null) return "unknown";
        String path = uri.getPath();
        if (path == null) return "unknown";
        String p = path.toLowerCase(Locale.ROOT);
        if (p.endsWith(".m3u8") || p.endsWith(".mpd")) return "playlist/manifest";
        if (p.matches(".*\\.(ts|m4s|mp4|m4v|cmfv|cmfa|aac|mp3|webm|vtt)$")) return "media segment/file";
        return "media request (extension not identified)";
    }

    /**
     * Apply the same destination policy as PublicMediaDataSource: direct/bypass
     * hosts must resolve publicly on-device; proxied hosts may use WARP tunnel DNS
     * when Android DNS cannot resolve them. Literal/private/special destinations
     * remain rejected by NuvioNetworkGuard in either path.
     */
    static URL validateMediaDestination(URL target) throws Exception {
        if (target == null) throw new SecurityException("Missing media URL");
        Proxy mediaProxy = Warp.proxyFor(target.getHost());
        return NuvioNetworkGuard.validateForProxy(target, mediaProxy);
    }

    /** Log only stage, host and exception metadata; never the full URL or query. */
    static void networkFailure(String stage, String address, Throwable error) {
        String host = safeHost(address);
        Throwable root = error;
        for (int i = 0; i < 8 && root != null && root.getCause() != null && root.getCause() != root; i++)
            root = root.getCause();
        String type = root == null ? "Unknown" : root.getClass().getSimpleName();
        String message = root == null || root.getMessage() == null ? "(no message)" : root.getMessage();
        Log.e(TAG, "media network failure stage=" + stage + " host=" + host
            + " exception=" + type + " message=" + message, error);
    }

    void startPlayer(String url) {
        playbackGeneration++;
        // Never write media URLs or request credentials to logcat.
        Log.i(TAG, "Starting playback");
        Map<String, String> headers = new HashMap<>();
        String ua = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Mobile Safari/537.36";
        try {
            JSONObject h = new JSONObject(getIntent().getStringExtra("headers"));
            for (java.util.Iterator<String> it = h.keys(); it.hasNext(); ) {
                String k = it.next();
                if (k.equalsIgnoreCase("User-Agent")) ua = h.getString(k); else headers.put(k, h.getString(k));
            }
        } catch (Exception ignored) { }
        // Cookies must be looked up for EACH HLS resource host. An HLS playlist can live on
        // virtuavixen.com while its .ts segments live on vv-video.b-cdn.net; sending the
        // playlist host's Cookie header to the CDN can make it return an HTML/WAF response
        // instead of MPEG-TS (Media3 then reports "Cannot find sync byte").
        for (String key : new ArrayList<>(headers.keySet())) {
            if (key.equalsIgnoreCase("Cookie")) headers.remove(key);
        }
        // Keep retry-gap timing scoped to this XDrama player session.
        if (getIntent().getBooleanExtra("xdramaDiagnostic", false))
            PublicMediaDataSource.resetXDramaDiagnosticClock();
        // StreamHub's public media transport validates each redirect before handing bytes to Media3.
        DataSource.Factory web = new PublicMediaDataSource.Factory(PlayerActivity.this, ua, headers,
            getIntent().getBooleanExtra("xdramaDiagnostic", false));
        // Validate the effective response URI after every redirect, before bytes reach the decoder.
        DataSource.Factory guardedWeb = () -> new DataSource() {
            final DataSource upstream = web.createDataSource();
            @Override public long open(androidx.media3.datasource.DataSpec spec) throws IOException {
                long length = upstream.open(spec);
                android.net.Uri effective = upstream.getUri();
                try {
                    if (effective == null) throw new SecurityException("Missing effective media URL");
                    URL effectiveUrl = new URL(effective.toString());
                    validateMediaDestination(effectiveUrl);
                    return length;
                } catch (Exception blocked) {
                    networkFailure("EFFECTIVE_URL", effective == null ? url : effective.toString(), blocked);
                    try { upstream.close(); } catch (Exception ignored) { }
                    throw new IOException("Media URL rejected by StreamHub network policy", blocked);
                }
            }
            @Override public int read(byte[] buffer, int offset, int length) throws IOException {
                return upstream.read(buffer, offset, length);
            }
            @Override public android.net.Uri getUri() { return upstream.getUri(); }
            @Override public Map<String, List<String>> getResponseHeaders() { return upstream.getResponseHeaders(); }
            @Override public void addTransferListener(androidx.media3.datasource.TransferListener listener) {
                upstream.addTransferListener(listener);
            }
            @Override public void close() throws IOException { upstream.close(); }
        };
        // Keep AnantPlay's Unpng transport compatibility: some sites wrap video chunks as PNG images.
        DataSource.Factory pieces = () -> new Unwrapped(guardedWeb.createDataSource());
        DataSource.Factory data = new androidx.media3.datasource.DefaultDataSource.Factory(this, pieces);   // downloaded subtitles are local files

        // IPTV passes its own media type ("" = let ExoPlayer read it off the URL); pages hand over HLS, DASH or a live FLV
        String mediaPath = Sniffer.path(url).toLowerCase(Locale.ROOT);
        String declaredMime = getIntent().hasExtra("contentMime") ? getIntent().getStringExtra("contentMime")
            : getIntent().hasExtra("mime") ? getIntent().getStringExtra("mime") : "";
        if (declaredMime == null) declaredMime = "";
        declaredMime = declaredMime.toLowerCase(Locale.ROOT).trim();
        // Keep explicit manifest types for playlist/container formats that need routing. For ordinary files,
        // let Media3 sniff the actual response bytes: scraper MIME labels are often generic or wrong, and
        // PNG-wrapped AnantPlay segments may unwrap to MPEG-TS even when the addon called them MP4.
        String mime = getIntent().getBooleanExtra("dash", false) || declaredMime.contains("dash") || declaredMime.equals(MimeTypes.APPLICATION_MPD)
            ? MimeTypes.APPLICATION_MPD
            : mediaPath.endsWith(".m3u8") || declaredMime.contains("mpegurl") || declaredMime.contains("m3u8") ? MimeTypes.APPLICATION_M3U8
            : mediaPath.endsWith(".mpd") ? MimeTypes.APPLICATION_MPD
            : declaredMime.equals(MimeTypes.VIDEO_MP4) ? MimeTypes.VIDEO_MP4
            : mediaPath.endsWith(".flv") || declaredMime.contains("x-flv") ? MimeTypes.VIDEO_FLV
            : mediaPath.endsWith(".ts") || declaredMime.contains("mp2t") ? MimeTypes.VIDEO_MP2T
            : "";
        MediaItem.Builder item = mediaItem = new MediaItem.Builder().setUri(url);
        if (!mime.isEmpty()) item.setMimeType(mime);
        List<MediaItem.SubtitleConfiguration> subs = subList = new ArrayList<>();
        List<String> found = getIntent().getStringArrayListExtra("subs");
        JSONObject pageSubLabels, pageSubFormats, pageSubLanguages;
        try { pageSubLabels = new JSONObject(String.valueOf(getIntent().getStringExtra("subLabels"))); }
        catch (org.json.JSONException e) { pageSubLabels = new JSONObject(); }
        try { pageSubFormats = new JSONObject(String.valueOf(getIntent().getStringExtra("subFormats"))); }
        catch (org.json.JSONException e) { pageSubFormats = new JSONObject(); }
        try { pageSubLanguages = new JSONObject(String.valueOf(getIntent().getStringExtra("subLanguages"))); }
        catch (org.json.JSONException e) { pageSubLanguages = new JSONObject(); }
        for (int i = 0; found != null && i < found.size(); i++) {
            String s = found.get(i), pageLabel = pageSubLabels.optString(s);
            String subPath = Sniffer.path(s).toLowerCase(Locale.ROOT);
            String declaredFormat = pageSubFormats.optString(s,"").toLowerCase(Locale.ROOT);
            String subMime = declaredFormat.contains("ass") || declaredFormat.contains("ssa") || subPath.endsWith(".ass") || subPath.endsWith(".ssa")
                ? MimeTypes.TEXT_SSA
                : declaredFormat.contains("subrip") || declaredFormat.equals("srt") || declaredFormat.contains("x-srt") || subPath.endsWith(".srt")
                    ? MimeTypes.APPLICATION_SUBRIP
                    : declaredFormat.contains("vtt") || declaredFormat.contains("webvtt") || subPath.endsWith(".vtt")
                        ? MimeTypes.TEXT_VTT : MimeTypes.APPLICATION_SUBRIP;
            String subLang = pageSubLanguages.optString(s,"");
            // Keep remote tracks as a fallback. The preferred path downloads and sniffs the actual bytes below,
            // so extensionless URLs and servers with misleading Content-Type headers still work.
            MediaItem.SubtitleConfiguration.Builder subConfig = new MediaItem.SubtitleConfiguration.Builder(Uri.parse(s))
                .setId("addon-inline-" + i).setMimeType(subMime)
                .setLabel(pageLabel.isEmpty() ? App.t(R.string.player_subs_file, i + 1, fileName(s)) : pageLabel);
            if (!subLang.isEmpty()) subConfig.setLanguage(subLang);
            subs.add(subConfig.build());
        }
        item.setSubtitleConfigurations(subs);

        // The subtitle renderer sees the clock moved by the Timing setting: an earlier clock shows subtitles later, a later one earlier
        DefaultRenderersFactory renderers = new DefaultRenderersFactory(this) {
            @Override protected void buildTextRenderers(android.content.Context c, androidx.media3.exoplayer.text.TextOutput out, android.os.Looper l, int mode,
                                                        ArrayList<androidx.media3.exoplayer.Renderer> list) {
                int from = list.size();
                super.buildTextRenderers(c, out, l, mode, list);
                for (int i = from; i < list.size(); i++) list.set(i, new androidx.media3.exoplayer.ForwardingRenderer(list.get(i)) {
                    @Override public void render(long pos, long elapsed) throws androidx.media3.exoplayer.ExoPlaybackException { super.render(pos - Subs.delayMs * 1000, elapsed); }

                    @Override public void resetPosition(long pos, boolean joining) throws androidx.media3.exoplayer.ExoPlaybackException { super.resetPosition(pos - Subs.delayMs * 1000, joining); }
                });
            }

            // The sound passes through the speech meter (untouched), for subtitle auto-sync
            @Override protected androidx.media3.exoplayer.audio.AudioSink buildAudioSink(android.content.Context c, boolean floatOut, boolean params) {
                return new androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(c).setEnableFloatOutput(floatOut).setEnableAudioTrackPlaybackParams(params)
                    .setAudioProcessors(new androidx.media3.common.audio.AudioProcessor[]{meter}).build();
            }
        };
        LoadErrorHandlingPolicy mediaLoadPolicy = new DefaultLoadErrorHandlingPolicy() {
            @Override public long getRetryDelayMsFor(LoadErrorHandlingPolicy.LoadErrorInfo loadErrorInfo) {
                // HTTP 429 is an explicit server rate-limit response. Treat it as fatal for
                // this load instead of letting Media3 immediately reopen the same URL.
                for (Throwable cause = loadErrorInfo.exception; cause != null; cause = cause.getCause()) {
                    if (cause instanceof HttpDataSource.InvalidResponseCodeException
                            && ((HttpDataSource.InvalidResponseCodeException) cause).responseCode == 429) {
                        Log.w(TAG, "loadRetrySuppressed status=429");
                        return C.TIME_UNSET;
                    }
                }
                return super.getRetryDelayMsFor(loadErrorInfo);
            }
        };
        DefaultMediaSourceFactory mediaSourceFactory = new DefaultMediaSourceFactory(data)
            .setLoadErrorHandlingPolicy(mediaLoadPolicy);
        player = new ExoPlayer.Builder(this, renderers.setEnableDecoderFallback(true).setMediaCodecSelector(PlayerActivity::decoders))
            .setMediaSourceFactory(mediaSourceFactory).setHandleAudioBecomingNoisy(true)
            .setLoadControl(new androidx.media3.exoplayer.DefaultLoadControl.Builder().setTargetBufferBytes(PlayerStats.bufferBytes(Runtime.getRuntime().maxMemory())).build()).build();
        xdramaDiag("player-created generation=" + playbackGeneration);
        player.setAudioAttributes(new androidx.media3.common.AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true);
        player.setVideoSurfaceView(surface);
        player.setSeekParameters(androidx.media3.exoplayer.SeekParameters.CLOSEST_SYNC);
        player.setVideoFrameMetadataListener(fpsMeter);
        // Its own audio session from the start, so the boosts attach to this video only (session 0 would be all of the phone's sound)
        player.setAudioSessionId(((AudioManager) getSystemService(AUDIO_SERVICE)).generateAudioSessionId());
        applyBoost(false);
        // Side-loaded subtitles stay off until picked on the Subtitles button. Audio: the language set in Settings or last picked on
        // the Audio button (a dub the stream offers), else the device's; "Original" keeps whatever the stream marks as its default.
        // Quality: Auto stops at what this device plays smoothly (maxHeight); a quality picked by hand is not limited
        // Add-on subtitle URLs are not enabled until their contents have been downloaded and identified.
        // This avoids showing a selectable track that silently fails because its extension/MIME is wrong.
        player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            .setPreferredAudioLanguages(audioLanguages()).setMaxVideoSize(Integer.MAX_VALUE, maxHeight(this)).build());
        player.addAnalyticsListener(stats);
        final ExoPlayer listenerPlayer = player;
        player.addListener(new Player.Listener() {
            @Override public void onMediaItemTransition(MediaItem item, int reason) {
                if (!currentPlayerUi(listenerPlayer)) return;
                String mediaHost = "unknown";
                try {
                    if (item != null && item.localConfiguration != null
                            && item.localConfiguration.uri != null
                            && item.localConfiguration.uri.getHost() != null)
                        mediaHost = item.localConfiguration.uri.getHost().toLowerCase(Locale.ROOT);
                } catch (Exception ignored) { }
                xdramaDiag("media-transition host=" + mediaHost + " reason=" + reason
                    + " generation=" + playbackGeneration);
            }

            @Override public void onPlaybackStateChanged(int s) {
                if (!currentPlayerUi(listenerPlayer)) return;
                xdramaDiag("player-state state=" + playbackStateName(s)
                    + " playWhenReady=" + listenerPlayer.getPlayWhenReady()
                    + " isPlaying=" + listenerPlayer.isPlaying()
                    + " generation=" + playbackGeneration);
                final int eventGeneration = playbackGeneration;
                if (s == Player.STATE_READY && readyAt == 0) readyAt = SystemClock.elapsedRealtime();
                if (spinner != null) spinner.setVisibility(s == Player.STATE_BUFFERING ? View.VISIBLE : View.GONE);
                if (s == Player.STATE_READY && getIntent().hasExtra("mime")) Iptv.played(channel());
                if (s == Player.STATE_READY && !scrobbled && listenerPlayer.getPlayWhenReady()) { scrobbled = true; scrobble("start"); }
                if (s == Player.STATE_READY && !subsTried) { subsTried = true; autoSubs(); loadSkips(listenerPlayer, eventGeneration); }
                if (s == Player.STATE_ENDED) {
                    resume.remove(base);
                    scrobble("stop");
                    int[] n = episodeStep(1);
                    if (n != null && !inPip) playEpisode(n[0], n[1]); else if (!inPip) finish();   // a series goes on with the next episode
                }
                update();
            }

            // Play and pause by the user (not buffering) go to Simkl; leaving the player sends the stop
            @Override public void onPlayWhenReadyChanged(boolean play, int reason) {
                if (!currentPlayerUi(listenerPlayer)) return;
                xdramaDiag("player-playWhenReady value=" + play + " reason=" + reason
                    + " state=" + playbackStateName(listenerPlayer.getPlaybackState())
                    + " generation=" + playbackGeneration);
                if (scrobbled) scrobble(play ? "start" : "pause");
            }

            @Override public void onIsPlayingChanged(boolean playing) {
                if (!currentPlayerUi(listenerPlayer)) return;
                xdramaDiag("player-isPlaying value=" + playing + " state="
                    + playbackStateName(listenerPlayer.getPlaybackState()) + " generation=" + playbackGeneration);
                update();
                updatePip();
                if (playing) hideAt = System.currentTimeMillis() + 3500; else showControls();
            }

            @Override public void onVideoSizeChanged(VideoSize v) {
                if (!currentPlayerUi(listenerPlayer)) return;
                measuredFps = 0;
                fpsMinGapUs = Long.MAX_VALUE;
                fpsFrames = 0;
                if (v.width > 0 && v.height > 0) {
                    float ratio = v.width * v.pixelWidthHeightRatio / v.height;
                    if (Math.abs(ratio - videoRatio) > 0.01f) barX = barY = -1;   // another picture shape: other bars
                    videoRatio = ratio;
                }
                fit();
                updatePip();
                refreshChips();
            }

            @Override public void onTracksChanged(Tracks t) {
                if (!currentPlayerUi(listenerPlayer)) return;
                refreshChips();
            }

            @Override public void onPlaybackParametersChanged(androidx.media3.common.PlaybackParameters p) {
                if (!currentPlayerUi(listenerPlayer)) return;
                refreshChips();
            }

            @Override public void onCues(CueGroup group) {
                if (!currentPlayerUi(listenerPlayer)) return;
                captureGeminiEmbeddedCues(group);
                showCues(group);
            }

            @Override public void onPlayerError(PlaybackException e) {
                if (!currentPlayerUi(listenerPlayer)) return;
                xdramaDiag("player-error code=" + e.getErrorCodeName()
                    + " errorCode=" + e.errorCode + " state=" + playbackStateName(listenerPlayer.getPlaybackState())
                    + " generation=" + playbackGeneration);
                if (reconnect(e)) return;
                // Some Nuvio providers expose an extension-labeled endpoint whose bytes are not
                // a valid MP4/known container. Fall back once to StreamHub's embedded WebView
                // media controls instead of leaving the user at an unsupported-container error.
                if ("ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED".equals(e.getErrorCodeName())
                    && getIntent().getBooleanExtra("nuvio_stream", false)
                    && !getIntent().getBooleanExtra("nuvio_web_fallback", false)) {
                    try {
                        Map<String,String> fallbackHeaders = new HashMap<>();
                        JSONObject h = new JSONObject(getIntent().getStringExtra("headers"));
                        for (java.util.Iterator<String> it = h.keys(); it.hasNext();) {
                            String k = it.next();
                            fallbackHeaders.put(k, h.optString(k, ""));
                        }
                        startActivity(NuvioResolverActivity.openDirectMedia(PlayerActivity.this,
                            getIntent().getStringExtra("url"), fallbackHeaders, String.valueOf(title.getText())));
                        finish();
                        return;
                    } catch (Exception fallbackError) {
                        Log.w(TAG, "Nuvio WebView fallback failed", fallbackError);
                    }
                }
                // Stremio-like source failover: a valid-looking scraper URL can still be
                // rejected by its CDN (403/404/5xx). Try the next distinct HTTP source
                // returned for this title, preserving that source's own headers and MIME.
                String playbackErrorCode = e.getErrorCodeName();
                boolean nuvioHttpFailure = "ERROR_CODE_IO_BAD_HTTP_STATUS".equals(playbackErrorCode);
                boolean nuvioNetworkFailure = "ERROR_CODE_IO_NETWORK_CONNECTION_FAILED".equals(playbackErrorCode)
                    || "ERROR_CODE_IO_UNSPECIFIED".equals(playbackErrorCode);
                if (getIntent().getBooleanExtra("nuvio_stream", false)
                    && (nuvioHttpFailure || nuvioNetworkFailure)) {
                    try {
                        int failedStatus = -1;
                        boolean dnsFailure = false;
                        String failedHost = android.net.Uri.parse(getIntent().getStringExtra("url")).getHost();
                        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
                            if (cause instanceof androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) {
                                androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException http =
                                    (androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) cause;
                                failedStatus = http.responseCode;
                                if (http.dataSpec != null && http.dataSpec.uri != null)
                                    failedHost = http.dataSpec.uri.getHost();
                                break;
                            }
                            if (cause instanceof java.net.UnknownHostException) dnsFailure = true;
                        }
                        org.json.JSONArray alternatives = new org.json.JSONArray(
                            getIntent().getStringExtra("nuvio_fallbacks"));
                        JSONObject next = null;
                        org.json.JSONArray remaining = new org.json.JSONArray();
                        for (int n = 0; n < alternatives.length(); n++) {
                            JSONObject candidate = alternatives.getJSONObject(n);
                            String candidateUrl = candidate.optString("url", "");
                            String candidateHost = android.net.Uri.parse(candidateUrl).getHost();
                            // DNS failure, rate limiting, or a failed CONNECT tunnel means this
                            // host is not a useful retry target. Move directly to a different host.
                            if ((dnsFailure || failedStatus == 429 || failedStatus == 502)
                                && failedHost != null && !failedHost.isEmpty()
                                && failedHost.equalsIgnoreCase(candidateHost)) continue;
                            if (next == null) next = candidate;
                            else remaining.put(candidate);
                        }
                        if (next != null) {
                            JSONObject nextHeaders = next.optJSONObject("headers");
                            Map<String,String> requestHeaders = new HashMap<>();
                            if (nextHeaders != null) {
                                for (java.util.Iterator<String> it = nextHeaders.keys(); it.hasNext();) {
                                    String key = it.next();
                                    requestHeaders.put(key, nextHeaders.optString(key, ""));
                                }
                            }
                            String nextUrl = next.optString("url", "");
                            if (!nextUrl.isEmpty()) {
                                String nextTitle = next.optString("title", "Sumber Nuvio berikutnya");
                                android.content.Intent retry = PlayerActivity.open(PlayerActivity.this,
                                    nextUrl, next.optString("mime", ""), requestHeaders,
                                    new ArrayList<String>(), nextTitle)
                                    .putExtra("addon_stream", true).putExtra("nuvio_stream", true)
                                    .putExtra("nuvio_provider", next.optString("provider", "Nuvio"))
                                    .putExtra("nuvio_fallbacks", remaining.toString());
                                String notice = dnsFailure
                                    ? "DNS host sumber gagal. Mencoba host sumber lain…"
                                    : failedStatus == 429
                                        ? "Server membatasi sumber ini (HTTP 429). Mencoba host lain…"
                                        : nuvioHttpFailure
                                            ? "Sumber ditolak server. Mencoba sumber Nuvio berikutnya…"
                                            : "Koneksi sumber gagal. Mencoba host Nuvio lain…";
                                Toast.makeText(PlayerActivity.this, notice, Toast.LENGTH_LONG).show();
                                startActivity(retry);
                                finish();
                                return;
                            }
                        }
                    } catch (Exception fallbackError) {
                        Log.w(TAG, "Nuvio source failover unavailable (" + fallbackError.getClass().getSimpleName() + ")");
                    }
                }
                Log.w(TAG, "playback error code=" + e.getErrorCodeName() + " addon=" + getIntent().getBooleanExtra("addon_stream", false));
                // which request failed and how: the answer's status, its address and what was sent with it
                for (Throwable c = e.getCause(); c != null; c = c.getCause()) {
                    if (c instanceof androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) {
                        androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException r = (androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) c;
                        String retryAfter = responseHeaderValue(r.headerFields, "Retry-After");
                        Log.w(TAG, "Media request failed: HTTP " + r.responseCode
                            + " host=" + (r.dataSpec == null || r.dataSpec.uri == null ? "" : r.dataSpec.uri.getHost())
                            + " request=" + mediaRequestKind(r.dataSpec == null ? null : r.dataSpec.uri)
                            + " retryAfter=" + (retryAfter.isEmpty() ? "(not supplied)" : retryAfter)
                            + " responseType=" + responseHeaderValue(r.headerFields, "Content-Type"));
                    } else if (c instanceof androidx.media3.datasource.HttpDataSource.HttpDataSourceException) {
                        androidx.media3.datasource.HttpDataSource.HttpDataSourceException failure =
                            (androidx.media3.datasource.HttpDataSource.HttpDataSourceException) c;
                        Log.w(TAG, "Media transport failed for host="
                            + (failure.dataSpec == null || failure.dataSpec.uri == null ? "" : failure.dataSpec.uri.getHost()));
                    } else if (c instanceof androidx.media3.common.ParserException) Log.w(TAG, "Media response parse failed: " + c.getMessage());
                }
                // Keep the failure code visible and selectable. A short Toast was disappearing or
                // getting clipped before users could read the Media3 error on streaming pages.
                String[] failedRequestUrl = { getIntent().getStringExtra("url") };
                String code = e.getErrorCodeName();
                StringBuilder detail = new StringBuilder(code == null ? "PLAYBACK_ERROR" : code);
                Throwable root = e;
                while (root.getCause() != null) root = root.getCause();
                String message = root.getMessage();
                if (message != null && !message.trim().isEmpty()) detail.append("\\n\\n").append(message.trim());
                for (Throwable c = e.getCause(); c != null; c = c.getCause()) {
                    if (c instanceof androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) {
                        androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException http =
                            (androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) c;
                        detail.append("\\n\\nHTTP status: ").append(http.responseCode);
                        if (http.dataSpec != null && http.dataSpec.uri != null) {
                            failedRequestUrl[0] = http.dataSpec.uri.toString();
                            detail.append("\\nHost: ").append(http.dataSpec.uri.getHost());
                            detail.append("\\nJenis permintaan: ").append(mediaRequestKind(http.dataSpec.uri));
                        }
                        String retryAfter = responseHeaderValue(http.headerFields, "Retry-After");
                        if (!retryAfter.isEmpty()) detail.append("\\nRetry-After: ").append(retryAfter);
                        if (http.responseCode == 429) {
                            detail.append("\\nServer membatasi permintaan (HTTP 429). StreamHub tidak akan mengulang permintaan ke host yang sama secara agresif.");
                            detail.append(retryAfter.isEmpty()
                                ? "\\nTunggu beberapa saat sebelum mencoba lagi atau gunakan sumber host lain."
                                : "\\nIkuti waktu/jeda yang ditentukan server pada Retry-After sebelum mencoba lagi.");
                        }
                        break;
                    }
                }
                // General handoff diagnostics for all sites. Presence only: never expose credential values.
                detail.append("\\n\\nDiagnostik handoff:")
                    .append("\\nAuthorization pada header WebView: ").append(getIntent().getBooleanExtra("handoffAuthObserved", false) ? "ya" : "tidak")
                    .append("\\nCookieManager untuk URL media: ").append(getIntent().getBooleanExtra("handoffCookieManagerPresent", false) ? "ada" : "tidak ada")
                    .append("\\nCookie terkirim oleh pemutar: ")
                    .append(PublicMediaDataSource.cookieDiagnosticFor(getIntent().getStringExtra("url")) == null
                        ? "belum tercatat"
                        : PublicMediaDataSource.cookieDiagnosticFor(getIntent().getStringExtra("url")))
                    .append("\\nReferer diteruskan: ").append(getIntent().getBooleanExtra("handoffRefererPresent", false) ? "ya" : "tidak")
                    .append("\\nOrigin diteruskan: ").append(getIntent().getBooleanExtra("handoffOriginPresent", false) ? "ya" : "tidak")
                    .append("\\nSitus: ").append(getIntent().getStringExtra("site") == null ? "unknown" : getIntent().getStringExtra("site"));
                LinearLayout errorBox = new LinearLayout(PlayerActivity.this);
                errorBox.setOrientation(LinearLayout.VERTICAL);
                errorBox.setPadding(32, 20, 32, 8);
                TextView errorText = new TextView(PlayerActivity.this);
                errorText.setText(detail.toString());
                errorText.setTextIsSelectable(true);
                errorText.setTextSize(16);
                errorBox.addView(errorText, new LinearLayout.LayoutParams(-1, -2));
                if (getIntent().getBooleanExtra("nuvio_stream", false)) {
                    TextView copyUrl = new TextView(PlayerActivity.this);
                    copyUrl.setText("⧉  SALIN URL SUMBER NUVIO");
                    copyUrl.setTextColor(0xFFFFFFFF);
                    copyUrl.setTextSize(14);
                    copyUrl.setGravity(Gravity.CENTER);
                    copyUrl.setPadding(18, 18, 18, 18);
                    copyUrl.setBackground(Home.rounded(0xFF18553B, 18));
                    LinearLayout.LayoutParams copyLp = new LinearLayout.LayoutParams(-1, -2);
                    copyLp.topMargin = 18;
                    errorBox.addView(copyUrl, copyLp);
                    copyUrl.setOnClickListener(v -> {
                        String copy = failedRequestUrl[0];
                        if (copy == null || copy.trim().isEmpty()) copy = getIntent().getStringExtra("url");
                        android.content.ClipboardManager clipboard =
                            (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                        if (clipboard != null && copy != null) {
                            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Nuvio source URL", copy));
                            Toast.makeText(PlayerActivity.this, "URL sumber Nuvio disalin", Toast.LENGTH_LONG).show();
                        }
                    });
                }
                new AlertDialog.Builder(PlayerActivity.this)
                    .setTitle("StreamHub tidak bisa memutar")
                    .setView(errorBox)
                    .setPositiveButton("Tutup", (dialog, which) -> {
                        setResult(RESULT_CANCELED);
                        finish();
                    })
                    .setNegativeButton("Salin kode", (dialog, which) -> {
                        android.content.ClipboardManager clipboard =
                            (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                        if (clipboard != null) clipboard.setPrimaryClip(
                            android.content.ClipData.newPlainText("StreamHub playback error", detail.toString()));
                        Toast.makeText(PlayerActivity.this, "Kode error disalin", Toast.LENGTH_SHORT).show();
                        setResult(RESULT_CANCELED);
                        finish();
                    })
                    .setNeutralButton(getIntent().getStringExtra("pageUrl") != null
                        && !getIntent().getStringExtra("pageUrl").trim().isEmpty()
                        ? "Lanjutkan di player situs" : "Salin kode", (dialog, which) -> {
                        String page = getIntent().getStringExtra("pageUrl");
                        if (page != null && !page.trim().isEmpty()) {
                            // Return to the existing WebActivity, not a second browser tab.
                            // It will release the site's player and ask its frame.js play routine
                            // to resume the embedded player in the same page/session.
                            Intent browserResume = new Intent().putExtra("streamhub_browser_resume", true);
                            setResult(RESULT_CANCELED, browserResume);
                        } else {
                            android.content.ClipboardManager clipboard =
                                (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                            if (clipboard != null) clipboard.setPrimaryClip(
                                android.content.ClipData.newPlainText("StreamHub playback error", detail.toString()));
                            Toast.makeText(PlayerActivity.this, "Kode error disalin", Toast.LENGTH_SHORT).show();
                            setResult(RESULT_CANCELED);
                        }
                        finish();
                    })
                    .setCancelable(false)
                    .show();
            }
        });
        setDebug(App.prefs.getBoolean("playerDebug", false));   // the overlay stays on or off across videos
        // Where to start: a server switch from the Servers button, else where this title was last left on any site or server
        // (Continue watching), else where this very stream was left
        Long at = null;
        if (at == null && !getIntent().hasExtra("mime")) {
            long saved = History.position(getIntent().getStringExtra("site"), historyRawTitle(),
                getIntent().getStringExtra("pageUrl"), historyCatalogId());
            if (saved > 0) at = saved;
        }
        if (at == null) at = resume.get(base);
        if (carryMs > 0 && SystemClock.elapsedRealtime() - carryAt < 45000
                && !carryIdentity.isEmpty() && carryIdentity.equals(historyIdentityKey())) at = carryMs;
        carryMs = 0;
        carryIdentity = "";
        if (getIntent().hasExtra("castAt")) at = getIntent().getLongExtra("castAt", 0);   // sent from a phone: carry on where it was
        startedAt = at == null ? 0 : at;
        if (at != null && at > 10000) say(App.t(R.string.player_resumed_at, clock(at)));
        xdramaDiag("media-set source=initial hasPosition=" + (at != null && at > 10000)
            + " generation=" + playbackGeneration);
        if (at != null && at > 10000) player.setMediaItem(item.build(), at);
        else player.setMediaItem(item.build());
        xdramaDiag("player-prepare source=initial generation=" + playbackGeneration);
        player.prepare();
        player.play();
        // Establish this playback as the active history entry once, not on every progress tick.
        // This clears a previous "completed" marker when the viewer deliberately replays it.
        Intent historyIntent = getIntent();
        String historySite = historyIntent.getStringExtra("site");
        String historySiteUrl = historyIntent.getStringExtra("siteUrl");
        String historyPageUrl = historyIntent.getStringExtra("pageUrl");
        String historyTitle = historyIntent.getStringExtra("pageTitle");
        if (historySite != null && historySiteUrl != null && historyPageUrl != null && historyTitle != null)
            historySessionToken = History.recordCatalogPlayback(historySite, historySiteUrl, historyPageUrl,
                historyRawTitle(), historyIntent.getStringExtra("image"), historyCatalogId());
        episodeLine();
        loadSeries();
        showControls();
        App.main.post(tick);
        if (android.os.Build.VERSION.SDK_INT >= 33)
            registerReceiver(pipToggle, new android.content.IntentFilter(PIP_TOGGLE),
                "id.untuksrt5git.streamhub.permission.INTERNAL_UPDATE", null, android.content.Context.RECEIVER_NOT_EXPORTED);
        else
            registerReceiver(pipToggle, new android.content.IntentFilter(PIP_TOGGLE),
                "id.untuksrt5git.streamhub.permission.INTERNAL_UPDATE", null);
    }

    /**
     * The emulator's software H.264 decoder (c2.goldfish) does not report the new picture size when the quality changes mid-stream, so
     * the picture comes out zoomed. There the decoder is restarted on a size change instead; real devices keep seamless switching.
     */
    static java.util.List<androidx.media3.exoplayer.mediacodec.MediaCodecInfo> decoders(String mime, boolean secure, boolean tunneling)
        throws androidx.media3.exoplayer.mediacodec.MediaCodecUtil.DecoderQueryException {
        java.util.List<androidx.media3.exoplayer.mediacodec.MediaCodecInfo> in = androidx.media3.exoplayer.mediacodec.MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling);
        java.util.List<androidx.media3.exoplayer.mediacodec.MediaCodecInfo> out = new ArrayList<>();
        for (androidx.media3.exoplayer.mediacodec.MediaCodecInfo i : in) {
            out.add(i.name.startsWith("c2.goldfish") && i.adaptive
                ? androidx.media3.exoplayer.mediacodec.MediaCodecInfo.newInstance(i.name, i.mimeType, i.codecMimeType, i.capabilities, i.hardwareAccelerated, i.softwareOnly, i.vendor, true, i.secure)
                : i);
        }
        return out;
    }

    boolean landscape() {
        return getResources().getConfiguration().orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
    }

    // Phone turned (or the Full screen button): the button row gets the new width, the picture refits through the layout listener
    @Override public void onConfigurationChanged(android.content.res.Configuration c) {
        super.onConfigurationChanged(c);
        if (chipRow == null) return;
        int pad = dp(24);
        chipRow.getLayoutParams().width = getResources().getDisplayMetrics().widthPixels - 2 * pad;
        chipLayoutKey = "";
        refreshChips();
    }

    // Fit letterboxes (nothing stretched), Crop covers the screen and cuts what is past its edges (nothing stretched either; black bars inside
    // the picture go too), Stretch pulls the picture (without its bars) to the screen's shape
    void fit() {
        View root = (View) surface.getParent();
        int w = root.getWidth(), h = root.getHeight();
        if (w == 0 || h == 0 || (videoRatio <= 0 && zoom != 2)) return;
        float r = videoRatio;
        int vw = w, vh = h;
        if (zoom == 1) {
            float k = Math.max(w / (r * (1 - 2 * Math.max(0, barX))), h / (1 - 2 * Math.max(0, barY)));   // the picture without its own black bars covers the screen
            vw = Math.round(r * k);
            vh = Math.round(k);
        } else if (zoom == 2) {   // the picture without its own black bars, pulled to the screen
            vw = Math.round(w / (1 - 2 * Math.max(0, barX)));
            vh = Math.round(h / (1 - 2 * Math.max(0, barY)));
        } else {
            vh = Math.round(w / r);
            if (vh > h) { vh = h; vw = Math.round(h * r); }
        }
        if (zoom != 0) {
            // A SurfaceView bigger than the screen is squeezed back into it by some TVs (on a TCL, Crop looked just like Stretch): what reaches
            // past the edges is drawn on a TextureView, which is cut at the screen like any view, scaled about its middle
            useTexture(true);
            android.graphics.Matrix m = new android.graphics.Matrix();
            m.setScale(vw / (float) w, vh / (float) h, w / 2f, h / 2f);
            texture.setTransform(m);
            return;
        }
        useTexture(false);   // Fit: the SurfaceView (the cheapest way to show video), never bigger than the screen
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) surface.getLayoutParams();
        if (lp.width == vw && lp.height == vh) return;
        surface.setLayoutParams(new FrameLayout.LayoutParams(vw, vh, Gravity.CENTER));
    }

    void useTexture(boolean on) {
        if (on == onTexture || player == null) return;
        onTexture = on;
        (on ? texture : surface).setVisibility(View.VISIBLE);
        if (on) player.setVideoTextureView(texture); else player.setVideoSurfaceView(surface);
        (on ? surface : texture).setVisibility(View.GONE);
    }

    float barX = -1, barY = -1;   // Fill and Stretch: the share of the picture, each side, that is black bars baked into the video (a wide film in a 16:9 frame); -1 = not measured

    /** While Fill or Stretch is on: a small copy of the frame every 2 s, to find those bars. The smallest seen is kept, since a dark scene shows more black than there is. */
    final Runnable barLoop = new Runnable() {
        @Override public void run() {
            if (!playerUiActive() || zoom == 0 || !player.isPlaying()) return;
            App.main.postDelayed(this, 2000);
            if (onTexture) {   // the frame as the decoder gave it (the view's scaling is not in it)
                android.graphics.Bitmap b = texture.isAvailable() ? texture.getBitmap(160, 90) : null;
                if (b != null) {
                    try { if (playerUiActive() && zoom != 0) bars(b); }
                    finally { if (!b.isRecycled()) b.recycle(); }
                }
                return;
            }
            if (surface.getWidth() == 0 || !surface.getHolder().getSurface().isValid()) return;
            final SurfaceView sampledSurface = surface;
            final ExoPlayer sampledPlayer = player;
            final int sampledGeneration = playbackGeneration;
            android.graphics.Bitmap bmp = android.graphics.Bitmap.createBitmap(160, 90, android.graphics.Bitmap.Config.ARGB_8888);
            try {
                android.view.PixelCopy.request(sampledSurface, bmp, res -> {
                    try {
                        if (res == android.view.PixelCopy.SUCCESS && currentPlayerUi(sampledPlayer)
                                && playbackGeneration == sampledGeneration && zoom != 0 && surface == sampledSurface)
                            bars(bmp);
                    } finally {
                        if (!bmp.isRecycled()) bmp.recycle();
                    }
                }, App.main);
            } catch (RuntimeException ignored) {
                if (!bmp.isRecycled()) bmp.recycle();
            }   // a protected video cannot be copied: nothing to measure
        }
    };

    void bars(android.graphics.Bitmap b) {
        if (!playerUiActive() || zoom == 0 || b == null || b.isRecycled()) return;
        int w = b.getWidth(), h = b.getHeight();
        int[] px = new int[w * h], rows = new int[h], cols = new int[w];
        b.getPixels(px, 0, w, 0, 0, w, h);
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            int p = px[y * w + x];
            if ((p >> 16 & 255) + (p >> 8 & 255) + (p & 255) > 3 * 28) { rows[y]++; cols[x]++; }
        }
        float ny = bar(rows, w), nx = bar(cols, h);   // a few lit pixels (a logo, noise) do not count as picture
        float oy = barY, ox = barX;
        if (ny >= 0) barY = barY < 0 ? ny : Math.min(barY, ny);
        if (nx >= 0) barX = barX < 0 ? nx : Math.min(barX, nx);
        if (Math.abs(barY - oy) > 0.004f || Math.abs(barX - ox) > 0.004f) fit();
    }

    /** The bars at the ends of one axis as a share of it, when they match (real bars do; a dark scene rarely does); -1 when they do not or there is no picture. `lit` = lit pixels per line, `len` = a line's pixels. */
    static float bar(int[] lit, int len) {
        int n = lit.length, min = Math.max(2, len * 3 / 100), a = 0, z = 0;
        while (a < n && lit[a] < min) a++;
        while (z < n && lit[n - 1 - z] < min) z++;
        if (a >= n || Math.abs(a - z) > n * 3 / 100) return -1;
        return Math.min(0.3f, Math.min(a, z) == 0 ? 0 : Math.min(a, z) / (float) n + 0.004f);   // a hair more, so no sliver of the bar is left
    }

    void cycleZoom() {
        zoom = (zoom + 1) % ZOOMS.length;
        if (zoom != 0) { App.main.removeCallbacks(barLoop); App.main.post(barLoop); }   // it stops by itself once Fit is back
        fit();
        say(App.t(R.string.player_zoom_say, App.t(ZOOMS[zoom])));
        refreshChips();
    }

    static String fileName(String url) {
        String p = Sniffer.path(url);
        return p.substring(p.lastIndexOf('/') + 1);
    }

    void toggle() {
        if (player.isPlaying()) player.pause(); else player.play();
        showControls();
    }

    // Presses only move a target; ExoPlayer seeks once, 400 ms after the last one (a seek per press re-buffers each time)
    void seekBy(long ms) {
        long dur = player.getDuration();
        long to = (pending >= 0 ? pending : player.getCurrentPosition()) + ms;
        pending = Math.max(0, dur == C.TIME_UNSET ? to : Math.min(to, dur - 1000));
        App.main.removeCallbacks(commit);
        App.main.postDelayed(commit, 400);
        say(clock(pending));
        showControls();
    }

    final Runnable commit = this::commitSeek;

    void commitSeek() {
        App.main.removeCallbacks(commit);
        if (pending >= 0 && player != null) player.seekTo(pending);
        pending = -1;
        update();
    }

    private void xdramaDiag(String detail) {
        if (getIntent() != null && getIntent().getBooleanExtra("xdramaDiagnostic", false))
            PublicMediaDataSource.recordXDramaDiagnostic("event=player " + detail);
    }

    private static String playbackStateName(int state) {
        switch (state) {
            case Player.STATE_IDLE: return "STATE_IDLE";
            case Player.STATE_BUFFERING: return "STATE_BUFFERING";
            case Player.STATE_READY: return "STATE_READY";
            case Player.STATE_ENDED: return "STATE_ENDED";
            default: return "STATE_" + state;
        }
    }

    void say(String s) {
        say(s, 1200);
    }

    /** Retry expiring IPTV/live links at the live edge. Site VOD errors are left to the page/player fallback. */
    boolean reconnect(PlaybackException e) {
        // Never restart the same media URL after an explicit HTTP rate-limit response.
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof HttpDataSource.InvalidResponseCodeException
                    && ((HttpDataSource.InvalidResponseCodeException) cause).responseCode == 429) {
                Log.w(TAG, "reconnectSuppressed status=429");
                return false;
            }
        }
        // Nuvio VOD sources must go through the source failover path in onPlayerError.
        // Retrying the same expiring URL here would prevent trying the next provider URL.
        if (getIntent().getBooleanExtra("nuvio_stream", false)) return false;
        boolean behind = e.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW;
        if (!getIntent().hasExtra("mime") && !behind) return false;
        if (readyAt == 0 && !behind) return false;
        long now = SystemClock.elapsedRealtime();
        if (now - lastRetryAt > 120000) retries = 0;
        if (retries >= RETRY_WAIT.length || isFinishing()) return false;
        long wait = behind ? 0 : RETRY_WAIT[retries];
        final int expectedGeneration = playbackGeneration;
        final ExoPlayer expectedPlayer = player;
        retries++;
        lastRetryAt = now + wait;
        say("Koneksi terputus. Menyambungkan ulang (" + retries + "/" + RETRY_WAIT.length + ")…", wait + 3000);
        App.main.postDelayed(() -> {
            if (isFinishing() || isDestroyed() || offScreen || player == null
                    || player != expectedPlayer || playbackGeneration != expectedGeneration) return;
            xdramaDiag("player-retry attempt=" + retries + " behindLive=" + behind
                + " generation=" + playbackGeneration);
            if (behind) player.seekToDefaultPosition();
            else {
                xdramaDiag("media-set source=reconnect generation=" + playbackGeneration);
                player.setMediaItem(mediaItem.build());
            }
            xdramaDiag("player-prepare source=reconnect generation=" + playbackGeneration);
            player.prepare();
            player.play();
        }, wait);
        return true;
    }

    /** A notice for `ms`: a reason (why a download is not started) needs time to be read. */
    void say(String s, long ms) {
        if (!playerUiActive() || notice == null) return;
        notice.setText(s);
        notice.setVisibility(View.VISIBLE);
        App.main.removeCallbacks(hideNotice);
        App.main.postDelayed(hideNotice, ms);
    }

    final Runnable hideNotice = () -> notice.setVisibility(View.GONE);

    void showControls() {
        if (!playerUiActive() || inPip || controls == null) return;
        controls.setVisibility(View.VISIBLE);
        hideAt = System.currentTimeMillis() + (inRow() ? 8000 : 3500);
        refreshChips();
        update();
    }

    void hideControls() {
        if (!playerUiActive() || controls == null || tip == null) return;
        tip.setVisibility(View.GONE);
        rowFocus(false);
        controls.setVisibility(View.GONE);
    }

    void update() {
        if (!playerUiActive()) return;
        boolean playing = player.getPlayWhenReady() && player.getPlaybackState() != Player.STATE_ENDED;
        playPause.setImageResource(playing ? R.drawable.ic_p_pause : R.drawable.ic_p_play);
        long dur = player.getDuration(), pos = pending >= 0 ? pending : player.getCurrentPosition();
        boolean live = dur == C.TIME_UNSET || player.isCurrentMediaItemLive();
        seek.setVisibility(live ? View.INVISIBLE : View.VISIBLE);
        miniSeek.setVisibility(live ? View.GONE : View.VISIBLE);
        rew.setVisibility(live ? View.GONE : View.VISIBLE);
        fwd.setVisibility(live ? View.GONE : View.VISIBLE);
        if (!live && dur > 0) {
            miniSeek.setMax(1000);
            if (!dragging) miniSeek.setProgress((int) Math.min(1000L, pos * 1000L / dur));
        }
        if (!live && !dragging) {
            seek.setMax((int) dur);
            seek.setProgress((int) pos);
            seek.setSecondaryProgress((int) player.getBufferedPosition());
        }
        if (live) {   // a red dot before the word
            android.text.SpannableString on = new android.text.SpannableString("\u25CF  " + App.t(R.string.player_live));
            on.setSpan(new android.text.style.ForegroundColorSpan(Home.ACCENT), 0, 1, 0);
            time.setText(on);
        } else time.setText(clock(pos));
        timeTotal.setText(live ? "" : clock(dur));
        if (playing && controls.getVisibility() == View.VISIBLE && !dragging && hasWindowFocus() && System.currentTimeMillis() > hideAt) hideControls();
    }

    static String clock(long ms) {
        long s = Math.max(0, ms) / 1000;
        return s >= 3600 ? String.format(Locale.US, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60) : String.format(Locale.US, "%d:%02d", s / 60, s % 60);
    }

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        if (Home.holdBack(this, e)) return true;
        if (player == null) return super.dispatchKeyEvent(e);
        if (panel != null) {   // the Episodes list: normal focus keys, Back closes it
            if (shelfOpen && e.getKeyCode() == KeyEvent.KEYCODE_DPAD_UP) {   // Up from the strip at the bottom closes it, the remote goes back to its button
                if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) {
                    closePanel();
                    rowFocus(true);
                    if (chipEpisodes.getVisibility() == View.VISIBLE) chipEpisodes.requestFocus();
                }
                return true;
            }
            if (e.getKeyCode() == KeyEvent.KEYCODE_BACK) { if (e.getAction() == KeyEvent.ACTION_UP) closePanel(); return true; }
            return super.dispatchKeyEvent(e);
        }
        int k = e.getKeyCode(), r = e.getRepeatCount();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        // The remote's Channel + / - (and Next / Previous, Page up / down): the next channel of this one's category
        int step = k == KeyEvent.KEYCODE_CHANNEL_UP || k == KeyEvent.KEYCODE_MEDIA_NEXT || k == KeyEvent.KEYCODE_PAGE_UP ? 1
            : k == KeyEvent.KEYCODE_CHANNEL_DOWN || k == KeyEvent.KEYCODE_MEDIA_PREVIOUS || k == KeyEvent.KEYCODE_PAGE_DOWN ? -1 : 0;
        if (step != 0 && channelStep(step) != null) {
            if (down && r == 0) playChannel(channelStep(step));
            return true;
        }
        if (seek != null && seek.hasFocus()) {
            // On Android TV the timeline itself is a slider: left/right scrub it, up returns to the action buttons.
            if (down) showControls();
            if (k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT
                || k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER || k == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                if (k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT) return super.dispatchKeyEvent(e);
                if (down && r == 0) { dragging = true; commitSeek(); }
                return true;
            }
            if ((k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN) && down) {
                if (k == KeyEvent.KEYCODE_DPAD_UP) rowFocus(true);
                else { seek.clearFocus(); }
                return true;
            }
        }
        if (inRow()) {
            // On the action row the normal focus keys work: Left/Right move, OK presses (it clicks on key up, so pass both)
            if (down) showControls();
            if (k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT || k == KeyEvent.KEYCODE_DPAD_CENTER
                || k == KeyEvent.KEYCODE_ENTER || k == KeyEvent.KEYCODE_NUMPAD_ENTER) return super.dispatchKeyEvent(e);
            // Up hands the remote back to play/seek
            if (k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (down) {
                    View at = getCurrentFocus(), n = at == null ? null : at.focusSearch(k == KeyEvent.KEYCODE_DPAD_UP ? View.FOCUS_UP : View.FOCUS_DOWN);
                    if (n == seek) seek.requestFocus();
                    else if (n != null && chips.contains(n)) n.requestFocus();
                    else if (k == KeyEvent.KEYCODE_DPAD_UP) rowFocus(false);
                    else if (chipEpisodes.getVisibility() == View.VISIBLE && r == 0) chipEpisodes.performClick();   // Down again: the strip of channels / more to watch
                }
                return true;
            }
        }
        if (!down) return super.dispatchKeyEvent(e);
        switch (k) {
            case KeyEvent.KEYCODE_DPAD_CENTER: case KeyEvent.KEYCODE_ENTER: case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (r == 0) { if (skipBtn.getVisibility() == View.VISIBLE) pressSkip(); else toggle(); }   // the row has its own keys (inRow above)
                return true;
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE: case KeyEvent.KEYCODE_SPACE:
                if (r == 0) toggle();
                return true;
            case KeyEvent.KEYCODE_MEDIA_PLAY: player.play(); showControls(); return true;
            case KeyEvent.KEYCODE_MEDIA_PAUSE: player.pause(); return true;
            case KeyEvent.KEYCODE_DPAD_LEFT: case KeyEvent.KEYCODE_MEDIA_REWIND:
            case KeyEvent.KEYCODE_DPAD_RIGHT: case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                // Holding the key speeds up: 10 s steps, then 30 s, then 60 s
                if (r == 0 || r % 3 == 0) {
                    boolean back = k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_MEDIA_REWIND;
                    seekBy((back ? -1 : 1) * (r < 12 ? 10000L : r < 40 ? 30000L : 60000L));
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                showControls();
                if (App.tv && seek.getVisibility() == View.VISIBLE) seek.requestFocus();
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN: case KeyEvent.KEYCODE_MENU:
                if (r == 0) rowFocus(true);
                return true;
            default:
                return super.dispatchKeyEvent(e);
        }
    }

    static String speedLabel(float s) {
        return (s == (int) s ? String.valueOf((int) s) : String.valueOf(s)) + "x";
    }

    // The page's own server list, read from the page when the stream started
    void pickServer() {
        WebActivity page = WebActivity.active;
        if (page == null) { pickFromPage(null, App.t(R.string.player_servers), App.t(R.string.player_no_servers)); return; }
        pickFromPage(page.servers, App.t(R.string.player_servers), App.t(R.string.player_no_servers));
    }

    // Quality: the stream's own choices if it has several, else the page's quality list (a page that serves one playlist per quality)
    void pickQuality() {
        WebActivity page = WebActivity.active;
        if (page != null && !page.qualities.isEmpty() && countVideo(player.getCurrentTracks()) <= 1) pickFromPage(byHeight(page.qualities), App.t(R.string.player_quality), App.t(R.string.player_no_quality));
        else pickVideo(player.getCurrentTracks());
    }

    /** A page's qualities highest first ("Auto" and other words on top): sites list them in whatever order their menu has right now. */
    static Map<String, String[]> byHeight(Map<String, String[]> list) {
        List<Map.Entry<String, String[]>> all = new ArrayList<>(list.entrySet());
        all.sort((a, b) -> Integer.compare(height(b.getValue()[0]), height(a.getValue()[0])));
        Map<String, String[]> out = new java.util.LinkedHashMap<>();
        for (Map.Entry<String, String[]> e : all) out.put(e.getKey(), e.getValue());
        return out;
    }

    static final java.util.regex.Pattern HEIGHT = java.util.regex.Pattern.compile("(\\d{3,4})p|\\b([48])K\\b", java.util.regex.Pattern.CASE_INSENSITIVE);

    static int height(String label) {
        java.util.regex.Matcher m = HEIGHT.matcher(label);
        return !m.find() ? Integer.MAX_VALUE : m.group(1) != null ? Integer.parseInt(m.group(1)) : m.group(2).equals("4") ? 2160 : 4320;
    }

    void pickFromPage(Map<String, String[]> list, String title, String none) {
        WebActivity page = WebActivity.active;
        if (!playerUiActive() || page == null || page.isFinishing() || page.isDestroyed()
                || list == null || list.isEmpty()) { say(none); return; }
        final ExoPlayer expectedPlayer = player;
        final int expectedGeneration = playbackGeneration;
        List<String> keys = new ArrayList<>(list.keySet()), labels = new ArrayList<>();
        for (String k : keys) labels.add(list.get(k)[0] + (list.get(k)[1].isEmpty() ? "" : "  \u2713"));
        sheet(title, labels.toArray(new String[0]), (d, i) -> {
            if (!currentPlayerUi(expectedPlayer) || playbackGeneration != expectedGeneration
                    || WebActivity.active != page || page.isFinishing() || page.isDestroyed()
                    || i < 0 || i >= keys.size()) return;
            carryMs = player.getCurrentPosition();
            carryAt = SystemClock.elapsedRealtime();
            carryIdentity = historyIdentityKey();
            page.switchServer(keys.get(i));
            finish();
        });
    }

    static int countVideo(Tracks t) {
        int n = 0;
        for (Tracks.Group g : t.getGroups()) if (g.getType() == C.TRACK_TYPE_VIDEO) for (int i = 0; i < g.length; i++) if (g.isTrackSupported(i)) n++;
        return n;
    }

    void pickSpeed() {
        String[] labels = new String[SPEEDS.length];
        for (int i = 0; i < labels.length; i++) labels[i] = speedLabel(SPEEDS[i]) + (SPEEDS[i] == player.getPlaybackParameters().speed ? "  \u2713" : "");
        sheet(App.t(R.string.player_speed), labels, (d, i) -> player.setPlaybackSpeed(SPEEDS[i]));
    }

    // Quality: the best track of each height, plus Auto
    void pickVideo(Tracks tracks) {
        if (!playerUiActive()) return;
        final ExoPlayer expectedPlayer = player;
        final int expectedGeneration = playbackGeneration;
        // key = height * 1000 + frame rate, so 1080p30 and 1080p60 are two entries; the best bitrate of each is kept
        TreeMap<Integer, TrackSelectionOverride> byKey = new TreeMap<>(Collections.reverseOrder());
        TreeMap<Integer, Integer> bitrate = new TreeMap<>();
        TreeMap<Integer, String> names = new TreeMap<>();
        androidx.media3.common.Format playing = player.getVideoFormat();   // an adaptive stream marks every quality as selected, so the playing one is found by its size and bitrate
        for (Tracks.Group g : tracks.getGroups()) {
            if (g.getType() != C.TRACK_TYPE_VIDEO) continue;
            for (int t = 0; t < g.length; t++) {
                androidx.media3.common.Format f = g.getTrackFormat(t);
                int h = f.height, br = f.bitrate, key = h * 1000 + (f.frameRate > 0 ? Math.round(f.frameRate) : 0);
                if (h <= 0 || !g.isTrackSupported(t) || (bitrate.containsKey(key) && bitrate.get(key) >= br)) continue;
                bitrate.put(key, br);
                byKey.put(key, new TrackSelectionOverride(g.getMediaTrackGroup(), t));
                // The declared rate, else (only for the quality playing right now) the measured one; never a guess for the others
                names.put(key, qualityLabel(h, f.frameRate > 0 ? f.frameRate : playing != null && f.height == playing.height && f.bitrate == playing.bitrate ? measuredFps : 0));
            }
        }
        List<String> labels = new ArrayList<>();
        List<TrackSelectionOverride> picks = new ArrayList<>();
        int cap = maxHeight(this);
        boolean capped = false;
        for (int key : byKey.keySet()) if (key / 1000 > cap) capped = true;
        labels.add(capped ? App.t(R.string.player_auto_up_to, heightLabel(cap)) : App.t(R.string.player_auto));   // "Auto · up to 1080p" when the stream has more
        picks.add(null);
        for (Map.Entry<Integer, TrackSelectionOverride> en : byKey.entrySet()) {
            labels.add(names.get(en.getKey()));
            picks.add(en.getValue());
        }
        sheet(App.t(R.string.player_quality), labels.toArray(new String[0]), (d, i) -> {
            if (!currentPlayerUi(expectedPlayer) || playbackGeneration != expectedGeneration || i < 0 || i >= picks.size()) return;
            androidx.media3.common.TrackSelectionParameters.Builder b = player.getTrackSelectionParameters().buildUpon().clearOverridesOfType(C.TRACK_TYPE_VIDEO);
            if (picks.get(i) != null) b.addOverride(picks.get(i));
            player.setTrackSelectionParameters(b.build());
            say(labels.get(i));
        });
    }

    void pickTrack(Tracks tracks, int type, String name, boolean canOff) {
        if (!playerUiActive()) return;
        final ExoPlayer expectedPlayer = player;
        final int expectedGeneration = playbackGeneration;
        List<String> labels = new ArrayList<>(), plain = new ArrayList<>(), langs = new ArrayList<>();   // plain, langs: the same rows without the check mark, for remembering the pick
        List<Integer> nums = new ArrayList<>();
        List<TrackSelectionOverride> picks = new ArrayList<>();
        boolean embeddedTrackSelected = false;
        if (canOff) { labels.add(App.t(R.string.player_off)); picks.add(null); plain.add(""); langs.add(""); nums.add(0); }
        int n = 0;
        for (Tracks.Group g : tracks.getGroups()) {
            if (g.getType() != type) continue;
            TrackGroup tg = g.getMediaTrackGroup();
            for (int t = 0; t < g.length; t++) {
                if (!g.isTrackSupported(t)) continue;
                androidx.media3.common.Format f = g.getTrackFormat(t);
                if (type == C.TRACK_TYPE_TEXT && g.isTrackSelected(t) && !isAppSubtitleFormat(f))
                    embeddedTrackSelected = true;
                ++n;
                String label = labelOf(f, type == C.TRACK_TYPE_TEXT ? R.string.player_subs_n : R.string.player_audio_n, n);
                labels.add(label + (g.isTrackSelected(t) ? "  ✓" : ""));
                picks.add(new TrackSelectionOverride(tg, t));
                plain.add(label);
                langs.add(f.language == null ? "" : f.language);
                nums.add(n);
            }
        }
        boolean upload = type == C.TRACK_TYPE_TEXT;
        int uploadAt = upload ? labels.size() : -1;
        if (upload) labels.add("Pilih file subtitle dari perangkat");
        String activeSubtitleName = activeSubtitleFile == null ? "" : activeSubtitleFile.getName().toLowerCase(Locale.ROOT);
        boolean geminiFormatSupported = activeSubtitleName.endsWith(".srt") || activeSubtitleName.endsWith(".vtt");
        int translateAt = type == C.TRACK_TYPE_TEXT && geminiFormatSupported && activeSubtitleFile.isFile() ? labels.size() : -1;
        if (translateAt >= 0) labels.add("Terjemahkan otomatis ke Bahasa Indonesia (Gemini tamu)");
        int embeddedCaptureAt = type == C.TRACK_TYPE_TEXT && embeddedTrackSelected ? labels.size() : -1;
        if (embeddedCaptureAt >= 0) labels.add(geminiCaptureActive
            ? "Selesaikan rekaman subtitle bawaan & terjemahkan" : "Rekam subtitle bawaan untuk Gemini");
        boolean search = type == C.TRACK_TYPE_TEXT && canSearchSubs();
        if (labels.isEmpty() || (canOff && labels.size() == 1 && !upload)) { say(App.t(type == C.TRACK_TYPE_TEXT ? R.string.player_no_subs : R.string.player_no_audio)); return; }
        int searchAt = search ? labels.size() : -1;
        if (search) labels.add(App.t(R.string.player_search_subs));
        int positionAt = type == C.TRACK_TYPE_TEXT ? labels.size() : -1;
        if (positionAt >= 0) labels.add(App.t(R.string.home_tab_settings));   // size, position, color, background, timing
        sheet(name, labels.toArray(new String[0]), (d, i) -> {
            if (!currentPlayerUi(expectedPlayer) || playbackGeneration != expectedGeneration) return;
            if (i == uploadAt) { subtitleRequest++; subtitleRequestGeneration = playbackGeneration; chooseSubtitleFile(); return; }
            if (i == translateAt) { startGeminiSubtitleTranslation(expectedPlayer, expectedGeneration); return; }
            if (i == embeddedCaptureAt) { toggleGeminiEmbeddedCapture(expectedPlayer, expectedGeneration); return; }
            if (i == searchAt) { searchSubs(); return; }
            if (i == positionAt) { subtitleStyle(); return; }
            if (i < 0 || i >= picks.size()) return;
            // Off keeps a file or track picked before from coming back; a track of the stream replaces a file; either way the next resume does the same
            if (type == C.TRACK_TYPE_TEXT) { subtitleRequest++; subtitleRequestGeneration = playbackGeneration; }
            if (type == C.TRACK_TYPE_TEXT) for (String k : subKeys(false)) {
                Subs.remember(k, null);
                Subs.rememberTrack(k, picks.get(i) == null ? null : langs.get(i), plain.get(i), nums.get(i));
            }
            androidx.media3.common.TrackSelectionParameters.Builder b = player.getTrackSelectionParameters().buildUpon().clearOverridesOfType(type);
            if (picks.get(i) == null) b.setTrackTypeDisabled(type, true); else b.setTrackTypeDisabled(type, false).addOverride(picks.get(i));
            player.setTrackSelectionParameters(b.build());
            // A language picked for the audio becomes the one every next video starts in, when it has it
            if (type == C.TRACK_TYPE_AUDIO && picks.get(i) != null) {
                String lang = picks.get(i).mediaTrackGroup.getFormat(picks.get(i).trackIndices.get(0)).language;
                if (lang != null && !lang.isEmpty() && !lang.equals("und")) App.prefs.edit().putString("audioLang", lang).apply();
            }
        });
    }

    // ---- seasons and episodes ----

    /** {season, episode} of what is playing: what the page's URL or title say, else what the catalog screen passed; null for a movie. */
    int[] pageEpisode() {
        Intent in = getIntent();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("S(\\d+) E(\\d+)|E(\\d+)")
            .matcher(History.episode(String.valueOf(in.getStringExtra("pageUrl")), String.valueOf(in.getStringExtra("pageTitle"))));
        if (m.find()) return new int[]{m.group(1) != null ? Integer.parseInt(m.group(1)) : 1, Integer.parseInt(m.group(1) != null ? m.group(2) : m.group(3))};
        int s = in.getIntExtra("season", 0), e = in.getIntExtra("episode", 0);
        return s > 0 || e > 0 ? new int[]{s, e} : null;
    }

    String epText = "";   // "Season 1 · Episode 3", first on the line under the title

    void episodeLine() {
        int[] pe = pageEpisode();
        epText = pe == null ? "" : pe[0] > 0 ? App.t(R.string.player_season_episode, pe[0], pe[1]) : App.t(R.string.player_episode, pe[1]);
        refreshChips();
    }

    /**
     * Every menu of the player: a panel on the right edge (along the bottom on an upright phone), so the picture stays in view.
     * A row reads "name   value"; the one in use has a tick. Rows are the old lists' texts: "Speed · 1x", "720p  ✓".
     */
    void sheet(String title, CharSequence[] items, android.content.DialogInterface.OnClickListener pick) {
        sheet(title, items, null, pick);
    }

    /** icons: one drawable id per item (0: none), drawn before its words. */
    void sheet(String title, CharSequence[] items, int[] icons, android.content.DialogInterface.OnClickListener pick) {
        android.app.Dialog d = new android.app.Dialog(this);
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        boolean wide = getResources().getConfiguration().orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFA16131C);
        float r = dp(18);
        bg.setCornerRadii(wide ? new float[]{r, r, 0, 0, 0, 0, r, r} : new float[]{r, r, r, r, 0, 0, 0, 0});
        box.setBackground(bg);
        box.setPadding(0, dp(18) + (wide ? cutTop : 0), wide ? cutRight : 0, dp(10));
        TextView head = new TextView(this);
        head.setText(title);
        head.setTextColor(0xFF9690A3);
        head.setTextSize(14);
        head.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        head.setPadding(dp(22), 0, dp(22), dp(10));
        box.addView(head);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        View first = null;
        java.util.regex.Pattern two = java.util.regex.Pattern.compile("^(.*?)(?:\\s+\u00B7\\s+|:\\s+)(.*)$");
        for (int i = 0; i < items.length; i++) {
            final int n = i;
            String text = items[i].toString();
            boolean on = text.endsWith("\u2713");
            text = text.replaceAll("\\s*\u2713$", "");
            java.util.regex.Matcher m = two.matcher(text);
            boolean split = m.matches();
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinimumHeight(dp(46));
            row.setPadding(dp(14), dp(6), dp(12), dp(6));
            if (icons != null && icons[i] != 0) {
                ImageView lead = new ImageView(this);
                lead.setImageResource(icons[i]);
                lead.setColorFilter(on ? Home.ACCENT : 0xFF9690A3);
                LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(dp(22), dp(22));
                ll.rightMargin = dp(14);
                row.addView(lead, ll);
            }
            TextView name = new TextView(this);
            name.setText(split ? m.group(1) : text);
            name.setTextColor(on ? Home.ACCENT : Color.WHITE);
            name.setTextSize(15);
            name.setMaxLines(2);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            row.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
            if (split) {
                TextView value = new TextView(this);
                value.setText(m.group(2));
                value.setTextColor(0xFF9690A3);
                value.setTextSize(14);
                value.setPadding(dp(10), 0, 0, 0);
                row.addView(value);
            }
            if (on) {
                ImageView tick = new ImageView(this);
                tick.setImageResource(R.drawable.ic_p_check);
                tick.setColorFilter(Home.ACCENT);
                LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(dp(20), dp(20));
                tl.leftMargin = dp(10);
                row.addView(tick, tl);
            }
            android.graphics.drawable.StateListDrawable st = new android.graphics.drawable.StateListDrawable();
            GradientDrawable focused = Home.rounded(0x29FFFFFF, dp(10));
            focused.setStroke(dp(2), Color.WHITE);
            st.addState(new int[]{android.R.attr.state_focused}, focused);
            st.addState(new int[]{android.R.attr.state_pressed}, Home.rounded(0x1FFFFFFF, dp(10)));
            row.setBackground(st);
            row.setFocusable(true);
            row.setDefaultFocusHighlightEnabled(false);
            row.setOnClickListener(v -> { d.dismiss(); pick.onClick(d, n); if (App.tv) App.main.postDelayed(this::backToVideo, 150); });
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2);
            rp.setMargins(dp(8), dp(1), dp(8), dp(1));
            list.addView(row, rp);
            if (first == null || on) first = row;
        }
        android.widget.ScrollView sc = new android.widget.ScrollView(this);
        sc.setVerticalScrollBarEnabled(false);
        sc.addView(list);
        box.addView(sc, wide ? new LinearLayout.LayoutParams(-1, 0, 1) : new LinearLayout.LayoutParams(-1, -2));
        d.setContentView(box);
        android.view.Window w = d.getWindow();
        w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0));
        w.getDecorView().setPadding(0, 0, 0, 0);
        w.setGravity(wide ? Gravity.END : Gravity.BOTTOM);
        w.setLayout(wide ? dp(340) : -1, wide ? -1 : -2);
        w.setDimAmount(0.3f);
        d.show();
        if (first != null) { View f = first; f.post(f::requestFocus); }
    }

    /**
     * TV, after a pick in a list (a quality, a server, a speed...): back to the video, the controls hidden, as TV players do. Not when the pick
     * opened another list or panel (it has the focus then); Back out of a list still returns to its button.
     */
    void backToVideo() {
        if (isFinishing() || panel != null || !hasWindowFocus()) return;
        hideControls();   // rowFocus(false) takes the focus off the buttons; the next key acts on the video
    }

    /** More: the settings changed less often, each with its value now. */
    void more() {
        List<String> labels = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        List<Integer> icons = new ArrayList<>();
        labels.add(App.t(R.string.player_speed_now, speedLabel(player.getPlaybackParameters().speed)));
        acts.add(this::pickSpeed);
        icons.add(R.drawable.ic_p_speed);
        icons.add(R.drawable.ic_p_volume);
        labels.add(App.t(R.string.player_sound_boost_now, boostLabel(boost), voice == 0 ? App.t(R.string.player_off) : String.valueOf(voice)));
        acts.add(() -> audioPanel(this, () -> boost, v -> { boost = v; applyBoost(true); refreshChips(); }, () -> voice, v -> { voice = v; applyBoost(true); }, () -> { }));
        if (canDownload()) {
            labels.add(App.t(R.string.player_downloads));
            acts.add(() -> startActivity(new android.content.Intent(this, DownloadsActivity.class)));
            icons.add(R.drawable.ic_download);
        }
        labels.add(App.t(R.string.player_zoom_now, App.t(ZOOMS[zoom])));
        acts.add(this::cycleZoom);
        icons.add(R.drawable.ic_p_zoom);
        labels.add(App.t(R.string.player_debug_now, App.t(debugOn ? R.string.player_on : R.string.player_off)));
        acts.add(() -> setDebug(!debugOn));
        icons.add(R.drawable.ic_info);
        if (!player.isCurrentMediaItemLive()) {
            labels.add(App.t(R.string.player_restart));
            acts.add(() -> { player.seekTo(0); player.play(); say(App.t(R.string.player_from_start)); });
            icons.add(R.drawable.ic_p_restart);
        }
        labels.add(App.t(R.string.player_home));
        acts.add(() -> Home.goHome(this));
        icons.add(R.drawable.ic_p_home);
        int[] ids = new int[icons.size()];
        for (int i = 0; i < ids.length; i++) ids[i] = icons.get(i);
        sheet(App.t(R.string.player_more), labels.toArray(new String[0]), ids, (d, i) -> acts.get(i).run());
    }

    // ---- Download ----

    /** A page's movie, series or anime (not a live channel, not an IPTV stream, not something already on the device). */
    boolean canDownload() {
        String url = String.valueOf(getIntent().getStringExtra("url"));
        return player != null && !player.isCurrentMediaItemLive() && !getIntent().hasExtra("mime") && url.matches("(?i)https?://.*");
    }

    /** The file name: "Movie (2024)", or "Show - S01E02 - Episode title" when the episode is known. */
    String downloadName() {
        String show = title.getText().toString();
        int[] pe = pageEpisode();
        if (seriesInfo != null && pe != null) {
            String ep = String.format(java.util.Locale.ROOT, "S%02dE%02d", pe[0], pe[1]), epTitle = "";
            for (Catalog.Episode e : seriesInfo.episodes) if (e.season == pe[0] && e.number == pe[1]) epTitle = e.title;
            return show + " - " + ep + (epTitle.isEmpty() ? "" : " - " + epTitle);
        }
        WebActivity page = WebActivity.active;
        String year = page != null && page.show != null ? String.valueOf(page.show.year) : "";
        return show + (year.matches("\\d{4}.*") ? " (" + year.substring(0, 4) + ")" : "");
    }

    /**
     * The Download button: looks at the stream first (so the quality and the extension are the real ones), then says which file will be
     * written, and where, before anything starts.
     */
    void confirmDownload() {
        String url = String.valueOf(getIntent().getStringExtra("url")), headers = getIntent().getStringExtra("headers"), base = downloadName();
        boolean dash = getIntent().getBooleanExtra("dash", false);
        androidx.media3.common.Format vf = player.getVideoFormat();
        int playing = vf == null ? 0 : vf.height;   // when the playlist does not say how tall the picture is
        say(App.t(R.string.dl_checking));
        App.io.execute(() -> {
            Downloads.Plan plan = Downloads.plan(url, headers, dash);
            if (plan.height == 0) plan.height = playing;
            runOnUiThread(() -> { if (plan.error != null) say(plan.error, 4000); else showConfirm(base, plan, null); });   // nothing is started for a stream that cannot be saved
        });
    }

    /**
     * The question itself. The file name and the folder lines can be pressed: each opens its choice and then asks again with the change.
     * custom: the name the user typed (the extension is added), or null for the one made from the title.
     */
    void showConfirm(String base, Downloads.Plan plan, String custom) {
        if (isFinishing()) return;
        String name = custom != null ? custom : Downloads.fileBase(base, plan.height);
        Runnable[] edits = {
            () -> Subs.pickName(this, name, n -> showConfirm(base, plan, n)),
            () -> Subs.pickFolder(this, () -> showConfirm(base, plan, custom))};
        Subs.ask(this, App.t(R.string.dl_confirm_title), new int[]{R.drawable.ic_movie, R.drawable.ic_folder},
            new String[]{name + "." + plan.ext, Downloads.folderPath()},
            R.drawable.ic_download, App.t(R.string.player_download), () -> download(name, plan),
            edits, new String[]{App.t(R.string.dl_name_change), App.t(R.string.dl_folder_change)});
    }

    void download(String base, Downloads.Plan plan) {
        if (android.os.Build.VERSION.SDK_INT >= 33 && !App.tv && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 77);   // so the progress shows in the notification shade
        Downloads.Item it = Downloads.enqueue(getIntent().getStringExtra("url"), getIntent().getStringExtra("headers"), base, getIntent().getBooleanExtra("dash", false), plan);
        say(App.t(R.string.dl_added, it.name + "." + it.ext));
    }

    // ---- Skip intro, recap and credits ----

    /** Where the intro, recap and credits are (TheIntroDB, AniSkip), once the title is known. */
    void loadSkips() {
        if (!playerUiActive()) return;
        loadSkips(player, playbackGeneration);
    }

    private void loadSkips(ExoPlayer expectedPlayer, int expectedGeneration) {
        if (!currentPlayerUi(expectedPlayer) || playbackGeneration != expectedGeneration) return;
        WebActivity page = WebActivity.active;
        Catalog.Title t = seriesInfo != null ? seriesInfo : page != null ? page.show : null;
        if (t == null || skipsAsked || !getIntent().hasExtra("pageTitle")) return;
        int[] pe = pageEpisode();
        if (t.series() && pe == null) return;
        skipsAsked = true;
        App.io.execute(() -> {
            if (t.tmdb.isEmpty() && t.id.startsWith("tt")) Catalog.fill(t);   // the catalog's detail page has the TMDB id
            List<Skips.Part> found = Skips.find(t, pe == null ? 0 : pe[0], pe == null ? 0 : pe[1]);
            runOnUiThread(() -> {
                if (currentPlayerUi(expectedPlayer) && playbackGeneration == expectedGeneration)
                    skips = found;
            });
        });
    }

    /**
     * Every half second: in an intro or recap, offer to skip it; in the credits (or the next-episode preview), offer the next
     * episode (only a press moves on), or to skip the credits when they don't run to the end.
     */
    void checkSkip() {
        if (player == null || inPip) return;   // the small window is just the picture
        long pos = player.getCurrentPosition(), dur = player.getDuration();
        Skips.Part now = null;
        int[] next = episodeStep(1);
        if (dur > 0 && dur != C.TIME_UNSET && panel == null) {
            for (Skips.Part p : skips) if (p.has(pos, dur) && !skipDone.contains(p)) { now = p; break; }
            // No credits known inside this copy (none timed, or the site's cut is shorter): the last 30 s of an episode count
            if (now == null && next != null && dur - pos < 30000) {
                boolean known = false;
                for (Skips.Part p : skips) if (p.closing() && p.usable(dur) && p.start < dur) known = true;
                if (!known) {
                    if (tail == null || tail.start != dur - 30000) tail = new Skips.Part("credits", dur - 30000, -1);
                    if (!skipDone.contains(tail)) now = tail;
                }
            }
        }
        boolean end = now != null && now.closing();
        if (now == null || (end && next == null && now.end < 0)) { skipShown = null; skipBtn.setVisibility(View.GONE); return; }
        skipShown = now;
        if (end && next != null) {
            skipBtn.setText(App.t(R.string.player_next_episode, next[0], next[1]));
        } else {
            // Settings, Skip intros: an intro or recap goes by itself (credits still ask: they may hide a scene)
            if (!end && App.prefs.getBoolean("autoSkip", false) && player.isPlaying()) {
                skipShown = now;
                pressSkip();
                say(App.t(now.kind.equals("recap") ? R.string.player_skipped_recap : R.string.player_skipped_intro));
                return;
            }
            skipBtn.setText(App.t(now.kind.equals("recap") ? R.string.player_skip_recap : end ? R.string.player_skip_credits : R.string.player_skip_intro));
        }
        if (skipBtn.getVisibility() != View.VISIBLE) {
            skipBtn.setVisibility(View.VISIBLE);
            if (!inRow() && panel == null) skipBtn.requestFocus();   // OK presses it
        }
    }

    void pressSkip() {
        Skips.Part p = skipShown;
        if (p == null || player == null) return;
        skipDone.add(p);
        skipBtn.setVisibility(View.GONE);
        int[] next = episodeStep(1);
        if (p.closing() && next != null) { playEpisode(next[0], next[1]); return; }
        // land after the intro, never a few seconds back in it (the usual seek snaps to the nearest key frame)
        player.setSeekParameters(androidx.media3.exoplayer.SeekParameters.NEXT_SYNC);
        player.seekTo(p.end < 0 ? player.getDuration() : p.end);
        player.setSeekParameters(androidx.media3.exoplayer.SeekParameters.CLOSEST_SYNC);
    }

    // ---- Episodes, Next, Sub / Dub ----

    /** The series playing, with its episodes: the page's (opened from the catalog), else looked up by the page's title. Once, in the background. */
    void loadSeries() {
        WebActivity page = WebActivity.active;
        if (page == null || seriesInfo != null || !getIntent().hasExtra("pageTitle")) return;
        final ExoPlayer expectedPlayer = player;
        final int expectedGeneration = playbackGeneration;
        Catalog.Title known = page.show;
        if (known != null && !known.series()) return;
        if (known == null && pageEpisode() == null) return;   // a movie, or a page that doesn't say it is an episode
        String name = History.cleanTitle(String.valueOf(getIntent().getStringExtra("pageTitle")), String.valueOf(getIntent().getStringExtra("site")));
        App.io.execute(() -> {
            Catalog.Title t = known;
            if (t == null) {
                String id = Subs.imdbFor(name.replaceAll("(?i)\\b(S\\d+\\s*E\\d+|season \\d+|episode \\d+)\\b.*", "").trim(), true);
                if (id.isEmpty()) return;
                t = new Catalog.Title();
                t.id = id;
                t.type = "series";
                t.name = name;
            }
            if (t.episodes.isEmpty()) Catalog.fill(t);
            Catalog.Title done = t;
            runOnUiThread(() -> {
                if (!playerUiActive() || player != expectedPlayer || playbackGeneration != expectedGeneration
                        || WebActivity.active != page || done.episodes.isEmpty()) return;
                seriesInfo = done;
                if (page.show == null) page.show = done;
                refreshChips();
                loadSkips(expectedPlayer, expectedGeneration);
            });
        });
    }

    /** The episode after (dir 1) or before (dir -1) the one playing, by season then number; null at either end or when unknown. */
    int[] episodeStep(int dir) {
        int[] pe = pageEpisode();
        if (seriesInfo == null || pe == null) return null;
        long now = Math.max(1, pe[0]) * 100000L + pe[1], best = 0;
        for (Catalog.Episode e : seriesInfo.episodes) {
            long k = e.season * 100000L + e.number;
            if ((k - now) * dir > 0 && (best == 0 || (k - best) * dir < 0)) best = k;
        }
        return best == 0 ? null : new int[]{(int) (best / 100000), (int) (best % 100000)};
    }

    /** Leave the player and let the page open that episode (WebActivity.openEpisode); its stream comes back here. */
    void playEpisode(int season, int episode) {
        if (sessionEnding || isFinishing() || isDestroyed() || season < 1 || episode < 1) return;
        WebActivity page = WebActivity.active;
        if (page == null || page.isFinishing() || page.isDestroyed()) { finish(); return; }
        if (!page.queueEpisode(season, episode)) return;
        Toast.makeText(this, App.t(R.string.player_season_episode, season, episode), Toast.LENGTH_SHORT).show();
        finish();
    }

    int panelSeason;

    /** A series' episodes in the same strip as channels and movies: every season in order (a window of them around the one playing). */
    void episodesPanel() {
        if (seriesInfo == null) return;
        List<Catalog.Episode> all = seriesInfo.episodes;
        int[] pe = pageEpisode();
        int at = -1;
        for (int i = 0; i < all.size(); i++) if (pe != null && all.get(i).season == Math.max(1, pe[0]) && all.get(i).number == pe[1]) at = i;
        int from = Math.max(0, Math.min(Math.max(at, 0) - 20, all.size() - 60)), now = at;
        List<Catalog.Episode> list = all.subList(from, Math.min(all.size(), from + 60));
        shelf(App.t(R.string.player_episodes), list.size(), 2, i -> {
            Catalog.Episode e = list.get(i);
            return new String[]{"S" + e.season + " E" + e.number + (e.title.isEmpty() ? "" : "  " + e.title), e.thumb};
        }, i -> { if (i != now - from) playEpisode(list.get(i).season, list.get(i).number); }, at - from);
    }

    GradientDrawable pill(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(dp(18));
        d.setColor(color);
        return d;
    }

    GradientDrawable rounded(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(dp(12));
        d.setColor(color);
        return d;
    }

    /** `min`: the card's width in pixels (the picture is kept no bigger). */
    void loadStill(ImageView into, String url, int min) {
        String key = url + "@" + min;
        into.setTag(key);
        android.graphics.Bitmap hit = Home.images.get(key);
        if (hit != null) { into.setImageBitmap(hit); return; }
        Home.imagePool.execute(() -> {
            android.graphics.Bitmap b = Home.fetch(url, min);
            if (b == null) return;
            Home.images.put(key, b);
            runOnUiThread(() -> { if (key.equals(into.getTag())) into.setImageBitmap(b); });
        });
    }

    void closePanel() {
        if (panel == null) return;
        ((android.view.ViewGroup) panel.getParent()).removeView(panel);
        panel = null;
        bottomBar.setTranslationY(0);
        bottomBar.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0x00000000, 0xCC000000}));
        if (shelfOpen) { shelfOpen = false; showControls(); }   // the controls were held open for the strip: their timer runs again
    }

    /** Sub / Dub: the page's own choice (a dropdown or toggle that frame.js found: label -> its key), else Sub and Dub by the site's address (key ""). */
    Map<String, String> subDub() {
        Map<String, String> out = new java.util.LinkedHashMap<>();
        WebActivity page = WebActivity.active;
        if (page == null) return out;
        if (page.audios.size() >= 2) for (Map.Entry<String, String[]> e : page.audios.entrySet()) out.put(e.getValue()[0], e.getKey());
        else if (page.show != null && page.show.anime && Sites.hasAudioLink(page.siteUrl) && pageEpisode() != null) {
            out.put("Sub", "");
            out.put("Dub", "");
        }
        return out;
    }

    /** The Sub / Dub playing: the page's selected one, else the one picked for this site before, else Sub. */
    String subDubNow() {
        WebActivity page = WebActivity.active;
        if (page == null) return "";
        for (String[] v : page.audios.values()) if (!v[1].isEmpty()) return v[0];
        String want = App.prefs.getString("siteAudio:" + page.siteKey(), "");
        return want.isEmpty() ? "Sub" : want;
    }

    /** One tap switches between two (Sub, Dub); more than two (Sub, Dub, Hindi) are listed. */
    void pickSubDub() {
        Map<String, String> m = subDub();
        if (m.size() < 2) return;
        List<String> labels = new ArrayList<>(m.keySet());
        String now = subDubNow();
        if (labels.size() == 2) {
            String other = labels.get(labels.get(0).equalsIgnoreCase(now) ? 1 : 0);
            switchSubDub(other, m.get(other));
            return;
        }
        List<String> shown = new ArrayList<>();
        for (String l : labels) shown.add(l + (l.equalsIgnoreCase(now) ? "  \u2713" : ""));
        sheet(App.t(R.string.player_sub_dub, now), shown.toArray(new String[0]), (d, i) -> switchSubDub(labels.get(i), m.get(labels.get(i))));
    }

    void switchSubDub(String label, String key) {
        WebActivity page = WebActivity.active;
        if (!playerUiActive() || page == null || page.isFinishing() || page.isDestroyed()) return;
        page.rememberAudio(label);
        carryMs = player.getCurrentPosition();   // the same episode in the other language: carry on from here
        carryAt = SystemClock.elapsedRealtime();
        carryIdentity = historyIdentityKey();
        if (!key.isEmpty()) {
            for (Map.Entry<String, String[]> e : page.audios.entrySet()) e.getValue()[1] = e.getKey().equals(key) ? "1" : "";   // the pick is now the one playing
            page.switchServer(key);
        }
        else {
            int[] pe = pageEpisode();
            if (pe == null || !page.queueEpisode(Math.max(1, pe[0]), pe[1])) return;
        }
        say(label);
        finish();
    }

    // ---- OpenSubtitles ----

    /** Only for a page's movie or episode, never a live channel. */
    boolean canSearchSubs() {
        return getIntent().hasExtra("pageTitle") && player != null && !player.isCurrentMediaItemLive();
    }

    /** Pick a subtitle source without changing the existing OpenSubtitles and Zimubaba flows. */
    void searchSubs() {
        if (!playerUiActive()) return;
        final ExoPlayer expectedPlayer = player;
        final int expectedGeneration = playbackGeneration;
        sheet("Sumber pencarian subtitle", new String[]{"OpenSubtitles", "Zimubaba.xyz", "SubtitleCat"}, (d, source) -> {
            if (!currentPlayerUi(expectedPlayer) || playbackGeneration != expectedGeneration) return;
            if (source == 1) {
                String root = "https://zimubaba.xyz/";
                zimubabaGeneration = expectedGeneration;
                startActivityForResult(WebActivity.open(this, "Zimubaba.xyz", root, root)
                    .putExtra("subtitle_download_return", true), REQ_ZIMUBABA);
                return;
            }
            if (source == 2) {
                showSubtitleCatModes(expectedPlayer, expectedGeneration);
                return;
            }
            if (source != 0) return;
            searchOpenSubtitlesLanguage(expectedPlayer, expectedGeneration);
        });
    }

    /** SubtitleCat offers automatic title search or a manually supplied release-detail URL. */
    private void showSubtitleCatModes(ExoPlayer expectedPlayer, int expectedGeneration) {
        if (!currentPlayerUi(expectedPlayer) || playbackGeneration != expectedGeneration) return;
        sheet("SubtitleCat", new String[]{"Cari otomatis berdasarkan judul", "Download Original SRT dari URL detail (.html)"}, (d, mode) -> {
            if (!currentPlayerUi(expectedPlayer) || playbackGeneration != expectedGeneration) return;
            if (mode == 0) {
                String title = History.cleanTitle(String.valueOf(getIntent().getStringExtra("pageTitle")),
                    String.valueOf(getIntent().getStringExtra("site")));
                String searchUrl;
                try {
                    searchUrl = "https://www.subtitlecat.com/index.php?search="
                        + java.net.URLEncoder.encode(title, "UTF-8");
                } catch (Exception ignored) {
                    searchUrl = "https://www.subtitlecat.com/";
                }
                openSubtitleCat(expectedPlayer, expectedGeneration, searchUrl, false);
            } else if (mode == 1) {
                android.widget.EditText input = new android.widget.EditText(this);
                input.setSingleLine(true);
                input.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_URI);
                input.setHint("https://www.subtitlecat.com/subs/...html");
                new AlertDialog.Builder(this).setTitle("URL halaman subtitle SubtitleCat").setView(input)
                    .setPositiveButton("Buka", (dialog, which) -> {
                        if (!currentPlayerUi(expectedPlayer) || playbackGeneration != expectedGeneration) return;
                        String address = input.getText().toString().trim();
                        if (!validSubtitleCatDetailUrl(address)) {
                            say("URL SubtitleCat harus berupa halaman detail .html");
                            return;
                        }
                        openSubtitleCat(expectedPlayer, expectedGeneration, address, true);
                    }).setNegativeButton(android.R.string.cancel, null).show();
            }
        });
    }

    private boolean validSubtitleCatDetailUrl(String address) {
        try {
            java.net.URL u = new java.net.URL(address);
            return "https".equalsIgnoreCase(u.getProtocol())
                && "www.subtitlecat.com".equalsIgnoreCase(u.getHost())
                && u.getPath().matches("(?i).+\\.html$") && u.getUserInfo() == null;
        } catch (Exception ignored) { return false; }
    }

    private void openSubtitleCat(ExoPlayer expectedPlayer, int expectedGeneration, String address, boolean autoOriginal) {
        if (!currentPlayerUi(expectedPlayer) || playbackGeneration != expectedGeneration) return;
        subtitleCatGeneration = expectedGeneration;
        startActivityForResult(WebActivity.open(this, "SubtitleCat", "https://www.subtitlecat.com/", address)
            .putExtra("subtitle_download_return", true)
            .putExtra("subtitlecat_auto_original", autoOriginal), REQ_SUBTITLECAT);
    }

    /** Existing native search: choose language, then a matching subtitle release. */
    private void searchOpenSubtitlesLanguage(ExoPlayer expectedPlayer, int expectedGeneration) {
        if (!currentPlayerUi(expectedPlayer) || playbackGeneration != expectedGeneration) return;
        List<String> codes = Subs.languages(), names = new ArrayList<>();
        for (String c : codes) names.add(Subs.language(c));
        sheet(App.t(R.string.player_subs_language), names.toArray(new String[0]), (d, i) -> {
            if (!currentPlayerUi(expectedPlayer) || playbackGeneration != expectedGeneration
                    || i < 0 || i >= codes.size()) return;
            say(App.t(R.string.player_searching_subs));
            findSubs(codes.get(i), found -> pickRelease(codes.get(i), found), true);
        });
    }

    /** The files in one language for what is playing go to `then` (main thread) when there are any; `loud` says why when there are none. */
    void findSubs(String lang, java.util.function.Consumer<List<Subs.Sub>> then, boolean loud) {
        Intent in = getIntent();
        String imdb = in.getStringExtra("imdb"), title = History.cleanTitle(String.valueOf(in.getStringExtra("pageTitle")), String.valueOf(in.getStringExtra("site")));
        // The page's own URL/title say which episode is playing (the site may have moved on from the one picked in the catalog)
        int[] pe = pageEpisode();
        final int s = pe == null ? 0 : Math.max(1, pe[0]), e = pe == null ? 0 : pe[1];
        final boolean needsEpisode = in.getBooleanExtra("series", false) && pe == null;
        final int expectedGeneration = playbackGeneration;
        final int expectedSubtitleRequest = ++subtitleRequest;
        subtitleRequestGeneration = expectedGeneration;
        App.io.execute(() -> {
            String id = needsEpisode ? "" : imdb == null || !imdb.startsWith("tt") ? Subs.imdbFor(title, s > 0) : imdb;
            List<Subs.Sub> found = id.isEmpty() ? null : Subs.search(id, s, e, lang);
            runOnUiThread(() -> {
                if (!playerUiActive() || playbackGeneration != expectedGeneration
                        || subtitleRequest != expectedSubtitleRequest) return;
                if (found == null) { if (loud) say(App.t(needsEpisode ? R.string.player_open_episode : R.string.player_not_on_opensubs)); }
                else if (found.isEmpty()) { if (loud) say(App.t(R.string.player_no_subs_lang, Subs.language(lang))); }
                else then.accept(found);
            });
        });
    }

    void pickRelease(String lang, List<Subs.Sub> found) {
        final int expectedGeneration = playbackGeneration;
        final int expectedSubtitleRequest = subtitleRequest;
        List<Subs.Sub> files = found.subList(0, Math.min(60, found.size()));
        List<String> names = new ArrayList<>();
        for (Subs.Sub f : files) names.add(f.release + (f.hearingImpaired ? "  \u00B7  CC" : "") + (f.source.equals("OpenSubtitles") ? "" : "  \u00B7  " + f.source));
        sheet(App.t(R.string.player_pick_release, Subs.language(lang)), names.toArray(new String[0]), (d, j) -> {
                if (!playerUiActive() || playbackGeneration != expectedGeneration
                        || subtitleRequest != expectedSubtitleRequest) return;
                for (String k : subKeys(false)) { Subs.remember(k, files.get(j)); Subs.rememberTrack(k, null, "", 0); }   // the file replaces a track picked before
                addSubtitle(files.get(j));
            });
    }

    /** Which movie or episode is playing, to remember its subtitle file: IMDb id (else the page's title), plus season and episode. Null for an episode we can't tell. */
    List<String> subKeys(boolean older) {
        Intent in = getIntent();
        List<String> keys = new ArrayList<>();
        int[] pe = pageEpisode();
        if (pe == null && in.getBooleanExtra("series", false)) return keys;
        String tail = pe == null ? "" : ":" + pe[0] + ":" + pe[1], site = String.valueOf(in.getStringExtra("site")), raw = String.valueOf(in.getStringExtra("pageTitle"));
        String imdb = in.getStringExtra("imdb");
        boolean hasImdb = imdb != null && !imdb.isEmpty() && !imdb.equals("null");
        if (hasImdb) keys.add(imdb + tail);
        String title = History.same(History.titleOf(raw, site));
        if (!title.isEmpty()) keys.add("t:" + title + tail);
        if (older && !hasImdb) keys.add(History.cleanTitle(raw, site).toLowerCase(Locale.ROOT) + tail);   // how earlier versions filed a title without an IMDb id
        return keys;
    }

    /** The stream's own subtitle track picked for this video before: the same language and name, else the same place in the list; false when none fits. */
    boolean restoreTrack(JSONObject r) {
        String want = androidx.media3.common.util.Util.normalizeLanguageCode(r.optString("lang")), label = r.optString("label");
        int idx = r.optInt("index"), n = 0, score = 0, bestT = -1;
        Tracks.Group best = null;
        for (Tracks.Group g : player.getCurrentTracks().getGroups()) {
            if (g.getType() != C.TRACK_TYPE_TEXT) continue;
            for (int t = 0; t < g.length; t++) {
                if (!g.isTrackSupported(t)) continue;
                androidx.media3.common.Format f = g.getTrackFormat(t);
                n++;
                int sc = (!want.isEmpty() && f.language != null && androidx.media3.common.util.Util.normalizeLanguageCode(f.language).equals(want) ? 2 : 0)
                    + (labelOf(f, R.string.player_subs_n, n).equals(label) ? 2 : 0) + (n == idx ? 1 : 0);
                if (sc > score) { score = sc; best = g; bestT = t; }
            }
        }
        if (best == null || score < 2) return false;   // neither the language nor the name matches: leave it off
        player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .clearOverridesOfType(C.TRACK_TYPE_TEXT).addOverride(new TrackSelectionOverride(best.getMediaTrackGroup(), bestT)).build());
        say(App.t(R.string.player_subs_lang, labelOf(best.getTrackFormat(bestT), R.string.player_subs_n, n)));
        return true;
    }

    /** At the start: the file picked for this video before; else, with Auto subtitles on, the stream's own track or OpenSubtitles' first file in your language. */
    void autoSubs() {
        // Stremio inline subtitles often have extensionless URLs or require request headers.
        // Fetch them to a local UTF-8 file and detect the real format before Media3 parses them.
        // Website pages and Stremio add-ons both hand inline subtitle URLs to this player.
        // Download and verify those tracks first (VTT/SRT/ASS), rather than leaving a remote
        // configuration that may fail on CDN cookies, Referer requirements or wrong MIME types.
        ArrayList<String> inlineSubs = getIntent().getStringArrayListExtra("subs");
        if (inlineSubs != null && !inlineSubs.isEmpty()) {
            subtitleRequestGeneration = playbackGeneration;
            fetchAddonSubtitleTracks(++subtitleRequest);
            return;
        }
        if (!canSearchSubs()) return;
        Subs.Sub kept = null;
        JSONObject track = null;
        for (String k : subKeys(true)) {
            if (kept == null) kept = Subs.remembered(k);
            if (track == null) track = Subs.rememberedTrack(k);
        }
        // A pick found under one key is filed under the others too: opened from the catalog or from Continue watching, it is the same video
        if (kept != null) { for (String k : subKeys(false)) Subs.remember(k, kept); addSubtitle(kept); return; }
        if (track != null) {
            for (String k : subKeys(false)) Subs.rememberTrack(k, track.optString("lang"), track.optString("label"), track.optInt("index"));
            if (restoreTrack(track)) return;
        }
        if (!Subs.auto()) return;
        String lang = Subs.preferred(), want = androidx.media3.common.util.Util.normalizeLanguageCode(lang);
        for (Tracks.Group g : player.getCurrentTracks().getGroups()) {
            if (g.getType() != C.TRACK_TYPE_TEXT) continue;
            for (int t = 0; t < g.length; t++) {
                String l = g.getTrackFormat(t).language;
                if (!g.isTrackSupported(t) || l == null || !androidx.media3.common.util.Util.normalizeLanguageCode(l).equals(want)) continue;
                player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                    .addOverride(new TrackSelectionOverride(g.getMediaTrackGroup(), t)).build());
                say(App.t(R.string.player_subs_lang, Subs.language(lang)));
                return;
            }
        }
        findSubs(lang, found -> addSubtitle(found.get(0)), false);   // the most downloaded file in your language
    }

    /**
     * Download every inline website/Stremio subtitle, inspect its bytes (SRT/VTT/ASS, including gzip/zip),
     * and replace remote configurations with verified local UTF-8 tracks.
     */
    private void fetchAddonSubtitleTracks(int request) {
        ArrayList<String> urls = getIntent().getStringArrayListExtra("subs");
        if (urls == null || urls.isEmpty()) return;
        JSONObject labels, languages, perUrlHeaders;
        try { labels = new JSONObject(String.valueOf(getIntent().getStringExtra("subLabels"))); }
        catch (Exception e) { labels = new JSONObject(); }
        try { languages = new JSONObject(String.valueOf(getIntent().getStringExtra("subLanguages"))); }
        catch (Exception e) { languages = new JSONObject(); }
        try { perUrlHeaders = new JSONObject(String.valueOf(getIntent().getStringExtra("subHeaders"))); }
        catch (Exception e) { perUrlHeaders = new JSONObject(); }
        final JSONObject labelMap = labels, languageMap = languages, headerMap = perUrlHeaders;
        final String streamUrl = getIntent().getStringExtra("url");
        final String streamHeaders = getIntent().getStringExtra("headers");
        App.io.execute(() -> {
            List<MediaItem.SubtitleConfiguration> local = new ArrayList<>();
            List<String> failed = new ArrayList<>();
            for (int i = 0; i < urls.size(); i++) {
                String address = urls.get(i);
                String lang = languageMap.optString(address, "und");
                String label = labelMap.optString(address, Subs.language(lang));
                try {
                    SubFetch.Fetched fetched = SubFetch.fetch(downloadUrl -> {
                        JSONObject supplied = headerMap.optJSONObject(address);
                        if (supplied == null) supplied = new JSONObject();
                        try {
                            HttpURLConnection connection = openSubtitleConnection(downloadUrl, supplied, streamUrl, streamHeaders);
                            return SubFetch.openDownload(connection);
                        } catch (IOException error) {
                            throw error;
                        } catch (Exception error) {
                            throw new IOException("Subtitle request rejected: " + error.getMessage(), error);
                        }
                    }, address, "", lang, new java.io.File(App.app.getCacheDir(), "subs"));
                    String mime = fetched.ext.equals("vtt") ? MimeTypes.TEXT_VTT
                        : fetched.ext.equals("srt") ? MimeTypes.APPLICATION_SUBRIP : MimeTypes.TEXT_SSA;
                    MediaItem.SubtitleConfiguration.Builder config = new MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(fetched.file))
                        .setId("addon-local-" + i).setMimeType(mime).setLanguage(lang)
                        .setLabel(label + " · StreamHub");
                    if (local.isEmpty()) config.setSelectionFlags(C.SELECTION_FLAG_DEFAULT);
                    local.add(config.build());
                } catch (Exception e) {
                    failed.add(label + ": " + (e.getMessage() == null ? "unduhan gagal" : e.getMessage()));
                    Log.w(TAG, "add-on subtitle download failed for host=" + safeHost(address));
                }
            }
            runOnUiThread(() -> {
                if (!currentSubtitleRequest(request)) return;
                if (local.isEmpty()) {
                    // Preserve remote tracks as a manual fallback if a host refuses the local download.
                    player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).build());
                    say("Subtitle add-on gagal diunduh (" + (failed.isEmpty() ? "tidak ada berkas valid" : failed.get(0)) + "). Track asli tetap tersedia.");
                    return;
                }
                subList.removeIf(track -> track.id != null && track.id.startsWith("addon-inline-"));
                subList.addAll(local);
                mediaItem.setSubtitleConfigurations(subList);
                long position = player.getCurrentPosition();
                boolean playing = player.getPlayWhenReady();
                player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                    .clearOverridesOfType(C.TRACK_TYPE_TEXT).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).build());
                playbackGeneration++;
                xdramaDiag("media-set source=addon-subtitle-reload generation=" + playbackGeneration);
                player.setMediaItem(mediaItem.build(), position);
                xdramaDiag("player-prepare source=addon-subtitle-reload generation=" + playbackGeneration);
                player.prepare();
                player.setPlayWhenReady(playing);
                say("Subtitle berhasil dimuat: " + local.size() + (failed.isEmpty() ? "" : " · gagal " + failed.size()));
            });
        });
    }

    /**
     * Download add-on subtitles without allowing a redirect to replay Authorization,
     * Cookie, Referer or Origin headers to another host.
     */
    private HttpURLConnection openSubtitleConnection(String address, JSONObject supplied,
                                                       String streamUrl, String streamHeaders) throws Exception {
        if (address == null || address.length() > 8192 || supplied == null || supplied.toString().length() > 16384)
            throw new SecurityException("Subtitle request is too large");
        java.net.URL original = new java.net.URL(address);
        if (original.getUserInfo() != null || !("http".equalsIgnoreCase(original.getProtocol())
                || "https".equalsIgnoreCase(original.getProtocol())))
            throw new SecurityException("Unsupported subtitle URL");
        JSONObject initialHeaders = new JSONObject(supplied.toString());
        try {
            java.net.URL video = new java.net.URL(streamUrl);
            if (sameHttpOrigin(video, original)) {
                JSONObject inherited = new JSONObject(streamHeaders == null ? "{}" : streamHeaders);
                java.util.Iterator<String> it = inherited.keys();
                while (it.hasNext()) {
                    String key = it.next();
                    if (!initialHeaders.has(key)) initialHeaders.put(key, inherited.optString(key));
                }
            }
        } catch (Exception ignored) { }

        java.net.URL current = original;
        for (int hop = 0; hop <= 5; hop++) {
            if (current.getUserInfo() != null || !("http".equalsIgnoreCase(current.getProtocol())
                    || "https".equalsIgnoreCase(current.getProtocol())))
                throw new SecurityException("Unsupported subtitle redirect URL");
            if ("https".equalsIgnoreCase(original.getProtocol()) && !"https".equalsIgnoreCase(current.getProtocol()))
                throw new SecurityException("Subtitle redirect from HTTPS to HTTP is blocked");
            // Site/add-on subtitles are public resources, not a LAN exception.
            // Validate each redirect against the route used for the connection;
            // WARP may resolve a public hostname when Android DNS cannot.
            Proxy subtitleProxy = Warp.proxyFor(current.getHost());
            NuvioNetworkGuard.validateForProxy(current, subtitleProxy);
            HttpURLConnection connection = Warp.connect(current.toString(),
                subtitleProxy, 12000, 20000);
            connection.setConnectTimeout(12000);
            connection.setReadTimeout(20000);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("Accept", "text/plain, text/vtt, */*");
            connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) AppleWebKit/537.36 Chrome/130.0 Mobile Safari/537.36 StreamHub/1.0");
            boolean sameOrigin = sameHttpOrigin(original, current);
            java.util.Iterator<String> it = initialHeaders.keys();
            while (it.hasNext()) {
                String key = it.next();
                boolean safe = key.equalsIgnoreCase("User-Agent") || key.equalsIgnoreCase("Accept")
                    || key.equalsIgnoreCase("Accept-Language");
                if (sameOrigin || safe) {
                    if (!key.equalsIgnoreCase("Host") && !key.equalsIgnoreCase("Content-Length")
                            && !key.equalsIgnoreCase("Connection") && !key.equalsIgnoreCase("Cookie"))
                        connection.setRequestProperty(key, initialHeaders.optString(key));
                }
            }
            // Add-on subtitle redirects can cross to unrelated hosts. Keep the WebView
            // session cookie on the original origin only; never attach a different
            // host's pre-existing CookieManager session just because it is cached.
            if (sameOrigin) {
                String cookie = CookieManager.getInstance().getCookie(current.toString());
                if (cookie != null && !cookie.isEmpty()) connection.setRequestProperty("Cookie", cookie);
            }
            int status = connection.getResponseCode();
            if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                String location = connection.getHeaderField("Location");
                connection.disconnect();
                if (location == null || location.trim().isEmpty() || hop == 5)
                    throw new java.io.IOException("Invalid or excessive subtitle redirect");
                current = new java.net.URL(current, location);
                continue;
            }
            if (status < 200 || status >= 300) {
                connection.disconnect();
                throw new java.io.IOException("Subtitle HTTP " + status);
            }
            return connection;
        }
        throw new java.io.IOException("Too many subtitle redirects");
    }

    private static boolean sameHttpOrigin(java.net.URL a, java.net.URL b) {
        int ap = a.getPort() >= 0 ? a.getPort() : ("https".equalsIgnoreCase(a.getProtocol()) ? 443 : 80);
        int bp = b.getPort() >= 0 ? b.getPort() : ("https".equalsIgnoreCase(b.getProtocol()) ? 443 : 80);
        return a.getProtocol().equalsIgnoreCase(b.getProtocol())
            && a.getHost().equalsIgnoreCase(b.getHost()) && ap == bp;
    }

    // ---- Volume boost ----

    static final int BOOST_MAX = 20;   // both boosts: 0 is off, 20 is the most

    /** Settings, Volume boost: the dB every video starts with. */
    static int boostDb() {
        return Math.max(0, Math.min(BOOST_MAX, App.prefs.getInt("boost", 0)));
    }

    /** Settings, Dialog boost: the level every video starts with. 10 is what the old on / off switch meant by On. */
    static int dialogLevel() {
        int level = App.prefs.contains("dialogLevel") ? App.prefs.getInt("dialogLevel", 0) : App.prefs.getBoolean("dialogBoost", false) ? 10 : 0;
        return Math.max(0, Math.min(BOOST_MAX, level));
    }

    static String boostLabel(int db) {
        return db == 0 ? App.t(R.string.player_off) : App.t(R.string.player_db, db);
    }

    /**
     * Volume boost: LoudnessEnhancer (raises the level, limits the peaks). Dialog boost, level 1-20: an Equalizer that only CUTS (rumble
     * and bass down, voices untouched; the cuts grow with the level up to the device's limit) plus 0.4 dB of LoudnessEnhancer make-up
     * per level, so voices come out louder. Positive Equalizer gains are
     * avoided on purpose: Android's bundled Equalizer turns the whole output down by its largest boost to avoid clipping, which
     * made "dialog boost" quieter. Effects also move the track to another output path on many devices, so when the last one is
     * switched off the audio output is rebuilt (a new audio session) to go back to the normal path. With both off nothing is
     * attached. told = the user just changed a boost (only then is "doesn't work on this device" worth saying).
     */
    void applyBoost(boolean told) {
        boolean had = booster != null || voices != null;
        if (booster != null) { booster.release(); booster = null; }
        if (voices != null) { voices.release(); voices = null; }
        if (player == null) return;
        int gain = boost * 100 + voice * 40;   // millibels
        if (gain == 0) {
            if (had) player.setAudioSessionId(((AudioManager) getSystemService(AUDIO_SERVICE)).generateAudioSessionId());
            return;
        }
        if (player.getAudioSessionId() == 0) return;
        try {
            booster = new android.media.audiofx.LoudnessEnhancer(player.getAudioSessionId());
            booster.setTargetGain(gain);
            booster.setEnabled(true);
            if (voice > 0) {
                voices = new android.media.audiofx.Equalizer(0, player.getAudioSessionId());
                short[] range = voices.getBandLevelRange();
                for (short b = 0; b < voices.getNumberOfBands(); b++) {
                    int hz = voices.getCenterFreq(b) / 1000;   // reported in milliHertz
                    int level = (hz < 150 ? -900 : hz < 400 ? -500 : hz < 800 ? -150 : hz <= 5000 ? 0 : -200) * voice / 10;
                    voices.setBandLevel(b, (short) Math.max(range[0], Math.min(range[1], level)));
                }
                voices.setEnabled(true);
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "audio boost", e);
            if (told) say(App.t(R.string.player_boost_unsupported));
        }
    }

    /**
     * Volume boost and Dialog boost, each 0-20 with − and +. From Settings they are saved (every video starts with them), from the player
     * they change this video only; `closed` runs when the panel goes away.
     */
    static void audioPanel(android.app.Activity a, java.util.function.IntSupplier boost, java.util.function.IntConsumer setBoost,
                           java.util.function.IntSupplier level, java.util.function.IntConsumer setLevel, Runnable closed) {
        LinearLayout body = new LinearLayout(a);
        body.setOrientation(LinearLayout.VERTICAL);
        List<Runnable> refresh = new ArrayList<>();
        Runnable after = () -> { for (Runnable r : refresh) r.run(); };
        Subs.row(a, body, refresh, App.t(R.string.home_volume_boost), () -> boostLabel(boost.getAsInt()),
            by -> setBoost.accept(Math.max(0, Math.min(BOOST_MAX, boost.getAsInt() + by))), after);
        Subs.row(a, body, refresh, App.t(R.string.home_dialog_boost), () -> level.getAsInt() == 0 ? App.t(R.string.player_off) : String.valueOf(level.getAsInt()),
            by -> setLevel.accept(Math.max(0, Math.min(BOOST_MAX, level.getAsInt() + by))), after);
        Subs.show(a, App.t(R.string.audio_title), body, App.t(R.string.audio_help), () -> { setBoost.accept(0); setLevel.accept(0); after.run(); }, closed);
    }

    // Side-load the file and restart the stream at the same spot with it switched on
    /** Downloads the file (unpacked, converted to UTF-8, kept for next time), then shows it as the subtitle track. */
    void addSubtitle(Subs.Sub sub) {
        subtitleRequestGeneration = playbackGeneration;
        fetchSubtitle(sub, ++subtitleRequest, 0);
    }

    private void fetchSubtitle(Subs.Sub sub, int request, int attempt) {
        if (!currentSubtitleRequest(request)) return;
        App.io.execute(() -> {
            try {
                SubFetch.Fetched fetched = Subs.fetch(sub);
                runOnUiThread(() -> { if (currentSubtitleRequest(request)) showSubtitle(sub, fetched); });
            } catch (SubFetch.RetryLaterException pending) {
                runOnUiThread(() -> {
                    if (!currentSubtitleRequest(request)) return;
                    if (attempt < 2) {
                        say(App.t(R.string.player_subs_translating));
                        App.main.postDelayed(() -> fetchSubtitle(sub, request, attempt + 1), attempt == 0 ? 10000L : 25000L);
                    } else say(App.t(R.string.player_subs_failed));
                });
            } catch (java.io.IOException failed) {
                runOnUiThread(() -> { if (currentSubtitleRequest(request)) say(App.t(R.string.player_subs_failed)); });
            }
        });
    }

    private boolean currentSubtitleRequest(int request) {
        return request == subtitleRequest && subtitleRequestGeneration == playbackGeneration && playerUiActive();
    }

    void showSubtitle(Subs.Sub sub, SubFetch.Fetched f) {
        activeSubtitleFile = f.file;
        activeSubtitleLabel = sub.release == null ? "Subtitle" : sub.release;
        String mime = f.ext.equals("vtt") ? MimeTypes.TEXT_VTT : f.ext.equals("srt") ? MimeTypes.APPLICATION_SUBRIP : MimeTypes.TEXT_SSA;
        subList.removeIf(c -> "opensubtitles".equals(c.id));
        subList.add(new MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(f.file)).setId("opensubtitles").setMimeType(mime)
            .setLanguage(sub.lang).setLabel(Subs.language(sub.lang) + " (" + sub.source + ")").setSelectionFlags(C.SELECTION_FLAG_DEFAULT).build());
        mediaItem.setSubtitleConfigurations(subList);
        long pos = player.getCurrentPosition();
        boolean playing = player.getPlayWhenReady();
        player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon().clearOverridesOfType(C.TRACK_TYPE_TEXT).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).build());
        playbackGeneration++;
        xdramaDiag("media-set source=subtitle-install generation=" + playbackGeneration);
        player.setMediaItem(mediaItem.build(), pos);
        xdramaDiag("player-prepare source=subtitle-install generation=" + playbackGeneration);
        player.prepare();
        player.setPlayWhenReady(playing);
        say(App.t(R.string.player_subs_lang, Subs.language(sub.lang)));
        // Auto-sync: once enough has played, line the file up with the speech (a release with a recap is often minutes off)
        restoreSubtitleTiming();
        syncCues = null;
        syncTries = 0;
        syncSet = Subs.delayMs;
        syncGeneration = playbackGeneration;
        final int expectedSyncGeneration = syncGeneration;
        App.io.execute(() -> {
            try {
                List<long[]> cues = SubSync.cues(f.file);
                runOnUiThread(() -> {
                    if (playerUiActive() && playbackGeneration == expectedSyncGeneration && syncGeneration == expectedSyncGeneration)
                        syncCues = cues;
                });
            } catch (java.io.IOException ignored) { }
        });
        App.main.removeCallbacks(syncCheck);
        App.main.postDelayed(syncCheck, 45000);
    }

    /** Stable per-title/episode key, so subtitle auto-sync survives quality/server switches and app restarts. */
    String subtitleTimingKey() {
        String titleKey = History.cleanTitle(String.valueOf(getIntent().getStringExtra("pageTitle")), String.valueOf(getIntent().getStringExtra("site")));
        int[] pe = pageEpisode();
        String episode = pe == null ? "movie" : "s" + pe[0] + "e" + pe[1];
        String imdb = String.valueOf(getIntent().getStringExtra("imdb"));
        String raw = (imdb.startsWith("tt") ? imdb : titleKey.toLowerCase(Locale.ROOT)) + ":" + episode;
        return "subtitleTiming:" + Integer.toHexString(raw.hashCode());
    }

    void restoreSubtitleTiming() {
        String key = subtitleTimingKey();
        if (App.prefs.contains(key)) Subs.delayMs = App.prefs.getLong(key, Subs.delayMs);
    }

    void saveSubtitleTiming(long delay) {
        App.prefs.edit().putLong(subtitleTimingKey(), delay).apply();
    }

    /** Every 45 s (8 times at most) until the file is lined up with the speech, unless you set the timing yourself. */
    final Runnable syncCheck = new Runnable() {
        @Override public void run() {
            if (!playerUiActive() || syncGeneration != playbackGeneration || syncCues == null
                    || Subs.delayMs != syncSet || syncTries++ >= 8) return;
            final int expectedGeneration = syncGeneration;
            float[] level = meter.snapshot();
            List<long[]> cues = syncCues;
            App.io.execute(() -> {
                Long d = SubSync.offset(level, cues);
                Log.i("SubSync", "try " + syncTries + ": " + (d == null ? "not sure yet" : d + " ms"));
                runOnUiThread(() -> {
                    if (!playerUiActive() || playbackGeneration != expectedGeneration
                            || syncGeneration != expectedGeneration || Subs.delayMs != syncSet) return;
                    if (d == null) { App.main.postDelayed(syncCheck, 45000); return; }
                    if (Math.abs(d - Subs.delayMs) < 250) return;   // already in sync
                    boolean jump = Math.abs(d - Subs.delayMs) > 5000;
                    Subs.delayMs = syncSet = d;
                    saveSubtitleTiming(d);
                    if (jump) player.seekTo(player.getCurrentPosition());   // the subtitle track picks up its new place
                    say(App.t(R.string.player_subs_synced, Subs.delayLabel()));
                });
            });
        }
    };

    // ---- Picture in picture (phone): Home while a video plays keeps it playing in a small window ----

    static final String PIP_TOGGLE = "me.champdev.weblock.PIP_TOGGLE";
    boolean inPip, offScreen;   // in the small window; stopped (not seen at all)
    final android.content.BroadcastReceiver pipToggle = new android.content.BroadcastReceiver() {
        @Override public void onReceive(android.content.Context c, Intent i) {
            if (player == null) return;
            if (player.isPlaying()) player.pause(); else player.play();
        }
    };

    boolean canPip() {
        return !App.tv && player != null && casting == null && !isFinishing()
            && getPackageManager().hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE);
    }

    /** The window's shape (the picture's, within what Android allows), a play / pause button, and (Android 12+) going in by itself on Home while playing. */
    android.app.PictureInPictureParams pipParams() {
        float r = videoRatio > 0 ? Math.max(0.42f, Math.min(2.38f, videoRatio)) : 16f / 9;
        boolean playing = player.isPlaying();
        String label = App.t(playing ? R.string.player_pause : R.string.player_play);
        android.app.PendingIntent pi = android.app.PendingIntent.getBroadcast(this, 0, new Intent(PIP_TOGGLE).setPackage(getPackageName()),
            android.app.PendingIntent.FLAG_IMMUTABLE | android.app.PendingIntent.FLAG_UPDATE_CURRENT);
        android.app.RemoteAction act = new android.app.RemoteAction(android.graphics.drawable.Icon.createWithResource(this, playing ? R.drawable.ic_p_pause : R.drawable.ic_p_play), label, label, pi);
        android.app.PictureInPictureParams.Builder b = new android.app.PictureInPictureParams.Builder()
            .setAspectRatio(new android.util.Rational(Math.round(r * 1000), 1000)).setActions(Collections.singletonList(act));
        if (android.os.Build.VERSION.SDK_INT >= 31) b.setAutoEnterEnabled(playing).setSeamlessResizeEnabled(true);
        return b.build();
    }

    void updatePip() {
        if (canPip()) try { setPictureInPictureParams(pipParams()); } catch (IllegalStateException ignored) { }
    }

    // Before Android 12 there is no going in by itself: Home (leaving while it plays) asks for it
    @Override protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (android.os.Build.VERSION.SDK_INT < 31 && canPip() && player.isPlaying()) {
            try { enterPictureInPictureMode(pipParams()); } catch (IllegalStateException ignored) { }
        }
    }

    @Override public void onPictureInPictureModeChanged(boolean in, android.content.res.Configuration c) {
        super.onPictureInPictureModeChanged(in, c);
        inPip = in;
        if (debug != null) debug.setVisibility(debugOn && !in ? View.VISIBLE : View.GONE);
        if (in) {
            closePanel();
            hideControls();
            skipBtn.setVisibility(View.GONE);
            notice.setVisibility(View.GONE);
        } else if (offScreen) finishAndRemoveTask();   // the small window was closed: the video is done with
    }

    @Override protected void onStart() {
        super.onStart();
        offScreen = false;
        App.main.removeCallbacks(wallClockTick);
        // onStart can run before asynchronous URL validation has completed and buildUi() has created the clock.
        if (wallClock != null) {
            wallClock.setVisibility(View.VISIBLE);
            wallClock.setAlpha(1f);
            wallClockTick.run();
            wallClock.bringToFront();
        }
        // These UI/decoder sampling loops are only useful while the player is visible.
        // A stopped Activity may be retained (for example while another Activity is on top),
        // so restart them here rather than letting their Runnables keep the old Activity alive.
        if (player != null) {
            if (spinner != null) spinner.setVisibility(player.getPlaybackState() == Player.STATE_BUFFERING ? View.VISIBLE : View.GONE);
            if (subtitle != null) showCues(player.getCurrentCues());
            update();
            App.main.removeCallbacks(tick);
            App.main.post(tick);
            if (zoom != 0) {
                App.main.removeCallbacks(barLoop);
                App.main.post(barLoop);
            }
        }
        if (debugOn && player != null) {
            App.main.removeCallbacks(debugTick);
            debugTick.run();
        }
        if (syncCues != null && syncGeneration == playbackGeneration) {
            App.main.removeCallbacks(syncCheck);
            App.main.postDelayed(syncCheck, 45000);
        }
    }

    @Override protected void onStop() {
        offScreen = true;
        App.main.removeCallbacks(wallClockTick);
        if (spinner != null) spinner.setVisibility(View.GONE);
        if (subtitle != null) subtitle.setVisibility(View.GONE);
        App.main.removeCallbacks(tick);
        App.main.removeCallbacks(barLoop);
        App.main.removeCallbacks(debugTick);
        App.main.removeCallbacks(syncCheck);
        super.onStop();
        if (player == null) return;
        if (!sessionEnding) {
            player.pause();
            savePosition(true);
        }
    }

    /**
     * Remembers where this video is, for Continue watching and the next time it opens: on leaving and every 10 s while it plays.
     * Not a spot under 10 s of a video that was resumed (leaving right after opening must not wipe the saved place).
     */
    private String historyCatalogId() {
        Intent in = getIntent();
        return History.catalogId(in.getStringExtra("imdb"), in.getStringExtra("tmdb"), in.getStringExtra("historyCatalogId"));
    }

    private String historyRawTitle() {
        Intent in = getIntent();
        return History.withEpisode(in.getStringExtra("pageTitle"), in.getIntExtra("season", 0), in.getIntExtra("episode", 0));
    }

    private String historyIdentityKey() {
        Intent in = getIntent();
        String id = historyCatalogId(), site = in.getStringExtra("site");
        String title = site == null ? "" : History.same(History.titleOf(historyRawTitle(), site));
        String episode = History.episode(String.valueOf(in.getStringExtra("pageUrl")), historyRawTitle());
        if (!id.isEmpty()) return id + "|" + episode;
        return site == null || title.isEmpty() ? "" : site + "|" + title + "|" + episode;
    }

    void savePosition() { savePosition(false); }

    void savePosition(boolean durable) {
        if (sessionEnding) return;   // teardown already saved and invalidated this session's history token
        ExoPlayer expectedPlayer = player;
        String positionKey = base;
        if (expectedPlayer == null || positionKey == null || positionKey.isEmpty()) return;
        long dur = expectedPlayer.getDuration(), pos = expectedPlayer.getCurrentPosition();
        if (pos < 0 || pos < 10000 && startedAt > 10000) return;
        // An unknown duration is not evidence that the saved VOD position is invalid.
        // Keep the previous resume point rather than deleting it during preparation/buffering.
        if (dur == C.TIME_UNSET || dur <= 0 || expectedPlayer.isCurrentMediaItemLive()) return;
        if (!History.isComplete(pos, dur)) resume.put(positionKey, pos); else resume.remove(positionKey);
        if (dur > 0) {
            Intent in = getIntent();
            // Indexed website videos can carry a MIME extra too; that does not make them live TV.
            // Record only when the caller supplied the page identity, so IPTV/channel playback stays out.
            String site = in.getStringExtra("site"), siteUrl = in.getStringExtra("siteUrl");
            String pageUrl = in.getStringExtra("pageUrl"), pageTitle = in.getStringExtra("pageTitle");
            if (site != null && siteUrl != null && pageUrl != null && pageTitle != null)
                History.savePosition(site, historyRawTitle(), pageUrl, historyCatalogId(), historySessionToken, pos, dur, durable);
        }
    }

    // ---- Simkl, PunchPlay, Trakt, AniList, MyAnimeList ----

    boolean scrobbled, stopped;   // a start went out for this video; the stop went out
    final String session = java.util.UUID.randomUUID().toString();   // PunchPlay's playback_session_id for this video

    /** Tells Simkl, PunchPlay and Trakt where the video is (and the anime lists when an episode is done), for a movie or an episode from the catalog (live streams and unknown episodes are left out). */
    void scrobble(String action) {
        if (player == null || player.isCurrentMediaItemLive() || stopped || !scrobbled) return;
        long dur = player.getDuration();
        if (dur == C.TIME_UNSET || dur <= 0) return;
        boolean series = getIntent().getBooleanExtra("series", false);
        int[] episode = series ? pageEpisode() : null;
        if (series && episode == null) return;
        if (action.equals("stop")) stopped = true;
        Simkl.scrobble(action, getIntent().getStringExtra("imdb"), episode,
            player.getPlaybackState() == Player.STATE_ENDED ? 100 : player.getCurrentPosition() * 100.0 / dur);
        PunchPlay.scrobble(action, getIntent().getStringExtra("imdb"), title.getText().toString(), episode,
            player.getPlaybackState() == Player.STATE_ENDED ? dur : player.getCurrentPosition(), dur, session);
        double percent = player.getPlaybackState() == Player.STATE_ENDED ? 100 : player.getCurrentPosition() * 100.0 / dur;
        Trakt.scrobble(action, getIntent().getStringExtra("imdb"), episode, percent);
        if (action.equals("stop") && percent >= 80 && episode != null) {   // an anime episode counts on the anime lists too
            WebActivity page = WebActivity.active;
            AnimeSync.watched(seriesInfo != null ? seriesInfo : page != null ? page.show : null, episode[0], episode[1]);
        }
    }

    // ---- Cast (phone): send this video to an AnantPlay TV on the same Wi-Fi, then be its remote ----

    void pickTv() {
        if (!playerUiActive()) return;
        final int scanRequest = ++castRequest;
        java.util.List<String[]> list = Cast.targets();
        String[] labels = new String[list.size() + 1];
        for (int i = 0; i < list.size(); i++) labels[i] = list.get(i)[0];
        labels[list.size()] = App.t(R.string.cast_rescan);
        sheet(App.t(list.isEmpty() ? R.string.cast_no_tv : R.string.cast_to), labels, (d, i) -> {
            if (i < list.size()) { castTo(list.get(i)); return; }
            Cast.rescan(this);
            say(App.t(R.string.cast_looking));
            App.main.postDelayed(() -> {
                if (playerUiActive() && castRequest == scanRequest && casting == null) pickTv();
            }, 4000);
        });
    }

    /** t = {label, "cast" or "app", name, host:port}: Google Cast through the phone, or StreamHub on the TV. */
    void castTo(String[] t) {
        if (!playerUiActive() || t == null || t.length < 4) return;
        final int request = ++castRequest;
        final int expectedGeneration = playbackGeneration;
        if ("app".equals(t[1]) && Cast.pairedToken(t[3]).isEmpty()) {
            android.widget.EditText code = new android.widget.EditText(this);
            code.setSingleLine(true);
            code.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
            code.setHint("8-digit code shown in the TV notification");
            new AlertDialog.Builder(this).setTitle("Pair with " + t[2]).setMessage("Enter the pairing code displayed in the StreamHub notification on the TV.")
                .setView(code).setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton("Pair", (d, w) -> {
                    String entered = code.getText().toString().trim();
                    if (!entered.matches("[0-9]{8}")) { say("Invalid pairing code."); return; }
                    App.io.execute(() -> {
                        try {
                            Cast.pair(t[3], entered);
                            App.main.post(() -> {
                                if (playerUiActive() && castRequest == request && playbackGeneration == expectedGeneration)
                                    castTo(t);
                            });
                        } catch (Exception e) {
                            App.main.post(() -> {
                                if (playerUiActive() && castRequest == request && playbackGeneration == expectedGeneration)
                                    Toast.makeText(this, "TV pairing failed: " + e.getMessage(), Toast.LENGTH_LONG).show();
                            });
                        }
                    });
                }).show();
            return;
        }
        castToConnected(t);
    }

    void castToConnected(String[] t) {
        final int request = ++castRequest;
        final int expectedGeneration = playbackGeneration;
        final ExoPlayer expectedPlayer = player;
        if (!playerUiActive()) return;
        String name = t[2];
        say(App.t(R.string.cast_sending, name));
        final org.json.JSONObject m;
        try {
            m = Cast.describe(getIntent(), player.getCurrentPosition()).put("live", player.isCurrentMediaItemLive()).put("title", title.getText().toString());
        } catch (Exception e) { say(App.t(R.string.cast_failed)); return; }
        Cast.Tv tv = t[1].equals("cast") ? new Chromecast(t[3]) : t[1].equals("dlna") ? new Dlna(t[3]) : new Cast.App2Tv(t[3]);
        App.io.execute(() -> {
            String why;
            try { why = tv.start(m); } catch (Exception e) { android.util.Log.w(TAG, "cast", e); why = App.t(R.string.cast_unreachable, name); tv.close(); }
            String err = why;
            App.main.post(() -> {
                if (!playerUiActive() || castRequest != request || playbackGeneration != expectedGeneration
                        || player != expectedPlayer) {
                    tv.close();
                    return;
                }
                if (err != null) { Toast.makeText(this, err, Toast.LENGTH_LONG).show(); return; }
                if (Cast.session != null) Cast.session.close();
                Cast.session = tv;
                player.pause();
                casting = name;
                refreshChips();
                openRemote();
            });
        });
    }

    void openRemote() {
        if (!playerUiActive()) return;
        if (Cast.session == null) { casting = null; refreshChips(); return; }
        remoteCastRequest = castRequest;
        remotePlaybackGeneration = playbackGeneration;
        startActivityForResult(new android.content.Intent(this, Cast.Remote.class).putExtra("name", casting)
            .putExtra("title", title.getText().toString()), REQ_CAST);
    }

    void chooseSubtitleFile() {
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        pick.addCategory(Intent.CATEGORY_OPENABLE);
        pick.setType("*/*");
        pick.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/x-subrip", "text/vtt", "application/x-ssa", "text/plain", "application/octet-stream"});
        pick.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try { startActivityForResult(pick, REQ_SUBTITLE); }
        catch (Exception e) { say("Pemilih file tidak tersedia pada perangkat ini"); }
    }

    private void installLocalSubtitle(Uri uri) {
        if (uri == null || !playerUiActive()) return;
        final int expectedGeneration = playbackGeneration;
        final ExoPlayer expectedPlayer = player;
        App.io.execute(() -> {
            java.io.File copied = null;
            String display = "subtitle";
            try {
                if ("file".equalsIgnoreCase(uri.getScheme()) && uri.getLastPathSegment() != null)
                    display = uri.getLastPathSegment();
                android.database.Cursor c = getContentResolver().query(uri, new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null);
                if (c != null) {
                    try { if (c.moveToFirst()) { String n = c.getString(0); if (n != null && !n.trim().isEmpty()) display = n; } }
                    finally { c.close(); }
                }
                String lower = display.toLowerCase(Locale.ROOT);
                String ext = lower.matches("(?s).*\\.(srt|vtt|ass|ssa)$") ? lower.substring(lower.lastIndexOf('.') + 1) : "";
                if (ext.isEmpty()) throw new IOException("Format subtitle tidak didukung");
                java.io.File dir = new java.io.File(getCacheDir(), "external-subs");
                if (!dir.exists() && !dir.mkdirs()) throw new IOException("Folder cache tidak dapat dibuat");
                copied = new java.io.File(dir, "subtitle_" + System.currentTimeMillis() + "." + ext);
                try (java.io.InputStream in = getContentResolver().openInputStream(uri);
                     java.io.FileOutputStream out = new java.io.FileOutputStream(copied)) {
                    if (in == null) throw new IOException("File tidak dapat dibaca");
                    byte[] buf = new byte[16384]; int n; long total = 0;
                    while ((n = in.read(buf)) != -1) {
                        total += n;
                        if (total > 30L * 1024L * 1024L) throw new IOException("Ukuran subtitle melebihi 30 MB");
                        out.write(buf, 0, n);
                    }
                }
                final java.io.File ready = copied;
                final String label = display;
                runOnUiThread(() -> {
                    if (!playerUiActive() || player != expectedPlayer || playbackGeneration != expectedGeneration) {
                        ready.delete();
                        return;
                    }
                    String mime = ext.equals("vtt") ? MimeTypes.TEXT_VTT
                        : ext.equals("srt") ? MimeTypes.APPLICATION_SUBRIP : MimeTypes.TEXT_SSA;
                    subList.removeIf(sc -> "local-upload".equals(sc.id) || "opensubtitles".equals(sc.id));
                    activeSubtitleFile = ready;
                    activeSubtitleLabel = label;
                    subList.add(new MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(ready))
                        .setId("local-upload").setMimeType(mime).setLanguage(Locale.getDefault().getISO3Language())
                        .setLabel(label).setSelectionFlags(C.SELECTION_FLAG_DEFAULT).build());
                    mediaItem.setSubtitleConfigurations(subList);
                    long pos = player.getCurrentPosition();
                    boolean playing = player.getPlayWhenReady();
                    player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                        .clearOverridesOfType(C.TRACK_TYPE_TEXT).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).build());
                    playbackGeneration++;
                    xdramaDiag("media-set source=local-subtitle generation=" + playbackGeneration);
                    player.setMediaItem(mediaItem.build(), pos);
                    xdramaDiag("player-prepare source=local-subtitle generation=" + playbackGeneration);
                    player.prepare();
                    player.setPlayWhenReady(playing);
                    syncCues = null;
                    App.main.removeCallbacks(syncCheck);
                    say("Subtitle dimuat: " + label);
                });
            } catch (Exception e) {
                if (copied != null) copied.delete();
                String message = e.getMessage() == null ? "File subtitle gagal dibaca" : e.getMessage();
                runOnUiThread(() -> {
                    if (playerUiActive() && player == expectedPlayer && playbackGeneration == expectedGeneration) say(message);
                });
            }
        });
    }


    private boolean isAppSubtitleFormat(androidx.media3.common.Format f) {
        String id=f==null?null:f.id; if(id==null)return false;
        String v=id.toLowerCase(Locale.ROOT);
        return v.contains("local-upload")||v.contains("opensubtitles")||v.contains("gemini-translated");
    }
    private void captureGeminiEmbeddedCues(CueGroup group) {
        if(!geminiCaptureActive||group==null)return;
        long at=group.presentationTimeUs==C.TIME_UNSET?(player==null?-1:player.getCurrentPosition()):group.presentationTimeUs/1000L;
        if(at<0)return;
        StringBuilder b=new StringBuilder();
        for(Cue cue:group.cues){if(cue==null||cue.text==null)continue;String v=cue.text.toString().trim();if(v.isEmpty())continue;if(b.length()>0)b.append('\n');b.append(v);}
        String next=b.toString().trim();if(next.equals(geminiCaptureText))return;
        closeGeminiEmbeddedCue(at);geminiCaptureText=next;geminiCaptureStartMs=next.isEmpty()?-1:at;
    }
    private void closeGeminiEmbeddedCue(long end) {
        if(geminiCaptureStartMs<0||geminiCaptureText.isEmpty())return;
        if(end>geminiCaptureStartMs)geminiCapturedCues.add(new EmbeddedGeminiCue(geminiCaptureStartMs,end,geminiCaptureText));
        geminiCaptureStartMs=-1;geminiCaptureText="";
    }
    private void toggleGeminiEmbeddedCapture(ExoPlayer expected,int generation) {
        if(!currentPlayerUi(expected)||playbackGeneration!=generation)return;
        if(!geminiCaptureActive){geminiCapturedCues.clear();geminiCaptureActive=true;geminiCaptureStartMs=-1;geminiCaptureText="";
            captureGeminiEmbeddedCues(expected.getCurrentCues());
            say("Perekaman subtitle bawaan dimulai. Putar dari awal agar semua dialog tertangkap.");return;}
        geminiCaptureActive=false;closeGeminiEmbeddedCue(expected.getCurrentPosition());
        if(geminiCapturedCues.isEmpty()){say("Belum ada dialog tertangkap. Pastikan track subtitle bawaan aktif.");return;}
        try{
            Collections.sort(geminiCapturedCues,(a,b)->Long.compare(a.startMs,b.startMs));
            StringBuilder srt=new StringBuilder();int index=0;long previous=-1;
            for(EmbeddedGeminiCue cue:geminiCapturedCues){if(cue.startMs==previous)continue;previous=cue.startMs;if(index>0)srt.append("\n\n");
                long end=Math.max(cue.endMs,cue.startMs+250);
                srt.append(++index).append('\n').append(geminiSrtTime(cue.startMs)).append(" --> ").append(geminiSrtTime(end)).append('\n').append(cue.text);}
            java.io.File dir=new java.io.File(getCacheDir(),"external-subs");if(!dir.exists()&&!dir.mkdirs())throw new IOException("Folder cache subtitle tidak dapat dibuat");
            java.io.File captured=new java.io.File(dir,"embedded_"+System.currentTimeMillis()+".srt");
            try(java.io.FileOutputStream out=new java.io.FileOutputStream(captured)){out.write(srt.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));out.flush();out.getFD().sync();}
            activeSubtitleFile=captured;activeSubtitleLabel="Subtitle bawaan (hasil rekaman)";
            Intent intent=new Intent(this,GeminiSubtitleActivity.class).putExtra(GeminiSubtitleActivity.EXTRA_FILE,captured.getAbsolutePath()).putExtra(GeminiSubtitleActivity.EXTRA_LABEL,activeSubtitleLabel);
            startActivityForResult(intent,REQ_GEMINI_TRANSLATE);say("Rekaman "+index+" dialog siap diterjemahkan");
        }catch(Exception e){say("Gagal menyiapkan rekaman subtitle: "+e.getMessage());}
    }
    private static String geminiSrtTime(long millis) {
        long v=Math.max(0,millis);return String.format(Locale.ROOT,"%02d:%02d:%02d,%03d",v/3600000L,(v/60000L)%60L,(v/1000L)%60L,v%1000L);
    }

    private void startGeminiSubtitleTranslation(ExoPlayer expectedPlayer, int expectedGeneration) {
        if (!currentPlayerUi(expectedPlayer) || playbackGeneration != expectedGeneration) return;
        java.io.File source = activeSubtitleFile;
        if (source == null || !source.isFile()) { say("Pilih atau unduh subtitle terlebih dahulu"); return; }
        android.util.Log.i("StreamHubGeminiFlow", "stage=player_launch file=" + source.getName()
            + " bytes=" + source.length() + " generation=" + expectedGeneration);
        Intent intent = new Intent(this, GeminiSubtitleActivity.class)
            .putExtra(GeminiSubtitleActivity.EXTRA_FILE, source.getAbsolutePath())
            .putExtra(GeminiSubtitleActivity.EXTRA_LABEL, activeSubtitleLabel);
        try {
            startActivityForResult(intent, REQ_GEMINI_TRANSLATE);
            android.util.Log.i("StreamHubGeminiFlow", "stage=player_launch_ok");
        } catch (Exception e) {
            android.util.Log.e("StreamHubGeminiFlow", "stage=player_launch_failed", e);
            say("Tidak dapat membuka penerjemah Gemini");
        }
    }

    private void installGeminiTranslatedSubtitle(java.io.File translatedFile) {
        if (translatedFile == null || !translatedFile.isFile() || !playerUiActive()) return;
        try {
            String allowed = GeminiSubtitleActivity.getTranslatedDirectory(this).getCanonicalPath()
                + java.io.File.separator;
            if (!translatedFile.getCanonicalPath().startsWith(allowed)
                    || !translatedFile.getName().toLowerCase(Locale.ROOT).endsWith(".srt")) {
                say("Hasil terjemahan Gemini tidak valid");
                return;
            }
            subList.removeIf(sc -> "gemini-translated".equals(sc.id));
            subList.add(new MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(translatedFile))
                .setId("gemini-translated").setMimeType(MimeTypes.APPLICATION_SUBRIP)
                .setLanguage("ind").setLabel("Bahasa Indonesia · Gemini")
                .setSelectionFlags(C.SELECTION_FLAG_DEFAULT).build());
            mediaItem.setSubtitleConfigurations(subList);
            long position = player.getCurrentPosition();
            boolean playing = player.getPlayWhenReady();
            player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_TEXT).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).build());
            playbackGeneration++;
            xdramaDiag("media-set source=translated-subtitle generation=" + playbackGeneration);
            player.setMediaItem(mediaItem.build(), position);
            xdramaDiag("player-prepare source=translated-subtitle generation=" + playbackGeneration);
            player.prepare();
            player.setPlayWhenReady(playing);
            syncCues = null;
            App.main.removeCallbacks(syncCheck);
            say("Subtitle Bahasa Indonesia siap · subtitle asli tetap tersedia");
        } catch (Exception e) { say("Gagal memasang hasil terjemahan: " + e.getMessage()); }
    }

    @Override protected void onActivityResult(int req, int res, android.content.Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_ZIMUBABA) {
            int expectedGeneration = zimubabaGeneration;
            zimubabaGeneration = -1;
            if (res == RESULT_OK && data != null && playerUiActive()
                    && expectedGeneration >= 0 && playbackGeneration == expectedGeneration) {
                String path = data.getStringExtra("subtitle_file");
                if (path != null) {
                    java.io.File downloaded = new java.io.File(path);
                    java.io.File allowedDir = new java.io.File(getCacheDir(), "zimubaba-subs");
                    try {
                        String allowed = allowedDir.getCanonicalPath() + java.io.File.separator;
                        if (downloaded.isFile() && downloaded.getCanonicalPath().startsWith(allowed))
                            installLocalSubtitle(Uri.fromFile(downloaded));
                        else say("Subtitle Zimubaba tidak valid");
                    } catch (IOException e) { say("Subtitle Zimubaba tidak valid"); }
                }
            }
            return;
        }
        if (req == REQ_SUBTITLECAT) {
            int expectedGeneration = subtitleCatGeneration;
            subtitleCatGeneration = -1;
            if (res == RESULT_OK && data != null && playerUiActive()
                    && expectedGeneration >= 0 && playbackGeneration == expectedGeneration) {
                String path = data.getStringExtra("subtitle_file");
                if (path != null) {
                    java.io.File downloaded = new java.io.File(path);
                    java.io.File allowedDir = new java.io.File(getCacheDir(), "zimubaba-subs");
                    try {
                        String allowed = allowedDir.getCanonicalPath() + java.io.File.separator;
                        if (downloaded.isFile() && downloaded.getCanonicalPath().startsWith(allowed))
                            installLocalSubtitle(Uri.fromFile(downloaded));
                        else say("SubtitleCat: file hasil unduhan tidak valid");
                    } catch (IOException e) { say("SubtitleCat: file hasil unduhan tidak valid"); }
                }
            }
            return;
        }
        if (req == REQ_SUBTITLE) {
            if (res == RESULT_OK && data != null && data.getData() != null) installLocalSubtitle(data.getData());
            return;
        }
        if (req == REQ_GEMINI_TRANSLATE) {
            if (res == RESULT_OK && data != null) {
                String path = data.getStringExtra(GeminiSubtitleActivity.RESULT_FILE);
                if (path != null) installGeminiTranslatedSubtitle(new java.io.File(path));
                else say("File hasil terjemahan tidak ditemukan");
            }
            return;
        }
        if (req != REQ_CAST || !playerUiActive() || castRequest != remoteCastRequest
                || playbackGeneration != remotePlaybackGeneration) return;
        if (data != null && data.hasExtra("at")) {
            // Stopped casting (or the TV closed the video): carry on here from where the TV was
            casting = null;
            long at = data.getLongExtra("at", 0);
            if (at > 0) player.seekTo(at);
            player.play();
            say(App.t(R.string.cast_back));
        } else say(App.t(R.string.cast_playing_remote, casting));
        refreshChips();
    }

    private void beginSessionTeardown() {
        if (sessionEnding) return;
        // Persist the current item before invalidating its generation or releasing ExoPlayer.
        savePosition(true);
        Intent historyIntent = getIntent();
        History.endPlayback(historyIntent.getStringExtra("site"), historyRawTitle(), historyCatalogId(), historySessionToken);
        historySessionToken = 0;
        scrobble("stop");
        sessionEnding = true;
        playbackGeneration++;
        subtitleRequest++;
        subtitleRequestGeneration = -1;
        castRequest++;
        remoteCastRequest = -1;
        syncGeneration = -1;
        syncCues = null;
        App.main.removeCallbacks(tick);
        App.main.removeCallbacks(wallClockTick);
        App.main.removeCallbacks(debugTick);
        App.main.removeCallbacks(barLoop);
        App.main.removeCallbacks(backStep);
        App.main.removeCallbacks(commit);
        App.main.removeCallbacks(syncCheck);
        App.main.removeCallbacks(hideNotice);
        if (spinner != null) spinner.setVisibility(View.GONE);
        if (subtitle != null) subtitle.setVisibility(View.GONE);
        if (player != null) player.pause();
    }

    @Override public void finish() {
        beginSessionTeardown();
        super.finish();
    }

    @Override public void finishAndRemoveTask() {
        beginSessionTeardown();
        super.finishAndRemoveTask();
    }

    @Override protected void onDestroy() {
        beginSessionTeardown();
        castRequest++;
        remoteCastRequest = -1;
        syncGeneration = -1;
        try { unregisterReceiver(pipToggle); } catch (IllegalArgumentException ignored) { }
        if (current == this) current = null;
        scrobble("stop");
        if (getIntent().hasExtra("mime")) Iptv.saveHealth();
        App.main.removeCallbacks(tick);
        App.main.removeCallbacks(wallClockTick);
        App.main.removeCallbacks(debugTick);
        App.main.removeCallbacks(barLoop);
        App.main.removeCallbacks(backStep);
        App.main.removeCallbacks(commit);
        App.main.removeCallbacks(syncCheck);
        App.main.removeCallbacks(hideNotice);
        if (booster != null) { booster.release(); booster = null; }
        if (voices != null) { voices.release(); voices = null; }
        if (player != null) {
            xdramaDiag("player-release generation=" + playbackGeneration);
            player.release();
            player = null;
        }
        if (previousProxy != null) ProxySelector.setDefault(previousProxy);
        super.onDestroy();
    }
}
