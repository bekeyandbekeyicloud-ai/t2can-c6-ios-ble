package ai.bekey.t2canconfig;

import android.Manifest;
import android.annotation.SuppressLint;
import android.bluetooth.*;
import android.bluetooth.le.*;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;

@SuppressLint("MissingPermission") // MainActivity checks runtime BLE permissions before every entry.
final class T2CanBle {
    interface StateListener { void onState(String text, boolean ready); }
    interface Reply { void onReply(int status, byte[] body, String error); }

    static final UUID SERVICE = UUID.fromString("7D2EA001-4F58-4F84-A2D7-13A9B5A33050");
    static final UUID REQUEST = UUID.fromString("7D2EA002-4F58-4F84-A2D7-13A9B5A33050");
    static final UUID RESPONSE = UUID.fromString("7D2EA003-4F58-4F84-A2D7-13A9B5A33050");
    private static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");
    private static final int HEADER = 8;

    private final Context context;
    private final StateListener listener;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final BluetoothManager manager;
    private BluetoothLeScanner scanner;
    private BluetoothGatt gatt;
    private BluetoothGattCharacteristic requestChar;
    private int mtu = 23;
    private int nextId = 1;
    private Pending pending;
    private final ArrayDeque<byte[]> writes = new ArrayDeque<>();
    private boolean writing;

    private static final class Pending {
        int id;
        int status;
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        Reply reply;
        Runnable timeout;
    }

    T2CanBle(Context context, StateListener listener) {
        this.context = context;
        this.listener = listener;
        manager = context.getSystemService(BluetoothManager.class);
    }

    @SuppressLint("MissingPermission")
    void scan() {
        disconnect();
        BluetoothAdapter adapter = manager.getAdapter();
        if (adapter == null || !adapter.isEnabled()) {
            listener.onState("请开启蓝牙", false);
            return;
        }
        listener.onState("搜索 T2CAN…", false);
        scanner = adapter.getBluetoothLeScanner();
        ScanFilter filter = new ScanFilter.Builder().setServiceUuid(new ParcelUuid(SERVICE)).build();
        scanner.startScan(Collections.singletonList(filter),
                new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), scanCallback);
        handler.postDelayed(() -> {
            if (gatt == null && scanner != null) {
                scanner.stopScan(scanCallback);
                listener.onState("未找到 T2CAN，点此重试", false);
            }
        }, 12000);
    }

    @SuppressLint("MissingPermission")
    void disconnect() {
        if (scanner != null) scanner.stopScan(scanCallback);
        scanner = null;
        if (gatt != null) { gatt.disconnect(); gatt.close(); }
        gatt = null;
        requestChar = null;
        fail("蓝牙连接已断开");
    }

    @SuppressLint("MissingPermission")
    void request(String method, String path, byte[] body, Reply reply) {
        if (gatt == null || requestChar == null) {
            reply.onReply(503, new byte[0], "蓝牙尚未连接");
            return;
        }
        if (pending != null) {
            reply.onReply(503, new byte[0], "上一条请求尚未完成");
            return;
        }
        int id = nextId++;
        byte[] pathBytes = path.getBytes(StandardCharsets.UTF_8);
        byte[] payload = new byte[pathBytes.length + 1 + body.length];
        System.arraycopy(pathBytes, 0, payload, 0, pathBytes.length);
        payload[pathBytes.length] = 0x0A;
        System.arraycopy(body, 0, payload, pathBytes.length + 1, body.length);
        int chunk = Math.max(1, Math.min(180, mtu - 3) - HEADER);
        for (int offset = 0; offset < payload.length; offset += chunk) {
            int count = Math.min(chunk, payload.length - offset);
            int flags = offset == 0 ? 1 : 0;
            if (offset + count == payload.length) flags |= 2;
            byte[] frame = new byte[HEADER + count];
            frame[0] = (byte) 0xA5; frame[1] = 1; frame[2] = (byte) flags;
            frame[3] = (byte) (method.equalsIgnoreCase("GET") ? 0 : 1);
            putInt(frame, 4, id);
            System.arraycopy(payload, offset, frame, HEADER, count);
            writes.add(frame);
        }
        pending = new Pending();
        pending.id = id;
        pending.reply = reply;
        pending.timeout = () -> fail("模块响应超时");
        handler.postDelayed(pending.timeout, 12000);
        writeNext();
    }

    private final ScanCallback scanCallback = new ScanCallback() {
        @SuppressLint("MissingPermission")
        @Override public void onScanResult(int callbackType, ScanResult result) {
            if (scanner != null) scanner.stopScan(this);
            scanner = null;
            listener.onState("正在连接…", false);
            gatt = result.getDevice().connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE);
        }
        @Override public void onScanFailed(int errorCode) {
            listener.onState("蓝牙扫描失败：" + errorCode, false);
        }
    };

    private final BluetoothGattCallback gattCallback = new BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        @Override public void onConnectionStateChange(BluetoothGatt value, int status, int state) {
            handler.post(() -> {
                if (status == BluetoothGatt.GATT_SUCCESS && state == BluetoothProfile.STATE_CONNECTED) {
                    listener.onState("读取服务…", false);
                    if (!value.requestMtu(185)) value.discoverServices();
                } else {
                    listener.onState("连接已断开", false);
                    requestChar = null;
                    fail("蓝牙连接已断开");
                }
            });
        }

        @Override public void onMtuChanged(BluetoothGatt g, int value, int status) {
            if (status == BluetoothGatt.GATT_SUCCESS) mtu = value;
            g.discoverServices();
        }

        @SuppressLint("MissingPermission")
        @Override public void onServicesDiscovered(BluetoothGatt value, int status) {
            handler.post(() -> {
                BluetoothGattService service = value.getService(SERVICE);
                if (status != BluetoothGatt.GATT_SUCCESS || service == null) {
                    listener.onState("未找到配置服务", false); return;
                }
                requestChar = service.getCharacteristic(REQUEST);
                BluetoothGattCharacteristic response = service.getCharacteristic(RESPONSE);
                if (requestChar == null || response == null) {
                    listener.onState("配置特征不完整", false); return;
                }
                value.setCharacteristicNotification(response, true);
                BluetoothGattDescriptor descriptor = response.getDescriptor(CCCD);
                if (descriptor == null) { listener.onState("无法订阅响应", false); return; }
                descriptor.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                value.writeDescriptor(descriptor);
            });
        }

        @Override public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int status) {
            handler.post(() -> listener.onState(status == BluetoothGatt.GATT_SUCCESS ? "已连接" : "订阅响应失败",
                    status == BluetoothGatt.GATT_SUCCESS));
        }

        @Override public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {
            handler.post(() -> {
                writing = false;
                if (status != BluetoothGatt.GATT_SUCCESS) fail("蓝牙写入失败：" + status);
                else writeNext();
            });
        }

        @Override public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c, byte[] value) {
            handler.post(() -> receive(value));
        }

        @SuppressWarnings("deprecation")
        @Override public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) {
            handler.post(() -> receive(c.getValue()));
        }
    };

    @SuppressLint("MissingPermission")
    private void writeNext() {
        if (writing || writes.isEmpty() || gatt == null || requestChar == null) return;
        byte[] value = writes.removeFirst();
        writing = true;
        requestChar.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
        requestChar.setValue(value);
        if (!gatt.writeCharacteristic(requestChar)) {
            writing = false;
            fail("蓝牙写入启动失败");
        }
    }

    private void receive(byte[] value) {
        if (pending == null || value == null || value.length < 10 ||
                (value[0] & 0xFF) != 0x5A || value[1] != 1) return;
        int id = getInt(value, 4);
        if (id != pending.id) return;
        pending.status = (value[8] & 0xFF) | ((value[9] & 0xFF) << 8);
        pending.body.write(value, 10, value.length - 10);
        if ((value[2] & 2) != 0) {
            Pending done = pending;
            handler.removeCallbacks(done.timeout);
            pending = null;
            done.reply.onReply(done.status, done.body.toByteArray(), null);
        }
    }

    private void fail(String error) {
        writes.clear(); writing = false;
        if (pending == null) return;
        Pending failed = pending;
        handler.removeCallbacks(failed.timeout);
        pending = null;
        failed.reply.onReply(503, new byte[0], error);
    }

    private static void putInt(byte[] value, int offset, int number) {
        for (int i = 0; i < 4; i++) value[offset + i] = (byte) (number >> (8 * i));
    }
    private static int getInt(byte[] value, int offset) {
        return (value[offset] & 0xFF) | ((value[offset + 1] & 0xFF) << 8) |
                ((value[offset + 2] & 0xFF) << 16) | ((value[offset + 3] & 0xFF) << 24);
    }
}
