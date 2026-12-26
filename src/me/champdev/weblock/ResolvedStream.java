package me.champdev.weblock;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Immutable, provider-neutral description of a media candidate discovered by StreamHub.
 *
 * This is an adapter-layer model only: creating it never changes discovery, request headers,
 * candidate ranking, or the existing PlayerActivity handoff.
 */
final class ResolvedStream {
    enum Protocol { HLS, DASH, MP4, FLV, UNKNOWN }

    final String url;
    final String mimeType;
    final Protocol protocol;
    final String sourceFrame;
    final String sourcePage;
    final Map<String, String> requestHeaders;
    final String discoveryMethod;
    final long discoveredAt;

    ResolvedStream(String url, String mimeType, Protocol protocol,
                   String sourceFrame, String sourcePage,
                   Map<String, String> requestHeaders,
                   String discoveryMethod, long discoveredAt) {
        if (url == null || url.trim().isEmpty()) throw new IllegalArgumentException("url is required");
        this.url = url;
        this.mimeType = emptyToNull(mimeType);
        this.protocol = protocol == null ? Protocol.UNKNOWN : protocol;
        this.sourceFrame = emptyToNull(sourceFrame);
        this.sourcePage = emptyToNull(sourcePage);
        this.requestHeaders = requestHeaders == null || requestHeaders.isEmpty()
            ? Collections.emptyMap()
            : Collections.unmodifiableMap(new LinkedHashMap<>(requestHeaders));
        this.discoveryMethod = emptyToNull(discoveryMethod);
        this.discoveredAt = discoveredAt > 0 ? discoveredAt : System.currentTimeMillis();
    }

    /** Converts a legacy Sniffer.Hit without changing its URL or its selected headers. */
    static ResolvedStream fromSnifferHit(Sniffer.Hit hit, String sourcePage, String sourceFrame) {
        if (hit == null) return null;
        String path = Sniffer.path(hit.url);
        Protocol protocol;
        String mime;
        if (hit.dash || path.endsWith(".mpd")) {
            protocol = Protocol.DASH;
            mime = "application/dash+xml";
        } else if (hit.mp4 || Sniffer.isMp4(hit.url)) {
            protocol = Protocol.MP4;
            mime = "video/mp4";
        } else if (path.endsWith(".flv")) {
            protocol = Protocol.FLV;
            mime = "video/x-flv";
        } else if (path.endsWith(".m3u8") || path.endsWith("/master.txt") || path.endsWith("master.txt")) {
            protocol = Protocol.HLS;
            mime = "application/vnd.apple.mpegurl";
        } else {
            protocol = Protocol.UNKNOWN;
            mime = null;
        }
        return new ResolvedStream(hit.url, mime, protocol, sourceFrame, sourcePage,
            hit.headers, "SNIFFER_HIT", System.currentTimeMillis());
    }

    private static String emptyToNull(String value) {
        return value == null || value.trim().isEmpty() ? null : value;
    }
}
