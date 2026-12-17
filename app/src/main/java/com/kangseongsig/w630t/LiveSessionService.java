package com.kangseongsig.w630t;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;

/**
 * 화면이 꺼져 있어도(폰을 주머니에 넣어도) 마이크와 대화가 계속되도록 하는 포그라운드 서비스.
 * Gemini Live 연결, 오디오 입출력, 블루투스 라우팅을 모두 여기서 소유한다.
 */
public class LiveSessionService extends Service {

    private static final String TAG = "LiveSession";
    private static final String CHANNEL_ID = "live_session";
    private static final int NOTIFICATION_ID = 1001;

    public static final String ACTION_START = "com.kangseongsig.w630t.action.START";
    public static final String ACTION_STOP = "com.kangseongsig.w630t.action.STOP";
    public static final String EXTRA_ROUTE_GLASSES = "route_glasses";

    public interface Listener {
        void onSession(String status, boolean running);

        void onRoute(String description);

        void onInputText(String text);

        void onOutputText(String text);

        void onError(String message);
    }

    private static volatile Listener listener;
    private static volatile boolean running = false;
    private static volatile String lastStatus = "대기 중";

    private final Handler main = new Handler(Looper.getMainLooper());

    private GeminiLiveClient client;
    private AudioEngine audio;
    private AudioRouter router;

    public static void setListener(Listener value) {
        listener = value;
    }

    public static boolean isRunning() {
        return running;
    }

    public static String lastStatus() {
        return lastStatus;
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;
        if (ACTION_STOP.equals(action)) {
            stopSession();
            return START_NOT_STICKY;
        }

        startInForeground();

        if (!running) {
            boolean routeGlasses = intent == null
                    || intent.getBooleanExtra(EXTRA_ROUTE_GLASSES, Prefs.routeGlasses(this));
            startSession(routeGlasses);
        }
        return START_NOT_STICKY;
    }

    private void startInForeground() {
        Intent openIntent = new Intent(this, MainActivity.class);
        PendingIntent openPending = PendingIntent.getActivity(this, 0, openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Intent stopIntent = new Intent(this, LiveSessionService.class);
        stopIntent.setAction(ACTION_STOP);
        PendingIntent stopPending = PendingIntent.getService(this, 1, stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification notification = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle(getString(R.string.notif_title))
                .setContentText(getString(R.string.notif_text))
                .setSmallIcon(R.drawable.ic_stat_live)
                .setOngoing(true)
                .setContentIntent(openPending)
                .addAction(0, getString(R.string.notif_stop), stopPending)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .build();

        try {
            int type = 0;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
            }
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type);
        } catch (Exception e) {
            Log.e(TAG, "startForeground failed", e);
        }
    }

    private void startSession(boolean routeGlasses) {
        String apiKey = Prefs.apiKey(this);
        if (apiKey.isEmpty()) {
            notifyError("Gemini API 키가 없습니다. 설정에서 키를 입력해 주세요.");
            stopSelf();
            return;
        }

        running = true;
        status("연결 준비 중…", true);

        audio = new AudioEngine();
        router = new AudioRouter(this);

        client = new GeminiLiveClient(
                apiKey,
                Prefs.model(this),
                Prefs.systemPrompt(this),
                Prefs.voice(this),
                liveListener);

        router.start(routeGlasses, Prefs.glassesAddress(this), new AudioRouter.Callback() {
            @Override
            public void onRouted(final String description) {
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        Listener current = listener;
                        if (current != null) {
                            current.onRoute(description);
                        }
                    }
                });
            }
        });

        boolean started = audio.start(new AudioEngine.MicListener() {
            @Override
            public void onMic(byte[] data, int length) {
                GeminiLiveClient active = client;
                if (active != null) {
                    active.sendAudio(data, length);
                }
            }
        });

        if (!started) {
            notifyError("마이크를 열 수 없습니다. 마이크 권한을 확인해 주세요.");
            stopSession();
            return;
        }

        client.connect();
    }

    private void stopSession() {
        running = false;
        GeminiLiveClient activeClient = client;
        client = null;
        if (activeClient != null) {
            activeClient.close();
        }
        AudioEngine activeAudio = audio;
        audio = null;
        if (activeAudio != null) {
            activeAudio.stop();
        }
        AudioRouter activeRouter = router;
        router = null;
        if (activeRouter != null) {
            activeRouter.stop();
        }
        status("대기 중", false);
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    private void status(String text, boolean isRunning) {
        lastStatus = text;
        final String value = text;
        final boolean state = isRunning;
        main.post(new Runnable() {
            @Override
            public void run() {
                Listener current = listener;
                if (current != null) {
                    current.onSession(value, state);
                }
            }
        });
    }

    private void notifyError(final String message) {
        Log.e(TAG, message);
        main.post(new Runnable() {
            @Override
            public void run() {
                Listener current = listener;
                if (current != null) {
                    current.onError(message);
                }
            }
        });
    }

    private final GeminiLiveClient.Listener liveListener = new GeminiLiveClient.Listener() {
        @Override
        public void onLiveState(final String text) {
            status(text, running);
        }

        @Override
        public void onReady() {
            status("대화 중", true);
        }

        @Override
        public void onModelAudio(byte[] pcm24k) {
            AudioEngine active = audio;
            if (active != null) {
                active.play(pcm24k);
            }
        }

        @Override
        public void onInputTranscript(final String text) {
            main.post(new Runnable() {
                @Override
                public void run() {
                    Listener current = listener;
                    if (current != null) {
                        current.onInputText(text);
                    }
                }
            });
        }

        @Override
        public void onOutputTranscript(final String text) {
            main.post(new Runnable() {
                @Override
                public void run() {
                    Listener current = listener;
                    if (current != null) {
                        current.onOutputText(text);
                    }
                }
            });
        }

        @Override
        public void onInterrupted() {
            AudioEngine active = audio;
            if (active != null) {
                active.interruptPlayback();
            }
        }

        @Override
        public void onTurnComplete() {
        }

        @Override
        public void onError(final String message) {
            notifyError(message);
        }
    };

    @Override
    public void onDestroy() {
        running = false;
        GeminiLiveClient activeClient = client;
        client = null;
        if (activeClient != null) {
            activeClient.close();
        }
        AudioEngine activeAudio = audio;
        audio = null;
        if (activeAudio != null) {
            activeAudio.stop();
        }
        AudioRouter activeRouter = router;
        router = null;
        if (activeRouter != null) {
            activeRouter.stop();
        }
        super.onDestroy();
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return;
        }
        NotificationManager manager =
                (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (manager == null) {
            return;
        }
        NotificationChannel channel = new NotificationChannel(CHANNEL_ID,
                getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW);
        channel.setDescription(getString(R.string.notif_text));
        manager.createNotificationChannel(channel);
    }
}
