package com.kangseongsig.ag66;

import android.content.Context;
import android.graphics.BitmapFactory;
import android.util.Log;

import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 안경 카메라로 사진을 찍어 앱으로 가져온다.
 *
 * <p>AG66 (EYEVUE·FUNSEEK 계열) 안경: BLE 서비스 AA12 의 AA13 으로 AI 셔터 명령
 * {@code AB 55 00 03 22 31 53} 을 보내면 안경이 AA15 알림으로 사진을 조각(0x97 시작·0x98 조각·0x99 끝)으로
 * 보내 준다. {@link EyevuePhotoAssembler} 가 조각 주소별로 다시 맞춰 JPEG 으로 잇는다.
 *
 * <p>W630T (HeyCyan 계열) 안경: 서비스 de5bf728 의 쓰기 de5bf72a 로 사진 화질·셔터 명령(opcode 0x41)을
 * 보내고, 알림 de5bf729 로 오는 사진 조각(0xFD)을 요청해 가며 JPEG 으로 잇는다.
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
    private static final long PHOTO_READY_WAIT_MS = 4_000L;
    private static final long TRANSFER_STALL_MS = 3_000L;
    private static final long TRANSFER_DEADLINE_MS = 90_000L;
    /** AG66(EyeVue) AA15 사진 전송의 안전 제한 시간. 조립기의 자체 제한이 보통 먼저 끝낸다. */
    private static final long EYEVUE_PHOTO_SAFETY_MS = 35_000L;
    private static final int AHEAD = 4;
    private static final int MAX_IMAGE_BYTES = 4 * 1024 * 1024;

    public static boolean isBusy() {
        return BUSY.get();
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

    private static final class Runner {

        private final Context context;
        private final int quality;
        private final Stage stage;
        private final GlassesBle ble;
        private final LinkedBlockingQueue<HeyCyanProtocol.Frame> frames = new LinkedBlockingQueue<>();
        private final HeyCyanProtocol.FrameReader reader = new HeyCyanProtocol.FrameReader();

        Runner(Context context, int quality, Stage stage) {
            this.context = context;
            this.quality = quality;
            this.stage = stage;
            this.ble = GlassesBle.get(context);
        }

        byte[] run() throws Exception {
            link();
            if (ble.isEyevueFamily()) {
                return runEyevue();
            }
            return runHeyCyan();
        }

        /** W630T(HeyCyan) 경로: 사진 조각을 요청해 가며 받는다. */
        private byte[] runHeyCyan() throws Exception {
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
                shoot();
                return download();
            } finally {
                ble.setNotifyListener(null);
            }
        }

        /** AG66(EYEVUE·FUNSEEK) 경로: AA15 알림 조각을 조립기가 다시 맞춘다. */
        private byte[] runEyevue() throws Exception {
            stage.onStage(2, "2/4 사진 찍는 중…", 30);
            final LinkedBlockingQueue<byte[]> packets = new LinkedBlockingQueue<>();
            GlassesBle.PhotoNotifyListener listener = new GlassesBle.PhotoNotifyListener() {
                @Override
                public void onPhotoNotify(byte[] value) {
                    packets.offer(value);
                }
            };
            ble.setEyevuePhotoNotifyListener(listener);
            EyevuePhotoAssembler assembler = new EyevuePhotoAssembler();
            try {
                if (!ble.prepareEyevuePhotoCapture()) {
                    throw new IllegalStateException("안경 사진 연결이 준비되지 않았습니다. 안경을 가까이 대고 다시 시도해 주세요.");
                }
                packets.clear();
                assembler.reset();
                // 응답이 먼저 올 수 있으므로 명령을 보내기 전에 조립기를 준비한다.
                assembler.arm();
                ble.write(EyevueProtocol.buildAiPhotoPacket());
                stage.onStage(3, "3/4 사진 받는 중…", 40);
                return awaitEyevuePhoto(assembler, packets);
            } finally {
                ble.setEyevuePhotoNotifyListener(null);
            }
        }

        private byte[] awaitEyevuePhoto(EyevuePhotoAssembler assembler,
                                        LinkedBlockingQueue<byte[]> packets) throws Exception {
            long safetyDeadline = System.currentTimeMillis() + EYEVUE_PHOTO_SAFETY_MS;
            EyevuePhotoResult result = null;
            while (System.currentTimeMillis() < safetyDeadline) {
                byte[] packet = packets.poll(100, TimeUnit.MILLISECONDS);
                if (packet != null) {
                    result = assembler.append(packet);
                }
                if (result == null) {
                    result = assembler.expire();
                }
                if (result != null) {
                    break;
                }
                if (packet == null && assembler.nextDeadline() == null) {
                    break;
                }
            }
            if (result == null) {
                assembler.reset();
                throw new IllegalStateException("사진 전송이 끝나지 않았습니다. 안경을 폰 가까이 대고 다시 시도해 주세요.");
            }
            Log.i(TAG, "eyevue photo: " + result.summary());
            byte[] jpeg = result.jpeg;
            if (jpeg == null || jpeg.length < 2) {
                if (result.reason == EyevuePhotoResult.EndReason.NO_START) {
                    throw new IllegalStateException("안경이 촬영 명령에 응답하지 않았습니다. 안경을 착용한 채 다시 시도해 주세요.");
                }
                throw new IllegalStateException("안경이 사진을 보내지 않았습니다. 안경을 착용한 채 다시 시도해 주세요.");
            }
            if ((jpeg[0] & 0xFF) != 0xFF || (jpeg[1] & 0xFF) != 0xD8) {
                throw new IllegalStateException("받은 사진이 온전하지 않습니다. 다시 시도해 주세요.");
            }
            if (BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length) == null) {
                throw new IllegalStateException("받은 사진을 열 수 없습니다. 다시 시도해 주세요.");
            }
            String completeness = result.isComplete() ? "완전"
                    : (result.hasGap() ? "일부 누락" : "끝 표시 없음");
            stage.onStage(3, "3/4 사진 도착 (" + (jpeg.length / 1024) + "KB, " + completeness + ")", 90);
            return jpeg;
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
                        ? (ble.isEyevueFamily()
                            ? "AG66 안경 연결 시간이 초과되었습니다. 안경 전원을 켜고 설정에서 [AG66 안경 찾기]를 먼저 해 주세요."
                            : "안경 연결 시간이 초과되었습니다. 안경 전원을 켜고 설정에서 [안경 찾기]를 먼저 해 주세요.")
                        : message[0]);
            }
            // 알림 사용 설정(CCCD)과 MTU 교환이 끝날 틈을 조금 준다.
            Thread.sleep(400);
            stage.onStage(1, ble.isEyevueFamily() ? "1/4 AG66 안경 연결됨" : "1/4 안경 연결됨", 20);
        }

        /** 2단계: 화질 지정 + 사진 찍기 명령. */
        private void shoot() throws Exception {
            stage.onStage(2, "2/4 사진 찍는 중…", 30);
            frames.clear();
            reader.reset();
            ble.write(HeyCyanProtocol.photoQualityFrame(quality));
            Thread.sleep(250);
            ble.write(HeyCyanProtocol.shutterFrame());

            // 안경이 보내는 카메라 상태 보고를 잠깐 들여다본다(사진 준비 신호).
            long deadline = System.currentTimeMillis() + PHOTO_READY_WAIT_MS;
            while (System.currentTimeMillis() < deadline) {
                HeyCyanProtocol.Frame frame = frames.poll(250, TimeUnit.MILLISECONDS);
                if (frame == null) {
                    continue;
                }
                if (frame.isRefusal()) {
                    throw new IllegalStateException(
                            "안경이 촬영 명령을 거절했습니다(기기 인증 필요). "
                                    + "안경 앱(Prism Pro)으로 한 번 연결해 인증한 뒤 다시 시도해 주세요.");
                }
                if (frame.isCameraReport()) {
                    Log.i(TAG, "camera report: " + hex(frame.payload));
                }
                if (frame.isPicturePacket()) {
                    // 이미 사진이 오고 있다: 대기 없이 바로 받는다.
                    frames.offer(frame);
                    return;
                }
            }
        }

        /** 3단계: 사진 조각 받기. */
        private byte[] download() throws Exception {
            stage.onStage(3, "3/4 사진 받는 중…", 40);
            HeyCyanProtocol.PictureAssembler assembler = new HeyCyanProtocol.PictureAssembler();
            int highest = -1;
            int nextToRequest = 0;
            long started = System.currentTimeMillis();
            long lastPacketAt = started;
            int recoveries = 0;
            int emptySessions = 0;

            nextToRequest = requestWindow(assembler, highest, nextToRequest);

            while (System.currentTimeMillis() - started < TRANSFER_DEADLINE_MS) {
                HeyCyanProtocol.Frame frame = frames.poll(250, TimeUnit.MILLISECONDS);
                if (frame == null) {
                    if (System.currentTimeMillis() - lastPacketAt < TRANSFER_STALL_MS) {
                        continue;
                    }
                    // 조용해졌다: 빠진 조각(또는 처음)을 다시 달라고 한다.
                    if (recoveries >= 8) {
                        break;
                    }
                    recoveries++;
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
                    Log.i(TAG, "camera report during transfer: " + hex(frame.payload));
                    continue;
                }
                if (!frame.isPicturePacket()) {
                    continue;
                }
                int total = frame.pictureCount();
                if (total == 0) {
                    // 안경 쪽 전송 세션이 닫혔다. 사진이 아직 없으면 처음부터 다시 요청한다.
                    emptySessions++;
                    Log.i(TAG, "glasses reported an empty transfer session (" + emptySessions + ")");
                    if (assembler.receivedCount() == 0) {
                        if (emptySessions > 12) {
                            throw new IllegalStateException(
                                    "안경이 사진을 보내지 않았습니다. 안경을 착용하고 다시 시도해 주세요.");
                        }
                        Thread.sleep(400);
                        nextToRequest = 0;
                        highest = -1;
                        nextToRequest = requestWindow(assembler, highest, nextToRequest);
                        lastPacketAt = System.currentTimeMillis();
                    }
                    continue;
                }
                if (assembler.accept(frame)) {
                    lastPacketAt = System.currentTimeMillis();
                    recoveries = 0;
                    highest = Math.max(highest, frame.pictureIndex());
                    if (assembler.byteCount() > MAX_IMAGE_BYTES) {
                        throw new IllegalStateException("사진이 너무 큽니다.");
                    }
                    int percent = assembler.hasCount()
                            ? 40 + (int) (50.0 * assembler.receivedCount() / assembler.count())
                            : 45;
                    stage.onStage(3, "3/4 사진 받는 중… (" + assembler.receivedCount()
                            + "/" + assembler.count() + ")", percent);
                    if (assembler.isComplete()) {
                        break;
                    }
                    nextToRequest = requestWindow(assembler, highest, nextToRequest);
                }
            }

            if (!assembler.isComplete()) {
                throw new IllegalStateException("사진 전송이 끝나지 않았습니다 ("
                        + assembler.receivedCount() + "/" + assembler.count()
                        + "조각). 안경을 폰 가까이 대고 다시 시도해 주세요.");
            }
            byte[] jpeg = assembler.assemble();
            if (!HeyCyanProtocol.looksLikeJpeg(jpeg)) {
                throw new IllegalStateException("받은 사진이 온전하지 않습니다. 다시 시도해 주세요.");
            }
            if (BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length) == null) {
                throw new IllegalStateException("받은 사진을 열 수 없습니다. 다시 시도해 주세요.");
            }
            stage.onStage(3, "3/4 사진 도착 (" + (jpeg.length / 1024) + "KB)", 90);
            return jpeg;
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
            int limit = assembler.hasCount() ? assembler.count() : highest + AHEAD + 1;
            int wanted = highest + AHEAD;
            while (nextToRequest <= wanted && nextToRequest < limit) {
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
    }
}
