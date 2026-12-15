package com.nextvo.zenitsu;

import android.app.Activity;
import android.app.Application;
import android.os.Bundle;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.nextvo.zenitsu.call.IncomingCallHost;
import com.nextvo.zenitsu.data.MobileApi;
import com.nextvo.zenitsu.data.SessionManager;
import com.nextvo.zenitsu.util.Notifier;

/**
 * Application entry point.
 *
 * Wires the one API client to the compiled backend URL, creates the session manager and
 * notification channels, and tracks whether any activity is visible so the incoming-call
 * poll only runs while the app is in the foreground.
 */
public class ZenitsuApp extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        MobileApi.init(BuildConfig.API_BASE_URL);
        SessionManager.get(this);
        Notifier.ensureChannels(this);
        IncomingCallHost.install(this);
        registerActivityLifecycleCallbacks(new ForegroundTracker());
    }

    /**
     * Counts started activities. The poll starts when the first activity becomes visible
     * and stops when the last one goes away — a rotation does not flicker it off and on.
     */
    private static final class ForegroundTracker implements ActivityLifecycleCallbacks {
        private int started = 0;

        @Override
        public void onActivityStarted(@NonNull Activity activity) {
            started += 1;
            if (started == 1) IncomingCallHost.setForeground(true);
        }

        @Override
        public void onActivityStopped(@NonNull Activity activity) {
            started = Math.max(0, started - 1);
            if (started == 0) IncomingCallHost.setForeground(false);
        }

        @Override public void onActivityCreated(@NonNull Activity activity, @Nullable Bundle savedInstanceState) {}
        @Override public void onActivityResumed(@NonNull Activity activity) {}
        @Override public void onActivityPaused(@NonNull Activity activity) {}
        @Override public void onActivitySaveInstanceState(@NonNull Activity activity, @NonNull Bundle outState) {}
        @Override public void onActivityDestroyed(@NonNull Activity activity) {}
    }
}
