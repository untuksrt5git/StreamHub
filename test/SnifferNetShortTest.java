package me.champdev.weblock;

import android.os.Handler;
import java.util.Collections;

public final class SnifferNetShortTest {
    private static int failures;

    private static void check(String name, Object actual, Object expected) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            failures++;
            System.out.println("FAIL " + name + ": got " + actual + " expected " + expected);
        }
    }

    public static void main(String[] args) {
        String page = "https://reelfren.net/watch/netshort/2132747787917533185";
        String hls = "https://cdn.example/video/master.m3u8";
        // Representative opaque NetShort CDN URL: no .mp4 suffix; the MIME query identifies the actual MP4.
        String netshort = "https://ns-aws-cdn.netshort.com/oEc3F4WiaPDjdBkYOq6sHXE7i0yQAAI86OizL?a=0&auth_key=signed-value&mime_type=video_mp4&token=keep-me";
        final int[] offered = {0};
        Sniffer sniffer = new Sniffer(generation -> { }, generation -> offered[0]++);

        sniffer.page(page);
        sniffer.request(hls, null);
        sniffer.request(netshort, Collections.singletonMap("Accept", "*/*"));
        Handler.drain();

        Sniffer.Hit selected = sniffer.best();
        check("one native handoff is offered", offered[0], 1);
        check("opaque URL is detected as MP4", Sniffer.isMp4(netshort), true);
        check("explicit MIME query is recognized", Sniffer.hasMp4Mime(netshort), true);
        check("progressive MP4 is preferred over earlier HLS", selected == null ? null : selected.url, netshort);
        check("signed query is preserved exactly", selected == null ? null : selected.url, netshort);
        check("MP4 classification reaches the handoff", selected == null ? null : selected.mp4, true);
        check("observed request headers are retained", selected == null ? null : selected.headers.get("Accept"), "*/*");
        check("explicit MIME request does not issue a Range size probe", Warp.connectCalls, 0);

        // Streamtape exposes its media through an extensionless get_video endpoint.
        // It is a progressive MP4 only on the Streamtape host and when confirmed by the HTML5 bridge.
        String streamtape = "https://streamtape.com/get_video?id=sample-file&expires=1798269753&token=signed-token";
        Sniffer streamtapeSniffer = new Sniffer(generation -> { }, generation -> { });
        streamtapeSniffer.page(page);
        streamtapeSniffer.html5(streamtape, Collections.singletonMap("Referer", page));
        Handler.drain();
        Sniffer.Hit streamtapeHit = streamtapeSniffer.best();
        check("Streamtape get_video endpoint is recognized as MP4", Sniffer.isStreamtapeGetVideo(streamtape), true);
        check("Streamtape URL is classified as MP4", Sniffer.isMp4(streamtape), true);
        check("Streamtape signed query is preserved", streamtapeHit == null ? null : streamtapeHit.url, streamtape);
        check("Streamtape HTML5 source reaches MP4 handoff", streamtapeHit == null ? null : streamtapeHit.mp4, true);
        check("unrelated get_video endpoint is not classified as MP4",
            Sniffer.isMp4("https://cdn.example/get_video?id=sample-file"), false);

        System.out.println(failures == 0 ? "all NetShort / Streamtape MP4 expectations pass" : failures + " media expectation(s) failed");
        if (failures > 0) System.exit(1);
    }
}
