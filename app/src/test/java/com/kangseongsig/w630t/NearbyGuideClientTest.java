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
 * 1.0.4 — 주변·길 안내 Gemini 클라이언트(NearbyGuideClient) 시험:
 * 요청 본문(google_search 도구) · 도구 미지원 폴백 · 모델 폴백 · 응답 파싱.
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
    public void askSendsGoogleSearchToolAndReportsGroundedAnswer() throws Exception {
        FakeTransport transport = new FakeTransport();
        transport.results.add(new NearbyGuideClient.HttpResult(200,
                successBody("근처 GS칼텍스가 가장 가깝고 쌉니다.", true)));

        NearbyGuideClient.Outcome outcome = NearbyGuideClient.ask(transport, "key-1",
                "gemini-2.5-flash", 37.5665, 126.9780, 15.0, "가장 가까운 싼 주유소");

        assertTrue(outcome.isSuccess());
        assertEquals("근처 GS칼텍스가 가장 가깝고 쌉니다.", outcome.answer);
        assertTrue(outcome.searchUsed);
        assertEquals("gemini-2.5-flash", outcome.model);
        assertEquals(1, transport.urls.size());
        assertTrue(transport.urls.get(0).startsWith(
                "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent"));
        assertTrue(transport.urls.get(0).endsWith("?key=key-1"));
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
                "gemini-2.0-flash", 37.5665, 126.9780, 0, "주변 편의점");

        assertTrue(outcome.isSuccess());
        assertEquals("근처 편의점은 CU 입니다.", outcome.answer);
        assertFalse(outcome.searchUsed);
        assertEquals(2, transport.urls.size());
        assertEquals(transport.urls.get(0), transport.urls.get(1));
        assertTrue(transport.bodies.get(0).contains("google_search"));
        assertFalse(transport.bodies.get(1).contains("google_search"));
        assertTrue(transport.bodies.get(1).contains("주변 편의점"));
    }

    @Test
    public void searchUsedIsFalseWhenResponseHasNoGroundingMetadata() throws Exception {
        FakeTransport transport = new FakeTransport();
        transport.results.add(new NearbyGuideClient.HttpResult(200,
                successBody("대략 300m 앞에 있습니다.", false)));

        NearbyGuideClient.Outcome outcome = NearbyGuideClient.ask(transport, "key-1",
                "gemini-2.5-flash", 37.5665, 126.9780, 0, "근처 카페");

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
        assertEquals("gemini-flash-latest", outcome.model);
        assertEquals(3, transport.urls.size());
        assertTrue(transport.urls.get(0).contains("/models/gemini-2.5-flash:"));
        assertTrue(transport.urls.get(1).contains("/models/gemini-2.0-flash:"));
        assertTrue(transport.urls.get(2).contains("/models/gemini-flash-latest:"));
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
        assertEquals("gemini-2.5-flash", outcome.model);
        assertEquals(2, transport.urls.size());
    }

    @Test
    public void askUsesPaidProModelFirstWhenSelected() throws Exception {
        FakeTransport transport = new FakeTransport();
        transport.results.add(new NearbyGuideClient.HttpResult(200, successBody("프로 답변", false)));

        NearbyGuideClient.Outcome outcome = NearbyGuideClient.ask(transport, "paid-key",
                "gemini-2.5-pro", 37.5665, 126.9780, 0, "주변 주유소");

        assertTrue(outcome.isSuccess());
        assertEquals("gemini-2.5-pro", outcome.model);
        assertTrue(transport.urls.get(0).contains("/models/gemini-2.5-pro:generateContent?key=paid-key"));
        // Pro 모델에는 thinkingBudget 0 을 넣지 않는다.
        assertFalse(transport.bodies.get(0).contains("thinkingBudget"));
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
        assertTrue(transport.bodies.get(1).contains("google_search"));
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
        for (int i = 0; i < 3; i++) {
            transport.results.add(new NearbyGuideClient.HttpResult(200, successBody("   ", false)));
        }
        NearbyGuideClient.Outcome outcome = NearbyGuideClient.ask(transport, "key",
                "gemini-2.5-flash", 37.5, 127.0, 0, "주변 주유소");
        assertFalse(outcome.isSuccess());
        assertTrue(outcome.error.contains("3개 모델"));
        assertEquals(3, transport.urls.size());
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
    public void parseAnswerExtractsOnlyModelText() throws Exception {
        String body = successBody("**편의점**은 앞에 있습니다.", true);
        assertEquals("**편의점**은 앞에 있습니다.", NearbyGuideClient.parseAnswer(body));
        assertEquals("", NearbyGuideClient.parseAnswer("not json"));
    }

    @Test
    public void modelsToTryDeduplicatesAndNormalizesModelPrefix() {
        List<String> models = NearbyGuideClient.modelsToTry("models/gemini-2.5-pro");
        assertEquals("gemini-2.5-pro", models.get(0));
        assertEquals("gemini-2.5-flash", models.get(1));
        assertEquals(4, models.size());
        List<String> free = NearbyGuideClient.modelsToTry("gemini-2.0-flash");
        assertEquals("gemini-2.0-flash", free.get(0));
        assertEquals(3, free.size());
        assertEquals(3, NearbyGuideClient.modelsToTry("").size());
    }
}
