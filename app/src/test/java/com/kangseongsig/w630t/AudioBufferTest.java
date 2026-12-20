package com.kangseongsig.w630t;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.view.View;
import android.widget.EditText;
import android.widget.Spinner;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 0.7.4 — 제니 목소리 끊김(jitter/underrun) 수정 검증.
 *
 * <ul>
 *   <li>재생 트랙 버퍼 크기: 24kHz mono PCM16 기준 약 0.5초(예전 0.17초의 3배 이상)</li>
 *   <li>지터 프리버퍼: 목표 9,600바이트(~200ms) · 최대 대기 120ms</li>
 *   <li>프리버퍼 수집 로직: 큐에 이미 온 조각은 바로 모으고, 늦게 오는 조각은 잠깐 기다린다</li>
 *   <li>기본 모델 gemini-3.8-live 와 예전 gemini-live-1 저장값의 한 번 마이그레이션</li>
 * </ul>
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class AudioBufferTest {

    private Context app;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
    }

    // ---- 1. 재생 트랙 버퍼 ----

    @Test
    public void trackBufferGivesHalfSecondCushion() {
        // 24kHz mono PCM16 = 초당 48,000바이트 → 24,000바이트 = 약 0.5초.
        assertEquals(24000, AudioEngine.TRACK_BUFFER_BYTES);
        double seconds = AudioEngine.TRACK_BUFFER_BYTES / 48000.0;
        assertTrue("버퍼가 0.5초 이상이어야 한다: " + seconds, seconds >= 0.5);
    }

    @Test
    public void trackBufferIsAtLeastFourTimesMinBufferAndNeverUnderHalfSecond() {
        // 기기마다 다른 minBuffer 값에서도 24,000바이트 아래로 내려가지 않는다.
        assertEquals(24000, AudioEngine.outputBufferBytes(3840));
        assertEquals(24000, AudioEngine.outputBufferBytes(0));
        assertEquals(24000, AudioEngine.outputBufferBytes(-1));
        // 큰 minBuffer 기기에서는 4배를 쓴다.
        assertEquals(32768, AudioEngine.outputBufferBytes(8192));
        assertEquals(40000, AudioEngine.outputBufferBytes(10000));
    }

    @Test
    public void trackBufferIsWellAboveOldSeventeenMillisecondsValue() {
        // 0.7.3 까지는 Math.max(minBuffer*2, 8192) 였다(24kHz 기준 약 0.17초).
        int oldSize = Math.max(3840 * 2, 8192);
        int newSize = AudioEngine.outputBufferBytes(3840);
        // 예전 0.17초 → 지금 0.5초 (약 3배).
        assertTrue(newSize >= oldSize * 2);
        assertTrue(newSize >= (int) (48000 * 0.5));
    }

    // ---- 2. 지터 프리버퍼 상수 ----

    @Test
    public void prebufferSizeAndWaitAreInBriefRange() {
        assertEquals(9600, AudioEngine.JITTER_PREBUFFER_BYTES);
        assertEquals(120, AudioEngine.JITTER_PREBUFFER_MAX_WAIT_MS);
        // 150~200ms 분량(24kHz PCM16 기준 7,200~9,600바이트) 안이어야 한다.
        assertTrue(AudioEngine.JITTER_PREBUFFER_BYTES >= 7200);
        assertTrue(AudioEngine.JITTER_PREBUFFER_BYTES <= 9600);
    }

    // ---- 3. 프리버퍼 수집 로직 ----

    @Test
    public void collectBurstFillsToTargetWhenChunksAreAlreadyQueued() throws Exception {
        LinkedBlockingQueue<byte[]> queue = new LinkedBlockingQueue<>();
        byte[] first = chunk((byte) 1);
        for (byte i = 2; i <= 6; i++) {
            queue.offer(chunk(i));
        }

        byte[] burst = AudioEngine.collectBurst(queue, first, 9600, 120);

        // first + 4조각 = 9,600바이트에서 멈춘다(더 기다리지 않는다).
        assertEquals(9600, burst.length);
        assertEquals((byte) 1, burst[0]);
        assertEquals((byte) 2, burst[1920]);
        assertEquals((byte) 5, burst[1920 * 4]);
        // 아직 남은 조각은 큐에 그대로 있어 이어서 재생된다.
        assertEquals(1, queue.size());
        assertEquals((byte) 6, queue.poll()[0]);
    }

    @Test
    public void collectBurstWaitsBrieflyForLateChunk() throws Exception {
        final LinkedBlockingQueue<byte[]> queue = new LinkedBlockingQueue<>();
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread producer = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Thread.sleep(30L);
                    queue.offer(chunk((byte) 9));
                } catch (Throwable t) {
                    failure.set(t);
                }
            }
        }, "late-chunk");
        producer.start();

        byte[] burst = AudioEngine.collectBurst(queue, chunk((byte) 1), 9600, 150);
        producer.join(2000L);

        assertNull(failure.get());
        // 늦게 온 조각까지 모아 한 덩어리로 만든다.
        assertEquals(1920 * 2, burst.length);
        assertEquals((byte) 1, burst[0]);
        assertEquals((byte) 9, burst[1920]);
    }

    @Test
    public void collectBurstGivesUpWhenNothingArrives() throws Exception {
        LinkedBlockingQueue<byte[]> queue = new LinkedBlockingQueue<>();
        byte[] first = chunk((byte) 3);

        long started = System.currentTimeMillis();
        byte[] burst = AudioEngine.collectBurst(queue, first, 9600, 60);
        long took = System.currentTimeMillis() - started;

        // 첫 조각만으로 시작하고(말이 늦게 들리지 않게), 무한정 기다리지 않는다.
        assertArrayEquals(first, burst);
        assertTrue("대기가 너무 길다: " + took + "ms", took < 1000L);
    }

    @Test
    public void collectBurstHandlesEmptyFirstChunk() throws Exception {
        LinkedBlockingQueue<byte[]> queue = new LinkedBlockingQueue<>();
        queue.offer(chunk((byte) 4));
        byte[] burst = AudioEngine.collectBurst(queue, new byte[0], 9600, 120);
        assertEquals(1920, burst.length);
        assertEquals((byte) 4, burst[0]);
    }

    // ---- 4. 기본 모델·마이그레이션 ----

    @Test
    public void defaultModelIsGemini38() {
        assertEquals("gemini-3.8-live", Prefs.DEFAULT_MODEL);
        assertEquals("gemini-3.8-live", Prefs.FALLBACK_MODEL);
        assertEquals("gemini-live-1", Prefs.LEGACY_MODEL);
        assertEquals("gemini-3.8-live", Prefs.model(app));
    }

    @Test
    public void legacyStoredModelIsMigratedOnceAndLaterChoiceIsKept() {
        // 0.7.3 까지 기본값이던 gemini-live-1 이 저장돼 있으면 한 번 새 기본값으로 옮긴다.
        // (0.7.3 앱이 직접 저장해 둔 상태를 그대로 만든다)
        Prefs.get(app).edit().putString("model", Prefs.LEGACY_MODEL).apply();
        assertFalse(Prefs.modelMigrated(app));
        assertEquals("gemini-3.8-live", Prefs.model(app));
        assertTrue(Prefs.modelMigrated(app));

        // 그 뒤 설정 화면에서 사용자가 직접 gemini-live-1 을 골라 저장하면 그 선택은 그대로 둔다.
        Prefs.setModel(app, Prefs.LEGACY_MODEL);
        assertEquals("gemini-live-1", Prefs.model(app));

        // 다른 모델도 건드리지 않는다.
        Prefs.setModel(app, "gemini-live-2.5-flash-native-audio");
        assertEquals("gemini-live-2.5-flash-native-audio", Prefs.model(app));
    }

    @Test
    public void savingLegacyModelOnFreshInstallIsHonored() {
        // 마이그레이션 전에(새로 설치한 뒤) 사용자가 직접 gemini-live-1 을 고른 경우도 그대로 쓴다.
        Prefs.setModel(app, Prefs.LEGACY_MODEL);
        assertEquals("gemini-live-1", Prefs.model(app));
    }

    @Test
    public void emptyStoredModelFallsBackToGemini38() {
        Prefs.setModel(app, "   ");
        assertEquals("gemini-3.8-live", Prefs.model(app));
    }

    @Test
    public void modelListPutsGemini38First() {
        String[] models = app.getResources().getStringArray(R.array.models);
        // 0.9.7 — 모델 목록은 gemini-3.8-live 와 직접 입력 두 개만 둔다.
        assertEquals(2, models.length);
        assertEquals("gemini-3.8-live", models[0]);
        // 마지막 항목은 직접 입력 칸이다(설정 화면이 index 로 판단한다).
        assertEquals("직접 입력", models[models.length - 1]);
        for (String model : models) {
            assertNotEquals("gemini-live-1", model);
            assertNotEquals("gemini-live-2.5-flash-native-audio", model);
            assertNotEquals("gemini-4-live", model);
        }
    }

    // ---- 4b. 설정 화면 모델 스피너 (0.9.7 — 두 항목) ----

    @Test
    public void settingsModelSpinnerHasTwoItemsAndHidesCustomInputForDefault() {
        SettingsActivity activity = Robolectric.buildActivity(SettingsActivity.class).setup().get();
        Spinner spinner = activity.findViewById(R.id.modelSpinner);
        EditText custom = activity.findViewById(R.id.customModelInput);
        assertNotNull(spinner);
        assertNotNull(custom);
        assertEquals(2, spinner.getAdapter().getCount());
        assertEquals("gemini-3.8-live", spinner.getAdapter().getItem(0));
        assertEquals("직접 입력", spinner.getAdapter().getItem(1));
        assertEquals(0, spinner.getSelectedItemPosition());
        assertEquals(View.GONE, custom.getVisibility());
    }

    @Test
    public void settingsSavesGemini38AndCustomModelFromTwoItemSpinner() {
        Prefs.setApiKey(app, "test-key");
        SettingsActivity activity = Robolectric.buildActivity(SettingsActivity.class).setup().get();
        Spinner spinner = activity.findViewById(R.id.modelSpinner);
        EditText custom = activity.findViewById(R.id.customModelInput);

        // 0번 항목을 고르면 gemini-3.8-live 가 저장된다.
        spinner.setSelection(0);
        activity.findViewById(R.id.saveButton).performClick();
        assertEquals("gemini-3.8-live", Prefs.model(app));

        // 마지막 항목(직접 입력)에서는 입력한 모델 이름이 저장된다.
        spinner.setSelection(1);
        custom.setText("my-custom-model");
        activity.findViewById(R.id.saveButton).performClick();
        assertEquals("my-custom-model", Prefs.model(app));
    }

    @Test
    public void settingsShowsRemovedLegacyModelAsCustomInput() {
        // 예전에 저장된 gemini-live-1 은 목록에 없어도 직접 입력 칸에 그대로 보이고 보존된다.
        Prefs.setModel(app, "gemini-live-1");
        SettingsActivity activity = Robolectric.buildActivity(SettingsActivity.class).setup().get();
        Spinner spinner = activity.findViewById(R.id.modelSpinner);
        EditText custom = activity.findViewById(R.id.customModelInput);
        assertEquals(1, spinner.getSelectedItemPosition());
        assertEquals("gemini-live-1", custom.getText().toString());
        assertEquals("gemini-live-1", Prefs.model(app));
    }

    // ---- 5. 자동 폴백 판단 ----

    @Test
    public void fallbackOnlyFromLegacyModelAndOnlyOnce() {
        assertTrue(GeminiLiveClient.canFallbackModel("gemini-live-1", false));
        assertFalse(GeminiLiveClient.canFallbackModel("gemini-live-1", true));
        assertFalse(GeminiLiveClient.canFallbackModel("gemini-3.8-live", false));
        assertFalse(GeminiLiveClient.canFallbackModel("gemini-live-2.5-flash-native-audio", false));
        assertFalse(GeminiLiveClient.canFallbackModel(null, false));
        assertFalse(GeminiLiveClient.canFallbackModel("", false));
    }

    // ---- 6. 시작 전 호출 안전성 ----

    @Test
    public void playAndInterruptAreSafeBeforeStart() {
        AudioEngine engine = new AudioEngine(app);
        engine.play(null);
        engine.play(new byte[0]);
        engine.play(chunk((byte) 1));
        engine.interruptPlayback();
        engine.setOutputRoute(AudioEngine.OUTPUT_MEDIA);
        engine.setOutputRoute(AudioEngine.OUTPUT_COMM);
        assertEquals(AudioEngine.OUTPUT_COMM, engine.outputRoute());
        engine.stop();
    }

    /** 40ms 분량(24kHz mono PCM16, 1,920바이트)을 첫 바이트로 구분해 만든다. */
    private static byte[] chunk(byte marker) {
        byte[] pcm = new byte[1920];
        pcm[0] = marker;
        pcm[1] = marker;
        return pcm;
    }
}
