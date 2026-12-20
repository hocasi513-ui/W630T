package com.kangseongsig.w630t;

/**
 * 0.9.10 — 대화 자막을 한 차례(turn)마다 한 줄로 합쳐 기록한다.
 *
 * <p>Gemini Live 의 outputTranscription 은 완성된 문장이 아니라 몇 낱말짜리 조각으로 계속
 * 흘러온다(한 문장에 6조각 이상). 예전에는 조각마다 {@code "AI: " + text + "\n"} 를 붙여
 * 화면·노트에 같은 AI 답변이 여러 줄로 쪼개져 보였다. 이 클래스는 한 차례의 AI 출력 조각을
 * 같은 {@code "AI: "} 줄에 이어 붙이고, 차례가 끝나거나 다른 발화("나: ...")가 시작될 때만
 * 줄을 닫는다(줄바꿈).
 *
 * <p>화면 표시도 {@link #appendOutput(String)} 이 돌려주는 값(새 줄 시작 여부)을 그대로 써서
 * 서비스와 화면이 같은 기준으로 줄을 나눈다.
 */
public final class TranscriptLines {

    private final StringBuilder out = new StringBuilder();
    /** 지금 "AI: " 줄이 열려 있는지(줄바꿈 전). */
    private boolean outputOpen = false;

    /**
     * AI 출력 조각 하나를 붙인다.
     *
     * @return true 면 새 "AI: " 줄을 시작한 것, false 면 직전 AI 줄에 이어 붙인 것
     *         (빈 조각이면 아무것도 하지 않고 false).
     */
    public synchronized boolean appendOutput(String chunk) {
        if (chunk == null || chunk.isEmpty()) {
            return false;
        }
        boolean startsNewLine = !outputOpen;
        if (startsNewLine) {
            out.append("AI: ");
        }
        out.append(chunk);
        outputOpen = true;
        return startsNewLine;
    }

    /** 열려 있는 AI 줄을 닫는다(줄바꿈 추가). 차례가 끝났을 때(onTurnComplete·onInterrupted). */
    public synchronized void endOutput() {
        if (outputOpen) {
            out.append('\n');
            outputOpen = false;
        }
    }

    /** "나: ..."·사진 답변처럼 한 줄짜리 기록을 붙인다. 열려 있는 AI 줄은 먼저 닫는다. */
    public synchronized void appendLine(String speaker, String body) {
        endOutput();
        out.append(speaker).append(": ").append(body).append('\n');
    }

    /** 지금까지 기록한 자막 전체(열려 있는 AI 줄은 닫아서 돌려준다). 노트 저장에 쓴다. */
    public synchronized String text() {
        endOutput();
        return out.toString();
    }

    /** 기록을 비운다(새 세션 시작 때). */
    public synchronized void clear() {
        out.setLength(0);
        outputOpen = false;
    }

    /** 열려 있는 AI 줄이 있는지(진단·시험용). */
    public synchronized boolean isOutputOpen() {
        return outputOpen;
    }
}
