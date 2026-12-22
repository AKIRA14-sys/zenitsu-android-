package com.nextvo.zenitsu.ui;

import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.text.InputType;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.nextvo.zenitsu.BuildConfig;
import com.nextvo.zenitsu.R;
import com.nextvo.zenitsu.data.ApiException;
import com.nextvo.zenitsu.data.MobileApi;
import com.nextvo.zenitsu.data.Models;
import com.nextvo.zenitsu.data.Repo;
import com.nextvo.zenitsu.data.SessionManager;
import com.nextvo.zenitsu.service.TokenSync;
import com.nextvo.zenitsu.util.Async;
import com.nextvo.zenitsu.util.Prefs;
import com.nextvo.zenitsu.util.UpdateCheck;

import androidx.appcompat.app.AlertDialog;

import org.json.JSONObject;

import java.util.List;

/**
 * Settings: the switches that govern how Zenitsu may interrupt the owner, plus connection
 * diagnostics and sign-out.
 *
 * Every switch edits the real settings the backend already had (call preferences for
 * incoming calls, the notification rules for briefings and quiet hours); there is no
 * mobile-only settings table. Each change is sent to the server and the screen shows what
 * the server stored, not what was tapped.
 */
final class SettingsPanel implements MainActivity.Panel {
    private final MainActivity activity;
    private final ScrollView scroll;
    private final LinearLayout content;
    private final TextView status;

    private MaterialSwitch incomingSwitch;
    private MaterialSwitch morningSwitch;
    private MaterialSwitch eveningSwitch;
    private MaterialSwitch speakSwitch;
    private EditText ringSecondsField;
    private EditText morningHourField;
    private EditText eveningHourField;
    private EditText quietFromField;
    private EditText quietToField;
    private TextView morningLabel;
    private TextView eveningLabel;
    private MaterialButton saveCallsButton;
    private MaterialButton saveHoursButton;
    private MaterialButton saveQuietButton;
    private TextView diagnosticsStatus;
    private LinearLayout diagnosticsResult;
    private LinearLayout devicesList;
    private TextView devicesStatus;
    private boolean loading = false;
    private boolean binding = false;

    SettingsPanel(MainActivity activity) {
        this.activity = activity;
        content = Ui.column(activity, 20);
        content.setBackgroundColor(Ui.color(activity, R.color.zenitsu_bg));
        content.addView(Ui.title(activity, "Settings"), Ui.matchWrap());
        status = Ui.muted(activity, "Loading settings…");
        content.addView(status, Ui.matchWrapTop(4));

        // --- Calls ---------------------------------------------------------------------
        LinearLayout callCard = Ui.card(activity, 16);
        callCard.addView(Ui.heading(activity, "Incoming calls"));

        LinearLayout incomingRow = Ui.row(activity);
        incomingRow.setPadding(0, Ui.dp(activity, 12), 0, 0);
        TextView incomingLabel = Ui.body(activity, "Let Zenitsu ring this phone for event calls");
        incomingRow.addView(incomingLabel, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        incomingSwitch = new MaterialSwitch(activity);
        incomingSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (binding) return;
            patch(JsonPatch.of("incomingCallsEnabled", isChecked));
        });
        incomingRow.addView(incomingSwitch);
        callCard.addView(incomingRow);

        LinearLayout ringRow = Ui.row(activity);
        ringRow.setPadding(0, Ui.dp(activity, 14), 0, 0);
        TextView ringLabel = Ui.body(activity, "Ring for (seconds, 15–120)");
        ringRow.addView(ringLabel, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        ringSecondsField = Ui.editText(activity, "45", InputType.TYPE_CLASS_NUMBER);
        ringSecondsField.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(activity, 76), LinearLayout.LayoutParams.WRAP_CONTENT));
        ringRow.addView(ringSecondsField);
        callCard.addView(ringRow);

        speakSwitch = new MaterialSwitch(activity);
        LinearLayout speakRow = Ui.row(activity);
        speakRow.setPadding(0, Ui.dp(activity, 14), 0, 0);
        TextView speakLabel = Ui.body(activity, "Speak Zenitsu's replies aloud on calls");
        speakRow.addView(speakLabel, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        speakSwitch.setChecked(Prefs.speakReplies(activity));
        speakSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> Prefs.setSpeakReplies(activity, isChecked));
        speakRow.addView(speakSwitch);
        callCard.addView(speakRow);

        addHelp(activity, callCard, "Turning incoming calls off silences event calls and briefing rings on this phone. Calls you start still work.");

        saveCallsButton = Ui.button(activity, "Save call settings", true);
        saveCallsButton.setOnClickListener(v -> saveCallSettings());
        callCard.addView(saveCallsButton, Ui.matchWrapTop(14));
        content.addView(callCard, Ui.matchWrapTop(16));

        // --- Briefings -----------------------------------------------------------------
        LinearLayout briefingCard = Ui.card(activity, 16);
        briefingCard.addView(Ui.heading(activity, "Briefings"));

        morningSwitch = new MaterialSwitch(activity);
        LinearLayout morningRow = Ui.row(activity);
        morningRow.setPadding(0, Ui.dp(activity, 12), 0, 0);
        morningLabel = Ui.body(activity, "Morning briefing (07:00 Lagos)");
        morningRow.addView(morningLabel, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        morningSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (binding) return;
            patch(JsonPatch.of("morningEnabled", isChecked));
        });
        morningRow.addView(morningSwitch);
        briefingCard.addView(morningRow);

        eveningSwitch = new MaterialSwitch(activity);
        LinearLayout eveningRow = Ui.row(activity);
        eveningRow.setPadding(0, Ui.dp(activity, 10), 0, 0);
        eveningLabel = Ui.body(activity, "Evening briefing (20:00 Lagos)");
        eveningRow.addView(eveningLabel, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        eveningSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (binding) return;
            patch(JsonPatch.of("eveningEnabled", isChecked));
        });
        eveningRow.addView(eveningSwitch);
        briefingCard.addView(eveningRow);

        // The two hours are edited here rather than assumed at 07:00 and 20:00: the
        // backend stores them per owner on nextvo_zenitsu_call_preferences, and a screen
        // that prints a fixed time while the server holds another one is lying to the
        // person reading it.
        briefingCard.addView(Ui.muted(activity, "Briefing hours (Lagos time, 0–23)"), Ui.matchWrapTop(16));
        LinearLayout hoursRow = Ui.row(activity);
        hoursRow.setPadding(0, Ui.dp(activity, 8), 0, 0);
        hoursRow.addView(Ui.body(activity, "Morning"));
        morningHourField = Ui.editText(activity, "7", InputType.TYPE_CLASS_NUMBER);
        LinearLayout.LayoutParams morningHourParams = new LinearLayout.LayoutParams(Ui.dp(activity, 64), LinearLayout.LayoutParams.WRAP_CONTENT);
        morningHourParams.leftMargin = Ui.dp(activity, 8);
        hoursRow.addView(morningHourField, morningHourParams);
        TextView eveningHourCaption = Ui.body(activity, "Evening");
        LinearLayout.LayoutParams eveningCaptionParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        eveningCaptionParams.leftMargin = Ui.dp(activity, 14);
        hoursRow.addView(eveningHourCaption, eveningCaptionParams);
        eveningHourField = Ui.editText(activity, "20", InputType.TYPE_CLASS_NUMBER);
        LinearLayout.LayoutParams eveningHourParams = new LinearLayout.LayoutParams(Ui.dp(activity, 64), LinearLayout.LayoutParams.WRAP_CONTENT);
        eveningHourParams.leftMargin = Ui.dp(activity, 8);
        hoursRow.addView(eveningHourField, eveningHourParams);
        briefingCard.addView(hoursRow);

        saveHoursButton = Ui.button(activity, "Save briefing hours", true);
        saveHoursButton.setOnClickListener(v -> saveBriefingHours());
        briefingCard.addView(saveHoursButton, Ui.matchWrapTop(14));

        briefingCard.addView(Ui.muted(activity, "Quiet hours (Lagos time, 0–23)"), Ui.matchWrapTop(16));
        LinearLayout quietRow = Ui.row(activity);
        quietRow.setPadding(0, Ui.dp(activity, 8), 0, 0);
        quietRow.addView(Ui.body(activity, "From"));
        quietFromField = Ui.editText(activity, "22", InputType.TYPE_CLASS_NUMBER);
        LinearLayout.LayoutParams fromParams = new LinearLayout.LayoutParams(Ui.dp(activity, 64), LinearLayout.LayoutParams.WRAP_CONTENT);
        fromParams.leftMargin = Ui.dp(activity, 8);
        quietRow.addView(quietFromField, fromParams);
        TextView toLabel = Ui.body(activity, "To");
        LinearLayout.LayoutParams toLabelParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        toLabelParams.leftMargin = Ui.dp(activity, 14);
        quietRow.addView(toLabel, toLabelParams);
        quietToField = Ui.editText(activity, "7", InputType.TYPE_CLASS_NUMBER);
        LinearLayout.LayoutParams toParams = new LinearLayout.LayoutParams(Ui.dp(activity, 64), LinearLayout.LayoutParams.WRAP_CONTENT);
        toParams.leftMargin = Ui.dp(activity, 8);
        quietRow.addView(quietToField, toParams);
        briefingCard.addView(quietRow);

        saveQuietButton = Ui.button(activity, "Save quiet hours", true);
        saveQuietButton.setOnClickListener(v -> saveQuietHours());
        briefingCard.addView(saveQuietButton, Ui.matchWrapTop(14));
        content.addView(briefingCard, Ui.matchWrapTop(14));

        // --- Devices -------------------------------------------------------------------
        LinearLayout devicesCard = Ui.card(activity, 16);
        devicesCard.addView(Ui.heading(activity, "This phone's push"));

        devicesStatus = Ui.muted(activity, "");
        devicesCard.addView(devicesStatus, Ui.matchWrapTop(6));
        devicesList = Ui.column(activity, 0);
        devicesCard.addView(devicesList, Ui.matchWrapTop(8));

        MaterialButton registerButton = Ui.button(activity, "Register this phone for push now", false);
        registerButton.setOnClickListener(v -> {
            TokenSync.syncIfSignedIn(activity);
            Toast("Push registration requested. Check the list in a moment.");
            refreshDevices();
        });
        devicesCard.addView(registerButton, Ui.matchWrapTop(10));

        String deviceToken = SessionManager.get(activity).tokens().deviceToken();
        TextView tokenState = Ui.muted(activity, deviceToken == null
                ? "No push token on this build yet (Firebase may not be configured for this APK)."
                : "This build has a push token and registers it with the server.");
        devicesCard.addView(tokenState, Ui.matchWrapTop(6));
        content.addView(devicesCard, Ui.matchWrapTop(14));

        // --- Diagnostics ---------------------------------------------------------------
        LinearLayout diagCard = Ui.card(activity, 16);
        diagCard.addView(Ui.heading(activity, "Connection check"));
        diagCard.addView(Ui.muted(activity, "Server: " + MobileApi.baseUrl()), Ui.matchWrapTop(6));

        diagnosticsStatus = Ui.muted(activity, "Not checked yet.");
        diagCard.addView(diagnosticsStatus, Ui.matchWrapTop(10));
        diagnosticsResult = Ui.column(activity, 0);
        diagCard.addView(diagnosticsResult, Ui.matchWrapTop(6));

        LinearLayout diagButtons = Ui.row(activity);
        MaterialButton quick = Ui.button(activity, "Test connection", true);
        quick.setOnClickListener(v -> runDiagnostics(false));
        diagButtons.addView(quick, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        MaterialButton deep = Ui.button(activity, "Deep check", false);
        deep.setOnClickListener(v -> runDiagnostics(true));
        LinearLayout.LayoutParams deepParams = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        deepParams.leftMargin = Ui.dp(activity, 10);
        diagButtons.addView(deep, deepParams);
        diagCard.addView(diagButtons, Ui.matchWrapTop(10));
        content.addView(diagCard, Ui.matchWrapTop(14));

        // --- Account -------------------------------------------------------------------
        LinearLayout accountCard = Ui.card(activity, 16);
        accountCard.addView(Ui.heading(activity, "Account"));
        accountCard.addView(Ui.muted(activity, SessionManager.get(activity).email() == null
                ? "Signed in as administrator"
                : "Signed in as " + SessionManager.get(activity).email()), Ui.matchWrapTop(6));
        LinearLayout versionRow = Ui.row(activity);
        versionRow.setPadding(0, Ui.dp(activity, 6), 0, 0);
        TextView versionText = Ui.muted(activity, "Version " + BuildConfig.VERSION_NAME);
        versionText.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        versionRow.addView(versionText);
        MaterialButton checkUpdate = Ui.button(activity, "Check for updates", false);
        checkUpdate.setOnClickListener(v -> checkForUpdates());
        versionRow.addView(checkUpdate);
        accountCard.addView(versionRow, Ui.matchWrapTop(4));

        MaterialButton signOut = Ui.dangerButton(activity, "Sign out");
        signOut.setOnClickListener(v -> signOut());
        accountCard.addView(signOut, Ui.matchWrapTop(14));
        content.addView(accountCard, Ui.matchWrapTop(14));

        content.addView(Ui.muted(activity, "Zenitsu reads live data from the admin. Speech-to-text happens on this phone; no audio is recorded or stored by the app."), Ui.matchWrapTop(20));

        scroll = Ui.scroll(activity, content);
    }

    /**
     * Asks GitHub for the newest release and offers it if one is ahead of this build.
     *
     * This is the same check the app runs on launch, offered again by hand for the owner
     * who dismissed the first prompt. A failure says it could not check — it never claims
     * the installed build is current when the truth is simply unknown.
     */
    /** Package-visible so the navigation drawer can offer the same check. */
    void checkForUpdates() {
        final String current = BuildConfig.VERSION_NAME;
        Async.io(() -> UpdateCheck.check(current), new Async.Result<UpdateCheck.Available>() {
            @Override
            public void onSuccess(UpdateCheck.Available available) {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                if (available == null) {
                    // Answered here rather than in the status line at the top of the
                    // screen, which is scrolled out of view by the time this is tapped.
                    Toast("You have the newest published release.");
                    return;
                }
                offerUpdate(activity, available, current);
            }

            @Override
            public void onError(Exception error) {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                Toast("Could not check for updates right now.");
            }
        });
    }

    /** Shared by the launch prompt and the manual check so both word it the same way. */
    static void offerUpdate(MainActivity activity, UpdateCheck.Available available, String current) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        String message = "Zenitsu " + available.version + " is available. You have " + current + ".";
        String notes = available.notes;
        if (notes != null && !notes.isEmpty()) {
            message += "\n\n" + (notes.length() > 600 ? notes.substring(0, 600) + "…" : notes);
        }
        new AlertDialog.Builder(activity)
                .setTitle("Update available")
                .setMessage(message)
                .setNegativeButton("Not now", null)
                .setPositiveButton("Open download page", (dialog, which) -> {
                    try {
                        activity.startActivity(new Intent(Intent.ACTION_VIEW,
                                android.net.Uri.parse(available.url)));
                    } catch (RuntimeException ignored) {
                        // No browser on the device: the release page is also linked from
                        // the repository, and nothing here is worth crashing over.
                    }
                })
                .show();
    }

    private void addHelp(Context context, LinearLayout parent, String text) {
        parent.addView(Ui.muted(context, text), Ui.matchWrapTop(10));
    }

    @Override
    public View view() {
        return scroll;
    }

    @Override
    public void onShown() {
        refresh();
    }

    private void refresh() {
        if (loading) return;
        loading = true;
        status.setText("Loading settings…");
        Async.io(Repo::settings, new Async.Result<Models.MobileSettings>() {
            @Override
            public void onSuccess(Models.MobileSettings settings) {
                loading = false;
                if (activity.isFinishing() || activity.isDestroyed()) return;
                bind(settings);
                status.setText("Settings saved on the server. Changes take effect on the next call or briefing.");
            }

            @Override
            public void onError(Exception error) {
                loading = false;
                if (activity.isFinishing() || activity.isDestroyed()) return;
                if (error instanceof ApiException) {
                    ApiException api = (ApiException) error;
                    if (api.isUnauthorized() || api.isForbidden()) {
                        SessionManager.get(activity).signOutLocally(api.isForbidden() ? "forbidden" : "expired");
                        return;
                    }
                    status.setText(api.getMessage());
                    return;
                }
                status.setText("Settings could not be loaded.");
            }
        });
        refreshDevices();
    }

    private void bind(Models.MobileSettings settings) {
        binding = true;
        incomingSwitch.setChecked(settings.incomingCallsEnabled);
        morningSwitch.setChecked(settings.morningEnabled);
        eveningSwitch.setChecked(settings.eveningEnabled);
        ringSecondsField.setText(String.valueOf(settings.ringSeconds));
        morningHourField.setText(String.valueOf(settings.morningHour));
        eveningHourField.setText(String.valueOf(settings.eveningHour));
        morningLabel.setText("Morning briefing (" + hourLabel(settings.morningHour) + " Lagos)");
        eveningLabel.setText("Evening briefing (" + hourLabel(settings.eveningHour) + " Lagos)");
        quietFromField.setText(String.valueOf(settings.quietHours != null ? settings.quietHours.from : 22));
        quietToField.setText(String.valueOf(settings.quietHours != null ? settings.quietHours.to : 7));
        binding = false;
    }

    private void patch(JSONObject change) {
        status.setText("Saving…");
        Async.io(() -> Repo.patchSettings(change), new Async.Result<Models.MobileSettings>() {
            @Override
            public void onSuccess(Models.MobileSettings settings) {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                bind(settings);
                status.setText("Saved.");
            }

            @Override
            public void onError(Exception error) {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                if (error instanceof ApiException) {
                    ApiException api = (ApiException) error;
                    if (api.isUnauthorized() || api.isForbidden()) {
                        SessionManager.get(activity).signOutLocally(api.isForbidden() ? "forbidden" : "expired");
                        return;
                    }
                    status.setText(api.getMessage());
                    return;
                }
                status.setText("That setting could not be saved.");
            }
        });
    }

    private void saveCallSettings() {
        Integer ring = parseBounded(ringSecondsField.getText().toString(), 15, 120);
        if (ring == null) {
            Toast("Ring seconds must be a whole number between 15 and 120.");
            return;
        }
        JSONObject change = new JSONObject();
        try {
            change.put("ringSeconds", ring);
        } catch (Exception ignored) {
            // int put cannot fail
        }
        patchAndConfirm(change, "Call settings saved.");
    }

    private void saveQuietHours() {
        Integer from = parseBounded(quietFromField.getText().toString(), 0, 23);
        Integer to = parseBounded(quietToField.getText().toString(), 0, 23);
        if (from == null || to == null) {
            Toast("Quiet hours must be whole numbers from 0 to 23.");
            return;
        }
        JSONObject change = new JSONObject();
        try {
            change.put("quietFromHour", from);
            change.put("quietToHour", to);
        } catch (Exception ignored) {
            // int put cannot fail
        }
        patchAndConfirm(change, "Quiet hours saved.");
    }

    /** 7 → "07:00", so the label lines up with the way a clock is written. */
    private static String hourLabel(int hour) {
        return (hour < 10 ? "0" : "") + hour + ":00";
    }

    private void saveBriefingHours() {
        Integer morning = parseBounded(morningHourField.getText().toString(), 0, 23);
        Integer evening = parseBounded(eveningHourField.getText().toString(), 0, 23);
        if (morning == null || evening == null) {
            Toast("Briefing hours must be whole numbers from 0 to 23.");
            return;
        }
        JSONObject change = new JSONObject();
        try {
            change.put("morningHour", morning);
            change.put("eveningHour", evening);
        } catch (Exception ignored) {
            // int put cannot fail
        }
        patchAndConfirm(change, "Briefing hours saved.");
    }

    private void patchAndConfirm(JSONObject change, String successMessage) {
        status.setText("Saving…");
        Async.io(() -> Repo.patchSettings(change), new Async.Result<Models.MobileSettings>() {
            @Override
            public void onSuccess(Models.MobileSettings settings) {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                bind(settings);
                status.setText(successMessage);
            }

            @Override
            public void onError(Exception error) {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                if (error instanceof ApiException) {
                    ApiException api = (ApiException) error;
                    if (api.isUnauthorized() || api.isForbidden()) {
                        SessionManager.get(activity).signOutLocally(api.isForbidden() ? "forbidden" : "expired");
                        return;
                    }
                    status.setText(api.getMessage());
                    return;
                }
                status.setText("That setting could not be saved.");
            }
        });
    }

    private void refreshDevices() {
        devicesStatus.setText("Loading devices…");
        Async.io(Repo::devices, new Async.Result<List<Models.DeviceInfo>>() {
            @Override
            public void onSuccess(List<Models.DeviceInfo> devices) {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                devicesList.removeAllViews();
                if (devices.isEmpty()) {
                    devicesStatus.setText("No phone has registered for push yet. Incoming calls ring only while the app is open.");
                    return;
                }
                int active = 0;
                for (Models.DeviceInfo device : devices) if (device.active) active++;
                devicesStatus.setText(active + " active of " + devices.size() + " registered");
                for (Models.DeviceInfo device : devices) {
                    LinearLayout row = Ui.row(activity);
                    row.setPadding(0, Ui.dp(activity, 6), 0, 0);
                    String label = (device.deviceName == null || device.deviceName.isEmpty() ? "Android device" : device.deviceName)
                            + (device.active ? "  ·  active" : "  ·  revoked");
                    TextView name = Ui.body(activity, label);
                    name.setTypeface(Typeface.DEFAULT);
                    row.addView(name, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                    devicesList.addView(row);
                }
            }

            @Override
            public void onError(Exception error) {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                if (error instanceof ApiException) {
                    ApiException api = (ApiException) error;
                    if (api.isUnauthorized() || api.isForbidden()) return;
                    devicesStatus.setText(api.getMessage());
                    return;
                }
                devicesStatus.setText("Devices could not be loaded.");
            }
        });
    }

    private void runDiagnostics(boolean deep) {
        diagnosticsStatus.setText("Checking…");
        diagnosticsResult.removeAllViews();
        Async.io(() -> Repo.diagnostics(deep), new Async.Result<Models.Diagnostics>() {
            @Override
            public void onSuccess(Models.Diagnostics diag) {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                diagnosticsStatus.setText(diag.ok ? "All core checks passed." : "Some checks need attention.");
                diagnosticsResult.addView(checkLine("Database reachable", diag.databaseReachable, null));
                diagnosticsResult.addView(checkLine("Mobile migration applied", diag.migrationApplied, diag.databaseDetail));
                diagnosticsResult.addView(checkLine("AI provider configured", diag.aiReady,
                        diag.providersConfigured == null || diag.providersConfigured.isEmpty()
                                ? "No NVIDIA/GEMINI/OPENROUTER key is set on the server."
                                : "Configured: " + android.text.TextUtils.join(", ", diag.providersConfigured)));
                diagnosticsResult.addView(checkLine("Voice (TTS)", diag.ttsConfigured, diag.ttsDetail));
                diagnosticsResult.addView(checkLine("Push (FCM)", diag.pushConfigured, diag.pushDetail));
                for (Models.ProviderCheck check : diag.providerChecks) {
                    diagnosticsResult.addView(checkLine("Reach: " + check.provider, check.reachable, check.detail));
                }
            }

            @Override
            public void onError(Exception error) {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                if (error instanceof ApiException) {
                    ApiException api = (ApiException) error;
                    if (api.isUnauthorized() || api.isForbidden()) {
                        SessionManager.get(activity).signOutLocally(api.isForbidden() ? "forbidden" : "expired");
                        return;
                    }
                    diagnosticsStatus.setText(api.getMessage());
                    return;
                }
                diagnosticsStatus.setText("The connection check could not run.");
            }
        });
    }

    private View checkLine(String label, boolean ok, String detail) {
        LinearLayout box = Ui.column(activity, 0);
        box.setPadding(0, Ui.dp(activity, 6), 0, 0);
        TextView line = Ui.body(activity, (ok ? "✓ " : "✗ ") + label);
        line.setTextColor(Ui.color(activity, ok ? R.color.zenitsu_good : R.color.zenitsu_bad));
        box.addView(line);
        if (detail != null && !detail.trim().isEmpty()) {
            box.addView(Ui.muted(activity, detail), Ui.matchWrapTop(2));
        }
        return box;
    }

    /** Package-visible so the navigation drawer can sign out without opening Settings. */
    void signOut() {
        status.setText("Signing out…");
        // Revoke the push token first while the access token is still valid, so this phone
        // stops ringing for an owner who has signed out.
        TokenSync.revokeOnSignOut(activity);
        Async.io(() -> {
            try {
                Repo.logout();
            } catch (ApiException ignored) {
                // Even a failed server logout still clears the local session below.
            }
            return null;
        }, new Async.Result<Object>() {
            @Override
            public void onSuccess(Object value) {
                SessionManager.get(activity).signOutLocally("signed_out");
            }

            @Override
            public void onError(Exception error) {
                SessionManager.get(activity).signOutLocally("signed_out");
            }
        });
    }

    private void Toast(String message) {
        android.widget.Toast.makeText(activity, message, android.widget.Toast.LENGTH_LONG).show();
    }

    private static Integer parseBounded(String raw, int min, int max) {
        try {
            int value = Integer.parseInt(raw.trim());
            if (value < min || value > max) return null;
            return value;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Tiny builder for a one-field JSON patch. */
    private static final class JsonPatch {
        static JSONObject of(String key, Object value) {
            JSONObject object = new JSONObject();
            try {
                object.put(key, value);
            } catch (Exception ignored) {
                // A string or boolean put cannot fail.
            }
            return object;
        }
    }
}
