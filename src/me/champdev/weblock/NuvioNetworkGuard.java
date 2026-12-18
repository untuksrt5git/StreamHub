package me.champdev.weblock;

import java.net.InetAddress;
import java.net.URL;
import java.net.UnknownHostException;

/** Blocks scraper/repository requests to loopback, private, link-local and reserved destinations. */
final class NuvioNetworkGuard {
    private NuvioNetworkGuard() { }

    /** A DNS answer resolved through the active WARP tunnel. */
    static final class WarpDnsResult {
        final InetAddress[] addresses;
        final long ttlSeconds;
        WarpDnsResult(InetAddress[] addresses, long ttlSeconds) {
            this.addresses = addresses == null ? new InetAddress[0] : addresses.clone();
            this.ttlSeconds = ttlSeconds;
        }
    }

    interface WarpDnsResolver {
        WarpDnsResult resolve(String host) throws Exception;
    }

    private static volatile WarpDnsResolver warpDnsResolver;
    private static final Object WARP_DNS_LOCK = new Object();
    private static final java.util.LinkedHashMap<String, CachedWarpDns> WARP_DNS_CACHE = new java.util.LinkedHashMap<>();

    private static final class CachedWarpDns {
        final InetAddress[] addresses;
        final long expiresAt;
        CachedWarpDns(InetAddress[] addresses, long expiresAt) {
            this.addresses = addresses.clone();
            this.expiresAt = expiresAt;
        }
    }

    /** Installed only while the bundled WARP proxy is ready. Changing routes clears prior DNS answers. */
    static void setWarpDnsResolver(WarpDnsResolver resolver) {
        synchronized (WARP_DNS_LOCK) {
            warpDnsResolver = resolver;
            WARP_DNS_CACHE.clear();
        }
    }

    /**
     * Validate a destination before sending it through WARP. Device DNS is
     * preferred; only an UnknownHostException may fall back to DNS-over-HTTPS
     * through the local WARP proxy. A device-resolved private address remains
     * blocked and never gets a WARP retry.
     */
    static URL validateForWarp(URL url) throws Exception {
        return validateForWarp(url, false);
    }

    /** forceTunnelDns is used by deterministic tests to exercise the tunnel-DNS path. */
    static URL validateForWarp(URL url, boolean forceTunnelDns) throws Exception {
        URL checked = validateBasics(url);
        String host = checked.getHost();
        InetAddress[] addresses;
        if (isIpLiteral(host)) {
            try { addresses = InetAddress.getAllByName(host); }
            catch (UnknownHostException unresolved) {
                throw new SecurityException("URL IP destination is invalid", unresolved);
            }
        } else if (forceTunnelDns) {
            addresses = resolveWarpDns(host);
        } else {
            try {
                addresses = InetAddress.getAllByName(host);
            } catch (UnknownHostException unresolved) {
                addresses = resolveWarpDns(host);
            }
        }
        validateResolvedAddresses(addresses);
        return checked;
    }

    static URL validate(URL url) throws Exception {
        URL checked = validateBasics(url);
        final InetAddress[] addresses;
        try {
            addresses = InetAddress.getAllByName(checked.getHost());
        } catch (UnknownHostException invalidOrUnresolved) {
            // Fail closed for malformed numeric host encodings and unresolved names.
            throw new SecurityException("URL host did not resolve to a valid address", invalidOrUnresolved);
        }
        validateResolvedAddresses(addresses);
        return checked;
    }

    private static URL validateBasics(URL url) {
        if (url == null || (!"http".equalsIgnoreCase(url.getProtocol())
                && !"https".equalsIgnoreCase(url.getProtocol())))
            throw new SecurityException("Only HTTP/HTTPS URLs are allowed");
        if (url.toExternalForm().length() > 8192)
            throw new SecurityException("URL exceeds the 8 KB limit");
        if (url.getUserInfo() != null) throw new SecurityException("URL credentials are not allowed");
        String host = url.getHost();
        if (host == null || host.trim().isEmpty()) throw new SecurityException("URL host is missing");
        // IPv6 zone identifiers are meaningful only on the local machine and can
        // make a globally-looking literal refer to a scoped interface destination.
        if (host.indexOf('%') >= 0) throw new SecurityException("Scoped IP destinations are blocked");
        String name = host.toLowerCase(java.util.Locale.ROOT);
        // DNS treats a terminal dot as the absolute form of the same name.
        while (name.endsWith(".")) name = name.substring(0, name.length() - 1);
        if (isAmbiguousNumericHost(name))
            throw new SecurityException("Non-canonical numeric IP destinations are blocked");
        if (name.isEmpty() || "localhost".equals(name) || "local".equals(name) || name.endsWith(".localhost")
                || name.endsWith(".local") || name.endsWith(".localdomain") || name.endsWith(".internal")
                || name.endsWith(".lan") || name.endsWith(".home") || name.endsWith(".home.arpa")
                || name.endsWith(".test") || name.endsWith(".example") || name.endsWith(".invalid")
                || name.endsWith(".onion"))
            throw new SecurityException("Local or special-use network destinations are blocked");
        return url;
    }

    private static boolean isIpLiteral(String host) {
        return host.indexOf(':') >= 0 || host.matches("[0-9.]+");
    }

    private static void validateResolvedAddresses(InetAddress[] addresses) {
        if (addresses == null || addresses.length == 0)
            throw new SecurityException("URL host did not resolve");
        for (InetAddress address : addresses) {
            if (address == null || isNonPublic(address))
                throw new SecurityException("Local or reserved network destinations are blocked");
        }
    }

    private static InetAddress[] resolveWarpDns(String host) {
        String key = host.toLowerCase(java.util.Locale.ROOT);
        while (key.endsWith(".")) key = key.substring(0, key.length() - 1);
        WarpDnsResolver resolver;
        synchronized (WARP_DNS_LOCK) {
            long now = System.currentTimeMillis();
            CachedWarpDns cached = WARP_DNS_CACHE.get(key);
            if (cached != null && cached.expiresAt > now) return cached.addresses.clone();
            if (cached != null) WARP_DNS_CACHE.remove(key);
            resolver = warpDnsResolver;
        }
        if (resolver == null)
            throw new SecurityException("Device DNS failed and WARP DNS is unavailable");
        final WarpDnsResult result;
        try {
            result = resolver.resolve(key);
        } catch (Exception failure) {
            throw new SecurityException("Host could not be resolved through WARP DNS", failure);
        }
        if (result == null || result.addresses.length == 0)
            throw new SecurityException("Host has no public A/AAAA records through WARP DNS");
        // Validate before caching: private, loopback, link-local and reserved
        // results are never made eligible for the WARP proxy.
        validateResolvedAddresses(result.addresses);
        long ttl = Math.max(0L, Math.min(300L, result.ttlSeconds));
        if (ttl > 0) {
            synchronized (WARP_DNS_LOCK) {
                WARP_DNS_CACHE.put(key, new CachedWarpDns(result.addresses,
                    System.currentTimeMillis() + ttl * 1000L));
                while (WARP_DNS_CACHE.size() > 128) {
                    String eldest = WARP_DNS_CACHE.keySet().iterator().next();
                    WARP_DNS_CACHE.remove(eldest);
                }
            }
        }
        return result.addresses.clone();
    }

    // Browsers and URL parsers accept legacy IPv4 forms (octal, integer,
    // shortened dotted forms) that Java's InetAddress may interpret differently.
    // Only canonical four-octet decimal IPv4 literals are allowed through here.
    private static boolean isAmbiguousNumericHost(String host) {
        if (!host.matches("[0-9.]+")) return false;
        String[] parts = host.split("\\.", -1);
        if (parts.length != 4) return true;
        for (String part : parts) {
            if (part.isEmpty() || (part.length() > 1 && part.charAt(0) == '0')) return true;
            try {
                if (Integer.parseInt(part) > 255) return true;
            } catch (NumberFormatException invalid) {
                return true;
            }
        }
        return false;
    }

    private static boolean isNonPublic(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isMulticastAddress()) return true;
        byte[] b = address.getAddress();
        if (b.length == 4) {
            int a = b[0] & 255, second = b[1] & 255, third = b[2] & 255;
            if (a == 0 || a >= 224) return true; // "this" network, multicast and reserved
            if (a == 100 && second >= 64 && second <= 127) return true; // shared address space (100.64/10)
            if (a == 192 && second == 0 && third == 0) return true; // IETF protocol assignments (192.0.0/24)
            if (a == 192 && second == 0 && third == 2) return true; // TEST-NET-1 documentation
            if (a == 192 && second == 88 && third == 99) return true; // deprecated 6to4 relay anycast
            if (a == 192 && ((second == 31 && third == 196)
                    || (second == 52 && third == 193) || (second == 175 && third == 48)))
                return true; // AS112 special-purpose anycast ranges
            if (a == 198 && (second == 18 || second == 19 || (second == 51 && third == 100))) return true;
            if (a == 203 && second == 0 && third == 113) return true; // documentation
            return false;
        }
        if (b.length == 16) {
            int first = b[0] & 255, second = b[1] & 255;
            // Only global-unicast IPv6 (2000::/3) is eligible. This also blocks
            // IPv4-mapped, NAT64-local, ULA, link-local and other special-use ranges.
            if ((first & 0xe0) != 0x20) return true;
            if (first == 0x20 && second == 0x01 && (b[2] & 255) <= 0x01)
                return true; // IETF special-purpose assignments (2001::/23), including Teredo and benchmarking
            if (first == 0x20 && second == 0x01 && (b[2] & 255) == 0x0d && (b[3] & 255) == 0xb8)
                return true; // documentation prefix (2001:db8::/32)
            if (first == 0x20 && second == 0x02) return true; // 6to4 (2002::/16), may tunnel to private IPv4
            // IANA special-purpose ranges that sit inside 2000::/3 but are not
            // globally reachable: SRv6 SIDs and the Direct Delegation AS112 prefix.
            if (first == 0x5f && second == 0x00) return true; // SRv6 SIDs (5f00::/16)
            if (first == 0x26 && second == 0x20 && (b[2] & 255) == 0x00
                    && (b[3] & 255) == 0x4f && (b[4] & 255) == 0x80)
                return true; // Direct Delegation AS112 (2620:4f:8000::/48)
            if (first == 0x3f && (second & 0xf0) == 0xf0) return true; // IPv6 documentation prefix (3fff::/20)
        }
        return false;
    }
}
