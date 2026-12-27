package com.ghx.mobile;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** In-process state shared between the service and the activity. */
public final class EngineState {
    public static volatile boolean running;
    public static volatile boolean proxyRunning;
    public static volatile int proxyPort;
    public static volatile long queryCount;
    public static volatile String lastError = "";
    public static final Map<String, String> bestIps = new ConcurrentHashMap<>();
    public static final List<String> log = Collections.synchronizedList(new ArrayList<>());

    private EngineState() {
    }

    public static void logLine(String s) {
        String ts = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        synchronized (log) {
            log.add(ts + "  " + s);
            while (log.size() > 120) {
                log.remove(0);
            }
        }
    }
}
