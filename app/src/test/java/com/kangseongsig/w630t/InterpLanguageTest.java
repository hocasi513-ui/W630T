package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.widget.Spinner;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

/**
 * 0.7.6 — 통역 상대방 언어 선택 + 외국어는 무조건 한국어로 통역 규칙 검증.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class InterpLanguageTest {

    private Context app;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        Prefs.setPreset(app, 1);
        Prefs.setInterpLanguage(app, InterpLanguage.AUTO);
        Prefs.setWakeWord(app, false);
        Prefs.setPhoneCamera(app, false);
        Prefs.setApiKey(app, "test-key");
        AppState.setVisible(false);
        LiveSessionService.exitKillsProcess = false;
        AppExit.finishAll();
    }

    // ---- 1. 저장 값 ----

    @Test
    public void defaultInterpLanguageIsAuto() {
        assertEquals(InterpLanguage.AUTO, Prefs.interpLanguage(app));
    }

    @Test
    public void interpLanguageIsSavedAndNormalized() {
        Prefs.setInterpLanguage(app, "ja");
        assertEquals("ja", Prefs.interpLanguage(app));
        Prefs.setInterpLanguage(app, "ES");
        assertEquals("es", Prefs.interpLanguage(app));
        Prefs.setInterpLanguage(app, "알수없음");
        assertEquals("알 수 없는 값은 자동 감지로", InterpLanguage.AUTO, Prefs.interpLanguage(app));
        Prefs.setInterpLanguage(app, null);
        assertEquals(InterpLanguage.AUTO, Prefs.interpLanguage(app));
    }

    @Test
    public void languageChoicesMatchRequestedLabelsAndOrder() {
        String[] labels = app.getResources().getStringArray(R.array.interp_languages);
        assertEquals(6, labels.length);
        assertEquals("자동 감지 (기본)", labels[0]);
        assertEquals("영어", labels[1]);
        assertEquals("일본어", labels[2]);
        assertEquals("중국어", labels[3]);
        assertEquals("스페인어", labels[4]);
        assertEquals("베트남어", labels[5]);
        assertEquals(InterpLanguage.CODES.length, labels.length);
        assertEquals("ja", InterpLanguage.codeAt(2));
        assertEquals(2, InterpLanguage.indexOf("ja"));
        assertEquals("일본어", InterpLanguage.koreanName("ja"));
        assertEquals("베트남어", InterpLanguage.koreanName("vi"));
        assertEquals("", InterpLanguage.koreanName("auto"));
    }

    // ---- 2. 통역 프롬프트 ----

    @Test
    public void baseInterpreterPromptForbidsEnglishTranslationOfForeignLanguages() {
        String prompt = app.getString(R.string.preset_prompt_interpreter);
        assertTrue("외국어는 무조건 한국어로만: " + prompt,
                prompt.contains("한국어가 아닌 모든 외국어"));
        assertTrue(prompt.contains("무조건 한국어로만 통역"));
        assertTrue(prompt.contains("외국어를 영어로 번역하지 않는다"));
        assertTrue("일본어 예시가 들어간다", prompt.contains("일본어가 들리면 반드시 한국어로 통역"));
        assertTrue("한국어가 들리면 상대의 언어로", prompt.contains("한국어가 들리면 상대의 언어"));
        assertTrue(prompt.contains("처음 시작할 때만 기본 영어"));
    }

    @Test
    public void autoRuleKeepsKoreanOnlyForAllForeignLanguages() {
        String rule = InterpLanguage.promptRule(InterpLanguage.AUTO);
        assertTrue(rule.contains("한국어가 아닌 모든 외국어"));
        assertTrue(rule.contains("무조건 한국어로만 통역"));
        assertTrue(rule.contains("외국어를 영어로 번역하지 않는다"));
        assertTrue(rule.contains("한국어가 들리면 상대의 언어"));
        assertTrue(rule.contains("처음 시작할 때만 기본 영어"));
        assertFalse("자동 감지에는 특정 상대 언어를 못 박지 않는다", rule.contains("상대방 언어는"));
    }

    @Test
    public void specificLanguageRulePinsBothDirections() {
        String rule = InterpLanguage.promptRule("ja");
        assertTrue(rule.contains("상대방 언어는 일본어다"));
        assertTrue(rule.contains("일본어가 들리면 무조건 한국어로"));
        assertTrue(rule.contains("한국어가 들리면 무조건 일본어로만"));
        assertTrue(rule.contains("외국어를 영어로 번역하지 않는다"));

        String es = InterpLanguage.promptRule("es");
        assertTrue(es.contains("상대방 언어는 스페인어다"));
        assertTrue(es.contains("스페인어가 들리면 무조건 한국어로"));
        assertTrue(es.contains("한국어가 들리면 무조건 스페인어로만"));
    }

    @Test
    public void serviceInterpreterPromptIncludesSelectedLanguageRule() {
        Prefs.setInterpLanguage(app, InterpLanguage.AUTO);
        String autoPrompt = LiveSessionService.interpreterPrompt(app);
        assertTrue(autoPrompt.contains("무조건 한국어로만 통역"));
        assertTrue(autoPrompt.contains("외국어를 영어로 번역하지 않는다"));
        assertFalse(autoPrompt.contains("상대방 언어는"));

        Prefs.setInterpLanguage(app, "ja");
        String jaPrompt = LiveSessionService.interpreterPrompt(app);
        assertTrue(jaPrompt.contains("상대방 언어는 일본어다"));
        assertTrue(jaPrompt.contains("일본어가 들리면 무조건 한국어로"));
        assertTrue(jaPrompt.contains("한국어가 들리면 무조건 일본어로만"));
    }

    // ---- 3. 통역 화면 드롭다운 ----

    @Test
    public void interpreterScreenShowsLanguageSpinnerWithSavedSelection() {
        Prefs.setInterpLanguage(app, "ja");
        InterpreterActivity activity =
                Robolectric.buildActivity(InterpreterActivity.class).setup().get();
        Spinner spinner = activity.findViewById(R.id.interpLangSpinner);
        assertNotNull("통역 화면에 상대 언어 드롭다운이 있어야 한다", spinner);
        assertNotNull(spinner.getAdapter());
        assertEquals(6, spinner.getAdapter().getCount());
        assertEquals("저장된 언어(일본어)가 선택돼 있어야 한다", 2, spinner.getSelectedItemPosition());

        // 사용자가 드롭다운에서 중국어(3)를 고르면 저장된다.
        spinner.getOnItemSelectedListener().onItemSelected(spinner, null, 3, 0);
        assertEquals("zh", Prefs.interpLanguage(app));
        // 자동 감지(0)로 되돌리기
        spinner.getOnItemSelectedListener().onItemSelected(spinner, null, 0, 0);
        assertEquals(InterpLanguage.AUTO, Prefs.interpLanguage(app));
    }
}
