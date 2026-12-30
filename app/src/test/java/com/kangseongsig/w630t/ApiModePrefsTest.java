package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.app.Application;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.List;

/**
 * 1.0.4 — 무료·유료 API 원클릭 전환(ApiModePrefs) 시험: 모드 전환·전용 키 폴백·모델 순서.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class ApiModePrefsTest {

    private Application app;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        Prefs.setApiKey(app, "");
        ApiModePrefs.setMode(app, ApiModePrefs.MODE_FREE);
        ApiModePrefs.setFreeApiKey(app, "");
        ApiModePrefs.setPaidApiKey(app, "");
        ApiModePrefs.setFreeModel(app, "");
        ApiModePrefs.setPaidModel(app, "");
    }

    @Test
    public void defaultModeIsFreeAndFallsBackToBaseKey() {
        assertEquals(ApiModePrefs.MODE_FREE, ApiModePrefs.mode(app));
        assertFalse(ApiModePrefs.isPaid(app));
        Prefs.setApiKey(app, "base-key");
        // 전용 키를 한 번도 넣지 않았으면 예전 단일 키를 그대로 쓴다.
        assertEquals("base-key", ApiModePrefs.activeKey(app));
        assertFalse(ApiModePrefs.hasModeKey(app, ApiModePrefs.MODE_FREE));
        assertEquals(ApiModePrefs.DEFAULT_FREE_MODEL, ApiModePrefs.activeModel(app));
        assertEquals("gemini-3.5-flash-lite", ApiModePrefs.activeModel(app));
    }

    @Test
    public void toggleSwitchesModeBothWaysAndPersists() {
        Prefs.setApiKey(app, "base-key");
        String first = ApiModePrefs.toggleMode(app);
        assertEquals(ApiModePrefs.MODE_PAID, first);
        assertTrue(ApiModePrefs.isPaid(app));
        assertEquals(ApiModePrefs.MODE_PAID, ApiModePrefs.mode(app));
        String second = ApiModePrefs.toggleMode(app);
        assertEquals(ApiModePrefs.MODE_FREE, second);
        assertFalse(ApiModePrefs.isPaid(app));
        assertEquals(ApiModePrefs.MODE_FREE, ApiModePrefs.mode(app));
    }

    @Test
    public void modeSpecificKeysAreUsedAndMissingKeyFallsBackToBase() {
        Prefs.setApiKey(app, "base-key");
        ApiModePrefs.setFreeApiKey(app, "  free-key  ");
        ApiModePrefs.setPaidApiKey(app, " paid-key ");
        assertEquals("free-key", ApiModePrefs.freeApiKey(app));
        assertEquals("paid-key", ApiModePrefs.paidApiKey(app));
        assertEquals("free-key", ApiModePrefs.activeKey(app));
        assertTrue(ApiModePrefs.hasModeKey(app, ApiModePrefs.MODE_FREE));

        // 유료 키가 비어 있으면 유료 모드에서도 기본 키로 폴백한다.
        ApiModePrefs.setPaidApiKey(app, "");
        ApiModePrefs.setMode(app, ApiModePrefs.MODE_PAID);
        assertEquals("base-key", ApiModePrefs.activeKey(app));
        assertFalse(ApiModePrefs.hasModeKey(app, ApiModePrefs.MODE_PAID));

        ApiModePrefs.setPaidApiKey(app, "paid-key");
        assertEquals("paid-key", ApiModePrefs.activeKey(app));

        ApiModePrefs.setMode(app, ApiModePrefs.MODE_FREE);
        assertEquals("free-key", ApiModePrefs.activeKey(app));

        // 무료 키를 비우면 무료 모드에서도 기본 키로 폴백한다.
        ApiModePrefs.setFreeApiKey(app, "");
        assertEquals("base-key", ApiModePrefs.activeKey(app));
    }

    @Test
    public void emptyKeysMeanNoActiveKey() {
        assertEquals("", ApiModePrefs.activeKey(app));
        ApiModePrefs.setMode(app, ApiModePrefs.MODE_PAID);
        assertEquals("", ApiModePrefs.activeKey(app));
    }

    @Test
    public void modelsDefaultToFlashLiteAndProAndCustomOverridesApply() {
        assertEquals("gemini-3.5-flash-lite", ApiModePrefs.freeModel(app));
        assertEquals("gemini-2.5-pro", ApiModePrefs.paidModel(app));
        assertEquals("gemini-3.5-flash-lite", ApiModePrefs.modelForMode(app, ApiModePrefs.MODE_FREE));
        assertEquals("gemini-2.5-pro", ApiModePrefs.modelForMode(app, ApiModePrefs.MODE_PAID));

        ApiModePrefs.setMode(app, ApiModePrefs.MODE_PAID);
        assertEquals("gemini-2.5-pro", ApiModePrefs.activeModel(app));

        ApiModePrefs.setPaidModel(app, "models/gemini-2.5-pro-exp");
        assertEquals("gemini-2.5-pro-exp", ApiModePrefs.activeModel(app));

        ApiModePrefs.setFreeModel(app, "gemini-2.0-flash");
        assertEquals("gemini-2.0-flash", ApiModePrefs.modelForMode(app, ApiModePrefs.MODE_FREE));
        // 무료 모드로 돌아가면 무료 모델
        ApiModePrefs.setMode(app, ApiModePrefs.MODE_FREE);
        assertEquals("gemini-2.0-flash", ApiModePrefs.activeModel(app));
    }

    @Test
    public void orderedModelsPutsChosenModelFirstThenFlashLiteFallbacks() {
        List<String> free = ApiModePrefs.orderedModels(app);
        assertEquals("gemini-3.5-flash-lite", free.get(0));
        assertEquals(5, free.size());
        assertTrue(free.contains("gemini-3.1-flash-lite"));
        assertTrue(free.contains("gemini-3.8-flash"));
        assertTrue(free.contains("gemini-flash-latest"));
        assertTrue(free.contains("gemini-2.5-flash-lite"));
        assertFalse("종료된 2.5 Flash 는 넣지 않는다", free.contains("gemini-2.5-flash"));
        assertFalse("2.0 Flash 는 넣지 않는다", free.contains("gemini-2.0-flash"));

        ApiModePrefs.setMode(app, ApiModePrefs.MODE_PAID);
        List<String> paid = ApiModePrefs.orderedModels(app);
        assertEquals("gemini-2.5-pro", paid.get(0));
        assertEquals("gemini-3.5-flash-lite", paid.get(1));
        assertEquals(6, paid.size());
    }

    @Test
    public void primaryModelKeepsRememberedInFreeModeButNotPaidModel() {
        assertEquals("gemini-2.0-flash", ApiModePrefs.primaryModel(app, "gemini-2.0-flash"));
        assertEquals("gemini-3.5-flash-lite", ApiModePrefs.primaryModel(app, ""));
        // 유료 모드에서 성공해 기억된 Pro 모델은 무료 모드에서 앞에 두지 않는다.
        assertEquals("gemini-3.5-flash-lite", ApiModePrefs.primaryModel(app, "gemini-2.5-pro"));
        // 유료 모드에서는 무료 모델 기억과 상관없이 유료 모델을 쓴다.
        ApiModePrefs.setMode(app, ApiModePrefs.MODE_PAID);
        assertEquals("gemini-2.5-pro", ApiModePrefs.primaryModel(app, "gemini-2.0-flash"));
    }

    @Test
    public void unknownStoredModeFallsBackToFree() {
        ApiModePrefs.get(app).edit().putString("api_mode", "something").apply();
        assertEquals(ApiModePrefs.MODE_FREE, ApiModePrefs.mode(app));
        ApiModePrefs.setMode(app, "weird");
        assertEquals(ApiModePrefs.MODE_FREE, ApiModePrefs.mode(app));
    }

    @Test
    public void apiModeDoesNotTouchLiveModelSetting() {
        Prefs.setModel(app, "gemini-3.8-live");
        ApiModePrefs.setMode(app, ApiModePrefs.MODE_PAID);
        ApiModePrefs.toggleMode(app);
        assertEquals("gemini-3.8-live", Prefs.model(app));
        assertEquals(ApiModePrefs.DEFAULT_PAID_MODEL, ApiModePrefs.paidModel(app));
    }
}
