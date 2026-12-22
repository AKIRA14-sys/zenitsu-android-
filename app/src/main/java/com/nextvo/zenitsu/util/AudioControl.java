package com.nextvo.zenitsu.util;

import android.content.Context;
import android.media.AudioManager;

/**
 * Speaker and microphone routing for a live call.
 *
 * The call screen exposes two controls that only exist because the OS owns them:
 *
 * <ul>
 *   <li><b>Speaker</b> — routes the call's output to the loudspeaker. It puts the audio
 *       manager into {@link AudioManager#MODE_IN_COMMUNICATION} first, because that is the
 *       mode in which {@code setSpeakerphoneOn} actually moves a call stream; in
 *       {@code MODE_NORMAL} the request is accepted and ignored on many devices.</li>
 *   <li><b>Mute</b> — silences the microphone with {@code setMicrophoneMute}. It is a
 *       property of the hardware, independent of what the screen thinks it is doing, so
 *       the call screen keeps its own {@code muted} flag and this class only ever applies
 *       the hardware side.</li>
 * </ul>
 *
 * Everything is restored in {@link #release()}: a leaked speakerphone-on or a latched
 * microphone mute outlives the call and is one of the classic "my mic is dead in the next
 * app" bugs, so the restore is unconditional rather than best-effort on the happy path.
 */
public final class AudioControl {
    private final AudioManager audioManager;
    private boolean speakerOn = false;
    private boolean micMuted = false;
    private boolean active = false;

    public AudioControl(Context context) {
        this.audioManager = (AudioManager) context.getApplicationContext()
                .getSystemService(Context.AUDIO_SERVICE);
    }

    /** True when the device can route to a speaker at all; the control hides itself when not. */
    public boolean hasSpeaker() {
        return audioManager != null;
    }

    /** True when the microphone can be muted through the audio manager. */
    public boolean canMuteMicrophone() {
        return audioManager != null;
    }

    /**
     * Routes call audio to the loudspeaker, or back to the earpiece.
     *
     * Enters communication mode on the first call so the routing change is honoured, and
     * leaves the previous value untouched if the platform refuses it — the button reflects
     * what was asked for, and {@link #speakerOn()} reports the last accepted request.
     */
    public void setSpeaker(boolean on) {
        if (audioManager == null) return;
        try {
            if (on && !active) {
                audioManager.setMode(AudioManager.MODE_IN_COMMUNICATION);
                active = true;
            }
            audioManager.setSpeakerphoneOn(on);
            speakerOn = on;
        } catch (RuntimeException ignored) {
            // Some devices refuse routing changes from the background; the call audio
            // simply stays on the current route and the button reports the real state.
        }
    }

    public boolean speakerOn() {
        return speakerOn;
    }

    /** Silences, or restores, the microphone. Independent of listening/speaking state. */
    public void setMicrophoneMuted(boolean muted) {
        if (audioManager == null) return;
        try {
            audioManager.setMicrophoneMute(muted);
            micMuted = muted;
        } catch (RuntimeException ignored) {
            // No microphone route to change; leave the reported state alone.
        }
    }

    public boolean microphoneMuted() {
        return micMuted;
    }

    /**
     * Puts the microphone back and returns the device to normal mode.
     *
     * Unmuting comes first on purpose: if communication mode is exited while the mute flag
     * is still set, some engines keep the latch and the next app that records audio records
     * silence.
     */
    public void release() {
        if (audioManager == null) return;
        try {
            audioManager.setMicrophoneMute(false);
        } catch (RuntimeException ignored) {
            // Nothing to restore.
        }
        micMuted = false;
        try {
            audioManager.setSpeakerphoneOn(false);
        } catch (RuntimeException ignored) {
            // Nothing to restore.
        }
        speakerOn = false;
        try {
            audioManager.setMode(AudioManager.MODE_NORMAL);
        } catch (RuntimeException ignored) {
            // Already normal.
        }
        active = false;
    }
}
