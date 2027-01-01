package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 1.0.12 / 1.0.13 — 연속 사진 촬영 020101FFFF 복구 검증.
 *
 * 실기기 v1.0.11에서 첫 촬영 뒤 두 번째 촬영이 0x41 카메라 보고 {@code 02 01 01 FF FF} 를 받고도
 * 12초 동안 빈 세션만 21번 받으며 실패했다. v1.0.12 가 짧은 유예·자동 재시도·GATT 재연결·쿨다운으로
 * 답은 얻게 했지만, 실패한 시도에서도 안경이 셔터를 눌러 한 번 물을 때마다 사진이 3장씩 찍혔다.
 * v1.0.13 은 <b>촬영 한 번이 끝난 GATT 연결은 다시 쓰지 않는다</b> — 다음 촬영은 link() 직전에
 * closeGatt() + QUALITY_STATE 리셋 + 650ms 안정화로 깨끗한 새 연결을 열고, 020101FFFF 가 그래도
 * 나면 <b>GATT 재연결 뒤 딱 한 번(총 최대 2회)</b>만 다시 찍는다(같은 연결 헛재시도 제거).
 *
 * <ul>
 *   <li>{@code HeyCyanProtocol.isPhotoCaptureFailedReport} — 020101FFFF 판별(정상 보고 0201010000 등과 구분)</li>
 *   <li>{@code GlassesCamera.ReadyWait} — 020101FFFF 뒤 짧은 유예(FAILURE_GRACE_MS)만 기다리고
 *       CAPTURE_FAILED, 그 안에 0x73 준비·사진 조각이 오면 정상 진행</li>
 *   <li>{@code GlassesCamera.CaptureRetry} — 1차 실패 → 바로 reconnect + 650ms 뒤 2차 촬영(성공),
 *       2차 실패 → 진단 요약·재시도 횟수 오류(총 2회 시도, 재시도 1회). 같은 연결 재시도 없음</li>
 *   <li>{@code GlassesCamera.FreshGattState} — 촬영을 마친 연결 표시(markCaptured)와 새 연결 표시(markFresh)</li>
 *   <li>쿨다운 계산({@code cooldownRemainingMs}) — 이전 촬영 종료 뒤 CAPTURE_COOLDOWN_MS</li>
 *   <li>Runner 배선(소스 검사) — 촬영 전 FreshGatt closeGatt·QUALITY_STATE 리셋·안정화·markFresh,
 *       종료 시 markCaptured, CaptureRetry·link()·쿨다운 저장</li>
 * </ul>
 */
public class GlassesCameraRetryTest {

    private static HeyCyanProtocol.Frame failureReport() {
        return new HeyCyanProtocol.Frame(HeyCyanProtocol.CMD_CAMERA,
                new byte[] {0x02, 0x01, 0x01, (byte) 0xFF, (byte) 0xFF});
    }

    private static HeyCyanProtocol.Frame photoReady(boolean burst) {
        byte[] payload = new byte[6];
        payload[0] = 0x02;
        payload[5] = (byte) (burst ? 1 : 0);
        return new HeyCyanProtocol.Frame(HeyCyanProtocol.CMD_DEVICE_NOTIFY, payload);
    }

    private static HeyCyanProtocol.Frame picturePacket() {
        return new HeyCyanProtocol.Frame(HeyCyanProtocol.CMD_PICTURE,
                new byte[] {0x01, 33, 0, 0, 0, 10, 20});
    }

    private static HeyCyanProtocol.Frame refusal() {
        return new HeyCyanProtocol.Frame(HeyCyanProtocol.CMD_CAMERA, new byte[] {0x03});
    }

    private static GlassesCamera.Diagnostics diagWithFailureReport() {
        GlassesCamera.Diagnostics diag = new GlassesCamera.Diagnostics();
        diag.recordCameraReport(new byte[] {0x02, 0x01, 0x01, (byte) 0xFF, (byte) 0xFF});
        return diag;
    }

    /** CaptureRetry 시험용 가짜 hooks — 일어난 일을 순서대로 log 에 남긴다. */
    private static final class RecordingHooks implements GlassesCamera.CaptureRetry.Hooks {
        final List<String> log;
        boolean failReconnect;

        RecordingHooks(List<String> log) {
            this.log = log;
        }

        @Override
        public void onStage(int step, String text, int percent) {
            log.add("stage:" + step + ":" + text + ":" + percent);
        }

        @Override
        public void sleep(long ms) {
            log.add("sleep:" + ms);
        }

        @Override
        public void reconnect() throws Exception {
            log.add("reconnect");
            if (failReconnect) {
                throw new IllegalStateException("reconnect failed");
            }
        }
    }

    private static File projectFile(String relative) {
        File file = new File(relative);
        if (!file.isFile()) {
            file = new File("app/" + relative);
        }
        return file;
    }

    private static String readSource(String relative) throws Exception {
        File file = projectFile(relative);
        assertTrue("소스 파일을 찾을 수 있어야 한다: " + relative, file.isFile());
        byte[] bytes = Files.readAllBytes(file.toPath());
        return new String(bytes, StandardCharsets.UTF_8);
    }

    // =====================================================================
    // 1. 020101FFFF 판별
    // =====================================================================

    @Test
    public void failedReportPayload020101FFFFIsDetected() {
        assertTrue(HeyCyanProtocol.isPhotoCaptureFailedReport(
                new byte[] {0x02, 0x01, 0x01, (byte) 0xFF, (byte) 0xFF}));
        // 앞 5바이트가 같으면 뒤에 바이트가 더 붙어도 촬영 실패 보고로 본다.
        assertTrue(HeyCyanProtocol.isPhotoCaptureFailedReport(
                new byte[] {0x02, 0x01, 0x01, (byte) 0xFF, (byte) 0xFF, 0x00}));
    }

    @Test
    public void normalCameraReportsAreNotCaptureFailures() {
        assertFalse("정상 보고 0201010000",
                HeyCyanProtocol.isPhotoCaptureFailedReport(new byte[] {0x02, 0x01, 0x01, 0x00, 0x00}));
        assertFalse("성공한 촬영 보고 020101",
                HeyCyanProtocol.isPhotoCaptureFailedReport(new byte[] {0x02, 0x01, 0x01}));
        assertFalse("화질 응답 0201060404",
                HeyCyanProtocol.isPhotoCaptureFailedReport(new byte[] {0x02, 0x01, 0x06, 0x04, 0x04}));
        assertFalse("다른 부명령의 FF FF",
                HeyCyanProtocol.isPhotoCaptureFailedReport(new byte[] {0x02, 0x01, 0x02, (byte) 0xFF, (byte) 0xFF}));
        assertFalse("앞 바이트가 다름",
                HeyCyanProtocol.isPhotoCaptureFailedReport(new byte[] {0x01, 0x01, 0x01, (byte) 0xFF, (byte) 0xFF}));
        assertFalse("한쪽만 FF",
                HeyCyanProtocol.isPhotoCaptureFailedReport(new byte[] {0x02, 0x01, 0x01, (byte) 0xFF, 0x00}));
    }

    @Test
    public void nullEmptyOrShortPayloadsAreNotCaptureFailures() {
        assertFalse(HeyCyanProtocol.isPhotoCaptureFailedReport(null));
        assertFalse(HeyCyanProtocol.isPhotoCaptureFailedReport(new byte[0]));
        assertFalse(HeyCyanProtocol.isPhotoCaptureFailedReport(new byte[] {0x02, 0x01, 0x01, (byte) 0xFF}));
    }

    @Test
    public void frameIsPhotoCaptureFailedOnlyForCameraReportOpcode() {
        byte[] payload = {0x02, 0x01, 0x01, (byte) 0xFF, (byte) 0xFF};
        HeyCyanProtocol.Frame report = new HeyCyanProtocol.Frame(HeyCyanProtocol.CMD_CAMERA, payload);
        assertTrue(report.isCameraReport());
        assertTrue("0x41 + 020101FFFF", report.isPhotoCaptureFailed());

        // 같은 payload 라도 0x41 카메라 보고가 아니면 촬영 실패 보고가 아니다.
        HeyCyanProtocol.Frame notify = new HeyCyanProtocol.Frame(HeyCyanProtocol.CMD_DEVICE_NOTIFY, payload);
        assertFalse(notify.isPhotoCaptureFailed());

        assertFalse(new HeyCyanProtocol.Frame(HeyCyanProtocol.CMD_CAMERA,
                new byte[] {0x02, 0x01, 0x01}).isPhotoCaptureFailed());
    }

    @Test
    public void failedReportFrameSurvivesTheWireFormatParser() {
        byte[] wire = HeyCyanProtocol.frame(HeyCyanProtocol.CMD_CAMERA,
                new byte[] {0x02, 0x01, 0x01, (byte) 0xFF, (byte) 0xFF});
        List<HeyCyanProtocol.Frame> frames = new HeyCyanProtocol.FrameReader().feed(wire);
        assertEquals(1, frames.size());
        assertTrue(frames.get(0).isCameraReport());
        assertTrue(frames.get(0).isPhotoCaptureFailed());
        assertEquals("020101FFFF", GlassesCamera.Diagnostics.hexHead(frames.get(0).payload, 6));
    }

    // =====================================================================
    // 2. ReadyWait — 020101FFFF 뒤 짧은 유예 후 CAPTURE_FAILED
    // =====================================================================

    @Test
    public void failureReportIsConfirmedAfterShortGraceNotFourSeconds() {
        long t0 = 10_000L;
        GlassesCamera.ReadyWait wait = new GlassesCamera.ReadyWait(t0);

        // 촬영 명령 100ms 뒤 020101FFFF 수신: 바로 실패로 단정하지 않고 짧은 유예를 둔다.
        assertEquals(GlassesCamera.ReadyWait.WAIT, wait.onFrame(failureReport(), t0 + 100L));
        assertEquals("유예만큼만 남는다", GlassesCamera.ReadyWait.FAILURE_GRACE_MS,
                wait.remainingMs(t0 + 100L));
        assertEquals(250L, wait.pollWaitMs(t0 + 100L));
        assertEquals(GlassesCamera.ReadyWait.WAIT, wait.onFrame(null, t0 + 699L));
        assertEquals(1L, wait.remainingMs(t0 + 699L));
        assertEquals(1L, wait.pollWaitMs(t0 + 699L));

        // 유예가 끝나면 4초(10,000→14,000)를 기다리지 않고 CAPTURE_FAILED.
        assertEquals(GlassesCamera.ReadyWait.CAPTURE_FAILED, wait.onFrame(null, t0 + 700L));
        assertTrue("실패 확정이 4초 폴백보다 훨씬 이르다", t0 + 700L < t0 + GlassesCamera.PHOTO_READY_WAIT_MS - 3_000L);
    }

    @Test
    public void photoReadyWithinGraceAfterFailureStillProceeds() {
        long t0 = 20_000L;
        GlassesCamera.ReadyWait wait = new GlassesCamera.ReadyWait(t0);
        assertEquals(GlassesCamera.ReadyWait.WAIT, wait.onFrame(failureReport(), t0 + 100L));
        // 드문 경우: 020101FFFF 뒤 실제 0x73 type 0x02 사진 준비가 유예 안에 온다.
        assertEquals(GlassesCamera.ReadyWait.PHOTO_READY,
                wait.onFrame(photoReady(true), t0 + 300L));
    }

    @Test
    public void picturePacketWithinGraceAfterFailureStillProceeds() {
        long t0 = 20_000L;
        GlassesCamera.ReadyWait wait = new GlassesCamera.ReadyWait(t0);
        assertEquals(GlassesCamera.ReadyWait.WAIT, wait.onFrame(failureReport(), t0 + 100L));
        assertEquals(GlassesCamera.ReadyWait.PICTURE, wait.onFrame(picturePacket(), t0 + 250L));
    }

    @Test
    public void photoReadyArrivingAfterGraceIsStillAcceptedAsFrame() {
        long t0 = 20_000L;
        GlassesCamera.ReadyWait wait = new GlassesCamera.ReadyWait(t0);
        assertEquals(GlassesCamera.ReadyWait.WAIT, wait.onFrame(failureReport(), t0 + 100L));
        // 유예 시각(700ms)이 지난 뒤에도 실제 프레임이 도착하면 그 프레임을 우선 처리한다.
        assertEquals(GlassesCamera.ReadyWait.PHOTO_READY,
                wait.onFrame(photoReady(false), t0 + 750L));
    }

    @Test
    public void refusalStillWinsAfterFailureReport() {
        long t0 = 20_000L;
        GlassesCamera.ReadyWait wait = new GlassesCamera.ReadyWait(t0);
        assertEquals(GlassesCamera.ReadyWait.WAIT, wait.onFrame(failureReport(), t0 + 100L));
        assertEquals(GlassesCamera.ReadyWait.REFUSAL, wait.onFrame(refusal(), t0 + 200L));
    }

    @Test
    public void repeatedFailureReportsDoNotExtendGrace() {
        long t0 = 30_000L;
        GlassesCamera.ReadyWait wait = new GlassesCamera.ReadyWait(t0);
        assertEquals(GlassesCamera.ReadyWait.WAIT, wait.onFrame(failureReport(), t0 + 100L));
        assertEquals("두 번째 020101FFFF", GlassesCamera.ReadyWait.WAIT,
                wait.onFrame(failureReport(), t0 + 400L));
        assertEquals("유예는 첫 보고 기준 그대로",
                GlassesCamera.ReadyWait.CAPTURE_FAILED, wait.onFrame(null, t0 + 700L));
    }

    @Test
    public void failureReportNearFourSecondDeadlineStillGetsGrace() {
        long t0 = 40_000L;
        GlassesCamera.ReadyWait wait = new GlassesCamera.ReadyWait(t0);
        assertEquals(GlassesCamera.ReadyWait.WAIT, wait.onFrame(failureReport(), t0 + 3_900L));
        // 4초 폴백 시각을 넘겨도 유예가 남아 있으면 아직 WAIT.
        assertEquals(GlassesCamera.ReadyWait.WAIT, wait.onFrame(null, t0 + 4_000L));
        assertEquals(500L, wait.remainingMs(t0 + 4_000L));
        assertEquals(GlassesCamera.ReadyWait.CAPTURE_FAILED, wait.onFrame(null, t0 + 4_500L));
    }

    @Test
    public void failureReportThenCameraReportStillEndsInCaptureFailed() {
        long t0 = 50_000L;
        GlassesCamera.ReadyWait wait = new GlassesCamera.ReadyWait(t0);
        assertEquals(GlassesCamera.ReadyWait.WAIT, wait.onFrame(failureReport(), t0 + 50L));
        // 다른(정상) 카메라 보고는 유예를 취소하지 않는다.
        assertEquals(GlassesCamera.ReadyWait.WAIT, wait.onFrame(new HeyCyanProtocol.Frame(
                HeyCyanProtocol.CMD_CAMERA, new byte[] {0x02, 0x01, 0x01}), t0 + 200L));
        assertEquals(GlassesCamera.ReadyWait.CAPTURE_FAILED, wait.onFrame(null, t0 + 650L));
    }

    @Test
    public void nonFailureCameraReportStillWaitsFullFourSeconds() {
        long t0 = 60_000L;
        GlassesCamera.ReadyWait wait = new GlassesCamera.ReadyWait(t0);
        assertEquals(GlassesCamera.ReadyWait.WAIT, wait.onFrame(new HeyCyanProtocol.Frame(
                HeyCyanProtocol.CMD_CAMERA, new byte[] {0x02, 0x01, 0x01}), t0 + 20L));
        assertEquals(3_980L, wait.remainingMs(t0 + 20L));
        assertEquals(GlassesCamera.ReadyWait.WAIT, wait.onFrame(null, t0 + 3_999L));
        assertEquals(GlassesCamera.ReadyWait.DONE, wait.onFrame(null, t0 + 4_000L));
    }

    @Test
    public void failureGraceIsShort() {
        assertTrue("유예는 0보다 커야 한다", GlassesCamera.ReadyWait.FAILURE_GRACE_MS > 0L);
        assertTrue("유예는 짧아야 한다(1초 이하): " + GlassesCamera.ReadyWait.FAILURE_GRACE_MS,
                GlassesCamera.ReadyWait.FAILURE_GRACE_MS <= 1_000L);
        assertTrue("유예는 200ms 이상이어야 뒤따라오는 0x73 을 살릴 수 있다",
                GlassesCamera.ReadyWait.FAILURE_GRACE_MS >= 200L);
        assertTrue("CAPTURE_FAILED 는 기존 상태값과 겹치지 않는다",
                GlassesCamera.ReadyWait.CAPTURE_FAILED != GlassesCamera.ReadyWait.WAIT
                        && GlassesCamera.ReadyWait.CAPTURE_FAILED != GlassesCamera.ReadyWait.PICTURE
                        && GlassesCamera.ReadyWait.CAPTURE_FAILED != GlassesCamera.ReadyWait.REFUSAL
                        && GlassesCamera.ReadyWait.CAPTURE_FAILED != GlassesCamera.ReadyWait.DONE
                        && GlassesCamera.ReadyWait.CAPTURE_FAILED != GlassesCamera.ReadyWait.PHOTO_READY);
    }

    // =====================================================================
    // 3. CaptureRetry (1.0.13) — 1차 실패 → 바로 GATT 재연결 + 650ms → 2차 촬영.
    //    같은 연결 헛재시도 없음(최대 2회 시도 = 셔터 최대 2번).
    // =====================================================================

    @Test
    public void firstFailureReconnectsThenSecondAttemptSucceeds() throws Exception {
        final GlassesCamera.Diagnostics diag = diagWithFailureReport();
        final List<String> log = new ArrayList<>();
        final byte[] jpeg = new byte[] {9, 8, 7};
        final int[] ran = {0};
        final GlassesCamera.CaptureRetry.Attempt attempt = new GlassesCamera.CaptureRetry.Attempt() {
            @Override
            public byte[] run(int attemptNo) throws Exception {
                ran[0]++;
                log.add("attempt:" + attemptNo);
                if (attemptNo == 1) {
                    throw new GlassesCamera.CaptureFailedException(diag);
                }
                return jpeg;
            }
        };

        GlassesCamera.CaptureRetry retry = new GlassesCamera.CaptureRetry();
        byte[] result = retry.execute(attempt, new RecordingHooks(log));

        assertSame(jpeg, result);
        assertEquals("총 2회 시도", 2, ran[0]);
        assertEquals(1, retry.failedAttempts());
        // 1차 실패 → 같은 연결 재촬영 없이 곧바로 재연결 → 650ms 안정화 → 2차 시도.
        assertEquals(Arrays.asList(
                "attempt:1",
                "stage:1:" + GlassesCamera.CaptureRetry.STAGE_RECONNECT_TEXT + ":25",
                "reconnect",
                "sleep:" + GlassesCamera.CaptureRetry.RECONNECT_SETTLE_MS,
                "attempt:2"), log);
        assertEquals("재연결은 1차 실패 뒤 바로 한 번", 1, countOf(log, "reconnect"));
        assertEquals("같은 연결 헛재시도 대기(1.5초) 없음", 0, countOf(log, "sleep:1500"));
        assertEquals("재연결 뒤 안정화 대기", "sleep:" + GlassesCamera.CaptureRetry.RECONNECT_SETTLE_MS,
                log.get(log.indexOf("reconnect") + 1));
        assertEquals("안정화 대기는 650ms", 650L, GlassesCamera.CaptureRetry.RECONNECT_SETTLE_MS);
        assertTrue("안정화 대기는 500~800ms", GlassesCamera.CaptureRetry.RECONNECT_SETTLE_MS >= 500L
                && GlassesCamera.CaptureRetry.RECONNECT_SETTLE_MS <= 800L);
    }

    @Test
    public void secondFailureGivesUpWithDiagnosticsAndRetryCounts() throws Exception {
        final GlassesCamera.Diagnostics diag = diagWithFailureReport();
        diag.recordEmptySession();
        diag.recordEmptySession();
        final List<String> log = new ArrayList<>();
        final int[] ran = {0};
        final GlassesCamera.CaptureRetry.Attempt attempt = new GlassesCamera.CaptureRetry.Attempt() {
            @Override
            public byte[] run(int attemptNo) throws Exception {
                ran[0]++;
                log.add("attempt:" + attemptNo);
                throw new GlassesCamera.CaptureFailedException(diag);
            }
        };

        GlassesCamera.CaptureRetry retry = new GlassesCamera.CaptureRetry();
        try {
            retry.execute(attempt, new RecordingHooks(log));
            fail("2차 시도까지 실패하면 IllegalStateException 이어야 한다");
        } catch (IllegalStateException expected) {
            String message = expected.getMessage();
            assertTrue("시도 횟수 포함: " + message, message.contains("총 2회 시도"));
            assertTrue("재시도 횟수 포함: " + message, message.contains("재시도 1회"));
            assertFalse("3회 시도 문구가 남아 있으면 안 된다", message.contains("총 3회 시도"));
            assertTrue("기존 진단 요약 형식 유지: " + message,
                    message.contains("(73준비=X, 버스트=X, 폴백=X, 41보고=020101FFFF, 빈세션=2)"));
            assertEquals(GlassesCamera.captureFailedMessage(diag, 2, 1), message);
        }

        assertEquals("셔터는 최대 2번까지만", 2, ran[0]);
        assertEquals(2, retry.failedAttempts());
        assertEquals("1차 실패 → 재연결 + 650ms → 2차, 더 이상 재시도 없음",
                Arrays.asList("attempt:1",
                        "stage:1:" + GlassesCamera.CaptureRetry.STAGE_RECONNECT_TEXT + ":25",
                        "reconnect",
                        "sleep:" + GlassesCamera.CaptureRetry.RECONNECT_SETTLE_MS,
                        "attempt:2"), log);
        assertEquals("재연결은 한 번만", 1, countOf(log, "reconnect"));
    }

    @Test
    public void retryLimitsAreOneRetryForTwoAttemptsTotal() {
        assertEquals("총 2회 시도", 2, GlassesCamera.CaptureRetry.MAX_ATTEMPTS);
        assertEquals("재시도 1회", 1, GlassesCamera.CaptureRetry.MAX_RETRIES);
        assertEquals(GlassesCamera.CaptureRetry.MAX_ATTEMPTS,
                GlassesCamera.CaptureRetry.MAX_RETRIES + 1);

        GlassesCamera.CaptureRetry retry = new GlassesCamera.CaptureRetry();
        assertEquals("1차 실패는 재연결 뒤 재촬영", GlassesCamera.CaptureRetry.RETRY_AFTER_RECONNECT,
                retry.onCaptureFailed());
        assertEquals("2차 실패는 포기", GlassesCamera.CaptureRetry.GIVE_UP, retry.onCaptureFailed());
        assertEquals("그 뒤에는 계속 GIVE_UP", GlassesCamera.CaptureRetry.GIVE_UP,
                retry.onCaptureFailed());
    }

    @Test
    public void otherExceptionsAreNotRetried() {
        final List<String> log = new ArrayList<>();
        final int[] ran = {0};
        GlassesCamera.CaptureRetry retry = new GlassesCamera.CaptureRetry();
        try {
            retry.execute(new GlassesCamera.CaptureRetry.Attempt() {
                @Override
                public byte[] run(int attemptNo) {
                    ran[0]++;
                    log.add("attempt:" + attemptNo);
                    throw new IllegalStateException("안경 연결이 끊겼습니다");
                }
            }, new RecordingHooks(log));
            fail("CaptureFailedException 이 아니면 그대로 던져야 한다");
        } catch (IllegalStateException expected) {
            assertEquals("안경 연결이 끊겼습니다", expected.getMessage());
        } catch (Exception other) {
            fail("예상 밖 예외: " + other);
        }
        assertEquals("재시도하지 않는다", 1, ran[0]);
        assertEquals(Arrays.asList("attempt:1"), log);
        assertEquals(0, retry.failedAttempts());
    }

    @Test
    public void reconnectFailureIsReportedAndStopsRetrying() {
        final GlassesCamera.Diagnostics diag = diagWithFailureReport();
        final List<String> log = new ArrayList<>();
        RecordingHooks hooks = new RecordingHooks(log);
        hooks.failReconnect = true;
        GlassesCamera.CaptureRetry retry = new GlassesCamera.CaptureRetry();
        try {
            retry.execute(new GlassesCamera.CaptureRetry.Attempt() {
                @Override
                public byte[] run(int attemptNo) throws Exception {
                    log.add("attempt:" + attemptNo);
                    throw new GlassesCamera.CaptureFailedException(diag);
                }
            }, hooks);
            fail("재연결 실패는 그대로 알려야 한다");
        } catch (Exception expected) {
            assertEquals("reconnect failed", expected.getMessage());
        }
        assertEquals("재연결이 실패하면 2차 시도는 하지 않는다", 1, countOf(log, "reconnect"));
        assertFalse(log.contains("attempt:2"));
    }

    @Test
    public void sameConnectionRetryIsRemovedFromSource() throws Exception {
        String source = readSource("src/main/java/com/kangseongsig/w630t/GlassesCamera.java");
        assertFalse("1.5초 같은 연결 재시도 상수가 없어야 한다",
                source.contains("FIRST_RETRY_DELAY_MS"));
        assertFalse("같은 연결 재시도 분기 상수가 없어야 한다",
                source.contains("RETRY_SAME_CONNECTION"));
        assertFalse("1,500ms 대기 상수가 없어야 한다",
                source.contains("1_500L"));
        assertFalse("'안경이 바빴습니다' 같은 연결 재촬영 문구가 없어야 한다",
                source.contains("안경이 바빴습니다"));
    }

    // =====================================================================
    // 3-1. TransferFailure — download 도중 늦게 오는 020101FFFF
    // =====================================================================

    @Test
    public void transferFailureSignalOnlyBeforeAnyPhotoData() {
        assertTrue("아직 사진 준비도 조각도 없을 때 020101FFFF 는 촬영 실패 신호",
                GlassesCamera.TransferFailure.isFailureSignal(failureReport(), 0, false));
        assertFalse("이미 조각을 받았으면 실패 신호 아님",
                GlassesCamera.TransferFailure.isFailureSignal(failureReport(), 1, false));
        assertFalse("이미 0x73 사진 준비를 받았으면 실패 신호 아님",
                GlassesCamera.TransferFailure.isFailureSignal(failureReport(), 0, true));
        assertFalse("정상 카메라 보고는 실패 신호 아님",
                GlassesCamera.TransferFailure.isFailureSignal(new HeyCyanProtocol.Frame(
                        HeyCyanProtocol.CMD_CAMERA, new byte[] {0x02, 0x01, 0x01}), 0, false));
        assertFalse("사진 조각 프레임은 실패 신호 아님",
                GlassesCamera.TransferFailure.isFailureSignal(picturePacket(), 0, false));
        assertFalse(GlassesCamera.TransferFailure.isFailureSignal(null, 0, false));
    }

    @Test
    public void transferFailureIsConfirmedAfterGraceOnly() {
        assertFalse("실패 보고가 없으면 확인되지 않는다",
                GlassesCamera.TransferFailure.isConfirmed(-1L, 99_999L));
        assertFalse(GlassesCamera.TransferFailure.isConfirmed(1_000L, 1_000L));
        assertFalse(GlassesCamera.TransferFailure.isConfirmed(1_000L, 1_000L + 599L));
        assertTrue(GlassesCamera.TransferFailure.isConfirmed(1_000L,
                1_000L + GlassesCamera.ReadyWait.FAILURE_GRACE_MS));
    }

    @Test
    public void downloadUsesTransferFailureGuardInsteadOfWaitingEmptySessions() throws Exception {
        String source = readSource("src/main/java/com/kangseongsig/w630t/GlassesCamera.java");
        assertTrue("download 가 020101FFFF 를 촬영 실패 신호로 본다",
                source.contains("TransferFailure.isFailureSignal(frame, assembler.receivedCount(),"));
        assertTrue("download 가 유예 뒤 CaptureFailedException 을 던진다",
                source.contains("TransferFailure.isConfirmed(transferFailureAtMs, System.currentTimeMillis())"));
        assertTrue("사진 준비 알림이 오면 실패 신호 해제",
                source.contains("transferFailureAtMs = -1L;"));
    }

    // =====================================================================
    // 4. 촬영 완료 뒤 쿨다운
    // =====================================================================

    @Test
    public void cooldownIsBetween1000And1200ms() {
        assertEquals(1_100L, GlassesCamera.CAPTURE_COOLDOWN_MS);
        assertTrue("최소 1,000ms 이상", GlassesCamera.CAPTURE_COOLDOWN_MS >= 1_000L);
        assertTrue("최대 1,200ms 이하", GlassesCamera.CAPTURE_COOLDOWN_MS <= 1_200L);
    }

    @Test
    public void cooldownIsZeroWhenNeverCapturedBefore() {
        assertEquals(0L, GlassesCamera.cooldownRemainingMs(0L, 50_000L));
        assertEquals(0L, GlassesCamera.cooldownRemainingMs(-1L, 50_000L));
    }

    @Test
    public void cooldownRightAfterCaptureEqualsFullCooldown() {
        assertEquals(GlassesCamera.CAPTURE_COOLDOWN_MS,
                GlassesCamera.cooldownRemainingMs(10_000L, 10_000L));
        assertEquals(GlassesCamera.CAPTURE_COOLDOWN_MS - 1L,
                GlassesCamera.cooldownRemainingMs(10_000L, 10_001L));
    }

    @Test
    public void cooldownCountsDownAndReachesZero() {
        assertEquals(600L, GlassesCamera.cooldownRemainingMs(10_000L, 10_500L));
        assertEquals(1L, GlassesCamera.cooldownRemainingMs(10_000L, 10_000L + 1_099L));
        assertEquals("쿨다운이 끝나면 0", 0L,
                GlassesCamera.cooldownRemainingMs(10_000L, 10_000L + 1_100L));
        assertEquals("한참 뒤에도 0", 0L, GlassesCamera.cooldownRemainingMs(10_000L, 99_000L));
    }

    @Test
    public void cooldownClockGoingBackwardsWaitsFullCooldown() {
        assertEquals(GlassesCamera.CAPTURE_COOLDOWN_MS,
                GlassesCamera.cooldownRemainingMs(10_000L, 9_000L));
    }

    // =====================================================================
    // 4-1. FreshGattState (1.0.13) — 촬영을 마친 연결은 다음 촬영 전에 새로 연다
    // =====================================================================

    @Test
    public void freshGattStartsCleanAndBecomesDirtyAfterCapture() {
        GlassesCamera.FreshGattState state = new GlassesCamera.FreshGattState();
        assertFalse("처음에는 깨끗한 연결 그대로 써도 된다", state.needsFreshGatt());

        state.markCaptured();
        assertTrue("촬영을 마친 연결은 다음 촬영 전에 새로 열어야 한다", state.needsFreshGatt());

        // 여러 번 표시해도 여전히 '새로 열어야 함'.
        state.markCaptured();
        assertTrue(state.needsFreshGatt());

        state.markFresh();
        assertFalse("closeGatt 로 끊고 새 연결을 열 준비를 마쳤다", state.needsFreshGatt());

        state.markFresh();
        assertFalse("이미 깨끗하면 그대로 유지", state.needsFreshGatt());
    }

    @Test
    public void freshGattSettleIsShort() {
        assertEquals(650L, GlassesCamera.FRESH_GATT_SETTLE_MS);
        assertTrue("끊은 뒤 안정화는 500ms 이상", GlassesCamera.FRESH_GATT_SETTLE_MS >= 500L);
        assertTrue("끊은 뒤 안정화는 800ms 이하", GlassesCamera.FRESH_GATT_SETTLE_MS <= 800L);
    }

    // =====================================================================
    // 5. 최종 오류 문구
    // =====================================================================

    @Test
    public void captureFailedMessageIncludesCountsAndDiagnosticsSummary() {
        GlassesCamera.Diagnostics diag = diagWithFailureReport();
        assertEquals("안경이 사진을 찍지 못했습니다(총 2회 시도, 재시도 1회). "
                        + "안경을 착용한 뒤 다시 시도해 주세요. "
                        + "(73준비=X, 버스트=X, 폴백=X, 41보고=020101FFFF, 빈세션=0)",
                GlassesCamera.captureFailedMessage(diag, 2, 1));
    }

    @Test
    public void captureFailedMessageWithoutDiagnosticsIsPlain() {
        assertEquals("안경이 사진을 찍지 못했습니다(총 2회 시도, 재시도 1회). "
                        + "안경을 착용한 뒤 다시 시도해 주세요.",
                GlassesCamera.captureFailedMessage(null, 2, 1));
    }

    // =====================================================================
    // 6. Runner·GlassesBle 배선 확인 (소스 검사)
    // =====================================================================

    @Test
    public void runnerStartsEveryCaptureFromAFreshGattConnection() throws Exception {
        String source = readSource("src/main/java/com/kangseongsig/w630t/GlassesCamera.java");

        int freshAt = source.indexOf("if (FRESH_GATT.needsFreshGatt()) {");
        assertTrue("촬영 전에 FreshGatt 상태를 확인한다", freshAt >= 0);
        int retryAt = source.indexOf("return new CaptureRetry().execute(");
        assertTrue("CaptureRetry 로 촬영을 감싼다", retryAt >= 0);
        assertTrue("깨끗한 연결로 다시 잡는 일이 CaptureRetry 시작(link)보다 먼저다",
                freshAt < retryAt);

        String freshBlock = source.substring(freshAt, retryAt);
        assertTrue("frames 큐를 비운다", freshBlock.contains("frames.clear();"));
        assertTrue("프레임 리더를 비운다", freshBlock.contains("reader.reset();"));
        assertTrue("기존 GATT 를 완전히 끊는다(disconnect+close)", freshBlock.contains("ble.closeGatt();"));
        assertTrue("QUALITY_STATE 도 지운다", freshBlock.contains("resetAppliedQuality();"));
        assertTrue("끊은 뒤 잠시 안정화한다", freshBlock.contains("Thread.sleep(FRESH_GATT_SETTLE_MS);"));
        assertTrue("새 연결 준비를 마쳤다고 표시한다", freshBlock.contains("FRESH_GATT.markFresh();"));
        assertTrue("새 연결 안내 문구", freshBlock.contains("1/4 안경 연결을 새로 잡는 중…"));

        assertTrue("매 시도는 link() 로 연결을 확인·수립한 뒤 촬영한다",
                source.contains("// 1차는 위에서 연 깨끗한 연결, 2차는 reconnect 훅이 끊은 뒤 link() 가 새로 연다.\n                        link();"));
        assertFalse("같은 연결 2차 시도를 건너뛰던 예전 분기가 없어야 한다",
                source.contains("attemptNo != 2 || !ble.isHeyCyanReady()"));
        assertTrue("0x41 020101FFFF 유예 뒤 CaptureFailedException 을 던진다",
                source.contains("throw new CaptureFailedException(diag);"));
        assertTrue("촬영 종료 시각을 기록한다",
                source.contains("lastCaptureFinishedAtMs = SystemClock.elapsedRealtime();"));
        assertTrue("촬영을 마친 연결을 표시한다", source.contains("FRESH_GATT.markCaptured();"));
        assertTrue("촬영 전 쿨다운을 계산해 기다린다",
                source.contains("cooldownRemainingMs(lastCaptureFinishedAtMs"));
        assertTrue("쿨다운만큼 대기", source.contains("Thread.sleep(cooldown);"));

        int finallyAt = source.indexOf("} finally {\n                ble.setNotifyListener(null);");
        assertTrue("finally 에서 정리한다", finallyAt >= 0);
        String finallyBlock = source.substring(finallyAt, source.indexOf("private void link()", finallyAt));
        assertTrue("종료 시각 기록 뒤에 markCaptured", finallyBlock.contains(
                "lastCaptureFinishedAtMs = SystemClock.elapsedRealtime();\n"
                        + "                // 1.0.13 — 이 연결은 이제 촬영을 마쳤으니 다음 촬영은 새 연결에서 시작한다.\n"
                        + "                FRESH_GATT.markCaptured();"));
    }

    @Test
    public void runnerReconnectHookClosesGattAndResetsQuality() throws Exception {
        String source = readSource("src/main/java/com/kangseongsig/w630t/GlassesCamera.java");
        int hookAt = source.indexOf("public void reconnect() {");
        assertTrue(hookAt >= 0);
        int hookEnd = source.indexOf("});\n            } finally", hookAt);
        assertTrue(hookEnd > hookAt);
        String hook = source.substring(hookAt, hookEnd);
        assertTrue("reconnect 훅은 frames/reader 를 비운다",
                hook.contains("frames.clear();") && hook.contains("reader.reset();"));
        assertTrue("reconnect 훅은 GATT 를 완전히 닫는다", hook.contains("ble.closeGatt();"));
        assertTrue("reconnect 훅은 QUALITY_STATE 도 지운다", hook.contains("resetAppliedQuality();"));
        assertTrue("reconnect 훅은 새 연결 준비 표시", hook.contains("FRESH_GATT.markFresh();"));
    }

    @Test
    public void glassesBleCloseGattReallyDisconnectsClosesAndResetsQuality() throws Exception {
        String source = readSource("src/main/java/com/kangseongsig/w630t/GlassesBle.java");
        int start = source.indexOf("public void closeGatt()");
        assertTrue("closeGatt 메서드가 있다", start >= 0);
        int end = source.indexOf("\n    /**", start);
        assertTrue(end > start);
        String closeGatt = source.substring(start, end);

        assertTrue("gatt 참조를 끊는다", closeGatt.contains("gatt = null;"));
        assertTrue("연결 상태 초기화", closeGatt.contains("connected = false;")
                && closeGatt.contains("heyCyanReady = false;"));
        assertTrue("실제 disconnect()", closeGatt.contains("g.disconnect();"));
        assertTrue("실제 close()", closeGatt.contains("g.close();"));
        assertTrue("QUALITY_STATE 리셋", closeGatt.contains("GlassesCamera.resetAppliedQuality();"));
        assertTrue("특성 참조 해제", closeGatt.contains("notifyChar = null;")
                && closeGatt.contains("writeChar = null;"));

        assertTrue("ensureConnected 는 저장된 주소로 connectGatt 를 다시 호출한다",
                source.contains("gatt = device.connectGatt(context, false, gattCallback);"));
        assertTrue("ensureConnected 는 isHeyCyanReady 가 아니면 새 연결을 만든다",
                source.contains("public void ensureConnected(LinkListener listener)"));
    }

    @Test
    public void glassesBleIgnoresLateCallbacksFromClosedGatt() throws Exception {
        String source = readSource("src/main/java/com/kangseongsig/w630t/GlassesBle.java");
        assertTrue("예전 GATT 의 늦은 상태 콜백 무시",
                source.contains("if (g != gatt) {\n                Log.i(TAG, \"ignoring state callback from a closed gatt\");"));
        assertTrue("예전 GATT 의 서비스 콜백 무시",
                source.contains("if (g != gatt) {\n                Log.i(TAG, \"ignoring services callback from a closed gatt\");"));
        assertTrue("예전 GATT 의 알림 콜백 무시",
                source.contains("if (g != gatt) {\n                return;\n            }\n            dispatchNotify(characteristic, value);"));
    }

    private static int countOf(List<String> list, String value) {
        int count = 0;
        for (String item : list) {
            if (value.equals(item)) {
                count++;
            }
        }
        return count;
    }
}
