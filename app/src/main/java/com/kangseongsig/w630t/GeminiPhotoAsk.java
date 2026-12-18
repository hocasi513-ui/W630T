package com.kangseongsig.w630t;

import android.content.Context;
import android.util.Base64;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * 사진 한 장과 질문을 Gemini(일반 REST generateContent)에 보내 글로 답을 받는다.
 *
 * Live 대화가 꺼져 있을 때 쓰는 길이다(대화 중이면 사진을 Live 세션에 바로 넣는다).
 * 모델 이름은 기본 목록을 차례로 시도하고, 되는 것을 기억해 둔다.
 */
public final class GeminiPhotoAsk {

    private static final String TAG = "GeminiPhoto";

    public interface Callback {
        void onAnswer(String text);

        void onError(String message);
    }

    private static final String ENDPOINT =
            "https://generativelanguage.googleapis.com/v1beta/models/";

    private static final String[] DEFAULT_MODELS = {
            "gemini-2.5-flash", "gemini-flash-latest", "gemini-2.0-flash",
    };

    private GeminiPhotoAsk() {
    }

    /** 사진과 질문을 보내고 답을 콜백으로 받는다(백그라운드 스레드에서 실행). */
    public static void ask(final Context context, final byte[] jpeg, final String question,
                           final Callback callback) {
        final String apiKey = Prefs.apiKey(context);
        if (apiKey.isEmpty()) {
            callback.onError("Gemini API 키가 없습니다. 설정에서 키를 입력해 주세요.");
            return;
        }
        final List<String> models = new ArrayList<>();
        String remembered = Prefs.photoModel(context);
        if (remembered != null && !remembered.trim().isEmpty()) {
            models.add(remembered.trim());
        }
        for (String model : DEFAULT_MODELS) {
            if (!models.contains(model)) {
                models.add(model);
            }
        }

        Thread worker = new Thread(new Runnable() {
            @Override
            public void run() {
                OkHttpClient http = new OkHttpClient.Builder()
                        .connectTimeout(15, TimeUnit.SECONDS)
                        .readTimeout(60, TimeUnit.SECONDS)
                        .build();
                // API 키로 실제 쓸 수 있는 모델을 먼저 확인한다(모델 이름은 구글이 자주 바꿉다).
                for (String model : listModels(http, apiKey)) {
                    if (!models.contains(model)) {
                        models.add(0, model);
                    }
                }
                String lastError = null;
                for (String model : models) {
                    try {
                        String answer = request(http, apiKey, model, jpeg, question);
                        if (answer != null && !answer.trim().isEmpty()) {
                            Prefs.setPhotoModel(context, model);
                            callback.onAnswer(answer.trim());
                            return;
                        }
                        lastError = "빈 답변이 왔습니다.";
                    } catch (ModelUnavailable e) {
                        Log.i(TAG, "model " + model + " unavailable: " + e.getMessage());
                        lastError = e.getMessage();
                    } catch (Exception e) {
                        Log.w(TAG, "ask failed with " + model, e);
                        lastError = e.getMessage();
                        break;
                    }
                }
                callback.onError(lastError == null ? "Gemini에게 묻지 못했습니다." : lastError);
            }
        }, "gemini-photo");
        worker.start();
    }

    /**
     * 이 API 키로 generateContent 가 되는 모델 이름을 받아 온다(되는 것을 앞에 둔다).
     * 실패하면 빈 목록 — 그러면 기본 이름들을 그대로 시도한다.
     */
    private static List<String> listModels(OkHttpClient http, String apiKey) {
        List<String> usable = new ArrayList<>();
        List<String> others = new ArrayList<>();
        try {
            Request request = new Request.Builder()
                    .url(ENDPOINT + "?key=" + apiKey + "&pageSize=200")
                    .get()
                    .build();
            try (Response response = http.newCall(request).execute()) {
                if (!response.isSuccessful() || response.body() == null) {
                    return usable;
                }
                JSONObject root = new JSONObject(response.body().string());
                JSONArray list = root.optJSONArray("models");
                if (list == null) {
                    return usable;
                }
                for (int i = 0; i < list.length(); i++) {
                    JSONObject model = list.optJSONObject(i);
                    if (model == null) {
                        continue;
                    }
                    String name = model.optString("name", "");
                    if (name.startsWith("models/")) {
                        name = name.substring("models/".length());
                    }
                    if (name.isEmpty()) {
                        continue;
                    }
                    String lower = name.toLowerCase();
                    if (lower.contains("embedding") || lower.contains("imagen")
                            || lower.contains("veo") || lower.contains("tts")
                            || lower.contains("live") || lower.contains("aqa")) {
                        continue;
                    }
                    JSONArray methods = model.optJSONArray("supportedGenerationMethods");
                    boolean canGenerate = false;
                    if (methods != null) {
                        for (int m = 0; m < methods.length(); m++) {
                            if ("generateContent".equals(methods.optString(m))) {
                                canGenerate = true;
                            }
                        }
                    }
                    if (!canGenerate) {
                        continue;
                    }
                    if (lower.contains("flash")) {
                        usable.add(name);
                    } else {
                        others.add(name);
                    }
                }
            }
        } catch (Exception e) {
            Log.i(TAG, "model list unavailable: " + e.getMessage());
        }
        usable.addAll(others);
        return usable;
    }

    private static final class ModelUnavailable extends Exception {
        ModelUnavailable(String message) {
            super(message);
        }
    }

    private static String request(OkHttpClient http, String apiKey, String model, byte[] jpeg,
                                  String question) throws Exception {
        JSONObject text = new JSONObject().put("text", question);
        JSONObject inline = new JSONObject()
                .put("mimeType", "image/jpeg")
                .put("data", Base64.encodeToString(jpeg, Base64.NO_WRAP));
        JSONObject image = new JSONObject().put("inlineData", inline);
        JSONArray parts = new JSONArray().put(text).put(image);

        JSONObject generationConfig = new JSONObject()
                .put("temperature", 0.4)
                .put("maxOutputTokens", 800);

        JSONObject body = new JSONObject()
                .put("contents", new JSONArray().put(new JSONObject()
                        .put("role", "user")
                        .put("parts", parts)))
                .put("generationConfig", generationConfig);

        Request request = new Request.Builder()
                .url(ENDPOINT + model + ":generateContent?key=" + apiKey)
                .post(RequestBody.create(body.toString(),
                        MediaType.parse("application/json; charset=utf-8")))
                .build();

        try (Response response = http.newCall(request).execute()) {
            String raw = response.body() != null ? response.body().string() : "";
            if (response.code() == 404) {
                throw new ModelUnavailable("모델 " + model + " 을 쓸 수 없습니다.");
            }
            if (response.code() == 400 && raw.contains("not found")) {
                throw new ModelUnavailable("모델 " + model + " 을 쓸 수 없습니다.");
            }
            if (response.code() == 429) {
                throw new IllegalStateException("Gemini 사용량 한도에 걸렸습니다. 잠시 뒤 다시 시도해 주세요.");
            }
            if (response.code() == 403 || response.code() == 401) {
                throw new IllegalStateException("API 키가 거절되었습니다. 설정의 키를 확인해 주세요.");
            }
            if (!response.isSuccessful()) {
                throw new IllegalStateException("Gemini 오류 (HTTP " + response.code() + ")");
            }
            JSONObject root = new JSONObject(raw);
            JSONArray candidates = root.optJSONArray("candidates");
            if (candidates == null || candidates.length() == 0) {
                JSONObject feedback = root.optJSONObject("promptFeedback");
                if (feedback != null && feedback.optString("blockReason", "").length() > 0) {
                    throw new IllegalStateException(
                            "이 사진은 Gemini가 처리하지 않았습니다 (" + feedback.optString("blockReason") + ")");
                }
                return null;
            }
            JSONObject candidate = candidates.optJSONObject(0);
            if (candidate == null) {
                return null;
            }
            JSONObject content = candidate.optJSONObject("content");
            if (content == null) {
                return null;
            }
            JSONArray answerParts = content.optJSONArray("parts");
            if (answerParts == null) {
                return null;
            }
            StringBuilder builder = new StringBuilder();
            for (int i = 0; i < answerParts.length(); i++) {
                JSONObject part = answerParts.optJSONObject(i);
                if (part == null) {
                    continue;
                }
                String value = part.optString("text", "");
                if (!value.isEmpty()) {
                    builder.append(value);
                }
            }
            return builder.toString();
        }
    }
}
