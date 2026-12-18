package me.champdev.weblock;

public final class IndexManifestTest {
    private static int failures;

    private static void check(String name, Object actual, Object expected) {
        if (!String.valueOf(actual).equals(String.valueOf(expected))) {
            failures++;
            System.out.println("FAIL " + name + ": got " + actual + " want " + expected);
        }
    }

    public static void main(String[] args) {
        String current = "{"
            + "\"name\":\"AnantPlay index\","
            + "\"scripts\":\"https://raw.githubusercontent.com/AnantPlay/scripts/main/\","
            + "\"sources\":["
            + "{\"id\":\"sites\",\"name\":\"Streaming sites\",\"type\":\"sites\",\"url\":\"https://e.example/sites.json\",\"default\":true},"
            + "{\"id\":\"iptv\",\"name\":\"Free TV\",\"type\":\"playlist\",\"url\":\"https://e.example/index.m3u\"},"
            + "{\"id\":\"links\",\"name\":\"Title links\",\"type\":\"deeplinks\",\"url\":\"https://e.example/links.json\"},"
            + "{\"id\":\"events\",\"name\":\"Sports events\",\"type\":\"events\",\"url\":\"https://e.example/events.json\"},"
            + "{\"id\":\"duplicate\",\"type\":\"playlist\",\"url\":\"https://e.example/index.m3u\"},"
            + "{\"id\":\"bad\",\"type\":\"playlist\",\"url\":\"ftp://e.example/bad.m3u\"}"
            + "]}";

        IndexManifest.Document parsed = IndexManifest.parse(current);
        check("current index valid", parsed.valid(), true);
        check("scripts base read", parsed.scriptsBase, "https://raw.githubusercontent.com/AnantPlay/scripts/main/");
        check("supported and explicitly unsupported entries retained", parsed.sources.size(), 4);
        check("sites supported", parsed.sources.get(0).supported(), true);
        check("playlist supported", parsed.sources.get(1).supported(), true);
        check("deeplinks supported", parsed.sources.get(2).supported(), true);
        check("events is recognized", parsed.sources.get(3).isEvents(), true);
        check("events remains unsupported", parsed.sources.get(3).supported(), false);
        check("events type preserved", parsed.sources.get(3).type, IndexManifest.EVENTS);

        String duplicateIds = "{\"sources\":["
            + "{\"id\":\"shared\",\"type\":\"sites\",\"url\":\"https://e.example/one.json\"},"
            + "{\"id\":\"shared\",\"type\":\"playlist\",\"url\":\"https://e.example/two.m3u\"}]}";
        IndexManifest.Document duplicateIdDocument = IndexManifest.parse(duplicateIds);
        check("duplicate IDs invalidate the entire index", duplicateIdDocument.valid(), false);
        check("duplicate ID diagnostic", duplicateIdDocument.errorCode, "DUPLICATE_SOURCE_ID");
        check("duplicate ID document exposes no partial sources", duplicateIdDocument.sources.size(), 0);

        String oldFormat = "{\"name\":\"legacy JSON\",\"sources\":["
            + "{\"id\":\"sites\",\"type\":\"sites\",\"url\":\"https://e.example/sites.json\"}]}";
        IndexManifest.Document old = IndexManifest.parse(oldFormat);
        check("old index without scripts remains valid", old.valid(), true);
        check("old index scripts default is empty", old.scriptsBase, "");

        String unsafeScripts = "{\"scripts\":\"http://127.0.0.1/scripts/\",\"sources\":["
            + "{\"id\":\"sites\",\"type\":\"sites\",\"url\":\"https://e.example/sites.json\"}]}";
        IndexManifest.Document unsafe = IndexManifest.parse(unsafeScripts);
        check("invalid optional scripts does not break sources", unsafe.valid(), true);
        check("invalid optional scripts is ignored", unsafe.scriptsBase, "");

        check("malformed JSON classified", IndexManifest.parse("{\"sources\": [").errorCode, "INVALID_JSON");
        check("missing sources classified", IndexManifest.parse("{\"name\":\"no source list\"}").errorCode, "MISSING_SOURCES");
        check("empty sources classified", IndexManifest.parse("{\"sources\":[]}").errorCode, "EMPTY_SOURCES");
        check("empty response classified", IndexManifest.parse("  ").errorCode, "EMPTY_RESPONSE");

        IndexManifest.Document legacy = IndexManifest.parse(
            "# notes\n@deeplinks|https://e.example/links.json\nVerified|https://e.example/v.m3u|18\nPlain|https://e.example/p.m3u\n@other|https://e.example/o\n");
        check("legacy text remains valid", legacy.valid(), true);
        check("legacy text entry count", legacy.sources.size(), 3);
        check("legacy deeplinks type", legacy.sources.get(0).type, IndexManifest.DEEPLINKS);
        check("legacy adult playlist", legacy.sources.get(1).adult, true);

        System.out.println(failures == 0 ? "all index manifest expectations pass" : failures + " FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }
}
