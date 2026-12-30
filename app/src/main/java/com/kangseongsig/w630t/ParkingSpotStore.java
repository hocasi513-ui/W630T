package com.kangseongsig.w630t;

import android.content.Context;
import android.content.SharedPreferences;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/**
 * 1.0.4 — 주차 위치 원터치 저장소(독립 SharedPreferences 파일).
 *
 * <p>현재 GPS 좌표, 저장 시각, 선택 메모(예: 지하 2층 B3, 기둥 12)를 기기 안에만 저장한다.
 * 좌표는 정밀도를 잃지 않게 문자열로 저장한다.
 */
public final class ParkingSpotStore {

    static final String FILE_NAME = "w630t_parking_spot";
    private static final String KEY_LAT = "lat";
    private static final String KEY_LON = "lon";
    private static final String KEY_SAVED_AT = "saved_at";
    private static final String KEY_MEMO = "memo";

    /** 저장 시각 표시에 쓰는 한국 시간대. */
    static final TimeZone KST = TimeZone.getTimeZone("Asia/Seoul");

    private ParkingSpotStore() {
    }

    /** 저장된 주차 위치 한 건. */
    public static final class Spot {
        public final double lat;
        public final double lon;
        public final long savedAt;
        public final String memo;

        public Spot(double lat, double lon, long savedAt, String memo) {
            this.lat = lat;
            this.lon = lon;
            this.savedAt = savedAt;
            this.memo = memo == null ? "" : memo;
        }
    }

    static SharedPreferences get(Context context) {
        return context.getApplicationContext()
                .getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE);
    }

    /** 현재 좌표·시각·메모를 저장한다(메모는 앞뒤 공백을 지운다). */
    public static void save(Context context, double lat, double lon, long savedAt, String memo) {
        get(context).edit()
                .putString(KEY_LAT, Double.toString(lat))
                .putString(KEY_LON, Double.toString(lon))
                .putLong(KEY_SAVED_AT, savedAt)
                .putString(KEY_MEMO, memo == null ? "" : memo.trim())
                .apply();
    }

    /** 저장된 주차 위치. 없거나 값이 망가졌으면 null. */
    public static Spot load(Context context) {
        SharedPreferences prefs = get(context);
        String rawLat = prefs.getString(KEY_LAT, null);
        String rawLon = prefs.getString(KEY_LON, null);
        if (rawLat == null || rawLon == null) {
            return null;
        }
        try {
            double lat = Double.parseDouble(rawLat.trim());
            double lon = Double.parseDouble(rawLon.trim());
            if (Double.isNaN(lat) || Double.isNaN(lon) || Double.isInfinite(lat) || Double.isInfinite(lon)
                    || lat < -90.0 || lat > 90.0 || lon < -180.0 || lon > 180.0) {
                return null;
            }
            String memo = prefs.getString(KEY_MEMO, "");
            return new Spot(lat, lon, prefs.getLong(KEY_SAVED_AT, 0L), memo == null ? "" : memo);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public static boolean has(Context context) {
        return load(context) != null;
    }

    /** 저장된 주차 위치를 지운다. */
    public static void clear(Context context) {
        get(context).edit().clear().apply();
    }

    /** 저장 시각을 한국 시간(KST) "yyyy-MM-dd HH:mm" 로 보여 준다. */
    public static String formatSavedAt(long epochMs) {
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.KOREA);
        format.setTimeZone(KST);
        return format.format(new Date(epochMs));
    }
}
