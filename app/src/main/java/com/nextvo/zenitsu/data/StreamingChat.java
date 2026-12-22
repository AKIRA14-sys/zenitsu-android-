package com.nextvo.zenitsu.data;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import com.nextvo.zenitsu.util.Async;

import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * One streamed chat turn: the same {@code POST /api/mobile/chat} with {@code stream:true},
 * read a line at a time instead of waiting for one JSON object at the end.
 *
 * The server emits NDJSON events —
 * <pre>
 *   {"type":"delta","text":...}    provisional text while it is being generated
 *   {"type":"tool","tools":[...]}  that round was a tool call; drop the provisional text
 *   {"type":"done",...}            authoritative reply, the same object the JSON path returns
 *   {"type":"error",...}           the turn failed; nothing was stored beyond the question
 * </pre>
 *
 * {@code done} is authoritative: whatever was streamed is replaced by it, so a retried
 * provider attempt can never appear twice in the transcript the screen renders. Every
 * callback is delivered on the main thread. Cancelling closes the connection and
 * suppresses every later callback — the server finishes the turn and persists it either
 * way, so a stopped stream never leaves a half-answer on disk.
 */
public final class StreamingChat {
    private StreamingChat() {}

    public interface Listener {
        void onDelta(String text);

        void onTool(List<String> tools);

        void onDone(Models.ChatReply reply);

        void onError(Exception error);
    }

    /** Handle to one in-flight stream. Cancelling is idempotent. */
    public static final class Handle {
        private final AtomicBoolean cancelled = new AtomicBoolean(false);
        private volatile MobileApi.Opened opened;

        Handle() {}

        public boolean isCancelled() {
            return cancelled.get();
        }

        /** Aborts the read. No further callbacks are delivered. */
        public void cancel() {
            if (!cancelled.compareAndSet(false, true)) return;
            MobileApi.Opened open = opened;
            if (open != null) open.call.cancel();
        }
    }

    /**
     * Starts one turn on the IO pool and returns immediately with a handle to it.
     *
     * The message is posted with a caller-supplied {@code clientMessageId} so that
     * retrying the same logical send replays the stored answer instead of buying a
     * second one — the screen keeps the id until the send succeeds.
     */
    public static Handle send(String message, String conversationId, String clientMessageId, Listener listener) {
        Handle handle = new Handle();
        Async.run(() -> stream(handle, message, conversationId, clientMessageId, listener));
        return handle;
    }

    private static void stream(
            Handle handle,
            String message,
            String conversationId,
            String clientMessageId,
            Listener listener) {
        try {
            JSONObject body = new JSONObject();
            body.put("message", message);
            body.put("stream", true);
            if (conversationId != null) body.put("conversation_id", conversationId);
            if (clientMessageId != null) body.put("client_message_id", clientMessageId);

            MobileApi.Opened opened = MobileApi.openStream("/api/mobile/chat", body);
            handle.opened = opened;
            if (handle.isCancelled()) {
                opened.call.cancel();
                return;
            }
            Response response = opened.response;

            boolean sawDone = false;
            boolean sawError = false;
            try {
                ResponseBody payload = response.body();
                BufferedReader reader = payload == null
                        ? null
                        : new BufferedReader(new InputStreamReader(payload.byteStream(), StandardCharsets.UTF_8));
                String line;
                // readLine() blocks until a whole line arrives, which is exactly the
                // granularity NDJSON wants — the first token is not held for the last.
                while (reader != null && (line = reader.readLine()) != null) {
                    if (handle.isCancelled()) break;
                    String trimmed = line.trim();
                    if (trimmed.isEmpty()) continue;
                    JSONObject event = Json.parseObjectOrNull(trimmed);
                    if (event == null) continue;
                    String type = Json.str(event, "type");
                    // An older deployment ignores `stream` and answers with one plain
                    // JSON object. That object has no type, so recognise it as done
                    // rather than reporting a reply that arrived as "cut off".
                    if (type == null && Json.str(event, "reply") != null) type = "done";
                    if ("delta".equals(type)) {
                        String text = Json.str(event, "text", "");
                        if (!text.isEmpty()) {
                            Async.main(() -> {
                                if (!handle.isCancelled()) listener.onDelta(text);
                            });
                        }
                    } else if ("tool".equals(type)) {
                        List<String> tools = Json.stringList(Json.arr(event, "tools"));
                        Async.main(() -> {
                            if (!handle.isCancelled()) listener.onTool(tools);
                        });
                    } else if ("done".equals(type)) {
                        sawDone = true;
                        Models.ChatReply reply = Models.ChatReply.fromJson(event);
                        Async.main(() -> {
                            if (!handle.isCancelled()) listener.onDone(reply);
                        });
                    } else if ("error".equals(type)) {
                        sawError = true;
                        Exception error = streamFailure(event);
                        Async.main(() -> {
                            if (!handle.isCancelled()) listener.onError(error);
                        });
                    }
                }
            } finally {
                // Closing the body is what actually releases the connection; the call is
                // what a cancel uses, so both are reachable from the handle.
                ResponseBody streamed = response.body();
                if (streamed != null) streamed.close();
                handle.opened = null;
            }

            // The socket ended without a terminal event: the reply was cut off. Nothing
            // was stored beyond the question, so the owner is told it is safe to retry.
            if (!sawDone && !sawError && !handle.isCancelled()) {
                ApiException truncated = new ApiException(
                        502,
                        "The reply was cut off before it finished. Nothing was changed.",
                        "incomplete",
                        "");
                Async.main(() -> {
                    if (!handle.isCancelled()) listener.onError(truncated);
                });
            }
        } catch (Exception failure) {
            if (handle.isCancelled()) return;
            Async.main(() -> {
                if (!handle.isCancelled()) listener.onError(failure);
            });
        }
    }

    /**
     * Maps a stream {@code error} event onto the same status the JSON path would have
     * returned, so the screen can reuse the wording it already has for each code.
     */
    private static Exception streamFailure(JSONObject event) {
        String failure = Json.str(event, "failure");
        int status = 502;
        if ("no_provider".equals(failure) || "no_eligible_model".equals(failure)) status = 503;
        else if ("budget_exhausted".equals(failure)) status = 429;
        String message = Json.str(event, "error");
        if (message == null || message.trim().isEmpty()) message = null;
        return new ApiException(status, message, failure, event.toString());
    }
}
