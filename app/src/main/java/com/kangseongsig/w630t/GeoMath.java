package com.kangseongsig.w630t;

import java.util.Locale;

/**
 * 1.0.4 — 두 좌표 사이의 직선 거리(m)·방위각(도)·방위 이름(북/북동/…)을 계산한다.
 * 주차 위치 안내와 주변 검색에 쓴다. 순수 계산만 있어 단위 시험으로 바로 확인한다.
 */
public final class GeoMath {

    /** 지구 평균 반지름(m). 하버사인 공식에 쓴다. */
    static final double EARTH_RADIUS_M = 6371000.0;

    /** 8방위 이름(0°=북, 시계 방향 45° 간격). */
    static final String[] DIRECTIONS = {"북", "북동", "동", "남동", "남", "남서", "서", "북서"};

    private GeoMath() {
    }

    /**
     * 두 위·경도 사이의 대원 직선 거리(미터). 하버사인 공식.
     */
    public static double distanceMeters(double lat1, double lon1, double lat2, double lon2) {
        double phi1 = Math.toRadians(lat1);
        double phi2 = Math.toRadians(lat2);
        double dPhi = Math.toRadians(lat2 - lat1);
        double dLambda = Math.toRadians(lon2 - lon1);
        double sinPhi = Math.sin(dPhi / 2.0);
        double sinLambda = Math.sin(dLambda / 2.0);
        double a = sinPhi * sinPhi + Math.cos(phi1) * Math.cos(phi2) * sinLambda * sinLambda;
        double c = 2.0 * Math.atan2(Math.sqrt(a), Math.sqrt(Math.max(0.0, 1.0 - a)));
        return EARTH_RADIUS_M * c;
    }

    /**
     * (lat1, lon1) 에서 (lat2, lon2) 로 가는 방위각(도). 0°=정북, 90°=정동, 180°=정남, 270°=정서.
     * 결과는 0 이상 360 미만.
     */
    public static double bearingDegrees(double lat1, double lon1, double lat2, double lon2) {
        double phi1 = Math.toRadians(lat1);
        double phi2 = Math.toRadians(lat2);
        double dLambda = Math.toRadians(lon2 - lon1);
        double y = Math.sin(dLambda) * Math.cos(phi2);
        double x = Math.cos(phi1) * Math.sin(phi2)
                - Math.sin(phi1) * Math.cos(phi2) * Math.cos(dLambda);
        double degrees = Math.toDegrees(Math.atan2(y, x));
        degrees = (degrees + 360.0) % 360.0;
        return degrees >= 360.0 ? 0.0 : degrees;
    }

    /**
     * 방위각(도)을 8방위 이름으로 바꾼다. 0°=북, 45°=북동, 90°=동 … 315°=북서.
     * 각 구간의 가운데(22.5° 경계)에서 가장 가까운 방위를 고른다.
     */
    public static String directionName(double bearingDegrees) {
        double normalized = ((bearingDegrees % 360.0) + 360.0) % 360.0;
        int index = (int) Math.round(normalized / 45.0) % DIRECTIONS.length;
        return DIRECTIONS[index];
    }

    /** "북동쪽" 처럼 조사까지 붙인 방위 표현. */
    public static String directionPhrase(double bearingDegrees) {
        return directionName(bearingDegrees) + "쪽";
    }

    /**
     * 거리(m)를 읽기 좋은 모양으로: 1km 미만은 "850m", 1km 이상은 "1.2km".
     */
    public static String formatDistance(double meters) {
        double value = Double.isNaN(meters) || meters < 0 ? 0 : meters;
        if (value < 1000.0) {
            return Math.round(value) + "m";
        }
        double km = value / 1000.0;
        return String.format(Locale.US, "%.1fkm", km);
    }

    /**
     * 현재 좌표에서 저장한 좌표까지의 방위 이름과 거리("북동쪽 120m").
     * 10m 이내면 "바로 여기" 로 알려 준다.
     */
    public static String describeDelta(double fromLat, double fromLon, double toLat, double toLon) {
        double distance = distanceMeters(fromLat, fromLon, toLat, toLon);
        if (distance < 10.0) {
            return "바로 여기";
        }
        double bearing = bearingDegrees(fromLat, fromLon, toLat, toLon);
        return directionPhrase(bearing) + " " + formatDistance(distance);
    }
}
