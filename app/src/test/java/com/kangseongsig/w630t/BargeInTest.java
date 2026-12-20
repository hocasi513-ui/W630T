package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.Manifest;
import android.app.Application;
import android.content.Intent;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowApplication;
import org.robolectric.shadows.ShadowLooper;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 0.9.13 — 물리 말 끊기(안경 다리 터치 → MediaSession · 화면 [✋ 말 끊기]) 검증.
 *
 * <ul>
 *   <li>{@code isAiCurrentlySpeaking()} 이 modelSpeaking · echoTail · 실제 재생 활동
 *       (큐·재생 스레드·마지막 쓰기 뒤 꼬리)을 모두 반영한다</li>
 *   <li>{@code bargeInNow()} 가 재생을 즉시 비우고 modelSpeaking·echoTail·releaseUplink 를
 *       지워 업링크를 바로 열며, <b>세션은 계속 running</b> 이다</li>
 *   <li>열린 AI 자막 줄과 통역 차례를 닫아 다음 출력·다음 말이 새 차례로 시작한다</li>
 *   <li>MediaSession 의 재생/일시정지 키는 AI 말 중이면 말만 끊고, 아니면 세션을 종료한다</li>
 *   <li>[✋ 말 끊기] 버튼은 대화 중에만 보이고 눌리며, 누르면 {@code bargeInNow()} 를 부른다</li>
 * </ul>
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class BargeInTest {

    private Application app;
    private ServiceController<LiveSessionService> serviceController;
    private LiveSessionService service;
    private ActivityController<MainActivity> activityController;
    private RecordingListener listener;

    private static final class RecordingListener implements LiveSessionService.Listener {
        final List<String> statuses = new ArrayList<>();
        final List<Boolean> runningStates = new ArrayList<>();
        final List<String> outputs = new ArrayList<>();
        final List<String> continuations = new ArrayList<>();

        @Override
        public void onSession(String status, boolean running) {
            statuses.add(status);
            runningStates.add(running);
        }

        @Override
        public void onRoute(String description) {
        }

        @Override
        public void onInputText(String text) {
        }

        @Override
        public void onOutputText(String text) {
            outputs.add(text);
        }

        @Override
        public void onOutputTextContinuation(String text) {
            continuations.add(text);
        }

        @Override
        public void onError(String message) {
        }

        @Override
        public void onPhotoStage(int step, String text, int percent) {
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
        Prefs.setPreset(app, 0);
        Prefs.setWakeWord(app, false);
        Prefs.setPhoneCamera(app, false);
        Prefs.setRouteGlasses(app, false);
        Prefs.setGlasses(app, "", "");
        Prefs.setFullDuplex(app, false);
        Prefs.setSeenGuide(app, true);
        AppState.setVisible(false);
        LiveSessionService.testClient = null;
        LiveSessionService.testGlassesStreamActive = null;
        LiveSessionService.exitKillsProcess = false;
        AppExit.finishAll();
        listener = new RecordingListener();
        LiveSessionService.addListener(listener);
        ShadowApplication shadowApp = Shadows.shadowOf(app);
        shadowApp.grantPermissions(
                Manifest.permission.RECORD_AUDIO,
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.POST_NOTIFICATIONS,
                Manifest.permission.NEARBY_WIFI_DEVICES,
                Manifest.permission.CAMERA);
    }

    @After
    public void tearDown() {
        LiveSessionService.removeListener(listener);
        if (activityController != null) {
            try {
                activityController.destroy();
            } catch (Exception ignored) {
            }
            activityController = null;
        }
        if (serviceController != null) {
            try {
                serviceController.destroy();
            } catch (Exception ignored) {
            }
            serviceController = null;
        }
        setStatic("running", Boolean.FALSE);
        LiveSessionService.testClient = null;
        LiveSessionService.testGlassesStreamActive = null;
        LiveSessionService.exitKillsProcess = true;
        Prefs.setFullDuplex(app, false);
        AppExit.finishAll();
    }

    private void createService() {
        serviceController = Robolectric.buildService(LiveSessionService.class);
        service = serviceController.create().get();
    }

    private MainActivity buildMainActivity() {
        activityController = Robolectric.buildActivity(MainActivity.class).setup();
        return activityController.get();
    }

    private AudioEngine runningEngine() throws Exception {
        AudioEngine engine = new AudioEngine(app);
        Field runningField = AudioEngine.class.getDeclaredField("running");
        runningField.setAccessible(true);
        ((AtomicBoolean) runningField.get(engine)).set(true);
        return engine;
    }

    private static void idleMain() {
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    private static void idleFor(long ms) {
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS);
    }

    private static Object field(Object target, String name) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(target);
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }

    private static void setStatic(String name, Object value) {
        try {
            Field f = LiveSessionService.class.getDeclaredField(name);
            f.setAccessible(true);
            f.set(null, value);
        } catch (Exception error) {
            throw new AssertionError(error);
        }
    }

    private static byte[] chunk(byte marker) {
        byte[] pcm = new byte[1920];
        pcm[0] = marker;
        return pcm;
    }

    // ---- 1. isAiCurrentlySpeaking · bargeInNow 핵심 상태 ----

    @Test
    public void stoppedSessionCannotBargeInOrReportSpeaking() throws Exception {
        createService();
        AudioEngine engine = runningEngine();
        setField(service, "audio", engine);
        setField(service, "modelSpeaking", Boolean.TRUE);
        @SuppressWarnings("unchecked")
        LinkedBlockingQueue<byte[]> queue =
                (LinkedBlockingQueue<byte[]>) field(engine, "commQueue");
        queue.offer(chunk((byte) 1));

        assertFalse("running=false 이면 말하는 중이 아니다", service.isAiCurrentlySpeaking());
        assertFalse("running=false 이면 말 끊기도 거절한다", service.bargeInNow());
        assertTrue("거절했으면 재생 큐를 건드리지 않는다", queue.size() == 1);
        assertTrue("modelSpeaking 도 그대로다", (Boolean) field(service, "modelSpeaking"));
    }

    @Test
    public void modelSpeakingBargeInFlushesUnlocksAndKeepsSessionRunning() throws Exception {
        createService();
        setStatic("running", Boolean.TRUE);
        AudioEngine engine = runningEngine();
        setField(service, "audio", engine);
        setField(service, "router", null);

        service.liveListener.onModelAudio(chunk((byte) 2));
        assertTrue("modelSpeaking 이면 AI가 말하는 중", service.isAiCurrentlySpeaking());
        assertTrue("모델 발화 중 업링크 잠금", engine.isUplinkMuted());
        assertTrue((Boolean) field(service, "modelSpeaking"));

        assertTrue("대화 중이면 말 끊기 성공", service.bargeInNow());

        assertTrue("세션은 계속 대화 중(running=true)", LiveSessionService.isRunning());
        assertFalse((Boolean) field(service, "modelSpeaking"));
        assertFalse((Boolean) field(service, "echoTail"));
        assertFalse("업링크를 꼬리 없이 바로 연다", engine.isUplinkMuted());
        assertFalse("재생 활동 없음", engine.isPlaybackActive(
                SystemClock.elapsedRealtime(), MicDiagnostics.PHONE_ECHO_TAIL_MS));
        @SuppressWarnings("unchecked")
        LinkedBlockingQueue<byte[]> queue =
                (LinkedBlockingQueue<byte[]>) field(engine, "commQueue");
        assertTrue("재생 대기 조각을 즉시 비운다", queue.isEmpty());
        assertFalse("더 이상 AI가 말하지 않는다", service.isAiCurrentlySpeaking());

        idleMain();
        assertTrue("말 끊기 상태 알림을 보낸다: " + listener.statuses,
                listener.statuses.contains("말씀하세요 (AI 말을 멈췄습니다)"));
        assertEquals("상태 알림은 running=true 로 보낸다", Boolean.TRUE,
                listener.runningStates.get(listener.runningStates.size() - 1));
    }

    @Test
    public void echoTailCountsAsSpeakingAndBargeInCancelsDelayedRelease() throws Exception {
        createService();
        setStatic("running", Boolean.TRUE);
        AudioEngine engine = runningEngine();
        setField(service, "audio", engine);
        setField(service, "router", null);

        service.liveListener.onModelAudio(chunk((byte) 3));
        service.liveListener.onTurnComplete();
        assertFalse((Boolean) field(service, "modelSpeaking"));
        assertTrue("턴 종료 뒤 echoTail 이 남는다", (Boolean) field(service, "echoTail"));
        assertTrue("재생 꼬리만 남아도 AI가 말하는 중", service.isAiCurrentlySpeaking());
        assertTrue("꼬리 동안 업링크 잠금", engine.isUplinkMuted());

        assertTrue(service.bargeInNow());
        assertFalse((Boolean) field(service, "echoTail"));
        assertFalse("꼬리 타이머를 기다리지 않고 즉시 연다", engine.isUplinkMuted());

        // 예전 releaseUplink 가 늦게 돌아 다시 잠그거나 상태를 바꾸지 않는다.
        idleFor(MicDiagnostics.PHONE_ECHO_TAIL_MS + 300L);
        assertFalse("제거된 releaseUplink 가 되살아나지 않는다", (Boolean) field(service, "echoTail"));
        assertFalse("꼬리 시각이 지나도 업링크는 열린 채다", engine.isUplinkMuted());
        assertTrue("세션은 계속 running", LiveSessionService.isRunning());
    }

    @Test
    public void activePlaybackAloneCountsAndBargeInClearsQueuedAudio() throws Exception {
        createService();
        setStatic("running", Boolean.TRUE);
        AudioEngine engine = runningEngine();
        setField(service, "audio", engine);

        @SuppressWarnings("unchecked")
        LinkedBlockingQueue<byte[]> queue =
                (LinkedBlockingQueue<byte[]>) field(engine, "commQueue");
        queue.offer(chunk((byte) 4));
        assertFalse("modelSpeaking=false", (Boolean) field(service, "modelSpeaking"));
        assertFalse("echoTail=false", (Boolean) field(service, "echoTail"));
        assertTrue("재생 큐에 조각이 있으면 AI가 말하는 중", service.isAiCurrentlySpeaking());

        engine.setUplinkMuted(true);
        assertTrue(service.bargeInNow());
        assertTrue("재생 큐를 비운다", queue.isEmpty());
        assertFalse(engine.isUplinkMuted());
        assertFalse(service.isAiCurrentlySpeaking());

        // 마지막 쓰기 뒤 재생 꼬리만 남은 경우도 말하는 중으로 본다.
        Field writeField = AudioEngine.class.getDeclaredField("lastWriteAtMs");
        writeField.setAccessible(true);
        writeField.setLong(engine, SystemClock.elapsedRealtime());
        assertTrue("마지막 쓰기 뒤 1.1초 안이면 재생 중", service.isAiCurrentlySpeaking());
        engine.setUplinkMuted(true);
        assertTrue(service.bargeInNow());
        assertEquals("interruptPlayback 이 마지막 쓰기 시각을 지운다", 0L, writeField.getLong(engine));
        assertFalse(engine.isUplinkMuted());
    }

    @Test
    public void bargeInClosesOpenAiLineAndNextOutputStartsFresh() throws Exception {
        createService();
        setStatic("running", Boolean.TRUE);
        AudioEngine engine = runningEngine();
        setField(service, "audio", engine);
        setField(service, "modelSpeaking", Boolean.TRUE);

        service.liveListener.onOutputTranscript("이야기 중간");
        TranscriptLines lines = (TranscriptLines) field(service, "sessionText");
        assertTrue("AI 줄이 열려 있다", lines.isOutputOpen());

        assertTrue(service.bargeInNow());
        assertFalse("말 끊기로 열린 AI 줄을 닫는다", lines.isOutputOpen());

        service.liveListener.onOutputTranscript("새 답변");
        idleMain();
        assertEquals(2, listener.outputs.size());
        assertEquals("새 답변", listener.outputs.get(1));
        assertEquals("AI: 이야기 중간\nAI: 새 답변\n", lines.text());
    }

    @Test
    public void bargeInResetsInterpreterTurnAndOutputRouteLock() throws Exception {
        createService();
        setStatic("running", Boolean.TRUE);
        AudioEngine engine = runningEngine();
        setField(service, "audio", engine);
        setField(service, "modelSpeaking", Boolean.TRUE);
        setField(service, "interpreterMode", Boolean.TRUE);
        setField(service, "turnOpen", Boolean.TRUE);
        setField(service, "outputRouteLocked", Boolean.TRUE);

        assertTrue(service.bargeInNow());

        assertTrue("통역 모드 자체는 유지", service.isInterpreterMode());
        assertFalse("통역 차례를 닫는다", (Boolean) field(service, "turnOpen"));
        assertFalse("출력 방향 잠금을 푼다", (Boolean) field(service, "outputRouteLocked"));
        assertTrue("세션 유지", LiveSessionService.isRunning());
    }

    @Test
    public void bargeInStatusIsShownBrieflyThenReturnsToLiveConversation() throws Exception {
        createService();
        setStatic("running", Boolean.TRUE);
        AudioEngine engine = runningEngine();
        setField(service, "audio", engine);
        setField(service, "modelSpeaking", Boolean.TRUE);

        assertTrue(service.bargeInNow());
        idleMain();
        assertEquals("말씀하세요 (AI 말을 멈췄습니다)",
                listener.statuses.get(listener.statuses.size() - 1));

        idleFor(LiveSessionService.BARGE_IN_STATUS_RESET_MS + 10L);
        idleMain();
        assertEquals("잠시 뒤 평소 대화 중 상태로 돌아온다", "대화 중",
                listener.statuses.get(listener.statuses.size() - 1));
        assertTrue(LiveSessionService.isRunning());
    }

    // ---- 2. 화면 [✋ 말 끊기] 버튼 ----

    @Test
    public void bargeInButtonIsHiddenWhileIdle() {
        MainActivity activity = buildMainActivity();
        Button button = activity.findViewById(R.id.bargeInButton);
        assertNotNull("bargeInButton 이 레이아웃에 있어야 한다", button);
        assertEquals("대기 중에는 숨김", View.GONE, button.getVisibility());
        assertFalse("대기 중에는 누를 수 없다", button.isEnabled());
    }

    @Test
    public void bargeInButtonVisibleWhileRunningAndClickInterruptsWithoutStoppingSession()
            throws Exception {
        createService();
        setStatic("running", Boolean.TRUE);
        AudioEngine engine = runningEngine();
        setField(service, "audio", engine);
        setField(service, "router", null);
        service.liveListener.onModelAudio(chunk((byte) 5));
        assertTrue(engine.isUplinkMuted());

        MainActivity activity = buildMainActivity();
        Button button = activity.findViewById(R.id.bargeInButton);
        assertEquals("대화 중에는 보인다", View.VISIBLE, button.getVisibility());
        assertTrue("대화 중에는 누를 수 있다", button.isEnabled());

        idleMain();
        Shadows.shadowOf(activity).clearStartedServices();
        button.performClick();
        idleMain();

        assertNull("말 끊기는 서비스 종료 인텐트를 보내지 않는다",
                Shadows.shadowOf(activity).getNextStartedService());
        assertTrue("세션은 계속 대화 중", LiveSessionService.isRunning());
        assertFalse((Boolean) field(service, "modelSpeaking"));
        assertFalse("마이크가 바로 열린다", engine.isUplinkMuted());
        TextView status = activity.findViewById(R.id.statusText);
        assertEquals("말씀하세요 (AI 말을 멈췄습니다)", status.getText().toString());

        // 세션이 끝나면 버튼은 다시 숨고 눌리지 않는다.
        activity.onSession("대기 중", false);
        idleMain();
        assertEquals(View.GONE, button.getVisibility());
        assertFalse(button.isEnabled());
    }

    // ---- 3. 안경 다리 터치 → MediaSession 재생/일시정지 ----

    @Test
    public void mediaPlayAndPauseBargeInWhileAiIsSpeakingWithoutStoppingSession()
            throws Exception {
        createService();
        setStatic("running", Boolean.TRUE);
        AudioEngine engine = runningEngine();
        setField(service, "audio", engine);
        setField(service, "router", null);
        MainActivity activity = buildMainActivity();
        Shadows.shadowOf(activity).clearStartedServices();

        service.liveListener.onModelAudio(chunk((byte) 6));
        assertTrue(engine.isUplinkMuted());
        activity.handleMediaPause();
        idleMain();
        assertNull("일시정지 키로 말만 끊고 종료하지 않는다",
                Shadows.shadowOf(activity).getNextStartedService());
        assertTrue(LiveSessionService.isRunning());
        assertFalse((Boolean) field(service, "modelSpeaking"));
        assertFalse(engine.isUplinkMuted());

        // 다음 AI 말이 시작됐을 때 재생 키가 들어와도 마찬가지로 말만 끊는다.
        service.liveListener.onModelAudio(chunk((byte) 7));
        assertTrue(engine.isUplinkMuted());
        activity.handleMediaPlay();
        idleMain();
        assertNull("재생 키로도 말만 끊고 종료하지 않는다",
                Shadows.shadowOf(activity).getNextStartedService());
        assertTrue(LiveSessionService.isRunning());
        assertFalse((Boolean) field(service, "modelSpeaking"));
        assertFalse(engine.isUplinkMuted());
    }

    @Test
    public void mediaPauseEndsSessionWhenAiIsNotSpeaking() throws Exception {
        createService();
        setStatic("running", Boolean.TRUE);
        AudioEngine engine = runningEngine();
        setField(service, "audio", engine);
        MainActivity activity = buildMainActivity();
        Shadows.shadowOf(activity).clearStartedServices();

        assertFalse("말하지 않는 상태", service.isAiCurrentlySpeaking());
        activity.handleMediaPause();
        idleMain();

        Intent started = Shadows.shadowOf(activity).getNextStartedService();
        assertNotNull("대화가 살아 있고 AI가 조용하면 예전처럼 종료한다", started);
        assertEquals(LiveSessionService.ACTION_STOP, started.getAction());
        assertEquals(View.GONE,
                ((Button) activity.findViewById(R.id.bargeInButton)).getVisibility());
    }

    @Test
    public void mediaPlayEndsSessionWhenAiIsNotSpeaking() throws Exception {
        createService();
        setStatic("running", Boolean.TRUE);
        AudioEngine engine = runningEngine();
        setField(service, "audio", engine);
        MainActivity activity = buildMainActivity();
        Shadows.shadowOf(activity).clearStartedServices();

        assertFalse("말하지 않는 상태", service.isAiCurrentlySpeaking());
        activity.handleMediaPlay();
        idleMain();

        Intent started = Shadows.shadowOf(activity).getNextStartedService();
        assertNotNull("대화 중 재생 키는 예전처럼 종료로 이어 간다", started);
        assertEquals(LiveSessionService.ACTION_STOP, started.getAction());
    }
}
