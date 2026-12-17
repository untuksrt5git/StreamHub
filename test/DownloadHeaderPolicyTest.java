package me.champdev.weblock;

public final class DownloadHeaderPolicyTest {
    public static void main(String[] args) {
        yes(DownloadHeaderPolicy.allow("Referer", "https://site.example/", true));
        yes(DownloadHeaderPolicy.allow("Authorization", "Bearer abc", true));
        no(DownloadHeaderPolicy.allow("Authorization", "Bearer abc", false));
        yes(DownloadHeaderPolicy.allow("User-Agent", "Player/1.0", false));
        no(DownloadHeaderPolicy.allow("Cookie", "session=abc", true));
        no(DownloadHeaderPolicy.allow("Host", "evil.example", true));
        no(DownloadHeaderPolicy.allow("Content-Length", "0", true));
        no(DownloadHeaderPolicy.allow("X-Test", "ok\\r\\nHost: evil.example", true));
        no(DownloadHeaderPolicy.allow("X-Test", repeat('a', 8193), true));
        System.out.println("all download header policy tests pass");
    }
    private static String repeat(char c, int count) {
        StringBuilder b = new StringBuilder(count);
        for (int i = 0; i < count; i++) b.append(c);
        return b.toString();
    }
    private static void yes(boolean value) { if (!value) throw new AssertionError("expected allow"); }
    private static void no(boolean value) { if (value) throw new AssertionError("expected deny"); }
}
