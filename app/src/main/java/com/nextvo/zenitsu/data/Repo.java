package com.nextvo.zenitsu.data;

import org.json.JSONObject;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Every mobile API call the app makes, in one place.
 *
 * No screen builds a URL. Each method maps one endpoint to one model and lets an
 * {@link ApiException} carry the backend's own message upward. Blocking calls: the
 * repository is only ever invoked from {@link com.nextvo.zenitsu.util.Async#io}.
 */
public final class Repo {
    private Repo() {}

    // ---------------------------------------------------------------------------------
    // Auth
    // ---------------------------------------------------------------------------------

    public static JSONObject login(String email, String password) throws ApiException {
        return MobileApi.postPublic("/api/mobile/auth/login", Json.of("email", email, "password", password));
    }

    /** Validates the current token and returns { adminId, email }. */
    public static String[] whoAmI() throws ApiException {
        JSONObject response = MobileApi.get("/api/mobile/auth/login");
        JSONObject admin = Json.obj(response, "admin");
        return new String[] { Json.str(admin, "id", ""), Json.str(admin, "email", "") };
    }

    public static void logout() throws ApiException {
        MobileApi.postEmpty("/api/mobile/auth/logout");
    }

    // ---------------------------------------------------------------------------------
    // Home, chat, conversations
    // ---------------------------------------------------------------------------------

    public static Models.Home home() throws ApiException {
        return Models.Home.fromJson(MobileApi.get("/api/mobile/home"));
    }

    public static Models.ChatReply chat(String message, String conversationId) throws ApiException {
        JSONObject body = Json.of("message", message);
        if (conversationId != null) {
            try {
                body.put("conversation_id", conversationId);
            } catch (Exception ignored) {
                // json put of a String cannot fail.
            }
        }
        return Models.ChatReply.fromJson(MobileApi.postLong("/api/mobile/chat", body));
    }

    public static List<Models.ConversationSummaryItem> conversations() throws ApiException {
        JSONObject response = MobileApi.get("/api/mobile/conversations?limit=50");
        List<Models.ConversationSummaryItem> out = new ArrayList<>();
        for (JSONObject o : Json.objectList(Json.arr(response, "conversations"))) {
            out.add(new Models.ConversationSummaryItem(
                    Json.str(o, "id", ""),
                    Json.str(o, "title", "Conversation"),
                    Json.str(o, "updatedAt", ""),
                    Json.str(o, "lastMessageAt"),
                    Json.integer(o, "messageCount", 0),
                    Json.str(o, "snippet")));
        }
        return out;
    }

    public static Models.ConversationPage conversation(String id) throws ApiException {
        JSONObject response = MobileApi.get("/api/mobile/conversations/" + encode(id) + "?limit=100");
        JSONObject meta = Json.obj(response, "conversation");
        List<Models.ChatMessage> messages = new ArrayList<>();
        for (JSONObject o : Json.objectList(Json.arr(response, "messages"))) {
            messages.add(new Models.ChatMessage(
                    Json.longOrNull(o, "id") == null ? 0L : Json.longOrNull(o, "id"),
                    Json.str(o, "role", "assistant"),
                    Json.str(o, "content", ""),
                    Json.str(o, "createdAt", "")));
        }
        return new Models.ConversationPage(
                Json.str(meta, "id", id),
                Json.str(meta, "title", "Conversation"),
                messages,
                Json.bool(response, "hasMore", false));
    }

    /** Optional server TTS for a chat reply. Returns null when unavailable rather than failing. */
    public static Models.Voice speak(String text, String surface) {
        try {
            JSONObject body = Json.of("text", text);
            if (surface != null) {
                try {
                    body.put("surface", surface);
                } catch (Exception ignored) {
                    // String put cannot fail.
                }
            }
            JSONObject response = MobileApi.postLong("/api/mobile/speak", body);
            String audio = Json.str(response, "audioBase64");
            if (audio == null) return null;
            byte[] bytes;
            try {
                bytes = android.util.Base64.decode(audio, android.util.Base64.DEFAULT);
            } catch (IllegalArgumentException e) {
                return null;
            }
            return new Models.Voice(true, bytes, Json.str(response, "contentType"), null);
        } catch (ApiException e) {
            return null;
        }
    }

    // ---------------------------------------------------------------------------------
    // Calls
    // ---------------------------------------------------------------------------------

    public static Models.StartResult startCall(String conversationId) throws ApiException {
        JSONObject body = new JSONObject();
        if (conversationId != null) {
            try {
                body.put("conversationId", conversationId);
            } catch (Exception ignored) {
                // String put cannot fail.
            }
        }
        JSONObject response = MobileApi.post("/api/mobile/calls", body);
        return new Models.StartResult(
                Models.Session.fromJson(Json.obj(response, "session")),
                Json.integer(response, "maxSeconds", 900));
    }

    public static Models.Session endCall(String sessionId, String reason) throws ApiException {
        JSONObject response = MobileApi.patch(
                "/api/mobile/calls",
                Json.of("sessionId", sessionId, "reason", reason == null ? "owner" : reason));
        return Models.Session.fromJson(Json.obj(response, "session"));
    }

    public static Models.RingingCall ringingCall() throws ApiException {
        JSONObject response = MobileApi.get("/api/mobile/calls/ring");
        return Models.RingingCall.fromJson(Json.obj(response, "call"));
    }

    /** Adopts a known ringing call and returns it even if the generic ring sweep would not. */
    public static Models.RingingCall adoptCall(String callId) throws ApiException {
        JSONObject response = MobileApi.get("/api/mobile/calls/ring?adopt=" + encode(callId));
        return Models.RingingCall.fromJson(Json.obj(response, "call"));
    }

    public static Models.AnswerResult answerCall(String callId) throws ApiException {
        JSONObject response = MobileApi.post("/api/mobile/calls/ring", Json.of("callId", callId, "action", "answer"));
        JSONObject call = Json.obj(response, "call");
        return new Models.AnswerResult(
                Json.str(call, "id", callId),
                Json.str(call, "openingMessage"),
                Json.str(call, "startedAt"));
    }

    public static void declineCall(String callId) throws ApiException {
        MobileApi.post("/api/mobile/calls/ring", Json.of("callId", callId, "action", "decline"));
    }

    public static void markMissed(String callId) {
        try {
            MobileApi.post("/api/mobile/calls/ring", Json.of("callId", callId, "action", "missed"));
        } catch (ApiException ignored) {
            // A sweep failure must not block the UI from closing the ring.
        }
    }

    public static Models.TurnResult callTurn(String sessionId, String text, String source, int atSeconds) throws ApiException {
        JSONObject body = Json.of("sessionId", sessionId, "text", text, "source", source);
        try {
            body.put("atSeconds", atSeconds);
        } catch (Exception ignored) {
            // Integer put cannot fail.
        }
        return Models.TurnResult.fromJson(MobileApi.postLong("/api/mobile/calls/turn", body));
    }

    public static JSONObject triggerDispatch() throws ApiException {
        return MobileApi.postEmpty("/api/mobile/calls/dispatch");
    }

    /**
     * The call list. `direction` and `status` are pushed into the database rather than
     * applied to the page it returns, so the rows come back already filtered and the
     * page is a page of matches instead of a window the client then narrows.
     */
    public static List<Models.CallHistoryItem> callHistory(String query, String direction, String status) throws ApiException {
        String path = "/api/mobile/calls/history?limit=100";
        if (query != null && !query.trim().isEmpty()) path += "&q=" + encode(query.trim());
        if (direction != null && !direction.isEmpty()) path += "&direction=" + encode(direction);
        if (status != null && !status.isEmpty()) path += "&status=" + encode(status);
        JSONObject response = MobileApi.get(path);
        List<Models.CallHistoryItem> out = new ArrayList<>();
        for (JSONObject o : Json.objectList(Json.arr(response, "calls"))) {
            out.add(Models.CallHistoryItem.fromJson(o));
        }
        return out;
    }

    /**
     * Asks the server to ring this phone on demand. The ring is created by
     * `nextvo_test_ring`, which applies the incoming-calls switch, the one-live-call rule
     * and the daily ceiling in Postgres — a refusal comes back as an ApiException with
     * the reason the owner needs to read, not as a silent no-op.
     */
    public static String testIncomingCall() throws ApiException {
        JSONObject response = MobileApi.postEmpty("/api/mobile/calls/test-ring");
        return Json.str(response, "callId", null);
    }

    public static Models.CallDetail callDetail(String callId, boolean summarize) throws ApiException {
        String path = "/api/mobile/calls/" + encode(callId) + (summarize ? "?summarize=1" : "");
        JSONObject response = MobileApi.get(path);
        JSONObject call = Json.obj(response, "call");
        List<Models.TranscriptTurn> turns = new ArrayList<>();
        for (JSONObject turn : Json.objectList(Json.arr(response, "turns"))) {
            turns.add(new Models.TranscriptTurn(
                    Json.integer(turn, "seq", 0),
                    Json.str(turn, "role", "owner"),
                    Json.str(turn, "content", ""),
                    Json.str(turn, "origin", ""),
                    Json.str(turn, "createdAt", "")));
        }
        return new Models.CallDetail(
                Json.str(call, "id", callId),
                Json.str(call, "status", ""),
                Json.str(call, "direction", "outgoing"),
                Json.str(call, "transport", "mobile"),
                Json.str(call, "startedAt", ""),
                Json.str(call, "endedAt"),
                Json.str(call, "endedReason"),
                Json.str(call, "ringReason"),
                Json.str(call, "openingMessage"),
                turns,
                Models.CallSummary.fromJson(Json.obj(response, "summary")),
                Json.bool(response, "summaryPending", false));
    }

    public static Models.CallSummary summarizeCall(String callId) throws ApiException {
        JSONObject response = MobileApi.postLong("/api/mobile/calls/" + encode(callId) + "/summary", new JSONObject());
        return Models.CallSummary.fromJson(Json.obj(response, "summary"));
    }

    // ---------------------------------------------------------------------------------
    // Settings, devices, diagnostics, approvals
    // ---------------------------------------------------------------------------------

    public static Models.MobileSettings settings() throws ApiException {
        JSONObject response = MobileApi.get("/api/mobile/settings");
        return Models.MobileSettings.fromJson(Json.obj(response, "settings"));
    }

    public static Models.MobileSettings patchSettings(JSONObject change) throws ApiException {
        JSONObject response = MobileApi.patch("/api/mobile/settings", change);
        return Models.MobileSettings.fromJson(Json.obj(response, "settings"));
    }

    public static List<Models.DeviceInfo> devices() throws ApiException {
        JSONObject response = MobileApi.get("/api/mobile/devices");
        List<Models.DeviceInfo> out = new ArrayList<>();
        for (JSONObject o : Json.objectList(Json.arr(response, "devices"))) {
            out.add(Models.DeviceInfo.fromJson(o));
        }
        return out;
    }

    public static void registerDevice(String token, String deviceName, String appVersion) throws ApiException {
        MobileApi.post(
                "/api/mobile/devices",
                Json.of("token", token, "device_name", deviceName, "app_version", appVersion, "platform", "android"));
    }

    public static void revokeDevice(String token) throws ApiException {
        MobileApi.delete("/api/mobile/devices", Json.of("token", token));
    }

    public static Models.Diagnostics diagnostics(boolean deep) throws ApiException {
        return Models.Diagnostics.fromJson(MobileApi.get("/api/mobile/diagnostics" + (deep ? "?deep=1" : "")));
    }

    public static List<Models.Approval> approvals(String status, String query) throws ApiException {
        String path = "/api/mobile/approvals?status=" + encode(status == null || status.isEmpty() ? "pending" : status);
        if (query != null && !query.trim().isEmpty()) path += "&q=" + encode(query.trim());
        JSONObject response = MobileApi.get(path);
        List<Models.Approval> out = new ArrayList<>();
        for (JSONObject o : Json.objectList(Json.arr(response, "approvals"))) {
            out.add(Models.Approval.fromJson(o));
        }
        return out;
    }

    public static JSONObject decideApproval(String id, boolean approve, String note) throws ApiException {
        JSONObject body = Json.of("approve", approve);
        if (note != null && !note.trim().isEmpty()) {
            try {
                body.put("note", note.trim());
            } catch (Exception ignored) {
                // String put cannot fail.
            }
        }
        return MobileApi.post("/api/mobile/approvals/" + encode(id) + "/decide", body);
    }

    private static String encode(String value) {
        try {
            return URLEncoder.encode(value, StandardCharsets.UTF_8.name());
        } catch (Exception e) {
            return value;
        }
    }
}
