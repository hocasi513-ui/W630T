package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * 1.0.4 — 거리(m)·방위각(도)·방위 이름(8방위) 계산 시험(순수 계산).
 */
public class GeoMathTest {

    @Test
    public void distanceForHundredthDegreeOfLatitudeIsAboutOneKilometer() {
        double d = GeoMath.distanceMeters(37.5, 127.0, 37.51, 127.0);
        // 0.01도 위도 ≈ 1.112km
        assertEquals(1112.0, d, 5.0);
    }

    @Test
    public void distanceIsZeroForSamePoint() {
        assertEquals(0.0, GeoMath.distanceMeters(37.5665, 126.9780, 37.5665, 126.9780), 0.0001);
    }

    @Test
    public void distanceBetweenSeoulCityHallAndGangnamStationIsAbout8Point7Km() {
        double d = GeoMath.distanceMeters(37.5663, 126.9779, 37.4979, 127.0276);
        assertEquals(8700.0, d, 400.0);
    }

    @Test
    public void bearingCardinalDirections() {
        assertEquals(0.0, GeoMath.bearingDegrees(37.5, 127.0, 37.51, 127.0), 0.1);
        assertEquals(90.0, GeoMath.bearingDegrees(0.0, 0.0, 0.0, 0.01), 0.01);
        assertEquals(180.0, GeoMath.bearingDegrees(37.51, 127.0, 37.5, 127.0), 0.1);
        assertEquals(270.0, GeoMath.bearingDegrees(0.0, 0.0, 0.0, -0.01), 0.01);
        assertEquals(45.0, GeoMath.bearingDegrees(0.0, 0.0, 0.01, 0.01), 0.5);
    }

    @Test
    public void bearingIsAlwaysBetweenZeroAndThreeSixty() {
        double[] bearings = {
                GeoMath.bearingDegrees(37.5, 127.0, 37.49, 127.0),
                GeoMath.bearingDegrees(37.5, 127.0, 37.49, 126.99),
                GeoMath.bearingDegrees(37.5, 127.0, 37.5, 126.99),
        };
        for (double bearing : bearings) {
            assertTrue("bearing " + bearing, bearing >= 0.0 && bearing < 360.0);
        }
    }

    @Test
    public void directionNamesCoverEightCompassPoints() {
        assertEquals("북", GeoMath.directionName(0));
        assertEquals("북동", GeoMath.directionName(45));
        assertEquals("동", GeoMath.directionName(90));
        assertEquals("남동", GeoMath.directionName(135));
        assertEquals("남", GeoMath.directionName(180));
        assertEquals("남서", GeoMath.directionName(225));
        assertEquals("서", GeoMath.directionName(270));
        assertEquals("북서", GeoMath.directionName(315));
    }

    @Test
    public void directionNamesRoundBoundariesAndWrappedAngles() {
        assertEquals("북", GeoMath.directionName(22));
        assertEquals("북동", GeoMath.directionName(23));
        assertEquals("북", GeoMath.directionName(359));
        assertEquals("북", GeoMath.directionName(360));
        assertEquals("서", GeoMath.directionName(-90));
        assertEquals("남동", GeoMath.directionName(140));
    }

    @Test
    public void directionPhraseAppendsJogsa() {
        assertEquals("북동쪽", GeoMath.directionPhrase(45));
        assertEquals("북쪽", GeoMath.directionPhrase(0));
        assertEquals("남서쪽", GeoMath.directionPhrase(225));
    }

    @Test
    public void formatDistanceUnderOneKilometerIsMeters() {
        assertEquals("850m", GeoMath.formatDistance(850.4));
        assertEquals("111m", GeoMath.formatDistance(111.19));
        assertEquals("0m", GeoMath.formatDistance(-5));
    }

    @Test
    public void formatDistanceOverOneKilometerIsKilometers() {
        assertEquals("1.2km", GeoMath.formatDistance(1234));
        assertEquals("12.3km", GeoMath.formatDistance(12345));
        assertEquals("1.0km", GeoMath.formatDistance(1000));
    }

    @Test
    public void describeDeltaGivesDirectionAndDistance() {
        String delta = GeoMath.describeDelta(37.5, 127.0, 37.51, 127.0);
        assertEquals("북쪽 1.1km", delta);
        String near = GeoMath.describeDelta(37.5665, 126.9780, 37.5665, 126.9780);
        assertEquals("바로 여기", near);
    }
}
