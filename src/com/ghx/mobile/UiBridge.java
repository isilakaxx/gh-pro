package com.ghx.mobile;

import android.webkit.JavascriptInterface;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** JS bridge for the WebView UI: reads EngineState and forwards button taps. */
public final class UiBridge {
    public interface Host {
        void onToggleDns();

        void onToggleProxy();

        void onRefresh();

        void onOpenGithub();
    }

    private final Host host;

    public UiBridge(Host host) {
        this.host = host;
    }

    @JavascriptInterface
    public void toggleDns() {
        host.onToggleDns();
    }

    @JavascriptInterface
    public void toggleProxy() {
        host.onToggleProxy();
    }

    @JavascriptInterface
    public void refresh() {
        host.onRefresh();
    }

    @JavascriptInterface
    public void openGithub() {
        host.onOpenGithub();
    }

    /** JSON consumed by ui.js: state flags + best lines + recent logs. */
    public String stateJson() {
        try {
            JSONObject o = new JSONObject();
            o.put("running", EngineState.running);
            o.put("proxy", EngineState.proxyRunning);
            o.put("port", EngineState.proxyPort);
            o.put("queries", EngineState.queryCount);

            JSONArray best = new JSONArray();
            List<String> keys = new ArrayList<>(EngineState.bestIps.keySet());
            Collections.sort(keys);
            for (String k : keys) {
                JSONObject item = new JSONObject();
                item.put("domain", k);
                String raw = EngineState.bestIps.get(k);
                String ip = raw == null ? "" : raw.trim();
                Long ms = null;
                if (ip.length() > 0) {
                    int idx = ip.lastIndexOf(' ');
                    if (idx > 0) {
                        String tail = ip.substring(idx + 1);
                        ip = ip.substring(0, idx).trim();
                        if (tail.endsWith("ms")) {
                            try {
                                ms = Long.parseLong(tail.substring(0, tail.length() - 2));
                            } catch (Exception ignored) {
                            }
                        }
                    }
                }
                item.put("ip", ip);
                item.put("ms", ms == null ? JSONObject.NULL : ms);
                best.put(item);
            }
            o.put("best", best);

            JSONArray log = new JSONArray();
            synchronized (EngineState.log) {
                for (String l : EngineState.log) {
                    log.put(l);
                }
            }
            o.put("log", log);
            return o.toString();
        } catch (Exception e) {
            return "{}";
        }
    }
}
