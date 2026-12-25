package com.kangseongsig.w630t;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.media.MediaPlayer;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import java.io.File;

/**
 * 1.0.3 — 저장된 회의 하나의 상세 화면: 녹음 재생 · AI 회의록 정리/보기 · 복사/공유/파일 저장 · 삭제.
 */
public class MeetingDetailActivity extends AppCompatActivity {

    public static final String EXTRA_MEETING_ID = "meeting_id";
    private static final long REFRESH_MS = 600L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private String recordId;
    private String renderedSignature = "";

    private TextView titleText;
    private TextView metaText;
    private TextView statusText;
    private TextView minutesText;
    private Button backButton;
    private Button playButton;
    private Button summarizeButton;
    private Button copyButton;
    private Button shareButton;
    private Button saveButton;
    private Button deleteButton;

    private MediaPlayer player;
    private MeetingRecord current;

    private final Runnable refreshTask = new Runnable() {
        @Override
        public void run() {
            refresh();
            handler.postDelayed(this, REFRESH_MS);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_meeting_detail);

        recordId = getIntent() == null ? null : getIntent().getStringExtra(EXTRA_MEETING_ID);
        titleText = findViewById(R.id.meetingDetailTitle);
        metaText = findViewById(R.id.meetingDetailMeta);
        statusText = findViewById(R.id.meetingDetailStatus);
        minutesText = findViewById(R.id.meetingDetailMinutes);
        backButton = findViewById(R.id.meetingDetailBack);
        playButton = findViewById(R.id.meetingDetailPlay);
        summarizeButton = findViewById(R.id.meetingDetailSummarize);
        copyButton = findViewById(R.id.meetingDetailCopy);
        shareButton = findViewById(R.id.meetingDetailShare);
        saveButton = findViewById(R.id.meetingDetailSave);
        deleteButton = findViewById(R.id.meetingDetailDelete);

        backButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        playButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                togglePlayback();
            }
        });
        summarizeButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onSummarizeClicked();
            }
        });
        copyButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                copyMinutes();
            }
        });
        shareButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                shareMinutes();
            }
        });
        saveButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                saveMinutesFile();
            }
        });
        deleteButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmDelete();
            }
        });
        refresh();
    }

    private void refresh() {
        MeetingRecord record = MeetingStore.get(this, recordId);
        if (record == null) {
            stopPlayback();
            finish();
            return;
        }
        current = record;
        boolean running = MeetingSummaryRunner.isRunning(record.id);
        String signature = record.id + ":" + record.status + ":" + running + ":"
                + record.summarizedAt + ":" + (record.minutes == null ? 0 : record.minutes.toPlainText().hashCode());
        if (!signature.equals(renderedSignature)) {
            renderedSignature = signature;
            render(record, running);
        }
        updatePlaybackUi();
    }

    private void render(MeetingRecord record, boolean running) {
        titleText.setText(record.title);
        metaText.setText(getString(R.string.meeting_item_meta,
                MeetingRecord.formatDateTime(record.createdAt),
                MeetingRecord.formatDuration(record.durationMs),
                record.isDone() ? getString(R.string.meeting_status_label_done)
                        : running ? getString(R.string.meeting_status_label_summarizing)
                        : MeetingRecord.STATUS_ERROR.equals(record.status)
                        ? getString(R.string.meeting_status_label_error)
                        : getString(R.string.meeting_status_label_recorded)));

        boolean hasMinutes = record.hasMinutes();
        if (hasMinutes) {
            minutesText.setVisibility(View.VISIBLE);
            minutesText.setText(record.minutes.toPlainText());
            statusText.setVisibility(View.GONE);
        } else {
            minutesText.setVisibility(View.GONE);
            statusText.setVisibility(View.VISIBLE);
            if (running) {
                statusText.setText(R.string.meeting_minutes_wait);
            } else if (MeetingRecord.STATUS_ERROR.equals(record.status)
                    && record.error != null && !record.error.isEmpty()) {
                statusText.setText(getString(R.string.meeting_minutes_failed, record.error));
            } else {
                statusText.setText(R.string.meeting_minutes_none);
            }
        }

        if (running) {
            summarizeButton.setText(R.string.meeting_minutes_running);
            summarizeButton.setEnabled(false);
        } else if (hasMinutes) {
            summarizeButton.setText(R.string.meeting_minutes_retry);
            summarizeButton.setEnabled(true);
        } else if (MeetingRecord.STATUS_ERROR.equals(record.status)) {
            summarizeButton.setText(R.string.meeting_minutes_retry);
            summarizeButton.setEnabled(true);
        } else {
            summarizeButton.setText(R.string.meeting_minutes_make);
            summarizeButton.setEnabled(true);
        }

        copyButton.setEnabled(hasMinutes);
        shareButton.setEnabled(hasMinutes);
        saveButton.setEnabled(hasMinutes);
        copyButton.setAlpha(hasMinutes ? 1f : 0.4f);
        shareButton.setAlpha(hasMinutes ? 1f : 0.4f);
        saveButton.setAlpha(hasMinutes ? 1f : 0.4f);
    }

    private void onSummarizeClicked() {
        MeetingRecord record = current;
        if (record == null) {
            return;
        }
        if (MeetingSummaryRunner.isRunning(record.id)) {
            Toast.makeText(this, R.string.meeting_minutes_running_toast, Toast.LENGTH_SHORT).show();
            return;
        }
        MeetingSummaryRunner.enqueue(this, record.id);
        renderedSignature = "";
        refresh();
    }

    private void copyMinutes() {
        MeetingRecord record = current;
        if (record == null || !record.hasMinutes()) {
            return;
        }
        ClipboardManager clipboard =
                (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard == null) {
            return;
        }
        clipboard.setPrimaryClip(ClipData.newPlainText(record.title,
                MeetingExport.buildExportText(record)));
        Toast.makeText(this, R.string.meeting_copied, Toast.LENGTH_SHORT).show();
    }

    private void shareMinutes() {
        MeetingRecord record = current;
        if (record == null || !record.hasMinutes()) {
            return;
        }
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("text/plain");
        send.putExtra(Intent.EXTRA_SUBJECT, record.title);
        send.putExtra(Intent.EXTRA_TEXT, MeetingExport.buildExportText(record));
        startActivity(Intent.createChooser(send, getString(R.string.meeting_share_title)));
    }

    private void saveMinutesFile() {
        final MeetingRecord record = current;
        if (record == null || !record.hasMinutes()) {
            return;
        }
        final Context app = getApplicationContext();
        final Context activity = this;
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final String location = MeetingExport.saveToDownloads(app, record);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            Toast.makeText(activity,
                                    getString(R.string.meeting_saved, location),
                                    Toast.LENGTH_LONG).show();
                        }
                    });
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            Toast.makeText(activity, getString(R.string.meeting_save_failed,
                                    e.getMessage() == null ? e.getClass().getSimpleName()
                                            : e.getMessage()), Toast.LENGTH_LONG).show();
                        }
                    });
                }
            }
        }, "meeting-save").start();
    }

    private void confirmDelete() {
        final MeetingRecord record = current;
        if (record == null) {
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.meeting_delete_title)
                .setMessage(R.string.meeting_delete_message)
                .setPositiveButton(R.string.meeting_delete_ok,
                        (dialog, which) -> {
                            stopPlayback();
                            MeetingStore.delete(MeetingDetailActivity.this, record.id);
                            finish();
                        })
                .setNegativeButton(R.string.meeting_delete_cancel, null)
                .show();
    }

    // ---- 재생 ----

    private void togglePlayback() {
        if (player != null) {
            stopPlayback();
            updatePlaybackUi();
            return;
        }
        MeetingRecord record = current;
        if (record == null) {
            return;
        }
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
                    updatePlaybackUi();
                }
            });
            player = mp;
            updatePlaybackUi();
        } catch (Exception e) {
            stopPlayback();
            Toast.makeText(this, getString(R.string.meeting_play_failed,
                    e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()),
                    Toast.LENGTH_LONG).show();
        }
    }

    private void updatePlaybackUi() {
        if (player == null) {
            playButton.setText(R.string.meeting_play);
            return;
        }
        int position = 0;
        try {
            position = player.getCurrentPosition();
        } catch (Exception ignored) {
        }
        long duration = current == null ? 0L : current.durationMs;
        playButton.setText(getString(R.string.meeting_play_position,
                MeetingRecord.formatDuration(position),
                MeetingRecord.formatDuration(duration)));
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
