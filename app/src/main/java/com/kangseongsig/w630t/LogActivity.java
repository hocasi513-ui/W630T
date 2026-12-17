package com.kangseongsig.w630t;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.os.Bundle;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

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

        listView = findViewById(R.id.logList);
        emptyText = findViewById(R.id.logEmpty);

        Button deleteAll = findViewById(R.id.deleteAllButton);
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
                android.R.layout.simple_list_item_1, labels);
        listView.setAdapter(adapter);

        boolean empty = notes.isEmpty();
        emptyText.setVisibility(empty ? View.VISIBLE : View.GONE);
        listView.setVisibility(empty ? View.GONE : View.VISIBLE);
    }

    private void showNote(File file) {
        String body = NoteStore.read(file);
        ScrollView scroll = new ScrollView(this);
        TextView text = new TextView(this);
        text.setText(body);
        text.setTextSize(14f);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        text.setPadding(pad, pad, pad, pad);
        scroll.addView(text);

        new AlertDialog.Builder(this)
                .setTitle(NoteStore.title(file))
                .setView(scroll)
                .setPositiveButton(R.string.log_close, null)
                .show();
    }

    private void confirmDeleteAll() {
        new AlertDialog.Builder(this)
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
