package me.champdev.weblock;

import java.util.Locale;

/** Pure-Java allowlist for provider-supplied download headers. */
final class DownloadHeaderPolicy {
    private DownloadHeaderPolicy() { }

    static boolean allow(String key, String value, boolean sameOrigin) {
        if (key == null || value == null || key.length() > 128 || value.length() > 8192
                || !key.matches("[!#$%&'*+.^_|~0-9A-Za-z-]+")
                || value.indexOf('\\r') >= 0 || value.indexOf('\\n') >= 0) return false;
        String lower = key.toLowerCase(Locale.ROOT);
        if (lower.equals("host") || lower.equals("content-length") || lower.equals("connection")
                || lower.equals("keep-alive") || lower.equals("proxy-connection")
                || lower.startsWith("proxy-") || lower.equals("transfer-encoding")
                || lower.equals("te") || lower.equals("trailer") || lower.equals("upgrade")
                || lower.equals("expect") || lower.equals("accept-encoding")
                || lower.equals("cookie")) return false;
        if (sameOrigin) return true;
        return lower.equals("user-agent") || lower.equals("accept") || lower.equals("accept-language");
    }
}
