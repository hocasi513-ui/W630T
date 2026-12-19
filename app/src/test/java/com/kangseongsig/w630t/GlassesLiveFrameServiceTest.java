package com.kangseongsig.w630t;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.app.Application;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.List;

/**
 * 0.9.3 — LiveSessionService 프레임 전달 훅(안경 실시간 화면 → Gemini Live) 시험.
 *
 * <ul>
 *   <li>라이브 클라이언트가 없거나 Gemini Live 초기화 전이면 isLiveReady=false, 프레임을 보내지 않는다</li>
 *   <li>준비되면 sendGlassesFrame 이 realtimeInput.video 경로(sendVideoFrame)로 그대로 넘긴다</li>
 *   <li>📷 폰 카메라 설정(Prefs.phoneCamera)과 무관하다 — 폰 카메라가 꺼져 있어도 안경 화면은 간다</li>
 *   <li>announceGlassesStream 은 준비됐을 때만 안경 화면 안내 문장을 한 번 보낸다</li>
 * </ul>
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class GlassesLiveFrameServiceTest {

    private static final byte[] JPEG = new byte[]{(byte) 0xFF, (byte) 0xD8, 0x01, 0x02, 0x03,
            (byte) 0xFF, (byte) 0xD9};

    private Application app;
    private ServiceController<LiveSessionService> controller;
    private LiveSessionService service;
    private FakeGeminiClient fake;

    private static final class FakeGeminiClient extends GeminiLiveClient {
        boolean ready;
        final List<byte[]> frames = new ArrayList<>();
        final List<String> texts = new ArrayList<>();

        FakeGeminiClient(boolean ready) {
            super("test-key", Prefs.DEFAULT_MODEL, "", "", false, null);
            this.ready = ready;
        }

        @Override
        public boolean isReady() {
            return ready;
        }

        @Override
        public boolean sendVideoFrame(byte[] jpeg) {
            if (!ready) {
                return false;
            }
            frames.add(jpeg);
            return true;
        }

        @Override
        public void sendText(String text) {
            texts.add(text);
        }
    }

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        Prefs.setApiKey(app, "test-key");
        Prefs.setPhoneCamera(app, false);
        Prefs.setPreset(app, 0);
        Prefs.setWakeWord(app, false);
        LiveSessionService.testClient = null;
        LiveSessionService.exitKillsProcess = false;
        AppExit.finishAll();
    }

    @After
    public void tearDown() {
        LiveSessionService.testClient = null;
        if (controller != null) {
            try {
                controller.destroy();
            } catch (Exception ignored) {
            }
            controller = null;
        }
        LiveSessionService.exitKillsProcess = true;
        AppExit.finishAll();
    }

    private LiveSessionService createService() {
        controller = Robolectric.buildService(LiveSessionService.class);
        service = controller.create().get();
        return service;
    }

    @Test
    public void noClientMeansNotReadyAndNoFrameForwarded() {
        createService();
        assertFalse("라이브 클라이언트가 없으면 준비되지 않았다", service.isLiveReady());
        assertFalse("프레임을 보내지 않는다", service.sendGlassesFrame(JPEG));
        service.announceGlassesStream();
    }

    @Test
    public void frameIsForwardedOnceLiveIsReady() {
        createService();
        fake = new FakeGeminiClient(false);
        LiveSessionService.testClient = fake;

        assertFalse("초기화 전에는 준비 안 됨", service.isLiveReady());
        assertFalse("초기화 전에는 프레임을 보내지 않는다", service.sendGlassesFrame(JPEG));
        assertEquals(0, fake.frames.size());

        fake.ready = true;
        assertTrue("setupComplete 뒤에는 준비됨", service.isLiveReady());
        assertTrue("그때 프레임이 전달된다", service.sendGlassesFrame(JPEG));
        assertEquals(1, fake.frames.size());
        assertArrayEquals("JPEG 바이트가 그대로 넘어간다", JPEG, fake.frames.get(0));

        assertFalse("빈 프레임은 보내지 않는다", service.sendGlassesFrame(new byte[0]));
        assertFalse("null 프레임은 보내지 않는다", service.sendGlassesFrame(null));
        assertEquals(1, fake.frames.size());

        fake.ready = false;
        assertFalse("다시 끊기면 프레임을 보내지 않는다", service.sendGlassesFrame(JPEG));
        assertEquals(1, fake.frames.size());
    }

    @Test
    public void glassesFrameDoesNotDependOnPhoneCameraSetting() {
        createService();
        fake = new FakeGeminiClient(true);
        LiveSessionService.testClient = fake;
        assertFalse("폰 카메라 설정은 꺼져 있다", Prefs.phoneCamera(app));

        service.sendCameraFrame(JPEG);
        assertEquals("폰 카메라 프레임은 폰 카메라 설정이 꺼져 있으면 안 간다", 0, fake.frames.size());

        assertTrue("안경 실시간 화면 프레임은 폰 카메라 설정과 무관하게 간다",
                service.sendGlassesFrame(JPEG));
        assertEquals(1, fake.frames.size());
        assertArrayEquals(JPEG, fake.frames.get(0));
    }

    @Test
    public void announceOnlyWhenReady() {
        createService();
        fake = new FakeGeminiClient(false);
        LiveSessionService.testClient = fake;
        service.announceGlassesStream();
        assertEquals("준비 전에는 안내를 보내지 않는다", 0, fake.texts.size());

        fake.ready = true;
        service.announceGlassesStream();
        assertEquals(1, fake.texts.size());
        assertTrue("안경 카메라 실시간 화면 안내 문장", fake.texts.get(0).contains("안경 카메라 실시간 화면"));
        assertTrue("1.8초마다 들어온다고 알려 준다", fake.texts.get(0).contains("1.8초"));
        assertTrue("0.9.5 — 실시간 화면 중에는 look_and_answer 를 부르지 말라고 알린다",
                fake.texts.get(0).contains("look_and_answer"));
    }
}
