package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;

import java.util.ArrayList;
import java.util.List;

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
 * 0.7.8 — 대화 중 블루투스 연결/해제 시 실시간 자동 전환(AudioDeviceCallback → refreshCommTrackTarget,
 *          AudioRouter 상태 문구 갱신) 검증을 더한다.
 *
 * <ul>
 *   <li>일반 대화(자유·운전) 폰 경로에서 블루투스 이어폰이 연결돼 있으면 폰 스피커로 고정하지 않고
 *       그 이어폰으로 나간다({@link AudioEngine#preferredTarget})</li>
 *   <li>폰 스피커 고정은 통역 상대방 트랙과 폰 스피커 강제(forceSpeaker)에만 적용된다</li>
 *   <li>안경 경로는 이어폰이 있어도 안경(SCO) 라우팅을 유지한다</li>
 *   <li>0.9.11 — 블루투스 이어폰·A2DP 안경으로 들을 때도 기본은 모델 발화 중·재생 꼬리에 업링크를
 *       잠근다(풀듀플렉스 선택 설정을 켰을 때만 연다).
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
    public void bluetoothEarphoneOutputStillMutesDuringPlaybackByDefault() {
        // 폰 경로 + 이어폰 출력 → 폰 스피커는 아니지만 0.9.11 부터는 기본으로 모델 발화 중에 잠근다.
        boolean phoneOut = MicDiagnostics.isPhoneSpeakerOutput(
                false, false, false, true);
        assertFalse("이어폰으로 나갈 때는 폰 스피커 출력이 아니다", phoneOut);
        assertTrue("0.9.11 기본: 이어폰·A2DP 안경이라도 제니 말 중에는 업링크를 잠근다",
                MicDiagnostics.uplinkMuted(true, false, phoneOut, false));
        assertTrue(MicDiagnostics.uplinkMuted(false, true, phoneOut, false));
        // 풀듀플렉스를 명시적으로 켰을 때만 예전처럼 연다.
        assertFalse("풀듀플렉스 선택 시에만 발화 중 업링크를 연다",
                MicDiagnostics.uplinkMuted(true, false, phoneOut, false, true));
        assertFalse(MicDiagnostics.uplinkMuted(false, true, phoneOut, false, true));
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
        // 내 귀용 한국어 번역(이어폰)도 0.9.11 기본은 발화 중에 잠근다(풀듀플렉스 선택 시만 해제).
        boolean earOut = MicDiagnostics.isPhoneSpeakerOutput(false, false, false, true);
        assertTrue(MicDiagnostics.uplinkMuted(true, false, earOut, false));
        assertFalse(MicDiagnostics.uplinkMuted(true, false, earOut, false, true));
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
        addOutputDevice(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER);
        addOutputDevice(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP);
        AudioEngine engine = new AudioEngine(app);
        boolean started = engine.start(null, true, false);
        try {
            assertTrue(started);
            assertFalse("안경 경로에서는 이어폰 출력 상태가 아니다", engine.isBluetoothOutputActive());
            assertEquals(AudioEngine.PREFER_DEFAULT, engine.commTrackTarget());
            assertEquals(AudioEngine.PREFER_SPEAKER, engine.counterpartTrackTarget());

            // 0.7.8 — 안경 경로에서는 대화 중 이어폰이 붙거나 끊겨도 안경 SCO(기본 라우팅) 그대로.
            shadowAudio.removeOutputDevice(
                    AudioRouter.findBluetoothOutputDevice(app), true);
            assertEquals("안경 경로는 이어폰이 빠져도 기본 라우팅 유지",
                    AudioEngine.PREFER_DEFAULT, engine.commTrackTarget());
        } finally {
            engine.stop();
        }
    }

    // ---- 6. 0.7.8 실시간 자동 전환(대화 중 블루투스 연결/해제) ----

    @Test
    public void engineSwitchesCommTrackImmediatelyWhenBluetoothConnectsAndDisconnects() {
        addOutputDevice(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER);
        addOutputDevice(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE);
        final AudioEngine engine = new AudioEngine(app);
        final List<Boolean> changes = new ArrayList<>();
        engine.setRouteChangeListener(new AudioEngine.RouteChangeListener() {
            @Override
            public void onAudioRouteChanged(boolean bluetoothOutputActive) {
                changes.add(bluetoothOutputActive);
            }
        });
        assertTrue("Robolectric 에서도 대화가 열려야 한다", engine.start(null, false, false));
        AudioDeviceInfo buds = AudioDeviceInfoBuilder.newBuilder()
                .setType(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP).build();
        try {
            // 대화 시작 시점: 아무 블루투스도 없다 → 폰 아래쪽 스피커.
            assertEquals(AudioEngine.PREFER_SPEAKER, engine.commTrackTarget());
            assertFalse(engine.isBluetoothOutputActive());
            assertEquals("시작 직후에는 변화 알림이 없어야 한다", 0, changes.size());

            // 대화 도중 버즈(블루투스 A2DP) 연결 → 즉시 PREFER_BLUETOOTH.
            shadowAudio.addOutputDevice(buds, true);
            assertEquals("대화 중 블루투스 이어폰이 붙으면 commTrack 이 즉시 이어폰으로",
                    AudioEngine.PREFER_BLUETOOTH, engine.commTrackTarget());
            assertTrue(engine.isBluetoothOutputActive());
            assertEquals(1, changes.size());
            assertTrue("리스너에 이어폰 출력 상태를 알린다", changes.get(0));
            assertEquals("통역 상대방 트랙은 그대로 폰 스피커",
                    AudioEngine.PREFER_SPEAKER, engine.counterpartTrackTarget());
            // 에코 잠금(0.9.11): 블루투스(A2DP 안경 포함)로 전환돼도 기본은 발화 중에 잠근다.
            boolean phoneOut = MicDiagnostics.isPhoneSpeakerOutput(
                    false, false, false, engine.isBluetoothOutputActive());
            assertTrue("블루투스로 전환돼도 기본은 모델 발화 중에 업링크를 잠근다",
                    MicDiagnostics.uplinkMuted(true, false, phoneOut, false));
            assertFalse("풀듀플렉스를 명시적으로 켰을 때만 연다",
                    MicDiagnostics.uplinkMuted(true, false, phoneOut, false, true));

            // 대화 도중 버즈 연결 해제 → 즉시 PREFER_SPEAKER(폰 아래쪽 스피커).
            shadowAudio.removeOutputDevice(buds, true);
            assertEquals("블루투스 연결이 끊어지면 commTrack 이 즉시 폰 스피커로",
                    AudioEngine.PREFER_SPEAKER, engine.commTrackTarget());
            assertFalse(engine.isBluetoothOutputActive());
            assertEquals(2, changes.size());
            assertFalse("리스너에 폰 스피커 상태를 알린다", changes.get(1));
            phoneOut = MicDiagnostics.isPhoneSpeakerOutput(
                    false, false, false, engine.isBluetoothOutputActive());
            assertTrue("폰 스피커로 돌아오면 에코 잠금이 다시 켜진다",
                    MicDiagnostics.uplinkMuted(true, false, phoneOut, false));

            // 다시 연결하면 또 바로 이어폰으로.
            shadowAudio.addOutputDevice(buds, true);
            assertEquals("다시 붙으면 또 PREFER_BLUETOOTH",
                    AudioEngine.PREFER_BLUETOOTH, engine.commTrackTarget());
            assertEquals(3, changes.size());
        } finally {
            engine.stop();
        }
        // stop() 후에는 장치 콜백이 해제되어 더 이상 알림이 없다.
        int before = changes.size();
        shadowAudio.removeOutputDevice(buds, true);
        assertEquals("대화를 끝낸 뒤에는 반응하지 않는다", before, changes.size());
    }

    @Test
    public void forceSpeakerWinsOverBluetoothConnectedDuringConversation() {
        addOutputDevice(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER);
        final AudioEngine engine = new AudioEngine(app);
        assertTrue(engine.start(null, false, false));
        try {
            engine.setForceSpeaker(true);
            addOutputDevice(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP);
            assertEquals("폰 스피커 강제 중에 이어폰이 붙어도 폰 스피커 유지",
                    AudioEngine.PREFER_SPEAKER, engine.commTrackTarget());
            assertFalse(engine.isBluetoothOutputActive());
            engine.setForceSpeaker(false);
            assertEquals("강제를 끄면 연결된 이어폰으로",
                    AudioEngine.PREFER_BLUETOOTH, engine.commTrackTarget());
        } finally {
            engine.stop();
        }
    }

    @Test
    public void engineSwitchesFromGlassesRouteToSpeakerWhenGlassesDisconnect() {
        addOutputDevice(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER);
        final AudioEngine engine = new AudioEngine(app);
        assertTrue(engine.start(null, true, false));
        try {
            assertEquals(AudioEngine.PREFER_DEFAULT, engine.commTrackTarget());
            // AudioRouter 가 안경 연결 끊김을 알려 주면(AudioEngine.setGlassesRoute) 폰 스피커로.
            engine.setGlassesRoute(false);
            assertEquals("안경이 끊기면 폰 아래쪽 스피커로",
                    AudioEngine.PREFER_SPEAKER, engine.commTrackTarget());
            assertFalse(engine.isGlassesRoute());
            // 다시 안경이 붙으면 기본 라우팅(안경 SCO)으로.
            engine.setGlassesRoute(true);
            assertEquals(AudioEngine.PREFER_DEFAULT, engine.commTrackTarget());
        } finally {
            engine.stop();
        }
    }

    @Test
    public void routerRefreshesStatusWhenBluetoothConnectsAndDisconnectsDuringConversation() {
        addOutputDevice(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER);
        final AudioRouter router = new AudioRouter(app);
        final List<String> routed = new ArrayList<>();
        router.start(false, "", new AudioRouter.Callback() {
            @Override
            public void onRouted(String description) {
                routed.add(description);
            }
        });
        try {
            assertFalse(routed.isEmpty());
            assertTrue("처음에는 폰 스피커 안내: " + routed.get(routed.size() - 1),
                    routed.get(routed.size() - 1).contains("폰 스피커"));

            AudioDeviceInfo buds = addOutputDevice(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP);
            String afterConnect = routed.get(routed.size() - 1);
            assertTrue("대화 중 이어폰이 붙으면 상태 문구가 바로 바뀐다: " + afterConnect,
                    afterConnect.contains("블루투스 이어폰"));
            assertFalse("이때는 폰 스피커라고 하지 않는다", afterConnect.contains("폰 스피커"));

            shadowAudio.removeOutputDevice(buds, true);
            String afterRemoval = routed.get(routed.size() - 1);
            assertTrue("이어폰이 끊기면 다시 폰 스피커 안내: " + afterRemoval,
                    afterRemoval.contains("폰 스피커"));
            assertEquals("지금 상태 문구도 같이 바뀐다", afterRemoval,
                    router.currentRouteDescription());
        } finally {
            router.stop();
        }
        int before = routed.size();
        addOutputDevice(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP);
        assertEquals("라우터를 정지한 뒤에는 콜백이 오지 않는다", before, routed.size());
    }
}
