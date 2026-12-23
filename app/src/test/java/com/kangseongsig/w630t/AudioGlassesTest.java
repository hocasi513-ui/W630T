package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.Manifest;
import android.app.Application;
import android.bluetooth.BluetoothDevice;
import android.content.Context;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Looper;
import android.widget.TextView;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.AudioDeviceInfoBuilder;
import org.robolectric.shadows.ShadowAudioManager;
import org.robolectric.shadows.ShadowBluetoothDevice;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.util.ReflectionHelpers;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 1.1.0 — 일반 블루투스 오디오 안경(금테 F18/GS-01, Ear Dance, 화웨이 아이웨어 2 등) ·
 * 이어폰 자동 전환 시험.
 *
 * <ul>
 *   <li>이름으로 일반 오디오 안경 알아보기(MicDiagnostics.isAudioGlassesName)</li>
 *   <li>일반 오디오 안경 에코 잠금 설정과 풀듀플렉스 판단(effectiveFullDuplex)</li>
 *   <li>AudioRouter 가 이름으로 일반 오디오 안경을 고르는지 / 이어폰은 빼는지</li>
 *   <li>메인 화면 상단 상태 🎧 오디오 연결됨 (기기명)</li>
 * </ul>
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class AudioGlassesTest {

    private Application app;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        Prefs.setAudioGlassesEnabled(app, true);
        Prefs.setAudioGlassesForce(app, false);
        Prefs.setAudioGlassesEchoLock(app, true);
        Prefs.setFullDuplex(app, false);
        Prefs.setWakeWord(app, false);
        Prefs.setPhoneCamera(app, false);
        Prefs.setSeenGuide(app, true);
        Prefs.setApiKey(app, "test-key");
        Prefs.setRouteGlasses(app, true);
        Prefs.setGlasses(app, "", "");
        AppState.setVisible(false);
        LiveSessionService.testClient = null;
        LiveSessionService.exitKillsProcess = false;
        try {
            Field shared = GlassesBle.class.getDeclaredField("shared");
            shared.setAccessible(true);
            shared.set(null, null);
        } catch (Exception ignored) {
        }
        Shadows.shadowOf(app).grantPermissions(
                Manifest.permission.RECORD_AUDIO,
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.POST_NOTIFICATIONS,
                Manifest.permission.NEARBY_WIFI_DEVICES,
                Manifest.permission.CAMERA);
    }

    // ---- 1. 이름 판별 ----

    @Test
    public void audioGlassesNamesAreRecognized() {
        assertTrue(MicDiagnostics.isAudioGlassesName("F18"));
        assertTrue(MicDiagnostics.isAudioGlassesName("GS-01"));
        assertTrue(MicDiagnostics.isAudioGlassesName("GS01"));
        assertTrue(MicDiagnostics.isAudioGlassesName("Ear Dance"));
        assertTrue(MicDiagnostics.isAudioGlassesName("HUAWEI Eyewear 2"));
        assertTrue(MicDiagnostics.isAudioGlassesName("Smart Glasses"));
        assertTrue(MicDiagnostics.isAudioGlassesName("오디오 안경"));
        assertTrue("W630T 도 당연히 참", MicDiagnostics.isAudioGlassesName("W630T_A3E2"));
        assertTrue("AG66 도 참", MicDiagnostics.isAudioGlassesName("AG66"));
    }

    @Test
    public void earbudsAndOthersAreNotAudioGlasses() {
        assertFalse(MicDiagnostics.isAudioGlassesName("Galaxy Buds3 Pro"));
        assertFalse(MicDiagnostics.isAudioGlassesName("AirPods Pro"));
        assertFalse(MicDiagnostics.isAudioGlassesName("JBL Flip 6"));
        assertFalse(MicDiagnostics.isAudioGlassesName(""));
        assertFalse(MicDiagnostics.isAudioGlassesName(null));
    }

    // ---- 2. 에코 잠금·풀듀플렉스 판단 ----

    @Test
    public void effectiveFullDuplexRulesForGenericAudioGlasses() {
        // 기본(풀듀플렉스 꺼짐)은 잠금.
        assertFalse(MicDiagnostics.effectiveFullDuplex(false, false, true, false));
        // 이어폰 + 풀듀플렉스 켜짐 → 마이크 열림.
        assertTrue(MicDiagnostics.effectiveFullDuplex(true, false, true, false));
        // 일반 오디오 안경 + 에코 잠금 켜짐 → 풀듀플렉스를 켜 두어도 잠금(에코 보호).
        assertFalse(MicDiagnostics.effectiveFullDuplex(true, true, true, false));
        // 일반 오디오 안경 + 에코 잠금 끔 → 풀듀플렉스로 다뤄 AI 말 중에도 말로 끊기.
        assertTrue(MicDiagnostics.effectiveFullDuplex(false, true, false, false));
        assertTrue(MicDiagnostics.effectiveFullDuplex(true, true, false, false));
        // W630T 같은 오픈이어 안경은 풀듀플렉스를 켜도 잠금.
        assertFalse(MicDiagnostics.effectiveFullDuplex(true, false, false, true));
        // 일반 오디오 안경이 아니면 에코 잠금 설정은 상관없다.
        assertTrue(MicDiagnostics.effectiveFullDuplex(true, false, false, false));
    }

    // ---- 3. 라우터가 일반 오디오 안경을 고르는지 ----

    private BluetoothDevice device(String address, String name) {
        BluetoothDevice device = ShadowBluetoothDevice.newInstance(address);
        Shadows.shadowOf(device).setName(name);
        return device;
    }

    @Test
    public void routerPicksNamedAudioGlassesWhenAutoDetectIsOn() {
        List<BluetoothDevice> connected = new ArrayList<>(Arrays.asList(
                device("00:11:22:33:44:01", "Galaxy Buds3 Pro"),
                device("00:11:22:33:44:02", "F18")));
        BluetoothDevice picked = AudioRouter.pickGlassesDevice(null, "", connected, true, false);
        assertNotNull("금테 F18 을 안경으로 고른다", picked);
        assertEquals("F18", picked.getName());

        assertNull("자동 인식이 꺼져 있으면 F18 을 안경으로 고르지 않는다",
                AudioRouter.pickGlassesDevice(null, "", connected, false, false));
        assertNull("이어폰만 있으면 안경으로 고르지 않는다",
                AudioRouter.pickGlassesDevice(null, "",
                        new ArrayList<>(Arrays.asList(device("00:11:22:33:44:01", "Galaxy Buds3 Pro"))),
                        true, false));
    }

    @Test
    public void routerPrefersSavedGlassesAndForceOptionPicksFirstDevice() {
        BluetoothDevice saved = device("AA:AA:AA:AA:AA:AA", "갤럭시 버즈?");
        BluetoothDevice other = device("00:11:22:33:44:02", "XYZ-123");
        List<BluetoothDevice> connected = new ArrayList<>(Arrays.asList(other, saved));
        assertNull("저장 주소가 없으면 이름을 모르는 기기는 안경으로 고르지 않는다",
                AudioRouter.pickGlassesDevice(null, "", connected, true, false));
        // 저장된 주소는 이름과 상관없이 먼저 고른다(기존 동작).
        assertEquals(saved, AudioRouter.pickGlassesDevice(null, saved.getAddress(),
                new ArrayList<>(Arrays.asList(other, saved)), true, false));

        // 이름을 모르는 기기라도 '이름과 상관없이 안경처럼'을 켜면 첫 기기를 고른다.
        assertEquals(other, AudioRouter.pickGlassesDevice(null, "",
                new ArrayList<>(Arrays.asList(other, saved)), true, true));
    }

    // ---- 4. 상태 문구 ----

    @Test
    public void audioConnectedStatusText() {
        assertEquals("🎧 오디오 연결됨 (F18)", MainActivity.audioConnectedText("F18"));
        assertEquals("🎧 오디오 연결됨 (HUAWEI Eyewear 2)",
                MainActivity.audioConnectedText("HUAWEI Eyewear 2"));
        assertEquals("기기명을 모르면 괄호 없이", "🎧 오디오 연결됨",
                MainActivity.audioConnectedText("블루투스 이어폰"));
        assertEquals("🎧 오디오 연결됨", MainActivity.audioConnectedText(null));
    }

    @Test
    public void mainScreenShowsAudioConnectedWhenNoBleGlassesButBluetoothAudioPresent() {
        addBluetoothOutput("F18");
        ActivityController<MainActivity> controller =
                Robolectric.buildActivity(MainActivity.class).setup();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        TextView glassesText = controller.get().findViewById(R.id.glassesText);
        String text = glassesText.getText().toString();
        String label = AudioRouter.bluetoothOutputLabel(app);
        assertTrue("상단 상태에 🎧 오디오 연결됨 (기기명) 이 떠야 한다: " + text,
                text.equals("🎧 오디오 연결됨 (" + label + ")"));
        controller.pause().stop().destroy();
    }

    @Test
    public void mainScreenShowsGenericAudioGlassesWithoutDeviceName() {
        addBluetoothOutput(null);
        ActivityController<MainActivity> controller =
                Robolectric.buildActivity(MainActivity.class).setup();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        TextView glassesText = controller.get().findViewById(R.id.glassesText);
        String text = glassesText.getText().toString();
        assertTrue("기기명을 모르면 🎧 오디오 연결됨: " + text, text.startsWith("🎧 오디오 연결됨"));
        controller.pause().stop().destroy();
    }

    private void addBluetoothOutput(String productName) {
        AudioManager manager = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
        ShadowAudioManager shadowAudio = Shadows.shadowOf(manager);
        AudioDeviceInfo device = AudioDeviceInfoBuilder.newBuilder()
                .setType(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP).build();
        if (productName != null) {
            try {
                ReflectionHelpers.setField(device, "mProductName", productName);
            } catch (Throwable ignored) {
            }
        }
        shadowAudio.addOutputDevice(device, true);
    }
}
