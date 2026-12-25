package com.kangseongsig.w630t;

import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * 1.0.3 — 회의 녹음 오디오를 Gemini API 로 보내 회의록(① 핵심 요약 ② 주요 결정 사항
 * ③ 할 일 ④ 전체 내용 정리)을 만든다.
 *
 * <p>긴 녹음도 한 번에 정리할 수 있게 <b>Gemini Files API(resumable upload)</b> 로 오디오를
 * 올린 뒤, 돌려받은 fileUri 를 generateContent 에 넣는다. 정리가 끝나면 올린 파일은 지운다.
 *
 * <p>HTTP 는 {@link Transport} 로 주입하므로 단위 시험에서 가짜 전송으로 전체 흐름을 확인한다.
 */
public final class MeetingMinutesClient {

    private static final String TAG = "MeetingMinutes";

    public static final String BASE = "https://generativelanguage.googleapis.com";
    public static final String UPLOAD_ENDPOINT = BASE + "/upload/v1beta/files";
    public static final String MODELS_ENDPOINT = BASE + "/v1beta/models/";

    /** 검증된 기본 모델 순서. 앞의 모델이 404·429·5xx·빈 답이면 다음 모델로 넘어간다. */
    static final String[] DEFAULT_MODELS = {
            "gemini-2.5-flash", "gemini-2.0-flash", "gemini-flash-latest",
    };

    /** 회의록은 길어질 수 있어 넉넉히 잡는다(2.5-flash thinking 토큰 포함). */
    static final int MAX_OUTPUT_TOKENS = 16384;

    /** .m4a(AAC, MPEG-4 컨테이너)의 MIME 형식. */
    public static final String AUDIO_MIME = "audio/mp4";

    /** Files API 상태가 PROCESSING 이면 이 간격으로 확인한다(시험에서는 0 으로 둔다). */
    static long pollIntervalMs = 1000L;
    static int maxPollAttempts = 20;

    /** Gemini 에게 보내는 회의록 정리 지시문(한국어). */
    static final String MINUTES_PROMPT =
            "너는 한국어 회의록 작성 비서다. 첨부한 회의 녹음 오디오를 처음부터 끝까지 듣고 "
                    + "아래 네 항목으로 정리해 **오직 JSON 객체 하나만** 출력하라. "
                    + "코드 블록(```)이나 다른 설명은 쓰지 마라.\n"
                    + "{\"summary\":\"...\",\"decisions\":[\"...\"],\"action_items\":[\"...\"],\"full_notes\":\"...\"}\n"
                    + "1. summary — 회의 전체를 3~6문장으로 핵심 요약.\n"
                    + "2. decisions — 회의에서 결정·합의된 사항을 항목별 문자열 배열로. 없으면 [].\n"
                    + "3. action_items — 해야 할 일을 \"담당자: 할 일 (기한)\" 형식의 문자열 배열로. "
                    + "담당자가 분명하지 않으면 \"미정\". 없으면 [].\n"
                    + "4. full_notes — 발언 흐름을 시간 순서대로 자세히 정리. 주제별 소제목과 불릿을 써도 된다.\n"
                    + "모든 내용은 한국어로 쓰고, 녹음에 없는 내용은 지어내지 마라. "
                    + "같은 말을 여러 번 반복하지 말고 들리지 않는 부분은 '불분명'으로 적어라.";

    private MeetingMinutesClient() {
    }

    public interface Callback {
        void onMinutes(MeetingMinutes minutes, String model);

        void onError(String message);
    }

    /** Gemini REST 요청용 OkHttp 클라이언트(안경 핫스팟 모드에서는 5G/LTE 로 나간다). */
    public static OkHttpClient createHttpClient() {
        return CellularNetworkHelper.applyTo(new OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .writeTimeout(120, TimeUnit.SECONDS)
                .readTimeout(300, TimeUnit.SECONDS))
                .build();
    }

    // ---- 테스트 가능한 핵심(HTTP 는 Transport 로 주입) ----

    /** HTTP 한 번의 결과(응답 헤더 이름은 대소문자를 구분하지 않는다). */
    public static final class HttpResult {
        public final int code;
        public final String body;
        public final Map<String, String> headers;

        public HttpResult(int code, String body) {
            this(code, body, null);
        }

        public HttpResult(int code, String body, Map<String, String> headers) {
            this.code = code;
            this.body = body == null ? "" : body;
            Map<String, String> copy = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            if (headers != null) {
                copy.putAll(headers);
            }
            this.headers = copy;
        }

        public String header(String name) {
            String value = headers.get(name);
            return value == null ? "" : value;
        }
    }

    /** Gemini REST 호출(업로드·조회·생성·삭제). 시험에서 가짜 전송으로 갈아 끼운다. */
    public interface Transport {
        HttpResult post(String url, Map<String, String> headers, byte[] body, String contentType)
                throws Exception;

        HttpResult get(String url, Map<String, String> headers) throws Exception;

        HttpResult delete(String url, Map<String, String> headers) throws Exception;
    }

    /** 한 번의 회의록 정리 결과. 성공이면 minutes·model, 실패면 error 가 채워진다. */
    public static final class Outcome {
        public final MeetingMinutes minutes;
        public final String model;
        public final String error;

        private Outcome(MeetingMinutes minutes, String model, String error) {
            this.minutes = minutes;
            this.model = model;
            this.error = error;
        }

        public static Outcome success(String model, MeetingMinutes minutes) {
            return new Outcome(minutes, model, null);
        }

        public static Outcome failure(String error) {
            return new Outcome(null, null, error);
        }

        public boolean isSuccess() {
            return minutes != null;
        }
    }

    /**
     * 오디오를 Files API 로 올린 뒤 모델 후보를 차례로 시도해 회의록을 만든다.
     *
     * <ul>
     *   <li>오디오 업로드 실패는 바로 실패로 알린다.</li>
     *   <li>404(모델 없음)·429·500·503·빈 답(MAX_TOKENS 포함)은 다음 모델로 폴백한다.</li>
     *   <li>401/403·API 키 오류·안전 차단은 모델을 바꿔도 같으므로 바로 실패한다.</li>
     * </ul>
     */
    public static Outcome summarize(Transport transport, String apiKey, byte[] audio,
                                    String mimeType, String displayName, String remembered) {
        if (apiKey == null || apiKey.trim().isEmpty()) {
            return Outcome.failure("Gemini API 키가 없습니다. 설정에서 키를 입력해 주세요.");
        }
        if (audio == null || audio.length == 0) {
            return Outcome.failure("녹음 파일이 비어 있어 회의록을 만들 수 없습니다.");
        }
        String mime = (mimeType == null || mimeType.trim().isEmpty()) ? AUDIO_MIME : mimeType;
        String name = (displayName == null || displayName.trim().isEmpty()) ? "meeting.m4a" : displayName;

        Uploaded uploaded = upload(transport, apiKey.trim(), audio, mime, name);
        if (uploaded.error != null) {
            return Outcome.failure(uploaded.error);
        }
        try {
            return generate(transport, apiKey.trim(), uploaded, mime, remembered);
        } finally {
            deleteUpload(transport, apiKey.trim(), uploaded.name);
        }
    }

    // ---- 1) Files API 업로드 ----

    static final class Uploaded {
        final String name;
        final String uri;
        final String error;

        private Uploaded(String name, String uri, String error) {
            this.name = name;
            this.uri = uri;
            this.error = error;
        }

        static Uploaded ok(String name, String uri) {
            return new Uploaded(name, uri, null);
        }

        static Uploaded failure(String error) {
            return new Uploaded(null, null, error);
        }
    }

    /** resumable upload: start(메타데이터) → upload+finalize(오디오) → PROCESSING 이면 ACTIVE 까지 조회. */
    static Uploaded upload(Transport transport, String apiKey, byte[] audio, String mimeType,
                           String displayName) {
        Map<String, String> startHeaders = new HashMap<>();
        startHeaders.put("X-Goog-Upload-Protocol", "resumable");
        startHeaders.put("X-Goog-Upload-Command", "start");
        startHeaders.put("X-Goog-Upload-Header-Content-Length", String.valueOf(audio.length));
        startHeaders.put("X-Goog-Upload-Header-Content-Type", mimeType);
        HttpResult start;
        try {
            JSONObject meta = new JSONObject().put("file",
                    new JSONObject().put("display_name", displayName));
            start = transport.post(UPLOAD_ENDPOINT + "?key=" + apiKey, startHeaders,
                    meta.toString().getBytes("UTF-8"), "application/json");
        } catch (Exception e) {
            return Uploaded.failure("Gemini에 연결하지 못했습니다: " + reason(e));
        }
        if (start == null) {
            start = new HttpResult(0, "");
        }
        if (start.code < 200 || start.code >= 300) {
            return Uploaded.failure("녹음 업로드에 실패했습니다 (HTTP " + start.code + ")."
                    + withApiMessage(GeminiPhotoAsk.extractApiMessage(start.body)));
        }
        String uploadUrl = start.header("X-Goog-Upload-URL");
        if (uploadUrl.isEmpty()) {
            return Uploaded.failure("녹음 업로드 주소를 받지 못했습니다.");
        }

        HttpResult upload;
        try {
            Map<String, String> uploadHeaders = new HashMap<>();
            uploadHeaders.put("X-Goog-Upload-Offset", "0");
            uploadHeaders.put("X-Goog-Upload-Command", "upload, finalize");
            upload = transport.post(uploadUrl, uploadHeaders, audio, mimeType);
        } catch (Exception e) {
            return Uploaded.failure("녹음 업로드 중 연결이 끊겼습니다: " + reason(e));
        }
        if (upload == null) {
            upload = new HttpResult(0, "");
        }
        if (upload.code < 200 || upload.code >= 300) {
            return Uploaded.failure("녹음 업로드에 실패했습니다 (HTTP " + upload.code + ")."
                    + withApiMessage(GeminiPhotoAsk.extractApiMessage(upload.body)));
        }
        JSONObject file = parseFile(upload.body);
        if (file == null) {
            return Uploaded.failure("녹음 업로드 응답을 해석하지 못했습니다.");
        }
        String fileUri = file.optString("uri", "");
        String fileName = file.optString("name", "");
        String state = file.optString("state", "ACTIVE");
        int attempts = 0;
        while ("PROCESSING".equalsIgnoreCase(state) && !fileName.isEmpty()
                && attempts < maxPollAttempts) {
            attempts++;
            if (pollIntervalMs > 0) {
                try {
                    Thread.sleep(pollIntervalMs);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            try {
                HttpResult poll = transport.get(BASE + "/v1beta/" + fileName + "?key=" + apiKey,
                        null);
                JSONObject polled = poll == null ? null : parseFile(poll.body);
                if (polled != null) {
                    state = polled.optString("state", state);
                    String polledUri = polled.optString("uri", "");
                    if (!polledUri.isEmpty()) {
                        fileUri = polledUri;
                    }
                    if (polled.has("error")) {
                        return Uploaded.failure("녹음 업로드 처리에 실패했습니다.");
                    }
                }
            } catch (Exception e) {
                Log.i(TAG, "upload poll failed: " + reason(e));
            }
        }
        if ("FAILED".equalsIgnoreCase(state)) {
            return Uploaded.failure("Gemini가 녹음 파일을 처리하지 못했습니다.");
        }
        if (fileUri.isEmpty() && !fileName.isEmpty()) {
            fileUri = BASE + "/v1beta/" + fileName;
        }
        if (fileUri.isEmpty()) {
            return Uploaded.failure("녹음 업로드 응답에 파일 주소가 없습니다.");
        }
        return Uploaded.ok(fileName, fileUri);
    }

    private static JSONObject parseFile(String body) {
        try {
            JSONObject root = new JSONObject(body == null ? "" : body);
            JSONObject file = root.optJSONObject("file");
            if (file != null) {
                return file;
            }
            if (root.has("name") || root.has("uri")) {
                return root;
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static void deleteUpload(Transport transport, String apiKey, String fileName) {
        if (fileName == null || fileName.isEmpty()) {
            return;
        }
        try {
            transport.delete(BASE + "/v1beta/" + fileName + "?key=" + apiKey, null);
        } catch (Exception e) {
            Log.i(TAG, "uploaded file delete failed: " + reason(e));
        }
    }

    // ---- 2) generateContent ----

    static Outcome generate(Transport transport, String apiKey, Uploaded uploaded, String mimeType,
                            String remembered) {
        List<String> models = orderedModels(remembered);
        String lastError = null;
        int tried = 0;
        for (String model : models) {
            tried++;
            HttpResult result;
            try {
                result = transport.post(generateUrl(apiKey, model),
                        jsonHeaders(), buildGenerateBody(uploaded.uri, mimeType, model)
                                .toString().getBytes("UTF-8"), "application/json");
            } catch (Exception e) {
                return Outcome.failure("Gemini에 연결하지 못했습니다: " + reason(e));
            }
            if (result == null) {
                result = new HttpResult(0, "");
            }
            String apiMessage = GeminiPhotoAsk.extractApiMessage(result.body);
            int code = result.code;
            if (code == 200) {
                GeminiPhotoAsk.Completion completion = GeminiPhotoAsk.parseCompletion(result.body);
                if (!completion.blockReason.isEmpty()) {
                    return Outcome.failure("Gemini가 이 녹음을 처리하지 않았습니다 ("
                            + completion.blockReason + ")");
                }
                String text = completion.text.trim();
                if (!text.isEmpty()) {
                    MeetingMinutes minutes = MeetingMinutes.parseModelText(text);
                    if (minutes != null && !minutes.isEmpty()) {
                        return Outcome.success(model, minutes);
                    }
                    lastError = "모델 " + model + " 의 회의록이 비어 있습니다.";
                    continue;
                }
                if ("MAX_TOKENS".equalsIgnoreCase(completion.finishReason)) {
                    lastError = "모델 " + model + " 의 회의록이 길이 한도(MAX_TOKENS)에서 잘려 비었습니다.";
                } else {
                    lastError = "모델 " + model + " 빈 답변이 왔습니다."
                            + (completion.finishReason.isEmpty() ? "" : " (" + completion.finishReason + ")");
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
            return Outcome.failure("회의록을 정리하지 못했습니다.");
        }
        if (tried > 1) {
            lastError = "회의록을 정리하지 못했습니다 (" + tried + "개 모델 모두 실패). " + lastError;
        }
        return Outcome.failure(lastError);
    }

    static String generateUrl(String apiKey, String model) {
        return MODELS_ENDPOINT + model + ":generateContent?key=" + apiKey;
    }

    static Map<String, String> jsonHeaders() {
        Map<String, String> headers = new HashMap<>();
        headers.put("Content-Type", "application/json; charset=utf-8");
        return headers;
    }

    /** 마지막으로 성공한 모델을 앞에 두고 기본 모델 목록을 뒤에 붙인다. */
    static List<String> orderedModels(String remembered) {
        List<String> out = new ArrayList<>();
        String rem = normalizedModel(remembered);
        if (!rem.isEmpty()) {
            out.add(rem);
        }
        for (String model : DEFAULT_MODELS) {
            if (!out.contains(model)) {
                out.add(model);
            }
        }
        return out;
    }

    static String normalizedModel(String name) {
        if (name == null) {
            return "";
        }
        String value = name.trim();
        if (value.startsWith("models/")) {
            value = value.substring("models/".length()).trim();
        }
        return value;
    }

    /** 오디오 파일 + 지시문으로 generateContent 요청 본문을 만든다. */
    static JSONObject buildGenerateBody(String fileUri, String mimeType, String model)
            throws Exception {
        JSONObject fileData = new JSONObject()
                .put("mimeType", mimeType == null ? AUDIO_MIME : mimeType)
                .put("fileUri", fileUri);
        JSONArray parts = new JSONArray()
                .put(new JSONObject().put("fileData", fileData))
                .put(new JSONObject().put("text", MINUTES_PROMPT));
        JSONObject generationConfig = new JSONObject()
                .put("temperature", 0.3)
                .put("maxOutputTokens", MAX_OUTPUT_TOKENS);
        return new JSONObject()
                .put("contents", new JSONArray().put(new JSONObject()
                        .put("role", "user")
                        .put("parts", parts)))
                .put("generationConfig", generationConfig);
    }

    private static String reason(Exception e) {
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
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
    public static final class OkHttpTransport implements Transport {
        private final OkHttpClient http;

        public OkHttpTransport(OkHttpClient http) {
            this.http = http;
        }

        @Override
        public HttpResult post(String url, Map<String, String> headers, byte[] body,
                               String contentType) throws Exception {
            String type = contentType == null ? "application/octet-stream" : contentType;
            Request.Builder builder = new Request.Builder()
                    .url(url)
                    .post(RequestBody.create(body == null ? new byte[0] : body,
                            MediaType.parse(type)));
            if (headers != null) {
                for (Map.Entry<String, String> entry : headers.entrySet()) {
                    if (entry.getKey() != null && entry.getValue() != null) {
                        builder.header(entry.getKey(), entry.getValue());
                    }
                }
            }
            return execute(builder.build());
        }

        @Override
        public HttpResult get(String url, Map<String, String> headers) throws Exception {
            Request.Builder builder = new Request.Builder().url(url).get();
            if (headers != null) {
                for (Map.Entry<String, String> entry : headers.entrySet()) {
                    if (entry.getKey() != null && entry.getValue() != null) {
                        builder.header(entry.getKey(), entry.getValue());
                    }
                }
            }
            return execute(builder.build());
        }

        @Override
        public HttpResult delete(String url, Map<String, String> headers) throws Exception {
            Request.Builder builder = new Request.Builder().url(url).delete();
            if (headers != null) {
                for (Map.Entry<String, String> entry : headers.entrySet()) {
                    if (entry.getKey() != null && entry.getValue() != null) {
                        builder.header(entry.getKey(), entry.getValue());
                    }
                }
            }
            return execute(builder.build());
        }

        private HttpResult execute(Request request) throws Exception {
            try (Response response = http.newCall(request).execute()) {
                Map<String, String> headers = new HashMap<>();
                for (String name : response.headers().names()) {
                    headers.put(name, response.header(name, ""));
                }
                ResponseBody responseBody = response.body();
                String raw = responseBody != null ? responseBody.string() : "";
                return new HttpResult(response.code(), raw, headers);
            }
        }
    }
}
