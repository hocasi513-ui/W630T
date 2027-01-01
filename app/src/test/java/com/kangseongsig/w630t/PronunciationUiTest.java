package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.os.Looper;
import android.view.View;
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
import org.robolectric.annotation.Config;

/**
 * 1.0.11 — 통역 화면(InterpreterActivity)에 외국어 번역문 아래 "발음: ..." 줄이 뜨고
 * 한국어 번역문으로 바뀌면 숨겨지는지, 메인 화면에도 같은 발음 줄 자리가 있는지 검증한다.
 * (REST 조회는 캐시에 미리 넣어 두어 네트워크 없이 확인한다)
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class PronunciationUiTest {

    private static final String QUESTION = "Where is the restroom?";
    private static final String PRON = "웨어 이즈 더 레스트룸?";

    private Application app;
    private ActivityController<InterpreterActivity> controller;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        PronunciationHint.clearCacheForTest();
        Prefs.setPreset(app, 1);
        Prefs.setInterpLanguage(app, InterpLanguage.AUTO);
        Prefs.setWakeWord(app, false);
        Prefs.setPhoneCamera(app, false);
        Prefs.setSeenGuide(app, true);
        // 캐시에 없는 문장은 REST 로 나가지 않도록 키를 비워 둔다.
        Prefs.setApiKey(app, "");
    }

    @After
    public void tearDown() {
        PronunciationHint.clearCacheForTest();
        if (controller != null) {
            try {
                controller.pause().stop().destroy();
            } catch (Exception ignored) {
            }
            controller = null;
        }
    }

    private void idleMain() {
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    private InterpreterActivity buildInterp() {
        controller = Robolectric.buildActivity(InterpreterActivity.class).setup();
        return controller.get();
    }

    @Test
    public void interpreterScreenShowsPronunciationUnderForeignTranslation() {
        InterpreterActivity activity = buildInterp();
        TextView pron = activity.findViewById(R.id.pronunciationText);
        assertNotNull("통역 화면에 발음 줄 뷰가 있다", pron);
        assertEquals("처음에는 숨겨져 있다", View.GONE, pron.getVisibility());

        // 기억해 둔 발음이 있으면 외국어 번역문이 뜰 때 바로 아래 줄에 보여 준다.
        PronunciationHint.remember(QUESTION, PRON);
        activity.onInterpreterUpdate("화장실이 어디예요?", QUESTION, false, true);
        idleMain();

        TextView big = activity.findViewById(R.id.bigText);
        assertEquals("큰 자막은 외국어 번역문", QUESTION, big.getText().toString());
        assertEquals(View.VISIBLE, pron.getVisibility());
        assertEquals("발음: 웨어 이즈 더 레스트룸?", pron.getText().toString());

        // 한국어 번역문이 오면 발음 줄을 숨긴다.
        PronunciationHint.remember("화장실이 어디예요?", "그냥 한국어");
        activity.onInterpreterUpdate(QUESTION, "화장실이 어디예요?", true, true);
        idleMain();
        assertEquals("한국어 문장에는 발음 줄이 없다", View.GONE, pron.getVisibility());
    }

    @Test
    public void interpreterScreenHidesPronunciationWhenListeningAgain() {
        InterpreterActivity activity = buildInterp();
        TextView pron = activity.findViewById(R.id.pronunciationText);

        PronunciationHint.remember(QUESTION, PRON);
        activity.onInterpreterUpdate("화장실이 어디예요?", QUESTION, false, true);
        idleMain();
        assertEquals(View.VISIBLE, pron.getVisibility());

        // 새 차례: 아직 번역문이 없고 말만 들어오는 중 → 발음 줄을 지운다.
        activity.onInterpreterUpdate("어디예요?", "", false, false);
        idleMain();
        assertEquals(View.GONE, pron.getVisibility());
    }

    @Test
    public void mainScreenHasPronunciationHintAreaHiddenByDefault() {
        Prefs.setPreset(app, 0);
        ActivityController<MainActivity> main =
                Robolectric.buildActivity(MainActivity.class).setup();
        try {
            TextView pron = main.get().findViewById(R.id.pronunciationText);
            assertNotNull("메인 화면 대화 카드에 발음 줄 뷰가 있다", pron);
            assertEquals("처음에는 숨겨져 있다", View.GONE, pron.getVisibility());
            assertEquals("글자 없음", "", pron.getText().toString());
        } finally {
            main.pause().stop().destroy();
        }
    }

    @Test
    public void pronunciationNeverGoesToSpeech() throws Exception {
        // 발음 표기는 화면 글자 전용 — InterpreterActivity 의 [다시 듣기] 는 번역문만 읽는다.
        String src = new String(java.nio.file.Files.readAllBytes(
                java.nio.file.Paths.get("src/main/java/com/kangseongsig/w630t/InterpreterActivity.java")),
                java.nio.charset.StandardCharsets.UTF_8);
        assertTrue("발음 줄은 PronunciationHints 로만 보여 준다", src.contains("pronunciationHints.onTranslated"));
        int replay = src.indexOf("private void replay()");
        assertTrue(replay > 0);
        String replayBody = src.substring(replay, src.indexOf("private void startSession()", replay));
        assertTrue("다시 듣기는 번역문만 읽는다", replayBody.contains("localTts.speak(text, lastTranslatedKorean)"));
        assertTrue("발음을 읽어 주는 호출이 없다", !replayBody.contains("pronunciation"));
    }
}
