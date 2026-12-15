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
 * A failed playback is never surfaced as a failed answer — the written reply is already
 * on screen. Everything here runs on the main thread; files are written to the app's
 * private cache directory.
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
    private Done pendingDone = null;
    private File lastFile;

    /** Plays the reply's own audio if present; otherwise speaks the text with the device engine. */
    public void speak(Context context, String text, byte[] audio, String contentType) {
        stop();
        if (audio != null && audio.length > 0) {
            if (playBytes(context, audio, contentType)) return;
        }
        speakWithEngine(context, text);
    }

    private boolean playBytes(Context context, byte[] audio, String contentType) {
        try {
            File dir = new File(context.getCacheDir(), "tts");
            if (!dir.exists()) dir.mkdirs();
            File file = new File(dir, "reply." + (contentType != null && contentType.contains("wav") ? "wav" : "mp3"));
            try (FileOutputStream out = new FileOutputStream(file)) {
                out.write(audio);
            }
            lastFile = file;
            player = new MediaPlayer();
            player.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build());
            player.setDataSource(file.getAbsolutePath());
            player.setOnCompletionListener(mp -> stopPlayer());
            player.setOnErrorListener((mp, what, extra) -> {
                stopPlayer();
                return true;
            });
            player.prepare();
            player.start();
            return true;
        } catch (Exception e) {
            stopPlayer();
            return false;
        }
    }

    private void speakWithEngine(Context context, String text) {
        if (text == null || text.trim().isEmpty() || engineFailed) return;
        if (engine == null) {
            try {
                engine = new TextToSpeech(context.getApplicationContext(), status -> {
                    if (status == TextToSpeech.SUCCESS && engine != null) {
                        engineReady = true;
                        engine.setLanguage(Locale.ENGLISH);
                        engine.setSpeechRate(0.98f);
                        engine.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                            @Override
                            public void onStart(String utteranceId) {}

                            @Override
                            public void onDone(String utteranceId) {
                                Async.main(() -> runDone());
                            }

                            @Override
                            public void onError(String utteranceId) {
                                Async.main(() -> runDone());
                            }
                        });
                        if (pendingSpeech != null) {
                            String toSay = pendingSpeech;
                            pendingSpeech = null;
                            engine.speak(toSay, TextToSpeech.QUEUE_FLUSH, null, UTTERANCE_ID);
                        }
                    } else {
                        engineFailed = true;
                        pendingSpeech = null;
                        runDone();
                    }
                });
            } catch (RuntimeException e) {
                engineFailed = true;
                runDone();
            }
            return;
        }
        if (engineReady) {
            engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, UTTERANCE_ID);
        } else {
            pendingSpeech = text;
        }
    }

    private void runDone() {
        Done done = pendingDone;
        pendingDone = null;
        if (done != null) done.onDone();
    }

    public void setOnDone(Done done) {
        this.pendingDone = done;
    }

    public boolean isPlaying() {
        try {
            return (player != null && player.isPlaying()) || (engineReady && engine != null && engine.isSpeaking());
        } catch (RuntimeException e) {
            return false;
        }
    }

    private void stopPlayer() {
        if (player != null) {
            try {
                if (player.isPlaying()) player.stop();
            } catch (RuntimeException ignored) {
                // Already stopped.
            }
            try {
                player.release();
            } catch (RuntimeException ignored) {
                // Already released.
            }
            player = null;
        }
    }

    public void stop() {
        stopPlayer();
        if (engine != null) {
            try {
                engine.stop();
            } catch (RuntimeException ignored) {
                // Nothing playing.
            }
        }
        pendingSpeech = null;
    }

    public void release() {
        stop();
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
