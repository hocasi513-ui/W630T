package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/**
 * 0.9.21 — 찍어서 묻기 BLE 타이밍 검증(GlassesCamera).
 *
 * <ul>
 *   <li>사진 준비 알림(0x73 type 0x02)이 없을 때의 안전 폴백 PHOTO_READY_WAIT_MS 4,000ms 유지</li>
 *   <li>화질 명령을 보낸 경우에만 기다리는 QUALITY_SETTLE_MS 250ms(v0.9.15 안정값)</li>
 *   <li>정지 판정 TRANSFER_STALL_MS 3,000ms 유지</li>
 *   <li>일반(순차) 수신 창 AHEAD 1 — Prism Pro 처럼 조각 수신 직후 다음 1개만 요청</li>
 *   <li>카메라 상태 보고(0x41)로는 4초 전에 조기 종료하지 않는다(로그만 하고 계속 대기)</li>
 *   <li>사진 조각(0xFD)은 대기 없이 바로, 거절(03)은 즉시 처리</li>
 *   <li>안정성 한도(재시도 12회·직접 재요청 4개)는 그대로, 빈 세션은 0.9.21부터 20회</li>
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

    // ---- 1. 0.9.19 타이밍 상수 ----

    @Test
    public void photoReadyWaitIsStillFourSecondFallback() {
        assertEquals("0x73 type 0x02 가 없을 때만 기다리는 안전 폴백", 4_000L,
                GlassesCamera.PHOTO_READY_WAIT_MS);
    }

    @Test
    public void qualityToShutterGapIs250msWhenQualityIsSent() {
        assertEquals("0.9.21 — v0.9.15 안정값 250ms", 250L, GlassesCamera.QUALITY_SETTLE_MS);
    }

    @Test
    public void transferStallIs3000msAndPipelineAheadIs1() {
        assertEquals(3_000L, GlassesCamera.TRANSFER_STALL_MS);
        assertEquals("Prism Pro 처럼 조각 수신 직후 다음 1개만 요청", 1, GlassesCamera.AHEAD);
    }

    @Test
    public void stabilityLimitsAreUnchanged() {
        assertEquals("v0.8.7 재시도 상한 유지", 12, GlassesCamera.Recovery.MAX_RECOVERIES);
        assertEquals("한 번에 직접 재요청 4개 유지", 4, GlassesCamera.Recovery.MAX_DIRECT_REREQUESTS);
        assertEquals("0.9.21 — 빈 세션 재시도 20회(약 8초 여유)", 20, GlassesCamera.MAX_EMPTY_SESSIONS);
    }

    // ---- 2. AHEAD=1 파이프라인 창 ----

    @Test
    public void pipelineWindowRequestsOnlyNextChunkAhead() {
        // 0번을 받은 뒤 1번 하나만, 4번을 받으면 5번 하나만 요청한다(Prism Pro 와 같음).
        assertEquals(1, GlassesCamera.windowEnd(0, 33, true));
        assertEquals(5, GlassesCamera.windowEnd(4, 33, true));
        assertEquals(9, GlassesCamera.windowEnd(8, 33, true));
    }

    @Test
    public void pipelineWindowDoesNotGoPastKnownCount() {
        assertEquals(1, GlassesCamera.windowEnd(0, 5, true));
        assertEquals(1, GlassesCamera.windowEnd(0, 3, true));
        // 전체 1조각(0번)이면 더 요청할 번호가 없다(windowEnd == highest).
        assertEquals(0, GlassesCamera.windowEnd(0, 1, true));
        assertEquals(4, GlassesCamera.windowEnd(4, 5, true));
    }

    @Test
    public void pipelineWindowUsesAheadWhenCountIsUnknown() {
        assertEquals(1, GlassesCamera.windowEnd(0, 0, false));
        assertEquals(5, GlassesCamera.windowEnd(4, 0, false));
        assertEquals(8, GlassesCamera.windowEnd(7, 0, false));
    }

    // ---- 3. 촬영 뒤 사진 준비 신호 대기 (ReadyWait, 4,000ms 안전 폴백) ----

    @Test
    public void readyWaitEndsAfter4000msWhenNoReadyReportArrives() {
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
        // 0.9.18 처럼 카메라 보고(0x41)는 로그만 하고 계속 기다린다.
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
