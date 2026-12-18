package com.kangseongsig.w630t;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 앱 설정 저장소. Gemini API 키는 기기 안의 SharedPreferences 에만 저장하고
 * 코드에 하드코딩하지 않는다.
 */
public final class Prefs {

    private static final String FILE_NAME = "w630t_prefs";

    public static final String DEFAULT_MODEL = "gemini-live-1";
    public static final String GEMINI_KEY_PAGE = "https://aistudio.google.com/apikey";

    private Prefs() {
    }

    public static SharedPreferences get(Context context) {
        return context.getApplicationContext()
                .getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE);
    }

    public static String apiKey(Context context) {
        return get(context).getString("api_key", "");
    }

    public static void setApiKey(Context context, String value) {
        get(context).edit().putString("api_key", value == null ? "" : value.trim()).apply();
    }

    public static String model(Context context) {
        String value = get(context).getString("model", DEFAULT_MODEL);
        return value == null || value.trim().isEmpty() ? DEFAULT_MODEL : value.trim();
    }

    public static void setModel(Context context, String value) {
        get(context).edit().putString("model", value == null ? DEFAULT_MODEL : value.trim()).apply();
    }

    public static String systemPrompt(Context context) {
        String value = get(context).getString("system_prompt", "");
        if (value == null || value.trim().isEmpty()) {
            return context.getString(R.string.default_prompt);
        }
        // 설정 화면이 예전 기본 성격 문구를 그대로 저장해 둔 경우에는
        // 0.6.0의 새 기본 성격("제니")을 쓴다. 직접 고쳐 쓴 문구는 그대로 둔다.
        if (value.trim().equals(context.getString(R.string.prompt_legacy_v05).trim())) {
            return context.getString(R.string.default_prompt);
        }
        return value;
    }

    public static void setSystemPrompt(Context context, String value) {
        get(context).edit().putString("system_prompt", value == null ? "" : value).apply();
    }

    public static String voice(Context context) {
        return get(context).getString("voice", "");
    }

    /** 0: 자유 대화, 1: 통역, 2: 운전·이동 */
    public static int preset(Context context) {
        return get(context).getInt("preset", 0);
    }

    public static void setPreset(Context context, int value) {
        get(context).edit().putInt("preset", value).apply();
    }

    public static boolean readNotifications(Context context) {
        return get(context).getBoolean("read_notifications", false);
    }

    public static void setReadNotifications(Context context, boolean value) {
        get(context).edit().putBoolean("read_notifications", value).apply();
    }

    public static boolean voiceCommands(Context context) {
        return get(context).getBoolean("voice_commands", true);
    }

    public static void setVoiceCommands(Context context, boolean value) {
        get(context).edit().putBoolean("voice_commands", value).apply();
    }

    public static boolean seenGuide(Context context) {
        return get(context).getBoolean("seen_guide", false);
    }

    public static void setSeenGuide(Context context, boolean value) {
        get(context).edit().putBoolean("seen_guide", value).apply();
    }

    public static boolean routeGlasses(Context context) {
        return get(context).getBoolean("route_glasses", true);
    }
    public static void setRouteGlasses(Context context, boolean value) {
        get(context).edit().putBoolean("route_glasses", value).apply();
    }

    public static String glassesAddress(Context context) {
        return get(context).getString("glasses_address", "");
    }

    public static String glassesName(Context context) {
        return get(context).getString("glasses_name", "");
    }

    public static void setGlasses(Context context, String name, String address) {
        get(context).edit()
                .putString("glasses_name", name == null ? "" : name)
                .putString("glasses_address", address == null ? "" : address)
                .apply();
    }

    /**
     * 안경 사진 화질 0~5. CyanBridge 도 질문용으로 4(선명)를 기본으로 쓴다.
     * 숫자가 클수록 선명하고 전송이 오래 걸린다.
     */
    public static int photoQuality(Context context) {
        return Math.max(0, Math.min(5, get(context).getInt("photo_quality", 4)));
    }

    public static void setPhotoQuality(Context context, int value) {
        get(context).edit().putInt("photo_quality", Math.max(0, Math.min(5, value))).apply();
    }

    /** 사진 질문에 쓸 Gemini REST 모델. 비어 있으면 기본 목록을 차례로 시도한다. */
    public static String photoModel(Context context) {
        String value = get(context).getString("photo_model", "");
        return value == null ? "" : value.trim();
    }

    public static void setPhotoModel(Context context, String value) {
        get(context).edit().putString("photo_model", value == null ? "" : value.trim()).apply();
    }

    /** 통역 화면에서 "폰 스피커로 강제"를 켜 두었는지. */
    public static boolean interpForceSpeaker(Context context) {
        return get(context).getBoolean("interp_force_speaker", false);
    }

    public static void setInterpForceSpeaker(Context context, boolean value) {
        get(context).edit().putBoolean("interp_force_speaker", value).apply();
    }

    /** 통역 화면에서 글자를 상대에게 보여 주려고 180도 뒤집어 두었는지. */
    public static boolean interpFlip(Context context) {
        return get(context).getBoolean("interp_flip", false);
    }

    public static void setInterpFlip(Context context, boolean value) {
        get(context).edit().putBoolean("interp_flip", value).apply();
    }

    /** 폰 카메라 실시간 보기(1.8초에 한 장씩 라이브 세션으로 전송). 기본은 꺼짐. */
    public static boolean phoneCamera(Context context) {
        return get(context).getBoolean("phone_camera", false);
    }

    public static void setPhoneCamera(Context context, boolean value) {
        get(context).edit().putBoolean("phone_camera", value).apply();
    }

    /**
     * "헤이 제니" 호출 대기(0.6.0). 켜 두면 대화가 없을 때도 조용히 호출어만 듣고,
     * 대화가 끝나면 다시 대기로 돌아간다. 기본은 꺼짐.
     */
    public static boolean wakeWord(Context context) {
        return get(context).getBoolean("wake_word", false);
    }

    public static void setWakeWord(Context context, boolean value) {
        get(context).edit().putBoolean("wake_word", value).apply();
    }

    /**
     * 기기별 호출어 id (0.7.0). 프리셋: jenny · lucy · jarvis · max · coco, 직접 입력: custom.
     * 저장된 값이 없거나 알 수 없는 값이면 기본 "헤이 제니"(jenny)를 쓴다.
     */
    public static String wakeWordId(Context context) {
        String value = get(context).getString("wake_word_id", WakeWordPresets.DEFAULT_ID);
        if (value == null) {
            return WakeWordPresets.DEFAULT_ID;
        }
        value = value.trim();
        if (WakeWordPresets.CUSTOM_ID.equals(value)) {
            String custom = wakeWordCustom(context);
            return custom.isEmpty() ? WakeWordPresets.DEFAULT_ID : value;
        }
        return WakeWordPresets.find(value) != null ? value : WakeWordPresets.DEFAULT_ID;
    }

    /** 직접 입력한 영문 호출어(정리된 소문자). 프리셋이면 빈 문자열. */
    public static String wakeWordCustom(Context context) {
        String value = get(context).getString("wake_word_custom", "");
        return value == null ? "" : WakeWordPresets.normalizeCustom(value);
    }

    /** 호출어 선택을 저장한다. id 가 custom 이 아니면 직접 입력 문구는 비운다. */
    public static void setWakeWordSelection(Context context, String id, String custom) {
        String normalizedCustom = WakeWordPresets.CUSTOM_ID.equals(id)
                ? WakeWordPresets.normalizeCustom(custom) : "";
        String safeId = WakeWordPresets.find(id) != null || WakeWordPresets.CUSTOM_ID.equals(id)
                ? id : WakeWordPresets.DEFAULT_ID;
        if (WakeWordPresets.CUSTOM_ID.equals(safeId) && normalizedCustom.isEmpty()) {
            safeId = WakeWordPresets.DEFAULT_ID;
        }
        get(context).edit()
                .putString("wake_word_id", safeId)
                .putString("wake_word_custom", normalizedCustom)
                .apply();
    }

    /** 화면·알림에 보여 줄 호출어 이름 (예: "헤이 루시", 직접 입력이면 입력한 영문). */
    public static String wakeWordLabel(Context context) {
        return WakeWordPresets.labelForSelection(wakeWordId(context), wakeWordCustom(context));
    }

    /** 현재 고른 호출어로 Vosk 에 넣을 문법 JSON. */
    public static String wakeWordGrammar(Context context) {
        return WakeWordPresets.grammarForSelection(wakeWordId(context), wakeWordCustom(context));
    }
}
