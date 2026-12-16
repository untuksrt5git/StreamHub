package me.champdev.weblock;

public final class DownloadHeaderPolicyTest {
    private static int failures;

    private static void check(String name, boolean actual, boolean expected) {
        if (actual != expected) {
            failures++;
            System.out.println("FAIL " + name + ": got " + actual + ", want " + expected);
        } else {
            System.out.println("ok " + name);
        }
    }

    public static void main(String[] args) {
        check("same-origin custom header allowed",
            DownloadHeaderPolicy.allow("X-Playback-Token", "abc123", true), true);
        check("cross-origin accept allowed",
            DownloadHeaderPolicy.allow("Accept", "video/*", false), true);
        check("cross-origin user agent allowed",
            DownloadHeaderPolicy.allow("User-Agent", "StreamHub", false), true);
        check("cross-origin custom header stripped",
            DownloadHeaderPolicy.allow("X-Playback-Token", "abc123", false), false);
        check("cross-origin authorization stripped",
            DownloadHeaderPolicy.allow("Authorization", "Bearer secret", false), false);
        check("CRLF injection rejected",
            DownloadHeaderPolicy.allow("X-Test", "ok\\r\\nHost: 127.0.0.1", true), false);
        check("bare LF injection rejected",
            DownloadHeaderPolicy.allow("X-Test", "ok\\nHost: 127.0.0.1", true), false);
        check("host override rejected",
            DownloadHeaderPolicy.allow("Host", "127.0.0.1", true), false);
        check("content length override rejected",
            DownloadHeaderPolicy.allow("Content-Length", "0", true), false);
        check("transfer encoding override rejected",
            DownloadHeaderPolicy.allow("Transfer-Encoding", "chunked", true), false);
        check("proxy authorization rejected",
            DownloadHeaderPolicy.allow("Proxy-Authorization", "secret", true), false);
        check("cookie header rejected",
            DownloadHeaderPolicy.allow("Cookie", "session=secret", true), false);
        check("invalid header name rejected",
            DownloadHeaderPolicy.allow("Bad Header", "x", true), false);
        check("oversized header name rejected",
            DownloadHeaderPolicy.allow("X".repeat(129), "x", true), false);
        check("oversized header value rejected",
            DownloadHeaderPolicy.allow("X-Test", "x".repeat(8193), true), false);
        if (failures != 0) throw new AssertionError(failures + " download header policy tests failed");
        System.out.println("all download header policy tests pass");
    }
}
