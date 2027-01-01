package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 1.0.11 — 한글 발음 표기 REST 조회(글 질문) 검증.
 * 사진 없이 글만 보내는지, 기존 사진 질문과 같은 모델 폴백·파싱 규칙을 쓰는지, 실패는 빈 답으로 끝나는지.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class PronunciationAskTest {

    private static final String SENTENCE = "Where is the restroom?";

    private static final class FakeTransport implements GeminiPhotoAsk.Transport {
        final List<String> posts = new ArrayList<>();
        final List<String> bodies = new ArrayList<>();
        final Map<String, GeminiPhotoAsk.HttpResult> byModel = new HashMap<>();
        GeminiPhotoAsk.HttpResult listResult = new GeminiPhotoAsk.HttpResult(200, "{}");

        FakeTransport model(String name, GeminiPhotoAsk.HttpResult result) {
            byModel.put(name, result);
            return this;
        }

        @Override
        public GeminiPhotoAsk.HttpResult get(String url) {
            return listResult;
        }

        @Override
        public GeminiPhotoAsk.HttpResult post(String url, String body) {
            int start = url.indexOf("/models/") + "/models/".length();
            int end = url.indexOf(":generateContent");
            String model = url.substring(start, end);
            posts.add(model);
            bodies.add(body);
            GeminiPhotoAsk.HttpResult result = byModel.get(model);
            return result != null ? result : new GeminiPhotoAsk.HttpResult(404, "{\"error\":{\"message\":\"not found\"}}");
        }
    }

    private static String okBody(String answer) {
        return "{\"candidates\":[{\"finishReason\":\"STOP\",\"content\":{\"parts\":[{\"text\":\""
                + answer + "\"}]}}]}";
    }

    @Before
    public void setUp() {
        PronunciationHint.clearCacheForTest();
    }

    @Test
    public void textRequestHasNoPhotoAndAsksOnlyForPronunciation() throws Exception {
        FakeTransport transport = new FakeTransport()
                .model("gemini-2.5-flash", new GeminiPhotoAsk.HttpResult(200, okBody("발음: 웨어 이즈 더 레스트룸?")));

        String pronunciation = PronunciationAsk.askWithTransport("test-key", "",
                SENTENCE, transport);

        assertEquals("웨어 이즈 더 레스트룸?", pronunciation);
        assertEquals(1, transport.posts.size());
        JSONObject body = new JSONObject(transport.bodies.get(0));
        JSONArray parts = body.getJSONArray("contents").getJSONObject(0).getJSONArray("parts");
        assertEquals("사진 없이 글 한 조각만 보낸다", 1, parts.length());
        String prompt = parts.getJSONObject(0).getString("text");
        assertTrue(prompt.contains(SENTENCE));
        assertTrue("번역이 아니라 발음만 요청", prompt.contains("한국어 발음"));
        assertFalse("inlineData(사진) 없음", parts.getJSONObject(0).has("inlineData"));
        assertEquals(200, body.getJSONObject("generationConfig").getInt("maxOutputTokens"));
    }

    @Test
    public void modelFallbackUsesSameRulesAsPhotoAsk() {
        FakeTransport transport = new FakeTransport()
                .model("gemini-2.5-flash", new GeminiPhotoAsk.HttpResult(429, "{\"error\":{\"message\":\"quota\"}}"))
                .model("gemini-2.0-flash", new GeminiPhotoAsk.HttpResult(200, okBody("웨어 이즈 더 레스트룸?")));

        String pronunciation = PronunciationAsk.askWithTransport("test-key", "", SENTENCE, transport);

        assertEquals("다음 모델로 넘어가 발음을 받는다", "웨어 이즈 더 레스트룸?", pronunciation);
        assertEquals(2, transport.posts.size());
        assertEquals("gemini-2.5-flash", transport.posts.get(0));
        assertEquals("gemini-2.0-flash", transport.posts.get(1));
    }

    @Test
    public void failureAndExplanationOnlyAnswersBecomeEmpty() {
        FakeTransport failing = new FakeTransport()
                .model("gemini-2.5-flash", new GeminiPhotoAsk.HttpResult(403, "{\"error\":{\"message\":\"API key not valid\"}}"));
        assertEquals("실패는 빈 답(조용히 생략)", "",
                PronunciationAsk.askWithTransport("bad-key", "", SENTENCE, failing));

        FakeTransport english = new FakeTransport()
                .model("gemini-2.5-flash", new GeminiPhotoAsk.HttpResult(200, okBody("where is the restroom")));
        assertEquals("한글이 없는 답은 쓰지 않는다", "",
                PronunciationAsk.askWithTransport("test-key", "", SENTENCE, english));
    }

    @Test
    public void emptyApiKeySkipsWithoutNetwork() {
        FakeTransport transport = new FakeTransport();
        assertEquals("", PronunciationAsk.askWithTransport("", "", SENTENCE, transport));
    }
}
