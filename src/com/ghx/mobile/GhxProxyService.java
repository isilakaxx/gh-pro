package com.ghx.mobile;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.os.IBinder;

/** Keeps the local HTTP proxy alive while the app is in the background. */
public class GhxProxyService extends Service {
    public static final String ACTION_STOP = "com.ghx.mobile.action.STOP_PROXY";
    public static final String ACTION_REFRESH = "com.ghx.mobile.action.REFRESH_PROXY";
    private static final String CHANNEL_ID = "ghx-proxy";
    private static final int NOTIFY_ID = 2;

    private LocalProxyServer server;

    @Override
    public void onCreate() {
        super.onCreate();
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "GHX 本地代理", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            EngineState.logLine("收到停止本地代理请求");
            stopSelf();
            return START_NOT_STICKY;
        }
        if (intent != null && ACTION_REFRESH.equals(intent.getAction())) {
            if (server == null) {
                stopSelf();
                return START_NOT_STICKY;
            }
            server.clearCache();
            EngineState.logLine("已清空本地代理线路缓存，重新测速");
            return START_STICKY;
        }
        startForeground(NOTIFY_ID, buildNotification());
        if (server == null) {
            LocalProxyServer s = new LocalProxyServer();
            if (s.start()) {
                server = s;
                EngineState.proxyRunning = true;
                EngineState.proxyPort = s.getPort();
                EngineState.logLine("本地代理已启动：127.0.0.1:" + s.getPort());
                NotificationManager nm = getSystemService(NotificationManager.class);
                if (nm != null) {
                    nm.notify(NOTIFY_ID, buildNotification());
                }
            } else {
                EngineState.logLine("本地代理启动失败：端口被占用");
                stopSelf();
            }
        }
        return START_STICKY;
    }

    private Notification buildNotification() {
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent stop = new Intent(this, GhxProxyService.class);
        stop.setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, 2, stop,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        String text = EngineState.proxyRunning
                ? "127.0.0.1:" + EngineState.proxyPort + " · 浏览器代理填这个"
                : "正在启动…";
        return new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("GHX 本地代理运行中")
                .setContentText(text)
                .setContentIntent(pi)
                .addAction(0, "停止", stopPi)
                .setOngoing(true)
                .build();
    }

    @Override
    public void onDestroy() {
        if (server != null) {
            server.stop();
            server = null;
        }
        EngineState.proxyRunning = false;
        EngineState.logLine("本地代理已停止");
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
