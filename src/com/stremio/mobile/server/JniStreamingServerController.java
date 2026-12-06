package com.stremio.mobile.server;

import android.content.Context;

import java.io.File;

/**
 * Thin JNI bridge to the embedded Stremio-compatible streaming server.
 * Native symbols intentionally keep the upstream package/class name.
 */
public final class JniStreamingServerController {
    static {
        System.loadLibrary("stream_server");
    }

    private JniStreamingServerController() { }

    private static native String startServerNative(Context context, String configDir, String cacheDir, int port);
    private static native void stopServerNative();
    private static native String getServerUrlNative();

    public static String start(Context context, int port) {
        Context app = context.getApplicationContext();
        File config = new File(app.getFilesDir(), "stream-server");
        File cache = new File(app.getCacheDir(), "stream-server");
        if (!config.exists() && !config.mkdirs()) {
            throw new IllegalStateException("Tidak dapat membuat direktori konfigurasi torrent.");
        }
        if (!cache.exists() && !cache.mkdirs()) {
            throw new IllegalStateException("Tidak dapat membuat direktori cache torrent.");
        }
        String url = startServerNative(app, config.getAbsolutePath(), cache.getAbsolutePath(), port);
        if (url == null || url.trim().isEmpty()) {
            throw new IllegalStateException("Mesin torrent lokal gagal dimulai.");
        }
        return url;
    }

    public static void stop() {
        stopServerNative();
    }

    public static String currentUrl() {
        return getServerUrlNative();
    }
}
