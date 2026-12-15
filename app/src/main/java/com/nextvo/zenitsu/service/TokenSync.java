package com.nextvo.zenitsu.service;

import android.content.Context;

import com.google.firebase.messaging.FirebaseMessaging;
import com.nextvo.zenitsu.data.Repo;
import com.nextvo.zenitsu.data.SessionManager;
import com.nextvo.zenitsu.util.Async;

/**
 * Registers this installation's FCM token with the backend.
 *
 * The token belongs to the installation; registering it is an authenticated call, so it
 * only happens when an administrator is signed in. If Firebase is not configured in this
 * build (no google-services.json), obtaining a token fails quietly and push is simply
 * unavailable — the in-app ring poll still works.
 */
public final class TokenSync {
    private TokenSync() {}

    public static void syncIfSignedIn(Context context) {
        Context app = context.getApplicationContext();
        SessionManager session = SessionManager.get(app);
        if (!session.isSignedIn()) return;

        try {
            FirebaseMessaging.getInstance().getToken().addOnCompleteListener(task -> {
                if (!task.isSuccessful() || task.getResult() == null) return;
                String token = task.getResult();
                session.tokens().saveDeviceToken(token);
                Async.io(() -> {
                    Repo.registerDevice(
                            token,
                            android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL,
                            com.nextvo.zenitsu.BuildConfig.VERSION_NAME);
                    return null;
                }, new Async.Result<Object>() {
                    @Override
                    public void onSuccess(Object value) {}

                    @Override
                    public void onError(Exception error) {}
                });
            });
        } catch (RuntimeException ignored) {
            // Firebase not initialised in this build: push stays unavailable.
        }
    }

    /** Revokes this device's token on sign-out so the phone stops ringing for a signed-out owner. */
    public static void revokeOnSignOut(Context context) {
        Context app = context.getApplicationContext();
        SessionManager session = SessionManager.get(app);
        String token = session.tokens().deviceToken();
        if (token == null || token.isEmpty()) return;
        try {
            // Fire and forget: the access token is still valid at this moment.
            Async.run(() -> {
                try {
                    Repo.revokeDevice(token);
                } catch (Exception ignored) {
                    // The session is being ended anyway; the server also stops ringing a token
                    // that fails delivery, and a stale token cannot ring another admin's phone.
                }
            });
        } catch (RuntimeException ignored) {
            // Nothing further to do.
        }
    }
}
