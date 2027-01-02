package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.os.Looper;
import android.view.View;
import android.widget.TextView;

import androidx.appcompat.widget.SwitchCompat;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

import java.io.File;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * 1.0.16 — 0x73 type 0x12 비-사진 상태 알림 제외 · 0x73 type 0x02(사진 준비)만 "대기 N장" 카운트 검증.
 *
 * <ul>
 *   <li>0x73 type 0x02(사진 준비)만 촬영 트리거. 0x12(14B, 비-사진 상태 알림)·배터리(0x05)·0x08·0x41·0xFD 와 구분</li>
 *   <li>0x12 는 진단 기록(recentNotifySummary)에만 남고 onPhotoNotify·토스트·카운트로는 절대 가지 않는다</li>
 *   <li>가드 판정: 토글 OFF · 앱 촬영 중(BUSY) · Wi-Fi 가져오기 중 · 앱 촬영 직후 3초 · 중복 알림 1.5초</li>
 *   <li>1.5초 중복 창: 3초 간격의 두 촬영(0x02)은 모두 세어진다</li>
 *   <li>0x12 payload 전체 hex 진단(최신 3개)</li>
 *   <li>MainActivity: 0x73 0x02 수신 시 pendingOriginalPhotos +1, 0x12 는 무시, 저화질 BLE 썸네일(0xFD) 자동 저장 없음</li>
 *   <li>설정 문구·진단 표시, GlassesCamera shutter-only 촬영 경로와 v1.0.13 촬영 경로 보존(소스 검사)</li>
 * </ul>
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class ShutterAutoSaveTest {

    private Application app;

    @Before
    public void setUp() throws Exception {
        app = RuntimeEnvironment.getApplication();
        resetGlassesBleSingleton();
        Prefs.setShutterAutoSave(app, true);
        Prefs.setSaveGallery(app, true);
        Prefs.setPendingOriginalPhotos(app, 0);
        Prefs.setGlasses(app, "", "");
        Prefs.setApiKey(app, "test-key");
        Prefs.setWakeWord(app, false);
        Prefs.setPhoneCamera(app, false);
        AppState.setVisible(false);
        LiveSessionService.exitKillsProcess = false;
        AppExit.finishAll();
        resetCameraBusy();
        resetLastCaptureFinishedAt();
    }

    private static void resetGlassesBleSingleton() throws Exception {
        Field shared = GlassesBle.class.getDeclaredField("shared");
        shared.setAccessible(true);
        shared.set(null, null);
    }

    private static void resetCameraBusy() throws Exception {
        Field busy = GlassesCamera.class.getDeclaredField("BUSY");
        busy.setAccessible(true);
        ((java.util.concurrent.atomic.AtomicBoolean) busy.get(null)).set(false);
    }

    private static void setCameraBusy(boolean value) throws Exception {
        Field busy = GlassesCamera.class.getDeclaredField("BUSY");
        busy.setAccessible(true);
        ((java.util.concurrent.atomic.AtomicBoolean) busy.get(null)).set(value);
    }

    private static void resetLastCaptureFinishedAt() throws Exception {
        Field field = GlassesCamera.class.getDeclaredField("lastCaptureFinishedAtMs");
        field.setAccessible(true);
        field.setLong(null, 0L);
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

    /** 0x73 type 0x02 사진 준비 알림 프레임(버스트 플래그 포함). */
    private static HeyCyanProtocol.Frame photoReady(boolean burst) {
        byte[] payload = new byte[] {0x02, 0x00, 0x00, 0x00, 0x00, (byte) (burst ? 1 : 0)};
        return new HeyCyanProtocol.Frame(HeyCyanProtocol.CMD_DEVICE_NOTIFY, payload);
    }

    /** 0x73 type 0x12 (14바이트) 비-사진 상태 알림 — 사진 촬영 트리거가 아니다(1.0.16 확정). */
    private static HeyCyanProtocol.Frame shutterButton(int seed) {
        byte[] payload = new byte[14];
        payload[0] = 0x12;
        for (int i = 1; i < payload.length; i++) {
            payload[i] = (byte) ((seed + i) & 0xFF);
        }
        return new HeyCyanProtocol.Frame(HeyCyanProtocol.CMD_DEVICE_NOTIFY, payload);
    }

    /**
     * 사용자 캡처(18:19:36=…0D03, 18:19:29=…0D01, 18:19:18=…0D03)와 같은 실제 0x12 payload.
     * 앞 13바이트가 같고 마지막 바이트만 03↔01 로 바뀐다.
     */
    private static HeyCyanProtocol.Frame status12FromCapture(int lastByte) {
        String head = "120100101002000F0F0300100D";
        byte[] payload = new byte[14];
        for (int i = 0; i < 13; i++) {
            payload[i] = (byte) Integer.parseInt(head.substring(i * 2, i * 2 + 2), 16);
        }
        payload[13] = (byte) lastByte;
        return new HeyCyanProtocol.Frame(HeyCyanProtocol.CMD_DEVICE_NOTIFY, payload);
    }

    /** BLE 알림처럼 실제 프레임 바이트로 만든다. */
    private static byte[] notifyBytes(HeyCyanProtocol.Frame frame) {
        return HeyCyanProtocol.frame(frame.opcode, frame.payload);
    }

    private static File projectFile(String relative) {
        File file = new File(relative);
        if (!file.isFile()) {
            file = new File("app/" + relative);
        }
        return file;
    }

    private static String readSource(String relative) throws Exception {
        File file = projectFile(relative);
        assertTrue("소스 파일을 찾을 수 있어야 한다: " + relative, file.isFile());
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }

    // =====================================================================
    // 1. 0x73 type 0x12(제외) · 0x02(허용) 감지
    // =====================================================================

    @Test
    public void statusType0x12IsNotAShutterTrigger() {
        HeyCyanProtocol.Frame twelve = status12FromCapture(0x03);
        assertEquals("14바이트 payload", 14, twelve.payload.length);
        assertTrue("0x73 type 0x12 상태 알림 판별(진단 전용)", twelve.isStatus12Report());
        assertFalse("1.0.16 — 0x12 는 촬영 트리거가 아니다", twelve.isShutterPhotoNotify());
        assertFalse("1.0.16 — ShutterAutoSave 도 0x12 를 거절한다", ShutterAutoSave.isShutterPhotoReady(twelve));
        assertFalse("0x12 는 셀 수 있는 알림 종류가 아니다", ShutterAutoSave.isCountableNotifyType(0x12));
        assertFalse("사진 질문 촬영 준비(0x02) 판정도 아니다", twelve.isPhotoReadyReport());
        assertEquals(0x12, twelve.notifyType());
        // 사용자 캡처의 마지막 바이트 03↔01 변형 모두 거절한다.
        assertFalse("…0D01 도 촬영이 아니다", ShutterAutoSave.isShutterPhotoReady(status12FromCapture(0x01)));
        assertTrue("…0D01 도 상태 알림 판별", status12FromCapture(0x01).isStatus12Report());
    }

    @Test
    public void photoReadyType0x02IsStillDetectedAsShutterTrigger() {
        HeyCyanProtocol.Frame ready = photoReady(false);
        assertTrue(ShutterAutoSave.isShutterPhotoReady(ready));
        assertTrue(ready.isShutterPhotoNotify());
        assertFalse("0x02 는 0x12 상태 알림이 아니다", ready.isStatus12Report());
        assertTrue("0x02 만 셀 수 있는 알림 종류", ShutterAutoSave.isCountableNotifyType(0x02));
        assertTrue(ShutterAutoSave.isShutterPhotoReady(photoReady(true)));
        assertTrue("payload 1바이트여도 0x73 type 0x02 면 사진 준비",
                ShutterAutoSave.isShutterPhotoReady(frame(HeyCyanProtocol.CMD_DEVICE_NOTIFY, 0x02)));
        assertFalse("payload 1바이트여도 0x73 type 0x12 는 거절",
                ShutterAutoSave.isShutterPhotoReady(frame(HeyCyanProtocol.CMD_DEVICE_NOTIFY, 0x12)));
    }

    @Test
    public void batteryAndOtherFramesAreNotShutterTrigger() {
        assertFalse("1.0.16 — 0x73 type 0x12 비-사진 상태 알림은 촬영이 아니다",
                ShutterAutoSave.isShutterPhotoReady(shutterButton(7)));
        assertFalse("배터리 0x73 type 0x05 는 물리 버튼 촬영이 아니다",
                ShutterAutoSave.isShutterPhotoReady(frame(HeyCyanProtocol.CMD_DEVICE_NOTIFY, 0x05, 85, 0)));
        assertFalse("Wi-Fi IP 0x73 type 0x08 도 아니다",
                ShutterAutoSave.isShutterPhotoReady(frame(HeyCyanProtocol.CMD_DEVICE_NOTIFY, 0x08, 1, 2, 3, 4)));
        assertFalse("0x41 카메라 보고는 아니다",
                ShutterAutoSave.isShutterPhotoReady(frame(HeyCyanProtocol.CMD_CAMERA, 0x02, 0x01, 0x01, 0, 0)));
        assertFalse("0xFD 사진 조각은 아니다",
                ShutterAutoSave.isShutterPhotoReady(frame(HeyCyanProtocol.CMD_PICTURE,
                        0x01, 33, 0, 0, 0, 10, 20)));
        assertFalse("null 은 아니다", ShutterAutoSave.isShutterPhotoReady(null));
    }

    // =====================================================================
    // 2. 가드 판정 — 토글 OFF · 촬영 중 · Wi-Fi 가져오기 · 3초 무시 · 1.5초 중복
    // =====================================================================

    @Test
    public void guardConstantsMatchPolicy() {
        assertEquals("1.0.15 중복 알림 무시 창 1.5초(3초 간격 촬영을 살리려고 1,500ms 이하)",
                1_500L, ShutterAutoSave.NOTIFY_DEDUPE_MS);
        assertTrue("중복 창은 1,500ms 이하로 보수적",
                ShutterAutoSave.NOTIFY_DEDUPE_MS <= 1_500L);
        assertEquals("앱 촬영 직후 무시 창 3초", 3_000L, ShutterAutoSave.SUPPRESS_AFTER_CAPTURE_MS);
        assertEquals("기존 v1.0.12 촬영 쿨다운 1,100ms 유지", 1_100L, GlassesCamera.CAPTURE_COOLDOWN_MS);
        assertTrue("촬영 직후 무시 창은 기존 쿨다운보다 길어야 한다",
                ShutterAutoSave.SUPPRESS_AFTER_CAPTURE_MS >= GlassesCamera.CAPTURE_COOLDOWN_MS);
    }

    @Test
    public void countsWhenEnabledAndNothingBlocks() {
        assertTrue("토글 켜짐 · 바쁘지 않음 · 기록 없음 → 센다",
                ShutterAutoSave.shouldCountNotify(true, false, false, 0L, 0L, 100_000L));
    }

    @Test
    public void toggleOffNeverCounts() {
        assertFalse("토글 OFF — 세지 않는다",
                ShutterAutoSave.shouldCountNotify(false, false, false, 0L, 0L, 100_000L));
        assertFalse("토글 OFF 는 기록이 있어도 마찬가지",
                ShutterAutoSave.shouldCountNotify(false, false, false, 10_000L, 20_000L, 100_000L));
    }

    @Test
    public void captureInFlightNeverCounts() {
        assertFalse("GlassesCamera.BUSY(촬영 중)에는 물리 버튼 알림을 세지 않는다",
                ShutterAutoSave.shouldCountNotify(true, true, false, 0L, 0L, 100_000L));
    }

    @Test
    public void wifiImportInFlightNeverCounts() {
        assertFalse("안경 Wi-Fi 가져오기 중에는 세지 않는다",
                ShutterAutoSave.shouldCountNotify(true, false, true, 0L, 0L, 100_000L));
    }

    @Test
    public void rightAfterAppCaptureCooldownBlocksCounting() {
        long lastCapture = 100_000L;
        assertFalse("끝난 직후", ShutterAutoSave.shouldCountNotify(true, false, false,
                lastCapture, 0L, lastCapture + 1L));
        assertFalse("기존 쿨다운 안(1,100ms 미만)",
                ShutterAutoSave.shouldCountNotify(true, false, false, lastCapture, 0L, lastCapture + 1_000L));
        assertFalse("기존 쿨다운 경계",
                ShutterAutoSave.shouldCountNotify(true, false, false, lastCapture, 0L,
                        lastCapture + GlassesCamera.CAPTURE_COOLDOWN_MS));
        assertFalse("기존 쿨다운은 지났지만 3초 무시 창 안",
                ShutterAutoSave.shouldCountNotify(true, false, false, lastCapture, 0L, lastCapture + 2_999L));
        assertTrue("3초 무시 창이 지나면 센다",
                ShutterAutoSave.shouldCountNotify(true, false, false, lastCapture, 0L, lastCapture + 3_000L));
        assertFalse("시계가 거꾸로여도 안전하게 막는다",
                ShutterAutoSave.shouldCountNotify(true, false, false, lastCapture, 0L, lastCapture - 10L));
    }

    @Test
    public void duplicateNotifyWithin1Point5SecondsIsIgnored() {
        long lastNotify = 100_000L;
        assertFalse("수신 직후의 중복 0x73",
                ShutterAutoSave.shouldCountNotify(true, false, false, 0L, lastNotify, lastNotify + 1L));
        assertFalse("창 끝 1ms 전",
                ShutterAutoSave.shouldCountNotify(true, false, false, 0L, lastNotify,
                        lastNotify + ShutterAutoSave.NOTIFY_DEDUPE_MS - 1L));
        assertTrue("1.5초가 지나면 새 촬영으로 센다",
                ShutterAutoSave.shouldCountNotify(true, false, false, 0L, lastNotify,
                        lastNotify + ShutterAutoSave.NOTIFY_DEDUPE_MS));
        assertFalse("시계가 거꾸로여도 중복으로 막는다",
                ShutterAutoSave.shouldCountNotify(true, false, false, 0L, lastNotify, lastNotify - 1L));
    }

    @Test
    public void twoShotsThreeSecondsApartAreBothCounted() {
        // 3초 간격의 두 번의 0x02 사진 준비 알림은 모두 센다.
        long first = 100_000L;
        assertTrue("첫 번째 0x02", ShutterAutoSave.shouldCountNotify(true, false, false, 0L, 0L, first));
        assertTrue("3초 뒤 두 번째 0x02 도 센다(중복 창 1.5초)",
                ShutterAutoSave.shouldCountNotify(true, false, false, 0L, first, first + 3_000L));
        assertFalse("같은 촬영의 늦은 중복(0.5초)은 막는다",
                ShutterAutoSave.shouldCountNotify(true, false, false, 0L, first, first + 500L));
    }

    @Test
    public void captureAndDedupeWindowsCombine() {
        // 앱 촬영이 끝나고 3초 뒤 첫 물리 버튼 알림을 셌다가(103,000) 곧 다시 왔다.
        assertFalse("촬영 3초 뒤라도 알림 1.5초 창 안이면 중복으로 막는다",
                ShutterAutoSave.shouldCountNotify(true, false, false, 100_000L, 103_000L, 104_000L));
        assertTrue("촬영 무시 창도, 알림 중복 창도 지나면 센다",
                ShutterAutoSave.shouldCountNotify(true, false, false, 100_000L, 103_000L, 104_500L));
    }

    // =====================================================================
    // 3. 대기 문구 · 대기 수 저장
    // =====================================================================

    @Test
    public void pendingMessageShowsCountAndImportHint() {
        assertEquals("📸 안경에 원본 저장됨 (대기 1장 · \"사진 가져와\"로 받기)",
                ShutterAutoSave.pendingMessage(1));
        assertEquals("📸 안경에 원본 저장됨 (대기 3장 · \"사진 가져와\"로 받기)",
                ShutterAutoSave.pendingMessage(3));
        assertEquals("0 이하는 1장으로 보여 준다",
                "📸 안경에 원본 저장됨 (대기 1장 · \"사진 가져와\"로 받기)",
                ShutterAutoSave.pendingMessage(0));
    }

    @Test
    public void pendingOriginalPhotosPrefCountsAndResets() {
        assertEquals("기본 0장", 0, Prefs.pendingOriginalPhotos(app));
        assertEquals("+1 → 1", 1, Prefs.addPendingOriginalPhoto(app));
        assertEquals("+1 → 2", 2, Prefs.addPendingOriginalPhoto(app));
        assertEquals(2, Prefs.pendingOriginalPhotos(app));
        Prefs.setPendingOriginalPhotos(app, 0);
        assertEquals("가져오기 성공 뒤 0장", 0, Prefs.pendingOriginalPhotos(app));
        Prefs.setPendingOriginalPhotos(app, -5);
        assertEquals("음수는 0으로 보정", 0, Prefs.pendingOriginalPhotos(app));
    }

    @Test
    public void prefShutterAutoSaveDefaultsOnAndIsIndependentFromPendingCount() {
        assertTrue("기본값 ON", Prefs.shutterAutoSave(app));
        Prefs.setShutterAutoSave(app, false);
        assertFalse("끄면 꺼진 값이 남는다", Prefs.shutterAutoSave(app));
        assertTrue("찍은 사진 갤러리 저장 설정과 별개", Prefs.saveGallery(app));
        Prefs.setShutterAutoSave(app, true);
        assertTrue(Prefs.shutterAutoSave(app));
    }

    // =====================================================================
    // 4. 설정 문구 · 진단 표시
    // =====================================================================

    @Test
    public void settingsShutterAutoSaveSwitchAndNoteDescribeNewBehaviour() {
        SettingsActivity activity = Robolectric.buildActivity(SettingsActivity.class).setup().get();
        SwitchCompat toggle = activity.findViewById(R.id.shutterAutoSaveSwitch);
        assertNotNull("물리 버튼 자동 저장 스위치", toggle);
        assertEquals("물리 버튼 자동 저장 (안경에 원본 저장)", toggle.getText().toString());
        assertTrue("기본값 켜짐", toggle.isChecked());

        TextView note = activity.findViewById(R.id.shutterAutoSaveNote);
        assertNotNull("진단 글 뷰", note);
        String text = note.getText().toString();
        assertTrue("저화질 썸네일 미저장 안내", text.contains("저화질 썸네일"));
        assertTrue("대기 N장 카운트 안내", text.contains("대기 N장"));
        assertTrue("사진 가져와 안내", text.contains("사진 가져와"));
        assertTrue("진단 안내 문구", text.contains(activity.getString(R.string.settings_shutter_diag_prefix)));

        toggle.setChecked(false);
        activity.findViewById(R.id.saveButton).performClick();
        assertFalse("저장하면 꺼진 값이 남는다", Prefs.shutterAutoSave(app));
    }

    @Test
    public void settingsShowsStoredOffValue() {
        Prefs.setShutterAutoSave(app, false);
        SettingsActivity activity = Robolectric.buildActivity(SettingsActivity.class).setup().get();
        SwitchCompat toggle = activity.findViewById(R.id.shutterAutoSaveSwitch);
        assertFalse("저장된 꺼짐 값을 보여 준다", toggle.isChecked());
    }

    @Test
    public void settingsNoteShowsShutterType0x12FullHexDiagnostics() {
        GlassesBle ble = GlassesBle.get(app);
        HeyCyanProtocol.Frame twelve = shutterButton(0x10);
        ble.handleBatteryNotifyChunk(notifyBytes(twelve));
        SettingsActivity activity = Robolectric.buildActivity(SettingsActivity.class).setup().get();
        TextView note = activity.findViewById(R.id.shutterAutoSaveNote);
        String text = note.getText().toString();
        assertTrue("최근 0x73 type 0x12(14B) 기록", text.contains("0x12(14B)"));
        assertTrue("0x12 payload 전체 hex", text.contains(GlassesBle.fullHex(twelve.payload)));
        assertTrue("hex 꼬리표", text.contains(GlassesBle.SHUTTER_HEX_PREFIX));
    }

    // =====================================================================
    // 5. GlassesBle — PhotoReadyListener 전달과 0x12 hex 진단
    // =====================================================================

    private static final class RecordingPhotoReady implements GlassesBle.PhotoReadyListener {
        final List<Boolean> bursts = new ArrayList<>();
        final List<Integer> types = new ArrayList<>();
        final List<byte[]> payloads = new ArrayList<>();

        @Override
        public void onPhotoReady(boolean burstMode) {
            bursts.add(burstMode);
        }

        @Override
        public void onPhotoNotify(int notifyType, boolean burstMode, byte[] payload) {
            types.add(notifyType);
            bursts.add(burstMode);
            payloads.add(payload);
        }
    }

    @Test
    public void glassesBleDispatchesOnlyType0x02AndNeverType0x12() {
        GlassesBle ble = GlassesBle.get(app);
        RecordingPhotoReady listener = new RecordingPhotoReady();
        ble.setPhotoReadyListener(listener);

        HeyCyanProtocol.Frame twelve = status12FromCapture(0x03);
        ble.handleBatteryNotifyChunk(notifyBytes(twelve));
        idleMain();
        assertTrue("1.0.16 — 0x12 는 onPhotoReady/onPhotoNotify 로 전달되지 않는다",
                listener.types.isEmpty());

        ble.handleBatteryNotifyChunk(notifyBytes(status12FromCapture(0x01)));
        idleMain();
        assertTrue("마지막 바이트만 바뀐 0x12 도 전달하지 않는다", listener.types.isEmpty());

        ble.handleBatteryNotifyChunk(notifyBytes(photoReady(true)));
        idleMain();

        assertEquals("0x02 만 전달", 1, listener.types.size());
        assertEquals(0x02, (int) listener.types.get(0));
        assertEquals("0x02 payload 를 그대로 전달", 6, listener.payloads.get(0).length);
        assertTrue("0x02 버스트 플래그 그대로", listener.bursts.get(0));

        String summary = ble.recentNotifySummary();
        assertTrue("0x12 는 진단 기록에만 남는다", summary.contains("0x12(14B)"));
        assertTrue("0x12 payload 전체 hex 진단", summary.contains(GlassesBle.fullHex(twelve.payload)));
    }

    @Test
    public void glassesBleDoesNotDispatchWhileCaptureConsumesNotifications() {
        GlassesBle ble = GlassesBle.get(app);
        RecordingPhotoReady listener = new RecordingPhotoReady();
        ble.setPhotoReadyListener(listener);
        // 사진 질문 촬영(NotifyListener)이 이 알림을 직접 소비하는 중이라고 가정한다.
        ble.setNotifyListener(new GlassesBle.NotifyListener() {
            @Override
            public void onNotify(byte[] value) {
            }
        });

        ble.handleBatteryNotifyChunk(notifyBytes(photoReady(false)));
        idleMain();
        assertTrue("촬영 중에는 세지 않는다", listener.types.isEmpty());

        ble.setNotifyListener(null);
        ble.handleBatteryNotifyChunk(notifyBytes(photoReady(false)));
        idleMain();
        assertEquals("촬영이 끝나면 다시 전달", 1, listener.types.size());
        assertEquals(0x02, (int) listener.types.get(0));
    }

    @Test
    public void glassesBleBatteryNotifyDoesNotTriggerShutterAndIsExcludedFromDiagnostics() {
        GlassesBle ble = GlassesBle.get(app);
        RecordingPhotoReady listener = new RecordingPhotoReady();
        ble.setPhotoReadyListener(listener);

        ble.handleBatteryNotifyChunk(notifyBytes(frame(HeyCyanProtocol.CMD_DEVICE_NOTIFY, 0x05, 85, 0)));
        idleMain();
        assertTrue("배터리 알림은 물리 버튼 촬영이 아니다", listener.types.isEmpty());
        assertEquals(85, (int) ble.lastBatteryPercent());
        String summary = ble.recentNotifySummary();
        assertEquals("배터리(0x73 type 5)는 진단 목록에 넣지 않는다",
                "0x73 비배터리=없음 · 최근 0x41=없음", summary);
        assertFalse("0x12 가 없으면 hex 꼬리표도 없다", summary.contains(GlassesBle.SHUTTER_HEX_PREFIX));
    }

    @Test
    public void recentNotifySummaryRecordsType0x12HexLatestThree() {
        GlassesBle ble = GlassesBle.get(app);
        assertEquals("기록 전", "0x73 비배터리=없음 · 최근 0x41=없음", ble.recentNotifySummary());

        HeyCyanProtocol.Frame first = shutterButton(0x01);
        HeyCyanProtocol.Frame second = shutterButton(0x11);
        HeyCyanProtocol.Frame third = shutterButton(0x21);
        HeyCyanProtocol.Frame fourth = shutterButton(0x31);
        ble.handleBatteryNotifyChunk(notifyBytes(first));
        ble.handleBatteryNotifyChunk(notifyBytes(second));
        ble.handleBatteryNotifyChunk(notifyBytes(third));
        ble.handleBatteryNotifyChunk(notifyBytes(fourth));
        ble.handleBatteryNotifyChunk(notifyBytes(
                frame(HeyCyanProtocol.CMD_CAMERA, 0x02, 0x01, 0x01, 0x00, 0x06)));

        String summary = ble.recentNotifySummary();
        assertTrue(summary.contains("0x12(14B)"));
        assertTrue("최근 0x41 카메라 보고", summary.contains("최근 0x41=0201010006"));
        assertTrue("0x12 payload 꼬리표", summary.contains(GlassesBle.SHUTTER_HEX_PREFIX));
        assertTrue("최신 0x12 전체 hex", summary.contains(GlassesBle.fullHex(fourth.payload)));
        assertTrue(summary.contains(GlassesBle.fullHex(third.payload)));
        assertTrue(summary.contains(GlassesBle.fullHex(second.payload)));
        assertFalse("최신 3개만 — 네 번째로 오래된 hex 는 밀려난다",
                summary.contains(GlassesBle.fullHex(first.payload)));
        int hexAt = summary.indexOf(GlassesBle.SHUTTER_HEX_PREFIX);
        assertTrue("최신이 앞에 온다",
                summary.indexOf(GlassesBle.fullHex(fourth.payload), hexAt)
                        < summary.indexOf(GlassesBle.fullHex(third.payload), hexAt));

        // 최근 알림 목록은 5개까지 그대로 남는다.
        for (int type = 0x03; type <= 0x09; type++) {
            ble.handleBatteryNotifyChunk(notifyBytes(frame(HeyCyanProtocol.CMD_DEVICE_NOTIFY, type, 1)));
        }
        String capped = ble.recentNotifySummary();
        assertTrue(capped.contains("0x09(2B)"));
        assertFalse("가장 오래된 0x73 기록은 밀려난다", capped.contains("0x02(6B)"));
        assertTrue("0x12 hex 목록은 마지막 0x12 3개 그대로", capped.contains(GlassesBle.fullHex(fourth.payload)));
    }

    @Test
    public void fullHexFormatsPayloadWithoutSpaces() {
        assertEquals("12A1FF00", GlassesBle.fullHex(new byte[] {0x12, (byte) 0xA1, (byte) 0xFF, 0x00}));
        assertEquals("(없음)", GlassesBle.fullHex(new byte[0]));
        assertEquals("(없음)", GlassesBle.fullHex(null));
    }

    // =====================================================================
    // 6. MainActivity — 0x73 수신 시 대기 수 +1 (저화질 썸네일 저장 안 함)
    // =====================================================================

    private static long lastShutterAutoSaveAt(MainActivity activity) throws Exception {
        Field field = MainActivity.class.getDeclaredField("lastShutterAutoSaveAtMs");
        field.setAccessible(true);
        return field.getLong(activity);
    }

    @Test
    public void mainActivityNeverCountsType0x12StatusIntoPendingOriginalPhotos() throws Exception {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        GlassesBle ble = GlassesBle.get(app);

        // 사용자 캡처와 같은 0x12 연속(마지막 바이트만 03↔01) — 주기적으로 와도 세지 않는다.
        ble.handleBatteryNotifyChunk(notifyBytes(status12FromCapture(0x03)));
        idleMain();
        ble.handleBatteryNotifyChunk(notifyBytes(status12FromCapture(0x01)));
        idleMain();
        ble.handleBatteryNotifyChunk(notifyBytes(status12FromCapture(0x03)));
        idleMain();

        assertEquals("0x12 는 아무리 와도 대기 0장", 0, Prefs.pendingOriginalPhotos(app));
        assertEquals("수신 시각도 기록하지 않는다", 0L, lastShutterAutoSaveAt(activity));
        TextView stage = activity.findViewById(R.id.photoStageText);
        assertFalse("대기 안내 문구가 뜨지 않는다",
                stage.getVisibility() == View.VISIBLE
                        && ShutterAutoSave.pendingMessage(1).equals(stage.getText().toString()));
        assertFalse("저화질 BLE 썸네일 다운로드를 시작하지 않는다", GlassesCamera.isBusy());
        String summary = ble.recentNotifySummary();
        assertTrue("진단에는 0x12 가 남는다", summary.contains("0x12(14B)"));
        assertTrue("0x12 payload hex 도 남는다",
                summary.contains(GlassesBle.fullHex(status12FromCapture(0x03).payload)));
    }

    @Test
    public void status0x12DoesNotBlockFollowingPhotoReady0x02() throws Exception {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        GlassesBle ble = GlassesBle.get(app);

        ble.handleBatteryNotifyChunk(notifyBytes(status12FromCapture(0x03)));
        idleMain();
        ble.handleBatteryNotifyChunk(notifyBytes(photoReady(false)));
        idleMain();

        assertEquals("0x12 뒤 바로 온 0x02 는 1장으로 센다", 1, Prefs.pendingOriginalPhotos(app));
        assertTrue("0x02 수신 시각 기록", lastShutterAutoSaveAt(activity) > 0L);
        TextView stage = activity.findViewById(R.id.photoStageText);
        assertEquals(ShutterAutoSave.pendingMessage(1), stage.getText().toString());
        assertEquals("상태 줄 표시", View.VISIBLE, stage.getVisibility());
        assertFalse("저화질 BLE 썸네일 다운로드를 시작하지 않는다", GlassesCamera.isBusy());
    }

    @Test
    public void mainActivityCountsType0x02PhotoReadyToo() throws Exception {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        GlassesBle ble = GlassesBle.get(app);
        ble.handleBatteryNotifyChunk(notifyBytes(photoReady(true)));
        idleMain();
        assertEquals("0x02 사진 준비도 대기 1장", 1, Prefs.pendingOriginalPhotos(app));
        assertTrue(lastShutterAutoSaveAt(activity) > 0L);
    }

    @Test
    public void mainActivityIgnoresShutterNotifyWhenToggleOff() throws Exception {
        Prefs.setShutterAutoSave(app, false);
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        GlassesBle ble = GlassesBle.get(app);

        ble.handleBatteryNotifyChunk(notifyBytes(photoReady(false)));
        idleMain();

        assertEquals("토글 OFF 면 세지 않는다", 0, Prefs.pendingOriginalPhotos(app));
        assertEquals("수신 시각도 기록하지 않는다", 0L, lastShutterAutoSaveAt(activity));
        ble.handleBatteryNotifyChunk(notifyBytes(status12FromCapture(0x01)));
        idleMain();
        assertTrue("진단에는 0x12 가 남는다", ble.recentNotifySummary().contains("0x12(14B)"));
    }

    @Test
    public void mainActivityIgnoresShutterNotifyWhileCameraBusyOrImporting() throws Exception {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        GlassesBle ble = GlassesBle.get(app);

        setCameraBusy(true);
        try {
            ble.handleBatteryNotifyChunk(notifyBytes(photoReady(false)));
            idleMain();
            assertEquals("촬영 중에는 세지 않는다", 0, Prefs.pendingOriginalPhotos(app));
            assertEquals(0L, lastShutterAutoSaveAt(activity));
        } finally {
            resetCameraBusy();
        }

        // 안경 Wi-Fi 가져오기 중에도 세지 않는다.
        Field busyField = GlassesWifiImporter.class.getDeclaredField("BUSY");
        busyField.setAccessible(true);
        ((java.util.concurrent.atomic.AtomicBoolean) busyField.get(null)).set(true);
        try {
            ble.handleBatteryNotifyChunk(notifyBytes(photoReady(false)));
            idleMain();
            assertEquals("Wi-Fi 가져오기 중에는 세지 않는다", 0, Prefs.pendingOriginalPhotos(app));
        } finally {
            ((java.util.concurrent.atomic.AtomicBoolean) busyField.get(null)).set(false);
        }
    }

    @Test
    public void mainActivityIgnoresLateShutterNotifyRightAfterAppCapture() throws Exception {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        GlassesBle ble = GlassesBle.get(app);
        Field field = GlassesCamera.class.getDeclaredField("lastCaptureFinishedAtMs");
        field.setAccessible(true);
        // 방금(0.5초 전) 앱 촬영이 끝난 상태 — 시험 시계가 음수로 가지 않게 지금보다 500ms 뒤로 둔다
        // (now - lastCapture = -500ms < 3,000ms 이라 방어적으로 막힌다).
        field.setLong(null, android.os.SystemClock.elapsedRealtime() + 500L);
        try {
            ble.handleBatteryNotifyChunk(notifyBytes(photoReady(false)));
            idleMain();
            assertEquals("앱 촬영 직후 3초 안의 0x02 는 세지 않는다", 0, Prefs.pendingOriginalPhotos(app));
            assertEquals("수신 시각도 기록하지 않는다", 0L, lastShutterAutoSaveAt(activity));
        } finally {
            resetLastCaptureFinishedAt();
        }
    }

    // =====================================================================
    // 7. 배선 확인(소스 검사) — v1.0.15 정책 · v1.0.13 촬영 경로 보존
    // =====================================================================

    @Test
    public void mainActivityCountsPendingOnlyAndNeverSavesBleThumbnail() throws Exception {
        String source = readSource("src/main/java/com/kangseongsig/w630t/MainActivity.java");
        assertTrue("사진 알림 리스너 등록", source.contains("glassesBle.setPhotoReadyListener(shutterPhotoReadyListener);"));
        assertTrue("종료 시 리스너 해제", source.contains("glassesBle.setPhotoReadyListener(null);"));
        assertTrue("0x73 종류·payload 를 받는 onPhotoNotify 구현",
                source.contains("public void onPhotoNotify(final int notifyType, final boolean burstMode,"));
        assertTrue("가드 판정에 ShutterAutoSave.shouldCountNotify 사용",
                source.contains("ShutterAutoSave.shouldCountNotify(enabled, cameraBusy, wifiBusy,"));
        assertTrue("가드에 GlassesCamera.isBusy·마지막 촬영 시각·알림 시각 전달",
                source.contains("boolean cameraBusy = GlassesCamera.isBusy();")
                        && source.contains("long lastCaptureAt = GlassesCamera.lastCaptureFinishedAt();")
                        && source.contains("lastCaptureAt, lastShutterAutoSaveAtMs, now);"));
        assertTrue("대기 수 +1", source.contains("int pending = Prefs.addPendingOriginalPhoto(this);"));
        assertTrue("대기 안내 문구", source.contains("ShutterAutoSave.pendingMessage(pending);"));
        assertTrue("토스트·상태 줄에 가볍게 표시",
                source.contains("Toast.makeText(MainActivity.this, message, Toast.LENGTH_SHORT).show();")
                        && source.contains("photoStageText.setVisibility(View.VISIBLE);"));

        int listenerAt = source.indexOf("private final GlassesBle.PhotoReadyListener shutterPhotoReadyListener");
        int listenerEnd = source.indexOf("private void refreshGlassesLine()", listenerAt);
        assertTrue(listenerAt >= 0 && listenerEnd > listenerAt);
        String block = source.substring(listenerAt, listenerEnd);
        assertFalse("1.0.15 — 물리 버튼 경로에서 BLE 0xFD 썸네일을 가져오지 않는다",
                block.contains("importShutterPhoto"));
        assertFalse("1.0.15 — 물리 버튼 경로에서 갤러리에 저장하지 않는다", block.contains("GallerySaver"));
        assertFalse(block.contains("createScaledBitmap"));
        assertFalse("1.0.14 자동 저장용 진행/콜백이 남아 있지 않다", block.contains("shutterCallback"));
    }

    @Test
    public void glassesBleDetectsType0x12AndSummarisesHex() throws Exception {
        String source = readSource("src/main/java/com/kangseongsig/w630t/GlassesBle.java");
        assertTrue("1.0.15 — PhotoReadyListener 에 onPhotoNotify 기본 메서드",
                source.contains("default void onPhotoNotify(int notifyType, boolean burstMode, byte[] payload)"));
        assertTrue("0x02(사진 준비)만 셔터 알림으로 전달", source.contains("if (frame.isShutterPhotoNotify()) {"));
        assertTrue("1.0.16 — 0x02 가 아니면 리스너로 보내지 않는다(이중 방어)",
                source.contains("if (notifyType != HeyCyanProtocol.NOTIFY_PHOTO_READY) {"));
        assertTrue("0x12 payload 전체 hex 기록(진단 전용)", source.contains("recentShutterPayloadHex"));
        assertTrue("최신 3개까지", source.contains("SHUTTER_HEX_MAX = 3"));

        String protocol = readSource("src/main/java/com/kangseongsig/w630t/HeyCyanProtocol.java");
        assertTrue("0x73 type 0x12 상수는 상태 알림 이름", protocol.contains("NOTIFY_STATUS_12 = 0x12"));
        assertFalse("1.0.16 — NOTIFY_SHUTTER_BUTTON 상수명 제거", protocol.contains("NOTIFY_SHUTTER_BUTTON"));
        assertTrue("0x12 판별 메서드", protocol.contains("public boolean isStatus12Report()"));
        assertTrue("0x02 만 사진 촬영 알림으로 판별",
                protocol.contains("public boolean isShutterPhotoNotify() {\n            return isPhotoReadyReport();"));
        assertFalse("isShutterPhotoNotify 가 0x12 를 더하지 않는다",
                protocol.contains("isPhotoReadyReport() || isStatus12Report()"));
        assertTrue("사진 질문 준비 판정은 0x02 그대로",
                protocol.contains("(payload[0] & 0xFF) == NOTIFY_PHOTO_READY;"));

        String autoSave = readSource("src/main/java/com/kangseongsig/w630t/ShutterAutoSave.java");
        assertTrue("1.0.16 — 0x02 만 셀 수 있는 종류로 허용",
                autoSave.contains("static boolean isCountableNotifyType(int notifyType) {\n"
                        + "        return notifyType == HeyCyanProtocol.NOTIFY_PHOTO_READY;"));
        String main = readSource("src/main/java/com/kangseongsig/w630t/MainActivity.java");
        assertTrue("1.0.16 — MainActivity 도 0x02 가 아니면 거절",
                main.contains("if (!ShutterAutoSave.isCountableNotifyType(notifyType)) {"));
    }

    @Test
    public void glassesCameraShutterOnlySendsShutterWithoutDownloadingThumbnail() throws Exception {
        String source = readSource("src/main/java/com/kangseongsig/w630t/GlassesCamera.java");
        assertTrue("captureToGlassesMemory 공개 메서드",
                source.contains("public static boolean captureToGlassesMemory(final Context context, final int quality,"));
        assertTrue("v1.0.14 물리 버튼 썸네일 수신 경로 제거",
                !source.contains("importShutterPhoto") && !source.contains("runShutterImport"));

        int runAt = source.indexOf("boolean runCaptureOnly() throws Exception {");
        int runEnd = source.indexOf("private boolean shootOnly() throws Exception {", runAt);
        assertTrue("runCaptureOnly 메서드", runAt >= 0 && runEnd > runAt);
        String runBlock = source.substring(runAt, runEnd);
        assertTrue("v1.0.13 깨끗한 연결 재사용(FreshGattState)", runBlock.contains("FRESH_GATT.needsFreshGatt()"));
        assertTrue("GATT 닫기·화질 기억 리셋·650ms 안정화",
                runBlock.contains("ble.closeGatt();") && runBlock.contains("resetAppliedQuality();")
                        && runBlock.contains("Thread.sleep(FRESH_GATT_SETTLE_MS);"));
        assertTrue("CaptureRetry 재사용", runBlock.contains("new CaptureRetry().execute("));
        assertTrue("재연결 훅에서 다시 끊고 새로 연결", runBlock.contains("ble.closeGatt();"));
        assertTrue("종료 시 notifyListener 해제", runBlock.contains("ble.setNotifyListener(null);"));
        assertTrue("종료 시각 기록", runBlock.contains("lastCaptureFinishedAtMs = SystemClock.elapsedRealtime();"));
        assertTrue("다음 앱 촬영은 새 연결로", runBlock.contains("FRESH_GATT.markCaptured();"));
        assertFalse("0xFD 다운로드를 하지 않는다", runBlock.contains("download("));
        assertFalse("사진 조각 요청(0xFD)을 하지 않는다", runBlock.contains("pictureRequestFrame"));
        assertFalse("사진 조각 요청(버스트)도 하지 않는다", runBlock.contains("requestAllPictureBurstFrame"));

        int shootAt = source.indexOf("private boolean shootOnly() throws Exception {");
        int shootEnd = source.indexOf("private int requestWindow(", shootAt);
        assertTrue("shootOnly 메서드", shootAt >= 0 && shootEnd > shootAt);
        String shootBlock = source.substring(shootAt, shootEnd);
        assertTrue("화질 명령(기존 QualityState 규칙)", shootBlock.contains("HeyCyanProtocol.photoQualityFrame(quality)"));
        assertTrue("0x41 셔터 명령", shootBlock.contains("ble.write(HeyCyanProtocol.shutterFrame());"));
        assertTrue("0x73/0xFD 신호 뒤 다운로드 없이 끝냄", shootBlock.contains("return true;"));
        assertFalse("1.0.16 — 0x12 는 촬영 성공 신호로 쓰지 않는다",
                shootBlock.contains("isShutterButtonPhotoReport"));
        assertTrue("1.0.16 — 0x12 는 상태 알림으로 보고 계속 기다린다",
                shootBlock.contains("frame.isStatus12Report()")
                        && shootBlock.contains("ignoring 0x73 type 0x12 status notify"));
        assertFalse("사진 조각을 요청하지 않는다", shootBlock.contains("pictureRequestFrame"));
        assertFalse("재인코딩·리사이징 없음",
                shootBlock.contains(".compress(") || shootBlock.contains("createScaledBitmap"));
    }

    @Test
    public void v1013CaptureFlowForPhotoQuestionsIsPreserved() throws Exception {
        assertEquals("CaptureRetry 최대 2회 시도 유지", 2, GlassesCamera.CaptureRetry.MAX_ATTEMPTS);
        assertEquals("재시도 최대 1회 유지", 1, GlassesCamera.CaptureRetry.MAX_RETRIES);
        assertEquals("새 연결 안정화 650ms 유지", 650L, GlassesCamera.FRESH_GATT_SETTLE_MS);

        String source = readSource("src/main/java/com/kangseongsig/w630t/GlassesCamera.java");
        int runAt = source.indexOf("byte[] run() throws Exception {");
        int retryAt = source.indexOf("return new CaptureRetry().execute(", runAt);
        assertTrue("v1.0.13 촬영 경로(run)의 FreshGatt → CaptureRetry 순서 유지", runAt >= 0 && retryAt > runAt);
        int freshAt = source.indexOf("if (FRESH_GATT.needsFreshGatt()) {", runAt);
        assertTrue("run() 안 FreshGatt 재연결 유지", freshAt > runAt && freshAt < retryAt);
        assertTrue("사진 질문 촬영 download() 에서 0xFD 조각 수신 그대로",
                source.contains("nextToRequest = requestWindow(assembler, highest, nextToRequest);"));

        String photoAsk = readSource("src/main/java/com/kangseongsig/w630t/PhotoAsk.java");
        assertTrue("AI 사진 질문 [찍어서 물어보기] 는 GlassesCamera.capture 그대로",
                photoAsk.contains("GlassesCamera.capture(app, Prefs.photoQuality(app),"));
    }

    @Test
    public void activitySettingsXmlHasShutterAutoSaveSwitch() throws Exception {
        String layout = readSource("src/main/res/layout/activity_settings.xml");
        assertTrue(layout.contains("android:id=\"@+id/shutterAutoSaveSwitch\""));
        assertTrue(layout.contains("android:id=\"@+id/shutterAutoSaveNote\""));
        String strings = readSource("src/main/res/values/strings.xml");
        assertTrue(strings.contains("settings_shutter_auto_save"));
    }
}
