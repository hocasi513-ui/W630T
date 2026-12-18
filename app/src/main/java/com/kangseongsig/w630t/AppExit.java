package com.kangseongsig.w630t;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;

import java.lang.ref.WeakReference;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 0.7.1 — [⏻ 앱 완전 종료] 가 열려 있는 모든 화면을 한 번에 닫을 수 있게 하는 목록.
 *
 * <p>서비스는 액티비티를 직접 finish 할 수 없어서, 화면이 뜰 때( onCreate ) 자신을 여기에 걸어 두고
 * 서비스가 {@link #finishAll()} 을 부르면 모두 {@link Activity#finishAffinity()} 로 닫힌다.
 * 화면이 사라질 때( onDestroy ) 스스로 뺀다. 약한 참조라 화면이 새도 액티비티를 붙잡지 않는다.
 */
public final class AppExit {

    /** 서비스 → 화면: 앱을 완전히 닫으라는 알림(브로드캐스트로도 함께 보낸다). */
    public static final String ACTION_FULL_EXIT = "com.kangseongsig.w630t.action.FULL_EXIT";

    private static final List<WeakReference<Activity>> screens = new CopyOnWriteArrayList<>();

    private AppExit() {
    }

    public static void attach(Activity activity) {
        if (activity == null) {
            return;
        }
        detach(activity);
        screens.add(new WeakReference<>(activity));
    }

    public static void detach(Activity activity) {
        if (activity == null) {
            return;
        }
        for (WeakReference<Activity> reference : screens) {
            Activity item = reference.get();
            if (item == null || item == activity) {
                screens.remove(reference);
            }
        }
    }

    /** 지금 열려 있는(살아 있는) 화면 수. 테스트·로그용. */
    public static int screenCount() {
        int count = 0;
        for (WeakReference<Activity> reference : screens) {
            Activity item = reference.get();
            if (item != null && !item.isFinishing()) {
                count++;
            }
        }
        return count;
    }

    /** 열려 있는 화면을 모두 닫는다. 어느 스레드에서 불러도 메인에서 실행된다. */
    public static void finishAll() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            finishAllNow();
            return;
        }
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override
            public void run() {
                finishAllNow();
            }
        });
    }

    private static void finishAllNow() {
        for (WeakReference<Activity> reference : screens) {
            Activity activity = reference.get();
            screens.remove(reference);
            if (activity == null || activity.isFinishing()) {
                continue;
            }
            try {
                activity.finishAffinity();
            } catch (Exception ignored) {
                try {
                    activity.finish();
                } catch (Exception ignoredAgain) {
                }
            }
        }
        screens.clear();
    }
}
