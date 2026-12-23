package com.kangseongsig.w630t;

import android.app.Notification;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * 카카오톡·문자 등 메신저 알림을 안경으로 읽어 준다.
 * 사용자가 안드로이드 설정에서 이 앱의 "알림 접근"을 허용해야만 알림이 들어온다.
 */
public class GlassesNotificationListener extends NotificationListenerService {

    private static final String TAG = "NotifReader";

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

    private static TtsReader reader;
    private static String lastKey = "";
    private static long lastTime = 0L;

    @Override
    public void onCreate() {
        super.onCreate();
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (sbn == null) {
            return;
        }
        try {
            handle(sbn);
        } catch (Exception e) {
            Log.w(TAG, "handle failed", e);
        }
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
        if (sbn == null) {
            return;
        }
        try {
            // 1.1.0 — 사용자가 읽었거나 지운 알림은 최근 목록에서 뺀다(답장 목록이 실제로 남은 알림과 맞게).
            NotificationStore.onNotificationRemoved(sbn.getKey(), sbn.getPostTime());
        } catch (Exception e) {
            Log.w(TAG, "onNotificationRemoved failed", e);
        }
    }

    private void handle(StatusBarNotification sbn) {
        Notification notification = sbn.getNotification();
        if (notification == null) {
            return;
        }

        String packageName = sbn.getPackageName();
        if (packageName == null || packageName.equals(getPackageName())) {
            return;
        }
        boolean isMessage = Notification.CATEGORY_MESSAGE.equals(notification.category)
                || MESSENGER_PACKAGES.contains(packageName);
        if (!isMessage) {
            return;
        }

        String appName = appLabel(packageName);
        // 1.1.0 — "알림 읽어주기" 설정과 상관없이 최근 알림을 메모리에 보관한다.
        // (대화 중 "안 읽은 카톡 알려줘"·"답장해줘" 같은 음성 요청에 read_recent_notifications 로 답한다)
        NotificationStore.recordNotification(notification, packageName, appName,
                sbn.getKey(), sbn.getPostTime());

        if (!Prefs.readNotifications(this)) {
            return;
        }

        Bundle extras = notification.extras;
        if (extras == null) {
            return;
        }
        CharSequence titleChars = extras.getCharSequence(Notification.EXTRA_TITLE);
        CharSequence textChars = extras.getCharSequence(Notification.EXTRA_TEXT);
        String title = titleChars == null ? "" : titleChars.toString().trim();
        String text = textChars == null ? "" : textChars.toString().trim();
        if (title.isEmpty() && text.isEmpty()) {
            return;
        }

        String key = packageName + "|" + title + "|" + text;
        long now = System.currentTimeMillis();
        if (key.equals(lastKey) && now - lastTime < 10_000L) {
            return;
        }
        lastKey = key;
        lastTime = now;

        String spoken = String.format(getString(R.string.tts_prefix), appName,
                title.isEmpty() ? text : (title + ". " + text));
        Log.i(TAG, "reading notification from " + packageName);
        reader().speak(spoken);
    }

    private String appLabel(String packageName) {
        if (packageName == null) {
            return "알림";
        }
        switch (packageName) {
            case "com.kakao.talk":
                return "카카오톡";
            case "com.android.mms":
            case "com.google.android.apps.messaging":
            case "com.samsung.android.messaging":
                return "문자";
            case "org.telegram.messenger":
                return "텔레그램";
            case "com.whatsapp":
                return "왓츠앱";
            case "jp.naver.line.android":
                return "라인";
            case "com.nhn.android.band":
                return "밴드";
            default:
                try {
                    CharSequence label = getPackageManager()
                            .getApplicationLabel(getPackageManager().getApplicationInfo(packageName, 0));
                    return label == null ? "알림" : label.toString();
                } catch (Exception e) {
                    return "알림";
                }
        }
    }

    private TtsReader reader() {
        if (reader == null) {
            reader = new TtsReader(this);
        }
        return reader;
    }

    @Override
    public void onDestroy() {
        if (reader != null) {
            reader.shutdown();
            reader = null;
        }
        super.onDestroy();
    }
}
