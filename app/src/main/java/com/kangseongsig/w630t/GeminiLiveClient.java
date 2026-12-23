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
    private int attempt = 0;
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
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.model = (model == null || model.trim().isEmpty()) ? Prefs.DEFAULT_MODEL : model.trim();
        this.systemPrompt = systemPrompt == null ? "" : systemPrompt.trim();
        this.voiceName = voiceName == null ? "" : voiceName.trim();
        this.useTools = toolsEnabled;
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
     * 안경 카메라로 찍은 사진을 Live 세션에 넣는다.
     * Live API 는 realtimeInput.video(Blob) 로 정지 사진(image/jpeg)을 받는다.
     * 사진을 넣은 직후 질문 문장을 보내면 모델이 그 사진을 보고 음성으로 답한다.
     */
    public boolean sendImage(byte[] jpeg, String question) {
        WebSocket ws = socket;
        if (!ready || ws == null || !sendRealtimeVideo(jpeg)) {
            return false;
        }
        try {
            JSONObject textInput = new JSONObject();
            textInput.put("text", (question == null || question.trim().isEmpty()
                    ? "방금 안경 카메라로 찍은 사진을 보고 짧게 답해 줘."
                    : "방금 안경 카메라로 찍은 사진입니다. " + question.trim()));
            JSONObject textRoot = new JSONObject();
            textRoot.put("realtimeInput", textInput);
            ws.send(textRoot.toString());
            Log.i(TAG, "sent image to live session: " + jpeg.length + " bytes");
            return true;
        } catch (Exception e) {
            Log.w(TAG, "sendImage failed", e);
            return false;
        }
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
                ready = false;
                socket = null;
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
                        + "안경 카메라로 사진을 찍어 그 사진을 보고 답한다. 사진은 2~10초쯤 걸린다. "
                        + "0.9.5 — 안경 실시간 화면(라이브 영상)이 이미 들어오고 있을 때는 이 도구를 부르지 말고 "
                        + "지금 들어오는 최신 화면을 근거로 바로 답한다.")
                .put("parameters", lookParams));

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

        // 1.0.0 — 말로 안경 실시간 화면(라이브 영상) 켜기/끄기
        JSONObject glassesLiveParams = new JSONObject();
        glassesLiveParams.put("type", "OBJECT");
        JSONObject glassesLiveProps = new JSONObject();
        glassesLiveProps.put("on", new JSONObject()
                .put("type", "BOOLEAN")
                .put("description", "true 면 메인 화면의 안경 실시간 화면(라이브 영상)과 라이브 대화를 켜고, "
                        + "false 면 안경 실시간 화면을 끈다(음성 대화는 유지)."));
        glassesLiveParams.put("properties", glassesLiveProps);

        declarations.put(new JSONObject()
                .put("name", "toggle_glasses_live")
                .put("description", "사용자가 안경 실시간 화면(라이브 화면)을 켜거나 끄라고 직접 분명히 명령했을 때만 "
                        + "메인 화면의 안경 실시간 영상과 라이브 대화를 켜거나 끈다 "
                        + "(예: \"실시간 화면 켜줘\", \"안경 화면 켜줘\", \"라이브 화면 켜줘\", \"안경 실시간 켜줘\", "
                        + "\"라이브 화면으로 바꿔줘\" → on=true, \"실시간 화면 꺼줘\", \"안경 화면 꺼줘\", "
                        + "\"라이브 화면 꺼줘\" → on=false). "
                        + "\"라이브 모드로\"처럼 일반 자유 대화 모드를 뜻하는 말은 switch_mode(mode=\"free\")를 쓰고 "
                        + "이 도구를 부르지 않는다. 켜져 있는 동안 1.8초마다 안경 카메라 화면이 대화에 들어온다.")
                .put("parameters", glassesLiveParams));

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

        // 1.1.0 — 카톡·문자 알림 읽어주기 & 말로 답장
        JSONObject notifReadParams = new JSONObject();
        notifReadParams.put("type", "OBJECT");
        JSONObject notifReadProps = new JSONObject();
        notifReadProps.put("limit", new JSONObject()
                .put("type", "INTEGER")
                .put("description", "가져올 최대 건수 (기본 10, 최대 20)"));
        notifReadProps.put("app", new JSONObject()
                .put("type", "STRING")
                .put("description", "앱 이름 필터: 카카오톡, 문자 등. 비우면 모든 메신저·문자 알림"));
        notifReadParams.put("properties", notifReadProps);

        declarations.put(new JSONObject()
                .put("name", "read_recent_notifications")
                .put("description", "사용자가 카톡·문자 알림을 읽어 달라고 할 때(예: \"안 읽은 카톡 확인해줘\", "
                        + "\"문자 뭐 왔어?\", \"누가 카톡 보냈어?\") 최근에 받은 안 읽은 카카오톡·문자 알림 목록을 "
                        + "가져온다. 결과의 notifications 각 항목에는 index(번호), app, sender(보낸 사람), "
                        + "text(내용), time, can_reply(답장 가능 여부)가 들어 있다. "
                        + "사용자에게 알림을 자연스럽게 한두 문장으로 읽어 주고, 답장을 원하면 reply_notification 의 "
                        + "index(또는 sender)로 답장할 수 있다. 알림 접근 권한이 없으면 error=notification_access_not_granted 가 "
                        + "오니 메인 화면의 [알림 접근 설정]을 켜 달라고 안내한다.")
                .put("parameters", notifReadParams));

        JSONObject notifReplyParams = new JSONObject();
        notifReplyParams.put("type", "OBJECT");
        JSONObject notifReplyProps = new JSONObject();
        notifReplyProps.put("sender", new JSONObject()
                .put("type", "STRING")
                .put("description", "답장할 상대 이름 (read_recent_notifications 의 sender, 예: 김해란). index 를 모르면 이 값으로 잡는다."));
        notifReplyProps.put("index", new JSONObject()
                .put("type", "INTEGER")
                .put("description", "read_recent_notifications 로 본 알림의 index 번호 (최신순, 1부터)"));
        notifReplyProps.put("message", new JSONObject()
                .put("type", "STRING")
                .put("description", "상대에게 보낼 답장 내용. 사용자가 말한 내용을 자연스러운 문장으로 다듬은 그대로."));
        notifReplyParams.put("properties", notifReplyProps);
        notifReplyParams.put("required", new JSONArray().put("message"));

        declarations.put(new JSONObject()
                .put("name", "reply_notification")
                .put("description", "사용자가 카톡·문자 알림에 말로 답장을 해 달라고 할 때(예: \"김해란한테 7시에 봐요라고 보내줘\", "
                        + "\"방금 온 문자 2분 뒤에 간다고 답장해줘\") 그 알림의 직접 답장(RemoteInput)으로 내용을 실제로 보낸다. "
                        + "부르기 전에 받는 사람과 보낼 내용을 한 문장으로 확인해 주고, 사용자가 분명히 '보내줘'라고 말했으면 "
                        + "바로 보낸다. 성공하면 ok=true, 실패하면 error(not_found·no_reply_action·already_replied·reply_canceled 등)와 "
                        + "message 를 돌려준다. 결과를 짧게 알려 준다.")
                .put("parameters", notifReplyParams));

        // 1.1.0 — 말로 폰 캘린더 일정 등록
        JSONObject addCalParams = new JSONObject();
        addCalParams.put("type", "OBJECT");
        JSONObject addCalProps = new JSONObject();
        addCalProps.put("title", new JSONObject()
                .put("type", "STRING")
                .put("description", "일정 제목 (예: 치과 예약, 회의)"));
        addCalProps.put("start_iso", new JSONObject()
                .put("type", "STRING")
                .put("description", "시작 시각 ISO-8601 (한국 시간, 예: 2026-12-24T15:00:00+09:00). "
                        + "'오늘·내일'은 지금 시각을 기준으로 계산한다."));
        addCalProps.put("end_iso", new JSONObject()
                .put("type", "STRING")
                .put("description", "끝 시각 ISO-8601 (예: 2026-12-24T16:00:00+09:00). 비우면 1시간 뒤"));
        addCalProps.put("description", new JSONObject()
                .put("type", "STRING")
                .put("description", "일정 메모(선택)"));
        addCalProps.put("location", new JSONObject()
                .put("type", "STRING")
                .put("description", "장소(선택)"));
        addCalParams.put("properties", addCalProps);
        addCalParams.put("required", new JSONArray().put("title").put("start_iso"));

        declarations.put(new JSONObject()
                .put("name", "add_calendar_event")
                .put("description", "사용자가 폰 캘린더에 일정을 등록해 달라고 할 때(예: \"내일 오후 3시에 치과 일정 잡아줘\", "
                        + "\"금요일 10시에 회의 추가해줘\") 기기의 기본 캘린더에 일정을 저장한다. "
                        + "시각은 반드시 한국 시간(+09:00) ISO-8601 로 넘긴다. 저장 전에 제목·날짜·시각을 한 문장으로 확인하고, "
                        + "성공하면 ok=true 와 저장된 시각, 실패하면 error(calendar_permission_denied·invalid_time·no_writable_calendar 등)를 돌려준다.")
                .put("parameters", addCalParams));

        JSONObject listCalParams = new JSONObject();
        listCalParams.put("type", "OBJECT");
        JSONObject listCalProps = new JSONObject();
        listCalProps.put("date_iso", new JSONObject()
                .put("type", "STRING")
                .put("description", "조회할 날짜 (예: 2026-12-24, 2026-12-24T00:00:00+09:00, 오늘, 내일). 비우면 오늘(한국 시간)"));
        listCalParams.put("properties", listCalProps);

        declarations.put(new JSONObject()
                .put("name", "list_calendar_events")
                .put("description", "사용자가 오늘·내일 등 특정 날짜의 일정을 물을 때(예: \"오늘 일정 알려줘\", \"내일 뭐 있어?\", "
                        + "\"이번 주 금요일 일정 확인해줘\") 폰 캘린더의 그날 일정을 조회한다. "
                        + "결과의 events(제목·시작·끝·장소)를 시간순으로 자연스럽게 읽어 준다. 일정이 없으면 없다고 말한다.")
                .put("parameters", listCalParams));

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
                if (useTools && !ready) {
                    // 이 모델이 함수 선언을 받지 않는다면 도구 없이 한 번 더 시도한다.
                    useTools = false;
                    Log.w(TAG, "setup with tools failed, retrying without tools: " + text);
                    WebSocket ws = socket;
                    socket = null;
                    socketGeneration++;   // 이전 소켓의 onClosed 가 따로 재연결하지 않게
                    main.removeCallbacks(setupTimeout);
                    if (ws != null) {
                        try {
                            ws.close(1000, "retryWithoutTools");
                        } catch (Exception ignored) {
                        }
                    }
                    attempt = 0;
                    main.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            openSocket();
                        }
                    }, 500L);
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
