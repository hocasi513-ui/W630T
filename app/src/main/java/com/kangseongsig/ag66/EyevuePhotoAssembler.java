package com.kangseongsig.ag66;

import java.util.ArrayList;
import java.util.List;
import java.util.function.LongSupplier;

/**
 * AA15 AI 사진 스트림을 조각 주소별로 다시 맞추는 조립기.
 *
 * <p>CyanBridge(com.fersaiyan.cyanbridge.shared.devices.eyevue.EyevuePhotoAssembler, Apache-2.0)의
 * Kotlin 구현을 Java 로 이식했다.
 *
 * <p>프레임: {@code 52 58 | len BE16 (payload + 2) | cmd | payload | sum(cmd + payload) | 58 52}.
 * 0x97 은 {@code {size BE32, type}} 를 알리고, 0x98 은 {@code {addr BE32, data}} 를 496바이트
 * 조각으로 싣고, 0x99 {@code {00}} 가 전송 끝이다. 안경은 각 프레임을 한 번만 보내고 놓친 조각은
 * 다시 보내지 않으므로 시작/끝 프레임이 없어도 조각 주소와 JPEG 끝 표시(FF D9)로 완성을 판단한다.
 * 전송이 멈추면 {@link #INACTIVITY_TIMEOUT_MS}, 시작 프레임이 없으면 {@link #START_TIMEOUT_MS},
 * 전체는 {@link #hardCapMs(int)} 안에 끝낸다. 불완전한 사진도 비어 있지 않으면 넘겨주고
 * {@link EyevuePhotoResult#hasGap()} 로 표시한다.
 */
public final class EyevuePhotoAssembler {

    public static final int CHUNK_BYTES = 496;
    public static final long START_TIMEOUT_MS = 4_000L;
    public static final long INACTIVITY_TIMEOUT_MS = 1_500L;
    public static final long HARD_CAP_BASE_MS = 3_000L;
    public static final long HARD_CAP_BYTES_PER_SECOND = 1_500L;
    /** 기본 최대 사진 크기 4MB. */
    public static final int DEFAULT_MAX_IMAGE_BYTES = 4 * 1024 * 1024;

    private static final byte MARK_R = 0x52;
    private static final byte MARK_X = 0x58;

    private enum State {IDLE, ARMED, RECEIVING}

    private final int maxImageBytes;
    private final LongSupplier clock;

    private State state = State.IDLE;
    private long armedAt;
    private long startedAt;
    private long lastFrameAt;
    private Integer announced;
    /** 시작 프레임을 놓쳤을 때 짧은 마지막 조각(FF D9 로 끝남)으로 추정한 크기. */
    private Integer inferredSize;
    private byte[] buffer = new byte[0];
    private boolean[] received = new boolean[0];
    private int extent;
    private int receivedBytes;

    public EyevuePhotoAssembler() {
        this(DEFAULT_MAX_IMAGE_BYTES, android.os.SystemClock::elapsedRealtime);
    }

    public EyevuePhotoAssembler(int maxImageBytes, LongSupplier clock) {
        this.maxImageBytes = maxImageBytes;
        this.clock = clock;
    }

    /** 조각 전송을 시작할 시각. {@code 3 s + size / 1500 B/s}. */
    public static long hardCapMs(int size) {
        return HARD_CAP_BASE_MS + size * 1_000L / HARD_CAP_BYTES_PER_SECOND;
    }

    /** 사진 명령을 보냈거나 받는 중인지. */
    public synchronized boolean isActive() {
        return state != State.IDLE;
    }

    /** 0x97 이 오거나(또는 시작 프레임을 놓친 0x98) 사진 조각이 들어오는 중인지. */
    public synchronized boolean isReceiving() {
        return state == State.RECEIVING;
    }

    /** 사진 명령을 보냈다: {@link #START_TIMEOUT_MS} 안에 AA15 프레임이 와야 한다. */
    public synchronized void arm() {
        clear();
        state = State.ARMED;
        armedAt = clock.getAsLong();
    }

    /** AA15 알림 하나를 넣는다. 이 프레임으로 전송이 끝나면 결과를, 아니면 null 을 돌려준다. */
    public synchronized EyevuePhotoResult append(byte[] packet) {
        long now = clock.getAsLong();
        if (state == State.RECEIVING) {
            lastFrameAt = now;
        }
        EyevueProtocol.Frame frame = parseFrame(packet);
        if (frame == null) {
            return null;
        }
        switch (frame.commandId) {
            case EyevueProtocol.CMD_RECEIVE_PHOTO_DATA_START: {
                Integer size = frame.payload.length >= 4 ? u32(frame.payload, 0) : null;
                if (size == null || size < 2 || size > maxImageBytes) {
                    return null;
                }
                clear();
                begin(now);
                announced = size;
                allocate(size);
                return null;
            }
            case EyevueProtocol.CMD_RECEIVE_PHOTO_DATA: {
                if (frame.payload.length <= 4) {
                    return null;
                }
                if (state != State.RECEIVING) {
                    begin(now); // 시작 프레임을 놓쳤다.
                }
                placeChunk(u32(frame.payload, 0), frame.payload);
                if (isComplete()) {
                    return finish(EyevuePhotoResult.EndReason.COMPLETE, now);
                }
                return null;
            }
            case EyevueProtocol.CMD_RECEIVE_PHOTO_DATA_END:
                if (state == State.IDLE) {
                    return null;
                }
                return finish(EyevuePhotoResult.EndReason.END_FRAME, now);
            default:
                return null;
        }
    }

    /** 시작·무응답·크기 비례 제한 시간을 적용한다. 시간이 다 됐으면 결과를 돌려준다. */
    public synchronized EyevuePhotoResult expire() {
        long now = clock.getAsLong();
        switch (state) {
            case IDLE:
                return null;
            case ARMED:
                if (now - armedAt >= START_TIMEOUT_MS) {
                    return finish(EyevuePhotoResult.EndReason.NO_START, now);
                }
                return null;
            case RECEIVING:
            default:
                if (now - lastFrameAt >= INACTIVITY_TIMEOUT_MS) {
                    return finish(EyevuePhotoResult.EndReason.INACTIVITY, now);
                }
                if (now - startedAt >= hardCapMs(expectedSize())) {
                    return finish(EyevuePhotoResult.EndReason.HARD_CAP, now);
                }
                return null;
        }
    }

    /** 다음에 {@link #expire()} 를 불러야 할 시각(clock 기준). 진행 중이 아니면 null. */
    public synchronized Long nextDeadline() {
        switch (state) {
            case IDLE:
                return null;
            case ARMED:
                return armedAt + START_TIMEOUT_MS;
            default:
                return Math.min(lastFrameAt + INACTIVITY_TIMEOUT_MS,
                        startedAt + hardCapMs(expectedSize()));
        }
    }

    public synchronized void reset() {
        clear();
        state = State.IDLE;
    }

    private void begin(long now) {
        state = State.RECEIVING;
        startedAt = now;
        lastFrameAt = now;
    }

    /** 0x98 페이로드 {@code {addr BE32, data}} 를 확인하고 저장한다. 중복·어긋난 조각은 버린다. */
    private void placeChunk(int address, byte[] payload) {
        int length = payload.length - 4;
        if (address < 0 || address % CHUNK_BYTES != 0 || length > CHUNK_BYTES) {
            return;
        }
        Integer size = announced != null ? announced : inferredSize;
        if (size != null) {
            if (address >= size || length != Math.min(CHUNK_BYTES, size - address)) {
                return;
            }
        } else if ((long) address + length > maxImageBytes) {
            return;
        }
        int index = address / CHUNK_BYTES;
        if (size == null) {
            allocate(address + length);
        }
        if (received[index]) {
            return;
        }
        System.arraycopy(payload, 4, buffer, address, length);
        received[index] = true;
        receivedBytes += length;
        extent = Math.max(extent, address + length);
        // 마지막 조각만 짧다: 시작 프레임을 놓쳤을 때 이것이 크기를 정한다.
        if (size == null && length < CHUNK_BYTES && extent == address + length
                && endsWithEoi(buffer, extent)) {
            inferredSize = extent;
        }
    }

    private void allocate(int size) {
        if (size <= buffer.length) {
            return;
        }
        byte[] nextBuffer = new byte[size];
        System.arraycopy(buffer, 0, nextBuffer, 0, buffer.length);
        buffer = nextBuffer;
        boolean[] nextReceived = new boolean[(size + CHUNK_BYTES - 1) / CHUNK_BYTES];
        System.arraycopy(received, 0, nextReceived, 0, Math.min(received.length, nextReceived.length));
        received = nextReceived;
    }

    private boolean isComplete() {
        Integer size = announced != null ? announced : inferredSize;
        if (size == null) {
            return false;
        }
        int chunks = (size + CHUNK_BYTES - 1) / CHUNK_BYTES;
        for (int i = 0; i < chunks; i++) {
            if (i >= received.length || !received[i]) {
                return false;
            }
        }
        return endsWithEoi(buffer, size);
    }

    private int expectedSize() {
        if (announced != null) {
            return announced;
        }
        if (inferredSize != null) {
            return inferredSize;
        }
        return extent;
    }

    private EyevuePhotoResult finish(EyevuePhotoResult.EndReason reason, long now) {
        Integer sizeOrNull = announced != null ? announced : inferredSize;
        int size = sizeOrNull != null ? sizeOrNull : extent;
        int chunks = (size + CHUNK_BYTES - 1) / CHUNK_BYTES;
        byte[] image = null;
        if (receivedBytes > 0 && size > 0) {
            image = new byte[size];
            System.arraycopy(buffer, 0, image, 0, Math.min(size, buffer.length));
        }
        List<Integer> missing = new ArrayList<>();
        for (int i = 0; i < chunks; i++) {
            if (i >= received.length || !received[i]) {
                missing.add(i * CHUNK_BYTES);
            }
        }
        EyevuePhotoResult result = new EyevuePhotoResult(
                image,
                announced,
                size,
                receivedBytes,
                missing,
                image != null && endsWithEoi(image, size),
                reason,
                now - (state == State.ARMED ? armedAt : startedAt));
        clear();
        state = State.IDLE;
        return result;
    }

    private void clear() {
        announced = null;
        inferredSize = null;
        buffer = new byte[0];
        received = new boolean[0];
        extent = 0;
        receivedBytes = 0;
    }

    private static boolean endsWithEoi(byte[] bytes, int end) {
        return end >= 2 && end <= bytes.length
                && bytes[end - 2] == (byte) 0xFF && bytes[end - 1] == (byte) 0xD9;
    }

    private static int u32(byte[] bytes, int offset) {
        return ((bytes[offset] & 0xFF) << 24) | ((bytes[offset + 1] & 0xFF) << 16)
                | ((bytes[offset + 2] & 0xFF) << 8) | (bytes[offset + 3] & 0xFF);
    }

    /** AA15 프레임 하나를 해석한다. 머리표·길이·체크섬이 안 맞으면 null. */
    public static EyevueProtocol.Frame parseFrame(byte[] packet) {
        if (packet == null || packet.length < 8 || packet[0] != MARK_R || packet[1] != MARK_X) {
            return null;
        }
        int length = ((packet[2] & 0xFF) << 8) | (packet[3] & 0xFF);
        if (length < 2 || packet.length != length + 6) {
            return null;
        }
        if (packet[packet.length - 2] != MARK_X || packet[packet.length - 1] != MARK_R) {
            return null;
        }
        int command = packet[4] & 0xFF;
        byte[] payload = new byte[packet.length - 8];
        System.arraycopy(packet, 5, payload, 0, payload.length);
        int expected = EyevueProtocol.crc(command, payload);
        int actual = packet[packet.length - 3] & 0xFF;
        if (expected != actual) {
            return null;
        }
        return new EyevueProtocol.Frame(command, payload);
    }

    /** AA15 프레임을 만든다(시험·도구용). */
    public static byte[] buildFrame(int commandId, byte[] payload) {
        byte[] body = payload == null ? new byte[0] : payload;
        int length = body.length + 2;
        byte[] packet = new byte[8 + body.length];
        packet[0] = MARK_R;
        packet[1] = MARK_X;
        packet[2] = (byte) ((length >> 8) & 0xFF);
        packet[3] = (byte) (length & 0xFF);
        packet[4] = (byte) commandId;
        System.arraycopy(body, 0, packet, 5, body.length);
        packet[5 + body.length] = (byte) EyevueProtocol.crc(commandId, body);
        packet[6 + body.length] = MARK_X;
        packet[7 + body.length] = MARK_R;
        return packet;
    }
}
