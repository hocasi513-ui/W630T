package com.kangseongsig.w630t;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 1.0.11 — 통역 화면의 외국어 번역문 아래에 붙이는 "한글 발음 표기" 규칙과 캐시.
 *
 * <ul>
 *   <li>이미 한국어인 문장에는 붙이지 않는다(외국어 번역문일 때만).</li>
 *   <li>화면 글자로만 쓴다 — 소리(TTS·Gemini Live 음성)로 읽지 않는다.</li>
 *   <li>같은 문장은 한 번만 묻고 기억해 둔 발음을 다시 쓴다(중복 호출 방지).</li>
 * </ul>
 *
 * 안드로이드 객체를 쓰지 않아 기기 없이 시험할 수 있다.
 */
public final class PronunciationHint {

    /** 화면에 붙이는 머리말. 예: "발음: 웨어 이즈 더 레스트룸?" */
    public static final String LABEL = "발음: ";

    /** 기억해 두는 문장 수(가장 오래된 것부터 버린다). */
    static final int MAX_CACHE = 40;

    private static final Map<String, String> CACHE = new LinkedHashMap<String, String>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
            return size() > MAX_CACHE;
        }
    };

    private PronunciationHint() {
    }

    /**
     * 이 문장에 한글 발음 표기가 필요한가 — 외국어 번역문일 때만 참이다.
     * 이미 한국어인 문장, 빈 문장, 글자가 2개 미만인 조각(기호·숫자만)은 거짓.
     */
    public static boolean needsPronunciation(String text, boolean translatedIsKorean) {
        if (text == null) {
            return false;
        }
        String trimmed = text.trim();
        if (trimmed.isEmpty()) {
            return false;
        }
        if (translatedIsKorean) {
            return false;
        }
        Boolean korean = LangDetect.isKoreanOrNull(trimmed);
        // null = 아직 판단하기 이른 짧은 조각, true = 한국어(영어 단어가 섞여도 한국어)
        return Boolean.FALSE.equals(korean);
    }

    /**
     * 번역 자막이 아직 이어지는 중인지. 문장 끝 부호(. ? ! 。 ？ ！ … ~)로 끝나면
     * 잠시 멈춘 "한 문장"으로 보고 발음을 묻는다(자막 조각마다 묻지 않게).
     */
    public static boolean isSettled(String sentence) {
        if (sentence == null) {
            return false;
        }
        String s = sentence.trim();
        if (s.isEmpty()) {
            return false;
        }
        char last = s.charAt(s.length() - 1);
        return last == '.' || last == '?' || last == '!' || last == '~' || last == '…'
                || last == '。' || last == '？' || last == '！';
    }

    /** 문장 하나에 대한 발음을 화면에 붙일 한 줄로 만든다. 예: "발음: 웨어 이즈 더 레스트룸?" */
    public static String formatLine(String pronunciation) {
        String clean = cleanAnswer(pronunciation);
        if (clean.isEmpty()) {
            return "";
        }
        return LABEL + clean;
    }

    /**
     * Gemini 답에서 발음 글자만 남긴다.
     * "[발음] ...", "발음: ..." 같은 머리말·따옴표·별표·여러 줄 설명을 떼고 한 줄만 쓴다.
     * 한글이 전혀 없는 답(영어 설명·빈 답)은 쓸 수 없으므로 빈 문자열.
     */
    public static String cleanAnswer(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.trim();
        int newline = s.indexOf('\n');
        if (newline >= 0) {
            s = s.substring(0, newline).trim();
        }
        String[] prefixes = {"[발음]", "[한글 발음]", "발음:", "발음 :", "발음", "한글 발음:", "한글 발음 :",
                "Pronunciation:", "Korean pronunciation:"};
        boolean stripped = true;
        while (stripped) {
            stripped = false;
            for (String prefix : prefixes) {
                if (s.regionMatches(true, 0, prefix, 0, prefix.length())) {
                    s = s.substring(prefix.length()).trim();
                    stripped = true;
                }
            }
        }
        // 앞뒤의 따옴표·괄호·강조 별표 제거
        s = stripEdges(s, "\"'“”‘’`*[]()<>");
        s = s.trim();
        if (s.isEmpty() || !containsHangul(s)) {
            return "";
        }
        return s;
    }

    /** 외국어 문장의 한글 발음만 물어보는 프롬프트. */
    public static String promptFor(String sentence) {
        return "너는 한국어 발음 표기 도우미다. 아래 외국어 문장을 한국 사람이 소리 내어 읽을 때의 "
                + "한국어 발음을 한글로만 적어 줘.\n"
                + "규칙:\n"
                + "- 번역하거나 뜻을 설명하지 마라. 오직 어떻게 읽는지(발음)만 적는다.\n"
                + "- [발음], 발음:, 따옴표, 언어 이름, 설명 같은 것은 붙이지 말고 한글 발음만 한 줄로 출력한다.\n"
                + "- 원어 발음에 가장 가깝게, 한국 사람이 바로 읽을 수 있게 자연스럽게 적는다.\n"
                + "- 원문이 이미 한국어면 아무것도 출력하지 않는다.\n"
                + "예: Where is the restroom? → 웨어 이즈 더 레스트룸?\n"
                + "예: すみません → 스미마셍\n"
                + "예: 谢谢 → 셰셰\n"
                + "예: ¿Dónde está el baño? → 돈데 에스타 엘 바뇨?\n"
                + "외국어 문장: " + (sentence == null ? "" : sentence.trim());
    }

    // ---- 캐시(같은 문장은 한 번만 묻는다) ----

    /** 캐시·중복 비교용 열쇠: 앞뒤 공백 제거, 연속 공백 하나, 소문자. */
    public static String normalizeKey(String sentence) {
        if (sentence == null) {
            return "";
        }
        return sentence.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    /** 기억해 둔 발음(없으면 null). */
    public static String cached(String sentence) {
        String key = normalizeKey(sentence);
        if (key.isEmpty()) {
            return null;
        }
        synchronized (CACHE) {
            return CACHE.get(key);
        }
    }

    /** 발음을 기억해 둔다(빈 답은 기억하지 않는다). */
    public static void remember(String sentence, String pronunciation) {
        String key = normalizeKey(sentence);
        String clean = cleanAnswer(pronunciation);
        if (key.isEmpty() || clean.isEmpty()) {
            return;
        }
        synchronized (CACHE) {
            CACHE.put(key, clean);
        }
    }

    /** 시험용: 캐시를 비운다. */
    static void clearCacheForTest() {
        synchronized (CACHE) {
            CACHE.clear();
        }
    }

    private static boolean containsHangul(String text) {
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (cp >= 0xAC00 && cp <= 0xD7A3) {
                return true;
            }
        }
        return false;
    }

    private static String stripEdges(String s, String edges) {
        int start = 0;
        int end = s.length();
        while (start < end && edges.indexOf(s.charAt(start)) >= 0) {
            start++;
        }
        while (end > start && edges.indexOf(s.charAt(end - 1)) >= 0) {
            end--;
        }
        return s.substring(start, end);
    }
}
