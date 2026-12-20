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

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 0.7.4 — 제니 목소리 끊김(jitter/underrun) 수정 검증.
 * 0.9.8 — "대답하는 목소리가 툭툭 끊겨" 수정: 버퍼 1.0초, 프리버퍼 300ms·최대 180ms,
 *          drain() 이 짧은 틈(150ms 안)을 기다렸다 이어 쓰고 인터럽트에 40ms 안에 멈춘다.
 * 0.9.9 — 0.9.8 의 write() 반환값 확인이 만든 무음 버그 수정: AudioTrack.write() 가 0 이나
 *          음수 오류를 돌려줘도 재생 스레드를 영구히 끝내지 않는다(재시도·건너뜀·복구).
 * 0.9.10 — 말 중간 끊김·자기 말 반복 수정: drain 유휴 한도 150 → 450ms(220ms 틈도 이어 씀),
 *           실제 재생 중 여부(isPlaybackActive: 재생 스레드·큐·마지막 쓰기 뒤 꼬리 1.1초) 검증.
 *
 * <ul>
 *   <li>재생 트랙 버퍼 크기: 24kHz mono PCM16 기준 약 1.0초(0.9.7의 0.5초의 2배)</li>
 *   <li>지터 프리버퍼: 목표 14,400바이트(~300ms) · 최대 대기 180ms</li>
 *   <li>프리버퍼 수집 로직: 큐에 이미 온 조각은 바로 모으고, 늦게 오는 조각은 잠깐 기다린다</li>
 *   <li>drain 이어 쓰기: 조각 사이 짧은 틈은 끊지 않고 이어 쓰고, interruptGeneration 이 바뀌면 곧바로 멈춘다</li>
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
    public void trackBufferGivesFullSecondCushion() {
        // 0.9.8 — 24kHz mono PCM16 = 초당 48,000바이트 → 48,000바이트 = 약 1.0초.
        assertEquals(48000, AudioEngine.TRACK_BUFFER_BYTES);
        double seconds = AudioEngine.TRACK_BUFFER_BYTES / 48000.0;
        assertTrue("버퍼가 1.0초 이상이어야 한다: " + seconds, seconds >= 1.0);
    }

    @Test
    public void trackBufferIsAtLeastFourTimesMinBufferAndNeverUnderOneSecond() {
        // 기기마다 다른 minBuffer 값에서도 48,000바이트(1.0초) 아래로 내려가지 않는다.
        assertEquals(48000, AudioEngine.outputBufferBytes(3840));
        assertEquals(48000, AudioEngine.outputBufferBytes(0));
        assertEquals(48000, AudioEngine.outputBufferBytes(-1));
        assertEquals(48000, AudioEngine.outputBufferBytes(8192));
        assertEquals(48000, AudioEngine.outputBufferBytes(12000));
        // 4배가 48,000바이트를 넘는 큰 minBuffer 기기에서는 4배를 쓴다.
        assertEquals(52000, AudioEngine.outputBufferBytes(13000));
    }

    @Test
    public void trackBufferIsWellAboveOldHalfSecondValue() {
        // 0.9.7 까지는 Math.max(minBuffer*4, 24000) 였다(24kHz 기준 약 0.5초).
        int oldSize = Math.max(3840 * 4, 24000);
        int newSize = AudioEngine.outputBufferBytes(3840);
        // 예전 0.5초 → 지금 1.0초 (2배).
        assertTrue(newSize >= oldSize * 2);
        assertTrue(newSize >= (int) (48000 * 1.0));
    }

    // ---- 2. 지터 프리버퍼 상수 ----

    @Test
    public void prebufferSizeAndWaitAreInBriefRange() {
        assertEquals(14400, AudioEngine.JITTER_PREBUFFER_BYTES);
        assertEquals(180, AudioEngine.JITTER_PREBUFFER_MAX_WAIT_MS);
        // 약 300ms 분량(24kHz PCM16 기준 14,400바이트)이어야 한다.
        assertEquals(300.0, AudioEngine.JITTER_PREBUFFER_BYTES / 48000.0 * 1000.0, 0.01);
        // drain() 유휴 한도·폴링 간격: 인터럽트를 40ms 안에 알아채고 450ms(0.9.10) 넘게 조용할 때만 다음 말로 넘어간다.
        assertEquals(450, AudioEngine.DRAIN_IDLE_TIMEOUT_MS);
        assertEquals(40, AudioEngine.DRAIN_POLL_STEP_MS);
        assertTrue(AudioEngine.DRAIN_POLL_STEP_MS <= 40);
        // 0.9.10 — Gemini Live 가 한 차례 안에서 보내는 150~350ms 틈을 건너뛸 수 있어야 한다.
        assertTrue(AudioEngine.DRAIN_IDLE_TIMEOUT_MS >= 400);
    }

    // ---- 3. 프리버퍼 수집 로직 ----

    @Test
    public void collectBurstFillsToTargetWhenChunksAreAlreadyQueued() throws Exception {
        LinkedBlockingQueue<byte[]> queue = new LinkedBlockingQueue<>();
        byte[] first = chunk((byte) 1);
        for (byte i = 2; i <= 9; i++) {
            queue.offer(chunk(i));
        }

        byte[] burst = AudioEngine.collectBurst(queue, first, 14400, 180);

        // first + 7조각 = 15,360바이트에서 목표(14,400)를 넘어 멈춘다(더 기다리지 않는다).
        assertEquals(1920 * 8, burst.length);
        assertEquals((byte) 1, burst[0]);
        assertEquals((byte) 2, burst[1920]);
        assertEquals((byte) 8, burst[1920 * 7]);
        // 아직 남은 조각은 큐에 그대로 있어 이어서 재생된다.
        assertEquals(1, queue.size());
        assertEquals((byte) 9, queue.poll()[0]);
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

    // ---- 3b. 0.9.8 — drain() 이어 쓰기 ----

    @Test
    public void drainContinuesAcrossBriefGapWithoutDroppingChunks() throws Exception {
        final LinkedBlockingQueue<byte[]> queue = new LinkedBlockingQueue<>();
        final AtomicLong generation = new AtomicLong(3L);
        final AtomicBoolean running = new AtomicBoolean(true);
        final List<byte[]> written = Collections.synchronizedList(new ArrayList<byte[]>());
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final AtomicLong offeredAt = new AtomicLong();
        final AtomicLong secondWriteAt = new AtomicLong();

        queue.offer(chunk((byte) 1));
        Thread producer = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    // 웹소켓 조각 사이의 짧은 틈(60ms). 0.9.7 은 여기서 drain 이 빠져나가
                    // 다음 말로 보고 collectBurst(최대 180ms)를 다시 기다렸다.
                    Thread.sleep(60L);
                    offeredAt.set(System.nanoTime());
                    queue.offer(chunk((byte) 2));
                    queue.offer(chunk((byte) 3));
                } catch (Throwable t) {
                    failure.set(t);
                }
            }
        }, "brief-gap-producer");

        AudioEngine.PcmWriter writer = new AudioEngine.PcmWriter() {
            @Override
            public boolean write(byte[] pcm) {
                if (written.size() == 1) {
                    secondWriteAt.set(System.nanoTime());
                }
                written.add(pcm);
                return true;
            }
        };

        producer.start();
        long started = System.nanoTime();
        boolean keepGoing = AudioEngine.drainQueue(queue, 3L, generation, running, writer);
        long tookMs = (System.nanoTime() - started) / 1_000_000L;
        producer.join(2000L);

        assertNull(failure.get());
        // 짧은 틈에서 drain 을 빠져나오지 않고(다음 말로 넘어가지 않고) 세 조각을 순서대로 쓴다.
        assertTrue("짧은 틈은 drain 안에서 이어 써야 한다", keepGoing);
        assertEquals(3, written.size());
        assertEquals((byte) 1, written.get(0)[0]);
        assertEquals((byte) 2, written.get(1)[0]);
        assertEquals((byte) 3, written.get(2)[0]);
        // 늦게 온 조각은 도착하자마자(≤ 폴링 간격) 쓴다 — 180ms 프리버퍼를 다시 기다리지 않는다.
        long gapDelayMs = (secondWriteAt.get() - offeredAt.get()) / 1_000_000L;
        assertTrue("늦게 온 조각이 너무 늦게 쓰였다: " + gapDelayMs + "ms", gapDelayMs >= 0L && gapDelayMs < 100L);
        // 큐가 450ms(0.9.10) 넘게 비면 drain 은 다음 말을 기다리려고 끝난다.
        assertTrue("유휴 한도보다 빨리 끝났다: " + tookMs + "ms", tookMs >= AudioEngine.DRAIN_IDLE_TIMEOUT_MS);
        assertTrue("너무 늦게 끝났다: " + tookMs + "ms", tookMs < 1000L);
    }

    @Test
    public void drainWaitsThrough220msGapWithoutExiting() throws Exception {
        // 0.9.10 — 예전 150ms 유휴 한도에서는 220ms 틈에 drain 이 빠져나가 collectBurst(180ms)를
        // 다시 기다렸다. 이제 450ms 안의 틈은 같은 차례로 보고 그 자리에서 이어 쓴다.
        final LinkedBlockingQueue<byte[]> queue = new LinkedBlockingQueue<>();
        final AtomicLong generation = new AtomicLong(7L);
        final AtomicBoolean running = new AtomicBoolean(true);
        final List<byte[]> written = Collections.synchronizedList(new ArrayList<byte[]>());
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final AtomicLong offeredAt = new AtomicLong();
        final AtomicLong secondWriteAt = new AtomicLong();

        queue.offer(chunk((byte) 1));
        Thread producer = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Thread.sleep(220L);
                    offeredAt.set(System.nanoTime());
                    queue.offer(chunk((byte) 2));
                } catch (Throwable t) {
                    failure.set(t);
                }
            }
        }, "gap-220-producer");
        AudioEngine.PcmWriter writer = new AudioEngine.PcmWriter() {
            @Override
            public boolean write(byte[] pcm) {
                if (written.size() == 1) {
                    secondWriteAt.set(System.nanoTime());
                }
                written.add(pcm);
                return true;
            }
        };

        producer.start();
        long started = System.nanoTime();
        boolean keepGoing = AudioEngine.drainQueue(queue, 7L, generation, running, writer);
        long tookMs = (System.nanoTime() - started) / 1_000_000L;
        producer.join(2000L);

        assertNull(failure.get());
        assertTrue("220ms 틈은 drain 안에서 이어 써야 한다", keepGoing);
        assertEquals("두 조각을 모두 써야 한다", 2, written.size());
        assertEquals((byte) 1, written.get(0)[0]);
        assertEquals((byte) 2, written.get(1)[0]);
        long gapDelayMs = (secondWriteAt.get() - offeredAt.get()) / 1_000_000L;
        assertTrue("220ms 뒤 조각이 너무 늦게 쓰였다: " + gapDelayMs + "ms",
                gapDelayMs >= 0L && gapDelayMs < 120L);
        // 150ms(예전 한도)에서는 빠져나갔을 시각을 넘겨서도 썼고, 450ms 뒤에 끝났다.
        assertTrue("유휴 한도보다 빨리 끝났다: " + tookMs + "ms", tookMs >= AudioEngine.DRAIN_IDLE_TIMEOUT_MS);
        assertTrue("너무 늦게 끝났다: " + tookMs + "ms", tookMs < 1500L);
    }

    @Test
    public void drainStopsPromptlyWhenInterruptGenerationChanges() throws Exception {
        final LinkedBlockingQueue<byte[]> queue = new LinkedBlockingQueue<>();
        final AtomicLong generation = new AtomicLong(9L);
        final AtomicBoolean running = new AtomicBoolean(true);
        final AtomicInteger written = new AtomicInteger();
        final AtomicReference<Boolean> result = new AtomicReference<>();
        AudioEngine.PcmWriter writer = new AudioEngine.PcmWriter() {
            @Override
            public boolean write(byte[] pcm) {
                written.incrementAndGet();
                return true;
            }
        };

        Thread drain = new Thread(new Runnable() {
            @Override
            public void run() {
                result.set(AudioEngine.drainQueue(queue, 9L, generation, running, writer));
            }
        }, "drain-interrupt-test");
        drain.start();
        Thread.sleep(40L);
        // interruptPlayback() 처럼 세대를 올리고 큐를 비운다.
        long interruptAt = System.nanoTime();
        generation.incrementAndGet();
        queue.clear();
        drain.join(2000L);

        assertFalse(drain.isAlive());
        long stopMs = (System.nanoTime() - interruptAt) / 1_000_000L;
        // 유휴 한도(150ms)까지 기다리지 않고 폴링 간격(≤40ms) 안에 빠져나와야 한다.
        assertTrue("인터럽트 뒤 drain 이 늦게 멈췄다: " + stopMs + "ms", stopMs < 120L);
        assertTrue(result.get());
        assertEquals(0, written.get());
    }

    // ---- 3c. 0.9.9 — write() 0·오류가 재생 스레드를 죽이지 않는다 ----

    @Test
    public void writePcmRetriesZeroWriteAndSucceedsWithoutKillingPlayback() {
        // 0.9.8: AudioTrack.write() 가 0 을 돌려주면 write() 가 false → startPlayer() 가 break 로
        // 재생 스레드를 영구히 끝냈다(채팅 글자만 나오고 소리가 안 나오던 버그).
        final AtomicLong generation = new AtomicLong(5L);
        final AtomicBoolean running = new AtomicBoolean(true);
        final AtomicInteger calls = new AtomicInteger();
        final AtomicInteger totalWritten = new AtomicInteger();
        AudioEngine.PcmTrackWriter writer = new AudioEngine.PcmTrackWriter() {
            @Override
            public int write(byte[] pcm, int offset, int length) {
                // 첫 두 번은 버퍼가 찬 순간처럼 0 을 돌려준다.
                if (calls.getAndIncrement() < 2) {
                    return 0;
                }
                totalWritten.addAndGet(length);
                return length;
            }
        };
        byte[] pcm = chunk((byte) 7);

        long started = System.currentTimeMillis();
        boolean keepGoing = AudioEngine.writePcm(writer, pcm, 5L, generation, running);
        long took = System.currentTimeMillis() - started;

        assertTrue("written == 0 뒤에도 재생 스레드를 살려야 한다", keepGoing);
        assertEquals("0 뒤 재시도로 조각 전체를 써야 한다", 3, calls.get());
        assertEquals(pcm.length, totalWritten.get());
        assertTrue("재시도 대기가 너무 길다: " + took + "ms", took < 1000L);
    }

    @Test
    public void interruptGenerationChangeDuringZeroRetryKeepsPlaybackThreadAlive() throws Exception {
        final AtomicLong generation = new AtomicLong(11L);
        final AtomicBoolean running = new AtomicBoolean(true);
        final AtomicInteger calls = new AtomicInteger();
        final AtomicReference<Boolean> result = new AtomicReference<>();
        AudioEngine.PcmTrackWriter writer = new AudioEngine.PcmTrackWriter() {
            @Override
            public int write(byte[] pcm, int offset, int length) {
                calls.incrementAndGet();
                return 0; // 계속 0 — 재시도 중 인터럽트가 와야 빠져나온다
            }
        };

        Thread thread = new Thread(new Runnable() {
            @Override
            public void run() {
                result.set(AudioEngine.writePcm(writer, chunk((byte) 4), 11L, generation, running));
            }
        }, "write-zero-interrupt-test");
        thread.start();
        Thread.sleep(35L);
        // interruptPlayback() 처럼 세대를 올린다.
        generation.incrementAndGet();
        long interruptedAt = System.currentTimeMillis();
        thread.join(3000L);

        assertFalse(thread.isAlive());
        assertTrue("인터럽트로 조각을 버리되 재생 스레드는 살려야 한다", result.get());
        long stopMs = System.currentTimeMillis() - interruptedAt;
        // 재시도 한도(20 × 10ms = 200ms)까지 기다리지 않고 곧바로 빠져나와야 한다.
        assertTrue("인터럽트 뒤 늦게 끝났다: " + stopMs + "ms", stopMs < 150L);
        assertTrue("인터럽트가 재시도를 일찍 끊지 않았다: calls=" + calls.get(),
                calls.get() < AudioEngine.WRITE_RETRY_MAX);
    }

    @Test
    public void writePcmSkipsChunkButKeepsThreadAliveWhenZeroRetriesRunOut() {
        final AtomicLong generation = new AtomicLong(2L);
        final AtomicBoolean running = new AtomicBoolean(true);
        final AtomicInteger calls = new AtomicInteger();
        AudioEngine.PcmTrackWriter writer = new AudioEngine.PcmTrackWriter() {
            @Override
            public int write(byte[] pcm, int offset, int length) {
                calls.incrementAndGet();
                return 0; // 계속 0
            }
        };

        boolean keepGoing = AudioEngine.writePcm(writer, chunk((byte) 1), 2L, generation, running);

        // 재시도를 다 써도 불리언 false(스레드 종료)가 아니라 true(조각만 건너뜀)를 돌려준다.
        assertTrue("재시도 소진 뒤에도 재생 스레드를 죽이면 안 된다", keepGoing);
        assertEquals(AudioEngine.WRITE_RETRY_MAX + 1, calls.get());
        assertEquals(20, AudioEngine.WRITE_RETRY_MAX);
        assertEquals(10, AudioEngine.WRITE_RETRY_SLEEP_MS);
    }

    @Test
    public void negativeWriteErrorRecoversWithoutKillingPlaybackThread() {
        final AtomicLong generation = new AtomicLong(3L);
        final AtomicBoolean running = new AtomicBoolean(true);
        final AtomicInteger calls = new AtomicInteger();
        final AtomicInteger recovers = new AtomicInteger();
        AudioEngine.PcmTrackWriter writer = new AudioEngine.PcmTrackWriter() {
            @Override
            public int write(byte[] pcm, int offset, int length) {
                int call = calls.incrementAndGet();
                if (call == 1) {
                    return android.media.AudioTrack.ERROR_DEAD_OBJECT; // -6
                }
                return length;
            }

            @Override
            public void recover() {
                recovers.incrementAndGet();
            }
        };

        // 첫 조각은 음수 오류 → 경고·복구 뒤 true(스레드 유지).
        assertTrue(AudioEngine.writePcm(writer, chunk((byte) 1), 3L, generation, running));
        assertEquals(1, recovers.get());
        // 다음 조각은 정상으로 써진다(트랙이 살아 있음).
        assertTrue(AudioEngine.writePcm(writer, chunk((byte) 2), 3L, generation, running));
        assertEquals(2, calls.get());
    }

    @Test
    public void writePcmReturnsFalseOnlyWhenRunningStopped() {
        final AtomicLong generation = new AtomicLong(4L);
        final AtomicInteger calls = new AtomicInteger();
        AudioEngine.PcmTrackWriter writer = new AudioEngine.PcmTrackWriter() {
            @Override
            public int write(byte[] pcm, int offset, int length) {
                calls.incrementAndGet();
                return length;
            }
        };

        // running 이 꺼졌을 때만 false(재생 스레드 종료).
        assertFalse(AudioEngine.writePcm(writer, chunk((byte) 1), 4L, generation,
                new AtomicBoolean(false)));
        assertEquals(0, calls.get());
    }

    // ---- 3d. 0.9.10 — 실제 재생 중 여부 (turnComplete 가 먼저 와도 마이크 잠금 유지) ----

    @Test
    public void playbackActiveWhileThreadPlayingOrQueueHasChunks() {
        // 재생 스레드가 조각을 쓰거나 drain 중이면 활성
        assertTrue(AudioEngine.playbackActive(true, false, false, false, 0L, 1000L, 1100L));
        assertTrue(AudioEngine.playbackActive(false, true, false, false, 0L, 1000L, 1100L));
        // 아직 쓰지 않고 큐에 쌓여 있는 조각이 있으면 활성
        assertTrue(AudioEngine.playbackActive(false, false, true, false, 0L, 1000L, 1100L));
        assertTrue(AudioEngine.playbackActive(false, false, false, true, 0L, 1000L, 1100L));
        // 다 비었고 마지막 쓰기도 없으면 비활성
        assertFalse(AudioEngine.playbackActive(false, false, false, false, 0L, 1000L, 1100L));
    }

    @Test
    public void playbackActiveKeepsTailAfterLastWrite() {
        long lastWrite = 5000L;
        long tail = MicDiagnostics.PHONE_ECHO_TAIL_MS;
        // 꼬리 시간이 AudioTrack 버퍼(48,000바이트 = 약 1.0초)보다 길어야 한다.
        assertEquals(1100L, tail);
        assertTrue(tail >= AudioEngine.TRACK_BUFFER_BYTES / 48L);
        // 마지막 쓰기 직후·꼬리 안: 활성(마이크 잠금 유지)
        assertTrue(AudioEngine.playbackActive(false, false, false, false, lastWrite, lastWrite + 1L, tail));
        assertTrue(AudioEngine.playbackActive(false, false, false, false, lastWrite, lastWrite + tail - 1L, tail));
        // 꼬리 시간이 지나면 비활성(마이크 언락)
        assertFalse(AudioEngine.playbackActive(false, false, false, false, lastWrite, lastWrite + tail, tail));
        assertFalse(AudioEngine.playbackActive(false, false, false, false, lastWrite, lastWrite + tail + 500L, tail));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void engineIsPlaybackActiveReflectsQueuePlayingAndLastWrite() throws Exception {
        AudioEngine engine = new AudioEngine(app);
        long tail = MicDiagnostics.PHONE_ECHO_TAIL_MS;
        assertFalse("아무것도 재생하지 않으면 비활성", engine.isPlaybackActive(1000L, tail));

        // 큐에 조각이 남아 있으면 활성
        Field queueField = AudioEngine.class.getDeclaredField("commQueue");
        queueField.setAccessible(true);
        LinkedBlockingQueue<byte[]> queue = (LinkedBlockingQueue<byte[]>) queueField.get(engine);
        queue.offer(chunk((byte) 1));
        assertTrue("대기 중인 조각이 있으면 활성", engine.isPlaybackActive(1000L, tail));
        queue.clear();
        assertFalse(engine.isPlaybackActive(1000L, tail));

        // 재생 스레드가 쓰는 중이면 활성
        Field playingField = AudioEngine.class.getDeclaredField("commPlaying");
        playingField.setAccessible(true);
        playingField.setBoolean(engine, true);
        assertTrue("재생 스레드가 쓰는 중이면 활성", engine.isPlaybackActive(1000L, tail));
        playingField.setBoolean(engine, false);

        // 미디어 트랙(통역 상대방)도 같은 규칙
        Field mediaField = AudioEngine.class.getDeclaredField("mediaPlaying");
        mediaField.setAccessible(true);
        mediaField.setBoolean(engine, true);
        assertTrue("미디어 트랙 재생 중이면 활성", engine.isPlaybackActive(1000L, tail));
        mediaField.setBoolean(engine, false);

        // 마지막 쓰기 뒤 꼬리 시간 안이면 활성, 지나면 비활성
        Field writeField = AudioEngine.class.getDeclaredField("lastWriteAtMs");
        writeField.setAccessible(true);
        writeField.setLong(engine, 1000L);
        assertTrue("마지막 쓰기 뒤 꼬리 안이면 활성", engine.isPlaybackActive(1000L + tail - 1L, tail));
        assertFalse("마지막 쓰기 뒤 꼬리가 지나면 비활성", engine.isPlaybackActive(1000L + tail, tail));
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
