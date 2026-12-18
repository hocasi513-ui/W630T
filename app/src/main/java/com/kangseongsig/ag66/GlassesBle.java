package com.kangseongsig.ag66;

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
import android.bluetooth.le.ScanRecord;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;
import android.os.SystemClock;
import android.util.Log;

import androidx.core.content.ContextCompat;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * AG66 (EYEVUE·FUNSEEK 계열) AI 안경의 BLE 연결을 혼자 맡는 클래스.
 *
 * <p>AG66 라이브의 주 대상은 AG66·EYEVUE·FUNSEEK 계열(EyeVue 칩) 안경이다. BLE 서비스
 * AA12(0000aa12-…)를 노출하며 특성은 쓰기 AA13, 명령 알림 AA14, AI 사진 알림 AA15 다.
 * 명령 규약은 {@link EyevueProtocol}, 사진 조각 조립은 {@link EyevuePhotoAssembler} 에 있다.
 * 스캔은 이름(AG66·EYEVUE·FUNSEEK 와 EyeVue 모델 접두사)뿐 아니라 광고의 서비스 UUID AA12 도 본다.
 *
 * <p>기존 에어 보이스 AI(W630T)와 같은 HeyCyan 계열 안경(BLE 서비스 de5bf728, 쓰기 de5bf72a,
 * 알림 de5bf729)도 서비스가 보이면 예전 경로 그대로 지원한다.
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
    }

    /** 연결이 준비됐는지(또는 실패했는지) 한 번 알려 주는 콜백. */
    public interface LinkListener {
        void onLink(boolean ready, String message);
    }

    /** 안경이 보낸 알림 원본 바이트. */
    public interface NotifyListener {
        void onNotify(byte[] value);
    }

    /** AG66(EyeVue) AA15 AI 사진 알림 원본 패킷. */
    public interface PhotoNotifyListener {
        void onPhotoNotify(byte[] value);
    }

    public static final UUID SERVICE_HEYCYAN =
            UUID.fromString("de5bf728-d711-4e47-af26-65e3012a5dc7");
    public static final UUID CHAR_HEYCYAN_NOTIFY =
            UUID.fromString("de5bf729-d711-4e47-af26-65e3012a5dc7");
    public static final UUID CHAR_HEYCYAN_WRITE =
            UUID.fromString("de5bf72a-d711-4e47-af26-65e3012a5dc7");
    /** AG66 / EYEVUE·FUNSEEK (EyeVue) BLE 서비스와 특성. */
    public static final UUID SERVICE_EYEVUE =
            UUID.fromString(EyevueProtocol.SERVICE_UUID);
    public static final UUID CHAR_EYEVUE_WRITE =
            UUID.fromString(EyevueProtocol.COMMAND_WRITE_UUID);
    public static final UUID CHAR_EYEVUE_NOTIFY =
            UUID.fromString(EyevueProtocol.COMMAND_NOTIFY_UUID);
    public static final UUID CHAR_EYEVUE_PHOTO =
            UUID.fromString(EyevueProtocol.PHOTO_NOTIFY_UUID);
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
    /** AA15 사진 알림 한 조각(508바이트)이 들어가려면 ATT MTU 가 이 이상이어야 한다. */
    public static final int PHOTO_MIN_MTU = 511;
    private static final long EYEVUE_WRITE_TIMEOUT_MS = 3_000L;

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

    private BluetoothAdapter adapter;
    private BluetoothLeScanner scanner;
    private BluetoothGatt gatt;
    private volatile BluetoothGattCharacteristic notifyChar;
    private volatile BluetoothGattCharacteristic writeChar;
    private volatile NotifyListener notifyListener;
    private volatile boolean connected = false;
    private volatile boolean heyCyanReady = false;
    private volatile int mtu = 23;

    // ── AG66 / EYEVUE 경로 ──
    private volatile BluetoothGattCharacteristic eyevueWriteChar;
    private volatile BluetoothGattCharacteristic eyevueNotifyChar;
    private volatile BluetoothGattCharacteristic eyevuePhotoChar;
    private volatile boolean eyevueFamily = false;
    private volatile boolean eyevueReady = false;
    private volatile PhotoNotifyListener eyevuePhotoListener;
    private final EyevueProtocol.FrameDecoder eyevueDecoder = new EyevueProtocol.FrameDecoder();
    private final Object eyevueMtuLock = new Object();
    private final ArrayDeque<byte[]> eyevueOutbox = new ArrayDeque<>();
    private boolean eyevueWriting = false;
    /** EYEVUE 알림(CCCD) 두 개가 끝나기를 기다리는 중. 끝나면 연결 완료를 알리고 시작 조회를 보낸다. */
    private volatile boolean eyevueStartupPending = false;

    // 알림 사용 설정(CCCD)은 GATT 에서 한 번에 하나만 진행되므로 차례로 쓴다.
    private final ArrayDeque<BluetoothGattCharacteristic> notifyQueue = new ArrayDeque<>();
    private boolean notifyPumping = false;

    private Integer batteryPercent = null;
    private String firmware = null;
    private String model = null;
    private String deviceName = null;
    private String eyevueCameraVersion = null;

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

    private GlassesBle(Context context) {
        this.context = context;
    }

    /**
     * 블루투스 이름이 안경(AG66·EYEVUE·FUNSEEK 계열 또는 HeyCyan 계열)일 가능성이 있는지.
     */
    public static boolean looksLikeGlasses(String name) {
        return HeyCyanNames.matches(name) || EyevueNames.matches(name);
    }

    /** BLE 광고에 EYEVUE 서비스 UUID(AA12)가 들어 있는지. */
    private static boolean advertisesEyevue(ScanResult result) {
        try {
            ScanRecord record = result.getScanRecord();
            if (record == null) {
                return false;
            }
            List<ParcelUuid> uuids = record.getServiceUuids();
            if (uuids == null) {
                return false;
            }
            for (ParcelUuid parcelUuid : uuids) {
                if (parcelUuid != null && EyevueNames.isEyevueServiceUuid(parcelUuid.getUuid().toString())) {
                    return true;
                }
            }
        } catch (Exception ignored) {
        }
        return false;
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

    /** AG66(EyeVue) 서비스 AA12 와 쓰기·명령 알림·사진 알림 특성이 모두 준비됐는지. */
    public boolean isEyevueReady() {
        return isConnected() && eyevueReady && eyevueWriteChar != null
                && eyevueNotifyChar != null && eyevuePhotoChar != null;
    }

    /** 지금 연결된 안경이 AG66(EyeVue) 계열인지. */
    public boolean isEyevueFamily() {
        return eyevueFamily;
    }

    /** AG66(EyeVue) AA15 사진 알림을 받을 리스너. */
    public void setEyevuePhotoNotifyListener(PhotoNotifyListener listener) {
        eyevuePhotoListener = listener;
    }

    /**
     * AG66(EyeVue) AI 사진 촬영 준비: 사진 조각이 들어갈 만큼 ATT MTU(511 이상)를 다시 요청하고
     * 연결 간격을 짧게(HIGH) 요청한다. 촬영 직전에 부른다.
     */
    @SuppressLint("MissingPermission")
    public boolean prepareEyevuePhotoCapture() {
        if (!isEyevueReady()) {
            return false;
        }
        BluetoothGatt g = gatt;
        if (g == null) {
            return false;
        }
        if (mtu < PHOTO_MIN_MTU) {
            Log.w(TAG, "eyevue MTU " + mtu + " is below " + PHOTO_MIN_MTU + "; requesting " + WANTED_MTU);
            try {
                g.requestMtu(WANTED_MTU);
            } catch (Exception e) {
                Log.w(TAG, "requestMtu failed", e);
            }
            synchronized (eyevueMtuLock) {
                long deadline = SystemClock.elapsedRealtime() + 2_500L;
                while (mtu < PHOTO_MIN_MTU) {
                    long wait = deadline - SystemClock.elapsedRealtime();
                    if (wait <= 0) {
                        break;
                    }
                    try {
                        eyevueMtuLock.wait(wait);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
            if (mtu < PHOTO_MIN_MTU) {
                Log.w(TAG, "eyevue MTU still " + mtu + ": photo frames may not fit");
            }
        }
        try {
            g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH);
        } catch (Exception e) {
            Log.w(TAG, "requestConnectionPriority failed", e);
        }
        return true;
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

        // 12초 동안 BLE 광고를 모두 받아 callback 에서 이름(AG66·EYEVUE·FUNSEEK·HeyCyan)과
        // 서비스 UUID(AA12 = EYEVUE)로 거른다.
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
            boolean strongEyevue = EyevueNames.matchesStrong(name) || advertisesEyevue(result);
            boolean glasses = looksLikeGlasses(name) || strongEyevue;
            Log.i(TAG, "scan result: " + name + " " + safeAddress(device) + " glasses=" + glasses
                    + " eyevue=" + strongEyevue);
            if (!glasses) {
                return;
            }
            final String foundName = (name == null || name.trim().isEmpty()) ? "AG66 안경" : name;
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
            // AG66·EYEVUE·FUNSEEK 이름 또는 서비스 UUID AA12 로 확인된 안경은 첫 한 대를 자동 등록한다.
            // EyeVue 모델 접두사만 맞는 약한 후보는 사용자가 목록에서 고른다.
            boolean autoSelectable = strongEyevue || HeyCyanNames.matches(name);
            if (!scanAutoSelected && autoSelectable) {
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
        if (isHeyCyanReady() || isEyevueReady()) {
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
        batteryPercent = null;
        firmware = null;
        model = null;
        eyevueCameraVersion = null;
        heyCyanReady = false;
        eyevueReady = false;
        eyevueFamily = false;
        eyevueStartupPending = false;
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
                eyevueReady = false;
                eyevueFamily = false;
                eyevueWriteChar = null;
                eyevueNotifyChar = null;
                eyevuePhotoChar = null;
                eyevueDecoder.reset();
                report("안경 BLE 연결이 끊겼습니다");
                completeLink(false, "안경 연결이 끊겼습니다. 안경 전원을 확인해 주세요.");
            }
        }

        @SuppressLint("MissingPermission")
        @Override
        public void onServicesDiscovered(BluetoothGatt g, int status) {
            BluetoothGattService eyevue = g.getService(SERVICE_EYEVUE);
            if (eyevue != null) {
                // AG66 / EYEVUE·FUNSEEK (EyeVue 칩): 서비스 AA12.
                BluetoothGattCharacteristic notify = eyevue.getCharacteristic(CHAR_EYEVUE_NOTIFY);
                BluetoothGattCharacteristic write = eyevue.getCharacteristic(CHAR_EYEVUE_WRITE);
                BluetoothGattCharacteristic photo = eyevue.getCharacteristic(CHAR_EYEVUE_PHOTO);
                eyevueFamily = true;
                heyCyanReady = false;
                notifyChar = null;
                writeChar = null;
                eyevueDecoder.reset();
                if (notify != null) {
                    eyevueNotifyChar = notify;
                    queueNotification(g, notify);
                }
                if (write != null) {
                    eyevueWriteChar = write;
                    write.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
                }
                if (photo != null) {
                    eyevuePhotoChar = photo;
                    queueNotification(g, photo);
                }
                eyevueReady = notify != null && write != null && photo != null;
                Log.i(TAG, "services discovered, eyevue service=true ready=" + eyevueReady);
                try {
                    g.requestMtu(WANTED_MTU);
                } catch (SecurityException e) {
                    Log.w(TAG, "requestMtu denied", e);
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    try {
                        g.setPreferredPhy(BluetoothDevice.PHY_LE_2M_MASK,
                                BluetoothDevice.PHY_LE_2M_MASK, BluetoothDevice.PHY_OPTION_NO_PREFERRED);
                    } catch (Exception e) {
                        Log.w(TAG, "setPreferredPhy failed", e);
                    }
                }
                report("안경 연결됨 (AG66) · 촬영 준비 " + (eyevueReady ? "완료" : "일부 없음"));
                if (eyevueReady) {
                    // AA14·AA15 알림(CCCD) 쓰기가 모두 끝난 뒤에 연결 완료를 알리고 시작 조회를 보낸다.
                    eyevueStartupPending = true;
                    finishEyevueSetupIfReady();
                } else {
                    completeLink(false, "AG66 안경 서비스(AA12)의 특성(AA13·AA14·AA15)을 모두 찾지 못했습니다.");
                }
                return;
            }
            eyevueFamily = false;
            BluetoothGattService heyCyan = g.getService(SERVICE_HEYCYAN);
            Log.i(TAG, "services discovered, heycyan service=" + (heyCyan != null));

            if (heyCyan != null) {
                BluetoothGattCharacteristic notify = heyCyan.getCharacteristic(CHAR_HEYCYAN_NOTIFY);
                BluetoothGattCharacteristic write = heyCyan.getCharacteristic(CHAR_HEYCYAN_WRITE);
                if (notify != null) {
                    notifyChar = notify;
                    queueNotification(g, notify);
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
            } else {
                report("안경 서비스를 찾지 못했습니다");
            }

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
                completeLink(false, "안경 서비스(AG66 AA12 · HeyCyan de5bf728)를 찾지 못했습니다. 다른 앱이 연결 중인지 확인해 주세요.");
            }
        }

        @Override
        public void onMtuChanged(BluetoothGatt g, int newMtu, int status) {
            if (status == BluetoothGatt.GATT_SUCCESS && newMtu > 23) {
                mtu = newMtu;
            }
            synchronized (eyevueMtuLock) {
                eyevueMtuLock.notifyAll();
            }
            Log.i(TAG, "mtu changed to " + newMtu + " status " + status);
        }

        @Override
        public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic characteristic,
                                          int status) {
            if (characteristic == null || !CHAR_EYEVUE_WRITE.equals(characteristic.getUuid())) {
                return;
            }
            handler.removeCallbacks(eyevueWriteTimeout);
            synchronized (eyevueOutbox) {
                eyevueWriting = false;
            }
            if (status != BluetoothGatt.GATT_SUCCESS) {
                Log.w(TAG, "eyevue write status " + status);
            }
            pumpEyevueWrites();
        }

        @Override
        public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor descriptor, int status) {
            synchronized (notifyQueue) {
                notifyPumping = false;
            }
            if (status != BluetoothGatt.GATT_SUCCESS) {
                Log.w(TAG, "descriptor write status " + status + " for "
                        + (descriptor != null ? descriptor.getCharacteristic().getUuid() : "?"));
            }
            pumpNotificationQueue(g);
            finishEyevueSetupIfReady();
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
                batteryPercent = value[0] & 0xFF;
                report("배터리 " + batteryPercent + "%");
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
            dispatchNotify(characteristic, value);
        }

        @Override
        @SuppressWarnings("deprecation")
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic characteristic) {
            dispatchNotify(characteristic, characteristic != null ? characteristic.getValue() : null);
        }
    };

    private void dispatchNotify(BluetoothGattCharacteristic characteristic, byte[] value) {
        if (characteristic == null || value == null || value.length == 0) {
            return;
        }
        UUID uuid = characteristic.getUuid();
        if (CHAR_EYEVUE_NOTIFY.equals(uuid)) {
            handleEyevueNotify(value);
            return;
        }
        if (CHAR_EYEVUE_PHOTO.equals(uuid)) {
            PhotoNotifyListener photoListener = eyevuePhotoListener;
            if (photoListener != null) {
                try {
                    photoListener.onPhotoNotify(Arrays.copyOf(value, value.length));
                } catch (Exception e) {
                    Log.w(TAG, "eyevue photo listener failed", e);
                }
            }
            return;
        }
        if (!CHAR_HEYCYAN_NOTIFY.equals(uuid)) {
            return;
        }
        NotifyListener listener = notifyListener;
        if (listener != null) {
            try {
                listener.onNotify(Arrays.copyOf(value, value.length));
            } catch (Exception e) {
                Log.w(TAG, "notify listener failed", e);
            }
        }
    }

    /** AG66(EyeVue) AA14 명령 알림을 프레임으로 나눠 상태(배터리·모델·펌웨어 등)를 갱신한다. */
    private void handleEyevueNotify(byte[] value) {
        List<EyevueProtocol.Frame> frames = eyevueDecoder.append(value);
        for (EyevueProtocol.Frame frame : frames) {
            EyevueProtocol.Battery battery = EyevueProtocol.parseBattery(frame);
            if (battery != null) {
                batteryPercent = Math.max(0, Math.min(100, battery.percent));
                report(battery.charging ? "배터리 " + batteryPercent + "% (충전 중)"
                        : "배터리 " + batteryPercent + "%");
            }
            EyevueProtocol.Customer customer = EyevueProtocol.parseCustomer(frame);
            if (customer != null) {
                String combined = (customer.project + customer.customer).trim();
                if (!combined.isEmpty()) {
                    model = combined;
                    report("모델 " + model);
                }
            }
            EyevueProtocol.DeviceInfo info = EyevueProtocol.parseDeviceInfo(frame);
            if (info != null) {
                firmware = info.bluetoothVersion;
                eyevueCameraVersion = info.cameraVersion;
                report("펌웨어 " + firmware
                        + (info.cameraVersion != null ? " · 카메라 " + info.cameraVersion : ""));
            }
            EyevueProtocol.VoiceAssistantStatus assistant = EyevueProtocol.parseVoiceAssistantStatus(frame);
            if (assistant != null) {
                if (!assistant.aiWakeWordEnabled) {
                    // 벤더 앱처럼 안경의 AI 호출어를 켜 둔다.
                    write(EyevueProtocol.buildSetVoiceAssistantStatusPacket(
                            assistant.localOfflineSpeechEnabled, true));
                }
                report("AI 호출어 " + (assistant.aiWakeWordEnabled ? "켜짐" : "켜는 중"));
            }
            String ssid = EyevueProtocol.parseWifiSsid(frame);
            if (ssid != null) {
                report("Wi-Fi " + ssid);
            }
        }
    }

    /** AG66 연결 직후 벤더 앱이 보내는 기본 조회들. */
    private void sendEyevueStartupReads() {
        write(EyevueProtocol.buildGetCustomerPacket());
        write(EyevueProtocol.buildGetBatteryPacket());
        write(EyevueProtocol.buildGetCapacityPacket());
        write(EyevueProtocol.buildGetVoiceAssistantStatusPacket());
        write(EyevueProtocol.buildGetDeviceInfoPacket());
    }

    /** EYEVUE 알림 설정이 모두 끝났으면 시작 조회를 보내고 연결 완료를 알린다. */
    private void finishEyevueSetupIfReady() {
        if (!eyevueStartupPending) {
            return;
        }
        synchronized (notifyQueue) {
            if (notifyPumping || !notifyQueue.isEmpty()) {
                return;
            }
        }
        eyevueStartupPending = false;
        if (isEyevueReady()) {
            sendEyevueStartupReads();
            completeLink(true, "안경 연결 준비 완료");
        } else {
            completeLink(false, "AG66 안경 서비스(AA12)의 특성(AA13·AA14·AA15)을 모두 찾지 못했습니다.");
        }
    }

    /** 알림(CCCD) 사용 설정을 차례대로 진행한다. GATT 는 한 번에 하나의 쓰기만 받는다. */
    private void queueNotification(BluetoothGatt g, BluetoothGattCharacteristic characteristic) {
        synchronized (notifyQueue) {
            notifyQueue.addLast(characteristic);
        }
        pumpNotificationQueue(g);
    }

    @SuppressLint("MissingPermission")
    private void pumpNotificationQueue(BluetoothGatt g) {
        BluetoothGattCharacteristic next;
        synchronized (notifyQueue) {
            if (notifyPumping) {
                return;
            }
            next = notifyQueue.pollFirst();
            if (next == null) {
                return;
            }
            notifyPumping = true;
        }
        boolean submitted = false;
        try {
            g.setCharacteristicNotification(next, true);
            BluetoothGattDescriptor cccd = next.getDescriptor(CHAR_CCCD);
            if (cccd != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    submitted = g.writeDescriptor(cccd,
                            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                            == android.bluetooth.BluetoothStatusCodes.SUCCESS;
                } else {
                    cccd.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                    submitted = g.writeDescriptor(cccd);
                }
            }
        } catch (SecurityException e) {
            Log.w(TAG, "notification setup denied", e);
        } catch (Exception e) {
            Log.w(TAG, "notification setup failed", e);
        }
        if (!submitted) {
            Log.w(TAG, "descriptor write returned false for " + next.getUuid());
            synchronized (notifyQueue) {
                notifyPumping = false;
            }
            pumpNotificationQueue(g);
        }
    }

    /**
     * 안경으로 명령 프레임을 보낸다.
     * AG66(EyeVue) 안경은 AA13 에 WRITE_TYPE_DEFAULT 로 한 개씩 차례로 쓰고,
     * HeyCyan 안경은 MTU 에 맞춰 잘라 WRITE_NO_RESPONSE 로 보낸다.
     */
    public void write(byte[] frame) {
        if (frame == null || frame.length == 0) {
            return;
        }
        if (eyevueFamily) {
            enqueueEyevueWrite(frame);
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
                int chunkSize = Math.max(20, mtu - 3);
                for (int offset = 0; offset < frame.length; offset += chunkSize) {
                    int end = Math.min(frame.length, offset + chunkSize);
                    byte[] part = Arrays.copyOfRange(frame, offset, end);
                    try {
                        boolean ok;
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            int status = g.writeCharacteristic(ch, part,
                                    BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE);
                            ok = status == android.bluetooth.BluetoothStatusCodes.SUCCESS;
                        } else {
                            ch.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE);
                            ch.setValue(part);
                            ok = g.writeCharacteristic(ch);
                        }
                        if (!ok) {
                            Log.w(TAG, "writeCharacteristic returned false");
                        }
                    } catch (SecurityException e) {
                        Log.w(TAG, "write denied", e);
                        return;
                    } catch (Exception e) {
                        Log.w(TAG, "write failed", e);
                        return;
                    }
                    sleep(12);
                }
            }
        });
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private final Runnable eyevueWriteTimeout = new Runnable() {
        @Override
        public void run() {
            synchronized (eyevueOutbox) {
                if (!eyevueWriting) {
                    return;
                }
                eyevueWriting = false;
            }
            Log.w(TAG, "eyevue write callback timed out; continuing");
            pumpEyevueWrites();
        }
    };

    private void enqueueEyevueWrite(byte[] frame) {
        synchronized (eyevueOutbox) {
            eyevueOutbox.addLast(Arrays.copyOf(frame, frame.length));
        }
        pumpEyevueWrites();
    }

    /** AA13 에 명령을 하나씩 쓰고, onCharacteristicWrite 가 오면 다음 것을 보낸다. */
    @SuppressLint("MissingPermission")
    private void pumpEyevueWrites() {
        byte[] next;
        synchronized (eyevueOutbox) {
            if (eyevueWriting) {
                return;
            }
            next = eyevueOutbox.pollFirst();
            if (next == null) {
                return;
            }
            eyevueWriting = true;
        }
        BluetoothGatt g = gatt;
        BluetoothGattCharacteristic ch = eyevueWriteChar;
        if (g == null || ch == null) {
            synchronized (eyevueOutbox) {
                eyevueWriting = false;
            }
            Log.w(TAG, "eyevue write skipped: link is not ready");
            return;
        }
        boolean ok = false;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                int status = g.writeCharacteristic(ch, next,
                        BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
                ok = status == android.bluetooth.BluetoothStatusCodes.SUCCESS;
            } else {
                ch.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
                ch.setValue(next);
                ok = g.writeCharacteristic(ch);
            }
        } catch (SecurityException e) {
            Log.w(TAG, "eyevue write denied", e);
        } catch (Exception e) {
            Log.w(TAG, "eyevue write failed", e);
        }
        if (!ok) {
            Log.w(TAG, "eyevue writeCharacteristic returned false");
            synchronized (eyevueOutbox) {
                eyevueWriting = false;
            }
            return;
        }
        handler.removeCallbacks(eyevueWriteTimeout);
        handler.postDelayed(eyevueWriteTimeout, EYEVUE_WRITE_TIMEOUT_MS);
    }

    private void completeLink(boolean ready, String message) {
        handler.removeCallbacks(connectTimeout);
        LinkListener listener = pendingLink;
        pendingLink = null;
        if (listener != null) {
            listener.onLink(ready, message);
        }
    }

    private void report(String extra) {
        StringBuilder builder = new StringBuilder();
        builder.append(deviceName == null || deviceName.isEmpty() ? "안경" : deviceName);
        builder.append(" · ").append(extra);
        if (batteryPercent != null) {
            builder.append(" · 배터리 ").append(batteryPercent).append("%");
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
        notifyChar = null;
        writeChar = null;
        eyevueReady = false;
        eyevueFamily = false;
        eyevueStartupPending = false;
        eyevueWriteChar = null;
        eyevueNotifyChar = null;
        eyevuePhotoChar = null;
        eyevueDecoder.reset();
        handler.removeCallbacks(eyevueWriteTimeout);
        synchronized (eyevueOutbox) {
            eyevueOutbox.clear();
            eyevueWriting = false;
        }
        synchronized (notifyQueue) {
            notifyQueue.clear();
            notifyPumping = false;
        }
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

    /** 화면이 닫힐 때. 사진을 찍는 중이면 연결과 알림 수신은 그대로 둔다. */
    public void destroy() {
        stopScan();
        unregisterDiscovery();
        handler.removeCallbacks(connectTimeout);
        pendingLink = null;
        listeners.clear();
        if (!GlassesCamera.isBusy()) {
            notifyListener = null;
            eyevuePhotoListener = null;
            closeGatt();
        }
    }
}
