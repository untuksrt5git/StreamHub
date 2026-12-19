package me.champdev.weblock;

import java.io.IOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketException;
import java.net.UnknownHostException;
import java.net.SocketTimeoutException;
import javax.net.ssl.SSLException;

/** Typed, user-safe diagnostics for source-index transport and document failures. */
final class IndexFetchError extends IOException {
    enum Kind {
        DNS, TIMEOUT, TLS, HTTP, REDIRECT, BLOCKED, WARP, NETWORK,
        EMPTY_RESPONSE, INVALID_JSON, MISSING_SOURCES, EMPTY_SOURCES, STORAGE
    }

    final Kind kind;
    final int httpStatus;
    final String route;
    final String host;

    private IndexFetchError(Kind kind, String detail, int httpStatus, String route, String host, Throwable cause) {
        super(detail == null ? "" : detail, cause);
        this.kind = kind;
        this.httpStatus = httpStatus;
        this.route = route == null || route.isEmpty() ? "unknown route" : route;
        this.host = host == null ? "" : host;
    }

    /**
     * Detect local WARP transport failures without treating an ordinary HTTP
     * 502 returned by a remote origin as a proxy failure.
     */
    static boolean isWarpTransportFailure(Throwable error) {
        Throwable current = error;
        while (current != null) {
            if (current instanceof ConnectException || current instanceof NoRouteToHostException) return true;
            String message = String.valueOf(current.getMessage()).toLowerCase(java.util.Locale.ROOT);
            if (current instanceof SocketException
                    && (message.contains("unreachable") || message.contains("refused")
                        || message.contains("failed to connect"))) return true;
            boolean proxyTunnel = message.contains("unable to tunnel through proxy")
                || message.contains("proxy returns")
                || (message.contains("tunnel") && message.contains("proxy"));
            if (proxyTunnel && (message.contains("502") || message.contains("bad gateway"))) return true;
            current = current.getCause();
        }
        return false;
    }

    /** The local helper sets this marker only for its own outbound transport errors. */
    static boolean isWarpProxyFailureResponse(int status, String marker) {
        return status == 502 && "transport".equalsIgnoreCase(marker == null ? "" : marker.trim());
    }

    static IndexFetchError from(Throwable error, String route, String host) {
        if (error instanceof IndexFetchError) return (IndexFetchError) error;
        Throwable current = error;
        while (current != null) {
            if (current instanceof UnknownHostException) {
                return new IndexFetchError(Kind.DNS, "DNS lookup failed", 0, route, host, error);
            }
            if (current instanceof SocketTimeoutException) {
                return new IndexFetchError(Kind.TIMEOUT, "Connection timed out", 0, route, host, error);
            }
            if (current instanceof SSLException) {
                return new IndexFetchError(Kind.TLS, "TLS handshake or certificate validation failed", 0, route, host, error);
            }
            if (current instanceof SecurityException) {
                String message = String.valueOf(current.getMessage()).toLowerCase(java.util.Locale.ROOT);
                if (message.contains("did not resolve") || message.contains("host did not resolve")) {
                    return new IndexFetchError(Kind.DNS, "DNS lookup failed", 0, route, host, error);
                }
                return new IndexFetchError(Kind.BLOCKED, "Destination rejected by the network safety guard", 0, route, host, error);
            }
            current = current.getCause();
        }

        String message = String.valueOf(error == null ? "" : error.getMessage()).toLowerCase(java.util.Locale.ROOT);
        if ("WARP".equals(route) && (isWarpTransportFailure(error)
                || message.contains("127.0.0.1") || message.contains("connection refused"))) {
            return new IndexFetchError(Kind.WARP, "WARP local proxy connection failed", 0, route, host, error);
        }
        return new IndexFetchError(Kind.NETWORK, "Network connection failed", 0, route, host, error);
    }

    static IndexFetchError http(int status, String reason, String route, String host) {
        String detail = "HTTP " + status + (reason == null || reason.trim().isEmpty() ? "" : " " + reason.trim());
        return new IndexFetchError(Kind.HTTP, detail, status, route, host, null);
    }

    static IndexFetchError redirect(String detail, String route, String host) {
        return new IndexFetchError(Kind.REDIRECT, detail, 0, route, host, null);
    }

    static IndexFetchError parse(String code, String detail, String host) {
        Kind kind;
        if ("EMPTY_RESPONSE".equals(code)) kind = Kind.EMPTY_RESPONSE;
        else if ("MISSING_SOURCES".equals(code)) kind = Kind.MISSING_SOURCES;
        else if ("EMPTY_SOURCES".equals(code)) kind = Kind.EMPTY_SOURCES;
        else kind = Kind.INVALID_JSON;
        return new IndexFetchError(kind, detail, 0, "downloaded response", host, null);
    }

    static IndexFetchError storage(Throwable cause, String host) {
        return new IndexFetchError(Kind.STORAGE, "Could not safely replace the cached index file", 0, "local storage", host, cause);
    }

    String userMessage() {
        String where = host.isEmpty() ? "" : " (" + host + ")";
        String via = " melalui " + route;
        switch (kind) {
            case DNS: return "Gagal mengambil indeks" + where + ": DNS tidak dapat menemukan server." + via;
            case TIMEOUT: return "Gagal mengambil indeks" + where + ": koneksi timeout." + via;
            case TLS: return "Gagal mengambil indeks" + where + ": negosiasi TLS/sertifikat gagal." + via;
            case HTTP: return "Gagal mengambil indeks" + where + ": " + getMessage() + "." + via;
            case REDIRECT: return "Gagal mengambil indeks" + where + ": redirect ditolak (" + getMessage() + ")." + via;
            case BLOCKED: return "Gagal mengambil indeks" + where + ": tujuan diblokir oleh pengaman jaringan." + via;
            case WARP: return "Gagal mengambil indeks" + where + ": proxy WARP lokal tidak dapat dijangkau.";
            case EMPTY_RESPONSE: return "Gagal membaca indeks" + where + ": server mengirim respons kosong.";
            case INVALID_JSON: return "Gagal membaca indeks" + where + ": JSON tidak valid.";
            case MISSING_SOURCES: return "Gagal membaca indeks" + where + ": properti sources tidak ada atau bukan array.";
            case EMPTY_SOURCES: return "Gagal membaca indeks" + where + ": tidak ada entri sumber HTTP/HTTPS yang valid.";
            case STORAGE: return "Gagal menyimpan indeks" + where + ": file cache lokal tidak dapat diganti dengan aman.";
            default: return "Gagal mengambil indeks" + where + ": jaringan tidak dapat dijangkau." + via;
        }
    }
}
