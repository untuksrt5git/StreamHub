package me.champdev.weblock;

import android.graphics.Bitmap;

import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import org.json.JSONObject;

/** One movie or series: poster, details, episodes by season, and Watch on the site you picked (its search box is filled in for you). */
public class TitleActivity extends Home {
    final Catalog.Title t = new Catalog.Title();
    static final int PAGE = 100;   // episode rows added at a time as the page is scrolled
    int season = 1, shownEps = PAGE;
    boolean refocus = true;   // TV: land on Watch when the screen first appears, not after every season click
    boolean nuvioBusy;
    boolean nuvioOnly;
    LinearLayout nuvioResults;
    TextView nuvioStatus;
    TextView nuvioContinue;
    final List<JSONObject> nuvioFound = new ArrayList<>();
    int nuvioNextOffset, nuvioTotalProviders, nuvioSearchSeason, nuvioSearchEpisode;
    String nuvioSearchId;
    boolean resumeNuvioAfterBuild;

    private String nuvioStateKey() {
        String id = nuvioSearchId;
        if (id == null || id.isEmpty()) id = !t.tmdb.isEmpty() && !t.tmdb.equals("null") ? t.tmdb : t.id;
        return "title_" + (id == null ? "unknown" : id.replaceAll("[^A-Za-z0-9_.-]", "_"));
    }

    private void persistNuvioState(boolean pending) {
        try {
            org.json.JSONArray items = new org.json.JSONArray();
            for (JSONObject item : nuvioFound) items.put(item);
            getSharedPreferences("nuvio_search_state", MODE_PRIVATE).edit()
                .putString(nuvioStateKey() + "_results", items.toString())
                .putString(nuvioStateKey() + "_id", nuvioSearchId == null ? "" : nuvioSearchId)
                .putInt(nuvioStateKey() + "_season", nuvioSearchSeason)
                .putInt(nuvioStateKey() + "_episode", nuvioSearchEpisode)
                .putInt(nuvioStateKey() + "_offset", nuvioNextOffset)
                .putInt(nuvioStateKey() + "_total", nuvioTotalProviders)
                .putBoolean(nuvioStateKey() + "_pending", pending).apply();
        } catch (Exception ignored) {}
    }

    private void restoreNuvioState() {
        try {
            String id = t.id != null && t.id.startsWith("tt") ? t.id : (!t.tmdb.isEmpty() && !t.tmdb.equals("null") ? t.tmdb : t.id);
            if (id == null || id.isEmpty()) return;
            String key = "title_" + id.replaceAll("[^A-Za-z0-9_.-]", "_");
            android.content.SharedPreferences prefs = getSharedPreferences("nuvio_search_state", MODE_PRIVATE);
            String savedId = prefs.getString(key + "_id", "");
            if (!id.equals(savedId)) return;
            nuvioSearchId = savedId;
            nuvioSearchSeason = prefs.getInt(key + "_season", 0);
            nuvioSearchEpisode = prefs.getInt(key + "_episode", 0);
            nuvioNextOffset = prefs.getInt(key + "_offset", 0);
            nuvioTotalProviders = prefs.getInt(key + "_total", 0);
            org.json.JSONArray items = new org.json.JSONArray(prefs.getString(key + "_results", "[]"));
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.optJSONObject(i);
                if (item != null) nuvioFound.add(item);
            }
            resumeNuvioAfterBuild = prefs.getBoolean(key + "_pending", false);
        } catch (Exception ignored) {}
    }

    @Override boolean tabs() { return false; }

    @Override protected void onCreate(Bundle state) {
        nuvioOnly = getIntent().getBooleanExtra("nuvio_only", false);
        t.id = getIntent().getStringExtra("id");
        t.type = getIntent().getStringExtra("type");
        t.name = getIntent().getStringExtra("name");
        t.year = String.valueOf(getIntent().getStringExtra("year"));
        t.poster = String.valueOf(getIntent().getStringExtra("poster"));
        t.anime = getIntent().getBooleanExtra("anime", false);
        if (getIntent().getStringExtra("tmdb") != null) t.tmdb = getIntent().getStringExtra("tmdb");
        if (t.name == null) t.name = "";
        super.onCreate(state);
        App.io.execute(() -> {
            Catalog.fill(t);
            // An animated title from the movie / TV catalog (or search, My list) that the anime databases know: show anime sites
            runOnUiThread(() -> {
                restoreNuvioState(); // Catalog.fill may resolve the canonical TMDB ID used by Nuvio.
                if (t.series() && Catalog.seasons(t) > 0 && season > Catalog.seasons(t)) season = 1;
                refocus = true;
                build();
                if (resumeNuvioAfterBuild) {
                    resumeNuvioAfterBuild = false;
                    nuvioStatus.setText("Memulihkan pencarian Nuvio dari progres terakhir…");
                    runNuvioBatch(nuvioNextOffset);
                }
            });
        });
    }

    @Override protected void onResume() {
        refocus = focusKey == null && focusPath == null;   // back from a site: the focus returns to the card it left (Home.restoreFocus), not to Watch
        super.onResume();
    }

    @Override void build() {
        // Home.onResume() rebuilds the whole screen. Keep the active Nuvio WebView host attached
        // while a scraper batch is running; detaching it here interrupts the JS runtime on app switch.
        if (nuvioBusy && nuvioResults != null) return;
        col.removeAllViews();
        firstCard = null;
        nextPage = null;

        LinearLayout hero = new LinearLayout(this);
        int w = App.tv ? 190 : 112;
        FrameLayout poster = new FrameLayout(this);
        poster.setBackground(rounded(colorFor(t.name), dp(12)));
        poster.setClipToOutline(true);
        TextView letter = text(t.name.isEmpty() ? "?" : t.name.substring(0, 1).toUpperCase(), 40, 0x55FFFFFF, true);
        letter.setGravity(Gravity.CENTER);
        poster.addView(letter, new FrameLayout.LayoutParams(-1, -1));
        ImageView img = new ImageView(this);
        img.setScaleType(ImageView.ScaleType.CENTER_CROP);
        poster.addView(img, new FrameLayout.LayoutParams(-1, -1));
        if (!t.poster.isEmpty() && !t.poster.equals("null")) {
            Bitmap seen = anySize(t.poster);   // the list's card had it: shown at once, the sharper size follows
            if (seen != null) show(img, seen, letter);
            loadImage(img, t.poster, letter);
        }
        hero.addView(poster, new LinearLayout.LayoutParams(dp(w), dp(w * 3 / 2)));

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setPadding(u(24, 14), 0, 0, 0);
        TextView name = text(t.name, sp(30, 21), TEXT, true);
        name.setMaxLines(3);
        name.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(name);
        List<String> meta = new ArrayList<>();
        if (!t.year.isEmpty() && !t.year.equals("null")) meta.add(t.year);
        if (!t.runtime.isEmpty()) meta.add(t.runtime);
        if (!t.rating.isEmpty()) meta.add("★ " + t.rating);
        TextView line = text(String.join("  ·  ", meta), sp(15, 13), MUTED, false);
        line.setPadding(0, dp(6), 0, 0);
        info.addView(line);
        if (!t.genres.isEmpty()) {
            TextView genres = text(t.genres, sp(14, 12), MUTED, false);
            genres.setPadding(0, dp(3), 0, 0);
            info.addView(genres);
        }
        if (App.tv) {
            TextView overview = text(t.overview, 15, TEXT, false);
            overview.setPadding(0, dp(12), 0, 0);
            overview.setMaxLines(6);
            overview.setEllipsize(TextUtils.TruncateAt.END);
            info.addView(overview);
        }
        hero.addView(info, new LinearLayout.LayoutParams(0, -2, 1));
        // The title's wide picture runs edge to edge behind the top of the page and fades into it
        FrameLayout top = new FrameLayout(this);
        String art = Catalog.backdrop(t);
        int lead = col.getPaddingTop() + (art.isEmpty() ? 0 : u(10, 10));   // room above the poster
        int tall = lead + dp(w * 3 / 2) + u(8, 6);   // the picture is as tall as the poster and its margins, no more
        if (!art.isEmpty()) {
            ImageView back = new ImageView(this);
            back.setScaleType(ImageView.ScaleType.CENTER_CROP);
            top.addView(back, new FrameLayout.LayoutParams(-1, tall));
            loadImage(back, art, null, 1280);
            int clear = BG & 0xFFFFFF;
            View fade = new View(this);
            fade.setBackground(new android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{clear | 0x80000000, clear | 0xB3000000, BG}));
            top.addView(fade, new FrameLayout.LayoutParams(-1, tall));
        }
        hero.setPadding(side, lead, side, 0);
        top.addView(hero);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-1, -2);
        tl.setMargins(-side, -col.getPaddingTop(), -side, 0);
        col.addView(top, tl);

        if (!App.tv && !t.overview.isEmpty()) {
            TextView overview = text(t.overview, 13, TEXT, false);
            overview.setPadding(0, dp(6), 0, dp(2));
            col.addView(overview);
        }
        // Who made it and who is in it, where it is from, awards, and for a series whether it still runs and how much there is
        List<String[]> facts = new ArrayList<>();
        if (!t.cast.isEmpty()) facts.add(new String[]{App.t(R.string.title_cast), t.cast});
        if (!t.director.isEmpty()) facts.add(new String[]{App.t(R.string.title_director), t.director});
        else if (!t.writer.isEmpty()) facts.add(new String[]{App.t(R.string.title_writer), t.writer});
        if (t.series() && !t.episodes.isEmpty()) {
            int n = Catalog.seasons(t);
            String size = App.t(n == 1 ? R.string.title_size_one : R.string.title_size, n, t.episodes.size());
            facts.add(new String[]{App.t(R.string.title_show), t.status.isEmpty() ? size : size + "  ·  " + t.status});
        }
        if (!t.country.isEmpty()) facts.add(new String[]{App.t(R.string.title_country), t.country});
        if (!t.awards.isEmpty()) facts.add(new String[]{App.t(R.string.title_awards), t.awards});
        if (!facts.isEmpty()) {
            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(0, u(12, 8), 0, 0);
            for (String[] f : facts) {
                android.text.SpannableStringBuilder fact = new android.text.SpannableStringBuilder(f[0] + "   ");
                fact.setSpan(new android.text.style.ForegroundColorSpan(MUTED), 0, f[0].length(), 0);
                fact.append(f[1]);
                TextView v = text("", sp(14, 12), TEXT, false);
                v.setText(fact);
                v.setMaxLines(2);
                v.setEllipsize(TextUtils.TruncateAt.END);
                v.setPadding(0, dp(2), 0, dp(2));
                box.addView(v);
            }
            info.addView(box);   // beside the poster, not a block of its own under it
        }

        LinearLayout buttons = new LinearLayout(this);
        buttons.setPadding(0, u(4, 2), 0, 0);
        Sites.Site site = chosen();
        pickedUrl = site == null ? null : site.url;   // worked out once: the site cards below only compare with it
        TextView watch = chip(v -> watch(null));
        watch.setText(bare(site == null ? App.t(R.string.title_no_site) : App.t(R.string.title_watch_on, site.name)));
        watch.setTextColor(0xFFFFFFFF);
        icon(watch, R.drawable.ic_pb_play);
        watch.setBackground(rounded(ACCENT, dp(22)));
        focusable(watch, dp(22));
        TextView list = chip(null);
        boolean mine = Catalog.isMine(t.id);
        list.setText(bare(App.t(mine ? R.string.title_in_list : R.string.title_add_list)));
        icon(list, mine ? R.drawable.ic_p_check : R.drawable.ic_add);
        list.setOnClickListener(v -> { toast(App.t(Catalog.toggleMine(t) ? R.string.title_added : R.string.title_removed)); rebuild(); });
        if (!nuvioOnly) buttons.addView(watch);
        buttons.addView(list);
        if (t.trailer.matches("[\\w-]{6,20}")) {   // the YouTube app when there is one, else YouTube's page in the app
            TextView trailer = chip(v -> {
                String link = "https://www.youtube.com/watch?v=" + t.trailer;
                try {
                    startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(link)));
                } catch (android.content.ActivityNotFoundException e) {
                    startActivity(WebActivity.open(this, "YouTube", "https://www.youtube.com", link));
                }
            });
            trailer.setText(App.t(R.string.title_trailer));
            icon(trailer, R.drawable.ic_movie);
            buttons.addView(trailer);
        }
        android.widget.HorizontalScrollView scroller = new android.widget.HorizontalScrollView(this);
        scroller.setHorizontalScrollBarEnabled(false);
        scroller.setClipToPadding(false);
        scroller.setClipChildren(false);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
        slp.setMargins(-slack, 0, -slack, 0);
        scroller.setLayoutParams(slp);
        scroller.setPadding(slack, 0, slack, 0);
        buttons.setClipChildren(false);
        scroller.addView(buttons);
        col.addView(scroller);
        if (firstCard == null) firstCard = watch;

        // Nuvio is an additional source engine; it does not replace the existing website sources.
        col.addView(heading("Nuvio · Scraper video"));
        TextView nuvioSearch = chip(v -> searchNuvio());
        int ns = season, ne = 0;
        if (t.series()) {
            for (Catalog.Episode ep : t.episodes) if (ep.season == season) { ne = ep.number; break; }
        }
        nuvioSearch.setText(t.series() ? "Cari sumber Nuvio · S" + ns + "E" + (ne == 0 ? 1 : ne) : "Cari sumber Nuvio");
        icon(nuvioSearch, R.drawable.ic_pb_play);
        nuvioSearch.setBackground(rounded(0xFF18553B, dp(18)));
        focusable(nuvioSearch, dp(18));
        col.addView(nuvioSearch);
        TextView manualNuvioSearch = chip(v -> searchNuvioByTitle());
        manualNuvioSearch.setText("⌕  Cari judul manual · tanpa poster");
        manualNuvioSearch.setBackground(rounded(CARD, dp(18)));
        focusable(manualNuvioSearch, dp(18));
        col.addView(manualNuvioSearch);
        nuvioStatus = text("Jalankan scraper Nuvio aktif untuk mencari link langsung.", 12, MUTED, false);
        col.addView(nuvioStatus);
        nuvioResults = new LinearLayout(this);
        nuvioResults.setOrientation(LinearLayout.VERTICAL);
        col.addView(nuvioResults);
        renderNuvioResults();

        if (!nuvioOnly) {
            // The sites that carry this kind of title: tap one and its own search box is filled in with the title
            List<Sites.Site> sites = options();
            if (sites.isEmpty()) sourcesNote(Sources.SITES);
            if (!sites.isEmpty()) {
                // one row that scrolls sideways, so the episodes below are a short move away
                // Just "Watch on": the old line also spelled out "tap a site to open <title>", which ran long and wrapped
                col.addView(heading(App.t(R.string.title_watch_heading, "").split("\u00B7")[0].trim()));
                if (t.series()) {   // a series keeps the sites to one sideways row: its episodes come right after
                    LinearLayout row = row();
                    for (Sites.Site s : sites) row.addView(siteCard(s, true));
                } else {
                    // A movie: nothing follows the sites, so they are a grid (5 across on a TV, 2 on a phone)
                    Grid grid = new Grid(col);
                    for (Sites.Site s : sites) grid.add(s);
                    cardW = App.tv ? 220 : 156;
                }
            }
        }
        if (t.series() && !t.episodes.isEmpty()) episodes();
        if (App.tv && refocus && !watch.requestFocus()) col.post(watch::requestFocus);
        refocus = false;
    }

    /**
     * Text-only title lookup for Nuvio. A poster is presentation data, never a prerequisite
     * for resolving a title ID and asking the enabled providers for streams.
     */
    private void searchNuvioByTitle() {
        android.widget.EditText query = new android.widget.EditText(this);
        query.setSingleLine(true);
        query.setTextColor(TEXT);
        query.setHintTextColor(MUTED);
        query.setHint("Masukkan judul film atau serial");
        query.setPadding(dp(14), dp(12), dp(14), dp(12));
        new android.app.AlertDialog.Builder(this)
            .setTitle("Cari judul untuk Nuvio")
            .setMessage("Pencarian berdasarkan teks. Poster tidak diperlukan.")
            .setView(query)
            .setNegativeButton("Batal", null)
            .setPositiveButton("Cari", (dialog, which) -> {
                String q = query.getText().toString().trim();
                if (q.length() < 2) { toast("Masukkan minimal 2 karakter atau ID TMDB."); return; }
                java.util.regex.Matcher tmdbUrl = java.util.regex.Pattern.compile("(?:themoviedb\\.org/movie/|tmdb:)?(\\d{3,})(?:-[^/?#]*)?", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(q);
                if (tmdbUrl.find() && (q.contains("themoviedb.org") || q.startsWith("tmdb:") || q.matches("\\d{3,}"))) {
                    String tmdbId = tmdbUrl.group(1);
                    toast("Mengambil metadata TMDB " + tmdbId + "…");
                    App.io.execute(() -> {
                        Catalog.Title direct = Catalog.tmdbById(tmdbId, "movie");
                        runOnUiThread(() -> {
                            if (isFinishing()) return;
                            if (direct == null) {
                                toast("ID TMDB dikenali, tetapi metadata publik belum berhasil diambil. Coba judul manual.");
                                return;
                            }
                            openTitle(direct);
                        });
                    });
                    return;
                }
                toast("Mencari judul: " + q);
                App.io.execute(() -> {
                    String encoded = "search=" + android.net.Uri.encode(q);
                    List<Catalog.Title> found = new ArrayList<>();
                    List<Catalog.Title> movies = Catalog.list("movie", encoded);
                    List<Catalog.Title> shows = Catalog.list("series", encoded);
                    if (movies != null) found.addAll(movies.subList(0, Math.min(25, movies.size())));
                    if (shows != null) found.addAll(shows.subList(0, Math.min(25, shows.size())));
                    String[] words = SearchActivity.plain(q).split("\\s+");
                    found.sort((a, b) -> {
                        boolean am = SearchActivity.matches(a.name, words), bm = SearchActivity.matches(b.name, words);
                        if (am != bm) return am ? -1 : 1;
                        return b.year.compareTo(a.year);
                    });
                    runOnUiThread(() -> {
                        if (isFinishing()) return;
                        SearchActivity.remember(q);
                        String[] labels = new String[found.size() + 1];
                        labels[0] = "Cari langsung dari judul saja (tanpa poster/ID katalog)";
                        for (int i = 0; i < found.size(); i++) {
                            Catalog.Title item = found.get(i);
                            labels[i + 1] = item.name + (item.year.isEmpty() ? "" : " (" + item.year + ")")
                                + (item.series() ? " · Serial" : " · Film")
                                + (item.poster == null || item.poster.isEmpty() ? " · tanpa poster" : "");
                        }
                        new android.app.AlertDialog.Builder(this)
                            .setTitle(found.isEmpty() ? "Pencarian judul langsung" : "Pilih sumber pencarian · " + found.size() + " metadata")
                            .setItems(labels, (pick, index) -> {
                                if (index == 0) chooseTitleOnlyType(q);
                                else openTitle(found.get(index - 1));
                            })
                            .setNegativeButton("Tutup", null)
                            .show();
                    });
                });
            }).show();
        query.requestFocus();
        if (!App.tv) {
            query.post(() -> {
                android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
                if (imm != null) imm.showSoftInput(query, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
            });
        }
    }

    private void chooseTitleOnlyType(String query) {
        String[] types = {"Film", "Serial TV"};
        new android.app.AlertDialog.Builder(this)
            .setTitle("Cari langsung: " + query)
            .setMessage("StreamHub akan mencari ID TMDB dari judul untuk provider yang memerlukannya. Poster dan ID IMDb tidak diperlukan.")
            .setItems(types, (dialog, which) -> {
                String type = which == 1 ? "series" : "movie";
                startActivity(new android.content.Intent(this, TitleActivity.class)
                    .putExtra("id", "")
                    .putExtra("tmdb", "")
                    .putExtra("type", type)
                    .putExtra("name", query)
                    .putExtra("year", "")
                    .putExtra("poster", "")
                    .putExtra("nuvio_only", true));
            })
            .setNegativeButton("Batal", null)
            .show();
    }

    void searchNuvio() {
        int first = 0;
        if (t.series()) for (Catalog.Episode ep : t.episodes) if (ep.season == season) { first = ep.number; break; }
        searchNuvio(t.series() ? season : 0, first == 0 && t.series() ? 1 : first);
    }

    void searchNuvio(int requestedSeason, int requestedEpisode) {
        if (nuvioBusy) return;
        if (nuvioResults == null || nuvioStatus == null) return;
        String id = t.id != null && t.id.startsWith("tt") ? t.id : (!t.tmdb.isEmpty() && !t.tmdb.equals("null") ? t.tmdb : t.id);
        if (id == null) id = "";
        id = id.trim();
        // A title-only request is valid: providers that need numeric TMDB IDs resolve
        // them from title/year inside NuvioRuntime; title-capable providers get the text.
        String searchKey = id.isEmpty()
                ? "title:" + SearchActivity.plain(t.name).replaceAll("\\s+", "-")
                : id;
        int useSeason = t.series() ? requestedSeason : 0;
        int useEpisode = t.series() ? requestedEpisode : 0;
        if (t.series() && useEpisode <= 0) {
            for (Catalog.Episode ep : t.episodes) if (ep.season == useSeason) { useEpisode = ep.number; break; }
            if (useEpisode == 0) useEpisode = 1;
        }
        final int seasonArg = useSeason, episodeArg = useEpisode;
        boolean sameSearch = searchKey.equals(nuvioSearchId)
                && seasonArg == nuvioSearchSeason && episodeArg == nuvioSearchEpisode;
        if (sameSearch && !nuvioFound.isEmpty()) {
            if (nuvioNextOffset < nuvioTotalProviders) runNuvioBatch(nuvioNextOffset);
            else toast("Semua scraper untuk judul/episode ini sudah diperiksa. Hasil lama tetap tersedia.");
            return;
        }
        nuvioFound.clear();
        nuvioNextOffset = 0;
        nuvioTotalProviders = 0;
        nuvioSearchId = searchKey;
        nuvioSearchSeason = seasonArg;
        nuvioSearchEpisode = episodeArg;
        nuvioNextOffset = 0;
        nuvioTotalProviders = 0;
        persistNuvioState(true);
        renderNuvioResults();
        runNuvioBatch(0);
    }

    private void runNuvioBatch(int offset) {
        if (nuvioBusy || nuvioResults == null || nuvioStatus == null) return;
        nuvioBusy = true;
        nuvioStatus.setText("Menjalankan semua scraper aktif…");
        nuvioStatus.setTextColor(ACCENT);
        if (nuvioContinue != null) { nuvioResults.removeView(nuvioContinue); nuvioContinue = null; }
        String providerId = nuvioSearchId != null && nuvioSearchId.startsWith("title:") ? "" : nuvioSearchId;
        NuvioRuntime.search(this, col, providerId, t.tmdb, t.series() ? "tv" : "movie",
                t.name, t.year, nuvioSearchSeason, nuvioSearchEpisode, offset, new NuvioRuntime.Callback() {
            private void merge(List<JSONObject> items) {
                for (JSONObject item : items) {
                    String url = item.optString("url", "").trim();
                    boolean duplicate = false;
                    for (JSONObject old : nuvioFound) if (url.equals(old.optString("url", ""))) { duplicate = true; break; }
                    if (!duplicate) nuvioFound.add(item);
                }
            }
            @Override public void onProgress(List<JSONObject> items, String provider, int completed, int total) {
                if (isFinishing() || nuvioResults == null || nuvioStatus == null) return;
                merge(items);
                nuvioStatus.setText("Link muncul langsung · " + nuvioFound.size() + " ditemukan · " + provider + " selesai (" + completed + "/" + total + ")");
                nuvioStatus.setTextColor(nuvioFound.isEmpty() ? MUTED : ACCENT);
                persistNuvioState(true);
                renderNuvioResults();
            }
            @Override public void onCheckpoint(List<JSONObject> items, String provider, int nextOffset, int totalProviders) {
                merge(items);
                nuvioNextOffset = nextOffset;
                nuvioTotalProviders = totalProviders;
                persistNuvioState(true);
            }
            @Override public void onComplete(List<JSONObject> items, String summary, int nextOffset, int totalProviders) {
                nuvioBusy = false;
                if (isFinishing() || nuvioResults == null || nuvioStatus == null) return;
                merge(items);
                nuvioNextOffset = nextOffset;
                nuvioTotalProviders = totalProviders;
                persistNuvioState(false);
                nuvioStatus.setText(summary);
                nuvioStatus.setTextColor(nuvioFound.isEmpty() ? MUTED : ACCENT);
                renderNuvioResults();
                if (nuvioFound.isEmpty() && nextOffset >= totalProviders) {
                    nuvioResults.addView(text("Tidak ada provider aktif yang menghasilkan link langsung untuk judul ini. Periksa dukungan provider atau coba sumber lain.", 12, MUTED, false));
                }
            }
        });
    }

    /** Rebuilds visible rows from the in-memory result cache, including after returning from PlayerActivity. */
    private void renderNuvioResults() {
        if (nuvioResults == null) return;
        nuvioResults.removeAllViews();
        for (JSONObject item : nuvioFound) {
            String name = item.optString("name", "Nuvio");
            String title = item.optString("title", name);
            String quality = item.optString("quality", "");
            String provider = item.optString("_nuvioProvider", name);
            String url = item.optString("url", "").trim();
            String label = provider + " · " + title + (quality.isEmpty() ? "" : " · " + quality);
            TextView row = text("▶  " + label, 13, TEXT, true);
            row.setBackground(rounded(CARD, dp(12)));
            row.setFocusable(true);
            row.setPadding(dp(14), dp(13), dp(14), dp(13));
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2);
            rp.bottomMargin = dp(6);
            row.setLayoutParams(rp);
            row.setOnClickListener(v -> {
                try {
                    Map<String,String> headers = new HashMap<>();
                    JSONObject hints = item.optJSONObject("behaviorHints");
                    JSONObject proxyHeaders = hints == null ? null : hints.optJSONObject("proxyHeaders");
                    JSONObject requestHeaders = proxyHeaders == null ? null : proxyHeaders.optJSONObject("request");
                    copyHeaders(headers, item.optJSONObject("headers"));
                    copyHeaders(headers, requestHeaders);
                    String mime = nuvioMime(item, url);
                    String resolverProvider = provider.toLowerCase(java.util.Locale.ROOT);
                    String resolverUrl = url.toLowerCase(java.util.Locale.ROOT);
                    if (resolverProvider.contains("lulu") || resolverUrl.contains("lulustream")) {
                        startActivity(NuvioResolverActivity.open(this, url, mime, headers, t.name + " · " + title));
                    } else {
                        // Keep the remaining Nuvio HTTP sources with their own MIME type and
                        // Stremio behaviorHints request headers. PlayerActivity can try the next
                        // source automatically if this CDN answers with HTTP 403/404/5xx.
                        org.json.JSONArray fallbacks = new org.json.JSONArray();
                        // Keep distinct URLs even when they share a hostname. HubCloud may expose
                        // different terminal/server links on one host; excluding the whole host here
                        // discarded viable MoviesDrive alternatives before playback could test them.
                        // HTTP 429 handling in PlayerActivity still skips the rate-limited host.
                        java.util.HashSet<String> seen = new java.util.HashSet<>();
                        seen.add(url);
                        for (JSONObject candidate : nuvioFound) {
                            String candidateUrl = candidate.optString("url", "").trim();
                            if (candidateUrl.isEmpty() || seen.contains(candidateUrl)) continue;
                            android.net.Uri candidateUri = android.net.Uri.parse(candidateUrl);
                            String scheme = candidateUri.getScheme();
                            String candidateHost = candidateUri.getHost();
                            if (candidateHost == null || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))) continue;
                            seen.add(candidateUrl);
                            Map<String,String> candidateHeaders = new HashMap<>();
                            JSONObject candidateHints = candidate.optJSONObject("behaviorHints");
                            JSONObject candidateProxy = candidateHints == null ? null : candidateHints.optJSONObject("proxyHeaders");
                            copyHeaders(candidateHeaders, candidate.optJSONObject("headers"));
                            copyHeaders(candidateHeaders, candidateProxy == null ? null : candidateProxy.optJSONObject("request"));
                            JSONObject alternative = new JSONObject();
                            alternative.put("url", candidateUrl);
                            alternative.put("mime", nuvioMime(candidate, candidateUrl));
                            alternative.put("headers", new JSONObject(candidateHeaders));
                            alternative.put("title", candidate.optString("title", candidate.optString("name", "Nuvio")));
                            alternative.put("provider", candidate.optString("_nuvioProvider", candidate.optString("name", "Nuvio")));
                            fallbacks.put(alternative);
                        }
                        android.content.Intent play = PlayerActivity.open(this, url, mime, headers, new ArrayList<String>(), t.name + " · " + title)
                            .putExtra("addon_stream", true).putExtra("nuvio_stream", true).putExtra("nuvio_provider", provider);
                        if (fallbacks.length() > 0) play.putExtra("nuvio_fallbacks", fallbacks.toString());
                        startActivity(play);
                    }
                } catch (Exception e) { toast("Link Nuvio tidak dapat dibuka: " + e.getMessage()); }
            });
            nuvioResults.addView(row);
        }
        if (nuvioFound.isEmpty() && !nuvioBusy) {
            nuvioResults.addView(text("Belum ada link langsung yang dapat diputar.", 12, MUTED, false));
        }
        if (nuvioNextOffset < nuvioTotalProviders) {
            TextView more = text("↓  LANJUTKAN " + (nuvioTotalProviders - nuvioNextOffset) + " SCRAPER BERIKUTNYA", 13, TEXT, true);
            more.setGravity(Gravity.CENTER);
            more.setBackground(rounded(0xFF18553B, dp(12)));
            more.setFocusable(true);
            more.setPadding(dp(14), dp(14), dp(14), dp(14));
            LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(-1, -2);
            mp.topMargin = dp(8);
            nuvioResults.addView(more, mp);
            nuvioContinue = more;
            more.setOnClickListener(v -> runNuvioBatch(nuvioNextOffset));
        }
    }

    private void copyHeaders(Map<String,String> target, JSONObject source) {
        if (source == null) return;
        java.util.Iterator<String> keys = source.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            target.put(key, source.optString(key, ""));
        }
    }

    private String nuvioMime(JSONObject item, String url) {
        String declared = item.optString("mimeType", "").trim().toLowerCase(java.util.Locale.ROOT);
        if (declared.isEmpty()) declared = item.optString("type", "").trim().toLowerCase(java.util.Locale.ROOT);
        if (declared.contains("/")) return declared;
        if (declared.equals("hls") || declared.equals("m3u8")) return androidx.media3.common.MimeTypes.APPLICATION_M3U8;
        if (declared.equals("dash") || declared.equals("mpd")) return androidx.media3.common.MimeTypes.APPLICATION_MPD;
        if (declared.equals("mp4")) return androidx.media3.common.MimeTypes.VIDEO_MP4;
        if (declared.equals("webm") || declared.equals("mkv")) return androidx.media3.common.MimeTypes.VIDEO_WEBM;

        // Some Nuvio/Stremio-compatible providers expose the stream format in query
        // parameters (e.g. ?ext=m3u8) rather than in the URL path. ExoPlayer then
        // otherwise treats the protected HLS manifest as a progressive file.
        String lower = String.valueOf(url).toLowerCase(java.util.Locale.ROOT);
        String hints = (item.optString("title", "") + " " + item.optString("name", "") + " "
                + item.optString("quality", "") + " " + item.optString("description", "")).toLowerCase(java.util.Locale.ROOT);
        if (lower.matches("(?s).*([?&](ext|format|type)=m3u8([&#].*)?|\\\\.m3u8([?#].*)?).*")
                || hints.matches("(?s).*\\\\b(hls|m3u8)\\\\b.*"))
            return androidx.media3.common.MimeTypes.APPLICATION_M3U8;
        if (lower.matches("(?s).*([?&](ext|format|type)=mpd([&#].*)?|\\\\.mpd([?#].*)?).*")
                || hints.matches("(?s).*\\\\b(dash|mpd)\\\\b.*"))
            return androidx.media3.common.MimeTypes.APPLICATION_MPD;
        if (lower.contains(".mp4") || hints.matches("(?s).*\\\\bmp4\\\\b.*")) return androidx.media3.common.MimeTypes.VIDEO_MP4;
        if (lower.contains(".webm") || lower.contains(".mkv") || hints.matches("(?s).*\\\\b(webm|mkv)\\\\b.*")) return androidx.media3.common.MimeTypes.VIDEO_WEBM;
        return "";
    }

    void episodes() {
        col.addView(heading(App.t(R.string.title_episodes)));
        LinearLayout seasons = new LinearLayout(this);
        seasons.setClipChildren(false);
        for (int s = 1; s <= Catalog.seasons(t); s++) {
            final int n = s;
            TextView c = chip(v -> { season = n; shownEps = PAGE; rebuild(); });
            c.setText(App.t(R.string.title_season, s));
            c.setTextColor(s == season ? 0xFFFFFFFF : TEXT);
            c.setBackground(rounded(s == season ? ACCENT : CARD, dp(22)));
            focusable(c, dp(22));
            seasons.addView(c);
        }
        android.widget.HorizontalScrollView sc = new android.widget.HorizontalScrollView(this);
        sc.setHorizontalScrollBarEnabled(false);
        sc.setClipToPadding(false);
        sc.setClipChildren(false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(-slack, 0, -slack, 0);
        sc.setLayoutParams(lp);
        sc.setPadding(slack, 0, slack, dp(6));
        sc.addView(seasons);
        col.addView(sc);

        // A page of episodes at a time: a daily soap has 2000 in one season, and a row (with its picture) for each ran the device out of memory.
        // The next page is added below as the page is scrolled to its end (no button: it took the remote's focus away when it went).
        addEpisodes(0, shownEps);
        moreEpisodes();
    }

    /** Adds the rows for episodes [from, to) of the open season. */
    void addEpisodes(int from, int to) {
        int n = 0;
        for (Catalog.Episode e : t.episodes) {
            if (e.season != season) continue;
            if (n >= to) break;
            if (n++ < from) continue;
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(u(12, 8), u(10, 7), u(14, 10), u(10, 7));
            ImageView thumb = new ImageView(this);
            thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
            thumb.setBackground(rounded(colorFor(e.title), dp(8)));
            thumb.setClipToOutline(true);
            if (!e.thumb.isEmpty()) loadImage(thumb, e.thumb, null, dp(App.tv ? 160 : 100));
            row.addView(thumb, new LinearLayout.LayoutParams(dp(App.tv ? 160 : 100), dp(App.tv ? 90 : 56)));
            LinearLayout text = new LinearLayout(this);
            text.setOrientation(LinearLayout.VERTICAL);
            text.setPadding(u(16, 10), 0, 0, 0);
            TextView title = text(e.number + "  " + (e.title.isEmpty() ? App.t(R.string.title_episode, e.number) : e.title), sp(16, 14), TEXT, true);
            title.setSingleLine();
            title.setEllipsize(TextUtils.TruncateAt.END);
            text.addView(title);
            if (!e.overview.isEmpty()) {
                TextView o = text(e.overview, sp(13, 12), MUTED, false);
                o.setMaxLines(2);
                o.setEllipsize(TextUtils.TruncateAt.END);
                o.setPadding(0, dp(2), 0, 0);
                text.addView(o);
            }
            row.addView(text, new LinearLayout.LayoutParams(0, -2, 1));
            TextView nuvioEpisode = chip(v -> searchNuvio(e.season, e.number));
            nuvioEpisode.setText("Nuvio");
            nuvioEpisode.setTextSize(sp(12, 11));
            nuvioEpisode.setBackground(rounded(0xFF18553B, dp(14)));
            row.addView(nuvioEpisode);
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2);
            rp.bottomMargin = dp(8);
            row.setLayoutParams(rp);
            row.setBackground(rounded(CARD, dp(14)));
            focusable(row, dp(14));
            row.setOnClickListener(v -> watch(e));
            col.addView(row);
        }
    }

    /** If the open season has more episodes than are shown, the next page is added when the page is scrolled near its end. */
    void moreEpisodes() {
        int inSeason = 0;
        for (Catalog.Episode e : t.episodes) if (e.season == season) inSeason++;
        if (inSeason <= shownEps) return;
        int openSeason = season;
        nextPage = () -> {
            if (season != openSeason) return;
            int from = shownEps;
            shownEps += PAGE;
            addEpisodes(from, shownEps);
            moreEpisodes();
        };
        page.postDelayed(this::nearEnd, 300);
    }

    /**
     * The sites for this kind of title: your favorites first (all of them, anime too: you added them), then the sources' sites.
     * Anime gets only dedicated anime sites from the sources, and the TV ones only if there are none.
     */
    List<Sites.Site> options() {
        List<Sites.Site> row = Sites.load().get(t.anime ? Cats.ANIME : t.series() ? Cats.TV : Cats.MOVIES);
        if (t.anime && row != null) {
            // anime sites only (their list's own anime section), not the general ones that also carry anime
            List<Sites.Site> only = new ArrayList<>();
            for (Sites.Site s : row) if (s.group.toLowerCase(java.util.Locale.ROOT).contains("anime")) only.add(s);
            if (!only.isEmpty()) row = only;
        }
        if (t.anime && (row == null || row.isEmpty())) row = Sites.load().get(Cats.TV);
        if (row != null) {
            // the sites that open the title (or episode) directly come first, the list's order kept within each half
            String kind = t.anime ? "anime" : t.series() ? "tv" : "movie";
            row = new ArrayList<>(row);
            row.sort(java.util.Comparator.comparing(s -> !Sites.hasLink(s.address(), kind)));
        }
        List<Sites.Site> out = new ArrayList<>();
        String titleKind = t.anime ? "anime" : t.series() ? "tv" : "movie";
        // A manually favorited homepage is not automatically a destination for every movie.
        for (Sites.Site s : Sites.favorites())
            if (Sites.hasLink(s.address(), titleKind)) out.add(s);
        if (row != null) for (Sites.Site s : row) if (!Sites.has(out, s.url) && out.size() < 30) out.add(s);
        return out;
    }

    /** The site picked last time for this kind (anime keeps its own), else the first option. */
    Sites.Site chosen() {
        List<Sites.Site> options = options();
        String url = App.prefs.getString(siteKey(), "");
        for (Sites.Site s : options) if (s.url.equals(url)) return s;
        return options.isEmpty() ? null : options.get(0);
    }

    String siteKey() {
        return t.anime ? "watchsite:anime" : "watchsite";
    }

    /** A series: a tap only picks the site, Watch and the episodes below play on it. A movie: the tap plays it there. */
    @Override void openSite(Sites.Site s) {
        App.prefs.edit().putString(siteKey(), s.url).apply();
        if (t.series()) rebuild(); else watch(null);
    }

    String pickedUrl;   // the chosen site of this drawing of the page (chosen() sorts every site: once per page, not once per card)

    @Override boolean picked(Sites.Site s) {
        return s.url.equals(pickedUrl);
    }

    // The title's own page when the site is known (by TMDB id), else the site with a search for its name
    android.content.Intent titleIntent(Sites.Site s) {
        // Use the redirect/canonical address for Title Links; s.url remains the stable favorite key.
        String address = s.address();
        String link = Sites.deeplink(address, t);
        android.content.Intent in = WebActivity.open(this, s.name, address, link != null ? link : address);
        return link != null ? in.putExtra("play", !t.series()) : in.putExtra("q", t.name).putExtra("year", t.year);
    }

    void watch(Catalog.Episode e) {
        Sites.Site s = chosen();
        if (s == null) {
            if (Sources.added(Sources.SITES).isEmpty()) openSources();
            toast(App.t(Sources.added(Sources.SITES).isEmpty() ? R.string.sources_none : R.string.title_no_site_toast));
            return;
        }
        // Watch on a series carries on where it was left, on any site (the next episode after a finished one), else starts the first,
        // with the loading screen while the app finds and plays it. A site that has episode pages but no page for the show (most anime sites) needs that.
        if (e == null && t.series()) {
            List<int[]> all = new ArrayList<>();
            for (Catalog.Episode x : t.episodes) all.add(new int[]{x.season, x.number});
            int[] at = History.resume(History.list(), t.name, all, History.catalogId(t.id, String.valueOf(t.tmdb), ""));
            for (Catalog.Episode x : t.episodes)
                if (at != null ? x.season == at[0] && x.number == at[1] : e == null || x.season < e.season || (x.season == e.season && x.number < e.number)) e = x;
        }
        startActivity(withTitle(titleIntent(s))
            .putExtra("season", e == null ? 0 : e.season).putExtra("episode", e == null ? 0 : e.number));
    }

    // What the native player needs to look up subtitles for this title
    android.content.Intent withTitle(android.content.Intent in) {
        return in.putExtra("imdb", t.id).putExtra("series", t.series()).putExtra("name", t.name).putExtra("poster", t.poster)
            .putExtra("tmdb", t.tmdb).putExtra("anime", t.anime);
    }
}
