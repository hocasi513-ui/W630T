package com.kangseongsig.w630t;

import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;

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

    public interface Listener {
        void onLiveState(String status);

        void onReady();

        void onModelAudio(byte[] pcm24k);

        void onInputTranscript(String text);

        void onOutputTranscript(String text);

        void onInterrupted();

        void onTurnComplete();

        void onError(String message);
    }

    private final String apiKey;
    private final String model;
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
    private int attempt = 0;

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
                            Listener listener) {
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.model = (model == null || model.trim().isEmpty()) ? Prefs.DEFAULT_MODEL : model.trim();
        this.systemPrompt = systemPrompt == null ? "" : systemPrompt.trim();
        this.voiceName = voiceName == null ? "" : voiceName.trim();
        this.listener = listener;
        this.http = new OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .pingInterval(20, TimeUnit.SECONDS)
                .build();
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
        if (text == null || text.trim().isEmpty()) {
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

    public void close() {
        stopped = true;
        ready = false;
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
        listener.onLiveState("연결 중…");
        String url = "https://" + HOST + PATH + "?key=" + apiKey;
        Request request = new Request.Builder().url(url).build();
        socket = http.newWebSocket(request, new WebSocketListener() {
            @Override
            public void onOpen(WebSocket webSocket, Response response) {
                Log.i(TAG, "onOpen");
                webSocket.send(buildSetup());
            }

            @Override
            public void onMessage(WebSocket webSocket, String text) {
                handleMessage(text);
            }

            @Override
            public void onMessage(WebSocket webSocket, ByteBuffer bytes) {
                byte[] buffer = new byte[bytes.remaining()];
                bytes.get(buffer);
                handleMessage(new String(buffer, StandardCharsets.UTF_8));
            }

            @Override
            public void onClosing(WebSocket webSocket, int code, String reason) {
                ready = false;
            }

            @Override
            public void onClosed(WebSocket webSocket, int code, String reason) {
                ready = false;
                socket = null;
                if (!stopped) {
                    scheduleReconnect("서버 종료 (" + code + ")");
                }
            }

            @Override
            public void onFailure(WebSocket webSocket, Throwable t, Response response) {
                ready = false;
                socket = null;
                if (!stopped) {
                    String detail = response != null
                            ? ("HTTP " + response.code())
                            : (t != null ? String.valueOf(t.getMessage()) : "알 수 없음");
                    scheduleReconnect(detail);
                }
            }
        });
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

            JSONObject root = new JSONObject();
            root.put("setup", setup);
            return root.toString();
        } catch (Exception e) {
            Log.e(TAG, "buildSetup failed", e);
            return "{\"setup\":{\"model\":\"models/" + model + "\"}}";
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
                listener.onError("Gemini 오류: " + text);
                return;
            }

            if (message.has("setupComplete")) {
                ready = true;
                attempt = 0;
                lastSendMs = System.currentTimeMillis();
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
        attempt++;
        if (attempt > MAX_RECONNECT) {
            listener.onLiveState("연결 끊김");
            listener.onError("Gemini 연결이 끊겼고 자동 재연결에 실패했습니다. (" + reason + ")");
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
