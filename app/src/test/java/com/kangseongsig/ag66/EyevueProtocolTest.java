package com.kangseongsig.ag66;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

/** AG66 (EYEVUE·FUNSEEK) BLE 규약 이식 검증. CyanBridge EyevueProtocol.kt 동작과 맞춘다. */
public class EyevueProtocolTest {

    @Test
    public void aiPhotoPacketMatchesVendorShutter() {
        // CyanBridge 주석의 AI 셔터: AB 55 00 03 22 31 53
        assertEquals("AB550003223153", EyevueProtocol.toHex(EyevueProtocol.buildAiPhotoPacket()));
        // 수동 셔터: AB 55 00 03 22 30 52
        assertEquals("AB550003223052", EyevueProtocol.toHex(EyevueProtocol.buildManualPhotoPacket()));
        assertEquals("AB550003170017", EyevueProtocol.toHex(EyevueProtocol.buildGetBatteryPacket()));
        // 시작 음성 스트림: AB 55 00 03 57 00 57
        assertEquals("AB550003570057", EyevueProtocol.toHex(EyevueProtocol.buildStartVoiceStreamPacket()));
    }

    @Test
    public void setTimePacketFields() {
        byte[] packet = EyevueProtocol.buildSetTimePacket(2026, 12, 18, 16, 30, 5);
        assertEquals("AB550008591A0C12101E05C4", EyevueProtocol.toHex(packet));
        EyevueProtocol.Frame frame = EyevueProtocol.parseDatagram(packet);
        assertEquals(EyevueProtocol.CMD_SET_TIME, frame.commandId);
        assertEquals(6, frame.payload.length);
        assertEquals(26, frame.payload[0] & 0xFF);
    }

    @Test
    public void setVoiceAssistantStatusValues() {
        // localOfflineSpeechEnabled=true, aiWakeWordEnabled=true → 0
        assertEquals("AB550003720072",
                EyevueProtocol.toHex(EyevueProtocol.buildSetVoiceAssistantStatusPacket(true, true)));
        // localOfflineSpeechEnabled=false → 1
        assertEquals("AB550003720173",
                EyevueProtocol.toHex(EyevueProtocol.buildSetVoiceAssistantStatusPacket(false, true)));
        // 둘 다 끄기 → 1 | 2 = 3
        assertEquals("AB550003720375",
                EyevueProtocol.toHex(EyevueProtocol.buildSetVoiceAssistantStatusPacket(false, false)));
    }

    @Test
    public void datagramRoundTripAcceptsInboundHeader() {
        byte[] payload = new byte[]{0x02, 0x05};
        byte[] packet = EyevueProtocol.buildDatagram(EyevueProtocol.CMD_GET_BATTERY, payload);
        assertEquals("AB", String.format("%02X", packet[0] & 0xFF));
        assertEquals("55", String.format("%02X", packet[1] & 0xFF));
        EyevueProtocol.Frame frame = EyevueProtocol.parseDatagram(packet);
        assertEquals(EyevueProtocol.CMD_GET_BATTERY, frame.commandId);
        assertArrayEquals(payload, frame.payload);

        // 안경 → 폰은 AC 55 머리
        byte[] inbound = packet.clone();
        inbound[0] = EyevueProtocol.INBOUND_SOF_HI;
        EyevueProtocol.Frame reply = EyevueProtocol.parseDatagram(inbound);
        assertEquals(EyevueProtocol.CMD_GET_BATTERY, reply.commandId);
        assertArrayEquals(payload, reply.payload);
    }

    @Test
    public void parseRejectsBrokenPackets() {
        byte[] good = EyevueProtocol.buildGetBatteryPacket();
        byte[] badCrc = good.clone();
        badCrc[badCrc.length - 1] ^= 0x01;
        try {
            EyevueProtocol.parseDatagram(badCrc);
            fail("CRC mismatch must throw");
        } catch (IllegalArgumentException expected) {
            // ok
        }
        byte[] badHeader = good.clone();
        badHeader[0] = 0x12;
        try {
            EyevueProtocol.parseDatagram(badHeader);
            fail("bad header must throw");
        } catch (IllegalArgumentException expected) {
            // ok
        }
        try {
            EyevueProtocol.parseDatagram(new byte[]{0x01, 0x02});
            fail("short packet must throw");
        } catch (IllegalArgumentException expected) {
            // ok
        }
    }

    @Test
    public void frameDecoderReassemblesSplitAndMultipleFrames() {
        byte[] first = EyevueProtocol.valuePacket(EyevueProtocol.CMD_GET_BATTERY, 0);
        byte[] second = EyevueProtocol.valuePacket(EyevueProtocol.CMD_GET_CUSTOMER, 0);
        byte[] combined = new byte[2 + first.length + second.length];
        // 앞에 쓰레기 바이트를 끼워 넣는다.
        combined[0] = 0x00;
        combined[1] = 0x11;
        System.arraycopy(first, 0, combined, 2, first.length);
        System.arraycopy(second, 0, combined, 2 + first.length, second.length);

        EyevueProtocol.FrameDecoder decoder = new EyevueProtocol.FrameDecoder();
        assertTrue(decoder.append(new byte[]{0x00, 0x11, first[0], first[1], first[2]}).isEmpty());
        java.util.List<EyevueProtocol.Frame> frames =
                decoder.append(java.util.Arrays.copyOfRange(combined, 5, combined.length));
        assertEquals(2, frames.size());
        assertEquals(EyevueProtocol.CMD_GET_BATTERY, frames.get(0).commandId);
        assertEquals(EyevueProtocol.CMD_GET_CUSTOMER, frames.get(1).commandId);
    }

    @Test
    public void parsesBatteryBothForms() {
        EyevueProtocol.Battery direct = EyevueProtocol.parseBattery(new EyevueProtocol.Frame(
                EyevueProtocol.CMD_GET_BATTERY, new byte[]{0x02, 0x05, 1}));
        assertNotNull(direct);
        assertEquals(25, direct.percent);
        assertTrue(direct.charging);

        EyevueProtocol.Battery pushed = EyevueProtocol.parseBattery(new EyevueProtocol.Frame(
                EyevueProtocol.CMD_RECEIVE_BATTERY, new byte[]{0, (byte) 87}));
        assertNotNull(pushed);
        assertEquals(87, pushed.percent);
        assertFalse(pushed.charging);
    }

    @Test
    public void parsesCustomerAndDeviceInfoAndVoiceStatus() {
        byte[] customerPayload = new byte[]{'A', 'G', '6', '6', 'C', '0', '0', '1'};
        EyevueProtocol.Customer customer = EyevueProtocol.parseCustomer(
                new EyevueProtocol.Frame(EyevueProtocol.CMD_RECEIVE_CUSTOMER, customerPayload));
        assertNotNull(customer);
        assertEquals("AG66", customer.project);
        assertEquals("C001", customer.customer);

        EyevueProtocol.DeviceInfo info = EyevueProtocol.parseDeviceInfo(new EyevueProtocol.Frame(
                EyevueProtocol.CMD_GET_DEVICE_INFO,
                new byte[]{1, 3, 8, 0, 0, 0, 5}));
        assertNotNull(info);
        assertEquals("1.3.8", info.bluetoothVersion);
        assertNull(info.cameraVersion);
        assertEquals(5, info.deviceVersion);

        EyevueProtocol.DeviceInfo withCamera = EyevueProtocol.parseDeviceInfo(new EyevueProtocol.Frame(
                EyevueProtocol.CMD_GET_DEVICE_INFO,
                new byte[]{1, 3, 8, 2, 0, 9, 5}));
        assertNotNull(withCamera);
        assertEquals("2.0.9", withCamera.cameraVersion);

        EyevueProtocol.VoiceAssistantStatus on = EyevueProtocol.parseVoiceAssistantStatus(
                new EyevueProtocol.Frame(EyevueProtocol.CMD_GET_VOICE_ASSISTANT_STATUS, new byte[]{0}));
        assertNotNull(on);
        assertTrue(on.localOfflineSpeechEnabled);
        assertTrue(on.aiWakeWordEnabled);

        EyevueProtocol.VoiceAssistantStatus off = EyevueProtocol.parseVoiceAssistantStatus(
                new EyevueProtocol.Frame(EyevueProtocol.CMD_GET_VOICE_ASSISTANT_STATUS, new byte[]{3}));
        assertNotNull(off);
        assertFalse(off.localOfflineSpeechEnabled);
        assertFalse(off.aiWakeWordEnabled);
    }

    @Test
    public void wifiSsidTrimsPadding() {
        String ssid = EyevueProtocol.parseWifiSsid(new EyevueProtocol.Frame(
                EyevueProtocol.CMD_RECEIVE_WIFI_INFO,
                new byte[]{'A', 'G', '6', '6', 0, 0, 0}));
        assertEquals("AG66", ssid);
    }
}
