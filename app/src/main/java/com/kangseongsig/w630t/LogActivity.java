package com.kangseongsig.w630t;

import android.content.DialogInterface;
import android.os.Bundle;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.AppCompatButton;
import androidx.core.content.ContextCompat;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/** 저장된 대화 노트 목록. 항목을 누르면 전문을 본다. */
public class LogActivity extends AppCompatActivity {

    private ListView listView;
    private TextView emptyText;
    private final List<File> notes = new ArrayList<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_log);
        AppExit.attach(this);

        listView = findViewById(R.id.logList);
        emptyText = findViewById(R.id.logEmpty);

        AppCompatButton deleteAll = findViewById(R.id.deleteAllButton);
        deleteAll.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmDeleteAll();
            }
        });

        listView.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                if (position >= 0 && position < notes.size()) {
                    showNote(notes.get(position));
                }
            }
        });

        reload();
    }

    private void reload() {
        notes.clear();
        notes.addAll(NoteStore.list(this));

        List<String> labels = new ArrayList<>();
        for (File file : notes) {
            labels.add(NoteStore.title(file));
        }
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this,
                R.layout.item_note, labels);
        listView.setAdapter(adapter);

        boolean empty = notes.isEmpty();
        emptyText.setVisibility(empty ? View.VISIBLE : View.GONE);
        listView.setVisibility(empty ? View.GONE : View.VISIBLE);
    }

    private void showNote(File file) {
        String body = NoteStore.read(file);
        float density = getResources().getDisplayMetrics().density;

        ScrollView scroll = new ScrollView(this);
        scroll.setClipToPadding(false);
        scroll.setPadding((int) (20 * density), (int) (10 * density),
                (int) (20 * density), (int) (4 * density));

        TextView text = new TextView(this);
        text.setText(body);
        text.setTextSize(14f);
        text.setTextColor(ContextCompat.getColor(this, R.color.text_primary));
        text.setLineSpacing(0f, 1.35f);
        scroll.addView(text);

        new MaterialAlertDialogBuilder(this)
                .setTitle(NoteStore.title(file))
                .setView(scroll)
                .setPositiveButton(R.string.log_close, null)
                .show();
    }

    private void confirmDeleteAll() {
        new MaterialAlertDialogBuilder(this)
                .setMessage(R.string.log_delete_all)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        NoteStore.deleteAll(LogActivity.this);
                        reload();
                    }
                })
                .show();
    }
}
