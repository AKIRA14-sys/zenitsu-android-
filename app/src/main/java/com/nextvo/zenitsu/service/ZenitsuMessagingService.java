package com.nextvo.zenitsu.service;

import android.content.Context;

import androidx.annotation.NonNull;

import com.google.firebase.messaging.FirebaseMessagingService;
import com.google.firebase.messaging.RemoteMessage;
import com.nextvo.zenitsu.call.IncomingCallHost;
import com.nextvo.zenitsu.data.Repo;
import com.nextvo.zenitsu.data.SessionManager;
import com.nextvo.zenitsu.util.Async;
import com.nextvo.zenitsu.util.Notifier;

import java.util.Map;

/**
 * Receives Firebase Cloud Messaging pushes.
 *
 * The server sends data-only messages (no notification payload) so the app decides what
 * to draw:
 *   - {@code type = "incoming_call"}: an incoming call ringing for this owner. A
 *     full-screen notification is posted; tapping it opens the call screen, which adopts
 *     the call from the server by id.
 *   - {@code type = "briefing"}: a briefing is ready.
 *
 * A new FCM token is stored and registered with the backend, but only when a session is
 * already signed in — registration is a bearer-authenticated call and never happens from
 * a background service with no session.
 */
public final class ZenitsuMessagingService extends FirebaseMessagingService {

    @Override
    public void onMessageReceived(@NonNull RemoteMessage message) {
        Map<String, String> data = message.getData();
        String type = data.get("type");
        Context context = getApplicationContext();

        if ("incoming_call".equals(type)) {
            String callId = data.get("callId");
            if (callId == null || callId.isEmpty()) return;
            String reason = data.get("reason");
            String expiresAt = data.get("expiresAt");
            Notifier.showIncomingCall(context, callId, reason, expiresAt);
            // If the app is already in front, go straight to the call screen.
            if (IncomingCallHost.isForeground()) {
                try {
                    context.startActivity(com.nextvo.zenitsu.ui.CallActivity.incomingIntent(context, callId));
                } catch (RuntimeException ignored) {
                    // The notification is still there to tap.
                }
            }
            return;
        }

        if ("briefing".equals(type)) {
            String title = data.get("title");
            String text = data.get("message");
            Notifier.showBriefing(context, title == null ? "Briefing ready" : title, text);
        }
    }

    @Override
    public void onNewToken(@NonNull String token) {
        SessionManager session = SessionManager.get(getApplicationContext());
        session.tokens().saveDeviceToken(token);
        if (!session.isSignedIn()) return;

        Async.io(() -> {
            Repo.registerDevice(token, android.os.Build.MODEL, com.nextvo.zenitsu.BuildConfig.VERSION_NAME);
            return null;
        }, new Async.Result<Object>() {
            @Override
            public void onSuccess(Object value) {}

            @Override
            public void onError(Exception error) {
                // A failed registration is retried the next time the app opens (MainActivity).
                IncomingCallHost.requestTokenSync(getApplicationContext());
            }
        });
    }

}
