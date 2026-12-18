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

    private static void allowedWarp(String name, String value) throws Exception {
        try { NuvioNetworkGuard.validateForWarp(new URL(value), true); System.out.println("ok " + name); }
        catch (Exception error) { failures++; System.out.println("FAIL " + name + ": " + error.getMessage()); }
    }

    private static void blockedWarp(String name, String value) throws Exception {
        try { NuvioNetworkGuard.validateForWarp(new URL(value)); failures++; System.out.println("FAIL " + name + ": destination was allowed"); }
        catch (SecurityException expected) { System.out.println("ok " + name); }
    }

    private static void allowedThroughTunnelDns(String name, String value) throws Exception {
        try {
            NuvioNetworkGuard.validateForWarp(new URL(value), true);
            System.out.println("ok " + name);
        } catch (Exception error) {
            failures++;
            System.out.println("FAIL " + name + ": " + error.getMessage());
        }
    }

    private static void blockedThroughTunnelDns(String name, String value) throws Exception {
        try {
            NuvioNetworkGuard.validateForWarp(new URL(value), true);
            failures++;
            System.out.println("FAIL " + name + ": destination was allowed");
        } catch (SecurityException expected) {
            System.out.println("ok " + name);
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
        NuvioNetworkGuard.setWarpDnsResolver(host -> new NuvioNetworkGuard.WarpDnsResult(
            new java.net.InetAddress[]{java.net.InetAddress.getByName("93.184.216.34")}, 60));
        allowedWarp("public GitHub index host resolves through tunnel DNS", "https://raw.githubusercontent.com/AnantPlay/index/main/index.json");
        blockedWarp("private destinations remain blocked through WARP", "http://192.168.1.1/");
        blockedWarp("local names remain blocked through WARP", "https://router.local/");
        blockedWarp("other hosts still require public DNS validation", "https://example.invalid/");
        NuvioNetworkGuard.setWarpDnsResolver(host -> new NuvioNetworkGuard.WarpDnsResult(
            new java.net.InetAddress[]{java.net.InetAddress.getByName("93.184.216.34")}, 60));
        allowedThroughTunnelDns("public IPTV hostname can use WARP tunnel DNS", "https://iptv-stream.example.net/live.m3u8");
        NuvioNetworkGuard.setWarpDnsResolver(host -> new NuvioNetworkGuard.WarpDnsResult(
            new java.net.InetAddress[]{java.net.InetAddress.getByName("192.168.1.20")}, 60));
        blockedThroughTunnelDns("private address returned by WARP DNS remains blocked", "https://rebound-stream.example.net/live.m3u8");
        NuvioNetworkGuard.setWarpDnsResolver(host -> new NuvioNetworkGuard.WarpDnsResult(
            new java.net.InetAddress[]{java.net.InetAddress.getByName("fd00::20")}, 60));
        blockedThroughTunnelDns("IPv6 ULA returned by WARP DNS remains blocked", "https://private-v6.example.net/live.m3u8");
        NuvioNetworkGuard.setWarpDnsResolver(null);
        blockedThroughTunnelDns("tunnel DNS unavailable fails closed", "https://unresolved-stream.example.net/live.m3u8");
        allowed("public IPv6 literal", "https://[2001:4860:4860::8888]/");
        if (failures != 0) throw new AssertionError(failures + " network guard tests failed");
        System.out.println("all network guard tests pass");
    }
}
