package com.ghx.mobile;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.ViewGroup;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.widget.Toast;

/** WebView host for the App Craft Pro "空间液态光学" UI. */
public class MainActivity extends Activity implements UiBridge.Host {
    private static final int REQ_VPN = 100;
    private static final int REQ_NOTIFY = 101;

    private WebView webView;
    private UiBridge bridge;
    private boolean uiReady;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            pushState();
            handler.postDelayed(this, 1000L);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                getWindow().getInsetsController().setSystemBarsAppearance(
                        android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                                | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
                        android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                                | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
            } catch (Exception ignored) {
            }
        }
        webView = new WebView(this);
        webView.setBackgroundColor(0xFFDCE7F5);
        webView.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(false);
        s.setAllowFileAccess(true);
        s.setAllowContentAccess(false);
        s.setTextZoom(100);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setDisplayZoomControls(false);
        bridge = new UiBridge(this);
        webView.addJavascriptInterface(bridge, "GHXApp");
        webView.setWebViewClient(new android.webkit.WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                uiReady = true;
                pushState();
            }
        });
        setContentView(webView, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        if (Build.VERSION.SDK_INT >= 19) {
            WebView.setWebContentsDebuggingEnabled(false);
        }
        webView.loadUrl("file:///android_asset/ui/index.html");
        requestNotificationPermission();
    }

    private void pushState() {
        if (!uiReady || webView == null) {
            return;
        }
        final String json = bridge.stateJson();
        webView.post(new Runnable() {
            @Override
            public void run() {
                if (webView != null) {
                    webView.evaluateJavascript(
                            "window.GHXUpdate && window.GHXUpdate(" + json + ")", null);
                }
            }
        });
    }

    private void requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_NOTIFY);
        }
    }

    @Override
    public void onToggleDns() {
        if (EngineState.running) {
            Toast.makeText(this, "正在停止加速…", Toast.LENGTH_SHORT).show();
            Intent stop = new Intent(this, GhxVpnService.class);
            stop.setAction(GhxVpnService.ACTION_STOP);
            startService(stop);
        } else {
            Intent prepare = VpnService.prepare(this);
            if (prepare != null) {
                startActivityForResult(prepare, REQ_VPN);
            } else {
                startVpn();
            }
        }
    }

    private void startVpn() {
        Intent intent = new Intent(this, GhxVpnService.class);
        if (Build.VERSION.SDK_INT >= 26) {
            startForegroundService(intent);
        } else {
            startService(intent);
        }
    }

    @Override
    public void onToggleProxy() {
        if (EngineState.proxyRunning) {
            Toast.makeText(this, "正在停止本地代理…", Toast.LENGTH_SHORT).show();
            Intent stop = new Intent(this, GhxProxyService.class);
            stop.setAction(GhxProxyService.ACTION_STOP);
            startService(stop);
        } else {
            Toast.makeText(this, "正在启动本地代理…", Toast.LENGTH_SHORT).show();
            startForegroundService(new Intent(this, GhxProxyService.class));
        }
    }

    @Override
    public void onRefresh() {
        if (!EngineState.running && !EngineState.proxyRunning) {
            Toast.makeText(this, "请先开始加速或启动本地代理", Toast.LENGTH_SHORT).show();
            return;
        }
        Toast.makeText(this, "已清空线路缓存，重新测速…", Toast.LENGTH_SHORT).show();
        if (EngineState.running) {
            Intent refresh = new Intent(this, GhxVpnService.class);
            refresh.setAction(GhxVpnService.ACTION_REFRESH);
            startService(refresh);
        }
        if (EngineState.proxyRunning) {
            Intent refresh = new Intent(this, GhxProxyService.class);
            refresh.setAction(GhxProxyService.ACTION_REFRESH);
            startService(refresh);
        }
    }

    @Override
    public void onOpenGithub() {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com")));
        } catch (Exception e) {
            Toast.makeText(this, "没有可用的浏览器", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_VPN) {
            if (resultCode == RESULT_OK) {
                startVpn();
            } else {
                EngineState.logLine("未授权 VPN，无法加速");
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        handler.removeCallbacks(ticker);
        handler.post(ticker);
        if (uiReady) {
            pushState();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(ticker);
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(ticker);
        if (webView != null) {
            webView.removeJavascriptInterface("GHXApp");
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }
}
