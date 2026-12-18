package com.kangseongsig.w630t;

import android.content.Context;
import android.media.AudioAttributes;
import android.speech.tts.TextToSpeech;
import android.util.Log;

import java.util.Locale;
import java.util.UUID;

/**
 * 통역문을 폰 스피커로 다시 읽어 주는 TTS.
 * 안경으로 읽어 주는 TtsReader 와 달리 오디오 속성을 미디어(USAGE_MEDIA)로 두어
 * 블루투스 통화(SCO) 경로 대신 폰의 스피커로 나가게 한다.
 * 통역에서 상대가 못 들었을 때 [다시 듣기] 로 크게 들려주는 용도.
 */
public class SpeakerTts implements TextToSpeech.OnInitListener {

    private static final String TAG = "SpeakerTts";

    private TextToSpeech tts;
    private volatile boolean ready = false;
    private String pendingText;
    private boolean pendingKorean;

    public SpeakerTts(Context context) {
        tts = new TextToSpeech(context.getApplicationContext(), this);
    }

    @Override
    public void onInit(int status) {
        if (status != TextToSpeech.SUCCESS || tts == null) {
            Log.w(TAG, "TTS init failed: " + status);
            return;
        }
        try {
            tts.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build());
            ready = true;
            String first;
            boolean korean;
            synchronized (this) {
                first = pendingText;
                korean = pendingKorean;
                pendingText = null;
            }
            if (first != null) {
                speak(first, korean);
            }
        } catch (Exception e) {
            Log.w(TAG, "TTS setup failed", e);
        }
    }

    /** korean 이면 한국어 음성, 아니면 영어 음성으로 읽는다. */
    public void speak(String text, boolean korean) {
        if (text == null || text.trim().isEmpty()) {
            return;
        }
        if (!ready || tts == null) {
            // 아직 준비 전이면 첫 문장만 기억해 두었다가 준비되면 읽는다.
            synchronized (this) {
                if (pendingText == null) {
                    pendingText = text;
                    pendingKorean = korean;
                }
            }
            return;
        }
        try {
            int result = tts.setLanguage(korean ? Locale.KOREAN : Locale.ENGLISH);
            if (result == TextToSpeech.LANG_MISSING_DATA
                    || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                tts.setLanguage(Locale.getDefault());
            }
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, UUID.randomUUID().toString());
        } catch (Exception e) {
            Log.w(TAG, "speak failed", e);
        }
    }

    public void stop() {
        if (tts != null) {
            try {
                tts.stop();
            } catch (Exception ignored) {
            }
        }
    }

    public void shutdown() {
        ready = false;
        if (tts != null) {
            try {
                tts.shutdown();
            } catch (Exception ignored) {
            }
            tts = null;
        }
    }
}
