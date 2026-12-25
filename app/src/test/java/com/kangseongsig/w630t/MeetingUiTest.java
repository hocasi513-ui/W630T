package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowApplication;

import java.io.File;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;

/**
 * 1.0.3 — 회의 녹음·회의록 화면 시험(메인 진입 버튼, 목록, 상세 회의록, 매니페스트 서비스).
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class MeetingUiTest {

    private Application app;
    private ShadowApplication shadowApp;
    private ActivityController<MainActivity> mainController;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        shadowApp = Shadows.shadowOf(app);
        MeetingRecordService.resetStateForTest();
        MeetingSummaryRunner.transportOverride = null;
        deleteRecursive(MeetingStore.dir(app));
        Prefs.setSeenGuide(app, true);
        Prefs.setApiKey(app, "");
    }

    @After
    public void tearDown() {
        if (mainController != null) {
            try {
                mainController.pause().stop().destroy();
            } catch (Exception ignored) {
            }
            mainController = null;
        }
        MeetingRecordService.resetStateForTest();
    }

    private static void deleteRecursive(File file) {
        if (file == null || !file.exists()) {
            return;
        }
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                deleteRecursive(child);
            }
        }
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    private static void idleFor(long ms) {
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS);
    }

    private MeetingRecord doneRecord(String id, String title, long createdAt) {
        MeetingRecord record = new MeetingRecord(id, title, createdAt, 61000L, id + ".m4a");
        record.status = MeetingRecord.STATUS_DONE;
        record.summarizedAt = createdAt + 5000L;
        record.minutes = new MeetingMinutes("핵심 요약 문장", Arrays.asList("결정 사항 하나"),
                Arrays.asList("김대리: 보고서 제출"), "전체 내용 정리 본문");
        MeetingStore.upsert(app, record);
        return record;
    }

    @Test
    public void mainMenuHasMeetingButtonThatOpensMeetingActivity() {
        mainController = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity main = mainController.get();
        View button = main.findViewById(R.id.meetingButton);
        assertNotNull(button);
        assertEquals(View.VISIBLE, button.getVisibility());
        assertEquals(app.getString(R.string.main_meeting), ((Button) button).getText().toString());

        // 안내 화면이 먼저 떠 있으면 그것을 건너뛰고 회의 화면 인텐트를 본다.
        button.performClick();
        Intent next = shadowApp.getNextStartedActivity();
        while (next != null && !MeetingActivity.class.getName()
                .equals(next.getComponent() == null ? "" : next.getComponent().getClassName())) {
            next = shadowApp.getNextStartedActivity();
        }
        assertNotNull(next);
        assertEquals(MeetingActivity.class.getName(), next.getComponent().getClassName());
    }

    @Test
    public void meetingActivityShowsIdleControlsAndRecordList() {
        ActivityController<MeetingActivity> controller =
                Robolectric.buildActivity(MeetingActivity.class).setup();
        MeetingActivity activity = controller.get();

        Button start = activity.findViewById(R.id.meetingStartButton);
        Button pause = activity.findViewById(R.id.meetingPauseButton);
        Button stop = activity.findViewById(R.id.meetingStopButton);
        TextView empty = activity.findViewById(R.id.meetingListEmpty);
        LinearLayout container = activity.findViewById(R.id.meetingListContainer);

        assertEquals(View.VISIBLE, start.getVisibility());
        assertEquals(View.GONE, pause.getVisibility());
        assertEquals(View.GONE, stop.getVisibility());
        assertEquals(View.VISIBLE, empty.getVisibility());
        assertEquals(0, container.getChildCount());
        assertEquals(app.getString(R.string.meeting_status_idle),
                ((TextView) activity.findViewById(R.id.meetingRecStatusText)).getText().toString());

        // 저장된 회의 두 건: 오래된 것(회의록 전)과 최신(회의록 있음)
        MeetingStore.upsert(app, new MeetingRecord("old", "아침 회의", 1000L, 30000L, "old.m4a"));
        doneRecord("new", "점검 회의", 2000L);

        idleFor(500L);

        assertEquals(View.GONE, empty.getVisibility());
        assertEquals(2, container.getChildCount());

        View newest = container.getChildAt(0);
        assertEquals("점검 회의", ((TextView) newest.findViewById(R.id.meetingItemTitle))
                .getText().toString());
        String meta = ((TextView) newest.findViewById(R.id.meetingItemMeta)).getText().toString();
        assertTrue(meta.contains("길이 1:01"));
        assertTrue(meta.contains(app.getString(R.string.meeting_status_label_done)));
        assertEquals(app.getString(R.string.meeting_minutes_open),
                ((Button) newest.findViewById(R.id.meetingItemMinutes)).getText().toString());
        assertEquals(app.getString(R.string.meeting_play),
                ((Button) newest.findViewById(R.id.meetingItemPlay)).getText().toString());

        View oldest = container.getChildAt(1);
        assertEquals("아침 회의", ((TextView) oldest.findViewById(R.id.meetingItemTitle))
                .getText().toString());
        assertEquals(app.getString(R.string.meeting_minutes_make),
                ((Button) oldest.findViewById(R.id.meetingItemMinutes)).getText().toString());

        // 완료된 회의의 [회의록 보기] → 상세 화면으로 이동
        ((Button) newest.findViewById(R.id.meetingItemMinutes)).performClick();
        Intent started = shadowApp.getNextStartedActivity();
        assertNotNull(started);
        assertEquals(MeetingDetailActivity.class.getName(), started.getComponent().getClassName());
        assertEquals("new", started.getStringExtra(MeetingDetailActivity.EXTRA_MEETING_ID));

        controller.pause().stop().destroy();
    }

    @Test
    public void detailShowsMinutesAndCopyWorks() {
        doneRecord("d1", "주간 회의", 1700000000000L);
        Intent intent = new Intent(app, MeetingDetailActivity.class)
                .putExtra(MeetingDetailActivity.EXTRA_MEETING_ID, "d1");
        ActivityController<MeetingDetailActivity> controller =
                Robolectric.buildActivity(MeetingDetailActivity.class, intent).setup();
        MeetingDetailActivity activity = controller.get();

        TextView minutes = activity.findViewById(R.id.meetingDetailMinutes);
        TextView status = activity.findViewById(R.id.meetingDetailStatus);
        Button copy = activity.findViewById(R.id.meetingDetailCopy);
        Button share = activity.findViewById(R.id.meetingDetailShare);
        Button save = activity.findViewById(R.id.meetingDetailSave);
        Button summarize = activity.findViewById(R.id.meetingDetailSummarize);

        assertEquals(View.VISIBLE, minutes.getVisibility());
        assertEquals(View.GONE, status.getVisibility());
        String text = minutes.getText().toString();
        assertTrue(text.contains("① 핵심 요약"));
        assertTrue(text.contains("핵심 요약 문장"));
        assertTrue(text.contains("② 주요 결정 사항"));
        assertTrue(text.contains("결정 사항 하나"));
        assertTrue(text.contains("③ 할 일 (Action Items)"));
        assertTrue(text.contains("김대리: 보고서 제출"));
        assertTrue(text.contains("④ 전체 내용 정리"));
        assertTrue(text.contains("전체 내용 정리 본문"));

        assertTrue(copy.isEnabled());
        assertTrue(share.isEnabled());
        assertTrue(save.isEnabled());
        assertTrue(summarize.isEnabled());
        assertEquals(app.getString(R.string.meeting_minutes_retry), summarize.getText().toString());

        copy.performClick();
        ClipboardManager clipboard =
                (ClipboardManager) app.getSystemService(Context.CLIPBOARD_SERVICE);
        assertNotNull(clipboard);
        assertNotNull(clipboard.getPrimaryClip());
        String copied = clipboard.getPrimaryClip().getItemAt(0).getText().toString();
        assertTrue(copied.contains("주간 회의"));
        assertTrue(copied.contains("핵심 요약 문장"));

        controller.pause().stop().destroy();
    }

    @Test
    public void detailWithoutMinutesShowsHintAndDisablesExport() {
        MeetingStore.upsert(app, new MeetingRecord("d2", "녹음만 된 회의", 1700000000000L,
                45000L, "d2.m4a"));
        Intent intent = new Intent(app, MeetingDetailActivity.class)
                .putExtra(MeetingDetailActivity.EXTRA_MEETING_ID, "d2");
        ActivityController<MeetingDetailActivity> controller =
                Robolectric.buildActivity(MeetingDetailActivity.class, intent).setup();
        MeetingDetailActivity activity = controller.get();

        assertEquals(View.GONE,
                activity.findViewById(R.id.meetingDetailMinutes).getVisibility());
        TextView status = activity.findViewById(R.id.meetingDetailStatus);
        assertEquals(View.VISIBLE, status.getVisibility());
        assertEquals(app.getString(R.string.meeting_minutes_none), status.getText().toString());
        assertFalse(activity.findViewById(R.id.meetingDetailCopy).isEnabled());
        assertFalse(activity.findViewById(R.id.meetingDetailShare).isEnabled());
        assertFalse(activity.findViewById(R.id.meetingDetailSave).isEnabled());
        Button summarize = activity.findViewById(R.id.meetingDetailSummarize);
        assertTrue(summarize.isEnabled());
        assertEquals(app.getString(R.string.meeting_minutes_make), summarize.getText().toString());
        assertEquals(app.getString(R.string.meeting_play),
                ((Button) activity.findViewById(R.id.meetingDetailPlay)).getText().toString());

        controller.pause().stop().destroy();
    }

    @Test
    public void detailShowsErrorMessageAndRetry() {
        MeetingRecord record = new MeetingRecord("d3", "실패한 회의", 1700000000000L, 10000L,
                "d3.m4a");
        record.status = MeetingRecord.STATUS_ERROR;
        record.error = "사용 한도 초과";
        MeetingStore.upsert(app, record);

        Intent intent = new Intent(app, MeetingDetailActivity.class)
                .putExtra(MeetingDetailActivity.EXTRA_MEETING_ID, "d3");
        ActivityController<MeetingDetailActivity> controller =
                Robolectric.buildActivity(MeetingDetailActivity.class, intent).setup();
        MeetingDetailActivity activity = controller.get();

        TextView status = activity.findViewById(R.id.meetingDetailStatus);
        assertTrue(status.getText().toString().contains("회의록 정리 실패"));
        assertTrue(status.getText().toString().contains("사용 한도 초과"));
        Button summarize = activity.findViewById(R.id.meetingDetailSummarize);
        assertEquals(app.getString(R.string.meeting_minutes_retry), summarize.getText().toString());
        assertTrue(summarize.isEnabled());

        controller.pause().stop().destroy();
    }

    @Test
    public void detailFinishesWhenRecordIsMissing() {
        Intent intent = new Intent(app, MeetingDetailActivity.class)
                .putExtra(MeetingDetailActivity.EXTRA_MEETING_ID, "no-such-id");
        ActivityController<MeetingDetailActivity> controller =
                Robolectric.buildActivity(MeetingDetailActivity.class, intent).setup();
        assertTrue(controller.get().isFinishing());
        controller.pause().stop().destroy();
    }

    @Test
    public void manifestDeclaresMeetingServiceAndActivities() throws Exception {
        ServiceInfo serviceInfo = app.getPackageManager().getServiceInfo(
                new ComponentName(app, MeetingRecordService.class), 0);
        assertFalse(serviceInfo.exported);
        assertNotNull(app.getPackageManager().getActivityInfo(
                new ComponentName(app, MeetingActivity.class), 0));
        assertNotNull(app.getPackageManager().getActivityInfo(
                new ComponentName(app, MeetingDetailActivity.class), 0));

        // 마이크 포그라운드 서비스 형식이 선언되어 있는지 매니페스트 원문으로 확인한다.
        File manifest = new File("src/main/AndroidManifest.xml");
        if (!manifest.exists()) {
            manifest = new File("app/src/main/AndroidManifest.xml");
        }
        assertTrue(manifest.exists());
        String xml = new String(java.nio.file.Files.readAllBytes(manifest.toPath()),
                java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(xml.contains("MeetingRecordService"));
        assertTrue(xml.contains("foregroundServiceType=\"microphone\""));
        assertTrue(xml.contains("FOREGROUND_SERVICE_MICROPHONE"));
    }
}
