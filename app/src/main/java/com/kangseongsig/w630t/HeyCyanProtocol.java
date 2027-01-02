package com.kangseongsig.w630t;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * W630T(HeyCyan / JieLi 계열) 안경의 BLE 명령 프레임 규약.
 *
 * 안드로이드에 의존하지 않는 순수 자바라서 그대로 단위 시험할 수 있다.
 * ( vendor SDK 의 LargeDataHandler.addHeader / CRC16.calcCrc16 과 같은 규약을 옮긴 것 )
 *
 * 프레임:  BC | opcode(1) | 길이(2, little endian) | CRC16-MODBUS(payload)(2, little endian) | payload
 *   - payload 가 비면 길이 00 00, CRC 자리는 FF FF.
 *
 * 쓰임:
 *   - 카메라 제어   opcode 0x41, payload {02, 01, <동작>, ...}   (동작 01=사진, 02=영상시작, 03=영상끝, 06=사진화질)
 *   - 사진 조각 요청 opcode 0xFD, payload {01, indexLo, indexHi}
 *   - 사진 조각 응답 opcode 0xFD, payload {?, countLo, countHi, indexLo, indexHi, 사진바이트...}
 *     (프레임 기준 오프셋: count 7~8, index 9~10, 데이터 11~ )
 */
public final class HeyCyanProtocol {

    public static final int BC_HEADER = 0xBC;
    /** 안경 제어(카메라 등) 명령. */
    public static final int CMD_CAMERA = 0x41;
    /** 사진(썸네일) 조각 전송. */
    public static final int CMD_PICTURE = 0xFD;
    /** 0.9.19 — 기기 알림(배터리·Wi-Fi IP·사진 준비 등). payload[0] 이 알림 종류다. */
    public static final int CMD_DEVICE_NOTIFY = 0x73;
    /** 0.9.19 — 0x73 알림 type 0x02: 사진 준비 완료(Prism Pro W1/C0998m 의 b9 == 2). */
    public static final int NOTIFY_PHOTO_READY = 0x02;
    /**
     * 1.0.16 — 0x73 알림 type 0x12(14바이트): 사진 촬영이 아닌 <b>비-사진 상태 알림</b>(진단 로그 전용).
     * v1.0.15 실기기 캡처에서 앞 13바이트가 같고 마지막 바이트만 03↔01 로 주기적으로 바뀌는
     * 10초 안팎 간격의 알림임이 확인됐다(사진을 찍지 않아도 계속 옴). 사진 촬영 카운트 트리거가
     * 아니므로 recentNotifySummary() 진단 기록에만 남긴다.
     */
    public static final int NOTIFY_STATUS_12 = 0x12;
    /** 1.0.2 — 0x73 알림 type 0x05: 배터리 잔량(payload[1]) + 충전 여부(payload[2]). */
    public static final int NOTIFY_BATTERY = 0x05;
    /** 1.0.2 — 배터리 조회/응답 opcode 0x42(벤더 SDK ACTION_GLASSES_BATTERY, syncBattery). */
    public static final int CMD_BATTERY = 0x42;
    /** 1.0.2 — 0x41 타입 3 배터리 응답(방어적 지원, payload {02,01,03,percent,charging}). */
    public static final int CAM_SUB_BATTERY = 0x03;

    /** 사진 찍기 (payload {02,01,01}). */
    public static final int CAM_SUB_PHOTO = 0x01;
    /** 사진 화질 (payload {02,01,06,q,q}). */
    public static final int CAM_SUB_PHOTO_QUALITY = 0x06;
    /** 1.0.12 — 0x41 카메라 보고의 촬영 실패/바쁨 표시 바이트(020101FFFF). */
    public static final int CAM_STATUS_FAILED = 0xFF;

    /** 프레임 머리 길이. */
    public static final int HEADER_LEN = 6;
    /** 사진 조각 응답에서 데이터가 시작하는 위치. */
    public static final int PICTURE_DATA_OFFSET = 11;

    private HeyCyanProtocol() {
    }

    /** CRC-16/MODBUS (init 0xFFFF, poly 0xA001, reflected). 안경 SDK 와 같은 값. */
    public static int crc16(byte[] payload) {
        int crc = 0xFFFF;
        if (payload == null || payload.length == 0) {
            return crc;
        }
        for (byte b : payload) {
            crc ^= (b & 0xFF);
            for (int i = 0; i < 8; i++) {
                if ((crc & 0x0001) != 0) {
                    crc = (crc >>> 1) ^ 0xA001;
                } else {
                    crc >>>= 1;
                }
            }
        }
        return crc & 0xFFFF;
    }

    /** payload 를 opcode 아래에 넣어 완전한 프레임으로 만든다. */
    public static byte[] frame(int opcode, byte[] payload) {
        int len = payload == null ? 0 : payload.length;
        byte[] out = new byte[HEADER_LEN + len];
        out[0] = (byte) BC_HEADER;
        out[1] = (byte) opcode;
        out[2] = (byte) (len & 0xFF);
        out[3] = (byte) ((len >>> 8) & 0xFF);
        if (len == 0) {
            out[4] = (byte) 0xFF;
            out[5] = (byte) 0xFF;
        } else {
            int crc = crc16(payload);
            out[4] = (byte) (crc & 0xFF);
            out[5] = (byte) ((crc >>> 8) & 0xFF);
            System.arraycopy(payload, 0, out, HEADER_LEN, len);
        }
        return out;
    }

    /** 사진 화질 지정 (0~5). 숫자가 클수록 선명하지만 전송이 오래 걸린다. */
    public static byte[] photoQualityFrame(int quality) {
        int q = Math.max(0, Math.min(5, quality));
        return frame(CMD_CAMERA, new byte[] {0x02, 0x01, (byte) CAM_SUB_PHOTO_QUALITY,
                (byte) q, (byte) q});
    }

    /** 사진 찍기 명령. */
    public static byte[] shutterFrame() {
        return frame(CMD_CAMERA, new byte[] {0x02, 0x01, (byte) CAM_SUB_PHOTO});
    }

    /**
     * 1.0.12 — 0x41 카메라 상태 보고 payload 가 촬영 실패/바쁨 응답인지.
     *
     * 실기기 v1.0.11 연속 촬영에서 두 번째 사진부터 안경이 0x41 보고
     * {@code 02 01 01 FF FF} 를 보내며 사진을 찍지 않았고, 그 뒤 0x73 type 0x02 사진 준비
     * 알림도 오지 않아 12초 동안 빈 세션만 21번 받았다. payload 앞 5바이트가
     * {@code 02 01 01 FF FF} 면 촬영 실패/바쁨으로 본다(정상 보고 {@code 02 01 01 00 00} 등과 구분).
     */
    public static boolean isPhotoCaptureFailedReport(byte[] payload) {
        if (payload == null || payload.length < 5) {
            return false;
        }
        return (payload[0] & 0xFF) == 0x02
                && (payload[1] & 0xFF) == 0x01
                && (payload[2] & 0xFF) == CAM_SUB_PHOTO
                && (payload[3] & 0xFF) == CAM_STATUS_FAILED
                && (payload[4] & 0xFF) == CAM_STATUS_FAILED;
    }

    /**
     * 1.0.2 — 배터리 조회 명령. 벤더 SDK LargeDataHandler.syncBattery() 와 같은 프레임이다
     * (opcode 0x42, payload {00, 00}). 응답은 같은 opcode 0x42 로 payload[0]=잔량, payload[1]=충전 여부.
     */
    public static byte[] batteryRequestFrame() {
        return frame(CMD_BATTERY, new byte[] {0x00, 0x00});
    }

    /** 사진 조각 하나를 달라는 요청. */
    public static byte[] pictureRequestFrame(int index) {
        return frame(CMD_PICTURE, new byte[] {0x01, (byte) (index & 0xFF),
                (byte) ((index >>> 8) & 0xFF)});
    }

    /**
     * 0.9.19 — 버스트(연속 푸시) 사진 전체 요청. Prism Pro s5.p.M(65535) 와 같은 프레임이다.
     * 0xFD payload {01, FF, FF, 01, 00} 을 한 번 보내면 안경이 모든 조각을 연속으로 밀어 준다.
     */
    public static byte[] requestAllPictureBurstFrame() {
        return frame(CMD_PICTURE, new byte[] {0x01, (byte) 0xFF, (byte) 0xFF, 0x01, 0x00});
    }

    /** 수신한 프레임 하나. */
    public static final class Frame {
        public final int opcode;
        public final byte[] payload;

        public Frame(int opcode, byte[] payload) {
            this.opcode = opcode;
            this.payload = payload;
        }

        /** 카메라 상태 보고(0x41)인지. */
        public boolean isCameraReport() {
            return opcode == CMD_CAMERA;
        }

        /** 1.0.12 — 0x41 카메라 보고가 촬영 실패/바쁨({@code 02 01 01 FF FF})인지. */
        public boolean isPhotoCaptureFailed() {
            return isCameraReport() && isPhotoCaptureFailedReport(payload);
        }

        /** 사진 조각(0xFD)인지. */
        public boolean isPicturePacket() {
            return opcode == CMD_PICTURE && payload != null && payload.length >= 5;
        }

        /**
         * 0.9.19 — 0x73 type 0x02 사진 준비 알림인지(Prism Pro W1/C0998m 의 b9 == 2).
         * 0x73 알림은 payload[0] 이 종류다(2 = 사진 준비, 8 = Wi-Fi IP 등).
         */
        public boolean isPhotoReadyReport() {
            return opcode == CMD_DEVICE_NOTIFY && payload != null && payload.length >= 1
                    && (payload[0] & 0xFF) == NOTIFY_PHOTO_READY;
        }

        /**
         * 1.0.16 — 0x73 type 0x12(14B) 비-사진 상태 알림인지. 진단 로그 전용이며 사진 촬영
         * 트리거가 아니다(v1.0.15 실기기 캡처로 확정).
         */
        public boolean isStatus12Report() {
            return opcode == CMD_DEVICE_NOTIFY && payload != null && payload.length >= 1
                    && (payload[0] & 0xFF) == NOTIFY_STATUS_12;
        }

        /**
         * 1.0.16 — 사진 촬영 알림은 0x73 type 0x02(사진 준비)뿐인지. v1.0.15 에서 함께 셌던
         * 0x12 는 비-사진 상태 알림으로 확정돼 제외한다({@link #isStatus12Report()} 는 진단 전용).
         * 사진 질문 촬영의 준비 판정({@link #isPhotoReadyReport()})과 같은 0x02 하나만 본다.
         */
        public boolean isShutterPhotoNotify() {
            return isPhotoReadyReport();
        }

        /** 0x73 알림 종류(payload[0]). 0x73 이 아니거나 payload 가 비면 -1. */
        public int notifyType() {
            if (opcode != CMD_DEVICE_NOTIFY || payload == null || payload.length < 1) {
                return -1;
            }
            return payload[0] & 0xFF;
        }

        /**
         * 0.9.19 — 사진 준비 알림의 버스트(연속 푸시) 플래그. payload[5] == 1 이면 버스트 모드다
         * (Prism Pro 의 frame[11] == 1, payload 길이 6 이상일 때만 참).
         */
        public boolean isPhotoBurstMode() {
            return isPhotoReadyReport() && payload.length >= 6 && (payload[5] & 0xFF) == 1;
        }

        /** 1.0.2 — 0x73 type 0x05 배터리 알림인지(Prism Pro W1/C0998m 의 b9 == 5). */
        public boolean isBatteryNotify() {
            return opcode == CMD_DEVICE_NOTIFY && payload != null && payload.length >= 2
                    && (payload[0] & 0xFF) == NOTIFY_BATTERY;
        }

        /**
         * 1.0.2 — 배터리 잔량(0~100). 배터리 프레임이 아니거나 범위 밖이면 -1.
         *
         * <ul>
         *   <li>0x73 type 0x05: payload {05, percent, charging != 0}</li>
         *   <li>0x42 (벤더 SDK ACTION_GLASSES_BATTERY 응답): payload {percent, charging != 0}</li>
         *   <li>0x41 type 0x03 (방어적): payload {02, 01, 03, percent, charging} 또는 {02, 03, percent, charging}</li>
         * </ul>
         */
        public int batteryPercent() {
            if (isBatteryNotify()) {
                return validPercent(payload[1]);
            }
            if (opcode == CMD_BATTERY && payload != null && payload.length >= 1) {
                return validPercent(payload[0]);
            }
            if (opcode == CMD_CAMERA && payload != null) {
                if (payload.length >= 5 && (payload[0] & 0xFF) == 0x02
                        && (payload[1] & 0xFF) == 0x01
                        && (payload[2] & 0xFF) == CAM_SUB_BATTERY) {
                    return validPercent(payload[3]);
                }
                if (payload.length >= 4 && (payload[0] & 0xFF) == 0x02
                        && (payload[1] & 0xFF) == CAM_SUB_BATTERY) {
                    return validPercent(payload[2]);
                }
            }
            return -1;
        }

        /** 1.0.2 — 배터리 프레임의 충전 여부(payload 의 충전 바이트 != 0). 배터리 프레임이 아니면 false. */
        public boolean batteryCharging() {
            if (isBatteryNotify()) {
                return payload.length >= 3 && (payload[2] & 0xFF) != 0;
            }
            if (opcode == CMD_BATTERY && payload != null && payload.length >= 2) {
                return (payload[1] & 0xFF) != 0;
            }
            if (opcode == CMD_CAMERA && payload != null) {
                if (payload.length >= 5 && (payload[0] & 0xFF) == 0x02
                        && (payload[1] & 0xFF) == 0x01
                        && (payload[2] & 0xFF) == CAM_SUB_BATTERY) {
                    return (payload[4] & 0xFF) != 0;
                }
                if (payload.length >= 4 && (payload[0] & 0xFF) == 0x02
                        && (payload[1] & 0xFF) == CAM_SUB_BATTERY) {
                    return (payload[3] & 0xFF) != 0;
                }
            }
            return false;
        }

        private static int validPercent(byte raw) {
            int percent = raw & 0xFF;
            return percent <= 100 ? percent : -1;
        }

        /** 사진 조각의 전체 개수. 아직 모르면 -1. */
        public int pictureCount() {
            if (payload.length < 3) {
                return -1;
            }
            return u16(payload, 1);
        }

        /** 이 조각의 번호(0부터). */
        public int pictureIndex() {
            if (payload.length < 5) {
                return -1;
            }
            return u16(payload, 3);
        }

        /** 이 조각에 담긴 사진 바이트. */
        public byte[] pictureData() {
            if (payload.length <= 5) {
                return new byte[0];
            }
            byte[] out = new byte[payload.length - 5];
            System.arraycopy(payload, 5, out, 0, out.length);
            return out;
        }

        /** 명령이 거절됐다는 1바이트 {03} 응답인지(최신 펌웨어의 기기 인증 요구). */
        public boolean isRefusal() {
            return payload != null && payload.length == 1 && (payload[0] & 0xFF) == 0x03;
        }
    }

    /** little endian 2바이트 읽기. */
    public static int u16(byte[] data, int offset) {
        if (data == null || offset + 1 >= data.length) {
            return -1;
        }
        return (data[offset] & 0xFF) | ((data[offset + 1] & 0xFF) << 8);
    }

    /**
     * BLE 알림은 MTU 크기로 잘려서 오기 때문에, 조각을 이어 붙여 완전한 프레임만 꺼내 준다.
     */
    public static final class FrameReader {
        private byte[] buffer = new byte[0];

        /** 새로 받은 알림 조각을 넣고, 완성된 프레임들을 돌려준다. */
        public List<Frame> feed(byte[] chunk) {
            List<Frame> frames = new ArrayList<>();
            if (chunk == null || chunk.length == 0) {
                return frames;
            }
            buffer = concat(buffer, chunk);
            while (true) {
                if (buffer.length == 0) {
                    return frames;
                }
                if ((buffer[0] & 0xFF) != BC_HEADER) {
                    int start = indexOfHeader(buffer);
                    if (start < 0) {
                        buffer = new byte[0];
                        return frames;
                    }
                    buffer = slice(buffer, start, buffer.length);
                }
                if (buffer.length < HEADER_LEN) {
                    return frames;
                }
                int declared = (buffer[2] & 0xFF) | ((buffer[3] & 0xFF) << 8);
                if (declared < 0 || declared > 8192) {
                    // 길이가 말이 안 되면 한 바이트 버리고 다시 맞춘다.
                    buffer = slice(buffer, 1, buffer.length);
                    continue;
                }
                int total = HEADER_LEN + declared;
                if (buffer.length < total) {
                    return frames;
                }
                int opcode = buffer[1] & 0xFF;
                byte[] payload = slice(buffer, HEADER_LEN, total);
                frames.add(new Frame(opcode, payload));
                buffer = slice(buffer, total, buffer.length);
            }
        }

        public void reset() {
            buffer = new byte[0];
        }

        private static int indexOfHeader(byte[] data) {
            for (int i = 0; i < data.length; i++) {
                if ((data[i] & 0xFF) == BC_HEADER) {
                    return i;
                }
            }
            return -1;
        }
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] out = new byte[a.length + b.length];
        System.arraycopy(a, 0, out, 0, a.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }

    private static byte[] slice(byte[] data, int from, int to) {
        if (from < 0) {
            from = 0;
        }
        if (to > data.length) {
            to = data.length;
        }
        if (to <= from) {
            return new byte[0];
        }
        byte[] out = new byte[to - from];
        System.arraycopy(data, from, out, 0, out.length);
        return out;
    }

    /** 사진 조각들을 번호 순서대로 이어 붙인다. */
    public static final class PictureAssembler {
        private static final int MAX_COUNT = 30000;

        private byte[][] chunks = new byte[256][];
        private boolean[] received = new boolean[256];
        private int count = -1;
        private int got = 0;
        private int bytes = 0;

        public PictureAssembler() {
        }

        public PictureAssembler(int expectedCount) {
            ensureCapacity(expectedCount);
        }

        private void ensureCapacity(int needed) {
            if (needed <= chunks.length) {
                return;
            }
            int size = chunks.length;
            while (size < needed) {
                size *= 2;
            }
            byte[][] bigger = new byte[size][];
            boolean[] flags = new boolean[size];
            System.arraycopy(chunks, 0, bigger, 0, chunks.length);
            System.arraycopy(received, 0, flags, 0, received.length);
            chunks = bigger;
            received = flags;
        }

        public boolean hasCount() {
            return count > 0;
        }

        public int count() {
            return count;
        }

        public int receivedCount() {
            return got;
        }

        public int byteCount() {
            return bytes;
        }

        /** 새 조각을 받는다. 처음 받은 조각이 전체 개수를 정한다. */
        public boolean accept(Frame frame) {
            if (frame == null || !frame.isPicturePacket()) {
                return false;
            }
            int total = frame.pictureCount();
            int index = frame.pictureIndex();
            if (total <= 0 || total > MAX_COUNT || index < 0 || index >= total) {
                return false;
            }
            if (count == -1) {
                count = total;
                ensureCapacity(total);
            }
            if (total != count) {
                return false;
            }
            ensureCapacity(total);
            if (received[index]) {
                return false;
            }
            byte[] data = frame.pictureData();
            chunks[index] = data;
            received[index] = true;
            got++;
            bytes += data.length;
            return true;
        }

        public boolean isComplete() {
            return count > 0 && got == count;
        }

        /** 가장 작은 아직 못 받은 번호. 다 받았으면 -1. */
        public int firstMissing() {
            if (count <= 0) {
                return -1;
            }
            for (int i = 0; i < count; i++) {
                if (!received[i]) {
                    return i;
                }
            }
            return -1;
        }

        /**
         * 아직 받지 못한 조각 번호를 앞에서부터 최대 max 개 돌려준다.
         * 전체 조각 수를 아직 모르거나 다 받았으면 빈 배열.
         */
        public int[] missingIndices(int max) {
            if (count <= 0 || max <= 0) {
                return new int[0];
            }
            int limit = Math.min(max, count);
            int[] found = new int[limit];
            int n = 0;
            for (int i = 0; i < count && n < limit; i++) {
                if (!received[i]) {
                    found[n++] = i;
                }
            }
            if (n == found.length) {
                return found;
            }
            int[] trimmed = new int[n];
            System.arraycopy(found, 0, trimmed, 0, n);
            return trimmed;
        }

        public byte[] assemble() {
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(bytes, 1024));
            for (int i = 0; i < count; i++) {
                byte[] chunk = chunks[i];
                if (chunk != null) {
                    out.write(chunk, 0, chunk.length);
                }
            }
            return out.toByteArray();
        }
    }

    /**
     * 받은 사진 바이트 앞뒤에 붙은 패딩(0x00 등)을 걷어내고, 첫 FF D8(SOI)부터
     * 마지막 FF D9(EOI)까지의 JPEG 본체만 잘라 돌려준다.
     *
     * 안경 펌웨어가 마지막 BLE 조각에 0x00 등 후행 패딩을 붙여 보내도 정상 JPEG 를
     * 살릴 수 있게 한다. SOI 나 EOI 를 찾지 못하면 들어온 배열을 그대로 돌려준다.
     */
    public static byte[] normalizeJpeg(byte[] data) {
        if (data == null) {
            return null;
        }
        int soi = -1;
        for (int i = 0; i + 1 < data.length; i++) {
            if ((data[i] & 0xFF) == 0xFF && (data[i + 1] & 0xFF) == 0xD8) {
                soi = i;
                break;
            }
        }
        if (soi < 0) {
            return data;
        }
        int eoi = -1;
        for (int i = data.length - 2; i > soi; i--) {
            if ((data[i] & 0xFF) == 0xFF && (data[i + 1] & 0xFF) == 0xD9) {
                eoi = i;
                break;
            }
        }
        if (eoi < 0) {
            return data;
        }
        if (soi == 0 && eoi + 2 == data.length) {
            return data;
        }
        byte[] out = new byte[eoi + 2 - soi];
        System.arraycopy(data, soi, out, 0, out.length);
        return out;
    }

    /** 사진 한 장으로 볼 수 있는지(SOI/EOI). 앞뒤 패딩은 무시한다. */
    public static boolean looksLikeJpeg(byte[] data) {
        byte[] normalized = normalizeJpeg(data);
        if (normalized == null || normalized.length < 4) {
            return false;
        }
        return (normalized[0] & 0xFF) == 0xFF && (normalized[1] & 0xFF) == 0xD8
                && (normalized[normalized.length - 2] & 0xFF) == 0xFF
                && (normalized[normalized.length - 1] & 0xFF) == 0xD9;
    }
}
