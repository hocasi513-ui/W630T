package com.kangseongsig.w630t;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;
import android.util.Log;

import androidx.core.content.ContextCompat;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * W630T(HeyCyan 계열) 안경의 BLE 상태 확인과 블루투스 클래식 페어링을 담당한다.
 *
 * HeyCyan 계열 안경은 BLE 서비스 de5bf728-d711-4e47-af26-65e3012a5dc7 을 광고/노출한다.
 * 이 앱은 상태 확인(연결 여부, 배터리, 펌웨어)만 하고, 소리는 블루투스 통화(HFP) 경로로 보낸다.
 * 배터리·펌웨어는 표준 GATT 서비스(Battery 0x180F, Device Information 0x180A)가 있을 때만 읽는다.
 */
public class GlassesBle {

    private static final String TAG = "GlassesBle";

    public interface Listener {
        void onScan(boolean scanning);

        void onStatus(String summary);

        void onNote(String text);
    }

    public static final UUID SERVICE_HEYCYAN =
            UUID.fromString("de5bf728-d711-4e47-af26-65e3012a5dc7");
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

    private final Context context;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private BluetoothAdapter adapter;
    private BluetoothLeScanner scanner;
    private BluetoothGatt gatt;
    private Listener listener;

    private Integer batteryPercent = null;
    private String firmware = null;
    private String model = null;
    private String deviceName = null;

    private boolean receiverRegistered = false;

    private final Runnable stopScanRunnable = new Runnable() {
        @Override
        public void run() {
            stopScan();
        }
    };

    public GlassesBle(Context context) {
        this.context = context.getApplicationContext();
    }

    public static boolean looksLikeGlasses(String name) {
        if (name == null) {
            return false;
        }
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.contains("w630") || lower.contains("heycyan") || lower.contains("prism")
                || lower.contains("aqc");
    }

    private BluetoothAdapter adapter() {
        BluetoothManager manager =
                (BluetoothManager) context.getSystemService(Context.BLUETOOTH_SERVICE);
        adapter = manager != null ? manager.getAdapter() : null;
        return adapter;
    }

    public void startScan(Listener listener) {
        this.listener = listener;
        BluetoothAdapter bt = adapter();
        if (bt == null || !bt.isEnabled()) {
            listener.onNote("블루투스가 꺼져 있습니다. 블루투스를 켜 주세요.");
            return;
        }
        try {
            scanner = bt.getBluetoothLeScanner();
        } catch (SecurityException e) {
            scanner = null;
        }
        if (scanner == null) {
            listener.onNote("블루투스 검색을 시작할 수 없습니다. 권한을 확인해 주세요.");
            return;
        }

        List<ScanFilter> filters = new ArrayList<>();
        filters.add(new ScanFilter.Builder()
                .setServiceUuid(new ParcelUuid(SERVICE_HEYCYAN))
                .build());
        filters.add(new ScanFilter.Builder().setDeviceName("W630T").build());
        ScanSettings settings = new ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .build();

        try {
            scanner.startScan(filters, settings, scanCallback);
        } catch (SecurityException e) {
            listener.onNote("블루투스 검색 권한이 없습니다.");
            return;
        }
        listener.onScan(true);
        handler.postDelayed(stopScanRunnable, 12_000L);
    }

    @android.annotation.SuppressLint("MissingPermission")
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
        if (listener != null) {
            listener.onScan(false);
        }
    }

    private final ScanCallback scanCallback = new ScanCallback() {
        @Override
        public void onScanResult(int callbackType, ScanResult result) {
            if (result == null || result.getDevice() == null) {
                return;
            }
            BluetoothDevice device = result.getDevice();
            String name = safeName(device);
            boolean glasses = looksLikeGlasses(name);
            Log.i(TAG, "scan result: " + name + " " + safeAddress(device) + " glasses=" + glasses);
            if (!glasses) {
                return;
            }
            Prefs.setGlasses(context, name, safeAddress(device));
            stopScan();
            if (listener != null) {
                listener.onNote("안경을 찾았습니다: " + name + " (" + safeAddress(device) + ")");
            }
            connect(device);
        }

        @Override
        public void onScanFailed(int errorCode) {
            Log.w(TAG, "scan failed: " + errorCode);
            if (listener != null) {
                listener.onNote("블루투스 검색 실패 (코드 " + errorCode + ")");
                listener.onScan(false);
            }
        }
    };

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
        try {
            gatt = device.connectGatt(context, false, gattCallback);
        } catch (SecurityException e) {
            Log.w(TAG, "connectGatt denied", e);
        }
    }

    private final BluetoothGattCallback gattCallback = new BluetoothGattCallback() {
        @Override
        public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
            Log.i(TAG, "gatt state " + newState + " status " + status);
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                try {
                    g.discoverServices();
                } catch (SecurityException e) {
                    Log.w(TAG, "discoverServices denied", e);
                }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                report("안경 BLE 연결이 끊겼습니다");
            }
        }

        @Override
        public void onServicesDiscovered(BluetoothGatt g, int status) {
            boolean heyCyan = g.getService(SERVICE_HEYCYAN) != null;
            Log.i(TAG, "services discovered, heycyan service=" + heyCyan);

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
            report("안경 BLE 연결됨" + (heyCyan ? " (HeyCyan 서비스 확인)" : ""));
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
    };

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
                if (listener != null) {
                    listener.onStatus(summary);
                }
            }
        });
    }

    /**
     * 블루투스 클래식(BR/EDR) 페어링. 안경 소리를 폰이 통화 기기로 쓰려면 이 페어링이 필요하다.
     * 기존 앱(Prism Pro 등)으로 한 번 페어링한 적이 있으면 이미 목록에 있다.
     */
    public void startClassicPairing(Listener listener) {
        this.listener = listener;
        BluetoothAdapter bt = adapter();
        if (bt == null || !bt.isEnabled()) {
            listener.onNote("블루투스가 꺼져 있습니다.");
            return;
        }

        String bonded = AudioRouter.bondedGlassesSummary(context);
        if (bonded != null && !bonded.isEmpty()) {
            listener.onNote("이미 페어링된 안경: " + bonded);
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
            listener.onNote(started
                    ? "블루투스 기기를 찾는 중입니다. 안경 전원을 켜 두세요."
                    : "블루투스 검색을 시작하지 못했습니다.");
        } catch (SecurityException e) {
            listener.onNote("블루투스 권한이 없습니다.");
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
                if (listener != null) {
                    listener.onNote("블루투스 검색이 끝났습니다. 안경이 보이지 않으면 다시 시도해 주세요.");
                }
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
                if (listener != null) {
                    listener.onNote("페어링 요청을 보냈습니다: " + name + " — 폰 화면의 확인 창을 눌러 주세요.");
                }
            } catch (SecurityException e) {
                if (listener != null) {
                    listener.onNote("페어링 권한이 없습니다.");
                }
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

    @android.annotation.SuppressLint("MissingPermission")
    public void closeGatt() {
        BluetoothGatt g = gatt;
        gatt = null;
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

    public void destroy() {
        stopScan();
        unregisterDiscovery();
        closeGatt();
        handler.removeCallbacksAndMessages(null);
        listener = null;
    }
}
