package com.kangseongsig.w630t;

import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.ByteString;

/**
 * 개인 Gemini API 키로 Gemini Live(BidiGenerateContent) WebSocket 에 직접 붙는 클라이언트.
 *
 * - 입력: 16kHz mono PCM16 을 realtimeInput.audio 로 계속 보낸다 (mimeType audio/pcm;rate=16000)
 * - 출력: serverContent.modelTurn.parts[].inlineData 로 24kHz mono PCM16 이 온다
 * - 세션: sessionResumption 핸들로 끊김/세션 교체(goAway) 후 이어서 재연결한다
 * - 120초 무입력 타임아웃을 피하려고 조용할 때 40ms 무음을 주기적으로 보낸다
 */
public class GeminiLiveClient {

    private static final String TAG = "GeminiLive";
    private static final String HOST = "generativelanguage.googleapis.com";
    private static final String PATH =
            "/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent";

    private static final int MAX_RECONNECT = 6;
    private static final long KEEPALIVE_IDLE_MS = 45_000L;
    private static final int SILENCE_BYTES = 1280; // 40ms @ 16kHz mono PCM16
    /**
     * 0.7.3 — 연결(WebSocket 열기 + setupComplete)이 이 시간 안에 끝나지 않으면 실패로 알린다.
     * 0.7.2 의 10초는 LTE 처럼 느린 회선에서 핸드셰이크 도중 끊겨 버려 25초로 늘렸다.
     * (OkHttp connectTimeout 15초는 그대로 둔다)
     */
    static final long SETUP_TIMEOUT_MS = 25_000L;

    /** 0.7.3 — 지금 어느 연결 단계에서 기다리는 중인지. */
    static final int STAGE_SOCKET = 0;
    static final int STAGE_SETUP = 1;

    /** 0.7.3 — 화면 상태 줄에 보여 줄 단계별 연결 문구. */
    static final String CONNECT_TEXT_SOCKET = "연결 중 (서버 접속)...";
    static final String CONNECT_TEXT_SETUP = "연결 중 (초기화 응답 대기)...";

    public interface Listener {
        void onLiveState(String status);

        void onReady();

        void onModelAudio(byte[] pcm24k);

        void onInputTranscript(String text);

        void onOutputTranscript(String text);

        void onInterrupted();

        void onTurnComplete();

        void onToolCall(String id, String name, String argsJson);

        void onError(String message);

        /**
         * 0.7.1 — 자동 재연결까지 모두 실패해 세션이 끝났다.
         * 부른 쪽은 마이크를 놓고 호출 대기로 돌아가야 한다(먹통으로 남기지 않게).
         */
        default void onDisconnected() {
        }

        /**
         * 0.7.2 — 연결 실패로 세션을 끝낸다. reason 은 화면 상태 줄에 보여 줄 짧은 원인
         * (예: "연결 실패 — HTTP 403", "연결 실패 — 서버 접속 지연(25초)",
         * "연결 실패 — 초기화 응답 지연(25초)").
         */
        default void onDisconnected(String reason) {
            onDisconnected();
        }
    }

    private final String apiKey;
    /** 0.7.4 — 연결 실패 시 gemini-3.8-live 로 한 번 바꿔 볼 수 있게 final 을 뺐다. */
    private volatile String model;
    /** 0.7.4 — 모델을 바꿔 다시 연결해 봤는지(한 번만). */
    private volatile boolean modelFallbackTried = false;
    private final String systemPrompt;
    private final String voiceName;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final OkHttpClient http;

    private WebSocket socket;
    private volatile boolean ready = false;
    private volatile boolean stopped = true;
    private volatile String resumptionHandle = null;
    private volatile long lastSendMs = 0L;
    private volatile boolean useTools;
    /**
     * 1.0.6 — 동시통역(듣기 전용) 세션일 때만 켠다. 켜면 setup 에
     * {@code realtimeInputConfig.automaticActivityDetection} 으로 짧은 말 끝 감지(250ms)를 보내
     * 문장이 끝나기 전에도 빠르게 번역이 나오게 한다. 자유 대화·대면 통역·운전 모드에서는 false 라
     * setup 에 이 필드를 보내지 않는다(기존 동작 그대로).
     */
    private volatile boolean lowLatencyVad;
    /**
     * 1.0.9 — 📺 동영상 소리 번역(연속 대사)용 VAD 설정.
     * lowLatencyVad 와 함께 true 면 silenceDurationMs 400ms · END_SENSITIVITY_LOW 로 문장 사이 틈을
     * 조금 더 기다리고, activityHandling = NO_INTERRUPTION 으로 번역 중 새 대사가 들어와도
     * 모델 응답이 끊기지 않게 한다(연속 동영상 소리에서 턴이 자주 끊겨 번역이 멈추던 문제).
     */
    private volatile boolean playbackVad;
    /** 1.0.9 — playbackVad 의 activityHandling=NO_INTERRUPTION 을 setup 에 집어넣을지(서버가 거부하면 떼고 재시도). */
    private volatile boolean playbackNoInterruption;
    private int attempt = 0;

    /** 1.0.6 — 동시통역용 저지연 VAD(말 끝 감지) 설정 값. Gemini Live API v1beta 스키마 기준. */
    static final String VAD_START_SENSITIVITY = "START_SENSITIVITY_HIGH";
    static final String VAD_END_SENSITIVITY = "END_SENSITIVITY_HIGH";
    static final int VAD_PREFIX_PADDING_MS = 100;
    static final int VAD_SILENCE_DURATION_MS = 250;
    /** 1.0.9 — 동영상 소리 번역용: 말 끝을 덜 민감하게 보고(연속 대사 흐름 유지) 400ms 틈을 기다린다. */
    static final String VAD_PLAYBACK_END_SENSITIVITY = "END_SENSITIVITY_LOW";
    static final int VAD_PLAYBACK_SILENCE_DURATION_MS = 400;
    /** 1.0.9 — 새 대사가 들어와도 모델 응답을 끊지 않는다(기본 START_OF_ACTIVITY_INTERRUPTS 는 바로 끊음). */
    static final String ACTIVITY_HANDLING_NO_INTERRUPTION = "NO_INTERRUPTION";
    /** setup 오류 때 설정을 떼고 다시 시도하는 동작: 없음 / 동시통역 VAD 를 뗌 / 도구를 뗌 / activityHandling 만 뗌. */
    static final int SETUP_FALLBACK_NONE = 0;
    static final int SETUP_FALLBACK_DROP_VAD = 1;
    static final int SETUP_FALLBACK_DROP_TOOLS = 2;
    static final int SETUP_FALLBACK_DROP_ACTIVITY_HANDLING = 3;
    /** 0.7.2 — 이전 소켓의 늦게 오는 콜백을 무시하기 위한 세대 번호. */
    private volatile int socketGeneration = 0;
    /** 0.7.3 — 지금 어느 단계에서 기다리는지(서버 접속 → 초기화 응답 대기). */
    private volatile int connectStage = STAGE_SOCKET;

    /**
     * 0.7.3 — setupComplete 가 25초 안에 오지 않으면 어느 단계에서 멈췄는지 알려 주고 실패로 끝낸다.
     * 0.7.4 — 예전 기본 모델(gemini-live-1)이었다면 실패로 끝내기 전에 gemini-3.8-live 로 한 번 더 시도한다.
     */
    private final Runnable setupTimeout = new Runnable() {
        @Override
        public void run() {
            if (stopped || ready) {
                return;
            }
            boolean setupSent = connectStage == STAGE_SETUP;
            Log.w(TAG, "setup timeout (" + SETUP_TIMEOUT_MS + "ms, stage=" + connectStageText(setupSent) + ")");
            failConnect(timeoutShortReason(setupSent), timeoutDetail(setupSent), true);
        }
    };

    /** 0.7.3 — 단계별 연결 상태 문구. setupSent=false 면 서버 접속 중, true 면 초기화 응답 대기 중. */
    static String connectStageText(boolean setupSent) {
        return setupSent ? CONNECT_TEXT_SETUP : CONNECT_TEXT_SOCKET;
    }

    /** 0.7.3 — 25초 시간 초과 시 어느 단계에서 멈췄는지 한눈에 보이게 짧은 원인을 만든다. */
    static String timeoutShortReason(boolean setupSent) {
        return setupSent ? "초기화 응답 지연(25초)" : "서버 접속 지연(25초)";
    }

    /** 0.7.3 — 시간 초과 상세 안내(어느 단계에서 멈췄는지와 확인할 것). */
    static String timeoutDetail(boolean setupSent) {
        if (setupSent) {
            return "Gemini 연결 시간 초과 — 초기화 응답 지연: 서버에는 접속했지만 "
                    + "25초 안에 초기화 응답(setupComplete)이 오지 않았습니다. "
                    + "인터넷 연결과 API 키·모델 설정을 확인해 주세요.";
        }
        return "Gemini 연결 시간 초과 — 서버 접속 지연: 25초 안에 서버에 접속하지 못했습니다. "
                + "인터넷 연결(LTE/Wi-Fi)을 확인해 주세요.";
    }

    private final Runnable keepAlive = new Runnable() {
        @Override
        public void run() {
            if (stopped) {
                return;
            }
            if (ready && System.currentTimeMillis() - lastSendMs > KEEPALIVE_IDLE_MS) {
                sendAudio(new byte[SILENCE_BYTES], SILENCE_BYTES);
            }
            main.postDelayed(this, 15_000L);
        }
    };

    public GeminiLiveClient(String apiKey, String model, String systemPrompt, String voiceName,
                            boolean toolsEnabled, Listener listener) {
        this(apiKey, model, systemPrompt, voiceName, toolsEnabled, false, listener);
    }

    /**
     * 1.0.6 — lowLatencyVad 가 true 면 setup 에 실시간 입력 VAD 설정(realtimeInputConfig)을 붙인다.
     * 동시통역(듣기 전용) 세션에서만 true 로 만들고, 다른 모드·기존 호출은 위 생성자를 쓴다.
     */
    public GeminiLiveClient(String apiKey, String model, String systemPrompt, String voiceName,
                            boolean toolsEnabled, boolean lowLatencyVad, Listener listener) {
        this(apiKey, model, systemPrompt, voiceName, toolsEnabled, lowLatencyVad, false, listener);
    }

    /**
     * 1.0.9 — playbackVad 가 true 면(동영상 소리 번역) 연속 대사에 맞는 VAD 설정
     * (400ms·END_SENSITIVITY_LOW + activityHandling=NO_INTERRUPTION)을 setup 에 붙인다.
     */
    public GeminiLiveClient(String apiKey, String model, String systemPrompt, String voiceName,
                            boolean toolsEnabled, boolean lowLatencyVad, boolean playbackVad,
                            Listener listener) {
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.model = (model == null || model.trim().isEmpty()) ? Prefs.DEFAULT_MODEL : model.trim();
        this.systemPrompt = systemPrompt == null ? "" : systemPrompt.trim();
        this.voiceName = voiceName == null ? "" : voiceName.trim();
        this.useTools = toolsEnabled;
        this.lowLatencyVad = lowLatencyVad;
        this.playbackVad = lowLatencyVad && playbackVad;
        this.playbackNoInterruption = this.playbackVad;
        this.listener = listener;
        // 0.9.5 — 안경 실시간 화면 AP 모드(안경 핫스팟) 중에도 Gemini Live WebSocket 이 5G/LTE 로
        // 나가도록 셀룰러 소켓 팩토리·DNS 를 붙인다. 셀룰러가 없으면 기본망으로 동작한다.
        this.http = CellularNetworkHelper.applyTo(new OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .pingInterval(20, TimeUnit.SECONDS))
                .build();
    }

    /** 0.9.5 — 시험용: 이 클라이언트가 쓰는 OkHttp(5G/LTE 우회 배선 확인). */
    OkHttpClient httpClient() {
        return http;
    }

    public void connect() {
        stopped = false;
        attempt = 0;
        main.removeCallbacks(keepAlive);
        main.postDelayed(keepAlive, 15_000L);
        openSocket();
    }

    public boolean isReady() {
        return ready;
    }

    public void sendText(String text) {
        WebSocket ws = socket;
        if (!ready || ws == null || text == null || text.trim().isEmpty()) {
            return;
        }
        try {
            JSONObject realtime = new JSONObject();
            realtime.put("text", text);
            JSONObject root = new JSONObject();
            root.put("realtimeInput", realtime);
            send(root.toString());
        } catch (Exception e) {
            Log.w(TAG, "sendText failed", e);
        }
    }

    public void sendAudio(byte[] pcm16, int length) {
        WebSocket ws = socket;
        if (!ready || ws == null || pcm16 == null || length <= 0) {
            return;
        }
        try {
            JSONObject blob = new JSONObject();
            blob.put("mimeType", "audio/pcm;rate=16000");
            blob.put("data", Base64.encodeToString(pcm16, 0, length, Base64.NO_WRAP));
            JSONObject realtime = new JSONObject();
            realtime.put("audio", blob);
            JSONObject root = new JSONObject();
            root.put("realtimeInput", realtime);
            ws.send(root.toString());
            lastSendMs = System.currentTimeMillis();
        } catch (Exception e) {
            Log.w(TAG, "sendAudio failed", e);
        }
    }

    /**
     * 안경 카메라로 찍은 정지 사진 한 장과 질문을 Live 세션에 넣는다.
     *
     * 1.0.11 — 예전에는 realtimeInput.video(사진) 를 보낸 직후 realtimeInput.text(질문) 를 따로 보냈다.
     * realtimeInput 은 "지금 흐르는 입력"이라 서버가 다음 입력(말·활동 감지)을 기다리며 첫 질문에
     * 답하지 않고 사진을 놓치는 일이 있었다(실기기: 한 번 물으면 답이 없고 다시 물어야 답했다).
     * 지금은 Live API(BidiGenerateContent) 규격대로 clientContent 의 turns 로 {사진 + 질문} 한 차례를
     * 만들고 turnComplete=true 로 "이 턴은 완료됐다"고 표시해 보내, 서버가 그 턴을 바로 처리해 답하게 한다.
     */
    public boolean sendImage(byte[] jpeg, String question) {
        WebSocket ws = socket;
        if (!ready || ws == null || jpeg == null || jpeg.length == 0) {
            return false;
        }
        try {
            ws.send(buildImageTurn(jpeg, question));
            lastSendMs = System.currentTimeMillis();
            Log.i(TAG, "sent image turn to live session: " + jpeg.length + " bytes");
            return true;
        } catch (Exception e) {
            Log.w(TAG, "sendImage failed", e);
            return false;
        }
    }

    /**
     * 1.0.11 — 정지 사진 + 질문을 하나의 완료된 사용자 턴(clientContent, turnComplete=true)으로 만든다.
     *
     * <pre>{"clientContent":{"turns":[{"role":"user","parts":[
     *     {"inlineData":{"mimeType":"image/jpeg","data":"..."}}, {"text":"..."}]}],
     *     "turnComplete":true}}</pre>
     */
    static String buildImageTurn(byte[] jpeg, String question) throws Exception {
        JSONObject inline = new JSONObject();
        inline.put("mimeType", "image/jpeg");
        inline.put("data", Base64.encodeToString(jpeg, Base64.NO_WRAP));
        JSONObject imagePart = new JSONObject();
        imagePart.put("inlineData", inline);
        JSONObject textPart = new JSONObject();
        textPart.put("text", (question == null || question.trim().isEmpty()
                ? "방금 안경 카메라로 찍은 사진을 보고 짧게 답해 줘."
                : "방금 안경 카메라로 찍은 사진입니다. " + question.trim()));
        JSONObject turn = new JSONObject();
        turn.put("role", "user");
        turn.put("parts", new JSONArray().put(imagePart).put(textPart));
        JSONObject content = new JSONObject();
        content.put("turns", new JSONArray().put(turn));
        content.put("turnComplete", true);
        JSONObject root = new JSONObject();
        root.put("clientContent", content);
        return root.toString();
    }

    /**
     * 폰 카메라가 주기적으로 잡은 한 장을 질문 없이 보낸다(실시간으로 보며 대화).
     * 모델은 계속 들어오는 사진을 문맥으로 보고, 사용자가 말을 걸면 그때 답한다.
     */
    public boolean sendVideoFrame(byte[] jpeg) {
        return sendRealtimeVideo(jpeg);
    }

    private boolean sendRealtimeVideo(byte[] jpeg) {
        WebSocket ws = socket;
        if (!ready || ws == null || jpeg == null || jpeg.length == 0) {
            return false;
        }
        try {
            JSONObject blob = new JSONObject();
            blob.put("mimeType", "image/jpeg");
            blob.put("data", Base64.encodeToString(jpeg, Base64.NO_WRAP));
            JSONObject realtime = new JSONObject();
            realtime.put("video", blob);
            JSONObject root = new JSONObject();
            root.put("realtimeInput", realtime);
            ws.send(root.toString());
            lastSendMs = System.currentTimeMillis();
            return true;
        } catch (Exception e) {
            Log.w(TAG, "sendRealtimeVideo failed", e);
            return false;
        }
    }

    public void close() {
        stopped = true;
        ready = false;
        socketGeneration++;
        main.removeCallbacks(setupTimeout);
        main.removeCallbacksAndMessages(null);
        WebSocket ws = socket;
        socket = null;
        if (ws != null) {
            try {
                ws.close(1000, "bye");
            } catch (Exception ignored) {
            }
        }
        try {
            http.dispatcher().executorService().shutdown();
        } catch (Exception ignored) {
        }
    }

    private void send(String text) {
        WebSocket ws = socket;
        if (ws != null) {
            ws.send(text);
        }
    }

    private void openSocket() {
        if (stopped) {
            return;
        }
        final int gen = ++socketGeneration;
        connectStage = STAGE_SOCKET;
        listener.onLiveState(CONNECT_TEXT_SOCKET);
        main.removeCallbacks(setupTimeout);
        main.postDelayed(setupTimeout, SETUP_TIMEOUT_MS);
        String url = "https://" + HOST + PATH + "?key=" + apiKey;
        Request request = new Request.Builder().url(url).build();
        WebSocket ws = http.newWebSocket(request, new WebSocketListener() {
            @Override
            public void onOpen(WebSocket webSocket, Response response) {
                if (gen != socketGeneration || stopped) {
                    return;
                }
                Log.i(TAG, "onOpen");
                // 0.7.2 — setup 초기화·전송 중 예외도 놓치지 않고 실패로 알린다.
                try {
                    if (!webSocket.send(buildSetup())) {
                        throw new IllegalStateException("setup send queue full");
                    }
                    // 0.7.3 — 소켓이 열려 setup 을 보냈으니 이제부터는 초기화 응답을 기다린다.
                    connectStage = STAGE_SETUP;
                    listener.onLiveState(CONNECT_TEXT_SETUP);
                } catch (Throwable t) {
                    Log.e(TAG, "setup send failed", t);
                    failConnect("초기화 오류",
                            "Gemini 연결 초기화에 실패했습니다: "
                                    + (t.getMessage() == null ? String.valueOf(t) : t.getMessage()));
                }
            }

            @Override
            public void onMessage(WebSocket webSocket, String text) {
                if (gen != socketGeneration) {
                    return;
                }
                handleMessage(text);
            }

            @Override
            public void onMessage(WebSocket webSocket, ByteString bytes) {
                if (gen != socketGeneration) {
                    return;
                }
                handleMessage(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
            }

            @Override
            public void onClosing(WebSocket webSocket, int code, String reason) {
                if (gen != socketGeneration) {
                    return;
                }
                ready = false;
            }

            @Override
            public void onClosed(WebSocket webSocket, int code, String reason) {
                if (gen != socketGeneration || stopped) {
                    return;
                }
                boolean wasReady = ready;
                ready = false;
                socket = null;
                // 1.0.6 — 초기화(setup) 단계에서 서버가 연결을 닫아 버렸다면 새 설정(VAD 등)을 떼고
                // 안전한 기본 setup 으로 한 번 더 시도한다.
                if (!wasReady && retryWithSafeSetup("closed " + code)) {
                    return;
                }
                scheduleReconnect("서버 종료 (" + code + ")");
            }

            @Override
            public void onFailure(WebSocket webSocket, Throwable t, Response response) {
                if (gen != socketGeneration || stopped) {
                    return;
                }
                ready = false;
                socket = null;
                if (response != null && isFatalHttp(response.code())) {
                    // API 키·모델 이름처럼 다시 시도해도 결과가 같은 오류는 원인을 바로 보여 준다.
                    String detail = httpFailureMessage(response.code());
                    String reason = t != null && t.getMessage() != null ? t.getMessage() : "";
                    // 0.7.4 — 모델 이름이 문제일 수 있는 오류(400·404)는 다른 모델로 한 번 더 시도한다.
                    failConnect("HTTP " + response.code(),
                            detail + (reason.isEmpty() ? "" : " (" + reason + ")"),
                            response.code() == 400 || response.code() == 404);
                    return;
                }
                String detail = response != null
                        ? ("HTTP " + response.code())
                        : (t != null ? String.valueOf(t.getMessage()) : "알 수 없음");
                scheduleReconnect(detail);
            }
        });
        socket = ws;
    }

    /** 400·401·403·404 처럼 원인이 분명해 재시도해도 소용없는 HTTP 오류. */
    static boolean isFatalHttp(int code) {
        return code == 400 || code == 401 || code == 403 || code == 404;
    }

    /** 연결 실패(HTTP 코드)를 사용자에게 보여 줄 문장으로. */
    static String httpFailureMessage(int code) {
        switch (code) {
            case 400:
                return "Gemini 요청 오류(HTTP 400) — 설정의 모델 이름을 확인해 주세요.";
            case 401:
                return "Gemini 연결 실패(HTTP 401) — API 키가 올바르지 않습니다. 설정에서 다시 확인해 주세요.";
            case 403:
                return "Gemini 연결 실패(HTTP 403) — API 키 권한과 사용량을 확인해 주세요.";
            case 404:
                return "Gemini 연결 실패(HTTP 404) — 모델 이름을 찾을 수 없습니다. 설정에서 모델을 확인해 주세요.";
            default:
                return "Gemini 연결 실패(HTTP " + code + ")";
        }
    }

    /** 긴 오류 문구의 첫 줄을 상태 줄에 넣게 짧게 자른다. */
    static String shorten(String text, int max) {
        if (text == null) {
            return "";
        }
        String oneLine = text.replace('\n', ' ').replace('\r', ' ').trim();
        if (oneLine.length() <= max) {
            return oneLine;
        }
        return oneLine.substring(0, Math.max(0, max - 1)) + "…";
    }

    /**
     * 0.7.2 — 연결 실패를 확정짓는다: 더 이상 재연결하지 않고 소켓을 닫은 뒤
     * 상태·오류·세션 정리(마이크 해제)를 부른 쪽에 알린다.
     */
    private void failConnect(String shortReason, String detail) {
        failConnect(shortReason, detail, false);
    }

    /**
     * @param allowModelFallback true 면 실패로 끝내기 전에 gemini-3.8-live 로 한 번 더 연결해 본다
     *                           (예전 기본 모델 gemini-live-1 의 25초 초기화 지연·모델 오류 대비).
     */
    private void failConnect(String shortReason, String detail, boolean allowModelFallback) {
        if (stopped) {
            return;
        }
        if (allowModelFallback && tryFallbackModel(shortReason)) {
            return;
        }
        stopped = true;
        ready = false;
        socketGeneration++;
        main.removeCallbacks(setupTimeout);
        main.removeCallbacksAndMessages(null);
        WebSocket ws = socket;
        socket = null;
        if (ws != null) {
            try {
                ws.cancel();
            } catch (Exception ignored) {
            }
        }
        try {
            http.dispatcher().executorService().shutdown();
        } catch (Exception ignored) {
        }
        String statusText = "연결 실패 — " + shortReason;
        listener.onLiveState(statusText);
        listener.onError(detail);
        listener.onDisconnected(statusText);
    }

    /**
     * 0.7.4 — 이 모델로 실패했을 때 다른 모델로 자동 재시도할지. 기기 없이 시험하는 순수 함수.
     * 예전 기본값(gemini-live-1)이면 gemini-3.8-live 로 한 번만 옮겨 본다.
     */
    static boolean canFallbackModel(String model, boolean alreadyTried) {
        if (alreadyTried) {
            return false;
        }
        String current = model == null ? "" : model.trim();
        return Prefs.LEGACY_MODEL.equals(current)
                && !Prefs.FALLBACK_MODEL.equalsIgnoreCase(current);
    }

    /**
     * 0.7.4 — 예전 기본 모델로 연결이 실패했을 때 gemini-3.8-live 로 한 번 다시 연결한다.
     * 성공하면 true 를 돌려주고(호출한 쪽은 실패 처리를 하지 않는다), 아니면 false.
     */
    private boolean tryFallbackModel(String reason) {
        if (stopped || !canFallbackModel(model, modelFallbackTried)) {
            return false;
        }
        modelFallbackTried = true;
        String previous = model;
        model = Prefs.FALLBACK_MODEL;
        ready = false;
        attempt = 0;
        // 이전 소켓의 늦은 콜백은 무시하고, 예약된 초기화 시간 초과는 취소한다.
        socketGeneration++;
        main.removeCallbacks(setupTimeout);
        connectStage = STAGE_SOCKET;
        WebSocket ws = socket;
        socket = null;
        if (ws != null) {
            try {
                ws.cancel();
            } catch (Exception ignored) {
            }
        }
        Log.i(TAG, "model fallback " + previous + " -> " + model + " (" + reason + ")");
        listener.onLiveState(shorten("모델 전환 — " + model + " 로 다시 연결 중…", 48));
        main.postDelayed(new Runnable() {
            @Override
            public void run() {
                openSocket();
            }
        }, 300L);
        return true;
    }

    private String buildSetup() {
        try {
            JSONObject setup = new JSONObject();
            String modelName = model.startsWith("models/") ? model : ("models/" + model);
            setup.put("model", modelName);

            JSONObject generationConfig = new JSONObject();
            generationConfig.put("responseModalities", new JSONArray().put("AUDIO"));
            if (!voiceName.isEmpty()) {
                JSONObject voice = new JSONObject();
                voice.put("voiceName", voiceName);
                JSONObject prebuilt = new JSONObject();
                prebuilt.put("prebuiltVoiceConfig", voice);
                JSONObject speech = new JSONObject();
                speech.put("voiceConfig", prebuilt);
                generationConfig.put("speechConfig", speech);
            }
            setup.put("generationConfig", generationConfig);

            if (!systemPrompt.isEmpty()) {
                JSONObject instruction = new JSONObject();
                instruction.put("parts", new JSONArray().put(new JSONObject().put("text", systemPrompt)));
                setup.put("systemInstruction", instruction);
            }

            setup.put("inputAudioTranscription", new JSONObject());
            setup.put("outputAudioTranscription", new JSONObject());

            // 1.0.6 — 동시통역(듣기 전용) 세션에만 저지연 말 끝 감지를 붙인다.
            // 다른 모드에서는 필드 자체를 보내지 않아 구글 기본 VAD 동작을 그대로 둔다.
            // 1.0.9 — 동영상 소리 번역(playbackVad)은 연속 대사용 설정(400ms · END_SENSITIVITY_LOW ·
            // NO_INTERRUPTION)을 보낸다.
            if (lowLatencyVad) {
                setup.put("realtimeInputConfig", playbackVad
                        ? buildPlaybackRealtimeInputConfig(playbackNoInterruption)
                        : buildRealtimeInputConfig());
            }

            JSONObject resumption = new JSONObject();
            String handle = resumptionHandle;
            if (handle != null && !handle.isEmpty()) {
                resumption.put("handle", handle);
            }
            setup.put("sessionResumption", resumption);

            JSONObject compression = new JSONObject();
            compression.put("triggerTokens", 25000);
            JSONObject slidingWindow = new JSONObject();
            slidingWindow.put("targetTokens", 8000);
            compression.put("slidingWindow", slidingWindow);
            setup.put("contextWindowCompression", compression);

            if (useTools) {
                JSONObject tool = new JSONObject();
                tool.put("functionDeclarations", buildToolDeclarations());
                setup.put("tools", new JSONArray().put(tool));
            }

            JSONObject root = new JSONObject();
            root.put("setup", setup);
            return root.toString();
        } catch (Exception e) {
            Log.e(TAG, "buildSetup failed", e);
            return "{\"setup\":{\"model\":\"models/" + model + "\"}}";
        }
    }

    /**
     * 1.0.6 — 동시통역(듣기 전용)용 저지연 VAD 설정.
     * Gemini Live API v1beta 의 {@code BidiGenerateContentSetup.realtimeInputConfig.automaticActivityDetection}
     * 에 그대로 들어가는 JSON 이다.
     * - startOfSpeechSensitivity: START_SENSITIVITY_HIGH — 말이 시작되면 민감하게 잡는다
     * - endOfSpeechSensitivity: END_SENSITIVITY_HIGH — 말이 끝나는 것을 민감하게 본다
     * - prefixPaddingMs: 100 — 첫 음절이 잘리지 않게 앞부분 100ms 를 함께 보낸다
     * - silenceDurationMs: 250 — 무음 250ms 면 문장이 끝나기 전이라도 바로 번역을 시작한다
     */
    static JSONObject buildRealtimeInputConfig() throws Exception {
        JSONObject detection = new JSONObject();
        detection.put("startOfSpeechSensitivity", VAD_START_SENSITIVITY);
        detection.put("endOfSpeechSensitivity", VAD_END_SENSITIVITY);
        detection.put("prefixPaddingMs", VAD_PREFIX_PADDING_MS);
        detection.put("silenceDurationMs", VAD_SILENCE_DURATION_MS);
        JSONObject config = new JSONObject();
        config.put("automaticActivityDetection", detection);
        return config;
    }

    /**
     * 1.0.9 — 📺 동영상 소리 번역(연속 대사)용 VAD 설정.
     * - endOfSpeechSensitivity: END_SENSITIVITY_LOW — 연속 대사 사이 틈에서 말 끝을 너무 자주 자르지 않는다
     * - silenceDurationMs: 400 — 250ms 는 말이 다음 단어로 넘어갈 때 턴이 너무 자주 끊겨 번역이 멈췄다
     * - activityHandling: NO_INTERRUPTION — 번역 중 다음 대사가 들어와도 모델 응답을 끊지 않는다(기본은 바로 끊음)
     */
    static JSONObject buildPlaybackRealtimeInputConfig(boolean noInterruption) throws Exception {
        JSONObject detection = new JSONObject();
        detection.put("startOfSpeechSensitivity", VAD_START_SENSITIVITY);
        detection.put("endOfSpeechSensitivity", VAD_PLAYBACK_END_SENSITIVITY);
        detection.put("prefixPaddingMs", VAD_PREFIX_PADDING_MS);
        detection.put("silenceDurationMs", VAD_PLAYBACK_SILENCE_DURATION_MS);
        JSONObject config = new JSONObject();
        config.put("automaticActivityDetection", detection);
        if (noInterruption) {
            config.put("activityHandling", ACTIVITY_HANDLING_NO_INTERRUPTION);
        }
        return config;
    }

    /** 1.0.9 — 지금 이 클라이언트가 동영상 소리 번역용 VAD 를 쓰는지(진단·테스트용). */
    boolean isPlaybackVad() {
        return playbackVad;
    }

    /** 1.0.6 시험용: 지금 이 클라이언트가 만들 setup(초기화) 메시지 JSON. */
    String buildSetupForTest() {
        return buildSetup();
    }

    /** 1.0.6 시험용: 동시통역 저지연 VAD 가 켜져 있는지. */
    boolean isLowLatencyVad() {
        return lowLatencyVad;
    }

    /**
     * 1.0.6 — setup 단계에서 서버가 오류를 돌려줬을 때 어떤 설정을 떼고 다시 시도할지 정한다.
     * 동시통역 VAD 를 먼저 떼고(새로 넣은 필드라 거부될 수 있음), 그래도 오류면 도구를 뗀 뒤
     * 마지막에는 오류를 그대로 알린다. 기기 없이 시험하는 순수 함수.
     *
     * @return {@link #SETUP_FALLBACK_DROP_VAD}, {@link #SETUP_FALLBACK_DROP_TOOLS}, {@link #SETUP_FALLBACK_NONE}
     */
    static int setupFallbackAction(boolean lowLatencyVad, boolean useTools) {
        return setupFallbackAction(lowLatencyVad, false, useTools);
    }

    /**
     * 1.0.9 — 동영상 소리 번역 VAD 의 activityHandling 이 거부되면 그것만 먼저 떼고(VAD 유지),
     * 그래도 안 되면 VAD 를 떼고, 그 다음 도구를 뗀다.
     */
    static int setupFallbackAction(boolean lowLatencyVad, boolean playbackNoInterruption,
                                   boolean useTools) {
        if (playbackNoInterruption) {
            return SETUP_FALLBACK_DROP_ACTIVITY_HANDLING;
        }
        if (lowLatencyVad) {
            return SETUP_FALLBACK_DROP_VAD;
        }
        if (useTools) {
            return SETUP_FALLBACK_DROP_TOOLS;
        }
        return SETUP_FALLBACK_NONE;
    }

    /**
     * 1.0.6 — setup 이 거부됐을 때 안전한 기본 setup 으로 한 번 더 연결해 본다.
     * 예: realtimeInputConfig 필드를 서버가 모른다며 오류를 보내면 VAD 설정을 떼고 다시 연결한다.
     *
     * @return 다시 시도했으면 true (호출한 쪽은 실패 처리하지 않는다)
     */
    private boolean retryWithSafeSetup(String reason) {
        if (stopped) {
            return false;
        }
        int action = setupFallbackAction(lowLatencyVad, playbackNoInterruption, useTools);
        if (action == SETUP_FALLBACK_NONE) {
            return false;
        }
        if (action == SETUP_FALLBACK_DROP_ACTIVITY_HANDLING) {
            playbackNoInterruption = false;
        } else if (action == SETUP_FALLBACK_DROP_VAD) {
            lowLatencyVad = false;
            playbackVad = false;
        } else {
            useTools = false;
        }
        Log.w(TAG, "setup fallback (" + reason + "): lowLatencyVad=" + lowLatencyVad
                + ", playbackVad=" + playbackVad + ", noInterruption=" + playbackNoInterruption
                + ", tools=" + useTools);
        WebSocket ws = socket;
        socket = null;
        socketGeneration++;   // 이전 소켓의 늦은 onClosed 가 따로 재연결하지 않게
        main.removeCallbacks(setupTimeout);
        if (ws != null) {
            try {
                ws.close(1000, "retrySafeSetup");
            } catch (Exception ignored) {
            }
        }
        attempt = 0;
        connectStage = STAGE_SOCKET;
        listener.onLiveState(CONNECT_TEXT_SOCKET);
        main.postDelayed(new Runnable() {
            @Override
            public void run() {
                openSocket();
            }
        }, 500L);
        return true;
    }

    /**
     * 음성 명령용 함수 선언. Gemini가 "지도 열어줘" 같은 말을 알아듣고 toolCall 로 돌려준다.
     */
    private JSONArray buildToolDeclarations() throws Exception {
        JSONArray declarations = new JSONArray();

        JSONObject mapsParams = new JSONObject();
        mapsParams.put("type", "OBJECT");
        JSONObject mapsProps = new JSONObject();
        mapsProps.put("destination", new JSONObject()
                .put("type", "STRING")
                .put("description", "가고 싶은 장소나 주소 (예: 강남역, 집, 편의점)"));
        mapsParams.put("properties", mapsProps);
        mapsParams.put("required", new JSONArray().put("destination"));

        declarations.put(new JSONObject()
                .put("name", "open_navigation")
                .put("description", "사용자가 특정 장소로 길 안내를 원할 때 지도/내비게이션 앱을 연다.")
                .put("parameters", mapsParams));

        JSONObject musicParams = new JSONObject();
        musicParams.put("type", "OBJECT");
        JSONObject musicProps = new JSONObject();
        musicProps.put("query", new JSONObject()
                .put("type", "STRING")
                .put("description", "재생하고 싶은 노래, 가수, 장르 (예: 조용한 피아노, 아이유)"));
        musicParams.put("properties", musicProps);
        musicParams.put("required", new JSONArray().put("query"));

        declarations.put(new JSONObject()
                .put("name", "play_music")
                .put("description", "사용자가 노래나 음악 재생을 원할 때 음악 앱에서 재생을 시작한다.")
                .put("parameters", musicParams));

        JSONObject lookParams = new JSONObject();
        lookParams.put("type", "OBJECT");
        JSONObject lookProps = new JSONObject();
        lookProps.put("question", new JSONObject()
                .put("type", "STRING")
                .put("description", "사진을 보고 답해야 하는 질문. 비우면 \"지금 보이는 것을 알려 줘\"로 묻는다."));
        lookParams.put("properties", lookProps);

        declarations.put(new JSONObject()
                .put("name", "look_and_answer")
                .put("description", "사용자가 지금 눈앞에 있는 것을 사진으로 찍어 보라고 할 때 "
                        + "(예: \"이거 뭐야\", \"앞에 글자 읽어 줘\", \"찍어서 알려 줘\") "
                        + "안경 카메라로 사진을 찍어 그 사진을 보고 답한다. 사진은 2~10초쯤 걸린다.")
                .put("parameters", lookParams));

        // 1.0.15 — "사진 찍어 줘": 사진 내용은 묻지 않고 안경 메모리에 원본만 찍어 둔다(저화질 BLE 썸네일 저장 안 함).
        declarations.put(new JSONObject()
                .put("name", "take_photo")
                .put("description", "사용자가 사진 내용은 묻지 않고 사진만 찍어 달라고 할 때만 쓴다 "
                        + "(예: \"사진 찍어 줘\", \"사진 찍어\", \"사진 한 장 찍어\", \"찰칵\"). "
                        + "안경 카메라로 사진 1장을 찍어 안경 메모리에 원본으로 저장해 두며, 저화질 BLE 썸네일은 폰 갤러리에 저장하지 않는다. "
                        + "나중에 사용자가 \"사진 가져와\"라고 하면 import_glasses_photos 로 원본을 한꺼번에 받는다. "
                        + "\"이거 뭐야\", \"사진이 뭐야\", \"찍어서 알려줘\", \"글자 읽어 줘\" 처럼 사진 내용을 묻는 말에는 부르지 말고 look_and_answer 를 쓴다. "
                        + "결과가 돌아오면 사용자에게는 찰칵 안내만 짧게 한 문장으로 말한다."));

        // 1.0.15 — "사진 가져와": 안경에 모아 둔 원본을 Wi-Fi로 일괄 가져온다.
        declarations.put(new JSONObject()
                .put("name", "import_glasses_photos")
                .put("description", "사용자가 안경 안에 저장된 사진 원본을 폰으로 한꺼번에 가져오라고 할 때만 쓴다 "
                        + "(예: \"사진 가져와\", \"사진 다 가져와\", \"원본 가져와\", \"안경 사진 가져와\", \"사진 받아 와\", \"사진 옮겨 줘\"). "
                        + "안경 Wi-Fi로 연결해 원본(600KB+)을 Pictures/AirVoiceAI 에 일괄 저장하고, 설정의 '가져온 뒤 안경 메모리 비우기'가 켜져 있으면 안경 메모리를 비운다. "
                        + "가져오기는 20~60초쯤 걸리며 결과는 앱이 따로 알려 준다. "
                        + "\"사진이 뭐야\", \"사진 보여줘\", \"사진 찍어\", \"사진 지워\"처럼 묻거나·찍거나·지우는 말에는 부르지 말고, 사진 찍기는 take_photo, 사진 내용 질문은 look_and_answer 를 쓴다."));

        JSONArray modes = new JSONArray().put("free").put("interpreter").put("drive");
        JSONObject modeParams = new JSONObject();
        modeParams.put("type", "OBJECT");
        JSONObject modeProps = new JSONObject();
        modeProps.put("mode", new JSONObject()
                .put("type", "STRING")
                .put("description", "바꿀 모드. free=자유 대화, interpreter=대면 양방향 통역, drive=운전·이동 중 짧게")
                .put("enum", modes));
        modeParams.put("properties", modeProps);
        modeParams.put("required", new JSONArray().put("mode"));

        declarations.put(new JSONObject()
                .put("name", "switch_mode")
                .put("description", "사용자가 대화 모드를 바꿔 달라고 직접 분명히 명령했을 때만 앱의 모드를 바로 바꾼다 "
                        + "(예: \"통역 모드로 바꿔줘\", \"자유 대화로 돌아가\", \"운전 모드 켜줘\"). "
                        + "잡음·외국어·'통역/번역/모드' 같은 단어가 들렸다는 이유만으로는 절대 부르지 않는다. "
                        + "앱이 새 모드로 세션을 다시 연결하므로, 부른 뒤에는 확인 문장을 짧게 말한다.")
                .put("parameters", modeParams));

        declarations.put(new JSONObject()
                .put("name", "end_session")
                .put("description", "사용자가 대화를 끝내 달라고 할 때(예: \"대화 종료\", \"대화 종료해 줘\", \"대화 끝\", "
                        + "\"이제 그만\", \"그만할래\", \"대화 끝내줘\", \"종료해줘\", \"끊어줘\") 지금 라이브 대화를 끝낸다. "
                        + "이 말들을 들으면 말로만 대답하지 말고 반드시 이 도구를 먼저 불러야 한다. "
                        + "부르기 전에 짧게 인사해도 된다(한 문장). 대화 내용은 앱이 자동으로 노트로 저장한다."));

        JSONArray screens = new JSONArray().put("logs").put("settings").put("main")
                .put("guide").put("interpreter");
        JSONObject screenParams = new JSONObject();
        screenParams.put("type", "OBJECT");
        JSONObject screenProps = new JSONObject();
        screenProps.put("screen", new JSONObject()
                .put("type", "STRING")
                .put("description", "열 화면. logs=대화 기록, settings=설정, main=메인 화면, "
                        + "guide=도움말, interpreter=대면 통역 화면")
                .put("enum", screens));
        screenParams.put("properties", screenProps);
        screenParams.put("required", new JSONArray().put("screen"));

        declarations.put(new JSONObject()
                .put("name", "open_screen")
                .put("description", "사용자가 앱의 특정 화면을 열어 달라고 직접 분명히 명령했을 때만 연다 "
                        + "(예: \"기록 보여줘\", \"대화 기록 열어\", \"설정 열어줘\", \"도움말 보여줘\"). "
                        + "특히 interpreter 화면은 사용자가 \"통역 화면 열어줘\"처럼 직접 말했을 때만 열고, "
                        + "대화 중 외국어나 '통역/번역' 단어가 들렸다는 이유만으로는 절대 부르지 않는다. "
                        + "화면이 꺼져 있거나 앱이 뒤에 있으면 알림으로 대신 띄운다.")
                .put("parameters", screenParams));

        JSONObject cameraParams = new JSONObject();
        cameraParams.put("type", "OBJECT");
        JSONObject cameraProps = new JSONObject();
        cameraProps.put("on", new JSONObject()
                .put("type", "BOOLEAN")
                .put("description", "true 면 폰 카메라 실시간 보기를 켜고, false 면 끈다."));
        cameraParams.put("properties", cameraProps);

        declarations.put(new JSONObject()
                .put("name", "toggle_phone_camera")
                .put("description", "사용자가 폰 카메라로 지금 보이는 것을 같이 보며 답해 주기를 바랄 때 "
                        + "(예: \"폰 카메라 켜줘\", \"카메라로 봐\", \"이거 뭐야\" 하면서 폰을 들고 있을 때) "
                        + "폰 후면 카메라 실시간 보기를 켠다. 켜져 있는 동안 1.8초마다 한 장씩 사진이 들어온다. "
                        + "\"폰 카메라 꺼줘\"라고 하면 on=false 로 끈다. 자주 쓰지 않으니 필요할 때만 쓰게 한다.")
                .put("parameters", cameraParams));

        // 1.0.11 — 안경 실시간 화면(라이브 영상) 기능을 제거해 toggle_glasses_live 도구도 없앴다.

        // 0.6.0 — 말로 앱 열기 / 앱 안에서 검색
        JSONObject appParams = new JSONObject();
        appParams.put("type", "OBJECT");
        JSONObject appProps = new JSONObject();
        appProps.put("app_name", new JSONObject()
                .put("type", "STRING")
                .put("description", "열고 싶은 앱 이름. 사용자가 부른 그대로 (예: 유튜브, 카카오톡, 네이버, 크롬, 설정, 카메라, 전화, 문자, 티맵, 배달의민족)"));
        appParams.put("properties", appProps);
        appParams.put("required", new JSONArray().put("app_name"));

        declarations.put(new JSONObject()
                .put("name", "launch_app")
                .put("description", "사용자가 앱을 열어 달라고 할 때 그 앱을 찾아 실행한다 "
                        + "(예: \"카톡 열어줘\", \"유튜브 켜줘\", \"설정 열어줘\", \"카메라 켜줘\", \"티맵 열어\"). "
                        + "화면이 꺼져 있거나 앱이 뒤에 있으면 알림으로 대신 띄운다. "
                        + "검색어까지 말했으면 launch_app 대신 search_in_app 을 쓴다.")
                .put("parameters", appParams));

        JSONObject searchParams = new JSONObject();
        searchParams.put("type", "OBJECT");
        JSONObject searchProps = new JSONObject();
        searchProps.put("service", new JSONObject()
                .put("type", "STRING")
                .put("description", "검색할 곳: youtube, naver, google, coupang, kakao(다음), map 등. 모르면 google."));
        searchProps.put("query", new JSONObject()
                .put("type", "STRING")
                .put("description", "검색어 (예: 고양이 영상, 강남 맛집, 무선 이어폰)"));
        searchParams.put("properties", searchProps);
        searchParams.put("required", new JSONArray().put("query"));

        declarations.put(new JSONObject()
                .put("name", "search_in_app")
                .put("description", "사용자가 어느 앱이나 사이트에서 무엇을 찾아 달라고 할 때 검색 결과를 연다 "
                        + "(예: \"유튜브에서 고양이 영상 찾아줘\", \"네이버에서 강남 맛집 검색해줘\", "
                        + "\"구글에서 오늘 환율 찾아줘\", \"쿠팡에서 무선 이어폰 찾아줘\"). "
                        + "앱이 깔려 있으면 그 앱으로, 없으면 웹 브라우저로 연다.")
                .put("parameters", searchParams));

        return declarations;
    }

    /** 한 함수 호출의 결과를 돌려준다. */
    public void sendToolResponse(String id, String name, String result) {
        WebSocket ws = socket;
        if (ws == null) {
            return;
        }
        try {
            JSONObject response = new JSONObject();
            response.put("result", result);
            JSONObject functionResponse = new JSONObject();
            functionResponse.put("id", id == null ? "" : id);
            functionResponse.put("name", name);
            functionResponse.put("response", response);
            JSONObject root = new JSONObject();
            root.put("toolResponse", new JSONObject()
                    .put("functionResponses", new JSONArray().put(functionResponse)));
            ws.send(root.toString());
            lastSendMs = System.currentTimeMillis();
        } catch (Exception e) {
            Log.w(TAG, "sendToolResponse failed", e);
        }
    }

    private void handleMessage(String raw) {
        if (raw == null || raw.isEmpty()) {
            return;
        }
        try {
            JSONObject message = new JSONObject(raw);

            JSONObject error = message.optJSONObject("error");
            if (error != null) {
                String text = error.optString("message", raw);
                if (!ready && retryWithSafeSetup(shorten(text, 60))) {
                    // 1.0.6 — 이 모델이 함수 선언을 받지 않으면 도구를 떼고, 동시통역 VAD 필드를
                    // 거부하면 그 필드를 떼고 안전한 기본 setup 으로 한 번 더 시도한다.
                    return;
                }
                if (!ready) {
                    // 0.7.2 — 연결(setup) 단계에서 서버가 거부했다. 원인을 보여 주고 세션을 정리한다.
                    failConnect(shorten(text, 40), "Gemini 오류: " + text);
                    return;
                }
                listener.onError("Gemini 오류: " + text);
                return;
            }

            if (message.has("setupComplete")) {
                ready = true;
                attempt = 0;
                lastSendMs = System.currentTimeMillis();
                main.removeCallbacks(setupTimeout);
                listener.onReady();
                listener.onLiveState("대화 중");
            }

            JSONObject resumption = message.optJSONObject("sessionResumptionUpdate");
            if (resumption != null) {
                String handle = resumption.optString("newHandle", "");
                if (handle != null && !handle.isEmpty()) {
                    resumptionHandle = handle;
                }
            }

            JSONObject toolCall = message.optJSONObject("toolCall");
            if (toolCall != null) {
                JSONArray calls = toolCall.optJSONArray("functionCalls");
                if (calls != null) {
                    for (int i = 0; i < calls.length(); i++) {
                        JSONObject call = calls.optJSONObject(i);
                        if (call == null) {
                            continue;
                        }
                        String name = call.optString("name", "");
                        if (name.isEmpty()) {
                            continue;
                        }
                        String id = call.optString("id", "");
                        JSONObject args = call.optJSONObject("args");
                        listener.onToolCall(id, name, args == null ? "{}" : args.toString());
                    }
                }
            }

            JSONObject goAway = message.optJSONObject("goAway");
            if (goAway != null) {
                listener.onLiveState("세션 갱신 중…");
                ready = false;
                WebSocket ws = socket;
                socket = null;
                if (ws != null) {
                    try {
                        ws.close(1000, "goAway");
                    } catch (Exception ignored) {
                    }
                }
                scheduleReconnect("세션 갱신");
                return;
            }

            JSONObject serverContent = message.optJSONObject("serverContent");
            if (serverContent == null) {
                return;
            }

            JSONObject inputTranscription = serverContent.optJSONObject("inputTranscription");
            if (inputTranscription != null) {
                String text = inputTranscription.optString("text", "");
                if (!text.isEmpty()) {
                    listener.onInputTranscript(text);
                }
            }

            JSONObject outputTranscription = serverContent.optJSONObject("outputTranscription");
            if (outputTranscription != null) {
                String text = outputTranscription.optString("text", "");
                if (!text.isEmpty()) {
                    listener.onOutputTranscript(text);
                }
            }

            if (serverContent.optBoolean("interrupted", false)) {
                listener.onInterrupted();
            }

            JSONObject modelTurn = serverContent.optJSONObject("modelTurn");
            if (modelTurn != null) {
                JSONArray parts = modelTurn.optJSONArray("parts");
                if (parts != null) {
                    for (int i = 0; i < parts.length(); i++) {
                        JSONObject part = parts.optJSONObject(i);
                        if (part == null) {
                            continue;
                        }
                        JSONObject inlineData = part.optJSONObject("inlineData");
                        if (inlineData == null) {
                            continue;
                        }
                        String data = inlineData.optString("data", "");
                        if (data.isEmpty()) {
                            continue;
                        }
                        byte[] pcm = Base64.decode(data, Base64.DEFAULT);
                        if (pcm.length > 0) {
                            listener.onModelAudio(pcm);
                        }
                    }
                }
            }

            if (serverContent.optBoolean("turnComplete", false)) {
                listener.onTurnComplete();
            }
        } catch (Exception e) {
            Log.w(TAG, "handleMessage parse failed: " + raw.substring(0, Math.min(200, raw.length())), e);
        }
    }

    private void scheduleReconnect(String reason) {
        if (stopped) {
            return;
        }
        main.removeCallbacks(setupTimeout);
        attempt++;
        if (attempt > MAX_RECONNECT) {
            failConnect("연결 끊김 — 자동 재연결 실패",
                    "Gemini 연결이 끊겼고 자동 재연결에 실패했습니다. "
                            + "인터넷 연결과 API 키를 확인해 주세요. (" + reason + ")");
            return;
        }
        final int current = attempt;
        long delay = Math.min(1000L * current, 8000L);
        listener.onLiveState("재연결 중… (" + current + "/" + MAX_RECONNECT + ")");
        main.postDelayed(new Runnable() {
            @Override
            public void run() {
                openSocket();
            }
        }, delay);
    }
}
