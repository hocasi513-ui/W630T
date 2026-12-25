package com.kangseongsig.w630t;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 1.0.3 — 회의 녹음 메타데이터와 회의록을 앱 내부 저장소에 보관한다.
 *
 * <pre>
 * files/meetings/meetings.json          회의 목록(날짜·시간별 메타데이터 + 회의록)
 * files/meetings/audio/&lt;id&gt;.m4a   녹음 파일 (AAC, MPEG-4 컨테이너)
 * </pre>
 *
 * 쓰기는 임시 파일에 쓴 뒤 바꿔치기(rename)해서 중간에 끊겨도 목록이 깨지지 않게 한다.
 */
public final class MeetingStore {

    private static final String DIR_NAME = "meetings";
    private static final String AUDIO_DIR_NAME = "audio";
    private static final String INDEX_NAME = "meetings.json";
    private static final String AUDIO_EXT = ".m4a";
    private static final Object LOCK = new Object();

    private MeetingStore() {
    }

    public static File dir(Context context) {
        File dir = new File(context.getFilesDir(), DIR_NAME);
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        return dir;
    }

    public static File audioDir(Context context) {
        File dir = new File(dir(context), AUDIO_DIR_NAME);
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        return dir;
    }

    private static File indexFile(Context context) {
        return new File(dir(context), INDEX_NAME);
    }

    /** 녹음 파일 이름에서 폴더를 벗겨 내어 meetings/audio 안의 파일로 만든다. */
    public static File audioFile(Context context, String audioName) {
        String safe = audioName == null ? "" : new File(audioName).getName();
        return new File(audioDir(context), safe);
    }

    /** 새 녹음에 쓸 id. 예: "m20261225-091512-341". */
    public static String newId(long nowMs) {
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.KOREA).format(new Date(nowMs));
        return "m" + stamp + "-" + (nowMs % 1000);
    }

    /** 새 녹음 파일 이름: id + ".m4a". */
    public static String audioNameFor(String id) {
        return id + AUDIO_EXT;
    }

    /** 저장된 회의 목록(최신순). status 가 summarizing 으로 남아 있는 기록은 그대로 돌려준다. */
    public static List<MeetingRecord> list(Context context) {
        synchronized (LOCK) {
            return parseIndex(readIndex(context));
        }
    }

    public static MeetingRecord get(Context context, String id) {
        if (id == null || id.isEmpty()) {
            return null;
        }
        for (MeetingRecord record : list(context)) {
            if (id.equals(record.id)) {
                return record;
            }
        }
        return null;
    }

    /** 같은 id 가 있으면 바꾸고 없으면 넣는다. */
    public static void upsert(Context context, MeetingRecord record) {
        if (record == null || record.id == null || record.id.isEmpty()) {
            return;
        }
        synchronized (LOCK) {
            List<MeetingRecord> records = parseIndex(readIndex(context));
            boolean replaced = false;
            for (int i = 0; i < records.size(); i++) {
                if (records.get(i).id.equals(record.id)) {
                    records.set(i, record);
                    replaced = true;
                    break;
                }
            }
            if (!replaced) {
                records.add(record);
            }
            writeIndex(context, serializeIndex(records));
        }
    }

    /** 회의록만 갱신한다. 기록이 없으면 false. */
    public static boolean saveMinutes(Context context, String id, MeetingMinutes minutes) {
        synchronized (LOCK) {
            MeetingRecord record = get(context, id);
            if (record == null) {
                return false;
            }
            record.minutes = minutes;
            record.summarizedAt = System.currentTimeMillis();
            record.status = minutes != null && !minutes.isEmpty() ? MeetingRecord.STATUS_DONE
                    : MeetingRecord.STATUS_RECORDED;
            record.error = "";
            upsert(context, record);
            return true;
        }
    }

    /** 기록과 녹음 파일을 함께 지운다. 지운 기록이 있으면 true. */
    public static boolean delete(Context context, String id) {
        if (id == null || id.isEmpty()) {
            return false;
        }
        synchronized (LOCK) {
            List<MeetingRecord> records = parseIndex(readIndex(context));
            MeetingRecord removed = null;
            for (int i = 0; i < records.size(); i++) {
                if (records.get(i).id.equals(id)) {
                    removed = records.remove(i);
                    break;
                }
            }
            if (removed == null) {
                return false;
            }
            writeIndex(context, serializeIndex(records));
            if (!removed.audioName.isEmpty()) {
                //noinspection ResultOfMethodCallIgnored
                audioFile(context, removed.audioName).delete();
            }
            return true;
        }
    }

    // ---- 파일 읽기·쓰기 ----

    static String readIndex(Context context) {
        File file = indexFile(context);
        if (!file.exists()) {
            return "";
        }
        try (FileInputStream in = new FileInputStream(file)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
            }
            return new String(out.toByteArray(), "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    private static void writeIndex(Context context, String json) {
        File file = indexFile(context);
        File tmp = new File(file.getParentFile(), INDEX_NAME + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(json.getBytes("UTF-8"));
            out.getFD().sync();
        } catch (Exception ignored) {
            return;
        }
        if (!tmp.renameTo(file)) {
            //renameTo 가 안 되면 직접 덮어쓴다.
            try (FileOutputStream out = new FileOutputStream(file)) {
                out.write(json.getBytes("UTF-8"));
            } catch (Exception ignored) {
            }
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
    }

    /** 목록을 JSON 문자열로 만든다(최신순). */
    static String serializeIndex(List<MeetingRecord> records) {
        JSONArray array = new JSONArray();
        List<MeetingRecord> sorted = new ArrayList<>(records);
        Collections.sort(sorted, new Comparator<MeetingRecord>() {
            @Override
            public int compare(MeetingRecord a, MeetingRecord b) {
                return Long.compare(b.createdAt, a.createdAt);
            }
        });
        for (MeetingRecord record : sorted) {
            try {
                array.put(record.toJson());
            } catch (Exception ignored) {
            }
        }
        return array.toString();
    }

    /** JSON 문자열에서 회의 목록을 꺼낸다(최신순). 깨진 항목은 건너뛴다. */
    static List<MeetingRecord> parseIndex(String json) {
        List<MeetingRecord> out = new ArrayList<>();
        if (json == null || json.trim().isEmpty()) {
            return out;
        }
        try {
            JSONArray array = new JSONArray(json);
            for (int i = 0; i < array.length(); i++) {
                MeetingRecord record = MeetingRecord.fromJson(array.optJSONObject(i));
                if (record != null) {
                    out.add(record);
                }
            }
        } catch (Exception ignored) {
        }
        Collections.sort(out, new Comparator<MeetingRecord>() {
            @Override
            public int compare(MeetingRecord a, MeetingRecord b) {
                return Long.compare(b.createdAt, a.createdAt);
            }
        });
        return out;
    }
}
