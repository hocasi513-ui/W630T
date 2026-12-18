package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Notification;
import android.content.Context;
import android.content.Intent;
import android.media.AudioManager;
import android.widget.Button;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 0.7.1 — 다른 앱 마이크 양보 · 대화 시작 순서 · [🛑 앱 완전 종료] 검증.
 *
 * <p>실제 마이크·블루투스가 없는 테스트 환경이라 다음을 나눠서 확인한다.
 * <ul>
 *   <li>양보/재개 판단({@link AudioYieldGuard.Policy})과 상태 규칙(통화 모드·다른 앱 녹음)</li>
 *   <li>호출어 엔진 종료 순서(마이크 stop → 스레드 join → release)와 시간 초과 동작</li>
 *   <li>대화 시작 전 마이크 넘겨받기 순서와 재시도({@link SessionMicHandoff})</li>
 *   <li>[🛑 앱 완전 종료]: 화면 버튼 → 서비스 → 설정·마이크·오디오 정리와 화면 닫기</li>
 * </ul>
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class AudioYieldTest {

    private Context app;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        Prefs.setWakeWord(app, false);
        Prefs.setPhoneCamera(app, false);
        Prefs.setApiKey(app, "test-key");
        AppState.setVisible(false);
        // 테스트 JVM 을 죽이지 않는다(실제 앱에서는 프로세스까지 끝낸다).
        LiveSessionService.exitKillsProcess = false;
        AppExit.finishAll();
    }

    @After
    public void tearDown() {
        AppExit.finishAll();
        LiveSessionService.exitKillsProcess = true;
    }

    // ---- 1. 양보/재개 판단 ----

    @Test
    public void policyYieldsImmediatelyAndResumesAfterSettle() {
        AudioYieldGuard.Policy policy = new AudioYieldGuard.Policy(2000L);

        assertEquals(AudioYieldGuard.YIELD, policy.update(true, 0L));
        assertTrue(policy.isYielded());
        assertTrue(policy.isBusy());

        // 계속 쓰는 동안에는 다시 알리지 않는다.
        assertEquals(AudioYieldGuard.NONE, policy.update(true, 500L));
        assertEquals(AudioYieldGuard.NONE, policy.update(true, 5000L));

        // 끝난 직후에는 아직 재개하지 않는다(2초 안정화).
        assertEquals(AudioYieldGuard.NONE, policy.update(false, 6000L));
        assertEquals(AudioYieldGuard.NONE, policy.update(false, 7999L));
        assertEquals(AudioYieldGuard.RESUME, policy.update(false, 8000L));
        assertFalse(policy.isYielded());

        // 재개한 뒤에는 조용해도 다시 알리지 않는다.
        assertEquals(AudioYieldGuard.NONE, policy.update(false, 9000L));
    }

    @Test
    public void policyQuietTimerRestartsWhenOtherAppComesBack() {
        AudioYieldGuard.Policy policy = new AudioYieldGuard.Policy(2000L);
        assertEquals(AudioYieldGuard.YIELD, policy.update(true, 0L));
        assertEquals(AudioYieldGuard.NONE, policy.update(false, 1000L));  // 조용 시작
        assertEquals(AudioYieldGuard.NONE, policy.update(true, 2000L));   // 다시 사용 → 타이머 초기화
        assertEquals(AudioYieldGuard.NONE, policy.update(false, 3000L));
        assertEquals(AudioYieldGuard.NONE, policy.update(false, 4500L));
        assertEquals(AudioYieldGuard.RESUME, policy.update(false, 5000L));
    }

    @Test
    public void callModeAndRecorderRulesAreClear() {
        assertTrue(AudioYieldGuard.isCallMode(AudioManager.MODE_IN_CALL));
        assertTrue(AudioYieldGuard.isCallMode(AudioManager.MODE_IN_COMMUNICATION));
        assertTrue(AudioYieldGuard.isCallMode(AudioManager.MODE_RINGTONE));
        assertFalse(AudioYieldGuard.isCallMode(AudioManager.MODE_NORMAL));

        // 대화 중에는 우리가 직접 MODE_IN_COMMUNICATION 을 잡으므로 전화만 양보 사유다.
        assertTrue(AudioYieldGuard.isTelephonyMode(AudioManager.MODE_IN_CALL));
        assertTrue(AudioYieldGuard.isTelephonyMode(AudioManager.MODE_RINGTONE));
        assertFalse(AudioYieldGuard.isTelephonyMode(AudioManager.MODE_IN_COMMUNICATION));

        // 우리 패키지는 "다른 앱"이 아니다.
        assertFalse(AudioYieldGuard.hasOtherRecorder(
                Arrays.asList("com.kangseongsig.w630t"), "com.kangseongsig.w630t"));
        assertTrue(AudioYieldGuard.hasOtherRecorder(
                Arrays.asList("com.kangseongsig.w630t", "com.pickle.app"),
                "com.kangseongsig.w630t"));
        // 패키지를 모르는 녹음은 양보 사유로 보지 않는다(호출 대기가 계속 꺼지는 것을 막는다).
        assertFalse(AudioYieldGuard.hasOtherRecorder(Arrays.asList((String) null), "x"));
        assertFalse(AudioYieldGuard.hasOtherRecorder(new ArrayList<String>(), "x"));
        assertFalse(AudioYieldGuard.hasOtherRecorder(null, "x"));
        // 녹음 목록이 없으면 다른 앱도 없다.
        assertFalse(AudioYieldGuard.detectOtherRecording(null, "x"));
    }

    // ---- 2. 호출어 엔진 종료 순서 ----

    @Test
    public void wakeShutdownStopsRecordBeforeJoinAndReleasesAfter() throws Exception {
        final List<String> events = Collections.synchronizedList(new ArrayList<String>());
        final CountDownLatch stopped = new CountDownLatch(1);
        final AtomicBoolean running = new AtomicBoolean(true);

        WakeWordEngine.RecordHandle handle = new WakeWordEngine.RecordHandle() {
            @Override
            public void stopQuietly() {
                events.add("record-stop");
                stopped.countDown();
            }

            @Override
            public void releaseQuietly() {
                events.add("record-release");
            }
        };
        Thread worker = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    // 실제 AudioRecord.read() 처럼 stop() 이 올 때까지 막혀 있는 상황.
                    stopped.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                }
                events.add("worker-end");
            }
        });
        worker.start();

        boolean ended = WakeWordEngine.shutdown(running, worker, handle, null, 1500L);

        assertTrue("스레드가 끝나야 한다", ended);
        assertFalse(running.get());
        assertEquals(Arrays.asList("record-stop", "worker-end", "record-release"), events);
    }

    @Test
    public void wakeShutdownReleasesRecordEvenWhenWorkerIsStuck() throws Exception {
        final List<String> events = Collections.synchronizedList(new ArrayList<String>());
        final CountDownLatch release = new CountDownLatch(1);
        final AtomicBoolean running = new AtomicBoolean(true);

        WakeWordEngine.RecordHandle handle = new WakeWordEngine.RecordHandle() {
            @Override
            public void stopQuietly() {
                events.add("record-stop");
            }

            @Override
            public void releaseQuietly() {
                events.add("record-release");
            }
        };
        Thread worker = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                }
            }
        });
        worker.start();

        boolean ended = WakeWordEngine.shutdown(running, worker, handle, null, 100L);

        // 시간 안에 못 끝났다고 알려 주되(대화 시작 쪽이 재시도), 마이크는 반드시 놓는다.
        assertFalse(ended);
        assertEquals(Arrays.asList("record-stop", "record-release"), events);
        release.countDown();
        worker.join(2000L);
    }

    // ---- 3. 대화 시작 전 마이크 넘겨받기 ----

    @Test
    public void sessionHandoffStopsWakeBeforeOpeningMic() {
        final List<String> events = new ArrayList<>();
        SessionMicHandoff.Result result = SessionMicHandoff.run(
                new SessionMicHandoff.WakeStopper() {
                    @Override
                    public boolean stopAndWait() {
                        events.add("wake-stop");
                        return true;
                    }
                },
                new SessionMicHandoff.MicStarter() {
                    @Override
                    public boolean start() {
                        events.add("mic-start");
                        return true;
                    }
                },
                3, 0L);

        assertTrue(result.started);
        assertEquals(1, result.attempts);
        assertEquals(Arrays.asList("wake-stop", "mic-start"), events);
    }

    @Test
    public void sessionHandoffRetriesWhenMicIsBusy() {
        final int[] tries = {0};
        SessionMicHandoff.Result result = SessionMicHandoff.run(
                new SessionMicHandoff.WakeStopper() {
                    @Override
                    public boolean stopAndWait() {
                        return true;
                    }
                },
                new SessionMicHandoff.MicStarter() {
                    @Override
                    public boolean start() {
                        tries[0]++;
                        return tries[0] >= 3;   // 두 번 실패한 뒤 성공
                    }
                },
                3, 0L);

        assertTrue(result.started);
        assertEquals(3, result.attempts);
        assertEquals(3, tries[0]);
    }

    @Test
    public void sessionHandoffReportsFailureWithoutTouchingWakeState() {
        SessionMicHandoff.Result result = SessionMicHandoff.run(
                new SessionMicHandoff.WakeStopper() {
                    @Override
                    public boolean stopAndWait() {
                        return false;   // 마이크가 아직 잡혀 있었다
                    }
                },
                new SessionMicHandoff.MicStarter() {
                    @Override
                    public boolean start() {
                        return false;
                    }
                },
                2, 0L);

        assertFalse(result.started);
        assertFalse(result.wakeStopped);
        assertEquals(2, result.attempts);
    }

    // ---- 4. 호출 대기 중에는 통화 모드/SCO 를 잡지 않는다 ----

    @Test
    public void wakeStandbyReleasesOurCommunicationModeBeforeListening() {
        AudioManager manager = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
        AudioRouter router = new AudioRouter(app);
        // 0.7.2 — 폰으로 대화할 때(안경 없음)는 통화 모드를 잡지 않고 일반 모드로 둔다.
        router.start(false, "", null);
        assertTrue(AudioRouter.ownsAudioMode());
        assertEquals(AudioManager.MODE_NORMAL, manager.getMode());
        assertFalse("폰 경로에서는 안경으로 라우팅하지 않는다", router.isRoutedToGlasses());

        // 호출 대기를 켜기 전에 부르는 정리 — 우리가 잡은 것만 되돌린다.
        AudioRouter.resetOwnedAudioMode(app);
        assertFalse(AudioRouter.ownsAudioMode());
        assertEquals(AudioManager.MODE_NORMAL, manager.getMode());

        // [🛑 앱 완전 종료] 는 한 번 더 확실히 되돌린다.
        router.start(false, "", null);
        AudioRouter.forceReset(app);
        assertEquals(AudioManager.MODE_NORMAL, manager.getMode());
        router.stop();
    }

    // ---- 5. [🛑 앱 완전 종료] ----

    @Test
    public void mainScreenShowsFullExitButton() {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        Button exit = activity.findViewById(R.id.exitButton);
        assertNotNull(exit);
        assertEquals(activity.getString(R.string.main_full_exit), exit.getText().toString());
        assertEquals("🛑 앱 완전 종료", exit.getText().toString());
    }

    @Test
    public void fullExitButtonSendsFullExitAndClearsWakePref() {
        Prefs.setWakeWord(app, true);
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        // 화면을 만드는 동안 시작된 서비스 인텐트는 비워 둔다.
        while (Shadows.shadowOf(activity).getNextStartedService() != null) {
            // no-op
        }

        activity.requestFullExit();

        Intent started = Shadows.shadowOf(activity).getNextStartedService();
        assertNotNull(started);
        assertEquals(LiveSessionService.ACTION_FULL_EXIT, started.getAction());
        assertFalse(Prefs.wakeWord(app));
        assertFalse(Prefs.phoneCamera(app));
    }

    @Test
    public void fullExitServiceClearsWakeAndStopsItself() {
        Prefs.setWakeWord(app, true);
        Prefs.setPhoneCamera(app, true);
        Intent intent = new Intent(app, LiveSessionService.class);
        intent.setAction(LiveSessionService.ACTION_FULL_EXIT);
        ServiceController<LiveSessionService> controller =
                Robolectric.buildService(LiveSessionService.class, intent);

        controller.create().startCommand(0, 0);

        assertFalse("호출 대기 설정이 꺼져야 한다", Prefs.wakeWord(app));
        assertFalse("폰 카메라 설정이 꺼져야 한다", Prefs.phoneCamera(app));
        assertFalse(LiveSessionService.isRunning());
        assertFalse(LiveSessionService.isListening());
        assertFalse(LiveSessionService.isYielding());
        assertTrue("서비스가 스스로 끝나야 한다",
                Shadows.shadowOf(controller.get()).isStoppedBySelf());
        controller.destroy();
    }

    @Test
    public void appExitClosesEveryOpenScreen() {
        MainActivity main = Robolectric.buildActivity(MainActivity.class).setup().get();
        SettingsActivity settings = Robolectric.buildActivity(SettingsActivity.class).setup().get();
        GuideActivity guide = Robolectric.buildActivity(GuideActivity.class).setup().get();
        assertTrue(AppExit.screenCount() >= 3);
        assertFalse(main.isFinishing());

        AppExit.finishAll();

        assertTrue(main.isFinishing());
        assertTrue(settings.isFinishing());
        assertTrue(guide.isFinishing());
        assertEquals(0, AppExit.screenCount());
    }

    @Test
    public void liveNotificationCarriesFullExitAction() throws Exception {
        ServiceController<LiveSessionService> controller =
                Robolectric.buildService(LiveSessionService.class).create();
        LiveSessionService service = controller.get();
        Method build = LiveSessionService.class.getDeclaredMethod("liveNotification", String.class);
        build.setAccessible(true);
        Notification notification = (Notification) build.invoke(service, "테스트");

        assertNotNull(notification.actions);
        boolean hasFullExit = false;
        for (Notification.Action action : notification.actions) {
            if ("🛑 완전 종료".contentEquals(action.title)) {
                hasFullExit = true;
            }
        }
        assertTrue("알림에 [앱 완전 종료] 버튼이 있어야 한다", hasFullExit);
        controller.destroy();
    }

    @Test
    public void fullExitDoesNotRearmWakeStandby() {
        Prefs.setWakeWord(app, true);
        Intent intent = new Intent(app, LiveSessionService.class);
        intent.setAction(LiveSessionService.ACTION_FULL_EXIT);
        ServiceController<LiveSessionService> controller =
                Robolectric.buildService(LiveSessionService.class, intent);

        controller.create().startCommand(0, 0);

        // 설정을 껐으므로 대기 상태로 돌아가지 않는다(스스로 다시 켜지지 않음).
        assertFalse(LiveSessionService.isListening());
        assertFalse(Prefs.wakeWord(app));
        controller.destroy();
    }
}
