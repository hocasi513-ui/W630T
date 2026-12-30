package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.app.Notification;
import android.app.NotificationManager;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowNotificationManager;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 1.0.3 — 회의록 정리 실행기(MeetingSummaryRunner) 시험.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class MeetingSummaryRunnerTest {

    private Application app;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        MeetingSummaryRunner.transportOverride = null;
        deleteRecursive(MeetingStore.dir(app));
        Prefs.setApiKey(app, "");
        Prefs.setMinutesModel(app, "");
    }

    @After
    public void tearDown() {
        MeetingSummaryRunner.transportOverride = null;
        Prefs.setApiKey(app, "");
        Prefs.setMinutesModel(app, "");
    }

    private static void deleteRecursive(File file) {
        if (file == null || !file.exists()) {
            return;
        }
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                deleteRecursive(child);
            }
        }
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    /** 성공/실패를 정해 둔 가짜 전송. */
    private static final class ScriptedTransport implements MeetingMinutesClient.Transport {
        final boolean success;
        final CountDownLatch generateCalled;
        final String minutesText;

        ScriptedTransport(boolean success, String minutesText, CountDownLatch generateCalled) {
            this.success = success;
            this.minutesText = minutesText;
            this.generateCalled = generateCalled;
        }

        @Override
        public MeetingMinutesClient.HttpResult post(String url, Map<String, String> headers,
                                                   byte[] body, String contentType) throws Exception {
            if (url.startsWith(MeetingMinutesClient.UPLOAD_ENDPOINT)) {
                Map<String, String> h = new HashMap<>();
                h.put("x-goog-upload-url", "https://upload.example.test/u1");
                return new MeetingMinutesClient.HttpResult(200, "{}", h);
            }
            if (url.startsWith("https://upload.example.test/")) {
                JSONObject file = new JSONObject().put("name", "files/f1")
                        .put("uri", "https://gen.example.test/f1").put("state", "ACTIVE");
                return new MeetingMinutesClient.HttpResult(200,
                        new JSONObject().put("file", file).toString());
            }
            if (generateCalled != null) {
                generateCalled.countDown();
            }
            if (!success) {
                return new MeetingMinutesClient.HttpResult(503, "{\"error\":{\"message\":\"busy\"}}");
            }
            JSONObject part = new JSONObject().put("text", minutesText);
            JSONObject content = new JSONObject().put("parts", new JSONArray().put(part));
            JSONObject candidate = new JSONObject().put("finishReason", "STOP")
                    .put("content", content);
            return new MeetingMinutesClient.HttpResult(200,
                    new JSONObject().put("candidates", new JSONArray().put(candidate)).toString());
        }

        @Override
        public MeetingMinutesClient.HttpResult get(String url, Map<String, String> headers) {
            return new MeetingMinutesClient.HttpResult(200, "{}");
        }

        @Override
        public MeetingMinutesClient.HttpResult delete(String url, Map<String, String> headers) {
            return new MeetingMinutesClient.HttpResult(200, "{}");
        }
    }

    private MeetingRecord saveRecordWithAudio(String id) throws Exception {
        MeetingRecord record = new MeetingRecord(id, "회의 " + id, 1700000000000L, 62000L,
                id + ".m4a");
        MeetingStore.upsert(app, record);
        File audio = MeetingStore.audioFile(app, id + ".m4a");
        try (FileOutputStream out = new FileOutputStream(audio)) {
            out.write("fake-audio-bytes".getBytes(StandardCharsets.UTF_8));
        }
        return record;
    }

    @Test
    public void noApiKeyMarksError() throws Exception {
        saveRecordWithAudio("m1");
        MeetingSummaryRunner.runBlocking(app, "m1");
        MeetingRecord record = MeetingStore.get(app, "m1");
        assertNotNull(record);
        assertEquals(MeetingRecord.STATUS_ERROR, record.status);
        assertTrue(record.error.contains("Gemini API 키가 없습니다"));
        assertNull(record.minutes);
    }

    @Test
    public void missingAudioMarksError() {
        Prefs.setApiKey(app, "test-key");
        MeetingStore.upsert(app, new MeetingRecord("m2", "회의", 1000L, 5000L, "m2.m4a"));
        MeetingSummaryRunner.runBlocking(app, "m2");
        MeetingRecord record = MeetingStore.get(app, "m2");
        assertEquals(MeetingRecord.STATUS_ERROR, record.status);
        assertTrue(record.error.contains("녹음 파일을 찾을 수 없습니다"));
    }

    @Test
    public void successSavesMinutesAndNotifies() throws Exception {
        Prefs.setApiKey(app, "test-key");
        saveRecordWithAudio("m3");
        String text = "{\"summary\":\"요약 저장됨\",\"decisions\":[\"결정\"],"
                + "\"action_items\":[\"할 일\"],\"full_notes\":\"전체\"}";
        MeetingSummaryRunner.transportOverride = new ScriptedTransport(true, text, null);

        MeetingSummaryRunner.runBlocking(app, "m3");

        MeetingRecord record = MeetingStore.get(app, "m3");
        assertEquals(MeetingRecord.STATUS_DONE, record.status);
        assertTrue(record.isDone());
        assertEquals("요약 저장됨", record.minutes.summary);
        assertEquals("결정", record.minutes.decisions.get(0));
        assertEquals("할 일", record.minutes.actionItems.get(0));
        assertEquals("전체", record.minutes.fullNotes);
        assertTrue(record.summarizedAt > 0L);
        // 1.0.5 — 무료 모드 기본 모델(무료 500 RPD Flash-Lite)로 기억된다.
        assertEquals(ApiModePrefs.DEFAULT_FREE_MODEL, Prefs.minutesModel(app));
        assertEquals("gemini-3.5-flash-lite", Prefs.minutesModel(app));

        ShadowNotificationManager manager = Shadows.shadowOf(
                (NotificationManager) app.getSystemService(NotificationManager.class));
        List<Notification> posted = manager.getAllNotifications();
        assertFalse(posted.isEmpty());
    }

    @Test
    public void failureStoresErrorMessage() throws Exception {
        Prefs.setApiKey(app, "test-key");
        saveRecordWithAudio("m4");
        MeetingSummaryRunner.transportOverride = new ScriptedTransport(false, "", null);

        MeetingSummaryRunner.runBlocking(app, "m4");

        MeetingRecord record = MeetingStore.get(app, "m4");
        assertEquals(MeetingRecord.STATUS_ERROR, record.status);
        assertFalse(record.error.isEmpty());
        assertNull(record.minutes);
    }

    @Test
    public void enqueueRunsOnBackgroundThreadAndCompletes() throws Exception {
        Prefs.setApiKey(app, "test-key");
        saveRecordWithAudio("m5");
        CountDownLatch called = new CountDownLatch(1);
        String text = "{\"summary\":\"백그라운드 요약\",\"decisions\":[],\"action_items\":[],"
                + "\"full_notes\":\"내용\"}";
        MeetingSummaryRunner.transportOverride = new ScriptedTransport(true, text, called);

        MeetingSummaryRunner.enqueue(app, "m5");
        assertTrue(called.await(5, TimeUnit.SECONDS));

        MeetingRecord record = null;
        for (int i = 0; i < 100; i++) {
            record = MeetingStore.get(app, "m5");
            if (record != null && record.isDone()) {
                break;
            }
            Thread.sleep(30L);
        }
        assertNotNull(record);
        assertTrue(record.isDone());
        assertEquals("백그라운드 요약", record.minutes.summary);
        // 실행이 끝나면 실행 중 표시가 풀린다.
        for (int i = 0; i < 50 && MeetingSummaryRunner.isRunning("m5"); i++) {
            Thread.sleep(20L);
        }
        assertFalse(MeetingSummaryRunner.isRunning("m5"));
    }
}
