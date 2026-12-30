package com.kangseongsig.w630t;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.net.ConnectivityManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.PixelCopy;
import android.view.Surface;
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
 *
 * <p>0.9.3 — [🎙️ 라이브 대화] 토글: 영상이 나온 뒤 누르면 {@link LiveSessionService} 로
 * Gemini Live 음성 대화를 열고, 1.8초마다 안경 실시간 화면(SurfaceView)을 PixelCopy 로
 * 캡처해 최대 640px 폭 JPEG(품질 75)로 만들어 라이브 세션에 보낸다(📷 폰 카메라와 같은
 * realtimeInput.video 경로). 라이브 중에는 화면에 "🎙️ 라이브 연결 중..." / "🎙️ 라이브 대화 중 ·
 * (최신 답변)" 한 줄을 보여 주고, 버튼이 [🛑 라이브 종료] 로 바뀐다.
 * 안경 실시간 화면의 BLE·Wi-Fi AP 세션은 건드리지 않으며(라이브 세션은 이 화면에서 연 것만
 * 종료), RTSP 는 안경 핫스팟에만 묶인 소켓으로 계속 받는다. Gemini Live WebSocket 이 5G/LTE
 * 기본망으로 나가도록 라이브를 열기 전에 프로세스 네트워크 바인딩을 기본망으로 되돌린다.
 * [■ 종료] 나 뒤로 가기로 화면을 닫으면 반드시 안경 실시간 모드와 (이 화면에서 연) 라이브
 * 세션·프레임 캡처 타이머를 끝낸다.
 */
public class GlassesLivePreviewActivity extends AppCompatActivity
        implements GlassesLivePreview.Listener, SurfaceHolder.Callback {

    private static final int REQUEST_LIVE_PERMISSIONS = 201;
    /** 0.9.3 — [🎙️ 라이브 대화] 에 필요한 마이크 권한 요청. */
    static final int REQUEST_LIVE_AUDIO = 202;

    /** 0.9.3 — 안경 화면을 Gemini Live 로 보내는 간격(📷 폰 카메라와 같음). */
    static final long LIVE_FRAME_INTERVAL_MS = 1800L;
    /** 0.9.3 — Gemini 에 보내는 프레임의 최대 폭(px). 더 넓으면 비율을 지켜 줄인다. */
    static final int LIVE_FRAME_MAX_WIDTH = 640;
    /** 0.9.3 — 프레임 JPEG 압축 품질. */
    static final int LIVE_FRAME_JPEG_QUALITY = 75;
    /** 0.9.3 — 라이브 상태 줄에 붙이는 최신 답변 조각의 최대 글자 수. */
    static final int LIVE_SNIPPET_MAX_CHARS = 80;

    /**
     * 0.9.3 — 안경 화면 한 장을 캡처해 JPEG 으로 넘겨주는 인터페이스.
     * 실제 실행에서는 PixelCopy 를 쓰고, Robolectric 시험에서는 {@link #testFrameCapture} 로 갈아 끼운다.
     */
    interface LiveFrameCapture {
        interface Callback {
            void onFrame(byte[] jpeg);

            void onFail();
        }

        void capture(SurfaceView view, Callback callback);
    }

    /** 0.9.3 — 시험용 갈아 끼우기(실제 실행에서는 null → PixelCopy). */
    static LiveFrameCapture testFrameCapture;

    private TextView statusText;
    private TextView detailText;
    private TextView placeholderText;
    private TextView answerText;
    private TextView conversationText;
    private Button askButton;
    private Button talkButton;
    private Button retryButton;
    private Button stopButton;
    private SurfaceView surfaceView;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private boolean starting;
    private boolean playing;

    // ---- 0.9.3: 🎙️ 라이브 대화 상태 ----
    /** 이 화면에서 라이브 모드가 켜져 있는지. */
    private boolean liveActive;
    /** 라이브 세션을 이 화면에서 시작했는지(이 화면에서 연 것만 종료한다). */
    private boolean liveOwned;
    /** 준비 완료 안내를 한 번 보냈는지. */
    private boolean liveReadyAnnounced;
    /** 이전 PixelCopy(캡처)가 아직 끝나지 않았는지 — 겹쳐 캡처하지 않는다. */
    private volatile boolean liveFrameInFlight;
    /** 마지막으로 화면에 보여 준 라이브 상태 문구. */
    private String liveStatusLabel = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_glasses_live);
        statusText = findViewById(R.id.liveStatusText);
        detailText = findViewById(R.id.liveDetailText);
        placeholderText = findViewById(R.id.livePlaceholderText);
        answerText = findViewById(R.id.liveAnswerText);
        conversationText = findViewById(R.id.liveConversationText);
        askButton = findViewById(R.id.liveAskButton);
        talkButton = findViewById(R.id.liveTalkButton);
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
        talkButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onTalkButtonClicked();
            }
        });
        PhotoAsk.warmUp(this);
        startPreview();
    }

    @Override
    protected void onDestroy() {
        // 0.9.3 — 화면이 닫히면 프레임 캡처 타이머를 멈추고, 이 화면에서 연 라이브 세션만 종료한다.
        shutdownLive(liveOwned);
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
        if (requestCode == REQUEST_LIVE_AUDIO) {
            // 0.9.3 — 마이크 권한을 허용하면 눌렀던 [🎙️ 라이브 대화] 를 이어서 시작한다.
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                    == PackageManager.PERMISSION_GRANTED) {
                onTalkButtonClicked();
            } else {
                showLiveNotice(getString(R.string.live_talk_need_mic));
            }
            return;
        }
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
        } else {
            // 0.9.4 — 이미 만들어져 있는 SurfaceView Surface 도 곧바로 넘긴다(접기·화면 꺼짐 뒤 다시 시도할 때).
            pushCurrentSurface();
        }
    }

    /** 0.9.4 — 지금 SurfaceView 가 가진 Surface 를 작업 스레드에 알린다. 없거나 사라졌으면 null. */
    private void pushCurrentSurface() {
        SurfaceHolder holder = surfaceView == null ? null : surfaceView.getHolder();
        Surface s = holder == null ? null : holder.getSurface();
        boolean valid = false;
        try {
            valid = s != null && s.isValid();
        } catch (RuntimeException ignored) {
        }
        GlassesLivePreview.setSurface(valid ? s : null);
    }

    private void closePreview() {
        shutdownLive(liveOwned);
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
                // 0.9.3 — 영상이 끊겨 오류가 나면 이 화면에서 연 라이브 세션·캡처도 함께 정리한다.
                shutdownLive(liveOwned);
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
                shutdownLive(liveOwned);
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
        // 0.9.4 — 접기/펼치기·화면 꺼짐 뒤 새로 만들어진 Surface 도 곧바로 알린다.
        // (작업이 없으면 GlassesLivePreview.setSurface 가 아무 일도 하지 않는다)
        GlassesLivePreview.setSurface(surfaceOf(holder));
    }

    @Override
    public void surfaceChanged(@NonNull SurfaceHolder holder, int format, int width, int height) {
        GlassesLivePreview.setSurface(surfaceOf(holder));
    }

    @Override
    public void surfaceDestroyed(@NonNull SurfaceHolder holder) {
        // 0.9.4 — Surface 가 사라지면 null 을 알려 디코더가 죽은 Surface 로 계속 그리지 않게 한다.
        GlassesLivePreview.setSurface(null);
    }

    /** 0.9.4 — SurfaceHolder 가 준 Surface 중 지금 쓸 수 있는 것만 돌려준다. */
    private static Surface surfaceOf(SurfaceHolder holder) {
        if (holder == null) {
            return null;
        }
        try {
            Surface s = holder.getSurface();
            return s != null && s.isValid() ? s : null;
        } catch (RuntimeException e) {
            return null;
        }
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

    // ---- 0.9.3: 🎙️ 라이브 대화 (안경 실시간 화면 → Gemini Live 음성 + 연속 영상) ----

    private void onTalkButtonClicked() {
        if (liveActive) {
            stopLiveByButton();
            return;
        }
        if (!playing) {
            // 아직 영상이 나오기 전 — 버튼을 꺼 두지 않고 왜 안 되는지 분명히 알려 준다.
            showLiveNotice(getString(R.string.live_talk_wait_video));
            return;
        }
        if (ApiModePrefs.activeKey(this).trim().isEmpty()) {
            // MainActivity 와 같은 안내 문구로 키를 먼저 입력하게 한다.
            showLiveNotice(getString(R.string.live_talk_no_key));
            return;
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this,
                    new String[]{Manifest.permission.RECORD_AUDIO}, REQUEST_LIVE_AUDIO);
            return;
        }
        startLiveConversation();
    }

    private void startLiveConversation() {
        if (liveActive) {
            return;
        }
        // 0.9.3 — Gemini Live WebSocket 이 5G/LTE 기본망으로 나가도록 프로세스 바인딩을 원복한다.
        // (0.9.2 에서 재생 시작 때 이미 풀었지만, RTSP 소켓은 안경 핫스팟에만 묶여 있어 영향받지 않는다)
        restoreDefaultNetworkForLive();
        liveActive = true;
        liveOwned = !LiveSessionService.isRunning();
        liveReadyAnnounced = false;
        liveFrameInFlight = false;
        liveStatusLabel = getString(R.string.live_talk_connecting);
        conversationText.setVisibility(View.VISIBLE);
        conversationText.setText(liveStatusLabel);
        talkButton.setText(R.string.live_talk_stop);
        LiveSessionService.addListener(liveListener);
        if (liveOwned) {
            Intent intent = new Intent(this, LiveSessionService.class);
            intent.setAction(LiveSessionService.ACTION_START);
            intent.putExtra(LiveSessionService.EXTRA_ROUTE_GLASSES, Prefs.routeGlasses(this));
            // minSdk 26 부터는 포그라운드 서비스도 startForegroundService 로 시작한다.
            startForegroundService(intent);
        } else {
            // 이미 대화가 열려 있었다 — 그 세션에 안경 화면만 얹는다(이 화면을 닫아도 대화는 유지).
            LiveSessionService current = LiveSessionService.current();
            if (current != null && current.isLiveReady()) {
                onLiveReady();
            }
        }
        ui.removeCallbacks(liveFrameTick);
        ui.postDelayed(liveFrameTick, LIVE_FRAME_INTERVAL_MS);
    }

    /** 0.9.3 — 라이브 종료 버튼. 이 화면에서 연 라이브 세션만 종료하고 화면 상태를 되돌린다. */
    private void stopLiveByButton() {
        shutdownLive(liveOwned);
    }

    /**
     * 0.9.3 — 이 화면의 라이브 상태·프레임 캡처를 정리한다.
     *
     * @param stopOwnedSession 이 화면에서 시작한 라이브 세션이면 서비스에도 ACTION_STOP 을 보낸다.
     */
    private void shutdownLive(boolean stopOwnedSession) {
        boolean wasActive = liveActive;
        liveActive = false;
        liveOwned = false;
        liveReadyAnnounced = false;
        liveFrameInFlight = false;
        ui.removeCallbacks(liveFrameTick);
        LiveSessionService.removeListener(liveListener);
        if (talkButton != null) {
            talkButton.setText(R.string.live_talk_start);
        }
        if (conversationText != null) {
            conversationText.setVisibility(View.GONE);
            conversationText.setText("");
        }
        liveStatusLabel = "";
        if (stopOwnedSession && wasActive) {
            // MainActivity 의 [대화 종료] 와 같이 ACTION_STOP 을 보낸다. 서비스가 이미 끝났으면 아무 일도 없다.
            Intent intent = new Intent(this, LiveSessionService.class);
            intent.setAction(LiveSessionService.ACTION_STOP);
            startService(intent);
        }
    }

    /** 0.9.3 — 라이브 세션이 (알림·오류 등으로) 밖에서 끝났을 때: 버튼을 되돌리고 안내를 남긴다. */
    private void onLiveEndedExternally() {
        liveActive = false;
        liveOwned = false;
        liveReadyAnnounced = false;
        liveFrameInFlight = false;
        ui.removeCallbacks(liveFrameTick);
        LiveSessionService.removeListener(liveListener);
        talkButton.setText(R.string.live_talk_start);
        liveStatusLabel = getString(R.string.live_talk_ended);
        conversationText.setVisibility(View.VISIBLE);
        conversationText.setText(liveStatusLabel);
    }

    private void showLiveNotice(String text) {
        if (liveActive) {
            return;
        }
        conversationText.setVisibility(View.VISIBLE);
        conversationText.setText(text);
    }

    /** 라이브 세션 준비(setupComplete)가 확인됐을 때 한 번: 상태 문구를 바꾸고 안경 화면 안내를 보낸다. */
    private void onLiveReady() {
        if (!liveActive || liveReadyAnnounced) {
            return;
        }
        liveReadyAnnounced = true;
        liveStatusLabel = getString(R.string.live_talk_active);
        conversationText.setVisibility(View.VISIBLE);
        conversationText.setText(liveStatusLabel);
        LiveSessionService service = LiveSessionService.current();
        if (service != null) {
            service.announceGlassesStream();
        }
    }

    private void restoreDefaultNetworkForLive() {
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm != null) {
                cm.bindProcessToNetwork(null);
            }
        } catch (Exception ignored) {
            // 시험·일부 기기에서 막혀도 RTSP 소켓은 그대로이므로 라이브 시작을 막지 않는다.
        }
    }

    /** 0.9.3 — 1.8초마다 안경 화면 한 장을 캡처해 라이브 세션으로 보낸다. */
    private final Runnable liveFrameTick = new Runnable() {
        @Override
        public void run() {
            if (!liveActive) {
                return;
            }
            captureLiveFrame();
            ui.postDelayed(this, LIVE_FRAME_INTERVAL_MS);
        }
    };

    /**
     * 0.9.3 — 한 장 캡처 시도. 라이브가 활성·영상 재생 중·이전 캡처가 안 겹쳤을 때만,
     * 그리고 세션의 Gemini Live 가 준비됐을 때만 PixelCopy 를 건다.
     */
    void captureLiveFrame() {
        if (!liveActive || !playing || liveFrameInFlight) {
            return;
        }
        LiveSessionService service = LiveSessionService.current();
        if (service == null || !service.isLiveReady()) {
            return;
        }
        onLiveReady();
        final SurfaceView view = surfaceView;
        final LiveFrameCapture capture = testFrameCapture;
        if (capture == null && (view.getWidth() <= 0 || view.getHeight() <= 0)) {
            return;
        }
        liveFrameInFlight = true;
        final LiveFrameCapture.Callback callback = new LiveFrameCapture.Callback() {
            @Override
            public void onFrame(byte[] jpeg) {
                liveFrameInFlight = false;
                if (!liveActive || jpeg == null || jpeg.length == 0) {
                    return;
                }
                forwardLiveFrame(jpeg);
            }

            @Override
            public void onFail() {
                liveFrameInFlight = false;
            }
        };
        if (capture != null) {
            capture.capture(view, callback);
            return;
        }
        captureWithPixelCopy(view, callback);
    }

    /** 0.9.3 — 이 화면이 캡처한 안경 화면 JPEG 한 장을 라이브 세션으로 넘긴다. */
    boolean forwardLiveFrame(byte[] jpeg) {
        LiveSessionService service = LiveSessionService.current();
        if (service == null) {
            return false;
        }
        return service.sendGlassesFrame(jpeg);
    }

    private void captureWithPixelCopy(final SurfaceView view, final LiveFrameCapture.Callback callback) {
        final int width = view.getWidth();
        final int height = view.getHeight();
        final Bitmap bitmap;
        try {
            bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        } catch (Exception e) {
            callback.onFail();
            return;
        }
        try {
            PixelCopy.request(view, bitmap, new PixelCopy.OnPixelCopyFinishedListener() {
                @Override
                public void onPixelCopyFinished(final int result) {
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            byte[] jpeg = null;
                            try {
                                if (result == PixelCopy.SUCCESS) {
                                    jpeg = encodeLiveFrame(bitmap);
                                }
                            } finally {
                                if (!bitmap.isRecycled()) {
                                    bitmap.recycle();
                                }
                            }
                            if (jpeg != null && jpeg.length > 0) {
                                callback.onFrame(jpeg);
                            } else {
                                callback.onFail();
                            }
                        }
                    });
                }
            }, ui);
        } catch (Exception e) {
            if (!bitmap.isRecycled()) {
                bitmap.recycle();
            }
            callback.onFail();
        }
    }

    /** 0.9.3 — 폭이 maxWidth 보다 넓으면 비율을 지켜 줄인다. 이미 작으면 원본 그대로. */
    static Bitmap scaleForLive(Bitmap source, int maxWidth) {
        if (source == null) {
            return null;
        }
        int width = source.getWidth();
        int height = source.getHeight();
        if (width <= 0 || height <= 0 || maxWidth <= 0 || width <= maxWidth) {
            return source;
        }
        int targetHeight = Math.max(1, Math.round(height * (maxWidth / (float) width)));
        return Bitmap.createScaledBitmap(source, maxWidth, targetHeight, true);
    }

    /** 0.9.3 — 안경 화면 비트맵을 최대 640px 폭 · JPEG 품질 75 로 압축한다. */
    static byte[] encodeLiveFrame(Bitmap source) {
        if (source == null) {
            return null;
        }
        Bitmap scaled = scaleForLive(source, LIVE_FRAME_MAX_WIDTH);
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            if (scaled == null || !scaled.compress(Bitmap.CompressFormat.JPEG,
                    LIVE_FRAME_JPEG_QUALITY, out)) {
                return null;
            }
            return out.toByteArray();
        } catch (Exception e) {
            return null;
        } finally {
            if (scaled != null && scaled != source && !scaled.isRecycled()) {
                scaled.recycle();
            }
        }
    }

    /** 0.9.3 — 라이브 상태 줄에 넣을 짧은 한 줄(줄바꿈·연속 공백 정리, 최대 80자). */
    static String snippet(String text, int maxChars) {
        if (text == null) {
            return "";
        }
        String flat = text.replace('\n', ' ').replace('\r', ' ').trim().replaceAll("\\s+", " ");
        if (flat.length() <= maxChars) {
            return flat;
        }
        return flat.substring(0, Math.max(0, maxChars - 1)).trim() + "…";
    }

    /** 0.9.3 — LiveSessionService 가 부르는 대화 상태·자막 콜백(화면이 라이브 중일 때만 반영). */
    private final LiveSessionService.Listener liveListener = new LiveSessionService.Listener() {
        @Override
        public void onSession(final String status, final boolean running) {
            ui.post(new Runnable() {
                @Override
                public void run() {
                    if (!liveActive || isFinishing() || isDestroyed()) {
                        return;
                    }
                    if (!running) {
                        onLiveEndedExternally();
                        return;
                    }
                    LiveSessionService service = LiveSessionService.current();
                    if (service != null && service.isLiveReady()) {
                        onLiveReady();
                    } else if (liveReadyAnnounced) {
                        return;
                    }
                }
            });
        }

        @Override
        public void onRoute(String description) {
        }

        @Override
        public void onInputText(final String text) {
            ui.post(new Runnable() {
                @Override
                public void run() {
                    if (!liveActive || isFinishing() || isDestroyed()) {
                        return;
                    }
                    onLiveReady();
                    String piece = snippet(text, LIVE_SNIPPET_MAX_CHARS);
                    if (!piece.isEmpty()) {
                        liveStatusLabel = getString(R.string.live_talk_listening);
                        conversationText.setVisibility(View.VISIBLE);
                        conversationText.setText(liveStatusLabel);
                    }
                }
            });
        }

        @Override
        public void onOutputText(final String text) {
            ui.post(new Runnable() {
                @Override
                public void run() {
                    if (!liveActive || isFinishing() || isDestroyed()) {
                        return;
                    }
                    onLiveReady();
                    String piece = snippet(text, LIVE_SNIPPET_MAX_CHARS);
                    String active = getString(R.string.live_talk_active);
                    liveStatusLabel = piece.isEmpty() ? active : active + " · " + piece;
                    conversationText.setVisibility(View.VISIBLE);
                    conversationText.setText(liveStatusLabel);
                }
            });
        }

        @Override
        public void onError(final String message) {
            ui.post(new Runnable() {
                @Override
                public void run() {
                    if (!liveActive || isFinishing() || isDestroyed()) {
                        return;
                    }
                    liveStatusLabel = getString(R.string.live_talk_error,
                            message == null ? "" : message);
                    conversationText.setVisibility(View.VISIBLE);
                    conversationText.setText(liveStatusLabel);
                }
            });
        }

        @Override
        public void onPhotoStage(int step, String text, int percent) {
        }

        @Override
        public void onPhotoAnswer(String text) {
        }

        @Override
        public void onInterpreterUpdate(String heard, String translated, boolean translatedIsKorean,
                                        boolean turnComplete) {
        }

        @Override
        public void onInterpreterRoute(boolean forCounterpart, String description) {
        }

        @Override
        public void onModeChanged(int preset) {
        }

        @Override
        public void onPhoneCameraChanged(boolean on) {
        }
    };
}
