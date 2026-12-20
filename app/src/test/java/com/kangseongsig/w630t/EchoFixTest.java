package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/**
 * 0.7.5 — 폰 스피커 에코 자가-끼어듦 방지 검증.
 * 0.9.4 — 오픈이어 안경(W630T) 스피커 에코 루프 방지 검증 추가.
 * 0.9.11 — A2DP 로만 연결된 오픈이어 안경(routedToGlasses=false + bluetoothOutputActive=true)도
 *          모델 발화 중·재생 꼬리에는 업링크를 잠그는지 검증(기본 풀듀플렉스 꺼짐).
 * 0.9.12 — 풀듀플렉스를 켜 두어도 오픈이어 AI 안경(W630T·AG66·HeyCyan·EyeVue·저장된 안경)에서는
 *          업링크를 자동으로 잠그고(안경 자동 보호), 갤럭시 버즈·에어팟은 풀듀플렉스를 유지하는지 검증.
 *
 * <p>폰 스피커로 제니 목소리가 나가는 중에는 마이크 업링크를 잠가, 그 소리가 폰 마이크로
 * 되돌아가 Gemini 가 사용자 말 끊기(interrupted)로 오인하지 않게 한다.
 * 0.9.4 부터는 <b>안경의 오픈이어 스피커</b>도 마이크 바로 옆이라 모델 발화 중 업링크를 잠근다
 * (W630T 에서 {@code AI: 잘 보살피면서 / 천천히 회복하시길 → 나: 몸과 마음 → AI: 같은 문장}
 * 처럼 Gemini 가 자기 말을 다시 듣고 같은 문장을 반복하던 에코 루프 수정).
 * 0.9.11 부터는 기본이 "출력 종류와 무관하게 모델 발화 중·재생 꼬리에는 잠금"이다.
 * 귀에 꽂는 블루투스 이어폰(Buds 등)의 풀듀플렉스는 설정에서 명시적으로 켰을 때만 유지된다.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class EchoFixTest {

    @Test
    public void phoneSpeakerFreeConversationMutesUplinkWhileModelSpeaking() {
        boolean echoRisk = MicDiagnostics.isEchoRiskOutput(
                false, false, false, false);
        assertTrue("폰 스피커 자유 대화: 소리는 폰 스피커로 나간다", echoRisk);
        assertTrue("제니 목소리가 나오는 동안에는 업링크를 잠근다",
                MicDiagnostics.uplinkMuted(true, false, echoRisk, false));
    }

    @Test
    public void openEarGlassesMutesUplinkWhileModelSpeaking() {
        // 0.9.4 — 안경 라우팅은 '폰 스피커' 출력은 아니지만, 오픈이어 스피커라 에코 위험 출력이다.
        assertFalse("안경으로 대화 중: 소리는 폰 스피커로 나가지 않는다",
                MicDiagnostics.isPhoneSpeakerOutput(true, false, false));
        boolean echoRisk = MicDiagnostics.isEchoRiskOutput(true, false, false, false);
        assertTrue("오픈이어 안경 스피커는 에코 위험 출력이다(0.9.4)", echoRisk);
        assertTrue("안경 라우팅에서도 제니 목소리 중에는 업링크를 잠근다(같은 말 반복 루프 방지)",
                MicDiagnostics.uplinkMuted(true, false, echoRisk, false));
        assertTrue("말이 끝난 뒤 잔향 꼬리 동안에도 잠근다",
                MicDiagnostics.uplinkMuted(false, true, echoRisk, false));
        assertFalse("발화가 끝나고 잔향까지 지나면 다시 연다",
                MicDiagnostics.uplinkMuted(false, false, echoRisk, false));
    }

    @Test
    public void driveModeOnPhoneSpeakerUsesTheSameEchoLock() {
        // 운전 모드도 자유 대화와 같은 경로 판단을 쓴다(모드와 무관하게 폰 스피커면 잠금).
        boolean echoRisk = MicDiagnostics.isEchoRiskOutput(
                false, false, false, false);
        assertTrue(MicDiagnostics.uplinkMuted(true, false, echoRisk, false));
    }

    @Test
    public void forceSpeakerLocksUplinkEvenWhenGlassesAreRouted() {
        boolean echoRisk = MicDiagnostics.isEchoRiskOutput(
                true, true, false, false);
        assertTrue("안경 라우팅이어도 폰 스피커 강제면 폰 스피커로 나간다", echoRisk);
        assertTrue("폰 스피커 강제 중 모델 발화에는 업링크를 잠근다",
                MicDiagnostics.uplinkMuted(true, false, echoRisk, false));
    }

    @Test
    public void interpreterCounterpartOutputOnPhoneSpeakerAlsoLocks() {
        // 대면 통역에서 내 말의 외국어 번역은 안경 연결 중에도 폰 스피커(미디어)로 나간다.
        boolean echoRisk = MicDiagnostics.isEchoRiskOutput(
                true, false, true, false);
        assertTrue("통역 상대용 출력은 폰 스피커", echoRisk);
        assertTrue(MicDiagnostics.uplinkMuted(true, false, echoRisk, false));

        // 반대로 상대 말의 한국어 번역(내 귀, 안경)도 0.9.4 부터는 오픈이어 안경 스피커 에코 위험이다.
        boolean glassesOut = MicDiagnostics.isEchoRiskOutput(true, false, false, false);
        assertTrue("오픈이어 안경 스피커로 나가는 번역도 에코 위험", glassesOut);
        assertTrue(MicDiagnostics.uplinkMuted(true, false, glassesOut, false));
    }

    @Test
    public void echoTailKeepsPhoneUplinkMutedAfterModelSpeechEnds() {
        boolean echoRisk = MicDiagnostics.isEchoRiskOutput(
                false, false, false, false);
        // turnComplete 직후: modelSpeaking=false 이지만 echoTail 이 남아 있다.
        assertTrue("잔향 꼬리 동안에도 업링크를 잠근다",
                MicDiagnostics.uplinkMuted(false, true, echoRisk, false));
        // 꼬리 시간이 지나면 다시 연다.
        assertFalse("잔향까지 끝나면 폰 스피커 대화에서도 업링크를 연다",
                MicDiagnostics.uplinkMuted(false, false, echoRisk, false));
    }

    @Test
    public void echoTailAlsoKeepsOpenEarGlassesUplinkMuted() {
        boolean echoRisk = MicDiagnostics.isEchoRiskOutput(true, false, false, false);
        assertTrue("안경 대화에서도 잔향 꼬리 동안 업링크를 잠근다",
                MicDiagnostics.uplinkMuted(false, true, echoRisk, false));
    }

    @Test
    public void bluetoothOutputNoLongerDisablesEchoMuteByDefault() {
        // 0.9.11 — W630T 안경이 SCO 없이 A2DP 로만 붙으면 routedToGlasses=false +
        // bluetoothOutputActive=true 가 된다. 0.9.4~0.9.10 은 이걸 "귀에 꽂는 이어폰 풀듀플렉스"로 보고
        // 잠금을 꺼 버려 안경 다리 스피커 소리가 마이크로 그대로 들어갔다("나: 서로의 특별한" 반복).
        boolean echoRisk = MicDiagnostics.isEchoRiskOutput(false, false, false, true);
        assertFalse("이어폰 판정 helper 자체는 유지(풀듀플렉스 선택 시에만 사용)", echoRisk);
        assertFalse("기본값은 풀듀플렉스 꺼짐", MicDiagnostics.FULL_DUPLEX_DEFAULT);
        assertTrue("A2DP 안경으로 나가도 모델 발화 중에는 업링크를 잠근다",
                MicDiagnostics.uplinkMuted(true, false, echoRisk, false));
        assertTrue("재생 꼬리 동안에도 잠근다",
                MicDiagnostics.uplinkMuted(false, true, echoRisk, false));
        assertFalse("발화도 꼬리도 아니면 연다",
                MicDiagnostics.uplinkMuted(false, false, echoRisk, false));
        // 풀듀플렉스를 명시적으로 켰을 때만 예전처럼 이어폰 출력에서 마이크를 연다.
        assertFalse("풀듀플렉스 선택 시 A2DP 이어폰은 발화 중에도 연다",
                MicDiagnostics.uplinkMuted(true, false, echoRisk, false, true));
        assertTrue("풀듀플렉스여도 폰 스피커·안경 라우팅은 잠근다",
                MicDiagnostics.uplinkMuted(true, false,
                        MicDiagnostics.isEchoRiskOutput(true, false, false, false), false, true));
        // 안경 라우팅이 이어폰보다 우선이면 실제로는 안경 스피커로 나가므로 잠근다.
        assertTrue("안경 라우팅 중에는 이어폰이 연결돼 있어도 에코 위험",
                MicDiagnostics.isEchoRiskOutput(true, false, false, true));
    }

    @Test
    public void a2dpGlassesEchoMuteCoversEveryOutputAndTail() {
        // 0.9.11 — routedToGlasses=false(안경 SCO 없음), bluetoothEarphones=true(A2DP 안경),
        // echoTail=true/false 어느 경우에도 modelSpeaking||echoTail 동안에는 잠근다.
        boolean a2dpGlassesOutput = true;
        boolean routed = false;
        boolean forceSpeaker = false;
        boolean interpreter = false;
        boolean echoRisk = MicDiagnostics.isEchoRiskOutput(
                routed, forceSpeaker, interpreter, a2dpGlassesOutput);
        assertTrue("A2DP 안경: 모델 발화 중 잠금",
                MicDiagnostics.uplinkMuted(true, false, echoRisk, false));
        assertTrue("A2DP 안경: 발화+꼬리 잠금",
                MicDiagnostics.uplinkMuted(true, true, echoRisk, false));
        assertTrue("A2DP 안경: 꼬리만 남아도 잠금",
                MicDiagnostics.uplinkMuted(false, true, echoRisk, false));
        assertFalse("A2DP 안경: 발화·꼬리 모두 끝나면 해제",
                MicDiagnostics.uplinkMuted(false, false, echoRisk, false));
        assertTrue("다른 앱 마이크 사용 중에는 발화·꼬리와 무관하게 잠금",
                MicDiagnostics.uplinkMuted(false, false, echoRisk, true));
        // playbackMute 만 따로 봐도 출력 종류(echoRisk)와 무관하게 잠근다.
        assertTrue(MicDiagnostics.playbackMute(true, false, false, false));
        assertTrue(MicDiagnostics.playbackMute(false, true, false, false));
        assertFalse(MicDiagnostics.playbackMute(false, false, false, false));
        assertTrue("풀듀플렉스 켬 + 에코 위험 출력은 잠금",
                MicDiagnostics.playbackMute(true, false, true, true));
        assertFalse("풀듀플렉스 켬 + 비위험 출력은 해제",
                MicDiagnostics.playbackMute(true, false, false, true));
    }

    @Test
    public void fullDuplexPrefDefaultsOff() {
        // 설정 저장소 기본값: 저장된 값이 없으면 꺼짐(에코 차단).
        org.robolectric.RuntimeEnvironment.getApplication()
                .getSharedPreferences("w630t_prefs", android.content.Context.MODE_PRIVATE)
                .edit().remove("full_duplex").apply();
        assertFalse(Prefs.fullDuplex(org.robolectric.RuntimeEnvironment.getApplication()));
        Prefs.setFullDuplex(org.robolectric.RuntimeEnvironment.getApplication(), true);
        assertTrue(Prefs.fullDuplex(org.robolectric.RuntimeEnvironment.getApplication()));
        Prefs.setFullDuplex(org.robolectric.RuntimeEnvironment.getApplication(), false);
        assertFalse(Prefs.fullDuplex(org.robolectric.RuntimeEnvironment.getApplication()));
    }

    @Test
    public void otherAppUsingMicStillLocksOnGlassesRoute() {
        boolean echoRisk = MicDiagnostics.isEchoRiskOutput(true, false, false, false);
        assertTrue("다른 앱 통화/녹음 중에는 경로와 무관하게 잠근다",
                MicDiagnostics.uplinkMuted(false, false, echoRisk, true));
        assertTrue(MicDiagnostics.uplinkMuted(true, true, echoRisk, true));
    }

    @Test
    public void isOpenEarGlassesDetectsGlassesButNotEarbuds() {
        // 0.9.12 — 오픈이어 AI 안경 판별.
        assertTrue("안경 SCO 라우팅이면 안경",
                MicDiagnostics.isOpenEarGlasses(true, "", "", ""));
        assertTrue("W630T_A3E2(A2DP)",
                MicDiagnostics.isOpenEarGlasses(false, "W630T_A3E2", "", ""));
        assertTrue("AG66", MicDiagnostics.isOpenEarGlasses(false, "AG66", "", ""));
        assertTrue("HeyCyan 계열",
                MicDiagnostics.isOpenEarGlasses(false, "HeyCyan_Glasses", "", ""));
        assertTrue("EyeVue 계열",
                MicDiagnostics.isOpenEarGlasses(false, "EyeVue-AG66", "", ""));
        assertTrue("Cyan 계열", MicDiagnostics.isOpenEarGlasses(false, "Cyan", "", ""));
        assertTrue("Smart Glasses",
                MicDiagnostics.isOpenEarGlasses(false, "Smart Glasses", "", ""));
        assertTrue("출력 이름을 모를 때 저장된 안경 이름이 W630T",
                MicDiagnostics.isOpenEarGlasses(false, "", "W630T_A3E2", ""));
        assertTrue("출력 이름을 모를 때 저장된 안경 주소가 안경 접두사",
                MicDiagnostics.isOpenEarGlasses(false, "", "", "AG66"));
        assertTrue("저장된 안경 이름과 지금 출력 이름이 같은 이름",
                MicDiagnostics.isOpenEarGlasses(false, "My Glasses", "My Glasses", ""));
        assertTrue("저장된 짧은 별칭(W630T)과 실제 제품명(W630T_A3E2)",
                MicDiagnostics.isOpenEarGlasses(false, "W630T_A3E2", "W630T", ""));
        assertTrue("저장된 안경 주소와 지금 출력 이름(주소)이 같음",
                MicDiagnostics.isOpenEarGlasses(false, "AA:BB:CC:DD:EE:FF", "",
                        "AA:BB:CC:DD:EE:FF"));
        assertFalse("Galaxy Buds3 Pro 는 안경이 아니다",
                MicDiagnostics.isOpenEarGlasses(false, "Galaxy Buds3 Pro", "", ""));
        assertFalse("AirPods 는 안경이 아니다",
                MicDiagnostics.isOpenEarGlasses(false, "AirPods", "", ""));
        assertFalse("AirPods Pro 2 는 안경이 아니다",
                MicDiagnostics.isOpenEarGlasses(false, "AirPods Pro 2", "", ""));
        assertFalse("안경을 저장해 두어도 지금 나가는 기기가 버즈면 안경이 아니다",
                MicDiagnostics.isOpenEarGlasses(false, "Galaxy Buds3 Pro", "W630T_A3E2",
                        "AA:BB:CC:DD:EE:FF"));
        assertFalse("아무것도 없으면 안경이 아니다",
                MicDiagnostics.isOpenEarGlasses(false, "", "", ""));
        assertFalse("null 도 안전하게 거짓",
                MicDiagnostics.isOpenEarGlasses(false, null, null, null));
    }

    @Test
    public void openEarGlassesStayMutedEvenWhenFullDuplexPrefIsOn() {
        // 0.9.12 — 풀듀플렉스를 켜도(W630T A2DP 흐름을 재현) 오픈이어 안경이면 자동으로 잠근다.
        boolean w630tActive = MicDiagnostics.isOpenEarGlasses(false, "W630T_A3E2", "W630T_A3E2", "");
        boolean budsActive = MicDiagnostics.isOpenEarGlasses(false, "Galaxy Buds3 Pro", "", "");
        assertTrue("W630T A2DP 는 안경으로 판정", w630tActive);
        assertFalse("Galaxy Buds3 Pro 는 안경이 아님", budsActive);

        // A2DP 안경은 isEchoRiskOutput 에서는 '이어폰'으로 보이지만(bluetoothEarphones=true),
        // 안경이므로 effectiveFullDuplex=false 로 넘겨 발화 중·꼬리 중 모두 잠근다.
        boolean a2dpRisk = MicDiagnostics.isEchoRiskOutput(false, false, false, true);
        boolean glassesFullDuplex = true && !w630tActive;
        boolean budsFullDuplex = true && !budsActive;
        assertTrue("풀듀플렉스 켬 + W630T A2DP: 발화 중 잠금",
                MicDiagnostics.uplinkMuted(true, false, a2dpRisk, false, glassesFullDuplex));
        assertTrue("풀듀플렉스 켬 + W630T A2DP: 꼬리 동안 잠금",
                MicDiagnostics.uplinkMuted(false, true, a2dpRisk, false, glassesFullDuplex));
        assertFalse("풀듀플렉스 켬 + W630T A2DP: 발화·꼬리 끝나면 해제",
                MicDiagnostics.uplinkMuted(false, false, a2dpRisk, false, glassesFullDuplex));
        assertFalse("풀듀플렉스 켬 + Galaxy Buds: 발화 중에도 열림",
                MicDiagnostics.uplinkMuted(true, false, a2dpRisk, false, budsFullDuplex));
        assertFalse("풀듀플렉스 켬 + Galaxy Buds: 꼬리에도 열림",
                MicDiagnostics.uplinkMuted(false, true, a2dpRisk, false, budsFullDuplex));
    }

    @Test
    public void echoTailCoversFullAudioTrackBuffer() {
        // 0.9.10 — turnComplete 는 스트리밍이 끝나면(긴 이야기는 소리가 20초 넘게 남은 채) 먼저 올 수 있다.
        // AudioTrack 버퍼(48,000바이트 = 약 1.0초)가 다 빠질 때까지 꼬리 시간이 덮어야 한다.
        assertEquals("꼬리 지연은 1.1초(0.9.10)", 1100L, MicDiagnostics.PHONE_ECHO_TAIL_MS);
        assertTrue("AudioTrack 버퍼(1.0초)보다 길어야 한다",
                MicDiagnostics.PHONE_ECHO_TAIL_MS >= AudioEngine.TRACK_BUFFER_BYTES / 48L);
    }
}
