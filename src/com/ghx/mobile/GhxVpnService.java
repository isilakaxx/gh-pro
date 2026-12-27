package com.ghx.mobile;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.net.VpnService;
import android.os.ParcelFileDescriptor;

import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.net.DatagramSocket;
import java.net.Socket;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * DNS-only VPN. Only the fake DNS server address is routed into the TUN device,
 * so all other traffic (including the real GitHub connections) stays direct.
 */
public class GhxVpnService extends VpnService {
    public static final String ACTION_STOP = "com.ghx.mobile.action.STOP";
    public static final String ACTION_REFRESH = "com.ghx.mobile.action.REFRESH";
    private static final String CHANNEL_ID = "ghx";
    private static final int NOTIFY_ID = 1;
    private static final byte[] DNS_IP = new byte[]{(byte) 10, (byte) 111, (byte) 111, (byte) 2};

    private ParcelFileDescriptor tun;
    private FileInputStream in;
    private FileOutputStream out;
    private final Object writeLock = new Object();
    private volatile boolean active;
    private UpstreamResolver upstream;
    private EndpointSelector selector;
    private ExecutorService workers;
    private Thread readerThread;

    @Override
    public void onCreate() {
        super.onCreate();
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "GHX 加速", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            EngineState.logLine("收到停止请求");
            EngineState.running = false;
            stopSelf();
            return START_NOT_STICKY;
        }
        if (intent != null && ACTION_REFRESH.equals(intent.getAction())) {
            if (!active) {
                stopSelf();
                return START_NOT_STICKY;
            }
            if (selector != null) {
                selector.clearCache();
            }
            EngineState.bestIps.clear();
            EngineState.logLine("已清空线路缓存，重新测速");
            return START_STICKY;
        }
        startForeground(NOTIFY_ID, buildNotification());
        if (!active) {
            startTunnel();
        }
        return START_STICKY;
    }

    private Notification buildNotification() {
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent stop = new Intent(this, GhxVpnService.class);
        stop.setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, 1, stop,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("GHX 加速运行中")
                .setContentText("GitHub 线路优选 · 仅接管 DNS")
                .setContentIntent(pi)
                .addAction(0, "停止", stopPi)
                .setOngoing(true)
                .build();
    }

    private void startTunnel() {
        try {
            Builder builder = new Builder();
            builder.setSession("GHX 加速");
            builder.addAddress("10.111.111.1", 32);
            builder.addDnsServer("10.111.111.2");
            builder.addRoute("10.111.111.2", 32);
            builder.setMtu(1500);
            builder.setBlocking(true);
            tun = builder.establish();
            if (tun == null) {
                fail("无法建立 VPN：未获得授权");
                return;
            }
            in = new FileInputStream(tun.getFileDescriptor());
            out = new FileOutputStream(tun.getFileDescriptor());
            Protector protector = new Protector() {
                @Override
                public void protect(Socket socket) {
                    GhxVpnService.this.protect(socket);
                }

                @Override
                public void protect(DatagramSocket socket) {
                    GhxVpnService.this.protect(socket);
                }
            };
            upstream = new UpstreamResolver(protector);
            selector = new EndpointSelector(upstream, protector);
            selector.start();
            workers = new ThreadPoolExecutor(4, 16, 30L, TimeUnit.SECONDS,
                    new LinkedBlockingQueue<Runnable>());
            active = true;
            EngineState.running = true;
            EngineState.lastError = "";
            EngineState.logLine("加速已启动，DNS 接管地址 10.111.111.2");
            readerThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    readLoop();
                }
            }, "ghx-tun-reader");
            readerThread.start();
        } catch (Exception e) {
            fail("启动失败：" + e);
        }
    }

    private void fail(String msg) {
        EngineState.lastError = msg;
        EngineState.logLine(msg);
        active = false;
        EngineState.running = false;
        stopSelf();
    }

    private void readLoop() {
        byte[] buf = new byte[2048];
        while (active) {
            try {
                int n = in.read(buf);
                if (n <= 0) {
                    continue;
                }
                PacketCodec.UdpRequest req = PacketCodec.parseUdp(buf, n);
                if (req == null || req.dstPort != 53 || !Arrays.equals(req.dstIp, DNS_IP)) {
                    continue;
                }
                final PacketCodec.UdpRequest r = req;
                workers.execute(new Runnable() {
                    @Override
                    public void run() {
                        handleQuery(r);
                    }
                });
            } catch (Exception e) {
                if (active) {
                    EngineState.logLine("读取 TUN 失败：" + e.getMessage());
                }
            }
        }
    }

    private void handleQuery(PacketCodec.UdpRequest req) {
        try {
            byte[] query = req.payload;
            DnsMessage.Question q = DnsMessage.parseQuestion(query);
            if (q == null) {
                return;
            }
            byte[] response;
            if (DomainRules.isAccelerated(q.name)) {
                if (q.type == DnsMessage.TYPE_A) {
                    EndpointSelector.Entry entry = selector.resolve(q.name);
                    if (entry != null && entry.ips.length > 0) {
                        response = DnsMessage.buildA(query, q, Arrays.asList(entry.ips), 30);
                        EngineState.bestIps.put(q.name, entry.ips[0] + "  "
                                + (entry.latency >= 0 ? entry.latency + "ms" : "未测速"));
                    } else {
                        response = DnsMessage.buildServfail(query, q);
                    }
                } else {
                    // AAAA / HTTPS / SVCB: return NODATA so clients stick to IPv4 A records.
                    response = DnsMessage.buildNodata(query, q);
                }
            } else {
                response = upstream.query(query);
                if (response == null) {
                    response = DnsMessage.buildServfail(query, q);
                }
            }
            EngineState.queryCount++;
            sendResponse(req, response);
        } catch (Exception e) {
            EngineState.logLine("处理 DNS 失败：" + e.getMessage());
        }
    }

    private void sendResponse(PacketCodec.UdpRequest req, byte[] dns) {
        byte[] packet = PacketCodec.buildIpv4Udp(req.dstIp, 53, req.srcIp, req.srcPort, dns);
        synchronized (writeLock) {
            try {
                out.write(packet);
            } catch (Exception e) {
                if (active) {
                    EngineState.logLine("写回 TUN 失败：" + e.getMessage());
                }
            }
        }
    }

    @Override
    public void onRevoke() {
        EngineState.logLine("VPN 权限被撤销");
        stopSelf();
    }

    @Override
    public void onDestroy() {
        active = false;
        EngineState.running = false;
        if (readerThread != null) {
            readerThread.interrupt();
        }
        if (workers != null) {
            workers.shutdownNow();
        }
        if (selector != null) {
            selector.shutdown();
        }
        if (upstream != null) {
            upstream.shutdown();
        }
        // Close the TUN descriptor first: a blocking read on it is what keeps
        // the reader thread alive, and closing it is what unblocks that read.
        try {
            if (tun != null) {
                tun.close();
            }
        } catch (Exception ignored) {
        }
        try {
            if (in != null) {
                in.close();
            }
        } catch (Exception ignored) {
        }
        try {
            if (out != null) {
                out.close();
            }
        } catch (Exception ignored) {
        }
        EngineState.logLine("加速已停止");
        super.onDestroy();
    }
}
