package com.kangseongsig.w630t;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.media.MediaPlayer;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * 1.0.3 — 🎙️ 회의 녹음 · 회의록 화면.
 *
 * <ul>
 *   <li>녹음 시작/일시정지/재개/중지 ({@link MeetingRecordService} 포그라운드 서비스)</li>
 *   <li>저장된 회의 목록: 재생 · [회의록 정리/보기] · 항목을 누르면 상세 화면</li>
 * </ul>
 */
public class MeetingActivity extends AppCompatActivity {

    private static final int REQUEST_MIC = 7101;
    private static final long REFRESH_MS = 400L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private TextView recStatusText;
    private TextView recTimerText;
    private TextView listEmpty;
    private Button startButton;
    private Button pauseButton;
    private Button stopButton;
    private LinearLayout listContainer;

    private MediaPlayer player;
    private String playingId;
    private TextView playingMetaView;
    private MeetingRecord playingRecord;
    private String listSignature = "";

    private final Runnable refreshTask = new Runnable() {
        @Override
        public void run() {
            refreshUi();
            handler.postDelayed(this, REFRESH_MS);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_meeting);

        recStatusText = findViewById(R.id.meetingRecStatusText);
        recTimerText = findViewById(R.id.meetingRecTimerText);
        listEmpty = findViewById(R.id.meetingListEmpty);
        startButton = findViewById(R.id.meetingStartButton);
        pauseButton = findViewById(R.id.meetingPauseButton);
        stopButton = findViewById(R.id.meetingStopButton);
        listContainer = findViewById(R.id.meetingListContainer);

        startButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onStartClicked();
            }
        });
        pauseButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                int state = MeetingRecordService.state();
                if (state == RecordingState.RECORDING) {
                    startService(new Intent(MeetingActivity.this, MeetingRecordService.class)
                            .setAction(MeetingRecordService.ACTION_PAUSE));
                } else if (state == RecordingState.PAUSED) {
                    startService(new Intent(MeetingActivity.this, MeetingRecordService.class)
                            .setAction(MeetingRecordService.ACTION_RESUME));
                }
            }
        });
        stopButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startService(new Intent(MeetingActivity.this, MeetingRecordService.class)
                        .setAction(MeetingRecordService.ACTION_STOP));
            }
        });
        refreshUi();
    }

    private void onStartClicked() {
        if (MeetingRecordService.isRecording()) {
            return;
        }
        if (LiveSessionService.isRunning()) {
            Toast.makeText(this, R.string.meeting_live_running, Toast.LENGTH_LONG).show();
            return;
        }
        List<String> missing = new ArrayList<>();
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            missing.add(Manifest.permission.RECORD_AUDIO);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            missing.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (!missing.isEmpty()) {
            ActivityCompat.requestPermissions(this, missing.toArray(new String[0]), REQUEST_MIC);
            return;
        }
        startRecordingService();
    }

    private void startRecordingService() {
        Intent intent = new Intent(this, MeetingRecordService.class)
                .setAction(MeetingRecordService.ACTION_START);
        ContextCompat.startForegroundService(this, intent);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQUEST_MIC) {
            return;
        }
        boolean micGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
        if (micGranted) {
            startRecordingService();
        } else {
            Toast.makeText(this, R.string.meeting_need_mic, Toast.LENGTH_LONG).show();
        }
    }

    private void refreshUi() {
        long now = System.currentTimeMillis();
        int state = MeetingRecordService.state();
        recTimerText.setText(RecordingState.formatElapsed(MeetingRecordService.elapsedMs(now)));
        if (state == RecordingState.RECORDING) {
            recStatusText.setText(R.string.meeting_status_recording);
            recStatusText.setTextColor(Color.parseColor("#3EE6B0"));
        } else if (state == RecordingState.PAUSED) {
            recStatusText.setText(R.string.meeting_status_paused);
            recStatusText.setTextColor(Color.parseColor("#FFB454"));
        } else {
            recStatusText.setText(R.string.meeting_status_idle);
            recStatusText.setTextColor(ContextCompat.getColor(this, R.color.text_secondary));
        }
        boolean active = state != RecordingState.IDLE;
        startButton.setVisibility(active ? View.GONE : View.VISIBLE);
        pauseButton.setVisibility(active ? View.VISIBLE : View.GONE);
        stopButton.setVisibility(active ? View.VISIBLE : View.GONE);
        pauseButton.setText(state == RecordingState.PAUSED
                ? R.string.meeting_resume : R.string.meeting_pause);

        String error = MeetingRecordService.consumeError();
        if (error != null && !error.isEmpty()) {
            Toast.makeText(this, error, Toast.LENGTH_LONG).show();
        }
        refreshList();
        updatePlayingMeta();
    }

    private void refreshList() {
        List<MeetingRecord> records = MeetingStore.list(this);
        StringBuilder signature = new StringBuilder(playingId == null ? "-" : playingId);
        for (MeetingRecord record : records) {
            signature.append('|').append(record.id)
                    .append(':').append(record.status)
                    .append(':').append(record.isDone())
                    .append(':').append(MeetingSummaryRunner.isRunning(record.id));
        }
        if (signature.toString().equals(listSignature)) {
            return;
        }
        listSignature = signature.toString();
        listEmpty.setVisibility(records.isEmpty() ? View.VISIBLE : View.GONE);
        listContainer.removeAllViews();
        LayoutInflater inflater = LayoutInflater.from(this);
        for (final MeetingRecord record : records) {
            View item = inflater.inflate(R.layout.item_meeting, listContainer, false);
            TextView title = item.findViewById(R.id.meetingItemTitle);
            TextView meta = item.findViewById(R.id.meetingItemMeta);
            Button playButton = item.findViewById(R.id.meetingItemPlay);
            Button minutesButton = item.findViewById(R.id.meetingItemMinutes);

            title.setText(record.title);
            boolean running = MeetingSummaryRunner.isRunning(record.id);
            meta.setText(getString(R.string.meeting_item_meta,
                    MeetingRecord.formatDateTime(record.createdAt),
                    MeetingRecord.formatDuration(record.durationMs),
                    statusLabel(record, running)));

            boolean playing = record.id.equals(playingId) && player != null && player.isPlaying();
            playButton.setText(playing ? R.string.meeting_play_stop : R.string.meeting_play);
            playButton.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    togglePlayback(record, meta);
                }
            });

            if (record.isDone()) {
                minutesButton.setText(R.string.meeting_minutes_open);
                minutesButton.setEnabled(true);
            } else if (running) {
                minutesButton.setText(R.string.meeting_minutes_running);
                minutesButton.setEnabled(false);
            } else if (MeetingRecord.STATUS_ERROR.equals(record.status)) {
                minutesButton.setText(R.string.meeting_minutes_retry);
                minutesButton.setEnabled(true);
            } else {
                minutesButton.setText(R.string.meeting_minutes_make);
                minutesButton.setEnabled(true);
            }
            minutesButton.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    onMinutesClicked(record);
                }
            });
            item.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    openDetail(record.id);
                }
            });
            listContainer.addView(item);
            if (record.id.equals(playingId)) {
                playingMetaView = meta;
                playingRecord = record;
            }
        }
    }

    private String statusLabel(MeetingRecord record, boolean running) {
        if (record.isDone()) {
            return getString(R.string.meeting_status_label_done);
        }
        if (running) {
            return getString(R.string.meeting_status_label_summarizing);
        }
        if (MeetingRecord.STATUS_ERROR.equals(record.status)) {
            return getString(R.string.meeting_status_label_error);
        }
        return getString(R.string.meeting_status_label_recorded);
    }

    private void onMinutesClicked(MeetingRecord record) {
        if (record.isDone()) {
            openDetail(record.id);
            return;
        }
        if (MeetingSummaryRunner.isRunning(record.id)) {
            Toast.makeText(this, R.string.meeting_minutes_running_toast, Toast.LENGTH_SHORT).show();
            return;
        }
        MeetingSummaryRunner.enqueue(this, record.id);
        listSignature = "";
        refreshList();
    }

    private void openDetail(String id) {
        startActivity(new Intent(this, MeetingDetailActivity.class)
                .putExtra(MeetingDetailActivity.EXTRA_MEETING_ID, id));
    }

    private void togglePlayback(MeetingRecord record, TextView metaView) {
        if (record.id.equals(playingId)) {
            stopPlayback();
            listSignature = "";
            refreshList();
            return;
        }
        stopPlayback();
        File file = MeetingStore.audioFile(this, record.audioName);
        if (!file.exists() || file.length() == 0L) {
            Toast.makeText(this, R.string.meeting_audio_missing, Toast.LENGTH_LONG).show();
            return;
        }
        try {
            MediaPlayer mp = new MediaPlayer();
            mp.setDataSource(file.getAbsolutePath());
            mp.prepare();
            mp.start();
            mp.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override
                public void onCompletion(MediaPlayer m) {
                    stopPlayback();
                    listSignature = "";
                    refreshList();
                }
            });
            player = mp;
            playingId = record.id;
            playingMetaView = metaView;
            playingRecord = record;
            listSignature = "";
            refreshList();
        } catch (Exception e) {
            stopPlayback();
            Toast.makeText(this, getString(R.string.meeting_play_failed,
                    e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()),
                    Toast.LENGTH_LONG).show();
        }
    }

    private void updatePlayingMeta() {
        if (player == null || playingMetaView == null || playingRecord == null) {
            return;
        }
        int position = 0;
        try {
            position = player.getCurrentPosition();
        } catch (Exception ignored) {
        }
        playingMetaView.setText(getString(R.string.meeting_play_position,
                MeetingRecord.formatDuration(position),
                MeetingRecord.formatDuration(playingRecord.durationMs)));
    }

    private void stopPlayback() {
        if (player != null) {
            try {
                if (player.isPlaying()) {
                    player.pause();
                }
            } catch (Exception ignored) {
            }
            try {
                player.release();
            } catch (Exception ignored) {
            }
            player = null;
        }
        playingId = null;
        playingMetaView = null;
        playingRecord = null;
    }

    @Override
    protected void onResume() {
        super.onResume();
        handler.removeCallbacks(refreshTask);
        handler.post(refreshTask);
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(refreshTask);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(refreshTask);
        stopPlayback();
        super.onDestroy();
    }
}
