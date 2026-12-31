package com.kangseongsig.w630t;

import android.annotation.SuppressLint;
import android.content.Context;
import android.media.AudioFormat;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
import android.media.projection.MediaProjection;
import android.os.Build;
import android.os.Process;
import android.util.Log;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 1.0.7 — 📺 동영상 소리 실시간 번역의 내부 오디오 캡처.
 *
 * <p>MediaProjection(화면 공유 동의)으로 다른 앱이 재생하는 소리만 {@code AudioRecord} 로 받는다.
 * <ul>
 *   <li>{@link AudioPlaybackCaptureConfiguration.Builder} 에 USAGE_MEDIA·USAGE_GAME·USAGE_UNKNOWN 을
 *       넣고 {@code excludeUid(Process.myUid())} 로 우리 앱 소리(이어폰으로 나가는 한국어 번역 음성)를 뺀다
 *       — 번역 음성이 다시 캡처되어 되돌아오는 에코/반복을 막는다.</li>
 *   <li>16kHz 모노 PCM16 을 요청하고, 기기가 다른 형식으로 줄 때도
 *       {@link PlaybackCapture#toMono16k} 로 맞춰 40ms(1,280바이트) 안팎 조각을 리스너에게 넘긴다.</li>
 *   <li>매 조각 RMS 를 재서 일정 시간(5초) 완전 무음이면 {@code onLevel(rms, true)} 로 알린다
 *       (재생이 안 됐거나 넷플릭스 같은 DRM 차단 앱일 수 있음).</li>
 * </ul>
 * 이 클래스는 캡처만 한다 — Gemini 업링크 전송과 통역 파이프라인은 {@link LiveSessionService} 가 맡는다.
 */
public class PlaybackCaptureEngine {

    private static final String TAG = "PlaybackCapture";

    public interface Listener {
        /** 16kHz 모노 PCM16 조각. */
        void onPcm(byte[] data, int length);

        /** 무음 감지 상태가 바뀌었을 때(5초 이상 계속 무음 = true, 소리가 돌아오면 false). */
        void onLevel(int rms, boolean silentStuck);
    }

    /**
     * 1.0.7 — 캡처 AudioRecord 형식 후보(앞의 것부터 시도).
     * 16kHz 모노를 먼저 요청하고, 기기가 그 형식을 열지 못하면 48kHz·44.1kHz 스테레오로 연 뒤
     * {@link PlaybackCapture#toMono16k} 로 16kHz 모노 PCM16 으로 바꿔 보낸다.
     */
    static final int[][] CAPTURE_FORMATS = {
            {PlaybackCapture.TARGET_SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, 1},
            {48000, AudioFormat.CHANNEL_IN_STEREO, 2},
            {44100, AudioFormat.CHANNEL_IN_STEREO, 2}
    };

    private final Context context;
    private final MediaProjection projection;
    private final Listener listener;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final PlaybackCapture.SilenceTracker silence = new PlaybackCapture.SilenceTracker();

    private volatile AudioRecord record;
    private Thread thread;
    private int sampleRate = PlaybackCapture.TARGET_SAMPLE_RATE;
    private int channels = PlaybackCapture.TARGET_CHANNELS;
    private volatile int lastRms = 0;
    private volatile boolean lastStuck = false;

    public PlaybackCaptureEngine(Context context, MediaProjection projection, Listener listener) {
        this.context = context == null ? null : context.getApplicationContext();
        this.projection = projection;
        this.listener = listener;
    }

    /**
     * 다른 앱의 재생 소리만 받도록 설정을 만든다.
     * USAGE_MEDIA·USAGE_GAME·USAGE_UNKNOWN + {@code excludeUid(Process.myUid())}.
     */
    @androidx.annotation.RequiresApi(Build.VERSION_CODES.Q)
    static AudioPlaybackCaptureConfiguration buildConfig(MediaProjection projection, int myUid) {
        PlaybackCapture.ConfigSpec spec = PlaybackCapture.configSpec(myUid);
        AudioPlaybackCaptureConfiguration.Builder builder =
                new AudioPlaybackCaptureConfiguration.Builder(projection);
        for (int usage : spec.usages()) {
            builder.addMatchingUsage(usage);
        }
        builder.excludeUid(spec.excludeUid());
        return builder.build();
    }

    /** 캡처 시작. 성공하면 읽기 스레드가 조각을 리스너로 넘긴다. */
    @SuppressLint("MissingPermission")
    public boolean start() {
        if (Build.VERSION.SDK_INT < PlaybackCapture.MIN_SDK || projection == null) {
            Log.w(TAG, "playback capture unavailable (sdk=" + Build.VERSION.SDK_INT + ")");
            return false;
        }
        stop();
        AudioRecord rec = null;
        try {
            AudioPlaybackCaptureConfiguration config = buildConfig(projection, Process.myUid());
            int usedRate = 0;
            int usedChannels = 0;
            for (int[] candidate : CAPTURE_FORMATS) {
                rec = openRecord(config, candidate[0], candidate[1]);
                if (rec != null) {
                    usedRate = candidate[0];
                    usedChannels = candidate[2];
                    break;
                }
            }
            if (rec == null) {
                Log.e(TAG, "AudioRecord could not be opened for playback capture");
                return false;
            }
            int rate = rec.getSampleRate();
            if (rate <= 0) {
                rate = usedRate;
            }
            int ch = rec.getChannelCount();
            if (ch <= 0) {
                ch = usedChannels;
            }
            sampleRate = rate;
            channels = ch;
            silence.reset();
            lastStuck = false;
            lastRms = 0;
            rec.startRecording();
            record = rec;
            running.set(true);
            thread = new Thread(readLoop, "playback-capture");
            thread.start();
            Log.i(TAG, "playback capture started: " + rate + "Hz " + ch + "ch, excludeUid="
                    + Process.myUid());
            return true;
        } catch (Throwable error) {
            Log.e(TAG, "playback capture start failed", error);
            if (rec != null) {
                try {
                    rec.release();
                } catch (Exception ignored) {
                }
            }
            stop();
            return false;
        }
    }

    /** 1.0.7 — 주어진 형식으로 캡처용 AudioRecord 를 연다. 초기화에 실패하면 null. */
    @SuppressLint("MissingPermission")
    @androidx.annotation.RequiresApi(Build.VERSION_CODES.Q)
    private static AudioRecord openRecord(AudioPlaybackCaptureConfiguration config,
                                          int sampleRate, int channelMask) {
        AudioRecord rec = null;
        try {
            int minBuffer = AudioRecord.getMinBufferSize(sampleRate, channelMask,
                    AudioFormat.ENCODING_PCM_16BIT);
            if (minBuffer <= 0) {
                minBuffer = 4096;
            }
            int bufferSize = Math.max(minBuffer * 2, PlaybackCapture.CHUNK_BYTES * 4);
            AudioFormat format = new AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(channelMask)
                    .build();
            rec = new AudioRecord.Builder()
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(bufferSize)
                    .setAudioPlaybackCaptureConfig(config)
                    .build();
            if (rec.getState() != AudioRecord.STATE_INITIALIZED) {
                Log.w(TAG, "AudioRecord not initialized: " + sampleRate + "Hz mask=" + channelMask);
                rec.release();
                return null;
            }
            return rec;
        } catch (Throwable error) {
            Log.w(TAG, "AudioRecord open failed: " + sampleRate + "Hz mask=" + channelMask, error);
            if (rec != null) {
                try {
                    rec.release();
                } catch (Exception ignored) {
                }
            }
            return null;
        }
    }

    private final Runnable readLoop = new Runnable() {
        @Override
        public void run() {
            // 실제 샘플레이트·채널에 맞춰 약 40ms 분량을 읽는다(16kHz 모노면 1,280바이트).
            int bytesPerSec = Math.max(1, sampleRate * Math.max(1, channels) * 2);
            int readSize = Math.max(PlaybackCapture.CHUNK_BYTES, bytesPerSec / 25);
            byte[] buffer = new byte[readSize];
            while (running.get()) {
                AudioRecord rec = record;
                if (rec == null) {
                    break;
                }
                int read;
                try {
                    read = rec.read(buffer, 0, buffer.length);
                } catch (Exception e) {
                    if (running.get()) {
                        Log.w(TAG, "read failed", e);
                    }
                    break;
                }
                if (read <= 0) {
                    continue;
                }
                byte[] pcm = PlaybackCapture.toMono16k(buffer, read, sampleRate, channels);
                if (pcm.length == 0) {
                    continue;
                }
                int rms = PlaybackCapture.rms(pcm, pcm.length);
                lastRms = rms;
                silence.onChunk(rms, PlaybackCapture.chunkMillis(pcm.length));
                boolean stuck = silence.isStuck();
                Listener current = listener;
                if (current == null) {
                    continue;
                }
                try {
                    current.onPcm(pcm, pcm.length);
                } catch (Exception e) {
                    Log.w(TAG, "listener.onPcm failed", e);
                }
                if (stuck != lastStuck) {
                    lastStuck = stuck;
                    try {
                        current.onLevel(rms, stuck);
                    } catch (Exception e) {
                        Log.w(TAG, "listener.onLevel failed", e);
                    }
                }
            }
        }
    };

    /** 마지막으로 읽은 조각의 RMS. */
    public int lastRms() {
        return lastRms;
    }

    /** 지금 "앱 소리가 안 잡혀요" 상태인지. */
    public boolean isSilentStuck() {
        return lastStuck;
    }

    public boolean isRunning() {
        return running.get();
    }

    /** 캡처를 멈추고 AudioRecord 를 놓는다. MediaProjection 정지는 소유자(LiveSessionService)가 한다. */
    public void stop() {
        running.set(false);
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
        Thread t = thread;
        thread = null;
        if (t != null) {
            t.interrupt();
        }
    }
}
