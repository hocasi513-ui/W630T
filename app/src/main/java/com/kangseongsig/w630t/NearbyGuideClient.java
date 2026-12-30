package com.kangseongsig.w630t;

import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * 1.0.4 — 현재 위치와 질문을 Gemini REST(generateContent)로 보내 주변 검색·길 안내 답을 받는다.
 *
 * <p>Google 검색 연결 도구({@code tools: [{"google_search": {}}]})를 먼저 시도하고,
 * 도구를 지원하지 않거나 거절당하면 도구 없이 같은 모델로 다시 보낸다(자동 폴백).
 * 모델이 없거나(404) 한도·혼잡(429/500/503)이면 다음 후보 모델로 넘어간다.
 *
 * <p>HTTP 는 {@link Transport} 로 주입하므로 단위 시험에서 가짜 전송으로 전체 흐름을 확인한다.
 */
public final class NearbyGuideClient {

    private static final String TAG = "NearbyGuide";

    public static final String BASE = "https://generativelanguage.googleapis.com";
    public static final String MODELS_ENDPOINT = BASE + "/v1beta/models/";

    /** 주변·길 안내 답은 짧아서 2048개면 thinking 토큰까지 넉넉하다. */
    static final int MAX_OUTPUT_TOKENS = 2048;

    /** 앞 모델이 없거나 실패할 때 차례로 시도할 검증된 모델. */
    static final String[] FALLBACK_MODELS = {
            "gemini-2.5-flash", "gemini-2.0-flash", "gemini-flash-latest",
    };

    /** Gemini 에 보내는 길 안내 지시문 앞머리(한국어). */
    static final String PROMPT_HEADER = "너는 한국어 길 안내·주변 검색 비서다.";

    private NearbyGuideClient() {
    }

    public interface Callback {
        void onAnswer(String text, boolean searchUsed);

        void onError(String message);
    }

    /** 한 번의 HTTP 결과. */
    public static final class HttpResult {
        public final int code;
        public final String body;

        public HttpResult(int code, String body) {
            this.code = code;
            this.body = body == null ? "" : body;
        }
    }

    /** Gemini REST 호출(시험에서 가짜 전송으로 갈아 끼운다). */
    public interface Transport {
        HttpResult post(String url, byte[] body) throws Exception;
    }

    /** 한 번의 질문 결과. 성공이면 answer·model 이, 실패면 error 가 채워진다. */
    public static final class Outcome {
        public final String answer;
        public final boolean searchUsed;
        public final String model;
        public final String error;

        private Outcome(String answer, boolean searchUsed, String model, String error) {
            this.answer = answer;
            this.searchUsed = searchUsed;
            this.model = model;
            this.error = error;
        }

        public static Outcome success(String model, String answer, boolean searchUsed) {
            return new Outcome(answer, searchUsed, model, null);
        }

        public static Outcome failure(String error) {
            return new Outcome(null, false, null, error);
        }

        public boolean isSuccess() {
            return answer != null;
        }
    }

    /**
     * 현재 좌표·질문을 Gemini 에 보내 주변 검색·길 안내 답을 받는다.
     *
     * @param model 선택된 API 모드의 주 모델(없으면 기본 Flash 계열). 실패하면 후보를 차례로 시도한다.
     */
    public static Outcome ask(Transport transport, String apiKey, String model, double lat, double lon,
                              double accuracyMeters, String question) {
        if (transport == null) {
            return Outcome.failure("Gemini에 연결하지 못했습니다.");
        }
        String key = apiKey == null ? "" : apiKey.trim();
        if (key.isEmpty()) {
            return Outcome.failure("Gemini API 키가 없습니다. 설정에서 키를 입력해 주세요.");
        }
        String q = question == null ? "" : question.trim();
        if (q.isEmpty()) {
            return Outcome.failure("질문이 비어 있습니다.");
        }
        String prompt = buildPrompt(lat, lon, accuracyMeters, q);
        List<String> models = modelsToTry(model);
        String lastError = null;
        int tried = 0;
        for (String candidate : models) {
            tried++;
            Attempt attempt = attempt(transport, key, candidate, prompt);
            if (attempt.code < 0) {
                return Outcome.failure("Gemini에 연결하지 못했습니다: " + attempt.body);
            }
            String apiMessage = GeminiPhotoAsk.extractApiMessage(attempt.body);
            int code = attempt.code;
            if (code == 200) {
                GeminiPhotoAsk.Completion completion = GeminiPhotoAsk.parseCompletion(attempt.body);
                if (!completion.blockReason.isEmpty()) {
                    return Outcome.failure("Gemini가 이 질문을 처리하지 않았습니다 ("
                            + completion.blockReason + ")");
                }
                String text = completion.text.trim();
                if (!text.isEmpty()) {
                    boolean searchUsed = attempt.usedTools
                            && attempt.body.contains("groundingMetadata");
                    return Outcome.success(candidate, text, searchUsed);
                }
                lastError = "모델 " + candidate + " 의 답변이 비어 있습니다."
                        + (completion.finishReason.isEmpty() ? "" : " (" + completion.finishReason + ")");
                Log.i(TAG, lastError);
                continue;
            }
            if (code == 404 || (code == 400 && isModelMissing(attempt.body))) {
                lastError = "모델 " + candidate + " 을 쓸 수 없습니다." + withApiMessage(apiMessage);
                Log.i(TAG, lastError);
                continue;
            }
            if (code == 429) {
                lastError = "Gemini 사용량 한도에 걸렸습니다 (HTTP 429)." + withApiMessage(apiMessage);
                continue;
            }
            if (code == 500 || code == 503) {
                lastError = "Gemini 서버가 일시적으로 응답하지 못했습니다 (HTTP " + code + ")."
                        + withApiMessage(apiMessage);
                continue;
            }
            if (code == 401 || code == 403 || (code == 400 && looksLikeApiKeyError(apiMessage))) {
                return Outcome.failure("API 키가 거절되었습니다. 설정의 키를 확인해 주세요 (HTTP "
                        + code + ")." + withApiMessage(apiMessage));
            }
            return Outcome.failure("Gemini 오류 (HTTP " + code + ")." + withApiMessage(apiMessage));
        }
        if (lastError == null) {
            return Outcome.failure("답을 찾지 못했습니다.");
        }
        if (tried > 1) {
            lastError = "답을 찾지 못했습니다 (" + tried + "개 모델 모두 실패). " + lastError;
        }
        return Outcome.failure(lastError);
    }

    // ---- 한 번의 모델 시도(검색 도구 → 도구 없이 폴백) ----

    static final class Attempt {
        final int code;
        final String body;
        final boolean usedTools;

        Attempt(int code, String body, boolean usedTools) {
            this.code = code;
            this.body = body == null ? "" : body;
            this.usedTools = usedTools;
        }
    }

    static Attempt attempt(Transport transport, String key, String model, String prompt) {
        boolean disableThinking = disablesThinking(model);
        Attempt result = post(transport, key, model, prompt, true, disableThinking, true);
        if (result.code == 400 && disableThinking && mentionsThinking(result.body)) {
            // thinking 설정을 거부하면 thinking 설정을 빼고 같은 모델을 한 번 더 시도한다.
            result = post(transport, key, model, prompt, true, false, true);
        }
        if (result.code == 400 && isToolUnsupported(result.body)) {
            // Google 검색 도구를 지원하지 않으면 도구 없이 일반 프롬프트로 자동 폴백한다.
            result = post(transport, key, model, prompt, false, disableThinking, false);
        }
        return result;
    }

    private static Attempt post(Transport transport, String key, String model, String prompt,
                                boolean withSearchTool, boolean disableThinking, boolean usedTools) {
        try {
            JSONObject body = buildBody(prompt, withSearchTool, disableThinking);
            HttpResult result = transport.post(generateUrl(key, model),
                    body.toString().getBytes("UTF-8"));
            if (result == null) {
                result = new HttpResult(0, "");
            }
            return new Attempt(result.code, result.body, usedTools);
        } catch (Exception e) {
            return new Attempt(-1, reason(e), usedTools);
        }
    }

    // ---- 요청 만들기 ----

    static String generateUrl(String apiKey, String model) {
        return MODELS_ENDPOINT + model + ":generateContent?key=" + apiKey;
    }

    /**
     * 현재 위치·질문을 넣은 한국어 지시문을 만든다.
     */
    static String buildPrompt(double lat, double lon, double accuracyMeters, String question) {
        StringBuilder builder = new StringBuilder();
        builder.append(PROMPT_HEADER).append("\n");
        builder.append("사용자의 현재 위치는 위도 ").append(formatCoordinate(lat))
                .append(", 경도 ").append(formatCoordinate(lon));
        if (accuracyMeters > 0) {
            builder.append(" (정확도 약 ±").append(Math.round(accuracyMeters)).append("m)");
        }
        builder.append(" 이다.\n");
        builder.append("사용자 질문: \"").append(question == null ? "" : question.trim()).append("\"\n\n");
        builder.append("규칙:\n");
        builder.append("1. 현재 위치를 기준으로 가장 가까운 곳이나 가는 길을 한국어로 간결하게(3~6문장) 답하라.\n");
        builder.append("2. 장소 이름, 주소, 대략적인 거리와 이동 시간(도보·차량)을 알 수 있으면 함께 알려 주라.\n");
        builder.append("3. 확인되지 않은 내용은 지어내지 말고, 영업시간·가격은 바뀔 수 있다고 짚어라.\n");
        builder.append("4. 여러 곳이면 줄바꿈으로 읽기 쉽게 정리하라.\n");
        builder.append("5. 위도·경도 숫자를 답에 길게 나열하지 말라.");
        return builder.toString();
    }

    static JSONObject buildBody(String prompt, boolean withSearchTool, boolean disableThinking)
            throws Exception {
        JSONObject textPart = new JSONObject().put("text", prompt);
        JSONObject content = new JSONObject()
                .put("role", "user")
                .put("parts", new JSONArray().put(textPart));
        JSONObject generationConfig = new JSONObject()
                .put("temperature", 0.2)
                .put("maxOutputTokens", MAX_OUTPUT_TOKENS);
        if (disableThinking) {
            generationConfig.put("thinkingConfig", new JSONObject().put("thinkingBudget", 0));
        }
        JSONObject body = new JSONObject()
                .put("contents", new JSONArray().put(content))
                .put("generationConfig", generationConfig);
        if (withSearchTool) {
            body.put("tools", new JSONArray().put(new JSONObject().put("google_search", new JSONObject())));
        }
        return body;
    }

    /** 200 응답 본문에서 답 텍스트만 꺼낸다. */
    public static String parseAnswer(String raw) {
        return GeminiPhotoAsk.parseCompletion(raw).text.trim();
    }

    static List<String> modelsToTry(String model) {
        List<String> out = new ArrayList<>();
        String primary = normalizeModel(model);
        if (!primary.isEmpty()) {
            out.add(primary);
        }
        for (String fallback : FALLBACK_MODELS) {
            if (!out.contains(fallback)) {
                out.add(fallback);
            }
        }
        return out;
    }

    static boolean disablesThinking(String model) {
        return model != null && model.contains("2.5-flash");
    }

    static boolean mentionsThinking(String raw) {
        return lower(raw).contains("thinking");
    }

    /** Google 검색 도구를 모르거나 지원하지 않는다는 400 오류인지. */
    static boolean isToolUnsupported(String raw) {
        String lower = lower(raw);
        if (lower.contains("google_search") || lower.contains("google search")) {
            return true;
        }
        return lower.contains("tool") && (lower.contains("not supported") || lower.contains("unsupported")
                || lower.contains("unknown name") || lower.contains("invalid"));
    }

    static boolean isModelMissing(String raw) {
        String lower = lower(raw);
        return lower.contains("not found") || lower.contains("not_found")
                || lower.contains("not supported") || lower.contains("does not exist");
    }

    static boolean looksLikeApiKeyError(String apiMessage) {
        String lower = lower(apiMessage);
        return lower.contains("api key") || lower.contains("api_key");
    }

    static String normalizeModel(String name) {
        String value = name == null ? "" : name.trim();
        if (value.startsWith("models/")) {
            value = value.substring("models/".length()).trim();
        }
        return value;
    }

    private static String formatCoordinate(double value) {
        return String.format(Locale.US, "%.5f", value);
    }

    private static String lower(String raw) {
        return raw == null ? "" : raw.toLowerCase(Locale.ROOT);
    }

    private static String reason(Exception e) {
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    }

    private static String withApiMessage(String apiMessage) {
        return apiMessage == null || apiMessage.isEmpty() ? "" : " — " + apiMessage;
    }

    /** Gemini REST 요청용 OkHttp 클라이언트(안경 핫스팟 모드에서는 5G/LTE 로 나간다). */
    public static OkHttpClient createHttpClient() {
        return CellularNetworkHelper.applyTo(new OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS))
                .build();
    }

    /** 실제 HTTP 는 OkHttp 로 보낸다. */
    public static final class OkHttpTransport implements Transport {
        private final OkHttpClient http;

        public OkHttpTransport(OkHttpClient http) {
            this.http = http;
        }

        @Override
        public HttpResult post(String url, byte[] body) throws Exception {
            Request request = new Request.Builder()
                    .url(url)
                    .post(RequestBody.create(body == null ? new byte[0] : body,
                            MediaType.parse("application/json; charset=utf-8")))
                    .build();
            try (Response response = http.newCall(request).execute()) {
                ResponseBody responseBody = response.body();
                String raw = responseBody != null ? responseBody.string() : "";
                return new HttpResult(response.code(), raw);
            }
        }
    }
}
