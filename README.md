# W630T 라이브 (W630T Gemini Live)

W630T AI 안경(HeyCyan 계열)과 **개인 Gemini API 키**로 Gemini Live 실시간 음성 대화를 쓰는 안드로이드 앱입니다.
CyanBridge 같은 앱의 하루 사용 시간 제한 없이, 자기 API 키로 쓰는 것이 목표입니다.

## 폰에 설치하기

```
https://github.com/hocasi513-ui/W630T/releases/latest/download/app-debug.apk
```

1. 위 주소를 폰 크롬에서 연다 → `app-debug.apk` 다운로드
2. 다운로드 알림을 눌러 설치 (처음이면 "출처를 알 수 없는 앱 허용"을 한 번 켜야 합니다)
3. 앱 이름은 **W630T 라이브** 입니다

## 되는 기능

| 기능 | 설명 |
| --- | --- |
| Gemini Live 실시간 대화 | 개인 API 키로 직접 연결. 하루 사용 시간 제한 없음(구글 API 사용량/요금 기준). 끊기면 세션을 이어서 자동 재연결 |
| 안경 마이크·스피커 | 블루투스 통화(HFP) 경로로 안경에 대고 말하고 안경으로 답을 듣기. 안경이 없으면 폰 마이크/스피커로 자동 전환 |
| 안경 상태 | BLE로 연결 확인, 표준 배터리·펌웨어 서비스가 있으면 배터리 %/펌웨어 표시 |
| 3가지 모드 | **자유 대화**(기본 비서) · **통역 (한↔영)** · **운전·이동**(한 문장으로 짧게) |
| 화면 꺼짐 유지 | 포그라운드 서비스라 폰을 주머니에 넣어도 대화가 계속됨 |
| 대화 화면 자막 | 내가 한 말과 AI 답변이 화면에 함께 표시됨 |
| 자동 노트 | 대화를 마치면 노트로 자동 저장 → 메인 화면 [기록]에서 다시 보기 |
| 알림 읽어주기 | 카카오톡·문자·텔레그램·왓츠앱·라인·밴드 알림을 TTS로 읽어 줌(안경 스피커) |
| 음성 명령 | "○○까지 길 안내해줘", "○○ 음악 틀어줘" → Gemini가 지도/음악 앱을 열어 줌 |
| 안내 화면 | 처음 실행하면 단계별 안내가 자동으로 뜸 ([도움말]로 다시 보기) |

## 처음 설정

1. **Gemini API 키 발급**: https://aistudio.google.com/apikey → `Create API key` → `AIza...` 복사
2. 앱 **설정** → API 키 붙여넣기 → **저장**
3. 모델은 기본 `gemini-live-1` 그대로 두면 됩니다
4. 알림 읽어주기를 쓸 경우: **설정** → [알림 접근 설정 열기] → 목록에서 **W630T 라이브** 허용

> API 키는 폰의 앱 저장소(SharedPreferences)에만 저장되고 `generativelanguage.googleapis.com` 으로만 전송됩니다. 코드에는 키가 없습니다.

## W630T 안경 연결

1. 안경 전원을 켜고 폰 가까이 (기존 Prism Pro 앱은 완전히 종료)
2. **설정** → **안경 찾기 (BLE)** → 안경이 잡히면 이름/주소가 저장되고 상태가 표시됨
3. **설정** → **블루투스 페어링** → 폰 화면의 확인 창 누르기
   (예전에 Prism Pro 등으로 페어링한 적이 있으면 "이미 페어링됨"으로 나옵니다)
4. **안경으로 대화하기** 스위치가 켜져 있는지 확인 → **저장**

## 대화하기

- 메인 화면에서 모드(자유/통역/운전)를 고르고 **대화 시작**
- "대화 중"이 되면 안경이나 폰에 대고 말합니다. 답은 안경 스피커로, 글은 화면에
- **대화 종료** 또는 알림의 **중지** → 대화가 노트로 저장됨

## 동작 방식 (개발 메모)

- **Gemini Live**: `wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=...`
  - 입력 16kHz mono PCM16 (`audio/pcm;rate=16000`), 출력 24kHz mono PCM16
  - `sessionResumption` 핸들로 끊김·`goAway` 후 자동 재연결, 120초 무입력 타임아웃 방지용 무음 keepalive
  - 음성 명령은 Live API **함수 호출(tool)** 로 선언 → `toolCall` 수신 → `toolResponse` 회신
- **안경 BLE**: HeyCyan 서비스 `de5bf728-d711-4e47-af26-65e3012a5dc7`. 상태 확인에만 사용
- **오디오 라우팅**: HFP. Android 12+ `AudioManager.getAvailableCommunicationDevices()` → `setCommunicationDevice(SCO)`, 그 아래는 `startBluetoothSco()`
- **알림**: `NotificationListenerService` + `TextToSpeech`(USAGE_VOICE_COMMUNICATION)

## 빌드

```bash
# JDK 17 + Android SDK(compileSdk 34) 필요
gradle assembleDebug
```

`.github/workflows/build-apk.yml` 는 저장소에 워크플로 파일을 쓸 권한(`workflows`)이 있는 계정에서 추가하면
푸시할 때마다 APK를 자동 빌드해 `latest` 릴리스에 올립니다.
같은 내용을 `ci/build-apk.yml` 에 두었으니, GitHub 웹에서 이 파일을 `.github/workflows/build-apk.yml` 로
추가하면 자동 빌드가 켜집니다.
