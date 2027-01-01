package com.kangseongsig.w630t;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * 1.0.11 — 외국어 번역문의 "한글 발음 표기"를 Gemini REST(글 질문)로 받아 온다.
 *
 * <ul>
 *   <li>음성과는 무관하다: 결과는 화면에 붙일 글자로만 쓴다(절대 읽어 주지 않는다).</li>
 *   <li>기존 사진 질문과 같은 API 키·모델 설정을 쓴다({@link GeminiPhotoAsk#askText}).</li>
 *   <li>같은 문장은 캐시에 있으면 바로 돌려주고, 이미 묻는 중이면 다시 묻지 않는다.</li>
 *   <li>오프라인·실패·한도 초과·빈 답은 조용히 빈 문자열로 끝난다(통역을 방해하지 않는다).</li>
 * </ul>
 */
public final class PronunciationAsk {

    private static final String TAG = "Pronunciation";

    /** 발음 조회 결과. 발음을 못 받았으면 pronunciation 이 빈 문자열이다. */
    public interface Callback {
        void onResult(String sentence, String pronunciation);
    }

    /** 지금 Gemini 에 묻고 있는 문장들(같은 문장 중복 요청 방지). */
    private static final Set<String> IN_FLIGHT =
            Collections.synchronizedSet(new HashSet<String>());

    private PronunciationAsk() {
    }

    /**
     * [sentence] 의 한글 발음을 비동기로 구해 [callback] 으로 알려 준다(메인 스레드에서 불린다).
     * 캐시에 있으면 곧바로 돌려주고, 같은 문장을 이미 묻고 있으면 아무 일도 하지 않는다.
     * 발음을 못 구하면 pronunciation 은 빈 문자열이다.
     */
    public static void ask(final Context context, final String sentence, final Callback callback) {
        if (context == null || callback == null) {
            return;
        }
        final String key = PronunciationHint.normalizeKey(sentence);
        if (key.isEmpty()) {
            return;
        }
        final String cached = PronunciationHint.cached(sentence);
        if (cached != null) {
            callback.onResult(sentence, cached);
            return;
        }
        final Context app = context.getApplicationContext();
        if (ApiModePrefs.activeKey(app).isEmpty()) {
            // API 키가 없으면 조용히 넘어간다(발음 표기는 곁다리 표시일 뿐이다).
            return;
        }
        if (!IN_FLIGHT.add(key)) {
            return;
        }
        final Handler main = new Handler(Looper.getMainLooper());
        final String asked = sentence.trim();
        GeminiPhotoAsk.askText(app, PronunciationHint.promptFor(asked), new GeminiPhotoAsk.Callback() {
            @Override
            public void onAnswer(String text) {
                String pronunciation = PronunciationHint.cleanAnswer(text);
                if (!pronunciation.isEmpty()) {
                    PronunciationHint.remember(asked, pronunciation);
                }
                IN_FLIGHT.remove(key);
                final String result = pronunciation;
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        callback.onResult(asked, result);
                    }
                });
            }

            @Override
            public void onError(String message) {
                IN_FLIGHT.remove(key);
                Log.i(TAG, "pronunciation skipped: " + message);
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        callback.onResult(asked, "");
                    }
                });
            }
        });
    }

    /** 시험용: HTTP 전송을 갈아 끼워 같은 규칙(모델 폴백·파싱)으로 동기 조회한다. */
    static String askWithTransport(String apiKey, String remembered, String sentence,
                                   GeminiPhotoAsk.Transport transport) {
        GeminiPhotoAsk.Outcome outcome = GeminiPhotoAsk.runText(transport, apiKey, remembered,
                PronunciationHint.promptFor(sentence));
        if (outcome.answer == null) {
            return "";
        }
        return PronunciationHint.cleanAnswer(outcome.answer);
    }
}
