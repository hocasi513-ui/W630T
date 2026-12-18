package com.kangseongsig.w630t;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.ImageFormat;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.CaptureResult;
import android.hardware.camera2.TotalCaptureResult;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.util.Log;
import android.util.Size;

import androidx.core.content.ContextCompat;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * 폰 후면 카메라로 1.8초에 한 장씩 가벼운 JPEG(640×480, 품질 62)를 찍어 넘겨 준다.
 *
 * 외부 라이브러리 없이 안드로이드 표준 Camera2 + ImageReader 만 쓴다.
 * 미리보기 화면은 화면 쪽(MainActivity)이 받은 JPEG 를 그려서 만든다 — 카메라 출력이
 * ImageReader 하나뿐이라 세션 구성이 단순하고, 미리보기를 못 그려도 캡처는 계속된다.
 *
 * 배터리와 무료 API 한도를 아끼려고 필요할 때만(사용자가 켰을 때, 대화 중일 때) 동작한다.
 */
public class PhoneCamera {

    private static final String TAG = "PhoneCamera";

    /** 목표 크기. 기기 JPEG 지원 크기 중 이 값에 가장 가까운 것을 고른다. */
    public static final int TARGET_WIDTH = 640;
    public static final int TARGET_HEIGHT = 480;
    /** 한 장과 다음 장 사이 간격. */
    public static final long INTERVAL_MS = 1800L;
    /** JPEG 압축 품질(0~100). */
    public static final int JPEG_QUALITY = 62;

    public interface Sink {
        /** 카메라가 찍은 JPEG 한 장. 카메라 스레드에서 불린다. */
        void onFrame(byte[] jpeg);

        /** 카메라를 열지 못했거나 도중에 문제가 생겼을 때. */
        void onError(String message);
    }

    private final Context context;
    private final Sink sink;
    private final Handler main = new Handler(Looper.getMainLooper());

    private HandlerThread thread;
    private Handler handler;
    private CameraManager manager;
    private volatile CameraDevice device;
    private volatile CameraCaptureSession session;
    private ImageReader reader;
    private volatile boolean running;
    private volatile boolean captureInFlight;
    private String cameraId;
    private int orientation = 90;
    private boolean afContinuous;
    private Size size = new Size(TARGET_WIDTH, TARGET_HEIGHT);

    private final Runnable nextCapture = new Runnable() {
        @Override
        public void run() {
            captureOnce();
        }
    };

    public PhoneCamera(Context context, Sink sink) {
        this.context = context.getApplicationContext();
        this.sink = sink;
    }

    public boolean isRunning() {
        return running;
    }

    /** 카메라를 열고 주기 캡처를 시작한다. 열 수 없으면 false. */
    @SuppressLint("MissingPermission")
    public boolean start() {
        if (running) {
            return true;
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED) {
            fail(context.getString(R.string.camera_permission));
            return false;
        }
        manager = (CameraManager) context.getSystemService(Context.CAMERA_SERVICE);
        if (manager == null) {
            fail("카메라 서비스를 찾지 못했습니다");
            return false;
        }
        try {
            cameraId = chooseCameraId();
            if (cameraId == null) {
                fail("사용할 수 있는 카메라가 없습니다");
                return false;
            }
            CameraCharacteristics characteristics = manager.getCameraCharacteristics(cameraId);
            Integer sensor = characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION);
            orientation = sensor == null ? 90 : sensor;
            readSupportedSize(characteristics);
            afContinuous = supportsContinuousAf(characteristics);
        } catch (Exception e) {
            Log.w(TAG, "camera introspect failed", e);
            fail("카메라 정보를 읽지 못했습니다");
            return false;
        }

        thread = new HandlerThread("phone-camera");
        thread.start();
        handler = new Handler(thread.getLooper());
        running = true;
        try {
            manager.openCamera(cameraId, stateCallback, handler);
        } catch (SecurityException e) {
            fail(context.getString(R.string.camera_permission));
            return false;
        } catch (CameraAccessException | IllegalArgumentException e) {
            Log.w(TAG, "openCamera failed", e);
            fail("카메라를 열 수 없습니다");
            return false;
        }
        return true;
    }

    /** 카메라를 닫는다. 여러 번 불러도 안전하다. */
    public void stop() {
        running = false;
        captureInFlight = false;
        Handler activeHandler = handler;
        if (activeHandler != null) {
            activeHandler.removeCallbacksAndMessages(null);
        }
        CameraCaptureSession activeSession = session;
        session = null;
        if (activeSession != null) {
            try {
                activeSession.close();
            } catch (Exception ignored) {
            }
        }
        CameraDevice activeDevice = device;
        device = null;
        if (activeDevice != null) {
            try {
                activeDevice.close();
            } catch (Exception ignored) {
            }
        }
        if (reader != null) {
            try {
                reader.close();
            } catch (Exception ignored) {
            }
            reader = null;
        }
        if (thread != null) {
            try {
                thread.quitSafely();
            } catch (Exception ignored) {
            }
            thread = null;
        }
        handler = null;
    }

    private String chooseCameraId() throws CameraAccessException {
        String fallback = null;
        for (String id : manager.getCameraIdList()) {
            CameraCharacteristics characteristics = manager.getCameraCharacteristics(id);
            Integer facing = characteristics.get(CameraCharacteristics.LENS_FACING);
            if (facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) {
                return id;
            }
            if (fallback == null) {
                fallback = id;
            }
        }
        return fallback;
    }

    private void readSupportedSize(CameraCharacteristics characteristics) {
        StreamConfigurationMap map =
                characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        if (map == null) {
            return;
        }
        Size[] sizes = map.getOutputSizes(ImageFormat.JPEG);
        if (sizes == null || sizes.length == 0) {
            sizes = map.getOutputSizes(ImageFormat.YUV_420_888);
        }
        if (sizes == null || sizes.length == 0) {
            return;
        }
        List<Size> candidates = new ArrayList<>(Arrays.asList(sizes));
        Collections.sort(candidates, new Comparator<Size>() {
            @Override
            public int compare(Size a, Size b) {
                return Long.compare(distance(a), distance(b));
            }

            private long distance(Size value) {
                long dw = value.getWidth() - TARGET_WIDTH;
                long dh = value.getHeight() - TARGET_HEIGHT;
                return dw * dw + dh * dh;
            }
        });
        Size best = candidates.get(0);
        // 640×480 보다 훨씬 큰 크기가 잡히면 쓰지 않는다(전송량·디코딩 비용).
        if (best.getWidth() <= 1280 && best.getHeight() <= 960) {
            size = best;
        }
    }

    private boolean supportsContinuousAf(CameraCharacteristics characteristics) {
        int[] modes = characteristics.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES);
        if (modes == null) {
            return false;
        }
        for (int mode : modes) {
            if (mode == CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE) {
                return true;
            }
        }
        return false;
    }

    private final CameraDevice.StateCallback stateCallback = new CameraDevice.StateCallback() {
        @Override
        public void onOpened(CameraDevice camera) {
            device = camera;
            if (!running) {
                stop();
                return;
            }
            createSession(camera);
        }

        @Override
        public void onDisconnected(CameraDevice camera) {
            Log.w(TAG, "camera disconnected");
            fail("카메라 연결이 끊겼습니다");
        }

        @Override
        public void onError(CameraDevice camera, int error) {
            Log.w(TAG, "camera error " + error);
            fail("카메라 오류(" + error + ")");
        }
    };

    private void createSession(CameraDevice camera) {
        try {
            reader = ImageReader.newInstance(size.getWidth(), size.getHeight(),
                    ImageFormat.JPEG, 2);
            reader.setOnImageAvailableListener(new ImageReader.OnImageAvailableListener() {
                @Override
                public void onImageAvailable(ImageReader imageReader) {
                    Image image = null;
                    try {
                        image = imageReader.acquireNextImage();
                        if (image == null) {
                            return;
                        }
                        ByteBuffer buffer = image.getPlanes()[0].getBuffer();
                        byte[] jpeg = new byte[buffer.remaining()];
                        buffer.get(jpeg);
                        Sink target = sink;
                        if (target != null && jpeg.length > 0) {
                            target.onFrame(jpeg);
                        }
                    } catch (Exception e) {
                        Log.w(TAG, "frame read failed", e);
                    } finally {
                        if (image != null) {
                            try {
                                image.close();
                            } catch (Exception ignored) {
                            }
                        }
                    }
                }
            }, handler);

            camera.createCaptureSession(Collections.singletonList(reader.getSurface()),
                    new CameraCaptureSession.StateCallback() {
                        @Override
                        public void onConfigured(CameraCaptureSession configured) {
                            if (!running) {
                                try {
                                    configured.close();
                                } catch (Exception ignored) {
                                }
                                return;
                            }
                            session = configured;
                            captureOnce();
                        }

                        @Override
                        public void onConfigureFailed(CameraCaptureSession failed) {
                            fail("카메라 화면을 준비하지 못했습니다");
                        }
                    }, handler);
        } catch (Exception e) {
            Log.w(TAG, "createSession failed", e);
            fail("카메라를 시작하지 못했습니다");
        }
    }

    /** 한 장 찍고, 끝나면 정해진 간격 뒤에 또 찍는다. */
    private void captureOnce() {
        CameraCaptureSession activeSession = session;
        CameraDevice activeDevice = device;
        if (!running || activeSession == null || activeDevice == null || reader == null) {
            return;
        }
        if (captureInFlight) {
            return;
        }
        try {
            CaptureRequest.Builder builder =
                    activeDevice.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE);
            builder.addTarget(reader.getSurface());
            builder.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO);
            builder.set(CaptureRequest.JPEG_QUALITY, (byte) JPEG_QUALITY);
            builder.set(CaptureRequest.JPEG_ORIENTATION, orientation);
            if (afContinuous) {
                builder.set(CaptureRequest.CONTROL_AF_MODE,
                        CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
            }
            captureInFlight = true;
            activeSession.capture(builder.build(), captureCallback, handler);
        } catch (Exception e) {
            Log.w(TAG, "capture failed", e);
            captureInFlight = false;
            scheduleNext();
        }
    }

    private final CameraCaptureSession.CaptureCallback captureCallback =
            new CameraCaptureSession.CaptureCallback() {
                @Override
                public void onCaptureCompleted(CameraCaptureSession captureSession,
                                               CaptureRequest request,
                                               TotalCaptureResult result) {
                    captureInFlight = false;
                    Integer afState = result.get(CaptureResult.CONTROL_AF_STATE);
                    if (afState != null && afState == CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED) {
                        // 초점이 안 잡혔으면 바로 한 장 더 시도한다.
                        scheduleNext(300L);
                        return;
                    }
                    scheduleNext(INTERVAL_MS);
                }

                @Override
                public void onCaptureFailed(CameraCaptureSession captureSession,
                                            CaptureRequest request,
                                            android.hardware.camera2.CaptureFailure failure) {
                    captureInFlight = false;
                    scheduleNext(INTERVAL_MS);
                }
            };

    private void scheduleNext() {
        scheduleNext(INTERVAL_MS);
    }

    private void scheduleNext(long delayMs) {
        Handler activeHandler = handler;
        if (!running || activeHandler == null) {
            return;
        }
        activeHandler.removeCallbacks(nextCapture);
        activeHandler.postDelayed(nextCapture, delayMs);
    }

    private void fail(final String message) {
        running = false;
        stop();
        main.post(new Runnable() {
            @Override
            public void run() {
                Sink target = sink;
                if (target != null) {
                    target.onError(message);
                }
            }
        });
    }
}
