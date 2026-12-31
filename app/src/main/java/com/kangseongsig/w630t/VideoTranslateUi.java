package com.kangseongsig.w630t;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;

import androidx.core.content.ContextCompat;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

/**
 * 1.0.7 — 📺 동영상 소리 실시간 번역의 화면 공통 조각.
 *
 * <p>메인 화면과 통역 화면이 같은 안내 창·시작 인텐트·버튼/상태 표시를 쓰도록 모았다.
 * 동작 흐름: [📺 동영상 소리 번역] → 안내 창(유튜브·모르페 지원 / 넷플릭스 등 DRM 앱 무음 차단)
 * → 시스템 MediaProjection 동의 창 → {@link LiveSessionService#ACTION_START_PLAYBACK}.
 */
public final class VideoTranslateUi {

    private VideoTranslateUi() {
    }

    /** 안내 다이얼로그를 띄우고, [계속]을 누르면 onContinue 를 부른다. */
    public static void showGuide(final Activity activity, final Runnable onContinue) {
        if (activity == null || activity.isFinishing()) {
            return;
        }
        new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.playback_guide_title)
                .setMessage(R.string.playback_guide_message)
                .setNegativeButton(R.string.playback_guide_cancel, null)
                .setPositiveButton(R.string.playback_guide_ok, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (onContinue != null) {
                            onContinue.run();
                        }
                    }
                })
                .show();
    }

    /** MediaProjection 동의 결과를 실어 서비스에 보낼 시작 인텐트. */
    static Intent buildStartIntent(Context context, int resultCode, Intent data) {
        Intent intent = new Intent(context, LiveSessionService.class);
        intent.setAction(LiveSessionService.ACTION_START_PLAYBACK);
        intent.putExtra(LiveSessionService.EXTRA_PROJECTION_RESULT_CODE, resultCode);
        intent.putExtra(LiveSessionService.EXTRA_PROJECTION_DATA, data);
        return intent;
    }

    /**
     * 1.0.8 — startForegroundService() 를 불러도 되는지 미리 검사한다.
     *
     * <p>startForegroundService() 로 시작한 서비스는 5초 안에 startForeground() 를 한 번은 불러야 한다
     * (안 부르면 Android 14+ 가 ForegroundServiceDidNotStartInTimeException 으로 앱을 죽인다).
     * 시작할 수 없는 조건이면 아예 서비스를 부르지 않도록 여기서 먼저 걸러 낸다.
     */
    static boolean canStart(Context context, int resultCode, Intent data) {
        if (context == null) {
            return false;
        }
        if (!supported()) {
            return false;
        }
        if (resultCode != Activity.RESULT_OK || data == null) {
            return false;
        }
        if (ApiModePrefs.activeKey(context).isEmpty()) {
            return false;
        }
        // 내부 오디오 캡처(AudioPlaybackCapture)와 비상용 마이크 형식 포그라운드 모두 RECORD_AUDIO 가 필요하다.
        return ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
    }

    /**
     * 서비스에 동영상 소리 번역 시작을 부탁한다(Android 8+ 는 startForegroundService).
     *
     * @return 실제로 시작을 부탁했으면 true. 사전 조건이 맞지 않아 부르지 않았으면 false.
     */
    static boolean startService(Context context, int resultCode, Intent data) {
        if (!canStart(context, resultCode, data)) {
            return false;
        }
        Intent intent = buildStartIntent(context, resultCode, data);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ContextCompat.startForegroundService(context, intent);
        } else {
            context.startService(intent);
        }
        return true;
    }

    /** 서비스에 중지(ACTION_STOP)를 보낸다. */
    static void stopService(Context context) {
        Intent intent = new Intent(context, LiveSessionService.class);
        intent.setAction(LiveSessionService.ACTION_STOP);
        context.startService(intent);
    }

    /** 버튼 글자·색을 지금 상태에 맞춘다. */
    static void renderButton(Button button, boolean active, int offText, int onText) {
        if (button == null) {
            return;
        }
        button.setText(active ? onText : offText);
        button.setBackgroundResource(active
                ? R.drawable.bg_action_card_active : R.drawable.bg_action_card);
        button.setTextColor(ContextCompat.getColor(button.getContext(),
                active ? R.color.accent : R.color.text_primary));
    }

    /** 상태 줄을 지금 상태에 맞춘다(꺼져 있으면 숨김, 무음 경고면 coral). */
    static void renderStatus(TextView view, boolean active, boolean silentStuck, String status) {
        if (view == null) {
            return;
        }
        if (!active) {
            view.setVisibility(View.GONE);
            return;
        }
        view.setVisibility(View.VISIBLE);
        view.setText(status == null || status.isEmpty()
                ? view.getContext().getString(R.string.playback_status_running) : status);
        view.setTextColor(ContextCompat.getColor(view.getContext(),
                silentStuck ? R.color.coral : R.color.text_secondary));
    }

    /** 지금 기기가 내부 오디오 캡처를 지원하는지(Android 10+). */
    static boolean supported() {
        return PlaybackCapture.isSupported(Build.VERSION.SDK_INT);
    }
}
