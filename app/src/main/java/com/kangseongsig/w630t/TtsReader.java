package com.kangseongsig.w630t;

import android.content.Context;
import android.media.AudioAttributes;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.util.Log;

import java.util.Locale;
import java.util.UUID;

/**
 * 알림·사진 답변을 소리로 읽어 준다.
 *
 * <p>0.8.5 — Live 대화가 꺼진(대기 중) 상태에서 [📸 찍어서 물어보기] 답장을 읽을 때도
 * 안경 스피커로 들리게 한다. 예전에는 Live 대화 중에만 AudioRouter 가 안경 통화(HFP/SCO)
 * 경로를 잡아 두었기 때문에, 대기 중에 TTS 로 읽는 답장은 안경이 아니라 폰 스피커로 나왔다.
 *
 * <ul>
 *   <li>저장된 AI 안경이 연결돼 있고 “안경으로 대화하기”({@link Prefs#routeGlasses})가 켜져 있으면
 *       발화 전에 임시 {@link AudioRouter} 로 안경 경로(HFP/SCO/{@code setCommunicationDevice})를
 *       열고, SCO 가 열릴 때까지 잠깐({@link #GLASSES_WARMUP_MS}) 기다렸다가
 *       {@code USAGE_VOICE_COMMUNICATION} 으로 읽는다.</li>
 *   <li>발화가 끝나면({@code onDone}/{@code onError}/{@code onStop}/안전 타임아웃/{@link #stop()}/
 *       {@link #shutdown()}) 임시 라우터를 즉시 {@link AudioRouter#stop()} 해 오디오 모드·기기를
 *       원래대로 돌린다.</li>
 *   <li>안경이 연결돼 있지 않으면(이어폰 또는 폰 스피커) {@code USAGE_MEDIA} 로 읽어 블루투스
 *       이어폰이 있으면 이어폰으로, 없으면 폰 아래쪽 스피커로 나간다.</li>
 *   <li>Live 대화가 진행 중({@link LiveSessionService#isRouteActive()})이면 LiveSessionService 가
 *       잡고 있는 오디오 경로를 건드리지 않고 기존처럼 {@code USAGE_VOICE_COMMUNICATION} 으로 읽는다.</li>
 * </ul>
 */
public class TtsReader implements TextToSpeech.OnInitListener {

    private static final String TAG = "TtsReader";

    /** 안경 통화(SCO) 경로가 자리 잡아 소리가 안경으로 가기 시작할 때까지 기다리는 시간. */
    static final long GLASSES_WARMUP_MS = 450L;

    /** 발화 종료 콜백이 오지 않는 TTS 엔진을 위한 안전 타임아웃(기본 + 글자당, 최대). */
    static final long SAFETY_BASE_MS = 20_000L;
    static final long SAFETY_PER_CHAR_MS = 180L;
    static final long SAFETY_MAX_MS = 180_000L;

    private final Context context;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private TextToSpeech tts;
    private volatile boolean ready = false;

    // 아래 상태는 모두 메인 스레드에서만 읽고 쓴다.
    private AudioRouter tempRouter;
    private String currentUtteranceId;
    private boolean usingGlassesRoute = false;
    private int lastSpeechUsage = AudioAttributes.USAGE_MEDIA;
    private Runnable warmupRunnable;
    private Runnable safetyRunnable;

    private final UtteranceProgressListener progressListener = new UtteranceProgressListener() {
        @Override
        public void onStart(String utteranceId) {
        }

        @Override
        public void onDone(String utteranceId) {
            onUtteranceFinished(utteranceId);
        }

        @Override
        public void onError(String utteranceId) {
            onUtteranceFinished(utteranceId);
        }

        @Override
        public void onError(String utteranceId, int errorCode) {
            onUtteranceFinished(utteranceId);
        }

        @Override
        public void onStop(String utteranceId, boolean interrupted) {
            onUtteranceFinished(utteranceId);
        }
    };

    public TtsReader(Context context) {
        this.context = context.getApplicationContext();
        tts = new TextToSpeech(this.context, this);
    }

    @Override
    public void onInit(int status) {
        if (status != TextToSpeech.SUCCESS || tts == null) {
            Log.w(TAG, "TTS init failed: " + status);
            return;
        }
        try {
            int korean = tts.setLanguage(Locale.KOREAN);
            if (korean == TextToSpeech.LANG_MISSING_DATA
                    || korean == TextToSpeech.LANG_NOT_SUPPORTED) {
                tts.setLanguage(Locale.getDefault());
            }
            tts.setOnUtteranceProgressListener(progressListener);
            ready = true;
        } catch (Exception e) {
            Log.w(TAG, "TTS setup failed", e);
        }
    }

    /**
     * [text] 를 읽어 준다. Live 대화가 꺼져 있으면 안경 연결에 따라 임시로 안경 경로를 잡거나
     * {@code USAGE_MEDIA} 로 읽는다(클래스 주석 참고).
     */
    public void speak(final String text) {
        if (text == null || text.trim().isEmpty()) {
            return;
        }
        runOnMain(new Runnable() {
            @Override
            public void run() {
                startSpeech(text);
            }
        });
    }

    private void startSpeech(String text) {
        if (!ready || tts == null) {
            Log.w(TAG, "TTS is not ready yet; answer only on screen");
            return;
        }
        cancelCurrent();
        final String utteranceId = UUID.randomUUID().toString();
        currentUtteranceId = utteranceId;

        if (LiveSessionService.isRouteActive()) {
            // Live 대화 중: LiveSessionService 의 AudioRouter 가 잡아 둔 경로를 그대로 쓴다.
            speakNow(text, utteranceId, AudioAttributes.USAGE_VOICE_COMMUNICATION);
            return;
        }
        boolean routeGlassesPref = Prefs.routeGlasses(context);
        boolean glassesConnected = routeGlassesPref
                && AudioRouter.hasConnectedGlasses(context, Prefs.glassesAddress(context));
        if (shouldRouteToGlasses(routeGlassesPref, false, glassesConnected)) {
            startGlassesRouteSpeech(text, utteranceId);
            return;
        }
        // 안경이 없거나 “안경으로 대화하기”가 꺼져 있다 → 블루투스 이어폰 또는 폰 아래쪽 스피커.
        speakNow(text, utteranceId, AudioAttributes.USAGE_MEDIA);
    }

    /**
     * 0.8.5 — 이번 발화에 임시 안경 라우팅을 잡아야 하는지(순수 정책 함수).
     * <ul>
     *   <li>“안경으로 대화하기”가 켜져 있고</li>
     *   <li>Live 대화의 AudioRouter 가 경로를 잡고 있지 않고(대화 중이 아님)</li>
     *   <li>안경이 실제로 연결돼 있을 때</li>
     * </ul>
     */
    static boolean shouldRouteToGlasses(boolean routeGlassesPref, boolean liveRouteActive,
                                        boolean glassesConnected) {
        return routeGlassesPref && !liveRouteActive && glassesConnected;
    }

    private void startGlassesRouteSpeech(final String text, final String utteranceId) {
        final AudioRouter router = new AudioRouter(context);
        tempRouter = router;
        router.start(true, Prefs.glassesAddress(context), null);
        if (!router.isRoutedToGlasses()) {
            // 막 끊겼거나 SCO 를 잡지 못했다 → 라우터를 원복하고 폰/이어폰(USAGE_MEDIA)으로.
            Log.i(TAG, "glasses route not available; speaking with USAGE_MEDIA");
            releaseTempRouter();
            speakNow(text, utteranceId, AudioAttributes.USAGE_MEDIA);
            return;
        }
        usingGlassesRoute = true;
        Log.i(TAG, "temporary glasses route active; warming up " + GLASSES_WARMUP_MS + "ms");

        warmupRunnable = new Runnable() {
            @Override
            public void run() {
                warmupRunnable = null;
                if (!utteranceId.equals(currentUtteranceId) || tts == null) {
                    return;
                }
                speakNow(text, utteranceId, AudioAttributes.USAGE_VOICE_COMMUNICATION);
            }
        };
        mainHandler.postDelayed(warmupRunnable, GLASSES_WARMUP_MS);

        // TTS 엔진이 onDone/onError 를 끝내 보내지 않아도 라우팅이 남지 않게 안전 타임아웃을 건다.
        final long timeout = safetyTimeoutMs(text.length());
        safetyRunnable = new Runnable() {
            @Override
            public void run() {
                safetyRunnable = null;
                onSafetyTimeout(utteranceId);
            }
        };
        mainHandler.postDelayed(safetyRunnable, GLASSES_WARMUP_MS + timeout);
    }

    /**
     * 안전 타임아웃: 그 발화가 아직 끝나지 않았으면 TTS 를 멈추고 임시 라우터를 원복한다.
     * 발화가 이미 끝났거나 다른 발화로 바뀐 뒤면 아무것도 하지 않는다.
     */
    void onSafetyTimeout(String utteranceId) {
        if (utteranceId == null || !utteranceId.equals(currentUtteranceId)) {
            return;
        }
        Log.w(TAG, "safety timeout; releasing glasses route");
        currentUtteranceId = null;
        clearCallbacks();
        if (tts != null) {
            try {
                tts.stop();
            } catch (Exception ignored) {
            }
        }
        releaseTempRouter();
    }

    /** 글자 수에 맞춘 안전 타임아웃(20초 + 글자당 180ms, 최대 180초). */
    static long safetyTimeoutMs(int textLength) {
        long length = Math.max(0, textLength);
        long value = SAFETY_BASE_MS + length * SAFETY_PER_CHAR_MS;
        return Math.min(SAFETY_MAX_MS, value);
    }

    private void speakNow(String text, String utteranceId, int usage) {
        if (tts == null) {
            return;
        }
        try {
            lastSpeechUsage = usage;
            tts.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(usage)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build());
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId);
        } catch (Exception e) {
            Log.w(TAG, "speak failed", e);
            currentUtteranceId = null;
            clearCallbacks();
            releaseTempRouter();
        }
    }

    private void onUtteranceFinished(final String utteranceId) {
        runOnMain(new Runnable() {
            @Override
            public void run() {
                if (utteranceId == null || !utteranceId.equals(currentUtteranceId)) {
                    return;
                }
                currentUtteranceId = null;
                clearCallbacks();
                releaseTempRouter();
            }
        });
    }

    private void clearCallbacks() {
        if (warmupRunnable != null) {
            mainHandler.removeCallbacks(warmupRunnable);
            warmupRunnable = null;
        }
        if (safetyRunnable != null) {
            mainHandler.removeCallbacks(safetyRunnable);
            safetyRunnable = null;
        }
    }

    private void releaseTempRouter() {
        AudioRouter router = tempRouter;
        tempRouter = null;
        usingGlassesRoute = false;
        if (router == null) {
            return;
        }
        try {
            router.stop();
        } catch (Exception e) {
            Log.w(TAG, "temporary router stop failed", e);
        }
    }

    private void cancelCurrent() {
        currentUtteranceId = null;
        clearCallbacks();
        if (tts != null) {
            try {
                tts.stop();
            } catch (Exception ignored) {
            }
        }
        releaseTempRouter();
    }

    public void stop() {
        runOnMain(new Runnable() {
            @Override
            public void run() {
                cancelCurrent();
            }
        });
    }

    public void shutdown() {
        ready = false;
        runOnMain(new Runnable() {
            @Override
            public void run() {
                cancelCurrent();
                if (tts != null) {
                    try {
                        tts.shutdown();
                    } catch (Exception ignored) {
                    }
                    tts = null;
                }
            }
        });
    }

    private void runOnMain(Runnable action) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action.run();
        } else {
            mainHandler.post(action);
        }
    }

    /** 테스트·진단용: TTS 초기화가 끝났는지. */
    boolean isReady() {
        return ready;
    }

    /** 테스트·진단용: 지금 발화를 위해 임시 안경 라우팅이 잡혀 있는지. */
    boolean isUsingGlassesRoute() {
        return usingGlassesRoute;
    }

    /** 테스트·진단용: 마지막 발화에 쓴 AudioAttributes usage. */
    int lastSpeechUsage() {
        return lastSpeechUsage;
    }

    /** 테스트·진단용: 지금 발화의 utteranceId(UtteranceProgressListener 콜백을 직접 부를 때). */
    String currentUtteranceId() {
        return currentUtteranceId;
    }
}
