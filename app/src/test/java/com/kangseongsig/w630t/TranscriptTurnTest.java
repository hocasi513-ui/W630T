package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.content.Context;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Looper;
import android.widget.TextView;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.AudioDeviceInfoBuilder;
import org.robolectric.shadows.ShadowAudioManager;
import org.robolectric.shadows.ShadowLooper;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 0.9.10 — 끊김·에코·자막 수정 검증.
 *
 * <ul>
 *   <li>{@link TranscriptLines}: 한 차례 안에서 이어지는 AI 출력 조각은 하나의 "AI: " 줄로 합치고,
 *       차례가 끝나거나("turnComplete") 사용자 발화("나: ...")가 시작될 때만 줄을 닫는다</li>
 *   <li>서비스: 조각마다 새 "AI: " 줄을 만들지 않고 화면에는 첫 조각만 onOutputText(새 줄),
 *       나머지는 onOutputTextContinuation(이어 붙이기)으로 보낸다. 자막 노트도 한 줄로 남는다</li>
 *   <li>메인 화면: 이어지는 조각을 같은 줄에 붙여 보여 준다</li>
 *   <li>30초 동화 버그: turnComplete 가 먼저 와도 스피커에 소리가 남아 있으면(재생 중·대기 조각·
 *       마지막 쓰기 뒤 1.1초) 마이크 업링크를 계속 잠그고 250ms 마다 다시 확인한다</li>
 * </ul>
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class TranscriptTurnTest {

    private Application app;
    private ServiceController<LiveSessionService> controller;
    private LiveSessionService service;
    private RecordingListener listener;

    private static final class RecordingListener implements LiveSessionService.Listener {
        final List<String> outputs = new ArrayList<>();
        final List<String> continuations = new ArrayList<>();
        final List<String> inputs = new ArrayList<>();

        @Override
        public void onSession(String status, boolean running) {
        }

        @Override
        public void onRoute(String description) {
        }

        @Override
        public void onInputText(String text) {
            inputs.add(text);
        }

        @Override
        public void onOutputText(String text) {
            outputs.add(text);
        }

        @Override
        public void onOutputTextContinuation(String text) {
            continuations.add(text);
        }

        @Override
        public void onError(String message) {
        }

        @Override
        public void onPhotoStage(int step, String text, int percent) {
        }

        @Override
        public void onPhotoAnswer(String text) {
        }

        @Override
        public void onInterpreterUpdate(String heard, String translated, boolean translatedIsKorean,
                                        boolean turnComplete) {
        }

        @Override
        public void onInterpreterRoute(boolean forCounterpart, String description) {
        }

        @Override
        public void onModeChanged(int preset) {
        }

        @Override
        public void onPhoneCameraChanged(boolean on) {
        }
    }

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        Prefs.setApiKey(app, "test-key");
        Prefs.setPreset(app, 0);
        Prefs.setWakeWord(app, false);
        Prefs.setPhoneCamera(app, false);
        Prefs.setRouteGlasses(app, false);
        LiveSessionService.testClient = null;
        LiveSessionService.testGlassesStreamActive = null;
        LiveSessionService.exitKillsProcess = false;
        AppExit.finishAll();
        listener = new RecordingListener();
        LiveSessionService.addListener(listener);
    }

    @After
    public void tearDown() {
        LiveSessionService.removeListener(listener);
        LiveSessionService.testClient = null;
        LiveSessionService.testGlassesStreamActive = null;
        if (controller != null) {
            try {
                controller.destroy();
            } catch (Exception ignored) {
            }
            controller = null;
        }
        LiveSessionService.exitKillsProcess = true;
        AppExit.finishAll();
    }

    private void createService() {
        controller = Robolectric.buildService(LiveSessionService.class);
        service = controller.create().get();
    }

    private static void idleMain() {
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    private static void idleFor(long ms) {
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS);
    }

    private static Object field(Object target, String name) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(target);
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }

    private static byte[] chunk(byte marker) {
        byte[] pcm = new byte[1920];
        pcm[0] = marker;
        return pcm;
    }

    // ---- 1. TranscriptLines 순수 로직 ----

    @Test
    public void outputChunksWithinOneTurnMergeIntoSingleAiLine() {
        TranscriptLines lines = new TranscriptLines();
        assertTrue("첫 조각은 새 AI 줄", lines.appendOutput("오늘 날씨가 "));
        assertFalse("이어지는 조각은 같은 줄", lines.appendOutput("정말 좋네요."));
        assertFalse(lines.appendOutput(" 산책하기 좋아요."));
        assertTrue(lines.isOutputOpen());
        // 아직 줄을 닫지 않았어도 text() 는 열린 줄을 닫아 돌려준다.
        assertEquals("AI: 오늘 날씨가 정말 좋네요. 산책하기 좋아요.\n", lines.text());
        assertFalse(lines.isOutputOpen());
    }

    @Test
    public void turnCompleteClosesLineSoNextTurnStartsNewAiPrefix() {
        TranscriptLines lines = new TranscriptLines();
        lines.appendOutput("어느 날 커다란 ");
        lines.appendOutput("호랑이를 만난 영리한 토끼가 ");
        lines.endOutput();
        assertTrue("다음 차례 첫 조각은 새 AI 줄", lines.appendOutput("살아남았어요."));
        assertEquals("AI: 어느 날 커다란 호랑이를 만난 영리한 토끼가 \nAI: 살아남았어요.\n", lines.text());
    }

    @Test
    public void userLineClosesOpenAiLineBeforeAppending() {
        TranscriptLines lines = new TranscriptLines();
        lines.appendOutput("안녕하세요");
        lines.appendLine("나", "오늘 뭐 해?");
        assertTrue("나 줄 뒤 다음 AI 조각은 새 줄", lines.appendOutput("날씨를 알려 줄게요"));
        assertEquals("AI: 안녕하세요\n나: 오늘 뭐 해?\nAI: 날씨를 알려 줄게요\n", lines.text());
    }

    @Test
    public void emptyChunkIsIgnoredAndClearResetsOpenLine() {
        TranscriptLines lines = new TranscriptLines();
        assertFalse(lines.appendOutput(null));
        assertFalse(lines.appendOutput(""));
        assertTrue(lines.text().isEmpty());
        lines.appendOutput("조각");
        lines.clear();
        assertFalse(lines.isOutputOpen());
        assertTrue(lines.appendOutput("새 대화"));
        assertEquals("AI: 새 대화\n", lines.text());
    }

    // ---- 2. 서비스: 자막 합치기·노트·화면 전달 ----

    @Test
    public void serviceMergesOutputChunksPerTurnAndDispatchesContinuations() throws Exception {
        createService();

        service.liveListener.onOutputTranscript("어느 날 커다란 ");
        service.liveListener.onOutputTranscript("호랑이를 만난 ");
        service.liveListener.onOutputTranscript("영리한 토끼가 ");
        service.liveListener.onOutputTranscript("살아남았어요.");
        idleMain();

        // 화면에는 첫 조각만 새 "AI: " 줄로, 나머지는 같은 줄에 이어 붙이도록 보낸다.
        assertEquals(1, listener.outputs.size());
        assertEquals("어느 날 커다란 ", listener.outputs.get(0));
        assertEquals(3, listener.continuations.size());
        assertEquals("호랑이를 만난 ", listener.continuations.get(0));
        assertEquals("영리한 토끼가 ", listener.continuations.get(1));
        assertEquals("살아남았어요.", listener.continuations.get(2));

        TranscriptLines lines = (TranscriptLines) field(service, "sessionText");
        assertEquals("AI: 어느 날 커다란 호랑이를 만난 영리한 토끼가 살아남았어요.\n", lines.text());

        // 차례가 끝나면 다음 차례는 새 "AI: " 줄로 시작한다.
        service.liveListener.onTurnComplete();
        service.liveListener.onOutputTranscript("다음 이야기예요.");
        idleMain();
        assertEquals(2, listener.outputs.size());
        assertEquals("다음 이야기예요.", listener.outputs.get(1));
        assertEquals(3, listener.continuations.size());
        assertEquals("AI: 어느 날 커다란 호랑이를 만난 영리한 토끼가 살아남았어요.\nAI: 다음 이야기예요.\n",
                lines.text());

        // 사용자 발화가 시작되면 열려 있던 AI 줄을 닫고 다음 AI 출력은 새 줄이다.
        service.liveListener.onInputTranscript("고마워");
        service.liveListener.onOutputTranscript("천만에요.");
        idleMain();
        assertEquals(3, listener.outputs.size());
        assertEquals("천만에요.", listener.outputs.get(2));
        assertEquals(1, listener.inputs.size());
        assertEquals("AI: 어느 날 커다란 호랑이를 만난 영리한 토끼가 살아남았어요.\nAI: 다음 이야기예요.\n"
                + "나: 고마워\nAI: 천만에요.\n", lines.text());
    }

    @Test
    public void interruptedClosesOpenAiLineSoNextTurnStartsFresh() throws Exception {
        createService();
        service.liveListener.onOutputTranscript("이야기 중간");
        service.liveListener.onInterrupted();
        service.liveListener.onOutputTranscript("새 답변");
        idleMain();

        assertEquals(2, listener.outputs.size());
        assertEquals("새 답변", listener.outputs.get(1));
        TranscriptLines lines = (TranscriptLines) field(service, "sessionText");
        assertEquals("AI: 이야기 중간\nAI: 새 답변\n", lines.text());
    }

    @Test
    public void noteSavesEachAiTurnAsOneLine() throws Exception {
        createService();
        service.liveListener.onInputTranscript("동화 들려줘");
        service.liveListener.onOutputTranscript("옛날 옛적에 ");
        service.liveListener.onOutputTranscript("호랑이가 ");
        service.liveListener.onOutputTranscript("살았어요.");
        service.liveListener.onTurnComplete();

        TranscriptLines lines = (TranscriptLines) field(service, "sessionText");
        assertEquals("나: 동화 들려줘\nAI: 옛날 옛적에 호랑이가 살았어요.\n", lines.text());

        Method saveNote = LiveSessionService.class.getDeclaredMethod("saveNote");
        saveNote.setAccessible(true);
        saveNote.invoke(service);

        // sessionText 는 비워지고 노트 파일에 한 줄로 저장된다.
        assertTrue(lines.text().isEmpty());
        List<File> notes = NoteStore.list(service);
        assertFalse("노트가 저장됐다", notes.isEmpty());
        String saved = NoteStore.read(notes.get(0));
        assertTrue("노트 끝에 대화가 한 AI 줄로 남는다: " + saved,
                saved.endsWith("나: 동화 들려줘\nAI: 옛날 옛적에 호랑이가 살았어요.\n"));
    }

    // ---- 3. 메인 화면: 같은 AI 줄에 이어 붙이기 ----

    @Test
    public void mainActivityAppendsContinuationToSameAiLine() {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        TextView transcript = activity.findViewById(R.id.transcriptText);

        activity.onOutputText("어느 날 커다란 ");
        activity.onOutputTextContinuation("호랑이를 만난 ");
        activity.onOutputTextContinuation("영리한 토끼가 살아남았어요.");
        assertEquals("AI: 어느 날 커다란 호랑이를 만난 영리한 토끼가 살아남았어요.",
                transcript.getText().toString());

        // 다음 발화는 새 줄에서 시작한다.
        activity.onInputText("정말?");
        activity.onOutputText("네, 맞아요.");
        assertEquals("AI: 어느 날 커다란 호랑이를 만난 영리한 토끼가 살아남았어요.\n"
                + "나: 정말?\nAI: 네, 맞아요.", transcript.getText().toString());

        // 줄이 열린 채 이어지는 조각이 오면 같은 줄에 붙는다(새 "AI:" 접두어 없음).
        activity.onOutputTextContinuation(" 그리고 ");
        activity.onOutputTextContinuation("토끼는 웃었어요.");
        assertEquals("AI: 어느 날 커다란 호랑이를 만난 영리한 토끼가 살아남았어요.\n"
                + "나: 정말?\nAI: 네, 맞아요. 그리고 토끼는 웃었어요.",
                transcript.getText().toString());
    }

    // ---- 4. 30초 동화: turnComplete 가 먼저 와도 재생이 끝날 때까지 마이크 잠금 ----

    @Test
    public void uplinkStaysMutedUntilQueuedStoryAudioFinishesPlaying() throws Exception {
        createService();
        AudioEngine engine = new AudioEngine(app);
        // 실제 트랙 없이 큐에만 소리를 쌓아 \"스트리밍은 끝났는데 아직 재생 전\"을 만든다.
        Field runningField = AudioEngine.class.getDeclaredField("running");
        runningField.setAccessible(true);
        ((AtomicBoolean) runningField.get(engine)).set(true);
        setField(service, "audio", engine);

        // 30초 동화를 5초에 다 받은 상황: 모델 발화 시작 → turnComplete 가 소리가 아직 남은 채 먼저 도착.
        service.liveListener.onModelAudio(chunk((byte) 1));
        assertTrue("모델이 말하는 중", (Boolean) field(service, "modelSpeaking"));
        @SuppressWarnings("unchecked")
        LinkedBlockingQueue<byte[]> queue =
                (LinkedBlockingQueue<byte[]>) field(engine, "commQueue");
        assertFalse("아직 재생할 조각이 큐에 있다", queue.isEmpty());
        assertTrue("모델 발화 중에는 마이크가 잠겨 있다", engine.isUplinkMuted());

        service.liveListener.onTurnComplete();
        assertTrue("turnComplete 뒤에도 echoTail 이 남는다", (Boolean) field(service, "echoTail"));
        assertTrue("turnComplete 즉시 마이크가 열리면 안 된다", engine.isUplinkMuted());

        // 꼬리 시간(1.1초)이 지나도 큐에 소리가 남아 있으면 250ms 마다 다시 확인하며 계속 잠근다.
        idleFor(MicDiagnostics.PHONE_ECHO_TAIL_MS + 100L);
        assertTrue("재생 중에는 echoTail 유지", (Boolean) field(service, "echoTail"));
        assertTrue("이야기 도중 마이크가 열렸다", engine.isUplinkMuted());
        idleFor(1000L);
        assertTrue("계속 재생 중이면 마이크를 계속 잠근다", (Boolean) field(service, "echoTail"));
        assertTrue(engine.isUplinkMuted());

        // 이제 재생이 끝났다(큐 비움, 마지막 쓰기 없음) → 다음 250ms 확인에서 닫힌다.
        queue.clear();
        idleFor(LiveSessionService.RELEASE_UPLINK_POLL_MS + 10L);
        assertFalse("재생이 끝나면 echoTail 을 푼다", (Boolean) field(service, "echoTail"));
        assertFalse("재생이 끝나면 마이크를 연다", engine.isUplinkMuted());
    }

    /**
     * 0.9.11 — W630T 안경이 SCO 없이 A2DP 로만 연결된 상황(routedToGlasses=false,
     * engine.isBluetoothOutputActive()=true)을 서비스 경로로 재현한다.
     * 0.9.10 은 이 상태를 "이어폰 풀듀플렉스"로 보아 업링크를 열어 두어, 안경 다리 스피커 소리가
     * 마이크로 들어가 "나: 서로의 특별한" 이 세 번 반복됐다. 이제 기본은 발화 중·꼬리에 잠근다.
     */
    @Test
    public void a2dpGlassesWithoutScoStillMuteUplinkDuringModelSpeech() throws Exception {
        AudioManager manager = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
        ShadowAudioManager shadowAudio = Shadows.shadowOf(manager);
        AudioDeviceInfo a2dp = AudioDeviceInfoBuilder.newBuilder()
                .setType(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP).build();
        shadowAudio.addOutputDevice(a2dp, true);

        createService();
        AudioEngine engine = new AudioEngine(app);
        assertTrue("엔진 시작", engine.start(null, false, false));
        try {
            assertTrue("A2DP 안경 출력이 잡혀 bluetoothOutputActive=true",
                    engine.isBluetoothOutputActive());
            assertFalse("SCO 안경 라우팅은 아니다", engine.isGlassesRoute());
            setField(service, "audio", engine);
            setField(service, "router", null);
            assertFalse("기본 풀듀플렉스는 꺼짐", Prefs.fullDuplex(app));

            service.liveListener.onModelAudio(chunk((byte) 7));
            assertTrue("modelSpeaking", (Boolean) field(service, "modelSpeaking"));
            assertTrue("A2DP 안경에서도 모델 발화 중에는 업링크를 잠근다",
                    engine.isUplinkMuted());

            service.liveListener.onTurnComplete();
            assertTrue("재생 꼬리 동안에도 잠근다", engine.isUplinkMuted());

            // 발화·꼬리가 모두 끝나면 다시 연다.
            setField(service, "modelSpeaking", Boolean.FALSE);
            setField(service, "echoTail", Boolean.FALSE);
            refreshUplinkMute(service);
            assertFalse("발화·꼬리 종료 후에는 연다", engine.isUplinkMuted());

            // 풀듀플렉스를 명시적으로 켰을 때만 A2DP 출력에서 발화 중에도 연다.
            Prefs.setFullDuplex(app, true);
            setField(service, "modelSpeaking", Boolean.TRUE);
            refreshUplinkMute(service);
            assertFalse("풀듀플렉스 선택 시에는 A2DP 출력에서 발화 중에도 연다",
                    engine.isUplinkMuted());
            Prefs.setFullDuplex(app, false);
            refreshUplinkMute(service);
            assertTrue("풀듀플렉스를 끄면 다시 잠근다", engine.isUplinkMuted());
        } finally {
            engine.stop();
        }
    }

    private static void refreshUplinkMute(LiveSessionService target) throws Exception {
        Method m = LiveSessionService.class.getDeclaredMethod("refreshUplinkMute");
        m.setAccessible(true);
        m.invoke(target);
    }

    /** Robolectric A2DP 출력 장치의 제품명(getProductName)을 바꿔 실제 기기 이름을 흉내 낸다. */
    private static void setBluetoothProductName(AudioDeviceInfo info, String productName)
            throws Exception {
        Field portField = AudioDeviceInfo.class.getDeclaredField("mPort");
        portField.setAccessible(true);
        Object port = portField.get(info);
        Field nameField = port.getClass().getSuperclass().getDeclaredField("mName");
        nameField.setAccessible(true);
        nameField.set(port, productName);
    }

    /**
     * 0.9.12 — 풀듀플렉스를 켜 둔 채 W630T 안경이 SCO 없이 A2DP 로만 붙어도(안경 자동 보호) 서비스는
     * 모델 발화 중·재생 꼬리에 업링크를 잠근다. 같은 조건의 일반 블루투스 이어폰(갤럭시 버즈)은
     * 풀듀플렉스를 유지해 발화 중에도 마이크를 연다.
     */
    @Test
    public void openEarGlassesA2dpStaysMutedEvenWithFullDuplexPref() throws Exception {
        AudioManager manager = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
        ShadowAudioManager shadowAudio = Shadows.shadowOf(manager);
        AudioDeviceInfo a2dp = AudioDeviceInfoBuilder.newBuilder()
                .setType(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP).build();
        setBluetoothProductName(a2dp, "W630T_A3E2");
        shadowAudio.addOutputDevice(a2dp, true);

        // 앱에 W630T 안경이 등록돼 있고 사용자가 풀듀플렉스를 켜 둔 상태다.
        Prefs.setGlasses(app, "W630T_A3E2", "AA:BB:CC:DD:EE:FF");
        Prefs.setFullDuplex(app, true);

        createService();
        AudioEngine engine = new AudioEngine(app);
        assertTrue("엔진 시작", engine.start(null, false, false));
        try {
            assertTrue("A2DP 출력이 잡혀 bluetoothOutputActive=true",
                    engine.isBluetoothOutputActive());
            assertFalse("SCO 안경 라우팅은 아니다", engine.isGlassesRoute());
            assertEquals("W630T_A3E2", engine.bluetoothOutputLabel());
            assertTrue("A2DP 출력이지만 W630T 안경으로 판정 [label="
                            + engine.bluetoothOutputLabel() + "]",
                    engine.isGlassesBluetoothOutput(Prefs.glassesName(app), Prefs.glassesAddress(app)));
            setField(service, "audio", engine);
            setField(service, "router", null);
            assertTrue("풀듀플렉스 설정은 켜져 있다", Prefs.fullDuplex(app));

            service.liveListener.onModelAudio(chunk((byte) 3));
            assertTrue("modelSpeaking", (Boolean) field(service, "modelSpeaking"));
            assertTrue("풀듀플렉스를 켜도 W630T A2DP 에서는 발화 중 업링크를 잠근다",
                    engine.isUplinkMuted());

            service.liveListener.onTurnComplete();
            assertTrue("재생 꼬리 동안에도 잠근다", engine.isUplinkMuted());

            setField(service, "modelSpeaking", Boolean.FALSE);
            setField(service, "echoTail", Boolean.FALSE);
            refreshUplinkMute(service);
            assertFalse("발화·꼬리 종료 후에는 연다", engine.isUplinkMuted());

            // 같은 풀듀플렉스 설정에서도 AG66 도 자동 보호된다.
            setBluetoothProductName(a2dp, "AG66");
            assertTrue("AG66 A2DP 를 안경으로 판정",
                    engine.isGlassesBluetoothOutput(Prefs.glassesName(app), Prefs.glassesAddress(app)));
            setField(service, "modelSpeaking", Boolean.TRUE);
            refreshUplinkMute(service);
            assertTrue("AG66 도 발화 중 업링크를 잠근다", engine.isUplinkMuted());

            // 저장해 둔 안경 이름과 지금 출력 이름이 같은 기기면(접두사에 없는 이름이어도) 안경으로 본다.
            Prefs.setGlasses(app, "My Glasses", "");
            setBluetoothProductName(a2dp, "My Glasses");
            assertTrue("저장한 안경 이름과 같은 출력 이름",
                    engine.isGlassesBluetoothOutput(Prefs.glassesName(app), Prefs.glassesAddress(app)));
            refreshUplinkMute(service);
            assertTrue("저장한 안경 이름의 기기에서도 잠근다", engine.isUplinkMuted());

            // 일반 블루투스 이어폰(갤럭시 버즈)이면 풀듀플렉스를 유지한다.
            // (앱에 안경은 등록돼 있지만 지금 소리가 나가는 기기는 버즈다.)
            Prefs.setGlasses(app, "W630T_A3E2", "AA:BB:CC:DD:EE:FF");
            setBluetoothProductName(a2dp, "Galaxy Buds3 Pro");
            assertFalse("갤럭시 버즈는 안경으로 판정하지 않는다",
                    engine.isGlassesBluetoothOutput(Prefs.glassesName(app), Prefs.glassesAddress(app)));
            refreshUplinkMute(service);
            assertFalse("갤럭시 버즈에서는 발화 중에도 마이크를 연다", engine.isUplinkMuted());
        } finally {
            Prefs.setFullDuplex(app, false);
            Prefs.setGlasses(app, "", "");
            engine.stop();
        }
    }

    @Test
    public void uplinkStaysMutedThroughTailAfterLastWrite() throws Exception {
        createService();
        AudioEngine engine = new AudioEngine(app);
        setField(service, "audio", engine);
        // turnComplete 가 오기 전에 재생이 이미 큐를 비운 뒤: 마지막 쓰기 시각만 남아 있다.
        setField(service, "modelSpeaking", Boolean.TRUE);
        service.liveListener.onTurnComplete();
        // turnComplete 뒤에도 스트리밍 조각을 계속 쓰고 있는 상황(0.9초 뒤 마지막 쓰기).
        idleFor(900L);
        Field writeField = AudioEngine.class.getDeclaredField("lastWriteAtMs");
        writeField.setAccessible(true);
        writeField.setLong(engine, android.os.SystemClock.elapsedRealtime());

        // AudioTrack 하드웨어 버퍼(1.0초)가 빠질 때까지는 마이크를 열지 않는다.
        // releaseUplink 가 꼬리 만료 시각 전에 불려도 isPlaybackActive 가 참이라 250ms 마다 미룬다.
        idleFor(700L);
        assertTrue("마지막 쓰기 뒤 꼬리 동안에는 잠금 유지", (Boolean) field(service, "echoTail"));
        assertTrue(engine.isUplinkMuted());

        // 꼬리 시간이 지나면 다음 250ms 확인에서 연다.
        idleFor(MicDiagnostics.PHONE_ECHO_TAIL_MS + 300L);
        assertFalse((Boolean) field(service, "echoTail"));
        assertFalse(engine.isUplinkMuted());
    }
}
