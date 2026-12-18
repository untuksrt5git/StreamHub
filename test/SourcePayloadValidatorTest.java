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
        check("sites rows payload", SourcePayloadValidator.isValid(Sources.SITES,
            "{\"rows\":{\"movies\":[{\"name\":\"Example\",\"url\":\"https://site.example/\"}]}}"), true);
        check("sites languages-only payload", SourcePayloadValidator.isValid(Sources.SITES,
            "{\"languages\":{\"English\":[{\"name\":\"Example\",\"url\":\"https://site.example/\"}]}}"), true);
        check("sites BOM is normalized", SourcePayloadValidator.isValid(Sources.SITES,
            "\uFEFF{\"rows\":{\"tv\":[{\"name\":\"Show\",\"url\":\"https://site.example/tv\"}]}}"), true);
        check("sites empty payload rejected", SourcePayloadValidator.isValid(Sources.SITES,
            "{\"rows\":{\"movies\":[]},\"languages\":{}}"), false);
        check("sites API error JSON rejected", SourcePayloadValidator.isValid(Sources.SITES,
            "{\"error\":\"upstream unavailable\"}"), false);
        check("sites malformed JSON rejected", SourcePayloadValidator.isValid(Sources.SITES,
            "{\"rows\":["), false);
        check("sites rejects URL credentials", SourcePayloadValidator.isValid(Sources.SITES,
            "{\"rows\":{\"movies\":[{\"name\":\"Example\",\"url\":\"https://u:p@site.example/\"}]}}"), false);

        check("deeplinks host templates", SourcePayloadValidator.isValid(Sources.DEEPLINKS,
            "{\"movies.example\":{\"movie\":\"/movie/{tmdb}\",\"tv\":\"/tv/{tmdb}\"},\"@late\":[\"example\"]}"), true);
        check("deeplinks metadata-only payload rejected", SourcePayloadValidator.isValid(Sources.DEEPLINKS,
            "{\"@late\":[\"example\"],\"@aliases\":{\"www.example\":\"example\"}}"), false);
        check("deeplinks empty template rejected", SourcePayloadValidator.isValid(Sources.DEEPLINKS,
            "{\"movies.example\":{\"movie\":\"\"}}"), false);
        check("deeplinks malformed JSON rejected", SourcePayloadValidator.isValid(Sources.DEEPLINKS,
            "{\"movies.example\":"), false);

        String playlist = "#EXTM3U\n"
            + "#EXTINF:-1 group-title=\"News, World\",Channel One\n"
            + "#EXTVLCOPT:http-user-agent=ExamplePlayer\n"
            + "https://cdn.example/live/channel.m3u8\n";
        check("playlist with named stream", SourcePayloadValidator.isValid(Sources.PLAYLIST, playlist), true);
        check("playlist header-only payload rejected", SourcePayloadValidator.isValid(Sources.PLAYLIST,
            "#EXTM3U\n"), false);
        check("playlist missing URL rejected", SourcePayloadValidator.isValid(Sources.PLAYLIST,
            "#EXTM3U\n#EXTINF:-1,Channel One\n"), false);
        check("playlist missing display name rejected", SourcePayloadValidator.isValid(Sources.PLAYLIST,
            "#EXTM3U\n#EXTINF:-1,\nhttps://cdn.example/live.m3u8\n"), false);
        check("playlist invalid URL rejected", SourcePayloadValidator.isValid(Sources.PLAYLIST,
            "#EXTM3U\n#EXTINF:-1,Channel One\nfile:///etc/passwd\n"), false);

        check("index payload delegates to manifest validator", SourcePayloadValidator.isValid("index",
            "{\"sources\":[{\"id\":\"sites\",\"type\":\"sites\",\"url\":\"https://site.example/sites.json\"}]}"), true);
        check("unsupported type rejected", SourcePayloadValidator.isValid("events", "{\"events\":[]}"), false);
        check("null payload rejected", SourcePayloadValidator.isValid(Sources.SITES, null), false);
        if (failures != 0) throw new AssertionError(failures + " source payload validation tests failed");
        System.out.println("all source payload validation expectations pass");
    }
}
