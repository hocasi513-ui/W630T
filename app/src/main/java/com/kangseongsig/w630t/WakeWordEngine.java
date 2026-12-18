package com.kangseongsig.w630t;

import android.content.Context;
import android.content.res.AssetManager;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Process;
import android.util.Log;

import org.json.JSONObject;
import org.vosk.LibVosk;
import org.vosk.LogLevel;
import org.vosk.Model;
import org.vosk.Recognizer;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 0.6.0 — 조용한 오프라인 호출어 엔진. 0.7.0 에서 기기별 호출어(프리셋 5종·직접 입력)로 넓혔다.
 *
 * <p>Vosk(카디) 소형 영어 모델(vosk-model-small-en-us-0.15)을 앱 assets 에 넣어 두고,
 * 기기 안에서만 16kHz 마이크를 듣는다. 클라우드로 아무것도 보내지 않고, 안드로이드
 * 기본 음성인식처럼 "띠링" 비프음도 내지 않는다.
 *
 * <p>문법(grammar)을 {@link Prefs#wakeWordGrammar(Context)} 의 문구들로 제한해 두면,
 * 인식기는 이 문구 아니면 [unk] 만 낸다. 그래서 일반 한국어 잡음이 호출어로 둔갑하는 일이
 * 거의 없다. 판정은 발화가 끝나며 나오는 최종 결과(final result)에서만 한다 — 부분 결과
 * (partial)까지 보면 다른 이름이나 잡음이 잠깐 호출어처럼 보이는 오검출이 있었다.
 *
 * <p>모델 파일은 첫 사용 때 assets 에서 앱 전용 폴더로 한 번만 풀어 놓는다(약 68MB).
 */
public class WakeWordEngine {

    private static final String TAG = "WakeWord";

    /** assets 안의 모델 폴더 이름. */
    static final String ASSET_DIR = "vosk-model";
    /** 앱 전용 저장소에 풀어 놓을 폴더 이름. */
    static final String TARGET_DIR = "vosk-model";

    /** 기본 호출어(저장된 설정이 없을 때). */
    public static final String DEFAULT_PHRASE = "헤이 제니";

    private static final int SAMPLE_RATE = 16000;
    private static final int CHUNK_BYTES = 3200; // 100ms — 이 크기에서 부분 인식이 가장 잘 나온다

    public interface Listener {
        /** 모델을 푸는 중이거나 첫 준비 중. */
        void onLoading();

        /** 이제 듣고 있다. */
        void onListening();

        /** 호출어를 들었다(한 번만 부른다). */
        void onDetected(String phrase);

        /** 마이크나 모델을 쓸 수 없다. */
        void onError(String message);
    }

    private final AtomicBoolean running = new AtomicBoolean(false);
    private volatile Thread thread;
    private volatile AudioRecord record;
    private volatile Recognizer recognizer;
    private volatile boolean micReleased = true;
    private Listener listener;

    /** 모델은 한 번 올리면 대기 중에는 계속 재사용한다(다시 켤 때 1~2초 절약). */
    private static Model sharedModel;
    private static String sharedModelPath;

    /**
     * 알아들은 글자가 기본 호출어("헤이 제니")인지.
     * "hey jenny" 처럼 붙어 나오거나 "[unk] hey jenny" 처럼 군더더기가 붙어도 잡고,
     * "jenny" 만 나온 경우는 잡지 않는다. (단독 "제니"로 대화가 저절로 시작되는 것을 막는다)
     */
    public static boolean matches(String text) {
        return matches(text, WakeWordPresets.defaultGrammar());
    }

    /**
     * 알아들은 글자가 주어진 문법의 호출어 문구를 포함하는지. 문법의 문구 중 [unk] 는 뺀다.
     * 문구의 단어들이 알아들은 단어들 사이에 붙어서(연속으로) 나타나야 한다.
     */
    public static boolean matches(String text, String grammar) {
        String[] words = cleanWords(text);
        if (words.length == 0) {
            return false;
        }
        for (String phrase : WakeWordPresets.matchPhrasesOf(grammar)) {
            String[] wanted = cleanWords(phrase);
            if (wanted.length == 0 || wanted.length > words.length) {
                continue;
            }
            for (int start = 0; start + wanted.length <= words.length; start++) {
                boolean same = true;
                for (int i = 0; i < wanted.length; i++) {
                    if (!wanted[i].equals(words[start + i])) {
                        same = false;
                        break;
                    }
                }
                if (same) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String[] cleanWords(String text) {
        if (text == null) {
            return new String[0];
        }
        String cleaned = text.toLowerCase(Locale.ROOT).replaceAll("[^a-z'\\s]", " ").trim();
        if (cleaned.isEmpty()) {
            return new String[0];
        }
        return cleaned.split("\\s+");
    }

    /** 모델 파일이 이미 풀려 있는지. */
    public static boolean isModelReady(Context context) {
        return new File(modelDir(context), "am/final.mdl").exists();
    }

    private static File modelDir(Context context) {
        File base = context.getExternalFilesDir(null);
        if (base == null) {
            base = context.getFilesDir();
        }
        return new File(base, TARGET_DIR);
    }

    public boolean isRunning() {
        return running.get();
    }

    /**
     * 호출어 듣기를 시작한다. 모델이 아직 없으면 assets 에서 먼저 푼다(수 초).
     * 콜백은 백그라운드 스레드에서 오므로, 화면을 만지는 쪽은 메인 핸들러로 넘겨야 한다.
     */
    public void start(final Context context, final Listener value) {
        if (running.getAndSet(true)) {
            return;
        }
        listener = value;
        final Context app = context.getApplicationContext();
        thread = new Thread(new Runnable() {
            @Override
            public void run() {
                Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO);
                listen(app);
            }
        }, "wake-word");
        thread.start();
    }

    /** 듣기를 멈추고 마이크를 놓아 준다(다른 기능이 마이크를 쓸 수 있게). */
    public void stop() {
        stop(false);
    }

    /**
     * releaseModel=true 면 모델까지 메모리에서 내린다(대화 시작 직전).
     *
     * @return 녹음 스레드가 시간 안에 끝났고 마이크가 놓였으면 true.
     *         false 면 마이크가 아직 잡혀 있을 수 있으니 부른 쪽이 잠깐 뒤 다시 시도해야 한다.
     */
    public boolean stop(boolean releaseModel) {
        boolean ended = stopAndWait(1500L);
        if (releaseModel) {
            closeSharedModel();
        }
        return ended;
    }

    /**
     * 0.7.1 — 녹음 스레드를 확실히 끝내고 마이크를 놓을 때까지 기다린다.
     * 대화를 열기 전(마이크를 넘겨받기 전)에는 반드시 이 것을 쓴다.
     */
    public boolean stopAndWait(long timeoutMs) {
        RecordHandle handle = takeRecordHandle();
        Thread worker = thread;
        thread = null;
        boolean ended = shutdown(running, worker, handle, new Runnable() {
            @Override
            public void run() {
                closeRecognizer();
            }
        }, timeoutMs);
        listener = null;
        micReleased = true;
        return ended;
    }

    /** 지금 마이크(AudioRecord)가 놓여 있는지. */
    public boolean isMicReleased() {
        return micReleased || record == null;
    }

    /** AudioRecord 를 다루는 부분. 테스트에서 가짜로 바꿔 순서를 확인한다. */
    public interface RecordHandle {
        /** AudioRecord.stop() — 막혀 있는 read() 를 깨운다. */
        void stopQuietly();

        /** AudioRecord.release(). */
        void releaseQuietly();
    }

    /**
     * 녹음 스레드를 끝내고 마이크를 놓는 순서.
     *
     * <p>running=false → <b>AudioRecord.stop()</b>(막힌 read 를 깨운다) → 스레드 join → release.
     * 0.7.0 은 join 을 먼저 해서, 다른 앱이 마이크를 잡고 있어 read() 가 막혀 있으면
     * join 이 시간 초과로 끝나고 그 뒤에야 마이크를 놓았다. 그 사이 대화가 마이크를 열면
     * 두 곳에서 마이크를 잡아 대화가 아예 되지 않았다.
     *
     * @return 스레드가 시간 안에 끝났으면 true
     */
    static boolean shutdown(AtomicBoolean running, Thread worker, RecordHandle handle,
                            Runnable extraCleanup, long timeoutMs) {
        if (running != null) {
            running.set(false);
        }
        if (handle != null) {
            handle.stopQuietly();
        }
        boolean ended = true;
        if (worker != null && worker != Thread.currentThread()) {
            try {
                worker.join(Math.max(1L, timeoutMs));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                ended = false;
            }
            ended = ended && !worker.isAlive();
        }
        if (handle != null) {
            handle.releaseQuietly();
        }
        if (extraCleanup != null) {
            extraCleanup.run();
        }
        return ended;
    }

    /** 지금 잡고 있는 AudioRecord 를 떼어 내고(다른 곳에서 놓을 수 있게) 핸들로 감싼다. */
    private RecordHandle takeRecordHandle() {
        final AudioRecord active = record;
        record = null;
        if (active == null) {
            return null;
        }
        micReleased = false;
        return new RecordHandle() {
            @Override
            public void stopQuietly() {
                try {
                    active.stop();
                } catch (Exception ignored) {
                }
            }

            @Override
            public void releaseQuietly() {
                try {
                    active.release();
                } catch (Exception ignored) {
                }
            }
        };
    }

    private void listen(Context context) {
        AudioRecord mic = null;
        try {
            notifyLoading(context);
            String path = ensureModel(context);
            if (!running.get()) {
                return;
            }
            Model model = sharedModel(path);
            if (!running.get()) {
                return;
            }
            // 0.7.0 — 지금 고른 호출어의 문법을 읽는다. 비어 있거나 깨졌으면 기본 호출어로 돌아간다.
            String grammar = Prefs.wakeWordGrammar(context);
            String label = Prefs.wakeWordLabel(context);
            if (WakeWordPresets.phrasesOf(grammar).isEmpty()) {
                grammar = WakeWordPresets.defaultGrammar();
                label = WakeWordPresets.defaultPreset().label;
            }
            Recognizer rec;
            try {
                rec = new Recognizer(model, (float) SAMPLE_RATE, grammar);
            } catch (Throwable grammarError) {
                // 문법을 만들지 못하면(사전에 없는 단어 등) 조용히 이상하게 듣지 않고 멈춰서 알린다.
                Log.e(TAG, "wake grammar failed", grammarError);
                notifyError(context.getString(R.string.wake_grammar_error));
                return;
            }
            recognizer = rec;

            mic = openMic();
            if (mic == null) {
                notifyError(context.getString(R.string.wake_no_mic));
                return;
            }
            record = mic;
            micReleased = false;
            mic.startRecording();
            notifyListening();

            byte[] chunk = new byte[CHUNK_BYTES];
            while (running.get()) {
                int read = mic.read(chunk, 0, chunk.length);
                if (read <= 0) {
                    if (read == AudioRecord.ERROR_INVALID_OPERATION || read == AudioRecord.ERROR_BAD_VALUE) {
                        notifyError(context.getString(R.string.wake_no_mic));
                        return;
                    }
                    continue;
                }
                // 부분 결과는 다른 이름·잡음이 잠깐 호출어처럼 보이는 오검출이 있어 보지 않는다.
                // 발화가 끝나며 나오는 최종 결과에서만 호출어를 확인한다.
                if (rec.acceptWaveForm(chunk, read)) {
                    String text = field(rec.getResult(), "text");
                    if (matches(text, grammar)) {
                        running.set(false);
                        Listener current = listener;
                        if (current != null) {
                            current.onDetected(label);
                        }
                        return;
                    }
                }
            }
        } catch (UnsatisfiedLinkError e) {
            // 이 기기에 맞는 네이티브 라이브러리가 없는 경우(에뮬레이터 등).
            Log.e(TAG, "vosk native library missing", e);
            notifyError(context.getString(R.string.wake_engine_unavailable));
        } catch (Throwable e) {
            Log.e(TAG, "wake word failed", e);
            if (running.get()) {
                notifyError(context.getString(R.string.wake_engine_unavailable));
            }
        } finally {
            running.set(false);
            micReleased = true;
            if (mic != null) {
                try {
                    mic.stop();
                } catch (Exception ignored) {
                }
                try {
                    mic.release();
                } catch (Exception ignored) {
                }
            }
            if (record == mic) {
                record = null;
            }
            closeRecognizer();
        }
    }

    @SuppressWarnings("MissingPermission")
    private AudioRecord openMic() {
        try {
            int min = AudioRecord.getMinBufferSize(SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            int size = Math.max(min > 0 ? min * 2 : 0, 8192);
            AudioRecord candidate = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size);
            if (candidate.getState() != AudioRecord.STATE_INITIALIZED) {
                candidate.release();
                candidate = new AudioRecord(MediaRecorder.AudioSource.MIC,
                        SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT, size);
            }
            if (candidate.getState() != AudioRecord.STATE_INITIALIZED) {
                candidate.release();
                return null;
            }
            return candidate;
        } catch (Exception e) {
            Log.e(TAG, "openMic failed", e);
            return null;
        }
    }

    private void closeRecognizer() {
        Recognizer active = recognizer;
        recognizer = null;
        if (active != null) {
            try {
                active.close();
            } catch (Exception ignored) {
            }
        }
    }

    private synchronized Model sharedModel(String path) throws IOException {
        if (sharedModel == null || sharedModelPath == null || !sharedModelPath.equals(path)) {
            closeSharedModel();
            LibVosk.setLogLevel(LogLevel.WARNINGS);
            sharedModel = new Model(path);
            sharedModelPath = path;
        }
        return sharedModel;
    }

    private static synchronized void closeSharedModel() {
        Model active = sharedModel;
        sharedModel = null;
        sharedModelPath = null;
        if (active != null) {
            try {
                active.close();
            } catch (Exception ignored) {
            }
        }
    }

    private void notifyLoading(Context context) {
        Listener current = listener;
        if (current != null) {
            current.onLoading();
        }
    }

    private void notifyListening() {
        Listener current = listener;
        if (current != null) {
            current.onListening();
        }
    }

    private void notifyError(String message) {
        Listener current = listener;
        if (current != null) {
            current.onError(message);
        }
    }

    private static String field(String json, String key) {
        if (json == null || json.isEmpty()) {
            return "";
        }
        try {
            return new JSONObject(json).optString(key, "");
        } catch (Exception e) {
            return "";
        }
    }

    /** assets 의 모델을 앱 전용 폴더로 한 번만 복사하고 그 경로를 돌려준다. */
    static String ensureModel(Context context) throws IOException {
        File dir = modelDir(context);
        if (new File(dir, "am/final.mdl").exists() && new File(dir, "conf/model.conf").exists()) {
            return dir.getAbsolutePath();
        }
        if (dir.exists() && !dir.isDirectory()) {
            //noinspection ResultOfMethodCallIgnored
            dir.delete();
        }
        copyAssets(context.getAssets(), ASSET_DIR, dir);
        if (!new File(dir, "am/final.mdl").exists()) {
            throw new IOException("model copy incomplete: " + dir);
        }
        return dir.getAbsolutePath();
    }

    private static void copyAssets(AssetManager assets, String source, File target) throws IOException {
        String[] children = assets.list(source);
        if (children != null && children.length > 0) {
            if (!target.exists() && !target.mkdirs()) {
                throw new IOException("mkdirs failed: " + target);
            }
            for (String child : children) {
                copyAssets(assets, source + "/" + child, new File(target, child));
            }
            return;
        }
        File parent = target.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.exists()) {
            throw new IOException("mkdirs failed: " + parent);
        }
        InputStream in = null;
        OutputStream out = null;
        try {
            in = assets.open(source);
            out = new FileOutputStream(target);
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) > 0) {
                out.write(buffer, 0, read);
            }
        } finally {
            if (out != null) {
                try {
                    out.close();
                } catch (IOException ignored) {
                }
            }
            if (in != null) {
                try {
                    in.close();
                } catch (IOException ignored) {
                }
            }
        }
    }
}
