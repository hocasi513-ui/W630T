package com.kangseongsig.w630t;

import java.util.Locale;

/**
 * 1.0.3 — 회의 녹음 상태 기계(대기 → 녹음 중 ⇄ 일시정지 → 중지).
 *
 * <p>실제 마이크 캡처({@link MeetingRecorder})와 따로 두어, 일시정지 동안 빠진 시간을 빼고
 * 녹음한 길이를 정확히 계산한다. 시각은 인자로 받으므로 단위 시험에서 시간을 마음대로 움직인다.
 */
public final class RecordingState {

    public static final int IDLE = 0;
    public static final int RECORDING = 1;
    public static final int PAUSED = 2;

    private int state = IDLE;
    private long startedAtMs;
    private long accumulatedMs;
    private long segmentStartMs;

    public synchronized int state() {
        return state;
    }

    public synchronized boolean isActive() {
        return state != IDLE;
    }

    /** 녹음을 시작한다. 이미 진행 중이면 아무것도 바꾸지 않고 false. */
    public synchronized boolean start(long nowMs) {
        if (state != IDLE) {
            return false;
        }
        startedAtMs = nowMs;
        accumulatedMs = 0L;
        segmentStartMs = nowMs;
        state = RECORDING;
        return true;
    }

    /** 녹음을 잠시 멈춘다. 녹음 중일 때만 true. */
    public synchronized boolean pause(long nowMs) {
        if (state != RECORDING) {
            return false;
        }
        accumulatedMs += Math.max(0L, nowMs - segmentStartMs);
        segmentStartMs = 0L;
        state = PAUSED;
        return true;
    }

    /** 멈춘 녹음을 다시 시작한다. 일시정지 중일 때만 true. */
    public synchronized boolean resume(long nowMs) {
        if (state != PAUSED) {
            return false;
        }
        segmentStartMs = nowMs;
        state = RECORDING;
        return true;
    }

    /** 녹음을 끝내고 녹음한 총 길이(ms)를 돌려준다. 대기 중이면 현재까지 누적 길이. */
    public synchronized long stop(long nowMs) {
        long total = elapsedMs(nowMs);
        accumulatedMs = total;
        segmentStartMs = 0L;
        state = IDLE;
        return total;
    }

    /** 지금까지 실제로 녹음된 시간(ms). 일시정지 중에는 멈춘 시각까지의 길이. */
    public synchronized long elapsedMs(long nowMs) {
        if (state == RECORDING) {
            return accumulatedMs + Math.max(0L, nowMs - segmentStartMs);
        }
        return accumulatedMs;
    }

    /** 녹음을 처음 시작한 시각(벽시계 epoch ms). 시작 전이면 0. */
    public synchronized long startedAtMs() {
        return startedAtMs;
    }

    /** 녹음 시간 표시: 1시간 미만 "MM:SS", 1시간 이상 "H:MM:SS". */
    public static String formatElapsed(long ms) {
        long totalSeconds = Math.max(0L, ms) / 1000L;
        long hours = totalSeconds / 3600L;
        long minutes = (totalSeconds % 3600L) / 60L;
        long seconds = totalSeconds % 60L;
        if (hours > 0) {
            return String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds);
        }
        return String.format(Locale.ROOT, "%02d:%02d", minutes, seconds);
    }
}
