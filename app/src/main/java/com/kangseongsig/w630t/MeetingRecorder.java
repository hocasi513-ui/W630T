package com.kangseongsig.w630t;

import android.content.Context;
import android.media.MediaRecorder;
import android.os.Build;
import android.util.Log;

import java.io.File;
import java.io.IOException;

/**
 * 1.0.3 — 회의 오디오를 AAC(.m4a, MPEG-4)로 녹음하는 MediaRecorder 래퍼.
 *
 * <p>일시정지·재개(API 24+)를 지원하며 minSdk 26 이므로 항상 쓸 수 있다.
 * 실패하면 예외를 삼키지 않고 RuntimeException 으로 알려 화면이 안내하게 한다.
 */
public final class MeetingRecorder {

    private static final String TAG = "MeetingRecorder";

    private MediaRecorder recorder;
    private boolean paused;

    /** 녹음을 시작한다. 실패하면 예외 메시지를 담은 IllegalStateException 을 던진다. */
    public void start(Context context, File output) throws IOException {
        release();
        File parent = output.getParentFile();
        if (parent != null && !parent.exists()) {
            //noinspection ResultOfMethodCallIgnored
            parent.mkdirs();
        }
        MediaRecorder created;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            created = new MediaRecorder(context);
        } else {
            created = new MediaRecorder();
        }
        try {
            created.setAudioSource(MediaRecorder.AudioSource.MIC);
            created.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            created.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
            created.setAudioChannels(1);
            created.setAudioSamplingRate(44100);
            created.setAudioEncodingBitRate(128000);
            created.setOutputFile(output.getAbsolutePath());
            created.prepare();
            created.start();
        } catch (Exception e) {
            try {
                created.release();
            } catch (Exception ignored) {
            }
            Log.w(TAG, "MediaRecorder start failed", e);
            throw new IllegalStateException(e.getMessage() == null
                    ? e.getClass().getSimpleName() : e.getMessage());
        }
        recorder = created;
        paused = false;
    }

    public boolean isRecording() {
        return recorder != null && !paused;
    }

    public boolean isPaused() {
        return recorder != null && paused;
    }

    /** 일시정지. 성공하면 true. */
    public boolean pause() {
        if (recorder == null || paused) {
            return false;
        }
        try {
            recorder.pause();
            paused = true;
            return true;
        } catch (Exception e) {
            Log.w(TAG, "pause failed", e);
            return false;
        }
    }

    /** 재개. 성공하면 true. */
    public boolean resume() {
        if (recorder == null || !paused) {
            return false;
        }
        try {
            recorder.resume();
            paused = false;
            return true;
        } catch (Exception e) {
            Log.w(TAG, "resume failed", e);
            return false;
        }
    }

    /** 녹음을 마치고 파일을 닫는다. 너무 짧아 데이터가 없으면 RuntimeException 이 날 수 있다. */
    public boolean stop() {
        if (recorder == null) {
            return false;
        }
        try {
            recorder.stop();
            return true;
        } catch (Exception e) {
            Log.w(TAG, "stop failed", e);
            return false;
        } finally {
            release();
        }
    }

    /** 어떤 이유로든 자원을 돌려준다. */
    public void release() {
        if (recorder == null) {
            return;
        }
        try {
            recorder.reset();
        } catch (Exception ignored) {
        }
        try {
            recorder.release();
        } catch (Exception ignored) {
        }
        recorder = null;
        paused = false;
    }
}
