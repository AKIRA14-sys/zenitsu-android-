package com.nextvo.zenitsu.data;

/**
 * A failed API call, carrying enough for the UI to say what happened.
 *
 * {@link #status} is the HTTP status (0 for a network/timeout failure before a response
 * arrived). {@code failure} is the backend's machine-readable failure code when it sent
 * one (for example {@code budget_exhausted} or {@code all_unavailable}). {@code message}
 * is always a sentence fit to show the owner.
 */
public class ApiException extends Exception {
    public final int status;
    public final String failure;
    public final String body;

    public ApiException(int status, String message, String failure, String body) {
        super(message == null || message.trim().isEmpty() ? defaultMessage(status) : message);
        this.status = status;
        this.failure = failure;
        this.body = body == null ? "" : body;
    }

    public boolean isUnauthorized() {
        return status == 401;
    }

    public boolean isForbidden() {
        return status == 403;
    }

    public boolean isNotConfigured() {
        return status == 503;
    }

    public boolean isConflict() {
        return status == 409;
    }

    public boolean isNotFound() {
        return status == 404;
    }

    public boolean isNetwork() {
        return status == 0;
    }

    private static String defaultMessage(int status) {
        if (status == 0) return "Could not reach the server. Check the connection and try again.";
        if (status == 401) return "Your session has expired. Sign in again.";
        if (403 == status) return "This account is not an administrator.";
        if (status == 429) return "Daily limit reached. Try again tomorrow.";
        if (status == 502) return "Zenitsu could not reach a provider. Nothing was changed.";
        if (status == 503) return "Zenitsu is not configured on the server.";
        if (status == 504) return "The server took too long to answer. Try again.";
        return "The request failed (" + status + ").";
    }
}
