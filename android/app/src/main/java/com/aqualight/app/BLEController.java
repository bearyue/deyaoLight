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
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanSettings;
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
import java.util.GregorianCalendar;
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
        void onStatus(String text, boolean connected, boolean connecting);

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
    private static final long CONNECTION_TIMEOUT_MS = 15_000L;
    private static final long REFRESH_TIMEOUT_MS = 5_000L;
    private static final long GATT_CLOSE_SETTLE_MS = 600L;
    private static final int MAX_WRITE_ATTEMPTS = 3;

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
    /** The last device object obtained from a scan. Reuse it for connection retries
     * instead of starting another scan (Android throttles scans aggressively). */
    private BluetoothDevice gatewayDevice;

    private ScanCallback activeScan;
    private boolean subscribed;
    private boolean refreshing;
    private boolean connected;
    private boolean writing;
    private int writeAttempts;
    private boolean gatewaySession;
    private GatewayListener gatewayListener;
    private String deviceAddress;
    private String deviceName;
    private String gatewayAddress;
    private int gatewayDirectRetries;
    private int sessionGeneration;

    public interface GatewayListener {
        void onReady();
        void onFailure(String message);
        void onState(LampProtocol.State state);
        void onWriteComplete();
    }

    public String currentAddress() { return connected ? deviceAddress : null; }
    public String currentName() { return connected ? deviceName : null; }

    @SuppressLint("MissingPermission")
    public void connectGateway(String address, GatewayListener callback) {
        closeGatt();
        gatewaySession = true;
        gatewayListener = callback;
        if (!missingPermissions(context).isEmpty() || !isBluetoothEnabled()) {
            failConnection("蓝牙不可用或缺少权限");
            return;
        }
        if (!BluetoothAdapter.checkBluetoothAddress(address)) {
            failConnection("目标地址无效");
            return;
        }
        gatewayAddress = address;
        gatewayDirectRetries = 0;
        BluetoothDevice cached = gatewayDevice;
        if (cached == null) {
            try {
                // The selected address is persisted by the app. A fresh
                // BluetoothDevice handle lets a restarted service connect directly
                // without paying the five-second scan timeout first.
                cached = adapter.getRemoteDevice(address);
                gatewayDevice = cached;
            } catch (IllegalArgumentException ignored) {
                cached = null;
            }
        }
        if (cached != null && cached.getAddress().equalsIgnoreCase(address)) {
            BluetoothDevice directDevice = cached;
            Log.d(TAG, "使用已缓存设备直接连接，跳过扫描");
            main.postDelayed(() -> {
                if (gatewaySession && gatewayListener == callback) {
                    connectDiscovered(directDevice, LampProtocol.DEVICE_NAME);
                }
            }, 300L);
            return;
        }
        startScan();
    }

    /**
     * Retry a gateway connection without scanning again when the target was already
     * discovered for this request. Repeated scan/connect cycles are a common trigger
     * for Android's generic GATT status 133 and the scan throttle.
     */
    @SuppressLint("MissingPermission")
    public void retryGateway(String address, GatewayListener callback) {
        closeGatt();
        gatewaySession = true;
        gatewayListener = callback;
        gatewayAddress = address;
        if (!missingPermissions(context).isEmpty() || !isBluetoothEnabled()) {
            failConnection("蓝牙不可用或缺少权限");
            return;
        }
        BluetoothDevice device = gatewayDevice;
        int directRetry = gatewayDirectRetries++;
        if (device == null || !device.getAddress().equalsIgnoreCase(address) || directRetry >= 2) {
            // No scan result yet (for example, the first scan timed out).
            startScan();
            return;
        }
        Log.d(TAG, "使用已发现设备直接重连，避免重复扫描");
        main.postDelayed(() -> {
            if (gatewaySession && gatewayListener == callback) {
                connectDiscovered(device, deviceName == null ? LampProtocol.DEVICE_NAME : deviceName);
            }
        }, 1200L);
    }

    private final Runnable scanTimeout = () -> {
        stopScan();
        scanFailure(isBluetoothEnabled() ? "未发现水族灯，请靠近后重试" : "蓝牙已关闭，请开启后重试");
    };

    private void scanFailure(String message) {
        if (gatewaySession) failConnection(message);
        else status(message);
    }

    private final Runnable connectionTimeout = () -> failConnection("连接超时，请重试");
    private final Runnable refreshTimeout = () -> {
        refreshing = false;
        status("刷新超时，请重试");
    };

    public BLEController(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
        BluetoothManager manager =
                (BluetoothManager) context.getSystemService(Context.BLUETOOTH_SERVICE);
        adapter = manager != null ? manager.getAdapter() : BluetoothAdapter.getDefaultAdapter();
    }

    @SuppressLint("MissingPermission")
    public boolean isBluetoothEnabled() {
        return adapter != null && adapter.isEnabled();
    }

    public void stop() {
        closeGatt();
    }

    /** Allow the controller time to send the BLE disconnect before closing the client. */
    @SuppressLint("MissingPermission")
    public void stopGracefully(Runnable onClosed) {
        BluetoothGatt oldGatt = gatt;
        gatt = null;
        closeGatt();
        if (oldGatt == null) {
            onClosed.run();
            return;
        }
        try {
            oldGatt.disconnect();
        } catch (SecurityException ignored) {
        }
        main.postDelayed(() -> {
            try {
                oldGatt.close();
            } catch (SecurityException ignored) {
            }
            onClosed.run();
        }, GATT_CLOSE_SETTLE_MS);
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
        if (!missingPermissions(context).isEmpty()) {
            scanFailure("需要蓝牙权限");
            return;
        }
        if (adapter == null) {
            scanFailure("设备不支持蓝牙");
            return;
        }
        if (!isBluetoothEnabled()) {
            scanFailure("请开启蓝牙");
            return;
        }
        scanner = adapter.getBluetoothLeScanner();
        if (scanner == null) {
            scanFailure("蓝牙扫描不可用");
            return;
        }
        activeScan = new ScanCallback() {
            @Override
            public void onScanResult(int callbackType, ScanResult result) {
                main.post(() -> {
                    if (activeScan == this && result != null) onDeviceFound(result);
                });
            }

            @Override
            public void onScanFailed(int errorCode) {
                main.post(() -> {
                    if (activeScan != this) return;
                    stopScan();
                    scanFailure("扫描失败（" + errorCode + "），请重试");
                });
            }
        };
        try {
            if (gatewaySession) {
                ScanFilter filter = new ScanFilter.Builder().setDeviceAddress(gatewayAddress).build();
                ScanSettings settings = new ScanSettings.Builder()
                        .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build();
                scanner.startScan(Collections.singletonList(filter), settings, activeScan);
            } else {
                scanner.startScan(activeScan);
            }
            status("正在扫描水族灯…");
            main.postDelayed(scanTimeout, gatewaySession ? 5_000L : SCAN_TIMEOUT_MS);
        } catch (SecurityException | IllegalStateException e) {
            stopScan();
            scanFailure("无法开始扫描，请检查蓝牙和权限");
        }
    }

    @SuppressLint("MissingPermission")
    private void stopScan() {
        main.removeCallbacks(scanTimeout);
        ScanCallback callback = activeScan;
        activeScan = null;
        if (scanner != null && callback != null) {
            try {
                scanner.stopScan(callback);
            } catch (SecurityException | IllegalStateException ignored) {
                // Bluetooth or its permissions can change during a scan.
            }
        }
        scanner = null;
    }

    @SuppressLint("MissingPermission")
    private void onDeviceFound(ScanResult result) {
        BluetoothDevice device = result.getDevice();
        ScanRecord record = result.getScanRecord();
        String name = record != null ? record.getDeviceName() : null;
        try {
            if (gatewaySession) {
                if (!device.getAddress().equalsIgnoreCase(gatewayAddress)) return;
                if (name == null) name = LampProtocol.DEVICE_NAME;
            } else {
                if (name == null) name = device.getName();
                if (name == null) return;
                String upper = name.toUpperCase(Locale.ROOT);
                if (!upper.contains("LBY") && !upper.contains("AQUA") && !name.contains("水族")) return;
            }

            stopScan();
            deviceAddress = device.getAddress();
            deviceName = name;
            if (gatewaySession) {
                gatewayDevice = device;
                gatewayDirectRetries = 0;
                Log.d(TAG, "目标灯信号 RSSI=" + result.getRssi() + " dBm");
                int generation = sessionGeneration;
                String foundName = name;
                main.postDelayed(() -> {
                    if (gatewaySession && generation == sessionGeneration)
                        connectDiscovered(device, foundName);
                }, 600);
            } else {
                connectDiscovered(device, name);
            }
        } catch (SecurityException | IllegalStateException e) {
            failConnection("无法连接，请检查蓝牙和权限");
        }
    }

    @SuppressLint("MissingPermission")
    private void connectDiscovered(BluetoothDevice device, String name) {
        try {
            gatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE);
            if (gatt == null) {
                failConnection("无法连接水族灯，请重试");
                return;
            }
            status("正在连接 " + name + "…");
            main.postDelayed(connectionTimeout, CONNECTION_TIMEOUT_MS);
        } catch (SecurityException | IllegalStateException e) {
            failConnection("无法连接，请检查蓝牙和权限");
        }
    }

    private final BluetoothGattCallback gattCallback = new BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        @Override
        public void onConnectionStateChange(BluetoothGatt g, int result, int newState) {
            main.post(() -> {
                if (g != gatt) return;
                if (result == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTED) {
                    status("正在查找设备服务…");
                    try {
                        if (!g.discoverServices()) failConnection("无法查找设备服务，请重试");
                    } catch (SecurityException e) {
                        failConnection("蓝牙连接权限已关闭");
                    }
                } else if (result != BluetoothGatt.GATT_SUCCESS
                        || newState == BluetoothProfile.STATE_DISCONNECTED) {
                    failConnection(connected ? "连接已断开，点击重新连接" : "连接失败，请靠近水族灯后重试");
                }
            });
        }

        @Override
        public void onServicesDiscovered(BluetoothGatt g, int result) {
            main.post(() -> {
                if (g != gatt) return;
                if (result == BluetoothGatt.GATT_SUCCESS) configureServices(g);
                else failConnection("未能读取设备服务，请重试");
            });
        }

        @Override
        public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor descriptor, int result) {
            main.post(() -> {
                if (g != gatt || !CCCD_UUID.equals(descriptor.getUuid())) return;
                if (result != BluetoothGatt.GATT_SUCCESS) {
                    failConnection("无法接收设备状态，请重试");
                    return;
                }
                subscribed = true;
                if (gatewaySession) {
                    main.removeCallbacks(connectionTimeout);
                    if (gatewayListener != null) gatewayListener.onReady();
                    return;
                }
                status("正在读取灯光状态…");
                main.postDelayed(() -> {
                    if (g != gatt) return;
                    write(LampProtocol.queryInfo());
                    main.postDelayed(() -> {
                        if (g != gatt) return;
                        write(LampProtocol.syncClock(new GregorianCalendar()));
                        write(LampProtocol.queryState());
                    }, 100);
                }, 450);
            });
        }

        @Override
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic ch,
                                            byte[] value) {
            main.post(() -> {
                if (g == gatt && subscribed && ch == notifyChar) consume(value);
            });
        }

        @SuppressWarnings("deprecation")
        @Override
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic ch) {
            byte[] value = ch.getValue();
            onCharacteristicChanged(g, ch, value == null ? null : value.clone());
        }

        @Override
        public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic ch,
                                          int result) {
            main.post(() -> {
                if (g != gatt) return;
                writing = false;
                if (result != BluetoothGatt.GATT_SUCCESS) {
                    failConnection("蓝牙指令发送失败，请重新连接");
                    return;
                }
                writeQueue.poll();
                if (gatewaySession && gatewayListener != null) gatewayListener.onWriteComplete();
                writeAttempts = 0;
                drainQueue();
            });
        }
    };

    @SuppressLint("MissingPermission")
    private void configureServices(BluetoothGatt g) {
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

        if (writeChar == null || notifyChar == null) {
            failConnection("未找到灯光控制服务");
            return;
        }
        try {
            BluetoothGattDescriptor descriptor = notifyChar.getDescriptor(CCCD_UUID);
            byte[] mode = (notifyChar.getProperties() & BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0
                    ? BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    : BluetoothGattDescriptor.ENABLE_INDICATION_VALUE;
            if (descriptor == null || !g.setCharacteristicNotification(notifyChar, true)
                    || !descriptor.setValue(mode) || !g.writeDescriptor(descriptor)) {
                failConnection("无法订阅设备状态，请重试");
            }
        } catch (SecurityException e) {
            failConnection("蓝牙连接权限已关闭");
        }
    }

    private void consume(byte[] chunk) {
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
                if (gatewaySession) {
                    if (gatewayListener != null) gatewayListener.onState(state);
                    return;
                }
                boolean initial = !connected;
                boolean refreshed = refreshing;
                connected = true;
                refreshing = false;
                main.removeCallbacks(connectionTimeout);
                main.removeCallbacks(refreshTimeout);
                listener.onState(state);
                if (initial) status("连接成功");
                else if (refreshed) status("状态已刷新");
            }
        }
    }

    public void write(byte[] data) {
        if (data == null || !subscribed) return;
        writeQueue.add(data);
        drainQueue();
    }

    @SuppressLint("MissingPermission")
    private void drainQueue() {
        if (writing) return;
        BluetoothGatt g = gatt;
        BluetoothGattCharacteristic ch = writeChar;
        if (g == null || ch == null || !subscribed) return;

        byte[] next = writeQueue.peek();
        if (next == null) return;

        writing = true;
        try {
            ch.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
            ch.setValue(next);
            if (!g.writeCharacteristic(ch)) {
                writing = false;
                if (++writeAttempts >= MAX_WRITE_ATTEMPTS) {
                    failConnection("蓝牙发送繁忙，请重新连接");
                } else {
                    main.postDelayed(() -> {
                        if (g == gatt) drainQueue();
                    }, 80);
                }
            }
        } catch (SecurityException e) {
            failConnection("蓝牙连接权限已关闭");
        }
    }

    public void refreshStatus() {
        if (!connected || refreshing) return;
        refreshing = true;
        status("正在刷新灯光状态…");
        main.postDelayed(refreshTimeout, REFRESH_TIMEOUT_MS);
        write(LampProtocol.queryState());
    }

    private void refresh(long delayMs) {
        BluetoothGatt session = gatt;
        main.postDelayed(() -> {
            if (session == gatt && connected) write(LampProtocol.queryState());
        }, delayMs);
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
            status("自定义帧格式无效");
            return;
        }
        write(data);
        refresh(550);
    }

    public void rescan() {
        if (activeScan != null || (gatt != null && !connected)) return;
        closeGatt();
        startScan();
    }

    public void disconnect() {
        failConnection("已断开，点击重新连接");
    }

    private void failConnection(String message) {
        GatewayListener callback = gatewaySession ? gatewayListener : null;
        closeGatt();
        if (callback != null) callback.onFailure(message);
        status(message);
    }

    @SuppressLint("MissingPermission")
    private void closeGatt() {
        sessionGeneration++;
        stopScan();
        gatewaySession = false;
        gatewayListener = null;
        gatewayAddress = null;
        deviceAddress = null;
        deviceName = null;
        main.removeCallbacks(connectionTimeout);
        main.removeCallbacks(refreshTimeout);
        BluetoothGatt oldGatt = gatt;
        gatt = null;
        connected = false;
        subscribed = false;
        refreshing = false;
        if (oldGatt != null) {
            try {
                oldGatt.disconnect();
            } catch (SecurityException ignored) {
                // Permission can be revoked while connected.
            }
            try {
                oldGatt.close();
            } catch (SecurityException ignored) {
                // The local session is already cleared.
            }
        }
        writeChar = null;
        notifyChar = null;
        writing = false;
        writeAttempts = 0;
        writeQueue.clear();
        receiveBuffer.reset();
    }

    private void status(String text) {
        Log.d(TAG, text);
        listener.onStatus(text, connected, activeScan != null || (gatt != null && !connected));
    }
}
