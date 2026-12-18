package com.kangseongsig.w630t;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Log;

import androidx.annotation.RequiresApi;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 0.8.0 — 앱이 받은 사진·영상을 폰 갤러리(MediaStore)에 저장한다.
 *
 * <p>사진은 {@code Pictures/AirVoiceAI}, 영상은 {@code Movies/AirVoiceAI} 앨범으로 들어간다.
 * Android 10(Q) 이상은 MediaStore 에 {@code IS_PENDING=1} 로 항목을 만든 뒤 내용을 쓰고
 * 다 쓴 다음 {@code IS_PENDING=0} 으로 바꿔 다른 앱이 반쯤 쓴 파일을 보지 않게 한다.
 * 실패하면 만든 항목을 지운다.
 *
 * <p>Android 9 이하는 공용 Pictures/Movies 폴더에 파일을 쓰고 MediaScanner 에 알린다
 * (WRITE_EXTERNAL_STORAGE 권한 필요).
 */
public final class GallerySaver {

    private static final String TAG = "GallerySaver";

    /** 갤러리 안의 앨범 이름. */
    public static final String ALBUM = "AirVoiceAI";
    /** MediaStore RELATIVE_PATH (끝의 '/' 포함). */
    public static final String PICTURES_RELATIVE_PATH = "Pictures/" + ALBUM + "/";
    public static final String MOVIES_RELATIVE_PATH = "Movies/" + ALBUM + "/";

    private GallerySaver() {
    }

    /** 저장 결과. */
    public static final class Result {
        public final boolean saved;
        public final Uri uri;
        public final String displayName;
        public final String error;

        private Result(boolean saved, Uri uri, String displayName, String error) {
            this.saved = saved;
            this.uri = uri;
            this.displayName = displayName;
            this.error = error;
        }

        static Result ok(String displayName, Uri uri) {
            return new Result(true, uri, displayName, null);
        }

        static Result fail(String displayName, String error) {
            return new Result(false, null, displayName,
                    error == null || error.isEmpty() ? "갤러리에 저장하지 못했습니다" : error);
        }
    }

    /**
     * 갤러리 저장소를 추상화한다. 실제 앱은 [MediaStoreStore] 를 쓰고,
     * 단위 시험은 가짜 구현을 넣어 저장 순서(만들기 → 쓰기 → 공개/지우기)를 확인한다.
     */
    public interface Store {
        /** 빈 갤러리 항목을 만든다(아직 공개 전 상태). 실패하면 null. */
        Uri insert(String displayName, String mimeType, boolean video, long sizeBytes);

        /** 그 항목에 내용을 쓸 출력 스트림. */
        OutputStream open(Uri uri) throws IOException;

        /** 다 쓴 항목을 공개한다(IS_PENDING 해제). */
        void publish(Uri uri);

        /** 실패한 항목을 지운다. */
        void delete(Uri uri);
    }

    // ---- 이름·형식 ----

    /** 예: {@code AVAI_20261219_080355_123.jpg} */
    public static String photoDisplayName(long timeMs) {
        return "AVAI_" + stamp(timeMs) + ".jpg";
    }

    public static String stamp(long timeMs) {
        return new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(new Date(timeMs));
    }

    /** 파일 이름으로 MIME 형식을 정한다. 모르면 {@code application/octet-stream}. */
    public static String mimeTypeFor(String fileName) {
        String ext = WifiTransferProtocol.extensionOf(fileName);
        switch (ext) {
            case "jpg":
            case "jpeg":
                return "image/jpeg";
            case "png":
                return "image/png";
            case "heic":
            case "heif":
                return "image/heic";
            case "webp":
                return "image/webp";
            case "mp4":
                return "video/mp4";
            case "mov":
                return "video/quicktime";
            case "m4v":
                return "video/x-m4v";
            case "webm":
                return "video/webm";
            case "opus":
                return "audio/opus";
            case "ogg":
                return "audio/ogg";
            case "mp3":
                return "audio/mpeg";
            default:
                return "application/octet-stream";
        }
    }

    // ---- MediaStore 값 ----

    /**
     * Android 10+ MediaStore 에 넣을 값. RELATIVE_PATH·MIME_TYPE·IS_PENDING(1)을 채운다.
     * 시험에서 그대로 확인할 수 있게 따로 둔다.
     */
    public static ContentValues insertValues(String displayName, String mimeType, boolean video,
                                             long sizeBytes) {
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, displayName);
        values.put(MediaStore.MediaColumns.MIME_TYPE, mimeType);
        values.put(MediaStore.MediaColumns.RELATIVE_PATH,
                video ? MOVIES_RELATIVE_PATH : PICTURES_RELATIVE_PATH);
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);
        if (sizeBytes > 0) {
            values.put(MediaStore.MediaColumns.SIZE, sizeBytes);
        }
        return values;
    }

    public static ContentValues publishValues() {
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.IS_PENDING, 0);
        return values;
    }

    // ---- 저장 순서(시험 가능한 핵심) ----

    /**
     * 입력 스트림을 갤러리에 저장한다: 항목 만들기(IS_PENDING=1) → 내용 쓰기 → 공개(IS_PENDING=0).
     * 어디서든 실패하면 만든 항목을 지우고 saved=false 를 돌려준다.
     */
    public static Result saveStream(Store store, String displayName, boolean video,
                                    InputStream input, long sizeBytes) {
        if (store == null) {
            return Result.fail(displayName, "갤러리 저장소를 열 수 없습니다");
        }
        if (input == null) {
            return Result.fail(displayName, "받은 내용이 없습니다");
        }
        String mime = mimeTypeFor(displayName);
        Uri uri = null;
        try {
            uri = store.insert(displayName, mime, video, sizeBytes);
            if (uri == null) {
                return Result.fail(displayName, "갤러리에 항목을 만들지 못했습니다");
            }
            OutputStream out = store.open(uri);
            if (out == null) {
                throw new IOException("갤러리 항목을 열지 못했습니다");
            }
            try {
                copy(input, out);
                out.flush();
            } finally {
                try {
                    out.close();
                } catch (IOException ignored) {
                }
            }
            store.publish(uri);
            return Result.ok(displayName, uri);
        } catch (Exception e) {
            Log.w(TAG, "gallery save failed: " + displayName, e);
            if (uri != null) {
                try {
                    store.delete(uri);
                } catch (Exception ignored) {
                }
            }
            return Result.fail(displayName, e.getMessage());
        }
    }

    private static long copy(InputStream in, OutputStream out) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        long total = 0;
        while (true) {
            int read = in.read(buffer);
            if (read < 0) {
                break;
            }
            out.write(buffer, 0, read);
            total += read;
        }
        return total;
    }

    // ---- 실제 저장 ----

    /** 안경 카메라로 찍은 JPEG 사진을 갤러리에 저장한다. */
    public static Result saveImage(Context context, byte[] jpeg, long takenAtMs) {
        if (jpeg == null || jpeg.length == 0) {
            return Result.fail("photo", "사진 내용이 비어 있습니다");
        }
        String name = photoDisplayName(takenAtMs);
        return saveAuto(context, name, false, new ByteArrayInputStream(jpeg), jpeg.length);
    }

    /**
     * Android 10+ 는 MediaStore 에, 그 아래는 공용 폴더에 파일로 저장한다.
     * [displayName] 은 확장자를 포함한 파일 이름, [video] 면 Movies/AirVoiceAI 로 간다.
     */
    public static Result saveAuto(Context context, String displayName, boolean video,
                                  InputStream input, long sizeBytes) {
        if (context == null) {
            return Result.fail(displayName, "앱 정보를 찾을 수 없습니다");
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return saveStream(new MediaStoreStore(context), displayName, video, input, sizeBytes);
        }
        return saveLegacyFile(context, displayName, video, input);
    }

    /** Android 9 이하: 공용 Pictures/Movies 폴더에 쓰고 MediaScanner 로 갤러리에 알린다. */
    @SuppressWarnings("deprecation")
    private static Result saveLegacyFile(Context context, String displayName, boolean video,
                                         InputStream input) {
        File dir = new File(Environment.getExternalStoragePublicDirectory(
                video ? Environment.DIRECTORY_MOVIES : Environment.DIRECTORY_PICTURES), ALBUM);
        try {
            if (!dir.exists() && !dir.mkdirs()) {
                return Result.fail(displayName, "저장 폴더를 만들지 못했습니다");
            }
            File target = new File(dir, displayName);
            try (FileOutputStream out = new FileOutputStream(target)) {
                copy(input, out);
                out.flush();
            }
            String mime = mimeTypeFor(displayName);
            try {
                MediaScannerConnection.scanFile(context, new String[] {target.getAbsolutePath()},
                        new String[] {mime}, null);
            } catch (Exception e) {
                Log.w(TAG, "media scan failed", e);
            }
            return Result.ok(displayName, Uri.fromFile(target));
        } catch (Exception e) {
            Log.w(TAG, "legacy gallery save failed: " + displayName, e);
            return Result.fail(displayName, e.getMessage());
        }
    }

    /** Android 10+ MediaStore 구현. */
    @RequiresApi(Build.VERSION_CODES.Q)
    static final class MediaStoreStore implements Store {
        private final ContentResolver resolver;

        MediaStoreStore(Context context) {
            this.resolver = context.getContentResolver();
        }

        @Override
        public Uri insert(String displayName, String mimeType, boolean video, long sizeBytes) {
            Uri collection = video
                    ? MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                    : MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
            return resolver.insert(collection, insertValues(displayName, mimeType, video, sizeBytes));
        }

        @Override
        public OutputStream open(Uri uri) throws IOException {
            return resolver.openOutputStream(uri);
        }

        @Override
        public void publish(Uri uri) {
            resolver.update(uri, publishValues(), null, null);
        }

        @Override
        public void delete(Uri uri) {
            resolver.delete(uri, null, null);
        }
    }

    /** UTF-8 바이트를 문자열로 (시험·로그용). */
    static String describe(byte[] data) {
        return data == null ? "" : new String(data, StandardCharsets.UTF_8);
    }
}
