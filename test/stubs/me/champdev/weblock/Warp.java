package me.champdev.weblock;

final class Warp {
    static int connectCalls;
    static java.net.Proxy proxyFor(String host) { return java.net.Proxy.NO_PROXY; }
    static java.net.HttpURLConnection connect(String url, java.net.Proxy proxy, int connectTimeout, int readTimeout)
            throws java.io.IOException {
        connectCalls++;
        throw new java.io.IOException("network is disabled in Sniffer unit tests");
    }
}
