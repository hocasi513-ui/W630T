package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 1.0.4 — 주변·길 안내 Gemini 클라이언트(NearbyGuideClient) 시험.
 * 1.0.5 — 무료 모드 도구 없음 · 도구 요청 429/403 폴백 · 최신 모델 순서 · 오류 메시지 보강 시험 추가:
 * 요청 본문(google_search 도구) · 도구 미지원/한도 폴백 · 모델 폴백 · 응답 파싱.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class NearbyGuideClientTest {

    /** 호출 순서와 요청 내용을 기록하는 가짜 전송. */
    private static final class FakeTransport implements NearbyGuideClient.Transport {
        final List<String> urls = new ArrayList<>();
        final List<String> bodies = new ArrayList<>();
        final List<NearbyGuideClient.HttpResult> results = new ArrayList<>();
        RuntimeException throwOnCall;

        @Override
        public NearbyGuideClient.HttpResult post(String url, byte[] body) {
            urls.add(url);
            bodies.add(new String(body == null ? new byte[0] : body, StandardCharsets.UTF_8));
            if (throwOnCall != null) {
                throw throwOnCall;
            }
            if (results.isEmpty()) {
                return new NearbyGuideClient.HttpResult(500, "{}");
            }
            return results.remove(0);
        }
    }

    private static String successBody(String text, boolean grounded) throws Exception {
        JSONObject part = new JSONObject().put("text", text);
        JSONObject content = new JSONObject().put("parts", new JSONArray().put(part));
        JSONObject candidate = new JSONObject().put("finishReason", "STOP").put("content", content);
        if (grounded) {
            candidate.put("groundingMetadata", new JSONObject()
                    .put("webSearchQueries", new JSONArray().put("주변 주유소")));
        }
        return new JSONObject().put("candidates", new JSONArray().put(candidate)).toString();
    }

    private static String errorBody(String message) throws Exception {
        return new JSONObject().put("error", new JSONObject().put("message", message)).toString();
    }

    /** 실제 Gemini 가 주는 429 원문 모양(긴 안내 문장·URL 포함). */
    private static String quotaBody(String message) throws Exception {
        JSONObject error = new JSONObject()
                .put("code", 429)
                .put("message", message)
                .put("status", "RESOURCE_EXHAUSTED");
        return new JSONObject().put("error", error).toString();
    }

    /** Google 검색 연결(grounding) 할당량 0으로 막힌 429 원문 모양. */
    private static String searchQuotaBody() throws Exception {
        JSONObject violation = new JSONObject()
                .put("quotaMetric", "generativelanguage.googleapis.com/grounding_with_google_search_requests")
                .put("quotaId", "GroundingWithGoogleSearchRequestsPerDayPerProjectPerModel-FreeTier")
                .put("quotaValue", "0");
        JSONObject detail = new JSONObject()
                .put("@type", "type.googleapis.com/google.rpc.QuotaFailure")
                .put("violations", new JSONArray().put(violation));
        JSONObject error = new JSONObject()
                .put("code", 429)
                .put("message", "You exceeded your current quota, please check your plan and billing details. "
                        + "For more information on this error, head to: "
                        + "https://ai.google.dev/gemini-api/docs/rate-limits.")
                .put("status", "RESOURCE_EXHAUSTED")
                .put("details", new JSONArray().put(detail));
        return new JSONObject().put("error", error).toString();
    }

    private static void enqueue(FakeTransport transport, int count, int code, String body) {
        for (int i = 0; i < count; i++) {
            transport.results.add(new NearbyGuideClient.HttpResult(code, body));
        }
    }

    @Test
    public void buildPromptContainsLocationAccuracyAndQuestion() {
        String prompt = NearbyGuideClient.buildPrompt(37.5665, 126.9780, 12.0, "가장 가까운 싼 주유소");
        assertTrue(prompt.contains("37.56650"));
        assertTrue(prompt.contains("126.97800"));
        assertTrue(prompt.contains("12m"));
        assertTrue(prompt.contains("가장 가까운 싼 주유소"));
        assertTrue(prompt.contains("한국어"));
        // 정확도를 모르면 정확도 문구를 넣지 않는다.
        String noAccuracy = NearbyGuideClient.buildPrompt(37.5, 127.0, 0, "주변 편의점");
        assertFalse(noAccuracy.contains("정확도"));
    }

    @Test
    public void buildBodyWithGoogleSearchToolContainsGroundingTool() throws Exception {
        JSONObject body = NearbyGuideClient.buildBody("질문", true, false);
        JSONArray tools = body.getJSONArray("tools");
        assertEquals(1, tools.length());
        assertNotNull(tools.getJSONObject(0).optJSONObject("google_search"));
        JSONObject contents = body.getJSONArray("contents").getJSONObject(0);
        assertEquals("user", contents.getString("role"));
        assertTrue(contents.getJSONArray("parts").getJSONObject(0).getString("text").contains("질문"));
        assertEquals(NearbyGuideClient.MAX_OUTPUT_TOKENS,
                body.getJSONObject("generationConfig").getInt("maxOutputTokens"));
    }

    @Test
    public void buildBodyWithoutToolHasNoToolsAndFlashCanDisableThinking() throws Exception {
        JSONObject plain = NearbyGuideClient.buildBody("질문", false, false);
        assertFalse(plain.has("tools"));
        assertFalse(plain.getJSONObject("generationConfig").has("thinkingConfig"));

        JSONObject flash = NearbyGuideClient.buildBody("질문", true, true);
        assertEquals(0, flash.getJSONObject("generationConfig")
                .getJSONObject("thinkingConfig").getInt("thinkingBudget"));
        assertTrue(NearbyGuideClient.disablesThinking("gemini-2.5-flash"));
        assertFalse(NearbyGuideClient.disablesThinking("gemini-2.5-pro"));
    }

    @Test
    public void thinkingConfigFollowsModelGeneration() throws Exception {
        // 2.5 Flash 계열은 thinkingBudget 0
        JSONObject old = NearbyGuideClient.thinkingConfigFor("gemini-2.5-flash");
        assertNotNull(old);
        assertEquals(0, old.getInt("thinkingBudget"));

        // Gemini 3.8 Flash 는 thinkingLevel LOW (기본 MEDIUM 보다 짧게, MINIMAL 은 400)
        JSONObject flash38 = NearbyGuideClient.buildBody("질문", false,
                NearbyGuideClient.thinkingConfigFor("gemini-3.8-flash"));
        assertEquals("LOW", flash38.getJSONObject("generationConfig")
                .getJSONObject("thinkingConfig").getString("thinkingLevel"));
        assertFalse(flash38.getJSONObject("generationConfig")
                .getJSONObject("thinkingConfig").has("thinkingBudget"));

        // Flash-Lite 와 3.5 Flash-Lite 는 기본이 MINIMAL 이라 thinkingConfig 를 넣지 않는다.
        assertNull(NearbyGuideClient.thinkingConfigFor("gemini-3.5-flash-lite"));
        assertNull(NearbyGuideClient.thinkingConfigFor("gemini-3.1-flash-lite"));
        JSONObject lite = NearbyGuideClient.buildBody("질문", false,
                NearbyGuideClient.thinkingConfigFor("gemini-3.5-flash-lite"));
        assertFalse(lite.getJSONObject("generationConfig").has("thinkingConfig"));

        // flash-latest 별칭에도 thinkingLevel LOW
        JSONObject latest = NearbyGuideClient.thinkingConfigFor("gemini-flash-latest");
        assertNotNull(latest);
        assertEquals("LOW", latest.getString("thinkingLevel"));
    }

    @Test
    public void freeModeDefaultRequestDoesNotIncludeGoogleSearchTool() throws Exception {
        FakeTransport transport = new FakeTransport();
        transport.results.add(new NearbyGuideClient.HttpResult(200,
                successBody("근처 GS칼텍스가 가장 가깝고 쌉니다.", false)));

        // 1.0.5 — 기본(무료 모드) 진입점은 검색 도구 없이 일반 요청으로 바로 보낸다.
        NearbyGuideClient.Outcome outcome = NearbyGuideClient.ask(transport, "key-1",
                NearbyGuideClient.FREE_DEFAULT_MODEL, 37.5665, 126.9780, 15.0, "가장 가까운 싼 주유소");

        assertTrue(outcome.isSuccess());
        assertEquals("근처 GS칼텍스가 가장 가깝고 쌉니다.", outcome.answer);
        assertFalse(outcome.searchUsed);
        assertEquals(NearbyGuideClient.FREE_DEFAULT_MODEL, outcome.model);
        assertEquals(1, transport.urls.size());
        assertEquals(1, transport.bodies.size());
        String sent = transport.bodies.get(0);
        assertFalse("무료 모드 요청에는 google_search 도구가 없어야 한다", sent.contains("google_search"));
        JSONObject body = new JSONObject(sent);
        assertFalse(body.has("tools"));
        assertTrue(sent.contains("37.56650"));
        assertTrue(sent.contains("가장 가까운 싼 주유소"));
        assertTrue(transport.urls.get(0).contains(
                "/models/gemini-3.5-flash-lite:generateContent"));
    }

    @Test
    public void askInPaidModeSendsGoogleSearchToolAndReportsGroundedAnswer() throws Exception {
        FakeTransport transport = new FakeTransport();
        transport.results.add(new NearbyGuideClient.HttpResult(200,
                successBody("근처 GS칼텍스가 가장 가깝고 쌉니다.", true)));

        NearbyGuideClient.Outcome outcome = NearbyGuideClient.ask(transport, "paid-key",
                "gemini-2.5-pro", 37.5665, 126.9780, 15.0, "가장 가까운 싼 주유소", true);

        assertTrue(outcome.isSuccess());
        assertEquals("근처 GS칼텍스가 가장 가깝고 쌉니다.", outcome.answer);
        assertTrue(outcome.searchUsed);
        assertEquals("gemini-2.5-pro", outcome.model);
        assertEquals(1, transport.urls.size());
        assertTrue(transport.urls.get(0).startsWith(
                "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-pro:generateContent"));
        assertTrue(transport.urls.get(0).endsWith("?key=paid-key"));
        String sent = transport.bodies.get(0);
        assertTrue(sent.contains("google_search"));
        assertTrue(sent.contains("37.56650"));
        assertTrue(sent.contains("가장 가까운 싼 주유소"));
    }

    @Test
    public void askFallsBackToPlainPromptWhenGoogleSearchToolIsRejected() throws Exception {
        FakeTransport transport = new FakeTransport();
        transport.results.add(new NearbyGuideClient.HttpResult(400,
                errorBody("Invalid JSON payload received. Unknown name \"google_search\": Cannot find field.")));
        transport.results.add(new NearbyGuideClient.HttpResult(200,
                successBody("근처 편의점은 CU 입니다.", false)));

        NearbyGuideClient.Outcome outcome = NearbyGuideClient.ask(transport, "key-1",
                "gemini-2.0-flash", 37.5665, 126.9780, 0, "주변 편의점", true);

        assertTrue(outcome.isSuccess());
        assertEquals("근처 편의점은 CU 입니다.", outcome.answer);
        assertFalse(outcome.searchUsed);
        assertEquals("gemini-2.0-flash", outcome.model);
        assertEquals(2, transport.urls.size());
        assertEquals(transport.urls.get(0), transport.urls.get(1));
        assertTrue(transport.bodies.get(0).contains("google_search"));
        assertFalse(transport.bodies.get(1).contains("google_search"));
        assertTrue(transport.bodies.get(1).contains("주변 편의점"));
    }

    @Test
    public void toolRequest429FallsBackToPlainRequestOnSameModelAndSucceeds() throws Exception {
        FakeTransport transport = new FakeTransport();
        transport.results.add(new NearbyGuideClient.HttpResult(429, searchQuotaBody()));
        transport.results.add(new NearbyGuideClient.HttpResult(200,
                successBody("근처 편의점은 CU 입니다.", false)));

        NearbyGuideClient.Outcome outcome = NearbyGuideClient.ask(transport, "paid-key",
                "gemini-2.5-pro", 37.5665, 126.9780, 0, "주변 편의점", true);

        assertTrue(outcome.isSuccess());
        assertEquals("근처 편의점은 CU 입니다.", outcome.answer);
        assertFalse(outcome.searchUsed);
        assertEquals("gemini-2.5-pro", outcome.model);
        assertEquals(2, transport.urls.size());
        // 다른 모델로 넘어가지 않고 같은 모델에 도구만 빼고 바로 다시 시도한다.
        assertEquals(transport.urls.get(0), transport.urls.get(1));
        assertTrue(transport.urls.get(1).contains("/models/gemini-2.5-pro:"));
        assertTrue(transport.bodies.get(0).contains("google_search"));
        assertFalse(transport.bodies.get(1).contains("google_search"));
        assertTrue(transport.bodies.get(1).contains("주변 편의점"));
    }

    @Test
    public void toolRequest403FallsBackToPlainRequestOnSameModelAndSucceeds() throws Exception {
        FakeTransport transport = new FakeTransport();
        transport.results.add(new NearbyGuideClient.HttpResult(403,
                errorBody("Google Search grounding is not available for this model on the free tier.")));
        transport.results.add(new NearbyGuideClient.HttpResult(200,
                successBody("근처 카페는 앞 블록에 있습니다.", false)));

        NearbyGuideClient.Outcome outcome = NearbyGuideClient.ask(transport, "paid-key",
                "gemini-2.5-pro", 37.5665, 126.9780, 0, "가까운 카페", true);

        assertTrue(outcome.isSuccess());
        assertEquals("gemini-2.5-pro", outcome.model);
        assertEquals(2, transport.urls.size());
        assertEquals(transport.urls.get(0), transport.urls.get(1));
        assertTrue(transport.bodies.get(0).contains("google_search"));
        assertFalse(transport.bodies.get(1).contains("google_search"));
    }

    @Test
    public void searchToolQuota429DisablesToolsForLaterModels() throws Exception {
        FakeTransport transport = new FakeTransport();
        transport.results.add(new NearbyGuideClient.HttpResult(429, searchQuotaBody()));
        transport.results.add(new NearbyGuideClient.HttpResult(429,
                quotaBody("quota exceeded")));
        transport.results.add(new NearbyGuideClient.HttpResult(200,
                successBody("대략 300m 앞에 있습니다.", false)));

        NearbyGuideClient.Outcome outcome = NearbyGuideClient.ask(transport, "paid-key",
                "gemini-2.5-pro", 37.5665, 126.9780, 0, "근처 카페", true);

        assertTrue(outcome.isSuccess());
        assertEquals("gemini-3.5-flash-lite", outcome.model);
        assertFalse(outcome.searchUsed);
        assertEquals(3, transport.urls.size());
        // 1·2번째는 같은 모델(도구 포함 → 도구 없이 재시도), 3번째 모델은 도구를 아예 넣지 않는다.
        assertEquals(transport.urls.get(0), transport.urls.get(1));
        assertTrue(transport.urls.get(0).contains("/models/gemini-2.5-pro:"));
        assertTrue(transport.urls.get(2).contains("/models/gemini-3.5-flash-lite:"));
        assertTrue(transport.bodies.get(0).contains("google_search"));
        assertFalse(transport.bodies.get(1).contains("google_search"));
        assertFalse(transport.bodies.get(2).contains("google_search"));
    }

    @Test
    public void searchUsedIsFalseWhenPaidResponseHasNoGroundingMetadata() throws Exception {
        FakeTransport transport = new FakeTransport();
        transport.results.add(new NearbyGuideClient.HttpResult(200,
                successBody("대략 300m 앞에 있습니다.", false)));

        NearbyGuideClient.Outcome outcome = NearbyGuideClient.ask(transport, "paid-key",
                "gemini-2.5-pro", 37.5665, 126.9780, 0, "근처 카페", true);

        assertTrue(outcome.isSuccess());
        assertFalse(outcome.searchUsed);
    }

    @Test
    public void askFallsBackToNextModelOn429And503ThenSucceeds() throws Exception {
        FakeTransport transport = new FakeTransport();
        transport.results.add(new NearbyGuideClient.HttpResult(429, errorBody("quota exceeded")));
        transport.results.add(new NearbyGuideClient.HttpResult(503, errorBody("busy")));
        transport.results.add(new NearbyGuideClient.HttpResult(200, successBody("여기서 강남역까지 4정거장입니다.", false)));

        NearbyGuideClient.Outcome outcome = NearbyGuideClient.ask(transport, "key-1",
                "gemini-2.5-flash", 37.5665, 126.9780, 0, "여기서 강남역 가는 길");

        assertTrue(outcome.isSuccess());
        assertEquals("gemini-3.1-flash-lite", outcome.model);
        assertEquals(3, transport.urls.size());
        assertTrue(transport.urls.get(0).contains("/models/gemini-2.5-flash:"));
        assertTrue(transport.urls.get(1).contains("/models/gemini-3.5-flash-lite:"));
        assertTrue(transport.urls.get(2).contains("/models/gemini-3.1-flash-lite:"));
        // 무료 모드라 모든 요청에 검색 도구가 없다.
        assertFalse(transport.bodies.get(0).contains("google_search"));
        assertFalse(transport.bodies.get(1).contains("google_search"));
        assertFalse(transport.bodies.get(2).contains("google_search"));
    }

    @Test
    public void askSkipsMissingModelWith404() throws Exception {
        FakeTransport transport = new FakeTransport();
        transport.results.add(new NearbyGuideClient.HttpResult(404,
                errorBody("models/gemini-9.9 is not found")));
        transport.results.add(new NearbyGuideClient.HttpResult(200, successBody("답", false)));

        NearbyGuideClient.Outcome outcome = NearbyGuideClient.ask(transport, "key-1",
                "gemini-9.9", 37.5, 127.0, 0, "주변 주유소");

        assertTrue(outcome.isSuccess());
        assertEquals("gemini-3.5-flash-lite", outcome.model);
        assertEquals(2, transport.urls.size());
    }

    @Test
    public void askUsesPaidProModelFirstWhenSelected() throws Exception {
        FakeTransport transport = new FakeTransport();
        transport.results.add(new NearbyGuideClient.HttpResult(200, successBody("프로 답변", false)));

        NearbyGuideClient.Outcome outcome = NearbyGuideClient.ask(transport, "paid-key",
                "gemini-2.5-pro", 37.5665, 126.9780, 0, "주변 주유소", true);

        assertTrue(outcome.isSuccess());
        assertEquals("gemini-2.5-pro", outcome.model);
        assertTrue(transport.urls.get(0).contains("/models/gemini-2.5-pro:generateContent?key=paid-key"));
        // Pro 모델에는 thinkingBudget 0 을 넣지 않는다.
        assertFalse(transport.bodies.get(0).contains("thinkingBudget"));
        // 유료 모드는 Google 검색 연결 도구를 먼저 시도한다.
        assertTrue(transport.bodies.get(0).contains("google_search"));
    }

    @Test
    public void askRetriesWithoutThinkingWhenThinkingConfigIsRejected() throws Exception {
        FakeTransport transport = new FakeTransport();
        transport.results.add(new NearbyGuideClient.HttpResult(400,
                errorBody("Invalid JSON payload received. Unknown name \"thinkingConfig\"")));
        transport.results.add(new NearbyGuideClient.HttpResult(200, successBody("답", false)));

        NearbyGuideClient.Outcome outcome = NearbyGuideClient.ask(transport, "key-1",
                "gemini-2.5-flash", 37.5, 127.0, 0, "주변 주유소");

        assertTrue(outcome.isSuccess());
        assertEquals(2, transport.urls.size());
        assertTrue(transport.bodies.get(0).contains("thinkingConfig"));
        assertFalse(transport.bodies.get(1).contains("thinkingConfig"));
        assertFalse(transport.bodies.get(1).contains("google_search"));
    }

    @Test
    public void askStopsImmediatelyOnApiKeyError() throws Exception {
        FakeTransport transport = new FakeTransport();
        transport.results.add(new NearbyGuideClient.HttpResult(400,
                errorBody("API key not valid. Please pass a valid API key.")));

        NearbyGuideClient.Outcome outcome = NearbyGuideClient.ask(transport, "bad-key",
                "gemini-2.5-flash", 37.5, 127.0, 0, "주변 주유소");

        assertFalse(outcome.isSuccess());
        assertNull(outcome.answer);
        assertTrue(outcome.error.contains("API 키가 거절"));
        assertEquals(1, transport.urls.size());
    }

    @Test
    public void askFailsWithoutKeyAndDoesNotCallTransport() {
        FakeTransport transport = new FakeTransport();
        NearbyGuideClient.Outcome outcome = NearbyGuideClient.ask(transport, "  ",
                "gemini-2.5-flash", 37.5, 127.0, 0, "주변 주유소");
        assertFalse(outcome.isSuccess());
        assertTrue(outcome.error.contains("API 키"));
        assertTrue(transport.urls.isEmpty());
    }

    @Test
    public void askRejectsEmptyQuestion() {
        FakeTransport transport = new FakeTransport();
        NearbyGuideClient.Outcome outcome = NearbyGuideClient.ask(transport, "key",
                "gemini-2.5-flash", 37.5, 127.0, 0, "   ");
        assertFalse(outcome.isSuccess());
        assertTrue(outcome.error.contains("질문"));
        assertTrue(transport.urls.isEmpty());
    }

    @Test
    public void askReportsConnectionFailureWhenTransportThrows() {
        FakeTransport transport = new FakeTransport();
        transport.throwOnCall = new RuntimeException("timeout");
        NearbyGuideClient.Outcome outcome = NearbyGuideClient.ask(transport, "key",
                "gemini-2.5-flash", 37.5, 127.0, 0, "주변 주유소");
        assertFalse(outcome.isSuccess());
        assertTrue(outcome.error.contains("연결하지 못했습니다"));
        assertTrue(outcome.error.contains("timeout"));
        assertEquals(1, transport.urls.size());
    }

    @Test
    public void askFailsWhenAllModelsReturnEmptyAnswer() throws Exception {
        FakeTransport transport = new FakeTransport();
        enqueue(transport, NearbyGuideClient.FALLBACK_MODELS.length, 200, successBody("   ", false));
        NearbyGuideClient.Outcome outcome = NearbyGuideClient.ask(transport, "key",
                NearbyGuideClient.FREE_DEFAULT_MODEL, 37.5, 127.0, 0, "주변 주유소");
        assertFalse(outcome.isSuccess());
        assertTrue(outcome.error.contains("5개 모델"));
        assertEquals(5, transport.urls.size());
    }

    @Test
    public void askFailsOnPromptBlock() throws Exception {
        FakeTransport transport = new FakeTransport();
        String blocked = new JSONObject().put("promptFeedback",
                new JSONObject().put("blockReason", "SAFETY")).toString();
        transport.results.add(new NearbyGuideClient.HttpResult(200, blocked));
        NearbyGuideClient.Outcome outcome = NearbyGuideClient.ask(transport, "key",
                "gemini-2.5-flash", 37.5, 127.0, 0, "주변 주유소");
        assertFalse(outcome.isSuccess());
        assertTrue(outcome.error.contains("SAFETY"));
    }

    @Test
    public void allModelsRateLimitedErrorNamesModelHttpStatusAndApiCore() throws Exception {
        FakeTransport transport = new FakeTransport();
        enqueue(transport, NearbyGuideClient.FALLBACK_MODELS.length, 429,
                quotaBody("You exceeded your current quota, please check your plan and billing details. "
                        + "For more information on this error, head to: "
                        + "https://ai.google.dev/gemini-api/docs/rate-limits."));

        NearbyGuideClient.Outcome outcome = NearbyGuideClient.ask(transport, "free-key",
                NearbyGuideClient.FREE_DEFAULT_MODEL, 37.5, 127.0, 0, "주변 주유소");

        assertFalse(outcome.isSuccess());
        assertNotNull(outcome.error);
        assertTrue(outcome.error, outcome.error.contains("5개 모델 모두 실패"));
        assertTrue(outcome.error, outcome.error.contains("5개 한도 초과"));
        assertTrue(outcome.error, outcome.error.contains("모델 한도(HTTP 429)"));
        assertTrue(outcome.error, outcome.error.contains("gemini-3.5-flash-lite"));
        assertTrue(outcome.error, outcome.error.contains("You exceeded your current quota"));
        // 긴 안내 문장과 URL 은 잘라 낸다.
        assertFalse(outcome.error, outcome.error.contains("https://"));
        assertFalse(outcome.error, outcome.error.contains("For more information"));
    }

    @Test
    public void paidSearchToolQuota429ThenPlain429ErrorNamesBothStages() throws Exception {
        FakeTransport transport = new FakeTransport();
        transport.results.add(new NearbyGuideClient.HttpResult(429, searchQuotaBody()));
        transport.results.add(new NearbyGuideClient.HttpResult(429,
                quotaBody("You exceeded your current quota, please check your plan and billing details.")));
        // 검색 도구가 막힌 뒤 남은 5개 모델은 도구 없이 429
        enqueue(transport, 5, 429,
                quotaBody("You exceeded your current quota, please check your plan and billing details."));

        NearbyGuideClient.Outcome outcome = NearbyGuideClient.ask(transport, "paid-key",
                "gemini-2.5-pro", 37.5, 127.0, 0, "주변 주유소", true);

        assertFalse(outcome.isSuccess());
        // 2.5-pro: 도구(429) + 도구 없이(429) = 2회, 나머지 5개 모델은 도구 없이 1회씩 = 7회
        assertEquals(7, transport.urls.size());
        assertTrue(outcome.error, outcome.error.contains("6개 모델 모두 실패"));
        assertTrue(outcome.error, outcome.error.contains("6개 한도 초과"));
        assertTrue(outcome.error, outcome.error.contains("검색 도구 한도(HTTP 429)"));
        assertTrue(outcome.error, outcome.error.contains("도구 없이 재시도도 모델 한도(HTTP 429)"));
        assertTrue(outcome.error, outcome.error.contains("gemini-2.5-pro"));
        // 두 번째 모델부터는 도구를 아예 보내지 않는다.
        for (int i = 2; i < transport.bodies.size(); i++) {
            assertFalse(transport.bodies.get(i).contains("google_search"));
        }
    }

    @Test
    public void shortApiReasonCollapsesWhitespaceAndTruncates() {
        assertEquals("You exceeded your current quota, please check your plan and billing details.",
                NearbyGuideClient.shortApiReason(
                        "You exceeded your current quota, please check your plan\nand billing details. "
                                + "For more information on this error, head to: "
                                + "https://ai.google.dev/gemini-api/docs/rate-limits."));
        assertEquals("", NearbyGuideClient.shortApiReason(null));
        assertEquals("", NearbyGuideClient.shortApiReason("  "));
        String longMessage = new String(new char[200]).replace('\0', 'a');
        String shortened = NearbyGuideClient.shortApiReason(longMessage);
        assertEquals(120, shortened.length());
        assertTrue(shortened.endsWith("…"));
    }

    @Test
    public void mentionsSearchToolQuotaDetectsGroundingBodies() throws Exception {
        assertTrue(NearbyGuideClient.mentionsSearchToolQuota(searchQuotaBody()));
        assertTrue(NearbyGuideClient.mentionsSearchToolQuota(
                "Quota exceeded for metric: google_search_requests_free_tier"));
        assertFalse(NearbyGuideClient.mentionsSearchToolQuota(
                quotaBody("You exceeded your current quota, please check your plan and billing details.")));
    }

    @Test
    public void parseAnswerExtractsOnlyModelText() throws Exception {
        String body = successBody("**편의점**은 앞에 있습니다.", true);
        assertEquals("**편의점**은 앞에 있습니다.", NearbyGuideClient.parseAnswer(body));
        assertEquals("", NearbyGuideClient.parseAnswer("not json"));
    }

    @Test
    public void modelsToTryDeduplicatesAndNormalizesModelPrefix() {
        List<String> models = NearbyGuideClient.modelsToTry("models/gemini-2.5-pro");
        assertEquals("gemini-2.5-pro", models.get(0));
        assertEquals("gemini-3.5-flash-lite", models.get(1));
        assertEquals(6, models.size());
        List<String> free = NearbyGuideClient.modelsToTry("gemini-2.0-flash");
        assertEquals("gemini-2.0-flash", free.get(0));
        assertEquals(6, free.size());
        List<String> defaults = NearbyGuideClient.modelsToTry("");
        assertEquals(5, defaults.size());
        assertEquals(NearbyGuideClient.FREE_DEFAULT_MODEL, defaults.get(0));
        assertEquals("gemini-3.5-flash-lite", NearbyGuideClient.FREE_DEFAULT_MODEL);
        // 같은 모델을 주면 중복을 빼고 그 모델을 맨 앞에 둔다.
        List<String> same = NearbyGuideClient.modelsToTry(NearbyGuideClient.FREE_DEFAULT_MODEL);
        assertEquals(5, same.size());
        assertEquals("gemini-3.5-flash-lite", same.get(0));
    }
}
