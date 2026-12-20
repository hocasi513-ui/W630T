package com.kangseongsig.w630t;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.Manifest;
import android.app.Application;
import android.content.Intent;
import android.os.Looper;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;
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
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 1.0.0 — 메인 화면 인라인 📡 안경 실시간 화면 통합 · 음성 명령(toggle_glasses_live) 시험.
 *
 * <ul>
 *   <li>메인 2열 메뉴에서 [📸 찍어서 물어보기] 제거 · [📡 안경 실시간 화면]·[🗣️ 통역 화면] 나란히 배치 ·
 *       중복 [안경 실시간 화면 (베타)] 버튼 제거 · 인라인 카드는 평소 GONE</li>
 *   <li>prompt_voice_commands 와 toggle_glasses_live 도구 선언(불리언 on, 예시, switch_mode 구분)</li>
 *   <li>LiveSessionService 가 toggle_glasses_live 도구 호출을 리스너에게 전달하고, 메인 화면이 뒤면
 *       다음 onResume 에서 처리할 요청을 남김</li>
 *   <li>메인 화면에서 안경 실시간 화면을 켜면 LiveSessionService 미실행 시 startLive() 자동 호출 ·
 *       이미 대화 중이면 세션 유지 · 영상 끄기는 라이브 세션을 끄지 않고 캐시 프레임만 지움</li>
 *   <li>공유 헬퍼(GlassesLiveController)가 1.8초 캡처 프레임을 LiveSessionService.sendGlassesFrame 으로 전달</li>
 * </ul>
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class GlassesLiveMainTest {

    private static final byte[] JPEG = new byte[]{(byte) 0xFF, (byte) 0xD8, 0x11, 0x22,
            (byte) 0xFF, (byte) 0xD9};
    private static final String URL = "rtsp://192.168.31.1:8554/ch0";

    private Application app;
    private ServiceController<LiveSessionService> serviceController;
    private LiveSessionService service;
    private FakeGeminiClient fakeClient;
    private ActivityController<MainActivity> activityController;

    private static final class FakeGeminiClient extends GeminiLiveClient {
        volatile boolean ready = true;
        final List<String> toolResponses = new ArrayList<>();
        final List<byte[]> frames = new ArrayList<>();
        final List<String> texts = new ArrayList<>();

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
            frames.add(jpeg);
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

    private static final class RecordingListener implements LiveSessionService.Listener {
        final List<Boolean> glassesLiveRequests = new ArrayList<>();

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

        @Override
        public void onGlassesLiveRequested(boolean on) {
            glassesLiveRequests.add(on);
        }
    }

    private static final class FakeCapture implements GlassesLiveController.LiveFrameCapture {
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

    private static final class RecordingHost implements GlassesLiveController.Host {
        final List<String> events = new ArrayList<>();
        int readyCalls;

        @Override
        public void onGlassesLiveStage(int step, String status, String detail) {
            events.add("stage:" + status);
        }

        @Override
        public void onGlassesLivePlaying(String url, int width, int height) {
            events.add("playing:" + url);
        }

        @Override
        public void onGlassesLiveVideoSize(int width, int height) {
            events.add("size:" + width + "x" + height);
        }

        @Override
        public void onGlassesLiveError(String message, String detail) {
            events.add("error:" + message);
        }

        @Override
        public void onGlassesLiveStopped() {
            events.add("stopped");
        }

        @Override
        public void onGlassesLiveReady(LiveSessionService service) {
            readyCalls++;
            events.add("ready");
        }

        @Override
        public void onGlassesLiveConversation(String text) {
            events.add("conversation:" + text);
        }
    }

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        Prefs.setApiKey(app, "test-key");
        Prefs.setWakeWord(app, false);
        Prefs.setPhoneCamera(app, false);
        Prefs.setPreset(app, 0);
        Prefs.setSeenGuide(app, true);
        Prefs.setRouteGlasses(app, true);
        Prefs.setGlasses(app, "", "");
        Prefs.setSaveGallery(app, false);
        AppState.setVisible(false);
        AppState.clearScreen(AppState.SCREEN_MAIN);
        AppState.clearScreen(AppState.SCREEN_INTERPRETER);
        LiveSessionService.testClient = null;
        LiveSessionService.testGlassesStreamActive = null;
        LiveSessionService.exitKillsProcess = false;
        LiveSessionService.consumePendingGlassesLiveRequest();
        GlassesLiveController.testFrameCapture = null;
        GlassesLivePreview.stop();
        AppExit.finishAll();
        // 1.0.2 — GlassesBle 싱글턴은 테스트마다 새 Application 컨텍스트로 다시 만든다.
        try {
            Field shared = GlassesBle.class.getDeclaredField("shared");
            shared.setAccessible(true);
            shared.set(null, null);
        } catch (Exception ignored) {
        }
        grantAllPermissions();
    }

    @After
    public void tearDown() {
        GlassesLiveController.testFrameCapture = null;
        GlassesLivePreview.stop();
        if (activityController != null) {
            try {
                activityController.pause().stop().destroy();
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
        service = null;
        fakeClient = null;
        LiveSessionService.testClient = null;
        LiveSessionService.testGlassesStreamActive = null;
        LiveSessionService.consumePendingGlassesLiveRequest();
        try {
            setServiceRunning(false);
        } catch (Exception ignored) {
        }
        LiveSessionService.exitKillsProcess = true;
        AppExit.finishAll();
        GlassesLivePreview.stop();
        try {
            Field shared = GlassesBle.class.getDeclaredField("shared");
            shared.setAccessible(true);
            shared.set(null, null);
        } catch (Exception ignored) {
        }
    }

    private void grantAllPermissions() {
        ShadowApplication shadowApp = Shadows.shadowOf(app);
        shadowApp.grantPermissions(
                Manifest.permission.RECORD_AUDIO,
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.POST_NOTIFICATIONS,
                Manifest.permission.NEARBY_WIFI_DEVICES,
                Manifest.permission.CAMERA);
    }

    private void idleMain() {
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    private void idleFor(long ms) {
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS);
    }

    private static void layout(View decor, int width, int height) {
        int w = View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY);
        int h = View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY);
        decor.measure(w, h);
        decor.layout(0, 0, decor.getMeasuredWidth(), decor.getMeasuredHeight());
        decor.measure(w, h);
        decor.layout(0, 0, decor.getMeasuredWidth(), decor.getMeasuredHeight());
    }

    private MainActivity buildMain() {
        activityController = Robolectric.buildActivity(MainActivity.class).setup();
        return activityController.get();
    }

    private LiveSessionService createService() {
        serviceController = Robolectric.buildService(LiveSessionService.class);
        service = serviceController.create().get();
        fakeClient = new FakeGeminiClient();
        LiveSessionService.testClient = fakeClient;
        return service;
    }

    private static void setServiceRunning(boolean value) throws Exception {
        Field field = LiveSessionService.class.getDeclaredField("running");
        field.setAccessible(true);
        field.setBoolean(null, value);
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

    // ---- 1. 메인 화면 메뉴 정리 ----

    @Test
    public void mainMenuReplacesPhotoAskWithGlassesLiveBesideInterpreter() {
        MainActivity activity = buildMain();
        layout(activity.getWindow().getDecorView(), 360, 640);

        assertEquals("1.0.0 — [📸 찍어서 물어보기] 메뉴 버튼 제거", 0,
                app.getResources().getIdentifier("photoButton", "id", app.getPackageName()));
        assertEquals("1.0.0 — 중복 [📡 안경 실시간 화면 (베타)] 버튼 제거", 0,
                app.getResources().getIdentifier("livePreviewButton", "id", app.getPackageName()));

        Button glassesLive = activity.findViewById(R.id.glassesLiveButton);
        Button interpreter = activity.findViewById(R.id.interpreterButton);
        assertNotNull("메인 화면 [📡 안경 실시간 화면] 버튼", glassesLive);
        assertNotNull("메인 화면 [🗣️ 통역 화면] 버튼", interpreter);
        assertEquals("📡 안경 실시간 화면", glassesLive.getText().toString());
        assertEquals(app.getString(R.string.main_interpreter), interpreter.getText().toString());

        assertTrue("두 버튼은 같은 가로 줄에 있어야 한다", glassesLive.getParent() == interpreter.getParent());
        ViewGroup row = (ViewGroup) glassesLive.getParent();
        assertEquals("가로 배치여야 한다",
                LinearLayout.HORIZONTAL, ((LinearLayout) row).getOrientation());
        assertTrue("안경 실시간 버튼 너비가 있어야 한다", glassesLive.getWidth() > 0);
        assertTrue("통역 버튼 너비가 있어야 한다", interpreter.getWidth() > 0);
        assertEquals("두 버튼은 반씩 나눈다", glassesLive.getWidth(), interpreter.getWidth());
        assertTrue("안경 실시간 화면이 왼쪽, 통역 화면이 오른쪽", interpreter.getLeft() >= glassesLive.getRight());
        assertEquals("같은 높이로 나란히", glassesLive.getTop(), interpreter.getTop());
    }

    @Test
    public void inlineGlassesLiveCardIsHiddenUntilTurnedOn() {
        MainActivity activity = buildMain();
        View card = activity.findViewById(R.id.glassesLiveCard);
        assertNotNull("인라인 안경 실시간 영상 카드", card);
        assertEquals("평소에는 숨겨져 있다(GONE)", View.GONE, card.getVisibility());
        assertNotNull("카드 안 SurfaceView", activity.findViewById(R.id.glassesLiveSurface));
        assertNotNull("상태 줄", activity.findViewById(R.id.glassesLiveStatusText));
        Button stop = activity.findViewById(R.id.glassesLiveStopButton);
        Button ask = activity.findViewById(R.id.glassesLiveAskButton);
        assertNotNull("🛑 영상 끄기", stop);
        assertNotNull("📸 이 장면 물어보기", ask);
        assertEquals("🛑 영상 끄기", stop.getText().toString());
        assertEquals("📸 이 장면 물어보기", ask.getText().toString());
        assertFalse("영상이 나오기 전에는 묻기 버튼이 꺼져 있다", ask.isEnabled());
    }

    // ---- 1b. 1.0.2 — 메인 화면 '폰 카메라 실시간' 카드 제거 ----

    private static boolean hasText(View view, String needle) {
        if (view instanceof TextView) {
            CharSequence text = ((TextView) view).getText();
            if (text != null && text.toString().contains(needle)) {
                return true;
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (hasText(group.getChildAt(i), needle)) {
                    return true;
                }
            }
        }
        return false;
    }

    @Test
    public void mainScreenHidesOrRemovesPhoneCameraCard() throws Exception {
        MainActivity activity = buildMain();
        layout(activity.getWindow().getDecorView(), 360, 640);

        String[] removedIds = new String[]{"phoneCameraCard", "cameraButton", "cameraPreview", "cameraStatusText"};
        for (String id : removedIds) {
            assertEquals("1.0.2 — activity_main.xml 에서 " + id + " 가 완전히 제거되어 id 가 없다",
                    0, app.getResources().getIdentifier(id, "id", app.getPackageName()));
        }

        String title = app.getString(R.string.main_phone_camera);
        assertTrue("문자열 제목은 '폰 카메라 실시간' 을 포함한다", title.contains("폰 카메라 실시간"));
        assertFalse("메인 화면 어디에도 '폰 카메라 실시간' 항목이 보이지 않는다",
                hasText(activity.getWindow().getDecorView(), title));
        assertFalse("메인 화면 어디에도 '폰 카메라' 문구가 보이지 않는다",
                hasText(activity.getWindow().getDecorView(), "폰 카메라"));

        assertNotNull("나머지 메인 화면(안경 실시간 화면 버튼)은 그대로다",
                activity.findViewById(R.id.glassesLiveButton));

        // 뷰가 없는 상태에서도 폰 카메라 관련 콜백·UI 갱신이 null-safe 하게 지나간다.
        activity.onPhoneCameraChanged(false);
        idleMain();
        activity.onPhoneCameraChanged(true);
        idleMain();
        Method updateCameraUi = MainActivity.class.getDeclaredMethod("updateCameraUi");
        updateCameraUi.setAccessible(true);
        updateCameraUi.invoke(activity);
        idleMain();
    }

    // ---- 1c. 1.0.2 — 메인 화면 안경 배터리 표시 ----

    @Test
    public void mainScreenShowsGlassesBatteryPercentAndCharging() {
        MainActivity activity = buildMain();
        idleMain();
        TextView battery = activity.findViewById(R.id.glassesBatteryText);
        assertNotNull("메인 화면 안경 배터리 표시 뷰", battery);
        assertEquals("배터리 값이 오기 전에는 숨김", View.GONE, battery.getVisibility());

        activity.onGlassesBattery(85, false);
        idleMain();
        assertEquals("배터리만 있으면 🔋 85%", "🔋 85%", battery.getText().toString());
        assertEquals(View.VISIBLE, battery.getVisibility());

        activity.onGlassesBattery(85, true);
        idleMain();
        assertEquals("충전 중이면 ⚡ 85%", "⚡ 85%", battery.getText().toString());
        assertEquals(View.VISIBLE, battery.getVisibility());

        activity.onGlassesBattery(-1, false);
        idleMain();
        assertEquals("안경 연결이 끊기면 숨긴다", View.GONE, battery.getVisibility());
        assertEquals("배터리 글자도 비운다", "", battery.getText().toString());
    }

    @Test
    public void glassesBleBatteryNotifyUpdatesMainScreenImmediately() {
        MainActivity activity = buildMain();
        idleMain();
        TextView battery = activity.findViewById(R.id.glassesBatteryText);
        GlassesBle ble = GlassesBle.get(app);
        ble.addListener(activity);

        // 0x73 type 5 배터리 알림: 72%, 충전 중
        ble.handleBatteryNotifyChunk(HeyCyanProtocol.frame(HeyCyanProtocol.CMD_DEVICE_NOTIFY,
                new byte[] {0x05, 72, 0x01}));
        idleMain();
        assertEquals("0x73 type 5 → ⚡ 72%", "⚡ 72%", battery.getText().toString());
        assertEquals(View.VISIBLE, battery.getVisibility());
        assertEquals(Integer.valueOf(72), ble.lastBatteryPercent());
        assertTrue(ble.lastBatteryCharging());

        ble.handleBatteryNotifyChunk(HeyCyanProtocol.frame(HeyCyanProtocol.CMD_DEVICE_NOTIFY,
                new byte[] {0x05, 55, 0x00}));
        idleMain();
        assertEquals("0x73 type 5 → 🔋 55%", "🔋 55%", battery.getText().toString());

        // 범위 밖 값은 무시되어 화면이 그대로다.
        ble.handleBatteryNotifyChunk(HeyCyanProtocol.frame(HeyCyanProtocol.CMD_DEVICE_NOTIFY,
                new byte[] {0x05, (byte) 150, 0x01}));
        idleMain();
        assertEquals("범위 밖 배터리 값은 무시", "🔋 55%", battery.getText().toString());

        ble.clearBattery(true);
        idleMain();
        assertEquals("연결 해제 → 배터리 숨김", View.GONE, battery.getVisibility());
        assertEquals("", battery.getText().toString());
        assertNull(ble.lastBatteryPercent());
    }

    // ---- 2. 프롬프트·도구 선언 ----

    @Test
    public void voicePromptAndToolDeclarationDescribeToggleGlassesLive() throws Exception {
        String commands = app.getString(R.string.prompt_voice_commands);
        assertTrue(commands.contains("toggle_glasses_live(on=true)"));
        assertTrue(commands.contains("toggle_glasses_live(on=false)"));
        assertTrue(commands.contains("실시간 화면 켜줘"));
        assertTrue(commands.contains("안경 화면 켜줘"));
        assertTrue(commands.contains("라이브 화면 켜줘"));
        assertTrue(commands.contains("안경 실시간 켜줘"));
        assertTrue(commands.contains("라이브 화면으로 바꿔줘"));
        assertTrue(commands.contains("실시간 화면 꺼줘"));
        assertTrue(commands.contains("안경 화면 꺼줘"));
        assertTrue(commands.contains("라이브 화면 꺼줘"));
        assertTrue("일반 자유 대화 모드(\"라이브 모드로\")와 구분한다",
                commands.contains("라이브 모드로") && commands.contains("switch_mode(mode=\"free\")"));
        assertTrue(commands.contains("화면/실시간/안경 전환 명령일 때만 toggle_glasses_live"));
        assertTrue("1.0.1 — 자유 모드로 전환 시 안경 실시간 화면도 함께 끈다는 안내",
                commands.contains("자유 모드로") && commands.contains("안경 실시간 화면(라이브 영상)도 함께"));

        GeminiLiveClient client = new GeminiLiveClient("k", "m", "p", "", true, null);
        Method method = GeminiLiveClient.class.getDeclaredMethod("buildToolDeclarations");
        method.setAccessible(true);
        JSONArray declarations = (JSONArray) method.invoke(client);
        JSONObject tool = null;
        for (int i = 0; i < declarations.length(); i++) {
            JSONObject item = declarations.getJSONObject(i);
            if ("toggle_glasses_live".equals(item.getString("name"))) {
                tool = item;
            }
        }
        assertNotNull("toggle_glasses_live 도구 선언", tool);
        String description = tool.getString("description");
        assertTrue(description.contains("실시간 화면 켜줘"));
        assertTrue(description.contains("라이브 화면으로 바꿔줘"));
        assertTrue(description.contains("switch_mode"));
        JSONObject on = tool.getJSONObject("parameters")
                .getJSONObject("properties").getJSONObject("on");
        assertEquals("BOOLEAN", on.getString("type"));
    }

    // ---- 3. 서비스 도구 호출 브리지 ----

    @Test
    public void serviceToolCallDispatchesGlassesLiveRequestsToListeners() {
        createService();
        RecordingListener listener = new RecordingListener();
        LiveSessionService.addListener(listener);
        try {
            AppState.setVisible(true);
            AppState.setScreen(AppState.SCREEN_MAIN);

            service.liveListener.onToolCall("call-1", "toggle_glasses_live", "{\"on\":true}");
            idleMain();
            assertEquals(1, listener.glassesLiveRequests.size());
            assertEquals(Boolean.TRUE, listener.glassesLiveRequests.get(0));
            assertEquals("toggle_glasses_live|call-1|ok", fakeClient.toolResponses.get(0));

            service.liveListener.onToolCall("call-2", "toggle_glasses_live", "{\"on\":false}");
            idleMain();
            assertEquals(2, listener.glassesLiveRequests.size());
            assertEquals(Boolean.FALSE, listener.glassesLiveRequests.get(1));
            assertEquals("toggle_glasses_live|call-2|ok", fakeClient.toolResponses.get(1));

            // on 이 빠지면 toggle_phone_camera 와 같이 true 로 본다.
            service.liveListener.onToolCall("call-3", "toggle_glasses_live", "{}");
            idleMain();
            assertEquals(3, listener.glassesLiveRequests.size());
            assertEquals(Boolean.TRUE, listener.glassesLiveRequests.get(2));
            assertNull("메인 화면이 앞에 있으면 다음 onResume 용 요청을 남기지 않는다",
                    LiveSessionService.consumePendingGlassesLiveRequest());
        } finally {
            LiveSessionService.removeListener(listener);
        }
    }

    @Test
    public void glassesLiveRequestIsRememberedWhenMainIsInBackground() {
        createService();
        AppState.setVisible(false);
        AppState.setScreen("");

        service.requestGlassesLive(true);
        assertEquals("다음 onResume 에서 켜도록 요청을 남긴다",
                Boolean.TRUE, LiveSessionService.consumePendingGlassesLiveRequest());
        assertNull("꺼내면 비워진다", LiveSessionService.consumePendingGlassesLiveRequest());

        service.requestGlassesLive(false);
        assertEquals("끄기 요청도 남긴다",
                Boolean.FALSE, LiveSessionService.consumePendingGlassesLiveRequest());
    }

    // ---- 3b. 1.0.1 — 자유 대화 전환 시 안경 실시간 화면 자동 끄기 ----

    private void speakAndSwitchMode(String transcript, String callId, String mode) {
        service.liveListener.onInputTranscript(transcript);
        service.liveListener.onToolCall(callId, "switch_mode", "{\"mode\":\"" + mode + "\"}");
        idleMain();
        idleFor(500L);
        idleMain();
    }

    @Test
    public void switchModeFreeTurnsOffGlassesLiveEvenWhenPresetIsAlreadyFree() throws Exception {
        createService();
        setServiceRunning(false);
        Prefs.setPreset(app, 0);
        AppState.setVisible(true);
        AppState.setScreen(AppState.SCREEN_MAIN);
        RecordingListener listener = new RecordingListener();
        LiveSessionService.addListener(listener);
        try {
            speakAndSwitchMode("자유 모드로 바꿔줘", "call-free-1", "free");

            assertEquals("switch_mode|call-free-1|ok", fakeClient.toolResponses.get(0));
            assertEquals("이미 preset 0(자유 대화)이어도 안경 실시간 화면 끄기 요청이 전달된다",
                    1, listener.glassesLiveRequests.size());
            assertEquals(Boolean.FALSE, listener.glassesLiveRequests.get(0));
            assertEquals("자유 대화 모드 유지", 0, Prefs.preset(app));
        } finally {
            LiveSessionService.removeListener(listener);
        }
    }

    @Test
    public void switchModeFreeFromAnotherModeTurnsOffGlassesLive() throws Exception {
        createService();
        setServiceRunning(false);
        Prefs.setPreset(app, 2);
        AppState.setVisible(true);
        AppState.setScreen(AppState.SCREEN_MAIN);
        RecordingListener listener = new RecordingListener();
        LiveSessionService.addListener(listener);
        try {
            speakAndSwitchMode("자유 대화로 돌아가", "call-free-2", "free");

            assertEquals("switch_mode|call-free-2|ok", fakeClient.toolResponses.get(0));
            assertEquals("자유 대화로 바뀐다", 0, Prefs.preset(app));
            assertEquals("다른 모드에서 자유 대화로 바꿔도 안경 실시간 화면 끄기 요청이 전달된다",
                    1, listener.glassesLiveRequests.size());
            assertEquals(Boolean.FALSE, listener.glassesLiveRequests.get(0));
        } finally {
            LiveSessionService.removeListener(listener);
        }
    }

    @Test
    public void switchModeInterpreterDoesNotTurnOffGlassesLive() throws Exception {
        createService();
        setServiceRunning(false);
        Prefs.setPreset(app, 0);
        AppState.setVisible(true);
        AppState.setScreen(AppState.SCREEN_MAIN);
        RecordingListener listener = new RecordingListener();
        LiveSessionService.addListener(listener);
        try {
            speakAndSwitchMode("통역 모드로 바꿔줘", "call-interp-1", "interpreter");

            assertEquals(1, Prefs.preset(app));
            assertFalse("통역 등 자유 대화가 아닌 모드 전환은 영상 끄기 요청을 보내지 않는다",
                    listener.glassesLiveRequests.contains(Boolean.FALSE));
        } finally {
            LiveSessionService.removeListener(listener);
            AppState.clearScreen(AppState.SCREEN_INTERPRETER);
        }
    }

    @Test
    public void startingGlassesLivePreviewDoesNotRequestTurningOffGlassesLive() {
        MainActivity activity = buildMain();
        AppState.setVisible(true);
        AppState.setScreen(AppState.SCREEN_MAIN);
        RecordingListener listener = new RecordingListener();
        LiveSessionService.addListener(listener);
        try {
            Shadows.shadowOf(activity).clearStartedServices();
            activity.findViewById(R.id.glassesLiveButton).performClick();
            idleMain();

            Intent started = Shadows.shadowOf(activity).getNextStartedService();
            assertNotNull("라이브 세션 자동 시작", started);
            assertEquals(LiveSessionService.ACTION_START, started.getAction());
            assertEquals("카드는 펼쳐진다", View.VISIBLE,
                    activity.findViewById(R.id.glassesLiveCard).getVisibility());
            assertFalse("startGlassesLivePreview()는 영상 끄기(false) 요청을 보내지 않는다",
                    listener.glassesLiveRequests.contains(Boolean.FALSE));
            for (Boolean on : listener.glassesLiveRequests) {
                assertTrue("startGlassesLivePreview() 중에는 끄기 요청이 없다", on);
            }
        } finally {
            LiveSessionService.removeListener(listener);
        }
        for (int i = 0; i < 100 && GlassesLivePreview.isBusy(); i++) {
            try {
                Thread.sleep(20);
            } catch (InterruptedException ignored) {
            }
            idleMain();
        }
        idleMain();
    }

    @Test
    public void actionStartSessionDoesNotRequestTurningOffGlassesLive() throws Exception {
        Prefs.setPreset(app, 0);
        RecordingListener listener = new RecordingListener();
        LiveSessionService.addListener(listener);
        ServiceController<LiveSessionService> controller = null;
        try {
            Intent intent = new Intent(app, LiveSessionService.class);
            intent.setAction(LiveSessionService.ACTION_START);
            intent.putExtra(LiveSessionService.EXTRA_ROUTE_GLASSES, true);
            controller = Robolectric.buildService(LiveSessionService.class, intent);
            controller.create().startCommand(0, 0);
            idleMain();
            assertFalse("ACTION_START 세션 시작(startSession)은 영상 끄기(false) 요청을 보내지 않는다",
                    listener.glassesLiveRequests.contains(Boolean.FALSE));
        } finally {
            LiveSessionService.removeListener(listener);
            if (controller != null) {
                try {
                    controller.destroy();
                } catch (Exception ignored) {
                }
            }
            setServiceRunning(false);
        }
    }

    // ---- 4. 메인 화면: 실시간 화면 시작 → 라이브 대화 자동 시작 ----

    @Test
    public void turningOnGlassesLiveStartsLiveConversationAutomatically() throws Exception {
        MainActivity activity = buildMain();
        assertFalse("처음에는 라이브 세션이 꺼져 있다", LiveSessionService.isRunning());
        Shadows.shadowOf(activity).clearStartedServices();

        Button glassesLive = activity.findViewById(R.id.glassesLiveButton);
        glassesLive.performClick();
        idleMain();

        View card = activity.findViewById(R.id.glassesLiveCard);
        assertEquals("안경 실시간 화면 카드가 펼쳐진다", View.VISIBLE, card.getVisibility());

        Intent started = Shadows.shadowOf(activity).getNextStartedService();
        assertNotNull("라이브 세션이 꺼져 있으면 startLive()를 자동으로 부른다", started);
        assertEquals(LiveSessionService.ACTION_START, started.getAction());
        assertTrue("안경으로 대화하기 설정이 전달된다",
                started.getBooleanExtra(LiveSessionService.EXTRA_ROUTE_GLASSES, false));

        TextView conversation = activity.findViewById(R.id.glassesLiveConversationText);
        assertEquals("카드에 라이브 연결 중 상태가 보인다",
                app.getString(R.string.live_talk_connecting), conversation.getText().toString());
        assertEquals(View.VISIBLE, conversation.getVisibility());

        for (int i = 0; i < 100 && GlassesLivePreview.isBusy(); i++) {
            Thread.sleep(20);
            idleMain();
        }
        idleMain();
    }

    @Test
    public void turningOnGlassesLiveKeepsExistingLiveSessionWithoutRestarting() throws Exception {
        MainActivity activity = buildMain();
        setServiceRunning(true);
        Shadows.shadowOf(activity).clearStartedServices();

        activity.findViewById(R.id.glassesLiveButton).performClick();
        idleMain();

        assertEquals("이미 라이브 대화 중이면 새 ACTION_START 를 보내지 않는다", null,
                Shadows.shadowOf(activity).getNextStartedService());
        assertEquals("카드는 펼쳐진다", View.VISIBLE,
                activity.findViewById(R.id.glassesLiveCard).getVisibility());
        for (int i = 0; i < 100 && GlassesLivePreview.isBusy(); i++) {
            Thread.sleep(20);
            idleMain();
        }
        idleMain();
    }

    @Test
    public void stoppingVideoHidesCardAndDoesNotStopLiveConversation() throws Exception {
        MainActivity activity = buildMain();
        // 대화 세션이 살아 있고 안경 프레임 캐시가 있는 상태를 만든다.
        createService();
        fakeClient.ready = true;
        assertTrue(service.sendGlassesFrame(JPEG));
        assertNotNull("캐시된 최신 안경 프레임이 있다", field(service, "latestGlassesFrame"));
        setServiceRunning(true);
        Shadows.shadowOf(activity).clearStartedServices();

        activity.findViewById(R.id.glassesLiveButton).performClick();
        idleMain();
        activity.findViewById(R.id.glassesLiveStopButton).performClick();
        idleMain();

        assertEquals("🛑 영상 끄기는 카드를 숨긴다", View.GONE,
                activity.findViewById(R.id.glassesLiveCard).getVisibility());
        assertNull("라이브 대화 세션은 끄지 않는다(ACTION_STOP 없음)",
                Shadows.shadowOf(activity).getNextStartedService());
        assertNull("안경 실시간 프레임 캐시도 지운다", field(service, "latestGlassesFrame"));
        for (int i = 0; i < 100 && GlassesLivePreview.isBusy(); i++) {
            Thread.sleep(20);
            idleMain();
        }
        idleMain();
    }

    @Test
    public void voiceCommandTurnedOnWhileBackgroundAppliesOnNextResume() throws Exception {
        createService();
        AppState.setVisible(false);
        service.requestGlassesLive(true);

        MainActivity activity = buildMain();
        idleMain();

        assertEquals("다음 onResume 에서 바로 안경 실시간 화면을 켠다", View.VISIBLE,
                activity.findViewById(R.id.glassesLiveCard).getVisibility());
        Intent started = Shadows.shadowOf(activity).getNextStartedService();
        assertNotNull("라이브 세션도 자동으로 시작한다", started);
        assertEquals(LiveSessionService.ACTION_START, started.getAction());
        for (int i = 0; i < 100 && GlassesLivePreview.isBusy(); i++) {
            Thread.sleep(20);
            idleMain();
        }
        idleMain();
    }

    @Test
    public void voiceCommandRequestReachesForegroundMainActivity() throws Exception {
        MainActivity activity = buildMain();
        Shadows.shadowOf(activity).clearStartedServices();
        LiveSessionService.addListener(activity);
        try {
            activity.onGlassesLiveRequested(true);
            idleMain();
            assertEquals(View.VISIBLE,
                    activity.findViewById(R.id.glassesLiveCard).getVisibility());
            Intent started = Shadows.shadowOf(activity).getNextStartedService();
            assertNotNull("음성 명령으로 라이브 세션까지 시작된다", started);
            assertEquals(LiveSessionService.ACTION_START, started.getAction());

            activity.onGlassesLiveRequested(false);
            idleMain();
            assertEquals(View.GONE,
                    activity.findViewById(R.id.glassesLiveCard).getVisibility());
        } finally {
            LiveSessionService.removeListener(activity);
        }
        for (int i = 0; i < 100 && GlassesLivePreview.isBusy(); i++) {
            Thread.sleep(20);
            idleMain();
        }
        idleMain();
    }

    // ---- 5. 공유 헬퍼: 1.8초 캡처 → LiveSessionService.sendGlassesFrame ----

    @Test
    public void controllerForwardsCapturedFrameToLiveSessionAndAnnouncesOnce() throws Exception {
        createService();
        RecordingHost host = new RecordingHost();
        SurfaceView surface = new SurfaceView(app);
        GlassesLiveController controller = new GlassesLiveController(app, surface, host);
        // 화면이 재생 중인 상태로 만든다(실제 RTSP 없이 캡처 경로만 확인).
        setField(controller, "active", true);
        setField(controller, "playing", true);
        setField(controller, "frameInFlight", false);
        final FakeCapture capture = new FakeCapture();
        GlassesLiveController.testFrameCapture = capture;

        controller.captureFrame();
        assertEquals("준비된 라이브 세션이면 한 장 캡처한다", 1, capture.calls);
        assertTrue("캡처는 SurfaceView 를 넘긴다", capture.views.get(0) == surface);

        capture.deliver(JPEG);
        assertEquals("캡처한 JPEG 한 장이 라이브 세션으로 간다", 1, fakeClient.frames.size());
        assertArrayEquals(JPEG, fakeClient.frames.get(0));
        assertEquals("라이브 준비 안내는 한 번만", 1, host.readyCalls);
        assertTrue(host.events.contains("ready"));

        // 준비 전에는 캡처하지 않는다.
        fakeClient.ready = false;
        controller.captureFrame();
        assertEquals("Live 가 준비되지 않으면 캡처하지 않는다", 1, capture.calls);
    }
}
