package com.kangseongsig.ag66;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.concurrent.atomic.AtomicLong;

/** AA15 AI 사진 조립기 검증. CyanBridge EyevuePhotoAssembler.kt 동작과 맞춘다. */
public class EyevuePhotoAssemblerTest {

    private final AtomicLong now = new AtomicLong(1_000L);

    private EyevuePhotoAssembler assembler() {
        return new EyevuePhotoAssembler(4 * 1024 * 1024, now::get);
    }

    /** FF D8 로 시작해 FF D9 로 끝나는 가짜 JPEG. */
    private static byte[] jpeg(int size) {
        byte[] image = new byte[size];
        for (int i = 0; i < size; i++) {
            image[i] = (byte) (i * 31 + 7);
        }
        image[0] = (byte) 0xFF;
        image[1] = (byte) 0xD8;
        image[size - 2] = (byte) 0xFF;
        image[size - 1] = (byte) 0xD9;
        return image;
    }

    private static byte[] announce(int size) {
        return EyevuePhotoAssembler.buildFrame(EyevueProtocol.CMD_RECEIVE_PHOTO_DATA_START,
                new byte[]{(byte) (size >>> 24), (byte) (size >>> 16), (byte) (size >>> 8), (byte) size, 0});
    }

    private static byte[] chunk(int address, byte[] image, int offset, int length) {
        byte[] payload = new byte[4 + length];
        payload[0] = (byte) (address >>> 24);
        payload[1] = (byte) (address >>> 16);
        payload[2] = (byte) (address >>> 8);
        payload[3] = (byte) address;
        System.arraycopy(image, offset, payload, 4, length);
        return EyevuePhotoAssembler.buildFrame(EyevueProtocol.CMD_RECEIVE_PHOTO_DATA, payload);
    }

    private static byte[] endFrame() {
        return EyevuePhotoAssembler.buildFrame(EyevueProtocol.CMD_RECEIVE_PHOTO_DATA_END, new byte[]{0});
    }

    @Test
    public void assemblesCompletePhoto() {
        EyevuePhotoAssembler assembler = assembler();
        byte[] image = jpeg(1000);
        assembler.arm();
        assertTrue(assembler.isActive());
        assertNull(assembler.append(announce(1000)));
        assertTrue(assembler.isReceiving());
        assertNull(assembler.append(chunk(0, image, 0, 496)));
        now.addAndGet(200);
        EyevuePhotoResult result = assembler.append(chunk(496, image, 496, 496));
        assertNull(result);
        now.addAndGet(200);
        result = assembler.append(chunk(992, image, 992, 8));
        assertNotNull(result);
        assertTrue(result.isComplete());
        assertEquals(EyevuePhotoResult.EndReason.COMPLETE, result.reason);
        assertEquals(Integer.valueOf(1000), result.announcedSize);
        assertEquals(1000, result.size);
        assertEquals(1000, result.receivedBytes);
        assertTrue(result.endMarker);
        assertFalse(result.hasGap());
        assertArrayEquals(image, result.jpeg);
        assertFalse(assembler.isActive());
    }

    @Test
    public void missingChunkIsReportedAsGapOnEndFrame() {
        EyevuePhotoAssembler assembler = assembler();
        byte[] image = jpeg(1000);
        assembler.arm();
        assembler.append(announce(1000));
        assembler.append(chunk(0, image, 0, 496));
        // 496 조각을 건너뛰고 마지막 조각과 끝 프레임.
        assertNull(assembler.append(chunk(992, image, 992, 8)));
        EyevuePhotoResult result = assembler.append(endFrame());
        assertNotNull(result);
        assertEquals(EyevuePhotoResult.EndReason.END_FRAME, result.reason);
        assertFalse(result.isComplete());
        assertTrue(result.hasGap());
        assertEquals(1, result.missingAddresses.size());
        assertEquals(Integer.valueOf(496), result.missingAddresses.get(0));
        assertNotNull(result.jpeg);
        // 빠진 구간은 0 바이트로 남는다.
        assertEquals(0, result.jpeg[496]);
        assertEquals(0, result.jpeg[991]);
        assertArrayEquals(java.util.Arrays.copyOfRange(image, 992, 1000),
                java.util.Arrays.copyOfRange(result.jpeg, 992, 1000));
        assertTrue(result.endMarker);
    }

    @Test
    public void missedStartFrameInfersSizeFromShortLastChunk() {
        EyevuePhotoAssembler assembler = assembler();
        byte[] image = jpeg(600);
        assembler.arm();
        // 시작 프레임(0x97) 없이 바로 조각이 온다.
        assertNull(assembler.append(chunk(0, image, 0, 496)));
        // 496+104=600, 짧은 마지막 조각이 FF D9 로 끝나면 크기를 추정해 바로 완성으로 본다.
        EyevuePhotoResult result = assembler.append(chunk(496, image, 496, 104));
        assertNotNull(result);
        assertTrue(result.isComplete());
        assertEquals(EyevuePhotoResult.EndReason.COMPLETE, result.reason);
        assertNull(result.announcedSize);
        assertEquals(600, result.size);
        assertArrayEquals(image, result.jpeg);
    }

    @Test
    public void noAnswerTimesOutWithNoStart() {
        EyevuePhotoAssembler assembler = assembler();
        assembler.arm();
        assertEquals(Long.valueOf(now.get() + EyevuePhotoAssembler.START_TIMEOUT_MS),
                assembler.nextDeadline());
        now.addAndGet(EyevuePhotoAssembler.START_TIMEOUT_MS - 1);
        assertNull(assembler.expire());
        now.addAndGet(1);
        EyevuePhotoResult result = assembler.expire();
        assertNotNull(result);
        assertEquals(EyevuePhotoResult.EndReason.NO_START, result.reason);
        assertNull(result.jpeg);
        assertFalse(assembler.isActive());
    }

    @Test
    public void inactivityTimeoutHandsOnPartialImageWithGap() {
        EyevuePhotoAssembler assembler = assembler();
        byte[] image = jpeg(1000);
        assembler.arm();
        assembler.append(announce(1000));
        assembler.append(chunk(0, image, 0, 496));
        now.addAndGet(EyevuePhotoAssembler.INACTIVITY_TIMEOUT_MS);
        EyevuePhotoResult result = assembler.expire();
        assertNotNull(result);
        assertEquals(EyevuePhotoResult.EndReason.INACTIVITY, result.reason);
        assertNotNull(result.jpeg);
        assertTrue(result.hasGap());
        assertFalse(result.isComplete());
    }

    @Test
    public void hardCapEndsLongTransfer() {
        EyevuePhotoAssembler assembler = assembler();
        byte[] image = jpeg(1000);
        assembler.arm();
        assembler.append(announce(1000));
        long hardCap = EyevuePhotoAssembler.hardCapMs(1000); // 3000 + 666 = 3666ms
        // 무응답 제한에 걸리지 않게 중간중간 조각을 보내며 제한 시간을 넘긴다.
        for (int i = 0; i < 3; i++) {
            now.addAndGet(1_000L);
            assembler.append(chunk(0, image, 0, 496)); // 중복 조각이어도 lastFrameAt 갱신
            assertNull(assembler.expire());
        }
        now.addAndGet(hardCap - 3_000L + 1);
        EyevuePhotoResult result = assembler.expire();
        assertNotNull(result);
        assertEquals(EyevuePhotoResult.EndReason.HARD_CAP, result.reason);
        assertTrue(result.hasGap());
    }

    @Test
    public void parseFrameRejectsBadMarkerOrCrc() {
        byte[] valid = EyevuePhotoAssembler.buildFrame(
                EyevueProtocol.CMD_RECEIVE_PHOTO_DATA_END, new byte[]{0});
        assertNotNull(EyevuePhotoAssembler.parseFrame(valid));

        byte[] badCrc = valid.clone();
        badCrc[valid.length - 3] ^= 0x01;
        assertNull(EyevuePhotoAssembler.parseFrame(badCrc));

        byte[] badMark = valid.clone();
        badMark[0] = 0x00;
        assertNull(EyevuePhotoAssembler.parseFrame(badMark));

        assertNull(EyevuePhotoAssembler.parseFrame(new byte[]{0x52}));
        assertNull(EyevuePhotoAssembler.parseFrame(null));
    }

    @Test
    public void duplicateChunksAreIgnored() {
        EyevuePhotoAssembler assembler = assembler();
        byte[] image = jpeg(600);
        assembler.arm();
        assembler.append(announce(600));
        assembler.append(chunk(0, image, 0, 496));
        // 같은 주소를 다른 내용으로 다시 보내도 두 번째는 무시된다.
        byte[] overwrite = new byte[496];
        java.util.Arrays.fill(overwrite, (byte) 0x55);
        assembler.append(chunk(0, overwrite, 0, 496));
        EyevuePhotoResult result = assembler.append(chunk(496, image, 496, 104));
        assertNotNull(result);
        assertTrue(result.isComplete());
        assertArrayEquals(java.util.Arrays.copyOfRange(image, 0, 496),
                java.util.Arrays.copyOfRange(result.jpeg, 0, 496));
        assertEquals(600, result.receivedBytes);
    }

    @Test
    public void ignoresOversizedAnnouncement() {
        EyevuePhotoAssembler assembler = new EyevuePhotoAssembler(500, now::get);
        assembler.arm();
        assertNull(assembler.append(announce(1000)));
        assertFalse(assembler.isReceiving());
    }

    @Test
    public void buildFrameByteLayoutMatchesProtocol() {
        byte[] frame = EyevuePhotoAssembler.buildFrame(0x99, new byte[]{0});
        // 52 58 | len=3 BE16 | 99 | 00 | crc=99 | 58 52
        assertEquals("525800039900995852", EyevueProtocol.toHex(frame));
    }

    @Test
    public void summaryMentionsGapAddresses() {
        EyevuePhotoAssembler assembler = assembler();
        assembler.arm();
        assembler.append(announce(1000));
        assembler.append(chunk(0, jpeg(1000), 0, 496));
        EyevuePhotoResult result = assembler.append(endFrame());
        assertNotNull(result);
        String summary = result.summary();
        assertTrue(summary.contains("ended=END_FRAME"));
        assertTrue(summary.contains("missing=[0x1f0, 0x3e0]"));
    }
}
