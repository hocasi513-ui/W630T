package com.kangseongsig.w630t;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

import androidx.core.app.NotificationCompat;

import java.io.File;
import java.nio.file.Files;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 1.0.3 — 회의록 정리를 앱 공용 백그라운드 스레드 하나에서 차례로 실행한다.
 *
 * <p>녹음이 끝나면 {@link MeetingRecordService} 가, 목록에서 [회의록 정리]를 누르면
 * {@link MeetingActivity} 가 {@link #enqueue(Context, String)} 를 부른다. 정리 중에는 기록의
 * status 를 summarizing 으로 두고, 끝나면 회의록을 저장하고 알림으로 알린다.
 */
public final class MeetingSummaryRunner {

    private static final String TAG = "MeetingSummary";
    private static final String CHANNEL_ID = "meeting_recorder";
    private static final int DONE_NOTIFICATION_ID = 3002;

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "meeting-minutes");
        thread.setDaemon(true);
        return thread;
    });
    private static final Set<String> RUNNING =
            Collections.synchronizedSet(new HashSet<String>());

    /** 시험에서 가짜 Gemini 전송을 넣기 위한 자리(보통은 null). */
    static volatile MeetingMinutesClient.Transport transportOverride;

    private MeetingSummaryRunner() {
    }

    /** 정리를 대기열에 넣는다. 이미 정리 중인 기록이면 아무것도 하지 않는다. */
    public static void enqueue(Context context, String recordId) {
        if (context == null || recordId == null || recordId.isEmpty()) {
            return;
        }
        final Context app = context.getApplicationContext();
        if (!RUNNING.add(recordId)) {
            return;
        }
        try {
            EXECUTOR.execute(() -> {
                try {
                    runBlocking(app, recordId);
                } catch (Throwable error) {
                    Log.w(TAG, "minutes failed", error);
                    markError(app, recordId, error.getMessage() == null
                            ? error.getClass().getSimpleName() : error.getMessage());
                } finally {
                    RUNNING.remove(recordId);
                }
            });
        } catch (Exception e) {
            RUNNING.remove(recordId);
            Log.w(TAG, "enqueue failed", e);
        }
    }

    public static boolean isRunning(String recordId) {
        return recordId != null && RUNNING.contains(recordId);
    }

    /** 이 기록이 지금 정리 중인지(기록의 status 또는 실행 중 표시로 판단). */
    public static boolean isSummarizing(MeetingRecord record) {
        if (record == null) {
            return false;
        }
        if (isRunning(record.id)) {
            return true;
        }
        return MeetingRecord.STATUS_SUMMARIZING.equals(record.status);
    }

    /**
     * 한 기록의 회의록을 실제로 정리한다(실행 중인 스레드에서 동기 호출).
     */
    public static void runBlocking(Context context, String recordId) {
        Context app = context.getApplicationContext();
        MeetingRecord record = MeetingStore.get(app, recordId);
        if (record == null) {
            return;
        }
        record.status = MeetingRecord.STATUS_SUMMARIZING;
        record.error = "";
        MeetingStore.upsert(app, record);

        // 1.0.4 — 선택된 API 모드의 키(전용 키 우선, 없으면 기본 키 폴백)와 모델 순서를 쓴다.
        String apiKey = ApiModePrefs.activeKey(app);
        if (apiKey == null || apiKey.trim().isEmpty()) {
            markError(app, recordId, context.getString(R.string.meeting_no_api_key));
            return;
        }
        File audio = MeetingStore.audioFile(app, record.audioName);
        if (!audio.exists() || audio.length() == 0L) {
            markError(app, recordId, context.getString(R.string.meeting_audio_missing));
            return;
        }
        byte[] bytes;
        try {
            bytes = Files.readAllBytes(audio.toPath());
        } catch (Exception e) {
            markError(app, recordId, context.getString(R.string.meeting_audio_missing));
            return;
        }

        MeetingMinutesClient.Transport transport = transportOverride;
        if (transport == null) {
            transport = new MeetingMinutesClient.OkHttpTransport(
                    MeetingMinutesClient.createHttpClient());
        }
        MeetingMinutesClient.Outcome outcome = MeetingMinutesClient.summarize(transport,
                apiKey, bytes, MeetingMinutesClient.AUDIO_MIME, record.id + ".m4a",
                ApiModePrefs.primaryModel(app, Prefs.minutesModel(app)));

        MeetingRecord latest = MeetingStore.get(app, recordId);
        if (latest == null) {
            return;
        }
        if (outcome.isSuccess()) {
            latest.minutes = outcome.minutes;
            latest.status = MeetingRecord.STATUS_DONE;
            latest.error = "";
            latest.summarizedAt = System.currentTimeMillis();
            if (outcome.model != null && !outcome.model.isEmpty()) {
                Prefs.setMinutesModel(app, outcome.model);
            }
            MeetingStore.upsert(app, latest);
            notifyDone(app, latest);
        } else {
            latest.status = MeetingRecord.STATUS_ERROR;
            latest.error = outcome.error == null ? "" : outcome.error;
            MeetingStore.upsert(app, latest);
        }
    }

    private static void markError(Context context, String recordId, String message) {
        MeetingRecord record = MeetingStore.get(context, recordId);
        if (record == null) {
            return;
        }
        record.status = MeetingRecord.STATUS_ERROR;
        record.error = message == null ? "" : message;
        MeetingStore.upsert(context, record);
    }

    private static void notifyDone(Context context, MeetingRecord record) {
        try {
            NotificationManager manager =
                    (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (manager == null) {
                return;
            }
            Intent open = new Intent(context, MeetingDetailActivity.class);
            open.putExtra(MeetingDetailActivity.EXTRA_MEETING_ID, record.id);
            open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent pending = PendingIntent.getActivity(context, record.id.hashCode(), open,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification notification = new NotificationCompat.Builder(context, CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_stat_live)
                    .setContentTitle(context.getString(R.string.meeting_summary_done_title))
                    .setContentText(record.title)
                    .setAutoCancel(true)
                    .setContentIntent(pending)
                    .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                    .build();
            manager.notify(DONE_NOTIFICATION_ID, notification);
        } catch (Exception e) {
            Log.i(TAG, "done notification failed: " + e.getMessage());
        }
    }
}
