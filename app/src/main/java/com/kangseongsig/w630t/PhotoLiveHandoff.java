package com.kangseongsig.w630t;

/**
 * 0.8.8 — 대화가 꺼져(대기 중) 있을 때 [📸 찍어서 물어보기] 를 누르면
 * 안경 사진을 찍어 Gemini Live 대화를 열고, 그 대화에 사진과 질문을 넣어
 * 음성으로 답을 받은 뒤에도 말로 계속 이어서 물어볼 수 있게 잇는 상태 기계다.
 *
 * <ol>
 *   <li>사진 찍기(BLE, 1~3단계) → 2) 사진이 오면 Live 세션 열기 → 3) Live 가 준비되면
 *       사진과 질문을 그 대화에 넣기 → 4) 대화가 살아 있으니 말로 계속 묻기</li>
 *   <li>사진을 먼저 다 찍은 뒤에 Live(안경 통화 SCO/HFP·마이크)를 여는 순서라
 *       사진 전송 중에 SCO 가 끼어들지 않는다.</li>
 *   <li>Live 가 준비되지 못하면(시작 실패·연결 실패·끊김·시간 초과·전송 실패)
 *       세션을 정리하고 GeminiPhotoAsk(REST) 로 답을 받는 폴백으로 넘어간다.
 *       찍은 사진은 버리지 않는다.</li>
 * </ol>
 *
 * 안드로이드 객체를 쓰지 않아 기기 없이 시험할 수 있다. 앱에서는
 * {@link LiveSessionService} 가 안경 카메라·Gemini Live·REST 폴백·Handler 타이머를 붙인다.
 */
public final class PhotoLiveHandoff {

    public enum State { IDLE, CAPTURING, CONNECTING, SENT, FALLBACK, ERROR }

    /** 안경 사진 찍기. 사진이 오면 콜백으로 알린다(작업 스레드에서 불릴 수 있다). */
    public interface Capture {
        /** 찍기를 시작한다. 이미 찍는 중이면 false. */
        boolean start(Callback callback);

        interface Callback {
            void onPhoto(byte[] jpeg);

            void onError(String message);
        }
    }

    /** Gemini Live 세션 연결. */
    public interface Live {
        /** 세션(마이크·오디오 경로·WebSocket)을 연다. 이미 열려 있으면 true. */
        boolean start();

        /** 지금 세션에 사진과 질문을 넣는다. */
        boolean sendImage(byte[] jpeg, String question);

        /** 세션이 "대화 중"(setupComplete)인지. */
        boolean isReady();

        /** 실패·시간 초과로 폴백할 때 세션을 정리한다. */
        void stop();
    }

    /** Live 없이 Gemini REST 로 답을 받는 길. */
    public interface Fallback {
        void askRest(byte[] jpeg, String question);
    }

    /** 지연 실행(앱에서는 Handler). */
    public interface Timer {
        void schedule(Runnable task, long delayMs);

        void cancel(Runnable task);
    }

    /** 화면 진행 표시. */
    public interface Ui {
        void onStage(int step, String text, int percent);

        void onError(String message);
    }

    /** GeminiLiveClient 자체 초기화 제한(25초)보다 여유를 둔 안전 시간. */
    public static final long DEFAULT_READY_TIMEOUT_MS = 30_000L;

    static final String BUSY_MESSAGE =
            "지금은 사진을 찍을 수 없습니다. 잠시 뒤 다시 시도해 주세요.";
    static final String NO_PHOTO_MESSAGE = "사진을 가져오지 못했습니다.";
    static final String STAGE_CONNECTING = "4/4 Gemini 라이브 대화 연결 중…";
    static final String STAGE_CONNECTED =
            "4/4 라이브 대화로 답변 중 — 답을 들은 뒤 이어서 말로 물어보세요";
    static final String STAGE_FALLBACK = "4/4 라이브 연결 실패 — Gemini에게 사진을 보내는 중…";
    /** 사진 답변이 나온 뒤 이어서 말로 묻는 대화가 이어지고 있음을 알린다. */
    static final String STAGE_CHAT = "🎙️ 라이브 대화 중 — 이어서 말로 물어보세요";

    private final String question;
    private final Capture capture;
    private final Live live;
    private final Fallback fallback;
    private final Timer timer;
    private final Ui ui;
    private final long readyTimeoutMs;

    private State state = State.IDLE;
    private byte[] jpeg;
    private Runnable timeoutTask;

    public PhotoLiveHandoff(String question, Capture capture, Live live, Fallback fallback,
                            Timer timer, Ui ui, long readyTimeoutMs) {
        this.question = (question == null || question.trim().isEmpty())
                ? PhotoAsk.DEFAULT_QUESTION : question.trim();
        this.capture = capture;
        this.live = live;
        this.fallback = fallback;
        this.timer = timer;
        this.ui = ui;
        this.readyTimeoutMs = readyTimeoutMs > 0 ? readyTimeoutMs : DEFAULT_READY_TIMEOUT_MS;
    }

    /** 사진 찍기부터 시작한다. 이미 시작했거나 끝난 객체면 false. */
    public synchronized boolean start() {
        if (state != State.IDLE) {
            return false;
        }
        state = State.CAPTURING;
        boolean started;
        try {
            started = capture != null && capture.start(new Capture.Callback() {
                @Override
                public void onPhoto(byte[] data) {
                    handlePhoto(data);
                }

                @Override
                public void onError(String message) {
                    handleCaptureError(message);
                }
            });
        } catch (RuntimeException e) {
            handleCaptureError(e.getMessage() == null ? NO_PHOTO_MESSAGE : e.getMessage());
            return false;
        }
        if (state != State.CAPTURING) {
            // capture.start 안에서 결과 콜백이 바로 왔다(또는 오류로 끝났다).
            return started;
        }
        if (!started) {
            state = State.ERROR;
            ui.onError(BUSY_MESSAGE);
            return false;
        }
        return true;
    }

    private void handlePhoto(byte[] data) {
        synchronized (this) {
            if (state != State.CAPTURING) {
                return;
            }
            if (data == null || data.length == 0) {
                state = State.ERROR;
                ui.onError(NO_PHOTO_MESSAGE);
                return;
            }
            jpeg = data;
            state = State.CONNECTING;
            timeoutTask = new Runnable() {
                @Override
                public void run() {
                    handleTimeout();
                }
            };
            timer.schedule(timeoutTask, readyTimeoutMs);
            ui.onStage(4, STAGE_CONNECTING, 94);
        }
        boolean started;
        try {
            started = live != null && live.start();
        } catch (RuntimeException e) {
            started = false;
        }
        if (!started) {
            onLiveFailed("start");
            return;
        }
        // 세션이 이미 준비된 채로 열렸다면(호출어로 먼저 열린 경우 등) 바로 보낸다.
        boolean ready;
        try {
            ready = live.isReady();
        } catch (RuntimeException e) {
            ready = false;
        }
        if (ready) {
            onLiveReady();
        }
    }

    private void handleCaptureError(String message) {
        synchronized (this) {
            if (state != State.CAPTURING) {
                return;
            }
            state = State.ERROR;
        }
        ui.onError(message == null || message.isEmpty() ? NO_PHOTO_MESSAGE : message);
    }

    /**
     * Live 세션이 준비됐다. 사진과 질문을 그 대화에 넣는다.
     *
     * @return 이 전환이 처리했으면 true (사진을 넣었거나 폴백으로 넘어갔다)
     */
    public boolean onLiveReady() {
        byte[] data;
        String ask;
        synchronized (this) {
            if (state != State.CONNECTING || jpeg == null) {
                return false;
            }
            cancelTimeoutLocked();
            data = jpeg;
            ask = question;
        }
        boolean sent;
        try {
            sent = live != null && live.sendImage(data, ask);
        } catch (RuntimeException e) {
            sent = false;
        }
        if (sent) {
            synchronized (this) {
                if (state != State.CONNECTING) {
                    return true;
                }
                state = State.SENT;
                jpeg = null;
            }
            ui.onStage(4, STAGE_CONNECTED, 100);
            return true;
        }
        synchronized (this) {
            if (state != State.CONNECTING) {
                return false;
            }
        }
        switchToFallback();
        return true;
    }

    /**
     * Live 세션이 준비되기 전에 실패했다(시작 실패·연결 실패·끊김·초기화 오류).
     *
     * @return 아직 연결을 기다리는 중이어서 폴백으로 넘어갔으면 true
     */
    public boolean onLiveFailed(String reason) {
        synchronized (this) {
            if (state != State.CONNECTING) {
                return false;
            }
        }
        switchToFallback();
        return true;
    }

    private void handleTimeout() {
        synchronized (this) {
            if (state != State.CONNECTING) {
                return;
            }
            timeoutTask = null;
        }
        switchToFallback();
    }

    private void switchToFallback() {
        byte[] data;
        String ask;
        synchronized (this) {
            if (state != State.CONNECTING || jpeg == null) {
                return;
            }
            cancelTimeoutLocked();
            state = State.FALLBACK;
            data = jpeg;
            ask = question;
            jpeg = null;
        }
        ui.onStage(4, STAGE_FALLBACK, 92);
        try {
            if (live != null) {
                live.stop();
            }
        } catch (RuntimeException ignored) {
            // 세션 정리 실패가 폴백 답변을 막지 않게 한다.
        }
        if (fallback != null) {
            fallback.askRest(data, ask);
        }
    }

    /** 사용자가 대화를 끊거나 서비스가 정리될 때: 기다리던 전환을 버린다(폴백도 하지 않는다). */
    public synchronized void cancel() {
        if (state == State.CAPTURING || state == State.CONNECTING) {
            cancelTimeoutLocked();
            state = State.IDLE;
            jpeg = null;
        }
    }

    public synchronized State state() {
        return state;
    }

    public synchronized boolean isConnecting() {
        return state == State.CONNECTING;
    }

    public synchronized boolean isWaiting() {
        return state == State.CAPTURING || state == State.CONNECTING;
    }

    private void cancelTimeoutLocked() {
        if (timeoutTask != null) {
            timer.cancel(timeoutTask);
            timeoutTask = null;
        }
    }
}
