package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.Manifest;
import android.app.Application;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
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

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * 1.0.11 — 발열 주범이던 📡 안경 실시간 화면(라이브 영상·1.8초 프레임 전송)을 제거한 것을 검증한다.
 *
 * <ul>
 *   <li>메인 화면에서 [📡 안경 실시간 화면] 버튼·인라인 영상 카드·SurfaceView 가 사라졌다</li>
 *   <li>음성 명령 도구 toggle_glasses_live 와 프롬프트 안내가 사라지고, 서비스도 그 호출을 모른다</li>
 *   <li>RTSP 실시간 영상 클래스·액티비티·문자열이 제거됐다</li>
 *   <li>남겨야 할 기능(통역 화면 버튼·안경 배터리 표시·폰 카메라 카드 제거 상태)은 그대로다</li>
 * </ul>
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class GlassesLiveRemovedTest {

    private Application app;
    private ServiceController<LiveSessionService> serviceController;
    private LiveSessionService service;
    private FakeGeminiClient fakeClient;
    private ActivityController<MainActivity> activityController;

    private static final class FakeGeminiClient extends GeminiLiveClient {
        volatile boolean ready = true;
        final List<String> toolResponses = new ArrayList<>();

        FakeGeminiClient() {
            super("test-key", Prefs.DEFAULT_MODEL, "", "", true, null);
        }

        @Override
        public boolean isReady() {
            return ready;
        }

        @Override
        public void sendToolResponse(String id, String name, String result) {
            toolResponses.add(name + "|" + id + "|" + result);
        }
    }

    private static final class RecordingListener implements LiveSessionService.Listener {
        final List<String> events = new ArrayList<>();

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
            events.add("mode:" + preset);
        }

        @Override
        public void onPhoneCameraChanged(boolean on) {
            events.add("camera:" + on);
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
        LiveSessionService.exitKillsProcess = false;
        AppExit.finishAll();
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
        try {
            setServiceRunning(false);
        } catch (Exception ignored) {
        }
        LiveSessionService.exitKillsProcess = true;
        AppExit.finishAll();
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

    // ---- 1. 메인 화면에서 [📡 안경 실시간 화면] 제거 ----

    @Test
    public void mainScreenHasNoGlassesLiveButtonOrInlineCard() {
        MainActivity activity = buildMain();
        idleMain();

        String[] removedIds = new String[]{"glassesLiveButton", "glassesLiveCard", "glassesLiveSurface",
                "glassesLiveStatusText", "glassesLiveDetailText", "glassesLivePlaceholderText",
                "glassesLiveConversationText", "glassesLiveAskButton", "glassesLiveStopButton",
                "glassesLiveRetryButton", "glassesLiveVideoFrame"};
        for (String id : removedIds) {
            assertEquals("1.0.11 — activity_main.xml 에서 " + id + " 가 완전히 제거되어 id 가 없다",
                    0, app.getResources().getIdentifier(id, "id", app.getPackageName()));
        }
        assertFalse("메인 화면 어디에도 '안경 실시간 화면' 문구가 보이지 않는다",
                hasText(activity.getWindow().getDecorView(), "안경 실시간 화면"));
        assertFalse("메인 화면 어디에도 '실시간 화면' 버튼이 보이지 않는다",
                hasText(activity.getWindow().getDecorView(), "실시간 화면"));

        assertEquals("문자열 리소스도 제거", 0,
                app.getResources().getIdentifier("main_live_preview", "string", app.getPackageName()));
        assertEquals("안경 실시간 화면 액티비티 문자열도 제거", 0,
                app.getResources().getIdentifier("live_title", "string", app.getPackageName()));
    }

    @Test
    public void mainScreenKeepsInterpreterAndOtherFeatures() {
        MainActivity activity = buildMain();
        idleMain();

        Button interpreter = activity.findViewById(R.id.interpreterButton);
        assertNotNull("🗣️ 통역 화면 버튼은 그대로다", interpreter);
        assertEquals(app.getString(R.string.main_interpreter), interpreter.getText().toString());
        assertNotNull("대화 시작 버튼 유지", activity.findViewById(R.id.startButton));
        assertNotNull("이어폰 동시통역 버튼 유지", activity.findViewById(R.id.simulButton));
        assertNotNull("동영상 소리 번역 버튼 유지", activity.findViewById(R.id.videoTranslateButton));
        assertNotNull("회의 녹음 버튼 유지", activity.findViewById(R.id.meetingButton));
        assertNotNull("주변·길 안내 버튼 유지", activity.findViewById(R.id.nearbyButton));
        assertNotNull("안경 Wi-Fi 가져오기 유지", activity.findViewById(R.id.wifiImportButton));
        assertNotNull("안경 배터리 표시 유지", activity.findViewById(R.id.glassesBatteryText));
    }

    // ---- 2. 음성 명령 도구 toggle_glasses_live 제거 ----

    @Test
    public void toggleGlassesLiveIsGoneFromPromptAndToolDeclarations() throws Exception {
        String commands = app.getString(R.string.prompt_voice_commands);
        assertFalse("1.0.11 — 프롬프트에 toggle_glasses_live 가 없다",
                commands.contains("toggle_glasses_live"));
        assertFalse("프롬프트에 '실시간 화면 켜줘' 안내가 없다", commands.contains("실시간 화면 켜줘"));
        assertFalse("프롬프트에 1.8초 안경 화면 안내가 없다", commands.contains("1.8초마다 안경"));
        assertTrue("기존 모드 전환 도구는 그대로 있다",
                commands.contains("switch_mode(mode=") && commands.contains("free")
                        && commands.contains("interpreter") && commands.contains("drive"));
        assertTrue("폰 카메라 도구는 그대로 있다", commands.contains("toggle_phone_camera(on=true)"));

        GeminiLiveClient client = new GeminiLiveClient("k", "m", "p", "", true, null);
        Method method = GeminiLiveClient.class.getDeclaredMethod("buildToolDeclarations");
        method.setAccessible(true);
        JSONArray declarations = (JSONArray) method.invoke(client);
        List<String> names = new ArrayList<>();
        for (int i = 0; i < declarations.length(); i++) {
            JSONObject item = declarations.getJSONObject(i);
            names.add(item.getString("name"));
        }
        assertFalse("toggle_glasses_live 도구 선언이 제거됐다: " + names,
                names.contains("toggle_glasses_live"));
        assertTrue("switch_mode 도구는 유지", names.contains("switch_mode"));
        assertTrue("look_and_answer 도구는 유지", names.contains("look_and_answer"));
        assertTrue("toggle_phone_camera 도구는 유지", names.contains("toggle_phone_camera"));
        assertTrue("end_session 도구는 유지", names.contains("end_session"));
    }

    @Test
    public void serviceTreatsToggleGlassesLiveCallAsUnsupported() {
        createService();
        RecordingListener listener = new RecordingListener();
        LiveSessionService.addListener(listener);
        try {
            AppState.setVisible(true);
            AppState.setScreen(AppState.SCREEN_MAIN);

            service.liveListener.onToolCall("call-1", "toggle_glasses_live", "{\"on\":true}");
            idleMain();

            assertEquals("1.0.11 — 알 수 없는 도구로 응답한다",
                    "toggle_glasses_live|call-1|unsupported", fakeClient.toolResponses.get(0));
            assertTrue("메인 화면에 아무 요청도 전달되지 않는다", listener.events.isEmpty());
        } finally {
            LiveSessionService.removeListener(listener);
        }
    }

    // ---- 3. RTSP 실시간 영상 코드·화면 제거 ----

    @Test
    public void glassesLivePreviewClassesAreRemoved() {
        String[] gone = new String[]{
                "com.kangseongsig.w630t.GlassesLivePreview",
                "com.kangseongsig.w630t.GlassesLivePreviewActivity",
                "com.kangseongsig.w630t.GlassesLiveController",
                "com.kangseongsig.w630t.GlassesRtspPlayer",
                "com.kangseongsig.w630t.LivePreviewProtocol",
        };
        for (String name : gone) {
            try {
                Class.forName(name);
                fail("1.0.11 — 안경 실시간 화면 클래스가 제거되어야 한다: " + name);
            } catch (ClassNotFoundException expected) {
                // 통과
            }
        }
    }

    @Test
    public void serviceHasNoGlassesLiveStreamingApi() {
        String[] gone = new String[]{
                "sendGlassesFrame", "announceGlassesStream", "isLiveReady",
                "isGlassesStreamActive", "requestGlassesLive", "consumePendingGlassesLiveRequest",
                "clearLatestGlassesFrame",
        };
        for (String name : gone) {
            boolean found = false;
            for (Method m : LiveSessionService.class.getDeclaredMethods()) {
                if (m.getName().equals(name)) {
                    found = true;
                }
            }
            assertFalse("1.0.11 — LiveSessionService." + name + " 가 제거되어야 한다", found);
        }
    }

    @Test
    public void mainActivityHasNoGlassesLiveEntryPoint() {
        String[] gone = new String[]{"startGlassesLivePreview", "stopGlassesLivePreview",
                "onGlassesLiveButtonClicked", "askGlassesLiveFrame"};
        for (String name : gone) {
            boolean found = false;
            for (Method m : MainActivity.class.getDeclaredMethods()) {
                if (m.getName().equals(name)) {
                    found = true;
                }
            }
            assertFalse("1.0.11 — MainActivity." + name + " 가 제거되어야 한다", found);
        }
    }

    // ---- 4. 그대로 남는 메인 화면 기능 ----

    @Test
    public void mainScreenHidesOrRemovesPhoneCameraCard() throws Exception {
        MainActivity activity = buildMain();
        idleMain();

        String[] removedIds = new String[]{"phoneCameraCard", "cameraButton", "cameraPreview", "cameraStatusText"};
        for (String id : removedIds) {
            assertEquals("1.0.2 — activity_main.xml 에서 " + id + " 가 완전히 제거되어 id 가 없다",
                    0, app.getResources().getIdentifier(id, "id", app.getPackageName()));
        }

        String title = app.getString(R.string.main_phone_camera);
        assertTrue("문자열 제목은 '폰 카메라 실시간' 을 포함한다", title.contains("폰 카메라 실시간"));
        assertFalse("메인 화면 어디에도 '폰 카메라 실시간' 항목이 보이지 않는다",
                hasText(activity.getWindow().getDecorView(), title));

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
}
