package com.kangseongsig.w630t;

import android.annotation.SuppressLint;
import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.os.Build;
import android.util.Log;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 마이크 입력(16kHz mono PCM16)과 스피커 출력(24kHz mono PCM16)을 담당한다.
 * 자동 이득/에코 제거를 위해 VOICE_COMMUNICATION 소스를 쓰고, 블루투스 통화(SCO) 경로가
 * 잡혀 있으면 안경 마이크/스피커로 그대로 흘러간다.
 *
 * 출력은 두 갈래다.
 *  - OUTPUT_COMM : 통화 경로. 안경(블루투스 SCO)이 잡혀 있으면 안경 스피커, 아니면 폰.
 *                  대면 통역에서 상대 말의 한국어 번역(내 귀로)이 이 갈래로 나간다.
 *  - OUTPUT_MEDIA: 미디어 경로. 블루투스 통화 경로를 건드리지 않고 폰 스피커로만 크게 낸다.
 *                  대면 통역에서 내 말의 외국어 번역(상대에게)이 이 갈래로 나간다.
 * 두 경로의 AudioTrack 을 미리 만들어 두고 어느 쪽으로 보낼지만 바꾸기 때문에,
 * 재생 도중에 바꿔도 SCO 연결(안경 마이크)이 끊기지 않는다.
 */
public class AudioEngine {

    private static final String TAG = "AudioEngine";

    public static final int INPUT_RATE = 16000;
    public static final int OUTPUT_RATE = 24000;
    private static final int INPUT_CHUNK_BYTES = 1280; // 40ms

    /** 통화 경로(안경 또는 폰 통화 출력). */
    public static final int OUTPUT_COMM = 0;
    /** 미디어 경로(폰 스피커). 상대에게 들려줄 때. */
    public static final int OUTPUT_MEDIA = 1;

    public interface MicListener {
        void onMic(byte[] data, int length);
    }

    private final Context context;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private volatile int outputRoute = OUTPUT_COMM;
    /** 통역에서 폰 스피커가 내 말을 다시 먹지 않도록 잠시 마이크를 올리지 않는다. */
    private volatile boolean uplinkMuted = false;

    private AudioRecord record;
    private Thread recordThread;
    private MicListener micListener;

    private AudioTrack commTrack;
    private Thread commThread;
    private final LinkedBlockingQueue<byte[]> commQueue = new LinkedBlockingQueue<>();

    private AudioTrack mediaTrack;
    private Thread mediaThread;
    private final LinkedBlockingQueue<byte[]> mediaQueue = new LinkedBlockingQueue<>();

    public AudioEngine(Context context) {
        this.context = context.getApplicationContext();
    }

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
                    // 올리지 않는 동안에도 계속 읽어서 마이크 버퍼가 밀리지 않게 한다.
                    if (read > 0 && micListener != null && !uplinkMuted) {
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
        commTrack = createTrack(true);
        mediaTrack = createTrack(false);
        boolean ok = false;
        if (commTrack != null) {
            commThread = startPlayer(commTrack, commQueue, "audio-play-comm");
            ok = true;
        }
        if (mediaTrack != null) {
            mediaThread = startPlayer(mediaTrack, mediaQueue, "audio-play-media");
            ok = true;
        }
        return ok;
    }

    private AudioTrack createTrack(boolean communication) {
        int minBuffer = AudioTrack.getMinBufferSize(OUTPUT_RATE,
                AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (minBuffer <= 0) {
            minBuffer = 4096;
        }
        int bufferSize = Math.max(minBuffer * 2, 8192);
        AudioAttributes attributes = new AudioAttributes.Builder()
                .setUsage(communication
                        ? AudioAttributes.USAGE_VOICE_COMMUNICATION
                        : AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build();
        AudioFormat format = new AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(OUTPUT_RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build();
        AudioTrack track = null;
        try {
            track = new AudioTrack.Builder()
                    .setAudioAttributes(attributes)
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(bufferSize)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build();
            if (track.getState() != AudioTrack.STATE_INITIALIZED) {
                track.release();
                return null;
            }
        } catch (Exception e) {
            Log.e(TAG, "AudioTrack failed (" + communication + ")", e);
            return null;
        }
        if (!communication) {
            // 미디어 경로는 블루투스가 아니라 폰의 아래쪽 스피커로 보내 달라고 지정한다.
            AudioDeviceInfo speaker = findBuiltinSpeaker();
            if (speaker != null) {
                boolean accepted = track.setPreferredDevice(speaker);
                Log.i(TAG, "media track -> built-in speaker: " + accepted);
            }
        }
        try {
            track.play();
        } catch (Exception e) {
            Log.e(TAG, "track.play failed", e);
            track.release();
            return null;
        }
        return track;
    }

    private AudioDeviceInfo findBuiltinSpeaker() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            return null;
        }
        try {
            AudioManager manager =
                    (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
            if (manager == null) {
                return null;
            }
            for (AudioDeviceInfo info : manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
                if (info.getType() == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) {
                    return info;
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "findBuiltinSpeaker failed", e);
        }
        return null;
    }

    private Thread startPlayer(final AudioTrack track,
                               final LinkedBlockingQueue<byte[]> queue,
                               String name) {
        Thread thread = new Thread(new Runnable() {
            @Override
            public void run() {
                while (running.get()) {
                    byte[] chunk;
                    try {
                        chunk = queue.poll(200, TimeUnit.MILLISECONDS);
                    } catch (InterruptedException e) {
                        break;
                    }
                    if (chunk == null) {
                        continue;
                    }
                    try {
                        track.write(chunk, 0, chunk.length);
                    } catch (Exception e) {
                        Log.w(TAG, "write failed", e);
                        break;
                    }
                }
            }
        }, name);
        thread.start();
        return thread;
    }

    /** 지금 소리가 나갈 갈래. OUTPUT_COMM 또는 OUTPUT_MEDIA. */
    public int outputRoute() {
        return outputRoute;
    }

    /**
     * 소리 갈래를 바꾼다. 두 AudioTrack 은 그대로 두고 어느 쪽에 넣을지만 바꾸므로
     * 블루투스 SCO 연결(안경 마이크)은 끊기지 않는다. 남아 있던 반대쪽 소리는 비운다.
     */
    public void setOutputRoute(int route) {
        if (route != OUTPUT_COMM && route != OUTPUT_MEDIA) {
            return;
        }
        if (route == outputRoute) {
            return;
        }
        outputRoute = route;
        (route == OUTPUT_MEDIA ? commQueue : mediaQueue).clear();
        Log.i(TAG, "output route -> " + (route == OUTPUT_MEDIA ? "media(phone speaker)" : "comm"));
    }

    /** 통역에서 폰 스피커가 내 말을 다시 먹지 않도록 잠시 마이크를 올리지 않는다. */
    public void setUplinkMuted(boolean muted) {
        uplinkMuted = muted;
    }

    public void play(byte[] pcm) {
        if (pcm == null || pcm.length == 0 || !running.get()) {
            return;
        }
        if (outputRoute == OUTPUT_MEDIA && mediaTrack != null) {
            mediaQueue.offer(pcm);
        } else {
            // 미디어 트랙을 못 만들었으면 통화 경로로라도 들려준다.
            commQueue.offer(pcm);
        }
    }

    /** 사용자가 말을 시작하면 Gemini 가 보내는 interrupted 신호에서 현재 재생을 비운다. */
    public void interruptPlayback() {
        commQueue.clear();
        mediaQueue.clear();
        flush(commTrack);
        flush(mediaTrack);
    }

    private void flush(AudioTrack track) {
        if (track == null) {
            return;
        }
        try {
            track.pause();
            track.flush();
            track.play();
        } catch (Exception ignored) {
        }
    }

    public void stop() {
        running.set(false);
        uplinkMuted = false;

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

        if (commThread != null) {
            commThread.interrupt();
            commThread = null;
        }
        commQueue.clear();
        release(commTrack);
        commTrack = null;

        if (mediaThread != null) {
            mediaThread.interrupt();
            mediaThread = null;
        }
        mediaQueue.clear();
        release(mediaTrack);
        mediaTrack = null;

        outputRoute = OUTPUT_COMM;
    }

    private void release(AudioTrack track) {
        if (track == null) {
            return;
        }
        try {
            track.pause();
            track.flush();
        } catch (Exception ignored) {
        }
        try {
            track.release();
        } catch (Exception ignored) {
        }
    }
}
