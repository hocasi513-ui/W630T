package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.provider.MediaStore;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 0.8.0 — 갤러리(MediaStore) 저장: 이름·형식·RELATIVE_PATH·IS_PENDING 처리(만들기 → 쓰기 → 공개/지우기)와
 * 이미 가져온 파일 기록.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class GallerySaverTest {

    private Context app;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        Prefs.clearImportedMedia(app);
        Prefs.setSaveGallery(app, true);
    }

    // ---- 1. 이름·형식 ----

    @Test
    public void photoDisplayNameHasStampAndJpgExtension() {
        String name = GallerySaver.photoDisplayName(1_700_000_000_000L);
        assertTrue(name.startsWith("AVAI_"));
        assertTrue(name.endsWith(".jpg"));
        assertEquals("두 번 찍은 사진 이름이 겹치지 않는다",
                2, new HashSet<>(Arrays.asList(GallerySaver.photoDisplayName(1_700_000_000_000L),
                        GallerySaver.photoDisplayName(1_700_000_000_001L))).size());
    }

    @Test
    public void mimeTypesByExtension() {
        assertEquals("image/jpeg", GallerySaver.mimeTypeFor("IMG_0001.jpg"));
        assertEquals("image/jpeg", GallerySaver.mimeTypeFor("IMG_0001.JPEG"));
        assertEquals("image/png", GallerySaver.mimeTypeFor("a.png"));
        assertEquals("image/heic", GallerySaver.mimeTypeFor("a.HEIC"));
        assertEquals("video/mp4", GallerySaver.mimeTypeFor("VID_0001.mp4"));
        assertEquals("video/quicktime", GallerySaver.mimeTypeFor("VID_0001.mov"));
        assertEquals("video/x-m4v", GallerySaver.mimeTypeFor("VID_0001.m4v"));
        assertEquals("application/octet-stream", GallerySaver.mimeTypeFor("unknown.xyz"));
    }

    // ---- 2. MediaStore 값(Android 10+) ----

    @Test
    public void insertValuesCarryRelativePathMimeAndPendingFlag() {
        ContentValues photo = GallerySaver.insertValues("AVAI_1.jpg", "image/jpeg", false, 1234);
        assertEquals("Pictures/AirVoiceAI/", photo.getAsString(MediaStore.MediaColumns.RELATIVE_PATH));
        assertEquals("image/jpeg", photo.getAsString(MediaStore.MediaColumns.MIME_TYPE));
        assertEquals("AVAI_1.jpg", photo.getAsString(MediaStore.MediaColumns.DISPLAY_NAME));
        assertEquals(Integer.valueOf(1), photo.getAsInteger(MediaStore.MediaColumns.IS_PENDING));
        assertEquals(Long.valueOf(1234), photo.getAsLong(MediaStore.MediaColumns.SIZE));

        ContentValues video = GallerySaver.insertValues("VID_1.mp4", "video/mp4", true, -1);
        assertEquals("Movies/AirVoiceAI/", video.getAsString(MediaStore.MediaColumns.RELATIVE_PATH));
        assertEquals("video/mp4", video.getAsString(MediaStore.MediaColumns.MIME_TYPE));
        assertEquals(Integer.valueOf(1), video.getAsInteger(MediaStore.MediaColumns.IS_PENDING));
        assertFalse("크기를 모르면 SIZE 를 넣지 않는다",
                video.containsKey(MediaStore.MediaColumns.SIZE));

        ContentValues done = GallerySaver.publishValues();
        assertEquals("다 쓰면 IS_PENDING=0", Integer.valueOf(0),
                done.getAsInteger(MediaStore.MediaColumns.IS_PENDING));
    }

    // ---- 3. 저장 순서(가짜 저장소) ----

    /** 호출 순서를 기록하는 가짜 갤러리 저장소. */
    private static final class FakeStore implements GallerySaver.Store {
        final List<String> calls = new ArrayList<>();
        final ByteArrayOutputStream written = new ByteArrayOutputStream();
        Uri uri = Uri.parse("content://media/external/images/media/42");
        boolean failOpen = false;
        boolean failWrite = false;
        boolean insertReturnsNull = false;
        String lastDisplayName;
        String lastMime;
        boolean lastVideo;
        long lastSize = -2;
        boolean published;
        boolean deleted;

        @Override
        public Uri insert(String displayName, String mimeType, boolean video, long sizeBytes) {
            calls.add("insert");
            lastDisplayName = displayName;
            lastMime = mimeType;
            lastVideo = video;
            lastSize = sizeBytes;
            if (insertReturnsNull) {
                return null;
            }
            return uri;
        }

        @Override
        public OutputStream open(Uri uri) throws IOException {
            calls.add("open");
            if (failOpen) {
                throw new IOException("open failed");
            }
            return new OutputStream() {
                @Override
                public void write(int b) throws IOException {
                    if (failWrite) {
                        throw new IOException("disk full");
                    }
                    written.write(b);
                }

                @Override
                public void write(byte[] b, int off, int len) throws IOException {
                    if (failWrite) {
                        throw new IOException("disk full");
                    }
                    written.write(b, off, len);
                }
            };
        }

        @Override
        public void publish(Uri uri) {
            calls.add("publish");
            published = true;
        }

        @Override
        public void delete(Uri uri) {
            calls.add("delete");
            deleted = true;
        }
    }

    @Test
    public void saveStreamInsertsWritesThenPublishes() {
        FakeStore store = new FakeStore();
        byte[] jpeg = new byte[] {(byte) 0xFF, (byte) 0xD8, 1, 2, 3, (byte) 0xFF, (byte) 0xD9};
        GallerySaver.Result result = GallerySaver.saveStream(store, "IMG_0001.jpg", false,
                new ByteArrayInputStream(jpeg), jpeg.length);

        assertTrue(result.saved);
        assertEquals(store.uri, result.uri);
        assertEquals("IMG_0001.jpg", result.displayName);
        assertEquals("만들기 → 쓰기 → 공개 순서", Arrays.asList("insert", "open", "publish"), store.calls);
        assertEquals("image/jpeg", store.lastMime);
        assertFalse("사진은 Pictures", store.lastVideo);
        assertEquals(jpeg.length, store.lastSize);
        assertEquals("내용이 그대로 들어갔다", jpeg.length, store.written.size());
        assertEquals(jpeg[1], store.written.toByteArray()[1]);
        assertFalse(store.deleted);
    }

    @Test
    public void saveStreamUsesVideoCollectionFlagForVideos() {
        FakeStore store = new FakeStore();
        byte[] mp4 = "fake-mp4-data".getBytes(StandardCharsets.UTF_8);
        GallerySaver.Result result = GallerySaver.saveStream(store, "VID_0002.mp4", true,
                new ByteArrayInputStream(mp4), mp4.length);
        assertTrue(result.saved);
        assertTrue("영상은 Movies", store.lastVideo);
        assertEquals("video/mp4", store.lastMime);
    }

    @Test
    public void saveStreamDeletesPendingRowWhenWriteFails() {
        FakeStore store = new FakeStore();
        store.failWrite = true;
        byte[] data = new byte[] {1, 2, 3, 4};
        GallerySaver.Result result = GallerySaver.saveStream(store, "IMG_0001.jpg", false,
                new ByteArrayInputStream(data), data.length);
        assertFalse(result.saved);
        assertNotNull(result.error);
        assertTrue("쓰다가 실패하면 만든 항목을 지운다", store.deleted);
        assertFalse("공개하지 않는다", store.published);
        assertEquals(Arrays.asList("insert", "open", "delete"), store.calls);
    }

    @Test
    public void saveStreamDeletesPendingRowWhenOpenFails() {
        FakeStore store = new FakeStore();
        store.failOpen = true;
        GallerySaver.Result result = GallerySaver.saveStream(store, "IMG_0001.jpg", false,
                new ByteArrayInputStream(new byte[] {1}), 1);
        assertFalse(result.saved);
        assertTrue(store.deleted);
        assertFalse(store.published);
    }

    @Test
    public void saveStreamReportsFailureWhenInsertReturnsNull() {
        FakeStore store = new FakeStore();
        store.insertReturnsNull = true;
        GallerySaver.Result result = GallerySaver.saveStream(store, "IMG_0001.jpg", false,
                new ByteArrayInputStream(new byte[] {1}), 1);
        assertFalse(result.saved);
        assertFalse(store.published);
        assertFalse(store.deleted);
        assertEquals(Arrays.asList("insert"), store.calls);
    }

    @Test
    public void saveStreamRejectsEmptyInput() {
        FakeStore store = new FakeStore();
        assertFalse(GallerySaver.saveStream(store, "IMG_0001.jpg", false, null, 0).saved);
        assertTrue(store.calls.isEmpty());
        assertEquals("빈 사진", false, GallerySaver.saveImage(app, new byte[0], 0L).saved);
    }

    // ---- 4. 실제 MediaStore 경로(Robolectric) ----

    @Test
    public void saveImageUsesMediaStoreOnAndroid10AndAbove() {
        byte[] jpeg = new byte[] {(byte) 0xFF, (byte) 0xD8, 10, 20, 30, (byte) 0xFF, (byte) 0xD9};
        GallerySaver.Result result = GallerySaver.saveImage(app, jpeg, 1_700_000_000_000L);
        assertTrue("저장 성공: " + result.error, result.saved);
        assertNotNull(result.uri);
        assertTrue(result.displayName.startsWith("AVAI_"));
        assertTrue(result.displayName.endsWith(".jpg"));
    }

    // ---- 5. 설정 기본값과 이미 가져온 파일 기록 ----

    @Test
    public void saveGalleryDefaultsToOnAndCanBeTurnedOff() {
        assertTrue("기본값 켜짐", Prefs.saveGallery(app));
        Prefs.setSaveGallery(app, false);
        assertFalse(Prefs.saveGallery(app));
        Prefs.setSaveGallery(app, true);
        assertTrue(Prefs.saveGallery(app));
    }

    @Test
    public void importedMediaRecordsAndClearsNames() {
        assertTrue(Prefs.importedMedia(app).isEmpty());
        Prefs.markMediaImported(app, "IMG_0001.jpg");
        Prefs.markMediaImported(app, "VID_0002.mp4");
        Prefs.markMediaImported(app, "  ");
        Prefs.markMediaImported(app, null);
        Set<String> imported = Prefs.importedMedia(app);
        assertEquals(2, imported.size());
        assertTrue(imported.contains("IMG_0001.jpg"));
        assertTrue(imported.contains("VID_0002.mp4"));

        // 돌려받은 집합을 고쳐도 저장된 값은 그대로다.
        imported.add("FAKE.jpg");
        assertFalse(Prefs.importedMedia(app).contains("FAKE.jpg"));

        assertEquals("이미 가져온 이름은 새 파일 고르기에서 빠진다", 1,
                WifiTransferProtocol.newFiles(Arrays.asList(
                        new WifiTransferProtocol.MediaFile("IMG_0001.jpg", "u", false),
                        new WifiTransferProtocol.MediaFile("IMG_0003.jpg", "u", false)),
                        Prefs.importedMedia(app)).size());

        Prefs.clearImportedMedia(app);
        assertTrue(Prefs.importedMedia(app).isEmpty());
    }
}
