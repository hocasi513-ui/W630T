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
 * 0.6.0 — 조용한 오프라인 호출어 엔진("헤이 제니").
 *
 * <p>Vosk(카디) 소형 영어 모델(vosk-model-small-en-us-0.15)을 앱 assets 에 넣어 두고,
 * 기기 안에서만 16kHz 마이크를 듣는다. 클라우드로 아무것도 보내지 않고, 안드로이드
 * 기본 음성인식처럼 "띠링" 비프음도 내지 않는다.
 *
 * <p>문법(grammar)을 {@code ["hey jenny", "hey jennie", "he jenny", "hey genie", "[unk]"]}
 * 로 제한해 두면, 인식기는 이 문구 아니면 [unk] 만 낸다. 그래서 "(김)제니", "이제 니" 같은
 * 한국어 잡음이 "hey jenny" 로 둔갑하는 일이 거의 없다(0.6.0 테스트 기록 참고).
 * 중국어·한국어 발음으로 "헤이 제니"라고 말해도 영어 모델이 "hey jenny" 로 받아쓴다.
 *
 * <p>모델 파일은 첫 사용 때 assets 에서 앱 전용 폴더로 한 번만 풀어 놓는다(약 68MB).
 */
public class WakeWordEngine {

    private static final String TAG = "WakeWord";

    /** assets 안의 모델 폴더 이름. */
    static final String ASSET_DIR = "vosk-model";
    /** 앱 전용 저장소에 풀어 놓을 폴더 이름. */
    static final String TARGET_DIR = "vosk-model";

    /** 인식 문법. 이 안의 문구 아니면 [unk]. */
    static final String GRAMMAR =
            "[\"hey jenny\", \"hey jennie\", \"he jenny\", \"hey genie\", \"[unk]\"]";

    /** 사용자에게 보여 줄 호출어. */
    public static final String PHRASE = "헤이 제니";

    private static final int SAMPLE_RATE = 16000;
    private static final int CHUNK_BYTES = 3200; // 100ms — 이 크기에서 부분 인식이 가장 잘 나온다

    private static final String[] HEY_WORDS = {"hey", "he", "hay"};
    private static final String[] NAME_WORDS =
            {"jenny", "jennie", "genie", "jinni", "jenny's", "jeny", "jenni"};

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
    private Listener listener;

    /** 모델은 한 번 올리면 대기 중에는 계속 재사용한다(다시 켤 때 1~2초 절약). */
    private static Model sharedModel;
    private static String sharedModelPath;

    /**
     * 알아들은 글자가 호출어인지. "hey jenny" 처럼 붙어 나오거나
     * "[unk] hey jenny" 처럼 군더더기가 붙어도 잡고, "jenny" 만 나온 경우는 잡지 않는다.
     * (단독 "제니"로 대화가 저절로 시작되는 것을 막는다)
     */
    public static boolean matches(String text) {
        if (text == null) {
            return false;
        }
        String cleaned = text.toLowerCase(Locale.ROOT).replaceAll("[^a-z'\\s]", " ").trim();
        if (cleaned.isEmpty()) {
            return false;
        }
        String[] words = cleaned.split("\\s+");
        for (int i = 1; i < words.length; i++) {
            if (isHey(words[i - 1]) && isName(words[i])) {
                return true;
            }
        }
        return false;
    }

    private static boolean isHey(String word) {
        for (String value : HEY_WORDS) {
            if (value.equals(word)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isName(String word) {
        for (String value : NAME_WORDS) {
            if (value.equals(word)) {
                return true;
            }
        }
        return false;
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

    /** releaseModel=true 면 모델까지 메모리에서 내린다(대화 시작 직전). */
    public void stop(boolean releaseModel) {
        running.set(false);
        Thread worker = thread;
        thread = null;
        if (worker != null && worker != Thread.currentThread()) {
            try {
                worker.join(1500L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        releaseRecord();
        closeRecognizer();
        if (releaseModel) {
            closeSharedModel();
        }
        listener = null;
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
            Recognizer rec = new Recognizer(model, (float) SAMPLE_RATE, GRAMMAR);
            recognizer = rec;

            mic = openMic();
            if (mic == null) {
                notifyError(context.getString(R.string.wake_no_mic));
                return;
            }
            record = mic;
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
                String text;
                if (rec.acceptWaveForm(chunk, read)) {
                    text = field(rec.getResult(), "text");
                } else {
                    text = field(rec.getPartialResult(), "partial");
                }
                if (matches(text)) {
                    running.set(false);
                    Listener current = listener;
                    if (current != null) {
                        current.onDetected(PHRASE);
                    }
                    return;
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

    private void releaseRecord() {
        AudioRecord active = record;
        record = null;
        if (active != null) {
            try {
                active.stop();
            } catch (Exception ignored) {
            }
            try {
                active.release();
            } catch (Exception ignored) {
            }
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
