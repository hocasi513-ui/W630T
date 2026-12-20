package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

/**
 * 0.9.21 — 사진 전송 실패 오류 문구에 붙는 안경 BLE 신호 진단 요약 검증(GlassesCamera.Diagnostics).
 *
 * <ul>
 *   <li>요약 형식 {@code (73준비=O/X, 버스트=O/X, 폴백=O/X, 41보고=..., 빈세션=N)}</li>
 *   <li>0x73 type 0x02 사진 준비 알림·버스트 플래그(payload[5] == 1) 기록</li>
 *   <li>0x41 카메라 상태 보고는 마지막 payload 앞 6바이트만 hex 로 남김</li>
 *   <li>빈 세션 횟수·버스트 → 일반 폴백 여부 기록</li>
 *   <li>빈 세션 초과 문구·전송 불완전 문구에 괄호로 요약이 붙음</li>
 * </ul>
 */
public class GlassesCameraDiagnosticsTest {

    private static HeyCyanProtocol.Frame parseSingle(byte[] frameBytes) {
        List<HeyCyanProtocol.Frame> frames = new HeyCyanProtocol.FrameReader().feed(frameBytes);
        assertEquals("프레임 하나로 파싱", 1, frames.size());
        return frames.get(0);
    }

    private static HeyCyanProtocol.Frame photoReady(boolean burst) {
        byte[] payload = new byte[6];
        payload[0] = 0x02;
        payload[5] = (byte) (burst ? 1 : 0);
        return parseSingle(HeyCyanProtocol.frame(HeyCyanProtocol.CMD_DEVICE_NOTIFY, payload));
    }

    private static HeyCyanProtocol.Frame picturePacket(int total, int index) {
        return new HeyCyanProtocol.Frame(HeyCyanProtocol.CMD_PICTURE,
                new byte[] {0x01, (byte) total, 0, (byte) index, 0, 0x11, 0x22});
    }

    // ---- 1. 요약 형식 ----

    @Test
    public void summaryStartsWithAllUnknown() {
        GlassesCamera.Diagnostics diag = new GlassesCamera.Diagnostics();
        assertEquals("(73준비=X, 버스트=X, 폴백=X, 41보고=없음, 빈세션=0)", diag.summary());
        assertFalse(diag.sawPhotoReady);
        assertFalse(diag.sawBurstFlag);
        assertFalse(diag.sawCameraReport);
        assertEquals("", diag.lastCameraReportHex);
    }

    // ---- 2. 0x73 type 0x02 사진 준비 알림·버스트 플래그 ----

    @Test
    public void photoReadyWithBurstFlagRecordsBothFlags() {
        GlassesCamera.Diagnostics diag = new GlassesCamera.Diagnostics();
        diag.recordPhotoReady(photoReady(true));
        assertTrue(diag.sawPhotoReady);
        assertTrue(diag.sawBurstFlag);
        assertEquals("(73준비=O, 버스트=O, 폴백=X, 41보고=없음, 빈세션=0)", diag.summary());
    }

    @Test
    public void photoReadyWithoutBurstFlagRecordsOnlyReady() {
        GlassesCamera.Diagnostics diag = new GlassesCamera.Diagnostics();
        diag.recordPhotoReady(photoReady(false));
        assertTrue(diag.sawPhotoReady);
        assertFalse("payload[5] == 0 이면 버스트 아님", diag.sawBurstFlag);
        assertEquals("(73준비=O, 버스트=X, 폴백=X, 41보고=없음, 빈세션=0)", diag.summary());
    }

    @Test
    public void nonPhotoReadyFramesAreIgnored() {
        GlassesCamera.Diagnostics diag = new GlassesCamera.Diagnostics();
        diag.recordPhotoReady(null);
        diag.recordPhotoReady(new HeyCyanProtocol.Frame(HeyCyanProtocol.CMD_CAMERA,
                new byte[] {0x02, 0x01, 0x01}));
        diag.recordPhotoReady(new HeyCyanProtocol.Frame(HeyCyanProtocol.CMD_DEVICE_NOTIFY,
                new byte[] {0x08, (byte) 192, (byte) 168, 31, 1}));
        assertFalse(diag.sawPhotoReady);
        assertFalse(diag.sawBurstFlag);
    }

    // ---- 3. 0x41 카메라 상태 보고(마지막 보고 앞 6바이트 hex) ----

    @Test
    public void cameraReportKeepsFirstSixBytesOfLastPayload() {
        GlassesCamera.Diagnostics diag = new GlassesCamera.Diagnostics();
        diag.recordCameraReport(new byte[] {0x02, 0x01, 0x04, 0x02, (byte) 0xAA, (byte) 0xBB,
                (byte) 0xCC, (byte) 0xDD});
        assertTrue(diag.sawCameraReport);
        assertEquals("앞 6바이트만 대문자 hex", "02010402AABB", diag.lastCameraReportHex);
        assertEquals("(73준비=X, 버스트=X, 폴백=X, 41보고=02010402AABB, 빈세션=0)", diag.summary());

        // 뒤에 온 보고가 마지막 보고가 되고, 6바이트보다 짧으면 있는 만큼만 남긴다.
        diag.recordCameraReport(new byte[] {0x02, 0x01, 0x01});
        assertEquals("020101", diag.lastCameraReportHex);
    }

    @Test
    public void cameraReportWithEmptyPayloadShowsNone() {
        GlassesCamera.Diagnostics diag = new GlassesCamera.Diagnostics();
        diag.recordCameraReport(new byte[0]);
        assertTrue(diag.sawCameraReport);
        assertTrue(diag.summary().contains("41보고=없음"));
    }

    // ---- 4. 빈 세션 횟수·폴백 여부 ----

    @Test
    public void emptySessionsAndFallbackAreCounted() {
        GlassesCamera.Diagnostics diag = new GlassesCamera.Diagnostics();
        diag.recordEmptySession();
        diag.recordEmptySession();
        assertFalse(diag.fallbackToNormal);
        assertEquals("(73준비=X, 버스트=X, 폴백=X, 41보고=없음, 빈세션=2)", diag.summary());

        diag.recordFallback();
        assertTrue(diag.fallbackToNormal);
        assertEquals("(73준비=X, 버스트=X, 폴백=O, 41보고=없음, 빈세션=2)", diag.summary());
    }

    // ---- 5. 오류 문구에 붙는 요약 ----

    @Test
    public void emptySessionMessageAppendsSummary() {
        GlassesCamera.Diagnostics diag = new GlassesCamera.Diagnostics();
        diag.recordPhotoReady(photoReady(true));
        diag.recordCameraReport(new byte[] {0x02, 0x01, 0x01});
        for (int i = 0; i < 20; i++) {
            diag.recordEmptySession();
        }
        assertEquals("안경이 사진을 보내지 않았습니다. 안경을 착용하고 다시 시도해 주세요. "
                + "(73준비=O, 버스트=O, 폴백=X, 41보고=020101, 빈세션=20)",
                GlassesCamera.emptySessionMessage(diag));
    }

    @Test
    public void emptySessionMessageWithoutDiagnosticsIsPlain() {
        assertEquals("안경이 사진을 보내지 않았습니다. 안경을 착용하고 다시 시도해 주세요.",
                GlassesCamera.emptySessionMessage(null));
    }

    @Test
    public void incompleteMessageAppendsSummaryWithProgress() {
        GlassesCamera.Diagnostics diag = new GlassesCamera.Diagnostics();
        diag.recordFallback();
        diag.recordEmptySession();

        HeyCyanProtocol.PictureAssembler assembler = new HeyCyanProtocol.PictureAssembler();
        assertTrue(assembler.accept(picturePacket(3, 0)));
        assertEquals("사진 전송이 끝나지 않았습니다 (1/3조각). 안경을 폰 가까이 대고 다시 시도해 주세요. "
                + "(73준비=X, 버스트=X, 폴백=O, 41보고=없음, 빈세션=1)",
                GlassesCamera.incompleteMessage(assembler, diag));

        // 전체 조각 수를 아직 모르면 받은 개수만 적는다.
        HeyCyanProtocol.PictureAssembler unknown = new HeyCyanProtocol.PictureAssembler();
        assertEquals("사진 전송이 끝나지 않았습니다 (0조각). 안경을 폰 가까이 대고 다시 시도해 주세요. "
                + "(73준비=X, 버스트=X, 폴백=O, 41보고=없음, 빈세션=1)",
                GlassesCamera.incompleteMessage(unknown, diag));
    }

    @Test
    public void incompleteMessageWithoutDiagnosticsIsPlain() {
        HeyCyanProtocol.PictureAssembler assembler = new HeyCyanProtocol.PictureAssembler();
        assertTrue(assembler.accept(picturePacket(33, 0)));
        assertEquals("사진 전송이 끝나지 않았습니다 (1/33조각). 안경을 폰 가까이 대고 다시 시도해 주세요.",
                GlassesCamera.incompleteMessage(assembler, null));
    }

    // ---- 6. hexHead ----

    @Test
    public void hexHeadTruncatesAndHandlesMissingData() {
        assertEquals("0A0B", GlassesCamera.Diagnostics.hexHead(new byte[] {0x0A, 0x0B}, 6));
        assertEquals("010203040506", GlassesCamera.Diagnostics.hexHead(
                new byte[] {1, 2, 3, 4, 5, 6, 7, 8}, 6));
        assertEquals("없음", GlassesCamera.Diagnostics.hexHead(null, 6));
        assertEquals("없음", GlassesCamera.Diagnostics.hexHead(new byte[0], 6));
    }

    // ---- 7. 빈 세션 한도 20 ----

    @Test
    public void twentyEmptySessionsAreAllowedAndTwentyFirstFails() {
        assertEquals(20, GlassesCamera.MAX_EMPTY_SESSIONS);
        assertFalse("20번째 빈 세션까지는 다시 시도", 20 > GlassesCamera.MAX_EMPTY_SESSIONS);
        assertTrue("21번째 빈 세션에서 실패 문구", 21 > GlassesCamera.MAX_EMPTY_SESSIONS);
    }
}
