package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.Manifest;
import android.app.Application;
import android.content.Intent;
import android.media.session.PlaybackState;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.View;
import android.widget.Button;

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

import java.lang.reflect.Field;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 0.9.14 — 안경 다리 터치(블루투스 미디어 버튼) → MediaSession 검증.
 *
 * <ul>
 *   <li>MediaSession 이 미디어 버튼 라우터에 고를 수 있도록 재생 상태({@link PlaybackState})를
 *       대화 중에는 {@code STATE_PLAYING}(PLAY·PAUSE·PLAY_PAUSE·STOP), 대기 중에는
 *       {@code STATE_PAUSED}(PLAY·PLAY_PAUSE)로 맞춘다</li>
 *   <li>재생 상태는 대화 시작/종료·세션 상태 알림마다 따라 바뀐다</li>
 *   <li>{@code onMediaButtonEvent()} 가 {@code KEYCODE_HEADSETHOOK}·{@code KEYCODE_MEDIA_PLAY_PAUSE}·
 *       {@code KEYCODE_MEDIA_PLAY}·{@code KEYCODE_MEDIA_PAUSE}·{@code KEYCODE_MEDIA_STOP} 를 직접
 *       해석해 AI 말 중이면 {@code bargeInNow()}, 조용하면 {@code stopLive()}, 대기 중이면
 *       {@code startLive()} 로 보낸다</li>
 *   <li>{@code ACTION_UP}·{@code repeatCount > 0} 은 동작 없이 소비만 하고, 우리 키가 아닌
 *       키는 기본 처리로 넘긴다</li>
 * </ul>
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class MediaSessionKeyTest {

    private Application app;
    private ServiceController<LiveSessionService> serviceController;
    private LiveSessionService service;
    private ActivityController<MainActivity> activityController;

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

    /** 서비스를 대화 중 상태로 만들고, AI 가 말하게(AudioEngine 재생) 한다. */
    private AudioEngine startSessionSpeaking() throws Exception {
        createService();
        setStatic("running", Boolean.TRUE);
        AudioEngine engine = runningEngine();
        setField(service, "audio", engine);
        setField(service, "router", null);
        service.liveListener.onModelAudio(chunk((byte) 11));
        assertTrue("준비: AI 가 말하는 중", service.isAiCurrentlySpeaking());
        return engine;
    }

    /** 서비스를 대화 중이지만 AI 가 조용한 상태로 만든다. */
    private void startSessionQuiet() throws Exception {
        createService();
        setStatic("running", Boolean.TRUE);
        AudioEngine engine = runningEngine();
        setField(service, "audio", engine);
        setField(service, "router", null);
        assertFalse("준비: AI 가 조용함", service.isAiCurrentlySpeaking());
    }

    /** 실제 MediaSession.Callback.onMediaButtonEvent() 로 미디어 키 인텐트를 보낸다. */
    private boolean sendKey(MainActivity activity, int keyCode, int action, int repeatCount) {
        Intent intent = new Intent(Intent.ACTION_MEDIA_BUTTON);
        intent.putExtra(Intent.EXTRA_KEY_EVENT,
                new KeyEvent(0L, 0L, action, keyCode, repeatCount, 0));
        boolean handled = activity.mediaSessionCallback().onMediaButtonEvent(intent);
        idleMain();
        return handled;
    }

    private boolean sendKeyDown(MainActivity activity, int keyCode) {
        return sendKey(activity, keyCode, KeyEvent.ACTION_DOWN, 0);
    }

    // ---- 1. PlaybackState (미디어 버튼 라우터가 우리 세션을 고르는 조건) ----

    @Test
    public void buildPlaybackStatePlayingMatchesMediaRouterRequirements() {
        PlaybackState state = MainActivity.buildPlaybackState(true);
        assertEquals("대화 중에는 재생 중으로 보여야 라우터가 고른다",
                PlaybackState.STATE_PLAYING, state.getState());
        long expected = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE
                | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_STOP;
        assertEquals("재생 중 가능한 동작", expected, state.getActions());
        assertEquals("재생 속도", 1.0f, state.getPlaybackSpeed(), 0.0001f);
    }

    @Test
    public void buildPlaybackStateIdleIsPausedWithPlayActions() {
        PlaybackState state = MainActivity.buildPlaybackState(false);
        assertEquals("대기 중에는 일시정지 상태", PlaybackState.STATE_PAUSED, state.getState());
        long expected = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PLAY_PAUSE;
        assertEquals("대기 중 가능한 동작", expected, state.getActions());
    }

    @Test
    public void idleActivityAppliesPausedPlaybackState() {
        MainActivity activity = buildMainActivity();
        assertNotNull("MediaSession 콜백이 만들어져야 한다", activity.mediaSessionCallback());
        PlaybackState state = activity.mediaPlaybackState();
        assertNotNull("PlaybackState 를 반드시 넣어야 한다", state);
        assertEquals(PlaybackState.STATE_PAUSED, state.getState());
        assertEquals(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PLAY_PAUSE,
                state.getActions());
    }

    @Test
    public void runningActivityAppliesPlayingPlaybackState() throws Exception {
        startSessionQuiet();
        MainActivity activity = buildMainActivity();
        PlaybackState state = activity.mediaPlaybackState();
        assertNotNull(state);
        assertEquals("대화 중에는 STATE_PLAYING", PlaybackState.STATE_PLAYING, state.getState());
        long expected = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE
                | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_STOP;
        assertEquals(expected, state.getActions());
    }

    @Test
    public void playbackStateFollowsSessionStatusChanges() throws Exception {
        MainActivity activity = buildMainActivity();
        assertEquals(PlaybackState.STATE_PAUSED, activity.mediaPlaybackState().getState());

        activity.onSession("대화 중", true);
        idleMain();
        assertEquals("대화가 시작되면 STATE_PLAYING",
                PlaybackState.STATE_PLAYING, activity.mediaPlaybackState().getState());

        activity.onSession("대기 중", false);
        idleMain();
        assertEquals("대화가 끝나면 STATE_PAUSED",
                PlaybackState.STATE_PAUSED, activity.mediaPlaybackState().getState());
    }

    // ---- 2. AI 가 말하는 중: 모든 미디어 키가 말만 끊는다(bargeInNow) ----

    @Test
    public void headsethookDuringAiSpeechBargesInWithoutStoppingSession() throws Exception {
        AudioEngine engine = startSessionSpeaking();
        MainActivity activity = buildMainActivity();
        Shadows.shadowOf(activity).clearStartedServices();
        assertTrue("준비: 업링크 잠김", engine.isUplinkMuted());

        boolean handled = sendKeyDown(activity, KeyEvent.KEYCODE_HEADSETHOOK);

        assertTrue("HEADSETHOOK 을 소비해야 유튜브로 넘어가지 않는다", handled);
        assertNull("대화 종료 인텐트를 보내지 않는다",
                Shadows.shadowOf(activity).getNextStartedService());
        assertTrue("세션은 계속 대화 중", LiveSessionService.isRunning());
        assertFalse("AI 말을 바로 끊는다", service.isAiCurrentlySpeaking());
        assertFalse("마이크 업링크를 바로 연다", engine.isUplinkMuted());
    }

    @Test
    public void mediaPlayPauseDuringAiSpeechBargesInWithoutStoppingSession() throws Exception {
        AudioEngine engine = startSessionSpeaking();
        MainActivity activity = buildMainActivity();
        Shadows.shadowOf(activity).clearStartedServices();

        boolean handled = sendKeyDown(activity, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE);

        assertTrue(handled);
        assertNull("대화 종료 인텐트를 보내지 않는다",
                Shadows.shadowOf(activity).getNextStartedService());
        assertTrue(LiveSessionService.isRunning());
        assertFalse(service.isAiCurrentlySpeaking());
        assertFalse(engine.isUplinkMuted());
    }

    @Test
    public void mediaPauseDuringAiSpeechBargesIn() throws Exception {
        AudioEngine engine = startSessionSpeaking();
        MainActivity activity = buildMainActivity();
        Shadows.shadowOf(activity).clearStartedServices();

        boolean handled = sendKeyDown(activity, KeyEvent.KEYCODE_MEDIA_PAUSE);

        assertTrue(handled);
        assertNull(Shadows.shadowOf(activity).getNextStartedService());
        assertTrue(LiveSessionService.isRunning());
        assertFalse(service.isAiCurrentlySpeaking());
        assertFalse(engine.isUplinkMuted());
    }

    @Test
    public void mediaPlayDuringAiSpeechBargesIn() throws Exception {
        AudioEngine engine = startSessionSpeaking();
        MainActivity activity = buildMainActivity();
        Shadows.shadowOf(activity).clearStartedServices();

        boolean handled = sendKeyDown(activity, KeyEvent.KEYCODE_MEDIA_PLAY);

        assertTrue(handled);
        assertNull(Shadows.shadowOf(activity).getNextStartedService());
        assertTrue(LiveSessionService.isRunning());
        assertFalse(service.isAiCurrentlySpeaking());
        assertFalse(engine.isUplinkMuted());
    }

    @Test
    public void mediaStopDuringAiSpeechBargesIn() throws Exception {
        AudioEngine engine = startSessionSpeaking();
        MainActivity activity = buildMainActivity();
        Shadows.shadowOf(activity).clearStartedServices();

        boolean handled = sendKeyDown(activity, KeyEvent.KEYCODE_MEDIA_STOP);

        assertTrue(handled);
        assertNull(Shadows.shadowOf(activity).getNextStartedService());
        assertTrue(LiveSessionService.isRunning());
        assertFalse(service.isAiCurrentlySpeaking());
        assertFalse(engine.isUplinkMuted());
    }

    // ---- 3. 대화 중이지만 AI 가 조용함: 미디어 키가 대화를 종료한다(stopLive) ----

    @Test
    public void headsethookWhenQuietStopsLive() throws Exception {
        startSessionQuiet();
        MainActivity activity = buildMainActivity();
        Shadows.shadowOf(activity).clearStartedServices();

        boolean handled = sendKeyDown(activity, KeyEvent.KEYCODE_HEADSETHOOK);

        assertTrue(handled);
        Intent started = Shadows.shadowOf(activity).getNextStartedService();
        assertNotNull("조용할 때 HEADSETHOOK 은 대화를 종료한다", started);
        assertEquals(LiveSessionService.ACTION_STOP, started.getAction());
        assertEquals("화면 버튼도 숨김으로 바뀐다", View.GONE,
                ((Button) activity.findViewById(R.id.bargeInButton)).getVisibility());
        assertEquals("MediaSession 도 대기 상태로 돌린다",
                PlaybackState.STATE_PAUSED, activity.mediaPlaybackState().getState());
    }

    @Test
    public void mediaPlayPauseWhenQuietStopsLive() throws Exception {
        startSessionQuiet();
        MainActivity activity = buildMainActivity();
        Shadows.shadowOf(activity).clearStartedServices();

        boolean handled = sendKeyDown(activity, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE);

        assertTrue(handled);
        Intent started = Shadows.shadowOf(activity).getNextStartedService();
        assertNotNull(started);
        assertEquals(LiveSessionService.ACTION_STOP, started.getAction());
    }

    @Test
    public void mediaPauseWhenQuietStopsLive() throws Exception {
        startSessionQuiet();
        MainActivity activity = buildMainActivity();
        Shadows.shadowOf(activity).clearStartedServices();

        boolean handled = sendKeyDown(activity, KeyEvent.KEYCODE_MEDIA_PAUSE);

        assertTrue(handled);
        Intent started = Shadows.shadowOf(activity).getNextStartedService();
        assertNotNull(started);
        assertEquals(LiveSessionService.ACTION_STOP, started.getAction());
    }

    @Test
    public void mediaStopWhenQuietStopsLive() throws Exception {
        startSessionQuiet();
        MainActivity activity = buildMainActivity();
        Shadows.shadowOf(activity).clearStartedServices();

        boolean handled = sendKeyDown(activity, KeyEvent.KEYCODE_MEDIA_STOP);

        assertTrue(handled);
        Intent started = Shadows.shadowOf(activity).getNextStartedService();
        assertNotNull(started);
        assertEquals(LiveSessionService.ACTION_STOP, started.getAction());
    }

    @Test
    public void onStopCallbackAlsoStopsLive() throws Exception {
        startSessionQuiet();
        MainActivity activity = buildMainActivity();
        Shadows.shadowOf(activity).clearStartedServices();

        activity.mediaSessionCallback().onStop();
        idleMain();

        Intent started = Shadows.shadowOf(activity).getNextStartedService();
        assertNotNull("MediaSession onStop() 도 대화를 종료한다", started);
        assertEquals(LiveSessionService.ACTION_STOP, started.getAction());
    }

    // ---- 4. 대기 중: 재생 계열 키만 대화를 시작한다(startLive) ----

    @Test
    public void headsethookWhenIdleStartsLive() {
        MainActivity activity = buildMainActivity();
        Shadows.shadowOf(activity).clearStartedServices();

        boolean handled = sendKeyDown(activity, KeyEvent.KEYCODE_HEADSETHOOK);

        assertTrue(handled);
        Intent started = Shadows.shadowOf(activity).getNextStartedService();
        assertNotNull("대기 중 HEADSETHOOK 은 대화를 시작한다", started);
        assertEquals(LiveSessionService.ACTION_START, started.getAction());
        assertEquals("MediaSession 도 재생 중으로 바꾼다",
                PlaybackState.STATE_PLAYING, activity.mediaPlaybackState().getState());
    }

    @Test
    public void mediaPlayPauseAndPlayWhenIdleStartLive() {
        int[] startKeys = {KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY};
        MainActivity activity = buildMainActivity();
        for (int keyCode : startKeys) {
            Shadows.shadowOf(activity).clearStartedServices();

            boolean handled = sendKeyDown(activity, keyCode);

            assertTrue("키 " + keyCode + " 소비", handled);
            Intent started = Shadows.shadowOf(activity).getNextStartedService();
            assertNotNull("대기 중 키 " + keyCode + " 는 대화를 시작한다", started);
            assertEquals(LiveSessionService.ACTION_START, started.getAction());
            assertEquals("MediaSession 도 재생 중으로 바꾼다",
                    PlaybackState.STATE_PLAYING, activity.mediaPlaybackState().getState());
            // 실제 서비스는 돌지 않으므로 다음 키도 대기 중으로 다시 본다.
            activity.onSession("대기 중", false);
            idleMain();
        }
    }

    @Test
    public void pauseAndStopWhenIdleDoNothingButAreConsumed() {
        int[] idleIgnoredKeys = {KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_STOP};
        MainActivity activity = buildMainActivity();
        for (int keyCode : idleIgnoredKeys) {
            Shadows.shadowOf(activity).clearStartedServices();

            boolean handled = sendKeyDown(activity, keyCode);

            assertTrue("우리 키는 소비한다", handled);
            assertNull("대기 중 일시정지·정지는 아무 것도 시작하지 않는다",
                    Shadows.shadowOf(activity).getNextStartedService());
            assertEquals(PlaybackState.STATE_PAUSED, activity.mediaPlaybackState().getState());
        }
    }

    // ---- 5. 무시해야 하는 입력: ACTION_UP · repeatCount > 0 · 모르는 키 ----

    @Test
    public void actionUpIsIgnoredWhileAiIsSpeaking() throws Exception {
        startSessionSpeaking();
        MainActivity activity = buildMainActivity();
        Shadows.shadowOf(activity).clearStartedServices();

        boolean handled = sendKey(activity, KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.ACTION_UP, 0);

        assertTrue("우리 키의 떼는 이벤트도 소비한다", handled);
        assertNull("떼는 순간에는 서비스를 부르지 않는다",
                Shadows.shadowOf(activity).getNextStartedService());
        assertTrue("AI 는 계속 말한다", service.isAiCurrentlySpeaking());
        assertTrue(LiveSessionService.isRunning());
    }

    @Test
    public void actionUpIsIgnoredWhileIdle() {
        MainActivity activity = buildMainActivity();
        Shadows.shadowOf(activity).clearStartedServices();

        boolean handled = sendKey(activity, KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.ACTION_UP, 0);

        assertTrue(handled);
        assertNull("대기 중 ACTION_UP 으로 대화를 시작하지 않는다",
                Shadows.shadowOf(activity).getNextStartedService());
        assertEquals(PlaybackState.STATE_PAUSED, activity.mediaPlaybackState().getState());
    }

    @Test
    public void repeatedKeyDownIsIgnoredWhileAiIsSpeaking() throws Exception {
        startSessionSpeaking();
        MainActivity activity = buildMainActivity();
        Shadows.shadowOf(activity).clearStartedServices();

        boolean handled = sendKey(activity, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                KeyEvent.ACTION_DOWN, 1);

        assertTrue(handled);
        assertNull("길게 눌러 반복되는 키는 동작하지 않는다",
                Shadows.shadowOf(activity).getNextStartedService());
        assertTrue("AI 는 계속 말한다", service.isAiCurrentlySpeaking());
    }

    @Test
    public void repeatedKeyDownIsIgnoredWhileQuiet() throws Exception {
        startSessionQuiet();
        MainActivity activity = buildMainActivity();
        Shadows.shadowOf(activity).clearStartedServices();

        boolean handled = sendKey(activity, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                KeyEvent.ACTION_DOWN, 2);

        assertTrue(handled);
        assertNull("반복 키로 대화를 종료하지 않는다",
                Shadows.shadowOf(activity).getNextStartedService());
    }

    @Test
    public void unknownKeyCodeIsNotHandled() throws Exception {
        startSessionQuiet();
        MainActivity activity = buildMainActivity();
        Shadows.shadowOf(activity).clearStartedServices();

        boolean handled = sendKeyDown(activity, KeyEvent.KEYCODE_VOLUME_UP);

        assertFalse("우리 키가 아니면 기본 처리로 넘긴다", handled);
        assertNull(Shadows.shadowOf(activity).getNextStartedService());
    }

    @Test
    public void missingKeyEventDoesNotCrashOrConsume() {
        MainActivity activity = buildMainActivity();
        Shadows.shadowOf(activity).clearStartedServices();

        boolean handled = activity.mediaSessionCallback()
                .onMediaButtonEvent(new Intent(Intent.ACTION_MEDIA_BUTTON));
        idleMain();

        assertFalse("키가 없는 인텐트는 처리하지 않는다", handled);
        assertNull(Shadows.shadowOf(activity).getNextStartedService());
    }

    @Test
    public void statusAfterBargeInKeepsPlayingPlaybackState() throws Exception {
        startSessionSpeaking();
        MainActivity activity = buildMainActivity();
        Shadows.shadowOf(activity).clearStartedServices();

        sendKeyDown(activity, KeyEvent.KEYCODE_HEADSETHOOK);
        idleMain();
        idleFor(LiveSessionService.BARGE_IN_STATUS_RESET_MS + 10L);
        idleMain();

        assertTrue("말 끊기 뒤에도 세션은 대화 중", LiveSessionService.isRunning());
        assertEquals("MediaSession 은 계속 STATE_PLAYING",
                PlaybackState.STATE_PLAYING, activity.mediaPlaybackState().getState());
    }
}
