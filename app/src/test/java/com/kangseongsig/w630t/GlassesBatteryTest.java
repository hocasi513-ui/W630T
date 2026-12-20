package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.os.Looper;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 1.0.2 — AI 안경 배터리 잔량(%) + 충전 중 표시 시험.
 *
 * <ul>
 *   <li>0x73 type 0x05 배터리 알림: payload[1]=잔량(0~100), payload[2]=충전 여부(!= 0), 범위 밖 무시</li>
 *   <li>0x42 배터리 응답(벤더 SDK syncBattery): payload[0]=잔량, payload[1]=충전 여부</li>
 *   <li>0x41 type 3 배터리 응답(방어적): {02,01,03,percent,charging} / {02,03,percent,charging}</li>
 *   <li>GlassesBle 캐시(lastBatteryPercent·lastBatteryCharging)와 Listener.onGlassesBattery</li>
 *   <li>표준 Battery Service(0x180F/0x2A19) 잔량 갱신과 연결 해제 시 초기화</li>
 * </ul>
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class GlassesBatteryTest {

    private Application app;

    @Before
    public void setUp() throws Exception {
        app = RuntimeEnvironment.getApplication();
        java.lang.reflect.Field shared = GlassesBle.class.getDeclaredField("shared");
        shared.setAccessible(true);
        shared.set(null, null);
    }

    private static void idleMain() {
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    private static HeyCyanProtocol.Frame frame(int opcode, int... payload) {
        byte[] bytes = new byte[payload.length];
        for (int i = 0; i < payload.length; i++) {
            bytes[i] = (byte) payload[i];
        }
        return new HeyCyanProtocol.Frame(opcode, bytes);
    }

    /** BLE 알림처럼 바이트 프레임으로 만들어 FrameReader 를 거치게 한다. */
    private static byte[] notifyBytes(int... payload) {
        byte[] bytes = new byte[payload.length];
        for (int i = 0; i < payload.length; i++) {
            bytes[i] = (byte) payload[i];
        }
        return HeyCyanProtocol.frame(HeyCyanProtocol.CMD_DEVICE_NOTIFY, bytes);
    }

    private static final class RecordingListener implements GlassesBle.Listener {
        final List<Integer> percents = new ArrayList<>();
        final List<Boolean> chargings = new ArrayList<>();

        @Override
        public void onScan(boolean scanning) {
        }

        @Override
        public void onStatus(String summary) {
        }

        @Override
        public void onNote(String text) {
        }

        @Override
        public void onGlassesBattery(int percent, boolean charging) {
            percents.add(percent);
            chargings.add(charging);
        }
    }

    // ---- 1. 0x73 type 5 배터리 알림 파싱 ----

    @Test
    public void batteryNotifyType5ParsesPercentAndCharging() {
        HeyCyanProtocol.Frame notCharging = frame(HeyCyanProtocol.CMD_DEVICE_NOTIFY, 0x05, 85, 0);
        assertTrue(notCharging.isBatteryNotify());
        assertEquals(85, notCharging.batteryPercent());
        assertFalse(notCharging.batteryCharging());

        HeyCyanProtocol.Frame charging = frame(HeyCyanProtocol.CMD_DEVICE_NOTIFY, 0x05, 85, 1);
        assertTrue(charging.isBatteryNotify());
        assertEquals(85, charging.batteryPercent());
        assertTrue(charging.batteryCharging());

        HeyCyanProtocol.Frame chargingAnyNonZero = frame(HeyCyanProtocol.CMD_DEVICE_NOTIFY, 0x05, 42, 7);
        assertEquals(42, chargingAnyNonZero.batteryPercent());
        assertTrue("충전 여부는 != 0 이면 참", chargingAnyNonZero.batteryCharging());

        HeyCyanProtocol.Frame full = frame(HeyCyanProtocol.CMD_DEVICE_NOTIFY, 0x05, 100, 0);
        HeyCyanProtocol.Frame empty = frame(HeyCyanProtocol.CMD_DEVICE_NOTIFY, 0x05, 0, 0);
        assertEquals(100, full.batteryPercent());
        assertEquals(0, empty.batteryPercent());
    }

    @Test
    public void batteryNotifyOutOfRangeIsIgnored() {
        HeyCyanProtocol.Frame over = frame(HeyCyanProtocol.CMD_DEVICE_NOTIFY, 0x05, 101, 1);
        assertTrue("type 5 이긴 하지만", over.isBatteryNotify());
        assertEquals("범위 밖 값(101)은 무시", -1, over.batteryPercent());

        HeyCyanProtocol.Frame wayOver = frame(HeyCyanProtocol.CMD_DEVICE_NOTIFY, 0x05, 255, 1);
        assertEquals("범위 밖 값(255)은 무시", -1, wayOver.batteryPercent());

        HeyCyanProtocol.Frame tooShort = frame(HeyCyanProtocol.CMD_DEVICE_NOTIFY, 0x05);
        assertFalse(tooShort.isBatteryNotify());
        assertEquals(-1, tooShort.batteryPercent());
    }

    @Test
    public void otherNotifyAndCameraFramesAreNotBattery() {
        assertEquals("0x73 type 2 사진 준비는 배터리가 아니다", -1,
                frame(HeyCyanProtocol.CMD_DEVICE_NOTIFY, 0x02, 0, 0, 0, 0, 0).batteryPercent());
        assertEquals("0x73 type 8 IP 알림은 배터리가 아니다", -1,
                frame(HeyCyanProtocol.CMD_DEVICE_NOTIFY, 0x08, 0xC0, 0xA8, 0x1F, 0x01).batteryPercent());
        assertEquals("0x73 type 0x0B 온도 알림은 배터리가 아니다", -1,
                frame(HeyCyanProtocol.CMD_DEVICE_NOTIFY, 0x0B, 30).batteryPercent());
        assertEquals("0x41 카메라 보고 {02,01,01,...} 는 배터리가 아니다", -1,
                frame(HeyCyanProtocol.CMD_CAMERA, 0x02, 0x01, 0x01, 0x55).batteryPercent());
        assertEquals("0xFD 사진 조각은 배터리가 아니다", -1,
                frame(HeyCyanProtocol.CMD_PICTURE, 0x00, 0x01, 0x00, 0x00, 0x00, 0x55).batteryPercent());
        assertEquals("payload 없는 프레임", -1,
                new HeyCyanProtocol.Frame(HeyCyanProtocol.CMD_DEVICE_NOTIFY, null).batteryPercent());
        assertEquals("빈 payload 프레임", -1,
                new HeyCyanProtocol.Frame(HeyCyanProtocol.CMD_DEVICE_NOTIFY, new byte[0]).batteryPercent());
    }

    // ---- 2. 배터리 조회 요청과 0x42 / 0x41 응답 ----

    @Test
    public void batteryRequestFrameMatchesVendorSyncBatteryBytes() {
        byte[] request = HeyCyanProtocol.batteryRequestFrame();
        assertEquals("헤더 6 + payload 2", 8, request.length);
        assertEquals(HeyCyanProtocol.BC_HEADER, request[0] & 0xFF);
        assertEquals("opcode 0x42 (벤더 SDK ACTION_GLASSES_BATTERY)", 0x42, request[1] & 0xFF);
        assertEquals("payload 길이 2", 2, HeyCyanProtocol.u16(request, 2));
        assertEquals("CRC16-MODBUS(payload)", HeyCyanProtocol.crc16(new byte[] {0x00, 0x00}),
                HeyCyanProtocol.u16(request, 4));
        assertEquals(0, request[6]);
        assertEquals(0, request[7]);

        List<HeyCyanProtocol.Frame> parsed = new HeyCyanProtocol.FrameReader().feed(request);
        assertEquals(1, parsed.size());
        assertEquals(0x42, parsed.get(0).opcode);
        assertEquals(Arrays.toString(new byte[] {0, 0}), Arrays.toString(parsed.get(0).payload));
    }

    @Test
    public void batteryResponseOpcode42ParsesPercentAndCharging() {
        HeyCyanProtocol.Frame charging = frame(HeyCyanProtocol.CMD_BATTERY, 75, 1);
        assertEquals(75, charging.batteryPercent());
        assertTrue(charging.batteryCharging());

        HeyCyanProtocol.Frame idle = frame(HeyCyanProtocol.CMD_BATTERY, 75, 0);
        assertEquals(75, idle.batteryPercent());
        assertFalse(idle.batteryCharging());

        assertEquals("범위 밖 0x42 값 무시", -1, frame(HeyCyanProtocol.CMD_BATTERY, 200, 1).batteryPercent());

        byte[] raw = HeyCyanProtocol.frame(HeyCyanProtocol.CMD_BATTERY, new byte[] {91, 1});
        List<HeyCyanProtocol.Frame> parsed = new HeyCyanProtocol.FrameReader().feed(raw);
        assertEquals(1, parsed.size());
        assertEquals(91, parsed.get(0).batteryPercent());
        assertTrue(parsed.get(0).batteryCharging());
    }

    @Test
    public void cameraType3BatteryResponseParses() {
        HeyCyanProtocol.Frame longForm = frame(HeyCyanProtocol.CMD_CAMERA, 0x02, 0x01, 0x03, 66, 1);
        assertEquals(66, longForm.batteryPercent());
        assertTrue(longForm.batteryCharging());

        HeyCyanProtocol.Frame shortForm = frame(HeyCyanProtocol.CMD_CAMERA, 0x02, 0x03, 55, 0);
        assertEquals(55, shortForm.batteryPercent());
        assertFalse(shortForm.batteryCharging());

        assertEquals("범위 밖 0x41 배터리 값 무시", -1,
                frame(HeyCyanProtocol.CMD_CAMERA, 0x02, 0x01, 0x03, 130, 1).batteryPercent());
    }

    // ---- 3. GlassesBle 캐시·리스너 ----

    @Test
    public void glassesBleCachesAndNotifiesBatteryFromNotifyChunk() {
        GlassesBle ble = GlassesBle.get(app);
        RecordingListener listener = new RecordingListener();
        ble.addListener(listener);

        assertNull("처음에는 잔량 없음", ble.lastBatteryPercent());
        assertFalse(ble.lastBatteryCharging());

        assertTrue(ble.handleBatteryNotifyChunk(notifyBytes(0x05, 85, 0)));
        idleMain();
        assertEquals(Integer.valueOf(85), ble.lastBatteryPercent());
        assertFalse(ble.lastBatteryCharging());
        assertEquals(1, listener.percents.size());
        assertEquals(Integer.valueOf(85), listener.percents.get(0));
        assertEquals(Boolean.FALSE, listener.chargings.get(0));

        assertTrue(ble.handleBatteryNotifyChunk(notifyBytes(0x05, 85, 1)));
        idleMain();
        assertEquals(Integer.valueOf(85), ble.lastBatteryPercent());
        assertTrue(ble.lastBatteryCharging());
        assertEquals("충전 여부가 바뀌면 다시 알린다", 2, listener.percents.size());
        assertEquals(Boolean.TRUE, listener.chargings.get(1));

        // 범위 밖 값은 무시하고 이전 값을 유지한다.
        assertFalse(ble.handleBatteryNotifyChunk(notifyBytes(0x05, 150, 0)));
        idleMain();
        assertEquals(Integer.valueOf(85), ble.lastBatteryPercent());
        assertTrue(ble.lastBatteryCharging());
        assertEquals("잘못된 값은 알리지 않는다", 2, listener.percents.size());

        // 같은 값이 반복되면 중복 알림하지 않는다.
        assertTrue(ble.handleBatteryNotifyChunk(notifyBytes(0x05, 85, 1)));
        idleMain();
        assertEquals(2, listener.percents.size());
    }

    @Test
    public void glassesBleParsesBatteryNotifySplitAcrossChunks() {
        GlassesBle ble = GlassesBle.get(app);
        byte[] full = notifyBytes(0x05, 64, 1);
        assertFalse("첫 조각만으로는 아직 배터리 프레임이 완성되지 않는다",
                ble.handleBatteryNotifyChunk(Arrays.copyOfRange(full, 0, 4)));
        assertTrue("나머지 조각이 이어 붙어 배터리 프레임이 완성된다",
                ble.handleBatteryNotifyChunk(Arrays.copyOfRange(full, 4, full.length)));
        idleMain();
        assertEquals(Integer.valueOf(64), ble.lastBatteryPercent());
        assertTrue(ble.lastBatteryCharging());
    }

    @Test
    public void glassesBleStandardBatteryServiceUpdatesPercentAndKeepsCharging() {
        GlassesBle ble = GlassesBle.get(app);
        RecordingListener listener = new RecordingListener();
        ble.addListener(listener);

        ble.handleBatteryNotifyChunk(notifyBytes(0x05, 80, 1));
        idleMain();
        assertTrue(ble.lastBatteryCharging());

        ble.updateBatteryFromStandardService(79);
        idleMain();
        assertEquals(Integer.valueOf(79), ble.lastBatteryPercent());
        assertTrue("표준 Battery Service 는 충전 여부를 모르므로 기존 값을 유지한다", ble.lastBatteryCharging());
        assertEquals("알림 콜백", Integer.valueOf(79), listener.percents.get(listener.percents.size() - 1));

        ble.updateBatteryFromStandardService(200);
        idleMain();
        assertEquals("범위 밖 값 무시", Integer.valueOf(79), ble.lastBatteryPercent());
    }

    @Test
    public void glassesBleClearsBatteryOnDisconnect() {
        GlassesBle ble = GlassesBle.get(app);
        RecordingListener listener = new RecordingListener();
        ble.addListener(listener);

        ble.handleBatteryNotifyChunk(notifyBytes(0x05, 85, 1));
        idleMain();
        assertEquals(Integer.valueOf(85), ble.lastBatteryPercent());

        ble.clearBattery(true);
        idleMain();
        assertNull("연결 해제 시 잔량 초기화", ble.lastBatteryPercent());
        assertFalse("연결 해제 시 충전 여부 초기화", ble.lastBatteryCharging());
        assertEquals(Integer.valueOf(-1), listener.percents.get(listener.percents.size() - 1));
        assertEquals(Boolean.FALSE, listener.chargings.get(listener.chargings.size() - 1));
    }

    @Test
    public void batteryPollIntervalIsReasonable() {
        assertTrue("주기적 배터리 조회 간격", GlassesBle.BATTERY_POLL_INTERVAL_MS >= 10_000L
                && GlassesBle.BATTERY_POLL_INTERVAL_MS <= 300_000L);
    }
}
