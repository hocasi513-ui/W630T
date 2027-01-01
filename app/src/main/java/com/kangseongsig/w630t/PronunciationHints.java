package com.kangseongsig.w630t;

/**
 * 1.0.11 — 통역 화면(InterpreterActivity)·메인 화면 대화 로그에서 외국어 번역문 아래에
 * 한글 발음 표기를 붙이는 작은 상태 기계.
 *
 * <ol>
 *   <li>번역문이 외국어이고({@link PronunciationHint#needsPronunciation}) 아직 문장이 이어지는 중이
 *       아니면(끝 부호가 붙었거나 turnComplete), 잠깐(기본 350ms) 기다렸다가 발음을 묻는다.
 *       자막 조각이 하나 올 때마다 묻지 않아 통역 지연·호출 낭비가 없다.</li>
 *   <li>이미 기억해 둔 문장이면 곧바로(기다리지 않고) 그 발음을 보여 준다.</li>
 *   <li>같은 문장은 다시 묻지 않는다(중복 요청 방지).</li>
 *   <li>한국어 번역문으로 바뀌면 발음 줄을 숨긴다.</li>
 *   <li>발음은 화면 글자로만 보여 준다 — 소리로 읽지 않는다.</li>
 * </ol>
 *
 * 안드로이드 객체를 쓰지 않아 기기 없이 시험할 수 있다.
 */
public final class PronunciationHints {

    /** 발음 줄을 보여 줄 화면. */
    public interface View {
        void showLine(String line);

        void hideLine();
    }

    /** 발음 조회(실제 실행: {@link PronunciationAsk}, 시험: 가짜). */
    public interface Asker {
        void ask(String sentence, Answer answer);

        interface Answer {
            void onPronunciation(String sentence, String pronunciation);
        }
    }

    /** 지연 실행(앱: Handler, 시험: 가짜). */
    public interface Timer {
        void schedule(Runnable task, long delayMs);

        void cancel(Runnable task);
    }

    /** 자막이 멈춘 문장을 확정하기 전 잠깐 기다리는 시간. */
    static final long DEBOUNCE_MS = 350L;

    private final View view;
    private final Asker asker;
    private final Timer timer;

    /** 지금 화면에 떠 있는 외국어 번역문. */
    private String shownSentence = "";
    /** 이미 발음을 물은(묻고 있는) 문장. 같은 문장을 두 번 묻지 않는다. */
    private String requestedSentence = "";
    /** 자막이 이어지는 중이라 잠시 미뤄 둔 조회 예약. */
    private Runnable pending;

    public PronunciationHints(View view, Asker asker, Timer timer) {
        this.view = view;
        this.asker = asker;
        this.timer = timer;
    }

    /**
     * 번역문이 갱신됐다.
     *
     * @param translated          지금 통역문(외국어이거나 한국어)
     * @param translatedIsKorean  통역문이 한국어인지
     * @param complete            이번 차례가 끝났는지(turnComplete)
     */
    public void onTranslated(String translated, boolean translatedIsKorean, boolean complete) {
        String sentence = translated == null ? "" : translated.trim();
        cancelPending();
        if (!PronunciationHint.needsPronunciation(sentence, translatedIsKorean)) {
            // 이미 한국어이거나 글자가 없으면 발음 줄을 숨긴다.
            if (translatedIsKorean || !sentence.equals(shownSentence)) {
                shownSentence = "";
                requestedSentence = "";
                view.hideLine();
            }
            return;
        }
        if (!sentence.equals(shownSentence)) {
            shownSentence = sentence;
            requestedSentence = "";
            view.hideLine();
        }
        String hit = PronunciationHint.cached(sentence);
        if (hit != null) {
            view.showLine(PronunciationHint.formatLine(hit));
            return;
        }
        if (!complete && !PronunciationHint.isSettled(sentence)) {
            // 문장이 아직 이어지는 중 — 다음 조각을 기다린다(조각마다 묻지 않는다).
            return;
        }
        if (sentence.equals(requestedSentence)) {
            // 이미 이 문장을 묻고 있다(또는 물어서 기다리는 중).
            return;
        }
        final String ask = sentence;
        final Runnable task = new Runnable() {
            @Override
            public void run() {
                pending = null;
                requestedSentence = ask;
                asker.ask(ask, new Asker.Answer() {
                    @Override
                    public void onPronunciation(String askedSentence, String pronunciation) {
                        String line = PronunciationHint.formatLine(pronunciation);
                        if (!PronunciationHint.normalizeKey(askedSentence)
                                .equals(PronunciationHint.normalizeKey(shownSentence))) {
                            // 그 사이 다른 문장으로 바뀌었다 — 이 발음은 버린다.
                            return;
                        }
                        if (line.isEmpty()) {
                            // 못 구했다: 같은 문장이 다시 와도 한 번 더 시도할 수 있게 표시를 지운다.
                            requestedSentence = "";
                            view.hideLine();
                        } else {
                            // 같은 문장이 다시 와도 곧바로 보여 줄 수 있게 기억해 둔다.
                            PronunciationHint.remember(askedSentence, pronunciation);
                            view.showLine(line);
                        }
                    }
                });
            }
        };
        if (complete) {
            task.run();
        } else {
            pending = task;
            timer.schedule(task, DEBOUNCE_MS);
        }
    }

    /** 화면이 닫히거나 다른 모드로 갈 때: 예약을 취소한다(발음 줄은 그대로 둔다). */
    public void cancelPendingAsk() {
        cancelPending();
    }

    /** 번역문을 지운다(발음 줄도 숨긴다). */
    public void clear() {
        cancelPending();
        shownSentence = "";
        requestedSentence = "";
        view.hideLine();
    }

    /** 지금 발음을 기다리고 있는 예약이 있는지(시험용). */
    boolean hasPendingAsk() {
        return pending != null;
    }

    private void cancelPending() {
        if (pending != null) {
            timer.cancel(pending);
            pending = null;
        }
    }
}
