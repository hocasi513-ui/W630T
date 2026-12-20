package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/**
 * 0.9.18 — 찍어서 묻기 BLE 타이밍 v0.9.15 원복 검증(GlassesCamera).
 *
 * <ul>
 *   <li>촬영 대기 PHOTO_READY_WAIT_MS 4,000ms — v0.9.15 안정 값으로 원복</li>
 *   <li>화질·촬영 명령 간격 QUALITY_SETTLE_MS 250ms — v0.9.15 안정 값으로 원복</li>
 *   <li>정지 판정 TRANSFER_STALL_MS 3,000ms — v0.9.15 안정 값으로 원복</li>
 *   <li>BLE 조각 파이프라인 창 AHEAD 4 유지</li>
 *   <li>카메라 상태 보고(0x41)로는 4초 전에 조기 종료하지 않는다(로그만 하고 계속 대기)</li>
 *   <li>사진 조각(0xFD)은 대기 없이 바로, 거절(03)은 즉시 처리</li>
 *   <li>v0.8.7 안정성 한도(재시도 12회·직접 재요청 4개·빈 세션 12회)는 그대로다</li>
 * </ul>
 */
public class GlassesCameraSpeedTest {

    // ---- 작은(작업 스레드) 판단은 순수 자바라 기기 없이 검증한다 ----

    private static HeyCyanProtocol.Frame picturePacket() {
        return new HeyCyanProtocol.Frame(HeyCyanProtocol.CMD_PICTURE,
                new byte[] {0x01, 33, 0, 0, 0, 10, 20});
    }

    private static HeyCyanProtocol.Frame cameraReport() {
        return new HeyCyanProtocol.Frame(HeyCyanProtocol.CMD_CAMERA,
                new byte[] {0x02, 0x01, 0x01});
    }

    private static HeyCyanProtocol.Frame refusal() {
        return new HeyCyanProtocol.Frame(HeyCyanProtocol.CMD_CAMERA, new byte[] {0x03});
    }

    // ---- 1. v0.9.15 안정 타이밍 상수 ----

    @Test
    public void photoReadyWaitIsRestoredToFourSeconds() {
        assertEquals(4_000L, GlassesCamera.PHOTO_READY_WAIT_MS);
    }

    @Test
    public void qualityToShutterGapIsRestoredTo250ms() {
        assertEquals(250L, GlassesCamera.QUALITY_SETTLE_MS);
    }

    @Test
    public void transferStallIsRestoredTo3000msAndPipelineAheadIs4() {
        assertEquals(3_000L, GlassesCamera.TRANSFER_STALL_MS);
        assertEquals(4, GlassesCamera.AHEAD);
    }

    @Test
    public void stabilityLimitsAreUnchanged() {
        assertEquals("v0.8.7 재시도 상한 유지", 12, GlassesCamera.Recovery.MAX_RECOVERIES);
        assertEquals("한 번에 직접 재요청 4개 유지", 4, GlassesCamera.Recovery.MAX_DIRECT_REREQUESTS);
        assertEquals("빈 세션 재시도 12회 유지", 12, GlassesCamera.MAX_EMPTY_SESSIONS);
    }

    // ---- 2. AHEAD 파이프라인 창 ----

    @Test
    public void pipelineWindowRequestsFourChunksAhead() {
        // 0번을 받은 뒤 1..4번(4개)을 미리 요청한다.
        assertEquals(4, GlassesCamera.windowEnd(0, 33, true));
        // 4번까지 받으면 5..8번.
        assertEquals(8, GlassesCamera.windowEnd(4, 33, true));
        // 8번까지 받으면 9..12번.
        assertEquals(12, GlassesCamera.windowEnd(8, 33, true));
    }

    @Test
    public void pipelineWindowDoesNotGoPastKnownCount() {
        assertEquals(4, GlassesCamera.windowEnd(0, 5, true));
        assertEquals(2, GlassesCamera.windowEnd(0, 3, true));
        assertEquals(0, GlassesCamera.windowEnd(0, 1, true));
    }

    @Test
    public void pipelineWindowUsesAheadWhenCountIsUnknown() {
        assertEquals(4, GlassesCamera.windowEnd(0, 0, false));
        assertEquals(8, GlassesCamera.windowEnd(4, 0, false));
        assertEquals(11, GlassesCamera.windowEnd(7, 0, false));
    }

    // ---- 3. 촬영 뒤 사진 준비 신호 대기 (ReadyWait, 4,000ms) ----

    @Test
    public void readyWaitEndsAfter4000msNot800ms() {
        long t0 = 10_000L;
        GlassesCamera.ReadyWait wait = new GlassesCamera.ReadyWait(t0);
        assertEquals(4_000L, wait.remainingMs(t0));
        assertEquals(250L, wait.pollWaitMs(t0));
        assertEquals(GlassesCamera.ReadyWait.WAIT, wait.onFrame(null, t0 + 2_000L));
        assertEquals(2_000L, wait.remainingMs(t0 + 2_000L));
        assertEquals(250L, wait.pollWaitMs(t0 + 2_000L));
        assertEquals(GlassesCamera.ReadyWait.WAIT, wait.onFrame(null, t0 + 3_999L));
        assertEquals(1L, wait.remainingMs(t0 + 3_999L));
        assertEquals(1L, wait.pollWaitMs(t0 + 3_999L));
        assertEquals(0L, wait.pollWaitMs(t0 + 4_000L));
        assertEquals(GlassesCamera.ReadyWait.DONE, wait.onFrame(null, t0 + 4_000L));
    }

    @Test
    public void picturePacketReturnsRightAway() {
        GlassesCamera.ReadyWait wait = new GlassesCamera.ReadyWait(0L);
        assertEquals(GlassesCamera.ReadyWait.PICTURE, wait.onFrame(picturePacket(), 10L));
    }

    @Test
    public void refusalReturnsImmediately() {
        GlassesCamera.ReadyWait wait = new GlassesCamera.ReadyWait(0L);
        assertEquals(GlassesCamera.ReadyWait.REFUSAL, wait.onFrame(refusal(), 10L));
    }

    @Test
    public void cameraReportDoesNotShortenWait() {
        long t0 = 10_000L;
        GlassesCamera.ReadyWait wait = new GlassesCamera.ReadyWait(t0);
        // v0.9.15처럼 카메라 보고(0x41)는 로그만 하고 계속 기다린다.
        assertEquals(GlassesCamera.ReadyWait.WAIT, wait.onFrame(cameraReport(), t0 + 20L));
        assertEquals(3_980L, wait.remainingMs(t0 + 20L));
        // 보고가 온 뒤 150ms(0.9.16~0.9.17의 조기 종료 시점)에도 아직 WAIT다.
        assertEquals(GlassesCamera.ReadyWait.WAIT, wait.onFrame(null, t0 + 170L));
        assertEquals(3_830L, wait.remainingMs(t0 + 170L));
        // 4초 한도가 아니라 그 전에 끝나지 않는다.
        assertEquals(GlassesCamera.ReadyWait.WAIT, wait.onFrame(null, t0 + 3_999L));
        assertEquals(GlassesCamera.ReadyWait.DONE, wait.onFrame(null, t0 + 4_000L));
    }

    @Test
    public void repeatedCameraReportsDoNotShortenOrExtendWait() {
        long t0 = 10_000L;
        GlassesCamera.ReadyWait wait = new GlassesCamera.ReadyWait(t0);
        assertEquals(GlassesCamera.ReadyWait.WAIT, wait.onFrame(cameraReport(), t0 + 20L));
        assertEquals(GlassesCamera.ReadyWait.WAIT, wait.onFrame(cameraReport(), t0 + 1_000L));
        assertEquals(3_000L, wait.remainingMs(t0 + 1_000L));
        assertEquals(GlassesCamera.ReadyWait.DONE, wait.onFrame(null, t0 + 4_000L));
    }

    @Test
    public void cameraReportThenPictureStillReturnsPicture() {
        long t0 = 10_000L;
        GlassesCamera.ReadyWait wait = new GlassesCamera.ReadyWait(t0);
        assertEquals(GlassesCamera.ReadyWait.WAIT, wait.onFrame(cameraReport(), t0 + 20L));
        assertEquals(GlassesCamera.ReadyWait.PICTURE, wait.onFrame(picturePacket(), t0 + 2_500L));
    }
}
