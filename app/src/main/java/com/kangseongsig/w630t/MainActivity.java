package com.kangseongsig.w630t;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.session.MediaSession;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import java.util.ArrayList;
import java.util.List;

public class MainActivity extends AppCompatActivity implements LiveSessionService.Listener {

    private static final int REQUEST_PERMISSIONS = 101;

    private TextView statusText;
    private View statusDot;
    private TextView glassesText;
    private TextView photoStageText;
    private TextView transcriptText;
    private ScrollView transcriptScroll;
    private Button startButton;
    private Spinner presetSpinner;
    private Button interpreterButton;

    private final StringBuilder transcript = new StringBuilder();
    private MediaSession mediaSession;
    private GlassesBle glassesBle;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        statusText = findViewById(R.id.statusText);
        statusDot = findViewById(R.id.statusDot);
        glassesText = findViewById(R.id.glassesText);
        photoStageText = findViewById(R.id.photoStageText);
        transcriptText = findViewById(R.id.transcriptText);
        transcriptScroll = findViewById(R.id.transcriptScroll);
        startButton = findViewById(R.id.startButton);
        presetSpinner = findViewById(R.id.presetSpinner);
        interpreterButton = findViewById(R.id.interpreterButton);

        setupPresetSpinner();

        startButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleSession();
            }
        });

        findViewById(R.id.settingsButton).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, SettingsActivity.class));
            }
        });

        findViewById(R.id.checkButton).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                checkGlasses();
            }
        });

        findViewById(R.id.photoButton).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                askPhoto();
            }
        });

        interpreterButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                // 통역 화면 카드는 항상 보인다. 통역 모드가 아니면 통역 모드로 바꿔 준다.
                if (Prefs.preset(MainActivity.this) != 1) {
                    Prefs.setPreset(MainActivity.this, 1);
                    presetSpinner.setSelection(1);
                    updateInterpreterButton();
                }
                startActivity(new Intent(MainActivity.this, InterpreterActivity.class));
            }
        });

        findViewById(R.id.logButton).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, LogActivity.class));
            }
        });

        findViewById(R.id.guideButton).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, GuideActivity.class));
            }
        });

        if (!Prefs.seenGuide(this)) {
            startActivity(new Intent(this, GuideActivity.class));
        }

        glassesBle = GlassesBle.get(this);
        PhotoAsk.warmUp(this);
        setupMediaSession();
        refreshGlassesLine();
        updateInterpreterButton();
        ensurePermissions();
    }

    @Override
    protected void onStart() {
        super.onStart();
        LiveSessionService.addListener(this);
    }

    @Override
    protected void onStop() {
        LiveSessionService.removeListener(this);
        super.onStop();
    }

    @Override
    protected void onResume() {
        super.onResume();
        AppState.setVisible(true);
        renderRunning(LiveSessionService.isRunning(), LiveSessionService.lastStatus());
        refreshGlassesLine();
        if (presetSpinner.getSelectedItemPosition() != Prefs.preset(this)) {
            presetSpinner.setSelection(Prefs.preset(this));
        }
        updateInterpreterButton();
    }

    @Override
    protected void onPause() {
        AppState.setVisible(false);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (mediaSession != null) {
            mediaSession.setActive(false);
            mediaSession.release();
            mediaSession = null;
        }
        if (glassesBle != null) {
            glassesBle.destroy();
        }
        super.onDestroy();
    }

    /** 자유 대화 · 통역 · 운전(짧게) 모드 선택. 다음 대화 시작부터 적용된다. */
    private void setupPresetSpinner() {
        final String[] presets = getResources().getStringArray(R.array.presets);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this,
                R.layout.item_spinner_selected, presets);
        adapter.setDropDownViewResource(R.layout.item_spinner_dropdown);
        presetSpinner.setAdapter(adapter);
        presetSpinner.setSelection(Math.min(Prefs.preset(this), presets.length - 1));
        presetSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            private boolean firstCallback = true;

            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (firstCallback) {
                    // 화면이 처음 그려질 때 들어오는 콜백은 저장된 값을 되쓰지 않는다.
                    firstCallback = false;
                    return;
                }
                boolean changed = position != Prefs.preset(MainActivity.this);
                Prefs.setPreset(MainActivity.this, position);
                updateInterpreterButton();
                if (changed && LiveSessionService.isRunning()) {
                    Toast.makeText(MainActivity.this,
                            "모드는 다음 대화 시작부터 적용됩니다.", Toast.LENGTH_SHORT).show();
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
    }

    /** 통역 화면 카드는 항상 보이고, 통역 모드일 때만 에메랄드로 강조한다. */
    private void updateInterpreterButton() {
        if (interpreterButton == null) {
            return;
        }
        boolean interpreter = Prefs.preset(this) == 1;
        interpreterButton.setBackgroundResource(interpreter
                ? R.drawable.bg_action_card_active : R.drawable.bg_action_card);
        interpreterButton.setTextColor(ContextCompat.getColor(this,
                interpreter ? R.color.accent : R.color.text_primary));
    }

    /** 안경 조이스틱/버튼이 미디어 키로 들어오면 대화를 켜고 끈다(펌웨어에 따라 동작). */
    private void setupMediaSession() {
        mediaSession = new MediaSession(this, "w630t-live");
        mediaSession.setCallback(new MediaSession.Callback() {
            @Override
            public void onPlay() {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (!LiveSessionService.isRunning()) {
                            startLive();
                        }
                    }
                });
            }

            @Override
            public void onPause() {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        stopLive();
                    }
                });
            }
        });
        mediaSession.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS
                | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
        mediaSession.setActive(true);
    }

    private String[] requiredPermissions() {
        List<String> permissions = new ArrayList<>();
        permissions.add(Manifest.permission.RECORD_AUDIO);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            permissions.add(Manifest.permission.BLUETOOTH_SCAN);
            permissions.add(Manifest.permission.BLUETOOTH_CONNECT);
        } else {
            permissions.add(Manifest.permission.ACCESS_FINE_LOCATION);
            permissions.add(Manifest.permission.ACCESS_COARSE_LOCATION);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissions.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        return permissions.toArray(new String[0]);
    }

    private String[] missingPermissions() {
        List<String> missing = new ArrayList<>();
        for (String permission : requiredPermissions()) {
            if (ContextCompat.checkSelfPermission(this, permission)
                    != PackageManager.PERMISSION_GRANTED) {
                missing.add(permission);
            }
        }
        return missing.toArray(new String[0]);
    }

    private void ensurePermissions() {
        String[] missing = missingPermissions();
        if (missing.length > 0) {
            ActivityCompat.requestPermissions(this, missing, REQUEST_PERMISSIONS);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQUEST_PERMISSIONS) {
            return;
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, R.string.main_mic_permission, Toast.LENGTH_LONG).show();
        }
    }

    private void toggleSession() {
        if (LiveSessionService.isRunning()) {
            stopLive();
        } else {
            startLive();
        }
    }

    private void startLive() {
        if (Prefs.apiKey(this).isEmpty()) {
            Toast.makeText(this, R.string.main_no_key, Toast.LENGTH_LONG).show();
            startActivity(new Intent(this, SettingsActivity.class));
            return;
        }
        String[] missing = missingPermissions();
        if (missing.length > 0) {
            ActivityCompat.requestPermissions(this, missing, REQUEST_PERMISSIONS);
            return;
        }
        Intent intent = new Intent(this, LiveSessionService.class);
        intent.setAction(LiveSessionService.ACTION_START);
        intent.putExtra(LiveSessionService.EXTRA_ROUTE_GLASSES, Prefs.routeGlasses(this));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent);
        } else {
            startService(intent);
        }
        renderRunning(true, "연결 중…");
        // 통역 모드면 상대에게 바로 보여 줄 수 있는 큰 자막 화면을 함께 띄운다.
        if (Prefs.preset(this) == 1) {
            startActivity(new Intent(this, InterpreterActivity.class));
        }
    }

    private void stopLive() {
        Intent intent = new Intent(this, LiveSessionService.class);
        intent.setAction(LiveSessionService.ACTION_STOP);
        startService(intent);
        renderRunning(false, "대기 중");
    }

    /** 안경 카메라로 지금 눈앞을 찍어 Gemini 에게 물어본다. */
    private void askPhoto() {
        if (GlassesCamera.isBusy()) {
            photoStageText.setText("사진을 찍고 있습니다. 끝날 때까지 기다려 주세요.");
            return;
        }
        if (!Prefs.routeGlasses(this) && (Prefs.glassesAddress(this) == null
                || Prefs.glassesAddress(this).isEmpty())) {
            photoStageText.setText("안경이 아직 등록되지 않았습니다. 설정에서 [안경 찾기]를 먼저 해 주세요.");
            return;
        }
        LiveSessionService service = LiveSessionService.current();
        if (service != null && LiveSessionService.isRunning()) {
            photoStageText.setText("1/4 안경 연결 중…");
            if (!service.askPhoto(PhotoAsk.DEFAULT_QUESTION)) {
                photoStageText.setText("지금은 사진을 찍을 수 없습니다. 잠시 뒤 다시 시도해 주세요.");
            }
            return;
        }
        photoStageText.setText("1/4 안경 연결 중…");
        boolean started = PhotoAsk.ask(this, PhotoAsk.DEFAULT_QUESTION, null, photoUi);
        if (!started) {
            photoStageText.setText("지금은 사진을 찍을 수 없습니다. 잠시 뒤 다시 시도해 주세요.");
        }
    }

    /** 대화 중이 아닐 때(앱이 직접 REST 로 묻는 길)의 진행 표시. */
    private final PhotoAsk.Ui photoUi = new PhotoAsk.Ui() {
        @Override
        public void onStage(final int step, final String text, final int percent) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    photoStageText.setText(text);
                }
            });
        }

        @Override
        public void onAnswer(final String text) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    appendTranscript("AI", text);
                    photoStageText.setText("4/4 답변 도착 — 위 대화창을 보세요");
                }
            });
        }

        @Override
        public void onError(final String message) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    photoStageText.setText(message);
                    appendTranscript("오류", message);
                }
            });
        }
    };

    private void checkGlasses() {
        glassesText.setText("안경 상태 확인 중…");
        GlassesBle.Listener bleListener = new GlassesBle.Listener() {
            @Override
            public void onScan(boolean scanning) {
            }

            @Override
            public void onStatus(final String summary) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        glassesText.setText(summary);
                    }
                });
            }

            @Override
            public void onNote(final String text) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        glassesText.setText(text);
                    }
                });
            }
        };
        glassesBle.startScan(bleListener);
        glassesBle.connectToSaved();
    }

    private void refreshGlassesLine() {
        String name = Prefs.glassesName(this);
        boolean route = Prefs.routeGlasses(this);
        if (!route) {
            glassesText.setText("폰 스피커/마이크로 대화");
            return;
        }
        String bonded = AudioRouter.bondedGlassesSummary(this);
        if (bonded != null && !bonded.isEmpty()) {
            glassesText.setText("안경(블루투스): " + bonded);
        } else if (name != null && !name.isEmpty()) {
            glassesText.setText("안경: " + name + " — 아직 블루투스 페어링되지 않음 (설정에서 페어링)");
        } else {
            glassesText.setText(R.string.settings_glasses_none);
        }
    }

    private void renderRunning(boolean isRunning, String status) {
        statusText.setText(status == null ? "" : status);
        startButton.setText(isRunning ? R.string.main_stop : R.string.main_start);
        // 라이브/연결 중이면 에메랄드-시안, 중지 상태면 코랄-앰버 필 버튼.
        startButton.setBackgroundResource(isRunning
                ? R.drawable.bg_button_stop : R.drawable.bg_button_primary);
        startButton.setTextColor(ContextCompat.getColor(this, R.color.on_accent));
        if (statusDot != null) {
            boolean connecting = isRunning && status != null && status.contains("연결");
            statusDot.setBackgroundResource(!isRunning ? R.drawable.bg_dot_idle
                    : connecting ? R.drawable.bg_dot_warn : R.drawable.bg_dot_active);
        }
    }

    private void appendTranscript(String who, String text) {
        if (text == null || text.isEmpty()) {
            return;
        }
        transcript.append(who).append(": ").append(text).append("\n");
        if (transcript.length() > 8000) {
            transcript.delete(0, transcript.length() - 6000);
        }
        transcriptText.setTextColor(ContextCompat.getColor(this, R.color.text_primary));
        transcriptText.setText(transcript.toString());
        transcriptScroll.post(new Runnable() {
            @Override
            public void run() {
                transcriptScroll.fullScroll(View.FOCUS_DOWN);
            }
        });
    }

    // ---- LiveSessionService.Listener ----

    @Override
    public void onSession(final String status, final boolean isRunning) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                renderRunning(isRunning, status);
            }
        });
    }

    @Override
    public void onRoute(final String description) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                glassesText.setText(description);
            }
        });
    }

    @Override
    public void onInputText(final String text) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                appendTranscript("나", text);
            }
        });
    }

    @Override
    public void onOutputText(final String text) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                appendTranscript("AI", text);
            }
        });
    }

    @Override
    public void onError(final String message) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                appendTranscript("오류", message);
                Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show();
            }
        });
    }

    @Override
    public void onPhotoStage(final int step, final String text, final int percent) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                photoStageText.setText(text);
            }
        });
    }

    @Override
    public void onPhotoAnswer(final String text) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                appendTranscript("AI", text);
                photoStageText.setText("4/4 답변 도착 — 위 대화창을 보세요");
            }
        });
    }

    @Override
    public void onInterpreterUpdate(String heard, String translated, boolean translatedIsKorean,
                                    boolean turnComplete) {
        // 통역 모드의 큰 자막은 InterpreterActivity 가 맡는다.
    }

    @Override
    public void onInterpreterRoute(final boolean forCounterpart, final String description) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (description != null && !description.isEmpty()) {
                    glassesText.setText(description);
                }
            }
        });
    }
}
