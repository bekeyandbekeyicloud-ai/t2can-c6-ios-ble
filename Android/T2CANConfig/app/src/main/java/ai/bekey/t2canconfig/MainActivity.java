package ai.bekey.t2canconfig;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.util.Base64;
import android.view.ViewGroup;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.widget.*;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

public final class MainActivity extends Activity {
    private WebView webView;
    private TextView status;
    private Button connect;
    private Button upgrade;
    private boolean otaUploading;
    private T2CanBle ble;
    private boolean showingP4;
    private String diagnosticPath;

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
        upgrade = new Button(this);
        upgrade.setText("升级固件");
        upgrade.setEnabled(false);
        bar.addView(upgrade, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)));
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
            connect.setEnabled(!ready && !otaUploading);
            upgrade.setEnabled(ready && !otaUploading);
            if (ready && ble.isP4Device() != showingP4) {
                showingP4 = ble.isP4Device();
                webView.loadUrl(showingP4 ? "file:///android_asset/p4_dashboard.html" :
                        "file:///android_asset/dashboard.html");
            }
        }));
        connect.setOnClickListener(v -> beginBluetooth());
        upgrade.setOnClickListener(v -> chooseFirmware());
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

    private void chooseFirmware() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        startActivityForResult(intent, 101);
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == 102) {
            final String path = diagnosticPath;
            diagnosticPath = null;
            if (resultCode == RESULT_OK && data != null && data.getData() != null && path != null)
                downloadDiagnosticTo(data.getData(), path);
            return;
        }
        if (requestCode != 101 || resultCode != RESULT_OK || data == null ||
                data.getData() == null || otaUploading) return;
        final Uri uri = data.getData();
        otaUploading = true;
        upgrade.setEnabled(false);
        connect.setEnabled(false);
        status.setText("正在读取固件…");
        new Thread(() -> {
            try (InputStream input = getContentResolver().openInputStream(uri);
                 ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                if (input == null) throw new IllegalArgumentException("无法读取所选文件");
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (output.size() + count > 3 * 1024 * 1024)
                        throw new IllegalArgumentException("固件超过 3 MiB");
                    output.write(buffer, 0, count);
                }
                byte[] image = output.toByteArray();
                runOnUiThread(() -> ble.uploadFirmware(image,
                        (sent, total) -> status.setText("固件上传 " + (sent * 100 / total) + "%"),
                        (code, body, error) -> {
                            otaUploading = false;
                            upgrade.setEnabled(code != 503);
                            connect.setEnabled(code == 503);
                            status.setText(error != null ? error : code == 200 ?
                                    "升级完成，等待模块重启" :
                                    "升级失败：" + code + " " + new String(body, StandardCharsets.UTF_8));
                        }));
            } catch (Exception error) {
                runOnUiThread(() -> {
                    otaUploading = false;
                    upgrade.setEnabled(true);
                    status.setText(error.getMessage());
                });
            }
        }, "FirmwareReader").start();
    }

    public final class WebBridge {
        @JavascriptInterface public void request(String id, String method, String path, String body) {
            runOnUiThread(() -> ble.request(method, path, body.getBytes(StandardCharsets.UTF_8),
                    (code, data, error) -> resolve(id, code, data, error)));
        }
        @JavascriptInterface public void downloadDiagnostic(String path, String filename) {
            runOnUiThread(() -> {
                if (!showingP4 || !diagnosticPathAllowed(path) ||
                        !filename.matches("[A-Za-z0-9_.-]{1,80}")) {
                    status.setText("无效诊断文件"); return;
                }
                diagnosticPath = path;
                Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType(path.endsWith(".json") || path.contains("type=json") ?
                        "application/json" : "text/plain");
                intent.putExtra(Intent.EXTRA_TITLE, filename);
                startActivityForResult(intent, 102);
            });
        }
    }

    private static boolean diagnosticPathAllowed(String path) {
        return path.matches("/api/blackbox/file\\?slot=[0-4]&sequence=[1-9][0-9]{0,9}&type=(log|json)") ||
                path.matches("/api/system/(boot-capture\\.csv|can-errors\\.json|cana-tx\\.csv|canb-tx\\.csv)") ||
                path.equals("/api/s3xy/log.csv");
    }

    private void downloadDiagnosticTo(Uri destination, String path) {
        status.setText("正在通过诊断 Wi-Fi 下载…");
        new Thread(() -> {
            HttpURLConnection connection = null;
            try {
                connection = (HttpURLConnection) new URL("http://192.168.4.1" + path).openConnection();
                connection.setConnectTimeout(5000);
                connection.setReadTimeout(30000);
                if (connection.getResponseCode() != 200)
                    throw new IllegalStateException("HTTP " + connection.getResponseCode());
                try (InputStream input = connection.getInputStream();
                     OutputStream output = getContentResolver().openOutputStream(destination)) {
                    if (output == null) throw new IllegalStateException("无法保存文件");
                    byte[] buffer = new byte[8192]; int count;
                    while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
                }
                runOnUiThread(() -> status.setText("诊断文件已保存"));
            } catch (Exception error) {
                runOnUiThread(() -> status.setText("诊断下载失败：" + error.getMessage()));
            } finally { if (connection != null) connection.disconnect(); }
        }, "DiagnosticDownload").start();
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
