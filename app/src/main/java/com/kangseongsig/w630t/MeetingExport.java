package com.kangseongsig.w630t;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.Locale;

/**
 * 1.0.3 — 정리된 회의록을 글(.txt)으로 만들어 복사·공유·파일 저장에 쓰게 한다.
 */
public final class MeetingExport {

    private static final String FOLDER = "에어보이스AI";

    private MeetingExport() {
    }

    /** 제목·날짜·길이와 회의록 네 절을 합친 글. 공유와 파일 저장에 이 글을 쓴다. */
    public static String buildExportText(MeetingRecord record) {
        if (record == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        sb.append(record.title).append('\n');
        sb.append(MeetingRecord.formatDateTime(record.createdAt))
                .append(" · 길이 ").append(MeetingRecord.formatDuration(record.durationMs));
        sb.append("\n\n");
        if (record.minutes != null) {
            sb.append(record.minutes.toPlainText());
        }
        return sb.toString();
    }

    /** 파일 이름으로 쓸 수 없는 문자를 '_' 로 바꾸고 ".txt" 를 붙인다. */
    public static String safeFileName(String title) {
        String base = title == null ? "" : title.trim();
        if (base.isEmpty()) {
            base = "회의록";
        }
        base = base.replaceAll("[\\\\/:*?\"<>|\\r\\n\\t]+", "_");
        if (base.length() > 80) {
            base = base.substring(0, 80);
        }
        return base + ".txt";
    }

    /**
     * 회의록을 폰의 [다운로드/에어보이스AI] 폴더에 .txt 파일로 저장한다.
     *
     * @return 저장한 위치(화면 안내용)
     */
    public static String saveToDownloads(Context context, MeetingRecord record) throws Exception {
        String name = safeFileName(record.title + " 회의록");
        byte[] data = buildExportText(record).getBytes("UTF-8");
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentResolver resolver = context.getContentResolver();
            ContentValues values = new ContentValues();
            values.put(MediaStore.Downloads.DISPLAY_NAME, name);
            values.put(MediaStore.Downloads.MIME_TYPE, "text/plain");
            values.put(MediaStore.Downloads.RELATIVE_PATH,
                    Environment.DIRECTORY_DOWNLOADS + "/" + FOLDER);
            values.put(MediaStore.Downloads.IS_PENDING, 1);
            Uri uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri == null) {
                throw new IllegalStateException("다운로드 폴더에 접근하지 못했습니다.");
            }
            OutputStream out = resolver.openOutputStream(uri);
            if (out == null) {
                throw new IllegalStateException("저장할 파일을 열지 못했습니다.");
            }
            try {
                out.write(data);
            } finally {
                out.close();
            }
            values.clear();
            values.put(MediaStore.Downloads.IS_PENDING, 0);
            resolver.update(uri, values, null, null);
            return String.format(Locale.ROOT, "Downloads/%s/%s", FOLDER, name);
        }
        File dir = new File(Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOWNLOADS), FOLDER);
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IllegalStateException("다운로드 폴더를 만들지 못했습니다.");
        }
        File file = new File(dir, name);
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(data);
        }
        return file.getAbsolutePath();
    }
}
