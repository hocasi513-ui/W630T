package com.kangseongsig.w630t;

import android.app.Application;
import android.util.Log;

/**
 * 앱 전역 초기화.
 *
 * 잡히지 않은 오류가 나면 내용을 파일로 남긴 뒤 원래 처리기(시스템)로 넘긴다.
 * 그래야 다음 실행 때 {@link CrashLog} 의 내용을 화면에서 볼 수 있다.
 */
public class W630tApp extends Application {

    private static final String TAG = "W630tApp";

    @Override
    public void onCreate() {
        super.onCreate();
        final Thread.UncaughtExceptionHandler previous =
                Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override
            public void uncaughtException(Thread thread, Throwable error) {
                try {
                    CrashLog.record(W630tApp.this, error);
                } catch (Throwable ignored) {
                    // 기록에 실패해도 앱 종료 처리는 계속한다.
                }
                Log.e(TAG, "예기치 못한 오류", error);
                if (previous != null) {
                    previous.uncaughtException(thread, error);
                }
            }
        });
    }
}
