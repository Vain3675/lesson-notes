package com.lessonnotes.app;

import android.app.Activity;
import android.os.Bundle;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Arrays;
import java.util.List;

public class SettingsActivity extends Activity {
    private RecBar recBar;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_settings);
        recBar = new RecBar(this);

        EditText apiKey = findViewById(R.id.apiKey);
        EditText groqKey = findViewById(R.id.groqKey);
        EditText customModel = findViewById(R.id.customModel);
        EditText language = findViewById(R.id.language);
        Spinner model = findViewById(R.id.model);
        Spinner style = findViewById(R.id.style);

        model.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, Prefs.MODEL_NAMES));
        style.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, Prefs.STYLES));

        int custom = Prefs.MODEL_IDS.length;
        if (b == null) {
            apiKey.setText(Prefs.apiKey(this));
            groqKey.setText(Prefs.groqKey(this));
            language.setText(Prefs.language(this));
            style.setSelection(Prefs.style(this));
            int idx = Arrays.asList(Prefs.MODEL_IDS).indexOf(Prefs.model(this));
            model.setSelection(idx < 0 ? custom : idx);
            if (idx < 0) customModel.setText(Prefs.model(this));
        }
        model.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                customModel.setVisibility(pos == custom ? View.VISIBLE : View.GONE);
            }
            @Override public void onNothingSelected(AdapterView<?> p) {}
        });

        List<Store.Lesson> lessons = Store.all(this);
        double total = 0;
        for (Store.Lesson l : lessons) total += l.costUsd;
        ((TextView) findViewById(R.id.spent)).setText("Claude has cost about " + Ui.money(total).replace("≈ ", "")
                + " across your " + lessons.size() + (lessons.size() == 1 ? " lesson" : " lessons")
                + ". This is an estimate from Anthropic's list prices; your bill at console.anthropic.com is exact.");

        findViewById(R.id.back).setOnClickListener(v -> finish());
        findViewById(R.id.save).setOnClickListener(v -> {
            int pos = model.getSelectedItemPosition();
            String modelId = pos == custom ? customModel.getText().toString().trim() : Prefs.MODEL_IDS[pos];
            if (modelId.isEmpty()) {
                Toast.makeText(this, "Enter a model ID or pick a model from the list.", Toast.LENGTH_LONG).show();
                return;
            }
            try {
                Prefs.setApiKey(this, apiKey.getText().toString().trim());
                Prefs.setGroqKey(this, groqKey.getText().toString().trim());
            } catch (Exception e) {
                Toast.makeText(this, "Could not store the API key securely on this phone.", Toast.LENGTH_LONG).show();
                return;
            }
            Prefs.setModel(this, modelId);
            Prefs.setStyle(this, style.getSelectedItemPosition());
            Prefs.setLanguage(this, language.getText().toString().trim());
            Toast.makeText(this, "Saved", Toast.LENGTH_SHORT).show();
            finish();
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        recBar.resume();
    }

    @Override
    protected void onPause() {
        super.onPause();
        recBar.pause();
    }
}
