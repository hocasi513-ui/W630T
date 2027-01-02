package com.kangseongsig.w630t;

import android.content.Context;
import android.graphics.BitmapFactory;
import android.os.SystemClock;
import android.util.Log;

import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * W630T 안경 카메라로 사진을 찍어 앱으로 가져온다.
 *
 * 안경 앱(SDK) 없이 BLE 명령만으로 동작한다. 순서는 이렇다.
 *   1) 안경 BLE 연결 (서비스 de5bf728, 쓰기 de5bf72a, 알림 de5bf729)
 *   2) 사진 화질 지정 + 사진 찍기 명령 (opcode 0x41, {02,01,06,q,q} → {02,01,01})
 *   3) 안경이 알려 주는 사진을 조각(0xFD)으로 하나씩 받아 JPEG 으로 잇기
 *
 * 조각 요청 형식은 {01, indexLo, indexHi} 이고, 응답 프레임의 7~8바이트가 전체 조각 수,
 * 9~10바이트가 이 조각 번호, 11바이트부터가 사진 바이트다.
 */
public class GlassesCamera {

    private static final String TAG = "GlassesCamera";

    /** 진행 단계. step 은 1(연결) ~ 4(Gemini 에게 묻기) 으로 쓰인다. */
    public interface Stage {
        void onStage(int step, String text, int percent);
    }

    public interface Callback {
        void onPhoto(byte[] jpeg);

        void onError(String message);
    }

    private static final AtomicBoolean BUSY = new AtomicBoolean(false);

    private static final long LINK_TIMEOUT_MS = 18_000L;
    /**
     * 0.9.19 — 촬영 명령 뒤 사진 준비 알림(0x73 type 0x02)이 오지 않을 때만 기다리는 안전 폴백(4초).
     * Prism Pro 처럼 0x73 type 0x02(사진 준비)가 오면 이 4초를 기다리지 않고 즉시 download() 로
     * 넘어가고, 알림이 끝내 오지 않는 펌웨어에서만 4초 뒤 그대로 진행한다.
     */
    static final long PHOTO_READY_WAIT_MS = 4_000L;
    /**
     * 0.9.21 — 화질 지정 명령을 실제로 보낸 경우에만 그 뒤 촬영 명령까지 기다리는 간격.
     * 0.9.19~0.9.20 의 150ms 에서 v0.9.15 안정값 250ms 로 되돌렸다(안경이 화질을 적용할 여유).
     * 같은 화질이면 화질 명령과 이 대기 모두 생략하고 곧바로 촬영 명령만 보낸다(Prism Pro 와 같음).
     */
    static final long QUALITY_SETTLE_MS = 250L;
    /**
     * 0.9.18 — 전송이 멈췄다고 보고 누락 조각을 재요청하기까지 기다리는 시간
     * (v0.9.15의 3초로 원복).
     */
    static final long TRANSFER_STALL_MS = 3_000L;
    private static final long TRANSFER_DEADLINE_MS = 90_000L;
    /**
     * 0.9.19 — 일반(순차) 수신에서 한 번에 미리 요청해 두는 조각 수.
     * Prism Pro(1.0.0.24)의 0xFD 수집 코드(s5.C2501m)는 창 없이, 조각을 받을 때마다 바로
     * 다음 번호 1개만 요청한다(M(index + 1)). 0.9.16 에서 8로 늘렸더니 W630T 안경의 BLE 수신
     * 버퍼가 넘쳐 첫 조각만 오고 끊겼고 4에서도 실기기 전송이 불안정했으므로, 같은 안경에서
     * 검증된 Prism Pro 와 같은 값 1을 쓴다(빠진 조각은 TRANSFER_STALL_MS 뒤 Recovery 직접 재요청).
     * 버스트 모드(burstMode == true)에서는 이 창을 아예 쓰지 않고 안경이 연속으로 밀어 준다.
     */
    static final int AHEAD = 1;
    /** 프레임 큐를 들여다보는 최대 간격. */
    static final long POLL_STEP_MS = 250L;
    private static final int MAX_IMAGE_BYTES = 4 * 1024 * 1024;
    /**
     * 안경이 빈 전송 세션(total == 0)을 닫았다고 알려 올 때 다시 시도할 수 있는 최대 횟수.
     * 0.9.21 — 12 → 20(빈 세션마다 400ms 대기 → 약 8초 여유). 0x73 type 2 로 일찍 들어갔을 때도
     * 안경이 JPEG 저장을 마칠 시간을 충분히 준다.
     */
    static final int MAX_EMPTY_SESSIONS = 20;

    /**
     * 1.0.12 — 연속 촬영 쿨다운: 이전 촬영이 끝난 뒤 최소 이만큼은 지나야 다음 촬영 명령을 보낸다.
     * 실기기 v1.0.11에서 첫 촬영 직후 이어진 두 번째 촬영이 0x41 020101FFFF 로 실패해, 직후
     * 재촬영에는 안경 카메라가 다시 준비될 시간을 준다.
     */
    static final long CAPTURE_COOLDOWN_MS = 1_100L;
    /** 1.0.12 — 마지막 촬영이 끝난 시각(없으면 0). SystemClock.elapsedRealtime 기준. */
    private static volatile long lastCaptureFinishedAtMs = 0L;
    /**
     * 1.0.13 — 촬영이 끝난 연결을 그대로 다시 쓰면 안경 카메라가 바빠(0x41 020101FFFF) 셔터를
     * 또 눌러 사진이 여러 장 찍히므로, 다음 촬영은 반드시 깨끗한 GATT 연결에서 시작한다.
     * 그 닫기(closeGatt) → 새 연결 전 안정화 대기.
     */
    static final long FRESH_GATT_SETTLE_MS = 650L;
    /** 1.0.13 — 촬영을 마친 연결은 다음 촬영 전에 끊었다 새로 열어야 하는지 기억한다. */
    private static final FreshGattState FRESH_GATT = new FreshGattState();

    /** 0.9.19 — 마지막으로 안경에 적용한 사진 화질 기억(매 촬영 화질 명령 생략용). */
    private static final QualityState QUALITY_STATE = new QualityState();

    /**
     * 1.0.12 — 이전 촬영 종료 시각으로부터 남은 쿨다운(ms). 이전 촬영이 없으면 0.
     * 안드로이드 API 에 기대지 않는 순수 자바라 단위 시험으로 그대로 검증한다.
     */
    static long cooldownRemainingMs(long lastFinishedAtMs, long nowMs) {
        if (lastFinishedAtMs <= 0L) {
            return 0L;
        }
        long elapsed = nowMs - lastFinishedAtMs;
        if (elapsed < 0L) {
            return CAPTURE_COOLDOWN_MS;
        }
        return Math.max(0L, CAPTURE_COOLDOWN_MS - elapsed);
    }

    public static boolean isBusy() {
        return BUSY.get();
    }

    /** 1.0.14 — 마지막 촬영(또는 물리 버튼 사진 수신)이 끝난 시각(elapsedRealtime, 없으면 0). */
    static long lastCaptureFinishedAt() {
        return lastCaptureFinishedAtMs;
    }

    /** 0.9.19 — 안경 BLE 연결이 끊기거나 새로 붙을 때 마지막 적용 화질 기억을 지운다. */
    static void resetAppliedQuality() {
        QUALITY_STATE.reset();
    }

    /**
     * 1.0.13 — 촬영 한 번이 끝나면 그 연결은 '더러운 연결'이 된다(안경이 같은 연결에서 이어진
     * 촬영을 020101FFFF 로 거절하면서도 셔터는 눌러 사진이 여러 장 찍혔다). 다음 촬영은
     * closeGatt() 로 끊고 새 연결을 열어야 하며, 그 판단을 이 작은 상태 객체가 맡는다.
     * 안드로이드 API 에 기대지 않는 순수 자바라 단위 시험으로 그대로 검증한다.
     */
    static final class FreshGattState {

        private volatile boolean needsFreshGatt;

        /** 이번 연결에서 촬영을 마쳤다 — 다음 촬영 전에 GATT 를 새로 열어야 한다. */
        void markCaptured() {
            needsFreshGatt = true;
        }

        /** 새 연결을 열 준비(또는 새 연결 확보)를 마쳤다 — 다음 촬영은 이 연결에서 바로 한다. */
        void markFresh() {
            needsFreshGatt = false;
        }

        /** 다음 촬영 전에 GATT 를 끊고 새로 연결해야 하는지. */
        boolean needsFreshGatt() {
            return needsFreshGatt;
        }
    }

    /** 사진 한 장을 찍어 콜백으로 넘긴다. 이미 찍는 중이면 false. */
    public static boolean capture(final Context context, final int quality,
                                  final Stage stage, final Callback callback) {
        if (!BUSY.compareAndSet(false, true)) {
            stage.onStage(0, "이미 사진을 찍고 있습니다. 끝날 때까지 기다려 주세요.", 0);
            return false;
        }
        Thread worker = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    byte[] jpeg = new Runner(context.getApplicationContext(), quality, stage).run();
                    callback.onPhoto(jpeg);
                } catch (Exception e) {
                    Log.w(TAG, "capture failed", e);
                    callback.onError(e.getMessage() == null ? "사진을 가져오지 못했습니다." : e.getMessage());
                } finally {
                    BUSY.set(false);
                }
            }
        }, "glasses-photo");
        worker.start();
        return true;
    }

    /**
     * 1.0.15 — "사진 찍어 줘" 처럼 안경으로 원본만 찍어 두는 촬영의 결과를 받는 콜백.
     * 저화질 BLE 썸네일(0xFD)은 받지 않으므로 JPEG 바이트 대신 촬영 성공 여부만 알린다.
     */
    public interface ShutterOnlyCallback {
        /** @param confirmed 0x73 사진 준비 알림까지 받아 촬영이 확인됐으면 true, 4초 안에 알림이 없었으면 false */
        void onDone(boolean confirmed);

        void onError(String message);
    }

    /**
     * 1.0.15 — 안경 메모리에 원본만 찍어 둔다(0x41 셔터 명령만 보내고 0xFD 썸네일은 받지 않는다).
     *
     * <p>v1.0.14 실기기에서 BLE 0xFD 로 받는 사진은 512×288(21~28KB) 썸네일뿐이고 Wi-Fi 로 받는
     * 원본은 600KB+ 다. 그래서 말로 "사진 찍어 줘" 하면 갤러리에 썸네일을 저장하지 않고, v1.0.13 의
     * 깨끗한 촬영 흐름(쿨다운 · {@link FreshGattState} · {@link CaptureRetry})을 그대로 써서
     * 0x41 화질·셔터 명령만 보내 안경 메모리에 원본을 찍게 한다. 원본은 나중에 "사진 가져와"로
     * {@link GlassesWifiImporter} 가 일괄로 받는다.
     *
     * <p>이미 다른 촬영·가져오기로 바쁘면 false. 성공하면 콜백으로 알린다.
     */
    public static boolean captureToGlassesMemory(final Context context, final int quality,
                                                 final Stage stage,
                                                 final ShutterOnlyCallback callback) {
        if (!BUSY.compareAndSet(false, true)) {
            stage.onStage(0, "이미 사진을 찍고 있습니다. 끝날 때까지 기다려 주세요.", 0);
            return false;
        }
        Thread worker = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    boolean confirmed = new Runner(context.getApplicationContext(), quality, stage)
                            .runCaptureOnly();
                    callback.onDone(confirmed);
                } catch (Exception e) {
                    Log.w(TAG, "shutter-only capture failed", e);
                    callback.onError(e.getMessage() == null
                            ? "사진을 찍지 못했습니다." : e.getMessage());
                } finally {
                    BUSY.set(false);
                }
            }
        }, "glasses-shutter-snap");
        worker.start();
        return true;
    }

    private static final class Runner {

        private final Context context;
        private final int quality;
        private final Stage stage;
        private final GlassesBle ble;
        private final LinkedBlockingQueue<HeyCyanProtocol.Frame> frames = new LinkedBlockingQueue<>();
        private final HeyCyanProtocol.FrameReader reader = new HeyCyanProtocol.FrameReader();
        /** 0.9.21 — 촬영~전송 중 받은 안경 BLE 신호 진단(실패 오류 문구에 요약으로 붙인다). */
        private final Diagnostics diag = new Diagnostics();

        Runner(Context context, int quality, Stage stage) {
            this.context = context;
            this.quality = quality;
            this.stage = stage;
            this.ble = GlassesBle.get(context);
        }

        byte[] run() throws Exception {
            ble.setNotifyListener(new GlassesBle.NotifyListener() {
                @Override
                public void onNotify(byte[] value) {
                    List<HeyCyanProtocol.Frame> parsed = reader.feed(value);
                    for (HeyCyanProtocol.Frame frame : parsed) {
                        frames.offer(frame);
                    }
                }
            });
            try {
                // 1.0.12 — 직전 촬영이 끝난 지 얼마 안 됐으면 안경 카메라가 준비될 시간을 준다.
                long cooldown = cooldownRemainingMs(lastCaptureFinishedAtMs,
                        SystemClock.elapsedRealtime());
                if (cooldown > 0) {
                    stage.onStage(1, "1/4 안경 카메라 준비 중…", 5);
                    Thread.sleep(cooldown);
                }
                // 1.0.13 — 직전 촬영에 쓴 연결은 안경 카메라가 바빠 다음 촬영을 거절(020101FFFF)
                // 하면서도 셔터를 다시 눌러 사진이 여러 장 찍혔다. 다음 촬영은 link() 직전에
                // GATT 를 완전히 끊어(closeGatt + QUALITY_STATE 리셋 + 짧은 안정화) 새 연결에서
                // 시작한다 — v1.0.11·v1.0.12 에서 첫 촬영이 한 방에 성공하던 그 깨끗한 연결이다.
                if (FRESH_GATT.needsFreshGatt()) {
                    stage.onStage(1, "1/4 안경 연결을 새로 잡는 중…", 8);
                    frames.clear();
                    reader.reset();
                    ble.closeGatt();
                    resetAppliedQuality();
                    Thread.sleep(FRESH_GATT_SETTLE_MS);
                    FRESH_GATT.markFresh();
                }
                // 1.0.13 — 020101FFFF 가 확정되면 CaptureRetry 가 GATT 재연결 뒤 딱 한 번만
                // 다시 찍는다(같은 연결 헛재시도 없음 → 셔터는 최대 2번).
                return new CaptureRetry().execute(new CaptureRetry.Attempt() {
                    @Override
                    public byte[] run(int attemptNo) throws Exception {
                        // 1차는 위에서 연 깨끗한 연결, 2차는 reconnect 훅이 끊은 뒤 link() 가 새로 연다.
                        link();
                        boolean burstMode = shoot();
                        return download(burstMode);
                    }
                }, new CaptureRetry.Hooks() {
                    @Override
                    public void onStage(int step, String text, int percent) {
                        stage.onStage(step, text, percent);
                    }

                    @Override
                    public void sleep(long ms) throws InterruptedException {
                        Thread.sleep(ms);
                    }

                    @Override
                    public void reconnect() {
                        // 1.0.13 — 기존 GATT 를 disconnect()+close() 로 완전히 닫고 화질 기억도 지운다.
                        // (closeGatt 안에서 GlassesCamera.resetAppliedQuality() 호출)
                        frames.clear();
                        reader.reset();
                        ble.closeGatt();
                        resetAppliedQuality();
                        FRESH_GATT.markFresh();
                    }
                });
            } finally {
                ble.setNotifyListener(null);
                lastCaptureFinishedAtMs = SystemClock.elapsedRealtime();
                // 1.0.13 — 이 연결은 이제 촬영을 마쳤으니 다음 촬영은 새 연결에서 시작한다.
                FRESH_GATT.markCaptured();
            }
        }

        /** 1단계: 안경 연결. */
        private void link() throws Exception {
            stage.onStage(1, "1/4 안경 연결 중…", 5);
            final Object lock = new Object();
            final boolean[] result = new boolean[] {false};
            final String[] message = new String[] {""};
            GlassesBle.LinkListener listener = new GlassesBle.LinkListener() {
                @Override
                public void onLink(boolean ready, String text) {
                    synchronized (lock) {
                        result[0] = ready;
                        message[0] = text;
                        lock.notifyAll();
                    }
                }
            };
            ble.ensureConnected(listener);
            synchronized (lock) {
                long deadline = System.currentTimeMillis() + LINK_TIMEOUT_MS;
                while (message[0].isEmpty() && System.currentTimeMillis() < deadline) {
                    lock.wait(500);
                }
            }
            if (!result[0]) {
                throw new IllegalStateException(message[0].isEmpty()
                        ? "안경 연결 시간이 초과되었습니다. 안경 전원을 켜고 설정에서 [안경 찾기]를 먼저 해 주세요."
                        : message[0]);
            }
            // 알림 사용 설정(CCCD)과 MTU 교환이 끝날 틈을 조금 준다.
            Thread.sleep(400);
            stage.onStage(1, "1/4 안경 연결됨", 20);
        }

        /**
         * 2단계: 화질 지정(마지막으로 적용한 화질과 다를 때만) + 사진 찍기 명령.
         *
         * 0.9.19 — Prism Pro 처럼 안경의 사진 준비 알림(0x73 type 0x02)이 오면 4초를 기다리지
         * 않고 즉시 download() 로 넘어간다. 알림의 payload[5] == 1 이면 버스트(연속 푸시) 모드다.
         * 0x73 type 0x02 가 끝내 오지 않으면 PHOTO_READY_WAIT_MS(4,000ms) 안전 폴백 뒤 일반 모드로 받는다.
         * 카메라 상태 보고(0x41)는 로그만 남기고 기다림을 줄이지 않는다(0.9.18 유지).
         *
         * 1.0.12 — 0x41 보고가 촬영 실패/바쁨({@code 02 01 01 FF FF})이면 짧은 유예(FAILURE_GRACE_MS)
         * 동안만 사진 준비 알림·조각을 더 살펴보고, 끝내 오지 않으면 CaptureFailedException 을 던져
         * 12초 빈 세션 대기 없이 CaptureRetry 의 재촬영 분기로 넘긴다.
         *
         * @return 버스트(연속 푸시) 모드인지
         */
        private boolean shoot() throws Exception {
            stage.onStage(2, "2/4 사진 찍는 중…", 30);
            frames.clear();
            reader.reset();
            // 0.9.19 — 화질 명령은 마지막으로 안경에 적용한 화질과 다를 때만 보낸다(중복 생략).
            if (QUALITY_STATE.needsSend(quality)) {
                ble.write(HeyCyanProtocol.photoQualityFrame(quality));
                Thread.sleep(QUALITY_SETTLE_MS);
                QUALITY_STATE.markApplied(quality);
            }
            ble.write(HeyCyanProtocol.shutterFrame());

            ReadyWait wait = new ReadyWait(System.currentTimeMillis());
            while (true) {
                long step = wait.pollWaitMs(System.currentTimeMillis());
                HeyCyanProtocol.Frame frame = frames.poll(Math.max(0L, step), TimeUnit.MILLISECONDS);
                int decision = wait.onFrame(frame, System.currentTimeMillis());
                if (frame != null && frame.isCameraReport()) {
                    diag.recordCameraReport(frame.payload);
                    Log.i(TAG, "camera report: " + hex(frame.payload));
                }
                if (decision == ReadyWait.REFUSAL) {
                    throw new IllegalStateException(
                            "안경이 촬영 명령을 거절했습니다(기기 인증 필요). "
                                    + "안경 앱(Prism Pro)으로 한 번 연결해 인증한 뒤 다시 시도해 주세요.");
                }
                if (decision == ReadyWait.CAPTURE_FAILED) {
                    // 1.0.12 — 020101FFFF 뒤 유예 시간 안에 0x73 준비·사진 조각이 오지 않았다.
                    Log.i(TAG, "photo capture failed report 020101FFFF confirmed"
                            + " (no photo ready within " + ReadyWait.FAILURE_GRACE_MS + "ms)");
                    throw new CaptureFailedException(diag);
                }
                if (decision == ReadyWait.PHOTO_READY) {
                    // 0.9.19 — 안경이 사진을 다 준비했다: 4초를 더 기다리지 않고 바로 받는다.
                    boolean burst = frame.isPhotoBurstMode();
                    diag.recordPhotoReady(frame);
                    Log.i(TAG, "photo ready report: burst=" + burst
                            + " payload=" + hex(frame.payload));
                    return burst;
                }
                if (decision == ReadyWait.PICTURE) {
                    // 이미 사진이 오고 있다: 대기 없이 바로 받는다(버스트 아님).
                    frames.offer(frame);
                    return false;
                }
                if (decision == ReadyWait.DONE) {
                    return false;
                }
            }
        }

        /**
         * 3단계: 사진 조각 받기.
         *
         * @param burstMode 0x73 type 0x02 의 버스트 플래그. 참이면 시작할 때 전체 푸시 요청
         *                  (0xFD {01, FF, FF, 01, 00})을 한 번만 보내고, 추가 requestWindow 없이
         *                  안경이 연속으로 밀어 주는 0xFD 조각을 받는다. 거짓이면 예전처럼
         *                  requestWindow 로 필요한 조각을 하나씩(AHEAD=1) 요청한다.
         *                  <p>0.9.20 — 버스트로 시작했더라도 빈 세션(total == 0)이 2회 이상 나오거나
         *                  첫 조각이 오지 않아 stall 이 나면 즉시 burstMode = false 로 내려
         *                  일반 requestWindow(AHEAD = 1) 경로로 폴백한다({@link BurstFallback}).
         */
        private byte[] download(boolean burstMode) throws Exception {
            stage.onStage(3, "3/4 사진 받는 중…", 40);
            HeyCyanProtocol.PictureAssembler assembler = new HeyCyanProtocol.PictureAssembler();
            int highest = -1;
            int nextToRequest = 0;
            long started = System.currentTimeMillis();
            long lastPacketAt = started;
            int recoveries = 0;
            int emptySessions = 0;
            /** 1.0.12 — 전송 도중 받은 020101FFFF 촬영 실패 보고 시각(없으면 -1). */
            long transferFailureAtMs = -1L;

            if (burstMode) {
                // 0.9.19 — Prism Pro s5.p.M(65535): 전체를 한 번에 밀어 달라고 한 번만 요청한다.
                Log.i(TAG, "burst mode — requesting all picture packets at once");
                ble.write(HeyCyanProtocol.requestAllPictureBurstFrame());
            } else {
                nextToRequest = requestWindow(assembler, highest, nextToRequest);
            }

            while (System.currentTimeMillis() - started < TRANSFER_DEADLINE_MS) {
                HeyCyanProtocol.Frame frame = frames.poll(250, TimeUnit.MILLISECONDS);
                if (frame == null) {
                    // 1.0.12 — 사진 준비·조각 없이 020101FFFF 만 받은 채 유예가 지나면 바로 재시도 분기로.
                    if (TransferFailure.isConfirmed(transferFailureAtMs, System.currentTimeMillis())) {
                        Log.i(TAG, "transfer: photo capture failed report 020101FFFF confirmed");
                        throw new CaptureFailedException(diag);
                    }
                    if (System.currentTimeMillis() - lastPacketAt < TRANSFER_STALL_MS) {
                        continue;
                    }
                    // 조용해졌다: 빠진 조각(또는 처음)을 다시 달라고 한다.
                    if (recoveries >= Recovery.MAX_RECOVERIES) {
                        break;
                    }
                    recoveries++;
                    // 0.9.20 — 버스트로 시작했는데 첫 조각조차 오지 않아 stall 이면, 버스트를 포기하고
                    // 일반 순차 경로(requestWindow, AHEAD = 1)로 즉시 내려간다.
                    if (BurstFallback.shouldFallbackOnStall(burstMode, assembler.receivedCount())) {
                        Log.i(TAG, "burst stall before first packet — falling back to normal requestWindow");
                        burstMode = false;
                        diag.recordFallback();
                        recoveries = 0;
                        emptySessions = 0;
                        highest = -1;
                        nextToRequest = 0;
                        nextToRequest = requestWindow(assembler, highest, nextToRequest);
                        lastPacketAt = System.currentTimeMillis();
                        continue;
                    }
                    // 창 요청(requestWindow)은 이미 지나간 번호를 다시 달라고 하지 않으므로,
                    // 전체 조각 수를 아는 상태라면 못 받은 조각을 직접 다시 요청한다(최대 4개).
                    if (assembler.hasCount() && !assembler.isComplete()) {
                        final GlassesBle bleRef = ble;
                        int requested = Recovery.requestMissingPictures(assembler,
                                Recovery.MAX_DIRECT_REREQUESTS, new Recovery.FrameWriter() {
                                    @Override
                                    public void write(byte[] frameBytes) {
                                        bleRef.write(frameBytes);
                                    }
                                });
                        if (requested > 0) {
                            Log.i(TAG, "stall — re-requested " + requested
                                    + " missing packet(s) directly (got "
                                    + assembler.receivedCount() + "/" + assembler.count() + ")");
                            lastPacketAt = System.currentTimeMillis();
                            continue;
                        }
                    }
                    if (burstMode) {
                        // 0.9.19 — 버스트 모드에서 아직 아무 조각도 못 받았으면 전체 푸시 요청을 다시 보낸다.
                        // (일부 받은 경우는 위에서 빠진 조각을 직접 다시 요청했다)
                        Log.i(TAG, "stall — re-sending burst request (got "
                                + assembler.receivedCount() + "/" + assembler.count() + ")");
                        ble.write(HeyCyanProtocol.requestAllPictureBurstFrame());
                        lastPacketAt = System.currentTimeMillis();
                        continue;
                    }
                    int restart = assembler.hasCount() ? assembler.firstMissing() : 0;
                    if (restart < 0) {
                        restart = 0;
                    }
                    Log.i(TAG, "stall — re-requesting from packet " + restart
                            + " (got " + assembler.receivedCount() + "/" + assembler.count() + ")");
                    nextToRequest = Math.min(nextToRequest, restart);
                    if (!assembler.hasCount()) {
                        nextToRequest = 0;
                        highest = -1;
                    }
                    nextToRequest = requestWindow(assembler, highest, nextToRequest);
                    lastPacketAt = System.currentTimeMillis();
                    continue;
                }
                if (frame.isCameraReport()) {
                    diag.recordCameraReport(frame.payload);
                    Log.i(TAG, "camera report during transfer: " + hex(frame.payload));
                    if (TransferFailure.isFailureSignal(frame, assembler.receivedCount(),
                            diag.sawPhotoReady) && transferFailureAtMs < 0L) {
                        transferFailureAtMs = System.currentTimeMillis();
                    }
                    if (TransferFailure.isConfirmed(transferFailureAtMs, System.currentTimeMillis())) {
                        Log.i(TAG, "transfer: photo capture failed report 020101FFFF confirmed");
                        throw new CaptureFailedException(diag);
                    }
                    continue;
                }
                if (frame.isPhotoReadyReport()) {
                    // 0.9.21 — 전송 중 다시 오는 사진 준비 알림도 진단에 남긴다.
                    diag.recordPhotoReady(frame);
                    // 1.0.12 — 사진 준비 알림이 오면 촬영 실패 신호는 해제한다.
                    transferFailureAtMs = -1L;
                    continue;
                }
                if (!frame.isPicturePacket()) {
                    continue;
                }
                int total = frame.pictureCount();
                if (total == 0) {
                    // 안경 쪽 전송 세션이 닫혔다.
                    emptySessions++;
                    diag.recordEmptySession();
                    Log.i(TAG, "glasses reported an empty transfer session (" + emptySessions
                            + ", got " + assembler.receivedCount() + "/" + assembler.count() + ")");
                    // 0.9.20 — 버스트로 시작했는데 빈 세션(total == 0)이 2회 이상 나오면
                    // 일반 순차 경로(requestWindow, AHEAD = 1)로 즉시 내려간다.
                    if (BurstFallback.shouldFallbackOnEmptySession(burstMode, emptySessions)) {
                        Log.i(TAG, "burst empty sessions reached " + emptySessions
                                + " — falling back to normal requestWindow");
                        burstMode = false;
                        diag.recordFallback();
                        emptySessions = 0;
                        recoveries = 0;
                        // 일부 조각을 받은 상태라면 다음 requestWindow 가 이미 받은 번호를 다시 요청하지 않게 맞춘다.
                        int restart = assembler.firstMissing();
                        nextToRequest = restart >= 0 ? restart + 1 : 0;
                    }
                    if (assembler.receivedCount() == 0) {
                        // 사진이 아직 없으면 처음부터 다시 요청한다.
                        if (emptySessions > MAX_EMPTY_SESSIONS) {
                            throw new IllegalStateException(emptySessionMessage(diag));
                        }
                        Thread.sleep(400);
                        nextToRequest = 0;
                        highest = -1;
                        if (burstMode) {
                            // 0.9.19 — 버스트 모드에서는 전체 푸시 요청을 다시 보낸다.
                            ble.write(HeyCyanProtocol.requestAllPictureBurstFrame());
                        } else {
                            nextToRequest = requestWindow(assembler, highest, nextToRequest);
                        }
                        lastPacketAt = System.currentTimeMillis();
                    } else if (!assembler.isComplete()) {
                        // 일부 조각만 받은 채 세션이 닫혔다: 가장 앞의 빠진 조각을 바로 다시 요청한다.
                        if (emptySessions > MAX_EMPTY_SESSIONS) {
                            break;
                        }
                        final GlassesBle bleRef = ble;
                        int requested = Recovery.requestFirstMissingPicture(assembler,
                                new Recovery.FrameWriter() {
                                    @Override
                                    public void write(byte[] frameBytes) {
                                        bleRef.write(frameBytes);
                                    }
                                });
                        if (requested >= 0) {
                            Log.i(TAG, "session closed at " + assembler.receivedCount() + "/"
                                    + assembler.count() + " — re-requesting missing packet "
                                    + requested);
                            lastPacketAt = System.currentTimeMillis();
                        }
                    }
                    continue;
                }
                if (assembler.accept(frame)) {
                    // 1.0.12 — 실제 사진 조각이 오기 시작하면 촬영 실패 신호는 해제한다.
                    transferFailureAtMs = -1L;
                    lastPacketAt = System.currentTimeMillis();
                    recoveries = 0;
                    highest = Math.max(highest, frame.pictureIndex());
                    if (assembler.byteCount() > MAX_IMAGE_BYTES) {
                        throw new IllegalStateException("사진이 너무 큽니다.");
                    }
                    int percent = assembler.hasCount()
                            ? 40 + (int) (50.0 * assembler.receivedCount() / assembler.count())
                            : 45;
                    stage.onStage(3, "3/4 사진 받는 중…"
                            + " (" + assembler.receivedCount()
                            + "/" + assembler.count() + ")", percent);
                    if (assembler.isComplete()) {
                        break;
                    }
                    if (!burstMode) {
                        // 0.9.19 — 버스트 모드에서는 추가 요청 없이 안경이 연속 push 하는 조각을 받는다.
                        nextToRequest = requestWindow(assembler, highest, nextToRequest);
                    }
                }
            }

            if (!assembler.isComplete()) {
                // 조각이 다 오지 않았어도, 받은 것만으로 이미 FF D8...FF D9 로 닫힌 JPEG 이고
                // 실제로 디코딩되면(마지막 1조각이 패딩만 담고 있던 경우 등) 오류 대신 그 사진을 쓴다.
                Log.i(TAG, "transfer incomplete (" + assembler.receivedCount() + "/"
                        + assembler.count() + ") — checking for an EOI-closed JPEG");
                byte[] salvaged = Recovery.salvageClosedJpeg(assembler, new Recovery.JpegDecoder() {
                    @Override
                    public boolean canDecode(byte[] jpegBytes) {
                        android.graphics.Bitmap decoded =
                                BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.length);
                        if (decoded == null) {
                            return false;
                        }
                        decoded.recycle();
                        return true;
                    }
                });
                if (salvaged == null) {
                    throw new IllegalStateException(incompleteMessage(assembler, diag));
                }
                Log.i(TAG, "incomplete " + assembler.receivedCount() + "/" + assembler.count()
                        + " but the JPEG is already EOI-closed and decodes — using it ("
                        + salvaged.length + "B)");
                stage.onStage(3, "3/4 사진 도착 (" + (salvaged.length / 1024) + "KB)", 90);
                return salvaged;
            }
            byte[] raw = assembler.assemble();
            byte[] jpeg = HeyCyanProtocol.normalizeJpeg(raw);
            boolean looksOk = HeyCyanProtocol.looksLikeJpeg(jpeg);
            if (!looksOk) {
                // 펌웨어가 예상 밖의 패딩/헤더를 붙였을 수 있다. 버리기 전에 원본 바이트를 남긴다.
                Log.w(TAG, "jpeg signature unexpected — raw=" + raw.length + "B normalized="
                        + jpeg.length + "B head=" + hexPrefix(raw, 6)
                        + " tail=" + hexSuffix(raw, 6));
            }
            // looksLikeJpeg 가 false 여도 Android 가 디코딩할 수 있으면 살린다.
            android.graphics.Bitmap decoded =
                    BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
            if (decoded == null) {
                String detail = " (원본 " + raw.length + "B, head " + hexPrefix(raw, 6)
                        + " / tail " + hexSuffix(raw, 6) + ")";
                throw new IllegalStateException((looksOk
                        ? "받은 사진을 열 수 없습니다. 다시 시도해 주세요."
                        : "받은 사진이 온전하지 않습니다. 다시 시도해 주세요.") + detail);
            }
            decoded.recycle();
            stage.onStage(3, "3/4 사진 도착 (" + (jpeg.length / 1024) + "KB)", 90);
            return jpeg;
        }

        /**
         * 1.0.15 — 안경 메모리에 원본만 찍어 두는 촬영(0x41 화질·셔터 명령만 보내고 0xFD 썸네일은
         * 받지 않는다). v1.0.13 의 촬영 흐름(쿨다운 · {@link FreshGattState} · {@link CaptureRetry})을
         * 그대로 쓰되, 사진이 준비됐다는 신호(0x73 0x02 또는 0xFD)를 받으면 download() 로
         * 들어가지 않고 끝낸다. 1.0.16 — 0x73 0x12 는 비-사진 상태 알림으로 확정돼 성공 신호로
         * 보지 않는다(로그만 남기고 계속 기다린다).
         *
         * @return 0x73 사진 준비 알림(또는 0xFD)까지 받아 촬영이 확인됐으면 true
         */
        boolean runCaptureOnly() throws Exception {
            final boolean[] confirmed = new boolean[] {false};
            ble.setNotifyListener(new GlassesBle.NotifyListener() {
                @Override
                public void onNotify(byte[] value) {
                    List<HeyCyanProtocol.Frame> parsed = reader.feed(value);
                    for (HeyCyanProtocol.Frame frame : parsed) {
                        frames.offer(frame);
                    }
                }
            });
            try {
                long cooldown = cooldownRemainingMs(lastCaptureFinishedAtMs,
                        SystemClock.elapsedRealtime());
                if (cooldown > 0) {
                    stage.onStage(1, "1/4 안경 카메라 준비 중…", 5);
                    Thread.sleep(cooldown);
                }
                // 1.0.13 — 직전 촬영에 쓴 연결은 안경 카메라가 바빠 다음 촬영을 거절하거나 셔터를
                // 다시 누르므로, 다음 촬영은 closeGatt + QUALITY_STATE 리셋 + 650ms 안정화로 새 연결에서
                // 시작한다(run() 의 촬영 경로와 같은 규칙).
                if (FRESH_GATT.needsFreshGatt()) {
                    stage.onStage(1, "1/4 안경 연결을 새로 잡는 중…", 8);
                    frames.clear();
                    reader.reset();
                    ble.closeGatt();
                    resetAppliedQuality();
                    Thread.sleep(FRESH_GATT_SETTLE_MS);
                    FRESH_GATT.markFresh();
                }
                new CaptureRetry().execute(new CaptureRetry.Attempt() {
                    @Override
                    public byte[] run(int attemptNo) throws Exception {
                        link();
                        confirmed[0] = shootOnly();
                        return new byte[0];
                    }
                }, new CaptureRetry.Hooks() {
                    @Override
                    public void onStage(int step, String text, int percent) {
                        stage.onStage(step, text, percent);
                    }

                    @Override
                    public void sleep(long ms) throws InterruptedException {
                        Thread.sleep(ms);
                    }

                    @Override
                    public void reconnect() {
                        frames.clear();
                        reader.reset();
                        ble.closeGatt();
                        resetAppliedQuality();
                        FRESH_GATT.markFresh();
                    }
                });
                return confirmed[0];
            } finally {
                ble.setNotifyListener(null);
                lastCaptureFinishedAtMs = SystemClock.elapsedRealtime();
                // 이 연결에서 촬영을 마쳤으니 다음 촬영은 새 연결에서 시작한다.
                FRESH_GATT.markCaptured();
            }
        }

        /**
         * 1.0.16 — 안경이 0x73 사진 준비(0x02)나 0xFD 를 보내면 원본이 메모리에 저장된 것으로 본다.
         * 0x73 0x12 는 사진을 찍지 않아도 주기적으로 오는 비-사진 상태 알림이라 성공 신호로 보지 않는다.
         * 0x41 020101FFFF 촬영 실패 보고가 확정되면 CaptureFailedException 으로 CaptureRetry 에 넘긴다.
         */
        private boolean shootOnly() throws Exception {
            stage.onStage(2, "2/4 안경으로 찰칵 찍는 중…", 30);
            frames.clear();
            reader.reset();
            if (QUALITY_STATE.needsSend(quality)) {
                ble.write(HeyCyanProtocol.photoQualityFrame(quality));
                Thread.sleep(QUALITY_SETTLE_MS);
                QUALITY_STATE.markApplied(quality);
            }
            ble.write(HeyCyanProtocol.shutterFrame());

            ReadyWait wait = new ReadyWait(System.currentTimeMillis());
            while (true) {
                long step = wait.pollWaitMs(System.currentTimeMillis());
                HeyCyanProtocol.Frame frame = frames.poll(Math.max(0L, step), TimeUnit.MILLISECONDS);
                int decision = wait.onFrame(frame, System.currentTimeMillis());
                if (frame != null && frame.isCameraReport()) {
                    diag.recordCameraReport(frame.payload);
                    Log.i(TAG, "camera report: " + hex(frame.payload));
                }
                if (decision == ReadyWait.REFUSAL) {
                    throw new IllegalStateException(
                            "안경이 촬영 명령을 거절했습니다(기기 인증 필요). "
                                    + "안경 앱(Prism Pro)으로 한 번 연결해 인증한 뒤 다시 시도해 주세요.");
                }
                if (decision == ReadyWait.CAPTURE_FAILED) {
                    Log.i(TAG, "shutter-only: photo capture failed report 020101FFFF confirmed");
                    throw new CaptureFailedException(diag);
                }
                if (decision == ReadyWait.PHOTO_READY) {
                    Log.i(TAG, "shutter-only: photo ready report — original stays in glasses memory"
                            + " (no 0xFD download) payload=" + hex(frame.payload));
                    return true;
                }
                if (frame != null && frame.isStatus12Report()) {
                    // 1.0.16 — 0x73 type 0x12 는 사진을 찍지 않아도 주기적으로 오는 비-사진 상태 알림이다
                    // (v1.0.15 실기기 캡처로 확정). 촬영 성공 신호로 보지 않고 로그만 남긴 뒤 계속 기다린다.
                    Log.i(TAG, "shutter-only: ignoring 0x73 type 0x12 status notify (not photo-ready)"
                            + " payload=" + hex(frame.payload));
                }
                if (decision == ReadyWait.PICTURE) {
                    // 요청하지 않았는데 0xFD 조각이 먼저 왔다 — 받지 않고 버린다(원본은 안경 메모리에 있다).
                    Log.i(TAG, "shutter-only: picture packet arrived — discarded, no download");
                    return true;
                }
                if (decision == ReadyWait.DONE) {
                    Log.i(TAG, "shutter-only: no photo-ready signal within "
                            + PHOTO_READY_WAIT_MS + "ms — shutter command was sent");
                    return false;
                }
            }
        }

        /** 아직 요청하지 않은 조각을 창(AHEAD)만큼 미리 달라고 한다. */
        private int requestWindow(HeyCyanProtocol.PictureAssembler assembler, int highest,
                                  int nextToRequest) {
            if (highest < 0) {
                // 전체 조각 수를 아직 모를 때는 0번 하나만 달라고 한다(안경이 세션을 닫을 수 있다).
                if (nextToRequest <= 0) {
                    ble.write(HeyCyanProtocol.pictureRequestFrame(0));
                    nextToRequest = 1;
                }
                return nextToRequest;
            }
            int end = windowEnd(highest, assembler.hasCount() ? assembler.count() : 0,
                    assembler.hasCount());
            while (nextToRequest <= end) {
                ble.write(HeyCyanProtocol.pictureRequestFrame(nextToRequest));
                nextToRequest++;
            }
            return nextToRequest;
        }

        private static String hex(byte[] data) {
            if (data == null) {
                return "";
            }
            StringBuilder builder = new StringBuilder();
            for (byte b : data) {
                builder.append(String.format("%02X ", b));
            }
            return builder.toString().trim();
        }

        /** 진단용으로 앞 count 바이트를 대문자 16진수로 짧게 보여 준다. */
        private static String hexPrefix(byte[] data, int count) {
            if (data == null || data.length == 0) {
                return "(없음)";
            }
            int n = Math.min(count, data.length);
            byte[] head = new byte[n];
            System.arraycopy(data, 0, head, 0, n);
            return hex(head);
        }

        /** 진단용으로 뒤 count 바이트를 대문자 16진수로 짧게 보여 준다. */
        private static String hexSuffix(byte[] data, int count) {
            if (data == null || data.length == 0) {
                return "(없음)";
            }
            int n = Math.min(count, data.length);
            byte[] tail = new byte[n];
            System.arraycopy(data, data.length - n, tail, 0, n);
            return hex(tail);
        }
    }

    /**
     * 0.9.17 — highest 조각까지 받았을 때 미리 요청할 마지막 조각 번호(포함).
     * AHEAD 만큼 앞선 조각까지 요청하되 전체 조각 수를 알면 그 범위를 넘지 않는다.
     * (0.9.19 부터 AHEAD = 1 — 한 번에 다음 1개만 요청한다)
     */
    static int windowEnd(int highest, int count, boolean hasCount) {
        int wanted = highest + AHEAD;
        int limit = hasCount ? count : highest + AHEAD + 1;
        return Math.min(wanted, limit - 1);
    }

    /**
     * 0.9.19 — 촬영 명령 뒤 사진 준비 신호를 기다리는 동안의 판단(0.9.18 기준 + 0x73 type 0x02).
     *
     * <ul>
     *   <li>사진 준비 알림(0x73 type 0x02)이 오면 바로 PHOTO_READY — 4초를 기다리지 않고 그대로
     *       download(burstMode) 로 넘어간다(Prism Pro W1/C0998m 의 b9 == 2 와 같은 트리거)</li>
     *   <li>사진 조각(0xFD)이 오면 바로 PICTURE — 대기 없이 받는다</li>
     *   <li>거절(03)이 오면 즉시 REFUSAL — 예외로 알린다</li>
     *   <li>카메라 상태 보고(0x41)와 다른 종류의 0x73 알림은 로그만 하고 대기 시간을 줄이지 않는다</li>
     *   <li>아무 신호도 없거나 위 신호가 없으면 PHOTO_READY_WAIT_MS(4,000ms)가 지나야
     *       DONE — download(false)가 이어 받는다</li>
     * </ul>
     * 안드로이드 API 에 기대지 않는 순수 자바라 단위 시험으로 그대로 검증한다.
     */
    static final class ReadyWait {

        static final int WAIT = 0;
        static final int PICTURE = 1;
        static final int REFUSAL = 2;
        static final int DONE = 3;
        /** 0.9.19 — 0x73 type 0x02 사진 준비 알림을 받았다(즉시 download 로). */
        static final int PHOTO_READY = 4;
        /** 1.0.12 — 0x41 020101FFFF 촬영 실패 보고 뒤 유예 시간 동안 사진 준비·조각이 오지 않았다. */
        static final int CAPTURE_FAILED = 5;
        /** 1.0.12 — 촬영 실패 보고 뒤 0x73 준비·사진 조각이 뒤따라오는지 살펴보는 짧은 유예. */
        static final long FAILURE_GRACE_MS = 600L;

        private final long deadline;
        /** 0x41 020101FFFF 를 처음 받은 시각(없으면 -1). */
        private long failureSeenAtMs = -1L;

        ReadyWait(long nowMs) {
            this.deadline = nowMs + PHOTO_READY_WAIT_MS;
        }

        /** 아직 기다려도 되는 남은 시간(ms). 0 이하면 그만 기다린다. */
        long remainingMs(long nowMs) {
            if (failureSeenAtMs >= 0L) {
                // 1.0.12 — 촬영 실패 보고 뒤에는 4초가 아니라 짧은 유예만 남는다.
                return failureSeenAtMs + FAILURE_GRACE_MS - nowMs;
            }
            return deadline - nowMs;
        }

        /** 다음 프레임을 기다릴 최대 시간(ms). 0 이하면 그만 기다린다. */
        long pollWaitMs(long nowMs) {
            long left = remainingMs(nowMs);
            if (left <= 0) {
                return 0;
            }
            return Math.min(left, POLL_STEP_MS);
        }

        /** 프레임 하나(null = 시간 초과)를 처리한 결과. */
        int onFrame(HeyCyanProtocol.Frame frame, long nowMs) {
            if (frame != null) {
                if (frame.isRefusal()) {
                    return REFUSAL;
                }
                if (frame.isPhotoReadyReport()) {
                    // 0.9.19 — Prism Pro 처럼 사진 준비 알림을 받는 즉시 시작한다.
                    return PHOTO_READY;
                }
                if (frame.isPicturePacket()) {
                    return PICTURE;
                }
                if (frame.isPhotoCaptureFailed()) {
                    // 1.0.12 — 020101FFFF: 바로 실패로 단정하지 않고 짧은 유예를 둔다.
                    if (failureSeenAtMs < 0L) {
                        failureSeenAtMs = nowMs;
                    }
                    return WAIT;
                }
            }
            if (failureSeenAtMs >= 0L) {
                return nowMs - failureSeenAtMs >= FAILURE_GRACE_MS ? CAPTURE_FAILED : WAIT;
            }
            return remainingMs(nowMs) <= 0 ? DONE : WAIT;
        }
    }

    /**
     * 0.9.19 — 사진 화질 명령을 매 촬영마다 다시 보내지 않도록 마지막으로 안경에 적용한 화질을 기억한다.
     *
     * Prism Pro 는 화질을 설정에서 한 번만 바꾸고 촬영 때는 보내지 않으므로, 마지막으로 보낸 화질과
     * 같으면 photoQualityFrame + QUALITY_SETTLE_MS 대기를 생략하고 곧바로 shutterFrame 만 보낸다.
     * 연결이 끊겼다 다시 붙거나(GlassesBle 가 resetAppliedQuality 호출) 화질 값이 바뀌면 다시 보낸다.
     */
    static final class QualityState {

        private int applied = -1;

        /** 이 화질을 안경에 보내야 하는지(마지막으로 적용한 화질과 다를 때만 참). */
        boolean needsSend(int quality) {
            return quality != applied;
        }

        /** 화질 명령을 실제로 보낸 뒤 기록한다. */
        void markApplied(int quality) {
            applied = Math.max(0, Math.min(5, quality));
        }

        /** 연결이 끊기거나 화질이 바뀌면 처음 상태로 되돌린다. */
        void reset() {
            applied = -1;
        }

        int applied() {
            return applied;
        }
    }

    /**
     * 0.9.20 — 버스트 모드 안전 폴백 판단.
     *
     * <p>0x73 type 0x02 의 버스트 플래그(payload[5] == 1)로 시작했더라도, 안경이 이번 촬영에서
     * 버스트 푸시를 하지 않으면 빈 세션(total == 0)이 반복되거나 첫 조각이 오지 않아 stall 이 난다.
     * 그럴 때는 버스트를 포기하고 일반 순차 경로(requestWindow, AHEAD = 1)로 즉시 내려간다.
     * 안드로이드 API 에 기대지 않는 순수 자바라 단위 시험으로 그대로 검증한다.
     */
    static final class BurstFallback {

        /** 버스트 모드에서 빈 세션(total == 0)이 이 횟수 이상이면 일반 경로로 내려간다. */
        static final int EMPTY_SESSION_LIMIT = 2;

        private BurstFallback() {
        }

        /** 버스트 모드에서 빈 세션(total == 0)이 2회 이상 나오면 폴백. */
        static boolean shouldFallbackOnEmptySession(boolean burstMode, int emptySessions) {
            return burstMode && emptySessions >= EMPTY_SESSION_LIMIT;
        }

        /** 버스트 모드에서 첫 조각을 한 개도 받지 못한 채 stall 이 나면 폴백. */
        static boolean shouldFallbackOnStall(boolean burstMode, int receivedCount) {
            return burstMode && receivedCount <= 0;
        }
    }

    /**
     * 0.9.21 — 촬영~전송 중 안경이 실제로 보낸 BLE 신호를 모아 실패 오류 문구에 짧게 붙인다.
     *
     * <ul>
     *   <li>sawPhotoReady — 0x73 type 0x02 사진 준비 알림 수신 여부</li>
     *   <li>sawBurstFlag — 사진 준비 알림의 버스트 플래그(payload[5] == 1) 여부</li>
     *   <li>sawCameraReport · lastCameraReportHex — 0x41 카메라 상태 보고 수신 여부와
     *       마지막 payload 앞 6바이트 hex</li>
     *   <li>emptySessions — 빈 전송 세션(total == 0)을 받은 총 횟수(폴백으로 초기화하지 않음)</li>
     *   <li>fallbackToNormal — 버스트에서 일반 순차 경로로 폴백했는지</li>
     * </ul>
     * 안드로이드 API 에 기대지 않는 순수 자바라 단위 시험으로 그대로 검증한다.
     */
    static final class Diagnostics {

        boolean sawPhotoReady;
        boolean sawBurstFlag;
        boolean sawCameraReport;
        String lastCameraReportHex = "";
        int emptySessions;
        boolean fallbackToNormal;

        /** 0x73 type 0x02 사진 준비 알림을 기록한다(버스트 플래그도 함께). */
        void recordPhotoReady(HeyCyanProtocol.Frame frame) {
            if (frame == null || !frame.isPhotoReadyReport()) {
                return;
            }
            sawPhotoReady = true;
            if (frame.isPhotoBurstMode()) {
                sawBurstFlag = true;
            }
        }

        /** 0x41 카메라 상태 보고를 기록한다 — 마지막 보고의 payload 앞 6바이트만 남긴다. */
        void recordCameraReport(byte[] payload) {
            sawCameraReport = true;
            lastCameraReportHex = hexHead(payload, 6);
        }

        /** 빈 전송 세션(total == 0) 한 번을 기록한다. */
        void recordEmptySession() {
            emptySessions++;
        }

        /** 버스트에서 일반 순차 경로로 폴백했음을 기록한다. */
        void recordFallback() {
            fallbackToNormal = true;
        }

        /** 오류 문구 뒤에 괄호로 붙이는 짧은 진단 요약. */
        String summary() {
            return "(73준비=" + mark(sawPhotoReady)
                    + ", 버스트=" + mark(sawBurstFlag)
                    + ", 폴백=" + mark(fallbackToNormal)
                    + ", 41보고=" + (sawCameraReport && !lastCameraReportHex.isEmpty()
                            ? lastCameraReportHex : "없음")
                    + ", 빈세션=" + emptySessions + ")";
        }

        private static String mark(boolean value) {
            return value ? "O" : "X";
        }

        /** payload 앞 count 바이트를 공백 없는 대문자 16진수로 보여 준다(없으면 "없음"). */
        static String hexHead(byte[] data, int count) {
            if (data == null || data.length == 0) {
                return "없음";
            }
            int n = Math.min(count, data.length);
            StringBuilder builder = new StringBuilder();
            for (int i = 0; i < n; i++) {
                builder.append(String.format("%02X", data[i] & 0xFF));
            }
            return builder.toString();
        }
    }

    /** 0.9.21 — 빈 세션(MAX_EMPTY_SESSIONS 초과) 오류 문구 + 진단 요약. */
    static String emptySessionMessage(Diagnostics diag) {
        String base = "안경이 사진을 보내지 않았습니다. 안경을 착용하고 다시 시도해 주세요.";
        return diag == null ? base : base + " " + diag.summary();
    }

    /**
     * 1.0.12 — 사진 조각 받기(download) 도중 0x41 020101FFFF 촬영 실패 보고가 온 경우의 판단.
     *
     * shoot() 의 4초 폴백 뒤에야 실패 보고가 온 경우에도 12초 동안 빈 세션 21번을 기다리지 않고
     * CaptureRetry 의 재시도 분기로 넘기기 위해서다. 이미 사진 준비 알림을 받았거나 조각을 받기
     * 시작한 뒤라면 실제 사진이 오고 있는 것이므로 실패 신호로 보지 않는다.
     * 안드로이드 API 에 기대지 않는 순수 자바라 단위 시험으로 그대로 검증한다.
     */
    static final class TransferFailure {

        private TransferFailure() {
        }

        /** 이 카메라 보고가 전송 단계의 촬영 실패 신호인지(아직 아무것도 못 받았을 때만). */
        static boolean isFailureSignal(HeyCyanProtocol.Frame frame, int receivedCount,
                                       boolean sawPhotoReady) {
            return frame != null && frame.isPhotoCaptureFailed()
                    && receivedCount == 0 && !sawPhotoReady;
        }

        /** 실패 보고 시각 뒤 ReadyWait.FAILURE_GRACE_MS 가 지났는지. */
        static boolean isConfirmed(long failureAtMs, long nowMs) {
            return failureAtMs > 0L && nowMs - failureAtMs >= ReadyWait.FAILURE_GRACE_MS;
        }
    }

    /**
     * 1.0.12 — 0x41 020101FFFF 촬영 실패가 확정됐을 때 shoot() 가 던지는 예외.
     * CaptureRetry 가 이 예외만 골라 재촬영·재연결 순서로 복구한다.
     */
    static final class CaptureFailedException extends Exception {
        final Diagnostics diag;

        CaptureFailedException(Diagnostics diag) {
            super("안경이 사진 촬영을 거절했습니다(020101FFFF).");
            this.diag = diag;
        }
    }

    /**
     * 1.0.12 — 0x41 020101FFFF 촬영 실패가 재시도 끝에 확정됐을 때의 오류 문구 + 진단 요약.
     * 시도·재시도 횟수와 기존 진단 요약(73준비·버스트·폴백·41보고·빈세션)을 함께 남긴다.
     */
    static String captureFailedMessage(Diagnostics diag, int attempts, int retries) {
        String base = "안경이 사진을 찍지 못했습니다(총 " + attempts + "회 시도, 재시도 " + retries
                + "회). 안경을 착용한 뒤 다시 시도해 주세요.";
        return diag == null ? base : base + " " + diag.summary();
    }

    /**
     * 1.0.13 — 020101FFFF 촬영 실패가 확정됐을 때의 자동 복구 순서(최대 2회 시도, 재시도 1회).
     *
     * <p>v1.0.12 는 같은 연결에서 1.5초 뒤 한 번 더 찍고(2차), 또 실패하면 GATT 를 재연결해
     * 3차까지 찍었다. 그런데 020101FFFF 를 보내는 시도에서도 안경은 셔터를 눌러 사진이 3장씩
     * 찍혔다. 그래서 v1.0.13 은 같은 연결 헛재시도를 없애고, 1차 실패 → 바로 GATT 를 끊어
     * 새로 연결(reconnect) + 650ms 안정화 → 2차 촬영 한 번 → 또 실패하면 포기한다.
     *
     * <ul>
     *   <li>1차 실패 → hooks.reconnect() 로 기존 GATT 를 완전히 끊고(QUALITY_STATE 리셋 포함)
     *       약 650ms 안정화 뒤 2차 촬영(RETRY_AFTER_RECONNECT)</li>
     *   <li>2차 실패 → 시도·재시도 횟수와 진단 요약이 담긴 IllegalStateException(GIVE_UP)</li>
     * </ul>
     * CaptureFailedException 이 아닌 예외(연결 실패·전송 실패 등)는 재시도하지 않고 그대로 알린다.
     * 안드로이드 API 에 기대지 않는 순수 자바라 단위 시험으로 그대로 검증한다.
     */
    static final class CaptureRetry {

        static final int MAX_ATTEMPTS = 2;
        static final int MAX_RETRIES = 1;
        /** GATT 재연결(끊기 → 새 연결) 뒤 마지막 촬영 전 안정화 대기. */
        static final long RECONNECT_SETTLE_MS = 650L;

        static final int RETRY_AFTER_RECONNECT = 1;
        static final int GIVE_UP = 2;

        static final String STAGE_RECONNECT_TEXT = "2/4 안경 연결을 다시 잡는 중…";

        interface Attempt {
            /** attemptNo 1(처음), 2(재연결 뒤 재촬영). */
            byte[] run(int attemptNo) throws Exception;
        }

        interface Hooks {
            void onStage(int step, String text, int percent);

            void sleep(long ms) throws InterruptedException;

            /** 기존 BLE 연결을 완전히 끊고(QUALITY_STATE 리셋 포함) 다음 시도가 새로 연결하게 한다. */
            void reconnect() throws Exception;
        }

        private int failedAttempts;

        int failedAttempts() {
            return failedAttempts;
        }

        /** 촬영 시도가 020101FFFF 로 실패했을 때 다음 행동을 정한다. */
        int onCaptureFailed() {
            failedAttempts++;
            if (failedAttempts >= MAX_ATTEMPTS) {
                return GIVE_UP;
            }
            return RETRY_AFTER_RECONNECT;
        }

        byte[] execute(Attempt attempt, Hooks hooks) throws Exception {
            int attemptNo = 1;
            while (true) {
                try {
                    return attempt.run(attemptNo);
                } catch (CaptureFailedException failure) {
                    int decision = onCaptureFailed();
                    if (decision == GIVE_UP) {
                        throw new IllegalStateException(captureFailedMessage(
                                failure.diag, failedAttempts, failedAttempts - 1));
                    }
                    hooks.onStage(1, STAGE_RECONNECT_TEXT, 25);
                    hooks.reconnect();
                    hooks.sleep(RECONNECT_SETTLE_MS);
                    attemptNo = failedAttempts + 1;
                }
            }
        }
    }

    /** 0.9.21 — 조각이 다 오지 않았을 때 보여 줄 오류 문구 + 진단 요약. */
    static String incompleteMessage(HeyCyanProtocol.PictureAssembler assembler, Diagnostics diag) {
        String progress = assembler.hasCount()
                ? assembler.receivedCount() + "/" + assembler.count() + "조각"
                : assembler.receivedCount() + "조각";
        String base = "사진 전송이 끝나지 않았습니다 (" + progress
                + "). 안경을 폰 가까이 대고 다시 시도해 주세요.";
        return diag == null ? base : base + " " + diag.summary();
    }

    /**
     * 받은 조각을 바탕으로 하는 복구 판단(빠진 조각 재요청·EOI 완결 사진 살리기).
     * 안드로이드 API 에 기대지 않는 순수 자바라 단위 시험으로 그대로 검증한다.
     */
    static final class Recovery {

        /** 전송이 멈췄을 때 다시 시도할 수 있는 최대 횟수. */
        static final int MAX_RECOVERIES = 12;
        /** 멈췄을 때 한 번에 직접 다시 요청할 빠진 조각 수. */
        static final int MAX_DIRECT_REREQUESTS = 4;

        interface FrameWriter {
            void write(byte[] frame);
        }

        interface JpegDecoder {
            boolean canDecode(byte[] jpeg);
        }

        private Recovery() {
        }

        /**
         * 아직 받지 못한 조각을 최대 max 개까지 직접 다시 요청한다.
         * 전체 조각 수를 아직 모르거나 다 받았으면 아무것도 하지 않는다(0을 돌려준다).
         */
        static int requestMissingPictures(HeyCyanProtocol.PictureAssembler assembler, int max,
                                          FrameWriter writer) {
            if (assembler == null || writer == null || !assembler.hasCount()
                    || assembler.isComplete()) {
                return 0;
            }
            int[] missing = assembler.missingIndices(max);
            for (int index : missing) {
                writer.write(HeyCyanProtocol.pictureRequestFrame(index));
            }
            return missing.length;
        }

        /**
         * 안경이 전송 세션을 닫았을 때(total == 0) 이미 일부 조각을 받은 상태라면
         * 가장 앞의 빠진 조각(firstMissing)을 바로 다시 요청한다. 요청한 번호, 못 하면 -1.
         */
        static int requestFirstMissingPicture(HeyCyanProtocol.PictureAssembler assembler,
                                              FrameWriter writer) {
            if (assembler == null || writer == null) {
                return -1;
            }
            if (assembler.receivedCount() <= 0 || assembler.isComplete() || !assembler.hasCount()) {
                return -1;
            }
            int missing = assembler.firstMissing();
            if (missing < 0) {
                return -1;
            }
            writer.write(HeyCyanProtocol.pictureRequestFrame(missing));
            return missing;
        }

        /**
         * 모든 재시도를 마쳤는데도 조각이 다 오지 않았을 때, 받은 조각만 이어 붙인 바이트가
         * 이미 FF D8(SOI) ... FF D9(EOI)로 닫힌 JPEG 이고 실제로 디코딩되면 그 사진을 돌려준다.
         * 마지막 1조각이 패딩만 담고 있던 경우 등에 사진을 버리지 않기 위해서다.
         */
        static byte[] salvageClosedJpeg(HeyCyanProtocol.PictureAssembler assembler,
                                        JpegDecoder decoder) {
            if (assembler == null || assembler.receivedCount() <= 0 || assembler.isComplete()) {
                return null;
            }
            byte[] raw = assembler.assemble();
            byte[] jpeg = HeyCyanProtocol.normalizeJpeg(raw);
            if (!HeyCyanProtocol.looksLikeJpeg(jpeg)) {
                return null;
            }
            if (decoder != null && !decoder.canDecode(jpeg)) {
                return null;
            }
            return jpeg;
        }
    }
}
