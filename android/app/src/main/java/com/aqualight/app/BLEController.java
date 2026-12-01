package com.aqualight.app;

import android.Manifest;
import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanRecord;
import android.bluetooth.le.ScanResult;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Android counterpart of the macOS CoreBluetooth controller.
 * Keeps a single write queue and reassembles notifications by FE 01 + LEN.
 */
public final class BLEController {

    private static final String TAG = "AquaLight";

    public interface Listener {
        void onStatus(String text, boolean connected);

        void onState(LampProtocol.State state);
    }

    private static final UUID SERVICE_UUID =
            UUID.fromString("FA879AF4-D601-420C-B2B4-07FFB528DDE3");
    private static final UUID WRITE_UUID =
            UUID.fromString("B02EAEAA-F6BC-4A7E-BC94-F7B7FC8DED0B");
    private static final UUID NOTIFY_UUID =
            UUID.fromString("10E2FDE2-D7FE-4845-B3F3-A32010EBB095");
    private static final UUID CCCD_UUID =
            UUID.fromString("00002902-0000-1000-8000-00805F9B34FB");

    private static final long SCAN_TIMEOUT_MS = 15_000L;

    private final Context context;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ArrayDeque<byte[]> writeQueue = new ArrayDeque<>();
    private final ByteArrayOutputStream receiveBuffer = new ByteArrayOutputStream();

    private BluetoothAdapter adapter;
    private BluetoothLeScanner scanner;
    private BluetoothGatt gatt;
    private BluetoothGattCharacteristic writeChar;
    private BluetoothGattCharacteristic notifyChar;

    private boolean started;
    private boolean scanning;
    private boolean connected;
    private boolean writing;

    private final Runnable scanTimeout = () -> {
        if (scanning && !connected) {
            stopScan();
            status("未发现水族灯", false);
        }
    };

    public BLEController(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
        BluetoothManager manager =
                (BluetoothManager) context.getSystemService(Context.BLUETOOTH_SERVICE);
        adapter = manager != null ? manager.getAdapter() : BluetoothAdapter.getDefaultAdapter();
    }

    public boolean isBluetoothEnabled() {
        return adapter != null && adapter.isEnabled();
    }

    public boolean isConnected() {
        return connected;
    }

    public void start() {
        if (started) return;
        started = true;
        if (adapter == null) {
            status("设备不支持蓝牙", false);
            return;
        }
        if (!adapter.isEnabled()) {
            status("请开启蓝牙", false);
            return;
        }
        startScan();
    }

    public void stop() {
        stopScan();
        closeGatt();
        started = false;
        connected = false;
        writeQueue.clear();
        writing = false;
    }

    public static List<String> missingPermissions(Context context) {
        List<String> missing = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (context.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN)
                    != PackageManager.PERMISSION_GRANTED) {
                missing.add(Manifest.permission.BLUETOOTH_SCAN);
            }
            if (context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                    != PackageManager.PERMISSION_GRANTED) {
                missing.add(Manifest.permission.BLUETOOTH_CONNECT);
            }
        } else if (context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {
            missing.add(Manifest.permission.ACCESS_FINE_LOCATION);
        }
        return missing;
    }

    @SuppressLint("MissingPermission")
    private void startScan() {
        if (missingPermissions(context).size() > 0) {
            status("需要蓝牙权限", false);
            return;
        }
        if (adapter == null || !adapter.isEnabled()) {
            status("请开启蓝牙", false);
            return;
        }
        scanner = adapter.getBluetoothLeScanner();
        if (scanner == null) {
            status("蓝牙扫描不可用", false);
            return;
        }
        stopScan();
        scanning = true;
        status("正在扫描水族灯…", false);
        try {
            scanner.startScan(scanCallback);
        } catch (SecurityException e) {
            scanning = false;
            status("扫描权限被拒绝", false);
            return;
        }
        main.removeCallbacks(scanTimeout);
        main.postDelayed(scanTimeout, SCAN_TIMEOUT_MS);
    }

    @SuppressLint("MissingPermission")
    private void stopScan() {
        main.removeCallbacks(scanTimeout);
        if (scanner != null && scanning) {
            try {
                scanner.stopScan(scanCallback);
            } catch (SecurityException ignored) {
                // Permission can disappear while the app is being revoked.
            }
        }
        scanning = false;
    }

    private final ScanCallback scanCallback = new ScanCallback() {
        @SuppressLint("MissingPermission")
        @Override
        public void onScanResult(int callbackType, ScanResult result) {
            if (!scanning || result == null) return;
            BluetoothDevice device = result.getDevice();
            String name = null;
            try {
                name = device.getName();
            } catch (SecurityException ignored) {
                // Fall through to the scan record.
            }
            if (name == null) {
                ScanRecord record = result.getScanRecord();
                if (record != null) name = record.getDeviceName();
            }
            if (name == null) return;

            String upper = name.toUpperCase(Locale.ROOT);
            if (!upper.contains("LBY") && !upper.contains("AQUA") && !name.contains("水族")) {
                return;
            }

            stopScan();
            status("发现 " + name + "，正在连接…", false);
            connect(device);
        }

        @Override
        public void onScanFailed(int errorCode) {
            scanning = false;
            status("扫描失败（" + errorCode + "）", false);
        }
    };

    @SuppressLint("MissingPermission")
    private void connect(BluetoothDevice device) {
        if (missingPermissions(context).size() > 0) {
            status("需要蓝牙连接权限", false);
            return;
        }
        closeGatt();
        connected = false;
        writeQueue.clear();
        receiveBuffer.reset();
        status("正在连接 " + LampProtocol.DEVICE_NAME + "…", false);
        gatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE);
    }

    private final BluetoothGattCallback gattCallback = new BluetoothGattCallback() {
        @Override
        public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                connected = true;
                status("已连接 · 发现服务", true);
                main.post(g::discoverServices);
            } else {
                connected = false;
                writing = false;
                writeQueue.clear();
                status("已断开", false);
                if (g != null) g.close();
                if (gatt == g) gatt = null;
            }
        }

        @Override
        public void onServicesDiscovered(BluetoothGatt g, int status) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                status("服务发现失败", false);
                return;
            }

            writeChar = null;
            notifyChar = null;
            List<BluetoothGattService> services;
            BluetoothGattService known = g.getService(SERVICE_UUID);
            if (known != null) {
                services = Collections.singletonList(known);
            } else {
                services = g.getServices();
            }

            for (BluetoothGattService service : services) {
                for (BluetoothGattCharacteristic c : service.getCharacteristics()) {
                    if (WRITE_UUID.equals(c.getUuid())) {
                        writeChar = c;
                    } else if (writeChar == null && (c.getProperties()
                            & (BluetoothGattCharacteristic.PROPERTY_WRITE
                            | BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE)) != 0) {
                        writeChar = c;
                    }
                    if (NOTIFY_UUID.equals(c.getUuid())) {
                        notifyChar = c;
                    } else if (notifyChar == null && (c.getProperties()
                            & (BluetoothGattCharacteristic.PROPERTY_NOTIFY
                            | BluetoothGattCharacteristic.PROPERTY_INDICATE)) != 0) {
                        notifyChar = c;
                    }
                }
            }

            if (writeChar == null) {
                status("未找到写入特征", false);
                return;
            }
            status("GATT 就绪", true);
            enableNotify(g);
            main.postDelayed(() -> write(LampProtocol.queryInfo()), 450);
            main.postDelayed(() -> refresh(0), 900);
        }

        @SuppressLint("MissingPermission")
        @Override
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic ch,
                                            byte[] value) {
            consume(value);
        }

        @SuppressWarnings("deprecation")
        @Override
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic ch) {
            consume(ch.getValue());
        }

        @Override
        public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic ch,
                                          int status) {
            writing = false;
            main.post(BLEController.this::drainQueue);
        }
    };

    @SuppressLint("MissingPermission")
    private void enableNotify(BluetoothGatt g) {
        if (notifyChar == null) return;
        try {
            g.setCharacteristicNotification(notifyChar, true);
            BluetoothGattDescriptor descriptor = notifyChar.getDescriptor(CCCD_UUID);
            if (descriptor != null) {
                descriptor.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                g.writeDescriptor(descriptor);
            }
        } catch (SecurityException ignored) {
            status("通知订阅失败", false);
        }
    }

    private synchronized void consume(byte[] chunk) {
        if (chunk == null || chunk.length == 0) return;
        receiveBuffer.write(chunk, 0, chunk.length);
        byte[] all = receiveBuffer.toByteArray();
        int offset = 0;

        while (all.length - offset >= 4) {
            if ((all[offset] & 0xFF) != 0xFE || (all[offset + 1] & 0xFF) != 0x01) {
                offset++;
                continue;
            }
            int len = ((all[offset + 2] & 0xFF) << 8) | (all[offset + 3] & 0xFF);
            int total = 4 + len;
            if (all.length - offset < total) break;
            byte[] frame = Arrays.copyOfRange(all, offset, offset + total);
            offset += total;
            handleFrame(frame);
        }

        if (offset > 0) {
            receiveBuffer.reset();
            receiveBuffer.write(all, offset, all.length - offset);
        }
    }

    private void handleFrame(byte[] frame) {
        if (frame.length < 6) return;
        int cmd1 = frame[4] & 0xFF;
        int cmd2 = frame[5] & 0xFF;
        if (cmd1 == 0x32 && cmd2 == 0x02) {
            byte[] payload = Arrays.copyOfRange(frame, 6, frame.length);
            LampProtocol.State state = LampProtocol.parseState(payload);
            if (state != null) {
                main.post(() -> listener.onState(state));
            }
        }
    }

    public void write(byte[] data) {
        if (data == null) return;
        synchronized (writeQueue) {
            writeQueue.add(data);
        }
        main.post(this::drainQueue);
    }

    @SuppressLint("MissingPermission")
    private void drainQueue() {
        if (writing) return;
        BluetoothGatt g = gatt;
        BluetoothGattCharacteristic ch = writeChar;
        if (g == null || ch == null || !connected) return;

        byte[] next;
        synchronized (writeQueue) {
            next = writeQueue.poll();
        }
        if (next == null) return;

        writing = true;
        try {
            ch.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
            ch.setValue(next);
            if (!g.writeCharacteristic(ch)) {
                writing = false;
                main.postDelayed(this::drainQueue, 80);
            }
        } catch (SecurityException e) {
            writing = false;
            status("写入权限被拒绝", false);
        }
    }

    public void refresh(long delayMs) {
        main.postDelayed(() -> write(LampProtocol.queryState()), delayMs);
    }

    public void setPower(boolean on) {
        write(LampProtocol.power(on));
        refresh(450);
    }

    public void setScene(int index) {
        write(LampProtocol.scene(index));
        refresh(550);
    }

    public void setBrightness(int value) {
        write(LampProtocol.brightness(value));
        refresh(450);
    }

    public void setRGB(int r, int g, int b) {
        write(LampProtocol.rgb(r, g, b));
        refresh(550);
    }

    public void setTimer(int onHour, int onMinute, int offHour, int offMinute) {
        write(LampProtocol.timer(onHour, onMinute, offHour, offMinute));
        refresh(550);
    }

    public void setTimerOff() {
        write(LampProtocol.timerOff());
        refresh(450);
    }

    public void sendCustom(String text) {
        byte[] data = LampProtocol.parseHex(text);
        if (data == null) {
            status("自定义帧格式无效", connected);
            return;
        }
        write(data);
        refresh(550);
    }

    public void rescan() {
        closeGatt();
        connected = false;
        status("重新扫描…", false);
        main.postDelayed(this::startScan, 450);
    }

    public void disconnect() {
        closeGatt();
        connected = false;
        status("已断开", false);
    }

    @SuppressLint("MissingPermission")
    private void closeGatt() {
        stopScan();
        if (gatt != null) {
            try {
                gatt.disconnect();
                gatt.close();
            } catch (SecurityException ignored) {
                // Nothing to do if the permission was revoked.
            }
            gatt = null;
        }
        writeChar = null;
        notifyChar = null;
        writing = false;
        synchronized (writeQueue) {
            writeQueue.clear();
        }
        receiveBuffer.reset();
    }

    private void status(String text, boolean isConnected) {
        Log.d(TAG, text);
        main.post(() -> listener.onStatus(text, isConnected));
    }
}
