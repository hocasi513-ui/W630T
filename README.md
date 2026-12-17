# W630T 라이브 (W630T Gemini Live)

W630T AI 안경(HeyCyan 계열)과 **개인 Gemini API 키**로 Gemini Live 실시간 음성 대화를 쓰기 위한 안드로이드 앱입니다.
CyanBridge 같은 앱의 하루 사용 시간 제한 없이, 자기 API 키로 쓰는 것이 목표입니다.

APK는 GitHub Actions가 자동으로 빌드해서 Release에 올립니다. 폰에서는 아래 주소만 열면 됩니다.

```
https://github.com/hocasi513-ui/W630T/releases/latest/download/app-debug.apk
```

## 폰에 설치하기 (안드로이드)

1. 위 주소를 폰 크롬에서 연다 → `app-debug.apk` 다운로드
2. 다운로드 알림을 눌러 설치 (처음이면 "출처를 알 수 없는 앱 허용"을 한 번 켜야 합니다)
3. 앱 이름은 **W630T 라이브** 입니다

## 처음 설정

1. **Gemini API 키 발급**: https://aistudio.google.com/apikey 에서 Google 계정으로 로그인 → `Create API key` → 키 복사 (`AIza...`)
2. 앱에서 **설정** → API 키 칸에 붙여넣기 → **저장**
3. 모델은 기본 `gemini-live-1` 그대로 두면 됩니다. (다른 Live 모델을 쓰려면 목록에서 선택)
4. AI 성격(시스템 프롬프트)은 기본값이 한국어 짧은 답변으로 되어 있습니다. 원하면 고치세요.

> API 키는 폰의 앱 저장소(SharedPreferences)에만 저장되고, Google Gemini 서버(`generativelanguage.googleapis.com`)로만 전송됩니다. 코드에는 키가 들어 있지 않습니다.

## W630T 안경 연결

안경 소리(마이크·스피커)를 쓰려면 **블루투스 통화(HFP) 페어링**이 되어 있어야 합니다.

1. 안경 전원을 켜고 폰 가까이 둡니다 (기존 Prism Pro 앱은 완전히 종료)
2. 앱 **설정** → **안경 찾기 (BLE)** : 안경이 광고하는 HeyCyan BLE 서비스를 찾아 이름/주소를 저장하고, 배터리·펌웨어가 있으면 표시합니다
3. 앱 **설정** → **블루투스 페어링** : 이미 다른 앱으로 페어링한 적이 있으면 바로 "이미 페어링됨"으로 나오고, 아니면 페어링 확인 창이 뜹니다 → 확인
4. **안경으로 대화하기** 스위치가 켜져 있는지 확인 → **저장**

안경이 연결돼 있지 않으면 자동으로 **폰 마이크/스피커**로 대화합니다 (앱 화면에 어디로 나가는지 표시됩니다).

## 대화하기

- 메인 화면에서 **대화 시작** → Gemini가 연결되면 "대화 중"으로 바뀝니다
- 안경(또는 폰)에 대고 말하면 AI가 음성으로 답합니다. 화면에 대화 내용도 함께 표시됩니다
- **대화 종료**를 누르거나 알림의 **중지**를 누르면 끝납니다
- 화면이 꺼져도 대화가 유지됩니다 (포그라운드 서비스, 알림 표시됨)

### 안경 버튼으로 켜고 끄기

안경 버튼이 **미디어 키(재생/일시정지)** 로 들어오는 펌웨어라면, 앱이 그 신호를 받아 대화를 켜고 끕니다.
일부 펌웨어는 제조사 앱에만 버튼 신호를 보내므로, 이 경우 안경 버튼은 동작하지 않습니다.

## 동작 방식 (개발 메모)

- **Gemini Live**: `wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=...`
  - 입력 16kHz mono PCM16 (`audio/pcm;rate=16000`), 출력 24kHz mono PCM16
  - `sessionResumption` 핸들로 끊김·세션 교체(`goAway`) 후 이어서 자동 재연결
  - 120초 무입력 타임아웃을 피하려고 조용할 때 40ms 무음을 보냄
- **안경 BLE**: HeyCyan 서비스 `de5bf728-d711-4e47-af26-65e3012a5dc7` 를 광고/노출.
  상태 확인(연결, 표준 배터리 0x180F·펌웨어 0x180A가 있을 때)에만 쓰고, 제조사 전용 명령(사진 촬영, 버튼 이벤트, OTA)은 넣지 않았습니다.
- **오디오 라우팅**: 블루투스 HFP. Android 12+ 는 `AudioManager.setCommunicationDevice()`, 그 아래는 `startBluetoothSco()`. 통화 모드(`MODE_IN_COMMUNICATION`)로 안경 마이크/스피커를 씁니다.

## 빌드

GitHub Actions (`.github/workflows/build-apk.yml`)가 `main` 브랜치에 푸시될 때마다
`gradle assembleDebug` 로 APK를 만들고, 워크플로 아티팩트와 `latest` 릴리스에 올립니다.

로컬에서 빌드하려면 JDK 17 + Android SDK(compileSdk 34)가 필요합니다:

```bash
gradle assembleDebug   # 또는 Android Studio 에서 열고 Run
```

## 아직 확인이 필요한 부분

- 실제 W630T 기기에서의 블루투스 HFP 동작은 기기/펌웨어에 따라 다릅니다 (아래 문서의 "주의사항" 참고).
- 안경이 표준 배터리 서비스를 노출하지 않으면 배터리 %는 표시되지 않습니다.
