package com.onebit.mobileserver;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkRequest;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class ServerService extends Service {
    public static final String ACTION_START_SITE = "com.onebit.mobileserver.START_SITE";
    public static final String ACTION_STOP_SITE = "com.onebit.mobileserver.STOP_SITE";
    public static final String ACTION_DELETE_SITE = "com.onebit.mobileserver.DELETE_SITE";
    public static final String ACTION_STOP_ALL = "com.onebit.mobileserver.STOP_ALL";
    public static final String ACTION_START_ALL_AUTO = "com.onebit.mobileserver.START_ALL_AUTO";
    public static final String EXTRA_SITE_ID = "site_id";

    public static final String BROADCAST_UPDATE = "com.onebit.mobileserver.UPDATE";

    private static final String CHANNEL_ID = "mobile_server_v2_channel";
    private static final int NOTIF_ID = 202;

    public static class SiteRuntime {
        public final String siteId;
        public volatile boolean running = false;
        public volatile String status = "Idle";
        public volatile String localUrl = "";
        public volatile String publicUrl = "";
        public volatile String error = "";
        public LocalHttpServer httpServer;
        public NodeRunner nodeRunner;
        public TunnelManager tunnelManager;
        private final Deque<String> logs = new ArrayDeque<>();

        SiteRuntime(String siteId) {
            this.siteId = siteId;
        }

        public synchronized void addLog(String line) {
            if (logs.size() >= 120) logs.removeFirst();
            logs.addLast(line);
        }

        public synchronized String getLogs() {
            StringBuilder sb = new StringBuilder();
            for (String s : logs) sb.append(s).append('\n');
            return sb.toString();
        }
    }

    public static final Map<String, SiteRuntime> RUNTIMES = new ConcurrentHashMap<>();

    private ConnectivityManager connectivityManager;
    private ConnectivityManager.NetworkCallback networkCallback;
    private volatile boolean networkCallbackRegistered = false;
    private volatile Network lastActiveNetwork = null;

    @Override
    public void onCreate() {
        super.onCreate();
        ensureChannel();
        registerNetworkMonitor();
    }

    private void startForegroundCompat(Notification notif) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIF_ID, notif);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        ensureChannel();
        if (intent == null) {
            startForegroundCompat(buildNotification());
            startAllAutoSites();
            return countRunning() > 0 ? START_STICKY : START_NOT_STICKY;
        }
        String action = intent.getAction();
        if (ACTION_STOP_ALL.equals(action)) {
            stopAllSites();
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (ACTION_START_ALL_AUTO.equals(action)) {
            startForegroundCompat(buildNotification());
            startAllAutoSites();
            return countRunning() > 0 ? START_STICKY : START_NOT_STICKY;
        }
        if (ACTION_START_SITE.equals(action)) {
            startForegroundCompat(buildNotification());
            String siteId = intent.getStringExtra(EXTRA_SITE_ID);
            SiteConfig cfg = SiteConfig.findById(this, siteId);
            if (cfg != null) {
                startSite(cfg);
            } else if (countRunning() == 0) {
                stopForeground(true);
                stopSelf();
                return START_NOT_STICKY;
            }
            return START_STICKY;
        }
        if (ACTION_STOP_SITE.equals(action)) {
            String siteId = intent.getStringExtra(EXTRA_SITE_ID);
            stopSite(siteId);
            if (countRunning() == 0) {
                stopForeground(true);
                stopSelf();
                return START_NOT_STICKY;
            }
            updateNotification();
            return START_STICKY;
        }
        if (ACTION_DELETE_SITE.equals(action)) {
            String siteId = intent.getStringExtra(EXTRA_SITE_ID);
            stopSite(siteId);
            if (siteId != null) {
                RUNTIMES.remove(siteId);
                NodeRunner.cleanupSiteDir(this, siteId);
                TunnelManager.cleanupSiteMeta(this, siteId);
            }
            emitUpdate();
            if (countRunning() == 0) {
                stopForeground(true);
                stopSelf();
                return START_NOT_STICKY;
            }
            updateNotification();
            return START_STICKY;
        }
        return START_STICKY;
    }

    private void startAllAutoSites() {
        List<SiteConfig> all = SiteConfig.loadAll(this);
        for (SiteConfig s : all) {
            if (s.autoStart) startSite(s);
        }
        if (countRunning() == 0) {
            stopForeground(true);
            stopSelf();
        }
    }

    private void startSite(SiteConfig cfg) {
        stopSite(cfg.id);
        ensureChannel();

        SiteRuntime rt = new SiteRuntime(cfg.id);
        rt.running = true;
        rt.localUrl = "http://127.0.0.1:" + cfg.port;
        rt.publicUrl = "";
        rt.status = "Starting...";
        rt.error = "";
        RUNTIMES.put(cfg.id, rt);

        startForegroundCompat(buildNotification());
        emitUpdate();

        Uri treeUri = Uri.parse(cfg.treeUri);
        if (SiteConfig.MODE_NODE.equals(cfg.mode)) {
            rt.status = "Starting Node.js...";
            rt.nodeRunner = new NodeRunner(this, cfg.id, treeUri, cfg.port, cfg.entryFile);
            rt.nodeRunner.start(new NodeRunner.LogListener() {
                @Override
                public void onLog(String line) {
                    rt.addLog(line);
                }

                @Override
                public void onExit(int code) {
                    if (rt.running) {
                        rt.running = false;
                        rt.publicUrl = "";
                        rt.error = "Node exited (" + code + ")";
                        rt.status = "Node stopped";
                        if (rt.tunnelManager != null) {
                            rt.tunnelManager.stop();
                            rt.tunnelManager = null;
                        }
                        emitUpdate();
                        if (countRunning() == 0) {
                            stopForeground(true);
                            stopSelf();
                        } else {
                            updateNotification();
                        }
                    }
                }
            });
        } else {
            try {
                rt.httpServer = new LocalHttpServer(this, treeUri, cfg.port, rt::addLog);
                rt.httpServer.start();
                rt.addLog("[http] Serving " + cfg.folderName + " on port " + cfg.port);
            } catch (Exception e) {
                rt.running = false;
                rt.error = "Port " + cfg.port + " busy: " + e.getMessage();
                rt.status = "Error";
                emitUpdate();
                return;
            }
        }

        rt.tunnelManager = new TunnelManager(this, cfg.id);
        rt.tunnelManager.start(cfg.port, cfg.customDomain, new TunnelManager.Listener() {
            @Override
            public void onStatus(String status) {
                if (!rt.running) return;
                rt.status = status;
                updateNotification();
                emitUpdate();
            }

            @Override
            public void onLiveUrl(String url) {
                if (!rt.running) return;
                rt.publicUrl = url;
                rt.error = "";
                updateNotification();
                emitUpdate();
            }

            @Override
            public void onError(String error) {
                if (!rt.running) return;
                rt.error = error;
                rt.status = "Local only";
                updateNotification();
                emitUpdate();
            }

            @Override
            public void onLog(String line) {
                rt.addLog(line);
            }
        });
    }

    private void stopSite(String siteId) {
        if (siteId == null) return;
        SiteRuntime rt = RUNTIMES.get(siteId);
        if (rt == null) return;
        rt.running = false;
        rt.status = "Idle";
        rt.publicUrl = "";
        if (rt.tunnelManager != null) {
            rt.tunnelManager.stop();
            rt.tunnelManager = null;
        }
        if (rt.httpServer != null) {
            rt.httpServer.stop();
            rt.httpServer = null;
        }
        if (rt.nodeRunner != null) {
            rt.nodeRunner.stop();
            rt.nodeRunner = null;
        }
        emitUpdate();
    }

    private void stopAllSites() {
        for (String id : RUNTIMES.keySet()) {
            stopSite(id);
        }
    }

    private int countRunning() {
        int n = 0;
        for (SiteRuntime rt : RUNTIMES.values()) {
            if (rt.running) n++;
        }
        return n;
    }

    private void registerNetworkMonitor() {
        try {
            connectivityManager = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            if (connectivityManager == null) return;
            networkCallback = new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(Network network) {
                    if (lastActiveNetwork != null && !lastActiveNetwork.equals(network)) {
                        for (SiteRuntime rt : RUNTIMES.values()) {
                            if (rt.running && rt.tunnelManager != null) {
                                rt.addLog("[net] Network switched - reconnecting tunnel");
                                rt.tunnelManager.triggerReconnect();
                            }
                        }
                    }
                    lastActiveNetwork = network;
                }
            };
            connectivityManager.registerNetworkCallback(new NetworkRequest.Builder().build(), networkCallback);
            networkCallbackRegistered = true;
        } catch (Exception ignored) {
        }
    }

    private void emitUpdate() {
        Intent i = new Intent(BROADCAST_UPDATE);
        i.setPackage(getPackageName());
        sendBroadcast(i);
    }

    private void ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "Mobile Server 24/7", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Keeps active sites and Cloudflare Tunnels online");
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) nm.createNotificationChannel(ch);
        }
    }

    private Notification buildNotification() {
        int count = countRunning();
        String text = count == 0
                ? "Starting Mobile Server..."
                : (count == 1 ? "1 site live (Low-Power HTTP/2)" : (count + " sites live (Low-Power HTTP/2)"));
        Intent openIntent = new Intent(this, MainActivity.class);
        int piFlags = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0;
        PendingIntent contentPi = PendingIntent.getActivity(this, 0, openIntent, piFlags);

        Intent stopIntent = new Intent(this, ServerService.class);
        stopIntent.setAction(ACTION_STOP_ALL);
        PendingIntent stopPi = PendingIntent.getService(this, 1, stopIntent, piFlags);

        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        b.setContentTitle("Mobile Server")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.stat_sys_upload_done)
                .setContentIntent(contentPi)
                .setOngoing(true)
                .addAction(android.R.drawable.ic_media_pause, "Stop All", stopPi);
        return b.build();
    }

    private void updateNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null && countRunning() > 0) nm.notify(NOTIF_ID, buildNotification());
    }

    @Override
    public void onDestroy() {
        if (networkCallbackRegistered && connectivityManager != null && networkCallback != null) {
            try {
                connectivityManager.unregisterNetworkCallback(networkCallback);
            } catch (Exception ignored) {
            }
        }
        stopAllSites();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
