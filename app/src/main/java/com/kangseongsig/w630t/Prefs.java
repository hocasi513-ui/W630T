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
        return value;
    }

    public static void setSystemPrompt(Context context, String value) {
        get(context).edit().putString("system_prompt", value == null ? "" : value).apply();
    }

    public static String voice(Context context) {
        return get(context).getString("voice", "");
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
}
