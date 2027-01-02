package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * 1.0.14 — "사진 찍어 줘" 단순 촬영·저장 음성 명령 판정과 결과 문구 검증.
 *
 * <ul>
 *   <li>트리거: "사진 찍어 줘", "사진 찍어줘", "사진 찍어", "사진 한 장 찍어", "한 장 찍어 줘", "찰칵"</li>
 *   <li>오탐 방지: "사진이 뭐야", "이거 뭐야", "찍어서 물어보기", "찍어서 알려줘" 는 거짓
 *       (기존 AI 사진 질문 look_and_answer 흐름 유지)</li>
 *   <li>부정·의문·전달(보내기)·번역 요청은 거짓</li>
 *   <li>결과 문구: "사진 찍어서 저장했어요 (XXXKB, W×H)" · 상태 줄 · 오류 문구</li>
 *   <li>LiveSessionService·GeminiLiveClient 배선(로컬 명령 가드·모델 응답 잠금·take_photo 도구·재압축 없음)</li>
 * </ul>
 */
public class VoicePhotoSaveTest {

    private static File projectFile(String relative) {
        File file = new File(relative);
        if (!file.isFile()) {
            file = new File("app/" + relative);
        }
        return file;
    }

    private static String readSource(String relative) throws Exception {
        File file = projectFile(relative);
        assertTrue("소스 파일을 찾을 수 있어야 한다: " + relative, file.isFile());
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }

    // =====================================================================
    // 1. 단순 촬영·저장 명령 — 참
    // =====================================================================

    @Test
    public void simplePhotoSaveCommandsAreDetected() {
        String[] commands = {
                "사진 찍어 줘",
                "사진 찍어줘",
                "사진 찍어",
                "사진 한 장 찍어",
                "한 장 찍어 줘",
                "한장 찍어줘",
                "찰칵",
                "사진 좀 찍어 줘",
                "지금 사진 찍어 줘",
                "사진 찍어서 저장해 줘",
                "사진 찍고 저장해줘",
                "어, 사진 찍어 줘.",
                "사진좀찍어줘",
                "take a photo",
                "Take a picture"
        };
        for (String command : commands) {
            assertTrue("단순 촬영·저장 명령이어야 한다: " + command,
                    VoicePhotoSave.isSimplePhotoSaveCommand(command));
        }
    }

    @Test
    public void trailingCommandAfterQuestionIsDetected() {
        assertTrue("마지막 문장이 분명한 촬영 명령이면 인정한다",
                VoicePhotoSave.isSimplePhotoSaveCommand("이거 뭐야? 사진 찍어 줘"));
    }

    // =====================================================================
    // 2. 오탐 방지 — AI 사진 질문(look_and_answer) 흐름을 빼앗지 않는다
    // =====================================================================

    @Test
    public void aiPhotoQuestionUtterancesAreNotSimpleCommands() {
        String[] questions = {
                "사진이 뭐야",
                "이거 뭐야",
                "찍어서 물어보기",
                "찍어서 알려줘",
                "사진 찍어서 알려줘",
                "사진 찍어서 설명해줘",
                "사진 찍어서 뭐야",
                "사진 찍어서 글자 읽어줘",
                "사진 보여줘",
                "사진 찾아줘",
                "사진 찍어서 번역해줘",
                "사진 찍어서 보내줘",
                "이게 뭔지 사진 찍어서 알려줘"
        };
        for (String question : questions) {
            assertFalse("AI 사진 질문은 단순 저장 명령이 아니다: " + question,
                    VoicePhotoSave.isSimplePhotoSaveCommand(question));
        }
    }

    @Test
    public void otherUtterancesQuestionsAndNegationsAreNotCommands() {
        String[] others = {
                "오늘 날씨 어때",
                "대화 종료",
                "통역 모드로 바꿔줘",
                "동화 들려줘",
                "사진",
                "사진 찍지 마",
                "사진 찍지마",
                "사진은 안 찍어",
                "사진 찍어 줄 수 있어?",
                "사진 잘 찍어?",
                "사진 잘 찍어",
                "사진 몇 장 찍어",
                "사진 찍기 그만해",
                "what is this",
                "describe this photo",
                "take a photo and describe it",
                "take a photo?",
                ""
        };
        for (String other : others) {
            assertFalse("단순 촬영·저장 명령이 아니어야 한다: " + other,
                    VoicePhotoSave.isSimplePhotoSaveCommand(other));
        }
        assertFalse("null 은 명령이 아니다", VoicePhotoSave.isSimplePhotoSaveCommand(null));
    }

    // =====================================================================
    // 3. 결과 문구 · 상태 줄 · 오류 · 확인 프롬프트
    // =====================================================================

    @Test
    public void speechSaysSavedWithKbAndResolution() {
        assertEquals("사진 찍어서 저장했어요 (432KB, 3240×2448)",
                VoicePhotoSave.speech(442_368, 3_240, 2_448));
        assertEquals("해상도를 모르면 KB 만 말한다",
                "사진 찍어서 저장했어요 (342KB)", VoicePhotoSave.speech(350_208, 0, 0));
    }

    @Test
    public void statusLineHasSpeechFileNameAndNoRecompress() {
        String line = VoicePhotoSave.statusLine("AVAI_20270102_164012_123.jpg",
                442_368, 3_240, 2_448);
        assertEquals("📷 사진 찍어서 저장했어요 (432KB, 3240×2448) · AVAI_20270102_164012_123.jpg"
                + " · 재압축 없음", line);
        assertTrue("파일명을 모르면 생략", !VoicePhotoSave.statusLine("", 102_400, 1280, 960)
                .contains(" ·  · "));
    }

    @Test
    public void errorMessageAndConfirmationPromptAreConcrete() {
        assertEquals("사진을 찍어서 저장하지 못했어요", VoicePhotoSave.errorMessage(null));
        assertEquals("사진을 찍어서 저장하지 못했어요: 시간 초과",
                VoicePhotoSave.errorMessage(" 시간 초과 "));

        String prompt = VoicePhotoSave.confirmationPrompt("사진 찍어서 저장했어요 (432KB, 3240×2448)");
        assertTrue(prompt.contains("사진 찍어서 저장했어요 (432KB, 3240×2448)"));
        assertTrue("사진 내용은 설명하지 말라고 지시한다", prompt.contains("사진 내용은 설명하지 말고"));
    }

    @Test
    public void lastSentenceAndNormalizeAreStable() {
        assertEquals("사진 찍어 줘", VoicePhotoSave.lastSentence("이거 뭐야? 사진 찍어 줘"));
        assertEquals("사진찍어줘", VoicePhotoSave.normalize(" 사진, 찍어 줘! "));
        assertEquals("", VoicePhotoSave.normalize(null));
    }

    // =====================================================================
    // 4. 배선 확인(소스 검사)
    // =====================================================================

    @Test
    public void liveSessionHandlesLocalPhotoSaveCommandWithSuppressionAndRawSave() throws Exception {
        String source = readSource("src/main/java/com/kangseongsig/w630t/LiveSessionService.java");

        assertTrue("입력 자막에서 단순 촬영·저장 명령을 로컬로 감지한다",
                source.contains("VoicePhotoSave.isSimplePhotoSaveCommand(text)")
                        && source.contains("VoicePhotoSave.isSimplePhotoSaveCommand(recentTranscriptForGuard())"));
        assertTrue("동영상 번역·통역에서는 상대 대사를 명령으로 오인하지 않게 거른다",
                source.contains("if (!playbackMode && !interpreterMode && !simultaneousMode\n"
                        + "                    && Prefs.voiceCommands(LiveSessionService.this)"));
        assertTrue("로컬 명령은 startVoicePhotoSave(null) 로 촬영 시작",
                source.contains("startVoicePhotoSave(null);"));

        int startAt = source.indexOf("boolean startVoicePhotoSave(final String toolCallId) {");
        int startEnd = source.indexOf("private void clearVoicePhotoSaveSuppression()", startAt);
        assertTrue(startAt >= 0 && startEnd > startAt);
        String startBlock = source.substring(startAt, startEnd);
        assertTrue("GlassesCamera.isBusy 가드 공유", startBlock.contains("if (GlassesCamera.isBusy()) {"));
        assertTrue("Wi-Fi 가져오기 가드 공유", startBlock.contains("if (GlassesWifiImporter.isBusy()) {"));
        assertTrue("v1.0.13 촬영 흐름(GlassesCamera.capture) 재사용",
                startBlock.contains("GlassesCamera.capture(this, Prefs.photoQuality(this),"));
        assertTrue("모델 응답 잠금 설정", startBlock.contains("voicePhotoSaveSuppress = true;"));

        int finishAt = source.indexOf("private void finishVoicePhotoSave(final byte[] jpeg, final String toolCallId) {");
        int finishEnd = source.indexOf("private void failVoicePhotoSave(", finishAt);
        assertTrue(finishAt >= 0 && finishEnd > finishAt);
        String finishBlock = source.substring(finishAt, finishEnd);
        assertTrue("받은 JPEG 바이트를 재압축 없이 GallerySaver.saveImage 로 바로 저장",
                finishBlock.contains("GallerySaver.saveImage(getApplicationContext(), jpeg,"));
        assertTrue("상태 줄·대화 로그·사진 답변으로 알린다",
                finishBlock.contains("status(line, running);")
                        && finishBlock.contains("dispatchPhotoAnswer(line);")
                        && finishBlock.contains("sessionText.appendLine(\"AI\", line);"));
        assertTrue("Live 가 준비돼 있으면 저장 결과만 말하도록 시스템 문장을 보낸다",
                finishBlock.contains("active.sendText(VoicePhotoSave.confirmationPrompt(speech));"));
        assertTrue("Live 가 없으면 TTS 로 읽어 준다", finishBlock.contains("PhotoAsk.speakText(speech);"));
        assertTrue("take_photo 도구 호출에는 실제 결과로 도구 응답",
                finishBlock.contains("active.sendToolResponse(toolCallId, \"take_photo\","));
        assertFalse("음성 저장 경로에 재압축이 없다", finishBlock.contains(".compress("));
        assertFalse(finishBlock.contains("createScaledBitmap"));

        assertTrue("명령을 들은 차례의 모델 응답(엉뚱한 해설)은 버린다",
                source.contains("if (voicePhotoSaveSuppress) {\n                return;\n            }\n            notePhotoLiveResponse();"));
        assertTrue("모델 오디오 잠금", source.contains("public void onModelAudio(byte[] pcm24k) {\n"
                + "            // 1.0.14 — \"사진 찍어 줘\" 명령을 처리하는 동안의 모델 응답(엉뚱한 해설)은 버린다.\n"
                + "            if (voicePhotoSaveSuppress) {"));
        assertTrue("모델 자막 잠금", source.contains("public void onOutputTranscript(String text) {\n"
                + "            // 1.0.14 — \"사진 찍어 줘\" 명령을 처리하는 동안의 모델 응답(엉뚱한 해설)은 버린다.\n"
                + "            if (voicePhotoSaveSuppress) {"));
        assertTrue("모델 차례 종료도 잠금", source.contains("public void onTurnComplete() {\n"
                + "            // 1.0.14 — \"사진 찍어 줘\" 명령을 처리하는 동안의 모델 차례는 통째로 버린다(상태 정리는 유지).\n"
                + "            if (voicePhotoSaveSuppress) {"));
        assertTrue("안전 타임아웃 45초", source.contains("VOICE_PHOTO_SAVE_SUPPRESS_MAX_MS = 45_000L"));
        assertTrue("세션 정리 때 잠금 해제", source.contains("voicePhotoSaveSuppress = false;\n"
                + "        main.removeCallbacks(clearVoicePhotoSaveSuppress);"));
    }

    @Test
    public void takePhotoToolIsDeclaredAndRouted() throws Exception {
        String client = readSource("src/main/java/com/kangseongsig/w630t/GeminiLiveClient.java");
        assertTrue("take_photo 도구 선언", client.contains(".put(\"name\", \"take_photo\")"));
        assertTrue("사진 내용을 묻는 말에는 look_and_answer 를 쓰라고 안내",
                client.contains("look_and_answer 를 쓴다"));
        assertTrue("look_and_answer 도구는 그대로 유지", client.contains(".put(\"name\", \"look_and_answer\")"));

        String service = readSource("src/main/java/com/kangseongsig/w630t/LiveSessionService.java");
        assertTrue("take_photo 도구 호출 라우팅", service.contains("} else if (\"take_photo\".equals(name)) {"));
        assertTrue("도구 응답은 저장이 끝난 뒤 보내도록 미룬다", service.contains("deferredResponse = true;"));
        assertTrue("미룬 응답은 즉시 보내지 않는다", service.contains("if (!deferredResponse && active != null) {"));

        String strings = readSource("src/main/res/values/strings.xml");
        assertTrue("음성 명령 안내에 take_photo 예시", strings.contains("\"사진 찍어 줘\", \"사진 찍어\", \"사진 한 장 찍어\", \"찰칵\" → take_photo"));
        assertTrue("시작 상태 문구", strings.contains("name=\"voice_photo_saving\""));
    }

    @Test
    public void photoAskExposesSpeakTextForVoiceConfirmationFallback() throws Exception {
        String photoAsk = readSource("src/main/java/com/kangseongsig/w630t/PhotoAsk.java");
        assertTrue(photoAsk.contains("public static synchronized void speakText(String text)"));
    }
}
