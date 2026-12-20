package com.kangseongsig.w630t;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.Manifest;
import android.app.Application;
import android.content.Intent;
import android.os.Looper;
import android.view.View;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowApplication;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 0.9.0~0.9.1 — 📡 안경 실시간 화면(베타) 규약 시험.
 *
 * <ul>
 *   <li>BLE 명령 프레임: {@code 02 01 14 01} · {@code 02 01 15 01} · 0.9.1 AP 모드
 *       {@code 02 01 14 02} · {@code 02 01 15 02} · {@code 02 03} · 하트비트 {@code 04 01}</li>
 *   <li>0.9.1 0x41 실시간 AP 핫스팟 안내({@code 02 01 14 <state> <ssidLen> <pskLen> <ssid> <psk>} /
 *       {@code 02 01 04 …}) 해석 · 원문 hex 진단 형식</li>
 *   <li>기기 알림 0x73 type 0x08 의 안경 IP(부호 없는 바이트)·0x09 Wi-Fi 오류 해석</li>
 *   <li>Wi-Fi Direct 피어 이름 맞추기(전체 MAC 포함 이름 · 끝 4자리) · 연결 상태 기계 · 정리 계획</li>
 *   <li>SDP(영상 트랙·SPS/PPS) · RTSP 후보 주소 · H.264 RTP depacketizer(단일 NAL · STAP-A · FU-A)</li>
 *   <li>화면 문구 1/4~4/4 · 메인 화면 버튼 → 실시간 화면 열기 · 안경 미등록 시 오류</li>
 * </ul>
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class GlassesLivePreviewTest {

    private Application app;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        Prefs.setApiKey(app, "");
        Prefs.setWakeWord(app, false);
        Prefs.setPhoneCamera(app, false);
        Prefs.setPreset(app, 0);
        Prefs.setSeenGuide(app, true);
        Prefs.setGlasses(app, "W630T", "AA:BB:CC:DD:EE:FF");
        Prefs.setSaveGallery(app, false);
        AppState.setVisible(false);
        LiveSessionService.exitKillsProcess = false;
        AppExit.finishAll();
        ShadowApplication shadowApp = Shadows.shadowOf(app);
        shadowApp.grantPermissions(
                Manifest.permission.RECORD_AUDIO,
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.POST_NOTIFICATIONS,
                Manifest.permission.NEARBY_WIFI_DEVICES,
                Manifest.permission.CAMERA);
        GlassesLivePreview.stop();
    }

    @After
    public void tearDown() {
        GlassesLivePreview.stop();
        LiveSessionService.exitKillsProcess = true;
        AppExit.finishAll();
    }

    private static String hex(byte[] data) {
        StringBuilder sb = new StringBuilder();
        for (byte b : data) {
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(String.format("%02X", b & 0xFF));
        }
        return sb.toString();
    }

    // ---- 1. BLE 명령 프레임 ----

    @Test
    public void startLiveFrameIsBc41With02011401() {
        byte[] frame = LivePreviewProtocol.startLiveFrame();
        assertArrayEquals("실시간 모드 시작 = 0x41 + 02 01 14 01",
                HeyCyanProtocol.frame(0x41, new byte[] {0x02, 0x01, 0x14, 0x01}), frame);
        assertTrue("헤더 BC 41 04 00", hex(frame).startsWith("BC 41 04 00"));
        assertTrue("payload 02 01 14 01", hex(frame).endsWith("02 01 14 01"));
    }

    @Test
    public void stopLiveFrameIsBc41With02011501() {
        byte[] frame = LivePreviewProtocol.stopLiveFrame();
        assertArrayEquals("실시간 모드 종료 = 0x41 + 02 01 15 01",
                HeyCyanProtocol.frame(0x41, new byte[] {0x02, 0x01, 0x15, 0x01}), frame);
        assertTrue(hex(frame).endsWith("02 01 15 01"));
    }

    @Test
    public void startLiveApFrameIsBc41With02011402() {
        byte[] frame = LivePreviewProtocol.startLiveApFrame();
        assertArrayEquals("AP 모드 실시간 시작 = 0x41 + 02 01 14 02",
                HeyCyanProtocol.frame(0x41, new byte[] {0x02, 0x01, 0x14, 0x02}), frame);
        assertTrue("헤더 BC 41 04 00", hex(frame).startsWith("BC 41 04 00"));
        assertTrue("payload 02 01 14 02", hex(frame).endsWith("02 01 14 02"));
    }

    @Test
    public void stopLiveApFrameIsBc41With02011502() {
        byte[] frame = LivePreviewProtocol.stopLiveApFrame();
        assertArrayEquals("AP 모드 실시간 종료 = 0x41 + 02 01 15 02",
                HeyCyanProtocol.frame(0x41, new byte[] {0x02, 0x01, 0x15, 0x02}), frame);
        assertTrue(hex(frame).endsWith("02 01 15 02"));
    }

    // ---- 0.9.1: 0x41 실시간 AP 핫스팟 안내 ----

    private static byte[] liveHotspotPayload(int command, String ssid, String psk) {
        byte[] ssidBytes = ssid.getBytes(StandardCharsets.UTF_8);
        byte[] pskBytes = psk.getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(0x02);
        out.write(0x01);
        out.write(command);
        out.write(0x01); // state
        out.write(ssidBytes.length & 0xFF);
        out.write((ssidBytes.length >> 8) & 0xFF);
        out.write(pskBytes.length & 0xFF);
        out.write((pskBytes.length >> 8) & 0xFF);
        out.write(ssidBytes, 0, ssidBytes.length);
        out.write(pskBytes, 0, pskBytes.length);
        return out.toByteArray();
    }

    @Test
    public void parsesLiveApHotspotAnnouncement0214() {
        byte[] payload = liveHotspotPayload(0x14, "W630T_AABBCCDDA3E2", "123456789");
        WifiTransferProtocol.Hotspot hotspot = LivePreviewProtocol.parseLiveHotspot(payload);
        assertNotNull("02 01 14 <state> … 핫스팟 안내를 해석한다", hotspot);
        assertEquals("W630T_AABBCCDDA3E2", hotspot.ssid);
        assertEquals("123456789", hotspot.password);
        // 0x41 프레임으로 감싸서도 같은 결과
        HeyCyanProtocol.Frame frame = new HeyCyanProtocol.Frame(0x41, payload);
        assertEquals(hotspot, LivePreviewProtocol.parseLiveHotspot(frame));
    }

    @Test
    public void parsesTransferStyleHotspotAnnouncement0204() {
        byte[] payload = liveHotspotPayload(0x04, "M08T_AABBCCDDA95F", "876543210");
        WifiTransferProtocol.Hotspot hotspot = LivePreviewProtocol.parseLiveHotspot(payload);
        assertNotNull("전송 모드 형식(02 01 04 …)도 받는다", hotspot);
        assertEquals("M08T_AABBCCDDA95F", hotspot.ssid);
        assertEquals("876543210", hotspot.password);
        assertEquals(hotspot, WifiTransferProtocol.parseHotspotAnnouncement(payload, 0x04));
        assertEquals(hotspot, WifiTransferProtocol.parseHotspotAnnouncement(payload));
        assertNull("명령 바이트가 다르면 받지 않는다",
                WifiTransferProtocol.parseHotspotAnnouncement(payload, 0x14));
    }

    @Test
    public void liveApHotspotAnnouncementArrivesThroughFrameReader() {
        byte[] wire = HeyCyanProtocol.frame(0x41, liveHotspotPayload(0x14, "W630T_A3E2", "123456789"));
        HeyCyanProtocol.FrameReader reader = new HeyCyanProtocol.FrameReader();
        List<HeyCyanProtocol.Frame> frames = reader.feed(wire);
        assertEquals(1, frames.size());
        WifiTransferProtocol.Hotspot hotspot = LivePreviewProtocol.parseLiveHotspot(frames.get(0));
        assertNotNull(hotspot);
        assertEquals("W630T_A3E2", hotspot.ssid);
    }

    @Test
    public void liveHotspotParserRejectsAcksStopRepliesAndTruncated() {
        assertNull("02 01 14 01 확인 응답은 핫스팟 안내가 아니다",
                LivePreviewProtocol.parseLiveHotspot(new byte[] {0x02, 0x01, 0x14, 0x01}));
        assertNull("02 01 15 02 종료 응답",
                LivePreviewProtocol.parseLiveHotspot(new byte[] {0x02, 0x01, 0x15, 0x02}));
        assertNull("0x73 알림은 0x41 핫스팟 안내가 아니다",
                LivePreviewProtocol.parseLiveHotspot(new HeyCyanProtocol.Frame(0x73,
                        liveHotspotPayload(0x14, "W630T_A3E2", "123456789"))));
        byte[] full = liveHotspotPayload(0x14, "W630T_A3E2", "123456789");
        assertNull("잘린 payload",
                LivePreviewProtocol.parseLiveHotspot(Arrays.copyOf(full, full.length - 3)));
        byte[] tooShortPsk = liveHotspotPayload(0x14, "W630T_A3E2", "1234567");
        assertNull("PSK 가 8자 미만이면 받지 않는다", LivePreviewProtocol.parseLiveHotspot(tooShortPsk));
        assertNull(LivePreviewProtocol.parseLiveHotspot((byte[]) null));
        assertNull(LivePreviewProtocol.parseLiveHotspot((HeyCyanProtocol.Frame) null));
    }

    @Test
    public void hexFormatterShowsRawFramesForDiagnostics() {
        assertEquals("02 01 14 02", LivePreviewProtocol.hex(new byte[] {0x02, 0x01, 0x14, 0x02}));
        assertEquals("02 01 …(4바이트)",
                LivePreviewProtocol.hex(new byte[] {0x02, 0x01, 0x14, 0x02}, 2));
        assertEquals("", LivePreviewProtocol.hex(null));
        assertEquals("", LivePreviewProtocol.hex(new byte[0]));
        assertEquals("FF 80", LivePreviewProtocol.hex(new byte[] {(byte) 0xFF, (byte) 0x80}));
    }

    @Test
    public void wifiIpRequestFrameIsBc41With0203() {
        byte[] frame = LivePreviewProtocol.wifiIpRequestFrame();
        assertArrayEquals(HeyCyanProtocol.frame(0x41, new byte[] {0x02, 0x03}), frame);
        assertTrue(hex(frame).endsWith("02 03"));
    }

    @Test
    public void heartbeatFrameIsMode4EveryFiveSeconds() {
        assertEquals("실시간 화면 하트비트는 syncHeartBeat(4)", 4, LivePreviewProtocol.HEARTBEAT_MODE_LIVE);
        assertEquals(5_000L, LivePreviewProtocol.HEARTBEAT_INTERVAL_MS);
        byte[] frame = LivePreviewProtocol.heartbeatFrame();
        assertEquals("0x45 하트비트 = BC 45 02 00 <crc> 04 01",
                "BC 45 02 00 C2 B0 04 01", hex(frame));
    }

    @Test
    public void heartbeatFrameMatchesVendorSevenModeBytes() {
        // CyanBridge 문서의 syncHeartBeat(7) 실제 바이트: BC 45 02 00 C2 40 07 01
        assertEquals("BC 45 02 00 C2 40 07 01", hex(LivePreviewProtocol.heartbeatFrame(7)));
    }

    // ---- 2. 기기 알림 0x73 ----

    @Test
    public void parsesGlassesIpFromNotify08() {
        HeyCyanProtocol.Frame frame = new HeyCyanProtocol.Frame(0x73,
                new byte[] {0x08, (byte) 192, (byte) 168, 49, (byte) 226});
        LivePreviewProtocol.Notify notify = LivePreviewProtocol.parseNotify(frame);
        assertNotNull(notify);
        assertTrue(notify.isGlassesIp());
        assertEquals("192.168.49.226", notify.ip);
        assertFalse(notify.ipTooShort);
        assertFalse(notify.isWifiError());
    }

    @Test
    public void glassesIpOctetsAreUnsigned() {
        HeyCyanProtocol.Frame frame = new HeyCyanProtocol.Frame(0x73,
                new byte[] {0x08, (byte) 255, 0, (byte) 200, (byte) 130});
        assertEquals("255.0.200.130", LivePreviewProtocol.parseNotify(frame).ip);
    }

    @Test
    public void shortIpNotifyIsReportedAsTooShort() {
        HeyCyanProtocol.Frame frame = new HeyCyanProtocol.Frame(0x73,
                new byte[] {0x08, (byte) 192, (byte) 168, 49});
        LivePreviewProtocol.Notify notify = LivePreviewProtocol.parseNotify(frame);
        assertTrue(notify.isGlassesIp());
        assertNull("4바이트가 모자라면 IP 로 쓰지 않는다", notify.ip);
        assertTrue(notify.ipTooShort);
        assertEquals(4, notify.payloadLength);
    }

    @Test
    public void wifiErrorNotifyDecodesCodeAndReason() {
        HeyCyanProtocol.Frame frame = new HeyCyanProtocol.Frame(0x73,
                new byte[] {0x09, (byte) 0xFF, 0x02});
        LivePreviewProtocol.Notify notify = LivePreviewProtocol.parseNotify(frame);
        assertTrue(notify.isWifiError());
        assertFalse(notify.isGlassesIp());
        assertEquals(255, notify.errorCode);
        assertEquals(2, notify.errorReason);
        assertTrue(LivePreviewProtocol.wifiErrorReasonText(2).contains("32초"));
        assertTrue(LivePreviewProtocol.wifiErrorReasonText(1).contains("세션"));
        assertTrue(LivePreviewProtocol.wifiErrorReasonText(3).contains("끊김"));
        assertNull(LivePreviewProtocol.wifiErrorReasonText(9));
    }

    @Test
    public void nonNotifyFramesAreIgnored() {
        // 0x41 카메라 응답은 Wi-Fi 알림으로 보지 않는다
        assertNull(LivePreviewProtocol.parseNotify(new HeyCyanProtocol.Frame(0x41,
                new byte[] {0x08, (byte) 192, (byte) 168, 49, 2})));
        assertNull(LivePreviewProtocol.parseNotify(new HeyCyanProtocol.Frame(0x73, new byte[0])));
        assertNull(LivePreviewProtocol.parseNotify(null));
        // 모르는 알림 종류는 종류만 남는다
        LivePreviewProtocol.Notify other = LivePreviewProtocol.parseNotify(
                new HeyCyanProtocol.Frame(0x73, new byte[] {0x03, 0x01}));
        assertEquals(0x03, other.type);
        assertFalse(other.isGlassesIp());
        assertFalse(other.isWifiError());
    }

    @Test
    public void wifiIpNotifyArrivesThroughFrameReader() {
        // 실제 BLE 알림 프레임(BC 73 05 00 crc 08 C0 A8 31 E2)을 조각내어 넣어도 IP 가 나온다
        byte[] wire = HeyCyanProtocol.frame(0x73,
                new byte[] {0x08, (byte) 192, (byte) 168, 49, (byte) 226});
        HeyCyanProtocol.FrameReader reader = new HeyCyanProtocol.FrameReader();
        List<HeyCyanProtocol.Frame> frames = reader.feed(Arrays.copyOfRange(wire, 0, 4));
        assertTrue(frames.isEmpty());
        frames = reader.feed(Arrays.copyOfRange(wire, 4, wire.length));
        assertEquals(1, frames.size());
        assertEquals("192.168.49.226", LivePreviewProtocol.parseNotify(frames.get(0)).ip);
    }

    // ---- 3. Wi-Fi Direct 피어·주소·상태 ----

    @Test
    public void peerMatchingAcceptsOfficialNameWithFullBleMac() {
        String official = LivePreviewProtocol.officialWifiDirectName("AIMB-G3_A402", "C4:E3:BF:C3:A4:02");
        assertEquals("AIMB-G3_C4E3BFC3A402", official);
        assertTrue("이름 끝에 전체 BLE MAC(콜론 없음)",
                LivePreviewProtocol.matchesPairedPeer("AIMB-G3_C4E3BFC3A402", "02:11:22:33:44:55",
                        "AIMB-G3_A402", "C4:E3:BF:C3:A4:02"));
        assertTrue("등록한 BLE 이름 그대로",
                LivePreviewProtocol.matchesPairedPeer("AIMB-G3_A402", "02:11:22:33:44:55",
                        "AIMB-G3_A402", "C4:E3:BF:C3:A4:02"));
        assertTrue("PIER 이름 끝 _MAC 4자리",
                LivePreviewProtocol.matchesPairedPeer("W630T_A402", "02:11:22:33:44:55",
                        "W630T", "C4:E3:BF:C3:A4:02"));
        assertTrue("피어 주소가 BLE 주소와 같음",
                LivePreviewProtocol.matchesPairedPeer("ANY", "C4:E3:BF:C3:A4:02",
                        "W630T", "C4:E3:BF:C3:A4:02"));
        assertFalse("관계없는 피어",
                LivePreviewProtocol.matchesPairedPeer("Galaxy-Fold_1234", "02:11:22:33:44:55",
                        "AIMB-G3_A402", "C4:E3:BF:C3:A4:02"));
        assertFalse(LivePreviewProtocol.matchesPairedPeer(null, null, "W630T", "C4:E3:BF:C3:A4:02"));
    }

    @Test
    public void connectionStateAllowsOnlyOneConnectRequest() {
        LivePreviewProtocol.ConnectionState state = new LivePreviewProtocol.ConnectionState();
        assertTrue("첫 연결 요청", state.beginConnect());
        assertFalse("같은 연결 요청을 두 번 보내지 않는다", state.beginConnect());
        // 시작 직후의 '끊김' 브로드캐스트는 접수한 연결 요청을 지우지 않는다
        assertFalse("그룹이 생기기 전 끊김은 lost=false", state.onDisconnected());
        assertFalse("여전히 연결 요청 중", state.beginConnect());
        state.onGroupFormed(true);
        assertFalse("그룹이 생기면 새 연결 요청 없음", state.beginConnect());
        assertTrue("그룹이 끊기면 lost=true", state.onDisconnected());
        assertFalse("이미 끊김 처리됨", state.onDisconnected());
        assertTrue("끊긴 뒤 다시 연결 요청 가능", state.beginConnect());
    }

    @Test
    public void subnetHintsAndP2pNetworkVerification() {
        assertEquals("192.168.49.", LivePreviewProtocol.prefix24("192.168.49.226"));
        assertNull(LivePreviewProtocol.prefix24("192.168.49"));
        assertNull(LivePreviewProtocol.prefix24("192.168.49.300"));
        assertEquals(Arrays.asList("192.168.49."), LivePreviewProtocol.subnetHints("192.168.49.226", "192.168.49.1"));
        assertTrue(LivePreviewProtocol.isP2pInterfaceName("p2p-wlan0-0"));
        assertTrue(LivePreviewProtocol.isP2pInterfaceName("wfd0"));
        assertFalse(LivePreviewProtocol.isP2pInterfaceName("wlan0"));
        List<String> hints = LivePreviewProtocol.subnetHints("192.168.49.226");
        assertTrue("p2p 인터페이스",
                LivePreviewProtocol.isVerifiedP2pNetwork("p2p-wlan0-0", Arrays.asList("192.168.0.5"), hints));
        assertTrue("192.168.49.x 주소",
                LivePreviewProtocol.isVerifiedP2pNetwork("wlan0", Arrays.asList("192.168.49.1"), hints));
        assertTrue("안경과 같은 /24 대역",
                LivePreviewProtocol.isVerifiedP2pNetwork("wlan1", Arrays.asList("192.168.49.9"), hints));
        assertFalse("평범한 Wi-Fi 는 P2P 로 보지 않는다",
                LivePreviewProtocol.isVerifiedP2pNetwork("wlan0", Arrays.asList("192.168.0.10"), hints));
        assertTrue("폰 그룹주인 192.168.49.1 은 안경 IP 로 쓰지 않는다",
                LivePreviewProtocol.isPhoneGroupOwnerAddress("192.168.49.1", true));
        assertFalse(LivePreviewProtocol.isPhoneGroupOwnerAddress("192.168.49.226", true));
        assertFalse(LivePreviewProtocol.isPhoneGroupOwnerAddress("192.168.49.1", false));
    }

    @Test
    public void sessionCleanupPlanListsEverythingOnce() {
        LivePreviewProtocol.SessionState session = new LivePreviewProtocol.SessionState();
        assertFalse(session.beginCleanup().any());
        assertTrue("정리 시작 뒤에는 다시 시작할 수 없다", session.isCleaned());

        LivePreviewProtocol.SessionState active = new LivePreviewProtocol.SessionState();
        active.onNotifyListenerRegistered();
        active.onStartCommandSent();
        active.onP2pStarted();
        active.onP2pGroupFormed();
        active.onProcessBound();
        LivePreviewProtocol.SessionState.CleanupPlan plan = active.beginCleanup();
        assertTrue("프로세스 바인딩 원복", plan.restoreNetworkBinding);
        assertTrue("02 01 15 01 전송", plan.sendStopCommand);
        assertTrue("P2P 그룹 제거", plan.removeP2pGroup);
        assertTrue("BLE 알림 해제", plan.clearNotifyListener);
        LivePreviewProtocol.SessionState.CleanupPlan again = active.beginCleanup();
        assertFalse("두 번째 정리는 아무것도 하지 않는다", again.any());
    }

    @Test
    public void sessionCleanupPlanOnlyCoversWhatWasStarted() {
        LivePreviewProtocol.SessionState early = new LivePreviewProtocol.SessionState();
        early.onNotifyListenerRegistered();
        early.onStartCommandSent();
        LivePreviewProtocol.SessionState.CleanupPlan plan = early.beginCleanup();
        assertTrue("명령을 보냈으면 종료 명령을 보낸다", plan.sendStopCommand);
        assertTrue(plan.clearNotifyListener);
        assertFalse("P2P 를 시작하지 않았으면 그룹 제거 없음", plan.removeP2pGroup);
        assertFalse("프로세스 바인딩을 하지 않았으면 원복 없음", plan.restoreNetworkBinding);
        assertFalse(early.isProcessBound());
        assertTrue(early.isCleaned());
    }

    // ---- 4. SDP · RTSP 후보 ----

    private static final String SDP =
            "v=0\r\n"
                    + "o=- 0 0 IN IP4 0.0.0.0\r\n"
                    + "s=HeyCyan Live\r\n"
                    + "c=IN IP4 0.0.0.0\r\n"
                    + "t=0 0\r\n"
                    + "a=control:*\r\n"
                    + "m=video 0 RTP/AVP 96\r\n"
                    + "a=rtpmap:96 H264/90000\r\n"
                    + "a=fmtp:96 packetization-mode=1; sprop-parameter-sets=Z0LAH9oBQBboQAAAAwBAAAAPI8YMqA==,aM48gA==\r\n"
                    + "a=control:trackID=1\r\n"
                    + "m=audio 0 RTP/AVP 97\r\n"
                    + "a=rtpmap:97 MPEG4-GENERIC/16000/1\r\n"
                    + "a=control:trackID=2\r\n";

    @Test
    public void sdpParsesVideoTrackAndParameterSets() {
        String base = "rtsp://192.168.49.226:8554/ch0/";
        LivePreviewProtocol.Sdp sdp = LivePreviewProtocol.parseSdp(
                SDP.getBytes(StandardCharsets.US_ASCII), base, base);
        assertEquals("rtsp://192.168.49.226:8554/ch0/", sdp.aggregateUrl);
        assertEquals("rtsp://192.168.49.226:8554/ch0/trackID=1", sdp.videoControlUrl);
        assertEquals(2, sdp.trackCount);
        assertArrayEquals(Base64.getDecoder().decode("Z0LAH9oBQBboQAAAAwBAAAAPI8YMqA=="), sdp.sps);
        assertArrayEquals(Base64.getDecoder().decode("aM48gA=="), sdp.pps);
    }

    @Test
    public void sdpAcceptsAbsoluteControlAndSessionControl() {
        String body = "v=0\r\n"
                + "a=control:rtsp://192.168.49.226:8554/ch0\r\n"
                + "m=video 0 RTP/AVP 96\r\n"
                + "a=control:rtsp://192.168.49.226:8554/ch0/track1\r\n";
        LivePreviewProtocol.Sdp sdp = LivePreviewProtocol.parseSdp(
                body.getBytes(StandardCharsets.US_ASCII), "rtsp://192.168.49.226:8554/ch0", null);
        assertEquals("rtsp://192.168.49.226:8554/ch0", sdp.aggregateUrl);
        assertEquals("rtsp://192.168.49.226:8554/ch0/track1", sdp.videoControlUrl);
        assertNull("fmtp 가 없으면 SPS 도 없다", sdp.sps);
        assertNull(sdp.pps);
    }

    @Test
    public void sdpWithoutVideoTrackFails() {
        byte[] audioOnly = "v=0\r\nm=audio 0 RTP/AVP 97\r\na=control:trackID=1\r\n"
                .getBytes(StandardCharsets.US_ASCII);
        try {
            LivePreviewProtocol.parseSdp(audioOnly, "rtsp://192.168.49.226:8554/ch0", null);
            fail("영상 트랙이 없으면 실패해야 한다");
        } catch (IllegalArgumentException expected) {
            // ok
        }
        try {
            LivePreviewProtocol.parseSdp(new byte[0], "rtsp://x", null);
            fail("빈 SDP 는 실패해야 한다");
        } catch (IllegalArgumentException expected) {
            // ok
        }
    }

    @Test
    public void candidateUrlsTry8554Ch0FirstAnd554Fallback() {
        List<String> urls = LivePreviewProtocol.candidateUrls("192.168.49.226");
        assertEquals("첫 주소는 공식 앱의 8554/ch0", "rtsp://192.168.49.226:8554/ch0", urls.get(0));
        assertTrue("V821/live555 폴백 포함", urls.contains("rtsp://192.168.49.226:554/testH264VideoStreamer"));
        int first554 = -1;
        int last8554 = -1;
        for (int i = 0; i < urls.size(); i++) {
            int port = LivePreviewProtocol.portOf(urls.get(i));
            if (port == 554 && first554 < 0) {
                first554 = i;
            }
            if (port == 8554) {
                last8554 = i;
            }
        }
        assertTrue("8554 를 모두 시도한 뒤 554 로 넘어간다", first554 > last8554 && last554(urls) >= first554);
        assertEquals(554, LivePreviewProtocol.portOf("rtsp://192.168.49.226:554/testH264VideoStreamer"));
        assertEquals(-1, LivePreviewProtocol.portOf("rtsp://192.168.49.226/ch0"));
    }

    private static int last554(List<String> urls) {
        int last = -1;
        for (int i = 0; i < urls.size(); i++) {
            if (LivePreviewProtocol.portOf(urls.get(i)) == 554) {
                last = i;
            }
        }
        return last;
    }

    // ---- 0.9.2: RTSP 경로 확장 · SDP 상대 control · 진단/포트 검사 ----

    @Test
    public void candidateUrlsIncludeCommonHeycyanAndLive555Paths() {
        List<String> urls = LivePreviewProtocol.candidateUrls("192.168.31.1");
        assertEquals("첫 주소는 공식 앱의 8554/ch0", "rtsp://192.168.31.1:8554/ch0", urls.get(0));
        assertEquals("554 첫 주소는 V821/live555 testH264VideoStreamer",
                "rtsp://192.168.31.1:554/testH264VideoStreamer",
                LivePreviewProtocol.candidateUrlsOnPort("192.168.31.1", 554).get(0));
        String[] expected = {
                "rtsp://192.168.31.1:554/ch0",
                "rtsp://192.168.31.1:8554/live",
                "rtsp://192.168.31.1:554/live",
                "rtsp://192.168.31.1:8554/stream",
                "rtsp://192.168.31.1:554/stream",
                "rtsp://192.168.31.1:8554/h264",
                "rtsp://192.168.31.1:554/h264",
                "rtsp://192.168.31.1:8554/testH264VideoStreamer",
        };
        for (String url : expected) {
            assertTrue("후보에 포함: " + url, urls.contains(url));
        }
        assertEquals("중복 없음", urls.size(), new java.util.HashSet<>(urls).size());
        assertEquals(14, urls.size());
    }

    @Test
    public void sdpRelativeTrackControlIsAppendedToStreamUrl() {
        // 0.9.2 — Content-Base 없는 live555/Allwinner SDP: a=control:track1 → .../ch0/track1
        String body = "v=0\r\n"
                + "s=testH264VideoStreamer\r\n"
                + "a=control:*\r\n"
                + "m=video 0 RTP/AVP 96\r\n"
                + "a=rtpmap:96 H264/90000\r\n"
                + "a=control:track1\r\n";
        LivePreviewProtocol.Sdp sdp = LivePreviewProtocol.parseSdp(
                body.getBytes(StandardCharsets.US_ASCII), "rtsp://192.168.31.1:8554/ch0", null);
        assertEquals("rtsp://192.168.31.1:8554/ch0", sdp.aggregateUrl);
        assertEquals("마지막 경로(ch0)를 떼지 않고 뒤에 붙인다",
                "rtsp://192.168.31.1:8554/ch0/track1", sdp.videoControlUrl);
        // Content-Base 가 슬래시로 끝나도, 슬래시가 없어도 같은 결과
        LivePreviewProtocol.Sdp withBase = LivePreviewProtocol.parseSdp(
                body.getBytes(StandardCharsets.US_ASCII), "rtsp://192.168.31.1:554/testH264VideoStreamer",
                "rtsp://192.168.31.1:554/testH264VideoStreamer");
        assertEquals("rtsp://192.168.31.1:554/testH264VideoStreamer/track1", withBase.videoControlUrl);
        LivePreviewProtocol.Sdp withSlash = LivePreviewProtocol.parseSdp(
                body.getBytes(StandardCharsets.US_ASCII), "rtsp://192.168.31.1:8554/ch0",
                "rtsp://192.168.31.1:8554/ch0/");
        assertEquals("rtsp://192.168.31.1:8554/ch0/track1", withSlash.videoControlUrl);
    }

    @Test
    public void sdpWithoutTrackControlFallsBackToAggregate() {
        String body = "v=0\r\n"
                + "m=video 0 RTP/AVP 96\r\n"
                + "a=rtpmap:96 H264/90000\r\n";
        LivePreviewProtocol.Sdp sdp = LivePreviewProtocol.parseSdp(
                body.getBytes(StandardCharsets.US_ASCII), "rtsp://192.168.31.1:8554/ch0", null);
        assertEquals("트랙 control 이 없으면 공통 주소로 SETUP",
                "rtsp://192.168.31.1:8554/ch0", sdp.videoControlUrl);
    }

    @Test
    public void temperatureNotify0bParsesCelsiusAndRepeatsAreFiltered() {
        HeyCyanProtocol.Frame frame = new HeyCyanProtocol.Frame(0x73, new byte[] {0x0B, 0x1E});
        LivePreviewProtocol.Notify notify = LivePreviewProtocol.parseNotify(frame);
        assertTrue("0x0B 는 온도 알림", notify.isTemperature());
        assertFalse(notify.isGlassesIp());
        assertFalse(notify.isWifiError());
        assertEquals(30, notify.temperature);
        assertEquals(44, LivePreviewProtocol.parseNotify(
                new HeyCyanProtocol.Frame(0x73, new byte[] {0x0B, 0x2C})).temperature);
        assertEquals("값이 없으면 -1", -1,
                LivePreviewProtocol.parseNotify(new HeyCyanProtocol.Frame(0x73, new byte[] {0x0B}))
                        .temperature);
        assertFalse("일반 알림은 온도가 아니다",
                LivePreviewProtocol.parseNotify(new HeyCyanProtocol.Frame(0x73, new byte[] {0x08, 1, 2, 3, 4}))
                        .isTemperature());

        LivePreviewProtocol.RepeatFilter filter = new LivePreviewProtocol.RepeatFilter();
        assertTrue("첫 0B 는 기록", filter.firstTime(0x0B));
        assertFalse("두 번째 0B 부터는 거름", filter.firstTime(0x0B));
        assertFalse(filter.firstTime(0x0B));
        assertTrue("다른 종류는 따로 한 번 기록", filter.firstTime(0x0C));
        assertEquals(3, filter.count(0x0B));
        assertEquals(2, filter.loggedTypes());
        assertEquals(2, filter.suppressedCount());
    }

    @Test
    public void probeOpenPortsFindsListeningPortInParallel() throws Exception {
        java.net.ServerSocket server = new java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"));
        int openPort = server.getLocalPort();
        // 바로 닫은 포트 하나를 '닫힌 포트'로 쓴다.
        java.net.ServerSocket temp = new java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"));
        int closedPort = temp.getLocalPort();
        temp.close();
        try {
            final java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
            LivePreviewProtocol.PortConnector connector = new LivePreviewProtocol.PortConnector() {
                @Override
                public java.net.Socket connect(String host, int port, int timeoutMs) throws java.io.IOException {
                    calls.incrementAndGet();
                    return LivePreviewProtocol.PLAIN_CONNECTOR.connect(host, port, timeoutMs);
                }
            };
            List<Integer> open = LivePreviewProtocol.probeOpenPorts("127.0.0.1",
                    new int[] {closedPort, openPort}, 500, connector);
            assertEquals("열린 포트만 돌려준다", Arrays.asList(openPort), open);
            assertEquals("모든 포트를 검사했다", 2, calls.get());
            // 커넥터가 모두 실패해도 빈 목록
            List<Integer> none = LivePreviewProtocol.probeOpenPorts("127.0.0.1", new int[] {80, 443}, 100,
                    new LivePreviewProtocol.PortConnector() {
                        @Override
                        public java.net.Socket connect(String host, int port, int timeoutMs) throws java.io.IOException {
                            throw new java.io.IOException("refused");
                        }
                    });
            assertTrue(none.isEmpty());
            assertTrue(LivePreviewProtocol.probeOpenPorts(null, new int[] {80}, 100, null).isEmpty());
            assertTrue(LivePreviewProtocol.probeOpenPorts("127.0.0.1", new int[0], 100, null).isEmpty());
        } finally {
            server.close();
        }
    }

    @Test
    public void describeErrorNamesCommonSocketFailures() {
        assertTrue(LivePreviewProtocol.describeError(new java.io.IOException(
                "failed to connect to /192.168.31.1 (port 8554) from /192.168.31.5 (port 40000) "
                        + "after 4000ms: isConnected failed: ECONNREFUSED (Connection refused)"))
                .startsWith("연결 거부 (ECONNREFUSED)"));
        assertTrue(LivePreviewProtocol.describeError(new java.net.SocketTimeoutException(
                "failed to connect: ETIMEDOUT (Connection timed out)"))
                .startsWith("시간 초과 (ETIMEDOUT)"));
        assertTrue(LivePreviewProtocol.describeError(new java.io.IOException(
                "connect failed: ENETUNREACH (Network is unreachable)"))
                .startsWith("경로 없음 (ENETUNREACH)"));
        assertEquals("RTSP DESCRIBE 404 (Not Found)",
                LivePreviewProtocol.describeError(new java.io.IOException("RTSP DESCRIBE 404 (Not Found)")));
        assertEquals("알 수 없는 오류", LivePreviewProtocol.describeError(null));
        assertEquals("IOException", LivePreviewProtocol.describeError(new java.io.IOException()));
    }

    @Test
    public void p2pFallbackIsSkippedOnceApHotspotJoined() {
        assertFalse("핫스팟에 붙었으면 25초 Wi-Fi Direct 폴백을 건너뛴다",
                LivePreviewProtocol.shouldFallbackToP2p(true));
        assertTrue("핫스팟 연결 전에 실패하면 Wi-Fi Direct 로 폴백한다",
                LivePreviewProtocol.shouldFallbackToP2p(false));
    }

    @Test
    public void sameSubnetCandidatesDropUnreachableGuessAddresses() {
        List<String> all = Arrays.asList("192.168.31.1", "192.168.43.1", "192.168.4.1");
        assertEquals(Arrays.asList("192.168.31.1"),
                LivePreviewProtocol.sameSubnetCandidates(all, "192.168.31.1"));
        assertEquals("대역을 모르면 그대로 둔다", all, LivePreviewProtocol.sameSubnetCandidates(all, null));
        assertEquals("같은 대역 후보가 없으면 그대로 둔다", all,
                LivePreviewProtocol.sameSubnetCandidates(all, "10.0.0.1"));
    }

    @Test
    public void rtspStatusAndHeaderValue() {
        assertEquals(200, LivePreviewProtocol.statusCode("RTSP/1.0 200 OK"));
        assertEquals(404, LivePreviewProtocol.statusCode("RTSP/1.0 404 Not Found"));
        assertEquals(-1, LivePreviewProtocol.statusCode("OPTIONS rtsp://x RTSP/1.0"));
        assertEquals(-1, LivePreviewProtocol.statusCode(null));
        String headers = "RTSP/1.0 200 OK\r\nCSeq: 3\r\nTransport: RTP/AVP/TCP;unicast;interleaved=0-1\r\n"
                + "Session: 12345678;timeout=60\r\n\r\n";
        assertEquals("RTP/AVP/TCP;unicast;interleaved=0-1",
                LivePreviewProtocol.headerValue(headers, "transport"));
        assertEquals("12345678;timeout=60", LivePreviewProtocol.headerValue(headers, "SESSION"));
        assertNull(LivePreviewProtocol.headerValue(headers, "Content-Base"));
    }

    // ---- 5. H.264 RTP depacketizer ----

    private static byte[] rtp(boolean marker, long ts, byte[] payload) {
        byte[] packet = new byte[12 + payload.length];
        packet[0] = (byte) 0x80; // V=2
        packet[1] = (byte) ((marker ? 0x80 : 0) | 96);
        packet[2] = 0x00;
        packet[3] = 0x01;
        packet[4] = (byte) (ts >>> 24);
        packet[5] = (byte) (ts >>> 16);
        packet[6] = (byte) (ts >>> 8);
        packet[7] = (byte) ts;
        packet[8] = 0x11;
        packet[9] = 0x22;
        packet[10] = 0x33;
        packet[11] = 0x44;
        System.arraycopy(payload, 0, packet, 12, payload.length);
        return packet;
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            out.write(part, 0, part.length);
        }
        return out.toByteArray();
    }

    private static final byte[] SPS = new byte[] {0x67, 0x42, (byte) 0xC0, 0x1F};
    private static final byte[] PPS = new byte[] {0x68, (byte) 0xCE, 0x3C, (byte) 0x80};
    private static final byte[] IDR = new byte[] {0x65, (byte) 0x88, (byte) 0x84, 0x21};

    @Test
    public void depacketizerSingleNalPrependSpsPpsOnKeyframe() {
        LivePreviewProtocol.H264Depacketizer depacketizer =
                new LivePreviewProtocol.H264Depacketizer(SPS, PPS);
        // 키프레임(IDR) 하나가 마커와 함께 온다 — SPS/PPS 가 없으니 저장해 둔 것을 앞에 붙인다.
        List<byte[]> units = depacketizer.onPacket(rtp(true, 1000, IDR), 12 + IDR.length);
        assertEquals(1, units.size());
        byte[] expected = concat(new byte[] {0, 0, 0, 1}, SPS,
                new byte[] {0, 0, 0, 1}, PPS,
                new byte[] {0, 0, 0, 1}, IDR);
        assertArrayEquals(expected, units.get(0));
        assertTrue(LivePreviewProtocol.isKeyframe(units.get(0)));
        assertEquals(1, depacketizer.accessUnitCount());
        assertArrayEquals(SPS, depacketizer.sps());
        assertArrayEquals(PPS, depacketizer.pps());
    }

    @Test
    public void depacketizerInBandSpsPpsWins() {
        LivePreviewProtocol.H264Depacketizer depacketizer = new LivePreviewProtocol.H264Depacketizer();
        depacketizer.onPacket(rtp(false, 1000, SPS), 12 + SPS.length);
        depacketizer.onPacket(rtp(false, 1000, PPS), 12 + PPS.length);
        List<byte[]> units = depacketizer.onPacket(rtp(true, 1000, IDR), 12 + IDR.length);
        assertEquals(1, units.size());
        byte[] expected = concat(new byte[] {0, 0, 0, 1}, SPS,
                new byte[] {0, 0, 0, 1}, PPS,
                new byte[] {0, 0, 0, 1}, IDR);
        assertArrayEquals("SDP 에서 받은 SPS/PPS 가 없어도 대역 내 SPS/PPS 로 디코딩한다", expected, units.get(0));
        assertArrayEquals(SPS, depacketizer.sps());
    }

    @Test
    public void depacketizerFuaReassemblesNal() {
        LivePreviewProtocol.H264Depacketizer depacketizer = new LivePreviewProtocol.H264Depacketizer();
        byte[] start = concat(new byte[] {0x7C, (byte) 0x85}, new byte[] {0x11, 0x22});
        byte[] middle = concat(new byte[] {0x7C, 0x05}, new byte[] {0x33, 0x44});
        byte[] end = concat(new byte[] {0x7C, (byte) 0x45}, new byte[] {0x55});
        assertTrue(depacketizer.onPacket(rtp(false, 2000, start), 12 + start.length).isEmpty());
        assertTrue(depacketizer.onPacket(rtp(false, 2000, middle), 12 + middle.length).isEmpty());
        List<byte[]> units = depacketizer.onPacket(rtp(true, 2000, end), 12 + end.length);
        assertEquals(1, units.size());
        byte[] expected = concat(new byte[] {0, 0, 0, 1},
                new byte[] {0x65, 0x11, 0x22, 0x33, 0x44, 0x55});
        assertArrayEquals(expected, units.get(0));
        assertTrue("FU-A 로 이어 붙인 IDR 도 키프레임", LivePreviewProtocol.isKeyframe(units.get(0)));
    }

    @Test
    public void depacketizerStapAAggregatesParameterSetsAndIdr() {
        LivePreviewProtocol.H264Depacketizer depacketizer = new LivePreviewProtocol.H264Depacketizer();
        byte[] stapA = concat(
                new byte[] {0x18},
                new byte[] {0x00, (byte) SPS.length}, SPS,
                new byte[] {0x00, (byte) PPS.length}, PPS,
                new byte[] {0x00, (byte) IDR.length}, IDR);
        List<byte[]> units = depacketizer.onPacket(rtp(true, 3000, stapA), 12 + stapA.length);
        assertEquals(1, units.size());
        byte[] expected = concat(new byte[] {0, 0, 0, 1}, SPS,
                new byte[] {0, 0, 0, 1}, PPS,
                new byte[] {0, 0, 0, 1}, IDR);
        assertArrayEquals(expected, units.get(0));
    }

    @Test
    public void depacketizerFlushesOnTimestampChangeAndMarker() {
        LivePreviewProtocol.H264Depacketizer depacketizer = new LivePreviewProtocol.H264Depacketizer();
        byte[] pFrame = new byte[] {0x41, (byte) 0x9A, 0x01};
        // 마커 없이 타임스탬프가 바뀌면 앞 유닛을 완성한다
        assertTrue(depacketizer.onPacket(rtp(false, 4000, pFrame), 12 + pFrame.length).isEmpty());
        List<byte[]> units = depacketizer.onPacket(rtp(false, 5000, pFrame), 12 + pFrame.length);
        assertEquals(1, units.size());
        assertArrayEquals(concat(new byte[] {0, 0, 0, 1}, pFrame), units.get(0));
        assertFalse(LivePreviewProtocol.isKeyframe(units.get(0)));
        // 마커가 오면 바로 완성
        List<byte[]> more = depacketizer.onPacket(rtp(true, 5000, pFrame), 12 + pFrame.length);
        assertEquals(1, more.size());
        assertEquals(2, depacketizer.accessUnitCount());
        // 남은 것 없음
        assertTrue(depacketizer.flush().isEmpty());
    }

    @Test
    public void depacketizerIgnoresMalformedPackets() {
        LivePreviewProtocol.H264Depacketizer depacketizer = new LivePreviewProtocol.H264Depacketizer();
        assertTrue(depacketizer.onPacket(null, 0).isEmpty());
        assertTrue(depacketizer.onPacket(new byte[8], 8).isEmpty());
        byte[] notRtp = rtp(true, 1, IDR);
        notRtp[0] = 0x00; // V=0
        assertTrue(depacketizer.onPacket(notRtp, notRtp.length).isEmpty());
        // 시작(FU-A start) 없이 온 FU-A 조각은 버린다
        byte[] orphan = concat(new byte[] {0x7C, (byte) 0x45}, new byte[] {0x55});
        assertTrue(depacketizer.onPacket(rtp(true, 7, orphan), 12 + orphan.length).isEmpty());
        assertEquals(0, depacketizer.accessUnitCount());
    }

    // ---- 6. 화면 문구·연결부 ----

    @Test
    public void stageStringsMatchStepOrder() {
        assertTrue(app.getString(R.string.live_stage_request).startsWith("1/4 안경 실시간 모드 요청"));
        assertTrue(app.getString(R.string.live_stage_p2p).startsWith("2/4 Wi-Fi Direct 연결"));
        assertTrue(app.getString(R.string.live_stage_ap).startsWith("2/4 안경 핫스팟 연결"));
        assertTrue(app.getString(R.string.live_stage_ip).startsWith("3/4 안경 IP 확인"));
        assertTrue(app.getString(R.string.live_stage_playing).startsWith("4/4 실시간 영상 수신 중"));
        assertTrue(app.getString(R.string.main_live_preview).contains("안경 실시간 화면"));
        assertEquals("■ 종료", app.getString(R.string.live_stop));
    }

    @Test
    public void apModeMessagesExplainBothPaths() {
        String apFailed = app.getString(R.string.live_ap_join_failed);
        assertTrue("AP 연결 실패 안내", apFailed.contains("핫스팟"));
        assertTrue(app.getString(R.string.live_ap_join_timeout).contains("시간이 초과"));
        String both = app.getString(R.string.live_both_modes_failed, "AP 실패", "P2P 실패");
        assertTrue("두 경로 모두 실패하면 둘 다 보여 준다",
                both.contains("AP 실패") && both.contains("P2P 실패"));
        assertTrue(app.getString(R.string.live_need_permission).contains("Wi-Fi"));
    }

    @Test
    public void mainGlassesLiveButtonReplacesLegacyLivePreviewButton() {
        Prefs.setApiKey(app, "test-key");
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();

        assertEquals("1.0.0 — 중복 [📡 안경 실시간 화면 (베타)] 버튼은 메인 화면에서 정리됐다", 0,
                app.getResources().getIdentifier("livePreviewButton", "id", app.getPackageName()));

        View button = activity.findViewById(R.id.glassesLiveButton);
        assertNotNull("메인 화면 [📡 안경 실시간 화면] 버튼", button);
        String label = ((android.widget.Button) button).getText().toString();
        assertTrue(label.contains("안경 실시간 화면"));
        assertFalse("1.0.0 — 베타 표기 제거", label.contains("베타"));
        assertNotNull("같은 2열 줄에 통역 화면 버튼이 있다", activity.findViewById(R.id.interpreterButton));
    }

    @Test
    public void startWithoutRegisteredGlassesReportsErrorAndClearsBusy() throws Exception {
        Prefs.setGlasses(app, "", "");
        final CountDownLatch latch = new CountDownLatch(1);
        final String[] message = {null};
        boolean started = GlassesLivePreview.start(app, new GlassesLivePreview.Listener() {
            @Override
            public void onStage(int step, String status, String detail) {
            }

            @Override
            public void onPlaying(String url, int width, int height) {
            }

            @Override
            public void onVideoSize(int width, int height) {
            }

            @Override
            public void onError(String error, String detail) {
                message[0] = error;
                latch.countDown();
            }

            @Override
            public void onStopped() {
                latch.countDown();
            }
        });
        assertTrue("작업 시작", started);
        assertTrue("곧바로 오류를 알린다", latch.await(5, TimeUnit.SECONDS));
        assertEquals(app.getString(R.string.live_no_glasses), message[0]);
        for (int i = 0; i < 100 && GlassesLivePreview.isBusy(); i++) {
            Thread.sleep(20);
        }
        assertFalse("오류 뒤에는 다시 시작할 수 있다", GlassesLivePreview.isBusy());
        // 새 메시지는 메인 루퍼가 비어도 처리된다
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }
}
