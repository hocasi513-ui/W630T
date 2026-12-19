package com.kangseongsig.w630t;

import android.annotation.SuppressLint;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.ConnectivityManager;
import android.net.ConnectivityManager.NetworkCallback;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.wifi.WifiManager;
import android.net.wifi.WifiNetworkSpecifier;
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

import androidx.annotation.RequiresApi;
import androidx.core.content.ContextCompat;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 📡 안경 실시간 화면(베타)을 한 번에 이끄는 작업 스레드(0.9.1 AP 모드 → 0.9.2 RTSP 진단·소켓 수정).
 *
 * <p>0.9.1 부터는 <b>AP 핫스팟 모드</b>({@code 02 01 14 02})를 먼저 시도한다. W630T_A3E2 처럼
 * Wi-Fi Direct 대신 안경 자체 핫스팟(전송 모드 {@code 02 01 04 02} 와 같은 방식)으로 Wi-Fi 를 여는
 * 기종을 위한 경로다.
 * <ol>
 *   <li>BLE 안경 연결 → 알림 수신 등록 → {@code 02 01 14 02} 전송, {@code 02 03} 로 IP 요청,
 *       5초마다 하트비트 {@code syncHeartBeat(4)}</li>
 *   <li>0x41 응답 {@code 02 01 14 <state> <ssidLen> <pskLen> <ssid> <psk>} (또는 {@code 02 01 04 …})
 *       로 핫스팟 이름·비밀번호를 받는다. 알림이 없으면 벤더 규칙 이름
 *       ({@link WifiTransferProtocol#derivedHotspotSsid}) + 기본 비밀번호로 시도한다.</li>
 *   <li>Android 10+ 의 {@link WifiNetworkSpecifier} + {@code ConnectivityManager.requestNetwork()} 로
 *       그 핫스팟에 붙고(사진 가져오기 {@link GlassesWifiImporter} 와 같은 방식) IPv4 주소가 올라올 때까지
 *       잠깐 기다린다. 0.9.2 는 RTSP 소켓을 ① 프로세스 바인딩(이미 묶였으면) ② {@code Network.getSocketFactory()}
 *       ③ {@code Network.bindSocket()} ④ {@code bindProcessToNetwork()} — 사진 가져오기에서 실기기로 검증된
 *       방식 — ⑤ 로컬 주소 바인딩 ⑥ 기본 경로 순으로 열고, 재생이 시작되거나 정리될 때 프로세스 바인딩을
 *       반드시 푼다.</li>
 *   <li>안경 IP 는 BLE 알림 0x73 type 0x08 → 핫스팟 게이트웨이 → 흔한 게이트웨이(192.168.31.1 등)
 *       순서로 후보를 만들되 0.9.2 부터는 핫스팟 대역(예: 192.168.31.x) 밖의 추측 주소는 건너뛴다.
 *       {@code rtsp://<ip>:8554/ch0} → {@code :554/testH264VideoStreamer} 를 포함해 8554·554 의 흔한 경로를
 *       차례로 시도하고, 시도한 모든 주소와 정확한 오류를 진단에 남긴다.</li>
 *   <li>0.9.2 — 안경 IP 의 모든 RTSP 주소가 실패하면 TCP 포트(80·443·554·1935·5000·8000·8080·8081·8554·8888·9000)
 *       를 600ms 병렬로 찔러 열린 포트를 진단에 남기고, 열린 새 포트에서도 RTSP 경로를 시도한다.</li>
 *   <li>0.9.2 — 핫스팟에 붙어 안경 IP 까지 확인한 뒤 RTSP 단계에서 실패하면 Wi-Fi Direct(02 01 14 01)로 25초를
 *       더 기다리지 않고 AP 모드의 실패 이유를 바로 보여 준다. 핫스팟 연결 자체가 안 됐을 때만 P2P 로 폴백한다.</li>
 * </ol>
 *
 * <p>종료·실패·화면 닫힘 어느 경우에도 정리({@link LivePreviewProtocol.SessionState#beginCleanup()})는
 * 반드시 한 번 실행한다: RTSP/디코더 정지 → 핫스팟 NetworkCallback 해제 → 프로세스 네트워크 바인딩 원복
 * → {@code 02 01 15 02}·{@code 02 01 09}·{@code 02 01 15 01} 전송 → P2P 그룹 제거 · 수신기 해제 →
 * BLE 알림 해제.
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
    private static final long AP_ANNOUNCE_TIMEOUT_MS = 6_000L;
    private static final long AP_JOIN_TIMEOUT_MS = 25_000L;
    private static final long AP_IP_WAIT_MS = 4_000L;
    private static final int MAX_HEX_FRAMES_LOGGED = 40;
    private static final int MAX_HEX_BYTES = 48;
    private static final long ROUTE_TIMEOUT_MS = 15_000L;
    private static final long SURFACE_TIMEOUT_MS = 8_000L;
    private static final long RTSP_TOTAL_TIMEOUT_MS = 35_000L;
    /** 0.9.2 — 첫 영상 패킷(IDR)이 PLAY 뒤 조금 늦게 올 수 있어 6초 → 8초. */
    private static final long FIRST_PACKET_TIMEOUT_MS = 8_000L;
    private static final int SOCKET_CONNECT_TIMEOUT_MS = 4_000;
    private static final long DISCOVER_RETRY_MS = 6_000L;
    /** 0.9.2 — 안경이 늦게 RTSP 서버를 열거나 응답이 느릴 때 이 포트를 건너뛰기까지의 타임아웃 횟수. */
    private static final int PORT_TIMEOUT_LIMIT = 2;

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
            worker.onSurface(surface);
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
        private volatile Network dataNetwork;
        /** 0.9.5 — RTSP 일시적 끊김 뒤 같은 주소로 자동 재연결할지(최대 3회, 500ms 간격). */
        private final LivePreviewProtocol.ReconnectPolicy rtspReconnect =
                new LivePreviewProtocol.ReconnectPolicy();
        /** 0.9.2 — AP 모드에서 안경 핫스팟에 실제로 붙었는지(Wi-Fi Direct 폴백 판단). */
        private volatile boolean apJoinedHotspot;
        /** 0.9.2 — 마지막으로 화면 진단에 남긴 줄(오류 화면에는 실패 이유 요약이 맨 위에 온다). */
        private volatile String lastDetail = "";
        /** 0.9.2 — 반복되는 0x73 텔레메트리(0x0B 온도 등)를 처음 한 번만 기록하는 필터. */
        private final LivePreviewProtocol.RepeatFilter repeatFilter =
                new LivePreviewProtocol.RepeatFilter();
        /** 0.9.2 — 방금 openSocket 이 어떤 방식으로 붙었는지(진단용). */
        private volatile String lastSocketVia = "";
        private volatile Network apNetwork;
        private volatile NetworkCallback apCallback;
        private volatile ConnectivityManager apCallbackManager;
        private volatile boolean apCallbackRegistered;
        private volatile boolean apLost;
        private volatile boolean apLiveStarted;
        private volatile boolean apStopSent;
        private volatile boolean apExitSent;
        private volatile boolean p2pLiveStarted;
        private volatile boolean p2pStopSent;
        private volatile WifiTransferProtocol.Hotspot announced;
        private final Object hotspotSignal = new Object();
        private int hexFramesLogged;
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

        /**
         * 0.9.4 — SurfaceView 가 Surface 를 새로 주거나(접기→펼치기·화면 켜짐) 사라졌을 때(null).
         * 이미 재생 중인 GlassesRtspPlayer 에도 알려 죽은 Surface 로 계속 그리지 않게 한다.
         */
        void onSurface(Surface newSurface) {
            surface = newSurface;
            GlassesRtspPlayer p = player;
            if (p != null) {
                p.updateSurface(newSurface);
            }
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
                // 1) 안경 실시간 모드 요청 (BLE 연결 · 알림 등록 · 하트비트)
                stage(1, app.getString(R.string.live_stage_request), "");
                connectBle();
                checkCancelled();
                registerNotify();
                session.onStartCommandSent();
                startHeartbeat();

                // 0.9.1 — AP 핫스팟 모드(02 01 14 02) 먼저, 안 되면 Wi-Fi Direct(02 01 14 01)
                PreviewException apError = null;
                boolean streamingStarted = false;
                if (canUseApMode()) {
                    try {
                        runApMode();
                        streamingStarted = true;
                    } catch (Cancelled c) {
                        throw c;
                    } catch (PreviewException e) {
                        apError = e;
                        diag("AP 모드 실패: " + e.getMessage());
                        stopApMode();
                    }
                } else {
                    diag("Android 10 미만이라 AP 핫스팟 모드(WifiNetworkSpecifier)를 쓸 수 없어 Wi-Fi Direct로 시도합니다");
                }
                if (!streamingStarted) {
                    checkCancelled();
                    if (refused) {
                        throw new PreviewException(app.getString(R.string.live_auth_needed), null);
                    }
                    // 0.9.2 — 안경 핫스팟에 붙어 안경 IP 까지 확인했으면(실패가 RTSP 단계라면)
                    // Wi-Fi Direct(02 01 14 01)로 25초를 더 기다리지 않고 AP 모드의 실패 이유를 바로 보여 준다.
                    boolean tryP2p = apError == null
                            || LivePreviewProtocol.shouldFallbackToP2p(apJoinedHotspot);
                    if (!tryP2p) {
                        diag("안경 핫스팟 연결·안경 IP 확인까지 됐으므로 Wi-Fi Direct 폴백(최대 25초 대기)은 건너뜁니다");
                        throw apError;
                    }
                    try {
                        runP2pMode();
                    } catch (PreviewException p2pError) {
                        if (apError != null) {
                            throw new PreviewException(app.getString(R.string.live_both_modes_failed,
                                    apError.getMessage(), p2pError.getMessage()),
                                    combineDetail(apError.detail, p2pError.detail));
                        }
                        throw p2pError;
                    }
                }

                while (!cancelled) {
                    String ended = streamError;
                    if (ended != null) {
                        // 0.9.5 — 일시적 소켓 오류(Software caused connection abort·ECONNRESET 등)로
                        // RTSP 가 끊기면 같은 주소로 최대 3회 자동 재연결한다.
                        if (!recoverRtspStream(ended)) {
                            String reason = streamError != null ? streamError : ended;
                            throw new PreviewException(app.getString(R.string.live_stream_ended)
                                    + " (" + reason + ")", null);
                        }
                        continue;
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
                    if (repeatFilter.suppressedCount() > 0) {
                        detail = detail + (detail.isEmpty() ? "" : "\n")
                                + "(같은 종류의 반복 BLE 알림 " + repeatFilter.suppressedCount()
                                + "개는 기록하지 않았습니다 — 0x73 0x0B 온도 알림 등)";
                    }
                    if (errorDetail != null && !errorDetail.isEmpty()) {
                        // 0.9.2 — 실패 이유(시도한 RTSP 주소·정확한 오류·열린 포트)를 화면 진단 맨 위에 둔다.
                        detail = detail.isEmpty() ? errorDetail
                                : errorDetail + "\n— 진단 기록 —\n" + detail;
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
            lastDetail = line;
            listener.onStage(step, statusText, lastDetail);
        }

        private static String combineDetail(String first, String second) {
            StringBuilder sb = new StringBuilder();
            if (first != null && !first.isEmpty()) {
                sb.append(first);
            }
            if (second != null && !second.isEmpty()) {
                if (sb.length() > 0) {
                    sb.append('\n');
                }
                sb.append(second);
            }
            return sb.toString();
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
                diag("안경이 제어 명령을 거절했습니다 (기기 인증 필요)" + rawHexNote(frame));
                return;
            }
            if (frame.opcode == LivePreviewProtocol.CMD_GLASSES_CONTROL) {
                // 0.9.1 — 0x41 응답은 그대로 16진수로 남겨 펌웨어가 무엇을 답했는지 화면 진단에 보인다.
                logRawHex("0x41", frame.payload);
                WifiTransferProtocol.Hotspot hotspot = LivePreviewProtocol.parseLiveHotspot(frame);
                if (hotspot != null) {
                    announced = hotspot;
                    synchronized (hotspotSignal) {
                        hotspotSignal.notifyAll();
                    }
                }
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
                logRawHex("0x73", frame.payload);
                if (notify.ip != null) {
                    glassesIp = notify.ip;
                    diag("안경 IP 알림 수신: " + notify.ip);
                } else {
                    diag("안경 IP 알림이 짧습니다 (" + notify.payloadLength + "바이트)");
                }
            } else if (notify.isWifiError()) {
                logRawHex("0x73", frame.payload);
                wifiErrorReason = notify.errorReason;
                String reason = LivePreviewProtocol.wifiErrorReasonText(notify.errorReason);
                wifiErrorText = reason != null ? reason : ("code " + notify.errorCode);
                diag("안경 Wi-Fi 오류 알림(0x09): " + wifiErrorText);
            } else {
                // 0.9.2 — 0x73 0x0B(안경 온도, 3초마다) 같은 반복 텔레메트리는 종류별로 처음 한 번만 남긴다.
                if (repeatFilter.firstTime(notify.type)) {
                    String note = notify.isTemperature()
                            ? "안경 온도 알림: " + notify.temperature + "°C (같은 종류의 반복 알림은 진단에서 생략)"
                            : "기타 알림 type 0x" + String.format(java.util.Locale.ROOT, "%02X", notify.type)
                            + " (같은 종류의 반복 알림은 진단에서 생략)";
                    diag("BLE 0x73 수신: " + LivePreviewProtocol.hex(frame.payload, MAX_HEX_BYTES) + " — " + note);
                }
            }
        }

        private String rawHexNote(HeyCyanProtocol.Frame frame) {
            if (frame == null || frame.payload == null || frame.payload.length == 0) {
                return "";
            }
            return " — " + LivePreviewProtocol.hex(frame.payload, MAX_HEX_BYTES);
        }

        /** 0x41·0x73 BLE 알림 payload 를 진단에 16진수로 남긴다(너무 많으면 줄인다). */
        private void logRawHex(String label, byte[] payload) {
            if (payload == null || payload.length == 0 || hexFramesLogged >= MAX_HEX_FRAMES_LOGGED) {
                return;
            }
            hexFramesLogged++;
            String text = LivePreviewProtocol.hex(payload, MAX_HEX_BYTES);
            diag("BLE " + label + " 수신: " + text);
            if (hexFramesLogged == MAX_HEX_FRAMES_LOGGED) {
                diag("BLE 0x41·0x73 원문 기록을 여기서 줄입니다 (" + MAX_HEX_FRAMES_LOGGED + "개까지)");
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

        // ---- 0.9.1: AP 핫스팟 모드 (02 01 14 02) ----

        private boolean canUseApMode() {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                return false;
            }
            WifiManager wifi = (WifiManager) app.getApplicationContext()
                    .getSystemService(Context.WIFI_SERVICE);
            if (wifi == null || !wifi.isWifiEnabled()) {
                p2pFailure = app.getString(R.string.live_wifi_off);
                diag("Wi-Fi 가 꺼져 있어 AP 핫스팟 모드를 쓸 수 없습니다");
                return false;
            }
            return true;
        }

        /**
         * AP 핫스팟 모드로 실시간 영상을 연다. 성공하면 RTSP 재생까지 시작한 뒤 돌아온다.
         * 실패하면 PreviewException (호출한 쪽이 stopApMode() 뒤 Wi-Fi Direct 로 넘어간다).
         */
        private void runApMode() throws PreviewException, Cancelled {
            apLiveStarted = true;
            // 0.9.5 — 안경 핫스팟(WifiNetworkSpecifier)에 붙는 동안에도 Gemini REST·Live 가
            // 5G/LTE 로 나가도록 셀룰러 네트워크(TRANSPORT_CELLULAR + INTERNET)를 미리 요청해 둔다.
            // 화면이 끝나면 정리(cleanup)에서 해제한다. 셀룰러가 없으면 기본망으로 떨어진다.
            CellularNetworkHelper.acquire(app);
            diag("5G/LTE 우회 네트워크 요청: 안경 핫스팟 중에도 Gemini 통신을 셀룰러(TRANSPORT_CELLULAR)로 보냅니다");
            try {
                ble.write(LivePreviewProtocol.startLiveApFrame());
            } catch (Exception e) {
                throw new PreviewException(app.getString(R.string.live_ap_join_failed),
                        "02 01 14 02 전송 실패: " + e.getMessage());
            }
            diag("안경 실시간 모드(AP 핫스팟) 명령 전송: 02 01 14 02 (BLE 0x41)");
            sleepFor(350);
            requestWifiIp();

            stage(2, app.getString(R.string.live_stage_ap), "안경 핫스팟 이름·비밀번호를 기다리는 중…");
            WifiTransferProtocol.Hotspot hotspot = awaitHotspot(AP_ANNOUNCE_TIMEOUT_MS);
            if (refused) {
                throw new PreviewException(app.getString(R.string.live_auth_needed), null);
            }
            if (hotspot != null) {
                diag("안경 핫스팟 알림 수신: " + hotspot.ssid + " (PSK " + hotspot.password.length() + "자)");
            } else {
                String ssid = WifiTransferProtocol.derivedHotspotSsid(pairedName, pairedMac);
                if (ssid == null) {
                    throw new PreviewException(app.getString(R.string.wifi_import_no_identity), null);
                }
                hotspot = new WifiTransferProtocol.Hotspot(ssid, WifiTransferProtocol.DEFAULT_HOTSPOT_PASSWORD);
                diag("핫스팟 이름 알림이 없어 규칙으로 만든 이름으로 시도: " + ssid);
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                joinApHotspot(hotspot);
            } else {
                throw new PreviewException(app.getString(R.string.live_ap_join_failed),
                        "Android 10 미만에서는 WifiNetworkSpecifier 를 쓸 수 없습니다");
            }
            apJoinedHotspot = true;
            diag("안경 핫스팟 연결됨: " + hotspot.ssid);
            diag("5G/LTE 우회 네트워크: " + (CellularNetworkHelper.currentNetwork() != null
                    ? "사용 가능(Gemini를 셀룰러로 보냄)" : "아직 없음(셀룰러가 없으면 기본망으로 시도)"));
            String gateway = gatewayAddress(apNetwork);
            if (gateway != null) {
                diag("핫스팟 게이트웨이: " + gateway);
            }

            // 3/4 안경 IP 확인: BLE 0x73 0x08 알림을 잠깐 기다리고, 없으면 게이트웨이·흔한 주소를 쓴다.
            stage(3, app.getString(R.string.live_stage_ip), "안경 핫스팟 연결됨 (" + hotspot.ssid + ")");
            long ipDeadline = SystemClock.uptimeMillis() + AP_IP_WAIT_MS;
            while (glassesIp == null && SystemClock.uptimeMillis() < ipDeadline) {
                checkCancelled();
                if (refused) {
                    throw new PreviewException(app.getString(R.string.live_auth_needed), null);
                }
                if (apLost) {
                    throw new PreviewException(app.getString(R.string.live_ap_join_failed),
                            "핫스팟 연결이 도중에 끊겼습니다");
                }
                sleepFor(120);
            }
            String notified = glassesIp;
            List<String> allIps = WifiTransferProtocol.ipCandidates(notified, gateway);
            if (allIps.isEmpty()) {
                throw new PreviewException(app.getString(R.string.live_rtsp_failed),
                        "안경 IP 후보를 찾지 못했습니다 (BLE IP 알림·핫스팟 게이트웨이 없음)");
            }
            // 0.9.2 — 핫스팟 대역(예: 192.168.31.x) 밖의 추측 주소(192.168.43.1·192.168.4.1)는 갈 수 없으므로 건너뜬다.
            List<String> ips = LivePreviewProtocol.sameSubnetCandidates(allIps,
                    gateway != null ? gateway : notified);
            if (ips.size() < allIps.size()) {
                diag("핫스팟 대역 밖의 추측 주소는 건너뜁니다: " + allIps);
            }
            diag("RTSP 대상 IP 후보: " + ips);

            // 4/4 영상 연결 — 5G/LTE 기본망은 두고 핫스팟 네트워크에만 묶은 소켓을 쓴다.
            stage(4, app.getString(R.string.live_stage_connect), "안경 IP " + ips.get(0));
            Surface s = awaitSurface();
            if (s == null) {
                throw new PreviewException(app.getString(R.string.live_surface_timeout), null);
            }
            if (refused) {
                throw new PreviewException(app.getString(R.string.live_auth_needed), null);
            }
            openRtsp(ips, s);
        }

        private WifiTransferProtocol.Hotspot awaitHotspot(long timeoutMs) throws Cancelled {
            long deadline = SystemClock.uptimeMillis() + timeoutMs;
            synchronized (hotspotSignal) {
                while (true) {
                    checkCancelled();
                    WifiTransferProtocol.Hotspot hotspot = announced;
                    if (hotspot != null) {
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
                        hotspotSignal.wait(Math.min(150L, remaining));
                    } catch (InterruptedException e) {
                        throw new Cancelled();
                    }
                }
            }
        }

        @RequiresApi(Build.VERSION_CODES.Q)
        private void joinApHotspot(WifiTransferProtocol.Hotspot hotspot)
                throws PreviewException, Cancelled {
            ConnectivityManager cm = (ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) {
                throw new PreviewException(app.getString(R.string.live_ap_join_failed), "ConnectivityManager 없음");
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
                            apLost = true;
                            lock.notifyAll();
                        }
                    }
                }
            };
            diag("폰에 뜨는 Wi-Fi 연결 창에서 안경 핫스팟 [" + hotspot.ssid + "] [연결]을 눌러 주세요");
            try {
                cm.requestNetwork(request, callback);
            } catch (SecurityException e) {
                throw new PreviewException(app.getString(R.string.live_need_permission), null);
            } catch (IllegalArgumentException e) {
                throw new PreviewException(app.getString(R.string.live_ap_join_failed), e.getMessage());
            }
            apCallback = callback;
            apCallbackManager = cm;
            apCallbackRegistered = true;

            long deadline = SystemClock.uptimeMillis() + AP_JOIN_TIMEOUT_MS;
            synchronized (lock) {
                while (!done[0]) {
                    checkCancelled();
                    long remaining = deadline - SystemClock.uptimeMillis();
                    if (remaining <= 0) {
                        break;
                    }
                    try {
                        lock.wait(Math.min(200L, remaining));
                    } catch (InterruptedException e) {
                        throw new Cancelled();
                    }
                }
            }
            if (!done[0] || found[0] == null) {
                unregisterApCallback();
                if (unavailable[0]) {
                    throw new PreviewException(app.getString(R.string.live_ap_join_failed), null);
                }
                throw new PreviewException(app.getString(R.string.live_ap_join_timeout), null);
            }
            apNetwork = found[0];
            dataNetwork = found[0];
            // 0.9.2 — onAvailable 직후에는 DHCP 주소·경로가 아직 안 올라왔을 수 있어 잠깐 기다린다.
            waitForIpv4(found[0], 3_000L);
            sleepFor(300);
        }

        /** 0.9.2 — WifiNetworkSpecifier 로 붙은 네트워크에 IPv4 주소(169.254.x 제외)가 올라올 때까지 기다린다. */
        private void waitForIpv4(Network network, long timeoutMs) throws Cancelled {
            ConnectivityManager cm = (ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null || network == null) {
                return;
            }
            long deadline = SystemClock.uptimeMillis() + timeoutMs;
            while (SystemClock.uptimeMillis() < deadline) {
                checkCancelled();
                try {
                    LinkProperties lp = cm.getLinkProperties(network);
                    if (lp != null && lp.getLinkAddresses() != null) {
                        for (android.net.LinkAddress la : lp.getLinkAddresses()) {
                            if (la.getAddress() instanceof Inet4Address) {
                                String host = la.getAddress().getHostAddress();
                                if (host != null && !host.startsWith("169.254.")) {
                                    diag("핫스팟에서 폰이 받은 IP: " + host);
                                    return;
                                }
                            }
                        }
                    }
                } catch (Exception e) {
                    Log.w(TAG, "getLinkProperties failed", e);
                }
                sleepFor(100);
            }
            diag("핫스팟에서 폰의 IPv4 주소를 아직 못 봤습니다 (계속 진행)");
        }

        private void unregisterApCallback() {
            NetworkCallback callback = apCallback;
            ConnectivityManager cm = apCallbackManager;
            if (apCallbackRegistered && callback != null && cm != null) {
                apCallbackRegistered = false;
                try {
                    cm.unregisterNetworkCallback(callback);
                } catch (Exception e) {
                    Log.w(TAG, "unregisterNetworkCallback failed", e);
                }
            }
            apCallback = null;
            apCallbackManager = null;
        }

        /** AP 모드를 닫는다: 프로세스 바인딩 원복 → NetworkCallback 해제 → 02 01 15 02 · 02 01 09 전송. */
        private void stopApMode() {
            restoreProcessBinding();
            unregisterApCallback();
            // 0.9.5 — AP 모드를 닫으면 5G/LTE 우회 네트워크 요청도 해제한다(정리에서 한 번 더 해도 안전).
            CellularNetworkHelper.release(app);
            Network network = apNetwork;
            apNetwork = null;
            if (network != null && network.equals(dataNetwork)) {
                dataNetwork = null;
            }
            sendApStopCommands();
            try {
                sleepFor(500);
            } catch (Cancelled ignored) {
            }
        }

        /** 0.9.2 — 프로세스 네트워크 바인딩(bindProcessToNetwork)을 원래 기본망으로 되돌린다. */
        private void restoreProcessBinding() {
            if (!session.isProcessBound()) {
                return;
            }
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

        private void sendApStopCommands() {
            if (apLiveStarted && !apStopSent) {
                apStopSent = true;
                try {
                    ble.write(LivePreviewProtocol.stopLiveApFrame());
                } catch (Exception ignored) {
                }
                try {
                    Thread.sleep(120);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
            if (apLiveStarted && !apExitSent) {
                apExitSent = true;
                try {
                    // 핫스팟(AP)을 닫을 때는 전송 모드 종료(02 01 09)도 함께 보낸다.
                    ble.write(WifiTransferProtocol.exitTransferModeFrame());
                } catch (Exception ignored) {
                }
            }
        }

        private String gatewayAddress(Network network) {
            if (network == null) {
                return null;
            }
            ConnectivityManager cm = (ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) {
                return null;
            }
            try {
                LinkProperties lp = cm.getLinkProperties(network);
                if (lp == null) {
                    return null;
                }
                String gateway = null;
                for (android.net.RouteInfo route : lp.getRoutes()) {
                    if (route.isDefaultRoute() && route.getGateway() instanceof Inet4Address) {
                        gateway = route.getGateway().getHostAddress();
                        break;
                    }
                }
                if (gateway == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    if (lp.getDhcpServerAddress() instanceof Inet4Address) {
                        gateway = lp.getDhcpServerAddress().getHostAddress();
                    }
                }
                if (gateway == null && lp.getLinkAddresses() != null) {
                    // 기본 경로가 없으면 폰이 받은 /24 대역의 .1 을 게이트웨이로 추정한다.
                    for (android.net.LinkAddress la : lp.getLinkAddresses()) {
                        if (!(la.getAddress() instanceof Inet4Address)) {
                            continue;
                        }
                        String host = la.getAddress().getHostAddress();
                        String prefix = LivePreviewProtocol.prefix24(host);
                        if (prefix != null && !host.startsWith("169.254.")) {
                            String guess = prefix + "1";
                            if (!guess.equals(host)) {
                                gateway = guess;
                            }
                            break;
                        }
                    }
                }
                return gateway;
            } catch (Exception e) {
                Log.w(TAG, "gatewayAddress failed", e);
                return null;
            }
        }

        // ---- 2) Wi-Fi Direct (02 01 14 01 · 폴백) ----

        private void runP2pMode() throws PreviewException, Cancelled {
            if (!startP2p()) {
                throw new PreviewException(p2pFailure != null ? p2pFailure
                        : app.getString(R.string.live_route_missing), null);
            }
            p2pLiveStarted = true;
            ble.write(LivePreviewProtocol.startLiveFrame());
            diag("안경 실시간 모드 명령 전송: 02 01 14 01 (BLE 0x41)");
            sleepFor(350);
            requestWifiIp();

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
            openRtsp(Collections.singletonList(ip), s);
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
                        dataNetwork = network;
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
         * 안경 IP 로 TCP 소켓을 연다(0.9.2 개정).
         * <ol>
         *   <li>이미 프로세스가 안경 네트워크에 묶여 있으면 그대로 연다.</li>
         *   <li>{@code Network.getSocketFactory()} — 프로세스 기본망(5G/LTE)을 건드리지 않는 소켓.</li>
         *   <li>{@code Network.bindSocket()} — 같은 네트워크에 소켓만 묶는다.</li>
         *   <li>{@code bindProcessToNetwork()} — 사진 가져오기(GlassesWifiImporter)에서 삼성 Android 15 실기기로
         *       검증된 방식. 재생이 시작되거나 정리될 때 반드시 원래 기본망으로 되돌린다.</li>
         *   <li>안경 네트워크의 로컬 IP 주소에 소켓을 묶어 연결.</li>
         *   <li>기본 경로.</li>
         * </ol>
         * 실패하면 마지막 IOException 을 던진다.
         */
        private Socket openSocket(String ip, int port, int timeoutMs) throws IOException {
            lastSocketVia = "";
            IOException last = null;
            // 첫 방식은 온전한 시간을, 뒤따르는 대체 방식은 짧게(최대 2초) 기다려 합계 시간을 줄인다.
            int extraTimeout = Math.min(timeoutMs, 2_000);
            Network network = dataNetwork;
            ConnectivityManager cm = (ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (network != null && session.isProcessBound()) {
                try {
                    Socket s = new Socket();
                    s.connect(new InetSocketAddress(ip, port), timeoutMs);
                    lastSocketVia = "프로세스 네트워크 바인딩";
                    Log.i(TAG, "RTSP socket via process binding (already bound)");
                    return s;
                } catch (IOException e) {
                    last = e;
                }
            }
            if (network != null) {
                try {
                    Socket s = network.getSocketFactory().createSocket();
                    s.connect(new InetSocketAddress(ip, port), timeoutMs);
                    lastSocketVia = "네트워크 전용 소켓(Network.getSocketFactory)";
                    Log.i(TAG, "RTSP socket via network-bound socket");
                    return s;
                } catch (IOException e) {
                    last = e;
                }
                try {
                    Socket s = new Socket();
                    network.bindSocket(s);
                    s.connect(new InetSocketAddress(ip, port), extraTimeout);
                    lastSocketVia = "network.bindSocket";
                    Log.i(TAG, "RTSP socket via Network.bindSocket");
                    return s;
                } catch (IOException e) {
                    last = e;
                } catch (RuntimeException e) {
                    last = new IOException(e.getMessage() == null
                            ? e.getClass().getSimpleName() : e.getMessage());
                }
                if (cm != null && !session.isProcessBound()) {
                    boolean bound = false;
                    try {
                        bound = cm.bindProcessToNetwork(network);
                    } catch (Exception ignored) {
                    }
                    if (bound) {
                        session.onProcessBound();
                        try {
                            Socket s = new Socket();
                            s.connect(new InetSocketAddress(ip, port), extraTimeout);
                            lastSocketVia = "프로세스 네트워크 바인딩(bindProcessToNetwork)";
                            Log.i(TAG, "RTSP socket via process binding");
                            return s;
                        } catch (IOException e) {
                            last = e;
                            restoreProcessBinding();
                        }
                    } else {
                        Log.w(TAG, "bindProcessToNetwork was refused");
                    }
                }
                String local = localAddressFor(network, ip);
                if (local != null) {
                    try {
                        Socket s = new Socket();
                        s.bind(new InetSocketAddress(local, 0));
                        s.connect(new InetSocketAddress(ip, port), extraTimeout);
                        lastSocketVia = "로컬 주소 " + local + " 바인딩";
                        Log.i(TAG, "RTSP socket via local address " + local);
                        return s;
                    } catch (IOException e) {
                        last = e;
                    }
                }
            }
            try {
                Socket s = new Socket();
                s.connect(new InetSocketAddress(ip, port), extraTimeout);
                lastSocketVia = "기본 경로";
                return s;
            } catch (IOException e) {
                last = e;
            }
            throw last != null ? last : new IOException("연결할 수 없습니다");
        }

        // ---- 4) RTSP ----

        /**
         * 0.9.2 — 안경 IP 들에서 RTSP 를 시도한다. 시도한 모든 주소와 정확한 오류를 diag() 와
         * 실패 상세(errorDetail)에 남기고, 모든 RTSP 주소가 실패하면 병렬 TCP 포트 검사를 돌린다.
         */
        private void openRtsp(List<String> ips, Surface target) throws PreviewException, Cancelled {
            StringBuilder tried = new StringBuilder();
            StringBuilder probeSummary = new StringBuilder();
            long deadline = SystemClock.uptimeMillis() + RTSP_TOTAL_TIMEOUT_MS;
            for (String ip : ips) {
                if (SystemClock.uptimeMillis() > deadline) {
                    tried.append("(전체 시간 초과)\n");
                    diag("RTSP 전체 시간 초과 — 남은 IP 는 시도하지 않았습니다");
                    break;
                }
                List<String> urls = LivePreviewProtocol.candidateUrls(ip);
                if (tryRtspUrls(ip, urls, target, tried, deadline)) {
                    return;
                }
                if (SystemClock.uptimeMillis() > deadline) {
                    tried.append("(전체 시간 초과)\n");
                    break;
                }
                // 0.9.2 — 안경 IP 의 모든 RTSP 주소가 실패했다. 실제로 열린 TCP 포트를 병렬로 찔러 본다.
                Set<Integer> triedPorts = new HashSet<>();
                for (String url : urls) {
                    triedPorts.add(LivePreviewProtocol.portOf(url));
                }
                List<Integer> open = probePorts(ip);
                probeSummary.append("열린 TCP 포트 (").append(ip).append("): ")
                        .append(open.isEmpty() ? "없음" : open).append('\n');
                for (Integer port : open) {
                    if (triedPorts.contains(port)) {
                        continue;
                    }
                    checkCancelled();
                    if (SystemClock.uptimeMillis() > deadline) {
                        break;
                    }
                    diag("열린 포트 " + port + " 에서 RTSP 경로를 시도합니다");
                    List<String> extra = LivePreviewProtocol.candidateUrlsOnPort(ip, port);
                    if (tryRtspUrls(ip, extra, target, tried, deadline)) {
                        return;
                    }
                }
                // 열린 포트(554·8554)가 있었거나 아무 포트도 없었으면 대표 주소를 한 번 더 시도한다
                // (안경 RTSP 서버가 핫스팟 연결 직후 늦게 뜨는 경우를 잡는다).
                if (SystemClock.uptimeMillis() + 2_000L < deadline) {
                    List<String> again = new ArrayList<>();
                    for (String url : urls) {
                        if (open.contains(LivePreviewProtocol.portOf(url)) && again.size() < 2) {
                            again.add(url);
                        }
                    }
                    if (again.isEmpty() && open.isEmpty()) {
                        again.add(LivePreviewProtocol.rtspUrl(ip, LivePreviewProtocol.RTSP_PRIMARY_PORT, "ch0"));
                        again.add(LivePreviewProtocol.rtspUrl(ip, LivePreviewProtocol.RTSP_FALLBACK_PORT,
                                "testH264VideoStreamer"));
                    }
                    if (!again.isEmpty()) {
                        diag("한 번 더 시도: " + again);
                        if (tryRtspUrls(ip, again, target, tried, deadline)) {
                            return;
                        }
                    }
                }
            }
            throw new PreviewException(app.getString(R.string.live_rtsp_failed),
                    "시도한 RTSP 주소:\n" + tried + probeSummary);
        }

        /**
         * 0.9.2 — 주소 목록을 차례로 시도한다. 성공하면 true. 시도한 주소와 오류는
         * diag() 와 [tried] 에 그대로 남긴다. 연결이 안 되는 포트는 같은 포트의 나머지 경로를 건너뛰고,
         * 두 번 연속 시간 초과인 포트도 건너뛴다.
         */
        private boolean tryRtspUrls(String ip, List<String> urls, Surface target, StringBuilder tried,
                                    long deadline) throws Cancelled {
            int currentPort = -1;
            int failedPort = -1;
            int timeoutsOnPort = 0;
            for (String url : urls) {
                checkCancelled();
                int port = LivePreviewProtocol.portOf(url);
                if (port != currentPort) {
                    currentPort = port;
                    failedPort = -1;
                    timeoutsOnPort = 0;
                }
                if (port == failedPort) {
                    continue;
                }
                if (SystemClock.uptimeMillis() > deadline) {
                    tried.append("(전체 시간 초과)\n");
                    diag("RTSP 전체 시간 초과 — 남은 주소는 시도하지 않았습니다");
                    return false;
                }
                stage(4, app.getString(R.string.live_stage_connect), "RTSP 시도: " + url);
                Socket socket;
                try {
                    socket = openSocket(ip, port, SOCKET_CONNECT_TIMEOUT_MS);
                } catch (IOException e) {
                    failedPort = port;
                    String reason = LivePreviewProtocol.describeError(e);
                    diag("RTSP 실패: " + url + " — TCP 연결 실패: " + reason);
                    tried.append(url).append(" — TCP 연결 실패: ").append(reason).append('\n');
                    continue;
                }
                rtspSocket = socket;
                diag("TCP 연결됨: " + ip + ":" + port
                        + (lastSocketVia == null || lastSocketVia.isEmpty() ? "" : " (" + lastSocketVia + ")"));
                GlassesRtspPlayer p = null;
                try {
                    playingUrl = url;
                    p = new GlassesRtspPlayer(target, playerCallback());
                    player = p;
                    // 0.9.4 — 플레이어를 만든 직후 최신 Surface 를 다시 맞춘다(그 사이 바뀌었을 수 있다).
                    Surface latest = surface;
                    if (latest != null) {
                        p.updateSurface(latest);
                    }
                    if (p.open(socket, url, FIRST_PACKET_TIMEOUT_MS)) {
                        diag("RTSP 연결 성공: " + url);
                        stage(4, app.getString(R.string.live_stage_playing), url);
                        // 0.9.2 — 재생이 시작됐으면 프로세스 바인딩을 풀어 5G/LTE 로 Gemini 도 쓸 수 있게 한다.
                        // 이미 연결된 RTSP 소켓은 그대로 안경 핫스팟에 묶여 있다.
                        restoreProcessBinding();
                        return true;
                    }
                } catch (Exception e) {
                    String reason = LivePreviewProtocol.describeError(e);
                    if (isTimeout(e)) {
                        timeoutsOnPort++;
                    }
                    Log.w(TAG, "RTSP failed " + url + ": " + e.getMessage());
                    diag("RTSP 실패: " + url + " — " + reason);
                    tried.append(url).append(" — ").append(reason).append('\n');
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
                    if (timeoutsOnPort >= PORT_TIMEOUT_LIMIT) {
                        failedPort = port;
                        diag(port + " 포트에서 응답이 없어 남은 경로는 건너뜁니다");
                        tried.append("(").append(port).append(" 포트: 응답 없음 ")
                                .append(PORT_TIMEOUT_LIMIT).append("회 — 남은 경로 건너뜀)\n");
                    }
                }
            }
            return false;
        }

        private static boolean isTimeout(Throwable error) {
            if (error == null) {
                return false;
            }
            if (error instanceof java.net.SocketTimeoutException) {
                return true;
            }
            String message = error.getMessage() == null ? "" : error.getMessage().toUpperCase(java.util.Locale.ROOT);
            return message.contains("ETIMEDOUT") || message.contains("TIMED OUT") || message.contains("TIMEOUT");
        }

        // ---- 0.9.5: RTSP 일시적 끊김 자동 재연결 ----

        /** 어느 RTSP 플레이어(처음 연결·재연결 모두)든 같은 콜백을 쓴다. */
        private GlassesRtspPlayer.Callback playerCallback() {
            return new GlassesRtspPlayer.Callback() {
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
            };
        }

        /** 0.9.5 — 안경 데이터 경로(AP 핫스팟 / Wi-Fi Direct)가 아직 살아 있는지. */
        private boolean isDataPathUp() {
            if (cancelled || cleaned || apLost) {
                return false;
            }
            if (apNetwork != null) {
                return true;
            }
            if (p2pLiveStarted) {
                return p2pConnected && dataNetwork != null;
            }
            return dataNetwork != null;
        }

        /**
         * 0.9.5 — RTSP 가 일시적 소켓 오류(Software caused connection abort·ECONNRESET 등)로 끊겼고
         * 안경 데이터 경로가 살아 있으면, 같은 주소로 최대 3회(500ms 간격) 자동 재연결한다.
         *
         * @return 다시 재생을 시작했으면 true. false 면 streamError 에 마지막 이유가 들어 있다.
         */
        private boolean recoverRtspStream(String firstReason) throws Cancelled {
            if (!rtspReconnect.onDrop(firstReason, isDataPathUp())) {
                return false;
            }
            while (rtspReconnect.shouldRetry(isDataPathUp())) {
                checkCancelled();
                if (!rtspReconnect.beginAttempt()) {
                    break;
                }
                int attempt = rtspReconnect.attempts();
                diag("안경 영상이 끊어졌습니다 (" + firstReason + ") — 같은 주소로 RTSP 자동 재연결 시도 "
                        + attempt + "/" + LivePreviewProtocol.ReconnectPolicy.MAX_ATTEMPTS
                        + " (" + LivePreviewProtocol.ReconnectPolicy.BACKOFF_MS + "ms 뒤)");
                sleepFor(LivePreviewProtocol.ReconnectPolicy.BACKOFF_MS);
                if (!isDataPathUp()) {
                    break;
                }
                streamError = null;
                if (reconnectRtsp()) {
                    rtspReconnect.onConnected();
                    diag("RTSP 자동 재연결 성공 (" + attempt + "/"
                            + LivePreviewProtocol.ReconnectPolicy.MAX_ATTEMPTS + "): " + playingUrl);
                    return true;
                }
                if (streamError == null) {
                    streamError = firstReason;
                }
            }
            diag("RTSP 자동 재연결을 중단합니다 (" + rtspReconnect.attempts() + "회 시도)");
            return false;
        }

        /** 0.9.5 — 끊긴 RTSP 스트림을 같은 주소(rtsp://192.168.31.1:8554/ch0 등)로 다시 연다. */
        private boolean reconnectRtsp() throws Cancelled {
            String url = playingUrl;
            GlassesRtspPlayer old = player;
            player = null;
            if (old != null) {
                try {
                    old.stop();
                } catch (Exception ignored) {
                }
            }
            Socket oldSocket = rtspSocket;
            rtspSocket = null;
            if (oldSocket != null) {
                try {
                    oldSocket.close();
                } catch (IOException ignored) {
                }
            }
            if (url == null || url.isEmpty()) {
                streamError = "RTSP 주소를 알 수 없습니다";
                diag("RTSP 재연결 실패: " + streamError);
                return false;
            }
            String ip = LivePreviewProtocol.hostOf(url);
            int port = LivePreviewProtocol.portOf(url);
            if (ip == null || port <= 0) {
                streamError = "RTSP 주소를 해석할 수 없습니다: " + url;
                diag("RTSP 재연결 실패: " + streamError);
                return false;
            }
            Surface target = surface;
            if (target == null || !target.isValid()) {
                target = awaitSurface();
                if (target == null) {
                    streamError = app.getString(R.string.live_surface_timeout);
                    diag("RTSP 재연결 실패: " + streamError);
                    return false;
                }
            }
            stage(4, app.getString(R.string.live_stage_connect), "RTSP 재연결: " + url);
            Socket socket;
            try {
                socket = openSocket(ip, port, SOCKET_CONNECT_TIMEOUT_MS);
            } catch (IOException e) {
                String reason = LivePreviewProtocol.describeError(e);
                streamError = "RTSP 재연결 실패: " + reason;
                diag("RTSP 재연결 실패: " + url + " — TCP 연결 실패: " + reason);
                return false;
            }
            rtspSocket = socket;
            diag("TCP 연결됨(재연결): " + ip + ":" + port
                    + (lastSocketVia == null || lastSocketVia.isEmpty() ? "" : " (" + lastSocketVia + ")"));
            GlassesRtspPlayer p = null;
            try {
                p = new GlassesRtspPlayer(target, playerCallback());
                player = p;
                Surface latest = surface;
                if (latest != null) {
                    p.updateSurface(latest);
                }
                if (p.open(socket, url, FIRST_PACKET_TIMEOUT_MS)) {
                    playing = true;
                    stage(4, app.getString(R.string.live_stage_playing), url);
                    listener.onPlaying(url, videoWidth, videoHeight);
                    return true;
                }
                streamError = "RTSP 재연결 실패: " + url;
            } catch (Exception e) {
                String reason = LivePreviewProtocol.describeError(e);
                Log.w(TAG, "RTSP reconnect failed " + url + ": " + e.getMessage());
                diag("RTSP 재연결 실패: " + url + " — " + reason);
                streamError = "RTSP 재연결 실패: " + reason;
            }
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
            return false;
        }

        /** 0.9.2 — 안경 IP 에서 열린 TCP 포트를 병렬(600ms)로 검사해 진단에 남긴다. */
        private List<Integer> probePorts(final String ip) throws Cancelled {
            diag("열린 TCP 포트 검사: " + ip + " → " + Arrays.toString(LivePreviewProtocol.PORT_PROBE_PORTS)
                    + " (" + LivePreviewProtocol.PORT_PROBE_TIMEOUT_MS + "ms 병렬)");
            LivePreviewProtocol.PortConnector connector = new LivePreviewProtocol.PortConnector() {
                @Override
                public Socket connect(String host, int port, int timeoutMs) throws IOException {
                    Network network = dataNetwork;
                    if (network == null) {
                        Socket s = new Socket();
                        s.connect(new InetSocketAddress(host, port), timeoutMs);
                        return s;
                    }
                    if (session.isProcessBound()) {
                        Socket s = new Socket();
                        s.connect(new InetSocketAddress(host, port), timeoutMs);
                        return s;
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
                            Socket s = new Socket();
                            s.connect(new InetSocketAddress(host, port), timeoutMs);
                            return s;
                        }
                    }
                    Socket s = network.getSocketFactory().createSocket();
                    s.connect(new InetSocketAddress(host, port), timeoutMs);
                    return s;
                }
            };
            List<Integer> open = LivePreviewProtocol.probeOpenPorts(ip, LivePreviewProtocol.PORT_PROBE_PORTS,
                    LivePreviewProtocol.PORT_PROBE_TIMEOUT_MS, connector);
            checkCancelled();
            if (open.isEmpty()) {
                diag("열린 TCP 포트 없음 (" + ip + ") — 안경 RTSP 서버가 아직 안 열렸거나 다른 포트·방화벽일 수 있습니다");
            } else {
                diag("열린 TCP 포트 (" + ip + "): " + open);
            }
            return open;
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
            // 2) 핫스팟 NetworkCallback 해제 (폰을 5G/LTE 기본망으로 되돌린다) + 프로세스 바인딩 원복
            unregisterApCallback();
            // 0.9.5 — 5G/LTE 우회 네트워크 요청 해제(안경 실시간 화면 종료·실패·화면 닫힘 모두 여기로 모인다)
            CellularNetworkHelper.release(app);
            apNetwork = null;
            if (plan.restoreNetworkBinding) {
                restoreProcessBinding();
            }
            // 3) 안경 실시간 모드 종료 명령: AP 는 02 01 15 02(+ 02 01 09), P2P 는 02 01 15 01
            if (plan.sendStopCommand) {
                sendApStopCommands();
                if (p2pLiveStarted && !p2pStopSent) {
                    p2pStopSent = true;
                    try {
                        ble.write(LivePreviewProtocol.stopLiveFrame());
                    } catch (Exception ignored) {
                    }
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
