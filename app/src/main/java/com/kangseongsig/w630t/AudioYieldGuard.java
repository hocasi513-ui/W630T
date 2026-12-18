package com.kangseongsig.w630t;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.AudioRecordingConfiguration;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.util.List;

/**
 * 0.7.1 — 다른 앱의 마이크·통화에 양보하는 감시자.
 *
 * <p>0.7.0 은 호출어 대기(WakeWordEngine)가 백그라운드에서 마이크(AudioRecord)를 계속 잡고
 * 있어서, 피클 앱의 통화·음성인식, 전화, 카톡 통화가 마이크를 얻지 못해 먹통이 됐다.
 * (앱을 지우면 그제야 마이크가 놓여서 다른 앱이 바로 살아났다.)
 *
 * <p>이 클래스는 두 가지 신호를 본다.
 * <ul>
 *   <li>{@link AudioManager#registerAudioRecordingCallback} — 다른 패키지(≠ 우리 앱)가
 *       마이크를 녹음하기 시작했는지. (API 24+, minSdk 26 이라 항상 쓸 수 있지만 분기를 둔다)</li>
 *   <li>{@link AudioManager#getMode} — 전화(MODE_IN_CALL)·벨(MODE_RINGTONE)·통화
 *       (MODE_IN_COMMUNICATION) 상태인지. 우리 대화가 아닐 때 이 모드가 보이면 다른 앱의 통화다.</li>
 * </ul>
 *
 * <p>다른 앱이 마이크를 쓰는 동안에는 {/*@link Listener#onYield} 로 알려 마이크를 놓게 하고,
 * 조용해진 뒤 {@link #SETTLE_MS} 만큼 안정되면 {@link Listener#onFree} 로 다시 듣게 한다.
 *
 * <p>대화 중에는 {@link AudioManager#OnAudioFocusChangeListener} 도 함께 쓴다. 다른 앱이
 * 오디오 초점을 가져가면(전화·VoIP 등) 마이크 업링크를 잠시 멈추고, 초점이 돌아오면 되살린다.
 *
 * <p>판단 로직은 {@link Policy} 에 따로 두어 기기·안드로이드 없이 단위 테스트한다.
 */
public class AudioYieldGuard {

    private static final String TAG = "AudioYield";

    /** 상태 변화 없음. */
    public static final int NONE = 0;
    /** 지금 마이크를 비켜 줘야 한다. */
    public static final int YIELD = 1;
    /** 조용해졌으니 다시 써도 된다. */
    public static final int RESUME = 2;

    /** 다른 앱의 녹음/통화가 끝난 뒤 이만큼 조용하면 다시 듣는다. */
    public static final long SETTLE_MS = 2000L;
    /** 상태를 얼마나 자주 확인하는지. */
    public static final long POLL_MS = 700L;

    /** 양보 이유(사용자에게 보여 줄 문구로 바꿔 쓴다). */
    public static final int REASON_UNKNOWN = 0;
    public static final int REASON_CALL = 1;
    public static final int REASON_RECORDING = 2;

    public interface Listener {
        /** 다른 앱이 마이크를 쓰기 시작했다(또는 통화가 시작됐다). */
        void onYield(int reason);

        /** 조용해져서 다시 마이크를 써도 된다. */
        void onFree();

        /** 다른 앱이 오디오 초점을 가져갔다(전화·VoIP 등). */
        void onFocusLost(int reason);

        /** 오디오 초점이 돌아왔다. */
        void onFocusGained();
    }

    /**
     * 양보/재개 판단. 다른 앱이 마이크를 쓰기 시작하면 바로 {@link #YIELD},
     * 끝난 뒤 {@code settleMs} 동안 조용해야 {@link #RESUME} 을 한 번씩 돌려준다.
     */
    public static final class Policy {

        private final long settleMs;
        private boolean yielded;
        private boolean busy;
        private long quietSince = -1L;

        public Policy(long settleMs) {
            this.settleMs = Math.max(0L, settleMs);
        }

        public int update(boolean busyNow, long nowMs) {
            if (busyNow) {
                quietSince = -1L;
                busy = true;
                if (yielded) {
                    return NONE;
                }
                yielded = true;
                return YIELD;
            }
            busy = false;
            if (!yielded) {
                return NONE;
            }
            if (quietSince < 0L) {
                quietSince = nowMs;
                return NONE;
            }
            if (nowMs - quietSince < settleMs) {
                return NONE;
            }
            yielded = false;
            quietSince = -1L;
            return RESUME;
        }

        public boolean isYielded() {
            return yielded;
        }

        public boolean isBusy() {
            return busy;
        }

        public void reset() {
            yielded = false;
            busy = false;
            quietSince = -1L;
        }
    }

    // ---- 기기 없이 검증하는 판단 규칙 ----

    /** 통화 상태(전화·VoIP·벨). */
    public static boolean isCallMode(int mode) {
        return mode == AudioManager.MODE_IN_CALL
                || mode == AudioManager.MODE_IN_COMMUNICATION
                || mode == AudioManager.MODE_RINGTONE;
    }

    /** 실제 전화(걸기/받기/벨) 상태. 우리 앱이 통화 모드를 잡고 있어도 구별된다. */
    public static boolean isTelephonyMode(int mode) {
        return mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_RINGTONE;
    }

    /**
     * 녹음 중인 "다른 앱"이 있는지. {@code activePackages} 는 지금 녹음 중인 앱의 패키지명 목록이고,
     * 우리 패키지({@code myPackage})는 뺀다. 패키지를 알 수 없는(null) 녹음은 양보 사유로 보지 않는다
     * (시스템 소리 녹음까지 양보하면 호출 대기가 계속 꺼지기 때문).
     */
    public static boolean hasOtherRecorder(List<String> activePackages, String myPackage) {
        if (activePackages == null || activePackages.isEmpty()) {
            return false;
        }
        for (String pkg : activePackages) {
            if (pkg == null || pkg.isEmpty()) {
                continue;
            }
            if (myPackage != null && myPackage.equals(pkg)) {
                continue;
            }
            return true;
        }
        return false;
    }

    // ---- 실제 감시자 ----

    private final Context context;
    private final AudioManager audioManager;
    private final String myPackage;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Policy policy = new Policy(SETTLE_MS);

    private Listener listener;
    private volatile boolean started;
    private volatile boolean sessionActive;
    private volatile boolean otherRecording;
    private AudioFocusRequest focusRequest;

    public AudioYieldGuard(Context context) {
        this.context = context.getApplicationContext();
        this.audioManager = (AudioManager) this.context.getSystemService(Context.AUDIO_SERVICE);
        this.myPackage = this.context.getPackageName();
    }

    public void start(Listener value) {
        listener = value;
        if (started) {
            return;
        }
        started = true;
        listenOtherRecordings();
        main.postDelayed(poll, POLL_MS);
    }

    /** API 24+ 녹음 콜백 + (API 29+) 시스템이 우리 녹음을 막았는지 확인. */
    private void listenOtherRecordings() {
        if (audioManager == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            return;
        }
        try {
            audioManager.registerAudioRecordingCallback(recordingCallback, main);
        } catch (Exception e) {
            // 일부 기기·롬에서 콜백을 지원하지 않는다. 그때는 모드 확인만으로 동작한다.
            Log.w(TAG, "registerAudioRecordingCallback failed", e);
        }
    }

    private final AudioManager.AudioRecordingCallback recordingCallback =
            new AudioManager.AudioRecordingCallback() {
                @Override
                public void onRecordingConfigChanged(List<AudioRecordingConfiguration> configs) {
                    otherRecording = detectOtherRecording(configs, myPackage);
                    evaluate();
                }
            };

    /**
     * 녹음 목록에서 "다른 앱" 녹음이 있는지 골라낸다.
     *
     * <p>패키지명은 리플렉션으로 읽는다 — {@code getClientPackageName()/isClientActive()} 는
     * API 24 부터 있는 공개 메서드지만, 이 저장소의 빌드용 android.jar 에는 빠져 있어
     * 직접 호출하면 컴파일되지 않는다. 실제 기기에는 있으므로 리플렉션으로 쓰고,
     * 메서드가 없는 환경에서는 "알 수 없는 녹음"으로 보고 건너뛴다(잘못 양보하지 않게).
     */
    static boolean detectOtherRecording(List<AudioRecordingConfiguration> configs, String myPackage) {
        if (configs == null) {
            return false;
        }
        for (AudioRecordingConfiguration config : configs) {
            if (config == null) {
                continue;
            }
            String pkg = clientPackage(config);
            boolean active = clientActive(config);
            boolean silenced = false;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                try {
                    silenced = config.isClientSilenced();
                } catch (Throwable ignored) {
                }
            }
            if (myPackage != null && myPackage.equals(pkg)) {
                if (silenced) {
                    // 시스템이 우리 녹음을 막았다 = 다른 앱이 마이크를 가져갔다.
                    return true;
                }
                continue;
            }
            if (!active || pkg == null || pkg.isEmpty()) {
                continue;
            }
            return true;
        }
        return false;
    }

    private static final java.lang.reflect.Method CLIENT_PACKAGE = publicMethod("getClientPackageName");
    private static final java.lang.reflect.Method CLIENT_ACTIVE = publicMethod("isClientActive");

    private static java.lang.reflect.Method publicMethod(String name) {
        try {
            return AudioRecordingConfiguration.class.getMethod(name);
        } catch (Throwable e) {
            Log.w(TAG, "reflection miss: " + name, e);
            return null;
        }
    }

    static String clientPackage(AudioRecordingConfiguration config) {
        if (CLIENT_PACKAGE == null || config == null) {
            return null;
        }
        try {
            Object value = CLIENT_PACKAGE.invoke(config);
            return value instanceof String ? (String) value : null;
        } catch (Throwable e) {
            return null;
        }
    }

    static boolean clientActive(AudioRecordingConfiguration config) {
        if (CLIENT_ACTIVE == null || config == null) {
            return true;
        }
        try {
            Object value = CLIENT_ACTIVE.invoke(config);
            return !(value instanceof Boolean) || (Boolean) value;
        } catch (Throwable e) {
            return true;
        }
    }

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            if (!started) {
                return;
            }
            evaluate();
            main.postDelayed(this, POLL_MS);
        }
    };

    /** 지금 마이크를 비켜 줘야 하는지(다른 앱 녹음, 또는 통화 상태). */
    public boolean isBusyNow() {
        return micBusy();
    }

    private boolean micBusy() {
        if (otherRecording) {
            return true;
        }
        int mode = AudioManager.MODE_NORMAL;
        if (audioManager != null) {
            try {
                mode = audioManager.getMode();
            } catch (Exception ignored) {
                return false;
            }
        }
        // 대화 중에는 우리가 직접 MODE_IN_COMMUNICATION 을 잡으므로, 전화(수신/발신/벨)만 본다.
        return sessionActive ? isTelephonyMode(mode) : isCallMode(mode);
    }

    private void evaluate() {
        int decision = policy.update(isBusyNow(), SystemClock.elapsedRealtime());
        Listener current = listener;
        if (current == null) {
            return;
        }
        if (decision == YIELD) {
            current.onYield(currentReason());
        } else if (decision == RESUME) {
            current.onFree();
        }
    }

    /** 지금 양보 이유. 없으면 {@link #REASON_UNKNOWN}. */
    private int currentReason() {
        if (otherRecording) {
            return REASON_RECORDING;
        }
        int mode = AudioManager.MODE_NORMAL;
        if (audioManager != null) {
            try {
                mode = audioManager.getMode();
            } catch (Exception ignored) {
                return REASON_UNKNOWN;
            }
        }
        if (isTelephonyMode(mode)) {
            return REASON_CALL;
        }
        if (!sessionActive && isCallMode(mode)) {
            return REASON_CALL;
        }
        return REASON_UNKNOWN;
    }

    // ---- 대화 중 오디오 초점 ----

    /** 대화를 시작하면 오디오 초점을 잡고, 끝나면 놓는다(다른 앱 통화·VoIP 신호를 받기 위해). */
    public void setSessionActive(boolean active) {
        sessionActive = active;
        policy.reset();
        if (active) {
            requestSessionFocus();
        } else {
            abandonSessionFocus();
        }
    }

    public boolean isSessionActive() {
        return sessionActive;
    }

    private final AudioManager.OnAudioFocusChangeListener focusListener =
            new AudioManager.OnAudioFocusChangeListener() {
                @Override
                public void onAudioFocusChange(int change) {
                    Listener current = listener;
                    if (current == null) {
                        return;
                    }
                    switch (change) {
                        case AudioManager.AUDIOFOCUS_LOSS:
                        case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT:
                        case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK:
                            current.onFocusLost(currentReason());
                            break;
                        case AudioManager.AUDIOFOCUS_GAIN:
                            current.onFocusGained();
                            break;
                        default:
                            break;
                    }
                }
            };

    private void requestSessionFocus() {
        if (audioManager == null) {
            return;
        }
        try {
            AudioAttributes attributes = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build();
            focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                    .setAudioAttributes(attributes)
                    .setWillPauseWhenDucked(false)
                    .setOnAudioFocusChangeListener(focusListener, main)
                    .build();
            audioManager.requestAudioFocus(focusRequest);
        } catch (Exception e) {
            Log.w(TAG, "requestAudioFocus failed", e);
        }
    }

    /** 오디오 초점을 놓는다(대화가 끝났거나 완전 종료할 때). */
    public void abandonSessionFocus() {
        if (audioManager == null || focusRequest == null) {
            return;
        }
        try {
            audioManager.abandonAudioFocusRequest(focusRequest);
        } catch (Exception e) {
            Log.w(TAG, "abandonAudioFocus failed", e);
        }
        focusRequest = null;
    }

    public void stop() {
        started = false;
        main.removeCallbacks(poll);
        if (audioManager != null) {
            try {
                audioManager.unregisterAudioRecordingCallback(recordingCallback);
            } catch (Exception ignored) {
            }
        }
        abandonSessionFocus();
        listener = null;
        sessionActive = false;
        otherRecording = false;
        policy.reset();
    }
}
