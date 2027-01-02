package com.kangseongsig.w630t;

/**
 * 1.0.15 — 안경 물리 셔터 버튼(원본 수집) 정책.
 *
 * <p>실기기 v1.0.14 테스트에서 두 가지가 확정됐다.
 * <ul>
 *   <li>BLE {@code 0xFD} 로 내려오는 사진은 {@code 512×288}(21~28KB) 저화질 썸네일뿐이고,
 *       Wi-Fi 로 받아야 {@code 600KB+} 원본이 온다.</li>
 *   <li>안경의 물리 버튼을 누르면 {@code 0x73 type 0x12}(14바이트) 알림이 온다(앱이 {@code 0x41}
 *       셔터 명령으로 찍을 때의 {@code 0x73 type 0x02} 사진 준비 알림과 다르다).</li>
 * </ul>
 *
 * <p>1.0.16 — v1.0.15 실기기 캡처에서 {@code 0x12} 는 사진을 찍지 않아도 10초 안팎 간격으로
 * 계속 오는 <b>비-사진 상태 알림</b>(앞 13바이트 동일, 마지막 바이트만 {@code 03↔01})으로 확정됐다.
 * 그래서 {@code 0x12} 는 촬영 카운트 트리거에서 제외한다({@link #isShutterPhotoReady} 는 0x02 만 참).
 * {@code 0x12} 는 GlassesBle 의 recentNotifySummary() 진단 기록에만 남고 토스트·카운트를 올리지 않는다.
 *
 * <p>v1.0.15 부터는 물리 버튼·음성 촬영 모두 <b>안경 메모리에 원본만 찍어 두고</b>
 * (저화질 BLE 썸네일은 갤러리에 저장하지 않음), 0x02 사진 준비 알림을 받을 때마다 "대기 N장"
 * 카운트만 +1 한다. 사용자가 "사진 가져와"라고 말하면 기존 안경 Wi-Fi 가져오기({@link GlassesWifiImporter})로
 * 원본을 한꺼번에 받는다.
 *
 * <p>안드로이드 API 에 기대지 않는 판단은 정적 메서드로 두어 단위 시험으로 그대로 검증한다.
 */
public final class ShutterAutoSave {

    /**
     * 1.0.15 — 같은 촬영에서 0x73 이 여러 번 오거나 아주 짧은 간격으로 중복될 때 한 장으로 세는 창(ms).
     * 실기기 기록(17:25:06 · 17:25:09 = 3초 간격)에서 두 번의 물리 버튼 촬영이 모두 살아남도록
     * 1,500ms 이하로 보수적으로 잡는다.
     */
    static final long NOTIFY_DEDUPE_MS = 1_500L;
    /**
     * 앱이 직접 시작한 촬영(음성 "사진 찍어 줘")이 끝난 뒤 이 시간 동안은 물리 버튼 0x73 을 세지
     * 않는다(ms). GlassesCamera 의 CAPTURE_COOLDOWN_MS(1,100ms)보다 넉넉하게 두어, 촬영 중 늦게
     * 도착한 같은 촬영의 0x73 이 두 번 세어지지 않게 한다.
     */
    static final long SUPPRESS_AFTER_CAPTURE_MS = 3_000L;

    private ShutterAutoSave() {
    }

    /**
     * 1.0.16 — 0x73 알림 종류가 원본 사진 카운트로 셀 수 있는 종류인지: 0x02(사진 준비)만 참이다.
     * 0x12 는 비-사진 상태 알림이라 거절한다(진단 기록 전용).
     */
    static boolean isCountableNotifyType(int notifyType) {
        return notifyType == HeyCyanProtocol.NOTIFY_PHOTO_READY;
    }

    /**
     * 이 프레임이 안경 메모리에 원본을 찍었다는 알림인지 — 0x73 type 0x02(사진 준비)만 참이다.
     * 0x73 type 0x12(14B)는 비-사진 상태 알림으로 확정돼 거절한다(1.0.16).
     */
    static boolean isShutterPhotoReady(HeyCyanProtocol.Frame frame) {
        return frame != null && frame.isShutterPhotoNotify();
    }

    /**
     * 지금 받은 0x73 0x02(사진 준비) 알림을 "대기 원본 사진" 한 장으로 세어도 되는지.
     * 0x12 는 {@link #isShutterPhotoReady} 에서 이미 거절되며 여기서도 세지 않는다.
     *
     * @param enabled                "물리 버튼 자동 저장" 설정(기본 켜짐). 꺼져 있으면 세지 않는다.
     * @param cameraBusy             GlassesCamera 가 바쁜지(앱이 시작한 촬영 중)
     * @param wifiImportBusy         안경 Wi-Fi 가져오기 중인지
     * @param lastCaptureFinishedAtMs 마지막 앱 촬영(또는 원본 찰칵)이 끝난 시각(elapsedRealtime, 없으면 0)
     * @param lastNotifyAtMs         마지막으로 원본 알림을 센 시각(elapsedRealtime, 없으면 0)
     * @param nowMs                  지금 시각(elapsedRealtime)
     */
    static boolean shouldCountNotify(boolean enabled, boolean cameraBusy, boolean wifiImportBusy,
                                     long lastCaptureFinishedAtMs, long lastNotifyAtMs,
                                     long nowMs) {
        if (!enabled) {
            return false; // 토글 OFF — 세지 않는다.
        }
        if (cameraBusy) {
            return false; // 앱이 직접 시작한 촬영 중(그 촬영의 0x73 은 앱이 따로 센다).
        }
        if (wifiImportBusy) {
            return false; // 안경 Wi-Fi 가져오기가 0x73·0xFD 를 쓰는 중이다.
        }
        if (lastCaptureFinishedAtMs > 0L) {
            long sinceCapture = nowMs - lastCaptureFinishedAtMs;
            if (sinceCapture < 0L || sinceCapture < SUPPRESS_AFTER_CAPTURE_MS
                    || GlassesCamera.cooldownRemainingMs(lastCaptureFinishedAtMs, nowMs) > 0L) {
                return false; // 앱 촬영 직후(쿨다운 포함) — 늦게 도착한 같은 촬영의 0x73 이다.
            }
        }
        if (lastNotifyAtMs > 0L) {
            long sinceNotify = nowMs - lastNotifyAtMs;
            if (sinceNotify < 0L || sinceNotify < NOTIFY_DEDUPE_MS) {
                return false; // 같은 촬영의 중복 0x73(또는 1.5초 안의 중복 알림).
            }
        }
        return true;
    }

    /** 상태 줄·토스트에 남기는 한 줄: 📸 안경에 원본 저장됨 (대기 N장 · "사진 가져와"로 받기) */
    static String pendingMessage(int pendingCount) {
        int n = Math.max(1, pendingCount);
        return "📸 안경에 원본 저장됨 (대기 " + n + "장 · \"사진 가져와\"로 받기)";
    }
}
