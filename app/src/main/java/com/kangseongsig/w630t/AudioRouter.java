package com.kangseongsig.w630t;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 안드로이드의 블루투스 통화(HFP) 경로로 오디오를 안경에 보낸다.
 * 대상 안경은 블루투스 클래식으로 페어링되어 있어야 하고(GlassesBle.startClassicPairing),
 * 이 클래스는 그 연결에 마이크와 스피커를 묶는다.
 *
 * 0.7.2 — 안경이 없거나 안경이 아닌 블루투스 기기(이어폰 Galaxy Buds·스마트워치 등)만
 * 연결되어 있으면 절대 그 기기로 통화 오디오(SCO)를 넘기지 않고 **폰 경로(일반 모드)** 로 대화한다.
 * 폰 경로에서는 MODE_IN_COMMUNICATION·SCO 를 잡지 않는다(삼성 폰에서 마이크가 무음이 되거나
 * 이어폰으로 소리가 빼앗기던 원인 제거).
 *
 * 0.7.6 — 폰 경로에서도 블루투스 **이어폰**이 연결돼 있으면 일반 대화 소리는 그 이어폰으로
 * 들린다(안경 → 이어폰 → 폰 스피커 순). 안경으로 잡지 않고 SCO 도 잡지 않으므로 마이크는
 * 그대로 폰 내장 마이크를 쓰고, 소리만 연결된 A2DP/BLE 이어폰 출력으로 간다.
 *
 * 0.7.8 — 대화 도중 블루투스 장치가 붙거나 끊기면 상태 문구를 바로 다시 알린다.
 * AudioDeviceCallback 을 start() 에서 등록하고 stop() 에서 해제한다. 안경 경로인데 안경 통화
 * 연결(SCO)이 사라지면 폰 경로로 자동 전환하고, “안경으로 대화하기” 설정이 켜져 있는데
 * 대화 중 안경이 새로 붙으면 안경 경로로 바꾼다. 그 밖에는 “지금: 블루투스 이어폰으로…” /
 * “폰 스피커…” 문구를 지금 연결에 맞게 다시 보낸다.
 */
public class AudioRouter {

    private static final String TAG = "AudioRouter";

    public interface Callback {
        void onRouted(String description);
    }

    /**
     * 0.7.8 — 대화 도중 블루투스 연결/해제로 안경 경로가 켜지거나 꺼졌을 때.
     * LiveSessionService 가 AudioEngine 의 출력 정책을 바로 맞추는 데 쓴다.
     */
    public interface RouteModeListener {
        void onRouteModeChanged(boolean routedToGlasses);
    }

    private final Context context;
    private final AudioManager audioManager;
    private Callback callback;
    private RouteModeListener routeModeListener;
    private boolean routedToGlasses = false;
    private boolean forceSpeaker = false;
    /** 0.7.8 — “안경으로 대화하기”로 시작했는지(대화 중 안경이 새로 붙으면 안경으로). */
    private boolean preferGlassesRequested = false;
    /** 0.7.8 — 저장된 안경 주소. */
    private String preferredAddress = "";
    /** 0.7.8 — 이 라우터가 대화에 붙어 있는지(start 후 stop 전). */
    private boolean active = false;
    /** 0.7.8 — 마지막으로 폰 경로에 넘긴 안내 문구(장치 변화 때 다시 계산). */
    private String lastPhoneDescription = "폰 스피커/마이크로 대화합니다";
    /** 0.7.8 — 마지막으로 화면에 알린 상태 문구(같은 문구 반복 방지). */
    private String lastNotified = "";
    /** 0.7.8 — 오디오 장치 연결/해제를 받는 콜백. */
    private AudioDeviceCallback deviceCallback;

    /**
     * 0.7.1 — 이 앱이 오디오 모드(MODE_IN_COMMUNICATION 등)/SCO 를 잡아 두었는지.
     * 호출어 대기나 완전 종료 때 "우리가 남긴 것만" 되돌리기 위해 둔다
     * (다른 앱의 통화 중에 오디오 모드를 건드려 통화를 끊지 않게).
     */
    private static volatile boolean audioModeOwned = false;

    /**
     * 0.8.5 — 단위 테스트용: 연결된 통화(HFP) 기기 목록. null 이면 실제 BluetoothManager 에서 읽는다.
     * (Robolectric 은 HFP 연결 기기를 흉내 내지 못해 테스트에서만 바꿔 끼운다.)
     */
    static volatile List<BluetoothDevice> headsetDevicesForTest = null;

    /** 우리 앱이 지금 오디오 상태를 잡고 있는지(테스트·로그용). */
    public static boolean ownsAudioMode() {
        return audioModeOwned;
    }

    private static void markAudioModeOwned() {
        audioModeOwned = true;
    }

    /**
     * 우리 앱이 잡아 둔 통화 모드·SCO 를 되돌린다. 진짜 전화(수신/발신/벨) 중이면 건드리지 않는다.
     * 호출어 대기를 켜기 전에 부른다 — 대기 중에는 통화 모드도 SCO 도 잡지 않는다.
     */
    public static void resetOwnedAudioMode(Context context) {
        if (!audioModeOwned) {
            return;
        }
        AudioManager manager = audioManagerOf(context);
        if (manager == null) {
            audioModeOwned = false;
            return;
        }
        try {
            int mode = manager.getMode();
            if (mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_RINGTONE) {
                // 통화 중이면 통화 오디오를 그대로 둔다. 통화가 끝나면 다음에 되돌린다.
                Log.i(TAG, "resetOwnedAudioMode skipped: call in progress");
                return;
            }
        } catch (Exception ignored) {
        }
        applyReset(manager);
    }

    /** [🛑 앱 완전 종료] — 전화 중이어도 이 앱이 잡은 오디오 상태를 모두 원래대로 돌린다. */
    public static void forceReset(Context context) {
        AudioManager manager = audioManagerOf(context);
        if (manager == null) {
            audioModeOwned = false;
            return;
        }
        applyReset(manager);
    }

    private static AudioManager audioManagerOf(Context context) {
        if (context == null) {
            return null;
        }
        try {
            return (AudioManager) context.getApplicationContext()
                    .getSystemService(Context.AUDIO_SERVICE);
        } catch (Exception e) {
            return null;
        }
    }

    private static void applyReset(AudioManager manager) {
        try {
            manager.setSpeakerphoneOn(false);
        } catch (Exception ignored) {
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                manager.clearCommunicationDevice();
            } else {
                manager.stopBluetoothSco();
                manager.setBluetoothScoOn(false);
            }
        } catch (Exception ignored) {
        }
        try {
            manager.setMode(AudioManager.MODE_NORMAL);
        } catch (Exception ignored) {
        }
        audioModeOwned = false;
    }

    public AudioRouter(Context context) {
        this.context = context.getApplicationContext();
        this.audioManager = (AudioManager) this.context.getSystemService(Context.AUDIO_SERVICE);
    }

    /**
     * 경로를 정하고 바로 오디오 모드·기기에 적용한다(0.7.2 — 동기 처리).
     * 대화 마이크({@link AudioEngine})를 열기 **전에** 불러야 마이크 소스와 오디오 모드가
     * 서로 어긋나지 않는다(예전에는 통화 모드가 아닌데 VOICE_COMMUNICATION 마이크를 열어
     * 삼성 폰에서 무음이 됐다).
     */
    public void start(boolean preferGlasses, String preferredAddress, Callback callback) {
        this.callback = callback;
        this.forceSpeaker = false;
        this.routedToGlasses = false;
        this.preferGlassesRequested = preferGlasses;
        this.preferredAddress = preferredAddress == null ? "" : preferredAddress.trim();
        this.active = true;
        this.lastNotified = "";
        if (!preferGlasses) {
            routeToPhone("폰 스피커/마이크로 대화합니다");
        } else {
            routeByPreference();
        }
        // 0.7.8 — 대화 중에 블루투스 이어폰·안경이 붙거나 끊기는 것을 실시간으로 감지한다.
        registerDeviceCallback();
    }

    /** 0.7.8 — 설정대로 안경(HFP)이 연결돼 있으면 안경으로, 아니면 폰 경로로. */
    private void routeByPreference() {
        BluetoothManager manager =
                (BluetoothManager) context.getSystemService(Context.BLUETOOTH_SERVICE);
        BluetoothAdapter adapter = manager != null ? manager.getAdapter() : null;
        if (adapter == null || !adapter.isEnabled()) {
            routeToPhone("블루투스가 꺼져 있어 폰 스피커/마이크로 대화합니다");
            return;
        }
        BluetoothDevice device = pickGlassesDevice(manager, preferredAddress);
        if (device == null) {
            // 연결된 통화 기기가 없거나, 이어폰(Buds)·스마트워치뿐이면 폰으로 대화한다.
            routeToPhone("연결된 안경이 없어 폰 스피커/마이크로 대화합니다");
            return;
        }
        routeToGlasses(device);
    }

    /** 0.7.8 — 대화 중 장치 변화로 안경 경로가 켜지거나 꺼졌음을 알려 줄 리스너. */
    public void setRouteModeListener(RouteModeListener listener) {
        this.routeModeListener = listener;
    }

    /** 0.7.8 — 오디오 장치 콜백 등록. 등록 직후 현재 장치 목록으로 한 번 불린다. */
    private void registerDeviceCallback() {
        unregisterDeviceCallback();
        try {
            deviceCallback = new AudioDeviceCallback() {
                @Override
                public void onAudioDevicesAdded(AudioDeviceInfo[] addedDevices) {
                    onAudioDevicesChanged();
                }

                @Override
                public void onAudioDevicesRemoved(AudioDeviceInfo[] removedDevices) {
                    onAudioDevicesChanged();
                }
            };
            audioManager.registerAudioDeviceCallback(deviceCallback,
                    new Handler(Looper.getMainLooper()));
        } catch (Exception e) {
            Log.w(TAG, "registerAudioDeviceCallback failed", e);
            deviceCallback = null;
        }
    }

    private void unregisterDeviceCallback() {
        AudioDeviceCallback callback = deviceCallback;
        deviceCallback = null;
        if (callback == null) {
            return;
        }
        try {
            audioManager.unregisterAudioDeviceCallback(callback);
        } catch (Exception e) {
            Log.w(TAG, "unregisterAudioDeviceCallback failed", e);
        }
    }

    /**
     * 0.7.8 — 대화 도중 오디오 장치(블루투스 이어폰·안경)가 붙거나 끊겼을 때.
     * <ul>
     *   <li>안경 경로인데 안경 통화 연결(SCO)이 사라졌으면 → 폰 경로로 자동 전환</li>
     *   <li>폰 경로인데 “안경으로 대화하기”가 켜져 있고 안경이 새로 붙었으면 → 안경으로 전환</li>
     *   <li>그 밖에는 상태 문구를 지금 연결에 맞게 다시 알린다(“지금: 블루투스 이어폰…” / “폰 스피커…”)</li>
     * </ul>
     */
    void onAudioDevicesChanged() {
        if (!active) {
            return;
        }
        if (routedToGlasses) {
            if (!forceSpeaker && !hasGlassesSco()) {
                routeToPhone("안경 연결이 끊어져 폰 스피커/마이크로 대화합니다");
                notifyRouteModeChanged();
            }
            return;
        }
        if (preferGlassesRequested && !forceSpeaker) {
            BluetoothManager manager =
                    (BluetoothManager) context.getSystemService(Context.BLUETOOTH_SERVICE);
            BluetoothAdapter adapter = manager != null ? manager.getAdapter() : null;
            if (adapter != null && adapter.isEnabled()) {
                BluetoothDevice device = pickGlassesDevice(manager, preferredAddress);
                if (device != null && canRouteToGlassesNow()) {
                    routeToGlasses(device);
                    if (routedToGlasses) {
                        notifyRouteModeChanged();
                        return;
                    }
                }
            }
        }
        notifyIfChanged(phoneRouteMessage(lastPhoneDescription));
    }

    /** 안드로이드 12+ 는 통화용(SCO) 기기 목록으로, 그 아래는 SCO 상태로 안경 연결을 확인한다. */
    private boolean hasGlassesSco() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return findScoDevice() != null;
        }
        try {
            return audioManager.isBluetoothScoOn();
        } catch (Exception e) {
            return false;
        }
    }

    private boolean canRouteToGlassesNow() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return findScoDevice() != null;
        }
        return true;
    }

    private void notifyRouteModeChanged() {
        RouteModeListener listener = routeModeListener;
        if (listener == null) {
            return;
        }
        try {
            listener.onRouteModeChanged(routedToGlasses);
        } catch (Exception e) {
            Log.w(TAG, "routeModeListener failed", e);
        }
    }

    /** 0.7.8 — 지금 연결 상태를 화면에 알릴 문구. */
    public String currentRouteDescription() {
        if (routedToGlasses) {
            return lastNotified;
        }
        return phoneRouteMessage(lastPhoneDescription);
    }

    private void notifyIfChanged(String description) {
        if (description == null || description.equals(lastNotified)) {
            return;
        }
        notify(description);
    }

    /**
     * 실제로 연결된 HFP(통화) 기기 중 **안경만** 고른다.
     * 예전에는 연결된 기기가 하나뿐이면 이름을 보지 않고 그 기기를 골라
     * Galaxy Buds3 Pro 같은 이어폰이 "안경"으로 잡혔다.
     */
    @SuppressLint("MissingPermission")
    private BluetoothDevice pickGlassesDevice(BluetoothManager manager, String preferredAddress) {
        // 1.1.0 — 일반 블루투스 오디오 안경(금테·아이웨어·Ear Dance 등) 자동 인식 설정.
        return pickGlassesDevice(manager, preferredAddress, headsetDevicesForTest,
                Prefs.audioGlassesEnabled(context), Prefs.audioGlassesForce(context));
    }

    /**
     * 0.8.5 — [provided] 가 있으면 그 목록에서, 없으면 BluetoothManager 의 연결된 HFP(통화)
     * 기기에서 안경을 고른다. 테스트에서 [provided] 로 연결 상태를 흉내 낼 수 있다.
     */
    @SuppressLint("MissingPermission")
    static BluetoothDevice pickGlassesDevice(BluetoothManager manager, String preferredAddress,
                                             List<BluetoothDevice> provided) {
        return pickGlassesDevice(manager, preferredAddress, provided, false, false);
    }

    /**
     * 1.1.0 — 저장된 안경 주소 → HeyCyan 계열 안경 → (허용하면) 일반 블루투스 오디오 안경
     * (금테 F18/GS-01, Ear Dance, 화웨이 아이웨어 등) → (강제하면) 연결된 아무 HFP 기기 순으로 고른다.
     */
    @SuppressLint("MissingPermission")
    static BluetoothDevice pickGlassesDevice(BluetoothManager manager, String preferredAddress,
                                             List<BluetoothDevice> provided,
                                             boolean allowAudioGlasses, boolean forceAny) {
        if (provided == null && manager == null) {
            return null;
        }
        List<BluetoothDevice> devices;
        if (provided != null) {
            devices = provided;
        } else {
            try {
                devices = manager.getConnectedDevices(BluetoothProfile.HEADSET);
            } catch (SecurityException e) {
                Log.w(TAG, "getConnectedDevices denied", e);
                return null;
            } catch (Exception e) {
                Log.w(TAG, "getConnectedDevices failed", e);
                return null;
            }
        }
        if (devices == null || devices.isEmpty()) {
            return null;
        }
        String preferred = preferredAddress == null ? "" : preferredAddress.trim();
        // 저장된 안경 주소를 먼저, 그 다음 HeyCyan 계열 안경 이름을 찾는다.
        for (BluetoothDevice device : devices) {
            String address = safeAddress(device);
            if (!preferred.isEmpty() && preferred.equalsIgnoreCase(address)) {
                return device;
            }
        }
        for (BluetoothDevice device : devices) {
            if (isGlassesDevice(safeName(device), safeAddress(device), preferred)) {
                return device;
            }
        }
        // 1.1.0 — 일반 블루투스 오디오 안경(이름 자동 인식).
        if (allowAudioGlasses) {
            for (BluetoothDevice device : devices) {
                if (MicDiagnostics.isAudioGlassesName(safeName(device))) {
                    return device;
                }
            }
        }
        // 1.1.0 — 이름을 몰라도 사용자가 '연결된 블루투스 기기를 안경처럼'을 켰으면 첫 기기를 쓴다.
        if (forceAny) {
            return devices.get(0);
        }
        return null;
    }

    /**
     * 연결된 블루투스 통화 기기가 "안경"인지 판단한다.
     * HeyCyan 계열 안경 이름이거나, 우리 앱에서 안경으로 등록해 저장한 주소일 때만 참이다.
     * 이어폰·스마트워치·헤드셋은 연결된 기기가 하나뿐이어도 거짓이다(오디오를 뺏지 않게).
     */
    static boolean isGlassesDevice(String name, String address, String preferredAddress) {
        if (name != null && GlassesBle.looksLikeGlasses(name)) {
            return true;
        }
        if (preferredAddress == null || preferredAddress.trim().isEmpty()) {
            return false;
        }
        return address != null && preferredAddress.trim().equalsIgnoreCase(address.trim());
    }

    @SuppressLint("MissingPermission")
    private void routeToGlasses(BluetoothDevice device) {
        String name = safeName(device);
        String label = (name == null || name.isEmpty()) ? "블루투스 기기" : name;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                AudioDeviceInfo sco = findScoDevice();
                if (sco == null) {
                    // HFP 연결은 보이지만 실제 통화(SCO) 출력 기기가 없으면 폰으로 간다.
                    routeToPhone("안경 통화 연결(SCO)을 찾지 못해 폰 스피커/마이크로 대화합니다");
                    return;
                }
                audioManager.setMode(AudioManager.MODE_IN_COMMUNICATION);
                markAudioModeOwned();
                audioManager.setSpeakerphoneOn(false);
                boolean accepted = audioManager.setCommunicationDevice(sco);
                if (!accepted) {
                    routeToPhone("안경 통화 연결에 실패해 폰 스피커/마이크로 대화합니다");
                    return;
                }
                routedToGlasses = true;
                if (forceSpeaker) {
                    routeCommunicationToSpeaker();
                    return;
                }
                notify("안경으로 대화합니다: " + label);
            } else {
                audioManager.setMode(AudioManager.MODE_IN_COMMUNICATION);
                markAudioModeOwned();
                audioManager.setSpeakerphoneOn(false);
                audioManager.startBluetoothSco();
                audioManager.setBluetoothScoOn(true);
                routedToGlasses = true;
                notify("안경으로 대화합니다: " + label);
            }
        } catch (SecurityException e) {
            Log.w(TAG, "route failed", e);
            routeToPhone("블루투스 권한이 없어 폰 스피커/마이크로 대화합니다");
        } catch (Exception e) {
            Log.w(TAG, "route failed", e);
            routeToPhone("안경 오디오 연결에 실패해 폰 스피커/마이크로 대화합니다");
        }
    }

    /** 안드로이드 12+ 에서 통화용으로 쓸 수 있는 블루투스 SCO 출력 기기를 찾는다. */
    private AudioDeviceInfo findScoDevice() {
        return findScoDevice(audioManager);
    }

    /** 0.8.5 — 정적 버전. TtsReader 가 임시 라우팅 전에 안경 연결을 확인할 때도 쓴다. */
    static AudioDeviceInfo findScoDevice(AudioManager manager) {
        if (manager == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return null;
        }
        try {
            for (AudioDeviceInfo info : manager.getAvailableCommunicationDevices()) {
                if (info.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
                    return info;
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "getAvailableCommunicationDevices failed", e);
        }
        return null;
    }

    /**
     * 0.8.5 — 지금 AI 안경(저장된 주소 또는 HeyCyan 계열 이름의 HFP 기기)이 연결돼 있는지.
     * 안드로이드 12+ 에서는 통화(SCO) 출력 기기까지 있어야 실제로 소리가 안경으로 가므로 그것도 본다.
     * Live 대화가 꺼진(대기 중) 상태에서 TTS 답장을 안경으로 보낼지 결정할 때 쓴다.
     */
    @SuppressLint("MissingPermission")
    public static boolean hasConnectedGlasses(Context context, String preferredAddress) {
        if (context == null) {
            return false;
        }
        try {
            Context app = context.getApplicationContext();
            BluetoothManager manager =
                    (BluetoothManager) app.getSystemService(Context.BLUETOOTH_SERVICE);
            BluetoothAdapter adapter = manager != null ? manager.getAdapter() : null;
            if (adapter == null || !adapter.isEnabled()) {
                return false;
            }
            if (pickGlassesDevice(manager, preferredAddress, headsetDevicesForTest) == null) {
                return false;
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                AudioManager am = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
                return findScoDevice(am) != null;
            }
            return true;
        } catch (Exception e) {
            Log.w(TAG, "hasConnectedGlasses failed", e);
            return false;
        }
    }

    /**
     * 폰 경로로 대화한다(0.7.2).
     * 통화 모드(MODE_IN_COMMUNICATION)도 SCO 도 잡지 않고 **MODE_NORMAL** 로 둔다.
     * 블루투스 이어폰(Buds 등)은 통화 기기로 잡지 않지만, 0.7.6 부터는 일반 대화 소리가
     * 그 이어폰(미디어 출력)으로 들릴 수 있다 — 상태 카드에 그 사실을 적는다.
     */
    private void routeToPhone(String description) {
        routedToGlasses = false;
        lastPhoneDescription = description;
        try {
            int mode = audioManager.getMode();
            if (mode != AudioManager.MODE_IN_CALL && mode != AudioManager.MODE_RINGTONE) {
                audioManager.setMode(AudioManager.MODE_NORMAL);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    audioManager.clearCommunicationDevice();
                } else {
                    audioManager.stopBluetoothSco();
                    audioManager.setBluetoothScoOn(false);
                }
                audioManager.setSpeakerphoneOn(false);
                markAudioModeOwned();
            }
        } catch (Exception e) {
            Log.w(TAG, "routeToPhone failed", e);
        }
        notify(phoneRouteMessage(description));
    }

    /**
     * 0.7.6 — 폰 경로 안내 문구. 블루투스 이어폰이 연결돼 있으면 그 이어폰으로 들린다고 적는다.
     * 이어폰이 없을 때만 기존 문구(폰 스피커/마이크)를 그대로 쓴다.
     */
    private String phoneRouteMessage(String description) {
        String label = bluetoothOutputLabel(context);
        if (label == null) {
            return description;
        }
        if ("블루투스 이어폰".equals(label)) {
            return "지금: 블루투스 이어폰으로 대화합니다";
        }
        return "지금: " + label + "(블루투스 이어폰)으로 대화합니다";
    }

    /**
     * 0.7.6 — 연결된 블루투스 오디오 출력(이어폰·헤드셋·스피커) 중 소리를 보낼 기기 하나를 고른다.
     * A2DP 를 가장 우선하고, LE 오디오(BLE_HEADSET/BLE_SPEAKER)·SCO·BLE 방송 순으로 본다.
     * 없으면 null(폰 스피커). 블루투스 통화(SCO) 연결만으로 안경을 고르는 것과는 별개다.
     */
    public static AudioDeviceInfo findBluetoothOutputDevice(Context context) {
        if (context == null) {
            return null;
        }
        try {
            AudioManager manager = (AudioManager) context.getApplicationContext()
                    .getSystemService(Context.AUDIO_SERVICE);
            if (manager == null) {
                return null;
            }
            AudioDeviceInfo best = null;
            for (AudioDeviceInfo info : manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
                int type = info.getType();
                if (!isBluetoothAudioOutputType(type)) {
                    continue;
                }
                if (best == null || bluetoothOutputRank(type) < bluetoothOutputRank(best.getType())) {
                    best = info;
                }
            }
            return best;
        } catch (Exception e) {
            Log.w(TAG, "findBluetoothOutputDevice failed", e);
            return null;
        }
    }

    /** 블루투스 오디오 출력으로 쓸 수 있는 장치 종류인지(0.7.6). */
    public static boolean isBluetoothAudioOutputType(int type) {
        if (type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
            return true;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                && (type == AudioDeviceInfo.TYPE_BLE_HEADSET
                || type == AudioDeviceInfo.TYPE_BLE_SPEAKER)) {
            return true;
        }
        return Build.VERSION.SDK_INT >= 33 && type == AudioDeviceInfo.TYPE_BLE_BROADCAST;
    }

    /** 같은 블루투스 출력이 여러 개 보일 때 고르는 우선순위(작을수록 먼저). */
    static int bluetoothOutputRank(int type) {
        if (type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP) {
            return 0;
        }
        if (type == AudioDeviceInfo.TYPE_BLE_HEADSET) {
            return 1;
        }
        if (type == AudioDeviceInfo.TYPE_BLE_SPEAKER) {
            return 2;
        }
        if (type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
            return 3;
        }
        if (type == AudioDeviceInfo.TYPE_BLE_BROADCAST) {
            return 4;
        }
        return 9;
    }

    /**
     * 0.7.6 — 연결된 블루투스 오디오 출력의 이름. 없으면 null.
     * 상태 카드에 "지금: <이름>(블루투스 이어폰)으로 대화합니다"처럼 보여 줄 때 쓴다.
     */
    public static String bluetoothOutputLabel(Context context) {
        AudioDeviceInfo info = findBluetoothOutputDevice(context);
        if (info == null) {
            return null;
        }
        String name = "";
        try {
            CharSequence product = info.getProductName();
            if (product != null) {
                name = product.toString().trim();
            }
        } catch (Exception ignored) {
        }
        return name.isEmpty() ? "블루투스 이어폰" : name;
    }

    public boolean isRoutedToGlasses() {
        return routedToGlasses;
    }

    public boolean hasGlasses() {
        return routedToGlasses;
    }

    /**
     * 통역에서 "폰 스피커로 강제"를 켜면 통화 출력 기기를 폰의 스피커로 바꾼다.
     * 안경(HFP) 연결 자체는 그대로 두고 통화 출력 기기만 바꾸므로, 끄면 다시 안경으로 돌아온다.
     * 폰 경로로 대화 중이면 이미 폰 스피커로 나가므로 아무것도 바꾸지 않는다(0.7.2).
     */
    public void setForceSpeaker(boolean on) {
        if (forceSpeaker == on) {
            return;
        }
        forceSpeaker = on;
        if (!routedToGlasses) {
            return;
        }
        if (on) {
            routeCommunicationToSpeaker();
        } else {
            restoreCommunicationDevice();
        }
    }

    public boolean isForceSpeaker() {
        return forceSpeaker;
    }

    private void routeCommunicationToSpeaker() {
        if (!routedToGlasses) {
            return;
        }
        try {
            audioManager.setMode(AudioManager.MODE_IN_COMMUNICATION);
            markAudioModeOwned();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                AudioDeviceInfo speaker = findDevice(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER);
                if (speaker != null) {
                    audioManager.setCommunicationDevice(speaker);
                    notify("폰 스피커로 소리를 냅니다");
                    return;
                }
            }
            audioManager.setSpeakerphoneOn(true);
            notify("폰 스피커로 소리를 냅니다");
        } catch (Exception e) {
            Log.w(TAG, "force speaker failed", e);
            notify("폰 스피커 전환에 실패했습니다");
        }
    }

    @SuppressLint("MissingPermission")
    private void restoreCommunicationDevice() {
        try {
            audioManager.setMode(AudioManager.MODE_IN_COMMUNICATION);
            markAudioModeOwned();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                AudioDeviceInfo sco = findScoDevice();
                if (sco != null) {
                    audioManager.setCommunicationDevice(sco);
                    routedToGlasses = true;
                    notify("안경으로 소리를 냅니다");
                    return;
                }
                audioManager.clearCommunicationDevice();
                audioManager.setSpeakerphoneOn(true);
                routedToGlasses = false;
                notify("폰 스피커로 소리를 냅니다");
            } else {
                audioManager.setSpeakerphoneOn(false);
                audioManager.startBluetoothSco();
                audioManager.setBluetoothScoOn(true);
                notify("안경으로 소리를 냅니다");
            }
        } catch (Exception e) {
            Log.w(TAG, "restore device failed", e);
        }
    }

    private AudioDeviceInfo findDevice(int type) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return null;
        }
        try {
            for (AudioDeviceInfo info : audioManager.getAvailableCommunicationDevices()) {
                if (info.getType() == type) {
                    return info;
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "findDevice failed", e);
        }
        return null;
    }

    public void stop() {
        // 0.7.8 — 장치 콜백부터 해제해 대화가 끝난 뒤에는 상태 문구를 다시 보내지 않는다.
        active = false;
        unregisterDeviceCallback();
        lastNotified = "";
        forceSpeaker = false;
        try {
            audioManager.setSpeakerphoneOn(false);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                audioManager.clearCommunicationDevice();
            } else {
                audioManager.stopBluetoothSco();
                audioManager.setBluetoothScoOn(false);
            }
            audioManager.setMode(AudioManager.MODE_NORMAL);
            audioModeOwned = false;
        } catch (Exception e) {
            Log.w(TAG, "audio reset failed", e);
        }
        routedToGlasses = false;
    }

    @SuppressLint("MissingPermission")
    private static String safeName(BluetoothDevice device) {
        try {
            return device.getName();
        } catch (SecurityException e) {
            return null;
        }
    }

    private static String safeAddress(BluetoothDevice device) {
        try {
            return device.getAddress();
        } catch (SecurityException e) {
            return "";
        }
    }

    private void notify(String description) {
        lastNotified = description == null ? "" : description;
        Log.i(TAG, description);
        if (callback != null) {
            callback.onRouted(description);
        }
    }

    /** 지금 폰에 페어링(클래식)된 안경 이름 목록. UI 표시용. */
    @SuppressLint("MissingPermission")
    public static String bondedGlassesSummary(Context context) {
        BluetoothManager manager =
                (BluetoothManager) context.getSystemService(Context.BLUETOOTH_SERVICE);
        BluetoothAdapter adapter = manager != null ? manager.getAdapter() : null;
        if (adapter == null) {
            return null;
        }
        StringBuilder builder = new StringBuilder();
        try {
            Set<BluetoothDevice> bonded = adapter.getBondedDevices();
            if (bonded != null) {
                for (BluetoothDevice device : bonded) {
                    String name = device.getName();
                    if (name == null) {
                        continue;
                    }
                    String lower = name.toLowerCase(Locale.ROOT);
                    if (GlassesBle.looksLikeGlasses(name) || lower.contains("aqc")) {
                        if (builder.length() > 0) {
                            builder.append(", ");
                        }
                        builder.append(name);
                    }
                }
            }
        } catch (SecurityException e) {
            return null;
        }
        return builder.toString();
    }
}
