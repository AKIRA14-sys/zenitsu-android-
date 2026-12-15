package com.nextvo.zenitsu.ui;

import android.content.Intent;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;

import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.button.MaterialButton;
import com.nextvo.zenitsu.R;
import com.nextvo.zenitsu.data.ApiException;
import com.nextvo.zenitsu.data.MobileApi;
import com.nextvo.zenitsu.data.Repo;
import com.nextvo.zenitsu.data.SessionManager;
import com.nextvo.zenitsu.util.Async;

import org.json.JSONObject;

/**
 * Sign-in with the owner's existing admin email and password.
 *
 * The backend verifies the credentials against Supabase and applies the same
 * administrator check as the web admin. A valid customer account is refused with 403 and
 * the app says so plainly. Tokens are stored encrypted; the password is never stored.
 */
public class LoginActivity extends AppCompatActivity {
    private EditText emailField;
    private EditText passwordField;
    private View errorView;
    private MaterialButton signInButton;
    private MaterialButton signUpButton;
    private View progress;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        SessionManager session = SessionManager.get(this);
        if (session.isSignedIn()) {
            // Already have a session: go straight to the app. MainActivity validates the
            // token and returns here if the session has ended on the server.
            openMain();
            return;
        }

        LinearLayout root = Ui.column(this, 24);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setBackgroundColor(Ui.color(this, R.color.zenitsu_bg));

        ImageView emblem = new ImageView(this);
        emblem.setImageResource(R.drawable.zenitsu_avatar);
        emblem.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(this, 96), Ui.dp(this, 96)));
        root.addView(emblem);

        android.widget.TextView title = Ui.title(this, "Zenitsu");
        title.setGravity(Gravity.CENTER);
        root.addView(title, Ui.matchWrapTop(12));

        android.widget.TextView subtitle = Ui.muted(this, "The NEXTVO admin, in your pocket. Sign in with the administrator account you use on the web admin.");
        subtitle.setGravity(Gravity.CENTER);
        root.addView(subtitle, Ui.matchWrapTop(6));

        emailField = Ui.emailField(this);
        emailField.setAutofillHints(View.AUTOFILL_HINT_EMAIL_ADDRESS);
        root.addView(emailField, Ui.matchWrapTop(28));

        passwordField = Ui.passwordField(this);
        passwordField.setAutofillHints(View.AUTOFILL_HINT_PASSWORD);
        root.addView(passwordField, Ui.matchWrapTop(12));
        passwordField.setOnEditorActionListener((v, actionId, event) -> {
            attemptSignIn();
            return true;
        });

        errorView = Ui.error(this, "");
        Ui.setVisible(errorView, false);
        root.addView(errorView, Ui.matchWrapTop(12));

        signInButton = Ui.button(this, "Sign in", true);
        signInButton.setOnClickListener(v -> attemptSignIn());
        root.addView(signInButton, Ui.matchWrapTop(20));

        progress = new android.widget.ProgressBar(this);
        Ui.setVisible(progress, false);
        root.addView(progress, Ui.matchWrapTop(12));

        signUpButton = Ui.button(this, "Forgot password? Use the web admin", false);
        signUpButton.setOnClickListener(v -> {
            // Password resets live in the web admin's existing flow; duplicating them here
            // would be a second reset path with its own security surface.
            showError("Password resets are done on the web admin. Open the admin in a browser, reset the password there, then sign in here.");
        });
        signUpButton.setTextSize(13);
        root.addView(signUpButton, Ui.matchWrapTop(16));

        addContentView(Ui.scroll(this, root), new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void attemptSignIn() {
        String email = emailField.getText().toString().trim();
        String password = passwordField.getText().toString();
        if (email.isEmpty() || password.isEmpty()) {
            showError("Enter your administrator email and password.");
            return;
        }
        setBusy(true);
        showError(null);

        Async.io(() -> {
            JSONObject response = Repo.login(email, password);
            SessionManager session = SessionManager.get(this);
            session.onAuthenticated(response);
            // Confirm which admin this is (the login route only returns tokens).
            try {
                String[] who = Repo.whoAmI();
                session.saveAdminIdentity(who[0], who[1]);
            } catch (ApiException ignored) {
                session.saveAdminIdentity("", email);
            }
            return null;
        }, new Async.Result<Object>() {
            @Override
            public void onSuccess(Object value) {
                if (isFinishing() || isDestroyed()) return;
                setBusy(false);
                // Register the push token now that a session exists.
                com.nextvo.zenitsu.service.TokenSync.syncIfSignedIn(LoginActivity.this);
                openMain();
            }

            @Override
            public void onError(Exception error) {
                if (isFinishing() || isDestroyed()) return;
                setBusy(false);
                if (error instanceof ApiException) {
                    ApiException api = (ApiException) error;
                    if (api.isForbidden()) {
                        showError("This account is not an administrator. Sign in with the owner's admin account.");
                        return;
                    }
                    showError(api.getMessage());
                    return;
                }
                showError("Sign-in could not be completed. Try again.");
            }
        });
    }

    private void openMain() {
        startActivity(new Intent(this, MainActivity.class));
        finish();
    }

    private void setBusy(boolean busy) {
        signInButton.setEnabled(!busy);
        emailField.setEnabled(!busy);
        passwordField.setEnabled(!busy);
        signInButton.setText(busy ? "Signing in…" : "Sign in");
        Ui.setVisible(progress, busy);
    }

    private void showError(String message) {
        if (message == null || message.isEmpty()) {
            Ui.setVisible(errorView, false);
            return;
        }
        ((android.widget.TextView) errorView).setText(message);
        Ui.setVisible(errorView, true);
    }
}
