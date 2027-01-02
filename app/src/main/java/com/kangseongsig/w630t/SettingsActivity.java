package com.kangseongsig.w630t;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.SwitchCompat;
import androidx.core.content.ContextCompat;

import com.google.android.material.textfield.TextInputEditText;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class SettingsActivity extends AppCompatActivity implements GlassesBle.Listener {

    private static final String TAG = "SettingsActivity";

    private TextInputEditText keyInput;
    /** 1.0.4 — 무료·유료 API 모드 선택과 모드별 선택 키. */
    private Spinner apiModeSpinner;
    private TextInputEditText freeKeyInput;
    private TextInputEditText paidKeyInput;
    private Spinner modelSpinner;
    private EditText customModelInput;
    private EditText promptInput;
    private Spinner wakeSpinner;
    private EditText customWakeInput;
    private String[] wakeOptions;
    private String[] wakeIds;
    private SwitchCompat routeGlassesSwitch;
    private SwitchCompat readNotificationsSwitch;
    private SwitchCompat voiceCommandsSwitch;
    private SwitchCompat saveGallerySwitch;
    /** 1.0.14 — 물리 버튼 자동 저장(기본 켜짐) 스위치·진단 글. */
    private SwitchCompat shutterAutoSaveSwitch;
    private TextView shutterAutoSaveNote;
    /** 0.8.2 — 가져온 뒤 안경 메모리 비우기(기본 꺼짐). */
    private SwitchCompat clearAfterImportSwitch;
    /** 0.9.11 — AI 말 중에도 마이크 열기(풀듀플렉스, 기본 꺼짐 = 에코 차단). */
    private SwitchCompat fullDuplexSwitch;
    private TextView glassesInfo;
    private LinearLayout glassesCandidates;
    private final Map<String, String> foundGlasses = new LinkedHashMap<>();
    private boolean candidatesLabelAdded = false;

    private GlassesBle glassesBle;
    private String[] modelOptions;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);
        AppExit.attach(this);

        keyInput = findViewById(R.id.keyInput);
        apiModeSpinner = findViewById(R.id.apiModeSpinner);
        freeKeyInput = findViewById(R.id.freeKeyInput);
        paidKeyInput = findViewById(R.id.paidKeyInput);
        modelSpinner = findViewById(R.id.modelSpinner);
        customModelInput = findViewById(R.id.customModelInput);
        promptInput = findViewById(R.id.promptInput);
        wakeSpinner = findViewById(R.id.wakeSpinner);
        customWakeInput = findViewById(R.id.customWakeInput);
        routeGlassesSwitch = findViewById(R.id.routeGlassesSwitch);
        readNotificationsSwitch = findViewById(R.id.readNotificationsSwitch);
        voiceCommandsSwitch = findViewById(R.id.voiceCommandsSwitch);
        saveGallerySwitch = findViewById(R.id.saveGallerySwitch);
        shutterAutoSaveSwitch = findViewById(R.id.shutterAutoSaveSwitch);
        shutterAutoSaveNote = findViewById(R.id.shutterAutoSaveNote);
        clearAfterImportSwitch = findViewById(R.id.clearAfterImportSwitch);
        fullDuplexSwitch = findViewById(R.id.fullDuplexSwitch);
        glassesInfo = findViewById(R.id.glassesInfo);
        glassesCandidates = findViewById(R.id.glassesCandidates);

        glassesBle = GlassesBle.get(this);

        modelOptions = getResources().getStringArray(R.array.models);
        setupModelSpinner();
        wakeOptions = getResources().getStringArray(R.array.wake_word_presets);
        wakeIds = getResources().getStringArray(R.array.wake_word_ids);
        setupWakeSpinner();

        // 1.0.4 — 무료·유료 API 모드 선택 + 모드별 선택 키(비워 두면 기본 키 사용).
        if (apiModeSpinner != null) {
            setupApiModeSpinner();
        }
        if (freeKeyInput != null) {
            freeKeyInput.setText(ApiModePrefs.freeApiKey(this));
        }
        if (paidKeyInput != null) {
            paidKeyInput.setText(ApiModePrefs.paidApiKey(this));
        }

        keyInput.setText(Prefs.apiKey(this));
        promptInput.setText(Prefs.systemPrompt(this));
        routeGlassesSwitch.setChecked(Prefs.routeGlasses(this));
        readNotificationsSwitch.setChecked(Prefs.readNotifications(this));
        voiceCommandsSwitch.setChecked(Prefs.voiceCommands(this));
        if (saveGallerySwitch != null) {
            saveGallerySwitch.setChecked(Prefs.saveGallery(this));
        }
        if (shutterAutoSaveSwitch != null) {
            shutterAutoSaveSwitch.setChecked(Prefs.shutterAutoSave(this));
        }
        if (clearAfterImportSwitch != null) {
            clearAfterImportSwitch.setChecked(Prefs.clearAfterImport(this));
        }
        if (fullDuplexSwitch != null) {
            fullDuplexSwitch.setChecked(Prefs.fullDuplex(this));
        }
        selectModel(Prefs.model(this));
        selectWakeWord(Prefs.wakeWordId(this), Prefs.wakeWordCustom(this));
        updateGlassesInfo();
        updateShutterAutoSaveNote();

        findViewById(R.id.openNotificationSettingsButton).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openNotificationAccessSettings();
            }
        });

        findViewById(R.id.openKeyPageButton).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(Prefs.GEMINI_KEY_PAGE)));
                } catch (Exception e) {
                    Toast.makeText(SettingsActivity.this, Prefs.GEMINI_KEY_PAGE,
                            Toast.LENGTH_LONG).show();
                }
            }
        });

        Button scanButton = findViewById(R.id.scanButton);
        scanButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                glassesInfo.setText(R.string.settings_scanning);
                glassesBle.startScan(SettingsActivity.this);
            }
        });

        Button pairButton = findViewById(R.id.pairButton);
        pairButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                glassesInfo.setText(R.string.settings_pairing);
                glassesBle.startClassicPairing(SettingsActivity.this);
            }
        });

        Button saveButton = findViewById(R.id.saveButton);
        saveButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                save();
            }
        });
    }

    @Override
    protected void onDestroy() {
        AppExit.detach(this);
        if (glassesBle != null) {
            glassesBle.destroy();
        }
        super.onDestroy();
    }

    /**
     * 모델 목록을 스피너에 붙인다.
     * item_spinner_selected 의 최상위 뷰는 LinearLayout 이라서 ArrayAdapter 에
     * 글자를 넣을 TextView id(@android:id/text1)를 함께 넘겨야 한다.
     * (레이아웃만 넘기면 "ArrayAdapter requires the resource ID to be a TextView" 로 죽는다)
     */
    private void setupModelSpinner() {
        ArrayAdapter<String> adapter;
        try {
            adapter = new ArrayAdapter<>(this,
                    R.layout.item_spinner_selected, android.R.id.text1, modelOptions);
            adapter.setDropDownViewResource(R.layout.item_spinner_dropdown);
        } catch (Throwable error) {
            // 목록을 꾸미지 못해도 설정 화면은 살아 있게 둔다.
            Log.e(TAG, "모델 목록을 만들지 못했습니다", error);
            CrashLog.record(this, error);
            adapter = new ArrayAdapter<>(this,
                    android.R.layout.simple_spinner_item, modelOptions);
        }
        modelSpinner.setAdapter(adapter);
        modelSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                boolean custom = position == modelOptions.length - 1;
                customModelInput.setVisibility(custom ? View.VISIBLE : View.GONE);
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
    }

    private void selectModel(String model) {
        for (int i = 0; i < modelOptions.length - 1; i++) {
            if (modelOptions[i].equalsIgnoreCase(model)) {
                modelSpinner.setSelection(i);
                customModelInput.setVisibility(View.GONE);
                return;
            }
        }
        modelSpinner.setSelection(modelOptions.length - 1);
        customModelInput.setVisibility(View.VISIBLE);
        customModelInput.setText(model);
    }

    /** 0.7.0 — 호출어 프리셋 5종 + 직접 입력 스피너. */
    private void setupWakeSpinner() {
        ArrayAdapter<String> adapter;
        try {
            adapter = new ArrayAdapter<>(this,
                    R.layout.item_spinner_selected, android.R.id.text1, wakeOptions);
            adapter.setDropDownViewResource(R.layout.item_spinner_dropdown);
        } catch (Throwable error) {
            Log.e(TAG, "호출어 목록을 만들지 못했습니다", error);
            CrashLog.record(this, error);
            adapter = new ArrayAdapter<>(this,
                    android.R.layout.simple_spinner_item, wakeOptions);
        }
        wakeSpinner.setAdapter(adapter);
        wakeSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                boolean custom = position == wakeOptions.length - 1;
                customWakeInput.setVisibility(custom ? View.VISIBLE : View.GONE);
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
    }

    private void selectWakeWord(String id, String custom) {
        if (wakeIds == null || wakeIds.length == 0) {
            return;
        }
        int index = wakeIds.length - 1;
        for (int i = 0; i < wakeIds.length; i++) {
            if (wakeIds[i].equals(id)) {
                index = i;
                break;
            }
        }
        wakeSpinner.setSelection(index);
        if (WakeWordPresets.CUSTOM_ID.equals(wakeIds[index])) {
            customWakeInput.setVisibility(View.VISIBLE);
            customWakeInput.setText(custom == null ? "" : custom);
        } else {
            customWakeInput.setVisibility(View.GONE);
        }
    }

    /** 1.0.4 — 무료 API / 유료 API 모드 선택 스피너. */
    private void setupApiModeSpinner() {
        String[] modes = getResources().getStringArray(R.array.api_modes);
        ArrayAdapter<String> adapter;
        try {
            adapter = new ArrayAdapter<>(this,
                    R.layout.item_spinner_selected, android.R.id.text1, modes);
            adapter.setDropDownViewResource(R.layout.item_spinner_dropdown);
        } catch (Throwable error) {
            Log.e(TAG, "API 모드 목록을 만들지 못했습니다", error);
            adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, modes);
        }
        apiModeSpinner.setAdapter(adapter);
        apiModeSpinner.setSelection(ApiModePrefs.isPaid(this) ? 1 : 0);
    }

    private void save() {
        String key = keyInput.getText() == null ? "" : keyInput.getText().toString().trim();
        if (key.isEmpty()) {
            Toast.makeText(this, R.string.settings_key_required, Toast.LENGTH_LONG).show();
            return;
        }
        int position = modelSpinner.getSelectedItemPosition();
        String model;
        if (position < 0 || position >= modelOptions.length) {
            model = Prefs.DEFAULT_MODEL;
        } else if (position == modelOptions.length - 1) {
            String custom = customModelInput.getText() == null
                    ? "" : customModelInput.getText().toString().trim();
            model = custom.isEmpty() ? Prefs.DEFAULT_MODEL : custom;
        } else {
            model = modelOptions[position];
        }

        String prompt = promptInput.getText() == null
                ? "" : promptInput.getText().toString().trim();

        // 0.7.0 — 호출어 선택값 읽기·검증.
        int wakePos = wakeSpinner.getSelectedItemPosition();
        if (wakePos < 0 || wakePos >= wakeIds.length) {
            wakePos = 0;
        }
        String wakeId = wakeIds[wakePos];
        String wakeCustom = "";
        if (WakeWordPresets.CUSTOM_ID.equals(wakeId)) {
            String raw = customWakeInput.getText() == null
                    ? "" : customWakeInput.getText().toString();
            String normalized = WakeWordPresets.normalizeCustom(raw);
            if (normalized.isEmpty()) {
                Toast.makeText(this, R.string.settings_wake_custom_empty, Toast.LENGTH_LONG).show();
                return;
            }
            List<String> unknown = WakeWordPresets.unknownWords(this, normalized);
            if (!unknown.isEmpty()) {
                Toast.makeText(this,
                        getString(R.string.settings_wake_custom_unknown,
                                android.text.TextUtils.join(", ", unknown)),
                        Toast.LENGTH_LONG).show();
                return;
            }
            wakeCustom = normalized;
        }

        Prefs.setApiKey(this, key);
        Prefs.setModel(this, model);
        Prefs.setSystemPrompt(this, prompt);

        // 1.0.4 — 무료·유료 API 모드와 모드별 선택 키(비워 두면 위 기본 키로 폴백).
        if (freeKeyInput != null) {
            String freeKey = freeKeyInput.getText() == null
                    ? "" : freeKeyInput.getText().toString().trim();
            ApiModePrefs.setFreeApiKey(this, freeKey);
        }
        if (paidKeyInput != null) {
            String paidKey = paidKeyInput.getText() == null
                    ? "" : paidKeyInput.getText().toString().trim();
            ApiModePrefs.setPaidApiKey(this, paidKey);
        }
        if (apiModeSpinner != null) {
            int modePos = apiModeSpinner.getSelectedItemPosition();
            ApiModePrefs.setMode(this, modePos == 1
                    ? ApiModePrefs.MODE_PAID : ApiModePrefs.MODE_FREE);
        }
        Prefs.setWakeWordSelection(this, wakeId, wakeCustom);
        Prefs.setRouteGlasses(this, routeGlassesSwitch.isChecked());
        Prefs.setReadNotifications(this, readNotificationsSwitch.isChecked());
        Prefs.setVoiceCommands(this, voiceCommandsSwitch.isChecked());
        if (saveGallerySwitch != null) {
            Prefs.setSaveGallery(this, saveGallerySwitch.isChecked());
        }
        if (shutterAutoSaveSwitch != null) {
            Prefs.setShutterAutoSave(this, shutterAutoSaveSwitch.isChecked());
        }
        if (clearAfterImportSwitch != null) {
            Prefs.setClearAfterImport(this, clearAfterImportSwitch.isChecked());
        }
        if (fullDuplexSwitch != null) {
            Prefs.setFullDuplex(this, fullDuplexSwitch.isChecked());
        }

        // 호출 대기가 켜져 있으면 서비스가 새 호출어로 바로 다시 듣는다.
        if (Prefs.wakeWord(this)) {
            try {
                Intent refresh = new Intent(this, LiveSessionService.class);
                refresh.setAction(LiveSessionService.ACTION_WAKE_REFRESH);
                startService(refresh);
            } catch (Exception e) {
                Log.w(TAG, "wake refresh failed", e);
            }
        }

        Toast.makeText(this, R.string.settings_saved, Toast.LENGTH_SHORT).show();
        finish();
    }

    /** 안드로이드 설정의 "알림 접근" 목록으로 이동한다. */
    private void openNotificationAccessSettings() {
        try {
            startActivity(new Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"));
        } catch (Exception e) {
            try {
                startActivity(new Intent(android.provider.Settings.ACTION_SETTINGS));
            } catch (Exception ignored) {
                Toast.makeText(this, R.string.settings_open_notification_settings,
                        Toast.LENGTH_LONG).show();
            }
        }
    }

    private void updateGlassesInfo() {
        String name = Prefs.glassesName(this);
        String address = Prefs.glassesAddress(this);
        String bonded = AudioRouter.bondedGlassesSummary(this);
        StringBuilder builder = new StringBuilder();
        if (name == null || name.isEmpty()) {
            builder.append(getString(R.string.settings_glasses_none));
        } else {
            builder.append("안경: ").append(name);
            if (address != null && !address.isEmpty()) {
                builder.append(" (").append(address).append(")");
            }
        }
        if (bonded != null && !bonded.isEmpty()) {
            builder.append("\n블루투스 페어링됨: ").append(bonded);
        } else {
            builder.append("\n블루투스 페어링: 아직 안 됨 — [블루투스 페어링]을 눌러 주세요");
        }
        glassesInfo.setText(builder.toString());
    }

    private void setInfo(final String text) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                glassesInfo.setText(text);
            }
        });
    }

    /**
     * 1.0.14 — 물리 버튼 자동 저장 안내 아래에 최근 받은 비-배터리 0x73 알림과 0x41 카메라 보고를
     * 보여 준다. 물리 버튼을 눌렀는데 아무 일도 없을 때 안경이 무슨 신호를 보내는지 확인하는 용도다.
     */
    private void updateShutterAutoSaveNote() {
        if (shutterAutoSaveNote == null) {
            return;
        }
        String diag = glassesBle == null ? "없음" : glassesBle.recentNotifySummary();
        shutterAutoSaveNote.setText(getString(R.string.settings_shutter_auto_save_note)
                + "\n" + getString(R.string.settings_shutter_diag_prefix) + ": " + diag);
    }

    // ---- GlassesBle.Listener ----

    @Override
    public void onScan(boolean scanning) {
        if (scanning) {
            setInfo(getString(R.string.settings_scanning));
        }
    }

    @Override
    public void onStatus(String summary) {
        setInfo(summary);
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                updateShutterAutoSaveNote();
            }
        });
    }

    @Override
    public void onNote(String text) {
        setInfo(text);
        updateGlassesInfoLater();
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                updateShutterAutoSaveNote();
            }
        });
    }

    @Override
    public void onCandidate(String name, String address) {
        addGlassesCandidate(name, address);
    }

    /** 0.7.0 — 스캔에서 보인 안경을 목록 버튼으로 올린다. 누르면 그 안경으로 등록한다. */
    void addGlassesCandidate(final String name, final String address) {
        if (name == null || name.trim().isEmpty()) {
            return;
        }
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (glassesCandidates == null) {
                    return;
                }
                final String safeAddress = address == null ? "" : address;
                String key = name + "|" + safeAddress;
                if (foundGlasses.containsKey(key)) {
                    return;
                }
                foundGlasses.put(key, safeAddress);
                glassesCandidates.setVisibility(View.VISIBLE);
                if (!candidatesLabelAdded) {
                    candidatesLabelAdded = true;
                    TextView label = new TextView(SettingsActivity.this);
                    label.setText(R.string.settings_glasses_candidates_label);
                    label.setTextColor(ContextCompat.getColor(SettingsActivity.this, R.color.text_secondary));
                    label.setTextSize(12f);
                    glassesCandidates.addView(label);
                }
                Button button = new Button(SettingsActivity.this);
                button.setText(safeAddress.isEmpty()
                        ? name : getString(R.string.settings_glasses_candidate_format, name, safeAddress));
                button.setAllCaps(false);
                button.setTextSize(13f);
                button.setTextColor(ContextCompat.getColor(SettingsActivity.this, R.color.text_primary));
                button.setBackgroundResource(R.drawable.bg_button_secondary);
                button.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        glassesBle.selectGlasses(name, safeAddress);
                        updateGlassesInfo();
                    }
                });
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT);
                params.topMargin = Math.round(6 * getResources().getDisplayMetrics().density);
                glassesCandidates.addView(button, params);
            }
        });
    }

    private void updateGlassesInfoLater() {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                String name = Prefs.glassesName(SettingsActivity.this);
                if (name != null && !name.isEmpty()) {
                    // 안경을 찾은 뒤에는 페어링 안내도 함께 갱신한다.
                    String bonded = AudioRouter.bondedGlassesSummary(SettingsActivity.this);
                    if (bonded != null && !bonded.isEmpty()) {
                        glassesInfo.append("\n블루투스 페어링됨: " + bonded);
                    }
                }
            }
        });
    }
}
