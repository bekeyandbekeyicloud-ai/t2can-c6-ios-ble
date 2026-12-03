package ai.bekey.t2canconfig;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Bundle;
import android.util.Base64;
import android.view.ViewGroup;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.widget.*;

import java.nio.charset.StandardCharsets;

public final class MainActivity extends Activity {
    private WebView webView;
    private TextView status;
    private Button connect;
    private T2CanBle ble;

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.rgb(243, 243, 241));

        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(android.view.Gravity.CENTER_VERTICAL);
        int pad = dp(10);
        bar.setPadding(pad, dp(4), pad, dp(4));
        status = new TextView(this);
        status.setText("等待蓝牙");
        status.setTextSize(13);
        bar.addView(status, new LinearLayout.LayoutParams(0, dp(44), 1));
        connect = new Button(this);
        connect.setText("连接");
        bar.addView(connect, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)));
        root.addView(bar);

        webView = new WebView(this);
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setDefaultTextEncodingName("UTF-8");
        webView.addJavascriptInterface(new WebBridge(), "T2CANAndroid");
        root.addView(webView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);

        ble = new T2CanBle(this, (text, ready) -> runOnUiThread(() -> {
            status.setText(text);
            connect.setText(ready ? "已连接" : "重试");
            connect.setEnabled(!ready);
        }));
        connect.setOnClickListener(v -> beginBluetooth());
        webView.loadUrl("file:///android_asset/dashboard.html");
        beginBluetooth();
    }

    private void beginBluetooth() {
        if (android.os.Build.VERSION.SDK_INT >= 31 &&
                (checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED ||
                 checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED)) {
            requestPermissions(new String[]{Manifest.permission.BLUETOOTH_SCAN,
                    Manifest.permission.BLUETOOTH_CONNECT}, 100);
        } else if (android.os.Build.VERSION.SDK_INT < 31 &&
                checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION}, 100);
        } else ble.scan();
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == 100 && results.length > 0) {
            for (int result : results) if (result != PackageManager.PERMISSION_GRANTED) {
                status.setText("需要附近设备权限"); return;
            }
            ble.scan();
        }
    }

    @Override protected void onDestroy() {
        if (ble != null) ble.disconnect();
        if (webView != null) webView.destroy();
        super.onDestroy();
    }

    public final class WebBridge {
        @JavascriptInterface public void request(String id, String method, String path, String body) {
            runOnUiThread(() -> ble.request(method, path, body.getBytes(StandardCharsets.UTF_8),
                    (code, data, error) -> resolve(id, code, data, error)));
        }
    }

    private void resolve(String id, int code, byte[] body, String error) {
        String body64 = Base64.encodeToString(body, Base64.NO_WRAP);
        String error64 = Base64.encodeToString((error == null ? "" : error).getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
        String safeId = id.replace("\\", "\\\\").replace("'", "\\'");
        runOnUiThread(() -> webView.evaluateJavascript(
                "window.__t2canResolve('" + safeId + "'," + code + ",'" + body64 + "','" + error64 + "')", null));
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
