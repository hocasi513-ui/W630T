package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Application;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.time.LocalDateTime;
import java.time.ZoneOffset;

/**
 * 1.0.4 — 주차 위치 저장소(ParkingSpotStore) 시험: 저장·복원·삭제·KST 시각 표시.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class ParkingSpotStoreTest {

    private Application app;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        ParkingSpotStore.clear(app);
    }

    @Test
    public void emptyStoreHasNoSpot() {
        assertNull(ParkingSpotStore.load(app));
        assertFalse(ParkingSpotStore.has(app));
    }

    @Test
    public void saveAndLoadRoundTripKeepsCoordinatesTimeAndTrimmedMemo() {
        long savedAt = 1798679400000L;
        ParkingSpotStore.save(app, 37.5665123, 126.9780456, savedAt, "  지하 2층 B3, 기둥 12  ");

        assertTrue(ParkingSpotStore.has(app));
        ParkingSpotStore.Spot spot = ParkingSpotStore.load(app);
        assertNotNull(spot);
        assertEquals(37.5665123, spot.lat, 1e-9);
        assertEquals(126.9780456, spot.lon, 1e-9);
        assertEquals(savedAt, spot.savedAt);
        assertEquals("지하 2층 B3, 기둥 12", spot.memo);
    }

    @Test
    public void savingAgainOverwritesPreviousSpot() {
        ParkingSpotStore.save(app, 37.5, 127.0, 1000L, "첫 자리");
        ParkingSpotStore.save(app, 37.6, 127.1, 2000L, null);

        ParkingSpotStore.Spot spot = ParkingSpotStore.load(app);
        assertNotNull(spot);
        assertEquals(37.6, spot.lat, 1e-9);
        assertEquals(127.1, spot.lon, 1e-9);
        assertEquals(2000L, spot.savedAt);
        assertEquals("", spot.memo);
    }

    @Test
    public void clearRemovesSavedSpot() {
        ParkingSpotStore.save(app, 37.5, 127.0, 1000L, "B3");
        ParkingSpotStore.clear(app);
        assertNull(ParkingSpotStore.load(app));
        assertFalse(ParkingSpotStore.has(app));
    }

    @Test
    public void corruptedOrOutOfRangeCoordinatesAreTreatedAsMissing() {
        ParkingSpotStore.get(app).edit().putString("lat", "abc").putString("lon", "127.0").apply();
        assertNull(ParkingSpotStore.load(app));

        ParkingSpotStore.get(app).edit().putString("lat", "95.0").putString("lon", "127.0").apply();
        assertNull(ParkingSpotStore.load(app));

        ParkingSpotStore.get(app).edit().putString("lat", "37.5").putString("lon", "200.0").apply();
        assertNull(ParkingSpotStore.load(app));
    }

    @Test
    public void formatSavedAtUsesKoreanStandardTime() {
        // 2026-12-31 07:30 KST == 2026-12-30 22:30 UTC
        long epochMs = LocalDateTime.of(2026, 12, 31, 7, 30)
                .toInstant(ZoneOffset.ofHours(9)).toEpochMilli();
        assertEquals("2026-12-31 07:30", ParkingSpotStore.formatSavedAt(epochMs));

        // 자정 직후도 KST 날짜로 표시한다(UTC 는 전날).
        long midnight = LocalDateTime.of(2026, 12, 31, 0, 5)
                .toInstant(ZoneOffset.ofHours(9)).toEpochMilli();
        assertEquals("2026-12-31 00:05", ParkingSpotStore.formatSavedAt(midnight));
    }
}
