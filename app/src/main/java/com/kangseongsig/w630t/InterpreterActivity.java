package com.kangseongsig.w630t;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.AudioManager;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import java.util.ArrayList;
import java.util.List;

/**
 * 대면 양방향 통역 화면.
 * 상대에게 그대로 보여 줄 수 있게 번역문을 화면 가득 큰 글씨로 띄운다.
 *  - 내가 한국어로 말하면: 외국어 번역이 이 화면에 크게 뜨고 폰 스피커로 나간다.
 *  - 상대가 외국어로 말하면: 한국어 번역이 이 화면에 크게 뜨고 안경 스피커로 내 귀에 들어온다.
 * [다시 듣기]는 마지막 번역을 폰 스피커로 한 번 더 크게 읽어 준다.
 */
public class InterpreterActivity extends AppCompatActivity implements LiveSessionService.Listener {

    private static final String TAG = "InterpreterActivity";
    private static final int REQUEST_PERMISSIONS = 202;
    /** 1.0.7 — 📺 동영상 소리 실시간 번역: 시스템 MediaProjection(화면 공유) 동의 창. */
    private static final int REQUEST_MEDIA_PROJECTION = 203;

    private TextView statusText;
    private TextView routeText;
    private TextView langText;
    private TextView sourceText;
    private TextView bigText;
    /** 1.0.11 — 외국어 번역문 아래 한글 발음 표기("발음: ...") — 화면 글자로만 보여 준다. */
    private TextView pronunciationText;
    private PronunciationHints pronunciationHints;
    private Button startButton;
    private Button speakerButton;
    /** 1.0.6 — 🎧 이어폰 동시통역(듣기 전용) 토글 버튼. */
    private Button simulButton;
    private TextView simulHintText;
    /** 1.0.7 — 📺 동영상 소리 실시간 번역 버튼·상태 줄. */
    private Button videoTranslateButton;
    private TextView playbackStatusText;
    /** 1.0.7 — 권한을 허용한 뒤 화면 공유 동의 창을 이어서 띄운다. */
    private boolean pendingVideoTranslate = false;
    private Spinner interpLangSpinner;

    private boolean flipped = false;
    private String lastTranslated = "";
    private boolean lastTranslatedKorean = false;
    private SpeakerTts localTts;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_interpreter);
        AppExit.attach(this);

        statusText = findViewById(R.id.statusText);
        routeText = findViewById(R.id.routeText);
        langText = findViewById(R.id.langText);
        sourceText = findViewById(R.id.sourceText);
        bigText = findViewById(R.id.bigText);
        pronunciationText = findViewById(R.id.pronunciationText);
        setupPronunciationHints();
        startButton = findViewById(R.id.startButton);
        speakerButton = findViewById(R.id.speakerButton);
        simulButton = findViewById(R.id.simulButton);
        simulHintText = findViewById(R.id.simulHintText);
        videoTranslateButton = findViewById(R.id.videoTranslateButton);
        playbackStatusText = findViewById(R.id.playbackStatusText);
        interpLangSpinner = findViewById(R.id.interpLangSpinner);

        flipped = Prefs.interpFlip(this);
        applyFlip();

        startButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (LiveSessionService.isRunning()) {
                    stopSession();
                } else {
                    startSession();
                }
            }
        });

        findViewById(R.id.replayButton).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                replay();
            }
        });

        speakerButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                boolean on = !Prefs.interpForceSpeaker(InterpreterActivity.this);
                Prefs.setInterpForceSpeaker(InterpreterActivity.this, on);
                LiveSessionService service = LiveSessionService.current();
                if (service != null && LiveSessionService.isRunning()) {
                    service.setForceSpeaker(on);
                }
                renderSpeakerButton(on);
                Toast.makeText(InterpreterActivity.this,
                        on ? "모든 번역을 폰 스피커로 냅니다."
                                : "자동으로 되돌립니다. (내 번역은 안경으로)",
                        Toast.LENGTH_SHORT).show();
            }
        });

        findViewById(R.id.flipButton).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                flipped = !flipped;
                Prefs.setInterpFlip(InterpreterActivity.this, flipped);
                applyFlip();
            }
        });

        findViewById(R.id.mainButton).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(InterpreterActivity.this, MainActivity.class));
                finish();
            }
        });
        // 화면을 눌러도 뒤집히게 (상대에게 보여 줄 때 손이 닿는 곳 아무 데나)
        findViewById(R.id.bigPanel).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                flipped = !flipped;
                Prefs.setInterpFlip(InterpreterActivity.this, flipped);
                applyFlip();
            }
        });

        renderSpeakerButton(Prefs.interpForceSpeaker(this));
        setupInterpLanguageSpinner();
        if (simulButton != null) {
            simulButton.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    toggleSimultaneous();
                }
            });
        }
        renderSimulButton(Prefs.interpSimultaneous(this));
        if (videoTranslateButton != null) {
            videoTranslateButton.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    onVideoTranslateClicked();
                }
            });
        }
    }

    // ---- 1.0.7: 📺 동영상 소리 실시간 번역 ----

    /** [📺 동영상 소리 번역] 버튼: 꺼져 있으면 안내 창을 먼저 보여 주고, 켜져 있으면 바로 멈춘다. */
    void onVideoTranslateClicked() {
        if (LiveSessionService.isPlaybackMode()) {
            VideoTranslateUi.stopService(this);
            Toast.makeText(this, R.string.playback_toast_stopped, Toast.LENGTH_SHORT).show();
            renderPlaybackState(false, false, "");
            return;
        }
        VideoTranslateUi.showGuide(this, new Runnable() {
            @Override
            public void run() {
                requestVideoTranslate();
            }
        });
    }

    /** 지원 버전·API 키·필요 권한을 확인하고 화면 공유 동의 창을 띄운다. */
    void requestVideoTranslate() {
        if (!VideoTranslateUi.supported()) {
            Toast.makeText(this, R.string.playback_unsupported, Toast.LENGTH_LONG).show();
            return;
        }
        if (ApiModePrefs.activeKey(this).isEmpty()) {
            Toast.makeText(this, R.string.main_no_key, Toast.LENGTH_LONG).show();
            startActivity(new Intent(this, SettingsActivity.class));
            return;
        }
        String[] missing = missingPermissions();
        if (missing.length > 0) {
            pendingVideoTranslate = true;
            ActivityCompat.requestPermissions(this, missing, REQUEST_PERMISSIONS);
            return;
        }
        launchMediaProjectionConsent();
    }

    /** 시스템 MediaProjection(화면 공유) 동의 창을 띄운다. 결과는 onActivityResult 로 온다. */
    void launchMediaProjectionConsent() {
        try {
            MediaProjectionManager manager =
                    (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
            if (manager == null) {
                Toast.makeText(this, R.string.playback_unsupported, Toast.LENGTH_LONG).show();
                return;
            }
            startActivityForResult(manager.createScreenCaptureIntent(), REQUEST_MEDIA_PROJECTION);
        } catch (Exception e) {
            Log.w(TAG, "MediaProjection consent failed", e);
            Toast.makeText(this, R.string.playback_unsupported, Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_MEDIA_PROJECTION) {
            return;
        }
        if (resultCode == RESULT_OK && data != null) {
            if (VideoTranslateUi.startService(this, resultCode, data)) {
                Toast.makeText(this, R.string.playback_toast_started, Toast.LENGTH_LONG).show();
                renderPlaybackState(true, false, getString(R.string.playback_status_connecting));
            } else {
                Toast.makeText(this, R.string.playback_toast_not_started, Toast.LENGTH_LONG).show();
                renderPlaybackState(false, false, "");
            }
        } else {
            Toast.makeText(this, R.string.playback_permission_denied, Toast.LENGTH_LONG).show();
        }
    }

    /** 동영상 소리 번역 버튼·상태 줄을 지금 상태에 맞춘다. */
    void renderPlaybackState(boolean active, boolean silentStuck, String status) {
        VideoTranslateUi.renderButton(videoTranslateButton, active,
                R.string.interp_video_translate, R.string.interp_video_translate_on);
        VideoTranslateUi.renderStatus(playbackStatusText, active, silentStuck, status);
    }

    /** 1.0.6 — 🎧 이어폰 동시통역 켜기/끄기. 대화 중이면 새 프롬프트·VAD 설정으로 바로 다시 연결한다. */
    private void toggleSimultaneous() {
        boolean on = !Prefs.interpSimultaneous(this);
        Prefs.setInterpSimultaneous(this, on);
        LiveSessionService service = LiveSessionService.current();
        if (LiveSessionService.isRunning() && service != null) {
            service.setSimultaneous(on);
        }
        renderSimulButton(on);
        Toast.makeText(this, on ? R.string.simul_toast_on : R.string.simul_toast_off,
                Toast.LENGTH_SHORT).show();
    }

    /** 1.0.6 — 동시통역 토글 버튼과 안내 문구를 지금 상태에 맞춘다. */
    private void renderSimulButton(boolean on) {
        if (simulButton != null) {
            simulButton.setText(on ? R.string.interp_simul_on : R.string.interp_simul_off);
            simulButton.setTextColor(ContextCompat.getColor(this,
                    on ? R.color.accent : R.color.text_primary));
            simulButton.setBackgroundResource(on
                    ? R.drawable.bg_action_card_active : R.drawable.bg_action_card);
        }
        if (simulHintText != null) {
            simulHintText.setVisibility(on ? View.VISIBLE : View.GONE);
        }
        if (speakerButton != null) {
            // 동시통역은 언제나 내 귀(이어폰)로만 내보내므로 폰 스피커 강제 버튼은 숨긴다.
            speakerButton.setVisibility(on ? View.GONE : View.VISIBLE);
        }
    }

    /**
     * 0.7.6 — 상대방 언어 선택(자동 감지·영어·일본어·중국어·스페인어·베트남어).
     * 처음 그리기 크래시를 막기 위해 MainActivity 의 모드 스피너와 같은 방식으로 만든다.
     */
    private void setupInterpLanguageSpinner() {
        try {
            bindInterpLanguageSpinner();
        } catch (Throwable error) {
            Log.e(TAG, "통역 상대 언어 목록을 만들지 못했습니다", error);
            try {
                interpLangSpinner.setAdapter(new ArrayAdapter<>(this,
                        android.R.layout.simple_spinner_item,
                        getResources().getStringArray(R.array.interp_languages)));
            } catch (Throwable ignored) {
            }
        }
    }

    private void bindInterpLanguageSpinner() {
        String[] labels = getResources().getStringArray(R.array.interp_languages);
        // item_spinner_selected 의 최상위 뷰는 LinearLayout 이라 TextView id(@android:id/text1)를 넘겨야 한다.
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this,
                R.layout.item_spinner_selected, android.R.id.text1, labels);
        adapter.setDropDownViewResource(R.layout.item_spinner_dropdown);
        interpLangSpinner.setAdapter(adapter);
        interpLangSpinner.setSelection(InterpLanguage.indexOf(Prefs.interpLanguage(this)), false);
        interpLangSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                // 0.7.6 — 저장된 값과 같은 위치는 처음 그리기·동기화 콜백이므로 건드리지 않는다.
                String code = InterpLanguage.codeAt(position);
                if (code.equals(Prefs.interpLanguage(InterpreterActivity.this))) {
                    return;
                }
                onInterpLanguagePicked(position);
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
    }

    /** 0.7.6 — 상대방 언어를 바꾸면 저장하고, 대화 중이면 새 언어 규칙으로 바로 다시 연결한다. */
    private void onInterpLanguagePicked(int position) {
        String code = InterpLanguage.codeAt(position);
        Prefs.setInterpLanguage(this, code);
        LiveSessionService service = LiveSessionService.current();
        if (LiveSessionService.isRunning() && service != null) {
            service.setInterpLanguage(code);
        }
        String name = InterpLanguage.koreanName(code);
        Toast.makeText(this, name.isEmpty()
                        ? getString(R.string.interp_lang_changed_auto)
                        : getString(R.string.interp_lang_changed_specific, name),
                Toast.LENGTH_SHORT).show();
    }

    // ---- 1.0.11: 외국어 번역문 아래 한글 발음 표기 ----

    /**
     * 발음 표기 상태 기계를 붙인다.
     * - 조회: {@link PronunciationAsk} — Gemini REST 글 질문(기존 사진 질문과 같은 키·모델 설정)
     * - 예약: 메인 Handler
     * - 표시: bigText 바로 아래 pronunciationText ("발음: ...") — 소리로 읽지 않는다.
     */
    private void setupPronunciationHints() {
        final Handler ui = new Handler(Looper.getMainLooper());
        pronunciationHints = new PronunciationHints(
                new PronunciationHints.View() {
                    @Override
                    public void showLine(final String line) {
                        if (pronunciationText == null) {
                            return;
                        }
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                pronunciationText.setText(line);
                                pronunciationText.setVisibility(View.VISIBLE);
                            }
                        });
                    }

                    @Override
                    public void hideLine() {
                        if (pronunciationText == null) {
                            return;
                        }
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                pronunciationText.setText("");
                                pronunciationText.setVisibility(View.GONE);
                            }
                        });
                    }
                },
                new PronunciationHints.Asker() {
                    @Override
                    public void ask(String sentence, final Answer answer) {
                        PronunciationAsk.ask(InterpreterActivity.this, sentence,
                                new PronunciationAsk.Callback() {
                                    @Override
                                    public void onResult(String asked, String pronunciation) {
                                        answer.onPronunciation(asked, pronunciation);
                                    }
                                });
                    }
                },
                new PronunciationHints.Timer() {
                    @Override
                    public void schedule(Runnable task, long delayMs) {
                        ui.postDelayed(task, delayMs);
                    }

                    @Override
                    public void cancel(Runnable task) {
                        ui.removeCallbacks(task);
                    }
                });
    }

    /** 화면으로 돌아왔을 때 드롭다운을 저장된 언어와 맞춘다. */
    private void syncInterpLanguageSpinner() {
        if (interpLangSpinner == null || interpLangSpinner.getAdapter() == null) {
            return;
        }
        int index = InterpLanguage.indexOf(Prefs.interpLanguage(this));
        if (interpLangSpinner.getSelectedItemPosition() != index) {
            interpLangSpinner.setSelection(index, false);
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        LiveSessionService.addListener(this);
        renderRunning(LiveSessionService.isRunning(), LiveSessionService.lastStatus());
        renderSimulButton(Prefs.interpSimultaneous(this));
        renderPlaybackState(LiveSessionService.isPlaybackMode(),
                LiveSessionService.isPlaybackSilent(), LiveSessionService.lastStatus());
        syncInterpLanguageSpinner();
        LiveSessionService service = LiveSessionService.current();
        if (service != null && LiveSessionService.isRunning()) {
            renderSpeakerButton(service.isForceSpeaker());
            String translated = service.lastTranslation();
            if (!translated.isEmpty()) {
                lastTranslated = translated;
                lastTranslatedKorean = service.lastTranslationIsKorean();
                showTranslation(translated, lastTranslatedKorean);
                // 1.0.11 — 돌아왔을 때도 그 외국어 문장의 한글 발음 표기를 붙인다.
                if (pronunciationHints != null) {
                    pronunciationHints.onTranslated(translated, lastTranslatedKorean, true);
                }
            }
        }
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
        AppState.setScreen(AppState.SCREEN_INTERPRETER);
        if (Prefs.preset(this) != 1) {
            // 말로(또는 메인 화면에서) 모드가 바뀌었다 — 통역 화면은 더 필요 없다.
            returnToMain();
            return;
        }
        warnIfMuted();
    }

    @Override
    protected void onPause() {
        AppState.setVisible(false);
        AppState.clearScreen(AppState.SCREEN_INTERPRETER);
        super.onPause();
    }

    /** 통역 화면을 닫고 메인 화면으로. (모드가 바뀌였을 때) */
    private void returnToMain() {
        if (isFinishing()) {
            return;
        }
        startActivity(new Intent(this, MainActivity.class));
        finish();
    }

    @Override
    protected void onDestroy() {
        AppExit.detach(this);
        if (pronunciationHints != null) {
            pronunciationHints.cancelPendingAsk();
        }
        if (localTts != null) {
            localTts.shutdown();
            localTts = null;
        }
        super.onDestroy();
    }

    private void warnIfMuted() {
        try {
            AudioManager manager = (AudioManager) getSystemService(AUDIO_SERVICE);
            if (manager == null) {
                return;
            }
            int volume = manager.getStreamVolume(AudioManager.STREAM_MUSIC);
            if (volume == 0) {
                Toast.makeText(this, R.string.interp_volume_zero, Toast.LENGTH_LONG).show();
                return;
            }
            int max = manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            if (max > 0 && volume * 5 < max * 2) {
                // 최대 볼륨의 40% 미만이면 상대가 못 들을 수 있다.
                Toast.makeText(this, R.string.interp_volume_low, Toast.LENGTH_SHORT).show();
            }
        } catch (Exception ignored) {
        }
    }

    private void applyFlip() {
        float rotation = flipped ? 180f : 0f;
        bigText.setRotation(rotation);
        langText.setRotation(rotation);
        sourceText.setRotation(rotation);
        if (pronunciationText != null) {
            pronunciationText.setRotation(rotation);
        }
    }

    private void renderSpeakerButton(boolean forced) {
        speakerButton.setText(forced ? R.string.interp_speaker_forced : R.string.interp_speaker_auto);
    }

    private void showTranslation(String text, boolean korean) {
        bigText.setText(text);
        boolean simul = Prefs.interpSimultaneous(this) && Prefs.preset(this) == 1;
        String label = korean
                ? (simul ? getString(R.string.simul_lang_label) : "한국어")
                : LangDetect.label(text);
        langText.setText(label);
    }

    private void replay() {
        String text = lastTranslated;
        LiveSessionService service = LiveSessionService.current();
        if (service != null && LiveSessionService.isRunning()) {
            service.replayLast();
            return;
        }
        if (text.isEmpty()) {
            Toast.makeText(this, "아직 번역이 없습니다.", Toast.LENGTH_SHORT).show();
            return;
        }
        if (localTts == null) {
            localTts = new SpeakerTts(this);
        }
        localTts.speak(text, lastTranslatedKorean);
    }

    private void startSession() {
        if (ApiModePrefs.activeKey(this).isEmpty()) {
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
    }

    private void stopSession() {
        Intent intent = new Intent(this, LiveSessionService.class);
        intent.setAction(LiveSessionService.ACTION_STOP);
        startService(intent);
        renderRunning(false, "대기 중");
    }

    private String[] missingPermissions() {
        List<String> permissions = new ArrayList<>();
        permissions.add(Manifest.permission.RECORD_AUDIO);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            permissions.add(Manifest.permission.BLUETOOTH_SCAN);
            permissions.add(Manifest.permission.BLUETOOTH_CONNECT);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissions.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        List<String> missing = new ArrayList<>();
        for (String permission : permissions) {
            if (ContextCompat.checkSelfPermission(this, permission)
                    != PackageManager.PERMISSION_GRANTED) {
                missing.add(permission);
            }
        }
        return missing.toArray(new String[0]);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode,
                                           @androidx.annotation.NonNull String[] permissions,
                                           @androidx.annotation.NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQUEST_PERMISSIONS) {
            return;
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED) {
            if (pendingVideoTranslate) {
                pendingVideoTranslate = false;
                launchMediaProjectionConsent();
            } else {
                startSession();
            }
        } else {
            pendingVideoTranslate = false;
            Toast.makeText(this, R.string.main_mic_permission, Toast.LENGTH_LONG).show();
        }
    }

    private void renderRunning(boolean running, String status) {
        startButton.setText(running ? R.string.interp_stop : R.string.interp_start);
        startButton.setBackgroundResource(running
                ? R.drawable.bg_button_stop : R.drawable.bg_button_primary);
        startButton.setTextColor(ContextCompat.getColor(this, R.color.on_accent));
        if (running) {
            statusText.setText(status == null ? "" : status);
            statusText.setTextColor(ContextCompat.getColor(this, R.color.text_primary));
        } else {
            statusText.setText(R.string.interp_idle);
            statusText.setTextColor(ContextCompat.getColor(this, R.color.text_secondary));
        }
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
    public void onRoute(String description) {
    }

    @Override
    public void onInputText(String text) {
    }

    @Override
    public void onOutputText(String text) {
    }

    @Override
    public void onError(final String message) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                statusText.setText(message);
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
    public void onInterpreterUpdate(final String heard, final String translated,
                                    final boolean translatedIsKorean, boolean turnComplete) {
        final boolean simul = Prefs.interpSimultaneous(InterpreterActivity.this)
                && Prefs.preset(InterpreterActivity.this) == 1;
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (translated != null && !translated.isEmpty()) {
                    showTranslation(translated, translatedIsKorean);
                    lastTranslated = translated.trim();
                    lastTranslatedKorean = translatedIsKorean;
                    // 1.0.11 — 외국어 번역문이면 그 아래에 한글 발음 표기를 붙인다(한국어면 숨김).
                    if (pronunciationHints != null) {
                        pronunciationHints.onTranslated(translated, translatedIsKorean, turnComplete);
                    }
                } else if (heard != null && !heard.isEmpty()) {
                    // 1.0.6 — 동시통역에서는 새 말이 들어오는 동안에도 직전 한국어 번역을
                    // 화면에 그대로 두고 원문만 갱신한다(자막이 "듣는 중"으로 비지 않게).
                    if (!simul || lastTranslated.isEmpty()) {
                        bigText.setText(R.string.interp_listening);
                        if (pronunciationHints != null) {
                            pronunciationHints.clear();
                        }
                    }
                    langText.setText(simul ? getString(R.string.simul_lang_label)
                            : heardIsKoreanLabel(heard));
                }
                sourceText.setText(heard == null ? "" : heard);
            }
        });
    }

    private String heardIsKoreanLabel(String heard) {
        Boolean korean = LangDetect.isKoreanOrNull(heard);
        if (korean == null) {
            return "";
        }
        return korean ? "듣는 중 (한국어)" : "듣는 중 (" + LangDetect.label(heard) + ")";
    }

    @Override
    public void onInterpreterRoute(final boolean forCounterpart, final String description) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (description == null || description.isEmpty()) {
                    routeText.setVisibility(View.GONE);
                } else {
                    routeText.setText(description);
                    routeText.setVisibility(View.VISIBLE);
                }
            }
        });
    }

    @Override
    public void onModeChanged(final int preset) {
        if (preset == 1) {
            return;
        }
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                returnToMain();
            }
        });
    }

    @Override
    public void onPhoneCameraChanged(boolean on) {
        // 폰 카메라 미리보기는 메인 화면에서만 보여 준다.
    }

    @Override
    public void onPlaybackState(final boolean active, final boolean silentStuck, final String status) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                renderPlaybackState(active, silentStuck, status);
            }
        });
    }
}
