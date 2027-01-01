package com.kangseongsig.w630t;

import android.content.Context;
import android.util.Base64;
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

/**
 * 사진 한 장과 질문을 Gemini(일반 REST generateContent)에 보내 글로 답을 받는다.
 *
 * Live 대화가 꺼져 있을 때 쓰는 길이다(대화 중이면 사진을 Live 세션에 바로 넣는다).
 * 모델 이름은 기본 목록을 차례로 시도하고, 되는 것을 기억해 둔다.
 *
 * 0.8.6 — 수학 문제 사진처럼 답이 길어지는 질문에서 gemini-2.5-flash 가 자주 실패하던 문제 수정:
 * <ul>
 *   <li>maxOutputTokens 800 → 4096 (2.5-flash 의 thinking 토큰이 800 을 다 써 본문이 비던 문제)</li>
 *   <li>검증된 기본 모델 3개(gemini-2.5-flash → gemini-2.0-flash → gemini-flash-latest)를 항상
 *       listModels() 결과보다 앞에 둔다. listModels() 에서는 image·preview·exp·robotics·computer-use·
 *       tts·live·embedding·imagen·veo·aqa 모델을 걸러 안정 모델만 뒤에 붙인다.</li>
 *   <li>429/500/503 또는 빈 응답(MAX_TOKENS 로 잘려 내용이 비었을 때 포함)이면 다음 모델로 넘어가
 *       재시도하고, 최종 실패 때는 Gemini JSON 의 error.message 를 함께 보여 준다.</li>
 * </ul>
 *
 * 0.9.16 — 사진 답변 속도 개선: 모델 이름에 "2.5" 가 들어가면 generationConfig 에
 * {@code thinkingConfig: { thinkingBudget: 0 }} 을 넣어 thinking 토큰을 길게 쓰지 않게 한다.
 * 혹시 API 가 400 을 돌려주면 thinkingConfig 를 빼고 그 모델을 한 번만 다시 시도한다.
 */
public final class GeminiPhotoAsk {

    private static final String TAG = "GeminiPhoto";

    public interface Callback {
        void onAnswer(String text);

        void onError(String message);
    }

    private static final String ENDPOINT =
            "https://generativelanguage.googleapis.com/v1beta/models/";

    /** 0.8.6 — 검증된 기본 모델 순서. listModels() 결과보다 항상 앞선다. */
    static final String[] DEFAULT_MODELS = {
            "gemini-2.5-flash", "gemini-2.0-flash", "gemini-flash-latest",
    };

    /**
     * 0.8.6 — 800 이면 gemini-2.5-flash 의 thinking 토큰이 한도를 다 써 버려 parts 가 비고
     * "빈 답변이 왔습니다." 가 났다. thinking + 실제 답변이 함께 들어가도록 4096 으로 늘린다.
     */
    static final int MAX_OUTPUT_TOKENS = 4096;

    /**
     * 0.8.6 — listModels() 결과에서 제외할 실험/미리보기·전용 모델 이름 조각.
     * 사진 질문(generateContent)에 쓸 수 없거나 자주 바뀌어 실패하는 모델이다.
     */
    static final String[] UNSTABLE_KEYWORDS = {
            "image", "preview", "exp", "robotics", "computer-use", "tts", "live",
            "embedding", "imagen", "veo", "aqa",
    };

    private GeminiPhotoAsk() {
    }

    /** 사진과 질문을 보내고 답을 콜백으로 받는다(백그라운드 스레드에서 실행). */
    public static void ask(final Context context, final byte[] jpeg, final String question,
                           final Callback callback) {
        // 1.0.4 — 선택된 API 모드의 키·모델 규칙(전용 키 없으면 기존 기본 키 폴백, 기본 동작 동일).
        final String apiKey = ApiModePrefs.activeKey(context);
        if (apiKey.isEmpty()) {
            callback.onError("Gemini API 키가 없습니다. 설정에서 키를 입력해 주세요.");
            return;
        }
        final String remembered = ApiModePrefs.primaryModel(context, Prefs.photoModel(context));

        Thread worker = new Thread(new Runnable() {
            @Override
            public void run() {
                OkHttpClient http = createHttpClient();
                Outcome outcome = GeminiPhotoAsk.run(new OkHttpTransport(http), apiKey, remembered,
                        jpeg, question);
                if (outcome.answer != null) {
                    Prefs.setPhotoModel(context, outcome.model);
                    callback.onAnswer(outcome.answer);
                } else {
                    callback.onError(outcome.error);
                }
            }
        }, "gemini-photo");
        worker.start();
    }

    /**
     * 1.0.11 — 사진 없이 글 질문만 보내 답을 콜백으로 받는다(통역 화면의 한글 발음 표기용).
     * 키·모델 설정은 사진 질문과 같은 것을 쓰고, 실패는 그냥 오류로 알린다(부르는 쪽이 조용히 넘긴다).
     */
    public static void askText(final Context context, final String prompt, final Callback callback) {
        final String apiKey = ApiModePrefs.activeKey(context);
        if (apiKey.isEmpty()) {
            callback.onError("Gemini API 키가 없습니다. 설정에서 키를 입력해 주세요.");
            return;
        }
        final String remembered = ApiModePrefs.primaryModel(context, Prefs.photoModel(context));
        Thread worker = new Thread(new Runnable() {
            @Override
            public void run() {
                OkHttpClient http = createHttpClient();
                Outcome outcome = GeminiPhotoAsk.runText(new OkHttpTransport(http), apiKey,
                        remembered, prompt);
                if (outcome.answer != null) {
                    callback.onAnswer(outcome.answer);
                } else {
                    callback.onError(outcome.error);
                }
            }
        }, "gemini-text");
        worker.setDaemon(true);
        worker.start();
    }

    /**
     * 0.9.5 — Gemini REST 요청용 OkHttp 클라이언트. 안경 실시간 화면 AP 모드가 켜져 있으면
     * {@link CellularNetworkHelper} 가 캐시한 5G/LTE 네트워크의 소켓·DNS 로 나가고,
     * 셀룰러가 없으면 예전처럼 기본망으로 동작한다.
     */
    static OkHttpClient createHttpClient() {
        return CellularNetworkHelper.applyTo(new OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                // 0.8.6 — maxOutputTokens 를 4096 으로 늘려 답이 길어질 수 있어 읽기 여유를 둔다.
                .readTimeout(90, TimeUnit.SECONDS))
                .build();
    }

    // ---- 테스트 가능한 핵심(HTTP 는 Transport 로 주입) ----

    /** HTTP 한 번의 결과. 테스트에서 가짜 Transport 로 갈아 끼운다. */
    static final class HttpResult {
        final int code;
        final String body;

        HttpResult(int code, String body) {
            this.code = code;
            this.body = body == null ? "" : body;
        }
    }

    /** Gemini REST 호출 두 가지(GET 모델 목록, POST generateContent). */
    interface Transport {
        HttpResult get(String url) throws Exception;

        HttpResult post(String url, String body) throws Exception;
    }

    /** 한 번의 질문 시도 결과. 성공이면 answer·model, 실패면 error 가 채워진다. */
    static final class Outcome {
        final String answer;
        final String model;
        final String error;

        private Outcome(String answer, String model, String error) {
            this.answer = answer;
            this.model = model;
            this.error = error;
        }

        static Outcome success(String model, String answer) {
            return new Outcome(answer, model, null);
        }

        static Outcome failure(String error) {
            return new Outcome(null, null, error);
        }
    }

    /**
     * 모델 후보를 정하고 차례로 generateContent 를 시도한다.
     *
     * <ul>
     *   <li>404(모델 없음)·429·500·503·빈 응답(MAX_TOKENS 로 비었을 때 포함)은 다음 모델로 폴백</li>
     *   <li>401/403·잘못된 API 키·안전 차단·기타 4xx 는 모델을 바꿔도 같으므로 즉시 실패</li>
     *   <li>최종 실패 메시지에는 마지막 오류와 Gemini JSON 의 error.message 가 들어간다</li>
     * </ul>
     */
    static Outcome run(Transport transport, String apiKey, String remembered,
                       byte[] jpeg, String question) {
        final String ask = question;
        final byte[] photo = jpeg;
        return runWith(transport, apiKey, remembered, new BodyFactory() {
            @Override
            public JSONObject build(String model) throws Exception {
                return buildRequestBody(ask, photo, model);
            }
        }, "이 사진은 Gemini가 처리하지 않았습니다");
    }

    /**
     * 1.0.11 — 사진 없이 짧은 글 질문만 보내 답을 받는다(통역 화면의 한글 발음 표기용).
     * 모델 고르기·폴백 규칙은 사진 질문({@link #run})과 똑같이 쓴다.
     */
    static Outcome runText(Transport transport, String apiKey, String remembered, String prompt) {
        final String text = prompt;
        return runWith(transport, apiKey, remembered, new BodyFactory() {
            @Override
            public JSONObject build(String model) throws Exception {
                return buildTextRequestBody(text, model);
            }
        }, "이 내용은 Gemini가 처리하지 않았습니다");
    }

    /** 1.0.11 — 모델마다 요청 본문을 만드는 공장(사진 질문·글 질문 공용). */
    interface BodyFactory {
        JSONObject build(String model) throws Exception;
    }

    private static Outcome runWith(Transport transport, String apiKey, String remembered,
                                   BodyFactory bodyFactory, String blockedLabel) {
        List<String> listed = listModels(transport, apiKey);
        List<String> models = orderedModels(remembered, listed);
        String lastError = null;
        int tried = 0;
        for (String model : models) {
            tried++;
            // 0.9.16 — 2.5 모델은 thinkingConfig(thinkingBudget 0)를 넣어 답하기 전 thinking 에
            // 시간을 쓰지 않게 한다. API 가 400 을 돌려주면 thinkingConfig 를 빼고 한 번만 다시 시도한다.
            boolean thinkingBudget = disablesThinking(model);
            HttpResult result;
            try {
                result = transport.post(generateUrl(apiKey, model),
                        bodyFactory.build(model).toString());
            } catch (Exception e) {
                // 연결 자체가 안 되면 다른 모델도 같으므로 바로 알린다.
                String reason = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                Log.w(TAG, "ask failed with " + model, e);
                return Outcome.failure("Gemini에 연결하지 못했습니다: " + reason);
            }
            if (result == null) {
                result = new HttpResult(0, "");
            }
            if (result.code == 400 && thinkingBudget) {
                Log.i(TAG, "model " + model + " rejected thinkingConfig (HTTP 400) — retrying without it");
                try {
                    result = transport.post(generateUrl(apiKey, model),
                            bodyFactory.build(null).toString());
                } catch (Exception e) {
                    String reason = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                    Log.w(TAG, "ask retry failed with " + model, e);
                    return Outcome.failure("Gemini에 연결하지 못했습니다: " + reason);
                }
                if (result == null) {
                    result = new HttpResult(0, "");
                }
            }
            String apiMessage = extractApiMessage(result.body);
            int code = result.code;
            if (code == 200) {
                Completion completion = parseCompletion(result.body);
                if (!completion.blockReason.isEmpty()) {
                    return Outcome.failure(blockedLabel + " (" + completion.blockReason + ")");
                }
                String text = completion.text.trim();
                if (!text.isEmpty()) {
                    if ("MAX_TOKENS".equalsIgnoreCase(completion.finishReason)) {
                        Log.i(TAG, "answer from " + model + " truncated at MAX_TOKENS");
                    }
                    return Outcome.success(model, text);
                }
                if ("MAX_TOKENS".equalsIgnoreCase(completion.finishReason)) {
                    // 0.8.6 — thinking 토큰이 한도를 채워 본문이 비었다. 다음 모델로 폴백.
                    lastError = "모델 " + model + " 답변이 길이 한도(MAX_TOKENS)에서 잘려 내용이 비었습니다. "
                            + "잠시 뒤 다시 시도해 주세요.";
                } else {
                    lastError = "모델 " + model + " 빈 답변이 왔습니다."
                            + (completion.finishReason.isEmpty()
                            ? "" : " (" + completion.finishReason + ")");
                }
                Log.i(TAG, lastError);
                continue;
            }
            if (code == 404 || (code == 400 && isModelMissing(result.body))) {
                lastError = "모델 " + model + " 을 쓸 수 없습니다." + withApiMessage(apiMessage);
                Log.i(TAG, lastError);
                continue;
            }
            if (code == 429) {
                lastError = "Gemini 사용량 한도에 걸렸습니다 (HTTP 429)." + withApiMessage(apiMessage);
                Log.i(TAG, "model " + model + " rate limited: " + apiMessage);
                continue;
            }
            if (code == 500 || code == 503) {
                lastError = "Gemini 서버가 일시적으로 응답하지 못했습니다 (HTTP " + code + ")."
                        + withApiMessage(apiMessage);
                Log.i(TAG, "model " + model + " server error " + code + ": " + apiMessage);
                continue;
            }
            if (code == 401 || code == 403 || (code == 400 && looksLikeApiKeyError(apiMessage))) {
                return Outcome.failure("API 키가 거절되었습니다. 설정의 키를 확인해 주세요 (HTTP " + code + ")."
                        + withApiMessage(apiMessage));
            }
            return Outcome.failure("Gemini 오류 (HTTP " + code + ")." + withApiMessage(apiMessage));
        }
        if (lastError == null) {
            return Outcome.failure("Gemini에게 묻지 못했습니다.");
        }
        if (tried > 1) {
            lastError = "Gemini에게 묻지 못했습니다 (" + tried + "개 모델 모두 실패). " + lastError;
        }
        return Outcome.failure(lastError);
    }

    static String generateUrl(String apiKey, String model) {
        return ENDPOINT + model + ":generateContent?key=" + apiKey;
    }

    /**
     * 시도할 모델 후보 순서.
     *
     * <ol>
     *   <li>마지막으로 성공한 기억 모델이 <b>안정 모델</b>이면 맨 앞에 둔다.</li>
     *   <li>검증된 기본 목록(gemini-2.5-flash → gemini-2.0-flash → gemini-flash-latest)을 그 뒤에 둔다.</li>
     *   <li>기억 모델이 실험/미리보기 모델이면 기본 목록을 먼저 두고 그 뒤에 둔다.</li>
     *   <li>listModels() 로 받은 안정 모델은 중복을 빼고 맨 뒤에 추가한다.</li>
     * </ol>
     */
    static List<String> orderedModels(String remembered, List<String> listed) {
        String rem = normalizeModelName(remembered);
        List<String> out = new ArrayList<>();
        if (!rem.isEmpty() && isStableModel(rem)) {
            out.add(rem);
        }
        for (String model : DEFAULT_MODELS) {
            if (!out.contains(model)) {
                out.add(model);
            }
        }
        if (!rem.isEmpty() && !out.contains(rem)) {
            // 실험용/미리보기 기억 모델은 기본 목록 뒤에 둔다(기본 목록 우선).
            out.add(rem);
        }
        if (listed != null) {
            for (String model : listed) {
                String name = normalizeModelName(model);
                if (name.isEmpty() || !isStableModel(name)) {
                    continue;
                }
                if (!out.contains(name)) {
                    out.add(name);
                }
            }
        }
        return out;
    }

    static String normalizeModelName(String name) {
        if (name == null) {
            return "";
        }
        String value = name.trim();
        if (value.startsWith("models/")) {
            value = value.substring("models/".length()).trim();
        }
        return value;
    }

    /** 0.8.6 — image·preview·exp·robotics·computer-use·tts·live·embedding·imagen·veo·aqa 가 없으면 안정 모델. */
    static boolean isStableModel(String name) {
        String lower = normalizeModelName(name).toLowerCase(Locale.ROOT);
        if (lower.isEmpty()) {
            return false;
        }
        for (String keyword : UNSTABLE_KEYWORDS) {
            if (lower.contains(keyword)) {
                return false;
            }
        }
        return true;
    }

    /**
     * 이 API 키로 generateContent 가 되는 모델 이름을 받아 온다(flash 를 앞에, 나머지를 뒤에).
     * 실패하면 빈 목록 — 그러면 기본 이름들을 그대로 시도한다.
     * 0.8.6 — 안정 모델만 남긴다(실험/미리보기·전용 모델 제외).
     */
    static List<String> listModels(Transport transport, String apiKey) {
        List<String> flash = new ArrayList<>();
        List<String> others = new ArrayList<>();
        try {
            HttpResult result = transport.get(ENDPOINT + "?key=" + apiKey + "&pageSize=200");
            if (result == null || result.code < 200 || result.code >= 300) {
                return new ArrayList<>();
            }
            JSONObject root = new JSONObject(result.body);
            JSONArray list = root.optJSONArray("models");
            if (list == null) {
                return new ArrayList<>();
            }
            for (int i = 0; i < list.length(); i++) {
                JSONObject model = list.optJSONObject(i);
                if (model == null) {
                    continue;
                }
                String name = normalizeModelName(model.optString("name", ""));
                if (name.isEmpty() || !isStableModel(name)) {
                    continue;
                }
                JSONArray methods = model.optJSONArray("supportedGenerationMethods");
                boolean canGenerate = false;
                if (methods != null) {
                    for (int m = 0; m < methods.length(); m++) {
                        if ("generateContent".equals(methods.optString(m))) {
                            canGenerate = true;
                            break;
                        }
                    }
                }
                if (!canGenerate) {
                    continue;
                }
                if (name.toLowerCase(Locale.ROOT).contains("flash")) {
                    flash.add(name);
                } else {
                    others.add(name);
                }
            }
        } catch (Exception e) {
            Log.i(TAG, "model list unavailable: " + e.getMessage());
            return new ArrayList<>();
        }
        flash.addAll(others);
        return flash;
    }

    /** 사진과 질문으로 generateContent 요청 본문(JSON)을 만든다. maxOutputTokens 는 4096. */
    static JSONObject buildRequestBody(String question, byte[] jpeg) throws Exception {
        return buildRequestBody(question, jpeg, null);
    }

    /**
     * 0.9.16 — [model] 이름에 "2.5" 가 들어가면 generationConfig 에
     * {@code thinkingConfig: { thinkingBudget: 0 }} 을 넣어 thinking 토큰을 끈다.
     * null 이나 다른 모델이면 넣지 않는다.
     */
    static JSONObject buildRequestBody(String question, byte[] jpeg, String model) throws Exception {
        JSONObject text = new JSONObject().put("text", question);
        JSONObject inline = new JSONObject()
                .put("mimeType", "image/jpeg")
                .put("data", Base64.encodeToString(jpeg, Base64.NO_WRAP));
        JSONObject image = new JSONObject().put("inlineData", inline);
        JSONArray parts = new JSONArray().put(text).put(image);

        JSONObject generationConfig = new JSONObject()
                .put("temperature", 0.4)
                .put("maxOutputTokens", MAX_OUTPUT_TOKENS);
        if (disablesThinking(model)) {
            generationConfig.put("thinkingConfig", new JSONObject().put("thinkingBudget", 0));
        }

        return new JSONObject()
                .put("contents", new JSONArray().put(new JSONObject()
                        .put("role", "user")
                        .put("parts", parts)))
                .put("generationConfig", generationConfig);
    }

    /**
     * 1.0.11 — 사진 없이 글 질문만 담은 generateContent 요청 본문.
     * 답이 아주 짧아도 되므로 maxOutputTokens 는 200 으로 둔다(발음 한 줄).
     */
    static JSONObject buildTextRequestBody(String prompt, String model) throws Exception {
        JSONObject text = new JSONObject().put("text", prompt == null ? "" : prompt);
        JSONArray parts = new JSONArray().put(text);
        JSONObject generationConfig = new JSONObject()
                .put("temperature", 0.2)
                .put("maxOutputTokens", 200);
        if (disablesThinking(model)) {
            generationConfig.put("thinkingConfig", new JSONObject().put("thinkingBudget", 0));
        }
        return new JSONObject()
                .put("contents", new JSONArray().put(new JSONObject()
                        .put("role", "user")
                        .put("parts", parts)))
                .put("generationConfig", generationConfig);
    }

    /** 0.9.16 — 모델 이름에 "2.5" 가 포함되면 thinkingBudget 0 으로 thinking 을 끈다. */
    static boolean disablesThinking(String model) {
        return model != null && normalizeModelName(model).contains("2.5");
    }

    /** generateContent 200 응답의 해석 결과. */
    static final class Completion {
        final String text;
        final String finishReason;
        final String blockReason;

        Completion(String text, String finishReason, String blockReason) {
            this.text = text == null ? "" : text;
            this.finishReason = finishReason == null ? "" : finishReason;
            this.blockReason = blockReason == null ? "" : blockReason;
        }
    }

    /**
     * 200 응답 본문에서 답 텍스트·finishReason·차단 사유를 꺼낸다.
     * thinking 요약(part.thought=true)은 답이 아니므로 건너뛴다.
     */
    static Completion parseCompletion(String raw) {
        String text = "";
        String finishReason = "";
        String blockReason = "";
        try {
            JSONObject root = new JSONObject(raw == null ? "" : raw);
            JSONArray candidates = root.optJSONArray("candidates");
            if (candidates == null || candidates.length() == 0) {
                JSONObject feedback = root.optJSONObject("promptFeedback");
                if (feedback != null) {
                    blockReason = feedback.optString("blockReason", "");
                }
                return new Completion("", "", blockReason);
            }
            JSONObject candidate = candidates.optJSONObject(0);
            if (candidate == null) {
                return new Completion("", "", "");
            }
            finishReason = candidate.optString("finishReason", "");
            JSONObject content = candidate.optJSONObject("content");
            JSONArray parts = content == null ? null : content.optJSONArray("parts");
            if (parts != null) {
                StringBuilder builder = new StringBuilder();
                for (int i = 0; i < parts.length(); i++) {
                    JSONObject part = parts.optJSONObject(i);
                    if (part == null || part.optBoolean("thought", false)) {
                        continue;
                    }
                    String value = part.optString("text", "");
                    if (!value.isEmpty()) {
                        builder.append(value);
                    }
                }
                text = builder.toString();
            }
        } catch (Exception e) {
            Log.i(TAG, "response parse failed: " + e.getMessage());
        }
        return new Completion(text, finishReason, blockReason);
    }

    /** Gemini 오류 JSON 의 {@code error.message} (없으면 빈 문자열). */
    static String extractApiMessage(String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        try {
            JSONObject root = new JSONObject(trimmed);
            JSONObject error = root.optJSONObject("error");
            if (error != null) {
                String message = error.optString("message", "").trim();
                if (!message.isEmpty()) {
                    return message;
                }
            }
            return "";
        } catch (Exception ignored) {
            // JSON 이 아니면 HTML 오류 페이지가 아닐 때만 짧게 보여 준다.
        }
        if (trimmed.startsWith("<")) {
            return "";
        }
        return trimmed.length() > 160 ? trimmed.substring(0, 160) : trimmed;
    }

    private static String withApiMessage(String apiMessage) {
        return apiMessage == null || apiMessage.isEmpty() ? "" : " — " + apiMessage;
    }

    private static boolean isModelMissing(String raw) {
        String lower = raw == null ? "" : raw.toLowerCase(Locale.ROOT);
        return lower.contains("not found") || lower.contains("not_found")
                || lower.contains("not supported");
    }

    private static boolean looksLikeApiKeyError(String apiMessage) {
        String lower = apiMessage == null ? "" : apiMessage.toLowerCase(Locale.ROOT);
        return lower.contains("api key") || lower.contains("api_key");
    }

    /** 실제 HTTP 는 OkHttp 로 보낸다. */
    private static final class OkHttpTransport implements Transport {
        private final OkHttpClient http;

        OkHttpTransport(OkHttpClient http) {
            this.http = http;
        }

        @Override
        public HttpResult get(String url) throws Exception {
            Request request = new Request.Builder().url(url).get().build();
            try (Response response = http.newCall(request).execute()) {
                String raw = response.body() != null ? response.body().string() : "";
                return new HttpResult(response.code(), raw);
            }
        }

        @Override
        public HttpResult post(String url, String body) throws Exception {
            Request request = new Request.Builder()
                    .url(url)
                    .post(RequestBody.create(body,
                            MediaType.parse("application/json; charset=utf-8")))
                    .build();
            try (Response response = http.newCall(request).execute()) {
                String raw = response.body() != null ? response.body().string() : "";
                return new HttpResult(response.code(), raw);
            }
        }
    }
}
