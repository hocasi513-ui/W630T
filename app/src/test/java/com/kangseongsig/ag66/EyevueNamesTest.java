package com.kangseongsig.ag66;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** AG66 / EYEVUE / FUNSEEK 스캔 대상 이름·서비스 UUID 판정. */
public class EyevueNamesTest {

    @Test
    public void strongNamesAreAutoSelectable() {
        assertTrue(EyevueNames.matchesStrong("AG66"));
        assertTrue(EyevueNames.matchesStrong("AG66_1A2B"));
        assertTrue(EyevueNames.matchesStrong("AG66-001"));
        assertTrue(EyevueNames.matchesStrong("eyevue"));
        assertTrue(EyevueNames.matchesStrong("EyeVue AG66"));
        assertTrue(EyevueNames.matchesStrong("FUNSEEK-AG66"));
        assertTrue(EyevueNames.matches("FUNSEEK 01"));
    }

    @Test
    public void eyeVueModelPrefixesAreWeakHints() {
        // CyanBridge GlassesNameHints.BUILTIN_EYEVUE 접두사 — 목록에는 올리되 자동 선택하지 않는다.
        assertTrue(EyevueNames.matches("S3-0001"));
        assertTrue(EyevueNames.matches("E900"));
        assertTrue(EyevueNames.matches("AG19"));
        assertTrue(EyevueNames.matches("CY02"));
        assertTrue(EyevueNames.matches("Q1 1234"));
        assertTrue(EyevueNames.matches("S100"));
        assertFalse(EyevueNames.matchesStrong("S3-0001"));
        assertFalse(EyevueNames.matchesStrong("AG19"));
    }

    @Test
    public void unrelatedNamesAreNotGlasses() {
        assertFalse(EyevueNames.matches("Galaxy Buds3"));
        assertFalse(EyevueNames.matches("W630T"));
        assertFalse(EyevueNames.matches(""));
        assertFalse(EyevueNames.matches(null));
        assertFalse(EyevueNames.matchesStrong(null));
        // HeyCyan 경로는 그대로 유지된다.
        assertTrue(GlassesBle.looksLikeGlasses("W630T"));
        assertTrue(GlassesBle.looksLikeGlasses("AG66_1A2B"));
        assertTrue(GlassesBle.looksLikeGlasses("FUNSEEK-1"));
    }

    @Test
    public void serviceUuidMatching() {
        assertTrue(EyevueNames.isEyevueServiceUuid("0000aa12-0000-1000-8000-00805f9b34fb"));
        assertTrue(EyevueNames.isEyevueServiceUuid("0000AA12-0000-1000-8000-00805F9B34FB"));
        assertTrue(EyevueNames.isEyevueServiceUuid("aa12"));
        assertTrue(EyevueNames.isEyevueServiceUuid("0000aa12"));
        assertFalse(EyevueNames.isEyevueServiceUuid("de5bf728-d711-4e47-af26-65e3012a5dc7"));
        assertFalse(EyevueNames.isEyevueServiceUuid("0000aa13-0000-1000-8000-00805f9b34fb"));
        assertFalse(EyevueNames.isEyevueServiceUuid(null));
    }

    @Test
    public void protocolUuidConstantsAlign() {
        assertTrue(EyevueNames.isEyevueServiceUuid(EyevueProtocol.SERVICE_UUID));
        assertTrue(GlassesBle.SERVICE_EYEVUE.toString().equals(EyevueProtocol.SERVICE_UUID));
        assertTrue(GlassesBle.CHAR_EYEVUE_WRITE.toString().equals(EyevueProtocol.COMMAND_WRITE_UUID));
        assertTrue(GlassesBle.CHAR_EYEVUE_NOTIFY.toString().equals(EyevueProtocol.COMMAND_NOTIFY_UUID));
        assertTrue(GlassesBle.CHAR_EYEVUE_PHOTO.toString().equals(EyevueProtocol.PHOTO_NOTIFY_UUID));
    }
}
