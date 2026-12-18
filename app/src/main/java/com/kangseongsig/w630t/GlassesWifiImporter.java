package com.kangseongsig.w630t;

import android.annotation.SuppressLint;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.ConnectivityManager.NetworkCallback;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.net.wifi.WifiNetworkSpecifier;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;

import androidx.annotation.RequiresApi;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 0.8.0 — 안경 다리 버튼으로 안경에 저장된 사진·영상을 안경 Wi-Fi(핫스팟)로 받아
 * 폰 갤러리(Pictures/AirVoiceAI · Movies/AirVoiceAI)에 저장한다.
 *
 * <p>순서:
 * <ol>
 *   <li>BLE 로 안경에 붙어 전송 모드(핫스팟) 명령을 보내고 안경이 알려 주는 Wi-Fi 이름·비밀번호를 받는다.</li>
 *   <li>Android 10+ 는 {@link WifiNetworkSpecifier} 로 그 핫스팟에 붙고(모바일 데이터가 켜져 있어도)
 *       프로세스를 그 네트워크에 묶어({@code bindProcessToNetwork}) 통신한다.</li>
 *   <li>안경 HTTP 서버에서 사진·영상 목록(media.config 또는 vf_list.txt)을 받아
 *       이미 가져온 파일은 건너뛰고 새 파일만 MediaStore 로 내려받는다.</li>
 *   <li>끝나거나 취소·오류가 나면 반드시 네트워크 콜백 해제·프로세스 바인딩 원복
 *       ({@code bindProcessToNetwork(null)})·전송 모드 종료를 한다.</li>
 * </ol>
 *
 * <p>실제 W630T 안경에서 이 순서가 그대로 동작하는지는 실기기로 확인해야 한다.
 */
public final class GlassesWifiImporter {

    private static final String TAG = "GlassesWifiImporter";

    /** 진행 상황을 알려 준다. 작업 스레드에서 불리므로 화면 쪽에서 UI 스레드로 옮긴다. */
    public interface Listener {
        void onStage(String text, int percent);

        /** 취소·완료로 끝났을 때. [message] 는 화면에 그대로 보여 줄 문장. */
        void onDone(int saved, int failed, int skipped, String message);

        void onError(String message);
    }

    private static final AtomicBoolean BUSY = new AtomicBoolean(false);
    // application Context 만 들고 있는 작업이라 화면보다 오래 살 수 있다.
    @SuppressLint("StaticFieldLeak")
    private static volatile Worker current;

    private static final long LINK_TIMEOUT_MS = 18_000L;
    private static final long ANNOUNCE_WAIT_MS = 6_000L;
    private static final long JOIN_TIMEOUT_MS = 32_000L;
    private static final long LEGACY_JOIN_TIMEOUT_MS = 30_000L;
    private static final long BLE_IP_WAIT_MS = 4_000L;
    private static final long HTTP_SETTLE_MS = 1_500L;
    private static final long HOTSPOT_RESTART_DELAY_MS = 1_500L;
    private static final int JOIN_ATTEMPTS = 2;
    private static final int HTTP_CONNECT_TIMEOUT_MS = 5_000;
    private static final int HTTP_READ_TIMEOUT_MS = 30_000;
    private static final int LIST_TIMEOUT_MS = 5_000;
    private static final int MAX_LIST_BYTES = 1024 * 1024;
    /** 0.8.2 — 삭제 명령(0x41 02 05 01)을 보낸 뒤 안경 응답을 기다리는 시간. */
    private static final long CLEAR_REPLY_TIMEOUT_MS = 5_000L;
    /** 전송 모드를 끝낸 뒤 안경이 평소 상태로 돌아오기를 조금 기다렸다가 비운다. */
    private static final long CLEAR_SETTLE_MS = 600L;

    /** 0.8.2 — 지금 작업이 가져오기가 아니라 안경 메모리 비우기인지. */
    private static volatile boolean clearing;

    private GlassesWifiImporter() {
    }

    public static boolean isBusy() {
        return BUSY.get();
    }

    /** 0.8.2 — 진행 중인 작업이 안경 메모리 비우기인지(아니면 가져오기). */
    public static boolean isClearing() {
        return clearing;
    }

    /**
     * 0.8.2 — 안경 내부 메모리(사진·영상) 전체 삭제(비우기)를 시작한다. Wi-Fi 전송 모드 없이 BLE 로만 한다.
     * 이미 다른 작업 중이거나 사진을 찍는 중이면 false(또는 onError).
     */
    public static boolean startClear(Context context, Listener listener) {
        if (context == null || listener == null) {
            return false;
        }
        Context app = context.getApplicationContext();
        if (GlassesCamera.isBusy()) {
            listener.onError(app.getString(R.string.wifi_import_busy_photo));
            return false;
        }
        if (!BUSY.compareAndSet(false, true)) {
            return false;
        }
        clearing = true;
        Worker worker = new Worker(app, listener, true);
        current = worker;
        worker.start();
        return true;
    }

    /**
     * 가져오기를 시작한다. 이미 하고 있거나 사진을 찍는 중이면 false(또는 onError)를 돌려준다.
     */
    public static boolean start(Context context, Listener listener) {
        if (context == null || listener == null) {
            return false;
        }
        Context app = context.getApplicationContext();
        if (GlassesCamera.isBusy()) {
            listener.onError(app.getString(R.string.wifi_import_busy_photo));
            return false;
        }
        if (!BUSY.compareAndSet(false, true)) {
            return false;
        }
        clearing = false;
        Worker worker = new Worker(app, listener, false);
        current = worker;
        worker.start();
        return true;
    }

    /** 진행 중인 가져오기를 멈춘다. 네트워크 정리는 작업 스레드가 한다. */
    public static void cancel() {
        Worker worker = current;
        if (worker != null) {
            worker.cancel();
        }
    }

    /** 취소 표시. */
    private static final class Cancelled extends Exception {
        Cancelled() {
            super("cancelled");
        }
    }

    /** 사용자에게 그대로 보여 줄 실패 이유. */
    private static final class ImportException extends Exception {
        ImportException(String message) {
            super(message);
        }
    }

    private static final class FetchResult {
        final int code;
        final String body;
        final String error;

        FetchResult(int code, String body, String error) {
            this.code = code;
            this.body = body;
            this.error = error;
        }
    }

    private static final class Worker extends Thread {
        private final Context app;
        private final Listener listener;
        private final GlassesBle ble;
        /** 0.8.2 — true 면 사진 가져오기 없이 안경 메모리 비우기만 한다. */
        private final boolean clearOnly;
        private final HeyCyanProtocol.FrameReader reader = new HeyCyanProtocol.FrameReader();
        private final LinkedBlockingQueue<HeyCyanProtocol.Frame> frames =
                new LinkedBlockingQueue<>(64);

        private final Object signal = new Object();
        private volatile WifiTransferProtocol.Hotspot announced;
        private volatile long announcedAtMs;
        private volatile String notifiedIp;
        private volatile int wifiErrorReason = -1;
        private volatile boolean refused;
        private volatile boolean wifiLost;

        private volatile boolean cancelled;
        private volatile HttpURLConnection activeConnection;
        private volatile Network wifiNetwork;
        private volatile boolean boundToNetwork;
        private volatile NetworkCallback networkCallback;
        private volatile boolean callbackRegistered;
        private volatile int legacyNetId = -1;
        private volatile boolean transferModeSent;
        private volatile boolean notifyListenerSet;
        private volatile boolean fiveGhzFirmware;
        private volatile String firmware;

        private int saved;
        private int failed;
        private int skipped;

        Worker(Context app, Listener listener, boolean clearOnly) {
            super(clearOnly ? "glasses-memory-clear" : "glasses-wifi-import");
            this.app = app;
            this.listener = listener;
            this.clearOnly = clearOnly;
            this.ble = GlassesBle.get(app);
        }

        void cancel() {
            cancelled = true;
            HttpURLConnection conn = activeConnection;
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Exception ignored) {
                }
            }
        }

        @Override
        public void run() {
            String errorMessage = null;
            String doneMessage = null;
            boolean autoClear = false;
            try {
                connectBle();
                if (clearOnly) {
                    String clearError = deleteAllMedia();
                    if (clearError != null) {
                        throw new ImportException(clearError);
                    }
                    doneMessage = app.getString(R.string.wifi_clear_done);
                } else {
                    WifiTransferProtocol.Hotspot hotspot = enterTransferMode();
                    joinWithRetry(hotspot);
                    List<WifiTransferProtocol.MediaFile> all = listMedia();
                    Set<String> imported = Prefs.importedMedia(app);
                    List<WifiTransferProtocol.MediaFile> pending =
                            WifiTransferProtocol.newFiles(all, imported);
                    skipped = Math.max(0, all.size() - pending.size());
                    if (pending.isEmpty()) {
                        doneMessage = app.getString(R.string.wifi_import_none_new, skipped);
                    } else {
                        StringBuilder failures = new StringBuilder();
                        for (int i = 0; i < pending.size(); i++) {
                            checkCancelled();
                            WifiTransferProtocol.MediaFile file = pending.get(i);
                            int percent = 50 + (int) (49.0 * i / pending.size());
                            stage(app.getString(R.string.wifi_import_progress,
                                    (i + 1), pending.size(), file.name), percent);
                            GallerySaver.Result result = download(file);
                            if (result.saved) {
                                saved++;
                                Prefs.markMediaImported(app, file.name);
                            } else {
                                failed++;
                                if (failures.length() > 0) {
                                    failures.append(", ");
                                }
                                failures.append(file.name);
                                Log.w(TAG, "download failed: " + file.name + " — " + result.error);
                            }
                        }
                        if (failed > 0) {
                            doneMessage = app.getString(R.string.wifi_import_done_with_fail,
                                    saved, skipped, failed);
                        } else {
                            doneMessage = app.getString(R.string.wifi_import_done, saved, skipped);
                        }
                        // 0.8.2 — 새 파일을 모두 받아 갤러리에 저장에 성공했을 때만 안경을 비운다.
                        autoClear = WifiTransferProtocol.shouldClearAfterImport(
                                Prefs.clearAfterImport(app), pending.size(), saved, failed, cancelled);
                    }
                }
            } catch (Cancelled e) {
                doneMessage = clearOnly
                        ? app.getString(R.string.wifi_clear_cancelled)
                        : app.getString(R.string.wifi_import_cancelled, saved);
            } catch (ImportException e) {
                if (cancelled) {
                    doneMessage = clearOnly
                            ? app.getString(R.string.wifi_clear_cancelled)
                            : app.getString(R.string.wifi_import_cancelled, saved);
                } else {
                    errorMessage = e.getMessage();
                }
            } catch (Exception e) {
                Log.w(TAG, "import failed", e);
                if (cancelled) {
                    doneMessage = clearOnly
                            ? app.getString(R.string.wifi_clear_cancelled)
                            : app.getString(R.string.wifi_import_cancelled, saved);
                } else {
                    errorMessage = app.getString(R.string.wifi_import_error,
                            e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
                }
            } finally {
                // 0.8.2 — 네트워크·전송 모드 정리는 먼저, BLE 알림 수신은 비우기까지 끝낸 뒤에 해제한다.
                cleanupNetwork();
            }
            if (autoClear) {
                try {
                    sleepQuietly(CLEAR_SETTLE_MS);
                    String clearError = deleteAllMedia();
                    if (clearError == null) {
                        doneMessage = app.getString(R.string.wifi_import_done_cleared, saved, skipped);
                    } else {
                        doneMessage = app.getString(R.string.wifi_import_done_cleared_fail,
                                saved, skipped, clearError);
                    }
                } catch (Cancelled e) {
                    doneMessage = app.getString(R.string.wifi_import_done_cleared_fail,
                            saved, skipped, app.getString(R.string.wifi_clear_cancelled));
                }
            }
            cleanupBle();
            clearing = false;
            BUSY.set(false);
            current = null;
            if (errorMessage != null) {
                listener.onError(errorMessage);
            } else {
                listener.onDone(saved, failed, skipped,
                        doneMessage == null ? app.getString(R.string.wifi_import_cancelled, saved)
                                : doneMessage);
            }
        }

        // ---- 1. BLE 연결 ----

        private void connectBle() throws Exception {
            stage(app.getString(R.string.wifi_import_stage_connect), 5);
            final Object lock = new Object();
            final boolean[] ready = new boolean[] {false};
            final String[] message = new String[] {""};
            ble.ensureConnected(new GlassesBle.LinkListener() {
                @Override
                public void onLink(boolean ok, String text) {
                    synchronized (lock) {
                        ready[0] = ok;
                        message[0] = text;
                        lock.notifyAll();
                    }
                }
            });
            synchronized (lock) {
                long deadline = SystemClock.uptimeMillis() + LINK_TIMEOUT_MS;
                while (message[0].isEmpty() && SystemClock.uptimeMillis() < deadline) {
                    checkCancelled();
                    long remaining = deadline - SystemClock.uptimeMillis();
                    if (remaining > 0) {
                        lock.wait(Math.min(200L, remaining));
                    }
                }
            }
            if (!ready[0]) {
                throw new ImportException(message[0] == null || message[0].isEmpty()
                        ? app.getString(R.string.wifi_import_connect_timeout) : message[0]);
            }
            sleepQuietly(400);
            firmware = ble.firmwareVersion();
            fiveGhzFirmware = WifiTransferProtocol.isFiveGhzHotspotFirmware(firmware);
            reader.reset();
            frames.clear();
            ble.setNotifyListener(new GlassesBle.NotifyListener() {
                @Override
                public void onNotify(byte[] value) {
                    List<HeyCyanProtocol.Frame> parsed = reader.feed(value);
                    for (HeyCyanProtocol.Frame frame : parsed) {
                        onFrame(frame);
                    }
                }
            });
            notifyListenerSet = true;
        }

        private void onFrame(HeyCyanProtocol.Frame frame) {
            if (frame == null) {
                return;
            }
            if (!frames.offer(frame)) {
                frames.poll();
                frames.offer(frame);
            }
            if (frame.isRefusal()) {
                refused = true;
                synchronized (signal) {
                    signal.notifyAll();
                }
                return;
            }
            if (frame.opcode == WifiTransferProtocol.CMD_GLASSES_CONTROL) {
                WifiTransferProtocol.Hotspot hotspot =
                        WifiTransferProtocol.parseHotspotAnnouncement(frame.payload);
                if (hotspot != null) {
                    announced = hotspot;
                    announcedAtMs = SystemClock.uptimeMillis();
                    synchronized (signal) {
                        signal.notifyAll();
                    }
                    return;
                }
            }
            if (frame.opcode == WifiTransferProtocol.CMD_DEVICE_NOTIFY) {
                String ip = WifiTransferProtocol.parseGlassesIp(frame);
                if (ip != null) {
                    notifiedIp = ip;
                    synchronized (signal) {
                        signal.notifyAll();
                    }
                    return;
                }
                int reason = WifiTransferProtocol.parseWifiErrorReason(frame);
                if (reason >= 0) {
                    wifiErrorReason = reason;
                    synchronized (signal) {
                        signal.notifyAll();
                    }
                }
            }
        }

        // ---- 2. 전송 모드(핫스팟) ----

        private WifiTransferProtocol.Hotspot enterTransferMode() throws Exception {
            stage(app.getString(R.string.wifi_import_stage_transfer_mode), 15);
            announced = null;
            refused = false;
            long sentAt = SystemClock.uptimeMillis();
            transferModeSent = true;
            ble.write(fiveGhzFirmware
                    ? WifiTransferProtocol.transferMode24GhzFrame()
                    : WifiTransferProtocol.transferModeFrame());
            WifiTransferProtocol.Hotspot hotspot = awaitAnnouncement(sentAt, ANNOUNCE_WAIT_MS);
            if (hotspot != null) {
                return hotspot;
            }
            if (refused) {
                throw new ImportException(app.getString(R.string.wifi_import_auth_needed));
            }
            // 안경이 이름을 알려 주지 않으면 벤더 규칙으로 만든 이름을 시도한다.
            String name = Prefs.glassesName(app);
            String address = Prefs.glassesAddress(app);
            String ssid = WifiTransferProtocol.derivedHotspotSsid(name, address);
            if (ssid == null) {
                throw new ImportException(app.getString(R.string.wifi_import_no_identity));
            }
            Log.i(TAG, "no hotspot announcement; using derived ssid " + ssid);
            return new WifiTransferProtocol.Hotspot(ssid,
                    WifiTransferProtocol.DEFAULT_HOTSPOT_PASSWORD);
        }

        private WifiTransferProtocol.Hotspot awaitAnnouncement(long sinceMs, long timeoutMs)
                throws Cancelled {
            long deadline = SystemClock.uptimeMillis() + timeoutMs;
            synchronized (signal) {
                while (true) {
                    checkCancelled();
                    WifiTransferProtocol.Hotspot hotspot = announced;
                    if (hotspot != null && announcedAtMs >= sinceMs) {
                        return hotspot;
                    }
                    if (refused) {
                        return null;
                    }
                    long remaining = deadline - SystemClock.uptimeMillis();
                    if (remaining <= 0) {
                        return null;
                    }
                    try {
                        signal.wait(Math.min(200L, remaining));
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new Cancelled();
                    }
                }
            }
        }

        // ---- 3. 안경 Wi-Fi 연결 ----

        private void joinWithRetry(WifiTransferProtocol.Hotspot hotspot) throws Exception {
            WifiTransferProtocol.Hotspot current = hotspot;
            Exception last = null;
            for (int attempt = 1; attempt <= JOIN_ATTEMPTS; attempt++) {
                stage(app.getString(R.string.wifi_import_stage_join, current.ssid), 25);
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        joinModern(current);
                    } else {
                        joinLegacy(current);
                    }
                    return;
                } catch (Cancelled e) {
                    throw e;
                } catch (Exception e) {
                    last = e;
                    Log.w(TAG, "join attempt " + attempt + " failed: " + e.getMessage());
                    if (attempt >= JOIN_ATTEMPTS) {
                        break;
                    }
                    if (cancelled) {
                        throw new Cancelled();
                    }
                    // 안경 핫스팟은 켜진 뒤 ~32초 동안 붙는 기기가 없으면 닫힌다.
                    // 전송 모드를 껐다가 다시 켜서 핫스팟을 새로 올린다(같은 이름·비밀번호).
                    stage(app.getString(R.string.wifi_import_stage_restart), 25);
                    restartHotspot();
                    WifiTransferProtocol.Hotspot fresh = awaitAnnouncement(
                            SystemClock.uptimeMillis() - 50, 4_000L);
                    if (fresh != null) {
                        current = fresh;
                    }
                }
            }
            if (last instanceof ImportException) {
                throw last;
            }
            throw new ImportException(last == null || last.getMessage() == null
                    ? app.getString(R.string.wifi_import_join_failed)
                    : app.getString(R.string.wifi_import_join_failed) + " (" + last.getMessage() + ")");
        }

        private void restartHotspot() throws Cancelled {
            try {
                ble.write(WifiTransferProtocol.exitTransferModeFrame());
            } catch (Exception ignored) {
            }
            sleepQuietly(HOTSPOT_RESTART_DELAY_MS);
            checkCancelled();
            refused = false;
            announced = null;
            try {
                ble.write(fiveGhzFirmware
                        ? WifiTransferProtocol.transferMode24GhzFrame()
                        : WifiTransferProtocol.transferModeFrame());
            } catch (Exception ignored) {
            }
        }

        @RequiresApi(Build.VERSION_CODES.Q)
        private void joinModern(WifiTransferProtocol.Hotspot hotspot) throws Exception {
            ConnectivityManager manager = connectivityManager();
            if (manager == null) {
                throw new ImportException(app.getString(R.string.wifi_import_join_failed));
            }
            WifiNetworkSpecifier specifier = new WifiNetworkSpecifier.Builder()
                    .setSsid(hotspot.ssid)
                    .setWpa2Passphrase(hotspot.password)
                    .build();
            NetworkRequest request = new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .setNetworkSpecifier(specifier)
                    .build();

            final Object lock = new Object();
            final Network[] found = new Network[1];
            final boolean[] done = new boolean[1];
            final boolean[] unavailable = new boolean[1];
            final NetworkCallback callback = new NetworkCallback() {
                @Override
                public void onAvailable(Network network) {
                    synchronized (lock) {
                        found[0] = network;
                        done[0] = true;
                        lock.notifyAll();
                    }
                }

                @Override
                public void onUnavailable() {
                    synchronized (lock) {
                        unavailable[0] = true;
                        done[0] = true;
                        lock.notifyAll();
                    }
                }

                @Override
                public void onLost(Network network) {
                    synchronized (lock) {
                        if (found[0] != null && found[0].equals(network)) {
                            wifiLost = true;
                            lock.notifyAll();
                        }
                    }
                }
            };
            try {
                manager.requestNetwork(request, callback);
            } catch (SecurityException e) {
                throw new ImportException(app.getString(R.string.wifi_import_need_permission));
            } catch (IllegalArgumentException e) {
                throw new ImportException(app.getString(R.string.wifi_import_join_failed)
                        + " (" + e.getMessage() + ")");
            }
            networkCallback = callback;
            callbackRegistered = true;

            long deadline = SystemClock.uptimeMillis() + JOIN_TIMEOUT_MS;
            synchronized (lock) {
                while (!done[0]) {
                    checkCancelled();
                    long remaining = deadline - SystemClock.uptimeMillis();
                    if (remaining <= 0) {
                        break;
                    }
                    lock.wait(Math.min(200L, remaining));
                }
            }
            if (!done[0] || found[0] == null) {
                unregisterCallback(manager);
                if (unavailable[0]) {
                    throw new ImportException(app.getString(R.string.wifi_import_join_failed));
                }
                throw new ImportException(app.getString(R.string.wifi_import_join_timeout));
            }
            wifiNetwork = found[0];
            try {
                manager.bindProcessToNetwork(found[0]);
                boundToNetwork = true;
            } catch (Exception e) {
                Log.w(TAG, "bindProcessToNetwork failed", e);
            }
        }

        @SuppressWarnings({"deprecation", "MissingPermission"})
        @SuppressLint("MissingPermission")
        private void joinLegacy(WifiTransferProtocol.Hotspot hotspot) throws Exception {
            WifiManager wifi = (WifiManager) app.getApplicationContext()
                    .getSystemService(Context.WIFI_SERVICE);
            if (wifi == null) {
                throw new ImportException(app.getString(R.string.wifi_import_join_failed));
            }
            try {
                if (!wifi.isWifiEnabled()) {
                    wifi.setWifiEnabled(true);
                }
                WifiConfiguration config = new WifiConfiguration();
                config.SSID = "\"" + hotspot.ssid + "\"";
                config.preSharedKey = "\"" + hotspot.password + "\"";
                config.allowedKeyManagement.set(WifiConfiguration.KeyMgmt.WPA_PSK);
                int netId = wifi.addNetwork(config);
                if (netId < 0) {
                    List<WifiConfiguration> configured = wifi.getConfiguredNetworks();
                    if (configured != null) {
                        for (WifiConfiguration existing : configured) {
                            if (existing != null && existing.SSID != null
                                    && existing.SSID.equals(config.SSID)) {
                                netId = existing.networkId;
                                break;
                            }
                        }
                    }
                }
                if (netId < 0) {
                    throw new ImportException(app.getString(R.string.wifi_import_join_failed));
                }
                legacyNetId = netId;
                wifi.disconnect();
                wifi.enableNetwork(netId, true);
                wifi.reconnect();
            } catch (SecurityException e) {
                throw new ImportException(app.getString(R.string.wifi_import_need_permission));
            }

            long deadline = SystemClock.uptimeMillis() + LEGACY_JOIN_TIMEOUT_MS;
            while (SystemClock.uptimeMillis() < deadline) {
                checkCancelled();
                WifiInfo info = wifi.getConnectionInfo();
                String currentSsid = info == null ? null : unquote(info.getSSID());
                if (hotspot.ssid.equals(currentSsid)) {
                    bindLegacyWifiNetwork();
                    return;
                }
                sleepQuietly(250);
            }
            throw new ImportException(app.getString(R.string.wifi_import_join_timeout));
        }

        /** Android 9 이하: 연결된 Wi-Fi 네트워크를 찾아 프로세스를 그리로 묶는다. */
        private void bindLegacyWifiNetwork() {
            ConnectivityManager manager = connectivityManager();
            if (manager == null) {
                return;
            }
            try {
                for (Network network : manager.getAllNetworks()) {
                    NetworkCapabilities caps = manager.getNetworkCapabilities(network);
                    LinkProperties props = manager.getLinkProperties(network);
                    if (caps == null || props == null
                            || !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                        continue;
                    }
                    if (hasIpv4Address(props)) {
                        wifiNetwork = network;
                        manager.bindProcessToNetwork(network);
                        boundToNetwork = true;
                        return;
                    }
                }
            } catch (Exception e) {
                Log.w(TAG, "bindLegacyWifiNetwork failed", e);
            }
        }

        private boolean hasIpv4Address(LinkProperties props) {
            if (props == null) {
                return false;
            }
            for (android.net.LinkAddress address : props.getLinkAddresses()) {
                if (address.getAddress() instanceof Inet4Address) {
                    String host = address.getAddress().getHostAddress();
                    if (host != null && !host.startsWith("169.254.")) {
                        return true;
                    }
                }
            }
            return false;
        }

        // ---- 4. 목록 받기 ----

        private List<WifiTransferProtocol.MediaFile> listMedia() throws Exception {
            stage(app.getString(R.string.wifi_import_stage_list), 45);
            String gateway = gatewayAddress();
            long ipDeadline = SystemClock.uptimeMillis() + BLE_IP_WAIT_MS;
            while (notifiedIp == null && SystemClock.uptimeMillis() < ipDeadline) {
                checkCancelled();
                sleepQuietly(150);
            }
            sleepQuietly(HTTP_SETTLE_MS);
            List<String> candidates = WifiTransferProtocol.ipCandidates(notifiedIp, gateway);
            Log.i(TAG, "glasses ip candidates: " + candidates + " (ble=" + notifiedIp
                    + ", gateway=" + gateway + ")");
            String lastError = "no response";
            boolean aqc = WifiTransferProtocol.isAqcFirmware(firmware);
            for (String ip : candidates) {
                checkCancelled();
                if (wifiLost) {
                    throw new ImportException(app.getString(R.string.wifi_import_connection_lost));
                }
                FetchResult config = httpGet(WifiTransferProtocol.mediaConfigUrl(ip), LIST_TIMEOUT_MS);
                if (config.code == 200) {
                    return WifiTransferProtocol.fromMediaConfig(ip, config.body);
                }
                FetchResult vf = null;
                if (aqc || config.code > 0) {
                    vf = httpGet(WifiTransferProtocol.vfListUrl(ip), LIST_TIMEOUT_MS);
                    if (vf.code == 200) {
                        List<WifiTransferProtocol.MediaFile> files =
                                WifiTransferProtocol.fromVfList(ip, vf.body);
                        if (files != null) {
                            return files;
                        }
                    }
                }
                if (config.code > 0 || (vf != null && vf.code > 0)) {
                    // 안경이 응답은 했다: 사진 목록(색인)을 준비하는 중일 수 있어 조금 기다렸다 다시 묻는다.
                    for (int attempt = 0; attempt < 3; attempt++) {
                        sleepQuietly(2_500);
                        checkCancelled();
                        if (wifiLost) {
                            throw new ImportException(
                                    app.getString(R.string.wifi_import_connection_lost));
                        }
                        config = httpGet(WifiTransferProtocol.mediaConfigUrl(ip), LIST_TIMEOUT_MS);
                        if (config.code == 200) {
                            return WifiTransferProtocol.fromMediaConfig(ip, config.body);
                        }
                        vf = httpGet(WifiTransferProtocol.vfListUrl(ip), LIST_TIMEOUT_MS);
                        if (vf.code == 200) {
                            List<WifiTransferProtocol.MediaFile> files =
                                    WifiTransferProtocol.fromVfList(ip, vf.body);
                            if (files != null) {
                                return files;
                            }
                        }
                    }
                    lastError = "media.config HTTP " + config.code
                            + (vf != null ? ", vf_list.txt HTTP " + vf.code : "");
                    break;
                }
                lastError = config.error == null ? lastError : config.error;
            }
            throw new ImportException(app.getString(R.string.wifi_import_list_failed, lastError));
        }

        private String gatewayAddress() {
            Network network = wifiNetwork;
            if (network == null) {
                return null;
            }
            ConnectivityManager manager = connectivityManager();
            if (manager == null) {
                return null;
            }
            try {
                LinkProperties props = manager.getLinkProperties(network);
                if (props == null) {
                    return null;
                }
                String gateway = null;
                for (android.net.RouteInfo route : props.getRoutes()) {
                    if (route.isDefaultRoute() && route.getGateway() instanceof Inet4Address) {
                        gateway = route.getGateway().getHostAddress();
                        break;
                    }
                }
                if (gateway == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    if (props.getDhcpServerAddress() instanceof Inet4Address) {
                        gateway = props.getDhcpServerAddress().getHostAddress();
                    }
                }
                return gateway;
            } catch (Exception e) {
                Log.w(TAG, "gatewayAddress failed", e);
                return null;
            }
        }

        // ---- 5. 내려받아 갤러리에 저장 ----

        private GallerySaver.Result download(WifiTransferProtocol.MediaFile file)
                throws Cancelled {
            String lastError = null;
            for (int attempt = 0; attempt < 2; attempt++) {
                checkCancelled();
                if (wifiLost) {
                    throw new Cancelled();
                }
                HttpURLConnection conn = null;
                try {
                    conn = openConnection(file.url);
                    activeConnection = conn;
                    conn.setConnectTimeout(HTTP_CONNECT_TIMEOUT_MS);
                    conn.setReadTimeout(HTTP_READ_TIMEOUT_MS);
                    conn.setRequestMethod("GET");
                    int code = conn.getResponseCode();
                    if (code != 200) {
                        lastError = "HTTP " + code;
                        conn.disconnect();
                        activeConnection = null;
                        sleepQuietly(600);
                        continue;
                    }
                    long length = -1;
                    try {
                        length = conn.getContentLengthLong();
                    } catch (Exception ignored) {
                    }
                    InputStream input = conn.getInputStream();
                    GallerySaver.Result result =
                            GallerySaver.saveAuto(app, file.name, file.video, input, length);
                    try {
                        input.close();
                    } catch (Exception ignored) {
                    }
                    conn.disconnect();
                    activeConnection = null;
                    if (result.saved) {
                        return result;
                    }
                    lastError = result.error;
                } catch (Exception e) {
                    if (cancelled) {
                        throw new Cancelled();
                    }
                    lastError = e.getMessage();
                    Log.w(TAG, "download " + file.name + " attempt " + (attempt + 1) + " failed", e);
                    if (conn != null) {
                        try {
                            conn.disconnect();
                        } catch (Exception ignored) {
                        }
                    }
                    activeConnection = null;
                    sleepQuietly(400);
                }
            }
            return GallerySaver.Result.fail(file.name, lastError);
        }

        // ---- HTTP ----

        private HttpURLConnection openConnection(String url) throws IOException {
            URL target = new URL(url);
            Network network = wifiNetwork;
            if (network != null) {
                return (HttpURLConnection) network.openConnection(target);
            }
            return (HttpURLConnection) target.openConnection();
        }

        private FetchResult httpGet(String url, int timeoutMs) {
            if (cancelled) {
                return new FetchResult(-1, "", "cancelled");
            }
            HttpURLConnection conn = null;
            try {
                conn = openConnection(url);
                activeConnection = conn;
                conn.setConnectTimeout(timeoutMs);
                conn.setReadTimeout(timeoutMs);
                conn.setRequestMethod("GET");
                int code = conn.getResponseCode();
                if (code != 200) {
                    return new FetchResult(code, "", "HTTP " + code);
                }
                InputStream input = conn.getInputStream();
                StringBuilder body = new StringBuilder();
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(input, StandardCharsets.UTF_8))) {
                    char[] buffer = new char[4096];
                    int read;
                    while ((read = reader.read(buffer)) >= 0) {
                        body.append(buffer, 0, read);
                        if (body.length() > MAX_LIST_BYTES) {
                            break;
                        }
                    }
                }
                return new FetchResult(code, body.toString(), null);
            } catch (Exception e) {
                return new FetchResult(-1, "", e.getMessage() == null
                        ? e.getClass().getSimpleName() : e.getMessage());
            } finally {
                activeConnection = null;
                if (conn != null) {
                    try {
                        conn.disconnect();
                    } catch (Exception ignored) {
                    }
                }
            }
        }

        // ---- 0.8.2: 안경 내부 메모리 비우기 ----

        /**
         * 안경 내부 메모리 전체 삭제 명령(0x41 02 05 01)을 BLE 로 보내고 안경 응답(0x41 02 05 …)을 기다린다.
         * 성공이면 null, 실패면 화면에 보여 줄 문장을 돌려준다.
         */
        private String deleteAllMedia() throws Cancelled {
            stage(app.getString(R.string.wifi_clear_stage_delete), 60);
            refused = false;
            frames.clear();
            ble.write(WifiTransferProtocol.deleteAllMediaFrame());
            long deadline = SystemClock.uptimeMillis() + CLEAR_REPLY_TIMEOUT_MS;
            while (true) {
                checkCancelled();
                if (refused) {
                    return app.getString(R.string.wifi_clear_refused);
                }
                long remaining = deadline - SystemClock.uptimeMillis();
                if (remaining <= 0) {
                    return app.getString(R.string.wifi_clear_timeout);
                }
                try {
                    HeyCyanProtocol.Frame frame =
                            frames.poll(Math.min(200L, remaining), TimeUnit.MILLISECONDS);
                    if (frame != null && WifiTransferProtocol.isDeleteMediaReply(frame)) {
                        return null;
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new Cancelled();
                }
            }
        }

        // ---- 정리 ----

        /** 폰 네트워크 바인딩·전송 모드를 정리한다(폰 인터넷을 가장 먼저 되돌린다). */
        private void cleanupNetwork() {
            // 1) 폰 인터넷을 가장 먼저 되돌린다: 프로세스 바인딩 원복 + 네트워크 요청 해제.
            ConnectivityManager manager = connectivityManager();
            if (manager != null) {
                if (boundToNetwork) {
                    boundToNetwork = false;
                    try {
                        manager.bindProcessToNetwork(null);
                    } catch (Exception e) {
                        Log.w(TAG, "bindProcessToNetwork(null) failed", e);
                    }
                }
                unregisterCallback(manager);
            }
            if (legacyNetId >= 0) {
                removeLegacyNetwork(legacyNetId);
                legacyNetId = -1;
            }
            // 2) 전송 모드를 끝낸다.
            if (transferModeSent) {
                transferModeSent = false;
                try {
                    ble.write(WifiTransferProtocol.exitTransferModeFrame());
                } catch (Exception ignored) {
                }
            }
        }

        /** 안경 BLE 알림 수신을 해제한다. */
        private void cleanupBle() {
            if (notifyListenerSet) {
                notifyListenerSet = false;
                try {
                    ble.setNotifyListener(null);
                } catch (Exception ignored) {
                }
            }
        }

        private void unregisterCallback(ConnectivityManager manager) {
            NetworkCallback callback = networkCallback;
            if (callbackRegistered && callback != null && manager != null) {
                callbackRegistered = false;
                networkCallback = null;
                try {
                    manager.unregisterNetworkCallback(callback);
                } catch (Exception e) {
                    Log.w(TAG, "unregisterNetworkCallback failed", e);
                }
            }
        }

        @SuppressWarnings("deprecation")
        @SuppressLint("MissingPermission")
        private void removeLegacyNetwork(int netId) {
            try {
                WifiManager wifi = (WifiManager) app.getApplicationContext()
                        .getSystemService(Context.WIFI_SERVICE);
                if (wifi != null) {
                    wifi.removeNetwork(netId);
                    wifi.reconnect();
                }
            } catch (Exception e) {
                Log.w(TAG, "removeLegacyNetwork failed", e);
            }
        }

        private ConnectivityManager connectivityManager() {
            return (ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
        }

        // ---- 도우미 ----

        private void stage(String text, int percent) {
            listener.onStage(text, percent);
        }

        private void checkCancelled() throws Cancelled {
            if (cancelled) {
                throw new Cancelled();
            }
        }

        private void sleepQuietly(long ms) throws Cancelled {
            long end = SystemClock.uptimeMillis() + ms;
            while (SystemClock.uptimeMillis() < end) {
                checkCancelled();
                try {
                    Thread.sleep(Math.min(100L, Math.max(1L, end - SystemClock.uptimeMillis())));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new Cancelled();
                }
            }
        }

        private String unquote(String ssid) {
            if (ssid == null) {
                return null;
            }
            String value = ssid.trim();
            if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
                value = value.substring(1, value.length() - 1);
            }
            return value;
        }
    }
}
