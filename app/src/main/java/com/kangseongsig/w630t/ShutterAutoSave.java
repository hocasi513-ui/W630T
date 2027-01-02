package com.kangseongsig.w630t;

import android.graphics.BitmapFactory;

import java.util.Arrays;

/**
 * 1.0.14 — 안경 물리 셔터 버튼 자동 저장 정책.
 *
 * <p>안경의 물리 셔터 버튼으로 사진을 찍으면 안경이 스스로 0x73 type 0x02(사진 준비) 알림을 보낸다.
 * 앱이 직접 시작한 "찍어서 물어보기" 촬영({@link GlassesCamera#isBusy()}) 중이 아니고,
 * 그 직후 쿨다운·중복 알림 시간 창이 지났으면 이를 물리 버튼 촬영으로 보고 0xFD 로 사진 조각을
 * 받아 <b>재압축 없이 원본 바이트 그대로</b> {@code Pictures/AirVoiceAI} 에 저장한다.
 *
 * <p>안드로이드 API 에 기대지 않는 판단은 정적 메서드로 두어 단위 시험으로 그대로 검증한다.
 */
public final class ShutterAutoSave {

    /**
     * 같은 촬영에서 0x73 이 여러 번 오거나 짧은 시간 안에 중복으로 오면 다시 받지 않는 창(ms).
     * 자동 저장을 시작한 때와 끝난 때 모두 이 창의 기준이 된다.
     */
    static final long DEBOUNCE_MS = 5_000L;
    /**
     * 앱이 직접 시작한 촬영이 끝난 뒤 이 시간 동안은 물리 버튼 0x73 을 가로채지 않는다(ms).
     * GlassesCamera 의 CAPTURE_COOLDOWN_MS(1,100ms)보다 넉넉하게 두어, 촬영 중 늦게 도착한
     * 같은 촬영의 0x73 이 물리 버튼 촬영으로 오인되지 않게 한다.
     */
    static final long SUPPRESS_AFTER_CAPTURE_MS = 3_000L;
    /** 0xFD 로 받은 사진을 원본급으로 볼 최소 크기(byte). 브리프 기준 원본급 350~750KB. */
    static final int ORIGINAL_GRADE_MIN_BYTES = 300_000;
    /** 이보다 작으면 썸네일급으로 본다(byte). */
    static final int MID_GRADE_MIN_BYTES = 80_000;

    private ShutterAutoSave() {
    }

    /** 이 프레임이 물리 버튼 촬영으로 인한 사진 준비 알림(0x73 type 0x02)인지. */
    static boolean isShutterPhotoReady(HeyCyanProtocol.Frame frame) {
        return frame != null && frame.isPhotoReadyReport();
    }

    /**
     * 지금 물리 버튼 촬영(0x73 type 0x02)을 가로채 자동 저장을 시작해도 되는지.
     *
     * @param enabled                "물리 버튼 자동 저장" 설정(기본 켜짐). 꺼져 있으면 절대 시작하지 않는다.
     * @param cameraBusy             GlassesCamera 가 바쁜지(앱이 시작한 촬영·자동 저장 수신 중)
     * @param wifiImportBusy         안경 Wi-Fi 가져오기 중인지
     * @param lastCaptureFinishedAtMs 마지막 촬영(또는 자동 저장 수신)이 끝난 시각(elapsedRealtime, 없으면 0)
     * @param lastAutoSaveAtMs       마지막 물리 버튼 자동 저장을 시작·종료한 시각(elapsedRealtime, 없으면 0)
     * @param nowMs                  지금 시각(elapsedRealtime)
     */
    static boolean shouldStart(boolean enabled, boolean cameraBusy, boolean wifiImportBusy,
                               long lastCaptureFinishedAtMs, long lastAutoSaveAtMs, long nowMs) {
        if (!enabled) {
            return false; // 토글 OFF — 아무것도 하지 않는다.
        }
        if (cameraBusy) {
            return false; // AI 사진 질문 촬영 중(또는 자동 저장 수신 중)에는 절대 가로채지 않는다.
        }
        if (wifiImportBusy) {
            return false; // 안경 Wi-Fi 가져오기가 0x73·0xFD 를 쓰는 중이다.
        }
        if (lastCaptureFinishedAtMs > 0L) {
            long sinceCapture = nowMs - lastCaptureFinishedAtMs;
            if (sinceCapture < 0L || sinceCapture < SUPPRESS_AFTER_CAPTURE_MS
                    || GlassesCamera.cooldownRemainingMs(lastCaptureFinishedAtMs, nowMs) > 0L) {
                return false; // 앱이 시작한 촬영 직후(쿨다운 포함) — 늦게 온 같은 촬영의 0x73 이다.
            }
        }
        if (lastAutoSaveAtMs > 0L) {
            long sinceAuto = nowMs - lastAutoSaveAtMs;
            if (sinceAuto < 0L || sinceAuto < DEBOUNCE_MS) {
                return false; // 같은 촬영의 중복 0x73(또는 너무 짧은 간격의 중복).
            }
        }
        return true;
    }

    /**
     * 받은 JPEG 바이트에서 저장할 바이트를 만든다. 앞뒤 패딩(0x00 등)만 걷어 내고
     * 재인코딩·리사이징·재압축은 하지 않는다(기존 {@link HeyCyanProtocol#normalizeJpeg} 그대로).
     */
    static byte[] bytesToStore(byte[] received) {
        return HeyCyanProtocol.normalizeJpeg(received);
    }

    /**
     * 저장된 바이트가 재압축 없이 받은 원본 그대로인지. 패딩만 걷어 낸 경우만 허용하고
     * 한 바이트라도 다시 인코딩된 결과(내용이 다른 바이트)는 거짓이다.
     */
    static boolean isOriginalBytes(byte[] received, byte[] stored) {
        if (received == null || stored == null) {
            return false;
        }
        if (Arrays.equals(received, stored)) {
            return true;
        }
        byte[] normalized = HeyCyanProtocol.normalizeJpeg(received);
        return normalized != null && Arrays.equals(normalized, stored);
    }

    /** JPEG 헤더만 보고 해상도를 읽는다(픽셀 디코딩·재인코딩 없음). 실패하면 {0, 0}. */
    static int[] jpegBounds(byte[] jpeg) {
        int[] out = new int[] {0, 0};
        if (jpeg == null || jpeg.length == 0) {
            return out;
        }
        try {
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, options);
            out[0] = Math.max(0, options.outWidth);
            out[1] = Math.max(0, options.outHeight);
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** 바이트 수를 KB 로 반올림한다. */
    static int kb(int byteLength) {
        if (byteLength <= 0) {
            return 0;
        }
        return (int) Math.round(byteLength / 1024.0);
    }

    /** 받은 사진 크기로 원본급·중간 화질·썸네일급을 가른다(실기기 화질 확인용). */
    static String gradeLabel(int byteLength) {
        if (byteLength >= ORIGINAL_GRADE_MIN_BYTES) {
            return "원본급";
        }
        if (byteLength >= MID_GRADE_MIN_BYTES) {
            return "중간 화질";
        }
        return "썸네일급";
    }

    /**
     * 자동 저장 완료 문구: 파일명 · 용량 KB · 해상도 W×H · 재압축 없음 · 화질 등급.
     * 실기기에서 0xFD 수신본이 원본급인지 썸네일급인지 한 줄로 바로 판단할 수 있게 한다.
     */
    static String resultMessage(String displayName, int byteLength, int width, int height) {
        String name = displayName == null || displayName.trim().isEmpty()
                ? "사진" : displayName.trim();
        String size = (width > 0 && height > 0)
                ? width + "×" + height : "해상도 확인 불가";
        return "📷 물리 버튼 사진 저장: " + name + " · " + kb(byteLength) + "KB · " + size
                + " · 재압축 없음 (" + gradeLabel(byteLength) + ")";
    }

    /** 자동 저장 실패 문구. */
    static String errorMessage(String reason) {
        String base = "📷 물리 버튼 사진 자동 저장 실패";
        if (reason == null || reason.trim().isEmpty()) {
            return base;
        }
        return base + ": " + reason.trim();
    }
}
