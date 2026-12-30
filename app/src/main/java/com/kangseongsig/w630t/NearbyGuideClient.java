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
 * <p>1.0.5 — 무료 티어에서 "한 번도 안 썼는데 한도(HTTP 429)"가 나던 문제 수정:
 * <ul>
 *   <li>무료 모드({@code searchGrounding=false})는 Google 검색 연결 도구
 *       ({@code tools:[{"google_search":{}}]})를 보내지 않고 <b>도구 없는 일반 요청</b>으로 바로 보낸다.
 *       2026-12 현재 Gemini 3 모델은 무료 티어의 Google 검색 grounding 할당량이 없어(0),
 *       도구를 붙이면 첫 요청부터 429 RESOURCE_EXHAUSTED 가 난다.</li>
 *   <li>유료 모드({@code searchGrounding=true})만 검색 도구를 먼저 시도하고, 400(도구 미지원)뿐 아니라
 *       403·429(검색 도구 권한·한도)에서도 다른 모델로 넘어가기 전에 <b>같은 모델</b>에 도구 없이
 *       즉시 다시 시도한다. 검색 도구 자체가 막힌 것으로 보이면 다음 모델에서도 도구를 끈다.</li>
 *   <li>모델 순서를 2026-12 현재 무료 티어에서 동작하는 최신 후보(Flash-Lite 우선·일 500회)로 맞춘다.</li>
 *   <li>실패 메시지에 어느 단계(검색 도구 한도/모델 한도)·모델·HTTP 상태·API 응답 원문 핵심이
 *       짧고 알기 쉽게 함께 보이게 한다.</li>
 * </ul>
 *
 * <p>HTTP 는 {@link Transport} 로 주입하므로 단위 시험에서 가짜 전송으로 전체 흐름을 확인한다.
 */
public final class NearbyGuideClient {

    private static final String TAG = "NearbyGuide";

    public static final String BASE = "https://generativelanguage.googleapis.com";
    public static final String MODELS_ENDPOINT = BASE + "/v1beta/models/";

    /** 1.0.5 — 주변·길 안내 답은 짧다. Gemini 3 의 thinking 토큰까지 넉넉히 들어가게 4096 으로 둔다. */
    static final int MAX_OUTPUT_TOKENS = 4096;

    /** 1.0.5 — 무료 티어 기본 모델: Flash-Lite(무료 500 RPD·15 RPM, thinking 기본 MINIMAL). */
    static final String FREE_DEFAULT_MODEL = "gemini-3.5-flash-lite";

    /**
     * 1.0.5 — 2026-12-31 현재 무료 티어에서 동작하는 최신 모델부터 차례로 시도한다.
     * <ul>
     *   <li>{@code gemini-3.5-flash-lite}: 무료 500 RPD, 2.5 Flash 의 대체 모델(GA)</li>
     *   <li>{@code gemini-3.1-flash-lite}: 무료 500 RPD, 모델별 일일 한도가 따로 있어 두 번째 후보</li>
     *   <li>{@code gemini-3.8-flash}: 무료 20 RPD 이지만 품질이 높아 세 번째 후보</li>
     *   <li>{@code gemini-flash-latest}: 최신 Flash 별칭</li>
     *   <li>{@code gemini-2.5-flash-lite}: 옛 프로젝트용 레거시(신규 키는 404 → 자동으로 건너뜀)</li>
     * </ul>
     */
    static final String[] FALLBACK_MODELS = {
            FREE_DEFAULT_MODEL, "gemini-3.1-flash-lite", "gemini-3.8-flash",
            "gemini-flash-latest", "gemini-2.5-flash-lite",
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
     * 1.0.5 — 기본(무료 모드) 진입점: Google 검색 도구 없이 일반 요청으로 바로 보낸다.
     *
     * @param model 선택된 API 모드의 주 모델(없으면 기본 Flash 계열). 실패하면 후보를 차례로 시도한다.
     */
    public static Outcome ask(Transport transport, String apiKey, String model, double lat, double lon,
                              double accuracyMeters, String question) {
        return ask(transport, apiKey, model, lat, lon, accuracyMeters, question, false);
    }

    /**
     * 현재 좌표·질문을 Gemini 에 보내 주변 검색·길 안내 답을 받는다.
     *
     * @param searchGrounding true(유료 모드)면 Google 검색 연결 도구(google_search)를 먼저 시도하고,
     *                       400·403·429 로 거절되면 같은 모델에 도구 없이 즉시 다시 시도한다.
     *                        false(무료 모드 기본)면 검색 도구 없이 일반 요청으로 바로 보낸다.
     */
    public static Outcome ask(Transport transport, String apiKey, String model, double lat, double lon,
                              double accuracyMeters, String question, boolean searchGrounding) {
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
        boolean trySearchTool = searchGrounding;
        String lastError = null;
        String firstRateLimitError = null;
        int rateLimited = 0;
        int tried = 0;
        for (String candidate : models) {
            tried++;
            Attempt attempt = attempt(transport, key, candidate, prompt, trySearchTool);
            if (attempt.code < 0) {
                return Outcome.failure("Gemini에 연결하지 못했습니다: " + attempt.body);
            }
            String apiMessage = GeminiPhotoAsk.extractApiMessage(attempt.body);
            String apiCore = shortApiReason(apiMessage);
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
            if (attempt.toolQuotaBlocked) {
                // 검색 도구 자체가 막혔으니 다음 모델에서는 도구를 먼저 시도하지 않는다.
                trySearchTool = false;
            }
            if (code == 404 || (code == 400 && isModelMissing(attempt.body))) {
                lastError = "모델 " + candidate + " 사용 불가(HTTP " + code + ")." + withApiCore(apiCore);
                Log.i(TAG, lastError);
                continue;
            }
            if (code == 429) {
                String reason = "모델 한도(HTTP 429)";
                if (attempt.toolRejectReason != null) {
                    reason = attempt.toolRejectReason + " → 도구 없이 재시도도 " + reason;
                }
                lastError = "모델 " + candidate + " · " + reason + withApiCore(apiCore);
                rateLimited++;
                if (firstRateLimitError == null) {
                    firstRateLimitError = lastError;
                }
                Log.i(TAG, candidate + " rate limited (" + reason + "): " + apiCore);
                continue;
            }
            if (code == 500 || code == 503) {
                lastError = "모델 " + candidate + " · Gemini 서버가 일시적으로 응답하지 못했습니다 (HTTP "
                        + code + ")." + withApiCore(apiCore);
                Log.i(TAG, candidate + " server error " + code + ": " + apiCore);
                continue;
            }
            if (code == 401 || code == 403 || (code == 400 && looksLikeApiKeyError(apiMessage))) {
                String reason = attempt.toolRejectReason != null
                        ? attempt.toolRejectReason + " → 도구 없이 재시도도 거부(HTTP " + code + ")"
                        : "HTTP " + code;
                return Outcome.failure("API 키가 거절되었습니다. 설정의 키를 확인해 주세요 ("
                        + reason + ")." + withApiCore(apiCore));
            }
            return Outcome.failure("Gemini 오류 (HTTP " + code + ", 모델 " + candidate + ")."
                    + withApiCore(apiCore));
        }
        if (rateLimited > 0 && firstRateLimitError != null) {
            // 404·빈 답이 섞여 있어도 한도(429)가 있었으면 그 이유를 대표 오류로 보여 준다.
            lastError = firstRateLimitError;
            if (tried > 1) {
                lastError = "답을 찾지 못했습니다 (" + tried + "개 모델 모두 실패, 그중 "
                        + rateLimited + "개 한도 초과). " + lastError;
            }
            return Outcome.failure(lastError);
        }
        if (lastError == null) {
            return Outcome.failure("답을 찾지 못했습니다.");
        }
        if (tried > 1) {
            lastError = "답을 찾지 못했습니다 (" + tried + "개 모델 모두 실패). " + lastError;
        }
        return Outcome.failure(lastError);
    }

    // ---- 한 번의 모델 시도(검색 도구 → 400/403/429 면 도구 없이 폴백) ----

    static final class Attempt {
        final int code;
        final String body;
        final boolean usedTools;
        /** 도구 포함 요청이 거절돼 도구 없이 다시 시도했으면 그 사유(예: "검색 도구 한도(HTTP 429)"), 아니면 null. */
        final String toolRejectReason;
        /** 검색 도구 자체의 할당량·권한 때문에 막혀 다음 모델에서는 도구를 끄는 것이 좋은지. */
        final boolean toolQuotaBlocked;

        Attempt(int code, String body, boolean usedTools) {
            this(code, body, usedTools, null, false);
        }

        Attempt(int code, String body, boolean usedTools, String toolRejectReason,
                boolean toolQuotaBlocked) {
            this.code = code;
            this.body = body == null ? "" : body;
            this.usedTools = usedTools;
            this.toolRejectReason = toolRejectReason;
            this.toolQuotaBlocked = toolQuotaBlocked;
        }
    }

    static Attempt attempt(Transport transport, String key, String model, String prompt,
                           boolean trySearchTool) {
        JSONObject thinking = thinkingConfigFor(model);
        // 1.0.5 — 무료 모드(trySearchTool=false)면 검색 도구 없이 일반 요청 하나만 보낸다.
        Attempt first = post(transport, key, model, prompt, trySearchTool, thinking, trySearchTool);
        if (first.code == 400 && thinking != null && mentionsThinking(first.body)) {
            // thinking 설정을 거부하면 thinking 설정을 빼고 같은 모델을 한 번 더 시도한다.
            thinking = null;
            first = post(transport, key, model, prompt, trySearchTool, null, trySearchTool);
        }
        if (!trySearchTool || first.code == 200) {
            return first;
        }
        boolean toolUnsupported = first.code == 400 && isToolUnsupported(first.body);
        boolean toolDenied = first.code == 403;
        boolean rateLimited = first.code == 429;
        if (!toolUnsupported && !toolDenied && !rateLimited) {
            return first;
        }
        boolean searchQuota = rateLimited && mentionsSearchToolQuota(first.body);
        String rejectReason;
        if (rateLimited) {
            rejectReason = searchQuota ? "검색 도구 한도(HTTP 429)" : "도구 요청 한도(HTTP 429)";
        } else if (toolDenied) {
            rejectReason = "검색 도구 권한 거부(HTTP 403)";
        } else {
            rejectReason = "검색 도구 미지원(HTTP 400)";
        }
        // 1.0.5 — 다른 모델로 넘어가기 전에 같은 모델에 도구 없이 즉시 다시 시도한다.
        Attempt plain = post(transport, key, model, prompt, false, thinking, false);
        return new Attempt(plain.code, plain.body, false, rejectReason, searchQuota || toolDenied);
    }

    private static Attempt post(Transport transport, String key, String model, String prompt,
                                boolean withSearchTool, JSONObject thinkingConfig, boolean usedTools) {
        try {
            JSONObject body = buildBody(prompt, withSearchTool, thinkingConfig);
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

    static JSONObject buildBody(String prompt, boolean withSearchTool, JSONObject thinkingConfig)
            throws Exception {
        JSONObject textPart = new JSONObject().put("text", prompt);
        JSONObject content = new JSONObject()
                .put("role", "user")
                .put("parts", new JSONArray().put(textPart));
        JSONObject generationConfig = new JSONObject()
                .put("temperature", 0.2)
                .put("maxOutputTokens", MAX_OUTPUT_TOKENS);
        if (thinkingConfig != null && thinkingConfig.length() > 0) {
            generationConfig.put("thinkingConfig", thinkingConfig);
        }
        JSONObject body = new JSONObject()
                .put("contents", new JSONArray().put(content))
                .put("generationConfig", generationConfig);
        if (withSearchTool) {
            body.put("tools", new JSONArray().put(new JSONObject().put("google_search", new JSONObject())));
        }
        return body;
    }

    /** 옛 호출·시험 호환: disableThinking 이면 2.5 Flash 용 thinkingBudget 0 을 넣는다. */
    static JSONObject buildBody(String prompt, boolean withSearchTool, boolean disableThinking)
            throws Exception {
        JSONObject thinking = disableThinking ? new JSONObject().put("thinkingBudget", 0) : null;
        return buildBody(prompt, withSearchTool, thinking);
    }

    /**
     * 1.0.5 — 모델 세대에 맞는 thinking 설정.
     * <ul>
     *   <li>2.5 Flash 계열: {@code thinkingBudget: 0} (thinking 끄기)</li>
     *   <li>Gemini 3 Flash 계열(Flash-Lite 제외, flash-latest 별칭 포함): {@code thinkingLevel: "LOW"}
     *       — 3.8 Flash 의 기본 MEDIUM 보다 짧게 답하게 한다(MINIMAL 은 3.8 Flash 에서 400).</li>
     *   <li>Gemini 3 Flash-Lite: 기본이 MINIMAL 이라 따로 넣지 않는다.</li>
     * </ul>
     */
    static JSONObject thinkingConfigFor(String model) {
        String name = normalizeModel(model);
        if (name.isEmpty()) {
            return null;
        }
        try {
            if (name.contains("2.5-flash")) {
                return new JSONObject().put("thinkingBudget", 0);
            }
            if (name.contains("flash-lite")) {
                return null;
            }
            if (name.startsWith("gemini-3") || name.contains("flash-latest")) {
                return new JSONObject().put("thinkingLevel", "LOW");
            }
        } catch (Exception ignored) {
        }
        return null;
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

    /** 1.0.5 — 429 응답이 Google 검색 연결(grounding) 도구 할당량 때문인지. */
    static boolean mentionsSearchToolQuota(String raw) {
        String lower = lower(raw);
        return lower.contains("google_search") || lower.contains("google search")
                || lower.contains("grounding") || lower.contains("search_requests")
                || lower.contains("search requests") || lower.contains("search quota")
                || lower.contains("search tool");
    }

    /** 1.0.5 — API 오류 원문에서 사용자가 읽을 핵심만 짧게 남긴다(120자 제한, URL·안내 문장 제거). */
    static String shortApiReason(String apiMessage) {
        if (apiMessage == null) {
            return "";
        }
        String flat = apiMessage.replaceAll("\\s+", " ").trim();
        int more = flat.indexOf("For more information");
        if (more > 0) {
            flat = flat.substring(0, more).trim();
        }
        flat = flat.replaceAll("https?://\\S+", "").trim();
        if (flat.length() > 120) {
            flat = flat.substring(0, 119).trim() + "…";
        }
        return flat;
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

    private static String withApiCore(String apiCore) {
        return apiCore == null || apiCore.isEmpty() ? "" : " — " + apiCore;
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
