package com.kangseongsig.w630t;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 0.8.7 — "사진 전송이 끝나지 않았습니다 (32/33조각)" 오류 보강 검증.
 *
 * 1) 전송이 멈추면 빠진 조각을 창 요청에만 맡기지 않고 직접 다시 요청한다(최대 4개).
 * 2) 안경이 전송 세션을 닫았을 때(total == 0) 일부라도 받았으면 firstMissing 을 바로 재요청한다.
 * 3) 모든 재시도 뒤에도 조각이 다 안 왔어도, 이미 FF D8...FF D9 로 닫힌 JPEG 이고 디코딩되면
 *    그 사진을 그대로 살린다.
 */
public class GlassesCameraRecoveryTest {

    private static final int TOTAL = 33;

    // ---- 도우미 ----

    /** 0xFD 사진 조각 프레임 한 개. */
    private static byte[] pictureFrame(int index, int total, byte[] data) {
        byte[] payload = new byte[5 + data.length];
        payload[0] = 0x01;
        payload[1] = (byte) (total & 0xFF);
        payload[2] = (byte) ((total >>> 8) & 0xFF);
        payload[3] = (byte) (index & 0xFF);
        payload[4] = (byte) ((index >>> 8) & 0xFF);
        System.arraycopy(data, 0, payload, 5, data.length);
        return HeyCyanProtocol.frame(HeyCyanProtocol.CMD_PICTURE, payload);
    }

    /** 사진 조각 하나를 조립기에 넣는다. */
    private static void feed(HeyCyanProtocol.PictureAssembler assembler, int index, int total,
                             byte[] data) {
        HeyCyanProtocol.FrameReader reader = new HeyCyanProtocol.FrameReader();
        List<HeyCyanProtocol.Frame> frames = reader.feed(pictureFrame(index, total, data));
        assertEquals("조각 프레임 하나로 파싱", 1, frames.size());
        assertTrue("조각 " + index + " 수락", assembler.accept(frames.get(0)));
    }

    /** FF D8 ... FF D9 로 닫힌, 본문 길이 bodyLength 인 가짜 JPEG. 본문에는 FF 바이트가 없다. */
    private static byte[] closedJpeg(int bodyLength) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(0xFF);
        out.write(0xD8);                 // SOI
        out.write(0xFF);
        out.write(0xE0);                 // APP0
        out.write(0x00);
        out.write(0x10);
        for (int i = 0; i < bodyLength; i++) {
            out.write((i % 200) + 1);    // 0xFF 가 나오지 않는 몸통
        }
        out.write(0xFF);
        out.write(0xD9);                 // EOI
        return out.toByteArray();
    }

    private static final class Capture implements GlassesCamera.Recovery.FrameWriter {
        final List<byte[]> writes = new ArrayList<>();

        @Override
        public void write(byte[] frame) {
            writes.add(frame);
        }

        /** 쓴 프레임들을 요청 조각 번호 목록으로 풀어 준다. */
        int[] requestedIndices() {
            int[] indices = new int[writes.size()];
            for (int i = 0; i < writes.size(); i++) {
                HeyCyanProtocol.FrameReader reader = new HeyCyanProtocol.FrameReader();
                List<HeyCyanProtocol.Frame> parsed = reader.feed(writes.get(i));
                assertEquals("요청 프레임 하나", 1, parsed.size());
                HeyCyanProtocol.Frame frame = parsed.get(0);
                assertEquals(HeyCyanProtocol.CMD_PICTURE, frame.opcode);
                assertEquals("요청 payload 길이", 3, frame.payload.length);
                assertEquals("요청 표식 01", 0x01, frame.payload[0] & 0xFF);
                indices[i] = HeyCyanProtocol.u16(frame.payload, 1);
            }
            return indices;
        }
    }

    private static final class AlwaysDecodable implements GlassesCamera.Recovery.JpegDecoder {
        int calls = 0;
        byte[] last;

        @Override
        public boolean canDecode(byte[] jpeg) {
            calls++;
            last = jpeg;
            return true;
        }
    }

    // ---- 1. 빠진 조각 번호 고르기 (HeyCyanProtocol.PictureAssembler.missingIndices) ----

    @Test
    public void missingIndicesReturnsGapsInOrderUpToMax() {
        HeyCyanProtocol.PictureAssembler assembler = new HeyCyanProtocol.PictureAssembler(TOTAL);
        for (int i = 0; i < TOTAL; i++) {
            if (i == 5 || i == 9 || i == 12 || i == 20 || i == 32) {
                continue;
            }
            feed(assembler, i, TOTAL, new byte[] {(byte) i});
        }
        assertEquals("32개 수신", TOTAL - 5, assembler.receivedCount());
        assertFalse(assembler.isComplete());
        assertEquals(5, assembler.firstMissing());

        assertArrayEquals("최대 4개까지 앞에서부터", new int[] {5, 9, 12, 20},
                assembler.missingIndices(4));
        assertArrayEquals("상한이 크면 빠진 것 전부", new int[] {5, 9, 12, 20, 32},
                assembler.missingIndices(10));
    }

    @Test
    public void missingIndicesOfLastChunkOnly() {
        HeyCyanProtocol.PictureAssembler assembler = new HeyCyanProtocol.PictureAssembler(TOTAL);
        for (int i = 0; i < TOTAL - 1; i++) {
            feed(assembler, i, TOTAL, new byte[] {(byte) i});
        }
        assertEquals("32/33 수신", 32, assembler.receivedCount());
        assertEquals(TOTAL, assembler.count());
        assertArrayEquals("마지막 1조각(32번)만 빠짐", new int[] {32}, assembler.missingIndices(4));
    }

    @Test
    public void missingIndicesEmptyWhenCompleteOrUnknownOrNoMax() {
        HeyCyanProtocol.PictureAssembler unknown = new HeyCyanProtocol.PictureAssembler();
        assertArrayEquals("전체 수를 모르면 빈 배열", new int[0], unknown.missingIndices(4));

        HeyCyanProtocol.PictureAssembler complete = new HeyCyanProtocol.PictureAssembler(3);
        for (int i = 0; i < 3; i++) {
            feed(complete, i, 3, new byte[] {(byte) i});
        }
        assertArrayEquals("다 받았으면 빈 배열", new int[0], complete.missingIndices(4));
        assertArrayEquals("max 0 이면 빈 배열", new int[0], complete.missingIndices(0));
    }

    // ---- 2. stall 시 빠진 조각 직접 재요청 ----

    @Test
    public void stallReRequestsOnlyTheMissingLastChunk() {
        HeyCyanProtocol.PictureAssembler assembler = new HeyCyanProtocol.PictureAssembler(TOTAL);
        for (int i = 0; i < TOTAL - 1; i++) {
            feed(assembler, i, TOTAL, new byte[] {(byte) i});
        }
        Capture capture = new Capture();
        int count = GlassesCamera.Recovery.requestMissingPictures(
                assembler, GlassesCamera.Recovery.MAX_DIRECT_REREQUESTS, capture);

        assertEquals("1개 재요청", 1, count);
        assertEquals("요청 프레임 1개", 1, capture.writes.size());
        assertArrayEquals("받은 바이트가 pictureRequestFrame(32) 와 같다",
                HeyCyanProtocol.pictureRequestFrame(32), capture.writes.get(0));
        assertArrayEquals("32번 조각 요청", new int[] {32}, capture.requestedIndices());
    }

    @Test
    public void stallReRequestsUpToFourMissingChunks() {
        HeyCyanProtocol.PictureAssembler assembler = new HeyCyanProtocol.PictureAssembler(TOTAL);
        int[] missing = {7, 8, 15, 16, 30, 31};
        for (int i = 0; i < TOTAL; i++) {
            if (Arrays.binarySearch(missing, i) >= 0) {
                continue;
            }
            feed(assembler, i, TOTAL, new byte[] {(byte) i});
        }
        Capture capture = new Capture();
        int count = GlassesCamera.Recovery.requestMissingPictures(assembler, 4, capture);

        assertEquals("한 번에 최대 4개", 4, count);
        assertArrayEquals("앞에서부터 4개(7, 8, 15, 16)", new int[] {7, 8, 15, 16},
                capture.requestedIndices());
        assertEquals("1회 상한 4개", 4, GlassesCamera.Recovery.MAX_DIRECT_REREQUESTS);
    }

    @Test
    public void stallReRequestDoesNothingWhenCompleteOrUnknown() {
        HeyCyanProtocol.PictureAssembler complete = new HeyCyanProtocol.PictureAssembler(2);
        feed(complete, 0, 2, new byte[] {1});
        feed(complete, 1, 2, new byte[] {2});
        Capture capture = new Capture();
        assertEquals(0, GlassesCamera.Recovery.requestMissingPictures(complete, 4, capture));
        assertEquals("다 받았으면 요청 없음", 0, capture.writes.size());

        HeyCyanProtocol.PictureAssembler unknown = new HeyCyanProtocol.PictureAssembler();
        assertEquals(0, GlassesCamera.Recovery.requestMissingPictures(unknown, 4, capture));
        assertEquals("전체 수를 모르면 직접 요청 없음(창 요청이 맡는다)", 0, capture.writes.size());
    }

    @Test
    public void recoveriesLimitIsTwelve() {
        assertEquals("0.8.7 재시도 상한 12회", 12, GlassesCamera.Recovery.MAX_RECOVERIES);
    }

    // ---- 3. total == 0 세션 종료 응답 시 빠진 조각 재요청 ----

    @Test
    public void sessionClosedWith32Of33RequestsFirstMissing() {
        HeyCyanProtocol.PictureAssembler assembler = new HeyCyanProtocol.PictureAssembler(TOTAL);
        for (int i = 0; i < TOTAL - 1; i++) {
            feed(assembler, i, TOTAL, new byte[] {(byte) i});
        }
        Capture capture = new Capture();
        int requested = GlassesCamera.Recovery.requestFirstMissingPicture(assembler, capture);

        assertEquals("빠진 번호 32", 32, requested);
        assertEquals(1, capture.writes.size());
        assertArrayEquals(HeyCyanProtocol.pictureRequestFrame(32), capture.writes.get(0));
    }

    @Test
    public void sessionClosedWithMiddleGapRequestsFirstMissing() {
        HeyCyanProtocol.PictureAssembler assembler = new HeyCyanProtocol.PictureAssembler(TOTAL);
        for (int i = 0; i < TOTAL; i++) {
            if (i == 11 || i == 12) {
                continue;
            }
            feed(assembler, i, TOTAL, new byte[] {(byte) i});
        }
        Capture capture = new Capture();
        int requested = GlassesCamera.Recovery.requestFirstMissingPicture(assembler, capture);
        assertEquals(11, requested);
        assertArrayEquals(new int[] {11}, capture.requestedIndices());
    }

    @Test
    public void sessionClosedRequestsNothingWhenNothingReceivedOrComplete() {
        Capture capture = new Capture();

        HeyCyanProtocol.PictureAssembler empty = new HeyCyanProtocol.PictureAssembler();
        assertEquals("받은 조각이 없으면 -1(기존 '처음부터 재요청' 경로)", -1,
                GlassesCamera.Recovery.requestFirstMissingPicture(empty, capture));
        assertEquals(0, capture.writes.size());

        HeyCyanProtocol.PictureAssembler complete = new HeyCyanProtocol.PictureAssembler(2);
        feed(complete, 0, 2, new byte[] {1});
        feed(complete, 1, 2, new byte[] {2});
        assertEquals("다 받았으면 -1", -1,
                GlassesCamera.Recovery.requestFirstMissingPicture(complete, capture));
        assertEquals(0, capture.writes.size());
    }

    // ---- 4. EOI 완결 사진 살리기 ----

    /** 320바이트 JPEG(딱 32조각=10바이트씩) + 마지막 33번째 조각은 패딩(0x00). */
    private static HeyCyanProtocol.PictureAssembler assembler32Of33WithClosedJpeg(byte[] coreOut) {
        byte[] core = closedJpeg(320 - 8);
        assertEquals(320, core.length);
        System.arraycopy(core, 0, coreOut, 0, core.length);
        HeyCyanProtocol.PictureAssembler assembler = new HeyCyanProtocol.PictureAssembler(TOTAL);
        for (int i = 0; i < TOTAL - 1; i++) {
            feed(assembler, i, TOTAL, Arrays.copyOfRange(core, i * 10, i * 10 + 10));
        }
        // 32번 조각은 패딩(0x00)만 담고 있어 아직 받지 못했다.
        return assembler;
    }

    @Test
    public void salvageKeepsPhotoWhen32Of33AlreadyEndsWithEoi() {
        byte[] core = new byte[320];
        HeyCyanProtocol.PictureAssembler assembler = assembler32Of33WithClosedJpeg(core);

        assertEquals(32, assembler.receivedCount());
        assertEquals(TOTAL, assembler.count());
        assertFalse("조각이 다 오지는 않았다", assembler.isComplete());

        AlwaysDecodable decoder = new AlwaysDecodable();
        byte[] salvaged = GlassesCamera.Recovery.salvageClosedJpeg(assembler, decoder);

        assertArrayEquals("마지막 조각 없이도 SOI..EOI 로 닫힌 사진을 그대로 살린다", core, salvaged);
        assertEquals("디코딩 확인 1회", 1, decoder.calls);
        assertArrayEquals("디코더에도 정규화된 JPEG 를 넘긴다", core, decoder.last);
        assertTrue(HeyCyanProtocol.looksLikeJpeg(salvaged));
    }

    @Test
    public void salvageTrimsTrailingPaddingBeforeEoiCheck() {
        // 받은 32조각 안에 EOI 뒤 0x00 패딩이 섞여 있고 마지막 조각은 패딩뿐인 경우
        byte[] core = closedJpeg(300); // 308바이트: EOI 가 30번째 조각 안에서 끝난다
        assertEquals(308, core.length);
        byte[] padded = Arrays.copyOf(core, 330); // 뒤 22바이트는 0x00 패딩
        HeyCyanProtocol.PictureAssembler assembler = new HeyCyanProtocol.PictureAssembler(TOTAL);
        for (int i = 0; i < TOTAL - 1; i++) {
            feed(assembler, i, TOTAL, Arrays.copyOfRange(padded, i * 10, i * 10 + 10));
        }
        assertFalse(assembler.isComplete());
        byte[] salvaged = GlassesCamera.Recovery.salvageClosedJpeg(assembler, new AlwaysDecodable());
        assertArrayEquals("EOI 뒤 패딩을 걷어내고 사진만 돌려준다", core, salvaged);
    }

    @Test
    public void salvageRejectsIncompletePhotoWithoutEoi() {
        // EOI 가 마지막 33번째 조각 안에 있어 32/33 에서는 아직 안 닫힌 경우
        byte[] core = closedJpeg(330 - 8);
        assertEquals(330, core.length);
        HeyCyanProtocol.PictureAssembler assembler = new HeyCyanProtocol.PictureAssembler(TOTAL);
        for (int i = 0; i < TOTAL - 1; i++) {
            feed(assembler, i, TOTAL, Arrays.copyOfRange(core, i * 10, i * 10 + 10));
        }
        assertFalse(assembler.isComplete());
        assertNull("EOI 가 없으면 살리지 않는다",
                GlassesCamera.Recovery.salvageClosedJpeg(assembler, new AlwaysDecodable()));
    }

    @Test
    public void salvageRejectsWhenDecoderCannotDecode() {
        byte[] core = new byte[320];
        HeyCyanProtocol.PictureAssembler assembler = assembler32Of33WithClosedJpeg(core);
        GlassesCamera.Recovery.JpegDecoder failing = new GlassesCamera.Recovery.JpegDecoder() {
            @Override
            public boolean canDecode(byte[] jpeg) {
                return false;
            }
        };
        assertNull("표식은 맞아도 디코딩이 안 되면 살리지 않는다",
                GlassesCamera.Recovery.salvageClosedJpeg(assembler, failing));
    }

    @Test
    public void salvageDoesNothingForCompleteOrEmptyAssembler() {
        byte[] core = closedJpeg(20);
        HeyCyanProtocol.PictureAssembler complete = new HeyCyanProtocol.PictureAssembler(2);
        int split = core.length / 2;
        feed(complete, 0, 2, Arrays.copyOfRange(core, 0, split));
        feed(complete, 1, 2, Arrays.copyOfRange(core, split, core.length));
        assertTrue(complete.isComplete());
        assertNull("다 받은 사진은 정상 경로에서 처리", 
                GlassesCamera.Recovery.salvageClosedJpeg(complete, new AlwaysDecodable()));

        HeyCyanProtocol.PictureAssembler empty = new HeyCyanProtocol.PictureAssembler();
        assertNull("받은 조각이 없으면 살릴 수 없다",
                GlassesCamera.Recovery.salvageClosedJpeg(empty, new AlwaysDecodable()));
        assertNull(GlassesCamera.Recovery.salvageClosedJpeg(null, new AlwaysDecodable()));
    }
}
