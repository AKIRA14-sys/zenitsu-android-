package com.nextvo.zenitsu.ui;

import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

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
 * One call: the session facts, the full transcript with each turn's origin, and the
 * summary with its follow-ups.
 *
 * A finished call with no summary yet offers "Summarise" — the summary is generated once,
 * by the same engine and daily budget as every other answer, and stored. A live call is
 * refused with the server's own reason rather than storing an empty summary.
 */
public class CallDetailActivity extends AppCompatActivity {
    public static final String EXTRA_CALL_ID = "call_id";

    private String callId;
    private LinearLayout content;
    private TextView status;
    private boolean summarizing = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        callId = getIntent().getStringExtra(EXTRA_CALL_ID);
        if (callId == null || callId.isEmpty()) {
            finish();
            return;
        }

        content = Ui.column(this, 20);
        content.setBackgroundColor(Ui.color(this, R.color.zenitsu_bg));

        LinearLayout header = Ui.row(this);
        MaterialButton back = Ui.button(this, "‹ Back", false);
        back.setOnClickListener(v -> finish());
        header.addView(back);
        TextView title = Ui.heading(this, "Call");
        title.setPadding(Ui.dp(this, 12), 0, 0, 0);
        header.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        content.addView(header, Ui.matchWrap());

        status = Ui.muted(this, "Loading…");
        content.addView(status, Ui.matchWrapTop(10));

        addContentView(Ui.scroll(this, content), new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        load(false);
    }

    private void load(boolean summarize) {
        status.setText("Loading…");
        Ui.setVisible(status, true);
        Async.io(() -> Repo.callDetail(callId, summarize), new Async.Result<Models.CallDetail>() {
            @Override
            public void onSuccess(Models.CallDetail detail) {
                if (isFinishing() || isDestroyed()) return;
                Ui.setVisible(status, false);
                render(detail);
            }

            @Override
            public void onError(Exception error) {
                if (isFinishing() || isDestroyed()) return;
                if (error instanceof ApiException) {
                    ApiException api = (ApiException) error;
                    if (api.isUnauthorized() || api.isForbidden()) {
                        SessionManager.get(CallDetailActivity.this).signOutLocally(api.isForbidden() ? "forbidden" : "expired");
                        finish();
                        return;
                    }
                    status.setText(api.getMessage());
                    return;
                }
                status.setText("That call could not be loaded.");
            }
        });
    }

    private void render(Models.CallDetail detail) {
        // Remove everything after the header/status and rebuild the body.
        int keep = Math.min(content.getChildCount(), 2);
        while (content.getChildCount() > keep) content.removeViewAt(content.getChildCount() - 1);

        LinearLayout facts = Ui.card(this, 16);
        LinearLayout top = Ui.row(this);
        TextView headline = Ui.body(this, "outgoing".equals(detail.direction) ? "Outgoing call" : "Incoming call");
        headline.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        top.addView(headline, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        top.addView(Ui.pill(this, Ui.prettyStatus(detail.status), Ui.color(this, R.color.zenitsu_surface_alt), Ui.statusColor(this, detail.status)));
        facts.addView(top);

        facts.addView(Ui.muted(this, TimeFmt.friendly(detail.startedAt)
                + (detail.endedAt != null ? "  ·  " + TimeFmt.duration(TimeFmt.secondsBetween(detail.startedAt, detail.endedAt)) : "")), Ui.matchWrapTop(6));
        if (detail.ringReason != null && !detail.ringReason.trim().isEmpty()) {
            facts.addView(Ui.body(this, "Reason: " + detail.ringReason), Ui.matchWrapTop(6));
        }
        if (detail.endedReason != null && !detail.endedReason.isEmpty()) {
            facts.addView(Ui.muted(this, "Ended: " + detail.endedReason), Ui.matchWrapTop(4));
        }
        content.addView(facts, Ui.matchWrapTop(10));

        // Summary
        content.addView(Ui.heading(this, "Summary"), Ui.matchWrapTop(20));
        if (detail.summary != null) {
            LinearLayout card = Ui.card(this, 16);
            card.addView(Ui.body(this, detail.summary.summary));
            if (detail.summary.followUps != null && !detail.summary.followUps.isEmpty()) {
                card.addView(Ui.muted(this, "Follow-ups"), Ui.matchWrapTop(10));
                for (String followUp : detail.summary.followUps) {
                    TextView line = Ui.body(this, "• " + followUp);
                    card.addView(line, Ui.matchWrapTop(4));
                }
            }
            card.addView(Ui.muted(this, "Generated by " + (detail.summary.provider == null ? "Zenitsu" : detail.summary.provider)
                    + (detail.summary.model == null ? "" : " · " + detail.summary.model)
                    + "  ·  " + TimeFmt.friendly(detail.summary.createdAt)), Ui.matchWrapTop(8));
            content.addView(card, Ui.matchWrapTop(8));
        } else if (detail.summaryPending) {
            TextView note = Ui.muted(this, "No summary yet. It is generated only when you ask for it.");
            content.addView(note, Ui.matchWrapTop(8));
            MaterialButton summarise = Ui.button(this, summarizing ? "Summarising…" : "Summarise this call", true);
            summarise.setEnabled(!summarizing);
            summarise.setOnClickListener(v -> {
                if (summarizing) return;
                summarizing = true;
                summarise.setText("Summarising…");
                Async.io(() -> Repo.summarizeCall(callId), new Async.Result<Models.CallSummary>() {
                    @Override
                    public void onSuccess(Models.CallSummary value) {
                        summarizing = false;
                        if (isFinishing() || isDestroyed()) return;
                        load(false);
                    }

                    @Override
                    public void onError(Exception error) {
                        summarizing = false;
                        if (isFinishing() || isDestroyed()) return;
                        if (error instanceof ApiException) {
                            ApiException api = (ApiException) error;
                            if (api.isUnauthorized()) {
                                SessionManager.get(CallDetailActivity.this).signOutLocally("expired");
                                finish();
                                return;
                            }
                            android.widget.Toast.makeText(CallDetailActivity.this, api.getMessage(), android.widget.Toast.LENGTH_LONG).show();
                            return;
                        }
                        android.widget.Toast.makeText(CallDetailActivity.this, "The summary could not be generated.", android.widget.Toast.LENGTH_LONG).show();
                    }
                });
            });
            content.addView(summarise, Ui.matchWrapTop(10));
        } else {
            content.addView(Ui.muted(this, "No summary is available for this call."), Ui.matchWrapTop(8));
        }

        // Transcript
        content.addView(Ui.heading(this, "Transcript"), Ui.matchWrapTop(20));
        if (detail.turns == null || detail.turns.isEmpty()) {
            content.addView(Ui.muted(this, detail.endedAt == null ? "The call is still in progress with nothing said yet." : "Nothing was said on this call."), Ui.matchWrapTop(8));
        } else {
            for (Models.TranscriptTurn turn : detail.turns) {
                LinearLayout bubble = Ui.card(this, 14);
                boolean owner = "owner".equals(turn.role);
                String label = owner ? "You" : "Zenitsu";
                if (turn.origin != null && !turn.origin.isEmpty()) {
                    label += "  ·  " + originLabel(turn.origin);
                }
                bubble.addView(Ui.muted(this, label));
                TextView text = Ui.body(this, turn.content);
                bubble.addView(text, Ui.matchWrapTop(4));
                if (!owner) {
                    bubble.setBackground(Ui.rounded(this, Ui.color(this, R.color.zenitsu_surface_alt), Ui.color(this, R.color.zenitsu_stroke), 16));
                }
                content.addView(bubble, Ui.matchWrapTop(10));
            }
        }

        content.addView(Ui.muted(this, "Speech-to-text happened on the device or in the browser; transcript turns are labelled with where they came from. No audio was recorded or stored."), Ui.matchWrapTop(20));
    }

    private static String originLabel(String origin) {
        switch (origin) {
            case "device":
                return "phone speech";
            case "browser":
                return "browser speech";
            case "typed":
                return "typed";
            case "server":
                return "Zenitsu";
            default:
                return origin;
        }
    }
}
