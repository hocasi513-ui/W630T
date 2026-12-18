package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.Spinner;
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
import java.util.Set;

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
        Prefs.setWakeWordSelection(app, "jenny", "");
        Prefs.setGlasses(app, "", "");
        // GlassesBle 는 프로세스에 하나만 두는 싱글턴이라, 테스트마다 새 Application 이 생기면
        // 예전 Application 의 저장소를 들고 있을 수 있다. 테스트에서는 비운다.
        try {
            java.lang.reflect.Field shared = GlassesBle.class.getDeclaredField("shared");
            shared.setAccessible(true);
            shared.set(null, null);
        } catch (Exception ignored) {
        }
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
        assertEquals("헤이 제니", WakeWordEngine.DEFAULT_PHRASE);
        assertEquals("헤이 제니", WakeWordPresets.defaultPreset().label);
    }

    // ---- 1b. 0.7.0 기기별 호출어 프리셋 ----

    @Test
    public void presetsAreFiveAndAllWordsInModelVocabulary() {
        String[] labels = {"헤이 제니", "헤이 루시", "헤이 자비스", "헤이 맥스", "헤이 코코"};
        String[] ids = {"jenny", "lucy", "jarvis", "max", "coco"};
        assertEquals(5, WakeWordPresets.PRESETS.length);
        Set<String> vocab = WakeWordPresets.vocabulary(app);
        assertNotNull(vocab);
        assertTrue(vocab.size() > 100000);
        for (int i = 0; i < WakeWordPresets.PRESETS.length; i++) {
            WakeWordPresets.Preset preset = WakeWordPresets.PRESETS[i];
            assertEquals(ids[i], preset.id);
            assertEquals(labels[i], preset.label);
            for (String phrase : preset.phrases) {
                for (String word : phrase.split(" ")) {
                    assertTrue("missing in vocab: " + word, vocab.contains(word));
                }
            }
        }
    }

    @Test
    public void eachPresetGrammarMatchesOnlyItsOwnWord() {
        assertTrue(WakeWordEngine.matches("hey lucy", WakeWordPresets.grammarFor("lucy")));
        assertTrue(WakeWordEngine.matches("hey luci", WakeWordPresets.grammarFor("lucy")));
        assertTrue(WakeWordEngine.matches("hey jarvis", WakeWordPresets.grammarFor("jarvis")));
        assertTrue(WakeWordEngine.matches("hey tavis", WakeWordPresets.grammarFor("jarvis")));
        assertTrue(WakeWordEngine.matches("hey max", WakeWordPresets.grammarFor("max")));
        assertTrue(WakeWordEngine.matches("hey mac", WakeWordPresets.grammarFor("max")));
        assertTrue(WakeWordEngine.matches("hey koko", WakeWordPresets.grammarFor("coco")));
        assertTrue(WakeWordEngine.matches("hey cocoa", WakeWordPresets.grammarFor("coco")));

        assertFalse(WakeWordEngine.matches("hey jenny", WakeWordPresets.grammarFor("lucy")));
        assertFalse(WakeWordEngine.matches("hey lucy", WakeWordPresets.grammarFor("jenny")));
        assertFalse(WakeWordEngine.matches("hey max", WakeWordPresets.grammarFor("coco")));
        assertFalse(WakeWordEngine.matches("lucy", WakeWordPresets.grammarFor("lucy")));
        assertFalse(WakeWordEngine.matches("max", WakeWordPresets.grammarFor("max")));
        assertFalse(WakeWordEngine.matches("[unk]", WakeWordPresets.grammarFor("coco")));
    }

    @Test
    public void wakeWordSelectionChangesLabelAndGrammar() {
        assertEquals("jenny", Prefs.wakeWordId(app));
        assertEquals("헤이 제니", Prefs.wakeWordLabel(app));
        assertTrue(Prefs.wakeWordGrammar(app).contains("hey jenny"));

        Prefs.setWakeWordSelection(app, "lucy", "");
        assertEquals("lucy", Prefs.wakeWordId(app));
        assertEquals("헤이 루시", Prefs.wakeWordLabel(app));
        assertTrue(Prefs.wakeWordGrammar(app).contains("hey lucy"));
        assertFalse(Prefs.wakeWordGrammar(app).contains("hey jenny"));

        // 알 수 없는 id 는 기본 호출어로 안전하게 돌아간다.
        Prefs.get(app).edit().putString("wake_word_id", "no-such-word").apply();
        assertEquals("jenny", Prefs.wakeWordId(app));
        assertEquals("헤이 제니", Prefs.wakeWordLabel(app));
    }

    @Test
    public void customWakeWordGrammarValidatesAgainstVocabulary() {
        Prefs.setWakeWordSelection(app, "custom", "Hey Tony");
        assertEquals("custom", Prefs.wakeWordId(app));
        assertEquals("hey tony", Prefs.wakeWordCustom(app));
        assertEquals("hey tony", Prefs.wakeWordLabel(app));
        String grammar = Prefs.wakeWordGrammar(app);
        assertTrue(grammar.contains("hey tony"));
        assertTrue(WakeWordEngine.matches("hey tony", grammar));
        // 지나가는 소리(decoy)로 넣은 다른 프리셋 이름은 이 기기의 호출어가 아니다.
        assertFalse(WakeWordEngine.matches("hey jenny", grammar));
        assertFalse(WakeWordEngine.matches("hey lucy", grammar));

        assertTrue(WakeWordPresets.unknownWords(app, "hey tony").isEmpty());
        List<String> unknown = WakeWordPresets.unknownWords(app, "hey zzzzzz");
        assertTrue(unknown.toString(), unknown.contains("zzzzzz"));
        // 한글만 적으면 영문으로 다듬을 것이 없다.
        assertEquals("", WakeWordPresets.normalizeCustom("헤이 토니"));
        // 비어 있는 직접 입력은 저장되지 않고 기본값으로 돌아간다.
        Prefs.setWakeWordSelection(app, "custom", "   ");
        assertEquals("jenny", Prefs.wakeWordId(app));
        assertEquals("헤이 제니", Prefs.wakeWordLabel(app));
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
        TextView title = controller.get().findViewById(R.id.wakeTitleText);
        TextView status = controller.get().findViewById(R.id.wakeStatusText);
        assertNotNull(button);
        assertNotNull(title);
        assertNotNull(status);
        assertEquals(controller.get().getString(R.string.wake_turn_on), button.getText().toString());
        assertEquals(controller.get().getString(R.string.wake_off_hint_default), status.getText().toString());
        assertEquals("🎙️ \"헤이 제니\" 호출 대기", title.getText().toString());
    }

    @Test
    public void mainWakeCardTitleFollowsSelectedWakeWord() {
        Prefs.setWakeWordSelection(app, "max", "");
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        TextView title = activity.findViewById(R.id.wakeTitleText);
        TextView status = activity.findViewById(R.id.wakeStatusText);
        assertNotNull(title);
        assertEquals("🎙️ \"헤이 맥스\" 호출 대기", title.getText().toString());
        assertTrue(status.getText().toString().contains("헤이 맥스"));
    }

    @Test
    public void mainHeaderTitleTextIsRemoved() {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        View decor = activity.getWindow().getDecorView();
        assertNull(findTextViewWithText(decor, "W630T 라이브"));
        assertNull(findTextViewWithText(decor, "W630T LIVE"));
    }

    private static TextView findTextViewWithText(View view, String text) {
        if (view instanceof TextView && text.equals(String.valueOf(((TextView) view).getText()))) {
            return (TextView) view;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView found = findTextViewWithText(group.getChildAt(i), text);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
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

    @Test
    public void wakeRefreshWithoutMicPermissionStopsSafely() {
        Prefs.setWakeWordSelection(app, "lucy", "");
        Prefs.setWakeWord(app, true);
        Intent intent = new Intent(app, LiveSessionService.class);
        intent.setAction(LiveSessionService.ACTION_WAKE_REFRESH);
        ServiceController<LiveSessionService> controller =
                Robolectric.buildService(LiveSessionService.class, intent);
        controller.create().startCommand(0, 0);
        assertFalse(LiveSessionService.isListening());
        assertFalse(Prefs.wakeWord(app));
        controller.destroy();
    }

    // ---- 4b. 설정 화면: 호출어 저장·즉시 재시작 요청 ----

    @Test
    public void settingsSavesSelectedWakeWordAndAsksServiceToRefresh() {
        Prefs.setWakeWord(app, true);
        SettingsActivity activity = Robolectric.buildActivity(SettingsActivity.class).setup().get();
        Spinner wakeSpinner = activity.findViewById(R.id.wakeSpinner);
        assertNotNull(wakeSpinner);
        wakeSpinner.setSelection(1); // 헤이 루시
        activity.findViewById(R.id.saveButton).performClick();

        assertEquals("lucy", Prefs.wakeWordId(app));
        assertEquals("헤이 루시", Prefs.wakeWordLabel(app));
        Intent started = Shadows.shadowOf(activity).getNextStartedService();
        assertNotNull(started);
        assertEquals(LiveSessionService.ACTION_WAKE_REFRESH, started.getAction());
    }

    @Test
    public void settingsRejectsUnknownCustomWakeWord() {
        SettingsActivity activity = Robolectric.buildActivity(SettingsActivity.class).setup().get();
        Spinner wakeSpinner = activity.findViewById(R.id.wakeSpinner);
        EditText custom = activity.findViewById(R.id.customWakeInput);
        assertNotNull(wakeSpinner);
        assertNotNull(custom);
        wakeSpinner.setSelection(5); // 직접 입력 (영문)
        custom.setText("hey zzzzzz");
        activity.findViewById(R.id.saveButton).performClick();

        assertFalse(activity.isFinishing());
        assertEquals("jenny", Prefs.wakeWordId(app));
    }

    @Test
    public void settingsAcceptsValidCustomWakeWord() {
        SettingsActivity activity = Robolectric.buildActivity(SettingsActivity.class).setup().get();
        Spinner wakeSpinner = activity.findViewById(R.id.wakeSpinner);
        EditText custom = activity.findViewById(R.id.customWakeInput);
        wakeSpinner.setSelection(5);
        custom.setText("Hey Tony");
        activity.findViewById(R.id.saveButton).performClick();

        assertEquals("custom", Prefs.wakeWordId(app));
        assertEquals("hey tony", Prefs.wakeWordLabel(app));
        assertTrue(Prefs.wakeWordGrammar(app).contains("hey tony"));
    }

    // ---- 4c. HeyCyan 계열 안경 이름 확장 (0.7.0) ----

    @Test
    public void heyCyanFamilyNamesAreRecognized() {
        assertTrue(GlassesBle.looksLikeGlasses("W630T"));
        assertTrue(GlassesBle.looksLikeGlasses("W610"));
        assertTrue(GlassesBle.looksLikeGlasses("W610T"));
        assertTrue(GlassesBle.looksLikeGlasses("M88"));
        assertTrue(GlassesBle.looksLikeGlasses("M88Pro"));
        assertTrue(GlassesBle.looksLikeGlasses("M01"));
        assertTrue(GlassesBle.looksLikeGlasses("M02S"));
        assertTrue(GlassesBle.looksLikeGlasses("W640T"));
        assertTrue(GlassesBle.looksLikeGlasses("W650T"));
        assertTrue(GlassesBle.looksLikeGlasses("HeyCyan W610"));
        assertTrue(GlassesBle.looksLikeGlasses("AQCO1W630_V1"));

        assertFalse(GlassesBle.looksLikeGlasses("Galaxy Buds2"));
        assertFalse(GlassesBle.looksLikeGlasses("iPhone"));
        assertFalse(GlassesBle.looksLikeGlasses("Mi Smart Band 7"));
        assertFalse(GlassesBle.looksLikeGlasses("JBL Flip 6"));
        assertFalse(GlassesBle.looksLikeGlasses("WH-1000XM5"));
        assertFalse(GlassesBle.looksLikeGlasses(""));
        assertFalse(GlassesBle.looksLikeGlasses(null));
    }

    @Test
    public void settingsListsFoundGlassesAndSelectsOne() {
        SettingsActivity activity = Robolectric.buildActivity(SettingsActivity.class).setup().get();
        activity.addGlassesCandidate("W630T", "AA:BB:CC:DD:EE:01");
        activity.addGlassesCandidate("M88Pro", "AA:BB:CC:DD:EE:02");
        ViewGroup candidates = activity.findViewById(R.id.glassesCandidates);
        assertNotNull(candidates);
        assertEquals(View.VISIBLE, candidates.getVisibility());
        assertEquals(3, candidates.getChildCount()); // 안내 글 + 버튼 2개
        Button second = (Button) candidates.getChildAt(2);
        assertTrue(second.getText().toString().contains("M88Pro"));
        second.performClick();
        assertEquals("M88Pro", Prefs.glassesName(app));
        assertEquals("AA:BB:CC:DD:EE:02", Prefs.glassesAddress(app));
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
