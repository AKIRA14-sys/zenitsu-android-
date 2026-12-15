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

import java.util.List;

/**
 * Calls: start a call to Zenitsu and read the history of calls that happened — outgoing,
 * incoming, missed and declined alike.
 *
 * The history is read through `nextvo_call_history_mobile`, scoped to the signed-in owner
 * in SQL. Each entry opens the transcript and summary; the summary is generated once, on
 * demand, by the same engine and budget as every other Zenitsu answer.
 */
final class CallsPanel implements MainActivity.Panel {
    private final MainActivity activity;
    private final ScrollView scroll;
    private final LinearLayout content;
    private final TextView status;
    private final LinearLayout list;
    private final EditText search;
    private String query = "";
    private boolean loading = false;

    CallsPanel(MainActivity activity) {
        this.activity = activity;
        content = Ui.column(activity, 20);
        content.setBackgroundColor(Ui.color(activity, R.color.zenitsu_bg));
        content.addView(Ui.title(activity, "Calls"), Ui.matchWrap());

        MaterialButton start = Ui.button(activity, "Call Zenitsu", true);
        start.setOnClickListener(v -> activity.openCall());
        content.addView(start, Ui.matchWrapTop(14));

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

    void refresh() {
        if (loading) return;
        loading = true;
        status.setText("Loading…");
        final String q = query;
        Async.io(() -> Repo.callHistory(q.isEmpty() ? null : q), new Async.Result<List<Models.CallHistoryItem>>() {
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

    private void render(List<Models.CallHistoryItem> calls) {
        list.removeAllViews();
        if (calls.isEmpty()) {
            status.setText(query.isEmpty() ? "No calls yet." : "No calls match that search.");
            return;
        }
        status.setText(calls.size() + (calls.size() == 1 ? " call" : " calls"));
        for (Models.CallHistoryItem call : calls) {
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
