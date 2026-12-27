package com.ghx.mobile;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * A small HTTP proxy bound to 127.0.0.1.
 * HTTPS goes through CONNECT; GitHub hosts are connected to the fastest IP
 * chosen by EndpointSelector, with TCP-level fallback across candidates.
 */
public final class LocalProxyServer {
    private static final int FIRST_PORT = 38457;
    private static final int LAST_PORT = 38476;
    private static final int CONNECT_TIMEOUT_MS = 5000;
    private static final int HEADER_TIMEOUT_MS = 15000;
    private static final int RELAY_TIMEOUT_MS = 120000;
    private static final int MAX_LINE = 8192;

    private final UpstreamResolver upstream;
    private final EndpointSelector selector;
    private volatile boolean running;
    private ServerSocket server;
    private Thread acceptThread;
    private int port;

    public LocalProxyServer() {
        this.upstream = new UpstreamResolver(null);
        this.selector = new EndpointSelector(upstream, null);
    }

    public int getPort() {
        return port;
    }

    public void clearCache() {
        selector.clearCache();
        EngineState.bestIps.clear();
    }

    public boolean start() {
        if (running) {
            return true;
        }
        try {
            for (int p = FIRST_PORT; p <= LAST_PORT; p++) {
                try {
                    ServerSocket ss = new ServerSocket();
                    ss.setReuseAddress(true);
                    ss.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), p));
                    server = ss;
                    port = p;
                    break;
                } catch (IOException ignored) {
                    // try the next port
                }
            }
            if (server == null) {
                return false;
            }
            selector.start();
            running = true;
            acceptThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    acceptLoop();
                }
            }, "ghx-proxy");
            acceptThread.start();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public void stop() {
        running = false;
        try {
            if (server != null) {
                server.close();
            }
        } catch (Exception ignored) {
        }
        try {
            selector.shutdown();
        } catch (Exception ignored) {
        }
        try {
            upstream.shutdown();
        } catch (Exception ignored) {
        }
    }

    private void acceptLoop() {
        while (running) {
            try {
                final Socket client = server.accept();
                Thread t = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        handle(client);
                    }
                }, "ghx-proxy-client");
                t.setDaemon(true);
                t.start();
            } catch (Exception ignored) {
                if (!running) {
                    return;
                }
            }
        }
    }

    private void handle(Socket client) {
        Socket upstreamSocket = null;
        try {
            client.setSoTimeout(HEADER_TIMEOUT_MS);
            BufferedInputStream in = new BufferedInputStream(client.getInputStream());
            String requestLine = readLine(in);
            if (requestLine == null || requestLine.trim().isEmpty()) {
                return;
            }
            String[] parts = requestLine.split(" ");
            if (parts.length < 3) {
                sendError(client, 400);
                return;
            }
            String method = parts[0];
            String target = parts[1];
            List<String> headers = new ArrayList<>();
            String line;
            while ((line = readLine(in)) != null && !line.isEmpty()) {
                headers.add(line);
            }

            if ("CONNECT".equalsIgnoreCase(method)) {
                int colon = target.lastIndexOf(':');
                if (colon < 0) {
                    sendError(client, 400);
                    return;
                }
                String host = target.substring(0, colon);
                int port = parseInt(target.substring(colon + 1), -1);
                if (port <= 0) {
                    sendError(client, 400);
                    return;
                }
                if (host.startsWith("[") && host.endsWith("]")) {
                    host = host.substring(1, host.length() - 1);
                }
                upstreamSocket = connectToHost(host, port);
                if (upstreamSocket == null) {
                    sendError(client, 502);
                    return;
                }
                OutputStream out = client.getOutputStream();
                out.write("HTTP/1.1 200 Connection Established\r\n\r\n"
                        .getBytes(StandardCharsets.US_ASCII));
                out.flush();
                relay(client, in, upstreamSocket);
                return;
            }

            String host;
            int port = 80;
            String path;
            if (target.startsWith("http://")) {
                String rest = target.substring(7);
                int slash = rest.indexOf('/');
                String hostPort = slash >= 0 ? rest.substring(0, slash) : rest;
                path = slash >= 0 ? rest.substring(slash) : "/";
                int colon = hostPort.lastIndexOf(':');
                if (colon > 0 && !hostPort.startsWith("[")) {
                    host = hostPort.substring(0, colon);
                    port = parseInt(hostPort.substring(colon + 1), 80);
                } else {
                    host = hostPort;
                }
            } else if (target.startsWith("/")) {
                host = headerValue(headers, "Host");
                if (host == null) {
                    sendError(client, 400);
                    return;
                }
                path = target;
                int colon = host.lastIndexOf(':');
                if (colon > 0) {
                    port = parseInt(host.substring(colon + 1), 80);
                    host = host.substring(0, colon);
                }
            } else {
                sendError(client, 400);
                return;
            }
            if (host == null || host.isEmpty()) {
                sendError(client, 400);
                return;
            }
            upstreamSocket = connectToHost(host, port);
            if (upstreamSocket == null) {
                sendError(client, 502);
                return;
            }

            StringBuilder req = new StringBuilder();
            req.append(method).append(' ').append(path).append(" HTTP/1.1\r\n");
            boolean hasHost = false;
            for (String h : headers) {
                String lower = h.toLowerCase(Locale.US);
                if (lower.startsWith("proxy-connection:")) {
                    continue;
                }
                if (lower.startsWith("connection:")) {
                    continue;
                }
                if (lower.startsWith("host:")) {
                    hasHost = true;
                }
                req.append(h).append("\r\n");
            }
            if (!hasHost) {
                req.append("Host: ").append(host);
                if (port != 80) {
                    req.append(':').append(port);
                }
                req.append("\r\n");
            }
            req.append("Connection: close\r\n\r\n");
            OutputStream uout = upstreamSocket.getOutputStream();
            uout.write(req.toString().getBytes(StandardCharsets.US_ASCII));
            uout.flush();
            relay(client, in, upstreamSocket);
        } catch (Exception ignored) {
        } finally {
            closeQuietly(upstreamSocket);
            closeQuietly(client);
        }
    }

    private Socket connectToHost(String host, int port) {
        if (DomainRules.isAccelerated(host)) {
            EndpointSelector.Entry entry = selector.resolveVerified(host);
            if (entry != null && entry.ips.length > 0) {
                EngineState.bestIps.put(host, entry.ips[0] + "  "
                        + (entry.latency >= 0 ? entry.latency + "ms" : "未测速"));
                for (String ip : entry.ips) {
                    Socket s = tryConnect(new InetSocketAddress(ip, port));
                    if (s != null) {
                        return s;
                    }
                }
                EngineState.logLine("代理 " + host + " 首选线路失败，尝试重选");
                EndpointSelector.Entry next = selector.retryNext(host);
                if (next != null) {
                    for (String ip : next.ips) {
                        Socket s = tryConnect(new InetSocketAddress(ip, port));
                        if (s != null) {
                            return s;
                        }
                    }
                }
            }
        }
        try {
            InetAddress[] addrs = InetAddress.getAllByName(host);
            for (InetAddress addr : addrs) {
                Socket s = tryConnect(new InetSocketAddress(addr, port));
                if (s != null) {
                    return s;
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private Socket tryConnect(InetSocketAddress address) {
        Socket s = new Socket();
        try {
            s.connect(address, CONNECT_TIMEOUT_MS);
            s.setSoTimeout(RELAY_TIMEOUT_MS);
            return s;
        } catch (Exception e) {
            closeQuietly(s);
            return null;
        }
    }

    private void relay(final Socket client, final BufferedInputStream clientIn, final Socket upstream) {
        final InputStream upIn;
        final OutputStream upOut;
        final OutputStream clientOut;
        try {
            upIn = upstream.getInputStream();
            upOut = upstream.getOutputStream();
            clientOut = client.getOutputStream();
        } catch (Exception e) {
            return;
        }
        Thread t1 = new Thread(new Runnable() {
            @Override
            public void run() {
                byte[] buf = new byte[8192];
                try {
                    int n;
                    while ((n = clientIn.read(buf)) >= 0) {
                        if (n == 0) {
                            continue;
                        }
                        upOut.write(buf, 0, n);
                        upOut.flush();
                    }
                } catch (Exception ignored) {
                } finally {
                    closeQuietly(upstream);
                    closeQuietly(client);
                }
            }
        }, "ghx-relay-up");
        Thread t2 = new Thread(new Runnable() {
            @Override
            public void run() {
                byte[] buf = new byte[8192];
                try {
                    int n;
                    while ((n = upIn.read(buf)) >= 0) {
                        if (n == 0) {
                            continue;
                        }
                        clientOut.write(buf, 0, n);
                        clientOut.flush();
                    }
                } catch (Exception ignored) {
                } finally {
                    closeQuietly(upstream);
                    closeQuietly(client);
                }
            }
        }, "ghx-relay-down");
        t1.setDaemon(true);
        t2.setDaemon(true);
        t1.start();
        t2.start();
        try {
            t1.join();
            t2.join();
        } catch (InterruptedException ignored) {
        }
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) >= 0) {
            if (b == '\n') {
                break;
            }
            if (b != '\r') {
                out.write(b);
            }
            if (out.size() > MAX_LINE) {
                throw new IOException("header line too long");
            }
        }
        if (b < 0 && out.size() == 0) {
            return null;
        }
        return new String(out.toByteArray(), StandardCharsets.US_ASCII);
    }

    private static String headerValue(List<String> headers, String name) {
        for (String h : headers) {
            int idx = h.indexOf(':');
            if (idx > 0 && h.substring(0, idx).trim().equalsIgnoreCase(name)) {
                return h.substring(idx + 1).trim();
            }
        }
        return null;
    }

    private static int parseInt(String s, int fallback) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Exception e) {
            return fallback;
        }
    }

    private static void sendError(Socket socket, int code) {
        try {
            OutputStream out = socket.getOutputStream();
            String reason = code == 400 ? "Bad Request" : "Bad Gateway";
            out.write(("HTTP/1.1 " + code + " " + reason
                    + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            out.flush();
        } catch (Exception ignored) {
        }
    }

    private static void closeQuietly(Socket s) {
        if (s != null) {
            try {
                s.close();
            } catch (Exception ignored) {
            }
        }
    }
}
