package com.kangseongsig.w630t;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.provider.MediaStore;
import android.provider.Settings;
import android.util.Log;

import java.util.List;
import java.util.Locale;

/**
 * 0.6.0 — 말로 앱 열기/앱 안에서 검색하기.
 *
 * <p>"유튜브 열어줘", "카톡 켜줘", "설정 열어줘"처럼 말하면 그 앱을 열고,
 * "유튜브에서 고양이 영상 찾아줘", "네이버에서 맛집 검색해줘"처럼 말하면
 * 그 앱(없으면 웹)의 검색 결과 화면을 연다.
 *
 * <p>설치된 앱 목록은 Android 11+ 의 패키지 가시성 규칙 안에서만 본다
 * (AndroidManifest 의 {@code <queries>} 참고).
 */
public final class AppLauncher {

    private static final String TAG = "AppLauncher";

    private AppLauncher() {
    }

    /** 이름 → 흔히 부르는 말/패키지 조각. 앞에서부터 먼저 맞는 것을 쓴다. */
    private static final String[][] ALIASES = {
            {"카톡", "카카오톡", "kakao", "kakaotalk", "com.kakao.talk"},
            {"유튜브", "youtube", "com.google.android.youtube"},
            {"유튜브 뮤직", "youtube music", "com.google.android.apps.youtube.music"},
            {"네이버", "naver", "com.nhn.android.search"},
            {"네이버 지도", "naver map", "com.nhn.android.nmap"},
            {"지도", "maps", "com.google.android.apps.maps"},
            {"구글", "google", "com.google.android.googlequicksearchbox"},
            {"크롬", "chrome", "com.android.chrome"},
            {"설정", "settings", "com.android.settings"},
            {"카메라", "camera"},
            {"전화", "통화", "dialer", "phone"},
            {"문자", "메시지", "메세지", "sms", "messages"},
            {"티맵", "tmap", "com.skt.tmap.ku"},
            {"카카오맵", "kakaomap", "com.kakao.tmap"},
            {"배달의민족", "배민", "baemin", "com.sampleapp"},
            {"쿠팡", "coupang", "com.coupang.mobile"},
            {"계산기", "calculator"},
            {"시계", "알람", "clock"},
            {"갤러리", "사진", "gallery", "photos"},
            {"인스타그램", "instagram", "com.instagram.android"},
            {"페이스북", "facebook", "com.facebook.katana"},
            {"텔레그램", "telegram", "org.telegram.messenger"},
            {"당근", "당근마켓", "karrot", "com.towneers.www"},
    };

    /** 이름으로 앱을 찾아 실행 인텐트를 돌려준다. 못 찾으면 null. */
    public static Intent resolveApp(Context context, String name) {
        String key = normalize(name);
        if (key.isEmpty()) {
            return null;
        }
        Intent special = specialIntent(context, key);
        if (special != null) {
            return special;
        }
        String[] aliases = aliasesFor(key);

        PackageManager pm = context.getPackageManager();
        Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> installed;
        try {
            installed = pm.queryIntentActivities(launcher, 0);
        } catch (Exception e) {
            Log.w(TAG, "queryIntentActivities failed", e);
            return null;
        }
        ResolveInfo best = null;
        int bestScore = 0;
        for (ResolveInfo info : installed) {
            if (info.activityInfo == null) {
                continue;
            }
            String label = normalize(String.valueOf(info.loadLabel(pm)));
            String pkg = normalize(info.activityInfo.packageName);
            int score = 0;
            for (String alias : aliases) {
                String needle = normalize(alias);
                if (needle.isEmpty()) {
                    continue;
                }
                if (label.equals(needle)) {
                    score = Math.max(score, 100);
                } else if (label.contains(needle)) {
                    score = Math.max(score, 80);
                } else if (pkg.equals(needle)) {
                    score = Math.max(score, 90);
                } else if (pkg.contains(needle) && needle.length() >= 4) {
                    score = Math.max(score, 60);
                }
            }
            if (score == 0) {
                continue;
            }
            if (score > bestScore) {
                bestScore = score;
                best = info;
            }
        }
        if (best == null) {
            return null;
        }
        Intent intent = new Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setClassName(best.activityInfo.packageName, best.activityInfo.name);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        return intent;
    }

    /**
     * 앱 안에서(없으면 웹에서) 검색하는 인텐트.
     * service 는 youtube·naver·google·coupang 등 자유롭게 오고, 모르는 이름이면 구글 검색으로 간다.
     */
    public static Intent resolveSearch(Context context, String service, String query) {
        String key = normalize(service);
        String encoded = Uri.encode(query == null ? "" : query.trim());
        if (encoded.isEmpty()) {
            return null;
        }
        String url;
        String pkg = null;
        if (key.contains("유튜브") || key.contains("youtube")) {
            url = "https://www.youtube.com/results?search_query=" + encoded;
            pkg = "com.google.android.youtube";
        } else if (key.contains("네이버") || key.contains("naver")) {
            url = "https://m.search.naver.com/search.naver?query=" + encoded;
            pkg = "com.nhn.android.search";
        } else if (key.contains("카카오") || key.contains("다음") || key.contains("daum")) {
            url = "https://search.daum.net/search?q=" + encoded;
            pkg = null;
        } else if (key.contains("쿠팡") || key.contains("coupang")) {
            url = "https://www.coupang.com/np/search?q=" + encoded;
            pkg = "com.coupang.mobile";
        } else if (key.contains("지도") || key.contains("맵") || key.contains("map")) {
            url = "https://map.naver.com/p/search/" + encoded;
            pkg = "com.nhn.android.nmap";
        } else if (key.contains("카톡") || key.contains("kakao")) {
            // 카카오톡에는 검색 인텐트가 없어서 열어 주기만 한다.
            return null;
        } else {
            url = "https://www.google.com/search?q=" + encoded;
        }
        Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        String target = pkg != null && isInstalled(context, pkg) ? pkg : null;
        if (target != null) {
            intent.setPackage(target);
        }
        return intent;
    }

    /** 웹 브라우저로 확실히 열리는 검색 인텐트(앱이 없을 때의 대비책). */
    public static Intent webSearch(String query) {
        String encoded = Uri.encode(query == null ? "" : query.trim());
        Intent intent = new Intent(Intent.ACTION_VIEW,
                Uri.parse("https://www.google.com/search?q=" + encoded));
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return intent;
    }

    private static boolean isInstalled(Context context, String pkg) {
        try {
            context.getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** 전화·문자·설정·카메라처럼 전용 인텐트가 있는 것은 그쪽이 더 정확하다. */
    private static Intent specialIntent(Context context, String key) {
        if (key.equals("전화") || key.contains("통화") || key.contains("dialer") || key.contains("phone")) {
            Intent intent = new Intent(Intent.ACTION_DIAL);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            return intent;
        }
        if (key.equals("문자") || key.contains("메시지") || key.contains("메세지") || key.contains("sms")) {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse("sms:"));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            return intent;
        }
        if (key.contains("설정") || key.contains("settings")) {
            Intent intent = new Intent(Settings.ACTION_SETTINGS);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            return intent;
        }
        if (key.contains("카메라") || key.contains("camera")) {
            Intent intent = new Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            return intent;
        }
        return null;
    }

    private static String[] aliasesFor(String key) {
        for (String[] row : ALIASES) {
            for (String alias : row) {
                String needle = normalize(alias);
                if (needle.isEmpty()) {
                    continue;
                }
                if (key.equals(needle) || (needle.length() >= 2 && key.contains(needle))) {
                    return row;
                }
            }
        }
        return new String[]{key};
    }

    private static String normalize(String value) {
        if (value == null) {
            return "";
        }
        return value.toLowerCase(Locale.ROOT).replaceAll("\\s+", "").trim();
    }
}
