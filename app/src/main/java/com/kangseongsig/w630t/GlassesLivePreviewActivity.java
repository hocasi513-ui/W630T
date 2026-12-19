package com.kangseongsig.w630t;

import android.Manifest;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.PixelCopy;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;
import android.text.method.ScrollingMovementMethod;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * 0.9.0 — 📡 안경 실시간 화면 (베타).
 *
 * <p>메인 화면의 [📡 안경 실시간 화면 (베타)] 버튼으로 열린다. 화면을 열면 곧바로
 * {@link GlassesLivePreview} 가 안경 실시간 모드(Wi-Fi Direct + RTSP)를 시작하고,
 * 1/4 → 4/4 진행 단계와 진단 문구를 보여 준다. 영상이 오면 SurfaceView 에 그리고
 * [📸 이 장면 물어보기] 로 지금 화면을 캡처해 Gemini 에게 묻는다.
 * [■ 종료] 나 뒤로 가기로 화면을 닫으면 반드시 안경 실시간 모드를 끝낸다.
 */
public class GlassesLivePreviewActivity extends AppCompatActivity
        implements GlassesLivePreview.Listener, SurfaceHolder.Callback {

    private static final int REQUEST_LIVE_PERMISSIONS = 201;

    private TextView statusText;
    private TextView detailText;
    private TextView placeholderText;
    private TextView answerText;
    private Button askButton;
    private Button retryButton;
    private Button stopButton;
    private SurfaceView surfaceView;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private boolean starting;
    private boolean playing;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_glasses_live);
        statusText = findViewById(R.id.liveStatusText);
        detailText = findViewById(R.id.liveDetailText);
        placeholderText = findViewById(R.id.livePlaceholderText);
        answerText = findViewById(R.id.liveAnswerText);
        askButton = findViewById(R.id.liveAskButton);
        retryButton = findViewById(R.id.liveRetryButton);
        stopButton = findViewById(R.id.liveStopButton);
        surfaceView = findViewById(R.id.liveSurfaceView);
        // 0.9.2 — 오류 진단이 길어도 카드가 화면을 넘지 않게 12줄 안에서 위아래로 스크롤한다.
        detailText.setMovementMethod(new ScrollingMovementMethod());
        surfaceView.getHolder().addCallback(this);

        stopButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                closePreview();
            }
        });
        retryButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startPreview();
            }
        });
        askButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                askCurrentFrame();
            }
        });
        PhotoAsk.warmUp(this);
        startPreview();
    }

    @Override
    protected void onDestroy() {
        GlassesLivePreview.stop();
        super.onDestroy();
    }

    // ---- 권한 ----

    private String[] missingPermissions() {
        List<String> missing = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            addIfMissing(missing, Manifest.permission.BLUETOOTH_CONNECT);
            addIfMissing(missing, Manifest.permission.BLUETOOTH_SCAN);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            addIfMissing(missing, Manifest.permission.NEARBY_WIFI_DEVICES);
        } else {
            addIfMissing(missing, Manifest.permission.ACCESS_FINE_LOCATION);
        }
        return missing.toArray(new String[0]);
    }

    private void addIfMissing(List<String> missing, String permission) {
        if (ContextCompat.checkSelfPermission(this, permission) != PackageManager.PERMISSION_GRANTED) {
            missing.add(permission);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQUEST_LIVE_PERMISSIONS) {
            return;
        }
        if (missingPermissions().length == 0) {
            startPreview();
        } else {
            showError(getString(R.string.live_need_permission), "");
        }
    }

    // ---- 시작·종료 ----

    private void startPreview() {
        if (starting || GlassesLivePreview.isBusy()) {
            return;
        }
        String[] missing = missingPermissions();
        if (missing.length > 0) {
            ActivityCompat.requestPermissions(this, missing, REQUEST_LIVE_PERMISSIONS);
            return;
        }
        starting = true;
        playing = false;
        answerText.setVisibility(View.GONE);
        retryButton.setVisibility(View.GONE);
        askButton.setEnabled(false);
        placeholderText.setVisibility(View.VISIBLE);
        placeholderText.setText(R.string.live_placeholder_waiting);
        statusText.setTextColor(ContextCompat.getColor(this, R.color.text_primary));
        statusText.setText(R.string.live_stage_request);
        detailText.setText("");
        if (!GlassesLivePreview.start(this, this)) {
            starting = false;
            showError(getString(R.string.live_busy), "");
        }
    }

    private void closePreview() {
        GlassesLivePreview.stop();
        finish();
    }

    // ---- GlassesLivePreview.Listener (작업 스레드에서 불린다) ----

    @Override
    public void onStage(final int step, final String status, final String detail) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                if (!playing) {
                    statusText.setText(status);
                }
                if (detail != null && !detail.isEmpty()) {
                    detailText.setText(detail);
                }
            }
        });
    }

    @Override
    public void onPlaying(final String url, final int width, final int height) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                starting = false;
                playing = true;
                placeholderText.setVisibility(View.GONE);
                askButton.setEnabled(true);
                statusText.setTextColor(ContextCompat.getColor(
                        GlassesLivePreviewActivity.this, R.color.text_primary));
                statusText.setText(sizeLabel(getString(R.string.live_stage_playing), width, height));
                detailText.setText(url);
            }
        });
    }

    @Override
    public void onVideoSize(final int width, final int height) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                if (isFinishing() || isDestroyed() || !playing) {
                    return;
                }
                statusText.setText(sizeLabel(getString(R.string.live_stage_playing), width, height));
            }
        });
    }

    @Override
    public void onError(final String message, final String detail) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                showError(message, detail);
            }
        });
    }

    @Override
    public void onStopped() {
        ui.post(new Runnable() {
            @Override
            public void run() {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                starting = false;
                playing = false;
                askButton.setEnabled(false);
                placeholderText.setVisibility(View.VISIBLE);
                placeholderText.setText(R.string.live_placeholder_off);
            }
        });
    }

    private static String sizeLabel(String base, int width, int height) {
        return width > 0 && height > 0 ? base + " (" + width + "×" + height + ")" : base;
    }

    private void showError(String message, String detail) {
        starting = false;
        playing = false;
        askButton.setEnabled(false);
        placeholderText.setVisibility(View.VISIBLE);
        placeholderText.setText(R.string.live_placeholder_off);
        retryButton.setVisibility(View.VISIBLE);
        statusText.setTextColor(ContextCompat.getColor(this, R.color.coral));
        statusText.setText(message == null ? "" : message);
        detailText.setText(detail == null ? "" : detail);
        // 0.9.2 — 실패 이유 요약이 진단 맨 위에 있으므로 맨 위부터 보여 준다(나머지는 스크롤).
        detailText.scrollTo(0, 0);
    }

    // ---- SurfaceView ----

    @Override
    public void surfaceCreated(@NonNull SurfaceHolder holder) {
        if (GlassesLivePreview.isBusy()) {
            GlassesLivePreview.setSurface(holder.getSurface());
        }
    }

    @Override
    public void surfaceChanged(@NonNull SurfaceHolder holder, int format, int width, int height) {
        if (GlassesLivePreview.isBusy()) {
            GlassesLivePreview.setSurface(holder.getSurface());
        }
    }

    @Override
    public void surfaceDestroyed(@NonNull SurfaceHolder holder) {
        GlassesLivePreview.setSurface(null);
    }

    // ---- 이 장면 물어보기 ----

    private void askCurrentFrame() {
        if (!playing) {
            return;
        }
        final int width = surfaceView.getWidth();
        final int height = surfaceView.getHeight();
        if (width <= 0 || height <= 0) {
            showAnswer(getString(R.string.live_ask_no_frame));
            return;
        }
        final Bitmap bitmap;
        try {
            bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        } catch (Exception e) {
            showAnswer(getString(R.string.live_capture_failed));
            return;
        }
        try {
            PixelCopy.request(surfaceView, bitmap, new PixelCopy.OnPixelCopyFinishedListener() {
                @Override
                public void onPixelCopyFinished(int result) {
                    if (result != PixelCopy.SUCCESS) {
                        bitmap.recycle();
                        postAnswer(getString(R.string.live_capture_failed));
                        return;
                    }
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 80, out);
                    bitmap.recycle();
                    byte[] jpeg = out.toByteArray();
                    postAnswer(getString(R.string.live_ask_pending));
                    PhotoAsk.askRest(GlassesLivePreviewActivity.this, jpeg, PhotoAsk.DEFAULT_QUESTION,
                            new PhotoAsk.Ui() {
                                @Override
                                public void onStage(int step, String text, int percent) {
                                }

                                @Override
                                public void onAnswer(String text) {
                                    postAnswer(getString(R.string.live_ask_answer, text));
                                }

                                @Override
                                public void onError(String message) {
                                    postAnswer(getString(R.string.live_ask_error, message));
                                }
                            });
                }
            }, ui);
        } catch (Exception e) {
            bitmap.recycle();
            showAnswer(getString(R.string.live_capture_failed));
        }
    }

    private void showAnswer(String text) {
        answerText.setVisibility(View.VISIBLE);
        answerText.setText(text);
    }

    private void postAnswer(final String text) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                if (!isFinishing() && !isDestroyed()) {
                    showAnswer(text);
                }
            }
        });
    }
}
