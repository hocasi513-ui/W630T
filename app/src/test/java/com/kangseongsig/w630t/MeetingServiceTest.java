package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.Manifest;
import android.app.Application;
import android.app.Notification;
import android.app.NotificationManager;
import android.content.Intent;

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
import org.robolectric.shadows.ShadowApplication;
import org.robolectric.shadows.ShadowNotificationManager;

/**
 * 1.0.3 — 회의 녹음 포그라운드 서비스(MeetingRecordService) 시험.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class MeetingServiceTest {

    private Application app;
    private ShadowApplication shadowApp;
    private ServiceController<MeetingRecordService> controller;
    private MeetingRecordService service;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        shadowApp = Shadows.shadowOf(app);
        MeetingRecordService.resetStateForTest();
        deleteRecursive(MeetingStore.dir(app));
        shadowApp.grantPermissions(Manifest.permission.RECORD_AUDIO,
                Manifest.permission.POST_NOTIFICATIONS);
        controller = Robolectric.buildService(MeetingRecordService.class).create();
        service = controller.get();
    }

    @After
    public void tearDown() {
        try {
            controller.destroy();
        } catch (Exception ignored) {
        }
        MeetingRecordService.resetStateForTest();
        MeetingRecordService.consumeError();
    }

    private static void deleteRecursive(java.io.File file) {
        if (file == null || !file.exists()) {
            return;
        }
        java.io.File[] children = file.listFiles();
        if (children != null) {
            for (java.io.File child : children) {
                deleteRecursive(child);
            }
        }
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    private int command(String action) {
        Intent intent = new Intent(app, MeetingRecordService.class).setAction(action);
        return service.onStartCommand(intent, 0, 1);
    }

    @Test
    public void startWithoutMicPermissionFailsWithMessage() {
        shadowApp.denyPermissions(Manifest.permission.RECORD_AUDIO);
        command(MeetingRecordService.ACTION_START);
        assertEquals(RecordingState.IDLE, MeetingRecordService.state());
        String error = MeetingRecordService.consumeError();
        assertNotNull(error);
        assertTrue(error.contains("마이크 권한"));
    }

    @Test
    public void startPauseResumeStopTransitions() {
        command(MeetingRecordService.ACTION_START);
        assertEquals(RecordingState.RECORDING, MeetingRecordService.state());
        assertTrue(MeetingRecordService.isRecording());
        String id = MeetingRecordService.currentId();
        assertFalse(id.isEmpty());
        assertTrue(MeetingRecordService.currentTitle().startsWith("회의 "));

        // 경과 시간은 시작 시각 기준으로 늘어난다.
        long now = System.currentTimeMillis();
        assertTrue(MeetingRecordService.elapsedMs(now + 5000L) >= 5000L);

        // 알림: 녹음 중 제목 + [일시정지] [녹음 중지] 두 버튼
        Notification notification = service.buildNotification();
        assertNotNull(notification);
        String title = notification.extras.getString(Notification.EXTRA_TITLE);
        assertNotNull(title);
        assertTrue(title.contains("회의 녹음 중"));
        assertEquals(2, notification.actions.length);
        assertTrue((notification.flags & Notification.FLAG_ONGOING_EVENT) != 0);

        // 채널이 만들어졌다
        ShadowNotificationManager manager = Shadows.shadowOf(
                (NotificationManager) app.getSystemService(NotificationManager.class));
        boolean channelFound = false;
        for (Object channel : manager.getNotificationChannels()) {
            if (channel instanceof android.app.NotificationChannel
                    && "meeting_recorder".equals(((android.app.NotificationChannel) channel).getId())) {
                channelFound = true;
            }
        }
        assertTrue(channelFound);

        command(MeetingRecordService.ACTION_PAUSE);
        assertEquals(RecordingState.PAUSED, MeetingRecordService.state());
        assertTrue(MeetingRecordService.isRecording());
        assertEquals(id, MeetingRecordService.currentId());
        String pausedTitle = service.buildNotification().extras.getString(Notification.EXTRA_TITLE);
        assertTrue(pausedTitle.contains("일시정지"));

        command(MeetingRecordService.ACTION_RESUME);
        assertEquals(RecordingState.RECORDING, MeetingRecordService.state());

        command(MeetingRecordService.ACTION_STOP);
        assertEquals(RecordingState.IDLE, MeetingRecordService.state());
        assertFalse(MeetingRecordService.isRecording());
        assertEquals("", MeetingRecordService.currentId());
        // Robolectric 의 MediaRecorder 는 실제 파일을 만들지 않으므로 '너무 짧음/마무리 실패' 안내가 남는다.
        String error = MeetingRecordService.consumeError();
        assertNotNull(error);
    }

    @Test
    public void doubleStartKeepsSameRecording() {
        command(MeetingRecordService.ACTION_START);
        String id = MeetingRecordService.currentId();
        command(MeetingRecordService.ACTION_START);
        assertEquals(id, MeetingRecordService.currentId());
        assertEquals(RecordingState.RECORDING, MeetingRecordService.state());
    }

    @Test
    public void pauseResumeIgnoredWhenNotActive() {
        command(MeetingRecordService.ACTION_PAUSE);
        command(MeetingRecordService.ACTION_RESUME);
        assertEquals(RecordingState.IDLE, MeetingRecordService.state());
    }
}
