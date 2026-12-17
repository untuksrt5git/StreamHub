package me.champdev.weblock;

import java.net.URL;

public final class NuvioNetworkGuardTest {
    private static int failures;

    private static void blocked(String name, String value) throws Exception {
        try {
            NuvioNetworkGuard.validate(new URL(value));
            failures++;
            System.out.println("FAIL " + name + ": destination was allowed");
        } catch (SecurityException expected) {
            System.out.println("ok " + name);
        }
    }

    private static void allowed(String name, String value) throws Exception {
        try {
            NuvioNetworkGuard.validate(new URL(value));
            System.out.println("ok " + name);
        } catch (Exception error) {
            failures++;
            System.out.println("FAIL " + name + ": " + error.getMessage());
        }
    }

    private static void blockedPlayback(String name, String value, boolean grant, boolean lanOrigin) throws Exception {
        try {
            MediaPlaybackNetworkPolicy.validate(new URL(value), grant, lanOrigin);
            failures++;
            System.out.println("FAIL " + name + ": destination was allowed");
        } catch (SecurityException expected) {
            System.out.println("ok " + name);
        }
    }

    private static void allowedPlayback(String name, String value, boolean grant, boolean lanOrigin) throws Exception {
        try {
            MediaPlaybackNetworkPolicy.validate(new URL(value), grant, lanOrigin);
            System.out.println("ok " + name);
        } catch (Exception error) {
            failures++;
            System.out.println("FAIL " + name + ": " + error.getMessage());
        }
    }

    public static void main(String[] args) throws Exception {
        blocked("IPv4 loopback", "http://127.0.0.1/");
        blocked("IPv4 shortened loopback notation", "http://127.1/");
        blocked("IPv4 integer loopback notation", "http://2130706433/");
        blocked("IPv4 hexadecimal loopback notation", "http://0x7f000001/");
        blocked("IPv4 octal loopback notation", "http://0177.0.0.1/");
        blocked("RFC1918 private address", "http://192.168.1.1/");
        blocked("shared address space", "http://100.64.0.1/");
        blocked("link local", "http://169.254.1.1/");
        blocked("documentation address", "http://192.0.2.1/");
        blocked("IETF special-use address", "http://192.0.0.8/");
        blocked("IETF protocol assignment network", "http://192.0.0.9/");
        allowed("adjacent public IPv4 range", "https://192.0.1.1/");
        blocked("deprecated 6to4 relay", "http://192.88.99.1/");
        blocked("AS112 IPv4 anycast 1", "http://192.31.196.1/");
        blocked("AS112 IPv4 anycast 2", "http://192.52.193.1/");
        blocked("AS112 IPv4 anycast 3", "http://192.175.48.1/");
        blocked("benchmarking network", "http://198.19.0.1/");
        blocked("TEST-NET-2 documentation", "http://198.51.100.1/");
        blocked("TEST-NET-3 documentation", "http://203.0.113.1/");
        blocked("reserved IPv4", "http://240.0.0.1/");
        blocked("IPv6 loopback", "http://[::1]/");
        blocked("IPv6 unique local", "http://[fc00::1]/");
        blocked("IPv6 scoped link-local", "http://[fe80::1%25lo]/");
        blocked("IPv6 scoped global literal", "http://[2001:4860:4860::8888%25lo]/");
        blocked("IPv6 documentation", "http://[2001:db8::1]/");
        blocked("IPv6 documentation allocation", "http://[3fff::1]/");
        blocked("IPv6 Teredo", "http://[2001::1]/");
        blocked("IPv6 IETF special-purpose range", "http://[2001:1::1]/");
        blocked("IPv6 benchmarking range", "http://[2001:2::1]/");
        blocked("IPv6 ORCHID range", "http://[2001:10::1]/");
        blocked("IPv6 6to4", "http://[2002::1]/");
        blocked("IPv6 SRv6 special-purpose range", "http://[5f00::1]/");
        blocked("IPv6 AS112 special-purpose range", "http://[2620:4f:8000::1]/");
        blocked("IPv6 non-global mapped range", "http://[::ffff:127.0.0.1]/");
        blocked("localhost name", "http://printer.localhost/");
        blocked("localdomain suffix", "http://printer.localdomain/");
        blocked("internal suffix", "http://nas.internal/");
        blocked("LAN suffix", "http://media.lan/");
        blocked("home.arpa suffix", "http://router.home.arpa/");
        blocked("onion suffix", "http://hidden.onion/");
        blocked("absolute localhost name", "http://localhost./");
        blocked("mixed-case local suffix with terminal dot", "http://printer.LOCAL./");
        blocked("reserved test suffix", "http://provider.test/");
        blocked("reserved invalid suffix", "http://provider.invalid/");
        blocked("URL credentials", "https://user:pass@example.com/");
        blocked("non HTTP scheme", "file:///etc/passwd");
        StringBuilder oversizedUrl = new StringBuilder("https://example.com/");
        for (int i = 0; i < 8200; i++) oversizedUrl.append('a');
        blocked("oversized URL", oversizedUrl.toString());
        allowed("public IPv4 literal", "https://8.8.8.8/");
        allowed("public IPv6 literal", "https://[2001:4860:4860::8888]/");

        // A saved user playlist is the only source identity allowed to issue an IPTV playback grant.
        java.util.List<String> savedPlaylists = java.util.Arrays.asList("https://my-playlist.example/list.m3u");
        if (!MediaPlaybackNetworkPolicy.isTrustedPlaylist("https://my-playlist.example/list.m3u", savedPlaylists)) {
            failures++; System.out.println("FAIL saved user playlist was not trusted");
        } else System.out.println("ok saved user playlist is trusted");
        if (MediaPlaybackNetworkPolicy.isTrustedPlaylist("https://builtin.example/list.m3u", savedPlaylists)) {
            failures++; System.out.println("FAIL built-in playlist was trusted");
        } else System.out.println("ok built-in playlist is not trusted");
        if (MediaPlaybackNetworkPolicy.isTrustedPlaylist("", savedPlaylists)) {
            failures++; System.out.println("FAIL empty playlist identity was trusted");
        } else System.out.println("ok empty playlist identity is not trusted");

        String userGrant = MediaPlaybackNetworkPolicy.issueIptvToken(
            "https://my-playlist.example/list.m3u", "http://192.168.1.20/live.m3u8", savedPlaylists);
        if (userGrant == null || !MediaPlaybackNetworkPolicy.consumeIptvToken(
                userGrant, "http://192.168.1.20/live.m3u8", savedPlaylists)) {
            failures++; System.out.println("FAIL saved-playlist one-shot grant did not validate");
        } else System.out.println("ok saved-playlist one-shot grant validates");
        if (MediaPlaybackNetworkPolicy.consumeIptvToken(
                userGrant, "http://192.168.1.20/live.m3u8", savedPlaylists)) {
            failures++; System.out.println("FAIL one-shot grant was reusable");
        } else System.out.println("ok one-shot grant cannot be reused");
        if (MediaPlaybackNetworkPolicy.issueIptvToken(
                "https://builtin.example/list.m3u", "http://192.168.1.20/live.m3u8", savedPlaylists) != null) {
            failures++; System.out.println("FAIL built-in playlist obtained a LAN grant");
        } else System.out.println("ok built-in playlist cannot obtain a LAN grant");
        String changedUrlGrant = MediaPlaybackNetworkPolicy.issueIptvToken(
            "https://my-playlist.example/list.m3u", "http://192.168.1.20/live.m3u8", savedPlaylists);
        if (MediaPlaybackNetworkPolicy.consumeIptvToken(
                changedUrlGrant, "http://192.168.1.21/other.m3u8", savedPlaylists)) {
            failures++; System.out.println("FAIL grant accepted a different playback URL");
        } else System.out.println("ok grant is bound to its original playback URL");

        allowedPlayback("public IPTV stream remains public", "https://8.8.8.8/live.m3u8", true, false);
        blockedPlayback("generic player cannot play LAN", "http://192.168.1.20/live.m3u8", false, false);
        blockedPlayback("Nuvio scraper remains blocked from LAN", "http://192.168.1.20/manifest.json", false, false);
        blockedPlayback("public source redirect to LAN is blocked", "http://192.168.1.20/redirected.m3u8", true, false);
        allowedPlayback("saved user playlist LAN stream is allowed", "http://192.168.1.20/live.m3u8", true, true);
        allowedPlayback("saved playlist LAN redirect stays in LAN policy", "http://10.0.0.8/next.m3u8", true, true);
        allowedPlayback("Stalker temporary LAN stream from saved user playlist", "http://172.16.0.8/stalker.php", true, true);
        blockedPlayback("Stalker temporary URL without saved-playlist grant is blocked", "http://172.16.0.8/stalker.php", false, false);

        if (failures != 0) throw new AssertionError(failures + " network guard tests failed");
        System.out.println("all network guard tests pass");
    }
}
