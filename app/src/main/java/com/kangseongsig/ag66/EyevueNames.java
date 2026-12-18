package com.kangseongsig.ag66;

import java.util.Locale;

/**
 * AG66 (EYEVUE·FUNSEEK 계열, EyeVue 칩) AI 안경의 블루투스 이름·서비스 UUID 판정.
 *
 * <p>안경 이름에는 보통 "EyeVue"가 들어가지 않고 모델 접두사만 온다(CyanBridge GlassesNameHints
 * BUILTIN_EYEVUE: S3·E900·AG19·AG66·CY02·"Q1 "·S100). AG66·EYEVUE·FUNSEEK 는 이름만으로도
 * 강한 단서이고, 나머지 모델 접두사는 목록에만 올리고 자동 선택하지 않는다. BLE 광고에 서비스
 * UUID AA12 가 들어 있으면 이름과 관계없이 EYEVUE 계열로 확정한다.
 */
public final class EyevueNames {

    /** 이름만으로 AG66 계열이라고 볼 수 있는 강한 단서 (대소문자 무시). */
    public static final String[] STRONG_KEYWORDS = {"AG66", "EYEVUE", "FUNSEEK"};

    /** EyeVue 계열 모델 이름 접두사 (CyanBridge 목록 그대로, 대소문자 구분). */
    public static final String[] MODEL_PREFIXES = {"S3", "E900", "AG19", "AG66", "CY02", "Q1 ", "S100"};

    /** EYEVUE BLE 서비스 UUID (16비트 AA12 를 128비트로 편 표기). */
    public static final String EYEVUE_SERVICE_UUID = "0000aa12-0000-1000-8000-00805f9b34fb";

    private EyevueNames() {
    }

    /** 이름만으로 강한 단서(AG66·EYEVUE·FUNSEEK)가 있는지. */
    public static boolean matchesStrong(String name) {
        if (name == null) {
            return false;
        }
        String upper = name.trim().toUpperCase(Locale.ROOT);
        if (upper.isEmpty()) {
            return false;
        }
        for (String keyword : STRONG_KEYWORDS) {
            if (upper.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    /** EyeVue 계열 이름 단서가 하나라도 있는지 (강한 단서 또는 모델 접두사). */
    public static boolean matches(String name) {
        if (name == null) {
            return false;
        }
        String trimmed = name.trim();
        if (trimmed.isEmpty()) {
            return false;
        }
        if (matchesStrong(trimmed)) {
            return true;
        }
        for (String prefix : MODEL_PREFIXES) {
            if (trimmed.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    /** BLE 서비스 UUID 문자열이 EYEVUE 서비스(AA12)인지. 16비트("AA12")와 128비트 표기를 모두 받는다. */
    public static boolean isEyevueServiceUuid(String uuid) {
        if (uuid == null) {
            return false;
        }
        String value = uuid.trim().toLowerCase(Locale.ROOT);
        if (value.equals("aa12") || value.equals("0000aa12")) {
            return true;
        }
        return value.equals(EYEVUE_SERVICE_UUID);
    }
}
