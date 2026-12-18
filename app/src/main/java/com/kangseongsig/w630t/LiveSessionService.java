package com.kangseongsig.w630t;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.SearchManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.MediaStore;
import android.util.Log;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;
import androidx.core.content.ContextCompat;

import org.json.JSONObject;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 화면이 꺼져 있어도(폰을 주머니에 넣어도) 마이크와 대화가 계속되도록 하는 포그라운드 서비스.
 * Gemini Live 연결, 오디오 입출력, 블루투스 라우팅을 모두 여기서 소유한다.
 *
 * 통역 모드(preset 1)에서는 대면 양방향 통역으로 동작한다.
 *  - 내가 한국어로 말하면 → 외국어 번역이 폰 스피커(미디어 경로)로 크게 나가고 큰 자막으로 뜬다.
 *  - 상대가 외국어로 말하면 → 한국어 번역이 안경 스피커(통화 경로)로 내 귀에 들어온다.
 * 어느 쪽인지는 입력/출력 자막의 언어를 보고 정한다(LangDetect).
 */
public class LiveSessionService extends Service {

    private static final String TAG = "LiveSession";
    private static final String CHANNEL_ID = "live_session";
    private static final String ACTION_CHANNEL_ID = "voice_actions";
    private static final int NOTIFICATION_ID = 1001;

    // 0.6.0 — 호출어 대기(대화가 없을 때 조용히 호출어만 듣는 상태). 0.7.0 — 고른 호출어로 동적 동작
    private static final String WAKE_CHANNEL_ID = "wake_word";
    private static final int WAKE_NOTIFICATION_ID = 1002;

    public static final String ACTION_START = "com.kangseongsig.w630t.action.START";
    public static final String ACTION_STOP = "com.kangseongsig.w630t.action.STOP";
    /** 호출어 대기 켜기(설정에 저장된 상태와 맞춘다). */
    public static final String ACTION_WAKE_ON = "com.kangseongsig.w630t.action.WAKE_ON";
    /** 호출어 대기 끄기(마이크까지 놓는다). */
    public static final String ACTION_WAKE_OFF = "com.kangseongsig.w630t.action.WAKE_OFF";
    /** 설정에서 호출어를 바꿔 저장했을 때: 대기 중이면 새 호출어로 즉시 다시 듣는다(0.7.0). */
    public static final String ACTION_WAKE_REFRESH = "com.kangseongsig.w630t.action.WAKE_REFRESH";
    public static final String EXTRA_ROUTE_GLASSES = "route_glasses";

    public interface Listener {
        void onSession(String status, boolean running);

        void onRoute(String description);

        void onInputText(String text);

        void onOutputText(String text);

        void onError(String message);

        /** 사진 촬영 진행 상황(1~4단계). */
        void onPhotoStage(int step, String text, int percent);

        /** 사진 질문의 답(대화 중이 아니어서 REST 로 받은 답). */
        void onPhotoAnswer(String text);

        /**
         * 대면 통역: 이번 차례에 들은 말(heard)과 지금까지 나온 번역문(translated).
         * turnComplete 가 true 면 그 차례가 끝난 것.
         */
        void onInterpreterUpdate(String heard, String translated, boolean translatedIsKorean,
                                 boolean turnComplete);

        /** 대면 통역: 지금 소리가 어디로 나가는지. forCounterpart 가 true 면 폰 스피커(상대에게). */
        void onInterpreterRoute(boolean forCounterpart, String description);

        /**
         * 음성 명령(또는 화면 조작)으로 대화 모드가 바뀌었을 때. 0: 자유 대화, 1: 통역, 2: 운전·이동.
         * 화면은 이 값을 보고 스피너·통역 화면을 맞춘다.
         */
        void onModeChanged(int preset);

        /** 음성 명령으로 폰 카메라 실시간 보기가 켜지거나 꺼졌을 때. */
        void onPhoneCameraChanged(boolean on);

        /** "헤이 제니" 호출 대기 상태가 바뀌었을 때(켜짐/꺼짐과 안내 문구). */
        default void onWakeState(boolean listening, String status) {
        }
    }

    private static final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private static volatile boolean running = false;
    private static volatile boolean wakeListening = false;
    private static volatile String wakeStatus = "";
    private static volatile String lastStatus = "대기 중";
    private static volatile LiveSessionService instance;

    private final Handler main = new Handler(Looper.getMainLooper());

    private GeminiLiveClient client;
    private AudioEngine audio;
    private AudioRouter router;
    private WakeWordEngine wakeEngine;
    private ToneGenerator wakeTone;
    private PowerManager.WakeLock wakeLock;
    /** 대화 시작 자체가 실패했을 때는 호출 대기로 돌아가지 않는다. */
    private boolean skipWakeRearm = false;
    private final StringBuilder sessionText = new StringBuilder();

    // ---- 대면 통역 상태 ----
    private volatile boolean interpreterMode = false;
    private volatile boolean forceSpeaker = false;
    /** 지금 나가는 소리가 상대용(외국어, 폰 스피커)인지. false 면 내 귀(한국어, 안경). */
    private volatile boolean routeForCounterpart = false;
    private boolean turnOpen = false;
    private boolean modelSpeaking = false;
    private boolean outputRouteLocked = false;
    private final StringBuilder heardText = new StringBuilder();
    private final StringBuilder translatedText = new StringBuilder();
    private volatile String lastTranslation = "";
    private volatile boolean lastTranslationKorean = false;
    private SpeakerTts speakerTts;

    /** "이제 그만" 으로 대화를 끝내는 중인지. 마지막 인사가 끝나면 세션을 종료한다. */
    private volatile boolean pendingEnd = false;
    /** 모드를 바꿔 새 세션을 열었을 때, 연결되면 한 번 보낼 안내 문장. */
    private volatile String pendingModeNotice = null;

    /** 폰 스피커로 나가던 소리가 다 끝난 뒤에 마이크를 다시 연다. */
    private final Runnable releaseUplink = new Runnable() {
        @Override
        public void run() {
            if (modelSpeaking) {
                return;
            }
            AudioEngine engine = audio;
            if (engine != null) {
                engine.setUplinkMuted(false);
            }
        }
    };

    public static void addListener(Listener value) {
        if (value != null && !listeners.contains(value)) {
            listeners.add(value);
        }
    }

    public static void removeListener(Listener value) {
        listeners.remove(value);
    }

    /** 지금 살아 있는 서비스(대화 중이면 사진 질문을 여기로 넘긴다). */
    public static LiveSessionService current() {
        return instance;
    }

    public static boolean isRunning() {
        return running;
    }

    public static String lastStatus() {
        return lastStatus;
    }

    /** "헤이 제니" 호출 대기 중인지(대화 중은 아니다). */
    public static boolean isListening() {
        return wakeListening;
    }

    public static String wakeStatus() {
        return wakeStatus;
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        PhotoAsk.warmUp(this);
        createChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;
        if (ACTION_STOP.equals(action)) {
            stopSession();
            return START_NOT_STICKY;
        }
        if (ACTION_WAKE_OFF.equals(action)) {
            // 스위치를 끈 경우: 듣던 마이크를 놓고 앱을 완전히 내린다.
            Prefs.setWakeWord(this, false);
            stopWakeListening();
            if (!running) {
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE);
                stopSelf();
            }
            return START_NOT_STICKY;
        }
        if (ACTION_WAKE_ON.equals(action)) {
            Prefs.setWakeWord(this, true);
            if (!running) {
                startWakeListening();
            }
            return START_NOT_STICKY;
        }
        if (ACTION_WAKE_REFRESH.equals(action)) {
            // 0.7.0 — 설정에서 호출어를 바꿨다. 대화 중이 아니면 새 호출어로 즉시 다시 듣는다.
            if (!running && Prefs.wakeWord(this)) {
                stopWakeListening(false);
                startWakeListening();
            }
            if (!running && !wakeListening) {
                // 마이크 권한이 없어 바로 멈춘 경우 서비스를 남기지 않는다.
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE);
                stopSelf();
            }
            return START_NOT_STICKY;
        }

        startInForeground();

        if (!running) {
            boolean routeGlasses = intent == null
                    || intent.getBooleanExtra(EXTRA_ROUTE_GLASSES, Prefs.routeGlasses(this));
            startSession(routeGlasses);
        }
        return START_NOT_STICKY;
    }

    private void startInForeground() {
        Intent openIntent = new Intent(this, MainActivity.class);
        PendingIntent openPending = PendingIntent.getActivity(this, 0, openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Intent stopIntent = new Intent(this, LiveSessionService.class);
        stopIntent.setAction(ACTION_STOP);
        PendingIntent stopPending = PendingIntent.getService(this, 1, stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification notification = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle(getString(R.string.notif_title))
                .setContentText(getString(R.string.notif_text))
                .setSmallIcon(R.drawable.ic_stat_live)
                .setOngoing(true)
                .setContentIntent(openPending)
                .addAction(0, getString(R.string.notif_stop), stopPending)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .build();

        try {
            int type = 0;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
            }
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type);
        } catch (Exception e) {
            Log.e(TAG, "startForeground failed", e);
        }
    }

    // ---- 0.6.0/0.7.0: 호출어 대기 ----

    /** 대화가 없을 때 마이크를 조용히 열고 호출어만 듣는다. */
    private void startWakeListening() {
        if (running || wakeListening) {
            return;
        }
        if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.RECORD_AUDIO)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            Prefs.setWakeWord(this, false);
            dispatchWake(false, getString(R.string.wake_need_mic));
            return;
        }
        wakeListening = true;
        wakeStatus = getString(R.string.wake_preparing);
        dispatchWake(true, wakeStatus);
        startWakeForeground();
        acquireWakeLock();
        wakeEngine = new WakeWordEngine();
        wakeEngine.start(this, wakeListener);
    }

    /** 듣기를 멈추고 마이크를 놓는다(대화 시작 직전에 반드시 부른다). */
    private void stopWakeListening() {
        stopWakeListening(true);
    }

    /** releaseModel=false 면 호출어 모델을 메모리에 남겨 새 호출어로 빨리 다시 시작한다. */
    private void stopWakeListening(boolean releaseModel) {
        WakeWordEngine engine = wakeEngine;
        wakeEngine = null;
        if (engine != null) {
            // 메모리를 아끼려고 모델까지 내린다(다시 켜면 1~2초 뒤 준비된다).
            engine.stop(releaseModel);
        }
        boolean wasListening = wakeListening;
        wakeListening = false;
        wakeStatus = "";
        releaseWakeLock();
        if (wasListening) {
            dispatchWake(false, "");
        }
    }

    /** 호출어 대기용 포그라운드 알림(대화 알림과 같은 자리를 쓴다). */
    private void startWakeForeground() {
        Intent openIntent = new Intent(this, MainActivity.class);
        PendingIntent openPending = PendingIntent.getActivity(this, 0, openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent offIntent = new Intent(this, LiveSessionService.class);
        offIntent.setAction(ACTION_WAKE_OFF);
        PendingIntent offPending = PendingIntent.getService(this, 2, offIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        String label = Prefs.wakeWordLabel(this);
        Notification notification = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle(getString(R.string.wake_notif_title, label))
                .setContentText(getString(R.string.wake_notif_text, label))
                .setSmallIcon(R.drawable.ic_stat_live)
                .setOngoing(true)
                .setContentIntent(openPending)
                .addAction(0, getString(R.string.wake_notif_off), offPending)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .build();
        try {
            int type = 0;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
            }
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type);
        } catch (Exception e) {
            Log.e(TAG, "startWakeForeground failed", e);
        }
    }

    private void acquireWakeLock() {
        if (wakeLock != null && wakeLock.isHeld()) {
            return;
        }
        try {
            PowerManager manager = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (manager == null) {
                return;
            }
            PowerManager.WakeLock lock = manager.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK, "w630t:wakeword");
            lock.setReferenceCounted(false);
            // 화면이 꺼져도 듣도록 잡지만, 배터리를 위해 1시간 단위로 스스로 갱신한다.
            lock.acquire(WAKE_LOCK_MS);
            wakeLock = lock;
            main.removeCallbacks(renewWakeLock);
            main.postDelayed(renewWakeLock, WAKE_LOCK_MS / 2);
        } catch (Exception e) {
            Log.w(TAG, "wake lock failed", e);
        }
    }

    private static final long WAKE_LOCK_MS = 60L * 60L * 1000L;

    private final Runnable renewWakeLock = new Runnable() {
        @Override
        public void run() {
            if (!wakeListening) {
                return;
            }
            PowerManager.WakeLock lock = wakeLock;
            if (lock != null) {
                try {
                    lock.acquire(WAKE_LOCK_MS);
                } catch (Exception ignored) {
                }
            }
            main.postDelayed(this, WAKE_LOCK_MS / 2);
        }
    };

    private void releaseWakeLock() {
        main.removeCallbacks(renewWakeLock);
        PowerManager.WakeLock lock = wakeLock;
        wakeLock = null;
        if (lock != null) {
            try {
                if (lock.isHeld()) {
                    lock.release();
                }
            } catch (Exception ignored) {
            }
        }
    }

    /** 호출어를 들었을 때: 마이크를 놓고, 짧은 소리로 알린 뒤 대화를 연다. */
    private void onWakeDetected() {
        if (!running) {
            stopWakeListening();
            playStartTone();
            startInForeground();
            status(getString(R.string.wake_detected, Prefs.wakeWordLabel(this)), false);
            // 마이크가 완전히 풀린 뒤에 대화를 시작한다.
            main.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (!running) {
                        startSession(Prefs.routeGlasses(LiveSessionService.this));
                    }
                }
            }, 350L);
        }
    }

    /** "띠링" 대신 아주 짧고 작은 시작음. 안경을 쓰고 있으면 폰에서만 조용히난다. */
    private void playStartTone() {
        try {
            if (wakeTone == null) {
                wakeTone = new ToneGenerator(AudioManager.STREAM_MUSIC, 35);
            }
            wakeTone.startTone(ToneGenerator.TONE_PROP_ACK, 120);
            main.postDelayed(new Runnable() {
                @Override
                public void run() {
                    ToneGenerator tone = wakeTone;
                    wakeTone = null;
                    if (tone != null) {
                        try {
                            tone.release();
                        } catch (Exception ignored) {
                        }
                    }
                }
            }, 800L);
        } catch (Exception e) {
            Log.w(TAG, "start tone failed", e);
        }
    }

    private void dispatchWake(final boolean on, final String text) {
        main.post(new Runnable() {
            @Override
            public void run() {
                for (Listener value : listeners) {
                    try {
                        value.onWakeState(on, text);
                    } catch (Exception ignored) {
                    }
                }
            }
        });
    }

    private final WakeWordEngine.Listener wakeListener = new WakeWordEngine.Listener() {
        @Override
        public void onLoading() {
            main.post(new Runnable() {
                @Override
                public void run() {
                    wakeStatus = getString(R.string.wake_preparing);
                    dispatchWake(true, wakeStatus);
                }
            });
        }

        @Override
        public void onListening() {
            main.post(new Runnable() {
                @Override
                public void run() {
                    wakeStatus = getString(R.string.wake_listening, Prefs.wakeWordLabel(LiveSessionService.this));
                    dispatchWake(true, wakeStatus);
                }
            });
        }

        @Override
        public void onDetected(String phrase) {
            main.post(new Runnable() {
                @Override
                public void run() {
                    onWakeDetected();
                }
            });
        }

        @Override
        public void onError(final String message) {
            main.post(new Runnable() {
                @Override
                public void run() {
                    Prefs.setWakeWord(LiveSessionService.this, false);
                    stopWakeListening();
                    notifyError(message);
                    dispatchWake(false, message);
                    if (!running) {
                        ServiceCompat.stopForeground(LiveSessionService.this,
                                ServiceCompat.STOP_FOREGROUND_REMOVE);
                        stopSelf();
                    }
                }
            });
        }
    };

    private void startSession(boolean routeGlasses) {
        // 대화가 마이크를 쓰므로 호출 대기는 먼저 완전히 멈춘다(마이크 충돌 방지).
        stopWakeListening();
        String apiKey = Prefs.apiKey(this);
        if (apiKey.isEmpty()) {
            // 시작 자체가 안 된 경우에는 호출 대기로 돌아가지 않는다(같은 오류 반복 방지).
            skipWakeRearm = true;
            notifyError("Gemini API 키가 없습니다. 설정에서 키를 입력해 주세요.");
            stopSelf();
            return;
        }

        running = true;
        sessionText.setLength(0);
        resetInterpreterState();
        interpreterMode = Prefs.preset(this) == 1;
        forceSpeaker = interpreterMode && Prefs.interpForceSpeaker(this);
        status("연결 준비 중…", true);

        audio = new AudioEngine(this);
        router = new AudioRouter(this);

        String prompt = buildPrompt(Prefs.preset(this));

        client = new GeminiLiveClient(
                apiKey,
                Prefs.model(this),
                prompt,
                Prefs.voice(this),
                Prefs.voiceCommands(this),
                liveListener);

        router.start(routeGlasses, Prefs.glassesAddress(this), new AudioRouter.Callback() {
            @Override
            public void onRouted(String description) {
                dispatchRoute(description);
            }
        });
        if (interpreterMode && forceSpeaker) {
            router.setForceSpeaker(true);
        }

        boolean started = audio.start(new AudioEngine.MicListener() {
            @Override
            public void onMic(byte[] data, int length) {
                GeminiLiveClient active = client;
                if (active != null) {
                    active.sendAudio(data, length);
                }
            }
        });

        if (!started) {
            skipWakeRearm = true;
            notifyError("마이크를 열 수 없습니다. 마이크 권한을 확인해 주세요.");
            stopSession();
            return;
        }

        applyOutputRoute();
        client.connect();
    }

    private String promptForPreset(int preset) {
        switch (preset) {
            case 1:
                return getString(R.string.preset_prompt_interpreter);
            case 2:
                return getString(R.string.preset_prompt_drive);
            default:
                return getString(R.string.preset_prompt_free);
        }
    }

    /**
     * 이번 세션에 보낼 시스템 프롬프트. 모드별 성격 프롬프트 뒤에
     * 음성 명령(모드 바꾸기·화면 열기·끝내기) 안내를 붙인다.
     * 음성 명령을 끈 사용자에게는 도구도 보내지 않으므로 안내도 붙이지 않는다.
     */
    private String buildPrompt(int preset) {
        String base = (preset == 0) ? Prefs.systemPrompt(this) : promptForPreset(preset);
        if (Prefs.voiceCommands(this)) {
            base = base + "\n\n" + getString(R.string.prompt_voice_commands);
        }
        return base;
    }

    private String presetName() {
        String[] presets = getResources().getStringArray(R.array.presets);
        int index = Prefs.preset(this);
        return (index >= 0 && index < presets.length) ? presets[index] : presets[0];
    }

    // ---- 음성 명령: 모드·화면 전환, 대화 끝내기 ----

    /** 화면(스피너)에서 모드를 바꿀 때도 바로 적용한다. */
    public void switchPreset(int preset) {
        applyPreset(preset, false);
    }

    /** 모드 이름을 preset 번호로. 0 자유, 1 통역, 2 운전. 모르는 값은 -1. */
    static int presetForMode(String mode) {
        String key = mode == null ? "" : mode.trim().toLowerCase(Locale.ROOT);
        if (key.isEmpty()) {
            return -1;
        }
        if (key.equals("free") || key.equals("0") || key.contains("자유")) {
            return 0;
        }
        if (key.equals("interpreter") || key.equals("interp") || key.equals("translation")
                || key.equals("1") || key.contains("통역")) {
            return 1;
        }
        if (key.equals("drive") || key.equals("driving") || key.equals("2")
                || key.contains("운전")) {
            return 2;
        }
        return -1;
    }

    /**
     * 대화 모드를 바꾸고, 대화 중이면 새 모드 프롬프트로 세션을 다시 연결한다.
     * 통역 모드로 바꾸면 통역 화면을 열고, 통역 화면에 있었다면 화면이 스스로 메인으로 돌아간다.
     */
    private void applyPreset(int preset, boolean fromVoice) {
        final int clamped = Math.max(0, Math.min(2, preset));
        Prefs.setPreset(this, clamped);
        dispatchModeChanged(clamped);

        if (running) {
            restartForPreset(clamped);
            updateNotificationText(getString(R.string.mode_switched_status, presetName()));
        }
        if (clamped == 1) {
            openInterpreterScreen();
        }
        Log.i(TAG, "mode -> " + clamped + (fromVoice ? " (voice)" : " (screen)"));
    }

    /** 새 모드 시스템 프롬프트로 라이브 세션만 다시 연결한다(마이크·오디오 경로는 그대로). */
    private void restartForPreset(int preset) {
        GeminiLiveClient oldClient = client;
        client = null;
        if (oldClient != null) {
            oldClient.close();
        }

        interpreterMode = preset == 1;
        forceSpeaker = interpreterMode && Prefs.interpForceSpeaker(this);
        resetInterpreterState();
        AudioRouter activeRouter = router;
        if (activeRouter != null) {
            activeRouter.setForceSpeaker(forceSpeaker);
        }

        pendingModeNotice = noticeForPreset(preset);
        GeminiLiveClient fresh = new GeminiLiveClient(
                Prefs.apiKey(this),
                Prefs.model(this),
                buildPrompt(preset),
                Prefs.voice(this),
                Prefs.voiceCommands(this),
                liveListener);
        client = fresh;
        applyOutputRoute();
        status(getString(R.string.mode_switched_status, presetName()), true);
        fresh.connect();
    }

    /** 새 세션이 연결되면 한 번 말해 줄 안내. 통역 모드에서는 이 문장을 통역하지 않게 한다. */
    private String noticeForPreset(int preset) {
        switch (preset) {
            case 1:
                return "시스템 알림: 지금 대화 모드가 한국어↔외국어 대면 통역으로 바뀌었습니다. "
                        + "이 문장을 통역하지 말고 성식 님에게만 한국어로 '통역 모드로 바뀌었습니다'라고 짧게 말하세요.";
            case 2:
                return "시스템 알림: 지금 대화 모드가 운전·이동 모드로 바뀌었습니다. "
                        + "한국어로 '운전 모드로 바뀌었습니다'라고만 짧게 말하세요.";
            default:
                return "시스템 알림: 지금 대화 모드가 자유 대화로 바뀌었습니다. "
                        + "한국어로 '자유 대화 모드로 바뀌었습니다'라고만 짧게 말하세요.";
        }
    }

    private void openInterpreterScreen() {
        if ("interpreter".equals(AppState.screen())) {
            return;
        }
        launchOrNotify(new Intent(this, InterpreterActivity.class),
                getString(R.string.voice_open_interpreter));
    }

    /** 말로 화면 열기. 아는 화면이면 true. */
    private boolean openScreen(String screen) {
        String key = screen == null ? "" : screen.trim().toLowerCase(Locale.ROOT);
        if (key.isEmpty() || "main".equals(key) || "home".equals(key) || key.contains("메인")) {
            launchOrNotify(new Intent(this, MainActivity.class), getString(R.string.voice_open_main));
            return true;
        }
        if ("logs".equals(key) || "log".equals(key) || "history".equals(key) || "notes".equals(key)
                || key.contains("기록")) {
            launchOrNotify(new Intent(this, LogActivity.class), getString(R.string.voice_open_logs));
            return true;
        }
        if ("settings".equals(key) || "setting".equals(key) || "preferences".equals(key)
                || key.contains("설정")) {
            launchOrNotify(new Intent(this, SettingsActivity.class), getString(R.string.voice_open_settings));
            return true;
        }
        if ("guide".equals(key) || "help".equals(key) || key.contains("도움말")) {
            launchOrNotify(new Intent(this, GuideActivity.class), getString(R.string.voice_open_guide));
            return true;
        }
        return false;
    }

    /** "이제 그만" — 마지막 인사를 기다렸다가 세션을 끝낸다. 인사가 없으면 8초 뒤 종료. */
    private void finishByVoice() {
        if (!running) {
            stopSession();
            return;
        }
        pendingEnd = true;
        main.removeCallbacks(forceEnd);
        main.postDelayed(forceEnd, 8000L);
        status(getString(R.string.voice_end_status), true);
    }

    private final Runnable forceEnd = new Runnable() {
        @Override
        public void run() {
            if (pendingEnd) {
                pendingEnd = false;
                stopSession();
            }
        }
    };

    // ---- 폰 카메라 실시간 보기 ----

    /** 폰 카메라가 잡은 한 장을 라이브 세션에 보낸다(켜져 있을 때만). */
    public void sendCameraFrame(byte[] jpeg) {
        if (!running || !Prefs.phoneCamera(this)) {
            return;
        }
        GeminiLiveClient active = client;
        if (active != null) {
            active.sendVideoFrame(jpeg);
        }
    }

    /**
     * 폰 카메라 실시간 보기를 켜고 끈다. 켜는 것은 화면(MainActivity)이 실제 카메라를 다룬다.
     * 앱이 뒤에 있거나 화면이 꺼져 있으면 안드로이드 제한으로 카메라를 열 수 없으므로
     * 알림으로 메인 화면을 띄워 준다.
     */
    public void setPhoneCamera(boolean on) {
        Prefs.setPhoneCamera(this, on);
        dispatchPhoneCameraChanged(on);
        if (!on) {
            return;
        }
        if (!AppState.isVisible() || !AppState.SCREEN_MAIN.equals(AppState.screen())) {
            // 카메라 미리보기는 메인 화면에만 있으니, 그 화면을 띄워 준다.
            launchOrNotify(new Intent(this, MainActivity.class),
                    getString(R.string.camera_open_app));
            if (!AppState.isVisible()) {
                return;
            }
        }
        GeminiLiveClient active = client;
        if (active != null && running && !interpreterMode) {
            // 모델이 지금부터 사진이 들어오는 것을 알게 한다(통역 모드에서는 말을 더하지 않는다).
            active.sendText("시스템 알림: 폰 카메라 실시간 보기가 켜졌습니다. 지금부터 1.8초마다 폰 후면 카메라 사진이 들어옵니다. "
                    + "사진에 보이는 것을 근거로 답하세요.");
        }
    }

    private void dispatchPhoneCameraChanged(final boolean on) {
        main.post(new Runnable() {
            @Override
            public void run() {
                for (Listener value : listeners) {
                    try {
                        value.onPhoneCameraChanged(on);
                    } catch (Exception ignored) {
                    }
                }
            }
        });
    }

    private void dispatchModeChanged(final int preset) {
        main.post(new Runnable() {
            @Override
            public void run() {
                for (Listener value : listeners) {
                    try {
                        value.onModeChanged(preset);
                    } catch (Exception ignored) {
                    }
                }
            }
        });
    }

    // ---- 대면 통역 ----

    public boolean isInterpreterMode() {
        return interpreterMode;
    }

    public boolean isForceSpeaker() {
        return forceSpeaker;
    }

    public String lastTranslation() {
        return lastTranslation;
    }

    public boolean lastTranslationIsKorean() {
        return lastTranslationKorean;
    }

    /**
     * 통역에서 "폰 스피커로 강제"를 켜고 끈다.
     * 켜면 통화 출력 기기를 폰 스피커로 바꿔 모든 번역이 폰 스피커로 나간다.
     * 폰 스피커(미디어 경로) 소리가 작게 들리는 기기에서 쓰는 수동 스위치.
     */
    public void setForceSpeaker(boolean on) {
        forceSpeaker = on;
        Prefs.setInterpForceSpeaker(this, on);
        AudioRouter activeRouter = router;
        if (activeRouter != null) {
            activeRouter.setForceSpeaker(on);
        }
        applyOutputRoute();
    }

    /** 마지막 번역문을 폰 스피커로 다시 크게 읽어 준다. */
    public void replayLast() {
        String text = lastTranslation;
        if (text.isEmpty()) {
            return;
        }
        if (speakerTts == null) {
            speakerTts = new SpeakerTts(this);
        }
        speakerTts.speak(text, lastTranslationKorean);
    }

    private void resetInterpreterState() {
        turnOpen = false;
        modelSpeaking = false;
        outputRouteLocked = false;
        routeForCounterpart = false;
        heardText.setLength(0);
        translatedText.setLength(0);
        lastTranslation = "";
        lastTranslationKorean = false;
    }

    /** 입력 자막 언어로 이번 차례의 출력 방향을 미리 잡는다. */
    private void handleInterpreterInput(String text) {
        if (!turnOpen) {
            turnOpen = true;
            modelSpeaking = false;
            outputRouteLocked = false;
            heardText.setLength(0);
            translatedText.setLength(0);
        }
        heardText.append(text);
        Boolean korean = LangDetect.isKoreanOrNull(heardText.toString());
        if (korean != null && !modelSpeaking) {
            // 내가 한국어로 말했으면 번역은 외국어 → 상대에게(폰 스피커)
            setRouteForCounterpart(korean);
        }
        dispatchInterpreter(false);
    }

    /** 출력 자막 언어로 실제 번역문의 방향을 확인하고, 다르면 바로 바꾼다. */
    private void handleInterpreterOutput(String text) {
        translatedText.append(text);
        if (!outputRouteLocked) {
            Boolean korean = LangDetect.confidentKoreanOrNull(translatedText.toString());
            if (korean != null) {
                outputRouteLocked = true;
                setRouteForCounterpart(!korean);
            }
        }
        lastTranslation = translatedText.toString().trim();
        lastTranslationKorean = LangDetect.isKorean(lastTranslation);
        dispatchInterpreter(false);
    }

    private void setRouteForCounterpart(boolean forCounterpart) {
        if (routeForCounterpart == forCounterpart) {
            return;
        }
        routeForCounterpart = forCounterpart;
        applyOutputRoute();
    }

    private void applyOutputRoute() {
        AudioEngine engine = audio;
        if (engine == null) {
            return;
        }
        if (forceSpeaker) {
            // 통화 기기 자체가 폰 스피커로 바뀐 상태라 통화 경로로 보낸다.
            engine.setOutputRoute(AudioEngine.OUTPUT_COMM);
        } else {
            engine.setOutputRoute(routeForCounterpart
                    ? AudioEngine.OUTPUT_MEDIA : AudioEngine.OUTPUT_COMM);
        }
        boolean speakerOut = forceSpeaker || routeForCounterpart;
        engine.setUplinkMuted(speakerOut && modelSpeaking);
        dispatchInterpreterRoute(speakerOut, routeDescription());
    }

    private String routeDescription() {
        if (forceSpeaker) {
            return getString(R.string.interp_route_forced);
        }
        return getString(routeForCounterpart
                ? R.string.interp_route_phone : R.string.interp_route_glasses);
    }

    // ---- Gemini 콜백에서 쓰는 알림 ----

    private void dispatchSession(final String text, final boolean isRunning) {
        main.post(new Runnable() {
            @Override
            public void run() {
                for (Listener value : listeners) {
                    try {
                        value.onSession(text, isRunning);
                    } catch (Exception ignored) {
                    }
                }
            }
        });
    }

    private void dispatchRoute(final String description) {
        main.post(new Runnable() {
            @Override
            public void run() {
                for (Listener value : listeners) {
                    try {
                        value.onRoute(description);
                    } catch (Exception ignored) {
                    }
                }
            }
        });
    }

    private void dispatchInputText(final String text) {
        main.post(new Runnable() {
            @Override
            public void run() {
                for (Listener value : listeners) {
                    try {
                        value.onInputText(text);
                    } catch (Exception ignored) {
                    }
                }
            }
        });
    }

    private void dispatchOutputText(final String text) {
        main.post(new Runnable() {
            @Override
            public void run() {
                for (Listener value : listeners) {
                    try {
                        value.onOutputText(text);
                    } catch (Exception ignored) {
                    }
                }
            }
        });
    }

    private void dispatchInterpreter(final boolean complete) {
        final String heard = heardText.toString();
        final String translated = translatedText.toString();
        final boolean korean = LangDetect.isKorean(translated);
        main.post(new Runnable() {
            @Override
            public void run() {
                for (Listener value : listeners) {
                    try {
                        value.onInterpreterUpdate(heard, translated, korean, complete);
                    } catch (Exception ignored) {
                    }
                }
            }
        });
    }

    private void dispatchInterpreterRoute(final boolean forCounterpart, final String description) {
        main.post(new Runnable() {
            @Override
            public void run() {
                for (Listener value : listeners) {
                    try {
                        value.onInterpreterRoute(forCounterpart, description);
                    } catch (Exception ignored) {
                    }
                }
            }
        });
    }

    private void dispatchPhotoStage(final int step, final String text, final int percent) {
        main.post(new Runnable() {
            @Override
            public void run() {
                for (Listener value : listeners) {
                    try {
                        value.onPhotoStage(step, text, percent);
                    } catch (Exception ignored) {
                    }
                }
            }
        });
    }

    private void dispatchPhotoAnswer(final String text) {
        main.post(new Runnable() {
            @Override
            public void run() {
                for (Listener value : listeners) {
                    try {
                        value.onPhotoAnswer(text);
                    } catch (Exception ignored) {
                    }
                }
            }
        });
    }

    /**
     * Gemini가 돌려준 함수 호출(음성 명령)을 실행하고 결과를 돌려준다.
     * 화면이 커져 있으면 해당 앱을 바로 열고, 화면이 꺼져 있으면 알림으로 대신 띄운다.
     * 모드 바꾸기·대화 끝내기는 도구 응답을 먼저 보낸 뒤에 처리해, 응답이 끊긴 연결로 가지 않게 한다.
     */
    private void handleToolCall(final String id, final String name, final String argsJson) {
        main.post(new Runnable() {
            @Override
            public void run() {
                String result = "ok";
                Runnable afterResponse = null;
                try {
                    JSONObject args = new JSONObject(argsJson == null ? "{}" : argsJson);
                    if ("open_navigation".equals(name)) {
                        String destination = args.optString("destination", "").trim();
                        if (destination.isEmpty()) {
                            result = "no_destination";
                        } else {
                            openNavigation(destination);
                        }
                    } else if ("play_music".equals(name)) {
                        String query = args.optString("query", "").trim();
                        if (query.isEmpty()) {
                            result = "no_query";
                        } else {
                            playMusic(query);
                        }
                    } else if ("look_and_answer".equals(name)) {
                        String question = args.optString("question", "").trim();
                        result = askPhoto(question) ? "ok" : "busy";
                    } else if ("switch_mode".equals(name)) {
                        final int preset = presetForMode(args.optString("mode", ""));
                        if (preset < 0) {
                            result = "unknown_mode";
                        } else {
                            afterResponse = new Runnable() {
                                @Override
                                public void run() {
                                    applyPreset(preset, true);
                                }
                            };
                        }
                    } else if ("end_session".equals(name)) {
                        afterResponse = new Runnable() {
                            @Override
                            public void run() {
                                finishByVoice();
                            }
                        };
                    } else if ("open_screen".equals(name)) {
                        String screen = args.optString("screen", "").trim();
                        final int preset = presetForMode(screen);
                        if (preset == 1) {
                            // 통역 화면은 모드 전환과 같다(세션 프롬프트도 함께 바뀌여야 한다).
                            afterResponse = new Runnable() {
                                @Override
                                public void run() {
                                    applyPreset(1, true);
                                }
                            };
                        } else {
                            result = openScreen(screen) ? "ok" : "unknown_screen";
                        }
                    } else if ("toggle_phone_camera".equals(name)) {
                        final boolean on = !args.has("on") || args.optBoolean("on", true);
                        setPhoneCamera(on);
                        if (on && !running) {
                            result = "session_not_running";
                        }
                    } else if ("launch_app".equals(name)) {
                        String appName = args.optString("app_name", "").trim();
                        if (appName.isEmpty()) {
                            result = "no_app";
                        } else {
                            result = launchApp(appName) ? "ok" : "not_found";
                        }
                    } else if ("search_in_app".equals(name)) {
                        String service = args.optString("service", "").trim();
                        String query = args.optString("query", "").trim();
                        if (query.isEmpty()) {
                            result = "no_query";
                        } else {
                            result = searchInApp(service, query) ? "ok" : "not_found";
                        }
                    } else {
                        result = "unsupported";
                    }
                } catch (Exception e) {
                    Log.w(TAG, "tool call failed", e);
                    result = "error";
                }
                GeminiLiveClient active = client;
                if (active != null) {
                    active.sendToolResponse(id, name, result);
                }
                if (afterResponse != null) {
                    // 모델이 도구 응답을 읽고 짧게 인사할 틈을 준 뒤 세션을 바꾼다.
                    main.postDelayed(afterResponse, 300L);
                }
            }
        });
    }

    /**
     * "지금 보는 거 찍어서 알려줘" 같은 요청으로 안경 사진을 찍어 Gemini 에게 묻는다.
     * 대화(Live)가 켜져 있으면 사진을 그 세션에 넣어 음성으로 답하게 하고,
     * 아니면 REST 로 답을 받아 TTS 로 읽어 준다.
     */
    public boolean askPhoto(String question) {
        if (GlassesCamera.isBusy()) {
            status("사진을 찍고 있습니다…", running);
            return false;
        }
        lastPhotoQuestion = (question == null || question.trim().isEmpty())
                ? PhotoAsk.DEFAULT_QUESTION : question.trim();
        status("안경 사진 준비 중…", running);
        return PhotoAsk.ask(this, question, liveSink, photoUi);
    }

    private volatile String lastPhotoQuestion = PhotoAsk.DEFAULT_QUESTION;

    private final PhotoAsk.LiveSink liveSink = new PhotoAsk.LiveSink() {
        @Override
        public boolean isReady() {
            GeminiLiveClient active = client;
            return active != null && active.isReady();
        }

        @Override
        public boolean sendImage(byte[] jpeg, String question) {
            GeminiLiveClient active = client;
            return active != null && active.sendImage(jpeg, question);
        }
    };

    private final PhotoAsk.Ui photoUi = new PhotoAsk.Ui() {
        @Override
        public void onStage(int step, String text, int percent) {
            status(text, running);
            updateNotificationText(text);
            dispatchPhotoStage(step, text, percent);
        }

        @Override
        public void onAnswer(String text) {
            sessionText.append("나: ").append(lastPhotoQuestion).append('\n');
            sessionText.append("AI: ").append(text).append('\n');
            dispatchPhotoAnswer(text);
            updateNotificationText("사진 답변 도착");
        }

        @Override
        public void onError(String message) {
            notifyError(message);
        }
    };

    private void updateNotificationText(final String text) {
        try {
            Intent openIntent = new Intent(this, MainActivity.class);
            PendingIntent openPending = PendingIntent.getActivity(this, 0, openIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Intent stopIntent = new Intent(this, LiveSessionService.class);
            stopIntent.setAction(ACTION_STOP);
            PendingIntent stopPending = PendingIntent.getService(this, 1, stopIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification notification = new NotificationCompat.Builder(this, CHANNEL_ID)
                    .setContentTitle(getString(R.string.notif_title))
                    .setContentText(text)
                    .setSmallIcon(R.drawable.ic_stat_live)
                    .setOngoing(true)
                    .setContentIntent(openPending)
                    .addAction(0, getString(R.string.notif_stop), stopPending)
                    .setPriority(NotificationCompat.PRIORITY_LOW)
                    .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                    .build();
            NotificationManager manager =
                    (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (manager != null && running) {
                manager.notify(NOTIFICATION_ID, notification);
            }
        } catch (Exception e) {
            Log.w(TAG, "updateNotificationText failed", e);
        }
    }

    private void openNavigation(String destination) {
        Intent intent = new Intent(Intent.ACTION_VIEW,
                Uri.parse("geo:0,0?q=" + Uri.encode(destination)));
        launchOrNotify(intent, "길 안내: " + destination);
    }

    private void playMusic(String query) {
        Intent intent = new Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH);
        intent.putExtra(SearchManager.QUERY, query);
        launchOrNotify(intent, "음악 재생: " + query);
    }

    /** 말로 앱 열기(0.6.0). 찾아서 열었으면 true. */
    private boolean launchApp(String appName) {
        Intent intent = AppLauncher.resolveApp(this, appName);
        if (intent == null) {
            // 못 찾은 이름은 검색 결과로 대신 보여 준다(아이가 있어도 "아무 일도 안 일어남"은 막는다).
            launchOrNotify(AppLauncher.webSearch(appName + " 앱"), "앱 찾기: " + appName);
            return false;
        }
        launchOrNotify(intent, appName + " 열기");
        return true;
    }

    /** "유튜브에서 고양이 찾아줘" — 앱(없으면 웹)의 검색 결과를 연다. */
    private boolean searchInApp(String service, String query) {
        Intent intent = AppLauncher.resolveSearch(this, service, query);
        if (intent == null) {
            intent = AppLauncher.webSearch(query);
            if (intent == null) {
                return false;
            }
        }
        launchOrNotify(intent, service + " 검색: " + query);
        return true;
    }

    private void launchOrNotify(Intent intent, String title) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (AppState.isVisible()) {
            try {
                startActivity(intent);
                return;
            } catch (Exception e) {
                Log.w(TAG, "startActivity failed", e);
            }
        }
        try {
            int requestCode = (int) (System.currentTimeMillis() % 100000);
            PendingIntent pending = PendingIntent.getActivity(this, requestCode, intent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification notification = new NotificationCompat.Builder(this, ACTION_CHANNEL_ID)
                    .setContentTitle(title)
                    .setContentText("눌러서 열기")
                    .setSmallIcon(R.drawable.ic_stat_live)
                    .setAutoCancel(true)
                    .setContentIntent(pending)
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .build();
            NotificationManager manager =
                    (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (manager != null) {
                manager.notify(requestCode, notification);
            }
        } catch (Exception e) {
            Log.w(TAG, "notify failed", e);
        }
    }

    private void stopSession() {
        running = false;
        GeminiLiveClient activeClient = client;
        client = null;
        if (activeClient != null) {
            activeClient.close();
        }
        AudioEngine activeAudio = audio;
        audio = null;
        if (activeAudio != null) {
            activeAudio.stop();
        }
        AudioRouter activeRouter = router;
        router = null;
        if (activeRouter != null) {
            activeRouter.stop();
        }
        if (speakerTts != null) {
            speakerTts.stop();
        }
        main.removeCallbacks(releaseUplink);
        main.removeCallbacks(forceEnd);
        pendingEnd = false;
        pendingModeNotice = null;
        if (Prefs.phoneCamera(this)) {
            // 대화가 끝나면 폰 카메라는 자동으로 끈다(배터리·API 한도).
            Prefs.setPhoneCamera(this, false);
            dispatchPhoneCameraChanged(false);
        }
        interpreterMode = false;
        resetInterpreterState();
        status("대기 중", false);
        saveNote();
        // 0.6.0 — 호출 대기가 켜져 있으면 서비스를 살려 두고 조용히 새 호출어를 다시 듣는다.
        if (!skipWakeRearm && Prefs.wakeWord(this)) {
            skipWakeRearm = false;
            startWakeListening();
            return;
        }
        skipWakeRearm = false;
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    /** 대화가 끝나면 노트로 남긴다. (기록 화면에서 다시 볼 수 있다) */
    private void saveNote() {
        String text = sessionText.toString();
        sessionText.setLength(0);
        if (text.trim().isEmpty()) {
            return;
        }
        NoteStore.save(this, presetName(), text);
    }

    private void status(String text, boolean isRunning) {
        lastStatus = text;
        dispatchSession(text, isRunning);
    }

    private void notifyError(final String message) {
        Log.e(TAG, message);
        main.post(new Runnable() {
            @Override
            public void run() {
                for (Listener value : listeners) {
                    try {
                        value.onError(message);
                    } catch (Exception ignored) {
                    }
                }
            }
        });
    }

    private final GeminiLiveClient.Listener liveListener = new GeminiLiveClient.Listener() {
        @Override
        public void onLiveState(String text) {
            status(text, running);
        }

        @Override
        public void onReady() {
            status("대화 중", true);
            final String notice = pendingModeNotice;
            if (notice != null) {
                pendingModeNotice = null;
                main.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        GeminiLiveClient active = client;
                        if (active != null) {
                            active.sendText(notice);
                        }
                    }
                }, 400L);
            }
        }

        @Override
        public void onModelAudio(byte[] pcm24k) {
            AudioEngine active = audio;
            if (active == null) {
                return;
            }
            if (interpreterMode && !modelSpeaking) {
                // 번역이 나오기 시작하면 그동안은 마이크를 올리지 않는다.
                // 폰 스피커로 나가는 소리를 마이크가 다시 먹는 것을 막는다.
                modelSpeaking = true;
                applyOutputRoute();
            }
            active.play(pcm24k);
        }

        @Override
        public void onInputTranscript(String text) {
            sessionText.append("나: ").append(text).append('\n');
            dispatchInputText(text);
            if (interpreterMode) {
                handleInterpreterInput(text);
            }
        }

        @Override
        public void onOutputTranscript(String text) {
            sessionText.append("AI: ").append(text).append('\n');
            dispatchOutputText(text);
            if (interpreterMode) {
                handleInterpreterOutput(text);
            }
        }

        @Override
        public void onInterrupted() {
            AudioEngine active = audio;
            if (active != null) {
                active.interruptPlayback();
            }
            if (interpreterMode) {
                // 말이 끊긴 경우에도 다음 말은 새 차례로 잡는다.
                turnOpen = false;
                modelSpeaking = false;
                main.removeCallbacks(releaseUplink);
                main.postDelayed(releaseUplink, 400L);
                dispatchInterpreter(false);
            }
        }

        @Override
        public void onTurnComplete() {
            if (pendingEnd) {
                // "이제 그만" — 마지막 인사가 끝났으니 대화를 닫는다.
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        main.removeCallbacks(forceEnd);
                        pendingEnd = false;
                        stopSession();
                    }
                });
                return;
            }
            if (!interpreterMode) {
                return;
            }
            turnOpen = false;
            modelSpeaking = false;
            main.removeCallbacks(releaseUplink);
            main.postDelayed(releaseUplink, 700L);
            dispatchInterpreter(true);
            String text = translatedText.toString().trim();
            if (!text.isEmpty()) {
                updateNotificationText(text);
            }
        }

        @Override
        public void onToolCall(String id, String name, String argsJson) {
            handleToolCall(id, name, argsJson);
        }

        @Override
        public void onError(String message) {
            notifyError(message);
        }
    };

    @Override
    public void onDestroy() {
        running = false;
        main.removeCallbacks(forceEnd);
        stopWakeListening();
        if (wakeTone != null) {
            try {
                wakeTone.release();
            } catch (Exception ignored) {
            }
            wakeTone = null;
        }
        if (instance == this) {
            instance = null;
        }
        GeminiLiveClient activeClient = client;
        client = null;
        if (activeClient != null) {
            activeClient.close();
        }
        AudioEngine activeAudio = audio;
        audio = null;
        if (activeAudio != null) {
            activeAudio.stop();
        }
        AudioRouter activeRouter = router;
        router = null;
        if (activeRouter != null) {
            activeRouter.stop();
        }
        if (speakerTts != null) {
            speakerTts.shutdown();
            speakerTts = null;
        }
        super.onDestroy();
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
                getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW);
        channel.setDescription(getString(R.string.notif_text));
        manager.createNotificationChannel(channel);

        NotificationChannel actions = new NotificationChannel(ACTION_CHANNEL_ID,
                getString(R.string.notif_action_channel), NotificationManager.IMPORTANCE_HIGH);
        actions.setDescription(getString(R.string.settings_voice_commands_note));
        manager.createNotificationChannel(actions);
    }
}
