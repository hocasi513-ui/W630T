package com.kangseongsig.w630t;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;

/**
 * 1.0.4 — 무료·유료 API 원클릭 전환(독립 설정 저장소).
 *
 * <p>기존 {@link Prefs} 의 기본 Gemini API 키({@code api_key})와 설정은 전혀 건드리지 않고,
 * 별도의 SharedPreferences 파일에 모드({@code free}/{@code paid})와 모드별 선택 키·모델명만 저장한다.
 *
 * <ul>
 *   <li>기본 모드는 {@link #MODE_FREE} (무료 API).</li>
 *   <li>모드별 전용 키가 비어 있으면 기존 기본 키({@link Prefs#apiKey(Context)})로 폴백한다.
 *       그래서 예전에 단일 키만 넣어 두었던 폰에서도 아무 설정 없이 그대로 동작한다.</li>
 *   <li>무료 모드 기본 모델은 {@value #DEFAULT_FREE_MODEL}(1.0.5 — 무료 500 RPD 인 Flash-Lite),
 *       유료 모드 기본 모델은 {@value #DEFAULT_PAID_MODEL}(고성능 Pro). 모델명을 직접 저장하면 그 값을 우선 쓴다.</li>
 *   <li>실시간 음성 대화 모델({@link Prefs#model(Context)}, gemini-3.8-live·직접 입력)은 건드리지 않는다.</li>
 * </ul>
 */
public final class ApiModePrefs {

    public static final String MODE_FREE = "free";
    public static final String MODE_PAID = "paid";

    /**
     * 1.0.5 — 무료 API 모드의 기본 REST 모델.
     * 2026-12 현재 gemini-2.5-flash 는 종료되어 gemini-3.5-flash-lite 로 자동 연결되므로,
     * 무료 티어 일 500회·15 RPM 인 최신 Flash-Lite 를 이름으로 직접 쓴다.
     */
    public static final String DEFAULT_FREE_MODEL = "gemini-3.5-flash-lite";
    /** 유료 API 모드의 기본 REST 모델(고성능 Pro). */
    public static final String DEFAULT_PAID_MODEL = "gemini-2.5-pro";

    private static final String FILE_NAME = "w630t_api_mode";
    private static final String KEY_MODE = "api_mode";
    private static final String KEY_FREE_API_KEY = "free_api_key";
    private static final String KEY_PAID_API_KEY = "paid_api_key";
    private static final String KEY_FREE_MODEL = "free_model";
    private static final String KEY_PAID_MODEL = "paid_model";

    private ApiModePrefs() {
    }

    public static SharedPreferences get(Context context) {
        return context.getApplicationContext()
                .getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE);
    }

    /** 지금 선택된 모드({@link #MODE_FREE} 또는 {@link #MODE_PAID}). 알 수 없는 값이면 무료. */
    public static String mode(Context context) {
        String value = get(context).getString(KEY_MODE, MODE_FREE);
        return MODE_PAID.equals(value) ? MODE_PAID : MODE_FREE;
    }

    public static boolean isPaid(Context context) {
        return MODE_PAID.equals(mode(context));
    }

    /** 모드를 저장한다. 알 수 없는 값은 무료로 저장한다. */
    public static void setMode(Context context, String mode) {
        String safe = MODE_PAID.equals(mode) ? MODE_PAID : MODE_FREE;
        get(context).edit().putString(KEY_MODE, safe).apply();
    }

    /** 무료 ↔ 유료를 한 번에 바꾸고 새 모드를 돌려준다. */
    public static String toggleMode(Context context) {
        String next = isPaid(context) ? MODE_FREE : MODE_PAID;
        setMode(context, next);
        return next;
    }

    // ---- 모드별 선택 키 ----

    public static String freeApiKey(Context context) {
        return clean(get(context).getString(KEY_FREE_API_KEY, ""));
    }

    public static void setFreeApiKey(Context context, String value) {
        get(context).edit().putString(KEY_FREE_API_KEY, clean(value)).apply();
    }

    public static String paidApiKey(Context context) {
        return clean(get(context).getString(KEY_PAID_API_KEY, ""));
    }

    public static void setPaidApiKey(Context context, String value) {
        get(context).edit().putString(KEY_PAID_API_KEY, clean(value)).apply();
    }

    /** 그 모드에 전용으로 저장된 키(없으면 빈 문자열). */
    public static String modeKey(Context context, String mode) {
        return MODE_PAID.equals(mode) ? paidApiKey(context) : freeApiKey(context);
    }

    /** 그 모드에 전용 키가 따로 저장돼 있는지. */
    public static boolean hasModeKey(Context context, String mode) {
        return !modeKey(context, mode).isEmpty();
    }

    /**
     * 그 모드에서 실제로 쓸 API 키. 모드 전용 키가 있으면 그것을, 없으면 기존 기본 키를 쓴다.
     */
    public static String keyForMode(Context context, String mode) {
        String specific = modeKey(context, mode);
        if (!specific.isEmpty()) {
            return specific;
        }
        String base = Prefs.apiKey(context);
        return base == null ? "" : base.trim();
    }

    /** 지금 선택된 모드의 실제 API 키(전용 키 우선, 없으면 기본 키 폴백). */
    public static String activeKey(Context context) {
        return keyForMode(context, mode(context));
    }

    // ---- 모드별 선택 모델명 ----

    public static String freeModel(Context context) {
        String value = clean(get(context).getString(KEY_FREE_MODEL, ""));
        return value.isEmpty() ? DEFAULT_FREE_MODEL : normalizeModel(value);
    }

    public static void setFreeModel(Context context, String value) {
        get(context).edit().putString(KEY_FREE_MODEL, clean(value)).apply();
    }

    public static String paidModel(Context context) {
        String value = clean(get(context).getString(KEY_PAID_MODEL, ""));
        return value.isEmpty() ? DEFAULT_PAID_MODEL : normalizeModel(value);
    }

    public static void setPaidModel(Context context, String value) {
        get(context).edit().putString(KEY_PAID_MODEL, clean(value)).apply();
    }

    /** 그 모드에서 먼저 쓸 모델명(저장된 모델명이 있으면 그것, 없으면 기본 Flash/Pro). */
    public static String modelForMode(Context context, String mode) {
        return MODE_PAID.equals(mode) ? paidModel(context) : freeModel(context);
    }

    /** 지금 선택된 모드의 주 모델명. */
    public static String activeModel(Context context) {
        return modelForMode(context, mode(context));
    }

    /**
     * REST 호출(사진 질문·회의록 등)에서 "마지막으로 성공한 모델"을 앞에 두는 기존 규칙을 유지하되,
     * 선택된 모드 규칙을 적용한다.
     * <ul>
     *   <li>유료 모드: 유료 모델(기본 gemini-2.5-pro)을 쓴다.</li>
     *   <li>무료 모드: 기억해 둔 모델이 있고 유료 모델이 아니면 그것을, 아니면 무료 모델(기본 gemini-3.5-flash-lite)을 쓴다.</li>
     * </ul>
     */
    public static String primaryModel(Context context, String remembered) {
        if (isPaid(context)) {
            return paidModel(context);
        }
        String rem = clean(remembered);
        if (!rem.isEmpty() && !rem.equalsIgnoreCase(paidModel(context))) {
            return normalizeModel(rem);
        }
        return freeModel(context);
    }

    /**
     * 모델이 없거나 한도·혼잡으로 실패할 때 차례로 시도할 모델 목록.
     * 앞에 선택된 모드의 주 모델이 오고, 뒤에 1.0.5 기준 무료 티어에서 동작하는 최신 Flash 계열이
     * 이어진다(중복은 제거). 2.5 Flash·2.0 Flash 는 종료되어 더 이상 넣지 않는다.
     */
    public static List<String> orderedModels(Context context) {
        String primary = activeModel(context);
        List<String> out = new ArrayList<>();
        addModel(out, primary);
        addModel(out, freeModel(context));
        addModel(out, "gemini-3.5-flash-lite");
        addModel(out, "gemini-3.1-flash-lite");
        addModel(out, "gemini-3.8-flash");
        addModel(out, "gemini-flash-latest");
        addModel(out, "gemini-2.5-flash-lite");
        return out;
    }

    private static void addModel(List<String> out, String model) {
        String value = normalizeModel(clean(model));
        if (!value.isEmpty() && !out.contains(value)) {
            out.add(value);
        }
    }

    static String normalizeModel(String name) {
        String value = clean(name);
        if (value.startsWith("models/")) {
            value = value.substring("models/".length()).trim();
        }
        return value;
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }
}
