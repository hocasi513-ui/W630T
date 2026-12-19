package com.kangseongsig.w630t;

import android.annotation.SuppressLint;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiManager;
import android.net.wifi.WpsInfo;
import android.net.wifi.p2p.WifiP2pConfig;
import android.net.wifi.p2p.WifiP2pDevice;
import android.net.wifi.p2p.WifiP2pDeviceList;
import android.net.wifi.p2p.WifiP2pInfo;
import android.net.wifi.p2p.WifiP2pManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Surface;

import androidx.core.content.ContextCompat;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 0.9.0 — 📡 안경 실시간 화면(베타)을 한 번에 이끄는 작업 스레드.
 *
 * <p>HeyCyan 실시간 미리보기(CyanBridge·공식 앱에서 확인된 순서)를 그대로 따른다.
 * <ol>
 *   <li>BLE 안경 연결 → 알림 수신 등록 → Wi-Fi Direct 검색 시작 → {@code 02 01 14 01} 전송,
 *       {@code 02 03} 로 IP 요청, 5초마다 하트비트 {@code syncHeartBeat(4)}</li>
 *   <li>등록한 안경과 맞는 Wi-Fi Direct 피어에 한 번만 연결 요청(WPS PBC) → 그룹 형성 대기</li>
 *   <li>BLE 0x73 알림 type 0x08 의 안경 IPv4 확인(폰 그룹주인 주소 192.168.49.1 은 제외)</li>
 *   <li>P2P 네트워크를 찾아 RTSP 소켓을 그 네트워크에만 묶고(가능하면 프로세스 바인딩 없이),
 *       {@code rtsp://<ip>:8554/ch0} → {@code rtsp://<ip>:554/testH264VideoStreamer} 순서로 연결해
 *       MediaCodec 으로 화면에 그린다</li>
 * </ol>
 *
 * <p>종료·실패·화면 닫힘 어느 경우에도 정리({@link LivePreviewProtocol.SessionState#beginCleanup()})는
 * 반드시 한 번 실행한다: RTSP/디코더 정지 → 프로세스 네트워크 바인딩 원복 → {@code 02 01 15 01}
 * 전송 → P2P 그룹 제거 · 수신기 해제 → BLE 알림 해제.
 */
public final class GlassesLivePreview {

    private static final String TAG = "GlassesLivePreview";

    /** 진행 상황을 알려 준다. 작업 스레드에서 불리므로 화면 쪽에서 UI 스레드로 옮긴다. */
    public interface Listener {
        void onStage(int step, String status, String detail);

        void onPlaying(String url, int width, int height);

        void onVideoSize(int width, int height);

        void onError(String message, String detail);

        void onStopped();
    }

    private static final long LINK_TIMEOUT_MS = 18_000L;
    private static final long P2P_TIMEOUT_MS = 25_000L;
    private static final long BLE_IP_TIMEOUT_MS = 30_000L;
    private static final long ROUTE_TIMEOUT_MS = 15_000L;
    private static final long SURFACE_TIMEOUT_MS = 8_000L;
    private static final long RTSP_TOTAL_TIMEOUT_MS = 35_000L;
    private static final long FIRST_PACKET_TIMEOUT_MS = 6_000L;
    private static final int SOCKET_CONNECT_TIMEOUT_MS = 2_500;
    private static final long DISCOVER_RETRY_MS = 6_000L;

    private static final AtomicBoolean BUSY = new AtomicBoolean(false);
    @SuppressLint("StaticFieldLeak")
    private static volatile Worker current;

    private GlassesLivePreview() {
    }

    public static boolean isBusy() {
        return BUSY.get();
    }

    /** 실시간 화면을 시작한다. 이미 다른 작업 중이면 false. */
    public static boolean start(Context context, Listener listener) {
        if (context == null || listener == null) {
            return false;
        }
        Context app = context.getApplicationContext();
        if (GlassesCamera.isBusy() || GlassesWifiImporter.isBusy()) {
            return false;
        }
        if (!BUSY.compareAndSet(false, true)) {
            return false;
        }
        Worker worker = new Worker(app, listener);
        current = worker;
        worker.start();
        return true;
    }

    /** [■ 종료] · 화면 닫힘. 정리(02 01 15 01 · 바인딩 원복 · P2P 그룹 제거)는 작업 스레드가 한다. */
    public static void stop() {
        Worker worker = current;
        if (worker != null) {
            worker.cancel();
        }
    }

    /** SurfaceView 가 준비되면 넘긴다. 사라지면 null. */
    public static void setSurface(Surface surface) {
        Worker worker = current;
        if (worker != null) {
            worker.surface = surface;
        }
    }

    private static final class PreviewException extends Exception {
        final String detail;

        PreviewException(String message, String detail) {
            super(message);
            this.detail = detail;
        }
    }

    private static final class Cancelled extends Exception {
    }

    private static final class Worker extends Thread {

        private final Context app;
        private final Listener listener;
        private final GlassesBle ble;
        private final HeyCyanProtocol.FrameReader reader = new HeyCyanProtocol.FrameReader();
        private final Handler main = new Handler(Looper.getMainLooper());
        private final LivePreviewProtocol.ConnectionState connection = new LivePreviewProtocol.ConnectionState();
        private final LivePreviewProtocol.SessionState session = new LivePreviewProtocol.SessionState();
        private final StringBuilder diagnostics = new StringBuilder();

        volatile Surface surface;
        private volatile boolean cancelled;
        private volatile boolean cleaned;
        private volatile String glassesIp;
        private volatile boolean refused;
        private volatile int wifiErrorReason = -1;
        private volatile String wifiErrorText;
        private volatile boolean p2pConnected;
        private volatile WifiP2pInfo p2pInfo;
        private volatile String p2pFailure;
        private volatile int peersFound;
        private volatile int loggedPeerCount = -1;
        private volatile String lastPeerNames = "";
        private volatile boolean receiverRegistered;
        private volatile Socket rtspSocket;
        private volatile GlassesRtspPlayer player;
        private volatile Network p2pNetwork;
        private volatile String streamError;
        private volatile String playingUrl;
        private volatile boolean playing;
        private volatile int videoWidth = -1;
        private volatile int videoHeight = -1;

        private WifiP2pManager p2pManager;
        private WifiP2pManager.Channel p2pChannel;
        private Thread heartbeatThread;
        private long lastDiscoverAt;
        private int step;
        private String statusText = "";
        private String pairedName;
        private String pairedMac;

        Worker(Context app, Listener listener) {
            super("glasses-live-preview");
            this.app = app;
            this.listener = listener;
            this.ble = GlassesBle.get(app);
        }

        void cancel() {
            cancelled = true;
            Socket socket = rtspSocket;
            if (socket != null) {
                try {
                    socket.close();
                } catch (IOException ignored) {
                }
            }
            interrupt();
        }

        @Override
        public void run() {
            String error = null;
            String errorDetail = null;
            try {
                pairedName = Prefs.glassesName(app);
                pairedMac = Prefs.glassesAddress(app);
                boolean noName = pairedName == null || pairedName.trim().isEmpty();
                boolean noMac = pairedMac == null || pairedMac.trim().isEmpty();
                if (noName && noMac) {
                    throw new PreviewException(app.getString(R.string.live_no_glasses), null);
                }
                // 1) 안경 실시간 모드 요청
                stage(1, app.getString(R.string.live_stage_request), "");
                connectBle();
                checkCancelled();
                registerNotify();
                if (!startP2p()) {
                    throw new PreviewException(p2pFailure != null ? p2pFailure
                            : app.getString(R.string.live_route_missing), null);
                }
                session.onStartCommandSent();
                ble.write(LivePreviewProtocol.startLiveFrame());
                diag("안경 실시간 모드 명령 전송: 02 01 14 01 (BLE 0x41)");
                sleepFor(350);
                requestWifiIp();
                startHeartbeat();

                // 2) Wi-Fi Direct 연결
                stage(2, app.getString(R.string.live_stage_p2p), "안경 Wi-Fi Direct 피어를 찾는 중…");
                waitForP2p();

                // 3) 안경 IP 확인
                String connectedInfo = p2pInfo != null && p2pInfo.groupOwnerAddress != null
                        ? "Wi-Fi Direct 연결됨 (" + (p2pInfo.isGroupOwner ? "폰이 그룹주인" : "안경이 그룹주인")
                        + ", " + p2pInfo.groupOwnerAddress.getHostAddress() + ")" : "";
                stage(3, app.getString(R.string.live_stage_ip), connectedInfo);
                String ip = waitForGlassesIp();
                if (ip == null) {
                    String extra = wifiErrorText != null ? " (" + wifiErrorText + ")" : "";
                    throw new PreviewException(app.getString(R.string.live_ip_timeout) + extra,
                            peersSummary());
                }
                if (LivePreviewProtocol.isPhoneGroupOwnerAddress(ip,
                        p2pInfo != null && p2pInfo.isGroupOwner)) {
                    throw new PreviewException(app.getString(R.string.live_ip_timeout),
                            "안경이 알려 준 주소(" + ip + ")가 폰의 Wi-Fi Direct 그룹주인 주소입니다.");
                }
                diag("안경 IP 확인: " + ip + " (BLE 알림 0x08)");

                // 4) 영상 연결
                stage(4, app.getString(R.string.live_stage_connect), "안경 IP " + ip);
                findRoute(ip);
                Surface s = awaitSurface();
                if (s == null) {
                    throw new PreviewException(app.getString(R.string.live_surface_timeout), null);
                }
                if (refused) {
                    throw new PreviewException(app.getString(R.string.live_auth_needed), null);
                }
                openRtsp(ip, s);

                while (!cancelled) {
                    if (streamError != null) {
                        throw new PreviewException(app.getString(R.string.live_stream_ended)
                                + " (" + streamError + ")", null);
                    }
                    sleepFor(150);
                }
            } catch (Cancelled ignored) {
            } catch (PreviewException e) {
                if (!cancelled) {
                    error = e.getMessage();
                    errorDetail = e.detail;
                }
            } catch (Exception e) {
                Log.w(TAG, "live preview failed", e);
                if (!cancelled) {
                    error = app.getString(R.string.live_preview_error,
                            e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
                    errorDetail = null;
                }
            } finally {
                cleanup();
                BUSY.set(false);
                current = null;
                if (!cancelled && error != null) {
                    String detail = diagnostics.toString();
                    if (errorDetail != null && !errorDetail.isEmpty()) {
                        detail = detail.isEmpty() ? errorDetail : detail + "\n" + errorDetail;
                    }
                    listener.onError(error, detail);
                } else {
                    listener.onStopped();
                }
            }
        }

        // ---- 진행 표시 ----

        private void stage(int newStep, String status, String detail) {
            step = newStep;
            statusText = status == null ? "" : status;
            listener.onStage(newStep, statusText, detail == null ? "" : detail);
        }

        private void diag(String line) {
            if (line == null || line.isEmpty()) {
                return;
            }
            if (diagnostics.length() > 0) {
                diagnostics.append('\n');
            }
            diagnostics.append(line);
            listener.onStage(step, statusText, line);
        }

        private String peersSummary() {
            return peersFound > 0 ? "발견한 Wi-Fi Direct 피어: " + lastPeerNames
                    : "Wi-Fi Direct 피어를 찾지 못했습니다 (검색된 피어 0개)";
        }

        private void checkCancelled() throws Cancelled {
            if (cancelled) {
                throw new Cancelled();
            }
        }

        private void sleepFor(long ms) throws Cancelled {
            long end = SystemClock.uptimeMillis() + ms;
            while (SystemClock.uptimeMillis() < end) {
                checkCancelled();
                long left = end - SystemClock.uptimeMillis();
                if (left <= 0) {
                    break;
                }
                try {
                    Thread.sleep(Math.min(100L, left));
                } catch (InterruptedException e) {
                    throw new Cancelled();
                }
            }
        }

        // ---- 1) BLE ----

        private void connectBle() throws PreviewException, Cancelled {
            if (!ble.isHeyCyanReady()) {
                final Object lock = new Object();
                final boolean[] ready = {false};
                final String[] message = {""};
                ble.ensureConnected(new GlassesBle.LinkListener() {
                    @Override
                    public void onLink(boolean ok, String text) {
                        synchronized (lock) {
                            ready[0] = ok;
                            message[0] = text == null ? "" : text;
                            lock.notifyAll();
                        }
                    }
                });
                long deadline = SystemClock.uptimeMillis() + LINK_TIMEOUT_MS;
                synchronized (lock) {
                    while (message[0].isEmpty() && SystemClock.uptimeMillis() < deadline) {
                        checkCancelled();
                        long left = deadline - SystemClock.uptimeMillis();
                        if (left > 0) {
                            try {
                                lock.wait(Math.min(200L, left));
                            } catch (InterruptedException e) {
                                throw new Cancelled();
                            }
                        }
                    }
                }
                if (!ready[0]) {
                    throw new PreviewException(message[0].isEmpty()
                            ? app.getString(R.string.live_ble_timeout) : message[0], null);
                }
                sleepFor(400);
            }
            String fw = ble.firmwareVersion();
            String name = pairedName == null || pairedName.trim().isEmpty() ? "안경" : pairedName;
            diag("안경 연결됨: " + name + (fw != null && !fw.isEmpty() ? " (FW " + fw + ")" : ""));
        }

        private void registerNotify() {
            reader.reset();
            ble.setNotifyListener(new GlassesBle.NotifyListener() {
                @Override
                public void onNotify(byte[] value) {
                    List<HeyCyanProtocol.Frame> frames = reader.feed(value);
                    for (HeyCyanProtocol.Frame frame : frames) {
                        onFrame(frame);
                    }
                }
            });
            session.onNotifyListenerRegistered();
        }

        private void onFrame(HeyCyanProtocol.Frame frame) {
            if (frame == null) {
                return;
            }
            if (frame.isRefusal()) {
                refused = true;
                diag("안경이 제어 명령을 거절했습니다 (기기 인증 필요)");
                return;
            }
            if (frame.opcode != LivePreviewProtocol.CMD_DEVICE_NOTIFY) {
                return;
            }
            LivePreviewProtocol.Notify notify = LivePreviewProtocol.parseNotify(frame);
            if (notify == null) {
                return;
            }
            if (notify.isGlassesIp()) {
                if (notify.ip != null) {
                    glassesIp = notify.ip;
                    diag("안경 IP 알림 수신: " + notify.ip);
                } else {
                    diag("안경 IP 알림이 짧습니다 (" + notify.payloadLength + "바이트)");
                }
            } else if (notify.isWifiError()) {
                wifiErrorReason = notify.errorReason;
                String reason = LivePreviewProtocol.wifiErrorReasonText(notify.errorReason);
                wifiErrorText = reason != null ? reason : ("code " + notify.errorCode);
                diag("안경 Wi-Fi 오류 알림(0x09): " + wifiErrorText);
            }
        }

        private void requestWifiIp() {
            try {
                ble.write(LivePreviewProtocol.wifiIpRequestFrame());
            } catch (Exception ignored) {
            }
        }

        private void startHeartbeat() {
            if (heartbeatThread != null) {
                return;
            }
            heartbeatThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        while (!cancelled && !cleaned) {
                            Thread.sleep(LivePreviewProtocol.HEARTBEAT_INTERVAL_MS);
                            if (cancelled || cleaned) {
                                break;
                            }
                            try {
                                ble.write(LivePreviewProtocol.heartbeatFrame());
                            } catch (Exception e) {
                                Log.w(TAG, "heartbeat failed", e);
                            }
                        }
                    } catch (InterruptedException ignored) {
                    }
                }
            }, "glasses-live-heartbeat");
            heartbeatThread.setDaemon(true);
            heartbeatThread.start();
        }

        // ---- 2) Wi-Fi Direct ----

        @SuppressLint("MissingPermission")
        private boolean startP2p() {
            p2pManager = (WifiP2pManager) app.getSystemService(Context.WIFI_P2P_SERVICE);
            if (p2pManager == null) {
                p2pFailure = app.getString(R.string.live_route_missing);
                return false;
            }
            WifiManager wifi = (WifiManager) app.getApplicationContext()
                    .getSystemService(Context.WIFI_SERVICE);
            if (wifi != null && !wifi.isWifiEnabled()) {
                p2pFailure = app.getString(R.string.live_wifi_off);
                return false;
            }
            final CountDownLatch latch = new CountDownLatch(1);
            main.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        p2pChannel = p2pManager.initialize(app, Looper.getMainLooper(),
                                new WifiP2pManager.ChannelListener() {
                                    @Override
                                    public void onChannelDisconnected() {
                                        if (!cancelled && !cleaned) {
                                            p2pFailure = app.getString(R.string.live_route_missing);
                                        }
                                    }
                                });
                        if (p2pChannel == null) {
                            p2pFailure = app.getString(R.string.live_route_missing);
                            return;
                        }
                        IntentFilter filter = new IntentFilter();
                        filter.addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION);
                        filter.addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION);
                        filter.addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION);
                        filter.addAction(WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION);
                        ContextCompat.registerReceiver(app, p2pReceiver, filter,
                                ContextCompat.RECEIVER_NOT_EXPORTED);
                        receiverRegistered = true;
                        session.onP2pStarted();
                    } catch (Exception e) {
                        Log.w(TAG, "p2p init failed", e);
                        p2pFailure = app.getString(R.string.live_route_missing);
                    } finally {
                        latch.countDown();
                    }
                }
            });
            try {
                latch.await(3, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                return false;
            }
            if (p2pFailure != null) {
                return false;
            }
            triggerDiscover();
            return true;
        }

        @SuppressLint("MissingPermission")
        private void triggerDiscover() {
            lastDiscoverAt = SystemClock.uptimeMillis();
            main.post(new Runnable() {
                @Override
                public void run() {
                    final WifiP2pManager.Channel channel = p2pChannel;
                    if (channel == null || cleaned || cancelled || p2pManager == null) {
                        return;
                    }
                    try {
                        p2pManager.discoverPeers(channel, new WifiP2pManager.ActionListener() {
                            @Override
                            public void onSuccess() {
                                Log.i(TAG, "p2p discover started");
                                requestPeers();
                            }

                            @Override
                            public void onFailure(int reason) {
                                Log.w(TAG, "p2p discover failed: " + reasonName(reason));
                            }
                        });
                    } catch (SecurityException e) {
                        p2pFailure = app.getString(R.string.live_need_permission);
                    }
                }
            });
        }

        private void requestPeers() {
            final WifiP2pManager.Channel channel = p2pChannel;
            if (channel == null || p2pManager == null) {
                return;
            }
            try {
                p2pManager.requestPeers(channel, new WifiP2pManager.PeerListListener() {
                    @Override
                    public void onPeersAvailable(WifiP2pDeviceList peers) {
                        List<WifiP2pDevice> list = peers == null
                                ? new ArrayList<WifiP2pDevice>()
                                : new ArrayList<>(peers.getDeviceList());
                        onPeers(list);
                    }
                });
            } catch (SecurityException e) {
                p2pFailure = app.getString(R.string.live_need_permission);
            }
        }

        private void requestConnectionInfo() {
            final WifiP2pManager.Channel channel = p2pChannel;
            if (channel == null || p2pManager == null) {
                return;
            }
            try {
                p2pManager.requestConnectionInfo(channel, new WifiP2pManager.ConnectionInfoListener() {
                    @Override
                    public void onConnectionInfoAvailable(WifiP2pInfo info) {
                        if (info == null) {
                            return;
                        }
                        if (info.groupFormed) {
                            boolean first = !p2pConnected;
                            connection.onGroupFormed(true);
                            p2pConnected = true;
                            p2pInfo = info;
                            if (first) {
                                session.onP2pGroupFormed();
                                String owner = info.groupOwnerAddress == null ? ""
                                        : ", 그룹주인 " + info.groupOwnerAddress.getHostAddress();
                                diag("Wi-Fi Direct 연결됨 (" + (info.isGroupOwner ? "폰이 그룹주인"
                                        : "안경이 그룹주인") + owner + ")");
                            }
                        } else {
                            boolean lost = connection.onDisconnected();
                            p2pConnected = false;
                            p2pInfo = null;
                            if (lost && !cancelled && !cleaned && !playing && streamError == null) {
                                p2pFailure = app.getString(R.string.live_stream_ended);
                            }
                        }
                    }
                });
            } catch (SecurityException e) {
                p2pFailure = app.getString(R.string.live_need_permission);
            }
        }

        private final BroadcastReceiver p2pReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (intent == null || intent.getAction() == null) {
                    return;
                }
                String action = intent.getAction();
                if (WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION.equals(action)) {
                    int state = intent.getIntExtra(WifiP2pManager.EXTRA_WIFI_STATE, -1);
                    if (state != WifiP2pManager.WIFI_P2P_STATE_ENABLED) {
                        p2pFailure = app.getString(R.string.live_wifi_off);
                    }
                } else if (WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION.equals(action)) {
                    requestPeers();
                } else if (WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION.equals(action)) {
                    requestConnectionInfo();
                }
            }
        };

        @SuppressLint("MissingPermission")
        private void onPeers(List<WifiP2pDevice> peers) {
            if (peers.isEmpty()) {
                return;
            }
            peersFound = peers.size();
            StringBuilder names = new StringBuilder();
            for (WifiP2pDevice device : peers) {
                if (names.length() > 0) {
                    names.append(", ");
                }
                names.append(device.deviceName).append(" (")
                        .append(device.deviceAddress).append(')');
            }
            lastPeerNames = names.toString();
            Log.i(TAG, "p2p peers: " + lastPeerNames);
            if (p2pConnected || connection.isGroupFormed() || connection.isConnectRequested()) {
                return;
            }
            WifiP2pDevice available = null;
            WifiP2pDevice other = null;
            for (WifiP2pDevice device : peers) {
                if (!LivePreviewProtocol.matchesPairedPeer(device.deviceName,
                        device.deviceAddress, pairedName, pairedMac)) {
                    continue;
                }
                if (device.status == WifiP2pDevice.AVAILABLE) {
                    available = device;
                    break;
                }
                if (other == null) {
                    other = device;
                }
            }
            final WifiP2pDevice target = available != null ? available : other;
            if (target == null) {
                if (loggedPeerCount != peersFound) {
                    loggedPeerCount = peersFound;
                    diag("Wi-Fi Direct 피어 " + peers.size() + "개 발견 — 등록한 안경과 맞는 피어 없음: "
                            + lastPeerNames);
                }
                return;
            }
            if (!connection.beginConnect()) {
                return;
            }
            diag("Wi-Fi Direct 피어 연결 요청: " + target.deviceName + " (" + target.deviceAddress + ")");
            WifiP2pConfig config = new WifiP2pConfig();
            config.deviceAddress = target.deviceAddress;
            config.wps.setup = WpsInfo.PBC;
            try {
                p2pManager.connect(p2pChannel, config, new WifiP2pManager.ActionListener() {
                    @Override
                    public void onSuccess() {
                        Log.i(TAG, "p2p connect request sent");
                    }

                    @Override
                    public void onFailure(int reason) {
                        Log.w(TAG, "p2p connect failed: " + reasonName(reason));
                        connection.reset();
                        if (reason == WifiP2pManager.BUSY) {
                            removeGroupAndRediscover();
                        } else if (!p2pConnected) {
                            p2pFailure = app.getString(R.string.live_p2p_failed, reasonName(reason));
                        }
                    }
                });
            } catch (SecurityException e) {
                p2pFailure = app.getString(R.string.live_need_permission);
            }
        }

        private void removeGroupAndRediscover() {
            main.post(new Runnable() {
                @Override
                public void run() {
                    final WifiP2pManager.Channel channel = p2pChannel;
                    if (channel == null || p2pManager == null || cleaned || cancelled) {
                        return;
                    }
                    try {
                        p2pManager.removeGroup(channel, new WifiP2pManager.ActionListener() {
                            @Override
                            public void onSuccess() {
                                triggerDiscover();
                            }

                            @Override
                            public void onFailure(int reason) {
                                triggerDiscover();
                            }
                        });
                    } catch (Exception ignored) {
                    }
                }
            });
        }

        private void waitForP2p() throws PreviewException, Cancelled {
            long deadline = SystemClock.uptimeMillis() + P2P_TIMEOUT_MS;
            while (SystemClock.uptimeMillis() < deadline) {
                checkCancelled();
                if (p2pConnected) {
                    return;
                }
                if (p2pFailure != null) {
                    throw new PreviewException(p2pFailure, peersSummary());
                }
                long now = SystemClock.uptimeMillis();
                if (!connection.isConnectRequested() && now - lastDiscoverAt > DISCOVER_RETRY_MS) {
                    triggerDiscover();
                }
                sleepFor(150);
            }
            throw new PreviewException(app.getString(R.string.live_p2p_timeout), peersSummary());
        }

        private String waitForGlassesIp() throws Cancelled, PreviewException {
            long deadline = SystemClock.uptimeMillis() + BLE_IP_TIMEOUT_MS;
            long lastPoll = 0;
            while (SystemClock.uptimeMillis() < deadline) {
                checkCancelled();
                if (refused) {
                    throw new PreviewException(app.getString(R.string.live_auth_needed), null);
                }
                String ip = glassesIp;
                if (ip != null) {
                    return ip;
                }
                long now = SystemClock.uptimeMillis();
                if (now - lastPoll >= 3_000L) {
                    requestWifiIp();
                    lastPoll = now;
                }
                sleepFor(250);
            }
            return null;
        }

        // ---- 3) 경로·소켓 ----

        private void findRoute(String ip) throws Cancelled {
            ConnectivityManager cm = (ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) {
                return;
            }
            List<String> hints = LivePreviewProtocol.subnetHints(ip);
            long deadline = SystemClock.uptimeMillis() + ROUTE_TIMEOUT_MS;
            String previousSnapshot = null;
            long stableSince = 0;
            while (SystemClock.uptimeMillis() < deadline) {
                checkCancelled();
                for (Network network : cm.getAllNetworks()) {
                    NetworkCapabilities caps = cm.getNetworkCapabilities(network);
                    if (caps == null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                            || caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                        continue;
                    }
                    LinkProperties lp = cm.getLinkProperties(network);
                    if (lp == null) {
                        continue;
                    }
                    List<String> addresses = new ArrayList<>();
                    if (lp.getLinkAddresses() != null) {
                        for (android.net.LinkAddress la : lp.getLinkAddresses()) {
                            if (la.getAddress() != null) {
                                addresses.add(la.getAddress().getHostAddress());
                            }
                        }
                    }
                    if (!LivePreviewProtocol.isVerifiedP2pNetwork(lp.getInterfaceName(), addresses, hints)) {
                        continue;
                    }
                    String snapshot = lp.getInterfaceName() + " " + addresses;
                    long now = SystemClock.uptimeMillis();
                    if (!snapshot.equals(previousSnapshot)) {
                        previousSnapshot = snapshot;
                        stableSince = now;
                    } else if (now - stableSince >= 250L) {
                        p2pNetwork = network;
                        diag("Wi-Fi Direct 경로: " + lp.getInterfaceName() + " " + addresses);
                        return;
                    }
                }
                sleepFor(120);
            }
            diag("Wi-Fi Direct 전용 네트워크를 찾지 못해 기본 경로로 시도합니다");
        }

        private Surface awaitSurface() throws Cancelled {
            long deadline = SystemClock.uptimeMillis() + SURFACE_TIMEOUT_MS;
            while (SystemClock.uptimeMillis() < deadline) {
                checkCancelled();
                Surface s = surface;
                if (s != null && s.isValid()) {
                    return s;
                }
                sleepFor(100);
            }
            return null;
        }

        private String localAddressFor(Network network, String glassesIp) {
            ConnectivityManager cm = (ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) {
                return null;
            }
            LinkProperties lp = cm.getLinkProperties(network);
            if (lp == null || lp.getLinkAddresses() == null) {
                return null;
            }
            String prefix = LivePreviewProtocol.prefix24(glassesIp);
            String fallback = null;
            for (android.net.LinkAddress la : lp.getLinkAddresses()) {
                InetAddress addr = la.getAddress();
                if (!(addr instanceof Inet4Address)) {
                    continue;
                }
                String host = addr.getHostAddress();
                if (host == null || host.equals(glassesIp)) {
                    continue;
                }
                if (prefix != null && host.startsWith(prefix)) {
                    return host;
                }
                if (fallback == null || (fallback.startsWith("169.254.") && !host.startsWith("169.254."))) {
                    fallback = host;
                }
            }
            return fallback;
        }

        /**
         * 안경 IP 로 TCP 소켓을 연다. ① P2P 네트워크에만 묶인 소켓(프로세스 기본망= LTE/Wi-Fi 유지)
         * → ② P2P 인터페이스의 로컬 주소 바인딩 → ③ 프로세스 바인딩(되면 정리 때 반드시 원복)
         * → ④ 기본 경로 순서.
         */
        private Socket openSocket(String ip, int port, int timeoutMs) throws IOException {
            IOException last = null;
            Network network = p2pNetwork;
            if (network != null) {
                try {
                    Socket s = network.getSocketFactory().createSocket();
                    s.connect(new InetSocketAddress(ip, port), timeoutMs);
                    Log.i(TAG, "RTSP socket via network-bound socket");
                    return s;
                } catch (IOException e) {
                    last = e;
                }
                String local = localAddressFor(network, ip);
                if (local != null) {
                    try {
                        Socket s = new Socket();
                        s.bind(new InetSocketAddress(local, 0));
                        s.connect(new InetSocketAddress(ip, port), timeoutMs);
                        Log.i(TAG, "RTSP socket via local address " + local);
                        return s;
                    } catch (IOException e) {
                        last = e;
                    }
                }
                ConnectivityManager cm = (ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
                if (cm != null) {
                    boolean bound = false;
                    try {
                        bound = cm.bindProcessToNetwork(network);
                    } catch (Exception ignored) {
                    }
                    if (bound) {
                        session.onProcessBound();
                        try {
                            Socket s = new Socket();
                            s.connect(new InetSocketAddress(ip, port), timeoutMs);
                            Log.i(TAG, "RTSP socket via process P2P binding");
                            return s;
                        } catch (IOException e) {
                            last = e;
                            try {
                                cm.bindProcessToNetwork(null);
                            } catch (Exception ignored) {
                            }
                            session.onProcessUnbound();
                        }
                    }
                }
            }
            try {
                Socket s = new Socket();
                s.connect(new InetSocketAddress(ip, port), timeoutMs);
                return s;
            } catch (IOException e) {
                last = e;
            }
            throw last != null ? last : new IOException("연결할 수 없습니다");
        }

        // ---- 4) RTSP ----

        private void openRtsp(final String ip, Surface target) throws PreviewException, Cancelled {
            List<String> urls = LivePreviewProtocol.candidateUrls(ip);
            StringBuilder tried = new StringBuilder();
            long deadline = SystemClock.uptimeMillis() + RTSP_TOTAL_TIMEOUT_MS;
            int failedPort = -1;
            for (String url : urls) {
                checkCancelled();
                if (SystemClock.uptimeMillis() > deadline) {
                    tried.append("(전체 시간 초과)\n");
                    break;
                }
                int port = LivePreviewProtocol.portOf(url);
                if (port == failedPort) {
                    continue;
                }
                Socket socket;
                try {
                    socket = openSocket(ip, port, SOCKET_CONNECT_TIMEOUT_MS);
                } catch (IOException e) {
                    failedPort = port;
                    tried.append("rtsp://").append(ip).append(':').append(port)
                            .append(" — 연결 실패 (").append(e.getMessage()).append(")\n");
                    continue;
                }
                rtspSocket = socket;
                stage(4, app.getString(R.string.live_stage_connect), "RTSP 시도: " + url);
                GlassesRtspPlayer p = null;
                try {
                    playingUrl = url;
                    p = new GlassesRtspPlayer(target, new GlassesRtspPlayer.Callback() {
                        @Override
                        public void onVideoSize(int width, int height) {
                            videoWidth = width;
                            videoHeight = height;
                            listener.onVideoSize(width, height);
                        }

                        @Override
                        public void onFirstFrame() {
                            playing = true;
                            listener.onPlaying(playingUrl, videoWidth, videoHeight);
                        }

                        @Override
                        public void onStreamEnded(String reason) {
                            streamError = reason;
                        }
                    });
                    player = p;
                    if (p.open(socket, url, FIRST_PACKET_TIMEOUT_MS)) {
                        diag("RTSP 연결 성공: " + url);
                        stage(4, app.getString(R.string.live_stage_playing), url);
                        return;
                    }
                } catch (Exception e) {
                    Log.w(TAG, "RTSP failed " + url + ": " + e.getMessage());
                    tried.append(url).append(" — ")
                            .append(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage())
                            .append('\n');
                    player = null;
                    rtspSocket = null;
                    if (p != null) {
                        try {
                            p.stop();
                        } catch (Exception ignored) {
                        }
                    }
                    try {
                        socket.close();
                    } catch (IOException ignored) {
                    }
                }
            }
            throw new PreviewException(app.getString(R.string.live_rtsp_failed),
                    "시도한 RTSP 주소:\n" + tried);
        }

        // ---- 정리 ----

        private void cleanup() {
            if (cleaned) {
                return;
            }
            cleaned = true;
            Thread.interrupted();
            LivePreviewProtocol.SessionState.CleanupPlan plan = session.beginCleanup();
            // 1) RTSP·디코더 정지
            GlassesRtspPlayer p = player;
            player = null;
            if (p != null) {
                try {
                    p.stop();
                } catch (Exception ignored) {
                }
            }
            Socket socket = rtspSocket;
            rtspSocket = null;
            if (socket != null) {
                try {
                    socket.close();
                } catch (IOException ignored) {
                }
            }
            // 2) 프로세스 네트워크 바인딩 원복 (폰 인터넷 먼저 되돌린다)
            if (plan.restoreNetworkBinding) {
                try {
                    ConnectivityManager cm = (ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
                    if (cm != null) {
                        cm.bindProcessToNetwork(null);
                    }
                } catch (Exception e) {
                    Log.w(TAG, "bindProcessToNetwork(null) failed", e);
                }
                session.onProcessUnbound();
            }
            // 3) 안경 실시간 모드 종료 명령
            if (plan.sendStopCommand) {
                try {
                    ble.write(LivePreviewProtocol.stopLiveFrame());
                } catch (Exception ignored) {
                }
                session.onStopCommandSent();
                try {
                    Thread.sleep(200);
                } catch (InterruptedException ignored) {
                }
            }
            // 4) Wi-Fi Direct 그룹 제거 + 수신기 해제
            if (plan.removeP2pGroup) {
                cleanupP2p();
            }
            // 5) BLE 알림 해제
            if (plan.clearNotifyListener) {
                try {
                    ble.setNotifyListener(null);
                } catch (Exception ignored) {
                }
                session.onNotifyListenerCleared();
            }
            Thread heartbeat = heartbeatThread;
            heartbeatThread = null;
            if (heartbeat != null) {
                heartbeat.interrupt();
            }
        }

        private void cleanupP2p() {
            final WifiP2pManager manager = p2pManager;
            final WifiP2pManager.Channel channel = p2pChannel;
            if (manager == null || channel == null) {
                unregisterP2pReceiver();
                return;
            }
            final CountDownLatch latch = new CountDownLatch(1);
            main.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        manager.stopPeerDiscovery(channel, new WifiP2pManager.ActionListener() {
                            @Override
                            public void onSuccess() {
                            }

                            @Override
                            public void onFailure(int reason) {
                            }
                        });
                    } catch (Exception ignored) {
                    }
                    try {
                        manager.removeGroup(channel, new WifiP2pManager.ActionListener() {
                            @Override
                            public void onSuccess() {
                                closeChannel();
                            }

                            @Override
                            public void onFailure(int reason) {
                                closeChannel();
                            }

                            private void closeChannel() {
                                if (Build.VERSION.SDK_INT >= 27) {
                                    try {
                                        channel.close();
                                    } catch (Exception ignored) {
                                    }
                                }
                                latch.countDown();
                            }
                        });
                    } catch (Exception e) {
                        latch.countDown();
                    }
                }
            });
            try {
                latch.await(2_500, TimeUnit.MILLISECONDS);
            } catch (InterruptedException ignored) {
            }
            unregisterP2pReceiver();
            session.onP2pGroupRemoved();
        }

        private void unregisterP2pReceiver() {
            if (!receiverRegistered) {
                return;
            }
            receiverRegistered = false;
            try {
                app.unregisterReceiver(p2pReceiver);
            } catch (Exception ignored) {
            }
        }
    }

    private static String reasonName(int reason) {
        switch (reason) {
            case WifiP2pManager.P2P_UNSUPPORTED:
                return "P2P_UNSUPPORTED";
            case WifiP2pManager.BUSY:
                return "BUSY";
            case WifiP2pManager.NO_SERVICE_REQUESTS:
                return "NO_SERVICE_REQUESTS";
            default:
                return "ERROR";
        }
    }
}
