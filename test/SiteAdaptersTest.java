package me.champdev.weblock;

public class SiteAdaptersTest {
    static int failures;
    static void check(String name, boolean actual, boolean expected) {
        if (actual != expected) {
            failures++;
            System.out.println("FAIL " + name + ": got " + actual + ", expected " + expected);
        }
    }
    public static void main(String[] args) {
        check("primary", SiteAdapters.forUrl("https://bingr.ac/").id.equals("bingr"), true);
        check("www primary", SiteAdapters.forUrl("https://www.bingr.ac/watch").id.equals("bingr"), true);
        check("mirror", SiteAdapters.forUrl("https://bingr.st/watch/tv/1/1/1").id.equals("bingr"), true);
        check("classic", SiteAdapters.forUrl("https://bingr.one/").id.equals("bingr"), true);
        check("subdomain", SiteAdapters.forUrl("https://api.bingr.st/").id.equals("bingr"), true);
        check("bookmark is not player host", SiteAdapters.forUrl("https://bingr.fans/").id.equals("generic"), true);
        check("lookalike rejected", SiteAdapters.forUrl("https://notbingr.ac.example/").id.equals("generic"), true);
        check("unconfirmed cr rejected", SiteAdapters.forUrl("https://bingr.cr/").id.equals("generic"), true);
        check("null host rejected", SiteAdapters.isBingrHost(null), false);
        System.out.println(failures == 0 ? "all BingR adapter expectations pass" : failures + " FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }
}