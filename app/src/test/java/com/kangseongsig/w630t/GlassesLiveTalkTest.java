package com.kangseongsig.w630t;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.Manifest;
import android.app.Application;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.Looper;
import android.view.SurfaceView;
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
import org.robolectric.shadows.ShadowActivity;
import org.robolectric.shadows.ShadowApplication;
import org.robolectric.shadows.ShadowLooper;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 0.9.3 — 📡 안경 실시간 화면의 [🎙️ 라이브 대화] 시험(Robolectric).
 *
 * <ul>
 *   <li>영상이 나오기 전에는 누르면 안내만 하고 서비스를 부르지 않는다</li>
 *   <li>API 키가 없거나 마이크 권한이 없으면 분명히 안내/요청하고, 허용되면 이어서 시작한다</li>
 *   <li>시작하면 ACTION_START(안경 경로)로 라이브 세션을 열고 버튼이 [🛑 라이브 종료] 로 바뀐다</li>
 *   <li>라이브 상태 줄이 "🎙️ 라이브 연결 중..." → "🎙️ 라이브 대화 중" + 최신 답변 조각으로 바뀐다</li>
 *   <li>1.8초마다 안경 화면을 PixelCopy 로 캡처해 라이브 세션으로 넘긴다(겹침·미준비 시 건너뜀)</li>
 *   <li>토글 끄기·[■ 종료]·onDestroy 시 프레임 타이머를 멈추고 이 화면에서 연 라이브 세션만 종료한다</li>
 *   <li>캡처 비트맵을 최대 640px 폭 · JPEG 품질 75 로 줄여 압축한다</li>
 * </ul>
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class GlassesLiveTalkTest {

    private static final byte[] JPEG = new byte[]{(byte) 0xFF, (byte) 0xD8, 0x11, 0x22,
            (byte) 0xFF, (byte) 0xD9};
    private static final byte[] JPEG2 = new byte[]{(byte) 0xFF, (byte) 0xD8, 0x33, 0x44,
            (byte) 0xFF, (byte) 0xD9};
    private static final String URL = "rtsp://192.168.31.1:8554/ch0";

    private Application app;
    private ServiceController<LiveSessionService> serviceController;
    private LiveSessionService service;
    private FakeGeminiClient fakeClient;
    private FakeCapture defaultCapture;

    /** GeminiLiveClient 대신 준비 상태·보낸 프레임·보낸 문장을 기록한다. */
    private static final class FakeGeminiClient extends GeminiLiveClient {
        volatile boolean ready = true;
        final List<byte[]> frames = new ArrayList<>();
        final List<String> texts = new ArrayList<>();

        FakeGeminiClient() {
            super("test-key", Prefs.DEFAULT_MODEL, "", "", false, null);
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
            frames.add(jpeg);
            return true;
        }

        @Override
        public void sendText(String text) {
            texts.add(text);
        }
    }

    /** PixelCopy 대신 캡처 횟수를 세고, 시험이 원할 때 콜백을 돌려준다. */
    private static final class FakeCapture implements GlassesLivePreviewActivity.LiveFrameCapture {
        int calls;
        Callback pending;
        final List<SurfaceView> views = new ArrayList<>();

        @Override
        public void capture(SurfaceView view, Callback callback) {
            calls++;
            pending = callback;
            views.add(view);
        }

        void deliver(byte[] jpeg) {
            Callback cb = pending;
            pending = null;
            assertNotNull("캡처 콜백이 없다", cb);
            cb.onFrame(jpeg);
        }
    }

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        Prefs.setApiKey(app, "");
        Prefs.setWakeWord(app, false);
        Prefs.setPhoneCamera(app, false);
        Prefs.setPreset(app, 0);
        Prefs.setSeenGuide(app, true);
        Prefs.setRouteGlasses(app, true);
        Prefs.setGlasses(app, "", "");
        AppState.setVisible(false);
        LiveSessionService.exitKillsProcess = false;
        LiveSessionService.testClient = null;
        // 실제 PixelCopy 대신 테스트용 캡처를 기본으로 끼운다(테스트 중 우연히 캡처가 돌아도 안전).
        defaultCapture = new FakeCapture();
        GlassesLivePreviewActivity.testFrameCapture = defaultCapture;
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
        GlassesLivePreviewActivity.testFrameCapture = null;
        LiveSessionService.testClient = null;
        GlassesLivePreview.stop();
        if (serviceController != null) {
            try {
                serviceController.destroy();
            } catch (Exception ignored) {
            }
            serviceController = null;
        }
        service = null;
        fakeClient = null;
        LiveSessionService.exitKillsProcess = true;
        AppExit.finishAll();
    }

    private void startFakeService() {
        LiveSessionService.testClient = fakeClient = new FakeGeminiClient();
        serviceController = Robolectric.buildService(LiveSessionService.class);
        service = serviceController.create().get();
        assertSame("서비스가 현재 인스턴스로 잡힌다", service, LiveSessionService.current());
    }

    private void idleMain() {
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    private void idleFor(long ms) {
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS);
    }

    private ActivityController<GlassesLivePreviewActivity> controller;

    /** 화면을 열고(안경 미등록 → 빠른 오류 상태), 영상이 나온 상태로 만든다. */
    private GlassesLivePreviewActivity openActivityWithVideo() throws Exception {
        controller = Robolectric.buildActivity(GlassesLivePreviewActivity.class).setup();
        GlassesLivePreviewActivity activity = controller.get();
        Button retry = activity.findViewById(R.id.liveRetryButton);
        long deadline = System.currentTimeMillis() + 5_000;
        while (System.currentTimeMillis() < deadline && retry.getVisibility() != View.VISIBLE) {
            Thread.sleep(20);
            idleMain();
        }
        assertEquals("안경 미등록 오류 상태가 된다", View.VISIBLE, retry.getVisibility());
        activity.onPlaying(URL, 1600, 1200);
        idleMain();
        Button ask = activity.findViewById(R.id.liveAskButton);
        assertTrue("영상이 나오면 묻기 버튼이 켜진다", ask.isEnabled());
        return activity;
    }

    private Intent clickTalkAndTakeServiceIntent(GlassesLivePreviewActivity activity) {
        Shadows.shadowOf(activity).clearStartedServices();
        activity.findViewById(R.id.liveTalkButton).performClick();
        idleMain();
        return Shadows.shadowOf(activity).getNextStartedService();
    }

    private static void setServiceRunning(boolean value) throws Exception {
        Field field = LiveSessionService.class.getDeclaredField("running");
        field.setAccessible(true);
        field.setBoolean(null, value);
    }

    // ---- 1. 버튼·안내 ----

    @Test
    public void talkButtonExistsAndPromptsBeforeVideo() throws Exception {
        controller = Robolectric.buildActivity(GlassesLivePreviewActivity.class).setup();
        GlassesLivePreviewActivity activity = controller.get();
        Button retry = activity.findViewById(R.id.liveRetryButton);
        long deadline = System.currentTimeMillis() + 5_000;
        while (System.currentTimeMillis() < deadline && retry.getVisibility() != View.VISIBLE) {
            Thread.sleep(20);
            idleMain();
        }
        Button talk = activity.findViewById(R.id.liveTalkButton);
        TextView conversation = activity.findViewById(R.id.liveConversationText);
        assertNotNull("🎙️ 라이브 대화 버튼이 있다", talk);
        assertEquals("🎙️ 라이브 대화", talk.getText().toString());
        assertEquals("라이브 전에는 상태 줄이 숨겨져 있다", View.GONE, conversation.getVisibility());

        Intent started = clickTalkAndTakeServiceIntent(activity);
        assertNull("영상이 나오기 전에는 서비스를 부르지 않는다", started);
        assertEquals("영상이 나온 뒤에 누르라고 안내한다",
                app.getString(R.string.live_talk_wait_video), conversation.getText().toString());
        assertEquals("라이브가 시작되지 않으므로 버튼은 그대로", "🎙️ 라이브 대화", talk.getText().toString());
    }

    @Test
    public void talkWithoutApiKeyShowsPromptAndDoesNotStartService() throws Exception {
        Prefs.setApiKey(app, "");
        GlassesLivePreviewActivity activity = openActivityWithVideo();
        Button talk = activity.findViewById(R.id.liveTalkButton);
        TextView conversation = activity.findViewById(R.id.liveConversationText);

        Intent started = clickTalkAndTakeServiceIntent(activity);
        assertNull("API 키가 없으면 서비스를 부르지 않는다", started);
        assertEquals(app.getString(R.string.live_talk_no_key), conversation.getText().toString());
        assertEquals("🎙️ 라이브 대화", talk.getText().toString());
    }

    @Test
    public void talkRequestsMicPermissionAndContinuesWhenGranted() throws Exception {
        Prefs.setApiKey(app, "test-key");
        Shadows.shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO);
        GlassesLivePreviewActivity activity = openActivityWithVideo();
        ShadowActivity shadowActivity = Shadows.shadowOf(activity);

        Intent started = clickTalkAndTakeServiceIntent(activity);
        assertNull("권한을 묻는 중에는 서비스를 부르지 않는다", started);
        assertNotNull("마이크 권한 요청이 나간다", shadowActivity.getLastRequestedPermission());

        // 사용자가 권한 창에서 [허용]을 누른 직후
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO);
        activity.onRequestPermissionsResult(GlassesLivePreviewActivity.REQUEST_LIVE_AUDIO,
                new String[]{Manifest.permission.RECORD_AUDIO},
                new int[]{android.content.pm.PackageManager.PERMISSION_GRANTED});
        idleMain();

        Intent afterGrant = Shadows.shadowOf(activity).getNextStartedService();
        assertNotNull("권한 허용 뒤 라이브 대화가 이어서 시작된다", afterGrant);
        assertEquals(LiveSessionService.ACTION_START, afterGrant.getAction());
        assertTrue(afterGrant.getBooleanExtra(LiveSessionService.EXTRA_ROUTE_GLASSES, false));
        Button talk = activity.findViewById(R.id.liveTalkButton);
        assertEquals("🛑 라이브 종료", talk.getText().toString());
    }

    @Test
    public void micPermissionDeniedShowsPrompt() throws Exception {
        Prefs.setApiKey(app, "test-key");
        Shadows.shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO);
        GlassesLivePreviewActivity activity = openActivityWithVideo();
        clickTalkAndTakeServiceIntent(activity);
        activity.onRequestPermissionsResult(GlassesLivePreviewActivity.REQUEST_LIVE_AUDIO,
                new String[]{Manifest.permission.RECORD_AUDIO},
                new int[]{android.content.pm.PackageManager.PERMISSION_DENIED});
        idleMain();
        TextView conversation = activity.findViewById(R.id.liveConversationText);
        assertEquals(app.getString(R.string.live_talk_need_mic), conversation.getText().toString());
        assertEquals("🎙️ 라이브 대화",
                ((Button) activity.findViewById(R.id.liveTalkButton)).getText().toString());
    }

    // ---- 2. 라이브 세션 시작·상태 줄·자막 ----

    @Test
    public void talkStartsLiveSessionAndShowsStatusAndTranscript() throws Exception {
        Prefs.setApiKey(app, "test-key");
        startFakeService();
        GlassesLivePreviewActivity activity = openActivityWithVideo();
        Button talk = activity.findViewById(R.id.liveTalkButton);
        TextView conversation = activity.findViewById(R.id.liveConversationText);

        Intent started = clickTalkAndTakeServiceIntent(activity);
        assertNotNull("라이브 버튼은 서비스를 부른다", started);
        assertEquals(LiveSessionService.ACTION_START, started.getAction());
        assertTrue("안경으로 대화하기 설정이 전달된다",
                started.getBooleanExtra(LiveSessionService.EXTRA_ROUTE_GLASSES, false));
        assertEquals("[🛑 라이브 종료] 로 바뀐다", "🛑 라이브 종료", talk.getText().toString());
        assertEquals("연결 중 상태가 보인다", "🎙️ 라이브 연결 중...", conversation.getText().toString());
        assertEquals("상태 줄이 보인다", View.VISIBLE, conversation.getVisibility());

        // Gemini Live 초기화 완료(setupComplete)
        service.liveListener.onReady();
        idleMain();
        assertEquals("🎙️ 라이브 대화 중", conversation.getText().toString());
        assertEquals("모델에 안경 화면 안내를 한 번 보낸다", 1, fakeClient.texts.size());
        assertTrue(fakeClient.texts.get(0).contains("안경 카메라 실시간 화면"));

        // AI 답변 자막
        service.liveListener.onOutputTranscript("사과가 보여요. 빨간색이에요.");
        idleMain();
        assertEquals("🎙️ 라이브 대화 중 · 사과가 보여요. 빨간색이에요.", conversation.getText().toString());

        // 내가 말하는 중
        service.liveListener.onInputTranscript("이게 뭐야?");
        idleMain();
        assertEquals("🎙️ 라이브 대화 중 · 듣는 중…", conversation.getText().toString());

        // 오류 안내
        service.liveListener.onError("연결 실패 — HTTP 403");
        idleMain();
        assertEquals("🎙️ 라이브 오류: 연결 실패 — HTTP 403", conversation.getText().toString());
    }

    @Test
    public void externalSessionEndRestoresButtonAndShowsEndedNotice() throws Exception {
        Prefs.setApiKey(app, "test-key");
        startFakeService();
        setServiceRunning(true);
        try {
            GlassesLivePreviewActivity activity = openActivityWithVideo();
            clickTalkAndTakeServiceIntent(activity);
            service.liveListener.onReady();
            idleMain();
            assertEquals("🎙️ 라이브 대화 중",
                    ((TextView) activity.findViewById(R.id.liveConversationText)).getText().toString());

            // 알림의 중지·연결 끊김 등으로 세션이 밖에서 끝났다
            service.liveListener.onDisconnected("연결 실패 — HTTP 403");
            idleMain();
            idleMain();

            Button talk = activity.findViewById(R.id.liveTalkButton);
            TextView conversation = activity.findViewById(R.id.liveConversationText);
            assertEquals("라이브가 밖에서 끝나면 버튼이 돌아온다", "🎙️ 라이브 대화", talk.getText().toString());
            assertEquals("종료 안내가 남는다", "🎙️ 라이브가 종료되었습니다",
                    conversation.getText().toString());
            assertEquals(View.VISIBLE, conversation.getVisibility());
        } finally {
            setServiceRunning(false);
        }
    }

    // ---- 3. 프레임 캡처·전달 ----

    @Test
    public void liveFramesAreCapturedAndForwardedEveryInterval() throws Exception {
        Prefs.setApiKey(app, "test-key");
        startFakeService();
        FakeCapture capture = new FakeCapture();
        GlassesLivePreviewActivity.testFrameCapture = capture;
        GlassesLivePreviewActivity activity = openActivityWithVideo();
        clickTalkAndTakeServiceIntent(activity);
        service.liveListener.onReady();
        idleMain();

        // 1.8초 뒤 첫 캡처
        idleFor(GlassesLivePreviewActivity.LIVE_FRAME_INTERVAL_MS);
        assertEquals("1.8초 뒤 한 장 캡처한다", 1, capture.calls);
        assertEquals("캡처는 SurfaceView 를 넘긴다", 1, capture.views.size());
        assertEquals(0, fakeClient.frames.size());

        // 캡처가 끝나면 라이브 세션으로 넘어간다
        capture.deliver(JPEG);
        idleMain();
        assertEquals("캡처한 JPEG 한 장이 라이브 세션으로 간다", 1, fakeClient.frames.size());
        assertArrayEquals(JPEG, fakeClient.frames.get(0));

        // 다음 간격에 또 캡처
        idleFor(GlassesLivePreviewActivity.LIVE_FRAME_INTERVAL_MS);
        assertEquals("다음 1.8초 뒤 또 캡처한다", 2, capture.calls);
        assertEquals("새 캡처는 아직 전달되지 않아 1장 그대로다", 1, fakeClient.frames.size());

        // 이전 PixelCopy 가 아직 진행 중이면 겹쳐 캡처하지 않는다
        idleFor(GlassesLivePreviewActivity.LIVE_FRAME_INTERVAL_MS);
        assertEquals("캡처가 끝나기 전에는 겹쳐 캡처하지 않는다", 2, capture.calls);

        // 끝나면 그때 전달
        capture.deliver(JPEG2);
        idleMain();
        assertEquals(2, fakeClient.frames.size());
        assertArrayEquals(JPEG2, fakeClient.frames.get(1));

        // Gemini Live 가 준비되지 않았으면 캡처하지 않는다
        fakeClient.ready = false;
        service.liveListener.onReady(); // 대화 중 상태지만 클라이언트는 미준비
        idleMain();
        idleFor(GlassesLivePreviewActivity.LIVE_FRAME_INTERVAL_MS);
        assertEquals("Live 가 준비되지 않으면 캡처하지 않는다", 2, capture.calls);

        // 다시 준비되면 이어서 캡처
        fakeClient.ready = true;
        idleFor(GlassesLivePreviewActivity.LIVE_FRAME_INTERVAL_MS);
        assertEquals("Live 가 준비되면 다시 캡처한다", 3, capture.calls);
    }

    @Test
    public void liveForwardFrameUsesServiceHook() throws Exception {
        Prefs.setApiKey(app, "test-key");
        startFakeService();
        GlassesLivePreviewActivity activity = openActivityWithVideo();
        clickTalkAndTakeServiceIntent(activity);
        service.liveListener.onReady();
        idleMain();

        assertTrue("라이브 준비 뒤에는 프레임이 서비스로 넘어간다", activity.forwardLiveFrame(JPEG));
        assertEquals(1, fakeClient.frames.size());
    }

    // ---- 4. 정리: 토글 끄기·onDestroy·남의 세션 보호 ----

    @Test
    public void toggleOffStopsOwnedSessionAndFrameTimer() throws Exception {
        Prefs.setApiKey(app, "test-key");
        startFakeService();
        FakeCapture capture = new FakeCapture();
        GlassesLivePreviewActivity.testFrameCapture = capture;
        GlassesLivePreviewActivity activity = openActivityWithVideo();
        clickTalkAndTakeServiceIntent(activity);
        service.liveListener.onReady();
        idleMain();
        idleFor(GlassesLivePreviewActivity.LIVE_FRAME_INTERVAL_MS);
        assertEquals(1, capture.calls);
        capture.deliver(JPEG);
        idleMain();

        // [🛑 라이브 종료] 를 누른다
        Intent stop = clickTalkAndTakeServiceIntent(activity);
        assertNotNull("이 화면에서 연 라이브 세션을 종료한다", stop);
        assertEquals(LiveSessionService.ACTION_STOP, stop.getAction());
        Button talk = activity.findViewById(R.id.liveTalkButton);
        TextView conversation = activity.findViewById(R.id.liveConversationText);
        assertEquals("🎙️ 라이브 대화", talk.getText().toString());
        assertEquals("상태 줄이 숨겨진다", View.GONE, conversation.getVisibility());

        idleFor(GlassesLivePreviewActivity.LIVE_FRAME_INTERVAL_MS * 2);
        assertEquals("프레임 캡처 타이머가 멈춘다", 1, capture.calls);
    }

    @Test
    public void destroyStopsOwnedSessionAndFrameTimer() throws Exception {
        Prefs.setApiKey(app, "test-key");
        startFakeService();
        FakeCapture capture = new FakeCapture();
        GlassesLivePreviewActivity.testFrameCapture = capture;
        GlassesLivePreviewActivity activity = openActivityWithVideo();
        clickTalkAndTakeServiceIntent(activity);
        service.liveListener.onReady();
        idleMain();
        idleFor(GlassesLivePreviewActivity.LIVE_FRAME_INTERVAL_MS);
        assertEquals(1, capture.calls);

        Shadows.shadowOf(activity).clearStartedServices();
        controller.destroy();
        Intent stop = Shadows.shadowOf(activity).getNextStartedService();
        assertNotNull("화면이 닫히면 이 화면에서 연 라이브 세션을 종료한다", stop);
        assertEquals(LiveSessionService.ACTION_STOP, stop.getAction());

        idleFor(GlassesLivePreviewActivity.LIVE_FRAME_INTERVAL_MS * 2);
        assertEquals("화면이 닫히면 프레임 캡처도 멈춘다", 1, capture.calls);
        assertFalse("안경 실시간 화면 작업도 정리된다", GlassesLivePreview.isBusy());
    }

    @Test
    public void existingSessionStartedElsewhereIsNotStopped() throws Exception {
        Prefs.setApiKey(app, "test-key");
        startFakeService();
        setServiceRunning(true);
        try {
            GlassesLivePreviewActivity activity = openActivityWithVideo();
            Intent started = clickTalkAndTakeServiceIntent(activity);
            assertNull("이미 대화 중이면 새 세션을 시작하지 않는다", started);
            Button talk = activity.findViewById(R.id.liveTalkButton);
            TextView conversation = activity.findViewById(R.id.liveConversationText);
            assertEquals("그 세션에 안경 화면만 얹는다", "🛑 라이브 종료", talk.getText().toString());
            assertEquals("바로 대화 중 상태가 된다", "🎙️ 라이브 대화 중",
                    conversation.getText().toString());
            assertEquals("안경 화면 안내를 보낸다", 1, fakeClient.texts.size());

            // 토글로 끄기: 남의 세션이므로 ACTION_STOP 을 보내지 않는다
            Intent stop = clickTalkAndTakeServiceIntent(activity);
            assertNull("이 화면에서 시작하지 않은 세션은 종료하지 않는다", stop);
            assertEquals("🎙️ 라이브 대화", talk.getText().toString());

            // 다시 얹었다가 화면 닫기 — 역시 세션은 그대로
            clickTalkAndTakeServiceIntent(activity);
            Shadows.shadowOf(activity).clearStartedServices();
            controller.destroy();
            assertNull("화면이 닫혀도 남의 세션은 종료하지 않는다",
                    Shadows.shadowOf(activity).getNextStartedService());
        } finally {
            setServiceRunning(false);
        }
    }

    // ---- 5. 캡처 축소·압축·자막 자르기 ----

    @Test
    public void scaleAndEncodeLiveFrameShrinksTo640AndJpeg75() {
        Bitmap wide = Bitmap.createBitmap(1600, 1200, Bitmap.Config.ARGB_8888);
        Bitmap scaled = GlassesLivePreviewActivity.scaleForLive(
                wide, GlassesLivePreviewActivity.LIVE_FRAME_MAX_WIDTH);
        assertNotNull(scaled);
        assertEquals("폭을 640px 로 줄인다", 640, scaled.getWidth());
        assertEquals("비율을 지켜 높이를 맞춘다", 480, scaled.getHeight());

        Bitmap small = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888);
        assertSame("이미 작으면 원본 그대로 쓴다",
                small, GlassesLivePreviewActivity.scaleForLive(small, 640));

        assertEquals(640, GlassesLivePreviewActivity.LIVE_FRAME_MAX_WIDTH);
        assertEquals(75, GlassesLivePreviewActivity.LIVE_FRAME_JPEG_QUALITY);
        assertEquals(1800L, GlassesLivePreviewActivity.LIVE_FRAME_INTERVAL_MS);

        byte[] jpeg = GlassesLivePreviewActivity.encodeLiveFrame(wide);
        assertNotNull("1600×1200 화면을 JPEG 로 압축한다", jpeg);
        assertTrue("JPEG 바이트가 비어 있지 않다", jpeg.length > 0);
        assertEquals("JPEG 시작 표식(FF D8)", (byte) 0xFF, jpeg[0]);
        assertEquals("JPEG 시작 표식(FF D8)", (byte) 0xD8, jpeg[1]);
    }

    @Test
    public void snippetFlattensAndTruncatesLongText() {
        assertEquals("한 줄 답변", GlassesLiveTalkTestSnippet.of("한 줄\n답변", 80));
        assertEquals("", GlassesLiveTalkTestSnippet.of(null, 80));
        String longText = "가나다라마바사아자차카타파하0123456789"
                + "가나다라마바사아자차카타파하0123456789"
                + "가나다라마바사아자차카타파하0123456789"
                + "가나다라마바사아자차카타파하0123456789";
        String cut = GlassesLiveTalkTestSnippet.of(longText, GlassesLivePreviewActivity.LIVE_SNIPPET_MAX_CHARS);
        assertTrue("최대 글자 수 안으로 줄인다", cut.length() <= GlassesLivePreviewActivity.LIVE_SNIPPET_MAX_CHARS);
        assertTrue("잘린 끝에 … 를 붙인다", cut.endsWith("…"));
    }

    /** 패키지 밖에서도 같은 규칙을 확인하기 위한 얇은 래퍼(실제 구현은 Activity 의 static). */
    private static final class GlassesLiveTalkTestSnippet {
        static String of(String text, int max) {
            return GlassesLivePreviewActivity.snippet(text, max);
        }
    }
}
