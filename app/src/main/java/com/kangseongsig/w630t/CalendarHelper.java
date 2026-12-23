package com.kangseongsig.w630t;

import android.Manifest;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.provider.CalendarContract;
import android.provider.CalendarContract.Calendars;
import android.provider.CalendarContract.Events;
import android.provider.CalendarContract.Instances;

import androidx.core.content.ContextCompat;

import org.json.JSONArray;
import org.json.JSONObject;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * 1.1.0 — 말로 하는 폰 캘린더 일정 등록·조회(CalendarContract).
 * 모든 날짜·시각은 한국 시간(Asia/Seoul)을 기본으로 해석한다.
 * Gemini Live 도구 add_calendar_event / list_calendar_events 가 이 클래스를 부른다.
 */
public final class CalendarHelper {

    public static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    /** 끝 시각을 말하지 않았을 때 기본 일정 길이(1시간). */
    public static final long DEFAULT_DURATION_MS = 60L * 60L * 1000L;
    private static final DateTimeFormatter ISO_OFFSET_FORMATTER = DateTimeFormatter.ISO_OFFSET_DATE_TIME;
    private static final DateTimeFormatter LOCAL_FORMATTER = DateTimeFormatter.ISO_LOCAL_DATE_TIME;
    private static final DateTimeFormatter HM_FORMATTER = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT);

    private CalendarHelper() {
    }

    // ---- 권한 ----

    public static boolean hasReadPermission(Context context) {
        return context != null && ContextCompat.checkSelfPermission(context,
                Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED;
    }

    public static boolean hasWritePermission(Context context) {
        return context != null && ContextCompat.checkSelfPermission(context,
                Manifest.permission.WRITE_CALENDAR) == PackageManager.PERMISSION_GRANTED;
    }

    // ---- 날짜·시각 해석 (한국 시간) ----

    /**
     * ISO-8601 문자열을 밀리초로 바꾼다.
     * <ul>
     *   <li>"2026-12-24T15:00:00+09:00" · "2026-12-24T15:00:00Z" · "2026-12-24T06:00:00.000Z" → 오프셋대로</li>
     *   <li>"2026-12-24T15:00" · "2026-12-24 15:00" · "2026-12-24T15:00:00" (오프셋 없음) → 한국 시간으로</li>
     *   <li>"2026-12-24" → 한국 시간 그날 00:00</li>
     *   <li>"2026-12-24T15:00:00+0900" (+0900 표기도 허용)</li>
     * </ul>
     * 잘못된 값이면 IllegalArgumentException.
     */
    public static long parseSeoulMillis(String input) {
        if (input == null || input.trim().isEmpty()) {
            throw new IllegalArgumentException("empty_time");
        }
        String text = input.trim();
        // "2026-12-24 15:00" → "2026-12-24T15:00"
        int space = text.indexOf(' ');
        if (space > 0 && text.indexOf('T') < 0) {
            text = text.substring(0, space) + "T" + text.substring(space + 1).trim();
        }
        // 날짜만
        if (text.matches("\\d{4}-\\d{2}-\\d{2}")) {
            try {
                return LocalDate.parse(text).atStartOfDay(SEOUL).toInstant().toEpochMilli();
            } catch (DateTimeParseException error) {
                throw new IllegalArgumentException("invalid_date: " + input);
            }
        }
        if (text.indexOf('T') < 0) {
            throw new IllegalArgumentException("invalid_time: " + input);
        }
        String normalized = normalizeOffset(text);
        if (hasOffset(normalized)) {
            try {
                return OffsetDateTime.parse(normalized, ISO_OFFSET_FORMATTER)
                        .toInstant().toEpochMilli();
            } catch (DateTimeParseException error) {
                throw new IllegalArgumentException("invalid_time: " + input);
            }
        }
        try {
            LocalDateTime local = LocalDateTime.parse(normalized, LOCAL_FORMATTER);
            return local.atZone(SEOUL).toInstant().toEpochMilli();
        } catch (DateTimeParseException error) {
            throw new IllegalArgumentException("invalid_time: " + input);
        }
    }

    /** "+0900" → "+09:00", 소문자 z → "Z". */
    private static String normalizeOffset(String text) {
        String out = text;
        if (out.endsWith("z")) {
            out = out.substring(0, out.length() - 1) + "Z";
        }
        if (out.matches(".*[+-]\\d{4}$")) {
            out = out.substring(0, out.length() - 2) + ":" + out.substring(out.length() - 2);
        }
        return out;
    }

    private static boolean hasOffset(String text) {
        if (text.endsWith("Z")) {
            return true;
        }
        int t = text.indexOf('T');
        if (t < 0) {
            return false;
        }
        String timePart = text.substring(t + 1);
        return timePart.indexOf('+') >= 0 || timePart.indexOf('-') >= 0;
    }

    /** 밀리초를 "2026-12-24 (목) 15:00" (한국 시간)으로. */
    public static String formatKorean(long millis) {
        ZonedDateTime zoned = Instant.ofEpochMilli(millis).atZone(SEOUL);
        return String.format(Locale.KOREAN, "%04d-%02d-%02d (%s) %02d:%02d",
                zoned.getYear(), zoned.getMonthValue(), zoned.getDayOfMonth(),
                weekdayKorean(zoned.getDayOfWeek().getValue()),
                zoned.getHour(), zoned.getMinute());
    }

    /** 밀리초를 ISO-8601(+09:00) 문자열로. */
    public static String toIso(long millis) {
        return OffsetDateTime.ofInstant(Instant.ofEpochMilli(millis), SEOUL)
                .format(ISO_OFFSET_FORMATTER);
    }

    private static String weekdayKorean(int isoDayOfWeek) {
        String[] days = {"월", "화", "수", "목", "금", "토", "일"};
        int index = Math.max(1, Math.min(7, isoDayOfWeek)) - 1;
        return days[index];
    }

    /** Gemini 에게 알려 줄 현재 날짜·시각 문장(한국 시간). */
    public static String nowContextLine(long nowMillis) {
        return "현재 시각은 " + formatKorean(nowMillis)
                + " (한국 시간, Asia/Seoul)입니다. '오늘·내일·모레·오후 3시' 같은 날짜와 시각은 "
                + "이 시각을 기준으로 계산해 add_calendar_event·list_calendar_events 에 넘기세요.";
    }

    /** "오늘"·"내일"·"모레"·"어제" 같은 말도 날짜로 받아 준다. */
    static LocalDate resolveDate(String input, LocalDate today) {
        if (input == null || input.trim().isEmpty()) {
            return today;
        }
        String text = input.trim().toLowerCase(Locale.ROOT);
        if (text.equals("오늘") || text.equals("today") || text.equals("now")) {
            return today;
        }
        if (text.equals("내일") || text.equals("tomorrow")) {
            return today.plusDays(1);
        }
        if (text.equals("모레") || text.equals("day after tomorrow")) {
            return today.plusDays(2);
        }
        if (text.equals("어제") || text.equals("yesterday")) {
            return today.minusDays(1);
        }
        if (text.matches("\\d{4}-\\d{2}-\\d{2}")) {
            return LocalDate.parse(text);
        }
        long millis = parseSeoulMillis(input);
        return Instant.ofEpochMilli(millis).atZone(SEOUL).toLocalDate();
    }

    /**
     * 조회할 날짜의 [시작, 끝) 범위(한국 시간 하루). dateInput 이 비었거나 "오늘"이면 오늘.
     */
    public static long[] dayRange(String dateInput, long nowMillis) {
        LocalDate today = Instant.ofEpochMilli(nowMillis).atZone(SEOUL).toLocalDate();
        LocalDate date = resolveDate(dateInput, today);
        long begin = date.atStartOfDay(SEOUL).toInstant().toEpochMilli();
        long end = date.plusDays(1).atStartOfDay(SEOUL).toInstant().toEpochMilli();
        return new long[]{begin, end};
    }

    // ---- 캘린더 읽고 쓰기 ----

    /** 일정 한 건. */
    public static final class Event {
        public final long begin;
        public final long end;
        public final String title;
        public final String description;
        public final String location;
        public final String calendarName;
        public final boolean allDay;

        Event(long begin, long end, String title, String description, String location,
              String calendarName, boolean allDay) {
            this.begin = begin;
            this.end = end;
            this.title = title;
            this.description = description;
            this.location = location;
            this.calendarName = calendarName;
            this.allDay = allDay;
        }
    }

    /** 쓰기 가능한 캘린더 하나를 고른다(기본 캘린더 > 화면에 보이는 것 > 접근 권한 높은 것). */
    public static long findWritableCalendarId(Context context) {
        if (context == null) {
            return -1L;
        }
        ContentResolver resolver = context.getContentResolver();
        if (resolver == null) {
            return -1L;
        }
        Cursor cursor = null;
        try {
            cursor = resolver.query(Calendars.CONTENT_URI,
                    new String[]{Calendars._ID, Calendars.CALENDAR_ACCESS_LEVEL,
                            Calendars.IS_PRIMARY, Calendars.VISIBLE},
                    null, null, null);
            if (cursor == null) {
                return -1L;
            }
            long bestId = -1L;
            int bestScore = -1;
            while (cursor.moveToNext()) {
                long id = cursor.getLong(0);
                int access = cursor.getInt(1);
                if (access < Calendars.CAL_ACCESS_CONTRIBUTOR) {
                    continue;
                }
                boolean primary = cursor.getInt(2) != 0;
                boolean visible = cursor.getInt(3) != 0;
                int score = access + (primary ? 1000 : 0) + (visible ? 100 : 0);
                if (score > bestScore) {
                    bestScore = score;
                    bestId = id;
                }
            }
            return bestId;
        } catch (Exception error) {
            return -1L;
        } finally {
            if (cursor != null) {
                try {
                    cursor.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    /** 하루(또는 주어진 범위)의 일정을 조회한다. */
    public static List<Event> eventsForDay(Context context, long dayBegin, long dayEnd) {
        List<Event> events = new ArrayList<>();
        if (context == null) {
            return events;
        }
        ContentResolver resolver = context.getContentResolver();
        if (resolver == null) {
            return events;
        }
        Cursor cursor = null;
        try {
            String[] projection = new String[]{
                    Instances.BEGIN, Instances.END, Instances.TITLE, Instances.DESCRIPTION,
                    Instances.EVENT_LOCATION, Instances.CALENDAR_DISPLAY_NAME, Instances.ALL_DAY
            };
            cursor = Instances.query(resolver, projection, dayBegin, dayEnd);
            if (cursor == null) {
                return events;
            }
            while (cursor.moveToNext()) {
                long begin = cursor.getLong(0);
                long end = cursor.getLong(1);
                String title = cursor.getString(2);
                String description = cursor.getString(3);
                String location = cursor.getString(4);
                String calendar = cursor.getString(5);
                boolean allDay = cursor.getColumnCount() > 6 && cursor.getInt(6) != 0;
                events.add(new Event(begin, end, title == null ? "" : title,
                        description == null ? "" : description,
                        location == null ? "" : location,
                        calendar == null ? "" : calendar, allDay));
            }
        } catch (Exception error) {
            // 권한·제공자 없음 등은 빈 목록으로(호출 쪽에서 권한을 먼저 확인한다)
        } finally {
            if (cursor != null) {
                try {
                    cursor.close();
                } catch (Exception ignored) {
                }
            }
        }
        Collections.sort(events, new Comparator<Event>() {
            @Override
            public int compare(Event a, Event b) {
                return Long.compare(a.begin, b.begin);
            }
        });
        return events;
    }

    /** 일정을 기본 캘린더에 넣는다. 성공하면 이벤트 id, 실패하면 -1. */
    public static long insertEvent(Context context, String title, long startMillis, long endMillis,
                                   String description, String location) {
        if (context == null) {
            return -1L;
        }
        ContentResolver resolver = context.getContentResolver();
        if (resolver == null) {
            return -1L;
        }
        long calendarId = findWritableCalendarId(context);
        if (calendarId < 0) {
            return -1L;
        }
        long safeEnd = endMillis;
        if (safeEnd <= startMillis) {
            safeEnd = startMillis + DEFAULT_DURATION_MS;
        }
        ContentValues values = new ContentValues();
        values.put(Events.CALENDAR_ID, calendarId);
        values.put(Events.TITLE, title);
        values.put(Events.DTSTART, startMillis);
        values.put(Events.DTEND, safeEnd);
        values.put(Events.EVENT_TIMEZONE, "Asia/Seoul");
        values.put(Events.EVENT_END_TIMEZONE, "Asia/Seoul");
        if (description != null && !description.trim().isEmpty()) {
            values.put(Events.DESCRIPTION, description.trim());
        }
        if (location != null && !location.trim().isEmpty()) {
            values.put(Events.EVENT_LOCATION, location.trim());
        }
        try {
            Uri uri = resolver.insert(Events.CONTENT_URI, values);
            if (uri == null) {
                return -1L;
            }
            try {
                return ContentUris.parseId(uri);
            } catch (Exception ignored) {
                return 0L; // id 파싱만 실패해도 삽입은 성공
            }
        } catch (Exception error) {
            return -1L;
        }
    }

    // ---- Gemini Live 도구 JSON ----

    /** add_calendar_event 도구. */
    public static String addEventJson(Context context, JSONObject args) {
        try {
            if (!hasWritePermission(context)) {
                return NotificationStore.errorJson("calendar_permission_denied",
                        "캘린더 권한이 없습니다. 메인 화면의 [📅 캘린더 권한 허용]을 눌러 허용해 주세요.");
            }
            String title = args == null ? "" : args.optString("title", "").trim();
            if (title.isEmpty()) {
                return NotificationStore.errorJson("no_title", "일정 제목이 비어 있습니다.");
            }
            String startText = args == null ? "" : args.optString("start_iso", "").trim();
            if (startText.isEmpty() && args != null) {
                startText = args.optString("start", "").trim();
            }
            if (startText.isEmpty()) {
                return NotificationStore.errorJson("no_start_time",
                        "일정 시작 시각(start_iso)이 필요합니다.");
            }
            long start;
            long end = 0L;
            try {
                start = parseSeoulMillis(startText);
                String endText = args == null ? "" : args.optString("end_iso", "").trim();
                if (endText.isEmpty() && args != null) {
                    endText = args.optString("end", "").trim();
                }
                if (!endText.isEmpty()) {
                    end = parseSeoulMillis(endText);
                }
            } catch (IllegalArgumentException bad) {
                return NotificationStore.errorJson("invalid_time",
                        "날짜·시각을 이해하지 못했습니다: " + bad.getMessage());
            }
            if (end <= start) {
                end = start + DEFAULT_DURATION_MS;
            }
            String description = args == null ? "" : args.optString("description", "");
            String location = args == null ? "" : args.optString("location", "");
            long id = insertEvent(context, title, start, end, description, location);
            if (id < 0) {
                return NotificationStore.errorJson("no_writable_calendar",
                        "쓸 수 있는 캘린더가 없습니다. 폰 캘린더 앱에 Google·삼성 계정 캘린더가 있는지 확인해 주세요.");
            }
            JSONObject out = new JSONObject();
            out.put("ok", true);
            out.put("id", id);
            out.put("title", title);
            out.put("start", formatKorean(start));
            out.put("end", formatKorean(end));
            out.put("start_iso", toIso(start));
            out.put("end_iso", toIso(end));
            return out.toString();
        } catch (SecurityException denied) {
            return NotificationStore.errorJson("calendar_permission_denied",
                    "캘린더 권한이 없습니다. 메인 화면의 [📅 캘린더 권한 허용]을 눌러 허용해 주세요.");
        } catch (Exception error) {
            return NotificationStore.errorJson("insert_failed",
                    "일정을 저장하지 못했습니다: " + error.getMessage());
        }
    }

    /** list_calendar_events 도구. date_iso 가 비면 오늘(한국 시간). */
    public static String listEventsJson(Context context, JSONObject args) {
        try {
            if (!hasReadPermission(context)) {
                return NotificationStore.errorJson("calendar_permission_denied",
                        "캘린더 권한이 없습니다. 메인 화면의 [📅 캘린더 권한 허용]을 눌러 허용해 주세요.");
            }
            String dateText = args == null ? "" : args.optString("date_iso", "").trim();
            if (dateText.isEmpty() && args != null) {
                dateText = args.optString("date", "").trim();
            }
            long now = System.currentTimeMillis();
            long[] range;
            try {
                range = dayRange(dateText, now);
            } catch (IllegalArgumentException bad) {
                return NotificationStore.errorJson("invalid_date",
                        "날짜를 이해하지 못했습니다: " + bad.getMessage());
            }
            List<Event> events = eventsForDay(context, range[0], range[1]);
            JSONArray array = new JSONArray();
            for (Event event : events) {
                JSONObject item = new JSONObject();
                item.put("title", event.title);
                item.put("all_day", event.allDay);
                item.put("start", event.allDay ? "종일" : Instant.ofEpochMilli(event.begin)
                        .atZone(SEOUL).format(HM_FORMATTER));
                item.put("end", event.allDay ? "종일" : Instant.ofEpochMilli(event.end)
                        .atZone(SEOUL).format(HM_FORMATTER));
                item.put("start_iso", toIso(event.begin));
                item.put("end_iso", toIso(event.end));
                if (!event.location.isEmpty()) {
                    item.put("location", event.location);
                }
                if (!event.description.isEmpty()) {
                    item.put("description", event.description);
                }
                if (!event.calendarName.isEmpty()) {
                    item.put("calendar", event.calendarName);
                }
                array.put(item);
            }
            ZonedDateTime dayStart = Instant.ofEpochMilli(range[0]).atZone(SEOUL);
            JSONObject out = new JSONObject();
            out.put("ok", true);
            out.put("date", String.format(Locale.KOREAN, "%04d-%02d-%02d (%s)",
                    dayStart.getYear(), dayStart.getMonthValue(), dayStart.getDayOfMonth(),
                    weekdayKorean(dayStart.getDayOfWeek().getValue())));
            out.put("count", array.length());
            out.put("events", array);
            if (array.length() == 0) {
                out.put("message", "일정이 없습니다.");
            }
            return out.toString();
        } catch (SecurityException denied) {
            return NotificationStore.errorJson("calendar_permission_denied",
                    "캘린더 권한이 없습니다. 메인 화면의 [📅 캘린더 권한 허용]을 눌러 허용해 주세요.");
        } catch (Exception error) {
            return NotificationStore.errorJson("list_failed",
                    "일정을 불러오지 못했습니다: " + error.getMessage());
        }
    }
}
