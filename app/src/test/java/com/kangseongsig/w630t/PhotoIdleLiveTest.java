package com.kangseongsig.w630t;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.Manifest;
import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.os.Looper;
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

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 0.8.8 — 대기 중 [📸 찍어서 물어보기] → Gemini Live 대화 이어 가기 (화면·서비스 연결부 검증).
 *
 * <ul>
 *   <li>대화가 꺼져 있을 때 버튼을 누르면 ACTION_START + EXTRA_PHOTO_QUESTION 으로 서비스를 부른다</li>
 *   <li>API 키가 없으면 설정 화면으로 안내하고 서비스를 부르지 않는다</li>
 *   <li>권한이 없으면 요청했다가 허용되면 바로 사진→라이브 전환을 이어서 시작한다</li>
 *   <li>서비스는 사진이 오면 Live 를 열고, 준비되면 사진·질문을 넣고, 끊김·시간 초과 시 REST 로 폴백한다</li>
 *   <li>대화가 살아 있으면 화면이 대화 중(종료 버튼·진행 문구)으로 바뀐다</li>
 * </ul>
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class PhotoIdleLiveTest {

    private static final byte[] JPEG = new byte[]{(byte) 0xFF, (byte) 0xD8, 0x10, 0x20,
            (byte) 0xFF, (byte) 0xD9};
    private static final String QUESTION = "지금 이게 뭐야?";

    private Application app;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        Prefs.setApiKey(app, "");
        Prefs.setWakeWord(app, false);
        Prefs.setPhoneCamera(app, false);
        Prefs.setPreset(app, 0);
        Prefs.setSeenGuide(app, true);
        Prefs.setGlasses(app, "W630T", "AA:BB:CC:DD:EE:FF");
        Prefs.setRouteGlasses(app, true);
        Prefs.setSaveGallery(app, false);
        AppState.setVisible(false);
        LiveSessionService.exitKillsProcess = false;
        LiveSessionService.testHandoffCapture = null;
        LiveSessionService.testHandoffLive = null;
        LiveSessionService.testHandoffFallback = null;
        LiveSessionService.testHandoffTimeoutMs = 0L;
        LiveSessionService.testHandoffResponseTimeoutMs = 0L;
        LiveSessionService.testClient = null;
        AppExit.finishAll();
        grantAllAudioPermissions();
    }

    @After
    public void tearDown() {
        LiveSessionService.testHandoffCapture = null;
        LiveSessionService.testHandoffLive = null;
        LiveSessionService.testHandoffFallback = null;
        LiveSessionService.testHandoffTimeoutMs = 0L;
        LiveSessionService.testHandoffResponseTimeoutMs = 0L;
        LiveSessionService.testClient = null;
        LiveSessionService.exitKillsProcess = true;
        AppExit.finishAll();
    }

    private void grantAllAudioPermissions() {
        ShadowApplication shadowApp = Shadows.shadowOf(app);
        shadowApp.grantPermissions(
                Manifest.permission.RECORD_AUDIO,
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.POST_NOTIFICATIONS,
                Manifest.permission.NEARBY_WIFI_DEVICES,
                Manifest.permission.CAMERA);
    }

    /** 1.0.0 — 메인 메뉴의 [📸 찍어서 물어보기] 버튼은 제거되고 같은 경로(askPhoto)를 직접 부른다. */
    private Intent clearAndClickPhoto(MainActivity activity) {
        Shadows.shadowOf(activity).clearStartedServices();
        activity.askPhoto();
        return Shadows.shadowOf(activity).getNextStartedService();
    }

    // ---- 1. 화면: 대기 중 [📸 찍어서 물어보기] → 서비스에 사진 질문 전달 ----

    @Test
    public void idlePhotoClickStartsServiceWithPhotoQuestion() {
        Prefs.setApiKey(app, "test-key");
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();

        Intent started = clearAndClickPhoto(activity);

        assertNotNull("대기 중 사진 버튼은 서비스를 불러야 한다", started);
        assertEquals(LiveSessionService.ACTION_START, started.getAction());
        assertEquals("사진 질문이 서비스에 전달된다",
                PhotoAsk.DEFAULT_QUESTION,
                started.getStringExtra(LiveSessionService.EXTRA_PHOTO_QUESTION));
        assertTrue("안경으로 대화하기 설정이 전달된다",
                started.getBooleanExtra(LiveSessionService.EXTRA_ROUTE_GLASSES, false));
        TextView stage = activity.findViewById(R.id.photoStageText);
        assertEquals("1/4 안경 연결 중…", stage.getText().toString());
    }

    @Test
    public void idlePhotoClickWithoutKeyOpensSettingsAndDoesNotStartService() {
        Prefs.setApiKey(app, "");
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        Shadows.shadowOf(activity).clearNextStartedActivities();

        Intent serviceIntent = clearAndClickPhoto(activity);

        assertNull("키가 없으면 서비스를 부르지 않는다", serviceIntent);
        Intent next = Shadows.shadowOf(activity).getNextStartedActivity();
        assertNotNull("설정 화면으로 안내한다", next);
        assertEquals(SettingsActivity.class.getName(), next.getComponent().getClassName());
        TextView stage = activity.findViewById(R.id.photoStageText);
        assertEquals(app.getString(R.string.photo_live_no_key), stage.getText().toString());
    }

    @Test
    public void photoPermissionGrantContinuesPhotoLiveHandoff() throws Exception {
        Prefs.setApiKey(app, "test-key");
        Shadows.shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO);
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        Shadows.shadowOf(activity).clearStartedServices();

        activity.askPhoto();
        assertNull("권한을 물어보는 중에는 서비스를 부르지 않는다",
                Shadows.shadowOf(activity).getNextStartedService());
        assertNotNull("권한 요청이 나간다", Shadows.shadowOf(activity).getLastRequestedPermission());

        // 사용자가 권한 창에서 허용한 직후의 상태를 만든다(권한 응답 대기 중 → 허용됨).
        grantAllAudioPermissions();
        java.lang.reflect.Field pending =
                MainActivity.class.getDeclaredField("pendingPhotoLive");
        pending.setAccessible(true);
        pending.setBoolean(activity, true);
        activity.onRequestPermissionsResult(101, new String[]{Manifest.permission.RECORD_AUDIO},
                new int[]{android.content.pm.PackageManager.PERMISSION_GRANTED});

        Intent started = Shadows.shadowOf(activity).getNextStartedService();
        assertNotNull("권한 허용 뒤 사진→라이브 전환이 이어서 시작된다", started);
        assertEquals(LiveSessionService.ACTION_START, started.getAction());
        assertEquals(PhotoAsk.DEFAULT_QUESTION,
                started.getStringExtra(LiveSessionService.EXTRA_PHOTO_QUESTION));
    }

    @Test
    public void livePhotoStageShowsLiveConversationActive() {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();

        activity.onSession("대화 중", true);
        Button start = activity.findViewById(R.id.startButton);
        assertEquals("대화가 열리면 버튼이 대화 종료로 바뀐다",
                app.getString(R.string.main_stop), start.getText().toString());

        activity.onPhotoStage(4, PhotoLiveHandoff.STAGE_CONNECTED, 100);
        TextView stage = activity.findViewById(R.id.photoStageText);
        assertEquals(PhotoLiveHandoff.STAGE_CONNECTED, stage.getText().toString());

        activity.onOutputText("사과가 보여요.");
        TextView transcript = activity.findViewById(R.id.transcriptText);
        assertTrue("라이브 답변이 대화창에 남는다",
                transcript.getText().toString().contains("AI: 사과가 보여요."));
    }

    // ---- 2. 서비스: 사진 → Live 연결 → 사진 넣기 → 이어서 대화 ----

    private static final class FakeCapture implements PhotoLiveHandoff.Capture {
        Callback callback;
        int starts = 0;

        @Override
        public boolean start(Callback cb) {
            starts++;
            callback = cb;
            return true;
        }

        void deliver(byte[] jpeg) {
            assertNotNull(callback);
            callback.onPhoto(jpeg);
        }
    }

    private static final class FakeLive implements PhotoLiveHandoff.Live {
        boolean ready = false;
        boolean sendResult = true;
        int starts = 0;
        int stops = 0;
        int sends = 0;
        byte[] lastJpeg;
        String lastQuestion;

        @Override
        public boolean start() {
            starts++;
            return true;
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
    }

    private static final class RecordingListener implements LiveSessionService.Listener {
        final List<String> sessions = new ArrayList<>();
        final List<String> photoStages = new ArrayList<>();
        final List<String> outputs = new ArrayList<>();
        final List<String> errors = new ArrayList<>();

        @Override
        public void onSession(String status, boolean running) {
            sessions.add(status + "|" + running);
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
        public void onError(String message) {
            errors.add(message);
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

    private ServiceController<LiveSessionService> startIdlePhotoService(String question) {
        Intent intent = new Intent(app, LiveSessionService.class);
        intent.setAction(LiveSessionService.ACTION_START);
        intent.putExtra(LiveSessionService.EXTRA_ROUTE_GLASSES, true);
        intent.putExtra(LiveSessionService.EXTRA_PHOTO_QUESTION, question);
        ServiceController<LiveSessionService> controller =
                Robolectric.buildService(LiveSessionService.class, intent);
        controller.create().startCommand(0, 0);
        ShadowLooper.idleMainLooper();
        return controller;
    }

    @Test
    public void idlePhotoServiceCapturesThenOpensLiveAndSendsPhoto() {
        Prefs.setApiKey(app, "test-key");
        FakeCapture capture = new FakeCapture();
        FakeLive live = new FakeLive();
        FakeFallback fallback = new FakeFallback();
        LiveSessionService.testHandoffCapture = capture;
        LiveSessionService.testHandoffLive = live;
        LiveSessionService.testHandoffFallback = fallback;
        RecordingListener listener = new RecordingListener();
        LiveSessionService.addListener(listener);
        try {
            ServiceController<LiveSessionService> controller = startIdlePhotoService(QUESTION);
            LiveSessionService service = controller.get();

            assertEquals("사진을 먼저 찍는다", 1, capture.starts);
            assertEquals("사진이 오기 전에는 Live 를 열지 않는다", 0, live.starts);
            assertFalse("사진 전에는 대화 중이 아니다", LiveSessionService.isRunning());

            capture.deliver(JPEG);
            ShadowLooper.idleMainLooper();
            assertEquals("사진이 오면 Live 세션을 연다", 1, live.starts);
            assertEquals("Live 준비 전에는 사진을 보내지 않는다", 0, live.sends);

            // Gemini Live 초기화 완료(setupComplete)
            service.liveListener.onReady();
            ShadowLooper.idleMainLooper();

            assertEquals("준비되면 사진과 질문을 대화에 넣는다", 1, live.sends);
            assertArrayEquals(JPEG, live.lastJpeg);
            assertEquals(QUESTION, live.lastQuestion);
            assertEquals("폴백은 부르지 않는다", 0, fallback.jpegs.size());
            assertEquals("대화를 정리하지 않고 이어 간다", 0, live.stops);
            assertTrue(listener.sessions.contains("대화 중|true"));
            assertTrue("화면에 라이브 대화로 답변 중임을 알린다",
                    listener.photoStages.contains("4:" + PhotoLiveHandoff.STAGE_CONNECTED));

            // 사진에 대한 답이 나오면 "이어서 말로 물어보세요" 안내로 바꾼다.
            service.liveListener.onOutputTranscript("사과가 보여요.");
            ShadowLooper.idleMainLooper();
            assertTrue(listener.outputs.contains("사과가 보여요."));
            assertTrue(listener.photoStages.contains("4:" + PhotoLiveHandoff.STAGE_CHAT));

            controller.destroy();
        } finally {
            LiveSessionService.removeListener(listener);
        }
    }

    @Test
    public void idlePhotoServiceFallsBackToRestWhenLiveDisconnects() {
        Prefs.setApiKey(app, "test-key");
        FakeCapture capture = new FakeCapture();
        FakeLive live = new FakeLive();
        FakeFallback fallback = new FakeFallback();
        LiveSessionService.testHandoffCapture = capture;
        LiveSessionService.testHandoffLive = live;
        LiveSessionService.testHandoffFallback = fallback;
        RecordingListener listener = new RecordingListener();
        LiveSessionService.addListener(listener);
        try {
            ServiceController<LiveSessionService> controller = startIdlePhotoService(QUESTION);
            capture.deliver(JPEG);
            ShadowLooper.idleMainLooper();
            assertEquals(1, live.starts);

            // 연결이 준비되기 전에 실패(예: HTTP 403)
            controller.get().liveListener.onDisconnected("연결 실패 — HTTP 403");
            ShadowLooper.idleMainLooper();

            assertEquals("Live 세션을 정리한다", 1, live.stops);
            assertEquals("찍은 사진을 버리지 않고 REST 로 묻는다", 1, fallback.jpegs.size());
            assertArrayEquals(JPEG, fallback.jpegs.get(0));
            assertEquals(QUESTION, fallback.questions.get(0));
            assertEquals(0, live.sends);
            assertTrue(listener.photoStages.contains("4:" + PhotoLiveHandoff.STAGE_FALLBACK));

            controller.destroy();
        } finally {
            LiveSessionService.removeListener(listener);
        }
    }

    @Test
    public void idlePhotoServiceFallsBackToRestOnReadyTimeout() {
        Prefs.setApiKey(app, "test-key");
        LiveSessionService.testHandoffTimeoutMs = 500L;
        FakeCapture capture = new FakeCapture();
        FakeLive live = new FakeLive();
        FakeFallback fallback = new FakeFallback();
        LiveSessionService.testHandoffCapture = capture;
        LiveSessionService.testHandoffLive = live;
        LiveSessionService.testHandoffFallback = fallback;
        RecordingListener listener = new RecordingListener();
        LiveSessionService.addListener(listener);
        try {
            ServiceController<LiveSessionService> controller = startIdlePhotoService(QUESTION);
            capture.deliver(JPEG);
            ShadowLooper.idleMainLooper();
            assertEquals(1, live.starts);

            // 500ms 안에 준비되지 않으면(시험용 짧은 제한) 폴백한다.
            ShadowLooper.idleMainLooper(600L, TimeUnit.MILLISECONDS);

            assertEquals("시간 초과 시 세션을 정리한다", 1, live.stops);
            assertEquals(1, fallback.jpegs.size());
            assertArrayEquals(JPEG, fallback.jpegs.get(0));
            assertEquals(QUESTION, fallback.questions.get(0));
            assertEquals(0, live.sends);

            // 늦게 도착한 준비 이벤트는 무시한다.
            controller.get().liveListener.onReady();
            ShadowLooper.idleMainLooper();
            assertEquals(0, live.sends);
            assertEquals(1, fallback.jpegs.size());

            controller.destroy();
        } finally {
            LiveSessionService.removeListener(listener);
        }
    }

    @Test
    public void idlePhotoServiceWithoutApiKeyReportsErrorAndStops() {
        Prefs.setApiKey(app, "");
        FakeCapture capture = new FakeCapture();
        LiveSessionService.testHandoffCapture = capture;
        RecordingListener listener = new RecordingListener();
        LiveSessionService.addListener(listener);
        try {
            ServiceController<LiveSessionService> controller = startIdlePhotoService(QUESTION);

            assertEquals("사진을 찍지 않는다", 0, capture.starts);
            assertFalse(LiveSessionService.isRunning());
            assertTrue("서비스가 스스로 끝난다",
                    Shadows.shadowOf(controller.get()).isStoppedBySelf());
            assertTrue("키가 없다는 오류를 알린다",
                    listener.errors.contains(app.getString(R.string.session_no_key)));

            controller.destroy();
        } finally {
            LiveSessionService.removeListener(listener);
        }
    }

    // ---- 1.0.11: 대화 중 사진 질문(look_and_answer) 응답 대기 워치독 ----

    /** 대화 중 사진을 Live 로 보내는 클라이언트(준비됨·전송 성공). */
    private static final class FakeClient extends GeminiLiveClient {
        volatile boolean ready = true;
        volatile boolean sendResult = true;
        int sends = 0;
        byte[] lastJpeg;
        String lastQuestion;

        FakeClient() {
            super("test-key", Prefs.DEFAULT_MODEL, "", "", true, null);
        }

        @Override
        public boolean isReady() {
            return ready;
        }

        @Override
        public boolean sendImage(byte[] jpeg, String question) {
            sends++;
            lastJpeg = jpeg;
            lastQuestion = question;
            return ready && sendResult;
        }
    }

    private static void setServiceRunning(boolean value) throws Exception {
        java.lang.reflect.Field field = LiveSessionService.class.getDeclaredField("running");
        field.setAccessible(true);
        field.setBoolean(null, value);
    }

    @Test
    public void voicePhotoQuestionFallsBackToRestWhenLiveIsSilent() throws Exception {
        Prefs.setApiKey(app, "test-key");
        ServiceController<LiveSessionService> controller =
                Robolectric.buildService(LiveSessionService.class);
        LiveSessionService service = controller.create().get();
        FakeClient fake = new FakeClient();
        FakeFallback fallback = new FakeFallback();
        LiveSessionService.testClient = fake;
        LiveSessionService.testHandoffFallback = fallback;
        RecordingListener listener = new RecordingListener();
        LiveSessionService.addListener(listener);
        try {
            setServiceRunning(true);
            assertTrue(service.liveSinkForTest().sendImage(JPEG, QUESTION));
            assertEquals(1, fake.sends);
            assertArrayEquals(JPEG, fake.lastJpeg);
            assertEquals(QUESTION, fake.lastQuestion);

            ShadowLooper.idleMainLooper(PhotoLiveHandoff.DEFAULT_RESPONSE_TIMEOUT_MS - 500L,
                    TimeUnit.MILLISECONDS);
            assertEquals("아직 6초가 지나지 않아 폴백하지 않는다", 0, fallback.jpegs.size());

            ShadowLooper.idleMainLooper(1_000L, TimeUnit.MILLISECONDS);
            assertEquals("6초 안에 응답이 없으면 REST 로 폴백한다", 1, fallback.jpegs.size());
            assertArrayEquals("찍어 둔 사진 그대로 묻는다", JPEG, fallback.jpegs.get(0));
            assertEquals(QUESTION, fallback.questions.get(0));
        } finally {
            LiveSessionService.removeListener(listener);
            LiveSessionService.testClient = null;
            setServiceRunning(false);
            controller.destroy();
        }
    }

    @Test
    public void voicePhotoQuestionDoesNotFallBackWhenLiveAudioResponds() throws Exception {
        Prefs.setApiKey(app, "test-key");
        ServiceController<LiveSessionService> controller =
                Robolectric.buildService(LiveSessionService.class);
        LiveSessionService service = controller.create().get();
        FakeClient fake = new FakeClient();
        FakeFallback fallback = new FakeFallback();
        LiveSessionService.testClient = fake;
        LiveSessionService.testHandoffFallback = fallback;
        try {
            setServiceRunning(true);
            assertTrue(service.liveSinkForTest().sendImage(JPEG, QUESTION));

            service.liveListener.onModelAudio(new byte[480]);
            ShadowLooper.idleMainLooper(PhotoLiveHandoff.DEFAULT_RESPONSE_TIMEOUT_MS + 1_000L,
                    TimeUnit.MILLISECONDS);

            assertEquals("응답이 시작됐으면 REST 로 되묻지 않는다", 0, fallback.jpegs.size());
        } finally {
            LiveServerCleanup.reset(controller);
        }
        LiveSessionService.testClient = null;
        LiveSessionService.testHandoffFallback = null;
    }

    @Test
    public void voicePhotoQuestionDoesNotFallBackWhenLiveSubtitleResponds() throws Exception {
        Prefs.setApiKey(app, "test-key");
        ServiceController<LiveSessionService> controller =
                Robolectric.buildService(LiveSessionService.class);
        LiveSessionService service = controller.create().get();
        FakeClient fake = new FakeClient();
        FakeFallback fallback = new FakeFallback();
        LiveSessionService.testClient = fake;
        LiveSessionService.testHandoffFallback = fallback;
        try {
            setServiceRunning(true);
            assertTrue(service.liveSinkForTest().sendImage(JPEG, QUESTION));

            service.liveListener.onOutputTranscript("사과가 보여요.");
            ShadowLooper.idleMainLooper(PhotoLiveHandoff.DEFAULT_RESPONSE_TIMEOUT_MS + 1_000L,
                    TimeUnit.MILLISECONDS);

            assertEquals("자막 응답이 시작됐으면 REST 로 되묻지 않는다", 0, fallback.jpegs.size());
        } finally {
            LiveServerCleanup.reset(controller);
        }
        LiveSessionService.testClient = null;
        LiveSessionService.testHandoffFallback = null;
    }

    @Test
    public void voicePhotoQuestionFallsBackWhenLiveRejectsSendOrIsNotReady() throws Exception {
        Prefs.setApiKey(app, "test-key");
        ServiceController<LiveSessionService> controller =
                Robolectric.buildService(LiveSessionService.class);
        LiveSessionService service = controller.create().get();
        FakeClient fake = new FakeClient();
        FakeFallback fallback = new FakeFallback();
        LiveSessionService.testClient = fake;
        LiveSessionService.testHandoffFallback = fallback;
        try {
            setServiceRunning(true);
            fake.ready = false;
            assertFalse("Live 가 준비 전이면 보내지 않는다", service.liveSinkForTest().isReady());
            assertFalse(service.liveSinkForTest().sendImage(JPEG, QUESTION));
            fake.ready = true;
            fake.sendResult = false;
            assertFalse("전송 실패면 false", service.liveSinkForTest().sendImage(JPEG, QUESTION));
            ShadowLooper.idleMainLooper(PhotoLiveHandoff.DEFAULT_RESPONSE_TIMEOUT_MS + 1_000L,
                    TimeUnit.MILLISECONDS);
            assertEquals("전송하지 못한 경우엔 워치독 폴백이 따로 돌지 않는다", 0, fallback.jpegs.size());
        } finally {
            LiveServerCleanup.reset(controller);
        }
        LiveSessionService.testClient = null;
        LiveSessionService.testHandoffFallback = null;
    }

    /** 시험 끝 정리: 실행 플래그를 내리고 서비스를 내린다. */
    private static final class LiveServerCleanup {
        static void reset(ServiceController<LiveSessionService> controller) {
            try {
                setServiceRunning(false);
            } catch (Exception ignored) {
            }
            try {
                controller.destroy();
            } catch (Exception ignored) {
            }
        }
    }
}
