package com.kangseongsig.w630t;

/**
 * 대면 통역에서 글자만 보고 한국어인지 외국어인지 가른다.
 * Gemini Live 의 입력/출력 자막(transcription)이 짧게 조각조각 오기 때문에
 * 글자가 2개 미만이면 판단하지 않고(null) 넘긴다.
 */
public final class LangDetect {

    private LangDetect() {
    }

    /** 한국어면 true, 외국어면 false, 아직 판단하기 이르면 null. */
    public static Boolean isKoreanOrNull(String text) {
        if (text == null || text.trim().isEmpty()) {
            return null;
        }
        int hangul = 0;
        int foreign = 0;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (isHangul(cp)) {
                hangul++;
            } else if (isForeignLetter(cp)) {
                foreign++;
            }
        }
        int total = hangul + foreign;
        if (total < 2) {
            return null;
        }
        return hangul * 2 >= total;
    }

    public static boolean isKorean(String text) {
        Boolean value = isKoreanOrNull(text);
        return value != null && value;
    }

    /**
     * 출력 자막으로 방향을 바로잡을 때 쓰는 더 엄한 판단.
     * 한글 비율이 60% 이상이면 한국어, 25% 이하면 외국어, 그 사이(섞인 글)면 null.
     * 이름·지명이 섞인 한국어 문장을 외국어로 잘못 몰아가는 것을 막는다.
     */
    public static Boolean confidentKoreanOrNull(String text) {
        if (text == null || text.trim().isEmpty()) {
            return null;
        }
        int hangul = 0;
        int foreign = 0;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (isHangul(cp)) {
                hangul++;
            } else if (isForeignLetter(cp)) {
                foreign++;
            }
        }
        int total = hangul + foreign;
        if (total < 4) {
            return null;
        }
        double ratio = (double) hangul / total;
        if (ratio >= 0.6) {
            return Boolean.TRUE;
        }
        if (ratio <= 0.25) {
            return Boolean.FALSE;
        }
        return null;
    }

    /** 화면에 붙일 언어 이름. 판단이 안 되면 빈 문자열. */
    public static String label(String text) {
        Boolean korean = isKoreanOrNull(text);
        if (korean == null) {
            return "";
        }
        if (korean) {
            return "한국어";
        }
        if (contains(text, 0x3040, 0x30FF)) {
            return "日本語";
        }
        if (contains(text, 0x4E00, 0x9FFF)) {
            return "中文";
        }
        if (contains(text, 0x0400, 0x04FF)) {
            return "Русский";
        }
        if (contains(text, 0x0600, 0x06FF)) {
            return "العربية";
        }
        return "English";
    }

    private static boolean contains(String text, int from, int to) {
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (cp >= from && cp <= to) {
                return true;
            }
        }
        return false;
    }

    private static boolean isHangul(int cp) {
        return (cp >= 0xAC00 && cp <= 0xD7A3)   // 완성형 음절
                || (cp >= 0x1100 && cp <= 0x11FF) // 자모
                || (cp >= 0x3130 && cp <= 0x318F) // 호환 자모
                || (cp >= 0xA960 && cp <= 0xA97F);
    }

    private static boolean isForeignLetter(int cp) {
        if ((cp >= 'A' && cp <= 'Z') || (cp >= 'a' && cp <= 'z')) {
            return true;
        }
        return (cp >= 0x00C0 && cp <= 0x024F)   // 라틴 확장
                || (cp >= 0x0370 && cp <= 0x03FF) // 그리스
                || (cp >= 0x0400 && cp <= 0x04FF) // 키릴
                || (cp >= 0x0590 && cp <= 0x05FF) // 히브리
                || (cp >= 0x0600 && cp <= 0x06FF) // 아랍
                || (cp >= 0x0900 && cp <= 0x097F) // 데바나가리
                || (cp >= 0x0E00 && cp <= 0x0E7F) // 태국
                || (cp >= 0x3040 && cp <= 0x30FF) // 히라가나·가타카나
                || (cp >= 0x3400 && cp <= 0x4DBF) // 한자 확장
                || (cp >= 0x4E00 && cp <= 0x9FFF); // 한자
    }
}
