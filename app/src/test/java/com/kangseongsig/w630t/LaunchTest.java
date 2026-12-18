package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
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

    /** 0.6.0: 기본 성격이 비서 "제니"로 바뀌었는지. */
    @Test
    public void defaultPersonaIsJenny() {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        String prompt = Prefs.systemPrompt(activity);
        assertTrue(prompt.contains("제니"));
        assertTrue(prompt.contains("친근"));
    }

    /** 예전 기본 성격이 저장돼 있으면 새 성격으로 바뀌고, 직접 고친 문구는 그대로 둔다. */
    @Test
    public void legacyPersonaIsUpgradedButCustomKept() {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        String legacy = activity.getString(R.string.prompt_legacy_v05);
        Prefs.setSystemPrompt(activity, legacy);
        assertTrue(Prefs.systemPrompt(activity).contains("제니"));

        Prefs.setSystemPrompt(activity, "나만의 성격 문구");
        assertEquals("나만의 성격 문구", Prefs.systemPrompt(activity));
    }
}
