package com.kangseongsig.w630t;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 0.8.0 — 안경의 Wi-Fi 사진 전송(Transfer Mode) 규약을 안드로이드에 의존하지 않는 순수 자바로 옮긴 것.
 *
 * <p>HeyCyan 계열 안경(W630T 등)과 AQC 펌웨어 안경이 함께 쓰는 "핫스팟 가져오기" 순서는 이렇다.
 * <ol>
 *   <li>BLE 안경 제어(0x41)로 {@code 02 01 04 02} (전송 모드 · 핫스팟) 를 보낸다.
 *       {@code 02 01 04 01} 은 Wi-Fi Direct, {@code 02 01 09} 는 전송 모드 끝내기.</li>
 *   <li>안경이 잠시 뒤 0x41 응답으로 핫스팟 이름·비밀번호를 알려 준다:
 *       {@code 02 01 04 <state> <ssidLen u16 LE> <pskLen u16 LE> <ssid> <psk>}.</li>
 *   <li>폰이 그 핫스팟에 붙으면 안경이 기기 알림(0x73) type 8 로 자기 IPv4 주소를 알려 준다
 *       (또는 핫스팟 게이트웨이 주소가 안경이다).</li>
 *   <li>HeyCyan: {@code GET http://<ip>/files/media.config} → 한 줄에 파일 이름 하나.
 *       AQC: {@code GET http://<ip>/storage/sd0/C/DCIM/1/vf_list.txt} → JSON
 *       {@code {"file_list":[{"f":"<path>"}]}}, 파일은 {@code http://<ip>/<path>}.</li>
 * </ol>
 *
 * <p>프레임의 payload 는 6바이트 헤더(BC | opcode | 길이2 | CRC2) 뒤부터 시작한다.
 * 기기 알림(0x73)은 payload[0] 이 알림 종류, type 8 이면 payload[1..4] 가 IPv4 네 바이트다.
 */
public final class WifiTransferProtocol {

    /** BLE 안경 제어(0x41) — 카메라·전송 모드 명령. */
    public static final int CMD_GLASSES_CONTROL = HeyCyanProtocol.CMD_CAMERA;

    /** BLE 기기 알림(0x73) — Wi-Fi 주소·오류 등을 알려 준다. */
    public static final int CMD_DEVICE_NOTIFY = 0x73;

    public static final int NOTIFY_TYPE_GLASSES_IP = 0x08;
    public static final int NOTIFY_TYPE_WIFI_ERROR = 0x09;

    /** 벤더 앱이 모든 기기에 똑같이 쓰는 핫스팟 비밀번호. */
    public static final String DEFAULT_HOTSPOT_PASSWORD = "123456789";

    private static final int MAX_SSID_LENGTH = 32;
    private static final int MIN_PSK_LENGTH = 8;
    private static final int MAX_PSK_LENGTH = 63;
    private static final int MAX_SSID_NAME_LENGTH = 20;

    /** 핫스팟 게이트웨이로 흔히 쓰는 주소(벤더 데모도 같은 순서로 찾는다). */
    private static final String[] COMMON_GATEWAYS = {"192.168.31.1", "192.168.43.1", "192.168.4.1"};

    private WifiTransferProtocol() {
    }

    // ---- 명령 프레임 ----

    /** 전송 모드(핫스팟) 켜기: 0x41 + {@code 02 01 04 02}. 4번째 바이트가 있어야 안경이 응답한다. */
    public static byte[] transferModeFrame() {
        return HeyCyanProtocol.frame(CMD_GLASSES_CONTROL, new byte[] {0x02, 0x01, 0x04, 0x02});
    }

    /** C11M10A 처럼 기본이 5GHz 인 펌웨어에 2.4GHz(채널 9)를 요청한다(5번째 바이트 02). */
    public static byte[] transferMode24GhzFrame() {
        return HeyCyanProtocol.frame(CMD_GLASSES_CONTROL, new byte[] {0x02, 0x01, 0x04, 0x02, 0x02});
    }

    /** 전송 모드 끝내기: 0x41 + {@code 02 01 09}. */
    public static byte[] exitTransferModeFrame() {
        return HeyCyanProtocol.frame(CMD_GLASSES_CONTROL, new byte[] {0x02, 0x01, 0x09});
    }

    // ---- 0.8.2: 안경 내부 메모리(사진·영상) 삭제(비우기) ----

    /**
     * 0x41 제어 명령의 종류 바이트(payload[1]). 0x05 = DeleteMedia.
     *
     * <p>근거: 벤더 iOS SDK(QCSDK) 정적 라이브러리 {@code QGSetGlassesModelCmd.o} 바이트코드.
     * {@code -[QGSetGlassesModelCmd deleleteAllMediasSuccess:fail:]} 와 {@code deleleteMedia:success:fail:} 은
     * {@code _cmdType = 5}(DWARF enum {@code QGOperatorDeviceCmdTypeDeleteMedia})를 넣고,
     * {@code sendCmdOnStage:} 에서 {@code stringWithFormat:} 형식 문자열 {@code "02%02lX01"} / {@code "02%02lX02"} 에
     * cmdType 5 를 채워 각각 {@code 02 05 01}(전체 삭제) · {@code 02 05 02}(파일 이름 지정 삭제)을 만든다.
     * 같은 형식의 0x41 payload 계열은 전송 모드 {@code 02 01 04 02} 와 같다.
     *
     * <p>파일 이름 지정 삭제(02 05 02)는 이름 바이트를 어디에 붙이는지가 바이트코드에서 확인되지 않아 넣지 않는다.
     */
    public static final int CMD_TYPE_DELETE_MEDIA = 0x05;

    /** DeleteMedia 의 세 번째 바이트: 0x01 = 안경 안의 사진·영상 전체 삭제(비우기). */
    public static final int DELETE_MODE_ALL = 0x01;

    /** 안경 내부 메모리 전체 삭제(비우기): 0x41 + {@code 02 05 01}. */
    public static byte[] deleteAllMediaFrame() {
        return HeyCyanProtocol.frame(CMD_GLASSES_CONTROL,
                new byte[] {0x02, (byte) CMD_TYPE_DELETE_MEDIA, (byte) DELETE_MODE_ALL});
    }

    /**
     * 0x41 응답 payload 가 미디어 삭제 명령의 응답({@code 02 05 …})인지.
     * (전송 모드 응답 {@code 02 01 …} · 핫스팟 알림과는 둘째 바이트로 갈린다.)
     */
    public static boolean isDeleteMediaReply(HeyCyanProtocol.Frame frame) {
        if (frame == null || frame.opcode != CMD_GLASSES_CONTROL || frame.payload == null) {
            return false;
        }
        byte[] p = frame.payload;
        return p.length >= 2 && (p[0] & 0xFF) == 0x02 && (p[1] & 0xFF) == CMD_TYPE_DELETE_MEDIA;
    }

    /**
     * 0.8.2 — 가져온 뒤 자동으로 안경 메모리를 비울지(안전장치).
     * 설정이 켜져 있고, 취소되지 않았고, 새로 가져올 파일이 있었으며,
     * 모두 받아 갤러리에 저장하는 데 성공(failed 0, saved == 새 파일 수)했을 때만 참이다.
     * 하나라도 실패하거나 취소되면 안경 원본을 지우지 않는다.
     */
    public static boolean shouldClearAfterImport(boolean enabled, int pendingCount, int saved,
                                                 int failed, boolean cancelled) {
        if (!enabled || cancelled) {
            return false;
        }
        if (pendingCount <= 0 || failed != 0) {
            return false;
        }
        return saved == pendingCount;
    }

    /** 기본 핫스팟이 5GHz 인 펌웨어(C11M10A)인지. */
    public static boolean isFiveGhzHotspotFirmware(String firmwareVersion) {
        return firmwareVersion != null
                && firmwareVersion.trim().toUpperCase(Locale.ROOT).startsWith("C11M10A");
    }

    /** AQC 펌웨어(파일 목록이 vf_list.txt JSON)인지. */
    public static boolean isAqcFirmware(String firmwareVersion) {
        return firmwareVersion != null
                && firmwareVersion.trim().toUpperCase(Locale.ROOT).startsWith("AQC");
    }

    // ---- 안경이 알려 주는 값 ----

    /** 안경이 알려 준 핫스팟 이름·비밀번호. */
    public static final class Hotspot {
        public final String ssid;
        public final String password;

        public Hotspot(String ssid, String password) {
            this.ssid = ssid;
            this.password = password;
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof Hotspot)) {
                return false;
            }
            Hotspot o = (Hotspot) other;
            return ssid.equals(o.ssid) && password.equals(o.password);
        }

        @Override
        public int hashCode() {
            return ssid.hashCode() * 31 + password.hashCode();
        }

        @Override
        public String toString() {
            return "Hotspot{" + ssid + "}";
        }
    }

    /** 0x41 응답에서 전송 모드(핫스팟)를 가리키는 셋째 바이트. */
    public static final int TRANSFER_COMMAND_TYPE = 0x04;

    /**
     * 0x41 지연 응답 {@code 02 01 04 <state> <ssidLen u16 LE> <pskLen u16 LE> <ssid> <psk>} 에서
     * 핫스팟 정보를 꺼낸다. 그냥 확인 응답({@code 02 01 04 01} 등)이나 잘린 payload 면 null.
     */
    public static Hotspot parseHotspotAnnouncement(byte[] payload) {
        return parseHotspotAnnouncement(payload, TRANSFER_COMMAND_TYPE);
    }

    /**
     * 0.9.1 — 셋째 바이트가 [command] 인 0x41 핫스팟 안내
     * ({@code 02 01 <command> <state> <ssidLen u16 LE> <pskLen u16 LE> <ssid> <psk>}) 에서
     * 핫스팟 정보를 꺼낸다. 전송 모드는 0x04, 실시간 AP 모드는 0x14 다.
     */
    public static Hotspot parseHotspotAnnouncement(byte[] payload, int command) {
        if (payload == null || payload.length < 8) {
            return null;
        }
        if ((payload[0] & 0xFF) != 0x02 || (payload[1] & 0xFF) != 0x01
                || (payload[2] & 0xFF) != (command & 0xFF)) {
            return null;
        }
        int ssidLength = (payload[4] & 0xFF) | ((payload[5] & 0xFF) << 8);
        int pskLength = (payload[6] & 0xFF) | ((payload[7] & 0xFF) << 8);
        if (ssidLength < 1 || ssidLength > MAX_SSID_LENGTH
                || pskLength < MIN_PSK_LENGTH || pskLength > MAX_PSK_LENGTH
                || payload.length < 8 + ssidLength + pskLength) {
            return null;
        }
        String ssid = trimNulls(new String(payload, 8, ssidLength, java.nio.charset.StandardCharsets.UTF_8));
        String psk = trimNulls(new String(payload, 8 + ssidLength, pskLength,
                java.nio.charset.StandardCharsets.UTF_8));
        if (ssid.isEmpty() || psk.length() < MIN_PSK_LENGTH) {
            return null;
        }
        if (hasControlChars(ssid) || hasControlChars(psk)) {
            return null;
        }
        return new Hotspot(ssid, psk);
    }

    /** 기기 알림(0x73) type 8 에서 안경의 IPv4 주소를 꺼낸다. 아니면 null. */
    public static String parseGlassesIp(HeyCyanProtocol.Frame frame) {
        if (frame == null || frame.opcode != CMD_DEVICE_NOTIFY || frame.payload == null) {
            return null;
        }
        byte[] p = frame.payload;
        if (p.length < 5 || (p[0] & 0xFF) != NOTIFY_TYPE_GLASSES_IP) {
            return null;
        }
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < 4; i++) {
            if (i > 0) {
                out.append('.');
            }
            out.append(p[1 + i] & 0xFF);
        }
        return out.toString();
    }

    /**
     * 기기 알림(0x73) type 9(Wi-Fi 오류)이면 그 이유 바이트를 돌려준다.
     * Wi-Fi 오류가 아니면 -1, 이유 바이트가 없으면 0. (1=세션 종료, 2=32초 무응답 종료, 3=폰이 붙었다가 끊김)
     */
    public static int parseWifiErrorReason(HeyCyanProtocol.Frame frame) {
        if (frame == null || frame.opcode != CMD_DEVICE_NOTIFY || frame.payload == null) {
            return -1;
        }
        byte[] p = frame.payload;
        if (p.length < 1 || (p[0] & 0xFF) != NOTIFY_TYPE_WIFI_ERROR) {
            return -1;
        }
        return p.length >= 3 ? (p[2] & 0xFF) : 0;
    }

    /**
     * 안경이 핫스팟 이름을 알려 주지 않을 때 벤더 앱이 쓰는 이름 규칙.
     * BLE 이름 끝의 {@code _XXXX} 가 MAC 끝 4자리면 떼고, 이름을 20자로 자른 뒤 {@code _} + MAC(콜론 없이 대문자).
     * 예: {@code M08T_A95F} + {@code AA:BB:CC:DD:A9:5F} → {@code M08T_AABBCCDDA95F}
     */
    public static String derivedHotspotSsid(String bleName, String bleMac) {
        if (bleName == null || bleMac == null) {
            return null;
        }
        String mac = bleMac.replace(":", "").replace("-", "").trim().toUpperCase(Locale.ROOT);
        if (mac.isEmpty()) {
            return null;
        }
        String name = bleName.trim();
        if (name.indexOf('_') >= 0) {
            String[] parts = name.split("_", -1);
            if (parts.length >= 2
                    && parts[parts.length - 1].equalsIgnoreCase(mac.substring(Math.max(0, mac.length() - 4)))) {
                if (parts.length > 2) {
                    StringBuilder joined = new StringBuilder();
                    for (int i = 0; i < parts.length - 1; i++) {
                        if (i > 0) {
                            joined.append('_');
                        }
                        joined.append(parts[i]);
                    }
                    name = joined.toString();
                } else {
                    name = parts[0];
                }
            }
        }
        if (name.length() > MAX_SSID_NAME_LENGTH) {
            name = name.substring(0, MAX_SSID_NAME_LENGTH);
        }
        return name + "_" + mac;
    }

    // ---- HTTP 목록 ----

    /** 안경 HTTP 서버의 사진·영상 한 개. */
    public static final class MediaFile {
        /** 갤러리에 저장할 이름(경로의 마지막 조각). */
        public final String name;
        public final String url;
        public final boolean video;

        public MediaFile(String name, String url, boolean video) {
            this.name = name;
            this.url = url;
            this.video = video;
        }

        @Override
        public String toString() {
            return name + " -> " + url;
        }
    }

    public static String mediaConfigUrl(String ip) {
        return "http://" + ip + "/files/media.config";
    }

    public static String mediaFileUrl(String ip, String name) {
        return "http://" + ip + "/files/" + encodePath(name);
    }

    public static String vfListUrl(String ip) {
        return "http://" + ip + "/storage/sd0/C/DCIM/1/vf_list.txt";
    }

    public static String vfFileUrl(String ip, String path) {
        return "http://" + ip + "/" + encodePath(stripLeadingSlash(path));
    }

    /** {@code media.config} 본문: 한 줄에 파일 이름 하나. 빈 줄·공백은 무시한다. */
    public static List<String> parseMediaConfig(String body) {
        List<String> names = new ArrayList<>();
        if (body == null) {
            return names;
        }
        for (String line : body.split("\\r?\\n")) {
            String name = line.trim();
            if (!name.isEmpty()) {
                names.add(name);
            }
        }
        return names;
    }

    /** {@code media.config} 의 이름들을 사진·영상 목록으로. 오디오·알 수 없는 확장자는 뺀다. */
    public static List<MediaFile> fromMediaConfig(String ip, String body) {
        List<MediaFile> out = new ArrayList<>();
        for (String name : parseMediaConfig(body)) {
            MediaFile file = mediaFile(mediaFileUrl(ip, name), name);
            if (file != null) {
                out.add(file);
            }
        }
        return out;
    }

    /**
     * {@code vf_list.txt} JSON 본문에서 파일 경로 목록을 꺼낸다.
     * 읽을 수 없으면 null, 빈 목록이면 빈 리스트.
     */
    public static List<String> parseVfList(String body) {
        if (body == null) {
            return null;
        }
        try {
            JSONObject root = new JSONObject(body.trim());
            JSONArray list = root.getJSONArray("file_list");
            List<String> paths = new ArrayList<>();
            for (int i = 0; i < list.length(); i++) {
                JSONObject entry = list.optJSONObject(i);
                if (entry == null) {
                    continue;
                }
                String path = entry.optString("f", "").trim();
                if (!path.isEmpty()) {
                    paths.add(path);
                }
            }
            return paths;
        } catch (JSONException e) {
            return null;
        }
    }

    /** {@code vf_list.txt} 의 경로들을 사진·영상 목록으로. 읽을 수 없으면 null. */
    public static List<MediaFile> fromVfList(String ip, String body) {
        List<String> paths = parseVfList(body);
        if (paths == null) {
            return null;
        }
        List<MediaFile> out = new ArrayList<>();
        for (String path : paths) {
            String name = path.substring(path.lastIndexOf('/') + 1).trim();
            MediaFile file = mediaFile(vfFileUrl(ip, path), name);
            if (file != null) {
                out.add(file);
            }
        }
        return out;
    }

    private static MediaFile mediaFile(String url, String name) {
        if (isPhotoName(name)) {
            return new MediaFile(name, url, false);
        }
        if (isVideoName(name)) {
            return new MediaFile(name, url, true);
        }
        return null;
    }

    /**
     * 아직 가져오지 않은 새 사진·영상만 고른다(목록 순서 유지, 같은 이름 중복 제거).
     * 오디오·기타 파일은 [fromMediaConfig]/[fromVfList] 에서 이미 빠진다.
     */
    public static List<MediaFile> newFiles(List<MediaFile> listed, Set<String> alreadyImported) {
        List<MediaFile> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        if (listed == null) {
            return out;
        }
        for (MediaFile file : listed) {
            if (file == null || file.name == null) {
                continue;
            }
            if (alreadyImported != null && alreadyImported.contains(file.name)) {
                continue;
            }
            if (!seen.add(file.name)) {
                continue;
            }
            out.add(file);
        }
        return out;
    }

    // ---- 파일 종류 ----

    public static String extensionOf(String name) {
        if (name == null) {
            return "";
        }
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot < slash) {
            return "";
        }
        return name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    public static boolean isPhotoName(String name) {
        String ext = extensionOf(name);
        return "jpg".equals(ext) || "jpeg".equals(ext) || "png".equals(ext) || "heic".equals(ext)
                || "heif".equals(ext);
    }

    public static boolean isVideoName(String name) {
        String ext = extensionOf(name);
        return "mp4".equals(ext) || "mov".equals(ext) || "m4v".equals(ext) || "webm".equals(ext);
    }

    public static boolean isAudioName(String name) {
        String ext = extensionOf(name);
        return "opus".equals(ext) || "ogg".equals(ext) || "wav".equals(ext) || "mp3".equals(ext)
                || "aac".equals(ext) || "m4a".equals(ext);
    }

    // ---- 주소 찾기 ----

    /**
     * 안경 HTTP 서버로 의심할 주소 목록(믿을 만한 순서): 안경이 알려 준 주소 → 핫스팟 게이트웨이 → 흔한 게이트웨이.
     */
    public static List<String> ipCandidates(String notifiedIp, String gateway) {
        List<String> out = new ArrayList<>();
        addIfIpv4(out, notifiedIp);
        addIfIpv4(out, gateway);
        for (String common : COMMON_GATEWAYS) {
            addIfIpv4(out, common);
        }
        return out;
    }

    private static void addIfIpv4(List<String> out, String candidate) {
        if (candidate == null) {
            return;
        }
        String ip = candidate.trim();
        if (isIpv4(ip) && !out.contains(ip)) {
            out.add(ip);
        }
    }

    public static boolean isIpv4(String value) {
        if (value == null) {
            return false;
        }
        String[] parts = value.trim().split("\\.");
        if (parts.length != 4) {
            return false;
        }
        for (String part : parts) {
            if (part.isEmpty() || part.length() > 3) {
                return false;
            }
            try {
                int n = Integer.parseInt(part);
                if (n < 0 || n > 255) {
                    return false;
                }
            } catch (NumberFormatException e) {
                return false;
            }
        }
        return true;
    }

    // ---- 작은 도우미 ----

    private static String stripLeadingSlash(String path) {
        int i = 0;
        while (i < path.length() && path.charAt(i) == '/') {
            i++;
        }
        return path.substring(i);
    }

    /** 경로 조각의 공백·특수문자만 최소한으로 %XX 로 바꾼다. */
    static String encodePath(String path) {
        if (path == null) {
            return "";
        }
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            if (c == ' ') {
                out.append("%20");
            } else if (c == '#') {
                out.append("%23");
            } else if (c == '%') {
                out.append("%25");
            } else if (c == '?') {
                out.append("%3F");
            } else if (c > 0x7E || c < 0x20) {
                byte[] bytes = String.valueOf(c).getBytes(java.nio.charset.StandardCharsets.UTF_8);
                for (byte b : bytes) {
                    out.append('%').append(String.format(Locale.ROOT, "%02X", b & 0xFF));
                }
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    private static boolean hasControlChars(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 0x20 || c == 0x7F || c == '\uFFFD') {
                return true;
            }
        }
        return false;
    }

    private static String trimNulls(String value) {
        int end = value.length();
        while (end > 0 && value.charAt(end - 1) == '\u0000') {
            end--;
        }
        return value.substring(0, end).trim();
    }
}
