package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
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
 * 0.9.15 — 말로 "대화 종료" / "대화 끝내줘" 했을 때 대화가 확실히 끝나게 보강한 것을 검증한다.
 *
 * <ul>
 *   <li>프롬프트({@code prompt_voice_commands})와 {@code end_session} 도구 설명에 "대화 종료"·
 *       "대화 종료해 줘"·"대화 끝" 예시와 "말로만 대답하지 말고 반드시 도구를 불러라" 안내가 있다</li>
 *   <li>{@link LiveSessionService#isClearVoiceEndCommand(String)} 순수 함수가 명확한 종료 명령만 참으로,
 *       질문·부정·설명 문장은 거짓으로 판단한다</li>
 *   <li>Gemini 가 {@code end_session} 도구를 부르지 않아도, 입력 자막이 분명한 종료 명령이면
 *       {@code finishByVoice()} 가 동작하고 4.5초 안전 종료·마지막 인사({@code onTurnComplete})로 닫힌다</li>
 *   <li>{@code pendingEnd} 중이거나 대화 중이 아니면 중복 실행하지 않는다</li>
 * </ul>
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class VoiceEndCommandTest {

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
        final List<String> statuses = new ArrayList<>();
        final List<Boolean> runningStates = new ArrayList<>();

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
    }

    @After
    public void tearDown() {
        LiveSessionService.removeListener(listener);
        if (controller != null) {
            try {
                controller.destroy();
            } catch (Exception ignored) {
            }
            controller = null;
        }
        setStatic("running", Boolean.FALSE);
        LiveSessionService.testClient = null;
        LiveSessionService.testGlassesStreamActive = null;
        LiveSessionService.exitKillsProcess = true;
        AppExit.finishAll();
    }

    private void createService() {
        controller = Robolectric.buildService(LiveSessionService.class);
        service = controller.create().get();
        fake = new FakeGeminiClient();
        LiveSessionService.testClient = fake;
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

    // ---- 1. 프롬프트·도구 설명 ----

    @Test
    public void promptMentionsEndPhrasesAndRequiresToolCall() {
        String prompt = app.getString(R.string.prompt_voice_commands);
        assertTrue("end_session 예시에 '대화 종료'", prompt.contains("\"대화 종료\""));
        assertTrue("end_session 예시에 '대화 종료해 줘'", prompt.contains("\"대화 종료해 줘\""));
        assertTrue("end_session 예시에 '대화 끝'", prompt.contains("\"대화 끝\""));
        assertTrue("기존 예시 유지('이제 그만')", prompt.contains("\"이제 그만\""));
        assertTrue("말로만 대답하지 말고 반드시 end_session 도구를 부르라는 안내",
                prompt.contains("말로만 대답하지 말고 반드시 end_session 도구를"));
    }

    @Test
    public void endSessionToolDescriptionMentionsEndPhrasesAndRequiresToolCall() throws Exception {
        GeminiLiveClient client = new GeminiLiveClient("k", "m", "p", "", true, null);
        Method method = GeminiLiveClient.class.getDeclaredMethod("buildToolDeclarations");
        method.setAccessible(true);
        JSONArray declarations = (JSONArray) method.invoke(client);
        String endDesc = null;
        for (int i = 0; i < declarations.length(); i++) {
            JSONObject item = declarations.getJSONObject(i);
            if ("end_session".equals(item.getString("name"))) {
                endDesc = item.getString("description");
            }
        }
        assertNotNull("end_session 도구 선언이 있다", endDesc);
        assertTrue(endDesc, endDesc.contains("대화 종료"));
        assertTrue(endDesc, endDesc.contains("대화 종료해 줘"));
        assertTrue(endDesc, endDesc.contains("대화 끝"));
        assertTrue(endDesc, endDesc.contains("이제 그만"));
        assertTrue("말로만 대답하지 말고 반드시 도구를 부르라는 안내",
                endDesc.contains("말로만 대답하지 말고 반드시 이 도구를"));
    }

    @Test
    public void voiceEndTimeoutIsShorterThanBefore() {
        assertTrue("4~5초 사이", LiveSessionService.VOICE_END_TIMEOUT_MS >= 4_000L);
        assertTrue("4~5초 사이", LiveSessionService.VOICE_END_TIMEOUT_MS <= 5_000L);
    }

    // ---- 2. 순수 판단 함수: 긍정 ----

    @Test
    public void clearEndCommandsAreDetected() {
        String[] positives = {
                "대화 종료", "대화 종료해 줘", "대화 종료해줘", "대화 끝내줘", "대화 끝내",
                "대화 끝", "대화 끝낼래", "이제 그만", "대화 그만", "대화 그만해",
                "대화종료", "종료해줘", "끊어줘", "그만할래",
                "대화 종료.", "대화 종료!", " 대화  종료 ", "대화 종료해요"
        };
        for (String text : positives) {
            assertTrue("종료 명령이어야 한다: " + text,
                    LiveSessionService.isClearVoiceEndCommand(text));
        }
    }

    @Test
    public void lastSentenceOrCleanSuffixIsEnough() {
        assertTrue("문장부호로 나뉜 앞선 질문은 무시",
                LiveSessionService.isClearVoiceEndCommand("오늘 날씨 어때? 대화 종료"));
        assertTrue("앞선 잡담 뒤 마지막 문장",
                LiveSessionService.isClearVoiceEndCommand("오늘 얘기 즐거웠어. 이제 그만"));
        assertTrue("공손한 앞말이 붙어도 깔끔한 끝",
                LiveSessionService.isClearVoiceEndCommand("네, 대화 종료"));
        assertTrue("줄바꿈 뒤 마지막 문장",
                LiveSessionService.isClearVoiceEndCommand("그만 하자던데\n대화 끝내줘"));
        assertTrue("조각나 합쳐진 자막",
                LiveSessionService.isClearVoiceEndCommand("대화 종료"));
    }

    // ---- 3. 순수 판단 함수: 부정·의문 ----

    @Test
    public void questionsNegativesAndExplanationsNeverEnd() {
        String[] negatives = {
                "대화 종료가 안 되는데",
                "대화 종료 어떻게 해?",
                "대화 종료 어떻게 해",
                "종료하면 뭐가 돼?",
                "종료하면 뭐가 돼",
                "종료 버튼이 뭐야",
                "오늘 날씨 어때",
                "대화 종료 안 해",
                "안 대화 종료",
                "왜 대화 종료해",
                "뭐 대화 종료",
                "무슨 대화 종료",
                "대화 종료하지마",
                "대화 종료가 안 돼",
                "종료 버튼이 어디 있어?",
                "대화 끝났어",
                "그만",
                "그만해",
                "종료"
        };
        for (String text : negatives) {
            assertFalse("종료하면 안 된다: " + text,
                    LiveSessionService.isClearVoiceEndCommand(text));
        }
        assertFalse("null", LiveSessionService.isClearVoiceEndCommand(null));
        assertFalse("빈 문자열", LiveSessionService.isClearVoiceEndCommand(""));
        assertFalse("공백", LiveSessionService.isClearVoiceEndCommand("   "));
    }

    // ---- 4. 서비스: 자막만으로 확정 종료 ----

    @Test
    public void clearCommandStartsPendingEndAndStopsAfterTimeout() throws Exception {
        createService();
        setStatic("running", Boolean.TRUE);

        service.liveListener.onInputTranscript("대화 종료");
        idleMain();

        assertEquals("pendingEnd 가 켜진다", Boolean.TRUE, field(service, "pendingEnd"));
        assertTrue("아직 대화 중(running)", LiveSessionService.isRunning());
        assertTrue("마무리 상태 안내: " + listener.statuses,
                listener.statuses.contains(app.getString(R.string.voice_end_status)));
        assertEquals("마무리 안내는 running=true 로",
                Boolean.TRUE, listener.runningStates.get(listener.runningStates.size() - 1));

        idleFor(LiveSessionService.VOICE_END_TIMEOUT_MS - 500L);
        assertTrue("타임아웃 전에는 아직 대화 중", LiveSessionService.isRunning());
        idleFor(600L);
        assertFalse("4.5초 안에 안전 종료", LiveSessionService.isRunning());
        assertEquals(Boolean.FALSE, field(service, "pendingEnd"));
    }

    @Test
    public void fragmentedTranscriptPiecesTriggerEnd() throws Exception {
        createService();
        setStatic("running", Boolean.TRUE);

        service.liveListener.onInputTranscript("대화");
        idleMain();
        assertEquals("조각만으로는 아직 종료하지 않는다", Boolean.FALSE, field(service, "pendingEnd"));

        service.liveListener.onInputTranscript("종료");
        idleMain();
        assertEquals("'대화' + '종료' 가 합쳐져 종료", Boolean.TRUE, field(service, "pendingEnd"));
    }

    @Test
    public void questionTranscriptsDoNotEndThenClearCommandDoes() throws Exception {
        createService();
        setStatic("running", Boolean.TRUE);

        service.liveListener.onInputTranscript("대화 종료가 안 되는데");
        idleMain();
        assertEquals(Boolean.FALSE, field(service, "pendingEnd"));

        service.liveListener.onInputTranscript("대화 종료 어떻게 해?");
        idleMain();
        assertEquals(Boolean.FALSE, field(service, "pendingEnd"));

        service.liveListener.onInputTranscript("종료하면 뭐가 돼?");
        idleMain();
        assertEquals(Boolean.FALSE, field(service, "pendingEnd"));

        service.liveListener.onInputTranscript("대화 종료");
        idleMain();
        assertEquals("마지막 문장이 분명한 명령이면 종료", Boolean.TRUE, field(service, "pendingEnd"));
    }

    @Test
    public void turnCompleteStopsSessionImmediatelyWhenEndPending() throws Exception {
        createService();
        setStatic("running", Boolean.TRUE);

        service.liveListener.onInputTranscript("이제 그만");
        idleMain();
        assertEquals(Boolean.TRUE, field(service, "pendingEnd"));

        service.liveListener.onTurnComplete();
        idleMain();

        assertFalse("마지막 인사가 끝나면 바로 세션 종료", LiveSessionService.isRunning());
        assertEquals(Boolean.FALSE, field(service, "pendingEnd"));
    }

    @Test
    public void duplicateEndRequestsDoNotExtendTimeout() throws Exception {
        createService();
        setStatic("running", Boolean.TRUE);

        service.liveListener.onInputTranscript("대화 종료");
        idleMain();
        assertEquals(Boolean.TRUE, field(service, "pendingEnd"));

        idleFor(2_000L);
        // 같은 말이 또 들어오고, Gemini 가 end_session 도구도 부른다.
        service.liveListener.onInputTranscript("대화 종료");
        service.liveListener.onToolCall("end-1", "end_session", "{}");
        idleMain();
        idleFor(400L);
        assertTrue("도구 응답은 간다", fake.toolResponses.contains("end_session|end-1|ok"));

        // 원래 타이머(첫 발화 + 4.5초)가 지나면 끝나야 한다. 재설정했다면 아직 running 일 시점.
        idleFor(LiveSessionService.VOICE_END_TIMEOUT_MS - 2_400L + 100L);
        assertFalse("중복 요청이 타임아웃을 늘리지 않는다", LiveSessionService.isRunning());
    }

    @Test
    public void endSessionToolCallAloneStillWorks() throws Exception {
        createService();
        setStatic("running", Boolean.TRUE);

        service.liveListener.onToolCall("end-2", "end_session", "{}");
        idleMain();
        idleFor(350L);

        assertEquals(Boolean.TRUE, field(service, "pendingEnd"));
        assertTrue(fake.toolResponses.contains("end_session|end-2|ok"));
        idleFor(LiveSessionService.VOICE_END_TIMEOUT_MS + 100L);
        assertFalse("도구 호출 뒤에도 안전 종료", LiveSessionService.isRunning());
    }

    @Test
    public void transcriptWhenNotRunningDoesNothing() throws Exception {
        createService();
        // running=false 상태(대화 중이 아님).
        service.liveListener.onInputTranscript("대화 종료");
        idleMain();
        assertEquals(Boolean.FALSE, field(service, "pendingEnd"));
    }
}
