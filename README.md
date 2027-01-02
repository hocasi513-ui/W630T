# 에어 보이스 AI (W630T Gemini Live)

W630T AI 안경(HeyCyan 계열)과 **개인 Gemini API 키**로 Gemini Live 실시간 음성 대화를 쓰는 안드로이드 앱입니다.
CyanBridge 같은 앱의 하루 사용 시간 제한 없이, 자기 API 키로 쓰는 것이 목표입니다.

## 폰에 설치하기

```
https://github.com/hocasi513-ui/W630T/releases/download/latest/app-debug.apk
```

1. 위 주소를 폰 크롬에서 연다 → `app-debug.apk` 다운로드
2. 다운로드 알림을 눌러 설치 (처음이면 "출처를 알 수 없는 앱 허용"을 한 번 켜야 합니다)
3. 앱 이름은 **에어 보이스 AI** 입니다 (1.0.15)

> AG66 전용 별도 앱 **AG66 라이브 v0.1.0** 은 [ag66-live-v0.1.0.apk](https://github.com/hocasi513-ui/W630T/releases/download/ag66-v0.1.0/ag66-live-v0.1.0.apk) 에서 받습니다.

## 되는 기능

| 기능 | 설명 |
| --- | --- |
| **📸 원본 일괄 가져오기 — 0x73 type 0x12 감지 · 썸네일 미저장 · "사진 가져와" Wi-Fi 원본 일괄 · 🗣 자유/운전 한국어 고정 (1.0.15)** | 실기기 v1.0.14 테스트에서 BLE `0xFD` 수신본은 `512×288`(21~28KB) 저화질 썸네일뿐이고 Wi-Fi 수신본이 `612~624KB` 원본이며, 물리 버튼 알림은 `0x73 type 0x12`(14B)임을 확인했습니다. ① **물리 버튼 0x12 감지 + 대기 카운트** — `HeyCyanProtocol.isShutterButtonPhotoReport()`·`isShutterPhotoNotify()`(0x02·0x12), `GlassesBle.PhotoReadyListener.onPhotoNotify(type, burst, payload)` 로 0x12 를 받고, `ShutterAutoSave.shouldCountNotify()` 가 토글 OFF·`GlassesCamera.isBusy()`·`GlassesWifiImporter.isBusy()`·앱 촬영 직후 3초·중복 알림 1.5초(`NOTIFY_DEDUPE_MS`, 3초 간격 촬영을 살림)를 거른 뒤 `Prefs.pendingOriginalPhotos` 를 +1 하고 `📸 안경에 원본 저장됨 (대기 N장 · "사진 가져와"로 받기)` 를 토스트·상태 줄에 가볍게 보여 줍니다. **BLE 0xFD 썸네일은 갤러리에 자동 저장하지 않습니다**(AI 사진 질문 `[찍어서 물어보기]` 의 0xFD 수신·저장은 그대로). 설정 진단 줄에 `0x12` payload 전체 hex(최신 3개)를 `· 0x12 payload=시각=HEX…` 로 보여 줍니다. ② **말로 "사진 찍어 줘" → 안경 메모리 원본 찰칵** — `GlassesCamera.captureToGlassesMemory()` 가 v1.0.13 흐름(쿨다운·`FreshGattState`·`CaptureRetry`·`photoQualityFrame`+`shutterFrame`)으로 0x41 셔터 명령만 보내고 0xFD 다운로드 없이 끝냅니다. 성공하면 대기 수 +1, `찰칵! 안경에 원본 찍어 뒀어요. 다 찍고 '사진 가져와'라고 하시면 한꺼번에 받을게요.` 를 Live `sendText`(미준비 시 TTS)와 상태 줄로 안내합니다. ③ **말로 "사진 가져와" → 원본 일괄 가져오기** — `VoicePhotoImport.isPhotoImportCommand()`("사진 가져와"·"사진 다 가져와"·"원본 가져와"·"안경 사진 가져와"·"사진 옮겨 줘"·"사진 받아 와"·"import photos" / 오탐 방지: "사진이 뭐야"·"사진 보여줘"·"사진 찍어"·"찍어서 알려줘"·"사진 지워")와 Gemini 도구 `import_glasses_photos` 로 `LiveSessionService.startVoicePhotoImport()` 가 메인 화면 [📶 안경 사진 가져오기] 와 같은 `GlassesWifiImporter` 를 실행합니다(안경 Wi-Fi 핫스팟 → 원본 `Pictures/AirVoiceAI` 저장 → 설정 "가져온 뒤 안경 메모리 비우기" ON 이면 자동 비움). 끝나면 성공/실패 장수와 메모리 비우기 여부를 음성+상태 줄로 안내하고 성공 시 대기 수를 0으로 돌립니다. ④ **🗣 자유·운전 모드 한국어 고정** — HFP 잡음으로 한국말을 외국어로 오인하던 문제를 막기 위해 `prompt_korean_voice_lock`("사용자는 기본적으로 항상 한국어로 말합니다… 한국어 발음으로 최우선 해석하세요. … 반드시 100% 자연스러운 한국어로만 대답하세요.")을 자유(preset 0)·운전(preset 2) 프롬프트에만 붙입니다(`withKoreanVoiceLock`, 중복 방지). 통역·대면 통역·동시통역·동영상 소리 번역에는 넣지 않습니다. `versionCode 66` / `versionName "1.0.15"` — 단위 시험 756개 통과, `lintDebug` 오류 0건. |
| **📸 물리 버튼 자동 저장 — 0x73 사진 준비 감지 · 0xFD 원본 바이트 그대로 저장 (1.0.14)** | 안경의 **물리 셔터 버튼**으로 사진을 찍으면 안경이 스스로 보내는 **0x73 type 0x02(사진 준비)** 알림을 감지해, 촬영 명령(0x41) 없이 **0xFD 로 사진 조각을 자동 수신**하고 **재인코딩·리사이징 없이 받은 JPEG 원본 바이트 그대로**(패딩만 제거) `MediaStore` **`Pictures/AirVoiceAI`** 에 저장합니다. ① **감지·자동 수신** — `GlassesBle.PhotoReadyListener` 와 `GlassesBle.handleNotifyChunk` 가 알림 조각에서 0x73 type 0x02 를 해석해 `MainActivity` 로 전달, `GlassesCamera.importShutterPhoto()`·`Runner.runShutterImport()` 가 사진 준비 알림을 보낸 그 연결에서 바로 사진 조각만 받습니다(사진 질문 촬영용 `NotifyListener` 가 소비 중이면 물리 버튼으로 보지 않음). ② **AI 촬영 방해 금지·중복 방지** — `ShutterAutoSave.shouldStart()` 가 토글 OFF·`GlassesCamera.isBusy()`(AI 사진 질문/자동 수신 중)·`GlassesWifiImporter.isBusy()`·앱 촬영 직후 3초(`SUPPRESS_AFTER_CAPTURE_MS`, 기존 쿨다운 1.1초 포함)·중복 0x73 창 5초(`DEBOUNCE_MS`)를 거르고, v1.0.13 의 `FreshGattState`·`CaptureRetry` 연속 촬영 복구는 그대로 둡니다. ③ **설정 토글** — 설정 → 편의 기능에 **`물리 버튼 자동 저장 (사진 바로 폰에)`** 스위치(기본 켜짐, `Prefs.shutterAutoSave`)와 최근 비-배터리 0x73·0x41 진단 표시. ④ **저장 결과 표시** — 토스트·상태 줄에 `📷 물리 버튼 사진 저장: AVAI_….jpg · 432KB · 3240×2448 · 재압축 없음 (원본급)` 처럼 **파일명·KB·해상도·재압축 없음·화질 등급(원본급/중간 화질/썸네일급)** 을 보여 주며, 0x73 이 아예 안 오는 경우를 대비해 `GlassesBle.recentNotifySummary()` 가 최근 비-배터리 0x73 종류·길이·시각과 최근 0x41 보고를 남깁니다. ⑤ **말로 "사진 찍어 줘" 저장** — 대화 중에 **"사진 찍어 줘"·"사진 찍어"·"사진 한 장 찍어"·"한 장 찍어 줘"·"찰칵"**이라고 말하면(`VoicePhotoSave.isSimplePhotoSaveCommand`, 오탐 방지: "사진이 뭐야"·"이거 뭐야"·"찍어서 알려줘" 는 기존 AI 사진 질문 `look_and_answer` 유지) `LiveSessionService.startVoicePhotoSave()` 가 v1.0.13 촬영 흐름(`GlassesCamera.capture`: `FreshGattState`·`CaptureRetry`·쿨다운)으로 1장 찍어 **재압축 없이** `Pictures/AirVoiceAI` 에 저장하고, 그 차례의 모델 응답(엉뚱한 해설)은 저장이 끝날 때까지 버린 뒤 **"사진 찍어서 저장했어요 (XXXKB, W×H)"** 로 상태 줄·대화 로그·음성으로만 짧게 알립니다(Gemini `take_photo` 도구도 함께 등록, 촬영 중에는 물리 버튼 자동 저장과 같은 `BUSY`·쿨다운 가드 공유). |
| **📸 1장 촬영 복구 — 매 촬영 새 GATT 연결 · 재시도 최대 2회(셔터 2번) (1.0.13)** | 실기기 v1.0.12에서 연속 촬영 답변은 성공했지만 `020101FFFF` 로 실패한 1·2차 시도에서도 안경이 셔터를 눌러 **한 번 물을 때마다 사진이 3장씩 찍히는** 부작용이 확인됐습니다. ① **촬영이 끝난 연결은 다시 쓰지 않는다** — `GlassesCamera.FreshGattState` 가 직전 촬영을 마친 연결을 표시(`markCaptured`)해, 다음 촬영은 `link()` 직전에 `ble.closeGatt()`(disconnect+close·`QUALITY_STATE` 리셋) → **650ms(`FRESH_GATT_SETTLE_MS`) 안정화** → 새 GATT 연결(알림 재설정·화질 명령 다시 보냄)로 시작합니다. v1.0.11·v1.0.12에서 첫 촬영이 한 방에 성공하던 그 깨끗한 연결입니다. 연결은 촬영 사이에 유지되므로 배터리 표시·상태 줄은 그대로입니다. ② **같은 연결 헛재시도 제거, 재시도 최대 1회(총 2회 시도)** — `CaptureRetry`: 1차에서 `020101FFFF` 가 확정되면 1.5초 같은 연결 재촬영 없이 **바로 `closeGatt` + 재연결 + 650ms 안정화 → 2차 촬영 1회**, 또 실패하면 `안경이 사진을 찍지 못했습니다(총 2회 시도, 재시도 1회)` 오류로 멈춥니다(셔터는 최대 2번). ③ 유지 — `ReadyWait` 600ms 유예, `TransferFailure`, `CAPTURE_COOLDOWN_MS` 1,100ms, `volatile gatt` + `g != gatt` 가드, v1.0.11 의 사진 인식(REST 폴백·`turnComplete:true`)·한글 발음 표기. ④ `GlassesCameraRetryTest` 37개로 갱신(새 정책), `versionCode 64` / `versionName "1.0.13"`. |
| **📸 연속 촬영 복구 — 0x41 `020101FFFF` 감지 · 자동 재촬영·GATT 재연결 (1.0.12)** | 실기기 v1.0.11에서 첫 사진 질문은 성공했지만 이어진 두 번째 촬영이 `안경이 사진을 보내지 않았습니다 ... (73준비=X, 버스트=X, 폴백=X, 41보고=020101FFFF, 빈세션=21)`로 실패했습니다. 안경이 0x41 카메라 상태 보고 `02 01 01 FF FF`(촬영 실패/바쁨)를 보내며 사진을 찍지 않은 경우입니다. ① **촬영 실패 보고 감지** — `HeyCyanProtocol.isPhotoCaptureFailedReport()`·`Frame.isPhotoCaptureFailed()`로 `020101FFFF`를 판별하고, `GlassesCamera.ReadyWait`가 이 보고를 받으면 12초 빈 세션 대기 대신 **짧은 유예(600ms)**만 더 살펴 `CAPTURE_FAILED`로 넘깁니다(유예 안에 0x73 준비·사진 조각이 오면 정상 진행). `download()` 도중 늦게 오는 `020101FFFF`도 아직 사진 데이터가 없으면 `TransferFailure`로 잡아 즉시 재시도로 넘깁니다. ② **자동 복구 재시도(최대 2회, 총 3회 시도)** — `CaptureRetry`: 1차 실패 → **1,500ms 뒤 같은 연결에서 2차 촬영** → 2차도 실패 → **`GlassesBle.closeGatt()`로 GATT 를 disconnect()+close() 완전히 끊고 `QUALITY_STATE` 리셋 뒤 다시 연결(`ensureConnected`) → 650ms 안정화 → 3차 촬영**. 3차까지 실패하면 `총 3회 시도, 재시도 2회`와 기존 진단 요약을 담은 오류를 보여 줍니다. 재연결 중 예전 GATT 의 늦은 콜백은 `g != gatt` 가드로 무시하고 `gatt` 를 volatile 로 둡니다. ③ **연속 촬영 쿨다운** — 이전 촬영 종료 시각을 기록해 직후 재촬영 요청에는 최소 **1,100ms**(`CAPTURE_COOLDOWN_MS`)를 기다린 뒤 촬영합니다. ④ `GlassesCameraRetryTest` 34개 추가, `versionCode 63` / `versionName "1.0.12"`. |
| **📸 사진 인식 수정 · 📡 안경 실시간 화면 제거 · 🗣 한글 발음 표기 (1.0.11)** | ① **사진 인식 수정** — `GeminiLiveClient.sendImage()` 가 `realtimeInput.video`(사진)와 `realtimeInput.text`(질문)를 따로 두 번 보내 서버가 첫 질문을 놓치던 것을, Gemini Live API 규격대로 **`clientContent` 한 차례**(`turns:[{role:user, parts:[inlineData(image/jpeg), text(질문)]}]`, `turnComplete:true`)로 보내 즉시 답하게 했습니다. ② **무응답 6초 폴백** — `PhotoLiveHandoff` 가 사진을 넣은 뒤 **6초 응답 대기 워치독**(`DEFAULT_RESPONSE_TIMEOUT_MS`)을 걸어, 그 안에 Live 첫 응답(자막·오디오)이 시작되지 않으면 **이미 찍어 둔 사진 그대로 REST**(`GeminiPhotoAsk.askRest`)로 자동 폴백해 답합니다. 응답이 시작되면 워치독을 끄고 보류 사진을 버려 중복 답을 막습니다. 대화 중 `look_and_answer` 로 찍은 사진에도 같은 6초 워치독을 세웠습니다. ③ **📡 안경 실시간 화면 제거(발열)** — 메인 화면 **[📡 안경 실시간 화면]** 버튼·인라인 영상 카드(SurfaceView)·음성 도구 `toggle_glasses_live`·프롬프트 안내를 지우고, `GlassesLivePreview`·`GlassesLivePreviewActivity`·`GlassesLiveController`·`GlassesRtspPlayer`·`LivePreviewProtocol`·`activity_glasses_live.xml`·매니페스트 항목·관련 문자열을 통째로 제거했습니다(1.8초 프레임 전송·RTSP 경로 없음). **유지**: 음성 대화·대면 통역·이어폰 동시통역·동영상 소리 번역·안경 사진 1장 찍어 묻기·안경 Wi-Fi 사진 가져오기·회의 녹음·주변/길 안내·무료/유료 API 전환·잡음 메타 문구 차단. ④ **통역 화면 한글 발음 표기** — 외국어 번역문 아래에 **`발음: 웨어 이즈 더 레스트룸?`** 처럼 한글 발음을 보여 줍니다(`PronunciationHint`·`PronunciationAsk`·`PronunciationHints`, `InterpreterActivity`·메인 화면 대화 카드). 기존 사진 질문과 같은 API 키·모델로 **글 질문만 비동기 REST 호출**(`GeminiPhotoAsk.askText`)하며, 문장 끝에서만 350ms debounce 로 묻고, **한국어 문장에는 호출하지 않으며**, 같은 문장은 캐시로 한 번만 묻습니다. 실패·오프라인·한도 초과는 조용히 생략하고, **발음은 화면 글자로만 표시하며 소리로 읽지 않습니다**. `versionCode 62` / `versionName "1.0.11"` — 단위 시험 전체 659개 통과, lintDebug 오류 0건. |
| **🔇 잡음 오독(메타 문구) 수정 (1.0.10)** | 동영상 소리 번역·이어폰 동시통역에서 짧은 잡음·감탄사(`un`, `Ja.`)나 실제 대사(`Thank you, auntie.`)까지 `AI: 아무 말도 하지 않습니다.` 라고 출력되던 문제를 고쳤습니다. ① **프롬프트 교정** — `preset_prompt_simultaneous`·`preset_prompt_playback`·`InterpLanguage.simultaneousRule()` 에서 모델이 그대로 읽어 버리던 `"아무 말도 하지 않고 조용히 넘긴다"` 같은 지시를 없애고, 번역할 내용이 없으면 **아무것도 출력하지 않는다(완전 무음)** 로 바꿨습니다. `"말을 하지 않습니다"`, `"번역할 내용이 없습니다"`, `"조용히 넘어갑니다"`, `"침묵"` 같은 메타·설명 문장은 소리로도 자막으로도 절대 출력 금지, `un`·`uh`·`ah`·`eh` 같은 한 음절 추임새·숨소리·잡음은 무시, `"Thank you, auntie."`·`"気持ちいい"` 같은 분명한 외국어 대사는 짧아도 번역하도록 명시했습니다. ② **앱 이중 차단** — `MetaReplyFilter`(메타 문구 판별) + `MetaReplyGuard`(조각으로 오는 자막·오디오를 판단될 때까지 잠시 보류) 를 추가해, 이어폰 동시통역·동영상 소리 번역에서만 모델 출력 전체가 메타/침묵 문구로 확정되면 화면 자막·노트·통역문·오디오를 통째로 버립니다. 정상 번역은 그대로 통과하고 대면 통역·일반 대화 모드에는 적용하지 않습니다. ③ 잡음 입력 억제는 서버 VAD(말 끝 감지)가 무음 조각을 필요로 해 캡처 파이프라인을 바꾸지 않았습니다. 단위 시험 13개 추가(전체 725개 통과), `lintDebug` 오류 0건 · `assembleDebug` 성공 · `versionCode 61` / `versionName "1.0.10"`. |
| **🎧 이어폰 동영상 번역 수정 · 번역 멈춤 방지 (1.0.9)** | 이어폰을 끼고 동영상을 볼 때 번역이 무음이 되고 `앱 소리가 안 잡혀요`가 뜨던 문제와, 번역되다가 화면 속 말이 다른 단어·화제로 넘어가면 번역이 멈추던 문제를 고쳤습니다. ① **동영상 번역 출력을 시스템 기본 미디어 출력으로** — `AudioEngine.startOutputOnly()` 가 `USAGE_VOICE_COMMUNICATION`(통화) 트랙을 만들고 `setPreferredDevice(블루투스 이어폰)` 로 고정하던 것을, `USAGE_MEDIA` + `CONTENT_TYPE_SPEECH` 트랙 하나만 `setPreferredDevice(null)`(시스템 기본 미디어 출력)로 열도록 분리(`outputOnlyMediaMode`)했습니다. 이어폰을 끼면 동영상 소리와 번역 음성이 같은 A2DP/유선 이어폰으로 믹싱되고, 안 끼면 폰 스피커로 나갑니다. 진입 시 남은 통화 모드·SCO 를 `MODE_NORMAL` 로 안전하게 풀고(`AudioRouter` 도 재생 중에는 SCO/통화 모드를 잡지 않게 차단), 일반 대화·대면 통역·이어폰 동시통역(`start()` 경로)의 `commTrack`·`mediaTrack(PREFER_SPEAKER)` 동작은 그대로 두었습니다. 경로 문구도 `📺 동영상 번역 → 이어폰/안경/폰 스피커 (미디어 혼합)`. ② **이어폰 캡처 무음 대비** — `PlaybackCaptureEngine` 이 16kHz 모노로 열렸는데도 완전 0(peak 0)만 약 3초 이어지면 **48kHz 스테레오 → 44.1kHz 스테레오로 한 번 자동 재시도**합니다. 약 1초마다 캡처 형식·peak·오디오 모드를 상태 줄 끝에 **`[캡처 48kHz/2ch · peak 0 · normal]`** 처럼 표시해 무음이 또 나오면 스크린샷 한 장으로 원인을 확정할 수 있습니다. ③ **연속 대사에서 번역이 멈추지 않게** — 동영상 소리 번역 세션은 `silenceDurationMs 400ms` · `END_SENSITIVITY_LOW` · **`activityHandling: NO_INTERRUPTION`** VAD 로 연결해(새 대사가 들어와도 모델 번역을 끊지 않음), 프롬프트에 "화제·단어·장면이 바뀌어도 번역을 멈추지 말고 새 외국어 대사는 처음부터 다시 이어서 통역" 규칙을 보강했습니다. 또 **번역 워치독**이 동영상 소리는 잡히는데(유효 RMS) 13초 넘게 모델 번역(음성·자막)이 없으면 MediaProjection·캡처·출력은 그대로 둔 채 **Gemini Live 소켓만 재연결**합니다(20초 쿨다운, 최대 4회, 캡처 무음일 때는 재연결 안 함, 재연결도 서버가 거부하면 activityHandling → VAD → 도구 순으로 떼고 재시도). 단위 시험 11개 추가(전체 712개 통과), `lintDebug` 오류 0건 · `assembleDebug` 성공 · `versionCode 60` / `versionName "1.0.9"`. |
| **🔧 동영상 소리 번역 화면 공유 오류 수정 (1.0.8)** | v1.0.7 에서 **[📺 동영상 소리 번역]** 을 실행하면 `ForegroundServiceDidNotStartInTimeException`(앱 강제 종료) 또는 `playback_permission_denied` 가 나던 문제를 고쳤습니다. ① **Android 14+ 필수 순서로 교정** — `startPlaybackSession()` 이 MediaProjection 동의 결과를 받으면 **`startForeground(..., FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)` 를 먼저** 부르고, 그다음에 `MediaProjectionManager.getMediaProjection(resultCode, data)` 를 부릅니다(v1.0.7 은 반대 순서라 `SecurityException` 이 나 포그라운드를 한 번도 못 잡은 채 서비스가 끝나 앱이 죽었습니다). ② **startForegroundService() 계약 보장** — 시작 실패(미지원 버전·API 키 없음·동의 취소·getMediaProjection 예외·startForeground 실패) 어느 경로로 끝나도 `abortPlaybackStart()` 가 가벼운 알림으로 `startForeground()` 를 한 번 채운 뒤 `stopForeground + stopSelf` 로 내려 `ForegroundServiceDidNotStartInTimeException` 을 막습니다. Activity 쪽(`VideoTranslateUi.canStart()`)에서도 지원 버전·동의 결과·API 키·RECORD_AUDIO 를 먼저 검사해 시작할 수 없으면 `startForegroundService()` 자체를 부르지 않습니다. ③ **원인별 오류 문구** — 실패 시 `화면 공유 준비(포그라운드 서비스)에 실패했습니다: <원인>` / `화면 공유를 시작하지 못했습니다: <원인>` 처럼 짧은 예외 메시지를 보여 주고, `playback_permission_denied` 는 사용자가 실제로 취소했을 때만 씁니다. ④ **콜백 등록 순서** — `MediaProjection.Callback` 을 얻자마자(캡처 시작 전) 등록합니다. 단위 시험 6개 추가(전체 701개 통과), `lintDebug` 오류 0건 · `assembleDebug` 성공 · `versionCode 59` / `versionName "1.0.8"`. |
| **📺 동영상 소리 실시간 번역 (1.0.7)** | 유튜브·모르페·웹 동영상의 **다른 앱 재생 소리**를 내부 오디오로 캡처해 실시간 한국어로 통역하고 이어폰(또는 폰 스피커)으로 들려줍니다. ① **내부 오디오 캡처(독립 모듈)** — 메인 화면·통역 화면의 **[📺 동영상 소리 번역]** 버튼 → 안내 창(유튜브·모르페·웹 동영상 지원 / **넷플릭스·디즈니+ 등 DRM 앱은 안드로이드 정책상 무음 차단** / 볼륨 안내) → 시스템 **MediaProjection(화면 공유)** 동의 → `PlaybackCaptureEngine` 이 `AudioPlaybackCaptureConfiguration`(USAGE_MEDIA·USAGE_GAME·USAGE_UNKNOWN)으로 `AudioRecord` 를 열어 16kHz 모노 PCM16(40ms 조각)으로 받습니다(기기가 16k 모노를 못 열면 48k·44.1k 스테레오로 열어 `toMono16k` 로 변환하는 폴백). ② **자기 소리 루프 방지** — `excludeUid(Process.myUid())` 로 우리 앱이 이어폰으로 내보내는 한국어 번역 음성이 다시 캡처되지 않습니다(에코·무한 반복 방지). ③ **Android 10+ · Android 14/15 안전 분리** — `PlaybackCapture.isSupported()`로 API 29 미만은 안내 후 중단합니다. `AndroidManifest.xml` 에 `FOREGROUND_SERVICE_MEDIA_PROJECTION` 권한과 `LiveSessionService` 의 `foregroundServiceType="microphone|mediaProjection"` 을 선언하되, 평소 대화는 `foregroundServiceType(false, ...)` → **microphone 형식만** 넘기고(토큰 없이 mediaProjection 을 넘기면 14+ 에서 SecurityException), 동영상 소리 번역일 때만 동의 토큰을 얻은 뒤 `mediaProjection` 형식으로 `startForeground` 합니다. ④ **동시통역 파이프라인 재사용** — 1.0.6 의 저지연 VAD(`lowLatencyVad=true`, `silenceDurationMs: 250`), 동시통역 프롬프트(`preset_prompt_playback` + `preset_prompt_simultaneous` + `InterpLanguage.simultaneousRule()`), **내 귀 출력 고정(`outputRouteFor(...) = OUTPUT_COMM`, `routeForCounterpart=false`)** 을 그대로 씁니다. 마이크는 **아예 열지 않고**(`AudioEngine.startOutputOnly()` — `usesMicInput(playbackMode)=false`), 에코 잠금 없이(`uplinkMuteApplies(playbackMode)=false`) 캡처 소리를 계속 보냅니다. 동영상 대사로 모드가 바뀌지 않게 음성 명령 도구는 끕니다(`toolsForSession`). 번역 음성은 연결된 **블루투스 이어폰 · 유선 이어폰 · 안경 · 폰 스피커** 순으로 재생됩니다. ⑤ **유튜브를 멈추지 않음** — 재생 모드에서는 오디오 초점(`AUDIOFOCUS_GAIN_TRANSIENT`)을 요청하지 않아(`guard.setSessionActive(false)`) 유튜브·모르페가 일시정지되지 않습니다. 원본 소리와 번역 음성이 함께 들리고, 볼륨 버튼으로 조절합니다. ⑥ **백그라운드 + 알림 중지** — 홈/유튜브로 이동해도 포그라운드 서비스로 계속 동작하며, 알림창에 **[■ 번역 중지]** 액션(`PendingIntent` → `ACTION_STOP`)이 있어 전체화면에서도 한 번에 멈춥니다. ⑦ **무음/캡처 상태 감지** — 캡처 조각 RMS 를 재서 **5초 이상 완전 무음**이면(SilenceTracker) `"앱 소리가 안 잡혀요 (재생 확인 / DRM 차단 앱 가능)"` 를 화면 상태 줄·알림·통역 화면에 띄우고, 소리가 돌아오면 원래 문구로 되돌립니다. ⑧ **시스템 중지 처리** — 알림/설정에서 화면 공유를 끄면 `MediaProjection.Callback.onStop()` 이 세션을 정리합니다. 단위 시험 24개 추가(전체 695개 통과), `lintDebug` 오류 0건 · `assembleDebug` 성공 · `versionCode 58` / `versionName "1.0.7"`. |
| **🎧 이어폰 동시통역(듣기 전용) (1.0.6)** | 상대가 말하면 문장이 끝나기를 기다리지 않고 **짧은 절(2~4단어) 단위로 한국어 번역을 이어폰으로 바로** 들려주는 동시통역 모드입니다. ① **켜고 끄기** — 메인 화면의 **[🎧 이어폰 동시통역]** 버튼(또는 통역 화면 아래 같은 버튼)을 한 번 누르면 켜지고(통역 모드로 전환·통역 화면 열림), 다시 누르면 기존 대면 양방향 통역으로 돌아갑니다(`Prefs.interpSimultaneous`). ② **저지연 말 끝 감지(VAD)** — `GeminiLiveClient` 에 `lowLatencyVad` 생성자 옵션을 추가해 **동시통역 세션일 때만** `setup.realtimeInputConfig.automaticActivityDetection`(`startOfSpeechSensitivity: START_SENSITIVITY_HIGH`, `endOfSpeechSensitivity: END_SENSITIVITY_HIGH`, `prefixPaddingMs: 100`, `silenceDurationMs: 250`)을 보냅니다. 자유 대화·기존 대면 통역·운전 모드는 이 필드를 보내지 않습니다. setup 단계에서 이 필드가 거부되면 `retryWithSafeSetup()` 이 VAD 설정을 먼저 떼고(그래도 오류면 도구를 떼고) 안전한 기본 setup 으로 다시 연결합니다. ③ **동시통역 전용 프롬프트** — `preset_prompt_simultaneous` + `InterpLanguage.simultaneousRule(code)`: 2~4단어·짧은 절 단위로 즉시 이어서 자연스러운 한국어로 통역, 인사·설명·부연·추임새·원문 따라 읽기·사족 없이 오직 한국어 번역 음성만, 이미 한국어가 들리면 아무 말도 하지 않고 조용히 넘김. 상대 언어 선택(자동/영어/일본어/중국어/스페인어/베트남어)과 연동합니다. ④ **출력은 항상 내 귀** — 언어 감지로 폰 스피커(상대용)로 바꾸지 않고(`routeForCounterpart=false`, `OUTPUT_COMM`) 폰 스피커 강제도 쓰지 않습니다. ⑤ **이어폰 연결 시 풀듀플렉스 상시 수신** — `SimulInterp` 판단 규칙으로 입력이 **블루투스 이어폰 또는 유선/USB-C 이어폰**이면 모델이 말하는 중(`modelSpeaking`)·잔향 꼬리(`echoTail` 1.1초)에도 마이크를 계속 엽니다. 이어폰이 없거나 W630T·AG66 같은 오픈이어 AI 안경이면 기존 에코 방지 잠금을 유지하고 통역 화면 경로 칩에 **"🎧 이어폰 연결 시 완전 동시수신"** 안내를 띄웁니다. ⑥ **유선 이어폰 라우팅** — `AudioEngine.findWiredOutputDevice()` 가 `TYPE_WIRED_HEADSET`·`TYPE_WIRED_HEADPHONES`·`TYPE_USB_HEADSET` 을 찾아, 블루투스 이어폰이 없을 때 내 귀(통화) 트랙을 유선 이어폰으로 보냅니다(`PREFER_WIRED`). ⑦ **실시간 자막** — 통역 화면에 원문(`sourceText`)과 한국어 동시통역(`bigText`)이 계속 갱신되고, 새 말이 들어오는 동안에도 직전 한국어 번역을 유지합니다. 현실적 한계: 어순 차이로 약 0.5~1초 지연 가능, 250ms 무음으로 말 끝을 자르므로 긴 호흡은 짧게 나뉠 수 있음, 완전 동시수신은 귀를 막는 이어폰일 때만. 단위 시험 17개 추가(전체 671개 통과), `lintDebug` 오류 0건 · `assembleDebug` 성공 · `versionCode 57` / `versionName "1.0.6"`. |
| **🎙️ 회의 녹음 · AI 회의록 (1.0.3)** | v1.1.0(`8efca9c`)을 되돌려 v1.0.2(`407ea2b`) 위에 **독립 모듈**로 회의 녹음·회의록을 더했습니다(v1.1.0의 알림·캘린더·일반 오디오 안경 코드는 들어가지 않았습니다). ① **회의 녹음** — 메인 화면 **[🎙️ 회의 녹음 · 회의록]** → `MeetingActivity`. `MeetingRecordService`(마이크 포그라운드 서비스, `FOREGROUND_SERVICE_TYPE_MICROPHONE`)가 화면이 꺼져도 `MediaRecorder` AAC(`.m4a`, MPEG-4)로 녹음하고, 알림창에 경과 시간(`경과 00:12`)과 **[⏸ 일시정지/▶ 계속] · [⏹ 녹음 중지]** 버튼을 1초마다 갱신합니다. 파일은 앱 내부 저장소 `files/meetings/audio/<id>.m4a`, 날짜·시간별 메타데이터와 회의록은 `files/meetings/meetings.json`(`MeetingStore`·`MeetingRecord`)에 저장합니다. 일시정지 중 시간을 뺀 정확한 길이는 `RecordingState` 가 계산하며, 목록에서 [▶ 재생]·상세 화면 재생, 삭제가 됩니다. ② **AI 회의록 정리** — 녹음이 끝나면 자동으로(`MeetingSummaryRunner`) 또는 목록·상세의 **[📝 회의록 정리]** 로 앱에 저장된 Gemini API 키를 써서 `MeetingMinutesClient` 가 녹음 오디오를 **Gemini Files API(resumable upload)** 로 올리고 `gemini-2.5-flash` → `gemini-2.0-flash` → `gemini-flash-latest` 순서로 `generateContent` 에 넣어 **① 핵심 요약 · ② 주요 결정 사항 · ③ 할 일(Action Items) · ④ 전체 내용 정리** 를 한국어 JSON 으로 받아 `MeetingMinutes` 로 파싱·저장합니다(업로드 파일은 정리 후 삭제, 긴 녹음도 파일 업로드라 길이 제한 없음). ③ **보기·내보내기** — `MeetingDetailActivity` 에서 읽기 쉽게 보여 주고 **[📋 복사] · [📤 공유] · [💾 파일 저장]**(`Downloads/에어보이스AI/*.txt`)을 지원합니다. ④ **단위 시험 44개 추가** — `MeetingMinutesModelTest` 14 · `MeetingMinutesClientTest` 14 · `MeetingSummaryRunnerTest` 5 · `MeetingServiceTest` 4 · `MeetingUiTest` 7(전체 580개 통과). |
| **🧹 메인 화면 '폰 카메라 실시간' 카드 제거 · 🔋 안경 배터리 잔량 표시 (1.0.2)** | 성식 님 요청으로 ① **메인 화면 정리** — `activity_main.xml` 에서 `phoneCameraCard`(폰 카메라 미리보기·상태 글·켜기 버튼)를 통째로 제거해 메인 화면에 '폰 카메라 실시간' 카드가 전혀 보이지 않습니다. `MainActivity` 의 폰 카메라 코드는 뷰가 없어도 안전하도록 null-safe 로 두었고(뷰 id 4개가 리소스에서 제거됨), 음성 명령 `toggle_phone_camera`(대화 중 "폰 카메라 켜줘")와 도구 선언은 그대로 유지합니다. ② **안경 배터리 잔량·충전 표시** — `HeyCyanProtocol` 에 `0x73` type `0x05` 배터리 알림 파서(`payload[1]`=잔량 0~100, `payload[2]`=충전 여부 `!= 0`, 범위 밖 무시), 벤더 SDK `syncBattery` 와 같은 `0x42` 배터리 조회 요청/응답 파서, 방어적 `0x41` type `03` 파서를 추가하고, `GlassesBle` 이 연결 직후·60초마다 `0x42 {00,00}` 로 배터리를 묻고 표준 BLE Battery Service(`0x180F`/`0x2A19`) 읽기·알림(notify)도 구독합니다. `GlassesBle.Listener.onGlassesBattery(percent, charging)` 콜백과 `lastBatteryPercent`·`lastBatteryCharging` 캐시를 두고 연결이 끊기면 비웁니다. `MainActivity` 가 `GlassesBle.Listener` 로 메인 화면 상태 카드의 `glassesBatteryText` 에 **`🔋 85%`**(충전 중이면 **`⚡ 85%`**)를 바로 표시하고 연결 해제 시 숨깁니다. ③ **단위 시험** — `GlassesBatteryTest` 11개(0x73 type 5 파싱·충전 true/false·범위 밖 무시·다른 알림/카메라 프레임 제외·0x42 요청/응답·0x41 type 3·조각 나뉜 알림·캐시/콜백·표준 Battery Service·연결 해제 초기화)와 `GlassesLiveMainTest` 3개(폰 카메라 카드 제거, 배터리 `🔋 85%`/`⚡ 85%` 표시·연결 해제 숨김, Ble 알림→메인 화면 즉시 반영)를 추가했습니다(단위 시험 536개·`lintDebug` 오류 0건). |
| **🎙️ 자유 모드 전환 시 안경 실시간 영상 자동 종료 (1.0.1)** | 성식 님 보고: 안경 실시간 화면 + 라이브 대화를 쓰다가 "자유 모드로 바꿔줘"라고 말하면 AI가 말로는 자유 모드라고 답하면서도 메인 화면의 안경 실시간 영상(Wi-Fi RTSP)이 꺼지지 않고 계속 돌아 안경에 열이 났습니다. ① **`LiveSessionService.applyPreset()`** — 음성 명령으로 자유 대화(`switch_mode(mode="free")`, `applyPreset(0, true)`)로 전환할 때 `requestGlassesLive(false)`를 함께 호출해 메인 화면의 `안경 실시간 화면`(RTSP·Wi-Fi AP)이 자동으로 꺼지고 순수 음성 자유 대화만 남습니다. `applyPreset`에는 early-return이 없어 지금 preset이 이미 `0`(자유 대화)인 상태에서 다시 "자유 모드로 바꿔줘"라고 말해도 반드시 실행됩니다. 세션 시작(`ACTION_START`/`startSession`)은 `applyPreset`을 타지 않으므로 영상이 바로 꺼지는 충돌이 없습니다. ② **`strings.xml` `prompt_voice_commands`** — `"자유 대화로"·"자유 모드로"·"자유 모드로 바꿔줘"·"일반 모드로"·"일반 대화로"·"기본 모드로"` → `switch_mode(mode="free")` 예시를 보강하고, 이 명령을 부르면 안경 실시간 화면(라이브 영상·RTSP)도 함께 자동으로 꺼진다는 점과 `"실시간 화면 꺼줘"`는 `toggle_glasses_live(on=false)`로 영상만 끈다는 점을 명시했습니다. ③ **`GlassesLiveMainTest` 5개 추가** — 이미 preset 0일 때 `switch_mode(free)` → `onGlassesLiveRequested(false)` 전달, 다른 모드에서 `switch_mode(free)` → 전달, 통역 모드 전환은 끄지 않음, `startGlassesLivePreview()`(버튼 클릭)와 `ACTION_START` 세션 시작은 끄기 요청을 보내지 않음(단위 시험 522개, `lintDebug` 오류 0건). |
| **📡 메인 화면 안경 실시간 화면 통합 · 음성 명령 전환 (1.0.0)** | 성식 님 요청으로 메인 화면의 2열 빠른 메뉴에서 **[📸 찍어서 물어보기]를 제거**하고 그 자리에 **[📡 안경 실시간 화면]**을 **[🗣 통역 화면]**과 나란히 배치했습니다(아래 카드의 중복 `[📡 안경 실시간 화면 (베타)]` 버튼은 정리, `main_live_preview`에서 '베타' 표기 제거). ① **메인 화면 인라인 안경 실시간 영상 카드(`glassesLiveCard`)** — 평소 `GONE`이다가 `[📡 안경 실시간 화면]`을 누르면 펼쳐지며 `SurfaceView`(`glassesLiveSurface`) · 상태 줄 · 상세 진단 · `[📸 이 장면 물어보기]` · `[🛑 영상 끄기]` · `[🔄 다시 시도]` · 라이브 대화 한 줄을 보여 줍니다. ② **공유 헬퍼 `GlassesLiveController`** — `GlassesLivePreviewActivity`에 있던 `GlassesLivePreview` 구동 · Surface 수명 연결 · 1.8초 `PixelCopy` 캡처 → 최대 640px 폭 JPEG(품질 75) → `LiveSessionService.sendGlassesFrame()` 로직을 뽑아내 `MainActivity`가 직접 제어합니다(`GlassesLivePreviewActivity`는 호환용으로 그대로 유지). ③ **라이브 대화 자동 동시 시작** — 메인에서 안경 실시간 화면을 켤 때 `LiveSessionService.isRunning()`이 false면 `startLive(false)`를 자동으로 함께 불러 라이브 대화까지 시작합니다(통역 모드여도 메인 화면을 유지). 이미 대화 중이면 세션을 끊지 않고 그대로 유지하며 준비되면 `announceGlassesStream()`을 한 번 보냅니다. ④ **영상 끄기** — `[🛑 영상 끄기]`는 안경 RTSP·Wi-Fi AP만 닫고 `LiveSessionService.clearLatestGlassesFrame()`으로 캐시 프레임을 지우며, 음성 대화 세션은 그대로 둡니다(대화만 꺼도 영상은 유지). ⑤ **음성 명령 `toggle_glasses_live(on)`** — `GeminiLiveClient` 도구 목록과 `prompt_voice_commands`에 `"실시간 화면 켜줘"·"안경 화면 켜줘"·"라이브 화면 켜줘"·"안경 실시간 켜줘"·"라이브 화면으로 바꿔줘" → toggle_glasses_live(on=true)`, `"실시간 화면 꺼줘"·"안경 화면 꺼줘"·"라이브 화면 꺼줘" → toggle_glasses_live(on=false)`를 추가하고, `"라이브 모드로"` 같은 자유 대화 모드 말은 기존 `switch_mode(mode="free")`로 유지하라고 구분했습니다. `LiveSessionService`가 `onGlassesLiveRequested(on)` 리스너로 메인 화면에 즉시 전달하고, 메인 화면이 뒤에 있으면 `launchOrNotify`로 앞으로 가져오거나 `pendingGlassesLiveRequest`를 남겨 다음 `onResume`에서 바로 반영합니다. ⑥ `MainActivity`에 `configChanges`(접기/펼치기) 추가, `GlassesLiveMainTest` 11개 추가·일부 기존 시험 갱신(단위 시험 517개, `lintDebug` 오류 0건). |
| **🔍 사진 전송 여유 확대 · BLE 신호 진단 (0.9.21)** | 0.9.20까지 실기기에서 사진 촬영이 `안경이 사진을 보내지 않았습니다` 또는 `사진 전송이 끝나지 않았습니다`로 실패하던 문제를 겨냥해 여유와 진단을 넓혔습니다. ① **`QUALITY_SETTLE_MS` 150ms → 250ms** — 화질 명령을 실제로 보낸 뒤 촬영 명령까지의 간격을 v0.9.15 안정값으로 되돌렸습니다(같은 화질이면 종전처럼 화질 명령·대기 생략). ② **`MAX_EMPTY_SESSIONS` 12 → 20** — 빈 전송 세션(`0xFD` total == 0)마다 400ms 대기하므로 약 8초 여유가 생겨, `0x73` type `0x02` 준비 알림으로 일찍 들어가도 안경이 JPEG 저장을 마칠 시간을 충분히 줍니다. ③ **`GlassesCamera.Diagnostics`** — 촬영~전송 중 받은 신호(`sawPhotoReady` 0x73 type 2, `sawBurstFlag` payload[5]==1, `sawCameraReport`·`lastCameraReportHex` 0x41 마지막 payload 앞 6바이트, `emptySessions` 빈 세션 횟수, `fallbackToNormal` 버스트→일반 폴백 여부)를 모아, 빈 세션 초과·전송 불완전 오류 문구 끝에 `(73준비=O/X, 버스트=O/X, 폴백=O/X, 41보고=020101/없음, 빈세션=20)`처럼 괄호로 붙입니다. ④ `GlassesCameraDiagnosticsTest` 13개 추가·`GlassesCameraSpeedTest` 2개 갱신(단위 시험 506개). |
| **🔧 BLE write type 복구 · 버스트 안전 폴백 (0.9.20)** | 0.9.19에서 Prism Pro의 `writeType=1`을 안드로이드 `WRITE_TYPE_DEFAULT`(상수 2)로 잘못 해석해 적용한 결과, 실기기에서 3회 중 2회 `안경이 사진을 보내지 않았습니다` 오류가 나 사진 전송이 실패했습니다. ① **`GlassesBle.write()` write type 복구** — 안드로이드 `BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE == 1`로 되돌렸습니다(`WRITE_TYPE`). `WRITE_CHUNK_MAX = 244` 캡과 단일 `writeExecutor` 직렬 실행은 유지하고, 5초 콜백 대기(`WRITE_CALLBACK_TIMEOUT_MS`) 대신 `onCharacteristicWrite`를 최대 50ms(`WRITE_CALLBACK_WAIT_MS`)만 보고 조각 사이 최소 8ms(`WRITE_MIN_INTERVAL_MS`) 간격을 둬 명령이 멈추거나 유실되지 않게 했습니다. ② **`GlassesCamera.download()` 버스트 안전 폴백** — `burstMode == true`로 시작했더라도 빈 세션(`total == 0`)이 2회 이상 나오거나 첫 조각이 오지 않아 `stall`(3초)이 나면 `BurstFallback`이 `burstMode = false`로 자동 전환해 일반 `requestWindow`(`AHEAD = 1`) 경로로 즉시 폴백합니다. ③ `GlassesCameraBurstTest`에 0.9.20 시험 8개(1개 교체) 추가, 단위 시험 493개. |
| **⚡ Prism Pro 빠른 촬영·버스트 이식 (0.9.19)** | Prism Pro(1.0.0.24) APK 분석에서 확인한 빠른 안경 사진 촬영·전송 방식을 안전 폴백과 함께 이식했습니다. ① **사진 준비 알림(`0x73` type `0x02`)으로 즉시 시작** — `HeyCyanProtocol.Frame.isPhotoReadyReport()`(payload[0] == 0x02, Prism Pro `W1/C0998m` 의 `b9 == 2`)와 `isPhotoBurstMode()`(payload[5] == 1, Prism Pro `frame[11] == 1`)를 추가하고, `GlassesCamera.ReadyWait` 는 이 알림이 오면 4초를 기다리지 않고 바로 `PHOTO_READY` → `download(burstMode)` 로 넘어갑니다. 알림이 없을 때만 기존 `PHOTO_READY_WAIT_MS = 4,000ms` 안전 폴백을 쓰고, 카메라 상태 보고(`0x41`)로는 조기 종료하지 않습니다. ② **버스트 전체 요청 `0xFD {01, FF, FF, 01, 00}`**(Prism Pro `s5.p.M(65535)`) — 버스트 플래그가 1이면 `download()` 시작 때 이 프레임을 한 번만 보내고, 조각 수신 중 추가 `requestWindow` 없이 안경이 연속 push 하는 `0xFD` 조각을 받습니다. 3초(`TRANSFER_STALL_MS`) 멈추면 기존 `Recovery` 누락 조각 재요청으로 폴백합니다. ③ **일반 순차 수신 `AHEAD` 4 → 1** — Prism Pro 처럼 조각 수신 직후 다음 1개만 요청해 W630T BLE 버퍼 넘침을 피합니다. ④ **촬영 전 화질 명령 생략** — `GlassesCamera.QualityState` 가 마지막 적용 화질을 기억해, 같은 화질이면 `photoQualityFrame` 과 `QUALITY_SETTLE_MS = 150ms` 대기를 생략하고 곧바로 `shutterFrame`(`{02, 01, 01}`)만 보냅니다(화질 변경·BLE 재연결 시에는 다시 보냄). ⑤ **BLE write 244바이트 캡** — `GlassesBle.write()` 가 최대 244바이트 조각(`WRITE_CHUNK_MAX`)으로 자릅니다(0.9.19의 `WRITE_TYPE_DEFAULT` 응답형 5초 콜백 대기는 실기기에서 3회 중 2회 사진 전송이 실패해 0.9.20에서 `WRITE_TYPE_NO_RESPONSE`·짧은 페이싱으로 복구). `GlassesBle.destroy()` 는 대화 중(`LiveSessionService.isRunning()`)이거나 앱이 앞에 보이면(`AppState.isVisible()`) BLE 연결을 끊지 않고 재활용합니다. `GlassesCameraBurstTest` 18개 추가·`GlassesCameraSpeedTest` 13개 갱신, 단위 시험 486개. |
| **🛡️ 안경 BLE 전송 타이밍 v0.9.15 완전 원복 (0.9.18)** | 0.9.17 에서도 실기기에서 `3/4 사진 받는 중... (1/6)` 뒤 `안경 연결이 끊겼습니다` 오류가 나서, `GlassesCamera` 의 안경 BLE 전송 타이밍을 안정적이었던 **v0.9.15 값으로 완전히 되돌렸습니다**. `PHOTO_READY_WAIT_MS` 800ms → **4,000ms**, `QUALITY_SETTLE_MS` 100ms → **250ms**, `TRANSFER_STALL_MS` 2.5초 → **3초**, `AHEAD` **4** 유지. `shoot()` 는 v0.9.15 처럼 사진 조각(`0xFD`)이 올 때만 조기 반환하고, 카메라 상태 보고(`0x41`)로는 4초 전에 `download()` 로 넘어가지 않습니다(보고는 로그만 남기고 계속 대기, 거절 `03` 은 즉시 예외). 0.9.16 의 `GeminiPhotoAsk` `thinkingConfig { "thinkingBudget": 0 }`(2.5 모델, HTTP 400 이면 빼고 1회 재시도)은 안경 BLE 와 무관하게 안전하므로 그대로 유지합니다. `GlassesCameraSpeedTest` 13개를 원복 기준으로 갱신, 단위 시험 468개. |
| **🩹 안경 사진 전송 끊김 긴급 수정 — BLE 조각 창 8 → 4 복구 (0.9.17)** | 0.9.16 에서 `GlassesCamera.AHEAD` 를 4 → 8 로 늘린 직후 실기기에서 `1/6조각`·`1/10조각` 처럼 첫 조각(0번)만 오고 나머지가 모두 빠지며 사진 전송이 실패했습니다. W630T 안경의 BLE 수신 버퍼가 미리 요청한 8개를 감당하지 못하는 것으로 보고 `AHEAD` 를 **4** 로 되돌렸습니다. 정지 판정 `TRANSFER_STALL_MS` 도 1.8초 → **2.5초**로 맞춰 재요청이 조금 늦어도 끝 조각을 놓치지 않게 했습니다. 0.9.16 의 속도 개선은 그대로 유지합니다 — `PHOTO_READY_WAIT_MS` 800ms · `QUALITY_SETTLE_MS` 100ms · `CAMERA_REPORT_GRACE_MS` 150ms · `ReadyWait`(사진 조각 즉시·거절 즉시·카메라 보고 150ms) · `GeminiPhotoAsk` `thinkingBudget: 0`(2.5 모델, HTTP 400 이면 1회 재시도). `GlassesCameraSpeedTest` 를 4 기준으로 갱신, 단위 시험 470개. |
| **⚡ 사진 촬영·분석 속도 개선 — 4초 헛대기 제거 · BLE 파이프라이닝 · thinkingBudget 0 (0.9.16)** | **[📸 찍어서 물어보기]** 가 Prism Pro 보다 느리던 문제를 고쳤습니다. ① 촬영 명령 뒤 아무 신호도 없는데 **4초를 통째로 기다리던 헛대기**를 없앴습니다. `PHOTO_READY_WAIT_MS` 4,000 → **800ms**, 화질 지정과 촬영 명령 사이 250 → **100ms**(`QUALITY_SETTLE_MS`)로 줄이고, 카메라 상태 보고(`0x41`)가 오면 로그만 남기고 **150ms**(`CAMERA_REPORT_GRACE_MS`)만 더 본 뒤 `download()` 로 넘어갑니다(거절 `03` 은 즉시 예외, 사진 조각 `0xFD` 는 대기 없이 바로 수신). 안경이 셔터 직후 0.5~0.8초 안에 파일을 준비하므로 늦은 경우는 `download()` 의 빈 세션 재시도(`MAX_EMPTY_SESSIONS=12`)가 이어 받습니다. ② BLE 조각 파이프라인 창 `AHEAD` 4 → **8**, 누락 조각 재요청까지의 정지 판정 `TRANSFER_STALL_MS` 3,000 → **1,800ms** 로 전송·복구를 빠르게 했습니다(v0.8.7의 재시도 12회·직접 재요청 4개·EOI 완결 사진 살리기는 그대로). ③ `GeminiPhotoAsk` 가 모델 이름에 `2.5` 가 들어가면(`gemini-2.5-flash` 등) `generationConfig` 에 `thinkingConfig: { "thinkingBudget": 0 }` 을 넣어 답하기 전 thinking 토큰을 길게 쓰지 않게 했고, API 가 `400` 을 돌려주면 `thinkingConfig` 를 빼고 같은 모델을 **1회** 다시 시도합니다. ④ `PhotoLiveHandoff` 는 점검 결과 고정 대기 시간이 없었고(안전 타임아웃 30초만 유지), **BLE 촬영이 끝난 뒤에만 Live(SCO)를 여는 순서**도 그대로입니다. `GlassesCameraSpeedTest` 15개 추가·`GeminiPhotoAskTest` 4개 추가, 단위 시험 470개. |
| **🗣️ 말로 대화 종료 보강 — "대화 종료"·"대화 끝내줘" 확실히 끝나게 (0.9.15)** | 말로 "대화 종료" / "대화 끝내줘" 해도 대화가 끝나지 않던 문제를 고쳤습니다. ① `prompt_voice_commands`·`end_session` 도구 설명에 "대화 종료"·"대화 종료해 줘"·"대화 끝" 예시와 "말로만 대답하지 말고 반드시 `end_session` 도구를 먼저 불러라" 안내를 넣었습니다 ② Gemini 가 도구를 부르지 않아도 `onInputTranscript()` 가 최근 입력 자막을 `isClearVoiceEndCommand()` 로 판단해 "대화종료"·"대화종료해"·"대화종료해줘"·"대화끝내줘"·"대화끝낼래"·"이제그만"·"대화그만" 같은 분명한 명령이면 `finishByVoice()` 를 부릅니다(질문·부정·설명 문장과 `?`, `안`·`왜`·`어떻게`·`무슨`·`뭐` 문맥은 제외, 조각난 "대화"+"종료" 도 합쳐 인정) ③ 안전 종료 대기 시간을 8초 → **4.5초**로 줄이고 `pendingEnd` 중복 실행을 막았습니다. `VoiceEndCommandTest` 13개 추가, 단위 시험 451개. |
| **🎛️ 안경 다리 터치 미디어 버튼 수정 — MediaSession PlaybackState + onMediaButtonEvent (0.9.14)** | 안경 다리 터치가 유튜브로 가거나 아무 반응이 없던 문제를 고쳤습니다. 원인은 ① `MediaSession` 에 `PlaybackState` 를 한 번도 넣지 않아 Android 미디어 버튼 라우터가 우리 세션을 건너뛴 것 ② 기본 콜백(`onPlay`/`onPause`)이 `KEYCODE_HEADSETHOOK`·`KEYCODE_MEDIA_PLAY_PAUSE` 같은 실제 블루투스 키를 처리하지 않은 것입니다. 이제 대화 중에는 `STATE_PLAYING`(`ACTION_PLAY`·`ACTION_PAUSE`·`ACTION_PLAY_PAUSE`·`ACTION_STOP`), 대기 중에는 `STATE_PAUSED`(`ACTION_PLAY`·`ACTION_PLAY_PAUSE`)로 재생 상태를 대화 시작/종료·세션 상태 변화(`onSession`·`renderRunning`)마다 갱신하고, `MediaSession.Callback.onMediaButtonEvent(Intent)` 에서 눌림(`ACTION_DOWN`, 반복 0)만 해석해 `KEYCODE_HEADSETHOOK`·`MEDIA_PLAY_PAUSE`·`MEDIA_PLAY`·`MEDIA_PAUSE`·`MEDIA_STOP` → AI 말 중이면 `bargeInNow()`, 대화 중 조용하면 `stopLive()`, 대기 중 재생 계열 키면 `startLive()` 로 보내며 `true` 를 돌려줘 유튜브로 넘기지 않습니다(`onStop()` 도 추가). `ACTION_UP`·반복 키는 동작 없이 소비만, 모르는 키는 기본 처리로 넘깁니다. `MediaSessionKeyTest` 25개 추가, 단위 시험 438개. |
| **✋ 물리 말 끊기 — 안경 다리 터치 · 화면 [✋ 말 끊기] (0.9.13)** | AI가 말하는 중에 **안경 다리(템플)를 톡 누르거나** 화면의 **[✋ 말 끊기]** 버튼을 누르면 대화 세션은 그대로 둔 채 AI 목소리만 즉시 멈추고 마이크를 바로 엽니다. `LiveSessionService.isAiCurrentlySpeaking()` 이 `modelSpeaking`·`echoTail`·실제 재생 활동(`AudioEngine.isPlaybackActive(..., 1.1초 꼬리)`)을 모두 보고, `bargeInNow()` 가 재생 큐·버퍼를 비우고 `modelSpeaking`/`echoTail`/`releaseUplink` 를 지워 **1.1초 잔향 꼬리 없이** 업링크 잠금을 풉니다. 열린 `AI:` 자막 줄과 통역 차례(`turnOpen`·`outputRouteLocked`)도 닫습니다. 안경 터치가 미디어 키(재생/일시정지)로 들어오면 AI 말 중에는 말만 끊고, AI가 조용하면 예전처럼 대화를 종료합니다. 화면 버튼은 대화 중에만 보이고 눌립니다. 상태 줄·알림에 "말씀하세요 (AI 말을 멈췄습니다)"를 잠시 보여 줍니다. `BargeInTest` 12개 추가, 단위 시험 413개. |
| **🛡️ 소음 억제 · AI 안경 자동 보호 (0.9.12)** | ① **소음 억제(`NoiseSuppressor`)** — `AudioEngine` 이 `AcousticEchoCanceler` 와 나란히, 기기에서 `NoiseSuppressor.isAvailable()` 이면 지금 `AudioRecord` 세션에 `NoiseSuppressor.create(rec.getAudioSessionId())` · `setEnabled(true)` 로 붙이고(`catch (Throwable)` 안전), 마이크를 닫거나 다시 열 때(`closeQuietly`·`stop`) `releaseNoiseSuppressor()` 로 함께 해제합니다. ② **AI 안경 자동 보호** — 설정의 풀듀플렉스("AI가 말하는 중에도 마이크 열기")를 켜 두어도, 지금 출력이 오픈이어 AI 안경(W630T·AG66·HeyCyan·EyeVue·Cyan·SmartGlasses 또는 저장해 둔 안경 이름·주소)이면 `LiveSessionService.refreshUplinkMute()` 가 `effectiveFullDuplex = Prefs.fullDuplex && !openEarGlasses` 로 모델 발화 중·재생 꼬리에 자동으로 업링크를 잠급니다(SCO 라우팅이든 A2DP 든). `MicDiagnostics.isOpenEarGlasses(...)` · `AudioEngine.bluetoothOutputLabel()` · `isGlassesBluetoothOutput(...)` 추가. Galaxy Buds·AirPods 처럼 귀를 막는 이어폰은 풀듀플렉스를 유지합니다. 단위 시험 401개. |
| **🔇 안경 블루투스 에코 완전 차단 — A2DP 안경에서도 AI 말 중 마이크 잠금 (0.9.11)** | 성식 님 보고: 안경으로 대화하면 `나: 서로의 특별한` 이 세 번 반복됨(오픈이어 안경 소리가 마이크로 그대로 들어감). **원인** — W630T 안경이 SCO 없이 A2DP 로만 연결되면 `routedToGlasses=false` 인데 `engine.isBluetoothOutputActive()=true` 라, `MicDiagnostics.isEchoRiskOutput(...)` 이 "에코 위험 출력 아님(귀에 꽂는 이어폰)"으로 판단해 `uplinkMuted=false` 로 열어 두었음. **수정** — `MicDiagnostics.uplinkMuted`/`playbackMute`(5인자, `fullDuplexOptIn` 추가)가 기본(`FULL_DUPLEX_DEFAULT=false`)으로 출력 종류(폰 스피커·안경 SCO·A2DP 오픈이어 안경·블루투스 이어폰)와 무관하게 `modelSpeaking`·`echoTail` 동안 업링크를 무조건 잠금. `LiveSessionService.refreshUplinkMute()` 가 `Prefs.fullDuplex(this)`(기본 false)를 읽어 전달. 명시적 풀듀플렉스 설정(설정 화면 스위치 "AI가 말하는 중에도 마이크 열기", 기본 꺼짐)을 켰을 때만 예전 이어폰 판정으로 연다. 단위 시험 398개(A2DP 안경 서비스 시험 포함). |
| **🔊 끊김·에코 자기 끊김·조각난 AI 자막 수정 (0.9.10)** | 성식 님 보고: "끊기고 쪼개져, 그러다가 다시 시작하고 반복하고", 화면에는 `AI: … 찾으며` → `나: 찾으며` (30초 동화를 말하는 도중 마이크가 열려 스피커 소리를 다시 먹음), 한 문장이 `AI:` 여러 줄로 쪼개짐. ① **말 중간 끊김** — `AudioEngine.DRAIN_IDLE_TIMEOUT_MS` 150 → **450ms**(`DRAIN_POLL_STEP_MS` 40ms 유지 — 인터럽트는 40ms 안에 감지). Gemini Live 가 한 차례 안에서 보내는 150~350ms 틈마다 `drain()` 이 빠져나가 `collectBurst()`(180ms)를 다시 기다리던 말 중간 멈춤 수정 ② **에코 꼬리** — `MicDiagnostics.PHONE_ECHO_TAIL_MS` 350 → **1100ms**: `AudioTrack` 버퍼가 48,000바이트(약 1.0초)라 마지막 쓰기 뒤에도 최대 1초 소리가 남는다. 350ms 에 마이크를 열면 그 소리가 마이크로 들어가 Gemini 가 자기 말을 끊고 반복함 ③ **30초 동화 버그** — `AudioEngine` 이 `commPlaying`/`mediaPlaying`(재생 스레드가 쓰거나 drain 중)과 `lastWriteAtMs`(`write()` 가 바이트를 받아들인 마지막 시각)를 추적하고 `isPlaybackActive(nowMs, PHONE_ECHO_TAIL_MS)` 로 "스피커에 소리가 남았는지"를 알림. `LiveSessionService.releaseUplink` 는 이 값이 참이면 `echoTail` 을 유지하고 **250ms 마다 다시 확인** — 30초 동화를 5~8초에 다 받아 `turnComplete` 가 먼저 와도(AudioTrack 버퍼 + `commQueue` 에 20초 넘게 소리가 남은 채) 재생이 끝나고 꼬리 시간이 지날 때까지 마이크를 잠근다 ④ **조각난 AI 자막** — `TranscriptLines` 로 한 차례 안의 AI 출력 조각을 하나의 `AI: ` 줄로 합침(`onOutputTranscript` 첫 조각만 `onOutputText`, 이어지는 조각은 `onOutputTextContinuation`). 메인 화면 대화창·자동 노트(`sessionText`) 모두 한 줄로 표시. `turnComplete`·`onInterrupted`·`나:` 발화·사진 답변에서만 줄을 닫음(통역 모드 `handleInterpreterOutput`·`LogActivity` 그대로) ⑤ 단위 시험 395개(새 14개: `AudioBufferTest` 4·`TranscriptTurnTest` 10) |
| **🔇 무음 버그 수정 — 글자만 나오고 목소리 안 나옴 (0.9.9)** | 0.9.8 에서 넣은 `AudioEngine.write()` 반환값 확인이 만든 회귀를 고쳤습니다. ① **원인** — 0.9.8 `write()` 는 `AudioTrack.write()` 가 `0` 을 돌려주면(버퍼가 찬 순간·블루투스 SCO·삼성 폰·`interruptPlayback()` 직후 등에서 흔함) 곧바로 `false` 를 돌려주었고, `startPlayer()` 는 `false` 를 받으면 `break` 로 재생 스레드(`commThread`/`mediaThread`)를 영구히 끝냈습니다. 한 번 끝나면 그 세션 내내 채팅 글자만 오가고 소리는 다시 나오지 않았습니다. ② **수정** — `writePcm()` 을 분리해 `written == 0` 이면 `WRITE_RETRY_SLEEP_MS`(10ms) 쉬며 `WRITE_RETRY_MAX`(20회)까지 다시 쓰고, 기다리는 동안 `interruptGeneration` 이 바뀌면 남은 조각을 버리고 `true`(스레드 유지), 재시도를 다 써도 0 이면 그 조각만 건너뛰고 `true` ③ `written < 0`(오류 코드)이나 예외는 경고만 남기고 `track.play()` 로 복구한 뒤 `true` ④ 재생 스레드를 끝내는 것은 `running` 이 꺼졌을 때뿐 ⑤ `createTrack()` 의 `track.play()` 와 `startOutput()` 의 스레드 시작 확인. `AudioBufferTest` 에 `writePcm` 시험 5개 추가(단위 시험 381개) |
| **🔊 AI 음성 툭툭 끊김 수정 (0.9.8)** | `실시간 대화` 에서 한 차례의 같은 AI 답변(예: `어느 날, 커다란` → `호랑이를 만난` → `영리한 토끼가` …)이 말 중간마다 툭툭 끊겨 들리던 문제를 고쳤습니다. ① **원인** — `AudioEngine.drain()` 이 비차단 `queue.poll()` 이 `null` 을 돌려주는 즉시 빠져나와 바깥 루프의 `collectBurst()`(최대 120ms)를 다시 기다리느라, 웹소켓 조각 사이의 1ms 틈도 재생이 100ms 넘게 멈춰 `AudioTrack` 이 말랐습니다. ② **짧은 틈은 이어 쓰기** — `drain()` 이 `DRAIN_POLL_STEP_MS`(40ms)씩 폴링하며 `DRAIN_IDLE_TIMEOUT_MS`(150ms) 동안 새 조각을 기다려, 150ms 안의 틈이면 조각이 오는 즉시 이어 쓰고 150ms 넘게 조용할 때만 말이 끝난 것으로 봅니다(인터럽트는 40ms 안에 알아챔). ③ **버퍼 확대** — 재생 트랙 24,000 → **48,000바이트(약 1.0초)**, 프리버퍼 9,600 → **14,400바이트(300ms)**, 시작 대기 120 → **180ms**. ④ **재생 스레드** — `Process.THREAD_PRIORITY_AUDIO` 로 올리고 `AudioTrack.write()` 반환값(부분 쓰기·오류)을 확인합니다 |
| **🧹 모델 목록 정리 (0.9.7)** | 설정 → 모델 드롭다운을 **`gemini-3.8-live`** 와 **`직접 입력`** 두 개만 남겼습니다. 예전 목록의 `gemini-live-1`·`gemini-live-2.5-flash-native-audio`·`gemini-4-live` 는 뺐습니다. 예전 기본값 `gemini-live-1` 이 저장돼 있던 폰은 한 번만 `gemini-3.8-live` 로 자동 이전하며(기존 `Prefs.LEGACY_MODEL` 마이그레이션 유지), 예전에 다른 모델을 직접 골라 두었던 경우에는 `직접 입력` 칸에 그 이름이 그대로 보이고 보존됩니다 |
| **🇰🇷 한국어 고정 · 통역 모드 오작동 수정 (0.9.6)** | 자유 대화·운전 중 잡음이나 외국어 단어가 섞여 들려도 Gemini 가 갑자기 일본어·중국어·영어로 답하던 문제와, 대화하다 끊기다 갑자기 통역 모드로 바뀌어 프로그램이 꼬이던 문제를 고쳤습니다. ① `default_prompt`·`preset_prompt_free`·`preset_prompt_drive` 에 **언어 규칙(최우선)** — 사용자가 특정 외국어 번역·문장을 직접 부탁하지 않는 한 절대 외국어로 답하지 말고 반드시 한국어로만 — 추가, 이미 저장된 AI 성격 문구에도 `Prefs` 가 `prompt_ko_lock_096` 로 **1회만** 덧붙임(직접 쓴 문구는 그대로 둠) ② `switch_mode`·`open_screen` 도구 설명을 "사용자가 직접 분명히 명령했을 때만"으로 조이고 `prompt_voice_commands` 에 잡음·외국어 이유로 `switch_mode`/`open_screen(interpreter)` 금지 문장과 `일반 모드`·`라이브 모드`·`기본 모드` → `switch_mode(mode="free")` 안내 추가 ③ `LiveSessionService` 가 최근 입력 자막(20초)에 `통역·운전·자유·일반·라이브·모드·바꿔·돌아가·켜·꺼…` 낱말이 전혀 없으면 `switch_mode`·`open_screen("interpreter")` 를 `rejected_no_user_request` 로 거부하고 세션을 다시 연결하지 않음(자막이 아직 없으면 막지 않음) ④ 모드 전환·재연결 뒤 **예전 클라이언트**의 늦은 콜백(오디오·도구 호출·연결 끊김)을 세대 번호(`GatedListener`)로 무시하고, 재시작 때 `modelSpeaking`·`echoTail`·차례·종료·자막 상태를 모두 비움 |
| **📶 5G/LTE 자동 우회 · RTSP 자동 재연결 · 실시간 화면 중 사진 질문 (0.9.5)** | 0.9.4 실기기(Galaxy Z Fold + W630T_A3E2) 스크린샷에서 영상(`4/4 실시간 영상 수신 중 (1600×1200)`, `5G`)은 잘 나왔지만 ① [📸 이 장면 물어보기] → `이 장면을 묻지 못했습니다: Gemini에 연결하지 못했습니다: timeout` ② `안경 영상이 끊어졌습니다. (RTSP 수신 오류: Software caused connection abort)` ③ 라이브 대화 중 `🎙️ 라이브 오류: 안경이 사진을 보내지 않았습니다. 안경을 착용하고 다시 시도해 주세요.` 가 났습니다. ① **5G/LTE 우회** — AP 모드 동안 `ConnectivityManager.requestNetwork(TRANSPORT_CELLULAR + NET_CAPABILITY_INTERNET)` 로 셀룰러 네트워크를 요청해 캐시하고(`CellularNetworkHelper`), `GeminiPhotoAsk`(REST)·`GeminiLiveClient`(WebSocket) 의 OkHttp 클라이언트가 그 네트워크의 `Network.getSocketFactory()` 소켓과 `Network.getAllByName()` DNS 로 나갑니다(안경 핫스팟 `WifiNetworkSpecifier` 가 앱 기본망을 가져가도 5G/LTE 로 통신하며, 집 Wi-Fi 가 켜져 있어도 마찬가지). 셀룰러가 없으면 예전처럼 기본망으로 떨어지고, 화면 정리 때 요청을 해제합니다. ② **RTSP 자동 재연결** — `Software caused connection abort`·`Connection reset`·`ECONNRESET`·`Broken pipe`·`연결이 닫혔습니다` 같은 일시적 끊김이면 안경 데이터 경로가 살아 있는 동안 같은 주소(`rtsp://192.168.31.1:8554/ch0`)로 최대 3회(500ms 간격) 자동 재연결합니다. ③ **실시간 화면 중 `look_and_answer`** — 안경 실시간 화면이 RTSP 로 영상을 보내는 중에는 BLE 정지 사진 촬영(`GlassesCamera.capture`)을 시도하지 않고(안경 카메라가 바빠 실패하며 위 오류가 되던 문제), 최신 실시간 프레임이 있으면 질문과 함께 다시 보내고 모델에 "실시간 화면으로 바로 답하라"는 도구 응답을 돌려줍니다. 라이브 안내(`announceGlassesStream`)에도 `look_and_answer` 를 부르지 말라고 알립니다 |
| **🛠️ 안경 영상 디코더 복구 · 오픈이어 안경 에코 잠금 (0.9.4)** | ① **디코더 복구** — 0.9.3 실기기(Galaxy Z Fold + W630T_A3E2)에서 `안경 영상이 끊어졌습니다. (디코더 오류: )` 처럼 원인 없는 빈 오류로 영상이 끊기던 문제를 고쳤습니다. `MediaCodec.CodecException`·`IllegalStateException`·중간 프레임 오류로 스트림 전체를 바로 끊지 않고, 화면이 살아 있으면 코덱을 비우거나(transient) `configureDecoder()` 로 새로 만들어 **다음 키프레임(SPS/PPS 포함)부터** 이어서 디코딩합니다(연속 3회·세션 12회까지). 오류 문구는 예외 이름·메시지·`CodecException` 의 `errorCode`/`recoverable`/`transient`/`diagnosticInfo` 를 함께 남겨 빈 `(디코더 오류: )` 가 다시 나오지 않습니다. 디코더 포맷은 `1600×1200` + `KEY_MAX_INPUT_SIZE=1MiB` 로 큰 키프레임이 `buffer.capacity()` 를 넘지 않게 했습니다. ② **Surface 수명** — Z 폴드를 접거나 펴거나 화면을 꺼도 액티비티를 다시 만들지 않고(`configChanges`), `surfaceDestroyed`→`surfaceCreated` 때 `GlassesLivePreview.setSurface()` 가 재생 중인 `GlassesRtspPlayer` 에 새 Surface 를 알려 죽은 Surface 로 그리지 않습니다. ③ **오픈이어 안경 에코 루프 수정** — 라이브 대화 중 W630T 오픈이어 스피커 소리가 바로 옆 안경 마이크로 들어가 Gemini 가 같은 문장(`잘 보살피면서 / 천천히 회복하시길` → `몸과 마음` → 같은 문장)을 반복하던 문제를 막기 위해, `routedToGlasses` 일 때도 모델 발화·잔향 꼬리(350ms) 동안 업링크 마이크를 잠급니다(`MicDiagnostics.isEchoRiskOutput`). 귀에 꽂는 블루투스 이어폰은 종전처럼 풀듀플렉스입니다 |
| **🎙️ 안경 실시간 화면 + Gemini 라이브 대화 (0.9.3)** | 📡 안경 실시간 화면에서 **[🎙️ 라이브 대화]** 토글을 누르면 안경 RTSP 화면을 보면서 Gemini 와 말로 대화합니다. ① 영상이 나온 뒤 버튼이 [🛑 라이브 종료] 로 바뀌고, 1.8초마다 `SurfaceView` 를 `PixelCopy` 로 캡처(이전 캡처가 끝나지 않았거나 Live 미준비면 건너뜀)해 최대 **640px 폭**(비율 유지) · **JPEG 품질 75** 로 압축, `LiveSessionService.sendGlassesFrame()` → `GeminiLiveClient.sendVideoFrame()` 으로 📷 폰 카메라와 같은 `realtimeInput.video` 경로로 보냄 ② 화면 아래 한 줄에 `🎙️ 라이브 연결 중...` → `🎙️ 라이브 대화 중 · (최신 답변)` / `듣는 중…` / 오류 표시 ③ API 키가 없으면 안내, `RECORD_AUDIO` 권한이 없으면 요청 후 허용되면 이어서 시작 ④ 라이브 전 `bindProcessToNetwork(null)` 로 기본망(5G/LTE)을 되돌려 WebSocket 이 5G/LTE 로 나가고 RTSP 소켓은 안경 핫스팟에 그대로 ⑤ `LiveSessionService` 는 `GlassesBle.destroy()`·`GlassesLivePreview.stop()` 를 부르지 않고, 이 화면에서 연 라이브 세션만 종료 ⑥ [🛑 라이브 종료] · [■ 종료] · 오류 · `onDestroy()` 에서 프레임 타이머 정지 + (이 화면에서 연) `ACTION_STOP` + `GlassesLivePreview.stop()` |
| **📡 안경 실시간 화면 RTSP 연결·진단 수정 (0.9.2)** | 0.9.1 실기기 스크린샷에서 `02 01 14 02` → 핫스팟 `W630T_B9658943A3E2` → `192.168.31.1` 연결까지 성공했는데 RTSP 시도 오류가 진단에 하나도 안 보이고 25초 Wi-Fi Direct 대기까지 겹쳐 실패했습니다. ① `GlassesRtspPlayer` — OPTIONS 실패로 중단하지 않고, `Range: npt=0.000-` 추가, SETUP 응답 Transport 검사, 핸드셰이크 3초→7초·첫 패킷 6초→8초, `RTSP DESCRIBE 404 (Not Found)`처럼 응답 이유를 그대로 표시. ② `LivePreviewProtocol.parseSdp` — live555/Allwinner SDP의 `a=control:track1` 을 `rtsp://…/ch0/track1` 로 붙이도록 수정(기존 `URI.resolve` 는 `ch0` 를 떼어 버려 `…/track1` 이 됐음), 트랙 control 이 없으면 공통 주소로 대체. ③ RTSP 후보 확장(8554 `ch0`·`live`·`stream`·`h264`·`testH264VideoStreamer`, 554 `testH264VideoStreamer`·`ch0`·`live`·`stream`·`h264`·`video`·`/`). ④ 소켓 바인딩 — `Network.getSocketFactory()`·`Network.bindSocket()` 에 더해, 사진 가져오기에서 실기기로 검증된 **`bindProcessToNetwork()`** 경로를 추가하고 재생 시작·정리 때 반드시 원복. ⑤ 안경 IP 후보를 핫스팟 대역(192.168.31.x)으로 한정하고, 붙은 직후 IPv4가 올라올 때까지 잠깐 대기. ⑥ 모든 RTSP 주소가 실패하면 **TCP 포트(80·443·554·1935·5000·8000·8080·8081·8554·8888·9000)를 600ms 병렬 검사**해 열린 포트를 진단에 남기고 열린 새 포트에서도 RTSP 경로 시도. ⑦ 시도한 모든 RTSP 주소와 정확한 오류(`ECONNREFUSED`·`ETIMEDOUT`·`RTSP DESCRIBE 404` 등)를 진단과 오류 상세에 남기고, 오류 상세를 화면 진단 **맨 위**에 두며 진단 칸을 12줄 안에서 스크롤되게 함. ⑧ 핫스팟에 붙어 안경 IP까지 확인했으면 25초 Wi-Fi Direct 폴백을 건너뜀. ⑨ 3초마다 오는 `0x73 0x0B` 온도 알림(30→44°C)은 종류별로 처음 한 번만 기록하고 반복은 생략 |
| **📡 안경 실시간 화면 AP 모드 (0.9.1)** | W630T_A3E2 실기기에서 0.9.0 의 Wi-Fi Direct(`02 01 14 01`) 피어가 25초 동안 나타나지 않아, 실시간 화면을 **AP 핫스팟 모드(`02 01 14 02`)** 로 먼저 엽니다. ① BLE `0x41` 로 `02 01 14 02` 전송 + 5초마다 `syncHeartBeat(4)` ② 안경이 `0x41` 로 알려 주는 핫스팟 이름·비밀번호(`02 01 14 <state> <ssidLen u16 LE> <pskLen u16 LE> <ssid> <psk>`, 전송 모드 형식 `02 01 04 …` 도 허용)를 받고, 알림이 없으면 벤더 규칙 이름(`<이름>_<MAC>`) + 기본 비밀번호 `123456789` 로 시도 ③ 사진 가져오기와 같은 `WifiNetworkSpecifier` + `ConnectivityManager.requestNetwork()` 로 핫스팟에 붙되 **5G/LTE 기본망은 건드리지 않고** `Network.getSocketFactory()` 로 만든 소켓만 핫스팟에 묶음 ④ 안경 IP 는 BLE `0x73 0x08` 알림 → 핫스팟 게이트웨이 → `192.168.31.1`·`192.168.43.1`·`192.168.4.1` 순서로 후보를 만들어 `rtsp://<ip>:8554/ch0` → `:554/testH264VideoStreamer` 순서로 연결 ⑤ 실패하면 `02 01 15 02`·`02 01 09` 로 AP 모드를 닫고 Wi-Fi Direct(`02 01 14 01`)로 자동 폴백 ⑥ 시작 중 받은 `0x41`·`0x73` BLE 알림 원문을 16진수로 화면 진단에 기록(최대 40개·각 48바이트까지). **[■ 종료]**·화면 닫힘 시 `02 01 15 02` + `02 01 09` + `02 01 15 01` 전송 · `NetworkCallback` 해제 · 네트워크 바인딩 원복 · P2P 그룹 제거를 반드시 합니다 |
| **📡 안경 실시간 화면 (베타) (0.9.0)** | 메인 화면 **[📡 안경 실시간 화면 (베타)]** 를 누르면 안경 카메라의 **실시간 영상**을 폰 화면에 보여 줍니다(Prism Pro 의 실시간 미리보기와 같은 HeyCyan 방식). ① BLE 로 안경 실시간 모드(`02 01 14 01`) 요청 + 5초마다 `syncHeartBeat(4)` ② 등록한 안경과 맞는 **Wi-Fi Direct** 피어에 연결 ③ 안경이 BLE 알림(`0x73 type 0x08`)으로 알려 주는 **안경 IP** 확인 ④ `rtsp://<안경IP>:8554/ch0`(폴백 `:554/testH264VideoStreamer`)을 TCP 로 받아 Android 기본 `MediaCodec` 으로 디코딩해 `SurfaceView` 에 표시. 진행 단계(`1/4`~`4/4`)와 실패 진단 문구를 보여 주고, **[■ 종료]**·화면 닫힘 시 `02 01 15 01` 전송 · 네트워크 바인딩 원복 · P2P 그룹 제거를 반드시 합니다. 영상이 나온 뒤 **[📸 이 장면 물어보기]** 로 지금 화면을 캡처해 Gemini 에게 묻습니다. 외부 디코더 라이브러리 없이 순수 자바 RTSP+RTP(H.264)+MediaCodec 으로 구현하고, Vosk 네이티브 라이브러리를 압축해 넣어 APK 를 64MiB 제한 아래(약 53.5MiB)로 줄였습니다 |
| **🎙️ 찍어서 물어보기 → 라이브 대화 이어 가기 (0.8.8)** | 대화가 꺼져(대기 중) 있을 때 **[📸 찍어서 물어보기]** 를 누르면 안경 사진을 찍은 뒤 **Gemini Live 대화를 자동으로 열어** 그 대화에 사진을 묻습니다. 답을 들은 뒤에도 말로 계속 이어서 물어볼 수 있습니다. Live 연결이 안 되면(연결 실패·끊김·시간 초과) 찍은 사진을 버리지 않고 기존처럼 Gemini REST 답변 + 안경 TTS 로 폴백합니다 |
| **🩹 사진 마지막 조각 재요청 보강 (0.8.7)** | [📸 찍어서 물어보기]에서 `사진 전송이 끝나지 않았습니다 (32/33조각)` 오류가 나던 문제를 보강했습니다. ① 전송이 3초 멈추면(`stall`) 이미 지나간 번호는 `requestWindow`가 다시 요청하지 않으므로, 못 받은 조각을 `assembler.missingIndices(4)`로 골라 `pictureRequestFrame(idx)`를 **직접 최대 4개까지 재요청**(재시도 상한 8 → 12회) ② 안경이 전송 세션을 닫았다고(`total == 0`) 알려 올 때도 일부라도 받은 상태면 `firstMissing()`을 바로 재요청 ③ 모든 재시도 뒤에도 조각이 다 안 왔어도, 받은 것만 이어 붙인 `normalizeJpeg(assemble())`이 이미 `FF D8 ... FF D9`로 닫힌 JPEG이고 `BitmapFactory`로 정상 디코딩되면(마지막 조각이 패딩뿐이던 경우 등) 오류 대신 그 사진을 그대로 사용 |
| **🧮 수학 문제 사진 오류 수정 (0.8.6)** | W630T로 수학 문제 사진을 찍어 물으면 Gemini가 자주 에러를 내던 문제를 고쳤습니다. ① `maxOutputTokens`를 800 → **4096**으로 늘려 `gemini-2.5-flash`의 thinking 토큰이 한도를 다 써 본문이 비던 문제(빈 답변·MAX_TOKENS) 해결 ② `listModels()` 결과가 기본 모델 앞에 끼어들던 순서 역전 수정 — 검증된 기본 목록(`gemini-2.5-flash` → `gemini-2.0-flash` → `gemini-flash-latest`)을 항상 앞에 두고 image·preview·exp·robotics·computer-use·tts·live·embedding·imagen·veo·aqa 모델은 제외 ③ 429/500/503이나 빈 응답이면 다음 모델로 넘어가 재시도하고, 최종 실패 메시지에 Gemini 오류 `error.message`를 함께 표시 |
| **🔊 찍어서 물어보기 답장 안경 출력 (0.8.5)** | Live 대화가 꺼진(**대기 중**) 상태에서 **[📸 찍어서 물어보기]** 답장을 읽어 줄 때 답장이 폰 스피커로 나오던 문제를 고쳤습니다. 대기 중에는 Live 대화용 `AudioRouter` 가 안경 통화(HFP/SCO) 경로를 잡고 있지 않기 때문입니다. 이제 `TtsReader` 가 발화 직전에 **임시 `AudioRouter`** 로 안경 통화 경로(`setCommunicationDevice`/SCO)를 열고, SCO 가 열릴 때까지 약 450ms 기다렸다가 안경으로 읽은 뒤 발화가 끝나면(`onDone`/`onError`/`onStop`/안전 타임아웃/`stop()`/`shutdown()`) **즉시 원복**합니다. 안경이 없으면 `USAGE_MEDIA` 로 읽어 블루투스 이어폰 또는 폰 아래쪽 스피커로 깔끔하게 나가고, Live 대화 중에는 기존 `LiveSessionService` 오디오 경로를 건드리지 않습니다 |
| **📸 사진 JPEG 패딩 보정 (0.8.4)** | [📸 찍어서 물어보기]로 안경 사진 33/33조각을 모두 받은 뒤 "받은 사진이 온전하지 않습니다"로 멈추던 문제를 고쳤습니다. 안경 펌웨어가 마지막 BLE 조각에 `0x00` 등 패딩을 붙여 보내도 첫 `FF D8`(SOI)부터 마지막 `FF D9`(EOI)까지 JPEG 본체만 잘라내(`HeyCyanProtocol.normalizeJpeg`) 정상 사진으로 처리합니다. 표식이 조금 어긋나도 Android가 디코딩할 수 있으면 살리고, 그래도 실패하면 오류 문구에 앞뒤 6바이트 hex를 남겨 실기기 진단을 돕습니다 |
| **📜 메인 화면 스크롤 (0.8.3)** | 갤럭시 Z 폴드 펼친 화면처럼 세로가 짧은 화면에서 메인 화면이 스크롤되지 않아 아래쪽 **[헤이 제니 호출 대기]** · **[실시간 대화]** · **[🛑 앱 완전 종료]** 가 잘려 보이던 문제를 고쳤습니다. 메인 화면 전체를 `NestedScrollView` 로 감싸 어떤 화면 크기에서도 맨 아래까지 스크롤됩니다. **[📶 안경 사진 가져오기]** 와 **[🗑️ 안경 비우기]** 는 가로 2열로 나란히 배치해 세로 높이를 줄였고, 안쪽 대화 로그는 자체 높이(`220dp`, 최소 `180dp`) 안에서 따로 스크롤되며 끝에 닿으면 바깥 화면 스크롤로 넘어갑니다 |
| **🧹 안경 메모리 비우기 (0.8.2)** | 메인 화면 **[🗑️ 안경 비우기]** 를 누르면 확인 창을 거쳐 안경 내부 메모리의 사진·영상을 모두 삭제합니다. 설정 → 편의 기능 → **[가져온 뒤 안경 메모리 비우기]**(기본 OFF)를 켜면 **[📶 안경 사진 가져오기]** 로 새 사진·영상을 모두 받아 갤러리에 저장하는 데 성공했을 때만 자동으로 안경을 비웁니다. 하나라도 실패하거나 취소하면 지우지 않습니다 |
| **🔧 안경 로컬 HTTP 허용 수정 (0.8.1)** | 0.8.0 에서 **[📶 안경 사진 가져오기]** 가 안경 Wi-Fi 연결 뒤 `Cleartext HTTP traffic to 192.168.4.1 not permitted` 로 멈추던 문제를 고쳤습니다. `AndroidManifest.xml` 에 `android:usesCleartextTraffic="true"` 를 넣어 안경 로컬 HTTP 서버(`192.168.4.1`·`192.168.31.1`·`192.168.43.1` 등)와 평문 HTTP로 통신합니다 |
| **📶 안경 사진 가져오기 (0.8.0)** | 메인 화면 **[📶 안경 사진 가져오기]** 를 누르면 안경의 Wi-Fi 전송 모드(핫스팟)를 켜고, 안경 다리 버튼으로 찍어 안경에 저장된 **사진·영상을 안경 Wi-Fi로 받아 폰 갤러리**(`Pictures/AirVoiceAI`, `Movies/AirVoiceAI`)에 저장합니다. 이미 가져온 파일은 건너뛰고 새 파일만 받으며, 진행 상태 표시와 **[취소]** 를 지원합니다. 끝나면 폰 인터넷을 바로 되돌립니다 |
| **🖼️ 찍은 사진 갤러리 자동 저장 (0.8.0)** | [📸 찍어서 물어보기]·음성 "찍어서 알려줘"로 안경 카메라 사진을 찍을 때 **설정 → [찍은 사진 갤러리에 저장](기본 켜짐)** 이 켜져 있으면 폰 갤러리 `Pictures/AirVoiceAI` 에 JPEG 로 자동 저장합니다 |
| Gemini Live 실시간 대화 | 개인 API 키로 직접 연결. 하루 사용 시간 제한 없음(구글 API 사용량/요금 기준). 끊기면 세션을 이어서 자동 재연결 |
| **📸 눈앞 찍어 물어보기** | 안경 카메라로 지금 눈앞을 찍어 Gemini가 설명·번역·읽기를 해 줍니다. 대화 중이면 "지금 보는 거 찍어서 알려줘"라고 말해도 됩니다 |
| 안경 마이크·스피커 | 블루투스 통화(HFP) 경로로 안경에 대고 말하고 안경으로 답을 듣기. 안경이 없으면 폰 마이크/스피커로 자동 전환 |
| 안경 상태 | BLE로 연결 확인, 표준 배터리·펌웨어 서비스가 있으면 배터리 %/펌웨어 표시 |
| 3가지 모드 | **자유 대화**(기본 비서) · **통역 (대면 양방향)** · **운전·이동**(한 문장으로 짧게) |
| **🗣 대면 양방향 통역** (0.3.0) | 상대는 안경 없이. 내가 한국어로 말하면 외국어 번역이 **폰 스피커로 크게** + **화면 큰 자막**. 상대가 외국어로 말하면 한국어 번역이 **안경 스피커(내 귀)** + 화면 자막 |
| 화면 꺼짐 유지 | 포그라운드 서비스라 폰을 주머니에 넣어도 대화가 계속됨 |
| 대화 화면 자막 | 내가 한 말과 AI 답변이 화면에 함께 표시됨 |
| 자동 노트 | 대화를 마치면 노트로 자동 저장 → 메인 화면 [기록]에서 다시 보기 |
| 알림 읽어주기 | 카카오톡·문자·텔레그램·왓츠앱·라인·밴드 알림을 TTS로 읽어 줌(안경 스피커) |
| 음성 명령 | "○○까지 길 안내해줘", "○○ 음악 틀어줘" → Gemini가 지도/음악 앱을 열어 줌 |
| **🎙️ 말로 앱 조종** (0.5.0) | "통역으로 바꿔줘"·"자유 대화로 돌아가"·"운전 모드 켜줘" → 모드가 **바로** 바뀜. "기록 보여줘"·"설정 열어줘"·"도움말" → 해당 화면. "대화 종료"·"대화 끝내줘"·"이제 그만" → 짧게 인사하고 종료 |
| **📹 폰 카메라 실시간** (0.5.0) | 메인 화면 [📹 폰 카메라 실시간]을 켜면 대화 중 1.8초에 한 장씩 폰 후면 카메라(640×480 JPEG)가 AI에게 전해지고, 작은 미리보기가 보입니다. "폰 카메라 켜줘/꺼줘"로도 됩니다. 대화가 끝나면 자동 OFF |
| **🔇 다른 앱 마이크 양보** (0.7.1) | 호출 대기 중에는 통화 모드·블루투스 SCO를 잡지 않고 일반 마이크만 씁니다. 전화·카톡 통화·피클 통화·음성인식처럼 **다른 앱이 마이크를 쓰기 시작하면 즉시 마이크를 놓고**, 끝나고 2초쯤 조용해지면 다시 듣습니다. 0.7.0에서 다른 앱 통화·음성인식이 먹통이 되던 문제의 원인 수정 |
| **🎤 대화 중 마이크 진단 · 무음 수정** (0.7.2) | 메인 화면 상태 카드에 **"대화 중 · 마이크 소리 들어오는 중"** / **"소리 없음 (음소거/마이크 확인)"** / **"마이크 잠시 멈춤"** 을 1초마다 표시합니다. 폰 경로는 통화 모드 없이 **일반 MIC** 로 열고, 오디오 초점만 잃었다고 마이크를 잠그지 않으며, 무음(0)만 나오면 MIC 소스로 자동 재시도합니다 |
| **🔌 연결 실패 안내 · 단계 표시** (0.7.3) | 연결 중에는 상태 줄에 **"연결 중 (서버 접속)..." → "연결 중 (초기화 응답 대기)..."** 로 단계가 표시됩니다. 연결·setupComplete 가 **25초 안에 안 오면** 무한 "연결 중…"에 멈추지 않고 **"연결 실패 — 서버 접속 지연(25초)"** / **"연결 실패 — 초기화 응답 지연(25초)"** / **"연결 실패 — HTTP 403"** 처럼 어느 단계에서 멈췄는지·원인을 상태 줄·토스트·대화창에 보여 주고 마이크를 놓습니다. 이어폰(Buds)·스마트워치만 연결돼 있으면 안경으로 잡지 않고 **폰 스피커/마이크** 로 대화합니다 |
| **🔄 블루투스 ↔ 폰 스피커 실시간 자동 전환 (0.7.8)** | 대화·통역 중에 **블루투스 이어폰(버즈·안경)을 새로 연결하면 소리가 바로 그 블루투스로**, **연결이 끊어지면 바로 폰 아래쪽 스피커로** 자동 전환됩니다(앱을 다시 시작하지 않아도 됨). `AudioManager.registerAudioDeviceCallback` 으로 오디오 장치 변화를 실시간 감지해 `commTrack.setPreferredDevice(...)` 를 즉시 다시 적용합니다. 폰 스피커로 돌아오면 에코 잠금(업링크 음소거)이 다시 켜지고, 이어폰으로 나갈 때는 풀듀플렉스가 됩니다. 메인 화면 상태 문구(`지금: …`)도 바로 바뀝니다 |
| **📢 연결 없을 때도 폰 스피커로 (0.7.7)** | 안경도 블루투스 이어폰도 연결되지 않았을 때 일반 대화·운전·통역(내 귀) 소리가 귀에 대는 **수화기(earpiece)** 가 아니라 **폰 아래쪽 스피커**로 크게 나갑니다. 블루투스 이어폰(버즈 등)이 있으면 그 이어폰으로, 안경이 있으면 안경으로 나가는 것은 그대로입니다 |
| **✨ AI 성격 문구 정리 (0.7.7)** | 설정의 AI 성격 기본 문구에서 **"너는 강성식 님의 AI 안경 비서 제니"** 라는 개인 지정을 빼고, **"밝고 당차고 친근한 존댓말로..."** 이후의 성격·말투 설명은 그대로 둡니다. 예전 문구가 저장돼 있던 폰은 한 번만 새 기본 문구로 바뀌고, 직접 쓴 문구는 그대로 유지됩니다 |
| **🎧 일반 대화 버즈·안경 출력 (0.7.6)** | 일반 대화·운전 모드 소리가 **안경 → 블루투스 이어폰(갤럭시 버즈 등) → 폰 스피커** 순으로 나갑니다. 예전에는 이어폰을 끼고 있어도 폰 스피커로 고정돼 있었습니다. **통역 모드에서는 상대방용 외국어 번역만 폰 스피커**로 나가고 내 귀용 한국어 번역은 안경·이어폰으로 갑니다. 이어폰으로 들을 때는 폰 스피커 에코가 없어 제니가 말하는 중에도 말로 끊을 수 있습니다(풀듀플렉스) |
| **🗣 통역 상대 언어 선택 (0.7.6)** | 통역 화면 맨 위 **[상대 언어]** 드롭다운에서 **자동 감지 (기본) · 영어 · 일본어 · 중국어 · 스페인어 · 베트남어**를 고릅니다. 자동 감지에서도 **한국어가 아닌 모든 외국어(일본어·중국어·영어 등)는 무조건 한국어로만** 통역하고 영어로 번역하지 않습니다. 일본어를 고르면 일본어가 들리면 무조건 한국어로, 한국어가 들리면 무조건 일본어로만 통역합니다 |
| **🔇 폰 스피커 에코 자가-끊김 수정 (0.7.5)** | 폰 스피커로 제니 목소리가 나오는 동안 마이크 업링크를 잠가, 목소리가 마이크로 되돌아가 사용자 말 끊기로 오인되던 문제를 고쳤습니다. 자유 대화·운전·통역 모든 모드에 적용되고, 말이 끝난 뒤 잔향 350ms까지 잠근 뒤 다시 엽니다. 안경으로 대화할 때는 기존처럼 말로 끊기(풀듀플렉스)가 됩니다. `AcousticEchoCanceler`도 가능한 기기에서는 보조로 붙습니다 |
| **🔊 목소리 끊김 수정 · 기본 모델 3.8 (0.7.4)** | 제니 목소리가 뚝뚝 끊기던 문제를 고쳤습니다. 재생 버퍼를 **약 0.17초 → 약 0.5초**(24,000바이트)로 키우고, 말이 시작될 때 **최대 120ms(9,600바이트)까지 모아 한 번에 재생**하는 지터 프리버퍼를 넣었습니다. 모델 기본값은 **`gemini-3.8-live`** 로 바뀌고(예전 `gemini-live-1` 저장값은 한 번 자동 이전), 예전 모델로 25초 안에 연결이 안 되면 `gemini-3.8-live` 로 **한 번 더 자동 시도**합니다 |
| **🛑 앱 완전 종료** (0.7.1) | 메인 화면 맨 아래·포그라운드 알림의 **[🛑 앱 완전 종료]** 한 번으로 대화·호출 대기·폰 카메라를 끄고 마이크·블루투스 SCO·오디오 모드를 원래대로 돌린 뒤 앱을 완전히 닫습니다(호출 대기 설정도 OFF) |
| **🎛️ 기기별 호출어 선택** (0.7.0) | 여러 폰이 한꺼번에 깨지 않도록 **기기마다 다른 호출어**를 고릅니다. 프리셋 5종(헤이 제니·헤이 루시·헤이 자비스·헤이 맥스·헤이 코코) + **영문 직접 입력**(예: `hey tony`, `computer`). 대기 중에 바꿔 저장하면 새 호출어로 **즉시** 다시 듣습니다 |
| **👓 HeyCyan 계열 안경 지원** (0.7.0) | W630T 뿐 아니라 **W610·W610T·M88·M88Pro·M01·M02S·W640T·W650T** 등 HeyCyan 계열 전체 이름 접두사(342개)로 BLE 스캔·페어링·오디오 연결을 찾습니다. 찾은 안경이 여러 대면 목록에서 골라 등록 |
| **🎙️ "헤이 제니" 호출 대기** (0.6.0) | 메인 화면에서 켜 두면 대화가 없을 때도 **인터넷 없이 기기 안에서만** 호출어를 듣습니다. 고른 호출어를 부르면 짧은 소리와 함께 Gemini Live 대화가 **저절로 시작**되고, 대화가 끝나면 다시 듣기로 돌아갑니다 (Vosk 오프라인 인식) |
| **📲 말로 앱 열기·검색** (0.6.0) | "카톡 열어줘", "유튜브 켜줘", "설정 열어줘", "유튜브에서 고양이 영상 찾아줘", "네이버에서 강남 맛집 검색해줘" → 그 앱(없으면 웹)을 열거나 검색 결과를 띄웁니다 (`launch_app`, `search_in_app`) |
| **💬 비서 "제니" 성격** (0.6.0) | 기본 성격이 밝고 당차고 친근한 존댓말로 바뀌었습니다(설정에서 직접 고쳐 쓸 수 있음) |
| 안내 화면 | 처음 실행하면 단계별 안내가 자동으로 뜸 ([도움말]로 다시 보기) |
| **🎨 세련된 다크 모드 UI** (0.4.0) | 옵시디언 배경(#0A0C10)·다크 서피스 카드(#141821)·헤어라인 보더(#232834)의 미니멀 하이테크 디자인. 상태 칩, 모드 카드, 그라디언트 필 시작/중지 버튼, 2열 액션 카드, 실시간 대화 카드, 스마트 안경 웨이브 적응형 아이콘 |

## 처음 설정

1. **Gemini API 키 발급**: https://aistudio.google.com/apikey → `Create API key` → `AIza...` 복사
2. 앱 **설정** → API 키 붙여넣기 → **저장**
3. 모델은 기본 `gemini-3.8-live` 그대로 두면 됩니다 (0.7.4)
4. 알림 읽어주기를 쓸 경우: **설정** → [알림 접근 설정 열기] → 목록에서 **에어 보이스 AI** 허용

> API 키는 폰의 앱 저장소(SharedPreferences)에만 저장되고 `generativelanguage.googleapis.com` 으로만 전송됩니다. 코드에는 키가 없습니다.

## W630T / HeyCyan 계열 안경 연결

0.7.0 부터 W630T 외에 **W610·W610T·M88·M88Pro·M01·M02S·W640T·W650T** 등 HeyCyan 계열 안경을 모두 찾습니다.

1. 안경 전원을 켜고 폰 가까이 (기존 Prism Pro 앱은 완전히 종료)
2. **설정** → **HeyCyan 안경 찾기** → 12초 동안 BLE 광고를 받아 찾은 안경을 목록에 올림(처음 잡힌 안경은 자동 저장). 여러 대면 목록에서 골라 등록
3. **설정** → **블루투스 페어링** → 폰 화면의 확인 창 누르기
   (예전에 Prism Pro 등으로 페어링한 적이 있으면 "이미 페어링됨"으로 나옵니다)
4. **안경으로 대화하기** 스위치가 켜져 있는지 확인 → **저장**

## 사진으로 묻기 (안경 카메라)

> 1.0.0부터 메인 메뉴의 **📸 찍어서 물어보기** 버튼은 **[📡 안경 실시간 화면]**으로 교체되었습니다. 사진으로 묻기는 대화 중 음성("찍어서 알려줘" 등)과 안경 실시간 화면 카드의 **[📸 이 장면 물어보기]**로 씁니다. 아래 사진 경로(`PhotoAsk`·`PhotoLiveHandoff`)는 그대로 유지됩니다.

메인 화면의 **📸 찍어서 물어보기** 를 누르면 안경 카메라로 한 장 찍어 Gemini에게 묻습니다.
대화 중이면 "지금 보는 거 찍어서 알려줘"처럼 말해도 됩니다.
대화가 꺼져 있으면(0.8.8) 사진을 찍은 뒤 **Gemini Live 대화를 자동으로 열어** 사진을 묻고, 답을 들은 뒤에도 말로 계속 이어서 물어볼 수 있습니다. Live 연결이 안 되면 REST 답변 + TTS 로 폴백합니다.

화면에 진행 단계가 그대로 표시됩니다 — 막히면 어느 단계인지 알려 주세요.

| 단계 | 화면 표시 |
| --- | --- |
| 1 | `1/4 안경 연결 중…` → BLE 연결(서비스 `de5bf728`) |
| 2 | `2/4 사진 찍는 중…` → 화질 지정 + 촬영 명령(`0x41`) |
| 3 | `3/4 사진 받는 중… (n/m)` → 사진 조각(`0xFD`)을 이어 붙임 |
| 4 | `4/4 …` → 대화 중이면 세션에 사진을 넣어 음성 답변. 대기 중이면 `4/4 Gemini 라이브 대화 연결 중…` → `4/4 라이브 대화로 답변 중 — 답을 들은 뒤 이어서 말로 물어보세요` → 답이 나오면 `🎙️ 라이브 대화 중 — 이어서 말로 물어보세요` 로 바뀜. Live 연결 실패 시 `4/4 라이브 연결 실패 — Gemini에게 사진을 보내는 중…` → REST 답변 + TTS |

- 사진은 안경에서 BLE로 받기 때문에 보통 3~15초 걸립니다(화질 4 기준, 약 20~60KB).
- 0.9.19 부터는 촬영 명령 뒤 안경의 사진 준비 알림(`0x73` type `0x02`)을 받는 즉시 사진 받기를 시작합니다(4초 고정 대기 없음). 알림에 버스트 플래그(`payload[5] == 1`)가 있으면 `0xFD {01, FF, FF, 01, 00}` 전체 요청을 한 번 보내고 안경이 연속으로 보내는 조각을 받으며, 없으면 `AHEAD = 1` 로 조각 수신 직후 다음 1개만 요청합니다. 같은 화질이면 화질 명령(0.9.21부터 250ms 대기)을 생략합니다. 알림이 오지 않을 때만 4초(`PHOTO_READY_WAIT_MS`) 안전 폴백 뒤 일반 모드로 받습니다(0.9.18 의 4초·3초 안전 한도 유지). 0.9.20부터는 버스트로 시작했더라도 빈 전송 세션(`total == 0`)이 2회 이상 나오거나 첫 조각이 오지 않아 3초 `stall`이 나면 자동으로 일반 순차 경로(`requestWindow`, `AHEAD = 1`)로 즉시 폴백합니다. 0.9.21부터는 화질 명령 뒤 대기를 v0.9.15 안정값 250ms로 되돌리고, 빈 세션 재시도를 20회(빈 세션마다 400ms → 약 8초 여유)로 늘리며, 빈 세션 초과·전송 불완전 오류 문구 끝에 그동안 받은 신호 요약(`(73준비=O/X, 버스트=O/X, 폴백=O/X, 41보고=..., 빈세션=N)`)을 붙입니다.
- 조각 하나가 빠져 전송이 멈추면(3초) 빠진 조각을 최대 4개까지 직접 다시 요청하고(최대 12회), 그래도 다 오지 않았어도 받은 바이트가 이미 `FF D8 ... FF D9`로 닫힌 정상 JPEG이면 그 사진을 살려서 씁니다(0.8.7).
- 찍히는 사진은 안경 앱이 AI에게 보여 주는 것과 같은 BLE 미리보기 사진입니다(원본 갤러리 사진은 Wi-Fi 전송이 필요).
- 촬영 직후 안경이 `03`(거절)을 보내면 최신 펌웨어의 기기 인증이 필요한 상태입니다. Prism Pro로 한 번 연결해 인증한 뒤 다시 시도해 주세요.

## 대화하기

- 메인 화면에서 모드(자유/통역/운전)를 고르고 **대화 시작**
- "대화 중"이 되면 안경이나 폰에 대고 말합니다. 답은 안경 스피커로, 글은 화면에
- **대화 종료** 또는 알림의 **중지** → 대화가 노트로 저장됨

## 🗣 대면 양방향 통역 (0.3.0)

성식 님만 안경을 쓰고, 상대는 안경 없이 마주 보고 대화하는 상황을 위한 모드입니다.

1. 메인 화면의 **[🗣 통역 화면]** 카드를 누르면 통역 모드로 바뀌며 큰 자막 화면(`InterpreterActivity`)이 바로 열립니다
2. **[통역 시작]** → 통역이 시작됩니다 (화면 꺼짐 방지). 모드에서 **통역 (대면 양방향)** 을 골라도 [대화 시작]과 함께 큰 자막 화면이 뜹니다
3. **내가 한국어로 말하면** → 외국어 번역이 **폰 스피커로 크게** 나가고, 폰 화면에 **큰 글씨**로 뜹니다 → 폰을 상대에게 보여 주세요
4. **상대가 외국어로 말하면** → 한국어 번역이 **안경 스피커**로 내 귀에 들어오고, 화면에도 크게 뜹니다
5. 상대가 못 들었으면 **[🔊 다시 듣기]** → 마지막 번역을 폰 스피커로 다시 읽어 줍니다
6. 폰 스피커 소리가 작거나 안 들리면 **[폰 스피커: 강제]** → 모든 번역을 폰 스피커로 냅니다
7. 화면(큰 글씨 영역)을 누르면 글자가 **180도 뒤집혀** 상대 쪽에서 바로 읽을 수 있습니다

### 어떻게 갈라 보내나 (구현)

- 출력 `AudioTrack` 을 두 개 미리 만들어 둡니다.
  - **통화 경로**(`USAGE_VOICE_COMMUNICATION`) → 블루투스 SCO → **안경 스피커**
  - **미디어 경로**(`USAGE_MEDIA` + `setPreferredDevice(내장 스피커)`) → **폰 스피커**
- 어느 쪽으로 보낼지는 **자막의 언어**로 정합니다(`LangDetect`).
  - 입력 자막이 한국어 → 이번 번역은 외국어 → 폰 스피커(상대에게). 입력 자막이 외국어 → 번역은 한국어 → 안경(내 귀)
  - 출력 자막이 나오기 시작하면 그 언어로 한 번 더 확인하고, 다르면 즉시 바꿉니다(섞인 문장은 판단하지 않음)
- 경로를 바꿀 때 SCO 연결을 끊지 않고 **미리 만들어 둔 트랙 사이에서 갈아타기만** 하므로 안경 마이크가 끊기지 않습니다. (SCO를 끊었다 잇는 전환은 [폰 스피커: 강제]에서만 일어납니다)
- 폰 스피커로 번역이 나가는 동안에는 **마이크 송신을 잠시 멈춰** 폰 스피커 소리를 마이크가 다시 먹는 것을 막습니다(번역이 끝나면 0.7초 뒤 다시 엶).
- 통역 시스템 프롬프트는 "들은 말과 반대 언어로, 통역문만, 한 문장씩"으로 바뀌었습니다.

### 실기기에서 확인할 점

- 폰 스피커(미디어 경로)가 실제로 폰에서 나는지 — 기기에 따라 SCO 사용 중 미디어가 블루투스로 새는 경우가 있어 [폰 스피커: 강제] 스위치를 두었습니다
- 미디어 볼륨이 0이면 화면에 알려 줍니다(볼륨을 올려야 상대가 들음)
- [폰 스피커: 강제]를 켜고 끌 때 안경 마이크가 0.5초쯤 끊길 수 있습니다(그래서 기본은 자동)

## 🎨 디자인 시스템 (0.4.0)

젠틀몬스터 / 미니멀 하이테크 감성의 다크 모드로 모든 화면을 통일했습니다.

| 토큰 | 값 | 쓰임 |
| --- | --- | --- |
| 배경 `bg` | `#0A0C10` | 옵시디언 매트 블랙 (상태바·내비게이션바까지 동일) |
| 카드 `surface` | `#141821` | 서피스 카드 |
| 높은 서피스 `surface_high` | `#1A1F2B` | 입력창·보조 버튼·다이얼로그 |
| 헤어라인 `border` | `#232834` | 1dp 보더 |
| 타이포 `text_primary` / `text_secondary` | `#F5F7FA` / `#9AA4B5` | 화이트 / 실버 |
| 액티브 `accent` → `accent_cyan` | `#3EE6B0` → `#5AD8E6` | 라이브·연결 활성, 시작 버튼 그라디언트 |
| 중지/경고 `coral` / `amber` | `#FF7A66` / `#FFB454` | 중지 버튼, 경고 |

- **테마**: `Theme.Material3.Dark.NoActionBar` 기반의 강제 다크 테마(`Base.Theme.W630T`). 시스템 라이트/다크 설정과 무관하게 항상 다크로 뜨고, `statusBarColor`·`navigationBarColor`·`windowBackground` 를 `#0A0C10` 으로 맞춰 화면이 상태바까지 이어집니다. (v31에서는 스플래시 배경도 `#0A0C10`)
- **메인 화면**: 상단 아이콘 버튼(기록·도움말·설정) → 안경 상태 칩(상태 도트 + 세션 상태 + BLE/오디오 경로 + [안경 확인]) → 모드 선택 카드 → 에메랄드·시안 그라디언트 필 **[대화 시작]** (대화 중에는 코랄·앰버 **[대화 종료]**) → 2열 액션 카드 **[📸 찍어서 물어보기] · [🗣 통역 화면]** (통역 모드면 에메랄드로 강조) → 하단 실시간 대화 카드
- **통역 화면**: 그라디언트 다크 자막 패널(둥근 28dp) + 하단 플로팅 필 컨트롤 바. 자막은 22~88sp 자동 크기, 상태·경로 칩은 상단에 작게. 시작/중지 버튼은 메인과 같은 그라디언트 필.
- **설정·기록·안내**: 20dp 둥근 카드 섹션, 16dp 아웃라인 입력창, 에메랄드 스위치, 다크 `MaterialAlertDialog`(24dp 라운드)로 통일. 기록 목록 아이템도 다크 서피스 카드.
- **아이콘**: `mipmap-anydpi-v26/ic_launcher` 적응형 아이콘 — 옵시디언 그라디언트 + 에메랄드 글로우 배경 위에 스마트 안경과 웨이브 아크를 벡터로 그림(모노크롬 테마 아이콘 포함).

## 🎙️ 말로 앱 조종 + 📹 폰 카메라 (0.5.0)

Gemini Live 의 함수 호출(tool)로 앱 자체를 말로 조종합니다. 모드를 바꾸면 **새 모드 시스템 프롬프트로 세션만 다시 연결**하고(마이크·오디오 경로는 그대로), 새 세션이 짧게 확인 인사를 합니다.

| 말 | 하는 일 | 도구 |
| --- | --- | --- |
| "통역으로 바꿔줘", "통역 모드", "통역 화면" | 대면 양방향 통역 모드 + 통역 화면 열기(화면 꺼짐·백그라운드면 알림) | `switch_mode(mode="interpreter")` |
| "자유 대화로", "통역 꺼줘" | 자유 대화 모드, 통역 화면이면 메인으로 복귀 | `switch_mode(mode="free")` |
| "운전 모드", "운전 중이야" | 운전·이동 모드(한 문장으로 짧게) | `switch_mode(mode="drive")` |
| "기록 보여줘", "대화 기록" | 대화 기록 화면 | `open_screen(screen="logs")` |
| "설정 열어줘" / "메인 화면" / "도움말" | 해당 화면 | `open_screen(screen="settings"·"main"·"guide")` |
| "폰 카메라 켜줘", "카메라로 봐" | 폰 후면 카메라 실시간 보기 ON | `toggle_phone_camera(on=true)` |
| "폰 카메라 꺼줘" | OFF | `toggle_phone_camera(on=false)` |
| "이제 그만", "대화 끝내줘", "종료해줘" | 마지막 인사 뒤 대화 종료(인사가 없으면 8초 뒤 종료), 내용은 노트로 저장 | `end_session()` |

- 메인 화면 스피너에서 모드를 손으로 바꿔도 **대화 중이면 바로 적용**됩니다(예전에는 다음 대화부터).
- 음성 명령을 끄면(설정 → 편의 기능) 도구 선언과 안내 문장을 아예 보내지 않습니다.

### 폰 카메라 실시간 보기 (외부 라이브러리 없음)

- `PhoneCamera.java` — 안드로이드 표준 **Camera2 + ImageReader** 로 후면 카메라에서 **1.8초에 한 장**씩 촬영합니다.
  기기 JPEG 지원 크기 중 640×480 에 가장 가까운 것(최대 1280×960), `JPEG_QUALITY 62`, `JPEG_ORIENTATION` 은 센서 방향.
  출력이 ImageReader 하나뿐이라 세션 구성이 단순하고, AF 가 `CONTINUOUS_PICTURE` 를 지원하면 연속 초점을 씁니다(초점 실패 시 0.3초 뒤 재시도).
- 미리보기는 같은 JPEG 를 1/2 크기로 디코드해 메인 화면의 작은 ImageView 에 그립니다(카메라 스레드 → UI 스레드).
- 전송은 `GeminiLiveClient.sendVideoFrame()` → `realtimeInput.video`(`image/jpeg`). 질문 문장 없이 **사진만** 흘려보내고, 사용자가 말을 걸면 모델이 최근 사진을 근거로 답합니다.
- 무료 API 한도·배터리를 아끼려: 기본 OFF, **대화 중이고 켜져 있을 때만** 전송, 대화 종료 시 자동 OFF, 화면이 꺼지거나 앱이 뒤로 가면 카메라만 닫고 돌아오면 다시 켬.
- 앱이 뒤에 있는데 말로 켜면 안드로이드의 백그라운드 카메라 제한 때문에 알림으로 메인 화면을 띄웁니다.
- 필요 권한: `CAMERA`(런타임). 첫 실행 때 다른 권한과 함께 물어보고, 거부해도 대화 기능은 그대로 동작합니다.

## 🎙️ "헤이 제니" 호출어 + 말로 앱 열기 (0.6.0)

### 호출어 인식 (오프라인·무음)

- **엔진**: [Vosk](https://alphacephei.com/vosk/) 안드로이드 (`com.alphacephei:vosk-android:0.3.47`, Apache-2.0).
  카디(Kaldi) 기반이라 안드로이드 기본 음성인식처럼 **"띠링" 비프음이 나지 않고**, 오디오가 **폰 밖으로 나가지 않습니다**.
- **모델**: `vosk-model-small-en-us-0.15` (약 68MB)을 앱 **assets 에 내장**. 첫 사용 때 앱 전용 폴더로 한 번 풀고(10초 안팎), 그 뒤로는 바로 켜집니다. 별도 파일 설치가 필요 없습니다.
- **문법 제한**: 인식 문법을 `["hey jenny", "hey jennie", "he jenny", "hey genie", "[unk]"]` 로 묶어, 이 문구가 아니면 전부 `[unk]` 가 됩니다.
  한국어 발음 **"헤이 제니"** 도 영어 모델이 `hey jenny` 로 받아쓰고, **단독 "제니"** 나 다른 한국어 말은 `[unk]` 라 대화가 저절로 시작되지 않습니다.
- **동작 흐름**: 메인 화면 **[🎙️ "헤이 제니" 호출 대기] → [켜기]** → 같은 포그라운드 서비스가 마이크를 잡고 조용히 듣습니다(화면 꺼짐·주머니 속에서도, 부분 wakelock 유지).
  호출어를 들으면 **마이크를 먼저 놓고**(충돌 방지) 120ms 짧은 소리 → 기존 Gemini Live 대화를 시작. 대화가 끝나거나 [대화 종료]를 누르면 스위치가 켜져 있는 동안 **다시 듣기로 복귀**합니다.
- **끄는 법**: 메인 화면 버튼 [끄기] 또는 알림의 **[대기 끄기]** → 마이크를 놓고 앱을 완전히 내립니다.
- **권한·안내**: 마이크(`RECORD_AUDIO`)만 필요합니다. 알림이 보이도록 알림 권한을 허용해 두면 상태를 알 수 있습니다.

PC 에서 같은 모델·문법으로 한국어 TTS 음성 9개를 돌려 확인한 결과(작업 보고에 원본 있음):
"헤이 제니" 4가지 목소리 모두 `hey jenny` 인식, 잡음이 섞여도 인식, "제니" 단독·일반 한국어 문장 3개는 모두 `[unk]`(오작동 없음).

### 말로 앱 열기·검색

| 말 | 도구 | 하는 일 |
| --- | --- | --- |
| "카톡 열어줘", "유튜브 켜줘", "티맵 열어" | `launch_app(app_name)` | 설치된 앱 목록에서 이름(한글·영문 부분 일치)을 찾아 실행. 전화·문자·설정·카메라는 전용 인텐트 사용 |
| "유튜브에서 고양이 영상 찾아줘" | `search_in_app(service="youtube", query="고양이 영상")` | 유튜브 앱(없으면 웹) 검색 결과 |
| "네이버에서 강남 맛집 검색해줘" | `search_in_app(service="naver", ...)` | 네이버 앱/모바일 웹 검색 |
| "구글에서 환율 찾아줘" | `search_in_app(service="google", ...)` | 구글 검색 |

- 앱이 뒤에 있거나 화면이 꺼져 있으면 안드로이드 제한 때문에 **알림**으로 띄웁니다(눌러서 열기).
- Android 11+ 패키지 가시성을 위해 `AndroidManifest.xml` 에 `<queries>`(LAUNCHER + https VIEW)를 넣었습니다.

## 📡 안경 실시간 화면 (베타) (0.9.0 → 0.9.1 AP 모드 → 0.9.2 RTSP 수정 → 0.9.3 라이브 대화 → 0.9.4 디코더 복구·에코 잠금 → 0.9.5 5G/LTE 우회·RTSP 자동 재연결 → 0.9.6 한국어 고정·통역 오작동 수정 → 0.9.7 모델 목록 정리 → 0.9.8 AI 음성 툭툭 끊김 수정 → 0.9.9 무음 버그 수정 → 0.9.10 끊김·에코 자기 끊김·자막 수정 → 0.9.11 안경 블루투스 에코 완전 차단 → 0.9.12 소음 억제·안경 자동 보호 → 0.9.13 물리 말 끊기 → 0.9.14 안경 터치 MediaSession 수정 → 0.9.15 말로 대화 종료 보강 → 0.9.16 사진 촬영·분석 속도 개선 → 0.9.17 BLE 사진 조각 창 4 복구 → 0.9.18 BLE 전송 안정화 v0.9.15 원복 → 0.9.19 Prism Pro 빠른 촬영·버스트 이식 → 0.9.20 BLE write type 복구·버스트 안전 폴백 → 0.9.21 사진 전송 여유 확대·BLE 신호 진단 → 1.0.0 메인 화면 인라인 안경 실시간 화면·음성 명령 전환 → 1.0.1 자유 모드 전환 시 실시간 영상 자동 종료 → 1.0.2 메인 화면 폰 카메라 카드 제거·안경 배터리 잔량 표시)

### 1.0.3 — 🎙️ 회의 녹음 · AI 회의록 (v1.0.2 기반)

성식 님이 v1.1.0이 "완전히 개판 됐어. 잘 안 돼."라며 v1.0.2로 되돌리기를 원하면서, 안정적인 **v1.0.2 기반 안에 회의 녹음 + 회의록 정리** 기능을 넣는 쪽을 골랐습니다.

- **롤백본 보존** — v1.1.0(`8efca9c`)을 `git revert` 로 되돌려 v1.0.2(`407ea2b`)와 트리를 100% 같게 만든 커밋 `0698eae`(`versionCode 53`, `versionName 1.0.2`)를 먼저 만들고 GitHub 릴리스 **`v1.0.2-rollback`** 으로 올려 두었습니다(v1.1.0의 알림 읽기·답장/캘린더/일반 블루투스 오디오 자동 전환 코드는 전부 제거).
- **새 모듈(기존 BLE·RTSP·오디오 라우팅·`LiveSessionService` 코드는 수정하지 않음)** — `MeetingRecord` · `MeetingMinutes` · `MeetingStore` · `RecordingState` · `MeetingRecorder` · `MeetingRecordService`(포그라운드 서비스, `foregroundServiceType="microphone"`, 알림에 경과 시간·[일시정지/계속]·[녹음 중지]) · `MeetingSummaryRunner` · `MeetingMinutesClient`(Files API resumable 업로드 → generateContent → 파일 삭제, 모델 폴백) · `MeetingExport`(복사/공유/파일 저장) · `MeetingActivity` · `MeetingDetailActivity`.
- **메인 화면** — 2열 메뉴 아래에 **[🎙️ 회의 녹음 · 회의록]** 버튼(`meetingButton`) 추가.
- **권한** — 마이크(`RECORD_AUDIO`)는 처음 녹음 시작 때, 알림(`POST_NOTIFICATIONS`)은 Android 13+ 에서 함께 요청합니다. `FOREGROUND_SERVICE_MICROPHONE` 은 v1.0.2부터 이미 선언되어 있습니다.
- 버전: `versionName "1.0.3"`, `versionCode 54`. 단위 시험 **580개 통과**, `assembleDebug` 성공.

### 1.0.2 — 메인 화면 '폰 카메라 실시간' 카드 제거 · AI 안경 배터리 잔량(%) + 충전 중 표시

성식 님이 ① 메인 화면에서 `폰 카메라 실시간` 카드를 지워 달라고 하고, ② AI 안경 배터리 잔량과 충전 중 표시도 함께 넣어 달라고 해 v1.0.2 에 한 번에 담았습니다.

- **메인 화면 카드 제거 (`activity_main.xml`)** — `phoneCameraCard`(`cameraPreview`·`cameraStatusText`·`cameraButton` 포함) 61줄을 레이아웃에서 완전히 제거했습니다(`visibility="gone"` 이 아님). 네 id 모두 리소스에서 사라집니다. `MainActivity` 는 제거된 뷰를 `findViewById` 하지 않고, 남아 있는 폰 카메라 코드(`updateCameraUi`·`cameraSink`·`togglePhoneCamera` 등)는 모두 null-safe 라 `findViewById` 가 null 이어도 실행 크래시가 없습니다. 음성 명령 `toggle_phone_camera` 도구 선언·`LiveSessionService` 처리·`WakeWordTest` 는 그대로 유지합니다. 안내 문구의 옛 메인 화면 버튼 언급도 "대화 중에 '폰 카메라 켜줘'라고 말해 켠다"로 고쳤습니다.
- **배터리 프로토콜 (`HeyCyanProtocol.java`)** — ㉠ `0x73` type `0x05`(Prism Pro `W1/C0998m` 의 `b9 == 5`): `payload[1]` = 잔량(0~100), `payload[2]` = 충전 여부(`!= 0`), 범위 밖(101~255)은 무시. ㉡ `0x42`(`ACTION_GLASSES_BATTERY`) 조회 프레임 `frame(0x42, {00,00})`(벤더 SDK `LargeDataHandler.syncBattery()` 와 같은 바이트)과 응답 `payload[0]`=잔량, `payload[1]`=충전 여부. ㉢ 방어적 `0x41` type `03`(`{02,01,03,percent,charging}` 또는 `{02,03,percent,charging}`). 다른 `0x73`(type 2 사진 준비·8 IP·0x0B 온도)와 `0x41` 카메라 보고는 배터리로 오인하지 않습니다.
- **GlassesBle (`GlassesBle.java`)** — 알림 조각은 `HeyCyanProtocol.FrameReader` 로 이어 붙여 배터리 프레임만 해석하고(`handleBatteryNotifyChunk`), 표준 BLE Battery Service(`0x180F`/`0x2A19`)는 연결 시 `readCharacteristic` + CCCD 알림 등록 + `onCharacteristicChanged` 알림을 모두 처리합니다. 연결이 HeyCyan 준비 상태가 되면 즉시·60초마다(`BATTERY_POLL_INTERVAL_MS = 60,000ms`) `0x42 {00,00}` 조회를 보냅니다. `Listener.onGlassesBattery(int percent, boolean charging)`(기본 구현 있는 default 메서드)를 추가하고 `lastBatteryPercent`·`lastBatteryCharging` 캐시를 둡니다. 값이 바뀔 때만 리스너에 알리고, 연결이 끊기거나 GATT 를 닫으면 캐시를 비우며 `percent = -1` 로 알립니다. 표준 Battery Service 읽기/알림은 충전 여부를 알려 주지 않으므로 기존 충전 값을 유지합니다.
- **메인 화면 표시 (`MainActivity.java`·`activity_main.xml`·`strings.xml`)** — 상태 카드의 안경 상태 줄 아래에 `glassesBatteryText` 를 추가했습니다(`@string/main_glasses_battery` = `🔋 %1$d%%`, `@string/main_glasses_battery_charging` = `⚡ %1$d%%`). `MainActivity` 가 `GlassesBle.Listener` 를 구현해 `onGlassesBattery` 를 바로 받아 연결되고 배터리 값이 들어오면 **`🔋 85%` / 충전 중이면 `⚡ 85%`** 를 표시하고, 연결 해제(`percent = -1`) 시 숨기고 글자를 비웁니다. `onResume` 에서는 캐시 값으로 다시 표시합니다.
- **단위 시험** — `GlassesBatteryTest` 11개(순수 파싱 6 + `GlassesBle` 캐시·콜백·조각 이어 붙이기·표준 Battery Service·연결 해제 초기화·조회 간격 5), `GlassesLiveMainTest` 3개 추가(`mainScreenHidesOrRemovesPhoneCameraCard`, `mainScreenShowsGlassesBatteryPercentAndCharging`, `glassesBleBatteryNotifyUpdatesMainScreenImmediately`). 전체 536개, `lintDebug` 오류 0건.
- 버전: `versionName "1.0.2"`, `versionCode 51`.

### 1.0.1 — 자유 모드 전환 시 안경 실시간 영상 자동 종료

성식 님이 안경 실시간 화면 + 라이브 대화를 쓰다가 "자유 모드로 바꿔줘"라고 말했을 때, AI가 말로는 자유 모드라고 답하면서도 메인 화면의 **안경 실시간 영상(Wi-Fi RTSP)** 이 꺼지지 않고 계속 돌아 안경에 열이 난다고 보고했습니다.

- **`LiveSessionService.applyPreset()`** — `fromVoice && clamped == 0`이면(음성 명령으로 자유 대화로 전환) 세션을 다시 연결하기 전에 `requestGlassesLive(false)`를 호출합니다. `MainActivity.onGlassesLiveRequested(false)`가 `stopGlassesLivePreview()`를 실행해 안경 RTSP·Wi-Fi AP를 닫고 인라인 카드를 숨기며 캐시 프레임을 지우고, 라이브 음성 대화는 순수 자유 대화로 남습니다(메인 화면이 뒤에 있으면 `pendingGlassesLiveRequest = FALSE`로 남겨 다음 `onResume`에서 반영). `applyPreset`에는 `if (preset == currentPreset) return;` 같은 early-return이 없어, **지금 preset이 이미 0(자유 대화)인 상태에서 다시 "자유 모드로 바꿔줘"라고 말해도** 반드시 실행됩니다. 통역(`1`)·운전(`2`) 모드 전환이나 화면 스피너(`switchPreset`, `fromVoice=false`)로는 영상 끄기 요청을 보내지 않습니다. 세션 시작(`ACTION_START` → `startSession`)은 `applyPreset`을 타지 않으므로 안경 실시간 화면을 켜며 세션을 시작할 때 영상이 바로 꺼지는 충돌이 없습니다.
- **`strings.xml` `prompt_voice_commands`** — 자유 대화 예시에 `"자유 모드로"`·`"자유 모드로 바꿔줘"`·`"일반 대화로"`를 추가하고, 해당 줄 뒤에 **이 명령을 부르면 앱이 자유 대화로 바꾸면서 켜져 있던 안경 실시간 화면(라이브 영상·RTSP)도 함께 자동으로 끈다**고 명시했습니다. `"단,"` 구분 문장에도 `"자유 대화로"·"자유 모드로"·"일반 모드로"·"기본 모드로"`를 부르면 안경 실시간 화면(라이브 영상)도 함께 꺼지고, `"실시간 화면 꺼줘"`는 `toggle_glasses_live(on=false)`로 영상만 끈다(음성 대화는 유지)고 적었습니다.
- 버전: `versionName "1.0.1"`, `versionCode 50`.

### 1.0.0 — 메인 화면 인라인 📡 안경 실시간 화면 · 라이브 대화 자동 시작 · `toggle_glasses_live`

성식 님이 BLE 사진 촬영(`찍어서 물어보기`) 대신 이미 1600×1200 + 5G 동시 유지가 검증된 **안경 실시간 화면(RTSP)**을 메인으로 쓰고 싶다고 요청했습니다 — "사진 찍어서 물어보는 거는 그 메뉴에서 지워줘.", "안경으로 실시간으로 보이는 화면 있잖아, 그걸 메인으로 넣으면 안 될까?", "라이브를 하면 라이브 대화까지 할 수 있게 해줘. 내가 명령어로 라이브로 전환하면 라이브 대화까지 같이 할 수 있게 해줘."

- **메인 2열 메뉴 정리** (`activity_main.xml`·`MainActivity.java`·`strings.xml`) — `photoButton`(`[📸 찍어서 물어보기]`)을 제거하고 같은 자리에 `glassesLiveButton`(`[📡 안경 실시간 화면]`)을 `interpreterButton`(`[🗣 통역 화면]`)과 나란히 2칸(같은 가로 `LinearLayout`, `weight=1`)으로 배치했습니다. 아래 `wifiImportCard`에 있던 중복 `livePreviewButton`(`[📡 안경 실시간 화면 (베타)]`)은 제거했고, `main_live_preview`는 `📡 안경 실시간 화면`으로 '베타' 표기를 뺐습니다. `PhotoAsk`·`PhotoLiveHandoff` 클래스와 `MainActivity.askPhoto()` 경로는 기존 시험이 깨지지 않게 보존하며 메뉴 버튼만 없앴습니다.
- **메인 화면 인라인 안경 실시간 영상 카드** (`glassesLiveCard`, 기본 `visibility="gone"`) — `glassesLiveStatusText` · `glassesLiveDetailText` · `glassesLiveVideoFrame`(240dp) 안의 `glassesLiveSurface`(SurfaceView) · `glassesLivePlaceholderText` · `glassesLiveConversationText` · `glassesLiveAskButton`(`[📸 이 장면 물어보기]`) · `glassesLiveStopButton`(`[🛑 영상 끄기]`) · `glassesLiveRetryButton`(`[🔄 다시 시도]`).
- **공유 헬퍼 `GlassesLiveController`** — 기존 `GlassesLivePreviewActivity`의 `GlassesLivePreview`(안경 핫스팟/RTSP) 시작·종료, `SurfaceHolder.Callback`/`setSurface`, 1.8초 `PixelCopy` 캡처 → 최대 640px 폭 비율 유지 · JPEG 품질 75 → `LiveSessionService.sendGlassesFrame()`, 라이브 준비 안내 1회, `[📸 이 장면 물어보기]`(`askCurrentFrame`)를 `MainActivity`가 직접 쓸 수 있게 뽑아냈습니다. `GlassesLivePreviewActivity`는 지우지 않고 호환용으로 그대로 둡니다.
- **라이브 화면을 켜면 라이브 대화 자동 동시 시작** — `MainActivity.startGlassesLivePreview()`가 API 키·권한(`REQUEST_GLASSES_LIVE = 106`; `RECORD_AUDIO`+BLE/Wi-Fi 권한 합집합)을 확인한 뒤 카드를 펼치고 `GlassesLiveController.start()`를 부릅니다. `!LiveSessionService.isRunning()`이면 `startLive(false)`로 `ACTION_START`(+`EXTRA_ROUTE_GLASSES`)를 자동 전송해 라이브 대화까지 함께 시작하고(통역 모드여도 `InterpreterActivity`를 띄우지 않고 메인 화면 유지), 이미 대화 중이면 세션을 끊지 않고 그대로 둔 채 준비됐으면 `announceGlassesStream()`을 한 번 보냅니다.
- **영상 끄기/대화 유지** — `MainActivity.stopGlassesLivePreview()`는 `GlassesLiveController.stop()`(프레임 타이머 해제·`GlassesLivePreview.stop()`·`setSurface(null)`)과 `LiveSessionService.clearLatestGlassesFrame()`(0.9.5 최신 프레임 캐시 삭제)만 하고, 라이브 음성 세션에는 `ACTION_STOP`을 보내지 않습니다. 반대로 라이브 대화만 꺼져도 영상 RTSP는 유지하고 카드 대화 줄에 `🎙️ 라이브가 종료되었습니다`를 보여 줍니다.
- **음성 명령 `toggle_glasses_live(on)`** — `GeminiLiveClient.buildToolDeclarations()`에 `on`(BOOLEAN) 파라미터를 가진 `toggle_glasses_live`를 `toggle_phone_camera`와 같은 패턴으로 추가했습니다. `prompt_voice_commands`에는 `"실시간 화면 켜줘", "안경 화면 켜줘", "라이브 화면 켜줘", "안경 실시간 켜줘", "라이브 화면으로 바꿔줘" → toggle_glasses_live(on=true)`와 `"실시간 화면 꺼줘", "안경 화면 꺼줘", "라이브 화면 꺼줘" → toggle_glasses_live(on=false)`를 넣고, `"라이브 모드로"`처럼 일반 자유 대화 모드를 뜻하는 말은 기존 `switch_mode(mode="free")`를 유지하며 **화면/실시간/안경** 전환 명령일 때만 `toggle_glasses_live`를 부르라고 구분을 적었습니다. `LiveSessionService.handleToolCall()`은 `toggle_glasses_live`를 받으면 `requestGlassesLive(on)` → 새 리스너 기본 메서드 `onGlassesLiveRequested(on)`으로 알리고(메인 화면이 앞이면 `MainActivity`가 즉시 `startGlassesLivePreview()`/`stopGlassesLivePreview()` 실행), 메인 화면이 뒤에 있으면 `launchOrNotify`로 메인 화면을 앞으로 가져오거나 알림을 띄우고 `pendingGlassesLiveRequest`를 남겨 다음 `onResume`에서 `consumePendingGlassesLiveRequest()`로 바로 반영합니다. 도구 응답은 `ok`입니다.
- **부가** — `MainActivity`에도 `GlassesLivePreviewActivity`와 같은 `configChanges`(orientation|screenSize|screenLayout|smallestScreenSize|keyboardHidden|density)를 추가해 Z 폴드 접기/펼치기에서도 인라인 카드와 Surface가 유지됩니다. `photoStageText`는 메뉴 버튼이 없어져 기본 숨김(`gone`)으로 두되 기존 경로 호환을 위해 남겨 두었습니다.

### 0.9.21 — 사진 전송 여유 확대 (`QUALITY_SETTLE_MS` 250ms · `MAX_EMPTY_SESSIONS` 20) · BLE 신호 진단 요약

0.9.15~0.9.20 사이 BLE 사진 촬영은 실기기에서 `안경이 사진을 보내지 않았습니다`(빈 세션 반복) 또는 `사진 전송이 끝나지 않았습니다`로 실패하는 일이 있었습니다. 원인을 좁힐 수 있게 대기 여유를 넓히고, 실패 문구에 안경이 실제로 보낸 신호를 함께 보여 줍니다.

- **`GlassesCamera.QUALITY_SETTLE_MS` 150ms → 250ms** — 화질 명령을 실제로 보낸 경우에만 촬영 명령 전에 기다리는 간격을 v0.9.15 안정값으로 되돌렸습니다. 같은 화질이면 종전처럼 화질 명령과 대기 모두 생략합니다.
- **`GlassesCamera.MAX_EMPTY_SESSIONS` 12 → 20** — 빈 전송 세션(`0xFD` total == 0)마다 400ms 쉬므로 최대 약 8초 여유가 생깁니다. `0x73` type `0x02` 사진 준비 알림으로 일찍 `download()`에 들어갔을 때 안경이 JPEG 저장을 마치지 못해 빈 세션이 반복되는 경우에도 충분히 기다립니다(버스트 → 일반 폴백 판단 `BurstFallback.EMPTY_SESSION_LIMIT = 2`는 그대로입니다).
- **`GlassesCamera.Diagnostics`(순수 자바)** — `Runner`가 촬영~전송 중 받은 신호를 기록합니다.
  - `sawPhotoReady` — `0x73` type `0x02` 사진 준비 알림 수신 여부(`recordPhotoReady`)
  - `sawBurstFlag` — 그 알림의 버스트 플래그(`payload[5] == 1`) 여부
  - `sawCameraReport` · `lastCameraReportHex` — `0x41` 카메라 상태 보고 수신 여부와 마지막 payload 앞 6바이트 hex(`recordCameraReport`, 공백 없는 대문자 hex 예: `020101`)
  - `emptySessions` — 빈 전송 세션을 받은 총 횟수(폴백으로 0으로 돌아가지 않는 누적값)
  - `fallbackToNormal` — 버스트에서 일반 순차(`requestWindow`) 경로로 폴백했는지
- **실패 문구에 진단 요약** — `Diagnostics.summary()`가 `(73준비=O/X, 버스트=O/X, 폴백=O/X, 41보고=..., 빈세션=N)`을 만들고, `emptySessionMessage(diag)`·`incompleteMessage(assembler, diag)`가 기존 문구 끝에 붙입니다. 예: `안경이 사진을 보내지 않았습니다. 안경을 착용하고 다시 시도해 주세요. (73준비=O, 버스트=O, 폴백=X, 41보고=020101, 빈세션=20)`
- **단위 시험** — `GlassesCameraDiagnosticsTest` 13개 추가(요약 기본값·0x73 준비/버스트 기록·비해당 프레임 무시·0x41 마지막 보고 앞 6바이트 hex·빈 세션/폴백 횟수·빈 세션/불완전 문구 요약·`hexHead`·빈 세션 한도 20), `GlassesCameraSpeedTest`는 `qualityToShutterGapIs250msWhenQualityIsSent`(250ms)·`stabilityLimitsAreUnchanged`(빈 세션 20회)로 갱신.
- 버전: `versionName "0.9.21"`, `versionCode 48`.

### 0.9.20 — BLE write type 복구 (`WRITE_TYPE_NO_RESPONSE`) · 버스트 안전 폴백

0.9.19에서 Prism Pro의 `writeType=1`을 안드로이드 `WRITE_TYPE_DEFAULT`(실제 상수값 2)로 잘못 해석해 적용한 결과, 실기기에서 3회 중 2회 `안경이 사진을 보내지 않았습니다` 오류가 발생했습니다. 안드로이드 `BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE == 1`입니다.

- **`GlassesBle.write()` write type 복구** — `WRITE_TYPE = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE`(상수 1)로 되돌렸습니다(API 33+ `g.writeCharacteristic(ch, part, WRITE_TYPE)`, 이하 `ch.setWriteType(WRITE_TYPE)` + `setValue` + `writeCharacteristic`). `WRITE_CHUNK_MAX = 244` 캡과 단일 `writeExecutor` 직렬 실행은 유지합니다.
- **짧은 페이싱** — 5초 콜백 대기(`WRITE_CALLBACK_TIMEOUT_MS`)를 없애고 `onCharacteristicWrite`를 최대 50ms(`WRITE_CALLBACK_WAIT_MS`)만 기다린 뒤, 조각 사이 최소 8ms(`WRITE_MIN_INTERVAL_MS`) 간격을 채웁니다(콜백이 바로 와도 8ms는 쉽니다). 콜백이 오지 않아도 오류로 보지 않아 명령이 멈추거나 유실되지 않습니다. `onCharacteristicWrite`의 상태가 `GATT_SUCCESS`가 아니면 경고만 남깁니다. 연결 끊김·`closeGatt()` 시 `abortPendingWrites()`로 대기를 깨우는 동작은 그대로입니다.
- **`GlassesCamera.download(boolean burstMode)` 버스트 안전 폴백** — `burstMode == true`로 시작했더라도 ① 안경이 빈 전송 세션(`0xFD` total == 0)을 2회 이상 알려 오거나(`BurstFallback.EMPTY_SESSION_LIMIT = 2`), ② 첫 조각을 한 개도 받지 못한 채 `TRANSFER_STALL_MS`(3초) `stall`이 나면, `burstMode = false`로 내려 일반 `requestWindow`(`AHEAD = 1`) 경로로 즉시 폴백합니다. 폴백 시 재시도·빈 세션 카운터를 초기화하고(일반 경로의 `MAX_EMPTY_SESSIONS = 12` 예산으로 다시 시작하며, 일부 조각을 받은 상태면 `nextToRequest`를 `firstMissing() + 1`로 맞춤), 첫 조각이 없으면 `pictureRequestFrame(0)`(`0xFD {01, 00, 00}`)을 보내 일반 순차 수신을 시작합니다.
- **단위 시험** — `GlassesCameraBurstTest`를 25개로 갱신(0.9.20 시험 8개 추가, 5초 콜백 시험 1개 교체): `bleWriteUsesNoResponseWriteType`(`WRITE_TYPE == 1`, `!= 2`), `bleWritePacesChunksBrieflyInsteadOfWaitingFiveSeconds`(50ms·8ms), `burstFallbackThresholdIsTwoEmptySessions`, `burstDoesNotFallBackOnFirstEmptySession`, `burstFallsBackOnSecondEmptySession`, `normalModeNeverFallsBackOnEmptySessions`, `burstFallsBackWhenStalledBeforeFirstPacket`, `fallbackNormalPathRequestsOnePacketAtATime`(폴백 뒤 `AHEAD = 1`·`0xFD {01, 00, 00}`).
- 버전: `versionName "0.9.20"`, `versionCode 47`.

### 0.9.19 — Prism Pro 빠른 촬영·버스트 프로토콜 이식 (0x73 type 0x02 조기 시작 · 버스트 요청 · 화질 명령 생략)

성식 님이 올려 주신 `Prism Pro-1.0.0.24_20261110-split-apks.zip` 정적 분석에서 확인한 빠른 사진 촬영·전송 비결을 안전 폴백과 함께 `에어 보이스 AI` 에 이식했습니다.

- **사진 준비 알림(`0x73` type `0x02`)으로 즉시 시작** — `HeyCyanProtocol.Frame.isPhotoReadyReport()`(`opcode == 0x73 && payload[0] == 0x02`, Prism Pro `W1/C0998m` 의 `b9 == 2`)와 `isPhotoBurstMode()`(`payload[5] == 1`, Prism Pro `frame[11] == 1`)를 추가했습니다. `GlassesCamera.ReadyWait` 는 이 알림이 오면 4초를 기다리지 않고 바로 `PHOTO_READY` → `download(burstMode)` 로 넘어갑니다. 알림이 오지 않으면 기존 `PHOTO_READY_WAIT_MS = 4,000ms` 안전 폴백 뒤 일반 모드로 받고, 카메라 상태 보고(`0x41`)로는 조기 종료하지 않습니다(0.9.18 유지).
- **버스트 전체 요청 프레임** — `HeyCyanProtocol.requestAllPictureBurstFrame()` = `0xFD` payload `{01, FF, FF, 01, 00}`(Prism Pro `s5.p.M(65535)`). 버스트 플래그가 1이면 `download()` 시작 때 이 프레임을 한 번만 보내고, 조각 수신 중에는 `requestWindow` 를 보내지 않고 안경이 연속 push 하는 `0xFD` 조각을 받습니다. 3초(`TRANSFER_STALL_MS`) 동안 멈추면 기존 `Recovery` 누락 조각 재요청 경로로 폴백합니다(아직 아무 조각도 없으면 버스트 요청을 다시 보냄).
- **일반(순차) 수신 창 `AHEAD` 4 → 1** — Prism Pro(`s5.C2501m`)처럼 조각을 받을 때마다 다음 번호 1개만 즉시 요청합니다. 0.9.16 의 `AHEAD = 8` 버퍼 넘침과 0.9.17 의 불안정을 피하고, 같은 안경에서 검증된 Prism Pro 와 같은 값으로 맞췄습니다(빠진 조각은 3초 뒤 `Recovery` 직접 재요청).
- **촬영 전 화질 명령 생략** — `GlassesCamera.QualityState` 가 프로세스 안에서 마지막으로 안경에 적용한 화질을 기억해, 같은 화질이면 `photoQualityFrame` 과 대기(`QUALITY_SETTLE_MS = 150ms`)를 생략하고 곧바로 `shutterFrame`(`{02, 01, 01}`)만 보냅니다. 화질이 바뀌거나 BLE 연결이 끊겼다 다시 붙으면 다시 보냅니다.
- **BLE write 응답형 + 244바이트 캡** — `GlassesBle.write()` 가 Prism Pro 처럼 조각을 최대 244바이트로 자르고(`WRITE_CHUNK_MAX = 244`), `WRITE_TYPE_DEFAULT`(응답형)로 보낸 뒤 `onCharacteristicWrite` 콜백을 받을 때까지 기다립니다(최대 5초, 고정 12ms sleep 제거). `GlassesBle.destroy()` 는 대화 중(`LiveSessionService.isRunning()`)이거나 앱이 아직 앞에 보이면(`AppState.isVisible()`) BLE 연결을 끊지 않고 재활용합니다.
- **단위 시험** — `GlassesCameraBurstTest` 18개 추가(`0x73 type 2`·버스트 플래그 파싱, `{01, FF, FF, 01, 00}` 프레임 바이트, `ReadyWait` 즉시 통과·4초 폴백, `QualityState` 중복 화질 생략, 244바이트 캡·5초 콜백 타임아웃), `GlassesCameraSpeedTest` 13개를 0.9.19 기준(150ms·AHEAD 1·4초 폴백)으로 갱신.
- 버전: `versionName "0.9.19"`, `versionCode 46`.

### 0.9.18 — 안경 BLE 전송 안정화 원복 (v0.9.15 타이밍 · thinkingBudget 0 유지)

성식 님 보고: 0.9.17 설치 후에도 실기기에서 `3/4 사진 받는 중... (1/6)` 뒤 `안경 연결이 끊겼습니다` 오류가 발생. W630T 안경 BLE 펌웨어는 `photoQualityFrame` 뒤 `250ms`, `shutterFrame` 뒤 `4,000ms` 준비 시간 없이 일찍 `requestWindow()` 를 보내면 BLE 링크를 끊는 것으로 확인되어, `GlassesCamera` 의 안경 BLE 전송 타이밍을 v0.9.15 의 안정 값으로 완전히 되돌렸습니다.

- **촬영 대기 800ms → 4,000ms** — `PHOTO_READY_WAIT_MS = 4_000L`(v0.9.15 값). `ReadyWait` 는 사진 조각(`0xFD`)이 올 때만 즉시 `PICTURE`, 거절(`03`)이 오면 즉시 `REFUSAL` 로 처리하고, 카메라 상태 보고(`0x41`)는 로그만 남긴 채 `PHOTO_READY_WAIT_MS` 가 지날 때까지 계속 기다립니다. 0.9.16~0.9.17 의 카메라 보고 뒤 150ms 조기 종료(`CAMERA_REPORT_GRACE_MS`)는 제거했습니다.
- **화질·촬영 명령 간격 100ms → 250ms** — `QUALITY_SETTLE_MS = 250L`(v0.9.15 값).
- **정지 판정 2.5초 → 3초** — `TRANSFER_STALL_MS = 3_000L`(v0.9.15 값). `AHEAD = 4` 는 유지합니다.
- **`GeminiPhotoAsk` 유지** — `thinkingConfig { thinkingBudget: 0 }`(모델 이름에 `2.5` 가 들어갈 때, HTTP 400 이면 빼고 같은 모델 1회 재시도)은 안경 BLE 와 무관하게 안전하므로 0.9.16 그대로 두었습니다. `PhotoLiveHandoff`(BLE 촬영 완료 후 Live 시작)와 v0.8.7 안정성 로직(`MAX_RECOVERIES=12`, `MAX_DIRECT_REREQUESTS=4`, `MAX_EMPTY_SESSIONS=12`, EOI 완결 사진 살리기)도 그대로입니다.
- **단위 시험 갱신** — `GlassesCameraSpeedTest` 13개를 원복 기준(250ms·4,000ms·3,000ms·AHEAD 4·카메라 보고로 조기 종료하지 않음·반복 보고로 늘거나 줄지 않음)으로 정리.
- 버전: `versionName "0.9.18"`, `versionCode 45`.

### 0.9.17 — 안경 사진 전송 끊김 긴급 수정 (BLE 조각 창 8 → 4 복구)

성식 님 보고: 0.9.16 설치 직후 `[📸 찍어서 물어보기]` 에서 `사진 전송이 끝나지 않았습니다 (1/6조각)`, `(1/10조각)` 처럼 첫 조각(0번)만 받고 전송이 멈춤. 0.9.16 에서 BLE 조각 파이프라인 창 `GlassesCamera.AHEAD` 를 4 → 8 로 늘린 것이 원인으로 보고, W630T 안경 BLE 수신 버퍼가 미리 요청한 8개를 감당하지 못해 나머지 조각이 빠진다고 판단했습니다.

- **`AHEAD` 8 → 4 복구** — `GlassesCamera.AHEAD = 4`. `windowEnd(highest, count, hasCount)` 로 계산하는 방식은 그대로이고, 이제 한 번에 4개까지(예: 0번을 받으면 1..4번)만 미리 요청합니다.
- **`TRANSFER_STALL_MS` 1.8초 → 2.5초** — 전송이 2.5초 조용하면 빠진 조각을 직접 재요청합니다. 창이 좁아진 대신 재요청 여유를 두어 끝 조각을 놓치지 않게 했습니다.
- **0.9.16 속도 개선은 그대로 유지** — `PHOTO_READY_WAIT_MS = 800ms`, `QUALITY_SETTLE_MS = 100ms`, `CAMERA_REPORT_GRACE_MS = 150ms`, `ReadyWait` 상태 기계(사진 조각 즉시 PICTURE · 거절 즉시 REFUSAL · 카메라 보고 뒤 150ms), `GeminiPhotoAsk` `thinkingConfig { thinkingBudget: 0 }`(2.5 모델, HTTP 400 이면 빼고 1회 재시도), `PhotoLiveHandoff` 순서(BLE 촬영 완료 후 Live 시작)는 바꾸지 않았습니다.
- **단위 시험 갱신** — `GlassesCameraSpeedTest` 의 `transferStallIs2500msAndPipelineAheadIs4`·`pipelineWindowRequestsFourChunksAhead`·`pipelineWindowDoesNotGoPastKnownCount`·`pipelineWindowUsesAheadWhenCountIsUnknown` 을 AHEAD 4·2.5초 기준으로 갱신(15개 유지).
- 버전: `versionName "0.9.17"`, `versionCode 44`.

### 0.9.16 — 사진 촬영·분석 속도 개선 (4초 헛대기 제거 · BLE 파이프라이닝 · thinkingBudget 0)

성식 님 보고: `[📸 찍어서 물어보기]`(안경 사진 촬영 후 분석)가 Prism Pro 앱보다 너무 느리다. 원인은 ① `GlassesCamera.shoot()` 가 촬영 명령 뒤 `PHOTO_READY_WAIT_MS = 4_000L` 동안 루프를 도는데, `isPicturePacket()` 은 `download()` 가 `requestWindow(0)` 을 부르기 전에는 오지 않아 매번 4초를 통째로 허비한 것 ② 조각 파이프라인 창이 4개로 좁고 정지 판정이 3초로 길어 누락 조각 재요청이 늦은 것 ③ `gemini-2.5-flash` 가 답하기 전에 thinking 토큰을 길게 쓰는 것입니다.

- **촬영 대기 4초 → 0.8초** — `GlassesCamera` 상수 `PHOTO_READY_WAIT_MS = 800L`, `QUALITY_SETTLE_MS = 100L`(화질 지정 → 촬영 명령 간격, 예전 250ms), `CAMERA_REPORT_GRACE_MS = 150L` 을 두고, 순수 자바 상태 기계 `GlassesCamera.ReadyWait` 가 촬영 뒤 사진 준비 신호를 판단합니다. 사진 조각(`0xFD`)이 오면 바로 `PICTURE`(대기 없이 `download()` 로 넘김), 거절(`03`)은 즉시 `REFUSAL`(예외), 카메라 상태 보고(`0x41`)는 로그를 남기고 그 뒤 **150ms만 더 본 뒤** `DONE`, 아무 신호도 없으면 **800ms** 에 `DONE` 으로 `download()` 로 넘어갑니다. 안경이 셔터 직후 0.5~0.8초 안에 파일을 준비하므로 준비가 더 걸리는 경우는 `download()` 의 빈 세션 재시도(`MAX_EMPTY_SESSIONS=12`, 400ms 간격)가 이어 받습니다.
- **BLE 조각 파이프라이닝 가속** — `AHEAD` 4 → **8**(`windowEnd(highest, count, hasCount)` 로 계산), `TRANSFER_STALL_MS` 3,000 → **1,800ms**. 전송이 1.8초 조용해지면 바로 빠진 조각을 직접 재요청합니다. v0.8.7 의 안정성 로직(`MAX_RECOVERIES=12`, `MAX_DIRECT_REREQUESTS=4`, `MAX_EMPTY_SESSIONS=12`, `EOI` 로 닫힌 사진 살리기)은 값과 동작 모두 그대로입니다.
- **GeminiPhotoAsk — thinkingBudget 0** — `GeminiPhotoAsk.disablesThinking(model)` 이 모델 이름에 `2.5` 가 들어가면 참이고, `buildRequestBody(question, jpeg, model)` 이 `generationConfig` 에 `thinkingConfig: { "thinkingBudget": 0 }` 을 넣습니다(`gemini-2.0-flash`·`gemini-flash-latest` 에는 넣지 않음). `run()` 은 `thinkingConfig` 를 넣어 보낸 요청이 **HTTP 400** 을 돌려주면 `thinkingConfig` 를 뺀 본문으로 같은 모델을 **한 번만** 다시 시도하고, 그래도 400 이면 기존처럼 오류 메시지를 보여 줍니다.
- **PhotoLiveHandoff 점검** — 고정 대기(`Thread.sleep`·지연 타이머)는 없었습니다(유일한 타이머는 `DEFAULT_READY_TIMEOUT_MS=30초` 안전 타임아웃). BLE 촬영(`capture.start`) 이 사진을 넘겨준 뒤에만 `live.start()` 로 Live(SCO) 세션을 여는 원칙은 그대로 유지됩니다.
- **단위 시험 추가** — `GlassesCameraSpeedTest` 15개(속도 상수, `windowEnd` 8개 창, `ReadyWait` 800ms·150ms·즉시 사진·거절·150ms 가 넘지 않는 한도), `GeminiPhotoAskTest` 4개 추가(`thinkingConfig` 요청 JSON 2.5 포함/2.0·flash-latest 미포함, 실제 전송 본문, 400 시 같은 모델 1회 재시도 후 성공, 2.0 모델 400 은 재시도 없음; 기존 400 시험은 1회 재시도 뒤 오류 확인으로 갱신).
- 버전: `versionName "0.9.16"`, `versionCode 43`.

### 0.9.15 — 말로 "대화 종료" / "대화 끝내줘" 확실히 끝나게 (프롬프트 · 도구 설명 · 확정적 클라이언트 종료)

성식 님 보고: v0.9.14 에서 말로 "대화 종료" / "대화 끝내줘" 라고 해도 대화가 끝나지 않는다. 원인은 ① `strings.xml` 의 `prompt_voice_commands` 에 "대화 종료" 표현이 없고 ② Gemini Live 가 말로만 "네, 종료할게요" 하고 `end_session` 도구를 부르지 않는 경우가 잦은 것입니다.

- **프롬프트 보강** — `prompt_voice_commands` 의 `end_session` 예시에 `"대화 종료"`, `"대화 종료해 줘"`, `"대화 끝"` 을 추가하고, 이 말들을 들으면 "네, 종료할게요"처럼 말로만 대답하지 말고 반드시 `end_session` 도구를 먼저 부르라고 명시했습니다(따옴표가 실제로 보이도록 `\"` 로 이스케이프).
- **도구 설명 보강** — `GeminiLiveClient` 의 `end_session` tool declaration 설명에도 같은 예시와 "말로만 대답하지 말고 반드시 이 도구를 먼저 불러야 한다" 문장을 넣었습니다.
- **확정적 클라이언트 종료 — `LiveSessionService.isClearVoiceEndCommand(String)`** — `onInputTranscript()` 가 최근 입력 자막(`recentUserTranscript`)을 확인해 분명한 종료 명령이면 Gemini 가 `end_session` 도구를 부르지 않아도 `finishByVoice()` 가 동작합니다. 순수 함수는 마지막 문장/구절만 보고 `?` 가 있으면 거짓, 공백·문장부호를 정리한 낱말이 `대화종료`·`대화종료해`·`대화종료해줘`·`대화끝내`·`대화끝내줘`·`대화끝낼래`·`이제그만`·`대화그만` 같은 명확한 종료 명령과 일치하거나 그 명령으로 깔끔히 끝날 때만 참을 돌려줍니다. 명령 앞에 `안`·`왜`·`어떻게`·`무슨`·`뭐`·`하지마`·`싫` 같은 부정·의문 문맥이 있으면 거짓입니다. 질문·부정·설명 문장(`"대화 종료가 안 되는데"`, `"대화 종료 어떻게 해?"`, `"종료하면 뭐가 돼?"`, `"종료 버튼이 뭐야"`, `"오늘 날씨 어때"`)에서는 종료하지 않습니다. 조각나서 들어온 `"대화"` + `"종료"` 는 최근 자막에서 합쳐져 종료로 인정됩니다. 4초 넘게 벌어진 입력 자막은 새 발화로 보고 최근 자막을 비웁니다.
- **안전 종료 시간 · 중복 방지** — `finishByVoice()` 는 `pendingEnd` 가 이미 참이거나 `!running` 이면 아무것도 하지 않습니다. 대기 시간은 `VOICE_END_TIMEOUT_MS` **4.5초**(기존 8초)로 줄여 마지막 인사가 오지 않아도 더 빨리 안전 종료하고, 인사(`onTurnComplete()`)가 오면 기존처럼 바로 닫습니다.
- **단위 시험 13개 추가** — `VoiceEndCommandTest`: 프롬프트·도구 설명 문구와 4.5초 타임아웃, 순수 함수 긍정("대화 종료"·"대화 종료해 줘"·"대화 끝내줘"·"대화 끝"·"대화 끝낼래"·"이제 그만"·"대화 그만"·문장부호·앞선 질문 뒤 마지막 문장·깔끔한 끝), 부정("대화 종료가 안 되는데"·"대화 종료 어떻게 해?"·"종료하면 뭐가 돼?"·"종료 버튼이 뭐야"·"오늘 날씨 어때"·"안 대화 종료"·"왜 대화 종료해"·"그만"·"종료"·null·빈 문자열), 서비스(자막만으로 pendingEnd → 4.5초 종료·"대화를 마무리합니다…" 안내, 조각 "대화"+"종료", 질문들은 무시 후 명령에서 종료, `onTurnComplete()` 즉시 종료, 중복 자막·`end_session` 도구 호출이 타임아웃을 늘리지 않음, 도구 호출 단독 동작, 비대화 중 무시).
- 버전: `versionName "0.9.15"`, `versionCode 42`.

### 0.9.14 — 안경 다리 터치(미디어 버튼)가 우리 앱으로 오게 (MediaSession PlaybackState · onMediaButtonEvent)

0.9.13 에서 넣은 안경 다리 터치 말 끊기가 실기기에서 동작하지 않거나 유튜브로 넘어가는 경우를 고쳤습니다.

- **원인** — `MainActivity.setupMediaSession()` 은 `mediaSession.setActive(true)` 만 하고 `setPlaybackState()` 를 한 번도 부르지 않았고, `MediaSession.Callback` 도 `onPlay()`·`onPause()` 만 덮어썼다. Android 의 미디어 버튼 라우터는 `STATE_PLAYING`/`STATE_PAUSED` 와 `ACTION_PLAY`·`ACTION_PAUSE`·`ACTION_PLAY_PAUSE`·`ACTION_STOP` 이 담긴 `PlaybackState` 가 없는 세션을 건너뛰거나 다른 플레이어(유튜브 등)로 보내고, 블루투스 안경·헤드셋은 `onPause()` 대신 `KEYCODE_HEADSETHOOK`·`KEYCODE_MEDIA_PLAY_PAUSE` 를 보내는 경우가 많다.
- **PlaybackState** — `buildPlaybackState(running)` 이 대화 중에는 `STATE_PLAYING`(동작: `ACTION_PLAY | ACTION_PAUSE | ACTION_PLAY_PAUSE | ACTION_STOP`, 속도 1.0)을, 대기 중에는 `STATE_PAUSED`(동작: `ACTION_PLAY | ACTION_PLAY_PAUSE`)를 만든다. `updateMediaPlaybackState(isRunning)` 이 `setupMediaSession()` 직후와 `renderRunning()`(대화 시작 `startLive()`·종료 `stopLive()`·`onSession()`·`onResume()`) 마다 `mediaSession.setPlaybackState(...)` 로 넣는다.
- **onMediaButtonEvent** — `MediaSession.Callback.onMediaButtonEvent(Intent)` 에서 `Intent.EXTRA_KEY_EVENT` 의 `KeyEvent` 를 꺼내(`extractMediaKeyEvent`, API 33+ 는 typed `getParcelableExtra`) `KEYCODE_MEDIA_PLAY_PAUSE`·`KEYCODE_HEADSETHOOK`·`KEYCODE_MEDIA_PLAY`·`KEYCODE_MEDIA_PAUSE`·`KEYCODE_MEDIA_STOP` 이면 직접 처리한다. `ACTION_DOWN` 이고 `repeatCount == 0` 일 때만 `handleMediaAction(keyCode)` 를 부른다 — 대화 중이고 `service.isAiCurrentlySpeaking()` 이면 `service.bargeInNow()` 로 말만 끊고(세션 유지), 대화 중 조용하면 `stopLive()`, 대기 중이면 `KEYCODE_MEDIA_PLAY`·`KEYCODE_MEDIA_PLAY_PAUSE`·`KEYCODE_HEADSETHOOK` 만 `startLive()` 로 대화를 시작한다(일시정지·정지 키는 대기 중 아무 일도 하지 않음). 우리 키는 `true` 로 소비해 Android 가 유튜브 등으로 넘기지 않게 하고, `ACTION_UP`·`repeatCount > 0` 도 동작 없이 소비만 하며, 모르는 키는 `super.onMediaButtonEvent()` 로 넘긴다. `onStop()` 콜백도 같은 `handleMediaAction(KEYCODE_MEDIA_STOP)` 에 연결했고 기존 `handleMediaPlay()`·`handleMediaPause()` 도 이 공통 경로를 쓴다.
- **BLE 버튼 알림 조사** — CyanBridge(`tmp/alt-heycyan`)에는 HeyCyan 계열 BLE 기기 알림 `0x73` type `0x03`(`payload[1] == 1`, "AI 버튼 눌림/마이크 활성")과 `0x0C`(일시정지) 해석이 있다. 그러나 우리 앱은 라이브 음성 대화 중에 BLE 연결(`GlassesBle`)을 유지하지 않고(사진 촬영·실시간 화면·Wi-Fi 가져오기 때만 연결), 대화 중 BLE 를 계속 붙여 두는 것은 오디오 경로(SCO/A2DP)와 충돌할 수 있어 이번 수정에서는 넣지 않았다. 이번 해결은 `PlaybackState` + `onMediaButtonEvent` 다.
- **단위 시험 25개 추가** — `MediaSessionKeyTest`: `buildPlaybackState`(대화 중/대기 중 상태·동작), 대기 중/대화 중 액티비티의 재생 상태, `onSession()` 에 따른 재생 상태 변화, AI 말 중 `KEYCODE_HEADSETHOOK`·`MEDIA_PLAY_PAUSE`·`MEDIA_PLAY`·`MEDIA_PAUSE`·`MEDIA_STOP` → `bargeInNow()`(종료 인텐트 없음·세션 유지·업링크 해제), 조용할 때 네 키 → `stopLive()`(ACTION_STOP), `onStop()` → `stopLive()`, 대기 중 `HEADSETHOOK`·`PLAY_PAUSE`·`PLAY` → `startLive()`(ACTION_START), 대기 중 `PAUSE`·`STOP` 무시, `ACTION_UP`·`repeatCount > 0` 무시, 모르는 키·키 없는 인텐트는 기본 처리, 말 끊기 후 상태 복귀에도 `STATE_PLAYING` 유지.
- 버전: `versionName "0.9.14"`, `versionCode 41`.

### 0.9.13 — 물리 말 끊기 (안경 다리 터치 · 화면 [✋ 말 끊기])

AI가 말하는 중에는 에코 방지로 마이크 업링크가 잠겨 있어, 말이나 잔향 꼬리를 기다려야만 다음 말을 할 수 있었습니다. 이제 안경 다리를 톡 누르거나 화면 버튼을 눌러 **세션을 유지한 채 AI 말만 즉시 끊고** 바로 말할 수 있습니다.

- **서비스** — `LiveSessionService.isAiCurrentlySpeaking()` 은 `running && (modelSpeaking || echoTail || audio.isPlaybackActive(SystemClock.elapsedRealtime(), MicDiagnostics.PHONE_ECHO_TAIL_MS))` 로 지금 소리가 나오는지(또는 재생 큐·마지막 쓰기 뒤 1.1초 꼬리가 남았는지) 판단한다. `bargeInNow()` 는 대화 중이 아니면 `false` 를 돌려주고, 대화 중이면 `audio.interruptPlayback()` 으로 재생 큐·AudioTrack 버퍼를 즉시 비운 뒤 `modelSpeaking=false`, `echoTail=false`, `releaseUplink` 콜백 제거, `refreshUplinkMute()` 로 업링크를 **꼬리 없이 바로** 연다. `sessionText.endOutput()` 으로 열린 `AI:` 자막 줄을 닫고, 통역 모드면 `turnOpen=false`·`outputRouteLocked=false` 로 다음 차례를 새로 잡게 한다. 상태 줄·알림에는 "말씀하세요 (AI 말을 멈췄습니다)"를 표시하고 2.5초 뒤 다른 상태가 없으면 "대화 중"으로 돌아간다. 세션은 계속 `running=true` 다.
- **안경 다리 터치(MediaSession)** — `MainActivity.setupMediaSession()` 의 `onPlay()`·`onPause()` 가 공통으로 `handleMediaPlay()`·`handleMediaPause()` 를 부른다. 대화 중이고 `service.isAiCurrentlySpeaking()` 이면 `service.bargeInNow()` 로 **말만 끊고**, 대화 중이지만 AI가 조용하면 예전처럼 `stopLive()` 로 대화를 종료한다. 대화가 꺼져 있을 때 재생 키는 예전처럼 `startLive()` 로 대화를 시작한다.
- **화면 버튼** — `activity_main.xml` 의 [대화 시작/종료] 바로 아래에 `bargeInButton`(`✋ 말 끊기`)을 두었다. `renderRunning()` 이 대기 중에는 `GONE`·비활성, 대화 중에는 `VISIBLE`·활성으로 바꿔 평소에는 화면을 차지하지 않는다. 누르면 현재 서비스의 `bargeInNow()` 를 부른다.
- **단위 시험 12개 추가** — `BargeInTest`: 대화 중이 아닐 때 거절, `modelSpeaking` 에서 말 끊기(세션 유지·재생 큐 비움·업링크 즉시 해제·상태 알림), `echoTail` 에서 지연 `releaseUplink` 취소, `isPlaybackActive`(재생 큐·마지막 쓰기 꼬리)만 남은 경우, 열린 AI 자막 줄 닫기, 통역 차례·출력 방향 잠금 초기화, 2.5초 뒤 상태 복귀, 대화 중에만 보이는 [✋ 말 끊기] 버튼과 클릭 동작, MediaSession 재생·일시정지 키의 말 끊기/종료 분기.
- 버전: `versionName "0.9.13"`, `versionCode 40`.

### 0.9.12 — 소음 억제(NoiseSuppressor) · AI 안경 자동 보호

- **소음 억제** — `AudioEngine` 에 `NoiseSuppressor` 필드와 `attachNoiseSuppressor(AudioRecord)` · `releaseNoiseSuppressor()` 를 추가했다. `attachEchoCanceler()` 와 나란히 `NoiseSuppressor.isAvailable()` → `NoiseSuppressor.create(rec.getAudioSessionId())` → `setEnabled(true)` 로 붙이고, 지원하지 않거나 생성 중 예외가 나도 `catch (Throwable)` 로 앱을 멈추지 않는다. 마이크를 닫거나 다시 열 때(`closeQuietly` · `stop` · `switchToMicSource`) AEC 와 함께 해제한다.
- **AI 안경 자동 보호** — `MicDiagnostics.isOpenEarGlasses(routedToGlasses, activeBtLabel, savedGlassesName, savedGlassesAddress)` 추가. 안경 SCO 라우팅이면 참, 지금 블루투스 출력 이름이 `W630T`·`AG66`·`HeyCyan`·`EyeVue`·`Cyan`·`SmartGlasses` 접두사(대소문자·공백·기호 무시)에 맞거나 저장해 둔 안경 이름·주소와 같은 기기면 참이다. 지금 출력 이름을 아는데 안경이 아닌 다른 기기(Galaxy Buds·AirPods)면 거짓, 출력 이름을 모르면 저장해 둔 안경 정보로 보수적으로 판단한다. `AudioEngine.bluetoothOutputLabel()` · `isGlassesBluetoothOutput(...)` 도 노출했다.
- **서비스** — `LiveSessionService.refreshUplinkMute()` 가 `openEarGlassesActive = routedToGlasses || engine.isGlassesBluetoothOutput(Prefs.glassesName(this), Prefs.glassesAddress(this))` 를 계산해 `fullDuplex = Prefs.fullDuplex(this) && !openEarGlassesActive` 를 `MicDiagnostics.uplinkMuted(modelSpeaking, echoTail, echoRiskOut, guardBusy, fullDuplex)` 로 넘긴다. W630T·AG66 이 SCO 없이 A2DP 로만 붙어 있어도 풀듀플렉스를 켜 두면 이제 자동으로 모델 발화 중·재생 꼬리에 업링크가 잠긴다. 설정 문구도 "오픈이어 안경(W630T·AG66)이나 폰 스피커에서는 자동으로 마이크가 잠기며, 귀에 꽂는 블루투스 이어폰에서만 풀듀플렉스가 유지됩니다" 로 정리했다.
- **단위 시험 3개 추가** — `EchoFixTest` (2): `isOpenEarGlassesDetectsGlassesButNotEarbuds`(W630T_A3E2·AG66·HeyCyan·EyeVue·Cyan·Smart Glasses·저장한 이름·주소·짧은 별칭·routedToGlasses=true 는 참, Galaxy Buds3 Pro·AirPods·AirPods Pro 2·빈 값은 거짓), `openEarGlassesStayMutedEvenWhenFullDuplexPrefIsOn`(풀듀플렉스를 켜도 W630T A2DP 는 발화 중·꼬리 중 잠금, 버즈는 열림). `TranscriptTurnTest` (1): `openEarGlassesA2dpStaysMutedEvenWithFullDuplexPref` — Robolectric A2DP 장치의 제품명을 W630T_A3E2 · AG66 · 저장한 이름("My Glasses") · Galaxy Buds3 Pro 로 바꾸며 `Prefs.fullDuplex=true` 에서 서비스 `refreshUplinkMute()` 결과를 확인.
- 버전: `versionName "0.9.12"`, `versionCode 39`.

### 0.9.11 — 안경 블루투스 에코 완전 차단 (A2DP 안경에서도 AI 말 중 마이크 잠금)

성식 님 보고: 안경으로 대화하면 `나: 서로의 특별한` 이 세 번 반복됐다. 오픈이어 안경 다리 스피커 소리가 안경 마이크로 그대로 들어가 Gemini 가 자기 말을 다시 먹은 것이다.

- **원인** — W630T 안경이 SCO 없이 A2DP 로만 연결되면 `AudioRouter.isRoutedToGlasses()=false` 인데 `AudioEngine.isBluetoothOutputActive()=true` 가 된다. `LiveSessionService.refreshUplinkMute()` 가 이를 "폰 경로 + 블루투스 이어폰(풀듀플렉스)"로 보고 `MicDiagnostics.isEchoRiskOutput(..., bluetoothEarphonesOutput=true)` → `false` 를 받아, AI 가 말하는 동안에도 `uplinkMuted=false` 로 마이크를 열어 두었다.
- **수정** — `MicDiagnostics.playbackMute(modelSpeaking, echoTail, echoRiskOutput, fullDuplexOptIn)` 와 5인자 `uplinkMuted(...)` 를 추가했다. 기본값 `FULL_DUPLEX_DEFAULT=false` 에서는 출력 종류(폰 스피커·안경 SCO·A2DP 오픈이어 안경·블루투스 이어폰)와 무관하게 `modelSpeaking || echoTail` 동안 업링크를 잠근다. 4인자 `uplinkMuted(...)` 도 기본값으로 이 경로를 쓴다.
- **명시적 풀듀플렉스** — `Prefs.fullDuplex(context)`(키 `full_duplex`, 기본 false)를 켰을 때만 예전 `isEchoRiskOutput` 판정으로 이어폰 출력의 마이크를 연다. 설정 화면에 스위치 "AI가 말하는 중에도 마이크 열기 (풀듀플렉스)"(기본 꺼짐)를 추가했다.
- **서비스** — `LiveSessionService.refreshUplinkMute()` 가 `Prefs.fullDuplex(this)` 를 읽어 `MicDiagnostics.uplinkMuted(modelSpeaking, echoTail, echoRiskOut, guardBusy, fullDuplex)` 로 넘긴다. 발화 시작(`onModelAudio`)·턴 종료·재생 꼬리·경로 변경·1초 진단 타이머 모두 이 함수를 거치므로, A2DP 로 붙은 안경·대화 중 블루투스 연결/해제 어느 경우에도 잠금이 유지된다.
- **단위 시험 3개 추가** — `EchoFixTest` (2): `bluetoothOutputNoLongerDisablesEchoMuteByDefault`(routedToGlasses=false + bluetoothEarphones=true 에서 기본 잠금, 풀듀플렉스 선택 시에만 해제), `a2dpGlassesEchoMuteCoversEveryOutputAndTail`(발화·꼬리·가드 조합), `fullDuplexPrefDefaultsOff`(저장소 기본값). `TranscriptTurnTest` (1): `a2dpGlassesWithoutScoStillMuteUplinkDuringModelSpeech` — Robolectric 에서 A2DP 출력 장치를 꽂아 `isBluetoothOutputActive()=true`, `isGlassesRoute()=false` 상태를 만들고 서비스 `onModelAudio` → 업링크 잠금, `onTurnComplete` → 꼬리 잠금, 발화·꼬리 종료 후 해제, `Prefs.fullDuplex=true` 일 때만 해제 확인.
- 버전: `versionName "0.9.11"`, `versionCode 38`.

### 0.9.10 — 끊김·에코 자기 끊김·조각난 AI 자막 수정

성식 님 보고: 대답이 "끊기고 쪼개져, 그러다가 다시 시작하고 반복하고", 30초 동화를 말하는 중 화면에 `AI: … 찾으며` → `나: 찾으며`(스피커 소리를 마이크가 다시 먹음), 한 문장의 AI 자막이 `AI:` 여러 줄로 쪼개졌다.

1. **말 중간 끊김 — `DRAIN_IDLE_TIMEOUT_MS` 150 → 450ms** — Gemini Live 는 한 차례 안에서도 150~350ms 틈을 두고 오디오 조각을 보낸다. 150ms 에 `drain()` 이 빠져나가면 바깥 루프가 `collectBurst()`(180ms)를 다시 기다리느라 말 중간이 멈췄다. 이제 450ms 동안의 틈은 같은 차례로 보고 조각이 오는 즉시 이어 쓴다. `DRAIN_POLL_STEP_MS`(40ms)는 그대로라 `interruptPlayback()` 은 40ms 안에 알아챈다.
2. **에코 꼬리 — `PHONE_ECHO_TAIL_MS` 350 → 1100ms** — `AudioTrack` 버퍼가 `TRACK_BUFFER_BYTES` 48,000바이트(24kHz PCM16 약 1.0초)라 마지막 쓰기 뒤에도 최대 1초 스피커에서 소리가 나온다. `onTurnComplete()` 때 마이크를 350ms 만에 열면 남은 AI 목소리가 마이크로 들어가 `나:` 자막이 생기고 Gemini 가 자기 말을 끊고 반복한다. 하드웨어 버퍼(1.0초)를 덮는 1.1초를 유지한다.
3. **30초 동화 버그 — `turnComplete` 가 먼저 와도 재생이 끝날 때까지 마이크 잠금** — Gemini Live 는 30초 이야기를 5~8초에 모두 스트리밍하고 `onTurnComplete()` 를 보낸 뒤, `AudioEngine` 은 `commQueue` 와 `AudioTrack` 에 남은 20초 넘게를 계속 재생한다. 예전에는 `endModelSpeech()` 가 `turnComplete` 에서 실행돼 꼬리 시간 뒤에 업링크를 열어 버려 **이야기 도중 마이크가 열렸다**. 이제 ① `AudioEngine` 이 `commPlaying`/`mediaPlaying`(재생 스레드가 조각을 쓰거나 `collectBurst`/`drain` 중)과 `lastWriteAtMs`(`AudioTrack.write()` 가 바이트를 받아들인 마지막 시각, `SystemClock.elapsedRealtime()`)를 추적하고 ② `isPlaybackActive(nowMs, tailMs)` 가 `commPlaying || mediaPlaying || !commQueue.isEmpty() || !mediaQueue.isEmpty() || (lastWriteAtMs > 0 && nowMs - lastWriteAtMs < tailMs)` 를 돌려준다. ③ `LiveSessionService.releaseUplink` 는 `echoTail = false` 로 풀기 전에 `audio.isPlaybackActive(SystemClock.elapsedRealtime(), MicDiagnostics.PHONE_ECHO_TAIL_MS)` 를 확인해 참이면 `main.postDelayed(this, 250L)` 로 다시 확인한다. 재생이 끝난 뒤 마지막 쓰기에서 1.1초가 지나야 마이크가 열린다. `interruptPlayback()` 은 트랙을 비우므로 `lastWriteAtMs = 0L` 로 꼬리를 지운다.
4. **조각난 `AI:` 자막 — `TranscriptLines`** — `onOutputTranscript` 는 두 낱말짜리 조각마다 `"AI: " + text + "\n"` 을 붙여 한 문장에 `AI:` 줄이 6개 생겼다. 새 `TranscriptLines` 가 한 차례 안의 조각을 같은 `AI: ` 줄에 이어 붙이고(`turnComplete`·`onInterrupted`·`나:` 발화·사진 답변에서만 줄을 닫음) `sessionText`(자동 노트)도 한 줄로 남긴다. 화면에는 첫 조각만 `Listener.onOutputText`(새 줄), 이어지는 조각은 `Listener.onOutputTextContinuation` 으로 보내고 `MainActivity` 는 접두어·줄바꿈 없이 같은 줄에 이어 붙인다(기본 구현은 `onOutputText` 로 넘겨 기존 화면 호환). `interpreterMode`(`handleInterpreterOutput`)와 `LogActivity`·`NoteStore` 는 그대로다.
5. **단위 시험 14개 추가** — `AudioBufferTest` (4): 220ms 틈을 지나치지 않고 이어 쓰기, `playbackActive`(재생 중·큐·꼬리), `isPlaybackActive` 인스턴스. `TranscriptTurnTest` (10): `TranscriptLines` 합치기·차례 경계·`나:` 줄·빈 조각/`clear`, 서비스 `onOutputTranscript` 합치기·화면 전달(`onOutputText`/`onOutputTextContinuation`), `onInterrupted`, 노트 한 줄 저장, 메인 화면 이어 붙이기, 30초 동화(`turnComplete` 먼저 + 큐 남음 → 마이크 잠금 유지·250ms 재확인 → 큐 비면 해제), 마지막 쓰기 뒤 꼬리 유지.
6. 버전: `versionName "0.9.10"`, `versionCode 37`.

### 0.9.9 — 무음 버그 수정 (“채팅으로는 글자가 나오는데 목소리가 안 나와”)

성식 님 보고: 0.9.8 에서 채팅으로는 AI 답변 글자가 나오는데 목소리는 들리지 않았다.

1. **원인 — `AudioEngine.write()` 가 0 을 받으면 재생 스레드를 끝냈다** — 0.9.8 은 `track.write(pcm, offset, len)` 의 반환값을 확인해 `written <= 0` 이면 `false` 를 돌려주었고, `startPlayer()` 는 `if (!write(track, burst)) break;` 로 재생 스레드를 빠져나왔다. 실기기(블루투스 SCO·삼성 폰·`interruptPlayback()` 직후·트랙 시작 직후)에서 `AudioTrack.write()` 는 버퍼가 찬 순간 흔히 `0` 을 돌려주는데, 그 한 번으로 `commThread`/`mediaThread` 가 영구히 죽어 그 세션 동안 다시 소리가 나오지 않았다(채팅 글자는 WebSocket 수신 경로라 계속 표시됨).
2. **`writePcm()` 분리·재시도** — `PcmTrackWriter` 경계와 `AudioEngine.writePcm(...)` 을 분리해 기기 없이 시험할 수 있게 했다. `written == 0` 이면 `WRITE_RETRY_SLEEP_MS`(10ms) 쉬며 `WRITE_RETRY_MAX`(20회, 최대 200ms)까지 다시 쓴다. 기다리는 동안 `interruptGeneration` 이 바뀌면(사용자 말로 끊김) 남은 조각을 버리고 `true` 를 돌려 스레드를 유지하고, `running` 이 꺼지면 `false` 로 스레드를 끝낸다. 재시도를 다 써도 계속 0 이면 그 조각만 건너뛰고 `true` — 재생 스레드는 죽이지 않는다.
3. **음수 오류·예외 복구** — `written < 0`(오류 코드, 예: `ERROR_DEAD_OBJECT`)이나 예외가 나면 경고를 남기고 `track.play()` 로 다시 살려 본 뒤 `true` 를 돌려준다. 다음 조각 쓰기 때 트랙이 멈춰 있으면 `getPlayState()` 확인 뒤 다시 `play()` 한다. 재생 스레드를 끝내는 조건은 `running` 이 꺼졌을 때뿐이다.
4. **시작 경로 확인** — `createTrack()` 은 트랙을 만든 직후 `track.play()` 를 부르고(실패 시 `release()` 후 null), `startOutput()` 은 성공한 트랙마다 재생 스레드를 시작한다. `drain()`·`startPlayer()` 모두 새 `writePcm()` 을 쓰도록 바꿨다.
5. **단위 시험 5개 추가** — `AudioBufferTest` (25개): `written == 0` 뒤 재시도로 전체 쓰기 성공·스레드 유지, 0 재시도 중 `interruptGeneration` 변경 시 일찍 빠져나와 `true`, 재시도 소진 시 조각만 건너뛰고 `true`, 음수 오류 시 `recover()` 호출 후 다음 조각 정상 쓰기, `running` 이 꺼졌을 때만 `false`.
6. 버전: `versionName "0.9.9"`, `versionCode 36`.

### 0.9.8 — AI 음성 툭툭 끊김 수정 (말 중간 멈춤)

성식 님 보고: `실시간 대화` 에서 한 차례의 같은 AI 답변(`어느 날, 커다란` → `호랑이를 만난` → `영리한 토끼가` → `꾀를 내어 위기에서` → `벗어나는 이야기를` → `들려드릴까요?`)이 말 중간마다 툭툭 끊겨 들렸다. 사용자가 끊은(`나:`) 것도 아닌, 하나의 AI 차례 안에서 조각조각 멈췄다.

1. **원인 — `AudioEngine.drain()` 이 큐가 1ms 비면 바로 빠져나옴** — 예전에는 `queue.poll()`(비차단)이 `null` 을 돌려주는 즉시 `drain()` 이 끝나고, 바깥 재생 루프가 다시 `queue.poll(200ms)` → `collectBurst(...)`(최대 120ms)를 기다렸다. Gemini Live 웹소켓 조각 사이의 아주 짧은 틈에도 재생이 통째로 100ms 넘게 멈춰 `AudioTrack` 버퍼가 말라 "툭툭 끊기는" 소리가 났다.
2. **`drain()` 이 짧은 틈을 기다렸다 이어 쓰기** — 이제 `drainQueue()` 가 `DRAIN_POLL_STEP_MS`(40ms)씩만 폴링하며 `DRAIN_IDLE_TIMEOUT_MS`(150ms) 동안 새 조각을 기다린다. 150ms 안의 짧은 틈(예: 웹소켓 패킷 사이 1~100ms)이면 조각이 도착하는 즉시 이어 쓰고, 150ms 넘게 조용할 때만 말이 끝난 것으로 보고 다음 말을 기다린다. 폴링 간격이 40ms 라 `interruptGeneration` 이 바뀌면(사용자 말로 끊김) 유휴 한도(150ms)까지 기다리지 않고 40ms 안에 남은 조각을 버리고 멈춘다.
3. **버퍼·프리버퍼 확대** — `TRACK_BUFFER_BYTES` 24,000 → **48,000바이트(약 1.0초)**, `JITTER_PREBUFFER_BYTES` 9,600 → **14,400바이트(300ms)**, `JITTER_PREBUFFER_MAX_WAIT_MS` 120 → **180ms**. `collectBurst()` 는 이미 큐에 쌓여 바로 온 조각을 다 모을 때까지 폴링 횟수 상한에 걸리지 않게, 실제로 기다렸는데 빈 폴링만 센다.
4. **재생 스레드 우선순위·쓰기 점검** — 재생 스레드 첫머리에서 `Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)` 로 올려 RTSP 영상·UI 작업이 바쁠 때도 재생이 밀리지 않게 했다. `write()` 는 `AudioTrack.write()` 반환값을 확인해 부분 쓰기를 이어 쓰고, 오류(음수)면 재생 스레드를 멈추며, 트랙이 재생 상태가 아니면 다시 `play()` 한다.
5. 버전: `versionName "0.9.8"`, `versionCode 35`.

### 0.9.7 — 모델 목록 정리 (`gemini-3.8-live` · `직접 입력`)

1. **모델 목록 정리** — `app/src/main/res/values/strings.xml` 의 `models` 배열을 `gemini-3.8-live` 와 `직접 입력` 두 항목만 남겼습니다. `gemini-live-1`·`gemini-live-2.5-flash-native-audio`·`gemini-4-live` 는 스피너 목록에서 뺐습니다.
2. **설정 화면 호환** — `SettingsActivity` 의 `selectModel()`·`save()` 는 목록의 마지막 항목(`modelOptions.length - 1`)을 직접 입력으로 판단하므로 두 항목에서도 `0 = gemini-3.8-live`, `1 = 직접 입력` 으로 그대로 동작합니다. 목록에 없는 예전 저장값(예: `gemini-live-1`)은 `직접 입력` 칸에 그대로 보이고 저장 때도 유지되며, `Prefs.LEGACY_MODEL` 마이그레이션(예전 기본값 `gemini-live-1` → `gemini-3.8-live` 1회 이전)과 `GeminiLiveClient` 의 폴백 로직은 그대로 둡니다.
3. 버전: `versionName "0.9.7"`, `versionCode 34`.

### 0.9.6 — 한국어 고정 · 엉뚱한 통역 모드 전환 수정

성식 님 보고: 자유 대화(운전) 중 잡음·잘못 들림으로 Gemini 가 일본어·중국어·영어로 답하거나, **잡음도 없이 대화하다 끊기다 갑자기 통역 모드로 바뀌어 프로그램이 꼬였다**.

1. **한국어 고정 규칙** — `default_prompt`·`preset_prompt_free`·`preset_prompt_drive` 끝에 `언어 규칙(최우선): 사용자가 특정 외국어 번역·문장을 직접 부탁하지 않는 한, 주변 잡음이나 외국어 단어가 섞여 들려도 절대 일본어·중국어·영어 등 외국어로 답하지 말고 반드시 한국어로만 말하세요.` 를 넣었다. 이미 저장된 `system_prompt` 에는 `Prefs.systemPrompt()` 가 `prompt_ko_lock_096` 표시와 함께 **한 번만** 이 규칙을 덧붙인다(직접 쓴 문구는 지우지 않고 뒤에 붙이며, 이미 `한국어로만`/`언어 규칙(최우선)` 이 있으면 건드리지 않는다). 설정에서 직접 저장(`setSystemPrompt`)하면 마이그레이션 대상에서 빠진다.
2. **음성 명령 안내·도구 설명 조이기** — `prompt_voice_commands` 에 "대화 중 잡음·외국어·'통역/번역/영어' 같은 단어가 섞였다는 이유만으로 절대 `switch_mode` 나 `open_screen(interpreter)` 을 부르지 마세요. … 모드 전환을 직접 명령할 때만 부르세요." 를 넣고, `일반 모드`·`라이브 모드`·`기본 모드` → `switch_mode(mode="free")` 로 연결했다. `GeminiLiveClient` 의 `switch_mode` 설명에서는 막연한 `"모드 바꿔"` 예시를 빼고 "직접 분명히 명령했을 때만"으로, `open_screen` 설명에는 `interpreter` 화면은 직접 말했을 때만 연다고 못 박았다.
3. **최근 자막 대조 가드** — `LiveSessionService` 가 `onInputTranscript` 로 받은 최근 사용자 자막(20초 이내, 최대 400자)을 기억한다. `switch_mode` 나 `open_screen(mode=interpreter)` 가 오면 최근 자막에 `통역`·`운전`·`자유`·`일반`·`라이브`·`기본`·`모드`·`바꿔`·`켜`·`꺼`·`돌아가`·`전환`(및 영어 `interpreter`·`translate`·`mode`·`drive`·`free`·`live`) 같은 모드 전환 낱말이 **하나라도** 있어야 허용한다. 자막이 비어 있지 않은데 그런 낱말이 전혀 없으면 도구 응답을 `rejected_no_user_request` 로 돌려주고 `applyPreset`·세션 재연결을 하지 않는다. 자막이 아직 없거나(null) 빈 문자열이면 판단할 수 없으므로 막지 않는다(`shouldRejectModeToolCall`).
4. **예전 클라이언트 콜백 무시·상태 초기화** — 모드 전환(`restartForPreset`)·세션 시작(`startSession`)·종료(`stopSession`)마다 `clientGeneration` 을 올리고, 각 `GeminiLiveClient` 에는 자기 세대만 통과시키는 `GatedListener` 를 붙였다. 전환 직후 예전 클라이언트에서 늦게 오는 오디오·도구 호출·연결 끊김 콜백은 새 세션을 건드리지 못한다. `restartForPreset` 은 새 클라이언트를 만들기 전에 `resetStateForRestart()` 로 `modelSpeaking`·`echoTail`·차례(`turnOpen`·`heardText`·`translatedText`)·종료 대기(`pendingEnd`)·최근 자막을 모두 비운다.
5. 버전: `versionName "0.9.6"`, `versionCode 33`.

### 0.9.5 — 5G/LTE 자동 우회 · RTSP 자동 재연결 · 실시간 화면 중 look_and_answer

0.9.4 실기기(`W630T_A3E2` + Galaxy Z Fold) 스크린샷에서 영상(`4/4 실시간 영상 수신 중 (1600×1200)`, `5G`)은 잘 나왔지만 세 가지 문제가 이어서 보고됐습니다.

1. **Gemini timeout — 안경 핫스팟이 앱 기본 인터넷 경로를 가져감**
   - [📸 이 장면 물어보기] 를 누르니 `이 장면을 묻지 못했습니다: Gemini에 연결하지 못했습니다: timeout`. 영상은 `Network.getSocketFactory()` 로 안경 핫스팟에 묶어 잘 나오지만, `WifiNetworkSpecifier` 로 안경 핫스팟(`W630T_B9658943A3E2`)에 붙으면 앱의 기본 네트워크가 인터넷 없는 안경 핫스팟이 되어 Gemini REST·WebSocket 이 시간 초과한다. 집 Wi-Fi 6 이 켜져 있었어도 같고, `bindProcessToNetwork(null)` 로 되돌려도 그 핫스팟이 다시 기본망이 된다.
   - **`CellularNetworkHelper` (신규)** — AP 모드가 시작될 때(`GlassesLivePreview.runApMode`) `ConnectivityManager.requestNetwork()` 로 `TRANSPORT_CELLULAR` + `NET_CAPABILITY_INTERNET` 네트워크를 비동기 요청(비차단)해 두고 `onAvailable` 의 `Network` 를 캐시한다. `onLost`/`onUnavailable` 이면 비우고, `GlassesLivePreview` 정리(`stop()` → `cleanup()`, AP 폴백 `stopApMode()`) 때 `unregisterNetworkCallback` 으로 해제한다.
   - `CellularNetworkHelper.applyTo(OkHttpClient.Builder)` — OkHttp 에 셀룰러 `SocketFactory`(`Network.getSocketFactory()` 로 만든, 그 네트워크에만 묶인 소켓)와 `Dns`(`Network.getAllByName(host)` 로 셀룰러 네트워크에서 DNS 조회)를 붙인다. 셀룰러가 없으면(비행기 모드·SIM 없음) 기본 소켓 팩토리·시스템 DNS 로 떨어져 예전과 똑같이 동작한다.
   - `GeminiPhotoAsk.createHttpClient()`(REST) 와 `GeminiLiveClient` 생성자의 OkHttp 클라이언트가 이 배선을 쓴다. 그래서 안경 핫스팟 중에도 [📸 이 장면 물어보기] 와 [🎙️ 라이브 대화] WebSocket 이 5G/LTE 로 나간다. 진단 줄에 `5G/LTE 우회 네트워크: 사용 가능(Gemini를 셀룰러로 보냄)` / `아직 없음(셀룰러가 없으면 기본망으로 시도)` 이 남는다.
2. **RTSP 자동 재연결** — `안경 영상이 끊어졌습니다. (RTSP 수신 오류: Software caused connection abort)`
   - `LivePreviewProtocol.isTransientRtspDrop(reason)` — `Software caused connection abort`, `Connection reset`, `ECONNRESET`, `Broken pipe`, `EPIPE`, `연결이 닫혔습니다`, `안경 RTSP 스트림이 끊어졌습니다` 같은 일시적 소켓 오류만 재연결 대상으로 본다(404·SDP 실패·디코더 오류·12초 무응답 등은 예전처럼 바로 오류).
   - `LivePreviewProtocol.ReconnectPolicy` — 최대 **3회**, 시도 사이 **500ms** 간격. 안경 데이터 경로(AP 핫스팟 `apNetwork`/`apLost`, Wi-Fi Direct `p2pConnected`/`dataNetwork`)가 살아 있고 사용자가 [■ 종료] 를 누르지 않았을 때만 재시도한다.
   - `GlassesLivePreview.recoverRtspStream()` / `reconnectRtsp()` — 끊기면 같던 주소(`playingUrl`, 예 `rtsp://192.168.31.1:8554/ch0`)로 TCP 를 다시 열고 새 `GlassesRtspPlayer` 로 RTSP 협상(OPTIONS→DESCRIBE→SETUP→PLAY)을 다시 해 재생을 잇는다. 성공하면 `onPlaying` 을 다시 알리고 시도 횟수를 초기화한다. 3회 모두 실패하면 마지막 이유를 붙여 `안경 영상이 끊어졌습니다. (…)` 를 보여 준다. `GlassesRtspPlayer` 의 수신·keepalive 오류 문구도 `LivePreviewProtocol.describeError` 로 통일해 메시지가 `null` 이어도 이유가 남고 일시적 끊김을 알아볼 수 있게 했다.
3. **실시간 화면 중 `look_and_answer` → BLE 정지 사진 촬영 실패**
   - 라이브 대화 중 Gemini 가 음성 도구 `look_and_answer` 를 부르면 `LiveSessionService.askPhoto` → `GlassesCamera.capture` 가 BLE 로 정지 사진을 찍으려다, 안경이 RTSP 영상 중이라 실패하고 `🎙️ 라이브 오류: 안경이 사진을 보내지 않았습니다. 안경을 착용하고 다시 시도해 주세요.` 가 떴다. 그런데 화면은 이미 1.8초마다 `PixelCopy` 프레임을 라이브 세션에 보내고 있었다.
   - `LiveSessionService.isGlassesStreamActive()` — `GlassesLivePreview.isBusy()` 가 참이면 실시간 화면 중이다. 이때 `look_and_answer` 는 `GlassesCamera.capture` 를 부르지 않고, 방금 라이브 세션에 보낸 최신 실시간 프레임(5초 이내, `latestGlassesFrame`)이 있으면 그 프레임과 질문을 `GeminiLiveClient.sendImage` 로 다시 보낸 뒤, 도구 응답으로 `live_video_streaming: … look_and_answer 를 다시 부르지 말고 지금 보고 있는 최신 실시간 화면을 근거로 바로 답하세요.` 를 돌려준다(`LIVE_STREAM_TOOL_RESULT`). 프레임이 아직 없어도 같은 응답을 돌려 오류를 만들지 않는다. `askPhoto()` 공개 경로도 같은 가드를 탄다.
   - `announceGlassesStream()` 안내에 "실시간 화면이 들어오는 동안에는 `look_and_answer` 도구를 부르지 말고 최신 화면으로 바로 답하세요" 를 추가했고, `GeminiLiveClient` 의 `look_and_answer` 도구 설명에도 같은 문장을 넣었다. 라이브 세션이 시작·종료(`onDestroy` 포함)되면 캐시한 최신 프레임을 비운다.
   - 도구 응답은 `activeClient()` 로 보내도록 정리해 시험에서 `testClient` 로 결과를 확인할 수 있게 했다.

### 0.9.4 — 안경 영상 디코더 복구 · 빈 오류 수정 · 오픈이어 안경 에코 루프 잠금

실기기 `W630T_A3E2`(Galaxy Z Fold)에서 0.9.3 을 쓰다가 두 가지 문제가 보고됐습니다.

1. **디코더 오류로 영상이 끊김** — 화면에 `안경 영상이 끊어졌습니다. (디코더 오류: )` 가 떴습니다. `MediaCodec` 이 `e.getMessage()` 가 `null` 인 예외(`CodecException` 등)를 던지면 이유가 빈 문자열이 되고, `decoderLoop()` 이 어떤 예외든 곧바로 스트림 전체를 끝냈습니다.
   - `GlassesRtspPlayer.decoderLoop()` 는 이제 `CodecException`(transient·recoverable) · `IllegalStateException` · 중간 프레임 오류(`RuntimeException`)에 대해 스트림을 바로 끊지 않고 복구합니다. transient 면 코덱을 `flush()` 해 보고, 아니면 `release` 뒤 `configureDecoder()` 로 새로 만듭니다. 복구 뒤에는 `DecoderRecovery` 가 다음 **키프레임(`LivePreviewProtocol.isKeyframe`)** 이 들어올 때까지 P 프레임을 버리고, SPS/PPS 가 붙은 키프레임부터 다시 디코딩합니다. 출력 버퍼를 한 장 그리면 연속 실패 횟수가 0 으로 돌아가고, 한도는 **연속 3회 · 세션 12회**입니다.
   - 오류 문구는 `formatDecoderError()` 로 `e.getClass().getSimpleName()`, 메시지, `MediaCodec.CodecException` 이면 `errorCode`·`recoverable`·`transient`·`diagnosticInfo`·원인 예외까지 한 줄로 만듭니다. 메시지가 `null` 이어도 `IllegalStateException`, `CodecException (errorCode=1100, recoverable=…, transient=…)` 처럼 비어 있지 않습니다. 최종 실패 문구에는 복구 시도 횟수도 붙습니다(`디코더 오류: … (복구 N회 시도 후 중단 · 연속 M회)`).
   - `configureDecoder()` 는 `MediaFormat.createVideoFormat("video/avc", 1600, 1200)` + `KEY_MAX_INPUT_SIZE = 1MiB` 로 열고, 그래도 `buffer.capacity()` 보다 큰 프레임은 잘라 넣지 않고 건너뛰며 다음 키프레임을 기다립니다.
2. **Z 폴드 접기·화면 꺼짐과 Surface 수명** — `GlassesLivePreviewActivity` 는 `surfaceCreated`/`surfaceChanged` 에서 SurfaceHolder 의 유효한 Surface 를, `surfaceDestroyed` 에서 `null` 을 `GlassesLivePreview.setSurface()` 로 넘깁니다(작업이 바쁜 경우로 한정하지 않음). `GlassesLivePreview` 의 작업 스레드는 이를 재생 중인 `GlassesRtspPlayer.updateSurface()` 로 전달합니다. Surface 가 사라지면 디코더 루프는 코덱을 놓고 50ms 마다 돌아오기를 기다리다가, 새 Surface 가 오면 그 위에 `configureDecoder()` 로 다시 열고 다음 키프레임부터 이어 그립니다(2초 안에 돌아오지 않으면 화면이 사라졌다는 이유를 남기고 멈춤). 접기/펼치기 때 액티비티가 아예 다시 만들어지지 않도록 Manifest 의 `GlassesLivePreviewActivity` 에 `configChanges="orientation|screenSize|screenLayout|smallestScreenSize|keyboardHidden|density"` 를 넣었습니다.
3. **오픈이어 안경 에코 루프** — 라이브 대화 중 W630T 오픈이어 스피커로 나온 제니 목소리가 바로 옆 안경 마이크로 들어가 `AI: 잘 보살피면서 / 천천히 회복하시길` → `나: 몸과 마음` → `AI: 몸과 마음 모두 / 잘 보살피면서 / 천천히 회복하시길` 처럼 Gemini 가 자기 말을 다시 듣고 같은 문장을 반복했습니다.
   - 0.7.5 의 업링크 잠금은 폰 스피커(`isPhoneSpeakerOutput`)일 때만 동작했고, 안경 라우팅(`routedToGlasses`)은 하드웨어 에코 제거가 된다고 보고 풀어 두었습니다. W630T 는 귀를 막지 않는 오픈이어 스피커라 이 가정이 맞지 않았습니다.
   - `MicDiagnostics.isEchoRiskOutput(routedToGlasses, forceSpeaker, interpreterToCounterpart, bluetoothEarphonesOutput)` 을 추가해 **안경 라우팅도 에코 위험 출력**으로 봅니다. `LiveSessionService.refreshUplinkMute()` 는 `isPhoneSpeakerOutput` 대신 이 판단을 써서 `routedToGlasses` 일 때도 `modelSpeaking || echoTail` 동안 `engine.setUplinkMuted(true)` 를 부릅니다(모델 발화가 끝나고 잔향 꼬리 350ms 뒤 다시 염). 귀에 꽂는 블루투스 이어폰은 종전처럼 풀듀플렉스입니다.

### 0.9.3 — 안경 실시간 화면 + 🎙️ Gemini Live (안경 화면을 보며 음성 대화)

0.9.2 로 `W630T_A3E2` 에서 `02 01 14 02` AP 모드 + `WifiNetworkSpecifier`(`192.168.31.1`) + `rtsp://192.168.31.1:8554/ch0`(1600×1200 H.264 MediaCodec)가 `5G` 를 켠 채 부드럽게 나오는 것을 확인한 뒤, 그 화면을 보면서 Gemini 와 바로 말로 묻고 답할 수 있게 했습니다.

1. **[🎙️ 라이브 대화] 토글 버튼** — [📸 이 장면 물어보기] 옆에 추가. 영상이 나오기 전에 누르면 "영상이 나온 뒤에 눌러 주세요." 안내만 하고 서비스를 부르지 않습니다. 누르면 **[🛑 라이브 종료]** 로 바뀌고, 다시 누르면 종료합니다. API 키(`Prefs.apiKey`)가 없으면 설정에서 입력하라는 안내를 보여 주고, `RECORD_AUDIO` 마이크 권한이 없으면 권한을 요청한 뒤 허용되면 이어서 시작합니다(MainActivity 와 같은 흐름).
2. **상태·자막 한 줄** — 라이브 중 화면 아래 카드에 `🎙️ 라이브 연결 중...` → Gemini Live 준비(`setupComplete`) 뒤 `🎙️ 라이브 대화 중` 으로 바뀌고, 최신 Gemini 답변이 오면 `🎙️ 라이브 대화 중 · (답변 앞 80자)` 로 붙습니다. 내가 말하면 `🎙️ 라이브 대화 중 · 듣는 중…`, 오류면 `🎙️ 라이브 오류: …` 를 보여 줍니다. 라이브 세션이 밖에서(알림 중지·연결 끊김 등) 끝나면 버튼이 돌아오고 `🎙️ 라이브가 종료되었습니다` 가 남습니다.
3. **안경 RTSP 화면 → Gemini Live 연속 영상** — 라이브 중 **1.8초마다** `PixelCopy` 로 `SurfaceView` 를 캡처해(이전 캡처가 아직 끝나지 않았거나 라이브가 준비되지 않았으면 건너뜀) 최대 **640px 폭**(비율 유지) · **JPEG 품질 75** 로 압축한 뒤 `LiveSessionService.sendGlassesFrame(jpeg)` → `GeminiLiveClient.sendVideoFrame(jpeg)` 으로 📷 폰 카메라와 **같은 `realtimeInput.video` 경로**로 보냅니다. 준비되면 모델에 "지금부터 안경 카메라 실시간 화면이 1.8초마다 들어옵니다" 안내를 한 번 보냅니다(`announceGlassesStream`, 통역 모드에서는 생략).
4. **안경 세션 보호·5G 유지** — 라이브를 열기 전에 `bindProcessToNetwork(null)` 로 프로세스 네트워크 바인딩을 기본망(5G/LTE)으로 되돌려 Gemini Live WebSocket 이 5G/LTE 로 나가게 하고, RTSP 소켓은 안경 핫스팟에만 묶인 채 그대로 둡니다. `LiveSessionService` 는 `GlassesBle.destroy()` 나 `GlassesLivePreview.stop()` 를 부르지 않습니다. 이 화면에서 시작한 라이브 세션만 종료하며, 이미 메인 화면에서 대화 중이었다면 그 세션에 안경 화면만 얹고 화면을 닫아도 대화는 유지합니다.
5. **정리** — [🛑 라이브 종료] · [■ 종료] · 영상 오류/끊김 · `onDestroy()` 어느 경우에도 프레임 캡처 타이머를 멈추고, 이 화면에서 연 라이브 세션이면 `ACTION_STOP` 을 보낸 뒤 `GlassesLivePreview.stop()` 으로 안경 실시간 모드(AP 핫스팟·BLE·RTSP)를 정리합니다.
6. **구현 파일** — `GlassesLivePreviewActivity.java` + `res/layout/activity_glasses_live.xml`([🎙️ 라이브 대화] 버튼 · `liveConversationText` 상태 줄 · PixelCopy 캡처·축소·JPEG 압축·상태 콜백), `LiveSessionService.java`(`isLiveReady()` · `sendGlassesFrame(byte[])` · `announceGlassesStream()`), `res/values/strings.xml`(`live_talk_*`).

### 0.9.2 — 192.168.31.1 RTSP 연결·진단 수정

성식 님의 `v0.9.1` 실기기 스크린샷(`W630T_A3E2`)에서 `02 01 14 02` → `BLE 0x41 02 03` → `192.168.31.1` → 핫스팟 `W630T_B9658943A3E2` 연결 → `핫스팟 게이트웨이: 192.168.31.1` → `BLE 0x73 08 C0 A8 1F 01` → `안경 IP 알림: 192.168.31.1` → `RTSP 대상 IP 후보: [192.168.31.1, 192.168.43.1, 192.168.4.1]` 까지 모두 성공했습니다. 그러나 그 뒤 RTSP 시도/오류 줄이 **하나도** 보이지 않았고, `0x73 0B 1E → 0B 2C`(안경 온도, 3초마다) 알림만 화면을 채운 끝에 실패 문구가 떴습니다.

원인과 수정:

1. **진단이 보이지 않던 문제** — `openRtsp` 는 시도 결과를 `tried` 문자열에만 쌓고 `diag()` 로 내보내지 않았고, AP 실패의 상세(`apError.detail`)는 Wi-Fi Direct 폴백이 실패할 때 버려졌습니다. 이제 **시도한 모든 RTSP 주소와 정확한 오류를 한 줄씩 `diag()` 에 기록**하고, 실패 상위 상세(`시도한 RTSP 주소:` + 열린 포트)를 오류 화면 진단의 **맨 위**에 둡니다. 상세 칸은 최대 12줄 안에서 스크롤되므로 카드가 화면을 넘지 않고, 실패 이유가 바로 보입니다.
2. **RTSP 핸드셰이크 보강** (`GlassesRtspPlayer`) — OPTIONS 가 200 이 아니어도 DESCRIBE 부터 계속, PLAY 에 `Range: npt=0.000-` 추가, SETUP 응답 `Transport` 가 interleaved 가 아니면 명확한 오류, 핸드셰이크 타임아웃 3초 → **7초**, 첫 영상 패킷 대기 6초 → **8초**, 오류 메시지에 응답 이유까지(`RTSP DESCRIBE 404 (Not Found)`).
3. **SDP 상대 control 버그** (`LivePreviewProtocol.parseSdp`) — live555/Allwinner 서버는 `Content-Base` 없이 `a=control:track1` 만 보내는데, Java `URI.resolve("rtsp://…:8554/ch0", "track1")` 은 `ch0` 를 떼어 버려 `rtsp://…:8554/track1` 이 되었습니다. 이제 기준 주소 뒤에 붙여 **`rtsp://…:8554/ch0/track1`** 로 SETUP 합니다. 트랙 control 이 없는 SDP 는 공통 주소로 대체합니다.
4. **RTSP 후보 확장** — 8554: `ch0` → `live` → `stream` → `h264` → `testH264VideoStreamer` → `video` → `/`, 554: `testH264VideoStreamer` → `ch0` → `live` → `stream` → `h264` → `video` → `/` (전부 8554 먼저, 554 는 `testH264VideoStreamer` 먼저).
5. **소켓 바인딩** — 0.9.1 은 AP 모드에서 `bindProcessToNetwork()` 를 막아 `Network.getSocketFactory()`·로컬 주소 바인딩만 썼습니다. 0.9.2 는 ① 이미 프로세스에 묶여 있으면 그대로 ② `getSocketFactory()` ③ `Network.bindSocket()` ④ **`bindProcessToNetwork()`**(사진 가져오기 `GlassesWifiImporter` 가 이 폰에서 성공한 방식) ⑤ 로컬 주소 바인딩 ⑥ 기본 경로 순으로 시도하고, **재생이 시작되면 즉시 `bindProcessToNetwork(null)` 로 기본망(5G/LTE)을 되돌려** [이 장면 물어보기](Gemini)도 그대로 쓸 수 있게 합니다(정리·AP 종료 때도 반드시 원복). 어느 방식으로 붙었는지도 `TCP 연결됨: … (프로세스 네트워크 바인딩(bindProcessToNetwork))` 처럼 진단에 남깁니다.
6. **핫스팟 대역·준비 대기** — 핫스팟 게이트웨이가 `192.168.31.1` 이면 후보를 같은 `/24` 대역으로 한정해 갈 수 없는 `192.168.43.1`·`192.168.4.1` 을 시도하지 않습니다. `onAvailable` 직후에는 DHCP IPv4 주소가 올라올 때까지 잠깐(최대 3초) 기다립니다.
7. **병렬 TCP 포트 검사** — 안경 IP 의 모든 RTSP 주소가 실패하면 `80, 443, 554, 1935, 5000, 8000, 8080, 8081, 8554, 8888, 9000` 포트를 **600ms 병렬**로 검사해 열린 포트를 진단에 남기고, 새로 열린 포트에서도 RTSP 경로를 시도합니다. 열린 포트가 없으면 그 사실도 남깁니다.
8. **빠른 실패** — 핫스팟에 붙어 안경 IP 까지 확인한 뒤 RTSP 단계에서 실패하면 **25초 Wi-Fi Direct 폴백을 건너뛰고** AP 모드의 실패 이유를 바로 보여 줍니다. 핫스팟 연결 자체가 안 됐을 때만 Wi-Fi Direct 로 폴백하며, 둘 다 실패하면 두 경로의 상세를 합쳐 보여 줍니다.
9. **반복 알림 거름** — `0x73 0x0B`(안경 온도, 3초마다) 같은 반복 텔레메트리는 종류별로 처음 한 번만(`BLE 0x73 수신: 0B 1E — 안경 온도 알림: 30°C`) 기록하고 횟수를 마지막에 요약합니다.

### 0.9.1 — AP 핫스팟 모드 (`02 01 14 02`) 우선 연결

0.9.0 을 성식 님의 실제 `W630T_A3E2` 에서 써 보니 `02 01 14 01`(Wi-Fi Direct) 을 보낸 뒤 25초 동안 안경 Wi-Fi Direct 피어가 뜨지 않았습니다(주변 TV·프린터만 보임). 반면 W630T_A3E2 는 0.8.1~0.8.7 의 사진 가져오기에서 이미 **AP 핫스팟 모드(`02 01 04 02`) + `WifiNetworkSpecifier` + 게이트웨이 `192.168.4.1`** 방식이 동작했고, Prism Pro 의 실시간 미리보기도 이 안경에서 5G 를 켜 둔 채로 동작합니다. HeyCyan 공식 앱이 실시간 미리보기를 AP 모드로 열 때 쓰는 명령이 `02 01 14 02` 라는 문서(`LIVE_STREAM_INTEGRATION.md`)에 따라, 0.9.1 은 **AP 모드를 먼저** 시도하고 안 되면 Wi-Fi Direct 로 넘어갑니다.

1. **시작 명령** — BLE `0x41` 로 `02 01 14 02`(AP 모드)를 보내고 `02 03`(IP 요청) · 5초 하트비트 `syncHeartBeat(4)` 를 이어서 시작합니다. 종료 명령은 `02 01 15 02` 이고, AP 를 닫을 때는 전송 모드 종료 `02 01 09` 도 함께 보냅니다.
2. **핫스팟 정보** — `0x41` 응답 `02 01 14 <state> <ssidLen u16 LE> <pskLen u16 LE> <ssid> <psk>` 를 `LivePreviewProtocol.parseLiveHotspot` 이 읽습니다. 전송 모드 형식 `02 01 04 …` 도 받고, 4바이트 확인 응답(`02 01 14 01` 등)이나 잘린 payload 는 무시합니다. 6초 안에 알림이 없으면 사진 가져오기와 같은 규칙 이름 `WifiTransferProtocol.derivedHotspotSsid(등록한 이름, BLE MAC)` + 기본 비밀번호 `123456789` 로 시도합니다.
3. **핫스팟 연결** — `GlassesWifiImporter` 와 같은 `WifiNetworkSpecifier`(SSID + WPA2 passphrase) + `ConnectivityManager.requestNetwork()` 로 Android 10+ 에서 연결합니다(Android 9 이하는 Wi-Fi Direct 경로만 사용). 폰 화면에 Wi-Fi 연결 확인 창이 뜨면 **[연결]** 을 눌러야 하며, 진단 줄에도 그 안내를 띄웁니다. `bindProcessToNetwork()` 는 쓰지 않으므로 **5G/LTE 기본망은 그대로**이고, RTSP 소켓만 `Network.getSocketFactory()`(실패 시 핫스팟 인터페이스 로컬 주소 바인딩) 로 묶습니다.
4. **안경 IP·RTSP** — 3/4 단계에서 BLE `0x73 0x08` IP 알림을 4초까지 기다린 뒤, `0x08` 알림 IP → 핫스팟 게이트웨이(기본 경로·DHCP 서버 주소, 없으면 받은 `/24` 대역의 `.1`) → `192.168.31.1`·`192.168.43.1`·`192.168.4.1` 순서로 후보를 만들고, 각 IP 에서 `8554/ch0` → `554/testH264VideoStreamer` 등 RTSP 주소를 차례로 시도합니다.
5. **폴백·정리** — AP 모드가 6초 핫스팟 대기 + 25초 연결 대기 + RTSP 시도 안에 영상을 못 만들면 `NetworkCallback` 을 해제하고 `02 01 15 02`·`02 01 09` 를 보낸 뒤 `02 01 14 01`(Wi-Fi Direct) 경로를 그대로 한 번 더 시도합니다. 둘 다 실패하면 오류 문구에 두 경로의 실패 이유를 함께 보여 주고, 진단에 지금까지 받은 `0x41`·`0x73` 원문 16진수(최대 40개, 각 48바이트까지)를 남깁니다.

성식 님이 Prism Pro 의 안경 실시간 카메라 미리보기를 보고 "음, 한번 해 보자." 라고 해, `에어 보이스 AI` 에 안경 실시간 화면을 넣었습니다. HeyCyan 실시간 미리보기의 규약은 `tmp/alt-heycyan`(CyanBridge)의 `HEYCYAN_LIVE_PREVIEW.md`·`LIVE_PREVIEW_TEST_MODE.md`·`LivePreviewManager.kt`·`GlassesWifiNotify.kt`·`HeyCyanP2pPeerMatching.kt`·`GlassesNetworkAddressing.kt` 와 공개된 실기기 보고(vortex1024, M02S / Galaxy A10 · CyanBridge, Galaxy Z Fold 6)를 따랐습니다.

### 순서

1. **안경 실시간 모드 요청 (1/4)** — BLE 안경 제어 채널(`0x41`)로 `02 01 14 01` 을 보냅니다. 동시에 Wi-Fi Direct 검색을 시작하고, `02 03` 으로 Wi-Fi IP 를 묻고, 살아 있는 동안 5초마다 `syncHeartBeat(4)`(0x45 `04 01`)를 보냅니다. 실시간 모드 종료 명령은 `02 01 15 01` 입니다.
2. **Wi-Fi Direct 연결 (2/4)** — BLE 이름/주소(`AIMB-G3_A402` + `C4:E3:BF:C3:A4:02`)로 피어 이름 `AIMB-G3_C4E3BFC3A402`(전체 BLE MAC 포함)나 끝 `_A402`·주소가 같은 피어를 찾아 **한 번만** 연결 요청(WPS PBC)을 보냅니다. 시작 직후의 끊김 브로드캐스트가 접수한 요청을 지우지 않도록 상태 기계(`LivePreviewProtocol.ConnectionState`)로 막고, `BUSY` 면 그룹을 지우고 다시 찾습니다.
3. **안경 IP 확인 (3/4)** — BLE 알림 `0x73` 의 type `0x08` 에서 payload 1~4번째(프레임 7~10번째) 바이트를 IPv4 로 읽습니다. 폰이 그룹주인일 때의 `192.168.49.1` 은 안경 IP 로 쓰지 않습니다. `0x09` Wi-Fi 오류 알림은 이유(1=세션 종료, 2=32초 무응답 종료, 3=붙었다가 끊김)를 진단에 남깁니다.
4. **실시간 영상 수신 (4/4)** — Wi-Fi Direct 네트워크를 찾아(인터페이스 `p2p…/wfd…`, `192.168.49.x`, 안경과 같은 `/24` 대역) RTSP 소켓을 **그 네트워크에만** 묶습니다(① `Network.getSocketFactory()` ② P2P 로컬 주소 바인딩 ③ 그래도 안 되면 프로세스 바인딩 → 정리 때 반드시 원복). ①·② 로 붙으면 LTE/일반 Wi-Fi 인터넷은 그대로라 Gemini 도 같이 쓸 수 있습니다. `rtsp://<안경IP>:8554/ch0` 을 먼저, `rtsp://<안경IP>:554/testH264VideoStreamer` 를 포함한 폴백 주소를 RTSP-over-TCP(interleaved 0-1)로 시도합니다. OPTIONS → DESCRIBE(SDP 에서 영상 트랙·SPS/PPS) → SETUP → PLAY 후, H.264 RTP(단일 NAL · STAP-A · FU-A)를 Annex-B 액세스 유닛으로 이어 붙여 `MediaCodec`(`video/avc`)으로 디코딩하고 `SurfaceView` 에 그립니다. 키프레임에 SPS/PPS 가 빠지면 저장해 둔 것을 앞에 붙입니다. 4초마다 RTSP keepalive, 12초 넘게 영상 패킷이 없으면 끊김으로 처리합니다.
5. **정리(항상)** — [■ 종료]·오류·화면 닫힘(뒤로 가기·`onDestroy`) 어느 경우에도 `LivePreviewProtocol.SessionState.beginCleanup()` 이 알려 주는 일을 **한 번만** 합니다: RTSP/디코더 정지 → 프로세스 네트워크 바인딩 원복 → `02 01 15 01` 전송 → Wi-Fi Direct 그룹 제거·브로드캐스트 수신기 해제 → BLE 알림 해제.
6. **📸 이 장면 물어보기** — 영상이 나온 뒤 누르면 `PixelCopy` 로 `SurfaceView` 의 지금 화면을 JPEG 로 캡처해 Gemini REST(`PhotoAsk.askRest`)로 묻고, 답을 화면에 보여 주며 TTS 로 읽어 줍니다.

### 진단 문구

- 화면 위 카드는 `1/4 안경 실시간 모드 요청 중…` → `2/4 Wi-Fi Direct 연결 중…` → `3/4 안경 IP 확인 중…` → `4/4 실시간 영상 연결 중…` → `4/4 실시간 영상 수신 중 (W×H)` 로 바뀌고, 아래 줄에 안경 IP · P2P 피어 · Wi-Fi 오류 알림 · 시도한 RTSP 주소가 남습니다.
- 실패하면 붉은 글씨로 원인(안경 미등록 · 권한 · 기기 인증 거절 · BLE 시간 초과 · P2P 시간 초과 · IP 없음 · RTSP 없음 · 끊김)을 보여 주고, 그 아래에 지금까지의 진단과 시도한 RTSP 주소 목록을 남기며 **[🔄 다시 시도]** 버튼이 나타납니다.

### 구현 파일

- **`app/src/main/java/com/kangseongsig/w630t/LivePreviewProtocol.java`** (신규, 순수 자바): BLE 프레임(`02 01 14 01`·`02 01 15 01`·0.9.1 AP 모드 `02 01 14 02`·`02 01 15 02`·`02 03`·하트비트 `0x45`), `0x41` 실시간 AP 핫스팟 안내(`parseLiveHotspot` — `02 01 14 …` / `02 01 04 …`)와 진단용 `hex(...)`, 기기 알림 `0x73`(0x08 IP · 0x09 오류) 해석, Wi-Fi Direct 피어 이름 맞추기, 주소·`/24` 검사, 연결 상태 기계, 정리 계획(`SessionState`), SDP 파서(영상 트랙·`sprop-parameter-sets`), RTSP 후보 주소, RTP H.264 depacketizer(단일 NAL · STAP-A · FU-A).
- **`app/src/main/java/com/kangseongsig/w630t/GlassesRtspPlayer.java`** (신규): RTSP-over-TCP 협상(OPTIONS/DESCRIBE/SETUP/PLAY), 인터리브 RTP 수신, keepalive, `MediaCodec` H.264 디코더 → Surface. 네이티브 라이브러리 없음.
- **`app/src/main/java/com/kangseongsig/w630t/GlassesLivePreview.java`** (신규): BLE 연결·명령·하트비트, **0.9.1 AP 핫스팟 모드**(`02 01 14 02` → `WifiNetworkSpecifier`/`requestNetwork` → 핫스팟 전용 소켓 → 다중 IP·RTSP 후보) 우선 시도와 Wi-Fi Direct(`02 01 14 01`) 폴백, Wi-Fi Direct 검색·연결·그룹 제거, 안경 IP 대기, P2P 경로 선택·소켓 바인딩, RTSP 후보 순회, 정리, `0x41`·`0x73` 원문 hex 진단. `GlassesBle.destroy()` 는 실시간 화면 중에는 BLE 연결을 닫지 않습니다.
- **`app/src/main/java/com/kangseongsig/w630t/GlassesLivePreviewActivity.java`** + `res/layout/activity_glasses_live.xml` (신규): 진행 카드 · `SurfaceView` · [📸 이 장면 물어보기] · [■ 종료] · [🔄 다시 시도]. 권한(Android 13+ `NEARBY_WIFI_DEVICES`, 12 이하 `ACCESS_FINE_LOCATION`, 블루투스)을 화면에서 요청합니다.
- **`MainActivity.java`** + `activity_main.xml`: 안경 Wi-Fi 카드 아래 **[📡 안경 실시간 화면 (베타)]** 버튼 추가(다른 안경 작업이 바쁘면 안내만 표시).
- **`AndroidManifest.xml`**: `GlassesLivePreviewActivity` 등록, `ACCESS_FINE_LOCATION`/`ACCESS_COARSE_LOCATION` 상한 30 → 32(Android 12 의 Wi-Fi Direct), `uses-feature android.hardware.wifi.direct required=false`.
- **`app/build.gradle`**: `versionName "0.9.0"`, `versionCode 27`, `packaging.jniLibs.useLegacyPackaging true` — Vosk 네이티브 라이브러리(`libvosk.so` 약 17MB)를 APK 안에서 압축해 **67.0MB → 56.1MB(약 53.5MiB)** 로 줄여 GitHub 릴리스 상한(64MiB = 67,108,864바이트)에 11MB 여유를 두었습니다. (기존 0.8.8 은 67,034,413바이트로 여유가 74KB 뿐이라 증분 빌드에서 64MiB 를 넘어 HTTP 413 이 났었습니다)
- **`app/src/test/java/com/kangseongsig/w630t/GlassesLivePreviewTest.java`** (신규 30개, Robolectric): 시작/종료/IP요청/하트비트 프레임(모드 4 = `BC 45 02 00 C2 B0 04 01`, 모드 7 = 벤더 문서값 `BC 45 02 00 C2 40 07 01`), 0x08 IP 해석(부호 없는 바이트·짧은 알림), 0x09 오류 코드·이유, 알림 아닌 프레임 무시, BLE 조각으로 온 0x73 프레임 해석, 전체 MAC 포함 피어 이름·끝 4자리·주소 맞추기, 연결 요청 중복 방지·시작 직후 끊김·그룹 후 끊김 상태 기계, `/24` 힌트·P2P 네트워크 판별·폰 그룹주인 주소 배제, 정리 계획(네 가지 정리 항목·한 번만·시작한 것만), SDP(영상 트랙·SPS/PPS·절대 control·영상 없음 오류), RTSP 후보 순서(8554/ch0 먼저 → 554/testH264VideoStreamer 폴백), 상태 코드·헤더 파서, H.264 depacketizer(단일 NAL + SPS/PPS 앞붙임, 대역 내 SPS/PPS, FU-A, STAP-A, 타임스탬프 변경·마커, 잘못된 패킷 무시), 1/4~4/4 문구, 메인 화면 버튼 → 실시간 화면 열기, 안경 미등록 오류와 BUSY 해제.
- **`app/src/test/java/com/kangseongsig/w630t/GlassesLivePreviewUiTest.java`** (신규 1개, Robolectric): 안경 미등록 상태로 화면을 열면 1/4 문구 → 오류 안내(붉은색) → [🔄 다시 시도] 표시, [■ 종료] 로 닫으면 작업 정리.

### 검증 (0.9.0)

- `gradle --offline --max-workers=1 :app:testDebugUnitTest` **283개 전부 통과** (0.8.8의 252개 + `GlassesLivePreviewTest` 30개 + `GlassesLivePreviewUiTest` 1개), 실패 0·건너뜀 0
- `gradle --offline --max-workers=1 :app:lintDebug` **오류 0건**(경고 46건 — 기존 43건 + 새 레이아웃 overdraw 1건 등), `gradle --offline --max-workers=1 clean :app:assembleDebug` 성공(`versionName 0.9.0`, `versionCode 27`), `apksigner verify` 로 이전 버전과 같은 서명 키(SHA-256 `dbf4d2cd…a1ba1b3`) 확인
- APK: `/workspace/downloads/air-voice-ai-v0.9.0.apk` — **56,107,931바이트**(64MiB 상한보다 11,000,933바이트 아래), SHA-256 `0c17a1e47525f25d4af3dacfb628c1861a157853b17d4c5ab7fb43241cc1fb26`
- **실기기 미검증**: 실제 W630T 안경에서 ① 실시간 모드 명령 수락·Wi-Fi Direct 피어 형성·BLE IP 알림, ② RTSP 주소(`8554/ch0` 또는 `554/testH264VideoStreamer`) 응답과 MediaCodec 재생, ③ [📸 이 장면 물어보기] 캡처·답변은 실기기 설치 후 확인이 필요합니다. 특히 W630T 펌웨어가 실시간 화면을 지원하지 않으면 `2/4`·`3/4` 단계의 진단 문구로 원인이 표시됩니다.

### 검증 (0.9.1)

- `gradle --offline --max-workers=1 :app:testDebugUnitTest` **291개 전부 통과** (0.9.0의 283개 + `GlassesLivePreviewTest` 8개 추가: AP 모드 시작 `02 01 14 02`·종료 `02 01 15 02` 프레임, `02 01 14 …` / `02 01 04 …` 핫스팟 안내 해석, BLE 조각(`FrameReader`)으로 온 `0x41` 핫스팟 안내, 확인·종료·잘림·짧은 PSK 거부, hex 진단 형식, 2/4 AP 단계 문구·두 경로 실패 문구), 실패 0·건너뜀 0
- `gradle --offline --max-workers=1 :app:lintDebug` **오류 0건**(경고 46건, 0.9.0과 같음), `gradle --offline --max-workers=1 clean :app:assembleDebug` 성공(`versionName 0.9.1`, `versionCode 28`), `apksigner verify` 로 이전 버전과 같은 서명 키(SHA-256 `dbf4d2cd…a1ba1b3`) 확인
- APK: `/workspace/downloads/air-voice-ai-v0.9.1.apk` — **56,114,723바이트**(64MiB 상한보다 10,994,141바이트 아래), SHA-256 `5dfc493c0916912e00f02e548c64997d7ad526ecdf8501df7bc8e49c4ed888a4`
- **실기기 미검증**: 실제 W630T_A3E2 에서 ① `02 01 14 02` 에 대한 펌웨어 응답(핫스팟 안내 `0x41` 또는 `0x73 0x08` IP)과 폰의 Wi-Fi 연결 확인 창, ② 핫스팟 안에서 RTSP(`8554/ch0` 또는 `554/testH264VideoStreamer`) 응답·MediaCodec 재생, ③ AP 실패 시 Wi-Fi Direct 폴백은 설치 후 확인이 필요합니다. 실패하면 화면 진단에 남는 `BLE 0x41 수신: …` / `BLE 0x73 수신: …` 16진수로 펌웨어가 실제로 무엇을 답하는지 볼 수 있습니다.

### 검증 (0.9.2)

- `gradle --offline --max-workers=1 :app:testDebugUnitTest` **299개 전부 통과** (0.9.1의 291개 + `GlassesLivePreviewTest` 8개 추가: RTSP 후보 확장(554 `ch0`·8554/554 `live`·`stream`·`h264`·8554 `testH264VideoStreamer` 포함 14개·중복 없음), SDP 상대 `a=control:track1` → `…/ch0/track1` 붙임(Content-Base 유무·슬래시 유무), 트랙 control 없을 때 공통 주소 대체, `0x73 0x0B` 온도(30·44°C) 해석과 반복 필터, 로컬 `ServerSocket` 을 쓴 병렬 포트 검사(`probeOpenPorts`), `describeError` 의 `ECONNREFUSED`·`ETIMEDOUT`·`ENETUNREACH`·RTSP 상태 오류 분류, 핫스팟 연결 후 P2P 폴백 생략, 핫스팟 대역 밖 후보 제거), 실패 0·건너뜀 0
- `gradle --offline --max-workers=1 :app:lintDebug` **오류 0건**(경고 46건, 0.9.1과 같음), `gradle --offline --max-workers=1 clean :app:assembleDebug` 성공(`versionName 0.9.2`, `versionCode 29`), `apksigner verify` 로 이전 버전과 같은 서명 키(SHA-256 `dbf4d2cd…a1ba1b3`) 확인
- APK: `/workspace/downloads/air-voice-ai-v0.9.2.apk` — **56,121,515바이트**(64MiB 상한보다 10,987,349바이트 아래), SHA-256 `23cd45a0d3dcf79e18c6d29605e2c1566aede82d386c75d04ede018554a59c68`
- **실기기 미검증**: 실제 W630T_A3E2 에서 ① `192.168.31.1` RTSP 응답과 MediaCodec 재생, ② 새 소켓 바인딩(`bindProcessToNetwork`) 경로, ③ 포트 검사 결과는 설치 후 확인이 필요합니다. 이번 실패 화면에는 시도한 RTSP 주소·정확한 오류·열린 TCP 포트가 맨 위에 보입니다.

### 검증 (0.9.3)

- `gradle --offline --max-workers=1 :app:testDebugUnitTest` **316개 전부 통과** (0.9.2의 299개 + `GlassesLiveTalkTest` 13개 + `GlassesLiveFrameServiceTest` 4개), 실패 0·건너뜀 0
  - `GlassesLiveTalkTest` (13개, Robolectric): [🎙️ 라이브 대화] 버튼 존재·영상 전에는 "영상이 나온 뒤에 눌러 주세요." 안내만 하고 서비스 미호출, API 키 없음 안내, `RECORD_AUDIO` 권한 요청 → 허용 시 이어서 `ACTION_START`(+`EXTRA_ROUTE_GLASSES`) 시작 / 거절 시 안내, 시작 시 버튼 [🛑 라이브 종료]·`🎙️ 라이브 연결 중...`, `setupComplete` 뒤 `🎙️ 라이브 대화 중` + 안경 화면 안내 1회, 답변 자막(`🎙️ 라이브 대화 중 · 사과가 보여요…`), 듣는 중 문구, 오류 문구, 외부 종료 시 버튼 복귀·`🎙️ 라이브가 종료되었습니다`, 1.8초마다 캡처·전달(겹침 시 건너뜀·Live 미준비 시 건너뜀·준비 후 재개), 서비스 훅(`forwardLiveFrame`), 토글 끄기 시 `ACTION_STOP`+타이머 정지, `onDestroy` 시 `ACTION_STOP`+타이머 정지, 이미 다른 화면에서 연 세션은 시작·종료하지 않음, 1600×1200 → 640×480 축소·JPEG(FF D8) 압축·상수(640px·품질 75·1800ms), 자막 80자 자르기
  - `GlassesLiveFrameServiceTest` (4개, Robolectric): 클라이언트 없음/초기화 전 `isLiveReady=false`·프레임 미전송, 준비 후 `sendGlassesFrame` 이 `sendVideoFrame` 으로 JPEG 를 그대로 전달(빈 프레임·null·끊김 시 미전송), 폰 카메라 설정(`Prefs.phoneCamera`)과 무관(폰 카메라는 꺼져 있으면 미전송, 안경 화면은 전송), `announceGlassesStream` 준비 전 미전송·준비 후 1회 안내
- `gradle --offline --max-workers=1 :app:lintDebug` **오류 0건**(경고 47건 — 0.9.2의 46건에서 `ObsoleteSdkInt` 1건이 줄고, `live_talk_connecting` 의 `...` 마침표 권장 1건이 늘어남), `gradle --offline --max-workers=1 clean :app:assembleDebug` 성공(`versionName 0.9.3`, `versionCode 30`), `apksigner verify` 로 이전 버전과 같은 서명 키(SHA-256 `dbf4d2cd…a1ba1b3`) 확인
- APK: `/workspace/downloads/air-voice-ai-v0.9.3.apk` — **56,130,591바이트**(64MiB 상한보다 10,978,273바이트 아래), SHA-256 `e694c5d00a1d2a8cf7ba796b27cc3d00ef05f6f3f1135e5d8f27f370a442870c`
- **실기기 미검증**: 실제 W630T_A3E2 에서 ① `rtsp://192.168.31.1:8554/ch0` 영상 위에서 [🎙️ 라이브 대화] 를 켜면 5G/LTE 로 Gemini Live WebSocket 이 연결되고 안경 핫스팟 RTSP 재생이 끊기지 않는지, ② PixelCopy 로 캡처한 640px JPEG 이 모델에 들어가 화면 속 내용을 음성으로 답하는지, ③ 안경/폰 스피커 중 어디로 답소리가 나는지(대화 중 `AudioRouter` 경로)는 설치 후 확인이 필요합니다.

### 검증 (1.0.2)

- `gradle --offline --max-workers=1 clean :app:testDebugUnitTest` **536개 전부 통과** (38개 클래스, 1.0.1의 522개 + `GlassesBatteryTest` 11개 + `GlassesLiveMainTest` 3개), 실패 0·오류 0·건너뜀 0
  - `GlassesBatteryTest` (11개, Robolectric): 0x73 type 5 잔량 85/100/0·충전 true/false/!=0 · 101/255 범위 밖 무시 · 다른 0x73(type 2·8·0x0B)와 0x41 카메라 보고·0xFD 는 배터리 아님 · `0x42` 요청 바이트(`BC 42 02 00 CRC 00 00`)와 응답 파싱 · `0x41` type 3 두 형식 · 알림 조각 분할 수신 · 범위 밖/중복 무시 · `lastBatteryPercent`/`lastBatteryCharging` 캐시 · 표준 Battery Service 는 충전 값 유지 · 연결 해제 시 `-1` 알림·초기화 · 조회 간격 10~300초
  - `GlassesLiveMainTest` (19개, Robolectric): 새 3개 — ① `phoneCameraCard`·`cameraButton`·`cameraPreview`·`cameraStatusText` id 가 리소스에 없고 메인 화면 어디에도 '폰 카메라 실시간'이 보이지 않으며 나머지 메인 화면(안경 실시간 버튼)과 null-safe `updateCameraUi`·`onPhoneCameraChanged` 가 정상 ② `onGlassesBattery(85,false)` → `🔋 85%`, `(85,true)` → `⚡ 85%`, `(-1,false)` → 숨김·빈 글자 ③ `GlassesBle` 0x73 type 5 `{05,72,01}` → `⚡ 72%`, `{05,55,00}` → `🔋 55%`, 범위 밖 무시, 연결 해제 → 숨김
- `gradle --offline --max-workers=1 :app:lintDebug` **오류 0건**(경고 51건), `:app:assembleDebug` 성공(`versionName 1.0.2`, `versionCode 51`), `apksigner verify` 로 이전 버전과 같은 디버그 서명 키(SHA-256 `dbf4d2cd…a1ba1b3`) 확인
- APK: `/workspace/downloads/air-voice-ai-v1.0.2.apk` — **56,172,419바이트**(64MiB 상한 67,108,864보다 10,936,445바이트 아래), SHA-256 `be840065c84a5b144cbcdae7b09455b560a6c55c43fb10ae9ae2ef3ebe63ec47`
- **실기기 미검증**: 실제 W630T_A3E2 + 폰에서 ① 메인 화면에 '폰 카메라 실시간' 카드가 보이지 않고 기존 화면이 정상인지, ② 안경을 연결하면 메인 화면 상태 카드에 `🔋 n%`(충전 중 `⚡ n%`)가 뜨고 연결을 끊으면 사라지는지, ③ `0x73 type 5`·`0x42` 응답·표준 `0x2A19` 중 W630T 펌웨어가 실제로 답하는 경로는 설치 후 확인이 필요합니다.

### 검증 (1.0.1)

- `gradle --offline --max-workers=1 clean :app:testDebugUnitTest` **522개 전부 통과** (37개 클래스, 1.0.0의 517개 + `GlassesLiveMainTest` 5개), 실패 0·건너뜀 0
  - `GlassesLiveMainTest` (16개, Robolectric): 새 5개 — ① `switchModeFreeTurnsOffGlassesLiveEvenWhenPresetIsAlreadyFree` — preset이 이미 `0`인 상태에서 `"자유 모드로 바꿔줘"` + `switch_mode(mode="free")` → `switch_mode|call-free-1|ok`·리스너 `onGlassesLiveRequested(false)` 1회·preset 0 유지 ② `switchModeFreeFromAnotherModeTurnsOffGlassesLive` — preset `2`(운전)에서 `"자유 대화로 돌아가"` + `switch_mode(free)` → preset 0·`onGlassesLiveRequested(false)` 전달 ③ `switchModeInterpreterDoesNotTurnOffGlassesLive` — 통역 모드 전환은 `false` 요청 없음 ④ `startingGlassesLivePreviewDoesNotRequestTurningOffGlassesLive` — 메인 `[📡 안경 실시간 화면]` 클릭(`startGlassesLivePreview()`) → 카드 표시·`ACTION_START` 호출·`false` 요청 없음 ⑤ `actionStartSessionDoesNotRequestTurningOffGlassesLive` — 서비스 `ACTION_START`(`startSession`) 경로도 `false` 요청 없음. 기존 `voicePromptAndToolDeclarationDescribeToggleGlassesLive`에 `"자유 모드로"`·`"안경 실시간 화면(라이브 영상)도 함께"` 문구 확인 추가
- `gradle --offline --max-workers=1 :app:lintDebug` **오류 0건**(경고 50건, 1.0.0과 같음), `:app:assembleDebug` 성공(`versionName 1.0.1`, `versionCode 50`), `apksigner verify` 로 이전 버전과 같은 디버그 서명 키(SHA-256 `dbf4d2cd…a1ba1b3`) 확인
- APK: `/workspace/downloads/air-voice-ai-v1.0.1.apk` — **56,169,755바이트**(64MiB 상한 67,108,864보다 10,939,109바이트 아래), SHA-256 `af7a445688d68fbac65ee21f6fb9bdab814a39f302f53e12574c6df777372f8d`
- **실기기 미검증**: 실제 W630T_A3E2 + 폰에서 ① 안경 실시간 화면과 라이브 대화가 켜진 상태에서 `"자유 모드로 바꿔줘"`·`"자유 대화로 돌아가"`라고 말했을 때 메인 화면의 안경 실시간 영상(RTSP)이 바로 꺼지고 라이브 음성 대화는 자유 대화로 이어지는지, ② 안경 발열이 잦아드는지는 설치 후 확인이 필요합니다.

### 검증 (1.0.0)

- `gradle --offline --max-workers=1 clean :app:testDebugUnitTest` **517개 전부 통과** (37개 클래스, 0.9.21의 506개 + `GlassesLiveMainTest` 11개), 실패 0·건너뜀 0
  - `GlassesLiveMainTest` (11개, Robolectric): ① 메인 2열 메뉴 — `photoButton` 리소스/버튼 제거 · `livePreviewButton` 제거 · `glassesLiveButton`(`📡 안경 실시간 화면`)과 `interpreterButton`(`🗣 통역 화면`)이 같은 가로 줄에서 같은 너비/높이로 나란히 배치 ② 인라인 `glassesLiveCard` 기본 `GONE` · `SurfaceView`·상태 줄·`🛑 영상 끄기`·`📸 이 장면 물어보기`(초기 비활성) 존재 ③ `prompt_voice_commands`의 켜기/끄기 명령·`switch_mode(mode="free")` 구분 문구와 `toggle_glasses_live` 도구 선언(`on` BOOLEAN, 예시, `switch_mode` 구분) ④ `LiveSessionService` `toggle_glasses_live` 도구 호출(`on:true`/`on:false`/생략→true)이 리스너 `onGlassesLiveRequested`로 전달되고 도구 응답 `toggle_glasses_live|call-N|ok`, 앞 화면이면 pending 없음 ⑤ 메인 화면이 뒤일 때 `requestGlassesLive(true/false)`가 `consumePendingGlassesLiveRequest()`로 남음 ⑥ 메인에서 `[📡 안경 실시간 화면]` 클릭 → 카드 표시·`LiveSessionService` 미실행 시 `ACTION_START`(+`EXTRA_ROUTE_GLASSES`) 자동 호출·대화 줄 `🎙️ 라이브 연결 중...` ⑦ 이미 대화 중이면 새 `ACTION_START` 없음 ⑧ `[🛑 영상 끄기]` → 카드 숨김·`ACTION_STOP` 없음·`latestGlassesFrame` 캐시 삭제 ⑨ 뒤에서 온 음성 명령이 다음 `onResume`에서 카드 표시 + 라이브 자동 시작 ⑩ `onGlassesLiveRequested(true/false)` 즉시 반영 ⑪ `GlassesLiveController.captureFrame()`이 준비된 라이브 세션에서 `PixelCopy` 대체 캡처한 JPEG을 `sendGlassesFrame`으로 전달하고 라이브 준비 안내는 한 번, 미준비면 캡처하지 않음
  - 기존 시험 갱신: `GlassesLivePreviewTest.mainLiveButtonOpensGlassesLivePreviewActivity` → `mainGlassesLiveButtonReplacesLegacyLivePreviewButton`(중복 `livePreviewButton` 제거·`glassesLiveButton` 라벨 '베타' 없음), `PhotoIdleLiveTest`의 사진 버튼 클릭 3곳은 메뉴 버튼 제거에 맞춰 `MainActivity.askPhoto()` 직접 호출로 경로를 유지
- `gradle --offline --max-workers=1 :app:lintDebug` **오류 0건**(경고 50건 — 0.9.21의 47건 + 이번에 안 쓰게 된 `main_photo`·`main_photo_hint`·`W630T_Button_Card` 3건), `clean :app:assembleDebug` 성공(`versionName 1.0.0`, `versionCode 49`), `apksigner verify` 로 이전 버전과 같은 디버그 서명 키(SHA-256 `dbf4d2cd…a1ba1b3`) 확인
- APK: `/workspace/downloads/air-voice-ai-v1.0.0.apk` — **56,169,251바이트**(64MiB 상한 67,108,864보다 10,939,613바이트 아래), SHA-256 `bc0ae8cbae8a50381eb9d222730c41094c9566fe62db12c3ae64b4318ab93963`
- **실기기 미검증**: 실제 W630T_A3E2 + Galaxy Z Fold에서 ① 메인 화면 `[📡 안경 실시간 화면]`을 누르면 인라인 카드에 1600×1200 RTSP 영상이 나오면서 라이브 대화가 자동으로 함께 연결되는지, ② `[🛑 영상 끄기]` 뒤에도 라이브 음성 대화가 이어지는지, ③ 음성 명령 `"실시간 화면 켜줘/꺼줘"`·`"라이브 화면으로 바꿔줘"`가 메인 화면 인라인 카드를 즉시 켜고 끄는지, ④ 앱이 뒤에 있을 때의 음성 명령이 메인 화면으로 돌아왔을 때 반영되는지는 설치 후 확인이 필요합니다.

### 검증 (0.9.21)

- `gradle --offline --max-workers=1 clean :app:testDebugUnitTest` **506개 전부 통과** (36개 클래스, 0.9.20의 493개 + `GlassesCameraDiagnosticsTest` 13개), 실패 0·건너뜀 0
  - `GlassesCameraDiagnosticsTest` (13개): 요약 형식 `(73준비=X, 버스트=X, 폴백=X, 41보고=없음, 빈세션=0)`, 0x73 type 0x02 버스트/일반 기록, 비사진준비 프레임 무시, 0x41 마지막 보고 앞 6바이트 hex(`02010402AABB` → `020101`), 빈 세션 누적·폴백 기록, `emptySessionMessage`·`incompleteMessage` 요약 부착(진단 없음이면 기존 문구 그대로), `hexHead`, 빈 세션 한도 20(20번째까지 허용·21번째 실패)
  - `GlassesCameraSpeedTest` (13개): `QUALITY_SETTLE_MS = 250L`, `MAX_EMPTY_SESSIONS = 20`으로 갱신, 나머지(4,000ms 폴백·`AHEAD = 1`·3초 정지·`ReadyWait`) 그대로 통과
  - `GlassesCameraBurstTest` (25개)·`GlassesCameraRecoveryTest` (15개): 변경 없이 통과(`normalModeNeverFallsBackOnEmptySessions`는 새 한도 20까지 확인)
- `gradle --offline --max-workers=1 :app:lintDebug` **오류 0건**(경고 47건, 0.9.20과 같음), `:app:assembleDebug` 성공(`versionName 0.9.21`, `versionCode 48`), `apksigner verify` 로 이전 버전과 같은 디버그 서명 키(SHA-256 `dbf4d2cd…a1ba1b3`) 확인
- APK: `/workspace/downloads/air-voice-ai-v0.9.21.apk` — **56,159,251바이트**(64MiB 상한 67,108,864보다 10,949,613바이트 아래), SHA-256 `5c3fad0fc3067b7ba880230f51f27d40a43580b7117750f1925ee1c3b09ba71a`
- **실기기 미검증**: 실제 W630T 안경·폰에서 ① 화질 명령 뒤 250ms·빈 세션 20회(약 8초) 여유로 사진 촬영이 연속 성공하는지, ② 실패 시 새 오류 문구의 진단 요약(`73준비`·`버스트`·`폴백`·`41보고`·`빈세션`)이 안경이 실제로 보낸 신호와 맞는지는 설치 후 확인이 필요합니다.

### 검증 (0.9.20)

- `gradle --offline --max-workers=1 clean :app:testDebugUnitTest` **493개 전부 통과** (35개 클래스, 0.9.19의 486개 - 5초 콜백 시험 1개 + 0.9.20 시험 8개), 실패 0·건너뜀 0
  - `GlassesCameraBurstTest` (25개): 0.9.20 추가·교체 8개 — `bleWriteUsesNoResponseWriteType`, `bleWritePacesChunksBrieflyInsteadOfWaitingFiveSeconds`, `burstFallbackThresholdIsTwoEmptySessions`, `burstDoesNotFallBackOnFirstEmptySession`, `burstFallsBackOnSecondEmptySession`, `normalModeNeverFallsBackOnEmptySessions`, `burstFallsBackWhenStalledBeforeFirstPacket`, `fallbackNormalPathRequestsOnePacketAtATime` (기존 `bleWriteWaitsForResponseCallbackUpToFiveSeconds` 교체)
  - `GlassesCameraSpeedTest` (13개): 0.9.19 기준 그대로 통과(4,000ms 폴백·150ms·`AHEAD = 1`·3초 정지)·0.9.20 변경 없음
- `gradle --offline --max-workers=1 :app:lintDebug` **오류 0건**(경고 47건, 0.9.19와 같음), `:app:assembleDebug` 성공(`versionName 0.9.20`, `versionCode 47`), `apksigner verify` 로 이전 버전과 같은 디버그 서명 키(SHA-256 `dbf4d2cd…a1ba1b3`) 확인
- APK: `/workspace/downloads/air-voice-ai-v0.9.20.apk` — **56,158,259바이트**(64MiB 상한 67,108,864보다 10,950,605바이트 아래), SHA-256 `b91c54580c7ccbeb559a4d1828bb63414fc711918a8f6d201ffa15ea8a46f981`
- **실기기 미검증**: 실제 W630T 안경·폰에서 0.9.19에서 실패했던 촬영(`안경이 사진을 보내지 않았습니다`)이 `WRITE_TYPE_NO_RESPONSE`(1)·50ms 콜백 대기·8ms 간격으로 3회 이상 연속 성공하는지, 버스트 플래그가 1로 와도 빈 세션 2회 또는 첫 조각 stall 시 일반 `requestWindow`(`AHEAD = 1`)로 자동 폴백해 사진을 받아지는지는 설치 후 확인이 필요합니다.

### 검증 (0.9.19)

- `gradle --offline --max-workers=1 clean :app:testDebugUnitTest` **486개 전부 통과** (35개 클래스, 0.9.18의 468개 + `GlassesCameraBurstTest` 18개), 실패 0·건너뜀 0
  - `GlassesCameraBurstTest` (18개): `photoReadyReportWithoutBurstFlagParses`, `photoReadyReportWithBurstFlagParses`, `burstFlagNeedsSixPayloadBytes`, `burstFlagOtherThanOneIsBurst`, `otherNotifyTypesAreNotPhotoReady`, `nullOrEmptyPayloadIsNotPhotoReady`, `burstRequestFrameMatchesPrismProBytes`, `burstRequestFrameIsPictureOpcodeWithFiveBytePayload`, `readyWaitReturnsPhotoReadyImmediately`, `readyWaitPhotoReadyCarriesBurstFlag`, `readyWaitOtherNotifyDoesNotTriggerAndFallsBackAtFourSeconds`, `readyWaitAfterCameraReportStillAcceptsPhotoReady`, `qualityCommandIsSkippedWhenSameQualityWasApplied`, `qualityCommandIsSentAgainWhenQualityChanges`, `qualityCommandIsSentAgainAfterReconnect`, `qualityValueIsClampedToZeroThroughFive`, `bleWriteChunkIsCappedAt244Bytes`, `bleWriteWaitsForResponseCallbackUpToFiveSeconds`
  - `GlassesCameraSpeedTest` (13개): `photoReadyWaitIsStillFourSecondFallback`, `qualityToShutterGapIs150msWhenQualityIsSent`, `transferStallIs3000msAndPipelineAheadIs1`, `stabilityLimitsAreUnchanged`, `pipelineWindowRequestsOnlyNextChunkAhead`, `pipelineWindowDoesNotGoPastKnownCount`, `pipelineWindowUsesAheadWhenCountIsUnknown`, `readyWaitEndsAfter4000msWhenNoReadyReportArrives`, `picturePacketReturnsRightAway`, `refusalReturnsImmediately`, `cameraReportDoesNotShortenWait`, `repeatedCameraReportsDoNotShortenOrExtendWait`, `cameraReportThenPictureStillReturnsPicture`
- `gradle --offline --max-workers=1 :app:lintDebug` **오류 0건**(경고 47건, 0.9.18과 같음), `:app:assembleDebug` 성공(`versionName 0.9.19`, `versionCode 46`), `apksigner verify` 로 이전 버전과 같은 디버그 서명 키(SHA-256 `dbf4d2cd…a1ba1b3`) 확인
- APK: `/workspace/downloads/air-voice-ai-v0.9.19.apk` — **56,157,715바이트**(64MiB 상한보다 10,951,149바이트 아래), SHA-256 `aee5e30e18614693073794b1dcfd8b93175862b50990e2f3e0c0e3b0fb03bb1c`
- **실기기 미검증**: 실제 W630T 안경·폰에서 ① 촬영 명령 뒤 `0x73` type `0x02` 알림이 실제로 오는지(그리고 payload[5] 버스트 플래그가 1인지), ② 버스트 요청 `0xFD {01, FF, FF, 01, 00}` 에 W630T 펌웨어가 연속 push 로 응답하는지, ③ 응답형 write(`WRITE_TYPE_DEFAULT`)와 `AHEAD = 1` 순차 수신이 끊김 없이 끝까지 받아지는지는 설치 후 확인이 필요합니다.

### 검증 (0.9.18)

- `gradle --offline --max-workers=1 clean :app:testDebugUnitTest` **468개 전부 통과** (34개 클래스, 0.9.17의 470개에서 `GlassesCameraSpeedTest` 정리로 2개 감소), 실패 0·건너뜀 0
  - `GlassesCameraSpeedTest` (13개): `photoReadyWaitIsRestoredToFourSeconds`, `qualityToShutterGapIsRestoredTo250ms`, `transferStallIsRestoredTo3000msAndPipelineAheadIs4`, `stabilityLimitsAreUnchanged`, `pipelineWindowRequestsFourChunksAhead`, `pipelineWindowDoesNotGoPastKnownCount`, `pipelineWindowUsesAheadWhenCountIsUnknown`, `readyWaitEndsAfter4000msNot800ms`, `picturePacketReturnsRightAway`, `refusalReturnsImmediately`, `cameraReportDoesNotShortenWait`(보고 20ms 뒤·3,999ms 에도 WAIT, 4,000ms 에 DONE), `repeatedCameraReportsDoNotShortenOrExtendWait`, `cameraReportThenPictureStillReturnsPicture`
- `gradle --offline --max-workers=1 :app:lintDebug` **오류 0건**(경고 47건, 0.9.17와 같음), `:app:assembleDebug` 성공(`versionName 0.9.18`, `versionCode 45`), `apksigner verify` 로 이전 버전과 같은 디버그 서명 키(SHA-256 `dbf4d2cd…a1ba1b3`) 확인
- APK: `/workspace/downloads/air-voice-ai-v0.9.18.apk` — **56,155,963바이트**(64MiB 상한보다 10,952,901바이트 아래), SHA-256 `a04d14e9b27a1cb9a175c1b5d63c571dad5ab50f9a607792840df19a480e96c8`
- **실기기 미검증**: 실제 W630T 안경·폰에서 `[📸 찍어서 물어보기]` 가 `3/4 사진 받는 중... (1/6)` 뒤 끊김 없이 끝까지 받아지는지는 설치 후 확인이 필요합니다.

### 검증 (0.9.17)

- `gradle --offline --max-workers=1 clean :app:testDebugUnitTest` **470개 전부 통과** (0.9.16과 같은 수), 실패 0·건너뜀 0
  - `GlassesCameraSpeedTest` (15개): `transferStallIs2500msAndPipelineAheadIs4`(AHEAD 4·TRANSFER_STALL_MS 2,500ms), `pipelineWindowRequestsFourChunksAhead`(`windowEnd(0,33,true)=4`·`(4,33,true)=8`·`(8,33,true)=12`), `pipelineWindowDoesNotGoPastKnownCount`, `pipelineWindowUsesAheadWhenCountIsUnknown`(`(0,0,false)=4`·`(4,0,false)=8`·`(7,0,false)=11`), `ReadyWait` 800ms·150ms 시험 그대로 통과
- `gradle --offline --max-workers=1 :app:lintDebug` **오류 0건**(경고 47건, 0.9.16과 같음), `:app:assembleDebug` 성공(`versionName 0.9.17`, `versionCode 44`), `apksigner verify` 로 이전 버전과 같은 디버그 서명 키(SHA-256 `dbf4d2cd…a1ba1b3`) 확인
- APK: `/workspace/downloads/air-voice-ai-v0.9.17.apk` — **56,156,079바이트**(64MiB 상한보다 10,952,785바이트 아래), SHA-256 `6ececb7b223f61fcf62147c693f748b0b2d5baa7c54b1ffa729da7597c9ad3bb`
- **실기기 미검증**: 실제 W630T 안경·폰에서 `[📸 찍어서 물어보기]` 가 `1/6조각`·`1/10조각` 없이 끝까지 받아지는지는 설치 후 확인이 필요합니다.

### 검증 (0.9.16)

- `gradle --offline --max-workers=1 clean :app:testDebugUnitTest` **470개 전부 통과** (0.9.15의 451개 + `GlassesCameraSpeedTest` 15개 + `GeminiPhotoAskTest` 4개), 실패 0·건너뜀 0
  - `GlassesCameraSpeedTest` (15개): `photoReadyWaitIsShortenedFromFourSecondsTo800msOrLess`, `qualityToShutterGapIs100ms`, `cameraReportGraceIsWithin150ms`, `transferStallIs1800msAndPipelineAheadIs8`, `stabilityLimitsAreUnchanged`, `pipelineWindowRequestsEightChunksAhead`, `pipelineWindowDoesNotGoPastKnownCount`, `pipelineWindowUsesAheadWhenCountIsUnknown`, `readyWaitEndsAfter800msNotFourSeconds`, `picturePacketReturnsRightAway`, `refusalReturnsImmediately`, `cameraReportShortensWaitTo150ms`, `cameraReportThenPictureStillReturnsPicture`, `cameraReportGraceNeverExtendsPast800msDeadline`, `secondCameraReportDoesNotExtendGrace`
  - `GeminiPhotoAskTest` 추가 4개: `requestBodyCarriesThinkingBudgetZeroOnlyFor25Models`, `sentRequestFor25ModelIncludesThinkingBudgetZeroAnd20DoesNot`, `thinkingConfigRejectedWith400RetriesSameModelWithoutItAndSucceeds`, `badRequestOn20ModelIsNotRetried` (갱신: `badRequestOn25ModelRetriesOnceWithoutThinkingConfigThenShowsError`)
- `gradle --offline --max-workers=1 :app:lintDebug` **오류 0건**(경고 47건, 0.9.15와 같음), `:app:assembleDebug` 성공(`versionName 0.9.16`, `versionCode 43`), `apksigner verify` 로 이전 버전과 같은 디버그 서명 키(SHA-256 `dbf4d2cd…a1ba1b3`) 확인
- APK: `/workspace/downloads/air-voice-ai-v0.9.16.apk` — **56,156,091바이트**(64MiB 상한보다 10,952,773바이트 아래), SHA-256 `313da168344a98c5febc092d2fe2f5a8cc96e970262b470b689920149e2c5758`
- **실기기 미검증**: 실제 W630T 안경·폰에서 `[📸 찍어서 물어보기]` 가 얼마나 빨라졌는지(촬영 대기 0.8초·카메라 보고 0.15초 뒤 조각 전송 시작, 1.8초 정지 시 재요청), 그리고 실기기에서 `gemini-2.5-flash` 가 `thinkingConfig: { thinkingBudget: 0 }` 을 받아들이는지(400 이면 자동으로 빼고 재시도)는 설치 후 확인이 필요합니다.

### 검증 (0.9.15)

- `gradle --offline --max-workers=1 :app:testDebugUnitTest` **451개 전부 통과** (0.9.14의 438개 + `VoiceEndCommandTest` 13개), 실패 0·건너뜀 0
  - `VoiceEndCommandTest` (13개, Robolectric): `promptMentionsEndPhrasesAndRequiresToolCall`, `endSessionToolDescriptionMentionsEndPhrasesAndRequiresToolCall`, `voiceEndTimeoutIsShorterThanBefore`, `clearEndCommandsAreDetected`, `lastSentenceOrCleanSuffixIsEnough`, `questionsNegativesAndExplanationsNeverEnd`, `clearCommandStartsPendingEndAndStopsAfterTimeout`, `fragmentedTranscriptPiecesTriggerEnd`, `questionTranscriptsDoNotEndThenClearCommandDoes`, `turnCompleteStopsSessionImmediatelyWhenEndPending`, `duplicateEndRequestsDoNotExtendTimeout`, `endSessionToolCallAloneStillWorks`, `transcriptWhenNotRunningDoesNothing`
- `gradle --offline --max-workers=1 :app:lintDebug` **오류 0건**(경고 47건, 0.9.14와 같음), `clean :app:assembleDebug` 성공(`versionName 0.9.15`, `versionCode 42`), `apksigner verify` 로 이전 버전과 같은 디버그 서명 키(SHA-256 `dbf4d2cd…a1ba1b3`) 확인
- APK: `/workspace/downloads/air-voice-ai-v0.9.15.apk` — **56,155,079바이트**(64MiB 상한보다 10,953,785바이트 아래), SHA-256 `34a850811eb911d02264c0ca9bc75bbc7e2dd563510ed778ccff096de8efaa7b`
- **실기기 미검증**: 실제 W630T 안경·폰에서 "대화 종료" / "대화 끝내줘" 라고 말했을 때 ① Gemini 가 말로만 답하지 않고 `end_session` 을 부르는지 ② 도구를 부르지 않아도 입력 자막으로 4.5초 안에(마지막 인사가 오면 바로) 대화가 종료되고 노트가 저장되는지는 설치 후 확인이 필요합니다.

### 검증 (0.9.14)

- `gradle --offline --max-workers=1 :app:testDebugUnitTest` **438개 전부 통과** (0.9.13의 413개 + `MediaSessionKeyTest` 25개), 실패 0·건너뜀 0
  - `MediaSessionKeyTest` (25개, Robolectric): `buildPlaybackStatePlayingMatchesMediaRouterRequirements`, `buildPlaybackStateIdleIsPausedWithPlayActions`, `idleActivityAppliesPausedPlaybackState`, `runningActivityAppliesPlayingPlaybackState`, `playbackStateFollowsSessionStatusChanges`, `headsethookDuringAiSpeechBargesInWithoutStoppingSession`, `mediaPlayPauseDuringAiSpeechBargesInWithoutStoppingSession`, `mediaPauseDuringAiSpeechBargesIn`, `mediaPlayDuringAiSpeechBargesIn`, `mediaStopDuringAiSpeechBargesIn`, `headsethookWhenQuietStopsLive`, `mediaPlayPauseWhenQuietStopsLive`, `mediaPauseWhenQuietStopsLive`, `mediaStopWhenQuietStopsLive`, `onStopCallbackAlsoStopsLive`, `headsethookWhenIdleStartsLive`, `mediaPlayPauseAndPlayWhenIdleStartLive`, `pauseAndStopWhenIdleDoNothingButAreConsumed`, `actionUpIsIgnoredWhileAiIsSpeaking`, `actionUpIsIgnoredWhileIdle`, `repeatedKeyDownIsIgnoredWhileAiIsSpeaking`, `repeatedKeyDownIsIgnoredWhileQuiet`, `unknownKeyCodeIsNotHandled`, `missingKeyEventDoesNotCrashOrConsume`, `statusAfterBargeInKeepsPlayingPlaybackState`
- `gradle --offline --max-workers=1 :app:lintDebug` **오류 0건**(경고 47건, 0.9.13과 같음), `clean :app:assembleDebug` 성공(`versionName 0.9.14`, `versionCode 41`), `apksigner verify` 로 이전 버전과 같은 디버그 서명 키(SHA-256 `dbf4d2cd…a1ba1b3`) 확인
- APK: `/workspace/downloads/air-voice-ai-v0.9.14.apk` — **56,152,879바이트**(64MiB 상한보다 10,955,985바이트 아래), SHA-256 `b8f1d64d3be4646d04b1476d638d62416811d8bcf7776655f54a1294df3671bb`
- **실기기 미검증**: 실제 W630T 안경 다리 터치가 `KEYCODE_HEADSETHOOK`/`KEYCODE_MEDIA_PLAY_PAUSE` 등으로 우리 `MediaSession` 에 도착하는지(유튜브로 넘어가지 않는지), AI 말 중에는 말만 끊고 조용할 때는 대화를 종료하는지는 설치 후 확인이 필요합니다.

### 검증 (0.9.13)

- `gradle --offline --max-workers=1 :app:testDebugUnitTest` **413개 전부 통과** (0.9.12의 401개 + `BargeInTest` 12개), 실패 0·건너뜀 0
  - `BargeInTest` (12개, Robolectric): `stoppedSessionCannotBargeInOrReportSpeaking`(running=false 거절), `modelSpeakingBargeInFlushesUnlocksAndKeepsSessionRunning`(재생 큐 비움·업링크 즉시 해제·running 유지·상태 알림), `echoTailCountsAsSpeakingAndBargeInCancelsDelayedRelease`(꼬리 중에도 말하는 중, 지연 해제 취소), `activePlaybackAloneCountsAndBargeInClearsQueuedAudio`(재생 큐·마지막 쓰기 꼬리만으로 판정), `bargeInClosesOpenAiLineAndNextOutputStartsFresh`, `bargeInResetsInterpreterTurnAndOutputRouteLock`, `bargeInStatusIsShownBrieflyThenReturnsToLiveConversation`, `bargeInButtonIsHiddenWhileIdle`, `bargeInButtonVisibleWhileRunningAndClickInterruptsWithoutStoppingSession`, `mediaPlayAndPauseBargeInWhileAiIsSpeakingWithoutStoppingSession`, `mediaPauseEndsSessionWhenAiIsNotSpeaking`, `mediaPlayEndsSessionWhenAiIsNotSpeaking`
- `gradle --offline --max-workers=1 :app:lintDebug` **오류 0건**(경고 47건, 0.9.12와 같음), `clean :app:assembleDebug` 성공(`versionName 0.9.13`, `versionCode 40`), `apksigner verify` 로 이전 버전과 같은 디버그 서명 키(SHA-256 `dbf4d2cd…a1ba1b3`) 확인
- APK: `/workspace/downloads/air-voice-ai-v0.9.13.apk` — **56,151,399바이트**(64MiB 상한보다 10,957,465바이트 아래), SHA-256 `0d04a569065367647b7b1f412f17b0d6fb0388433498655cca2bfdc3d6427379`
- **실기기 미검증**: 실제 W630T 안경 다리 터치가 MediaSession `onPlay`/`onPause` 로 들어와 AI 말 중에는 말만 끊고 조용할 때는 대화를 종료하는지, [✋ 말 끊기] 뒤 즉시 말했을 때 Gemini 가 이전 말을 멈추고 새 차례로 답하는지는 설치 후 확인이 필요합니다.

### 검증 (0.9.12)

- `gradle --offline --max-workers=1 :app:testDebugUnitTest` **401개 전부 통과** (0.9.11의 398개 + `EchoFixTest` 2개 + `TranscriptTurnTest` 1개), 실패 0·건너뜀 0
  - `EchoFixTest` (14개): **`isOpenEarGlassesDetectsGlassesButNotEarbuds`** — W630T_A3E2 · AG66 · HeyCyan · EyeVue · Cyan · Smart Glasses · 저장한 안경 이름/주소/짧은 별칭 · routedToGlasses=true 는 참, Galaxy Buds3 Pro · AirPods · AirPods Pro 2 · 빈 값은 거짓; **`openEarGlassesStayMutedEvenWhenFullDuplexPrefIsOn`** — 풀듀플렉스 켬에서 W630T A2DP 는 modelSpeaking·echoTail 중 잠금, Galaxy Buds 는 열림
  - `TranscriptTurnTest` (12개): **`openEarGlassesA2dpStaysMutedEvenWithFullDuplexPref`** — Robolectric A2DP 장치 제품명을 W630T_A3E2 → AG66 → "My Glasses"(저장한 안경 이름) → Galaxy Buds3 Pro 로 바꾸며 `Prefs.fullDuplex=true` 에서 서비스 `onModelAudio`·`onTurnComplete` 가 안경에서는 업링크를 잠그고 버즈에서는 연다
- `gradle --offline --max-workers=1 :app:lintDebug` **오류 0건**(경고 47건, 0.9.11과 같음), `clean :app:assembleDebug` 성공(`versionName 0.9.12`, `versionCode 39`), `apksigner verify` 로 이전 버전과 같은 디버그 서명 키(SHA-256 `dbf4d2cd…a1ba1b3`) 확인
- APK: `/workspace/downloads/air-voice-ai-v0.9.12.apk` — **56,149,639바이트**(64MiB 상한보다 10,959,225바이트 아래), SHA-256 `e2cb24c9b89867019c9fa7cfff7fab3d648c3ed7b09cc6c546d3f2c05dc20154`
- **실기기 미검증**: 실제 W630T/AG66 안경에서 풀듀플렉스를 켠 채 AI 말 중·꼬리에 마이크가 잠기는지, `NoiseSuppressor` 가 실제로 붙어 소음이 줄어드는지는 설치 후 확인이 필요합니다.

### 검증 (0.9.11)

- `gradle --offline --max-workers=1 testDebugUnitTest` **398개 전부 통과** (0.9.10의 395개 + `EchoFixTest` 2개 + `TranscriptTurnTest` 1개), 실패 0·건너뜀 0
  - `EchoFixTest` (12개): 기존 폰 스피커·안경 라우팅·강제 스피커·통역 상대·꼬리·가드 시험 유지; **`bluetoothOutputNoLongerDisablesEchoMuteByDefault`** — routedToGlasses=false + bluetoothEarphones=true(A2DP 안경)에서 기본은 modelSpeaking·echoTail 중 잠금, `fullDuplexOptIn=true` 일 때만 해제; **`a2dpGlassesEchoMuteCoversEveryOutputAndTail`** — 발화/발화+꼬리/꼬리/종료/가드 및 `playbackMute` 조합; **`fullDuplexPrefDefaultsOff`** — `Prefs.fullDuplex` 기본 false·저장/해제
  - `TranscriptTurnTest` (11개): **`a2dpGlassesWithoutScoStillMuteUplinkDuringModelSpeech`** — Robolectric A2DP 장치로 `engine.isBluetoothOutputActive()=true`·`isGlassesRoute()=false` 재현 → `onModelAudio` 뒤 `engine.isUplinkMuted()=true`, `onTurnComplete` 뒤에도 `true`, 발화·꼬리 종료 뒤 `false`, `Prefs.fullDuplex(true)` 때만 `false`
  - `RoutingFixTest` (21개): 이어폰·A2DP 출력도 기본은 발화 중 잠금(풀듀플렉스 선택 시에만 해제)으로 기대값 갱신
- `gradle --offline --max-workers=1 lintDebug` **오류 0건**(경고 47건, 0.9.10과 같음), `clean assembleDebug` 성공(`versionName 0.9.11`, `versionCode 38`), `apksigner verify` 로 이전 버전과 같은 디버그 서명 키(SHA-256 `dbf4d2cd…a1ba1b3`) 확인
- APK: `/workspace/downloads/air-voice-ai-v0.9.11.apk` — **56,148,435바이트**(64MiB 상한보다 10,960,429바이트 아래), SHA-256 `fef5872ba0a6563c0a5e7010441da4db9e455e08e9ad08fa7b693288a3bb1cd7`
- **실기기 미검증**: 실제 W630T/AG66 안경을 A2DP·SCO 로 연결해 AI 가 말하는 동안 마이크가 잠겨 `나: …` 반복이 사라지는지는 설치 후 확인이 필요합니다.

### 검증 (0.9.10)

- `gradle --offline --no-daemon :app:testDebugUnitTest` **395개 전부 통과** (0.9.9의 381개 + `AudioBufferTest` 4개 + `TranscriptTurnTest` 10개), 실패 0·건너뜀 0
  - `AudioBufferTest` (29개): `DRAIN_IDLE_TIMEOUT_MS=450`·`DRAIN_POLL_STEP_MS=40`; **`drainWaitsThrough220msGapWithoutExiting`** — 220ms 틈에도 빠져나가지 않고 두 조각을 순서대로 쓰며(둘째 조각 120ms 안), 450ms 뒤에 끝난다; **`playbackActiveWhileThreadPlayingOrQueueHasChunks`** — 재생 스레드(comm/media)·큐(comm/media) 어느 것이든 활성이면 참, 다 비면 거짓; **`playbackActiveKeepsTailAfterLastWrite`** — 꼬리 1100ms(≥ AudioTrack 1.0초) 안이면 참·정확히 꼬리 시각부터 거짓; **`engineIsPlaybackActiveReflectsQueuePlayingAndLastWrite`** — 실제 `AudioEngine.isPlaybackActive` 가 `commQueue`·`commPlaying`·`mediaPlaying`·`lastWriteAtMs` 를 반영
  - `TranscriptTurnTest` (10개, Robolectric): `TranscriptLines` 네 시험(한 차례 합치기·turnComplete 뒤 새 줄·`나:` 줄이 열린 AI 줄을 닫음·빈 조각/clear); `serviceMergesOutputChunksPerTurnAndDispatchesContinuations`(첫 조각 `onOutputText`, 나머지 `onOutputTextContinuation`, `sessionText` 한 줄, `turnComplete`·`onInputTranscript` 뒤 새 줄); `interruptedClosesOpenAiLineSoNextTurnStartsFresh`; `noteSavesEachAiTurnAsOneLine`(`NoteStore` 파일에 `나: …\nAI: …\n` 한 줄); `mainActivityAppendsContinuationToSameAiLine`(대화창 `AI: …` 한 줄); **`uplinkStaysMutedUntilQueuedStoryAudioFinishesPlaying`** — `turnComplete` 가 먼저 와도 `commQueue` 에 소리가 남아 있으면 꼬리 1.1초 뒤에도·1초 더 지나도 `echoTail`·업링크 잠금 유지(250ms 재확인), 큐를 비우면 다음 확인에서 해제; **`uplinkStaysMutedThroughTailAfterLastWrite`** — 마지막 쓰기 뒤 꼬리 동안은 잠금 유지, 꼬리+250ms 확인 뒤 해제
- `gradle --offline --no-daemon :app:lintDebug` **오류 0건**(경고 47건, 0.9.9와 같음), `clean :app:assembleDebug` 성공(`versionName 0.9.10`, `versionCode 37`), `apksigner verify` 로 이전 버전과 같은 디버그 서명 키(SHA-256 `dbf4d2cd…a1ba1b3`) 확인
- APK: `/workspace/downloads/air-voice-ai-v0.9.10.apk` — **56,146,935바이트**(64MiB 상한보다 10,961,929바이트 아래), SHA-256 `1ac8fe8f9ed5011f73592e34c5ecbc9caa9458258b1df590d47a1b3af9c7aed3`
- **실기기 미검증**: 실제 W630T/폰에서 ① 말 중간에 끊기지 않고 이어 들리는지, ② 30초 동화 같은 긴 답변이 끝날 때까지 마이크가 열리지 않아 `나:` 자기 끊김이 없는지, ③ 대화창·노트의 `AI:` 자막이 한 차례에 한 줄인지는 설치 후 확인이 필요합니다.

### 검증 (0.9.9)

- `gradle --offline --max-workers=1 :app:testDebugUnitTest` **381개 전부 통과** (0.9.8의 376개 + `AudioBufferTest` 5개 추가), 실패 0·건너뜀 0
  - `AudioBufferTest` (25개): **`writePcmRetriesZeroWriteAndSucceedsWithoutKillingPlayback`** — `AudioTrack.write()` 가 두 번 0 을 돌려준 뒤 1,920바이트를 다 쓰면 `writePcm()` 이 `true`(재생 스레드 유지)이고 세 번째 호출에서 조각 전체를 쓴다; **`interruptGenerationChangeDuringZeroRetryKeepsPlaybackThreadAlive`** — 0 재시도 중 `interruptGeneration` 이 바뀌면 재시도 한도(200ms)를 기다리지 않고 150ms 안에 `true` 로 빠져나온다; **`writePcmSkipsChunkButKeepsThreadAliveWhenZeroRetriesRunOut`** — 계속 0 이어도 `true`, 호출 수 = `WRITE_RETRY_MAX + 1`(21), 상수 20·10ms; **`negativeWriteErrorRecoversWithoutKillingPlaybackThread`** — `ERROR_DEAD_OBJECT`(-6) 뒤 `recover()` 호출·`true`, 다음 조각 정상 쓰기; **`writePcmReturnsFalseOnlyWhenRunningStopped`** — `running=false` 일 때만 `false`·쓰기 미호출
- `gradle --offline --max-workers=1 :app:lintDebug` **오류 0건**(경고 47건, 0.9.8과 같음), `gradle --offline --max-workers=1 clean :app:assembleDebug` 성공(`versionName 0.9.9`, `versionCode 36`), `apksigner verify` 로 이전 버전과 같은 서명 키(SHA-256 `dbf4d2cd…a1ba1b3`) 확인
- APK: `/workspace/downloads/air-voice-ai-v0.9.9.apk` — **56,145,023바이트**(64MiB 상한보다 10,963,841바이트 아래), SHA-256 `58d2f5a62025fb36a754dd5bb4613d8452ea4b406a46ce99499c4d0b93ecca48`
- **실기기 미검증**: 실제 W630T/폰에서 블루투스 SCO 경로로 대화할 때 목소리가 끊기지 않고 계속 나오는지, 사용자가 말로 끊을 때(인터럽트) 예전처럼 바로 멈추는지는 설치 후 확인이 필요합니다.

### 검증 (0.9.8)

- `gradle --offline --max-workers=1 :app:testDebugUnitTest` **376개 전부 통과** (0.9.7의 374개 + `AudioBufferTest` 2개 추가), 실패 0·건너뜀 0
  - `AudioBufferTest` (20개): `TRACK_BUFFER_BYTES=48000`(1.0초)·`outputBufferBytes` 최소 48,000바이트(큰 minBuffer 에서는 4배)·`JITTER_PREBUFFER_BYTES=14400`(300ms)·`JITTER_PREBUFFER_MAX_WAIT_MS=180`·`DRAIN_IDLE_TIMEOUT_MS=150`·`DRAIN_POLL_STEP_MS=40`; `collectBurst` 가 이미 쌓인 조각으로 14,400바이트 목표를 넘어 멈추는지; **`drainContinuesAcrossBriefGapWithoutDroppingChunks`** — 60ms 틈을 사이에 둔 세 조각이 drain 을 빠져나오지 않고(다음 말로 넘어가지 않고) 순서대로 쓰이고, 틈 뒤 조각이 도착하자마자 100ms 안에 쓰이며, 150ms 넘게 비면 끝나는지; **`drainStopsPromptlyWhenInterruptGenerationChanges`** — 대기 중 세대 번호가 바뀌면 유휴 한도(150ms)까지 기다리지 않고 120ms 안에 빠져나와 아무 조각도 쓰지 않는지
- `gradle --offline --max-workers=1 :app:lintDebug` **오류 0건**(경고 47건, 0.9.7과 같음), `gradle --offline --max-workers=1 clean :app:assembleDebug` 성공(`versionName 0.9.8`, `versionCode 35`), `apksigner verify` 로 이전 버전과 같은 서명 키(SHA-256 `dbf4d2cd…a1ba1b3`) 확인
- APK: `/workspace/downloads/air-voice-ai-v0.9.8.apk` — **56,144,391바이트**(64MiB 상한보다 10,964,473바이트 아래), SHA-256 `7d3b1fae50d17a57b65856db2dc6016419ceb8ceade892d136332a8b1baafe45`
- **실기기 미검증**: 실제 W630T/폰에서 긴 AI 답변이 중간에 툭툭 끊기지 않고 이어 들리는지, 사용자가 말로 끊을 때(인터럽트) 예전처럼 바로 멈추는지는 설치 후 확인이 필요합니다.

### 검증 (0.9.7)

- `gradle --offline --max-workers=1 :app:testDebugUnitTest` **374개 전부 통과** (0.9.6의 371개 + `AudioBufferTest` 3개 추가), 실패 0·건너뜀 0
  - `AudioBufferTest`: 모델 목록이 두 항목(`gemini-3.8-live`, `직접 입력`)뿐이고 제거된 세 모델이 없는지, 설정 화면 스피너 항목이 2개이며 기본값에서 직접 입력 칸이 숨겨지는지, 0번 저장 시 `gemini-3.8-live`·1번(직접 입력) 저장 시 입력한 이름이 저장되는지, 예전 `gemini-live-1` 저장값이 직접 입력 칸에 그대로 보이고 보존되는지
- `gradle --offline --max-workers=1 :app:lintDebug` **오류 0건**(경고 47건, 0.9.6과 같음), `gradle --offline --max-workers=1 clean :app:assembleDebug` 성공(`versionName 0.9.7`, `versionCode 34`), `apksigner verify` 로 이전 버전과 같은 서명 키(SHA-256 `dbf4d2cd…a1ba1b3`) 확인
- APK: `/workspace/downloads/air-voice-ai-v0.9.7.apk` — **56,143,687바이트**(64MiB 상한보다 10,965,177바이트 아래), SHA-256 `db8ac6d075356d54263470651648da42f957773013efe466302e9a8e46cd215d`
- **실기기 미검증**: 실제 폰 설정 화면에서 모델 드롭다운에 두 항목만 보이는지, `직접 입력` 을 고르면 입력 칸이 나타나는지는 설치 후 확인이 필요합니다.

### 검증 (0.9.6)

- `gradle --offline --max-workers=1 :app:testDebugUnitTest` **371개 전부 통과** (0.9.5의 353개 + `ModeSwitchGuardTest` 18개), 실패 0·건너뜀 0
  - `ModeSwitchGuardTest` (18개, Robolectric): 기본·자유·운전 프롬프트의 `언어 규칙(최우선)`·`한국어로만`, 음성 명령 안내의 금지 문장과 `일반 모드로`·`라이브 모드로`·`기본 모드로` → `free` 안내, `switch_mode`·`open_screen` 도구 설명의 "직접"·"절대 부르지 않는다"(막연한 `"모드 바꿔"` 없음), 저장된 문구에 한국어 고정 규칙 1회만 덧붙임·직접 문구 유지·이미 `한국어로만` 있으면 중복 안 함·빈 값이면 기본 프롬프트, 가드 순수 함수(자막 없음/빈 값 허용 · 일상 대화·일본어·영어 문장 거부 · 통역/자유/운전/라이브/일반/기본/꺼/영어 명령 허용), 서비스 통합(`switch_mode`·`open_screen(interpreter)` 가 최근 자막에 명령이 없으면 `rejected_no_user_request` 로 거부하고 모드·세션이 안 바뀜, 명령이 있으면 허용, 자막이 없으면 허용), 20초 지난 자막 만료, 예전 세대 `GatedListener` 콜백 무시·새 세대 정상 처리, `resetStateForRestart()` 가 말하기·잔향·차례·종료·자막 상태를 비움
- `gradle --offline --max-workers=1 :app:lintDebug` **오류 0건**(경고 47건, 0.9.5와 같음), `gradle --offline --max-workers=1 clean :app:assembleDebug` 성공(`versionName 0.9.6`, `versionCode 33`), `apksigner verify` 로 이전 버전과 같은 서명 키(SHA-256 `dbf4d2cd…a1ba1b3`) 확인
- APK: `/workspace/downloads/air-voice-ai-v0.9.6.apk` — **56,143,803바이트**(64MiB 상한보다 10,965,061바이트 아래), SHA-256 `4e2b96b9ffcd853ba2ef14ccba3dde0cf05e6273782c9927e094772acf29f599`
- **실기기 미검증**: 실제 W630T/폰에서 ① 자유 대화·운전 중 외국어로 답하지 않고 한국어로만 답하는지, ② 대화가 끊기거나 끊겨 들려도 통역 모드로 저절로 바뀌지 않고, 사용자가 "통역 모드로 바꿔줘"·"라이브 모드로 바꿔줘"라고 말할 때만 바뀌는지는 설치 후 확인이 필요합니다.

### 검증 (0.9.5)

- `gradle --offline --max-workers=1 :app:testDebugUnitTest` **353개 전부 통과** (0.9.4의 331개 + 22개), 실패 0·건너뜀 0
  - `CellularNetworkHelperTest` (7개, Robolectric): 요청이 `TRANSPORT_CELLULAR` + `NET_CAPABILITY_INTERNET` 이고 Wi-Fi 는 제외하는지, `acquire` 가 `requestNetwork` 로 비동기 요청·캐시(`onAvailable`/`onLost`/`onUnavailable`)하고 두 번 불러도 하나만 등록하며 `release` 로 해제하는지, OkHttp 배선(`CellularSocketFactory`·`CellularDns`)이 셀룰러 소켓 팩토리와 DNS 를 쓰는지, 셀룰러가 없으면 기본 소켓 팩토리·시스템 DNS 로 떨어지는지, DNS 실패를 그대로 알리는지, `GeminiPhotoAsk.createHttpClient()`·`GeminiLiveClient.httpClient()` 가 이 배선을 쓰는지
  - `RtspReconnectTest` (7개, Robolectric): 일시적 끊김 분류(`Software caused connection abort`·`Connection reset`·`ECONNRESET`·`Broken pipe`·`연결이 닫혔습니다`·`안경 RTSP 스트림이 끊어졌습니다`, `describeError` 결과 포함)와 비일시적 실패(404·SDP 실패·디코더 오류·12초 무응답) 구분, RTSP 주소에서 host·port 추출(`hostOf`), `ReconnectPolicy` 최대 3회·500ms 간격·3회 뒤 중단, 데이터 경로가 끊기면 중단, 처음부터 네트워크가 없거나 비일시적 이유면 재시도 안 함, 성공 뒤 횟수 초기화
  - `GlassesLiveLookAnswerTest` (8개, Robolectric): 실시간 화면 중 `look_and_answer` 가 BLE 정지 사진 촬영(`GlassesCamera.isBusy()` 가 참이 되는지)을 시작하지 않고 `안경이 사진을 보내지 않았습니다` 라이브 오류·1/4~4/4 사진 진행도 나오지 않으며 최신 실시간 프레임을 질문과 함께 다시 보내고 `live_video_streaming` 도구 응답을 돌려주는지, 프레임이 없거나 라이브가 아직 준비 안 됐어도 오류 없이 같은 응답을 주는지, `askPhoto()` 공개 경로의 같은 가드, `announceGlassesStream()` 의 `look_and_answer` 금지 안내, 세션 종료 뒤 캐시 프레임을 버리는지 (기존 `GlassesLiveFrameServiceTest` 의 안내 시험에도 `look_and_answer` 문구 확인 추가)
- `gradle --offline --max-workers=1 :app:lintDebug` **오류 0건**(경고 47건, 0.9.4와 같음), `gradle --offline --max-workers=1 clean :app:assembleDebug` 성공(`versionName 0.9.5`, `versionCode 32`), `apksigner verify` 로 이전 버전과 같은 서명 키(SHA-256 `dbf4d2cd…a1ba1b3`) 확인
- APK: `/workspace/downloads/air-voice-ai-v0.9.5.apk` — **56,139,467바이트**(64MiB 상한보다 10,969,397바이트 아래), SHA-256 `fb92ef1a0a1aa7620bc4ce400d10094aa2eb1e8b8a63337f6aee17bfb505e7ed`
- **실기기 미검증**: 실제 W630T_A3E2 + Z Fold 에서 ① 안경 핫스팟 중에도(집 Wi-Fi 가 켜져 있어도) [📸 이 장면 물어보기] 와 [🎙️ 라이브 대화] 가 5G/LTE 로 나가 답이 오는지(진단의 `5G/LTE 우회 네트워크` 줄), ② `Software caused connection abort` 같은 일시적 끊김 뒤 자동 재연결로 영상이 이어지는지, ③ 라이브 중 "이거 뭐야" 처럼 말했을 때 `안경이 사진을 보내지 않았습니다` 오류 없이 최신 실시간 화면으로 답하는지는 설치 후 확인이 필요합니다.

### 검증 (0.9.4)

- `gradle --offline --max-workers=1 :app:testDebugUnitTest` **331개 전부 통과** (0.9.3의 316개 + `GlassesRtspPlayerTest` 13개 + `GlassesLivePreviewUiTest` 1개 + `EchoFixTest` 순증 1개), 실패 0·건너뜀 0
  - `GlassesRtspPlayerTest` (13개, Robolectric): 빈 메시지·공백 메시지·`CodecException`·중첩 원인에서도 빈 오류 문구가 나오지 않음(`formatDecoderError`), `CodecException` 의 `errorCode`/`recoverable`/`transient`/`diagnosticInfo` 표시(`formatCodecError`, 실제 `CodecException` 인스턴스에서 값 읽기), 최종 실패 문구와 시도 횟수, 연속 3회 한도·화면 출력 뒤 연속 횟수 초기화·세션 12회 상한, 복구 뒤 키프레임까지 P 프레임 건너뜀(`DecoderRecovery`), 버퍼 초과 프레임 뒤 키프레임 대기, `1600×1200` + `KEY_MAX_INPUT_SIZE=1MiB` 디코더 포맷, `updateSurface` 교체·null, `GlassesLivePreviewActivity` 의 `configChanges`(screenSize·smallestScreenSize·screenLayout·orientation)
  - `EchoFixTest` (10개, 재작성): 폰 스피커 발화 중 잠금 유지, **오픈이어 안경 라우팅에서도 발화 중·잔향 꼬리 동안 잠금(0.9.4)**, 블루투스 이어폰 풀듀플렉스 유지, 폰 스피커 강제·통역 상대방 출력 잠금, 다른 앱 마이크 사용 중 잠금
  - `GlassesLivePreviewUiTest` (2개): 기존 오류·재시도·종료 시험 + `surfaceCreated`/`surfaceChanged`/`surfaceDestroyed` 콜백 뒤에도 액티비티가 살아 있음
- `gradle --offline --max-workers=1 :app:lintDebug` **오류 0건**(경고 47건, 0.9.3과 같음), `gradle --offline --max-workers=1 clean :app:assembleDebug` 성공(`versionName 0.9.4`, `versionCode 31`), `apksigner verify` 로 이전 버전과 같은 서명 키(SHA-256 `dbf4d2cd…a1ba1b3`) 확인
- APK: `/workspace/downloads/air-voice-ai-v0.9.4.apk` — **56,133,879바이트**(64MiB 상한보다 10,974,985바이트 아래), SHA-256 `0715e49c6049b45c5deec41836682b5a102e8c13aa6c8f5a3649dee281b3d1af`
- **실기기 미검증**: 실제 W630T_A3E2 + Z Fold 에서 ① 디코더 오류 뒤 키프레임 복구와 잘못된 해상도·오류 코드가 새 문구에 어떻게 찍히는지, ② 접기/펼치기·화면 꺼짐 뒤 Surface 재연결로 영상이 이어지는지, ③ 라이브 대화 중 제니 목소리 반복이 멈추고 안경 마이크 잠금 뒤 사용자가 다시 말을 걸면 정상 인식되는지는 설치 후 확인이 필요합니다.


## 🎙️ 찍어서 물어보기 → 라이브 대화 이어 가기 (0.8.8)

성식 님이 대화가 꺼진(대기 중) 상태에서 **[📸 찍어서 물어보기]** 를 누르면 Gemini REST 한 번으로 답하고 끝나던 흐름을, 사진을 찍은 뒤 **Gemini Live 대화를 자동으로 열어** 사진을 묻고 답을 들은 뒤에도 말로 계속 이어서 물어볼 수 있게 바꾸도록 지시했습니다("응, 한 번 해 줘 봐.").

### 동작

1. 대기 중 [📸 찍어서 물어보기] → MainActivity 가 `ACTION_START` + `EXTRA_PHOTO_QUESTION`(+ `EXTRA_ROUTE_GLASSES`)으로 `LiveSessionService` 를 부릅니다(대화 중이면 기존처럼 `service.askPhoto`).
2. 서비스가 안경 사진을 먼저 다 찍습니다(1~3단계, 갤러리 저장 포함). 이때는 Live 오디오(안경 통화 SCO/HFP·마이크)를 열지 않아 **사진 BLE 전송과 SCO 가 얽히지 않습니다**.
3. 사진이 오면 Gemini Live 세션(마이크·오디오 라우터·WebSocket)을 엽니다. `setupComplete` 로 `isReady()` 가 되면 `GeminiLiveClient.sendImage(jpeg, question)` 로 사진과 질문을 넣습니다.
4. 답은 Live 음성으로 안경 스피커로 나오고, 세션은 그대로 살아 있어 **말로 계속 물어볼 수 있습니다.** 화면에는 `4/4 라이브 대화로 답변 중 — 답을 들은 뒤 이어서 말로 물어보세요` 가 보이고, 대화 상태 줄은 `대화 중`(버튼 [대화 종료])이 됩니다. 첫 답이 나오면 `🎙️ 라이브 대화 중 — 이어서 말로 물어보세요` 로 바뀝니다.
5. Live 가 준비되지 못하면 — 시작 실패(마이크 없음 등)·연결 실패·끊김·**30초 시간 초과**(GeminiLiveClient 자체 25초 초기화 제한 + 안전 여유) · `sendImage` 실패 — 세션을 정리하고 **찍어 둔 사진으로 GeminiPhotoAsk(REST) 답변 + TTS** 폴백을 실행합니다. 사진은 버리지 않습니다.
6. 촬영 도중 [대화 종료]·서비스 정리 시에는 기다리던 전환을 취소합니다(폴백도 하지 않음). 호출어 대기 중 사진→라이브 전환이 대화를 열고 있으면 호출어가 대화를 가로채지 않습니다.

### 수정 내용

- **`app/src/main/java/com/kangseongsig/w630t/PhotoLiveHandoff.java`** (신규): 사진 → Live 연결 → 사진 넣기 → 이어서 대화 / REST 폴백을 맡는 순수 자바 상태 기계(`IDLE → CAPTURING → CONNECTING → SENT | FALLBACK | ERROR`). 안드로이드 객체 없이 시험할 수 있게 `Capture`·`Live`·`Fallback`·`Timer`·`Ui` 인터페이스로 분리했습니다.
  - 사진이 오면 `CONNECTING` 으로 가며 준비 대기 타이머(`DEFAULT_READY_TIMEOUT_MS=30,000`)를 겁니다.
  - `onLiveReady()` → `sendImage(jpeg, question)` 성공 시 `SENT`(세션 유지). `live.start()` 가 실패하거나, 이미 준비된 세션이면(`isReady()`) 즉시 전송합니다.
  - `onLiveFailed(reason)`· 타임아웃·`sendImage` 실패 시 `FALLBACK`: `live.stop()` 후 `fallback.askRest(jpeg, question)` 을 한 번만 부릅니다. 끝난 뒤의 늦은 준비·끊김·타임아웃은 무시합니다.
  - `cancel()` 은 아직 사진을 기다리거나 연결 중일 때만 버립니다.
- **`app/src/main/java/com/kangseongsig/w630t/LiveSessionService.java`**
  - `EXTRA_PHOTO_QUESTION` 추가. `ACTION_START` 와 함께 오면 `startPhotoLiveAsk(question)` 로 사진→라이브 전환을 시작합니다(이미 대화 중이면 기존 `askPhoto`).
  - `PhotoLiveHandoff` 의 부품 연결: `handoffCapture`(PhotoAsk.capture) · `handoffLive`(startSession/client.sendImage/stopSession) · `handoffFallback`(PhotoAsk.askRest) · `handoffTimer`(메인 Handler) · `handoffUi`(4단계 이상은 사진 진행 줄·알림만 갱신해 Live 상태 문구를 가리지 않음).
  - `liveListener.onReady()` 에서 대기 중 전환이 있으면 `onLiveReady()` 로 사진을 전송하고 성공 시 `photoLiveNoticePending` 을 세워 두어, 첫 `onOutputTranscript` 때 `🎙️ 라이브 대화 중 — 이어서 말로 물어보세요` 로 안내를 바꿉니다.
  - `liveListener.onDisconnected(reason)` 에서 대기 중 전환이면 `onLiveFailed(reason)` 로 폴백을 넘기고, 세션 시작 실패(마이크 없음) 경로는 `stopSession(true)` 로 전환 객체를 남겨 폴백할 수 있게 했습니다.
  - `stopSession(boolean keepHandoff)` 로 분리 — 사용자가 대화를 끊거나 서비스가 정리(`onDestroy`)될 때는 전환을 취소합니다. 호출어 감지(`onWakeDetected`)는 사진→라이브 전환이 먼저 대화를 열고 있으면 가로채지 않습니다.
  - 시험용 갈아 끼우기 훅 `testHandoffCapture`·`testHandoffLive`·`testHandoffFallback`·`testHandoffTimeoutMs` 와 `liveListener` 패키지 공개.
- **`app/src/main/java/com/kangseongsig/w630t/PhotoAsk.java`**: `capture(context, ui, PhotoReady)` 로 촬영(1~3단계 + 갤러리 저장)을 분리하고, 이미 찍은 사진을 REST 로 묻는 `askRest(context, jpeg, question, ui)` 를 공개했습니다. 기존 `ask()` 동작(대화 중이면 LiveSink, 아니면 REST)은 그대로입니다.
- **`app/src/main/java/com/kangseongsig/w630t/MainActivity.java`**: 대기 중 [📸 찍어서 물어보기] 는 API 키·권한을 확인한 뒤 `EXTRA_PHOTO_QUESTION` 으로 서비스를 시작합니다. 키가 없으면 설정 안내, 권한이 없으면 요청했다가 허용되면(`pendingPhotoLive`) 바로 이어서 시작합니다. 대화 중 동작은 기존 그대로입니다.
- **`app/src/main/res/values/strings.xml`**: `photo_live_prepare`·`photo_live_no_key`·`photo_live_need_permission` 추가, `main_photo_hint`·도움말 7) 사진으로 묻기 문구를 새 동작에 맞게 고쳤습니다.
- **`app/build.gradle`**: `versionName "0.8.8"`, `versionCode 26`. 패키지 `com.kangseongsig.w630t`·기존 디버그 서명키 유지.
- **`app/src/test/java/com/kangseongsig/w630t/PhotoLiveHandoffTest.java`** (신규 20개): 사진→Live 시작→준비 시 사진·질문 전송→대화 유지, 보낸 뒤 중복·끊김 무시, 이미 준비된 세션 즉시 전송, 동기 촬영 콜백, 빈 질문 기본값, 시작 실패·시간 초과·연결 끊김·전송 실패 시 REST 폴백(같은 JPEG·질문, 세션 정리, 한 번만), 늦은 준비·끊김·타임아웃 무시, 촬영 오류·바쁨·빈 사진, 취소(연결 중/전송 뒤/촬영 중 도착), 중복 시작 거부, 사진 전 준비 이벤트 무시.
- **`app/src/test/java/com/kangseongsig/w630t/PhotoIdleLiveTest.java`** (신규 6개, Robolectric): 대기 중 사진 버튼이 `ACTION_START` + `EXTRA_PHOTO_QUESTION` 인텐트를 보내는지(진행 문구 포함), 키가 없으면 설정 화면으로 가고 서비스를 부르지 않는지, 권한 허용 뒤 전환이 이어서 시작되는지, 대화 중 화면(종료 버튼·라이브 진행 문구·대화창) 표시, 서비스가 사진→Live→`onReady` 시 사진·질문 전송 및 첫 답변 뒤 안내 변경, 연결 끊김·시간 초과 시 REST 폴백, 키가 없으면 오류를 알리고 서비스가 스스로 끝나는지.

### 검증 (0.8.8)

- `gradle --offline --max-workers=1 :app:testDebugUnitTest` **252개 전부 통과** (0.8.7의 227개 + `PhotoLiveHandoffTest` 20개 + `PhotoIdleLiveTest` 6개)
- `gradle --offline --max-workers=1 :app:lintDebug` **오류 0건**(경고 43건), `:app:assembleDebug` 성공(`versionName 0.8.8`, `versionCode 26`), `apksigner verify` 로 이전 버전과 같은 서명 키(SHA-256 `dbf4d2cd…a1ba1b3`) 확인
- APK: `/workspace/downloads/air-voice-ai-v0.8.8.apk` — 67,034,413바이트, SHA-256 `8e36995ce4a1a83df2bc2305f0f31c1e218cbd6c3b01a4fea978b3ca36f89e9e`
- **실기기 미검증**: W630T 에서 대기 중 [📸 찍어서 물어보기] → 라이브 대화 연결·사진 답변 음성·이어서 말로 묻기가 실제로 되는지는 실기기 설치 후 확인이 필요합니다.

## 🩹 사진 마지막 조각 재요청 보강 (0.8.7)

성식 님이 `에어 보이스 AI v0.8.6`에서 `[📸 찍어서 물어보기]`를 실행했을 때 `사진 전송이 끝나지 않았습니다 (32/33조각)` 오류가 발생했습니다. 마지막 1조각이 빠졌을 때의 복구·재요청을 보강했습니다.

### 수정 내용

- **`app/src/main/java/com/kangseongsig/w630t/GlassesCamera.java`**
  - **빠진 조각 직접 재요청**: 전송이 멈췄을 때(`frame == null`, 3초 `TRANSFER_STALL_MS`) 기존 `requestWindow`는 이미 지나간 번호를 다시 요청하지 않았습니다. 이제 전체 조각 수를 아는 상태라면 `HeyCyanProtocol.PictureAssembler.missingIndices(4)`로 아직 못 받은 번호를 앞에서부터 최대 4개 골라 `ble.write(HeyCyanProtocol.pictureRequestFrame(idx))`로 직접 다시 요청합니다(`GlassesCamera.Recovery.requestMissingPictures`). 재시도 상한(`Recovery.MAX_RECOVERIES`)은 8 → **12회**로 늘렸습니다.
  - **`total == 0` 세션 종료 응답 시에도 재요청**: 안경이 전송 세션을 닫았다고(`pictureCount() == 0`) 알려 올 때 기존에는 `receivedCount() == 0`일 때만 처음부터 다시 요청했습니다. 이제 `receivedCount() > 0 && !isComplete()`이면 `firstMissing()`을 바로 다시 요청합니다(`GlassesCamera.Recovery.requestFirstMissingPicture`). 빈 세션 상한(`MAX_EMPTY_SESSIONS`)은 12회로 두었습니다.
  - **EOI 완결 사진 살리기**: 모든 재시도 끝에도 `!assembler.isComplete()`이면, 받은 조각만 이어 붙인 `HeyCyanProtocol.normalizeJpeg(assembler.assemble())`이 이미 `FF D8 ... FF D9`를 갖추고 있고 `BitmapFactory.decodeByteArray`로 정상 디코딩되면 오류를 내지 않고 그 사진을 그대로 사용합니다(`GlassesCamera.Recovery.salvageClosedJpeg`). 마지막 1조각이 패딩만 담고 있던 경우 등을 살리기 위해서입니다.
- **`app/src/main/java/com/kangseongsig/w630t/HeyCyanProtocol.java`**: `PictureAssembler.missingIndices(int max)` 추가 — 아직 받지 못한 조각 번호를 앞에서부터 최대 `max`개 돌려줍니다(전체 수를 모르거나 다 받으면 빈 배열).
- **`app/build.gradle`**: `versionName "0.8.7"`, `versionCode 25`. 패키지 `com.kangseongsig.w630t`·기존 디버그 서명키 유지.
- **`app/src/test/java/com/kangseongsig/w630t/GlassesCameraRecoveryTest.java`** (신규 15개): `missingIndices` 순서·상한·빈 배열, 32/33에서 마지막 32번 조각만 직접 재요청, 한 번에 최대 4개 재요청, 완료·미지 상태에서는 직접 요청 없음, 재시도 상한 12회, `total == 0` 세션 종료 시 32/33에서 `firstMissing()` 재요청·중간 누락 재요청·받은 것 없음/완료 시 무시, 32/33에서 이미 `FF D8 ... FF D9`로 닫힌 사진 살리기, EOI 뒤 패딩 정규화 후 살리기, EOI 없는 32/33·디코딩 실패·완료된 조립기는 살리지 않음.

### 검증 (0.8.7)

- `gradle --offline --max-workers=1 :app:testDebugUnitTest` **227개 전부 통과** (0.8.6의 212개 + `GlassesCameraRecoveryTest` 15개)
- `gradle --offline --max-workers=1 :app:lintDebug` **오류 0건**(경고 46건), `:app:assembleDebug` 성공(`versionName 0.8.7`, `versionCode 25`), `apksigner verify`로 이전 버전과 같은 서명 키(SHA-256 `dbf4d2cd…a1ba1b3`) 확인
- **실기기 미검증**: W630T에서 32/33조각에 멈추던 사진이 재요청·EOI 살리기로 성공하는지는 실기기 설치 후 확인이 필요합니다.

## 🧮 수학 문제 사진 오류 수정 (0.8.6)

성식 님은 W630T로 수학 문제 사진을 찍어 물어볼 때 Gemini가 자주 에러를 낸다고 알려 주셨습니다. `GeminiPhotoAsk.java`를 확인한 결과 원인이 세 가지였습니다.

### 수정 내용

- **`app/src/main/java/com/kangseongsig/w630t/GeminiPhotoAsk.java`**
  - **원인 1 — thinking 토큰 + `maxOutputTokens=800` 부족**: 수학 문제 풀이처럼 답이 길어지는 질문에서 `gemini-2.5-flash`의 thinking 토큰이 800을 다 써 `parts`가 비고 `빈 답변이 왔습니다.` 에러가 났습니다. `maxOutputTokens`를 **4096**(`MAX_OUTPUT_TOKENS`)으로 늘리고, 읽기 타임아웃도 60초 → 90초로 여유를 두었습니다. `finishReason`이 `MAX_TOKENS`인데 본문 `text`가 비면 다음 모델로 폴백하고, 모두 실패하면 `답변이 길이 한도(MAX_TOKENS)에서 잘려 내용이 비었습니다`라고 명확히 안내합니다. thinking 요약(`part.thought=true`)은 답이 아니므로 건너뜁니다.
  - **원인 2 — `listModels` 순서 역전**: `models.add(0, model)` 때문에 `listModels()` 끝부분의 실험/미리보기 모델이 `gemini-2.5-flash`보다 앞에 끼어들었습니다. 이제 `orderedModels()`가 **검증된 기본 목록**(`gemini-2.5-flash` → `gemini-2.0-flash` → `gemini-flash-latest`)을 항상 앞순위에 두고, `listModels()`는 `image`·`preview`·`exp`·`robotics`·`computer-use`·`tts`·`live`·`embedding`·`imagen`·`veo`·`aqa`를 제외한 안정 모델(`generateContent` 지원)만 **뒤쪽에 추가**합니다. 기억된 모델이 실험용이면 기본 목록이 우선이고(안정 모델이면 맨 앞에 시도), 중복은 넣지 않습니다.
  - **원인 3 — 429/500/503 시 즉시 중단·불명확한 메시지**: 모델 하나가 일시적 `429`/`500`/`503`이나 빈 응답(MAX_TOKENS 포함)을 내면 `break`하지 않고 다음 모델로 넘어가 재시도합니다. 401/403 같은 인증 오류·400 잘못된 요청·안전 차단(`promptFeedback.blockReason`)은 모델을 바꿔도 같으므로 즉시 실패합니다. 최종 실패 시 Gemini JSON의 `error.message`를 함께 보여 줍니다(예: `Gemini 사용량 한도에 걸렸습니다 (HTTP 429). — <error.message>`).
  - 테스트를 위해 HTTP 두 갈래(GET 모델 목록, POST generateContent)를 `Transport` 인터페이스로 분리했습니다(`OkHttpTransport`가 실제 호출).
- **`app/build.gradle`**: `versionName "0.8.6"`, `versionCode 24`. 패키지 `com.kangseongsig.w630t`·기존 디버그 서명키 유지.
- **`app/src/test/java/com/kangseongsig/w630t/GeminiPhotoAskTest.java`** (신규 27개): 기본 모델 순서와 `listModels` 결과보다 앞선 순위, 실험/미리보기·전용 모델 제외, 실험용 기억 모델은 기본 목록 뒤·안정 기억 모델은 맨 앞, `maxOutputTokens >= 4096` 요청 본문, 429·500/503·빈 응답·MAX_TOKENS 빈 응답 시 다음 모델 폴백, 모든 모델 실패 시 `error.message` 노출, 401/403·400 즉시 실패, 안전 차단, thought 파트 건너뜀, API 키 없음 안내.

### 검증 (0.8.6)

- `gradle --offline --max-workers=1 :app:testDebugUnitTest` **212개 전부 통과** (0.8.5의 185개 + `GeminiPhotoAskTest` 27개)
- `gradle --offline --max-workers=1 :app:lintDebug` **오류 0건**(경고 46건, 새 코드 경고 없음), `:app:assembleDebug` 성공(`versionName 0.8.6`, `versionCode 24`), `apksigner verify`로 이전 버전과 같은 서명 키(SHA-256 `dbf4d2cd…a1ba1b3`) 확인
- **실기기 미검증**: W630T에서 수학 문제 사진 질문이 에러 없이 답을 받는지는 실기기 설치 후 확인이 필요합니다.

## 🔊 대기 중 찍어서 물어보기 답장 안경 출력 (0.8.5)

성식 님이 v0.8.4 실기기(W630T)에서 `[📸 찍어서 물어보기]`로 사진 인식과 답변까지 성공했으나, 대기 중 상태에서 답장을 읽어 줄 때 **블루투스 안경이 아니라 폰 스피커로** 나오는 것을 확인했습니다. Live 대화가 꺼져 있으면 `AudioRouter`(블루투스 SCO/`setCommunicationDevice`)가 시작되지 않아, `USAGE_VOICE_COMMUNICATION` 인 TTS 가 안경으로 가지 못한 것입니다.

### 수정 내용

- **`app/src/main/java/com/kangseongsig/w630t/TtsReader.java`**
  - 발화할 때 `LiveSessionService.isRouteActive()`(Live 대화의 `AudioRouter` 가 경로를 잡고 있는지)를 확인합니다. 대화 중이면 기존처럼 `USAGE_VOICE_COMMUNICATION` 으로만 읽고 Live 경로를 건드리지 않습니다.
  - 대기 중이고 “안경으로 대화하기”(`Prefs.routeGlasses`)가 켜져 있으며 `AudioRouter.hasConnectedGlasses(...)` 가 참이면, **임시 `AudioRouter`** 를 만들어 `start(true, Prefs.glassesAddress, null)` 로 안경 통화 경로를 잡습니다.
  - SCO 워밍업으로 앞부분이 잘리지 않게 `GLASSES_WARMUP_MS`(450ms) 뒤에 `USAGE_VOICE_COMMUNICATION` 으로 `tts.speak()` 합니다.
  - `UtteranceProgressListener` 의 `onDone`/`onError`/`onStop`, 안전 타임아웃(`20초 + 글자당 180ms`, 최대 180초), `stop()`, `shutdown()` 에서 임시 라우터를 즉시 `stop()` 해 `MODE_NORMAL`·통화 기기·`audioModeOwned` 를 원복합니다. 옛 발화의 늦은 콜백은 utteranceId 가 달라 무시합니다.
  - 안경이 없거나 설정이 꺼져 있거나 경로를 못 잡으면 `USAGE_MEDIA` 로 읽습니다 → 블루투스 이어폰이 있으면 이어폰으로, 없으면 폰 아래쪽 스피커로.
- **`app/src/main/java/com/kangseongsig/w630t/AudioRouter.java`**
  - `hasConnectedGlasses(Context, preferredAddress)` 추가: 저장된 안경 주소 또는 HeyCyan 계열 이름의 HFP 기기가 연결돼 있고(안드로이드 12+ 는 SCO 통화 출력 기기까지 있어야 참) 있을 때 true. 기존 `pickGlassesDevice`·`isGlassesDevice`·`findScoDevice` 로직을 재사용합니다.
  - `pickGlassesDevice(...)`/`findScoDevice(AudioManager)` 정적 버전과 테스트용 `headsetDevicesForTest` 추가(Robolectric 은 HFP 연결 기기를 흉내 내지 못함).
- **`app/src/main/java/com/kangseongsig/w630t/LiveSessionService.java`**: `isRouteActive()` 추가(대화 중 `router != null`, 호출어 대기 중이면 false).
- **`app/src/main/java/com/kangseongsig/w630t/PhotoAsk.java`**: 답장 TTS 경로 주석 갱신.
- **`app/build.gradle`**: `versionName "0.8.5"`, `versionCode 23`. `unitTests.all { forkEvery = 5 }` 추가 — Robolectric 이 테스트마다 남기는 샌드박스 스레드가 누적돼 테스트가 180개를 넘으면 이 환경의 스레드 한도(256)에 걸리는 문제를 막습니다.

### 검증 (0.8.5)

- `gradle --offline --max-workers=1 :app:testDebugUnitTest` **185개 전부 통과** (0.8.4의 171개 + `TtsReaderRouteTest` 14개: 정책 함수, 안전 타임아웃 계산, `hasConnectedGlasses`(안경 HFP+SCO 필요·이어폰은 제외), 안경 연결 시 임시 라우팅→워밍업→`USAGE_VOICE_COMMUNICATION` 발화→`onDone` 원복, `onError`/`stop()`/`shutdown()`/안전 타임아웃 원복, 옛 발화 늦은 콜백 무시, 미연결·설정 꺼짐·SCO 없음·통신 기기 거부 시 `USAGE_MEDIA` 폴백과 `MODE_NORMAL` 유지)
- `gradle --offline --max-workers=1 :app:lintDebug` **오류 0건**(경고 47건, 새 코드 경고 없음), `:app:assembleDebug` 성공(`versionName 0.8.5`, `versionCode 23`), `apksigner verify` 로 이전 버전과 같은 서명 키(SHA-256 `dbf4d2cd…a1ba1b3`) 확인
- **실기기 미검증**: W630T 에서 대기 중 `[📸 찍어서 물어보기]` 답장이 안경 스피커로 나오고, 끝난 뒤 폰 마이크·오디오 모드가 정상으로 돌아오는지는 실기기 설치 후 확인이 필요합니다.

## 📸 사진 JPEG 패딩 보정 (0.8.4)

성식 님이 0.8.3 실기기(W630T)에서 [📸 찍어서 물어보기]로 `3/4 사진 받는 중... (33/33)`까지 모든 조각을 받은 뒤 `받은 사진이 온전하지 않습니다. 다시 시도해 주세요.` 오류를 봤습니다. 마지막 BLE 조각 뒤에 붙은 패딩 때문에 기존 `looksLikeJpeg`(배열 끝 두 바이트가 정확히 `FF D9`일 때만 통과) 검사가 정상 JPEG도 거부한 것입니다.

### 수정 내용

- **`app/src/main/java/com/kangseongsig/w630t/HeyCyanProtocol.java`**
  - `normalizeJpeg(byte[] data)` 추가: 첫 `FF D8`(SOI)부터 마지막 `FF D9`(EOI)까지(`[soi .. eoi + 2]`)를 찾아 잘라낸 배열을 돌려줍니다. SOI나 EOI를 찾지 못하면 원본을 그대로 돌려줍니다.
  - `looksLikeJpeg(byte[] data)`는 `normalizeJpeg(data)` 결과가 `FF D8`로 시작해 `FF D9`로 끝나는지 검사하도록 수정해 앞뒤 패딩을 무시합니다.
- **`app/src/main/java/com/kangseongsig/w630t/GlassesCamera.java`**
  - `assembler.assemble()` 결과를 `normalizeJpeg`로 정리한 뒤 `BitmapFactory.decodeByteArray`로 디코딩합니다.
  - `looksLikeJpeg(jpeg)`가 false여도 바로 포기하지 않고 Android가 디코딩할 수 있으면 살립니다.
  - 그래도 실패하면 오류 문구에 원본 크기와 앞 6바이트·뒤 6바이트 `head/tail` hex를 함께 보여 줘 실기기에서 추가 진단이 가능합니다.
- **`app/build.gradle`**: `versionName "0.8.4"`, `versionCode 22`. 패키지 `com.kangseongsig.w630t`·디버그 서명키 유지.

### 검증 (0.8.4)

- `gradle --offline --max-workers=1 :app:testDebugUnitTest` **171개 전부 통과** (0.8.3의 161개 + `JpegPaddingTest` 10개: `FF D8 ... FF D9 00 00` 후행 패딩 정규화·통과, 1~16바이트 후행 패딩, 앞 패딩, 앞뒤 패딩, EOI 뒤 비영(非零) 바이트, 이미 정상인 JPEG, SOI/EOI 누락·역순 시 원본 반환, 빈 데이터·깨진 데이터 거부, 패딩이 붙은 조각 합치기+정규화)
- `gradle --offline --max-workers=1 :app:lintDebug` **오류 0건**(경고 47건), `:app:assembleDebug` 성공(`versionName 0.8.4`, `versionCode 22`), `apksigner verify`로 이전 버전(0.8.3)과 같은 서명 키(SHA-256 `dbf4d2cd…a1ba1b3`) 확인
- **실기기 미검증**: W630T에서 [📸 찍어서 물어보기] 사진이 오류 없이 Gemini까지 전달되는지는 실기기 설치 후 확인이 필요합니다.

## 📜 메인 화면 스크롤 적용 (0.8.3)

성식 님이 0.8.2 실기기 테스트에서 안경 메모리 비우기까지 성공했으나, **갤럭시 Z 폴드 화면에서 메인 화면이 스크롤되지 않고 고정되어** 아래쪽 메뉴(`"헤이 제니" 호출 대기`, `실시간 대화`, `🛑 앱 완전 종료`)가 잘려 보이지 않는다고 알려 주셔서 고쳤습니다.

### 수정 내용

- **`app/src/main/res/layout/activity_main.xml`**
  - 메인 화면 전체를 `androidx.core.widget.NestedScrollView`(`@+id/mainScroll`, `fillViewport="true"`, `clipToPadding="false"`)로 감쌌습니다. 안쪽 세로 `LinearLayout`(`@+id/mainRoot`)은 `layout_height="wrap_content"` 이고 아래 여유 `paddingBottom="28dp"` — 내용이 화면보다 길면 맨 아래까지 스크롤되고, 화면이 남으면 `fillViewport` 로 꽉 찹니다.
  - `wifiImportCard` 안의 **[📶 안경 사진 가져오기]**(`wifiImportButton`)와 **[🗑️ 안경 비우기]**(`wifiClearButton`)를 가로 `LinearLayout` 2열(`layout_weight="1"`, `0dp` 폭, `48dp` 높이, `13sp`, 사이 `8dp`)로 나란히 배치해 세로 높이를 줄였습니다. `wifiImportStatusText` 는 그대로 아래에 둡니다.
  - 대화 카드는 `layout_weight="1"` 대신 `wrap_content`, 안쪽 `transcriptScroll` 은 `layout_height="220dp"` + `android:minHeight="180dp"` + `nestedScrollingEnabled="true"` 로 바꿔 바깥 스크롤 안에서 높이가 0으로 찌그러지지 않고 자기 영역에서 따로 스크롤됩니다.
- **`app/src/main/java/com/kangseongsig/w630t/MainActivity.java`**
  - `mainScroll`(`NestedScrollView`) 참조를 추가하고, `transcriptScroll` 에 중첩 스크롤을 켰습니다.
  - `transcriptScroll` 터치 시: 대화 로그에 스크롤할 내용이 있으면 `ACTION_DOWN` 에서 `mainScroll.requestDisallowInterceptTouchEvent(true)` 로 대화 로그가 먼저 스크롤되고, 로그 끝에 닿으면 중첩 스크롤로 남은 움직임이 바깥 `NestedScrollView` 로 넘어갑니다. `ACTION_UP`/`ACTION_CANCEL` 에서 다시 풉니다.
- **`app/build.gradle`**: `versionName "0.8.3"`, `versionCode 21`. 패키지 `com.kangseongsig.w630t` · 디버그 서명키 유지.

### 검증 (0.8.3)

- `gradle :app:testDebugUnitTest` **161개 전부 통과** (0.8.2 의 156개 + `MainScrollTest` 5개: `NestedScrollView` 래핑·`fillViewport`, 360×640dp 작은 화면에서 맨 아래 `exitButton` 까지 스크롤 가능, 폴드 펼친 화면 크기(697×700dp) 스크롤/표시 확인, `wifiImportButton`·`wifiClearButton` 2열 나란히·같은 무게, `transcriptScroll` 최소 높이·중첩 스크롤·긴 대화에서 자기 스크롤)
- `gradle :app:lintDebug` **오류 0건**(경고 47건), `:app:assembleDebug` 성공(`versionName 0.8.3`, `versionCode 21`), `apksigner verify` 로 이전 버전(0.8.2)과 같은 서명 키(SHA-256 `dbf4d2cd…a1ba1b3`) 확인
- **실기기 미검증**: 성식 님의 갤럭시 Z 폴드에서 메인 화면이 끝까지 스크롤되고 대화 로그와 바깥 스크롤이 부드럽게 넘어가는지는 실기기에서 확인해야 합니다.

## 🧹 안경 내부 메모리 비우기 (0.8.2)

성식 님이 "사진을 찍으면 AI 안경 메모리에 저장되는데, 그걸 삭제하려면 어떻게 해야 되나" 라고 물으셔서 안경 메모리(사진·영상)를 앱에서 비울 수 있게 추가했습니다.

### 삭제 규격 (확인한 것만 사용)

- **근거**: `/workspace/tmp/alt-heycyan/ios/QCSDK.framework/QCSDK` (벤더 iOS SDK 정적 라이브러리, `QGSetGlassesModelCmd.o`·`QCSDKCmdCreator.o` 바이트코드 직접 확인).
  - `-[QGSetGlassesModelCmd deleleteAllMediasSuccess:fail:]` · `deleleteMedia:success:fail:` 이 `_cmdType = 5` (DWARF enum `QGOperatorDeviceCmdTypeDeleteMedia`)를 넣고, `sendCmdOnStage:` 가 형식 문자열 `02%02lX01` / `02%02lX02` 에 cmdType 5 를 채웁니다.
  - **전체 삭제** = 0x41 프레임 payload **`02 05 01`** → `WifiTransferProtocol.deleteAllMediaFrame()`.
  - **응답** = 0x41 프레임 payload 둘째 바이트가 `05` (`isDeleteMediaReply`) → `WifiTransferProtocol.isDeleteMediaReply()`.
  - 파일 이름 지정 삭제(`02 05 02`)는 이름 바이트 배치가 바이트코드에서 확인되지 않아 넣지 않았습니다(추측 금지).
  - Android AAR(`glasses_sdk_20250723_v01.aar`, Oudmon SDK)에는 삭제 명령이 없고, CyanBridge 소스에도 HeyCyan 삭제 구현은 없습니다(EyeVue·Mentra 는 별도 규격).

### 안전장치

- 메인 화면 **`[🗑️ 안경 비우기]`** — 누르면 `안경 메모리를 비울까요?` 확인 대화상자를 띄우고 **[🗑️ 비우기]** 를 눌러야 실행합니다. Wi-Fi 전송 모드 없이 BLE 로만 명령합니다.
- 설정 → 편의 기능 → **`가져온 뒤 안경 메모리 비우기`** 스위치(기본 **OFF**, `Prefs.clearAfterImport` / `clear_after_import`).
- 자동 비우기는 `WifiTransferProtocol.shouldClearAfterImport(enabled, pendingCount, saved, failed, cancelled)` 가 참일 때만 — 켜져 있고, 취소되지 않았고, 새 파일이 있었고(`pendingCount > 0`), 실패 0, `saved == pendingCount`(모든 파일 다운로드 + MediaStore 저장 성공) — 실행합니다. 다운로드 중 하나라도 실패하거나 취소하면 지우지 않습니다.
- 자동 비우기 순서: 가져오기 성공 → 네트워크 바인딩 원복·전송 모드 종료(`02 01 09`) → 0.6초 기다림 → `02 05 01` 전송 → 0x41 `02 05 …` 응답 대기(5초) → 결과를 완료 문구에 표시.
- 삭제는 단계적으로: `02 05 01` 전송 → 0x41 응답 수신 시 성공 처리(안경이 `{03}` 으로 거절하면 인증 안내).

### 버전

- `versionName "0.8.2"`, `versionCode 20`. 패키지(`com.kangseongsig.w630t`)·디버그 서명키 유지.

### 검증 (0.8.2)

- `gradle :app:testDebugUnitTest` **156개 전부 통과** (0.8.1 의 145개 + `ClearGlassesMemoryTest` 11개)
- `gradle :app:lintDebug` **오류 0건**(경고 46건), `:app:assembleDebug` 성공
- **실기기 미검증**: `02 05 01` 삭제 명령을 실제 W630T 안경이 받아들이는지, 응답 `02 05 …` 의 내용, 실제로 메모리가 비워지는지는 실기기에서 확인해야 합니다. (iOS SDK 바이트코드에서 확인한 규격이며 W630T 펌웨어에서의 동작은 아직 확인하지 못함)

## 🔧 안경 로컬 HTTP 허용 수정 (0.8.1)

성식 님이 0.8.0 에서 **[📶 안경 사진 가져오기]** 를 실행해 W630T 안경 Wi-Fi 연결까지는 성공했으나,
안경 HTTP 서버(`http://192.168.4.1`)에 목록을 요청하는 순간
`Cleartext HTTP traffic to 192.168.4.1 not permitted` 오류로 멈추는 것을 알려 주셔서 고쳤습니다.

- **원인**: Android 9(API 28)+ 는 `targetSdk` 28 이상 앱의 평문 HTTP를 기본으로 막습니다. 0.8.0 은 `targetSdk 34` 인데 매니페스트에 평문 HTTP 허용이 없어 안경의 로컬 HTTP 서버 요청이 차단됐습니다.
- **수정**: `app/src/main/AndroidManifest.xml` 의 `<application>` 에 `android:usesCleartextTraffic="true"` 추가(안경 IP 가 `192.168.4.1`·`192.168.31.1`·`192.168.43.1` 중 어느 것이어도 허용).
- **버전**: `versionName "0.8.1"`, `versionCode 19`. 패키지(`com.kangseongsig.w630t`)·디버그 서명키는 그대로라 기존 설치 위에 덮어 설치됩니다.
- **회귀 방지 시험**: `CleartextTrafficTest` 3개 — 매니페스트 `usesCleartextTraffic` 플래그(`ApplicationInfo.FLAG_USES_CLEARTEXT_TRAFFIC`), `NetworkSecurityPolicy.isCleartextTrafficPermitted("192.168.4.1"·"192.168.31.1"·"192.168.43.1")`, 안경 요청 주소가 `http://` 인지 확인.

### 검증 (0.8.1)

- `gradle :app:testDebugUnitTest` **145개 전부 통과** (0.8.0 의 142개 + `CleartextTrafficTest` 3개)
- `gradle :app:lintDebug` **오류 0건**(경고 46건), `:app:assembleDebug` 성공(`versionName 0.8.1`, `versionCode 19`), 서명 키·`applicationId` 동일
- **실기기 미검증**: 0.8.1 APK 로 안경 사진 가져오기가 실제로 목록·파일 다운로드까지 되는지는 성식 님의 W630T 실기기에서 확인해야 합니다.

## 📶 안경 사진 가져오기 · 갤러리 저장 (0.8.0)

성식 님이 안경 다리 버튼으로 찍어 안경에 저장된 사진을 폰으로 가져오고, 앱에서 찍은 사진도 폰 갤러리에 남기게 해 달라고 하여 추가했습니다.

### (A) 찍은 사진 폰 갤러리 자동 저장

- 설정 → 편의 기능 → **찍은 사진 갤러리에 저장**(기본 ON).
- `[📸 찍어서 물어보기]` 및 음성 `look_and_answer` 로 안경 카메라 사진을 받으면 `GallerySaver.saveImage()` 가 Android 10+ `MediaStore.Images.Media` (`RELATIVE_PATH = Pictures/AirVoiceAI/`, `IS_PENDING=1` → 쓰기 → `IS_PENDING=0`, 실패 시 행 삭제)에 저장합니다. Android 9 이하는 `Pictures/AirVoiceAI` 폴더에 쓰고 MediaScanner 로 알립니다.
- 파일 이름은 `AVAI_yyyyMMdd_HHmmss_SSS.jpg`.

### (B) 안경 Wi-Fi 사진·영상 가져오기

- **`WifiTransferProtocol.java`** — 안경 BLE 규약을 순수 자바로 옮김(벤더 AAR 없음):
  - 전송 모드(핫스팟) `0x41` `{02 01 04 02}` · C11M10A 2.4GHz `{02 01 04 02 02}` · 종료 `{02 01 09}`
  - 핫스팟 알림 `0x41` `02 01 04 <state> <ssidLen u16> <pskLen u16> <ssid> <psk>` 파서, 기기 알림 `0x73` type 8(안경 IPv4)·type 9(Wi-Fi 오류) 파서, 안경이 이름을 알려 주지 않을 때의 이름 규칙(벤더 규칙), `media.config` / `vf_list.txt` 목록 파서, 새 파일 고르기
- **`GlassesWifiImporter.java`** — 작업 스레드 전체 흐름:
  1. BLE 연결 → 전송 모드 명령 → 핫스팟 SSID/비밀번호 수신(최대 6초, 없으면 벤더 규칙으로 유추)
  2. Android 10+ `WifiNetworkSpecifier`(WPA2) 로 안경 핫스팟에 연결 → `bindProcessToNetwork(network)` 로 모바일 데이터가 켜져 있어도 안경 HTTP 서버와 통신. Android 9 이하는 `WifiManager` 로 연결. 연결이 첫 시도에 실패하면 핫스팟을 한 번 새로 켜서 다시 시도
  3. 안경 IP: BLE 알림 → 핫스팟 게이트웨이 → 흔한 게이트웨이 순으로 후보를 골라 `GET /files/media.config`(또는 AQC `vf_list.txt`) 목록 요청(응답이 없으면 최대 3회 재시도)
  4. 이미 가져온 이름(SharedPreferences `wifi_imported_media`)은 건너뛰고 새 사진·영상만 내려받아 MediaStore `Pictures/AirVoiceAI` / `Movies/AirVoiceAI` 에 저장
  5. **정리(항상)**: `bindProcessToNetwork(null)` · `unregisterNetworkCallback` · 전송 모드 종료(`02 01 09`) — 끝나거나 취소·오류가 나면 폰 인터넷이 바로 돌아옵니다
- 메인 화면 **[📶 안경 사진 가져오기]** 카드: 진행 상태 문구(1/5~5/5, 파일별 진행) 표시, 진행 중에는 **[취소]** 로 전환.
- 권한: `ACCESS_WIFI_STATE`, `CHANGE_WIFI_STATE`, `CHANGE_NETWORK_STATE`, `NEARBY_WIFI_DEVICES`(Android 13+, 런타임), `WRITE_EXTERNAL_STORAGE`(Android 9 이하만).
- **실기기 미검증**: W630T 실제 안경에서의 핫스팟 이름/비밀번호 알림, Wi-Fi 연결 창, HTTP 목록·다운로드가 실제로 동작하는지는 아직 실기기로 확인하지 못했습니다(규약·파서·저장 로직은 단위 시험으로 검증).

### 검증

- `gradle :app:testDebugUnitTest` **142개 전부 통과** — 새 시험 `WifiTransferProtocolTest` 14개, `GallerySaverTest` 12개, `GalleryUiTest` 4개
- `gradle :app:lintDebug` **오류 0건**, `:app:assembleDebug` 성공(versionName `0.8.0`, versionCode `18`), 서명 키·`applicationId` 동일

## 🏷️ 앱 이름 `에어 보이스 AI` 로 변경 (0.7.9)

성식 님이 앱 이름을 **`에어 보이스 AI`** 로 확정해 주셨습니다. 아이콘·앱 서랍·최근 앱·알림에 보이는 이름이 `W630T 라이브` 에서 `에어 보이스 AI` 로 바뀝니다.

### 변경

- **`app/src/main/res/values/strings.xml`**
  - `app_name` · `main_title` → **`에어 보이스 AI`** (런처 아이콘 이름·설정의 알림 접근 목록 이름 포함)
  - `notif_title` → **`에어 보이스 AI 대화`** (포그라운드 대화 알림 제목)
  - `notif_channel` → **`에어 보이스 AI 대화`** (안드로이드 알림 설정에 보이는 채널 이름)
  - `main_kicker` → `AIR VOICE AI` (현재 화면에는 쓰지 않는 문자열)
  - `guide_body`에 **23) 앱 이름 변경 (0.7.9)** 안내 항목 추가. 안내 본문에 나오는 지원 안경 모델 목록(`W630T·W610·W610T·M88·M88Pro·M01·M02S·W640T·W650T`)과 `W630T / HeyCyan 계열 안경 연결하기` 설명은 그대로 유지했습니다.
- **`app/build.gradle`**: `versionName "0.7.9"`, `versionCode 17`
- **그대로 유지**: `applicationId` (`com.kangseongsig.w630t`), 디버그 서명 키 → 기존 데이터(API 키·성격 문구·모드·호출어·안경 설정)를 그대로 둔 채 덮어 설치됩니다.
- 0.7.8 의 기능(대화 중 블루투스 ↔ 폰 스피커 실시간 자동 전환, 무연결 시 폰 아래쪽 스피커, AI 성격 앞 문장 제거, 통역 상대 언어 선택·한국어 전용 규칙, 0.5초 버퍼+120ms 프리버퍼, `gemini-3.8-live` 기본/폴백, 25초 타임아웃, 호출어, HeyCyan 342종, **🛑 앱 완전 종료**)는 그대로 유지합니다.

### 검증

- `gradle clean :app:assembleDebug :app:testDebugUnitTest :app:lintDebug` 성공(versionName `0.7.9`, versionCode `17`), `lintDebug` **오류 0건**(경고 46건), `apksigner verify` 로 이전 버전(`0.7.8`)과 **같은 서명 키**(SHA-256 `dbf4d2cd…a1ba1b3`) 확인
- 빌드된 APK에서 `app_name` = `에어 보이스 AI`, `notif_title` = `에어 보이스 AI 대화`, `package com.kangseongsig.w630t`, `versionCode 17`, `versionName 0.7.9` 확인
- Robolectric 단위 테스트 **112개 전부 통과** (`LaunchTest.appNameIsAirVoiceAi` 추가 — 앱 이름·알림 제목·채널·런처 라벨·안내 본문 확인, `W630T 라이브`/`W630T LIVE` 잔존 없음, 지원 모델 목록 유지 및 패키지 ID 유지 확인)

## 🔄 대화 중 블루투스 ↔ 폰 스피커 실시간 자동 전환 (0.7.8)

성식 님이 `W630T 라이브 v0.7.7` 에서 **"통역이나 일반 대화할 때 블루투스를 연결하면 블루투스로 나오고, 블루투스 연결이 끊어지면 폰 스피커로 자동으로 바뀌게 해 달라. 지금은 자동으로 안 바뀐다"** 고 요청하셨습니다.

### 원인

- `AudioEngine.start()` 가 대화를 시작할 때 **한 번만** `AudioRouter.findBluetoothOutputDevice()` 를 조회해 `commTrack.setPreferredDevice(...)` 를 고정했습니다. 세션이 진행 중인 동안 블루투스 이어폰·안경을 연결하거나 해제해도 출력 장치가 실시간으로 바뀌지 않았습니다.
- `AudioRouter` 도 시작 시점의 상태 문구만 보내, 대화 중 연결이 바뀌면 메인 화면의 `지금: …` 문구가 그대로였습니다.

### 수정

- **`AudioEngine.java` — 실시간 장치 감지**
  - `start()` 에서 `AudioManager.registerAudioDeviceCallback(deviceCallback, new Handler(Looper.getMainLooper()))` 를 등록하고 `stop()` 에서 `unregisterAudioDeviceCallback(...)` 으로 해제합니다.
  - `onAudioDevicesAdded` / `onAudioDevicesRemoved` 가 불릴 때마다 `refreshCommTrackTarget()` 이 지금 연결 상태를 다시 계산해 `commTrack.setPreferredDevice(...)` 를 **즉시 재적용**합니다: `forceSpeaker` → 폰 아래쪽 스피커 · 안경 경로(`glassesRoute`) → 기본 라우팅(안경 SCO) · 블루투스 이어폰 연결 → 그 블루투스 출력 장치 · 아무것도 없음 → 폰 아래쪽 스피커.
  - `setGlassesRoute(boolean)` 을 더해 `AudioRouter` 가 대화 중 안경 경로를 켜고 끌 때도 같은 정책으로 바로 전환합니다. `RouteChangeListener` 로 출력이 바뀐 사실을 `LiveSessionService` 에 알립니다.
- **`LiveSessionService.java` — 에코 잠금·통역 경로 즉시 갱신**
  - `AudioEngine.RouteChangeListener` 를 등록해 장치가 바뀌면 `refreshUplinkMute()` 를 바로 다시 계산합니다. **폰 스피커로 전환되면 에코 잠금(`uplinkMuted`)이 켜지고, 블루투스 이어폰으로 전환되면 풀듀플렉스**가 됩니다. 통역 모드에서는 `applyOutputRoute()` 로 경로 문구(`지금: 블루투스 이어폰으로 내 귀에` 등)도 함께 맞춥니다.
  - `AudioRouter.RouteModeListener` 로 대화 중 안경 연결/해제 시 `AudioEngine.setGlassesRoute(...)` 를 호출합니다.
- **`AudioRouter.java` — 상태 문구 실시간 갱신**
  - `start()` 에서 `AudioDeviceCallback` 을 등록하고 `stop()` 에서 해제합니다. 장치가 붙거나 끊기면 지금 연결에 맞는 문구(`지금: 블루투스 이어폰으로 대화합니다` / `폰 스피커/마이크로 대화합니다`)를 상태 콜백(`Callback.onRouted`)으로 다시 보내 메인 화면 상태 문구가 바로 바뀝니다.
  - 대화 중 안경 통화 연결(SCO)이 사라지면 폰 경로로 자동 전환하고, "안경으로 대화하기"가 켜져 있는데 안경이 새로 붙으면 안경 경로로 자동 전환합니다.
- 0.7.7 의 기능(무연결 시 폰 아래쪽 스피커, AI 성격 앞 문장 제거, 통역 상대 언어 선택·한국어 전용 규칙, 0.5초 버퍼+120ms 프리버퍼, `gemini-3.8-live` 기본/폴백, 25초 타임아웃, 호출어, HeyCyan 342종, **🛑 앱 완전 종료**)은 그대로 유지합니다.

### 검증

- `gradle clean :app:assembleDebug :app:testDebugUnitTest :app:lintDebug` 성공(versionName `0.7.8`, versionCode `16`), `lintDebug` **오류 0건**, `apksigner verify` 로 이전 버전과 **같은 서명 키** 확인
- Robolectric 단위 테스트 **111개 전부 통과** (`RoutingFixTest` 21개 — 대화 중 블루투스 연결/해제 시 `commTrackTarget()` 이 `PREFER_BLUETOOTH ↔ PREFER_SPEAKER` 로 즉시 전환되는 테스트, 에코 잠금/풀듀플렉스 전환 테스트, 폰 스피커 강제 우선 테스트, 안경 경로 해제 테스트, `AudioRouter` 상태 문구 갱신 테스트 추가)

## 📢 연결 없을 때 수화기 → 폰 스피커 수정 · AI 성격 문구 정리 (0.7.7)

성식 님이 `W630T 라이브 v0.7.6` 에서 **"안경도 블루투스 이어폰(버즈)도 연결이 안 됐을 때 일반 대화/운전 모드가 폰 아래 스피커가 아니라 통화할 때 귀에 대는 수화기(earpiece)로 나온다"** 고 알려 주셨습니다. 그리고 설정 기본 AI 성격의 개인 지정을 빼 달라고 하셨습니다.

### 수화기 → 폰 스피커 원인

- `AudioEngine` 의 `commTrack` 은 `USAGE_VOICE_COMMUNICATION` 을 씁니다. `v0.7.6` 에서 안경·블루투스 이어폰이 둘 다 없을 때 `setPreferredDevice(null)`(기본 라우팅)로 두었더니, 안드로이드가 기본 통화 출력 장치인 **수화기(`TYPE_BUILTIN_EARPIECE`)** 로 소리를 보냈습니다.

### 수화기 → 폰 스피커 수정

- **`AudioEngine.preferredTarget(communication, glassesRoute, forceSpeaker, hasBluetoothOutput)`**
  - 통역 상대방(`!communication`) 또는 `forceSpeaker` → `PREFER_SPEAKER` (폰 내장 스피커)
  - 안경 경로(`glassesRoute`) → `PREFER_DEFAULT` (`AudioRouter` 가 잡은 안경 SCO)
  - 블루투스 이어폰 연결(`hasBluetoothOutput`) → `PREFER_BLUETOOTH` (그 이어폰)
  - **둘 다 없을 때(`!glassesRoute && !hasBluetoothOutput`) → `PREFER_SPEAKER`** — `findBuiltinSpeaker()` 로 폰 아래쪽 스피커 고정(수화기가 아니다)
- `RoutingFixTest` 에 "안경·이어폰이 없을 때 `PREFER_SPEAKER` 가 선택된다(수화기로 가는 기본 라우팅이 아니다)" 테스트를 갱신·추가했습니다.

### AI 성격 문구 정리

- **`default_prompt`**: 맨 앞의 `"너는 강성식 님의 AI 안경 비서 \"제니\"다. "` 부분을 빼고, `"밝고 당차고 친근한 존댓말로, ..."` 이후 문장은 그대로 기본값으로 둡니다.
- **`preset_prompt_free`**: 맨 앞의 개인 이름·캐릭터 지정만 빼고 `"밝고 당차고 친근한 존댓말로, ..."` 이후 문장은 그대로 둡니다.
- **1회 마이그레이션(`prompt_trimmed_077`)**: 이미 저장된 `system_prompt` 에 `"강성식"` 또는 `"제니"` 가 들어 있으면 새 `default_prompt` 로 **한 번만** 바꿉니다. 사용자가 직접 다른 내용을 써 둔 경우는 그대로 유지합니다.
- 0.7.6 의 기능(버즈 연결 시 버즈 출력, 통역 상대방만 폰 스피커, 통역 상대 언어 선택·외국어 한국어 전용 규칙, 0.5초 버퍼+120ms 프리버퍼, `gemini-3.8-live` 기본/폴백, 25초 타임아웃, 호출어, HeyCyan 342종, **🛑 앱 완전 종료**)은 그대로 유지합니다.

### 검증

- `gradle clean :app:assembleDebug :app:testDebugUnitTest :app:lintDebug` 성공(versionName `0.7.7`, versionCode `15`), `lintDebug` **오류 0건**, `apksigner verify` 로 이전 버전과 **같은 서명 키** 확인
- Robolectric 단위 테스트 **107개 전부 통과** (`RoutingFixTest` 17개 중 안경·이어폰 없을 때 폰 스피커 고정 검증 갱신, `LaunchTest` 개인 이름 제거·1회 교체·직접 문구 유지 검증 3개)

## 🎧 일반 대화 버즈·안경 출력 / 통역 상대방만 폰 스피커 (0.7.6)

성식 님이 `W630T 라이브 v0.7.5` 에서 제니 목소리가 잘 나오는 것을 확인해 주시고, 일반 대화에서 **"버즈나 AI 안경으로 들어와야 하는데 스피커폰으로 나간다"**고 알려 주셨습니다(통역 모드에서 상대방 쪽만 스피커).

### 원인

- `v0.7.2` 에서 `Buds3 Pro` 를 안경으로 오인하지 않도록 `AudioRouter` 에서 제외하면서, `AudioEngine.createTrack()` 이 폰 경로(`!communicationRoute`)의 `commTrack`·`mediaTrack` **모두** `setPreferredDevice(findBuiltinSpeaker())` 로 폰 내장 스피커에 고정했습니다.
- 그 결과 블루투스 이어폰을 끼고 있어도 일반 대화 소리가 이어폰이 아니라 폰 아래 스피커로만 나갔습니다.

### 수정

- **폰 스피커 고정은 통역 상대방 트랙·강제일 때만**: `AudioEngine.preferredTarget(communication, glassesRoute, forceSpeaker, bluetoothOutput)` 로 정책을 하나로 모았습니다.
  - 통역 상대방용 `mediaTrack`(외국어 번역 → 상대에게) → 항상 폰 내장 스피커 고정
  - `forceSpeaker`(통역 화면 [폰 스피커: 강제]) → `commTrack` 도 폰 스피커 고정
  - 안경 라우팅(`glassesRoute`) → 기본 라우팅(`setPreferredDevice(null)` — `AudioRouter` 가 SCO 통신 기기로 지정한 안경)
  - 폰 경로 + 블루투스 이어폰(A2DP/BLE/SCO, 예: Galaxy Buds3 Pro) → 그 이어폰 출력 장치로 (`setPreferredDevice(btDevice)`)
  - 안경도 이어폰도 없을 때만 기본 라우팅(폰 내장 스피커)
- **`AudioRouter`**: 이어폰은 여전히 "안경이 아님"으로 유지하고, 폰 경로 상태 문구에 `지금: <이어폰 이름>(블루투스 이어폰)으로 대화합니다` 를 표시합니다. 통역 화면의 내 귀 안내도 `지금: 블루투스 이어폰으로 내 귀에` / `지금: 폰 스피커로 내 귀에` 로 정확해졌습니다.
- **에코 처리**: `MicDiagnostics.isPhoneSpeakerOutput(routedToGlasses, forceSpeaker, interpreterToCounterpart, bluetoothEarphonesOutput)` 이 **실제 폰 스피커로 나갈 때만** 참이 됩니다. 블루투스 이어폰으로 들을 때는 폰 스피커 에코가 마이크로 들어가지 않으므로 업링크를 잠그지 않고 풀듀플렉스를 유지합니다(폰 스피커 출력일 때의 0.7.5 잠금은 그대로).
- 0.7.5 의 기능(모든 모드 에코 방지, 0.5초 재생 버퍼 + 120ms 지터 프리버퍼, `gemini-3.8-live` 기본/폴백, 25초 타임아웃, 단계별 상태, 마이크 진단, 호출어 선택, HeyCyan 342종, **🛑 앱 완전 종료**)은 그대로 유지합니다.

### 통역 상대방 언어 선택 · 외국어는 무조건 한국어로

성식 님이 통역 모드 테스트에서 **"일본어로 말했는데 한국말로 안 바뀌고 영어로 바뀌었다"** 고 알려 주시고 **"언어 설정할 수 있게 해 주든가"** 라고 요청하셨습니다.

- **기본 통역 프롬프트 강화**(`preset_prompt_interpreter`): "한국어가 아닌 모든 외국어(일본어·중국어·영어·스페인어·베트남어 등)가 들리면 **무조건 한국어로만** 통역해서 말한다. **외국어를 영어로 번역하지 않는다.**(예: 일본어가 들리면 반드시 한국어로 통역한다. 절대 영어로 번역하지 않는다.)", "한국어가 들리면 상대의 언어(상대가 방금 쓴 외국어, 처음 시작할 때만 기본 영어)로만 통역해서 말한다".
- **상대방 언어 선택**(`InterpLanguage`, `Prefs.interpLanguage`): 통역 화면 상단 **[상대 언어]** 드롭다운에 `자동 감지 (기본)` / `영어` / `일본어` / `중국어` / `스페인어` / `베트남어` 6가지.
  - 자동 감지: 위 "한국어가 아닌 모든 외국어는 무조건 한국어로만(영어로 번역 금지)" 규칙을 그대로 적용
  - 특정 언어(예: 일본어): `상대방 언어는 일본어다. 일본어가 들리면 무조건 한국어로만 통역해서 말한다. 한국어가 들리면 무조건 일본어로만 통역해서 말한다. 외국어를 영어로 번역하지 않는다.`
- **바로 반영**: `LiveSessionService.interpreterPrompt(context)` 가 통역 시스템 프롬프트 뒤에 언어 규칙을 붙여 `GeminiLiveClient` 로 보냅니다. 대화 중에 언어를 바꾸면 `LiveSessionService.setInterpLanguage()` 가 새 프롬프트로 라이브 세션을 다시 연결합니다.

### 검증

- `gradle clean :app:assembleDebug :app:testDebugUnitTest :app:lintDebug` 성공(versionName `0.7.6`, versionCode `14`), `lintDebug` **오류 0건**, `apksigner verify` 로 이전 버전과 **같은 서명 키** 확인
- Robolectric 단위 테스트 **106개 전부 통과** (신규 25개: `RoutingFixTest` 17 + `InterpLanguageTest` 8 — 일반 대화 이어폰 출력은 폰 스피커 고정 아님, 이어폰 없을 때 기본 라우팅, 안경 우선, 운전 모드 동일 정책, 통역 상대방만 폰 스피커 고정, 강제 시 폰 스피커 고정, 이어폰 출력 풀듀플렉스, 폰 스피커 잠금 유지, 블루투스 출력 종류 판별, AudioRouter 상태 문구, AudioEngine 트랙 정책, 통역 프롬프트의 외국어→한국어 전용 규칙, 상대 언어 선택지·저장·드롭다운)

## 🔇 폰 스피커 에코 자가-끊김 수정 (0.7.5)

`W630T 라이브 v0.7.4` 에서 `gemini-3.8-live` 로 연결하면 **제니 목소리가 조금 나왔다가 바로 끊기는** 보고가 있었습니다.

### 원인

- 0.7.2 에서 폰 경로(`!glassesRoute`)를 `MODE_NORMAL` + `MediaRecorder.AudioSource.MIC` + 폰 스피커 출력으로 바꾸면서 **하드웨어 에코 제거(AEC)가 빠졌습니다**.
- 그런데 `LiveSessionService.refreshUplinkMute()` 는 `interpreterMode` 일 때만 `modelSpeaking` 중 업링크를 잠갔고, **자유 대화(`free`)·운전(`drive`) 모드에서는 잠그지 않았습니다**. 폰 스피커로 나온 제니 목소리가 폰 `MIC` 로 다시 들어가 Gemini 가 `interrupted` 를 보내고, 자기 목소리를 즉시 잘라 버렸습니다.

### 수정

- **모든 모드에서 모델 발화 추적**: `onModelAudio` 첫 조각에서 모드를 가리지 않고 `modelSpeaking=true` 로 두고, `onInterrupted` / `onTurnComplete` 는 `modelSpeaking=false` 로 되돌립니다. 말이 끝난 뒤 스피커 잔향이 남을 수 있어 **350ms `echoTail`** 동안 업링크 잠금을 유지한 뒤 풉니다.
- **폰 스피커일 때만 업링크 잠금**: `MicDiagnostics.isPhoneSpeakerOutput()` 로 폰 경로(`!router.isRoutedToGlasses()`), `forceSpeaker`, 통역 상대용 미디어 출력을 판별하고, `MicDiagnostics.uplinkMuted(modelSpeaking, echoTail, phoneSpeakerOut, guardBusy)` 로 결정합니다. 안경 라우팅(`router.isRoutedToGlasses() && !forceSpeaker`, 상대용 출력 아님)은 잠그지 않아 **풀듀플렉스**를 유지합니다.
- **보조 AEC**: `AudioEngine` 이 `AudioRecord` 를 만든 뒤 `AcousticEchoCanceler.isAvailable()` 인 기기에서는 `AcousticEchoCanceler.create(audioSessionId)` 를 붙이고 `setEnabled(true)` 를 시도합니다(실패·미지원은 예외 안전하게 무시하고 소스 전환·종료 때 release).
- 0.7.4 의 기능(0.5초 재생 버퍼 + 120ms 지터 프리버퍼, `gemini-3.8-live` 기본/폴백, 25초 타임아웃, 단계별 상태, 마이크 진단, 호출어 선택, HeyCyan 342종, **🛑 앱 완전 종료**)은 그대로 유지합니다.

### 검증

- `gradle clean :app:assembleDebug :app:testDebugUnitTest :app:lintDebug` 성공(versionName `0.7.5`, versionCode `13`), `lintDebug` **오류 0건(경고 43)**, `apksigner verify` 로 이전 버전과 **같은 서명 키** 확인
- Robolectric 단위 테스트 **81개 전부 통과** (신규 9개 `EchoFixTest`: 폰 스피커 자유 대화 발화 중 잠금, 안경 라우팅 풀듀플렉스 유지, 운전 모드 동일 규칙, 폰 스피커 강제·통역 상대용 출력 잠금, 잔향 꼬리 350ms 유지/해제, 다른 앱 마이크 사용 시 안경 경로에서도 잠금, 꼬리 범위 300~350ms)

## 🔊 음성 끊김(지터·언더런) 수정 + 기본 모델 gemini-3.8-live (0.7.4)

`설정 → 모델` 을 **`gemini-3.8-live`** 로 바꾸자 연결은 되는데, **제니 목소리가 끊겨서** 들린다는 보고입니다(`gemini-live-1` 은 계속 25초 초기화 응답 지연으로 실패).

### 원인

- `AudioEngine.createTrack()` 의 버퍼가 `Math.max(minBuffer*2, 8192)` 였습니다. 24kHz mono PCM16 은 초당 48,000바이트라 **8,192바이트는 약 0.17초** 분량입니다. LTE 지터가 조금만 생겨도 `AudioTrack` 버퍼가 마르면 그 자리에서 소리가 끊깁니다(underrun).
- 재생 루프가 조각 **1개씩** `write()` 하고, 조각이 없으면 200ms 를 기다렸다가 다시 폴링했습니다. 조각이 100ms 간격으로 오면 쓰기 사이에 쉼이 생겨 끊기는 소리가 납니다.

### 수정

- **재생 버퍼 0.5초**: `outputBufferBytes(minBuffer) = max(minBuffer*4, 24,000)` — 24kHz 기준 **약 0.5초**. 통화(안경) 트랙·미디어(폰 스피커) 트랙 모두 적용.
- **지터 프리버퍼**: 큐가 비어 있던 뒤 새 조각이 들어오면 곧바로 쓰지 않고 **최대 120ms · 9,600바이트(약 200ms 분량)** 까지 모아 **한 덩어리로** `write()` 한 다음, 큐에 남은 조각을 폴링 쉼 없이 **이어서 소비**합니다(`collectBurst()` / `drain()`). 모으는 사이 사용자가 말을 시작해 `interrupted` 가 오면 모아 둔 조각은 버립니다(끊긴 말이 뒤늦게 들리지 않게 세대 번호로 확인).
- **수신 경로 확인**: `onModelAudio` 는 **OkHttp 수신 스레드에서 바로** `AudioEngine.play()` 큐로 들어갑니다(메인 스레드를 거치지 않음). 화면이 바빠도 소리 조각이 늦게 큐에 들어가지 않습니다.
- **기본 모델 `gemini-3.8-live`**: `Prefs.DEFAULT_MODEL` 을 바꾸고 `strings.xml` 의 `models` 배열 맨 앞으로 옮겼습니다. 예전 기본값 `gemini-live-1` 이 저장돼 있으면 **한 번만** `gemini-3.8-live` 로 자동 이전하고(그 뒤 사용자가 직접 `gemini-live-1` 을 고르면 그 선택은 유지), 연결이 25초 타임아웃·HTTP 400·404 로 실패하면 **`gemini-3.8-live` 로 한 번 더 자동 시도**합니다(상태 줄에 `모델 전환 — gemini-3.8-live 로 다시 연결 중…`).
- 0.7.3 의 수정(25초 타임아웃·단계별 상태·마이크 무음/경로·Buds 오인식 방지·호출어 선택·HeyCyan 342종·**🛑 앱 완전 종료**)은 그대로 유지합니다.

### 검증

- `gradle assembleDebug` 성공(versionName `0.7.4`, versionCode `12`), `lintDebug` **오류 0건(경고 43)**, `apksigner verify` 로 이전 버전과 **같은 서명 키**(SHA-256 `dbf4d2cd…ba1b3`) 확인
- Robolectric 단위 테스트 **72개 전부 통과** (신규 15개 `AudioBufferTest`: 트랙 버퍼 0.5초·`minBuffer×4` 계산, 프리버퍼 9,600바이트/120ms 상수, 이미 온 조각 즉시 수집·늦게 온 조각 대기·아무것도 없을 때 포기, 기본 모델·한 번 이전·직접 고른 값 유지, 모델 목록 첫 항목, 자동 폴백 판단, 시작 전 `play`/`interrupt` 안전성)

## ⏱️ 연결 타임아웃 25초 연장 + 단계별 상태 표시 (0.7.3)

0.7.2 를 설치해 실행한 결과 **`연결 실패 — 응답 없음(10초)`** 가 떴습니다. 휴대폰이 LTE(신호 2~3칸) 환경이라 `OkHttpClient.connectTimeout(15초)` 보다 연결 시간 초과 `SETUP_TIMEOUT_MS(10초)` 가 더 짧아, 핸드셰이크·`setupComplete` 를 기다리기 전에 끊긴 경우입니다.

### 수정

- **`GeminiLiveClient` — 연결 타임아웃 25초**: `SETUP_TIMEOUT_MS` 를 `10_000L` → **`25_000L`(25초)** 로 늘려 LTE 에서도 핸드셰이크와 `setupComplete` 를 기다립니다. `OkHttpClient.connectTimeout` 은 **15초 그대로** 둡니다.
- **단계별 상태 표시**: 소켓을 열기 시작하면 **`연결 중 (서버 접속)...`**, `onOpen` 에서 `buildSetup()` 을 보낸 직후에는 **`연결 중 (초기화 응답 대기)...`** 로 상태 줄이 바뀝니다.
- **시간 초과 원인에 멈춘 단계 포함**: 25초 안에 끝나지 않으면 **`연결 실패 — 서버 접속 지연(25초)`** 또는 **`연결 실패 — 초기화 응답 지연(25초)`** 로 어느 단계에서 멈췄는지 바로 보여 주고, 상세 안내(대화창·토스트)에도 같은 단계와 확인할 것을 적습니다.
- 0.7.2 의 마이크 무음 수정·Buds3 Pro 오인식 방지·실시간 마이크 진단·UI 배치·**🛑 앱 완전 종료** 는 그대로 유지합니다.

### 검증

- `gradle assembleDebug` 성공(versionName `0.7.3`, versionCode `11`), `lintDebug` **오류 0건**, `apksigner verify` 로 이전 버전과 **같은 서명 키** 확인
- Robolectric 단위 테스트 **57개 전부 통과** (신규 1개: `connectTimeoutIs25SecondsAndShowsStage` — 25초 상수, connectTimeout 15초보다 긺, 단계별 상태 문구 2종, 시간 초과 원인의 `서버 접속 지연`/`초기화 응답 지연`)

## 🎤 대화 중 마이크 무음·경로 수정 + 연결 실패 안내 (0.7.2)

0.7.1 을 설치한 뒤 **"대화 중"인데 말을 걸어도 제미나이 답장이 없다**, 그리고 회사에서 **Buds3 Pro 를 끼고 있으면 "연결 중…"에서 멈춘다**는 보고가 있었습니다. 코드에서 원인을 찾아 고쳤습니다.

### 원인

1. **오디오 초점만 잃어도 마이크가 영구 음소거** — 0.7.1 `LiveSessionService.onFocusLost()` 는 초점을 잃으면 무조건 `uplinkMuted=true` 로 잠갔고, 초점이 돌아오지 않으면(`onFocusGained` 가 안 오면) 풀리지 않았습니다. 그래서 상태는 "대화 중"인데 마이크 소리가 Gemini 로 한 바이트도 가지 않아 답장 글자·소리가 모두 없었습니다.
2. **폰 경로에서 통화 모드·VOICE_COMMUNICATION 을 억지로 잡음** — "안경으로 대화하기"가 꺼져 있어도 `AudioRouter.routeToPhone()` 이 `MODE_IN_COMMUNICATION` + 스피커폰을 잡고, `AudioEngine` 이 그 전에 `VOICE_COMMUNICATION` 마이크를 열었습니다. 삼성 폰에서는 통화 모드가 아닐 때 이 조합이 **무음(0)만 나오거나** 연결된 이어폰으로 소리가 빠졌습니다.
3. **Buds3 Pro 가 "안경"으로 잡힘** — `AudioRouter.pickDevice()` 가 이름을 보지 않고 "연결된 기기가 하나뿐이면 그 기기"를 골라 Galaxy Buds3 Pro 를 안경으로 라우팅했습니다(스크린샷의 `안경으로 대화합니다: 성식의 Buds3 Pro`).
4. **연결 실패가 "연결 중…"으로 남음** — `GeminiLiveClient` 에 연결 시간 초과가 없었고, setup 단계에서 서버가 오류를 보내면(예: 모델 이름·API 키) 도구 없이 한 번 재시도한 뒤 **`onError` 만 띄우고 상태는 "연결 중…" 그대로** 마이크를 쥔 채 멈췄습니다.
5. **`⏻` 문자가 갤럭시 폴드에서 네모(▯)로 깨짐** → **`🛑`** 로 교체.

### 수정

- **`AudioRouter`** — 라우팅을 동기 처리로 바꿔 **대화 마이크를 열기 전에** 경로를 확정합니다. 연결된 HFP 기기 중 **HeyCyan 안경 이름 또는 저장해 둔 안경 주소**일 때만 안경으로 가고, 이어폰·스마트워치만 있으면 `MODE_NORMAL` 폰 경로로 깔끔히 떨어집니다. 폰 경로에서는 `MODE_IN_COMMUNICATION`·SCO·스피커폰을 잡지 않습니다.
- **`AudioEngine`** — `start(listener, glassesRoute)` 로 경로를 받아 폰 경로면 **일반 `MIC` 소스**(내장 마이크 지정) + 내장 스피커 지정·`VOICE_COMMUNICATION` 폴백, 안경 경로면 `VOICE_COMMUNICATION`(실패/0 무음 시 `MIC` 자동 재시도, 40ms × 25 = 1초 무음 감지). 입력 최대 진폭(`peakAmplitude`)을 재서 "들어오는 중/소리 없음" 판단에 씁니다.
- **`LiveSessionService` + `MicDiagnostics`(신규)** — 업링크 잠금을 한 곳(`refreshUplinkMute`)에서 정합니다: **통역 번역 재생 중**이거나 **실제 다른 앱 통화/녹음 중**(`AudioYieldGuard.isBusyNow()`)일 때만 잠그고, 오디오 초점 상실만으로는 잠그지 않습니다. 1초 진단 타이머가 잠금을 다시 점검하고 화면 문구를 갱신합니다.
- **`GeminiLiveClient`** — 연결 시작(소켓 열기)부터 `setupComplete` 까지 **10초 시간 초과**(`SETUP_TIMEOUT_MS`) → `"연결 실패 — 응답 없음(10초)"`, HTTP 400/401/403/404 는 재시도 없이 **`"연결 실패 — HTTP 4xx"`** + 원인 문장, `onOpen` 의 setup 전송 예외도 `onError` 로 전달, 이전 소켓 콜백은 세대 번호로 무시, 모든 실패는 `onDisconnected(reason)` 로 세션·마이크를 정리하고 상태 줄에 원인을 남깁니다.
- **화면** — 상태 카드에 작은 **마이크 진단 줄** 추가(`대화 중 · 마이크 소리 들어오는 중` / `대화 중 · 소리 없음 (음소거/마이크 확인)` / `대화 중 · 마이크 잠시 멈춤 (통화)` / `연결 중 · 마이크 입력 확인 중…`), **[🛑 앱 완전 종료]** 는 **화면 맨 아래**로 내리고 **실시간 대화** 카드를 그 위로 올려 글자가 크게 보이게 했습니다.

### 검증

- `gradle assembleDebug` 성공(versionName `0.7.2`, versionCode `10`), `lintDebug` **오류 0건**(경고 43건), `apksigner verify` 로 이전 버전과 **같은 서명 키**(SHA-256 `dbf4d2cd…a1ba1b3`) 확인
- Robolectric 단위 테스트 **56개 전부 통과** (신규 `MicRouteTest` 10개): 초점 상실만으로는 잠그지 않음, 진단 상태 5종, PCM 진폭 계산, Buds3 Pro·스마트워치를 안경으로 고르지 않음, 폰 경로 `MODE_NORMAL`, 안경 없을 때 폰 폴백, 연결 실패 분류·10초 상수, 실시간 대화 카드가 🛑 버튼보다 위·버튼이 맨 아래, 마이크 진단 줄 표시/숨김

## 🔇 다른 앱 마이크 양보 + 🛑 앱 완전 종료 (0.7.1)

### 무슨 일이 있었나 (0.7.0)

0.7.0 을 설치한 뒤 **대화가 아예 되지 않고, 피클 앱의 통화·음성인식까지 먹통**이 됐고 앱을 지우자 바로 돌아왔습니다. 원인은 세 가지였습니다.

1. **호출 대기가 마이크를 영원히 쥐고 있었다.** `WakeWordEngine` 은 `AudioRecord` 를 계속 열어 둔 채 백그라운드 포그라운드 서비스로 살아 있었고, 다른 앱이 마이크를 요청해도 **양보하는 코드가 없었습니다.** 안드로이드에서 마이크는 사실상 한 앱만 쓰므로 피클 통화·음성인식이 마이크를 얻지 못했습니다. (앱을 지우면 프로세스가 사라져 마이크가 놓여서 바로 살아났습니다)
2. **호출어 엔진을 멈추는 순서가 뒤집혀 있었다.** `stop()` 이 `AudioRecord.stop()`/`release()` 보다 **스레드 join 을 먼저** 했습니다. 다른 앱이 마이크를 잡고 있으면 `read()` 가 막혀 join 이 1.5초 시간 초과로 끝나고, 그 뒤에야 마이크를 놓았습니다. 그 사이 대화(`AudioEngine`)가 마이크를 열어 **두 곳에서 동시에 마이크를 잡는** 일이 생겨 대화가 아예 시작되지 않았습니다. 시작 실패도 “마이크를 열 수 없습니다”만 띄우고 다시 시도하지 않았습니다.
3. **연결이 죽어도 마이크를 놓지 않았다.** 재연결까지 모두 실패하면 상태 문구만 바꾸고 세션(과 마이크)은 그대로 열어 둔 채 멈춰 있었습니다.

### 어떻게 고쳤나

- **`AudioYieldGuard` (신규)** — 다른 앱 마이크·통화 감시자
  - `AudioManager.registerAudioRecordingCallback` (API 24+) 으로 **다른 패키지(≠ com.kangseongsig.w630t)** 녹음이 시작되면 즉시 알립니다. 패키지명은 `getClientPackageName()`/`isClientActive()` 를 리플렉션으로 읽습니다(빌드용 `android.jar` 에 메서드가 빠져 있어 직접 호출은 컴파일되지 않음). API 29+ 에서는 시스템이 **우리 녹음을 막았는지**(`isClientSilenced()`)도 함께 봅니다.
  - `AudioManager.getMode()` 를 0.7초마다 확인해 **전화(MODE_IN_CALL)·벨(MODE_RINGTONE)·통화(MODE_IN_COMMUNICATION)** 상태를 잡습니다. 대화 중에는 우리가 직접 `MODE_IN_COMMUNICATION` 을 쓰므로 **전화만** 양보 사유로 봅니다.
  - 대화 중에는 `OnAudioFocusChangeListener` 도 등록합니다(USAGE_VOICE_COMMUNICATION, `AUDIOFOCUS_GAIN_TRANSIENT`). 다른 앱이 초점을 가져가면 마이크 업링크를 잠시 멈춥니다.
  - 판단은 `AudioYieldGuard.Policy` — **비켜 줄 때 YIELD, 끝난 뒤 2초(2000ms) 조용하면 RESUME** 을 한 번씩만 돌려주는 상태 기계. 기기 없이 단위 테스트합니다.
- **호출 대기 중에는 SCO·통화 모드를 잡지 않는다**: `startWakeListening()` 은 `AudioRouter.resetOwnedAudioMode()` 로 *우리가 남긴* 오디오 상태만 되돌리고(VoIP·전화 중이면 건드리지 않음), 그 뒤 일반 마이크(`VOICE_RECOGNITION`→`MIC`, 16kHz)로만 듣습니다. 다른 앱이 마이크를 쓰는 중이면 **마이크를 열지 않고 기다립니다**(알림: “통화 중 — 마이크를 놓고 기다립니다”).
- **양보 → 재개 흐름**: 다른 앱 녹음/통화가 시작되면 `WakeWordEngine.stop()` 으로 마이크를 **즉시** 놓고 기다리며, 2초 조용해지면 `startWakeListening()` 이 조용히 다시 듣습니다. 화면·알림 문구도 “잠시 비켜 두었습니다 — 끝나면 다시 듣습니다”로 바뀝니다.
- **`WakeWordEngine.shutdown()`** — `running=false` → **`AudioRecord.stop()`(막힌 `read()` 를 깨움)** → `Thread.join(timeout)` → **`release()`** 순서로 바꿔, 마이크를 반드시 놓고 나서 다음 단계로 갑니다.
- **`SessionMicHandoff` (신규)** — 대화 시작 전 순서를 한 곳에 모읍니다: ① 호출어 엔진 정지 + 마이크 해제를 **동기적으로 확인** → ② 대화 마이크 열기 → ③ 실패하면 250ms 간격으로 **3회까지 재시도**. 마이크가 열린 뒤에야 Gemini 연결을 시작합니다.
- **연결 끊김 정리**: 자동 재연결까지 모두 실패하면 `onDisconnected()` 로 세션을 정리해 **마이크를 놓고**(호출 대기 설정이 켜져 있으면 대기로 복귀) 상태를 “연결 끊김 — 마이크를 놓았습니다”로 표시합니다. 오디오 초점·SCO·통화 모드도 함께 해제합니다.
- **대화 중 다른 앱이 마이크를 계속 쓰면**(3초) 업링크를 멈췄다가 **대화를 정리하고 마이크를 완전히 놓습니다**(“다른 앱이 마이크를 쓰고 있어 대화를 멈췄습니다”).

### 🛑 앱 완전 종료

메인 화면 맨 아래 **[🛑 앱 완전 종료]** 버튼 또는 포그라운드 알림의 **[🛑 완전 종료]** 액션(`ACTION_FULL_EXIT`)이 한 번에 다음을 합니다.

1. `Prefs` 의 **호출 대기·폰 카메라를 OFF** (재부팅·재개 때 혼자 다시 켜지지 않게)
2. Live 대화 종료, `WakeWordEngine` 완전 정지 + `AudioRecord.release()`, 폰 카메라·BLE 정지
3. 블루투스 SCO 해제 · `setCommunicationDevice(null)` · `setSpeakerphoneOn(false)` · **`setMode(MODE_NORMAL)`** · 오디오 초점 반납 · WakeLock 해제
4. `AppExit.finishAll()` 로 열려 있는 모든 화면 (`MainActivity`·`SettingsActivity`·`InterpreterActivity`·`LogActivity`·`GuideActivity`) `finishAffinity()`
5. `stopForeground(STOP_FOREGROUND_REMOVE)` → `stopSelf()` → 0.4초 뒤 **프로세스까지 종료**(백그라운드에 아무것도 남기지 않음)

버튼은 실수 방지를 위해 한 번 확인 창을 띄웁니다(“앱을 완전히 종료할까요?”).

### 검증

- `gradle assembleDebug` 성공(versionName `0.7.1`, versionCode `9`), `lintDebug` **오류 0건**(경고만), `apksigner verify` 로 **이전 버전과 같은 서명 키**(SHA-256 `dbf4d2cd…a1ba1b3`) 확인
- Robolectric 단위 테스트 **46개 전부 통과** (신규 `AudioYieldTest` 15개 포함): 양보/2초 안정화 재개, 통화·녹음 판정, **마이크 stop→join→release 순서**, 스레드가 막혀도 마이크는 놓는지, 대화 전 넘겨받기 순서와 재시도, 호출 대기 전 통화 모드 복구, 완전 종료 버튼→서비스 인텐트, 서비스가 설정·대기·서비스를 정리하는지, 열린 화면 전부 닫기, 알림의 [🛑 완전 종료] 버튼

## 🎛️ 기기별 호출어 선택 + HeyCyan 계열 안경 (0.7.0)

### 호출어 프리셋 5종 + 직접 입력

여러 대의 폰으로 테스트할 때 모두 "헤이 제니"로 반응해 한꺼번에 켜지는 문제를 막기 위해, **설정 → 호출어**에서 기기마다 다른 호출어를 고릅니다.

| 프리셋 | 영어 | Vosk 문법 문구 (모두 내장 모델 어휘에 있음) |
| --- | --- | --- |
| 헤이 제니 | Hey Jenny | `hey jenny`, `hey jennie`, `hey jenni`, `he jenny`, `he jennie`, `he jenni` |
| 헤이 루시 | Hey Lucy | `hey lucy`, `hey luci`, `hey lucie`, `hey lucia` |
| 헤이 자비스 | Hey Jarvis | `hey jarvis`, `hey jervis`, `hey travis`, `hey tavis` |
| 헤이 맥스 | Hey Max | `hey max`, `hey mac`, `hey macks` |
| 헤이 코코 | Hey Coco | `hey coco`, `hey koko`, `hey koco`, `hey cocoa` |

- **어휘 확인**: 내장 `vosk-model-small-en-us-0.15` 의 `Gr.fst` 단어 표에서 뽑은 **152,179 단어**(`assets/wake_vocab.txt`)로 프리셋·직접 입력 단어가 실제 사전에 있는지 확인합니다.
- **검출 시험**: 한국어 TTS 6음성 + 영어 TTS 3음성으로 프리셋별 시험 — 제니 9/9 · 루시 9/9 · 자비스 8/9 · 맥스 9/9 · 코코 9/9. 다른 프리셋 단어 36개, 한국어 일반 문장·긴 문장, 단독 이름 10개에서 **오검출 0건**.
- **판정은 최종 결과(final)에서만**: 부분 결과(partial)까지 보면 다른 이름이 잠깐 호출어처럼 보이는 오검출이 있어(예: "헤이 루시"가 자비스 문법에서 `hey travis`로 잠깐 보임), 발화가 끝나며 나오는 최종 결과에서만 호출어를 확인합니다.
- **직접 입력(영문)**: 공백 기준 단어로 문법을 만듭니다. 모델 사전에 없는 단어면 저장할 때 "모델 사전에 없는 단어입니다: OOO" 로 안내하고 저장하지 않습니다. 다른 이름이 직접 입력한 호출어로 강제로 받아써지지 않도록 프리셋 이름 문구를 문법에 '지나가는 소리(decoy)'로 함께 넣되, 판정은 직접 입력한 문구에만 합니다.
- **동적 반영**: 메인 화면 호출 대기 카드 제목(`🎙️ "헤이 루시" 호출 대기`), 안내 문구, 포그라운드 알림 제목이 고른 호출어로 바뀝니다. 대기 중에 설정에서 호출어를 바꿔 저장하면 `LiveSessionService` 가 `WakeWordEngine` 을 새 호출어로 **즉시 재시작**합니다(`ACTION_WAKE_REFRESH`).
- **저장 위치**: `Prefs.wakeWordId()` · `Prefs.wakeWordLabel()` · `Prefs.wakeWordGrammar()` (SharedPreferences `wake_word_id`, `wake_word_custom`). 저장된 문법이 비정상이면 안전하게 기본 호출어("헤이 제니")로 돌아가고, 인식기 초기화가 실패하면 대기를 멈추고 안내합니다.

### HeyCyan 계열 안경 (W610·M88·M01·M02S·W640T·W650T 등)

- `HeyCyanNames.java` — CyanBridge 의 `HeyCyanNameHints.BUILTIN`(2026-12-02 벤더 스캔 목록 338개) + `M88`·`M88Pro`·`M88T`·`W630` 를 합친 **342개 접두사** 목록.
- `GlassesBle.looksLikeGlasses()` 가 이 목록으로 판정하고, BLE 스캔은 이름 필터 없이(12초, 저지연) 광고를 받아 callback 에서 목록으로 거릅니다. (예전 `W630T` 이름·서비스 UUID 필터만으로는 W610·M88 등을 놓침)
- 스캔 중 목록에 오른 안경은 설정 화면 **"찾은 안경 (눌러서 등록)"** 버튼으로 보이고, 누르면 그 안경으로 저장·연결합니다. 처음 잡힌 안경은 예전처럼 자동 등록됩니다.
- `AudioRouter` 의 블루투스 통화 라우팅과 페어링된 안경 표시도 같은 목록을 씁니다.
- 메인 화면 왼쪽 상단의 `W630T LIVE` / `W630T 라이브` 제목 문구는 제거해 헤더를 우측 아이콘 버튼만 남겼습니다.

## 🛠 v0.4.1 — 실행 크래시 수정

0.4.0 은 앱을 켜자마자 종료되는 문제가 있었습니다. 원인과 수정 내용입니다.

- **원인**: 모드 선택 스피너가 쓰는 `res/layout/item_spinner_selected.xml` 의 최상위 뷰가 `LinearLayout`(화살표 아이콘 포함)인데,
  `new ArrayAdapter<>(this, R.layout.item_spinner_selected, presets)` 로 레이아웃만 넘겼습니다.
  `ArrayAdapter` 는 넘긴 레이아웃의 최상위 뷰를 `TextView` 로 캐스팅하므로 첫 화면을 그리는 순간
  `java.lang.ClassCastException: LinearLayout cannot be cast to TextView` →
  `IllegalStateException: ArrayAdapter requires the resource ID to be a TextView` 로 앱이 죽었습니다.
  (`AbsSpinner.onMeasure` → `ArrayAdapter.getView` 경로, 첫 프레임에서 100% 발생. 설정 화면의 모델 스피너도 같은 코드였음)
- **수정**: `new ArrayAdapter<>(this, R.layout.item_spinner_selected, android.R.id.text1, presets)` 처럼 글자를 넣을 `TextView` id 를 함께 넘깁니다(기본/설정 화면 모두).
  스피너 준비가 실패해도 화면이 죽지 않도록 기본 레이아웃으로 넘기는 안전장치도 넣었습니다.
- **추가**: `W630tApp`(`Application`) + `CrashLog` — 잡히지 않은 오류가 나면 `last_crash.txt` 에 남기고,
  다음 실행 때 메인 화면에서 그 내용을 보여 줍니다(어떤 오류로 꺼졌는지 바로 확인 가능).

## 동작 방식 (개발 메모)

- **Gemini Live**: `wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=...`
  - 입력 16kHz mono PCM16 (`audio/pcm;rate=16000`), 출력 24kHz mono PCM16
  - 사진은 같은 세션에 `realtimeInput.video` (`image/jpeg`)로 넣고 질문 문장을 `realtimeInput.text`로 보냅니다
  - `sessionResumption` 핸들로 끊김·`goAway` 후 자동 재연결, 120초 무입력 타임아웃 방지용 무음 keepalive
  - 음성 명령은 Live API **함수 호출(tool)** 로 선언 → `toolCall` 수신 → `toolResponse` 회신 (`open_navigation`, `play_music`, `look_and_answer`, `switch_mode`, `end_session`, `open_screen`, `toggle_phone_camera`, `launch_app`, `search_in_app`)
  - 폰 카메라 프레임도 같은 경로(`realtimeInput.video`)로 1.8초마다 한 장씩 보냅니다
- **사진 질문(REST)**: `POST /v1beta/models/{model}:generateContent` with `inlineData` image/jpeg, `maxOutputTokens` 4096. 모델은 `gemini-2.5-flash` → `gemini-2.0-flash` → `gemini-flash-latest` 순으로 시도(그 뒤 `listModels`의 안정 모델)하고 되는 것을 기억합니다. 429/500/503·빈 응답이면 다음 모델로 폴백합니다.
- **안경 BLE**: HeyCyan 서비스 `de5bf728-d711-4e47-af26-65e3012a5dc7`, 쓰기 `de5bf72a`(0.9.20부터 `WRITE_TYPE_NO_RESPONSE`(1), 244바이트 캡, `onCharacteristicWrite` 최대 50ms 대기 + 조각 사이 최소 8ms 간격), 알림 `de5bf729`
  - 프레임: `BC | opcode | len(2 LE) | CRC16-MODBUS(payload)(2 LE) | payload`
  - 촬영: 화질 명령 `0x41` + `{02,01,06,q,q}`(마지막 적용 화질과 다를 때만) → `{02,01,01}`(사진). 사진 준비 알림 `0x73` type `0x02`(payload[5] == 1 이면 버스트)가 오면 즉시 수신 시작, 버스트 요청 `0xFD` + `{01,FF,FF,01,00}` 1회, 일반 요청 `0xFD` + `{01,idxLo,idxHi}`(조각 수신마다 다음 1개, AHEAD 1), 응답 조각은 7~8바이트 전체 수, 9~10바이트 번호, 11바이트부터 데이터
  - 0.9.21: 화질 명령 뒤 대기 `QUALITY_SETTLE_MS = 250ms`(v0.9.15 값), 빈 세션 재시도 `MAX_EMPTY_SESSIONS = 20`(각 400ms → 약 8초), 실패 오류 문구 끝에 `GlassesCamera.Diagnostics` 요약 `(73준비=O/X, 버스트=O/X, 폴백=O/X, 41보고=앞 6바이트 hex/없음, 빈세션=N)`
  - Wi-Fi 전송(0.8.0): 전송 모드 `0x41` `{02,01,04,02}` → 핫스팟 알림 `0x41` `02 01 04 <state> <ssidLen> <pskLen> <ssid> <psk>`, 기기 알림 `0x73` type 8 = 안경 IPv4, HTTP `http://<ip>/files/media.config` → `http://<ip>/files/<name>`, 종료 `0x41` `{02,01,09}` (0.8.1: `AndroidManifest.xml` 에 `android:usesCleartextTraffic="true"` 로 이 평문 HTTP 허용)
  - 안드로이드 벤더 SDK(AAR)는 쓰지 않고 이 규약을 직접 구현했습니다(`HeyCyanProtocol.java`).
- **오디오 라우팅**: HFP. Android 12+ `AudioManager.getAvailableCommunicationDevices()` → `setCommunicationDevice(SCO)`, 그 아래는 `startBluetoothSco()`
- **통역 라우팅**: 통화 트랙(안경) + 미디어 트랙(폰 스피커)을 동시에 열어 두고 자막 언어에 따라 갈아탐. `AudioEngine.setOutputRoute()` / `LangDetect` / `InterpreterActivity`
- **알림**: `NotificationListenerService` + `TextToSpeech`(USAGE_VOICE_COMMUNICATION)

## 빌드

```bash
# JDK 17 + Android SDK(compileSdk 34) 필요
gradle assembleDebug
# 테스트(로보렉트릭): android-all jar 가 필요하면 ROBOLECTRIC_DEPS 로 폴더를 지정
gradle testDebugUnitTest
```

> 0.6.0 부터 호출어 모델(약 68MB)이 assets 에 들어가 APK 가 약 66MB 입니다. (0.7.0 에서 호출어 어휘 목록 `wake_vocab.txt` 1.3MB 가 더해집니다)
> Vosk 네이티브 라이브러리는 `arm64-v8a`, `armeabi-v7a` 두 가지로만 넣어 크기를 줄였습니다.

`.github/workflows/build-apk.yml` 는 저장소에 워크플로 파일을 쓸 권한(`workflows`)이 있는 계정에서 추가하면
푸시할 때마다 APK를 자동 빌드해 `latest` 릴리스에 올립니다.
같은 내용을 `ci/build-apk.yml` 에 두었으니, GitHub 웹에서 이 파일을 `.github/workflows/build-apk.yml` 로
추가하면 자동 빌드가 켜집니다.
