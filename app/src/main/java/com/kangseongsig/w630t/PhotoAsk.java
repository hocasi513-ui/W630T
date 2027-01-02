package com.kangseongsig.w630t;

import android.content.Context;
import android.util.Log;

/**
 * "눈앞 찍어 물어보기" 한 번의 흐름을 맡는다.
 *
 *   1) 안경 연결 → 2) 촬영 명령 → 3) 사진 받기 → 4) Gemini 에게 묻기
 *
 * 4단계는 두 갈래다.
 *   - Live 대화가 켜져 있으면: 사진을 그 세션에 그대로 넣고 음성 답변을 받는다(안경 스피커로 들린다).
 *   - 아니면: Gemini REST 로 답을 받아 화면에 보여 주고 TTS 로 읽어 준다.
 *     0.8.5 — 이때 Live 대화가 꺼져(대기 중) 있어도 TtsReader 가 발화하는 동안만 임시로 안경
 *     통화(HFP/SCO) 경로를 잡아 안경 스피커로 읽어 주고, 끝나면 바로 원복한다.
 *
 * 0.8.8 — 대화가 꺼져 있을 때 [📸 찍어서 물어보기] 는 이제 {@link PhotoLiveHandoff} 가 맡는다.
 *   사진을 찍은 뒤(위 1~3단계, 갤러리 저장 포함) Gemini Live 대화를 열어 그 대화에 사진을 묻고,
 *   답을 들은 뒤에도 말로 계속 이어서 물어볼 수 있다. Live 연결이 안 되면 이 클래스의
 *   {@link #askRest} 로 폴백해 찍은 사진을 버리지 않고 REST 답변 + TTS 로 답한다.
 */
public final class PhotoAsk {

    private static final String TAG = "PhotoAsk";

    /** 화면에 진행 상황을 알려 준다. */
    public interface Ui {
        void onStage(int step, String text, int percent);

        void onAnswer(String text);

        void onError(String message);
    }

    /** 촬영(1~3단계) 결과를 받는 쪽. 글래스 카메라 스레드에서 불린다. */
    public interface PhotoReady {
        void onPhoto(byte[] jpeg);

        void onError(String message);
    }

    /** Live 세션에 사진을 넣는 쪽(대화 중일 때). */
    public interface LiveSink {
        boolean isReady();

        boolean sendImage(byte[] jpeg, String question);
    }

    public static final String DEFAULT_QUESTION =
            "지금 눈앞에 있는 것을 알려 줘. 무엇이 보이는지, 글자가 있으면 읽어 주고, "
                    + "조심할 것이 있으면 짧게 알려 줘.";

    private static TtsReader tts;

    private PhotoAsk() {
    }

    /**
     * 사진을 찍어 질문에 답한다. 이미 찍는 중이면 false.
     * [live] 가 준비돼 있으면 그쪽으로 사진을 보내고, 아니면 REST 로 묻는다.
     */
    public static boolean ask(final Context context, final String question, final LiveSink live,
                              final Ui ui) {
        final Context app = context.getApplicationContext();
        final String ask = (question == null || question.trim().isEmpty())
                ? DEFAULT_QUESTION : question.trim();
        return capture(app, ui, new PhotoReady() {
            @Override
            public void onPhoto(byte[] jpeg) {
                answer(app, jpeg, ask, live, ui);
            }

            @Override
            public void onError(String message) {
                ui.onError(message);
            }
        });
    }

    /**
     * 0.8.8 — 안경 사진 한 장을 찍어(1~3단계) 갤러리에 저장한 뒤 [ready] 로 넘긴다.
     * 사진이 온 다음 무엇을 할지(라이브 대화로 보내기 / REST 로 묻기)는 부르는 쪽이 정한다.
     * 이미 찍는 중이거나 안경 Wi-Fi 가져오기가 바쁘면 false(가능하면 ready.onError 도 불린다).
     */
    public static boolean capture(final Context context, final Ui ui, final PhotoReady ready) {
        final Context app = context.getApplicationContext();
        if (GlassesWifiImporter.isBusy()) {
            String message = app.getString(R.string.wifi_import_busy_photo);
            ready.onError(message);
            return false;
        }
        return GlassesCamera.capture(app, Prefs.photoQuality(app),
                new GlassesCamera.Stage() {
                    @Override
                    public void onStage(int step, String text, int percent) {
                        ui.onStage(step, text, percent);
                    }
                },
                new GlassesCamera.Callback() {
                    @Override
                    public void onPhoto(final byte[] jpeg) {
                        // 0.8.0 — 찍어서 물어본 사진을 폰 갤러리(Pictures/AirVoiceAI)에도 저장한다.
                        // (글래스 카메라 스레드에서 불리므로 MediaStore 쓰기가 화면을 막지 않는다)
                        if (Prefs.saveGallery(app)) {
                            GallerySaver.Result saved =
                                    GallerySaver.saveImage(app, jpeg, System.currentTimeMillis());
                            if (saved.saved) {
                                Log.i(TAG, "gallery saved: " + saved.displayName);
                            } else {
                                Log.w(TAG, "gallery save failed: " + saved.error);
                            }
                        }
                        ready.onPhoto(jpeg);
                    }

                    @Override
                    public void onError(String message) {
                        ready.onError(message);
                    }
                });
    }

    /** 0.8.8 — Live 없이(또는 Live 폴백으로) 이미 찍은 사진을 Gemini REST 로 묻는다. */
    public static void askRest(Context context, byte[] jpeg, String question, final Ui ui) {
        final Context app = context.getApplicationContext();
        final String ask = (question == null || question.trim().isEmpty())
                ? DEFAULT_QUESTION : question.trim();
        answer(app, jpeg, ask, null, ui);
    }

    private static void answer(Context context, byte[] jpeg, String question, LiveSink live,
                               final Ui ui) {
        if (live != null && live.isReady() && live.sendImage(jpeg, question)) {
            ui.onStage(4, "4/4 Gemini에게 물어보는 중… (대화 중)", 100);
            return;
        }
        ui.onStage(4, "4/4 Gemini에게 사진을 보내는 중…", 92);
        GeminiPhotoAsk.ask(context, jpeg, question, new GeminiPhotoAsk.Callback() {
            @Override
            public void onAnswer(String text) {
                ui.onStage(4, "4/4 답변 도착", 100);
                ui.onAnswer(text);
                speak(text);
            }

            @Override
            public void onError(String message) {
                ui.onError(message);
            }
        });
    }

    private static synchronized void speak(String text) {
        Log.i(TAG, "speaking answer");
        if (tts == null) {
            Log.w(TAG, "TTS is not ready yet; answer only on screen");
            return;
        }
        tts.speak(text);
    }

    /** 1.0.14 — "사진 찍어서 저장했어요" 같은 짧은 확인 문구를 소리로 읽어 준다(Live 가 없을 때). */
    public static synchronized void speakText(String text) {
        speak(text);
    }

    /** 앱이 처음 뜰 때 TTS 를 미리 준비해 두면 답이 늦게 읽히지 않는다. */
    public static synchronized void warmUp(Context context) {
        if (tts == null) {
            tts = new TtsReader(context.getApplicationContext());
        }
    }
}
