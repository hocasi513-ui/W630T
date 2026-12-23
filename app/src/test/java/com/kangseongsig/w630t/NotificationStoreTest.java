package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.app.Application;
import android.content.Intent;
import android.os.Bundle;
import android.provider.Settings;

import androidx.core.app.NotificationCompat;

import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

/**
 * 1.1.0 — 카톡·문자 알림 보관(NotificationStore) · 읽기(read_recent_notifications) ·
 * 말로 답장(reply_notification: RemoteInput + PendingIntent) 시험.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class NotificationStoreTest {

    private Application app;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        NotificationStore.clear();
        // 알림 접근 권한이 허용된 상태로 둔다.
        enableNotificationAccess(true);
    }

    private void enableNotificationAccess(boolean granted) {
        String value = granted
                ? app.getPackageName() + "/com.kangseongsig.w630t.GlassesNotificationListener"
                : "";
        Settings.Secure.putString(app.getContentResolver(),
                "enabled_notification_listeners", value);
    }

    private PendingIntent replyPendingIntent() {
        return PendingIntent.getBroadcast(app, 1,
                new Intent("com.kangseongsig.w630t.TEST_REPLY"),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
    }

    @SuppressWarnings("deprecation")
    private Notification messageNotification(String sender, String text, boolean withReply) {
        Notification.Builder builder = new Notification.Builder(app, "test")
                .setSmallIcon(android.R.drawable.ic_dialog_email)
                .setContentTitle(sender)
                .setContentText(text)
                .setCategory(Notification.CATEGORY_MESSAGE);
        if (withReply) {
            RemoteInput input = new RemoteInput.Builder("reply_key")
                    .setLabel("답장")
                    .build();
            Notification.Action action = new Notification.Action.Builder(
                    android.R.drawable.ic_menu_send, "답장", replyPendingIntent())
                    .addRemoteInput(input)
                    .build();
            builder.addAction(action);
        }
        return builder.build();
    }

    // ---- 1. 저장·정렬·상한 ----

    @Test
    public void recordStoresNewestFirstAndUpsertsSameConversation() {
        NotificationStore.Entry first = NotificationStore.record(
                "kakao|room1", "com.kakao.talk", "카카오톡", "김해란", "첫 메시지",
                1_000L, null, null);
        NotificationStore.Entry second = NotificationStore.record(
                "kakao|room2", "com.kakao.talk", "카카오톡", "박서준", "두 번째",
                2_000L, null, null);
        assertNotNull(first);
        assertNotNull(second);
        assertEquals(2, NotificationStore.entries().size());
        assertEquals("최신 알림이 맨 앞", "kakao|room2", NotificationStore.entries().get(0).key);

        // 같은 대화(room1)에 새 메시지가 오면 예전 것은 지우고 맨 앞에 새 내용으로.
        NotificationStore.record("kakao|room1", "com.kakao.talk", "카카오톡", "김해란",
                "새 메시지", 3_000L, null, null);
        assertEquals(2, NotificationStore.entries().size());
        NotificationStore.Entry newest = NotificationStore.entries().get(0);
        assertEquals("kakao|room1", newest.key);
        assertEquals("새 메시지", newest.text);
        assertEquals(3_000L, newest.postedAt);
    }

    @Test
    public void maxTwentyEntriesDropsOldest() {
        for (int i = 1; i <= 25; i++) {
            NotificationStore.record("key" + i, "com.kakao.talk", "카카오톡", "상대" + i,
                    "메시지 " + i, i * 1000L, null, null);
        }
        assertEquals(NotificationStore.MAX_ENTRIES, NotificationStore.entries().size());
        assertEquals("key25", NotificationStore.entries().get(0).key);
        assertEquals("key6", NotificationStore.entries().get(NotificationStore.MAX_ENTRIES - 1).key);
    }

    @Test
    public void blankTextIsNotRecorded() {
        assertNull(NotificationStore.record("k", "com.kakao.talk", "카카오톡", "김해란", "   ",
                1L, null, null));
        assertEquals(0, NotificationStore.entries().size());
    }

    // ---- 2. Notification 에서 꺼내기 ----

    @Test
    public void recordNotificationExtractsSenderTextAndReplyAction() {
        Notification notification = messageNotification("김해란", "오늘 7시에 봐요", true);
        NotificationStore.Entry entry = NotificationStore.recordNotification(notification,
                "com.kakao.talk", "카카오톡", "0|com.kakao.talk|1|null|1000", 5_000L);
        assertNotNull(entry);
        assertEquals("김해란", entry.sender);
        assertEquals("오늘 7시에 봐요", entry.text);
        assertTrue("답장 액션(RemoteInput)을 찾아야 한다", entry.canReply());
        assertEquals("reply_key", entry.replyInput.getResultKey());
        assertNotNull(entry.replyIntent);
    }

    @Test
    public void groupSummaryAndOngoingNotificationsAreIgnored() {
        Notification summary = new NotificationCompat.Builder(app, "test")
                .setSmallIcon(android.R.drawable.ic_dialog_email)
                .setContentTitle("카카오톡")
                .setContentText("새 메시지 2개")
                .setGroupSummary(true)
                .build();
        assertNull("묶음 요약은 저장하지 않는다", NotificationStore.recordNotification(summary,
                "com.kakao.talk", "카카오톡", "summary", 1L));

        Notification ongoing = new NotificationCompat.Builder(app, "test")
                .setSmallIcon(android.R.drawable.ic_dialog_email)
                .setContentTitle("통화 중")
                .setContentText("01:23")
                .setOngoing(true)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .build();
        assertNull("계속 떠 있는 알림은 저장하지 않는다", NotificationStore.recordNotification(ongoing,
                "com.kakao.talk", "카카오톡", "ongoing", 1L));
        assertFalse(NotificationStore.isMessageNotification("com.kakao.talk", summary));
    }

    @Test
    public void nonMessengerWithoutMessageCategoryIsIgnored() {
        Notification settings = new NotificationCompat.Builder(app, "test")
                .setSmallIcon(android.R.drawable.ic_dialog_email)
                .setContentTitle("설정")
                .setContentText("업데이트")
                .build();
        assertNull(NotificationStore.recordNotification(settings, "com.android.settings",
                "설정", "s", 1L));

        Notification direct = new NotificationCompat.Builder(app, "test")
                .setSmallIcon(android.R.drawable.ic_dialog_email)
                .setContentTitle("이벤트")
                .setContentText("새 소식")
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .build();
        assertNotNull("CATEGORY_MESSAGE 면 저장", NotificationStore.recordNotification(direct,
                "com.example.chat", "채팅", "d", 1L));
    }

    @Test
    public void messagingStyleFallsBackToLastMessageText() {
        NotificationCompat.MessagingStyle style = new NotificationCompat.MessagingStyle("나")
                .addMessage("먼저 온 메시지", 1_000L, "김해란")
                .addMessage("마지막 메시지", 2_000L, "김해란");
        Notification notification = new NotificationCompat.Builder(app, "test")
                .setSmallIcon(android.R.drawable.ic_dialog_email)
                .setStyle(style)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .build();
        // EXTRA_TEXT 가 비어 있어도 EXTRA_MESSAGES 의 마지막 메시지를 읽는다.
        notification.extras.remove(Notification.EXTRA_TEXT);
        assertEquals("마지막 메시지", NotificationStore.extractText(notification));
    }

    @Test
    public void choiceOnlyRemoteInputIsNotUsedForFreeTextReply() {
        RemoteInput choiceOnly = new RemoteInput.Builder("choice")
                .setAllowFreeFormInput(false)
                .setChoices(new CharSequence[]{"예", "아니오"})
                .build();
        @SuppressWarnings("deprecation")
        Notification.Action action = new Notification.Action.Builder(
                android.R.drawable.ic_menu_send, "답", replyPendingIntent())
                .addRemoteInput(choiceOnly)
                .build();
        Notification notification = new Notification.Builder(app, "test")
                .setSmallIcon(android.R.drawable.ic_dialog_email)
                .setContentTitle("김해란")
                .setContentText("갈래?")
                .setCategory(Notification.CATEGORY_MESSAGE)
                .addAction(action)
                .build();
        assertNull("선택지 전용 RemoteInput 은 자유 답장으로 쓰지 않는다",
                NotificationStore.findReplyAction(notification));
    }

    // ---- 3. read_recent_notifications ----

    @Test
    public void readRecentJsonListsUnreadNewestFirstWithIndex() throws Exception {
        NotificationStore.record("sms|1", "com.samsung.android.messaging", "문자", "010-1234-5678",
                "내일 시간 돼?", 10_000L, null, null);
        NotificationStore.record("kakao|1", "com.kakao.talk", "카카오톡", "김해란",
                "오늘 7시에 봐요", 20_000L, null, null);

        JSONObject out = new JSONObject(NotificationStore.readRecentJson(app, new JSONObject()));
        assertTrue(out.getBoolean("ok"));
        assertEquals(2, out.getInt("count"));
        JSONObject first = out.getJSONArray("notifications").getJSONObject(0);
        assertEquals(1, first.getInt("index"));
        assertEquals("카카오톡", first.getString("app"));
        assertEquals("김해란", first.getString("sender"));
        assertEquals("오늘 7시에 봐요", first.getString("text"));
        assertEquals(2, out.getJSONArray("notifications").getJSONObject(1).getInt("index"));

        // 앱 필터: index 는 안 읽은 전체 목록의 번호 그대로다.
        JSONObject filtered = new JSONObject(NotificationStore.readRecentJson(app,
                new JSONObject().put("app", "카톡")));
        assertEquals(1, filtered.getInt("count"));
        assertEquals("김해란", filtered.getJSONArray("notifications").getJSONObject(0)
                .getString("sender"));
        assertEquals(1, filtered.getJSONArray("notifications").getJSONObject(0).getInt("index"));

        JSONObject smsOnly = new JSONObject(NotificationStore.readRecentJson(app,
                new JSONObject().put("app", "문자")));
        assertEquals(1, smsOnly.getInt("count"));
        assertEquals(2, smsOnly.getJSONArray("notifications").getJSONObject(0).getInt("index"));

        JSONObject limited = new JSONObject(NotificationStore.readRecentJson(app,
                new JSONObject().put("limit", 1)));
        assertEquals(1, limited.getInt("count"));
    }

    @Test
    public void readRecentJsonFailsWithoutNotificationAccess() throws Exception {
        enableNotificationAccess(false);
        JSONObject out = new JSONObject(NotificationStore.readRecentJson(app, new JSONObject()));
        assertFalse(out.getBoolean("ok"));
        assertEquals("notification_access_not_granted", out.getString("error"));
        assertTrue(out.getString("message").contains("알림 접근"));
    }

    // ---- 4. reply_notification ----

    @Test
    public void replyNotificationSendsRemoteInputResultAndMarksReplied() throws Exception {
        Notification notification = messageNotification("김해란", "오늘 7시에 봐요", true);
        NotificationStore.Entry entry = NotificationStore.recordNotification(notification,
                "com.kakao.talk", "카카오톡", "0|com.kakao.talk|1|null|1000", 5_000L);
        assertNotNull(entry);

        JSONObject listed = new JSONObject(NotificationStore.readRecentJson(app, new JSONObject()));
        assertTrue(listed.getJSONArray("notifications").getJSONObject(0).getBoolean("can_reply"));

        JSONObject out = new JSONObject(NotificationStore.replyJson(app,
                new JSONObject().put("index", 1).put("message", "네 7시에 봐요")));
        assertTrue(out.getBoolean("ok"));
        assertTrue(out.getBoolean("replied"));
        assertEquals("김해란", out.getString("sender"));
        assertEquals("네 7시에 봐요", out.getString("message"));

        // PendingIntent 로 답장이 전송됐는지 확인한다.
        Intent sent = Shadows.shadowOf(entry.replyIntent).getSavedIntent();
        assertNotNull("답장 PendingIntent 가 전송돼야 한다", sent);
        // fill-in Intent 에 RemoteInput 결과(resultKey → 답장 내용)가 실리는지 확인한다.
        Intent fillIn = NotificationStore.buildReplyFillIn(entry.replyInput, "네 7시에 봐요");
        Bundle results = RemoteInput.getResultsFromIntent(fillIn);
        assertNotNull("RemoteInput 결과 번들", results);
        assertEquals("네 7시에 봐요", results.getCharSequence("reply_key").toString());

        // 답장한 알림은 안 읽은 목록에서 빠진다.
        JSONObject after = new JSONObject(NotificationStore.readRecentJson(app, new JSONObject()));
        assertEquals(0, after.getInt("count"));

        // 같은 알림 id 로 다시 답장하면 already_replied.
        JSONObject again = new JSONObject(NotificationStore.replyJson(app,
                new JSONObject().put("id", entry.id).put("message", "또 보냄")));
        assertFalse(again.getBoolean("ok"));
        assertEquals("already_replied", again.getString("error"));
    }

    @Test
    public void replyBySenderFindsMatchingNotification() throws Exception {
        Notification notification = messageNotification("김해란", "내일 볼까?", true);
        NotificationStore.recordNotification(notification, "com.kakao.talk", "카카오톡",
                "0|com.kakao.talk|2|null|1000", 5_000L);

        JSONObject out = new JSONObject(NotificationStore.replyJson(app,
                new JSONObject().put("sender", "해란").put("message", "좋아 내일 봐")));
        assertTrue(out.toString(), out.getBoolean("ok"));
        assertEquals("김해란", out.getString("sender"));
    }

    @Test
    public void replyWithoutReplyActionReturnsNoReplyAction() throws Exception {
        Notification notification = messageNotification("김해란", "답장 못 하는 알림", false);
        NotificationStore.recordNotification(notification, "com.kakao.talk", "카카오톡",
                "k", 5_000L);

        JSONObject out = new JSONObject(NotificationStore.replyJson(app,
                new JSONObject().put("index", 1).put("message", "답장")));
        assertFalse(out.getBoolean("ok"));
        assertEquals("no_reply_action", out.getString("error"));
    }

    @Test
    public void replyWithEmptyMessageOrUnknownTargetFails() throws Exception {
        JSONObject empty = new JSONObject(NotificationStore.replyJson(app,
                new JSONObject().put("index", 1).put("message", "   ")));
        assertEquals("no_message", empty.getString("error"));

        JSONObject missing = new JSONObject(NotificationStore.replyJson(app,
                new JSONObject().put("index", 1).put("message", "안녕")));
        assertFalse(missing.getBoolean("ok"));
        assertEquals("not_found", missing.getString("error"));
    }

    @Test
    public void removedNotificationIsDroppedUnlessNewerArrived() {
        NotificationStore.record("kakao|1", "com.kakao.talk", "카카오톡", "김해란", "옛 메시지",
                1_000L, null, null);
        NotificationStore.record("kakao|1", "com.kakao.talk", "카카오톡", "김해란", "새 메시지",
                2_000L, null, null);
        // 옛 알림 제거 이벤트(postTime 1000)로 새 알림(2000)을 잃지 않는다.
        NotificationStore.onNotificationRemoved("kakao|1", 1_000L);
        assertEquals(1, NotificationStore.entries().size());
        assertEquals("새 메시지", NotificationStore.entries().get(0).text);

        NotificationStore.onNotificationRemoved("kakao|1", 2_000L);
        assertEquals(0, NotificationStore.entries().size());
    }

    // ---- 5. 시간 표기 ----

    @Test
    public void formatTimeShowsTodayYesterdayOrDate() {
        long now = CalendarHelper.parseSeoulMillis("2026-12-23T15:00:00+09:00");
        long tenMinAgo = now - 10L * 60L * 1000L;
        assertEquals("오늘 14:50", NotificationStore.formatTime(tenMinAgo, now));
        long yesterday = CalendarHelper.parseSeoulMillis("2026-12-22T09:05:00+09:00");
        assertEquals("어제 09:05", NotificationStore.formatTime(yesterday, now));
        long older = CalendarHelper.parseSeoulMillis("2026-12-20T20:30:00+09:00");
        assertEquals("12-20 20:30", NotificationStore.formatTime(older, now));
    }
}
