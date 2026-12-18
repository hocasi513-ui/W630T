package com.kangseongsig.ag66;

import java.util.List;

/** AA15 AI 사진 전송 한 번의 결과. */
public final class EyevuePhotoResult {

    public enum EndReason {
        /** 모든 조각이 모이고 JPEG 끝 표시(FF D9)로 끝났다. */
        COMPLETE,
        /** 사진이 다 오기 전에 0x99 끝 프레임이 왔다. */
        END_FRAME,
        /** {@link EyevuePhotoAssembler#INACTIVITY_TIMEOUT_MS} 동안 AA15 프레임이 없었다. */
        INACTIVITY,
        /** 크기에 비례한 제한 시간({@link EyevuePhotoAssembler#hardCapMs(int)})이 지났다. */
        HARD_CAP,
        /** 사진 명령 뒤 {@link EyevuePhotoAssembler#START_TIMEOUT_MS} 안에 AA15 프레임이 오지 않았다. */
        NO_START
    }

    /** 사진 바이트(빠진 조각은 0), 사진 데이터가 전혀 없으면 null. */
    public final byte[] jpeg;
    /** 0x97 시작 프레임이 알린 크기(놓쳤으면 null). */
    public final Integer announcedSize;
    /** 조립한 크기(알린 크기, 없으면 짧은 마지막 조각과 FF D9 로 추정). */
    public final int size;
    public final int receivedBytes;
    /** 도착하지 않은 조각의 시작 주소. 모두 도착했으면 빈 목록. */
    public final List<Integer> missingAddresses;
    /** 사진이 JPEG 끝 표시 FF D9 로 끝나는지. */
    public final boolean endMarker;
    public final EndReason reason;
    public final long durationMs;

    public EyevuePhotoResult(byte[] jpeg, Integer announcedSize, int size, int receivedBytes,
                             List<Integer> missingAddresses, boolean endMarker,
                             EndReason reason, long durationMs) {
        this.jpeg = jpeg;
        this.announcedSize = announcedSize;
        this.size = size;
        this.receivedBytes = receivedBytes;
        this.missingAddresses = missingAddresses;
        this.endMarker = endMarker;
        this.reason = reason;
        this.durationMs = durationMs;
    }

    public boolean isComplete() {
        return reason == EndReason.COMPLETE;
    }

    /** 빠진 조각이 있어 사진에 구멍이 있다. */
    public boolean hasGap() {
        return missingAddresses != null && !missingAddresses.isEmpty();
    }

    public String summary() {
        StringBuilder builder = new StringBuilder();
        builder.append("ended=").append(reason)
                .append(" announced=").append(announcedSize == null ? "missed" : announcedSize.toString())
                .append(" size=").append(size)
                .append(" received=").append(receivedBytes)
                .append(" endMarker=").append(endMarker)
                .append(" ms=").append(durationMs);
        if (hasGap()) {
            builder.append(" missing=[");
            for (int i = 0; i < missingAddresses.size(); i++) {
                if (i > 0) {
                    builder.append(", ");
                }
                builder.append("0x").append(Integer.toHexString(missingAddresses.get(i)));
            }
            builder.append("]");
        }
        return builder.toString();
    }
}
