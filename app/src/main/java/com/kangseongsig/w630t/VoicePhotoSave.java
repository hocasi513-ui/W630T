package com.kangseongsig.w630t;

/**
 * 1.0.14 — "사진 찍어 줘" 같은 <b>단순 촬영 음성 명령</b> 판정과 결과 문구.
 *
 * <p>1.0.15 — 말로 "사진 찍어 줘" 하면 이제 저화질 BLE 썸네일(512×288, 21KB)을 갤러리에 저장하지
 * 않고, 안경 메모리에 <b>원본만 찍어 둔다</b>({@link GlassesCamera#captureToGlassesMemory}).
 * 찍은 장수는 "대기 N장"({@link ShutterAutoSave#pendingMessage})으로 세고, 나중에 "사진 가져와"라고
 * 하면 {@link GlassesWifiImporter} 가 안경 Wi-Fi로 원본(600KB+)을 한꺼번에 가져온다.
 *
 * <p>물리 버튼 알림({@link ShutterAutoSave})과 짝을 이룬다. 사용자가 말로
 * "사진 찍어 줘"·"사진 찍어"·"사진 한 장 찍어"·"한 장 찍어 줘"·"찰칵"처럼 <b>사진 내용을 묻지 않고</b>
 * 찍어 달라고 하면, AI에게 묻는 look_and_answer 흐름이 아니라 v1.0.13 의 촬영 흐름
 * (0x41 화질·셔터 명령, FreshGattState·CaptureRetry)으로 안경 메모리에 원본을 찍는다.
 *
 * <p>"사진이 뭐야", "이거 뭐야", "찍어서 물어보기", "찍어서 알려줘"처럼 사진 내용을 묻는 말은
 * 거짓으로 돌려 기존 AI 사진 질문 흐름(look_and_answer)이 그대로 맡게 한다.
 *
 * <p>안드로이드 API 에 기대지 않는 순수 자바라 단위 시험으로 그대로 검증한다.
 */
public final class VoicePhotoSave {

    /** 질문·해설·전달을 바라는 말이면 AI 사진 질문 흐름으로 남긴다. */
    static final String[] REJECT_CUES = {
            "뭐", "무엇", "뭔", "알려", "설명", "보여", "읽어", "물어", "찾아",
            "번역", "해석", "분석", "어때", "어떤", "누구", "몇", "왜", "어떻게",
            "잘찍", "보내", "어디", "언제"
    };

    /** 부정·금지·중단 문맥이면 촬영하지 않는다. */
    static final String[] NEGATION_CUES = {
            "지마", "지말", "안찍", "못찍", "하지마", "필요없", "싫", "안돼", "안되", "그만"
    };

    /** 1.0.16 — 안경 메모리에 원본을 찍어 뒀을 때 소리로 알려 주는 말은 "찰칵" 한 마디뿐이다. */
    static final String SNAP_SPEECH = "찰칵";

    private VoicePhotoSave() {
    }

    /**
     * 최근 사용자 발화가 "사진만 찍어 달라"는 단순 촬영 명령인지 판정한다.
     *
     * <ul>
     *   <li>마지막 문장만 보고, 의문 표시({@code ?})가 있으면 거짓</li>
     *   <li>질문·해설·전달 낱말(뭐·알려·설명·보여·읽어·물어·보내 등)이 있으면 거짓
     *       → "사진이 뭐야", "이거 뭐야", "찍어서 물어보기", "찍어서 알려줘" 는 AI 사진 질문 흐름 유지</li>
     *   <li>부정·금지 낱말(지마·안찍·그만 등)이 있으면 거짓</li>
     *   <li>사진을 가리키는 낱말(사진·찰칵·한장)과 찍는 동작(찍·찰칵·촬영)이 모두 있어야 참</li>
     *   <li>간단한 영어 "take a photo"·"take a picture" 도 인정한다(질문·설명 낱말이 없을 때만)</li>
     * </ul>
     * 예: "사진 찍어 줘"·"사진 찍어줘"·"사진 찍어"·"사진 한 장 찍어"·"한 장 찍어 줘"·"찰칵" → 참,
     * "사진이 뭐야"·"이거 뭐야"·"찍어서 물어보기"·"찍어서 알려줘"·"사진 찍지 마" → 거짓.
     */
    static boolean isSimplePhotoSaveCommand(String transcript) {
        if (transcript == null) {
            return false;
        }
        String raw = transcript.trim();
        if (raw.isEmpty()) {
            return false;
        }
        String last = lastSentence(raw);
        if (last.indexOf('?') >= 0 || last.indexOf('？') >= 0) {
            return false;
        }
        String norm = normalize(last);
        if (norm.isEmpty()) {
            return false;
        }
        for (String cue : REJECT_CUES) {
            if (norm.contains(cue)) {
                return false;
            }
        }
        for (String neg : NEGATION_CUES) {
            if (norm.contains(neg)) {
                return false;
            }
        }
        boolean photoWord = norm.contains("사진") || norm.contains("찰칵") || norm.contains("한장");
        boolean shutter = norm.contains("찍") || norm.contains("찰칵") || norm.contains("촬영");
        if (photoWord && shutter) {
            return true;
        }
        if ((norm.contains("takeaphoto") || norm.contains("takephoto")
                || norm.contains("takeapicture") || norm.contains("takepicture"))
                && !norm.contains("what") && !norm.contains("describe")
                && !norm.contains("read") && !norm.contains("tell") && !norm.contains("show")) {
            return true;
        }
        return false;
    }

    /** 마지막 문장/구절만 꺼낸다(앞선 잡담이 섞여도 마지막 명령만 본다). 꼬리 문장부호는 남겨 의문 표시를 본다. */
    static String lastSentence(String raw) {
        int start = 0;
        for (int i = 0; i < raw.length() - 1; i++) {
            char c = raw.charAt(i);
            if (c == '.' || c == '!' || c == '?' || c == '。' || c == '！' || c == '？' || c == '\n') {
                int j = i + 1;
                while (j < raw.length() && Character.isWhitespace(raw.charAt(j))) {
                    j++;
                }
                if (j < raw.length()) {
                    start = j;
                }
            }
        }
        return raw.substring(start).trim();
    }

    /** 공백·문장부호를 빼고 소문자로 맞춘 비교용 낱말. */
    static String normalize(String text) {
        if (text == null) {
            return "";
        }
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isLetterOrDigit(c)) {
                out.append(Character.toLowerCase(c));
            }
        }
        return out.toString();
    }

    /** 1.0.16 — 원본을 찍어 뒀을 때 소리로 알려 줄 말: "찰칵" 한 마디. */
    static String snapSpeech() {
        return SNAP_SPEECH;
    }

    /** 1.0.15 — 상태 줄·대화 로그에 남기는 한 줄: 📸 안경에 원본 저장됨 (대기 N장 · "사진 가져와"로 받기) */
    static String snapStatus(int pendingCount) {
        return ShutterAutoSave.pendingMessage(pendingCount);
    }

    /** 1.0.15 — 촬영 실패 문구. */
    static String errorMessage(String reason) {
        String base = "사진을 찍지 못했어요";
        if (reason == null || reason.trim().isEmpty()) {
            return base;
        }
        return base + ": " + reason.trim();
    }

    /**
     * 1.0.16 — 촬영이 끝난 뒤 모델이 사진 내용을 해설하거나 다른 안내를 덧붙이지 않고
     * 정확히 "찰칵" 한 마디만 말하도록 보내는 시스템 문장.
     */
    static String confirmationPrompt(String speech) {
        return "[시스템] 앱이 방금 안경 카메라로 사진 1장을 찍어 안경 메모리에 원본으로 저장해 뒀습니다. "
                + "사용자에게는 정확히 \"" + speech + "\" 한 단어만 말하세요. "
                + "사진 내용은 설명하지 말고 다른 말도 덧붙이지 마세요. 예외 없이 \"" + speech + "\"만 말합니다.";
    }
}
