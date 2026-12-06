package me.champdev.weblock;

import android.os.Bundle;
import android.view.Gravity;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.view.View;
import java.util.ArrayList;
import java.util.List;

/** Standalone Nuvio discovery catalog. Metadata/catalog and Nuvio stream scrapers are separate adapters. */
public final class NuvioCatalogActivity extends Home {
    private String kind = "movie";
    private String category = "";
    private String query = "";
    private int skip = 0;
    private int request = 0;
    private LinearLayout results;
    private TextView status, more;
    private EditText searchBox;
    private static final int PAGE_SIZE = 20;

    @Override boolean tabs() { return false; }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        NuvioRepos.ensureDefault(this);
    }

    @Override void build() {
        col.removeAllViews();
        firstCard = null;
        nextPage = null;
        built++;
        col.addView(heading("NUVIO · DISCOVER"));
        col.addView(note("Katalog Nuvio berdiri sendiri. Pilih film atau serial, cari judul, lalu buka detail untuk menjalankan scraper Nuvio aktif."));
        LinearLayout kinds = new LinearLayout(this);
        kinds.addView(kindChip("FILM", "movie"));
        kinds.addView(kindChip("SERIES", "series"));
        col.addView(kinds);

        searchBox = new EditText(this);
        searchBox.setSingleLine(true);
        searchBox.setTextColor(TEXT);
        searchBox.setHintTextColor(MUTED);
        searchBox.setHint("Cari judul film atau serial");
        searchBox.setTextSize(sp(16, 14));
        searchBox.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        searchBox.setText(query);
        searchBox.setBackground(rounded(CARD, dp(12)));
        searchBox.setPadding(dp(14), dp(10), dp(14), dp(10));
        LinearLayout.LayoutParams searchLp = new LinearLayout.LayoutParams(-1, -2);
        searchLp.bottomMargin = dp(8);
        col.addView(searchBox, searchLp);
        searchBox.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH || (event != null && event.getKeyCode() == android.view.KeyEvent.KEYCODE_ENTER)) {
                query = searchBox.getText().toString().trim(); category = ""; skip = 0; load(false); return true;
            }
            return false;
        });
        TextView go = chip(v -> { query = searchBox.getText().toString().trim(); category = ""; skip = 0; load(false); });
        go.setText("CARI");
        go.setBackground(rounded(0xFF18553B, dp(20)));
        col.addView(go);

        LinearLayout chips = new LinearLayout(this);
        chips.setClipChildren(false);
        List<String> cats = new ArrayList<>();
        cats.add("Popular"); cats.add("Latest"); cats.addAll(java.util.Arrays.asList(Catalog.GENRES));
        for (String c : cats) {
            final String value = c.equals("Popular") ? "" : c.equals("Latest") ? "genre=" + Catalog.NEW : "genre=" + c;
            TextView chip = chip(v -> { query = ""; if (searchBox != null) searchBox.setText(""); category = value; skip = 0; load(false); });
            chip.setText(c);
            boolean selected = category.equals(value) && query.isEmpty();
            chip.setTextColor(selected ? BG : TEXT);
            chip.setBackground(rounded(selected ? TEXT : CARD, dp(20)));
            chips.addView(chip);
        }
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setClipToPadding(false);
        hs.setPadding(0, dp(8), 0, dp(8));
        hs.addView(chips);
        col.addView(hs);

        TextView manage = chip(v -> startActivity(new android.content.Intent(this, NuvioActivity.class)));
        manage.setText("KELOLA REPOSITORY & SCRAPER");
        manage.setBackground(rounded(CARD, dp(18)));
        col.addView(manage);

        status = text("Memuat katalog…", 12, MUTED, false);
        col.addView(status);
        results = new LinearLayout(this);
        results.setOrientation(LinearLayout.VERTICAL);
        col.addView(results);
        more = chip(v -> load(true));
        more.setText("MUAT LEBIH BANYAK");
        more.setBackground(rounded(CARD, dp(18)));
        more.setVisibility(View.GONE);
        col.addView(more);
        load(false);
    }

    private TextView kindChip(String label, String value) {
        TextView c = chip(v -> { kind = value; skip = 0; load(false); });
        c.setText((kind.equals(value) ? "● " : "○ ") + label);
        c.setTextColor(kind.equals(value) ? ACCENT : TEXT);
        c.setBackground(rounded(CARD, dp(18)));
        return c;
    }

    private void load(boolean append) {
        if (results == null || status == null) return;
        if (!append) skip = 0;
        final int offset = skip, token = ++request;
        final String type = kind;
        final String extra = !query.isEmpty() ? "search=" + android.net.Uri.encode(query)
            : category.isEmpty() ? (offset == 0 ? "" : "skip=" + offset)
            : category + (offset == 0 ? "" : "&skip=" + offset);
        if (!append) results.removeAllViews();
        status.setText("Memuat " + (type.equals("movie") ? "film" : "serial") + " dari katalog…");
        more.setVisibility(View.GONE);
        App.io.execute(() -> {
            List<Catalog.Title> list = Catalog.list(type, extra);
            runOnUiThread(() -> {
                if (isFinishing() || token != request || results == null) return;
                if (list == null) {
                    status.setText("Katalog tidak dapat dihubungi. Periksa koneksi lalu coba lagi.");
                    return;
                }
                if (list.isEmpty() && !append) {
                    status.setText("Tidak ada judul ditemukan. Coba kata kunci atau kategori lain.");
                    return;
                }
                Grid grid = new Grid(results, posterCols());
                for (Catalog.Title title : list) grid.add(posterCard(title, grid.cell));
                skip = offset + list.size();
                status.setText((query.isEmpty() ? (type.equals("movie") ? "Film" : "Serial") : "Hasil pencarian") + " · " + skip + " judul");
                boolean canMore = list.size() >= PAGE_SIZE && !category.equals("genre=" + Catalog.NEW);
                more.setVisibility(canMore ? View.VISIBLE : View.GONE);
            });
        });
    }

    @Override void openTitle(Catalog.Title title) {
        startActivity(new android.content.Intent(this, NuvioTitleActivity.class)
            .putExtra("id", title.id).putExtra("type", title.type).putExtra("name", title.name)
            .putExtra("year", title.year).putExtra("poster", title.poster).putExtra("anime", title.anime)
            .putExtra("tmdb", title.tmdb).putExtra("nuvio_only", true));
    }
}
