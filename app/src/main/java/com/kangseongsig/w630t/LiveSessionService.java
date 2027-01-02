package com.kangseongsig.w630t;

import android.Manifest;
import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.SearchManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.Process;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.util.Log;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;
import androidx.core.content.ContextCompat;
import androidx.core.content.IntentCompat;

import org.json.JSONObject;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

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
    /** 0.7.1 — 대화·호출어·카메라·오디오를 모두 끄고 앱을 완전히 종료한다. */
    public static final String ACTION_FULL_EXIT = AppExit.ACTION_FULL_EXIT;
    public static final String EXTRA_ROUTE_GLASSES = "route_glasses";
    /**
     * 0.8.8 — 대기 중 [📸 찍어서 물어보기]: 이 질문 문자열과 함께 ACTION_START 를 보내면
     * 안경 사진을 찍은 뒤(사진이 오면) Gemini Live 대화를 열어 사진을 묻고 이어서 대화한다.
     * Live 가 준비되지 못하면 REST 답변으로 폴백한다.
     */
    public static final String EXTRA_PHOTO_QUESTION = "photo_question";

    /** 1.0.7 — 📺 동영상 소리 실시간 번역 시작. MediaProjection 동의 결과(코드·데이터)를 함께 보낸다. */
    public static final String ACTION_START_PLAYBACK =
            "com.kangseongsig.w630t.action.START_PLAYBACK";
    public static final String EXTRA_PROJECTION_RESULT_CODE = "projection_result_code";
    public static final String EXTRA_PROJECTION_DATA = "projection_data";

    public interface Listener {
        void onSession(String status, boolean running);

        void onRoute(String description);

        void onInputText(String text);

        void onOutputText(String text);

        /**
         * 0.9.10 — AI 출력 자막이 한 차례 안에서 이어지는 조각일 때. 화면은 직전 "AI:" 줄에
         * 접두어·줄바꿈 없이 이어 붙인다. 기본 구현은 onOutputText 로 넘겨 기존 화면이 깨지지 않는다.
         */
        default void onOutputTextContinuation(String text) {
            onOutputText(text);
        }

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

        /**
         * 0.7.2 — 대화 중 실시간 마이크 진단 문구(1초마다). 예: "대화 중 · 마이크 소리 들어오는 중".
         * @param level 마지막 입력 최대 진폭(0~32768)
         */
        default void onMicDiag(String text, int level) {
        }

        /**
         * 1.0.7 — 📺 동영상 소리 번역 상태가 바뀌었을 때(켜짐/꺼짐, 5초 이상 무음 = silentStuck).
         *
         * @param active      지금 동영상 소리 번역이 도는지
         * @param silentStuck 계속 무음이라 "앱 소리가 안 잡혀요" 안내가 필요한지
         * @param status      화면에 보여 줄 상태 문구(없으면 빈 문자열)
         */
        default void onPlaybackState(boolean active, boolean silentStuck, String status) {
        }
    }

    private static final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private static volatile boolean running = false;
    private static volatile boolean wakeListening = false;
    /** 다른 앱이 마이크를 쓰는 동안 호출어 대기를 잠시 비켜 둔 상태(0.7.1). */
    private static volatile boolean wakeYielded = false;
    private static volatile String wakeStatus = "";
    private static volatile String lastStatus = "대기 중";
    private static volatile LiveSessionService instance;
    /** 1.0.7 — 지금 동영상 소리 번역이 도는지(화면이 서비스 없이도 버튼 상태를 맞추게). */
    private static volatile boolean playbackCaptureActive = false;
    private static volatile boolean playbackSilentStuckGlobal = false;

    private final Handler main = new Handler(Looper.getMainLooper());

    private GeminiLiveClient client;
    /**
     * 0.9.6 — 새 클라이언트를 만들거나 세션을 닫을 때마다 올리는 세대 번호.
     * 모드 전환·재연결 뒤 예전 클라이언트에서 늦게 오는 콜백(오디오·도구 호출·연결 끊김)을 버린다.
     */
    private final AtomicInteger clientGeneration = new AtomicInteger(0);
    /** 0.9.6 — 모드 전환 도구 호출이 정말 사용자 명령인지 대조할 최근 사용자 입력 자막. */
    static final long RECENT_TRANSCRIPT_MS = 20_000L;
    /** 0.9.15 — 입력 자막 조각 사이가 이보다 오래 벌어지면 새 발화로 보고 최근 자막을 비운다. */
    static final long RECENT_TRANSCRIPT_GAP_MS = 4_000L;
    /**
     * 0.9.15 — 말로 대화를 끝낼 때 마지막 인사를 기다리는 최대 시간(ms).
     * 인사가 끝나면 onTurnComplete() 가 바로 닫고, 인사가 오지 않으면 이 시간 뒤에 안전하게 종료한다.
     */
    static final long VOICE_END_TIMEOUT_MS = 4_500L;
    private final StringBuilder recentUserTranscript = new StringBuilder();
    private volatile long recentUserTranscriptAt = 0L;
    private volatile AudioEngine audio;
    private volatile AudioRouter router;
    private WakeWordEngine wakeEngine;
    /** 0.7.1 — 다른 앱 마이크·통화에 양보하는 감시자. */
    private AudioYieldGuard yieldGuard;
    private ToneGenerator wakeTone;
    private PowerManager.WakeLock wakeLock;
    /** 대화 시작 자체가 실패했을 때는 호출 대기로 돌아가지 않는다. */
    private boolean skipWakeRearm = false;
    /** 호출어 엔진이 마이크를 놓을 때까지 기다리는 시간. */
    private static final long WAKE_STOP_TIMEOUT_MS = 1500L;
    /** 대화 중 다른 앱이 마이크를 계속 쓰면 이만큼 기다렸다가 대화를 멈춘다. */
    private static final long CONTENTION_STOP_MS = 3000L;
    /** 0.7.2 — 화면 마이크 진단 문구를 갱신하는 간격. */
    private static final long MIC_DIAG_INTERVAL_MS = 1000L;
    /**
     * [⏻ 앱 완전 종료] 에서 프로세스까지 끝낼지. 테스트에서 false 로 둔다
     * (테스트 JVM 을 죽이지 않게).
     */
    static boolean exitKillsProcess = true;
    /**
     * 0.9.10 — 세션 자막. AI 출력 조각을 한 차례(turn)마다 하나의 "AI: " 줄로 합친다
     * (예전에는 조각마다 "AI: " 줄이 새로 생겨 한 문장이 6줄로 쪼개졌다).
     */
    private final TranscriptLines sessionText = new TranscriptLines();

    // ---- 대면 통역 상태 ----
    private volatile boolean interpreterMode = false;
    // ---- 1.0.7: 📺 동영상 소리 실시간 번역(내부 오디오 캡처) ----
    /** 이번 세션이 동영상 소리 번역인지(마이크 대신 MediaProjection 내부 오디오를 쓴다). */
    private volatile boolean playbackMode = false;
    private MediaProjection mediaProjection;
    private PlaybackCaptureEngine playbackCapture;
    /** 1.0.8 — startForeground(mediaProjection) 실패 시 원인(짧은 예외 메시지). */
    private String playbackForegroundError;
    private volatile boolean playbackSilentStuck = false;
    /**
     * 1.0.9 — 동영상 소리 번역 워치독: 유효한 동영상 소리(RMS ≥ 무음 기준)가 계속 들어오는데
     * 이 시간(13초) 동안 모델 음성·자막(번역)이 전혀 없으면 Gemini Live 소켓만 재연결한다.
     */
    static final long PLAYBACK_STALL_RECONNECT_MS = 13000L;
    /** 1.0.9 — 워치독 재연결 사이 최소 간격(쿨다운, 무한 루프 방지). */
    static final long PLAYBACK_RECONNECT_COOLDOWN_MS = 20000L;
    /** 1.0.9 — 모델 응답이 한 번도 오지 않을 때 워치독 재연결 최대 횟수(무한 루프 방지). */
    static final int PLAYBACK_WATCHDOG_MAX_RECONNECTS = 4;
    /** 1.0.9 — 최근 이 시간(ms) 안에 유효한 동영상 소리가 들어왔는지. */
    static final long PLAYBACK_VALID_AUDIO_WINDOW_MS = 2500L;
    /** 1.0.9 — 워치독 점검 간격(ms). */
    static final long PLAYBACK_WATCHDOG_INTERVAL_MS = 1000L;
    /** 1.0.9 — 마지막으로 유효한(무음 아닌) 동영상 소리가 잡힌 시각(elapsedRealtime). */
    private volatile long playbackLastValidAudioAtMs = 0L;
    /** 1.0.9 — 마지막으로 모델 번역 음성·자막이 온 시각(elapsedRealtime). */
    private volatile long playbackLastModelAtMs = 0L;
    /** 1.0.9 — 마지막 워치독 재연결 시각(elapsedRealtime). */
    private volatile long playbackLastWatchdogReconnectAtMs = 0L;
    /** 1.0.9 — 모델 응답이 없는 동안의 워치독 재연결 횟수(모델 응답이 오면 0으로 돌아간다). */
    private volatile int playbackWatchdogReconnects = 0;
    /** 1.0.9 — 화면 상태 줄 끝에 붙이는 캡처 진단 표시(예: [캡처 48kHz/2ch · peak 0 · normal]). */
    private volatile String playbackDiagTag = "";
    /** 1.0.9 — 마지막으로 잡힌 동영상 소리 RMS·peak(진단·시험용). */
    private volatile int playbackLastRms = 0;
    private volatile int playbackLastPeak = 0;
    /**
     * 1.0.6 — 🎧 이어폰 동시통역(듣기 전용). 통역 모드에서 켜면 상대 말을 이어폰으로 텀 없이
     * 한국어로 동시통역한다. 출력은 언제나 내 귀(routeForCounterpart=false), 이어폰이면 풀듀플렉스 상시 수신.
     */
    private volatile boolean simultaneousMode = false;
    /**
     * 1.0.10 — 번역 모드(이어폰 동시통역·동영상 소리 번역)에서 모델이 "아무 말도 하지 않습니다" 같은
     * 메타/침묵 문구를 말하거나 자막으로 출력하지 않도록 거르는 상태 기계(차례마다 비운다).
     * 대면 통역·자유 대화·운전 모드에서는 쓰지 않는다.
     */
    private final MetaReplyGuard metaReplyGuard = new MetaReplyGuard();
    /** 1.0.10 — 메타 문구인지 확정될 때까지 잠시 붙잡아 둔 모델 오디오 조각(24kHz PCM16). */
    private final java.util.ArrayList<byte[]> metaHeldAudio = new java.util.ArrayList<>();
    private final Object metaHeldAudioLock = new Object();
    private volatile boolean forceSpeaker = false;
    /** 지금 나가는 소리가 상대용(외국어, 폰 스피커)인지. false 면 내 귀(한국어, 안경). */
    private volatile boolean routeForCounterpart = false;
    private boolean turnOpen = false;
    /** 0.7.5 — 모든 모드에서 모델 목소리가 나오는 동안 참(자유 대화·통역·운전 공통). */
    private volatile boolean modelSpeaking = false;
    /** 0.7.5 — 말이 끝난 뒤 스피커 잔향이 사라질 때까지 약 1.1초(0.9.10) 동안 업링크를 더 잠근다. */
    private volatile boolean echoTail = false;
    /** 0.9.10 — 재생이 아직 끝나지 않았을 때 releaseUplink 를 다시 확인하는 간격(ms). */
    static final long RELEASE_UPLINK_POLL_MS = 250L;
    /** 0.9.13 — 물리 말 끊기 안내 문구를 잠시 보여 준 뒤 대화 중으로 돌아가는 시간(ms). */
    static final long BARGE_IN_STATUS_RESET_MS = 2500L;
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

    // ---- 1.0.14: "사진 찍어 줘" — 말로 찍어서 폰에 원본 그대로 저장 ----
    /**
     * 1.0.14 — "사진 찍어 줘" 로컬 명령을 처리하는 동안 그 차례의 모델 응답(엉뚱한 해설·헛도구 호출)을
     * 버린다. 저장이 끝나면 풀고 저장 결과만 짧게 말하게 한다.
     */
    private volatile boolean voicePhotoSaveSuppress = false;
    /** 1.0.14 — 저장이 끝나지 않아도 이 시간이 지나면 모델 응답 잠금을 풀어 둔다(ms). */
    static final long VOICE_PHOTO_SAVE_SUPPRESS_MAX_MS = 45_000L;
    private final Runnable clearVoicePhotoSaveSuppress = new Runnable() {
        @Override
        public void run() {
            voicePhotoSaveSuppress = false;
        }
    };

    // ---- 0.7.2: 대화 중 마이크 진단 ----
    /** Gemini 세션이 "대화 중"(setupComplete) 상태인지. */
    private volatile boolean sessionReady = false;
    /** 대화 마이크를 연 시각(진단 유예 시간 계산용). */
    private volatile long sessionStartedAtMs = 0L;
    /** 이번 대화에서 목소리 크기 입력이 한 번이라도 들어왔는지. */
    private volatile boolean sessionHeardVoice = false;
    /** 마지막 양보 사유(화면 문구용). */
    private volatile int lastYieldReason = AudioYieldGuard.REASON_UNKNOWN;
    /** 연결 실패로 세션을 끝낼 때 상태 줄에 남길 문구. */
    private volatile String pendingStopStatus = null;

    // ---- 0.8.8: 대기 중 사진 → Gemini Live 대화 이어 가기 ----
    /** 진행 중인 사진→라이브 전환. 없으면 null. */
    private volatile PhotoLiveHandoff handoff;
    /** 사진을 라이브 대화로 보낸 뒤, 첫 답이 나오면 "이어서 말로 물어보세요" 안내로 바꾼다. */
    private volatile boolean photoLiveNoticePending = false;
    /** 0.8.8 시험용 갈아 끼우기(실제 실행에서는 null). */
    static PhotoLiveHandoff.Capture testHandoffCapture;
    static PhotoLiveHandoff.Live testHandoffLive;
    static PhotoLiveHandoff.Fallback testHandoffFallback;
    static long testHandoffTimeoutMs = 0L;
    /** 1.0.11 시험용: 사진 전송 뒤 응답 대기 워치독 시간(0이면 기본 6초). */
    static long testHandoffResponseTimeoutMs = 0L;

    /**
     * 1.0.11 — 대화 중 사진 질문(look_and_answer·"이거 뭐야")을 Live 에 보낸 뒤 첫 응답이 시작되기까지
     * 기다리는 시간. PhotoLiveHandoff 의 응답 대기 워치독과 같은 6초를 쓴다.
     */
    static final long PHOTO_REPLY_TIMEOUT_MS = PhotoLiveHandoff.DEFAULT_RESPONSE_TIMEOUT_MS;
    /**
     * 1.0.11 — Live 가 응답(오디오·자막)을 내보낼 때마다 올린다. 대화 중 사진 질문 워치독이
     * "그 사진에 대한 응답이 시작됐는지"를 이 값으로 안다.
     */
    private final AtomicInteger liveReplySeq = new AtomicInteger(0);
    /** 1.0.11 — 대화 중 사진 질문의 응답 대기 워치독(메인 Handler 예약). */
    private volatile Runnable photoReplyWatchdog;

    /** 1초마다 마이크 입력 상태를 화면에 보여 주고, 양보 잠금도 함께 다시 점검한다. */
    private final Runnable micDiagTick = new Runnable() {
        @Override
        public void run() {
            if (!running) {
                return;
            }
            // 0.7.2 — 업링크가 잠겨 있으면 실제로 다른 앱이 쓰는지 다시 보고 푼다
            // (0.7.1에서 초점을 잃으면 마이크가 영구 음소거되던 문제의 안전장치).
            refreshUplinkMute();
            emitMicDiag();
            main.postDelayed(this, MIC_DIAG_INTERVAL_MS);
        }
    };

    /**
     * 1.0.9 — 📺 동영상 소리 번역 워치독(1초마다).
     * 동영상 소리는 잡히는데(유효 RMS) 일정 시간(13초) 모델 번역이 전혀 안 오면,
     * MediaProjection·PlaybackCapture·출력 트랙은 그대로 두고 Gemini Live 소켓만 새로 연결한다.
     */
    private final Runnable playbackWatchdogTick = new Runnable() {
        @Override
        public void run() {
            if (!playbackMode || !running) {
                return;
            }
            long now = SystemClock.elapsedRealtime();
            if (playbackStalled(true, playbackSilentStuck, sessionReady, now,
                    playbackLastValidAudioAtMs, playbackLastModelAtMs,
                    playbackLastWatchdogReconnectAtMs, playbackWatchdogReconnects)) {
                reconnectPlaybackClient();
            }
            main.postDelayed(this, PLAYBACK_WATCHDOG_INTERVAL_MS);
        }
    };

    /**
     * 0.7.5 — 말이 끝나고 잔향 꼬리 시간이 지나면 업링크 잠금을 다시 판단한다.
     * 그 사이 새 모델 오디오가 시작됐으면(modelSpeaking=true) 이 꼬리 타이머는 아무 일도 하지 않는다.
     * 0.9.10 — turnComplete 가 먼저 와도(30초 동화를 5초에 다 받는 경우) 스피커에서 소리가 아직
     * 나오고 있으면(AudioEngine.isPlaybackActive: 재생 중·대기 조각·마지막 쓰기 뒤 1.1초)
     * echoTail 을 그대로 두고 250ms 뒤에 다시 확인한다. 이야기 도중 마이크가 열려
     * 스피커 소리가 마이크로 들어가 자기 말을 끊고 반복하던 문제를 막는다.
     */
    private final Runnable releaseUplink = new Runnable() {
        @Override
        public void run() {
            if (modelSpeaking) {
                return;
            }
            AudioEngine active = audio;
            if (active != null
                    && active.isPlaybackActive(SystemClock.elapsedRealtime(),
                            MicDiagnostics.PHONE_ECHO_TAIL_MS)) {
                main.postDelayed(this, RELEASE_UPLINK_POLL_MS);
                return;
            }
            echoTail = false;
            // 0.7.2 — 폰 스피커 재생이 끝났어도 다른 앱 통화/녹음 중이면 그대로 잠가 둔다.
            refreshUplinkMute();
        }
    };

    /** 0.9.13 — "말씀하세요" 안내를 잠시 뒤 평소 대화 중 상태로 되돌린다. */
    private final Runnable clearBargeInStatus = new Runnable() {
        @Override
        public void run() {
            if (!running) {
                return;
            }
            if (getString(R.string.barge_in_status).equals(lastStatus)) {
                status("대화 중", true);
                updateNotificationText("대화 중");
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

    /**
     * 0.8.5 — 지금 Live 대화의 AudioRouter 가 오디오 경로를 잡고 있는지.
     * 호출어 대기 중(대화가 끝나 "대기 중"인 상태)에는 false 다.
     * TtsReader 가 임시 안경 라우팅을 잡아도 되는지 판단할 때 쓴다(대화 중이면 그 경로를 건드리지 않는다).
     */
    public static boolean isRouteActive() {
        LiveSessionService service = instance;
        return service != null && service.router != null;
    }

    public static String lastStatus() {
        return lastStatus;
    }

    /** "헤이 제니" 호출 대기 중인지(대화 중은 아니다). */
    public static boolean isListening() {
        return wakeListening;
    }

    /** 다른 앱이 마이크를 쓰는 동안 호출어 대기를 잠시 비켜 둔 상태인지(0.7.1). */
    public static boolean isYielding() {
        return wakeYielded;
    }

    public static String wakeStatus() {
        return wakeStatus;
    }

    /**
     * 0.9.13 — 지금 AI 목소리가 나오고 있거나 재생 꼬리가 남아 있는지.
     * 물리 버튼(안경 다리 터치 → MediaSession)과 화면 [✋ 말 끊기] 버튼이
     * "세션 종료"가 아니라 "AI 말만 끊기"를 고를지 판단하는 데 쓴다.
     */
    public boolean isAiCurrentlySpeaking() {
        if (!running) {
            return false;
        }
        AudioEngine active = audio;
        return modelSpeaking || echoTail || (active != null
                && active.isPlaybackActive(SystemClock.elapsedRealtime(),
                        MicDiagnostics.PHONE_ECHO_TAIL_MS));
    }

    /**
     * 0.9.13 — AI 말을 즉시 멈추고 마이크를 바로 연다(세션은 유지).
     * 재생 큐·버퍼를 비우고 modelSpeaking·echoTail·releaseUplink 를 모두 지워
     * 1.1초 잔향 꼬리도 기다리지 않는다. 열린 AI 자막 줄은 닫아 다음 차례가 새 줄로 시작한다.
     *
     * @return 이 서비스가 대화 중이어서 실제로 끊었으면 true
     */
    public boolean bargeInNow() {
        if (!running) {
            return false;
        }
        AudioEngine active = audio;
        if (active != null) {
            active.interruptPlayback();
        }
        modelSpeaking = false;
        echoTail = false;
        main.removeCallbacks(releaseUplink);
        refreshUplinkMute();
        sessionText.endOutput();
        if (interpreterMode) {
            turnOpen = false;
            outputRouteLocked = false;
        }
        String message = getString(R.string.barge_in_status);
        status(message, true);
        updateNotificationText(message);
        main.removeCallbacks(clearBargeInStatus);
        main.postDelayed(clearBargeInStatus, BARGE_IN_STATUS_RESET_MS);
        return true;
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
        // 0.7.1 — 다른 앱의 녹음·통화를 지켜보는 감시자(호출 대기 중에는 마이크를 비켜 준다).
        yieldGuard = new AudioYieldGuard(this);
        yieldGuard.start(yieldListener);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;
        if (ACTION_FULL_EXIT.equals(action)) {
            fullExit();
            return START_NOT_STICKY;
        }
        if (ACTION_STOP.equals(action)) {
            stopSession();
            return START_NOT_STICKY;
        }
        if (ACTION_START_PLAYBACK.equals(action)) {
            // 1.0.7 — 📺 동영상 소리 실시간 번역. 여기서는 startInForeground(microphone)를 부르지 않고
            // MediaProjection 동의 토큰을 받아 mediaProjection 형식으로 startForeground 한다.
            handleStartPlayback(intent);
            return START_NOT_STICKY;
        }
        if (ACTION_WAKE_OFF.equals(action)) {
            // 스위치를 끈 경우: 듣던 마이크를 놓고 앱을 완전히 내린다.
            Prefs.setWakeWord(this, false);
            stopWakeListening();
            wakeYielded = false;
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
            if (intent != null && intent.hasExtra(EXTRA_PHOTO_QUESTION)) {
                // 0.8.8 — 대기 중 [📸 찍어서 물어보기]: 사진을 먼저 찍고 Live 대화를 연다.
                startPhotoLiveAsk(intent.getStringExtra(EXTRA_PHOTO_QUESTION));
            } else {
                startSession(routeGlasses);
            }
        } else if (intent != null && intent.hasExtra(EXTRA_PHOTO_QUESTION)) {
            // 이미 대화 중이면 기존처럼 그 세션에 사진을 넣는다.
            askPhoto(intent.getStringExtra(EXTRA_PHOTO_QUESTION));
        }
        return START_NOT_STICKY;
    }

    /**
     * 1.0.7 — startForeground 에 넘길 foregroundServiceType.
     *
     * <p>평소 대화(playbackMode=false)는 microphone 형식만 넘겨, MediaProjection 동의 토큰이 없어도
     * Android 14+ 에서 SecurityException 이 나지 않는다. 동영상 소리 번역일 때만(동의를 받아
     * MediaProjection 을 얻은 뒤) mediaProjection 형식을 넘긴다.
     */
    static int foregroundServiceType(boolean playbackMode, boolean api29Plus) {
        if (!api29Plus) {
            return 0;
        }
        return playbackMode
                ? ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                : ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
    }

    private void startInForeground() {
        try {
            int type = foregroundServiceType(false, Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q);
            ServiceCompat.startForeground(this, NOTIFICATION_ID,
                    liveNotification(getString(R.string.notif_text)), type);
        } catch (Exception e) {
            Log.e(TAG, "startForeground failed", e);
        }
    }

    /**
     * 1.0.7 — 동영상 소리 번역용 포그라운드 알림. 사용자가 유튜브·모르페를 전체화면으로 보다가도
     * 알림창에서 [■ 번역 중지] 를 한 번에 누를 수 있는 PendingIntent 액션을 붙인다.
     */
    Notification playbackNotification(String text) {
        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle(getString(R.string.notif_playback_title))
                .setContentText(text)
                .setSmallIcon(R.drawable.ic_stat_live)
                .setOngoing(true)
                .setContentIntent(openAppPending())
                .addAction(0, getString(R.string.notif_stop_playback),
                        servicePending(ACTION_STOP, 4))
                .addAction(0, getString(R.string.notif_full_exit),
                        servicePending(ACTION_FULL_EXIT, 3))
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                .build();
    }

    /** 앱 열기 알림 인텐트. */
    private PendingIntent openAppPending() {
        Intent openIntent = new Intent(this, MainActivity.class);
        return PendingIntent.getActivity(this, 0, openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** 서비스에 명령을 보내는 알림 버튼. */
    private PendingIntent servicePending(String action, int requestCode) {
        Intent intent = new Intent(this, LiveSessionService.class);
        intent.setAction(action);
        return PendingIntent.getService(this, requestCode, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /**
     * 대화 중 알림 — [중지] 와 [⏻ 앱 완전 종료].
     */
    Notification liveNotification(String text) {
        if (playbackMode) {
            // 1.0.7 — 동영상 소리 번역 중에는 제목·[■ 번역 중지] 액션이 붙은 알림을 쓴다.
            return playbackNotification(text);
        }
        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle(getString(R.string.notif_title))
                .setContentText(text)
                .setSmallIcon(R.drawable.ic_stat_live)
                .setOngoing(true)
                .setContentIntent(openAppPending())
                .addAction(0, getString(R.string.notif_stop), servicePending(ACTION_STOP, 1))
                .addAction(0, getString(R.string.notif_full_exit),
                        servicePending(ACTION_FULL_EXIT, 3))
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                .build();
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
        // 0.7.1 — 호출 대기 중에는 통화 모드(MODE_IN_COMMUNICATION)도 블루투스 SCO 도 잡지 않는다.
        // 우리 대화가 남겨 둔 오디오 상태만 되돌리고, 다른 앱 통화 중이면 그대로 둔다.
        AudioRouter.resetOwnedAudioMode(this);
        AudioYieldGuard guard = yieldGuard;
        if (guard != null) {
            guard.setSessionActive(false);
            if (guard.isBusyNow()) {
                // 다른 앱이 마이크를 쓰는 중이다. 마이크를 잡지 않고 기다리며,
                // 조용해지면 감시자가 onFree 로 깨워 다시 듣게 한다.
                wakeListening = false;
                wakeYielded = true;
                wakeStatus = getString(R.string.wake_yield_waiting);
                dispatchWake(false, wakeStatus);
                showWakeForeground(wakeStatus);
                releaseWakeLock();
                Log.i(TAG, "wake standby held back: other app uses the mic");
                return;
            }
        }
        wakeYielded = false;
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

    /**
     * releaseModel=false 면 호출어 모델을 메모리에 남겨 새 호출어로 빨리 다시 시작한다.
     *
     * @return 녹음 스레드가 끝나 마이크가 놓였으면 true.
     */
    private boolean stopWakeListening(boolean releaseModel) {
        WakeWordEngine engine = wakeEngine;
        wakeEngine = null;
        boolean released = true;
        if (engine != null) {
            // 0.7.1 — 마이크가 놓일 때까지 기다린다(대화가 마이크를 이어받기 전에).
            released = engine.stop(releaseModel);
        }
        boolean wasListening = wakeListening;
        wakeListening = false;
        wakeYielded = false;
        wakeStatus = "";
        releaseWakeLock();
        if (wasListening) {
            dispatchWake(false, "");
        }
        return released;
    }

    /**
     * 0.7.1 — 다른 앱이 마이크를 쓰기 시작했다. 호출어 엔진을 즉시 멈추고 마이크를 놓는다.
     * (알림과 서비스는 살려 둔다. 조용해지면 다시 듣는다)
     */
    private void pauseWakeForYield(int reason) {
        WakeWordEngine engine = wakeEngine;
        wakeEngine = null;
        if (engine != null) {
            boolean released = engine.stop(false);
            Log.i(TAG, "wake paused for other app (0.7.1), mic released=" + released);
        }
        wakeListening = false;
        wakeYielded = true;
        // 마이크를 놓았으니 배터리를 잡고 있을 이유가 없다.
        releaseWakeLock();
        wakeStatus = getString(R.string.wake_yield_status, reasonText(reason));
        dispatchWake(false, wakeStatus);
        if (Prefs.wakeWord(this)) {
            showWakeForeground(wakeStatus);
        }
    }

    /** 양보 이유를 사용자 문구로. */
    private String reasonText(int reason) {
        if (reason == AudioYieldGuard.REASON_CALL) {
            return getString(R.string.yield_reason_call);
        }
        if (reason == AudioYieldGuard.REASON_RECORDING) {
            return getString(R.string.yield_reason_recording);
        }
        return getString(R.string.yield_reason_other);
    }

    /** 호출어 대기용 포그라운드 알림(대화 알림과 같은 자리를 쓴다). */
    private void startWakeForeground() {
        showWakeForeground(getString(R.string.wake_notif_text, Prefs.wakeWordLabel(this)));
    }

    /**
     * 호출어 대기 알림. 다른 앱에 양보 중이면 그 사실을 같은 알림에 적는다(0.7.1).
     */
    private void showWakeForeground(String text) {
        String label = Prefs.wakeWordLabel(this);
        Notification notification = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle(getString(R.string.wake_notif_title, label))
                .setContentText(text)
                .setSmallIcon(R.drawable.ic_stat_live)
                .setOngoing(true)
                .setContentIntent(openAppPending())
                .addAction(0, getString(R.string.wake_notif_off),
                        servicePending(ACTION_WAKE_OFF, 2))
                .addAction(0, getString(R.string.notif_full_exit),
                        servicePending(ACTION_FULL_EXIT, 3))
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                .build();
        try {
            int type = foregroundServiceType(false, Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q);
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
                    // 0.8.8 — 사진→라이브 전환이 먼저 대화를 열고 있으면 가로채지 않는다.
                    if (!running && handoff == null) {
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

    private void startSession(final boolean routeGlasses) {
        // 1.0.4 — 선택된 API 모드의 전용 키 우선, 없으면 기존 기본 키 폴백.
        String apiKey = ApiModePrefs.activeKey(this);
        if (apiKey.isEmpty()) {
            // 시작 자체가 안 된 경우에는 호출 대기로 돌아가지 않는다(같은 오류 반복 방지).
            skipWakeRearm = true;
            notifyError(getString(R.string.session_no_key));
            shutDownQuietly();
            return;
        }

        running = true;
        sessionText.clear();
        resetInterpreterState();
        resetRecentTranscript();
        pendingEnd = false;
        main.removeCallbacks(forceEnd);
        // 0.7.2 — 진단·오류 상태 초기화
        sessionReady = false;
        sessionHeardVoice = false;
        sessionStartedAtMs = SystemClock.elapsedRealtime();
        lastYieldReason = AudioYieldGuard.REASON_UNKNOWN;
        pendingStopStatus = null;
        interpreterMode = Prefs.preset(this) == 1;
        simultaneousMode = interpreterMode && Prefs.interpSimultaneous(this);
        // 1.0.6 — 동시통역은 언제나 내 귀(이어폰)로만 내보내므로 폰 스피커 강제를 쓰지 않는다.
        forceSpeaker = interpreterMode && !simultaneousMode && Prefs.interpForceSpeaker(this);
        status(getString(R.string.status_connecting), true);

        // 0.7.2 — 경로 결정(오디오 모드·기기)을 **먼저** 끝낸다.
        // 예전에는 마이크를 먼저 연 뒤 라우터를 켰는데, 그러면 통화 모드가 아닌데도
        // VOICE_COMMUNICATION 마이크를 열게 되어 삼성 폰에서 무음이 됐다.
        // 이제 안경이 없거나(또는 이어폰·시계뿐이면) 폰 경로(MODE_NORMAL + MIC)로 열린다.
        final AudioRouter activeRouter = new AudioRouter(this);
        router = activeRouter;
        // 0.7.8 — 대화 중 안경이 붙거나 끊기면(라우터가 감지) AudioEngine 의 출력 정책도 바로 맞춘다.
        activeRouter.setRouteModeListener(new AudioRouter.RouteModeListener() {
            @Override
            public void onRouteModeChanged(boolean routedToGlasses) {
                AudioEngine activeEngine = audio;
                if (activeEngine != null) {
                    activeEngine.setGlassesRoute(routedToGlasses);
                }
            }
        });
        activeRouter.start(routeGlasses, Prefs.glassesAddress(this), new AudioRouter.Callback() {
            @Override
            public void onRouted(String description) {
                dispatchRoute(description);
            }
        });
        final boolean glassesRoute = activeRouter.isRoutedToGlasses();
        if (interpreterMode && forceSpeaker) {
            activeRouter.setForceSpeaker(true);
        }
        // 0.7.6 — 통역 "폰 스피커: 강제" 상태는 트랙을 만들기 전에 AudioEngine 에 넘긴다.
        final boolean startForceSpeaker = interpreterMode && forceSpeaker;

        // 0.7.1 — 마이크를 넘겨받는 순서를 하나로 모은다.
        // 호출어 엔진 정지(마이크 해제까지 기다림) → 대화 마이크 열기 → 실패하면 잠깐 뒤 재시도.
        final AudioEngine engine = new AudioEngine(this);
        audio = engine;
        // 0.7.8 — 대화 도중 블루투스 이어폰·안경이 붙거나 끊겨 출력이 바뀌면
        // 에코 잠금(폰 스피커면 잠금, 이어폰이면 풀듀플렉스)과 통역 경로 문구를 즉시 다시 맞춘다.
        engine.setRouteChangeListener(new AudioEngine.RouteChangeListener() {
            @Override
            public void onAudioRouteChanged(boolean bluetoothOutputActive) {
                if (!running || audio != engine) {
                    return;
                }
                refreshUplinkMute();
                if (interpreterMode) {
                    applyOutputRoute();
                }
            }
        });
        SessionMicHandoff.Result mic = SessionMicHandoff.run(
                new SessionMicHandoff.WakeStopper() {
                    @Override
                    public boolean stopAndWait() {
                        return stopWakeListening(true);
                    }
                },
                new SessionMicHandoff.MicStarter() {
                    @Override
                    public boolean start() {
                        return engine.start(micListener, glassesRoute, startForceSpeaker);
                    }
                },
                SessionMicHandoff.DEFAULT_ATTEMPTS,
                SessionMicHandoff.DEFAULT_RETRY_MS);
        Log.i(TAG, "mic handoff: started=" + mic.started + ", wakeStopped=" + mic.wakeStopped
                + ", attempts=" + mic.attempts + ", route=" + (glassesRoute ? "glasses" : "phone")
                + ", bluetoothEarphones=" + engine.isBluetoothOutputActive());

        if (!mic.started) {
            // 마이크를 열지 못했다. 상태를 분명히 알리고, 호출 대기로 돌아간다.
            notifyError(getString(R.string.session_no_mic));
            pendingStopStatus = getString(R.string.session_no_mic_short);
            // 0.8.8 — 사진→라이브 전환 중이면 폴백할 수 있게 전환 객체는 남겨 둔다.
            PhotoLiveHandoff pendingPhoto = handoff;
            stopSession(pendingPhoto != null && pendingPhoto.isConnecting());
            return;
        }

        AudioYieldGuard guard = yieldGuard;
        if (guard != null) {
            guard.setSessionActive(true);
        }
        // 시작 직후에는 절대 음소거 상태로 남지 않는다.
        engine.setUplinkMuted(false);

        String prompt = buildPrompt(Prefs.preset(this));

        final int generation = clientGeneration.incrementAndGet();
        client = new GeminiLiveClient(
                apiKey,
                Prefs.model(this),
                prompt,
                Prefs.voice(this),
                Prefs.voiceCommands(this),
                simultaneousMode,   // 1.0.6 — 동시통역일 때만 저지연 말 끝 감지(VAD)를 켠다
                new GatedListener(generation));

        applyOutputRoute();
        main.removeCallbacks(micDiagTick);
        main.postDelayed(micDiagTick, 400L);
        client.connect();
    }

    /** 대화 마이크로 들어온 소리를 Gemini 로 보낸다. */
    private final AudioEngine.MicListener micListener = new AudioEngine.MicListener() {
        @Override
        public void onMic(byte[] data, int length) {
            GeminiLiveClient active = client;
            if (active != null) {
                active.sendAudio(data, length);
            }
        }
    };

    // ---- 1.0.7: 📺 동영상 소리 실시간 번역(내부 오디오 캡처) ----

    /** 1.0.7 — 이 세션에서 마이크 입력(AudioRecord)을 여는지. 동영상 소리 번역은 내부 오디오만 쓴다. */
    static boolean usesMicInput(boolean playbackMode) {
        return !playbackMode;
    }

    /**
     * 1.0.7 — 세션 출력 갈래.
     * 1.0.9 — 동영상 소리 번역은 {@link AudioEngine#OUTPUT_MEDIA} 로 보내, startOutputOnly() 가 연
     * <b>시스템 기본 미디어 출력</b>(USAGE_MEDIA, preferredDevice=null) 트랙으로 번역 음성이 나가게 한다.
     * 이어폰을 끼면 동영상 소리와 같은 이어폰(A2DP·유선)으로 믹싱되고, 안 끼면 폰 스피커로 나간다.
     * 동시통역·폰 스피커 강제는 기존처럼 내 귀(통화 경로)다.
     */
    static int outputRouteFor(boolean playbackMode, boolean simultaneousMode,
                              boolean forceSpeaker, boolean routeForCounterpart) {
        if (playbackMode) {
            return AudioEngine.OUTPUT_MEDIA;
        }
        if (simultaneousMode || forceSpeaker) {
            return AudioEngine.OUTPUT_COMM;
        }
        return routeForCounterpart ? AudioEngine.OUTPUT_MEDIA : AudioEngine.OUTPUT_COMM;
    }

    /**
     * 1.0.7 — 업링크 잠금(모델 발화 중 일시 정지)을 쓰는지.
     * 동영상 소리 번역은 마이크가 없고 excludeUid 로 우리 번역 음성이 빠져 에코가 없으므로
     * 모델이 말하는 중에도 캡처한 동영상 소리를 계속 보낸다.
     */
    static boolean uplinkMuteApplies(boolean playbackMode) {
        return !playbackMode;
    }

    /**
     * 1.0.7 — 세션에 음성 명령 도구를 넣을지. 동영상 소리(대사·노래)로 모드가 바뀌거나
     * 대화가 끝나지 않게 재생 모드에서는 도구를 아예 보내지 않는다.
     */
    static boolean toolsForSession(boolean playbackMode, boolean prefVoiceCommands) {
        return !playbackMode && prefVoiceCommands;
    }

    /** 1.0.15 — 한국어 고정 음성 규칙이 이미 프롬프트에 들어 있는지 가리는 표시. */
    static final String VOICE_LOCK_MARKER = "한국어 발음으로 최우선 해석";

    /**
     * 1.0.15 — 자유(preset 0)·운전(preset 2) 모드에만 붙이는 한국어 고정 음성 규칙.
     * 통역(1)·동시통역·동영상 소리 번역(playbackMode)에는 절대 넣지 않는다.
     */
    static String koreanVoiceLockPrompt(Context context, boolean playbackMode, int preset) {
        if (playbackMode) {
            return "";
        }
        if (preset != 0 && preset != 2) {
            return "";
        }
        return context.getString(R.string.prompt_korean_voice_lock);
    }

    /** 자유·운전 모드 프롬프트 끝에 한국어 고정 음성 규칙을 붙인다(이미 있으면 그대로). */
    static String withKoreanVoiceLock(Context context, boolean playbackMode, int preset,
                                      String base) {
        String rule = koreanVoiceLockPrompt(context, playbackMode, preset);
        if (rule == null || rule.isEmpty() || base == null) {
            return base;
        }
        if (base.contains(VOICE_LOCK_MARKER)) {
            return base;
        }
        return base + "\n\n" + rule;
    }

    /** 1.0.7 — 세션 시스템 프롬프트. 재생 모드면 동영상 소리 전용 + 동시통역 규칙을 재사용한다. */
    static String sessionPrompt(Context context, boolean playbackMode, int preset) {
        if (playbackMode) {
            return playbackPrompt(context);
        }
        String base;
        if (preset == 1) {
            base = Prefs.interpSimultaneous(context) ? simultaneousPrompt(context) : interpreterPrompt(context);
        } else if (preset == 2) {
            base = context.getString(R.string.preset_prompt_drive);
        } else {
            base = Prefs.systemPrompt(context);
        }
        return withKoreanVoiceLock(context, false, preset, base);
    }

    /**
     * 1.0.7 — 📺 동영상 소리 실시간 번역 프롬프트.
     * 동영상 소리 전용 규칙(preset_prompt_playback) + 1.0.6 동시통역 프롬프트·상대 언어 규칙.
     */
    static String playbackPrompt(Context context) {
        return context.getString(R.string.preset_prompt_playback)
                + "\n\n" + simultaneousPrompt(context);
    }

    /** 1.0.7 — 지금 동영상 소리 번역이 도는지. */
    public static boolean isPlaybackMode() {
        return playbackCaptureActive;
    }

    /** 1.0.7 — 지금 "앱 소리가 안 잡혀요" 상태인지. */
    public static boolean isPlaybackSilent() {
        return playbackSilentStuckGlobal;
    }

    /** 1.0.7 시험용: 재생 모드 정적 표시를 직접 맞춘다. */
    static void setPlaybackFlagsForTest(boolean active, boolean silentStuck) {
        playbackCaptureActive = active;
        playbackSilentStuckGlobal = silentStuck;
    }

    /** 1.0.7 — 화면(Activity)이 받아 온 MediaProjection 동의 결과로 동영상 소리 번역 세션을 연다. */
    private void handleStartPlayback(Intent intent) {
        int resultCode = intent.getIntExtra(EXTRA_PROJECTION_RESULT_CODE, Activity.RESULT_CANCELED);
        Intent data = IntentCompat.getParcelableExtra(intent, EXTRA_PROJECTION_DATA, Intent.class);
        startPlaybackSession(resultCode, data);
    }

    /**
     * 1.0.7 — 📺 동영상 소리 실시간 번역 세션 시작.
     *
     * <p>1.0.8 — 순서 교정: 기존 세션 정리 → <b>mediaProjection 형식으로 startForeground() 먼저</b> →
     * <b>그다음에</b> MediaProjection 얻기(Android 14+ 필수 순서) → 캡처 시작 전 콜백 등록 →
     * 내부 오디오 캡처 시작 → 마이크 없이 출력 트랙만 열기 → 동시통역 파이프라인으로 Gemini 연결.
     *
     * <p>v1.0.7 은 getMediaProjection() 을 먼저 불러 SecurityException 이 나고, startForeground() 를
     * 한 번도 못 부른 채 서비스가 끝나 ForegroundServiceDidNotStartInTimeException 으로 앱이 죽었다.
     * 그래서 이 메서드의 어느 실패 경로든 {@link #abortPlaybackStart} 로 모아 startForegroundService()
     * 계약을 반드시 지킨다.
     */
    void startPlaybackSession(int resultCode, Intent data) {
        if (!PlaybackCapture.isSupported(Build.VERSION.SDK_INT)) {
            notifyError(getString(R.string.playback_unsupported));
            abortPlaybackStart(resultCode, data, false);
            return;
        }
        String apiKey = ApiModePrefs.activeKey(this);
        if (apiKey.isEmpty()) {
            skipWakeRearm = true;
            notifyError(getString(R.string.session_no_key));
            abortPlaybackStart(resultCode, data, false);
            return;
        }
        if (resultCode != Activity.RESULT_OK || data == null) {
            // 사용자가 실제로 화면 공유를 취소한 경우에만 이 문구를 쓴다.
            notifyError(getString(R.string.playback_permission_denied));
            abortPlaybackStart(resultCode, data, false);
            return;
        }
        MediaProjectionManager manager =
                (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        if (manager == null) {
            notifyError(getString(R.string.playback_unsupported));
            abortPlaybackStart(resultCode, data, false);
            return;
        }
        // 이미 대화·통역·호출 세션이 있으면 먼저 깨끗이 정리한다(알림 형식도 새로 잡기 위해 포그라운드 내림).
        if (running) {
            running = false;
            releaseRunningSession(true);
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE);
        }
        skipWakeRearm = false;
        // 1.0.7 — 동영상 소리 번역은 마이크를 쓰지 않으므로 호출어 대기 마이크도 놓는다
        // (유튜브 소리에 호출어가 오인 반응하지 않게). 끝나면 stopSession 이 설정대로 다시 듣는다.
        stopWakeListening(true);
        // 1.0.8 — 호출어 대기 포그라운드(마이크 형식)가 남아 있으면 내려서 알림 형식을 새로 잡는다.
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE);
        // 1) 1.0.8 — Android 14+ 필수 순서: mediaProjection 형식으로 startForeground() 를 먼저 부른다.
        //    (동의 토큰을 받은 뒤라야 이 형식이 허용된다. getMediaProjection() 보다 뒤에 부르면
        //     SecurityException 이 나고 포그라운드도 못 잡아 앱이 ForegroundServiceDidNotStartInTime 으로 죽는다)
        if (!startPlaybackForeground()) {
            String detail = playbackForegroundError == null ? "" : playbackForegroundError;
            notifyError(getString(R.string.playback_foreground_failed, detail));
            abortPlaybackStart(resultCode, data, false);
            return;
        }
        // 2) 포그라운드가 mediaProjection 형식으로 잡힌 뒤에야 MediaProjection 동의 토큰을 얻는다.
        MediaProjection projection;
        String projectionError = null;
        try {
            projection = manager.getMediaProjection(resultCode, data);
        } catch (Exception e) {
            Log.e(TAG, "getMediaProjection failed", e);
            projection = null;
            projectionError = shortErrorDetail(e);
        }
        if (projection == null) {
            notifyError(getString(R.string.playback_projection_failed,
                    projectionError == null ? "" : projectionError));
            abortPlaybackStart(resultCode, data, true);
            return;
        }
        mediaProjection = projection;
        playbackMode = true;
        playbackSilentStuck = false;
        playbackCaptureActive = true;
        playbackSilentStuckGlobal = false;
        // 3) 1.0.8 — Android 14+ 공식 권장: 캡처를 시작하기 전에 MediaProjection.Callback 을 먼저 등록한다.
        try {
            projection.registerCallback(new MediaProjection.Callback() {
                @Override
                public void onStop() {
                    Log.i(TAG, "MediaProjection stopped");
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            if (playbackMode) {
                                pendingStopStatus = getString(R.string.playback_stopped);
                                stopSession();
                            }
                        }
                    });
                }
            }, main);
        } catch (Exception e) {
            Log.w(TAG, "registerCallback failed", e);
        }

        running = true;
        sessionText.clear();
        resetInterpreterState();
        resetRecentTranscript();
        pendingEnd = false;
        pendingModeNotice = null;
        main.removeCallbacks(forceEnd);
        main.removeCallbacks(micDiagTick);
        main.removeCallbacks(playbackWatchdogTick);
        sessionReady = false;
        sessionHeardVoice = false;
        sessionStartedAtMs = SystemClock.elapsedRealtime();
        // 1.0.9 — 번역 워치독(동영상 소리는 잡히는데 번역이 멈춘 경우) 상태를 초기화한다.
        playbackLastValidAudioAtMs = 0L;
        playbackLastModelAtMs = 0L;
        playbackLastWatchdogReconnectAtMs = 0L;
        playbackWatchdogReconnects = 0;
        playbackDiagTag = "";
        playbackLastRms = 0;
        playbackLastPeak = 0;
        lastYieldReason = AudioYieldGuard.REASON_UNKNOWN;
        pendingStopStatus = null;
        // 4) 번역 파이프라인: 1.0.6 동시통역(듣기 전용) 규칙을 그대로 재사용한다.
        interpreterMode = true;
        simultaneousMode = true;
        forceSpeaker = false;
        routeForCounterpart = false;
        outputRouteLocked = true;
        AudioYieldGuard guard = yieldGuard;
        if (guard != null) {
            // 1.0.7 — 오디오 초점을 요청하지 않는다(GAIN_TRANSIENT 를 잡으면 유튜브·모르페가 일시정지된다).
            guard.setSessionActive(false);
        }
        // 5) 내부 오디오 캡처(excludeUid(우리 UID) — 이어폰으로 나가는 번역 음성은 다시 들어오지 않는다).
        final PlaybackCaptureEngine capture = new PlaybackCaptureEngine(this, projection,
                new PlaybackCaptureEngine.Listener() {
                    @Override
                    public void onPcm(byte[] pcm, int length) {
                        if (!playbackMode) {
                            return;
                        }
                        GeminiLiveClient active = client;
                        if (active != null) {
                            active.sendAudio(pcm, length);
                        }
                    }

                    @Override
                    public void onLevel(int rms, boolean silentStuck) {
                        onPlaybackLevel(silentStuck);
                    }

                    @Override
                    public void onStats(int rms, int peak, int rate, int ch, int audioMode) {
                        onPlaybackStats(rms, peak, rate, ch, audioMode);
                    }
                });
        playbackCapture = capture;
        if (!capture.start()) {
            notifyError(getString(R.string.playback_capture_failed));
            pendingStopStatus = getString(R.string.playback_capture_failed);
            stopSession();
            return;
        }
        // 6) 마이크 없이 번역 음성 출력 트랙만 연다(이어폰 → 유선 → 폰 스피커 순).
        final AudioEngine engine = new AudioEngine(this);
        audio = engine;
        engine.setRouteChangeListener(new AudioEngine.RouteChangeListener() {
            @Override
            public void onAudioRouteChanged(boolean bluetoothOutputActive) {
                if (!running || audio != engine) {
                    return;
                }
                refreshUplinkMute();
                applyOutputRoute();
            }
        });
        if (!engine.startOutputOnly()) {
            notifyError(getString(R.string.playback_no_output));
            pendingStopStatus = getString(R.string.playback_no_output);
            stopSession();
            return;
        }
        engine.setUplinkMuted(!uplinkMuteApplies(true));
        status(getString(R.string.playback_status_connecting), true);
        dispatchPlaybackState(true, false, getString(R.string.playback_status_connecting));
        updateNotificationText(getString(R.string.notif_playback_text));
        // 7) 동시통역 파이프라인(연속 대사용 VAD + 동영상 소리 프롬프트 + 미디어 출력)으로 연결.
        String prompt = buildPrompt(Prefs.preset(this));
        final int generation = clientGeneration.incrementAndGet();
        client = new GeminiLiveClient(
                apiKey,
                Prefs.model(this),
                prompt,
                Prefs.voice(this),
                toolsForSession(true, Prefs.voiceCommands(this)),
                true,               // 1.0.6 — 동시통역과 같은 저지연 VAD
                true,               // 1.0.9 — 연속 대사용 VAD(400ms·END_SENSITIVITY_LOW·NO_INTERRUPTION)
                new GatedListener(generation));
        applyOutputRoute();
        client.connect();
        // 1.0.9 — 번역 워치독 시작(1초마다: 동영상 소리는 잡히는데 번역이 멈췄는지 점검).
        main.removeCallbacks(playbackWatchdogTick);
        main.postDelayed(playbackWatchdogTick, PLAYBACK_WATCHDOG_INTERVAL_MS);
    }

    /**
     * 1.0.8 — mediaProjection 형식으로 포그라운드를 시작한다.
     *
     * <p>Android 14+ 에서는 이 호출을 {@link MediaProjectionManager#getMediaProjection} 보다 <b>먼저</b>
     * 해야 한다(동의 토큰은 이미 Activity 가 받아 두었다). 실패하면 {@link #playbackForegroundError} 에
     * 짧은 원인을 남긴다.
     */
    private boolean startPlaybackForeground() {
        playbackForegroundError = null;
        try {
            int type = foregroundServiceType(true, Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q);
            ServiceCompat.startForeground(this, NOTIFICATION_ID,
                    playbackNotification(getString(R.string.notif_playback_text)), type);
            return true;
        } catch (Throwable e) {
            Log.e(TAG, "startForeground(mediaProjection) failed", e);
            playbackForegroundError = shortErrorDetail(e);
            return false;
        }
    }

    /** 1.0.8 — 오류 문구에 붙일 짧은 예외 설명(한 줄·90자 이하). */
    static String shortErrorDetail(Throwable e) {
        if (e == null) {
            return "";
        }
        String message = e.getMessage();
        if (message == null || message.trim().isEmpty()) {
            message = e.getClass().getSimpleName();
        }
        message = message.trim().replace('\n', ' ').replace('\r', ' ');
        if (message.length() > 90) {
            message = message.substring(0, 90) + "…";
        }
        return message;
    }

    /**
     * 1.0.8 — 동영상 소리 번역 시작이 실패로 끝날 때의 안전 정리.
     *
     * <p>서비스가 {@code startForegroundService()} 로 시작된 경우 5초 안에 {@code startForeground()} 를
     * 부르지 않으면 Android 14+ 가 {@code ForegroundServiceDidNotStartInTimeException} 으로 앱을 죽인다
     * (v1.0.7 실기기 스택트레이스). 아직 포그라운드를 잡지 못했으면 가벼운 알림으로 계약을 먼저 채우고
     * ({@link #startForegroundForContract}) 바로 내린다. 실제 재생 세션이 돌고 있으면 그대로 둔다.
     */
    private void abortPlaybackStart(int resultCode, Intent data, boolean foregroundStarted) {
        playbackMode = false;
        playbackCaptureActive = false;
        playbackSilentStuck = false;
        playbackSilentStuckGlobal = false;
        dispatchPlaybackState(false, false, "");
        if (running) {
            return;
        }
        if (!foregroundStarted) {
            startForegroundForContract(resultCode, data);
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    /**
     * 1.0.8 — 실제 시작에는 실패했지만 {@code startForegroundService()} 계약만 채우기 위한 최소 포그라운드.
     *
     * <p>동의 토큰이 있으면 mediaProjection 형식, 없으면 microphone 형식(RECORD_AUDIO 가 있을 때)을
     * 시도한다. 이 호출 뒤에 호출 쪽이 곧바로 stopForeground + stopSelf 로 내린다.
     */
    private void startForegroundForContract(int resultCode, Intent data) {
        boolean api29 = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q;
        Notification notification = playbackNotification(getString(R.string.playback_status_connecting));
        if (api29 && resultCode == Activity.RESULT_OK && data != null) {
            try {
                ServiceCompat.startForeground(this, NOTIFICATION_ID, notification,
                        foregroundServiceType(true, true));
                return;
            } catch (Throwable e) {
                Log.w(TAG, "contract startForeground(mediaProjection) failed", e);
            }
        }
        boolean hasMic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
        if (hasMic) {
            try {
                ServiceCompat.startForeground(this, NOTIFICATION_ID, notification,
                        foregroundServiceType(false, api29));
                return;
            } catch (Throwable e) {
                Log.w(TAG, "contract startForeground(microphone) failed", e);
            }
        }
        Log.w(TAG, "contract startForeground skipped: no allowed foreground service type");
    }

    /** 1.0.7 — 캡처 무음 상태가 바뀌었다: 5초 이상 무음이면 "앱 소리가 안 잡혀요" 안내. */
    private void onPlaybackLevel(boolean stuck) {
        if (!playbackMode) {
            return;
        }
        playbackSilentStuck = stuck;
        playbackSilentStuckGlobal = stuck;
        String base = getString(stuck
                ? R.string.playback_silent_warning : R.string.playback_status_running);
        String text = playbackDisplayText(base);
        status(text, true);
        updateNotificationText(base);
        dispatchPlaybackState(true, stuck, text);
    }

    /**
     * 1.0.9 — 캡처 진단값(약 1초마다): 현재 캡처 형식·peak·오디오 모드를 상태 줄 끝에 붙이고,
     * 유효한 동영상 소리가 들어오는 시각을 기록한다(번역 워치독 판단용).
     */
    private void onPlaybackStats(int rms, int peak, int sampleRate, int channels, int audioMode) {
        if (!playbackMode) {
            return;
        }
        playbackLastRms = rms;
        playbackLastPeak = peak;
        long now = SystemClock.elapsedRealtime();
        if (!PlaybackCapture.isSilentRms(rms)) {
            playbackLastValidAudioAtMs = now;
        }
        playbackDiagTag = PlaybackCapture.diagTag(sampleRate, channels, peak, audioMode);
        String base = getString(playbackSilentStuck
                ? R.string.playback_silent_warning
                : (sessionReady ? R.string.playback_status_running : R.string.playback_status_connecting));
        String text = playbackDisplayText(base);
        status(text, true);
        updateNotificationText(base);
        dispatchPlaybackState(true, playbackSilentStuck, text);
    }

    /** 1.0.9 — 상태 문구 끝에 캡처 진단 표시를 붙인다(진단값이 없으면 원문 그대로). */
    static String withDiag(String base, String diagTag) {
        if (base == null) {
            base = "";
        }
        if (diagTag == null || diagTag.isEmpty()) {
            return base;
        }
        return base + " " + diagTag;
    }

    /** 지금 동영상 소리 번역 상태 문구(기본 문구 + 캡처 진단 표시). */
    private String playbackDisplayText(String base) {
        return withDiag(base, playbackDiagTag);
    }

    /**
     * 1.0.9 — 동영상 소리 번역이 "동영상 소리는 잡히는데 번역만 멈췄는지" 판단하는 순수 함수.
     *
     * <ul>
     *   <li>재생 모드이고, 세션이 준비됐고, 무음(playbackSilentStuck)이 아니어야 한다 —
     *       캡처 자체가 무음일 때는 재연결해도 소용없다.</li>
     *   <li>최근에 유효한 동영상 소리(RMS ≥ 무음 기준)가 들어오고 있어야 한다(무음이 아니라 캡처는 살아 있음).</li>
     *   <li>마지막 모델 반응(음성·자막)이 13초 넘게 없으면 참.</li>
     *   <li>재연결 간 쿨다운(20초)을 지켰고, 모델 응답이 없는 동안의 재연결 횟수가 4회를 넘지 않아야 한다.</li>
     * </ul>
     */
    static boolean playbackStalled(boolean playbackMode, boolean silentStuck, boolean sessionReady,
                                   long nowMs, long lastValidAudioAtMs, long lastModelAtMs,
                                   long lastReconnectAtMs, int reconnects) {
        if (!playbackMode || silentStuck || !sessionReady) {
            return false;
        }
        if (reconnects >= PLAYBACK_WATCHDOG_MAX_RECONNECTS) {
            return false;
        }
        if (lastValidAudioAtMs <= 0L || nowMs - lastValidAudioAtMs > PLAYBACK_VALID_AUDIO_WINDOW_MS) {
            return false;
        }
        if (lastModelAtMs <= 0L || nowMs - lastModelAtMs < PLAYBACK_STALL_RECONNECT_MS) {
            return false;
        }
        if (lastReconnectAtMs > 0L && nowMs - lastReconnectAtMs < PLAYBACK_RECONNECT_COOLDOWN_MS) {
            return false;
        }
        return true;
    }

    /**
     * 1.0.9 — 번역 워치독: MediaProjection·PlaybackCapture·출력 트랙·재생 모드는 그대로 두고
     * Gemini Live WebSocket 세션만 새로 연결한다.
     */
    private void reconnectPlaybackClient() {
        if (!playbackMode || !running) {
            return;
        }
        String apiKey = ApiModePrefs.activeKey(this);
        if (apiKey.isEmpty()) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        playbackLastWatchdogReconnectAtMs = now;
        playbackLastModelAtMs = now;
        playbackWatchdogReconnects++;
        Log.w(TAG, "playback watchdog: valid video audio but no translation for "
                + PLAYBACK_STALL_RECONNECT_MS + "ms — reconnecting Gemini only ("
                + playbackWatchdogReconnects + "/" + PLAYBACK_WATCHDOG_MAX_RECONNECTS + ")");
        GeminiLiveClient oldClient = client;
        client = null;
        final int generation = clientGeneration.incrementAndGet();
        if (oldClient != null) {
            try {
                oldClient.close();
            } catch (Exception ignored) {
            }
        }
        // 새 소켓에 이전 차례의 말하기·발화 상태가 섞이지 않게 최소한만 비운다(캡처·재생 모드는 유지).
        sessionReady = false;
        modelSpeaking = false;
        echoTail = false;
        main.removeCallbacks(releaseUplink);
        AudioEngine active = audio;
        if (active != null) {
            active.interruptPlayback();
        }
        sessionText.endOutput();
        turnOpen = false;
        GeminiLiveClient fresh = new GeminiLiveClient(
                apiKey,
                Prefs.model(this),
                buildPrompt(Prefs.preset(this)),
                Prefs.voice(this),
                toolsForSession(true, Prefs.voiceCommands(this)),
                true,
                true,
                new GatedListener(generation));
        client = fresh;
        String text = playbackDisplayText(getString(R.string.playback_status_connecting));
        status(text, true);
        dispatchPlaybackState(true, playbackSilentStuck, text);
        fresh.connect();
    }

    /** 1.0.7 — 내부 오디오 캡처와 MediaProjection 을 멈추고 놓는다. */
    private void stopPlaybackCapture() {
        boolean wasActive = playbackCaptureActive;
        playbackMode = false;
        playbackCaptureActive = false;
        playbackSilentStuck = false;
        playbackSilentStuckGlobal = false;
        // 1.0.9 — 번역 워치독과 진단 상태 정리.
        main.removeCallbacks(playbackWatchdogTick);
        playbackLastValidAudioAtMs = 0L;
        playbackLastModelAtMs = 0L;
        playbackLastWatchdogReconnectAtMs = 0L;
        playbackWatchdogReconnects = 0;
        playbackDiagTag = "";
        playbackLastRms = 0;
        playbackLastPeak = 0;
        PlaybackCaptureEngine capture = playbackCapture;
        playbackCapture = null;
        if (capture != null) {
            try {
                capture.stop();
            } catch (Exception ignored) {
            }
        }
        MediaProjection projection = mediaProjection;
        mediaProjection = null;
        if (projection != null) {
            try {
                projection.stop();
            } catch (Exception ignored) {
            }
        }
        if (wasActive) {
            dispatchPlaybackState(false, false, "");
        }
    }

    private void dispatchPlaybackState(final boolean active, final boolean silentStuck, final String text) {
        main.post(new Runnable() {
            @Override
            public void run() {
                for (Listener value : listeners) {
                    try {
                        value.onPlaybackState(active, silentStuck, text == null ? "" : text);
                    } catch (Exception ignored) {
                    }
                }
            }
        });
    }

    /**
     * 0.7.6 — 통역 시스템 프롬프트. 기본 통역 규칙 뒤에 지금 고른 상대방 언어 규칙
     * ({@link InterpLanguage#promptRule})을 붙인다. 기기 없이 시험할 수 있게 분리했다.
     * 자동 감지면 외국어(일본어 등)는 무조건 한국어로만, 영어로 번역하지 않는다고 못 박는다.
     */
    static String interpreterPrompt(Context context) {
        return context.getString(R.string.preset_prompt_interpreter)
                + "\n\n" + InterpLanguage.promptRule(Prefs.interpLanguage(context));
    }

    /**
     * 1.0.6 — 🎧 이어폰 동시통역(듣기 전용) 시스템 프롬프트.
     * 문장이 끝나기를 기다리지 않고 2~4단어·짧은 절 단위로 바로 한국어 통역만 이어서 말하고,
     * 한국어가 들리면 조용히 넘기게 한다. 상대 언어 선택({@link InterpLanguage#simultaneousRule})을 붙인다.
     */
    static String simultaneousPrompt(Context context) {
        return context.getString(R.string.preset_prompt_simultaneous)
                + "\n\n" + InterpLanguage.simultaneousRule(Prefs.interpLanguage(context));
    }

    /**
     * 이번 세션에 보낼 시스템 프롬프트. 모드별 성격 프롬프트 뒤에
     * 음성 명령(모드 바꾸기·화면 열기·끝내기) 안내를 붙인다.
     * 음성 명령을 끈 사용자에게는 도구도 보내지 않으므로 안내도 붙이지 않는다.
     */
    private String buildPrompt(int preset) {
        String base;
        if (playbackMode) {
            // 1.0.7 — 📺 동영상 소리 번역: 동영상 소리 전용 + 동시통역 규칙.
            base = sessionPrompt(this, true, preset);
        } else {
            // 1.0.15 — 자유·운전 모드에는 한국어 고정 음성 규칙(prompt_korean_voice_lock)이 붙는다.
            base = sessionPrompt(this, false, preset);
        }
        if (toolsForSession(playbackMode, Prefs.voiceCommands(this))) {
            base = base + "\n\n" + getString(R.string.prompt_voice_commands);
        }
        return base;
    }

    private String presetName() {
        if (playbackMode) {
            // 1.0.7 — 동영상 소리 번역 중에는 상태·알림·노트에 그 이름을 보여 준다.
            return getString(R.string.playback_mode_name);
        }
        String[] presets = getResources().getStringArray(R.array.presets);
        int index = Prefs.preset(this);
        // 1.0.6 — 동시통역(듣기 전용) 중에는 상태·알림에 그 이름을 보여 준다.
        if (index == 1 && simultaneousMode) {
            return getString(R.string.simul_mode_name);
        }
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
        if (playbackMode) {
            // 1.0.7 — 동영상 소리 번역 중 모드를 바꾸면 재생 번역을 끝내고 일반 모드로 돌아간다.
            stopSession();
        }
        // 1.0.11 — 안경 실시간 화면(라이브 영상) 기능을 제거해 자유 대화 전환 때 따로 끌 영상이 없다.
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
        restartForPreset(preset, noticeForPreset(preset));
    }

    /**
     * 0.7.6 — 통역 화면에서 상대방 언어를 바꿨을 때. 저장은 화면이 하고, 여기서는
     * 새 언어 규칙이 들어간 시스템 프롬프트로 라이브 세션을 다시 연결한다.
     */
    public void setInterpLanguage(String code) {
        Prefs.setInterpLanguage(this, code);
        if (running && interpreterMode) {
            // 모드 전환 안내문은 보내지 않고 새 언어 규칙만 프롬프트에 넣어 조용히 다시 연결한다.
            restartForPreset(Prefs.preset(this), null);
        }
    }

    /**
     * 1.0.6 — 🎧 이어폰 동시통역 켜기/끄기. 설정에 저장하고, 통역 세션 중이면 새 프롬프트와
     * 저지연 VAD 설정으로 바로 다시 연결한다(안내문 없이 조용히).
     */
    public void setSimultaneous(boolean on) {
        Prefs.setInterpSimultaneous(this, on);
        if (running && interpreterMode) {
            restartForPreset(1, null);
        }
    }

    /** 1.0.6 — 지금 통역 세션이 동시통역(듣기 전용)으로 도는지. */
    public boolean isSimultaneous() {
        return simultaneousMode;
    }

    /** 0.7.6 — 안내문(notice)을 따로 정할 수 있게 분리한 재연결. notice 가 null 이면 안내를 보내지 않는다. */
    private void restartForPreset(int preset, String notice) {
        GeminiLiveClient oldClient = client;
        client = null;
        // 0.9.6 — 세대를 올려 예전 클라이언트의 늦은 콜백(오디오·도구 호출·연결 끊김)을 먼저 막는다.
        final int generation = clientGeneration.incrementAndGet();
        if (oldClient != null) {
            oldClient.close();
        }

        // 0.9.6 — 새 세션에 이전 세션의 말하기·잔향·차례·종료 상태가 섞이지 않게 모두 비운다.
        resetStateForRestart();

        // 1.0.7 — 동영상 소리 번역 중에는(언어 변경 등) 재생 파이프라인을 그대로 유지한다.
        interpreterMode = preset == 1 || playbackMode;
        simultaneousMode = interpreterMode && (playbackMode || Prefs.interpSimultaneous(this));
        // 1.0.6 — 동시통역은 언제나 내 귀(이어폰)로만 내보내므로 폰 스피커 강제를 쓰지 않는다.
        forceSpeaker = interpreterMode && !simultaneousMode && Prefs.interpForceSpeaker(this);
        AudioRouter activeRouter = router;
        if (activeRouter != null) {
            activeRouter.setForceSpeaker(forceSpeaker);
        }
        AudioEngine activeEngine = audio;
        if (activeEngine != null) {
            // 0.7.6 — 모드 전환으로 폰 스피커 강제가 켜지거나 꺼지면 출력 트랙 기기도 맞춘다.
            activeEngine.setForceSpeaker(forceSpeaker);
        }

        pendingModeNotice = notice;
        sessionReady = false;
        if (playbackMode) {
            // 1.0.9 — 재연결 뒤 워치독 타이머를 새로 센다.
            playbackLastModelAtMs = SystemClock.elapsedRealtime();
        }
        GeminiLiveClient fresh = new GeminiLiveClient(
                ApiModePrefs.activeKey(this),
                Prefs.model(this),
                buildPrompt(preset),
                Prefs.voice(this),
                toolsForSession(playbackMode, Prefs.voiceCommands(this)),
                simultaneousMode,   // 1.0.6 — 동시통역일 때만 저지연 VAD 설정을 보낸다
                playbackMode,       // 1.0.9 — 동영상 소리 번역은 연속 대사용 VAD(NO_INTERRUPTION · 400ms)
                new GatedListener(generation));
        client = fresh;
        applyOutputRoute();
        status(getString(R.string.mode_switched_status, presetName()), true);
        fresh.connect();
    }

    /** 0.9.6 — 모드 전환·재연결 때 이전 세션의 말하기·잔향·차례·종료·최근 자막 상태를 모두 비운다. */
    void resetStateForRestart() {
        pendingEnd = false;
        main.removeCallbacks(forceEnd);
        main.removeCallbacks(clearBargeInStatus);
        resetInterpreterState();
        resetRecentTranscript();
    }

    /** 새 세션이 연결되면 한 번 말해 줄 안내. 통역 모드에서는 이 문장을 통역하지 않게 한다. */
    private String noticeForPreset(int preset) {
        switch (preset) {
            case 1:
                if (simultaneousMode) {
                    return "시스템 알림: 지금 대화 모드가 이어폰 동시통역(듣기 전용)으로 바뀌었습니다. "
                            + "이 문장을 통역하지 말고 성식 님에게만 한국어로 '이어폰 동시통역으로 바뀌었습니다'라고 짧게 말하세요.";
                }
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

    /**
     * "이제 그만" — 마지막 인사를 기다렸다가 세션을 끝낸다. 인사가 없으면 {@link #VOICE_END_TIMEOUT_MS} 뒤 종료.
     * 0.9.15 — 이미 종료 중(pendingEnd)이거나 대화 중이 아니면 중복 실행하지 않는다.
     */
    private void finishByVoice() {
        if (pendingEnd || !running) {
            return;
        }
        pendingEnd = true;
        main.removeCallbacks(forceEnd);
        main.postDelayed(forceEnd, VOICE_END_TIMEOUT_MS);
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

    /** 0.9.3 시험용 갈아 끼우기(실제 실행에서는 null). 1.0.11 — 안경 실시간 화면 제거 뒤에도 다른 시험이 쓴다. */
    static GeminiLiveClient testClient;

    /** 지금 라이브 세션의 클라이언트(실행 중에는 client, 시험에서는 testClient). */
    private GeminiLiveClient activeClient() {
        GeminiLiveClient injected = testClient;
        return injected != null ? injected : client;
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
        // 1.0.6 — 동시통역은 언제나 내 귀(이어폰)로만 내보내므로 폰 스피커 강제를 받지 않는다.
        if (simultaneousMode) {
            on = false;
        }
        forceSpeaker = on;
        Prefs.setInterpForceSpeaker(this, on);
        AudioRouter activeRouter = router;
        if (activeRouter != null) {
            activeRouter.setForceSpeaker(on);
        }
        AudioEngine activeEngine = audio;
        if (activeEngine != null) {
            // 0.7.6 — 이어폰으로 대화 중이어도 강제를 켜면 commTrack 도 폰 스피커로 고정한다.
            activeEngine.setForceSpeaker(on);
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
        echoTail = false;
        main.removeCallbacks(releaseUplink);
        main.removeCallbacks(clearBargeInStatus);
        outputRouteLocked = false;
        routeForCounterpart = false;
        heardText.setLength(0);
        translatedText.setLength(0);
        lastTranslation = "";
        lastTranslationKorean = false;
        // 1.0.10 — 새 세션·모드 전환·세션 종료 때 메타 문구 필터 상태도 비운다.
        dropMetaHeldAudio();
        metaReplyGuard.reset();
        // 1.0.14 — 새 세션·종료 때 "사진 찍어 줘" 응답 잠금도 비운다.
        voicePhotoSaveSuppress = false;
        main.removeCallbacks(clearVoicePhotoSaveSuppress);
    }

    // ---- 0.9.6: 엉뚱한 모드 전환 차단 + 예전 클라이언트 콜백 무시 ----

    /** 0.9.6 — 최근 사용자 입력 자막을 비운다(새 세션·모드 전환·세션 종료 때). */
    void resetRecentTranscript() {
        synchronized (recentUserTranscript) {
            recentUserTranscript.setLength(0);
            recentUserTranscriptAt = 0L;
        }
    }

    /** 0.9.6 — 입력 자막 조각을 최근 자막 버퍼에 이어 붙인다(최대 400자, 20초 지난 것은 버림). */
    private void recordUserTranscript(String text) {
        if (text == null) {
            return;
        }
        String piece = text.trim();
        if (piece.isEmpty()) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        synchronized (recentUserTranscript) {
            if (recentUserTranscriptAt > 0
                    && (now - recentUserTranscriptAt > RECENT_TRANSCRIPT_MS
                    || now - recentUserTranscriptAt > RECENT_TRANSCRIPT_GAP_MS)) {
                // 0.9.15 — 오래 전 발화는 버린다. 조각 사이가 4초 넘게 벌어지면 새 발화로 본다.
                recentUserTranscript.setLength(0);
            }
            if (recentUserTranscript.length() > 0) {
                recentUserTranscript.append(' ');
            }
            recentUserTranscript.append(piece);
            if (recentUserTranscript.length() > 400) {
                recentUserTranscript.delete(0, recentUserTranscript.length() - 400);
            }
            recentUserTranscriptAt = now;
        }
    }

    /**
     * 0.9.6 — 모드 전환 도구 호출을 판단할 최근 사용자 입력 자막.
     * 아직 자막이 없었거나 20초 넘게 오래됐으면 null(판단 불가 — 막지 않는다).
     */
    String recentTranscriptForGuard() {
        long at;
        String text;
        synchronized (recentUserTranscript) {
            at = recentUserTranscriptAt;
            text = recentUserTranscript.toString().trim();
        }
        if (at <= 0 || text.isEmpty()) {
            return null;
        }
        if (SystemClock.elapsedRealtime() - at > RECENT_TRANSCRIPT_MS) {
            return null;
        }
        return text;
    }

    /** 0.9.6 — 사용자가 모드를 직접 바꾸라는 말이 들어 있을 수 있는 낱말들. */
    static final String[] MODE_SWITCH_KEYWORDS = {
            "통역", "운전", "자유", "일반", "라이브", "기본", "모드",
            "바꿔", "바꾸", "켜", "꺼", "돌아가", "전환",
            "interpreter", "translate", "translation", "mode", "drive", "free", "live"
    };

    // ---- 0.9.15: 말로 대화 종료 — 확정적 클라이언트 측 종료 판단 ----

    /** 0.9.15 — 공백·문장부호를 빼고 비교하는 명확한 종료 명령들. */
    static final String[] VOICE_END_COMMANDS = {
            "대화종료", "대화종료해", "대화종료해줘", "대화종료해줄래", "대화종료해주세요",
            "대화종료할래", "대화종료할게", "대화종료하자",
            "대화끝", "대화끝내", "대화끝내줘", "대화끝내자", "대화끝낼래", "대화끝낼게",
            "대화그만", "대화그만해", "대화그만해줘", "대화그만하자", "대화그만할게",
            "대화꺼", "대화꺼줘",
            "이제그만", "이제그만해", "이제그만하자", "이제그만할게",
            "그만할래", "종료해", "종료해줘", "종료해주세요", "종료할래", "종료할게",
            "끊어줘", "끊을래", "끝내줘", "끝낼래"
    };

    /** 0.9.15 — 종료 명령 앞에 있으면 종료를 막는 부정·의문 낱말들. */
    static final String[] VOICE_END_BLOCKERS = {
            "못", "왜", "어떻게", "어떡", "무슨", "뭐", "뭔", "무엇",
            "하지마", "하지말", "싫", "필요없", "궁금", "어느", "어디"
    };

    /**
     * 0.9.15 — 최근 입력 자막이 분명한 "대화 종료" 명령인지 판단하는 순수 함수.
     *
     * <ul>
     *   <li>마지막 문장/구절만 보고, 의문 표시({@code ?})가 있으면 거짓</li>
     *   <li>공백·문장부호를 정리한 뒤 명확한 종료 명령과 정확히 일치하거나, 그 명령으로 깔끔히 끝날 때만 참</li>
     *   <li>명령 앞에 {@code 안}·{@code 왜}·{@code 어떻게}·{@code 무슨}·{@code 뭐} 같은 부정·의문 문맥이 있으면 거짓</li>
     * </ul>
     * 예: "대화 종료"·"대화 종료해 줘"·"대화 끝내줘"·"이제 그만"·조각난 "대화"+"종료" → 참,
     * "대화 종료가 안 되는데"·"대화 종료 어떻게 해?"·"종료 버튼이 뭐야"·"오늘 날씨 어때" → 거짓.
     */
    static boolean isClearVoiceEndCommand(String transcript) {
        if (transcript == null) {
            return false;
        }
        String raw = transcript.trim();
        if (raw.isEmpty()) {
            return false;
        }
        // 앞선 잡담(질문 포함)이 섞여도 마지막 문장이 분명한 종료 명령이면 인정한다.
        String last = lastSentence(raw);
        if (last.indexOf('?') >= 0 || last.indexOf('？') >= 0) {
            return false;
        }
        String[] tokens = last.split("[\\s,，、]+");
        for (int k = 1; k <= tokens.length; k++) {
            StringBuilder joined = new StringBuilder();
            for (int i = tokens.length - k; i < tokens.length; i++) {
                joined.append(normalizeVoiceEndToken(tokens[i]));
            }
            String candidate = joined.toString();
            if (candidate.isEmpty() || !isVoiceEndCommand(candidate)) {
                continue;
            }
            if (hasVoiceEndBlocker(tokens, tokens.length - k)) {
                // "안 대화 종료"·"왜 대화 종료해" 처럼 부정·의문 문맥이 앞에 있으면 종료하지 않는다.
                continue;
            }
            return true;
        }
        return false;
    }

    /** 0.9.15 — 마지막 문장/구절(문장부호와 줄바꿈 뒤)만 꺼낸다. 꼬리 문장부호는 남겨 의문 표시를 본다. */
    private static String lastSentence(String raw) {
        int start = 0;
        for (int i = 0; i < raw.length() - 1; i++) {
            char c = raw.charAt(i);
            if (c == '.' || c == '!' || c == '?' || c == '。' || c == '！' || c == '？' || c == '\n') {
                int j = i + 1;
                while (j < raw.length() && Character.isWhitespace(raw.charAt(j))) {
                    j++;
                }
                if (j < raw.length()) {
                    start = j;
                }
            }
        }
        return raw.substring(start).trim();
    }

    /** 0.9.15 — 공백·문장부호를 빼고 소문자로 맞춘 비교용 낱말. */
    private static String normalizeVoiceEndToken(String token) {
        if (token == null) {
            return "";
        }
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < token.length(); i++) {
            char c = token.charAt(i);
            if (Character.isLetterOrDigit(c)) {
                out.append(Character.toLowerCase(c));
            }
        }
        return out.toString();
    }

    /** 0.9.15 — 정리한 낱말이 종료 명령(또는 공손한 "…요" 꼴)과 정확히 맞는지. */
    private static boolean isVoiceEndCommand(String candidate) {
        for (String command : VOICE_END_COMMANDS) {
            if (candidate.equals(command) || candidate.equals(command + "요")) {
                return true;
            }
        }
        return false;
    }

    /** 0.9.15 — 종료 명령 앞쪽 낱말들에 부정·의문 문맥이 있는지. */
    private static boolean hasVoiceEndBlocker(String[] tokens, int count) {
        for (int i = 0; i < count; i++) {
            String token = normalizeVoiceEndToken(tokens[i]);
            if (token.isEmpty()) {
                continue;
            }
            // "안" 은 낱말 그대로이거나 "안 되…"·"안 해…" 꼴일 때만 막는다("안녕" 같은 말은 통과).
            if (token.equals("안") || token.startsWith("안되") || token.startsWith("안돼")
                    || token.startsWith("안할") || token.startsWith("안해")
                    || token.startsWith("안끝") || token.startsWith("안종")) {
                return true;
            }
            for (String blocker : VOICE_END_BLOCKERS) {
                if (token.contains(blocker)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 0.9.6 — 자막에 모드 전환·화면 전환 의도 낱말이 하나라도 있는지. */
    static boolean hasModeSwitchIntent(String transcript) {
        if (transcript == null) {
            return false;
        }
        String lower = transcript.toLowerCase(Locale.ROOT);
        for (String keyword : MODE_SWITCH_KEYWORDS) {
            if (lower.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 0.9.6 — switch_mode / open_screen("interpreter") 를 거부해야 하는지.
     * 최근 사용자 자막이 비어 있지 않은데 모드 전환 낱말도 전혀 없으면 거부한다.
     * 자막이 없거나(null) 비어 있으면 판단할 수 없으므로 막지 않는다.
     */
    static boolean shouldRejectModeToolCall(String recentTranscript) {
        if (recentTranscript == null) {
            return false;
        }
        String trimmed = recentTranscript.trim();
        if (trimmed.isEmpty()) {
            return false;
        }
        return !hasModeSwitchIntent(trimmed);
    }

    /** 0.9.6 — 지금 도구 호출이 사용자 명령 없이 온 것인지. */
    private boolean rejectUnrequestedModeSwitch(String tool) {
        String transcript = recentTranscriptForGuard();
        if (!shouldRejectModeToolCall(transcript)) {
            return false;
        }
        Log.i(TAG, tool + " rejected: no explicit mode-switch request in recent transcript ("
                + shortenForLog(transcript) + ")");
        return true;
    }

    private static String shortenForLog(String text) {
        if (text == null) {
            return "";
        }
        return text.length() <= 60 ? text : text.substring(0, 60) + "…";
    }

    /**
     * 0.9.6 — 예전 클라이언트(모드 전환·재연결 뒤 닫힌 세션)의 늦은 콜백을 버리는 문지기.
     * 이 세대가 지금 세대일 때만 실제 liveListener 로 전달한다.
     */
    final class GatedListener implements GeminiLiveClient.Listener {
        private final int generation;

        GatedListener(int generation) {
            this.generation = generation;
        }

        private boolean active() {
            return generation == clientGeneration.get();
        }

        @Override
        public void onLiveState(String status) {
            if (active()) {
                liveListener.onLiveState(status);
            }
        }

        @Override
        public void onReady() {
            if (active()) {
                liveListener.onReady();
            }
        }

        @Override
        public void onModelAudio(byte[] pcm24k) {
            if (active()) {
                liveListener.onModelAudio(pcm24k);
            }
        }

        @Override
        public void onInputTranscript(String text) {
            if (active()) {
                liveListener.onInputTranscript(text);
            }
        }

        @Override
        public void onOutputTranscript(String text) {
            if (active()) {
                liveListener.onOutputTranscript(text);
            }
        }

        @Override
        public void onInterrupted() {
            if (active()) {
                liveListener.onInterrupted();
            }
        }

        @Override
        public void onTurnComplete() {
            if (active()) {
                liveListener.onTurnComplete();
            }
        }

        @Override
        public void onToolCall(String id, String name, String argsJson) {
            if (active()) {
                liveListener.onToolCall(id, name, argsJson);
            }
        }

        @Override
        public void onError(String message) {
            if (active()) {
                liveListener.onError(message);
            }
        }

        @Override
        public void onDisconnected() {
            if (active()) {
                liveListener.onDisconnected();
            }
        }

        @Override
        public void onDisconnected(String reason) {
            if (active()) {
                liveListener.onDisconnected(reason);
            }
        }
    }

    /** 0.9.6 시험용: 새 클라이언트 세대의 문지기를 만든다(실제 실행에서는 startSession·restartForPreset 이 쓴다). */
    GeminiLiveClient.Listener newGatedListenerForTest() {
        return new GatedListener(clientGeneration.incrementAndGet());
    }

    /** 0.9.6 시험용: 지금 세대 번호. */
    int clientGenerationForTest() {
        return clientGeneration.get();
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
        if (!simultaneousMode) {
            // 1.0.6 — 동시통역(듣기 전용)은 상대가 무엇을 말하든 항상 내 귀(한국어)로만 내보낸다.
            Boolean korean = LangDetect.isKoreanOrNull(heardText.toString());
            if (korean != null && !modelSpeaking) {
                // 내가 한국어로 말했으면 번역은 외국어 → 상대에게(폰 스피커)
                setRouteForCounterpart(korean);
            }
        }
        dispatchInterpreter(false);
    }

    /** 출력 자막 언어로 실제 번역문의 방향을 확인하고, 다르면 바로 바꾼다. */
    private void handleInterpreterOutput(String text) {
        translatedText.append(text);
        if (!simultaneousMode && !outputRouteLocked) {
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
        if (simultaneousMode || playbackMode) {
            // 1.0.6 — 동시통역(듣기 전용): 상대 말의 한국어 번역을 언제나 내 귀(통화 경로 =
            // 안경/블루투스 이어폰/유선 이어폰)로만 내보낸다. 상대용 폰 스피커 출력은 없다.
            // 1.0.7 — 동영상 소리 번역도 같은 규칙(이어폰/안경/폰 스피커로만).
            // 1.0.9 — 동영상 소리 번역의 OUTPUT_MEDIA 는 통역 상대방(폰 스피커 고정)이 아니라
            // startOutputOnly() 가 연 시스템 기본 미디어 출력(USAGE_MEDIA) 트랙이다(이어폰에서 동영상 소리와 믹싱).
            routeForCounterpart = false;
        }
        engine.setOutputRoute(outputRouteFor(playbackMode, simultaneousMode,
                forceSpeaker, routeForCounterpart));
        boolean speakerOut = !playbackMode && !simultaneousMode
                && (forceSpeaker || routeForCounterpart);
        // 0.7.2 — 통역 재생 중이거나, 실제로 다른 앱이 마이크를 쓰고 있을 때만 잠시 멈춘다.
        refreshUplinkMute();
        dispatchInterpreterRoute(speakerOut, routeDescription());
    }

    /**
     * 0.9.4 — 마이크 업링크(마이크 → Gemini)를 지금 잠가야 하는지 한 곳에서 정한다.
     * <ol>
     *   <li>소리가 <b>에코 위험 출력</b>으로 나가고(<b>폰 스피커</b>: 폰 경로 · 폰 스피커 강제 · 통역 상대용 미디어 출력,
     *       또는 <b>오픈이어 안경 스피커</b>: 라우팅됨) 모델이 말하는 중이거나 잔향 꼬리(약 1.1초, 0.9.10)가 남았을 때
     *       — 모든 모드 공통. 0.9.4: W630T 같은 오픈이어 안경은 다리 스피커가 안경 마이크 바로 옆이라
     *       제니 목소리가 마이크로 들어가 같은 문장을 반복하는 에코 루프를 만들기 때문에, 안경으로
     *       대화할 때도 모델 발화 중에는 업링크를 잠근다</li>
     *   <li>{@link AudioYieldGuard#isBusyNow()} 가 참일 때 — 실제 전화(벨·통화) 중이거나
     *       **다른 앱이 지금 마이크를 녹음**하고 있을 때만</li>
     * </ol>
     * 0.7.6 — 폰 경로에서 블루투스 이어폰(Buds 등)으로 소리가 나갈 때는 귀에 꽂은 이어폰 소리가
     * 폰 마이크로 잘 들어가지 않으므로 잠그지 않는다(풀듀플렉스 유지).
     * 0.9.11 — 그 판단은 풀듀플렉스 선택 설정({@link Prefs#fullDuplex})을 명시적으로 켰을 때만 쓴다.
     * 기본(false)은 출력 종류와 무관하게 모델 발화 중·재생 꼬리(echoTail)에 업링크를 무조건 잠근다.
     * W630T·AG66 오픈이어 안경은 SCO 없이 A2DP 로만 붙을 때가 있어 routedToGlasses=false +
     * bluetoothOutputActive=true 가 되는데, 0.9.4~0.9.10 은 이를 "이어폰 풀듀플렉스"로 보고 잠금을
     * 꺼 버려 안경 다리 스피커 소리가 안경 마이크로 그대로 들어갔다("나: 서로의 특별한" 반복).
     * 0.9.12 — 풀듀플렉스를 켜 두어도 지금 소리가 오픈이어 AI 안경(W630T·AG66·HeyCyan·EyeVue 등,
     * SCO 라우팅이든 A2DP 든)으로 나가면 자동으로 업링크를 잠근다(effectiveFullDuplex=false).
     * Galaxy Buds·AirPods 처럼 귀를 막는 이어폰은 풀듀플렉스가 유지된다.
     * 오디오 초점만 잃었다는 이유(다른 앱 알림·미디어 등)로는 절대 잠그지 않는다.
     * 모델 오디오 첫 조각·턴 종료 때 바로 이 함수를 부르고, 1초 진단 타이머도 다시 불러 상태를 맞춘다.
     */
    private void refreshUplinkMute() {
        AudioEngine engine = audio;
        if (engine == null) {
            return;
        }
        if (!uplinkMuteApplies(playbackMode)) {
            // 1.0.7 — 동영상 소리 번역은 내부 오디오만 쓰고(마이크 없음), excludeUid 로 우리 번역 음성도
            // 빠져 있어 에코 잠금이 필요 없다. 모델이 말하는 중에도 캡처 소리를 계속 흘려보낸다.
            engine.setUplinkMuted(false);
            return;
        }
        AudioRouter activeRouter = router;
        boolean routedToGlasses = activeRouter != null && activeRouter.isRoutedToGlasses();
        boolean bluetoothEarphones = engine.isBluetoothOutputActive();
        boolean wiredHeadset = engine.isWiredHeadsetActive();
        // 0.9.4 — 폰 스피커뿐 아니라 오픈이어 안경 스피커로 나갈 때도 모델 발화 중 업링크를 잠근다(에코 루프 수정).
        // 0.9.11 — 이 값은 풀듀플렉스를 명시적으로 켰을 때만 쓰인다(기본은 무조건 잠금).
        boolean echoRiskOut = MicDiagnostics.isEchoRiskOutput(
                routedToGlasses, forceSpeaker, interpreterMode && routeForCounterpart,
                bluetoothEarphones || (simultaneousMode && wiredHeadset));
        AudioYieldGuard guard = yieldGuard;
        boolean guardBusy = running && guard != null && guard.isBusyNow();
        // 0.9.12 — 지금 소리가 오픈이어 AI 안경으로 나가면 풀듀플렉스 설정과 무관하게 에코 잠금을 유지한다.
        // 1.0.6 — 안경으로 잠근 판단은 블루투스 출력이 실제로 안경을 가리킬 때만 한다
        // (유선 이어폰을 꿠었을 때는 안경이 나가지 않으므로 잠그지 않는다).
        boolean openEarGlassesActive = routedToGlasses
                || (bluetoothEarphones
                        && engine.isGlassesBluetoothOutput(
                                Prefs.glassesName(this), Prefs.glassesAddress(this)));
        // 1.0.6 — 🎧 이어폰 동시통역: 귀를 막는 이어폰(블루투스·유선)으로 들으면 모델이 말하는 중에도
        // 마이크를 계속 연다(풀듀플렉스 상시 수신). 폰 스피커·오픈이어 안경이면 기존 에코 잠금을 유지한다.
        int simulOut = SimulInterp.outputState(routedToGlasses, bluetoothEarphones,
                engine.bluetoothOutputLabel(), Prefs.glassesName(this), Prefs.glassesAddress(this),
                wiredHeadset);
        boolean fullDuplex = SimulInterp.fullDuplexOptIn(Prefs.fullDuplex(this),
                simultaneousMode, simulOut, openEarGlassesActive);
        engine.setUplinkMuted(MicDiagnostics.uplinkMuted(
                modelSpeaking, echoTail, echoRiskOut, guardBusy, fullDuplex));
    }

    /**
     * 0.7.5 — 모델 목소리가 끝났을 때를 기록한다. modelSpeaking 은 바로 false 로 돌리고,
     * 폰 스피커 잔향이 남지 않도록 echoTail 을 약 1.1초(0.9.10) 유지한 뒤 releaseUplink 가 풀어 준다.
     * 0.9.10 — releaseUplink 는 AudioEngine.isPlaybackActive() 가 참이면 250ms 마다 다시 확인해,
     * turnComplete 뒤에도 스피커에 남은 소리가 다 빠질 때까지 마이크를 잠가 둔다.
     */
    private void endModelSpeech() {
        boolean hadSpeech = modelSpeaking || echoTail;
        modelSpeaking = false;
        if (!hadSpeech) {
            return;
        }
        echoTail = true;
        main.removeCallbacks(releaseUplink);
        main.postDelayed(releaseUplink, MicDiagnostics.PHONE_ECHO_TAIL_MS);
        refreshUplinkMute();
    }

    private void emitMicDiag() {
        AudioEngine engine = audio;
        if (engine == null) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        boolean heard = engine.isHeardRecently(now, MicDiagnostics.HEARD_WINDOW_MS);
        if (heard) {
            sessionHeardVoice = true;
        }
        boolean muted = engine.isUplinkMuted();
        int state = MicDiagnostics.evaluate(muted, sessionReady, heard,
                now - sessionStartedAtMs, sessionHeardVoice);
        String text;
        switch (state) {
            case MicDiagnostics.STATE_MUTED:
                text = getString(R.string.mic_diag_muted, micMuteReason());
                break;
            case MicDiagnostics.STATE_LIVE:
                text = getString(R.string.mic_diag_live);
                break;
            case MicDiagnostics.STATE_SILENT:
                text = getString(R.string.mic_diag_silent);
                break;
            default:
                text = getString(sessionReady
                        ? R.string.mic_diag_starting : R.string.mic_diag_connecting);
                break;
        }
        dispatchMicDiag(text, engine.lastPeak());
    }

    private String micMuteReason() {
        AudioYieldGuard guard = yieldGuard;
        if (guard != null && guard.isBusyNow()) {
            return reasonText(lastYieldReason);
        }
        return getString(R.string.mic_diag_muted_playback);
    }

    private void dispatchMicDiag(final String text, final int level) {
        main.post(new Runnable() {
            @Override
            public void run() {
                for (Listener value : listeners) {
                    try {
                        value.onMicDiag(text, level);
                    } catch (Exception ignored) {
                    }
                }
            }
        });
    }

    private String routeDescription() {
        if (playbackMode) {
            // 1.0.7 — 📺 동영상 소리 번역: 번역 음성이 어디로 나가는지.
            AudioEngine activeEngine = audio;
            boolean bt = activeEngine != null && activeEngine.isBluetoothOutputActive();
            boolean wired = activeEngine != null && activeEngine.isWiredHeadsetActive();
            int state = SimulInterp.outputState(false, bt,
                    activeEngine == null ? "" : activeEngine.bluetoothOutputLabel(),
                    Prefs.glassesName(this), Prefs.glassesAddress(this), wired);
            if (state == SimulInterp.OUT_GLASSES) {
                return getString(R.string.playback_route_glasses);
            }
            if (state == SimulInterp.OUT_EARPHONES) {
                return getString(R.string.playback_route_earphones);
            }
            return getString(R.string.playback_route_speaker);
        }
        if (simultaneousMode) {
            // 1.0.6 — 🎧 이어폰 동시통역: 이어폰 연결 시 완전 동시수신, 아니면 안내 문구.
            AudioEngine activeEngine = audio;
            AudioRouter activeRouter = router;
            boolean routedToGlasses = activeRouter != null && activeRouter.isRoutedToGlasses();
            boolean bt = activeEngine != null && activeEngine.isBluetoothOutputActive();
            boolean wired = activeEngine != null && activeEngine.isWiredHeadsetActive();
            int state = SimulInterp.outputState(routedToGlasses, bt,
                    activeEngine == null ? "" : activeEngine.bluetoothOutputLabel(),
                    Prefs.glassesName(this), Prefs.glassesAddress(this), wired);
            if (state == SimulInterp.OUT_EARPHONES) {
                return getString(R.string.simul_route_earphones);
            }
            if (state == SimulInterp.OUT_GLASSES) {
                return getString(R.string.simul_route_glasses);
            }
            return getString(R.string.simul_route_connect);
        }
        if (forceSpeaker) {
            return getString(R.string.interp_route_forced);
        }
        if (routeForCounterpart) {
            return getString(R.string.interp_route_phone);
        }
        // 0.7.6 — 내 귀(한국어 번역)는 안경 → 블루투스 이어폰 → 폰 스피커 순.
        AudioRouter activeRouter = router;
        if (activeRouter != null && activeRouter.isRoutedToGlasses()) {
            return getString(R.string.interp_route_glasses);
        }
        AudioEngine activeEngine = audio;
        if (activeEngine != null && activeEngine.isBluetoothOutputActive()) {
            return getString(R.string.interp_route_earphones);
        }
        return getString(R.string.interp_route_phone_ear);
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

    /** 0.9.10 — 같은 AI 자막 줄에 이어 붙일 조각. */
    private void dispatchOutputTextContinuation(final String text) {
        main.post(new Runnable() {
            @Override
            public void run() {
                for (Listener value : listeners) {
                    try {
                        value.onOutputTextContinuation(text);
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
                boolean deferredResponse = false;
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
                    } else if ("take_photo".equals(name)) {
                        // 1.0.15 — 사진만 찍어 안경 메모리에 원본으로 둔다(저화질 BLE 썸네일 저장 안 함).
                        // 촬영이 끝난 뒤 실제 결과(대기 N장)로 도구 응답을 보낸다.
                        if (startVoicePhotoSave(id)) {
                            deferredResponse = true;
                        } else {
                            result = "busy";
                        }
                    } else if ("import_glasses_photos".equals(name)) {
                        // 1.0.15 — 안경 Wi-Fi로 원본 일괄 가져오기(끝나면 앱이 결과를 음성으로 알림).
                        if (startVoicePhotoImport()) {
                            result = "started: 안경 Wi-Fi로 사진 원본을 가져오는 중입니다. 결과는 끝나면 앱이 알려 줍니다. 사용자에게는 짧게 '가져오는 중이에요'라고만 말하세요.";
                        } else {
                            result = "busy";
                        }
                    } else if ("switch_mode".equals(name)) {
                        final int preset = presetForMode(args.optString("mode", ""));
                        if (preset < 0) {
                            result = "unknown_mode";
                        } else if (rejectUnrequestedModeSwitch("switch_mode")) {
                            // 0.9.6 — 최근 사용자 자막에 모드 전환 명령이 전혀 없으면 엉뚱한 전환이다.
                            // applyPreset 도 세션 재연결도 하지 않고 거부 결과만 돌려준다.
                            result = "rejected_no_user_request";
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
                            // 0.9.6 — 사용자가 직접 통역/화면 전환을 명령한 자막이 없으면 거부한다.
                            if (rejectUnrequestedModeSwitch("open_screen(interpreter)")) {
                                result = "rejected_no_user_request";
                            } else {
                                afterResponse = new Runnable() {
                                    @Override
                                    public void run() {
                                        applyPreset(1, true);
                                    }
                                };
                            }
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
                GeminiLiveClient active = activeClient();
                if (!deferredResponse && active != null) {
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
            GeminiLiveClient active = activeClient();
            return active != null && active.isReady();
        }

        @Override
        public boolean sendImage(byte[] jpeg, String question) {
            GeminiLiveClient active = activeClient();
            if (active == null || !active.sendImage(jpeg, question)) {
                return false;
            }
            // 1.0.11 — 대화 중에 물은 사진에도 응답 대기 워치독을 건다(무응답이면 REST 로 답한다).
            armPhotoReplyWatchdog(jpeg, question);
            return true;
        }
    };

    /** 1.0.11 시험용: 대화 중 사진 질문의 Live 전송 경로(실제 실행에서는 PhotoAsk.ask 가 liveSink 를 쓴다). */
    PhotoAsk.LiveSink liveSinkForTest() {
        return liveSink;
    }

    /**
     * 1.0.11 — 대화 중에 찍은 사진을 Live 세션에 넣은 뒤 응답 대기 워치독을 건다.
     * 6초 안에 Live 로부터 첫 응답(오디오·자막)이 시작되지 않으면 이미 찍어 둔 사진으로 REST 답변을 받는다.
     * (Live 가 사진을 놓쳐 사용자가 안경으로 다시 찍어야 했던 무응답을 막는다)
     */
    private void armPhotoReplyWatchdog(final byte[] jpeg, final String question) {
        final int sentSeq = liveReplySeq.get();
        final Runnable task = new Runnable() {
            @Override
            public void run() {
                if (photoReplyWatchdog != this) {
                    return;
                }
                photoReplyWatchdog = null;
                if (liveReplySeq.get() != sentSeq) {
                    return; // 그 사이 응답이 시작됐다.
                }
                if (!running) {
                    return;
                }
                Log.i(TAG, "no live reply to photo in " + PHOTO_REPLY_TIMEOUT_MS + "ms → REST fallback");
                PhotoLiveHandoff.Fallback rest = testHandoffFallback != null
                        ? testHandoffFallback : handoffFallback;
                rest.askRest(jpeg, question);
            }
        };
        cancelPhotoReplyWatchdog();
        photoReplyWatchdog = task;
        main.postDelayed(task, PHOTO_REPLY_TIMEOUT_MS);
    }

    private void cancelPhotoReplyWatchdog() {
        Runnable pending = photoReplyWatchdog;
        photoReplyWatchdog = null;
        if (pending != null) {
            main.removeCallbacks(pending);
        }
    }

    /**
     * 1.0.11 — Live 가 응답(오디오·자막)을 내보냈다.
     * 1) 사진을 보낸 뒤 첫 응답이면 PhotoLiveHandoff 의 응답 대기 워치독을 끄고 보관한 사진을 버린다.
     * 2) 대화 중 사진 질문 워치독이 같은 사진을 REST 로 되묻지 않게 표시를 올린다.
     */
    private void notePhotoLiveResponse() {
        liveReplySeq.incrementAndGet();
        PhotoLiveHandoff pendingPhoto = handoff;
        if (pendingPhoto != null && pendingPhoto.onLiveResponse() && handoff == pendingPhoto) {
            handoff = null;
        }
    }

    private final PhotoAsk.Ui photoUi = new PhotoAsk.Ui() {
        @Override
        public void onStage(int step, String text, int percent) {
            status(text, running);
            updateNotificationText(text);
            dispatchPhotoStage(step, text, percent);
        }

        @Override
        public void onAnswer(String text) {
            sessionText.appendLine("나", lastPhotoQuestion);
            sessionText.appendLine("AI", text);
            dispatchPhotoAnswer(text);
            updateNotificationText("사진 답변 도착");
        }

        @Override
        public void onError(String message) {
            notifyError(message);
        }
    };

    // ---- 1.0.15: "사진 찍어 줘" — 안경 메모리에 원본만 찰칵(저화질 BLE 썸네일 저장 안 함) ----

    /**
     * 1.0.15 — "사진 찍어 줘"·"사진 찍어"·"사진 한 장 찍어"·"찰칵" 같은 단순 촬영 명령을 받았을 때:
     * v1.0.13 의 안정적인 촬영 흐름(GlassesCamera.captureToGlassesMemory: 쿨다운·FreshGattState·CaptureRetry)으로
     * 0x41 화질·셔터 명령만 보내 안경 메모리에 원본을 찍게 한다. BLE 0xFD 썸네일(512×288, 21KB)은
     * 받지도 저장하지도 않는다.
     *
     * <p>성공하면 원본 대기 수(Prefs.pendingOriginalPhotos)를 +1 하고
     * 소리로는 "찰칵" 한 마디만, 상태 줄·대화 로그에는 "📸 안경에 원본 저장됨 (대기 N장 · \"사진 가져와\"로 받기)" 를
     * 짧게 알린다(1.0.16 — 말이 너무 길다는 요청으로 음성은 "찰칵"만).
     *
     * <p>이 명령을 들은 차례의 모델 응답(엉뚱한 해설·헛도구 호출)은 촬영이 끝날 때까지 버리고,
     * 촬영 중에는 GlassesCamera.BUSY·쿨다운이 물리 버튼 0x73 카운트도 막는다(같은 가드).
     *
     * @param toolCallId take_photo 도구 호출로 시작된 것이면 그 호출 id(아니면 null)
     * @return 촬영을 시작했으면 true
     */
    boolean startVoicePhotoSave(final String toolCallId) {
        if (GlassesCamera.isBusy()) {
            Log.i(TAG, "voice photo save ignored: camera busy");
            return false;
        }
        if (GlassesWifiImporter.isBusy()) {
            notifyError(getString(R.string.wifi_import_busy_photo));
            return false;
        }
        // 명령을 들은 차례의 모델 응답은 촬영이 끝날 때까지 버린다(엉뚱한 해설·헛도구 호출 방지).
        voicePhotoSaveSuppress = true;
        main.removeCallbacks(clearVoicePhotoSaveSuppress);
        main.postDelayed(clearVoicePhotoSaveSuppress, VOICE_PHOTO_SAVE_SUPPRESS_MAX_MS);

        String startText = getString(R.string.voice_photo_saving);
        status(startText, running);
        updateNotificationText(startText);
        dispatchPhotoStage(1, startText, 10);

        boolean started = GlassesCamera.captureToGlassesMemory(this, Prefs.photoQuality(this),
                new GlassesCamera.Stage() {
                    @Override
                    public void onStage(int step, String text, int percent) {
                        status(text, running);
                        updateNotificationText(text);
                        dispatchPhotoStage(step, text, percent);
                    }
                },
                new GlassesCamera.ShutterOnlyCallback() {
                    @Override
                    public void onDone(final boolean confirmed) {
                        finishVoicePhotoSave(confirmed, toolCallId);
                    }

                    @Override
                    public void onError(final String message) {
                        failVoicePhotoSave(message, toolCallId);
                    }
                });
        if (!started) {
            clearVoicePhotoSaveSuppression();
        }
        return started;
    }

    /** 1.0.14 — 모델 응답 잠금을 풀고 안전 타임아웃을 거둔다. */
    private void clearVoicePhotoSaveSuppression() {
        voicePhotoSaveSuppress = false;
        main.removeCallbacks(clearVoicePhotoSaveSuppress);
    }

    /**
     * 1.0.15 — "사진 찍어 줘" 촬영이 끝났다: 안경 메모리에 원본이 찍혔으니 대기 수를 +1 하고
     * 찰칵 안내만 짧게 알린다(갤러리 저장 없음).
     */
    private void finishVoicePhotoSave(final boolean confirmed, final String toolCallId) {
        final int pending = Prefs.addPendingOriginalPhoto(this);
        final String speech = VoicePhotoSave.snapSpeech();
        final String line = VoicePhotoSave.snapStatus(pending);
        Log.i(TAG, "voice photo snap: confirmed=" + confirmed + " · " + line);
        main.post(new Runnable() {
            @Override
            public void run() {
                clearVoicePhotoSaveSuppression();
                status(line, running);
                updateNotificationText(line);
                sessionText.appendLine("AI", line);
                dispatchPhotoAnswer(line);
                dispatchPhotoStage(4, line, 100);
                GeminiLiveClient active = activeClient();
                if (toolCallId != null && active != null) {
                    active.sendToolResponse(toolCallId, "take_photo",
                            "snapped: " + speech
                                    + ". 안경 메모리에 원본을 찍어 뒀고 폰 갤러리에는 아직 저장하지 않았습니다. "
                                    + "사용자에게는 정확히 \"" + speech + "\" 한 마디만 말하고 다른 말은 덧붙이지 마세요.");
                    return;
                }
                if (active != null && active.isReady()) {
                    active.sendText(VoicePhotoSave.confirmationPrompt(speech));
                } else {
                    PhotoAsk.speakText(speech);
                }
            }
        });
    }

    /** 1.0.15 — "사진 찍어 줘" 촬영 실패: 잠금을 풀고 오류를 알린다. */
    private void failVoicePhotoSave(final String reason, final String toolCallId) {
        final String message = VoicePhotoSave.errorMessage(reason);
        Log.w(TAG, "voice photo save failed: " + message);
        main.post(new Runnable() {
            @Override
            public void run() {
                clearVoicePhotoSaveSuppression();
                notifyError(message);
                GeminiLiveClient active = activeClient();
                if (toolCallId != null && active != null) {
                    active.sendToolResponse(toolCallId, "take_photo", "failed: " + message);
                }
            }
        });
    }

    // ---- 1.0.15: "사진 가져와" — 안경 Wi-Fi로 원본 일괄 가져오기(GlassesWifiImporter 재사용) ----

    /**
     * 1.0.15 — 대화 중 "사진 가져와"·"원본 가져와"·"안경 사진 가져와" 같은 명령을 받았을 때
     * 메인 화면 [📶 안경 사진 가져오기] 버튼과 같은 GlassesWifiImporter 경로로 안경 Wi-Fi 핫스팟에
     * 붙어 원본(600KB+)을 Pictures/AirVoiceAI 에 일괄 저장한다. 설정 "가져온 뒤 안경 메모리 비우기"가
     * 켜져 있으면 GlassesWifiImporter 가 모두 저장된 뒤 안경 메모리를 비운다.
     *
     * <p>끝나면 성공/실패 장수와 메모리 비우기 여부를 상태 줄·대화 로그·음성(Live sendText, 미준비 시
     * TTS)으로 짧게 알리고, 성공 시 원본 대기 수를 0 으로 돌린다.
     *
     * @return 가져오기를 시작했으면 true(이미 하고 있거나 사진 촬영 중이면 false)
     */
    boolean startVoicePhotoImport() {
        if (GlassesCamera.isBusy()) {
            notifyError(getString(R.string.wifi_import_busy_photo));
            return false;
        }
        if (GlassesWifiImporter.isBusy()) {
            Log.i(TAG, "voice photo import ignored: importer busy");
            return false;
        }
        String name = Prefs.glassesName(this);
        String address = Prefs.glassesAddress(this);
        if ((address == null || address.isEmpty()) && (name == null || name.isEmpty())) {
            notifyError(getString(R.string.wifi_import_no_glasses));
            return false;
        }
        final String startText = VoicePhotoImport.START_STATUS;
        status(startText, running);
        if (running) {
            updateNotificationText(startText);
        }
        dispatchPhotoStage(1, startText, 10);
        boolean started = GlassesWifiImporter.start(this, new GlassesWifiImporter.Listener() {
            @Override
            public void onStage(final String text, final int percent) {
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        status(text, running);
                        if (running) {
                            updateNotificationText(text);
                        }
                        dispatchPhotoStage(2, text, percent);
                    }
                });
            }

            @Override
            public void onDone(int saved, int failed, int skipped, String message) {
                finishVoicePhotoImport(saved, failed, skipped, message);
            }

            @Override
            public void onError(String message) {
                failVoicePhotoImport(message);
            }
        });
        if (!started) {
            Log.i(TAG, "voice photo import not started");
        }
        return started;
    }

    /** 1.0.15 — 음성 원본 가져오기 완료: 대기 수를 맞추고 결과를 짧게 알린다. */
    private void finishVoicePhotoImport(final int saved, final int failed, final int skipped,
                                        final String message) {
        // 성공(실패 0)이면 대기 수를 0으로, 일부 실패면 저장한 장수만큼 줄인다.
        if (failed == 0) {
            Prefs.setPendingOriginalPhotos(this, 0);
        } else if (saved > 0) {
            Prefs.setPendingOriginalPhotos(this,
                    Math.max(0, Prefs.pendingOriginalPhotos(this) - saved));
        }
        final String speech = VoicePhotoImport.doneSpeech(saved, failed, skipped, message);
        final String line = VoicePhotoImport.statusLine(message);
        Log.i(TAG, "voice photo import done: saved=" + saved + " failed=" + failed
                + " skipped=" + skipped + " · " + line);
        main.post(new Runnable() {
            @Override
            public void run() {
                status(line, running);
                if (running) {
                    updateNotificationText(line);
                }
                sessionText.appendLine("AI", line);
                dispatchPhotoAnswer(line);
                dispatchPhotoStage(4, line, 100);
                announceVoiceImport(speech);
            }
        });
    }

    /** 1.0.15 — 음성 원본 가져오기 실패: 상태 줄·대화 로그·음성으로 알린다. */
    private void failVoicePhotoImport(final String message) {
        final String speech = VoicePhotoImport.errorSpeech(message);
        final String line = VoicePhotoImport.statusLine(speech);
        Log.w(TAG, "voice photo import failed: " + line);
        main.post(new Runnable() {
            @Override
            public void run() {
                notifyError(speech);
                status(line, running);
                if (running) {
                    updateNotificationText(line);
                }
                sessionText.appendLine("AI", line);
                dispatchPhotoStage(4, line, 100);
                announceVoiceImport(speech);
            }
        });
    }

    /** 1.0.15 — 가져오기 결과를 Live 가 준비돼 있으면 짧게 말하게 하고, 아니면 TTS 로 읽는다. */
    private void announceVoiceImport(String speech) {
        GeminiLiveClient active = activeClient();
        if (active != null && active.isReady()) {
            active.sendText(VoicePhotoImport.confirmationPrompt(speech));
        } else {
            PhotoAsk.speakText(speech);
        }
    }

    // ---- 0.8.8: 대기 중 [📸 찍어서 물어보기] → Gemini Live 대화 이어 가기 ----

    /**
     * 대화가 꺼져 있을 때 사진을 찍어 Gemini Live 대화를 열고, 준비되면 사진과 질문을 넣는다.
     * 사진을 먼저 다 찍은 뒤에 Live(안경 통화 SCO·마이크)를 열어 사진 전송과 얽히지 않게 한다.
     * Live 가 준비되지 못하면 {@link PhotoLiveHandoff} 가 REST 답변으로 폴백한다.
     */
    private void startPhotoLiveAsk(String question) {
        final String ask = (question == null || question.trim().isEmpty())
                ? PhotoAsk.DEFAULT_QUESTION : question.trim();
        if (ApiModePrefs.activeKey(this).isEmpty()) {
            notifyError(getString(R.string.session_no_key));
            shutDownQuietly();
            return;
        }
        if (GlassesCamera.isBusy()) {
            notifyError(PhotoLiveHandoff.BUSY_MESSAGE);
            shutDownQuietly();
            return;
        }
        status(getString(R.string.photo_live_prepare), false);
        PhotoLiveHandoff created = new PhotoLiveHandoff(
                ask,
                testHandoffCapture != null ? testHandoffCapture : handoffCapture,
                testHandoffLive != null ? testHandoffLive : handoffLive,
                testHandoffFallback != null ? testHandoffFallback : handoffFallback,
                handoffTimer,
                handoffUi,
                testHandoffTimeoutMs > 0 ? testHandoffTimeoutMs
                        : PhotoLiveHandoff.DEFAULT_READY_TIMEOUT_MS,
                testHandoffResponseTimeoutMs > 0 ? testHandoffResponseTimeoutMs
                        : PhotoLiveHandoff.DEFAULT_RESPONSE_TIMEOUT_MS);
        handoff = created;
        if (!created.start()) {
            if (handoff == created) {
                handoff = null;
            }
            if (!running) {
                shutDownQuietly();
            }
        }
    }

    private void runOnMain(Runnable task) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            task.run();
        } else {
            main.post(task);
        }
    }

    /** 안경 카메라 촬영(1~3단계, 갤러리 저장 포함)을 PhotoLiveHandoff 에 연결한다. */
    private final PhotoLiveHandoff.Capture handoffCapture = new PhotoLiveHandoff.Capture() {
        @Override
        public boolean start(final PhotoLiveHandoff.Capture.Callback callback) {
            return PhotoAsk.capture(LiveSessionService.this, photoUi, new PhotoAsk.PhotoReady() {
                @Override
                public void onPhoto(final byte[] jpeg) {
                    runOnMain(new Runnable() {
                        @Override
                        public void run() {
                            callback.onPhoto(jpeg);
                        }
                    });
                }

                @Override
                public void onError(final String message) {
                    runOnMain(new Runnable() {
                        @Override
                        public void run() {
                            callback.onError(message);
                        }
                    });
                }
            });
        }
    };

    /** Gemini Live 세션 시작·사진 전송·정리를 PhotoLiveHandoff 에 연결한다. */
    private final PhotoLiveHandoff.Live handoffLive = new PhotoLiveHandoff.Live() {
        @Override
        public boolean start() {
            if (!running) {
                startSession(Prefs.routeGlasses(LiveSessionService.this));
            }
            return running && client != null;
        }

        @Override
        public boolean sendImage(byte[] jpeg, String question) {
            GeminiLiveClient active = client;
            if (active == null || !active.isReady() || !active.sendImage(jpeg, question)) {
                return false;
            }
            // 사진을 대화에 넣었다: 이제부터는 이어서 말로 묻는 대화다.
            photoLiveNoticePending = true;
            // 1.0.11 — handoff 는 여기서 비우지 않는다. 응답 대기 워치독(6초)이 돌고 있고,
            // 첫 응답이 시작되면 notePhotoLiveResponse(), 무응답이면 REST 폴백이 handoff 를 정리한다.
            return true;
        }

        @Override
        public boolean isReady() {
            GeminiLiveClient active = client;
            return active != null && active.isReady();
        }

        @Override
        public void stop() {
            // 1.0.11 — 라이브 세션을 정리하며 폴백한다: 사진 답 이후의 "이어서 말로" 안내는 취소한다.
            photoLiveNoticePending = false;
            handoff = null;
            if (running) {
                stopSession(true);
            }
        }
    };

    /** Live 연결이 안 됐을 때 찍어 둔 사진을 REST 로 묻는 폴백. */
    private final PhotoLiveHandoff.Fallback handoffFallback = new PhotoLiveHandoff.Fallback() {
        @Override
        public void askRest(byte[] jpeg, String question) {
            PhotoAsk.askRest(LiveSessionService.this, jpeg, question, photoUi);
        }
    };

    /** PhotoLiveHandoff 용 타이머(메인 Handler). */
    private final PhotoLiveHandoff.Timer handoffTimer = new PhotoLiveHandoff.Timer() {
        @Override
        public void schedule(Runnable task, long delayMs) {
            main.postDelayed(task, delayMs);
        }

        @Override
        public void cancel(Runnable task) {
            main.removeCallbacks(task);
        }
    };

    /**
     * 사진→라이브 전환의 진행 표시. 1~3단계(촬영)는 상태 줄과 알림도 함께 바꾸고,
     * 4단계(라이브 연결·전송·폴백)는 사진 진행 줄·알림만 바꿔 Live 상태 문구를 가리지 않는다.
     */
    private final PhotoLiveHandoff.Ui handoffUi = new PhotoLiveHandoff.Ui() {
        @Override
        public void onStage(int step, String text, int percent) {
            if (step >= 4) {
                dispatchPhotoStage(step, text, percent);
                if (running) {
                    updateNotificationText(text);
                }
            } else {
                photoUi.onStage(step, text, percent);
            }
        }

        @Override
        public void onError(String message) {
            photoUi.onError(message);
        }
    };

    private void updateNotificationText(final String text) {
        try {
            NotificationManager manager =
                    (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (manager != null && running) {
                manager.notify(NOTIFICATION_ID, liveNotification(text));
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
        stopSession(false);
    }

    /**
     * @param keepHandoff true 면 사진→라이브 전환 객체를 취소하지 않는다.
     *                    (전환 자신이 실패를 처리해 폴백으로 넘어가는 중이거나, 세션 시작이 실패한 직후)
     */
    /**
     * 1.0.7 — 지금 돌고 있는 세션 자원(클라이언트·오디오·라우터·내부 오디오 캡처)을 조용히 놓는다.
     * 서비스는 유지하므로 호출어 대기 재개·알림 정리는 부르는 쪽(stopSession)이 한다.
     */
    private void releaseRunningSession(boolean cancelHandoff) {
        PhotoLiveHandoff pendingPhoto = handoff;
        if (cancelHandoff) {
            handoff = null;
            if (pendingPhoto != null) {
                pendingPhoto.cancel();
            }
        }
        photoLiveNoticePending = false;
        sessionReady = false;
        // 1.0.11 — 세션이 끝나면 대화 중 사진 질문의 응답 대기 워치독도 끄고, 늦은 응답을 무시한다.
        cancelPhotoReplyWatchdog();
        liveReplySeq.incrementAndGet();
        main.removeCallbacks(micDiagTick);
        AudioYieldGuard guard = yieldGuard;
        if (guard != null) {
            guard.setSessionActive(false);
        }
        main.removeCallbacks(stopForContention);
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
        // 1.0.7 — 동영상 소리 번역이면 캡처와 MediaProjection 도 놓고 화면에 꺼짐을 알린다.
        stopPlaybackCapture();
        if (speakerTts != null) {
            speakerTts.stop();
        }
        main.removeCallbacks(releaseUplink);
        main.removeCallbacks(clearBargeInStatus);
        main.removeCallbacks(forceEnd);
        pendingEnd = false;
        pendingModeNotice = null;
        // 0.9.6 — 닫은 뒤 예전 클라이언트 콜백이 세션을 다시 건드리지 못하게 막는다.
        clientGeneration.incrementAndGet();
        resetRecentTranscript();
        interpreterMode = false;
        resetInterpreterState();
    }

    private void stopSession(boolean keepHandoff) {
        final boolean wasPlayback = playbackMode;
        running = false;
        releaseRunningSession(!keepHandoff);
        if (Prefs.phoneCamera(this)) {
            // 대화가 끝나면 폰 카메라는 자동으로 끈다(배터리·API 한도).
            Prefs.setPhoneCamera(this, false);
            dispatchPhoneCameraChanged(false);
        }
        // 0.7.2 — 연결 실패 등으로 멈추면 그 원인을 상태 줄에 남긴다(대기 중으로 덮지 않는다).
        String finalStatus = pendingStopStatus;
        pendingStopStatus = null;
        status(finalStatus != null ? finalStatus : "대기 중", false);
        saveNote(wasPlayback ? getString(R.string.playback_mode_name) : presetName());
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
        saveNote(presetName());
    }

    private void saveNote(String name) {
        String text = sessionText.text();
        sessionText.clear();
        if (text.trim().isEmpty()) {
            return;
        }
        NoteStore.save(this, name, text);
    }

    private void status(String text, boolean isRunning) {
        lastStatus = text;
        dispatchSession(text, isRunning);
    }

    /** 알림까지 함께 내리고 서비스를 끝낸다(대화를 시작조차 못 한 경우). */
    private void shutDownQuietly() {
        running = false;
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    // ---- 0.7.1: 다른 앱에 마이크를 양보 ----

    /** 다른 앱이 마이크를 쓰기 시작했다는 신호. */
    private final AudioYieldGuard.Listener yieldListener = new AudioYieldGuard.Listener() {
        @Override
        public void onYield(int reason) {
            lastYieldReason = reason;
            if (running) {
                // 대화 중: 실제로 다른 앱이 마이크를 쓰거나 전화 중일 때만 업링크를 잠시 멈춘다.
                refreshUplinkMute();
                AudioEngine engine = audio;
                if (engine != null && engine.isUplinkMuted()) {
                    status(getString(R.string.yield_session_status, reasonText(reason)), true);
                }
                main.removeCallbacks(stopForContention);
                main.postDelayed(stopForContention, CONTENTION_STOP_MS);
                return;
            }
            wakeYielded = true;
            if (wakeListening) {
                pauseWakeForYield(reason);
                return;
            }
            // 아직 듣기 전이거나 이미 놓았다 — 화면·알림 문구만 맞춘다.
            wakeStatus = getString(R.string.wake_yield_status, reasonText(reason));
            dispatchWake(false, wakeStatus);
            if (Prefs.wakeWord(LiveSessionService.this)) {
                showWakeForeground(wakeStatus);
            }
        }

        @Override
        public void onFree() {
            if (running) {
                main.removeCallbacks(stopForContention);
                // 0.7.2 — 상대가 끝났으니 실제 상태를 다시 보고 잠금을 풀어 준다.
                refreshUplinkMute();
                status(getString(R.string.live_back_status), true);
                return;
            }
            if (!wakeYielded) {
                return;
            }
            wakeYielded = false;
            if (Prefs.wakeWord(LiveSessionService.this) && !wakeListening) {
                // 다른 앱의 통화/녹음이 끝났다 — 조용히 다시 듣는다.
                Log.i(TAG, "wake standby resumed after other app released the mic");
                startWakeListening();
            }
        }

        @Override
        public void onFocusLost(int reason) {
            // 0.7.2 — 0.7.1 에서는 초점을 잃으면 무조건 uplinkMuted=true 로 잠갔고 초점이
            // 다시 오지 않으면 영구 음소거됐다(대화 중인데 반응 없음). 이제 초점 상실은
            // "진짜 통화·다른 앱 녹음 중"({@link AudioYieldGuard#isBusyNow})일 때만 반영하고,
            // 1초 진단 타이머가 주기적으로 다시 확인해 상대가 끝나면 자동으로 푼다.
            lastYieldReason = reason;
            if (!running) {
                return;
            }
            refreshUplinkMute();
            AudioEngine engine = audio;
            if (engine != null && engine.isUplinkMuted()) {
                status(getString(R.string.yield_session_status, reasonText(reason)), true);
            }
        }

        @Override
        public void onFocusGained() {
            if (!running) {
                return;
            }
            refreshUplinkMute();
        }
    };

    /** 대화 중 다른 앱이 마이크를 계속 쓰면 대화를 멈추고 마이크를 완전히 놓는다. */
    private final Runnable stopForContention = new Runnable() {
        @Override
        public void run() {
            if (!running) {
                return;
            }
            AudioYieldGuard guard = yieldGuard;
            if (guard == null || !guard.isBusyNow()) {
                return;
            }
            Log.i(TAG, "session stopped: other app still holds the mic");
            notifyError(getString(R.string.session_yielded_stop));
            stopSession();
        }
    };

    // ---- 0.7.1: [⏻ 앱 완전 종료] ----

    /**
     * 앱 완전 종료. 대화·호출어·카메라를 모두 끄고 마이크와 오디오를 놓은 뒤,
     * 모든 화면과 알림을 닫고 서비스(필요하면 프로세스까지)를 끝낸다.
     */
    void fullExit() {
        Log.i(TAG, "full exit requested");
        // 1) 다시 혼자 켜지지 않게 설정부터 꺼 둔다(재부팅·재개 포함).
        Prefs.setWakeWord(this, false);
        Prefs.setPhoneCamera(this, false);
        // 2) 호출어 엔진 정지 + 마이크 해제(동기), 대화·카메라·라우터 정지.
        skipWakeRearm = true;
        wakeYielded = false;
        stopWakeListening(true);
        stopSession();
        // 3) 오디오 상태(통화 모드·SCO·오디오 초점) 완전 복구.
        releaseAudioCompletely();
        // 4) 열려 있는 모든 화면을 닫는다.
        AppExit.finishAll();
        // 5) 알림을 내리고 서비스를 끝낸다.
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE);
        stopSelf();
        // 6) 프로세스까지 끝내 백그라운드에 아무것도 남기지 않는다.
        if (exitKillsProcess) {
            main.postDelayed(killProcess, 400L);
        }
    }

    private final Runnable killProcess = new Runnable() {
        @Override
        public void run() {
            Log.i(TAG, "full exit: finishing process " + Process.myPid());
            Process.killProcess(Process.myPid());
        }
    };

    /** 통화 모드·블루투스 SCO·오디오 초점을 모두 원래대로 돌린다. */
    private void releaseAudioCompletely() {
        AudioYieldGuard guard = yieldGuard;
        if (guard != null) {
            guard.setSessionActive(false);
            guard.abandonSessionFocus();
        }
        AudioRouter.forceReset(this);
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

    // ---- 1.0.10: 번역 모드 메타/침묵 문구 이중 차단 ----

    /** 1.0.10 — 이어폰 동시통역·동영상 소리 번역에서만 메타 문구 필터를 쓴다(대면 통역·자유 대화는 그대로). */
    private boolean metaReplyGuardActive() {
        return simultaneousMode || playbackMode;
    }

    /** 1.0.10 — 모델 오디오 조각을 실제로 재생한다(기존 onModelAudio 본문). */
    private void playModelAudio(byte[] pcm24k) {
        AudioEngine active = audio;
        if (active == null) {
            return;
        }
        if (!modelSpeaking) {
            // 0.7.5 — 자유 대화·통역·운전 모든 모드에서 모델 목소리가 시작되면 표시한다.
            // 폰 스피커 경로면 첫 조각을 재생하기 전에 마이크 업링크부터 잠가,
            // 제니 목소리가 마이크로 되돌아가 사용자 말 끊기(interrupted)를 만들지 않게 한다.
            modelSpeaking = true;
            echoTail = false;
            main.removeCallbacks(releaseUplink);
            if (interpreterMode) {
                // 번역은 출력 방향을 먼저 확정한 뒤 재생한다(상대용이면 폰 스피커).
                applyOutputRoute();
            } else {
                refreshUplinkMute();
            }
        }
        active.play(pcm24k);
    }

    /** 1.0.10 — 모델 출력 자막 한 조각을 화면·노트·통역문에 반영한다(기존 onOutputTranscript 본문). */
    private void dispatchModelOutput(String text) {
        // 0.9.10 — 한 차례 안에서 이어지는 자막 조각은 같은 "AI: " 줄에 합친다.
        boolean newLine = sessionText.appendOutput(text);
        if (newLine) {
            dispatchOutputText(text);
        } else {
            dispatchOutputTextContinuation(text);
        }
        if (photoLiveNoticePending) {
            // 0.8.8 — 사진 답이 나온 뒤에는 "이어서 말로 물어보세요" 안내로 바꿔 준다.
            photoLiveNoticePending = false;
            dispatchPhotoStage(4, PhotoLiveHandoff.STAGE_CHAT, 100);
        }
        if (interpreterMode) {
            handleInterpreterOutput(text);
        }
    }

    /** 1.0.10 — 판단이 보류된 동안 모델 오디오 조각을 잠시 쌓아 둔다. */
    private void holdMetaAudio(byte[] pcm24k) {
        if (pcm24k == null || pcm24k.length == 0) {
            return;
        }
        synchronized (metaHeldAudioLock) {
            metaHeldAudio.add(pcm24k);
        }
    }

    /** 1.0.10 — 보류했던 오디오를 순서대로 재생한다(정상 번역으로 확정됐거나 차례가 끝났을 때). */
    private void flushMetaHeldAudio() {
        java.util.List<byte[]> held;
        synchronized (metaHeldAudioLock) {
            if (metaHeldAudio.isEmpty()) {
                return;
            }
            held = new java.util.ArrayList<>(metaHeldAudio);
            metaHeldAudio.clear();
        }
        for (byte[] pcm : held) {
            playModelAudio(pcm);
        }
    }

    /** 1.0.10 — 보류했던 오디오를 버린다(메타 문구로 확정·차례 끊김·세션 초기화). */
    private void dropMetaHeldAudio() {
        synchronized (metaHeldAudioLock) {
            metaHeldAudio.clear();
        }
    }

    final GeminiLiveClient.Listener liveListener = new GeminiLiveClient.Listener() {
        @Override
        public void onLiveState(String text) {
            status(text, running);
        }

        @Override
        public void onReady() {
            sessionReady = true;
            status("대화 중", true);
            if (playbackMode) {
                // 1.0.7 — 동영상 소리 번역 준비 완료.
                // 1.0.9 — 번역 워치독의 마지막 모델 반응 시각을 여기서부터 센다(진단 표시도 함께).
                playbackLastModelAtMs = SystemClock.elapsedRealtime();
                String base = getString(playbackSilentStuck
                        ? R.string.playback_silent_warning : R.string.playback_status_running);
                String readyText = playbackDisplayText(base);
                status(readyText, true);
                updateNotificationText(base);
                dispatchPlaybackState(true, playbackSilentStuck, readyText);
            }
            // 0.8.8 — 사진을 기다리던 전환이 있으면 준비된 이 대화에 사진과 질문을 넣는다.
            // 1.0.11 — 사진을 보낸 뒤에도 잠시(기본 6초) 전환 객체를 남겨 둔다. 그 안에 Live 가
            // 첫 응답을 시작하지 않으면 보관한 사진으로 REST 폴백해야 하기 때문이다
            // (응답이 시작되면 notePhotoLiveResponse() 가 전환을 끝내고 handoff 를 비운다).
            final PhotoLiveHandoff pendingPhoto = handoff;
            if (pendingPhoto != null && pendingPhoto.isConnecting()) {
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        pendingPhoto.onLiveReady();
                        if (pendingPhoto.state() == PhotoLiveHandoff.State.SENT) {
                            photoLiveNoticePending = true;
                        }
                    }
                });
            }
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
            // 1.0.14 — "사진 찍어 줘" 명령을 처리하는 동안의 모델 응답(엉뚱한 해설)은 버린다.
            if (voicePhotoSaveSuppress) {
                return;
            }
            notePhotoLiveResponse();
            if (playbackMode) {
                // 1.0.9 — 번역 반응이 왔다: 워치독 타이머·재연결 횟수를 초기화한다.
                playbackLastModelAtMs = SystemClock.elapsedRealtime();
                playbackWatchdogReconnects = 0;
            }
            // 1.0.10 — 번역 모드에서는 이번 차례가 메타/침묵 문구인지 확정될 때까지 오디오를 잠깐 보류한다.
            if (metaReplyGuardActive()) {
                MetaReplyGuard.AudioStep step = metaReplyGuard.onAudio(
                        pcm24k == null ? 0 : pcm24k.length);
                if (step.action == MetaReplyGuard.AUDIO_DROP) {
                    dropMetaHeldAudio();
                    return;
                }
                if (step.action == MetaReplyGuard.AUDIO_HOLD) {
                    holdMetaAudio(pcm24k);
                    return;
                }
                flushMetaHeldAudio();
                if (step.textToEmit != null) {
                    dispatchModelOutput(step.textToEmit);
                }
            }
            playModelAudio(pcm24k);
        }

        @Override
        public void onInputTranscript(String text) {
            // 0.9.6 — 모드 전환 도구 호출이 정말 사용자 명령인지 대조하려고 최근 입력 자막을 기억한다.
            recordUserTranscript(text);
            // 0.9.15 — "대화 종료"처럼 분명한 종료 명령이면 Gemini 가 end_session 도구를 부르지 않아도
            // 클라이언트가 확정적으로 대화를 마무리한다(질문·부정 문맥은 isClearVoiceEndCommand 가 거른다).
            // 1.0.7 — 동영상 소리 번역에서는 영상 속 대사로 대화가 끝나지 않게 이 판단을 건너뛴다.
            if (!playbackMode && isClearVoiceEndCommand(recentTranscriptForGuard())) {
                finishByVoice();
            }
            // 1.0.14 — "사진 찍어 줘" 같은 단순 촬영·저장 명령이면 AI 해설 없이 안경으로 1장 찍어 저장한다.
            // 동영상 소리 번역·통역에서는 상대 대사를 명령으로 오인하지 않게 거르고,
            // 사진 내용을 묻는 말("사진이 뭐야", "찍어서 알려줘")은 기존 AI 사진 질문 흐름을 유지한다.
            if (!playbackMode && !interpreterMode && !simultaneousMode
                    && Prefs.voiceCommands(LiveSessionService.this)
                    && (VoicePhotoSave.isSimplePhotoSaveCommand(text)
                    || VoicePhotoSave.isSimplePhotoSaveCommand(recentTranscriptForGuard()))) {
                startVoicePhotoSave(null);
            }
            // 1.0.15 — "사진 가져와" 같은 원본 일괄 가져오기 명령이면 안경 Wi-Fi 가져오기를 시작한다.
            // 묻기·찍기·지우기("사진 보여줘"·"사진 찍어"·"사진 지워")는 VoicePhotoImport 가 거른다.
            if (!playbackMode && !interpreterMode && !simultaneousMode
                    && Prefs.voiceCommands(LiveSessionService.this)
                    && (VoicePhotoImport.isPhotoImportCommand(text)
                    || VoicePhotoImport.isPhotoImportCommand(recentTranscriptForGuard()))) {
                startVoicePhotoImport();
            }
            // 0.9.10 — 사용자 발화가 시작되면 열려 있던 AI 줄은 닫는다(다음 AI 출력은 새 "AI: " 줄).
            sessionText.appendLine("나", text);
            dispatchInputText(text);
            if (interpreterMode) {
                handleInterpreterInput(text);
            }
        }

        @Override
        public void onOutputTranscript(String text) {
            // 1.0.14 — "사진 찍어 줘" 명령을 처리하는 동안의 모델 응답(엉뚱한 해설)은 버린다.
            if (voicePhotoSaveSuppress) {
                return;
            }
            notePhotoLiveResponse();
            if (playbackMode) {
                // 1.0.9 — 번역 자막이 왔으니 워치독 타이머·재연결 횟수를 초기화한다.
                playbackLastModelAtMs = SystemClock.elapsedRealtime();
                playbackWatchdogReconnects = 0;
            }
            // 1.0.10 — 번역 모드에서는 메타/침묵 문구(예: "아무 말도 하지 않습니다.")를 자막·통역문으로 내보내지 않는다.
            if (metaReplyGuardActive()) {
                MetaReplyGuard.TextStep step = metaReplyGuard.onTranscript(text);
                if (step.action == MetaReplyGuard.TEXT_SUPPRESS) {
                    dropMetaHeldAudio();
                    Log.i(TAG, "meta silence reply suppressed: " + shortenForLog(text));
                    return;
                }
                if (step.action == MetaReplyGuard.TEXT_HOLD) {
                    return;
                }
                flushMetaHeldAudio();
                dispatchModelOutput(step.text);
                return;
            }
            dispatchModelOutput(text);
        }

        @Override
        public void onInterrupted() {
            if (metaReplyGuardActive()) {
                // 1.0.10 — 끊긴 차례의 보류 자막·오디오는 버리고 다음 차례를 새로 시작한다.
                dropMetaHeldAudio();
                metaReplyGuard.reset();
            }
            AudioEngine active = audio;
            if (active != null) {
                active.interruptPlayback();
            }
            // 0.7.5 — 모든 모드에서 모델 발화를 끝처리하고 잔향 꼬리 뒤에 업링크를 연다.
            endModelSpeech();
            // 0.9.10 — 끊긴 차례의 AI 자막 줄을 닫는다(다음 AI 출력은 새 줄).
            sessionText.endOutput();
            if (interpreterMode) {
                // 말이 끊긴 경우에도 다음 말은 새 차례로 잡는다.
                turnOpen = false;
                dispatchInterpreter(false);
            }
        }

        @Override
        public void onTurnComplete() {
            // 1.0.14 — "사진 찍어 줘" 명령을 처리하는 동안의 모델 차례는 통째로 버린다(상태 정리는 유지).
            if (voicePhotoSaveSuppress) {
                return;
            }
            notePhotoLiveResponse();
            // 1.0.10 — 메타 문구로 확정되지 않은 채 차례가 끝났으면 보류했던 자막·오디오를 그대로 내보낸다.
            if (metaReplyGuardActive()) {
                String leftover = metaReplyGuard.finishTurn();
                if (metaReplyGuard.isSuppressed()) {
                    dropMetaHeldAudio();
                } else {
                    flushMetaHeldAudio();
                    if (leftover != null) {
                        dispatchModelOutput(leftover);
                    }
                }
                metaReplyGuard.reset();
            }
            // 0.9.10 — 차례가 끝나면 "AI: " 자막 줄을 닫는다(다음 차례는 새 줄에서 시작).
            sessionText.endOutput();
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
            // 0.7.5 — 자유 대화·운전에서도 턴이 끝나면 잔향 꼬리 뒤에 업링크를 연다.
            endModelSpeech();
            if (!interpreterMode) {
                return;
            }
            turnOpen = false;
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

        /**
         * 0.7.1 — 재연결까지 실패해 세션이 끝났다. 마이크를 놓고(호출 대기는 설정대로 다시) 정리한다.
         * 이 처리가 없으면 연결이 죽은 채로 마이크만 계속 잡고 있어 다른 앱까지 먹통이 됐다.
         */
        @Override
        public void onDisconnected() {
            onDisconnected(getString(R.string.status_disconnected));
        }

        /** 0.7.2 — 연결 실패 원인(짧은 문구)을 상태 줄에 남기고 세션·마이크를 정리한다. */
        @Override
        public void onDisconnected(final String reason) {
            main.post(new Runnable() {
                @Override
                public void run() {
                    PhotoLiveHandoff pendingPhoto = handoff;
                    if (!running) {
                        // 0.8.8 — 세션 상태와 무관하게 사진→라이브 전환이 기다리는 중이면 폴백으로 넘긴다.
                        if (pendingPhoto != null) {
                            pendingPhoto.onLiveFailed(reason);
                        }
                        return;
                    }
                    pendingStopStatus = reason == null || reason.isEmpty()
                            ? getString(R.string.status_disconnected) : reason;
                    // 0.8.8 — 사진을 기다리던 전환이면 세션을 정리하고 REST 로 폴백한다.
                    if (pendingPhoto != null && pendingPhoto.onLiveFailed(reason)) {
                        return;
                    }
                    stopSession();
                }
            });
        }
    };

    @Override
    public void onDestroy() {
        running = false;
        sessionReady = false;
        // 1.0.7 — 동영상 소리 번역 캡처·MediaProjection 정리.
        stopPlaybackCapture();
        cancelPhotoReplyWatchdog();
        wakeYielded = false;
        main.removeCallbacks(micDiagTick);
        main.removeCallbacks(clearBargeInStatus);
        main.removeCallbacks(forceEnd);
        main.removeCallbacks(stopForContention);
        // killProcess 는 지우지 않는다 — 완전 종료 뒤 서비스가 내려가도
        // 400ms 뒤에 프로세스까지 끝나도록 남겨 둔다.
        stopWakeListening();
        AudioYieldGuard guard = yieldGuard;
        yieldGuard = null;
        if (guard != null) {
            guard.stop();
        }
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
        PhotoLiveHandoff pendingPhoto = handoff;
        handoff = null;
        if (pendingPhoto != null) {
            pendingPhoto.cancel();
        }
        photoLiveNoticePending = false;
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
