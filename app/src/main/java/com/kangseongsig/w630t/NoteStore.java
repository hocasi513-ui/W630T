package com.kangseongsig.w630t;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** 대화 노트를 앱 내부 저장소에 파일로 남긴다. */
public final class NoteStore {

    private static final String DIR_NAME = "notes";
    private static final String PREFIX = "note-";

    private NoteStore() {
    }

    public static File dir(Context context) {
        File dir = new File(context.getFilesDir(), DIR_NAME);
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        return dir;
    }

    public static File save(Context context, String title, String body) {
        String stamp = new SimpleDateFormat("yyyy-MM-dd_HHmmss", Locale.KOREA).format(new Date());
        File file = new File(dir(context), PREFIX + stamp + ".txt");
        String header = title + "\n" + new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.KOREA)
                .format(new Date()) + "\n\n";
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write((header + body).getBytes("UTF-8"));
        } catch (Exception ignored) {
        }
        return file;
    }

    public static List<File> list(Context context) {
        File[] files = dir(context).listFiles();
        List<File> result = new ArrayList<>();
        if (files == null) {
            return result;
        }
        result.addAll(Arrays.asList(files));
        result.sort(new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return b.getName().compareTo(a.getName());
            }
        });
        return result;
    }

    public static String read(File file) {
        StringBuilder builder = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(new FileInputStream(file), "UTF-8"))) {
            String line;
            while ((line = reader.readLine()) != null) {
                builder.append(line).append('\n');
            }
        } catch (Exception ignored) {
        }
        return builder.toString();
    }

    /** 목록에 보여 줄 짧은 제목: 파일명의 날짜 + 첫 줄 일부. */
    public static String title(File file) {
        String name = file.getName();
        String stamp = name.startsWith(PREFIX) ? name.substring(PREFIX.length()) : name;
        int dot = stamp.lastIndexOf('.');
        if (dot > 0) {
            stamp = stamp.substring(0, dot);
        }
        return stamp.replace('_', ' ');
    }

    public static void deleteAll(Context context) {
        File[] files = dir(context).listFiles();
        if (files == null) {
            return;
        }
        for (File file : files) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
        }
    }
}
