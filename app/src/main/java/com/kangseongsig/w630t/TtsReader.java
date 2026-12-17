package com.kangseongsig.w630t;

import android.content.Context;
import android.media.AudioAttributes;
import android.speech.tts.TextToSpeech;
import android.util.Log;

import java.util.Locale;
import java.util.UUID;

/**
 * 알림을 소리로 읽어 준다. 오디오 속성을 통화(USAGE_VOICE_COMMUNICATION)로 두기 때문에
 * 블루투스 통화 경로가 잡혀 있으면 안경 스피커로 들린다.
 */
public class TtsReader implements TextToSpeech.OnInitListener {

    private static final String TAG = "TtsReader";

    private TextToSpeech tts;
    private volatile boolean ready = false;

    public TtsReader(Context context) {
        tts = new TextToSpeech(context.getApplicationContext(), this);
    }

    @Override
    public void onInit(int status) {
        if (status != TextToSpeech.SUCCESS || tts == null) {
            Log.w(TAG, "TTS init failed: " + status);
            return;
        }
        try {
            int korean = tts.setLanguage(Locale.KOREAN);
            if (korean == TextToSpeech.LANG_MISSING_DATA
                    || korean == TextToSpeech.LANG_NOT_SUPPORTED) {
                tts.setLanguage(Locale.getDefault());
            }
            tts.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build());
            ready = true;
        } catch (Exception e) {
            Log.w(TAG, "TTS setup failed", e);
        }
    }

    public void speak(String text) {
        if (!ready || tts == null || text == null || text.trim().isEmpty()) {
            return;
        }
        try {
            tts.speak(text, TextToSpeech.QUEUE_ADD, null, UUID.randomUUID().toString());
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
