package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 1.0.3 — 회의록 Gemini 클라이언트 시험(Files API 업로드 → generateContent → 삭제 흐름).
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class MeetingMinutesClientTest {

    private static final String UPLOAD_URL = "https://upload.example.test/u1";
    private static final String FILE_URI = "https://generativelanguage.googleapis.com/v1beta/files/f1";

    @After
    public void tearDown() {
        MeetingMinutesClient.pollIntervalMs = 1000L;
    }

    /** 호출 순서와 요청 내용을 기록하는 가짜 전송. */
    private static final class FakeTransport implements MeetingMinutesClient.Transport {
        final List<String> calls = new ArrayList<>();
        final List<String> generateUrls = new ArrayList<>();
        final List<String> postBodies = new ArrayList<>();
        final List<String> postContentTypes = new ArrayList<>();
        final List<Map<String, String>> postHeaders = new ArrayList<>();
        MeetingMinutesClient.HttpResult startResult =
                new MeetingMinutesClient.HttpResult(200, "{}",
                        singleHeader("x-goog-upload-url", UPLOAD_URL));
        MeetingMinutesClient.HttpResult uploadResult = uploadOk("files/f1", FILE_URI, "ACTIVE");
        MeetingMinutesClient.HttpResult pollResult = new MeetingMinutesClient.HttpResult(200,
                "{\"name\":\"files/f1\",\"uri\":\"" + FILE_URI + "\",\"state\":\"ACTIVE\"}");
        final List<MeetingMinutesClient.HttpResult> generateResults = new ArrayList<>();
        int deleteCount = 0;

        @Override
        public MeetingMinutesClient.HttpResult post(String url, Map<String, String> headers,
                                                   byte[] body, String contentType) {
            postBodies.add(new String(body == null ? new byte[0] : body, StandardCharsets.UTF_8));
            postContentTypes.add(contentType);
            postHeaders.add(headers == null ? new HashMap<String, String>() : headers);
            if (url.startsWith(MeetingMinutesClient.UPLOAD_ENDPOINT)) {
                calls.add("start");
                return startResult;
            }
            if (url.startsWith("https://upload.example.test/")) {
                calls.add("upload");
                return uploadResult;
            }
            calls.add("generate");
            generateUrls.add(url);
            if (generateResults.isEmpty()) {
                return new MeetingMinutesClient.HttpResult(500, "{}");
            }
            return generateResults.remove(0);
        }

        @Override
        public MeetingMinutesClient.HttpResult get(String url, Map<String, String> headers) {
            calls.add("poll");
            return pollResult;
        }

        @Override
        public MeetingMinutesClient.HttpResult delete(String url, Map<String, String> headers) {
            calls.add("delete");
            deleteCount++;
            return new MeetingMinutesClient.HttpResult(200, "{}");
        }
    }

    private static Map<String, String> singleHeader(String key, String value) {
        Map<String, String> map = new HashMap<>();
        map.put(key, value);
        return map;
    }

    private static MeetingMinutesClient.HttpResult uploadOk(String name, String uri, String state) {
        try {
            JSONObject file = new JSONObject().put("name", name).put("uri", uri).put("state", state);
            return new MeetingMinutesClient.HttpResult(200,
                    new JSONObject().put("file", file).toString());
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static MeetingMinutesClient.HttpResult generateOk(String text) {
        try {
            JSONObject part = new JSONObject().put("text", text);
            JSONObject content = new JSONObject().put("parts", new JSONArray().put(part));
            JSONObject candidate = new JSONObject().put("finishReason", "STOP").put("content", content);
            return new MeetingMinutesClient.HttpResult(200,
                    new JSONObject().put("candidates", new JSONArray().put(candidate)).toString());
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static String minutesJson() {
        return "{\"summary\":\"회의 요약\",\"decisions\":[\"결정1\"],"
                + "\"action_items\":[\"김: 할 일\"],\"full_notes\":\"전체 내용\"}";
    }

    private static byte[] audio() {
        return new byte[]{1, 2, 3, 4, 5, 6, 7, 8};
    }

    @Test
    public void fullFlowUploadsGeneratesParsesAndDeletes() {
        FakeTransport fake = new FakeTransport();
        fake.generateResults.add(generateOk(minutesJson()));

        MeetingMinutesClient.Outcome outcome = MeetingMinutesClient.summarize(fake, "test-key",
                audio(), "audio/mp4", "m1.m4a", "");

        assertTrue(outcome.isSuccess());
        assertEquals("gemini-2.5-flash", outcome.model);
        assertEquals("회의 요약", outcome.minutes.summary);
        assertEquals("결정1", outcome.minutes.decisions.get(0));
        assertEquals("김: 할 일", outcome.minutes.actionItems.get(0));
        assertEquals("전체 내용", outcome.minutes.fullNotes);

        assertEquals(4, fake.calls.size());
        assertEquals("start", fake.calls.get(0));
        assertEquals("upload", fake.calls.get(1));
        assertEquals("generate", fake.calls.get(2));
        assertEquals("delete", fake.calls.get(3));
        assertEquals(1, fake.deleteCount);

        // start 요청: resumable 헤더와 메타데이터
        Map<String, String> startHeaders = fake.postHeaders.get(0);
        assertEquals("resumable", startHeaders.get("X-Goog-Upload-Protocol"));
        assertEquals("start", startHeaders.get("X-Goog-Upload-Command"));
        assertEquals("8", startHeaders.get("X-Goog-Upload-Header-Content-Length"));
        assertEquals("audio/mp4", startHeaders.get("X-Goog-Upload-Header-Content-Type"));
        assertTrue(fake.postBodies.get(0).contains("m1.m4a"));

        // 업로드 요청
        assertEquals("upload, finalize", fake.postHeaders.get(1).get("X-Goog-Upload-Command"));
        assertEquals("0", fake.postHeaders.get(1).get("X-Goog-Upload-Offset"));
        assertEquals("audio/mp4", fake.postContentTypes.get(1));

        // 생성 요청: fileUri 와 지시문
        assertTrue(fake.generateUrls.get(0).contains("gemini-2.5-flash:generateContent"));
        assertTrue(fake.generateUrls.get(0).contains("key=test-key"));
        // Android의 JSONObject 는 '/' 를 '\/' 로 적으므로 되돌려 확인한다.
        String body = fake.postBodies.get(2).replace("\\/", "/");
        assertTrue(body.contains(FILE_URI));
        assertTrue(body.contains("audio/mp4"));
        assertTrue(body.contains("summary"));
        assertTrue(fake.calls.get(3).equals("delete"));
    }

    @Test
    public void pollsProcessingFileUntilActive() {
        MeetingMinutesClient.pollIntervalMs = 0L;
        FakeTransport fake = new FakeTransport();
        fake.uploadResult = uploadOk("files/f1", "", "PROCESSING");
        fake.generateResults.add(generateOk(minutesJson()));

        MeetingMinutesClient.Outcome outcome = MeetingMinutesClient.summarize(fake, "k",
                audio(), "audio/mp4", "m.m4a", "");

        assertTrue(outcome.isSuccess());
        assertTrue(fake.calls.contains("poll"));
        int pollIndex = fake.calls.indexOf("poll");
        int generateIndex = fake.calls.indexOf("generate");
        assertTrue(pollIndex >= 0 && generateIndex > pollIndex);
    }

    @Test
    public void fallsBackToNextModelOnServerError() {
        FakeTransport fake = new FakeTransport();
        fake.generateResults.add(new MeetingMinutesClient.HttpResult(503,
                "{\"error\":{\"message\":\"busy\"}}"));
        fake.generateResults.add(generateOk(minutesJson()));

        MeetingMinutesClient.Outcome outcome = MeetingMinutesClient.summarize(fake, "k",
                audio(), "audio/mp4", "m.m4a", "");

        assertTrue(outcome.isSuccess());
        assertEquals("gemini-2.0-flash", outcome.model);
        assertEquals(2, fake.generateUrls.size());
        assertTrue(fake.generateUrls.get(1).contains("gemini-2.0-flash"));
    }

    @Test
    public void triesRememberedModelFirst() {
        FakeTransport fake = new FakeTransport();
        fake.generateResults.add(generateOk(minutesJson()));

        MeetingMinutesClient.Outcome outcome = MeetingMinutesClient.summarize(fake, "k",
                audio(), "audio/mp4", "m.m4a", "gemini-2.0-flash");

        assertTrue(outcome.isSuccess());
        assertEquals("gemini-2.0-flash", outcome.model);
        assertTrue(fake.generateUrls.get(0).contains("gemini-2.0-flash"));
    }

    @Test
    public void allModelsFailingReportsTriedCount() {
        FakeTransport fake = new FakeTransport();
        for (int i = 0; i < 3; i++) {
            fake.generateResults.add(new MeetingMinutesClient.HttpResult(503, "{}"));
        }

        MeetingMinutesClient.Outcome outcome = MeetingMinutesClient.summarize(fake, "k",
                audio(), "audio/mp4", "m.m4a", "");

        assertFalse(outcome.isSuccess());
        assertNotNull(outcome.error);
        assertTrue(outcome.error.contains("3개 모델 모두 실패"));
        assertEquals(3, fake.generateUrls.size());
        assertEquals(1, fake.deleteCount);
    }

    @Test
    public void authFailureStopsImmediately() {
        FakeTransport fake = new FakeTransport();
        fake.generateResults.add(new MeetingMinutesClient.HttpResult(403,
                "{\"error\":{\"message\":\"API key not valid\"}}"));

        MeetingMinutesClient.Outcome outcome = MeetingMinutesClient.summarize(fake, "bad",
                audio(), "audio/mp4", "m.m4a", "");

        assertFalse(outcome.isSuccess());
        assertTrue(outcome.error.contains("API 키"));
        assertEquals(1, fake.generateUrls.size());
    }

    @Test
    public void modelMissingMovesToNextModel() {
        FakeTransport fake = new FakeTransport();
        fake.generateResults.add(new MeetingMinutesClient.HttpResult(404,
                "{\"error\":{\"message\":\"models/x is not found\"}}"));
        fake.generateResults.add(generateOk(minutesJson()));

        MeetingMinutesClient.Outcome outcome = MeetingMinutesClient.summarize(fake, "k",
                audio(), "audio/mp4", "m.m4a", "");

        assertTrue(outcome.isSuccess());
        assertEquals(2, fake.generateUrls.size());
    }

    @Test
    public void emptyAnswerWithMaxTokensFallsBack() {
        FakeTransport fake = new FakeTransport();
        fake.generateResults.add(generateOk(""));
        fake.generateResults.add(generateOk(minutesJson()));

        MeetingMinutesClient.Outcome outcome = MeetingMinutesClient.summarize(fake, "k",
                audio(), "audio/mp4", "m.m4a", "");

        assertTrue(outcome.isSuccess());
        assertEquals(2, fake.generateUrls.size());
    }

    @Test
    public void uploadFailureAbortsBeforeGenerating() {
        FakeTransport fake = new FakeTransport();
        fake.startResult = new MeetingMinutesClient.HttpResult(403,
                "{\"error\":{\"message\":\"API key not valid\"}}");

        MeetingMinutesClient.Outcome outcome = MeetingMinutesClient.summarize(fake, "bad",
                audio(), "audio/mp4", "m.m4a", "");

        assertFalse(outcome.isSuccess());
        assertTrue(outcome.error.contains("녹음 업로드에 실패"));
        assertTrue(fake.generateUrls.isEmpty());
        assertEquals(0, fake.deleteCount);
    }

    @Test
    public void uploadFinalizeFailureReportsError() {
        FakeTransport fake = new FakeTransport();
        fake.uploadResult = new MeetingMinutesClient.HttpResult(500,
                "{\"error\":{\"message\":\"internal\"}}");

        MeetingMinutesClient.Outcome outcome = MeetingMinutesClient.summarize(fake, "k",
                audio(), "audio/mp4", "m.m4a", "");

        assertFalse(outcome.isSuccess());
        assertTrue(outcome.error.contains("HTTP 500"));
        assertTrue(fake.generateUrls.isEmpty());
    }

    @Test
    public void missingKeyOrAudioFailsFast() {
        FakeTransport fake = new FakeTransport();
        MeetingMinutesClient.Outcome noKey = MeetingMinutesClient.summarize(fake, "  ",
                audio(), "audio/mp4", "m.m4a", "");
        assertFalse(noKey.isSuccess());
        assertTrue(noKey.error.contains("API 키"));

        MeetingMinutesClient.Outcome noAudio = MeetingMinutesClient.summarize(fake, "k",
                new byte[0], "audio/mp4", "m.m4a", "");
        assertFalse(noAudio.isSuccess());
        assertTrue(fake.calls.isEmpty());
    }

    @Test
    public void plainTextAnswerBecomesFullNotes() {
        FakeTransport fake = new FakeTransport();
        fake.generateResults.add(generateOk("그냥 글로 정리된 회의 내용입니다."));

        MeetingMinutesClient.Outcome outcome = MeetingMinutesClient.summarize(fake, "k",
                audio(), "audio/mp4", "m.m4a", "");

        assertTrue(outcome.isSuccess());
        assertNull(null);
        assertEquals("그냥 글로 정리된 회의 내용입니다.", outcome.minutes.fullNotes);
    }

    @Test
    public void generateBodyAndPromptContainRequiredParts() throws Exception {
        JSONObject body = MeetingMinutesClient.buildGenerateBody(FILE_URI, "audio/mp4",
                "gemini-2.5-flash");
        JSONArray parts = body.getJSONArray("contents").getJSONObject(0).getJSONArray("parts");
        JSONObject fileData = parts.getJSONObject(0).getJSONObject("fileData");
        assertEquals(FILE_URI, fileData.getString("fileUri"));
        assertEquals("audio/mp4", fileData.getString("mimeType"));
        String prompt = parts.getJSONObject(1).getString("text");
        assertTrue(prompt.contains("summary"));
        assertTrue(prompt.contains("decisions"));
        assertTrue(prompt.contains("action_items"));
        assertTrue(prompt.contains("full_notes"));
        assertTrue(prompt.contains("한국어"));
        assertEquals(MeetingMinutesClient.MAX_OUTPUT_TOKENS,
                body.getJSONObject("generationConfig").getInt("maxOutputTokens"));
    }

    @Test
    public void orderedModelsDeduplicates() {
        List<String> models = MeetingMinutesClient.orderedModels("models/gemini-2.0-flash");
        assertEquals("gemini-2.0-flash", models.get(0));
        assertEquals(3, models.size());
        assertEquals(3, MeetingMinutesClient.orderedModels(null).size());
        assertEquals(3, MeetingMinutesClient.orderedModels("gemini-2.5-flash").size());
    }
}
