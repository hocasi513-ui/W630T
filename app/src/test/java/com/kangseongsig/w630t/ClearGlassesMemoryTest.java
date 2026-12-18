package com.kangseongsig.w630t;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.DialogInterface;
import android.view.View;
import android.widget.Button;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.widget.SwitchCompat;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowDialog;

import java.util.Arrays;

/**
 * 0.8.2 — 안경 내부 메모리 사진·영상 전체 삭제(비우기) 규약·안전장치·UI.
 *
 * <p>삭제 명령 바이트는 벤더 iOS SDK(QCSDK) QGSetGlassesModelCmd.o 바이트코드에서 확인한
 * 0x41 {@code 02 05 01}(DeleteMedia · 전체 삭제)이다.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class ClearGlassesMemoryTest {

    private Context app;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        Prefs.setSaveGallery(app, true);
        Prefs.setClearAfterImport(app, false);
        Prefs.setGlasses(app, "", "");
        Prefs.setApiKey(app, "test-key");
        Prefs.setWakeWord(app, false);
        Prefs.setPhoneCamera(app, false);
        AppState.setVisible(false);
        LiveSessionService.exitKillsProcess = false;
        AppExit.finishAll();
    }

    // ---- 1. 삭제 명령 프레임 ----

    @Test
    public void deleteAllMediaFrameIs0x41WithPayload020501AndCrc() {
        byte[] frame = WifiTransferProtocol.deleteAllMediaFrame();
        assertNotNull(frame);
        assertEquals("전체 프레임 길이 = 머리 6 + payload 3", 9, frame.length);
        assertEquals("0xBC 헤더", (byte) 0xBC, frame[0]);
        assertEquals("안경 제어 opcode 0x41", 0x41, frame[1] & 0xFF);
        assertEquals("payload 길이 3", 3, (frame[2] & 0xFF) | ((frame[3] & 0xFF) << 8));
        assertArrayEquals("payload 02 05 01 (DeleteMedia · 전체 삭제)",
                new byte[] {0x02, 0x05, 0x01}, Arrays.copyOfRange(frame, 6, 9));
        int crc = HeyCyanProtocol.crc16(new byte[] {0x02, 0x05, 0x01});
        assertEquals(crc & 0xFF, frame[4] & 0xFF);
        assertEquals((crc >>> 8) & 0xFF, frame[5] & 0xFF);
    }

    @Test
    public void deleteCommandIsDifferentFromTransferModeCommand() {
        byte[] delete = Arrays.copyOfRange(WifiTransferProtocol.deleteAllMediaFrame(), 6, 9);
        byte[] transfer = Arrays.copyOfRange(WifiTransferProtocol.transferModeFrame(), 6, 10);
        assertFalse("삭제 명령이 전송 모드 명령과 같으면 안 된다",
                Arrays.equals(delete, transfer));
        assertEquals("DeleteMedia 종류 바이트", 0x05, WifiTransferProtocol.CMD_TYPE_DELETE_MEDIA);
        assertEquals("전체 삭제 모드", 0x01, WifiTransferProtocol.DELETE_MODE_ALL);
    }

    // ---- 2. 삭제 응답 파서 ----

    @Test
    public void deleteReplyRecognisedBySecondPayloadByte05() {
        assertTrue("02 05 응답",
                WifiTransferProtocol.isDeleteMediaReply(
                        new HeyCyanProtocol.Frame(0x41, new byte[] {0x02, 0x05})));
        assertTrue("02 05 00 응답",
                WifiTransferProtocol.isDeleteMediaReply(
                        new HeyCyanProtocol.Frame(0x41, new byte[] {0x02, 0x05, 0x00})));
    }

    @Test
    public void otherFramesAreNotDeleteReplies() {
        assertFalse("null", WifiTransferProtocol.isDeleteMediaReply(null));
        assertFalse("전송 모드 응답 02 01 04 01",
                WifiTransferProtocol.isDeleteMediaReply(
                        new HeyCyanProtocol.Frame(0x41,
                                new byte[] {0x02, 0x01, 0x04, 0x01, 0x04, 0x00, 0x08, 0x00})));
        assertFalse("핫스팟 알림 02 01 04 …",
                WifiTransferProtocol.isDeleteMediaReply(
                        new HeyCyanProtocol.Frame(0x41,
                                new byte[] {0x02, 0x01, 0x04, 0x01, 0x02, 0x00, 0x09, 0x00, 'A', 'B',
                                        '1', '2', '3', '4', '5', '6', '7', '8', '9'})));
        assertFalse("기기 알림 0x73",
                WifiTransferProtocol.isDeleteMediaReply(
                        new HeyCyanProtocol.Frame(0x73, new byte[] {0x02, 0x05})));
        assertFalse("잘린 payload",
                WifiTransferProtocol.isDeleteMediaReply(
                        new HeyCyanProtocol.Frame(0x41, new byte[] {0x02})));
        assertFalse("payload 없음",
                WifiTransferProtocol.isDeleteMediaReply(
                        new HeyCyanProtocol.Frame(0x41, null)));
    }

    // ---- 3. 자동 비우기 안전장치 ----

    @Test
    public void autoClearOnlyWhenEveryDownloadAndGallerySaveSucceeded() {
        // 켜져 있고, 새 파일 2개를 모두 저장(failed 0, saved 2) → 비운다.
        assertTrue(WifiTransferProtocol.shouldClearAfterImport(true, 2, 2, 0, false));
        // 설정이 꺼져 있으면(기본값) 절대 비우지 않는다.
        assertFalse("기본 OFF", WifiTransferProtocol.shouldClearAfterImport(false, 2, 2, 0, false));
        // 하나라도 실패하면 비우지 않는다.
        assertFalse("실패 1개", WifiTransferProtocol.shouldClearAfterImport(true, 2, 1, 1, false));
        // 저장 수가 새 파일 수보다 적으면 비우지 않는다.
        assertFalse("저장 부족", WifiTransferProtocol.shouldClearAfterImport(true, 2, 1, 0, false));
        // 취소되면 비우지 않는다.
        assertFalse("취소", WifiTransferProtocol.shouldClearAfterImport(true, 2, 2, 0, true));
        // 새로 가져올 파일이 없으면 비우지 않는다.
        assertFalse("새 파일 없음", WifiTransferProtocol.shouldClearAfterImport(true, 0, 0, 0, false));
    }

    // ---- 4. 설정 값 ----

    @Test
    public void clearAfterImportPrefDefaultsOffAndPersists() {
        assertFalse("기본값 OFF", Prefs.clearAfterImport(app));
        Prefs.setClearAfterImport(app, true);
        assertTrue("켠 값이 남는다", Prefs.clearAfterImport(app));
        Prefs.setClearAfterImport(app, false);
        assertFalse("끈 값이 남는다", Prefs.clearAfterImport(app));
    }

    // ---- 5. UI ----

    @Test
    public void mainScreenHasClearGlassesButton() {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        Button button = activity.findViewById(R.id.wifiClearButton);
        assertNotNull("안경 비우기 버튼", button);
        assertEquals("🗑️ 안경 비우기", button.getText().toString());
        assertEquals(View.VISIBLE, button.getVisibility());
        assertFalse(GlassesWifiImporter.isBusy());
    }

    @Test
    public void clearButtonWithoutRegisteredGlassesShowsGuide() {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        Button button = activity.findViewById(R.id.wifiClearButton);
        button.performClick();
        assertNull("등록된 안경이 없으면 확인 창을 띄우지 않는다", ShadowDialog.getLatestDialog());
        assertEquals(activity.getString(R.string.wifi_import_no_glasses),
                ((android.widget.TextView) activity.findViewById(R.id.wifiImportStatusText))
                        .getText().toString());
        assertFalse(GlassesWifiImporter.isBusy());
    }

    @Test
    public void clearButtonAsksForConfirmationBeforeDeleting() {
        Prefs.setGlasses(app, "W630T_A95F", "AA:BB:CC:DD:A9:5F");
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        Button button = activity.findViewById(R.id.wifiClearButton);
        button.performClick();

        android.app.Dialog dialog = ShadowDialog.getLatestDialog();
        assertNotNull("누르면 확인 대화상자가 뜬다", dialog);
        assertTrue(dialog instanceof AlertDialog);
        AlertDialog alert = (AlertDialog) dialog;
        assertTrue("아직 실행 전(isBusy 아님)", !GlassesWifiImporter.isBusy());
        assertNotNull("제목", alert.getButton(DialogInterface.BUTTON_POSITIVE));
        assertEquals(activity.getString(R.string.wifi_clear_confirm_ok),
                alert.getButton(DialogInterface.BUTTON_POSITIVE).getText().toString());
        assertEquals(activity.getString(R.string.wifi_clear_confirm_cancel),
                alert.getButton(DialogInterface.BUTTON_NEGATIVE).getText().toString());
        // 취소하면 아무 일도 하지 않는다.
        alert.getButton(DialogInterface.BUTTON_NEGATIVE).performClick();
        assertFalse("취소하면 비우기를 시작하지 않는다", GlassesWifiImporter.isBusy());
    }

    @Test
    public void settingsClearAfterImportSwitchDefaultsOffAndSavesOn() {
        SettingsActivity activity = Robolectric.buildActivity(SettingsActivity.class).setup().get();
        SwitchCompat toggle = activity.findViewById(R.id.clearAfterImportSwitch);
        assertNotNull("가져온 뒤 안경 메모리 비우기 스위치", toggle);
        assertEquals("가져온 뒤 안경 메모리 비우기", toggle.getText().toString());
        assertFalse("기본값 꺼짐", toggle.isChecked());

        toggle.setChecked(true);
        activity.findViewById(R.id.saveButton).performClick();
        assertTrue("저장하면 켠 값이 남는다", Prefs.clearAfterImport(app));
    }

    @Test
    public void settingsShowsStoredOnValue() {
        Prefs.setClearAfterImport(app, true);
        SettingsActivity activity = Robolectric.buildActivity(SettingsActivity.class).setup().get();
        SwitchCompat toggle = activity.findViewById(R.id.clearAfterImportSwitch);
        assertTrue("저장된 켠 값을 보여 준다", toggle.isChecked());
    }

    private static void assertNull(String message, Object value) {
        org.junit.Assert.assertNull(message, value);
    }
}
