package com.kangseongsig.w630t;

/**
 * 1.0.10 — 한 차례(turn)의 모델 출력 자막 조각과 오디오를 보며, 그 차례가 메타/침묵 문구인지
 * 확정될 때까지 잠깐 보류했다가 정상 번역이면 그대로 내보내고 메타 문구면 통째로 버리는 상태 기계.
 *
 * <p>Gemini Live 는 한 문장을 여러 자막 조각으로 나눠 보낸다(예: "아무 말도 " → "하지 않습니다.").
 * 첫 조각만 보고 버리면 정상 번역("아무래도 좋아요" 등)을 잃을 수 있고, 바로 내보내면 메타 문구의
 * 앞부분이 화면에 찍힌다. 그래서 {@link MetaReplyFilter#isPossibleMetaPrefix(String)} 로 앞부분일
 * 가능성이 있는 동안만 자막과 오디오를 붙잡아 두고, 메타 문구로 확정되면 그 차례 전체를 버린다.
 *
 * <p>보류 한도(오디오 바이트)를 넘겼는데도 자막이 확정되지 않으면 정상 번역으로 본다(아주 작은
 * 목소리나 자막 없이 오는 오디오를 잃지 않기 위한 보수적 안전장치).
 */
public final class MetaReplyGuard {

    /** 자막: 아직 판단 전이라 보류. */
    public static final int TEXT_HOLD = 0;
    /** 자막: 정상 번역(또는 보류했던 앞 조각까지 확정)이라 지금 내보낸다. */
    public static final int TEXT_EMIT = 1;
    /** 자막: 메타/침묵 문구로 확정 — 이번 차례 출력 전체를 버린다. */
    public static final int TEXT_SUPPRESS = 2;

    /** 오디오: 아직 판단 전이라 서비스가 잠시 보류한다. */
    public static final int AUDIO_HOLD = 0;
    /** 오디오: 정상 — 보류했던 오디오가 있으면 함께 재생하고 이 조각도 재생한다. */
    public static final int AUDIO_PLAY = 1;
    /** 오디오: 메타 문구로 확정 — 보류했던 오디오까지 모두 버린다. */
    public static final int AUDIO_DROP = 2;

    /** 24kHz 모노 PCM16 기준 1ms = 48바이트. */
    static final int BYTES_PER_MS = 48;
    /** 자막이 아직 한 조각도 오지 않았을 때 오디오를 붙잡아 둘 최대 시간(약 300ms). */
    static final int HOLD_NO_TEXT_MAX_MS = 300;
    /** 메타 문구의 앞부분일 수 있는 자막이 온 뒤, 확정을 기다리며 오디오를 붙잡아 둘 최대 시간(약 3초). */
    static final int HOLD_PREFIX_MAX_MS = 3000;

    public static final class TextStep {
        public final int action;
        /** action == TEXT_EMIT 일 때 내보낼 텍스트(보류해 둔 앞 조각 포함). 그 밖에는 null. */
        public final String text;

        TextStep(int action, String text) {
            this.action = action;
            this.text = text;
        }
    }

    public static final class AudioStep {
        public final int action;
        /** AUDIO_PLAY 로 넘어가며 보류했던 자막이 정상으로 확정되면 함께 내보낼 그 텍스트(없으면 null). */
        public final String textToEmit;

        AudioStep(int action, String textToEmit) {
            this.action = action;
            this.textToEmit = textToEmit;
        }
    }

    private final StringBuilder pendingText = new StringBuilder();
    private int decision = TEXT_HOLD;
    private int heldAudioBytes = 0;

    /** 모델 출력 자막 조각 하나를 받아 지금 내보낼지 보류할지 버릴지 돌려준다. */
    public synchronized TextStep onTranscript(String chunk) {
        if (decision == TEXT_SUPPRESS) {
            return new TextStep(TEXT_SUPPRESS, null);
        }
        if (decision == TEXT_EMIT) {
            if (chunk == null || chunk.isEmpty()) {
                return new TextStep(TEXT_HOLD, null);
            }
            return new TextStep(TEXT_EMIT, chunk);
        }
        if (chunk == null || chunk.isEmpty()) {
            return new TextStep(TEXT_HOLD, null);
        }
        pendingText.append(chunk);
        String acc = pendingText.toString();
        if (MetaReplyFilter.isMetaSilenceText(acc)) {
            decision = TEXT_SUPPRESS;
            pendingText.setLength(0);
            heldAudioBytes = 0;
            return new TextStep(TEXT_SUPPRESS, null);
        }
        if (MetaReplyFilter.isPossibleMetaPrefix(acc)) {
            return new TextStep(TEXT_HOLD, null);
        }
        decision = TEXT_EMIT;
        String emit = acc;
        pendingText.setLength(0);
        heldAudioBytes = 0;
        return new TextStep(TEXT_EMIT, emit);
    }

    /** 모델 오디오 조각 하나(바이트 수)를 받아 지금 재생할지 보류할지 버릴지 돌려준다. */
    public synchronized AudioStep onAudio(int pcmBytes) {
        if (decision == TEXT_SUPPRESS) {
            return new AudioStep(AUDIO_DROP, null);
        }
        if (decision == TEXT_EMIT) {
            return new AudioStep(AUDIO_PLAY, null);
        }
        int bytes = Math.max(1, pcmBytes);
        int cap = (pendingText.length() > 0 ? HOLD_PREFIX_MAX_MS : HOLD_NO_TEXT_MAX_MS) * BYTES_PER_MS;
        if (heldAudioBytes + bytes > cap) {
            // 오디오가 계속 흐르는데 자막이 아직 확정되지 않았다 → 정상 번역으로 보고 보류를 푼다.
            decision = TEXT_EMIT;
            String emit = pendingText.length() == 0 ? null : pendingText.toString();
            pendingText.setLength(0);
            heldAudioBytes = 0;
            return new AudioStep(AUDIO_PLAY, emit);
        }
        heldAudioBytes += bytes;
        return new AudioStep(AUDIO_HOLD, null);
    }

    /**
     * 차례가 끝났을 때 아직 보류 중이던 자막이 있으면 내보낼 문자열로 돌려준다.
     * 메타 문구로 확정된 차례면 null. 보류를 푼 뒤이므로 다음 차례를 위해 {@link #reset()} 을 부른다.
     */
    public synchronized String finishTurn() {
        String emit = null;
        if (decision == TEXT_HOLD && pendingText.length() > 0) {
            emit = pendingText.toString();
            decision = TEXT_EMIT;
        }
        pendingText.setLength(0);
        heldAudioBytes = 0;
        return emit;
    }

    /** 새 차례(또는 새 세션)를 위해 상태를 비운다. */
    public synchronized void reset() {
        pendingText.setLength(0);
        decision = TEXT_HOLD;
        heldAudioBytes = 0;
    }

    /** 이번 차례가 메타 문구로 확정되어 버려졌는가. */
    public synchronized boolean isSuppressed() {
        return decision == TEXT_SUPPRESS;
    }

    /** 아직 판단 전(자막·오디오 보류 중)인가. */
    public synchronized boolean isPending() {
        return decision == TEXT_HOLD;
    }
}
