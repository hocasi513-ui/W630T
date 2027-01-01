package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.app.Application;
import android.app.Dialog;
import android.app.Notification;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.net.Uri;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.AudioDeviceInfoBuilder;
import org.robolectric.shadows.ShadowActivity;
import org.robolectric.shadows.ShadowApplication;
import org.robolectric.shadows.ShadowAudioManager;
import org.robolectric.shadows.ShadowDialog;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * 1.0.7 — 📺 동영상 소리 실시간 번역(내부 오디오 캡처 + 동시통역 파이프라인) 시험.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class VideoSoundTranslateTest {

    private Application app;
    private ShadowApplication shadowApp;
    private ActivityController<MainActivity> mainController;
    private ActivityController<InterpreterActivity> interpController;
    private ServiceController<LiveSessionService> serviceController;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        shadowApp = Shadows.shadowOf(app);
        Prefs.setSeenGuide(app, true);
        Prefs.setApiKey(app, "test-key");
        Prefs.setPreset(app, 0);
        Prefs.setInterpSimultaneous(app, false);
        Prefs.setInterpLanguage(app, InterpLanguage.AUTO);
        Prefs.setInterpForceSpeaker(app, false);
        Prefs.setFullDuplex(app, false);
        Prefs.setWakeWord(app, false);
        Prefs.setPhoneCamera(app, false);
        Prefs.setGlasses(app, "", "");
        ApiModePrefs.setMode(app, ApiModePrefs.MODE_FREE);
        ApiModePrefs.setFreeApiKey(app, "");
        ApiModePrefs.setPaidApiKey(app, "");
        AppState.setVisible(false);
        LiveSessionService.exitKillsProcess = false;
        AppExit.finishAll();
        LiveSessionService.setPlaybackFlagsForTest(false, false);
        drainStartedActivities();
    }

    @After
    public void tearDown() {
        if (interpController != null) {
            try {
                interpController.pause().stop().destroy();
            } catch (Exception ignored) {
            }
            interpController = null;
        }
        if (mainController != null) {
            try {
                mainController.pause().stop().destroy();
            } catch (Exception ignored) {
            }
            mainController = null;
        }
        if (serviceController != null) {
            try {
                serviceController.destroy();
            } catch (Exception ignored) {
            }
            serviceController = null;
        }
    }

    private void drainStartedActivities() {
        while (shadowApp.getNextStartedActivity() != null) {
            // 남아 있는 인텐트를 비운다.
        }
    }

    // ---- 1. 지원 버전·캡처 정책(USAGE_MEDIA·GAME·UNKNOWN + excludeUid) ----

    @Test
    public void playbackCaptureRequiresAndroid10() {
        assertFalse("Android 9(API 28)는 지원하지 않는다", PlaybackCapture.isSupported(28));
        assertTrue("Android 10(API 29)부터 지원", PlaybackCapture.isSupported(29));
        assertTrue(PlaybackCapture.isSupported(34));
    }

    @Test
    public void captureMatchesOnlyOtherAppsPlaybackUsages() {
        assertTrue(PlaybackCapture.isMatchedUsage(AudioAttributes.USAGE_MEDIA));
        assertTrue(PlaybackCapture.isMatchedUsage(AudioAttributes.USAGE_GAME));
        assertTrue(PlaybackCapture.isMatchedUsage(AudioAttributes.USAGE_UNKNOWN));
        assertFalse("통화 소리는 받지 않는다", PlaybackCapture.isMatchedUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION));
        assertFalse("알림·알람·내비 안내는 받지 않는다",
                PlaybackCapture.isMatchedUsage(AudioAttributes.USAGE_NOTIFICATION)
                        || PlaybackCapture.isMatchedUsage(AudioAttributes.USAGE_ALARM)
                        || PlaybackCapture.isMatchedUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE));
        PlaybackCapture.ConfigSpec spec = PlaybackCapture.configSpec(12345);
        int[] usages = spec.usages();
        assertEquals("재생 소리 3종만", 3, usages.length);
        assertTrue(spec.matches(AudioAttributes.USAGE_MEDIA));
        assertTrue(spec.matches(AudioAttributes.USAGE_GAME));
        assertTrue(spec.matches(AudioAttributes.USAGE_UNKNOWN));
    }

    @Test
    public void captureConfigAlwaysExcludesOurOwnUid() {
        PlaybackCapture.ConfigSpec spec = PlaybackCapture.configSpec(10456);
        assertEquals("우리 앱 소리(번역 음성)는 excludeUid 로 뺀다", 10456, spec.excludeUid());
        assertEquals("다른 UID 는 제외하지 않는다", 10456, PlaybackCapture.configSpec(10456).excludeUid());
        assertFalse("VOICE_COMMUNICATION 은 매칭 용도가 아니다",
                PlaybackCapture.isMatchedUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION));
    }

    // ---- 2. PCM 변환·다운샘플링·모노 믹싱·무음 감지 ----

    private static byte[] pcm16(short... samples) {
        byte[] out = new byte[samples.length * 2];
        for (int i = 0; i < samples.length; i++) {
            out[i * 2] = (byte) (samples[i] & 0xFF);
            out[i * 2 + 1] = (byte) ((samples[i] >> 8) & 0xFF);
        }
        return out;
    }

    private static short at(byte[] pcm, int sampleIndex) {
        return (short) ((pcm[sampleIndex * 2] & 0xFF) | ((pcm[sampleIndex * 2 + 1] & 0xFF) << 8));
    }

    @Test
    public void rmsAndSilenceDetection() {
        assertEquals(0, PlaybackCapture.rms(pcm16((short) 0, (short) 0, (short) 0, (short) 0), 8));
        int rms = PlaybackCapture.rms(pcm16((short) 1000, (short) -1000, (short) 1000, (short) -1000), 8);
        assertEquals(1000, rms);
        assertTrue("0 은 무음", PlaybackCapture.isSilentRms(0));
        assertTrue("기준 미만은 무음", PlaybackCapture.isSilentRms(PlaybackCapture.RMS_SILENCE_THRESHOLD - 1));
        assertFalse("말소리 크기는 무음이 아니다", PlaybackCapture.isSilentRms(1000));
        assertEquals("16k 모노 1,280바이트는 40ms", 40, PlaybackCapture.chunkMillis(1280));
    }

    @Test
    public void silenceTrackerFlagsStuckAfterFiveSecondsAndRecovers() {
        PlaybackCapture.SilenceTracker tracker = new PlaybackCapture.SilenceTracker();
        // 125조각 × 40ms = 5,000ms
        for (int i = 0; i < 124; i++) {
            tracker.onChunk(0, 40);
        }
        assertFalse("4,960ms 까지는 아직 안내 전", tracker.isStuck());
        tracker.onChunk(0, 40);
        assertEquals(5000L, tracker.silentMs());
        assertTrue("5초 계속 무음이면 '앱 소리가 안 잡혀요'", tracker.isStuck());
        tracker.onChunk(800, 40);
        assertFalse("소리가 돌아오면 바로 풀린다", tracker.isStuck());
        assertEquals(0L, tracker.silentMs());
    }

    @Test
    public void stereoMixToMonoAveragesChannels() {
        byte[] stereo = pcm16((short) 100, (short) 300, (short) 200, (short) 400);
        byte[] mono = PlaybackCapture.mixToMono(stereo, stereo.length, 2);
        assertEquals("2프레임 = 4바이트", 4, mono.length);
        assertEquals(200, at(mono, 0));
        assertEquals(300, at(mono, 1));
    }

    @Test
    public void resample48kAnd32kAverageGroupsOfSamples() {
        // 48kHz 6프레임 → 16kHz 2프레임 (3개씩 평균)
        byte[] s48 = pcm16((short) 0, (short) 30, (short) 60, (short) 90, (short) 120, (short) 150);
        byte[] out48 = PlaybackCapture.resampleTo16k(s48, s48.length, 48000);
        assertEquals(4, out48.length);
        assertEquals(30, at(out48, 0));
        assertEquals(120, at(out48, 1));

        // 32kHz 4프레임 → 16kHz 2프레임 (2개씩 평균)
        byte[] s32 = pcm16((short) 10, (short) 20, (short) 100, (short) 200);
        byte[] out32 = PlaybackCapture.resampleTo16k(s32, s32.length, 32000);
        assertEquals(4, out32.length);
        assertEquals(15, at(out32, 0));
        assertEquals(150, at(out32, 1));
    }

    @Test
    public void resample44100Produces16kLength() {
        byte[] s441 = new byte[441 * 2];
        byte[] out = PlaybackCapture.resampleTo16k(s441, s441.length, 44100);
        assertEquals("44.1kHz 441프레임 → 16kHz 160프레임", 160 * 2, out.length);
    }

    @Test
    public void captureFormatStartsWith16kMonoAndFallsBackToStereo() {
        int[][] formats = PlaybackCaptureEngine.CAPTURE_FORMATS;
        assertEquals("첫 형식은 16kHz", PlaybackCapture.TARGET_SAMPLE_RATE, formats[0][0]);
        assertEquals("첫 형식은 모노", android.media.AudioFormat.CHANNEL_IN_MONO, formats[0][1]);
        assertEquals(1, formats[0][2]);
        assertTrue("기기가 16kHz 모노를 못 열면 48kHz 스테레오 폴백",
                formats.length >= 2 && formats[1][0] == 48000 && formats[1][2] == 2);
        assertTrue("그래도 안 되면 44.1kHz 스테레오 폴백",
                formats.length >= 3 && formats[2][0] == 44100 && formats[2][2] == 2);
    }

    @Test
    public void toMono16kHandlesStereo48kCapture() {
        // 48kHz 스테레오 30프레임 = 60샘플 = 120바이트 → 16kHz 모노 10프레임 = 20바이트
        short[] samples = new short[60];
        for (int i = 0; i < 60; i++) {
            samples[i] = 1000;
        }
        byte[] raw = pcm16(samples);
        byte[] out = PlaybackCapture.toMono16k(raw, raw.length, 48000, 2);
        assertEquals(20, out.length);
        for (int i = 0; i < out.length / 2; i++) {
            assertEquals(1000, at(out, i));
        }
        // 이미 16kHz 모노면 그대로 통과
        byte[] direct = pcm16((short) 500, (short) -500);
        byte[] same = PlaybackCapture.toMono16k(direct, direct.length, 16000, 1);
        assertEquals(4, same.length);
        assertEquals(500, at(same, 0));
        assertEquals(-500, at(same, 1));
    }

    // ---- 3. 동영상 소리 세션의 파이프라인 규칙(마이크 우회·출력 고정·도구 끔·프롬프트) ----

    @Test
    public void playbackSessionSkipsMicrophoneAndFixesOutputToEar() {
        assertFalse("동영상 소리 번역은 마이크를 열지 않는다", LiveSessionService.usesMicInput(true));
        assertTrue("일반 대화는 기존처럼 마이크를 연다", LiveSessionService.usesMicInput(false));

        assertEquals("1.0.9 — 재생 모드는 시스템 기본 미디어 출력(USAGE_MEDIA)으로",
                AudioEngine.OUTPUT_MEDIA,
                LiveSessionService.outputRouteFor(true, false, false, true));
        assertEquals("동시통역도 내 귀", AudioEngine.OUTPUT_COMM,
                LiveSessionService.outputRouteFor(false, true, false, false));
        assertEquals("폰 스피커 강제도 통화 경로", AudioEngine.OUTPUT_COMM,
                LiveSessionService.outputRouteFor(false, false, true, false));
        assertEquals("대면 통역 상대용은 기존처럼 미디어(폰 스피커)", AudioEngine.OUTPUT_MEDIA,
                LiveSessionService.outputRouteFor(false, false, false, true));
        assertEquals("대면 통역 내 귀는 통화 경로", AudioEngine.OUTPUT_COMM,
                LiveSessionService.outputRouteFor(false, false, false, false));
    }

    @Test
    public void playbackSessionKeepsCaptureStreamOpenAndToolsOff() {
        assertFalse("재생 모드는 에코 잠금으로 캡처를 멈추지 않는다",
                LiveSessionService.uplinkMuteApplies(true));
        assertTrue("일반 대화는 기존 에코 잠금 유지", LiveSessionService.uplinkMuteApplies(false));
        assertFalse("동영상 소리로 모드·종료 도구가 불리지 않게 도구를 끈다",
                LiveSessionService.toolsForSession(true, true));
        assertFalse(LiveSessionService.toolsForSession(true, false));
        assertTrue("일반 모드는 설정대로", LiveSessionService.toolsForSession(false, true));
        assertFalse(LiveSessionService.toolsForSession(false, false));
    }

    @Test
    public void playbackPromptIncludesVideoRulesAndSimultaneousPipeline() {
        Prefs.setInterpLanguage(app, InterpLanguage.AUTO);
        String prompt = LiveSessionService.playbackPrompt(app);
        assertTrue("동영상 소리 통역기 규칙: " + prompt, prompt.contains("동영상 소리 통역기"));
        assertTrue(prompt.contains("유튜브·모르페"));
        assertTrue("배경음악·효과음은 통역하지 않는다", prompt.contains("배경음악·효과음·박자는 통역하지 말고"));
        assertTrue("노래 가사 규칙", prompt.contains("노래 가사는 따라 부르지 말고"));
        assertTrue("동시통역 파이프라인 재사용(짧은 절 단위 즉시 통역)", prompt.contains("2~4단어"));
        assertTrue("오직 한국어 번역 음성만", prompt.contains("오직 한국어 번역 음성만 출력한다"));
        assertTrue("1.0.9 — 화제·단어가 바뀌어도 번역을 멈추지 않는다",
                prompt.contains("화제·단어·장면이 바뀌어도 번역을 멈추지 말고"));
        assertTrue("1.0.9 — 새 외국어 대사는 처음부터 다시 이어서 통역",
                prompt.contains("새로 들리는 외국어 대사는 처음부터 다시 이어서 한국어로 통역한다"));
        assertTrue("1.0.9 — 잠깐 조용했다가 다시 들려도 이어 간다",
                prompt.contains("바로 다시 통역을 이어 간다"));
        assertTrue("외국어는 무조건 한국어로", prompt.contains("한국어가 아닌 모든 외국어"));
        assertFalse("대면 양방향 규칙이 섞이면 안 된다", prompt.contains("한국어가 들리면 상대의 언어"));

        assertEquals("재생 모드의 세션 프롬프트는 재생 프롬프트", prompt,
                LiveSessionService.sessionPrompt(app, true, 0));
    }

    @Test
    public void sessionPromptKeepsExistingModes() {
        Prefs.setInterpSimultaneous(app, true);
        assertEquals("동시통역 켜짐 → 동시통역 프롬프트",
                LiveSessionService.simultaneousPrompt(app),
                LiveSessionService.sessionPrompt(app, false, 1));
        Prefs.setInterpSimultaneous(app, false);
        assertEquals("대면 통역 → 기존 대면 프롬프트",
                LiveSessionService.interpreterPrompt(app),
                LiveSessionService.sessionPrompt(app, false, 1));
        assertEquals(app.getString(R.string.preset_prompt_drive),
                LiveSessionService.sessionPrompt(app, false, 2));
        assertEquals(Prefs.systemPrompt(app),
                LiveSessionService.sessionPrompt(app, false, 0));
    }

    // ---- 4. 포그라운드 서비스 형식 안전 분리 + 매니페스트 ----

    @Test
    public void normalSessionNeverPassesMediaProjectionServiceType() {
        int normal = LiveSessionService.foregroundServiceType(false, true);
        assertEquals("평소 대화는 microphone 형식만(토큰 없이 mediaProjection 을 넘기면 14+ 에서 SecurityException)",
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE, normal);
        assertFalse("mediaProjection 비트가 붙지 않는다",
                (normal & android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION) != 0);
        assertEquals("동영상 소리 번역만 mediaProjection 형식",
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION,
                LiveSessionService.foregroundServiceType(true, true));
        assertEquals("API 29 미만은 형식 0", 0, LiveSessionService.foregroundServiceType(false, false));
        assertEquals(0, LiveSessionService.foregroundServiceType(true, false));
    }

    @Test
    public void manifestDeclaresMediaProjectionForegroundTypeAndPermission() throws Exception {
        File manifest = new File("src/main/AndroidManifest.xml");
        if (!manifest.exists()) {
            manifest = new File("app/src/main/AndroidManifest.xml");
        }
        assertTrue(manifest.exists());
        String xml = new String(Files.readAllBytes(manifest.toPath()), StandardCharsets.UTF_8);
        assertTrue("FOREGROUND_SERVICE_MEDIA_PROJECTION 권한", xml.contains("FOREGROUND_SERVICE_MEDIA_PROJECTION"));
        assertTrue("LiveSessionService 가 microphone|mediaProjection 형식을 선언",
                xml.contains("foregroundServiceType=\"microphone|mediaProjection\""));
        assertTrue("동영상 소리 캡처에 RECORD_AUDIO 권한이 필요하다",
                xml.contains("android.permission.RECORD_AUDIO"));
    }

    // ---- 5. 알림 [■ 번역 중지] 액션 ----

    @Test
    public void playbackNotificationHasOneTapStopAction() {
        serviceController = Robolectric.buildService(LiveSessionService.class).create();
        LiveSessionService service = serviceController.get();

        Notification notification = service.playbackNotification("유튜브·모르페 소리를 한국어로 통역합니다");
        assertEquals("📺 동영상 소리 번역 중",
                String.valueOf(notification.extras.getCharSequence(Notification.EXTRA_TITLE)));
        assertNotNull("알림 액션", notification.actions);
        assertEquals("actions = [■ 번역 중지] + [🛑 완전 종료]", 2, notification.actions.length);
        assertEquals("■ 번역 중지", String.valueOf(notification.actions[0].title));
        Intent stop = Shadows.shadowOf((android.app.PendingIntent) notification.actions[0].actionIntent)
                .getSavedIntent();
        assertEquals("액션은 ACTION_STOP", LiveSessionService.ACTION_STOP, stop.getAction());
        assertEquals(LiveSessionService.class.getName(), stop.getComponent().getClassName());
    }

    @Test
    public void normalLiveNotificationKeepsExistingStopLabel() {
        serviceController = Robolectric.buildService(LiveSessionService.class).create();
        LiveSessionService service = serviceController.get();
        Notification notification = service.liveNotification("대화 중");
        assertEquals("에어 보이스 AI 대화",
                String.valueOf(notification.extras.getCharSequence(Notification.EXTRA_TITLE)));
        assertNotNull(notification.actions);
        assertEquals("중지", String.valueOf(notification.actions[0].title));
    }

    @Test
    public void startPlaybackWithCanceledConsentDoesNotCrashAndReportsError() {
        serviceController = Robolectric.buildService(LiveSessionService.class).create();
        LiveSessionService service = serviceController.get();
        service.startPlaybackSession(Activity.RESULT_CANCELED, null);
        assertFalse("권한이 취소되면 재생 모드로 들어가지 않는다", LiveSessionService.isPlaybackMode());
    }

    // ---- 6. 화면 진입점·안내 문구 ----

    @Test
    public void guideStringsExplainSupportedAndDrmBlockedApps() {
        String guide = app.getString(R.string.playback_guide_message);
        assertTrue("유튜브·모르페 지원 안내: " + guide, guide.contains("유튜브") && guide.contains("모르페"));
        assertTrue("넷플릭스 등 DRM 앱 무음 차단 안내", guide.contains("넷플릭스") && guide.contains("DRM")
                && guide.contains("무음"));
        assertTrue("알림창 [■ 번역 중지] 안내", guide.contains("번역 중지"));
        assertTrue("Android 10 이상 안내", guide.contains("Android 10"));
        assertTrue("볼륨 안내", guide.contains("볼륨"));
        String warning = app.getString(R.string.playback_silent_warning);
        assertTrue("무음 감지 문구: " + warning,
                warning.contains("앱 소리가 안 잡혀요") && warning.contains("DRM"));
    }

    @Test
    public void mainScreenHasVideoTranslateButtonAndGuideDialog() {
        grantAll();
        mainController = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = mainController.get();
        drainStartedActivities();

        Button button = activity.findViewById(R.id.videoTranslateButton);
        TextView status = activity.findViewById(R.id.playbackStatusText);
        assertNotNull("메인 화면에 📺 동영상 소리 번역 버튼", button);
        assertTrue(String.valueOf(button.getText()).contains("📺 동영상 소리 번역"));
        assertNotNull(status);
        assertEquals("꺼져 있을 때 상태 줄은 숨김", View.GONE, status.getVisibility());
        assertNotNull("기존 🎧 이어폰 동시통역 버튼과 따로 있다", activity.findViewById(R.id.simulButton));

        button.performClick();
        Dialog dialog = ShadowDialog.getLatestDialog();
        assertNotNull("누르면 안내 창이 뜬다", dialog);
        assertTrue(dialog instanceof AlertDialog);
        AlertDialog alert = (AlertDialog) dialog;
        TextView message = alert.findViewById(android.R.id.message);
        assertNotNull(message);
        String text = String.valueOf(message.getText());
        assertTrue("유튜브·모르페 안내: " + text, text.contains("유튜브") && text.contains("모르페"));
        assertTrue("DRM 앱 차단 안내", text.contains("넷플릭스") && text.contains("DRM"));
        assertEquals(app.getString(R.string.playback_guide_ok),
                alert.getButton(DialogInterface.BUTTON_POSITIVE).getText().toString());

        alert.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        ShadowActivity.IntentForResult started =
                Shadows.shadowOf(activity).peekNextStartedActivityForResult();
        assertNotNull("허용 후 시스템 MediaProjection 동의 창을 띄운다", started);
        assertNotNull(started.intent);
    }

    @Test
    public void mainScreenGuidesStoppingWhenPlaybackIsOn() {
        grantAll();
        LiveSessionService.setPlaybackFlagsForTest(true, true);
        mainController = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = mainController.get();
        Shadows.shadowOf(activity).clearStartedServices();

        activity.renderPlaybackState(true, true,
                app.getString(R.string.playback_silent_warning));
        Button button = activity.findViewById(R.id.videoTranslateButton);
        TextView status = activity.findViewById(R.id.playbackStatusText);
        assertTrue("켜짐 표시", String.valueOf(button.getText()).contains("켜짐"));
        assertEquals(View.VISIBLE, status.getVisibility());
        assertTrue("무음 경고 문구", String.valueOf(status.getText()).contains("앱 소리가 안 잡혀요"));

        button.performClick();
        Intent stop = Shadows.shadowOf(activity).getNextStartedService();
        assertNotNull("켜져 있으면 누를 때 중지 명령을 보낸다", stop);
        assertEquals(LiveSessionService.ACTION_STOP, stop.getAction());
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        assertEquals(View.GONE, status.getVisibility());
        LiveSessionService.setPlaybackFlagsForTest(false, false);
    }

    @Test
    public void interpreterScreenHasVideoTranslateEntryAndGuide() {
        grantAll();
        Prefs.setPreset(app, 1);
        interpController = Robolectric.buildActivity(InterpreterActivity.class).setup();
        InterpreterActivity activity = interpController.get();

        Button button = activity.findViewById(R.id.videoTranslateButton);
        assertNotNull("통역 화면에 📺 동영상 소리 번역 버튼", button);
        assertTrue(String.valueOf(button.getText()).contains("📺 동영상 소리 번역"));
        assertNotNull(activity.findViewById(R.id.playbackStatusText));

        button.performClick();
        Dialog dialog = ShadowDialog.getLatestDialog();
        assertNotNull(dialog);
        assertTrue(dialog instanceof AlertDialog);
        AlertDialog alert = (AlertDialog) dialog;
        alert.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        ShadowActivity.IntentForResult started =
                Shadows.shadowOf(activity).peekNextStartedActivityForResult();
        assertNotNull("화면 공유 동의 창을 띄운다", started);
    }

    @Test
    public void startIntentCarriesProjectionConsentToService() {
        Intent data = new Intent().setData(Uri.parse("content://projection/token"));
        Intent intent = VideoTranslateUi.buildStartIntent(app, Activity.RESULT_OK, data);
        assertEquals(LiveSessionService.class.getName(), intent.getComponent().getClassName());
        assertEquals(LiveSessionService.ACTION_START_PLAYBACK, intent.getAction());
        assertEquals(Activity.RESULT_OK,
                intent.getIntExtra(LiveSessionService.EXTRA_PROJECTION_RESULT_CODE, 0));
        assertNotNull(intent.getParcelableExtra(LiveSessionService.EXTRA_PROJECTION_DATA));
    }

    private void grantAll() {
        shadowApp.grantPermissions(
                android.Manifest.permission.RECORD_AUDIO,
                android.Manifest.permission.POST_NOTIFICATIONS,
                android.Manifest.permission.BLUETOOTH_CONNECT,
                android.Manifest.permission.BLUETOOTH_SCAN,
                android.Manifest.permission.NEARBY_WIFI_DEVICES);
    }

    // ---- 7. 1.0.8 — startForeground 를 getMediaProjection 보다 먼저(Android 14+ 필수 순서), 실패해도 계약 준수 ----

    private static String playbackSessionSource() throws Exception {
        File source = new File("src/main/java/com/kangseongsig/w630t/LiveSessionService.java");
        if (!source.exists()) {
            source = new File("app/src/main/java/com/kangseongsig/w630t/LiveSessionService.java");
        }
        assertTrue(source.exists());
        String text = new String(Files.readAllBytes(source.toPath()), StandardCharsets.UTF_8);
        int start = text.indexOf("void startPlaybackSession(");
        assertTrue("startPlaybackSession 메서드를 찾는다", start >= 0);
        int end = text.indexOf("private boolean startPlaybackForeground()", start);
        assertTrue(end > start);
        return text.substring(start, end);
    }

    @Test
    public void playbackStartCallsStartForegroundBeforeGetMediaProjection() throws Exception {
        String body = playbackSessionSource();
        int foreground = body.indexOf("startPlaybackForeground()");
        int projection = body.indexOf("manager.getMediaProjection(");
        assertTrue("startPlaybackForeground() 호출", foreground >= 0);
        assertTrue("manager.getMediaProjection() 호출", projection >= 0);
        assertTrue("Android 14+ 필수 순서: startForeground(mediaProjection) 가 getMediaProjection 보다 먼저여야 한다"
                + " (foreground=" + foreground + ", projection=" + projection + ")", foreground < projection);
        int callback = body.indexOf("projection.registerCallback(");
        assertTrue("MediaProjection.Callback 등록", callback > projection);
        int captureStart = body.indexOf("capture.start()");
        assertTrue("캡처 시작 전에 콜백을 등록한다", callback < captureStart);
    }

    @Test
    public void validConsentStartsPlaybackForegroundBeforeProjectionAndFailsSafely() {
        ApiModePrefs.setMode(app, ApiModePrefs.MODE_FREE);
        ApiModePrefs.setFreeApiKey(app, "test-free-key");
        serviceController = Robolectric.buildService(LiveSessionService.class).create();
        LiveSessionService service = serviceController.get();
        org.robolectric.shadows.ShadowService shadow = Shadows.shadowOf(service);
        Intent data = new Intent().setData(Uri.parse("content://projection/token"));
        service.startPlaybackSession(Activity.RESULT_OK, data);

        // Robolectric 에는 MediaProjection 서비스가 없어 getMediaProjection 이 실패한다.
        // 그런데도 startForeground() 가 먼저 불렸다는 증거: 실패 뒤에도 마지막 포그라운드 알림 id 가 남는다
        // (getMediaProjection 을 먼저 불렀다면 예외로 startForeground 를 못 부르므로 id 가 0 이다).
        assertTrue("getMediaProjection 보다 먼저 startForeground() 를 부른다",
                shadow.getLastForegroundNotificationId() > 0);
        assertFalse("playbackMode 로 남지 않는다", LiveSessionService.isPlaybackMode());
        assertTrue("실패 시 스스로 서비스를 멈춘다", shadow.isStoppedBySelf());
        assertTrue("실패 시 포그라운드도 내린다", shadow.isForegroundStopped());
        LiveSessionService.setPlaybackFlagsForTest(false, false);
    }

    @Test
    public void earlyReturnFromCanceledConsentStillCallsStartForegroundOnce() {
        grantAll();
        ApiModePrefs.setMode(app, ApiModePrefs.MODE_FREE);
        ApiModePrefs.setFreeApiKey(app, "test-free-key");
        serviceController = Robolectric.buildService(LiveSessionService.class).create();
        LiveSessionService service = serviceController.get();
        org.robolectric.shadows.ShadowService shadow = Shadows.shadowOf(service);
        service.startPlaybackSession(Activity.RESULT_CANCELED, null);

        assertFalse(LiveSessionService.isPlaybackMode());
        assertTrue("startForegroundService() 계약: 실패 경로라도 startForeground() 를 한 번은 부른다",
                shadow.getLastForegroundNotificationId() > 0);
        assertTrue("곧바로 스스로 서비스를 내린다", shadow.isStoppedBySelf());
        assertTrue("곧바로 포그라운드도 내린다", shadow.isForegroundStopped());
    }

    @Test
    public void earlyReturnWithoutApiKeyStillCallsStartForegroundOnce() {
        grantAll();
        Prefs.setApiKey(app, "");
        ApiModePrefs.setMode(app, ApiModePrefs.MODE_FREE);
        ApiModePrefs.setFreeApiKey(app, "");
        ApiModePrefs.setPaidApiKey(app, "");
        serviceController = Robolectric.buildService(LiveSessionService.class).create();
        LiveSessionService service = serviceController.get();
        org.robolectric.shadows.ShadowService shadow = Shadows.shadowOf(service);
        Intent data = new Intent().setData(Uri.parse("content://projection/token"));
        service.startPlaybackSession(Activity.RESULT_OK, data);

        assertFalse(LiveSessionService.isPlaybackMode());
        assertTrue("API 키가 없어 조기 리턴해도 startForeground() 는 한 번 부른다",
                shadow.getLastForegroundNotificationId() > 0);
        assertTrue("곧바로 서비스를 내린다", shadow.isStoppedBySelf());
        assertTrue("곧바로 포그라운드도 내린다", shadow.isForegroundStopped());
    }

    @Test
    public void startServiceRefusesWhenPreconditionsFail() {
        grantAll();
        Shadows.shadowOf(app).clearStartedServices();
        Intent data = new Intent().setData(Uri.parse("content://projection/token"));

        assertFalse("동의 취소면 서비스를 부르지 않는다",
                VideoTranslateUi.startService(app, Activity.RESULT_CANCELED, null));
        assertFalse("동의 데이터가 없으면 부르지 않는다",
                VideoTranslateUi.startService(app, Activity.RESULT_OK, null));
        assertNull("사전 조건이 안 맞으면 서비스를 아예 부르지 않는다",
                Shadows.shadowOf(app).getNextStartedService());

        Prefs.setApiKey(app, "");
        assertFalse("API 키가 없으면 부르지 않는다",
                VideoTranslateUi.startService(app, Activity.RESULT_OK, data));
        assertNull(Shadows.shadowOf(app).getNextStartedService());

        Prefs.setApiKey(app, "test-key");
        shadowApp.denyPermissions(android.Manifest.permission.RECORD_AUDIO);
        assertFalse("RECORD_AUDIO 없이는 내부 오디오 캡처를 열 수 없으니 부르지 않는다",
                VideoTranslateUi.startService(app, Activity.RESULT_OK, data));
        assertNull(Shadows.shadowOf(app).getNextStartedService());

        grantAll();
        assertTrue("조건이 맞으면 startForegroundService 로 부른다",
                VideoTranslateUi.startService(app, Activity.RESULT_OK, data));
        Intent started = Shadows.shadowOf(app).getNextStartedService();
        assertNotNull(started);
        assertEquals(LiveSessionService.ACTION_START_PLAYBACK, started.getAction());
    }

    @Test
    public void errorDetailKeepsMessageShortAndSingleLine() {
        assertEquals("", LiveSessionService.shortErrorDetail(null));
        assertEquals("SecurityException",
                LiveSessionService.shortErrorDetail(new SecurityException()));
        String longMessage = new String(new char[200]).replace('\0', 'x');
        String detail = LiveSessionService.shortErrorDetail(new RuntimeException(longMessage));
        assertTrue(detail.length() <= 91);
        assertTrue(detail.endsWith("…"));
        assertEquals("line1 line2",
                LiveSessionService.shortErrorDetail(new RuntimeException(" line1\nline2 ")));
    }
    // ---- 8. 1.0.9 — 이어폰 동영상 번역: 시스템 기본 미디어 출력 · 캡처 재시도/진단 · 번역 멈춤 방지 ----

    private ShadowAudioManager shadowAudio() {
        return Shadows.shadowOf((AudioManager) app.getSystemService(Context.AUDIO_SERVICE));
    }

    private void addOutputDevice(int type) {
        shadowAudio().addOutputDevice(AudioDeviceInfoBuilder.newBuilder().setType(type).build(), true);
    }

    @Test
    public void playbackOutputUsesSystemMediaUsageAndNeverVoiceCommunication() {
        assertEquals("동영상 번역은 통화 usage 를 절대 쓰지 않는다",
                AudioAttributes.USAGE_MEDIA, AudioEngine.outputUsageFor(true, true));
        assertEquals(AudioAttributes.USAGE_MEDIA, AudioEngine.outputUsageFor(true, false));
        assertEquals("일반 대화 comm 트랙은 기존처럼 VOICE_COMMUNICATION",
                AudioAttributes.USAGE_VOICE_COMMUNICATION, AudioEngine.outputUsageFor(false, true));
        assertEquals(AudioAttributes.USAGE_MEDIA, AudioEngine.outputUsageFor(false, false));
    }

    @Test
    public void playbackOutputTargetIsAlwaysSystemDefaultMedia() {
        assertEquals("이어폰이 있어도 preferred device 를 강제하지 않는다(시스템 기본 미디어 출력)",
                AudioEngine.PREFER_DEFAULT,
                AudioEngine.outputTargetFor(true, true, false, false, true, false));
        assertEquals("폰 스피커 강제·유선·안경 조합이어도 시스템 기본 미디어 출력",
                AudioEngine.PREFER_DEFAULT,
                AudioEngine.outputTargetFor(true, true, true, true, true, true));
        assertEquals("동영상 모드가 아니면 media 트랙은 폰 스피커 고정 그대로",
                AudioEngine.PREFER_SPEAKER,
                AudioEngine.outputTargetFor(false, false, false, false, true, false));
        assertEquals("일반 대화 comm 트랙 정책은 그대로 블루투스 이어폰",
                AudioEngine.PREFER_BLUETOOTH,
                AudioEngine.outputTargetFor(false, true, false, false, true, false));
    }

    @Test
    public void startOutputOnlyOpensSingleSystemMediaTrackWithEarbuds() {
        addOutputDevice(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER);
        addOutputDevice(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP);
        AudioEngine engine = new AudioEngine(app);
        try {
            assertTrue("동영상 번역 출력 트랙이 열려야 한다", engine.startOutputOnly());
            assertTrue(engine.isOutputOnlyMediaMode());
            assertFalse("마이크는 열지 않는다", engine.hasInput());
            assertFalse("통화(USAGE_VOICE_COMMUNICATION) 트랙을 만들지 않는다", engine.hasCommTrack());
            assertEquals("이어폰이 있어도 preferred device 는 시스템 기본(미디어)",
                    AudioEngine.PREFER_DEFAULT, engine.mediaTrackTarget());
            assertTrue("이어폰 연결 상태는 경로 문구에 그대로 쓰인다", engine.isBluetoothOutputActive());
            assertEquals(AudioEngine.OUTPUT_MEDIA, engine.outputRoute());
            engine.setOutputRoute(AudioEngine.OUTPUT_COMM);
            assertEquals("재생 모드에서는 통화 경로로 바꿀 수 없다",
                    AudioEngine.OUTPUT_MEDIA, engine.outputRoute());
        } finally {
            engine.stop();
        }
        assertFalse("stop() 뒤에는 동영상 전용 모드가 풀린다", engine.isOutputOnlyMediaMode());
    }

    @Test
    public void startOutputOnlyResetsLeftoverCommunicationModeToNormal() {
        AudioManager manager = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
        assertTrue(AudioEngine.canResetToNormalMode(AudioManager.MODE_IN_COMMUNICATION));
        assertTrue(AudioEngine.canResetToNormalMode(AudioManager.MODE_NORMAL));
        assertFalse("진짜 통화 중에는 건드리지 않는다", AudioEngine.canResetToNormalMode(AudioManager.MODE_IN_CALL));
        assertFalse(AudioEngine.canResetToNormalMode(AudioManager.MODE_RINGTONE));

        manager.setMode(AudioManager.MODE_IN_COMMUNICATION);
        AudioEngine engine = new AudioEngine(app);
        try {
            assertTrue(engine.startOutputOnly());
            assertEquals("동영상 번역 진입 시 MODE_NORMAL 로 풀어 미디어 채널을 확보한다",
                    AudioManager.MODE_NORMAL, manager.getMode());
        } finally {
            engine.stop();
        }
    }

    @Test
    public void normalStartKeepsCommunicationTrackAndSpeakerCounterpart() {
        addOutputDevice(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER);
        addOutputDevice(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP);
        AudioEngine engine = new AudioEngine(app);
        try {
            assertTrue(engine.start(null, false, false));
            assertFalse(engine.isOutputOnlyMediaMode());
            assertTrue("일반 대화는 기존처럼 통화 트랙을 연다", engine.hasCommTrack());
            assertEquals("일반 대화 comm 트랙은 블루투스 이어폰으로 그대로",
                    AudioEngine.PREFER_BLUETOOTH, engine.commTrackTarget());
            assertEquals("통역 상대방 트랙은 폰 스피커 고정 그대로",
                    AudioEngine.PREFER_SPEAKER, engine.counterpartTrackTarget());
            assertEquals("동영상 모드가 아니면 media 트랙은 폰 스피커 고정 그대로",
                    AudioEngine.PREFER_SPEAKER, engine.mediaTrackTarget());
        } finally {
            engine.stop();
        }
    }

    @Test
    public void playbackRouteStringsSayMediaMix() {
        assertTrue(app.getString(R.string.playback_route_earphones).contains("이어폰"));
        assertTrue(app.getString(R.string.playback_route_earphones).contains("미디어 혼합"));
        assertTrue(app.getString(R.string.playback_route_speaker).contains("폰 스피커"));
        assertTrue(app.getString(R.string.playback_route_speaker).contains("미디어 혼합"));
        assertTrue(app.getString(R.string.playback_route_glasses).contains("미디어 혼합"));
    }

    // ---- 8-1. 1.0.9 — AudioPlaybackCapture 무음 시 형식 재시도 + 진단 표시 ----

    @Test
    public void peakDetectsAllZeroChunksForFormatRetry() {
        assertEquals(0, PlaybackCapture.peak(pcm16((short) 0, (short) 0, (short) 0), 6));
        assertEquals(1500, PlaybackCapture.peak(pcm16((short) -1500, (short) 20), 4));
        assertEquals("약 3초(40ms × 75) 동안 완전 0 이면 재시도 기준", 75, PlaybackCapture.ZERO_RETRY_CHUNKS);
        assertEquals("40ms × 75 = 3,000ms", 3000,
                PlaybackCapture.ZERO_RETRY_CHUNKS * PlaybackCapture.chunkMillis(1280));
        assertEquals(1, PlaybackCapture.nextCaptureFormat(0, 3));
        assertEquals(2, PlaybackCapture.nextCaptureFormat(1, 3));
        assertEquals("마지막 형식 다음엔 없다", -1, PlaybackCapture.nextCaptureFormat(2, 3));
        assertFalse("아직 3초 전에는 형식을 바꾸지 않는다",
                PlaybackCapture.shouldRetryCaptureFormat(74, 0, 3));
        assertTrue("3초 동안 0 이면 48kHz 스테레오로 재시도",
                PlaybackCapture.shouldRetryCaptureFormat(75, 0, 3));
        assertTrue("48kHz 에서도 0 이면 44.1kHz 스테레오로 한 번 더",
                PlaybackCapture.shouldRetryCaptureFormat(75, 1, 3));
        assertFalse("이미 마지막 형식이면 더 시도하지 않는다",
                PlaybackCapture.shouldRetryCaptureFormat(75, 2, 3));
    }

    @Test
    public void diagTagShowsCaptureFormatPeakAndAudioMode() {
        assertEquals("[캡처 48kHz/2ch · peak 0 · normal]",
                PlaybackCapture.diagTag(48000, 2, 0, AudioManager.MODE_NORMAL));
        assertEquals("[캡처 16kHz/1ch · peak 1234 · normal]",
                PlaybackCapture.diagTag(16000, 1, 1234, AudioManager.MODE_NORMAL));
        String comm = PlaybackCapture.diagTag(44100, 2, 5, AudioManager.MODE_IN_COMMUNICATION);
        assertTrue("44.1kHz 표시: " + comm, comm.contains("44.1kHz/2ch"));
        assertTrue("통화 모드 표시: " + comm, comm.contains("통화모드"));
        assertTrue("peak 표시", comm.contains("peak 5"));
        assertEquals("동영상 번역 상태 문구 끝에 진단 표시를 붙인다",
                "앱 소리가 안 잡혀요 [캡처 16kHz/1ch · peak 0 · normal]",
                LiveSessionService.withDiag("앱 소리가 안 잡혀요", "[캡처 16kHz/1ch · peak 0 · normal]"));
        assertEquals("진단값이 없으면 원문 그대로", "번역 중", LiveSessionService.withDiag("번역 중", ""));
    }

    // ---- 8-2. 1.0.9 — 번역이 다른 단어로 넘어갈 때 멈추지 않게(연속 대사 VAD + 프롬프트 + 워치독) ----

    @Test
    public void playbackVadKeepsTranslationFromBeingInterrupted() throws Exception {
        GeminiLiveClient client = new GeminiLiveClient(
                "test-key", "gemini-3.8-live", "prompt", "", false, true, true, null);
        assertTrue(client.isLowLatencyVad());
        assertTrue(client.isPlaybackVad());
        JSONObject setup = new JSONObject(client.buildSetupForTest()).getJSONObject("setup");
        JSONObject realtime = setup.getJSONObject("realtimeInputConfig");
        assertEquals("새 대사가 들어와도 모델 번역을 끊지 않는다",
                "NO_INTERRUPTION", realtime.getString("activityHandling"));
        JSONObject detection = realtime.getJSONObject("automaticActivityDetection");
        assertEquals("END_SENSITIVITY_LOW", detection.getString("endOfSpeechSensitivity"));
        assertEquals(400, detection.getInt("silenceDurationMs"));
        assertEquals("START_SENSITIVITY_HIGH", detection.getString("startOfSpeechSensitivity"));
        assertEquals(100, detection.getInt("prefixPaddingMs"));

        // 기존 동시통역 VAD(250ms · END_SENSITIVITY_HIGH)와 기존 생성자는 그대로다.
        JSONObject simul = GeminiLiveClient.buildRealtimeInputConfig();
        assertFalse(simul.has("activityHandling"));
        assertEquals(250, simul.getJSONObject("automaticActivityDetection").getInt("silenceDurationMs"));
        assertEquals("END_SENSITIVITY_HIGH",
                simul.getJSONObject("automaticActivityDetection").getString("endOfSpeechSensitivity"));
        GeminiLiveClient plain = new GeminiLiveClient(
                "test-key", "gemini-3.8-live", "prompt", "", false, true, null);
        assertFalse("기존 저지연 VAD 클라이언트는 동영상 VAD 가 아니다", plain.isPlaybackVad());
        assertFalse(new JSONObject(plain.buildSetupForTest()).getJSONObject("setup")
                .getJSONObject("realtimeInputConfig").has("activityHandling"));
    }

    @Test
    public void playbackVadFallsBackActivityHandlingFirstThenVadThenTools() {
        assertEquals(GeminiLiveClient.SETUP_FALLBACK_DROP_ACTIVITY_HANDLING,
                GeminiLiveClient.setupFallbackAction(true, true, true));
        assertEquals(GeminiLiveClient.SETUP_FALLBACK_DROP_VAD,
                GeminiLiveClient.setupFallbackAction(true, false, true));
        assertEquals(GeminiLiveClient.SETUP_FALLBACK_DROP_TOOLS,
                GeminiLiveClient.setupFallbackAction(false, false, true));
        assertEquals(GeminiLiveClient.SETUP_FALLBACK_NONE,
                GeminiLiveClient.setupFallbackAction(false, false, false));
        assertEquals("기존 2인자 규칙도 그대로",
                GeminiLiveClient.SETUP_FALLBACK_DROP_VAD,
                GeminiLiveClient.setupFallbackAction(true, true));
    }

    @Test
    public void playbackWatchdogReconnectsOnlyWhenVideoAudioIsAliveButTranslationStops() {
        assertEquals(13000L, LiveSessionService.PLAYBACK_STALL_RECONNECT_MS);
        assertEquals(20000L, LiveSessionService.PLAYBACK_RECONNECT_COOLDOWN_MS);
        assertEquals(4, LiveSessionService.PLAYBACK_WATCHDOG_MAX_RECONNECTS);

        long now = 100_000L;
        long voice = now - 500L;      // 방금까지 유효한 동영상 소리
        long model = now - 14_000L;   // 14초째 번역 없음
        assertTrue("동영상 소리는 잡히는데 13초 넘게 번역이 없으면 재연결",
                LiveSessionService.playbackStalled(true, false, true, now, voice, model, 0L, 0));
        assertFalse("캡처가 무음(playbackSilentStuck)이면 재연결하지 않는다",
                LiveSessionService.playbackStalled(true, true, true, now, voice, model, 0L, 0));
        assertFalse("재생 모드가 아니면 해당 없다",
                LiveSessionService.playbackStalled(false, false, true, now, voice, model, 0L, 0));
        assertFalse("세션이 아직 준비되지 않았으면 기다린다",
                LiveSessionService.playbackStalled(true, false, false, now, voice, model, 0L, 0));
        assertFalse("동영상 소리가 최근에 없으면(무음·정지) 재연결하지 않는다",
                LiveSessionService.playbackStalled(true, false, true, now, now - 5000L, model, 0L, 0));
        assertFalse("번역이 12초 전에 왔으면 아직 기다린다",
                LiveSessionService.playbackStalled(true, false, true, now, voice, now - 12_000L, 0L, 0));
        assertFalse("쿨다운(20초) 안에는 다시 재연결하지 않는다",
                LiveSessionService.playbackStalled(true, false, true, now, voice, model, now - 10_000L, 1));
        assertTrue("쿨다운이 지나면 다시 재연결",
                LiveSessionService.playbackStalled(true, false, true, now, voice, model, now - 21_000L, 1));
        assertFalse("최대 횟수(4회)를 넘으면 멈춘다",
                LiveSessionService.playbackStalled(true, false, true, now, voice, model, 0L, 4));
    }
}
