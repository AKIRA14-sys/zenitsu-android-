package com.nextvo.zenitsu.ui;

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
 * Ask Zenitsu: the owner's questions, answered by the same engine as the web chat and the
 * call — same prompt, same tools, same permissions, same memory. History comes from
 * Postgres, never from the phone, so the phone cannot put words into the assistant's
 * memory of its earlier answers.
 *
 * Two views in one panel: the list of conversations and one conversation's thread. A
 * failed turn is shown as a failure ("nothing was changed") and never as an answer.
 */
final class ChatPanel implements MainActivity.Panel {
    private final MainActivity activity;
    private final LinearLayout root;
    private final LinearLayout listView;
    private final LinearLayout listContent;
    private final TextView listStatus;
    private final ScrollView listScroll;

    private final LinearLayout threadView;
    private final TextView threadTitle;
    private final LinearLayout threadMessages;
    private final ScrollView threadScroll;
    private final EditText input;
    private final MaterialButton sendButton;
    private final TextView threadStatus;
    private final View progress;

    private String conversationId = null;
    private boolean inConversation = false;
    private boolean sending = false;
    private boolean loadingList = false;

    ChatPanel(MainActivity activity) {
        this.activity = activity;

        root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.color(activity, R.color.zenitsu_bg));

        // --- Conversation list -------------------------------------------------------
        listContent = Ui.column(activity, 20);
        listContent.setBackgroundColor(Ui.color(activity, R.color.zenitsu_bg));
        listContent.addView(Ui.title(activity, "Ask Zenitsu"), Ui.matchWrap());
        listStatus = Ui.muted(activity, "Loading conversations…");
        listContent.addView(listStatus, Ui.matchWrapTop(4));

        MaterialButton newChat = Ui.button(activity, "New conversation", true);
        newChat.setOnClickListener(v -> openConversation(null));
        listContent.addView(newChat, Ui.matchWrapTop(14));

        listView = Ui.column(activity, 0);
        listContent.addView(listView, Ui.matchWrapTop(12));
        listScroll = Ui.scroll(activity, listContent);

        // --- Thread ------------------------------------------------------------------
        threadView = new LinearLayout(activity);
        threadView.setOrientation(LinearLayout.VERTICAL);
        threadView.setBackgroundColor(Ui.color(activity, R.color.zenitsu_bg));

        LinearLayout header = Ui.row(activity);
        header.setPadding(Ui.dp(activity, 16), Ui.dp(activity, 12), Ui.dp(activity, 16), Ui.dp(activity, 8));
        MaterialButton back = Ui.button(activity, "‹", false);
        back.setMinWidth(Ui.dp(activity, 48));
        back.setOnClickListener(v -> showList());
        header.addView(back);
        threadTitle = Ui.heading(activity, "Zenitsu");
        threadTitle.setPadding(Ui.dp(activity, 12), 0, 0, 0);
        header.addView(threadTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        threadView.addView(header);

        threadMessages = Ui.column(activity, 14);
        threadScroll = new ScrollView(activity);
        threadScroll.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        threadScroll.addView(threadMessages, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        threadView.addView(threadScroll);

        threadStatus = Ui.muted(activity, "");
        threadStatus.setPadding(Ui.dp(activity, 16), Ui.dp(activity, 4), Ui.dp(activity, 16), 0);
        Ui.setVisible(threadStatus, false);
        threadView.addView(threadStatus);

        progress = new android.widget.ProgressBar(activity);
        progress.setPadding(Ui.dp(activity, 16), 0, Ui.dp(activity, 16), 0);
        Ui.setVisible(progress, false);
        threadView.addView(progress);

        LinearLayout composer = Ui.row(activity);
        composer.setPadding(Ui.dp(activity, 12), Ui.dp(activity, 8), Ui.dp(activity, 12), Ui.dp(activity, 12));
        input = Ui.plainField(activity, "Ask about the store…");
        input.setMaxLines(4);
        composer.addView(input, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        sendButton = Ui.button(activity, "Send", true);
        LinearLayout.LayoutParams sendParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sendParams.leftMargin = Ui.dp(activity, 8);
        sendButton.setOnClickListener(v -> send());
        composer.addView(sendButton, sendParams);
        threadView.addView(composer);

        root.addView(listScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    @Override
    public View view() {
        return root;
    }

    @Override
    public void onShown() {
        if (!inConversation) loadList();
    }

    boolean isInConversation() {
        return inConversation;
    }

    void showList() {
        inConversation = false;
        conversationId = null;
        root.removeAllViews();
        root.addView(listScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        loadList();
    }

    void openConversation(String id) {
        inConversation = true;
        conversationId = id;
        threadMessages.removeAllViews();
        Ui.setVisible(threadStatus, false);
        root.removeAllViews();
        root.addView(threadView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        if (id == null) {
            threadTitle.setText("New conversation");
            addBubble("zenitsu", "Ask me anything about the store — today's revenue, stock, orders, customers. I read live data; I never guess a figure.", false);
            input.requestFocus();
            return;
        }
        threadTitle.setText("Conversation");
        threadStatus.setText("Loading…");
        Ui.setVisible(threadStatus, true);
        Async.io(() -> Repo.conversation(id), new Async.Result<Models.ConversationPage>() {
            @Override
            public void onSuccess(Models.ConversationPage page) {
                if (activity.isFinishing() || activity.isDestroyed() || !inConversation) return;
                Ui.setVisible(threadStatus, false);
                threadTitle.setText(page.title);
                for (Models.ChatMessage message : page.messages) {
                    addBubble("user".equals(message.role) ? "owner" : "zenitsu", message.content, false);
                }
                if (page.messages.isEmpty()) {
                    addBubble("zenitsu", "This conversation has no messages yet.", false);
                }
            }

            @Override
            public void onError(Exception error) {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                Ui.setVisible(threadStatus, false);
                handleError(error, threadMessages);
            }
        });
    }

    private void loadList() {
        if (loadingList) return;
        loadingList = true;
        listStatus.setText("Loading conversations…");
        Async.io(Repo::conversations, new Async.Result<List<Models.ConversationSummaryItem>>() {
            @Override
            public void onSuccess(List<Models.ConversationSummaryItem> items) {
                loadingList = false;
                if (activity.isFinishing() || activity.isDestroyed()) return;
                listView.removeAllViews();
                if (items.isEmpty()) {
                    listStatus.setText("No conversations yet. Start one above.");
                    return;
                }
                listStatus.setText(items.size() + " conversation" + (items.size() == 1 ? "" : "s"));
                for (Models.ConversationSummaryItem item : items) {
                    LinearLayout card = Ui.card(activity, 14);
                    TextView title = Ui.body(activity, item.title);
                    title.setTypeface(Typeface.DEFAULT_BOLD);
                    card.addView(title);
                    if (item.snippet != null && !item.snippet.trim().isEmpty()) {
                        TextView snippet = Ui.muted(activity, item.snippet);
                        snippet.setMaxLines(2);
                        card.addView(snippet, Ui.matchWrapTop(4));
                    }
                    String when = item.lastMessageAt != null ? item.lastMessageAt : item.updatedAt;
                    card.addView(Ui.muted(activity, TimeFmt.friendly(when) + "  ·  " + item.messageCount + " messages"), Ui.matchWrapTop(6));
                    card.setOnClickListener(v -> openConversation(item.id));
                    listView.addView(card, Ui.matchWrapTop(10));
                }
            }

            @Override
            public void onError(Exception error) {
                loadingList = false;
                if (activity.isFinishing() || activity.isDestroyed()) return;
                if (error instanceof ApiException) {
                    ApiException api = (ApiException) error;
                    if (api.isUnauthorized() || api.isForbidden()) {
                        SessionManager.get(activity).signOutLocally(api.isForbidden() ? "forbidden" : "expired");
                        return;
                    }
                    listStatus.setText(api.getMessage());
                    return;
                }
                listStatus.setText("Could not load conversations.");
            }
        });
    }

    private void send() {
        if (sending) return;
        final String text = input.getText().toString().trim();
        if (text.isEmpty()) return;
        input.setText("");
        sending = true;
        sendButton.setEnabled(false);
        Ui.setVisible(progress, true);
        Ui.setVisible(threadStatus, false);
        addBubble("owner", text, true);
        if (threadTitle.getText().toString().equals("New conversation")) threadTitle.setText("Conversation");

        final String thread = conversationId;
        Async.io(() -> Repo.chat(text, thread), new Async.Result<Models.ChatReply>() {
            @Override
            public void onSuccess(Models.ChatReply reply) {
                sending = false;
                if (activity.isFinishing() || activity.isDestroyed()) return;
                sendButton.setEnabled(true);
                Ui.setVisible(progress, false);
                conversationId = reply.conversationId;
                addBubble("zenitsu", reply.reply, true);
                if (!reply.tools.isEmpty()) {
                    StringBuilder tools = new StringBuilder("Read: ");
                    for (int i = 0; i < reply.tools.size(); i++) {
                        Models.ToolRead tool = reply.tools.get(i);
                        if (i > 0) tools.append(", ");
                        tools.append(tool.tool);
                        if (!tool.dataAvailable) tools.append(" (unavailable)");
                    }
                    TextView toolLine = Ui.muted(activity, tools.toString());
                    toolLine.setPadding(Ui.dp(activity, 4), Ui.dp(activity, 2), 0, 0);
                    threadMessages.addView(toolLine, Ui.matchWrap());
                }
                if (!reply.stored) {
                    threadStatus.setText("The reply could not be saved to history. It is shown here; it will not appear in past conversations.");
                    Ui.setVisible(threadStatus, true);
                }
                scrollThreadToBottom();
            }

            @Override
            public void onError(Exception error) {
                sending = false;
                if (activity.isFinishing() || activity.isDestroyed()) return;
                sendButton.setEnabled(true);
                Ui.setVisible(progress, false);
                if (error instanceof ApiException) {
                    ApiException api = (ApiException) error;
                    if (api.isUnauthorized() || api.isForbidden()) {
                        SessionManager.get(activity).signOutLocally(api.isForbidden() ? "forbidden" : "expired");
                        return;
                    }
                    String message;
                    if (api.status == 429) {
                        message = "Daily limit reached. Try again tomorrow.";
                    } else if (api.status == 502) {
                        message = "Zenitsu could not reach a provider. Nothing was changed.";
                    } else if (api.status == 503) {
                        message = api.getMessage();
                    } else {
                        message = api.getMessage();
                    }
                    addBubble("error", message, false);
                    return;
                }
                addBubble("error", "Zenitsu could not answer. Nothing was changed.", false);
            }
        });
    }

    private void addBubble(String role, String text, boolean scroll) {
        boolean mine = "owner".equals(role);
        boolean error = "error".equals(role);

        TextView bubble = new TextView(activity);
        bubble.setText(text);
        bubble.setTextSize(15);
        bubble.setLineSpacing(Ui.dp(activity, 3), 1f);
        int pad = Ui.dp(activity, 12);
        bubble.setPadding(pad, pad, pad, pad);
        bubble.setTextIsSelectable(true);
        if (mine) {
            bubble.setTextColor(Ui.color(activity, R.color.zenitsu_on_accent));
            bubble.setBackground(Ui.rounded(activity, Ui.color(activity, R.color.zenitsu_accent), android.graphics.Color.TRANSPARENT, 16));
        } else if (error) {
            bubble.setTextColor(Ui.color(activity, R.color.zenitsu_bad));
            bubble.setBackground(Ui.rounded(activity, Ui.color(activity, R.color.zenitsu_surface), Ui.color(activity, R.color.zenitsu_bad), 16));
        } else {
            bubble.setTextColor(Ui.color(activity, R.color.zenitsu_text));
            bubble.setBackground(Ui.rounded(activity, Ui.color(activity, R.color.zenitsu_surface_alt), Ui.color(activity, R.color.zenitsu_stroke), 16));
        }

        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(Ui.dp(activity, 12), Ui.dp(activity, 4), Ui.dp(activity, 12), Ui.dp(activity, 4));
        LinearLayout.LayoutParams bubbleParams = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 5f);
        LinearLayout.LayoutParams spacer = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (mine) {
            row.addView(new View(activity), spacer);
            row.addView(bubble, bubbleParams);
        } else {
            row.addView(bubble, bubbleParams);
            row.addView(new View(activity), spacer);
        }
        threadMessages.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        if (scroll) scrollThreadToBottom();
    }

    private void scrollThreadToBottom() {
        threadScroll.post(() -> threadScroll.fullScroll(View.FOCUS_DOWN));
    }

    private void handleError(Exception error, LinearLayout container) {
        if (error instanceof ApiException) {
            ApiException api = (ApiException) error;
            if (api.isUnauthorized() || api.isForbidden()) {
                SessionManager.get(activity).signOutLocally(api.isForbidden() ? "forbidden" : "expired");
                return;
            }
            addBubble("error", api.getMessage(), false);
            return;
        }
        addBubble("error", "Could not load that conversation.", false);
    }
}
