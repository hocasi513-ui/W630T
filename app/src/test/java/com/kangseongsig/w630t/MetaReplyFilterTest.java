package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.os.Looper;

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

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

/**
 * 1.0.10 — 🔇 번역 모드(이어폰 동시통역·동영상 소리 번역)에서 모델이 "아무 말도 하지 않습니다" 같은
 * 메타/침묵 문구를 말하거나 자막으로 출력하던 문제의 이중 차단 시험.
 *
 * <ul>
 *   <li>프롬프트(strings.xml·InterpLanguage)에 모델이 그대로 읽을 지시 표현이 없고, 금지·무음 규칙이 들어갔는가</li>
 *   <li>{@link MetaReplyFilter}: 메타 문구만 정확히 거르고 정상 번역은 남기는가</li>
 *   <li>{@link MetaReplyGuard}: 조각으로 오는 자막·오디오를 보류→확정/차단하는가</li>
 *   <li>서비스: 번역 모드에서 자막이 화면·노트에 안 나오고, 대면 통역·일반 대화는 그대로인가</li>
 * </ul>
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class MetaReplyFilterTest {

    private Application app;
    private ServiceController<LiveSessionService> controller;
    private RecordingListener listener;

    private static final class RecordingListener implements LiveSessionService.Listener {
        final List<String> outputs = new ArrayList<>();
        final List<String> continuations = new ArrayList<>();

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
            outputs.add(text);
        }

        @Override
        public void onOutputTextContinuation(String text) {
            continuations.add(text);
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
        LiveSessionService.exitKillsProcess = true;
        AppExit.finishAll();
    }

    private LiveSessionService createService() {
        controller = Robolectric.buildService(LiveSessionService.class);
        return controller.create().get();
    }

    private static void idleMain() {
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }

    private static Object field(Object target, String name) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(target);
    }

    private static byte[] chunk(int bytes) {
        byte[] pcm = new byte[bytes];
        pcm[0] = 7;
        return pcm;
    }

    // ---- 1. 메타 문구 판별 ----

    @Test
    public void metaSilenceRepliesAreDetected() {
        String[] meta = {
                "아무 말도 하지 않습니다.",
                "아무 말도 하지 않습니다",
                "아무 말도 하지 않겠습니다.",
                "조용히 넘어갑니다.",
                "조용히 넘기겠습니다.",
                "번역할 내용이 없습니다.",
                "번역할 것이 없어요.",
                "번역하지 않겠습니다.",
                "번역하지 않고 넘어갑니다.",
                "말하지 않겠습니다.",
                "말을 하지 않습니다.",
                "할 말이 없습니다.",
                "넘어갑니다.",
                "침묵",
                "침묵하겠습니다.",
                "무음",
                "Nothing to translate.",
                "Silence.",
                "\"아무 말도 하지 않습니다.\""
        };
        for (String text : meta) {
            assertTrue("메타 문구로 잡아야 한다: " + text, MetaReplyFilter.isMetaSilenceText(text));
        }
    }

    @Test
    public void normalTranslationsAreNotMistakenForMeta() {
        String[] normal = {
                "아, 기분 좋아.",
                "고마워요, 아주머니.",
                "기분이 정말 좋아요.",
                "오늘 날씨가 좋네요.",
                "그는 아무 말도 하지 않았습니다.",   // 과거형 서술 번역은 정상 번역으로 남긴다
                "그는 말을 하지 않았어요.",
                "침묵을 깼습니다.",
                "조용한 밤이었습니다.",
                "번역이 정말 자연스러워요.",
                "말이 안 통해요.",
                "넘어지지 마세요.",
                "Thank you, auntie.",
                ""
        };
        for (String text : normal) {
            assertFalse("정상 번역은 거르면 안 된다: " + text, MetaReplyFilter.isMetaSilenceText(text));
        }
    }

    @Test
    public void partialChunksOfMetaPhrasesAreRecognizedAsPossiblePrefixes() {
        assertTrue(MetaReplyFilter.isPossibleMetaPrefix("아무 "));
        assertTrue(MetaReplyFilter.isPossibleMetaPrefix("아무 말도 하지"));
        assertTrue(MetaReplyFilter.isPossibleMetaPrefix("조용히"));
        assertTrue(MetaReplyFilter.isPossibleMetaPrefix("번역할 내용이"));
        assertTrue(MetaReplyFilter.isPossibleMetaPrefix("침묵"));
        assertTrue(MetaReplyFilter.isPossibleMetaPrefix("Nothing to "));
        assertFalse(MetaReplyFilter.isPossibleMetaPrefix("아, 기분"));
        assertFalse(MetaReplyFilter.isPossibleMetaPrefix("고마워요"));
        assertFalse(MetaReplyFilter.isPossibleMetaPrefix("기분이 좋아"));
        assertFalse(MetaReplyFilter.isPossibleMetaPrefix(""));
    }

    // ---- 2. MetaReplyGuard 상태 기계 ----

    @Test
    public void guardSuppressesChunkedMetaTranscriptAndHeldAudio() {
        MetaReplyGuard guard = new MetaReplyGuard();
        MetaReplyGuard.TextStep first = guard.onTranscript("아무 말도 ");
        assertEquals("앞 조각은 보류", MetaReplyGuard.TEXT_HOLD, first.action);
        assertNull(first.text);

        MetaReplyGuard.AudioStep held = guard.onAudio(1920);
        assertEquals("판단 전 오디오는 보류", MetaReplyGuard.AUDIO_HOLD, held.action);

        MetaReplyGuard.TextStep second = guard.onTranscript("하지 않습니다.");
        assertEquals("전체가 메타 문구면 차단", MetaReplyGuard.TEXT_SUPPRESS, second.action);
        assertTrue(guard.isSuppressed());

        MetaReplyGuard.AudioStep dropped = guard.onAudio(1920);
        assertEquals("차단된 차례의 오디오는 버린다", MetaReplyGuard.AUDIO_DROP, dropped.action);
        assertEquals("이어지는 자막도 계속 버린다",
                MetaReplyGuard.TEXT_SUPPRESS, guard.onTranscript("더").action);
    }

    @Test
    public void guardEmitsNormalTranslationImmediately() {
        MetaReplyGuard guard = new MetaReplyGuard();
        MetaReplyGuard.TextStep step = guard.onTranscript("아, 기분 좋아.");
        assertEquals("정상 번역은 바로 내보낸다", MetaReplyGuard.TEXT_EMIT, step.action);
        assertEquals("아, 기분 좋아.", step.text);
        assertEquals("정상 확정 뒤 오디오는 바로 재생", MetaReplyGuard.AUDIO_PLAY, guard.onAudio(1920).action);
        MetaReplyGuard.TextStep next = guard.onTranscript(" 정말 좋아.");
        assertEquals(MetaReplyGuard.TEXT_EMIT, next.action);
        assertEquals(" 정말 좋아.", next.text);

        // "아무래도"처럼 메타 접두와 겹치기만 하는 정상 번역은 다음 조각에서 확정된다.
        MetaReplyGuard guard2 = new MetaReplyGuard();
        assertEquals(MetaReplyGuard.TEXT_HOLD, guard2.onTranscript("아무").action);
        MetaReplyGuard.TextStep resolved = guard2.onTranscript("래도 좋아요.");
        assertEquals(MetaReplyGuard.TEXT_EMIT, resolved.action);
        assertEquals("보류했던 앞 조각까지 한 번에 내보낸다", "아무래도 좋아요.", resolved.text);
        assertEquals(MetaReplyGuard.AUDIO_PLAY, guard2.onAudio(1920).action);
    }

    @Test
    public void guardFallsBackToNormalWhenAudioKeepsComingWithoutTranscript() {
        MetaReplyGuard guard = new MetaReplyGuard();
        // 자막이 한 조각도 없을 때는 300ms(14,400바이트)까지 보류 → 넘으면 정상으로 본다.
        assertEquals(MetaReplyGuard.AUDIO_HOLD, guard.onAudio(4800).action);
        assertEquals(MetaReplyGuard.AUDIO_HOLD, guard.onAudio(4800).action);
        assertEquals("정확히 300ms 까지는 보류", MetaReplyGuard.AUDIO_HOLD, guard.onAudio(4800).action);
        MetaReplyGuard.AudioStep play = guard.onAudio(4800);
        assertEquals("보류 한도를 넘으면 정상 오디오로 흘려보낸다", MetaReplyGuard.AUDIO_PLAY, play.action);
        assertNull(play.textToEmit);
    }

    @Test
    public void guardFallsBackToNormalWhenMetaPrefixNeverResolves() {
        MetaReplyGuard guard = new MetaReplyGuard();
        assertEquals(MetaReplyGuard.TEXT_HOLD, guard.onTranscript("번역").action);
        // 접두가 걸린 동안에는 3초(144,000바이트)까지 오디오를 붙잡는다.
        MetaReplyGuard.AudioStep step = null;
        for (int i = 0; i < 30; i++) {
            step = guard.onAudio(4800);
            assertEquals("아직 보류", MetaReplyGuard.AUDIO_HOLD, step.action);
        }
        MetaReplyGuard.AudioStep play = guard.onAudio(4800);
        assertEquals("3초를 넘기면 정상 번역으로 본다", MetaReplyGuard.AUDIO_PLAY, play.action);
        assertEquals("보류했던 자막도 함께 확정한다", "번역", play.textToEmit);
        assertEquals(MetaReplyGuard.TEXT_EMIT, guard.onTranscript("이 좋아요.").action);
    }

    @Test
    public void guardFinishTurnFlushesHeldTextAndResetClearsState() {
        MetaReplyGuard guard = new MetaReplyGuard();
        assertEquals(MetaReplyGuard.TEXT_HOLD, guard.onTranscript("조용히").action);
        assertEquals("조용히", guard.finishTurn());
        guard.reset();
        assertFalse(guard.isSuppressed());
        assertTrue(guard.isPending());

        MetaReplyGuard guard2 = new MetaReplyGuard();
        guard2.onTranscript("아무 말도 하지 않습니다.");
        assertTrue(guard2.isSuppressed());
        assertNull(guard2.finishTurn());
        guard2.reset();
        assertFalse(guard2.isSuppressed());
        assertEquals("새 차례의 정상 번역은 다시 나간다",
                MetaReplyGuard.TEXT_EMIT, guard2.onTranscript("기분 좋아.").action);
    }

    // ---- 3. 프롬프트 ----

    @Test
    public void simultaneousAndPlaybackPromptsForbidMetaSpeechAndNoise() {
        Prefs.setInterpLanguage(app, InterpLanguage.AUTO);
        String simul = LiveSessionService.simultaneousPrompt(app);
        String playback = LiveSessionService.playbackPrompt(app);
        for (String prompt : new String[]{simul, playback}) {
            assertFalse("1.0.10 — 모델이 그대로 읽을 지시 표현 제거", prompt.contains("아무 말도 하지 않"));
            assertFalse("1.0.10 — 모델이 그대로 읽을 지시 표현 제거", prompt.contains("조용히 넘긴다"));
            assertFalse("1.0.10 — 모델이 그대로 읽을 지시 표현 제거", prompt.contains("그냥 넘어간다"));
            assertTrue("메타·설명 문장 금지", prompt.contains("메타·설명 문장을 절대 소리 내어 말하거나 자막으로 출력하지 않는다"));
            assertTrue("금지 예시", prompt.contains("번역할 내용이 없습니다") && prompt.contains("침묵")
                    && prompt.contains("조용히 넘어갑니다"));
            assertTrue("할 말이 없으면 완전 무음", prompt.contains("소리도 글자도 전혀 내보내지 않는다"));
            assertTrue("한 음절 추임새 무시", prompt.contains("un") && prompt.contains("uh")
                    && prompt.contains("ah") && prompt.contains("eh") && prompt.contains("감탄사"));
            assertTrue("분명한 외국어 대사는 짧아도 번역", prompt.contains("Thank you, auntie.")
                    && prompt.contains("気持ちいい") && prompt.contains("분명한 외국어 대사"));
        }
        assertTrue("동시통역: 이미 한국어인 말은 무음", simul.contains("이미 한국어인 말") && simul.contains("완전히 아무것도 출력하지 않는다(무음)"));
        assertTrue("재생: 이미 한국어로 말하면 무음", playback.contains("이미 한국어로 말하고 있으면 아무것도 출력하지 않는다"));
        assertTrue("재생: 배경음악·효과음 무시", playback.contains("배경음악·효과음·박자는 통역하지 말고 무시한다"));
    }

    @Test
    public void simultaneousLanguageRulesDoNotTellModelToSayMetaPhrase() {
        String auto = InterpLanguage.simultaneousRule(InterpLanguage.AUTO);
        String ja = InterpLanguage.simultaneousRule("ja");
        for (String rule : new String[]{auto, ja}) {
            assertFalse(rule.contains("아무 말도 하지 않"));
            assertFalse(rule.contains("조용히 넘긴다"));
            assertTrue(rule.contains("번역하지 않고 아무것도 출력하지 않는다"));
        }
        String faceToFace = LiveSessionService.interpreterPrompt(app);
        assertFalse("대면 통역은 기존 그대로(동시통역 전용 문구 없음)", faceToFace.contains("완전 무음"));
    }

    // ---- 4. 서비스 연결: 번역 모드에서만 차단 ----

    @Test
    public void simultaneousServiceSuppressesMetaReplyFromLogAndKeepsNormalTranslation() throws Exception {
        LiveSessionService service = createService();
        setField(service, "interpreterMode", true);
        setField(service, "simultaneousMode", true);

        service.liveListener.onOutputTranscript("아무 말도 ");
        service.liveListener.onOutputTranscript("하지 않습니다.");
        service.liveListener.onModelAudio(chunk(1920));
        idleMain();

        assertEquals("메타 문구는 화면에 나가지 않는다", 0, listener.outputs.size());
        assertEquals(0, listener.continuations.size());
        TranscriptLines lines = (TranscriptLines) field(service, "sessionText");
        assertEquals("노트에도 남지 않는다", "", lines.text());
        List<?> held = (List<?>) field(service, "metaHeldAudio");
        assertEquals("보류했던 오디오도 버린다", 0, held.size());
        service.liveListener.onTurnComplete();

        service.liveListener.onOutputTranscript("고마워요, 아주머니.");
        idleMain();
        assertEquals(1, listener.outputs.size());
        assertEquals("고마워요, 아주머니.", listener.outputs.get(0));
        service.liveListener.onTurnComplete();
        assertEquals("정상 번역은 노트에 남는다", "AI: 고마워요, 아주머니.\n",
                ((TranscriptLines) field(service, "sessionText")).text());
    }

    @Test
    public void playbackServiceHoldsAudioUntilNormalTranslationResolves() throws Exception {
        LiveSessionService service = createService();
        setField(service, "interpreterMode", true);
        setField(service, "simultaneousMode", true);
        setField(service, "playbackMode", true);

        // "아무래도 좋아요"처럼 메타 접두와 겹치는 첫 조각은 잠시 보류했다가 정상으로 확정해 내보낸다.
        service.liveListener.onOutputTranscript("아무");
        service.liveListener.onModelAudio(chunk(1920));
        idleMain();
        assertEquals("아직 화면에 내보내지 않는다", 0, listener.outputs.size());
        List<?> held = (List<?>) field(service, "metaHeldAudio");
        assertEquals("오디오는 잠시 보류", 1, held.size());

        service.liveListener.onOutputTranscript("래도 좋아요.");
        idleMain();
        assertEquals("정상 번역으로 확정되면 보류했던 앞 조각까지 내보낸다", 1, listener.outputs.size());
        assertEquals("아무래도 좋아요.", listener.outputs.get(0));
        held = (List<?>) field(service, "metaHeldAudio");
        assertEquals("보류했던 오디오는 재생 쪽으로 넘긴다", 0, held.size());
        service.liveListener.onTurnComplete();
    }

    @Test
    public void faceToFaceInterpreterAndNormalChatAreNotFiltered() throws Exception {
        LiveSessionService service = createService();
        setField(service, "interpreterMode", true);
        setField(service, "simultaneousMode", false);
        service.liveListener.onOutputTranscript("아무 말도 하지 않습니다.");
        idleMain();
        assertEquals("대면 통역은 기존 동작 그대로", 1, listener.outputs.size());
        assertEquals("아무 말도 하지 않습니다.", listener.outputs.get(0));

        LiveSessionService service2 = createService();
        setField(service2, "simultaneousMode", false);
        setField(service2, "interpreterMode", false);
        setField(service2, "playbackMode", false);
        service2.liveListener.onOutputTranscript("아무 말도 하지 않습니다.");
        idleMain();
        assertEquals("일반 대화도 거르지 않는다", 2, listener.outputs.size());
    }
}
