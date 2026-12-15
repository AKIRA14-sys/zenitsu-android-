package com.nextvo.zenitsu.ui;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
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

/**
 * Home: what Zenitsu would tell the owner first.
 *
 * Shows the next scheduled briefing (from the server's own schedule, never guessed here),
 * quick actions to ask or call, the last conversation, and the recent notification log.
 * Nothing on this screen is cached: every value is what the server just returned, and a
 * failed load says so instead of showing yesterday's numbers.
 */
final class HomePanel implements MainActivity.Panel {
    private final MainActivity activity;
    private final ScrollView scroll;
    private final LinearLayout content;
    private final TextView greeting;
    private final TextView statusLine;
    private final LinearLayout briefingCard;
    private final TextView briefingTitle;
    private final TextView briefingWhen;
    private final LinearLayout lastConversationCard;
    private final TextView lastConversationTitle;
    private final TextView lastConversationSnippet;
    private final TextView notificationsEmpty;
    private final LinearLayout notificationsList;
    private final MaterialButton askButton;
    private final MaterialButton callButton;
    private boolean loading = false;

    HomePanel(MainActivity activity) {
        this.activity = activity;

        content = Ui.column(activity, 20);
        content.setBackgroundColor(Ui.color(activity, R.color.zenitsu_bg));

        greeting = Ui.title(activity, "Good day");
        content.addView(greeting, Ui.matchWrap());

        statusLine = Ui.muted(activity, "Signed in");
        content.addView(statusLine, Ui.matchWrapTop(4));

        // Quick actions
        LinearLayout actions = Ui.row(activity);
        askButton = Ui.button(activity, "Ask Zenitsu", true);
        askButton.setOnClickListener(v -> activity.selectTab(1));
        actions.addView(askButton, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        callButton = Ui.button(activity, "Call Zenitsu", false);
        callButton.setOnClickListener(v -> activity.openCall());
        LinearLayout.LayoutParams callParams = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        callParams.leftMargin = Ui.dp(activity, 10);
        actions.addView(callButton, callParams);
        content.addView(actions, Ui.matchWrapTop(20));

        // Next briefing
        briefingCard = Ui.card(activity, 16);
        TextView briefingLabel = Ui.muted(activity, "NEXT BRIEFING");
        briefingCard.addView(briefingLabel);
        briefingTitle = Ui.heading(activity, "Morning briefing");
        briefingCard.addView(briefingTitle, Ui.matchWrapTop(6));
        briefingWhen = Ui.body(activity, "—");
        briefingCard.addView(briefingWhen, Ui.matchWrapTop(4));
        content.addView(briefingCard, Ui.matchWrapTop(20));

        // Last conversation
        lastConversationCard = Ui.card(activity, 16);
        lastConversationCard.addView(Ui.muted(activity, "LAST CONVERSATION"));
        lastConversationTitle = Ui.heading(activity, "");
        lastConversationCard.addView(lastConversationTitle, Ui.matchWrapTop(6));
        lastConversationSnippet = Ui.muted(activity, "");
        lastConversationSnippet.setMaxLines(3);
        lastConversationCard.addView(lastConversationSnippet, Ui.matchWrapTop(4));
        lastConversationCard.setOnClickListener(v -> {
            String id = (String) lastConversationCard.getTag();
            if (id != null) activity.openChat(id);
        });
        content.addView(lastConversationCard, Ui.matchWrapTop(14));

        // Notifications
        content.addView(Ui.heading(activity, "Recent notifications"), Ui.matchWrapTop(24));
        notificationsEmpty = Ui.muted(activity, "No notifications yet.");
        content.addView(notificationsEmpty, Ui.matchWrapTop(8));
        notificationsList = Ui.column(activity, 0);
        content.addView(notificationsList, Ui.matchWrap());

        // Settings hint when speaking is off — state what the screen is not doing.
        TextView footer = Ui.muted(activity, "Figures on this screen are read live from the admin. Nothing is cached or estimated.");
        footer.setGravity(Gravity.CENTER);
        content.addView(footer, Ui.matchWrapTop(24));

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
        statusLine.setText("Loading…");
        Async.io(Repo::home, new Async.Result<Models.Home>() {
            @Override
            public void onSuccess(Models.Home home) {
                loading = false;
                if (activity.isFinishing() || activity.isDestroyed()) return;
                render(home);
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
                    statusLine.setText("Could not load home: " + api.getMessage());
                    return;
                }
                statusLine.setText("Could not load home. Check the connection and try again.");
            }
        });
    }

    private void render(Models.Home home) {
        greeting.setText(greetingForHour());
        String who = home.email == null || home.email.isEmpty() ? SessionManager.get(activity).email() : home.email;
        statusLine.setText(who == null || who.isEmpty() ? "Signed in" : "Signed in as " + who);

        Models.Briefing briefing = home.nextBriefing;
        if (briefing == null) {
            briefingTitle.setText("Briefing schedule unknown");
            briefingWhen.setText("The schedule could not be read.");
        } else if (!briefing.enabled) {
            briefingTitle.setText("Briefings are switched off");
            briefingWhen.setText(briefing.disabled != null && !briefing.disabled.isEmpty()
                    ? "Disabled: " + android.text.TextUtils.join(", ", briefing.disabled)
                    : "Switch them on in Settings.");
        } else {
            briefingTitle.setText(briefing.label == null ? "Briefing" : briefing.label);
            briefingWhen.setText(TimeFmt.friendly(briefing.at) + "  ·  " + TimeFmt.date(briefing.at));
        }

        if (home.lastConversation == null) {
            Ui.setVisible(lastConversationCard, false);
        } else {
            Ui.setVisible(lastConversationCard, true);
            lastConversationTitle.setText(home.lastConversation.title);
            lastConversationSnippet.setText(home.lastConversation.snippet == null ? "Tap to open" : home.lastConversation.snippet);
            lastConversationCard.setTag(home.lastConversation.id);
        }

        notificationsList.removeAllViews();
        if (home.notifications == null || home.notifications.isEmpty()) {
            Ui.setVisible(notificationsEmpty, true);
            return;
        }
        Ui.setVisible(notificationsEmpty, false);
        for (Models.NotificationItem item : home.notifications) {
            LinearLayout row = Ui.card(activity, 12);
            LinearLayout top = Ui.row(activity);
            TextView title = Ui.body(activity, item.title);
            title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            top.addView(title, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            TextView pill = Ui.pill(activity, Ui.prettyStatus(item.status), Ui.color(activity, R.color.zenitsu_surface_alt), Ui.statusColor(activity, item.status));
            top.addView(pill);
            row.addView(top);
            if (item.detail != null && !item.detail.trim().isEmpty()) {
                TextView detail = Ui.muted(activity, item.detail);
                detail.setMaxLines(2);
                row.addView(detail, Ui.matchWrapTop(4));
            }
            row.addView(Ui.muted(activity, TimeFmt.friendly(item.createdAt)), Ui.matchWrapTop(4));
            LinearLayout.LayoutParams rowParams = Ui.matchWrapTop(8);
            notificationsList.addView(row, rowParams);
        }
    }

    private String greetingForHour() {
        int hour;
        try {
            java.util.Calendar cal = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("Africa/Lagos"));
            hour = cal.get(java.util.Calendar.HOUR_OF_DAY);
        } catch (RuntimeException e) {
            hour = 12;
        }
        if (hour < 5) return "Still up?";
        if (hour < 12) return "Good morning";
        if (hour < 17) return "Good afternoon";
        return "Good evening";
    }
}
