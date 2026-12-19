package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.net.SocketException;

/**
 * 0.9.5 — RTSP 일시적 끊김 자동 재연결 규칙 시험.
 *
 * <ul>
 *   <li>{@code Software caused connection abort} · {@code Connection reset} · {@code ECONNRESET} ·
 *       {@code 연결이 닫혔습니다} 등 일시적 소켓 오류만 재연결 대상으로 본다</li>
 *   <li>같은 주소로 최대 3회, 500ms 간격으로 재시도한다</li>
 *   <li>안경 데이터 경로(AP 핫스팟·Wi-Fi Direct)가 살아 있을 때만 재시도한다</li>
 *   <li>재연결에 성공하면 다음 끊김을 위해 횟수를 초기화한다</li>
 * </ul>
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class RtspReconnectTest {

    @Test
    public void transientSocketDropsAreRecognized() {
        String[] transientReasons = {
                "RTSP 수신 오류: Software caused connection abort",
                "RTSP 수신 오류: Connection reset",
                "RTSP 수신 오류: Connection reset by peer",
                "RTSP 수신 오류: ECONNRESET (Connection reset by peer)",
                "RTSP 수신 오류: Broken pipe",
                "RTSP keepalive 오류: Software caused connection abort",
                "RTSP keepalive 오류: Broken pipe",
                "RTSP 수신 오류: 연결이 닫혔습니다",
                "안경 RTSP 스트림이 끊어졌습니다",
                "RTSP 수신 오류: " + LivePreviewProtocol.describeError(
                        new SocketException("Software caused connection abort")),
                "RTSP 수신 오류: " + LivePreviewProtocol.describeError(
                        new SocketException("Connection reset by peer")),
        };
        for (String reason : transientReasons) {
            assertTrue("일시적 끊김으로 분류: " + reason,
                    LivePreviewProtocol.isTransientRtspDrop(reason));
        }
    }

    @Test
    public void nonTransientFailuresAreNotRetried() {
        String[] fatalReasons = {
                null,
                "",
                "   ",
                "RTSP DESCRIBE 404 (Not Found)",
                "RTSP SETUP 461 (Unsupported Transport)",
                "첫 영상 패킷이 오지 않았습니다",
                "안경 영상이 12초 넘게 오지 않습니다",
                "디코더 오류: CodecException",
                "SDP 해석 실패: SDP에 video 트랙이 없습니다",
                "RTP 패킷이 너무 큽니다 (999999)",
        };
        for (String reason : fatalReasons) {
            assertFalse("재연결 대상이 아님: " + reason,
                    LivePreviewProtocol.isTransientRtspDrop(reason));
        }
    }

    @Test
    public void hostOfExtractsHostFromRtspUrl() {
        assertEquals("192.168.31.1", LivePreviewProtocol.hostOf("rtsp://192.168.31.1:8554/ch0"));
        assertEquals("192.168.31.1", LivePreviewProtocol.hostOf("rtsp://192.168.31.1:554/testH264VideoStreamer"));
        assertEquals("192.168.49.1", LivePreviewProtocol.hostOf("rtsp://192.168.49.1/ch0"));
        assertNull(LivePreviewProtocol.hostOf(null));
        assertNull(LivePreviewProtocol.hostOf(""));
        assertNull(LivePreviewProtocol.hostOf("rtsp://"));
        assertNull(LivePreviewProtocol.hostOf("rtsp://:8554/ch0"));
    }

    @Test
    public void reconnectPolicyRetriesThreeTimesWith500msBackoff() {
        LivePreviewProtocol.ReconnectPolicy policy = new LivePreviewProtocol.ReconnectPolicy();
        assertEquals("최대 3회", 3, LivePreviewProtocol.ReconnectPolicy.MAX_ATTEMPTS);
        assertEquals("간격 500ms", 500L, LivePreviewProtocol.ReconnectPolicy.BACKOFF_MS);

        assertTrue("일시적 오류 + 데이터 경로 살아 있음 → 재연결 시작",
                policy.onDrop("RTSP 수신 오류: Software caused connection abort", true));

        int attempts = 0;
        while (policy.shouldRetry(true)) {
            assertTrue(policy.beginAttempt());
            attempts++;
            assertEquals("시도 횟수가 1씩 늘어난다", attempts, policy.attempts());
        }
        assertEquals("3회까지만 재시도한다", 3, attempts);
        assertFalse("한도를 넘으면 더 시도하지 않는다", policy.beginAttempt());
        assertFalse(policy.shouldRetry(true));
    }

    @Test
    public void reconnectPolicyStopsWhenNetworkGoesDown() {
        LivePreviewProtocol.ReconnectPolicy policy = new LivePreviewProtocol.ReconnectPolicy();
        assertTrue(policy.onDrop("RTSP 수신 오류: Connection reset", true));
        assertTrue(policy.beginAttempt());
        assertFalse("안경 데이터 경로가 끊기면 재시도하지 않는다", policy.shouldRetry(false));
    }

    @Test
    public void reconnectPolicyDoesNotRetryWhenNetworkAlreadyDownOrReasonFatal() {
        LivePreviewProtocol.ReconnectPolicy policy = new LivePreviewProtocol.ReconnectPolicy();
        assertFalse("처음부터 네트워크가 없으면 재연결하지 않는다",
                policy.onDrop("RTSP 수신 오류: Software caused connection abort", false));
        assertFalse(policy.shouldRetry(true));

        assertFalse("일시적이지 않은 이유(404 등)는 재연결하지 않는다",
                policy.onDrop("RTSP DESCRIBE 404 (Not Found)", true));
        assertFalse(policy.shouldRetry(true));
    }

    @Test
    public void reconnectPolicyResetsAfterSuccessfulReconnect() {
        LivePreviewProtocol.ReconnectPolicy policy = new LivePreviewProtocol.ReconnectPolicy();
        assertTrue(policy.onDrop("RTSP 수신 오류: Software caused connection abort", true));
        assertTrue(policy.beginAttempt());
        assertTrue(policy.beginAttempt());
        assertEquals(2, policy.attempts());

        policy.onConnected();
        assertEquals("재연결 성공 뒤 횟수 초기화", 0, policy.attempts());
        assertFalse("성공 직후에는 재시도 상태가 아니다", policy.shouldRetry(true));

        assertTrue("다음 끊김에 다시 3회를 쓸 수 있다",
                policy.onDrop("RTSP 수신 오류: Broken pipe", true));
        int attempts = 0;
        while (policy.shouldRetry(true)) {
            assertTrue(policy.beginAttempt());
            attempts++;
        }
        assertEquals(3, attempts);
    }
}
