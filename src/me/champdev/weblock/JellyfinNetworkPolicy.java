package me.champdev.weblock;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.LinkProperties;
import android.net.RouteInfo;

import java.net.InetAddress;
import java.net.URL;
import java.net.NetworkInterface;
import java.net.InterfaceAddress;
import java.util.Collections;

/**
 * Jellyfin is the sole permitted LAN client. Requests are allowed only when
 * the active transport is Wi-Fi and the configured server resolves into a
 * directly connected (non-default) subnet on that Wi-Fi network.
 */
final class JellyfinNetworkPolicy {
    private JellyfinNetworkPolicy() { }

    static void validate(Context context, String address) throws Exception {
        if (address == null || address.trim().isEmpty()) throw new SecurityException("Jellyfin server address is missing");
        validate(context, new URL(address));
    }

    static void validate(Context context, URL url) throws Exception {
        if (url == null || (!"http".equalsIgnoreCase(url.getProtocol()) && !"https".equalsIgnoreCase(url.getProtocol()))
                || url.getHost() == null || url.getHost().trim().isEmpty() || url.getUserInfo() != null
                || url.toExternalForm().length() > 8192)
            throw new SecurityException("Invalid Jellyfin server URL");

        ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) throw new SecurityException("Wi-Fi network state is unavailable");

        if (android.os.Build.VERSION.SDK_INT >= 23) {
            Network active = cm.getActiveNetwork();
            NetworkCapabilities caps = active == null ? null : cm.getNetworkCapabilities(active);
            if (caps == null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))
                throw new SecurityException("Jellyfin is available only while connected to the same Wi-Fi network");
            // Resolve on the exact active Wi-Fi network that will carry the request.
            // This avoids validating a public/default-network DNS answer and then
            // opening the connection on a different network with another DNS answer.
            InetAddress[] addresses = active.getAllByName(url.getHost());
            if (addresses.length == 0) throw new SecurityException("Jellyfin server did not resolve on Wi-Fi");
            LinkProperties links = cm.getLinkProperties(active);
            if (links == null) throw new SecurityException("Wi-Fi route information is unavailable");
            for (InetAddress target : addresses) {
                requireLocalAddress(target);
                boolean onWifiSubnet = false;
                for (RouteInfo route : links.getRoutes()) {
                    if (route != null && !route.isDefaultRoute() && route.getDestination() != null
                            && route.getDestination().contains(target)) {
                        onWifiSubnet = true;
                        break;
                    }
                }
                if (!onWifiSubnet)
                    throw new SecurityException("Jellyfin server is not on the connected Wi-Fi subnet");
            }
            return;
        }

        NetworkInfo active = cm.getActiveNetworkInfo();
        if (active == null || !active.isConnected() || active.getType() != ConnectivityManager.TYPE_WIFI)
            throw new SecurityException("Jellyfin is available only while connected to the same Wi-Fi network");
        InetAddress[] addresses = InetAddress.getAllByName(url.getHost());
        if (addresses.length == 0) throw new SecurityException("Jellyfin server did not resolve");
        for (InetAddress target : addresses) {
            requireLocalAddress(target);
            boolean onWifiSubnet = false;
            for (NetworkInterface networkInterface : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!networkInterface.isUp() || networkInterface.isLoopback()) continue;
                for (InterfaceAddress iface : networkInterface.getInterfaceAddresses()) {
                    InetAddress local = iface.getAddress();
                    if (local != null && sameSubnet(local, target, iface.getNetworkPrefixLength())) {
                        onWifiSubnet = true;
                        break;
                    }
                }
                if (onWifiSubnet) break;
            }
            if (!onWifiSubnet) throw new SecurityException("Jellyfin server is not on the connected Wi-Fi subnet");
        }
    }

    /** Open the validated endpoint on the active Wi-Fi network, not an implicit default route. */
    static java.net.HttpURLConnection openConnection(Context context, URL url) throws Exception {
        validate(context, url);
        if (android.os.Build.VERSION.SDK_INT >= 23) {
            ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
            Network active = cm == null ? null : cm.getActiveNetwork();
            NetworkCapabilities caps = active == null ? null : cm.getNetworkCapabilities(active);
            if (caps == null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))
                throw new SecurityException("Jellyfin is available only while connected to the same Wi-Fi network");
            return (java.net.HttpURLConnection) active.openConnection(url);
        }
        return (java.net.HttpURLConnection) url.openConnection();
    }

    /** Allows the generic image loader to use only the already configured Jellyfin origin on the active Wi-Fi. */
    static void validateConfiguredMedia(Context context, URL media) throws Exception {
        android.content.SharedPreferences prefs = context.getSharedPreferences("jellyfin", Context.MODE_PRIVATE);
        String configured = prefs.getString("server", "");
        if (configured == null || configured.trim().isEmpty())
            throw new SecurityException("No Jellyfin server is configured");
        validateMedia(context, configured, media.toExternalForm());
    }

    static void validateMedia(Context context, String serverAddress, String mediaAddress) throws Exception {
        validate(context, serverAddress);
        URL server = new URL(serverAddress);
        URL media = new URL(mediaAddress);
        validate(context, media);
        int serverPort = server.getPort() >= 0 ? server.getPort() : ("https".equalsIgnoreCase(server.getProtocol()) ? 443 : 80);
        int mediaPort = media.getPort() >= 0 ? media.getPort() : ("https".equalsIgnoreCase(media.getProtocol()) ? 443 : 80);
        // Match the complete origin, not merely host and port. An HTTPS server
        // configured on a non-standard port must not accept an HTTP media URL on
        // that same port (a protocol downgrade that a port-only check would miss).
        if (!server.getProtocol().equalsIgnoreCase(media.getProtocol())
                || !server.getHost().equalsIgnoreCase(media.getHost()) || serverPort != mediaPort)
            throw new SecurityException("Jellyfin media and subtitle URLs must stay on the configured server origin");
    }

    private static void requireLocalAddress(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isMulticastAddress()
                || !(address.isSiteLocalAddress() || address.isLinkLocalAddress()))
            throw new SecurityException("Jellyfin server must use a private address on the local Wi-Fi network");
    }

    private static boolean sameSubnet(InetAddress local, InetAddress remote, short prefix) {
        byte[] a = local.getAddress(), b = remote.getAddress();
        if (a.length != b.length || prefix < 0 || prefix > a.length * 8) return false;
        int full = prefix / 8, remainder = prefix % 8;
        for (int i = 0; i < full; i++) if (a[i] != b[i]) return false;
        if (remainder > 0) {
            int mask = (0xff << (8 - remainder)) & 0xff;
            if (((a[full] & 0xff) & mask) != ((b[full] & 0xff) & mask)) return false;
        }
        return true;
    }
}
