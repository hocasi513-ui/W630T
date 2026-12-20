package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 0.8.6 — 수학 문제 사진 질문에서 Gemini 가 자주 에러를 내던 문제 수정 검증.
 *
 * <ul>
 *   <li>검증된 기본 모델(gemini-2.5-flash → gemini-2.0-flash → gemini-flash-latest)이 항상
 *       listModels() 결과보다 앞선다</li>
 *   <li>listModels() 는 image·preview·exp·robotics·computer-use·tts·live·embedding·imagen·veo·aqa
 *       모델을 걸러 안정 모델만 뒤에 붙인다</li>
 *   <li>maxOutputTokens 는 4096 이상</li>
 *   <li>429/500/503·빈 응답·MAX_TOKENS 로 빈 응답이면 다음 모델로 폴백하고, 최종 실패 메시지에는
 *       Gemini JSON 의 error.message 가 들어간다</li>
 * </ul>
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class GeminiPhotoAskTest {

    private static final String KEY = "test-key";
    private static final byte[] JPEG = new byte[]{(byte) 0xFF, (byte) 0xD8, 0x01, 0x02, (byte) 0xFF, (byte) 0xD9};

    private Context app;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        Prefs.setApiKey(app, "");
        Prefs.setPhotoModel(app, "");
    }

    // ---- 가짜 HTTP 전송 ---- 

    private static final class FakeTransport implements GeminiPhotoAsk.Transport {
        final List<String> posts = new ArrayList<>();
        /** 0.9.16 — POST 마다 보낸 본문(요청 JSON)을 차례로 남긴다. */
        final List<String> bodies = new ArrayList<>();
        final Map<String, GeminiPhotoAsk.HttpResult> byModel = new HashMap<>();
        /** 0.9.16 — 같은 모델에 여러 번 응답할 때 차례로 꺼내 쓰는 응답 큐. */
        final Map<String, List<GeminiPhotoAsk.HttpResult>> queued = new HashMap<>();
        GeminiPhotoAsk.HttpResult listResult = new GeminiPhotoAsk.HttpResult(200, "{}");
        Exception postFailure;
        Exception getFailure;
        String lastPostBody;

        FakeTransport model(String name, GeminiPhotoAsk.HttpResult result) {
            byModel.put(name, result);
            return this;
        }

        /** 0.9.16 — 같은 이름의 모델에 차례로 다른 응답을 보낸다(첫 요청 400 → 재시도 200 등). */
        FakeTransport queue(String name, GeminiPhotoAsk.HttpResult... results) {
            queued.computeIfAbsent(name, k -> new ArrayList<>()).addAll(Arrays.asList(results));
            return this;
        }

        FakeTransport models(GeminiPhotoAsk.HttpResult result) {
            listResult = result;
            return this;
        }

        @Override
        public GeminiPhotoAsk.HttpResult get(String url) throws Exception {
            if (getFailure != null) {
                throw getFailure;
            }
            return listResult;
        }

        @Override
        public GeminiPhotoAsk.HttpResult post(String url, String body) throws Exception {
            int start = url.indexOf("/models/") + "/models/".length();
            int end = url.indexOf(":generateContent");
            String model = url.substring(start, end);
            posts.add(model);
            bodies.add(body);
            lastPostBody = body;
            if (postFailure != null) {
                throw postFailure;
            }
            List<GeminiPhotoAsk.HttpResult> pending = queued.get(model);
            if (pending != null && !pending.isEmpty()) {
                return pending.remove(0);
            }
            GeminiPhotoAsk.HttpResult result = byModel.get(model);
            return result != null ? result : http(404,
                    "{\"error\":{\"code\":404,\"message\":\"models/" + model + " is not found\"}}");
        }
    }

    private static GeminiPhotoAsk.HttpResult http(int code, String body) {
        return new GeminiPhotoAsk.HttpResult(code, body);
    }

    private static GeminiPhotoAsk.HttpResult ok(String text) {
        return http(200, "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":"
                + JSONObject.quote(text) + "}]},\"finishReason\":\"STOP\"}]}");
    }

    private static GeminiPhotoAsk.HttpResult errorResult(int code, String message) {
        return http(code, "{\"error\":{\"code\":" + code + ",\"message\":"
                + JSONObject.quote(message) + ",\"status\":\"ERR\"}}");
    }

    private static GeminiPhotoAsk.HttpResult maxTokensEmpty() {
        return http(200, "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"\"}]},"
                + "\"finishReason\":\"MAX_TOKENS\"}]}");
    }

    private static JSONObject modelEntry(String name, boolean generateContent) throws Exception {
        JSONArray methods = new JSONArray();
        if (generateContent) {
            methods.put("generateContent");
        }
        methods.put("countTokens");
        return new JSONObject()
                .put("name", "models/" + name)
                .put("supportedGenerationMethods", methods);
    }

    private static GeminiPhotoAsk.HttpResult listModelsResult(String... names) {
        try {
            JSONArray array = new JSONArray();
            for (String name : names) {
                array.put(modelEntry(name, true));
            }
            return http(200, new JSONObject().put("models", array).toString());
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    // ---- 1. 모델 우선순위 ---- 

    @Test
    public void defaultModelsAreInBriefOrderAndStable() {
        List<String> models = GeminiPhotoAsk.orderedModels(null, null);
        assertEquals(Arrays.asList("gemini-2.5-flash", "gemini-2.0-flash", "gemini-flash-latest"), models);
    }

    @Test
    public void listedModelsAlwaysComeAfterDefaults() {
        List<String> models = GeminiPhotoAsk.orderedModels(null,
                Arrays.asList("gemini-2.5-pro", "gemini-2.0-flash", "gemini-2.5-flash-lite"));
        assertEquals("gemini-2.5-flash", models.get(0));
        assertEquals("gemini-2.0-flash", models.get(1));
        assertEquals("gemini-flash-latest", models.get(2));
        assertEquals("listModels 결과는 기본 목록 뒤에 붙는다",
                Arrays.asList("gemini-2.5-pro", "gemini-2.5-flash-lite"),
                models.subList(3, models.size()));
        assertEquals("중복 모델은 한 번만", 1, countOf(models, "gemini-2.0-flash"));
        assertTrue("gemini-2.5-flash 가 listModels 결과보다 앞", models.indexOf("gemini-2.5-flash") < models.indexOf("gemini-2.5-pro"));
    }

    @Test
    public void listModelsKeepsOnlyStableGenerateContentModels() throws Exception {
        JSONArray array = new JSONArray();
        array.put(modelEntry("gemini-2.5-pro", true));
        array.put(modelEntry("gemini-2.5-flash", true));
        array.put(modelEntry("gemini-2.5-flash-preview-06-05", true));
        array.put(modelEntry("gemini-2.0-flash-exp", true));
        array.put(modelEntry("gemini-2.5-flash-image", true));
        array.put(modelEntry("gemini-2.5-flash-preview-tts", true));
        array.put(modelEntry("gemini-2.5-flash-live", true));
        array.put(modelEntry("gemini-embedding-001", true));
        array.put(modelEntry("imagen-4.0-generate", true));
        array.put(modelEntry("veo-3.0-generate", true));
        array.put(modelEntry("aqa-1.0", true));
        array.put(modelEntry("gemini-robotics-1", true));
        array.put(modelEntry("gemini-2.5-computer-use-preview-10-2025", true));
        array.put(modelEntry("gemini-2.0-flash-embedding", true));
        array.put(modelEntry("gemini-2.0-flash-count-only", false));   // generateContent 없음
        array.put(modelEntry("gemini-2.0-flash", true));

        FakeTransport transport = new FakeTransport()
                .models(http(200, new JSONObject().put("models", array).toString()));
        List<String> models = GeminiPhotoAsk.listModels(transport, KEY);

        assertEquals(Arrays.asList("gemini-2.5-flash", "gemini-2.0-flash", "gemini-2.5-pro"), models);
    }

    @Test
    public void unstableKeywordsAreRejectedAsStable() {
        assertTrue(GeminiPhotoAsk.isStableModel("gemini-2.5-flash"));
        assertTrue(GeminiPhotoAsk.isStableModel("gemini-2.0-flash"));
        assertTrue(GeminiPhotoAsk.isStableModel("gemini-flash-latest"));
        assertTrue(GeminiPhotoAsk.isStableModel("models/gemini-2.5-pro"));
        assertFalse(GeminiPhotoAsk.isStableModel("gemini-2.5-pro-preview-06-05"));
        assertFalse(GeminiPhotoAsk.isStableModel("gemini-2.0-flash-exp"));
        assertFalse(GeminiPhotoAsk.isStableModel("gemini-exp-1206"));
        assertFalse(GeminiPhotoAsk.isStableModel("gemini-2.5-flash-image"));
        assertFalse(GeminiPhotoAsk.isStableModel("gemini-2.5-flash-preview-tts"));
        assertFalse(GeminiPhotoAsk.isStableModel("gemini-2.5-flash-live"));
        assertFalse(GeminiPhotoAsk.isStableModel("gemini-embedding-001"));
        assertFalse(GeminiPhotoAsk.isStableModel("imagen-4.0"));
        assertFalse(GeminiPhotoAsk.isStableModel("veo-3.0"));
        assertFalse(GeminiPhotoAsk.isStableModel("aqa-1.0"));
        assertFalse(GeminiPhotoAsk.isStableModel("gemini-robotics-1"));
        assertFalse(GeminiPhotoAsk.isStableModel("gemini-computer-use-preview"));
        assertFalse(GeminiPhotoAsk.isStableModel(""));
        assertFalse(GeminiPhotoAsk.isStableModel(null));
    }

    @Test
    public void experimentalRememberedModelDoesNotComeBeforeDefaults() {
        String preview = "gemini-2.5-flash-preview-06-05";
        List<String> models = GeminiPhotoAsk.orderedModels(preview, null);
        assertEquals("gemini-2.5-flash", models.get(0));
        assertEquals("gemini-2.0-flash", models.get(1));
        assertEquals("gemini-flash-latest", models.get(2));
        assertTrue("실험용 기억 모델은 기본 목록 뒤", models.indexOf(preview) > models.indexOf("gemini-flash-latest"));
    }

    @Test
    public void stableRememberedModelIsTriedFirst() {
        List<String> models = GeminiPhotoAsk.orderedModels("gemini-2.5-pro", null);
        assertEquals("gemini-2.5-pro", models.get(0));
        assertEquals("gemini-2.5-flash", models.get(1));
        assertEquals("gemini-2.0-flash", models.get(2));
        assertEquals("gemini-flash-latest", models.get(3));
    }

    @Test
    public void listModelsFailureFallsBackToDefaultOrder() {
        FakeTransport transport = new FakeTransport()
                .models(http(500, "{\"error\":{\"message\":\"service unavailable\"}}"));
        assertTrue(GeminiPhotoAsk.listModels(transport, KEY).isEmpty());

        FakeTransport throwing = new FakeTransport();
        throwing.getFailure = new IOException("offline");
        assertTrue(GeminiPhotoAsk.listModels(throwing, KEY).isEmpty());

        assertEquals(Arrays.asList("gemini-2.5-flash", "gemini-2.0-flash", "gemini-flash-latest"),
                GeminiPhotoAsk.orderedModels("", GeminiPhotoAsk.listModels(transport, KEY)));
    }

    // ---- 2. 요청 본문: maxOutputTokens 4096 ---- 

    @Test
    public void requestBodyUsesAtLeast4096MaxOutputTokensAndInlineJpeg() throws Exception {
        JSONObject body = GeminiPhotoAsk.buildRequestBody("이 수학 문제 풀어줘", JPEG);
        JSONObject config = body.getJSONObject("generationConfig");
        int maxTokens = config.getInt("maxOutputTokens");
        assertTrue("maxOutputTokens >= 4096 (실제 " + maxTokens + ")", maxTokens >= 4096);
        assertEquals(GeminiPhotoAsk.MAX_OUTPUT_TOKENS, maxTokens);
        assertEquals(0.4, config.getDouble("temperature"), 0.0001);

        JSONArray contents = body.getJSONArray("contents");
        assertEquals(1, contents.length());
        assertEquals("user", contents.getJSONObject(0).getString("role"));
        JSONArray parts = contents.getJSONObject(0).getJSONArray("parts");
        assertEquals("질문 글자", "이 수학 문제 풀어줘", parts.getJSONObject(0).getString("text"));
        JSONObject inline = parts.getJSONObject(1).getJSONObject("inlineData");
        assertEquals("image/jpeg", inline.getString("mimeType"));
        assertFalse(inline.getString("data").isEmpty());
    }

    @Test
    public void requestActuallySentCarries4096Tokens() throws Exception {
        FakeTransport transport = new FakeTransport().model("gemini-2.5-flash", ok("답"));
        GeminiPhotoAsk.Outcome outcome = GeminiPhotoAsk.run(transport, KEY, "", JPEG, "질문");
        assertNotNull(outcome.answer);
        assertNotNull(transport.lastPostBody);
        JSONObject sent = new JSONObject(transport.lastPostBody);
        assertTrue(sent.getJSONObject("generationConfig").getInt("maxOutputTokens") >= 4096);
    }

    @Test
    public void requestBodyCarriesThinkingBudgetZeroOnlyFor25Models() throws Exception {
        JSONObject flash25 = GeminiPhotoAsk.buildRequestBody("질문", JPEG, "gemini-2.5-flash")
                .getJSONObject("generationConfig");
        assertTrue("2.5 모델에는 thinkingConfig", flash25.has("thinkingConfig"));
        assertEquals(0, flash25.getJSONObject("thinkingConfig").getInt("thinkingBudget"));
        assertEquals("thinkingBudget 말고 다른 값은 없다", 1,
                flash25.getJSONObject("thinkingConfig").length());
        assertEquals("maxOutputTokens 4096 유지", GeminiPhotoAsk.MAX_OUTPUT_TOKENS,
                flash25.getInt("maxOutputTokens"));

        JSONObject pro25 = GeminiPhotoAsk.buildRequestBody("질문", JPEG, "models/gemini-2.5-pro")
                .getJSONObject("generationConfig");
        assertEquals("models/ 접두어가 붙어도 2.5 모델", 0,
                pro25.getJSONObject("thinkingConfig").getInt("thinkingBudget"));

        JSONObject flash20 = GeminiPhotoAsk.buildRequestBody("질문", JPEG, "gemini-2.0-flash")
                .getJSONObject("generationConfig");
        assertFalse("2.0 모델에는 thinkingConfig 없음", flash20.has("thinkingConfig"));

        JSONObject latest = GeminiPhotoAsk.buildRequestBody("질문", JPEG, "gemini-flash-latest")
                .getJSONObject("generationConfig");
        assertFalse("flash-latest 에도 thinkingConfig 없음", latest.has("thinkingConfig"));

        assertFalse("모델이 없으면 넣지 않는다",
                GeminiPhotoAsk.buildRequestBody("질문", JPEG).getJSONObject("generationConfig")
                        .has("thinkingConfig"));
        assertTrue(GeminiPhotoAsk.disablesThinking("gemini-2.5-flash"));
        assertTrue(GeminiPhotoAsk.disablesThinking("gemini-2.5-flash-lite"));
        assertFalse(GeminiPhotoAsk.disablesThinking("gemini-2.0-flash"));
        assertFalse(GeminiPhotoAsk.disablesThinking("gemini-flash-latest"));
        assertFalse(GeminiPhotoAsk.disablesThinking(null));
    }

    @Test
    public void sentRequestFor25ModelIncludesThinkingBudgetZeroAnd20DoesNot() throws Exception {
        FakeTransport transport25 = new FakeTransport().model("gemini-2.5-flash", ok("답"));
        GeminiPhotoAsk.run(transport25, KEY, "", JPEG, "질문");
        JSONObject body25 = new JSONObject(transport25.bodies.get(0));
        assertEquals(0, body25.getJSONObject("generationConfig")
                .getJSONObject("thinkingConfig").getInt("thinkingBudget"));

        FakeTransport transport20 = new FakeTransport()
                .model("gemini-2.5-flash", errorResult(404, "not found"))
                .model("gemini-2.0-flash", ok("답"));
        GeminiPhotoAsk.run(transport20, KEY, "", JPEG, "질문");
        JSONObject body20 = new JSONObject(transport20.bodies.get(1));
        assertFalse(body20.getJSONObject("generationConfig").has("thinkingConfig"));
    }

    // ---- 3. 성공·폴백 ---- 

    @Test
    public void firstModelSuccessReturnsAnswer() {
        FakeTransport transport = new FakeTransport().model("gemini-2.5-flash", ok("  정답은 4입니다.  "));
        GeminiPhotoAsk.Outcome outcome = GeminiPhotoAsk.run(transport, KEY, "", JPEG, "질문");

        assertNull(outcome.error);
        assertEquals("정답은 4입니다.", outcome.answer);
        assertEquals("gemini-2.5-flash", outcome.model);
        assertEquals(Arrays.asList("gemini-2.5-flash"), transport.posts);
    }

    @Test
    public void rateLimit429FallsBackToNextModel() {
        FakeTransport transport = new FakeTransport()
                .model("gemini-2.5-flash", errorResult(429, "Resource has been exhausted (quota)."))
                .model("gemini-2.0-flash", ok("x = 3"));
        GeminiPhotoAsk.Outcome outcome = GeminiPhotoAsk.run(transport, KEY, "", JPEG, "질문");

        assertEquals("x = 3", outcome.answer);
        assertEquals("gemini-2.0-flash", outcome.model);
        assertEquals(Arrays.asList("gemini-2.5-flash", "gemini-2.0-flash"), transport.posts);
    }

    @Test
    public void serverErrors500And503FallBackThroughModels() {
        FakeTransport transport = new FakeTransport()
                .model("gemini-2.5-flash", errorResult(500, "Internal error encountered."))
                .model("gemini-2.0-flash", errorResult(503, "The model is overloaded."))
                .model("gemini-flash-latest", ok("답: 12"));
        GeminiPhotoAsk.Outcome outcome = GeminiPhotoAsk.run(transport, KEY, "", JPEG, "질문");

        assertEquals("답: 12", outcome.answer);
        assertEquals("gemini-flash-latest", outcome.model);
        assertEquals(Arrays.asList("gemini-2.5-flash", "gemini-2.0-flash", "gemini-flash-latest"),
                transport.posts);
    }

    @Test
    public void emptyResponseFallsBackToNextModel() {
        GeminiPhotoAsk.HttpResult emptyStop = http(200,
                "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"\"}]},\"finishReason\":\"STOP\"}]}");
        FakeTransport transport = new FakeTransport()
                .model("gemini-2.5-flash", emptyStop)
                .model("gemini-2.0-flash", ok("답이 나왔습니다"));
        GeminiPhotoAsk.Outcome outcome = GeminiPhotoAsk.run(transport, KEY, "", JPEG, "질문");

        assertEquals("답이 나왔습니다", outcome.answer);
        assertEquals("gemini-2.0-flash", outcome.model);
        assertEquals(Arrays.asList("gemini-2.5-flash", "gemini-2.0-flash"), transport.posts);
    }

    @Test
    public void maxTokensWithEmptyTextFallsBackToNextModel() {
        FakeTransport transport = new FakeTransport()
                .model("gemini-2.5-flash", maxTokensEmpty())
                .model("gemini-2.0-flash", ok("풀이: ..."));
        GeminiPhotoAsk.Outcome outcome = GeminiPhotoAsk.run(transport, KEY, "", JPEG, "질문");

        assertEquals("풀이: ...", outcome.answer);
        assertEquals("gemini-2.0-flash", outcome.model);
        assertEquals(Arrays.asList("gemini-2.5-flash", "gemini-2.0-flash"), transport.posts);
    }

    @Test
    public void maxTokensEmptyOnEveryModelGivesClearMessage() {
        FakeTransport transport = new FakeTransport()
                .model("gemini-2.5-flash", maxTokensEmpty())
                .model("gemini-2.0-flash", maxTokensEmpty())
                .model("gemini-flash-latest", maxTokensEmpty());
        GeminiPhotoAsk.Outcome outcome = GeminiPhotoAsk.run(transport, KEY, "", JPEG, "질문");

        assertNull(outcome.answer);
        assertNotNull(outcome.error);
        assertTrue("MAX_TOKENS 안내: " + outcome.error, outcome.error.contains("MAX_TOKENS"));
        assertTrue("길이 한도 안내: " + outcome.error, outcome.error.contains("길이 한도"));
        assertEquals("기본 3개 모델을 모두 시도", 3, transport.posts.size());
    }

    @Test
    public void listedStableModelIsUsedAfterDefaultsFail() {
        FakeTransport transport = new FakeTransport()
                .models(listModelsResult("gemini-2.5-pro"))
                .model("gemini-2.5-flash", errorResult(503, "overloaded"))
                .model("gemini-2.0-flash", errorResult(503, "overloaded"))
                .model("gemini-flash-latest", errorResult(404, "models/gemini-flash-latest is not found"))
                .model("gemini-2.5-pro", ok("프로 모델 답"));
        GeminiPhotoAsk.Outcome outcome = GeminiPhotoAsk.run(transport, KEY, "", JPEG, "질문");

        assertEquals("프로 모델 답", outcome.answer);
        assertEquals("gemini-2.5-pro", outcome.model);
        assertEquals(Arrays.asList("gemini-2.5-flash", "gemini-2.0-flash", "gemini-flash-latest", "gemini-2.5-pro"),
                transport.posts);
    }

    @Test
    public void unavailableListedExperimentalModelIsNeverTried() throws Exception {
        JSONArray array = new JSONArray();
        array.put(modelEntry("gemini-2.5-pro-preview-06-05", true));
        array.put(modelEntry("gemini-2.0-flash-exp", true));
        FakeTransport transport = new FakeTransport()
                .models(http(200, new JSONObject().put("models", array).toString()));
        // 기본 3개는 모두 404, 실험 모델은 성공하도록 해 두어도 시도되면 안 된다.
        transport.model("gemini-2.5-pro-preview-06-05", ok("실험 모델 답"))
                .model("gemini-2.0-flash-exp", ok("실험 모델 답"));
        GeminiPhotoAsk.Outcome outcome = GeminiPhotoAsk.run(transport, KEY, "", JPEG, "질문");

        assertNull(outcome.answer);
        assertEquals(Arrays.asList("gemini-2.5-flash", "gemini-2.0-flash", "gemini-flash-latest"),
                transport.posts);
    }

    // ---- 4. 최종 실패 메시지: Gemini error.message 노출 ---- 

    @Test
    public void allModelsRateLimitedExposesGeminiErrorMessage() {
        String geminiMessage = "Quota exceeded for quota metric 'Generate Content API requests per minute'.";
        FakeTransport transport = new FakeTransport()
                .model("gemini-2.5-flash", errorResult(429, geminiMessage))
                .model("gemini-2.0-flash", errorResult(429, geminiMessage))
                .model("gemini-flash-latest", errorResult(429, geminiMessage));
        GeminiPhotoAsk.Outcome outcome = GeminiPhotoAsk.run(transport, KEY, "", JPEG, "질문");

        assertNull(outcome.answer);
        assertNotNull(outcome.error);
        assertTrue("HTTP 429: " + outcome.error, outcome.error.contains("429"));
        assertTrue("사용량 한도 안내: " + outcome.error, outcome.error.contains("사용량 한도"));
        assertTrue("Gemini error.message 노출: " + outcome.error, outcome.error.contains(geminiMessage));
        assertEquals(3, transport.posts.size());
    }

    @Test
    public void allModelsServerErrorExposesGeminiErrorMessage() {
        String geminiMessage = "The model is overloaded. Please try again later.";
        FakeTransport transport = new FakeTransport()
                .model("gemini-2.5-flash", errorResult(503, geminiMessage))
                .model("gemini-2.0-flash", errorResult(503, geminiMessage))
                .model("gemini-flash-latest", errorResult(500, "Internal error encountered."));
        GeminiPhotoAsk.Outcome outcome = GeminiPhotoAsk.run(transport, KEY, "", JPEG, "질문");

        assertNull(outcome.answer);
        assertTrue("HTTP 코드: " + outcome.error, outcome.error.contains("HTTP 500"));
        assertTrue("Gemini error.message 노출: " + outcome.error, outcome.error.contains("Internal error encountered."));
        assertTrue(outcome.error.contains("3개 모델 모두 실패"));
    }

    @Test
    public void authErrorStopsImmediatelyAndExposesApiMessage() {
        FakeTransport transport = new FakeTransport()
                .model("gemini-2.5-flash", errorResult(403, "API key not valid. Please pass a valid API key."));
        GeminiPhotoAsk.Outcome outcome = GeminiPhotoAsk.run(transport, KEY, "", JPEG, "질문");

        assertNull(outcome.answer);
        assertTrue(outcome.error.contains("API 키가 거절"));
        assertTrue(outcome.error.contains("API key not valid"));
        assertEquals("인증 오류는 모델을 바꿔도 같으므로 한 번만 시도", 1, transport.posts.size());
    }

    @Test
    public void badRequestOn25ModelRetriesOnceWithoutThinkingConfigThenShowsError() throws Exception {
        String geminiMessage = "Invalid image data: image is too large.";
        FakeTransport transport = new FakeTransport()
                .model("gemini-2.5-flash", errorResult(400, geminiMessage));
        GeminiPhotoAsk.Outcome outcome = GeminiPhotoAsk.run(transport, KEY, "", JPEG, "질문");

        assertNull(outcome.answer);
        assertTrue(outcome.error.contains("HTTP 400"));
        assertTrue("Gemini error.message 노출: " + outcome.error, outcome.error.contains(geminiMessage));
        assertEquals("같은 모델에 thinkingConfig 를 뺀 1회 재시도까지 두 번", 2, transport.posts.size());
        assertEquals("gemini-2.5-flash", transport.posts.get(0));
        assertEquals("gemini-2.5-flash", transport.posts.get(1));
        JSONObject first = new JSONObject(transport.bodies.get(0)).getJSONObject("generationConfig");
        assertEquals("첫 요청에는 thinkingBudget 0", 0,
                first.getJSONObject("thinkingConfig").getInt("thinkingBudget"));
        JSONObject retry = new JSONObject(transport.bodies.get(1)).getJSONObject("generationConfig");
        assertFalse("재시도 본문에는 thinkingConfig 가 없다", retry.has("thinkingConfig"));
    }

    @Test
    public void thinkingConfigRejectedWith400RetriesSameModelWithoutItAndSucceeds() throws Exception {
        FakeTransport transport = new FakeTransport()
                .queue("gemini-2.5-flash",
                        errorResult(400, "Unknown name \"thinkingConfig\": Cannot find field."),
                        ok("정답은 7입니다."));
        GeminiPhotoAsk.Outcome outcome = GeminiPhotoAsk.run(transport, KEY, "", JPEG, "질문");

        assertNull(outcome.error);
        assertEquals("정답은 7입니다.", outcome.answer);
        assertEquals("gemini-2.5-flash", outcome.model);
        assertEquals("재시도 후 성공, 다른 모델은 시도하지 않음",
                Arrays.asList("gemini-2.5-flash", "gemini-2.5-flash"), transport.posts);
        JSONObject first = new JSONObject(transport.bodies.get(0)).getJSONObject("generationConfig");
        assertEquals(0, first.getJSONObject("thinkingConfig").getInt("thinkingBudget"));
        JSONObject retry = new JSONObject(transport.bodies.get(1)).getJSONObject("generationConfig");
        assertFalse(retry.has("thinkingConfig"));
        assertEquals("재시도에도 maxOutputTokens 4096 유지", GeminiPhotoAsk.MAX_OUTPUT_TOKENS,
                retry.getInt("maxOutputTokens"));
    }

    @Test
    public void badRequestOn20ModelIsNotRetried() {
        FakeTransport transport = new FakeTransport()
                .model("gemini-2.5-flash", errorResult(404, "models/gemini-2.5-flash is not found"))
                .model("gemini-2.0-flash", errorResult(400, "Invalid image data: image is too large."));
        GeminiPhotoAsk.Outcome outcome = GeminiPhotoAsk.run(transport, KEY, "", JPEG, "질문");

        assertNull(outcome.answer);
        assertTrue(outcome.error.contains("HTTP 400"));
        assertEquals("2.0 모델은 thinkingConfig 를 넣지 않으므로 400 재시도 없음",
                Arrays.asList("gemini-2.5-flash", "gemini-2.0-flash"), transport.posts);
    }

    @Test
    public void safetyBlockStopsWithBlockReason() {
        GeminiPhotoAsk.HttpResult blocked = http(200,
                "{\"promptFeedback\":{\"blockReason\":\"SAFETY\"}}");
        FakeTransport transport = new FakeTransport()
                .model("gemini-2.5-flash", blocked)
                .model("gemini-2.0-flash", ok("답"));
        GeminiPhotoAsk.Outcome outcome = GeminiPhotoAsk.run(transport, KEY, "", JPEG, "질문");

        assertNull(outcome.answer);
        assertTrue(outcome.error.contains("SAFETY"));
        assertEquals(1, transport.posts.size());
    }

    @Test
    public void networkFailureReturnsConnectionMessage() {
        FakeTransport transport = new FakeTransport();
        transport.postFailure = new IOException("timeout");
        GeminiPhotoAsk.Outcome outcome = GeminiPhotoAsk.run(transport, KEY, "", JPEG, "질문");

        assertNull(outcome.answer);
        assertTrue(outcome.error.contains("연결하지 못했습니다"));
        assertTrue(outcome.error.contains("timeout"));
    }

    // ---- 5. 응답 해석 ---- 

    @Test
    public void thoughtPartsAreSkippedAndTextPartsAreJoined() {
        String raw = "{\"candidates\":[{\"finishReason\":\"STOP\",\"content\":{\"parts\":["
                + "{\"text\":\"먼저 방정식을 세웁니다.\",\"thought\":true},"
                + "{\"text\":\"정답은 \"},{\"text\":\"4입니다.\"}]}}]}";
        GeminiPhotoAsk.Completion completion = GeminiPhotoAsk.parseCompletion(raw);

        assertEquals("정답은 4입니다.", completion.text);
        assertEquals("STOP", completion.finishReason);
        assertTrue(completion.blockReason.isEmpty());
    }

    @Test
    public void maxTokensFinishReasonWithPartsIsParsed() {
        GeminiPhotoAsk.Completion completion = GeminiPhotoAsk.parseCompletion(
                "{\"candidates\":[{\"finishReason\":\"MAX_TOKENS\",\"content\":{\"parts\":[{\"text\":\"\"}]}}]}");
        assertEquals("", completion.text);
        assertEquals("MAX_TOKENS", completion.finishReason);
    }

    @Test
    public void extractApiMessageReadsGeminiErrorJsonAndTrimsOthers() {
        assertEquals("Resource has been exhausted (quota).",
                GeminiPhotoAsk.extractApiMessage(
                        "{\"error\":{\"code\":429,\"message\":\"Resource has been exhausted (quota).\"}}"));
        assertEquals("", GeminiPhotoAsk.extractApiMessage("<html><body>503 Service Unavailable</body></html>"));
        assertEquals("", GeminiPhotoAsk.extractApiMessage(""));
        assertEquals("", GeminiPhotoAsk.extractApiMessage(null));
        assertEquals("upstream connect error", GeminiPhotoAsk.extractApiMessage("  upstream connect error  "));
    }

    // ---- 6. 공개 API 진입점 ---- 

    @Test
    public void missingApiKeyReportsErrorSynchronously() {
        final AtomicReference<String> error = new AtomicReference<>();
        final AtomicReference<String> answer = new AtomicReference<>();
        Prefs.setApiKey(app, "");
        GeminiPhotoAsk.ask(app, JPEG, "질문", new GeminiPhotoAsk.Callback() {
            @Override
            public void onAnswer(String text) {
                answer.set(text);
            }

            @Override
            public void onError(String message) {
                error.set(message);
            }
        });

        assertNull(answer.get());
        assertNotNull(error.get());
        assertTrue(error.get().contains("API 키가 없습니다"));
    }

    private static int countOf(List<String> values, String target) {
        int count = 0;
        for (String value : values) {
            if (target.equals(value)) {
                count++;
            }
        }
        return count;
    }
}
