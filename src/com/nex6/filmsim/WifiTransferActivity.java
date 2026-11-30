package com.nex6.filmsim;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.format.Formatter;
import android.view.KeyEvent;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.github.ma1co.openmemories.framework.DisplayManager;
import com.sony.scalar.sysutil.ScalarInput;
import com.sony.wifi.direct.DirectConfiguration;
import com.sony.wifi.direct.DirectManager;

import java.io.IOException;
import java.util.List;

public class WifiTransferActivity extends Activity implements DisplayManager.Listener {
    private static final String DIRECT_IP = "192.168.122.1";

    private TextView modeBadge;
    private TextView batteryText;
    private TextView urlText;
    private TextView credsText;
    private TextView logText;
    private LinearLayout qrWifiContainer;
    private LinearLayout qrUrlContainer;
    private ImageView qrWifiImage;
    private ImageView qrUrlImage;

    private Bitmap qrWifiBmp;
    private Bitmap qrUrlBmp;

    private WifiManager wifiManager;
    private DirectManager directManager;
    private GalleryHttpServer httpServer;
    private BatteryMonitor batteryMonitor;
    private DisplayManager displayManager;
    private float pixelAspect = 1.0f;

    private boolean hotspotMode = true; // true = Camera Wi-Fi Direct Hotspot, false = Phone Hotspot (client)
    private boolean receiversRegistered = false;
    private long resumeTimeMs = 0L;

    private final BroadcastReceiver wifiReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            updateStatus();
        }
    };

    private final BroadcastReceiver directStateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (!hotspotMode || directManager == null) return;
            int state = intent.getIntExtra(DirectManager.EXTRA_DIRECT_STATE, DirectManager.DIRECT_STATE_UNKNOWN);
            if (state == DirectManager.DIRECT_STATE_ENABLED) {
                try {
                    List<DirectConfiguration> configs = directManager.getConfigurations();
                    if (configs == null || configs.isEmpty()) {
                        urlText.setText("No Wi-Fi Direct config on camera");
                        logText.setText("Press Fn/OK to switch to Phone Hotspot mode.");
                    } else {
                        urlText.setText("Starting Hotspot Group...");
                        directManager.startGo(configs.get(configs.size() - 1).getNetworkId());
                    }
                } catch (Throwable t) {
                    urlText.setText("Hotspot error: " + t.getMessage());
                }
            }
        }
    };

    private final BroadcastReceiver groupCreatedReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (!hotspotMode) return;
            DirectConfiguration cfg = (DirectConfiguration) intent.getParcelableExtra(DirectManager.EXTRA_DIRECT_CONFIG);
            String url = "http://" + DIRECT_IP + ":" + GalleryHttpServer.PORT;
            urlText.setText("Open: " + url);
            showUrlQr(url + "/?t=" + (System.currentTimeMillis() / 1000L));
            if (cfg != null) {
                String ssid = cfg.getSsid();
                String pass = cfg.getPreSharedKey();
                credsText.setText("Wi-Fi: " + ssid + "   Pass: " + pass);
                String wifiPayload = "WIFI:T:WPA;S:" + escapeWifi(ssid) + ";P:" + escapeWifi(pass) + ";;";
                showWifiQr(wifiPayload);
            }
            logText.setText("Scan QR 1 to join Wi-Fi, then QR 2 to open gallery.");
        }
    };

    private final BroadcastReceiver groupFailedReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (!hotspotMode) return;
            urlText.setText("Hotspot creation failed");
            logText.setText("Press Fn/OK to switch to Phone Hotspot mode.");
        }
    };

    private final BroadcastReceiver stationReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (!hotspotMode) return;
            String action = intent.getAction();
            if (DirectManager.STA_CONNECTED_ACTION.equals(action)) {
                logText.setText("Phone connected! Scan QR 2 or open http://" + DIRECT_IP + ":" + GalleryHttpServer.PORT);
            } else if (DirectManager.STA_DISCONNECTED_ACTION.equals(action)) {
                logText.setText("Phone disconnected.");
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_wifi);

        modeBadge = (TextView) findViewById(R.id.wifiModeBadge);
        batteryText = (TextView) findViewById(R.id.wifiBatteryText);
        urlText = (TextView) findViewById(R.id.wifiUrlText);
        credsText = (TextView) findViewById(R.id.wifiCredsText);
        logText = (TextView) findViewById(R.id.wifiLogText);
        qrWifiContainer = (LinearLayout) findViewById(R.id.qrWifiContainer);
        qrUrlContainer = (LinearLayout) findViewById(R.id.qrUrlContainer);
        qrWifiImage = (ImageView) findViewById(R.id.qrWifiImage);
        qrUrlImage = (ImageView) findViewById(R.id.qrUrlImage);

        wifiManager = (WifiManager) getSystemService(Context.WIFI_SERVICE);
        try {
            directManager = (DirectManager) getSystemService(DirectManager.WIFI_DIRECT_SERVICE);
        } catch (Throwable t) {
            directManager = null;
            hotspotMode = false;
        }
        httpServer = new GalleryHttpServer(this);
        batteryMonitor = new BatteryMonitor(this, new BatteryMonitor.Listener() {
            @Override
            public void onBatteryChanged(int percent, boolean charging) {
                if (batteryText == null) return;
                String txt = BatteryMonitor.formatText(percent, charging);
                if (txt.length() > 0) {
                    batteryText.setText(txt);
                    batteryText.setTextColor(BatteryMonitor.colorFor(percent, charging));
                    batteryText.setVisibility(View.VISIBLE);
                } else {
                    batteryText.setVisibility(View.GONE);
                }
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumeTimeMs = SystemClock.uptimeMillis();
        setAutoPowerOffMode(false);
        registerAllReceivers();
        batteryMonitor.start();
        displayManager = DisplayManager.create(this);
        displayManager.addListener(this);
        refreshPixelAspect();
        wifiManager.setWifiEnabled(true);
        try {
            httpServer.start();
        } catch (IOException e) {
            urlText.setText("HTTP server error: " + e.getMessage());
        }
        applyWifiMode();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (displayManager != null) {
            displayManager.release();
            displayManager = null;
        }
        batteryMonitor.stop();
        unregisterAllReceivers();
        httpServer.stop();
        if (directManager != null) {
            try { directManager.setDirectEnabled(false); } catch (Throwable ignored) {}
        }
        wifiManager.setWifiEnabled(false);
        setAutoPowerOffMode(true);
        clearQrs();
    }

    @Override
    public void displayChanged(DisplayManager.Display display) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                refreshPixelAspect();
            }
        });
    }

    private void refreshPixelAspect() {
        float pa = 1.0f;
        if (displayManager != null) {
            try {
                DisplayManager.DisplayInfo act = displayManager.getActiveDisplayInfo();
                DisplayManager.DisplayInfo fb = displayManager.getFrameBufferInfo();
                if (act != null && fb != null && act.aspectRatio > 0f && fb.aspectRatio > 0f) {
                    float ratio = act.aspectRatio / fb.aspectRatio;
                    if (ratio > 0.5f && ratio < 2.5f) pa = ratio;
                }
            } catch (Throwable ignored) {}
        }
        pixelAspect = pa;
        int hPx = Math.round(160f * getResources().getDisplayMetrics().density);
        int wPx = Math.max(48, Math.round(hPx / pixelAspect));
        applyQrSize(qrWifiImage, wPx, hPx);
        applyQrSize(qrUrlImage, wPx, hPx);
    }

    private static void applyQrSize(ImageView iv, int w, int h) {
        if (iv == null) return;
        android.view.ViewGroup.LayoutParams lp = iv.getLayoutParams();
        if (lp != null && (lp.width != w || lp.height != h)) {
            lp.width = w;
            lp.height = h;
            iv.setLayoutParams(lp);
        }
    }

    private void showWifiQr(String payload) {
        try {
            Bitmap b = QrCode.toBitmap(payload, 152);
            if (b != null) {
                qrWifiImage.setImageBitmap(b);
                if (qrWifiBmp != null && qrWifiBmp != b) qrWifiBmp.recycle();
                qrWifiBmp = b;
                qrWifiContainer.setVisibility(View.VISIBLE);
            }
        } catch (Throwable ignored) {}
    }

    private void showUrlQr(String url) {
        try {
            Bitmap b = QrCode.toBitmap(url, 152);
            if (b != null) {
                qrUrlImage.setImageBitmap(b);
                if (qrUrlBmp != null && qrUrlBmp != b) qrUrlBmp.recycle();
                qrUrlBmp = b;
                qrUrlContainer.setVisibility(View.VISIBLE);
            }
        } catch (Throwable ignored) {}
    }

    private void clearQrs() {
        qrWifiContainer.setVisibility(View.GONE);
        qrUrlContainer.setVisibility(View.GONE);
        qrWifiImage.setImageBitmap(null);
        qrUrlImage.setImageBitmap(null);
        if (qrWifiBmp != null) { qrWifiBmp.recycle(); qrWifiBmp = null; }
        if (qrUrlBmp != null) { qrUrlBmp.recycle(); qrUrlBmp = null; }
    }

    private static String escapeWifi(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,").replace(":", "\\:");
    }

    private void registerAllReceivers() {
        if (receiversRegistered) return;
        IntentFilter wf = new IntentFilter();
        wf.addAction(WifiManager.WIFI_STATE_CHANGED_ACTION);
        wf.addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION);
        registerReceiver(wifiReceiver, wf);

        if (directManager != null) {
            registerReceiver(directStateReceiver, new IntentFilter(DirectManager.DIRECT_STATE_CHANGED_ACTION));
            registerReceiver(groupCreatedReceiver, new IntentFilter(DirectManager.GROUP_CREATE_SUCCESS_ACTION));
            registerReceiver(groupFailedReceiver, new IntentFilter(DirectManager.GROUP_CREATE_FAILURE_ACTION));
            IntentFilter sf = new IntentFilter();
            sf.addAction(DirectManager.STA_CONNECTED_ACTION);
            sf.addAction(DirectManager.STA_DISCONNECTED_ACTION);
            registerReceiver(stationReceiver, sf);
        }
        receiversRegistered = true;
    }

    private void unregisterAllReceivers() {
        if (!receiversRegistered) return;
        try { unregisterReceiver(wifiReceiver); } catch (Throwable ignored) {}
        if (directManager != null) {
            try { unregisterReceiver(directStateReceiver); } catch (Throwable ignored) {}
            try { unregisterReceiver(groupCreatedReceiver); } catch (Throwable ignored) {}
            try { unregisterReceiver(groupFailedReceiver); } catch (Throwable ignored) {}
            try { unregisterReceiver(stationReceiver); } catch (Throwable ignored) {}
        }
        receiversRegistered = false;
    }

    private void applyWifiMode() {
        clearQrs();
        if (hotspotMode && directManager != null) {
            modeBadge.setText("CAMERA HOTSPOT");
            credsText.setText("");
            urlText.setText("Starting Camera Hotspot...");
            logText.setText("Waiting for Wi-Fi Direct SSID & password...");
            try {
                directManager.setDirectEnabled(true);
            } catch (Throwable t) {
                hotspotMode = false;
                applyWifiMode();
            }
        } else {
            modeBadge.setText("PHONE HOTSPOT");
            credsText.setText("");
            if (directManager != null) {
                try { directManager.setDirectEnabled(false); } catch (Throwable ignored) {}
            }
            updateStatus();
        }
    }

    private void toggleWifiMode() {
        if (directManager == null) return;
        hotspotMode = !hotspotMode;
        applyWifiMode();
    }

    private void updateStatus() {
        if (hotspotMode && directManager != null) return;
        int state = wifiManager.getWifiState();
        if (state == WifiManager.WIFI_STATE_ENABLING) {
            urlText.setText("Enabling Wi-Fi...");
            return;
        }
        if (state != WifiManager.WIFI_STATE_ENABLED) {
            urlText.setText("Wi-Fi off");
            return;
        }
        WifiInfo info = wifiManager.getConnectionInfo();
        int ip = (info != null) ? info.getIpAddress() : 0;
        if (ip != 0) {
            String ipStr = Formatter.formatIpAddress(ip);
            String ssid = info.getSSID() != null ? info.getSSID() : "";
            String url = "http://" + ipStr + ":" + GalleryHttpServer.PORT;
            urlText.setText("Open: " + url);
            credsText.setText("Connected to: " + ssid);
            showUrlQr(url + "/?t=" + (System.currentTimeMillis() / 1000L));
            logText.setText("Scan the QR code to open the gallery on your phone.");
        } else {
            urlText.setText("Connecting to saved Wi-Fi / phone hotspot...");
            logText.setText("Turn on your phone hotspot (saved in camera Wi-Fi settings).");
        }
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        int scan = event.getScanCode();
        if (scan == ScalarInput.ISV_KEY_FN) {
            toggleWifiMode();
            return true;
        }
        if (scan == ScalarInput.ISV_KEY_AEL) {
            if (event.getRepeatCount() == 0 && SystemClock.uptimeMillis() - resumeTimeMs > 250L) {
                finish();
            }
            return true;
        }
        if (scan == ScalarInput.ISV_KEY_PLAY
                || scan == ScalarInput.ISV_KEY_MENU
                || scan == ScalarInput.ISV_KEY_SK1
                || scan == ScalarInput.ISV_KEY_DELETE
                || scan == ScalarInput.ISV_KEY_SK2
                || keyCode == KeyEvent.KEYCODE_BACK
                || keyCode == KeyEvent.KEYCODE_MENU) {
            finish();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    private void setAutoPowerOffMode(boolean enable) {
        Intent intent = new Intent("com.android.server.DAConnectionManagerService.apo");
        intent.putExtra("apo_info", enable ? "APO/NORMAL" : "APO/NO");
        sendBroadcast(intent);
    }
}
