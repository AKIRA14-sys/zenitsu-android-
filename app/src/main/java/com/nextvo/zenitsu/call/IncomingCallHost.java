package com.nextvo.zenitsu.call;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import com.nextvo.zenitsu.data.ApiException;
import com.nextvo.zenitsu.data.Models;
import com.nextvo.zenitsu.data.Repo;
import com.nextvo.zenitsu.data.SessionManager;
import com.nextvo.zenitsu.service.TokenSync;
import com.nextvo.zenitsu.ui.CallActivity;
import com.nextvo.zenitsu.util.Async;
import com.nextvo.zenitsu.util.Notifier;
import com.nextvo.zenitsu.util.Prefs;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Finds an incoming call that is ringing on the server.
 *
 * The backend rings a call for at most the configured ring window (15–120s, default 45s).
 * This host is the delivery path that does not depend on FCM: while the app is in the
 * foreground it polls {@code GET /api/mobile/calls/ring} once every five seconds. It never
 * polls in the background and stops immediately when the app is not visible or the owner
 * has switched polling off.
 *
 * When a ring is found and no call screen is open, the call screen is opened with the
 * call id and adopts the call. FCM is the path that wakes a closed app; this poll is the
 * path that works with no Firebase project configured at all.
 */
public final class IncomingCallHost {
    private static final long POLL_INTERVAL_MS = 5_000L;

    private static final AtomicBoolean foreground = new AtomicBoolean(false);
    private static final AtomicBoolean loopRunning = new AtomicBoolean(false);
    private static final AtomicBoolean inFlight = new AtomicBoolean(false);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    /**
     * The longest a call can ring (15-120s, see the call preferences) plus slack. A
     * notification is raised once per call and never re-raised inside this window, so a
     * 5-second re-poll cannot spam the status bar while a call sits unanswered.
     */
    private static final long NOTIFICATION_TTL_MS = 130_000L;

    private static volatile Context appContext;
    private static volatile String notifiedCallId;
    private static volatile long notifiedAtMillis;

    private IncomingCallHost() {}

    public static void install(Context context) {
        appContext = context.getApplicationContext();
    }

    public static boolean isForeground() {
        return foreground.get();
    }

    /** Called from every activity's onStart/onStop (via ActivityLifecycleCallbacks). */
    public static void setForeground(boolean visible) {
        boolean was = foreground.getAndSet(visible);
        if (visible && !was) startLoop();
        if (!visible) loopRunning.set(false);
    }

    private static void startLoop() {
        if (!loopRunning.compareAndSet(false, true)) return;
        MAIN.postDelayed(IncomingCallHost::tick, POLL_INTERVAL_MS);
    }

    private static void tick() {
        Context context = appContext;
        if (context == null || !foreground.get() || !loopRunning.get()) return;
        if (!SessionManager.get(context).isSignedIn() || !Prefs.pollRinging(context)) {
            MAIN.postDelayed(IncomingCallHost::tick, POLL_INTERVAL_MS);
            return;
        }
        if (!inFlight.compareAndSet(false, true)) {
            MAIN.postDelayed(IncomingCallHost::tick, POLL_INTERVAL_MS);
            return;
        }
        Async.io(Repo::ringingCall, new Async.Result<Models.RingingCall>() {
            @Override
            public void onSuccess(Models.RingingCall call) {
                inFlight.set(false);
                if (call != null) onRingFound(context, call);
                scheduleNext();
            }

            @Override
            public void onError(Exception error) {
                inFlight.set(false);
                if (error instanceof ApiException) {
                    ApiException api = (ApiException) error;
                    if (api.isUnauthorized() || api.isForbidden()) {
                        // Session ended: the UI reacts through the SessionManager listener.
                        scheduleNextSlow();
                        return;
                    }
                }
                scheduleNext();
            }
        });
    }

    private static void scheduleNext() {
        if (foreground.get() && loopRunning.get()) MAIN.postDelayed(IncomingCallHost::tick, POLL_INTERVAL_MS);
    }

    private static void scheduleNextSlow() {
        if (foreground.get() && loopRunning.get()) MAIN.postDelayed(IncomingCallHost::tick, 30_000L);
    }

    private static void onRingFound(Context context, Models.RingingCall call) {
        if (CallActivity.isOpen()) return; // a call screen is already showing something
        long now = System.currentTimeMillis();
        if (call.id != null && call.id.equals(notifiedCallId) && now - notifiedAtMillis < NOTIFICATION_TTL_MS) {
            return; // this call is already in the status bar; do not raise it again
        }
        notifiedCallId = call.id;
        notifiedAtMillis = now;
        Notifier.showIncomingCall(context, call.id, call.reason, call.expiresAt);
        try {
            context.startActivity(CallActivity.incomingIntent(context, call.id));
        } catch (RuntimeException ignored) {
            // Background activity start refused: the notification carries the same intent.
        }
    }

    /** Called when the app becomes visible, to sync the FCM token with the backend. */
    public static void requestTokenSync(Context context) {
        TokenSync.syncIfSignedIn(context);
    }
}
