package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.content.ComponentName;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.media.MediaCodec;
import android.media.MediaFormat;
import android.view.Surface;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.reflect.Constructor;

/**
 * 0.9.4 — 안경 영상 디코더 복구·오류 문구 시험.
 *
 * <p>0.9.3 실기기(Galaxy Z Fold + W630T_A3E2)에서 스크린샷에
 * {@code 안경 영상이 끊어졌습니다. (디코더 오류: )} 처럼 원인 없는 빈 오류가 났다.
 * 여기서는 ① 예외 메시지가 null 이어도 빈 문구가 되지 않는 오류 형식,
 * ② MediaCodec.CodecException 의 errorCode·recoverable·transient·diagnostic 표시,
 * ③ 연속 3회·세션 12회 디코더 재시도 한도와 "다음 키프레임부터" 규칙,
 * ④ 1600×1200 · 최대 입력 크기(1MiB) 디코더 포맷, ⑤ Surface 교체·제거,
 * ⑥ 접기/펼치기에 액티비티를 다시 만들지 않는 Manifest 설정을 확인한다.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class GlassesRtspPlayerTest {

    private static final byte[] START = {0, 0, 0, 1};
    private static final byte[] SPS = {0x67, 0x42, (byte) 0xC0, 0x1F};
    private static final byte[] PPS = {0x68, (byte) 0xCE, 0x3C, (byte) 0x80};
    private static final byte[] IDR = {0x65, (byte) 0x88, (byte) 0x84, 0x21};
    private static final byte[] P_FRAME = {0x41, (byte) 0x9A, 0x01, 0x02};

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            out.write(part, 0, part.length);
        }
        return out.toByteArray();
    }

    private static byte[] keyframe() {
        return concat(START, SPS, START, PPS, START, IDR);
    }

    private static byte[] pFrame() {
        return concat(START, P_FRAME);
    }

    /** Robolectric android-all 의 CodecException 생성자는 패키지 안에서만 열려 있어 되돌림으로 만든다. */
    private static MediaCodec.CodecException newCodecException(int errorCode, int actionCode,
                                                               String message) throws Exception {
        Constructor<MediaCodec.CodecException> ctor = MediaCodec.CodecException.class
                .getDeclaredConstructor(int.class, int.class, String.class);
        ctor.setAccessible(true);
        return ctor.newInstance(errorCode, actionCode, message);
    }

    // ---- 1. 오류 문구: 빈 "(디코더 오류: )" 금지 ----

    @Test
    public void formatDecoderErrorNeverEmptyEvenWithoutMessage() throws Exception {
        String nullMessage = GlassesRtspPlayer.formatDecoderError(new IllegalStateException());
        assertEquals("메시지가 null 이면 예외 이름을 보여 준다", "IllegalStateException", nullMessage);
        assertFalse("빈 결과 금지", nullMessage.trim().isEmpty());

        String blank = GlassesRtspPlayer.formatDecoderError(new RuntimeException("   "));
        assertEquals("공백 메시지도 예외 이름만 남긴다", "RuntimeException", blank);

        assertEquals("RuntimeException: boom",
                GlassesRtspPlayer.formatDecoderError(new RuntimeException("boom")));
        assertEquals("알 수 없는 오류", GlassesRtspPlayer.formatDecoderError(null));

        Throwable[] samples = {
                new IllegalStateException(),
                newCodecException(1100, 0, null),
                new RuntimeException("failed to queue input buffer"),
                new IOException(),
                new NullPointerException(),
        };
        for (Throwable t : samples) {
            String text = GlassesRtspPlayer.formatDecoderError(t);
            assertNotNull(text);
            assertFalse("빈 오류 문구가 나오면 안 된다: " + t.getClass(), text.trim().isEmpty());
            assertFalse("콜론만 남기면 안 된다", text.endsWith(":") || text.endsWith(": "));
            String full = "디코더 오류: " + text;
            assertFalse("(디코더 오류: ) 가 다시 나오면 안 된다", full.trim().equals("디코더 오류:"));
        }
    }

    @Test
    public void formatDecoderErrorIncludesNestedCause() {
        Throwable nested = new IllegalStateException("wrapper", new IOException());
        String text = GlassesRtspPlayer.formatDecoderError(nested);
        assertTrue(text.startsWith("IllegalStateException: wrapper"));
        assertTrue("원인 예외 이름을 함께 남긴다", text.contains("IOException"));
        assertTrue(text.contains("←"));

        // 원인이 여러 겹이어도 마지막 원인까지 따라간다
        Throwable deep = new RuntimeException("l1", new IllegalStateException("l2", new IOException("l3")));
        String deepText = GlassesRtspPlayer.formatDecoderError(deep);
        assertEquals("RuntimeException: l1 ← IllegalStateException: l2 ← IOException: l3", deepText);
    }

    // ---- 2. MediaCodec.CodecException 상세 ----

    @Test
    public void formatCodecErrorShowsErrorCodeRecoverableTransientAndDiagnostic() {
        String withDiag = GlassesRtspPlayer.formatCodecError("codec failed", 1100, true, false,
                " OMX.qcom.video.decoder.avc ");
        assertTrue(withDiag.startsWith("CodecException"));
        assertTrue(withDiag.contains("errorCode=1100"));
        assertTrue(withDiag.contains("recoverable=true"));
        assertTrue(withDiag.contains("transient=false"));
        assertTrue(withDiag.contains("diagnostic=OMX.qcom.video.decoder.avc"));
        assertTrue(withDiag.contains(": codec failed"));

        String minimal = GlassesRtspPlayer.formatCodecError(null, -1000, false, true, null);
        assertTrue(minimal.contains("errorCode=-1000"));
        assertTrue(minimal.contains("recoverable=false"));
        assertTrue(minimal.contains("transient=true"));
        assertFalse("진단 정보가 없으면 diagnostic= 은 붙이지 않는다", minimal.contains("diagnostic="));
        assertFalse("메시지가 없으면 콜론도 붙이지 않는다", minimal.contains(": "));
        assertFalse(minimal.trim().isEmpty());
    }

    @Test
    public void formatDecoderErrorReadsCodecExceptionInstance() throws Exception {
        MediaCodec.CodecException ce = newCodecException(1100, 0, null);
        String text = GlassesRtspPlayer.formatDecoderError(ce);
        assertTrue("예외 이름", text.startsWith("CodecException (errorCode=1100"));
        assertTrue("recoverable 값을 그대로 읽는다",
                text.contains("recoverable=" + ce.isRecoverable()));
        assertTrue("transient 값을 그대로 읽는다",
                text.contains("transient=" + ce.isTransient()));
        assertFalse("빈 문구 금지", text.trim().isEmpty());

        MediaCodec.CodecException withMessage = newCodecException(0, 0, "buffer overflow");
        String withMessageText = GlassesRtspPlayer.formatDecoderError(withMessage);
        assertTrue(withMessageText.contains("): buffer overflow"));
    }

    @Test
    public void decoderFailureMessageKeepsReasonAndAttemptCounts() {
        String message = GlassesRtspPlayer.decoderFailureMessage("", 3, 3);
        assertTrue(message.startsWith("디코더 오류: "));
        assertTrue("이유가 비어 있으면 기본 문구", message.contains("알 수 없는 오류"));
        assertTrue(message.contains("복구 3회 시도 후 중단"));
        assertTrue(message.contains("연속 3회"));

        String filled = GlassesRtspPlayer.decoderFailureMessage(
                GlassesRtspPlayer.formatDecoderError(new IllegalStateException()), 4, 12);
        assertTrue(filled.contains("IllegalStateException"));
        assertTrue(filled.contains("복구 12회 시도 후 중단"));
        assertFalse(filled.trim().endsWith(":"));
    }

    // ---- 3. 디코더 재시도 카운터·키프레임 대기 규칙 ----

    @Test
    public void decoderRecoveryAllowsThreeConsecutiveResetsThenStops() {
        GlassesRtspPlayer.DecoderRecovery recovery = new GlassesRtspPlayer.DecoderRecovery();
        assertEquals(3, GlassesRtspPlayer.MAX_CONSECUTIVE_DECODER_RESETS);
        assertTrue("1번째 오류는 다시 맞춰 본다", recovery.onFailure());
        assertTrue("2번째", recovery.onFailure());
        assertTrue("3번째", recovery.onFailure());
        assertEquals(3, recovery.consecutiveResets());
        assertEquals(3, recovery.sessionResets());
        assertFalse("연속 4번째 오류는 한도를 넘어 중단한다", recovery.onFailure());
    }

    @Test
    public void renderedFrameResetsConsecutiveCount() {
        GlassesRtspPlayer.DecoderRecovery recovery = new GlassesRtspPlayer.DecoderRecovery();
        assertTrue(recovery.onFailure());
        assertTrue(recovery.onFailure());
        recovery.onRenderedFrame();
        assertEquals("화면에 한 장 그리면 연속 횟수가 0", 0, recovery.consecutiveResets());
        assertTrue(recovery.onFailure());
        assertEquals(1, recovery.consecutiveResets());
        assertEquals("세션 횟수는 줄지 않는다", 3, recovery.sessionResets());
    }

    @Test
    public void decoderRecoveryCapsSessionResetsEvenWhenFramesRenderInBetween() {
        GlassesRtspPlayer.DecoderRecovery recovery = new GlassesRtspPlayer.DecoderRecovery();
        for (int i = 1; i <= GlassesRtspPlayer.MAX_SESSION_DECODER_RESETS; i++) {
            assertTrue("세션 " + i + "번째 재시도는 허용", recovery.onFailure());
            recovery.onRenderedFrame();
        }
        assertFalse("세션 상한을 넘으면 화면이 나와도 더 이상 재시작하지 않는다", recovery.onFailure());
        assertEquals(GlassesRtspPlayer.MAX_SESSION_DECODER_RESETS + 1, recovery.sessionResets());
    }

    @Test
    public void recoveryWaitsForKeyframeBeforeFeedingAgain() {
        GlassesRtspPlayer.DecoderRecovery recovery = new GlassesRtspPlayer.DecoderRecovery();
        assertFalse("처음에는 바로 넣는다", recovery.shouldDrop(pFrame()));
        assertFalse(recovery.awaitingKeyframe());

        assertTrue(recovery.onFailure());
        assertTrue("복구 직후에는 키프레임을 기다린다", recovery.awaitingKeyframe());
        assertTrue("P 프레임은 버린다", recovery.shouldDrop(pFrame()));
        assertFalse("키프레임은 넣는다", recovery.shouldDrop(keyframe()));

        recovery.onFrameQueued(keyframe());
        assertFalse("키프레임을 넣으면 다시 기다리지 않는다", recovery.awaitingKeyframe());
        assertFalse("이제 P 프레임도 넣는다", recovery.shouldDrop(pFrame()));
    }

    @Test
    public void oversizeFrameSkipsUntilNextKeyframe() {
        GlassesRtspPlayer.DecoderRecovery recovery = new GlassesRtspPlayer.DecoderRecovery();
        recovery.onFrameQueued(pFrame());
        assertFalse(recovery.awaitingKeyframe());

        recovery.onOversizeFrame();
        assertTrue("버퍼보다 커서 건너뛴 프레임 뒤에는 참조가 끊긴다", recovery.awaitingKeyframe());
        assertTrue(recovery.shouldDrop(pFrame()));
        assertFalse(recovery.shouldDrop(keyframe()));
        assertEquals("P 프레임은 키프레임이 아니다", false, LivePreviewProtocol.isKeyframe(pFrame()));
        assertEquals("IDR 은 키프레임이다", true, LivePreviewProtocol.isKeyframe(keyframe()));
    }

    // ---- 4. 디코더 포맷·Surface ----

    @Test
    public void decoderFormatIs1600x1200WithLargeInputBuffer() {
        MediaFormat format = GlassesRtspPlayer.createDecoderFormat();
        assertEquals(1600, GlassesRtspPlayer.DECODER_WIDTH);
        assertEquals(1200, GlassesRtspPlayer.DECODER_HEIGHT);
        assertEquals("video/avc", format.getString(MediaFormat.KEY_MIME));
        assertEquals(1600, format.getInteger(MediaFormat.KEY_WIDTH));
        assertEquals(1200, format.getInteger(MediaFormat.KEY_HEIGHT));
        assertEquals("입력 버퍼 상한 1MiB", 1024 * 1024, GlassesRtspPlayer.DECODER_MAX_INPUT_SIZE);
        assertEquals("1600×1200 키프레임이 buffer.capacity() 를 넘지 않게 최대 입력 크기를 지정한다",
                GlassesRtspPlayer.DECODER_MAX_INPUT_SIZE,
                format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE));
        assertTrue("최대 입력 크기는 1600×1200 해상도보다 충분히 크다",
                GlassesRtspPlayer.DECODER_MAX_INPUT_SIZE > 1600 * 1200 / 2);
    }

    @Test
    public void updateSurfaceSwitchesBetweenSurfacesAndNull() throws Exception {
        Constructor<Surface> surfaceCtor = Surface.class.getDeclaredConstructor();
        surfaceCtor.setAccessible(true);
        Surface first = surfaceCtor.newInstance();
        Surface second = surfaceCtor.newInstance();
        GlassesRtspPlayer player = new GlassesRtspPlayer(null,
                new GlassesRtspPlayer.Callback() {
                    @Override
                    public void onVideoSize(int width, int height) {
                    }

                    @Override
                    public void onFirstFrame() {
                    }

                    @Override
                    public void onStreamEnded(String reason) {
                    }
                });
        assertNull(player.currentSurface());
        player.updateSurface(first);
        assertSame("SurfaceView 가 준 새 Surface 로 바꾼다", first, player.currentSurface());
        player.updateSurface(second);
        assertSame(second, player.currentSurface());
        player.updateSurface(null);
        assertNull("Surface 가 사라지면 null 로 알린다", player.currentSurface());
        player.updateSurface(null);
        assertNull(player.currentSurface());
    }

    // ---- 5. 화면 액티비티가 접기/펼치기를 견디는 Manifest 설정 ----

    @Test
    public void liveActivityHandlesFoldConfigChangesWithoutRecreating() throws Exception {
        ActivityInfo info = RuntimeEnvironment.getApplication().getPackageManager()
                .getActivityInfo(new ComponentName(RuntimeEnvironment.getApplication(),
                        GlassesLivePreviewActivity.class), PackageManager.GET_META_DATA);
        assertTrue("화면 크기 변화(접기/펼치기)에 액티비티를 다시 만들지 않는다",
                (info.configChanges & ActivityInfo.CONFIG_SCREEN_SIZE) != 0);
        assertTrue("작은 화면 크기 변화", (info.configChanges & ActivityInfo.CONFIG_SMALLEST_SCREEN_SIZE) != 0);
        assertTrue("화면 배치 변화", (info.configChanges & ActivityInfo.CONFIG_SCREEN_LAYOUT) != 0);
        assertTrue("방향 변화", (info.configChanges & ActivityInfo.CONFIG_ORIENTATION) != 0);
    }
}
