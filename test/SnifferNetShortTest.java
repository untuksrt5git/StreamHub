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

        // A full refresh of the same page after native hand-off must allow the
        // identical signed media URL to be captured again (not classified stale).
        sniffer.handedOff(selected);
        sniffer.navigate(page);
        sniffer.request(netshort, Collections.singletonMap("Accept", "*/*"));
        Handler.drain();
        check("same-page refresh offers the same stream again", offered[0], 2);
        check("same-page refresh re-captures identical media URL",
            sniffer.best() == null ? null : sniffer.best().url, netshort);

        // A different server may reuse the same CDN path with a new signed query.
        // Switching must reject the exact old URL, but accept the fresh token.
        sniffer.handedOff(sniffer.best());
        sniffer.switching();
        sniffer.request(netshort, Collections.singletonMap("Accept", "*/*"));
        String refreshedServer = netshort.replace("auth_key=signed-value", "auth_key=new-server-token");
        sniffer.request(refreshedServer, Collections.singletonMap("Accept", "*/*"));
        Handler.drain();
        check("old exact signed URL stays stale after server switch",
            sniffer.best() == null ? null : sniffer.best().url, refreshedServer);
        check("new signed URL on reused CDN path is accepted",
            sniffer.best() == null ? null : sniffer.best().url, refreshedServer);

        // If a generation is replaced while its 700 ms callback is queued,
        // that callback returns on the generation check. The next scan must still
        // be allowed to schedule its own onSeen/onFound callbacks.
        final int[] generationOffers = {0};
        Sniffer generationRace = new Sniffer(generation -> { }, generation -> generationOffers[0]++);
        generationRace.page(page);
        generationRace.request("https://old-cdn.example/video/master.m3u8", null);
        generationRace.switching();
        String newServerHls = "https://new-cdn.example/video/master.m3u8";
        generationRace.request(newServerHls, null);
        Handler.drain();
        check("new server scan schedules callbacks after old callback is invalidated",
            generationOffers[0], 1);
        check("new server stream is selected after generation rollover",
            generationRace.best() == null ? null : generationRace.best().url, newServerHls);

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

        // LuluStream sometimes publishes HLS as master.txt rather than master.m3u8.
        Sniffer luluHls = new Sniffer(generation -> { }, generation -> { });
        String masterTxt = "https://media.example/lulu/hls/master.txt?token=playlist-token";
        luluHls.page("https://luluvdo.com/e/sample-id");
        luluHls.request(masterTxt, Collections.singletonMap("Referer", "https://luluvdo.com/e/sample-id"));
        Handler.drain();
        Sniffer.Hit luluHlsHit = luluHls.best();
        check("Lulu master.txt is detected as HLS", luluHlsHit == null ? null : luluHlsHit.url, masterTxt);
        check("Lulu master.txt keeps HLS classification", luluHlsHit == null ? null : luluHlsHit.master, true);
        check("master.txt is recognized as a media path", Sniffer.path(masterTxt).endsWith("/master.txt"), true);

        // Tokenized extensionless MP4 requests are accepted only with a trusted player Referer
        // and a browser video/range request signal.
        String doodReferer = "https://doodstream.com/e/abc123";
        String doodCdn = "https://cdn-video.example/opaque/movie?token=dood-token&expires=12345";
        java.util.Map<String, String> doodHeaders = new java.util.HashMap<>();
        doodHeaders.put("Referer", doodReferer);
        doodHeaders.put("Sec-Fetch-Dest", "video");
        check("Dood token URL from trusted video request is eligible",
            Sniffer.isOpaquePlayerVideoRequest(doodCdn, doodHeaders), true);
        Sniffer doodRequest = new Sniffer(generation -> { }, generation -> { });
        doodRequest.page(doodReferer);
        doodRequest.request(doodCdn, doodHeaders);
        Handler.drain();
        Sniffer.Hit doodHit = doodRequest.best();
        check("Dood opaque CDN request reaches Sniffer", doodHit == null ? null : doodHit.url, doodCdn);
        check("Dood opaque request is typed as MP4", doodHit == null ? null : doodHit.mp4, true);
        check("Dood browser headers are kept", doodHit == null ? null : doodHit.headers.get("Referer"), doodReferer);

        String luluCdn = "https://media.example/lulu/opaque.mp4?token=lulu-token";
        java.util.Map<String, String> luluRangeHeaders = new java.util.HashMap<>();
        luluRangeHeaders.put("Referer", "https://luluvdo.com/e/filecode");
        luluRangeHeaders.put("Range", "bytes=0-");
        check("Lulu token URL with Range is eligible",
            Sniffer.isOpaquePlayerVideoRequest(luluCdn, luluRangeHeaders), true);
        check("unrelated Referer cannot activate opaque media detection",
            Sniffer.isOpaquePlayerVideoRequest(doodCdn,
                java.util.Collections.singletonMap("Referer", "https://unrelated.example/watch")), false);
        check("token alone is not enough without video/range headers",
            Sniffer.isOpaquePlayerVideoRequest(doodCdn,
                java.util.Collections.singletonMap("Referer", doodReferer)), false);
        java.util.Map<String, String> acceptVideoHeaders = new java.util.HashMap<>();
        acceptVideoHeaders.put("Referer", doodReferer);
        acceptVideoHeaders.put("Accept", "video/mp4,*/*");
        check("video Accept header can identify the tokenized player request",
            Sniffer.isOpaquePlayerVideoRequest(doodCdn, acceptVideoHeaders), true);
        check("video request without token is not treated as opaque MP4",
            Sniffer.isOpaquePlayerVideoRequest("https://cdn-video.example/opaque/movie",
                doodHeaders), false);

        Sniffer typedHtml5 = new Sniffer(generation -> { }, generation -> { });
        String explicitMp4 = "https://cdn-video.example/direct/file?token=explicit";
        typedHtml5.page(doodReferer);
        typedHtml5.html5(explicitMp4, doodHeaders, true);
        Handler.drain();
        check("explicit HTML5 video/mp4 type survives an opaque URL",
            typedHtml5.best() == null ? null : typedHtml5.best().mp4, true);

        System.out.println(failures == 0 ? "all media host handoff expectations pass" : failures + " media expectation(s) failed");
        if (failures > 0) System.exit(1);
    }
}
