package com.kangseongsig.w630t;

/**
 * 1.0.15 — "사진 가져와" 같은 <b>원본 일괄 가져오기 음성 명령</b> 판정과 안내 문구.
 *
 * <p>성식 님이 고른 방식(②): 안경 물리 버튼이나 말로 "사진 찍어 줘" 해서 안경 메모리에 원본만
 * 빠르게 모아 두고, 대화 중에 "사진 가져와"라고 말하면 기존 안경 Wi-Fi 가져오기
 * ({@link GlassesWifiImporter})로 원본(600KB+)을 Pictures/AirVoiceAI 에 한꺼번에 저장한다.
 *
 * <p>오탐 방지: "사진이 뭐야"·"사진 보여줘"·"사진 찍어"·"찍어서 알려줘"·"사진 지워"처럼
 * 묻거나·찍거나·지우는 말, 의문문은 거짓으로 돌려 기존 흐름(AI 사진 질문·사진 찍기·비우기)에 맡긴다.
 *
 * <p>안드로이드 API 에 기대지 않는 순수 자바라 단위 시험으로 그대로 검증한다.
 */
public final class VoicePhotoImport {

    /** 묻기·설명·촬영·삭제 등 다른 의도가 섞인 말이면 가져오기 명령이 아니다. */
    static final String[] REJECT_CUES = {
            "뭐", "무엇", "뭔", "알려", "설명", "보여", "읽어", "물어", "찾아",
            "번역", "해석", "분석", "어때", "어떤", "누구", "몇", "왜", "어떻게",
            "찍", "찰칵", "촬영", "지워", "지우", "삭제", "비워", "비우", "그만", "가져올게",
            "what", "describe", "read", "tell", "show", "delete", "erase", "take"
    };

    /** 부정·금지·중단 문맥이면 가져오지 않는다. */
    static final String[] NEGATION_CUES = {
            "지마", "지말", "안가져", "못가져", "하지마", "필요없", "싫", "안돼", "안되", "그만", "취소"
    };

    /** 가져오는 동작을 뜻하는 낱말(정규화 문자열 기준). */
    static final String[] IMPORT_VERBS = {
            "가져와", "가져오", "옮겨", "받아와", "받아줘", "다운로드", "import", "download"
    };

    /** 가져올 대상(사진·원본)을 가리키는 낱말. */
    static final String[] IMPORT_OBJECTS = {
            "사진", "원본", "photo", "picture", "image"
    };

    /** 완료 메시지에서 안경 메모리 비우기 결과를 알아보는 표시(GlassesWifiImporter 문자열과 같은 문구). */
    static final String MARK_CLEARED = "안경 메모리 비움";
    static final String MARK_CLEAR_FAILED = "안경 비우기 실패";
    static final String MARK_CANCELLED = "취소";

    /** 가져오기 시작 상태 문구. */
    static final String START_STATUS = "📶 안경 원본 사진 가져오는 중…";
    /** 상태 줄·대화 로그 앞에 붙는 꼬리표. */
    static final String STATUS_PREFIX = "📶 ";

    private VoicePhotoImport() {
    }

    /**
     * 최근 사용자 발화가 "안경에 저장된 사진 원본을 폰으로 가져와"라는 명령인지 판정한다.
     *
     * <ul>
     *   <li>마지막 문장만 보고, 의문 표시({@code ?})가 있으면 거짓</li>
     *   <li>묻기·설명·촬영·삭제 낱말(뭐·보여·알려·찍·지워·비워 등)이 있으면 거짓</li>
     *   <li>부정·금지 낱말(지마·안가져·취소 등)이 있으면 거짓</li>
     *   <li>가져오는 동작(가져와·가져오·옮겨·받아와·다운로드·import 등)과
     *       대상(사진·원본·photo·picture·image)이 모두 있어야 참</li>
     * </ul>
     * 예: "사진 가져와", "사진 가져와 줘", "사진 다 가져와", "원본 가져와", "안경 사진 가져와",
     * "사진 옮겨 줘", "사진 받아 와", "import photos" → 참,
     * "사진이 뭐야", "사진 보여줘", "사진 찍어", "찍어서 알려줘", "사진 지워" → 거짓.
     */
    static boolean isPhotoImportCommand(String transcript) {
        if (transcript == null) {
            return false;
        }
        String raw = transcript.trim();
        if (raw.isEmpty()) {
            return false;
        }
        String last = VoicePhotoSave.lastSentence(raw);
        if (last.indexOf('?') >= 0 || last.indexOf('？') >= 0) {
            return false;
        }
        String norm = VoicePhotoSave.normalize(last);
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
        boolean verb = false;
        for (String v : IMPORT_VERBS) {
            if (norm.contains(v)) {
                verb = true;
                break;
            }
        }
        if (!verb) {
            return false;
        }
        for (String o : IMPORT_OBJECTS) {
            if (norm.contains(o)) {
                return true;
            }
        }
        return false;
    }

    /** 가져오기 완료 메시지가 안경 메모리 비움까지 성공했는지. */
    static boolean memoryCleared(String doneMessage) {
        return doneMessage != null && doneMessage.contains(MARK_CLEARED);
    }

    /** 가져오기 완료 메시지에서 안경 메모리 비우기가 실패했는지. */
    static boolean memoryClearFailed(String doneMessage) {
        return doneMessage != null && doneMessage.contains(MARK_CLEAR_FAILED);
    }

    /** 가져오기 완료 메시지가 사용자 취소로 끝났는지. */
    static boolean cancelled(String doneMessage) {
        return doneMessage != null && doneMessage.contains(MARK_CANCELLED);
    }

    /**
     * 가져오기가 끝났을 때 소리로 짧게 알려 줄 문장 — 성공/실패 장수와 안경 메모리 비우기 여부.
     */
    static String doneSpeech(int saved, int failed, int skipped, String doneMessage) {
        if (cancelled(doneMessage)) {
            return saved > 0 ? "가져오기를 취소했어요. 저장한 사진은 " + saved + "장이에요."
                    : "가져오기를 취소했어요.";
        }
        boolean cleared = memoryCleared(doneMessage);
        boolean clearFailed = memoryClearFailed(doneMessage);
        if (saved > 0 && failed == 0) {
            String base = "사진 가져오기 완료! 원본 " + saved + "장을 폰에 저장했어요.";
            if (cleared) {
                return base + " 안경 메모리도 비웠어요.";
            }
            if (clearFailed) {
                return base + " 다만 안경 메모리는 비우지 못했어요.";
            }
            return base;
        }
        if (saved > 0) {
            return "사진 " + saved + "장은 저장했고 " + failed + "장은 실패했어요.";
        }
        if (failed > 0) {
            return "사진을 가져오지 못했어요. " + failed + "장 실패했어요.";
        }
        String base = "새로 가져올 사진이 없어요.";
        if (skipped > 0) {
            base += " 이미 가져온 " + skipped + "장은 건너뛰었어요.";
        }
        return base;
    }

    /** 상태 줄·대화 로그에 남기는 한 줄: "📶 가져오기 완료: 3개 저장 · 건너뜀 0개 · 안경 메모리 비움". */
    static String statusLine(String doneMessage) {
        String message = doneMessage == null ? "" : doneMessage.trim();
        return STATUS_PREFIX + message;
    }

    /** 가져오기 실패를 소리로 알려 줄 문장. */
    static String errorSpeech(String message) {
        String m = message == null ? "" : message.trim();
        if (m.isEmpty()) {
            return "사진 가져오기 실패";
        }
        if (m.startsWith("사진 가져오기 실패") || m.startsWith("가져오기 실패")) {
            return m;
        }
        return "사진 가져오기 실패: " + m;
    }

    /** 가져오기가 끝난 뒤 모델이 결과만 짧게 말하도록 보내는 시스템 문장. */
    static String confirmationPrompt(String speech) {
        return "[시스템] 앱이 안경 Wi-Fi로 안경 메모리의 사진 원본을 폰 갤러리(Pictures/AirVoiceAI)에 가져왔습니다. "
                + "사용자에게 다음 문장만 그대로 짧게 말하세요. 다른 말도 덧붙이지 마세요: " + speech;
    }
}
