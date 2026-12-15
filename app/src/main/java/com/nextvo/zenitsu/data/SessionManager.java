package com.nextvo.zenitsu.data;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * The single source of truth for "am I signed in as an administrator".
 *
 * Holds the tokens (through {@link TokenStore}), performs the one refresh the API client
 * is allowed to attempt per failed request, and notifies listeners when the session ends
 * so every open screen can return to sign-in exactly once. Refresh is serialized: two
 * concurrent 401s produce one refresh call, not two racing ones.
 */
public final class SessionManager implements MobileApi.TokenProvider {
    public interface Listener {
        void onSessionEnded(String reason);
    }

    private static SessionManager instance;

    private final TokenStore tokens;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Listener> listeners = new ArrayList<>();
    private final Object refreshLock = new Object();
    private volatile boolean refreshing = false;

    private SessionManager(Context context) {
        this.tokens = TokenStore.get(context);
    }

    public static synchronized SessionManager get(Context context) {
        if (instance == null) {
            instance = new SessionManager(context.getApplicationContext());
            MobileApi.setTokenProvider(instance);
        }
        return instance;
    }

    public TokenStore tokens() {
        return tokens;
    }

    public boolean isSignedIn() {
        return tokens.hasSession();
    }

    public String email() {
        return tokens.email();
    }

    public void addListener(Listener listener) {
        if (listener != null && !listeners.contains(listener)) listeners.add(listener);
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    public void onAuthenticated(JSONObject response) {
        String access = Json.str(response, "access_token");
        String refresh = Json.str(response, "refresh_token");
        int expiresIn = Json.integer(response, "expires_in", 3600);
        if (access != null && refresh != null) {
            tokens.saveSession(access, refresh, expiresIn);
        }
    }

    public void saveAdminIdentity(String adminId, String email) {
        tokens.saveAdmin(adminId, email);
    }

    /** Ends the local session and tells open screens. The server token is revoked separately. */
    public void signOutLocally(String reason) {
        tokens.clear();
        List<Listener> snapshot = new ArrayList<>(listeners);
        main.post(() -> {
            for (Listener listener : snapshot) listener.onSessionEnded(reason == null ? "signed_out" : reason);
        });
    }

    /**
     * Refreshes the access token once. Returns false when the refresh token is missing,
     * rejected (401/403), or the network could not be reached. A rejected refresh ends the
     * session; a network failure leaves it alone so the owner can retry on a connection.
     */
    @Override
    public boolean refresh() {
        synchronized (refreshLock) {
            if (refreshing) return false;
            String refreshToken = tokens.refreshToken();
            if (refreshToken == null) return false;
            refreshing = true;
            try {
                JSONObject response = MobileApi.postPublic(
                        "/api/mobile/auth/refresh",
                        Json.of("refresh_token", refreshToken));
                onAuthenticated(response);
                return tokens.accessToken() != null;
            } catch (ApiException e) {
                if (e.status == 401 || e.status == 403) {
                    signOutLocally("refresh_rejected");
                }
                return false;
            } finally {
                refreshing = false;
            }
        }
    }

    @Override
    public String accessToken() {
        return tokens.accessToken();
    }
}
