package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;

import java.util.Collections;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.AudioDeviceInfoBuilder;
import org.robolectric.shadows.ShadowAudioManager;
import org.robolectric.shadows.ShadowBluetoothAdapter;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowTextToSpeech;

/**
 * 0.8.5 — Live 대화가 꺼진(대기 중) 상태에서 [📸 찍어서 물어보기] 답장을 안경 스피커로 읽어 주는
 * TtsReader 라우팅 검증.
 *
 * <ul>
 *   <li>안경이 연결돼 있고 “안경으로 대화하기”(Prefs.routeGlasses)가 켜져 있으면 발화 전에 임시
 *       AudioRouter 로 안경 통화(SCO) 경로를 잡고, SCO 워밍업 뒤
 *       USAGE_VOICE_COMMUNICATION 으로 읽는다</li>
 *   <li>발화가 끝나면(onDone/onError/onStop/안전 타임아웃/stop/shutdown) 임시 라우터를 즉시
 *       stop 해 오디오 모드(MODE_NORMAL)·통화 기기를 원복한다</li>
 *   <li>안경이 없거나(이어폰·폰 스피커) 설정이 꺼져 있으면 USAGE_MEDIA 로 읽는다</li>
 *   <li>Live 대화 중에는 LiveSessionService 의 오디오 경로를 건드리지 않는다</li>
 * </ul>
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class TtsReaderRouteTest {

    private static final String GLASSES_ADDRESS = "12:34:56:78:9A:BC";
    private static final String BUDS_ADDRESS = "AA:BB:CC:DD:EE:FF";

    private Context app;
    private AudioManager audioManager;
    private ShadowAudioManager shadowAudio;
    private ShadowLooper mainLooper;
    private BluetoothAdapter adapter;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        audioManager = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
        shadowAudio = Shadows.shadowOf(audioManager);
        mainLooper = Shadows.shadowOf(Looper.getMainLooper());
        AudioRouter.headsetDevicesForTest = null;
        AudioRouter.forceReset(app);
        audioManager.setMode(AudioManager.MODE_NORMAL);
        shadowAudio.lockCommunicationDevice(false);
        Prefs.setWakeWord(app, false);
        Prefs.setPhoneCamera(app, false);
        Prefs.setApiKey(app, "test-key");
        Prefs.setRouteGlasses(app, true);
        Prefs.setGlasses(app, "W630T", GLASSES_ADDRESS);
        AppState.setVisible(false);
        LiveSessionService.exitKillsProcess = false;
        AppExit.finishAll();
        ShadowTextToSpeech.reset();

        BluetoothManager manager =
                (BluetoothManager) app.getSystemService(Context.BLUETOOTH_SERVICE);
        adapter = manager != null ? manager.getAdapter() : null;
        if (adapter != null) {
            Shadows.shadowOf(adapter).setEnabled(true);
        }
    }

    @After
    public void tearDown() {
        AudioRouter.headsetDevicesForTest = null;
        AudioRouter.forceReset(app);
        shadowAudio.lockCommunicationDevice(false);
        Prefs.setRouteGlasses(app, true);
        Prefs.setGlasses(app, "", "");
    }

    // ---- 도우미 ----

    private BluetoothDevice device(String address, String name) {
        BluetoothDevice device = adapter.getRemoteDevice(address);
        Shadows.shadowOf(device).setName(name);
        return device;
    }

    /** 연결된 HFP 기기로 안경(W630T)을 흉내 낸다. */
    private void connectGlasses() {
        AudioRouter.headsetDevicesForTest =
                Collections.singletonList(device(GLASSES_ADDRESS, "W630T"));
    }

    /** 안드로이드 12+ 통화 출력 기기 목록에 블루투스 SCO(안경 통화)를 넣는다. */
    private AudioDeviceInfo addScoDevice() {
        AudioDeviceInfo sco = AudioDeviceInfoBuilder.newBuilder()
                .setType(AudioDeviceInfo.TYPE_BLUETOOTH_SCO).build();
        shadowAudio.addAvailableCommunicationDevice(sco, true);
        return sco;
    }

    /** TtsReader 를 만들고(생성자에서 TTS 초기화) 준비 완료 상태로 만든다. */
    private TtsReader newReadyReader() {
        TtsReader reader = new TtsReader(app);
        ShadowTextToSpeech shadowTts =
                Shadows.shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance());
        shadowTts.getOnInitListener().onInit(TextToSpeech.SUCCESS);
        assertTrue("TTS 초기화가 끝나야 한다", reader.isReady());
        return reader;
    }

    private ShadowTextToSpeech shadowTts() {
        return Shadows.shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance());
    }

    // ---- 1. 정책 함수 ----

    @Test
    public void routePolicyNeedsPrefIdleLiveAndConnectedGlasses() {
        assertTrue(TtsReader.shouldRouteToGlasses(true, false, true));
        assertFalse("설정이 꺼져 있으면 임시 라우팅 안 함",
                TtsReader.shouldRouteToGlasses(false, false, true));
        assertFalse("Live 대화 중이면 기존 경로를 건드리지 않음",
                TtsReader.shouldRouteToGlasses(true, true, true));
        assertFalse("안경이 연결돼 있지 않으면 라우팅 안 함",
                TtsReader.shouldRouteToGlasses(true, false, false));
    }

    @Test
    public void safetyTimeoutGrowsWithTextLengthAndIsCapped() {
        assertEquals(TtsReader.SAFETY_BASE_MS, TtsReader.safetyTimeoutMs(0));
        assertEquals(TtsReader.SAFETY_BASE_MS + 100 * TtsReader.SAFETY_PER_CHAR_MS,
                TtsReader.safetyTimeoutMs(100));
        assertEquals("아무리 길어도 상한이 있다",
                TtsReader.SAFETY_MAX_MS, TtsReader.safetyTimeoutMs(100_000));
        assertTrue("SCO 워밍업 대기는 짧다(0 < x <= 1초)",
                TtsReader.GLASSES_WARMUP_MS > 0 && TtsReader.GLASSES_WARMUP_MS <= 1000L);
    }

    // ---- 2. 안경 연결 판별 ----

    @Test
    public void hasConnectedGlassesNeedsGlassesDeviceAndSco() {
        assertFalse("처음에는 연결된 안경이 없다",
                AudioRouter.hasConnectedGlasses(app, GLASSES_ADDRESS));

        connectGlasses();
        assertFalse("안드로이드 12+ 에서 SCO 통화 기기가 없으면 안경 경로를 못 잡는다",
                AudioRouter.hasConnectedGlasses(app, GLASSES_ADDRESS));

        addScoDevice();
        assertTrue("안경 HFP 연결 + SCO 기기가 있으면 연결된 것으로 본다",
                AudioRouter.hasConnectedGlasses(app, GLASSES_ADDRESS));
    }

    @Test
    public void earbudsAreConnectedButAreNotGlasses() {
        addScoDevice();
        AudioRouter.headsetDevicesForTest =
                Collections.singletonList(device(BUDS_ADDRESS, "성식의 Buds3 Pro"));
        assertFalse("이어폰은 안경이 아니다",
                AudioRouter.hasConnectedGlasses(app, GLASSES_ADDRESS));
    }

    // ---- 3. 안경 연결 시: 임시 라우팅 → 워밍업 → 안경으로 발화 → onDone 원복 ----

    @Test
    public void withGlassesConnectedSpeaksThroughTemporaryRouteAndRestoresOnDone() {
        connectGlasses();
        AudioDeviceInfo sco = addScoDevice();
        TtsReader reader = newReadyReader();

        reader.speak("앞에 빨간 간판이 보입니다.");

        // 1) 발화 전에 임시 AudioRouter 가 안경 통화 경로를 잡는다.
        assertTrue("임시 안경 라우팅이 잡혀 있어야 한다", reader.isUsingGlassesRoute());
        assertEquals("통화 모드로 안경 SCO 경로를 연다",
                AudioManager.MODE_IN_COMMUNICATION, audioManager.getMode());
        assertEquals("통화 출력 기기가 안경 SCO 로 바뀐다",
                sco, audioManager.getCommunicationDevice());
        assertNull("SCO 워밍업 전에는 아직 읽지 않는다", shadowTts().getLastSpokenText());

        // 2) 워밍업 지연이 지나면 USAGE_VOICE_COMMUNICATION 으로 읽는다.
        mainLooper.runOneTask();
        assertEquals("앞에 빨간 간판이 보입니다.", shadowTts().getLastSpokenText());
        assertEquals("안경으로 읽을 때는 통화(VOICE_COMMUNICATION) 사용",
                AudioAttributes.USAGE_VOICE_COMMUNICATION, reader.lastSpeechUsage());
        assertEquals("읽는 동안에는 안경 경로를 유지한다",
                AudioManager.MODE_IN_COMMUNICATION, audioManager.getMode());
        assertEquals(sco, audioManager.getCommunicationDevice());
        assertTrue(reader.isUsingGlassesRoute());

        // 3) TTS 가 끝나면(onDone) 임시 라우터를 즉시 stop 해 오디오 모드를 원복한다.
        mainLooper.runToEndOfTasks();
        assertFalse("발화가 끝나면 임시 라우팅을 푼다", reader.isUsingGlassesRoute());
        assertEquals(AudioManager.MODE_NORMAL, audioManager.getMode());
        assertNull("통화 기기도 원래대로 비운다", audioManager.getCommunicationDevice());
        assertFalse("우리 앱이 오디오 모드를 잡고 있지 않아야 한다",
                AudioRouter.ownsAudioMode());
    }

    @Test
    public void onErrorAlsoReleasesTemporaryGlassesRoute() {
        connectGlasses();
        addScoDevice();
        TtsReader reader = newReadyReader();

        reader.speak("답변");
        mainLooper.runOneTask(); // 워밍업 → 발화
        String utteranceId = reader.currentUtteranceId();
        assertNotNull(utteranceId);

        UtteranceProgressListener listener = shadowTts().getUtteranceProgressListener();
        assertNotNull("발화 종료 콜백 리스너가 등록돼 있어야 한다", listener);
        listener.onError(utteranceId);

        assertFalse(reader.isUsingGlassesRoute());
        assertEquals(AudioManager.MODE_NORMAL, audioManager.getMode());
        assertNull(audioManager.getCommunicationDevice());
    }

    @Test
    public void stopReleasesTemporaryRouteImmediately() {
        connectGlasses();
        addScoDevice();
        TtsReader reader = newReadyReader();

        reader.speak("읽을 답변");
        assertTrue(reader.isUsingGlassesRoute());
        assertEquals(AudioManager.MODE_IN_COMMUNICATION, audioManager.getMode());

        reader.stop();

        assertFalse(reader.isUsingGlassesRoute());
        assertEquals(AudioManager.MODE_NORMAL, audioManager.getMode());
        assertNull(audioManager.getCommunicationDevice());
        mainLooper.runToEndOfTasks();
        assertEquals("정지 뒤에는 늦게라도 읽지 않는다", null, shadowTts().getLastSpokenText());
    }

    @Test
    public void shutdownReleasesTemporaryRoute() {
        connectGlasses();
        addScoDevice();
        TtsReader reader = newReadyReader();

        reader.speak("읽을 답변");
        assertTrue(reader.isUsingGlassesRoute());

        reader.shutdown();

        assertFalse(reader.isUsingGlassesRoute());
        assertEquals(AudioManager.MODE_NORMAL, audioManager.getMode());
        assertNull(audioManager.getCommunicationDevice());
    }

    @Test
    public void safetyTimeoutReleasesRouteWhenDoneNeverArrives() {
        connectGlasses();
        addScoDevice();
        TtsReader reader = newReadyReader();

        reader.speak("긴 답변");
        mainLooper.runOneTask(); // 워밍업 → 발화 시작
        assertTrue(reader.isUsingGlassesRoute());

        // TTS 엔진이 onDone/onError 를 보내지 못한 상황을 흉내 낸다.
        reader.onSafetyTimeout(reader.currentUtteranceId());

        assertFalse(reader.isUsingGlassesRoute());
        assertEquals(AudioManager.MODE_NORMAL, audioManager.getMode());
        assertNull(audioManager.getCommunicationDevice());
    }

    @Test
    public void interruptedSpeechCallbackForOldUtteranceIsIgnored() {
        connectGlasses();
        addScoDevice();
        TtsReader reader = newReadyReader();

        reader.speak("첫 번째 답변");
        mainLooper.runOneTask();
        String firstId = reader.currentUtteranceId();

        // 새 발화가 이전 발화를 대신한다(이전 발화의 onStop 이 늦게 와도 새 라우팅을 풀지 않는다).
        reader.speak("두 번째 답변");
        assertTrue(reader.isUsingGlassesRoute());
        UtteranceProgressListener listener = shadowTts().getUtteranceProgressListener();
        listener.onStop(firstId, true);
        assertTrue("옛 발화의 종료 콜백은 새 발화의 라우팅을 풀지 않는다",
                reader.isUsingGlassesRoute());
        assertEquals(AudioManager.MODE_IN_COMMUNICATION, audioManager.getMode());

        mainLooper.runToEndOfTasks();
        assertFalse(reader.isUsingGlassesRoute());
        assertEquals("두 번째 답변", shadowTts().getLastSpokenText());
        assertEquals(AudioManager.MODE_NORMAL, audioManager.getMode());
    }

    // ---- 4. 안경 미연결·설정 꺼짐·경로 실패: USAGE_MEDIA 로 읽고 오디오 모드를 건드리지 않는다 ----

    @Test
    public void withoutGlassesUsesMediaUsageAndKeepsNormalMode() {
        // 블루투스 이어폰(버즈)만 연결된 경우 → 이어폰으로, 없으면 폰 아래쪽 스피커.
        AudioDeviceInfo buds = AudioDeviceInfoBuilder.newBuilder()
                .setType(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP).build();
        shadowAudio.addOutputDevice(buds, true);

        TtsReader reader = newReadyReader();
        reader.speak("안경 없이 읽는 답변");

        assertFalse(reader.isUsingGlassesRoute());
        assertEquals("안경이 없으면 USAGE_MEDIA(이어폰/폰 아래쪽 스피커)",
                AudioAttributes.USAGE_MEDIA, reader.lastSpeechUsage());
        assertEquals("오디오 모드는 그대로 MODE_NORMAL", AudioManager.MODE_NORMAL,
                audioManager.getMode());
        assertNull(audioManager.getCommunicationDevice());
        assertEquals("안경 없이는 워밍업 없이 바로 읽는다",
                "안경 없이 읽는 답변", shadowTts().getLastSpokenText());

        mainLooper.runToEndOfTasks();
        assertEquals(AudioManager.MODE_NORMAL, audioManager.getMode());
        assertNotNull("이어폰 출력 장치는 그대로 남아 있다",
                AudioRouter.findBluetoothOutputDevice(app));
    }

    @Test
    public void withGlassesConnectedButPrefOffUsesMedia() {
        connectGlasses();
        addScoDevice();
        Prefs.setRouteGlasses(app, false);

        TtsReader reader = newReadyReader();
        reader.speak("설정이 꺼진 경우");

        assertFalse(reader.isUsingGlassesRoute());
        assertEquals(AudioAttributes.USAGE_MEDIA, reader.lastSpeechUsage());
        assertEquals(AudioManager.MODE_NORMAL, audioManager.getMode());
        assertNull(audioManager.getCommunicationDevice());
        assertEquals("설정이 꺼진 경우", shadowTts().getLastSpokenText());
    }

    @Test
    public void glassesConnectedButNoScoFallsBackToMedia() {
        connectGlasses(); // SCO 기기는 넣지 않는다
        TtsReader reader = newReadyReader();
        reader.speak("SCO 없는 경우");

        assertFalse(reader.isUsingGlassesRoute());
        assertEquals(AudioAttributes.USAGE_MEDIA, reader.lastSpeechUsage());
        assertEquals("안경 경로를 못 잡았으면 MODE_NORMAL 로 남긴다",
                AudioManager.MODE_NORMAL, audioManager.getMode());
        assertNull(audioManager.getCommunicationDevice());
        assertEquals("SCO 없는 경우", shadowTts().getLastSpokenText());
    }

    @Test
    public void whenCommunicationDeviceRejectedFallsBackToMediaAndRestores() {
        connectGlasses();
        addScoDevice();
        // 안드로이드가 setCommunicationDevice 를 거부하는 상황.
        shadowAudio.lockCommunicationDevice(true);

        TtsReader reader = newReadyReader();
        reader.speak("라우팅 실패 경우");

        assertFalse(reader.isUsingGlassesRoute());
        assertEquals("안경 경로를 못 잡으면 USAGE_MEDIA 로 읽는다",
                AudioAttributes.USAGE_MEDIA, reader.lastSpeechUsage());
        assertEquals(AudioManager.MODE_NORMAL, audioManager.getMode());
        assertNull(audioManager.getCommunicationDevice());
        assertEquals("라우팅 실패 경우", shadowTts().getLastSpokenText());
    }
}
