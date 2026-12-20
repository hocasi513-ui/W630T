package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.view.View;
import android.widget.Spinner;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;

/**
 * 모든 화면이 실제로 measure/layout 될 때까지 돌려 보는 실행 테스트.
 * v0.4.0 첫 실행 크래시(스피너) 회귀 방지용으로 계속 유지한다.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class LaunchTest {

    private static void layout(ActivityController<?> controller) {
        View decor = controller.get().getWindow().getDecorView();
        int w = View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY);
        int h = View.MeasureSpec.makeMeasureSpec(2340, View.MeasureSpec.EXACTLY);
        decor.measure(w, h);
        decor.layout(0, 0, decor.getMeasuredWidth(), decor.getMeasuredHeight());
        decor.measure(w, h);
        decor.layout(0, 0, decor.getMeasuredWidth(), decor.getMeasuredHeight());
    }

    @Test
    public void mainActivityLaunches() {
        ActivityController<MainActivity> controller =
                Robolectric.buildActivity(MainActivity.class).setup();
        assertNotNull(controller.get());
        layout(controller);
    }

    @Test
    public void settingsActivityLaunches() {
        ActivityController<SettingsActivity> controller =
                Robolectric.buildActivity(SettingsActivity.class).setup();
        assertNotNull(controller.get());
        layout(controller);
    }

    @Test
    public void guideActivityLaunches() {
        ActivityController<GuideActivity> controller =
                Robolectric.buildActivity(GuideActivity.class).setup();
        assertNotNull(controller.get());
        layout(controller);
    }

    @Test
    public void logActivityLaunches() {
        ActivityController<LogActivity> controller =
                Robolectric.buildActivity(LogActivity.class).setup();
        assertNotNull(controller.get());
        layout(controller);
    }

    @Test
    public void interpreterActivityLaunches() {
        ActivityController<InterpreterActivity> controller =
                Robolectric.buildActivity(InterpreterActivity.class).setup();
        assertNotNull(controller.get());
        layout(controller);
    }

    @Test
    public void presetSpinnerShowsSelectedText() {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        Spinner spinner = activity.findViewById(R.id.presetSpinner);
        assertNotNull(spinner);
        assertNotNull(spinner.getAdapter());
        View selected = spinner.getAdapter().getView(1, null, spinner);
        assertNotNull(selected);
    }

    /** 0.7.7: 기본 성격에서 개인 이름·캐릭터("강성식 님", "제니")만 빠지고 나머지는 유지된다. */
    @Test
    public void defaultPersonaHasNoPersonalNameButKeepsCharacter() {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        String prompt = Prefs.systemPrompt(activity);
        assertEquals("기본값은 default_prompt", activity.getString(R.string.default_prompt), prompt);
        assertFalse("개인 이름이 없어야 한다", prompt.contains("강성식"));
        assertFalse("캐릭터 이름이 없어야 한다", prompt.contains("제니"));
        assertTrue("뒷부분 문구는 그대로 유지된다", prompt.contains("밝고 당차고 친근한 존댓말로"));
        assertTrue(prompt.contains("실용적으로 돕는다"));

        String free = activity.getString(R.string.preset_prompt_free);
        assertFalse(free.contains("강성식"));
        assertFalse(free.contains("제니"));
        assertTrue(free.startsWith("밝고 당차고 친근한 존댓말로"));
    }

    /** 0.7.7: 예전 개인 성격 문구가 저장돼 있으면 1회 새 default_prompt 로 바꾸고, 직접 쓴 문구는 그대로 둔다. */
    @Test
    public void legacyPersonalPromptIsTrimmedOnceButCustomKept() {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        // 예전 버전이 저장해 둔 상태(마이그레이션 플래그 없음)를 만든다.
        Prefs.get(activity).edit()
                .putString("system_prompt", "너는 강성식 님의 AI 안경 비서 \"제니\"다. 밝고 당차고 친근한 존댓말로 답한다.")
                .remove("prompt_trimmed_077")
                .apply();
        String prompt = Prefs.systemPrompt(activity);
        assertEquals("예전 저장값은 새 default_prompt 로 1회 교체된다",
                activity.getString(R.string.default_prompt), prompt);
        assertFalse(prompt.contains("강성식"));
        assertFalse(prompt.contains("제니"));
        assertTrue("교체가 끝난 것으로 기록된다", Prefs.promptTrimmed(activity));

        // 마이그레이션 뒤에는 이름이 들어간 사용자 문구도 그대로 유지한다.
        Prefs.setSystemPrompt(activity, "강성식 맞춤 말투로 답해");
        assertEquals("강성식 맞춤 말투로 답해", Prefs.systemPrompt(activity));
    }

    /** 0.7.7: 개인 이름이 없는 직접 쓴 문구는 마이그레이션에서도 유지된다.
     *  0.9.6 — 저장된 문구에 한국어 고정 규칙만 한 번 덧붙이고, 원래 문구는 지우지 않는다. */
    @Test
    public void customPromptWithoutPersonalNameIsKeptAfterMigration() {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        Prefs.get(activity).edit()
                .putString("system_prompt", "나만의 성격 문구")
                .remove("prompt_trimmed_077")
                .remove("prompt_ko_lock_096")
                .apply();
        String prompt = Prefs.systemPrompt(activity);
        assertTrue("원래 문구가 그대로 앞에 남는다", prompt.startsWith("나만의 성격 문구"));
        assertTrue("한국어 고정 규칙이 덧붙는다", prompt.contains("언어 규칙(최우선)"));
        assertTrue(prompt.contains("한국어로만"));
        assertTrue(Prefs.promptTrimmed(activity));
        assertTrue(Prefs.promptKoLockApplied(activity));
    }

    /** 0.7.9: 앱 이름이 "에어 보이스 AI" 로 바뀌고 알림·도움말에도 새 이름이 쓰인다. */
    @Test
    public void appNameIsAirVoiceAi() {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        assertEquals("에어 보이스 AI", activity.getString(R.string.app_name));
        assertEquals("에어 보이스 AI", activity.getString(R.string.main_title));
        assertTrue("알림 제목에 새 이름", activity.getString(R.string.notif_title).contains("에어 보이스 AI"));
        assertTrue("알림 채널에 새 이름", activity.getString(R.string.notif_channel).contains("에어 보이스 AI"));
        assertFalse(activity.getString(R.string.app_name).contains("W630T"));
        assertFalse(activity.getString(R.string.notif_title).contains("W630T"));
        assertFalse(activity.getString(R.string.main_title).contains("W630T"));

        // 런처에 보이는 앱 라벨도 에어 보이스 AI 이고, 패키지 ID 는 그대로다(덮어 설치 유지).
        CharSequence label = activity.getPackageManager()
                .getApplicationLabel(activity.getApplicationInfo());
        assertEquals("에어 보이스 AI", String.valueOf(label));
        assertEquals("com.kangseongsig.w630t", activity.getPackageName());

        // 도움말 본문에는 새 이름이 있고, 지원 안경 모델 목록(W630T 등)은 그대로 남는다.
        String guide = activity.getString(R.string.guide_body);
        assertTrue(guide.contains("에어 보이스 AI"));
        assertTrue(guide.contains("W630T / HeyCyan 계열 안경 연결하기"));
        assertTrue(guide.contains("W610·W610T·M88"));
        assertTrue(guide.contains("W640T·W650T"));
        assertFalse(guide.contains("W630T 라이브"));
    }
}
