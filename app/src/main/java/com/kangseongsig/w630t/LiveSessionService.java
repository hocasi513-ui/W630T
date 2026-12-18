package com.kangseongsig.w630t;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.SearchManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.Log;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;

import org.json.JSONObject;

/**
 * 화면이 꺼져 있어도(폰을 주머니에 넣어도) 마이크와 대화가 계속되도록 하는 포그라운드 서비스.
 * Gemini Live 연결, 오디오 입출력, 블루투스 라우팅을 모두 여기서 소유한다.
 */
public class LiveSessionService extends Service {

    private static final String TAG = "LiveSession";
    private static final String CHANNEL_ID = "live_session";
    private static final String ACTION_CHANNEL_ID = "voice_actions";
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

        /** 사진 촬영 진행 상황(1~4단계). */
        void onPhotoStage(int step, String text, int percent);

        /** 사진 질문의 답(대화 중이 아니어서 REST 로 받은 답). */
        void onPhotoAnswer(String text);
    }

    private static volatile Listener listener;
    private static volatile boolean running = false;
    private static volatile String lastStatus = "대기 중";
    private static volatile LiveSessionService instance;

    private final Handler main = new Handler(Looper.getMainLooper());

    private GeminiLiveClient client;
    private AudioEngine audio;
    private AudioRouter router;
    private final StringBuilder sessionText = new StringBuilder();

    public static void setListener(Listener value) {
        listener = value;
    }

    /** 지금 살아 있는 서비스(대화 중이면 사진 질문을 여기로 넘긴다). */
    public static LiveSessionService current() {
        return instance;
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
        instance = this;
        PhotoAsk.warmUp(this);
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
        sessionText.setLength(0);
        status("연결 준비 중…", true);

        audio = new AudioEngine();
        router = new AudioRouter(this);

        String prompt = (Prefs.preset(this) == 0)
                ? Prefs.systemPrompt(this)
                : promptForPreset(Prefs.preset(this));

        client = new GeminiLiveClient(
                apiKey,
                Prefs.model(this),
                prompt,
                Prefs.voice(this),
                Prefs.voiceCommands(this),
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

    private String promptForPreset(int preset) {
        switch (preset) {
            case 1:
                return getString(R.string.preset_prompt_interpreter);
            case 2:
                return getString(R.string.preset_prompt_drive);
            default:
                return getString(R.string.preset_prompt_free);
        }
    }

    private String presetName() {
        String[] presets = getResources().getStringArray(R.array.presets);
        int index = Prefs.preset(this);
        return (index >= 0 && index < presets.length) ? presets[index] : presets[0];
    }

    /**
     * Gemini가 돌려준 함수 호출(음성 명령)을 실행하고 결과를 돌려준다.
     * 화면이 커져 있으면 해당 앱을 바로 열고, 화면이 꺼져 있으면 알림으로 대신 띄운다.
     */
    private void handleToolCall(final String id, final String name, final String argsJson) {
        main.post(new Runnable() {
            @Override
            public void run() {
                String result = "ok";
                try {
                    JSONObject args = new JSONObject(argsJson == null ? "{}" : argsJson);
                    if ("open_navigation".equals(name)) {
                        String destination = args.optString("destination", "").trim();
                        if (destination.isEmpty()) {
                            result = "no_destination";
                        } else {
                            openNavigation(destination);
                        }
                    } else if ("play_music".equals(name)) {
                        String query = args.optString("query", "").trim();
                        if (query.isEmpty()) {
                            result = "no_query";
                        } else {
                            playMusic(query);
                        }
                    } else if ("look_and_answer".equals(name)) {
                        String question = args.optString("question", "").trim();
                        result = askPhoto(question) ? "ok" : "busy";
                    } else {
                        result = "unsupported";
                    }
                } catch (Exception e) {
                    Log.w(TAG, "tool call failed", e);
                    result = "error";
                }
                GeminiLiveClient active = client;
                if (active != null) {
                    active.sendToolResponse(id, name, result);
                }
            }
        });
    }

    /**
     * "지금 보는 거 찍어서 알려줘" 같은 요청으로 안경 사진을 찍어 Gemini 에게 묻는다.
     * 대화(Live)가 켜져 있으면 사진을 그 세션에 넣어 음성으로 답하게 하고,
     * 아니면 REST 로 답을 받아 TTS 로 읽어 준다.
     */
    public boolean askPhoto(String question) {
        if (GlassesCamera.isBusy()) {
            status("사진을 찍고 있습니다…", running);
            return false;
        }
        lastPhotoQuestion = (question == null || question.trim().isEmpty())
                ? PhotoAsk.DEFAULT_QUESTION : question.trim();
        status("안경 사진 준비 중…", running);
        return PhotoAsk.ask(this, question, liveSink, photoUi);
    }

    private volatile String lastPhotoQuestion = PhotoAsk.DEFAULT_QUESTION;

    private final PhotoAsk.LiveSink liveSink = new PhotoAsk.LiveSink() {
        @Override
        public boolean isReady() {
            GeminiLiveClient active = client;
            return active != null && active.isReady();
        }

        @Override
        public boolean sendImage(byte[] jpeg, String question) {
            GeminiLiveClient active = client;
            return active != null && active.sendImage(jpeg, question);
        }
    };

    private final PhotoAsk.Ui photoUi = new PhotoAsk.Ui() {
        @Override
        public void onStage(int step, String text, int percent) {
            status(text, running);
            updateNotificationText(text);
            final String value = text;
            final int number = step;
            final int progress = percent;
            main.post(new Runnable() {
                @Override
                public void run() {
                    Listener current = listener;
                    if (current != null) {
                        current.onPhotoStage(number, value, progress);
                    }
                }
            });
        }

        @Override
        public void onAnswer(final String text) {
            sessionText.append("나: ").append(lastPhotoQuestion).append('\n');
            sessionText.append("AI: ").append(text).append('\n');
            main.post(new Runnable() {
                @Override
                public void run() {
                    Listener current = listener;
                    if (current != null) {
                        current.onPhotoAnswer(text);
                    }
                }
            });
            updateNotificationText("사진 답변 도착");
        }

        @Override
        public void onError(String message) {
            notifyError(message);
        }
    };

    private void updateNotificationText(final String text) {
        try {
            Intent openIntent = new Intent(this, MainActivity.class);
            PendingIntent openPending = PendingIntent.getActivity(this, 0, openIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Intent stopIntent = new Intent(this, LiveSessionService.class);
            stopIntent.setAction(ACTION_STOP);
            PendingIntent stopPending = PendingIntent.getService(this, 1, stopIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification notification = new NotificationCompat.Builder(this, CHANNEL_ID)
                    .setContentTitle(getString(R.string.notif_title))
                    .setContentText(text)
                    .setSmallIcon(R.drawable.ic_stat_live)
                    .setOngoing(true)
                    .setContentIntent(openPending)
                    .addAction(0, getString(R.string.notif_stop), stopPending)
                    .setPriority(NotificationCompat.PRIORITY_LOW)
                    .build();
            NotificationManager manager =
                    (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (manager != null && running) {
                manager.notify(NOTIFICATION_ID, notification);
            }
        } catch (Exception e) {
            Log.w(TAG, "updateNotificationText failed", e);
        }
    }

    private void openNavigation(String destination) {
        Intent intent = new Intent(Intent.ACTION_VIEW,
                Uri.parse("geo:0,0?q=" + Uri.encode(destination)));
        launchOrNotify(intent, "길 안내: " + destination);
    }

    private void playMusic(String query) {
        Intent intent = new Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH);
        intent.putExtra(SearchManager.QUERY, query);
        launchOrNotify(intent, "음악 재생: " + query);
    }

    private void launchOrNotify(Intent intent, String title) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (AppState.isVisible()) {
            try {
                startActivity(intent);
                return;
            } catch (Exception e) {
                Log.w(TAG, "startActivity failed", e);
            }
        }
        try {
            int requestCode = (int) (System.currentTimeMillis() % 100000);
            PendingIntent pending = PendingIntent.getActivity(this, requestCode, intent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification notification = new NotificationCompat.Builder(this, ACTION_CHANNEL_ID)
                    .setContentTitle(title)
                    .setContentText("눌러서 열기")
                    .setSmallIcon(R.drawable.ic_stat_live)
                    .setAutoCancel(true)
                    .setContentIntent(pending)
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .build();
            NotificationManager manager =
                    (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (manager != null) {
                manager.notify(requestCode, notification);
            }
        } catch (Exception e) {
            Log.w(TAG, "notify failed", e);
        }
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
        saveNote();
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    /** 대화가 끝나면 노트로 남긴다. (기록 화면에서 다시 볼 수 있다) */
    private void saveNote() {
        String text = sessionText.toString();
        sessionText.setLength(0);
        if (text.trim().isEmpty()) {
            return;
        }
        NoteStore.save(this, presetName(), text);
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
            sessionText.append("나: ").append(text).append('\n');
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
            sessionText.append("AI: ").append(text).append('\n');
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
        public void onToolCall(String id, String name, String argsJson) {
            handleToolCall(id, name, argsJson);
        }

        @Override
        public void onError(final String message) {
            notifyError(message);
        }
    };

    @Override
    public void onDestroy() {
        running = false;
        if (instance == this) {
            instance = null;
        }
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

        NotificationChannel actions = new NotificationChannel(ACTION_CHANNEL_ID,
                getString(R.string.notif_action_channel), NotificationManager.IMPORTANCE_HIGH);
        actions.setDescription(getString(R.string.settings_voice_commands_note));
        manager.createNotificationChannel(actions);
    }
}
