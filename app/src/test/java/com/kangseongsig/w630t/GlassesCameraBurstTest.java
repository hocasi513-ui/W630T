package com.kangseongsig.w630t;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

/**
 * 0.9.19 — Prism Pro(1.0.0.24) 분석에서 확인한 빠른 안경 사진 촬영·전송 프로토콜 이식 검증.
 *
 * <ul>
 *   <li>{@code 0x73} type {@code 0x02} 사진 준비 알림과 버스트 플래그(payload[5] == 1) 파싱</li>
 *   <li>버스트 전체 요청 프레임 {@code 0xFD {01, FF, FF, 01, 00}} 바이트(Prism Pro s5.p.M(65535))</li>
 *   <li>ReadyWait: 사진 준비 알림이 오면 즉시 PHOTO_READY, 없으면 4초 폴백 DONE</li>
 *   <li>QualityState: 같은 화질이면 화질 명령 생략, 바뀌거나 재연결이면 다시 전송</li>
 *   <li>GlassesBle: write 조각 244바이트 캡 · 응답형 write 콜백 대기 시간</li>
 * </ul>
 */
public class GlassesCameraBurstTest {

    // ---- 도우미 ----

    /** 안경이 보내는 0x73(type 0x02) 사진 준비 알림 프레임(프레임 바이트 그대로). */
    private static byte[] photoReadyFrame(boolean burst) {
        byte[] payload = new byte[6];
        payload[0] = 0x02;
        payload[5] = (byte) (burst ? 1 : 0);
        return HeyCyanProtocol.frame(HeyCyanProtocol.CMD_DEVICE_NOTIFY, payload);
    }

    private static HeyCyanProtocol.Frame parseSingle(byte[] frameBytes) {
        List<HeyCyanProtocol.Frame> frames = new HeyCyanProtocol.FrameReader().feed(frameBytes);
        assertEquals("프레임 하나로 파싱", 1, frames.size());
        return frames.get(0);
    }

    // ---- 1. 0x73 type 0x02 사진 준비 알림 + 버스트 플래그 파싱 ----

    @Test
    public void photoReadyReportWithoutBurstFlagParses() {
        HeyCyanProtocol.Frame frame = parseSingle(photoReadyFrame(false));
        assertEquals(HeyCyanProtocol.CMD_DEVICE_NOTIFY, frame.opcode);
        assertTrue("0x73 type 0x02 는 사진 준비 알림", frame.isPhotoReadyReport());
        assertFalse("payload[5] == 0 이면 일반 모드", frame.isPhotoBurstMode());
    }

    @Test
    public void photoReadyReportWithBurstFlagParses() {
        HeyCyanProtocol.Frame frame = parseSingle(photoReadyFrame(true));
        assertTrue(frame.isPhotoReadyReport());
        assertTrue("payload[5] == 1 이면 버스트(연속 푸시) 모드", frame.isPhotoBurstMode());
    }

    @Test
    public void burstFlagNeedsSixPayloadBytes() {
        // payload 길이 1~5 이면 사진 준비는 맞아도 버스트 플래그는 없다.
        HeyCyanProtocol.Frame onlyType = new HeyCyanProtocol.Frame(HeyCyanProtocol.CMD_DEVICE_NOTIFY,
                new byte[] {0x02});
        assertTrue(onlyType.isPhotoReadyReport());
        assertFalse(onlyType.isPhotoBurstMode());

        HeyCyanProtocol.Frame fiveBytes = new HeyCyanProtocol.Frame(HeyCyanProtocol.CMD_DEVICE_NOTIFY,
                new byte[] {0x02, 0x00, 0x00, 0x00, 0x01});
        assertTrue(fiveBytes.isPhotoReadyReport());
        assertFalse("payload[5] 이 없으면 버스트 아님", fiveBytes.isPhotoBurstMode());
    }

    @Test
    public void burstFlagOtherThanOneIsNotBurst() {
        HeyCyanProtocol.Frame frame = new HeyCyanProtocol.Frame(HeyCyanProtocol.CMD_DEVICE_NOTIFY,
                new byte[] {0x02, 0x00, 0x00, 0x00, 0x00, 0x02});
        assertTrue(frame.isPhotoReadyReport());
        assertFalse("payload[5] == 1 일 때만 버스트", frame.isPhotoBurstMode());
    }

    @Test
    public void otherNotifyTypesAreNotPhotoReady() {
        // 0x73 type 8 (Wi-Fi IP), type 0x0B (온도) 등은 사진 준비가 아니다.
        HeyCyanProtocol.Frame ip = new HeyCyanProtocol.Frame(HeyCyanProtocol.CMD_DEVICE_NOTIFY,
                new byte[] {0x08, (byte) 192, (byte) 168, 31, 1});
        assertFalse(ip.isPhotoReadyReport());
        assertFalse(ip.isPhotoBurstMode());

        HeyCyanProtocol.Frame temperature = new HeyCyanProtocol.Frame(HeyCyanProtocol.CMD_DEVICE_NOTIFY,
                new byte[] {0x0B, 33});
        assertFalse(temperature.isPhotoReadyReport());

        // 사진 조각(0xFD)이나 카메라 보고(0x41)도 아니다.
        assertFalse(new HeyCyanProtocol.Frame(HeyCyanProtocol.CMD_PICTURE,
                new byte[] {0x02, 0, 0, 0, 0, 1}).isPhotoReadyReport());
        assertFalse(new HeyCyanProtocol.Frame(HeyCyanProtocol.CMD_CAMERA,
                new byte[] {0x02, 0, 0, 0, 0, 1}).isPhotoReadyReport());
    }

    @Test
    public void nullOrEmptyPayloadIsNotPhotoReady() {
        assertFalse(new HeyCyanProtocol.Frame(HeyCyanProtocol.CMD_DEVICE_NOTIFY, null)
                .isPhotoReadyReport());
        assertFalse(new HeyCyanProtocol.Frame(HeyCyanProtocol.CMD_DEVICE_NOTIFY, new byte[0])
                .isPhotoReadyReport());
    }

    // ---- 2. 버스트 전체 요청 프레임 {01, FF, FF, 01, 00} ----

    @Test
    public void burstRequestFrameMatchesPrismProBytes() {
        byte[] expected = new byte[] {
                (byte) 0xBC, (byte) 0xFD, 0x05, 0x00, 0x18, 0x74,
                0x01, (byte) 0xFF, (byte) 0xFF, 0x01, 0x00};
        assertArrayEquals("Prism Pro s5.p.M(65535) 와 같은 프레임", expected,
                HeyCyanProtocol.requestAllPictureBurstFrame());
    }

    @Test
    public void burstRequestFrameIsPictureOpcodeWithFiveBytePayload() {
        byte[] burst = HeyCyanProtocol.requestAllPictureBurstFrame();
        assertEquals(11, burst.length);
        assertEquals(HeyCyanProtocol.BC_HEADER, burst[0] & 0xFF);
        assertEquals(HeyCyanProtocol.CMD_PICTURE, burst[1] & 0xFF);
        assertEquals("payload 길이 5", 5, HeyCyanProtocol.u16(burst, 2));
        assertEquals("CRC16-MODBUS(payload)", HeyCyanProtocol.crc16(
                new byte[] {0x01, (byte) 0xFF, (byte) 0xFF, 0x01, 0x00}), HeyCyanProtocol.u16(burst, 4));

        HeyCyanProtocol.Frame parsed = parseSingle(burst);
        assertEquals(HeyCyanProtocol.CMD_PICTURE, parsed.opcode);
        assertArrayEquals(new byte[] {0x01, (byte) 0xFF, (byte) 0xFF, 0x01, 0x00}, parsed.payload);
        // 낱개 요청({01, idxLo, idxHi})과는 다른 5바이트 버스트 요청이다.
        byte[] single = HeyCyanProtocol.pictureRequestFrame(0);
        assertEquals(9, single.length);
        assertFalse(java.util.Arrays.equals(single, burst));
    }

    // ---- 3. ReadyWait: PHOTO_READY 즉시 통과, 미수신 시 4초 폴백 ----

    @Test
    public void readyWaitReturnsPhotoReadyImmediately() {
        long t0 = 10_000L;
        GlassesCamera.ReadyWait wait = new GlassesCamera.ReadyWait(t0);
        HeyCyanProtocol.Frame ready = parseSingle(photoReadyFrame(false));

        // 촬영 명령 뒤 50ms 만에 사진 준비 알림 → 4초를 기다리지 않고 바로 PHOTO_READY.
        assertEquals(GlassesCamera.ReadyWait.PHOTO_READY, wait.onFrame(ready, t0 + 50L));
        assertEquals("4초 한도는 그대로 남아 있다", 3_950L, wait.remainingMs(t0 + 50L));
    }

    @Test
    public void readyWaitPhotoReadyCarriesBurstFlag() {
        long t0 = 10_000L;
        GlassesCamera.ReadyWait wait = new GlassesCamera.ReadyWait(t0);
        HeyCyanProtocol.Frame burst = parseSingle(photoReadyFrame(true));

        assertEquals(GlassesCamera.ReadyWait.PHOTO_READY, wait.onFrame(burst, t0 + 20L));
        assertTrue("이 프레임의 버스트 플래그로 download(burstMode) 가 갈린다", burst.isPhotoBurstMode());
    }

    @Test
    public void readyWaitOtherNotifyDoesNotTriggerAndFallsBackAtFourSeconds() {
        long t0 = 10_000L;
        GlassesCamera.ReadyWait wait = new GlassesCamera.ReadyWait(t0);
        HeyCyanProtocol.Frame ip = new HeyCyanProtocol.Frame(HeyCyanProtocol.CMD_DEVICE_NOTIFY,
                new byte[] {0x08, (byte) 192, (byte) 168, 31, 1});

        // 다른 0x73 알림은 사진 준비가 아니다: 계속 기다린다.
        assertEquals(GlassesCamera.ReadyWait.WAIT, wait.onFrame(ip, t0 + 100L));
        assertEquals(GlassesCamera.ReadyWait.WAIT, wait.onFrame(null, t0 + 3_999L));
        // 0x73 type 0x02 가 끝내 오지 않으면 4,000ms 에 DONE(안전 폴백).
        assertEquals(GlassesCamera.ReadyWait.DONE, wait.onFrame(null, t0 + 4_000L));
    }

    @Test
    public void readyWaitAfterCameraReportStillAcceptsPhotoReady() {
        long t0 = 10_000L;
        GlassesCamera.ReadyWait wait = new GlassesCamera.ReadyWait(t0);
        HeyCyanProtocol.Frame report = new HeyCyanProtocol.Frame(HeyCyanProtocol.CMD_CAMERA,
                new byte[] {0x02, 0x01, 0x01});
        assertEquals(GlassesCamera.ReadyWait.WAIT, wait.onFrame(report, t0 + 30L));
        assertEquals(GlassesCamera.ReadyWait.PHOTO_READY,
                wait.onFrame(parseSingle(photoReadyFrame(true)), t0 + 400L));
    }

    // ---- 4. 화질 명령 중복 생략 (QualityState) ----

    @Test
    public void qualityCommandIsSkippedWhenSameQualityWasApplied() {
        GlassesCamera.QualityState state = new GlassesCamera.QualityState();
        assertTrue("처음 촬영에는 화질 명령을 보낸다", state.needsSend(4));
        state.markApplied(4);
        assertEquals(4, state.applied());
        assertFalse("같은 화질이면 두 번째 촬영에서 화질 명령을 생략한다", state.needsSend(4));
        assertFalse(state.needsSend(4));
    }

    @Test
    public void qualityCommandIsSentAgainWhenQualityChanges() {
        GlassesCamera.QualityState state = new GlassesCamera.QualityState();
        state.markApplied(4);
        assertTrue("화질이 바뀌면 다시 보낸다", state.needsSend(3));
        state.markApplied(3);
        assertFalse(state.needsSend(3));
        assertTrue(state.needsSend(4));
    }

    @Test
    public void qualityCommandIsSentAgainAfterReconnect() {
        GlassesCamera.QualityState state = new GlassesCamera.QualityState();
        state.markApplied(4);
        assertFalse(state.needsSend(4));
        state.reset();
        assertEquals("연결이 끊기면 기억을 지운다", -1, state.applied());
        assertTrue("다시 붙으면 화질 명령을 다시 보낸다", state.needsSend(4));
    }

    @Test
    public void qualityValueIsClampedToZeroThroughFive() {
        GlassesCamera.QualityState state = new GlassesCamera.QualityState();
        state.markApplied(9);
        assertEquals(5, state.applied());
        state.markApplied(-3);
        assertEquals(0, state.applied());
    }

    // ---- 5. GlassesBle: 244바이트 write 캡과 응답형 write 콜백 대기 ----

    @Test
    public void bleWriteChunkIsCappedAt244Bytes() {
        assertEquals(244, GlassesBle.WRITE_CHUNK_MAX);
        assertEquals("MTU 517 이어도 244바이트까지만", 244, GlassesBle.chunkSizeForMtu(517));
        assertEquals(244, GlassesBle.chunkSizeForMtu(247));
        assertEquals("MTU-3 이 244보다 작으면 그만큼", 182, GlassesBle.chunkSizeForMtu(185));
        assertEquals("최소 20바이트", 20, GlassesBle.chunkSizeForMtu(23));
        assertEquals(20, GlassesBle.chunkSizeForMtu(0));
    }

    @Test
    public void bleWriteWaitsForResponseCallbackUpToFiveSeconds() {
        assertEquals("Prism Pro 와 같은 5초 콜백 타임아웃", 5_000L,
                GlassesBle.WRITE_CALLBACK_TIMEOUT_MS);
    }
}
