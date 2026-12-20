package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * 0.9.16 — 찍어서 묻기 속도 개선(GlassesCamera) 검증.
 *
 * <ul>
 *   <li>촬영 명령 뒤 헛대기 4초 → 800ms, 화질·촬영 명령 간격 250ms → 100ms</li>
 *   <li>카메라 상태 보고(0x41)가 오면 로그 뒤 150ms 안에 download()로 넘어간다</li>
 *   <li>거절(03)은 즉시, 사진 조각(0xFD)은 대기 없이 바로 받는다</li>
 *   <li>v0.9.17: BLE 조각 파이프라인 창 AHEAD 8 → 4 복구(W630T 수신 버퍼 넘침 대응),
 *       TRANSFER_STALL_MS 2.5초</li>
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

    // ---- 1. 속도 상수 ----

    @Test
    public void photoReadyWaitIsShortenedFromFourSecondsTo800msOrLess() {
        assertTrue("PHOTO_READY_WAIT_MS <= 800 (실제 " + GlassesCamera.PHOTO_READY_WAIT_MS + ")",
                GlassesCamera.PHOTO_READY_WAIT_MS <= 800L);
        assertEquals(800L, GlassesCamera.PHOTO_READY_WAIT_MS);
    }

    @Test
    public void qualityToShutterGapIs100ms() {
        assertEquals(100L, GlassesCamera.QUALITY_SETTLE_MS);
    }

    @Test
    public void cameraReportGraceIsWithin150ms() {
        assertTrue(GlassesCamera.CAMERA_REPORT_GRACE_MS > 0);
        assertTrue("CAMERA_REPORT_GRACE_MS <= 150", GlassesCamera.CAMERA_REPORT_GRACE_MS <= 150L);
        assertEquals(150L, GlassesCamera.CAMERA_REPORT_GRACE_MS);
    }

    @Test
    public void transferStallIs2500msAndPipelineAheadIs4() {
        assertEquals(2_500L, GlassesCamera.TRANSFER_STALL_MS);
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

    // ---- 3. 촬영 뒤 사진 준비 신호 대기 (ReadyWait) ----

    @Test
    public void readyWaitEndsAfter800msNotFourSeconds() {
        long t0 = 10_000L;
        GlassesCamera.ReadyWait wait = new GlassesCamera.ReadyWait(t0);
        assertEquals(800L, wait.remainingMs(t0));
        assertEquals(250L, wait.pollWaitMs(t0));
        assertEquals(GlassesCamera.ReadyWait.WAIT, wait.onFrame(null, t0 + 799L));
        assertEquals(1L, wait.remainingMs(t0 + 799L));
        assertEquals(1L, wait.pollWaitMs(t0 + 799L));
        assertEquals(0L, wait.pollWaitMs(t0 + 800L));
        assertEquals(GlassesCamera.ReadyWait.DONE, wait.onFrame(null, t0 + 800L));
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
    public void cameraReportShortensWaitTo150ms() {
        long t0 = 10_000L;
        GlassesCamera.ReadyWait wait = new GlassesCamera.ReadyWait(t0);
        assertEquals(GlassesCamera.ReadyWait.WAIT, wait.onFrame(cameraReport(), t0 + 20L));
        assertEquals(150L, wait.remainingMs(t0 + 20L));
        assertEquals(150L, wait.pollWaitMs(t0 + 20L));
        assertEquals(GlassesCamera.ReadyWait.WAIT, wait.onFrame(null, t0 + 169L));
        assertEquals(1L, wait.remainingMs(t0 + 169L));
        assertEquals(GlassesCamera.ReadyWait.DONE, wait.onFrame(null, t0 + 170L));
    }

    @Test
    public void cameraReportThenPictureStillReturnsPicture() {
        long t0 = 10_000L;
        GlassesCamera.ReadyWait wait = new GlassesCamera.ReadyWait(t0);
        assertEquals(GlassesCamera.ReadyWait.WAIT, wait.onFrame(cameraReport(), t0 + 20L));
        assertEquals(GlassesCamera.ReadyWait.PICTURE, wait.onFrame(picturePacket(), t0 + 60L));
    }

    @Test
    public void cameraReportGraceNeverExtendsPast800msDeadline() {
        long t0 = 10_000L;
        GlassesCamera.ReadyWait wait = new GlassesCamera.ReadyWait(t0);
        // 790ms 에 카메라 보고가 와도 전체 한도(800ms)에서 끝난다.
        assertEquals(GlassesCamera.ReadyWait.WAIT, wait.onFrame(cameraReport(), t0 + 790L));
        assertEquals(10L, wait.remainingMs(t0 + 790L));
        assertEquals(GlassesCamera.ReadyWait.DONE, wait.onFrame(null, t0 + 800L));
    }

    @Test
    public void secondCameraReportDoesNotExtendGrace() {
        long t0 = 10_000L;
        GlassesCamera.ReadyWait wait = new GlassesCamera.ReadyWait(t0);
        wait.onFrame(cameraReport(), t0 + 20L);
        // 첫 보고 기준 170ms 에 두 번째 보고가 와도 시계를 다시 돌리지 않는다.
        assertEquals(GlassesCamera.ReadyWait.DONE, wait.onFrame(cameraReport(), t0 + 170L));
    }
}
