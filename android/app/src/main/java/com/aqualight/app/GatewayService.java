package com.aqualight.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** Fixed LAN power actions; all Bluetooth work is performed on the main thread. */
public final class GatewayService extends Service {
    static final String PREFS = "gateway";
    static final String ADDRESS = "address";
    static final String TOKEN = "token";
    static final String STOP = "com.aqualight.app.STOP_GATEWAY";
    static final int PORT = 8765;
    private static final int MAX_CONNECTION_RETRIES = 7;
    static volatile boolean running;
    private volatile boolean active;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AtomicBoolean busy = new AtomicBoolean();
    private final AtomicInteger clients = new AtomicInteger();
    private volatile ServerSocket server;
    private BLEController ble;
    private Transaction transaction;

    @Override public void onCreate() {
        super.onCreate();
        active = true;
        running = true;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = new NotificationChannel("gateway", "网关模式", NotificationManager.IMPORTANCE_LOW);
            getSystemService(NotificationManager.class).createNotificationChannel(channel);
        }
        Intent stop = new Intent(this, GatewayService.class).setAction(STOP);
        PendingIntent stopIntent = PendingIntent.getService(this, 1, stop,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent openIntent = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, "gateway") : new Notification.Builder(this);
        startForeground(42, builder.setContentTitle("AquaLight 网关运行中")
                .setContentText("局域网端口 " + PORT + " · 点击打开设置")
                .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setContentIntent(openIntent).setOngoing(true)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, "停止", stopIntent).build());
        ble = new BLEController(this, new BLEController.Listener() {
            public void onStatus(String text, boolean connected, boolean connecting) { }
            public void onState(LampProtocol.State state) { }
        });
        new Thread(this::serve, "gateway-listener").start();
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && STOP.equals(intent.getAction())) stopSelf();
        return START_NOT_STICKY;
    }
    @Override public IBinder onBind(Intent intent) { return null; }

    private void serve() {
        try (ServerSocket listener = new ServerSocket(PORT)) {
            server = listener;
            if (!active) return;
            while (active) {
                Socket socket = listener.accept();
                if (clients.incrementAndGet() > 8) {
                    clients.decrementAndGet(); socket.close(); continue;
                }
                new Thread(() -> {
                    try (Socket s = socket) { handle(s); }
                    catch (IOException ignored) { }
                    finally { clients.decrementAndGet(); }
                }, "gateway-client").start();
            }
        } catch (IOException e) {
            if (active) main.post(() -> {
                android.widget.Toast.makeText(this, "网关监听失败，请检查端口 " + PORT, android.widget.Toast.LENGTH_LONG).show();
                stopSelf();
            });
        } finally { server = null; }
    }

    private void handle(Socket socket) throws IOException {
        socket.setSoTimeout(5000);
        BufferedInputStream in = new BufferedInputStream(socket.getInputStream());
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        int b, matched = 0;
        while (bytes.size() < 8192 && (b = in.read()) != -1) {
            bytes.write(b);
            byte[] end = {13, 10, 13, 10};
            matched = b == end[matched] ? matched + 1 : (b == 13 ? 1 : 0);
            if (matched == 4) break;
        }
        if (matched != 4) { reply(socket, 400, "bad request"); return; }
        String[] lines = bytes.toString("UTF-8").split("\\r\\n");
        if (lines.length == 0 || !lines[0].matches("POST /lamp/(on|off) HTTP/1\\.[01]")) {
            reply(socket, 404, "not found"); return;
        }
        boolean targetPower = lines[0].startsWith("POST /lamp/on ");
        String auth = "";
        for (int i = 1; i < lines.length; i++) {
            int colon = lines[i].indexOf(':');
            if (colon > 0 && lines[i].substring(0, colon).trim().equalsIgnoreCase("Authorization")) {
                if (!auth.isEmpty()) { reply(socket, 400, "bad request"); return; }
                auth = lines[i].substring(colon + 1).trim();
            }
        }
        String token = getSharedPreferences(PREFS, MODE_PRIVATE).getString(TOKEN, "");
        if (token.isEmpty() || !MessageDigest.isEqual(auth.getBytes(StandardCharsets.UTF_8),
                ("Bearer " + token).getBytes(StandardCharsets.UTF_8))) {
            reply(socket, 401, "unauthorized"); return;
        }
        if (!active) { reply(socket, 503, "gateway stopped"); return; }
        if (!busy.compareAndSet(false, true)) { reply(socket, 409, "busy"); return; }
        Transaction tx = new Transaction(targetPower);
        main.post(() -> begin(tx));
        try {
            if (!tx.done.await(23, TimeUnit.SECONDS)) {
                tx.expired.set(true);
                main.post(() -> finish(tx, 504, "timeout"));
                reply(socket, 504, "timeout");
            } else reply(socket, tx.code, tx.message);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            tx.expired.set(true);
            main.post(() -> finish(tx, 503, "interrupted"));
        }
    }

    private void begin(Transaction tx) {
        if (!active || tx.expired.get()) { tx.code = 503; tx.message = "gateway stopped or expired"; busy.set(false); tx.done.countDown(); return; }
        transaction = tx;
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        tx.wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AquaLight:gateway-request");
        tx.wake.acquire(22000);
        String address = getSharedPreferences(PREFS, MODE_PRIVATE).getString(ADDRESS, "");
        tx.timeout = () -> finish(tx, 504, "timeout");
        main.postDelayed(tx.timeout, 20000);
        connect(tx, address);
    }

    private void connect(Transaction tx, String address) {
        if (transaction != tx) return;
        ble.connectGateway(address, new BLEController.GatewayListener() {
            public void onReady() {
                if (transaction != tx) return;
                tx.sent = true;
                ble.write(LampProtocol.power(tx.targetPower));
            }
            public void onWriteComplete() {
                if (transaction != tx || !tx.sent) return;
                if (!tx.powerWriteComplete) {
                    tx.powerWriteComplete = true;
                    if (tx.confirmed) {
                        finish(tx, 200, "power state confirmed");
                    } else {
                        tx.queryWritePending = true;
                        ble.write(LampProtocol.queryState());
                    }
                } else if (tx.queryWritePending) {
                    tx.queryWritePending = false;
                    if (tx.confirmed) finish(tx, 200, "power state confirmed");
                }
            }
            public void onState(LampProtocol.State state) {
                if (transaction != tx || !tx.sent || state.power != tx.targetPower) return;
                tx.confirmed = true;
                if (tx.powerWriteComplete && !tx.queryWritePending)
                    finish(tx, 200, "power state confirmed");
            }
            public void onFailure(String message) {
                if (transaction != tx) return;
                // Retry connection setup only, within this request's original deadline.
                // Never retry after issuing a power command.
                if (!tx.sent && tx.connectionRetries < MAX_CONNECTION_RETRIES) {
                    int attempt = tx.connectionRetries++;
                    long delay = Math.min(3500L, 1200L + attempt * 400L);
                    main.postDelayed(() -> {
                        if (transaction == tx && !tx.sent && !tx.expired.get()) {
                            ble.retryGateway(address, this);
                        }
                    }, delay);
                } else {
                    finish(tx, 502, "bluetooth failure");
                }
            }
        });
    }
    private void finish(Transaction tx, int code, String message) {
        if (transaction != tx) return;
        transaction = null;
        main.removeCallbacks(tx.timeout);
        ble.stopGracefully(() -> {
            if (tx.wake != null && tx.wake.isHeld()) tx.wake.release();
            tx.code = code; tx.message = message;
            busy.set(false);
            tx.done.countDown();
        });
    }
    private static void reply(Socket s, int code, String message) throws IOException {
        byte[] body = (message + "\n").getBytes(StandardCharsets.UTF_8);
        String reason = code == 200 ? "OK" : code == 401 ? "Unauthorized" : code == 404 ? "Not Found"
                : code == 409 ? "Conflict" : code == 504 ? "Gateway Timeout" : code == 502 ? "Bad Gateway" : "Error";
        s.getOutputStream().write(("HTTP/1.1 " + code + " " + reason + "\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: " + body.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        s.getOutputStream().write(body);
    }
    private static final class Transaction {
        final CountDownLatch done = new CountDownLatch(1);
        final AtomicBoolean expired = new AtomicBoolean();
        final boolean targetPower;
        Transaction(boolean targetPower) { this.targetPower = targetPower; }
        volatile int code;
        volatile String message;
        boolean sent, powerWriteComplete, queryWritePending, confirmed;
        int connectionRetries;
        Runnable timeout;
        PowerManager.WakeLock wake;
    }
    @Override public void onDestroy() {
        active = false;
        running = false;
        ServerSocket listener = server;
        if (listener != null) try { listener.close(); } catch (IOException ignored) { }
        if (transaction != null) finish(transaction, 503, "gateway stopped");
        if (ble != null) ble.stop();
        super.onDestroy();
    }
}
