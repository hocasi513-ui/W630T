package com.kangseongsig.w630t;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.os.Looper;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

import java.util.ArrayList;
import java.util.List;

/**
 * 0.9.5 — 안경 실시간 화면(RTSP) 중 Gemini 가 {@code look_and_answer} 를 불러도 BLE 정지 사진
 * 촬영(GlassesCamera.capture)을 시도하지 않고 "안경이 사진을 보내지 않았습니다" 오류를 내지 않는지 시험.
 *
 * <ul>
 *   <li>실시간 화면이 켜져 있으면 {@code look_and_answer} 는 안경 카메라를 잡지 않고,
 *       방금 받은 최신 실시간 프레임이 있으면 그 프레임으로 다시 묻는다</li>
 *   <li>프레임이 아직 없어도 도구 응답으로 "실시간 화면이 계속 들어오니 그 화면으로 답하라"를 돌려준다</li>
 *   <li>{@link LiveSessionService#askPhoto} 도 실시간 화면 중에는 BLE 촬영을 시작하지 않는다</li>
 *   <li>{@link LiveSessionService#announceGlassesStream} 안내에 look_and_answer 를 부르지 말라는 문구가 있다</li>
 * </ul>
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class GlassesLiveLookAnswerTest {

    private static final byte[] JPEG = new byte[]{(byte) 0xFF, (byte) 0xD8, 0x11, 0x22, 0x33,
            (byte) 0xFF, (byte) 0xD9};

    private Application app;
    private ServiceController<LiveSessionService> controller;
    private LiveSessionService service;
    private FakeGeminiClient fake;
    private RecordingListener listener;

    /** GeminiLiveClient 대신 보낸 프레임·문장·도구 응답을 기록한다. */
    private static final class FakeGeminiClient extends GeminiLiveClient {
        volatile boolean ready = true;
        final List<byte[]> videoFrames = new ArrayList<>();
        final List<byte[]> images = new ArrayList<>();
        final List<String> imageQuestions = new ArrayList<>();
        final List<String> texts = new ArrayList<>();
        final List<String> toolResponses = new ArrayList<>();

        FakeGeminiClient() {
            super("test-key", Prefs.DEFAULT_MODEL, "", "", true, null);
        }

        @Override
        public boolean isReady() {
            return ready;
        }

        @Override
        public boolean sendVideoFrame(byte[] jpeg) {
            if (!ready) {
                return false;
            }
            videoFrames.add(jpeg);
            return true;
        }

        @Override
        public boolean sendImage(byte[] jpeg, String question) {
            if (!ready) {
                return false;
            }
            images.add(jpeg);
            imageQuestions.add(question);
            return true;
        }

        @Override
        public void sendText(String text) {
            texts.add(text);
        }

        @Override
        public void sendToolResponse(String id, String name, String result) {
            toolResponses.add(name + "|" + id + "|" + result);
        }
    }

    /** 라이브 오류·사진 진행 문구가 나오는지 확인한다. */
    private static final class RecordingListener implements LiveSessionService.Listener {
        final List<String> errors = new ArrayList<>();
        final List<String> photoStages = new ArrayList<>();

        @Override
        public void onSession(String status, boolean running) {
        }

        @Override
        public void onRoute(String description) {
        }

        @Override
        public void onInputText(String text) {
        }

        @Override
        public void onOutputText(String text) {
        }

        @Override
        public void onError(String message) {
            errors.add(message == null ? "" : message);
        }

        @Override
        public void onPhotoStage(int step, String text, int percent) {
            photoStages.add(step + ":" + text);
        }

        @Override
        public void onPhotoAnswer(String text) {
        }

        @Override
        public void onInterpreterUpdate(String heard, String translated, boolean translatedIsKorean,
                                        boolean turnComplete) {
        }

        @Override
        public void onInterpreterRoute(boolean forCounterpart, String description) {
        }

        @Override
        public void onModeChanged(int preset) {
        }

        @Override
        public void onPhoneCameraChanged(boolean on) {
        }
    }

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        Prefs.setApiKey(app, "test-key");
        Prefs.setPhoneCamera(app, false);
        Prefs.setPreset(app, 0);
        Prefs.setWakeWord(app, false);
        Prefs.setGlasses(app, "W630T", "AA:BB:CC:DD:EE:FF");
        LiveSessionService.testClient = null;
        LiveSessionService.testGlassesStreamActive = null;
        LiveSessionService.exitKillsProcess = false;
        AppExit.finishAll();
        listener = new RecordingListener();
        LiveSessionService.addListener(listener);
    }

    @After
    public void tearDown() {
        LiveSessionService.removeListener(listener);
        LiveSessionService.testClient = null;
        LiveSessionService.testGlassesStreamActive = null;
        if (controller != null) {
            try {
                controller.destroy();
            } catch (Exception ignored) {
            }
            controller = null;
        }
        LiveSessionService.exitKillsProcess = true;
        AppExit.finishAll();
    }

    private void createService() {
        controller = Robolectric.buildService(LiveSessionService.class);
        service = controller.create().get();
        fake = new FakeGeminiClient();
        LiveSessionService.testClient = fake;
    }

    private void idleMain() {
        ShadowLooper looper = Shadows.shadowOf(Looper.getMainLooper());
        looper.idle();
    }

    // ---- 1. look_and_answer: BLE 촬영 없이 실시간 화면으로 답하게 한다 ----

    @Test
    public void lookAndAnswerDuringGlassesStreamSkipsBleCaptureAndResendsLatestFrame() {
        createService();
        LiveSessionService.testGlassesStreamActive = Boolean.TRUE;
        assertTrue("먼저 실시간 프레임 한 장을 보낸다", service.sendGlassesFrame(JPEG));
        assertEquals(1, fake.videoFrames.size());
        String statusBefore = LiveSessionService.lastStatus();

        service.liveListener.onToolCall("call-1", "look_and_answer", "{\"question\":\"이거 뭐야\"}");
        idleMain();

        assertEquals("도구 응답을 한 번 돌려준다", 1, fake.toolResponses.size());
        assertTrue(fake.toolResponses.get(0).startsWith("look_and_answer|call-1|"));
        assertEquals(LiveSessionService.LIVE_STREAM_TOOL_RESULT,
                fake.toolResponses.get(0).substring("look_and_answer|call-1|".length()));
        assertTrue("실시간 화면으로 답하라는 안내", fake.toolResponses.get(0).contains("실시간 화면"));

        assertEquals("최신 실시간 프레임을 질문과 함께 다시 보낸다", 1, fake.images.size());
        assertArrayEquals(JPEG, fake.images.get(0));
        assertEquals("이거 뭐야", fake.imageQuestions.get(0));

        assertFalse("BLE 정지 사진 촬영(GlassesCamera.capture)을 시작하지 않는다", GlassesCamera.isBusy());
        assertTrue("'안경이 사진을 보내지 않았습니다' 같은 라이브 오류가 나오지 않는다", listener.errors.isEmpty());
        assertTrue("사진 진행(1/4~4/4)도 시작하지 않는다", listener.photoStages.isEmpty());
        assertEquals("'안경 사진 준비 중…' 상태로 바뀌지 않는다", statusBefore, LiveSessionService.lastStatus());
    }

    @Test
    public void lookAndAnswerDuringGlassesStreamWithoutFrameStillRepliesWithLiveInstruction() {
        createService();
        LiveSessionService.testGlassesStreamActive = Boolean.TRUE;

        service.liveListener.onToolCall("call-2", "look_and_answer", "{\"question\":\"앞에 글자 읽어줘\"}");
        idleMain();

        assertEquals(1, fake.toolResponses.size());
        assertEquals(LiveSessionService.LIVE_STREAM_TOOL_RESULT,
                fake.toolResponses.get(0).substring("look_and_answer|call-2|".length()));
        assertTrue("프레임이 없으면 다시 보내지 않는다", fake.images.isEmpty());
        assertFalse("BLE 촬영을 시작하지 않는다", GlassesCamera.isBusy());
        assertTrue("라이브 오류가 나오지 않는다", listener.errors.isEmpty());
        assertTrue(listener.photoStages.isEmpty());
    }

    @Test
    public void lookAndAnswerDuringGlassesStreamWhenLiveNotReadyStillNoError() {
        createService();
        LiveSessionService.testGlassesStreamActive = Boolean.TRUE;
        fake.ready = false;

        service.liveListener.onToolCall("call-3", "look_and_answer", "{}");
        idleMain();

        assertEquals(1, fake.toolResponses.size());
        assertTrue(fake.toolResponses.get(0).contains("live_video_streaming"));
        assertTrue(fake.images.isEmpty());
        assertFalse(GlassesCamera.isBusy());
        assertTrue(listener.errors.isEmpty());
    }

    // ---- 2. askPhoto 공개 경로도 실시간 화면 중에는 BLE 촬영을 하지 않는다 ----

    @Test
    public void askPhotoDuringGlassesStreamUsesLatestFrameInsteadOfBleCapture() {
        createService();
        LiveSessionService.testGlassesStreamActive = Boolean.TRUE;
        assertTrue(service.sendGlassesFrame(JPEG));

        boolean handled = service.askPhoto("저거 뭐야?");

        assertTrue("실시간 프레임으로 처리한다", handled);
        assertEquals(1, fake.images.size());
        assertArrayEquals(JPEG, fake.images.get(0));
        assertEquals("저거 뭐야?", fake.imageQuestions.get(0));
        assertFalse("BLE 정지 사진 촬영을 시작하지 않는다", GlassesCamera.isBusy());
        assertTrue(listener.errors.isEmpty());
        assertTrue(listener.photoStages.isEmpty());
    }

    @Test
    public void askPhotoDuringGlassesStreamWithoutFrameReturnsFalseAndDoesNotStartBleCapture() {
        createService();
        LiveSessionService.testGlassesStreamActive = Boolean.TRUE;

        boolean handled = service.askPhoto("저거 뭐야?");

        assertFalse("보낼 실시간 프레임이 없으면 false", handled);
        assertTrue(fake.images.isEmpty());
        assertFalse("그래도 BLE 정지 사진 촬영은 시작하지 않는다", GlassesCamera.isBusy());
        assertTrue("라이브 오류도 나오지 않는다", listener.errors.isEmpty());
    }

    // ---- 3. 안내 문구·상태 ----

    @Test
    public void announceGlassesStreamRemindsNotToCallLookAndAnswer() {
        createService();
        service.announceGlassesStream();

        assertEquals(1, fake.texts.size());
        String text = fake.texts.get(0);
        assertTrue(text.contains("안경 카메라 실시간 화면"));
        assertTrue(text.contains("1.8초"));
        assertTrue("실시간 화면 중에는 look_and_answer 를 부르지 말라고 알린다",
                text.contains("look_and_answer"));
        assertTrue(text.contains("부르지 말고"));
    }

    @Test
    public void glassesStreamActiveFollowsGlassesLivePreviewWhenNoTestOverride() {
        LiveSessionService.testGlassesStreamActive = null;
        GlassesLivePreview.stop();
        assertFalse("실시간 화면이 없을 때는 꺼져 있다", LiveSessionService.isGlassesStreamActive());
        LiveSessionService.testGlassesStreamActive = Boolean.TRUE;
        assertTrue(LiveSessionService.isGlassesStreamActive());
    }

    @Test
    public void stoppingSessionClearsCachedGlassesFrame() {
        createService();
        LiveSessionService.testGlassesStreamActive = Boolean.TRUE;
        assertTrue(service.sendGlassesFrame(JPEG));
        controller.get().onDestroy();

        // 서비스 destroy 뒤에는 다음 세션이 이전 프레임을 재사용하지 않는다.
        service = null;
        controller = null;
        controller = Robolectric.buildService(LiveSessionService.class);
        service = controller.create().get();
        fake = new FakeGeminiClient();
        LiveSessionService.testClient = fake;
        assertFalse("새 세션에는 캐시된 프레임이 없다", service.askPhoto("뭐야"));
        assertTrue(fake.images.isEmpty());
    }
}
