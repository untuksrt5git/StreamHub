package me.champdev.weblock;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

/** Keeps the app process important while the Gemini WebView Activity runs in background. */
public final class GeminiTranslationService extends Service {
    private static final String TAG = "StreamHubGeminiFlow";
    private static final String CHANNEL = "gemini_translation";
    private static final int NOTIFICATION_ID = 16;

    static void start(Context context) {
        try {
            Intent intent = new Intent(context, GeminiTranslationService.class);
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent);
            else context.startService(intent);
            Log.i(TAG, "stage=background_service_start_requested");
        } catch (RuntimeException e) {
            Log.w(TAG, "stage=background_service_start_unavailable", e);
        }
    }

    static void stop(Context context) {
        try { context.stopService(new Intent(context, GeminiTranslationService.class)); }
        catch (RuntimeException e) { Log.w(TAG, "stage=background_service_stop_failed", e); }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(new NotificationChannel(
                CHANNEL, "Terjemahan Gemini", NotificationManager.IMPORTANCE_LOW));
        }
        Intent openApp = new Intent(this, Home.class)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        PendingIntent content = PendingIntent.getActivity(this, 16, openApp,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
            ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        Notification notification = builder.setSmallIcon(R.drawable.ic_download)
            .setContentTitle("StreamHub · Terjemahan Gemini")
            .setContentText("Penerjemahan berjalan di background")
            .setContentIntent(content).setOngoing(true).setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_PROGRESS).setProgress(0, 0, true).build();
        try {
            if (Build.VERSION.SDK_INT >= 29)
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            else startForeground(NOTIFICATION_ID, notification);
            Log.i(TAG, "stage=background_service_started");
        } catch (RuntimeException e) {
            Log.e(TAG, "stage=background_service_start_failed", e);
            stopSelf(startId);
        }
        return START_NOT_STICKY;
    }

    @Override public void onDestroy() {
        Log.i(TAG, "stage=background_service_stopped");
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}