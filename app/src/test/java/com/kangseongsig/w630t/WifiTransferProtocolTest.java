package com.kangseongsig.w630t;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 0.8.0 — 안경 Wi-Fi 전송(Transfer Mode) 규약: 명령 프레임·핫스팟·IP 알림·목록 파서·새 파일 고르기.
 * 바이트 배치는 CyanBridge 의 AqcHotspotProtocol / GlassesWifiNotify 시험값과 같다.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class WifiTransferProtocolTest {

    // ---- 1. 명령 프레임 ----

    @Test
    public void transferModeFramesUseCameraControlOpcodeAndCrc() {
        byte[] hotspot = WifiTransferProtocol.transferModeFrame();
        assertEquals("0xBC 헤더", (byte) 0xBC, hotspot[0]);
        assertEquals("안경 제어 opcode 0x41", 0x41, hotspot[1] & 0xFF);
        assertEquals("payload 길이 4", 4, (hotspot[2] & 0xFF) | ((hotspot[3] & 0xFF) << 8));
        assertArrayEquals("payload 02 01 04 02",
                new byte[] {0x02, 0x01, 0x04, 0x02}, Arrays.copyOfRange(hotspot, 6, 10));
        int crc = HeyCyanProtocol.crc16(new byte[] {0x02, 0x01, 0x04, 0x02});
        assertEquals(crc & 0xFF, hotspot[4] & 0xFF);
        assertEquals((crc >>> 8) & 0xFF, hotspot[5] & 0xFF);

        assertArrayEquals("2.4GHz 요청은 5번째 바이트 02",
                new byte[] {0x02, 0x01, 0x04, 0x02, 0x02},
                Arrays.copyOfRange(WifiTransferProtocol.transferMode24GhzFrame(), 6, 11));
        assertArrayEquals("끝내기 02 01 09",
                new byte[] {0x02, 0x01, 0x09},
                Arrays.copyOfRange(WifiTransferProtocol.exitTransferModeFrame(), 6, 9));
        assertEquals(0x41, WifiTransferProtocol.exitTransferModeFrame()[1] & 0xFF);
    }

    @Test
    public void firmwareGates() {
        assertTrue(WifiTransferProtocol.isFiveGhzHotspotFirmware("C11M10A_1.0.0"));
        assertTrue(WifiTransferProtocol.isFiveGhzHotspotFirmware(" c11m10a "));
        assertFalse(WifiTransferProtocol.isFiveGhzHotspotFirmware("A02S_5.40.14"));
        assertFalse(WifiTransferProtocol.isFiveGhzHotspotFirmware(null));
        assertTrue(WifiTransferProtocol.isAqcFirmware("AQC14M08_1.00.09"));
        assertFalse(WifiTransferProtocol.isAqcFirmware("W630T_1.0"));
        assertFalse(WifiTransferProtocol.isAqcFirmware(null));
    }

    // ---- 2. 핫스팟 이름·비밀번호 알림 ----

    private static byte[] announcement(String ssid, String psk) {
        byte[] s = ssid.getBytes(StandardCharsets.UTF_8);
        byte[] p = psk.getBytes(StandardCharsets.UTF_8);
        byte[] payload = new byte[8 + s.length + p.length];
        payload[0] = 0x02;
        payload[1] = 0x01;
        payload[2] = 0x04;
        payload[3] = 0x01; // state
        payload[4] = (byte) (s.length & 0xFF);
        payload[5] = (byte) ((s.length >>> 8) & 0xFF);
        payload[6] = (byte) (p.length & 0xFF);
        payload[7] = (byte) ((p.length >>> 8) & 0xFF);
        System.arraycopy(s, 0, payload, 8, s.length);
        System.arraycopy(p, 0, payload, 8 + s.length, p.length);
        return payload;
    }

    @Test
    public void parsesHotspotAnnouncement() {
        WifiTransferProtocol.Hotspot hotspot =
                WifiTransferProtocol.parseHotspotAnnouncement(announcement("CY 01_0211223344AB", "123456789"));
        assertNotNull(hotspot);
        assertEquals("CY 01_0211223344AB", hotspot.ssid);
        assertEquals("123456789", hotspot.password);

        // 이름·비밀번호 길이가 little endian 2바이트라는 것(긴 이름)
        String longSsid = "Glasses_AABBCCDDA95F";
        WifiTransferProtocol.Hotspot longer =
                WifiTransferProtocol.parseHotspotAnnouncement(announcement(longSsid, "abcdefgh"));
        assertNotNull(longer);
        assertEquals(longSsid, longer.ssid);
        assertEquals("abcdefgh", longer.password);
    }

    @Test
    public void rejectsPlainAckTruncatedOrInvalidAnnouncement() {
        assertNull("그냥 확인 응답 02 01 04 01",
                WifiTransferProtocol.parseHotspotAnnouncement(new byte[] {0x02, 0x01, 0x04, 0x01}));
        byte[] full = announcement("CY 01_0211223344AB", "123456789");
        assertNull("잘린 payload", WifiTransferProtocol.parseHotspotAnnouncement(
                Arrays.copyOf(full, full.length - 1)));
        assertNull("다른 명령", WifiTransferProtocol.parseHotspotAnnouncement(
                new byte[] {0x02, 0x01, 0x09, 0x01, 4, 0, 8, 0, 's', 's', 's', 's', '1', '2', '3', '4', '5', '6', '7', '8'}));
        assertNull("비밀번호가 8자 미만", WifiTransferProtocol.parseHotspotAnnouncement(
                announcement("SSID", "abc")));
        assertNull("null", WifiTransferProtocol.parseHotspotAnnouncement(null));
    }

    // ---- 3. 기기 알림(0x73): 안경 IP·Wi-Fi 오류 ----

    @Test
    public void parsesGlassesIpFromDeviceNotify() {
        // 0x73 프레임 payload: [0]=종류 0x08, [1..4]=IPv4
        HeyCyanProtocol.Frame ipFrame = new HeyCyanProtocol.Frame(WifiTransferProtocol.CMD_DEVICE_NOTIFY,
                new byte[] {0x08, (byte) 192, (byte) 168, 49, (byte) 226});
        assertEquals("192.168.49.226", WifiTransferProtocol.parseGlassesIp(ipFrame));

        // 실제 BLE 알림 조각(BC 73 05 00 crc2 08 C0 A8 31 E2)을 FrameReader 로 거쳐도 같은 결과
        HeyCyanProtocol.FrameReader reader = new HeyCyanProtocol.FrameReader();
        byte[] raw = HeyCyanProtocol.frame(WifiTransferProtocol.CMD_DEVICE_NOTIFY,
                new byte[] {0x08, (byte) 192, (byte) 168, 49, (byte) 226});
        List<HeyCyanProtocol.Frame> frames = reader.feed(raw);
        assertEquals(1, frames.size());
        assertEquals("192.168.49.226", WifiTransferProtocol.parseGlassesIp(frames.get(0)));

        assertNull("IP 가 모자라면 null", WifiTransferProtocol.parseGlassesIp(
                new HeyCyanProtocol.Frame(WifiTransferProtocol.CMD_DEVICE_NOTIFY,
                        new byte[] {0x08, (byte) 192, (byte) 168, 49})));
        assertNull("다른 종류", WifiTransferProtocol.parseGlassesIp(
                new HeyCyanProtocol.Frame(WifiTransferProtocol.CMD_DEVICE_NOTIFY,
                        new byte[] {0x09, (byte) 0xFF, 0x02})));
        assertNull("다른 opcode", WifiTransferProtocol.parseGlassesIp(
                new HeyCyanProtocol.Frame(0x41, new byte[] {0x08, 1, 2, 3, 4})));
        assertNull("null", WifiTransferProtocol.parseGlassesIp(null));
    }

    @Test
    public void parsesWifiErrorReason() {
        // 09 ff 02: 안경의 32초 무응답 종료
        HeyCyanProtocol.Frame watchdog = new HeyCyanProtocol.Frame(WifiTransferProtocol.CMD_DEVICE_NOTIFY,
                new byte[] {0x09, (byte) 0xFF, 0x02});
        assertEquals(2, WifiTransferProtocol.parseWifiErrorReason(watchdog));

        HeyCyanProtocol.Frame noReason = new HeyCyanProtocol.Frame(WifiTransferProtocol.CMD_DEVICE_NOTIFY,
                new byte[] {0x09, (byte) 0xFF});
        assertEquals(0, WifiTransferProtocol.parseWifiErrorReason(noReason));

        HeyCyanProtocol.Frame notError = new HeyCyanProtocol.Frame(WifiTransferProtocol.CMD_DEVICE_NOTIFY,
                new byte[] {0x08, (byte) 192, (byte) 168, 49, (byte) 226});
        assertEquals(-1, WifiTransferProtocol.parseWifiErrorReason(notError));
        assertEquals(-1, WifiTransferProtocol.parseWifiErrorReason(null));
    }

    // ---- 4. 핫스팟 이름 규칙(안경이 이름을 알려 주지 않을 때) ----

    @Test
    public void derivedHotspotSsidFollowsVendorRule() {
        String mac = "AA:BB:CC:DD:A9:5F";
        assertEquals("M08T_AABBCCDDA95F",
                WifiTransferProtocol.derivedHotspotSsid("M08T_A95F", mac)); // MAC 끝 4자리와 같은 접미사는 뗀다
        assertEquals("M08T_1234_AABBCCDDA95F",
                WifiTransferProtocol.derivedHotspotSsid("M08T_1234", mac)); // 다른 접미사는 남긴다
        assertEquals("NILOX_SMART_AABBCCDDA95F",
                WifiTransferProtocol.derivedHotspotSsid("NILOX_SMART_A95F", mac));
        assertEquals("Glasses_AABBCCDDA95F",
                WifiTransferProtocol.derivedHotspotSsid("Glasses", mac));
        assertEquals("ABCDEFGHIJKLMNOPQRST_AABBCCDDA95F",
                WifiTransferProtocol.derivedHotspotSsid("ABCDEFGHIJKLMNOPQRSTUVWXYZ", mac));
        assertEquals("W630T_AABBCCDDA95F",
                WifiTransferProtocol.derivedHotspotSsid("W630T", "aa:bb:cc:dd:a9:5f"));
        assertNull(WifiTransferProtocol.derivedHotspotSsid(null, mac));
        assertNull(WifiTransferProtocol.derivedHotspotSsid("W630T", ""));
    }

    // ---- 5. 목록 파서 ----

    @Test
    public void parsesMediaConfigNames() {
        assertEquals(Arrays.asList("IMG_0001.jpg", "IMG_0002.JPG", "VID_0003.mp4", "AUD_0004.opus"),
                WifiTransferProtocol.parseMediaConfig(
                        "IMG_0001.jpg\r\n  IMG_0002.JPG \n\nVID_0003.mp4\nAUD_0004.opus\n"));
        assertEquals(0, WifiTransferProtocol.parseMediaConfig(null).size());
    }

    @Test
    public void mediaConfigKeepsOnlyPhotosAndVideos() {
        String ip = "192.168.49.1";
        List<WifiTransferProtocol.MediaFile> files = WifiTransferProtocol.fromMediaConfig(ip,
                "IMG_0001.jpg\nVID_0002.mp4\nAUD_0003.opus\nnotes.txt\nIMG_0004.HEIC\nVID_0005.mov\n");
        assertEquals(4, files.size());
        assertEquals("IMG_0001.jpg", files.get(0).name);
        assertEquals("http://192.168.49.1/files/IMG_0001.jpg", files.get(0).url);
        assertFalse(files.get(0).video);
        assertEquals("VID_0002.mp4", files.get(1).name);
        assertTrue(files.get(1).video);
        assertEquals("IMG_0004.HEIC", files.get(2).name);
        assertFalse(files.get(2).video);
        assertEquals("VID_0005.mov", files.get(3).name);
        assertTrue(files.get(3).video);
    }

    @Test
    public void parsesVfListJson() {
        String body = "{\"file_list\":[{\"c\":\"1\",\"f\":\"storage/sd0/C/DCIM/1/IMG_0001.jpg\",\"h\":1080,\"w\":1920},"
                + "{\"f\":\" storage/sd0/C/DCIM/1/VID_0002.mp4 \"},{\"f\":\"\"},{\"x\":1}]}";
        assertEquals(Arrays.asList("storage/sd0/C/DCIM/1/IMG_0001.jpg",
                "storage/sd0/C/DCIM/1/VID_0002.mp4"), WifiTransferProtocol.parseVfList(body));
        assertEquals(0, WifiTransferProtocol.parseVfList("{\"file_list\":[]}").size());
        assertNull("JSON 이 아니면 null", WifiTransferProtocol.parseVfList("IMG_0001.jpg\nVID_0002.mp4"));

        List<WifiTransferProtocol.MediaFile> files =
                WifiTransferProtocol.fromVfList("192.168.1.1", body);
        assertNotNull(files);
        assertEquals(2, files.size());
        assertEquals("IMG_0001.jpg", files.get(0).name);
        assertEquals("http://192.168.1.1/storage/sd0/C/DCIM/1/IMG_0001.jpg", files.get(0).url);
        assertTrue(files.get(1).video);
    }

    @Test
    public void newFilesSkipsAlreadyImportedAndDuplicates() {
        List<WifiTransferProtocol.MediaFile> listed = new ArrayList<>();
        listed.add(new WifiTransferProtocol.MediaFile("IMG_0001.jpg", "u1", false));
        listed.add(new WifiTransferProtocol.MediaFile("IMG_0002.jpg", "u2", false));
        listed.add(new WifiTransferProtocol.MediaFile("IMG_0001.jpg", "u1", false));
        listed.add(new WifiTransferProtocol.MediaFile("VID_0003.mp4", "u3", true));
        Set<String> imported = new HashSet<>(Arrays.asList("IMG_0001.jpg"));
        List<WifiTransferProtocol.MediaFile> fresh = WifiTransferProtocol.newFiles(listed, imported);
        assertEquals(2, fresh.size());
        assertEquals("IMG_0002.jpg", fresh.get(0).name);
        assertEquals("VID_0003.mp4", fresh.get(1).name);
        assertEquals(3, WifiTransferProtocol.newFiles(listed, new HashSet<String>()).size());
        assertEquals(3, WifiTransferProtocol.newFiles(listed, null).size());
        assertEquals(0, WifiTransferProtocol.newFiles(null, imported).size());
    }

    // ---- 6. 파일 종류·주소 ----

    @Test
    public void classifiesByExtension() {
        assertTrue(WifiTransferProtocol.isPhotoName("IMG_0001.jpg"));
        assertTrue(WifiTransferProtocol.isPhotoName("a.JPEG"));
        assertTrue(WifiTransferProtocol.isPhotoName("a.png"));
        assertTrue(WifiTransferProtocol.isPhotoName("a.heic"));
        assertTrue(WifiTransferProtocol.isVideoName("a.mp4"));
        assertTrue(WifiTransferProtocol.isVideoName("a.MOV"));
        assertTrue(WifiTransferProtocol.isVideoName("a.m4v"));
        assertTrue(WifiTransferProtocol.isAudioName("a.opus"));
        assertFalse(WifiTransferProtocol.isPhotoName("a.mp4"));
        assertFalse(WifiTransferProtocol.isVideoName("a.jpg"));
        assertFalse(WifiTransferProtocol.isPhotoName("jpg"));
        assertEquals("jpg", WifiTransferProtocol.extensionOf("dir/IMG.JPG"));
        assertEquals("", WifiTransferProtocol.extensionOf(null));
    }

    @Test
    public void addressesAndEncoding() {
        assertEquals("http://192.168.49.1/files/media.config",
                WifiTransferProtocol.mediaConfigUrl("192.168.49.1"));
        assertEquals("http://192.168.49.1/files/IMG_0001.jpg",
                WifiTransferProtocol.mediaFileUrl("192.168.49.1", "IMG_0001.jpg"));
        assertEquals("공백은 %20", "http://192.168.49.1/files/IMG%201.jpg",
                WifiTransferProtocol.mediaFileUrl("192.168.49.1", "IMG 1.jpg"));
        assertEquals("http://192.168.49.1/storage/sd0/C/DCIM/1/vf_list.txt",
                WifiTransferProtocol.vfListUrl("192.168.49.1"));
        assertEquals("http://192.168.49.1/storage/sd0/C/DCIM/1/IMG_0001.jpg",
                WifiTransferProtocol.vfFileUrl("192.168.49.1", "/storage/sd0/C/DCIM/1/IMG_0001.jpg"));
    }

    @Test
    public void ipCandidatesPreferNotifiedThenGatewayThenDefaults() {
        List<String> candidates = WifiTransferProtocol.ipCandidates("192.168.49.226", "192.168.43.1");
        assertEquals("192.168.49.226", candidates.get(0));
        assertEquals("192.168.43.1", candidates.get(1));
        assertTrue(candidates.contains("192.168.31.1"));
        assertTrue(candidates.contains("192.168.4.1"));
        assertEquals("중복 없음", candidates.size(), new HashSet<>(candidates).size());

        List<String> onlyDefaults = WifiTransferProtocol.ipCandidates(null, "not-an-ip");
        assertEquals(Arrays.asList("192.168.31.1", "192.168.43.1", "192.168.4.1"), onlyDefaults);

        assertTrue(WifiTransferProtocol.isIpv4("192.168.0.1"));
        assertFalse(WifiTransferProtocol.isIpv4("256.1.1.1"));
        assertFalse(WifiTransferProtocol.isIpv4("1.2.3"));
        assertFalse(WifiTransferProtocol.isIpv4(null));
    }
}
