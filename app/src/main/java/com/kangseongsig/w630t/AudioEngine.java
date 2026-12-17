package com.kangseongsig.w630t;

import android.annotation.SuppressLint;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.util.Log;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 마이크 입력(16kHz mono PCM16)과 스피커 출력(24kHz mono PCM16)을 담당한다.
 * 자동 이득/에코 제거를 위해 VOICE_COMMUNICATION 소스를 쓰고, 블루투스 통화(SCO) 경로가
 * 잡혀 있으면 안경 마이크/스피커로 그대로 흘러간다.
 */
public class AudioEngine {

    private static final String TAG = "AudioEngine";

    public static final int INPUT_RATE = 16000;
    public static final int OUTPUT_RATE = 24000;
    private static final int INPUT_CHUNK_BYTES = 1280; // 40ms

    public interface MicListener {
        void onMic(byte[] data, int length);
    }

    private final AtomicBoolean running = new AtomicBoolean(false);

    private AudioRecord record;
    private Thread recordThread;
    private MicListener micListener;

    private AudioTrack track;
    private Thread playThread;
    private final LinkedBlockingQueue<byte[]> playQueue = new LinkedBlockingQueue<>();

    public boolean start(MicListener listener) {
        stop();
        micListener = listener;
        running.set(true);
        boolean inputOk = startInput();
        boolean outputOk = startOutput();
        if (!inputOk && !outputOk) {
            running.set(false);
            return false;
        }
        return inputOk;
    }

    @SuppressLint("MissingPermission")
    private boolean startInput() {
        int minBuffer = AudioRecord.getMinBufferSize(INPUT_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (minBuffer <= 0) {
            minBuffer = 4096;
        }
        int bufferSize = Math.max(minBuffer * 2, INPUT_CHUNK_BYTES * 4);

        AudioRecord candidate = null;
        try {
            candidate = new AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    INPUT_RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, bufferSize);
            if (candidate.getState() != AudioRecord.STATE_INITIALIZED) {
                candidate.release();
                candidate = null;
            }
        } catch (Exception e) {
            Log.w(TAG, "VOICE_COMMUNICATION source failed", e);
            candidate = null;
        }

        if (candidate == null) {
            try {
                candidate = new AudioRecord(MediaRecorder.AudioSource.MIC,
                        INPUT_RATE, AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT, bufferSize);
                if (candidate.getState() != AudioRecord.STATE_INITIALIZED) {
                    candidate.release();
                    candidate = null;
                }
            } catch (Exception e) {
                Log.e(TAG, "MIC source failed", e);
                candidate = null;
            }
        }

        if (candidate == null) {
            Log.e(TAG, "AudioRecord could not be created");
            return false;
        }

        record = candidate;
        try {
            record.startRecording();
        } catch (Exception e) {
            Log.e(TAG, "startRecording failed", e);
            record.release();
            record = null;
            return false;
        }

        recordThread = new Thread(new Runnable() {
            @Override
            public void run() {
                byte[] buffer = new byte[INPUT_CHUNK_BYTES];
                while (running.get()) {
                    AudioRecord rec = record;
                    if (rec == null) {
                        break;
                    }
                    int read;
                    try {
                        read = rec.read(buffer, 0, buffer.length);
                    } catch (Exception e) {
                        Log.w(TAG, "read failed", e);
                        break;
                    }
                    if (read > 0 && micListener != null) {
                        byte[] chunk = new byte[read];
                        System.arraycopy(buffer, 0, chunk, 0, read);
                        micListener.onMic(chunk, read);
                    }
                }
            }
        }, "audio-record");
        recordThread.start();
        return true;
    }

    private boolean startOutput() {
        int minBuffer = AudioTrack.getMinBufferSize(OUTPUT_RATE,
                AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (minBuffer <= 0) {
            minBuffer = 4096;
        }
        int bufferSize = Math.max(minBuffer * 2, 8192);
        try {
            AudioAttributes attributes = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build();
            AudioFormat format = new AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(OUTPUT_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build();
            track = new AudioTrack.Builder()
                    .setAudioAttributes(attributes)
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(bufferSize)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build();
            if (track.getState() != AudioTrack.STATE_INITIALIZED) {
                track.release();
                track = null;
                return false;
            }
            track.play();
        } catch (Exception e) {
            Log.e(TAG, "AudioTrack failed", e);
            track = null;
            return false;
        }

        playThread = new Thread(new Runnable() {
            @Override
            public void run() {
                while (running.get()) {
                    byte[] chunk;
                    try {
                        chunk = playQueue.poll(200, TimeUnit.MILLISECONDS);
                    } catch (InterruptedException e) {
                        break;
                    }
                    if (chunk == null) {
                        continue;
                    }
                    AudioTrack t = track;
                    if (t == null) {
                        break;
                    }
                    try {
                        t.write(chunk, 0, chunk.length);
                    } catch (Exception e) {
                        Log.w(TAG, "write failed", e);
                        break;
                    }
                }
            }
        }, "audio-play");
        playThread.start();
        return true;
    }

    public void play(byte[] pcm) {
        if (pcm == null || pcm.length == 0 || !running.get()) {
            return;
        }
        playQueue.offer(pcm);
    }

    /** 사용자가 말을 시작하면 Gemini 가 보내는 interrupted 신호에서 현재 재생을 비운다. */
    public void interruptPlayback() {
        playQueue.clear();
        AudioTrack t = track;
        if (t != null) {
            try {
                t.pause();
                t.flush();
                t.play();
            } catch (Exception ignored) {
            }
        }
    }

    public void stop() {
        running.set(false);

        if (recordThread != null) {
            recordThread.interrupt();
            recordThread = null;
        }
        AudioRecord rec = record;
        record = null;
        if (rec != null) {
            try {
                rec.stop();
            } catch (Exception ignored) {
            }
            try {
                rec.release();
            } catch (Exception ignored) {
            }
        }

        if (playThread != null) {
            playThread.interrupt();
            playThread = null;
        }
        playQueue.clear();
        AudioTrack t = track;
        track = null;
        if (t != null) {
            try {
                t.pause();
                t.flush();
            } catch (Exception ignored) {
            }
            try {
                t.release();
            } catch (Exception ignored) {
            }
        }
    }
}
