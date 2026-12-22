package com.nextvo.zenitsu.data;

import org.json.JSONObject;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

import okhttp3.Call;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * The one HTTP client for the NEXTVO mobile API.
 *
 * Every protected route takes the Supabase access token as {@code Authorization: Bearer}.
 * A 401 triggers exactly one refresh attempt and one retry — never a loop. A 403 ends the
 * session. Errors are surfaced as {@link ApiException} with the backend's own sentence so
 * the UI always shows what actually happened.
 */
public final class MobileApi {
    private static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");
    private static final int CONNECT_TIMEOUT_SECONDS = 20;
    private static final int READ_TIMEOUT_SECONDS = 75;
    private static final int SHORT_READ_TIMEOUT_SECONDS = 30;

    private static final OkHttpClient CLIENT = new OkHttpClient.Builder()
            .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(SHORT_READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .build();

    /** A long-running client for chat/turn calls whose route declares maxDuration=60. */
    private static final OkHttpClient LONG_CLIENT = CLIENT.newBuilder()
            .readTimeout(90, TimeUnit.SECONDS)
            .build();

    public interface TokenProvider {
        String accessToken();
        /** Refreshes the session once. Returns true when a new access token is available. */
        boolean refresh();
    }

    private static final Object LOCK = new Object();
    private static String baseUrl = null;
    private static TokenProvider tokenProvider = null;

    private MobileApi() {}

    /** Called once from ZenitsuApp so the client uses the compiled base URL. */
    public static void init(String apiBaseUrl) {
        baseUrl = trimTrailingSlash(apiBaseUrl);
    }

    public static void setTokenProvider(TokenProvider provider) {
        tokenProvider = provider;
    }

    public static String baseUrl() {
        return baseUrl;
    }

    private static String trimTrailingSlash(String value) {
        if (value == null) return "";
        String out = value.trim();
        while (out.endsWith("/")) out = out.substring(0, out.length() - 1);
        return out;
    }

    /** Unauthenticated JSON POST, used only for sign-in and refresh. */
    public static JSONObject postPublic(String path, JSONObject body) throws ApiException {
        return execute(request(path, "POST", body, null), false);
    }

    /** Bearer-authenticated JSON POST. Refreshes and retries once on 401. */
    public static JSONObject post(String path, JSONObject body) throws ApiException {
        return executeAuthed("POST", path, body, false);
    }

    /** Bearer-authenticated JSON POST with the long read timeout (chat, turns, summaries). */
    public static JSONObject postLong(String path, JSONObject body) throws ApiException {
        return executeAuthed("POST", path, body, true);
    }

    public static JSONObject patch(String path, JSONObject body) throws ApiException {
        return executeAuthed("PATCH", path, body, false);
    }

    public static JSONObject get(String path) throws ApiException {
        return executeAuthed("GET", path, null, false);
    }

    public static JSONObject delete(String path, JSONObject body) throws ApiException {
        return executeAuthed("DELETE", path, body, false);
    }

    public static JSONObject postEmpty(String path) throws ApiException {
        return executeAuthed("POST", path, null, false);
    }

    /** A response that is still open, together with the call that produced it. */
    public static final class Opened {
        public final Call call;
        public final Response response;

        Opened(Call call, Response response) {
            this.call = call;
            this.response = response;
        }
    }

    /**
     * Opens a bearer-authenticated streaming POST and hands back the still-open response.
     *
     * The caller reads the body incrementally and MUST close it. Exactly one refresh
     * retry, same as every other call: a stream that 401s is retried once, never looped.
     * The call travels with the response so the reader can cancel an in-flight read.
     */
    public static Opened openStream(String path, JSONObject body) throws ApiException {
        TokenProvider provider = tokenProvider;
        if (provider == null) {
            throw new ApiException(401, "Sign in is required.", null, "");
        }
        String token = provider.accessToken();
        if (token == null && provider.refresh()) token = provider.accessToken();

        try {
            return open(request(path, "POST", body, token));
        } catch (ApiException first) {
            if (!(first.isUnauthorized() || first.isForbidden()) || first.isForbidden()) throw first;
            synchronized (LOCK) {
                if (!provider.refresh()) throw first;
            }
            String refreshed = provider.accessToken();
            if (refreshed == null) throw first;
            return open(request(path, "POST", body, refreshed));
        }
    }

    /** Executes the request, returning a successful response unread for the caller to stream. */
    private static Opened open(Request request) throws ApiException {
        try {
            Call call = LONG_CLIENT.newCall(request);
            Response response = call.execute();
            if (response.isSuccessful()) return new Opened(call, response);
            String raw;
            try {
                ResponseBody responseBody = response.body();
                raw = responseBody == null ? "" : responseBody.string();
            } catch (IOException readFailure) {
                raw = "";
            }
            response.close();
            JSONObject parsed = Json.parseObject(raw);
            throw new ApiException(
                    response.code(),
                    Json.str(parsed, "error"),
                    Json.str(parsed, "failure"),
                    raw);
        } catch (IOException e) {
            throw new ApiException(0, "Could not reach the server. Check the connection and try again.", "network", "");
        }
    }

    private static JSONObject executeAuthed(String method, String path, JSONObject body, boolean longCall)
            throws ApiException {
        TokenProvider provider = tokenProvider;
        if (provider == null) {
            throw new ApiException(401, "Sign in is required.", null, "");
        }

        // Proactively refresh if the token is known to be stale and a refresh is possible.
        String token = provider.accessToken();
        if (token == null) {
            if (provider.refresh()) token = provider.accessToken();
        }

        try {
            return execute(request(path, method, body, token), longCall);
        } catch (ApiException first) {
            if (!(first.isUnauthorized() || first.isForbidden())) throw first;
            if (first.isForbidden()) {
                // 403 means a valid session for a non-admin account. Refreshing will not change it.
                throw first;
            }

            synchronized (LOCK) {
                if (!provider.refresh()) throw first;
            }
            String refreshed = provider.accessToken();
            if (refreshed == null) throw first;
            // Exactly one retry. A second 401 is returned to the caller as the end of the session.
            return execute(request(path, method, body, refreshed), longCall);
        }
    }

    private static Request request(String path, String method, JSONObject body, String token) {
        Request.Builder builder = new Request.Builder()
                .url(baseUrl + path)
                .header("Accept", "application/json")
                .header("User-Agent", "ZenitsuAndroid/1.0");
        if (token != null) builder.header("Authorization", "Bearer " + token);

        RequestBody requestBody = null;
        if (body != null) requestBody = RequestBody.create(body.toString(), JSON);

        if ("GET".equals(method)) {
            builder.get();
        } else if ("DELETE".equals(method)) {
            if (requestBody == null) requestBody = RequestBody.create("", JSON);
            builder.delete(requestBody);
        } else if ("PATCH".equals(method)) {
            if (requestBody == null) requestBody = RequestBody.create("{}", JSON);
            builder.patch(requestBody);
        } else {
            if (requestBody == null) requestBody = RequestBody.create("", JSON);
            builder.post(requestBody);
        }
        return builder.build();
    }

    private static JSONObject execute(Request request, boolean longCall) throws ApiException {
        OkHttpClient client = longCall ? LONG_CLIENT : CLIENT;
        Call call = client.newCall(request);
        try (Response response = call.execute()) {
            int status = response.code();
            ResponseBody responseBody = response.body();
            String raw = responseBody == null ? "" : responseBody.string();
            JSONObject parsed = Json.parseObject(raw);

            if (status >= 200 && status < 300) {
                return parsed;
            }

            String message = Json.str(parsed, "error");
            String failure = Json.str(parsed, "failure");
            if (failure == null && status == 401) failure = "unauthorized";
            throw new ApiException(status, message, failure, raw);
        } catch (IOException e) {
            String message = e.getMessage() == null ? "" : e.getMessage().toLowerCase();
            if (message.contains("timeout") || message.contains("timed out")) {
                throw new ApiException(504, "The server took too long to answer. Try again.", "timeout", "");
            }
            throw new ApiException(0, "Could not reach the server. Check the connection and try again.", "network", "");
        }
    }
}
