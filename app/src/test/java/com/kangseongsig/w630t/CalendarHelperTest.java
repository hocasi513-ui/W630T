package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.Manifest;
import android.app.Application;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.provider.CalendarContract.Calendars;
import android.provider.CalendarContract.Events;
import android.provider.CalendarContract.Instances;

import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowContentResolver;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/**
 * 1.1.0 — 말로 폰 캘린더 일정 등록·조회(CalendarHelper) 시험.
 * 한국 시간(Asia/Seoul) 기준 ISO 시각 해석 · 기본 캘린더 선택 · 일정 삽입 · 날짜별 조회 · 권한 오류.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class CalendarHelperTest {

    private static final String AUTHORITY = "com.android.calendar";
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private Application app;
    private FakeCalendarProvider provider;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        provider = new FakeCalendarProvider();
        ShadowContentResolver.registerProviderInternal(AUTHORITY, provider);
        grantCalendar(true, true);
    }

    private void grantCalendar(boolean read, boolean write) {
        if (read) {
            Shadows.shadowOf(app).grantPermissions(Manifest.permission.READ_CALENDAR);
        } else {
            Shadows.shadowOf(app).denyPermissions(Manifest.permission.READ_CALENDAR);
        }
        if (write) {
            Shadows.shadowOf(app).grantPermissions(Manifest.permission.WRITE_CALENDAR);
        } else {
            Shadows.shadowOf(app).denyPermissions(Manifest.permission.WRITE_CALENDAR);
        }
    }

    private static final class FakeCalendarProvider extends ContentProvider {
        long calendarId = 7L;
        int accessLevel = Calendars.CAL_ACCESS_OWNER;
        int primary = 1;
        int visible = 1;
        boolean hasCalendar = true;
        final List<Object[]> instanceRows = new ArrayList<>();
        ContentValues lastInsert;
        Uri insertResult = Uri.parse("content://com.android.calendar/events/42");

        @Override
        public boolean onCreate() {
            return true;
        }

        @Override
        public Cursor query(Uri uri, String[] projection, String selection,
                            String[] selectionArgs, String sortOrder) {
            if (uri == null) {
                return null;
            }
            String text = uri.toString();
            String[] cols = projection != null ? projection : new String[0];
            if (text.startsWith(Calendars.CONTENT_URI.toString())) {
                MatrixCursor cursor = new MatrixCursor(cols);
                if (hasCalendar) {
                    Object[] row = new Object[cols.length];
                    for (int i = 0; i < cols.length; i++) {
                        if (Calendars._ID.equals(cols[i])) {
                            row[i] = calendarId;
                        } else if (Calendars.CALENDAR_ACCESS_LEVEL.equals(cols[i])) {
                            row[i] = accessLevel;
                        } else if (Calendars.IS_PRIMARY.equals(cols[i])) {
                            row[i] = primary;
                        } else if (Calendars.VISIBLE.equals(cols[i])) {
                            row[i] = visible;
                        }
                    }
                    cursor.addRow(row);
                }
                return cursor;
            }
            if (text.contains("instances")) {
                MatrixCursor cursor = new MatrixCursor(cols);
                for (Object[] r : instanceRows) {
                    Object[] row = new Object[cols.length];
                    for (int i = 0; i < cols.length; i++) {
                        if (Instances.BEGIN.equals(cols[i])) {
                            row[i] = r[0];
                        } else if (Instances.END.equals(cols[i])) {
                            row[i] = r[1];
                        } else if (Instances.TITLE.equals(cols[i])) {
                            row[i] = r[2];
                        } else if (Instances.DESCRIPTION.equals(cols[i])) {
                            row[i] = r[3];
                        } else if (Instances.EVENT_LOCATION.equals(cols[i])) {
                            row[i] = r[4];
                        } else if (Instances.CALENDAR_DISPLAY_NAME.equals(cols[i])) {
                            row[i] = r[5];
                        } else if (Instances.ALL_DAY.equals(cols[i])) {
                            row[i] = r[6];
                        }
                    }
                    cursor.addRow(row);
                }
                return cursor;
            }
            return null;
        }

        @Override
        public Uri insert(Uri uri, ContentValues values) {
            lastInsert = new ContentValues(values);
            return insertResult;
        }

        @Override
        public int delete(Uri uri, String selection, String[] selectionArgs) {
            return 0;
        }

        @Override
        public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
            return 0;
        }

        @Override
        public String getType(Uri uri) {
            return null;
        }
    }

    // ---- 1. 시각 해석 ----

    @Test
    public void parseIsoWithSeoulOffset() {
        long expected = LocalDateTime.of(2026, 12, 24, 15, 0)
                .atZone(SEOUL).toInstant().toEpochMilli();
        assertEquals(expected, CalendarHelper.parseSeoulMillis("2026-12-24T15:00:00+09:00"));
        assertEquals(expected, CalendarHelper.parseSeoulMillis("2026-12-24T15:00+09:00"));
        assertEquals(expected, CalendarHelper.parseSeoulMillis("2026-12-24T15:00:00+0900"));
        assertEquals(expected, CalendarHelper.parseSeoulMillis("2026-12-24T15:00"));
        assertEquals(expected, CalendarHelper.parseSeoulMillis("2026-12-24 15:00"));
        assertEquals(expected, CalendarHelper.parseSeoulMillis("2026-12-24T15:00:00"));
    }

    @Test
    public void parseUtcZuluConvertsToSameInstant() {
        long seoul = CalendarHelper.parseSeoulMillis("2026-12-24T15:00:00+09:00");
        assertEquals(seoul, CalendarHelper.parseSeoulMillis("2026-12-24T06:00:00Z"));
        assertEquals(seoul, CalendarHelper.parseSeoulMillis("2026-12-24T06:00:00.000z"));
    }

    @Test
    public void dateOnlyMeansSeoulMidnight() {
        long expected = LocalDate.of(2026, 12, 24).atStartOfDay(SEOUL).toInstant().toEpochMilli();
        assertEquals(expected, CalendarHelper.parseSeoulMillis("2026-12-24"));
    }

    @Test
    public void invalidTimeThrows() {
        String[] bad = {"", "   ", "2026-13-40", "내일 오후 세시", "2026-12-24T99:00"};
        for (String value : bad) {
            try {
                CalendarHelper.parseSeoulMillis(value);
                fail("잘못된 시각이 통과했다: " + value);
            } catch (IllegalArgumentException expected) {
                // ok
            }
        }
    }

    @Test
    public void formatKoreanAndIsoUseSeoulTime() {
        long millis = CalendarHelper.parseSeoulMillis("2026-12-24T15:00:00+09:00");
        assertEquals("2026-12-24 (목) 15:00", CalendarHelper.formatKorean(millis));
        assertEquals("2026-12-24T15:00:00+09:00", CalendarHelper.toIso(millis));
    }

    @Test
    public void nowContextLineIncludesDateAndSeoulTime() {
        long now = CalendarHelper.parseSeoulMillis("2026-12-23T12:05:00+09:00");
        String line = CalendarHelper.nowContextLine(now);
        assertTrue(line.contains("2026-12-23 (수) 12:05"));
        assertTrue(line.contains("Asia/Seoul"));
        assertTrue(line.contains("오늘·내일"));
    }

    @Test
    public void dayRangeAndRelativeDatesResolveInSeoul() {
        long now = CalendarHelper.parseSeoulMillis("2026-12-23T12:05:00+09:00");
        long[] today = CalendarHelper.dayRange("", now);
        assertEquals(CalendarHelper.parseSeoulMillis("2026-12-23"), today[0]);
        assertEquals(CalendarHelper.parseSeoulMillis("2026-12-24"), today[1]);
        assertEquals("서울 하루는 24시간", 24L * 3600L * 1000L, today[1] - today[0]);

        long[] tomorrow = CalendarHelper.dayRange("내일", now);
        assertEquals(CalendarHelper.parseSeoulMillis("2026-12-24"), tomorrow[0]);
        assertEquals(CalendarHelper.parseSeoulMillis("2026-12-25"), tomorrow[1]);

        long[] explicit = CalendarHelper.dayRange("2026-12-26", now);
        assertEquals(CalendarHelper.parseSeoulMillis("2026-12-26"), explicit[0]);

        // 오프셋이 붙은 날짜·시각도 서울 날짜로 바꿔 그날 하루를 잡는다(UTC 2026-12-23T16:00Z = 서울 12-24 01:00).
        long[] fromUtc = CalendarHelper.dayRange("2026-12-23T16:00:00Z", now);
        assertEquals(CalendarHelper.parseSeoulMillis("2026-12-24"), fromUtc[0]);

        LocalDate base = LocalDate.of(2026, 12, 23);
        assertEquals(LocalDate.of(2026, 12, 25), CalendarHelper.resolveDate("모레", base));
        assertEquals(LocalDate.of(2026, 12, 22), CalendarHelper.resolveDate("어제", base));
    }

    // ---- 2. 일정 등록 ----

    @Test
    public void addCalendarEventInsertsIntoWritableCalendar() throws Exception {
        JSONObject args = new JSONObject()
                .put("title", "치과")
                .put("start_iso", "2026-12-24T15:00:00+09:00")
                .put("end_iso", "2026-12-24T16:00:00+09:00")
                .put("description", "정기 검진")
                .put("location", "치과병원");
        JSONObject out = new JSONObject(CalendarHelper.addEventJson(app, args));
        assertTrue(out.toString(), out.getBoolean("ok"));
        assertEquals(42L, out.getLong("id"));
        assertEquals("2026-12-24 (목) 15:00", out.getString("start"));
        assertEquals("2026-12-24 (목) 16:00", out.getString("end"));

        assertNotNull(provider.lastInsert);
        assertEquals(7L, provider.lastInsert.getAsLong(Events.CALENDAR_ID).longValue());
        assertEquals("치과", provider.lastInsert.getAsString(Events.TITLE));
        assertEquals(CalendarHelper.parseSeoulMillis("2026-12-24T15:00:00+09:00"),
                provider.lastInsert.getAsLong(Events.DTSTART).longValue());
        assertEquals(CalendarHelper.parseSeoulMillis("2026-12-24T16:00:00+09:00"),
                provider.lastInsert.getAsLong(Events.DTEND).longValue());
        assertEquals("Asia/Seoul", provider.lastInsert.getAsString(Events.EVENT_TIMEZONE));
        assertEquals("정기 검진", provider.lastInsert.getAsString(Events.DESCRIPTION));
        assertEquals("치과병원", provider.lastInsert.getAsString(Events.EVENT_LOCATION));
    }

    @Test
    public void addCalendarEventDefaultsToOneHourWhenEndMissing() throws Exception {
        JSONObject out = new JSONObject(CalendarHelper.addEventJson(app, new JSONObject()
                .put("title", "회의")
                .put("start_iso", "2026-12-24T10:00")));
        assertTrue(out.getBoolean("ok"));
        long start = provider.lastInsert.getAsLong(Events.DTSTART).longValue();
        long end = provider.lastInsert.getAsLong(Events.DTEND).longValue();
        assertEquals(CalendarHelper.DEFAULT_DURATION_MS, end - start);
        assertEquals("2026-12-24 (목) 11:00", out.getString("end"));
    }

    @Test
    public void addCalendarEventErrorsForMissingFieldsAndBadTime() throws Exception {
        JSONObject noTitle = new JSONObject(CalendarHelper.addEventJson(app,
                new JSONObject().put("start_iso", "2026-12-24T10:00")));
        assertEquals("no_title", noTitle.getString("error"));

        JSONObject noStart = new JSONObject(CalendarHelper.addEventJson(app,
                new JSONObject().put("title", "회의")));
        assertEquals("no_start_time", noStart.getString("error"));

        JSONObject badTime = new JSONObject(CalendarHelper.addEventJson(app,
                new JSONObject().put("title", "회의").put("start_iso", "내일 세시")));
        assertEquals("invalid_time", badTime.getString("error"));
    }

    @Test
    public void addCalendarEventFailsWithoutWritableCalendar() throws Exception {
        provider.accessLevel = Calendars.CAL_ACCESS_READ;
        JSONObject out = new JSONObject(CalendarHelper.addEventJson(app,
                new JSONObject().put("title", "회의").put("start_iso", "2026-12-24T10:00")));
        assertFalse(out.getBoolean("ok"));
        assertEquals("no_writable_calendar", out.getString("error"));
    }

    @Test
    public void addCalendarEventRequiresWritePermission() throws Exception {
        grantCalendar(true, false);
        JSONObject out = new JSONObject(CalendarHelper.addEventJson(app,
                new JSONObject().put("title", "회의").put("start_iso", "2026-12-24T10:00")));
        assertFalse(out.getBoolean("ok"));
        assertEquals("calendar_permission_denied", out.getString("error"));
        assertTrue(out.getString("message").contains("캘린더 권한"));
    }

    // ---- 3. 일정 조회 ----

    @Test
    public void listCalendarEventsReturnsDaySortedByStart() throws Exception {
        long day = CalendarHelper.parseSeoulMillis("2026-12-24");
        provider.instanceRows.add(new Object[]{day + 15 * 3600_000L, day + 16 * 3600_000L,
                "오후 회의", "자료 준비", "3층", "Google 캘린더", 0});
        provider.instanceRows.add(new Object[]{day + 9 * 3600_000L, day + 10 * 3600_000L,
                "오전 진료", "", "병원", "Google 캘린더", 0});

        JSONObject out = new JSONObject(CalendarHelper.listEventsJson(app,
                new JSONObject().put("date_iso", "2026-12-24")));
        assertTrue(out.toString(), out.getBoolean("ok"));
        assertEquals("2026-12-24 (목)", out.getString("date"));
        assertEquals(2, out.getInt("count"));
        JSONObject first = out.getJSONArray("events").getJSONObject(0);
        assertEquals("오전 진료", first.getString("title"));
        assertEquals("09:00", first.getString("start"));
        assertEquals("10:00", first.getString("end"));
        assertEquals("병원", first.getString("location"));
        assertEquals("오후 회의", out.getJSONArray("events").getJSONObject(1).getString("title"));
    }

    @Test
    public void listCalendarEventsWithEmptyDateUsesToday() throws Exception {
        JSONObject out = new JSONObject(CalendarHelper.listEventsJson(app, new JSONObject()));
        assertTrue(out.getBoolean("ok"));
        assertEquals(0, out.getInt("count"));
        assertEquals("일정이 없습니다.", out.getString("message"));
        String today = CalendarHelper.formatKorean(System.currentTimeMillis()).substring(0, 13);
        assertTrue("오늘 날짜로 조회", out.getString("date").startsWith(today));
    }

    @Test
    public void listCalendarEventsRequiresReadPermission() throws Exception {
        grantCalendar(false, true);
        JSONObject out = new JSONObject(CalendarHelper.listEventsJson(app, new JSONObject()));
        assertFalse(out.getBoolean("ok"));
        assertEquals("calendar_permission_denied", out.getString("error"));
    }

    @Test
    public void listCalendarEventsInvalidDate() throws Exception {
        JSONObject out = new JSONObject(CalendarHelper.listEventsJson(app,
                new JSONObject().put("date_iso", "언젠가")));
        assertEquals("invalid_date", out.getString("error"));
    }
}
