package com.ghx.mobile;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/** Resolves candidate IPs and picks the fastest working line, with a small cache. */
public final class EndpointSelector {
    private static final long ENTRY_TTL_MS = 60_000L;
    private static final long PROBE_TTL_MS = 30_000L;
    private static final int PROBE_TIMEOUT_MS = 4000;
    private static final long PROBE_DEADLINE_MS = 3500L;
    private static final long PROXY_VERIFY_DEADLINE_MS = 9000L;
    private static final int QUICK_CONNECT_TIMEOUT_MS = 900;
    private static final long QUICK_DEADLINE_MS = 1500L;

    public static final class Entry {
        public final String[] ips;
        public final long latency;
        final long expiresAt;
        final boolean verified;

        Entry(String[] ips, long latency, long expiresAt, boolean verified) {
            this.ips = ips;
            this.latency = latency;
            this.expiresAt = expiresAt;
            this.verified = verified;
        }
    }

    private static final class Probe {
        final long latency;
        final long expiresAt;

        Probe(long latency, long expiresAt) {
            this.latency = latency;
            this.expiresAt = expiresAt;
        }
    }

    private static final class Scored {
        final String ip;
        final long latency;

        Scored(String ip, long latency) {
            this.ip = ip;
            this.latency = latency;
        }
    }

    private static final Map<String, String[]> HINTS = new HashMap<>();

    static {
        HINTS.put("github.com", new String[]{
                "140.82.112.3", "140.82.113.3", "140.82.114.3", "140.82.116.3",
                "20.205.243.166", "20.27.177.113", "20.247.166.64", "20.6.7.17"});
        HINTS.put("api.github.com", new String[]{
                "140.82.112.6", "140.82.113.6", "140.82.114.6", "20.205.243.168"});
        HINTS.put("raw.githubusercontent.com", new String[]{
                "185.199.108.133", "185.199.109.133", "185.199.110.133", "185.199.111.133"});
        HINTS.put("codeload.github.com", new String[]{
                "140.82.112.9", "140.82.113.9", "140.82.114.9", "140.82.116.9"});
    }

    private final UpstreamResolver upstream;
    private final Protector protector;
    private final ExecutorService probePool = Executors.newFixedThreadPool(8);
    private final ExecutorService refreshPool = Executors.newSingleThreadExecutor();
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
    private final Map<String, Entry> cache = new ConcurrentHashMap<>();
    private final Map<String, Probe> probeCache = new ConcurrentHashMap<>();
    private final Set<String> refreshing = ConcurrentHashMap.newKeySet();

    public EndpointSelector(UpstreamResolver upstream, Protector protector) {
        this.upstream = upstream;
        this.protector = protector;
    }

    public void start() {
        scheduler.scheduleWithFixedDelay(new Runnable() {
            @Override
            public void run() {
                refreshAll();
            }
        }, 30, 30, TimeUnit.SECONDS);
    }

    public void shutdown() {
        scheduler.shutdownNow();
        refreshPool.shutdownNow();
        probePool.shutdownNow();
    }

    public void clearCache() {
        cache.clear();
        probeCache.clear();
    }

    private void refreshAll() {
        for (String host : new ArrayList<>(cache.keySet())) {
            triggerFullRefresh(host, null);
        }
    }

    public Entry resolve(String host) {
        long now = System.currentTimeMillis();
        Entry cached = cache.get(host);
        if (cached != null && cached.ips.length > 0) {
            if (now < cached.expiresAt) {
                return cached;
            }
            // Stale: refresh in the background and keep serving the old line.
            triggerFullRefresh(host, null);
            return cached;
        }
        List<String> candidates = fetchCandidates(host);
        if (candidates.isEmpty()) {
            return null;
        }
        Entry quick = quickResolve(host, candidates, now);
        cache.put(host, quick);
        triggerFullRefresh(host, candidates);
        return quick;
    }

    /**
     * Blocking full probe (TLS handshake + HTTP status check). Used by the local
     * proxy, where a few seconds of wait is better than handing out a TCP-only IP.
     */
    public Entry resolveVerified(String host) {
        long now = System.currentTimeMillis();
        Entry cached = cache.get(host);
        if (cached != null && cached.ips.length > 0 && cached.verified && now < cached.expiresAt) {
            return cached;
        }
        List<String> candidates = fetchCandidates(host);
        if (candidates.isEmpty()) {
            return cached;
        }
        ExecutorCompletionService<Scored> ecs = new ExecutorCompletionService<>(probePool);
        for (final String ip : candidates) {
            ecs.submit(new java.util.concurrent.Callable<Scored>() {
                @Override
                public Scored call() {
                    return new Scored(ip, probe(host, ip));
                }
            });
        }
        List<Scored> successes = collect(ecs, candidates.size(), PROXY_VERIFY_DEADLINE_MS);
        if (successes.isEmpty()) {
            return cached;
        }
        Entry entry = bestEntry(successes, System.currentTimeMillis(), true);
        cache.put(host, entry);
        return entry;
    }

    /** Fast path: TCP connect only, so DNS answers do not wait for TLS + HTTP probes. */
    private Entry quickResolve(String host, List<String> candidates, long now) {
        ExecutorCompletionService<Scored> ecs = new ExecutorCompletionService<>(probePool);
        for (final String ip : candidates) {
            ecs.submit(new java.util.concurrent.Callable<Scored>() {
                @Override
                public Scored call() {
                    return new Scored(ip, probeTcp(ip));
                }
            });
        }
        List<Scored> successes = collect(ecs, candidates.size(), QUICK_DEADLINE_MS);
        if (successes.isEmpty()) {
            return fallbackEntry(candidates, now);
        }
        return bestEntry(successes, now, false);
    }

    /** Full path: TLS handshake + HTTP check, run off the DNS request thread. */
    private void triggerFullRefresh(final String host, final List<String> knownCandidates) {
        if (!refreshing.add(host)) {
            return;
        }
        refreshPool.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    List<String> candidates = knownCandidates != null
                            ? knownCandidates : fetchCandidates(host);
                    if (!candidates.isEmpty()) {
                        fullResolve(host, candidates);
                    }
                } catch (Exception ignored) {
                } finally {
                    refreshing.remove(host);
                }
            }
        });
    }

    private void fullResolve(String host, List<String> candidates) {
        ExecutorCompletionService<Scored> ecs = new ExecutorCompletionService<>(probePool);
        for (final String ip : candidates) {
            ecs.submit(new java.util.concurrent.Callable<Scored>() {
                @Override
                public Scored call() {
                    return new Scored(ip, probe(host, ip));
                }
            });
        }
        List<Scored> successes = collect(ecs, candidates.size(), PROBE_DEADLINE_MS);
        if (successes.isEmpty()) {
            Entry current = cache.get(host);
            if (current == null || current.ips.length == 0) {
                cache.put(host, fallbackEntry(candidates, System.currentTimeMillis()));
            }
            return;
        }
        cache.put(host, bestEntry(successes, System.currentTimeMillis(), true));
    }

    private List<Scored> collect(ExecutorCompletionService<Scored> ecs, int total, long budgetMs) {
        List<Scored> successes = new ArrayList<>();
        long deadline = System.currentTimeMillis() + budgetMs;
        int pending = total;
        while (pending > 0 && successes.size() < 3) {
            long left = deadline - System.currentTimeMillis();
            if (left <= 0) {
                break;
            }
            Future<Scored> f;
            try {
                f = ecs.poll(left, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
            if (f == null) {
                break;
            }
            pending--;
            try {
                Scored s = f.get();
                if (s != null && s.latency < Long.MAX_VALUE) {
                    successes.add(s);
                }
            } catch (Exception ignored) {
            }
        }
        return successes;
    }

    private Entry fallbackEntry(List<String> candidates, long now) {
        List<String> fallback = new ArrayList<>();
        for (String ip : candidates) {
            fallback.add(ip);
            if (fallback.size() >= 3) {
                break;
            }
        }
        return new Entry(fallback.toArray(new String[0]), -1, now + ENTRY_TTL_MS, false);
    }

    private Entry bestEntry(List<Scored> successes, long now, boolean verified) {
        successes.sort(new Comparator<Scored>() {
            @Override
            public int compare(Scored a, Scored b) {
                return Long.compare(a.latency, b.latency);
            }
        });
        List<String> best = new ArrayList<>();
        for (Scored s : successes) {
            best.add(s.ip);
            if (best.size() >= 3) {
                break;
            }
        }
        return new Entry(best.toArray(new String[0]), successes.get(0).latency,
                now + ENTRY_TTL_MS, verified);
    }

    private long probeTcp(String ip) {
        long t0 = System.nanoTime();
        Socket socket = new Socket();
        try {
            if (protector != null) {
                protector.protect(socket);
            }
            socket.connect(new InetSocketAddress(ip, 443), QUICK_CONNECT_TIMEOUT_MS);
            return (System.nanoTime() - t0) / 1_000_000L;
        } catch (Exception ignored) {
            return Long.MAX_VALUE;
        } finally {
            try {
                socket.close();
            } catch (Exception ignored) {
            }
        }
    }

    private List<String> fetchCandidates(String host) {
        List<String> out = new ArrayList<>();
        try {
            int qid = (int) (Math.random() * 65536) & 0xffff;
            byte[] query = DnsMessage.buildQuery(qid, host, DnsMessage.TYPE_A);
            for (byte[] resp : upstream.queryAll(query)) {
                if (resp != null) {
                    for (String ip : DnsMessage.extractA(resp)) {
                        if (!out.contains(ip)) {
                            out.add(ip);
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
        // Always merge the built-in fallback IPs: upstream answers can be poisoned or
        // return only a single line, and probing the hints costs no extra wall time.
        String[] hints = HINTS.get(host);
        if (hints == null && host.endsWith(".github.com")) {
            hints = HINTS.get("github.com");
        }
        if (hints != null) {
            for (String hint : hints) {
                if (!out.contains(hint)) {
                    out.add(hint);
                }
            }
        }
        return out;
    }

    private long probe(String host, String ip) {
        String key = host + "|" + ip;
        long now = System.currentTimeMillis();
        Probe cached = probeCache.get(key);
        if (cached != null && cached.expiresAt > now) {
            return cached.latency;
        }
        long t0 = System.nanoTime();
        long latency = Long.MAX_VALUE;
        SSLSocket ssl = null;
        try {
            SSLSocketFactory factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
            ssl = (SSLSocket) factory.createSocket();
            ssl.setSoTimeout(PROBE_TIMEOUT_MS);
            if (protector != null) {
                protector.protect(ssl);
            }
            SSLParameters params = ssl.getSSLParameters();
            params.setServerNames(Collections.singletonList(new SNIHostName(host)));
            params.setEndpointIdentificationAlgorithm("HTTPS");
            ssl.setSSLParameters(params);
            ssl.connect(new InetSocketAddress(ip, 443), PROBE_TIMEOUT_MS);
            ssl.startHandshake();
            // Make a tiny HTTP request so a line that completes TLS but resets
            // before carrying data is not treated as healthy.
            OutputStream os = ssl.getOutputStream();
            os.write(("GET / HTTP/1.1\r\nHost: " + host
                    + "\r\nConnection: close\r\nUser-Agent: GHX-Mobile-Probe/1.0\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            os.flush();
            InputStream is = ssl.getInputStream();
            ByteArrayOutputStream head = new ByteArrayOutputStream();
            while (head.size() < 64) {
                int b = is.read();
                if (b < 0) {
                    break;
                }
                head.write(b);
                if (b == '\n') {
                    break;
                }
            }
            String statusLine = new String(head.toByteArray(), StandardCharsets.US_ASCII);
            int status = 0;
            boolean http = statusLine.startsWith("HTTP/");
            if (http) {
                int sp = statusLine.indexOf(' ');
                if (sp > 0) {
                    int end = statusLine.indexOf(' ', sp + 1);
                    String code = end > 0
                            ? statusLine.substring(sp + 1, end)
                            : statusLine.substring(sp + 1).trim();
                    try {
                        status = Integer.parseInt(code);
                    } catch (Exception ignored) {
                    }
                }
            }
            // github.com's apex edge returns 400/404 for IPs that serve other
            // GitHub hosts; those must not be picked for github.com.
            boolean strict = host.equals("github.com") || host.equals("www.github.com");
            if (http && (!strict || (status >= 200 && status < 400))) {
                latency = (System.nanoTime() - t0) / 1_000_000L;
            }
        } catch (Exception ignored) {
            // line is unusable for this host
        } finally {
            if (ssl != null) {
                try {
                    ssl.close();
                } catch (Exception ignored) {
                }
            }
        }
        probeCache.put(key, new Probe(latency, now + PROBE_TTL_MS));
        return latency;
    }

    /**
     * Try the top candidates in order and return the first that survives the
     * full TLS + HTTP probe. Used by the local proxy so a cached list whose
     * first entries died can still be used without a full re-probe cycle.
     */
    public Entry retryNext(String host) {
        Entry entry = cache.get(host);
        if (entry == null) {
            return null;
        }
        List<String> candidates = new ArrayList<>();
        for (String ip : entry.ips) {
            candidates.add(ip);
        }
        // Put the remaining hints behind the cached ones as extra fallbacks.
        String[] hints = HINTS.get(host);
        if (hints == null && host.endsWith(".github.com")) {
            hints = HINTS.get("github.com");
        }
        if (hints != null) {
            for (String hint : hints) {
                if (!candidates.contains(hint)) {
                    candidates.add(hint);
                }
            }
        }
        for (String ip : candidates) {
            if (probe(host, ip) < Long.MAX_VALUE) {
                cache.put(host, new Entry(new String[]{ip}, 0,
                        System.currentTimeMillis() + ENTRY_TTL_MS, true));
                return cache.get(host);
            }
        }
        return entry;
    }
}
