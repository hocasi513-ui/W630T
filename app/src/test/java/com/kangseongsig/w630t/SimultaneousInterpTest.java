package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;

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
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowApplication;

/**
 * 1.0.6 — 🎧 이어폰 동시통역(듣기 전용) 시험.
 *
 * <ul>
 *   <li>동시통역 세션에만 setup.realtimeInputConfig.automaticActivityDetection 이 붙는다
 *       (기존 자유 대화·대면 통역·운전 모드에는 붙지 않는다)</li>
 *   <li>setup 이 거부되면 동시통역 VAD 를 먼저 떼고 안전한 기본 setup 으로 다시 시도한다</li>
 *   <li>동시통역 전용 시스템 프롬프트(2~4단어·짧은 절 단위 즉시 통역, 한국어 번역만, 한국어는 조용히 넘김)와
 *       상대 언어 선택 규칙({@link InterpLanguage#simultaneousRule})</li>
 *   <li>이어폰(블루투스·유선)으로 들을 때만 에코 잠금을 풀고 풀듀플렉스로 상시 수신하며,
 *       폰 스피커·W630T 오픈이어 안경에서는 기존 에코 방지 잠금을 유지한다</li>
 *   <li>유선 이어폰 라우팅({@link AudioEngine#preferredTarget})과 통역 화면·메인 화면 토글</li>
 * </ul>
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class SimultaneousInterpTest {

    private Application app;
    private ShadowApplication shadowApp;
    private ActivityController<MainActivity> mainController;
    private ActivityController<InterpreterActivity> interpController;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        shadowApp = Shadows.shadowOf(app);
        Prefs.setSeenGuide(app, true);
        Prefs.setApiKey(app, "test-key");
        Prefs.setPreset(app, 0);
        Prefs.setInterpSimultaneous(app, false);
        Prefs.setInterpLanguage(app, InterpLanguage.AUTO);
        Prefs.setInterpForceSpeaker(app, false);
        Prefs.setFullDuplex(app, false);
        Prefs.setWakeWord(app, false);
        Prefs.setPhoneCamera(app, false);
        Prefs.setGlasses(app, "", "");
        ApiModePrefs.setMode(app, ApiModePrefs.MODE_FREE);
        ApiModePrefs.setFreeApiKey(app, "");
        ApiModePrefs.setPaidApiKey(app, "");
        AppState.setVisible(false);
        LiveSessionService.exitKillsProcess = false;
        AppExit.finishAll();
        drainStartedActivities();
    }

    @After
    public void tearDown() {
        if (interpController != null) {
            try {
                interpController.pause().stop().destroy();
            } catch (Exception ignored) {
            }
            interpController = null;
        }
        if (mainController != null) {
            try {
                mainController.pause().stop().destroy();
            } catch (Exception ignored) {
            }
            mainController = null;
        }
    }

    private void drainStartedActivities() {
        while (shadowApp.getNextStartedActivity() != null) {
            // 남아 있는 인텐트를 비운다.
        }
    }

    // ---- 1. 저장 값 ----

    @Test
    public void simultaneousPrefDefaultsToOffAndIsSaved() {
        assertFalse("기본은 기존 대면 양방향 통역이어야 한다", Prefs.interpSimultaneous(app));
        Prefs.setInterpSimultaneous(app, true);
        assertTrue(Prefs.interpSimultaneous(app));
        Prefs.setInterpSimultaneous(app, false);
        assertFalse(Prefs.interpSimultaneous(app));
    }

    // ---- 2. 동시통역 전용 저지연 VAD(realtimeInputConfig) ----

    @Test
    public void simultaneousSetupSendsLowLatencyVadConfig() throws Exception {
        GeminiLiveClient client = new GeminiLiveClient(
                "test-key", "gemini-3.8-live", "prompt", "", true, true, null);
        assertTrue(client.isLowLatencyVad());

        JSONObject root = new JSONObject(client.buildSetupForTest());
        JSONObject setup = root.getJSONObject("setup");
        JSONObject realtime = setup.getJSONObject("realtimeInputConfig");
        JSONObject detection = realtime.getJSONObject("automaticActivityDetection");
        assertEquals("START_SENSITIVITY_HIGH", detection.getString("startOfSpeechSensitivity"));
        assertEquals("END_SENSITIVITY_HIGH", detection.getString("endOfSpeechSensitivity"));
        assertEquals(100, detection.getInt("prefixPaddingMs"));
        assertEquals(250, detection.getInt("silenceDurationMs"));

        // 기존 setup 구성은 그대로 남아 있어야 한다.
        assertTrue(setup.has("model"));
        assertTrue(setup.has("generationConfig"));
        assertTrue(setup.has("inputAudioTranscription"));
        assertTrue(setup.has("outputAudioTranscription"));
        assertTrue(setup.has("contextWindowCompression"));
        assertTrue("도구 설정은 그대로", setup.has("tools"));
    }

    @Test
    public void existingModesDoNotSendRealtimeInputConfig() throws Exception {
        for (boolean tools : new boolean[]{true, false}) {
            GeminiLiveClient client = new GeminiLiveClient(
                    "test-key", "gemini-3.8-live", "prompt", "", tools, null);
            assertFalse("기존 생성자는 동시통역 VAD 꺼짐", client.isLowLatencyVad());
            JSONObject setup = new JSONObject(client.buildSetupForTest()).getJSONObject("setup");
            assertFalse("자유 대화·대면 통역·운전 모드 setup 에는 realtimeInputConfig 가 없어야 한다",
                    setup.has("realtimeInputConfig"));
            assertTrue(setup.has("generationConfig"));
        }
    }

    @Test
    public void lowLatencyVadCanBeBuiltDirectlyWithoutClient() throws Exception {
        JSONObject config = GeminiLiveClient.buildRealtimeInputConfig();
        JSONObject detection = config.getJSONObject("automaticActivityDetection");
        assertEquals(GeminiLiveClient.VAD_START_SENSITIVITY,
                detection.getString("startOfSpeechSensitivity"));
        assertEquals(GeminiLiveClient.VAD_END_SENSITIVITY,
                detection.getString("endOfSpeechSensitivity"));
        assertEquals(GeminiLiveClient.VAD_PREFIX_PADDING_MS, detection.getInt("prefixPaddingMs"));
        assertEquals(GeminiLiveClient.VAD_SILENCE_DURATION_MS, detection.getInt("silenceDurationMs"));
        assertEquals(250, detection.getInt("silenceDurationMs"));
    }

    @Test
    public void rejectedSetupDropsVadFirstThenTools() {
        assertEquals("동시통역 VAD 가 켜져 있으면 그것부터 뗀다",
                GeminiLiveClient.SETUP_FALLBACK_DROP_VAD,
                GeminiLiveClient.setupFallbackAction(true, true));
        assertEquals(GeminiLiveClient.SETUP_FALLBACK_DROP_VAD,
                GeminiLiveClient.setupFallbackAction(true, false));
        assertEquals("VAD 가 이미 빠진 뒤에는 도구를 뗀다",
                GeminiLiveClient.SETUP_FALLBACK_DROP_TOOLS,
                GeminiLiveClient.setupFallbackAction(false, true));
        assertEquals("더 뗄 것이 없으면 오류를 그대로 알린다",
                GeminiLiveClient.SETUP_FALLBACK_NONE,
                GeminiLiveClient.setupFallbackAction(false, false));
    }

    // ---- 3. 동시통역 전용 시스템 프롬프트 ----

    @Test
    public void simultaneousPromptRequiresImmediateChunkedKoreanOnly() {
        Prefs.setInterpLanguage(app, InterpLanguage.AUTO);
        String prompt = LiveSessionService.simultaneousPrompt(app);
        assertTrue("문장 끝까지 기다리지 말 것: " + prompt, prompt.contains("문장이 끝날 때까지 기다리지 말고"));
        assertTrue("2~4단어 단위: " + prompt, prompt.contains("2~4단어"));
        assertTrue("짧은 절 단위: " + prompt, prompt.contains("짧은 절(구) 단위로"));
        assertTrue("즉시 이어서 통역: " + prompt, prompt.contains("들리는 즉시 자연스러운 한국어로 이어서 통역"));
        assertTrue("오직 한국어 번역 음성만: " + prompt, prompt.contains("오직 한국어 번역 음성만 출력한다"));
        assertTrue("인사·설명·부연·추임새·원문 따라 읽기·사족 금지: " + prompt,
                prompt.contains("인사, 설명, 부연, 추임새") && prompt.contains("원문 따라 읽기")
                        && prompt.contains("사족을 절대 붙이지 않고"));
        assertTrue("한국어는 아무것도 출력하지 않음(완전 무음): " + prompt,
                prompt.contains("이미 한국어인 말") && prompt.contains("완전히 아무것도 출력하지 않는다(무음)"));
        assertFalse("1.0.10 — 모델이 그대로 읽을 지시 표현이 남으면 안 된다", prompt.contains("아무 말도 하지 않"));
        assertFalse("1.0.10 — 모델이 그대로 읽을 지시 표현이 남으면 안 된다", prompt.contains("조용히 넘긴다"));
        assertTrue("외국어는 무조건 한국어로: " + prompt, prompt.contains("한국어가 아닌 모든 외국어"));
        assertTrue("외국어를 영어로 번역하지 않는다: " + prompt, prompt.contains("외국어를 영어로 번역하지 않는다"));
        assertFalse("대면 양방향 규칙(한국어→상대 언어)이 섞이면 안 된다",
                prompt.contains("한국어가 들리면 상대의 언어"));
        assertFalse(prompt.contains("한국어가 들리면 무조건 영어로만"));
    }

    @Test
    public void simultaneousLanguageRuleFollowsSelectedCounterpartLanguage() {
        String auto = InterpLanguage.simultaneousRule(InterpLanguage.AUTO);
        assertTrue(auto.contains("한국어가 아닌 모든 외국어"));
        assertTrue(auto.contains("무조건 한국어로만 통역"));
        assertTrue(auto.contains("한국어가 들리면 번역하지 않고 아무것도 출력하지 않는다"));
        assertFalse("1.0.10 — 메타 문구를 부르는 지시 표현 제거", auto.contains("아무 말도 하지 않"));
        assertFalse("1.0.10 — 메타 문구를 부르는 지시 표현 제거", auto.contains("조용히 넘긴다"));
        assertFalse("자동 감지에는 특정 상대 언어를 못 박지 않는다", auto.contains("상대방 언어는"));
        assertFalse("듣기 전용이라 한국어를 외국어로 되돌리지 않는다", auto.contains("한국어가 들리면 무조건"));

        String ja = InterpLanguage.simultaneousRule("ja");
        assertTrue(ja.contains("상대방 언어는 일본어다"));
        assertTrue(ja.contains("일본어가 들리면 무조건 한국어로만 통역"));
        assertTrue(ja.contains("일본어가 아닌 말이 들리면 번역하지 않고 아무것도 출력하지 않는다"));
        assertFalse("1.0.10 — 메타 문구를 부르는 지시 표현 제거", ja.contains("아무 말도 하지 않"));
        assertFalse(ja.contains("한국어가 들리면 무조건 일본어로만"));

        Prefs.setInterpLanguage(app, "en");
        String enPrompt = LiveSessionService.simultaneousPrompt(app);
        assertTrue(enPrompt.contains("상대방 언어는 영어다"));
        assertTrue(enPrompt.contains("영어가 들리면 무조건 한국어로만 통역"));
    }

    @Test
    public void existingFaceToFaceInterpreterPromptIsUnchanged() {
        Prefs.setInterpLanguage(app, InterpLanguage.AUTO);
        String prompt = LiveSessionService.interpreterPrompt(app);
        assertTrue(prompt.contains("대면 양방향 통역기"));
        assertTrue(prompt.contains("한국어가 들리면 상대의 언어"));
        assertFalse("동시통역 전용 문구가 기존 대면 통역에 섞이지 않는다", prompt.contains("2~4단어"));
        assertFalse(prompt.contains("이어폰 동시통역"));
        // 기존 양방향 언어 규칙도 그대로
        assertTrue(InterpLanguage.promptRule("ja").contains("한국어가 들리면 무조건 일본어로만"));
    }

    // ---- 4. 이어폰 연결 시에만 에코 잠금 우회(풀듀플렉스 상시 수신) ----

    @Test
    public void outputStateDetectsEarphonesSpeakerAndOpenEarGlasses() {
        assertEquals("안경 통화(SCO) 경로 → 안경",
                SimulInterp.OUT_GLASSES,
                SimulInterp.outputState(true, false, "", "W630T_A3E2", "", false));
        assertEquals("블루투스 이어폰(버즈) → 내 귀",
                SimulInterp.OUT_EARPHONES,
                SimulInterp.outputState(false, true, "Galaxy Buds3 Pro", "W630T_A3E2", "", false));
        assertEquals("A2DP 로만 붙은 W630T 안경 → 안경(에코 잠금)",
                SimulInterp.OUT_GLASSES,
                SimulInterp.outputState(false, true, "W630T_A3E2", "", "", false));
        assertEquals("AG66 안경 → 안경(에코 잠금)",
                SimulInterp.OUT_GLASSES,
                SimulInterp.outputState(false, true, "AG66", "", "", false));
        assertEquals("유선 이어폰 → 내 귀",
                SimulInterp.OUT_EARPHONES,
                SimulInterp.outputState(false, false, "", "W630T_A3E2", "", true));
        assertEquals("이어폰 없음 → 폰 스피커",
                SimulInterp.OUT_SPEAKER,
                SimulInterp.outputState(false, false, "", "W630T_A3E2", "", false));
    }

    @Test
    public void fullDuplexOnlyWithEarphonesInSimultaneousMode() {
        assertTrue("동시통역 + 블루투스/유선 이어폰 → 상시 수신",
                SimulInterp.fullDuplexOptIn(false, true, SimulInterp.OUT_EARPHONES, false));
        assertFalse("동시통역이라도 폰 스피커면 에코 잠금 유지",
                SimulInterp.fullDuplexOptIn(false, true, SimulInterp.OUT_SPEAKER, false));
        assertFalse("동시통역이라도 오픈이어 안경이면 에코 잠금 유지",
                SimulInterp.fullDuplexOptIn(false, true, SimulInterp.OUT_GLASSES, false));
        assertFalse("안경 판정이 켜져 있으면 이어폰이어도 잠근다",
                SimulInterp.fullDuplexOptIn(false, true, SimulInterp.OUT_EARPHONES, true));
        assertFalse("동시통역이 아닌 통역 모드에서는 이어폰이어도 기존 규칙(기본 잠금)",
                SimulInterp.fullDuplexOptIn(false, false, SimulInterp.OUT_EARPHONES, false));
        assertTrue("설정의 풀듀플렉스는 기존처럼 동작",
                SimulInterp.fullDuplexOptIn(true, false, SimulInterp.OUT_SPEAKER, false));
        assertFalse("설정의 풀듀플렉스도 오픈이어 안경에서는 잠근다(0.9.12 유지)",
                SimulInterp.fullDuplexOptIn(true, false, SimulInterp.OUT_SPEAKER, true));
    }

    @Test
    public void simultaneousEarphonesKeepUplinkOpenWhileModelSpeaks() {
        // 블루투스 이어폰
        int outBt = SimulInterp.outputState(false, true, "Galaxy Buds3 Pro", "", "", false);
        boolean echoRiskBt = MicDiagnostics.isEchoRiskOutput(false, false, false, true);
        boolean fullBt = SimulInterp.fullDuplexOptIn(false, true, outBt, false);
        assertFalse("이어폰 출력은 에코 위험 출력이 아니다", echoRiskBt);
        assertTrue(fullBt);
        assertFalse("모델이 말하는 중에도 마이크가 열려 있다",
                MicDiagnostics.uplinkMuted(true, false, echoRiskBt, false, fullBt));
        assertFalse("잔향 꼬리(1.1초)에도 잠그지 않는다",
                MicDiagnostics.uplinkMuted(false, true, echoRiskBt, false, fullBt));
        assertTrue("다른 앱 통화/녹음 중에는 언제나 잠근다",
                MicDiagnostics.uplinkMuted(true, false, echoRiskBt, true, fullBt));

        // 유선 이어폰: 블루투스 출력이 아니다 → 에코 위험 판정에는 이어폰으로 알려 준다
        int outWired = SimulInterp.outputState(false, false, "", "", "", true);
        boolean echoRiskWired = MicDiagnostics.isEchoRiskOutput(false, false, false, true);
        boolean fullWired = SimulInterp.fullDuplexOptIn(false, true, outWired, false);
        assertTrue(fullWired);
        assertFalse(MicDiagnostics.uplinkMuted(true, false, echoRiskWired, false, fullWired));
    }

    @Test
    public void simultaneousWithoutEarphonesKeepsEchoLock() {
        // 폰 스피커
        int outSpeaker = SimulInterp.outputState(false, false, "", "", "", false);
        boolean echoRisk = MicDiagnostics.isEchoRiskOutput(false, false, false, false);
        boolean full = SimulInterp.fullDuplexOptIn(false, true, outSpeaker, false);
        assertTrue("폰 스피커는 에코 위험 출력", echoRisk);
        assertFalse(full);
        assertTrue("기존처럼 모델 발화 중에는 업링크를 잠근다",
                MicDiagnostics.uplinkMuted(true, false, echoRisk, false, full));
        assertTrue("잔향 꼬리 동안에도 잠근다",
                MicDiagnostics.uplinkMuted(false, true, echoRisk, false, full));

        // W630T 오픈이어 안경(A2DP)
        int outGlasses = SimulInterp.outputState(false, true, "W630T_A3E2", "", "", false);
        boolean glassesEchoRisk = MicDiagnostics.isEchoRiskOutput(false, false, false, true);
        boolean glassesFull = SimulInterp.fullDuplexOptIn(false, true, outGlasses, true);
        assertFalse("안경이면 풀듀플렉스를 켜지 않는다", glassesFull);
        assertTrue("오픈이어 안경은 에코 잠금 유지",
                MicDiagnostics.uplinkMuted(true, false, glassesEchoRisk, false, glassesFull));
    }

    // ---- 5. 유선 이어폰 라우팅 ----

    @Test
    public void wiredEarphonesRouteToWiredOnlyWhenNoBluetooth() {
        assertEquals("유선 이어폰만 있으면 유선으로 보낸다",
                AudioEngine.PREFER_WIRED,
                AudioEngine.preferredTarget(true, false, false, false, true));
        assertEquals("블루투스 이어폰이 있으면 블루투스 우선(기존 유지)",
                AudioEngine.PREFER_BLUETOOTH,
                AudioEngine.preferredTarget(true, false, false, true, true));
        assertEquals("이어폰이 없으면 기존처럼 폰 스피커",
                AudioEngine.PREFER_SPEAKER,
                AudioEngine.preferredTarget(true, false, false, false, false));
        assertEquals("안경 경로는 기본 라우팅 유지",
                AudioEngine.PREFER_DEFAULT,
                AudioEngine.preferredTarget(true, true, false, false, true));
        assertEquals("폰 스피커 강제가 우선",
                AudioEngine.PREFER_SPEAKER,
                AudioEngine.preferredTarget(true, false, true, false, true));
        assertEquals("통역 상대방(media) 트랙은 언제나 폰 스피커",
                AudioEngine.PREFER_SPEAKER,
                AudioEngine.preferredTarget(false, false, false, false, true));
        // 기존 4인자 함수는 그대로
        assertEquals(AudioEngine.PREFER_SPEAKER,
                AudioEngine.preferredTarget(true, false, false, false));
        assertEquals(AudioEngine.PREFER_BLUETOOTH,
                AudioEngine.preferredTarget(true, false, false, true));
    }

    @Test
    public void wiredOutputDeviceTypesAreRecognised() {
        assertTrue(AudioEngine.isWiredAudioOutputType(android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET));
        assertTrue(AudioEngine.isWiredAudioOutputType(android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES));
        assertTrue(AudioEngine.isWiredAudioOutputType(android.media.AudioDeviceInfo.TYPE_USB_HEADSET));
        assertFalse(AudioEngine.isWiredAudioOutputType(android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER));
        assertFalse(AudioEngine.isWiredAudioOutputType(android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP));
        assertTrue(AudioEngine.wiredOutputRank(android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET)
                < AudioEngine.wiredOutputRank(android.media.AudioDeviceInfo.TYPE_USB_HEADSET));
        assertTrue(AudioEngine.wiredOutputRank(android.media.AudioDeviceInfo.TYPE_USB_HEADSET)
                < AudioEngine.wiredOutputRank(android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES));
    }

    // ---- 6. 화면: 통역 화면·메인 화면 원터치 토글 ----

    @Test
    public void interpreterScreenHasSimultaneousToggleAndShowsHint() {
        Prefs.setPreset(app, 1);
        interpController = Robolectric.buildActivity(InterpreterActivity.class).setup();
        InterpreterActivity activity = interpController.get();
        Button simul = activity.findViewById(R.id.simulButton);
        TextView hint = activity.findViewById(R.id.simulHintText);
        assertNotNull("통역 화면에 🎧 이어폰 동시통역 버튼이 있어야 한다", simul);
        assertNotNull(hint);
        assertFalse("기본은 꺼짐", Prefs.interpSimultaneous(app));
        assertEquals(View.GONE, hint.getVisibility());

        simul.performClick();
        assertTrue(Prefs.interpSimultaneous(app));
        assertEquals("켜면 안내가 보인다", View.VISIBLE, hint.getVisibility());
        assertTrue(String.valueOf(simul.getText()).contains("켜짐"));
        String shown = String.valueOf(hint.getText());
        assertTrue("이어폰 연결 시 완전 동시수신 안내: " + shown, shown.contains("이어폰 연결 시 완전 동시수신"));
        assertTrue("어순 차이 지연 한계 안내", shown.contains("0.5~1초"));

        simul.performClick();
        assertFalse(Prefs.interpSimultaneous(app));
        assertEquals(View.GONE, hint.getVisibility());
        assertTrue(String.valueOf(simul.getText()).contains("끄기"));
    }

    @Test
    public void mainScreenSimultaneousButtonTurnsOnInterpreterMode() {
        shadowApp.grantPermissions(android.Manifest.permission.RECORD_AUDIO);
        assertEquals(PackageManager.PERMISSION_GRANTED,
                app.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO));
        mainController = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = mainController.get();
        Button simul = activity.findViewById(R.id.simulButton);
        assertNotNull("메인 화면에 🎧 이어폰 동시통역 버튼이 있어야 한다", simul);
        drainStartedActivities();

        simul.performClick();
        assertTrue("켜면 동시통역 설정", Prefs.interpSimultaneous(app));
        assertEquals("켜면 통역 모드로 바뀐다", 1, Prefs.preset(app));
        Intent next = shadowApp.getNextStartedActivity();
        assertNotNull("대화 중이 아니면 통역 화면을 연다", next);
        assertEquals(InterpreterActivity.class.getName(), next.getComponent().getClassName());
        assertTrue(String.valueOf(simul.getText()).contains("켜짐"));

        simul.performClick();
        assertFalse("다시 누르면 꺼진다", Prefs.interpSimultaneous(app));
        assertTrue(String.valueOf(simul.getText()).contains("이어폰 동시통역"));
    }

    @Test
    public void leavingInterpreterModeDoesNotHighlightSimultaneousButton() {
        mainController = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = mainController.get();
        Prefs.setInterpSimultaneous(app, true);
        Prefs.setPreset(app, 0);
        activity.updateSimulButton();
        Button simul = activity.findViewById(R.id.simulButton);
        assertTrue("자유 대화 중에는 켜짐으로 강조하지 않는다",
                String.valueOf(simul.getText()).equals(app.getString(R.string.main_simul)));
    }
}
