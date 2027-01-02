package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.app.Application;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * 1.0.15 — 자유·운전 모드 한국어 고정 음성 규칙 보강 검증.
 *
 * <p>사용자 보고: "갑자기 나는 한국말로 하고 있는데 외국어라고 말을 하니."
 * W630T 안경 HFP 마이크 잡음으로 Gemini Live 가 한국어 발음을 외국어로 오인하는 문제를 막기 위해
 * 자유 모드·운전 모드 시스템 프롬프트에만 한국어 고정 음성 규칙을 붙이고,
 * 통역·대면 통역·동시통역·동영상 소리 번역에는 절대 넣지 않는다.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class KoreanVoiceLockTest {

    private Application app;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        Prefs.setPreset(app, 0);
        Prefs.setInterpSimultaneous(app, false);
        Prefs.setSystemPrompt(app, "");
    }

    private static String readSource(String relative) throws Exception {
        File file = new File(relative);
        if (!file.isFile()) {
            file = new File("app/" + relative);
        }
        assertTrue("소스 파일을 찾을 수 있어야 한다: " + relative, file.isFile());
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }

    @Test
    public void koreanVoiceLockStringHasBothRequiredRules() {
        String rule = app.getString(R.string.prompt_korean_voice_lock);
        assertTrue("항상 한국어로 말한다는 규칙", rule.contains("사용자는 기본적으로 항상 한국어로 말합니다."));
        assertTrue("외국어로 단정하지 말고 한국어 발음으로 최우선 해석",
                rule.contains("발음이 영어·중국어·일본어·기타 외국어처럼 들리거나 잡음이 섞여도 외국어라고 단정하지 말고 한국어 발음으로 최우선 해석하세요."));
        assertTrue("명시적 요청 없이는 100% 한국어로만 대답",
                rule.contains("사용자가 명시적으로 외국어 번역이나 외국어 답변을 요청하지 않는 한, 반드시 100% 자연스러운 한국어로만 대답하세요."));
    }

    @Test
    public void freeAndDriveStringPromptsContainKoreanVoiceLock() {
        for (int id : new int[] {R.string.default_prompt, R.string.preset_prompt_free,
                R.string.preset_prompt_drive}) {
            String prompt = app.getString(id);
            assertTrue(app.getResources().getResourceEntryName(id) + " — 한국어 발음 최우선 해석 규칙",
                    prompt.contains("한국어 발음으로 최우선 해석하세요"));
            assertTrue(prompt.contains("100% 자연스러운 한국어로만 대답하세요"));
            assertTrue("기존 한국어 고정 규칙도 유지", prompt.contains("언어 규칙(최우선)"));
        }
    }

    @Test
    public void freeModeSessionPromptContainsKoreanVoiceLock() {
        String prompt = LiveSessionService.sessionPrompt(app, false, 0);
        assertTrue("자유 모드 — 항상 한국어로 말한다", prompt.contains("사용자는 기본적으로 항상 한국어로 말합니다."));
        assertTrue("자유 모드 — 한국어 발음으로 최우선 해석", prompt.contains("한국어 발음으로 최우선 해석하세요"));
        assertTrue(prompt.contains("100% 자연스러운 한국어로만 대답하세요"));
        assertEquals("이미 들어 있으면 한 번만(중복 없음)", 1, occurrences(prompt, "한국어 발음으로 최우선 해석하세요"));
    }

    @Test
    public void customFreePromptGetsKoreanVoiceLockAppendedOnce() {
        Prefs.setSystemPrompt(app, "내가 직접 쓴 성격 문구");
        String prompt = LiveSessionService.sessionPrompt(app, false, 0);
        assertTrue("직접 쓴 문구 유지", prompt.startsWith("내가 직접 쓴 성격 문구"));
        assertTrue("한국어 고정 음성 규칙이 뒤에 붙는다", prompt.contains("한국어 발음으로 최우선 해석하세요"));
        assertTrue(prompt.contains("100% 자연스러운 한국어로만 대답하세요"));
        assertEquals("중복 없음", 1, occurrences(prompt, "한국어 발음으로 최우선 해석하세요"));

        // 이미 규칙이 들어 있는 문구에는 또 붙이지 않는다.
        String once = LiveSessionService.withKoreanVoiceLock(app, false, 0,
                "문구 " + app.getString(R.string.prompt_korean_voice_lock));
        assertEquals("이미 규칙이 있으면 그대로", 1, occurrences(once, "한국어 발음으로 최우선 해석하세요"));
    }

    @Test
    public void driveModeSessionPromptContainsKoreanVoiceLock() {
        String prompt = LiveSessionService.sessionPrompt(app, false, 2);
        assertTrue("운전 모드 — 항상 한국어로 말한다", prompt.contains("사용자는 기본적으로 항상 한국어로 말합니다."));
        assertTrue("운전 모드 — 한국어 발음으로 최우선 해석", prompt.contains("한국어 발음으로 최우선 해석하세요"));
        assertTrue(prompt.contains("100% 자연스러운 한국어로만 대답하세요"));
        assertEquals("중복 없음", 1, occurrences(prompt, "한국어 발음으로 최우선 해석하세요"));
        assertTrue("운전 모드의 짧은 답변 규칙은 그대로", prompt.contains("한 문장, 15단어 안쪽"));
    }

    @Test
    public void interpreterModesNeverGetKoreanVoiceLock() {
        // 대면 통역
        Prefs.setInterpSimultaneous(app, false);
        String faceToFace = LiveSessionService.sessionPrompt(app, false, 1);
        assertFalse("대면 통역에는 넣지 않는다", faceToFace.contains("한국어 발음으로 최우선 해석하세요"));
        assertFalse(faceToFace.contains("사용자는 기본적으로 항상 한국어로 말합니다."));
        assertTrue("통역 프롬프트는 그대로", faceToFace.contains("대면 양방향 통역기"));

        // 이어폰 동시통역
        Prefs.setInterpSimultaneous(app, true);
        String simultaneous = LiveSessionService.sessionPrompt(app, false, 1);
        assertFalse("동시통역에는 넣지 않는다", simultaneous.contains("한국어 발음으로 최우선 해석하세요"));
        assertTrue(simultaneous.contains("동시통역"));

        // 동영상 소리 번역(playback) — preset 이 0·2 여도 넣지 않는다
        Prefs.setInterpSimultaneous(app, false);
        for (int preset : new int[] {0, 1, 2}) {
            String playback = LiveSessionService.sessionPrompt(app, true, preset);
            assertFalse("동영상 소리 번역(preset " + preset + ")에는 넣지 않는다",
                    playback.contains("한국어 발음으로 최우선 해석하세요"));
            assertTrue(playback.contains("동영상 소리 통역기"));
        }
        assertFalse("재생 모드 규칙", LiveSessionService.koreanVoiceLockPrompt(app, true, 0).contains("한국어"));
        assertTrue("자유·운전만 규칙이 있다",
                !LiveSessionService.koreanVoiceLockPrompt(app, false, 0).isEmpty()
                        && !LiveSessionService.koreanVoiceLockPrompt(app, false, 2).isEmpty());
        assertEquals("통역은 빈 규칙", "", LiveSessionService.koreanVoiceLockPrompt(app, false, 1));
    }

    @Test
    public void sessionPromptIsWiredIntoBuildPromptSoAllSessionsGetIt() throws Exception {
        String source = readSource("src/main/java/com/kangseongsig/w630t/LiveSessionService.java");
        int buildAt = source.indexOf("private String buildPrompt(int preset) {");
        int buildEnd = source.indexOf("private String presetName()", buildAt);
        assertTrue(buildAt >= 0 && buildEnd > buildAt);
        String block = source.substring(buildAt, buildEnd);
        assertTrue("buildPrompt 가 자유·운전에도 sessionPrompt 를 쓴다",
                block.contains("base = sessionPrompt(this, false, preset);"));
        assertTrue("buildPrompt 가 재생 모드는 재생 프롬프트를 쓴다",
                block.contains("base = sessionPrompt(this, true, preset);"));
        assertTrue("자유·운전에만 규칙을 붙이는 판정",
                source.contains("if (playbackMode) {\n            return \"\";\n        }\n        if (preset != 0 && preset != 2) {\n            return \"\";\n        }"));
        assertTrue("프롬프트 중복 방지 표시", source.contains("VOICE_LOCK_MARKER"));
    }

    private static int occurrences(String text, String needle) {
        int count = 0;
        int from = 0;
        while (true) {
            int at = text.indexOf(needle, from);
            if (at < 0) {
                return count;
            }
            count++;
            from = at + needle.length();
        }
    }
}
