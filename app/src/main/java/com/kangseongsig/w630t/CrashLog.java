package com.kangseongsig.w630t;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 예기치 못한 크래시의 원인을 폰 안에 남긴다.
 *
 * 앱이 아무 말 없이 꺼지면 사용자는 원인을 알 수 없으므로,
 * 마지막 오류 내용을 파일로 남겨 두고 다음 실행 때 화면에 보여 준다.
 */
public final class CrashLog {

    private static final String TAG = "CrashLog";
    private static final String FILE_NAME = "last_crash.txt";

    private CrashLog() {
    }

    private static File file(Context context) {
        return new File(context.getApplicationContext().getFilesDir(), FILE_NAME);
    }

    /** 오류 내용을 파일에 덮어쓴다. 이 함수는 어떤 경우에도 예외를 밖으로 던지지 않는다. */
    public static synchronized void record(Context context, Throwable error) {
        if (context == null || error == null) {
            return;
        }
        FileOutputStream out = null;
        try {
            StringWriter writer = new StringWriter();
            writer.write(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.KOREA)
                    .format(new Date()));
            writer.write("\n");
            error.printStackTrace(new PrintWriter(writer));

            out = new FileOutputStream(file(context), false);
            out.write(writer.toString().getBytes("UTF-8"));
            out.flush();
        } catch (Throwable failed) {
            Log.w(TAG, "크래시 기록을 남기지 못했습니다", failed);
        } finally {
            if (out != null) {
                try {
                    out.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** 지난번에 남긴 오류 내용. 없으면 null. */
    public static synchronized String read(Context context) {
        if (context == null) {
            return null;
        }
        FileInputStream in = null;
        try {
            File target = file(context);
            if (!target.exists() || target.length() <= 0) {
                return null;
            }
            byte[] buffer = new byte[(int) target.length()];
            in = new FileInputStream(target);
            int read = in.read(buffer);
            if (read <= 0) {
                return null;
            }
            return new String(buffer, 0, read, "UTF-8");
        } catch (Throwable failed) {
            Log.w(TAG, "크래시 기록을 읽지 못했습니다", failed);
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** 보여 준 뒤에는 지운다. */
    public static synchronized void clear(Context context) {
        try {
            File target = file(context);
            if (target.exists()) {
                target.delete();
            }
        } catch (Throwable failed) {
            Log.w(TAG, "크래시 기록을 지우지 못했습니다", failed);
        }
    }
}
