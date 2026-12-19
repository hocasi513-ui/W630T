package com.kangseongsig.w630t;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 0.9.0 — 안경 실시간 화면(베타)의 HeyCyan 규약을 안드로이드에 의존하지 않는 순수 자바로 모은 것.
 *
 * <p>근거: CyanBridge(`tmp/alt-heycyan`)의 HeyCyan 실시간 미리보기 구현과 문서
 * (HEYCYAN_LIVE_PREVIEW.md · LIVE_PREVIEW_TEST_MODE.md · LivePreviewManager.kt ·
 * GlassesWifiNotify.kt · HeyCyanP2pPeerMatching.kt · GlassesNetworkAddressing.kt).
 * <ul>
 *   <li>실시간 모드(Wi-Fi Direct) 시작: BLE 0x41 {@code 02 01 14 01}, 종료: {@code 02 01 15 01}</li>
 *   <li>0.9.1 — 실시간 모드(AP 핫스팟) 시작: BLE 0x41 {@code 02 01 14 02}, 종료: {@code 02 01 15 02}.
 *       안경이 0x41 응답 {@code 02 01 14 <state> <ssidLen u16 LE> <pskLen u16 LE> <ssid> <psk>}
 *       (또는 전송 모드 {@code 02 01 04 …})로 핫스팟 이름·비밀번호를 알려 준다.</li>
 *   <li>유지 하트비트: {@code syncHeartBeat(4)} = 0x45 {@code 04 01}, 5초마다</li>
 *   <li>Wi-Fi IP 요청: BLE 0x41 {@code 02 03}</li>
 *   <li>안경 IP 알림: BLE 0x73 type {@code 0x08}, payload[1..4]가 IPv4 (프레임 7~10바이트).
 *       폰 그룹주인 주소(192.168.49.1 등)는 안경 IP로 쓰지 않는다.</li>
 *   <li>RTSP: {@code rtsp://<안경IP>:8554/ch0} 먼저, {@code rtsp://<안경IP>:554/testH264VideoStreamer} 폴백,
 *       TCP interleaved(0-1), H.264 단일 NAL · STAP-A · FU-A</li>
 * </ul>
 */
public final class LivePreviewProtocol {

    /** BLE 안경 제어(카메라·실시간 모드). */
    public static final int CMD_GLASSES_CONTROL = HeyCyanProtocol.CMD_CAMERA; // 0x41
    /** BLE 기기 알림(0x73) — payload[0] 이 알림 종류. */
    public static final int CMD_DEVICE_NOTIFY = WifiTransferProtocol.CMD_DEVICE_NOTIFY; // 0x73
    /** BLE 하트비트(0x45) — payload {모드, 01}. */
    public static final int CMD_HEARTBEAT = 0x45;

    public static final int HEARTBEAT_MODE_LIVE = 4;
    public static final long HEARTBEAT_INTERVAL_MS = 5_000L;

    public static final int NOTIFY_TYPE_GLASSES_IP = 0x08;
    public static final int NOTIFY_TYPE_WIFI_ERROR = 0x09;
    /** 0.9.2 — 0x73 type 0x0B: 안경 온도(섭씨, payload[1]). 실시간 모드 동안 3초마다 온다. */
    public static final int NOTIFY_TYPE_TEMPERATURE = 0x0B;

    public static final int RTSP_PRIMARY_PORT = 8554;
    public static final int RTSP_FALLBACK_PORT = 554;

    /** 0.9.2 — 모든 RTSP 주소가 실패했을 때 병렬로 열어 볼 TCP 포트(600ms). */
    public static final int[] PORT_PROBE_PORTS = {
            80, 443, 554, 1935, 5000, 8000, 8080, 8081, 8554, 8888, 9000};
    public static final int PORT_PROBE_TIMEOUT_MS = 600;

    /** Android Wi-Fi Direct 그룹 대표 대역. */
    public static final String WIFI_DIRECT_SUBNET_PREFIX = "192.168.49.";
    public static final String WIFI_DIRECT_GROUP_OWNER_IP = "192.168.49.1";

    /**
     * 0.9.2 — 8554 포트 경로: 공식 앱의 ch0 먼저, 그 뒤 흔한 경로.
     * 554 포트 경로: V821/live555 계열 testH264VideoStreamer 먼저.
     */
    private static final String[] PRIMARY_PATHS = {
            "ch0", "live", "stream", "h264", "testH264VideoStreamer", "video", ""};
    private static final String[] FALLBACK_PATHS = {
            "testH264VideoStreamer", "ch0", "live", "stream", "h264", "video", ""};

    private LivePreviewProtocol() {
    }

    // ---- BLE 명령 프레임 ----

    /** 실시간 모드 시작: 0x41 + {@code 02 01 14 01}. */
    public static byte[] startLiveFrame() {
        return HeyCyanProtocol.frame(CMD_GLASSES_CONTROL, new byte[] {0x02, 0x01, 0x14, 0x01});
    }

    /** 실시간 모드 종료: 0x41 + {@code 02 01 15 01}. */
    public static byte[] stopLiveFrame() {
        return HeyCyanProtocol.frame(CMD_GLASSES_CONTROL, new byte[] {0x02, 0x01, 0x15, 0x01});
    }

    /** 0.9.1 — 실시간 모드(AP 핫스팟) 시작: 0x41 + {@code 02 01 14 02}. */
    public static byte[] startLiveApFrame() {
        return HeyCyanProtocol.frame(CMD_GLASSES_CONTROL, new byte[] {0x02, 0x01, 0x14, 0x02});
    }

    /** 0.9.1 — 실시간 모드(AP 핫스팟) 종료: 0x41 + {@code 02 01 15 02}. */
    public static byte[] stopLiveApFrame() {
        return HeyCyanProtocol.frame(CMD_GLASSES_CONTROL, new byte[] {0x02, 0x01, 0x15, 0x02});
    }

    /** 0x41 제어 명령 payload 중 실시간 모드 시작/종료를 가리키는 셋째 바이트. */
    public static final int LIVE_COMMAND_TYPE = 0x14;
    public static final int LIVE_STOP_COMMAND_TYPE = 0x15;

    /**
     * 0.9.1 — 안경이 0x41 로 알려 주는 실시간 AP 핫스팟(이름·비밀번호)을 꺼낸다.
     * {@code 02 01 14 <state> <ssidLen u16 LE> <pskLen u16 LE> <ssid> <psk>} 와
     * 전송 모드 형식 {@code 02 01 04 …} 를 모두 받는다. 확인 응답({@code 02 01 14 01} 등)이나
     * 잘린 payload 면 null.
     */
    public static WifiTransferProtocol.Hotspot parseLiveHotspot(HeyCyanProtocol.Frame frame) {
        if (frame == null || frame.opcode != CMD_GLASSES_CONTROL || frame.payload == null) {
            return null;
        }
        return parseLiveHotspot(frame.payload);
    }

    /** 0x41 응답 payload 에서 실시간 AP 핫스팟 정보를 꺼낸다. 핫스팟 안내가 아니면 null. */
    public static WifiTransferProtocol.Hotspot parseLiveHotspot(byte[] payload) {
        if (payload == null || payload.length < 3) {
            return null;
        }
        if ((payload[0] & 0xFF) != 0x02 || (payload[1] & 0xFF) != 0x01) {
            return null;
        }
        int command = payload[2] & 0xFF;
        if (command != LIVE_COMMAND_TYPE && command != WifiTransferProtocol.TRANSFER_COMMAND_TYPE) {
            return null;
        }
        return WifiTransferProtocol.parseHotspotAnnouncement(payload, command);
    }

    /** 0x41 응답 payload 를 공백으로 구분한 대문자 16진수 문자열로. 비었으면 빈 문자열. */
    public static String hex(byte[] data) {
        return hex(data, Integer.MAX_VALUE);
    }

    /** 앞 [maxBytes] 바이트만 16진수로 보여 주고, 잘린 뒤에는 전체 길이를 덧붙인다. */
    public static String hex(byte[] data, int maxBytes) {
        if (data == null || data.length == 0) {
            return "";
        }
        int limit = Math.min(data.length, Math.max(0, maxBytes));
        StringBuilder sb = new StringBuilder(limit * 3 + 16);
        for (int i = 0; i < limit; i++) {
            if (i > 0) {
                sb.append(' ');
            }
            sb.append(String.format(Locale.ROOT, "%02X", data[i] & 0xFF));
        }
        if (limit < data.length) {
            sb.append(" …(").append(data.length).append("바이트)");
        }
        return sb.toString();
    }

    /** 안경 Wi-Fi IP 요청: 0x41 + {@code 02 03}. */
    public static byte[] wifiIpRequestFrame() {
        return HeyCyanProtocol.frame(CMD_GLASSES_CONTROL, new byte[] {0x02, 0x03});
    }

    /**
     * 0.9.2 — 0x73 텔레메트리(0x0B 온도 알림 등)처럼 반복되는 알림을 진단에 처음 한 번만 남기도록
     * 거르는 필터. 0x08(안경 IP)·0x09(Wi-Fi 오류)는 이 필터를 거치지 않는다.
     */
    public static final class RepeatFilter {
        private final Map<Integer, Integer> seen = new HashMap<>();
        private int logged;
        private int suppressed;

        /** 이 종류(type)를 진단에 새로 기록해야 하면 true. 같은 종류의 두 번째부터는 false. */
        public boolean firstTime(int type) {
            Integer count = seen.get(type);
            if (count == null) {
                seen.put(type, 1);
                logged++;
                return true;
            }
            seen.put(type, count + 1);
            suppressed++;
            return false;
        }

        /** 이 종류를 지금까지 몇 번 봤는지. */
        public int count(int type) {
            Integer count = seen.get(type);
            return count == null ? 0 : count;
        }

        /** 진단에 남긴 종류 수. */
        public int loggedTypes() {
            return logged;
        }

        /** 거른 횟수. */
        public int suppressedCount() {
            return suppressed;
        }
    }

    /** 실시간 화면 유지 하트비트 {@code syncHeartBeat(4)}. */
    public static byte[] heartbeatFrame() {
        return heartbeatFrame(HEARTBEAT_MODE_LIVE);
    }

    /** 벤더 SDK 의 {@code syncHeartBeat(mode)} 와 같은 0x45 {@code mode 01} 프레임. */
    public static byte[] heartbeatFrame(int mode) {
        return HeyCyanProtocol.frame(CMD_HEARTBEAT, new byte[] {(byte) (mode & 0xFF), 0x01});
    }

    // ---- 기기 알림(0x73) ----

    /** 기기 알림(0x73) 하나를 해석한 결과. */
    public static final class Notify {
        public final int type;
        public final String ip;
        public final int errorCode;
        public final int errorReason;
        public final int payloadLength;
        public final boolean ipTooShort;
        /** 0x0B 온도 알림이면 섭씨 값, 아니면 -1. */
        public final int temperature;

        Notify(int type, String ip, int errorCode, int errorReason, int payloadLength,
               boolean ipTooShort, int temperature) {
            this.type = type;
            this.ip = ip;
            this.errorCode = errorCode;
            this.errorReason = errorReason;
            this.payloadLength = payloadLength;
            this.ipTooShort = ipTooShort;
            this.temperature = temperature;
        }

        public boolean isGlassesIp() {
            return type == NOTIFY_TYPE_GLASSES_IP;
        }

        public boolean isWifiError() {
            return type == NOTIFY_TYPE_WIFI_ERROR;
        }

        public boolean isTemperature() {
            return type == NOTIFY_TYPE_TEMPERATURE;
        }
    }

    /** 0x73 알림 payload 를 해석한다. 알림이 아니면 null. */
    public static Notify parseNotify(HeyCyanProtocol.Frame frame) {
        if (frame == null || frame.opcode != CMD_DEVICE_NOTIFY || frame.payload == null
                || frame.payload.length < 1) {
            return null;
        }
        byte[] p = frame.payload;
        int type = p[0] & 0xFF;
        if (type == NOTIFY_TYPE_GLASSES_IP) {
            if (p.length < 5) {
                return new Notify(type, null, 0, -1, p.length, true, -1);
            }
            String ip = (p[1] & 0xFF) + "." + (p[2] & 0xFF) + "." + (p[3] & 0xFF) + "." + (p[4] & 0xFF);
            return new Notify(type, ip, 0, -1, p.length, false, -1);
        }
        if (type == NOTIFY_TYPE_WIFI_ERROR) {
            int code = p.length >= 2 ? (p[1] & 0xFF) : 0;
            int reason = p.length >= 3 ? (p[2] & 0xFF) : -1;
            return new Notify(type, null, code, reason, p.length, false, -1);
        }
        if (type == NOTIFY_TYPE_TEMPERATURE) {
            int celsius = p.length >= 2 ? (p[1] & 0xFF) : -1;
            return new Notify(type, null, 0, -1, p.length, false, celsius);
        }
        return new Notify(type, null, 0, -1, p.length, false, -1);
    }

    /** 안경 Wi-Fi 오류 이유(0x09 의 payload[2]) 설명. 모르면 null. */
    public static String wifiErrorReasonText(int reason) {
        switch (reason) {
            case 1:
                return "안경이 전송 세션을 닫음";
            case 2:
                return "안경이 32초 무응답으로 종료함";
            case 3:
                return "폰이 붙었다가 끊김";
            default:
                return null;
        }
    }

    // ---- Wi-Fi Direct 피어 이름 맞추기 ----

    /** 공식 Wi-Fi Direct 이름 {@code <base>_<BLE MAC(콜론 없음)>}. */
    public static String officialWifiDirectName(String deviceName, String deviceAddress) {
        String name = deviceName == null ? "" : deviceName.trim();
        String address = deviceAddress == null ? "" : deviceAddress.replace(":", "").trim().toUpperCase(Locale.ROOT);
        if (name.isEmpty() || address.isEmpty()) {
            return null;
        }
        String baseName;
        if (name.indexOf('_') >= 0) {
            String[] parts = name.split("_");
            String pick = parts.length > 2 ? parts[parts.length - 1] : parts[0];
            baseName = pick.length() > 20 ? pick.substring(0, 20) : pick;
        } else {
            baseName = name;
        }
        return baseName + "_" + address;
    }

    /**
     * 발굴된 Wi-Fi Direct 피어가 등록한 안경인지. 공식 이름(전체 BLE MAC 포함), 등록한 BLE 이름,
     * BLE 주소, 이름 끝 {@code _<MAC 끝 4자리>} 를 모두 본다.
     */
    public static boolean matchesPairedPeer(String peerName, String peerAddress,
                                             String pairedName, String pairedAddress) {
        String peer = peerName == null ? "" : peerName.trim();
        String address = pairedAddress == null ? "" : pairedAddress.replace(":", "").trim().toUpperCase(Locale.ROOT);
        String expected = officialWifiDirectName(pairedName, pairedAddress);
        if (!peer.isEmpty() && expected != null && peer.equalsIgnoreCase(expected)) {
            return true;
        }
        if (!peer.isEmpty() && address.length() >= 8 && peer.toUpperCase(Locale.ROOT).endsWith(address)) {
            return true;
        }
        if (!peer.isEmpty() && pairedName != null && peer.equalsIgnoreCase(pairedName.trim())) {
            return true;
        }
        if (peerAddress != null && pairedAddress != null && peerAddress.equalsIgnoreCase(pairedAddress.trim())) {
            return true;
        }
        String shortSuffix = pairedAddress == null ? "" : pairedAddress.replace(":", "").trim();
        if (shortSuffix.length() >= 4) {
            shortSuffix = shortSuffix.substring(shortSuffix.length() - 4);
        }
        return shortSuffix.length() == 4 && !peer.isEmpty()
                && peer.toUpperCase(Locale.ROOT).endsWith("_" + shortSuffix);
    }

    // ---- Wi-Fi Direct 주소·경로 ----

    /** {@code a.b.c.} 형태의 /24 접두사. IPv4 가 아니면 null. */
    public static String prefix24(String ip) {
        if (ip == null) {
            return null;
        }
        String[] parts = ip.trim().split("\\.");
        if (parts.length != 4) {
            return null;
        }
        for (String part : parts) {
            if (part.isEmpty() || part.length() > 3) {
                return null;
            }
            for (int i = 0; i < part.length(); i++) {
                if (!Character.isDigit(part.charAt(i))) {
                    return null;
                }
            }
            int value;
            try {
                value = Integer.parseInt(part);
            } catch (NumberFormatException e) {
                return null;
            }
            if (value < 0 || value > 255) {
                return null;
            }
        }
        return parts[0] + "." + parts[1] + "." + parts[2] + ".";
    }

    public static List<String> subnetHints(String... ips) {
        List<String> out = new ArrayList<>();
        if (ips == null) {
            return out;
        }
        for (String ip : ips) {
            String prefix = prefix24(ip);
            if (prefix != null && !out.contains(prefix)) {
                out.add(prefix);
            }
        }
        return out;
    }

    public static boolean isP2pInterfaceName(String name) {
        if (name == null) {
            return false;
        }
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.contains("p2p") || lower.contains("wfd");
    }

    /**
     * Wi-Fi Direct 그룹 네트워크인지: 인터페이스 이름이 p2p/wfd 이거나, 주소가 192.168.49.x 이거나,
     * 안경이 알려 준 주소와 같은 /24 대역이면 참. 평범한 Wi-Fi 는 거르기 위해 쓴다.
     */
    public static boolean isVerifiedP2pNetwork(String interfaceName, List<String> addresses,
                                               List<String> subnetPrefixes) {
        if (isP2pInterfaceName(interfaceName)) {
            return true;
        }
        if (addresses != null) {
            for (String address : addresses) {
                if (address == null) {
                    continue;
                }
                if (address.startsWith(WIFI_DIRECT_SUBNET_PREFIX)) {
                    return true;
                }
                if (subnetPrefixes != null) {
                    for (String prefix : subnetPrefixes) {
                        if (prefix != null && address.startsWith(prefix)) {
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    /** 폰이 그룹주인일 때 192.168.49.1 은 폰 자신이라 안경 IP 로 쓰면 안 된다. */
    public static boolean isPhoneGroupOwnerAddress(String ip, boolean phoneIsGroupOwner) {
        return phoneIsGroupOwner && WIFI_DIRECT_GROUP_OWNER_IP.equals(ip);
    }

    // ---- Wi-Fi Direct 연결 상태 ----

    /**
     * 연결 요청을 한 번만 보내고, 시작 직후의 "끊김" 브로드캐스트가 접수된 연결 요청을
     * 지우지 않게 하는 상태 기계.
     */
    public static final class ConnectionState {
        private volatile boolean connectRequested;
        private volatile boolean groupFormed;

        public boolean beginConnect() {
            if (connectRequested || groupFormed) {
                return false;
            }
            connectRequested = true;
            return true;
        }

        public void onGroupFormed(boolean formed) {
            groupFormed = formed;
        }

        /** 끊김 처리. 실제로 그룹이 있었으면 true(다시 연결 시도 가능), 아니면 false. */
        public boolean onDisconnected() {
            boolean lostGroup = groupFormed;
            groupFormed = false;
            if (lostGroup) {
                connectRequested = false;
            }
            return lostGroup;
        }

        public void reset() {
            connectRequested = false;
            groupFormed = false;
        }

        public boolean isConnectRequested() {
            return connectRequested;
        }

        public boolean isGroupFormed() {
            return groupFormed;
        }
    }

    // ---- 세션 상태와 정리 계획 ----

    /**
     * 실시간 화면 세션이 지금까지 무엇을 시작했는지 기록해 두고, 종료·실패 시 반드시 해야 할
     * 정리(네트워크 바인딩 원복 · 02 01 15 02/02 01 15 01 전송 · P2P 그룹 제거 · BLE 알림 해제)를
     * 한 번만 내주는 상태 기록.
     */
    public static final class SessionState {

        /** 정리할 때 해야 할 일. */
        public static final class CleanupPlan {
            public final boolean restoreNetworkBinding;
            public final boolean sendStopCommand;
            public final boolean removeP2pGroup;
            public final boolean clearNotifyListener;

            CleanupPlan(boolean restoreNetworkBinding, boolean sendStopCommand,
                        boolean removeP2pGroup, boolean clearNotifyListener) {
                this.restoreNetworkBinding = restoreNetworkBinding;
                this.sendStopCommand = sendStopCommand;
                this.removeP2pGroup = removeP2pGroup;
                this.clearNotifyListener = clearNotifyListener;
            }

            public boolean any() {
                return restoreNetworkBinding || sendStopCommand || removeP2pGroup || clearNotifyListener;
            }
        }

        private volatile boolean startCommandSent;
        private volatile boolean p2pStarted;
        private volatile boolean p2pGroupFormed;
        private volatile boolean notifyRegistered;
        private volatile boolean processBound;
        private volatile boolean cleaned;

        public void onStartCommandSent() {
            startCommandSent = true;
        }

        public void onStopCommandSent() {
            startCommandSent = false;
        }

        public void onP2pStarted() {
            p2pStarted = true;
        }

        public void onP2pGroupFormed() {
            p2pGroupFormed = true;
        }

        public void onP2pGroupRemoved() {
            p2pGroupFormed = false;
            p2pStarted = false;
        }

        public void onNotifyListenerRegistered() {
            notifyRegistered = true;
        }

        public void onNotifyListenerCleared() {
            notifyRegistered = false;
        }

        public void onProcessBound() {
            processBound = true;
        }

        public void onProcessUnbound() {
            processBound = false;
        }

        public boolean isCleaned() {
            return cleaned;
        }

        public boolean isStartCommandSent() {
            return startCommandSent;
        }

        public boolean isProcessBound() {
            return processBound;
        }

        /** 첫 호출에만 해야 할 일을 돌려주고, 그 뒤로는 모두 false. */
        public CleanupPlan beginCleanup() {
            if (cleaned) {
                return new CleanupPlan(false, false, false, false);
            }
            cleaned = true;
            return new CleanupPlan(processBound, startCommandSent,
                    p2pGroupFormed || p2pStarted, notifyRegistered);
        }
    }

    // ---- RTSP 주소·SDP ----

    /** 시도할 RTSP 주소 목록: 8554/ch0 먼저, 554/testH264VideoStreamer 를 포함한 폴백. */
    public static List<String> candidateUrls(String glassesIp) {
        List<String> out = new ArrayList<>();
        out.addAll(candidateUrlsOnPort(glassesIp, RTSP_PRIMARY_PORT));
        out.addAll(candidateUrlsOnPort(glassesIp, RTSP_FALLBACK_PORT));
        return out;
    }

    /**
     * 0.9.2 — 지정한 포트에서 시도할 RTSP 주소 목록. 554 는 live555 계열
     * {@code testH264VideoStreamer} 를 먼저, 그 밖의 포트는 공식 앱의 {@code ch0} 를 먼저 둔다.
     */
    public static List<String> candidateUrlsOnPort(String glassesIp, int port) {
        String[] paths = port == RTSP_FALLBACK_PORT ? FALLBACK_PATHS : PRIMARY_PATHS;
        List<String> out = new ArrayList<>();
        for (String path : paths) {
            out.add(rtspUrl(glassesIp, port, path));
        }
        return out;
    }

    /**
     * 0.9.2 — 핫스팟 대역(prefix24) 밖의 추측 주소를 뗀 후보 목록.
     * 예: 핫스팟이 192.168.31.x 이면 [192.168.31.1, 192.168.43.1, 192.168.4.1] 에서 192.168.31.1 만 남긴다.
     * 대역을 알 수 없거나 같은 대역 후보가 없으면 들어온 후보를 그대로 둔다.
     */
    public static List<String> sameSubnetCandidates(List<String> candidates, String gatewayOrLocalIp) {
        List<String> out = new ArrayList<>();
        if (candidates == null) {
            return out;
        }
        String prefix = prefix24(gatewayOrLocalIp);
        if (prefix != null) {
            for (String ip : candidates) {
                if (ip != null && ip.startsWith(prefix) && !out.contains(ip)) {
                    out.add(ip);
                }
            }
        }
        if (out.isEmpty()) {
            for (String ip : candidates) {
                if (ip != null && !out.contains(ip)) {
                    out.add(ip);
                }
            }
        }
        return out;
    }

    /**
     * 0.9.2 — AP 모드가 안경 핫스팟에 붙고 안경 IP 까지 확인했으면 Wi-Fi Direct(02 01 14 01)로
     * 25초를 더 기다리지 않는다. 핫스팟 연결 자체가 안 됐을 때(또는 AP 모드를 못 쓸 때)만 폴백한다.
     */
    public static boolean shouldFallbackToP2p(boolean apJoinedHotspot) {
        return !apJoinedHotspot;
    }

    /**
     * 0.9.5 — RTSP 스트림이 일시적 소켓 오류({@code Software caused connection abort},
     * {@code Connection reset}, {@code ECONNRESET}, {@code Broken pipe}, {@code 연결이 닫혔습니다},
     * {@code 안경 RTSP 스트림이 끊어졌습니다})로 끊겼는지. 이 경우에만 같은 주소로 자동 재연결한다.
     */
    public static boolean isTransientRtspDrop(String reason) {
        if (reason == null) {
            return false;
        }
        String lower = reason.toLowerCase(Locale.ROOT);
        if (lower.trim().isEmpty()) {
            return false;
        }
        return lower.contains("software caused connection abort")
                || lower.contains("connection abort")
                || lower.contains("connection reset")
                || lower.contains("econnreset")
                || lower.contains("broken pipe")
                || lower.contains("epipe")
                || lower.contains("연결이 닫혔")
                || lower.contains("스트림이 끊어졌");
    }

    /** rtsp://host:port/path 에서 host. 없으면 null. */
    public static String hostOf(String url) {
        if (url == null) {
            return null;
        }
        int scheme = url.indexOf("://");
        String rest = scheme >= 0 ? url.substring(scheme + 3) : url;
        int slash = rest.indexOf('/');
        String hostPort = slash >= 0 ? rest.substring(0, slash) : rest;
        if (hostPort.isEmpty()) {
            return null;
        }
        int colon = hostPort.lastIndexOf(':');
        String host = colon >= 0 ? hostPort.substring(0, colon) : hostPort;
        return host.isEmpty() ? null : host;
    }

    /**
     * 0.9.5 — RTSP 가 일시적 오류로 끊겼을 때 같은 주소로 자동 재연결할지 관리한다.
     * 최대 3회, 시도 사이 500ms 간격. 안경 데이터 경로(AP 핫스팟/Wi-Fi Direct)가 살아 있을 때만 재시도한다.
     */
    public static final class ReconnectPolicy {
        public static final int MAX_ATTEMPTS = 3;
        public static final long BACKOFF_MS = 500L;
        private int attempts;
        private boolean retryable;

        /** 스트림이 끊겼을 때 그 이유가 재연결할 만한 일시적 오류인지 기억한다. */
        public boolean onDrop(String reason, boolean networkUp) {
            attempts = 0;
            retryable = networkUp && isTransientRtspDrop(reason);
            return retryable;
        }

        /** 다음 재연결을 시도해도 되는지(한도 3회 이내 + 데이터 경로 유지). */
        public boolean shouldRetry(boolean networkUp) {
            return retryable && networkUp && attempts < MAX_ATTEMPTS;
        }

        /** 재연결 한 번을 시작한다. 한도를 다 썼으면 false. */
        public boolean beginAttempt() {
            if (attempts >= MAX_ATTEMPTS) {
                return false;
            }
            attempts++;
            return true;
        }

        public int attempts() {
            return attempts;
        }

        /** 재연결에 성공했다 — 다음 끊김에 다시 3회를 쓸 수 있게 초기화한다. */
        public void onConnected() {
            attempts = 0;
            retryable = false;
        }

        public boolean isRetryable() {
            return retryable;
        }
    }

    /** 소켓을 열어 주는 함수(0.9.2 포트 검사용 — 안드로이드 네트워크 바인딩을 갈아 끼운다). */
    public interface PortConnector {
        Socket connect(String host, int port, int timeoutMs) throws IOException;
    }

    /** 안드로이드에 바로 붙지 않는 기본 커넥터(기본 네트워크로 접속). */
    public static final PortConnector PLAIN_CONNECTOR = new PortConnector() {
        @Override
        public Socket connect(String host, int port, int timeoutMs) throws IOException {
            Socket socket = new Socket();
            try {
                socket.connect(new InetSocketAddress(host, port), timeoutMs);
                return socket;
            } catch (IOException e) {
                try {
                    socket.close();
                } catch (IOException ignored) {
                }
                throw e;
            }
        }
    };

    /**
     * 0.9.2 — 여러 TCP 포트를 병렬로 열어 보고 열린 포트만 [ports] 순서대로 돌려준다.
     * 실패·시간 초과는 무시한다.
     */
    public static List<Integer> probeOpenPorts(final String host, int[] ports, final int timeoutMs,
                                               final PortConnector connector) {
        final List<Integer> open = new ArrayList<>();
        if (host == null || host.isEmpty() || ports == null || ports.length == 0) {
            return open;
        }
        final PortConnector use = connector != null ? connector : PLAIN_CONNECTOR;
        final CountDownLatch latch = new CountDownLatch(ports.length);
        final boolean[] isOpen = new boolean[ports.length];
        for (int i = 0; i < ports.length; i++) {
            final int index = i;
            final int port = ports[i];
            Thread thread = new Thread(new Runnable() {
                @Override
                public void run() {
                    Socket socket = null;
                    try {
                        socket = use.connect(host, port, timeoutMs);
                        isOpen[index] = socket != null;
                    } catch (Exception ignored) {
                    } finally {
                        if (socket != null) {
                            try {
                                socket.close();
                            } catch (IOException ignored) {
                            }
                        }
                        latch.countDown();
                    }
                }
            }, "port-probe-" + port);
            thread.setDaemon(true);
            thread.start();
        }
        try {
            latch.await(timeoutMs + 1_500L, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        for (int i = 0; i < ports.length; i++) {
            if (isOpen[i]) {
                open.add(ports[i]);
            }
        }
        return open;
    }

    /**
     * 0.9.2 — 소켓·RTSP 오류를 화면에 짧게 보여 줄 말로 바꾼다. 종류를 알아보기 쉬운 코드
     * (ETIMEDOUT·ECONNREFUSED·ENETUNREACH…)와 원문 메시지를 함께 남긴다.
     */
    public static String describeError(Throwable error) {
        if (error == null) {
            return "알 수 없는 오류";
        }
        String message = error.getMessage() == null ? "" : error.getMessage().trim();
        String upper = message.toUpperCase(Locale.ROOT);
        String label = null;
        if (upper.contains("ECONNREFUSED") || upper.contains("CONNECTION REFUSED")) {
            label = "연결 거부 (ECONNREFUSED)";
        } else if (error instanceof SocketTimeoutException || upper.contains("ETIMEDOUT")
                || upper.contains("TIMED OUT") || upper.contains("TIMEOUT")) {
            label = "시간 초과 (ETIMEDOUT)";
        } else if (upper.contains("ENETUNREACH") || upper.contains("NETWORK IS UNREACHABLE")
                || upper.contains("NO ROUTE TO HOST")) {
            label = "경로 없음 (ENETUNREACH)";
        } else if (upper.contains("EHOSTUNREACH") || upper.contains("HOST IS UNREACHABLE")) {
            label = "호스트 도달 불가 (EHOSTUNREACH)";
        } else if (upper.contains("EPERM") || upper.contains("EACCES")
                || upper.contains("PERMISSION DENIED")) {
            label = "권한 거부 (EACCES)";
        } else if (upper.contains("ECONNRESET") || upper.contains("CONNECTION RESET")) {
            label = "연결 끊김 (ECONNRESET)";
        }
        if (label == null) {
            return message.isEmpty() ? error.getClass().getSimpleName() : message;
        }
        return message.isEmpty() ? label : label + " — " + message;
    }

    public static String rtspUrl(String ip, int port, String path) {
        return "rtsp://" + ip + ":" + port + "/" + (path == null ? "" : path);
    }

    /** rtsp://host:port/path 에서 포트. 없으면 -1. */
    public static int portOf(String url) {
        if (url == null) {
            return -1;
        }
        int scheme = url.indexOf("://");
        String rest = scheme >= 0 ? url.substring(scheme + 3) : url;
        int slash = rest.indexOf('/');
        String hostPort = slash >= 0 ? rest.substring(0, slash) : rest;
        int colon = hostPort.lastIndexOf(':');
        if (colon < 0) {
            return -1;
        }
        try {
            return Integer.parseInt(hostPort.substring(colon + 1));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** SDP 에서 꺼낸 영상 트랙 정보. */
    public static final class Sdp {
        public final String aggregateUrl;
        public final String videoControlUrl;
        public final byte[] sps;
        public final byte[] pps;
        public final int trackCount;

        Sdp(String aggregateUrl, String videoControlUrl, byte[] sps, byte[] pps, int trackCount) {
            this.aggregateUrl = aggregateUrl;
            this.videoControlUrl = videoControlUrl;
            this.sps = sps;
            this.pps = pps;
            this.trackCount = trackCount;
        }
    }

    /**
     * DESCRIBE 응답 SDP 본문에서 영상 트랙의 SETUP 주소와 H.264 파라미터(SPS·PPS)를 꺼낸다.
     * 영상 트랙이 없거나 SDP 가 비면 IllegalArgumentException.
     *
     * <p>0.9.2 — live555/Allwinner 서버는 Content-Base 없이 {@code a=control:track1} 처럼 트랙 이름만
     * 보낸다. 이를 {@code URI.resolve} 로 풀면 {@code rtsp://host:8554/ch0} 의 마지막 경로가 떨어져
     * {@code rtsp://host:8554/track1} 이 되므로, RTSP 규약대로 기준 주소 뒤에 붙인다
     * ({@code rtsp://host:8554/ch0/track1}). 트랙에 control 줄이 없으면 세션(공통) 주소를 그대로 쓴다.
     */
    public static Sdp parseSdp(byte[] body, String requestedUrl, String contentBase) {
        if (body == null || body.length == 0) {
            throw new IllegalArgumentException("SDP가 비어 있습니다");
        }
        String base = contentBase != null && !contentBase.trim().isEmpty()
                ? contentBase.trim().replace("\"", "") : requestedUrl;
        String text = new String(body, StandardCharsets.US_ASCII);
        String aggregate = base;
        String sessionControl = null;
        String videoControl = null;
        String sprop = null;
        int trackCount = 0;
        boolean inVideo = false;
        boolean sawVideo = false;
        for (String raw : text.split("\r?\n")) {
            String line = raw.trim();
            if (line.isEmpty()) {
                continue;
            }
            if (line.startsWith("m=")) {
                trackCount++;
                String media = line.substring(2).trim();
                int space = media.indexOf(' ');
                if (space >= 0) {
                    media = media.substring(0, space);
                }
                inVideo = "video".equalsIgnoreCase(media);
                if (inVideo) {
                    sawVideo = true;
                }
                continue;
            }
            if (!line.startsWith("a=")) {
                continue;
            }
            if (line.startsWith("a=control:")) {
                String control = line.substring("a=control:".length()).trim();
                if (trackCount == 0) {
                    sessionControl = control;
                } else if (inVideo && videoControl == null) {
                    videoControl = control;
                }
            } else if (inVideo && line.startsWith("a=fmtp:")) {
                int idx = line.indexOf("sprop-parameter-sets=");
                if (idx >= 0) {
                    String value = line.substring(idx + "sprop-parameter-sets=".length());
                    int semi = value.indexOf(';');
                    if (semi >= 0) {
                        value = value.substring(0, semi);
                    }
                    sprop = value.trim();
                }
            }
        }
        if (trackCount == 0 || !sawVideo) {
            throw new IllegalArgumentException("SDP에 video 트랙이 없습니다");
        }
        if (sessionControl != null && !"*".equals(sessionControl)) {
            aggregate = resolveControl(base, sessionControl);
        }
        byte[] sps = null;
        byte[] pps = null;
        if (sprop != null && !sprop.isEmpty()) {
            String[] parts = sprop.split(",");
            try {
                if (parts.length >= 1 && !parts[0].trim().isEmpty()) {
                    sps = Base64.getDecoder().decode(parts[0].trim());
                }
                if (parts.length >= 2 && !parts[1].trim().isEmpty()) {
                    pps = Base64.getDecoder().decode(parts[1].trim());
                }
            } catch (IllegalArgumentException e) {
                sps = null;
                pps = null;
            }
        }
        String videoUrl = videoControl == null ? aggregate : resolveControl(base, videoControl);
        return new Sdp(aggregate, videoUrl, sps, pps, trackCount);
    }

    /** 상대 control 경로를 RTSP 규약대로 기준 주소 뒤에 붙인다(기준 주소 끝의 슬래시는 하나로). */
    private static String resolveControl(String base, String control) {
        String b = base == null ? "" : base.trim();
        String c = control == null ? "" : control.trim();
        if (c.startsWith("rtsp://") || c.startsWith("rtsps://")) {
            return c;
        }
        if (c.isEmpty() || "*".equals(c)) {
            return b;
        }
        String cleanBase = b.split("\\?", 2)[0];
        while (cleanBase.endsWith("/")) {
            cleanBase = cleanBase.substring(0, cleanBase.length() - 1);
        }
        String cleanControl = c;
        while (cleanControl.startsWith("/")) {
            cleanControl = cleanControl.substring(1);
        }
        return cleanBase + "/" + cleanControl;
    }

    /** "RTSP/1.0 200 OK" → 200. RTSP 응답이 아니면 -1. */
    public static int statusCode(String statusLine) {
        if (statusLine == null) {
            return -1;
        }
        String[] parts = statusLine.trim().split("\\s+");
        if (parts.length < 2 || !parts[0].startsWith("RTSP/")) {
            return -1;
        }
        try {
            return Integer.parseInt(parts[1]);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** RTSP 헤더 블록에서 이름(대소문자 무시)에 맞는 값. */
    public static String headerValue(String headerBlock, String name) {
        if (headerBlock == null || name == null) {
            return null;
        }
        for (String line : headerBlock.split("\r?\n")) {
            int colon = line.indexOf(':');
            if (colon > 0 && line.substring(0, colon).trim().equalsIgnoreCase(name)) {
                return line.substring(colon + 1).trim();
            }
        }
        return null;
    }

    // ---- RTP H.264 depacketizer ----

    /**
     * RTP over TCP(interleaved) 로 오는 H.264 패킷을 Annex-B 액세스 유닛으로 이어 붙인다.
     * 단일 NAL(1~23), STAP-A(24), FU-A(28)를 지원하고, 마커 비트나 RTP 타임스탬프가 바뀔 때
     * 유닛을 완성한다. 키프레임(IDR)에 SPS·PPS 가 빠져 있으면 저장해 둔 것으로 앞에 붙인다.
     */
    public static final class H264Depacketizer {
        private final ByteArrayOutputStream fu = new ByteArrayOutputStream(4096);
        private ByteArrayOutputStream au = new ByteArrayOutputStream(64 * 1024);
        private boolean fuActive;
        private long timestamp = -1L;
        private boolean keyframe;
        private boolean auHasSps;
        private boolean auHasPps;
        private byte[] sps;
        private byte[] pps;
        private int packets;
        private int accessUnits;

        public H264Depacketizer() {
        }

        public H264Depacketizer(byte[] sps, byte[] pps) {
            setParameterSets(sps, pps);
        }

        public void setParameterSets(byte[] sps, byte[] pps) {
            if (sps != null && sps.length > 0) {
                this.sps = Arrays.copyOf(sps, sps.length);
            }
            if (pps != null && pps.length > 0) {
                this.pps = Arrays.copyOf(pps, pps.length);
            }
        }

        public byte[] sps() {
            return sps == null ? null : Arrays.copyOf(sps, sps.length);
        }

        public byte[] pps() {
            return pps == null ? null : Arrays.copyOf(pps, pps.length);
        }

        public int packetCount() {
            return packets;
        }

        public int accessUnitCount() {
            return accessUnits;
        }

        /** RTP 패킷 하나를 넣고, 이 패킷까지로 완성된 액세스 유닛(Annex-B)들을 돌려준다. */
        public List<byte[]> onPacket(byte[] packet, int length) {
            List<byte[]> done = new ArrayList<>(1);
            if (packet == null || length < 12 || length > packet.length) {
                return done;
            }
            if (((packet[0] >> 6) & 0x03) != 2) {
                return done;
            }
            packets++;
            boolean marker = (packet[1] & 0x80) != 0;
            long ts = ((long) (packet[4] & 0xFF) << 24) | ((packet[5] & 0xFF) << 16)
                    | ((packet[6] & 0xFF) << 8) | (packet[7] & 0xFF);
            int offset = 12 + 4 * (packet[0] & 0x0F);
            if ((packet[0] & 0x10) != 0) {
                if (offset + 4 > length) {
                    return done;
                }
                int words = ((packet[offset + 2] & 0xFF) << 8) | (packet[offset + 3] & 0xFF);
                offset += 4 + words * 4;
            }
            if (offset >= length) {
                return done;
            }
            if (timestamp != -1L && ts != timestamp && au.size() > 0) {
                byte[] completed = finishAccessUnit();
                if (completed != null) {
                    done.add(completed);
                }
            }
            timestamp = ts;
            int size = length - offset;
            int type = packet[offset] & 0x1F;
            if (type >= 1 && type <= 23) {
                appendNal(packet, offset, size);
            } else if (type == 24) {
                int idx = offset + 1;
                while (idx + 2 <= length) {
                    int nalSize = ((packet[idx] & 0xFF) << 8) | (packet[idx + 1] & 0xFF);
                    idx += 2;
                    if (nalSize <= 0 || idx + nalSize > length) {
                        break;
                    }
                    appendNal(packet, idx, nalSize);
                    idx += nalSize;
                }
            } else if (type == 28) {
                if (size >= 3) {
                    int fuHeader = packet[offset + 1] & 0xFF;
                    boolean start = (fuHeader & 0x80) != 0;
                    boolean end = (fuHeader & 0x40) != 0;
                    int nalHeader = (packet[offset] & 0xE0) | (fuHeader & 0x1F);
                    if (start) {
                        fu.reset();
                        fu.write(nalHeader);
                        fuActive = true;
                    }
                    if (fuActive) {
                        fu.write(packet, offset + 2, size - 2);
                        if (end) {
                            byte[] nal = fu.toByteArray();
                            fu.reset();
                            fuActive = false;
                            appendNal(nal, 0, nal.length);
                        }
                    }
                }
            }
            if (marker && au.size() > 0) {
                byte[] completed = finishAccessUnit();
                if (completed != null) {
                    done.add(completed);
                }
            }
            return done;
        }

        /** 남아 있는 액세스 유닛을 마저 완성한다(스트림 종료·중지 때). */
        public List<byte[]> flush() {
            List<byte[]> done = new ArrayList<>(1);
            byte[] completed = finishAccessUnit();
            if (completed != null) {
                done.add(completed);
            }
            fu.reset();
            fuActive = false;
            timestamp = -1L;
            return done;
        }

        private void appendNal(byte[] data, int offset, int length) {
            if (length <= 0 || offset < 0 || offset + length > data.length) {
                return;
            }
            int type = data[offset] & 0x1F;
            if (type == 7) {
                sps = Arrays.copyOfRange(data, offset, offset + length);
                auHasSps = true;
            } else if (type == 8) {
                pps = Arrays.copyOfRange(data, offset, offset + length);
                auHasPps = true;
            } else if (type == 5) {
                keyframe = true;
            }
            writeStartCode(au);
            au.write(data, offset, length);
        }

        private byte[] finishAccessUnit() {
            if (au.size() == 0) {
                return null;
            }
            ByteArrayOutputStream body = au;
            au = new ByteArrayOutputStream(64 * 1024);
            boolean needSps = keyframe && !auHasSps && sps != null;
            boolean needPps = keyframe && !auHasPps && pps != null;
            byte[] result;
            if (needSps || needPps) {
                ByteArrayOutputStream out = new ByteArrayOutputStream(body.size() + 64);
                if (needSps) {
                    writeStartCode(out);
                    out.write(sps, 0, sps.length);
                }
                if (needPps) {
                    writeStartCode(out);
                    out.write(pps, 0, pps.length);
                }
                out.write(body.toByteArray(), 0, body.size());
                result = out.toByteArray();
            } else {
                result = body.toByteArray();
            }
            keyframe = false;
            auHasSps = false;
            auHasPps = false;
            accessUnits++;
            return result;
        }

        private static void writeStartCode(ByteArrayOutputStream out) {
            out.write(0);
            out.write(0);
            out.write(0);
            out.write(1);
        }
    }

    /** Annex-B 액세스 유닛에 IDR 조각(NAL type 5)이 있는지. */
    public static boolean isKeyframe(byte[] annexB) {
        if (annexB == null) {
            return false;
        }
        for (int i = 0; i + 4 < annexB.length; i++) {
            if (annexB[i] == 0 && annexB[i + 1] == 0 && annexB[i + 2] == 0 && annexB[i + 3] == 1) {
                if ((annexB[i + 4] & 0x1F) == 5) {
                    return true;
                }
                i += 3;
            }
        }
        return false;
    }
}
