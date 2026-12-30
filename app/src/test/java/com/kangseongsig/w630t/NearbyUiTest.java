package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.Manifest;
import android.app.Activity;
import android.app.Application;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.location.Location;
import android.location.LocationManager;
import android.net.Uri;
import android.os.Looper;
import android.speech.RecognizerIntent;
import android.speech.tts.TextToSpeech;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowActivity;
import org.robolectric.shadows.ShadowApplication;
import org.robolectric.shadows.ShadowLocationManager;
import org.robolectric.shadows.ShadowTextToSpeech;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 1.0.4 — 🧭 주변 · 길 안내 화면 + 무료·유료 API 배지 시험(권한·위치·주차·질문·지도·TTS).
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class NearbyUiTest {

    private Application app;
    private ShadowApplication shadowApp;
    private LocationManager locationManager;
    private ShadowLocationManager shadowLocation;
    private ActivityController<MainActivity> mainController;
    private ActivityController<NearbyActivity> nearbyController;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        shadowApp = Shadows.shadowOf(app);
        ShadowTextToSpeech.reset();
        // 시험 환경에 한국어 TTS 가 설치된 것으로 둔다.
        ShadowTextToSpeech.addLanguageAvailability(java.util.Locale.KOREAN);
        Prefs.setSeenGuide(app, true);
        Prefs.setApiKey(app, "test-key");
        ApiModePrefs.setMode(app, ApiModePrefs.MODE_FREE);
        ApiModePrefs.setFreeApiKey(app, "");
        ApiModePrefs.setPaidApiKey(app, "");
        ApiModePrefs.setFreeModel(app, "");
        ApiModePrefs.setPaidModel(app, "");
        NearbyActivity.transportOverride = null;
        ParkingSpotStore.clear(app);
        locationManager = (LocationManager) app.getSystemService(Context.LOCATION_SERVICE);
        shadowLocation = Shadows.shadowOf(locationManager);
        shadowLocation.setProviderEnabled(LocationManager.GPS_PROVIDER, true);
        shadowLocation.setProviderEnabled(LocationManager.NETWORK_PROVIDER, true);
        drainStartedActivities();
    }

    @After
    public void tearDown() {
        if (nearbyController != null) {
            try {
                nearbyController.pause().stop().destroy();
            } catch (Exception ignored) {
            }
            nearbyController = null;
        }
        if (mainController != null) {
            try {
                mainController.pause().stop().destroy();
            } catch (Exception ignored) {
            }
            mainController = null;
        }
        NearbyActivity.transportOverride = null;
        ParkingSpotStore.clear(app);
    }

    private void drainStartedActivities() {
        while (shadowApp.getNextStartedActivity() != null) {
            // 남아 있는 인텐트를 비운다.
        }
    }

    private void grantLocation() {
        shadowApp.grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION);
    }

    private void setLastKnown(double lat, double lon, float accuracy, long time) {
        Location location = new Location(LocationManager.GPS_PROVIDER);
        location.setLatitude(lat);
        location.setLongitude(lon);
        location.setAccuracy(accuracy);
        location.setTime(time);
        shadowLocation.setLastKnownLocation(LocationManager.GPS_PROVIDER, location);
    }

    private static void idleMain() {
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    /** Robolectric 의 TTS 초기화 콜백을 직접 전달해 한국어 TTS 준비 상태로 만든다. */
    private void deliverTtsInit() {
        TextToSpeech tts = ShadowTextToSpeech.getLastTextToSpeechInstance();
        assertNotNull(tts);
        ShadowTextToSpeech shadowTts = Shadows.shadowOf(tts);
        if (shadowTts.getOnInitListener() != null) {
            shadowTts.getOnInitListener().onInit(TextToSpeech.SUCCESS);
        }
    }

    /** 호출을 기록하고 정해 둔 응답을 돌려주는 가짜 Gemini 전송. */
    private static final class FakeTransport implements NearbyGuideClient.Transport {
        final List<String> urls = new ArrayList<>();
        final List<String> bodies = new ArrayList<>();
        final List<NearbyGuideClient.HttpResult> results = new ArrayList<>();

        FakeTransport reply(int code, String body) {
            results.add(new NearbyGuideClient.HttpResult(code, body));
            return this;
        }

        @Override
        public NearbyGuideClient.HttpResult post(String url, byte[] body) {
            urls.add(url);
            bodies.add(new String(body == null ? new byte[0] : body, StandardCharsets.UTF_8));
            if (results.isEmpty()) {
                return new NearbyGuideClient.HttpResult(500, "{}");
            }
            return results.remove(0);
        }
    }

    private static String successBody(String text, boolean grounded) throws Exception {
        JSONObject part = new JSONObject().put("text", text);
        JSONObject content = new JSONObject().put("parts", new JSONArray().put(part));
        JSONObject candidate = new JSONObject().put("finishReason", "STOP").put("content", content);
        if (grounded) {
            candidate.put("groundingMetadata", new JSONObject());
        }
        return new JSONObject().put("candidates", new JSONArray().put(candidate)).toString();
    }

    // ---- 메인 화면: 버튼·배지 ----

    @Test
    public void mainScreenShowsApiModeBadgeAndNearbyButton() {
        mainController = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity main = mainController.get();

        Button badge = main.findViewById(R.id.apiModeButton);
        assertNotNull(badge);
        assertEquals(View.VISIBLE, badge.getVisibility());
        assertEquals(app.getString(R.string.api_mode_free), badge.getText().toString());

        badge.performClick();
        assertEquals(app.getString(R.string.api_mode_paid), badge.getText().toString());
        assertTrue(ApiModePrefs.isPaid(app));
        badge.performClick();
        assertEquals(app.getString(R.string.api_mode_free), badge.getText().toString());
        assertFalse(ApiModePrefs.isPaid(app));

        View nearby = main.findViewById(R.id.nearbyButton);
        assertNotNull(nearby);
        assertEquals(View.VISIBLE, nearby.getVisibility());
        assertEquals(app.getString(R.string.main_nearby), ((Button) nearby).getText().toString());

        nearby.performClick();
        Intent next = shadowApp.getNextStartedActivity();
        while (next != null && !NearbyActivity.class.getName()
                .equals(next.getComponent() == null ? "" : next.getComponent().getClassName())) {
            next = shadowApp.getNextStartedActivity();
        }
        assertNotNull(next);
        assertEquals(NearbyActivity.class.getName(), next.getComponent().getClassName());
    }

    @Test
    public void mainScreenDoesNotRequestLocationPermissionAtStart() {
        mainController = Robolectric.buildActivity(MainActivity.class).setup();
        ShadowActivity.PermissionsRequest request =
                Shadows.shadowOf(mainController.get()).getLastRequestedPermission();
        if (request == null || request.requestedPermissions == null) {
            return;
        }
        List<String> requested = Arrays.asList(request.requestedPermissions);
        assertFalse("메인 화면 시작 시 위치 권한을 묻지 않는다",
                requested.contains(Manifest.permission.ACCESS_FINE_LOCATION));
        assertFalse("메인 화면 시작 시 위치 권한을 묻지 않는다",
                requested.contains(Manifest.permission.ACCESS_COARSE_LOCATION));
    }

    @Test
    public void mainScreenBadgeShowsPaidAfterSettingsSaved() {
        Prefs.setApiKey(app, "base-key");
        ApiModePrefs.setMode(app, ApiModePrefs.MODE_PAID);
        mainController = Robolectric.buildActivity(MainActivity.class).setup();
        Button badge = mainController.get().findViewById(R.id.apiModeButton);
        assertEquals(app.getString(R.string.api_mode_paid), badge.getText().toString());
    }

    // ---- 주변 화면: 위치 권한 ----

    @Test
    public void nearbyActivityRequestsLocationPermissionOnOpenOnlyWhenMissing() {
        nearbyController = Robolectric.buildActivity(NearbyActivity.class).setup();
        NearbyActivity activity = nearbyController.get();

        ShadowActivity.PermissionsRequest request = Shadows.shadowOf(activity).getLastRequestedPermission();
        assertNotNull(request);
        List<String> requested = Arrays.asList(request.requestedPermissions);
        assertTrue(requested.contains(Manifest.permission.ACCESS_FINE_LOCATION));
        assertTrue(requested.contains(Manifest.permission.ACCESS_COARSE_LOCATION));
        assertEquals(app.getString(R.string.nearby_location_unknown),
                ((TextView) activity.findViewById(R.id.nearbyLocationStatus)).getText().toString());
        // 화면의 주차·질문 버튼은 그대로 보인다.
        assertEquals(View.VISIBLE,
                activity.findViewById(R.id.nearbyParkingSaveButton).getVisibility());
        assertEquals(View.VISIBLE,
                activity.findViewById(R.id.nearbyAskButton).getVisibility());
    }

    @Test
    public void nearbyActivityReadsLastKnownLocationWhenPermissionGranted() {
        grantLocation();
        setLastKnown(37.5665, 126.9780, 12f, 1000L);
        nearbyController = Robolectric.buildActivity(NearbyActivity.class).setup();
        idleMain();
        NearbyActivity activity = nearbyController.get();

        String status = ((TextView) activity.findViewById(R.id.nearbyLocationStatus)).getText().toString();
        assertTrue(status, status.contains("37.56650"));
        assertTrue(status, status.contains("126.97800"));
        assertTrue(status, status.contains("12m"));
        assertEquals(app.getString(R.string.nearby_parking_none),
                ((TextView) activity.findViewById(R.id.nearbyParkingStatus)).getText().toString());
    }

    // ---- 주차 위치 저장·안내·길찾기·삭제 ----

    @Test
    public void parkingSaveShowRouteAndClear() {
        grantLocation();
        setLastKnown(37.5665, 126.9780, 12f, 1000L);
        nearbyController = Robolectric.buildActivity(NearbyActivity.class).setup();
        idleMain();
        deliverTtsInit();
        NearbyActivity activity = nearbyController.get();

        // 저장
        ((EditText) activity.findViewById(R.id.nearbyParkingMemoInput)).setText("지하 2층 B3");
        activity.findViewById(R.id.nearbyParkingSaveButton).performClick();

        ParkingSpotStore.Spot spot = ParkingSpotStore.load(app);
        assertNotNull(spot);
        assertEquals(37.5665, spot.lat, 1e-6);
        assertEquals(126.9780, spot.lon, 1e-6);
        assertEquals("지하 2층 B3", spot.memo);
        String savedText = ((TextView) activity.findViewById(R.id.nearbyParkingStatus)).getText().toString();
        assertTrue(savedText, savedText.contains("주차 위치 저장됨"));
        assertTrue(savedText, savedText.contains("지하 2층 B3"));
        assertTrue(savedText, savedText.contains("KST"));

        // 저장한 곳보다 남쪽 111m 로 이동한 뒤 [📍 저장한 위치 보기/안내]
        setLastKnown(37.5655, 126.9780, 8f, 2000L);
        activity.findViewById(R.id.nearbyRefreshLocationButton).performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        activity.findViewById(R.id.nearbyParkingShowButton).performClick();

        String answer = ((TextView) activity.findViewById(R.id.nearbyAnswerText)).getText().toString();
        assertTrue(answer, answer.contains("북쪽"));
        assertTrue(answer, answer.contains("111m"));
        assertTrue(answer, answer.contains("지하 2층 B3"));
        assertEquals(app.getString(R.string.nearby_status_parking),
                ((TextView) activity.findViewById(R.id.nearbyStatusText)).getText().toString());

        // 한국어 TTS 로 주차 위치를 읽었다.
        TextToSpeech tts = ShadowTextToSpeech.getLastTextToSpeechInstance();
        assertNotNull(tts);
        String spoken = Shadows.shadowOf(tts).getLastSpokenText();
        assertNotNull(spoken);
        assertTrue(spoken, spoken.contains("북쪽으로"));
        assertTrue(spoken, spoken.contains("111m"));
        assertTrue(spoken, spoken.contains("지하 2층 B3"));

        // [🗺️ 주차 위치로 길찾기] → Google Maps 내비게이션 인텐트
        drainStartedActivities();
        activity.findViewById(R.id.nearbyParkingRouteButton).performClick();
        Intent route = shadowApp.getNextStartedActivity();
        assertNotNull(route);
        String data = route.getDataString();
        assertTrue(data, data.startsWith("google.navigation:q=37.566500,126.978000"));

        // [🗑 삭제]
        activity.findViewById(R.id.nearbyParkingClearButton).performClick();
        assertNull(ParkingSpotStore.load(app));
        assertEquals(app.getString(R.string.nearby_parking_none),
                ((TextView) activity.findViewById(R.id.nearbyParkingStatus)).getText().toString());
    }

    @Test
    public void parkingShowWithoutSavedSpotDoesNotCrashAndRouteIsIgnored() {
        grantLocation();
        setLastKnown(37.5665, 126.9780, 12f, 1000L);
        nearbyController = Robolectric.buildActivity(NearbyActivity.class).setup();
        NearbyActivity activity = nearbyController.get();
        drainStartedActivities();

        activity.findViewById(R.id.nearbyParkingShowButton).performClick();
        activity.findViewById(R.id.nearbyParkingRouteButton).performClick();

        assertNull(shadowApp.getNextStartedActivity());
        assertEquals(app.getString(R.string.nearby_answer_empty),
                ((TextView) activity.findViewById(R.id.nearbyAnswerText)).getText().toString());
    }

    // ---- 질문 → Gemini → 답변 ----

    @Test
    public void askInFreeModeSendsNoSearchToolAndShowsAnswer() throws Exception {
        grantLocation();
        setLastKnown(37.5665, 126.9780, 12f, 1000L);
        FakeTransport transport = new FakeTransport()
                .reply(200, successBody("근처 GS칼텍스가 가장 가깝고 쌉니다.", true));
        NearbyActivity.transportOverride = transport;

        nearbyController = Robolectric.buildActivity(NearbyActivity.class).setup();
        idleMain();
        deliverTtsInit();
        NearbyActivity activity = nearbyController.get();

        ((EditText) activity.findViewById(R.id.nearbyQuestionInput)).setText("가장 가까운 싼 주유소");
        activity.findViewById(R.id.nearbyAskButton).performClick();

        assertEquals("근처 GS칼텍스가 가장 가깝고 쌉니다.",
                ((TextView) activity.findViewById(R.id.nearbyAnswerText)).getText().toString());
        // 1.0.5 — 무료 모드는 Google 검색 도구 없이 일반 요청이라 grounded 표시가 붙지 않는다.
        assertEquals(app.getString(R.string.nearby_status_answer),
                ((TextView) activity.findViewById(R.id.nearbyStatusText)).getText().toString());
        assertTrue(activity.findViewById(R.id.nearbyAskButton).isEnabled());

        assertEquals(1, transport.urls.size());
        assertTrue(transport.urls.get(0).contains("/models/gemini-3.5-flash-lite:generateContent?key=test-key"));
        String sent = transport.bodies.get(0);
        assertFalse("무료 모드 요청에는 google_search 도구가 없어야 한다", sent.contains("google_search"));
        assertTrue(sent.contains("37.56650"));
        assertTrue(sent.contains("126.97800"));
        assertTrue(sent.contains("가장 가까운 싼 주유소"));

        TextToSpeech tts = ShadowTextToSpeech.getLastTextToSpeechInstance();
        assertNotNull(tts);
        assertEquals("근처 GS칼텍스가 가장 가깝고 쌉니다.",
                Shadows.shadowOf(tts).getLastSpokenText());
    }

    @Test
    public void paidModeTriesGoogleSearchAndFallsBackToPlainOn429() throws Exception {
        Prefs.setApiKey(app, "base-key");
        ApiModePrefs.setPaidApiKey(app, "paid-key");
        ApiModePrefs.setMode(app, ApiModePrefs.MODE_PAID);
        grantLocation();
        setLastKnown(37.5665, 126.9780, 12f, 1000L);
        JSONObject violation = new JSONObject()
                .put("quotaMetric", "generativelanguage.googleapis.com/grounding_with_google_search_requests")
                .put("quotaValue", "0");
        String quota = new JSONObject().put("error", new JSONObject()
                .put("code", 429)
                .put("message", "Quota exceeded for google_search_requests")
                .put("details", new JSONArray().put(new JSONObject()
                        .put("violations", new JSONArray().put(violation))))).toString();
        FakeTransport transport = new FakeTransport()
                .reply(429, quota)
                .reply(200, successBody("유료 모드 일반 답변", false));
        NearbyActivity.transportOverride = transport;

        nearbyController = Robolectric.buildActivity(NearbyActivity.class).setup();
        idleMain();
        NearbyActivity activity = nearbyController.get();
        ((EditText) activity.findViewById(R.id.nearbyQuestionInput)).setText("주변 주유소");
        activity.findViewById(R.id.nearbyAskButton).performClick();

        assertEquals("유료 모드 일반 답변",
                ((TextView) activity.findViewById(R.id.nearbyAnswerText)).getText().toString());
        assertEquals(2, transport.urls.size());
        // 다른 모델로 넘어가지 않고 같은 모델에 도구 없이 다시 시도한다.
        assertEquals(transport.urls.get(0), transport.urls.get(1));
        assertTrue(transport.urls.get(0).contains("/models/gemini-2.5-pro:generateContent?key=paid-key"));
        assertTrue(transport.bodies.get(0).contains("google_search"));
        assertFalse(transport.bodies.get(1).contains("google_search"));
    }

    @Test
    public void paidModeShowsGroundedStatusWhenSearchToolResultHasGrounding() throws Exception {
        ApiModePrefs.setMode(app, ApiModePrefs.MODE_PAID);
        grantLocation();
        setLastKnown(37.5665, 126.9780, 12f, 1000L);
        FakeTransport transport = new FakeTransport()
                .reply(200, successBody("근처 GS칼텍스가 가장 가깝고 쌉니다.", true));
        NearbyActivity.transportOverride = transport;

        nearbyController = Robolectric.buildActivity(NearbyActivity.class).setup();
        idleMain();
        NearbyActivity activity = nearbyController.get();
        ((EditText) activity.findViewById(R.id.nearbyQuestionInput)).setText("주변 주유소");
        activity.findViewById(R.id.nearbyAskButton).performClick();

        assertEquals(app.getString(R.string.nearby_status_answer_grounded),
                ((TextView) activity.findViewById(R.id.nearbyStatusText)).getText().toString());
        assertTrue(transport.bodies.get(0).contains("google_search"));
    }

    @Test
    public void quickChipFillsQuestionAndAsks() throws Exception {
        grantLocation();
        setLastKnown(37.5665, 126.9780, 12f, 1000L);
        FakeTransport transport = new FakeTransport()
                .reply(200, successBody("가까운 편의점은 CU입니다.", false));
        NearbyActivity.transportOverride = transport;

        nearbyController = Robolectric.buildActivity(NearbyActivity.class).setup();
        idleMain();
        NearbyActivity activity = nearbyController.get();

        View chip = activity.findViewById(R.id.nearbyChip2);
        assertEquals(app.getString(R.string.nearby_chip_store), ((Button) chip).getText().toString());
        chip.performClick();

        assertEquals("근처 편의점",
                ((EditText) activity.findViewById(R.id.nearbyQuestionInput)).getText().toString());
        assertEquals("가까운 편의점은 CU입니다.",
                ((TextView) activity.findViewById(R.id.nearbyAnswerText)).getText().toString());
        assertEquals(app.getString(R.string.nearby_status_answer),
                ((TextView) activity.findViewById(R.id.nearbyStatusText)).getText().toString());
        assertTrue(transport.bodies.get(0).contains("근처 편의점"));
        // 도구를 쓴 요청이지만 groundingMetadata 가 없으면 검색 반영 표시는 붙지 않는다.
        assertEquals(1, transport.urls.size());
    }

    @Test
    public void paidModeUsesPaidKeyAndProModel() throws Exception {
        Prefs.setApiKey(app, "base-key");
        ApiModePrefs.setPaidApiKey(app, "paid-key");
        ApiModePrefs.setMode(app, ApiModePrefs.MODE_PAID);
        grantLocation();
        setLastKnown(37.5665, 126.9780, 12f, 1000L);
        FakeTransport transport = new FakeTransport()
                .reply(200, successBody("유료 모드 답변", false));
        NearbyActivity.transportOverride = transport;

        nearbyController = Robolectric.buildActivity(NearbyActivity.class).setup();
        idleMain();
        NearbyActivity activity = nearbyController.get();
        ((EditText) activity.findViewById(R.id.nearbyQuestionInput)).setText("주변 주유소");
        activity.findViewById(R.id.nearbyAskButton).performClick();

        assertTrue(transport.urls.get(0).contains("/models/gemini-2.5-pro:generateContent?key=paid-key"));
        assertTrue(transport.bodies.get(0).contains("google_search"));
        assertEquals("유료 모드 답변",
                ((TextView) activity.findViewById(R.id.nearbyAnswerText)).getText().toString());
    }

    @Test
    public void freeModeUsesFreeKeyWhenPresent() throws Exception {
        Prefs.setApiKey(app, "base-key");
        ApiModePrefs.setFreeApiKey(app, "free-key");
        ApiModePrefs.setMode(app, ApiModePrefs.MODE_FREE);
        grantLocation();
        setLastKnown(37.5665, 126.9780, 12f, 1000L);
        FakeTransport transport = new FakeTransport()
                .reply(200, successBody("무료 모드 답변", false));
        NearbyActivity.transportOverride = transport;

        nearbyController = Robolectric.buildActivity(NearbyActivity.class).setup();
        idleMain();
        NearbyActivity activity = nearbyController.get();
        ((EditText) activity.findViewById(R.id.nearbyQuestionInput)).setText("주변 주유소");
        activity.findViewById(R.id.nearbyAskButton).performClick();

        assertTrue(transport.urls.get(0).contains("/models/gemini-3.5-flash-lite:generateContent?key=free-key"));
        assertFalse(transport.bodies.get(0).contains("google_search"));
    }

    @Test
    public void askShowsErrorWhenAllModelsFail() throws Exception {
        grantLocation();
        setLastKnown(37.5665, 126.9780, 12f, 1000L);
        FakeTransport transport = new FakeTransport();
        for (int i = 0; i < NearbyGuideClient.FALLBACK_MODELS.length; i++) {
            transport.reply(503, "{\"error\":{\"message\":\"busy\"}}");
        }
        NearbyActivity.transportOverride = transport;

        nearbyController = Robolectric.buildActivity(NearbyActivity.class).setup();
        idleMain();
        NearbyActivity activity = nearbyController.get();
        ((EditText) activity.findViewById(R.id.nearbyQuestionInput)).setText("주변 주유소");
        activity.findViewById(R.id.nearbyAskButton).performClick();

        String status = ((TextView) activity.findViewById(R.id.nearbyStatusText)).getText().toString();
        assertTrue(status, status.startsWith("⚠️"));
        assertTrue(status, status.contains("응답하지 못했습니다"));
        assertEquals(app.getString(R.string.nearby_answer_empty),
                ((TextView) activity.findViewById(R.id.nearbyAnswerText)).getText().toString());
        assertTrue(activity.findViewById(R.id.nearbyAskButton).isEnabled());
    }

    @Test
    public void askWithoutApiKeyShowsMessageAndSkipsTransport() {
        Prefs.setApiKey(app, "");
        grantLocation();
        setLastKnown(37.5665, 126.9780, 12f, 1000L);
        FakeTransport transport = new FakeTransport();
        NearbyActivity.transportOverride = transport;

        nearbyController = Robolectric.buildActivity(NearbyActivity.class).setup();
        idleMain();
        NearbyActivity activity = nearbyController.get();
        ((EditText) activity.findViewById(R.id.nearbyQuestionInput)).setText("주변 주유소");
        activity.findViewById(R.id.nearbyAskButton).performClick();

        String status = ((TextView) activity.findViewById(R.id.nearbyStatusText)).getText().toString();
        assertTrue(status, status.contains("API 키가 없습니다"));
        assertTrue(transport.urls.isEmpty());
    }

    @Test
    public void emptyQuestionIsRejected() {
        grantLocation();
        setLastKnown(37.5665, 126.9780, 12f, 1000L);
        FakeTransport transport = new FakeTransport();
        NearbyActivity.transportOverride = transport;

        nearbyController = Robolectric.buildActivity(NearbyActivity.class).setup();
        NearbyActivity activity = nearbyController.get();
        activity.findViewById(R.id.nearbyAskButton).performClick();
        assertTrue(transport.urls.isEmpty());
    }

    // ---- 음성 입력 ----

    @Test
    public void voiceButtonLaunchesKoreanSpeechRecognizerAndAsksResult() throws Exception {
        grantLocation();
        setLastKnown(37.5665, 126.9780, 12f, 1000L);
        FakeTransport transport = new FakeTransport()
                .reply(200, successBody("근처 편의점은 세븐일레븐입니다.", false));
        NearbyActivity.transportOverride = transport;

        nearbyController = Robolectric.buildActivity(NearbyActivity.class).setup();
        idleMain();
        NearbyActivity activity = nearbyController.get();
        activity.findViewById(R.id.nearbyVoiceButton).performClick();

        ShadowActivity.IntentForResult started =
                Shadows.shadowOf(activity).getNextStartedActivityForResult();
        assertNotNull(started);
        assertEquals(RecognizerIntent.ACTION_RECOGNIZE_SPEECH, started.intent.getAction());
        assertEquals("ko-KR", started.intent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE));
        assertEquals(RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
                started.intent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL));

        Intent result = new Intent();
        ArrayList<String> texts = new ArrayList<>();
        texts.add("주변 편의점");
        result.putStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS, texts);
        Shadows.shadowOf(activity).receiveResult(started.intent, Activity.RESULT_OK, result);

        assertEquals("주변 편의점",
                ((EditText) activity.findViewById(R.id.nearbyQuestionInput)).getText().toString());
        assertEquals("근처 편의점은 세븐일레븐입니다.",
                ((TextView) activity.findViewById(R.id.nearbyAnswerText)).getText().toString());
        assertTrue(transport.bodies.get(0).contains("주변 편의점"));
    }

    // ---- 지도 앱 열기 ----

    @Test
    public void mapButtonOpensGeoSearchForLastQuestion() throws Exception {
        grantLocation();
        setLastKnown(37.5665, 126.9780, 12f, 1000L);
        FakeTransport transport = new FakeTransport()
                .reply(200, successBody("여기서 강남역까지는 지하철 2호선이 빠릅니다.", false));
        NearbyActivity.transportOverride = transport;

        nearbyController = Robolectric.buildActivity(NearbyActivity.class).setup();
        idleMain();
        NearbyActivity activity = nearbyController.get();
        ((EditText) activity.findViewById(R.id.nearbyQuestionInput)).setText("여기서 강남역 가는 길");
        activity.findViewById(R.id.nearbyAskButton).performClick();
        drainStartedActivities();

        activity.findViewById(R.id.nearbyMapButton).performClick();
        Intent map = shadowApp.getNextStartedActivity();
        assertNotNull(map);
        assertEquals(Intent.ACTION_VIEW, map.getAction());
        Uri uri = map.getData();
        assertNotNull(uri);
        assertEquals("geo", uri.getScheme());
        String decoded = Uri.decode(uri.toString());
        assertTrue(decoded, decoded.contains("37.566500,126.978000"));
        assertTrue(decoded, decoded.contains("여기서 강남역 가는 길"));
    }

    @Test
    public void mapButtonWithoutQuestionDoesNothing() {
        grantLocation();
        setLastKnown(37.5665, 126.9780, 12f, 1000L);
        nearbyController = Robolectric.buildActivity(NearbyActivity.class).setup();
        drainStartedActivities();
        nearbyController.get().findViewById(R.id.nearbyMapButton).performClick();
        assertNull(shadowApp.getNextStartedActivity());
    }

    @Test
    public void speakableStripsMarkdownMarks() {
        assertEquals("편의점은 앞에 있습니다.", NearbyActivity.speakable("**편의점**은 `앞에` 있습니다."));
        assertEquals("", NearbyActivity.speakable(null));
    }

    // ---- 매니페스트 ----

    @Test
    public void manifestDeclaresNearbyActivityAndLocationPermissions() throws Exception {
        android.content.pm.ActivityInfo info = app.getPackageManager()
                .getActivityInfo(new ComponentName(app, NearbyActivity.class), 0);
        assertNotNull(info);
        assertFalse(info.exported);

        File manifest = new File("src/main/AndroidManifest.xml");
        if (!manifest.exists()) {
            manifest = new File("app/src/main/AndroidManifest.xml");
        }
        assertTrue(manifest.exists());
        String xml = new String(java.nio.file.Files.readAllBytes(manifest.toPath()),
                StandardCharsets.UTF_8);
        assertTrue(xml.contains("NearbyActivity"));
        assertTrue(xml.contains("android.permission.ACCESS_FINE_LOCATION"));
        assertTrue(xml.contains("android.permission.ACCESS_COARSE_LOCATION"));
        // Android 13 이상에서도 위치를 쓰도록 maxSdkVersion 상한이 없어야 한다.
        assertFalse(xml.matches("(?s).*ACCESS_FINE_LOCATION\"\\s+android:maxSdkVersion.*"));
        assertFalse(xml.matches("(?s).*ACCESS_COARSE_LOCATION\"\\s+android:maxSdkVersion.*"));
    }
}
