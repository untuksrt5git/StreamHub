package me.champdev.weblock;

import java.net.InetAddress;
import java.net.URL;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Narrow LAN exception for playback launched from a playlist explicitly added by the user.
 * Scrapers, playlist downloads, subtitles and all generic player launches keep the public-only guard.
 */
final class MediaPlaybackNetworkPolicy {
    private static final long TOKEN_LIFETIME_MS = 60_000L;
    private static final Map<String, Grant> grants = new HashMap<>();

    private static final class Grant {
        final String playlist;
        final String url;
        final long issuedAt;
        Grant(String playlist, String url) {
            this.playlist = playlist;
            this.url = url;
            this.issuedAt = System.currentTimeMillis();
        }
    }

    private MediaPlaybackNetworkPolicy() { }

    static boolean isTrustedPlaylist(String playlist, List<String> savedPlaylists) {
        return playlist != null && !playlist.trim().isEmpty()
            && savedPlaylists != null && savedPlaylists.contains(playlist);
    }

    /** One-shot, URL-bound grant. It is issued only by Iptv.play after checking Iptv.mine(). */
    static synchronized String issueIptvToken(String playlist, String url, List<String> savedPlaylists) {
        if (!isTrustedPlaylist(playlist, savedPlaylists) || url == null || url.trim().isEmpty()) return null;
        String token = UUID.randomUUID().toString();
        grants.put(token, new Grant(playlist, url));
        return token;
    }

    /** Consume once; a copied/forged extra, changed URL, removed playlist or stale token gets no exception. */
    static synchronized boolean consumeIptvToken(String token, String url, List<String> savedPlaylists) {
        if (token == null || url == null) return false;
        Grant grant = grants.remove(token);
        return grant != null && grant.url.equals(url)
            && System.currentTimeMillis() - grant.issuedAt <= TOKEN_LIFETIME_MS
            && isTrustedPlaylist(grant.playlist, savedPlaylists);
    }

    static URL validate(URL url, boolean iptvGrant, boolean lanOrigin) throws Exception {
        if (iptvGrant && lanOrigin) {
            try {
                if (isApprovedLanTarget(url)) return url;
            } catch (SecurityException notAnApprovedLanTarget) {
                // Public destinations still pass the strict public-only policy below;
                // loopback, link-local and reserved destinations fail that policy.
            }
        }
        return NuvioNetworkGuard.validate(url);
    }

    /** True only for RFC1918 IPv4 or IPv6 ULA destinations; loopback/link-local/reserved stay blocked. */
    static boolean isApprovedLanTarget(URL url) throws Exception {
        if (url == null || (!"http".equalsIgnoreCase(url.getProtocol())
                && !"https".equalsIgnoreCase(url.getProtocol()))
                || url.toExternalForm().length() > 8192 || url.getUserInfo() != null)
            throw new SecurityException("Invalid LAN playback URL");
        String host = url.getHost();
        if (host == null || host.trim().isEmpty() || host.indexOf('%') >= 0)
            throw new SecurityException("Invalid LAN playback host");
        String name = host.toLowerCase(java.util.Locale.ROOT);
        while (name.endsWith(".")) name = name.substring(0, name.length() - 1);
        if (name.matches("[0-9.]+")) {
            String[] parts = name.split("\\.", -1);
            if (parts.length != 4) throw new SecurityException("Ambiguous numeric LAN host");
            for (String part : parts) {
                if (part.isEmpty() || (part.length() > 1 && part.charAt(0) == '0'))
                    throw new SecurityException("Ambiguous numeric LAN host");
                int octet;
                try { octet = Integer.parseInt(part); }
                catch (NumberFormatException bad) { throw new SecurityException("Invalid LAN IPv4 host"); }
                if (octet > 255) throw new SecurityException("Invalid LAN IPv4 host");
            }
        }
        InetAddress[] addresses;
        try { addresses = InetAddress.getAllByName(host); }
        catch (Exception unresolved) { throw new SecurityException("LAN host did not resolve", unresolved); }
        if (addresses.length == 0) throw new SecurityException("LAN host did not resolve");
        for (InetAddress address : addresses) {
            if (!isRfc1918OrUla(address))
                throw new SecurityException("LAN playback target is not an approved private address");
        }
        return true;
    }

    private static boolean isRfc1918OrUla(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress()
                || address.isLinkLocalAddress() || address.isMulticastAddress()) return false;
        byte[] b = address.getAddress();
        if (b.length == 4) {
            int a = b[0] & 255, second = b[1] & 255;
            return a == 10 || (a == 172 && second >= 16 && second <= 31)
                || (a == 192 && second == 168);
        }
        if (b.length == 16) return (b[0] & 0xfe) == 0xfc; // fc00::/7 ULA
        return false;
    }
}
