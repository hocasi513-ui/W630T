package com.kangseongsig.w630t;

/**
 * 앱 화면이 지금 사용자에게 보이는지 여부. 화면이 보일 때는 지도/음악 앱을 바로 열고,
 * 화면이 꺼져 있으면 안드로이드의 백그라운드 실행 제한 때문에 알림으로 대신 띄운다.
 *
 * 어떤 화면이 앞에 있는지도 함께 기억한다. 음성 명령으로 통역 화면을 열 때
 * 이미 통역 화면이면 또 열지 않고, 통역 화면에 있었는데 모드가 바뀌면
 * 그 화면이 스스로 메인으로 돌아가게 하는 데 쓴다.
 */
public final class AppState {

    public static final String SCREEN_MAIN = "main";
    public static final String SCREEN_INTERPRETER = "interpreter";

    private static volatile boolean visible = false;
    private static volatile String screen = "";

    private AppState() {
    }

    public static void setVisible(boolean value) {
        visible = value;
    }

    public static boolean isVisible() {
        return visible;
    }

    /** 지금 앞에 있는 화면 이름. 모르면 빈 문자열. */
    public static void setScreen(String name) {
        screen = name == null ? "" : name;
    }

    public static String screen() {
        return screen;
    }

    /** 그 화면이 아직 앞에 있을 때만 지운다(다른 화면이 이미 앞에 있으면 그대로 둔다). */
    public static void clearScreen(String name) {
        if (name != null && name.equals(screen)) {
            screen = "";
        }
    }
}
