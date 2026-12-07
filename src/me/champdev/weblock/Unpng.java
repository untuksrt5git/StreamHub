package me.champdev.weblock;

import java.io.IOException;
import java.util.Arrays;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * Live sites that keep their video pieces on a picture host: each piece is a PNG that carries the stream's bytes, as its pixels or as
 * text notes ("payload-0001"...) beside a tiny picture. This takes the stream back out.
 */
final class Unpng {
    static final byte[] SIG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
    static final int MAX = 64 << 20;   // a piece is a few MB; more than this is not one
    private static final int TS = 188;

    static boolean png(byte[] b, int len) {
        if (len < SIG.length) return false;
        for (int i = 0; i < SIG.length; i++) if (b[i] != SIG[i]) return false;
        return true;
    }

    /** The transport stream a PNG carries, or null when the picture holds none (a real picture, or a kind not seen yet). */
    static byte[] unwrap(byte[] png) throws IOException {
        byte[] pix = notes(png);
        if (pix == null) pix = pixels(png);
        if (pix == null) return null;
        // the stream starts after a short header of the site's own (a tag and a length, or a table): at the first run of packets
        int at = -1;
        for (int i = 0; i + 2 * TS < pix.length; i++) if (pix[i] == 0x47 && pix[i + TS] == 0x47 && pix[i + 2 * TS] == 0x47) { at = i; break; }
        if (at < 0) return null;
        int n = (pix.length - at) / TS;
        while (n > 0 && pix[at + (n - 1) * TS] != 0x47) n--;   // the last row is padded out
        return Arrays.copyOfRange(pix, at, at + n * TS);
    }

    /** The bytes kept as the picture's text notes: iTXt chunks named in order, each base64 text (deflated or plain). Null when it has none. */
    static byte[] notes(byte[] b) throws IOException {
        if (!png(b, b.length)) return null;
        java.util.TreeMap<String, byte[]> parts = new java.util.TreeMap<>();
        for (int i = 8; i + 12 <= b.length; ) {
            int n = int32(b, i);
            if (n < 0 || i + 12 + n > b.length) break;
            if (b[i + 4] == 'i' && b[i + 5] == 'T' && b[i + 6] == 'X' && b[i + 7] == 't') {
                // name, 0, packed?, method, language, 0, translated name, 0, text
                int at = i + 8, end = at + n, name = at;
                while (at < end && b[at] != 0) at++;
                String key = new String(b, name, at - name, java.nio.charset.StandardCharsets.ISO_8859_1);
                if (at + 3 > end) break;
                boolean packed = b[at + 1] == 1;
                at += 3;
                for (int zeros = 0; at < end && zeros < 2; at++) if (b[at] == 0) zeros++;
                parts.put(key, packed ? inflate(b, at, end - at) : Arrays.copyOfRange(b, at, end));
            }
            i += 12 + n;
        }
        if (parts.isEmpty()) return null;
        java.io.ByteArrayOutputStream text = new java.io.ByteArrayOutputStream();
        for (byte[] p : parts.values()) text.write(p, 0, p.length);
        try {
            return java.util.Base64.getMimeDecoder().decode(text.toByteArray());
        } catch (IllegalArgumentException e) {
            return null;   // notes that are not base64: an ordinary picture's own text
        }
    }

    private static byte[] inflate(byte[] b, int from, int len) throws IOException {
        Inflater inf = new Inflater();
        try {
            inf.setInput(b, from, len);
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(len * 2);
            byte[] buf = new byte[1 << 16];
            while (!inf.finished() && out.size() < MAX) {
                int r = inf.inflate(buf);
                if (r == 0 && (inf.needsInput() || inf.needsDictionary())) break;
                out.write(buf, 0, r);
            }
            return out.toByteArray();
        } catch (DataFormatException e) {
            throw new IOException(e);
        } finally {
            inf.end();
        }
    }

    /** The picture's bytes, row after row, with the PNG row filters undone. 8-bit pictures without interlacing only. */
    static byte[] pixels(byte[] b) throws IOException {
        if (!png(b, b.length)) return null;
        int w = 0, h = 0, bpp = 0, idat = 0;
        for (int i = 8; i + 12 <= b.length; ) {
            int n = int32(b, i);
            if (n < 0 || i + 12 + n > b.length) break;
            String type = new String(b, i + 4, 4, java.nio.charset.StandardCharsets.ISO_8859_1);
            if (type.equals("IHDR") && n >= 13) {
                w = int32(b, i + 8);
                h = int32(b, i + 12);
                int color = b[i + 17];
                bpp = color == 2 ? 3 : color == 6 ? 4 : color == 0 ? 1 : color == 4 ? 2 : 0;
                if (b[i + 16] != 8 || b[i + 20] != 0) bpp = 0;
            } else if (type.equals("IDAT")) idat += n;
            i += 12 + n;
        }
        if (bpp == 0 || w <= 0 || h <= 0 || (long) w * bpp * h > MAX) return null;
        int row = w * bpp;
        byte[] raw = new byte[(row + 1) * h];
        Inflater inf = new Inflater();
        try {
            byte[] packed = new byte[idat];
            for (int i = 8, at = 0; i + 12 <= b.length; ) {
                int n = int32(b, i);
                if (n < 0 || i + 12 + n > b.length) break;
                if (b[i + 4] == 'I' && b[i + 5] == 'D' && b[i + 6] == 'A' && b[i + 7] == 'T') { System.arraycopy(b, i + 8, packed, at, n); at += n; }
                i += 12 + n;
            }
            inf.setInput(packed);
            for (int got = 0; got < raw.length; ) {
                int r = inf.inflate(raw, got, raw.length - got);
                if (r == 0) { if (inf.finished() || inf.needsInput()) return null; }
                got += r;
            }
        } catch (DataFormatException e) {
            throw new IOException(e);
        } finally {
            inf.end();
        }
        byte[] out = new byte[row * h];
        for (int y = 0; y < h; y++) {
            int filter = raw[y * (row + 1)], in = y * (row + 1) + 1, o = y * row, up = o - row;
            for (int x = 0; x < row; x++) {
                int a = x >= bpp ? out[o + x - bpp] & 255 : 0, above = y > 0 ? out[up + x] & 255 : 0, c = x >= bpp && y > 0 ? out[up + x - bpp] & 255 : 0, add;
                switch (filter) {
                    case 1: add = a; break;
                    case 2: add = above; break;
                    case 3: add = (a + above) >> 1; break;
                    case 4: {
                        int p = a + above - c, pa = Math.abs(p - a), pb = Math.abs(p - above), pc = Math.abs(p - c);
                        add = pa <= pb && pa <= pc ? a : pb <= pc ? above : c;
                        break;
                    }
                    default: add = 0;
                }
                out[o + x] = (byte) (raw[in + x] + add);
            }
        }
        return out;
    }

    private static int int32(byte[] b, int i) {
        return (b[i] & 255) << 24 | (b[i + 1] & 255) << 16 | (b[i + 2] & 255) << 8 | b[i + 3] & 255;
    }
}
