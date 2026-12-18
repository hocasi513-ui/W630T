package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.AudioDeviceInfoBuilder;
import org.robolectric.shadows.ShadowAudioManager;

/**
 * 0.7.6 — 일반 대화 버즈·안경 출력 / 통역 상대방만 폰 스피커 검증.
 * 0.7.7 — 안경도 블루투스 이어폰도 없을 때 수화기(earpiece)가 아니라 폰 아래쪽 스피커로
 *          고정되는지({@link AudioEngine#preferredTarget}) 검증을 더한다.
 *
 * <ul>
 *   <li>일반 대화(자유·운전) 폰 경로에서 블루투스 이어폰이 연결돼 있으면 폰 스피커로 고정하지 않고
 *       그 이어폰으로 나간다({@link AudioEngine#preferredTarget})</li>
 *   <li>폰 스피커 고정은 통역 상대방 트랙과 폰 스피커 강제(forceSpeaker)에만 적용된다</li>
 *   <li>안경 경로는 이어폰이 있어도 안경(SCO) 라우팅을 유지한다</li>
 *   <li>블루투스 이어폰으로 들을 때는 폰 스피커 에코가 아니므로 업링크를 잠그지 않는다
 *       ({@link MicDiagnostics#isPhoneSpeakerOutput(boolean, boolean, boolean, boolean)})</li>
 *   <li>AudioRouter 는 이어폰을 안경으로 잡지 않으면서 상태 문구에 이어폰 출력을 표시한다</li>
 * </ul>
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class RoutingFixTest {

    private Context app;
    private AudioManager audioManager;
    private ShadowAudioManager shadowAudio;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        audioManager = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
        shadowAudio = Shadows.shadowOf(audioManager);
        Prefs.setWakeWord(app, false);
        Prefs.setPhoneCamera(app, false);
        Prefs.setApiKey(app, "test-key");
        AppState.setVisible(false);
        LiveSessionService.exitKillsProcess = false;
        AppExit.finishAll();
    }

    private AudioDeviceInfo addOutputDevice(int type) {
        AudioDeviceInfo device = AudioDeviceInfoBuilder.newBuilder().setType(type).build();
        shadowAudio.addOutputDevice(device, true);
        return device;
    }

    // ---- 1. 일반 대화(자유·운전) 출력 정책 ----

    @Test
    public void freeConversationWithEarphonesGoesToBluetoothNotPhoneSpeaker() {
        // 폰 경로(!glasses) + 블루투스 이어폰(Buds) + 강제 아님 → 이어폰으로.
        int target = AudioEngine.preferredTarget(true, false, false, true);
        assertEquals("일반 대화 comm 트랙은 연결된 블루투스 이어폰으로 간다",
                AudioEngine.PREFER_BLUETOOTH, target);
        assertTrue("폰 스피커 고정이 아니어야 한다", target != AudioEngine.PREFER_SPEAKER);
    }

    @Test
    public void freeConversationWithoutEarphonesOrGlassesUsesBuiltinSpeaker() {
        // 0.7.7 — 안경도 블루투스 이어폰도 없을 때.
        // USAGE_VOICE_COMMUNICATION 트랙을 기본 라우팅(null)으로 두면 안드로이드가
        // 수화기(TYPE_BUILTIN_EARPIECE)로 보내므로, 폰 아래쪽 스피커를 선택해야 한다.
        int target = AudioEngine.preferredTarget(true, false, false, false);
        assertEquals("안경·이어폰이 없을 때 일반 대화는 폰 내장 스피커로",
                AudioEngine.PREFER_SPEAKER, target);
        assertTrue("수화기로 가는 기본 라우팅이 아니어야 한다",
                target != AudioEngine.PREFER_DEFAULT);
    }

    @Test
    public void glassesRouteWinsOverEarphonesAndIsNotPinnedToSpeaker() {
        // 안경이 잡히면 이어폰이 함께 연결돼 있어도 안경(통화 SCO)이 먼저다.
        int target = AudioEngine.preferredTarget(true, true, false, true);
        assertEquals("안경 경로는 기본 라우팅(AudioRouter 가 SCO 통신 기기로 지정)",
                AudioEngine.PREFER_DEFAULT, target);
    }

    @Test
    public void driveModeUsesSameFreeConversationPolicy() {
        // 운전 모드도 자유 대화와 같은 comm 트랙·같은 정책을 쓴다.
        assertEquals(AudioEngine.PREFER_BLUETOOTH,
                AudioEngine.preferredTarget(true, false, false, true));
        assertEquals("운전 모드도 안경·이어폰이 없으면 폰 스피커",
                AudioEngine.PREFER_SPEAKER,
                AudioEngine.preferredTarget(true, false, false, false));
        assertEquals(AudioEngine.PREFER_SPEAKER,
                AudioEngine.preferredTarget(false, false, false, false));
    }

    // ---- 2. 폰 스피커 고정은 통역 상대방·강제일 때만 ----

    @Test
    public void interpreterCounterpartTrackIsAlwaysPinnedToPhoneSpeaker() {
        // 통역 상대방(외국어 번역) 트랙(communication=false)은 이어폰이 있어도 폰 스피커 고정.
        assertEquals(AudioEngine.PREFER_SPEAKER,
                AudioEngine.preferredTarget(false, false, false, true));
        assertEquals(AudioEngine.PREFER_SPEAKER,
                AudioEngine.preferredTarget(false, true, false, false));
        assertEquals(AudioEngine.PREFER_SPEAKER,
                AudioEngine.preferredTarget(false, false, true, true));
    }

    @Test
    public void forceSpeakerPinsEvenGeneralTrackToPhoneSpeaker() {
        assertEquals(AudioEngine.PREFER_SPEAKER,
                AudioEngine.preferredTarget(true, false, true, true));
        assertEquals(AudioEngine.PREFER_SPEAKER,
                AudioEngine.preferredTarget(true, true, true, false));
    }

    // ---- 3. 에코 잠금: 폰 스피커로 실제 나갈 때만 ----

    @Test
    public void bluetoothEarphoneOutputKeepsFullDuplex() {
        // 폰 경로 + 이어폰 출력 → 폰 스피커 에코가 아니다 → 잠그지 않는다.
        boolean phoneOut = MicDiagnostics.isPhoneSpeakerOutput(
                false, false, false, true);
        assertFalse("이어폰으로 나갈 때는 폰 스피커 출력이 아니다", phoneOut);
        assertFalse("이어폰으로 들을 때는 제니 말 중에도 업링크를 연다",
                MicDiagnostics.uplinkMuted(true, false, phoneOut, false));
        assertFalse(MicDiagnostics.uplinkMuted(false, true, phoneOut, false));
    }

    @Test
    public void phoneSpeakerWithoutEarphonesStillLocksAsBefore() {
        boolean phoneOut = MicDiagnostics.isPhoneSpeakerOutput(
                false, false, false, false);
        assertTrue("이어폰도 안경도 없으면 폰 스피커로 나간다", phoneOut);
        assertTrue("폰 스피커 자유 대화 발화 중에는 업링크를 잠근다(0.7.5 유지)",
                MicDiagnostics.uplinkMuted(true, false, phoneOut, false));
        assertTrue(MicDiagnostics.uplinkMuted(false, true, phoneOut, false));
    }

    @Test
    public void interpreterCounterpartOnSpeakerLocksEvenWithEarphones() {
        boolean phoneOut = MicDiagnostics.isPhoneSpeakerOutput(
                false, false, true, true);
        assertTrue("통역 상대방 트랙은 이어폰이 있어도 폰 스피커 고정", phoneOut);
        assertTrue(MicDiagnostics.uplinkMuted(true, false, phoneOut, false));
        // 내 귀용 한국어 번역(이어폰)은 잠그지 않는다.
        boolean earOut = MicDiagnostics.isPhoneSpeakerOutput(false, false, false, true);
        assertFalse(MicDiagnostics.uplinkMuted(true, false, earOut, false));
    }

    @Test
    public void forceSpeakerWithEarphonesIsStillPhoneSpeaker() {
        boolean phoneOut = MicDiagnostics.isPhoneSpeakerOutput(
                false, true, false, true);
        assertTrue(phoneOut);
        assertTrue(MicDiagnostics.uplinkMuted(true, false, phoneOut, false));
    }

    // ---- 4. 블루투스 출력 장치 판별 ----

    @Test
    public void bluetoothOutputTypesAreRecognized() {
        assertTrue(AudioRouter.isBluetoothAudioOutputType(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP));
        assertTrue(AudioRouter.isBluetoothAudioOutputType(AudioDeviceInfo.TYPE_BLUETOOTH_SCO));
        assertTrue(AudioRouter.isBluetoothAudioOutputType(AudioDeviceInfo.TYPE_BLE_HEADSET));
        assertTrue(AudioRouter.isBluetoothAudioOutputType(AudioDeviceInfo.TYPE_BLE_SPEAKER));
        assertFalse(AudioRouter.isBluetoothAudioOutputType(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER));
        assertFalse(AudioRouter.isBluetoothAudioOutputType(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE));
        assertTrue("A2DP 가 LE 오디오보다 우선",
                AudioRouter.bluetoothOutputRank(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
                        < AudioRouter.bluetoothOutputRank(AudioDeviceInfo.TYPE_BLE_HEADSET));
    }

    @Test
    public void routerFindsConnectedBluetoothEarphonesButStillNotGlasses() {
        assertNull("처음에는 블루투스 출력 장치가 없다", AudioRouter.findBluetoothOutputDevice(app));
        addOutputDevice(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP);
        assertNotNull("Buds 같은 A2DP 출력 장치를 찾는다", AudioRouter.findBluetoothOutputDevice(app));
        assertNotNull(AudioRouter.bluetoothOutputLabel(app));
        // 이어폰은 여전히 안경이 아니다(안경 카메라 기능 오인식 방지).
        assertFalse(AudioRouter.isGlassesDevice("성식의 Buds3 Pro", "AA:BB:CC:DD:EE:FF", ""));
    }

    @Test
    public void phoneRouteMessageShowsBluetoothEarphonesWhenConnected() {
        addOutputDevice(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP);
        AudioRouter router = new AudioRouter(app);
        final String[] routed = {null};
        router.start(false, "", new AudioRouter.Callback() {
            @Override
            public void onRouted(String description) {
                routed[0] = description;
            }
        });
        assertFalse(router.isRoutedToGlasses());
        assertNotNull(routed[0]);
        assertTrue("이어폰이 있으면 상태 문구가 이어폰 대화라고 알려 준다: " + routed[0],
                routed[0].contains("블루투스 이어폰"));
        assertFalse("이때는 폰 스피커라고 하지 않는다", routed[0].contains("폰 스피커"));
        router.stop();
    }

    @Test
    public void phoneRouteWithoutBluetoothKeepsPhoneSpeakerMessage() {
        AudioRouter router = new AudioRouter(app);
        final String[] routed = {null};
        router.start(false, "", new AudioRouter.Callback() {
            @Override
            public void onRouted(String description) {
                routed[0] = description;
            }
        });
        assertNotNull(routed[0]);
        assertTrue(routed[0].contains("폰 스피커"));
        router.stop();
    }

    // ---- 5. AudioEngine 실제 상태(트랙 정책) ----

    @Test
    public void engineOnPhoneRouteWithEarphonesTargetsBluetoothAndOnlyCounterpartSpeaker() {
        addOutputDevice(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER);
        addOutputDevice(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP);
        AudioEngine engine = new AudioEngine(app);
        boolean started = engine.start(null, false, false);
        try {
            assertTrue("Robolectric 에서도 AudioRecord/AudioTrack 이 열려야 한다", started);
            assertTrue("폰 경로 + 이어폰이면 이어폰 출력 상태", engine.isBluetoothOutputActive());
            assertEquals("일반 대화 트랙은 블루투스 이어폰으로",
                    AudioEngine.PREFER_BLUETOOTH, engine.commTrackTarget());
            assertEquals("통역 상대방 트랙만 폰 스피커 고정",
                    AudioEngine.PREFER_SPEAKER, engine.counterpartTrackTarget());

            engine.setForceSpeaker(true);
            assertEquals("강제를 켜면 comm 트랙도 폰 스피커",
                    AudioEngine.PREFER_SPEAKER, engine.commTrackTarget());
            assertFalse("강제 중에는 이어폰 출력 상태가 아니다", engine.isBluetoothOutputActive());

            engine.setForceSpeaker(false);
            assertEquals(AudioEngine.PREFER_BLUETOOTH, engine.commTrackTarget());
        } finally {
            engine.stop();
        }
    }

    @Test
    public void engineOnPhoneRouteWithoutEarphonesPinsBuiltinSpeaker() {
        addOutputDevice(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER);
        addOutputDevice(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE);
        AudioEngine engine = new AudioEngine(app);
        boolean started = engine.start(null, false, false);
        try {
            assertTrue("Robolectric 에서도 AudioRecord/AudioTrack 이 열려야 한다", started);
            assertFalse(engine.isBluetoothOutputActive());
            assertEquals("0.7.7 — 안경·이어폰이 없으면 comm 트랙도 폰 내장 스피커로 고정(수화기 아님)",
                    AudioEngine.PREFER_SPEAKER, engine.commTrackTarget());
            assertEquals(AudioEngine.PREFER_SPEAKER, engine.counterpartTrackTarget());
        } finally {
            engine.stop();
        }
    }

    @Test
    public void engineOnGlassesRouteUsesDefaultCommRouting() {
        addOutputDevice(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP);
        AudioEngine engine = new AudioEngine(app);
        boolean started = engine.start(null, true, false);
        try {
            assertTrue(started);
            assertFalse("안경 경로에서는 이어폰 출력 상태가 아니다", engine.isBluetoothOutputActive());
            assertEquals(AudioEngine.PREFER_DEFAULT, engine.commTrackTarget());
            assertEquals(AudioEngine.PREFER_SPEAKER, engine.counterpartTrackTarget());
        } finally {
            engine.stop();
        }
    }
}
