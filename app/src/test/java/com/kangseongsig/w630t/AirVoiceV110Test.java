package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.Manifest;
import android.app.Application;
import android.app.Notification;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Looper;
import android.provider.CalendarContract.Calendars;
import android.provider.CalendarContract.Instances;
import android.provider.Settings;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;

import androidx.appcompat.widget.SwitchCompat;
import androidx.core.app.NotificationCompat;

import org.json.JSONArray;
import org.json.JSONObject;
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
import org.robolectric.shadows.ShadowActivity;
import org.robolectric.shadows.ShadowContentResolver;
import org.robolectric.shadows.ShadowLooper;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * 1.1.0 — 에어 보이스 AI v1.1.0 도구·권한 카드·설정 시험.
 * read_recent_notifications · reply_notification · add_calendar_event · list_calendar_events
 * 도구 선언과 서비스 브리지, 알림 접근·캘린더 권한 카드, 일반 오디오 안경 설정, 버전·매니페스트.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class AirVoiceV110Test {

    private static final String AUTHORITY = "com.android.calendar";
    private Application app;
    private ServiceController<LiveSessionService> serviceController;
    private LiveSessionService service;
    private FakeGeminiClient fakeClient;
    private ActivityController<MainActivity> activityController;
    private FakeCalendarProvider provider;

    private static final class FakeGeminiClient extends GeminiLiveClient {
        final List<String> toolResponses = new ArrayList<>();

        FakeGeminiClient() {
            super("test-key", Prefs.DEFAULT_MODEL, "", "", true, null);
        }

        @Override
        public void sendToolResponse(String id, String name, String result) {
            toolResponses.add(name + "|" + id + "|" + result);
        }
    }

    /** 일정 등록·조회용 최소 가짜 캘린더 제공자. */
    private static final class FakeCalendarProvider extends ContentProvider {
        ContentValues lastInsert;

        @Override
        public boolean onCreate() {
            return true;
        }

        @Override
        public Cursor query(Uri uri, String[] projection, String selection,
                            String[] selectionArgs, String sortOrder) {
            String text = uri == null ? "" : uri.toString();
            String[] cols = projection != null ? projection : new String[0];
            if (text.startsWith(Calendars.CONTENT_URI.toString())) {
                MatrixCursor cursor = new MatrixCursor(new String[]{
                        Calendars._ID, Calendars.CALENDAR_ACCESS_LEVEL,
                        Calendars.IS_PRIMARY, Calendars.VISIBLE});
                cursor.addRow(new Object[]{7L, Calendars.CAL_ACCESS_OWNER, 1, 1});
                return cursor;
            }
            if (text.contains("instances")) {
                MatrixCursor cursor = new MatrixCursor(cols);
                long start = CalendarHelper.parseSeoulMillis("2026-12-24T09:00:00+09:00");
                long end = start + 3600_000L;
                Object[] row = new Object[cols.length];
                for (int i = 0; i < cols.length; i++) {
                    if (Instances.BEGIN.equals(cols[i])) {
                        row[i] = start;
                    } else if (Instances.END.equals(cols[i])) {
                        row[i] = end;
                    } else if (Instances.TITLE.equals(cols[i])) {
                        row[i] = "치과";
                    } else if (Instances.CALENDAR_DISPLAY_NAME.equals(cols[i])) {
                        row[i] = "Google 캘린더";
                    } else if (Instances.ALL_DAY.equals(cols[i])) {
                        row[i] = 0;
                    }
                }
                cursor.addRow(row);
                return cursor;
            }
            return null;
        }

        @Override
        public Uri insert(Uri uri, ContentValues values) {
            lastInsert = new ContentValues(values);
            return Uri.parse("content://com.android.calendar/events/42");
        }

        @Override
        public int delete(Uri uri, String selection, String[] selectionArgs) {
            return 0;
        }

        @Override
        public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
            return 0;
        }

        @Override
        public String getType(Uri uri) {
            return null;
        }
    }

    @Before
    public void setUp() throws Exception {
        app = RuntimeEnvironment.getApplication();
        Prefs.setApiKey(app, "test-key");
        Prefs.setWakeWord(app, false);
        Prefs.setPhoneCamera(app, false);
        Prefs.setPreset(app, 0);
        Prefs.setSeenGuide(app, true);
        Prefs.setRouteGlasses(app, true);
        Prefs.setGlasses(app, "", "");
        Prefs.setSaveGallery(app, false);
        Prefs.setAudioGlassesEnabled(app, true);
        Prefs.setAudioGlassesForce(app, false);
        Prefs.setAudioGlassesEchoLock(app, true);
        AppState.setVisible(false);
        AppState.clearScreen(AppState.SCREEN_MAIN);
        LiveSessionService.testClient = null;
        LiveSessionService.exitKillsProcess = false;
        AppExit.finishAll();
        NotificationStore.clear();
        Settings.Secure.putString(app.getContentResolver(),
                "enabled_notification_listeners", "");
        Shadows.shadowOf(app).denyPermissions(
                Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR);
        Shadows.shadowOf(app).grantPermissions(
                Manifest.permission.RECORD_AUDIO,
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.POST_NOTIFICATIONS,
                Manifest.permission.NEARBY_WIFI_DEVICES,
                Manifest.permission.CAMERA);
        provider = new FakeCalendarProvider();
        ShadowContentResolver.registerProviderInternal(AUTHORITY, provider);
        try {
            Field shared = GlassesBle.class.getDeclaredField("shared");
            shared.setAccessible(true);
            shared.set(null, null);
        } catch (Exception ignored) {
        }
    }

    private void idleMain() {
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    private void enableNotificationAccess() {
        Settings.Secure.putString(app.getContentResolver(), "enabled_notification_listeners",
                app.getPackageName() + "/com.kangseongsig.w630t.GlassesNotificationListener");
    }

    private void grantCalendar() {
        Shadows.shadowOf(app).grantPermissions(
                Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR);
    }

    @SuppressWarnings("deprecation")
    private Notification replyableNotification() {
        PendingIntent pending = PendingIntent.getBroadcast(app, 3,
                new Intent("com.kangseongsig.w630t.TEST_REPLY"),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
        RemoteInput input = new RemoteInput.Builder("reply_key").setLabel("답장").build();
        Notification.Action action = new Notification.Action.Builder(
                android.R.drawable.ic_menu_send, "답장", pending)
                .addRemoteInput(input)
                .build();
        return new Notification.Builder(app, "test")
                .setSmallIcon(android.R.drawable.ic_dialog_email)
                .setContentTitle("김해란")
                .setContentText("오늘 7시에 봐요")
                .setCategory(Notification.CATEGORY_MESSAGE)
                .addAction(action)
                .build();
    }

    private LiveSessionService createService() {
        serviceController = Robolectric.buildService(LiveSessionService.class);
        service = serviceController.create().get();
        fakeClient = new FakeGeminiClient();
        LiveSessionService.testClient = fakeClient;
        return service;
    }

    // ---- 1. 도구 선언 ----

    @Test
    public void toolDeclarationsIncludeNotificationAndCalendarTools() throws Exception {
        GeminiLiveClient client = new GeminiLiveClient("k", Prefs.DEFAULT_MODEL, "p", "", true, null);
        Method method = GeminiLiveClient.class.getDeclaredMethod("buildToolDeclarations");
        method.setAccessible(true);
        JSONArray declarations = (JSONArray) method.invoke(client);
        JSONObject read = null;
        JSONObject reply = null;
        JSONObject add = null;
        JSONObject list = null;
        for (int i = 0; i < declarations.length(); i++) {
            JSONObject item = declarations.getJSONObject(i);
            String name = item.getString("name");
            if ("read_recent_notifications".equals(name)) {
                read = item;
            } else if ("reply_notification".equals(name)) {
                reply = item;
            } else if ("add_calendar_event".equals(name)) {
                add = item;
            } else if ("list_calendar_events".equals(name)) {
                list = item;
            }
        }
        assertNotNull("read_recent_notifications 선언", read);
        assertNotNull("reply_notification 선언", reply);
        assertNotNull("add_calendar_event 선언", add);
        assertNotNull("list_calendar_events 선언", list);

        assertNotNull(read.getJSONObject("parameters").getJSONObject("properties")
                .optJSONObject("limit"));
        assertNotNull(read.getJSONObject("parameters").getJSONObject("properties")
                .optJSONObject("app"));

        JSONObject replyProps = reply.getJSONObject("parameters").getJSONObject("properties");
        assertNotNull(replyProps.optJSONObject("sender"));
        assertNotNull(replyProps.optJSONObject("index"));
        assertNotNull(replyProps.optJSONObject("message"));
        JSONArray replyRequired = reply.getJSONObject("parameters").getJSONArray("required");
        assertEquals("message", replyRequired.getString(0));

        JSONObject addProps = add.getJSONObject("parameters").getJSONObject("properties");
        assertNotNull(addProps.optJSONObject("title"));
        assertNotNull(addProps.optJSONObject("start_iso"));
        assertNotNull(addProps.optJSONObject("end_iso"));
        assertNotNull(addProps.optJSONObject("description"));
        JSONArray addRequired = add.getJSONObject("parameters").getJSONArray("required");
        assertEquals(2, addRequired.length());

        assertNotNull(list.getJSONObject("parameters").getJSONObject("properties")
                .optJSONObject("date_iso"));
    }

    @Test
    public void voicePromptMentionsNotificationAndCalendarCommands() {
        String commands = app.getString(R.string.prompt_voice_commands);
        assertTrue(commands.contains("read_recent_notifications"));
        assertTrue(commands.contains("reply_notification"));
        assertTrue(commands.contains("add_calendar_event"));
        assertTrue(commands.contains("list_calendar_events"));
        assertTrue(commands.contains("안 읽은 카톡 확인해줘"));
        assertTrue(commands.contains("내일 오후 3시에 치과 일정 잡아줘"));
        assertTrue(commands.contains("notification_access_not_granted"));
        assertTrue(commands.contains("calendar_permission_denied"));
    }

    @Test
    public void buildPromptAppendsCurrentSeoulTimeForRelativeDates() throws Exception {
        createService();
        Method method = LiveSessionService.class.getDeclaredMethod("buildPrompt", int.class);
        method.setAccessible(true);
        String prompt = (String) method.invoke(service, 0);
        assertTrue("현재 시각 문장이 붙는다", prompt.contains("현재 시각은"));
        assertTrue(prompt.contains("Asia/Seoul"));
        assertTrue(prompt.contains("add_calendar_event"));
    }

    // ---- 2. 서비스 도구 호출 브리지 ----

    @Test
    public void serviceDispatchesReadRecentNotifications() throws Exception {
        createService();
        enableNotificationAccess();
        NotificationStore.recordNotification(replyableNotification(), "com.kakao.talk",
                "카카오톡", "0|com.kakao.talk|1|null|1000", System.currentTimeMillis());

        service.liveListener.onToolCall("c1", "read_recent_notifications", "{}");
        idleMain();
        assertEquals(1, fakeClient.toolResponses.size());
        String response = fakeClient.toolResponses.get(0);
        assertTrue(response.startsWith("read_recent_notifications|c1|"));
        assertTrue(response.contains("\"ok\":true"));
        assertTrue(response.contains("김해란"));
        assertTrue(response.contains("오늘 7시에 봐요"));
        assertTrue(response.contains("can_reply"));
    }

    @Test
    public void serviceDispatchesReplyNotification() throws Exception {
        createService();
        enableNotificationAccess();
        NotificationStore.Entry entry = NotificationStore.recordNotification(
                replyableNotification(), "com.kakao.talk", "카카오톡",
                "0|com.kakao.talk|1|null|1000", System.currentTimeMillis());
        assertNotNull(entry);

        service.liveListener.onToolCall("c2", "reply_notification",
                "{\"index\":1,\"message\":\"네 7시에 갈게요\"}");
        idleMain();
        String response = fakeClient.toolResponses.get(0);
        assertTrue(response.startsWith("reply_notification|c2|"));
        assertTrue(response, response.contains("\"ok\":true"));
        assertTrue(response.contains("네 7시에 갈게요"));
    }

    @Test
    public void serviceDispatchesCalendarToolsWhenPermissionGranted() throws Exception {
        createService();
        grantCalendar();

        service.liveListener.onToolCall("c3", "add_calendar_event",
                "{\"title\":\"치과\",\"start_iso\":\"2026-12-24T15:00:00+09:00\","
                        + "\"end_iso\":\"2026-12-24T16:00:00+09:00\"}");
        idleMain();
        String added = fakeClient.toolResponses.get(0);
        assertTrue(added.startsWith("add_calendar_event|c3|"));
        assertTrue(added, added.contains("\"ok\":true"));
        assertTrue(added.contains("2026-12-24 (목) 15:00"));
        assertNotNull(provider.lastInsert);
        assertEquals("치과", provider.lastInsert.getAsString(
                android.provider.CalendarContract.Events.TITLE));

        service.liveListener.onToolCall("c4", "list_calendar_events",
                "{\"date_iso\":\"2026-12-24\"}");
        idleMain();
        String listed = fakeClient.toolResponses.get(1);
        assertTrue(listed.startsWith("list_calendar_events|c4|"));
        assertTrue(listed, listed.contains("\"ok\":true"));
        assertTrue(listed.contains("치과"));
    }

    @Test
    public void serviceReturnsPermissionErrorsWithoutCalendarPermission() throws Exception {
        createService();
        service.liveListener.onToolCall("c5", "add_calendar_event",
                "{\"title\":\"치과\",\"start_iso\":\"2026-12-24T15:00:00+09:00\"}");
        idleMain();
        String response = fakeClient.toolResponses.get(0);
        assertTrue(response, response.contains("calendar_permission_denied"));
        assertTrue(response.contains("캘린더 권한"));
    }

    // ---- 3. 메인 화면 권한 카드 ----

    @Test
    public void mainShowsDeniedThenGrantedPermissionStatus() {
        activityController = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = activityController.get();
        TextView notifStatus = activity.findViewById(R.id.notifAccessStatusText);
        TextView calendarStatus = activity.findViewById(R.id.calendarAccessStatusText);
        assertEquals(app.getString(R.string.main_notif_access_denied),
                notifStatus.getText().toString());
        assertEquals(app.getString(R.string.main_calendar_access_denied),
                calendarStatus.getText().toString());

        enableNotificationAccess();
        grantCalendar();
        activityController.pause().resume();
        assertEquals(app.getString(R.string.main_notif_access_granted),
                notifStatus.getText().toString());
        assertEquals(app.getString(R.string.main_calendar_access_granted),
                calendarStatus.getText().toString());

        Button notifButton = activity.findViewById(R.id.notifAccessButton);
        assertEquals("알림 접근 설정", notifButton.getText().toString());
        Button calendarButton = activity.findViewById(R.id.calendarAccessButton);
        assertEquals("캘린더 권한 허용", calendarButton.getText().toString());
    }

    @Test
    public void notificationAccessButtonOpensNotificationListenerSettings() {
        activityController = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = activityController.get();
        activity.findViewById(R.id.notifAccessButton).performClick();
        Intent started = Shadows.shadowOf(activity).getNextStartedActivity();
        assertNotNull("알림 접근 설정 화면을 연다", started);
        assertEquals(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS, started.getAction());
    }

    @Test
    public void calendarPermissionButtonRequestsReadWriteCalendar() {
        activityController = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = activityController.get();
        activity.findViewById(R.id.calendarAccessButton).performClick();
        ShadowActivity.PermissionsRequest request =
                Shadows.shadowOf(activity).getLastRequestedPermission();
        assertNotNull("런타임 캘린더 권한 요청", request);
        List<String> requested = new ArrayList<>();
        for (String permission : request.requestedPermissions) {
            requested.add(permission);
        }
        assertTrue(requested.contains(Manifest.permission.READ_CALENDAR));
        assertTrue(requested.contains(Manifest.permission.WRITE_CALENDAR));
    }

    // ---- 4. 설정 화면 — 일반 블루투스 오디오 안경 스위치 ----

    @Test
    public void settingsAudioGlassesSwitchesReflectAndSavePrefs() {
        ActivityController<SettingsActivity> controller =
                Robolectric.buildActivity(SettingsActivity.class).setup();
        SettingsActivity activity = controller.get();
        SwitchCompat auto = activity.findViewById(R.id.audioGlassesSwitch);
        SwitchCompat force = activity.findViewById(R.id.audioGlassesForceSwitch);
        SwitchCompat echo = activity.findViewById(R.id.audioGlassesEchoLockSwitch);
        assertNotNull(auto);
        assertTrue(auto.isChecked());
        assertFalse(force.isChecked());
        assertTrue(echo.isChecked());

        force.setChecked(true);
        echo.setChecked(false);
        activity.findViewById(R.id.saveButton).performClick();
        idleMain();

        assertTrue(Prefs.audioGlassesEnabled(app));
        assertTrue("이름과 상관없이 안경처럼 쓰기 저장", Prefs.audioGlassesForce(app));
        assertFalse("일반 오디오 안경 에코 잠금 끔 저장", Prefs.audioGlassesEchoLock(app));
    }

    // ---- 5. 버전·매니페스트 ----

    @Test
    public void versionAndManifestPermissions() throws Exception {
        PackageInfo info = app.getPackageManager().getPackageInfo(app.getPackageName(),
                PackageManager.GET_PERMISSIONS | PackageManager.GET_SERVICES);
        assertEquals("1.1.0", info.versionName);
        assertEquals(52, info.versionCode);

        List<String> requested = new ArrayList<>();
        if (info.requestedPermissions != null) {
            for (String permission : info.requestedPermissions) {
                requested.add(permission);
            }
        }
        assertTrue("READ_CALENDAR", requested.contains(Manifest.permission.READ_CALENDAR));
        assertTrue("WRITE_CALENDAR", requested.contains(Manifest.permission.WRITE_CALENDAR));

        boolean foundListener = false;
        if (info.services != null) {
            for (ServiceInfo serviceInfo : info.services) {
                if (serviceInfo.name.endsWith("GlassesNotificationListener")) {
                    foundListener = true;
                    assertEquals(Manifest.permission.BIND_NOTIFICATION_LISTENER_SERVICE,
                            serviceInfo.permission);
                }
            }
        }
        assertTrue("NotificationListenerService 등록", foundListener);
    }
}
