package me.champdev.weblock;

public final class SourcePayloadValidatorTest {
    private static int failures;
    private static void check(String name, boolean actual, boolean expected) {
        if (actual != expected) {
            failures++;
            System.out.println("FAIL " + name + ": got " + actual + ", want " + expected);
        }
    }
    public static void main(String[] args) {
        check("sites rows payload", SourcePayloadValidator.isValid("sites",
            "{\"rows\":{\"movies\":[{\"name\":\"Example\",\"url\":\"https://site.example/\"}]}}"), true);
        check("sites languages-only payload", SourcePayloadValidator.isValid("sites",
            "{\"languages\":{\"English\":[{\"name\":\"Example\",\"url\":\"https://site.example/\"}]}}"), true);
        check("sites BOM is normalized", SourcePayloadValidator.isValid("sites",
            "\uFEFF{\"rows\":{\"tv\":[{\"name\":\"Show\",\"url\":\"https://site.example/tv\"}]}}"), true);
        check("sites empty payload rejected", SourcePayloadValidator.isValid("sites",
            "{\"rows\":{\"movies\":[]},\"languages\":{}}"), false);
        check("sites API error JSON rejected", SourcePayloadValidator.isValid("sites",
            "{\"error\":\"upstream unavailable\"}"), false);
        check("sites malformed JSON rejected", SourcePayloadValidator.isValid("sites",
            "{\"rows\":["), false);
        check("sites rejects URL credentials", SourcePayloadValidator.isValid("sites",
            "{\"rows\":{\"movies\":[{\"name\":\"Example\",\"url\":\"https://u:p@site.example/\"}]}}"), false);

        check("deeplinks host templates", SourcePayloadValidator.isValid("deeplinks",
            "{\"movies.example\":{\"movie\":\"/movie/{tmdb}\",\"tv\":\"/tv/{tmdb}\"},\"@late\":[\"example\"]}"), true);
        check("deeplinks metadata-only payload rejected", SourcePayloadValidator.isValid("deeplinks",
            "{\"@late\":[\"example\"],\"@aliases\":{\"www.example\":\"example\"}}"), false);
        check("deeplinks empty template rejected", SourcePayloadValidator.isValid("deeplinks",
            "{\"movies.example\":{\"movie\":\"\"}}"), false);
        check("deeplinks malformed JSON rejected", SourcePayloadValidator.isValid("deeplinks",
            "{\"movies.example\":"), false);

        String playlist = "#EXTM3U\n"
            + "#EXTINF:-1 group-title=\"News, World\",Channel One\n"
            + "#EXTVLCOPT:http-user-agent=ExamplePlayer\n"
            + "https://cdn.example/live/channel.m3u8\n";
        check("playlist with named stream", SourcePayloadValidator.isValid("playlist", playlist), true);
        check("Stalker account playlist entry",
            SourcePayloadValidator.isValid("playlist",
                "#EXTM3U\n#EXTINF:-1,Portal Channel\nstalker:http://portal.example/c/?mac=00:1A:79:12:34:56#cmd\n"), true);
        check("playlist parser's uppercase HTTP case does not cache zero channels",
            SourcePayloadValidator.isValid("playlist",
                "#EXTM3U\n#EXTINF:-1,Uppercase Channel\nHTTPS://cdn.example/live.m3u8\n"), false);
        check("playlist header-only payload rejected", SourcePayloadValidator.isValid("playlist",
            "#EXTM3U\n"), false);
        check("playlist missing URL rejected", SourcePayloadValidator.isValid("playlist",
            "#EXTM3U\n#EXTINF:-1,Channel One\n"), false);
        check("playlist missing display name rejected", SourcePayloadValidator.isValid("playlist",
            "#EXTM3U\n#EXTINF:-1,\nhttps://cdn.example/live.m3u8\n"), false);
        check("playlist invalid URL rejected", SourcePayloadValidator.isValid("playlist",
            "#EXTM3U\n#EXTINF:-1,Channel One\nfile:///etc/passwd\n"), false);

        check("index payload delegates to manifest validator", SourcePayloadValidator.isValid("index",
            "{\"sources\":[{\"id\":\"sites\",\"type\":\"sites\",\"url\":\"https://site.example/sites.json\"}]}"), true);
        check("unsupported type rejected", SourcePayloadValidator.isValid("events", "{\"events\":[]}"), false);
        check("null payload rejected", SourcePayloadValidator.isValid("sites", null), false);
        if (failures != 0) throw new AssertionError(failures + " source payload validation tests failed");
        System.out.println("all source payload validation expectations pass");
    }
}
