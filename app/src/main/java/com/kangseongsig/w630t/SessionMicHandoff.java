package com.kangseongsig.w630t;

/**
 * 0.7.1 — 대화를 열기 전에 호출어 대기({@link WakeWordEngine})를 확실히 끝내고
 * 마이크를 넘겨받는 순서.
 *
 * <p>0.7.0 은 호출어 엔진을 멈추라고만 하고 그 스레드가 마이크를 놓았는지 확인하지 않았다.
 * 운이 나쁘면 두 곳에서 동시에 마이크를 잡아, 대화가 아예 시작되지 않았다("대화가 안 돼").
 *
 * <p>그래서 순서를 하나로 모은다.
 * <ol>
 *   <li>호출어 엔진 정지 + 마이크 해제를 <b>동기적으로</b> 기다린다.</li>
 *   <li>그 뒤에 대화 마이크를 연다.</li>
 *   <li>열지 못하면 잠깐 쉬었다가 몇 번 다시 시도한다(다른 앱이 막 놓은 직후 등).</li>
 * </ol>
 * 기기 없이 단위 테스트할 수 있도록 안드로이드 객체를 직접 쓰지 않는다.
 */
public final class SessionMicHandoff {

    /** 호출어 엔진을 멈추고 마이크가 놓였는지 돌려준다(놓이지 않았으면 false). */
    public interface WakeStopper {
        boolean stopAndWait();
    }

    /** 대화용 마이크를 연다. */
    public interface MicStarter {
        boolean start();
    }

    public static final int DEFAULT_ATTEMPTS = 3;
    public static final long DEFAULT_RETRY_MS = 250L;

    public static final class Result {
        public final boolean started;
        public final boolean wakeStopped;
        public final int attempts;

        Result(boolean started, boolean wakeStopped, int attempts) {
            this.started = started;
            this.wakeStopped = wakeStopped;
            this.attempts = attempts;
        }
    }

    private SessionMicHandoff() {
    }

    public static Result run(WakeStopper stopper, MicStarter starter, int attempts, long retryMs) {
        boolean wakeStopped = true;
        if (stopper != null) {
            wakeStopped = stopper.stopAndWait();
        }
        int max = Math.max(1, attempts);
        int tries = 0;
        boolean started = false;
        while (tries < max && !started) {
            tries++;
            started = starter != null && starter.start();
            if (!started && tries < max) {
                sleep(retryMs);
            }
        }
        return new Result(started, wakeStopped, tries);
    }

    static void sleep(long ms) {
        if (ms <= 0) {
            return;
        }
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
