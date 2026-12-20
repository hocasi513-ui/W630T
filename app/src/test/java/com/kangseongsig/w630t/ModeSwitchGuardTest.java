package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.os.Looper;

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
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 0.9.6 — 자유 대화·운전 중 엉뚱한 외국어 답변과 갑작스러운 통역 모드 전환을 막는 시험.
 *
 * <ul>
 *   <li>기본·자유·운전 프롬프트에 한국어 고정 규칙이 있고, 저장된 문구에는 한 번만 덧붙는다</li>
 *   <li>음성 명령 안내에 모드 전환 남발 금지와 "일반/라이브/기본 모드" → free 안내가 있다</li>
 *   <li>switch_mode·open_screen(interpreter) 도구 설명이 "직접 명령했을 때만"으로 조여 있다</li>
 *   <li>최근 사용자 자막에 모드 전환 의도가 없으면 도구 호출을 rejected_no_user_request 로 거부한다</li>
 *   <li>예전 클라이언트(이전 세대)의 늦은 콜백은 무시한다</li>
 * </ul>
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class ModeSwitchGuardTest {

    private Application app;
    private ServiceController<LiveSessionService> controller;
    private LiveSessionService service;
    private FakeGeminiClient fake;
    private RecordingListener listener;

    /** GeminiLiveClient 대신 도구 응답을 기록한다. */
    private static final class FakeGeminiClient extends GeminiLiveClient {
        final List<String> toolResponses = new ArrayList<>();

        FakeGeminiClient() {
            super("test-key", Prefs.DEFAULT_MODEL, "", "", true, null);
        }

        @Override
        public void sendToolResponse(String id, String name, String result) {
            toolResponses.add(name + "|" + id + "|" + result);
        }
    }

    private static final class RecordingListener implements LiveSessionService.Listener {
        final List<String> errors = new ArrayList<>();
        final List<Integer> modeChanges = new ArrayList<>();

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
            modeChanges.add(preset);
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
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    private void idleFor(long ms) {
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

    // ---- 1. 프롬프트 문자열 ----

    @Test
    public void freeAndDrivePromptsContainKoreanOnlyLock() {
        String lock = app.getString(R.string.prompt_korean_lock);
        assertTrue(lock.contains("언어 규칙(최우선)"));
        assertTrue(lock.contains("한국어로만"));
        assertTrue(lock.contains("일본어·중국어·영어"));

        for (int id : new int[]{R.string.default_prompt, R.string.preset_prompt_free,
                R.string.preset_prompt_drive}) {
            String prompt = app.getString(id);
            assertTrue(app.getResources().getResourceEntryName(id) + " 에 한국어 고정 규칙",
                    prompt.contains("언어 규칙(최우선)"));
            assertTrue(prompt.contains("한국어로만"));
        }
    }

    @Test
    public void voiceCommandsForbidAccidentalSwitchAndMapLiveModeToFree() {
        String commands = app.getString(R.string.prompt_voice_commands);
        assertTrue("잡음·외국어 이유로 switch_mode/open_screen(interpreter) 금지",
                commands.contains("절대 switch_mode나 open_screen(interpreter)을 부르지 마세요"));
        assertTrue(commands.contains("'통역 모드로 바꿔줘'"));
        assertTrue(commands.contains("일반 모드로"));
        assertTrue(commands.contains("라이브 모드로"));
        assertTrue(commands.contains("기본 모드로"));
        int freeAnchor = commands.indexOf("통역 꺼줘");
        int freeSwitch = commands.indexOf("free", freeAnchor);
        assertTrue("통역 꺼줘 → free 안내가 있다", freeAnchor >= 0 && freeSwitch > freeAnchor);
        String freeLine = commands.substring(freeAnchor, freeSwitch + 4);
        assertTrue(freeLine, freeLine.contains("switch_mode"));
        assertTrue(freeLine, freeLine.contains("라이브 모드로"));
        assertTrue(freeLine, freeLine.contains("일반 모드로"));
        assertTrue(freeLine, freeLine.contains("기본 모드로"));
    }

    @Test
    public void toolDescriptionsOnlyAllowExplicitModeSwitch() throws Exception {
        GeminiLiveClient client = new GeminiLiveClient("k", "m", "p", "", true, null);
        Method method = GeminiLiveClient.class.getDeclaredMethod("buildToolDeclarations");
        method.setAccessible(true);
        JSONArray declarations = (JSONArray) method.invoke(client);
        String switchDesc = null;
        String openDesc = null;
        for (int i = 0; i < declarations.length(); i++) {
            JSONObject item = declarations.getJSONObject(i);
            if ("switch_mode".equals(item.getString("name"))) {
                switchDesc = item.getString("description");
            } else if ("open_screen".equals(item.getString("name"))) {
                openDesc = item.getString("description");
            }
        }
        assertNotNull(switchDesc);
        assertNotNull(openDesc);
        assertFalse("막연한 '모드 바꿔' 예시는 뺀다", switchDesc.contains("\"모드 바꿔\""));
        assertTrue(switchDesc.contains("직접"));
        assertTrue(switchDesc.contains("절대 부르지 않는다"));
        assertTrue(openDesc.contains("interpreter"));
        assertTrue(openDesc.contains("직접"));
        assertTrue(openDesc.contains("절대 부르지 않는다"));
    }

    // ---- 2. 저장된 성격 문구 마이그레이션 (1회) ----

    @Test
    public void savedPromptGetsKoreanLockOnceAndCustomTextIsKept() {
        Prefs.get(app).edit()
                .putString("system_prompt", "나만의 성격 문구")
                .putBoolean("prompt_trimmed_077", true)
                .remove("prompt_ko_lock_096")
                .apply();
        String first = Prefs.systemPrompt(app);
        assertTrue(first.startsWith("나만의 성격 문구"));
        assertTrue(first.contains("언어 규칙(최우선)"));
        assertEquals(1, countOccurrences(first, "언어 규칙(최우선)"));
        assertTrue(Prefs.promptKoLockApplied(app));

        String second = Prefs.systemPrompt(app);
        assertEquals("두 번 붙지 않는다", first, second);
    }

    @Test
    public void savedPromptAlreadyHavingKoreanOnlyIsNotDuplicated() {
        Prefs.get(app).edit()
                .putString("system_prompt", "내 문구. 항상 한국어로만 답해.")
                .putBoolean("prompt_trimmed_077", true)
                .remove("prompt_ko_lock_096")
                .apply();
        String prompt = Prefs.systemPrompt(app);
        assertEquals("내 문구. 항상 한국어로만 답해.", prompt);
        assertTrue(Prefs.promptKoLockApplied(app));
    }

    @Test
    public void emptySavedPromptReturnsDefaultWithLock() {
        Prefs.get(app).edit()
                .remove("system_prompt")
                .remove("prompt_trimmed_077")
                .remove("prompt_ko_lock_096")
                .apply();
        String prompt = Prefs.systemPrompt(app);
        assertEquals(app.getString(R.string.default_prompt), prompt);
        assertTrue(prompt.contains("언어 규칙(최우선)"));
        assertTrue(Prefs.promptKoLockApplied(app));
    }

    @Test
    public void setSystemPromptKeepsUserTextExact() {
        Prefs.setSystemPrompt(app, "내가 직접 쓴 문구");
        assertEquals("내가 직접 쓴 문구", Prefs.systemPrompt(app));
        assertTrue(Prefs.promptKoLockApplied(app));
    }

    private static int countOccurrences(String text, String needle) {
        int count = 0;
        int index = 0;
        while ((index = text.indexOf(needle, index)) >= 0) {
            count++;
            index += needle.length();
        }
        return count;
    }

    // ---- 3. 순수 가드 함수 ----

    @Test
    public void guardAllowsWhenTranscriptEmptyOrMissing() {
        assertFalse("자막 없음(아직 안 옴) — 막지 않는다", LiveSessionService.shouldRejectModeToolCall(null));
        assertFalse("빈 자막 — 막지 않는다", LiveSessionService.shouldRejectModeToolCall("   "));
    }

    @Test
    public void guardRejectsTranscriptWithoutModeIntent() {
        assertTrue("일상 대화", LiveSessionService.shouldRejectModeToolCall("오늘 날씨 어때?"));
        assertTrue("외국어 잡음처럼 잡힌 자막", LiveSessionService.shouldRejectModeToolCall("こんにちは 元気ですか"));
        assertTrue("영어 문장", LiveSessionService.shouldRejectModeToolCall("hello how are you"));
        assertTrue("잡담", LiveSessionService.shouldRejectModeToolCall("이거 뭐야 맛있어 보인다"));
    }

    @Test
    public void guardAllowsTranscriptWithModeIntent() {
        assertFalse("통역 모드로 바꿔줘", LiveSessionService.shouldRejectModeToolCall("통역 모드로 바꿔줘"));
        assertFalse("자유 대화로 돌아가", LiveSessionService.shouldRejectModeToolCall("자유 대화로 돌아가"));
        assertFalse("운전 모드 켜줘", LiveSessionService.shouldRejectModeToolCall("운전 모드 켜줘"));
        assertFalse("라이브 모드로 바꿔줘", LiveSessionService.shouldRejectModeToolCall("라이브 모드로 바꿔줘"));
        assertFalse("일반 모드", LiveSessionService.shouldRejectModeToolCall("일반 모드"));
        assertFalse("기본 모드로", LiveSessionService.shouldRejectModeToolCall("기본 모드로"));
        assertFalse("통역 꺼줘", LiveSessionService.shouldRejectModeToolCall("통역 꺼줘"));
        assertFalse("영어 명령", LiveSessionService.shouldRejectModeToolCall("interpreter mode please"));
    }

    // ---- 4. 서비스 통합: 거부·허용 ----

    @Test
    public void switchModeRejectedWhenRecentTranscriptHasNoRequest() {
        createService();
        service.liveListener.onInputTranscript("오늘 점심 뭐 먹지");

        service.liveListener.onToolCall("call-1", "switch_mode", "{\"mode\":\"interpreter\"}");
        idleMain();
        idleFor(500L);

        assertEquals(1, fake.toolResponses.size());
        assertEquals("switch_mode|call-1|rejected_no_user_request", fake.toolResponses.get(0));
        assertEquals("모드가 바뀌지 않는다", 0, Prefs.preset(app));
        assertTrue("모드 변경 알림도 없다", listener.modeChanges.isEmpty());
        assertTrue(listener.errors.isEmpty());
    }

    @Test
    public void openScreenInterpreterRejectedWhenRecentTranscriptHasNoRequest() {
        createService();
        service.liveListener.onInputTranscript("이거 좀 봐 봐 신기하다");

        service.liveListener.onToolCall("call-2", "open_screen", "{\"screen\":\"interpreter\"}");
        idleMain();
        idleFor(500L);

        assertEquals(1, fake.toolResponses.size());
        assertEquals("open_screen|call-2|rejected_no_user_request", fake.toolResponses.get(0));
        assertEquals(0, Prefs.preset(app));
        assertTrue(listener.modeChanges.isEmpty());
    }

    @Test
    public void switchModeAllowedWithExplicitUserCommand() {
        createService();
        service.liveListener.onInputTranscript("통역 모드로 바꿔줘");

        service.liveListener.onToolCall("call-3", "switch_mode", "{\"mode\":\"interpreter\"}");
        idleMain();
        idleFor(500L);

        assertEquals(1, fake.toolResponses.size());
        assertTrue(fake.toolResponses.get(0).startsWith("switch_mode|call-3|"));
        assertFalse(fake.toolResponses.get(0).contains("rejected"));
        assertEquals("명령대로 통역 모드로 바뀐다", 1, Prefs.preset(app));
        assertEquals(1, listener.modeChanges.size());
        assertEquals(Integer.valueOf(1), listener.modeChanges.get(0));
    }

    @Test
    public void switchModeAllowedWhenTranscriptHasNotArrivedYet() {
        createService();
        // 자막이 아직 오지 않은 상태(null) — 원래 하던 대로 허용한다.
        service.liveListener.onToolCall("call-4", "switch_mode", "{\"mode\":\"drive\"}");
        idleMain();
        idleFor(500L);

        assertEquals(1, fake.toolResponses.size());
        assertFalse(fake.toolResponses.get(0).contains("rejected"));
        assertEquals("자막이 없으면 막지 않는다", 2, Prefs.preset(app));
    }

    @Test
    public void openScreenInterpreterAllowedWithExplicitCommand() {
        createService();
        service.liveListener.onInputTranscript("통역 화면 열어줘");

        service.liveListener.onToolCall("call-5", "open_screen", "{\"screen\":\"interpreter\"}");
        idleMain();
        idleFor(500L);

        assertEquals(1, fake.toolResponses.size());
        assertFalse(fake.toolResponses.get(0).contains("rejected"));
        assertEquals(1, Prefs.preset(app));
    }

    @Test
    public void oldTranscriptExpiresFromGuard() {
        createService();
        service.liveListener.onInputTranscript("오늘 날씨 어때");
        assertEquals("오늘 날씨 어때", service.recentTranscriptForGuard());

        idleFor(LiveSessionService.RECENT_TRANSCRIPT_MS + 1000L);
        assertNull("20초 넘은 자막은 판단에 쓰지 않는다", service.recentTranscriptForGuard());
    }

    // ---- 5. 예전 클라이언트(이전 세대) 콜백 무시 + 재시작 상태 초기화 ----

    @Test
    public void staleClientGenerationCallbacksAreIgnored() {
        createService();
        GeminiLiveClient.Listener oldGate = service.newGatedListenerForTest();
        GeminiLiveClient.Listener newGate = service.newGatedListenerForTest();
        assertTrue(service.clientGenerationForTest() >= 2);

        // 예전 세대에서 늦게 도착한 도구 호출·상태·연결 끊김은 새 세션을 건드리지 않는다.
        oldGate.onLiveState("예전 세대 상태");
        oldGate.onToolCall("old-1", "open_screen", "{\"screen\":\"logs\"}");
        oldGate.onInputTranscript("예전 자막");
        oldGate.onDisconnected("예전 세대 끊김");
        idleMain();
        assertTrue("예전 세대 도구 호출은 무시", fake.toolResponses.isEmpty());
        assertNotEqualsStatus("예전 세대 상태");
        assertNull("예전 세대 자막은 기록되지 않는다", service.recentTranscriptForGuard());

        // 지금 세대 콜백은 정상 처리된다.
        newGate.onInputTranscript("통역 모드로 바꿔줘");
        newGate.onToolCall("new-1", "switch_mode", "{\"mode\":\"interpreter\"}");
        idleMain();
        idleFor(500L);
        assertEquals(1, fake.toolResponses.size());
        assertEquals(1, Prefs.preset(app));
    }

    private void assertNotEqualsStatus(String stale) {
        String current = LiveSessionService.lastStatus();
        assertFalse("예전 세대 상태가 상태 줄을 덮지 않는다", stale.equals(current));
    }

    @Test
    public void resetStateForRestartClearsSpeakingTailTurnEndAndTranscript() throws Exception {
        createService();
        setField(service, "modelSpeaking", Boolean.TRUE);
        setField(service, "echoTail", Boolean.TRUE);
        setField(service, "turnOpen", Boolean.TRUE);
        setField(service, "pendingEnd", Boolean.TRUE);
        setField(service, "routeForCounterpart", Boolean.TRUE);
        service.liveListener.onInputTranscript("아까 하던 말");
        assertNotNull(service.recentTranscriptForGuard());

        service.resetStateForRestart();

        assertEquals(Boolean.FALSE, field(service, "modelSpeaking"));
        assertEquals(Boolean.FALSE, field(service, "echoTail"));
        assertEquals(Boolean.FALSE, field(service, "turnOpen"));
        assertEquals(Boolean.FALSE, field(service, "pendingEnd"));
        assertEquals(Boolean.FALSE, field(service, "routeForCounterpart"));
        assertNull("최근 자막도 비운다", service.recentTranscriptForGuard());
    }
}
