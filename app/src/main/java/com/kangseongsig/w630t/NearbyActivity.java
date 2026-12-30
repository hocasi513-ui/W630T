package com.kangseongsig.w630t;

import android.Manifest;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognizerIntent;
import android.speech.tts.TextToSpeech;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import java.util.ArrayList;
import java.util.Locale;

/**
 * 1.0.4 — 🧭 주변 · 길 안내 + 주차 위치 기억 (독립 화면).
 *
 * <ul>
 *   <li>위치 권한({@code ACCESS_FINE_LOCATION}/{@code ACCESS_COARSE_LOCATION})은 앱 시작이 아니라
 *       이 화면에서 위치 기능이 필요할 때만 묻는다.</li>
 *   <li>{@link LocationHelper} 로 GPS·네트워크의 마지막 위치를 즉시 읽고, 최신 위치를 한 번 더 요청한다.</li>
 *   <li>음성(한국어 {@link RecognizerIntent}) 또는 글자로 질문하면 현재 좌표와 함께 Gemini REST
 *       ({@link NearbyGuideClient})에 보내 답을 화면에 보여 주고 한국어 TTS 로 읽는다.</li>
 *   <li>주차 위치 저장·거리/방위 안내·길찾기·삭제는 {@link ParkingSpotStore} 와 {@link GeoMath} 로 처리한다.</li>
 * </ul>
 */
public class NearbyActivity extends AppCompatActivity {

    private static final int REQUEST_LOCATION = 7301;
    private static final int REQUEST_VOICE = 7302;

    /** 시험에서 가짜 Gemini 전송을 끼우기 위한 자리(보통 null). */
    static volatile NearbyGuideClient.Transport transportOverride;

    private LocationManager locationManager;
    private Location currentLocation;
    private TextView locationStatus;
    private TextView parkingStatus;
    private EditText parkingMemoInput;
    private EditText questionInput;
    private TextView statusText;
    private TextView answerText;
    private Button askButton;
    private TextToSpeech tts;
    private boolean ttsReady;
    private String lastQuestion = "";
    private String lastAnswer = "";
    private boolean asking = false;
    /** 위치 권한·위치 확인을 기다리는 중에 이어서 실행할 동작. */
    private Runnable pendingAfterPermission;

    private final LocationListener locationListener = new LocationListener() {
        @Override
        public void onLocationChanged(@NonNull Location location) {
            LocationHelper.stopUpdates(locationManager, this);
            setCurrentLocation(location);
            Runnable action = pendingAfterPermission;
            pendingAfterPermission = null;
            if (action != null && !isFinishing()) {
                action.run();
            }
        }

        @Override
        public void onStatusChanged(String provider, int status, Bundle extras) {
        }

        @Override
        public void onProviderEnabled(@NonNull String provider) {
        }

        @Override
        public void onProviderDisabled(@NonNull String provider) {
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_nearby);

        locationManager = (LocationManager) getSystemService(LOCATION_SERVICE);
        locationStatus = findViewById(R.id.nearbyLocationStatus);
        parkingStatus = findViewById(R.id.nearbyParkingStatus);
        parkingMemoInput = findViewById(R.id.nearbyParkingMemoInput);
        questionInput = findViewById(R.id.nearbyQuestionInput);
        statusText = findViewById(R.id.nearbyStatusText);
        answerText = findViewById(R.id.nearbyAnswerText);
        askButton = findViewById(R.id.nearbyAskButton);

        initTts();
        updateParkingStatus();
        bindButtons();
        requestLocationOnOpen();
    }

    private void bindButtons() {
        findViewById(R.id.nearbyRefreshLocationButton).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                refreshLocation();
            }
        });
        findViewById(R.id.nearbyParkingSaveButton).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onSaveParkingClicked();
            }
        });
        findViewById(R.id.nearbyParkingShowButton).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onShowParkingClicked();
            }
        });
        findViewById(R.id.nearbyParkingRouteButton).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onParkingRouteClicked();
            }
        });
        findViewById(R.id.nearbyParkingClearButton).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onClearParkingClicked();
            }
        });
        findViewById(R.id.nearbyVoiceButton).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onVoiceClicked();
            }
        });
        askButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ask(questionInput.getText() == null ? "" : questionInput.getText().toString());
            }
        });
        bindChip(R.id.nearbyChip1);
        bindChip(R.id.nearbyChip2);
        bindChip(R.id.nearbyChip3);
        bindChip(R.id.nearbyChip4);
        findViewById(R.id.nearbyMapButton).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onMapClicked();
            }
        });
        findViewById(R.id.nearbyRepeatTtsButton).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (lastAnswer == null || lastAnswer.trim().isEmpty()) {
                    Toast.makeText(NearbyActivity.this, R.string.nearby_nothing_to_speak,
                            Toast.LENGTH_SHORT).show();
                    return;
                }
                speak(lastAnswer);
            }
        });
    }

    private void bindChip(int id) {
        View chip = findViewById(id);
        if (chip == null) {
            return;
        }
        chip.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String text = ((TextView) v).getText() == null ? "" : ((TextView) v).getText().toString();
                questionInput.setText(text);
                ask(text);
            }
        });
    }

    // ---- TTS ----

    private void initTts() {
        try {
            tts = new TextToSpeech(this, new TextToSpeech.OnInitListener() {
                @Override
                public void onInit(int status) {
                    if (status == TextToSpeech.SUCCESS && tts != null) {
                        try {
                            int result = tts.setLanguage(Locale.KOREAN);
                            ttsReady = result != TextToSpeech.LANG_MISSING_DATA
                                    && result != TextToSpeech.LANG_NOT_SUPPORTED;
                        } catch (Throwable ignored) {
                            ttsReady = false;
                        }
                    }
                }
            });
        } catch (Throwable error) {
            tts = null;
            ttsReady = false;
        }
    }

    /** 답변을 한국어 TTS 로 읽는다. TTS 를 쓸 수 없으면 조용히 넘어간다. */
    void speak(String text) {
        if (text == null || text.trim().isEmpty() || tts == null || !ttsReady) {
            return;
        }
        try {
            tts.speak(speakable(text), TextToSpeech.QUEUE_FLUSH, null, "nearby-answer");
        } catch (Throwable ignored) {
        }
    }

    /** TTS 가 별표·샵 같은 마크다운 기호를 읽지 않게 걸러 낸다. */
    static String speakable(String text) {
        if (text == null) {
            return "";
        }
        return text.replace("**", "").replace("##", "").replace("#", "")
                .replace("`", "").replace("* ", "").trim();
    }

    // ---- 위치 권한·위치 ----

    private boolean hasLocationPermission() {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED
                || ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
    }

    private void requestLocationPermission() {
        ActivityCompat.requestPermissions(this, new String[]{
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION,
        }, REQUEST_LOCATION);
    }

    /** 화면을 열면 위치 권한을 묻고, 이미 허용돼 있으면 마지막 위치를 바로 보여 준다. */
    private void requestLocationOnOpen() {
        if (!hasLocationPermission()) {
            requestLocationPermission();
            return;
        }
        refreshLocation();
    }

    /** 마지막으로 알려진 위치를 즉시 반영하고, 최신 위치 한 번을 더 요청한다. */
    private void refreshLocation() {
        if (!hasLocationPermission()) {
            requestLocationPermission();
            return;
        }
        Location last = LocationHelper.bestLastKnown(locationManager);
        if (last != null) {
            setCurrentLocation(last);
        } else {
            locationStatus.setText(R.string.nearby_location_loading);
        }
        boolean requested = LocationHelper.requestSingleFix(locationManager, locationListener);
        if (!requested && last == null) {
            locationStatus.setText(R.string.nearby_location_unavailable);
        }
    }

    private void setCurrentLocation(Location location) {
        if (location == null) {
            return;
        }
        currentLocation = location;
        String accuracy = location.hasAccuracy()
                ? getString(R.string.nearby_accuracy_format, location.getAccuracy())
                : getString(R.string.nearby_accuracy_unknown);
        locationStatus.setText(getString(R.string.nearby_location_format,
                location.getLatitude(), location.getLongitude(), accuracy,
                LocationHelper.providerLabel(location.getProvider())));
    }

    /** 위치가 필요한 동작을 실행한다. 권한이 없으면 먼저 묻고, 위치가 없으면 최신 위치를 기다린다. */
    private void runWithLocation(final Runnable action) {
        if (action == null) {
            return;
        }
        if (!hasLocationPermission()) {
            pendingAfterPermission = action;
            requestLocationPermission();
            return;
        }
        Location last = LocationHelper.bestLastKnown(locationManager);
        if (last != null) {
            setCurrentLocation(last);
        }
        if (currentLocation == null) {
            pendingAfterPermission = action;
            locationStatus.setText(R.string.nearby_location_loading);
            boolean requested = LocationHelper.requestSingleFix(locationManager, locationListener);
            if (!requested) {
                pendingAfterPermission = null;
                locationStatus.setText(R.string.nearby_location_unavailable);
                Toast.makeText(this, R.string.nearby_location_unavailable, Toast.LENGTH_LONG).show();
            }
            return;
        }
        action.run();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQUEST_LOCATION) {
            return;
        }
        if (hasLocationPermission()) {
            refreshLocation();
            Runnable action = pendingAfterPermission;
            pendingAfterPermission = null;
            if (action != null) {
                runWithLocation(action);
            }
        } else {
            pendingAfterPermission = null;
            locationStatus.setText(R.string.nearby_location_permission_needed);
            Toast.makeText(this, R.string.nearby_location_permission_denied, Toast.LENGTH_LONG).show();
        }
    }

    // ---- 주차 위치 기억 ----

    private void updateParkingStatus() {
        ParkingSpotStore.Spot spot = ParkingSpotStore.load(this);
        if (spot == null) {
            parkingStatus.setText(R.string.nearby_parking_none);
            return;
        }
        String memo = spot.memo.isEmpty()
                ? "" : getString(R.string.nearby_parking_memo_suffix, spot.memo);
        parkingStatus.setText(getString(R.string.nearby_parking_saved,
                ParkingSpotStore.formatSavedAt(spot.savedAt), spot.lat, spot.lon, memo));
    }

    private void onSaveParkingClicked() {
        runWithLocation(new Runnable() {
            @Override
            public void run() {
                Location location = currentLocation;
                if (location == null) {
                    return;
                }
                final String memo = parkingMemoInput.getText() == null
                        ? "" : parkingMemoInput.getText().toString().trim();
                ParkingSpotStore.save(NearbyActivity.this, location.getLatitude(),
                        location.getLongitude(), System.currentTimeMillis(), memo);
                updateParkingStatus();
                Toast.makeText(NearbyActivity.this, R.string.nearby_parking_saved_toast,
                        Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void onShowParkingClicked() {
        final ParkingSpotStore.Spot spot = ParkingSpotStore.load(this);
        if (spot == null) {
            Toast.makeText(this, R.string.nearby_parking_none_toast, Toast.LENGTH_SHORT).show();
            return;
        }
        runWithLocation(new Runnable() {
            @Override
            public void run() {
                Location here = currentLocation;
                if (here == null) {
                    return;
                }
                double distance = GeoMath.distanceMeters(here.getLatitude(), here.getLongitude(),
                        spot.lat, spot.lon);
                String text;
                String spoken;
                if (distance < 10.0) {
                    text = getString(R.string.nearby_parking_here);
                    spoken = getString(R.string.nearby_parking_speak_here);
                } else {
                    double bearing = GeoMath.bearingDegrees(here.getLatitude(), here.getLongitude(),
                            spot.lat, spot.lon);
                    String distanceText = GeoMath.formatDistance(distance);
                    text = getString(R.string.nearby_parking_distance,
                            GeoMath.directionPhrase(bearing), distanceText, Math.round(bearing));
                    spoken = getString(R.string.nearby_parking_speak,
                            GeoMath.directionName(bearing) + "쪽으로", distanceText);
                }
                if (!spot.memo.isEmpty()) {
                    text = text + "\n" + getString(R.string.nearby_parking_memo_line, spot.memo);
                    spoken = spoken + " " + getString(R.string.nearby_parking_speak_memo, spot.memo);
                }
                answerText.setText(text);
                statusText.setText(R.string.nearby_status_parking);
                speak(spoken);
            }
        });
    }

    private void onParkingRouteClicked() {
        ParkingSpotStore.Spot spot = ParkingSpotStore.load(this);
        if (spot == null) {
            Toast.makeText(this, R.string.nearby_parking_none_toast, Toast.LENGTH_SHORT).show();
            return;
        }
        String label = getString(R.string.nearby_parking_label);
        if (!MapIntents.openRoute(this, spot.lat, spot.lon, label)) {
            Toast.makeText(this, R.string.nearby_map_unavailable, Toast.LENGTH_LONG).show();
        }
    }

    private void onClearParkingClicked() {
        ParkingSpotStore.clear(this);
        updateParkingStatus();
        Toast.makeText(this, R.string.nearby_parking_cleared_toast, Toast.LENGTH_SHORT).show();
    }

    // ---- 질문(음성·글자) → Gemini → 답변 ----

    private void onVoiceClicked() {
        try {
            Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ko-KR");
            intent.putExtra(RecognizerIntent.EXTRA_PROMPT, getString(R.string.nearby_voice_prompt));
            startActivityForResult(intent, REQUEST_VOICE);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, R.string.nearby_voice_unavailable, Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_VOICE || resultCode != RESULT_OK || data == null) {
            return;
        }
        ArrayList<String> results = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
        if (results == null || results.isEmpty() || results.get(0) == null
                || results.get(0).trim().isEmpty()) {
            Toast.makeText(this, R.string.nearby_voice_empty, Toast.LENGTH_SHORT).show();
            return;
        }
        String spoken = results.get(0).trim();
        questionInput.setText(spoken);
        ask(spoken);
    }

    /** 질문을 받아 위치를 확인한 뒤 Gemini 로 보낸다. */
    void ask(final String rawQuestion) {
        final String question = rawQuestion == null ? "" : rawQuestion.trim();
        if (question.isEmpty()) {
            Toast.makeText(this, R.string.nearby_question_empty, Toast.LENGTH_SHORT).show();
            return;
        }
        if (asking) {
            return;
        }
        runWithLocation(new Runnable() {
            @Override
            public void run() {
                doAsk(question);
            }
        });
    }

    private void doAsk(final String question) {
        final String apiKey = ApiModePrefs.activeKey(this);
        if (apiKey == null || apiKey.trim().isEmpty()) {
            String message = getString(R.string.nearby_no_api_key);
            statusText.setText(getString(R.string.nearby_status_error, message));
            Toast.makeText(this, message, Toast.LENGTH_LONG).show();
            return;
        }
        final Location location = currentLocation;
        if (location == null) {
            Toast.makeText(this, R.string.nearby_location_unavailable, Toast.LENGTH_LONG).show();
            return;
        }
        lastQuestion = question;
        asking = true;
        askButton.setEnabled(false);
        statusText.setText(R.string.nearby_status_thinking);

        final String key = apiKey.trim();
        final String model = ApiModePrefs.activeModel(this);
        // 1.0.5 — Google 검색 연결 도구(google_search)는 유료 모드에서만 시도한다.
        // 무료 모드에서 도구를 붙이면 무료 티어 grounding 할당량 0 때문에 첫 요청부터 HTTP 429가 난다.
        final boolean searchGrounding = ApiModePrefs.isPaid(this);
        final double lat = location.getLatitude();
        final double lon = location.getLongitude();
        final double accuracy = location.hasAccuracy() ? location.getAccuracy() : 0.0;

        NearbyGuideClient.Transport override = transportOverride;
        if (override != null) {
            handleOutcome(NearbyGuideClient.ask(override, key, model, lat, lon, accuracy, question,
                    searchGrounding));
            return;
        }
        final Handler main = new Handler(Looper.getMainLooper());
        Thread worker = new Thread(new Runnable() {
            @Override
            public void run() {
                final NearbyGuideClient.Outcome outcome = NearbyGuideClient.ask(
                        new NearbyGuideClient.OkHttpTransport(NearbyGuideClient.createHttpClient()),
                        key, model, lat, lon, accuracy, question, searchGrounding);
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!isFinishing() && !isDestroyed()) {
                            handleOutcome(outcome);
                        }
                    }
                });
            }
        }, "nearby-guide");
        worker.start();
    }

    void handleOutcome(NearbyGuideClient.Outcome outcome) {
        asking = false;
        askButton.setEnabled(true);
        if (outcome != null && outcome.isSuccess()) {
            lastAnswer = outcome.answer;
            answerText.setText(outcome.answer);
            statusText.setText(outcome.searchUsed
                    ? R.string.nearby_status_answer_grounded : R.string.nearby_status_answer);
            speak(outcome.answer);
        } else {
            String message = outcome == null || outcome.error == null
                    ? getString(R.string.nearby_answer_failed) : outcome.error;
            statusText.setText(getString(R.string.nearby_status_error, message));
            Toast.makeText(this, message, Toast.LENGTH_LONG).show();
        }
    }

    /** 질문의 목적지를 지도 앱으로 연다. */
    private void onMapClicked() {
        String query = lastQuestion;
        if (query == null || query.trim().isEmpty()) {
            query = questionInput.getText() == null ? "" : questionInput.getText().toString().trim();
        }
        if (query.isEmpty()) {
            Toast.makeText(this, R.string.nearby_map_no_question, Toast.LENGTH_SHORT).show();
            return;
        }
        boolean opened;
        if (currentLocation != null && hasLocationPermission()) {
            opened = MapIntents.openSearch(this, currentLocation.getLatitude(),
                    currentLocation.getLongitude(), query);
        } else {
            opened = MapIntents.openSearchWithoutLocation(this, query);
        }
        if (!opened) {
            Toast.makeText(this, R.string.nearby_map_unavailable, Toast.LENGTH_LONG).show();
        }
    }

    // ---- 생명주기 ----

    @Override
    protected void onPause() {
        try {
            if (tts != null && ttsReady) {
                tts.stop();
            }
        } catch (Throwable ignored) {
        }
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        LocationHelper.stopUpdates(locationManager, locationListener);
        if (tts != null) {
            try {
                tts.stop();
                tts.shutdown();
            } catch (Throwable ignored) {
            }
            tts = null;
            ttsReady = false;
        }
        super.onDestroy();
    }
}
