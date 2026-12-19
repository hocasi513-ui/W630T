package com.kangseongsig.w630t;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;

/**
 * 0.8.4 — 안경이 BLE 마지막 조각에 0x00 등 패딩을 붙여 보내도 JPEG 를 살리는지 검증.
 * 정규화는 첫 FF D8(SOI)부터 마지막 FF D9(EOI)까지 자르고, 못 찾으면 원본을 돌려준다.
 */
public class JpegPaddingTest {

    /** 최소한의 구조를 갖춘 가짜 JPEG(SOI + APP0 + SOS 비슷한 본문 + EOI). */
    private static byte[] coreJpeg() {
        return new byte[] {
                (byte) 0xFF, (byte) 0xD8,             // SOI
                (byte) 0xFF, (byte) 0xE0,             // APP0
                0x00, 0x10, 'J', 'F', 'I', 'F', 0x00,
                (byte) 0xFF, (byte) 0xDB, 0x00, 0x04, 0x00, 0x00,
                (byte) 0xFF, (byte) 0xDA, 0x00, 0x08, 0x01, 0x01, 0x00, 0x00, 0x3F, 0x00,
                0x12, 0x34, 0x56, (byte) 0xAB, (byte) 0xCD, (byte) 0xFF, 0x00, 0x77,
                (byte) 0xFF, (byte) 0xD9              // EOI
        };
    }

    private static byte[] withBytes(byte[] prefix, byte[] core, byte[] suffix) {
        byte[] out = new byte[prefix.length + core.length + suffix.length];
        System.arraycopy(prefix, 0, out, 0, prefix.length);
        System.arraycopy(core, 0, out, prefix.length, core.length);
        System.arraycopy(suffix, 0, out, prefix.length + core.length, suffix.length);
        return out;
    }

    // ---- 1. 후행/선행 패딩 정규화 ----

    @Test
    public void trailingZeroPaddingIsTrimmed() {
        byte[] core = coreJpeg();
        byte[] padded = withBytes(new byte[0], core, new byte[] {0x00, 0x00});
        byte[] normalized = HeyCyanProtocol.normalizeJpeg(padded);
        assertArrayEquals("EOI 뒤 00 00 을 잘라낸다", core, normalized);
        assertEquals(core.length, normalized.length);
        assertTrue("후행 패딩이 붙어도 정상 JPEG 로 통과", HeyCyanProtocol.looksLikeJpeg(padded));
    }

    @Test
    public void trailingSingleAndManyPaddingBytesAreTrimmed() {
        byte[] core = coreJpeg();
        for (int n = 1; n <= 16; n++) {
            byte[] pad = new byte[n];
            Arrays.fill(pad, (byte) 0x00);
            byte[] padded = withBytes(new byte[0], core, pad);
            assertArrayEquals(n + "바이트 후행 패딩", core,
                    HeyCyanProtocol.normalizeJpeg(padded));
            assertTrue(HeyCyanProtocol.looksLikeJpeg(padded));
        }
    }

    @Test
    public void leadingPaddingIsTrimmed() {
        byte[] core = coreJpeg();
        byte[] padded = withBytes(new byte[] {0x00, 0x00, 0x00, 0x11}, core, new byte[0]);
        byte[] normalized = HeyCyanProtocol.normalizeJpeg(padded);
        assertArrayEquals("SOI 앞 패딩을 잘라낸다", core, normalized);
        assertTrue("앞 패딩이 붙어도 정상 JPEG 로 통과", HeyCyanProtocol.looksLikeJpeg(padded));
    }

    @Test
    public void bothLeadingAndTrailingPaddingAreTrimmed() {
        byte[] core = coreJpeg();
        byte[] padded = withBytes(new byte[] {0x00, 0x00}, core, new byte[] {0x00, 0x00, 0x00});
        assertArrayEquals(core, HeyCyanProtocol.normalizeJpeg(padded));
        assertTrue(HeyCyanProtocol.looksLikeJpeg(padded));
    }

    @Test
    public void nonZeroTrailingBytesAfterEoiAreAlsoTrimmed() {
        byte[] core = coreJpeg();
        // 실제 JPEG 데이터 안에는 나올 수 없는 조합(FF 00 등)이어도 마지막 FF D9 뒤는 패딩으로 본다.
        byte[] padded = withBytes(new byte[0], core, new byte[] {0x00, 0x1A, 0x0D, 0x0A});
        assertArrayEquals(core, HeyCyanProtocol.normalizeJpeg(padded));
        assertTrue(HeyCyanProtocol.looksLikeJpeg(padded));
    }

    @Test
    public void alreadyCleanJpegIsKeptAsIs() {
        byte[] core = coreJpeg();
        assertArrayEquals(core, HeyCyanProtocol.normalizeJpeg(core));
        assertTrue(HeyCyanProtocol.looksLikeJpeg(core));
    }

    // ---- 2. 잘못된 데이터 거부·원본 반환 ----

    @Test
    public void missingSoiOrEoiReturnsOriginal() {
        byte[] noSoi = new byte[] {0x00, 0x11, 0x22, (byte) 0xFF, (byte) 0xD9};
        assertSame("SOI 가 없으면 원본 그대로", noSoi, HeyCyanProtocol.normalizeJpeg(noSoi));
        assertFalse(HeyCyanProtocol.looksLikeJpeg(noSoi));

        byte[] noEoi = new byte[] {(byte) 0xFF, (byte) 0xD8, 0x00, 0x11, 0x22, 0x33};
        assertSame("EOI 가 없으면 원본 그대로", noEoi, HeyCyanProtocol.normalizeJpeg(noEoi));
        assertFalse(HeyCyanProtocol.looksLikeJpeg(noEoi));

        byte[] eoiBeforeSoi = new byte[] {(byte) 0xFF, (byte) 0xD9, 0x00, 0x00, (byte) 0xFF, (byte) 0xD8};
        assertSame("EOI 가 SOI 앞이면 원본 그대로", eoiBeforeSoi,
                HeyCyanProtocol.normalizeJpeg(eoiBeforeSoi));
        assertFalse(HeyCyanProtocol.looksLikeJpeg(eoiBeforeSoi));
    }

    @Test
    public void brokenOrEmptyDataIsRejected() {
        assertFalse(HeyCyanProtocol.looksLikeJpeg(null));
        assertFalse(HeyCyanProtocol.looksLikeJpeg(new byte[0]));
        assertFalse(HeyCyanProtocol.looksLikeJpeg(new byte[] {(byte) 0xFF, (byte) 0xD8}));
        assertFalse(HeyCyanProtocol.looksLikeJpeg(new byte[] {(byte) 0xFF, (byte) 0xD9}));
        assertFalse(HeyCyanProtocol.looksLikeJpeg("not a jpeg".getBytes()));
        assertFalse(HeyCyanProtocol.looksLikeJpeg(new byte[] {0x00, 0x00, 0x00, 0x00}));
        assertNull(HeyCyanProtocol.normalizeJpeg(null));
    }

    @Test
    public void onlyTrailingPaddingDoesNotMakeBrokenDataValid() {
        byte[] broken = new byte[] {(byte) 0xFF, (byte) 0xD8, 0x00, 0x11, 0x22, 0x00, 0x00};
        assertSame(broken, HeyCyanProtocol.normalizeJpeg(broken));
        assertFalse("SOI 는 있어도 EOI 가 없으면 거부", HeyCyanProtocol.looksLikeJpeg(broken));
    }

    // ---- 3. 조각 합치기 + 정규화 함께 ----

    /** 0xFD 사진 조각 프레임 한 개를 만든다. */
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

    @Test
    public void assembledPacketsWithTrailingPaddingNormalizeToCore() {
        byte[] core = coreJpeg();
        byte[] padded = withBytes(new byte[] {0x00, 0x00}, core, new byte[] {0x00, 0x00});
        int split = padded.length / 2;
        HeyCyanProtocol.PictureAssembler assembler = new HeyCyanProtocol.PictureAssembler(2);
        HeyCyanProtocol.FrameReader reader = new HeyCyanProtocol.FrameReader();

        for (HeyCyanProtocol.Frame frame : reader.feed(
                pictureFrame(0, 2, Arrays.copyOfRange(padded, 0, split)))) {
            assertTrue(assembler.accept(frame));
        }
        for (HeyCyanProtocol.Frame frame : reader.feed(
                pictureFrame(1, 2, Arrays.copyOfRange(padded, split, padded.length)))) {
            assertTrue(assembler.accept(frame));
        }
        assertTrue(assembler.isComplete());
        byte[] raw = assembler.assemble();
        assertArrayEquals(padded, raw);
        assertFalse("원본은 SOI 로 시작하지 않는다", (raw[0] & 0xFF) == 0xFF && (raw[1] & 0xFF) == 0xD8);
        assertArrayEquals(core, HeyCyanProtocol.normalizeJpeg(raw));
        assertTrue(HeyCyanProtocol.looksLikeJpeg(raw));
    }
}
