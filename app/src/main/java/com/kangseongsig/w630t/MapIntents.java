package com.kangseongsig.w630t;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;

import java.util.Locale;

/**
 * 1.0.4 — 주변 검색·주차 위치를 지도 앱으로 여는 인텐트 모음.
 *
 * <p>지도 앱(Google Maps·티맵 등)이 {@code geo:} 를 받으면 그 앱이 열리고, 없으면 웹 Google Maps 로
 * 넘어간다. 길찾기는 Google Maps 내비게이션 인텐트를 먼저 시도한다.
 */
public final class MapIntents {

    public static final String GOOGLE_MAPS_PACKAGE = "com.google.android.apps.maps";

    private MapIntents() {
    }

    /** 좌표 표기(소수점 6자리). */
    public static String formatCoordinate(double value) {
        return String.format(Locale.US, "%.6f", value);
    }

    /** geo:위도,경도?q=검색어 — 지도 앱에서 내 주변의 검색어를 찾는 인텐트. */
    public static Uri searchUri(double lat, double lon, String query) {
        String q = query == null ? "" : query.trim();
        if (q.isEmpty()) {
            q = formatCoordinate(lat) + "," + formatCoordinate(lon);
        }
        return Uri.parse("geo:" + formatCoordinate(lat) + "," + formatCoordinate(lon)
                + "?q=" + Uri.encode(q));
    }

    /** geo:위도,경도?q=위도,경도(이름) — 저장한 주차 위치 핀을 여는 인텐트. */
    public static Uri pinUri(double lat, double lon, String label) {
        String name = label == null || label.trim().isEmpty() ? "주차 위치" : label.trim();
        String coords = formatCoordinate(lat) + "," + formatCoordinate(lon);
        return Uri.parse("geo:" + coords + "?q=" + coords + "(" + Uri.encode(name) + ")");
    }

    /** Google Maps 길찾기(내비게이션) 인텐트. */
    public static Uri navigationUri(double lat, double lon) {
        String coords = formatCoordinate(lat) + "," + formatCoordinate(lon);
        return Uri.parse("google.navigation:q=" + coords + "&mode=d");
    }

    /** 지도 앱이 없을 때 쓰는 웹 Google Maps 검색 주소. */
    public static String webSearchUrl(Double lat, Double lon, String query) {
        StringBuilder url = new StringBuilder("https://www.google.com/maps/search/?api=1&query=");
        String q = query == null ? "" : query.trim();
        if (lat != null && lon != null) {
            url.append(Uri.encode(q.isEmpty()
                    ? formatCoordinate(lat) + "," + formatCoordinate(lon)
                    : q + " " + formatCoordinate(lat) + "," + formatCoordinate(lon)));
        } else {
            url.append(Uri.encode(q));
        }
        return url.toString();
    }

    /** 지도 앱에서 검색어 주변 검색을 연다. 지도 앱이 없으면 웹으로 연다. */
    public static boolean openSearch(Context context, double lat, double lon, String query) {
        Intent geo = new Intent(Intent.ACTION_VIEW, searchUri(lat, lon, query));
        if (startFirst(context, geo)) {
            return true;
        }
        return openWeb(context, webSearchUrl(lat, lon, query));
    }

    /** 현재 위치를 모를 때 검색어만으로 지도 앱(웹) 검색을 연다. */
    public static boolean openSearchWithoutLocation(Context context, String query) {
        return openWeb(context, webSearchUrl(null, null, query));
    }

    /** 저장한 주차 위치로 길찾기를 연다: Google Maps 내비게이션 → geo: 핀 → 웹 지도. */
    public static boolean openRoute(Context context, double lat, double lon, String label) {
        Intent nav = new Intent(Intent.ACTION_VIEW, navigationUri(lat, lon));
        nav.setPackage(GOOGLE_MAPS_PACKAGE);
        if (startFirst(context, nav)) {
            return true;
        }
        if (startFirst(context, new Intent(Intent.ACTION_VIEW, pinUri(lat, lon, label)))) {
            return true;
        }
        String url = "https://www.google.com/maps/dir/?api=1&destination="
                + Uri.encode(formatCoordinate(lat) + "," + formatCoordinate(lon));
        return openWeb(context, url);
    }

    private static boolean openWeb(Context context, String url) {
        return startFirst(context, new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
    }

    private static boolean startFirst(Context context, Intent intent) {
        if (context == null || intent == null) {
            return false;
        }
        try {
            if (!(context instanceof android.app.Activity)) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            }
            context.startActivity(intent);
            return true;
        } catch (ActivityNotFoundException e) {
            return false;
        } catch (SecurityException e) {
            return false;
        }
    }
}
