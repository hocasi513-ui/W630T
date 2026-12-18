package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.media.AudioManager;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.TextView;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

/**
 * 0.7.2 — 대화 중 마이크 무음·경로 수정 검증.
 *
 * <ul>
 *   <li>오디오 초점만 잃었다고 마이크를 잠그지 않는다({@link MicDiagnostics#uplinkMuted})</li>
 *   <li>마이크 진단 상태 판단({@link MicDiagnostics#evaluate})과 입력 레벨 계산({@link AudioEngine#peakAmplitude})</li>
 *   <li>Buds3 Pro·스마트워치를 안경으로 고르지 않는다({@link AudioRouter#isGlassesDevice})</li>
 *   <li>폰 경로에서는 통화 모드(MODE_IN_COMMUNICATION)를 잡지 않는다</li>
 *   <li>연결 실패 분류·시간 초과 상수({@link GeminiLiveClient})</li>
 *   <li>메인 화면: 마이크 진단 줄, 🛑 앱 완전 종료 버튼이 맨 아래인지</li>
 * </ul>
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class MicRouteTest {

    private Context app;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        Prefs.setWakeWord(app, false);
        Prefs.setPhoneCamera(app, false);
        Prefs.setApiKey(app, "test-key");
        AppState.setVisible(false);
        LiveSessionService.exitKillsProcess = false;
        AppExit.finishAll();
    }

    // ---- 1. 마이크 잠금 규칙 ----

    @Test
    public void focusLossAloneNeverLocksTheMic() {
        // 0.7.1 문제: 오디오 초점만 잃어도 uplinkMuted=true 로 잠겨 영구 음소거됐다.
        assertFalse("초점만 잃음 → 잠그지 않는다", MicDiagnostics.uplinkMuted(false, false));
        assertTrue("통역 번역 재생 중 → 잠시 멈춤", MicDiagnostics.uplinkMuted(true, false));
        assertTrue("다른 앱 통화/녹음 중 → 잠시 멈춤", MicDiagnostics.uplinkMuted(false, true));
        assertTrue(MicDiagnostics.uplinkMuted(true, true));
    }

    @Test
    public void micDiagnosticsStatesAreClear() {
        // 아직 연결 중
        assertEquals(MicDiagnostics.STATE_STARTING,
                MicDiagnostics.evaluate(false, false, false, 5000L, false));
        // 대화 중 + 말소리 들어옴
        assertEquals(MicDiagnostics.STATE_LIVE,
                MicDiagnostics.evaluate(false, true, true, 10000L, true));
        // 대화 시작 직후 유예(아직 말하기 전)
        assertEquals(MicDiagnostics.STATE_STARTING,
                MicDiagnostics.evaluate(false, true, false, 1000L, false));
        // 유예가 지나도 소리 없음 → 무음 확인 안내
        assertEquals(MicDiagnostics.STATE_SILENT,
                MicDiagnostics.evaluate(false, true, false, 3000L, false));
        // 한 번 들은 뒤 말을 멈추면 소리 없음
        assertEquals(MicDiagnostics.STATE_SILENT,
                MicDiagnostics.evaluate(false, true, false, 5000L, true));
        // 잠시 멈춤이 최우선
        assertEquals(MicDiagnostics.STATE_MUTED,
                MicDiagnostics.evaluate(true, true, true, 10000L, true));
    }

    @Test
    public void peakAmplitudeMeasuresPcm16() {
        assertEquals(0, AudioEngine.peakAmplitude(null, 0));
        assertEquals(0, AudioEngine.peakAmplitude(new byte[10], 10));
        // 1000 (0x03E8) little-endian → E8 03
        byte[] pcm = new byte[]{0x00, 0x00, (byte) 0xE8, 0x03, 0x00, 0x00};
        assertEquals(1000, AudioEngine.peakAmplitude(pcm, pcm.length));
        // -2000 (0xF830) → 30 F8
        byte[] neg = new byte[]{0x30, (byte) 0xF8};
        assertEquals(2000, AudioEngine.peakAmplitude(neg, neg.length));
        assertEquals(1000, AudioEngine.peakAmplitude(pcm, 4));
        assertEquals("MIC", AudioEngine.sourceName(android.media.MediaRecorder.AudioSource.MIC));
        assertEquals("VOICE_COMMUNICATION",
                AudioEngine.sourceName(android.media.MediaRecorder.AudioSource.VOICE_COMMUNICATION));
    }

    // ---- 2. 경로: 이어폰(Buds)·시계를 안경으로 잡지 않는다 ----

    @Test
    public void earbudsAndWatchAreNeverPickedAsGlasses() {
        // 성식 님 폰에 연결된 Galaxy Buds3 Pro — 안경이 아니다.
        assertFalse(AudioRouter.isGlassesDevice("성식의 Buds3 Pro", "AA:BB:CC:DD:EE:FF", ""));
        assertFalse(AudioRouter.isGlassesDevice("Galaxy Watch6", "11:22:33:44:55:66", ""));
        // HeyCyan 계열 안경은 안경으로 인정
        assertTrue(AudioRouter.isGlassesDevice("W630T", "", ""));
        assertTrue(AudioRouter.isGlassesDevice("W610", "12:34", ""));
        // 저장해 둔 안경 주소는 이름을 못 읽어도 안경으로 인정
        assertTrue(AudioRouter.isGlassesDevice(null, "12:34:56:78:9A:BC", "12:34:56:78:9A:BC"));
        // 저장된 주소와 다른 기기는 안경이 아니다
        assertFalse(AudioRouter.isGlassesDevice("성식의 Buds3 Pro", "AA:BB", "12:34:56:78:9A:BC"));
    }

    @Test
    public void phoneRouteDoesNotTakeCommunicationMode() {
        AudioManager manager =
                (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
        AudioRouter router = new AudioRouter(app);
        router.start(false, "", null);
        assertFalse(router.isRoutedToGlasses());
        assertEquals("폰 경로는 MODE_NORMAL 을 쓴다", AudioManager.MODE_NORMAL, manager.getMode());
        router.stop();
        assertEquals(AudioManager.MODE_NORMAL, manager.getMode());
    }

    @Test
    public void glassesRouteFallsBackToPhoneWhenNoGlassesConnected() {
        // Robolectric 에는 연결된 블루투스 HFP 기기가 없다 → 안경으로 가려 해도 폰으로 깔끔히 떨어진다.
        AudioRouter router = new AudioRouter(app);
        final String[] routed = {null};
        router.start(true, "12:34:56:78:9A:BC", new AudioRouter.Callback() {
            @Override
            public void onRouted(String description) {
                routed[0] = description;
            }
        });
        assertFalse(router.isRoutedToGlasses());
        assertNotNull(routed[0]);
        assertTrue(routed[0].contains("폰 스피커"));
        router.stop();
    }

    // ---- 3. 연결 실패 처리 규칙 ----

    @Test
    public void liveConnectionFailurePolicy() {
        assertEquals(25_000L, GeminiLiveClient.SETUP_TIMEOUT_MS);
        assertTrue(GeminiLiveClient.isFatalHttp(400));
        assertTrue(GeminiLiveClient.isFatalHttp(401));
        assertTrue(GeminiLiveClient.isFatalHttp(403));
        assertTrue(GeminiLiveClient.isFatalHttp(404));
        assertFalse("500 은 재시도 대상", GeminiLiveClient.isFatalHttp(500));
        assertFalse(GeminiLiveClient.isFatalHttp(429));
        assertTrue(GeminiLiveClient.httpFailureMessage(401).contains("API 키"));
        assertTrue(GeminiLiveClient.httpFailureMessage(403).contains("403"));
        assertTrue(GeminiLiveClient.httpFailureMessage(404).contains("모델"));
        assertEquals("abc", GeminiLiveClient.shorten("abc", 10));
        String cut = GeminiLiveClient.shorten("0123456789abcdef", 10);
        assertEquals(10, cut.length());
        assertTrue(cut.endsWith("…"));
        assertEquals("줄1 줄2", GeminiLiveClient.shorten("줄1\n줄2", 20));
    }

    // ---- 3-1. 0.7.3 연결 타임아웃 25초 · 단계 표시 ----

    @Test
    public void connectTimeoutIs25SecondsAndShowsStage() {
        // 0.7.3 — LTE 핸드셰이크를 기다리도록 25초, OkHttp connectTimeout(15초)보다 길어야 한다.
        assertEquals(25_000L, GeminiLiveClient.SETUP_TIMEOUT_MS);
        assertTrue("연결 타임아웃은 connectTimeout(15초)보다 길어야 한다",
                GeminiLiveClient.SETUP_TIMEOUT_MS > 15_000L);
        // 단계별 상태 문구: 소켓 열기 시작 → 초기화 응답 대기
        assertEquals("연결 중 (서버 접속)...", GeminiLiveClient.connectStageText(false));
        assertEquals("연결 중 (초기화 응답 대기)...", GeminiLiveClient.connectStageText(true));
        assertEquals("연결 중 (서버 접속)...", GeminiLiveClient.CONNECT_TEXT_SOCKET);
        assertEquals("연결 중 (초기화 응답 대기)...", GeminiLiveClient.CONNECT_TEXT_SETUP);
        // 25초 타임아웃 원인에 어느 단계에서 멈췄는지가 들어간다.
        assertTrue(GeminiLiveClient.timeoutShortReason(false).contains("서버 접속 지연"));
        assertTrue(GeminiLiveClient.timeoutShortReason(true).contains("초기화 응답 지연"));
        assertTrue(GeminiLiveClient.timeoutShortReason(false).contains("25초"));
        assertTrue(GeminiLiveClient.timeoutDetail(false).contains("서버 접속 지연"));
        assertTrue(GeminiLiveClient.timeoutDetail(true).contains("초기화 응답 지연"));
    }

    // ---- 4. 메인 화면 배치·진단 표시 ----

    @Test
    public void transcriptCardSitsAboveExitButtonAtBottom() {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        ViewGroup root = activity.findViewById(R.id.mainRoot);
        View exit = activity.findViewById(R.id.exitButton);
        View scroll = activity.findViewById(R.id.transcriptScroll);
        assertNotNull(root);
        assertNotNull(exit);
        assertNotNull(scroll);
        assertEquals("앱 완전 종료 버튼이 화면 맨 아래에 있어야 한다",
                root.getChildCount() - 1, root.indexOfChild(exit));
        assertTrue("실시간 대화 영역이 앱 완전 종료보다 위에 있어야 한다",
                root.indexOfChild(scroll) < root.indexOfChild(exit));
        assertEquals("🛑 앱 완전 종료", ((Button) exit).getText().toString());
        TextView mic = activity.findViewById(R.id.micStatusText);
        assertNotNull("마이크 진단 줄이 있어야 한다", mic);
        assertEquals(View.GONE, mic.getVisibility());
    }

    @Test
    public void micDiagShowsWhileRunningAndHidesWhenStopped() {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        TextView mic = activity.findViewById(R.id.micStatusText);
        activity.onMicDiag("대화 중 · 마이크 소리 들어오는 중", 1200);
        assertEquals(View.VISIBLE, mic.getVisibility());
        assertEquals("대화 중 · 마이크 소리 들어오는 중", mic.getText().toString());
        activity.onSession("대기 중", false);
        assertEquals(View.GONE, mic.getVisibility());
    }

    @Test
    public void micDiagStringsMatchRequestedWording() {
        assertEquals("대화 중 · 마이크 소리 들어오는 중",
                app.getString(R.string.mic_diag_live));
        assertTrue(app.getString(R.string.mic_diag_silent).contains("소리 없음"));
        assertTrue(app.getString(R.string.mic_diag_silent).contains("음소거"));
        assertTrue(app.getString(R.string.mic_diag_muted, "통화").contains("통화"));
    }
}
