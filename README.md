# AG66 라이브 (AG66 / EYEVUE·FUNSEEK 전용)

성식 님이 후배에게 구매 요청한 **AG66 (EYEVUE·FUNSEEK 계열) AI 안경**을 위해 별도로 만든 전용 앱입니다.
기존 **에어 보이스 AI**(`com.kangseongsig.w630t`, W630T용)와 **별개 앱**이라 같은 폰에 나란히 설치할 수 있습니다.

- 패키지 ID: `com.kangseongsig.ag66`
- 앱 이름: **AG66 라이브**
- 버전: `versionName 0.1.0` / `versionCode 1` (첫 배포)
- 다운로드: https://github.com/hocasi513-ui/W630T/releases/download/ag66-v0.1.0/ag66-live-v0.1.0.apk
- 소스 브랜치: `ag66` (기존 `main` 브랜치와 `latest` 릴리스는 그대로 둡니다)
- 소스 폴더: `/workspace/ag66-gemini-live`

## 이 앱에 들어간 것

### 1. 검증된 v0.7.9 코어 그대로
`w630t-gemini-live` 의 최신 `main`(v0.7.9, 에어 보이스 AI) 소스를 그대로 가져와 패키지·앱 이름·버전만 바꿨습니다.

- 기본 모델 `gemini-3.8-live` + 자동 폴백, 25초 연결 타임아웃과 단계 표시
- 0.5초 `AudioTrack` 버퍼 + 120ms 프리버퍼
- 대화 중 블루투스 ↔ 폰 스피커 실시간 자동 전환(`AudioDeviceCallback`), 무연결 시 폰 아래 스피커 출력, 폰 스피커 에코 잠금
- `통역 화면` 상대 언어 선택(자동/영어/일본어/중국어/스페인어/베트남어) + 외국어 한국어 전용 규칙
- 기기별 호출어(`헤이 제니` 등) · AI 성격 기본값(개인 이름 없음) · `🛑 앱 완전 종료`
- 음성 명령(모드 전환·화면 열기·앱 열기·**눈앞 찍어 묻기** 등), 폰 카메라 실시간 보기, 알림 읽어주기

### 2. AG66 (EYEVUE·FUNSEEK) 안경 연결 & AI 사진 촬영 (신규)

CyanBridge(`com.fersaiyan.cyanbridge`, Apache-2.0)의 EYEVUE 구현을 정밀 분석해 **순수 Java + Android BLE API**로 이식했습니다.
**벤더 `.aar` · SDK 바이너리는 전혀 쓰지 않았습니다.** EYEVUE 연결과 AI 사진 촬영은 모두 표준 BLE GATT 프로토콜만으로 동작합니다.

| 파일 | 내용 |
| --- | --- |
| `EyevueProtocol.java` | 패킷 규약 `AB 55 len cmd payload crc` / 응답 `AC 55 …`, CRC, 명령·응답 빌더, 배터리·고객코드·장치정보·음성비서 상태 파서, 조각 나뉜 알림용 `FrameDecoder` |
| `EyevuePhotoAssembler.java` | AA15 AI 사진 스트림(`52 58 len cmd payload crc 58 52`)을 조각 주소별로 다시 맞추는 조립기. 0x97 시작 / 0x98 조각(496바이트) / 0x99 끝, 시작 4초·무응답 1.5초·`3초 + 크기/1500B/s` 제한, 빠진 조각(`hasGap`) 표시 |
| `EyevuePhotoResult.java` | 사진 전송 결과(JPEG, 완성 여부, 빠진 조각 주소, 끝 표시 FF D9 등) |
| `EyevueNames.java` | 스캔 이름·서비스 UUID 판정: **AG66 / EYEVUE / FUNSEEK** 강한 단서, EyeVue 모델 접두사(S3·E900·AG19·AG66·CY02·"Q1 "·S100), **서비스 UUID AA12** |
| `GlassesBle.java` | AG66(EyeVue) GATT 경로 추가: 서비스 AA12, 쓰기 AA13(`WRITE_TYPE_DEFAULT`, 차례대로 1건씩 + 타임아웃), 명령 알림 AA14, 사진 알림 AA15, CCCD 알림 순차 설정, MTU 517 요청, LE 2M PHY, 사진 직전 MTU 511 이상 확인·`CONNECTION_PRIORITY_HIGH`, 시작 조회(고객코드·배터리·용량·음성비서 상태·장치정보), AI 호출어 자동 켜기, 배터리·모델·펌웨어 상태 표시 |
| `GlassesCamera.java` | 연결된 안경이 AG66(EyeVue)이면 AI 셔터 `AB 55 00 03 22 31 53` 전송 → AA15 알림을 `EyevuePhotoAssembler` 로 조립 → JPEG 검증. 기존 HeyCyan(W630T) 경로도 그대로 유지 |

#### 스캔 대상 (설정 → **[AG66 안경 찾기]**)
- **이름**: `AG66`, `EYEVUE`, `FUNSEEK` (대소문자 무시, 이름에 포함되면 강한 단서 — 첫 한 대 자동 등록)
- **EyeVue 모델 접두사**: `S3`, `E900`, `AG19`, `AG66`, `CY02`, `Q1 `, `S100` — 목록에만 올리고 자동 선택하지 않음
- **서비스 UUID**: BLE 광고의 서비스 목록에 `0000aa12-0000-1000-8000-00805f9b34fb`(AA12)가 있으면 이름과 무관하게 안경으로 인식
- 기존 HeyCyan 계열 안경(de5bf728)도 연결되면 그대로 동작 (설정 버튼·안내 문구는 AG66 기준으로 바뀜)

#### 연결·사진 흐름 (EYEVUE, CyanBridge `EyevueManager` / `capturePhotoForAi` 이식)
1. 연결 → 서비스 검색 → AA12 확인 → AA13/AA14/AA15 확보 → AA14·AA15 알림 켜기 → MTU 517 요청 → LE 2M PHY
2. 벤더 앱과 같은 시작 조회: 고객코드(100) · 배터리(23) · 용량(22) · 음성비서 상태(113) · 장치정보(85). AI 호출어가 꺼져 있으면 켜도록 설정(114)
3. **[📸 찍어서 물어보기]** 또는 음성 명령 "지금 보는 거 찍어서 알려줘" → MTU < 511 이면 재요청, 연결 간격 HIGH → 조립기 준비 → AI 셔터 `22 31` 전송 → AA15 로 오는 0x97/0x98/0x99 프레임을 조립 → JPEG(FF D8…FF D9) 검증 → Live 세션(Gemini)에 사진 전달

#### 이번에 이식하지 않은 범위 (연결·사진과 무관)
- JieLi RCSP(AE00) 펌웨어 버전 읽기·펌웨어 업데이트
- Wi-Fi Direct 라이브 영상 스트리밍, 미디어 싱크(대용량 파일 전송)

#### 실기기 미검증 사항
코드는 CyanBridge 구현과 단위 테스트로 검증했지만, **실제 AG66 안경에서의 동작은 아직 확인하지 못했습니다.** 첫 테스트 때 확인할 점:
- 실제 AG66 광고 이름과 AA12 서비스 UUID 광고 여부
- MTU 517 교환(사진 조각 508바이트가 들어가도록 511 이상), LE 2M PHY·HIGH 연결 간격 수락 여부
- AA14·AA15 알림 순차 구독 후 사진 조각 전송 속도/누락 여부(조립기가 누락 표시·시간 초과 처리)
- 안경 오디오(블루투스 통화 HFP) 페어링: 기존처럼 설정 → [블루투스 페어링] 으로 클래식 페어링 필요
- AA15 조각 크기(496바이트 가정)와 실제 펌웨어 동작

## 설치

1. 폰에서 위 다운로드 링크로 `ag66-live-v0.1.0.apk` 를 받습니다.
2. "출처를 알 수 없는 앱 허용"을 한 번 켜고 설치합니다.
3. 기존 **에어 보이스 AI**는 그대로 두어도 됩니다(패키지가 달라 각각 설치됩니다).
4. 앱을 열면 도움말이 나옵니다. [설정] → Gemini API 키 입력 → [AG66 안경 찾기] → 안경 선택 → [블루투스 페어링] → [저장].
5. 메인 화면 [📸 찍어서 물어보기] 또는 대화 중 "지금 보는 거 찍어서 알려줘" 로 안경 카메라를 시험합니다.

## 빌드 · 검증 (2026-12-18)

```
export JAVA_HOME=/workspace/tools/jdk-17.0.21.1+2
export GRADLE_USER_HOME=/workspace/tools/gradle-home
export ANDROID_HOME=/workspace/android-sdk
export ROBOLECTRIC_DEPS=/workspace/tools/robolectric-deps
/workspace/tools/gradle-8.7/bin/gradle --offline --no-daemon --max-workers=1 \
    clean :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

- `assembleDebug` 성공 → `app/build/outputs/apk/debug/app-debug.apk` (66,995,009바이트)
- `testDebugUnitTest` **137/137 통과**
  - 신규 EYEVUE 테스트 25개: `EyevueProtocolTest`(9) · `EyevuePhotoAssemblerTest`(11) · `EyevueNamesTest`(5)
  - 기존 v0.7.9 코어 테스트 112개 그대로 통과
- `lintDebug` **오류 0건**, 경고 42건
- APK 확인(`aapt2 dump badging`): `package name='com.kangseongsig.ag66' versionCode='1' versionName='0.1.0'`, `application-label:'AG66 라이브'`
- 빌드 환경에서 Gradle 병렬 실행 시 테스트 스레드 생성 제한(OOM: unable to create native thread)이 간헐적으로 있어 `--max-workers=1` 로 실행했습니다.

## 라이선스 고지

AG66(EYEVUE·FUNSEEK) BLE 프로토콜 이식 부분은 CyanBridge 프로젝트의 **Apache License 2.0** 코드를 Java로 이식했습니다. 자세한 내용은 `NOTICE`, 전문은 `LICENSE-APACHE-2.0.txt` 를 참고하세요.
