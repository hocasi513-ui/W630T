package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.Manifest;
import android.app.Application;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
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
import org.robolectric.shadows.ShadowApplication;

/**
 * 0.9.0 — 📡 안경 실시간 화면(베타) 액티비티 시험.
 *
 * <p>안경이 등록되지 않은 상태로 화면을 열면 1/4 단계 문구 → 오류 안내 → [🔄 다시 시도] 버튼이
 * 나타나고, [■ 종료] 를 누르면 화면이 닫히며 작업이 끝나는지 확인한다.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class GlassesLivePreviewUiTest {

    private Application app;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        Prefs.setApiKey(app, "");
        Prefs.setWakeWord(app, false);
        Prefs.setPhoneCamera(app, false);
        Prefs.setSeenGuide(app, true);
        Prefs.setGlasses(app, "", "");
        AppState.setVisible(false);
        LiveSessionService.exitKillsProcess = false;
        AppExit.finishAll();
        ShadowApplication shadowApp = Shadows.shadowOf(app);
        shadowApp.grantPermissions(
                Manifest.permission.RECORD_AUDIO,
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.POST_NOTIFICATIONS,
                Manifest.permission.NEARBY_WIFI_DEVICES,
                Manifest.permission.CAMERA);
    }

    @After
    public void tearDown() {
        GlassesLivePreview.stop();
        LiveSessionService.exitKillsProcess = true;
        AppExit.finishAll();
    }

    @Test
    public void activityShowsStageThenErrorAndRetryWhenNoGlasses() throws Exception {
        ActivityController<GlassesLivePreviewActivity> controller =
                Robolectric.buildActivity(GlassesLivePreviewActivity.class).setup();
        GlassesLivePreviewActivity activity = controller.get();
        TextView status = activity.findViewById(R.id.liveStatusText);
        TextView detail = activity.findViewById(R.id.liveDetailText);
        TextView placeholder = activity.findViewById(R.id.livePlaceholderText);
        Button ask = activity.findViewById(R.id.liveAskButton);
        Button retry = activity.findViewById(R.id.liveRetryButton);
        Button stop = activity.findViewById(R.id.liveStopButton);
        assertNotNull(status);
        assertNotNull(detail);
        assertNotNull(placeholder);
        assertNotNull(ask);
        assertNotNull(retry);
        assertNotNull(stop);
        assertEquals("■ 종료", stop.getText().toString());
        assertEquals("영상이 나오기 전에는 묻기 버튼이 꺼져 있다", false, ask.isEnabled());
        assertTrue("처음에는 단계 문구가 먼저 보이거나 곧 오류로 바뀐다",
                status.getText().toString().startsWith("1/4")
                        || status.getText().toString().equals(app.getString(R.string.live_no_glasses)));

        long deadline = System.currentTimeMillis() + 5_000;
        while (System.currentTimeMillis() < deadline && retry.getVisibility() != View.VISIBLE) {
            Thread.sleep(30);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
        }
        assertEquals("오류가 나면 [🔄 다시 시도] 버튼이 나타난다", View.VISIBLE, retry.getVisibility());
        assertEquals(app.getString(R.string.live_no_glasses), status.getText().toString());
        assertEquals(View.VISIBLE, placeholder.getVisibility());
        assertEquals(app.getString(R.string.live_placeholder_off), placeholder.getText().toString());
        assertTrue("오류 안내가 붉은색으로 바뀐다",
                status.getCurrentTextColor() == activity.getColor(R.color.coral));

        stop.performClick();
        assertTrue("[■ 종료] 는 화면을 닫는다", activity.isFinishing());
        for (int i = 0; i < 100 && GlassesLivePreview.isBusy(); i++) {
            Thread.sleep(20);
        }
        assertTrue("종료 뒤 작업이 정리된다", !GlassesLivePreview.isBusy());
    }
}
