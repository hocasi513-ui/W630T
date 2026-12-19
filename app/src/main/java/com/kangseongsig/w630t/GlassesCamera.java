package com.kangseongsig.w630t;

import android.content.Context;
import android.graphics.BitmapFactory;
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
    private static final long PHOTO_READY_WAIT_MS = 4_000L;
    private static final long TRANSFER_STALL_MS = 3_000L;
    private static final long TRANSFER_DEADLINE_MS = 90_000L;
    private static final int AHEAD = 4;
    private static final int MAX_IMAGE_BYTES = 4 * 1024 * 1024;
    /** 안경이 빈 전송 세션을 닫았다고 알려 올 때 다시 시도할 수 있는 최대 횟수. */
    private static final int MAX_EMPTY_SESSIONS = 12;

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
                link();
                shoot();
                return download();
            } finally {
                ble.setNotifyListener(null);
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
                    if (recoveries >= Recovery.MAX_RECOVERIES) {
                        break;
                    }
                    recoveries++;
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
                    // 안경 쪽 전송 세션이 닫혔다.
                    emptySessions++;
                    Log.i(TAG, "glasses reported an empty transfer session (" + emptySessions
                            + ", got " + assembler.receivedCount() + "/" + assembler.count() + ")");
                    if (assembler.receivedCount() == 0) {
                        // 사진이 아직 없으면 처음부터 다시 요청한다.
                        if (emptySessions > MAX_EMPTY_SESSIONS) {
                            throw new IllegalStateException(
                                    "안경이 사진을 보내지 않았습니다. 안경을 착용하고 다시 시도해 주세요.");
                        }
                        Thread.sleep(400);
                        nextToRequest = 0;
                        highest = -1;
                        nextToRequest = requestWindow(assembler, highest, nextToRequest);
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
                    throw new IllegalStateException(incompleteMessage(assembler));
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

        /** 조각이 다 오지 않았을 때 보여 줄 오류 문구. */
        private static String incompleteMessage(HeyCyanProtocol.PictureAssembler assembler) {
            String progress = assembler.hasCount()
                    ? assembler.receivedCount() + "/" + assembler.count() + "조각"
                    : assembler.receivedCount() + "조각";
            return "사진 전송이 끝나지 않았습니다 (" + progress
                    + "). 안경을 폰 가까이 대고 다시 시도해 주세요.";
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
