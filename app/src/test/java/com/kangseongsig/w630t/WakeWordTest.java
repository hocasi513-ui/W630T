package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;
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

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * 0.6.0 — "헤이 제니" 호출어 대기와 말로 앱 열기·검색 검증.
 *
 * <p>호출어 인식 자체는 Vosk 네이티브 라이브러리가 필요해 테스트 JVM 에서 돌릴 수 없다.
 * 대신 (1) 알아들은 글자 판정, (2) 설정·화면 상태, (3) 서비스 켜기/끄기 경로,
 * (4) Gemini 에 보내는 도구 목록, (5) 앱 열기/검색 인텐트를 확인한다.
 * 실제 인식률은 PC 에서 같은 모델·문법으로 오디오를 돌려 확인했다(작업 보고 참고).
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class WakeWordTest {

    private Context app;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        Prefs.setWakeWord(app, false);
        Prefs.setApiKey(app, "test-key");
        // 다른 테스트가 켜 둔 "화면 보임" 상태를 되돌린다(앱이 뒤에 있을 때의 경로를 본다).
        AppState.setVisible(false);
    }

    // ---- 1. 호출어 판정 ----

    @Test
    public void detectsHeyJenny() {
        assertTrue(WakeWordEngine.matches("hey jenny"));
        assertTrue(WakeWordEngine.matches("[unk] hey jenny"));
        assertTrue(WakeWordEngine.matches("hey jennie"));
        assertTrue(WakeWordEngine.matches("he jenny"));
        assertTrue(WakeWordEngine.matches("HEY JENNY"));
    }

    @Test
    public void ignoresJennyAloneAndNoise() {
        // 단독 "제니" 로 대화가 저절로 시작되면 안 된다(요청 사항).
        assertFalse(WakeWordEngine.matches("jenny"));
        assertFalse(WakeWordEngine.matches("[unk] jenny"));
        assertFalse(WakeWordEngine.matches("hey"));
        assertFalse(WakeWordEngine.matches("[unk]"));
        assertFalse(WakeWordEngine.matches(""));
        assertFalse(WakeWordEngine.matches(null));
        assertFalse(WakeWordEngine.matches("오늘 날씨가 참 좋네요"));
    }

    @Test
    public void phraseLabelIsKorean() {
        assertEquals("헤이 제니", WakeWordEngine.PHRASE);
    }

    // ---- 2. 설정 ----

    @Test
    public void wakePrefDefaultsOff() {
        assertFalse(Prefs.wakeWord(app));
        Prefs.setWakeWord(app, true);
        assertTrue(Prefs.wakeWord(app));
    }

    // ---- 3. 화면 ----

    @Test
    public void mainShowsWakeCard() {
        ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup();
        View decor = controller.get().getWindow().getDecorView();
        int w = View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY);
        int h = View.MeasureSpec.makeMeasureSpec(2340, View.MeasureSpec.EXACTLY);
        decor.measure(w, h);
        decor.layout(0, 0, decor.getMeasuredWidth(), decor.getMeasuredHeight());

        Button button = controller.get().findViewById(R.id.wakeButton);
        TextView status = controller.get().findViewById(R.id.wakeStatusText);
        assertNotNull(button);
        assertNotNull(status);
        assertEquals(controller.get().getString(R.string.wake_turn_on), button.getText().toString());
        assertEquals(controller.get().getString(R.string.wake_off_hint), status.getText().toString());
        assertTrue(controller.get().getString(R.string.main_wake_word).contains("헤이 제니"));
    }

    @Test
    public void wakeButtonLabelFollowsPref() {
        Prefs.setWakeWord(app, true);
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        Button button = activity.findViewById(R.id.wakeButton);
        assertEquals(activity.getString(R.string.wake_turn_off), button.getText().toString());
    }

    // ---- 4. 서비스 켜기/끄기 ----

    @Test
    public void wakeOffClearsPrefAndStopsService() {
        Prefs.setWakeWord(app, true);
        Intent intent = new Intent(app, LiveSessionService.class);
        intent.setAction(LiveSessionService.ACTION_WAKE_OFF);
        ServiceController<LiveSessionService> controller =
                Robolectric.buildService(LiveSessionService.class, intent);
        controller.create().startCommand(0, 0);
        assertFalse(Prefs.wakeWord(app));
        assertFalse(LiveSessionService.isListening());
        controller.destroy();
    }

    @Test
    public void wakeOnWithoutMicPermissionDoesNotStayOn() {
        // Robolectric 기본값은 마이크 권한 거부 → 켜 두면 안 되고 안내만 남긴다.
        Intent intent = new Intent(app, LiveSessionService.class);
        intent.setAction(LiveSessionService.ACTION_WAKE_ON);
        ServiceController<LiveSessionService> controller =
                Robolectric.buildService(LiveSessionService.class, intent);
        controller.create().startCommand(0, 0);
        assertFalse(Prefs.wakeWord(app));
        assertFalse(LiveSessionService.isListening());
        controller.destroy();
    }

    // ---- 5. 새 도구 선언 ----

    @Test
    public void toolDeclarationsIncludeAppTools() throws Exception {
        GeminiLiveClient client = new GeminiLiveClient("k", "m", "p", "", true, null);
        Method method = GeminiLiveClient.class.getDeclaredMethod("buildToolDeclarations");
        method.setAccessible(true);
        JSONArray declarations = (JSONArray) method.invoke(client);
        List<String> names = new ArrayList<>();
        for (int i = 0; i < declarations.length(); i++) {
            JSONObject item = declarations.getJSONObject(i);
            names.add(item.getString("name"));
        }
        assertTrue(names.toString(), names.contains("launch_app"));
        assertTrue(names.toString(), names.contains("search_in_app"));
        assertTrue(names.toString(), names.contains("switch_mode"));
        assertTrue(names.toString(), names.contains("end_session"));
        assertTrue(names.toString(), names.contains("toggle_phone_camera"));
    }

    // ---- 6. 앱 열기 / 검색 ----

    @Test
    public void appSearchPrefersInstalledAppUrl() {
        Intent naver = AppLauncher.resolveSearch(app, "naver", "강남 맛집");
        assertNotNull(naver);
        assertTrue(naver.getDataString().startsWith("https://m.search.naver.com/search.naver?query="));

        Intent youtube = AppLauncher.resolveSearch(app, "youtube", "고양이 영상");
        assertNotNull(youtube);
        assertTrue(youtube.getDataString().contains("youtube.com/results?search_query="));

        Intent google = AppLauncher.resolveSearch(app, "무엇이든", "환율");
        assertNotNull(google);
        assertTrue(google.getDataString().startsWith("https://www.google.com/search?q="));
    }

    @Test
    public void unknownAppFallsBackToNotification() throws Exception {
        ServiceController<LiveSessionService> controller =
                Robolectric.buildService(LiveSessionService.class).create();
        LiveSessionService service = controller.get();
        Method launch = LiveSessionService.class.getDeclaredMethod("launchApp", String.class);
        launch.setAccessible(true);
        // Robolectric 에는 실행할 앱 목록이 없으므로 찾기 실패 → 검색 알림으로 대신한다.
        Object found = launch.invoke(service, "유튜브");
        assertEquals(Boolean.FALSE, found);
        NotificationManager manager =
                (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
        assertNotNull(manager);
        assertEquals(1, Shadows.shadowOf(manager).getAllNotifications().size());

        Method search = LiveSessionService.class.getDeclaredMethod("searchInApp", String.class, String.class);
        search.setAccessible(true);
        Object ok = search.invoke(service, "youtube", "고양이 영상");
        assertEquals(Boolean.TRUE, ok);
        controller.destroy();
    }
}
