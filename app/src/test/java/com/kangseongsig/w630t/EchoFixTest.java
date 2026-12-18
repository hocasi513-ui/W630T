package com.kangseongsig.w630t;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/**
 * 0.7.5 — 폰 스피커 에코 자가-끼어듦 방지 검증.
 *
 * <p>폰 스피커로 제니 목소리가 나가는 중에는 마이크 업링크를 잠가, 그 소리가 폰 마이크로
 * 되돌아가 Gemini 가 사용자 말 끊기(interrupted)로 오인하지 않게 한다.
 * 반대로 안경으로 대화할 때는 하드웨어 에코 제거가 동작하므로 풀듀플렉스(말 끊기 가능)를 유지한다.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class EchoFixTest {

    @Test
    public void phoneSpeakerFreeConversationMutesUplinkWhileModelSpeaking() {
        boolean phoneOut = MicDiagnostics.isPhoneSpeakerOutput(
                false, false, false);
        assertTrue("폰 스피커 자유 대화: 소리는 폰 스피커로 나간다", phoneOut);
        assertTrue("제니 목소리가 나오는 동안에는 업링크를 잠근다",
                MicDiagnostics.uplinkMuted(true, false, phoneOut, false));
    }

    @Test
    public void glassesConversationStaysFullDuplexWhileModelSpeaking() {
        boolean phoneOut = MicDiagnostics.isPhoneSpeakerOutput(
                true, false, false);
        assertFalse("안경으로 대화 중: 소리는 안경 스피커로 나간다", phoneOut);
        assertFalse("안경 라우팅에서는 제니 목소리 중에도 업링크를 열어 둔다(말 끊기 가능)",
                MicDiagnostics.uplinkMuted(true, false, phoneOut, false));
    }

    @Test
    public void driveModeOnPhoneSpeakerUsesTheSameEchoLock() {
        // 운전 모드도 자유 대화와 같은 경로 판단을 쓴다(모드와 무관하게 폰 스피커면 잠금).
        boolean phoneOut = MicDiagnostics.isPhoneSpeakerOutput(
                false, false, false);
        assertTrue(MicDiagnostics.uplinkMuted(true, false, phoneOut, false));
    }

    @Test
    public void forceSpeakerLocksUplinkEvenWhenGlassesAreRouted() {
        boolean phoneOut = MicDiagnostics.isPhoneSpeakerOutput(
                true, true, false);
        assertTrue("안경 라우팅이어도 폰 스피커 강제면 폰 스피커로 나간다", phoneOut);
        assertTrue("폰 스피커 강제 중 모델 발화에는 업링크를 잠근다",
                MicDiagnostics.uplinkMuted(true, false, phoneOut, false));
    }

    @Test
    public void interpreterCounterpartOutputOnPhoneSpeakerAlsoLocks() {
        // 대면 통역에서 내 말의 외국어 번역은 안경 연결 중에도 폰 스피커(미디어)로 나간다.
        boolean phoneOut = MicDiagnostics.isPhoneSpeakerOutput(
                true, false, true);
        assertTrue("통역 상대용 출력은 폰 스피커", phoneOut);
        assertTrue(MicDiagnostics.uplinkMuted(true, false, phoneOut, false));

        // 반대로 상대 말의 한국어 번역(내 귀, 안경)은 잠그지 않는다.
        boolean earOut = MicDiagnostics.isPhoneSpeakerOutput(
                true, false, false);
        assertFalse(MicDiagnostics.uplinkMuted(true, false, earOut, false));
    }

    @Test
    public void echoTailKeepsPhoneUplinkMutedAfterModelSpeechEnds() {
        boolean phoneOut = MicDiagnostics.isPhoneSpeakerOutput(
                false, false, false);
        // turnComplete 직후: modelSpeaking=false 이지만 echoTail 이 남아 있다.
        assertTrue("잔향 꼬리 동안에도 업링크를 잠근다",
                MicDiagnostics.uplinkMuted(false, true, phoneOut, false));
        // 꼬리 시간이 지나면 다시 연다.
        assertFalse("잔향까지 끝나면 폰 스피커 대화에서도 업링크를 연다",
                MicDiagnostics.uplinkMuted(false, false, phoneOut, false));
    }

    @Test
    public void echoTailDoesNotBlockGlassesConversation() {
        boolean phoneOut = MicDiagnostics.isPhoneSpeakerOutput(
                true, false, false);
        assertFalse(MicDiagnostics.uplinkMuted(false, true, phoneOut, false));
    }

    @Test
    public void otherAppUsingMicStillLocksOnGlassesRoute() {
        boolean phoneOut = MicDiagnostics.isPhoneSpeakerOutput(
                true, false, false);
        assertTrue("다른 앱 통화/녹음 중에는 경로와 무관하게 잠근다",
                MicDiagnostics.uplinkMuted(false, false, phoneOut, true));
        assertTrue(MicDiagnostics.uplinkMuted(true, true, phoneOut, true));
    }

    @Test
    public void echoTailDelayIsInBriefRange() {
        assertTrue("꼬리 지연은 300ms 이상이어야 한다",
                MicDiagnostics.PHONE_ECHO_TAIL_MS >= 300L);
        assertTrue("꼬리 지연은 350ms 이하여야 한다",
                MicDiagnostics.PHONE_ECHO_TAIL_MS <= 350L);
    }
}
