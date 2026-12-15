package com.nextvo.zenitsu.util;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;

import java.util.ArrayList;

/**
 * Speech-to-text on the device.
 *
 * Android's own recogniser turns the owner's speech into text; only that text is sent to
 * the backend, stored with origin {@code device}. There is no server-side transcription.
 * The recogniser runs only while the owner holds the mic button down (or taps to start):
 * it never listens in the background, and it is cancelled the moment the call screen
 * closes. If no recogniser is available on the device, {@link #available(Context)} says
 * so and the call screen offers typed input instead.
 */
public final class Speech {
    public interface Callback {
        void onPartial(String text);
        void onFinal(String text);
        void onError(String message);
        /** The recogniser stopped listening without producing a final result. */
        void onEndedWithoutResult();
    }

    private SpeechRecognizer recognizer;
    private Callback callback;
    private boolean active = false;
    private String bestPartial = "";

    public static boolean available(Context context) {
        try {
            return SpeechRecognizer.isRecognitionAvailable(context);
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Starts listening. Must be called on the main thread. */
    public void start(Context context, Callback callback) {
        cancel();
        this.callback = callback;
        this.bestPartial = "";
        try {
            recognizer = SpeechRecognizer.createSpeechRecognizer(context.getApplicationContext());
        } catch (RuntimeException e) {
            this.callback = null;
            callback.onError("Speech recognition could not start on this device.");
            return;
        }
        recognizer.setRecognitionListener(new RecognitionListener() {
            @Override
            public void onReadyForSpeech(Bundle params) {
                active = true;
            }

            @Override
            public void onBeginningOfSpeech() {
                active = true;
            }

            @Override
            public void onRmsChanged(float rmsdB) {}

            @Override
            public void onBufferReceived(byte[] buffer) {}

            @Override
            public void onEndOfSpeech() {
                active = false;
            }

            @Override
            public void onError(int error) {
                active = false;
                if (Speech.this.callback == null) return;
                String message = errorMessage(error);
                if (error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT || error == SpeechRecognizer.ERROR_NO_MATCH) {
                    Speech.this.callback.onEndedWithoutResult();
                } else {
                    Speech.this.callback.onError(message);
                }
            }

            @Override
            public void onResults(Bundle results) {
                active = false;
                if (Speech.this.callback == null) return;
                ArrayList<String> matches = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                String text = matches != null && !matches.isEmpty() ? matches.get(0) : "";
                if (text == null) text = "";
                if (text.trim().isEmpty()) Speech.this.callback.onEndedWithoutResult();
                else Speech.this.callback.onFinal(text.trim());
            }

            @Override
            public void onPartialResults(Bundle partialResults) {
                if (Speech.this.callback == null) return;
                ArrayList<String> matches = partialResults.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                if (matches != null && !matches.isEmpty() && matches.get(0) != null) {
                    bestPartial = matches.get(0);
                    Speech.this.callback.onPartial(bestPartial);
                }
            }

            @Override
            public void onEvent(int eventType, Bundle params) {}
        });

        Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-NG");
        intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        intent.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
        try {
            recognizer.startListening(intent);
        } catch (RuntimeException e) {
            this.callback = null;
            destroy();
            callback.onError("Speech recognition is not available right now.");
        }
    }

    /** Stops listening, keeping whatever was heard so far as the result. */
    public String stopAndTakeBest() {
        String text = bestPartial == null ? "" : bestPartial.trim();
        if (recognizer != null) {
            try {
                recognizer.stopListening();
            } catch (RuntimeException ignored) {
                // Already stopped.
            }
        }
        return text;
    }

    public void cancel() {
        callback = null;
        active = false;
        if (recognizer != null) {
            try {
                recognizer.cancel();
            } catch (RuntimeException ignored) {
                // Nothing to cancel.
            }
            destroy();
        }
    }

    public boolean isActive() {
        return active;
    }

    private void destroy() {
        if (recognizer != null) {
            try {
                recognizer.destroy();
            } catch (RuntimeException ignored) {
                // Already destroyed.
            }
            recognizer = null;
        }
    }

    private static String errorMessage(int error) {
        switch (error) {
            case SpeechRecognizer.ERROR_AUDIO:
                return "The microphone could not be read.";
            case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS:
                return "Microphone permission is needed to speak.";
            case SpeechRecognizer.ERROR_NETWORK:
            case SpeechRecognizer.ERROR_NETWORK_TIMEOUT:
                return "Speech recognition needs a connection for this language.";
            case SpeechRecognizer.ERROR_SERVER:
                return "The speech service did not answer.";
            case SpeechRecognizer.ERROR_RECOGNIZER_BUSY:
                return "The recogniser is busy. Try again.";
            case SpeechRecognizer.ERROR_CLIENT:
                return "Speech recognition stopped.";
            default:
                return "Speech recognition failed. You can type instead.";
        }
    }
}
