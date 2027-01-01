package com.kangseongsig.w630t;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 0.8.8 — 대기 중 [📸 찍어서 물어보기] → Gemini Live 대화 이어 가기 상태 기계 검증.
 *
 * <ul>
 *   <li>사진을 찍으면 Live 를 열고, 준비되면 사진·질문을 그 대화에 넣어 대화를 이어 간다</li>
 *   <li>Live 시작 실패·연결 끊김·시간 초과·전송 실패 시 세션을 정리하고 REST 로 폴백한다</li>
 *   <li>사진이 없거나 촬영이 실패하면 Live 를 열지 않는다</li>
 *   <li>끝난 뒤의 중복 준비·늦은 끊김·타임아웃은 무시한다</li>
 *   <li>1.0.11 — 사진을 보낸 뒤 6초 안에 응답이 시작되지 않으면 보관한 사진으로 REST 폴백하고,
 *       응답이 시작되면 워치독을 꺼 폴백(중복 답변)을 막는다</li>
 * </ul>
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class PhotoLiveHandoffTest {

    private static final byte[] JPEG = new byte[]{(byte) 0xFF, (byte) 0xD8, 0x01, 0x02,
            (byte) 0xFF, (byte) 0xD9};
    private static final String QUESTION = "이게 뭐야?";

    // ---- 가짜 부품 ----

    private static final class FakeCapture implements PhotoLiveHandoff.Capture {
        Callback callback;
        int starts = 0;
        boolean result = true;
        boolean syncPhoto = false;
        byte[] syncJpeg = JPEG;

        @Override
        public boolean start(Callback cb) {
            starts++;
            callback = cb;
            if (syncPhoto) {
                cb.onPhoto(syncJpeg);
            }
            return result;
        }

        void photo(byte[] jpeg) {
            assertNotNull("촬영이 시작되지 않았다", callback);
            callback.onPhoto(jpeg);
        }

        void error(String message) {
            assertNotNull(callback);
            callback.onError(message);
        }
    }

    private static final class FakeLive implements PhotoLiveHandoff.Live {
        boolean startResult = true;
        boolean ready = false;
        boolean sendResult = true;
        int starts = 0;
        int stops = 0;
        int sends = 0;
        int readyChecks = 0;
        byte[] lastJpeg;
        String lastQuestion;

        @Override
        public boolean start() {
            starts++;
            return startResult;
        }

        @Override
        public boolean sendImage(byte[] jpeg, String question) {
            sends++;
            lastJpeg = jpeg;
            lastQuestion = question;
            return sendResult;
        }

        @Override
        public boolean isReady() {
            readyChecks++;
            return ready;
        }

        @Override
        public void stop() {
            stops++;
        }
    }

    private static final class FakeFallback implements PhotoLiveHandoff.Fallback {
        final List<byte[]> jpegs = new ArrayList<>();
        final List<String> questions = new ArrayList<>();

        @Override
        public void askRest(byte[] jpeg, String question) {
            jpegs.add(jpeg);
            questions.add(question);
        }

        int count() {
            return jpegs.size();
        }
    }

    private static final class FakeTimer implements PhotoLiveHandoff.Timer {
        final List<Runnable> pending = new ArrayList<>();
        final Map<Runnable, Long> delays = new HashMap<>();

        @Override
        public void schedule(Runnable task, long delayMs) {
            pending.add(task);
            delays.put(task, delayMs);
        }

        @Override
        public void cancel(Runnable task) {
            pending.remove(task);
            delays.remove(task);
        }

        int pendingCount() {
            return pending.size();
        }

        void fireAll() {
            for (Runnable task : new ArrayList<>(pending)) {
                pending.remove(task);
                task.run();
            }
        }
    }

    private static final class RecordingUi implements PhotoLiveHandoff.Ui {
        final List<String> stages = new ArrayList<>();
        final List<Integer> percents = new ArrayList<>();
        final List<String> errors = new ArrayList<>();

        @Override
        public void onStage(int step, String text, int percent) {
            stages.add(text);
            percents.add(percent);
        }

        @Override
        public void onError(String message) {
            errors.add(message);
        }
    }

    private static final class Fixture {
        final FakeCapture capture = new FakeCapture();
        final FakeLive live = new FakeLive();
        final FakeFallback fallback = new FakeFallback();
        final FakeTimer timer = new FakeTimer();
        final RecordingUi ui = new RecordingUi();
        final PhotoLiveHandoff handoff;

        Fixture() {
            this(QUESTION, PhotoLiveHandoff.DEFAULT_READY_TIMEOUT_MS);
        }

        Fixture(String question, long timeoutMs) {
            handoff = new PhotoLiveHandoff(question, capture, live, fallback, timer, ui, timeoutMs);
        }

        Fixture(String question, long timeoutMs, long responseTimeoutMs) {
            handoff = new PhotoLiveHandoff(question, capture, live, fallback, timer, ui,
                    timeoutMs, responseTimeoutMs);
        }
    }

    // ---- 1. 정상: 사진 → Live 연결 → 사진 전송 → 대화 유지 ----

    @Test
    public void capturedPhotoStartsLiveAndSendsPhotoWhenReady() {
        Fixture f = new Fixture();
        assertTrue(f.handoff.start());
        assertEquals(PhotoLiveHandoff.State.CAPTURING, f.handoff.state());
        assertEquals(1, f.capture.starts);
        assertEquals("사진을 찍기 전에는 Live 를 열지 않는다", 0, f.live.starts);

        f.capture.photo(JPEG);
        assertEquals(PhotoLiveHandoff.State.CONNECTING, f.handoff.state());
        assertEquals("사진이 오면 Live 세션을 연다", 1, f.live.starts);
        assertEquals(PhotoLiveHandoff.STAGE_CONNECTING, f.ui.stages.get(f.ui.stages.size() - 1));
        assertEquals(Integer.valueOf(94), f.ui.percents.get(f.ui.percents.size() - 1));
        assertEquals("준비 전에는 사진을 보내지 않는다", 0, f.live.sends);
        assertEquals(1, f.timer.pendingCount());
        assertEquals(Long.valueOf(PhotoLiveHandoff.DEFAULT_READY_TIMEOUT_MS),
                f.timer.delays.values().iterator().next());

        assertTrue(f.handoff.onLiveReady());
        assertEquals("준비되면 사진과 질문을 대화에 넣는다", 1, f.live.sends);
        assertArrayEquals(JPEG, f.live.lastJpeg);
        assertEquals(QUESTION, f.live.lastQuestion);
        assertEquals(PhotoLiveHandoff.State.SENT, f.handoff.state());
        assertEquals("대화가 열려 있으니 세션을 정리하지 않는다", 0, f.live.stops);
        assertEquals("폴백은 부르지 않는다", 0, f.fallback.count());
        assertEquals(PhotoLiveHandoff.STAGE_CONNECTED, f.ui.stages.get(f.ui.stages.size() - 1));
        assertEquals(Integer.valueOf(100), f.ui.percents.get(f.ui.percents.size() - 1));
        assertEquals("1.0.11 — 연결 대기 타임아웃은 취소하고 응답 대기 워치독(1개)을 건다",
                1, f.timer.pendingCount());
        assertEquals("응답 대기 시간은 기본 6초",
                Long.valueOf(PhotoLiveHandoff.DEFAULT_RESPONSE_TIMEOUT_MS),
                f.timer.delays.values().iterator().next());
        assertTrue("아직 응답을 기다리는 중", f.handoff.isAwaitingResponse());
        assertTrue(f.ui.errors.isEmpty());
    }

    @Test
    public void afterResponseReadyOrFailureIsIgnoredAndNoFallback() {
        Fixture f = new Fixture();
        f.handoff.start();
        f.capture.photo(JPEG);
        assertTrue(f.handoff.onLiveReady());
        assertTrue("첫 응답(자막·오디오)이 시작되면 응답 대기를 끝낸다", f.handoff.onLiveResponse());
        assertFalse("보류한 사진을 버려 응답 대기 상태가 아니다", f.handoff.isAwaitingResponse());
        assertEquals("응답 대기 워치독을 취소한다", 0, f.timer.pendingCount());

        assertFalse("이미 보낸 뒤의 중복 준비 이벤트는 무시", f.handoff.onLiveReady());
        assertFalse("응답이 시작된 뒤의 끊김 이벤트는 폴백을 부르지 않는다",
                f.handoff.onLiveFailed("끊김"));
        f.timer.fireAll();

        assertEquals(1, f.live.sends);
        assertEquals(0, f.fallback.count());
        assertEquals(0, f.live.stops);
        assertEquals(PhotoLiveHandoff.State.SENT, f.handoff.state());
    }

    // ---- 1.0.11: 사진 전송 뒤 응답 대기 워치독(6초) ----

    @Test
    public void noResponseWithinSixSecondsFallsBackToRestWithKeptPhoto() {
        Fixture f = new Fixture();
        f.handoff.start();
        f.capture.photo(JPEG);
        assertTrue(f.handoff.onLiveReady());
        assertEquals(PhotoLiveHandoff.State.SENT, f.handoff.state());
        assertTrue("사진은 응답이 올 때까지 버리지 않는다", f.handoff.isAwaitingResponse());
        assertEquals(1, f.timer.pendingCount());
        assertEquals(Long.valueOf(PhotoLiveHandoff.DEFAULT_RESPONSE_TIMEOUT_MS),
                f.timer.delays.values().iterator().next());
        assertEquals("응답 전에는 폴백하지 않는다", 0, f.fallback.count());

        // 6초가 지나도 응답이 없다.
        f.timer.fireAll();

        assertEquals(PhotoLiveHandoff.State.FALLBACK, f.handoff.state());
        assertEquals("찍어 둔 사진 그대로 REST 로 묻는다", 1, f.fallback.count());
        assertArrayEquals(JPEG, f.fallback.jpegs.get(0));
        assertEquals(QUESTION, f.fallback.questions.get(0));
        assertEquals("응답 없는 라이브 세션은 정리한다", 1, f.live.stops);
        assertEquals("폴백을 알리는 문구", PhotoLiveHandoff.STAGE_FALLBACK_SILENT,
                f.ui.stages.get(f.ui.stages.size() - 1));
        assertEquals(Integer.valueOf(92), f.ui.percents.get(f.ui.percents.size() - 1));
        assertEquals(0, f.timer.pendingCount());
        assertFalse(f.handoff.isAwaitingResponse());
    }

    @Test
    public void responseBeforeDeadlineCancelsFallbackAndPreventsDuplicateAnswer() {
        Fixture f = new Fixture();
        f.handoff.start();
        f.capture.photo(JPEG);
        assertTrue(f.handoff.onLiveReady());

        assertTrue("자막·오디오가 먼저 오면", f.handoff.onLiveResponse());
        assertFalse("두 번째 응답 조각은 처리할 것이 없다", f.handoff.onLiveResponse());
        assertEquals("워치독 예약이 사라진다", 0, f.timer.pendingCount());

        f.timer.fireAll();
        assertEquals("폴백하지 않는다(중복 답변 없음)", 0, f.fallback.count());
        assertEquals("라이브 세션을 끊지 않는다", 0, f.live.stops);
        assertEquals(PhotoLiveHandoff.State.SENT, f.handoff.state());
    }

    @Test
    public void lateResponseAfterFallbackDoesNotDuplicateAnswer() {
        Fixture f = new Fixture();
        f.handoff.start();
        f.capture.photo(JPEG);
        assertTrue(f.handoff.onLiveReady());

        f.timer.fireAll();
        assertEquals(1, f.fallback.count());

        // 폴백 뒤 뒤늦게 도착한 라이브 응답은 무시한다.
        assertFalse(f.handoff.onLiveResponse());
        assertEquals("폴백 답변은 한 번뿐", 1, f.fallback.count());
        assertEquals(1, f.live.stops);
        assertEquals(PhotoLiveHandoff.State.FALLBACK, f.handoff.state());
        assertEquals("폴백 뒤의 끊김 이벤트도 무시", false, f.handoff.onLiveFailed("끊김"));
        assertEquals(1, f.fallback.count());
    }

    @Test
    public void disconnectWhileAwaitingResponseFallsBackToRest() {
        Fixture f = new Fixture();
        f.handoff.start();
        f.capture.photo(JPEG);
        assertTrue(f.handoff.onLiveReady());

        assertTrue("사진을 보냈는데 응답 전에 끊기면 폴백한다", f.handoff.onLiveFailed("끊김"));
        assertEquals(PhotoLiveHandoff.State.FALLBACK, f.handoff.state());
        assertEquals(1, f.fallback.count());
        assertArrayEquals(JPEG, f.fallback.jpegs.get(0));
        assertEquals(QUESTION, f.fallback.questions.get(0));
        assertEquals(1, f.live.stops);
        assertEquals(0, f.timer.pendingCount());
    }

    @Test
    public void customResponseTimeoutIsUsedForWatchdog() {
        Fixture f = new Fixture(QUESTION, PhotoLiveHandoff.DEFAULT_READY_TIMEOUT_MS, 8_000L);
        f.handoff.start();
        f.capture.photo(JPEG);
        assertTrue(f.handoff.onLiveReady());
        assertEquals(Long.valueOf(8_000L), f.timer.delays.values().iterator().next());
    }

    @Test
    public void readyLiveSessionSendsPhotoRightAway() {
        // 호출어로 연 대화처럼 Live 가 이미 준비된 채로 열린 경우
        Fixture f = new Fixture();
        f.live.ready = true;
        f.handoff.start();
        f.capture.photo(JPEG);

        assertEquals(PhotoLiveHandoff.State.SENT, f.handoff.state());
        assertEquals(1, f.live.sends);
        assertArrayEquals(JPEG, f.live.lastJpeg);
        assertEquals(0, f.fallback.count());
        assertEquals("바로 보낸 뒤에도 응답 대기 워치독 1개만 남는다", 1, f.timer.pendingCount());
    }

    @Test
    public void synchronousCaptureCallbackIsHandledInsideStart() {
        Fixture f = new Fixture();
        f.capture.syncPhoto = true;
        f.live.ready = true;

        assertTrue(f.handoff.start());
        assertEquals(PhotoLiveHandoff.State.SENT, f.handoff.state());
        assertEquals(1, f.live.sends);
        assertEquals(0, f.fallback.count());
    }

    @Test
    public void blankQuestionFallsBackToDefaultQuestion() {
        Fixture f = new Fixture("   ", PhotoLiveHandoff.DEFAULT_READY_TIMEOUT_MS);
        f.handoff.start();
        f.capture.photo(JPEG);
        assertTrue(f.handoff.onLiveReady());
        assertEquals(PhotoAsk.DEFAULT_QUESTION, f.live.lastQuestion);
    }

    // ---- 2. 폴백: Live 시작 실패 ----

    @Test
    public void liveStartFailureFallsBackToRestWithSamePhoto() {
        Fixture f = new Fixture();
        f.live.startResult = false;
        f.handoff.start();
        f.capture.photo(JPEG);

        assertEquals(PhotoLiveHandoff.State.FALLBACK, f.handoff.state());
        assertEquals("사진은 버리지 않고 REST 로 묻는다", 1, f.fallback.count());
        assertArrayEquals(JPEG, f.fallback.jpegs.get(0));
        assertEquals(QUESTION, f.fallback.questions.get(0));
        assertEquals(1, f.live.stops);
        assertEquals(0, f.timer.pendingCount());
        assertEquals(PhotoLiveHandoff.STAGE_FALLBACK, f.ui.stages.get(f.ui.stages.size() - 1));
        assertEquals(Integer.valueOf(92), f.ui.percents.get(f.ui.percents.size() - 1));
    }

    // ---- 3. 폴백: 시간 초과 ----

    @Test
    public void timeoutBeforeReadyFallsBackAndLateReadyIsIgnored() {
        Fixture f = new Fixture(QUESTION, 5_000L);
        f.handoff.start();
        f.capture.photo(JPEG);
        assertEquals(PhotoLiveHandoff.State.CONNECTING, f.handoff.state());
        assertEquals(Long.valueOf(5_000L), f.timer.delays.values().iterator().next());

        f.timer.fireAll();
        assertEquals(PhotoLiveHandoff.State.FALLBACK, f.handoff.state());
        assertEquals(1, f.fallback.count());
        assertEquals(1, f.live.stops);

        // 늦게 도착한 준비 이벤트는 무시한다(사진을 두 번 묻지 않는다)
        assertFalse(f.handoff.onLiveReady());
        assertEquals(0, f.live.sends);
        assertEquals(1, f.fallback.count());
        assertArrayEquals(JPEG, f.fallback.jpegs.get(0));
    }

    // ---- 4. 폴백: 연결 끊김·실패 ----

    @Test
    public void liveDisconnectBeforeReadyFallsBackOnce() {
        Fixture f = new Fixture();
        f.handoff.start();
        f.capture.photo(JPEG);

        assertTrue(f.handoff.onLiveFailed("연결 실패 — HTTP 403"));
        assertEquals(PhotoLiveHandoff.State.FALLBACK, f.handoff.state());
        assertEquals(1, f.fallback.count());
        assertEquals(1, f.live.stops);
        assertEquals(0, f.timer.pendingCount());
        assertArrayEquals(JPEG, f.fallback.jpegs.get(0));

        // 두 번째 끊김·타임아웃은 아무 일도 하지 않는다
        assertFalse(f.handoff.onLiveFailed("또 끊김"));
        f.timer.fireAll();
        assertEquals(1, f.fallback.count());
        assertEquals(1, f.live.stops);
    }

    // ---- 5. 폴백: 세션에 사진을 넣지 못함 ----

    @Test
    public void sendImageFailureFallsBackToRest() {
        Fixture f = new Fixture();
        f.live.sendResult = false;
        f.handoff.start();
        f.capture.photo(JPEG);

        assertTrue(f.handoff.onLiveReady());
        assertEquals(PhotoLiveHandoff.State.FALLBACK, f.handoff.state());
        assertEquals(1, f.live.sends);
        assertEquals("전송 실패 시 세션을 정리한다", 1, f.live.stops);
        assertEquals(1, f.fallback.count());
        assertArrayEquals(JPEG, f.fallback.jpegs.get(0));
        assertEquals("타임아웃 예약은 남지 않는다", 0, f.timer.pendingCount());
    }

    // ---- 6. 촬영 실패·바쁨 ----

    @Test
    public void captureErrorDoesNotStartLiveOrFallback() {
        Fixture f = new Fixture();
        assertTrue(f.handoff.start());
        f.capture.error("안경이 사진을 보내지 않았습니다.");

        assertEquals(PhotoLiveHandoff.State.ERROR, f.handoff.state());
        assertEquals(0, f.live.starts);
        assertEquals(0, f.fallback.count());
        assertEquals(0, f.timer.pendingCount());
        assertEquals("안경이 사진을 보내지 않았습니다.", f.ui.errors.get(0));
    }

    @Test
    public void captureBusyShowsBusyMessageAndDoesNotStartLive() {
        Fixture f = new Fixture();
        f.capture.result = false;

        assertFalse(f.handoff.start());
        assertEquals(PhotoLiveHandoff.State.ERROR, f.handoff.state());
        assertEquals(0, f.live.starts);
        assertEquals(0, f.fallback.count());
        assertEquals(PhotoLiveHandoff.BUSY_MESSAGE, f.ui.errors.get(0));
    }

    @Test
    public void emptyPhotoIsRejectedWithoutStartingLive() {
        Fixture f = new Fixture();
        f.handoff.start();
        f.capture.photo(new byte[0]);

        assertEquals(PhotoLiveHandoff.State.ERROR, f.handoff.state());
        assertEquals(0, f.live.starts);
        assertEquals(0, f.fallback.count());
        assertEquals(PhotoLiveHandoff.NO_PHOTO_MESSAGE, f.ui.errors.get(0));
    }

    // ---- 7. 취소 ----

    @Test
    public void cancelWhileConnectingDiscardsPhotoAndIgnoresLateEvents() {
        Fixture f = new Fixture();
        f.handoff.start();
        f.capture.photo(JPEG);
        assertEquals(1, f.timer.pendingCount());

        f.handoff.cancel();
        assertEquals(PhotoLiveHandoff.State.IDLE, f.handoff.state());
        assertFalse(f.handoff.isWaiting());
        assertEquals(0, f.timer.pendingCount());

        assertFalse(f.handoff.onLiveReady());
        assertFalse(f.handoff.onLiveFailed("끊김"));
        f.timer.fireAll();
        assertEquals("취소 뒤에는 사진을 보내지도, 폴백하지도 않는다", 0, f.live.sends);
        assertEquals(0, f.fallback.count());
    }

    @Test
    public void cancelAfterSentKeepsSentStateAndStopsWatchdog() {
        Fixture f = new Fixture();
        f.handoff.start();
        f.capture.photo(JPEG);
        assertTrue(f.handoff.onLiveReady());

        f.handoff.cancel();
        assertEquals(PhotoLiveHandoff.State.SENT, f.handoff.state());
        assertFalse(f.handoff.isWaiting());
        assertEquals("1.0.11 — 응답 대기 워치독도 취소한다", 0, f.timer.pendingCount());
        f.timer.fireAll();
        assertEquals("대화를 끝낸 뒤에는 폴백하지 않는다", 0, f.fallback.count());
        assertFalse(f.handoff.isAwaitingResponse());
    }

    @Test
    public void captureResultAfterCancelIsIgnored() {
        Fixture f = new Fixture();
        f.handoff.start();
        f.handoff.cancel();
        assertEquals(PhotoLiveHandoff.State.IDLE, f.handoff.state());

        f.capture.photo(JPEG);
        assertEquals("취소한 뒤 도착한 사진으로 Live 를 열지 않는다", 0, f.live.starts);
        assertEquals(PhotoLiveHandoff.State.IDLE, f.handoff.state());
    }

    @Test
    public void startTwiceIsRejected() {
        Fixture f = new Fixture();
        assertTrue(f.handoff.start());
        assertFalse(f.handoff.start());
        assertEquals(1, f.capture.starts);
    }

    @Test
    public void liveReadyBeforePhotoIsIgnored() {
        Fixture f = new Fixture();
        f.handoff.start();
        assertFalse("사진을 찍기 전의 준비 이벤트는 처리하지 않는다", f.handoff.onLiveReady());
        assertFalse(f.handoff.onLiveFailed("끊김"));
        assertEquals(0, f.live.sends);
        assertEquals(0, f.fallback.count());
        assertNull(f.live.lastJpeg);
    }
}
