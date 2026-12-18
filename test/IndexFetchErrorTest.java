package me.champdev.weblock;

import java.io.IOException;
import java.net.ConnectException;
import java.net.UnknownHostException;
import java.net.SocketTimeoutException;
import javax.net.ssl.SSLHandshakeException;

public final class IndexFetchErrorTest {
    private static int failures;

    private static void check(String name, Object actual, Object expected) {
        if (!String.valueOf(actual).equals(String.valueOf(expected))) {
            failures++;
            System.out.println("FAIL " + name + ": got " + actual + " want " + expected);
        }
    }

    public static void main(String[] args) {
        check("DNS diagnosis", IndexFetchError.from(new UnknownHostException("no such host"), "langsung", "index.example").kind,
            IndexFetchError.Kind.DNS);
        check("timeout diagnosis", IndexFetchError.from(new SocketTimeoutException("read timed out"), "WARP", "index.example").kind,
            IndexFetchError.Kind.TIMEOUT);
        check("TLS diagnosis", IndexFetchError.from(new SSLHandshakeException("bad certificate"), "langsung", "index.example").kind,
            IndexFetchError.Kind.TLS);
        check("WARP local proxy diagnosis", IndexFetchError.from(new ConnectException("connection refused 127.0.0.1"), "WARP", "index.example").kind,
            IndexFetchError.Kind.WARP);
        check("WARP CONNECT 502 detected",
            IndexFetchError.isWarpTransportFailure(new IOException("Unable to tunnel through proxy. Proxy returns \"HTTP/1.1 502 Bad Gateway\"")),
            true);
        check("WARP CONNECT bad gateway detected",
            IndexFetchError.isWarpTransportFailure(new IOException("proxy returns 502 Bad Gateway")),
            true);
        check("origin HTTP 502 is not a WARP transport failure",
            IndexFetchError.isWarpTransportFailure(new IOException("HTTP 502 Bad Gateway from origin server")),
            false);
        check("marked local proxy 502 triggers fallback",
            IndexFetchError.isWarpProxyFailureResponse(502, "transport"), true);
        check("unmarked origin 502 does not trigger fallback",
            IndexFetchError.isWarpProxyFailureResponse(502, null), false);
        check("non-502 marker does not trigger fallback",
            IndexFetchError.isWarpProxyFailureResponse(503, "transport"), false);
        check("private destination diagnosis", IndexFetchError.from(new SecurityException("Local or reserved network destinations are blocked"), "langsung", "index.example").kind,
            IndexFetchError.Kind.BLOCKED);

        IndexFetchError notFound = IndexFetchError.http(404, "Not Found", "langsung", "index.example");
        IndexFetchError serverError = IndexFetchError.http(503, "Service Unavailable", "WARP", "index.example");
        check("HTTP 404 status retained", notFound.httpStatus, 404);
        check("HTTP 404 diagnostic has route", notFound.userMessage().contains("langsung"), true);
        check("HTTP 404 diagnostic names status", notFound.userMessage().contains("404"), true);
        check("HTTP 5xx status retained", serverError.httpStatus, 503);
        check("HTTP 5xx diagnostic names WARP", serverError.userMessage().contains("WARP"), true);
        check("redirect diagnosis", IndexFetchError.redirect("HTTPS downgrade", "langsung", "index.example").kind,
            IndexFetchError.Kind.REDIRECT);
        check("invalid JSON diagnosis", IndexFetchError.parse("INVALID_JSON", "bad JSON", "index.example").kind,
            IndexFetchError.Kind.INVALID_JSON);
        check("empty list diagnosis", IndexFetchError.parse("EMPTY_SOURCES", "no sources", "index.example").kind,
            IndexFetchError.Kind.EMPTY_SOURCES);

        System.out.println(failures == 0 ? "all index fetch diagnostic expectations pass" : failures + " FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }
}
