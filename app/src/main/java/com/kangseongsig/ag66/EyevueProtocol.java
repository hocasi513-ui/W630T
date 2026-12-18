package com.kangseongsig.ag66;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.List;

/**
 * AG66 (EYEVUE·FUNSEEK 계열) AI 안경의 BLE 명령 규약.
 *
 * <p>CyanBridge(com.fersaiyan.cyanbridge.shared.devices.eyevue.EyevueProtocol, Apache-2.0)의
 * Kotlin 구현을 순수 Java 로 이식한 것이다. 벤더 SDK·.aar 없이 BLE/GATT 만으로 동작한다.
 *
 * <p>명령 패킷(폰 → 안경): {@code [AB 55, len_hi, len_lo, commandId, payload..., crc]}
 * — len = payload 길이 + 2(명령 + CRC), crc = (commandId + sum(payload)) &amp; 0xFF.
 * 안경 → 폰 알림은 {@code AC 55} 로 시작하고 같은 형식이다. GATT 서비스는 AA12,
 * 명령 쓰기 AA13, 명령 알림 AA14, AI 사진 알림 AA15 이다.
 */
public final class EyevueProtocol {

    private EyevueProtocol() {
    }

    // ── GATT ──────────────────────────────────────────────────────────────
    public static final String SERVICE_UUID = "0000aa12-0000-1000-8000-00805f9b34fb";
    public static final String COMMAND_WRITE_UUID = "0000aa13-0000-1000-8000-00805f9b34fb";
    public static final String COMMAND_NOTIFY_UUID = "0000aa14-0000-1000-8000-00805f9b34fb";
    public static final String PHOTO_NOTIFY_UUID = "0000aa15-0000-1000-8000-00805f9b34fb";
    public static final String CCCD_UUID = "00002902-0000-1000-8000-00805f9b34fb";

    // ── 패킷 머리표 ────────────────────────────────────────────────────────
    /** 폰 → 안경 패킷 머리 (SOF_APP_BLE). */
    public static final byte SOF_HI = (byte) 0xAB;
    public static final byte SOF_LO = (byte) 0x55;
    /** 안경 → 폰 패킷 머리 (SOF_BLE_APP). */
    public static final byte INBOUND_SOF_HI = (byte) 0xAC;

    // ── 명령 번호 ──────────────────────────────────────────────────────────
    public static final int CMD_BRIGHTNESS = 1;
    public static final int CMD_RECORD_TIME = 2;
    public static final int CMD_WEAR_DETECT = 4;
    public static final int CMD_GET_CAPACITY = 22;
    public static final int CMD_GET_BATTERY = 23;
    public static final int CMD_TAKE_PHOTO = 34;
    public static final int CMD_RECORD_VIDEO = 35;
    public static final int CMD_STOP_RECORD = 36;
    public static final int CMD_CONTROL_MUSIC = 49;
    public static final int CMD_CONTROL_VOLUME = 50;
    public static final int CMD_RECORD_AUDIO = 52;
    public static final int CMD_GET_WIFI_INFO = 57;
    public static final int CMD_GET_CUSTOMER = 100;
    public static final int CMD_APP_LIVE = 103;
    public static final int CMD_GET_DEVICE_STATUS = 72;
    public static final int CMD_GET_DEVICE_INFO = 85;
    public static final int CMD_GET_VOLUME = 105;
    public static final int CMD_GET_MEDIA_COUNT = 64;
    public static final int CMD_SET_TIME = 89;
    public static final int CMD_FILE_DOWNLOAD_FINISH = 68;
    public static final int CMD_GET_SUPPORT_FUNCTION = 149;
    public static final int CMD_STOP_VOICE_RECOGNITION = 86;
    /** 안경 마이크 Opus 스트림 시작 (0x46 알림). */
    public static final int CMD_START_VOICE_STREAM = 87;
    public static final int CMD_GET_VOICE_ASSISTANT_STATUS = 113;
    public static final int CMD_SET_VOICE_ASSISTANT_STATUS = 114;

    public static final int CMD_RECEIVE_BATTERY = 83;
    public static final int CMD_RECEIVE_WIFI_INFO = 37;
    public static final int CMD_RECEIVE_THUMBNAIL_COUNT = 66;
    public static final int CMD_RECEIVE_CUSTOMER = 100;
    public static final int CMD_RECEIVE_VOICE_DATA = 70;
    public static final int CMD_RECEIVE_VOICE_DATA_START = 151;
    public static final int CMD_RECEIVE_VOICE_DATA_END = 153;
    public static final int CMD_RECEIVE_PHOTO_DATA_START = 151;
    public static final int CMD_RECEIVE_PHOTO_DATA = 152;
    public static final int CMD_RECEIVE_PHOTO_DATA_END = 153;

    public static final int CMD_START_LIVE = CMD_APP_LIVE;

    public static final byte PARAM_LIVE_AP = (byte) 0x30;    // '0'
    public static final byte PARAM_LIVE_P2P = (byte) 0x31;   // '1'
    public static final byte PARAM_DOWNLOAD_FINISH = (byte) 0x30;
    public static final byte PARAM_WIFI_FILE_DOWNLOAD_CLEAR = (byte) 0x00;
    public static final byte PARAM_DOWNLOAD_FINISH_NUN = (byte) 0x31;
    /** 수동 셔터(0x30): 안경 저장소에 저장. */
    public static final int PARAM_PHOTO_THUMBNAIL = 0x30;
    /** AI 셔터(0x31): 사진을 BLE(AA15)로 폰에 보내 준다. */
    public static final int PARAM_PHOTO_HIGH_QUALITY = 0x31;
    public static final int PARAM_RECORD_START = 0x00;
    public static final int PARAM_RECORD_STOP = 0x00;
    public static final int PARAM_AUDIO_START = 0x01;
    public static final int PARAM_AUDIO_STOP = 0x00;
    public static final int PARAM_WIFI_AP = 0x30;
    public static final int PARAM_WIFI_P2P = 0x31;

    // ── 데이터 ─────────────────────────────────────────────────────────────
    /** 디코딩한 명령 패킷 하나. */
    public static final class Frame {
        public final int commandId;
        public final byte[] payload;

        public Frame(int commandId, byte[] payload) {
            this.commandId = commandId;
            this.payload = payload == null ? new byte[0] : payload;
        }
    }

    public static final class Battery {
        public final int percent;
        public final boolean charging;

        public Battery(int percent, boolean charging) {
            this.percent = percent;
            this.charging = charging;
        }
    }

    public static final class Customer {
        public final String project;
        public final String customer;

        public Customer(String project, String customer) {
            this.project = project;
            this.customer = customer;
        }
    }

    /** 장치 정보 응답(85): 블루투스 펌웨어, 카메라 칩 펌웨어(null 가능), 장치 버전 번호. */
    public static final class DeviceInfo {
        public final String bluetoothVersion;
        public final String cameraVersion;
        public final int deviceVersion;

        public DeviceInfo(String bluetoothVersion, String cameraVersion, int deviceVersion) {
            this.bluetoothVersion = bluetoothVersion;
            this.cameraVersion = cameraVersion;
            this.deviceVersion = deviceVersion;
        }
    }

    public static final class VoiceAssistantStatus {
        public final boolean localOfflineSpeechEnabled;
        public final boolean aiWakeWordEnabled;

        public VoiceAssistantStatus(boolean localOfflineSpeechEnabled, boolean aiWakeWordEnabled) {
            this.localOfflineSpeechEnabled = localOfflineSpeechEnabled;
            this.aiWakeWordEnabled = aiWakeWordEnabled;
        }
    }

    // ── 만들기 / 해석 ──────────────────────────────────────────────────────
    public static byte[] buildDatagram(int commandId, byte[] payload) {
        if (commandId < 0 || commandId > 0xFF) {
            throw new IllegalArgumentException("Eyevue command must fit in one byte");
        }
        byte[] body = payload == null ? new byte[0] : payload;
        if (body.length > 0xFFFD) {
            throw new IllegalArgumentException("Eyevue payload is too large");
        }
        int length = body.length + 2;
        byte[] packet = new byte[5 + body.length + 1];
        packet[0] = SOF_HI;
        packet[1] = SOF_LO;
        packet[2] = (byte) ((length >> 8) & 0xFF);
        packet[3] = (byte) (length & 0xFF);
        packet[4] = (byte) (commandId & 0xFF);
        System.arraycopy(body, 0, packet, 5, body.length);
        packet[packet.length - 1] = (byte) crc(commandId, body);
        return packet;
    }

    /** AB55(보냄)와 AC55(받음) 머리를 모두 받아들인다. */
    public static Frame parseDatagram(byte[] packet) {
        if (packet == null || packet.length < 6) {
            throw new IllegalArgumentException("Eyevue packet is too short");
        }
        if (!isFrameStart(packet[0], packet[1])) {
            throw new IllegalArgumentException("Invalid Eyevue packet header");
        }
        int declaredLength = u16(packet[2], packet[3]);
        if (declaredLength < 2) {
            throw new IllegalArgumentException("Invalid Eyevue packet length: " + declaredLength);
        }
        if (packet.length != declaredLength + 4) {
            throw new IllegalArgumentException("Eyevue packet length mismatch: declared=" + declaredLength
                    + " actual=" + (packet.length - 4));
        }
        int commandId = packet[4] & 0xFF;
        byte[] payload = Arrays.copyOfRange(packet, 5, packet.length - 1);
        int expectedCrc = crc(commandId, payload);
        int actualCrc = packet[packet.length - 1] & 0xFF;
        if (actualCrc != expectedCrc) {
            throw new IllegalArgumentException("Eyevue CRC mismatch: expected=" + expectedCrc
                    + " actual=" + actualCrc);
        }
        return new Frame(commandId, payload);
    }

    public static boolean isFrameStart(byte first, byte second) {
        return (first == SOF_HI || first == INBOUND_SOF_HI) && second == SOF_LO;
    }

    public static int crc(int commandId, byte[] payload) {
        int result = commandId & 0xFF;
        if (payload != null) {
            for (byte b : payload) {
                result += b & 0xFF;
            }
        }
        return result & 0xFF;
    }

    public static byte[] valuePacket(int commandId, int value) {
        return buildDatagram(commandId, new byte[]{(byte) (value & 0xFF)});
    }

    public static byte[] twoValuePacket(int commandId, int first, int second) {
        return buildDatagram(commandId, new byte[]{(byte) (first & 0xFF), (byte) (second & 0xFF)});
    }

    public static byte[] buildGetCustomerPacket() {
        return buildDatagram(CMD_GET_CUSTOMER, new byte[0]);
    }

    public static byte[] buildGetBatteryPacket() {
        return valuePacket(CMD_GET_BATTERY, 0);
    }

    public static byte[] buildGetCapacityPacket() {
        return valuePacket(CMD_GET_CAPACITY, 0);
    }

    public static byte[] buildGetDeviceStatusPacket() {
        return valuePacket(CMD_GET_DEVICE_STATUS, 0);
    }

    public static byte[] buildGetDeviceInfoPacket() {
        return valuePacket(CMD_GET_DEVICE_INFO, 0);
    }

    public static byte[] buildGetMediaCountPacket() {
        return valuePacket(CMD_GET_MEDIA_COUNT, 0);
    }

    public static byte[] buildGetVolumePacket() {
        return valuePacket(CMD_GET_VOLUME, 0);
    }

    public static byte[] buildGetWifiInfoPacket(boolean p2p) {
        return valuePacket(CMD_GET_WIFI_INFO, p2p ? PARAM_WIFI_P2P : PARAM_WIFI_AP);
    }

    public static byte[] buildPhotoPacket(boolean highQuality) {
        return valuePacket(CMD_TAKE_PHOTO, highQuality ? PARAM_PHOTO_HIGH_QUALITY : PARAM_PHOTO_THUMBNAIL);
    }

    /** 수동 셔터 {@code AB 55 00 03 22 30 52}: 안경 저장소에 저장하고 LED 를 깜빡인다. */
    public static byte[] buildManualPhotoPacket() {
        return buildPhotoPacket(false);
    }

    /**
     * AI 셔터 {@code AB 55 00 03 22 31 53}: 저장하지 않고 사진을 BLE(AA15)로 폰에 보내 준다.
     * 사진을 Gemini 에게 묻는 용도로 쓰는 명령이다.
     */
    public static byte[] buildAiPhotoPacket() {
        return buildPhotoPacket(true);
    }

    public static byte[] buildTakePhotoPacket() {
        return buildManualPhotoPacket();
    }

    public static byte[] buildStartVideoPacket() {
        return valuePacket(CMD_RECORD_VIDEO, PARAM_RECORD_START);
    }

    public static byte[] buildStopVideoPacket() {
        return valuePacket(CMD_STOP_RECORD, PARAM_RECORD_STOP);
    }

    public static byte[] buildRecordVideoPacket() {
        return buildStartVideoPacket();
    }

    public static byte[] buildStopRecordPacket() {
        return buildStopVideoPacket();
    }

    public static byte[] buildAudioPacket(boolean start) {
        return valuePacket(CMD_RECORD_AUDIO, start ? PARAM_AUDIO_START : PARAM_AUDIO_STOP);
    }

    public static byte[] buildFinishTransferPacket() {
        return buildDatagram(CMD_FILE_DOWNLOAD_FINISH, new byte[]{PARAM_DOWNLOAD_FINISH, 0x01});
    }

    /** 성공적으로 동기화: 전송한 파일을 지우라고 알린다. */
    public static byte[] buildFinishTransferAndClearPacket() {
        return buildDatagram(CMD_FILE_DOWNLOAD_FINISH, new byte[]{PARAM_DOWNLOAD_FINISH, PARAM_WIFI_FILE_DOWNLOAD_CLEAR});
    }

    /** 부분 동기화: 받은 개수만 알리고 나머지는 안경에 둔다. */
    public static byte[] buildFinishTransferPartialPacket(int downloaded) {
        return buildDatagram(CMD_FILE_DOWNLOAD_FINISH,
                new byte[]{PARAM_DOWNLOAD_FINISH_NUN, (byte) (downloaded & 0xFF)});
    }

    public static byte[] buildWearDetectionPacket(boolean enabled) {
        return valuePacket(CMD_WEAR_DETECT, enabled ? 0x31 : 0x30);
    }

    public static byte[] buildStopVoiceRecognitionPacket() {
        return valuePacket(CMD_STOP_VOICE_RECOGNITION, 0);
    }

    /** {@code AB 55 00 03 57 00 57}: 안경 마이크를 40바이트 Opus 패킷으로 보내 달라고 한다. */
    public static byte[] buildStartVoiceStreamPacket() {
        return valuePacket(CMD_START_VOICE_STREAM, 0);
    }

    public static byte[] buildGetVoiceAssistantStatusPacket() {
        return valuePacket(CMD_GET_VOICE_ASSISTANT_STATUS, 0);
    }

    public static byte[] buildSetVoiceAssistantStatusPacket(boolean localOfflineSpeechEnabled,
                                                            boolean aiWakeWordEnabled) {
        int value = localOfflineSpeechEnabled ? 0 : 1;
        if (!aiWakeWordEnabled) {
            value |= 2;
        }
        return valuePacket(CMD_SET_VOICE_ASSISTANT_STATUS, value);
    }

    public static byte[] buildRecordDurationPacket(int seconds) {
        return twoValuePacket(CMD_RECORD_TIME, seconds >> 8, seconds);
    }

    /** 지금 폰의 현지 시각으로 안경 시계를 맞춘다. */
    public static byte[] buildSetTimePacket() {
        Calendar now = Calendar.getInstance();
        return buildSetTimePacket(now.get(Calendar.YEAR), now.get(Calendar.MONTH) + 1,
                now.get(Calendar.DAY_OF_MONTH), now.get(Calendar.HOUR_OF_DAY),
                now.get(Calendar.MINUTE), now.get(Calendar.SECOND));
    }

    /** 현지 달력 값으로 안경 시계를 맞춘다 (month 1-12). */
    public static byte[] buildSetTimePacket(int year, int month, int day, int hour, int minute, int second) {
        return buildDatagram(CMD_SET_TIME, new byte[]{
                (byte) (year - 2000), (byte) month, (byte) day,
                (byte) hour, (byte) minute, (byte) second});
    }

    public static byte[] buildStartLiveApPacket() {
        return buildDatagram(CMD_APP_LIVE, new byte[]{PARAM_LIVE_AP});
    }

    public static byte[] buildStartLiveP2pPacket() {
        return buildDatagram(CMD_APP_LIVE, new byte[]{PARAM_LIVE_P2P});
    }

    public static byte[] buildExitLivePacket() {
        return buildFinishTransferPacket();
    }

    // ── 응답 해석 ──────────────────────────────────────────────────────────
    public static Battery parseBattery(Frame frame) {
        if (frame == null) {
            return null;
        }
        if (frame.commandId == CMD_GET_BATTERY) {
            if (frame.payload.length < 2) {
                return null;
            }
            int percent = (frame.payload[0] & 0x0F) * 10 + (frame.payload[1] & 0x0F);
            boolean charging = frame.payload.length > 2 && frame.payload[2] == 1;
            return new Battery(percent, charging);
        }
        if (frame.commandId == CMD_RECEIVE_BATTERY) {
            if (frame.payload.length < 2) {
                return null;
            }
            return new Battery(frame.payload[1] & 0xFF, frame.payload[0] == 1);
        }
        return null;
    }

    public static String parseWifiSsid(Frame frame) {
        if (frame == null || frame.commandId != CMD_RECEIVE_WIFI_INFO || frame.payload.length == 0) {
            return null;
        }
        String value = new String(frame.payload, StandardCharsets.UTF_8);
        int end = value.length();
        while (end > 0) {
            char c = value.charAt(end - 1);
            if (c <= ' ' || c == '\u0000') {
                end--;
            } else {
                break;
            }
        }
        String trimmed = value.substring(0, end).trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    public static Customer parseCustomer(Frame frame) {
        if (frame == null || frame.commandId != CMD_RECEIVE_CUSTOMER || frame.payload.length < 8) {
            return null;
        }
        return new Customer(readPart(frame.payload, 0), readPart(frame.payload, 4));
    }

    private static String readPart(byte[] payload, int offset) {
        byte[] part = new byte[4];
        int count = 0;
        for (int i = offset; i < offset + 4 && i < payload.length; i++) {
            if (payload[i] != 0) {
                part[count++] = payload[i];
            }
        }
        return new String(part, 0, count, StandardCharsets.UTF_8);
    }

    /** 장치 정보 응답: 7바이트 {@code [bt major, minor, patch, camera major, minor, patch, device version]}. */
    public static DeviceInfo parseDeviceInfo(Frame frame) {
        if (frame == null || frame.commandId != CMD_GET_DEVICE_INFO || frame.payload.length < 7) {
            return null;
        }
        int[] b = new int[7];
        for (int i = 0; i < 7; i++) {
            b[i] = frame.payload[i] & 0xFF;
        }
        String bluetooth = version(b, 0);
        if (bluetooth == null) {
            return null;
        }
        return new DeviceInfo(bluetooth, version(b, 3), b[6]);
    }

    private static String version(int[] b, int offset) {
        if (b[offset] == 0 && b[offset + 1] == 0 && b[offset + 2] == 0) {
            return null;
        }
        return b[offset] + "." + b[offset + 1] + "." + b[offset + 2];
    }

    public static VoiceAssistantStatus parseVoiceAssistantStatus(Frame frame) {
        if (frame == null || frame.commandId != CMD_GET_VOICE_ASSISTANT_STATUS || frame.payload.length == 0) {
            return null;
        }
        int value = frame.payload[0] & 0xFF;
        return new VoiceAssistantStatus((value & 1) == 0, (value & 2) == 0);
    }

    private static int u16(byte high, byte low) {
        return ((high & 0xFF) << 8) | (low & 0xFF);
    }

    /** 16진 문자열을 바이트 배열로 (시험·로그용). */
    public static String toHex(byte[] data) {
        if (data == null) {
            return "";
        }
        StringBuilder builder = new StringBuilder(data.length * 2);
        for (byte b : data) {
            builder.append(String.format("%02X", b & 0xFF));
        }
        return builder.toString();
    }

    /**
     * BLE 알림이 ATT 패킷 경계에서 잘려 와도 프레임을 안전하게 디코딩하도록 버퍼에 모은다.
     */
    public static final class FrameDecoder {
        private byte[] buffer = new byte[0];

        public List<Frame> append(byte[] chunk) {
            if (chunk == null || chunk.length == 0) {
                return new ArrayList<>();
            }
            byte[] bytes = new byte[buffer.length + chunk.length];
            System.arraycopy(buffer, 0, bytes, 0, buffer.length);
            System.arraycopy(chunk, 0, bytes, buffer.length, chunk.length);
            List<Frame> frames = new ArrayList<>();
            int cursor = 0;
            while (true) {
                while (cursor + 1 < bytes.length
                        && !isFrameStart(bytes[cursor], bytes[cursor + 1])) {
                    cursor++;
                }
                if (bytes.length - cursor < 4) {
                    break;
                }
                int length = ((bytes[cursor + 2] & 0xFF) << 8) | (bytes[cursor + 3] & 0xFF);
                if (length < 2) {
                    cursor++;
                    continue;
                }
                int frameSize = length + 4;
                if (bytes.length - cursor < frameSize) {
                    break;
                }
                try {
                    frames.add(parseDatagram(Arrays.copyOfRange(bytes, cursor, cursor + frameSize)));
                } catch (IllegalArgumentException ignored) {
                    // 깨진 프레임은 건너뛴다.
                }
                cursor += frameSize;
            }
            buffer = Arrays.copyOfRange(bytes, cursor, bytes.length);
            return frames;
        }

        public void reset() {
            buffer = new byte[0];
        }
    }
}
