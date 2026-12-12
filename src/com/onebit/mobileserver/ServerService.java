package com.onebit.mobileserver;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;

public class ServerService extends Service {
    public static final String ACTION_START = "com.onebit.mobileserver.START";
    public static final String ACTION_STOP = "com.onebit.mobileserver.STOP";
    public static final String EXTRA_TREE_URI = "tree_uri";
    public static final String EXTRA_PORT = "port";

    public static final String BROADCAST_STATE = "com.onebit.mobileserver.STATE";
    public static final String EXTRA_RUNNING = "running";
    public static final String EXTRA_STATUS = "status";
    public static final String EXTRA_PUBLIC_URL = "public_url";
    public static final String EXTRA_LOCAL_URL = "local_url";
    public static final String EXTRA_ERROR = "error";

    private static final String CHANNEL_ID = "mobile_server_channel";
    private static final int NOTIF_ID = 101;

    public static volatile boolean isRunning = false;
    public static volatile String currentStatus = "Idle";
    public static volatile String currentLocalUrl = "";
    public static volatile String currentPublicUrl = "";

    private LocalHttpServer httpServer;
    private TunnelManager tunnelManager;

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || ACTION_STOP.equals(intent.getAction())) {
            stopAll();
            stopSelf();
            return START_NOT_STICKY;
        }

        if (ACTION_START.equals(intent.getAction())) {
            String uriStr = intent.getStringExtra(EXTRA_TREE_URI);
            int port = intent.getIntExtra(EXTRA_PORT, 8080);
            if (uriStr == null) {
                stopSelf();
                return START_NOT_STICKY;
            }
            startServerAndTunnel(Uri.parse(uriStr), port);
        }
        return START_STICKY;
    }

    private void startServerAndTunnel(Uri treeUri, int port) {
        stopAll();
        ensureChannel();
        currentLocalUrl = "http://127.0.0.1:" + port;
        currentPublicUrl = "";
        currentStatus = "Starting local server...";
        isRunning = true;

        startForeground(NOTIF_ID, buildNotification("Starting on port " + port + "..."));
        emitState(null);

        try {
            httpServer = new LocalHttpServer(this, treeUri, port);
            httpServer.start();
        } catch (Exception e) {
            isRunning = false;
            currentStatus = "Idle";
            emitState("Port " + port + " failed: " + e.getMessage());
            stopForeground(true);
            stopSelf();
            return;
        }

        tunnelManager = new TunnelManager(this);
        tunnelManager.startQuickTunnel(port, new TunnelManager.Listener() {
            @Override
            public void onStatus(String status) {
                currentStatus = status;
                updateNotification(currentPublicUrl.isEmpty() ? status : currentPublicUrl);
                emitState(null);
            }

            @Override
            public void onLiveUrl(String url) {
                currentPublicUrl = url;
                currentStatus = "Live";
                updateNotification("Live: " + url);
                emitState(null);
            }

            @Override
            public void onError(String error) {
                currentStatus = "Local only (" + error + ")";
                updateNotification("Local only: " + currentLocalUrl);
                emitState(error);
            }
        });
    }

    private void stopAll() {
        isRunning = false;
        currentStatus = "Idle";
        currentPublicUrl = "";
        currentLocalUrl = "";
        if (tunnelManager != null) {
            tunnelManager.stop();
            tunnelManager = null;
        }
        if (httpServer != null) {
            httpServer.stop();
            httpServer = null;
        }
        emitState(null);
    }

    private void emitState(String error) {
        Intent i = new Intent(BROADCAST_STATE);
        i.setPackage(getPackageName());
        i.putExtra(EXTRA_RUNNING, isRunning);
        i.putExtra(EXTRA_STATUS, currentStatus);
        i.putExtra(EXTRA_LOCAL_URL, currentLocalUrl);
        i.putExtra(EXTRA_PUBLIC_URL, currentPublicUrl);
        if (error != null) i.putExtra(EXTRA_ERROR, error);
        sendBroadcast(i);
    }

    private void ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "Mobile Server", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Keeps local HTTP server and Cloudflare Tunnel active");
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) nm.createNotificationChannel(ch);
        }
    }

    private Notification buildNotification(String text) {
        Intent openIntent = new Intent(this, MainActivity.class);
        int piFlags = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0;
        PendingIntent contentPi = PendingIntent.getActivity(this, 0, openIntent, piFlags);

        Intent stopIntent = new Intent(this, ServerService.class);
        stopIntent.setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, 1, stopIntent, piFlags);

        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        b.setContentTitle("Mobile Server")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.stat_sys_upload_done)
                .setContentIntent(contentPi)
                .setOngoing(true)
                .addAction(android.R.drawable.ic_media_pause, "Stop", stopPi);
        return b.build();
    }

    private void updateNotification(String text) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) nm.notify(NOTIF_ID, buildNotification(text));
    }

    @Override
    public void onDestroy() {
        stopAll();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
