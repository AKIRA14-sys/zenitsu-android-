package com.nextvo.zenitsu.util;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;

import java.io.File;
import java.io.FileOutputStream;
import java.util.Locale;

/**
 * Plays a spoken reply.
 *
 * Two paths, in order of preference:
 *   1. The backend's Fish Audio MP3, when the reply came with audio (or was fetched).
 *   2. The device's own TextToSpeech engine, when no audio came back or playing it failed.
 *
 * <p><b>Why every callback is tagged with a generation.</b> The call screen drives its
 * "Zenitsu is speaking" flag from {@link Done}. If that callback is lost, the flag never
 * clears, the mic button stays dead and the screen is stuck. Two separate bugs did exactly
 * that, so the contract here is explicit:
 *
 * <ul>
 *   <li><b>Every terminal event fires {@code onDone} exactly once</b> — natural completion,
 *       a MediaPlayer error, an engine error, an engine that never becomes ready, empty
 *       text, and an explicit {@link #stop()}.</li>
 *   <li><b>Callbacks belong to one playback.</b> Each {@link #speak} takes a new
 *       generation number; a completion, error or utterance id from an older generation is
 *       ignored rather than clearing the flag of the playback that replaced it.</li>
 * </ul>
 *
 * A failed playback is never surfaced as a failed answer — the written reply is already on
 * screen. Everything here runs on the main thread; files are written to the app's private
 * cache directory.
 */
public final class Tts {
    public interface Done {
        void onDone();
    }

    private static final String UTTERANCE_ID = "zenitsu_reply";

    private MediaPlayer player;
    private TextToSpeech engine;
    private boolean engineReady = false;
    private boolean engineFailed = false;
    private String pendingSpeech = null;
    private long pendingSpeechId = 0L;
    private File lastFile;

    /**
     * Identifies the current playback. Incremented by every {@link #speak} and by every
     * cancel, so a listener captured by an older MediaPlayer or utterance can be recognised
     * as stale and dropped.
     */
    private long generation = 0L;
    private Done playbackDone = null;
    /** Guards against a second terminal event for the same playback. */
    private boolean doneFired = true;

    /**
     * Plays the reply's own audio if present; otherwise speaks the text with the device
     * engine. {@code done} is invoked exactly once when this playback ends for any reason;
     * passing {@code null} is allowed and simply means nobody is listening.
     */
    public void speak(Context context, String text, byte[] audio, String contentType, Done done) {
        // Supersede: the previous playback is replaced, so its callback is dropped rather
        // than fired — otherwise starting reply B would clear the flag while B is still
        // speaking. The new callback is armed first-class below.
        cancelCurrent(false);

        long id = ++generation;
        playbackDone = done;
        doneFired = false;

        if (audio != null && audio.length > 0 && playBytes(context, audio, contentType, id)) return;
        speakWithEngine(context, text, id);
    }

    private boolean playBytes(Context context, byte[] audio, String contentType, long id) {
        MediaPlayer mp = null;
        try {
            File dir = new File(context.getCacheDir(), "tts");
            if (!dir.exists()) dir.mkdirs();
            File file = new File(dir, "reply." + (contentType != null && contentType.contains("wav") ? "wav" : "mp3"));
            try (FileOutputStream out = new FileOutputStream(file)) {
                out.write(audio);
            }
            lastFile = file;
            mp = new MediaPlayer();
            mp.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build());
            mp.setDataSource(file.getAbsolutePath());
            // THE ROOT CAUSE of the stuck "Zenitsu is speaking" state: these two listeners
            // used to tear the player down without ever running the completion callback.
            mp.setOnCompletionListener(completed -> finishPlayback(id, completed));
            mp.setOnErrorListener((failed, what, extra) -> {
                finishPlayback(id, failed);
                return true;
            });
            mp.prepare();
            player = mp;
            mp.start();
            return true;
        } catch (Exception e) {
            releasePlayer(mp);
            if (player == mp) player = null;
            // Falling back to the engine: the caller continues, so do NOT fire here — the
            // engine path owns the callback from this point.
            return false;
        }
    }

    private void speakWithEngine(Context context, String text, long id) {
        if (id != generation) return;
        if (text == null || text.trim().isEmpty() || engineFailed) {
            // Nothing will ever produce a terminal event, so produce one now.
            fireDone(id);
            return;
        }
        if (engine == null) {
            try {
                engine = new TextToSpeech(context.getApplicationContext(), status -> Async.main(() -> {
                    if (id != generation) return;
                    if (status == TextToSpeech.SUCCESS && engine != null) {
                        engineReady = true;
                        engine.setLanguage(Locale.ENGLISH);
                        engine.setSpeechRate(0.98f);
                        engine.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                            @Override
                            public void onStart(String utteranceId) {}

                            @Override
                            public void onDone(String utteranceId) {
                                Async.main(() -> fireDoneForUtterance(utteranceId));
                            }

                            @Override
                            public void onError(String utteranceId) {
                                Async.main(() -> fireDoneForUtterance(utteranceId));
                            }
                        });
                        if (pendingSpeech != null) {
                            String toSay = pendingSpeech;
                            long pendingId = pendingSpeechId;
                            pendingSpeech = null;
                            speakOnEngine(toSay, pendingId);
                        }
                    } else {
                        engineFailed = true;
                        pendingSpeech = null;
                        fireDone(id);
                    }
                }));
            } catch (RuntimeException e) {
                engineFailed = true;
                fireDone(id);
            }
            return;
        }
        if (engineReady) {
            speakOnEngine(text, id);
        } else {
            pendingSpeech = text;
            pendingSpeechId = id;
        }
    }

    /** Starts one utterance, and fires instead of hanging if the engine refuses it. */
    private void speakOnEngine(String text, long id) {
        if (engine == null || id != generation) {
            fireDone(id);
            return;
        }
        try {
            int result = engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceIdFor(id));
            if (result != TextToSpeech.SUCCESS) fireDone(id);
        } catch (RuntimeException e) {
            fireDone(id);
        }
    }

    private static String utteranceIdFor(long id) {
        return UTTERANCE_ID + "#" + id;
    }

    private void fireDoneForUtterance(String utteranceId) {
        if (utteranceId == null) return;
        int separator = utteranceId.lastIndexOf('#');
        if (separator < 0) return; // Not ours; ignore rather than guess.
        try {
            fireDone(Long.parseLong(utteranceId.substring(separator + 1)));
        } catch (NumberFormatException ignored) {
            // Malformed id from an engine that rewrote it: not a terminal event we own.
        }
    }

    /** MediaPlayer terminal event: tear down that exact player, then notify once. */
    private void finishPlayback(long id, MediaPlayer which) {
        releasePlayer(which);
        fireDone(id);
    }

    /**
     * Runs the pending callback for playback {@code id} if it is still the current one and
     * has not already reported. Every path that can end a playback goes through here.
     */
    private void fireDone(long id) {
        if (id != generation || doneFired) return;
        doneFired = true;
        Done done = playbackDone;
        playbackDone = null;
        if (done != null) done.onDone();
    }

    public boolean isPlaying() {
        try {
            return (player != null && player.isPlaying()) || (engineReady && engine != null && engine.isSpeaking());
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** True while a playback is armed and has not reported yet — i.e. "Zenitsu is speaking". */
    public boolean isBusy() {
        return !doneFired;
    }

    /**
     * Stops the current playback and reports it as finished.
     *
     * The callback fires here too: a playback the owner interrupted still has to release
     * the call screen's "speaking" state, or the mic stays dead after a hang-up or a
     * manual stop.
     */
    public void stop() {
        cancelCurrent(true);
    }

    /**
     * Cancels any current playback.
     *
     * @param fire when true the pending callback runs (an explicit stop is a terminal
     *             event); when false it is dropped because a new playback is replacing it.
     */
    private void cancelCurrent(boolean fire) {
        long id = generation;
        releasePlayer(player);
        player = null;
        if (engine != null) {
            try {
                engine.stop();
            } catch (RuntimeException ignored) {
                // Nothing playing.
            }
        }
        pendingSpeech = null;
        if (fire) {
            fireDone(id);
        } else {
            // Superseded: forget the old callback so a late listener cannot fire it.
            doneFired = true;
            playbackDone = null;
        }
    }

    private void releasePlayer(MediaPlayer which) {
        if (which == null) return;
        try {
            if (which.isPlaying()) which.stop();
        } catch (RuntimeException ignored) {
            // Already stopped.
        }
        try {
            which.release();
        } catch (RuntimeException ignored) {
            // Already released.
        }
    }

    /** Stops everything without notifying: the screen is going away and nobody is left to tell. */
    public void release() {
        cancelCurrent(false);
        if (engine != null) {
            try {
                engine.shutdown();
            } catch (RuntimeException ignored) {
                // Already shut down.
            }
            engine = null;
        }
        engineReady = false;
        if (lastFile != null && lastFile.exists()) {
            //noinspection ResultOfMethodCallIgnored
            lastFile.delete();
            lastFile = null;
        }
    }
}
