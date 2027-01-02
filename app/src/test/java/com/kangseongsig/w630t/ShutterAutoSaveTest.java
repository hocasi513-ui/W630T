package com.kangseongsig.w630t;

import static org.junit.Assert.assertArrayEquals;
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
 * 1.0.14 — 물리 버튼 자동 저장(0x73 type 0x02 → 0xFD 수신 → Pictures/AirVoiceAI) 검증.
 *
 * <ul>
 *   <li>0x73 type 0x02(사진 준비) 감지 · 배터리(0x05)·0x41·다른 0x73 과 구분</li>
 *   <li>가드 판정: 토글 OFF · AI 사진 질문 촬영 중(BUSY) · Wi-Fi 가져오기 중 · 촬영 직후 쿨다운(3초) ·
 *       중복 0x73 무시 창(5초)</li>
 *   <li>재압축 없는 원본 바이트 저장 판정(bytesToStore·isOriginalBytes)과 저장 결과 문구
 *       (파일명·KB·해상도 W×H·재압축 없음·원본급/중간 화질/썸네일급)</li>
 *   <li>설정 토글 기본 켜짐·저장(기본값 ON/OFF 동작)과 진단 문구</li>
 *   <li>GlassesBle PhotoReadyListener 전달(촬영 중 NotifyListener 가 소비 중이면 전달 안 함)과 진단 기록</li>
 *   <li>MainActivity·GlassesCamera·SettingsActivity 배선(소스 검사)과 v1.0.13 촬영 경로 보존</li>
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
        Prefs.setGlasses(app, "", "");
        Prefs.setApiKey(app, "test-key");
        Prefs.setWakeWord(app, false);
        Prefs.setPhoneCamera(app, false);
        AppState.setVisible(false);
        LiveSessionService.exitKillsProcess = false;
        AppExit.finishAll();
        resetCameraBusy();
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
    // 1. 0x73 type 0x02(사진 준비) 감지
    // =====================================================================

    @Test
    public void photoReadyFrameIsDetectedAsShutterTrigger() {
        assertTrue(ShutterAutoSave.isShutterPhotoReady(photoReady(false)));
        assertTrue(ShutterAutoSave.isShutterPhotoReady(photoReady(true)));
        assertTrue("payload 1바이트여도 0x73 type 0x02 면 사진 준비",
                ShutterAutoSave.isShutterPhotoReady(frame(HeyCyanProtocol.CMD_DEVICE_NOTIFY, 0x02)));
    }

    @Test
    public void batteryAndOtherFramesAreNotShutterTrigger() {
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
    // 2. 가드 판정 — 토글 OFF · 촬영 중 · 쿨다운 · 중복 방지
    // =====================================================================

    @Test
    public void guardConstantsMatchPolicy() {
        assertEquals("중복 0x73 무시 창 5초", 5_000L, ShutterAutoSave.DEBOUNCE_MS);
        assertEquals("앱 촬영 직후 무시 창 3초", 3_000L, ShutterAutoSave.SUPPRESS_AFTER_CAPTURE_MS);
        assertEquals("기존 v1.0.12 촬영 쿨다운 1,100ms 유지", 1_100L, GlassesCamera.CAPTURE_COOLDOWN_MS);
        assertTrue("촬영 직후 무시 창은 기존 쿨다운보다 길어야 한다",
                ShutterAutoSave.SUPPRESS_AFTER_CAPTURE_MS >= GlassesCamera.CAPTURE_COOLDOWN_MS);
    }

    @Test
    public void startsWhenEnabledAndNothingBlocks() {
        assertTrue("토글 켜짐 · 바쁘지 않음 · 기록 없음 → 시작",
                ShutterAutoSave.shouldStart(true, false, false, 0L, 0L, 100_000L));
    }

    @Test
    public void toggleOffNeverStarts() {
        assertFalse("토글 OFF — 아무 일도 하지 않는다",
                ShutterAutoSave.shouldStart(false, false, false, 0L, 0L, 100_000L));
        assertFalse("토글 OFF 는 기록이 있어도 마찬가지",
                ShutterAutoSave.shouldStart(false, false, false, 10_000L, 20_000L, 100_000L));
    }

    @Test
    public void aiPhotoQuestionCaptureInFlightNeverStarts() {
        assertFalse("GlassesCamera.BUSY(AI 사진 질문·자동 저장 수신 중)에는 가로채지 않는다",
                ShutterAutoSave.shouldStart(true, true, false, 0L, 0L, 100_000L));
    }

    @Test
    public void wifiImportInFlightNeverStarts() {
        assertFalse("안경 Wi-Fi 가져오기 중에는 가로채지 않는다",
                ShutterAutoSave.shouldStart(true, false, true, 0L, 0L, 100_000L));
    }

    @Test
    public void rightAfterAppCaptureCooldownBlocksShutterAutoSave() {
        long lastCapture = 100_000L;
        assertFalse("끝난 직후", ShutterAutoSave.shouldStart(true, false, false,
                lastCapture, 0L, lastCapture + 1L));
        assertFalse("기존 쿨다운 안(1,100ms 미만)",
                ShutterAutoSave.shouldStart(true, false, false, lastCapture, 0L, lastCapture + 1_000L));
        assertFalse("기존 쿨다운 경계",
                ShutterAutoSave.shouldStart(true, false, false, lastCapture, 0L,
                        lastCapture + GlassesCamera.CAPTURE_COOLDOWN_MS));
        assertFalse("기존 쿨다운은 지났지만 3초 무시 창 안",
                ShutterAutoSave.shouldStart(true, false, false, lastCapture, 0L, lastCapture + 2_999L));
        assertTrue("3초 무시 창이 지나면 시작",
                ShutterAutoSave.shouldStart(true, false, false, lastCapture, 0L, lastCapture + 3_000L));
        assertFalse("시계가 거꾸로여도 안전하게 막는다",
                ShutterAutoSave.shouldStart(true, false, false, lastCapture, 0L, lastCapture - 10L));
    }

    @Test
    public void duplicateZero73WithinDebounceWindowIsIgnored() {
        long lastAuto = 100_000L;
        assertFalse("자동 저장 시작 직후의 중복 0x73",
                ShutterAutoSave.shouldStart(true, false, false, 0L, lastAuto, lastAuto + 1L));
        assertFalse("창 끝 1ms 전",
                ShutterAutoSave.shouldStart(true, false, false, 0L, lastAuto,
                        lastAuto + ShutterAutoSave.DEBOUNCE_MS - 1L));
        assertTrue("5초가 지나면 새 물리 버튼 촬영으로 본다",
                ShutterAutoSave.shouldStart(true, false, false, 0L, lastAuto,
                        lastAuto + ShutterAutoSave.DEBOUNCE_MS));
        assertFalse("시계가 거꾸로여도 중복으로 막는다",
                ShutterAutoSave.shouldStart(true, false, false, 0L, lastAuto, lastAuto - 1L));
    }

    @Test
    public void captureAndDebounceWindowsCombine() {
        // 촬영이 끝나고 3초 뒤 첫 물리 버튼 자동 저장이 시작됐다가(103,000) 곧 끝났다.
        assertFalse("촬영 3초 뒤라도 자동 저장 5초 창 안이면 중복으로 막는다",
                ShutterAutoSave.shouldStart(true, false, false, 100_000L, 103_000L, 105_000L));
        assertTrue("촬영 무시 창도, 자동 저장 중복 창도 지나면 시작",
                ShutterAutoSave.shouldStart(true, false, false, 100_000L, 103_000L, 108_000L));
    }

    // =====================================================================
    // 3. 재압축 없는 원본 바이트 저장 판정
    // =====================================================================

    @Test
    public void bytesToStoreKeepsJpegBytesExactlyWithoutReencoding() {
        // 패딩 없는 JPEG 은 바이트가 하나도 바뀌지 않는다(재인코딩 아님).
        byte[] received = new byte[] {(byte) 0xFF, (byte) 0xD8, 0x11, 0x22, 0x33,
                (byte) 0xFF, (byte) 0xD9};
        byte[] stored = ShutterAutoSave.bytesToStore(received);
        assertArrayEquals("받은 원본 바이트 그대로", received, stored);
        assertTrue(ShutterAutoSave.isOriginalBytes(received, stored));

        // 앞뒤 패딩(0x00 등)만 걷어 낸다 — JPEG 본체 바이트는 그대로.
        byte[] padded = new byte[] {0x00, 0x00, (byte) 0xFF, (byte) 0xD8, 0x11, 0x22, 0x33,
                (byte) 0xFF, (byte) 0xD9, 0x00, 0x00};
        byte[] stripped = ShutterAutoSave.bytesToStore(padded);
        assertEquals("패딩만 제거한 길이", 7, stripped.length);
        assertArrayEquals("JPEG 본체는 원본과 같다", received, stripped);
        assertTrue("패딩 제거만 한 저장은 원본 그대로 인정", ShutterAutoSave.isOriginalBytes(padded, stripped));
    }

    @Test
    public void reencodedOrChangedBytesAreNotOriginal() {
        byte[] received = new byte[] {(byte) 0xFF, (byte) 0xD8, 0x11, 0x22, 0x33,
                (byte) 0xFF, (byte) 0xD9};
        byte[] reencoded = new byte[] {(byte) 0xFF, (byte) 0xD8, 0x11, 0x22, 0x33,
                (byte) 0xFF, (byte) 0xD9, 0x01};
        assertFalse("바이트가 다르면 재압축된 것으로 본다", ShutterAutoSave.isOriginalBytes(received, reencoded));
        byte[] changedSameLength = new byte[] {(byte) 0xFF, (byte) 0xD8, 0x11, 0x22, 0x34,
                (byte) 0xFF, (byte) 0xD9};
        assertFalse("길이가 같아도 내용이 다르면 거짓",
                ShutterAutoSave.isOriginalBytes(received, changedSameLength));
        assertFalse(ShutterAutoSave.isOriginalBytes(null, received));
        assertFalse(ShutterAutoSave.isOriginalBytes(received, null));
    }

    // =====================================================================
    // 4. 저장 결과 문구(파일명 · KB · W×H · 재압축 없음 · 화질 등급)
    // =====================================================================

    @Test
    public void resultMessageShowsNameKbResolutionAndNoRecompress() {
        String message = ShutterAutoSave.resultMessage("AVAI_20270102_164012_123.jpg",
                442_368, 3_240, 2_448);
        assertEquals("📷 물리 버튼 사진 저장: AVAI_20270102_164012_123.jpg · 432KB · 3240×2448"
                + " · 재압축 없음 (원본급)", message);
    }

    @Test
    public void resultMessageDistinguishesOriginalMidAndThumbnailGrade() {
        String original = ShutterAutoSave.resultMessage("orig.jpg", 358_400, 4000, 3000);
        assertTrue(original.contains("350KB"));
        assertTrue(original.contains("4000×3000"));
        assertTrue(original.contains("재압축 없음"));
        assertTrue(original.contains("원본급"));

        String mid = ShutterAutoSave.resultMessage("mid.jpg", 120_000, 1920, 1080);
        assertTrue(mid.contains("117KB"));
        assertTrue(mid.contains("1920×1080"));
        assertTrue(mid.contains("중간 화질"));

        String thumb = ShutterAutoSave.resultMessage("thumb.jpg", 32_768, 640, 480);
        assertTrue(thumb.contains("32KB"));
        assertTrue(thumb.contains("640×480"));
        assertTrue(thumb.contains("썸네일급"));
        assertTrue("썸네일이어도 재압축 없음 표시는 그대로", thumb.contains("재압축 없음"));
    }

    @Test
    public void resultMessageHandlesUnknownResolutionAndEmptyName() {
        String unknown = ShutterAutoSave.resultMessage("", 204_800, 0, 0);
        assertTrue(unknown.contains("200KB"));
        assertTrue(unknown.contains("해상도 확인 불가"));
        assertTrue(unknown.contains("사진"));
    }

    @Test
    public void kbAndGradeThresholds() {
        assertEquals(0, ShutterAutoSave.kb(0));
        assertEquals(0, ShutterAutoSave.kb(-10));
        assertEquals(1, ShutterAutoSave.kb(1_024));
        assertEquals(2, ShutterAutoSave.kb(1_536));
        assertEquals(350, ShutterAutoSave.kb(358_400));

        assertEquals("원본급", ShutterAutoSave.gradeLabel(ShutterAutoSave.ORIGINAL_GRADE_MIN_BYTES));
        assertEquals("중간 화질", ShutterAutoSave.gradeLabel(ShutterAutoSave.ORIGINAL_GRADE_MIN_BYTES - 1));
        assertEquals("중간 화질", ShutterAutoSave.gradeLabel(ShutterAutoSave.MID_GRADE_MIN_BYTES));
        assertEquals("썸네일급", ShutterAutoSave.gradeLabel(ShutterAutoSave.MID_GRADE_MIN_BYTES - 1));
    }

    @Test
    public void errorMessageIsReadable() {
        assertEquals("📷 물리 버튼 사진 자동 저장 실패", ShutterAutoSave.errorMessage(null));
        assertEquals("📷 물리 버튼 사진 자동 저장 실패", ShutterAutoSave.errorMessage("  "));
        assertEquals("📷 물리 버튼 사진 자동 저장 실패: 시간 초과",
                ShutterAutoSave.errorMessage(" 시간 초과 "));
    }

    // =====================================================================
    // 5. 설정 토글(기본 켜짐)과 진단 문구
    // =====================================================================

    @Test
    public void prefShutterAutoSaveDefaultsOnAndIsIndependentFromSaveGallery() {
        assertTrue("기본값 ON", Prefs.shutterAutoSave(app));
        Prefs.setShutterAutoSave(app, false);
        assertFalse("끄면 꺼진 값이 남는다", Prefs.shutterAutoSave(app));
        assertTrue("찍은 사진 갤러리 저장 설정과 별개", Prefs.saveGallery(app));
        Prefs.setShutterAutoSave(app, true);
        assertTrue(Prefs.shutterAutoSave(app));
    }

    @Test
    public void settingsShutterAutoSaveSwitchDefaultsOnAndSavesOff() {
        SettingsActivity activity = Robolectric.buildActivity(SettingsActivity.class).setup().get();
        SwitchCompat toggle = activity.findViewById(R.id.shutterAutoSaveSwitch);
        assertNotNull("물리 버튼 자동 저장 스위치", toggle);
        assertEquals("물리 버튼 자동 저장 (사진 바로 폰에)", toggle.getText().toString());
        assertTrue("기본값 켜짐", toggle.isChecked());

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
    public void settingsNoteShowsRecentNonBatteryNotifyDiagnostics() throws Exception {
        GlassesBle ble = GlassesBle.get(app);
        ble.handleBatteryNotifyChunk(notifyBytes(photoReady(true)));
        SettingsActivity activity = Robolectric.buildActivity(SettingsActivity.class).setup().get();
        TextView note = activity.findViewById(R.id.shutterAutoSaveNote);
        assertNotNull("진단 글 뷰", note);
        String text = note.getText().toString();
        assertTrue("최근 0x73 type 0x02 기록", text.contains("0x02(6B)"));
        assertTrue("진단 안내 문구", text.contains(activity.getString(R.string.settings_shutter_diag_prefix)));
    }

    // =====================================================================
    // 6. GlassesBle — PhotoReadyListener 전달과 진단 기록
    // =====================================================================

    private static final class RecordingPhotoReady implements GlassesBle.PhotoReadyListener {
        final List<Boolean> bursts = new ArrayList<>();

        @Override
        public void onPhotoReady(boolean burstMode) {
            bursts.add(burstMode);
        }
    }

    @Test
    public void glassesBleDispatchesPhotoReadyWithBurstFlag() {
        GlassesBle ble = GlassesBle.get(app);
        RecordingPhotoReady listener = new RecordingPhotoReady();
        ble.setPhotoReadyListener(listener);

        ble.handleBatteryNotifyChunk(notifyBytes(photoReady(true)));
        idleMain();
        ble.handleBatteryNotifyChunk(notifyBytes(photoReady(false)));
        idleMain();

        assertEquals("버스트 플래그를 그대로 전달한다", 2, listener.bursts.size());
        assertTrue(listener.bursts.get(0));
        assertFalse(listener.bursts.get(1));
    }

    @Test
    public void glassesBleDoesNotDispatchPhotoReadyWhileCaptureConsumesNotifications() {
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
        assertTrue("촬영 중에는 물리 버튼으로 알리지 않는다", listener.bursts.isEmpty());

        ble.setNotifyListener(null);
        ble.handleBatteryNotifyChunk(notifyBytes(photoReady(false)));
        idleMain();
        assertEquals("촬영이 끝나면 다시 물리 버튼으로 알린다", 1, listener.bursts.size());
    }

    @Test
    public void glassesBleBatteryNotifyDoesNotTriggerPhotoReadyAndIsExcludedFromDiagnostics() {
        GlassesBle ble = GlassesBle.get(app);
        RecordingPhotoReady listener = new RecordingPhotoReady();
        ble.setPhotoReadyListener(listener);

        ble.handleBatteryNotifyChunk(notifyBytes(frame(HeyCyanProtocol.CMD_DEVICE_NOTIFY, 0x05, 85, 0)));
        idleMain();
        assertTrue("배터리 알림은 물리 버튼 촬영이 아니다", listener.bursts.isEmpty());
        assertEquals(85, (int) ble.lastBatteryPercent());
        String summary = ble.recentNotifySummary();
        assertEquals("배터리(0x73 type 5)는 진단 목록에 넣지 않는다",
                "0x73 비배터리=없음 · 최근 0x41=없음", summary);
    }

    @Test
    public void recentNotifySummaryRecordsNonBatteryTypesAndLastCameraReport() {
        GlassesBle ble = GlassesBle.get(app);
        assertEquals("기록 전", "0x73 비배터리=없음 · 최근 0x41=없음", ble.recentNotifySummary());

        ble.handleBatteryNotifyChunk(notifyBytes(
                frame(HeyCyanProtocol.CMD_DEVICE_NOTIFY, 0x08, 0xC0, 0xA8, 0x1F, 0x01)));
        ble.handleBatteryNotifyChunk(notifyBytes(photoReady(false)));
        ble.handleBatteryNotifyChunk(notifyBytes(
                frame(HeyCyanProtocol.CMD_CAMERA, 0x02, 0x01, 0x01, 0x00, 0x00)));

        String summary = ble.recentNotifySummary();
        assertTrue(summary.contains("0x02(6B)"));
        assertTrue(summary.contains("0x08(5B)"));
        assertTrue("최신 기록이 앞에 온다", summary.indexOf("0x02(6B)") < summary.indexOf("0x08(5B)"));
        assertTrue("최근 0x41 카메라 보고", summary.contains("최근 0x41=0201010000"));

        // 최근 5개까지만 남긴다.
        for (int type = 0x03; type <= 0x09; type++) {
            ble.handleBatteryNotifyChunk(notifyBytes(frame(HeyCyanProtocol.CMD_DEVICE_NOTIFY, type, 1)));
        }
        String capped = ble.recentNotifySummary();
        assertTrue(capped.contains("0x09(2B)"));
        assertFalse("가장 오래된 기록은 밀려난다", capped.contains("0x08(5B)"));
        assertFalse(capped.contains("0x02(6B)"));
    }

    // =====================================================================
    // 7. MainActivity — 토글 OFF·촬영 중에는 자동 저장을 시작하지 않는다
    // =====================================================================

    private static long lastShutterAutoSaveAt(MainActivity activity) throws Exception {
        Field field = MainActivity.class.getDeclaredField("lastShutterAutoSaveAtMs");
        field.setAccessible(true);
        return field.getLong(activity);
    }

    @Test
    public void mainActivityIgnoresShutterPhotoWhenToggleOff() throws Exception {
        Prefs.setShutterAutoSave(app, false);
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        GlassesBle ble = GlassesBle.get(app);

        ble.handleBatteryNotifyChunk(notifyBytes(photoReady(true)));
        idleMain();

        assertFalse("토글 OFF 면 촬영을 시작하지 않는다", GlassesCamera.isBusy());
        assertEquals("자동 저장 시각도 기록하지 않는다", 0L, lastShutterAutoSaveAt(activity));
        assertTrue("진단에는 0x73 이 남는다", ble.recentNotifySummary().contains("0x02(6B)"));
    }

    @Test
    public void mainActivityIgnoresShutterPhotoWhileCameraBusyOrImporting() throws Exception {
        Prefs.setShutterAutoSave(app, true);
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        GlassesBle ble = GlassesBle.get(app);

        setCameraBusy(true);
        try {
            ble.handleBatteryNotifyChunk(notifyBytes(photoReady(true)));
            idleMain();
            assertEquals("AI 사진 질문 촬영 중에는 가로채지 않는다", 0L, lastShutterAutoSaveAt(activity));
        } finally {
            resetCameraBusy();
        }

        // 안경 Wi-Fi 가져오기 중에도 가로채지 않는다.
        Field busyField = GlassesWifiImporter.class.getDeclaredField("BUSY");
        busyField.setAccessible(true);
        ((java.util.concurrent.atomic.AtomicBoolean) busyField.get(null)).set(true);
        try {
            ble.handleBatteryNotifyChunk(notifyBytes(photoReady(true)));
            idleMain();
            assertEquals("Wi-Fi 가져오기 중에는 가로채지 않는다", 0L, lastShutterAutoSaveAt(activity));
        } finally {
            ((java.util.concurrent.atomic.AtomicBoolean) busyField.get(null)).set(false);
        }
    }

    // =====================================================================
    // 8. 배선 확인(소스 검사) — v1.0.13 촬영 경로 보존 포함
    // =====================================================================

    @Test
    public void glassesCameraShutterImportReusesDownloadWithoutShutterCommandOrReencode()
            throws Exception {
        String source = readSource("src/main/java/com/kangseongsig/w630t/GlassesCamera.java");

        assertTrue("importShutterPhoto 공개 메서드",
                source.contains("public static boolean importShutterPhoto(final Context context,"
                        + " final boolean burstMode,"));
        int runAt = source.indexOf("byte[] runShutterImport(boolean burstMode) throws Exception {");
        assertTrue("runShutterImport 메서드", runAt >= 0);
        int runEnd = source.indexOf("/** 아직 요청하지 않은 조각을", runAt);
        assertTrue(runEnd > runAt);
        String block = source.substring(runAt, runEnd);

        assertTrue("사진 준비 알림을 보낸 연결에서 link() 확인", block.contains("link();"));
        assertTrue("촬영 명령 없이 download(burstMode) 로 사진 조각만 받는다",
                block.contains("return download(burstMode);"));
        assertTrue("종료 시 notifyListener 해제", block.contains("ble.setNotifyListener(null);"));
        assertTrue("종료 시각 기록", block.contains("lastCaptureFinishedAtMs = SystemClock.elapsedRealtime();"));
        assertTrue("다음 앱 촬영은 새 연결로(v1.0.13 유지)", block.contains("FRESH_GATT.markCaptured();"));

        assertFalse("촬영 명령(shoot)을 보내지 않는다", block.contains("shoot("));
        assertFalse("셔터 프레임을 보내지 않는다", block.contains("shutterFrame"));
        assertFalse("화질 명령을 보내지 않는다", block.contains("photoQualityFrame"));
        assertFalse("사진 준비 세션을 끊지 않는다(ble.closeGatt() 호출 없음)",
                block.contains("ble.closeGatt()"));
        assertFalse("재인코딩(compress)을 하지 않는다", block.contains(".compress("));
        assertFalse("비트맵 리사이징을 하지 않는다", block.contains("createScaledBitmap"));
    }

    @Test
    public void v1013FreshGattAndCaptureRetryPolicyIsPreserved() throws Exception {
        assertEquals("CaptureRetry 최대 2회 시도 유지", 2, GlassesCamera.CaptureRetry.MAX_ATTEMPTS);
        assertEquals("재시도 최대 1회 유지", 1, GlassesCamera.CaptureRetry.MAX_RETRIES);
        assertEquals("새 연결 안정화 650ms 유지", 650L, GlassesCamera.FRESH_GATT_SETTLE_MS);

        String source = readSource("src/main/java/com/kangseongsig/w630t/GlassesCamera.java");
        int freshAt = source.indexOf("if (FRESH_GATT.needsFreshGatt()) {");
        int retryAt = source.indexOf("return new CaptureRetry().execute(");
        assertTrue("촬영 경로의 FreshGatt → CaptureRetry 순서 유지", freshAt >= 0 && retryAt > freshAt);
        int shutterAt = source.indexOf("byte[] runShutterImport(");
        assertTrue("runShutterImport 는 촬영 경로(run)와 별개 메서드다", shutterAt > retryAt);
        String shutterBlock = source.substring(shutterAt, source.indexOf("/** 아직 요청하지 않은 조각을", shutterAt));
        assertFalse("물리 버튼 수신은 촬영 경로의 FreshGatt 재연결을 건너뛴다",
                shutterBlock.contains("FRESH_GATT.needsFreshGatt()"));
    }

    @Test
    public void mainActivitySavesRawJpegToGalleryAndShowsResult() throws Exception {
        String source = readSource("src/main/java/com/kangseongsig/w630t/MainActivity.java");
        assertTrue("사진 준비 알림 리스너 등록",
                source.contains("glassesBle.setPhotoReadyListener(shutterPhotoReadyListener);"));
        assertTrue("종료 시 리스너 해제", source.contains("glassesBle.setPhotoReadyListener(null);"));
        assertTrue("가드 판정에 ShutterAutoSave.shouldStart 사용",
                source.contains("ShutterAutoSave.shouldStart(enabled, cameraBusy, wifiBusy,"));
        assertTrue("가드에 GlassesCamera.isBusy·마지막 촬영 시각·자동 저장 시각 전달",
                source.contains("boolean cameraBusy = GlassesCamera.isBusy();")
                        && source.contains("long lastCaptureAt = GlassesCamera.lastCaptureFinishedAt();")
                        && source.contains("lastCaptureAt, lastShutterAutoSaveAtMs, now);"));
        assertTrue("촬영 없이 사진만 받아 오는 importShutterPhoto 사용",
                source.contains("GlassesCamera.importShutterPhoto(this, burstMode,"));
        assertTrue("원본 JPEG 바이트를 그대로 GallerySaver.saveImage 에 넘긴다",
                source.contains("GallerySaver.saveImage(\n                        getApplicationContext(), jpeg,"
                        + " System.currentTimeMillis());"));
        assertTrue("결과 문구(파일명·KB·해상도·재압축 없음)",
                source.contains("ShutterAutoSave.resultMessage(saved.displayName, jpeg.length,"));
        assertTrue("토스트와 상태 줄에 함께 표시",
                source.contains("Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show();")
                        && source.contains("photoStageText.setVisibility(View.VISIBLE);"));

        int cbAt = source.indexOf("private final GlassesCamera.Callback shutterCallback");
        int cbEnd = source.indexOf("/** 자동 저장 결과를 토스트와 상태 줄에 함께 보여 준다", cbAt);
        assertTrue(cbAt >= 0 && cbEnd > cbAt);
        String block = source.substring(cbAt, cbEnd);
        assertFalse("MainActivity 저장 경로에도 재압축이 없다", block.contains(".compress("));
        assertFalse(block.contains("createScaledBitmap"));
        assertTrue("해상도는 헤더만 읽는다(inJustDecodeBounds)",
                readSource("src/main/java/com/kangseongsig/w630t/ShutterAutoSave.java")
                        .contains("options.inJustDecodeBounds = true;"));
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
