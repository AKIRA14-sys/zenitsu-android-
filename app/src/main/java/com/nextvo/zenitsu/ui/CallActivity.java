package com.nextvo.zenitsu.ui;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.activity.OnBackPressedCallback;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import com.google.android.material.button.MaterialButton;
import com.nextvo.zenitsu.R;
import com.nextvo.zenitsu.data.ApiException;
import com.nextvo.zenitsu.data.Models;
import com.nextvo.zenitsu.data.Repo;
import com.nextvo.zenitsu.data.SessionManager;
import com.nextvo.zenitsu.util.Async;
import com.nextvo.zenitsu.util.AudioControl;
import com.nextvo.zenitsu.util.Prefs;
import com.nextvo.zenitsu.util.Ringer;
import com.nextvo.zenitsu.util.Speech;
import com.nextvo.zenitsu.util.TimeFmt;
import com.nextvo.zenitsu.util.Tts;
import com.nextvo.zenitsu.util.Notifier;

/**
 * The call screen: rings for an incoming call and runs a live call.
 *
 * A call is turn-based, exactly like the web call page: the phone's own recogniser turns
 * speech into text, the text goes to `/api/mobile/calls/turn`, and the reply comes back as
 * text plus (when configured) audio. There is no media server and no WebRTC.
 *
 * Modes:
 *   - Incoming (intent extra `callId`): rings and vibrates until answered, declined, or
 *     the ring window expires. Answer POSTs `answer` (the one state transition), then
 *     enters the live screen with the opening line from the server.
 *   - Outgoing (`EXTRA_OUTGOING`): starts a new call via `POST /api/mobile/calls` and goes
 *     straight to the live screen.
 *
 * The microphone is active only while the owner is holding/starting a listen, and is
 * paused while Zenitsu speaks so the call never hears its own voice. Hang-up always ends
 * the session on the server (idempotent PATCH).
 */
public class CallActivity extends AppCompatActivity {
    public static final String EXTRA_CALL_ID = "call_id";
    public static final String EXTRA_OUTGOING = "outgoing";
    public static final String ACTION_DECLINE = "com.nextvo.zenitsu.action.DECLINE";

    private static volatile boolean open = false;
    private static volatile String activeCallId = null;

    private static final int MIC_REQUEST = 8101;

    /**
     * The call's explicit state machine.
     *
     * {@link #MUTED} is in the enum so a muted call can be rendered as such, but mute is
     * deliberately NOT part of the transition table: {@link #muted} is an independent
     * hardware property that overlays whatever the call is doing. A muted call can still
     * be speaking, processing or waiting for the owner — which is exactly why the overlay
     * is a boolean and not a state you can only be in.
     */
    public enum CallState { CONNECTING, RINGING, LISTENING, PROCESSING, SPEAKING, MUTED, ENDING, ENDED, ERROR }

    private CallState state = CallState.RINGING;
    /** Microphone muted. Independent of {@link #state}, as the state machine requires. */
    private boolean muted = false;
    /** Loudspeaker routing. Also independent: it says nothing about what the call is doing. */
    private boolean speakerOn = false;
    /** True between {@code speech.start} and its callback, so backgrounding can release it. */
    private boolean recognising = false;
    /** True while the runtime-permission dialog is up, so nobody asks twice. */
    private boolean micRequestPending = false;

    private String sessionId = null;
    private int maxSeconds = 900;
    private long startedAtMillis = 0L;
    private long ringExpiresAtMillis = 0L;

    private final Speech speech = new Speech();
    private final Tts tts = new Tts();
    private final Ringer ringer = new Ringer();
    /** Built in {@link #onCreate}: an Activity has no base context during field init. */
    private AudioControl audio;
    private final android.os.Handler ticker = new android.os.Handler(android.os.Looper.getMainLooper());

    private LinearLayout root;
    private LinearLayout transcriptBox;
    private ScrollView transcriptScroll;
    private TextView headerTitle;
    private TextView headerSub;
    private TextView statusLine;
    private TextView partialLine;
    private MaterialButton micButton;
    private MaterialButton hangUpButton;
    private MaterialButton speakerButton;
    private MaterialButton muteButton;
    private EditText typedInput;
    private MaterialButton sendButton;
    private View ringControls;

    private String pendingOpening = null;

    // ---------------------------------------------------------------------------------
    // Intents and static state
    // ---------------------------------------------------------------------------------

    public static Intent incomingIntent(Context context, String callId) {
        Intent intent = new Intent(context, CallActivity.class);
        intent.putExtra(EXTRA_CALL_ID, callId);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return intent;
    }

    public static Intent outgoingIntent(Context context) {
        Intent intent = new Intent(context, CallActivity.class);
        intent.putExtra(EXTRA_OUTGOING, true);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return intent;
    }

    public static boolean isOpen() {
        return open;
    }

    public static String currentCallId() {
        return activeCallId;
    }

    // ---------------------------------------------------------------------------------
    // State machine
    // ---------------------------------------------------------------------------------

    /** True while the call is in a phase that owns the screen (everything but ringing/ended). */
    private boolean isLive() {
        return state == CallState.CONNECTING
                || state == CallState.LISTENING
                || state == CallState.PROCESSING
                || state == CallState.SPEAKING
                || state == CallState.MUTED;
    }

    /** True once the call can no longer do anything: ending, ended or failed. */
    private boolean isEnded() {
        return state == CallState.ENDING || state == CallState.ENDED || state == CallState.ERROR;
    }

    private void setState(CallState next) {
        state = next;
    }

    /**
     * The phase as the owner sees it.
     *
     * {@link #state} is never overwritten by muting — that is the whole point of keeping
     * mute independent — so this is the one place the {@link CallState#MUTED} value is
     * produced: an overlay on top of whatever the call is actually doing.
     */
    public CallState effectiveState() {
        return muted ? CallState.MUTED : state;
    }

    /** The one place that decides what the phase label says, so no screen can disagree. */
    private void renderPhase() {
        if (!isLive() || headerSub == null) return;
        if (state == CallState.PROCESSING) {
            // The ticker owns the header during a turn, exactly as before: it holds the
            // countdown and skips the update while Zenitsu is working.
            return;
        }
        if (state == CallState.SPEAKING) {
            headerSub.setText(effectiveState() == CallState.MUTED
                    ? "Zenitsu is speaking…  ·  muted"
                    : "Zenitsu is speaking…");
            return;
        }
        if (effectiveState() == CallState.MUTED) {
            headerSub.setText("Live call  ·  muted");
            return;
        }
        switch (state) {
            case CONNECTING:
                headerSub.setText("Connecting…");
                break;
            case LISTENING:
                headerSub.setText(recognising ? "Listening…" : "Live call");
                break;
            default:
                headerSub.setText("Live call");
                break;
        }
    }

    // ---------------------------------------------------------------------------------
    // Lifecycle
    // ---------------------------------------------------------------------------------

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        audio = new AudioControl(this);
        open = true;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        if (!SessionManager.get(this).isSignedIn()) {
            finish();
            return;
        }

        String callId = getIntent().getStringExtra(EXTRA_CALL_ID);
        boolean outgoing = getIntent().getBooleanExtra(EXTRA_OUTGOING, false);

        if (ACTION_DECLINE.equals(getIntent().getAction()) && callId != null) {
            declineAndFinish(callId);
            return;
        }

        buildUi();

        if (outgoing) {
            activeCallId = null;
            startOutgoing();
        } else if (callId != null && !callId.isEmpty()) {
            activeCallId = callId;
            showRinging(callId);
        } else {
            finish();
            return;
        }

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (state == CallState.RINGING && activeCallId != null) {
                    declineAndFinish(activeCallId);
                    return;
                }
                hangUp("owner");
            }
        });
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (ACTION_DECLINE.equals(intent.getAction()) && activeCallId != null) {
            declineAndFinish(activeCallId);
        }
    }

    /**
     * The screen is no longer visible.
     *
     * The recogniser is released here rather than left running: Android stops delivering
     * its results once the activity is not visible, so a listen that survives into the
     * background can never complete and would leave the button stuck on "Listening…".
     * The call itself is deliberately NOT torn down — it lives on the server, and a call
     * that dropped because the owner checked a notification would be a worse bug than a
     * silent screen. {@link #onDestroy} remains the only place that ends the session.
     */
    @Override
    protected void onStop() {
        super.onStop();
        if (recognising) {
            abortListening("Paused in the background — tap the mic when you are back.");
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        ticker.removeCallbacksAndMessages(null);
        speech.cancel();
        tts.release();
        if (audio != null) audio.release();
        ringer.stop();
        Notifier.cancelIncomingCall(this);
        if (sessionId != null && isLive()) {
            // Leaving the screen ends the call; fire-and-forget and idempotent server-side.
            final String id = sessionId;
            Async.run(() -> {
                try {
                    Repo.endCall(id, "owner");
                } catch (Exception ignored) {
                    // The sweep will close an abandoned session.
                }
            });
        }
        open = false;
        activeCallId = null;
    }

    // ---------------------------------------------------------------------------------
    // UI construction
    // ---------------------------------------------------------------------------------

    private void buildUi() {
        root = Ui.column(this, 20);
        root.setBackgroundColor(Ui.color(this, R.color.zenitsu_bg));
        root.setGravity(Gravity.CENTER_HORIZONTAL);

        headerTitle = Ui.title(this, "Zenitsu");
        headerTitle.setGravity(Gravity.CENTER);
        root.addView(headerTitle, Ui.matchWrapTop(24));

        headerSub = Ui.muted(this, "");
        headerSub.setGravity(Gravity.CENTER);
        root.addView(headerSub, Ui.matchWrapTop(6));

        // Ringing controls (Answer / Decline)
        ringControls = buildRingControls();
        root.addView(ringControls, Ui.matchWrapTop(36));

        // Transcript (live calls)
        transcriptBox = Ui.column(this, 14);
        transcriptScroll = new ScrollView(this);
        transcriptScroll.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        transcriptScroll.addView(transcriptBox, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        Ui.setVisible(transcriptScroll, false);
        root.addView(transcriptScroll);

        statusLine = Ui.muted(this, "");
        statusLine.setGravity(Gravity.CENTER);
        root.addView(statusLine, Ui.matchWrapTop(8));

        partialLine = Ui.body(this, "");
        partialLine.setGravity(Gravity.CENTER);
        partialLine.setTextColor(Ui.color(this, R.color.zenitsu_accent));
        Ui.setVisible(partialLine, false);
        root.addView(partialLine, Ui.matchWrapTop(6));

        // Live controls: the primary pair (speak / hang up) and the audio pair the OS
        // owns (speaker / mute). Both rows share one tag so they appear and disappear
        // together, exactly as the single row did before.
        LinearLayout liveControls = Ui.column(this, 0);
        liveControls.setGravity(Gravity.CENTER_HORIZONTAL);

        LinearLayout primaryRow = Ui.row(this);
        primaryRow.setGravity(Gravity.CENTER);
        micButton = Ui.button(this, "Hold to speak", true);
        micButton.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(this, 150), Ui.dp(this, 56)));
        micButton.setOnClickListener(v -> onMicTapped());
        primaryRow.addView(micButton);

        hangUpButton = Ui.dangerButton(this, "Hang up");
        LinearLayout.LayoutParams hangParams = new LinearLayout.LayoutParams(Ui.dp(this, 120), Ui.dp(this, 56));
        hangParams.leftMargin = Ui.dp(this, 12);
        hangUpButton.setOnClickListener(v -> hangUp("owner"));
        primaryRow.addView(hangUpButton, hangParams);
        liveControls.addView(primaryRow);

        LinearLayout audioRow = Ui.row(this);
        audioRow.setGravity(Gravity.CENTER);
        speakerButton = Ui.button(this, "Speaker", false);
        speakerButton.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(this, 116), Ui.dp(this, 46)));
        speakerButton.setOnClickListener(v -> onSpeakerTapped());
        audioRow.addView(speakerButton);

        muteButton = Ui.button(this, "Mute", false);
        LinearLayout.LayoutParams muteParams = new LinearLayout.LayoutParams(Ui.dp(this, 116), Ui.dp(this, 46));
        muteParams.leftMargin = Ui.dp(this, 12);
        muteButton.setOnClickListener(v -> onMuteTapped());
        audioRow.addView(muteButton, muteParams);
        liveControls.addView(audioRow, Ui.matchWrapTop(10));

        liveControls.setTag("live_controls");
        root.addView(liveControls, Ui.matchWrapTop(12));
        Ui.setVisible(liveControls, false);

        // Typed fallback
        LinearLayout composer = Ui.row(this);
        typedInput = Ui.plainField(this, "Type instead…");
        typedInput.setSingleLine(true);
        composer.addView(typedInput, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        sendButton = Ui.button(this, "Send", false);
        LinearLayout.LayoutParams sendParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sendParams.leftMargin = Ui.dp(this, 8);
        sendButton.setOnClickListener(v -> sendTyped());
        composer.addView(sendButton, sendParams);
        composer.setTag("composer");
        Ui.setVisible(composer, false);
        root.addView(composer, Ui.matchWrapTop(10));

        addContentView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private View buildRingControls() {
        LinearLayout box = Ui.column(this, 16);
        box.setGravity(Gravity.CENTER_HORIZONTAL);

        TextView ringLabel = Ui.heading(this, "Incoming call");
        ringLabel.setGravity(Gravity.CENTER);
        box.addView(ringLabel);

        TextView ringHint = Ui.muted(this, "Answer to talk to Zenitsu. It is a turn-based call: tap the mic to speak, and Zenitsu answers aloud.");
        ringHint.setGravity(Gravity.CENTER);
        box.addView(ringHint, Ui.matchWrapTop(8));

        LinearLayout buttons = Ui.row(this);
        buttons.setGravity(Gravity.CENTER);

        MaterialButton decline = Ui.dangerButton(this, "Decline");
        decline.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(this, 130), Ui.dp(this, 56)));
        decline.setOnClickListener(v -> {
            if (activeCallId != null) declineAndFinish(activeCallId);
        });
        buttons.addView(decline);

        MaterialButton answer = Ui.button(this, "Answer", true);
        LinearLayout.LayoutParams answerParams = new LinearLayout.LayoutParams(Ui.dp(this, 130), Ui.dp(this, 56));
        answerParams.leftMargin = Ui.dp(this, 14);
        answer.setOnClickListener(v -> {
            if (activeCallId != null) answerCall(activeCallId);
        });
        buttons.addView(answer, answerParams);

        box.addView(buttons, Ui.matchWrapTop(24));
        return box;
    }

    // ---------------------------------------------------------------------------------
    // Ringing
    // ---------------------------------------------------------------------------------

    private void showRinging(String callId) {
        setState(CallState.RINGING);
        activeCallId = callId;
        headerSub.setText("Incoming call");
        statusLine.setText("");
        Ui.setVisible(ringControls, true);
        Ui.setVisible(transcriptScroll, false);

        // Adopt the call to show what it is about and when it expires. If it is no longer
        // ringing, say so and close — never show an Answer button for a dead call.
        Async.io(() -> Repo.adoptCall(callId), new Async.Result<Models.RingingCall>() {
            @Override
            public void onSuccess(Models.RingingCall call) {
                if (isFinishing() || isDestroyed()) return;
                if (call == null) {
                    statusLine.setText("That call is no longer ringing.");
                    ringer.stop();
                    finishAfterBriefDelay();
                    return;
                }
                if (!"ringing".equals(call.status)) {
                    // Already answered elsewhere or ended.
                    statusLine.setText("That call was already handled.");
                    Ui.setVisible(ringControls, false);
                    finishAfterBriefDelay();
                    return;
                }
                if (call.reason != null && !call.reason.trim().isEmpty()) {
                    headerTitle.setText(call.reason);
                }
                if (call.openingMessage != null && !call.openingMessage.trim().isEmpty()) {
                    pendingOpening = call.openingMessage;
                }
                if (call.expiresAt != null) {
                    // Parse the ISO instant into millis for the countdown.
                    ringExpiresAtMillis = parseIsoMillis(call.expiresAt);
                }
                if (Prefs.speakReplies(CallActivity.this)) ringer.start(CallActivity.this);
                startRingCountdown();
            }

            @Override
            public void onError(Exception error) {
                if (isFinishing() || isDestroyed()) return;
                if (error instanceof ApiException) {
                    ApiException api = (ApiException) error;
                    if (api.isUnauthorized() || api.isForbidden()) {
                        SessionManager.get(CallActivity.this).signOutLocally(api.isForbidden() ? "forbidden" : "expired");
                        finish();
                        return;
                    }
                }
                // Could not adopt: still allow answering; the server decides.
                if (Prefs.speakReplies(CallActivity.this)) ringer.start(CallActivity.this);
                startRingCountdown();
            }
        });
    }

    private void startRingCountdown() {
        ticker.post(new Runnable() {
            @Override
            public void run() {
                if (isFinishing() || isDestroyed() || state != CallState.RINGING) return;
                if (ringExpiresAtMillis > 0) {
                    long remaining = ringExpiresAtMillis - System.currentTimeMillis();
                    if (remaining <= 0) {
                        ringer.stop();
                        Notifier.cancelIncomingCall(CallActivity.this);
                        if (activeCallId != null) Repo.markMissed(activeCallId);
                        statusLine.setText("Missed call.");
                        Ui.setVisible(ringControls, false);
                        finishAfterBriefDelay();
                        return;
                    }
                    statusLine.setText("Ringing — " + Math.max(1, remaining / 1000) + "s left");
                } else {
                    statusLine.setText("Ringing…");
                }
                ticker.postDelayed(this, 1000);
            }
        });
    }

    private void answerCall(String callId) {
        ringer.stop();
        Notifier.cancelIncomingCall(this);
        statusLine.setText("Connecting…");
        Ui.setVisible(ringControls, false);

        Async.io(() -> Repo.answerCall(callId), new Async.Result<Models.AnswerResult>() {
            @Override
            public void onSuccess(Models.AnswerResult result) {
                if (isFinishing() || isDestroyed()) return;
                sessionId = result.callId == null ? callId : result.callId;
                activeCallId = sessionId;
                startedAtMillis = System.currentTimeMillis();
                setState(CallState.CONNECTING);
                enterLive(result.openingMessage != null ? result.openingMessage : pendingOpening);
            }

            @Override
            public void onError(Exception error) {
                if (isFinishing() || isDestroyed()) return;
                if (error instanceof ApiException) {
                    ApiException api = (ApiException) error;
                    if (api.isUnauthorized() || api.isForbidden()) {
                        SessionManager.get(CallActivity.this).signOutLocally(api.isForbidden() ? "forbidden" : "expired");
                        finish();
                        return;
                    }
                    statusLine.setText(api.getMessage());
                    finishAfterBriefDelay();
                    return;
                }
                statusLine.setText("That call could not be answered.");
                finishAfterBriefDelay();
            }
        });
    }

    private void declineAndFinish(String callId) {
        ringer.stop();
        Notifier.cancelIncomingCall(this);
        setState(CallState.ENDED);
        Async.run(() -> {
            try {
                Repo.declineCall(callId);
            } catch (Exception ignored) {
                // Already gone or expired; nothing further to do.
            }
        });
        finish();
    }

    // ---------------------------------------------------------------------------------
    // Outgoing
    // ---------------------------------------------------------------------------------

    private void startOutgoing() {
        setState(CallState.CONNECTING); // until the session opens
        Ui.setVisible(ringControls, false);
        headerSub.setText("Starting call…");
        statusLine.setText("Connecting…");

        Async.io(() -> Repo.startCall(null), new Async.Result<Models.StartResult>() {
            @Override
            public void onSuccess(Models.StartResult result) {
                if (isFinishing() || isDestroyed()) return;
                if (result.session == null) {
                    statusLine.setText("The call could not be started.");
                    finishAfterBriefDelay();
                    return;
                }
                sessionId = result.session.id;
                activeCallId = sessionId;
                maxSeconds = result.maxSeconds;
                startedAtMillis = System.currentTimeMillis();
                setState(CallState.CONNECTING);
                enterLive(null);
            }

            @Override
            public void onError(Exception error) {
                if (isFinishing() || isDestroyed()) return;
                if (error instanceof ApiException) {
                    ApiException api = (ApiException) error;
                    if (api.isUnauthorized() || api.isForbidden()) {
                        SessionManager.get(CallActivity.this).signOutLocally(api.isForbidden() ? "forbidden" : "expired");
                        finish();
                        return;
                    }
                    statusLine.setText(api.isConflict() ? "A call is already in progress. End it before starting another." : api.getMessage());
                    finishAfterBriefDelay();
                    return;
                }
                statusLine.setText("The call could not be started. Check the connection.");
                finishAfterBriefDelay();
            }
        });
    }

    // ---------------------------------------------------------------------------------
    // Live call
    // ---------------------------------------------------------------------------------

    private void enterLive(String openingMessage) {
        setState(CallState.LISTENING);
        headerTitle.setText("Zenitsu");
        renderPhase();
        Ui.setVisible(ringControls, false);
        Ui.setVisible(transcriptScroll, true);
        Ui.setVisible(findTagged("live_controls"), true);
        Ui.setVisible(findTagged("composer"), true);
        speakerButton.setText(speakerOn ? "Speaker on" : "Speaker");
        muteButton.setText(muted ? "Unmute" : "Mute");

        // Ask for the microphone before anything tries to use it. When the dialog is still
        // up by the time the opening line finishes, autoListen() backs off quietly and the
        // permission callback starts the listen instead — no second dialog, no dead end.
        requestMicIfNeeded();

        if (openingMessage != null && !openingMessage.trim().isEmpty()) {
            addBubble("zenitsu", openingMessage);
            if (Prefs.speakReplies(this)) {
                // One callback, armed BEFORE the playback starts. The previous code set it
                // afterwards, so the opening line's callback overwrote the state-reset one
                // and the screen stayed on "Zenitsu is speaking" with a dead mic.
                speakAloud(openingMessage, null, null, this::afterOpeningSpoken);
            } else {
                statusLine.setText("Your turn — tap the mic and speak.");
                autoListen();
            }
        } else {
            statusLine.setText("Your turn — tap the mic and speak.");
            autoListen();
        }

        startCallTicker();
    }

    /** The opening line has been (or could not be) spoken: hand the turn to the owner. */
    private void afterOpeningSpoken() {
        if (!isLive()) return;
        statusLine.setText("Your turn — tap the mic and speak.");
        autoListen();
    }

    private void startCallTicker() {
        ticker.post(new Runnable() {
            @Override
            public void run() {
                if (isFinishing() || isDestroyed() || !isLive()) return;
                long elapsed = System.currentTimeMillis() - startedAtMillis;
                long remainingMs = maxSeconds * 1000L - elapsed;
                if (remainingMs <= 0) {
                    statusLine.setText("Time limit reached — ending the call.");
                    hangUp("timeout");
                    return;
                }
                // The phase label owns the header while Zenitsu is speaking or working;
                // at every other moment the header is the countdown, as before.
                if (state != CallState.SPEAKING && state != CallState.PROCESSING) {
                    String prefix = effectiveState() == CallState.MUTED
                            ? "Live call  ·  muted  ·  "
                            : "Live call  ·  ";
                    headerSub.setText(prefix + TimeFmt.countdown(maxSeconds, elapsed) + " left");
                }
                ticker.postDelayed(this, 1000);
            }
        });
    }

    private void requestMicIfNeeded() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) return;
        if (micRequestPending) return; // the dialog already on screen is the request
        if (!Speech.available(this)) return;
        micRequestPending = true;
        ActivityCompat.requestPermissions(this, new String[] { Manifest.permission.RECORD_AUDIO }, MIC_REQUEST);
    }

    private void onMicTapped() {
        if (!isLive() || state == CallState.PROCESSING) return;
        if (state == CallState.SPEAKING) {
            statusLine.setText("Zenitsu is speaking — wait a moment.");
            return;
        }
        if (muted) {
            statusLine.setText("Microphone muted — unmute to speak.");
            return;
        }
        if (recognising) return; // already listening
        beginListening();
    }

    /**
     * Starts one listen.
     *
     * Shared by the tap-to-speak button and by {@link #autoListen()}, so there is exactly
     * one place that asks for permission, stops playback and arms the recogniser — a
     * second copy is how the two paths drift apart.
     */
    private void beginListening() {
        if (!isLive() || muted || recognising) return;
        if (!Speech.available(this)) {
            statusLine.setText("No speech recogniser on this device. Type your message below.");
            return;
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            // autoListen() and the button both land here; the permission callback resumes.
            requestMicIfNeeded();
            return;
        }

        // Stop any playback first so the mic cannot hear Zenitsu.
        tts.stop();
        setState(CallState.LISTENING);
        statusLine.setText("Listening…");
        micButton.setText("Listening…");
        micButton.setEnabled(false);
        Ui.setVisible(partialLine, true);
        recognising = true;

        speech.start(this, new Speech.Callback() {
            private void done() {
                recognising = false;
                Ui.setVisible(partialLine, false);
                micButton.setText("Hold to speak");
                micButton.setEnabled(true);
            }

            @Override
            public void onPartial(String text) {
                partialLine.setText(text);
            }

            @Override
            public void onFinal(String text) {
                done();
                if (text == null || text.trim().isEmpty()) {
                    statusLine.setText("I didn't catch that. Tap the mic and try again.");
                    return;
                }
                addBubble("owner", text.trim());
                submitTurn(text.trim(), "device");
            }

            @Override
            public void onError(String message) {
                done();
                statusLine.setText(message);
            }

            @Override
            public void onEndedWithoutResult() {
                done();
                statusLine.setText("I didn't hear anything. Tap the mic and try again.");
            }
        });
    }

    /**
     * Hands the turn back to the owner without them having to tap anything.
     *
     * Called after the opening line and after every reply — "auto-listen after connect,
     * resume after reply". It refuses rather than loops: muted, not live, already
     * listening, or no permission yet (in which case the pending dialog's callback
     * resumes it). The short delay lets the room settle after the speaker stops, so the
     * recogniser does not transcribe the tail of Zenitsu's own voice.
     */
    private void autoListen() {
        if (!isLive() || muted || recognising) return;
        if (state == CallState.PROCESSING || state == CallState.SPEAKING) return;
        if (!Speech.available(this)) return; // typed input is already offered below.
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            requestMicIfNeeded();
            return;
        }
        ticker.postDelayed(() -> {
            if (isLive() && !muted && !recognising && state != CallState.PROCESSING) beginListening();
        }, 350);
    }

    /**
     * Releases a listen that can no longer finish.
     *
     * {@link Speech#cancel()} deliberately fires no callback (a cancelled recogniser is
     * not an error), so the screen has to be unwound here — otherwise the button would
     * stay on "Listening…" for the rest of the call.
     */
    private void abortListening(String reason) {
        if (!recognising) return;
        recognising = false;
        speech.cancel();
        Ui.setVisible(partialLine, false);
        micButton.setText("Hold to speak");
        micButton.setEnabled(true);
        if (reason != null) statusLine.setText(reason);
    }

    /** Mute is a hardware switch: it overlays the current state instead of replacing it. */
    private void onMuteTapped() {
        if (!isLive()) return;
        muted = !muted;
        audio.setMicrophoneMuted(muted);
        muteButton.setText(muted ? "Unmute" : "Mute");
        if (muted) {
            abortListening("Microphone muted.");
            statusLine.setText("Microphone muted.");
        } else {
            statusLine.setText("Microphone on — tap the mic to speak.");
        }
        renderPhase();
    }

    private void onSpeakerTapped() {
        if (!isLive()) return;
        speakerOn = !speakerOn;
        audio.setSpeaker(speakerOn);
        speakerButton.setText(speakerOn ? "Speaker on" : "Speaker");
        statusLine.setText(speakerOn ? "Speaker on." : "Speaker off.");
    }

    private void sendTyped() {
        if (!isLive() || state == CallState.PROCESSING) return;
        String text = typedInput.getText().toString().trim();
        if (text.isEmpty()) return;
        typedInput.setText("");
        // Taking over the turn: stop the reply and release anything the recogniser holds.
        if (state == CallState.SPEAKING) tts.stop();
        abortListening(null);
        addBubble("owner", text);
        submitTurn(text, "typed");
    }

    private void submitTurn(String text, String source) {
        if (sessionId == null) return;
        setState(CallState.PROCESSING);
        sendButton.setEnabled(false);
        micButton.setEnabled(false);
        statusLine.setText("Zenitsu is thinking…");
        int atSeconds = (int) Math.max(0, (System.currentTimeMillis() - startedAtMillis) / 1000L);
        final String id = sessionId;

        Async.io(() -> Repo.callTurn(id, text, source, atSeconds), new Async.Result<Models.TurnResult>() {
            @Override
            public void onSuccess(Models.TurnResult result) {
                if (isFinishing() || isDestroyed() || !isLive()) return;
                sendButton.setEnabled(true);
                micButton.setEnabled(true);

                if (result.reply != null && !result.reply.trim().isEmpty()) {
                    addBubble("zenitsu", result.reply);
                }
                if (result.ended) {
                    statusLine.setText(result.endMessage == null ? "Zenitsu ended the call." : result.endMessage);
                    setState(CallState.ENDED);
                    finishAfterBriefDelay();
                    return;
                }

                if (Prefs.speakReplies(CallActivity.this)) {
                    Models.Voice voice = result.voice;
                    boolean hasAudio = voice != null && voice.generated && voice.audio != null && voice.audio.length > 0;
                    final String prompt = (!hasAudio && voice != null && voice.reason != null)
                            ? "Your turn. " + voice.reason
                            : "Your turn — tap the mic and speak.";
                    // The prompt and the auto-listen both wait for the playback's terminal
                    // event, which Tts now guarantees fires exactly once — so the screen
                    // cannot claim it is still speaking after the audio has stopped.
                    speakAloud(result.reply, hasAudio ? voice.audio : null, hasAudio ? voice.contentType : null, () -> {
                        if (!isLive()) return;
                        statusLine.setText(prompt);
                        autoListen();
                    });
                } else {
                    statusLine.setText("Your turn — tap the mic and speak.");
                    autoListen();
                }
            }

            @Override
            public void onError(Exception error) {
                if (isFinishing() || isDestroyed()) return;
                sendButton.setEnabled(true);
                micButton.setEnabled(true);
                // The turn never produced a reply, so the owner still owns it.
                if (state == CallState.PROCESSING) setState(CallState.LISTENING);
                if (error instanceof ApiException) {
                    ApiException api = (ApiException) error;
                    if (api.isUnauthorized() || api.isForbidden()) {
                        SessionManager.get(CallActivity.this).signOutLocally(api.isForbidden() ? "forbidden" : "expired");
                        finish();
                        return;
                    }
                    if (api.isConflict()) {
                        statusLine.setText("The call has already ended.");
                        setState(CallState.ENDED);
                        finishAfterBriefDelay();
                        return;
                    }
                    addBubble("error", api.getMessage());
                    statusLine.setText("Your turn — tap the mic to try again, or hang up.");
                    return;
                }
                addBubble("error", "Zenitsu could not answer. Nothing was changed.");
                statusLine.setText("Your turn — tap the mic to try again, or hang up.");
            }
        });
    }

    /**
     * Speaks one reply and reports back exactly once when it is over.
     *
     * The callback is passed straight into {@link Tts#speak} so it is armed before the
     * playback starts — the previous version called {@code setOnDone} afterwards, which
     * meant a second {@code setOnDone} could replace the state-reset one and leave
     * {@code speaking} stuck true with a dead mic.
     */
    private void speakAloud(String text, byte[] audio, String contentType, Runnable onFinished) {
        setState(CallState.SPEAKING);
        renderPhase();
        tts.speak(this, text, audio, contentType, () -> {
            if (isFinishing() || isDestroyed()) return;
            // Tts tags every terminal event with the playback's generation, so this runs
            // once for THIS reply and never for one that superseded it.
            if (state == CallState.SPEAKING) {
                setState(CallState.LISTENING);
                renderPhase();
            }
            if (onFinished != null) onFinished.run();
        });
    }

    private void hangUp(String reason) {
        if (isEnded()) {
            finish();
            return;
        }
        // ENDING first: the TTS callback fired by tts.stop() below then sees a non-live
        // state and cannot drag the screen back to LISTENING while it is closing down.
        setState(CallState.ENDING);
        recognising = false;
        speech.cancel();
        tts.stop();
        ringer.stop();
        Notifier.cancelIncomingCall(this);
        Ui.setVisible(findTagged("live_controls"), false);
        Ui.setVisible(findTagged("composer"), false);
        setState(CallState.ENDED);
        statusLine.setText("Call ended.");
        final String id = sessionId;
        if (id != null) {
            Async.run(() -> {
                try {
                    Repo.endCall(id, reason);
                } catch (Exception ignored) {
                    // Idempotent; the sweep closes abandoned calls.
                }
            });
        }
        finishAfterBriefDelay();
    }

    private void addBubble(String role, String text) {
        if (text == null || text.trim().isEmpty()) return;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.HORIZONTAL);
        int pad = Ui.dp(this, 12);
        TextView bubble = new TextView(this);
        bubble.setText(text);
        bubble.setTextSize(15);
        bubble.setLineSpacing(Ui.dp(this, 3), 1f);
        bubble.setPadding(pad, pad, pad, pad);
        boolean mine = "owner".equals(role);
        boolean error = "error".equals(role);
        if (mine) {
            bubble.setTextColor(Ui.color(this, R.color.zenitsu_on_accent));
            bubble.setBackground(Ui.rounded(this, Ui.color(this, R.color.zenitsu_accent), android.graphics.Color.TRANSPARENT, 16));
        } else if (error) {
            bubble.setTextColor(Ui.color(this, R.color.zenitsu_bad));
            bubble.setBackground(Ui.rounded(this, Ui.color(this, R.color.zenitsu_surface), Ui.color(this, R.color.zenitsu_bad), 16));
        } else {
            bubble.setTextColor(Ui.color(this, R.color.zenitsu_text));
            bubble.setBackground(Ui.rounded(this, Ui.color(this, R.color.zenitsu_surface_alt), Ui.color(this, R.color.zenitsu_stroke), 16));
        }
        bubble.setTypeface(Typeface.DEFAULT);
        LinearLayout.LayoutParams bubbleParams = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 5f);
        LinearLayout.LayoutParams spacer = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (mine) {
            box.addView(new View(this), spacer);
            box.addView(bubble, bubbleParams);
        } else {
            box.addView(bubble, bubbleParams);
            box.addView(new View(this), spacer);
        }
        LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowParams.topMargin = Ui.dp(this, 8);
        transcriptBox.addView(box, rowParams);
        transcriptScroll.post(() -> transcriptScroll.fullScroll(View.FOCUS_DOWN));
    }

    private View findTagged(String tag) {
        for (int i = 0; i < root.getChildCount(); i++) {
            View child = root.getChildAt(i);
            if (tag.equals(child.getTag())) return child;
        }
        return new View(this);
    }

    private void finishAfterBriefDelay() {
        ticker.postDelayed(() -> {
            if (!isFinishing() && !isDestroyed()) finish();
        }, 1400);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == MIC_REQUEST) {
            micRequestPending = false;
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                statusLine.setText("Microphone ready — tap the mic and speak.");
                // Resume whichever listen asked for it: the tap, or the auto-listen that
                // backed off when the dialog appeared.
                if (isLive() && !muted && !recognising) autoListen();
            } else {
                statusLine.setText("Microphone permission denied. You can still type your message below.");
            }
        }
    }

    /** Parses the backend's ISO-8601 instant into epoch millis, 0 when unparseable. */
    private static long parseIsoMillis(String iso) {
        if (iso == null) return 0L;
        String[] patterns = {
            "yyyy-MM-dd'T'HH:mm:ss.SSSX",
            "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
            "yyyy-MM-dd'T'HH:mm:ssX",
            "yyyy-MM-dd'T'HH:mm:ssXXX",
        };
        for (String pattern : patterns) {
            try {
                java.text.SimpleDateFormat format = new java.text.SimpleDateFormat(pattern, java.util.Locale.US);
                format.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
                java.util.Date date = format.parse(iso.trim());
                if (date != null) return date.getTime();
            } catch (java.text.ParseException ignored) {
                // try next
            }
        }
        return 0L;
    }
}
