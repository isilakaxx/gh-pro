package com.ghx.mobile;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

/**
 * Forwards DNS queries to public recursive resolvers over plain UDP.
 * Raw IPs are used on purpose: using a hostname here would itself need DNS.
 */
public final class UpstreamResolver {
    private static final String[] SERVERS = {"223.5.5.5", "119.29.29.29", "8.8.8.8", "1.1.1.1"};
    private static final int TIMEOUT_MS = 1000;

    private final Protector protector;
    private final ExecutorService pool = Executors.newFixedThreadPool(SERVERS.length, new ThreadFactory() {
        @Override
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "ghx-dns");
            t.setDaemon(true);
            return t;
        }
    });

    public UpstreamResolver(Protector protector) {
        this.protector = protector;
    }

    public void shutdown() {
        pool.shutdownNow();
    }

    /** Sends the same query to every server and returns all responses that arrived. */
    public List<byte[]> queryAll(final byte[] dnsQuery) {
        List<byte[]> out = new ArrayList<>();
        if (dnsQuery == null || dnsQuery.length < 12) {
            return out;
        }
        List<Future<byte[]>> futures = new ArrayList<>();
        for (final String server : SERVERS) {
            futures.add(pool.submit(new java.util.concurrent.Callable<byte[]>() {
                @Override
                public byte[] call() {
                    return queryServer(server, dnsQuery, TIMEOUT_MS);
                }
            }));
        }
        long deadline = System.currentTimeMillis() + TIMEOUT_MS + 300;
        for (Future<byte[]> f : futures) {
            long left = deadline - System.currentTimeMillis();
            if (left <= 0) {
                break;
            }
            try {
                byte[] r = f.get(left, TimeUnit.MILLISECONDS);
                if (r != null) {
                    out.add(r);
                }
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    public byte[] query(byte[] dnsQuery) {
        if (dnsQuery == null || dnsQuery.length < 12) {
            return null;
        }
        int id = DnsMessage.id(dnsQuery);
        for (String server : SERVERS) {
            byte[] resp = queryServer(server, dnsQuery, TIMEOUT_MS);
            if (resp != null && resp.length >= 12 && DnsMessage.id(resp) == id) {
                return resp;
            }
        }
        return null;
    }

    private byte[] queryServer(String server, byte[] dnsQuery, int timeoutMs) {
        DatagramSocket sock = null;
        try {
            sock = new DatagramSocket();
            if (protector != null) {
                protector.protect(sock);
            }
            sock.setSoTimeout(timeoutMs);
            InetAddress addr = InetAddress.getByName(server);
            sock.send(new DatagramPacket(dnsQuery, dnsQuery.length, addr, 53));
            byte[] buf = new byte[4096];
            long deadline = System.currentTimeMillis() + timeoutMs + 200;
            while (System.currentTimeMillis() < deadline) {
                DatagramPacket resp = new DatagramPacket(buf, buf.length);
                sock.receive(resp);
                if (resp.getLength() >= 12) {
                    byte[] out = new byte[resp.getLength()];
                    System.arraycopy(buf, 0, out, 0, out.length);
                    return out;
                }
            }
        } catch (Exception ignored) {
            // try the next server
        } finally {
            if (sock != null) {
                sock.close();
            }
        }
        return null;
    }
}
