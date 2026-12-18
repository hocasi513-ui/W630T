package com.kangseongsig.w630t;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothHeadset;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Build;
import android.util.Log;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 안드로이드의 블루투스 통화(HFP) 경로로 오디오를 안경에 보낸다.
 * 대상 안경은 블루투스 클래식으로 페어링되어 있어야 하고(GlassesBle.startClassicPairing),
 * 이 클래스는 그 연결에 마이크와 스피커를 묶는다.
 * 안경이 없으면 폰 스피커/마이크로 대화한다.
 */
public class AudioRouter {

    private static final String TAG = "AudioRouter";

    public interface Callback {
        void onRouted(String description);
    }

    private final Context context;
    private final AudioManager audioManager;
    private BluetoothAdapter adapter;
    private BluetoothHeadset headset;
    private Callback callback;
    private boolean routedToGlasses = false;
    private boolean forceSpeaker = false;

    /**
     * 0.7.1 — 이 앱이 통화 모드(MODE_IN_COMMUNICATION)/SCO 를 잡아 두었는지.
     * 호출어 대기나 완전 종료 때 "우리가 남긴 것만" 되돌리기 위해 둔다
     * (다른 앱의 통화 중에 오디오 모드를 건드려 통화를 끊지 않게).
     */
    private static volatile boolean audioModeOwned = false;

    /** 우리 앱이 지금 오디오 모드를 잡고 있는지(테스트·로그용). */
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

    /** [⏻ 앱 완전 종료] — 전화 중이어도 이 앱이 잡은 오디오 상태를 모두 원래대로 돌린다. */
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

    public void start(boolean preferGlasses, String preferredAddress, Callback callback) {
        this.callback = callback;
        if (!preferGlasses) {
            routeToPhone("폰 스피커/마이크로 대화합니다");
            return;
        }
        BluetoothManager manager =
                (BluetoothManager) context.getSystemService(Context.BLUETOOTH_SERVICE);
        adapter = manager != null ? manager.getAdapter() : null;
        if (adapter == null || !adapter.isEnabled()) {
            routeToPhone("블루투스가 꺼져 있어 폰 스피커로 대화합니다");
            return;
        }
        try {
            boolean ok = adapter.getProfileProxy(context, profileListener, BluetoothProfile.HEADSET);
            if (!ok) {
                routeToPhone("블루투스 통화 연결을 열지 못해 폰 스피커로 대화합니다");
            }
        } catch (SecurityException e) {
            Log.w(TAG, "getProfileProxy denied", e);
            routeToPhone("블루투스 권한이 없어 폰 스피커로 대화합니다");
        }
    }

    private final BluetoothProfile.ServiceListener profileListener =
            new BluetoothProfile.ServiceListener() {
                @Override
                public void onServiceConnected(int profile, BluetoothProfile proxy) {
                    if (profile != BluetoothProfile.HEADSET) {
                        return;
                    }
                    headset = (BluetoothHeadset) proxy;
                    BluetoothDevice device = pickDevice();
                    if (device == null) {
                        routeToPhone("연결된 블루투스 통화 기기가 없어 폰 스피커로 대화합니다");
                    } else {
                        routeToGlasses(device);
                    }
                }

                @Override
                public void onServiceDisconnected(int profile) {
                    headset = null;
                }
            };

    private BluetoothDevice pickDevice() {
        if (headset == null) {
            return null;
        }
        List<BluetoothDevice> devices;
        try {
            devices = headset.getConnectedDevices();
        } catch (SecurityException e) {
            Log.w(TAG, "getConnectedDevices denied", e);
            return null;
        }
        if (devices == null || devices.isEmpty()) {
            return null;
        }
        String preferred = Prefs.glassesAddress(context);
        for (BluetoothDevice device : devices) {
            if (!preferred.isEmpty() && preferred.equalsIgnoreCase(safeAddress(device))) {
                return device;
            }
        }
        for (BluetoothDevice device : devices) {
            if (GlassesBle.looksLikeGlasses(safeName(device))) {
                return device;
            }
        }
        return devices.size() == 1 ? devices.get(0) : null;
    }

    @SuppressLint("MissingPermission")
    private void routeToGlasses(BluetoothDevice device) {
        String name = safeName(device);
        try {
            routedToGlasses = true;
            if (forceSpeaker) {
                // 통역 화면에서 폰 스피커를 강제한 상태다. 연결은 그대로 두고 소리만 폰으로 낸다.
                audioManager.setMode(AudioManager.MODE_IN_COMMUNICATION);
                markAudioModeOwned();
                routeCommunicationToSpeaker();
                return;
            }
            audioManager.setMode(AudioManager.MODE_IN_COMMUNICATION);
            markAudioModeOwned();
            audioManager.setSpeakerphoneOn(false);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                AudioDeviceInfo scoDevice = findScoDevice();
                if (scoDevice != null) {
                    audioManager.setCommunicationDevice(scoDevice);
                } else {
                    audioManager.startBluetoothSco();
                    audioManager.setBluetoothScoOn(true);
                }
            } else {
                audioManager.startBluetoothSco();
                audioManager.setBluetoothScoOn(true);
            }
            routedToGlasses = true;
            notify("안경으로 대화합니다: " + (name == null || name.isEmpty() ? "블루투스 기기" : name));
        } catch (SecurityException e) {
            Log.w(TAG, "route failed", e);
            routeToPhone("블루투스 권한이 없어 폰 스피커로 대화합니다");
        } catch (Exception e) {
            Log.w(TAG, "route failed", e);
            routeToPhone("안경 오디오 연결에 실패해 폰 스피커로 대화합니다");
        }
    }

    /** 안드로이드 12+ 에서 통화용으로 쓸 수 있는 블루투스 SCO 출력 기기를 찾는다. */
    private AudioDeviceInfo findScoDevice() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return null;
        }
        try {
            for (AudioDeviceInfo info : audioManager.getAvailableCommunicationDevices()) {
                if (info.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
                    return info;
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "getAvailableCommunicationDevices failed", e);
        }
        return null;
    }

    private void routeToPhone(String description) {
        routedToGlasses = false;
        try {
            audioManager.setMode(AudioManager.MODE_IN_COMMUNICATION);
            markAudioModeOwned();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                audioManager.clearCommunicationDevice();
            } else {
                audioManager.stopBluetoothSco();
                audioManager.setBluetoothScoOn(false);
            }
            audioManager.setSpeakerphoneOn(true);
        } catch (Exception e) {
            Log.w(TAG, "routeToPhone failed", e);
        }
        notify(description);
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
     * 기기에 따라 SCO 를 끊었다 잇는 동안 마이크가 0.5초쯤 끊길 수 있어서
     * 기본 통역 경로로는 쓰지 않고, 폰 스피커 소리가 작게 들릴 때 쓰는 수동 스위치다.
     */
    public void setForceSpeaker(boolean on) {
        if (forceSpeaker == on) {
            return;
        }
        forceSpeaker = on;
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
        if (adapter != null && headset != null) {
            try {
                adapter.closeProfileProxy(BluetoothProfile.HEADSET, headset);
            } catch (Exception ignored) {
            }
        }
        headset = null;
        routedToGlasses = false;
    }

    @SuppressLint("MissingPermission")
    private String safeName(BluetoothDevice device) {
        try {
            return device.getName();
        } catch (SecurityException e) {
            return null;
        }
    }

    private String safeAddress(BluetoothDevice device) {
        try {
            return device.getAddress();
        } catch (SecurityException e) {
            return "";
        }
    }

    private void notify(String description) {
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
