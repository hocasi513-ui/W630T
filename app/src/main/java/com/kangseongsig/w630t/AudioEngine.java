package com.kangseongsig.w630t;

import android.annotation.SuppressLint;
import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.NoiseSuppressor;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 마이크 입력(16kHz mono PCM16)과 스피커 출력(24kHz mono PCM16)을 담당한다.
 *
 * 0.7.2 — 경로에 따라 마이크 소스와 출력 기기를 확실히 나눈다.
 *  - "안경으로 대화하기"(블루투스 HFP 연결)일 때: 통화 모드(MODE_IN_COMMUNICATION)에서
 *    VOICE_COMMUNICATION 소스(에코 제거·자동 이득)로 열고, SCO 기기로 흘러간다.
 *  - 폰 스피커/마이크로 대화할 때(안경 없음/이어폰만 연결): 오디오 모드는 MODE_NORMAL 이고
 *    마이크는 일반 **MIC** 소스, 출력은 폰의 내장 스피커로 고정한다. 예전처럼 통화 모드를
 *    억지로 잡지 않아 삼성 폰에서 마이크가 무음이 되거나 연결된 이어폰으로 소리가 빠지지 않는다.
 *  - 어떤 경로든 마이크가 처음부터 전부 0(무음)만 주면(삼성 일부 기기에서 VOICE_COMMUNICATION
 *    점유 실패 시 0만 나옴) MIC 소스로 자동으로 다시 연다.
 *
 * 출력은 두 갈래다.
 *  - OUTPUT_COMM : 통화 경로. 안경(블루투스 SCO)이 잡혀 있으면 안경 스피커, 블루투스 이어폰이
 *                  있으면 그 이어폰, 둘 다 없으면 폰 아래쪽 스피커(0.7.7 — 수화기 아님).
 *                  대면 통역에서 상대 말의 한국어 번역(내 귀로)이 이 갈래로 나간다.
 *  - OUTPUT_MEDIA: 미디어 경로. 블루투스 통화 경로를 건드리지 않고 폰 스피커로만 크게 낸다.
 *                  대면 통역에서 내 말의 외국어 번역(상대에게)이 이 갈래로 나간다.
 * 두 경로의 AudioTrack 을 미리 만들어 두고 어느 쪽으로 보낼지만 바꾸기 때문에,
 * 재생 도중에 바꿔도 SCO 연결(안경 마이크)이 끊기지 않는다.
 *
 * 0.7.4 — 제니 목소리가 뚝뚝 끊기던 문제(jitter/underrun) 수정.
 *  - AudioTrack 버퍼를 minBuffer×2 · 8192바이트(24kHz PCM16 기준 약 0.17초)에서
 *    minBuffer×4 · 24,000바이트(약 0.5초)로 키워, LTE 지터가 조금 생겨도 버퍼가 마르지 않게 했다.
 *  - 재생 루프에 지터 프리버퍼를 넣었다. 큐가 비어 있던 뒤 새 조각이 오면 곧바로 1조각만 쓰지 않고
 *    최대 120ms · 9,600바이트(약 200ms 분량)까지 모아 한 덩어리로 쓴 뒤, 큐에 남은 조각은
 *    쉬지 않고 이어서 소비한다. interrupted 신호로 재생을 비운 경우에는 모으던 조각을 버린다.
 *
 * 0.7.5 — 폰 스피커 경로(MODE_NORMAL + MIC)에서는 플랫폼이 자동으로 에코 제거를 걸어 주지 않는다.
 *  - AudioRecord 를 만든 뒤 AcousticEchoCanceler 가 기기에서 쓸 수 있으면 보조로 붙인다(예외 안전).
 *  - 업링크 잠금은 LiveSessionService 가 모델 발화 중(잔향 꼬리 포함) 폰 스피커 경로에서 건다.
 *
 * 0.7.6 — 일반 대화 출력을 다시 블루투스 이어폰으로도 보낼 수 있게 라우팅을 고친다.
 *  - 예전에는 폰 경로(!communicationRoute)이면 commTrack·mediaTrack 을 모두 폰 내장 스피커로
 *    고정해, Galaxy Buds3 Pro 같은 블루투스 이어폰을 끼고 있어도 일반 대화가 폰 스피커로만 나갔다.
 *  - 이제 폰 내장 스피커 고정(setPreferredDevice(findBuiltinSpeaker()))은 통역 **상대방** 발화 트랙
 *    (mediaTrack)과 사용자가 켠 폰 스피커 강제(forceSpeaker)에만 적용한다.
 *  - 일반 대화(commTrack)는 안경(통화 SCO) → 블루투스 이어폰(A2DP/BLE) → 폰 스피커 순으로
 *    안드로이드 라우팅을 따른다. 이어폰도 안경도 없을 때만 기본(폰 스피커)으로 간다.
 *
 * 0.7.7 — 안경도 블루투스 이어폰도 없을 때 소리가 수화기(earpiece)로 나가던 문제 수정.
 *  - commTrack 은 USAGE_VOICE_COMMUNICATION 이라 setPreferredDevice(null)(기본 라우팅)로 두면
 *    안드로이드가 기본 통화 장치인 수화기(TYPE_BUILTIN_EARPIECE)로 보냈다.
 *  - 이제 안경·블루투스 이어폰이 모두 없으면 폰 아래쪽 스피커(TYPE_BUILTIN_SPEAKER)로 고정한다.
 *    (0.7.5 처럼 setPreferredDevice(findBuiltinSpeaker()) — 수화기가 아니다)
 *
 * 0.7.8 — 대화 도중 블루투스 연결/해제 시 실시간 자동 전환.
 *  - 예전에는 start() 때 한 번만 블루투스 출력 장치를 찾아 고정해서, 대화 중에 버즈나 안경을
 *    새로 연결하거나 끊어도 출력이 따라가지 않았다.
 *  - 이제 start() 에서 AudioManager.registerAudioDeviceCallback 을 등록하고 stop() 에서 해제한다.
 *    onAudioDevicesAdded/Removed 가 오면 지금 연결 상태를 다시 계산해 commTrack 의 preferred device
 *    를 즉시 다시 적용한다(refreshCommTrackTarget): 강제 폰 스피커 → 폰 아래 스피커,
 *    안경 경로 → 기본 라우팅(안경 SCO), 블루투스 이어폰 연결 → 그 이어폰, 아무것도 없음 → 폰 아래 스피커.
 *  - 바뀐 상태를 RouteChangeListener 로 알려 LiveSessionService 가 업링크 에코 잠금을 바로 다시 계산한다.
 *
 * 0.9.8 — "대답하는 목소리가 툭툭 끊겨"(말 중간 멈춤) 수정.
 *  - 예전 drain() 은 큐가 1ms 만 비어도 바로 빠져나왔고, 바깥 루프가 다시 collectBurst(최대 120ms)를
 *    기다리느라 웹소켓 조각 사이의 짧은 틈마다 재생이 통째로 멈췄다(AudioTrack 언더런).
 *  - 이제 drain() 은 DRAIN_IDLE_TIMEOUT_MS(150ms) 안의 짧은 틈이면 DRAIN_POLL_STEP_MS(40ms) 씩
 *    폴링하며 새 조각이 오는 즉시 이어 쓴다. 150ms 넘게 조용할 때만 말이 끝난 것으로 본다.
 *    interruptGeneration 은 40ms 안에 확인하므로 interruptPlayback() 도 곧바로 멈춘다.
 *  - 재생 버퍼 24,000 → 48,000바이트(약 1.0초), 프리버퍼 9,600 → 14,400바이트(300ms),
 *    시작 대기 120 → 180ms. 재생 스레드는 Process.THREAD_PRIORITY_AUDIO 로 올린다.
 *  - track.write() 의 반환값(부분 쓰기·오류 코드)을 확인하고, 트랙이 멈춰 있으면 다시 재생한다.
 *
 * 0.9.9 — 0.9.8 에서 들어간 "write() 반환값 확인" 이 만든 무음 버그 수정
 *  ("채팅으로는 글자가 나오는데 목소리가 안 나와").
 *  - 0.9.8 write() 는 AudioTrack.write() 가 0 을 돌려주면(버퍼가 차 있거나 트랙이 멈칫하는 순간 —
 *    블루투스 SCO·삼성 폰·interruptPlayback() 직후 등에서 흔하다) 곧바로 false 를 돌려주었고,
 *    startPlayer() 는 false 를 받으면 break 로 재생 스레드(commThread/mediaThread)를 영구히 끝냈다.
 *    한 번 끝나면 그 세션 내내 채팅 글자만 오가고 소리는 다시 나오지 않았다.
 *  - 이제 writePcm() 은 written == 0 이면 WRITE_RETRY_SLEEP_MS(10ms) 쉬며 WRITE_RETRY_MAX(20)번까지
 *    다시 쓴다. 기다리는 동안 interruptGeneration 이 바뀌면 남은 조각을 버리고 true(스레드 유지),
 *    재시도를 다 써도 0 이면 그 조각만 건너뛰고 true(스레드 유지).
 *  - written < 0(오류 코드)이나 예외도 경고만 남기고 track.play() 로 다시 살려 본 뒤 true 를 돌려준다.
 *    재생 스레드를 끝내는 것은 running 이 꺼졌을 때(!running)뿐이다.
 *  - createTrack() 은 트랙을 만든 직후 track.play() 를 부르고(실패하면 null), startOutput() 은
 *    성공한 트랙마다 재생 스레드를 띄운다.
 *
 * 0.9.12 — 소음 억제(NoiseSuppressor) 보조 효과.
 *  - AcousticEchoCanceler 와 나란히, 기기에서 NoiseSuppressor 가 쓸 수 있으면 지금 AudioRecord 세션에
 *    보조로 붙인다(예외 안전). 마이크를 닫거나 다시 열 때 releaseNoiseSuppressor() 로 함께 해제한다.
 *  - AI 안경 자동 보호: 지금 블루투스 출력이 오픈이어 AI 안경(W630T·AG66·HeyCyan·EyeVue 등)인지
 *    알려 주는 bluetoothOutputLabel()/isGlassesBluetoothOutput(...) 을 추가해, 풀듀플렉스를 켜 두어도
 *    LiveSessionService 가 안경에서는 모델 발화 중 업링크를 잠글 수 있게 한다.
 *
 * 0.9.10 — 말 중간 끊김·자기 목소리 에코로 끊김("끊기고 쪼개져, 그러다가 다시 시작하고 반복하고").
 *  - DRAIN_IDLE_TIMEOUT_MS 150 → 450ms: Gemini Live 는 한 차례 안에서도 150~350ms 틈을 두고
 *    조각을 보낸다. 150ms 에 drain() 이 빠져나가면 바깥 루프가 collectBurst(180ms)를 다시
 *    기다려 말 중간이 멈췄다. 450ms 동안은 같은 차례로 보고 조각이 오는 즉시 이어 쓴다.
 *    DRAIN_POLL_STEP_MS 는 40ms 그대로라 interruptPlayback() 은 40ms 안에 알아챈다.
 *  - 재생 활동 추적: commPlaying/mediaPlaying(재생 스레드가 조각을 쓰거나 drain 중)과
 *    lastWriteAtMs(AudioTrack.write() 가 바이트를 받아들인 마지막 시각)를 기록해
 *    isPlaybackActive(nowMs, tailMs) 로 "스피커에 아직 소리가 남아 있는지"를 정확히 알린다.
 *    LiveSessionService 는 turnComplete 뒤에도 이 값이 참이면 마이크 업링크를 계속 잠가,
 *    30초 동화를 5초에 다 받아 turnComplete 가 먼저 와도 이야기 도중 마이크가 열리지 않는다.
 *
 * 1.0.9 — 📺 동영상 소리 번역(startOutputOnly)은 통화 경로를 쓰지 않고 시스템 기본 미디어 출력 하나만 연다.
 *  - 예전에는 startOutputOnly() 도 commTrack(USAGE_VOICE_COMMUNICATION) 을 만들고
 *    setPreferredDevice(블루투스 이어폰)로 고정해, 이어폰으로 동영상(USAGE_MEDIA/A2DP)을 듣는 중에
 *    통화 채널과 미디어 채널이 충돌해 번역 음성이 무음이 되거나 동영상 캡처가 무음이 됐다.
 *  - 이제 outputOnlyMediaMode 에서는 USAGE_MEDIA + CONTENT_TYPE_SPEECH 트랙 하나만 만들고
 *    setPreferredDevice(null)(시스템 기본 미디어 출력)로 둔다. 이어폰(블루투스 A2DP·유선)을 끼면
 *    동영상 소리와 번역 음성이 같은 이어폰으로 자연스럽게 섞이고, 안 끼면 폰 스피커로 나간다.
 *  - 진입 시 통화 모드(MODE_IN_COMMUNICATION)·SCO 를 안전하게 풀어(MODE_NORMAL) 미디어 채널을 확보한다
 *    (진짜 전화 중이면 건드리지 않는다). 일반 대화·대면 통역·이어폰 동시통역(start 경로)의
 *    commTrack/mediaTrack(PREFER_SPEAKER) 동작은 그대로 둔다.
 */
public class AudioEngine {

    private static final String TAG = "AudioEngine";

    public static final int INPUT_RATE = 16000;
    public static final int OUTPUT_RATE = 24000;
    private static final int INPUT_CHUNK_BYTES = 1280; // 40ms

    /** 통화 경로(안경 또는 폰 통화 출력). */
    public static final int OUTPUT_COMM = 0;
    /** 미디어 경로(통역 상대방 — 폰 스피커 고정). 상대에게 들려줄 때. */
    public static final int OUTPUT_MEDIA = 1;

    /** 0.7.6 — 출력 트랙의 preferred device 정책: 안드로이드 기본 라우팅(안경 SCO·이어폰·폰 스피커 순). */
    public static final int PREFER_DEFAULT = 0;
    /** 0.7.6 — 폰 내장 스피커로 고정(통역 상대방 발화 · 폰 스피커 강제). */
    public static final int PREFER_SPEAKER = 1;
    /** 0.7.6 — 연결된 블루투스 이어폰(A2DP/BLE) 출력 장치로 고정. */
    public static final int PREFER_BLUETOOTH = 2;
    /** 1.0.6 — 연결된 유선 이어폰·헤드셋(USB-C 포함) 출력 장치로 고정. */
    public static final int PREFER_WIRED = 3;

    /**
     * 0.9.8 — 재생 트랙 버퍼 크기. 24kHz mono PCM16 은 초당 48,000바이트라
     * 48,000바이트가 약 1.0초다. 0.7.4 의 24,000바이트(0.5초)는 블루투스 SCO/HFP·셀룰러
     * 지터가 RTSP·UI 작업과 겹치면 금방 말라 버렸다.
     */
    static final int TRACK_BUFFER_BYTES = 48000;
    /** 0.9.8 — 프리버퍼 목표: 약 300ms 분량(24kHz PCM16 기준 14,400바이트). */
    static final int JITTER_PREBUFFER_BYTES = 14400;
    /** 0.9.8 — 목표를 다 채우지 못해도 이만큼(ms) 기다리면 재생을 시작한다(늦게 들리지 않게). */
    static final int JITTER_PREBUFFER_MAX_WAIT_MS = 180;
    /**
     * 0.9.8 — drain() 이 큐가 빈 동안 새 조각을 기다려 주는 최대 유휴 시간(ms).
     * 이보다 짧은 웹소켓 틈은 drain 을 빠져나가지 않고 바로 이어 쓴다.
     * 0.9.10 — 150 → 450ms. Gemini Live 는 한 차례 안에서도 150~350ms 틈을 두고 조각을 보내
     * 150ms 에 빠져나가면 collectBurst(180ms)를 다시 기다리느라 말 중간이 멈췄다.
     */
    static final int DRAIN_IDLE_TIMEOUT_MS = 450;
    /** 0.9.8 — drain() 이 다음 조각을 기다리는 한 번의 폴링 간격(ms). interruptPlayback() 을 이 안에 알아챈다. */
    static final int DRAIN_POLL_STEP_MS = 40;
    /** 0.9.9 — AudioTrack.write() 가 0 을 돌려줄 때 다시 시도하는 최대 횟수(10ms × 20 = 200ms). */
    static final int WRITE_RETRY_MAX = 20;
    /** 0.9.9 — write() 가 0 을 돌려준 뒤 다시 시도하기 전에 쉬는 시간(ms). */
    static final int WRITE_RETRY_SLEEP_MS = 10;

    /** 이 크기(±32767 기준) 이상이면 "말소리가 들어오고 있다"로 본다. */
    public static final int VOICE_PEAK_THRESHOLD = 300;
    /** 0(완전 무음)만 이만큼(40ms × 25 = 1초) 이어지면 MIC 소스로 다시 연다. */
    public static final int ZERO_CHUNKS_BEFORE_FALLBACK = 25;

    public interface MicListener {
        void onMic(byte[] data, int length);
    }

    /**
     * 0.7.8 — 대화 도중 블루투스 이어폰·안경이 붙거나 끊겨 출력 대상이 바뀌었을 때 알린다.
     * (에코 잠금·상태 문구 갱신용. 이 앱의 메인 스레드에서 불린다)
     */
    public interface RouteChangeListener {
        void onAudioRouteChanged(boolean bluetoothOutputActive);
    }

    /** 0.9.8 — drainQueue() 가 PCM 조각을 받아 쓰는 대상(실제 재생은 AudioTrack, 시험은 가짜 기록기). */
    interface PcmWriter {
        boolean write(byte[] pcm);
    }

    /**
     * 0.9.9 — writePcm() 이 쓰는 경계. AudioTrack.write(pcm, offset, length) 와 같은 규약으로
     * 쓴 바이트 수(>= 0) 또는 음수 오류 코드를 돌려준다. 시험에서는 가짜 기록기를 넣는다.
     */
    interface PcmTrackWriter {
        int write(byte[] pcm, int offset, int length);

        /** 트랙이 재생 상태가 아니면 다시 재생한다(실제 트랙만; 시험 가짜는 기본 구현). */
        default void resumeIfNeeded() {
        }

        /** 쓰기 오류(음수) 뒤 트랙을 다시 살려 본다(ERROR_DEAD_OBJECT 등 — 실제 트랙만). */
        default void recover() {
        }
    }

    private final Context context;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private volatile int outputRoute = OUTPUT_COMM;
    /** 통역에서 폰 스피커가 내 말을 다시 먹지 않도록 잠시 마이크를 올리지 않는다. */
    private volatile boolean uplinkMuted = false;
    /** 이번 세션이 블루투스 통화(안경) 경로인지. false 면 폰 경로(일반 모드). */
    private volatile boolean communicationRoute = false;
    /** 0.7.6 — 사용자가 통역에서 "폰 스피커: 강제"를 켰는지. 켜면 commTrack 도 폰 스피커로 고정. */
    private volatile boolean forceSpeaker = false;
    /** 0.7.6 — 폰 경로에서 소리를 보낼 연결된 블루투스 이어폰 출력 장치. 없으면 null(폰 스피커). */
    private volatile AudioDeviceInfo bluetoothOutput = null;
    /** 0.7.8 — 지금 잡아 둔 블루투스 출력 장치의 지문(연결/해제를 비교하기 위한 값). */
    private volatile String bluetoothOutputKey = "";
    /** 1.0.6 — 폰 경로에서 소리를 보낼 유선 이어폰·헤드셋(USB-C 포함) 출력 장치. 없으면 null. */
    private volatile AudioDeviceInfo wiredOutput = null;
    /** 1.0.6 — 유선 출력 장치 지문(연결/해제 비교용). */
    private volatile String wiredOutputKey = "";
    /** 0.7.8 — 연결된 오디오 장치 변화를 받는 콜백(AudioManager.registerAudioDeviceCallback). */
    private AudioDeviceCallback deviceCallback;
    /**
     * 1.0.9 — startOutputOnly()(📺 동영상 소리 번역) 전용 모드.
     * true 면 통화(USAGE_VOICE_COMMUNICATION) 트랙을 만들지 않고 USAGE_MEDIA 트랙 하나만
     * 시스템 기본 출력(preferredDevice=null)으로 연다 — 이어폰에서 동영상 소리와 번역 음성이 함께 믹싱된다.
     * 일반 대화·통역(start 경로)은 언제나 false 다.
     */
    private volatile boolean outputOnlyMediaMode = false;
    /** 0.7.8 — 장치 변화로 출력 대상이 바뀌면 LiveSessionService 에 알리는 리스너. */
    private volatile RouteChangeListener routeChangeListener;

    private final Object inputLock = new Object();
    private volatile AudioRecord record;
    private volatile AcousticEchoCanceler echoCanceler;
    /** 0.9.12 — 기기에서 쓸 수 있으면 AudioRecord 세션에 함께 붙이는 소음 억제 효과. */
    private volatile NoiseSuppressor noiseSuppressor;
    private volatile int inputSource = MediaRecorder.AudioSource.MIC;
    private volatile int inputPeak = 0;
    private volatile long lastVoiceAtMs = 0L;
    private int inputBufferSize = 4096;
    private Thread recordThread;
    private MicListener micListener;

    /** 재생을 비울 때마다(incremented) 오래 모아 둔 조각을 쓰지 않게 하는 세대 번호. */
    private final AtomicLong interruptGeneration = new AtomicLong();

    private AudioTrack commTrack;
    private Thread commThread;
    private final LinkedBlockingQueue<byte[]> commQueue = new LinkedBlockingQueue<>();

    private AudioTrack mediaTrack;
    private Thread mediaThread;
    private final LinkedBlockingQueue<byte[]> mediaQueue = new LinkedBlockingQueue<>();

    /**
     * 0.9.10 — 재생 스레드가 지금 조각을 쓰거나 collectBurst/drain 중인지(통화·미디어 트랙 각각).
     * drain 이 끝나면 false. turnComplete 가 먼저 와도 이 값·큐·lastWriteAtMs 로 실제 재생 여부를 안다.
     */
    private volatile boolean commPlaying = false;
    private volatile boolean mediaPlaying = false;
    /**
     * 0.9.10 — AudioTrack.write() 가 바이트를 받아들인 마지막 시각(SystemClock.elapsedRealtime()).
     * 그 뒤 AudioTrack 하드웨어 버퍼(최대 1.0초 = 48,000바이트)에 소리가 남아 있으므로 꼬리 시간과
     * 함께 스피커가 실제로 끝났는지 판단한다.
     */
    private volatile long lastWriteAtMs = 0L;

    public AudioEngine(Context context) {
        this.context = context.getApplicationContext();
    }

    /**
     * @param glassesRoute true 면 블루투스 통화(안경) 경로 — VOICE_COMMUNICATION 소스,
     *                     false 면 폰 마이크 경로 — 일반 MIC 소스.
     */
    public boolean start(MicListener listener, boolean glassesRoute) {
        return start(listener, glassesRoute, false);
    }

    /**
     * 0.7.6 — 대화 시작. forceSpeakerOn 은 통역에서 "폰 스피커: 강제"가 켜진 상태로 시작하는지.
     * 트랙을 만들기 **전에** 경로·이어폰·강제 여부를 모두 정해 두어, 첫 소리부터 올바른 기기로 간다.
     */
    public boolean start(MicListener listener, boolean glassesRoute, boolean forceSpeakerOn) {
        stop();
        outputOnlyMediaMode = false;
        micListener = listener;
        communicationRoute = glassesRoute;
        forceSpeaker = forceSpeakerOn;
        // 0.7.6 — 안경 경로가 아니면 연결된 블루투스 이어폰(A2DP/BLE)을 찾아 둔다.
        bluetoothOutput = glassesRoute ? null : AudioRouter.findBluetoothOutputDevice(context);
        bluetoothOutputKey = bluetoothKey(bluetoothOutput);
        // 1.0.6 — 유선 이어폰(USB-C 포함)도 찾아 둔다(동시통역에서 내 귀 출력).
        wiredOutput = glassesRoute ? null : findWiredOutputDevice(context);
        wiredOutputKey = bluetoothKey(wiredOutput);
        lastVoiceAtMs = 0L;
        inputPeak = 0;
        running.set(true);
        boolean inputOk = startInput();
        boolean outputOk = startOutput();
        if (!inputOk && !outputOk) {
            running.set(false);
            return false;
        }
        // 0.7.8 — 대화가 진행되는 동안 블루투스 이어폰·안경이 붙거나 끊기는 것을 실시간으로 감지한다.
        registerDeviceCallback();
        return inputOk;
    }

    /**
     * 1.0.7 — 📺 동영상 소리 번역: 마이크는 열지 않고 번역 음성 출력 트랙만 연다.
     *
     * <p>입력(다른 앱의 재생 소리)은 {@link PlaybackCaptureEngine} 이 MediaProjection 으로 따로 받아
     * Gemini 로 보내므로, 여기서는 마이크(AudioRecord)를 아예 열지 않는다(자기 목소리·주변 소음 차단).
     *
     * <p>1.0.9 — 출력은 <b>시스템 기본 미디어 출력</b>(USAGE_MEDIA + CONTENT_TYPE_SPEECH, preferredDevice=null)
     * 트랙 하나로 낸다. 통화(USAGE_VOICE_COMMUNICATION) 트랙을 만들지 않아, 블루투스 이어폰을 끼고
     * 동영상을 볼 때 통화(SCO) 채널과 미디어(A2DP) 채널이 충돌하지 않는다. 진입 시 통화 모드·SCO 를
     * 안전하게 풀어(MODE_NORMAL) 미디어 채널을 확실히 확보한다.
     */
    public boolean startOutputOnly() {
        stop();
        outputOnlyMediaMode = true;
        micListener = null;
        communicationRoute = false;
        forceSpeaker = false;
        outputRoute = OUTPUT_MEDIA;
        // 1.0.9 — 이전 세션(또는 다른 경로)이 남긴 통화 모드·SCO 를 풀어 미디어 출력을 확보한다.
        resetCommunicationForMediaOutput();
        bluetoothOutput = AudioRouter.findBluetoothOutputDevice(context);
        bluetoothOutputKey = bluetoothKey(bluetoothOutput);
        wiredOutput = findWiredOutputDevice(context);
        wiredOutputKey = bluetoothKey(wiredOutput);
        lastVoiceAtMs = 0L;
        inputPeak = 0;
        running.set(true);
        boolean outputOk = startOutput();
        if (!outputOk) {
            running.set(false);
            Log.e(TAG, "startOutputOnly: no output track");
            return false;
        }
        registerDeviceCallback();
        return true;
    }

    /** 이 엔진이 마이크 입력(recordLoop)을 열고 있는지(동영상 소리 번역에서는 false 여야 한다). */
    public boolean hasInput() {
        return record != null;
    }

    /** 1.0.9 — startOutputOnly()(동영상 소리 번역 전용 미디어 출력) 모드인지. */
    public boolean isOutputOnlyMediaMode() {
        return outputOnlyMediaMode;
    }

    /** 1.0.9 — 통화(USAGE_VOICE_COMMUNICATION) 출력 트랙 commTrack 을 열었는지(동영상 번역은 false). */
    boolean hasCommTrack() {
        return commTrack != null;
    }

    /** 1.0.9 — 미디어 출력 전에 통화 모드·SCO 를 풀어도 되는지(진짜 전화 중이면 건드리지 않는다). */
    public static boolean canResetToNormalMode(int audioMode) {
        return audioMode != AudioManager.MODE_IN_CALL && audioMode != AudioManager.MODE_RINGTONE;
    }

    /**
     * 1.0.9 — 출력 트랙의 AudioAttributes usage(순수 함수).
     * 동영상 소리 번역(outputOnly)에서는 통화 경로를 절대 쓰지 않는다 — 언제나 USAGE_MEDIA 다.
     */
    public static int outputUsageFor(boolean outputOnlyMediaMode, boolean communication) {
        return (outputOnlyMediaMode || !communication)
                ? AudioAttributes.USAGE_MEDIA
                : AudioAttributes.USAGE_VOICE_COMMUNICATION;
    }

    /**
     * 1.0.9 — 출력 트랙의 preferred device 정책(순수 함수).
     * 동영상 소리 번역(outputOnly)에서는 언제나 PREFER_DEFAULT(시스템 기본 미디어 출력, preferredDevice=null).
     * 이어폰이 연결돼 있으면 동영상 소리와 같은 이어폰(A2DP·유선)으로, 없으면 폰 스피커로 섞여 나간다.
     */
    public static int outputTargetFor(boolean outputOnlyMediaMode, boolean communication,
                                      boolean glassesRoute, boolean forceSpeaker,
                                      boolean bluetoothOutput, boolean wiredHeadset) {
        if (outputOnlyMediaMode) {
            return PREFER_DEFAULT;
        }
        return preferredTarget(communication, glassesRoute, forceSpeaker, bluetoothOutput, wiredHeadset);
    }

    /**
     * 1.0.9 — 동영상 소리 번역 진입 시 통화 모드(MODE_IN_COMMUNICATION)·SCO·통화 기기 지정을 푼다.
     * 진짜 전화(벨·통화) 중이면 건드리지 않는다. 실패해도 예외를 삼켜 재생은 계속한다.
     */
    private void resetCommunicationForMediaOutput() {
        try {
            AudioManager manager =
                    (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
            if (manager == null) {
                return;
            }
            int mode = manager.getMode();
            if (!canResetToNormalMode(mode)) {
                Log.i(TAG, "playback media output: real call in progress (mode=" + mode + "), skip reset");
                return;
            }
            // 우리 앱이 잡아 둔 통화 모드 표시도 함께 푼다.
            AudioRouter.resetOwnedAudioMode(context);
            if (mode != AudioManager.MODE_NORMAL) {
                manager.setMode(AudioManager.MODE_NORMAL);
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                manager.clearCommunicationDevice();
            } else {
                manager.stopBluetoothSco();
                manager.setBluetoothScoOn(false);
            }
            manager.setSpeakerphoneOn(false);
            Log.i(TAG, "playback media output: audio mode reset to MODE_NORMAL, comm device/SCO cleared (was "
                    + mode + ")");
        } catch (Exception e) {
            Log.w(TAG, "resetCommunicationForMediaOutput failed", e);
        }
    }

    /** 0.7.8 — 대화 도중 장치 변화를 알려 줄 리스너를 등록한다(LiveSessionService). */
    public void setRouteChangeListener(RouteChangeListener listener) {
        this.routeChangeListener = listener;
    }

    /** 0.7.8 — 오디오 장치 콜백 등록. 등록 즉시 현재 장치 목록으로 한 번 불린다. */
    private void registerDeviceCallback() {
        unregisterDeviceCallback();
        try {
            AudioManager manager =
                    (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
            if (manager == null) {
                return;
            }
            deviceCallback = new AudioDeviceCallback() {
                @Override
                public void onAudioDevicesAdded(AudioDeviceInfo[] addedDevices) {
                    refreshCommTrackTarget();
                }

                @Override
                public void onAudioDevicesRemoved(AudioDeviceInfo[] removedDevices) {
                    refreshCommTrackTarget();
                }
            };
            manager.registerAudioDeviceCallback(deviceCallback, new Handler(Looper.getMainLooper()));
            Log.i(TAG, "AudioDeviceCallback registered");
        } catch (Exception e) {
            Log.w(TAG, "registerAudioDeviceCallback failed", e);
            deviceCallback = null;
        }
    }

    /** 0.7.8 — 대화가 끝나면 장치 콜백을 해제한다(배터리·누수 방지). */
    private void unregisterDeviceCallback() {
        AudioDeviceCallback callback = deviceCallback;
        deviceCallback = null;
        if (callback == null) {
            return;
        }
        try {
            AudioManager manager =
                    (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
            if (manager != null) {
                manager.unregisterAudioDeviceCallback(callback);
            }
        } catch (Exception e) {
            Log.w(TAG, "unregisterAudioDeviceCallback failed", e);
        }
    }

    /** 연결된 블루투스 출력 장치의 종류·ID·이름을 한 문자열로(연결/해제 비교용). */
    private static String bluetoothKey(AudioDeviceInfo info) {
        if (info == null) {
            return "";
        }
        String product = "";
        try {
            CharSequence name = info.getProductName();
            if (name != null) {
                product = name.toString();
            }
        } catch (Exception ignored) {
        }
        return info.getType() + ":" + info.getId() + ":" + product;
    }

    /**
     * 0.7.8 — 지금 연결된 오디오 장치를 다시 조회해 commTrack(과 통역 상대방 트랙)의
     * preferred device 를 즉시 다시 적용한다. 대화 도중 블루투스 이어폰·안경을 연결하거나
     * 끊으면 AudioDeviceCallback 이 불러 준다.
     * <ul>
     *   <li>forceSpeaker → 폰 아래쪽 스피커(findBuiltinSpeaker)</li>
     *   <li>glassesRoute(안경 경로) → 기본 라우팅(안경 SCO)</li>
     *   <li>블루투스 이어폰 연결됨 → 그 블루투스 출력 장치(findBluetoothOutputDevice)</li>
     *   <li>아무것도 없음 → 폰 아래쪽 스피커(findBuiltinSpeaker)</li>
     * </ul>
     */
    public void refreshCommTrackTarget() {
        refreshOutputDevices(false);
    }

    private void refreshOutputDevices(boolean forceNotify) {
        if (!running.get()) {
            return;
        }
        String previousKey = bluetoothOutputKey;
        String previousWiredKey = wiredOutputKey;
        // 0.7.8 — 안경 경로에서는 안경 SCO(기본 라우팅)가 우선이라 블루투스 이어폰을 고르지 않는다.
        AudioDeviceInfo found = communicationRoute
                ? null : AudioRouter.findBluetoothOutputDevice(context);
        bluetoothOutput = found;
        bluetoothOutputKey = bluetoothKey(found);
        // 1.0.6 — 유선 이어폰도 연결 변화를 따라간다.
        AudioDeviceInfo foundWired = communicationRoute ? null : findWiredOutputDevice(context);
        wiredOutput = foundWired;
        wiredOutputKey = bluetoothKey(foundWired);
        // 대화 중에 바뀐 기기를 두 트랙 모두에 즉시 반영한다(통역 상대방 트랙은 늘 폰 스피커).
        applyPreferredDevice(commTrack, true);
        applyPreferredDevice(mediaTrack, false);
        boolean changed = forceNotify || !bluetoothOutputKey.equals(previousKey)
                || !wiredOutputKey.equals(previousWiredKey);
        if (changed) {
            Log.i(TAG, "output device changed -> comm target=" + targetLabel(commTrackTarget())
                    + ", bluetooth=" + (found != null));
            notifyRouteChanged();
        }
    }

    private static String targetLabel(int target) {
        if (target == PREFER_BLUETOOTH) {
            return "bluetooth";
        }
        if (target == PREFER_SPEAKER) {
            return "builtin-speaker";
        }
        return "default";
    }

    private void notifyRouteChanged() {
        RouteChangeListener listener = routeChangeListener;
        if (listener == null) {
            return;
        }
        try {
            listener.onAudioRouteChanged(bluetoothOutput != null);
        } catch (Exception e) {
            Log.w(TAG, "routeChangeListener failed", e);
        }
    }

    @SuppressLint("MissingPermission")
    private boolean startInput() {
        int minBuffer = AudioRecord.getMinBufferSize(INPUT_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (minBuffer <= 0) {
            minBuffer = 4096;
        }
        inputBufferSize = Math.max(minBuffer * 2, INPUT_CHUNK_BYTES * 4);

        // 폰 경로: 일반 MIC 부터. 삼성 폰에서 통화 모드가 아닌데 VOICE_COMMUNICATION 을 열면
        // 0(무음)만 나오는 경우가 있어 일반 마이크를 우선으로 쓴다.
        // 안경(통화) 경로: 에코 제거가 되는 VOICE_COMMUNICATION 부터, 실패하면 MIC 로.
        int primary = communicationRoute
                ? MediaRecorder.AudioSource.VOICE_COMMUNICATION
                : MediaRecorder.AudioSource.MIC;
        int fallback = communicationRoute
                ? MediaRecorder.AudioSource.MIC
                : MediaRecorder.AudioSource.VOICE_COMMUNICATION;

        int source = primary;
        AudioRecord candidate = openRecord(primary, inputBufferSize);
        if (candidate == null) {
            source = fallback;
            candidate = openRecord(fallback, inputBufferSize);
        }
        if (candidate == null) {
            Log.e(TAG, "AudioRecord could not be created");
            return false;
        }
        if (!communicationRoute) {
            preferBuiltinMic(candidate);
        }
        attachEchoCanceler(candidate);
        attachNoiseSuppressor(candidate);
        try {
            candidate.startRecording();
        } catch (Exception e) {
            Log.e(TAG, "startRecording failed", e);
            try {
                candidate.release();
            } catch (Exception ignored) {
            }
            return false;
        }
        inputSource = source;
        synchronized (inputLock) {
            record = candidate;
        }
        Log.i(TAG, "mic input source=" + sourceName(source)
                + " route=" + (communicationRoute ? "glasses(comm)" : "phone(normal)")
                + (bluetoothOutput != null ? " +bluetooth-earphones" : ""));
        recordThread = new Thread(recordLoop, "audio-record");
        recordThread.start();
        return true;
    }

    @SuppressLint("MissingPermission")
    private AudioRecord openRecord(int source, int bufferSize) {
        AudioRecord rec = null;
        try {
            rec = new AudioRecord(source, INPUT_RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, bufferSize);
            if (rec.getState() != AudioRecord.STATE_INITIALIZED) {
                rec.release();
                return null;
            }
            return rec;
        } catch (Exception e) {
            Log.w(TAG, "AudioRecord failed source=" + sourceName(source), e);
            if (rec != null) {
                try {
                    rec.release();
                } catch (Exception ignored) {
                }
            }
            return null;
        }
    }

    /** 폰으로 대화할 때 연결된 이어폰 마이크 대신 폰의 내장 마이크를 쓰도록 지정한다. */
    private void preferBuiltinMic(AudioRecord rec) {
        AudioDeviceInfo mic = findBuiltinMic();
        if (mic == null || rec == null) {
            return;
        }
        try {
            boolean accepted = rec.setPreferredDevice(mic);
            Log.i(TAG, "mic preferred -> built-in mic: " + accepted);
        } catch (Exception e) {
            Log.w(TAG, "setPreferredDevice(mic) failed", e);
        }
    }

    private AudioDeviceInfo findBuiltinMic() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            return null;
        }
        try {
            AudioManager manager =
                    (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
            if (manager == null) {
                return null;
            }
            for (AudioDeviceInfo info : manager.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
                if (info.getType() == AudioDeviceInfo.TYPE_BUILTIN_MIC) {
                    return info;
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "findBuiltinMic failed", e);
        }
        return null;
    }

    /** 마이크를 계속 읽어 레벨을 재고, 업링크가 켜져 있으면 Gemini 로 보낸다. */
    private final Runnable recordLoop = new Runnable() {
        @Override
        public void run() {
            byte[] buffer = new byte[INPUT_CHUNK_BYTES];
            int zeroChunks = 0;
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
                if (read <= 0) {
                    continue;
                }
                int peak = peakAmplitude(buffer, read);
                inputPeak = peak;
                if (peak >= VOICE_PEAK_THRESHOLD) {
                    lastVoiceAtMs = SystemClock.elapsedRealtime();
                    zeroChunks = 0;
                } else if (peak == 0 && inputSource != MediaRecorder.AudioSource.MIC) {
                    zeroChunks++;
                    if (zeroChunks >= ZERO_CHUNKS_BEFORE_FALLBACK) {
                        zeroChunks = 0;
                        Log.w(TAG, "mic is all zeros on " + sourceName(inputSource)
                                + " — reopening with MIC source");
                        if (switchToMicSource()) {
                            continue;
                        }
                    }
                } else {
                    zeroChunks = 0;
                }
                // 올리지 않는 동안에도 계속 읽어서 마이크 버퍼가 밀리지 않게 한다.
                if (!uplinkMuted && micListener != null) {
                    byte[] chunk = new byte[read];
                    System.arraycopy(buffer, 0, chunk, 0, read);
                    micListener.onMic(chunk, read);
                }
            }
        }
    };

    /**
     * 마이크가 0(무음)만 줄 때 일반 MIC 소스로 다시 연다.
     * 레코드 스레드 안에서만 불린다(읽는 도중이 아니므로 안전).
     */
    @SuppressLint("MissingPermission")
    private boolean switchToMicSource() {
        synchronized (inputLock) {
            if (!running.get()) {
                return false;
            }
            AudioRecord old = record;
            record = null;
            closeQuietly(old);
            AudioRecord fresh = openRecord(MediaRecorder.AudioSource.MIC, inputBufferSize);
            int newSource = MediaRecorder.AudioSource.MIC;
            if (fresh == null) {
                // MIC 로도 못 열면 원래 소스로라도 다시 연다.
                newSource = inputSource;
                fresh = openRecord(newSource, inputBufferSize);
            }
            if (fresh == null) {
                Log.e(TAG, "mic reopen failed");
                return false;
            }
            if (!communicationRoute) {
                preferBuiltinMic(fresh);
            }
            attachEchoCanceler(fresh);
            attachNoiseSuppressor(fresh);
            try {
                fresh.startRecording();
            } catch (Exception e) {
                Log.e(TAG, "mic reopen startRecording failed", e);
                closeQuietly(fresh);
                return false;
            }
            inputSource = newSource;
            record = fresh;
            Log.i(TAG, "mic reopened with source=" + sourceName(newSource));
            return true;
        }
    }

    /**
     * 0.7.5 — 기기에서 AcousticEchoCanceler 를 지원하면 지금 AudioRecord 세션에 보조로 붙인다.
     * 일부 기기는 MIC 소스에 효과를 걸지 못하거나 생성 중 예외를 던지므로 절대 앱을 멈추지 않고 넘어간다.
     */
    private void attachEchoCanceler(AudioRecord rec) {
        if (rec == null) {
            return;
        }
        releaseEchoCanceler();
        try {
            if (!AcousticEchoCanceler.isAvailable()) {
                Log.i(TAG, "AcousticEchoCanceler not available on this device");
                return;
            }
            AcousticEchoCanceler canceler =
                    AcousticEchoCanceler.create(rec.getAudioSessionId());
            if (canceler == null) {
                Log.i(TAG, "AcousticEchoCanceler.create returned null");
                return;
            }
            canceler.setEnabled(true);
            echoCanceler = canceler;
            Log.i(TAG, "AcousticEchoCanceler attached, enabled=" + canceler.getEnabled()
                    + " session=" + rec.getAudioSessionId());
        } catch (Exception | LinkageError e) {
            Log.w(TAG, "AcousticEchoCanceler attach failed", e);
            releaseEchoCanceler();
        }
    }

    private void releaseEchoCanceler() {
        AcousticEchoCanceler canceler = echoCanceler;
        echoCanceler = null;
        if (canceler == null) {
            return;
        }
        try {
            canceler.setEnabled(false);
        } catch (Exception | LinkageError ignored) {
        }
        try {
            canceler.release();
        } catch (Exception | LinkageError ignored) {
        }
    }

    /**
     * 0.9.12 — 기기에서 NoiseSuppressor 를 지원하면 지금 AudioRecord 세션에 보조로 붙인다.
     * AcousticEchoCanceler 와 마찬가지로 일부 기기는 MIC 소스에 효과를 걸지 못하거나 생성 중
     * 예외를 던지므로 Throwable 까지 잡고 절대 앱을 멈추지 않는다.
     */
    private void attachNoiseSuppressor(AudioRecord rec) {
        if (rec == null) {
            return;
        }
        releaseNoiseSuppressor();
        try {
            if (!NoiseSuppressor.isAvailable()) {
                Log.i(TAG, "NoiseSuppressor not available on this device");
                return;
            }
            NoiseSuppressor suppressor = NoiseSuppressor.create(rec.getAudioSessionId());
            if (suppressor == null) {
                Log.i(TAG, "NoiseSuppressor.create returned null");
                return;
            }
            suppressor.setEnabled(true);
            noiseSuppressor = suppressor;
            Log.i(TAG, "NoiseSuppressor attached, enabled=" + suppressor.getEnabled()
                    + " session=" + rec.getAudioSessionId());
        } catch (Throwable t) {
            Log.w(TAG, "NoiseSuppressor attach failed", t);
            releaseNoiseSuppressor();
        }
    }

    private void releaseNoiseSuppressor() {
        NoiseSuppressor suppressor = noiseSuppressor;
        noiseSuppressor = null;
        if (suppressor == null) {
            return;
        }
        try {
            suppressor.setEnabled(false);
        } catch (Throwable ignored) {
        }
        try {
            suppressor.release();
        } catch (Throwable ignored) {
        }
    }

    private void closeQuietly(AudioRecord rec) {
        releaseEchoCanceler();
        releaseNoiseSuppressor();
        if (rec == null) {
            return;
        }
        try {
            rec.stop();
        } catch (Exception ignored) {
        }
        try {
            rec.release();
        } catch (Exception ignored) {
        }
    }

    /** PCM16 little-endian 조각에서 가장 큰 진폭(0~32768). 기기 없이 계산하는 순수 함수. */
    public static int peakAmplitude(byte[] pcm, int length) {
        if (pcm == null) {
            return 0;
        }
        int count = Math.min(length, pcm.length);
        int peak = 0;
        for (int i = 0; i + 1 < count; i += 2) {
            int sample = (short) ((pcm[i] & 0xFF) | ((pcm[i + 1] & 0xFF) << 8));
            int abs = sample < 0 ? -sample : sample;
            if (abs > peak) {
                peak = abs;
            }
        }
        return peak;
    }

    public static String sourceName(int source) {
        if (source == MediaRecorder.AudioSource.VOICE_COMMUNICATION) {
            return "VOICE_COMMUNICATION";
        }
        if (source == MediaRecorder.AudioSource.MIC) {
            return "MIC";
        }
        return "source" + source;
    }

    private boolean startOutput() {
        if (outputOnlyMediaMode) {
            // 1.0.9 — 동영상 소리 번역: 시스템 기본 미디어 출력 트랙 하나만 연다.
            // USAGE_VOICE_COMMUNICATION 트랙(commTrack)을 아예 만들지 않아 이어폰이 통화 채널로 꺾이지 않는다.
            commTrack = null;
            mediaTrack = createTrack(false);
            if (mediaTrack == null) {
                return false;
            }
            mediaThread = startPlayer(mediaTrack, mediaQueue, "audio-play-media", true);
            return true;
        }
        commTrack = createTrack(true);
        mediaTrack = createTrack(false);
        boolean ok = false;
        if (commTrack != null) {
            commThread = startPlayer(commTrack, commQueue, "audio-play-comm", false);
            ok = true;
        }
        if (mediaTrack != null) {
            mediaThread = startPlayer(mediaTrack, mediaQueue, "audio-play-media", true);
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
        int bufferSize = outputBufferBytes(minBuffer);
        int usage = outputUsageFor(outputOnlyMediaMode, communication);
        AudioAttributes attributes = new AudioAttributes.Builder()
                .setUsage(usage)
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
        // 0.7.6 — 폰 내장 스피커 고정은 통역 상대방 트랙(media)과 폰 스피커 강제일 때만.
        // 일반 대화(comm)는 안경(SCO) → 블루투스 이어폰 순으로 따르고,
        // 0.7.7 — 둘 다 없으면 기본 라우팅(수화기) 대신 폰 아래쪽 스피커로 고정한다.
        applyPreferredDevice(track, communication);
        try {
            track.play();
        } catch (Exception e) {
            Log.e(TAG, "track.play failed", e);
            track.release();
            return null;
        }
        return track;
    }

    /**
     * 0.7.6 — 출력 트랙의 preferred device 정책(순수 함수 — 기기 없이 시험한다).
     *
     * @param communication          true=내 귀·일반 대화(commTrack), false=통역 상대방(mediaTrack)
     * @param glassesRoute           블루투스 통화(안경) 경로인지
     * @param forceSpeaker           사용자가 "폰 스피커: 강제"를 켰는지
     * @param bluetoothOutput        연결된 블루투스 오디오 출력(이어폰 등)이 있는지
     * @return {@link #PREFER_SPEAKER}, {@link #PREFER_BLUETOOTH}, {@link #PREFER_DEFAULT} 중 하나.
     *         0.7.7 — 안경도 블루투스 이어폰도 없으면 {@link #PREFER_SPEAKER}(수화기 아님)
     */
    public static int preferredTarget(boolean communication, boolean glassesRoute,
                                      boolean forceSpeaker, boolean bluetoothOutput) {
        return preferredTarget(communication, glassesRoute, forceSpeaker, bluetoothOutput, false);
    }

    /**
     * 1.0.6 — 유선 이어폰까지 고려한 preferred device 정책.
     * 블루투스 이어폰이 있으면 블루투스(기존 0.7.6), 없고 유선 이어폰·헤드셋이 있으면
     * 그 유선 장치로 보낸다(동시통역에서 한국어 번역을 내 귀에만 들려주기 위해).
     */
    public static int preferredTarget(boolean communication, boolean glassesRoute,
                                      boolean forceSpeaker, boolean bluetoothOutput,
                                      boolean wiredHeadset) {
        if (!communication) {
            // 통역 상대방용(외국어 번역) 트랙은 항상 폰 내장 스피커로 크게 나간다.
            return PREFER_SPEAKER;
        }
        if (forceSpeaker) {
            // 사용자가 폰 스피커 강제를 켰다 — 이어폰이 있어도 폰 스피커로.
            return PREFER_SPEAKER;
        }
        if (glassesRoute) {
            // 안경 통화(SCO) 기기는 AudioRouter 가 통신 기기로 지정한다 — 트랙은 기본 라우팅.
            return PREFER_DEFAULT;
        }
        if (bluetoothOutput) {
            // 일반 대화·운전: 연결된 블루투스 이어폰(Buds 등)으로.
            return PREFER_BLUETOOTH;
        }
        if (wiredHeadset) {
            // 1.0.6 — 블루투스 이어폰이 없고 유선 이어폰이 꽂혀 있으면 그 이어폰으로.
            return PREFER_WIRED;
        }
        // 0.7.7 — 안경도 블루투스 이어폰도 없을 때.
        // commTrack 은 USAGE_VOICE_COMMUNICATION 이라 기본 라우팅(null)로 두면
        // 안드로이드가 통화 장치인 수화기(TYPE_BUILTIN_EARPIECE)로 보낸다.
        // 폰 아래쪽 스피커(TYPE_BUILTIN_SPEAKER)로 고정해야 크게 들린다.
        return PREFER_SPEAKER;
    }

    /** 트랙 하나에 0.7.6 preferred device 정책을 적용한다(1.0.9 — outputOnly 는 항상 시스템 기본 미디어). */
    private void applyPreferredDevice(AudioTrack track, boolean communication) {
        if (track == null) {
            return;
        }
        if (outputOnlyMediaMode) {
            // 1.0.9 — 동영상 소리 번역: 이어폰이든 폰 스피커든 시스템 기본 미디어 출력으로 섞이게 둔다.
            try {
                boolean accepted = track.setPreferredDevice(null);
                Log.i(TAG, "playback-media track -> default media routing (system): " + accepted);
            } catch (Exception e) {
                Log.w(TAG, "playback-media setPreferredDevice(null) failed", e);
            }
            return;
        }
        AudioDeviceInfo bt = bluetoothOutput;
        AudioDeviceInfo wired = wiredOutput;
        int target = outputTargetFor(false, communication, communicationRoute, forceSpeaker,
                bt != null, wired != null);
        String name = communication ? "comm" : "counterpart";
        try {
            boolean accepted;
            String label;
            if (target == PREFER_SPEAKER) {
                AudioDeviceInfo speaker = findBuiltinSpeaker();
                if (speaker == null) {
                    return;
                }
                accepted = track.setPreferredDevice(speaker);
                label = "built-in speaker";
            } else if (target == PREFER_BLUETOOTH) {
                if (bt == null) {
                    accepted = track.setPreferredDevice(null);
                    label = "default routing (bluetooth gone)";
                } else {
                    accepted = track.setPreferredDevice(bt);
                    label = "bluetooth output(type=" + bt.getType() + ")";
                }
            } else if (target == PREFER_WIRED) {
                if (wired == null) {
                    accepted = track.setPreferredDevice(null);
                    label = "default routing (wired gone)";
                } else {
                    accepted = track.setPreferredDevice(wired);
                    label = "wired output(type=" + wired.getType() + ")";
                }
            } else {
                // 기본 라우팅 — 안경 SCO / 폰 스피커가 플랫폼 규칙대로 정해진다.
                accepted = track.setPreferredDevice(null);
                label = "default routing";
            }
            Log.i(TAG, name + " track -> " + label + ": " + accepted);
        } catch (Exception e) {
            Log.w(TAG, name + " setPreferredDevice failed", e);
        }
    }

    /**
     * 0.7.6 — 통역에서 "폰 스피커: 강제"를 켜고 끌 때 commTrack 의 출력 기기를 바로 맞춘다.
     * (안경 경로에서는 AudioRouter 가 통신 기기를 함께 바꾼다)
     */
    public void setForceSpeaker(boolean on) {
        if (forceSpeaker == on) {
            return;
        }
        forceSpeaker = on;
        applyPreferredDevice(commTrack, true);
    }

    /**
     * 0.7.8 — 대화 도중 AudioRouter 가 안경 경로를 켜거나(안경 연결)/끌 때(안경 해제)
     * 출력 정책을 즉시 다시 맞춘다. 마이크 소스는 처음 연 그대로 둔다.
     */
    public void setGlassesRoute(boolean glassesRoute) {
        if (communicationRoute == glassesRoute) {
            return;
        }
        communicationRoute = glassesRoute;
        refreshOutputDevices(true);
    }

    /** 0.7.8 — 지금 안경 경로(안경 통화 SCO)인지. */
    public boolean isGlassesRoute() {
        return communicationRoute;
    }

    public boolean isForceSpeaker() {
        return forceSpeaker;
    }

    /**
     * 0.7.6 — 지금 일반 대화 소리가 블루투스 이어폰(Buds 등)으로 나가는 상태인지.
     * 안경(SCO) 경로가 아니고, 폰 스피커 강제도 아니고, 블루투스 오디오 출력이 연결돼 있을 때 참.
     * 이때는 폰 스피커 에코가 마이크로 들어가지 않으므로 업링크를 잠그지 않는다(풀듀플렉스).
     */
    public boolean isBluetoothOutputActive() {
        return !communicationRoute && !forceSpeaker && bluetoothOutput != null;
    }

    /**
     * 1.0.6 — 지금 유선 이어폰·헤드셋(USB-C 포함)으로 소리가 나가는 상태인지.
     * 안경(SCO) 경로나 폰 스피커 강제 중에는 아니다.
     */
    public boolean isWiredHeadsetActive() {
        return !communicationRoute && !forceSpeaker && wiredOutput != null;
    }

    /**
     * 1.0.6 — 연결된 유선 이어폰·헤드셋 출력 장치 하나를 고른다(유선 헤드셋 > USB 헤드셋 > 유선 이어폰).
     * 없으면 null. 동시통역에서 내 귀(이어폰) 출력과 에코 잠금 해제 판단에 쓴다.
     */
    public static AudioDeviceInfo findWiredOutputDevice(Context context) {
        if (context == null) {
            return null;
        }
        try {
            AudioManager manager = (AudioManager) context.getApplicationContext()
                    .getSystemService(Context.AUDIO_SERVICE);
            if (manager == null) {
                return null;
            }
            AudioDeviceInfo best = null;
            for (AudioDeviceInfo info : manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
                int type = info.getType();
                if (!isWiredAudioOutputType(type)) {
                    continue;
                }
                if (best == null || wiredOutputRank(type) < wiredOutputRank(best.getType())) {
                    best = info;
                }
            }
            return best;
        } catch (Exception e) {
            Log.w(TAG, "findWiredOutputDevice failed", e);
            return null;
        }
    }

    /** 1.0.6 — 유선 이어폰으로 볼 출력 장치 종류인지(일반 유선 헤드셋·이어폰·USB 헤드셋). */
    public static boolean isWiredAudioOutputType(int type) {
        return type == AudioDeviceInfo.TYPE_WIRED_HEADSET
                || type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES
                || type == AudioDeviceInfo.TYPE_USB_HEADSET;
    }

    /** 1.0.6 — 유선 출력이 여러 개 보일 때 고르는 우선순위(작을수록 먼저: 마이크 있는 헤드셋 우선). */
    static int wiredOutputRank(int type) {
        if (type == AudioDeviceInfo.TYPE_WIRED_HEADSET) {
            return 0;
        }
        if (type == AudioDeviceInfo.TYPE_USB_HEADSET) {
            return 1;
        }
        if (type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES) {
            return 2;
        }
        return 9;
    }

    /**
     * 0.9.12 — 지금 블루투스 출력으로 잡아 둔 기기의 이름(제품명). 없으면 빈 문자열.
     * 오픈이어 AI 안경 판별(MicDiagnostics.isOpenEarGlasses)에 쓴다.
     */
    public String bluetoothOutputLabel() {
        AudioDeviceInfo info = bluetoothOutput;
        if (info == null) {
            return "";
        }
        try {
            CharSequence name = info.getProductName();
            return name == null ? "" : name.toString().trim();
        } catch (Throwable ignored) {
            return "";
        }
    }

    /**
     * 0.9.12 — 지금 소리가 오픈이어 AI 안경(W630T·AG66·HeyCyan·EyeVue 등 또는 저장해 둔 안경)으로
     * 나가는지. 안경 SCO 경로(communicationRoute)면 참이고, SCO 없이 A2DP 로만 붙어 있어도
     * 출력 기기 이름이나 저장된 안경 이름·주소로 안경을 알아본다.
     *
     * <p>같은 오픈이어 안경이라도 Galaxy Buds·AirPods 처럼 귀를 막는 이어폰은 false 여서
     * 풀듀플렉스를 켜면 그대로 말로 끊을 수 있다.
     */
    public boolean isGlassesBluetoothOutput(String savedGlassesName, String savedGlassesAddress) {
        return MicDiagnostics.isOpenEarGlasses(communicationRoute, bluetoothOutputLabel(),
                savedGlassesName, savedGlassesAddress);
    }

    /** 일반 대화(comm) 트랙에 적용할 preferred device 정책(진단·테스트용). */
    int commTrackTarget() {
        return preferredTarget(true, communicationRoute, forceSpeaker,
                bluetoothOutput != null, wiredOutput != null);
    }

    /** 통역 상대방(counterpart) 트랙에 적용할 preferred device 정책(진단·테스트용). */
    int counterpartTrackTarget() {
        return preferredTarget(false, communicationRoute, forceSpeaker, bluetoothOutput != null);
    }

    /**
     * 1.0.9 — media 트랙에 실제로 적용되는 preferred device 정책(진단·테스트용).
     * 동영상 소리 번역(outputOnlyMediaMode)이면 언제나 PREFER_DEFAULT(시스템 기본 미디어 출력)이고,
     * 그 밖에는 통역 상대방 트랙처럼 PREFER_SPEAKER(폰 스피커 고정)다.
     */
    int mediaTrackTarget() {
        return outputTargetFor(outputOnlyMediaMode, false, communicationRoute, forceSpeaker,
                bluetoothOutput != null, wiredOutput != null);
    }

    /**
     * 0.7.4 — 재생 트랙 버퍼 크기 계산. 기기 없이 시험하는 순수 함수.
     * minBuffer 는 AudioTrack.getMinBufferSize() 값(24kHz mono PCM16).
     * 0.9.8 — 최소 48,000바이트(약 1.0초)를 보장해 짧은 네트워크 지터로 소리가 끊기지 않게 한다.
     */
    static int outputBufferBytes(int minBuffer) {
        int base = minBuffer > 0 ? minBuffer : 4096;
        return Math.max(base * 4, TRACK_BUFFER_BYTES);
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

    /**
     * 재생 스레드. 0.7.4 — 큐가 비어 있던 뒤 들어온 첫 조각은 곧바로 쓰지 않고
     * 최대 120ms · 9,600바이트까지 프리버퍼에 모아 한 덩어리로 쓴 뒤, 큐에 남은 조각을
     * 쉬지 않고 이어서 쓴다. 이렇게 하면 네트워크가 조금 늦게 와도 AudioTrack 이 마르지 않는다.
     * 0.9.8 — 프리버퍼 180ms · 14,400바이트로 늘리고, 재생 중 drain() 이 150ms 안의 짧은 틈을
     * 기다렸다 이어 쓰게 했다. 재생 스레드는 오디오 우선순위로 올린다.
     */
    private Thread startPlayer(final AudioTrack track,
                               final LinkedBlockingQueue<byte[]> queue,
                               final String name,
                               final boolean media) {
        Thread thread = new Thread(new Runnable() {
            @Override
            public void run() {
                // 0.9.8 — RTSP 영상·UI 작업이 바쁠 때도 재생 스레드가 밀리지 않게 오디오 우선순위로 올린다.
                try {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO);
                } catch (Throwable ignored) {
                }
                while (running.get()) {
                    byte[] chunk;
                    try {
                        chunk = queue.poll(200, TimeUnit.MILLISECONDS);
                    } catch (InterruptedException e) {
                        break;
                    }
                    if (chunk == null) {
                        // 큐가 비어 있었다 = 다음 조각은 새 턴(또는 끊긴 뒤 이어진 말)의 시작.
                        continue;
                    }
                    long generation = interruptGeneration.get();
                    // 0.9.10 — 이 조각을 모으고 쓰고 drain 하는 동안은 스피커로 소리가 나가는 중이다.
                    setPlaying(media, true);
                    try {
                        byte[] burst;
                        try {
                            burst = collectBurst(queue, chunk, JITTER_PREBUFFER_BYTES,
                                    JITTER_PREBUFFER_MAX_WAIT_MS);
                        } catch (InterruptedException e) {
                            break;
                        }
                        if (interruptGeneration.get() != generation) {
                            // 모으는 사이 사용자가 말을 시작해 재생을 비웠다 → 모아 둔 조각을 버린다.
                            continue;
                        }
                        if (!write(track, burst, generation)) {
                            break;
                        }
                        if (!drain(track, queue, generation)) {
                            break;
                        }
                    } finally {
                        // 0.9.10 — drain 이 끝났다(유휴 한도 초과·인터럽트·종료). 이제 스피커에는
                        // 하드웨어 버퍼에 남은 소리만 있고, 그 꼬리는 lastWriteAtMs 로 판단한다.
                        setPlaying(media, false);
                    }
                }
                setPlaying(media, false);
            }
        }, name);
        thread.start();
        return thread;
    }

    private void setPlaying(boolean media, boolean playing) {
        if (media) {
            mediaPlaying = playing;
        } else {
            commPlaying = playing;
        }
    }

    /**
     * 0.9.10 — 지금(nowMs) 스피커로 소리가 나오고 있는지 판단하는 순수 함수.
     * <ul>
     *   <li>재생 스레드가 조각을 쓰거나 drain 중(commPlaying/mediaPlaying) → 소리 나오는 중</li>
     *   <li>아직 재생하지 않고 큐에 쌓여 있는 조각이 있음 → 소리 나올 예정</li>
     *   <li>마지막 쓰기(lastWriteAtMs) 뒤 tailMs 안 → AudioTrack 하드웨어 버퍼에 소리가 남아 있음</li>
     * </ul>
     */
    public static boolean playbackActive(boolean commPlaying, boolean mediaPlaying,
                                         boolean commQueued, boolean mediaQueued,
                                         long lastWriteAtMs, long nowMs, long tailMs) {
        if (commPlaying || mediaPlaying || commQueued || mediaQueued) {
            return true;
        }
        return lastWriteAtMs > 0L && nowMs - lastWriteAtMs < tailMs;
    }

    /**
     * 0.9.10 — 이 엔진이 지금 스피커로 소리를 내고 있는지(또는 tailMs 안에 냈는지).
     * LiveSessionService 가 turnComplete 뒤에도 마이크 업링크를 계속 잠글지 정하는 데 쓴다.
     */
    public boolean isPlaybackActive(long nowMs, long tailMs) {
        return playbackActive(commPlaying, mediaPlaying,
                !commQueue.isEmpty(), !mediaQueue.isEmpty(),
                lastWriteAtMs, nowMs, tailMs);
    }

    /**
     * 0.7.4 — 큐에 모인 조각을 목표 크기(targetBytes)나 대기 한도(maxWaitMs)까지 한 덩어리로 모은다.
     * 기기 없이 시험하는 순수 로직. 대기 시간은 실제 시간(System.nanoTime)으로 잰다.
     * 0.9.8 — 이미 큐에 쌓여 바로 돌아온 폴링은 기다린 횟수에 세지 않는다. 그래야 목표
     * (14,400바이트 = 7.5조각)까지 폴링 상한에 걸리지 않고 다 모은다. 기다렸는데 빈 폴링만 센다.
     */
    static byte[] collectBurst(LinkedBlockingQueue<byte[]> queue, byte[] first,
                              int targetBytes, int maxWaitMs) throws InterruptedException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (first != null && first.length > 0) {
            out.write(first, 0, first.length);
        }
        long deadline = System.nanoTime() + Math.max(0, maxWaitMs) * 1_000_000L;
        // 기기 시계가 멈춰 있어도(테스트 환경 등) 끝나도록 빈 대기 횟수도 함께 제한한다.
        int maxWaitPolls = Math.max(1, Math.max(0, maxWaitMs) / 40 + 1);
        int waitPolls = 0;
        while (out.size() < targetBytes && waitPolls < maxWaitPolls) {
            long leftNs = deadline - System.nanoTime();
            if (leftNs <= 0L) {
                break;
            }
            long waitMs = Math.min(Math.max(1L, leftNs / 1_000_000L), 40L);
            byte[] more = queue.poll(waitMs, TimeUnit.MILLISECONDS);
            if (more != null && more.length > 0) {
                out.write(more, 0, more.length);
            } else {
                waitPolls++;
            }
        }
        return out.toByteArray();
    }

    /**
     * 0.9.8 — 큐에 이미 도착해 있는 조각을 쉬지 않고 이어서 쓴다.
     * 0.9.10 — DRAIN_IDLE_TIMEOUT_MS(450ms) 안의 짧은 웹소켓 틈은 기다렸다가 새 조각이 오는
     * 즉시 이어 쓰고, 450ms 넘게 조용할 때만 말이 끝난 것으로 보고 다음 말을 기다린다.
     */
    private boolean drain(AudioTrack track, LinkedBlockingQueue<byte[]> queue, final long generation) {
        if (track == null) {
            return true;
        }
        final PcmTrackWriter trackWriter = new AudioTrackPcmWriter(track);
        return drainQueue(queue, generation, interruptGeneration, running, new PcmWriter() {
            @Override
            public boolean write(byte[] pcm) {
                return writePcm(trackWriter, pcm, generation, interruptGeneration, running);
            }
        });
    }

    /**
     * 0.9.8 — drain() 의 핵심 로직(기기 없이 시험할 수 있게 분리).
     * <ul>
     *   <li>조각이 이미 있으면 바로 쓰고, 없으면 DRAIN_POLL_STEP_MS(40ms) 씩만 기다리며
     *       interruptGeneration·running 을 확인한다(대기가 450ms 로 길어도 인터럽트는 40ms 안에 알아챈다).</li>
     *   <li>DRAIN_IDLE_TIMEOUT_MS(450ms) 동안 새 조각이 없으면 true 를 돌려주어 바깥 루프가
     *       다음 말을 기다리게 한다. 450ms 보다 짧은 틈은 drain 안에서 바로 이어 쓴다.</li>
     *   <li>interruptGeneration 이 바뀌면 남은 조각을 버리고 true(다음 말 대기)를 돌려준다.</li>
     *   <li>running 이 꺼지면(또는 interrupt) false 를 돌려주어 재생 스레드를 끝낸다.</li>
     * </ul>
     */
    static boolean drainQueue(LinkedBlockingQueue<byte[]> queue, long generation,
                              AtomicLong interruptGeneration, AtomicBoolean running,
                              PcmWriter writer) {
        long idleTimeoutNs = DRAIN_IDLE_TIMEOUT_MS * 1_000_000L;
        long lastChunkNs = System.nanoTime();
        int emptyPolls = 0;
        while (running.get()) {
            if (interruptGeneration.get() != generation) {
                // 쓰는 도중 interrupted 신호가 왔다 → 남은 조각은 버리고 다음 말을 기다린다.
                queue.clear();
                return true;
            }
            byte[] next;
            try {
                next = queue.poll(DRAIN_POLL_STEP_MS, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                return false;
            }
            if (next != null) {
                if (interruptGeneration.get() != generation) {
                    // 기다리던 사이 interrupted 신호가 왔다 → 방금 받은 조각도 쓰지 않고 버린다.
                    queue.clear();
                    return true;
                }
                emptyPolls = 0;
                lastChunkNs = System.nanoTime();
                if (next.length == 0) {
                    continue;
                }
                if (!writer.write(next)) {
                    return false;
                }
                continue;
            }
            // 이번 폴링(≤40ms) 동안 새 조각이 없었다.
            emptyPolls++;
            long idleNs = System.nanoTime() - lastChunkNs;
            if (idleNs >= idleTimeoutNs
                    || emptyPolls * DRAIN_POLL_STEP_MS >= DRAIN_IDLE_TIMEOUT_MS) {
                // 이만큼 조용하면 말이 끝난 것으로 본다(다음 말 첫 조각은 collectBurst 로 완충).
                return true;
            }
        }
        return false;
    }

    /**
     * 0.9.9 — 실제 AudioTrack 을 writePcm() 이 쓰는 경계로 감싼다.
     * 0.9.8 처럼 트랙이 멈춰 있으면 다시 play() 하고, 쓰기 오류 뒤에도 play() 로 살려 본다.
     */
    private final class AudioTrackPcmWriter implements PcmTrackWriter {
        private final AudioTrack track;

        AudioTrackPcmWriter(AudioTrack track) {
            this.track = track;
        }

        @Override
        public int write(byte[] pcm, int offset, int length) {
            int written = track.write(pcm, offset, length);
            if (written > 0) {
                // 0.9.10 — 마지막으로 소리가 트랙 버퍼에 들어간 시각(꼬리 판단용).
                lastWriteAtMs = SystemClock.elapsedRealtime();
            }
            return written;
        }

        @Override
        public void resumeIfNeeded() {
            playIfNotPlaying();
        }

        @Override
        public void recover() {
            playIfNotPlaying();
        }

        private void playIfNotPlaying() {
            try {
                if (track.getPlayState() != AudioTrack.PLAYSTATE_PLAYING) {
                    track.play();
                }
            } catch (Exception ignored) {
            }
        }
    }

    /**
     * 0.9.9 — 한 덩어리(pcm)를 트랙에 쓰는 핵심 로직(기기 없이 시험할 수 있게 분리).
     *
     * 0.9.8 write() 는 AudioTrack.write() 가 0 을 돌려주면(버퍼가 차 있거나 트랙이 멈칫하는 순간 —
     * 블루투스 SCO·삼성 폰·interruptPlayback() 직후 등에서 흔하다) 곧바로 false 를 돌려주었고,
     * startPlayer() 는 false 를 받으면 break 로 재생 스레드(commThread/mediaThread)를 영구히 끝냈다.
     * 그 뒤로는 채팅 글자만 오가고 소리는 다시 나오지 않았다.
     * <ul>
     *   <li>written == 0 → WRITE_RETRY_SLEEP_MS(10ms) 쉬며 WRITE_RETRY_MAX(20)번까지 다시 시도한다.
     *       기다리는 동안 interruptGeneration 이 바뀌면(사용자 말로 끊김) 남은 조각을 버리고 true —
     *       재생 스레드는 살려 둔다. running 이 꺼지면 false(스레드 종료).</li>
     *   <li>재시도를 다 쓰고도 계속 0 이면 그 조각만 건너뛰고 true — 스레드를 죽이지 않는다.</li>
     *   <li>written &lt; 0(오류 코드)이나 예외면 경고를 남기고 track.play() 로 다시 살려 본 뒤
     *       true — 일시적 오류로 재생 스레드를 영구히 끝내지 않는다.</li>
     * </ul>
     *
     * @return true = 재생 스레드 계속 진행(성공·건너뜀·인터럽트로 버림), false = running 이 꺼져 종료
     */
    static boolean writePcm(PcmTrackWriter writer, byte[] pcm, long generation,
                            AtomicLong interruptGeneration, AtomicBoolean running) {
        if (pcm == null || pcm.length == 0) {
            return true;
        }
        if (writer == null) {
            // 0.9.9 — 트랙이 없어도 재생 스레드를 죽이지 않는다.
            return true;
        }
        int offset = 0;
        int zeroRetries = 0;
        while (offset < pcm.length) {
            if (!running.get()) {
                return false;
            }
            if (interruptGeneration.get() != generation) {
                // 사용자가 말을 시작해 재생을 비웠다 → 남은 조각은 버리고 스레드는 살려 둔다.
                return true;
            }
            int written;
            try {
                writer.resumeIfNeeded();
                written = writer.write(pcm, offset, pcm.length - offset);
            } catch (Exception e) {
                Log.w(TAG, "write failed", e);
                written = -1;
            }
            if (written > 0) {
                offset += written;
                zeroRetries = 0;
                continue;
            }
            if (written == 0) {
                zeroRetries++;
                if (zeroRetries > WRITE_RETRY_MAX) {
                    Log.w(TAG, "write returned 0 " + zeroRetries + " times — skipping chunk ("
                            + (pcm.length - offset) + " bytes), keeping playback thread alive");
                    return true;
                }
                try {
                    Thread.sleep(WRITE_RETRY_SLEEP_MS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return true;
                }
                continue;
            }
            // written < 0 — 일시적 오류(버퍼·트랙 전환·ERROR_DEAD_OBJECT 등). 재생 스레드는 끝내지 않는다.
            Log.w(TAG, "write error: " + written + " (" + offset + "/" + pcm.length
                    + ") — recovering, keeping playback thread alive");
            try {
                writer.recover();
            } catch (Exception ignored) {
            }
            return true;
        }
        return true;
    }

    /**
     * 0.9.9 — 한 덩어리를 트랙에 쓴다. 반환값 false 는 running 이 꺼졌을 때뿐이다.
     * (0 은 재시도·건너뜀, 음수 오류는 경고·복구 뒤 계속)
     */
    private boolean write(AudioTrack track, byte[] pcm, long generation) {
        if (track == null) {
            return true;
        }
        return writePcm(new AudioTrackPcmWriter(track), pcm, generation, interruptGeneration, running);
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
        // 1.0.9 — 동영상 소리 번역(outputOnly)은 항상 미디어 출력 하나뿐이다(통화 경로로 돌아가지 않는다).
        if (outputOnlyMediaMode) {
            route = OUTPUT_MEDIA;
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

    /** 지금 마이크 입력을 제미나이로 보내지 않고 있는지(화면 진단 표시용). */
    public boolean isUplinkMuted() {
        return uplinkMuted;
    }

    /** 최근 windowMs 안에 말소리 크기의 입력이 들어왔는지. */
    public boolean isHeardRecently(long nowMs, long windowMs) {
        long last = lastVoiceAtMs;
        return last > 0L && nowMs - last <= windowMs;
    }

    /** 지금 쓰는 마이크 소스(MediaRecorder.AudioSource.*). */
    public int inputSource() {
        return inputSource;
    }

    /** 마지막으로 읽은 조각의 최대 진폭. */
    public int lastPeak() {
        return inputPeak;
    }

    /**
     * 0.7.4 — 모델 오디오 조각을 재생 큐에 넣는다. OkHttp 수신 스레드에서 바로 불린다
     * (LiveSessionService.onModelAudio → play). 메인 스레드를 거치지 않으므로
     * 화면이 바빠도 소리 조각이 늦게 큐에 들어가지 않는다.
     */
    public void play(byte[] pcm) {
        if (pcm == null || pcm.length == 0 || !running.get()) {
            return;
        }
        if (outputOnlyMediaMode) {
            // 1.0.9 — 동영상 소리 번역은 반드시 시스템 기본 미디어 트랙(USAGE_MEDIA, preferredDevice=null)으로.
            if (mediaTrack != null) {
                mediaQueue.offer(pcm);
            }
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
        // 프리버퍼에 모으던 조각도 버리게 세대를 올린다(끊긴 말이 뒤늦게 들리지 않게).
        interruptGeneration.incrementAndGet();
        commQueue.clear();
        mediaQueue.clear();
        flush(commTrack);
        flush(mediaTrack);
        // 0.9.10 — 버퍼를 비웠으니 남은 소리 없음(꼬리 때문에 마이크가 늦게 열리지 않게).
        lastWriteAtMs = 0L;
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
        // 0.7.8 — 장치 콜백부터 해제해 stop 뒤에는 어떤 장치 변화에도 반응하지 않게 한다.
        unregisterDeviceCallback();
        running.set(false);
        uplinkMuted = false;
        inputPeak = 0;
        lastVoiceAtMs = 0L;
        commPlaying = false;
        mediaPlaying = false;
        lastWriteAtMs = 0L;
        forceSpeaker = false;
        bluetoothOutput = null;
        bluetoothOutputKey = "";
        wiredOutput = null;
        wiredOutputKey = "";
        outputOnlyMediaMode = false;

        if (recordThread != null) {
            recordThread.interrupt();
            recordThread = null;
        }
        AudioRecord rec;
        synchronized (inputLock) {
            rec = record;
            record = null;
        }
        closeQuietly(rec);
        releaseEchoCanceler();
        releaseNoiseSuppressor();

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
