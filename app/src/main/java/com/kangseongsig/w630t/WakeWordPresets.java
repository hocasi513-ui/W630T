package com.kangseongsig.w630t;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 0.7.0 — 기기별 호출어 프리셋 5종과 직접 입력(영문).
 *
 * <p>여러 대의 폰으로 테스트할 때 모두 "헤이 제니"로 반응해 한꺼번에 켜지는 문제를 막기 위해,
 * 기기마다 다른 호출어를 고를 수 있게 했다. 프리셋의 모든 문구는 앱에 내장된
 * vosk-model-small-en-us-0.15 의 실제 어휘(Gr.fst 에서 뽑은 wake_vocab.txt, 152,179 단어)에
 * 들어 있는지 확인했고, 한국어·영어 TTS 음성으로 검출·오검출을 시험해 고른 변형들이다.
 *
 * <p>직접 입력한 호출어는 공백 기준 단어로 문법을 만든다. 모델 사전에 없는 단어가 있으면
 * 설정 저장 시 알려 주고(unknownWords), 저장된 문법이 비정상이면 안전하게 기본 호출어로 돌아간다.
 */
public final class WakeWordPresets {

    private static final String TAG = "WakeWordPresets";

    public static final String DEFAULT_ID = "jenny";
    public static final String CUSTOM_ID = "custom";
    private static final String UNK = "[unk]";
    /** 모델 어휘 목록(assets). Gr.fst 의 단어 표에서 뽑았다. */
    public static final String VOCAB_ASSET = "wake_vocab.txt";

    /** 프리셋 하나. */
    public static final class Preset {
        public final String id;
        /** 화면에 보여 줄 한국어 이름 (예: "헤이 제니"). */
        public final String label;
        /** 영어 이름 (예: "Hey Jenny"). */
        public final String english;
        /** Vosk 문법에 넣는 호출어 문구들 (모두 모델 어휘에 있는 단어). */
        public final String[] phrases;

        Preset(String id, String label, String english, String[] phrases) {
            this.id = id;
            this.label = label;
            this.english = english;
            this.phrases = phrases;
        }
    }

    /**
     * 프리셋 5종. 문구는 모두 2026-12-18 한국어 TTS 6음성 + 영어 TTS 3음성으로 검증했다.
     *  - 제니: 9/9,  - 루시: 9/9,  - 자비스: 8/9,  - 맥스: 9/9,  - 코코: 9/9
     * 다른 프리셋 단어·한국어 문장·단독 이름에서 오검출 0건.
     */
    public static final Preset[] PRESETS = new Preset[]{
            new Preset("jenny", "헤이 제니", "Hey Jenny", new String[]{
                    "hey jenny", "hey jennie", "hey jenni",
                    "he jenny", "he jennie", "he jenni"}),
            new Preset("lucy", "헤이 루시", "Hey Lucy", new String[]{
                    "hey lucy", "hey luci", "hey lucie", "hey lucia"}),
            new Preset("jarvis", "헤이 자비스", "Hey Jarvis", new String[]{
                    "hey jarvis", "hey jervis", "hey travis", "hey tavis"}),
            new Preset("max", "헤이 맥스", "Hey Max", new String[]{
                    "hey max", "hey mac", "hey macks"}),
            new Preset("coco", "헤이 코코", "Hey Coco", new String[]{
                    "hey coco", "hey koko", "hey koco", "hey cocoa"}),
    };

    private WakeWordPresets() {
    }

    public static Preset find(String id) {
        if (id == null) {
            return null;
        }
        for (Preset preset : PRESETS) {
            if (preset.id.equals(id)) {
                return preset;
            }
        }
        return null;
    }

    public static Preset defaultPreset() {
        Preset preset = find(DEFAULT_ID);
        return preset != null ? preset : PRESETS[0];
    }

    /** 스피너에 쓰는 순서: 프리셋 5종 + 직접 입력. */
    public static String[] ids() {
        String[] result = new String[PRESETS.length + 1];
        for (int i = 0; i < PRESETS.length; i++) {
            result[i] = PRESETS[i].id;
        }
        result[PRESETS.length] = CUSTOM_ID;
        return result;
    }

    /** 프리셋의 문법 JSON. 이 문구 아니면 [unk] 가 되게 제한한다. */
    public static String grammarFor(String id) {
        Preset preset = find(id);
        if (preset == null) {
            preset = defaultPreset();
        }
        return toGrammar(preset.phrases);
    }

    public static String defaultGrammar() {
        return grammarFor(DEFAULT_ID);
    }

    /** 직접 입력한 호출어를 영문 소문자·공백 기준으로 다듬는다. */
    public static String normalizeCustom(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z'\\s]", " ")
                .replaceAll("\\s+", " ")
                .trim();
    }

    /**
     * 직접 입력 호출어의 문법 JSON.
     *
     * <p>직접 입력 문구 하나만 허용하면 "헤이 제니" 같은 다른 이름도 비슷한 소리라서
     * 그 문구로 강제로 받아써지는 문제가 있었다(한국어 TTS 시험에서 "헤이 제니"가
     * "hey tony"로 잡힘). 그래서 프리셋 이름 문구들을 '지나가는 소리'로 함께 넣어 두고
     * (decoy), 판정은 직접 입력한 문구에만 한다. "hey [unk]" 도 넣어 "헤이 + 모르는 이름"을
     * 받아 준다. 모든 단어는 미리 사전에 있는지 확인한다.
     */
    public static String customGrammar(String rawCustom) {
        String normalized = normalizeCustom(rawCustom);
        if (normalized.isEmpty()) {
            return defaultGrammar();
        }
        List<String> phrases = new ArrayList<>();
        phrases.add(normalized);
        Collections.addAll(phrases, decoyPhrases());
        phrases.add("hey [unk]");
        return toGrammar(phrases);
    }

    /** 프리셋 문구 전부 (직접 입력 문법에서 지나가는 소리로만 쓴다). */
    static String[] decoyPhrases() {
        List<String> all = new ArrayList<>();
        for (Preset preset : PRESETS) {
            Collections.addAll(all, preset.phrases);
        }
        return all.toArray(new String[0]);
    }

    /** 호출어 id 와 직접 입력 문구로 판정에 쓸 '진짜' 문구 목록을 만들기 위한 문법. */
    public static String grammarForSelection(String id, String rawCustom) {
        Preset preset = find(id);
        if (preset != null) {
            return grammarFor(preset.id);
        }
        if (CUSTOM_ID.equals(id)) {
            String normalized = normalizeCustom(rawCustom);
            if (!normalized.isEmpty()) {
                return customGrammar(normalized);
            }
        }
        return defaultGrammar();
    }

    /** 화면에 보여 줄 호출어 이름. 직접 입력이면 입력한 영문을 그대로 보여 준다. */
    public static String labelForSelection(String id, String rawCustom) {
        Preset preset = find(id);
        if (preset != null) {
            return preset.label;
        }
        if (CUSTOM_ID.equals(id)) {
            String normalized = normalizeCustom(rawCustom);
            if (!normalized.isEmpty()) {
                return normalized;
            }
        }
        return defaultPreset().label;
    }

    static String toGrammar(String[] phrases) {
        List<String> list = new ArrayList<>();
        Collections.addAll(list, phrases);
        return toGrammar(list);
    }

    static String toGrammar(List<String> phrases) {
        JSONArray array = new JSONArray();
        Set<String> seen = new HashSet<>();
        for (String phrase : phrases) {
            if (phrase == null || phrase.trim().isEmpty() || !seen.add(phrase)) {
                continue;
            }
            array.put(phrase);
        }
        array.put(UNK);
        return array.toString();
    }

    /**
     * 문법 JSON 에서 판정에 쓸 문구만 꺼낸다. "[unk]" 토큰이나 "[unk]" 만 든 문구는 뺀다.
     * 문법이 깨져 있으면 빈 목록을 돌려준다(호출자는 기본 호출어로 안전하게 돌아간다).
     */
    public static List<String> phrasesOf(String grammar) {
        List<String> result = new ArrayList<>();
        if (grammar == null || grammar.trim().isEmpty()) {
            return result;
        }
        try {
            JSONArray array = new JSONArray(grammar);
            for (int i = 0; i < array.length(); i++) {
                String phrase = array.optString(i, "").trim();
                if (phrase.isEmpty() || UNK.equals(phrase) || phrase.contains(UNK)) {
                    continue;
                }
                if (!result.contains(phrase)) {
                    result.add(phrase);
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "wake grammar parse failed", e);
        }
        return result;
    }

    /**
     * 호출어 판정(matches)에 쓸 문구 목록.
     * 프리셋 문법은 모든 문구가 진짜 호출어 변형이지만, 직접 입력 문법에는 오검출을 막으려고
     * 프리셋 이름을 지나가는 소리(decoy)로 넣어 두었으므로 첫 번째 문구(직접 입력한 호출어)만 쓴다.
     */
    public static List<String> matchPhrasesOf(String grammar) {
        List<String> all = phrasesOf(grammar);
        if (all.size() <= 1) {
            return all;
        }
        if (isCustomGrammar(grammar)) {
            return Collections.singletonList(all.get(0));
        }
        return all;
    }

    /** 직접 입력 문법인지(decoy 표식인 "hey [unk]" 포함 여부로 알아본다). */
    public static boolean isCustomGrammar(String grammar) {
        return grammar != null && grammar.contains("\"hey [unk]\"");
    }

    /** 모델 어휘 집합. assets 에 목록이 없으면 null(검증을 건너뛴다). */
    private static Set<String> vocabCache;

    public static synchronized Set<String> vocabulary(Context context) {
        if (vocabCache != null) {
            return vocabCache;
        }
        Set<String> words = new HashSet<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                context.getAssets().open(VOCAB_ASSET), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String word = line.trim();
                if (!word.isEmpty()) {
                    words.add(word);
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "wake vocabulary missing", e);
            return null;
        }
        vocabCache = words;
        return vocabCache;
    }

    /**
     * 직접 입력한 호출어 중 모델 사전에 없는 단어들. 비어 있으면 모두 사전에 있다.
     * 어휘 목록을 못 읽으면 빈 목록을 돌려준다(저장을 막지 않고, 실행 시 안전하게 기본값 폴백).
     */
    public static List<String> unknownWords(Context context, String rawCustom) {
        String normalized = normalizeCustom(rawCustom);
        List<String> missing = new ArrayList<>();
        if (normalized.isEmpty()) {
            return missing;
        }
        Set<String> vocab = vocabulary(context);
        if (vocab == null) {
            return missing;
        }
        for (String word : normalized.split(" ")) {
            if (word.isEmpty()) {
                continue;
            }
            if (!vocab.contains(word) && !missing.contains(word)) {
                missing.add(word);
            }
        }
        return missing;
    }
}
