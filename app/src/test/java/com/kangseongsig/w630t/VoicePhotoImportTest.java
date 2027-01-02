package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * 1.0.15 — "사진 가져와" 원본 일괄 가져오기 명령 판정·안내 문구·배선 검증.
 *
 * <ul>
 *   <li>트리거: "사진 가져와", "사진 가져와 줘", "사진 다 가져와", "원본 가져와", "안경 사진 가져와",
 *       "사진 옮겨 줘", "사진 받아 와", "import photos" 등</li>
 *   <li>오탐 방지: "사진이 뭐야", "사진 보여줘", "사진 찍어", "찍어서 알려줘", "사진 지워" 등은 거짓</li>
 *   <li>완료 안내: 성공/실패 장수와 안경 메모리 비우기 여부</li>
 *   <li>LiveSessionService·GeminiLiveClient·MainActivity·strings 배선(소스 검사)</li>
 * </ul>
 */
public class VoicePhotoImportTest {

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
    // 1. 가져오기 명령 — 참
    // =====================================================================

    @Test
    public void photoImportCommandsAreDetected() {
        String[] commands = {
                "사진 가져와",
                "사진 가져와 줘",
                "사진 가져와줘",
                "사진 다 가져와",
                "원본 가져와",
                "안경 사진 가져와",
                "사진 옮겨 줘",
                "사진 받아 와",
                "사진 받아와",
                "사진 받아줘",
                "사진들 가져와",
                "사진 좀 가져와",
                "지금 사진 다 가져와",
                "이제 안경 사진 가져와",
                "사진 가져오기 해줘",
                "사진 다운로드해줘",
                "import photos",
                "Import pictures",
                "download photos",
                "어, 사진 가져와."
        };
        for (String command : commands) {
            assertTrue("가져오기 명령이어야 한다: " + command,
                    VoicePhotoImport.isPhotoImportCommand(command));
        }
    }

    @Test
    public void trailingCommandAfterQuestionIsDetected() {
        assertTrue("마지막 문장이 분명한 가져오기 명령이면 인정한다",
                VoicePhotoImport.isPhotoImportCommand("이거 뭐야? 사진 가져와"));
    }

    // =====================================================================
    // 2. 오탐 방지 — 다른 의도(묻기·보여주기·찍기·지우기)는 거짓
    // =====================================================================

    @Test
    public void otherIntentsAreNotImportCommands() {
        String[] others = {
                "사진이 뭐야",
                "사진 보여줘",
                "사진 찍어",
                "사진 찍어 줘",
                "찍어서 알려줘",
                "사진 지워",
                "사진 지워 버려",
                "사진 다 비워",
                "사진 가져와서 보여줘",
                "사진 몇 장 가져왔어",
                "사진 가져왔어",
                "사진 가져올게",
                "사진 가져와?",
                "사진 가져와 줄 수 있어?",
                "사진 가져오면 돼?",
                "안경 가져와",
                "가져와",
                "사진 가져오지 마",
                "사진 가져오지 말고",
                "사진 가져와 취소",
                "오늘 날씨 어때",
                "대화 종료",
                "통역 모드로 바꿔줘",
                "describe this photo",
                "what is this",
                "import photos?",
                "import a photo and describe it"
        };
        for (String other : others) {
            assertFalse("가져오기 명령이 아니어야 한다: " + other,
                    VoicePhotoImport.isPhotoImportCommand(other));
        }
        assertFalse("null 은 명령이 아니다", VoicePhotoImport.isPhotoImportCommand(null));
    }

    // =====================================================================
    // 3. 완료 안내 문구
    // =====================================================================

    @Test
    public void doneSpeechReportsCountsAndMemoryClear() {
        String cleared = "가져오기 완료: 3개 저장 · 건너뜀 0개 · 안경 메모리 비움";
        assertEquals("사진 가져오기 완료! 원본 3장을 폰에 저장했어요. 안경 메모리도 비웠어요.",
                VoicePhotoImport.doneSpeech(3, 0, 0, cleared));
        assertTrue("메모리 비움 감지", VoicePhotoImport.memoryCleared(cleared));
        assertFalse(VoicePhotoImport.memoryClearFailed(cleared));

        String noClear = "가져오기 완료: 3개 저장 · 건너뜀 0개";
        assertEquals("사진 가져오기 완료! 원본 3장을 폰에 저장했어요.",
                VoicePhotoImport.doneSpeech(3, 0, 0, noClear));
        assertFalse(VoicePhotoImport.memoryCleared(noClear));

        String clearFailed = "가져오기 완료: 2개 저장 · 건너뜀 0개 · 안경 비우기 실패: 시간 초과";
        assertEquals("사진 가져오기 완료! 원본 2장을 폰에 저장했어요. 다만 안경 메모리는 비우지 못했어요.",
                VoicePhotoImport.doneSpeech(2, 0, 0, clearFailed));
        assertTrue("비우기 실패 감지", VoicePhotoImport.memoryClearFailed(clearFailed));
        assertFalse("비움으로 보지 않는다", VoicePhotoImport.memoryCleared(clearFailed));

        String partial = "가져오기 완료: 2개 저장 · 건너뜀 1개 · 실패 1개";
        assertEquals("사진 2장은 저장했고 1장은 실패했어요.",
                VoicePhotoImport.doneSpeech(2, 1, 1, partial));

        String allFailed = "가져오기 완료: 0개 저장 · 건너뜀 0개 · 실패 2개";
        assertEquals("사진을 가져오지 못했어요. 2장 실패했어요.",
                VoicePhotoImport.doneSpeech(0, 2, 0, allFailed));

        String noneNew = "새로 가져올 사진·영상이 없습니다 (이미 가져온 4개 건너뜀)";
        assertEquals("새로 가져올 사진이 없어요. 이미 가져온 4장은 건너뛰었어요.",
                VoicePhotoImport.doneSpeech(0, 0, 4, noneNew));
        assertEquals("새로 가져올 사진이 없어요.",
                VoicePhotoImport.doneSpeech(0, 0, 0, "새로 가져올 사진이 없습니다"));

        String cancelled = "가져오기를 취소했습니다 (저장 0개)";
        assertEquals("가져오기를 취소했어요.",
                VoicePhotoImport.doneSpeech(0, 0, 0, cancelled));
        assertEquals("가져오기를 취소했어요. 저장한 사진은 2장이에요.",
                VoicePhotoImport.doneSpeech(2, 0, 0, "가져오기를 취소했습니다 (저장 2개)"));
        assertTrue(VoicePhotoImport.cancelled(cancelled));
    }

    @Test
    public void statusLineErrorSpeechAndConfirmationPrompt() {
        assertEquals("📶 가져오기 완료: 3개 저장 · 건너뜀 0개 · 안경 메모리 비움",
                VoicePhotoImport.statusLine("가져오기 완료: 3개 저장 · 건너뜀 0개 · 안경 메모리 비움"));
        assertEquals("📶 ", VoicePhotoImport.statusLine(null));

        assertEquals("사진 가져오기 실패", VoicePhotoImport.errorSpeech(null));
        assertEquals("사진 가져오기 실패: 안경 Wi-Fi 연결 시간이 초과되었습니다. 안경을 가까이 두고 다시 시도해 주세요.",
                VoicePhotoImport.errorSpeech("안경 Wi-Fi 연결 시간이 초과되었습니다. 안경을 가까이 두고 다시 시도해 주세요."));
        assertEquals("가져오기 실패: boom", VoicePhotoImport.errorSpeech("가져오기 실패: boom"));

        String prompt = VoicePhotoImport.confirmationPrompt("사진 가져오기 완료! 원본 3장을 폰에 저장했어요.");
        assertTrue(prompt.contains("사진 가져오기 완료! 원본 3장을 폰에 저장했어요."));
        assertTrue("결과만 짧게 말하라고 지시한다", prompt.contains("다음 문장만 그대로 짧게 말하세요"));
        assertTrue("가져오기 시작 상태 문구", VoicePhotoImport.START_STATUS.contains("가져오는 중"));
    }

    // =====================================================================
    // 4. 배선 확인(소스 검사)
    // =====================================================================

    @Test
    public void liveSessionHandlesImportCommandWithExistingWifiImporter() throws Exception {
        String source = readSource("src/main/java/com/kangseongsig/w630t/LiveSessionService.java");

        assertTrue("입력 자막에서 가져오기 명령을 로컬로 감지한다",
                source.contains("VoicePhotoImport.isPhotoImportCommand(text)")
                        && source.contains("VoicePhotoImport.isPhotoImportCommand(recentTranscriptForGuard())"));
        assertTrue("동영상 번역·통역·동시통역에서는 상대 대사를 명령으로 오인하지 않게 거른다",
                source.contains("if (!playbackMode && !interpreterMode && !simultaneousMode\n"
                        + "                    && Prefs.voiceCommands(LiveSessionService.this)\n"
                        + "                    && (VoicePhotoImport.isPhotoImportCommand(text)"));
        assertTrue("로컬 명령은 startVoicePhotoImport() 로 시작",
                source.contains("startVoicePhotoImport();"));

        int startAt = source.indexOf("boolean startVoicePhotoImport() {");
        int startEnd = source.indexOf("private void finishVoicePhotoImport(", startAt);
        assertTrue(startAt >= 0 && startEnd > startAt);
        String startBlock = source.substring(startAt, startEnd);
        assertTrue("GlassesCamera.isBusy 가드", startBlock.contains("if (GlassesCamera.isBusy()) {"));
        assertTrue("이미 가져오는 중이면 시작하지 않는다", startBlock.contains("if (GlassesWifiImporter.isBusy()) {"));
        assertTrue("안경 미등록 안내", startBlock.contains("R.string.wifi_import_no_glasses"));
        assertTrue("메인 화면 버튼과 같은 GlassesWifiImporter 경로 재사용",
                startBlock.contains("GlassesWifiImporter.start(this, new GlassesWifiImporter.Listener() {"));
        assertTrue("시작 상태 문구", startBlock.contains("VoicePhotoImport.START_STATUS"));
        assertTrue("진행 단계 알림", startBlock.contains("dispatchPhotoStage(2, text, percent);"));

        int doneAt = source.indexOf("private void finishVoicePhotoImport(");
        int doneEnd = source.indexOf("private void failVoicePhotoImport(", doneAt);
        assertTrue(doneAt >= 0 && doneEnd > doneAt);
        String doneBlock = source.substring(doneAt, doneEnd);
        assertTrue("성공(실패 0) 시 대기 수 0 초기화",
                doneBlock.contains("if (failed == 0) {\n            Prefs.setPendingOriginalPhotos(this, 0);"));
        assertTrue("일부 실패 시 저장 장수만큼 차감", doneBlock.contains("Prefs.pendingOriginalPhotos(this) - saved"));
        assertTrue("완료 결과 음성 문구", doneBlock.contains("VoicePhotoImport.doneSpeech(saved, failed, skipped, message)"));
        assertTrue("상태 줄 문구", doneBlock.contains("VoicePhotoImport.statusLine(message)"));
        assertTrue("상태 줄·대화 로그·사진 답변으로 안내",
                doneBlock.contains("status(line, running);")
                        && doneBlock.contains("sessionText.appendLine(\"AI\", line);")
                        && doneBlock.contains("dispatchPhotoAnswer(line);")
                        && doneBlock.contains("dispatchPhotoStage(4, line, 100);"));
        assertTrue("Live 준비 시 sendText, 미준비 시 TTS", doneBlock.contains("announceVoiceImport(speech);")
                && source.contains("active.sendText(VoicePhotoImport.confirmationPrompt(speech));")
                && source.contains("PhotoAsk.speakText(speech);"));
        assertTrue("안경 메모리 비우기는 기존 GlassesWifiImporter·설정 경로 그대로(새 삭제 코드 없음)",
                !source.contains("deleteAllMediaFrame"));
    }

    @Test
    public void importToolIsDeclaredAndRoutedThroughVoicePath() throws Exception {
        String client = readSource("src/main/java/com/kangseongsig/w630t/GeminiLiveClient.java");
        assertTrue("import_glasses_photos 도구 선언", client.contains(".put(\"name\", \"import_glasses_photos\")"));
        assertTrue("사진 가져와 예시 안내", client.contains("\\\"사진 가져와\\\", \\\"사진 다 가져와\\\", \\\"원본 가져와\\\""));
        assertTrue("take_photo 도구는 그대로", client.contains(".put(\"name\", \"take_photo\")"));

        String service = readSource("src/main/java/com/kangseongsig/w630t/LiveSessionService.java");
        assertTrue("import_glasses_photos 도구 호출 라우팅",
                service.contains("} else if (\"import_glasses_photos\".equals(name)) {"));
        int importBranchAt = service.indexOf("} else if (\"import_glasses_photos\".equals(name)) {");
        int branchEnd = service.indexOf("} else if (\"switch_mode\".equals(name)) {", importBranchAt);
        assertTrue(branchEnd > importBranchAt);
        String branch = service.substring(importBranchAt, branchEnd);
        assertTrue("음성 가져오기 경로 호출", branch.contains("if (startVoicePhotoImport()) {"));
        assertTrue("도구 응답은 시작 즉시(장시간 대기 안 함)", branch.contains("result = \"started:"));

        String strings = readSource("src/main/res/values/strings.xml");
        assertTrue("음성 명령 안내에 import_glasses_photos 예시",
                strings.contains("\"사진 가져와\", \"사진 다 가져와\", \"원본 가져와\", \"안경 사진 가져와\", \"사진 받아 와\", \"사진 옮겨 줘\" → import_glasses_photos"));
    }

    @Test
    public void mainActivityResetsPendingCountAfterWifiImportOrClear() throws Exception {
        String source = readSource("src/main/java/com/kangseongsig/w630t/MainActivity.java");
        assertTrue("가져오기·비우기 완료 시 대기 수 초기화",
                source.contains("Prefs.setPendingOriginalPhotos(MainActivity.this, 0);"));
        assertTrue("일부 실패 시 저장 장수만큼 차감",
                source.contains("Prefs.pendingOriginalPhotos(MainActivity.this) - saved"));
        assertTrue("비우기 완료 구분 플래그", source.contains("clearingGlassesStarted = true;"));
        assertTrue("가져오기 버튼 경로는 그대로 GlassesWifiImporter.start",
                source.contains("boolean started = GlassesWifiImporter.start(this, wifiImportListener);"));
        assertTrue("비우기 버튼 경로도 그대로", source.contains("GlassesWifiImporter.startClear(this, wifiImportListener);"));
    }

    @Test
    public void clearAfterImportSettingIsReusedNotDuplicated() throws Exception {
        // 설정 '가져온 뒤 안경 메모리 비우기'는 기존 GlassesWifiImporter 가 그대로 처리한다.
        String importer = readSource("src/main/java/com/kangseongsig/w630t/GlassesWifiImporter.java");
        assertTrue(importer.contains("WifiTransferProtocol.shouldClearAfterImport(\n                                Prefs.clearAfterImport(app), pending.size(), saved, failed, cancelled);"));
    }
}
