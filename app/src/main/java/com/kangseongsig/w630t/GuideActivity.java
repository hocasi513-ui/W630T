package com.kangseongsig.w630t;

import android.os.Bundle;
import android.view.View;
import android.widget.Button;

import androidx.appcompat.app.AppCompatActivity;

/** 처음 쓰는 사람을 위한 단계별 안내. */
public class GuideActivity extends AppCompatActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_guide);
        AppExit.attach(this);

        Button close = findViewById(R.id.guideCloseButton);
        close.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Prefs.setSeenGuide(GuideActivity.this, true);
                finish();
            }
        });
    }
}
