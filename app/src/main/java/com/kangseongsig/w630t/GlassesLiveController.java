package com.kangseongsig.w630t;

import android.content.Context;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.view.PixelCopy;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;

import java.io.ByteArrayOutputStream;

/**
 * 1.0.0 — 메인 화면 인라인 '📡 안경 실시간 화면' 제어기.
 *
 * <p>기존 {@link GlassesLivePreviewActivity} 에 있던 {@link GlassesLivePreview}(안경 핫스팟·RTSP) 시작/종료,
 * Surface 수명 연결, 1.8초마다 {@code PixelCopy} 로 화면을 캡처해 최대 640px 폭 JPEG(품질 75)로 만들어
 * {@link LiveSessionService#sendGlassesFrame(byte[])} 로 넘기는 로직을 {@link MainActivity} 에서
 * 그대로 쓸 수 있게 뽑아낸 헬퍼다. {@link GlassesLivePreviewActivity} 는 호환을 위해 그대로 둔다.
 *
 * <p>이 클래스는 화면(MainActivity)이 직접 만들어 UI 스레드에서 {@link #start()}·{@link #stop()} 을 부르고,
 * {@link GlassesLivePreview} 작업 스레드의 콜백은 {@link Host} 로 UI 스레드에 전달한다.
 */
public final class GlassesLiveController implements GlassesLivePreview.Listener, SurfaceHolder.Callback {

    /** 1.8초마다 안경 화면 한 장을 라이브 세션으로 보낸다(📷 폰 카메라와 같음). */
    static final long LIVE_FRAME_INTERVAL_MS = 1800L;
    /** Gemini 에 보내는 프레임의 최대 폭(px). 더 넓으면 비율을 지켜 줄인다. */
    static final int LIVE_FRAME_MAX_WIDTH = 640;
    /** 프레임 JPEG 압축 품질. */
    static final int LIVE_FRAME_JPEG_QUALITY = 75;
    /** 라이브 상태 줄에 붙이는 최신 답변 조각의 최대 글자 수. */
    static final int LIVE_SNIPPET_MAX_CHARS = 80;

    /** 안경 화면 한 장을 캡처해 JPEG 으로 넘겨주는 인터페이스(Robolectric 시험에서 갈아 끼운다). */
    interface LiveFrameCapture {
        interface Callback {
            void onFrame(byte[] jpeg);

            void onFail();
        }

        void capture(SurfaceView view, Callback callback);
    }

    /** 시험용 갈아 끼우기(실제 실행에서는 null → PixelCopy). */
    static LiveFrameCapture testFrameCapture;

    /** 화면 쪽에 결과를 알려 주는 인터페이스(모두 UI 스레드에서 불린다). */
    interface Host {
        void onGlassesLiveStage(int step, String status, String detail);

        void onGlassesLivePlaying(String url, int width, int height);

        void onGlassesLiveVideoSize(int width, int height);

        void onGlassesLiveError(String message, String detail);

        void onGlassesLiveStopped();

        /** 라이브 세션이 준비됐다 — 안경 실시간 화면 안내(announceGlassesStream)를 한 번 보낸다. */
        void onGlassesLiveReady(LiveSessionService service);

        /** 상태·답변·안내 한 줄을 화면 카드에 보여 준다. */
        void onGlassesLiveConversation(String text);
    }

    private final Context context;
    private final SurfaceView surfaceView;
    private final Host host;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private boolean active;
    private boolean starting;
    private boolean playing;
    private boolean liveReadyAnnounced;
    private volatile boolean frameInFlight;

    public GlassesLiveController(Context context, SurfaceView surfaceView, Host host) {
        Context app = context.getApplicationContext();
        this.context = app != null ? app : context;
        this.surfaceView = surfaceView;
        this.host = host;
    }

    /** 안경 실시간 화면이 요청되어 켜져 있는지(단계 진행·오류 전까지). */
    public boolean isActive() {
        return active;
    }

    /** 영상이 실제로 재생 중인지. */
    public boolean isPlaying() {
        return playing;
    }

    /** 안경 실시간 화면을 시작한다. 이미 켜져 있거나 다른 안경 작업 중이면 false. */
    public boolean start() {
        if (active || starting || GlassesLivePreview.isBusy()) {
            return false;
        }
        starting = true;
        active = true;
        playing = false;
        liveReadyAnnounced = false;
        frameInFlight = false;
        if (!GlassesLivePreview.start(context, this)) {
            starting = false;
            active = false;
            return false;
        }
        // 0.9.4 — 이미 만들어져 있는 SurfaceView Surface 도 곧바로 넘긴다.
        pushCurrentSurface();
        ui.removeCallbacks(frameTick);
        ui.postDelayed(frameTick, LIVE_FRAME_INTERVAL_MS);
        return true;
    }

    /**
     * 안경 실시간 화면을 끈다(안경 RTSP·Wi-Fi AP 정리). 라이브 음성 대화 세션은 건드리지 않는다.
     * 캐시해 둔 마지막 안경 프레임도 지운다({@link LiveSessionService#clearLatestGlassesFrame()}).
     */
    public void stop() {
        boolean wasActive = active;
        active = false;
        starting = false;
        playing = false;
        liveReadyAnnounced = false;
        frameInFlight = false;
        ui.removeCallbacks(frameTick);
        GlassesLivePreview.setSurface(null);
        if (wasActive) {
            GlassesLivePreview.stop();
        }
        clearLatestGlassesFrame();
    }

    /** 지금 SurfaceView 가 가진 Surface 를 작업 스레드에 알린다. 없거나 사라졌으면 null. */
    public void pushCurrentSurface() {
        Surface s = surfaceOf(surfaceView == null ? null : surfaceView.getHolder());
        if (active) {
            GlassesLivePreview.setSurface(s);
        }
    }

    /** 라이브 세션이 준비됐으면(한 번) 화면에 알리고 안경 실시간 안내를 보내게 한다. */
    public void announceReadyIfNeeded() {
        if (!active) {
            return;
        }
        LiveSessionService service = LiveSessionService.current();
        if (service != null && service.isLiveReady()) {
            announceReady(service);
        }
    }

    private void announceReady(LiveSessionService service) {
        if (liveReadyAnnounced) {
            return;
        }
        liveReadyAnnounced = true;
        host.onGlassesLiveReady(service);
    }

    private void clearLatestGlassesFrame() {
        LiveSessionService service = LiveSessionService.current();
        if (service != null) {
            service.clearLatestGlassesFrame();
        }
    }

    // ---- GlassesLivePreview.Listener (작업 스레드에서 불린다) ----

    @Override
    public void onStage(final int step, final String status, final String detail) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                if (!active || playing) {
                    return;
                }
                host.onGlassesLiveStage(step, status, detail);
            }
        });
    }

    @Override
    public void onPlaying(final String url, final int width, final int height) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                if (!active) {
                    return;
                }
                starting = false;
                playing = true;
                host.onGlassesLivePlaying(url, width, height);
            }
        });
    }

    @Override
    public void onVideoSize(final int width, final int height) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                if (!active || !playing) {
                    return;
                }
                host.onGlassesLiveVideoSize(width, height);
            }
        });
    }

    @Override
    public void onError(final String message, final String detail) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                boolean wasActive = active;
                active = false;
                starting = false;
                playing = false;
                frameInFlight = false;
                ui.removeCallbacks(frameTick);
                if (wasActive) {
                    clearLatestGlassesFrame();
                    host.onGlassesLiveError(message, detail);
                }
            }
        });
    }

    @Override
    public void onStopped() {
        ui.post(new Runnable() {
            @Override
            public void run() {
                boolean wasActive = active;
                active = false;
                starting = false;
                playing = false;
                frameInFlight = false;
                ui.removeCallbacks(frameTick);
                if (wasActive) {
                    host.onGlassesLiveStopped();
                }
            }
        });
    }

    // ---- SurfaceHolder.Callback ----

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        if (active) {
            GlassesLivePreview.setSurface(surfaceOf(holder));
        }
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        if (active) {
            GlassesLivePreview.setSurface(surfaceOf(holder));
        }
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        if (active) {
            GlassesLivePreview.setSurface(null);
        }
    }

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

    // ---- 1.8초마다 캡처 → 라이브 세션 ----

    private final Runnable frameTick = new Runnable() {
        @Override
        public void run() {
            if (!active) {
                return;
            }
            captureFrame();
            if (active) {
                ui.postDelayed(this, LIVE_FRAME_INTERVAL_MS);
            }
        }
    };

    /**
     * 한 장 캡처 시도. 화면이 재생 중이고 이전 캡처가 안 겹쳤을 때, 그리고 세션의 Gemini Live 가
     * 준비됐을 때만 PixelCopy 를 건다.
     */
    void captureFrame() {
        if (!active || !playing || frameInFlight) {
            return;
        }
        LiveSessionService service = LiveSessionService.current();
        if (service == null || !service.isLiveReady()) {
            return;
        }
        announceReady(service);
        final SurfaceView view = surfaceView;
        final LiveFrameCapture capture = testFrameCapture;
        if (capture == null && (view == null || view.getWidth() <= 0 || view.getHeight() <= 0)) {
            return;
        }
        frameInFlight = true;
        final LiveFrameCapture.Callback callback = new LiveFrameCapture.Callback() {
            @Override
            public void onFrame(byte[] jpeg) {
                frameInFlight = false;
                if (!active || jpeg == null || jpeg.length == 0) {
                    return;
                }
                LiveSessionService current = LiveSessionService.current();
                if (current != null) {
                    current.sendGlassesFrame(jpeg);
                }
            }

            @Override
            public void onFail() {
                frameInFlight = false;
            }
        };
        if (capture != null) {
            capture.capture(view, callback);
            return;
        }
        captureWithPixelCopy(view, callback);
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

    // ---- 📸 이 장면 물어보기 ----

    /** 지금 SurfaceView 화면을 PixelCopy 로 캡처해 Gemini REST 로 묻는다(실패하면 UI 로 안내). */
    public void askCurrentFrame(final PhotoAsk.Ui callbackUi) {
        if (!playing || surfaceView == null) {
            postConversation(context.getString(R.string.live_ask_no_frame));
            return;
        }
        final int width = surfaceView.getWidth();
        final int height = surfaceView.getHeight();
        if (width <= 0 || height <= 0) {
            postConversation(context.getString(R.string.live_ask_no_frame));
            return;
        }
        final Bitmap bitmap;
        try {
            bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        } catch (Exception e) {
            postConversation(context.getString(R.string.live_capture_failed));
            return;
        }
        try {
            PixelCopy.request(surfaceView, bitmap, new PixelCopy.OnPixelCopyFinishedListener() {
                @Override
                public void onPixelCopyFinished(int result) {
                    if (result != PixelCopy.SUCCESS) {
                        bitmap.recycle();
                        postConversation(context.getString(R.string.live_capture_failed));
                        return;
                    }
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 80, out);
                    bitmap.recycle();
                    final byte[] jpeg = out.toByteArray();
                    postConversation(context.getString(R.string.live_ask_pending));
                    PhotoAsk.askRest(context, jpeg, PhotoAsk.DEFAULT_QUESTION, new PhotoAsk.Ui() {
                        @Override
                        public void onStage(int step, String text, int percent) {
                        }

                        @Override
                        public void onAnswer(String text) {
                            if (callbackUi != null) {
                                callbackUi.onAnswer(text);
                            }
                        }

                        @Override
                        public void onError(String message) {
                            if (callbackUi != null) {
                                callbackUi.onError(message);
                            }
                        }
                    });
                }
            }, ui);
        } catch (Exception e) {
            if (!bitmap.isRecycled()) {
                bitmap.recycle();
            }
            postConversation(context.getString(R.string.live_capture_failed));
        }
    }

    private void postConversation(final String text) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                host.onGlassesLiveConversation(text);
            }
        });
    }

    // ---- 공용 유틸(GlassesLivePreviewActivity 와 같은 규칙) ----

    /** 폭이 maxWidth 보다 넓으면 비율을 지켜 줄인다. 이미 작으면 원본 그대로. */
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

    /** 안경 화면 비트맵을 최대 640px 폭 · JPEG 품질 75 로 압축한다. */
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

    /** 라이브 상태 줄에 넣을 짧은 한 줄(줄바꿈·연속 공백 정리, 최대 maxChars자). */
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
}
