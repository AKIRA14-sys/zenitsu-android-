package com.nextvo.zenitsu.data;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Plain data holders for the mobile API responses. One file because each class is a
 * handful of final fields with a static {@code fromJson}; splitting them into ten files
 * would add ceremony without adding clarity.
 */
public final class Models {
    private Models() {}

    // ---------------------------------------------------------------------------------
    // Home
    // ---------------------------------------------------------------------------------

    public static final class NotificationItem {
        public final long id;
        public final String kind;
        public final String title;
        public final String status;
        public final String detail;
        public final String createdAt;

        NotificationItem(long id, String kind, String title, String status, String detail, String createdAt) {
            this.id = id;
            this.kind = kind;
            this.title = title;
            this.status = status;
            this.detail = detail;
            this.createdAt = createdAt;
        }

        static NotificationItem fromJson(JSONObject o) {
            return new NotificationItem(
                    Json.longOrNull(o, "id") == null ? 0L : Json.longOrNull(o, "id"),
                    Json.str(o, "kind", ""),
                    Json.str(o, "title", "Notification"),
                    Json.str(o, "status", ""),
                    Json.str(o, "detail"),
                    Json.str(o, "createdAt", ""));
        }
    }

    public static final class Briefing {
        public final boolean enabled;
        public final String kind;
        public final String at;
        public final String label;
        public final List<String> disabled;

        Briefing(boolean enabled, String kind, String at, String label, List<String> disabled) {
            this.enabled = enabled;
            this.kind = kind;
            this.at = at;
            this.label = label;
            this.disabled = disabled;
        }

        static Briefing fromJson(JSONObject o) {
            if (o == null) return new Briefing(false, "", null, "Briefing", new ArrayList<>());
            return new Briefing(
                    Json.bool(o, "enabled", false),
                    Json.str(o, "kind", ""),
                    Json.str(o, "at"),
                    Json.str(o, "label", "Briefing"),
                    Json.stringList(Json.arr(o, "disabled")));
        }
    }

    public static final class ConversationSummaryItem {
        public final String id;
        public final String title;
        public final String updatedAt;
        public final String lastMessageAt;
        public final int messageCount;
        public final String snippet;

        ConversationSummaryItem(String id, String title, String updatedAt, String lastMessageAt, int messageCount, String snippet) {
            this.id = id;
            this.title = title;
            this.updatedAt = updatedAt;
            this.lastMessageAt = lastMessageAt;
            this.messageCount = messageCount;
            this.snippet = snippet;
        }
    }

    public static final class Home {
        public final String email;
        public final String serverTime;
        public final ConversationSummaryItem lastConversation;
        public final Briefing nextBriefing;
        public final List<NotificationItem> notifications;

        Home(String email, String serverTime, ConversationSummaryItem lastConversation, Briefing nextBriefing, List<NotificationItem> notifications) {
            this.email = email;
            this.serverTime = serverTime;
            this.lastConversation = lastConversation;
            this.nextBriefing = nextBriefing;
            this.notifications = notifications;
        }

        public static Home fromJson(JSONObject o) {
            JSONObject account = Json.obj(o, "account");
            JSONObject lastRaw = Json.obj(o, "lastConversation");
            ConversationSummaryItem last = null;
            if (lastRaw != null && Json.str(lastRaw, "id") != null) {
                last = new ConversationSummaryItem(
                        Json.str(lastRaw, "id"),
                        Json.str(lastRaw, "title", "Conversation"),
                        Json.str(lastRaw, "lastMessageAt", ""),
                        Json.str(lastRaw, "lastMessageAt"),
                        Json.integer(lastRaw, "messageCount", 0),
                        Json.str(lastRaw, "snippet"));
            }
            List<NotificationItem> notifications = new ArrayList<>();
            for (JSONObject item : Json.objectList(Json.arr(o, "notifications"))) {
                notifications.add(NotificationItem.fromJson(item));
            }
            return new Home(
                    Json.str(account, "email", ""),
                    Json.str(o, "serverTime", ""),
                    last,
                    Briefing.fromJson(Json.obj(o, "nextBriefing")),
                    notifications);
        }
    }

    // ---------------------------------------------------------------------------------
    // Chat
    // ---------------------------------------------------------------------------------

    public static final class ToolRead {
        public final String tool;
        public final boolean dataAvailable;
        public final String note;

        ToolRead(String tool, boolean dataAvailable, String note) {
            this.tool = tool;
            this.dataAvailable = dataAvailable;
            this.note = note;
        }
    }

    public static final class ChatReply {
        public final String reply;
        public final String conversationId;
        public final String provider;
        public final String model;
        public final boolean stored;
        public final List<ToolRead> tools;

        ChatReply(String reply, String conversationId, String provider, String model, boolean stored, List<ToolRead> tools) {
            this.reply = reply;
            this.conversationId = conversationId;
            this.provider = provider;
            this.model = model;
            this.stored = stored;
            this.tools = tools;
        }

        public static ChatReply fromJson(JSONObject o) {
            List<ToolRead> tools = new ArrayList<>();
            for (JSONObject tool : Json.objectList(Json.arr(o, "tool_results"))) {
                tools.add(new ToolRead(
                        Json.str(tool, "tool", ""),
                        Json.bool(tool, "data_available", false),
                        Json.str(tool, "note")));
            }
            return new ChatReply(
                    Json.str(o, "reply", ""),
                    Json.str(o, "conversation_id"),
                    Json.str(o, "provider"),
                    Json.str(o, "model"),
                    Json.bool(o, "stored", true),
                    tools);
        }
    }

    public static final class ChatMessage {
        public final long id;
        public final String role;
        public final String content;
        public final String createdAt;

        public ChatMessage(long id, String role, String content, String createdAt) {
            this.id = id;
            this.role = role;
            this.content = content;
            this.createdAt = createdAt;
        }
    }

    public static final class ConversationPage {
        public final String title;
        public final String id;
        public final List<ChatMessage> messages;
        public final boolean hasMore;

        ConversationPage(String id, String title, List<ChatMessage> messages, boolean hasMore) {
            this.id = id;
            this.title = title;
            this.messages = messages;
            this.hasMore = hasMore;
        }
    }

    // ---------------------------------------------------------------------------------
    // Calls
    // ---------------------------------------------------------------------------------

    public static final class Session {
        public final String id;
        public final String status;
        public final String direction;
        public final String transport;
        public final String startedAt;
        public final String endedAt;
        public final String endedReason;

        Session(String id, String status, String direction, String transport, String startedAt, String endedAt, String endedReason) {
            this.id = id;
            this.status = status;
            this.direction = direction;
            this.transport = transport;
            this.startedAt = startedAt;
            this.endedAt = endedAt;
            this.endedReason = endedReason;
        }

        static Session fromJson(JSONObject o) {
            if (o == null) return null;
            String id = Json.str(o, "id");
            if (id == null) return null;
            return new Session(
                    id,
                    Json.str(o, "status", ""),
                    Json.str(o, "direction", "outgoing"),
                    Json.str(o, "transport", "mobile"),
                    Json.str(o, "startedAt", ""),
                    Json.str(o, "endedAt"),
                    Json.str(o, "endedReason"));
        }
    }

    public static final class StartResult {
        public final Session session;
        public final int maxSeconds;

        StartResult(Session session, int maxSeconds) {
            this.session = session;
            this.maxSeconds = maxSeconds;
        }
    }

    public static final class RingingCall {
        public final String id;
        public final String status;
        public final String reason;
        public final String openingMessage;
        public final String startedAt;
        public final String expiresAt;
        public final String productName;

        RingingCall(String id, String status, String reason, String openingMessage, String startedAt, String expiresAt, String productName) {
            this.id = id;
            this.status = status;
            this.reason = reason;
            this.openingMessage = openingMessage;
            this.startedAt = startedAt;
            this.expiresAt = expiresAt;
            this.productName = productName;
        }

        static RingingCall fromJson(JSONObject o) {
            if (o == null) return null;
            String id = Json.str(o, "id");
            if (id == null) return null;
            return new RingingCall(
                    id,
                    Json.str(o, "status", "ringing"),
                    Json.str(o, "reason"),
                    Json.str(o, "openingMessage"),
                    Json.str(o, "startedAt"),
                    Json.str(o, "expiresAt"),
                    Json.str(o, "productName"));
        }
    }

    public static final class AnswerResult {
        public final String callId;
        public final String openingMessage;
        public final String startedAt;

        AnswerResult(String callId, String openingMessage, String startedAt) {
            this.callId = callId;
            this.openingMessage = openingMessage;
            this.startedAt = startedAt;
        }
    }

    public static final class Voice {
        public final boolean generated;
        public final byte[] audio;
        public final String contentType;
        public final String reason;

        Voice(boolean generated, byte[] audio, String contentType, String reason) {
            this.generated = generated;
            this.audio = audio;
            this.contentType = contentType;
            this.reason = reason;
        }
    }

    public static final class TurnResult {
        public final String reply;
        public final String provider;
        public final boolean dataAvailable;
        public final List<String> unavailable;
        public final Voice voice;
        public final boolean ended;
        public final String endReason;
        public final String endMessage;
        public final String origin;

        TurnResult(String reply, String provider, boolean dataAvailable, List<String> unavailable, Voice voice, boolean ended, String endReason, String endMessage, String origin) {
            this.reply = reply;
            this.provider = provider;
            this.dataAvailable = dataAvailable;
            this.unavailable = unavailable;
            this.voice = voice;
            this.ended = ended;
            this.endReason = endReason;
            this.endMessage = endMessage;
            this.origin = origin;
        }

        public static TurnResult fromJson(JSONObject o) {
            JSONObject voiceObj = Json.obj(o, "voice");
            Voice voice = new Voice(
                    Json.bool(voiceObj, "generated", false),
                    decodeBase64(Json.str(voiceObj, "audioBase64")),
                    Json.str(voiceObj, "contentType"),
                    Json.str(voiceObj, "reason"));
            return new TurnResult(
                    Json.str(o, "reply", ""),
                    Json.str(o, "provider"),
                    Json.bool(o, "dataAvailable", false),
                    Json.stringList(Json.arr(o, "unavailable")),
                    voice,
                    Json.bool(o, "ended", false),
                    Json.str(o, "end_reason"),
                    Json.str(o, "endMessage"),
                    Json.str(o, "origin"));
        }
    }

    public static final class CallHistoryItem {
        public final String id;
        public final String status;
        public final String direction;
        public final String transport;
        public final String startedAt;
        public final String endedAt;
        public final String endedReason;
        public final String ringReason;
        public final String note;
        public final int turnCount;
        public final String openingLine;
        public final String summary;
        public final List<String> followUps;

        CallHistoryItem(String id, String status, String direction, String transport, String startedAt, String endedAt, String endedReason, String ringReason, String note, int turnCount, String openingLine, String summary, List<String> followUps) {
            this.id = id;
            this.status = status;
            this.direction = direction;
            this.transport = transport;
            this.startedAt = startedAt;
            this.endedAt = endedAt;
            this.endedReason = endedReason;
            this.ringReason = ringReason;
            this.note = note;
            this.turnCount = turnCount;
            this.openingLine = openingLine;
            this.summary = summary;
            this.followUps = followUps;
        }

        public static CallHistoryItem fromJson(JSONObject o) {
            return new CallHistoryItem(
                    Json.str(o, "id", ""),
                    Json.str(o, "status", ""),
                    Json.str(o, "direction", "outgoing"),
                    Json.str(o, "transport", "mobile"),
                    Json.str(o, "startedAt", ""),
                    Json.str(o, "endedAt"),
                    Json.str(o, "endedReason"),
                    Json.str(o, "ringReason"),
                    Json.str(o, "note"),
                    Json.integer(o, "turnCount", 0),
                    Json.str(o, "openingLine"),
                    Json.str(o, "summary"),
                    Json.stringList(Json.arr(o, "followUps")));
        }
    }

    public static final class TranscriptTurn {
        public final int seq;
        public final String role;
        public final String content;
        public final String origin;
        public final String createdAt;

        public TranscriptTurn(int seq, String role, String content, String origin, String createdAt) {
            this.seq = seq;
            this.role = role;
            this.content = content;
            this.origin = origin;
            this.createdAt = createdAt;
        }
    }

    public static final class CallSummary {
        public final String id;
        public final String summary;
        public final List<String> followUps;
        public final String provider;
        public final String model;
        public final String createdAt;

        public CallSummary(String id, String summary, List<String> followUps, String provider, String model, String createdAt) {
            this.id = id;
            this.summary = summary;
            this.followUps = followUps;
            this.provider = provider;
            this.model = model;
            this.createdAt = createdAt;
        }

        public static CallSummary fromJson(JSONObject o) {
            if (o == null || Json.str(o, "summary") == null) return null;
            return new CallSummary(
                    Json.str(o, "id", ""),
                    Json.str(o, "summary", ""),
                    Json.stringList(Json.arr(o, "followUps")),
                    Json.str(o, "provider"),
                    Json.str(o, "model"),
                    Json.str(o, "createdAt"));
        }
    }

    public static final class CallDetail {
        public final String id;
        public final String status;
        public final String direction;
        public final String transport;
        public final String startedAt;
        public final String endedAt;
        public final String endedReason;
        public final String ringReason;
        public final String openingMessage;
        public final List<TranscriptTurn> turns;
        public final CallSummary summary;
        public final boolean summaryPending;

        CallDetail(String id, String status, String direction, String transport, String startedAt, String endedAt, String endedReason, String ringReason, String openingMessage, List<TranscriptTurn> turns, CallSummary summary, boolean summaryPending) {
            this.id = id;
            this.status = status;
            this.direction = direction;
            this.transport = transport;
            this.startedAt = startedAt;
            this.endedAt = endedAt;
            this.endedReason = endedReason;
            this.ringReason = ringReason;
            this.openingMessage = openingMessage;
            this.turns = turns;
            this.summary = summary;
            this.summaryPending = summaryPending;
        }
    }

    // ---------------------------------------------------------------------------------
    // Settings, diagnostics, devices, approvals
    // ---------------------------------------------------------------------------------

    public static final class QuietHours {
        public final int from;
        public final int to;

        QuietHours(int from, int to) {
            this.from = from;
            this.to = to;
        }

        public String label() {
            return String.format(java.util.Locale.US, "%02d:00 – %02d:00", from, to);
        }
    }

    /** The server validates 0–23; this only keeps a malformed payload from reaching a label. */
    private static int clampHour(int value) {
        return value < 0 ? 0 : (value > 23 ? 23 : value);
    }

    public static final class MobileSettings {
        public final boolean incomingCallsEnabled;
        public final boolean briefingsEnabled;
        public final boolean morningEnabled;
        public final boolean eveningEnabled;
        /** Lagos hours the two briefings are due, 0–23. Server-owned; the app only edits them. */
        public final int morningHour;
        public final int eveningHour;
        public final QuietHours quietHours;
        public final int ringSeconds;
        public final Briefing schedule;

        MobileSettings(boolean incomingCallsEnabled, boolean briefingsEnabled, boolean morningEnabled, boolean eveningEnabled, int morningHour, int eveningHour, QuietHours quietHours, int ringSeconds, Briefing schedule) {
            this.incomingCallsEnabled = incomingCallsEnabled;
            this.briefingsEnabled = briefingsEnabled;
            this.morningEnabled = morningEnabled;
            this.eveningEnabled = eveningEnabled;
            this.morningHour = morningHour;
            this.eveningHour = eveningHour;
            this.quietHours = quietHours;
            this.ringSeconds = ringSeconds;
            this.schedule = schedule;
        }

        public static MobileSettings fromJson(JSONObject o) {
            JSONObject quiet = Json.obj(o, "quietHours");
            return new MobileSettings(
                    Json.bool(o, "incomingCallsEnabled", true),
                    Json.bool(o, "briefingsEnabled", true),
                    Json.bool(o, "morningEnabled", true),
                    Json.bool(o, "eveningEnabled", true),
                    clampHour(Json.integer(o, "morningHour", 7)),
                    clampHour(Json.integer(o, "eveningHour", 20)),
                    new QuietHours(Json.integer(quiet, "from", 22), Json.integer(quiet, "to", 7)),
                    Json.integer(o, "ringSeconds", 45),
                    Briefing.fromJson(Json.obj(o, "schedule")));
        }
    }

    public static final class DeviceInfo {
        public final String id;
        public final String platform;
        public final boolean active;
        public final String deviceName;
        public final String appVersion;
        public final String lastSeenAt;

        DeviceInfo(String id, String platform, boolean active, String deviceName, String appVersion, String lastSeenAt) {
            this.id = id;
            this.platform = platform;
            this.active = active;
            this.deviceName = deviceName;
            this.appVersion = appVersion;
            this.lastSeenAt = lastSeenAt;
        }

        public static DeviceInfo fromJson(JSONObject o) {
            return new DeviceInfo(
                    Json.str(o, "id", ""),
                    Json.str(o, "platform", "android"),
                    Json.bool(o, "active", false),
                    Json.str(o, "deviceName", "Android device"),
                    Json.str(o, "appVersion", ""),
                    Json.str(o, "lastSeenAt"));
        }
    }

    public static final class ProviderCheck {
        public final String provider;
        public final boolean configured;
        public final boolean reachable;
        public final String detail;

        ProviderCheck(String provider, boolean configured, boolean reachable, String detail) {
            this.provider = provider;
            this.configured = configured;
            this.reachable = reachable;
            this.detail = detail;
        }
    }

    public static final class Diagnostics {
        public final boolean ok;
        public final boolean databaseReachable;
        public final boolean migrationApplied;
        public final String databaseDetail;
        public final List<String> providersConfigured;
        public final boolean aiReady;
        public final List<ProviderCheck> providerChecks;
        public final boolean ttsConfigured;
        public final String ttsDetail;
        public final boolean pushConfigured;
        public final String pushDetail;
        public final String serverTime;

        Diagnostics(boolean ok, boolean databaseReachable, boolean migrationApplied, String databaseDetail, List<String> providersConfigured, boolean aiReady, List<ProviderCheck> providerChecks, boolean ttsConfigured, String ttsDetail, boolean pushConfigured, String pushDetail, String serverTime) {
            this.ok = ok;
            this.databaseReachable = databaseReachable;
            this.migrationApplied = migrationApplied;
            this.databaseDetail = databaseDetail;
            this.providersConfigured = providersConfigured;
            this.aiReady = aiReady;
            this.providerChecks = providerChecks;
            this.ttsConfigured = ttsConfigured;
            this.ttsDetail = ttsDetail;
            this.pushConfigured = pushConfigured;
            this.pushDetail = pushDetail;
            this.serverTime = serverTime;
        }

        public static Diagnostics fromJson(JSONObject o) {
            JSONObject db = Json.obj(o, "database");
            JSONObject ai = Json.obj(o, "ai");
            JSONObject voice = Json.obj(o, "voice");
            JSONObject push = Json.obj(o, "push");
            List<ProviderCheck> checks = new ArrayList<>();
            for (JSONObject check : Json.objectList(Json.arr(ai, "checks"))) {
                checks.add(new ProviderCheck(
                        Json.str(check, "provider", ""),
                        Json.bool(check, "configured", false),
                        Json.bool(check, "reachable", false),
                        Json.str(check, "detail", "")));
            }
            return new Diagnostics(
                    Json.bool(o, "ok", false),
                    Json.bool(db, "reachable", false),
                    Json.bool(db, "migrationApplied", false),
                    Json.str(db, "detail"),
                    Json.stringList(Json.arr(ai, "providersConfigured")),
                    Json.bool(ai, "ready", false),
                    checks,
                    Json.bool(voice, "ttsConfigured", false),
                    Json.str(voice, "detail", ""),
                    Json.bool(push, "configured", false),
                    Json.str(push, "detail", ""),
                    Json.str(o, "serverTime", ""));
        }
    }

    public static final class Approval {
        public final String id;
        public final String action;
        public final String summary;
        public final String reason;
        public final Double estimatedCostNgn;
        public final String status;
        public final String requestedAt;
        public final String decidedAt;
        public final String decisionNote;
        public final String executedAt;

        Approval(String id, String action, String summary, String reason, Double estimatedCostNgn, String status, String requestedAt, String decidedAt, String decisionNote, String executedAt) {
            this.id = id;
            this.action = action;
            this.summary = summary;
            this.reason = reason;
            this.estimatedCostNgn = estimatedCostNgn;
            this.status = status;
            this.requestedAt = requestedAt;
            this.decidedAt = decidedAt;
            this.decisionNote = decisionNote;
            this.executedAt = executedAt;
        }

        public static Approval fromJson(JSONObject o) {
            return new Approval(
                    Json.str(o, "id", ""),
                    Json.str(o, "action", ""),
                    Json.str(o, "summary", ""),
                    Json.str(o, "reason", ""),
                    Json.doubleOrNull(o, "estimated_cost_ngn"),
                    Json.str(o, "status", "pending"),
                    Json.str(o, "requested_at", ""),
                    Json.str(o, "decided_at"),
                    Json.str(o, "decision_note"),
                    Json.str(o, "executed_at"));
        }
    }

    private static byte[] decodeBase64(String value) {
        if (value == null || value.isEmpty()) return null;
        try {
            return android.util.Base64.decode(value, android.util.Base64.DEFAULT);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
