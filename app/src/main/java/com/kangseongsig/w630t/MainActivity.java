package com.kangseongsig.w630t;

import android.Manifest;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.projection.MediaProjectionManager;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SurfaceView;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.widget.NestedScrollView;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.ArrayList;
import java.util.List;

public class MainActivity extends AppCompatActivity implements LiveSessionService.Listener, GlassesBle.Listener {

    private static final String TAG = "MainActivity";
    private static final int REQUEST_PERMISSIONS = 101;
    private static final int REQUEST_CAMERA = 103;
    private static final int REQUEST_WIFI_IMPORT = 104;
    private static final int REQUEST_WIFI_CLEAR = 105;
    /** 1.0.0 — 메인 화면 인라인 안경 실시간 화면(+자동 라이브 대화) 권한 요청. */
    private static final int REQUEST_GLASSES_LIVE = 106;
    /** 1.0.7 — 📺 동영상 소리 실시간 번역: 시스템 MediaProjection(화면 공유) 동의 창. */
    private static final int REQUEST_MEDIA_PROJECTION = 107;

    private TextView statusText;
    private View statusDot;
    private TextView micStatusText;
    private TextView glassesText;
    /** 1.0.2 — 메인 화면 안경 배터리 표시(🔋 85% / ⚡ 85%). */
    private TextView glassesBatteryText;
    private TextView photoStageText;
    private TextView transcriptText;
    /** 0.8.3 — 메인 화면 전체를 감싸는 바깥 스크롤. */
    private NestedScrollView mainScroll;
    private ScrollView transcriptScroll;
    private Button startButton;
    /** 0.9.13 — 대화 중에만 보이는 [✋ 말 끊기]. */
    private Button bargeInButton;
    private Spinner presetSpinner;
    private Button interpreterButton;
    /** 1.0.6 — 🎧 이어폰 동시통역(듣기 전용) 원터치 토글. */
    private Button simulButton;
    /** 1.0.7 — 📺 동영상 소리 실시간 번역 버튼·상태 줄. */
    private Button videoTranslateButton;
    private TextView playbackStatusText;
    /** 1.0.7 — 권한을 허용한 뒤 화면 공유 동의 창을 이어서 띄운다. */
    private boolean pendingVideoTranslate = false;
    private Button cameraButton;
    private ImageView cameraPreview;
    private TextView cameraStatusText;
    private Button wakeButton;
    private TextView wakeTitleText;
    private TextView wakeStatusText;
    private Button exitButton;
    /** 0.8.0 — 안경 Wi-Fi 사진·영상 가져오기. */
    private Button wifiImportButton;
    /** 0.8.2 — 안경 내부 메모리 비우기. */
    private Button wifiClearButton;
    /** 1.0.0 — 2열 액션 카드의 [📡 안경 실시간 화면]. */
    private Button glassesLiveButton;
    /** 1.0.4 — 무료·유료 API 원클릭 전환 배지([무료 API] ↔ [유료 API]). */
    private Button apiModeButton;
    /** 1.0.0 — 메인 화면 인라인 안경 실시간 영상 카드(평소 GONE). */
    private View glassesLiveCard;
    private SurfaceView glassesLiveSurface;
    private TextView glassesLiveStatusText;
    private TextView glassesLiveDetailText;
    private TextView glassesLivePlaceholderText;
    private TextView glassesLiveConversationText;
    private Button glassesLiveAskButton;
    private Button glassesLiveStopButton;
    private Button glassesLiveRetryButton;
    private GlassesLiveController glassesLive;
    private TextView wifiImportStatusText;
    private boolean pendingWifiImport = false;
    private boolean pendingWifiClear = false;
    /** 1.0.0 — 안경 실시간 화면 권한을 허용하면 이어서 시작한다. */
    private boolean pendingGlassesLive = false;
    /** 0.8.8 — 권한을 허용한 뒤 대기 중 사진→라이브 대화를 바로 이어서 시작하기 위한 표시. */
    private boolean pendingPhotoLive = false;

    private final StringBuilder transcript = new StringBuilder();
    private MediaSession mediaSession;
    /** 0.9.14 — setupMediaSession() 이 MediaSession 에 넘긴 콜백(시험에서 같은 경로를 태운다). */
    private MediaSession.Callback mediaCallback;
    /** 0.9.14 — 마지막으로 MediaSession 에 넣은 재생 상태(라우터가 우리 세션을 고르게 하는 값). */
    private PlaybackState mediaPlaybackState;
    private GlassesBle glassesBle;
    /** 폰 카메라 실시간 보기(켜져 있을 때만 객체가 있다). */
    private PhoneCamera phoneCamera;
    /** 카메라 권한을 물어보는 중에 사용자가 켜기를 눌렀는지. */
    private boolean pendingCameraOn = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        statusText = findViewById(R.id.statusText);
        statusDot = findViewById(R.id.statusDot);
        micStatusText = findViewById(R.id.micStatusText);
        glassesText = findViewById(R.id.glassesText);
        glassesBatteryText = findViewById(R.id.glassesBatteryText);
        photoStageText = findViewById(R.id.photoStageText);
        transcriptText = findViewById(R.id.transcriptText);
        mainScroll = findViewById(R.id.mainScroll);
        transcriptScroll = findViewById(R.id.transcriptScroll);
        startButton = findViewById(R.id.startButton);
        bargeInButton = findViewById(R.id.bargeInButton);
        presetSpinner = findViewById(R.id.presetSpinner);
        interpreterButton = findViewById(R.id.interpreterButton);
        simulButton = findViewById(R.id.simulButton);
        videoTranslateButton = findViewById(R.id.videoTranslateButton);
        playbackStatusText = findViewById(R.id.playbackStatusText);
        // 1.0.2 — 메인 화면에서 '폰 카메라 실시간' 카드를 제거해 cameraButton·cameraPreview·
        // cameraStatusText 는 activity_main.xml 에 없다(필드는 null 로 남고 아래 코드는 모두 null-safe).
        wakeButton = findViewById(R.id.wakeButton);
        wakeTitleText = findViewById(R.id.wakeTitleText);
        wakeStatusText = findViewById(R.id.wakeStatusText);
        exitButton = findViewById(R.id.exitButton);
        wifiImportButton = findViewById(R.id.wifiImportButton);
        wifiClearButton = findViewById(R.id.wifiClearButton);
        glassesLiveButton = findViewById(R.id.glassesLiveButton);
        glassesLiveCard = findViewById(R.id.glassesLiveCard);
        glassesLiveSurface = findViewById(R.id.glassesLiveSurface);
        glassesLiveStatusText = findViewById(R.id.glassesLiveStatusText);
        glassesLiveDetailText = findViewById(R.id.glassesLiveDetailText);
        glassesLivePlaceholderText = findViewById(R.id.glassesLivePlaceholderText);
        glassesLiveConversationText = findViewById(R.id.glassesLiveConversationText);
        glassesLiveAskButton = findViewById(R.id.glassesLiveAskButton);
        glassesLiveStopButton = findViewById(R.id.glassesLiveStopButton);
        glassesLiveRetryButton = findViewById(R.id.glassesLiveRetryButton);
        apiModeButton = findViewById(R.id.apiModeButton);
        glassesLive = new GlassesLiveController(this, glassesLiveSurface, glassesLiveHost);
        if (glassesLiveSurface != null) {
            glassesLiveSurface.getHolder().addCallback(glassesLive);
        }
        wifiImportStatusText = findViewById(R.id.wifiImportStatusText);

        // 0.8.3 — 메인 화면 스크롤과 안쪽 대화 로그 스크롤이 서로 엇갈리지 않게 한다.
        // 대화 로그에 스크롤할 내용이 있으면 손가락을 로그가 먼저 맡고, 로그 끝에 닿으면
        // 남은 움직임이 중첩 스크롤로 바깥 메인 화면으로 넘어간다.
        if (transcriptScroll != null) {
            transcriptScroll.setNestedScrollingEnabled(true);
            transcriptScroll.setOnTouchListener(new View.OnTouchListener() {
                @Override
                public boolean onTouch(View v, MotionEvent event) {
                    if (mainScroll == null) {
                        return false;
                    }
                    switch (event.getActionMasked()) {
                        case MotionEvent.ACTION_DOWN:
                            if (transcriptScroll.canScrollVertically(1)
                                    || transcriptScroll.canScrollVertically(-1)) {
                                mainScroll.requestDisallowInterceptTouchEvent(true);
                            }
                            break;
                        case MotionEvent.ACTION_UP:
                        case MotionEvent.ACTION_CANCEL:
                            mainScroll.requestDisallowInterceptTouchEvent(false);
                            break;
                        default:
                            break;
                    }
                    return false;
                }
            });
        }

        if (wifiImportButton != null) {
            wifiImportButton.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    toggleWifiImport();
                }
            });
        }
        if (wifiClearButton != null) {
            wifiClearButton.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    confirmClearGlasses();
                }
            });
        }
        if (glassesLiveButton != null) {
            glassesLiveButton.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    onGlassesLiveButtonClicked();
                }
            });
        }
        if (glassesLiveStopButton != null) {
            glassesLiveStopButton.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    stopGlassesLivePreview();
                }
            });
        }
        if (glassesLiveRetryButton != null) {
            glassesLiveRetryButton.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    startGlassesLivePreview();
                }
            });
        }
        if (glassesLiveAskButton != null) {
            glassesLiveAskButton.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    askGlassesLiveFrame();
                }
            });
        }

        // 0.7.1 — [⏻ 앱 완전 종료]: 대화·호출어·카메라를 모두 끄고 앱을 닫는다.
        if (exitButton != null) {
            exitButton.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    confirmFullExit();
                }
            });
        }
        AppExit.attach(this);

        if (wakeButton != null) {
            wakeButton.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    toggleWakeWord();
                }
            });
        }

        setupPresetSpinner();

        // 1.0.2 — 메인 화면에서 '폰 카메라 실시간' 카드를 제거해 cameraButton 이 없다(findViewById = null).
        // 음성 명령(toggle_phone_camera) 경로는 남아 있으므로 나머지 폰 카메라 코드도 null-safe 로 둔다.
        if (cameraButton != null) {
            cameraButton.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    togglePhoneCamera();
                }
            });
        }

        startButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleSession();
            }
        });

        if (bargeInButton != null) {
            bargeInButton.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    LiveSessionService service = LiveSessionService.current();
                    if (LiveSessionService.isRunning() && service != null) {
                        service.bargeInNow();
                    }
                }
            });
        }

        findViewById(R.id.settingsButton).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, SettingsActivity.class));
            }
        });

        // 1.0.4 — 무료·유료 API 원클릭 전환 배지(탭 한 번으로 전환).
        if (apiModeButton != null) {
            apiModeButton.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    toggleApiMode();
                }
            });
        }
        updateApiModeBadge();

        // 1.0.4 — 🧭 주변 · 길 안내 + 주차 위치 기억 (독립 화면, 위치 권한은 그 화면에서만 묻는다).
        findViewById(R.id.nearbyButton).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, NearbyActivity.class));
            }
        });

        findViewById(R.id.checkButton).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                checkGlasses();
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
                    LiveSessionService service = LiveSessionService.current();
                    if (LiveSessionService.isRunning() && service != null) {
                        // 대화 중이면 통역 프롬프트로 다시 연결하면서 통역 화면을 연다.
                        service.switchPreset(1);
                        return;
                    }
                }
                startActivity(new Intent(MainActivity.this, InterpreterActivity.class));
            }
        });

        // 1.0.6 — 🎧 이어폰 동시통역(듣기 전용) 원터치 토글
        if (simulButton != null) {
            simulButton.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    toggleSimultaneous();
                }
            });
        }

        // 1.0.7 — 📺 동영상 소리 실시간 번역(유튜브·모르페 소리를 내부 오디오로 캡처해 한국어 통역)
        if (videoTranslateButton != null) {
            videoTranslateButton.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    onVideoTranslateClicked();
                }
            });
        }

        // 1.0.3 — 🎙️ 회의 녹음 · 회의록 (독립 화면)
        findViewById(R.id.meetingButton).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, MeetingActivity.class));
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
        // 1.0.2 — 안경 배터리 알림·상태를 메인 화면에서 바로 받는다.
        glassesBle.addListener(this);
        PhotoAsk.warmUp(this);
        setupMediaSession();
        refreshGlassesLine();
        updateInterpreterButton();
        updateSimulButton();
        updateCameraUi();
        updateWakeUi();
        updateWifiImportUi();
        ensurePermissions();
        showLastCrashIfAny();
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
        AppState.setScreen(AppState.SCREEN_MAIN);
        renderRunning(LiveSessionService.isRunning(), LiveSessionService.lastStatus());
        refreshGlassesLine();
        updateGlassesBatteryFromCache();
        if (presetSpinner.getSelectedItemPosition() != Prefs.preset(this)) {
            presetSpinner.setSelection(Prefs.preset(this));
        }
        updateInterpreterButton();
        updateSimulButton();
        renderPlaybackState(LiveSessionService.isPlaybackMode(),
                LiveSessionService.isPlaybackSilent(), LiveSessionService.lastStatus());
        updateApiModeBadge();
        // 대화가 이미 끝났는데 켜짐으로 남아 있으면 정리하고, 대화 중이면 다시 켠다.
        if (Prefs.phoneCamera(this) && !LiveSessionService.isRunning()) {
            Prefs.setPhoneCamera(this, false);
        }
        if (Prefs.phoneCamera(this) && LiveSessionService.isRunning()) {
            startCameraFeed();
        }
        updateCameraUi();
        updateWakeUi();
        updateWifiImportUi();
        // 1.0.0 — 음성 명령(toggle_glasses_live)이 메인 화면이 뒤에 있을 때 와서 남긴 요청을 반영한다.
        Boolean pendingGlassesLiveRequest = LiveSessionService.consumePendingGlassesLiveRequest();
        if (pendingGlassesLiveRequest != null) {
            if (pendingGlassesLiveRequest) {
                startGlassesLivePreview();
            } else {
                stopGlassesLivePreview();
            }
        }
        // 앱이 오래전에 꺼져 호출 대기가 멈춰 있으면 스위치 상태에 맞춰 다시 켜 둔다.
        // (다른 앱이 마이크를 쓰는 중이면 서비스가 알아서 기다린다)
        if (Prefs.wakeWord(this) && !LiveSessionService.isRunning()
                && !LiveSessionService.isListening() && !LiveSessionService.isYielding()
                && hasAudioPermission()) {
            Intent wake = new Intent(this, LiveSessionService.class);
            wake.setAction(LiveSessionService.ACTION_WAKE_ON);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(wake);
            } else {
                startService(wake);
            }
        }
    }

    @Override
    protected void onPause() {
        AppState.setVisible(false);
        AppState.clearScreen(AppState.SCREEN_MAIN);
        // 안드로이드는 앱이 뒤에 있으면 카메라를 쓸 수 없다. 상태(켜짐)는 두고 카메라만 닫는다.
        stopCameraFeed();
        updateCameraUi();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        AppExit.detach(this);
        // 1.0.0 — 메인 화면의 인라인 안경 실시간 화면을 정리한다(라이브 대화 세션은 서비스가 관리).
        if (glassesLive != null) {
            glassesLive.stop();
        }
        // 가져오기 중에 화면이 닫히면 네트워크 바인딩·전송 모드를 정리하게 멈춘다.
        if (GlassesWifiImporter.isBusy()) {
            GlassesWifiImporter.cancel();
        }
        if (mediaSession != null) {
            mediaSession.setActive(false);
            mediaSession.release();
            mediaSession = null;
        }
        mediaCallback = null;
        if (glassesBle != null) {
            glassesBle.removeListener(this);
            glassesBle.destroy();
        }
        super.onDestroy();
    }

    /** 1.0.4 — 현재 API 모드 배지([무료 API] ↔ [유료 API])를 갱신한다. */
    void updateApiModeBadge() {
        if (apiModeButton == null) {
            return;
        }
        apiModeButton.setText(ApiModePrefs.isPaid(this)
                ? R.string.api_mode_paid : R.string.api_mode_free);
        apiModeButton.setContentDescription(getString(R.string.api_mode_toggle_desc));
    }

    /** 1.0.4 — 배지를 눌러 무료 ↔ 유료 API 모드를 한 번에 바꾼다. */
    void toggleApiMode() {
        String mode = ApiModePrefs.toggleMode(this);
        updateApiModeBadge();
        boolean paid = ApiModePrefs.MODE_PAID.equals(mode);
        String message = getString(paid ? R.string.api_mode_switched_paid
                : R.string.api_mode_switched_free);
        if (!ApiModePrefs.hasModeKey(this, mode)) {
            message = message + " " + getString(R.string.api_mode_using_base_key);
        }
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    /** 자유 대화 · 통역 · 운전(짧게) 모드 선택. 다음 대화 시작부터 적용된다. */
    private void setupPresetSpinner() {
        try {
            bindPresetSpinner();
        } catch (Throwable error) {
            // 목록을 만드는 데 실패해도 화면은 살아 있게 둔다(v0.4.0 실행 크래시 재발 방지).
            Log.e(TAG, "모드 선택 목록을 만들지 못했습니다", error);
            CrashLog.record(this, error);
            try {
                presetSpinner.setAdapter(new ArrayAdapter<>(this,
                        android.R.layout.simple_spinner_item,
                        getResources().getStringArray(R.array.presets)));
            } catch (Throwable ignored) {
                // 목록이 없어도 나머지 화면은 동작한다.
            }
        }
    }

    private void bindPresetSpinner() {
        final String[] presets = getResources().getStringArray(R.array.presets);
        // item_spinner_selected 의 최상위 뷰는 화살표 아이콘이 함께 있는 LinearLayout 이다.
        // ArrayAdapter 는 넘겨받은 레이아웃의 최상위 뷰를 TextView 로 가정하고 캐스팅하므로,
        // 글자를 넣을 TextView id(@android:id/text1)를 함께 넘겨 줘야 한다.
        // 이 인자를 빠뜨리면 첫 화면을 그리는 순간
        // "ArrayAdapter requires the resource ID to be a TextView" 로 앱이 죽는다.
        // (v0.4.0 에서 실제로 앱이 켜지자마자 종료된 원인)
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this,
                R.layout.item_spinner_selected, android.R.id.text1, presets);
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
                updateSimulButton();
                if (changed) {
                    LiveSessionService service = LiveSessionService.current();
                    if (LiveSessionService.isRunning() && service != null) {
                        // 대화 중에 손으로 바꿔도 말로 바꾼 것과 같이 바로 적용된다.
                        service.switchPreset(position);
                    }
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
    }

    /** 지난 실행이 오류로 끝났다면 그 내용을 보여 준다(다음 실행에서 바로 원인 확인). */
    private void showLastCrashIfAny() {
        try {
            final String trace = CrashLog.read(this);
            if (trace == null || trace.isEmpty()) {
                return;
            }
            CrashLog.clear(this);
            String body = trace.length() > 4000 ? trace.substring(0, 4000) : trace;
            new MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.crash_title)
                    .setMessage(body)
                    .setPositiveButton(R.string.crash_close, null)
                    .show();
        } catch (Throwable error) {
            Log.w(TAG, "크래시 안내를 띄우지 못했습니다", error);
        }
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

    /**
     * 1.0.6 — 🎧 이어폰 동시통역 버튼. 통역 모드에서 동시통역이 켜져 있을 때만 강조한다.
     */
    void updateSimulButton() {
        if (simulButton == null) {
            return;
        }
        boolean on = Prefs.interpSimultaneous(this) && Prefs.preset(this) == 1;
        simulButton.setText(on ? R.string.main_simul_on : R.string.main_simul);
        simulButton.setBackgroundResource(on
                ? R.drawable.bg_action_card_active : R.drawable.bg_action_card);
        simulButton.setTextColor(ContextCompat.getColor(this,
                on ? R.color.accent : R.color.text_primary));
    }

    /**
     * 1.0.6 — 🎧 이어폰 동시통역 원터치 켜기/끄기.
     * 켜면 통역 모드로 바꾸고, 대화 중이면 새 프롬프트·VAD 로 바로 다시 연결하며 통역 화면을 연다.
     * 끄면 대화 중인 통역 세션을 기존 대면 양방향 통역으로 되돌린다.
     */
    void toggleSimultaneous() {
        boolean active = Prefs.interpSimultaneous(this) && Prefs.preset(this) == 1;
        boolean on = !active;
        Prefs.setInterpSimultaneous(this, on);
        LiveSessionService service = LiveSessionService.current();
        if (on) {
            if (Prefs.preset(this) != 1) {
                Prefs.setPreset(this, 1);
                if (presetSpinner != null) {
                    presetSpinner.setSelection(1);
                }
                updateInterpreterButton();
            }
            if (LiveSessionService.isRunning() && service != null) {
                service.switchPreset(1);
            } else {
                startActivity(new Intent(MainActivity.this, InterpreterActivity.class));
            }
        } else if (LiveSessionService.isRunning() && service != null
                && Prefs.preset(this) == 1) {
            service.setSimultaneous(false);
        }
        updateSimulButton();
        Toast.makeText(this, on ? R.string.simul_toast_on : R.string.simul_toast_off,
                Toast.LENGTH_SHORT).show();
    }

    /**
     * 안경 조이스틱/버튼이 미디어 키로 들어오면 대화를 켜고 끄거나, AI가 말하는 중이면
     * 세션을 유지한 채 AI 말만 바로 끊는다(0.9.13).
     *
     * <p>0.9.14 — 블루투스 안경/헤드셋의 다리 터치가 우리 앱으로 오도록 Android 미디어 버튼
     * 라우터가 요구하는 {@link PlaybackState}(재생 중/대기)를 늘 맞춰 두고, 실제로 도착하는
     * {@code KEYCODE_HEADSETHOOK}·{@code KEYCODE_MEDIA_PLAY_PAUSE} 등의 키를
     * {@link #onMediaButtonEvent(Intent)} 에서 직접 해석한다.
     */
    private void setupMediaSession() {
        mediaSession = new MediaSession(this, "w630t-live");
        mediaCallback = new MediaSession.Callback() {
            @Override
            public void onPlay() {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        handleMediaPlay();
                    }
                });
            }

            @Override
            public void onPause() {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        handleMediaPause();
                    }
                });
            }

            @Override
            public void onStop() {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        handleMediaStop();
                    }
                });
            }

            /**
             * 0.9.14 — 안경/헤드셋이 보내는 실제 미디어 키를 여기서 직접 해석한다.
             * 키를 누른 순간(ACTION_DOWN, repeatCount 0)만 한 번 동작하고, 떼는 순간(ACTION_UP)과
             * 길게 눌러 반복되는 키(repeatCount &gt; 0)는 아무 동작 없이 소비만 한다.
             * 우리가 쓰는 키는 true 를 돌려줘 Android 가 유튜브 등 다른 플레이어로 넘기지 않게 한다.
             */
            @Override
            public boolean onMediaButtonEvent(Intent mediaButtonIntent) {
                KeyEvent event = extractMediaKeyEvent(mediaButtonIntent);
                if (event == null) {
                    return super.onMediaButtonEvent(mediaButtonIntent);
                }
                final int keyCode = event.getKeyCode();
                if (!isMediaButtonKeyCode(keyCode)) {
                    return super.onMediaButtonEvent(mediaButtonIntent);
                }
                if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            handleMediaAction(keyCode);
                        }
                    });
                }
                return true;
            }
        };
        mediaSession.setCallback(mediaCallback);
        mediaSession.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS
                | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
        mediaSession.setActive(true);
        updateMediaPlaybackState(LiveSessionService.isRunning());
    }

    /** 0.9.14 — 미디어 버튼 인텐트에서 눌린 키를 꺼낸다. 없으면 null. */
    static KeyEvent extractMediaKeyEvent(Intent mediaButtonIntent) {
        if (mediaButtonIntent == null) {
            return null;
        }
        Object extra;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            extra = mediaButtonIntent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent.class);
        } else {
            extra = legacyParcelableExtra(mediaButtonIntent);
        }
        return extra instanceof KeyEvent ? (KeyEvent) extra : null;
    }

    @SuppressWarnings("deprecation")
    private static Object legacyParcelableExtra(Intent intent) {
        return intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT);
    }

    /** 0.9.14 — 안경 다리 터치/블루투스 미디어 버튼이 보내는 키인지. */
    static boolean isMediaButtonKeyCode(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_HEADSETHOOK:
            case KeyEvent.KEYCODE_MEDIA_PLAY:
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_STOP:
                return true;
            default:
                return false;
        }
    }

    /** 0.9.14 — 대기 중에 누르면 대화를 시작하는 재생 계열 키인지(일시정지·정지는 아니다). */
    static boolean isMediaStartKeyCode(int keyCode) {
        return keyCode == KeyEvent.KEYCODE_MEDIA_PLAY
                || keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                || keyCode == KeyEvent.KEYCODE_HEADSETHOOK;
    }

    /**
     * 0.9.14 — 미디어 키를 공통 규칙으로 처리한다.
     * 대화 중이면 AI가 말할 때 말만 끊고(bargeInNow), 조용하면 대화를 종료한다.
     * 대기 중이면 재생 계열 키만 대화를 시작한다.
     */
    void handleMediaAction(int keyCode) {
        if (LiveSessionService.isRunning()) {
            LiveSessionService service = LiveSessionService.current();
            if (service != null && service.isAiCurrentlySpeaking()) {
                service.bargeInNow();
            } else {
                stopLive();
            }
            return;
        }
        if (isMediaStartKeyCode(keyCode)) {
            startLive();
        }
    }

    /**
     * 0.9.14 — Android 미디어 버튼 라우터가 이 세션을 미디어 키 대상으로 고르도록
     * PlaybackState(상태 + 가능한 동작)를 만들어 MediaSession 에 넣는다.
     */
    static PlaybackState buildPlaybackState(boolean running) {
        long actions;
        int state;
        float speed;
        if (running) {
            actions = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE
                    | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_STOP;
            state = PlaybackState.STATE_PLAYING;
            speed = 1.0f;
        } else {
            actions = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PLAY_PAUSE;
            state = PlaybackState.STATE_PAUSED;
            speed = 0.0f;
        }
        return new PlaybackState.Builder()
                .setActions(actions)
                .setState(state, PlaybackState.PLAYBACK_POSITION_UNKNOWN, speed)
                .build();
    }

    /** 대화 시작/종료에 맞춰 MediaSession 재생 상태를 바꾼다. */
    void updateMediaPlaybackState(boolean running) {
        PlaybackState state = buildPlaybackState(running);
        mediaPlaybackState = state;
        MediaSession session = mediaSession;
        if (session == null) {
            return;
        }
        try {
            session.setPlaybackState(state);
        } catch (Throwable error) {
            Log.w(TAG, "MediaSession 재생 상태를 바꾸지 못했습니다", error);
        }
    }

    /** 0.9.14 — 마지막으로 MediaSession 에 넣은 재생 상태(시험용). */
    PlaybackState mediaPlaybackState() {
        return mediaPlaybackState;
    }

    /** 0.9.14 — setupMediaSession() 이 MediaSession 에 넘긴 콜백(시험용). */
    MediaSession.Callback mediaSessionCallback() {
        return mediaCallback;
    }

    /** 0.9.13 — 재생 키: 대화 중 AI가 말하면 말만 끊고, 대화 중이 아니면 시작한다. */
    void handleMediaPlay() {
        handleMediaAction(KeyEvent.KEYCODE_MEDIA_PLAY);
    }

    /** 0.9.13 — 일시정지 키: 대화 중 AI가 말하면 말만 끊고, 아니면 대화를 종료한다. */
    void handleMediaPause() {
        handleMediaAction(KeyEvent.KEYCODE_MEDIA_PAUSE);
    }

    /** 0.9.14 — 정지 키: 대화 중이면 말 끊기 또는 종료, 대기 중이면 아무 일도 하지 않는다. */
    void handleMediaStop() {
        handleMediaAction(KeyEvent.KEYCODE_MEDIA_STOP);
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
            permissions.add(Manifest.permission.NEARBY_WIFI_DEVICES);
        }
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            permissions.add(Manifest.permission.WRITE_EXTERNAL_STORAGE);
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
        List<String> missing = new ArrayList<>();
        for (String permission : missingPermissions()) {
            missing.add(permission);
        }
        // 카메라 권한은 대화 시작에 꼭 필요하진 않으므로 선택으로 함께 물어본다.
        if (!hasCameraPermission()) {
            missing.add(Manifest.permission.CAMERA);
        }
        if (!missing.isEmpty()) {
            ActivityCompat.requestPermissions(this, missing.toArray(new String[0]),
                    REQUEST_PERMISSIONS);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_CAMERA) {
            if (hasCameraPermission() && pendingCameraOn) {
                pendingCameraOn = false;
                turnCameraOn();
            } else if (!hasCameraPermission()) {
                pendingCameraOn = false;
                Toast.makeText(this, R.string.camera_permission, Toast.LENGTH_LONG).show();
                updateCameraUi();
            }
            return;
        }
        if (requestCode == REQUEST_WIFI_IMPORT) {
            if (pendingWifiImport) {
                pendingWifiImport = false;
                if (missingWifiImportPermissions().length == 0) {
                    startWifiImport();
                } else {
                    if (wifiImportStatusText != null) {
                        wifiImportStatusText.setText(R.string.wifi_import_need_permission);
                    }
                    Toast.makeText(this, R.string.wifi_import_need_permission, Toast.LENGTH_LONG).show();
                    updateWifiImportUi();
                }
            }
            return;
        }
        if (requestCode == REQUEST_WIFI_CLEAR) {
            if (pendingWifiClear) {
                pendingWifiClear = false;
                if (missingWifiClearPermissions().length == 0) {
                    startClearGlasses();
                } else {
                    if (wifiImportStatusText != null) {
                        wifiImportStatusText.setText(R.string.wifi_clear_need_permission);
                    }
                    updateWifiImportUi();
                }
            }
            return;
        }
        if (requestCode == REQUEST_GLASSES_LIVE) {
            if (pendingGlassesLive) {
                pendingGlassesLive = false;
                if (glassesLivePermissionsGranted()) {
                    startGlassesLivePreview();
                } else {
                    showGlassesLiveCard();
                    if (glassesLiveStatusText != null) {
                        glassesLiveStatusText.setTextColor(ContextCompat.getColor(this, R.color.coral));
                        glassesLiveStatusText.setText(R.string.live_need_permission);
                    }
                    Toast.makeText(this, R.string.live_need_permission, Toast.LENGTH_LONG).show();
                }
            }
            return;
        }
        if (requestCode != REQUEST_PERMISSIONS) {
            return;
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, R.string.main_mic_permission, Toast.LENGTH_LONG).show();
        }
        // 1.0.7 — 📺 동영상 소리 번역이 권한을 기다리던 중이었으면 허용됐을 때 화면 공유 동의 창을 띄운다.
        if (pendingVideoTranslate) {
            pendingVideoTranslate = false;
            if (missingPermissions().length == 0) {
                launchMediaProjectionConsent();
            }
            return;
        }
        // 0.8.8 — [📸 찍어서 물어보기]가 권한을 기다리던 중이었으면, 허용됐을 때 바로 이어서 시작한다.
        if (pendingPhotoLive) {
            pendingPhotoLive = false;
            if (missingPermissions().length == 0) {
                askPhoto();
            } else if (photoStageText != null) {
                photoStageText.setText(R.string.photo_live_need_permission);
            }
        }
        // 처음 설치 때 함께 물어본 카메라 권한이 허용됐고 사용자가 켜기를 기다렸다면 이어서 켠다.
        if (pendingCameraOn && hasCameraPermission()) {
            pendingCameraOn = false;
            turnCameraOn();
        }
    }

    // ---- 1.0.7: 📺 동영상 소리 실시간 번역 ----

    /**
     * [📺 동영상 소리 번역] 버튼: 꺼져 있으면 안내 창을 먼저 보여 주고, 켜져 있으면 바로 멈춘다.
     */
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
                R.string.main_video_translate, R.string.main_video_translate_on);
        VideoTranslateUi.renderStatus(playbackStatusText, active, silentStuck, status);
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

    // ---- 폰 카메라 실시간 보기 ----

    private boolean hasCameraPermission() {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED;
    }

    private void togglePhoneCamera() {
        if (Prefs.phoneCamera(this)) {
            turnCameraOff();
            return;
        }
        if (!hasCameraPermission()) {
            pendingCameraOn = true;
            ActivityCompat.requestPermissions(this,
                    new String[]{Manifest.permission.CAMERA}, REQUEST_CAMERA);
            return;
        }
        turnCameraOn();
    }

    private void turnCameraOn() {
        Prefs.setPhoneCamera(this, true);
        if (!LiveSessionService.isRunning()) {
            updateCameraUi();
            Toast.makeText(this, R.string.camera_wait_session, Toast.LENGTH_SHORT).show();
            return;
        }
        startCameraFeed();
        updateCameraUi();
    }

    private void turnCameraOff() {
        Prefs.setPhoneCamera(this, false);
        stopCameraFeed();
        updateCameraUi();
    }

    private void startCameraFeed() {
        if (!hasCameraPermission()) {
            return;
        }
        if (phoneCamera != null && phoneCamera.isRunning()) {
            return;
        }
        stopCameraFeed();
        phoneCamera = new PhoneCamera(this, cameraSink);
        if (!phoneCamera.start()) {
            // 실패 원인은 cameraSink.onError 에서 표시하고 상태를 되돌린다.
            phoneCamera = null;
        }
        updateCameraUi();
    }

    private void stopCameraFeed() {
        PhoneCamera active = phoneCamera;
        phoneCamera = null;
        if (active != null) {
            active.stop();
        }
    }

    /** 카메라가 찍은 한 장: 라이브 세션으로 보내고, 화면 미리보기에도 그린다. */
    private final PhoneCamera.Sink cameraSink = new PhoneCamera.Sink() {
        @Override
        public void onFrame(byte[] jpeg) {
            LiveSessionService service = LiveSessionService.current();
            if (service != null) {
                service.sendCameraFrame(jpeg);
            }
            final Bitmap bitmap = decodeJpeg(jpeg);
            if (bitmap == null) {
                return;
            }
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (cameraPreview != null) {
                        cameraPreview.setImageBitmap(bitmap);
                    }
                }
            });
        }

        @Override
        public void onError(final String message) {
            Log.w(TAG, "phone camera: " + message);
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    Prefs.setPhoneCamera(MainActivity.this, false);
                    stopCameraFeed();
                    updateCameraUi();
                    if (cameraStatusText != null) {
                        cameraStatusText.setText(getString(R.string.camera_error, message));
                    }
                }
            });
        }
    };

    private Bitmap decodeJpeg(byte[] jpeg) {
        try {
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inSampleSize = 2;
            return BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, options);
        } catch (Throwable error) {
            return null;
        }
    }

    private void updateCameraUi() {
        if (cameraButton == null || cameraPreview == null || cameraStatusText == null) {
            return;
        }
        boolean wanted = Prefs.phoneCamera(this);
        boolean live = wanted && phoneCamera != null && phoneCamera.isRunning();
        cameraButton.setText(wanted ? R.string.camera_turn_off : R.string.camera_turn_on);
        cameraPreview.setVisibility(live ? View.VISIBLE : View.GONE);
        if (live) {
            cameraStatusText.setText(R.string.camera_on_hint);
        } else if (wanted) {
            cameraStatusText.setText(LiveSessionService.isRunning()
                    ? R.string.camera_starting_hint : R.string.camera_wait_session);
        } else {
            cameraStatusText.setText(R.string.camera_off_hint);
            cameraPreview.setImageDrawable(null);
        }
    }

    // ---- 0.6.0: "헤이 제니" 호출 대기 ----

    private boolean hasAudioPermission() {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
    }

    private void toggleWakeWord() {
        if (Prefs.wakeWord(this)) {
            turnWakeOff();
        } else {
            turnWakeOn();
        }
    }

    private void turnWakeOn() {
        if (!hasAudioPermission()) {
            Toast.makeText(this, R.string.wake_need_mic, Toast.LENGTH_LONG).show();
            ActivityCompat.requestPermissions(this,
                    new String[]{Manifest.permission.RECORD_AUDIO}, REQUEST_PERMISSIONS);
            return;
        }
        Prefs.setWakeWord(this, true);
        Intent intent = new Intent(this, LiveSessionService.class);
        intent.setAction(LiveSessionService.ACTION_WAKE_ON);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent);
        } else {
            startService(intent);
        }
        updateWakeUi();
    }

    private void turnWakeOff() {
        Prefs.setWakeWord(this, false);
        Intent intent = new Intent(this, LiveSessionService.class);
        intent.setAction(LiveSessionService.ACTION_WAKE_OFF);
        startService(intent);
        updateWakeUi();
    }

    private void updateWakeUi() {
        if (wakeButton == null || wakeStatusText == null) {
            return;
        }
        // 0.7.0 — 기기별로 고른 호출어를 카드 제목과 안내에 보여 준다.
        String label = Prefs.wakeWordLabel(this);
        if (wakeTitleText != null) {
            wakeTitleText.setText(getString(R.string.main_wake_word, label));
        }
        boolean wanted = Prefs.wakeWord(this);
        wakeButton.setText(wanted ? R.string.wake_turn_off : R.string.wake_turn_on);
        if (!wanted) {
            wakeStatusText.setText(getString(R.string.wake_off_hint, label));
            return;
        }
        if (LiveSessionService.isRunning()) {
            wakeStatusText.setText(getString(R.string.wake_busy_hint, label));
            return;
        }
        String status = LiveSessionService.wakeStatus();
        if (status != null && !status.isEmpty()) {
            wakeStatusText.setText(status);
        } else {
            wakeStatusText.setText(getString(R.string.wake_preparing_hint));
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
        startLive(true);
    }

    /**
     * @param openInterpreterIfNeeded 통역 모드일 때 큰 자막 화면(InterpreterActivity)을 함께 띄울지.
     *                               안경 실시간 화면에서 자동으로 시작할 때는 메인 화면을 유지하도록 false.
     */
    private void startLive(boolean openInterpreterIfNeeded) {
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
        // 통역 모드면 상대에게 바로 보여 줄 수 있는 큰 자막 화면을 함께 띄운다.
        if (openInterpreterIfNeeded && Prefs.preset(this) == 1) {
            startActivity(new Intent(this, InterpreterActivity.class));
        }
    }

    private void stopLive() {
        Intent intent = new Intent(this, LiveSessionService.class);
        intent.setAction(LiveSessionService.ACTION_STOP);
        startService(intent);
        renderRunning(false, "대기 중");
    }

    // ---- 0.7.1: [⏻ 앱 완전 종료] ----

    /** 실수로 눌러도 되는 일이 없게 한 번 물어본다(호출 대기 설정도 함께 꺼진다). */
    private void confirmFullExit() {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.exit_confirm_title)
                .setMessage(R.string.exit_confirm_body)
                .setNegativeButton(R.string.exit_cancel, null)
                .setPositiveButton(R.string.exit_confirm_ok, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        requestFullExit();
                    }
                })
                .show();
    }

    /**
     * 앱 완전 종료를 서비스에 부탁한다. 서비스가 마이크·오디오·알림을 정리하고
     * 열려 있는 화면([{@link AppExit}])까지 모두 닫는다.
     */
    void requestFullExit() {
        // 서비스를 못 띄우는 상황이어도 혼자 다시 켜지지 않게 설정부터 꺼 둔다.
        Prefs.setWakeWord(this, false);
        Prefs.setPhoneCamera(this, false);
        stopCameraFeed();
        updateWakeUi();
        updateCameraUi();
        Intent intent = new Intent(this, LiveSessionService.class);
        intent.setAction(LiveSessionService.ACTION_FULL_EXIT);
        startService(intent);
    }

    /** 안경 카메라로 지금 눈앞을 찍어 Gemini 에게 물어본다. (1.0.0부터 메인 메뉴 버튼은 없고 음성·호환 경로로만 부른다) */
    void askPhoto() {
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
        // 0.8.8 — 대화가 꺼져 있으면: 안경 사진을 먼저 찍고(깨끗한 BLE), 사진이 오면
        // Gemini Live 대화를 열어 그 대화에 사진을 묻는다. 답을 들은 뒤에도 말로 계속
        // 이어서 물어볼 수 있고, Live 연결이 안 되면 서비스가 REST 답변으로 폴백한다.
        if (ApiModePrefs.activeKey(this).isEmpty()) {
            photoStageText.setText(R.string.photo_live_no_key);
            Toast.makeText(this, R.string.main_no_key, Toast.LENGTH_LONG).show();
            startActivity(new Intent(this, SettingsActivity.class));
            return;
        }
        String[] missing = missingPermissions();
        if (missing.length > 0) {
            pendingPhotoLive = true;
            ActivityCompat.requestPermissions(this, missing, REQUEST_PERMISSIONS);
            return;
        }
        photoStageText.setText("1/4 안경 연결 중…");
        Intent intent = new Intent(this, LiveSessionService.class);
        intent.setAction(LiveSessionService.ACTION_START);
        intent.putExtra(LiveSessionService.EXTRA_ROUTE_GLASSES, Prefs.routeGlasses(this));
        intent.putExtra(LiveSessionService.EXTRA_PHOTO_QUESTION, PhotoAsk.DEFAULT_QUESTION);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent);
        } else {
            startService(intent);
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

    // ---- 1.0.0: 메인 화면 인라인 📡 안경 실시간 화면 + 라이브 대화 자동 시작 ----

    private boolean glassesLivePermissionsGranted() {
        return missingPermissions().length == 0 && missingLivePreviewPermissions().length == 0;
    }

    /** 안경 실시간 화면(RTSP)에 필요한 권한 중 아직 허용되지 않은 것. */
    private String[] missingLivePreviewPermissions() {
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
        if (ContextCompat.checkSelfPermission(this, permission)
                != PackageManager.PERMISSION_GRANTED) {
            missing.add(permission);
        }
    }

    private void onGlassesLiveButtonClicked() {
        if (glassesLive != null && glassesLive.isActive()) {
            scrollToGlassesLiveCard();
            return;
        }
        startGlassesLivePreview();
    }

    /**
     * 1.0.0 — 메인 화면에서 안경 실시간 화면을 켠다.
     * <ul>
     *   <li>평소 숨겨진 인라인 카드(glassesLiveCard)를 펼치고 GlassesLivePreview(RTSP)를 시작한다</li>
     *   <li>라이브 대화 세션이 꺼져 있으면 startLive()도 함께 자동 시작한다</li>
     *   <li>이미 라이브 대화 중이면 세션을 끊지 않고 그대로 두고, 준비됐으면 안경 실시간 화면 안내만 보낸다</li>
     * </ul>
     */
    void startGlassesLivePreview() {
        if (glassesLive == null) {
            return;
        }
        if (glassesLive.isActive()) {
            scrollToGlassesLiveCard();
            return;
        }
        if (GlassesCamera.isBusy() || GlassesWifiImporter.isBusy() || GlassesLivePreview.isBusy()) {
            showGlassesLiveCard();
            if (glassesLiveStatusText != null) {
                glassesLiveStatusText.setTextColor(ContextCompat.getColor(this, R.color.coral));
                glassesLiveStatusText.setText(R.string.live_busy);
            }
            return;
        }
        if (ApiModePrefs.activeKey(this).trim().isEmpty()) {
            // 라이브 대화를 자동으로 함께 시작해야 하므로 API 키가 먼저 있어야 한다.
            Toast.makeText(this, R.string.main_no_key, Toast.LENGTH_LONG).show();
            startActivity(new Intent(this, SettingsActivity.class));
            return;
        }
        List<String> missing = new ArrayList<>();
        for (String p : missingPermissions()) {
            if (!missing.contains(p)) {
                missing.add(p);
            }
        }
        for (String p : missingLivePreviewPermissions()) {
            if (!missing.contains(p)) {
                missing.add(p);
            }
        }
        if (!missing.isEmpty()) {
            pendingGlassesLive = true;
            ActivityCompat.requestPermissions(this, missing.toArray(new String[0]), REQUEST_GLASSES_LIVE);
            return;
        }
        showGlassesLiveCard();
        resetGlassesLiveCard();
        if (!glassesLive.start()) {
            if (glassesLiveStatusText != null) {
                glassesLiveStatusText.setTextColor(ContextCompat.getColor(this, R.color.coral));
                glassesLiveStatusText.setText(R.string.live_busy);
            }
            return;
        }
        if (!LiveSessionService.isRunning()) {
            // 1.0.0 — 라이브 화면을 켜면 라이브 대화까지 자동으로 함께 시작한다.
            startLive(false);
            setGlassesLiveConversation(getString(R.string.live_talk_connecting));
        } else {
            // 이미 라이브 대화 중이면 세션을 끊지 않고 그대로 유지한 채 안경 화면을 얹는다.
            LiveSessionService service = LiveSessionService.current();
            if (service != null && service.isLiveReady()) {
                setGlassesLiveConversation(getString(R.string.live_talk_active));
                glassesLive.announceReadyIfNeeded();
            } else {
                setGlassesLiveConversation(getString(R.string.live_talk_connecting));
            }
        }
        scrollToGlassesLiveCard();
    }

    /**
     * 1.0.0 — 안경 실시간 화면만 끈다(안경 RTSP·Wi-Fi AP 정리 + 캐시 프레임 삭제).
     * 라이브 음성 대화는 사용자가 직접 끄거나 계속 이어 갈 수 있게 그대로 둔다.
     */
    void stopGlassesLivePreview() {
        pendingGlassesLive = false;
        if (glassesLive != null) {
            glassesLive.stop();
        }
        LiveSessionService service = LiveSessionService.current();
        if (service != null) {
            service.clearLatestGlassesFrame();
        }
        if (glassesLiveCard != null) {
            glassesLiveCard.setVisibility(View.GONE);
        }
        if (glassesLiveConversationText != null) {
            glassesLiveConversationText.setVisibility(View.GONE);
            glassesLiveConversationText.setText("");
        }
    }

    private void showGlassesLiveCard() {
        if (glassesLiveCard != null) {
            glassesLiveCard.setVisibility(View.VISIBLE);
        }
    }

    private void resetGlassesLiveCard() {
        if (glassesLiveStatusText != null) {
            glassesLiveStatusText.setTextColor(ContextCompat.getColor(this, R.color.text_primary));
            glassesLiveStatusText.setText(R.string.live_stage_request);
        }
        if (glassesLiveDetailText != null) {
            glassesLiveDetailText.setText("");
        }
        if (glassesLivePlaceholderText != null) {
            glassesLivePlaceholderText.setVisibility(View.VISIBLE);
            glassesLivePlaceholderText.setText(R.string.live_placeholder_waiting);
        }
        if (glassesLiveAskButton != null) {
            glassesLiveAskButton.setEnabled(false);
        }
        if (glassesLiveRetryButton != null) {
            glassesLiveRetryButton.setVisibility(View.GONE);
        }
        if (glassesLiveConversationText != null) {
            glassesLiveConversationText.setVisibility(View.GONE);
            glassesLiveConversationText.setText("");
        }
    }

    private void scrollToGlassesLiveCard() {
        if (mainScroll == null || glassesLiveCard == null) {
            return;
        }
        mainScroll.post(new Runnable() {
            @Override
            public void run() {
                mainScroll.smoothScrollTo(0, Math.max(0, glassesLiveCard.getTop() - 16));
            }
        });
    }

    private void setGlassesLiveConversation(String text) {
        if (glassesLiveConversationText == null) {
            return;
        }
        glassesLiveConversationText.setVisibility(View.VISIBLE);
        glassesLiveConversationText.setText(text == null ? "" : text);
    }

    private static String glassesLiveSizeLabel(String base, int width, int height) {
        return width > 0 && height > 0 ? base + " (" + width + "×" + height + ")" : base;
    }

    /** 1.0.0 — 인라인 카드의 [📸 이 장면 물어보기]. */
    private void askGlassesLiveFrame() {
        if (glassesLive == null || !glassesLive.isPlaying()) {
            setGlassesLiveConversation(getString(R.string.live_ask_no_frame));
            return;
        }
        LiveSessionService service = LiveSessionService.current();
        if (service != null && service.isLiveReady() && GlassesLivePreview.isBusy()) {
            // 라이브 대화 중이면 최신 실시간 프레임을 라이브 세션으로 바로 다시 보낸다.
            if (service.askPhoto(PhotoAsk.DEFAULT_QUESTION)) {
                setGlassesLiveConversation(getString(R.string.live_ask_pending));
                return;
            }
        }
        glassesLive.askCurrentFrame(new PhotoAsk.Ui() {
            @Override
            public void onStage(int step, String text, int percent) {
            }

            @Override
            public void onAnswer(String text) {
                setGlassesLiveConversation(getString(R.string.live_ask_answer, text));
            }

            @Override
            public void onError(String message) {
                setGlassesLiveConversation(getString(R.string.live_ask_error, message));
            }
        });
    }

    private final GlassesLiveController.Host glassesLiveHost = new GlassesLiveController.Host() {
        @Override
        public void onGlassesLiveStage(int step, String status, String detail) {
            if (glassesLiveStatusText != null && status != null) {
                glassesLiveStatusText.setText(status);
            }
            if (glassesLiveDetailText != null && detail != null && !detail.isEmpty()) {
                glassesLiveDetailText.setText(detail);
            }
        }

        @Override
        public void onGlassesLivePlaying(String url, int width, int height) {
            if (glassesLivePlaceholderText != null) {
                glassesLivePlaceholderText.setVisibility(View.GONE);
            }
            if (glassesLiveAskButton != null) {
                glassesLiveAskButton.setEnabled(true);
            }
            if (glassesLiveRetryButton != null) {
                glassesLiveRetryButton.setVisibility(View.GONE);
            }
            if (glassesLiveStatusText != null) {
                glassesLiveStatusText.setTextColor(ContextCompat.getColor(MainActivity.this, R.color.text_primary));
                glassesLiveStatusText.setText(glassesLiveSizeLabel(
                        getString(R.string.live_stage_playing), width, height));
            }
            if (glassesLiveDetailText != null) {
                glassesLiveDetailText.setText(url == null ? "" : url);
            }
        }

        @Override
        public void onGlassesLiveVideoSize(int width, int height) {
            if (glassesLiveStatusText != null && glassesLive != null && glassesLive.isPlaying()) {
                glassesLiveStatusText.setText(glassesLiveSizeLabel(
                        getString(R.string.live_stage_playing), width, height));
            }
        }

        @Override
        public void onGlassesLiveError(String message, String detail) {
            if (glassesLiveAskButton != null) {
                glassesLiveAskButton.setEnabled(false);
            }
            if (glassesLivePlaceholderText != null) {
                glassesLivePlaceholderText.setVisibility(View.VISIBLE);
                glassesLivePlaceholderText.setText(R.string.live_placeholder_off);
            }
            if (glassesLiveRetryButton != null) {
                glassesLiveRetryButton.setVisibility(View.VISIBLE);
            }
            if (glassesLiveStatusText != null) {
                glassesLiveStatusText.setTextColor(ContextCompat.getColor(MainActivity.this, R.color.coral));
                glassesLiveStatusText.setText(message == null ? "" : message);
            }
            if (glassesLiveDetailText != null) {
                glassesLiveDetailText.setText(detail == null ? "" : detail);
            }
        }

        @Override
        public void onGlassesLiveStopped() {
            stopGlassesLivePreview();
        }

        @Override
        public void onGlassesLiveReady(LiveSessionService service) {
            if (service != null) {
                service.announceGlassesStream();
            }
            setGlassesLiveConversation(getString(R.string.live_talk_active));
        }

        @Override
        public void onGlassesLiveConversation(String text) {
            setGlassesLiveConversation(text);
        }
    };

    // ---- 0.8.0: 안경 Wi-Fi 사진·영상 가져오기 ----

    /** 안경 Wi-Fi 가져오기에만 필요한 권한 중 아직 허용되지 않은 것. */
    private String[] missingWifiImportPermissions() {
        List<String> missing = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && ContextCompat.checkSelfPermission(this, Manifest.permission.NEARBY_WIFI_DEVICES)
                != PackageManager.PERMISSION_GRANTED) {
            missing.add(Manifest.permission.NEARBY_WIFI_DEVICES);
        }
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
                    != PackageManager.PERMISSION_GRANTED) {
                missing.add(Manifest.permission.ACCESS_FINE_LOCATION);
            }
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    != PackageManager.PERMISSION_GRANTED) {
                missing.add(Manifest.permission.WRITE_EXTERNAL_STORAGE);
            }
        }
        return missing.toArray(new String[0]);
    }

    private void toggleWifiImport() {
        if (GlassesWifiImporter.isBusy()) {
            GlassesWifiImporter.cancel();
            if (wifiImportStatusText != null) {
                wifiImportStatusText.setText(R.string.wifi_import_cancelling);
            }
            if (wifiImportButton != null) {
                wifiImportButton.setEnabled(false);
            }
            return;
        }
        if (GlassesCamera.isBusy()) {
            if (wifiImportStatusText != null) {
                wifiImportStatusText.setText(R.string.wifi_import_busy_photo);
            }
            return;
        }
        String name = Prefs.glassesName(this);
        String address = Prefs.glassesAddress(this);
        if ((address == null || address.isEmpty()) && (name == null || name.isEmpty())) {
            if (wifiImportStatusText != null) {
                wifiImportStatusText.setText(R.string.wifi_import_no_glasses);
            }
            return;
        }
        String[] missing = missingWifiImportPermissions();
        if (missing.length > 0) {
            pendingWifiImport = true;
            ActivityCompat.requestPermissions(this, missing, REQUEST_WIFI_IMPORT);
            return;
        }
        startWifiImport();
    }

    private void startWifiImport() {
        if (wifiImportButton != null) {
            wifiImportButton.setEnabled(true);
            wifiImportButton.setText(R.string.main_wifi_import_cancel);
        }
        if (wifiImportStatusText != null) {
            wifiImportStatusText.setText(R.string.wifi_import_stage_connect);
        }
        boolean started = GlassesWifiImporter.start(this, wifiImportListener);
        if (!started) {
            updateWifiImportUi();
        }
    }

    // ---- 0.8.2: 안경 내부 메모리 비우기 ----

    /** 안경 메모리 비우기에 필요한 권한 중 아직 허용되지 않은 것(BLE 연결만 하면 된다). */
    private String[] missingWifiClearPermissions() {
        List<String> missing = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                && ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT)
                != PackageManager.PERMISSION_GRANTED) {
            missing.add(Manifest.permission.BLUETOOTH_CONNECT);
        }
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P
                && ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {
            missing.add(Manifest.permission.ACCESS_FINE_LOCATION);
        }
        return missing.toArray(new String[0]);
    }

    /** [🗑️ 안경 비우기]: 실수로 원본을 잃지 않게 한 번 확인받은 뒤 실행한다. */
    private void confirmClearGlasses() {
        if (GlassesWifiImporter.isBusy()) {
            return;
        }
        String name = Prefs.glassesName(this);
        String address = Prefs.glassesAddress(this);
        if ((address == null || address.isEmpty()) && (name == null || name.isEmpty())) {
            if (wifiImportStatusText != null) {
                wifiImportStatusText.setText(R.string.wifi_import_no_glasses);
            }
            return;
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.wifi_clear_confirm_title)
                .setMessage(R.string.wifi_clear_confirm_message)
                .setNegativeButton(R.string.wifi_clear_confirm_cancel, null)
                .setPositiveButton(R.string.wifi_clear_confirm_ok, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        startClearGlasses();
                    }
                })
                .show();
    }

    private void startClearGlasses() {
        if (GlassesCamera.isBusy()) {
            if (wifiImportStatusText != null) {
                wifiImportStatusText.setText(R.string.wifi_import_busy_photo);
            }
            return;
        }
        String[] missing = missingWifiClearPermissions();
        if (missing.length > 0) {
            pendingWifiClear = true;
            ActivityCompat.requestPermissions(this, missing, REQUEST_WIFI_CLEAR);
            return;
        }
        if (wifiImportStatusText != null) {
            wifiImportStatusText.setText(R.string.wifi_clear_stage_connect);
        }
        boolean started = GlassesWifiImporter.startClear(this, wifiImportListener);
        if (!started) {
            updateWifiImportUi();
        }
    }

    private void updateWifiImportUi() {
        if (wifiImportButton == null) {
            return;
        }
        boolean busy = GlassesWifiImporter.isBusy();
        wifiImportButton.setEnabled(!busy || !GlassesWifiImporter.isClearing());
        wifiImportButton.setText(busy && !GlassesWifiImporter.isClearing()
                ? R.string.main_wifi_import_cancel : R.string.main_wifi_import);
        if (wifiClearButton != null) {
            wifiClearButton.setEnabled(!busy);
        }
        if (!busy && wifiImportStatusText != null) {
            CharSequence text = wifiImportStatusText.getText();
            if (text == null || text.length() == 0) {
                wifiImportStatusText.setText(R.string.wifi_import_hint);
            }
        }
    }

    private final GlassesWifiImporter.Listener wifiImportListener =
            new GlassesWifiImporter.Listener() {
                @Override
                public void onStage(final String text, final int percent) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (wifiImportStatusText != null) {
                                wifiImportStatusText.setText(text);
                            }
                            if (wifiImportButton != null) {
                                if (GlassesWifiImporter.isClearing()) {
                                    wifiImportButton.setEnabled(false);
                                } else {
                                    wifiImportButton.setEnabled(true);
                                    wifiImportButton.setText(R.string.main_wifi_import_cancel);
                                }
                            }
                            if (wifiClearButton != null) {
                                wifiClearButton.setEnabled(false);
                            }
                        }
                    });
                }

                @Override
                public void onDone(final int saved, final int failed, final int skipped,
                                   final String message) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (wifiImportStatusText != null) {
                                wifiImportStatusText.setText(message);
                            }
                            if (wifiImportButton != null) {
                                wifiImportButton.setEnabled(true);
                                wifiImportButton.setText(R.string.main_wifi_import);
                            }
                            if (wifiClearButton != null) {
                                wifiClearButton.setEnabled(true);
                            }
                            Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show();
                        }
                    });
                }

                @Override
                public void onError(final String message) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (wifiImportStatusText != null) {
                                wifiImportStatusText.setText(message);
                            }
                            if (wifiImportButton != null) {
                                wifiImportButton.setEnabled(true);
                                wifiImportButton.setText(R.string.main_wifi_import);
                            }
                            if (wifiClearButton != null) {
                                wifiClearButton.setEnabled(true);
                            }
                            Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show();
                        }
                    });
                }
            };

    private void checkGlasses() {
        glassesText.setText("안경 상태 확인 중…");
        // 1.0.2 — MainActivity 자체가 GlassesBle.Listener 라서 onStatus·onNote·onGlassesBattery 로 받는다.
        glassesBle.startScan(this);
        glassesBle.connectToSaved();
    }

    // ---- 1.0.2 — GlassesBle.Listener: 안경 상태·배터리 ----

    @Override
    public void onScan(boolean scanning) {
    }

    @Override
    public void onStatus(final String summary) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (glassesText != null) {
                    glassesText.setText(summary);
                }
            }
        });
    }

    @Override
    public void onNote(final String text) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (glassesText != null) {
                    glassesText.setText(text);
                }
            }
        });
    }

    @Override
    public void onGlassesBattery(final int percent, final boolean charging) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                updateGlassesBattery(percent, charging);
            }
        });
    }

    /** 안경이 연결돼 배터리 값이 들어오면 🔋 85% (충전 중이면 ⚡ 85%) 를 보여 주고, 없으면 숨긴다. */
    private void updateGlassesBattery(int percent, boolean charging) {
        if (glassesBatteryText == null) {
            return;
        }
        if (percent < 0 || percent > 100) {
            glassesBatteryText.setText("");
            glassesBatteryText.setVisibility(View.GONE);
            return;
        }
        glassesBatteryText.setText(getString(
                charging ? R.string.main_glasses_battery_charging : R.string.main_glasses_battery,
                percent));
        glassesBatteryText.setVisibility(View.VISIBLE);
    }

    private void updateGlassesBatteryFromCache() {
        if (glassesBle == null) {
            updateGlassesBattery(-1, false);
            return;
        }
        Integer percent = glassesBle.lastBatteryPercent();
        if (percent == null) {
            updateGlassesBattery(-1, false);
        } else {
            updateGlassesBattery(percent, glassesBle.lastBatteryCharging());
        }
    }

    private void refreshGlassesLine() {
        String name = Prefs.glassesName(this);
        boolean route = Prefs.routeGlasses(this);
        if (!route) {
            // 0.7.6 — 블루투스 이어폰이 연결돼 있으면 일반 대화 소리가 그 이어폰으로 나간다.
            String bt = AudioRouter.bluetoothOutputLabel(this);
            if (bt == null) {
                glassesText.setText("폰 스피커/마이크로 대화");
            } else if ("블루투스 이어폰".equals(bt)) {
                glassesText.setText(R.string.main_route_earphones);
            } else {
                glassesText.setText(getString(R.string.main_route_earphones_named, bt));
            }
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
        if (micStatusText != null && !isRunning) {
            // 0.7.2 — 대화가 끝나면 마이크 진단 문구를 숨긴다.
            micStatusText.setText("");
            micStatusText.setVisibility(View.GONE);
        }
        startButton.setText(isRunning ? R.string.main_stop : R.string.main_start);
        // 라이브/연결 중이면 에메랄드-시안, 중지 상태면 코랄-앰버 필 버튼.
        startButton.setBackgroundResource(isRunning
                ? R.drawable.bg_button_stop : R.drawable.bg_button_primary);
        startButton.setTextColor(ContextCompat.getColor(this, R.color.on_accent));
        if (bargeInButton != null) {
            // 0.9.13 — 대화 중에만 [✋ 말 끊기]를 보여 주고 누를 수 있게 한다(대기 중에는 숨김).
            bargeInButton.setVisibility(isRunning ? View.VISIBLE : View.GONE);
            bargeInButton.setEnabled(isRunning);
        }
        // 0.9.14 — 대화 시작/종료·연결 상태 변화마다 MediaSession 재생 상태를 맞춘다.
        updateMediaPlaybackState(isRunning);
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
        // 0.9.10 — 앞 줄이 아직 열려 있으면(줄바꿈 전) 먼저 줄을 끝내고 새 줄을 시작한다.
        if (transcript.length() > 0 && transcript.charAt(transcript.length() - 1) != '\n') {
            transcript.append('\n');
        }
        transcript.append(who).append(": ").append(text);
        renderTranscript();
    }

    /** 0.9.10 — 직전 AI 줄에 이어 붙인다("AI: " 접두어·줄바꿈 없이). */
    private void appendTranscriptContinuation(String text) {
        if (text == null || text.isEmpty()) {
            return;
        }
        if (transcript.length() == 0 || transcript.charAt(transcript.length() - 1) == '\n') {
            appendTranscript("AI", text);
            return;
        }
        transcript.append(text);
        renderTranscript();
    }

    private void renderTranscript() {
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
                if (!isRunning) {
                    // 대화가 끝나면 폰 카메라도 자동으로 꺼진다.
                    stopCameraFeed();
                } else if (Prefs.phoneCamera(MainActivity.this)) {
                    startCameraFeed();
                }
                // 1.0.0 — 인라인 안경 실시간 화면 카드의 라이브 대화 상태를 맞춘다.
                if (glassesLive != null && glassesLive.isActive()) {
                    if (isRunning) {
                        LiveSessionService service = LiveSessionService.current();
                        if (service != null && service.isLiveReady()) {
                            setGlassesLiveConversation(getString(R.string.live_talk_active));
                            glassesLive.announceReadyIfNeeded();
                        } else {
                            setGlassesLiveConversation(getString(R.string.live_talk_connecting));
                        }
                    } else {
                        setGlassesLiveConversation(getString(R.string.live_talk_ended));
                    }
                }
                updateCameraUi();
                updateWakeUi();
            }
        });
    }

    @Override
    public void onWakeState(final boolean listening, final String status) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                updateWakeUi();
            }
        });
    }

    /** 0.7.2 — 대화 중 마이크 입력이 실제로 들어가는지 1초마다 작은 글씨로 보여 준다. */
    @Override
    public void onMicDiag(final String text, final int level) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (micStatusText == null) {
                    return;
                }
                if (text == null || text.isEmpty()) {
                    micStatusText.setText("");
                    micStatusText.setVisibility(View.GONE);
                } else {
                    micStatusText.setText(text);
                    micStatusText.setVisibility(View.VISIBLE);
                }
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
                if (glassesLive != null && glassesLive.isActive()) {
                    glassesLive.announceReadyIfNeeded();
                    setGlassesLiveConversation(getString(R.string.live_talk_listening));
                }
            }
        });
    }

    @Override
    public void onOutputText(final String text) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                appendTranscript("AI", text);
                if (glassesLive != null && glassesLive.isActive()) {
                    glassesLive.announceReadyIfNeeded();
                    showGlassesLiveSnippet(text);
                }
            }
        });
    }

    /** 0.9.10 — 한 차례 안에서 이어지는 AI 자막 조각은 같은 "AI:" 줄에 합쳐 보여 준다. */
    @Override
    public void onOutputTextContinuation(final String text) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                appendTranscriptContinuation(text);
                if (glassesLive != null && glassesLive.isActive()) {
                    showGlassesLiveSnippet(text);
                }
            }
        });
    }

    /** 1.0.0 — 인라인 카드 대화 줄에 최신 AI 답변 조각을 붙인다. */
    private void showGlassesLiveSnippet(String text) {
        String piece = GlassesLiveController.snippet(text,
                GlassesLiveController.LIVE_SNIPPET_MAX_CHARS);
        String active = getString(R.string.live_talk_active);
        setGlassesLiveConversation(piece.isEmpty() ? active : active + " · " + piece);
    }

    @Override
    public void onError(final String message) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                appendTranscript("오류", message);
                Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show();
                if (glassesLive != null && glassesLive.isActive()) {
                    setGlassesLiveConversation(getString(R.string.live_talk_error,
                            message == null ? "" : message));
                }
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

    @Override
    public void onModeChanged(final int preset) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (presetSpinner.getSelectedItemPosition() != preset) {
                    presetSpinner.setSelection(preset);
                }
                updateInterpreterButton();
                updateSimulButton();
                String[] presets = getResources().getStringArray(R.array.presets);
                String name = (preset >= 0 && preset < presets.length) ? presets[preset] : "";
                if (!name.isEmpty()) {
                    Toast.makeText(MainActivity.this,
                            getString(R.string.mode_switched_status, name), Toast.LENGTH_SHORT).show();
                }
            }
        });
    }

    @Override
    public void onPhoneCameraChanged(final boolean on) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (on) {
                    if (LiveSessionService.isRunning() && hasCameraPermission()) {
                        startCameraFeed();
                    }
                } else {
                    stopCameraFeed();
                }
                updateCameraUi();
            }
        });
    }

    /**
     * 1.0.0 — 음성 명령(toggle_glasses_live): 메인 화면의 안경 실시간 화면을 즉시 켜거나 끈다.
     * 화면이 뒤에 있어 바로 전달되지 못한 요청은 onResume 에서 consumePendingGlassesLiveRequest 로 반영된다.
     */
    @Override
    public void onGlassesLiveRequested(final boolean on) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (on) {
                    startGlassesLivePreview();
                } else {
                    stopGlassesLivePreview();
                }
            }
        });
    }
}
