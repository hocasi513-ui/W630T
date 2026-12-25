package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Application;

import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 1.0.3 — 회의록 파서·저장소·녹음 상태 기계·내보내기 단위 시험.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class MeetingMinutesModelTest {

    private Application app;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        Prefs.setApiKey(app, "");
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

    // ---- MeetingMinutes.parseModelText ----

    @Test
    public void parsesCleanJsonWithFourSections() {
        String raw = "```json\n{\"summary\":\"시설 점검 회의 요약\","
                + "\"decisions\":[\"3번 분전반 교체 확정\",\"점검 주기 월 1회\"],"
                + "\"action_items\":[\"김대리: 교체 견적 (12/30)\",\"미정: 안전교육 자료 정리\"],"
                + "\"full_notes\":\"09:00 회의 시작.\\n분전반 점검 결과 공유.\"}\n```";
        MeetingMinutes minutes = MeetingMinutes.parseModelText(raw);
        assertNotNull(minutes);
        assertEquals("시설 점검 회의 요약", minutes.summary);
        assertEquals(Arrays.asList("3번 분전반 교체 확정", "점검 주기 월 1회"), minutes.decisions);
        assertEquals(Arrays.asList("김대리: 교체 견적 (12/30)", "미정: 안전교육 자료 정리"),
                minutes.actionItems);
        assertEquals("09:00 회의 시작.\n분전반 점검 결과 공유.", minutes.fullNotes);
        assertFalse(minutes.isEmpty());
    }

    @Test
    public void acceptsAlternativeKeysAndStringLists() {
        String raw = "회의록입니다.\n{\"summary\":[\"첫째 줄\",\"둘째 줄\"],"
                + "\"decision_items\":\"- 하나 결정\\n- 둘 결정\","
                + "\"todos\":\"1. 보고서 제출\\n2. 회의록 공유\","
                + "\"details\":\"본문 정리\"}";
        MeetingMinutes minutes = MeetingMinutes.parseModelText(raw);
        assertNotNull(minutes);
        assertEquals("첫째 줄\n둘째 줄", minutes.summary);
        assertEquals(Arrays.asList("하나 결정", "둘 결정"), minutes.decisions);
        assertEquals(Arrays.asList("보고서 제출", "회의록 공유"), minutes.actionItems);
        assertEquals("본문 정리", minutes.fullNotes);
    }

    @Test
    public void fallsBackToRawTextWhenNotJson() {
        MeetingMinutes minutes = MeetingMinutes.parseModelText("녹음에서 들린 내용을 그대로 적습니다.");
        assertNotNull(minutes);
        assertEquals("", minutes.summary);
        assertTrue(minutes.decisions.isEmpty());
        assertTrue(minutes.actionItems.isEmpty());
        assertEquals("녹음에서 들린 내용을 그대로 적습니다.", minutes.fullNotes);
    }

    @Test
    public void emptyOrNullTextGivesNull() {
        assertNull(MeetingMinutes.parseModelText(null));
        assertNull(MeetingMinutes.parseModelText("   "));
    }

    @Test
    public void plainTextHasAllFourSectionsAndBullets() {
        MeetingMinutes minutes = new MeetingMinutes("요약", Arrays.asList("결정1"),
                new ArrayList<String>(), "전체 내용");
        String text = minutes.toPlainText();
        assertTrue(text.contains("① 핵심 요약"));
        assertTrue(text.contains("요약"));
        assertTrue(text.contains("② 주요 결정 사항"));
        assertTrue(text.contains("• 결정1"));
        assertTrue(text.contains("③ 할 일 (Action Items)"));
        assertTrue(text.contains("— 없음"));
        assertTrue(text.contains("④ 전체 내용 정리"));
        assertTrue(text.contains("전체 내용"));
    }

    @Test
    public void jsonRoundTrip() throws Exception {
        MeetingMinutes original = new MeetingMinutes("요약", Arrays.asList("결정A", "결정B"),
                Arrays.asList("할 일1"), "전체");
        JSONObject json = original.toJson();
        MeetingMinutes restored = MeetingMinutes.fromJson(json);
        assertNotNull(restored);
        assertEquals(original.summary, restored.summary);
        assertEquals(original.decisions, restored.decisions);
        assertEquals(original.actionItems, restored.actionItems);
        assertEquals(original.fullNotes, restored.fullNotes);
        assertNull(MeetingMinutes.fromJson(new JSONObject()));
    }

    // ---- MeetingRecord ----

    @Test
    public void recordJsonRoundTripKeepsMinutesAndFields() throws Exception {
        MeetingRecord record = new MeetingRecord("m1", "회의 제목", 1700000000000L, 65000L,
                "m1.m4a");
        record.status = MeetingRecord.STATUS_DONE;
        record.summarizedAt = 1700000060000L;
        record.minutes = new MeetingMinutes("요약", Arrays.asList("결정"), Arrays.asList("할일"),
                "전체");
        MeetingRecord restored = MeetingRecord.fromJson(new JSONObject(record.toJson().toString()));
        assertNotNull(restored);
        assertEquals("m1", restored.id);
        assertEquals("회의 제목", restored.title);
        assertEquals(1700000000000L, restored.createdAt);
        assertEquals(65000L, restored.durationMs);
        assertEquals("m1.m4a", restored.audioName);
        assertTrue(restored.isDone());
        assertNotNull(restored.minutes);
        assertEquals("요약", restored.minutes.summary);
        assertEquals(record.summarizedAt, restored.summarizedAt);
    }

    @Test
    public void recordDefaultTitleAndDurationFormat() {
        String title = MeetingRecord.defaultTitle(0L);
        assertTrue(title.matches("회의 \\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}"));
        assertEquals("0:00", MeetingRecord.formatDuration(0L));
        assertEquals("0:47", MeetingRecord.formatDuration(47000L));
        assertEquals("1:05", MeetingRecord.formatDuration(65000L));
        assertEquals("1:00:00", MeetingRecord.formatDuration(3600000L));
        assertEquals("1:05:09", MeetingRecord.formatDuration(3909000L));
    }

    // ---- MeetingStore ----

    @Test
    public void storeUpsertListOrderSaveMinutesDelete() throws Exception {
        deleteRecursive(MeetingStore.dir(app));
        MeetingRecord a = new MeetingRecord("a", "첫 회의", 1000L, 30000L, "a.m4a");
        MeetingRecord b = new MeetingRecord("b", "둘째 회의", 2000L, 60000L, "b.m4a");
        MeetingStore.upsert(app, a);
        MeetingStore.upsert(app, b);

        List<MeetingRecord> list = MeetingStore.list(app);
        assertEquals(2, list.size());
        assertEquals("b", list.get(0).id);
        assertEquals("a", list.get(1).id);
        assertEquals("첫 회의", MeetingStore.get(app, "a").title);

        assertTrue(MeetingStore.saveMinutes(app, "a",
                new MeetingMinutes("요약 A", Arrays.asList("결정"), Arrays.asList(), "전체")));
        MeetingRecord loaded = MeetingStore.get(app, "a");
        assertTrue(loaded.isDone());
        assertEquals("요약 A", loaded.minutes.summary);
        assertFalse(MeetingStore.saveMinutes(app, "없는id", new MeetingMinutes("x",
                Arrays.asList(), Arrays.asList(), "")));

        File audio = MeetingStore.audioFile(app, "a.m4a");
        try (FileOutputStream out = new FileOutputStream(audio)) {
            out.write(new byte[]{1, 2, 3});
        }
        assertTrue(audio.exists());
        assertTrue(MeetingStore.delete(app, "a"));
        assertFalse(audio.exists());
        assertNull(MeetingStore.get(app, "a"));
        assertEquals(1, MeetingStore.list(app).size());
        assertFalse(MeetingStore.delete(app, "a"));
    }

    @Test
    public void storeSkipsBrokenIndexAndSanitizesAudioName() {
        assertEquals(0, MeetingStore.parseIndex("not json").size());
        assertEquals(0, MeetingStore.parseIndex("").size());
        String json = "[{\"id\":\"ok\",\"title\":\"t\",\"created_at\":5}, {\"title\":\"no id\"}, 3]";
        List<MeetingRecord> parsed = MeetingStore.parseIndex(json);
        assertEquals(1, parsed.size());
        assertEquals("ok", parsed.get(0).id);

        assertEquals("x.m4a", MeetingStore.audioFile(app, "../../x.m4a").getName());
        assertTrue(MeetingStore.newId(1700000000123L).matches("m\\d{8}-\\d{6}-\\d{1,3}"));
        assertEquals("mabc.m4a", MeetingStore.audioNameFor("mabc"));
    }

    // ---- RecordingState ----

    @Test
    public void recordingStateTracksPauseResumeStop() {
        RecordingState state = new RecordingState();
        assertEquals(RecordingState.IDLE, state.state());
        assertFalse(state.isActive());
        assertTrue(state.start(1000L));
        assertFalse(state.start(2000L));
        assertEquals(RecordingState.RECORDING, state.state());
        assertEquals(3000L, state.elapsedMs(4000L));

        assertTrue(state.pause(4000L));
        assertFalse(state.pause(4500L));
        assertEquals(RecordingState.PAUSED, state.state());
        assertEquals(3000L, state.elapsedMs(9000L));

        assertTrue(state.resume(9000L));
        assertFalse(state.resume(9500L));
        assertEquals(6000L, state.elapsedMs(12000L));

        assertEquals(7000L, state.stop(13000L));
        assertEquals(RecordingState.IDLE, state.state());
        assertEquals(7000L, state.elapsedMs(99999L));
        assertEquals(1000L, state.startedAtMs());
        assertTrue(state.start(20000L));
    }

    @Test
    public void idleStateRejectsPauseResume() {
        RecordingState state = new RecordingState();
        assertFalse(state.pause(1000L));
        assertFalse(state.resume(1000L));
        assertEquals(0L, state.stop(1000L));
    }

    @Test
    public void formatElapsedPadsMinutesAndSwitchesToHours() {
        assertEquals("00:00", RecordingState.formatElapsed(0L));
        assertEquals("00:09", RecordingState.formatElapsed(9000L));
        assertEquals("01:05", RecordingState.formatElapsed(65000L));
        assertEquals("59:59", RecordingState.formatElapsed(3599000L));
        assertEquals("1:01:05", RecordingState.formatElapsed(3665000L));
    }

    // ---- MeetingExport ----

    @Test
    public void exportTextAndSafeFileName() {
        MeetingRecord record = new MeetingRecord("m", "주간 점검 회의", 1700000000000L, 125000L,
                "m.m4a");
        record.minutes = new MeetingMinutes("한 줄 요약", Arrays.asList("결정"), Arrays.asList("할 일"),
                "본문");
        String text = MeetingExport.buildExportText(record);
        assertTrue(text.startsWith("주간 점검 회의\n"));
        assertTrue(text.contains("길이 2:05"));
        assertTrue(text.contains("① 핵심 요약"));
        assertTrue(text.contains("④ 전체 내용 정리"));

        String name = MeetingExport.safeFileName("회의 12/25: 점검?a*b");
        assertFalse(name.contains("/"));
        assertFalse(name.contains(":"));
        assertFalse(name.contains("?"));
        assertTrue(name.endsWith(".txt"));
        assertEquals("회의록.txt", MeetingExport.safeFileName("   "));
        assertEquals("", MeetingExport.buildExportText(null));
    }
}
