package com.kangseongsig.w630t;

/**
 * 1.0.6 — 🎧 이어폰 동시통역(듣기 전용)의 순수 판단 규칙.
 *
 * <p>상대가 말하는 동안에도 마이크를 계속 열어 두는(풀듀플렉스 상시 수신) 조건을 기기 없이
 * 시험할 수 있게 따로 모았다. 핵심은 "지금 번역이 정말 내 귀(귀를 막는 블루투스 이어폰이나
 * 유선 이어폰)로 나가는가"이다.
 * <ul>
 *   <li>블루투스 이어폰(갤럭시 버즈·에어팟 등) · 유선 이어폰 → 내 귀 → 에코 없음 → 상시 수신</li>
 *   <li>폰 스피커(이어폰 없음) → 소리가 폰 마이크로 되돌아옴 → 기존 에코 방지 잠금 유지</li>
 *   <li>W630T·AG66 같은 오픈이어 AI 안경(통화 라우팅이든 A2DP 이름이든) → 다리 스피커가
 *       안경 마이크 바로 옆 → 기존 에코 방지 잠금 유지</li>
 * </ul>
 */
public final class SimulInterp {

    /** 이어폰 없음(폰 스피커) — 에코 방지 잠금 유지. */
    public static final int OUT_SPEAKER = 0;
    /** 귀를 막는 이어폰(블루투스 이어폰·유선 이어폰) — 완전 동시수신. */
    public static final int OUT_EARPHONES = 1;
    /** 오픈이어 AI 안경 — 에코 방지 잠금 유지. */
    public static final int OUT_GLASSES = 2;

    private SimulInterp() {
    }

    /**
     * 지금 이어폰(내 귀)으로 소리가 나가는지, 폰 스피커인지, 오픈이어 안경인지 고른다.
     *
     * @param routedToGlasses       안경 블루투스 통화(SCO) 경로인지
     * @param bluetoothOutputActive 폰 경로에서 블루투스 오디오 출력으로 나가는지
     * @param activeBtLabel         그 블루투스 출력 기기의 이름(모르면 빈 문자열)
     * @param savedGlassesName      설정에 저장된 안경 이름
     * @param savedGlassesAddress   설정에 저장된 안경 주소
     * @param wiredHeadset          유선 이어폰·헤드셋(USB-C 포함)이 연결돼 있는지
     */
    public static int outputState(boolean routedToGlasses, boolean bluetoothOutputActive,
                                  String activeBtLabel, String savedGlassesName,
                                  String savedGlassesAddress, boolean wiredHeadset) {
        if (routedToGlasses) {
            return OUT_GLASSES;
        }
        if (bluetoothOutputActive) {
            // 0.9.12 과 같은 판별: 블루투스 이름이 오픈이어 안경이면 이어폰이 아니다.
            return MicDiagnostics.isOpenEarGlasses(false, activeBtLabel,
                    savedGlassesName, savedGlassesAddress) ? OUT_GLASSES : OUT_EARPHONES;
        }
        if (wiredHeadset) {
            return OUT_EARPHONES;
        }
        return OUT_SPEAKER;
    }

    /** 동시통역에서 지금 완전 동시수신(에코 잠금 없이 계속 수신)이 가능한 상태인지. */
    public static boolean canAlwaysListen(int outputState) {
        return outputState == OUT_EARPHONES;
    }

    /**
     * 이번에 업링크(마이크 → Gemini) 잠금을 풀 풀듀플렉스로 둘지.
     * 사용자가 설정에서 풀듀플렉스를 켰거나(기존 동작), 동시통역 중이며 귀를 막는 이어폰으로
     * 듣고 있을 때만 참이다. 오픈이어 안경이면 언제나 잠근다(0.9.12 안경 자동 보호 유지).
     */
    public static boolean fullDuplexOptIn(boolean prefFullDuplex, boolean simultaneousMode,
                                          int outputState, boolean openEarGlassesActive) {
        if (openEarGlassesActive || outputState == OUT_GLASSES) {
            return false;
        }
        return prefFullDuplex || (simultaneousMode && outputState == OUT_EARPHONES);
    }
}
