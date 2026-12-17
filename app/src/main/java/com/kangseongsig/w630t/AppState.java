package com.kangseongsig.w630t;

/**
 * 앱 화면이 지금 사용자에게 보이는지 여부. 화면이 보일 때는 지도/음악 앱을 바로 열고,
 * 화면이 꺼져 있으면 안드로이드의 백그라운드 실행 제한 때문에 알림으로 대신 띄운다.
 */
public final class AppState {

    private static volatile boolean visible = false;

    private AppState() {
    }

    public static void setVisible(boolean value) {
        visible = value;
    }

    public static boolean isVisible() {
        return visible;
    }
}
