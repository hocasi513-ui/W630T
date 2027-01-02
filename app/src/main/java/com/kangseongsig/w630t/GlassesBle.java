package com.kangseongsig.w630t;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import androidx.core.content.ContextCompat;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * W630T / HeyCyan 계열 안경의 BLE 연결을 혼자 맡는 클래스.
 *
 * <p>0.7.0 — W630T 뿐 아니라 W610·W610T·M88·M88Pro·M01·M02S·W640T·W650T 등
 * HeyCyan 계열 안경 전체를 이름 접두사 목록({@link HeyCyanNames})으로 찾는다.
 *
 * HeyCyan 계열 안경은 BLE 서비스 de5bf728-d711-4e47-af26-65e3012a5dc7 을 광고한다.
 *   - 쓰기 de5bf72a (WRITE NO RESPONSE) : 명령 프레임을 보낸다
 *   - 알림 de5bf729                      : 명령 응답과 사진 조각이 온다
 * 소리는 블루투스 통화(HFP) 경로로 보내고, 이 연결은 상태 확인과 사진 촬영에 쓴다.
 *
 * 한 프로세스에 GATT 연결은 하나만 둔다(안경은 상대가 하나만 붙기를 기대한다).
 * 그래서 {@link #get(Context)} 로 같은 인스턴스를 나눠 쓴다.
 */
public class GlassesBle {

    private static final String TAG = "GlassesBle";

    public interface Listener {
        void onScan(boolean scanning);

        void onStatus(String summary);

        void onNote(String text);

        /** 0.7.0 — 스캔 중 HeyCyan 계열 이름이 보이면 알려 준다(목록에서 골라 등록할 수 있게). */
        default void onCandidate(String name, String address) {
        }

        /**
         * 1.0.2 — 안경 배터리 잔량(0~100)과 충전 여부. 연결이 끊겨 초기화되면 percent = -1.
         */
        default void onGlassesBattery(int percent, boolean charging) {
        }
    }

    /** 연결이 준비됐는지(또는 실패했는지) 한 번 알려 주는 콜백. */
    public interface LinkListener {
        void onLink(boolean ready, String message);
    }

    /** 안경이 보낸 알림 원본 바이트. */
    public interface NotifyListener {
        void onNotify(byte[] value);
    }

    /**
     * 1.0.14 — 안경이 보낸 사진 알림(0x73)을 받는 리스너.
     * 1.0.15 — 0x73 종류·payload 를 함께 받도록 onPhotoNotify 를 더했다.
     * 1.0.16 — 전달 대상은 0x02(사진 준비)뿐이다. 0x12 는 비-사진 상태 알림이라 진단 기록에만 남긴다.
     */
    public interface PhotoReadyListener {
        /** 1.0.14 — 0x73 type 0x02 사진 준비 알림(버스트 플래그). */
        void onPhotoReady(boolean burstMode);

        /**
         * 1.0.16 — 0x73 type 0x02 사진 준비 알림만 종류·payload 와 함께 받는다(0x12 제외).
         * 기본 구현은 onPhotoReady 로 넘겨 기존 리스너가 그대로 동작한다.
         */
        default void onPhotoNotify(int notifyType, boolean burstMode, byte[] payload) {
            onPhotoReady(burstMode);
        }
    }

    public static final UUID SERVICE_HEYCYAN =
            UUID.fromString("de5bf728-d711-4e47-af26-65e3012a5dc7");
    public static final UUID CHAR_HEYCYAN_NOTIFY =
            UUID.fromString("de5bf729-d711-4e47-af26-65e3012a5dc7");
    public static final UUID CHAR_HEYCYAN_WRITE =
            UUID.fromString("de5bf72a-d711-4e47-af26-65e3012a5dc7");
    private static final UUID CHAR_CCCD =
            UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    private static final UUID SERVICE_BATTERY =
            UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb");
    private static final UUID CHAR_BATTERY_LEVEL =
            UUID.fromString("00002a19-0000-1000-8000-00805f9b34fb");
    private static final UUID SERVICE_DIS =
            UUID.fromString("0000180a-0000-1000-8000-00805f9b34fb");
    private static final UUID CHAR_FIRMWARE =
            UUID.fromString("00002a26-0000-1000-8000-00805f9b34fb");
    private static final UUID CHAR_MODEL =
            UUID.fromString("00002a24-0000-1000-8000-00805f9b34fb");

    private static final long CONNECT_TIMEOUT_MS = 15_000L;
    private static final int WANTED_MTU = 517;
    /** 0.9.19 — 한 번에 쓰는 BLE 조각의 최대 크기(Prism Pro r5.C2374a 와 같은 244바이트). */
    static final int WRITE_CHUNK_MAX = 244;
    /**
     * 0.9.20 — 안경 쓰기 특성(de5bf72a)의 write type.
     * 안드로이드 상수값은 {@code WRITE_TYPE_NO_RESPONSE == 1} 이다(0.9.19 에서 WRITE_TYPE_DEFAULT(2)로
     * 잘못 바꿨다가 실기기에서 3회 중 2회 사진 전송이 실패해 원래대로 되돌렸다).
     */
    static final int WRITE_TYPE = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE;
    /**
     * 0.9.20 — WRITE_TYPE_NO_RESPONSE 뒤 onCharacteristicWrite 콜백을 짧게만 기다리는 최대 시간.
     * 콜백은 보통 바로 오지만, 기기/OS에 따라 오지 않아도 명령이 멈추지 않게 50ms 뒤 진행한다.
     */
    static final long WRITE_CALLBACK_WAIT_MS = 50L;
    /**
     * 0.9.20 — WRITE_TYPE_NO_RESPONSE 에서 조각 사이 최소 간격(기존 12ms 페이싱과 같은 역할).
     * 콜백이 바로 와도 이 간격만큼은 쉬어 안경 BLE 수신 버퍼가 넘치지 않게 한다.
     */
    static final long WRITE_MIN_INTERVAL_MS = 8L;
    /** 1.0.2 — 연결 중 배터리 조회 명령(0x42)을 보내는 간격. */
    static final long BATTERY_POLL_INTERVAL_MS = 60_000L;

    private static GlassesBle shared;

    public static synchronized GlassesBle get(Context context) {
        if (shared == null) {
            shared = new GlassesBle(context.getApplicationContext());
        }
        return shared;
    }

    private final Context context;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private final ExecutorService writeExecutor = Executors.newSingleThreadExecutor();
    private final Object writeLock = new Object();
    /** 0.9.20 — 지금 onCharacteristicWrite 콜백을 기다리는 write 표식(단일 writeExecutor 라 하나뿐). */
    private WriteAck pendingWriteAck;

    private BluetoothAdapter adapter;
    private BluetoothLeScanner scanner;
    /** 1.0.12 — 재연결을 작업 스레드에서도 시작하므로 gatt 참조를 volatile 로 둔다(늦은 콜백 판별에 사용). */
    private volatile BluetoothGatt gatt;
    private volatile BluetoothGattCharacteristic notifyChar;
    private volatile BluetoothGattCharacteristic writeChar;
    private volatile NotifyListener notifyListener;
    /** 1.0.14 — 물리 버튼 사진 준비 알림(0x73 type 0x02)을 받는 리스너. 1.0.16 부터 0x12 는 전달하지 않는다. */
    private volatile PhotoReadyListener photoReadyListener;
    /** 1.0.14 — 진단용: 최근 받은 비-배터리 0x73 알림 요약(최신순, 최대 5개). */
    private final ArrayDeque<String> recentNotifyEntries = new ArrayDeque<>();
    /** 1.0.15 — 진단용: 최근 받은 0x73 type 0x12(14B, 비-사진 상태 알림)의 payload 전체 hex(최신순, 최대 3개). */
    private final ArrayDeque<String> recentShutterPayloadHex = new ArrayDeque<>();
    /** 1.0.15 — 진단 줄에서 0x12 payload hex 목록 앞에 붙는 꼬리표. */
    static final String SHUTTER_HEX_PREFIX = " · 0x12 payload=";
    /** 1.0.15 — 진단용으로 남기는 0x12 payload 최대 개수. */
    static final int SHUTTER_HEX_MAX = 3;
    /** 1.0.14 — 진단용: 마지막 0x41 카메라 상태 보고 앞 6바이트(hex). */
    private volatile String lastCameraReportHex = "";
    private volatile boolean connected = false;
    private volatile boolean heyCyanReady = false;
    private volatile int mtu = 23;

    /** 1.0.2 — 마지막으로 받은 안경 배터리 잔량(0~100, 모르면 null)과 충전 여부. */
    private volatile Integer lastBatteryPercent = null;
    private volatile boolean lastBatteryCharging = false;
    /** 1.0.2 — 0x73 알림 조각에서 배터리 프레임을 이어 붙여 읽기 위한 리더. */
    private final HeyCyanProtocol.FrameReader batteryFrameReader = new HeyCyanProtocol.FrameReader();
    private String firmware = null;
    private String model = null;
    private String deviceName = null;

    private boolean receiverRegistered = false;
    private LinkListener pendingLink;
    /** 0.7.0 — 스캔 중 첫 안경을 자동 등록했는지(나머지는 목록에서 고른다). */
    private boolean scanAutoSelected = false;

    private final Runnable stopScanRunnable = new Runnable() {
        @Override
        public void run() {
            stopScan();
        }
    };

    private final Runnable connectTimeout = new Runnable() {
        @Override
        public void run() {
            completeLink(false, "안경 연결 시간이 초과되었습니다. 안경 전원과 거리를 확인해 주세요.");
        }
    };

    /** 1.0.2 — 연결 중 배터리 잔량을 주기적으로 묻는다. */
    private final Runnable batteryPollRunnable = new Runnable() {
        @Override
        public void run() {
            if (!isConnected() || !heyCyanReady) {
                return;
            }
            requestBattery();
            handler.postDelayed(this, BATTERY_POLL_INTERVAL_MS);
        }
    };

    private GlassesBle(Context context) {
        this.context = context;
    }

    /**
     * 블루투스 이름이 HeyCyan 계열 안경일 가능성이 있는지.
     * 0.7.0 — W630T 외에 W610·M88·M01·M02S·W640T·W650T 등 판매 목록 전체를 본다.
     */
    public static boolean looksLikeGlasses(String name) {
        return HeyCyanNames.matches(name);
    }

    private BluetoothAdapter adapter() {
        BluetoothManager manager =
                (BluetoothManager) context.getSystemService(Context.BLUETOOTH_SERVICE);
        adapter = manager != null ? manager.getAdapter() : null;
        return adapter;
    }

    public boolean isConnected() {
        return connected && gatt != null;
    }

    /** 안경 서비스(de5bf728)와 두 특성이 준비됐는지. 사진 촬영은 이게 참이어야 한다. */
    public boolean isHeyCyanReady() {
        return isConnected() && heyCyanReady && notifyChar != null && writeChar != null;
    }

    /** 0.8.0 — 안경 펌웨어 문자열(DIS 0x2a26). 아직 받지 못했으면 null. */
    public String firmwareVersion() {
        return firmware;
    }

    public void addListener(Listener listener) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    public void setNotifyListener(NotifyListener listener) {
        notifyListener = listener;
    }

    /** 1.0.14 — 물리 버튼 사진 준비 알림(0x73 type 0x02)을 받을 리스너를 등록한다(null 이면 해제). */
    public void setPhotoReadyListener(PhotoReadyListener listener) {
        photoReadyListener = listener;
    }

    public void startScan(Listener listener) {
        addListener(listener);
        BluetoothAdapter bt = adapter();
        if (bt == null || !bt.isEnabled()) {
            note("블루투스가 꺼져 있습니다. 블루투스를 켜 주세요.");
            return;
        }
        try {
            scanner = bt.getBluetoothLeScanner();
        } catch (SecurityException e) {
            scanner = null;
        }
        if (scanner == null) {
            note("블루투스 검색을 시작할 수 없습니다. 권한을 확인해 주세요.");
            return;
        }

        // 0.7.0 — 이름 접두사가 수백 가지라 이름으로는 거를 수 없다.
        // 12초 동안 BLE 광고를 모두 받아 callback 에서 HeyCyanNames 로 거른다.
        // (예전처럼 특정 UUID·"W630T" 이름만 요구하면 W610·M88 등을 놓친다)
        ScanSettings settings = new ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .build();
        scanAutoSelected = false;

        try {
            scanner.startScan(null, settings, scanCallback);
        } catch (SecurityException e) {
            note("블루투스 검색 권한이 없습니다.");
            return;
        }
        scan(true);
        handler.postDelayed(stopScanRunnable, 12_000L);
    }

    @SuppressLint("MissingPermission")
    public void stopScan() {
        handler.removeCallbacks(stopScanRunnable);
        BluetoothLeScanner current = scanner;
        scanner = null;
        if (current != null) {
            try {
                current.stopScan(scanCallback);
            } catch (Exception ignored) {
            }
        }
        scan(false);
    }

    private final ScanCallback scanCallback = new ScanCallback() {
        @Override
        public void onScanResult(int callbackType, ScanResult result) {
            if (result == null || result.getDevice() == null) {
                return;
            }
            BluetoothDevice device = result.getDevice();
            String name = safeName(device);
            if (name == null || name.trim().isEmpty()) {
                try {
                    if (result.getScanRecord() != null) {
                        name = result.getScanRecord().getDeviceName();
                    }
                } catch (Exception ignored) {
                }
            }
            boolean glasses = looksLikeGlasses(name);
            Log.i(TAG, "scan result: " + name + " " + safeAddress(device) + " glasses=" + glasses);
            if (!glasses) {
                return;
            }
            final String foundName = name;
            final String foundAddress = safeAddress(device);
            // 보인 안경은 모두 목록에 올려 사용자가 고를 수 있게 한다.
            handler.post(new Runnable() {
                @Override
                public void run() {
                    for (Listener listener : listeners) {
                        try {
                            listener.onCandidate(foundName, foundAddress);
                        } catch (Exception ignored) {
                        }
                    }
                }
            });
            if (!scanAutoSelected) {
                // 처음 보인 안경은 예전처럼 자동 등록한다. 여러 대면 목록에서 바꿀 수 있다.
                scanAutoSelected = true;
                Prefs.setGlasses(context, foundName, foundAddress);
                note("안경을 찾았습니다: " + foundName + " (" + foundAddress + ")");
                connect(device);
            }
        }

        @Override
        public void onScanFailed(int errorCode) {
            Log.w(TAG, "scan failed: " + errorCode);
            note("블루투스 검색 실패 (코드 " + errorCode + ")");
            scan(false);
        }
    };

    /** 스캔 목록에서 고른 안경을 저장하고 그 안경으로 연결한다(0.7.0). */
    @SuppressLint("MissingPermission")
    public void selectGlasses(String name, String address) {
        if (name == null || name.trim().isEmpty() || address == null || address.trim().isEmpty()) {
            return;
        }
        Prefs.setGlasses(context, name, address);
        BluetoothAdapter bt = adapter();
        if (bt == null) {
            note("블루투스가 꺼져 있습니다.");
            return;
        }
        try {
            connect(bt.getRemoteDevice(address));
        } catch (Exception e) {
            Log.w(TAG, "selectGlasses failed", e);
            note("안경 연결을 시작하지 못했습니다: " + e.getMessage());
            return;
        }
        note("안경으로 등록했습니다: " + name + " (" + address + ")");
    }

    /**
     * 저장된 안경으로 연결하고, 명령 준비까지 끝나면 [LinkListener] 를 한 번 부른다.
     * 이미 붙어 있으면 바로 알려 준다.
     */
    public void ensureConnected(LinkListener listener) {
        if (isHeyCyanReady()) {
            listener.onLink(true, "안경에 이미 연결되어 있습니다");
            return;
        }
        pendingLink = listener;
        handler.removeCallbacks(connectTimeout);
        handler.postDelayed(connectTimeout, CONNECT_TIMEOUT_MS);
        if (isConnected()) {
            // BLE 는 붙었는데 서비스/특성이 아직이면 한 번 더 확인한다.
            try {
                if (gatt != null) {
                    gatt.discoverServices();
                }
            } catch (SecurityException e) {
                Log.w(TAG, "discoverServices denied", e);
            }
            return;
        }
        String address = Prefs.glassesAddress(context);
        BluetoothAdapter bt = adapter();
        if (bt == null || !bt.isEnabled()) {
            completeLink(false, "블루투스가 꺼져 있습니다. 블루투스를 켜 주세요.");
            return;
        }
        if (address == null || address.isEmpty()) {
            note("저장된 안경이 없습니다. 안경을 찾습니다…");
            startScan(null);
            return;
        }
        try {
            connect(bt.getRemoteDevice(address));
        } catch (Exception e) {
            completeLink(false, "안경 주소로 연결하지 못했습니다: " + e.getMessage());
        }
    }

    @SuppressLint("MissingPermission")
    public void connectToSaved() {
        String address = Prefs.glassesAddress(context);
        BluetoothAdapter bt = adapter();
        if (bt == null || address == null || address.isEmpty()) {
            return;
        }
        try {
            connect(bt.getRemoteDevice(address));
        } catch (Exception e) {
            Log.w(TAG, "connectToSaved failed", e);
        }
    }

    @SuppressLint("MissingPermission")
    private void connect(BluetoothDevice device) {
        closeGatt();
        deviceName = safeName(device);
        lastBatteryPercent = null;
        lastBatteryCharging = false;
        batteryFrameReader.reset();
        firmware = null;
        model = null;
        heyCyanReady = false;
        connected = false;
        try {
            gatt = device.connectGatt(context, false, gattCallback);
        } catch (SecurityException e) {
            Log.w(TAG, "connectGatt denied", e);
            completeLink(false, "블루투스 연결 권한이 없습니다.");
        }
    }

    private final BluetoothGattCallback gattCallback = new BluetoothGattCallback() {
        @Override
        public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
            Log.i(TAG, "gatt state " + newState + " status " + status);
            // 1.0.12 — closeGatt() 로 닫아 둔 예전 GATT 의 늦은 콜백이 새 연결(재연결)의 상태를
            // 덮지 않게 한다(재연결 직후 예전 연결의 DISCONNECTED 가 pendingLink 를 실패로 깨우는 것 방지).
            if (g != gatt) {
                Log.i(TAG, "ignoring state callback from a closed gatt");
                return;
            }
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                connected = true;
                try {
                    g.discoverServices();
                } catch (SecurityException e) {
                    Log.w(TAG, "discoverServices denied", e);
                }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                connected = false;
                heyCyanReady = false;
                stopBatteryPolling();
                clearBattery(true);
                // 0.9.19 — 기다리던 write 를 깨우고, 다음 연결에서는 화질 명령을 다시 보내게 한다.
                abortPendingWrites();
                GlassesCamera.resetAppliedQuality();
                report("안경 BLE 연결이 끊겼습니다");
                completeLink(false, "안경 연결이 끊겼습니다. 안경 전원을 확인해 주세요.");
            }
        }

        @Override
        public void onServicesDiscovered(BluetoothGatt g, int status) {
            if (g != gatt) {
                Log.i(TAG, "ignoring services callback from a closed gatt");
                return;
            }
            BluetoothGattService heyCyan = g.getService(SERVICE_HEYCYAN);
            Log.i(TAG, "services discovered, heycyan service=" + (heyCyan != null));

            if (heyCyan != null) {
                BluetoothGattCharacteristic notify = heyCyan.getCharacteristic(CHAR_HEYCYAN_NOTIFY);
                BluetoothGattCharacteristic write = heyCyan.getCharacteristic(CHAR_HEYCYAN_WRITE);
                if (notify != null) {
                    notifyChar = notify;
                    enableNotifications(g, notify);
                }
                if (write != null) {
                    writeChar = write;
                }
                heyCyanReady = notify != null && write != null;
                try {
                    g.requestMtu(WANTED_MTU);
                } catch (SecurityException e) {
                    Log.w(TAG, "requestMtu denied", e);
                }
                report("안경 연결됨 · 촬영 준비 " + (heyCyanReady ? "완료" : "일부 없음"));
                startBatteryPolling();
            } else {
                report("안경 서비스를 찾지 못했습니다");
            }

            // 1.0.2 — 표준 BLE Battery Service(0x180F / 0x2A19)가 있으면 읽고 알림(notify)도 받는다.
            BluetoothGattService batteryService = g.getService(SERVICE_BATTERY);
            if (batteryService != null) {
                BluetoothGattCharacteristic level =
                        batteryService.getCharacteristic(CHAR_BATTERY_LEVEL);
                if (level != null) {
                    try {
                        g.readCharacteristic(level);
                    } catch (SecurityException e) {
                        Log.w(TAG, "read battery denied", e);
                    }
                    enableNotifications(g, level);
                }
            }

            BluetoothGattService disService = g.getService(SERVICE_DIS);
            if (disService != null) {
                BluetoothGattCharacteristic fw = disService.getCharacteristic(CHAR_FIRMWARE);
                if (fw != null) {
                    try {
                        g.readCharacteristic(fw);
                    } catch (SecurityException e) {
                        Log.w(TAG, "read firmware denied", e);
                    }
                }
                BluetoothGattCharacteristic mdl = disService.getCharacteristic(CHAR_MODEL);
                if (mdl != null) {
                    try {
                        g.readCharacteristic(mdl);
                    } catch (SecurityException e) {
                        Log.w(TAG, "read model denied", e);
                    }
                }
            }

            if (isHeyCyanReady()) {
                completeLink(true, "안경 연결 준비 완료");
            } else if (heyCyan == null) {
                completeLink(false, "안경 서비스(de5bf728)를 찾지 못했습니다. 다른 앱이 연결 중인지 확인해 주세요.");
            }
        }

        @Override
        public void onMtuChanged(BluetoothGatt g, int newMtu, int status) {
            if (g != gatt) {
                return;
            }
            if (status == BluetoothGatt.GATT_SUCCESS && newMtu > 23) {
                mtu = newMtu;
            }
            Log.i(TAG, "mtu changed to " + newMtu + " status " + status);
        }

        @Override
        @SuppressWarnings("deprecation")
        public void onCharacteristicRead(BluetoothGatt g, BluetoothGattCharacteristic characteristic,
                                         int status) {
            if (status != BluetoothGatt.GATT_SUCCESS || characteristic == null) {
                return;
            }
            UUID uuid = characteristic.getUuid();
            byte[] value = characteristic.getValue();
            if (uuid.equals(CHAR_BATTERY_LEVEL) && value != null && value.length > 0) {
                // 1.0.2 — 표준 Battery Service 읽기. 충전 여부는 알려 주지 않으므로 기존 값을 유지한다.
                updateBatteryFromStandardService(value[0] & 0xFF);
            } else if (uuid.equals(CHAR_FIRMWARE) && value != null) {
                firmware = new String(value).trim();
                report("펌웨어 " + firmware);
            } else if (uuid.equals(CHAR_MODEL) && value != null) {
                model = new String(value).trim();
                report("모델 " + model);
            }
        }

        @Override
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic characteristic,
                                            byte[] value) {
            if (g != gatt) {
                return;
            }
            dispatchNotify(characteristic, value);
        }

        @Override
        @SuppressWarnings("deprecation")
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic characteristic) {
            dispatchNotify(characteristic, characteristic != null ? characteristic.getValue() : null);
        }

        /**
         * 0.9.20 — write 가 끝난 것을 알려 준다. WRITE_TYPE_NO_RESPONSE 에서는 콜백이 바로 오거나
         * 아예 오지 않을 수 있어, write() 는 이 콜백을 최대 50ms 만 기다린다.
         */
        @Override
        public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic characteristic,
                                          int status) {
            if (g != gatt || characteristic == null
                    || !CHAR_HEYCYAN_WRITE.equals(characteristic.getUuid())) {
                return;
            }
            synchronized (writeLock) {
                WriteAck ack = pendingWriteAck;
                if (ack != null && !ack.done) {
                    ack.status = status;
                    ack.done = true;
                    writeLock.notifyAll();
                }
            }
        }
    };

    private void dispatchNotify(BluetoothGattCharacteristic characteristic, byte[] value) {
        if (characteristic == null || value == null || value.length == 0) {
            return;
        }
        if (CHAR_BATTERY_LEVEL.equals(characteristic.getUuid())) {
            // 1.0.2 — 표준 Battery Service 의 알림/notify (0x2A19, 1바이트 잔량).
            updateBatteryFromStandardService(value[0] & 0xFF);
            return;
        }
        if (!CHAR_HEYCYAN_NOTIFY.equals(characteristic.getUuid())) {
            return;
        }
        // 1.0.2 — 0x73 type 5 배터리 알림이면 잔량·충전 여부를 먼저 반영한다.
        // 1.0.14 — 같은 조각에서 물리 버튼 사진 준비(0x73 type 2)·진단 기록도 처리한다.
        handleNotifyChunk(value);
        NotifyListener listener = notifyListener;
        if (listener != null) {
            try {
                listener.onNotify(Arrays.copyOf(value, value.length));
            } catch (Exception e) {
                Log.w(TAG, "notify listener failed", e);
            }
        }
    }

    @SuppressLint("MissingPermission")
    private void enableNotifications(BluetoothGatt g, BluetoothGattCharacteristic characteristic) {
        try {
            g.setCharacteristicNotification(characteristic, true);
        } catch (SecurityException e) {
            Log.w(TAG, "setCharacteristicNotification denied", e);
        }
        BluetoothGattDescriptor cccd = characteristic.getDescriptor(CHAR_CCCD);
        if (cccd == null) {
            return;
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                g.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
            } else {
                cccd.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                g.writeDescriptor(cccd);
            }
        } catch (SecurityException e) {
            Log.w(TAG, "writeDescriptor denied", e);
        }
    }

    /**
     * 안경으로 명령 프레임을 보낸다. MTU 에 맞춰 잘라서 차례로 쓴다.
     * 사진 요청은 8~9바이트라 한 번에 나간다.
     *
     * <p>0.9.20 — 조각을 최대 244바이트로 자르고(MTU-3 이 더 작으면 그만큼),
     * 안경 쓰기 특성 원래 방식인 WRITE_TYPE_NO_RESPONSE(1)로 보낸다. 응답(WRITE_TYPE_DEFAULT=2)을
     * 기다리면 실기기에서 사진 전송이 자주 실패했으므로, 콜백은 최대 50ms 만 보고 조각 사이
     * 최소 8ms 간격을 두어 명령이 멈추거나 유실되지 않게 한다(단일 writeExecutor 직렬 실행 유지).
     */
    public void write(byte[] frame) {
        if (frame == null || frame.length == 0) {
            return;
        }
        final BluetoothGatt g = gatt;
        final BluetoothGattCharacteristic ch = writeChar;
        if (g == null || ch == null) {
            Log.w(TAG, "write skipped: link is not ready");
            return;
        }
        writeExecutor.execute(new Runnable() {
            @Override
            public void run() {
                int chunkSize = chunkSizeForMtu(mtu);
                for (int offset = 0; offset < frame.length; offset += chunkSize) {
                    int end = Math.min(frame.length, offset + chunkSize);
                    byte[] part = Arrays.copyOfRange(frame, offset, end);
                    WriteAck ack = new WriteAck();
                    synchronized (writeLock) {
                        pendingWriteAck = ack;
                    }
                    long chunkWriteAt = SystemClock.elapsedRealtime();
                    boolean ok;
                    try {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            int status = g.writeCharacteristic(ch, part, WRITE_TYPE);
                            ok = status == 0; // BluetoothStatusCodes.SUCCESS
                        } else {
                            ch.setWriteType(WRITE_TYPE);
                            ch.setValue(part);
                            ok = g.writeCharacteristic(ch);
                        }
                    } catch (SecurityException e) {
                        clearPendingAck(ack);
                        Log.w(TAG, "write denied", e);
                        return;
                    } catch (Exception e) {
                        clearPendingAck(ack);
                        Log.w(TAG, "write failed", e);
                        return;
                    }
                    if (!ok) {
                        clearPendingAck(ack);
                        Log.w(TAG, "writeCharacteristic returned false");
                        return;
                    }
                    awaitWriteCallback(ack, chunkWriteAt, part.length);
                }
            }
        });
    }

    /** 0.9.19 — 한 번에 쓰는 BLE 조각 크기. MTU-3 을 넘지 않게 하면서 244바이트를 넘지 않는다. */
    static int chunkSizeForMtu(int mtu) {
        return Math.min(WRITE_CHUNK_MAX, Math.max(20, mtu - 3));
    }

    private void clearPendingAck(WriteAck ack) {
        synchronized (writeLock) {
            if (pendingWriteAck == ack) {
                pendingWriteAck = null;
            }
        }
    }

    /**
     * 0.9.20 — WRITE_TYPE_NO_RESPONSE write 뒤 onCharacteristicWrite 를 최대 50ms 만 기다리고,
     * 조각 사이 최소 8ms 간격(WRITE_MIN_INTERVAL_MS)을 채운다. 콜백이 오지 않아도 오류로 보지 않는다.
     */
    private void awaitWriteCallback(WriteAck ack, long writeAt, int length) {
        long deadline = writeAt + WRITE_CALLBACK_WAIT_MS;
        boolean done;
        boolean aborted;
        int status;
        synchronized (writeLock) {
            while (!ack.done && !ack.aborted && pendingWriteAck == ack) {
                long left = deadline - SystemClock.elapsedRealtime();
                if (left <= 0) {
                    break;
                }
                try {
                    writeLock.wait(left);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            if (pendingWriteAck == ack) {
                pendingWriteAck = null;
            }
            done = ack.done;
            aborted = ack.aborted;
            status = ack.status;
        }
        long elapsed = SystemClock.elapsedRealtime() - writeAt;
        if (elapsed < WRITE_MIN_INTERVAL_MS) {
            sleep(WRITE_MIN_INTERVAL_MS - elapsed);
        }
        if (aborted) {
            return;
        }
        if (done && status != BluetoothGatt.GATT_SUCCESS) {
            Log.w(TAG, "onCharacteristicWrite status " + status + " (" + length + "B)");
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** 0.9.19 — 연결이 끊길 때 기다리던 write 를 깨운다. */
    private void abortPendingWrites() {
        synchronized (writeLock) {
            WriteAck ack = pendingWriteAck;
            if (ack != null) {
                ack.aborted = true;
                pendingWriteAck = null;
                writeLock.notifyAll();
            }
        }
    }

    /** 0.9.20 — write 하나의 onCharacteristicWrite 결과. */
    private static final class WriteAck {
        boolean done;
        boolean aborted;
        int status = -1;
    }

    private void completeLink(boolean ready, String message) {
        handler.removeCallbacks(connectTimeout);
        LinkListener listener = pendingLink;
        pendingLink = null;
        if (listener != null) {
            listener.onLink(ready, message);
        }
    }

    // ---- 1.0.2 — 안경 배터리 잔량·충전 ----

    /** 마지막으로 받은 배터리 잔량(0~100). 모르거나 연결이 끊겼으면 null. */
    public Integer lastBatteryPercent() {
        return lastBatteryPercent;
    }

    /** 마지막으로 받은 충전 여부. */
    public boolean lastBatteryCharging() {
        return lastBatteryCharging;
    }

    /** 배터리 조회 명령(0x42)을 보낸다. 벤더 SDK syncBattery 와 같은 프레임이다. */
    public void requestBattery() {
        if (isConnected() && writeChar != null) {
            write(HeyCyanProtocol.batteryRequestFrame());
        }
    }

    private void startBatteryPolling() {
        handler.removeCallbacks(batteryPollRunnable);
        handler.post(batteryPollRunnable);
    }

    private void stopBatteryPolling() {
        handler.removeCallbacks(batteryPollRunnable);
    }

    /**
     * 1.0.14 — 알림 조각을 해석한다: 배터리(0x73 type 5) 잔량·충전, 최근 비-배터리 0x73 진단 기록,
     * 사진 준비 알림(0x73 type 0x02 → PhotoReadyListener). 배터리 잔량을 찾았으면 true.
     *
     * <p>1.0.16 — 0x12 는 사진을 찍지 않아도 주기적으로 오는 비-사진 상태 알림으로 확정됐다.
     * handleNotifyChunk() 는 0x02 만 onPhotoNotify 로 전달하고, 0x12 는 진단 기록에만 남긴다.
     *
     * <p>사진 질문 촬영(NotifyListener)이 이 알림을 직접 소비하는 중이면 사진 준비 알림을
     * 물리 버튼으로 알리지 않는다(앱이 시작한 촬영과 겹치지 않게 하는 첫 번째 방어).
     */
    boolean handleNotifyChunk(byte[] value) {
        if (value == null || value.length == 0) {
            return false;
        }
        boolean found = false;
        for (HeyCyanProtocol.Frame frame : batteryFrameReader.feed(value)) {
            int percent = frame.batteryPercent();
            if (percent >= 0) {
                updateBattery(percent, frame.batteryCharging(), true);
                found = true;
            }
            recordNotifyDiagnostics(frame);
            // 1.0.16 — isShutterPhotoNotify() 는 0x02(사진 준비)만 참이다. 0x12 상태 알림은
            // 여기서 걸리지 않아 토스트·카운트로 전달되지 않는다(진단 기록만).
            if (frame.isShutterPhotoNotify()) {
                PhotoReadyListener listener = photoReadyListener;
                if (listener != null && notifyListener == null) {
                    dispatchPhotoReady(listener, frame);
                }
            }
        }
        return found;
    }

    /**
     * 0x73 알림 조각에서 배터리 프레임을 해석한다(조각이 나뉘어 와도 FrameReader 로 이어 붙인다).
     * 시험에서도 같은 경로를 부른다.
     */
    boolean handleBatteryNotifyChunk(byte[] value) {
        return handleNotifyChunk(value);
    }

    /** 1.0.16 — 0x73 사진 준비 알림(0x02만)을 메인 스레드로 전달한다. 0x12 는 절대 전달하지 않는다. */
    private void dispatchPhotoReady(final PhotoReadyListener listener,
                                    final HeyCyanProtocol.Frame frame) {
        final int notifyType = frame.notifyType();
        if (notifyType != HeyCyanProtocol.NOTIFY_PHOTO_READY) {
            // 1.0.16 — 이중 방어: 0x02 가 아니면 리스너로 보내지 않는다(진단 기록에만 남음).
            Log.i(TAG, "photo ready listener skipped: type=0x"
                    + String.format(Locale.US, "%02X", notifyType) + " (not 0x02)");
            return;
        }
        final boolean burstMode = frame.isPhotoBurstMode();
        final byte[] payload = frame.payload == null ? new byte[0]
                : Arrays.copyOf(frame.payload, frame.payload.length);
        handler.post(new Runnable() {
            @Override
            public void run() {
                try {
                    listener.onPhotoNotify(notifyType, burstMode, payload);
                } catch (Exception e) {
                    Log.w(TAG, "photo ready listener failed", e);
                }
            }
        });
    }

    /**
     * 1.0.14 — 진단용 기록: 비-배터리 0x73 알림은 종류·길이·시각을 최근 5개까지 남기고,
     * 0x41 카메라 상태 보고는 마지막 값의 앞 6바이트를 남긴다. 물리 버튼 촬영 때 안경이
     * 어떤 신호를 보내는지(0x73 이 아예 없는지 등) 설정 화면에서 확인할 수 있게 한다.
     */
    private void recordNotifyDiagnostics(HeyCyanProtocol.Frame frame) {
        if (frame == null) {
            return;
        }
        if (frame.isCameraReport() && frame.payload != null) {
            lastCameraReportHex = GlassesCamera.Diagnostics.hexHead(frame.payload, 6);
            return;
        }
        if (frame.opcode != HeyCyanProtocol.CMD_DEVICE_NOTIFY || frame.payload == null
                || frame.payload.length == 0) {
            return;
        }
        if (frame.isBatteryNotify()) {
            return; // 배터리(0x73 type 5)는 주기적으로 오므로 진단 목록에서 뺀다.
        }
        int type = frame.payload[0] & 0xFF;
        String time = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        String entry = "0x" + String.format(Locale.US, "%02X", type) + "("
                + frame.payload.length + "B) " + time;
        synchronized (recentNotifyEntries) {
            recentNotifyEntries.addFirst(entry);
            while (recentNotifyEntries.size() > 5) {
                recentNotifyEntries.removeLast();
            }
        }
        if (type == HeyCyanProtocol.NOTIFY_STATUS_12) {
            // 1.0.15 — 0x12 payload 전체를 그대로 남겨 실기기에서 어떤 바이트가 들어 있는지 확인한다
            // (최신 3개). 1.0.16 — 0x12 는 비-사진 상태 알림으로 확정돼 진단 기록 전용이다.
            String hexEntry = time + "=" + fullHex(frame.payload);
            synchronized (recentShutterPayloadHex) {
                recentShutterPayloadHex.addFirst(hexEntry);
                while (recentShutterPayloadHex.size() > SHUTTER_HEX_MAX) {
                    recentShutterPayloadHex.removeLast();
                }
            }
        }
        Log.i(TAG, "0x73 notify type=" + entry);
    }

    /** payload 전체를 공백 없는 대문자 16진수로 바꾼다(진단용, 0x12 는 14바이트라 짧다). */
    static String fullHex(byte[] payload) {
        if (payload == null || payload.length == 0) {
            return "(없음)";
        }
        StringBuilder builder = new StringBuilder(payload.length * 2);
        for (byte b : payload) {
            builder.append(String.format(Locale.US, "%02X", b & 0xFF));
        }
        return builder.toString();
    }

    /** 1.0.14 — 진단용: 최근 받은 비-배터리 0x73 알림(최신순 최대 5개)과 마지막 0x41 카메라 보고. */
    public String recentNotifySummary() {
        StringBuilder builder = new StringBuilder("0x73 비배터리=");
        synchronized (recentNotifyEntries) {
            if (recentNotifyEntries.isEmpty()) {
                builder.append("없음");
            } else {
                boolean first = true;
                for (String entry : recentNotifyEntries) {
                    if (!first) {
                        builder.append(", ");
                    }
                    builder.append(entry);
                    first = false;
                }
            }
        }
        String report = lastCameraReportHex;
        builder.append(" · 최근 0x41=").append(
                report == null || report.isEmpty() || "없음".equals(report) ? "없음" : report);
        // 1.0.15 — 0x12 payload 전체 hex (최신 3개). 0x12 가 없으면 붙이지 않는다(1.0.16 진단 전용).
        synchronized (recentShutterPayloadHex) {
            if (!recentShutterPayloadHex.isEmpty()) {
                builder.append(SHUTTER_HEX_PREFIX);
                boolean first = true;
                for (String hexEntry : recentShutterPayloadHex) {
                    if (!first) {
                        builder.append(", ");
                    }
                    builder.append(hexEntry);
                    first = false;
                }
            }
        }
        return builder.toString();
    }

    /** 표준 Battery Service(0x180F/0x2A19)의 잔량. 충전 여부는 알려 주지 않아 기존 값을 유지한다. */
    void updateBatteryFromStandardService(int percent) {
        updateBattery(percent, false, false);
    }

    private void updateBattery(int percent, boolean charging, boolean chargingKnown) {
        if (percent < 0 || percent > 100) {
            Log.w(TAG, "battery percent out of range: " + percent);
            return;
        }
        boolean nextCharging = chargingKnown ? charging
                : (lastBatteryPercent != null ? lastBatteryCharging : false);
        boolean changed = lastBatteryPercent == null || lastBatteryPercent != percent
                || lastBatteryCharging != nextCharging;
        lastBatteryPercent = percent;
        lastBatteryCharging = nextCharging;
        report("배터리 " + percent + "%" + (nextCharging ? " · 충전 중" : ""));
        if (changed) {
            dispatchBattery(percent, nextCharging);
        }
    }

    /** 연결이 끊기거나 닫힐 때 배터리 값을 비운다. notifyListeners 면 percent=-1 로 알린다. */
    void clearBattery(boolean notifyListeners) {
        lastBatteryPercent = null;
        lastBatteryCharging = false;
        batteryFrameReader.reset();
        if (notifyListeners) {
            dispatchBattery(-1, false);
        }
    }

    private void dispatchBattery(final int percent, final boolean charging) {
        handler.post(new Runnable() {
            @Override
            public void run() {
                for (Listener listener : listeners) {
                    try {
                        listener.onGlassesBattery(percent, charging);
                    } catch (Exception ignored) {
                    }
                }
            }
        });
    }

    private void report(String extra) {
        StringBuilder builder = new StringBuilder();
        builder.append(deviceName == null || deviceName.isEmpty() ? "안경" : deviceName);
        builder.append(" · ").append(extra);
        Integer battery = lastBatteryPercent;
        if (battery != null) {
            builder.append(" · 배터리 ").append(battery).append("%");
            if (lastBatteryCharging) {
                builder.append(" (충전 중)");
            }
        }
        if (firmware != null && !firmware.isEmpty()) {
            builder.append(" · FW ").append(firmware);
        }
        if (model != null && !model.isEmpty()) {
            builder.append(" · ").append(model);
        }
        final String summary = builder.toString();
        handler.post(new Runnable() {
            @Override
            public void run() {
                for (Listener listener : listeners) {
                    listener.onStatus(summary);
                }
            }
        });
    }

    private void note(final String text) {
        handler.post(new Runnable() {
            @Override
            public void run() {
                for (Listener listener : listeners) {
                    listener.onNote(text);
                }
            }
        });
    }

    private void scan(final boolean scanning) {
        handler.post(new Runnable() {
            @Override
            public void run() {
                for (Listener listener : listeners) {
                    listener.onScan(scanning);
                }
            }
        });
    }

    /**
     * 블루투스 클래식(BR/EDR) 페어링. 안경 소리를 폰이 통화 기기로 쓰려면 이 페어링이 필요하다.
     * 기존 앱(Prism Pro 등)으로 한 번 페어링한 적이 있으면 이미 목록에 있다.
     */
    public void startClassicPairing(Listener listener) {
        addListener(listener);
        BluetoothAdapter bt = adapter();
        if (bt == null || !bt.isEnabled()) {
            note("블루투스가 꺼져 있습니다.");
            return;
        }

        String bonded = AudioRouter.bondedGlassesSummary(context);
        if (bonded != null && !bonded.isEmpty()) {
            note("이미 페어링된 안경: " + bonded);
            return;
        }

        IntentFilter filter = new IntentFilter(BluetoothDevice.ACTION_FOUND);
        filter.addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED);
        try {
            ContextCompat.registerReceiver(context, discoveryReceiver, filter,
                    ContextCompat.RECEIVER_EXPORTED);
            receiverRegistered = true;
        } catch (Exception e) {
            Log.w(TAG, "registerReceiver failed", e);
        }

        try {
            if (bt.isDiscovering()) {
                bt.cancelDiscovery();
            }
            boolean started = bt.startDiscovery();
            note(started
                    ? "블루투스 기기를 찾는 중입니다. 안경 전원을 켜 두세요."
                    : "블루투스 검색을 시작하지 못했습니다.");
        } catch (SecurityException e) {
            note("블루투스 권한이 없습니다.");
        }
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                unregisterDiscovery();
            }
        }, 25_000L);
    }

    private final BroadcastReceiver discoveryReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context ctx, Intent intent) {
            String action = intent.getAction();
            if (BluetoothAdapter.ACTION_DISCOVERY_FINISHED.equals(action)) {
                note("블루투스 검색이 끝났습니다. 안경이 보이지 않으면 다시 시도해 주세요.");
                unregisterDiscovery();
                return;
            }
            BluetoothDevice device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
            if (device == null) {
                return;
            }
            String name = safeName(device);
            if (!looksLikeGlasses(name)) {
                return;
            }
            int bonded = BluetoothDevice.BOND_NONE;
            try {
                bonded = device.getBondState();
            } catch (SecurityException ignored) {
            }
            if (bonded != BluetoothDevice.BOND_NONE) {
                return;
            }
            try {
                BluetoothAdapter bt = adapter();
                if (bt != null && bt.isDiscovering()) {
                    bt.cancelDiscovery();
                }
                Prefs.setGlasses(context, name, safeAddress(device));
                device.createBond();
                note("페어링 요청을 보냈습니다: " + name + " — 폰 화면의 확인 창을 눌러 주세요.");
            } catch (SecurityException e) {
                note("페어링 권한이 없습니다.");
            }
            unregisterDiscovery();
        }
    };

    private void unregisterDiscovery() {
        if (!receiverRegistered) {
            return;
        }
        receiverRegistered = false;
        try {
            context.unregisterReceiver(discoveryReceiver);
        } catch (Exception ignored) {
        }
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

    @SuppressLint("MissingPermission")
    public void closeGatt() {
        BluetoothGatt g = gatt;
        gatt = null;
        connected = false;
        heyCyanReady = false;
        stopBatteryPolling();
        clearBattery(false);
        notifyChar = null;
        writeChar = null;
        // 0.9.19 — 기다리던 응답형 write 를 깨우고, 다음 연결에서는 화질 명령을 다시 보내게 한다.
        abortPendingWrites();
        GlassesCamera.resetAppliedQuality();
        if (g != null) {
            try {
                g.disconnect();
            } catch (Exception ignored) {
            }
            try {
                g.close();
            } catch (Exception ignored) {
            }
        }
    }

    /**
     * 화면이 닫힐 때. 사진을 찍거나 Wi-Fi 로 가져오는 중이거나, 대화 중이거나 앱이 아직 앞에
     * 보이면 연결과 알림 수신은 그대로 두고 재활용한다(0.9.19 — Prism Pro 처럼 BLE 상시 연결).
     */
    public void destroy() {
        stopScan();
        stopBatteryPolling();
        unregisterDiscovery();
        handler.removeCallbacks(connectTimeout);
        pendingLink = null;
        listeners.clear();
        boolean keepConnection = GlassesCamera.isBusy() || GlassesWifiImporter.isBusy()
                || LiveSessionService.isRunning() || AppState.isVisible();
        if (!keepConnection) {
            notifyListener = null;
            closeGatt();
        }
    }
}
