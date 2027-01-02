package com.kangseongsig.w630t;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.HashSet;
import java.util.Set;

/**
 * 앱 설정 저장소. Gemini API 키는 기기 안의 SharedPreferences 에만 저장하고
 * 코드에 하드코딩하지 않는다.
 */
public final class Prefs {

    private static final String FILE_NAME = "w630t_prefs";

    /**
     * 0.7.4 — 기본 모델을 gemini-3.8-live 로 바꾼다.
     * gemini-live-1 은 서버가 붙어도 초기화 응답(setupComplete)이 25초를 넘기며 실패하는 일이 잦았다.
     */
    public static final String DEFAULT_MODEL = "gemini-3.8-live";
    /** 0.7.4 — 예전 기본값. 이 값이 저장되어 있으면 한 번 새 기본값으로 옮긴다. */
    public static final String LEGACY_MODEL = "gemini-live-1";
    /** 0.7.4 — 예전 모델로 연결이 실패했을 때 자동으로 다시 시도할 모델. */
    public static final String FALLBACK_MODEL = "gemini-3.8-live";
    /** 0.7.4 — 예전 기본 모델을 한 번만 새 기본값으로 옮기기 위한 표시. */
    private static final String KEY_MODEL_MIGRATED_074 = "model_migrated_074";
    /**
     * 0.7.7 — 예전 기본 성격 문구("너는 강성식 님의 AI 안경 비서 제니…")가 저장된 폰에서
     * 앞의 개인 이름·캐릭터 문장만 뗀 새 default_prompt 로 한 번만 바꾸기 위한 표시.
     * 이 처리를 마치면 다시는 저장된 AI 성격 문구를 건드리지 않는다.
     */
    private static final String KEY_PROMPT_TRIMMED_077 = "prompt_trimmed_077";
    /**
     * 0.9.6 — 저장된 AI 성격 문구에 한국어 고정 규칙("언어 규칙(최우선)…한국어로만")을
     * 한 번만 붙이기 위한 표시. 직접 쓴 문구는 지우지 않고 끝에 규칙만 덧붙인다.
     */
    private static final String KEY_PROMPT_KO_LOCK_096 = "prompt_ko_lock_096";
    /** 0.9.6 — 한국어 고정 규칙이 이미 들어 있는지 알아볼 문구. */
    static final String KOREAN_LOCK_MARKER = "언어 규칙(최우선)";
    static final String KOREAN_LOCK_ONLY = "한국어로만";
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

    /**
     * 지금 쓸 라이브 모델.
     * 0.7.4 — 예전 기본값(gemini-live-1)만 저장되어 있으면 한 번만 gemini-3.8-live 로 옮긴다.
     * 사용자가 직접 다른 모델을 골라 둔 경우(또는 옮긴 뒤 다시 gemini-live-1 을 고른 경우)는 그대로 둔다.
     */
    public static String model(Context context) {
        SharedPreferences prefs = get(context);
        String value = prefs.getString("model", DEFAULT_MODEL);
        if (value == null || value.trim().isEmpty()) {
            return DEFAULT_MODEL;
        }
        value = value.trim();
        if (LEGACY_MODEL.equals(value) && !prefs.getBoolean(KEY_MODEL_MIGRATED_074, false)) {
            prefs.edit()
                    .putString("model", DEFAULT_MODEL)
                    .putBoolean(KEY_MODEL_MIGRATED_074, true)
                    .apply();
            return DEFAULT_MODEL;
        }
        return value;
    }

    /** 0.7.4 — 예전 기본 모델을 새 기본값으로 옮기는 처리가 끝났는지(시험용으로도 쓴다). */
    public static boolean modelMigrated(Context context) {
        return get(context).getBoolean(KEY_MODEL_MIGRATED_074, false);
    }

    /**
     * 사용자가 설정 화면에서 고른 모델을 저장한다.
     * 0.7.4 — 직접 고른 값은 예전 기본값 마이그레이션 대상에서 뺀다(고른 대로 쓰게).
     */
    public static void setModel(Context context, String value) {
        String model = value == null ? DEFAULT_MODEL : value.trim();
        get(context).edit()
                .putString("model", model)
                .putBoolean(KEY_MODEL_MIGRATED_074, true)
                .apply();
    }

    /**
     * 0.7.7 — 설정의 AI 성격 문구. 저장값이 없거나 비어 있으면 개인 이름·캐릭터만 뗀
     * 기본 성격({@code default_prompt})을 쓴다.
     *
     * <p>예전 버전이 기본 성격("너는 강성식 님의 AI 안경 비서 제니…")을 그대로 저장해 둔 폰은
     * 처음 한 번만 새 {@code default_prompt} 로 바꿔 준다. 사용자가 직접 다른 내용을 써 둔 경우는
     * 그대로 둔다. 마이그레이션 여부는 prompt_trimmed_077 에 기록한다.
     */
    public static String systemPrompt(Context context) {
        SharedPreferences prefs = get(context);
        String value = prefs.getString("system_prompt", "");
        if (value == null) {
            value = "";
        }
        if (!prefs.getBoolean(KEY_PROMPT_TRIMMED_077, false)) {
            if (isLegacyPersonalPrompt(value)) {
                value = context.getString(R.string.default_prompt);
                prefs.edit()
                        .putString("system_prompt", value)
                        .putBoolean(KEY_PROMPT_TRIMMED_077, true)
                        .apply();
            } else {
                prefs.edit().putBoolean(KEY_PROMPT_TRIMMED_077, true).apply();
            }
        }
        if (value.trim().isEmpty()) {
            if (!prefs.getBoolean(KEY_PROMPT_KO_LOCK_096, false)) {
                prefs.edit().putBoolean(KEY_PROMPT_KO_LOCK_096, true).apply();
            }
            return context.getString(R.string.default_prompt);
        }
        // 0.9.6 — 예전 버전이 저장해 둔 문구(기본값이든 직접 쓴 문구든)에 한국어 고정 규칙을
        // 한 번만 덧붙인다. 이미 규칙이 들어 있으면 문구는 그대로 두고 표시만 남긴다.
        if (!prefs.getBoolean(KEY_PROMPT_KO_LOCK_096, false)) {
            SharedPreferences.Editor editor = prefs.edit();
            if (!hasKoreanLock(value)) {
                value = value.trim() + "\n\n" + context.getString(R.string.prompt_korean_lock);
                editor.putString("system_prompt", value);
            }
            editor.putBoolean(KEY_PROMPT_KO_LOCK_096, true).apply();
        }
        return value;
    }

    /** 0.9.6 — 저장된 문구에 한국어 고정 규칙이 이미 들어 있는지. */
    static boolean hasKoreanLock(String value) {
        if (value == null) {
            return false;
        }
        return value.contains(KOREAN_LOCK_MARKER) || value.contains(KOREAN_LOCK_ONLY);
    }

    /** 0.9.6 — 저장된 AI 성격 문구에 한국어 고정 규칙을 1회 붙이는 처리가 끝났는지. */
    public static boolean promptKoLockApplied(Context context) {
        return get(context).getBoolean(KEY_PROMPT_KO_LOCK_096, false);
    }

    /** 0.7.7 — 예전 기본 성격 문구처럼 개인 이름·캐릭터가 박혀 있는지. */
    private static boolean isLegacyPersonalPrompt(String value) {
        if (value == null) {
            return false;
        }
        return value.contains("강성식") || value.contains("제니");
    }

    /** 0.7.7 — 예전 개인 성격 문구를 뗀 문구로 바꾸는 처리(1회)가 끝났는지. */
    public static boolean promptTrimmed(Context context) {
        return get(context).getBoolean(KEY_PROMPT_TRIMMED_077, false);
    }

    public static void setSystemPrompt(Context context, String value) {
        // 사용자가 직접 적은 문구는 마이그레이션 대상이 아니다(적은 대로 유지).
        get(context).edit()
                .putString("system_prompt", value == null ? "" : value)
                .putBoolean(KEY_PROMPT_TRIMMED_077, true)
                .putBoolean(KEY_PROMPT_KO_LOCK_096, true)
                .apply();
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

    /**
     * 0.9.11 — 풀듀플렉스 선택 설정. 기본 false(에코 차단).
     * true 면 모델이 말하는 중에도 업링크를 열어 두어 말을 끊을 수 있게 하지만,
     * 오픈이어 안경(W630T·AG66)·폰 스피커에서는 AI 목소리가 마이크로 들어가 에코 반복이 생길 수 있다.
     */
    public static boolean fullDuplex(Context context) {
        return get(context).getBoolean("full_duplex", MicDiagnostics.FULL_DUPLEX_DEFAULT);
    }

    public static void setFullDuplex(Context context, boolean value) {
        get(context).edit().putBoolean("full_duplex", value).apply();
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

    /** 1.0.3 — 회의록 정리에 마지막으로 성공한 Gemini 모델. 비어 있으면 기본 목록을 쓴다. */
    public static String minutesModel(Context context) {
        String value = get(context).getString("minutes_model", "");
        return value == null ? "" : value.trim();
    }

    public static void setMinutesModel(Context context, String value) {
        get(context).edit().putString("minutes_model", value == null ? "" : value.trim()).apply();
    }

    /** 통역 화면에서 "폰 스피커로 강제"를 켜 두었는지. */
    public static boolean interpForceSpeaker(Context context) {
        return get(context).getBoolean("interp_force_speaker", false);
    }

    public static void setInterpForceSpeaker(Context context, boolean value) {
        get(context).edit().putBoolean("interp_force_speaker", value).apply();
    }

    /**
     * 0.7.6 — 통역 상대방 언어 선택(auto·en·ja·zh·es·vi). 기본은 자동 감지(auto).
     */
    public static String interpLanguage(Context context) {
        return InterpLanguage.normalize(get(context).getString("interp_language", InterpLanguage.AUTO));
    }

    public static void setInterpLanguage(Context context, String code) {
        get(context).edit().putString("interp_language", InterpLanguage.normalize(code)).apply();
    }

    /**
     * 1.0.6 — 🎧 이어폰 동시통역(듣기 전용) 켜기/끄기. 기본은 꺼짐(기존 대면 양방향 통역).
     * 통역 모드(preset 1)에서만 효력이 있고, 켜면 상대 말을 이어폰으로 실시간 동시통역한다.
     */
    public static boolean interpSimultaneous(Context context) {
        return get(context).getBoolean("interp_simultaneous", false);
    }

    public static void setInterpSimultaneous(Context context, boolean value) {
        get(context).edit().putBoolean("interp_simultaneous", value).apply();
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

    /**
     * 0.8.0 — 안경 카메라로 찍어 물어본 사진을 폰 갤러리(Pictures/AirVoiceAI)에도 저장한다.
     * 기본값 켜짐.
     */
    public static boolean saveGallery(Context context) {
        return get(context).getBoolean("save_gallery", true);
    }

    public static void setSaveGallery(Context context, boolean value) {
        get(context).edit().putBoolean("save_gallery", value).apply();
    }

    /**
     * 1.0.14 — 안경 물리 셔터 버튼(0x73) 알림을 보고 안경 메모리의 원본 사진을 세어 준다.
     * 1.0.15 — 저화질 BLE 썸네일은 갤러리에 저장하지 않고 "대기 N장" 카운트만 올린다. 기본값 켜짐.
     */
    public static boolean shutterAutoSave(Context context) {
        return get(context).getBoolean("shutter_auto_save", true);
    }

    public static void setShutterAutoSave(Context context, boolean value) {
        get(context).edit().putBoolean("shutter_auto_save", value).apply();
    }

    /**
     * 1.0.15 — 안경 메모리에 원본이 찍혔지만 아직 폰으로 가져오지 않은 사진 수("대기 N장").
     * 0x73 0x02(사진 준비) 알림이나 음성 "사진 찍어 줘" 촬영이 성공할 때마다 +1(1.0.16 — 0x12 제외),
     * 안경 Wi-Fi 가져오기·비우기가 성공하면 0으로 돌아간다.
     */
    public static int pendingOriginalPhotos(Context context) {
        return Math.max(0, get(context).getInt("pending_original_photos", 0));
    }

    public static void setPendingOriginalPhotos(Context context, int count) {
        get(context).edit().putInt("pending_original_photos", Math.max(0, count)).apply();
    }

    /** 원본 대기 수를 +1 하고 새 값을 돌려준다. */
    public static int addPendingOriginalPhoto(Context context) {
        int next = pendingOriginalPhotos(context) + 1;
        setPendingOriginalPhotos(context, next);
        return next;
    }

    /**
     * 0.8.0 — 안경 Wi-Fi 로 이미 가져와 갤러리에 저장한 파일 이름들.
     * 다음에 가져올 때 이 이름은 건너뛴다. 돌려주는 집합은 복사본이라 마음대로 고쳐도 저장되지 않는다.
     */
    public static Set<String> importedMedia(Context context) {
        Set<String> saved = get(context).getStringSet("wifi_imported_media", null);
        return saved == null ? new HashSet<String>() : new HashSet<>(saved);
    }

    /** 갤러리에 저장을 마친 파일 이름을 기록한다. */
    public static void markMediaImported(Context context, String name) {
        if (name == null || name.trim().isEmpty()) {
            return;
        }
        Set<String> saved = importedMedia(context);
        saved.add(name.trim());
        get(context).edit().putStringSet("wifi_imported_media", saved).apply();
    }

    /** 가져온 기록을 모두 지워 다음에 다시 전부 가져오게 한다. */
    public static void clearImportedMedia(Context context) {
        get(context).edit().remove("wifi_imported_media").apply();
    }

    /**
     * 0.8.2 — 안경 Wi-Fi 가져오기가 모두 성공한 뒤 안경 내부 메모리(사진·영상)를 비울지.
     * 실수로 원본을 잃지 않게 기본값 꺼짐.
     */
    public static boolean clearAfterImport(Context context) {
        return get(context).getBoolean("clear_after_import", false);
    }

    public static void setClearAfterImport(Context context, boolean value) {
        get(context).edit().putBoolean("clear_after_import", value).apply();
    }
}
