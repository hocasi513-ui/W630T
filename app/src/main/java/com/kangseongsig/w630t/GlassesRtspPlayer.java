package com.kangseongsig.w630t;

import android.media.MediaCodec;
import android.media.MediaFormat;
import android.os.Build;
import android.util.Log;
import android.view.Surface;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 0.9.0 — 안경의 RTSP(H.264, TCP interleaved) 영상을 받아 Android 기본 MediaCodec 으로
 * 디코딩해 SurfaceView 에 그린다.
 *
 * <p>네이티브 라이브러리(LibVLC 등) 없이 순수 자바 RTSP-over-TCP + RTP depacketizer +
 * {@link MediaCodec} 만 쓴다. 그래서 APK 가 커지지 않는다(64MiB 제한 때문).
 *
 * <p>순서: OPTIONS → DESCRIBE(SDP) → SETUP(영상 트랙, RTP/AVP/TCP;unicast;interleaved=0-1)
 * → PLAY → 인터리브된 RTP 수신 → H.264 액세스 유닛 → MediaCodec → Surface.
 * 4초마다 RTSP keepalive 를 보내고, 12초 넘게 영상 패킷이 없으면 끊긴 것으로 본다.
 * 소켓은 부르는 쪽(GlassesLivePreview)이 P2P 네트워크로 연결해 넘겨준다.
 */
public final class GlassesRtspPlayer {

    public interface Callback {
        void onVideoSize(int width, int height);

        void onFirstFrame();

        void onStreamEnded(String reason);
    }

    private static final String TAG = "GlassesRtsp";
    /** 0.9.2 — 임베디드 RTSP 서버가 첫 응답을 보내기까지 수 초 걸릴 수 있어 3초 → 7초로 늘렸다. */
    private static final int HANDSHAKE_TIMEOUT_MS = 7_000;
    private static final int KEEPALIVE_INTERVAL_MS = 4_000;
    private static final long PACKET_STALL_NS = 12_000_000_000L;
    private static final int QUEUE_CAPACITY = 24;
    private static final long FRAME_PTS_STEP_US = 33_000L;

    /** 0.9.4 — 안경 실시간 영상의 실제 해상도(1600×1200). 입력 버퍼가 큰 키프레임을 담을 만큼 넉넉하게 연다. */
    static final int DECODER_WIDTH = 1600;
    static final int DECODER_HEIGHT = 1200;
    /** 0.9.4 — 입력 버퍼 최대 크기(1MiB). 1600×1200 키프레임이 buffer.capacity() 를 넘지 않게 한다. */
    static final int DECODER_MAX_INPUT_SIZE = 1024 * 1024;
    /** 0.9.4 — Surface 가 사라졌다 돌아오기를 이만큼 기다린다(접기·화면 전환 등). */
    static final long SURFACE_WAIT_MS = 2_000L;
    /** 0.9.4 — 디코더를 다시 맞춘 뒤 출력 한 장 없이 연달아 실패해도 다시 시도해 볼 횟수. */
    static final int MAX_CONSECUTIVE_DECODER_RESETS = 3;
    /** 0.9.4 — 한 세션에서 디코더를 다시 맞추는 총 횟수 상한(깜빡이며 무한 재시작 방지). */
    static final int MAX_SESSION_DECODER_RESETS = 12;

    /** 0.9.4 — SurfaceView 가 접기·펼치기·화면 꺼짐 뒤 새 Surface 를 주면 바꿔 끼운다. */
    private volatile Surface surface;
    private final Callback callback;
    private final AtomicBoolean active = new AtomicBoolean(false);
    private final AtomicBoolean ended = new AtomicBoolean(false);
    private final AtomicInteger cseq = new AtomicInteger(1);
    private final AtomicInteger rendered = new AtomicInteger();
    /** 0.9.4 — 디코더를 다시 맞춘 뒤 키프레임을 기다리며 버린 프레임 수(진단용). */
    private final AtomicInteger skippedUntilKeyframe = new AtomicInteger();
    /** 0.9.4 — 입력 버퍼보다 커서 건너뛴 프레임 수(진단용). */
    private final AtomicInteger skippedOversize = new AtomicInteger();
    private final ArrayBlockingQueue<byte[]> queue = new ArrayBlockingQueue<>(QUEUE_CAPACITY);
    private final CountDownLatch firstUnit = new CountDownLatch(1);
    private final Object writeLock = new Object();

    private volatile Socket socket;
    private volatile InputStream input;
    private volatile OutputStream output;
    private volatile String url;
    private volatile String session;
    private volatile String aggregateUrl;
    private volatile String keepaliveMethod = "OPTIONS";
    private volatile MediaCodec codec;
    private volatile String failure;
    private volatile boolean opened;
    private volatile int videoWidth = -1;
    private volatile int videoHeight = -1;
    private volatile long lastPacketAt;
    private volatile int packets;
    private volatile long bytes;
    private volatile Thread readerThread;
    private volatile Thread decoderThread;
    private volatile Thread keepaliveThread;
    private byte[] spsNal;
    private byte[] ppsNal;

    public GlassesRtspPlayer(Surface surface, Callback callback) {
        this.surface = surface;
        this.callback = callback;
    }

    public String url() {
        return url;
    }

    public int videoWidth() {
        return videoWidth;
    }

    public int videoHeight() {
        return videoHeight;
    }

    public int renderedFrames() {
        return rendered.get();
    }

    /**
     * 0.9.4 — 디코더가 그릴 화면을 바꾼다. SurfaceView 의 Surface 가 사라지면(null) 죽은 Surface 로
     * 계속 그리지 않고 코덱을 놓은 채 새 Surface 를 기다린다.
     */
    public void updateSurface(Surface newSurface) {
        Surface old = this.surface;
        if (old == newSurface) {
            return;
        }
        this.surface = newSurface;
        Log.i(TAG, "surface updated: " + (newSurface == null ? "null"
                : (newSurface.isValid() ? "valid" : "invalid")));
    }

    /** 0.9.4 — 지금 디코더에 넘겨준 Surface(시험용). */
    Surface currentSurface() {
        return surface;
    }

    private boolean isSurfaceUsable() {
        Surface s = surface;
        try {
            return s != null && s.isValid();
        } catch (RuntimeException e) {
            return false;
        }
    }

    public int packetCount() {
        return packets;
    }

    /** 0.9.4 — 디코더 복구 뒤 키프레임을 기다리며 버린 프레임 수(진단용). */
    public int skippedFrames() {
        return skippedUntilKeyframe.get() + skippedOversize.get();
    }

    public long byteCount() {
        return bytes;
    }

    /**
     * 이미 연결된 소켓으로 RTSP 협상을 하고 디코더를 시작한다.
     * 첫 영상 패킷(액세스 유닛)이 올 때까지 [firstPacketTimeoutMs] 만큼 기다린 뒤 true.
     * 실패하면 소켓을 닫고 IOException.
     */
    public boolean open(Socket connected, String rtspUrl, long firstPacketTimeoutMs) throws IOException {
        if (connected == null || rtspUrl == null) {
            throw new IOException("RTSP 연결 정보가 없습니다");
        }
        if (surface == null || !surface.isValid()) {
            throw new IOException("화면이 아직 준비되지 않았습니다");
        }
        this.socket = connected;
        this.url = rtspUrl;
        this.input = connected.getInputStream();
        this.output = connected.getOutputStream();
        connected.setSoTimeout(HANDSHAKE_TIMEOUT_MS);
        connected.setTcpNoDelay(true);
        active.set(true);
        try {
            // 0.9.2 — OPTIONS 는 참고만 한다(4xx/5xx 를 주는 서버도 있어 DESCRIBE 부터는 계속 진행).
            Response options = request("OPTIONS", rtspUrl);
            if (options.status == 200) {
                String publicHeader = options.header("Public");
                if (publicHeader != null && publicHeader.toUpperCase(Locale.ROOT).contains("GET_PARAMETER")) {
                    keepaliveMethod = "GET_PARAMETER";
                }
            }
            Response describe = request("DESCRIBE", rtspUrl, "Accept: application/sdp");
            if (describe.status != 200) {
                throw new IOException("RTSP DESCRIBE " + describe.status + statusReason(describe));
            }
            String base = describe.header("Content-Base");
            if (base == null) {
                base = describe.header("Content-Location");
            }
            LivePreviewProtocol.Sdp sdp;
            try {
                sdp = LivePreviewProtocol.parseSdp(describe.body, rtspUrl, base);
            } catch (IllegalArgumentException e) {
                throw new IOException("SDP 해석 실패: " + e.getMessage());
            }
            aggregateUrl = sdp.aggregateUrl;
            spsNal = sdp.sps;
            ppsNal = sdp.pps;
            List<String> setupHeaders = new ArrayList<>();
            setupHeaders.add("Transport: RTP/AVP/TCP;unicast;interleaved=0-1");
            Response setup = request("SETUP", sdp.videoControlUrl,
                    setupHeaders.toArray(new String[0]));
            if (setup.status != 200) {
                throw new IOException("RTSP SETUP " + setup.status + statusReason(setup));
            }
            String transport = setup.header("Transport");
            if (transport != null && !transport.toUpperCase(Locale.ROOT).contains("INTERLEAVED")) {
                // TCP interleaved 를 요청했는데 UDP 등 다른 전송을 골랐으면 이 소켓으로는 RTP 가 오지 않는다.
                throw new IOException("RTSP SETUP Transport: " + transport);
            }
            String sess = setup.header("Session");
            session = sess == null ? null : sess.split(";")[0].trim();
            configureDecoder();
            List<String> playHeaders = new ArrayList<>();
            if (session != null) {
                playHeaders.add("Session: " + session);
            }
            // 0.9.2 — LibVLC(official app)와 같이 Range: npt=0.000- 를 붙인다.
            playHeaders.add("Range: npt=0.000-");
            Response play = request("PLAY", sdp.aggregateUrl,
                    playHeaders.toArray(new String[0]));
            if (play.status != 200) {
                throw new IOException("RTSP PLAY " + play.status + statusReason(play));
            }
            connected.setSoTimeout(0);
            lastPacketAt = System.nanoTime();
            decoderThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    decoderLoop();
                }
            }, "glasses-rtsp-decoder");
            decoderThread.setDaemon(true);
            decoderThread.start();
            readerThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    readerLoop();
                }
            }, "glasses-rtsp-reader");
            readerThread.setDaemon(true);
            readerThread.start();
            keepaliveThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    keepaliveLoop();
                }
            }, "glasses-rtsp-keepalive");
            keepaliveThread.setDaemon(true);
            keepaliveThread.start();

            boolean got = firstUnit.await(firstPacketTimeoutMs, TimeUnit.MILLISECONDS);
            if (failure != null) {
                throw new IOException(failure);
            }
            if (!got) {
                throw new IOException("첫 영상 패킷이 오지 않았습니다");
            }
            opened = true;
            return true;
        } catch (IOException e) {
            stop();
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            stop();
            throw new IOException("중단되었습니다");
        } catch (RuntimeException e) {
            stop();
            throw new IOException(formatDecoderError(e));
        }
    }

    /** 디코더·수신 스레드를 멈추고 소켓과 코덱을 정리한다. 여러 번 불러도 안전하다. */
    public void stop() {
        active.set(false);
        Socket s = socket;
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
        releaseCodecQuietly();
        Thread r = readerThread;
        if (r != null) {
            r.interrupt();
        }
        Thread d = decoderThread;
        if (d != null) {
            d.interrupt();
        }
        Thread k = keepaliveThread;
        if (k != null) {
            k.interrupt();
        }
        queue.clear();
        firstUnit.countDown();
    }

    // ---- RTSP 협상 ----

    /** "RTSP/1.0 404 Not Found" → " (Not Found)". 없으면 빈 문자열. */
    private static String statusReason(Response response) {
        String line = response.firstLine == null ? "" : response.firstLine.trim();
        int first = line.indexOf(' ');
        if (first < 0) {
            return "";
        }
        String rest = line.substring(first + 1).trim();
        int second = rest.indexOf(' ');
        if (second < 0) {
            return "";
        }
        String reason = rest.substring(second + 1).trim();
        return reason.isEmpty() ? "" : " (" + reason + ")";
    }

    private static final class Response {
        int status;
        String firstLine = "";
        String headerBlock = "";
        byte[] body = new byte[0];

        String header(String name) {
            return LivePreviewProtocol.headerValue(headerBlock, name);
        }
    }

    private Response request(String method, String target, String... headers) throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append(method).append(' ').append(target).append(" RTSP/1.0\r\n");
        sb.append("CSeq: ").append(cseq.getAndIncrement()).append("\r\n");
        sb.append("User-Agent: AirVoiceAI\r\n");
        for (String header : headers) {
            sb.append(header).append("\r\n");
        }
        sb.append("\r\n");
        send(sb.toString());
        InputStream in = input;
        while (true) {
            int first = in.read();
            if (first < 0) {
                throw new IOException("안경 RTSP 연결이 닫혔습니다");
            }
            if (first == '$') {
                skipInterleaved(in);
                continue;
            }
            Response response = readResponse(in, first);
            if (response.firstLine.startsWith("RTSP/")) {
                return response;
            }
            // 안경이 보낸 요청(keepalive 등)에는 200 OK 로 답하고 우리 응답을 계속 기다린다.
            String cseqValue = LivePreviewProtocol.headerValue(response.headerBlock, "CSeq");
            send("RTSP/1.0 200 OK\r\nCSeq: " + (cseqValue == null ? "0" : cseqValue) + "\r\n\r\n");
        }
    }

    private void send(String text) throws IOException {
        OutputStream out = output;
        if (out == null) {
            throw new IOException("RTSP 연결이 없습니다");
        }
        byte[] data = text.getBytes(StandardCharsets.US_ASCII);
        synchronized (writeLock) {
            out.write(data);
            out.flush();
        }
    }

    private static Response readResponse(InputStream in, int first) throws IOException {
        Response response = new Response();
        response.headerBlock = readHeaderBlock(in, first);
        int nl = response.headerBlock.indexOf('\n');
        response.firstLine = (nl >= 0 ? response.headerBlock.substring(0, nl) : response.headerBlock).trim();
        response.status = LivePreviewProtocol.statusCode(response.firstLine);
        response.body = readBody(in, response.headerBlock);
        return response;
    }

    private static String readHeaderBlock(InputStream in, int first) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream(256);
        buf.write(first);
        int lineEnds = 0;
        while (true) {
            int b = in.read();
            if (b < 0) {
                throw new IOException("RTSP 응답이 잘렸습니다");
            }
            buf.write(b);
            if (b == '\n') {
                lineEnds++;
                if (lineEnds >= 2) {
                    break;
                }
            } else if (b != '\r') {
                lineEnds = 0;
            }
        }
        return new String(buf.toByteArray(), StandardCharsets.US_ASCII);
    }

    private static byte[] readBody(InputStream in, String headerBlock) throws IOException {
        String cl = LivePreviewProtocol.headerValue(headerBlock, "Content-Length");
        int length = 0;
        if (cl != null) {
            try {
                length = Integer.parseInt(cl.trim());
            } catch (NumberFormatException ignored) {
            }
        }
        if (length <= 0 || length > 1_048_576) {
            return new byte[0];
        }
        byte[] body = new byte[length];
        readFully(in, body, length);
        return body;
    }

    private static void readFully(InputStream in, byte[] buf, int length) throws IOException {
        int offset = 0;
        while (offset < length) {
            int n = in.read(buf, offset, length - offset);
            if (n < 0) {
                throw new IOException("연결이 닫혔습니다");
            }
            offset += n;
        }
    }

    private static void skipInterleaved(InputStream in) throws IOException {
        byte[] head = new byte[3];
        readFully(in, head, 3);
        int size = ((head[1] & 0xFF) << 8) | (head[2] & 0xFF);
        byte[] skip = new byte[Math.min(size, 8192)];
        int left = size;
        while (left > 0) {
            int n = in.read(skip, 0, Math.min(left, skip.length));
            if (n < 0) {
                throw new IOException("연결이 닫혔습니다");
            }
            left -= n;
        }
    }

    // ---- 디코더 ----

    /** 0.9.4 — 디코더 MediaFormat. 실제 해상도는 SPS 로 디코더가 알아내고(출력 포맷 변경 때 onVideoSize),
     * 여기서는 1600×1200 입력 버퍼가 키프레임을 담을 만큼 크도록 최대 입력 크기를 지정한다. */
    static MediaFormat createDecoderFormat() {
        MediaFormat format = MediaFormat.createVideoFormat("video/avc", DECODER_WIDTH, DECODER_HEIGHT);
        format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, DECODER_MAX_INPUT_SIZE);
        return format;
    }

    private void configureDecoder() throws IOException {
        Surface target = surface;
        if (target == null || !target.isValid()) {
            throw new IOException("화면(Surface)이 아직 준비되지 않아 디코더를 열 수 없습니다");
        }
        MediaCodec c = null;
        try {
            MediaFormat format = createDecoderFormat();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                try {
                    format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1);
                } catch (Exception ignored) {
                }
            }
            c = MediaCodec.createDecoderByType("video/avc");
            c.configure(format, target, null, 0);
            c.start();
            codec = c;
        } catch (Exception e) {
            if (c != null) {
                try {
                    c.release();
                } catch (Exception ignored) {
                }
            }
            throw new IOException("H.264 디코더를 열지 못했습니다: " + formatDecoderError(e));
        }
    }

    private void releaseCodecQuietly() {
        MediaCodec c = codec;
        codec = null;
        if (c != null) {
            try {
                c.stop();
            } catch (Exception ignored) {
            }
            try {
                c.release();
            } catch (Exception ignored) {
            }
        }
    }

    /**
     * 0.9.4 — 디코더 루프. CodecException·IllegalStateException·중간 프레임 오류로 스트림 전체를
     * 바로 끊지 않고, 화면(Surface)이 살아 있으면 코덱을 비우거나 다시 만들어(configureDecoder)
     * 다음 키프레임부터 이어서 디코딩한다. 다시 맞춰 볼 한도를 넘거나 화면이 돌아오지 않을 때만
     * 이유를 구체적으로 남기고 멈춘다(빈 "디코더 오류: " 금지).
     */
    private void decoderLoop() {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        long ptsUs = 0;
        DecoderRecovery recovery = new DecoderRecovery();
        try {
            while (active.get()) {
                if (!isSurfaceUsable()) {
                    // 0.9.4 — 화면이 사라졌다(접기·화면 꺼짐 등). 죽은 Surface 로 계속 그리지 않고 코덱을 놓고 기다린다.
                    releaseCodecQuietly();
                    recovery.onSurfaceLost();
                    Thread.sleep(50);
                    continue;
                }
                MediaCodec c = codec;
                if (c == null) {
                    // Surface 가 다시 돌아왔다 — 새 Surface 로 디코더를 다시 연다.
                    try {
                        configureDecoder();
                    } catch (IOException e) {
                        fail(decoderFailureMessage(formatDecoderError(e) +
                                " — 화면이 돌아왔지만 디코더를 다시 열지 못했습니다",
                                recovery.consecutiveResets(), recovery.sessionResets()));
                        return;
                    }
                    recovery.requireKeyframe();
                    continue;
                }
                try {
                    boolean drained = false;
                    int out = c.dequeueOutputBuffer(info, 0);
                    if (out >= 0) {
                        c.releaseOutputBuffer(out, true);
                        drained = true;
                        recovery.onRenderedFrame();
                        if (rendered.incrementAndGet() == 1) {
                            try {
                                callback.onFirstFrame();
                            } catch (Exception ignored) {
                            }
                        }
                    } else if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        MediaFormat format = c.getOutputFormat();
                        if (format.containsKey(MediaFormat.KEY_WIDTH)) {
                            videoWidth = format.getInteger(MediaFormat.KEY_WIDTH);
                        }
                        if (format.containsKey(MediaFormat.KEY_HEIGHT)) {
                            videoHeight = format.getInteger(MediaFormat.KEY_HEIGHT);
                        }
                        try {
                            callback.onVideoSize(videoWidth, videoHeight);
                        } catch (Exception ignored) {
                        }
                    }
                    byte[] unit = queue.poll(drained ? 0 : 8, TimeUnit.MILLISECONDS);
                    if (unit != null) {
                        if (recovery.shouldDrop(unit)) {
                            // 다시 맞춘 뒤에는 참조가 끊긴 P 프레임을 넣지 않고 다음 키프레임까지 기다린다.
                            skippedUntilKeyframe.incrementAndGet();
                        } else {
                            int inIndex = c.dequeueInputBuffer(10_000);
                            if (inIndex >= 0) {
                                ByteBuffer buffer = c.getInputBuffer(inIndex);
                                if (buffer != null) {
                                    if (unit.length > buffer.capacity()) {
                                        // 버퍼보다 큰 프레임은 잘라 넣지 않고 건너뛴다(다음 키프레임까지 기다린다).
                                        c.queueInputBuffer(inIndex, 0, 0, ptsUs, 0);
                                        recovery.onOversizeFrame();
                                        skippedOversize.incrementAndGet();
                                    } else {
                                        buffer.clear();
                                        buffer.put(unit, 0, unit.length);
                                        ptsUs += FRAME_PTS_STEP_US;
                                        c.queueInputBuffer(inIndex, 0, unit.length, ptsUs, 0);
                                        recovery.onFrameQueued(unit);
                                    }
                                }
                            }
                        }
                    }
                } catch (MediaCodec.CodecException e) {
                    if (!active.get()) {
                        break;
                    }
                    String detail = formatDecoderError(e);
                    Log.w(TAG, "decoder codec error: " + detail);
                    if (!recoverAfterError(recovery, detail, e)) {
                        return;
                    }
                } catch (IllegalStateException e) {
                    if (!active.get()) {
                        break;
                    }
                    String detail = formatDecoderError(e);
                    Log.w(TAG, "decoder state error: " + detail);
                    if (!recoverAfterError(recovery, detail, e)) {
                        return;
                    }
                } catch (RuntimeException e) {
                    if (!active.get()) {
                        break;
                    }
                    String detail = formatDecoderError(e);
                    Log.w(TAG, "decoder runtime error: " + detail);
                    if (!recoverAfterError(recovery, detail, e)) {
                        return;
                    }
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            if (active.get()) {
                fail("디코더 오류: " + formatDecoderError(e));
            }
        }
    }

    /**
     * 0.9.4 — 디코더 오류 한 번을 처리한다. 다시 맞춰 볼 수 있으면 코덱을 비우거나(transient) 새로 만들어
     * 다음 키프레임부터 이어 간다. 한도를 넘었거나 화면이 끝내 돌아오지 않으면 이유를 남기고 멈춘다.
     *
     * @return 계속 디코딩할 수 있으면 true, 스트림을 멈췄으면 false
     */
    private boolean recoverAfterError(DecoderRecovery recovery, String detail, Throwable error) {
        if (!recovery.onFailure()) {
            fail(decoderFailureMessage(detail, recovery.consecutiveResets(), recovery.sessionResets()));
            return false;
        }
        if (!isSurfaceUsable()) {
            boolean restored = awaitSurfaceUsable(SURFACE_WAIT_MS);
            if (!active.get()) {
                return false;
            }
            if (!restored) {
                fail(decoderFailureMessage(detail
                        + " — 화면(Surface)이 사라져 디코딩을 이어 갈 수 없습니다",
                        recovery.consecutiveResets(), recovery.sessionResets()));
                return false;
            }
        }
        MediaCodec c = codec;
        boolean flushed = false;
        if (c != null && error instanceof MediaCodec.CodecException
                && ((MediaCodec.CodecException) error).isTransient()) {
            // 일시적(transient) 오류 — 먼저 코덱을 비워(flush) 다음 키프레임부터 이어 볼 수 있으면 그렇게 한다.
            try {
                c.flush();
                flushed = true;
            } catch (RuntimeException flushError) {
                Log.w(TAG, "decoder flush failed: " + formatDecoderError(flushError));
            }
        }
        if (!flushed) {
            releaseCodecQuietly();
            try {
                configureDecoder();
            } catch (IOException configureError) {
                fail(decoderFailureMessage(detail + " → " + formatDecoderError(configureError),
                        recovery.consecutiveResets(), recovery.sessionResets()));
                return false;
            }
        }
        queue.clear();
        recovery.requireKeyframe();
        Log.i(TAG, "decoder recovered (" + recovery.describe() + "): " + detail);
        return true;
    }

    private boolean awaitSurfaceUsable(long timeoutMs) {
        long deadline = System.nanoTime() + timeoutMs * 1_000_000L;
        while (active.get() && System.nanoTime() < deadline) {
            if (isSurfaceUsable()) {
                return true;
            }
            try {
                Thread.sleep(25);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return isSurfaceUsable();
    }

    /**
     * 0.9.4 — 디코더 오류를 화면에 보여 줄 한 줄로 바꾼다. e.getMessage() 가 null 이어도 빈 문자열이
     * 되지 않게 예외 이름을 쓰고, MediaCodec.CodecException 은 errorCode·recoverable·transient·
     * diagnosticInfo 를 함께 남긴다.
     */
    static String formatDecoderError(Throwable e) {
        return formatDecoderError(e, 0);
    }

    private static String formatDecoderError(Throwable e, int depth) {
        if (e == null) {
            return "알 수 없는 오류";
        }
        if (e instanceof MediaCodec.CodecException) {
            MediaCodec.CodecException ce = (MediaCodec.CodecException) e;
            String formatted = formatCodecError(ce.getMessage(), ce.getErrorCode(), ce.isRecoverable(),
                    ce.isTransient(), ce.getDiagnosticInfo());
            return appendCause(formatted, ce.getCause(), ce, depth);
        }
        String name = e.getClass().getSimpleName();
        if (name == null || name.isEmpty()) {
            name = e.getClass().getName();
        }
        String message = e.getMessage();
        String formatted = message == null || message.trim().isEmpty()
                ? name : name + ": " + message.trim();
        return appendCause(formatted, e.getCause(), e, depth);
    }

    private static String appendCause(String formatted, Throwable cause, Throwable self, int depth) {
        if (cause == null || cause == self || depth >= 3) {
            return formatted;
        }
        String causeText = formatDecoderError(cause, depth + 1);
        if (causeText.isEmpty() || formatted.contains(causeText)) {
            return formatted;
        }
        return formatted + " ← " + causeText;
    }

    /** MediaCodec.CodecException 한 건을 사람이 읽는 한 줄로 만든다. */
    static String formatCodecError(String message, int errorCode, boolean recoverable,
                                   boolean isTransient, String diagnosticInfo) {
        StringBuilder sb = new StringBuilder("CodecException");
        sb.append(" (errorCode=").append(errorCode)
                .append(", recoverable=").append(recoverable)
                .append(", transient=").append(isTransient);
        String diag = diagnosticInfo == null ? "" : diagnosticInfo.trim();
        if (!diag.isEmpty()) {
            sb.append(", diagnostic=").append(diag);
        }
        sb.append(')');
        String msg = message == null ? "" : message.trim();
        if (!msg.isEmpty()) {
            sb.append(": ").append(msg);
        }
        return sb.toString();
    }

    /** 0.9.4 — 최종 실패 문구. 이유가 비어 있지 않게 보장하고 복구 시도 횟수를 함께 남긴다. */
    static String decoderFailureMessage(String detail, int consecutiveResets, int sessionResets) {
        String reason = detail == null || detail.trim().isEmpty() ? "알 수 없는 오류" : detail.trim();
        return "디코더 오류: " + reason + " (복구 " + sessionResets + "회 시도 후 중단 · 연속 "
                + consecutiveResets + "회)";
    }

    /**
     * 0.9.4 — 디코더 재시도 횟수와 "다음 키프레임부터" 규칙을 한 곳에 모은다.
     */
    static final class DecoderRecovery {
        private int consecutiveResets;
        private int sessionResets;
        private boolean awaitingKeyframe;

        int consecutiveResets() {
            return consecutiveResets;
        }

        int sessionResets() {
            return sessionResets;
        }

        boolean awaitingKeyframe() {
            return awaitingKeyframe;
        }

        /** 오류 한 번을 기록한다. 연속 3회·세션 12회 안이면 다시 맞춰 볼 수 있다(true). */
        boolean onFailure() {
            consecutiveResets++;
            sessionResets++;
            awaitingKeyframe = true;
            return consecutiveResets <= MAX_CONSECUTIVE_DECODER_RESETS
                    && sessionResets <= MAX_SESSION_DECODER_RESETS;
        }

        /** 출력 버퍼를 하나 화면에 냈다 — 연속 실패 횟수를 0으로 되돌린다. */
        void onRenderedFrame() {
            consecutiveResets = 0;
        }

        /** 다시 맞춘 뒤에는 SPS/PPS 가 붙은 키프레임부터 넣어야 한다. 키프레임이 아니면 버린다. */
        boolean shouldDrop(byte[] unit) {
            return awaitingKeyframe && !LivePreviewProtocol.isKeyframe(unit);
        }

        /** 디코더에 프레임을 넣었다. 키프레임을 넣으면 다시 키프레임을 기다리지 않는다. */
        void onFrameQueued(byte[] unit) {
            if (LivePreviewProtocol.isKeyframe(unit)) {
                awaitingKeyframe = false;
            }
        }

        /** 버퍼 용량보다 커서 건너뛴 프레임 — 참조가 끊겼으니 다음 키프레임부터 다시 시작한다. */
        void onOversizeFrame() {
            awaitingKeyframe = true;
        }

        void requireKeyframe() {
            awaitingKeyframe = true;
        }

        void onSurfaceLost() {
            awaitingKeyframe = true;
        }

        String describe() {
            return "연속 " + consecutiveResets + "회, 세션 " + sessionResets + "회";
        }
    }

    // ---- 수신 ----

    private void readerLoop() {
        LivePreviewProtocol.H264Depacketizer depacketizer =
                new LivePreviewProtocol.H264Depacketizer(spsNal, ppsNal);
        byte[] head = new byte[3];
        try {
            InputStream in = input;
            while (active.get()) {
                int first = in.read();
                if (first < 0) {
                    break;
                }
                if (first == '$') {
                    readFully(in, head, 3);
                    int channel = head[0] & 0xFF;
                    int size = ((head[1] & 0xFF) << 8) | (head[2] & 0xFF);
                    if (size > 512 * 1024) {
                        throw new IOException("RTP 패킷이 너무 큽니다 (" + size + ")");
                    }
                    byte[] payload = new byte[size];
                    readFully(in, payload, size);
                    lastPacketAt = System.nanoTime();
                    if (channel == 0) {
                        packets++;
                        bytes += size;
                        List<byte[]> units = depacketizer.onPacket(payload, size);
                        for (byte[] unit : units) {
                            enqueue(unit);
                        }
                    }
                } else {
                    String headerBlock = readHeaderBlock(in, first);
                    readBody(in, headerBlock);
                    String firstLine = headerBlock;
                    int nl = headerBlock.indexOf('\n');
                    if (nl >= 0) {
                        firstLine = headerBlock.substring(0, nl).trim();
                    }
                    if (!firstLine.startsWith("RTSP/")) {
                        String cseqValue = LivePreviewProtocol.headerValue(headerBlock, "CSeq");
                        send("RTSP/1.0 200 OK\r\nCSeq: " + (cseqValue == null ? "0" : cseqValue) + "\r\n\r\n");
                    }
                }
            }
            if (active.get()) {
                fail("안경 RTSP 스트림이 끊어졌습니다");
            }
        } catch (IOException e) {
            if (active.get()) {
                // 0.9.5 — 메시지가 null 이어도 "RTSP 수신 오류: null" 이 되지 않게 하고,
                // GlassesLivePreview 가 일시적 끊김(Software caused connection abort·ECONNRESET 등)을
                // 알아보고 같은 주소로 자동 재연결할 수 있게 이유를 그대로 남긴다.
                fail("RTSP 수신 오류: " + LivePreviewProtocol.describeError(e));
            }
        }
    }

    private void enqueue(byte[] unit) {
        if (!queue.offer(unit)) {
            queue.poll();
            queue.offer(unit);
        }
        firstUnit.countDown();
    }

    private void keepaliveLoop() {
        try {
            while (active.get()) {
                Thread.sleep(KEEPALIVE_INTERVAL_MS);
                if (!active.get()) {
                    break;
                }
                if (lastPacketAt > 0 && System.nanoTime() - lastPacketAt > PACKET_STALL_NS) {
                    fail("안경 영상이 12초 넘게 오지 않습니다");
                    break;
                }
                StringBuilder sb = new StringBuilder();
                sb.append(keepaliveMethod).append(' ')
                        .append(aggregateUrl == null ? url : aggregateUrl).append(" RTSP/1.0\r\n");
                sb.append("CSeq: ").append(cseq.getAndIncrement()).append("\r\n");
                if (session != null) {
                    sb.append("Session: ").append(session).append("\r\n");
                }
                sb.append("\r\n");
                send(sb.toString());
            }
        } catch (InterruptedException ignored) {
        } catch (IOException e) {
            if (active.get()) {
                fail("RTSP keepalive 오류: " + LivePreviewProtocol.describeError(e));
            }
        }
    }

    private void fail(String reason) {
        if (!active.get()) {
            return;
        }
        if (!ended.compareAndSet(false, true)) {
            return;
        }
        failure = reason;
        Log.w(TAG, "stream failed: " + reason + " (" + url + ")");
        firstUnit.countDown();
        if (opened) {
            try {
                callback.onStreamEnded(reason);
            } catch (Exception ignored) {
            }
        }
    }
}
