package com.kangseongsig.w630t;

/**
 * 0.7.2 — 대화 중 "마이크 소리가 실제로 들어가는지"를 메인 화면에 1초마다 보여 주기 위한 판단 규칙.
 *
 * <p>기기 없이 단위 테스트할 수 있도록 순수 함수로 둔다.
 * {@link AudioEngine} 이 재는 입력 레벨(최근 목소리 크기 입력이 있었는지)과 업링크 음소거 여부를 받아
 * 화면에 띄울 상태를 고른다.
 */
public final class MicDiagnostics {

    /** 연결 중이거나, 대화 시작 직후 아직 말하기 전. */
    public static final int STATE_STARTING = 0;
    /** 목소리 크기의 입력이 들어오고 있다. */
    public static final int STATE_LIVE = 1;
    /** 대화 중인데 입력이 없다(마이크 무음·음소거·권한 등 확인 필요). */
    public static final int STATE_SILENT = 2;
    /** 업링크를 잠시 멈춘 상태(다른 앱 통화/녹음, 통역 재생 중). */
    public static final int STATE_MUTED = 3;

    /** 대화가 열린 직후 "아직 말 안 함"과 "마이크 무음"을 가르는 유예 시간. */
    public static final long START_GRACE_MS = 2500L;
    /** 이 시간 안에 목소리 크기 입력이 있었으면 "들어오는 중"으로 본다. */
    public static final long HEARD_WINDOW_MS = 2000L;

    private MicDiagnostics() {
    }

    /**
     * @param muted        지금 업링크(마이크 → Gemini)가 멈춰 있는지
     * @param ready        Gemini 세션이 "대화 중"인지
     * @param heardRecently 최근 {@link #HEARD_WINDOW_MS} 안에 목소리 크기 입력이 있었는지
     * @param elapsedMs    대화 마이크를 연 뒤 지난 시간
     * @param everHeard    이번 대화에서 한 번이라도 목소리 크기 입력이 있었는지
     */
    /**
     * 대화 중 마이크 업링크를 잠시 멈춰야 하는지(0.7.2).
     * 통역 재생 중이거나, 실제로 다른 앱 통화/녹음이 마이크를 쓰고 있을 때만 멈춘다.
     * 오디오 초점만 잃었다는 이유로는 절대 잠그지 않는다(0.7.1에서 초점을 잃으면
     * 마이크가 영구 음소거되던 문제).
     */
    public static boolean uplinkMuted(boolean interpreterPlayback, boolean guardBusy) {
        return interpreterPlayback || guardBusy;
    }

    public static int evaluate(boolean muted, boolean ready, boolean heardRecently,
                               long elapsedMs, boolean everHeard) {
        if (muted) {
            return STATE_MUTED;
        }
        if (!ready) {
            return STATE_STARTING;
        }
        if (heardRecently) {
            return STATE_LIVE;
        }
        if (!everHeard && elapsedMs < START_GRACE_MS) {
            return STATE_STARTING;
        }
        return STATE_SILENT;
    }
}
