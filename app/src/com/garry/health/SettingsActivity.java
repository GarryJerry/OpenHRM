// SPDX-License-Identifier: GPL-3.0-only
package com.garry.health;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.OutputStream;
import java.util.Locale;

/**
 * Settings screen:
 *   Theme (Follow system / Dark / Light)
 *   User age (optional)
 *   Measurement duration (default 30 s)
 *   Detailed waveform (simple by default)
 *   Diagnostics data
 *   Normal resting pulse/SpO2 reference ranges
 */
public class SettingsActivity extends Activity {
    public static final String EXTRA_DIAGNOSTICS = "diagnostics";

    private static final int REQ_EXPORT = 201;
    private static final int ID_THEME_SYSTEM = 101;
    private static final int ID_THEME_DARK = 102;
    private static final int ID_THEME_LIGHT = 103;

    private int bgColor;
    private int textPrimary;
    private int textSecondary;
    private int accentColor;
    private int cardColor;
    private SharedPreferences prefs;

    private TextView referenceSummary;
    private TextView diagnosticsView;
    private TextView logStatusView;
    private String sensorDiagnostics = "";
    private String currentDiagnosticsText = "";
    private int warningColor;

    @Override
    protected void attachBaseContext(Context newBase) {
        super.attachBaseContext(ThemeHelper.wrapBaseContext(newBase));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ThemeHelper.applyTheme(this);
        super.onCreate(savedInstanceState);

        prefs = ThemeHelper.prefs(this);
        bgColor = ThemeHelper.themeBackground(this);
        textPrimary = ThemeHelper.resolveColor(this, android.R.attr.textColorPrimary, 0xFF000000);
        textSecondary = ThemeHelper.resolveColor(this, android.R.attr.textColorSecondary, 0xFF666666);
        accentColor = ThemeHelper.resolveColor(this, android.R.attr.colorAccent, 0xFF009688);
        boolean dark = ThemeHelper.isDarkColor(bgColor);
        cardColor = ThemeHelper.blend(bgColor, textPrimary, dark ? 0.14f : 0.10f);
        warningColor = dark ? 0xFFFF8A80 : 0xFFC62828;
        ThemeHelper.applySystemBars(this, bgColor, dark);

        setContentView(buildContent());
    }

    private View buildContent() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(bgColor);

        root.addView(buildToolbar());

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        scroll.setVerticalScrollBarEnabled(true);
        int padH = dp(16);
        scroll.setPadding(padH, dp(4), padH, dp(24));
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        scroll.setLayoutParams(scrollLp);

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);

        content.addView(buildThemeCard());
        content.addView(buildAgeCard());
        content.addView(buildDurationCard());
        content.addView(buildWaveformCard());
        content.addView(buildLoggingCard());
        content.addView(buildSensorCard());
        content.addView(buildDiagnosticsCard());
        content.addView(buildReferenceCard());

        scroll.addView(content, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll);
        return root;
    }

    private View buildToolbar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(bgColor);
        bar.setPadding(dp(4), 0, dp(16), 0);
        bar.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(56)));

        ImageButton back = new ImageButton(this);
        back.setImageResource(R.drawable.ic_arrow_back);
        back.setColorFilter(textPrimary);
        back.setBackgroundResource(android.R.drawable.list_selector_background);
        TypedValue tv = new TypedValue();
        if (getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true)) {
            back.setBackgroundResource(tv.resourceId);
        }
        back.setContentDescription(getString(R.string.action_back));
        back.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        bar.addView(back, new LinearLayout.LayoutParams(dp(48), dp(48)));

        TextView title = new TextView(this);
        title.setText(R.string.settings_title);
        title.setTextColor(textPrimary);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        titleLp.setMarginStart(dp(8));
        bar.addView(title, titleLp);
        return bar;
    }

    private LinearLayout newCard(String title) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(14), dp(16), dp(14));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(cardColor);
        bg.setCornerRadius(dp(12));
        card.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        lp.bottomMargin = dp(8);
        card.setLayoutParams(lp);

        TextView header = new TextView(this);
        header.setText(title);
        header.setTextColor(textSecondary);
        header.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        header.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        header.setAllCaps(true);
        header.setLetterSpacing(0.06f);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.bottomMargin = dp(8);
        card.addView(header, hlp);
        return card;
    }

    private TextView bodyText(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(textPrimary);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        tv.setLineSpacing(dp(2), 1f);
        return tv;
    }

    private TextView captionText(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(textSecondary);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tv.setLineSpacing(dp(1), 1f);
        return tv;
    }

    private View buildThemeCard() {
        LinearLayout card = newCard(getString(R.string.settings_theme_title));
        RadioGroup group = new RadioGroup(this);
        group.setOrientation(RadioGroup.VERTICAL);

        String current = ThemeHelper.getTheme(this);
        RadioButton sys = makeRadio(ID_THEME_SYSTEM, getString(R.string.theme_follow_system),
                ThemeHelper.THEME_SYSTEM.equals(current));
        RadioButton dark = makeRadio(ID_THEME_DARK, getString(R.string.theme_dark),
                ThemeHelper.THEME_DARK.equals(current));
        RadioButton light = makeRadio(ID_THEME_LIGHT, getString(R.string.theme_light),
                ThemeHelper.THEME_LIGHT.equals(current));
        group.addView(sys);
        group.addView(dark);
        group.addView(light);
        group.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(RadioGroup g, int checkedId) {
                String value = checkedId == ID_THEME_DARK ? ThemeHelper.THEME_DARK
                        : checkedId == ID_THEME_LIGHT ? ThemeHelper.THEME_LIGHT
                        : ThemeHelper.THEME_SYSTEM;
                if (!value.equals(ThemeHelper.getTheme(SettingsActivity.this))) {
                    prefs.edit().putString(ThemeHelper.KEY_THEME, value).apply();
                    // Recreate so the chosen theme is previewed immediately.
                    recreate();
                }
            }
        });
        card.addView(group);
        return card;
    }

    private RadioButton makeRadio(int id, String text, boolean checked) {
        RadioButton rb = new RadioButton(this);
        rb.setId(id);
        rb.setText(text);
        rb.setChecked(checked);
        rb.setTextColor(textPrimary);
        rb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        rb.setButtonTintList(new ColorStateList(
                new int[][]{
                        new int[]{android.R.attr.state_checked},
                        new int[]{}
                },
                new int[]{accentColor, textSecondary}));
        rb.setPadding(dp(4), dp(8), 0, dp(8));
        return rb;
    }

    private View buildAgeCard() {
        LinearLayout card = newCard(getString(R.string.settings_age_title));
        card.addView(captionText(getString(R.string.settings_age_caption)));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowLp.topMargin = dp(10);
        row.setLayoutParams(rowLp);

        TextView label = bodyText(getString(R.string.settings_age_label));
        LinearLayout.LayoutParams labelLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        row.addView(label, labelLp);

        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setSingleLine(true);
        int initialAge = ThemeHelper.getAge(this);
        input.setText(initialAge >= 0 ? String.valueOf(initialAge) : "");
        input.setSelectAllOnFocus(true);
        input.setTextColor(textPrimary);
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        input.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        input.setContentDescription(getString(R.string.settings_age_cd));
        row.addView(input, new LinearLayout.LayoutParams(dp(72), ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView suffix = bodyText(getString(R.string.settings_age_years));
        LinearLayout.LayoutParams suffixLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        suffixLp.setMarginStart(dp(8));
        row.addView(suffix, suffixLp);
        card.addView(row);

        input.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                String text = s.toString().trim();
                if (text.isEmpty()) {
                    if (ThemeHelper.hasAge(SettingsActivity.this)) {
                        ThemeHelper.clearAge(SettingsActivity.this);
                        updateReferenceSummary();
                        updateDiagnosticsText();
                    }
                    return;
                }
                try {
                    int value = Integer.parseInt(text);
                    if (value < ThemeHelper.MIN_AGE || value > ThemeHelper.MAX_AGE) return;
                    if (ThemeHelper.getAge(SettingsActivity.this) != value) {
                        ThemeHelper.setAge(SettingsActivity.this, value);
                        updateReferenceSummary();
                        updateDiagnosticsText();
                    }
                } catch (NumberFormatException ignored) {
                }
            }
        });
        return card;
    }

    private View buildDurationCard() {
        LinearLayout card = newCard(getString(R.string.settings_duration_title));
        card.addView(captionText(getString(R.string.settings_duration_caption)));

        final TextView value = bodyText(getString(R.string.settings_duration_value,
                ThemeHelper.getDurationSec(this)));
        value.setTextColor(accentColor);
        value.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vlp.topMargin = dp(8);
        card.addView(value, vlp);

        final SeekBar seek = new SeekBar(this);
        int span = ThemeHelper.MAX_DURATION_SEC - ThemeHelper.MIN_DURATION_SEC;
        seek.setMax(span);
        seek.setProgress(ThemeHelper.getDurationSec(this) - ThemeHelper.MIN_DURATION_SEC);
        seek.setProgressTintList(ColorStateList.valueOf(accentColor));
        seek.setThumbTintList(ColorStateList.valueOf(accentColor));
        seek.setContentDescription(getString(R.string.settings_duration_cd));
        card.addView(seek);

        LinearLayout limits = new LinearLayout(this);
        limits.setOrientation(LinearLayout.HORIZONTAL);
        TextView min = captionText(getString(R.string.settings_duration_value,
                ThemeHelper.MIN_DURATION_SEC));
        TextView max = captionText(getString(R.string.settings_duration_value,
                ThemeHelper.MAX_DURATION_SEC));
        LinearLayout.LayoutParams minLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        limits.addView(min, minLp);
        limits.addView(max);
        card.addView(limits);

        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                int seconds = ThemeHelper.MIN_DURATION_SEC + progress;
                value.setText(getString(R.string.settings_duration_value, seconds));
                if (fromUser) {
                    prefs.edit().putInt(ThemeHelper.KEY_DURATION_SEC, seconds).apply();
                    updateDiagnosticsText();
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
            }
        });
        return card;
    }

    private View buildWaveformCard() {
        LinearLayout card = newCard(getString(R.string.settings_waveform_title));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout labels = new LinearLayout(this);
        labels.setOrientation(LinearLayout.VERTICAL);
        labels.addView(bodyText(getString(R.string.settings_waveform_label)));
        labels.addView(captionText(getString(R.string.settings_waveform_caption)));
        LinearLayout.LayoutParams labelsLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        row.addView(labels, labelsLp);

        final Switch sw = new Switch(this);
        sw.setChecked(ThemeHelper.getDetailedWaveform(this));
        sw.setContentDescription(getString(R.string.settings_waveform_cd));
        LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        swLp.setMarginStart(dp(12));
        row.addView(sw, swLp);
        card.addView(row);

        sw.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                prefs.edit().putBoolean(ThemeHelper.KEY_DETAILED_WAVEFORM, isChecked).apply();
                updateDiagnosticsText();
            }
        });
        return card;
    }

    private View buildLoggingCard() {
        LinearLayout card = newCard(getString(R.string.settings_logging_title));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout labels = new LinearLayout(this);
        labels.setOrientation(LinearLayout.VERTICAL);
        labels.addView(bodyText(getString(R.string.settings_logging_label)));
        labels.addView(captionText(getString(R.string.settings_logging_caption)));
        LinearLayout.LayoutParams labelsLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        row.addView(labels, labelsLp);

        final Switch sw = new Switch(this);
        sw.setChecked(AppLogs.isEnabled(this));
        sw.setContentDescription(getString(R.string.settings_logging_cd));
        LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        swLp.setMarginStart(dp(12));
        row.addView(sw, swLp);
        card.addView(row);

        TextView warning = captionText(getString(R.string.settings_logging_warning));
        warning.setTextColor(warningColor);
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wlp.topMargin = dp(10);
        card.addView(warning, wlp);

        logStatusView = captionText("");
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(8);
        card.addView(logStatusView, slp);
        updateLogStatus();

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.topMargin = dp(4);
        actions.setLayoutParams(alp);

        TextView export = actionButton(getString(R.string.settings_export_button));
        export.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startExport();
            }
        });
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        actions.addView(export, elp);

        TextView clear = actionButton(getString(R.string.settings_delete_button));
        clear.setTextColor(warningColor);
        clear.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmClearLogs();
            }
        });
        actions.addView(clear);
        card.addView(actions);

        sw.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                AppLogs.setEnabled(SettingsActivity.this, isChecked);
                updateLogStatus();
                updateDiagnosticsText();
            }
        });
        return card;
    }

    private TextView actionButton(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(accentColor);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tv.setAllCaps(true);
        tv.setLetterSpacing(0.04f);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(10), dp(12), dp(10), dp(12));
        TypedValue tvAttr = new TypedValue();
        if (getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tvAttr, true)) {
            tv.setBackgroundResource(tvAttr.resourceId);
        }
        tv.setClickable(true);
        tv.setFocusable(true);
        return tv;
    }

    private void updateLogStatus() {
        if (logStatusView == null) return;
        String state = getString(AppLogs.isEnabled(this)
                ? R.string.logging_on : R.string.logging_off);
        logStatusView.setText(getString(R.string.logging_status, state,
                AppLogs.describeSavedFiles(this)));
    }

    private void confirmClearLogs() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.dialog_delete_logs_title)
                .setMessage(R.string.dialog_delete_logs_message)
                .setPositiveButton(R.string.dialog_delete, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        AppLogs.clearAll(SettingsActivity.this);
                        updateLogStatus();
                        updateDiagnosticsText();
                        Toast.makeText(SettingsActivity.this, R.string.toast_logs_deleted,
                                Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton(R.string.dialog_cancel, null)
                .show();
    }

    private void startExport() {
        updateDiagnosticsText();
        currentDiagnosticsText = diagnosticsView != null ? diagnosticsView.getText().toString() : "";
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/zip");
        intent.putExtra(Intent.EXTRA_TITLE, AppLogs.exportFileName());
        try {
            startActivityForResult(intent, REQ_EXPORT);
        } catch (Exception e) {
            Toast.makeText(this, R.string.toast_no_picker,
                    Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_EXPORT) return;
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        try (OutputStream out = getContentResolver().openOutputStream(uri)) {
            if (out == null) {
                throw new java.io.IOException(getString(R.string.export_error_could_not_open_output));
            }
            AppLogs.exportZip(this, currentDiagnosticsText, out);
            Toast.makeText(this, R.string.toast_exported, Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Toast.makeText(this, getString(R.string.toast_export_failed, e.getMessage()),
                    Toast.LENGTH_LONG).show();
        }
    }

    private View buildSensorCard() {
        LinearLayout card = newCard(getString(R.string.settings_sensor_title));
        card.addView(captionText(getString(R.string.settings_sensor_caption)));

        int overrideType = prefs.getInt(SensorConfig.KEY_SENSOR_TYPE, 0);
        final EditText typeInput = addOverrideField(card,
                R.string.settings_sensor_type_label,
                R.string.settings_sensor_type_cd,
                overrideType > 0 ? String.valueOf(overrideType) : "",
                InputType.TYPE_CLASS_NUMBER, true);
        final EditText redInput = addOverrideField(card,
                R.string.settings_sensor_red_label,
                R.string.settings_sensor_red_cd,
                prefs.getString(SensorConfig.KEY_RED_LED_PATH, ""),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI, false);
        final EditText irInput = addOverrideField(card,
                R.string.settings_sensor_ir_label,
                R.string.settings_sensor_ir_cd,
                prefs.getString(SensorConfig.KEY_IR_LED_PATH, ""),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI, false);

        typeInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                String text = s.toString().trim();
                if (text.isEmpty()) {
                    prefs.edit().remove(SensorConfig.KEY_SENSOR_TYPE).apply();
                } else {
                    try {
                        int value = Integer.parseInt(text);
                        if (value > 0) {
                            prefs.edit().putInt(SensorConfig.KEY_SENSOR_TYPE, value).apply();
                        }
                    } catch (NumberFormatException ignored) {
                    }
                }
                updateDiagnosticsText();
            }
        });
        addPathWatcher(redInput, SensorConfig.KEY_RED_LED_PATH);
        addPathWatcher(irInput, SensorConfig.KEY_IR_LED_PATH);

        TextView reset = actionButton(getString(R.string.settings_sensor_reset_button));
        reset.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                prefs.edit()
                        .remove(SensorConfig.KEY_SENSOR_TYPE)
                        .remove(SensorConfig.KEY_RED_LED_PATH)
                        .remove(SensorConfig.KEY_IR_LED_PATH)
                        .apply();
                typeInput.setText("");
                redInput.setText("");
                irInput.setText("");
                updateDiagnosticsText();
            }
        });
        card.addView(reset);
        return card;
    }

    private EditText addOverrideField(LinearLayout card, int labelRes, int cdRes,
                                      String initialValue, int inputType, boolean numeric) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowLp.topMargin = dp(8);
        row.setLayoutParams(rowLp);

        TextView label = bodyText(getString(labelRes));
        LinearLayout.LayoutParams labelLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        row.addView(label, labelLp);

        final EditText input = new EditText(this);
        input.setInputType(inputType);
        input.setSingleLine(true);
        input.setText(initialValue);
        input.setHint(R.string.settings_sensor_auto_hint);
        input.setTextColor(textPrimary);
        input.setHintTextColor(textSecondary);
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, numeric ? 16 : 12);
        if (!numeric) input.setTypeface(Typeface.MONOSPACE);
        input.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        input.setContentDescription(getString(cdRes));
        row.addView(input, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1.6f));
        card.addView(row);
        return input;
    }

    private void addPathWatcher(final EditText input, final String key) {
        input.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                String text = s.toString().trim();
                if (text.isEmpty()) {
                    prefs.edit().remove(key).apply();
                } else {
                    prefs.edit().putString(key, text).apply();
                }
                updateDiagnosticsText();
            }
        });
    }

    private View buildDiagnosticsCard() {
        LinearLayout card = newCard(getString(R.string.settings_diagnostics_title));
        String diag = getIntent().getStringExtra(EXTRA_DIAGNOSTICS);
        sensorDiagnostics = diag != null ? diag : getString(R.string.diagnostics_no_sensor);
        diagnosticsView = new TextView(this);
        diagnosticsView.setTextColor(textPrimary);
        diagnosticsView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        diagnosticsView.setTypeface(Typeface.MONOSPACE);
        diagnosticsView.setLineSpacing(dp(2), 1f);
        diagnosticsView.setTextIsSelectable(true);
        card.addView(diagnosticsView);
        updateDiagnosticsText();
        return card;
    }

    private void updateDiagnosticsText() {
        if (diagnosticsView == null) return;
        StringBuilder sb = new StringBuilder(sensorDiagnostics);
        String theme = ThemeHelper.getTheme(this);
        String themeLabel = ThemeHelper.THEME_DARK.equals(theme)
                ? getString(R.string.theme_dark)
                : ThemeHelper.THEME_LIGHT.equals(theme)
                ? getString(R.string.theme_light)
                : getString(R.string.theme_follow_system);
        boolean dark = ThemeHelper.isDarkColor(bgColor);
        String modeLabel = getString(dark ? R.string.settings_diag_dark
                : R.string.settings_diag_light);
        sb.append('\n').append(getString(R.string.settings_diag_theme, themeLabel, modeLabel));
        int age = ThemeHelper.getAge(this);
        if (age < 0) {
            sb.append(getString(R.string.settings_diag_age_unset));
            sb.append(getString(R.string.settings_diag_reference_hidden));
        } else {
            HealthRanges.Band band = HealthRanges.forAge(age);
            sb.append(getString(R.string.settings_diag_age_set, age, band.label(this)));
            sb.append(String.format(Locale.US, getString(R.string.settings_diag_reference),
                    band.pulseLow, band.pulseHigh,
                    HealthRanges.SPO2_LOW, HealthRanges.SPO2_HIGH));
        }
        sb.append(getString(R.string.settings_diag_duration,
                ThemeHelper.getDurationSec(this)));
        sb.append(getString(R.string.settings_diag_waveform,
                getString(ThemeHelper.getDetailedWaveform(this)
                        ? R.string.settings_diag_waveform_detailed
                        : R.string.settings_diag_waveform_simple)));
        sb.append(getString(R.string.settings_diag_logging,
                getString(AppLogs.isEnabled(this)
                        ? R.string.settings_diag_logging_on
                        : R.string.settings_diag_logging_off)));
        sb.append(getString(R.string.settings_diag_saved_files,
                AppLogs.describeSavedFiles(this)));
        int overrideType = prefs.getInt(SensorConfig.KEY_SENSOR_TYPE, 0);
        String redOverride = prefs.getString(SensorConfig.KEY_RED_LED_PATH, "");
        String irOverride = prefs.getString(SensorConfig.KEY_IR_LED_PATH, "");
        if (overrideType <= 0 && redOverride.trim().isEmpty() && irOverride.trim().isEmpty()) {
            sb.append(getString(R.string.settings_diag_overrides_auto));
        } else {
            sb.append(getString(R.string.settings_diag_overrides,
                    overrideType > 0 ? String.valueOf(overrideType)
                            : getString(R.string.settings_sensor_auto_label),
                    redOverride.trim().isEmpty() ? getString(R.string.settings_sensor_auto_label)
                            : redOverride.trim(),
                    irOverride.trim().isEmpty() ? getString(R.string.settings_sensor_auto_label)
                            : irOverride.trim()));
        }
        sb.append(getString(R.string.settings_diag_footer));
        currentDiagnosticsText = sb.toString();
        diagnosticsView.setText(currentDiagnosticsText);
    }

    private View buildReferenceCard() {
        LinearLayout card = newCard(getString(R.string.settings_reference_title));
        referenceSummary = bodyText("");
        referenceSummary.setTextColor(accentColor);
        referenceSummary.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        referenceSummary.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        card.addView(referenceSummary);

        TextView table = captionText(HealthRanges.referenceTableText(this));
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = dp(10);
        card.addView(table, tlp);

        TextView sources = captionText(getString(R.string.settings_reference_sources));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(10);
        card.addView(sources, slp);

        updateReferenceSummary();
        return card;
    }

    private void updateReferenceSummary() {
        if (referenceSummary == null) return;
        int age = ThemeHelper.getAge(this);
        if (age < 0) {
            referenceSummary.setText(R.string.reference_summary_no_age);
            return;
        }
        HealthRanges.Band band = HealthRanges.forAge(age);
        referenceSummary.setText(getString(R.string.reference_summary,
                age, band.label(this), band.pulseLow, band.pulseHigh,
                HealthRanges.SPO2_LOW, HealthRanges.SPO2_HIGH));
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
