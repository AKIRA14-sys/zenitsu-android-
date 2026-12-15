package com.nextvo.zenitsu.ui;

import android.graphics.Typeface;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;

import com.google.android.material.button.MaterialButton;
import com.nextvo.zenitsu.R;
import com.nextvo.zenitsu.data.ApiException;
import com.nextvo.zenitsu.data.Models;
import com.nextvo.zenitsu.data.Repo;
import com.nextvo.zenitsu.data.SessionManager;
import com.nextvo.zenitsu.util.Async;
import com.nextvo.zenitsu.util.TimeFmt;

import java.text.NumberFormat;
import java.util.List;
import java.util.Locale;

/**
 * The approval queue: what the assistant raised and only the owner can decide.
 *
 * Approve is never a single tap on a scrolling list. It opens a confirmation dialog that
 * names the action and any amount; only confirming records the decision. A 409 means
 * someone else already decided it — the list refreshes and says so rather than pretending
 * the tap worked.
 */
final class ApprovalsPanel implements MainActivity.Panel {
    private final MainActivity activity;
    private final ScrollView scroll;
    private final LinearLayout content;
    private final TextView status;
    private final LinearLayout list;
    private final MaterialButton pendingTab;
    private final MaterialButton decidedTab;
    private String tab = "pending";
    private boolean loading = false;

    ApprovalsPanel(MainActivity activity) {
        this.activity = activity;
        content = Ui.column(activity, 20);
        content.setBackgroundColor(Ui.color(activity, R.color.zenitsu_bg));
        content.addView(Ui.title(activity, "Approvals"), Ui.matchWrap());
        status = Ui.muted(activity, "Loading…");
        content.addView(status, Ui.matchWrapTop(4));

        LinearLayout tabs = Ui.row(activity);
        pendingTab = Ui.button(activity, "Pending", true);
        pendingTab.setOnClickListener(v -> selectTab("pending"));
        tabs.addView(pendingTab, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        decidedTab = Ui.button(activity, "Decided", false);
        decidedTab.setOnClickListener(v -> selectTab("approved"));
        LinearLayout.LayoutParams decidedParams = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        decidedParams.leftMargin = Ui.dp(activity, 10);
        tabs.addView(decidedTab, decidedParams);
        content.addView(tabs, Ui.matchWrapTop(14));

        list = Ui.column(activity, 0);
        content.addView(list, Ui.matchWrapTop(10));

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

    private void selectTab(String value) {
        tab = value;
        pendingTab.setBackgroundTintList(android.content.res.ColorStateList.valueOf(
                Ui.color(activity, "pending".equals(tab) ? R.color.zenitsu_accent : R.color.zenitsu_surface_alt)));
        pendingTab.setTextColor("pending".equals(tab) ? Ui.color(activity, R.color.zenitsu_on_accent) : Ui.color(activity, R.color.zenitsu_text));
        decidedTab.setBackgroundTintList(android.content.res.ColorStateList.valueOf(
                Ui.color(activity, "pending".equals(tab) ? R.color.zenitsu_surface_alt : R.color.zenitsu_accent)));
        decidedTab.setTextColor("pending".equals(tab) ? Ui.color(activity, R.color.zenitsu_text) : Ui.color(activity, R.color.zenitsu_on_accent));
        decidedTab.setText("approved".equals(tab) ? "Approved" : "Decided");
        refresh();
    }

    void refresh() {
        if (loading) return;
        loading = true;
        status.setText("Loading…");
        Async.io(() -> Repo.approvals(tab), new Async.Result<List<Models.Approval>>() {
            @Override
            public void onSuccess(List<Models.Approval> approvals) {
                loading = false;
                if (activity.isFinishing() || activity.isDestroyed()) return;
                render(approvals);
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
                status.setText("Could not load the approval queue.");
            }
        });
    }

    private void render(List<Models.Approval> approvals) {
        list.removeAllViews();
        if (approvals.isEmpty()) {
            status.setText("pending".equals(tab) ? "Nothing waiting for your decision." : "No decided requests.");
            return;
        }
        status.setText(approvals.size() + (approvals.size() == 1 ? " request" : " requests"));
        for (Models.Approval approval : approvals) {
            LinearLayout card = Ui.card(activity, 16);

            LinearLayout top = Ui.row(activity);
            TextView action = Ui.body(activity, humanAction(approval.action));
            action.setTypeface(Typeface.DEFAULT_BOLD);
            top.addView(action, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            top.addView(Ui.pill(activity, approval.status, Ui.color(activity, R.color.zenitsu_surface_alt), Ui.statusColor(activity, approval.status)));
            card.addView(top);

            TextView summary = Ui.body(activity, approval.summary);
            card.addView(summary, Ui.matchWrapTop(8));

            if (approval.reason != null && !approval.reason.trim().isEmpty()) {
                card.addView(Ui.muted(activity, approval.reason), Ui.matchWrapTop(6));
            }
            if (approval.estimatedCostNgn != null) {
                NumberFormat naira = NumberFormat.getCurrencyInstance(new Locale("en", "NG"));
                TextView cost = Ui.heading(activity, "Estimated: " + naira.format(approval.estimatedCostNgn));
                card.addView(cost, Ui.matchWrapTop(8));
            }
            card.addView(Ui.muted(activity, "Requested " + TimeFmt.friendly(approval.requestedAt)), Ui.matchWrapTop(6));
            if (approval.decidedAt != null) {
                card.addView(Ui.muted(activity, "Decided " + TimeFmt.friendly(approval.decidedAt)
                        + (approval.decisionNote != null ? " — " + approval.decisionNote : "")), Ui.matchWrapTop(2));
            }

            if ("pending".equals(approval.status)) {
                LinearLayout actions = Ui.row(activity);
                MaterialButton approve = Ui.button(activity, "Approve", true);
                approve.setOnClickListener(v -> confirm(approval, true));
                actions.addView(approve, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                MaterialButton reject = Ui.dangerButton(activity, "Reject");
                reject.setOnClickListener(v -> confirm(approval, false));
                LinearLayout.LayoutParams rejectParams = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                rejectParams.leftMargin = Ui.dp(activity, 10);
                actions.addView(reject, rejectParams);
                card.addView(actions, Ui.matchWrapTop(14));
            }

            list.addView(card, Ui.matchWrapTop(12));
        }
    }

    private void confirm(Models.Approval approval, boolean approve) {
        String verb = approve ? "Approve" : "Reject";
        StringBuilder message = new StringBuilder();
        message.append(humanAction(approval.action)).append("\n").append(approval.summary);
        if (approval.estimatedCostNgn != null) {
            NumberFormat naira = NumberFormat.getCurrencyInstance(new Locale("en", "NG"));
            message.append("\n\nAmount: ").append(naira.format(approval.estimatedCostNgn));
        }
        message.append("\n\n");
        message.append(approve
                ? "Approving records your authorisation. Whatever performs the action will then run it."
                : "Rejecting closes the request. Nothing will be performed.");

        new AlertDialog.Builder(activity)
                .setTitle(verb + " this request?")
                .setMessage(message.toString())
                .setNegativeButton("Cancel", null)
                .setPositiveButton(verb, (dialog, which) -> decide(approval, approve))
                .show();
    }

    private void decide(Models.Approval approval, boolean approve) {
        Async.io(() -> Repo.decideApproval(approval.id, approve, null), new Async.Result<org.json.JSONObject>() {
            @Override
            public void onSuccess(org.json.JSONObject value) {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                toast(approve ? "Approved." : "Rejected.");
                refresh();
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
                    if (api.isConflict()) {
                        toast("That request was already decided. The list has been refreshed.");
                        refresh();
                        return;
                    }
                    toast(api.getMessage());
                    return;
                }
                toast("The decision could not be recorded.");
            }
        });
    }

    private void toast(String message) {
        android.widget.Toast.makeText(activity, message, android.widget.Toast.LENGTH_LONG).show();
    }

    private static String humanAction(String action) {
        if (action == null || action.isEmpty()) return "Request";
        String spaced = action.replace('_', ' ');
        return Character.toUpperCase(spaced.charAt(0)) + spaced.substring(1);
    }
}
