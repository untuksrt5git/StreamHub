package me.champdev.weblock;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Domain blocklist (HaGeZi Pro mini + pop-up ads). Bundled copy, refreshed weekly. */
final class AdBlock {
    static final String[] SOURCES = {
        "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/wildcard/pro.mini-onlydomains.txt",
        "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/wildcard/popupads-onlydomains.txt"};
    static final long WEEK = 7L * 24 * 3600 * 1000;

    // ~150k domains as sorted 64-bit hashes: 1.2 MB (a HashSet of the strings was ~15 MB, more than a 1 GB TV can spare).
    // ponytail: a hash clash would block one innocent host (about 1 in 10^14 per host); a sorted string array if that ever shows
    static volatile long[] hosts = new long[0];

    static boolean enabled() {
        return App.prefs.getBoolean("adblock", true);
    }

    /** FNV-1a over the host's characters. */
    static long hash(String s) {
        long h = 0xcbf29ce484222325L;
        for (int i = 0; i < s.length(); i++) { h ^= s.charAt(i); h *= 0x100000001b3L; }
        return h;
    }

    /** True for the host or any parent domain on the list. */
    static boolean blocked(String host) {
        long[] set = hosts;
        for (String h = host; h != null; ) {
            if (Arrays.binarySearch(set, hash(h)) >= 0) return true;
            int dot = h.indexOf('.');
            h = dot < 0 ? null : h.substring(dot + 1);
        }
        return false;
    }

    static void load() {
        File f = new File(App.app.getFilesDir(), "blocklist.txt");
        if (f.exists()) try (InputStream in = new java.io.FileInputStream(f)) {   // use the bundled list if no refreshed copy exists
            Hashes h = new Hashes();
            read(in, h, null);
            hosts = h.sorted();
        } catch (IOException ignored) { }
        if (!f.exists() || System.currentTimeMillis() - f.lastModified() > WEEK) Warp.whenSettled(() -> App.io.execute(() -> refresh(f)));
    }

    static void refresh(File f) {
        Hashes fresh = new Hashes();
        File tmp = new File(f.getPath() + ".tmp");
        try (OutputStream out = new java.io.BufferedOutputStream(new FileOutputStream(tmp), 1 << 16)) {   // 160k lines, one write each
            for (String url : SOURCES) read(Warp.open(url).getInputStream(), fresh, out);
        } catch (IOException e) {
            return;
        }
        if (fresh.n < 10000) return;
        if (tmp.renameTo(f)) hosts = fresh.sorted();
    }

    /** Hashes of the hosts read so far, in a growing array of longs. */
    static final class Hashes {
        long[] a = new long[1 << 17];
        int n;

        void add(long h) {
            if (n == a.length) a = Arrays.copyOf(a, n * 2);
            a[n++] = h;
        }

        /** Sorted, each once. */
        long[] sorted() {
            Arrays.sort(a, 0, n);
            int k = 0;
            for (int i = 0; i < n; i++) if (i == 0 || a[i] != a[i - 1]) a[k++] = a[i];
            return Arrays.copyOf(a, k);
        }
    }

    /** One host per line (# starts a comment): each into `into`, and, when `echo` is given, written to it as a line. */
    static void read(InputStream in, Hashes into, OutputStream echo) throws IOException {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            for (String line; (line = r.readLine()) != null; ) {
                line = line.trim();
                if (line.isEmpty() || line.charAt(0) == '#') continue;
                into.add(hash(line));
                if (echo != null) echo.write((line + "\n").getBytes(StandardCharsets.UTF_8));
            }
        }
    }
}
