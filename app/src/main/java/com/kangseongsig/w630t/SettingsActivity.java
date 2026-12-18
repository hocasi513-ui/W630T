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
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.SwitchCompat;

import com.google.android.material.textfield.TextInputEditText;

public class SettingsActivity extends AppCompatActivity implements GlassesBle.Listener {

    private static final String TAG = "SettingsActivity";

    private TextInputEditText keyInput;
    private Spinner modelSpinner;
    private EditText customModelInput;
    private EditText promptInput;
    private SwitchCompat routeGlassesSwitch;
    private SwitchCompat readNotificationsSwitch;
    private SwitchCompat voiceCommandsSwitch;
    private TextView glassesInfo;

    private GlassesBle glassesBle;
    private String[] modelOptions;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);

        keyInput = findViewById(R.id.keyInput);
        modelSpinner = findViewById(R.id.modelSpinner);
        customModelInput = findViewById(R.id.customModelInput);
        promptInput = findViewById(R.id.promptInput);
        routeGlassesSwitch = findViewById(R.id.routeGlassesSwitch);
        readNotificationsSwitch = findViewById(R.id.readNotificationsSwitch);
        voiceCommandsSwitch = findViewById(R.id.voiceCommandsSwitch);
        glassesInfo = findViewById(R.id.glassesInfo);

        glassesBle = GlassesBle.get(this);

        modelOptions = getResources().getStringArray(R.array.models);
        setupModelSpinner();

        keyInput.setText(Prefs.apiKey(this));
        promptInput.setText(Prefs.systemPrompt(this));
        routeGlassesSwitch.setChecked(Prefs.routeGlasses(this));
        readNotificationsSwitch.setChecked(Prefs.readNotifications(this));
        voiceCommandsSwitch.setChecked(Prefs.voiceCommands(this));
        selectModel(Prefs.model(this));
        updateGlassesInfo();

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

        Prefs.setApiKey(this, key);
        Prefs.setModel(this, model);
        Prefs.setSystemPrompt(this, prompt);
        Prefs.setRouteGlasses(this, routeGlassesSwitch.isChecked());
        Prefs.setReadNotifications(this, readNotificationsSwitch.isChecked());
        Prefs.setVoiceCommands(this, voiceCommandsSwitch.isChecked());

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
    }

    @Override
    public void onNote(String text) {
        setInfo(text);
        updateGlassesInfoLater();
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
