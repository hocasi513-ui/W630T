package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;

import androidx.appcompat.widget.SwitchCompat;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

/**
 * 0.8.0 — 메인 화면 [📶 안경 사진 가져오기] 버튼·상태 표시와 설정의 [찍은 사진 갤러리에 저장] 스위치.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class GalleryUiTest {

    private Context app;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        Prefs.setSaveGallery(app, true);
        Prefs.setGlasses(app, "", "");
        Prefs.setApiKey(app, "test-key");
        Prefs.setWakeWord(app, false);
        Prefs.setPhoneCamera(app, false);
        AppState.setVisible(false);
        LiveSessionService.exitKillsProcess = false;
        AppExit.finishAll();
    }

    @Test
    public void mainScreenHasWifiImportButtonAndStatus() {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        Button button = activity.findViewById(R.id.wifiImportButton);
        TextView status = activity.findViewById(R.id.wifiImportStatusText);
        assertNotNull("안경 사진 가져오기 버튼", button);
        assertNotNull("진행 상태 문구", status);
        assertEquals("📶 안경 사진 가져오기", button.getText().toString());
        assertEquals(activity.getString(R.string.wifi_import_hint), status.getText().toString());
        assertEquals(View.VISIBLE, button.getVisibility());
        assertFalse("처음에는 진행 중이 아니다", GlassesWifiImporter.isBusy());
    }

    @Test
    public void wifiImportClickWithoutRegisteredGlassesShowsGuide() {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        Button button = activity.findViewById(R.id.wifiImportButton);
        TextView status = activity.findViewById(R.id.wifiImportStatusText);
        button.performClick();
        assertEquals(activity.getString(R.string.wifi_import_no_glasses), status.getText().toString());
        assertFalse(GlassesWifiImporter.isBusy());
    }

    @Test
    public void settingsSaveGallerySwitchDefaultsOnAndSavesOff() {
        SettingsActivity activity = Robolectric.buildActivity(SettingsActivity.class).setup().get();
        SwitchCompat toggle = activity.findViewById(R.id.saveGallerySwitch);
        assertNotNull("찍은 사진 갤러리에 저장 스위치", toggle);
        assertEquals("찍은 사진 갤러리에 저장", toggle.getText().toString());
        assertTrue("기본값 켜짐", toggle.isChecked());

        toggle.setChecked(false);
        activity.findViewById(R.id.saveButton).performClick();
        assertFalse("저장하면 꺼진 값이 남는다", Prefs.saveGallery(app));
    }

    @Test
    public void settingsShowsStoredOffValue() {
        Prefs.setSaveGallery(app, false);
        SettingsActivity activity = Robolectric.buildActivity(SettingsActivity.class).setup().get();
        SwitchCompat toggle = activity.findViewById(R.id.saveGallerySwitch);
        assertFalse("저장된 꺼짐 값을 보여 준다", toggle.isChecked());
    }
}
