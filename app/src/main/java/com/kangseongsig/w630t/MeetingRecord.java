package com.kangseongsig.w630t;

import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 1.0.3 — 회의 녹음 한 건의 정보(날짜·시간별 메타데이터)와 정리된 회의록.
 */
public final class MeetingRecord {

    /** 녹음은 저장했고 회의록은 아직 없는 상태. */
    public static final String STATUS_RECORDED = "recorded";
    /** AI 가 회의록을 정리하는 중. */
    public static final String STATUS_SUMMARIZING = "summarizing";
    /** 회의록 정리 완료. */
    public static final String STATUS_DONE = "done";
    /** 회의록 정리 실패(오류 메시지는 {@link #error}). */
    public static final String STATUS_ERROR = "error";

    public String id = "";
    public String title = "";
    public long createdAt;
    public long durationMs;
    /** 녹음 파일 이름(meetings/audio 폴더 안의 이름, 예: "m20261225-091500.m4a"). */
    public String audioName = "";
    public String status = STATUS_RECORDED;
    public String error = "";
    public MeetingMinutes minutes;
    public long summarizedAt;

    public MeetingRecord() {
    }

    public MeetingRecord(String id, String title, long createdAt, long durationMs,
                         String audioName) {
        this.id = id == null ? "" : id;
        this.title = title == null ? "" : title;
        this.createdAt = createdAt;
        this.durationMs = Math.max(0, durationMs);
        this.audioName = audioName == null ? "" : audioName;
        this.status = STATUS_RECORDED;
    }

    public boolean hasMinutes() {
        return minutes != null && !minutes.isEmpty();
    }

    public boolean isDone() {
        return STATUS_DONE.equals(status) && hasMinutes();
    }

    public JSONObject toJson() throws Exception {
        JSONObject root = new JSONObject();
        root.put("id", id);
        root.put("title", title);
        root.put("created_at", createdAt);
        root.put("duration_ms", durationMs);
        root.put("audio_name", audioName);
        root.put("status", status == null ? STATUS_RECORDED : status);
        root.put("error", error == null ? "" : error);
        root.put("summarized_at", summarizedAt);
        if (minutes != null) {
            root.put("minutes", minutes.toJson());
        }
        return root;
    }

    public static MeetingRecord fromJson(JSONObject root) {
        if (root == null) {
            return null;
        }
        MeetingRecord record = new MeetingRecord();
        record.id = root.optString("id", "");
        if (record.id.isEmpty()) {
            return null;
        }
        record.title = root.optString("title", "");
        if (record.title.isEmpty()) {
            record.title = defaultTitle(record.createdAt);
        }
        record.createdAt = root.optLong("created_at", 0L);
        record.durationMs = Math.max(0L, root.optLong("duration_ms", 0L));
        record.audioName = root.optString("audio_name", "");
        record.status = root.optString("status", STATUS_RECORDED);
        record.error = root.optString("error", "");
        record.summarizedAt = root.optLong("summarized_at", 0L);
        record.minutes = MeetingMinutes.fromJson(root.optJSONObject("minutes"));
        if (record.minutes != null && STATUS_RECORDED.equals(record.status)) {
            record.status = STATUS_DONE;
        }
        return record;
    }

    /** 기본 회의 제목: "회의 2026-12-25 09:15". */
    public static String defaultTitle(long epochMs) {
        return "회의 " + new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.KOREA)
                .format(new Date(epochMs));
    }

    /** 목록에 보여 줄 날짜·시각. */
    public static String formatDateTime(long epochMs) {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.KOREA).format(new Date(epochMs));
    }

    /** 길이 표시: 1분 미만 "0:47", 1시간 이상 "1:05:09". */
    public static String formatDuration(long ms) {
        long totalSeconds = Math.max(0L, ms) / 1000L;
        long hours = totalSeconds / 3600L;
        long minutes = (totalSeconds % 3600L) / 60L;
        long seconds = totalSeconds % 60L;
        if (hours > 0) {
            return String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds);
        }
        return String.format(Locale.ROOT, "%d:%02d", minutes, seconds);
    }
}
