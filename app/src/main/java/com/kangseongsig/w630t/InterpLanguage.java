package com.kangseongsig.w630t;

import java.util.Locale;

/**
 * 0.7.6 — 대면 통역에서 "상대방 언어" 선택 규칙.
 *
 * <p>자동 감지(기본)면 한국어가 아닌 모든 외국어(일본어·중국어·영어·스페인어·베트남어 등)를
 * 무조건 한국어로만 통역하고 절대 영어로 번역하지 않는다. 특정 언어(영어·일본어·중국어·
 * 스페인어·베트남어)를 고르면 그 언어로만 통역하도록 통역 시스템 프롬프트에 못 박는다.
 */
public final class InterpLanguage {

    public static final String AUTO = "auto";
    public static final String ENGLISH = "en";
    public static final String JAPANESE = "ja";
    public static final String CHINESE = "zh";
    public static final String SPANISH = "es";
    public static final String VIETNAMESE = "vi";

    /** 드롭다운 순서(자동 감지 → 영어 → 일본어 → 중국어 → 스페인어 → 베트남어)와 코드. */
    public static final String[] CODES = {AUTO, ENGLISH, JAPANESE, CHINESE, SPANISH, VIETNAMESE};

    /** 라벨 문자열 배열(res/values/strings.xml 의 interp_languages)과 같은 순서. */
    public static final int[] LABEL_RES = {
            R.string.interp_lang_auto,
            R.string.interp_lang_en,
            R.string.interp_lang_ja,
            R.string.interp_lang_zh,
            R.string.interp_lang_es,
            R.string.interp_lang_vi
    };

    private InterpLanguage() {
    }

    /** 알 수 없는 값은 자동 감지로 본다. */
    public static String normalize(String code) {
        if (code == null) {
            return AUTO;
        }
        String value = code.trim().toLowerCase(Locale.ROOT);
        for (String known : CODES) {
            if (known.equals(value)) {
                return known;
            }
        }
        return AUTO;
    }

    /** 드롭다운에서의 위치(0 = 자동 감지). */
    public static int indexOf(String code) {
        String value = normalize(code);
        for (int i = 0; i < CODES.length; i++) {
            if (CODES[i].equals(value)) {
                return i;
            }
        }
        return 0;
    }

    /** 위치(0~5) → 코드. 범위 밖은 auto. */
    public static String codeAt(int index) {
        if (index < 0 || index >= CODES.length) {
            return AUTO;
        }
        return CODES[index];
    }

    /** 프롬프트에 넣을 한국어 언어 이름. 자동 감지면 빈 문자열. */
    public static String koreanName(String code) {
        switch (normalize(code)) {
            case ENGLISH:
                return "영어";
            case JAPANESE:
                return "일본어";
            case CHINESE:
                return "중국어";
            case SPANISH:
                return "스페인어";
            case VIETNAMESE:
                return "베트남어";
            default:
                return "";
        }
    }

    /**
     * 통역 시스템 프롬프트 뒤에 붙이는 언어 규칙(최우선).
     * 자동 감지: 외국어는 무조건 한국어로만(영어로 번역 금지), 한국어는 상대 언어로.
     * 특정 언어: 상대방 언어는 ○○다. ○○가 들리면 무조건 한국어로, 한국어가 들리면 무조건 ○○로만.
     */
    public static String promptRule(String code) {
        String value = normalize(code);
        if (AUTO.equals(value)) {
            return "통역 언어 규칙(최우선): 한국어가 아닌 모든 외국어(일본어·중국어·영어·스페인어·베트남어 등)가 들리면 "
                    + "무조건 한국어로만 통역해서 말한다. 외국어를 영어로 번역하지 않는다. "
                    + "한국어가 들리면 상대의 언어(상대가 방금 쓴 외국어, 처음 시작할 때만 기본 영어)로만 통역해서 말한다.";
        }
        String name = koreanName(value);
        return "통역 언어 규칙(최우선): 상대방 언어는 " + name + "다. "
                + name + "가 들리면 무조건 한국어로만 통역해서 말한다. "
                + "한국어가 들리면 무조건 " + name + "로만 통역해서 말한다. "
                + "외국어를 영어로 번역하지 않는다.";
    }

    /**
     * 1.0.6 — 🎧 이어폰 동시통역(듣기 전용)의 언어 규칙. 상대 말만 한국어로 옮기고,
     * 한국어(또는 고른 상대 언어가 아닌 말)가 들리면 아무것도 출력하지 않는다(완전 무음).
     * 1.0.10 — "아무 말도 하지 않고 조용히 넘긴다" 같은 지시를 모델이 그대로 읽어 메타 문장을
     * 말하던 문제를 막기 위해 "아무것도 출력하지 않는다(완전 무음, 메타·설명 문장도 금지)"로 바꿨다.
     * 기존 대면 양방향 규칙({@link #promptRule})처럼 한국어를 외국어로 되돌려 말하지 않는다.
     *
     * @param code 자동 감지(auto) · 영어(en) · 일본어(ja) · 중국어(zh) · 스페인어(es) · 베트남어(vi)
     */
    public static String simultaneousRule(String code) {
        String value = normalize(code);
        if (AUTO.equals(value)) {
            return "동시통역 언어 규칙(최우선): 한국어가 아닌 모든 외국어(일본어·중국어·영어·스페인어·베트남어 등)가 들리면 "
                    + "무조건 한국어로만 통역해서 말한다. 외국어를 영어로 번역하지 않는다. "
                    + "한국어가 들리면 번역하지 않고 아무것도 출력하지 않는다(완전 무음, 메타·설명 문장도 금지).";
        }
        String name = koreanName(value);
        return "동시통역 언어 규칙(최우선): 상대방 언어는 " + name + "다. "
                + name + "가 들리면 무조건 한국어로만 통역해서 말한다. "
                + "외국어(" + name + ")를 다른 외국어로 번역하지 않는다. "
                + "한국어가 들리거나 " + name + "가 아닌 말이 들리면 번역하지 않고 아무것도 출력하지 않는다(완전 무음, 메타·설명 문장도 금지).";
    }
}
