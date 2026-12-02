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

public class SettingsActivity extends Activity {
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_settings);

        EditText apiKey = findViewById(R.id.apiKey);
        EditText customModel = findViewById(R.id.customModel);
        EditText language = findViewById(R.id.language);
        EditText server = findViewById(R.id.server);
        TextView usage = findViewById(R.id.usage);
        if (!BuildConfig.SERVER_URL.isEmpty()) server.setHint("Built-in server");
        Spinner model = findViewById(R.id.model);
        Spinner style = findViewById(R.id.style);

        model.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, Prefs.MODEL_NAMES));
        style.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, Prefs.STYLES));

        int custom = Prefs.MODEL_IDS.length;
        if (b == null) {
            apiKey.setText(Prefs.apiKey(this));
            language.setText(Prefs.language(this));
            server.setText(Prefs.serverOverride(this));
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

        if (Prefs.cloud(this)) {
            // Show this month's usage from the server.
            new Thread(() -> {
                String text;
                try {
                    text = new CloudClient(this).usage();
                } catch (Exception e) {
                    text = "Could not reach the server: " + e.getMessage();
                }
                String t = text;
                runOnUiThread(() -> usage.setText(t));
            }).start();
        }

        findViewById(R.id.back).setOnClickListener(v -> finish());
        findViewById(R.id.save).setOnClickListener(v -> {
            int pos = model.getSelectedItemPosition();
            String modelId = pos == custom ? customModel.getText().toString().trim() : Prefs.MODEL_IDS[pos];
            String serverUrl = server.getText().toString().trim();
            if (!serverUrl.isEmpty() && !serverUrl.startsWith("https://")) {
                Toast.makeText(this, "The server address must start with https://", Toast.LENGTH_LONG).show();
                return;
            }
            if (modelId.isEmpty()) {
                Toast.makeText(this, "Enter a model ID or pick a model from the list.", Toast.LENGTH_LONG).show();
                return;
            }
            try {
                Prefs.setApiKey(this, apiKey.getText().toString().trim());
            } catch (Exception e) {
                Toast.makeText(this, "Could not store the API key securely on this phone.", Toast.LENGTH_LONG).show();
                return;
            }
            Prefs.setModel(this, modelId);
            Prefs.setStyle(this, style.getSelectedItemPosition());
            Prefs.setLanguage(this, language.getText().toString().trim());
            Prefs.setServerUrl(this, serverUrl);
            Toast.makeText(this, "Saved", Toast.LENGTH_SHORT).show();
            finish();
        });
    }
}
