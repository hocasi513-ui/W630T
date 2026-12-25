package com.kangseongsig.w630t;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Log;

import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;
import androidx.core.content.ContextCompat;

import java.io.File;

/**
 * 1.0.3 — 화면이 꺼져도 회의 녹음이 끊기지 않게 마이크 포그라운드 서비스로 녹음한다.
 *
 * <ul>
 *   <li>녹음 파일은 앱 내부 저장소 {@code files/meetings/audio/<id>.m4a} (AAC) 로 저장</li>
 *   <li>알림창에 경과 시간과 [일시정지/계속] · [녹음 중지] 버튼을 띄우고 1초마다 갱신</li>
 *   <li>녹음을 마치면 {@link MeetingStore} 에 날짜·시간별 메타데이터를 저장하고
 *       {@link MeetingSummaryRunner} 로 AI 회의록 정리를 시작</li>
 * </ul>
 *
 * 화면({@link MeetingActivity})은 이 서비스의 정적 상태({@link #state()}, {@link #elapsedMs(long)})를
 * 읽어 경과 시간을 표시한다.
 */
public class MeetingRecordService extends Service {

    private static final String TAG = "MeetingRecordService";

    public static final String ACTION_START = "com.kangseongsig.w630t.action.MEETING_START";
    public static final String ACTION_PAUSE = "com.kangseongsig.w630t.action.MEETING_PAUSE";
    public static final String ACTION_RESUME = "com.kangseongsig.w630t.action.MEETING_RESUME";
    public static final String ACTION_STOP = "com.kangseongsig.w630t.action.MEETING_STOP";
    public static final String EXTRA_TITLE = "meeting_title";

    private static final String CHANNEL_ID = "meeting_recorder";
    private static final int NOTIFICATION_ID = 3001;
    /** 이보다 짧으면 파일이 만들어졌다 해도 저장하지 않는다. */
    static final long MIN_DURATION_MS = 800L;
    private static final long ERROR_TTL_MS = 15000L;

    // ---- 화면이 읽는 정적 상태 ----
    private static volatile RecordingState liveState;
    private static volatile String liveId;
    private static volatile String liveTitle;
    private static volatile String liveAudioName;
    private static volatile String pendingError;
    private static volatile long pendingErrorAt;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private MeetingRecorder recorder;
    private PowerManager.WakeLock wakeLock;
    private boolean finishing;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (liveState == null || !liveState.isActive()) {
                return;
            }
            updateNotification();
            handler.postDelayed(this, 1000L);
        }
    };

    // ---- 정적 상태 조회(화면·시험용) ----

    public static int state() {
        RecordingState s = liveState;
        return s == null ? RecordingState.IDLE : s.state();
    }

    public static boolean isRecording() {
        RecordingState s = liveState;
        return s != null && s.isActive();
    }

    public static long elapsedMs(long nowMs) {
        RecordingState s = liveState;
        return s == null ? 0L : s.elapsedMs(nowMs);
    }

    public static String currentId() {
        return liveId == null ? "" : liveId;
    }

    public static String currentTitle() {
        return liveTitle == null ? "" : liveTitle;
    }

    /** 최근에 생긴 오류 메시지를 한 번만 돌려주고 지운다(없으면 null). */
    public static String consumeError() {
        String message = pendingError;
        pendingError = null;
        if (message == null || System.currentTimeMillis() - pendingErrorAt > ERROR_TTL_MS) {
            return null;
        }
        return message;
    }

    private static void setError(String message) {
        pendingError = message == null ? "" : message;
        pendingErrorAt = System.currentTimeMillis();
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createChannel();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_START.equals(action)) {
            startRecording(intent);
        } else if (ACTION_PAUSE.equals(action)) {
            pauseRecording();
        } else if (ACTION_RESUME.equals(action)) {
            resumeRecording();
        } else if (ACTION_STOP.equals(action)) {
            finishRecording();
        }
        return START_NOT_STICKY;
    }

    private void startRecording(Intent intent) {
        if (liveState != null && liveState.isActive()) {
            return;
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            setError(getString(R.string.meeting_need_mic));
            stopSelf();
            return;
        }
        long now = System.currentTimeMillis();
        String id = MeetingStore.newId(now);
        String title = intent == null ? "" : intent.getStringExtra(EXTRA_TITLE);
        if (title == null || title.trim().isEmpty()) {
            title = MeetingRecord.defaultTitle(now);
        }
        String audioName = MeetingStore.audioNameFor(id);
        File output = MeetingStore.audioFile(this, audioName);

        MeetingRecorder created = new MeetingRecorder();
        try {
            created.start(this, output);
        } catch (Exception e) {
            //noinspection ResultOfMethodCallIgnored
            output.delete();
            String reason = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            setError(getString(R.string.meeting_start_failed, reason));
            stopSelf();
            return;
        }
        recorder = created;

        RecordingState state = new RecordingState();
        state.start(now);
        liveState = state;
        liveId = id;
        liveTitle = title.trim();
        liveAudioName = audioName;
        acquireWakeLock();

        if (!startForegroundCompat(buildNotification())) {
            // 포그라운드로 못 올리면 녹음도 멈춘다(백그라운드에서 마이크를 잡고 있을 수 없음).
            created.release();
            recorder = null;
            //noinspection ResultOfMethodCallIgnored
            output.delete();
            liveState = null;
            liveId = null;
            liveTitle = null;
            liveAudioName = null;
            releaseWakeLock();
            stopSelf();
            return;
        }
        handler.removeCallbacks(tick);
        handler.postDelayed(tick, 1000L);
    }

    private void pauseRecording() {
        RecordingState state = liveState;
        if (state == null || state.state() != RecordingState.RECORDING || recorder == null) {
            return;
        }
        if (recorder.pause() && state.pause(System.currentTimeMillis())) {
            updateNotification();
        }
    }

    private void resumeRecording() {
        RecordingState state = liveState;
        if (state == null || state.state() != RecordingState.PAUSED || recorder == null) {
            return;
        }
        if (recorder.resume() && state.resume(System.currentTimeMillis())) {
            updateNotification();
        }
    }

    /** 녹음을 마치고 저장한 뒤 회의록 정리를 시작한다. */
    private void finishRecording() {
        if (finishing) {
            return;
        }
        RecordingState state = liveState;
        if (state == null) {
            stopSelf();
            return;
        }
        finishing = true;
        try {
            long now = System.currentTimeMillis();
            long duration = state.stop(now);
            MeetingRecorder rec = recorder;
            recorder = null;
            boolean stopped = rec != null && rec.stop();
            handler.removeCallbacks(tick);
            releaseWakeLock();

            String id = liveId == null ? "" : liveId;
            String title = liveTitle == null ? "" : liveTitle;
            String audioName = liveAudioName == null ? "" : liveAudioName;
            long startedAt = state.startedAtMs();

            liveState = null;
            liveId = null;
            liveTitle = null;
            liveAudioName = null;

            boolean saved = false;
            File file = MeetingStore.audioFile(this, audioName);
            if (!stopped) {
                //noinspection ResultOfMethodCallIgnored
                file.delete();
                setError(getString(R.string.meeting_stop_failed));
            } else if (duration < MIN_DURATION_MS || !file.exists() || file.length() < 512) {
                //noinspection ResultOfMethodCallIgnored
                file.delete();
                setError(getString(R.string.meeting_too_short));
            } else {
                MeetingRecord record = new MeetingRecord(id, title, startedAt, duration, audioName);
                MeetingStore.upsert(this, record);
                saved = true;
            }
            stopForegroundCompat();
            stopSelf();
            if (saved) {
                MeetingSummaryRunner.enqueue(getApplicationContext(), id);
            }
        } finally {
            finishing = false;
        }
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacks(tick);
        if (liveState != null && liveState.isActive()) {
            // 시스템이 서비스를 내릴 때도 녹음은 저장한다.
            finishRecording();
        }
        if (recorder != null) {
            recorder.release();
            recorder = null;
        }
        releaseWakeLock();
        super.onDestroy();
    }

    // ---- 포그라운드 알림 ----

    private boolean startForegroundCompat(Notification notification) {
        try {
            int type = 0;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
            }
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type);
            return true;
        } catch (Exception e) {
            Log.e(TAG, "startForeground failed", e);
            setError(getString(R.string.meeting_start_failed, e.getClass().getSimpleName()));
            return false;
        }
    }

    private void stopForegroundCompat() {
        try {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE);
        } catch (Exception ignored) {
        }
    }

    private void updateNotification() {
        if (liveState == null) {
            return;
        }
        try {
            NotificationManager manager =
                    (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (manager != null) {
                manager.notify(NOTIFICATION_ID, buildNotification());
            }
        } catch (Exception e) {
            Log.i(TAG, "notification update failed: " + e.getMessage());
        }
    }

    Notification buildNotification() {
        RecordingState state = liveState;
        int mode = state == null ? RecordingState.IDLE : state.state();
        long elapsed = state == null ? 0L : state.elapsedMs(System.currentTimeMillis());
        String elapsedText = RecordingState.formatElapsed(elapsed);
        String title = liveTitle == null ? "" : liveTitle;
        boolean paused = mode == RecordingState.PAUSED;
        String contentTitle = getString(paused
                ? R.string.meeting_notif_title_paused : R.string.meeting_notif_title);
        String contentText = getString(R.string.meeting_notif_elapsed, elapsedText, title);

        NotificationCompat.Builder builder = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_live)
                .setContentTitle(contentTitle)
                .setContentText(contentText)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(contentText))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setContentIntent(openMeetingPending());
        if (paused) {
            builder.addAction(0, getString(R.string.meeting_notif_resume),
                    servicePending(ACTION_RESUME, 12));
        } else {
            builder.addAction(0, getString(R.string.meeting_notif_pause),
                    servicePending(ACTION_PAUSE, 11));
        }
        builder.addAction(0, getString(R.string.meeting_notif_stop),
                servicePending(ACTION_STOP, 13));
        return builder.build();
    }

    private PendingIntent openMeetingPending() {
        Intent open = new Intent(this, MeetingActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private PendingIntent servicePending(String action, int requestCode) {
        Intent intent = new Intent(this, MeetingRecordService.class);
        intent.setAction(action);
        return PendingIntent.getService(this, requestCode, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return;
        }
        NotificationManager manager =
                (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (manager == null) {
            return;
        }
        NotificationChannel channel = new NotificationChannel(CHANNEL_ID,
                getString(R.string.meeting_notif_channel), NotificationManager.IMPORTANCE_LOW);
        channel.setDescription(getString(R.string.meeting_notif_channel_desc));
        channel.setShowBadge(false);
        manager.createNotificationChannel(channel);
    }

    private void acquireWakeLock() {
        if (wakeLock != null && wakeLock.isHeld()) {
            return;
        }
        try {
            PowerManager manager = (PowerManager) getSystemService(POWER_SERVICE);
            if (manager == null) {
                return;
            }
            wakeLock = manager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,
                    "w630t:meeting-recorder");
            wakeLock.setReferenceCounted(false);
            wakeLock.acquire(6 * 60 * 60 * 1000L);
        } catch (Exception e) {
            Log.i(TAG, "wake lock failed: " + e.getMessage());
        }
    }

    private void releaseWakeLock() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) {
                wakeLock.release();
            }
        } catch (Exception ignored) {
        }
        wakeLock = null;
    }

    /** 시험에서 남은 정적 상태를 지운다. */
    static void resetStateForTest() {
        liveState = null;
        liveId = null;
        liveTitle = null;
        liveAudioName = null;
        pendingError = null;
        pendingErrorAt = 0L;
    }
}
