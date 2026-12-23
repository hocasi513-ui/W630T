package com.kangseongsig.w630t;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Parcelable;

import androidx.core.app.NotificationManagerCompat;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;

/**
 * 1.1.0 — 카카오톡·문자 등 메신저 알림을 메모리에 안전하게 모아 두고,
 * Gemini Live 도구(read_recent_notifications / reply_notification)가 읽거나
 * RemoteInput + PendingIntent 로 바로 답장을 보내는 저장소.
 *
 * <p>최근 알림은 최대 {@link #MAX_ENTRIES}(20)건, 최신순으로 보관하며 앱 프로세스 밖으로
 * 내보내지 않는다. 답장은 사용자가 알림에 답장을 달았을 때만 성공한다.
 */
public final class NotificationStore {

    private static final String TAG = "NotificationStore";

    /** 기억해 두는 최근 알림 최대 수. */
    public static final int MAX_ENTRIES = 20;

    private static final Object LOCK = new Object();
    private static final List<Entry> ENTRIES = new ArrayList<>();
    private static long nextId = 1L;

    /** 알림을 읽어주거나(읽어주기) 무시하는 메신저 패키지. */
    private static final Set<String> MESSENGER_PACKAGES = new HashSet<>(Arrays.asList(
            "com.kakao.talk",
            "com.android.mms",
            "com.google.android.apps.messaging",
            "com.samsung.android.messaging",
            "org.telegram.messenger",
            "com.whatsapp",
            "jp.naver.line.android",
            "com.nhn.android.band"
    ));

    private static final TimeZone KST = TimeZone.getTimeZone("Asia/Seoul");

    private NotificationStore() {
    }

    /** 보관 중인 알림 한 건. 답장에 쓸 PendingIntent·RemoteInput 을 함께 들고 있다. */
    public static final class Entry {
        public final long id;
        public final String key;
        public final String packageName;
        public final String appName;
        public final String sender;
        public final String text;
        public final long postedAt;
        public final PendingIntent replyIntent;
        public final RemoteInput replyInput;
        public volatile boolean replied;

        Entry(long id, String key, String packageName, String appName, String sender,
              String text, long postedAt, PendingIntent replyIntent, RemoteInput replyInput) {
            this.id = id;
            this.key = key;
            this.packageName = packageName;
            this.appName = appName;
            this.sender = sender;
            this.text = text;
            this.postedAt = postedAt;
            this.replyIntent = replyIntent;
            this.replyInput = replyInput;
            this.replied = false;
        }

        public boolean canReply() {
            return replyIntent != null && replyInput != null;
        }
    }

    /** 알림의 답장 액션에서 찾은 PendingIntent 와 RemoteInput. */
    public static final class ReplyAction {
        public final PendingIntent pendingIntent;
        public final RemoteInput remoteInput;

        ReplyAction(PendingIntent pendingIntent, RemoteInput remoteInput) {
            this.pendingIntent = pendingIntent;
            this.remoteInput = remoteInput;
        }
    }

    // ---- 저장 ----

    /** 테스트·초기화용: 보관 중인 알림을 모두 비운다. */
    public static void clear() {
        synchronized (LOCK) {
            ENTRIES.clear();
            nextId = 1L;
        }
    }

    /** 메신저 패키지인지. */
    public static boolean isMessengerPackage(String packageName) {
        return packageName != null && MESSENGER_PACKAGES.contains(packageName);
    }

    /** 문자(SMS/MMS) 패키지인지. */
    static boolean isSmsPackage(String packageName) {
        return "com.android.mms".equals(packageName)
                || "com.google.android.apps.messaging".equals(packageName)
                || "com.samsung.android.messaging".equals(packageName);
    }

    /**
     * 알림을 읽을 만한 메신저/SMS 알림인지. 묶음 요약(group summary)이나
     * 계속 떠 있는(ongoing) 알림은 실제 대화 알림이 아니므로 제외한다.
     */
    public static boolean isMessageNotification(String packageName, Notification notification) {
        if (packageName == null || notification == null) {
            return false;
        }
        if ((notification.flags & Notification.FLAG_GROUP_SUMMARY) != 0) {
            return false;
        }
        if ((notification.flags & Notification.FLAG_ONGOING_EVENT) != 0) {
            return false;
        }
        return Notification.CATEGORY_MESSAGE.equals(notification.category)
                || isMessengerPackage(packageName);
    }

    /** 보낸 사람(알림 제목). */
    public static String extractSender(Notification notification) {
        if (notification == null || notification.extras == null) {
            return "";
        }
        CharSequence title = notification.extras.getCharSequence(Notification.EXTRA_TITLE);
        return title == null ? "" : title.toString().trim();
    }

    /** 알림 본문. EXTRA_TEXT → EXTRA_BIG_TEXT → MessagingStyle 메시지들 → InboxStyle 줄 순서로 읽는다. */
    public static String extractText(Notification notification) {
        if (notification == null || notification.extras == null) {
            return "";
        }
        Bundle extras = notification.extras;
        CharSequence text = extras.getCharSequence(Notification.EXTRA_TEXT);
        if (isBlank(text)) {
            text = extras.getCharSequence(Notification.EXTRA_BIG_TEXT);
        }
        if (isBlank(text)) {
            text = lastMessagingStyleText(extras);
        }
        if (isBlank(text)) {
            CharSequence[] lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
            if (lines != null && lines.length > 0) {
                for (int i = lines.length - 1; i >= 0; i--) {
                    if (!isBlank(lines[i])) {
                        text = lines[i];
                        break;
                    }
                }
            }
        }
        return text == null ? "" : text.toString().trim();
    }

    private static boolean isBlank(CharSequence value) {
        return value == null || value.toString().trim().isEmpty();
    }

    /** MessagingStyle(EXTRA_MESSAGES)의 마지막 메시지 본문. */
    private static CharSequence lastMessagingStyleText(Bundle extras) {
        try {
            if (!extras.containsKey(Notification.EXTRA_MESSAGES)) {
                return null;
            }
            Parcelable[] messages = extras.getParcelableArray(Notification.EXTRA_MESSAGES);
            if (messages == null) {
                return null;
            }
            for (int i = messages.length - 1; i >= 0; i--) {
                if (!(messages[i] instanceof Bundle)) {
                    continue;
                }
                Bundle message = (Bundle) messages[i];
                CharSequence text = message.getCharSequence(Notification.EXTRA_TEXT);
                if (isBlank(text)) {
                    text = message.getCharSequence("text");
                }
                if (!isBlank(text)) {
                    return text;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * 알림의 답장 액션(RemoteInput 을 가진 액션)을 찾는다. 없으면 null.
     * 카카오톡·삼성 메시지·구글 메시지는 직접 답장 액션에 RemoteInput 이 붙어 있다.
     */
    public static ReplyAction findReplyAction(Notification notification) {
        if (notification == null || notification.actions == null) {
            return null;
        }
        for (Notification.Action action : notification.actions) {
            if (action == null || action.actionIntent == null) {
                continue;
            }
            RemoteInput[] inputs;
            try {
                inputs = action.getRemoteInputs();
            } catch (Throwable error) {
                inputs = null;
            }
            if (inputs == null || inputs.length == 0) {
                continue;
            }
            for (RemoteInput input : inputs) {
                if (input == null || input.getResultKey() == null
                        || input.getResultKey().trim().isEmpty()) {
                    continue;
                }
                // 선택지(예/아니오)만 있는 답장은 자유 입력이 안 되므로 건너뛴다.
                if (!input.getAllowFreeFormInput()
                        && input.getChoices() != null && input.getChoices().length > 0) {
                    continue;
                }
                return new ReplyAction(action.actionIntent, input);
            }
        }
        return null;
    }

    /**
     * NotificationListenerService 가 받은 알림 한 건을 저장한다.
     * 메신저/SMS 가 아니거나 본문이 없으면 저장하지 않고 null 을 돌려준다.
     */
    public static Entry recordNotification(Notification notification, String packageName,
                                           String appName, String key, long postedAt) {
        if (notification == null || packageName == null) {
            return null;
        }
        if (!isMessageNotification(packageName, notification)) {
            return null;
        }
        String sender = extractSender(notification);
        String text = extractText(notification);
        if (sender.isEmpty() && text.isEmpty()) {
            return null;
        }
        ReplyAction reply = findReplyAction(notification);
        return record(key == null ? packageName + "|" + sender : key, packageName, appName,
                sender, text, postedAt, reply == null ? null : reply.pendingIntent,
                reply == null ? null : reply.remoteInput);
    }

    /** 같은 key(같은 대화)의 이전 알림은 지우고 맨 앞에 새로 넣는다. 최대 20건 유지. */
    public static Entry record(String key, String packageName, String appName, String sender,
                               String text, long postedAt, PendingIntent replyIntent,
                               RemoteInput replyInput) {
        if (text == null || text.trim().isEmpty()) {
            return null;
        }
        String safeKey = key == null ? (packageName + "|" + sender) : key;
        synchronized (LOCK) {
            for (Iterator<Entry> it = ENTRIES.iterator(); it.hasNext(); ) {
                Entry old = it.next();
                if (safeKey.equals(old.key)) {
                    it.remove();
                }
            }
            Entry entry = new Entry(nextId++, safeKey, packageName == null ? "" : packageName,
                    appName == null ? "" : appName, sender == null ? "" : sender,
                    text.trim(), postedAt, replyIntent, replyInput);
            ENTRIES.add(0, entry);
            while (ENTRIES.size() > MAX_ENTRIES) {
                ENTRIES.remove(ENTRIES.size() - 1);
            }
            return entry;
        }
    }

    /**
     * 알림이 사라졌을 때(사용자가 읽었거나 지웠을 때). 같은 알림보다 새로 온 알림이 있으면
     * 건드리지 않는다(업데이트 중 옛 알림 제거 이벤트로 새 알림을 잃지 않게).
     */
    public static void onNotificationRemoved(String key, long postTime) {
        if (key == null) {
            return;
        }
        synchronized (LOCK) {
            for (Iterator<Entry> it = ENTRIES.iterator(); it.hasNext(); ) {
                Entry entry = it.next();
                if (key.equals(entry.key) && (postTime <= 0 || entry.postedAt <= postTime)) {
                    it.remove();
                }
            }
        }
    }

    // ---- 조회 ----

    /** 최신순 전체 목록(복사본). */
    public static List<Entry> entries() {
        synchronized (LOCK) {
            return new ArrayList<>(ENTRIES);
        }
    }

    /** 아직 답장하지 않은(안 읽은) 알림, 최신순. */
    public static List<Entry> unread() {
        synchronized (LOCK) {
            return unreadLocked();
        }
    }

    private static List<Entry> unreadLocked() {
        List<Entry> list = new ArrayList<>();
        for (Entry entry : ENTRIES) {
            if (!entry.replied) {
                list.add(entry);
            }
        }
        return list;
    }

    /** 알림 접근 권한이 이 앱에 허용돼 있는지. */
    public static boolean isAccessGranted(Context context) {
        if (context == null) {
            return false;
        }
        try {
            return NotificationManagerCompat.getEnabledListenerPackages(context)
                    .contains(context.getPackageName());
        } catch (Throwable error) {
            return false;
        }
    }

    // ---- Gemini Live 도구: read_recent_notifications ----

    /**
     * 최근 알림 목록을 JSON 문자열로 돌려준다.
     * index 는 "안 읽은 알림 목록(최신순)"에서의 1부터 시작하는 번호라 필터와 상관없이
     * reply_notification(index=…) 와 같은 번호를 가리킨다.
     */
    public static String readRecentJson(Context context, JSONObject args) {
        try {
            if (!isAccessGranted(context)) {
                return errorJson("notification_access_not_granted",
                        "알림 접근 권한이 없습니다. 메인 화면의 [알림 접근 설정]에서 '에어 보이스 AI'를 켜 주세요.");
            }
            int limit = args == null ? 10 : args.optInt("limit", 10);
            if (limit <= 0) {
                limit = 10;
            }
            limit = Math.min(limit, MAX_ENTRIES);
            String app = args == null ? "" : args.optString("app", "");
            boolean unreadOnly = args == null || !args.has("unread_only")
                    || args.optBoolean("unread_only", true);

            List<Entry> snapshot;
            synchronized (LOCK) {
                snapshot = new ArrayList<>(ENTRIES);
            }
            long now = System.currentTimeMillis();
            JSONArray array = new JSONArray();
            int index = 0;
            for (Entry entry : snapshot) {
                if (entry.replied) {
                    continue;
                }
                index++; // index 는 안 읽은 알림 전체(최신순)에서의 번호
                if (unreadOnly && entry.replied) {
                    continue;
                }
                if (!matchesApp(entry, app)) {
                    continue;
                }
                JSONObject item = new JSONObject();
                item.put("index", index);
                item.put("id", entry.id);
                item.put("app", entry.appName);
                item.put("sender", entry.sender);
                item.put("text", entry.text);
                item.put("time", formatTime(entry.postedAt, now));
                item.put("age_minutes", entry.postedAt > 0
                        ? Math.max(0L, (now - entry.postedAt) / 60000L) : -1L);
                item.put("can_reply", entry.canReply());
                item.put("replied", entry.replied);
                array.put(item);
                if (array.length() >= limit) {
                    break;
                }
            }
            JSONObject out = new JSONObject();
            out.put("ok", true);
            out.put("count", array.length());
            out.put("notifications", array);
            if (array.length() == 0) {
                out.put("message", "최근 알림이 없습니다.");
            }
            return out.toString();
        } catch (Exception error) {
            return errorJson("error", String.valueOf(error.getMessage()));
        }
    }

    private static boolean matchesApp(Entry entry, String filter) {
        if (filter == null || filter.trim().isEmpty()) {
            return true;
        }
        String compact = compact(filter);
        if (compact.isEmpty()) {
            return true;
        }
        if (compact.contains("카톡") || compact.contains("카카오")) {
            return "com.kakao.talk".equals(entry.packageName);
        }
        if (compact.contains("문자") || compact.contains("SMS") || compact.contains("MMS")) {
            return isSmsPackage(entry.packageName);
        }
        String app = compact(entry.appName);
        String pkg = compact(entry.packageName);
        return app.contains(compact) || compact.contains(app) || pkg.contains(compact);
    }

    private static String compact(String value) {
        if (value == null) {
            return "";
        }
        String upper = value.trim().toUpperCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder(upper.length());
        for (int i = 0; i < upper.length(); i++) {
            char c = upper.charAt(i);
            if (Character.isLetterOrDigit(c)) {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /** "오늘 14:02" · "어제 14:02" · "12-22 14:02" (한국 시간). */
    static String formatTime(long postedAt, long now) {
        if (postedAt <= 0) {
            return "";
        }
        SimpleDateFormat day = new SimpleDateFormat("yyyyMMdd", Locale.KOREA);
        SimpleDateFormat hm = new SimpleDateFormat("HH:mm", Locale.KOREA);
        SimpleDateFormat md = new SimpleDateFormat("MM-dd HH:mm", Locale.KOREA);
        day.setTimeZone(KST);
        hm.setTimeZone(KST);
        md.setTimeZone(KST);
        String postedDay = day.format(new Date(postedAt));
        if (postedDay.equals(day.format(new Date(now)))) {
            return "오늘 " + hm.format(new Date(postedAt));
        }
        if (postedDay.equals(day.format(new Date(now - 24L * 60L * 60L * 1000L)))) {
            return "어제 " + hm.format(new Date(postedAt));
        }
        return md.format(new Date(postedAt));
    }

    // ---- Gemini Live 도구: reply_notification ----

    /**
     * 지정한 알림( id · index · sender 중 하나)에 답장을 보낸다.
     * RemoteInput 결과를 PendingIntent 로 보내는 안드로이드 표준 직접 답장 방식이다.
     */
    public static String replyJson(Context context, JSONObject args) {
        try {
            if (!isAccessGranted(context)) {
                return errorJson("notification_access_not_granted",
                        "알림 접근 권한이 없습니다. 메인 화면의 [알림 접근 설정]에서 '에어 보이스 AI'를 켜 주세요.");
            }
            String message = args == null ? "" : args.optString("message", "").trim();
            if (message.isEmpty()) {
                message = args == null ? "" : args.optString("text", "").trim();
            }
            if (message.isEmpty()) {
                return errorJson("no_message", "보낼 답장 내용이 비어 있습니다.");
            }
            Entry target = null;
            synchronized (LOCK) {
                if (args != null && args.has("id") && !args.isNull("id")) {
                    long id = args.optLong("id", -1L);
                    for (Entry entry : ENTRIES) {
                        if (entry.id == id) {
                            target = entry;
                            break;
                        }
                    }
                }
                if (target == null && args != null && args.has("index") && !args.isNull("index")) {
                    int index = args.optInt("index", -1);
                    List<Entry> unread = unreadLocked();
                    if (index >= 1 && index <= unread.size()) {
                        target = unread.get(index - 1);
                    }
                }
                if (target == null && args != null) {
                    String sender = args.optString("sender", "").trim();
                    if (sender.isEmpty()) {
                        sender = args.optString("to", "").trim();
                    }
                    if (!sender.isEmpty()) {
                        target = findBySenderLocked(sender);
                    }
                }
            }
            if (target == null) {
                return errorJson("not_found",
                        "답장할 알림을 찾지 못했습니다. 먼저 read_recent_notifications 로 최근 알림을 확인해 주세요.");
            }
            if (target.replied) {
                return errorJson("already_replied", "이미 답장한 알림입니다.");
            }
            if (!target.canReply()) {
                return errorJson("no_reply_action",
                        "이 알림에는 답장 기능이 없습니다. 카카오톡·문자 앱에서 직접 답장해 주세요.");
            }
            try {
                Intent fillIn = buildReplyFillIn(target.replyInput, message);
                target.replyIntent.send(context, 0, fillIn);
            } catch (PendingIntent.CanceledException canceled) {
                return errorJson("reply_canceled",
                        "알림이 이미 사라져 답장을 보내지 못했습니다.");
            } catch (SecurityException denied) {
                return errorJson("reply_denied", "답장할 권한이 없어 보내지 못했습니다.");
            } catch (Exception failed) {
                return errorJson("reply_failed",
                        "답장을 보내지 못했습니다: " + failed.getMessage());
            }
            target.replied = true;
            JSONObject out = new JSONObject();
            out.put("ok", true);
            out.put("replied", true);
            out.put("app", target.appName);
            out.put("sender", target.sender);
            out.put("message", message);
            return out.toString();
        } catch (Exception error) {
            return errorJson("error", String.valueOf(error.getMessage()));
        }
    }

    /**
     * 답장 PendingIntent 에 실어 보낼 fill-in Intent. RemoteInput 결과(resultKey → message)를
     * 안드로이드 표준 방식(ClipData + extras)으로 붙인다.
     */
    static Intent buildReplyFillIn(RemoteInput input, String message) {
        Intent fillIn = new Intent();
        Bundle results = new Bundle();
        results.putCharSequence(input.getResultKey(), message);
        RemoteInput.addResultsToIntent(new RemoteInput[]{input}, fillIn, results);
        return fillIn;
    }

    private static Entry findBySenderLocked(String sender) {
        String query = compact(sender);
        if (query.isEmpty()) {
            return null;
        }
        List<Entry> unread = unreadLocked();
        for (Entry entry : unread) {
            if (compact(entry.sender).equals(query)) {
                return entry;
            }
        }
        for (Entry entry : unread) {
            String name = compact(entry.sender);
            if (!name.isEmpty() && (name.contains(query) || query.contains(name))) {
                return entry;
            }
        }
        return null;
    }

    static String errorJson(String error, String message) {
        try {
            JSONObject out = new JSONObject();
            out.put("ok", false);
            out.put("error", error);
            if (message != null) {
                out.put("message", message);
            }
            return out.toString();
        } catch (Exception ignored) {
            return "{\"ok\":false,\"error\":\"" + error + "\"}";
        }
    }
}
