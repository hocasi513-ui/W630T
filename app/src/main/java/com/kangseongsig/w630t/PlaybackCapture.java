package com.kangseongsig.w630t;

import android.media.AudioAttributes;
import android.media.AudioManager;

import java.util.Locale;

/**
 * 1.0.7 — 📺 동영상 소리 실시간 번역의 순수 판단·변환 규칙.
 *
 * <p>안드로이드 기기 없이 시험할 수 있도록 MediaProjection·AudioRecord 를 직접 쓰지 않는
 * 부분(지원 버전, 캡처 정책, PCM 변환·모노 믹싱·다운샘플링·무음 감지)을 따로 모았다.
 * 실제 캡처는 {@link PlaybackCaptureEngine} 이 맡는다.
 *
 * <p>정책 요약:
 * <ul>
 *   <li>Android 10(API 29) 이상에서만 {@code AudioPlaybackCapture} 를 쓸 수 있다(minSdk 26).</li>
 *   <li>다른 앱의 <b>재생 소리</b>(USAGE_MEDIA·USAGE_GAME·USAGE_UNKNOWN)만 받는다 —
 *       통화·알림·내레이션(USAGE_VOICE_COMMUNICATION·USAGE_ASSISTANCE_NAVIGATION_GUIDANCE 등)은 받지 않는다.</li>
 *   <li>우리 앱 소리(이어폰으로 나가는 한국어 번역 음성)는 {@code excludeUid(Process.myUid())} 로
 *       반드시 빼서 에코/무한 반복을 막는다.</li>
 *   <li>넷플릭스·디즈니+ 처럼 {@code allowAudioPlaybackCapture="false"} 인 DRM 앱은 안드로이드 정책상
 *       무음으로만 들어오므로, 일정 시간(5초) 완전 무음이면 안내 문구를 띄운다.</li>
 * </ul>
 */
public final class PlaybackCapture {

    /** AudioPlaybackCapture 를 지원하는 최소 API(Android 10). */
    public static final int MIN_SDK = 29;
    /** Gemini Live 업링크에 보내는 형식: 16kHz 모노 PCM16. */
    public static final int TARGET_SAMPLE_RATE = 16000;
    public static final int TARGET_CHANNELS = 1;
    /** 16kHz 모노 PCM16 기준 40ms = 1,280바이트. */
    public static final int CHUNK_BYTES = 1280;

    /** 다른 앱의 재생 소리로 인정하는 용도(usage). 재생 매체·게임·알 수 없음만. */
    public static final int[] MATCHED_USAGES = {
            AudioAttributes.USAGE_MEDIA,
            AudioAttributes.USAGE_GAME,
            AudioAttributes.USAGE_UNKNOWN
    };

    /** 이 진폭(RMS, PCM16 기준) 미만이면 '무음'으로 본다. */
    public static final int RMS_SILENCE_THRESHOLD = 60;
    /** 이만큼(ms) 계속 완전 무음이면 "앱 소리가 안 잡혀요" 안내를 띄운다. */
    public static final long SILENCE_STUCK_MS = 5000L;
    /**
     * 1.0.9 — 캡처한 조각이 완전히 0(peak 0)인 상태가 이만큼(40ms 조각 × 75 = 약 3초) 이어지면
     * 다음 캡처 형식(48kHz 스테레오 → 44.1kHz 스테레오)으로 한 번 자동 재시도한다.
     * 16kHz 모노로 열리기는 했는데 블루투스 이어폰 경로에서 계속 0만 오는 경우를 위한 안전장치.
     */
    public static final int ZERO_RETRY_CHUNKS = 75;

    private PlaybackCapture() {
    }

    /** Android 10(API 29) 이상에서만 내부 오디오 캡처가 된다. */
    public static boolean isSupported(int sdkInt) {
        return sdkInt >= MIN_SDK;
    }

    /** 이 용도의 소리를 캡처 대상으로 삼는가. */
    public static boolean isMatchedUsage(int usage) {
        for (int matched : MATCHED_USAGES) {
            if (matched == usage) {
                return true;
            }
        }
        return false;
    }

    /**
     * 1.0.7 — 캡처 설정 값(용도 목록 + 제외할 UID).
     *
     * <p>{@code AudioPlaybackCaptureConfiguration.Builder} 에 그대로 넣는 값이며,
     * 여기서는 값 자체만 들고 있어 기기 없이 시험할 수 있다.
     * 우리 앱의 UID 는 언제나 제외한다(우리가 이어폰으로 내보내는 번역 음성이 다시 들어오지 않게).
     */
    public static final class ConfigSpec {
        private final int[] usages;
        private final int excludeUid;

        ConfigSpec(int[] usages, int excludeUid) {
            this.usages = usages == null ? new int[0] : usages.clone();
            this.excludeUid = excludeUid;
        }

        public int[] usages() {
            return usages.clone();
        }

        public int excludeUid() {
            return excludeUid;
        }

        public boolean matches(int usage) {
            for (int value : usages) {
                if (value == usage) {
                    return true;
                }
            }
            return false;
        }
    }

    /** 지금 앱(UID {@code myUid})이 쓸 캡처 설정. 다른 앱의 재생 소리만 받고 내 UID 는 뺀다. */
    public static ConfigSpec configSpec(int myUid) {
        return new ConfigSpec(MATCHED_USAGES, myUid);
    }

    /**
     * 캡처한 PCM16(모노·16kHz)의 RMS 진폭(0~32767). 무음 감지에 쓴다.
     */
    public static int rms(byte[] pcm, int length) {
        if (pcm == null) {
            return 0;
        }
        int count = Math.min(length, pcm.length);
        int samples = count / 2;
        if (samples <= 0) {
            return 0;
        }
        double sum = 0;
        for (int i = 0; i + 1 < count; i += 2) {
            int sample = (short) ((pcm[i] & 0xFF) | ((pcm[i + 1] & 0xFF) << 8));
            sum += (double) sample * sample;
        }
        return (int) Math.sqrt(sum / samples);
    }

    /** RMS 가 무음 기준 미만인가. */
    public static boolean isSilentRms(int rms) {
        return rms < RMS_SILENCE_THRESHOLD;
    }

    /**
     * 1.0.9 — PCM16 조각에서 가장 큰 진폭(0~32768).
     * 조각이 통째로 0인지(peak == 0) 판단해 캡처 형식 자동 재시도에 쓴다.
     */
    public static int peak(byte[] pcm, int length) {
        if (pcm == null) {
            return 0;
        }
        int count = Math.min(length, pcm.length);
        int peak = 0;
        for (int i = 0; i + 1 < count; i += 2) {
            int sample = (short) ((pcm[i] & 0xFF) | ((pcm[i + 1] & 0xFF) << 8));
            int abs = sample < 0 ? -sample : sample;
            if (abs > peak) {
                peak = abs;
            }
        }
        return peak;
    }

    /**
     * 1.0.9 — 지금 쓰는 캡처 형식 다음에 시도할 형식 번호. 더 없으면 -1.
     * 16kHz 모노(0) → 48kHz 스테레오(1) → 44.1kHz 스테레오(2) 순으로 한 번씩만 넘어간다.
     */
    public static int nextCaptureFormat(int currentIndex, int formatCount) {
        int next = currentIndex + 1;
        return (next >= 0 && next < formatCount) ? next : -1;
    }

    /** 1.0.9 — 완전 0(peak 0) 조각이 기준을 넘었고 다음 형식이 있으면 형식을 바꿔 다시 시도해야 하는가. */
    public static boolean shouldRetryCaptureFormat(int zeroPeakChunks, int currentFormatIndex,
                                                   int formatCount) {
        if (zeroPeakChunks < ZERO_RETRY_CHUNKS) {
            return false;
        }
        return nextCaptureFormat(currentFormatIndex, formatCount) >= 0;
    }

    /**
     * 1.0.9 — 화면 상태 줄 끝에 붙이는 아주 짧은 캡처 진단 표시.
     * 예: {@code [캡처 48kHz/2ch · peak 0 · normal]}
     * 무음이 또 나올 때 스크린샷 한 장으로 현재 캡처 형식·소리 크기·오디오 모드를 바로 알 수 있게 한다.
     */
    public static String diagTag(int sampleRate, int channels, int peak, int audioMode) {
        return "[캡처 " + rateLabel(sampleRate) + "/" + Math.max(1, channels) + "ch · peak "
                + Math.max(0, peak) + " · " + audioModeLabel(audioMode) + "]";
    }

    /** 1.0.9 — 캡처 진단 표시용 샘플레이트(예: 16kHz, 48kHz, 44.1kHz). */
    public static String rateLabel(int sampleRate) {
        int rate = sampleRate <= 0 ? TARGET_SAMPLE_RATE : sampleRate;
        if (rate % 1000 == 0) {
            return (rate / 1000) + "kHz";
        }
        return String.format(Locale.US, "%.1fkHz", rate / 1000.0);
    }

    /** 1.0.9 — 캡처 진단 표시용 오디오 모드 이름(AudioManager.getMode()). */
    public static String audioModeLabel(int audioMode) {
        switch (audioMode) {
            case AudioManager.MODE_NORMAL:
                return "normal";
            case AudioManager.MODE_IN_COMMUNICATION:
                return "통화모드";
            case AudioManager.MODE_IN_CALL:
                return "통화";
            case AudioManager.MODE_RINGTONE:
                return "벨";
            default:
                return "mode" + audioMode;
        }
    }

    /**
     * 완전 무음이 이어지는 시간을 쌓아 "앱 소리가 안 잡혀요" 상태를 판단한다.
     * 소리가 돌아오면 바로 0으로 돌아간다.
     */
    public static final class SilenceTracker {
        private long silentMs = 0L;

        /** @param rms 이번 조각의 RMS, @param chunkMs 이번 조각이 덮는 시간(ms) */
        public void onChunk(int rms, long chunkMs) {
            if (isSilentRms(rms)) {
                if (chunkMs > 0) {
                    silentMs += chunkMs;
                }
            } else {
                silentMs = 0L;
            }
        }

        public long silentMs() {
            return silentMs;
        }

        /** 기준 시간 이상 계속 무음인가. */
        public boolean isStuck() {
            return silentMs >= SILENCE_STUCK_MS;
        }

        public void reset() {
            silentMs = 0L;
        }
    }

    /** 16kHz 모노 PCM16 조각이 덮는 시간(ms). */
    public static int chunkMillis(int pcmBytes) {
        int samples = Math.max(0, pcmBytes) / 2;
        return (int) Math.max(1L, (long) samples * 1000L / TARGET_SAMPLE_RATE);
    }

    /**
     * 채널이 여러 개인 PCM16(인터리브)을 모노로 평균 믹싱한다. 반환값은 모노 PCM16.
     */
    public static byte[] mixToMono(byte[] pcm, int length, int channels) {
        if (pcm == null || length <= 0) {
            return new byte[0];
        }
        int ch = channels <= 0 ? 1 : channels;
        int count = Math.min(length, pcm.length) / 2;
        int frames = count / ch;
        if (frames <= 0) {
            return new byte[0];
        }
        byte[] out = new byte[frames * 2];
        for (int i = 0; i < frames; i++) {
            int sum = 0;
            for (int c = 0; c < ch; c++) {
                int idx = (i * ch + c) * 2;
                sum += (short) ((pcm[idx] & 0xFF) | ((pcm[idx + 1] & 0xFF) << 8));
            }
            int value = sum / ch;
            out[i * 2] = (byte) (value & 0xFF);
            out[i * 2 + 1] = (byte) ((value >> 8) & 0xFF);
        }
        return out;
    }

    /**
     * 모노 PCM16 을 {@code srcRate} 에서 16kHz 로 바꾼다.
     * 정수 배수(48k→16k, 32k→16k)는 구간 평균으로, 그 밖(44.1k 등)은 선형 보간으로 리샘플한다.
     */
    public static byte[] resampleTo16k(byte[] monoPcm, int length, int srcRate) {
        if (monoPcm == null || length <= 0) {
            return new byte[0];
        }
        int frames = Math.min(length, monoPcm.length) / 2;
        if (frames <= 0) {
            return new byte[0];
        }
        int rate = srcRate <= 0 ? TARGET_SAMPLE_RATE : srcRate;
        if (rate == TARGET_SAMPLE_RATE) {
            byte[] out = new byte[frames * 2];
            System.arraycopy(monoPcm, 0, out, 0, out.length);
            return out;
        }
        if (rate > TARGET_SAMPLE_RATE && rate % TARGET_SAMPLE_RATE == 0) {
            int factor = rate / TARGET_SAMPLE_RATE;
            int outFrames = frames / factor;
            if (outFrames <= 0) {
                return new byte[0];
            }
            byte[] out = new byte[outFrames * 2];
            for (int i = 0; i < outFrames; i++) {
                int sum = 0;
                for (int k = 0; k < factor; k++) {
                    int idx = (i * factor + k) * 2;
                    sum += (short) ((monoPcm[idx] & 0xFF) | ((monoPcm[idx + 1] & 0xFF) << 8));
                }
                int value = sum / factor;
                out[i * 2] = (byte) (value & 0xFF);
                out[i * 2 + 1] = (byte) ((value >> 8) & 0xFF);
            }
            return out;
        }
        // 일반 비율(44.1kHz 등): 선형 보간.
        int outFrames = (int) Math.round((double) frames * TARGET_SAMPLE_RATE / rate);
        if (outFrames <= 0) {
            return new byte[0];
        }
        byte[] out = new byte[outFrames * 2];
        double step = (double) rate / TARGET_SAMPLE_RATE;
        for (int i = 0; i < outFrames; i++) {
            double pos = i * step;
            int i0 = (int) Math.floor(pos);
            if (i0 >= frames) {
                i0 = frames - 1;
            }
            int i1 = Math.min(i0 + 1, frames - 1);
            double frac = pos - i0;
            int s0 = (short) ((monoPcm[i0 * 2] & 0xFF) | ((monoPcm[i0 * 2 + 1] & 0xFF) << 8));
            int s1 = (short) ((monoPcm[i1 * 2] & 0xFF) | ((monoPcm[i1 * 2 + 1] & 0xFF) << 8));
            int value = (int) Math.round(s0 * (1.0 - frac) + s1 * frac);
            if (value > 32767) {
                value = 32767;
            } else if (value < -32768) {
                value = -32768;
            }
            out[i * 2] = (byte) (value & 0xFF);
            out[i * 2 + 1] = (byte) ((value >> 8) & 0xFF);
        }
        return out;
    }

    /**
     * 캡처한 PCM16(어떤 샘플레이트·채널이든)을 Gemini Live 업링크 형식(16kHz 모노 PCM16)으로 바꾼다.
     */
    public static byte[] toMono16k(byte[] pcm, int length, int sampleRate, int channels) {
        if (pcm == null || length <= 0) {
            return new byte[0];
        }
        byte[] mono = channels <= 1 ? copyOf(pcm, length) : mixToMono(pcm, length, channels);
        return resampleTo16k(mono, mono.length, sampleRate);
    }

    private static byte[] copyOf(byte[] pcm, int length) {
        int count = Math.min(length, pcm.length);
        int even = count - (count % 2);
        byte[] out = new byte[even];
        if (even > 0) {
            System.arraycopy(pcm, 0, out, 0, even);
        }
        return out;
    }
}
