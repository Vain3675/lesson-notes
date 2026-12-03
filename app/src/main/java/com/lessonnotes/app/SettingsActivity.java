package com.lessonnotes.app;

import android.app.Activity;
import android.os.Bundle;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Arrays;
import java.util.List;

public class SettingsActivity extends Activity {
    private static final String[] ENGINES = {Prefs.ENGINE_LOCAL, Prefs.ENGINE_GROQ, Prefs.ENGINE_PHONE};
    private static final String[] ENGINE_NAMES = {
            "Whisper on this phone (free, private)", "Whisper via Groq (free key, most accurate)", "Phone's built-in recognition"};

    private RecBar recBar;
    private Spinner engine, whisperModel;
    private EditText language;
    private TextView modelStatus;
    private Button downloadButton;
    private boolean downloading;
    private final boolean[] cancel = {false};

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_settings);
        recBar = new RecBar(this);

        EditText apiKey = findViewById(R.id.apiKey);
        EditText groqKey = findViewById(R.id.groqKey);
        EditText customModel = findViewById(R.id.customModel);
        language = findViewById(R.id.language);
        Spinner model = findViewById(R.id.model);
        Spinner style = findViewById(R.id.style);
        engine = findViewById(R.id.engine);
        whisperModel = findViewById(R.id.whisperModel);
        modelStatus = findViewById(R.id.modelStatus);
        downloadButton = findViewById(R.id.downloadModel);

        model.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, Prefs.MODEL_NAMES));
        style.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, Prefs.STYLES));
        engine.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, ENGINE_NAMES));
        String[] sizeNames = WhisperLocal.SIZE_NAMES.clone();
        int rec = Arrays.asList(WhisperLocal.SIZES).indexOf(Device.recommendedModel(this));
        if (rec >= 0) sizeNames[rec] += " (recommended for this phone)";
        whisperModel.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, sizeNames));
        findViewById(R.id.battery).setOnClickListener(v -> {
            try {
                startActivity(new android.content.Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
                Toast.makeText(this, "Find Lesson Notes and choose \"Don't optimise\" or \"Unrestricted\".", Toast.LENGTH_LONG).show();
            } catch (RuntimeException e) {
                Toast.makeText(this, "Open your phone's battery settings and set Lesson Notes to Unrestricted.", Toast.LENGTH_LONG).show();
            }
        });

        int custom = Prefs.MODEL_IDS.length;
        apiKey.setText(Prefs.apiKey(this));
        groqKey.setText(Prefs.groqKey(this));
        language.setText(Prefs.language(this));
        style.setSelection(Prefs.style(this));
        int idx = Arrays.asList(Prefs.MODEL_IDS).indexOf(Prefs.model(this));
        model.setSelection(idx < 0 ? custom : idx);
        if (idx < 0) customModel.setText(Prefs.model(this));
        engine.setSelection(Math.max(0, Arrays.asList(ENGINES).indexOf(Prefs.engine(this))));
        whisperModel.setSelection(WhisperLocal.sizeIndex(this));

        model.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                customModel.setVisibility(pos == custom ? View.VISIBLE : View.GONE);
            }
            @Override public void onNothingSelected(AdapterView<?> p) {}
        });
        engine.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                showEngine();
            }
            @Override public void onNothingSelected(AdapterView<?> p) {}
        });
        whisperModel.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                if (!downloading) {
                    Prefs.setWhisperModel(SettingsActivity.this, WhisperLocal.SIZES[pos]);
                    showModel();
                }
            }
            @Override public void onNothingSelected(AdapterView<?> p) {}
        });
        downloadButton.setOnClickListener(v -> {
            if (downloading) cancel[0] = true;
            else download();
        });

        List<Store.Lesson> lessons = Store.all(this);
        double total = 0;
        for (Store.Lesson l : lessons) total += l.costUsd;
        ((TextView) findViewById(R.id.spent)).setText("Claude has cost about " + Ui.money(total).replace("≈ ", "")
                + " across your " + lessons.size() + (lessons.size() == 1 ? " lesson" : " lessons")
                + ". This is an estimate from Anthropic's list prices; your bill at console.anthropic.com is exact. Transcription is free.");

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
                Toast.makeText(this, "Could not store the API keys securely on this phone.", Toast.LENGTH_LONG).show();
                return;
            }
            Prefs.setModel(this, modelId);
            Prefs.setStyle(this, style.getSelectedItemPosition());
            Prefs.setLanguage(this, language.getText().toString().trim());
            Prefs.setEngine(this, ENGINES[engine.getSelectedItemPosition()]);
            Toast.makeText(this, "Saved", Toast.LENGTH_SHORT).show();
            finish();
        });
        showEngine();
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

    @Override
    protected void onDestroy() {
        super.onDestroy();
        cancel[0] = true;
    }

    private void showEngine() {
        String e = ENGINES[engine.getSelectedItemPosition()];
        findViewById(R.id.localGroup).setVisibility(Prefs.ENGINE_LOCAL.equals(e) ? View.VISIBLE : View.GONE);
        findViewById(R.id.groqGroup).setVisibility(Prefs.ENGINE_GROQ.equals(e) ? View.VISIBLE : View.GONE);
        findViewById(R.id.phoneHelp).setVisibility(Prefs.ENGINE_PHONE.equals(e) ? View.VISIBLE : View.GONE);
        if (Prefs.ENGINE_LOCAL.equals(e)) showModel();
    }

    private void showModel() {
        if (downloading) return;
        // The English-only model is chosen from the language box, so save it before checking the file.
        Prefs.setLanguage(this, language.getText().toString().trim());
        if (!WhisperLocal.supported()) {
            modelStatus.setText("This phone's processor is too old for on-phone Whisper. Choose Groq or the built-in recognition instead.");
            downloadButton.setVisibility(View.GONE);
            return;
        }
        downloadButton.setVisibility(View.VISIBLE);
        String ram = "This phone has " + Math.round(Device.totalRamMb(this) / 1024.0) + " GB of memory and "
                + Device.bigCores() + " fast cores.";
        if (WhisperLocal.modelReady(this)) {
            modelStatus.setText("✓ Downloaded and ready. " + ram);
            downloadButton.setText("Download again");
        } else {
            modelStatus.setText("Not downloaded yet. It's a one-time " + WhisperLocal.sizeMb(this) + " MB download; Wi-Fi is best. "
                    + "You can also download it when you first record. " + ram);
            downloadButton.setText("Download model (" + WhisperLocal.sizeMb(this) + " MB)");
        }
    }

    private void download() {
        Prefs.setLanguage(this, language.getText().toString().trim());
        downloading = true;
        cancel[0] = false;
        whisperModel.setEnabled(false);
        downloadButton.setText("Cancel download");
        modelStatus.setText("Starting the download…");
        Bg.run(() -> {
            String result;
            try {
                WhisperLocal.download(this, new WhisperLocal.Progress() {
                    @Override public void update(long done, long total) {
                        Bg.ui(() -> modelStatus.setText("Downloading… " + (done / (1024 * 1024)) + " of "
                                + (total > 0 ? total / (1024 * 1024) : "?") + " MB"));
                    }
                    @Override public boolean cancelled() { return cancel[0]; }
                });
                result = null;
            } catch (Exception e) {
                result = cancel[0] ? null : Ui.errorText(e);
            }
            String error = result;
            Bg.ui(() -> {
                if (isDestroyed()) return;
                downloading = false;
                whisperModel.setEnabled(true);
                showModel();
                if (error != null) modelStatus.setText(error);
            });
        });
    }
}
