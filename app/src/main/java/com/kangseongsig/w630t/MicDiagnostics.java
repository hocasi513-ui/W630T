package com.kangseongsig.w630t;

import java.util.Locale;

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
    /** 업링크를 잠시 멈춘 상태(다른 앱 통화/녹음, 폰 스피커 재생 중). */
    public static final int STATE_MUTED = 3;

    /**
     * 0.7.5 — 모델 목소리가 끝난 뒤 스피커 ↔ 마이크 사이 잔향이 사라질 때까지
     * 업링크를 조금 더 잠가 두는 시간.
     * 0.9.10 — 350 → 1100ms. AudioTrack 버퍼가 48,000바이트(24kHz PCM16 약 1.0초)라
     * 마지막 쓰기 뒤에도 최대 1초 동안 스피커에서 소리가 나온다. turnComplete 는 스트리밍이
     * 끝난 뒤(긴 이야기는 소리가 20초 넘게 남은 채) 먼저 올 수 있어, 350ms 에 마이크를 열면
     * 이야기 도중 스피커 잔향이 마이크로 들어가 Gemini 가 자기 말을 끊고 반복한다
     * ("AI: … 찾으며" → "나: 찾으며"). 하드웨어 버퍼(1.0초)를 덮는 1.1초를 유지한다.
     */
    public static final long PHONE_ECHO_TAIL_MS = 1100L;

    /** 대화가 열린 직후 "아직 말 안 함"과 "마이크 무음"을 가르는 유예 시간. */
    public static final long START_GRACE_MS = 2500L;
    /** 이 시간 안에 목소리 크기 입력이 있었으면 "들어오는 중"으로 본다. */
    public static final long HEARD_WINDOW_MS = 2000L;
    /**
     * 0.9.11 — 풀듀플렉스(모델이 말하는 중에도 마이크를 열어 두기)를 명시적으로 켰을 때만 참.
     * 기본은 false — 출력 종류와 무관하게 모델 발화 중·재생 꼬리에는 업링크를 잠근다.
     */
    public static final boolean FULL_DUPLEX_DEFAULT = false;

    /**
     * 0.9.12 — 오픈이어 AI 안경으로 알아볼 블루투스 이름 접두사(대소문자·공백·기호 무시).
     * W630T·AG66(HeyCyan/EYEVUE 계열)과 저장해 둔 안경을 판별한다.
     */
    private static final String[] OPEN_EAR_GLASSES_PREFIXES = {
            "W630T", "AG66", "HEYCYAN", "EYEVUE", "CYAN", "SMARTGLASSES"
    };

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
     * 0.7.2 — 대화 중 마이크 업링크를 잠시 멈춰야 하는지.
     * 폰 스피커 재생 중이거나, 실제로 다른 앱 통화/녹음이 마이크를 쓰고 있을 때만 멈춘다.
     * 오디오 초점만 잃었다는 이유로는 절대 잠그지 않는다(0.7.1에서 초점을 잃으면
     * 마이크가 영구 음소거되던 문제).
     */
    public static boolean uplinkMuted(boolean playbackMute, boolean guardBusy) {
        return playbackMute || guardBusy;
    }

    /**
     * 0.7.5 — 지금 소리가 폰 스피커로 나가는지(블루투스 이어폰 없음 기준).
     * 폰 경로(안경 미연결)이거나, 통역에서 상대에게 보여 줄 말을 미디어 경로(폰 스피커)로
     * 내보내거나, 안경 연결 중이라도 "폰 스피커 강제"를 켠 경우다.
     *
     * <p>0.7.6 — 폰 경로에서도 블루투스 이어폰(Buds 등)으로 소리가 나갈 수 있으므로,
     * 실제 이어폰 출력 여부를 아는 {@link #isPhoneSpeakerOutput(boolean, boolean, boolean, boolean)}
     * 을 쓰는 것이 정확하다. 이 3인자 함수는 이어폰이 없다고 보고 판단한다.
     */
    public static boolean isPhoneSpeakerOutput(boolean routedToGlasses, boolean forceSpeaker,
                                               boolean interpreterToCounterpart) {
        return isPhoneSpeakerOutput(routedToGlasses, forceSpeaker,
                interpreterToCounterpart, false);
    }

    /**
     * 0.7.6 — 지금 소리가 **정말 폰 내장 스피커**로 나가는지.
     *
     * <ul>
     *   <li>폰 스피커 강제(forceSpeaker) → 폰 스피커</li>
     *   <li>통역 상대방 발화(interpreterToCounterpart) → 트랙이 폰 스피커로 고정 → 폰 스피커</li>
     *   <li>안경 라우팅 → 안경 스피커(에코 제거 동작) → 아님</li>
     *   <li>폰 경로 + 블루투스 이어폰 출력 → 귀에 꽂은 이어폰 소리는 폰 마이크로 잘 안 들어감 → 아님</li>
     *   <li>폰 경로 + 이어폰 없음 → 폰 스피커 → 맞음</li>
     * </ul>
     *
     * @param bluetoothEarphonesOutput 폰 경로에서 소리가 연결된 블루투스 이어폰으로 나가는지
     */
    public static boolean isPhoneSpeakerOutput(boolean routedToGlasses, boolean forceSpeaker,
                                               boolean interpreterToCounterpart,
                                               boolean bluetoothEarphonesOutput) {
        if (forceSpeaker || interpreterToCounterpart) {
            return true;
        }
        if (routedToGlasses) {
            return false;
        }
        return !bluetoothEarphonesOutput;
    }

    /**
     * 0.9.4 — 소리가 마이크로 되돌아올 수 있는 "에코 위험 출력"인지.
     *
     * <p>0.7.5 의 폰 스피커에 더해, 0.9.4 부터는 <b>안경의 오픈이어 스피커</b>도 에코 위험 출력으로 본다.
     * W630T 같은 오픈이어 안경은 귀를 막지 않는 다리 스피커가 안경 마이크 바로 옆에 있어, 제니 목소리가
     * 안경 마이크로 그대로 들어가 Gemini 가 자기 말을 다시 듣고 같은 문장을 반복하는 무한 루프
     * ("잘 보살피면서 / 천천히 회복하시길" → "나: 몸과 마음" → 같은 문장)를 만든다.
     *
     * <ul>
     *   <li>폰 스피커 강제(forceSpeaker) · 통역 상대방 발화(interpreterToCounterpart) → 폰 스피커 → 에코 위험</li>
     *   <li>안경 라우팅(routedToGlasses) → 오픈이어 안경 스피커 → 에코 위험 (0.9.4)</li>
     *   <li>폰 경로 + 블루투스 이어폰(bluetoothEarphonesOutput) → 귀에 꽂는 이어폰 → 풀듀플렉스 유지</li>
     *   <li>폰 경로 + 이어폰 없음 → 폰 스피커 → 에코 위험</li>
     * </ul>
     *
     * <p>0.9.11 — 이 함수의 "블루투스 출력=에코 위험 아님"은 이제 풀듀플렉스를 명시적으로 켰을 때만
     * 쓰인다. 기본 업링크 잠금({@link #uplinkMuted(boolean, boolean, boolean, boolean)})은 출력 종류를
     * 묻지 않고 모델 발화 중·재생 꼬리에 무조건 잠근다. W630T·AG66 같은 오픈이어 안경은 SCO 없이
     * A2DP 로만 붙을 때가 있어, routedToGlasses=false 에 bluetoothOutputActive=true 가 되어
     * 이 함수가 에코 위험 출력이 아니라고 잘못 답했다(그 결과 마이크가 열린 채 안경 다리 스피커
     * 소리를 다시 먹어 "나: …" 가 세 번 반복됐다).
     */
    public static boolean isEchoRiskOutput(boolean routedToGlasses, boolean forceSpeaker,
                                           boolean interpreterToCounterpart,
                                           boolean bluetoothEarphonesOutput) {
        if (forceSpeaker || interpreterToCounterpart) {
            return true;
        }
        if (routedToGlasses) {
            // 0.9.4 — 오픈이어 안경 스피커는 마이크 바로 옆이라 모델 목소리가 그대로 되돌아온다.
            return true;
        }
        return !bluetoothEarphonesOutput;
    }

    /**
     * 0.7.5 — 모든 모드에서 모델이 말하는 동안 소리가 마이크로 되돌아가지 않게 업링크를 잠글지 정한다.
     *
     * <p>0.9.11 — 기본은 출력 종류와 무관하게 모델 발화 중(modelSpeaking)과 재생 꼬리(echoTail)에
     * 업링크를 잠근다(풀듀플렉스 선택 설정은 기본 꺼짐, {@link #FULL_DUPLEX_DEFAULT}).
     *
     * @param modelSpeaking  지금 모델 목소리를 재생하고 있는지
     * @param echoTail       말이 끝난 뒤 잔향 꼬리 시간(약 1.1초)이 남았는지
     * @param echoRiskOutput 소리가 마이크로 되돌아올 수 있는 출력으로 나가는지
     *                       ({@link #isEchoRiskOutput} — 풀듀플렉스를 켰을 때만 사용)
     * @param guardBusy      다른 앱 통화/녹음이 마이크를 쓰고 있는지
     */
    public static boolean uplinkMuted(boolean modelSpeaking, boolean echoTail,
                                      boolean echoRiskOutput, boolean guardBusy) {
        return uplinkMuted(modelSpeaking, echoTail, echoRiskOutput, guardBusy,
                FULL_DUPLEX_DEFAULT);
    }

    /**
     * 0.9.11 — 풀듀플렉스 선택 설정을 받는 업링크 잠금 판단.
     *
     * @param fullDuplexOptIn 사용자가 풀듀플렉스(모델 말 중에도 마이크 열기)를 명시적으로 켰는지.
     *                        false(기본)면 출력이 폰 스피커·안경 SCO·A2DP 오픈이어 안경·블루투스
     *                        이어폰 무엇이든 모델 발화 중·재생 꼬리에 업링크를 잠근다.
     */
    public static boolean uplinkMuted(boolean modelSpeaking, boolean echoTail,
                                      boolean echoRiskOutput, boolean guardBusy,
                                      boolean fullDuplexOptIn) {
        return playbackMute(modelSpeaking, echoTail, echoRiskOutput, fullDuplexOptIn)
                || guardBusy;
    }

    /**
     * 0.9.11 — 모델 발화·재생 꼬리 동안의 업링크 잠금만 따로 판단한다(다른 앱 마이크 사용은 제외).
     * <ul>
     *   <li>발화 중도 꼬리도 아니면 → 잠그지 않는다(false)</li>
     *   <li>기본(풀듀플렉스 꺼짐) → 출력 종류와 무관하게 잠근다(true)</li>
     *   <li>풀듀플렉스 켜짐 → 에코 위험 출력(폰 스피커·안경 라우팅)일 때만 잠근다</li>
     * </ul>
     */
    public static boolean playbackMute(boolean modelSpeaking, boolean echoTail,
                                       boolean echoRiskOutput, boolean fullDuplexOptIn) {
        if (!(modelSpeaking || echoTail)) {
            return false;
        }
        return !fullDuplexOptIn || echoRiskOutput;
    }

    /**
     * 0.9.12 — 이름에서 대소문자·공백·기호를 없애 비교하기 좋게 만든다("W630T_A3E2" → "W630TA3E2").
     */
    static String compactLabel(String label) {
        if (label == null) {
            return "";
        }
        String upper = label.trim().toUpperCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder(upper.length());
        for (int i = 0; i < upper.length(); i++) {
            char c = upper.charAt(i);
            if (Character.isLetterOrDigit(c)) {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /**
     * 0.9.12 — 블루투스 이름이 오픈이어 AI 안경(W630T·AG66·HeyCyan·EyeVue·Cyan·SmartGlasses)인지.
     * "W630T_A3E2"·"AG66"·"HeyCyan"·"EyeVue-AG66"·"Smart Glasses" 는 참,
     * "Galaxy Buds3 Pro"·"AirPods" 는 거짓이다.
     */
    public static boolean isOpenEarGlassesName(String label) {
        String compact = compactLabel(label);
        if (compact.isEmpty()) {
            return false;
        }
        for (String prefix : OPEN_EAR_GLASSES_PREFIXES) {
            if (compact.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    /** 지금 연결된 출력 이름이 저장해 둔 안경 이름·주소와 같은 기기인지(짧은 별칭 포함). */
    private static boolean matchesSavedGlasses(String activeLabel, String saved) {
        String active = compactLabel(activeLabel);
        String savedCompact = compactLabel(saved);
        if (active.isEmpty() || savedCompact.isEmpty()) {
            return false;
        }
        if (active.equals(savedCompact)) {
            return true;
        }
        // 저장된 이름이 짧은 별칭(예: "W630T")이고 실제 제품명이 "W630T_A3E2" 인 경우.
        return savedCompact.length() >= 4
                && (active.contains(savedCompact) || savedCompact.contains(active));
    }

    /**
     * 0.9.12 — 지금 소리가 오픈이어 AI 안경으로 나가고 있는지.
     *
     * <ul>
     *   <li>안경 SCO 라우팅(routedToGlasses) → 참</li>
     *   <li>지금 블루투스 출력 이름(activeBtLabel)이 안경 접두사에 맞거나 저장해 둔 안경 이름·주소와
     *       같은 기기 → 참</li>
     *   <li>지금 출력 이름을 아는데 안경이 아닌 다른 기기(갤럭시 버즈·에어팟)면 → 거짓</li>
     *   <li>출력 이름을 알 수 없을 때(일부 기기·시험 환경)는 저장해 둔 안경 이름·주소 접두사로 판단 → 참</li>
     * </ul>
     *
     * <p>안경 SCO 없이 A2DP 로만 붙은 W630T·AG66(routedToGlasses=false)도 여기서 참으로 잡아,
     * 사용자가 풀듀플렉스를 켜 두어도 에코 잠금을 유지할 수 있게 한다.
     */
    public static boolean isOpenEarGlasses(boolean routedToGlasses, String activeBtLabel,
                                           String savedGlassesName, String savedGlassesAddress) {
        if (routedToGlasses) {
            return true;
        }
        if (!compactLabel(activeBtLabel).isEmpty()) {
            if (isOpenEarGlassesName(activeBtLabel)) {
                return true;
            }
            if (matchesSavedGlasses(activeBtLabel, savedGlassesName)
                    || matchesSavedGlasses(activeBtLabel, savedGlassesAddress)) {
                return true;
            }
            // 지금 소리를 내보내는 블루투스 기기는 안경이 아니라 다른 기기(버즈·에어팟 등)다.
            return false;
        }
        return isOpenEarGlassesName(savedGlassesName) || isOpenEarGlassesName(savedGlassesAddress);
    }

    /**
     * 1.1.0 — 이름으로 일반 블루투스 오디오 안경(카메라·전용 BLE 없는 금테 오디오 안경)인지 알아본다.
     * W630T·AG66·HeyCyan·EyeVue 계열에 더해, 금테 F18·GS-01, Ear Dance, 화웨이 아이웨어,
     * 'Glasses'·'Eyewear'·'안경'·'아이웨어' 가 들어간 이름을 오디오 안경으로 본다.
     * Galaxy Buds·AirPods 같은 이어폰 이름은 거짓이다.
     */
    public static boolean isAudioGlassesName(String label) {
        if (label == null) {
            return false;
        }
        if (label.contains("안경") || label.contains("아이웨어")) {
            return true;
        }
        if (isOpenEarGlassesName(label)) {
            return true;
        }
        String compact = compactLabel(label);
        if (compact.isEmpty()) {
            return false;
        }
        if (compact.contains("GLASS") || compact.contains("EYEWEAR") || compact.contains("EARDANCE")) {
            return true;
        }
        // 알리 금테 오디오 안경 단품명(F18, GS-01/GS01)
        return compact.equals("F18") || compact.startsWith("F18")
                || compact.equals("GS01") || compact.startsWith("GS01");
    }

    /**
     * 1.1.0 — 풀듀플렉스(모델이 말하는 중에도 마이크를 열어 두기)를 실제로 허용할지 정한다.
     * <ul>
     *   <li>기본: 사용자가 풀듀플렉스를 켰거나(fullDuplexPref), 일반 오디오 안경의 에코 잠금을 끈 경우에만 연다.</li>
     *   <li>오픈이어 안경(W630T·AG66 등) 또는 에코 잠금을 켜 둔 일반 오디오 안경이면 잠근다.</li>
     * </ul>
     */
    public static boolean effectiveFullDuplex(boolean fullDuplexPref, boolean genericAudioGlasses,
                                              boolean genericEchoLockPref, boolean openEarGlassesActive) {
        boolean optIn = fullDuplexPref || (genericAudioGlasses && !genericEchoLockPref);
        boolean openEarActive = openEarGlassesActive || (genericAudioGlasses && genericEchoLockPref);
        return optIn && !openEarActive;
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
