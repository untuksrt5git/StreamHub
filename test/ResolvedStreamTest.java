package me.champdev.weblock;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/** Small JVM regression checks for the resolver foundation model. */
public final class ResolvedStreamTest {
    static int failures;
    static void check(String name, Object actual, Object expected) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            failures++;
            System.out.println("FAIL " + name + ": got " + actual + ", expected " + expected);
        }
    }

    public static void main(String[] args) {
        check("null hit", ResolvedStream.fromSnifferHit(null, null, null), null);

        Map<String, String> headers = new HashMap<>();
        headers.put("Referer", "https://site.example/watch");
        String signed = "https://cdn.example/video.mp4?sign=abc&t=123";
        Sniffer.Hit mp4 = new Sniffer.Hit(signed, false, headers, false);
        ResolvedStream resolved = ResolvedStream.fromSnifferHit(mp4, "https://site.example/watch", "https://frame.example/embed");
        check("MP4 protocol", resolved.protocol, ResolvedStream.Protocol.MP4);
        check("MP4 MIME", resolved.mimeType, "video/mp4");
        check("signed URL preserved", resolved.url, signed);
        check("source page retained", resolved.sourcePage, "https://site.example/watch");
        check("source frame retained", resolved.sourceFrame, "https://frame.example/embed");
        check("headers retained", resolved.requestHeaders.get("Referer"), "https://site.example/watch");
        try {
            resolved.requestHeaders.put("X-Test", "no");
            check("headers immutable", false, true);
        } catch (UnsupportedOperationException expected) {
            check("headers immutable", true, true);
        }

        check("DASH", ResolvedStream.fromSnifferHit(
            new Sniffer.Hit("https://cdn.example/manifest.mpd", true, null, false), null, null).protocol,
            ResolvedStream.Protocol.DASH);
        check("HLS", ResolvedStream.fromSnifferHit(
            new Sniffer.Hit("https://cdn.example/master.m3u8", false, null, false), null, null).protocol,
            ResolvedStream.Protocol.HLS);
        check("FLV", ResolvedStream.fromSnifferHit(
            new Sniffer.Hit("https://cdn.example/video.flv", false, null, false), null, null).protocol,
            ResolvedStream.Protocol.FLV);

        StreamFailure forbidden = StreamFailure.http(403, "provider denied access", null);
        check("403 category", forbidden.category, StreamFailure.Category.HTTP_FORBIDDEN);
        check("403 status", forbidden.httpStatus, Integer.valueOf(403));
        check("non-403 HTTP category", StreamFailure.http(429, "rate limited", null).category,
            StreamFailure.Category.HTTP_ERROR);
        check("discovery category", StreamFailure.of(StreamFailure.Category.DISCOVERY_FAILED, null).category,
            StreamFailure.Category.DISCOVERY_FAILED);

        System.out.println(failures == 0 ? "all passed" : failures + " failed");
        if (failures != 0) System.exit(1);
    }
}
