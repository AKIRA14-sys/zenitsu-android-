package com.nextvo.zenitsu.ui;

import android.content.Intent;
import android.graphics.Typeface;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.google.android.material.button.MaterialButton;
import com.nextvo.zenitsu.R;
import com.nextvo.zenitsu.data.ApiException;
import com.nextvo.zenitsu.data.Models;
import com.nextvo.zenitsu.data.Repo;
import com.nextvo.zenitsu.data.SessionManager;
import com.nextvo.zenitsu.util.Async;
import com.nextvo.zenitsu.util.TimeFmt;

import java.util.ArrayList;
import java.util.List;

/**
 * Calls: start a call to Zenitsu and read the history of calls that happened — outgoing,
 * incoming, missed and declined alike.
 *
 * The history is read through `nextvo_call_history_mobile`, scoped to the signed-in owner
 * in SQL, and the direction/status chips are passed into that same call so the database
 * filters before it pages. Each entry opens the transcript and summary; the summary is
 * generated once, on demand, by the same engine and budget as every other Zenitsu answer.
 *
 * The screen also carries a test ring: "incoming calls are on" is a claim the owner cannot
 * otherwise verify until a product event happens, so he can ask for a call now and watch
 * the real notification, the real answer/decline screen and the real session appear.
 */
final class CallsPanel implements MainActivity.Panel {
    private final MainActivity activity;
    private final ScrollView scroll;
    private final LinearLayout content;
    private final TextView status;
    private final LinearLayout list;
    private final EditText search;
    /** status -> its chip, so the selected one is painted without four branches. */
    private final java.util.LinkedHashMap<String, MaterialButton> filters = new java.util.LinkedHashMap<>();
    private String query = "";
    private String filter = "all";
    private boolean loading = false;

    CallsPanel(MainActivity activity) {
        this.activity = activity;
        content = Ui.column(activity, 20);
        content.setBackgroundColor(Ui.color(activity, R.color.zenitsu_bg));
        content.addView(Ui.title(activity, "Calls"), Ui.matchWrap());

        MaterialButton start = Ui.button(activity, "Call Zenitsu", true);
        start.setOnClickListener(v -> activity.openCall());
        content.addView(start, Ui.matchWrapTop(14));

        MaterialButton testRing = Ui.button(activity, "Test incoming call", false);
        testRing.setOnClickListener(v -> testIncomingCall());
        content.addView(testRing, Ui.matchWrapTop(8));

        LinearLayout searchRow = Ui.row(activity);
        search = Ui.plainField(activity, "Search calls");
        search.setSingleLine(true);
        searchRow.addView(search, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        MaterialButton find = Ui.button(activity, "Search", false);
        LinearLayout.LayoutParams findParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        findParams.leftMargin = Ui.dp(activity, 8);
        find.setOnClickListener(v -> {
            query = search.getText().toString().trim();
            refresh();
        });
        searchRow.addView(find, findParams);
        content.addView(searchRow, Ui.matchWrapTop(12));

        // Quick filters. They travel to the database with the query: nextvo_call_history_mobile
        // filters before it pages, so a chip describes the whole history rather than the
        // hundred rows that happened to be handed over.
        LinearLayout filterRow = Ui.row(activity);
        String[] keys = { "all", "incoming", "outgoing", "missed" };
        String[] labels = { "All", "Incoming", "Outgoing", "Missed" };
        for (int i = 0; i < keys.length; i++) {
            MaterialButton chip = Ui.button(activity, labels[i], i == 0);
            LinearLayout.LayoutParams chipParams = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT);
            if (i > 0) chipParams.leftMargin = Ui.dp(activity, 6);
            final String key = keys[i];
            chip.setOnClickListener(v -> selectFilter(key));
            filterRow.addView(chip, chipParams);
            filters.put(key, chip);
        }
        content.addView(filterRow, Ui.matchWrapTop(10));

        status = Ui.muted(activity, "Loading…");
        content.addView(status, Ui.matchWrapTop(8));

        list = Ui.column(activity, 0);
        content.addView(list, Ui.matchWrapTop(6));

        scroll = Ui.scroll(activity, content);
    }

    @Override
    public View view() {
        return scroll;
    }

    @Override
    public void onShown() {
        refresh();
    }

    private void selectFilter(String value) {
        filter = value;
        for (java.util.Map.Entry<String, MaterialButton> entry : filters.entrySet()) {
            boolean selected = entry.getKey().equals(filter);
            MaterialButton chip = entry.getValue();
            chip.setBackgroundTintList(android.content.res.ColorStateList.valueOf(
                    Ui.color(activity, selected ? R.color.zenitsu_accent : R.color.zenitsu_surface_alt)));
            chip.setTextColor(Ui.color(activity, selected ? R.color.zenitsu_on_accent : R.color.zenitsu_text));
        }
        refresh();
    }

    void refresh() {
        if (loading) return;
        loading = true;
        status.setText("Loading…");
        final String q = query;
        final String direction = "incoming".equals(filter) ? "incoming"
                : ("outgoing".equals(filter) ? "outgoing" : null);
        // Named statusFilter, not status: a local called `status` would shadow the
        // status line for the whole method, and the error path below writes to it.
        final String statusFilter = "missed".equals(filter) ? "missed" : null;
        Async.io(() -> Repo.callHistory(q.isEmpty() ? null : q, direction, statusFilter),
                new Async.Result<List<Models.CallHistoryItem>>() {
            @Override
            public void onSuccess(List<Models.CallHistoryItem> calls) {
                loading = false;
                if (activity.isFinishing() || activity.isDestroyed()) return;
                render(calls);
            }

            @Override
            public void onError(Exception error) {
                loading = false;
                if (activity.isFinishing() || activity.isDestroyed()) return;
                if (error instanceof ApiException) {
                    ApiException api = (ApiException) error;
                    if (api.isUnauthorized() || api.isForbidden()) {
                        SessionManager.get(activity).signOutLocally(api.isForbidden() ? "forbidden" : "expired");
                        return;
                    }
                    status.setText(api.getMessage());
                    return;
                }
                status.setText("Could not load call history.");
            }
        });
    }

    /**
     * Rings this phone through the same session an event-driven call creates.
     *
     * A refusal is information rather than a failure: the server refuses when incoming
     * calls are switched off or the daily ceiling is reached, and the owner needs that
     * sentence on the screen instead of a generic error.
     */
    private void testIncomingCall() {
        status.setText("Asking the server to ring this phone…");
        Async.io(Repo::testIncomingCall, new Async.Result<String>() {
            @Override
            public void onSuccess(String callId) {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                status.setText("Ringing this phone — answer or decline it from the notification.");
            }

            @Override
            public void onError(Exception error) {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                if (error instanceof ApiException) {
                    ApiException api = (ApiException) error;
                    if (api.isUnauthorized() || api.isForbidden()) {
                        SessionManager.get(activity).signOutLocally(api.isForbidden() ? "forbidden" : "expired");
                        return;
                    }
                    status.setText(api.getMessage());
                    return;
                }
                status.setText("The test call could not be placed.");
            }
        });
    }

    private void render(List<Models.CallHistoryItem> calls) {
        list.removeAllViews();
        int loaded = calls.size();
        // The database already applied the chip, so the rows are the answer — filtering
        // them again here would only ever hide rows the server meant to include.
        List<Models.CallHistoryItem> shown = calls;
        if (shown.isEmpty()) {
            // The server already applied the chip, so an empty list is the answer rather
            // than a gap in the page — it says so plainly instead of blaming the window.
            if (!"all".equals(filter)) {
                status.setText("No " + filter + " calls.");
            } else if (!query.isEmpty()) {
                status.setText("No calls match that search.");
            } else {
                status.setText("No calls yet.");
            }
            return;
        }
        StringBuilder count = new StringBuilder();
        count.append(shown.size()).append(shown.size() == 1 ? " call" : " calls");
        if (!"all".equals(filter)) count.append(" · ").append(filter);
        // A full page means matches older than the hundredth are simply not in view.
        if (loaded >= 100) count.append("  ·  first 100 matches");
        status.setText(count.toString());
        for (Models.CallHistoryItem call : shown) {
            LinearLayout card = Ui.card(activity, 14);

            LinearLayout top = Ui.row(activity);
            String headline = "outgoing".equals(call.direction) ? "Outgoing call" : "Incoming call";
            if (call.ringReason != null && !call.ringReason.trim().isEmpty()) headline = call.ringReason;
            TextView title = Ui.body(activity, headline);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            title.setMaxLines(2);
            top.addView(title, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            top.addView(Ui.pill(activity, Ui.prettyStatus(call.status), Ui.color(activity, R.color.zenitsu_surface_alt), Ui.statusColor(activity, call.status)));
            card.addView(top);

            String when = TimeFmt.friendly(call.startedAt);
            String length = "";
            if (call.endedAt != null) {
                long seconds = TimeFmt.secondsBetween(call.startedAt, call.endedAt);
                length = "  ·  " + TimeFmt.duration(seconds);
            }
            card.addView(Ui.muted(activity, when + length + "  ·  " + call.turnCount + (call.turnCount == 1 ? " turn" : " turns")), Ui.matchWrapTop(6));

            if (call.summary != null && !call.summary.trim().isEmpty()) {
                TextView snippet = Ui.muted(activity, call.summary);
                snippet.setMaxLines(2);
                card.addView(snippet, Ui.matchWrapTop(4));
            } else if (call.openingLine != null && !call.openingLine.trim().isEmpty()) {
                TextView snippet = Ui.muted(activity, "“" + call.openingLine + "”");
                snippet.setMaxLines(2);
                card.addView(snippet, Ui.matchWrapTop(4));
            }

            card.setOnClickListener(v -> {
                Intent intent = new Intent(activity, CallDetailActivity.class);
                intent.putExtra(CallDetailActivity.EXTRA_CALL_ID, call.id);
                activity.startActivity(intent);
            });
            list.addView(card, Ui.matchWrapTop(10));
        }
    }
}
