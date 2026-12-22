package com.nextvo.zenitsu.util;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Non-secret UI preferences: whether the user chose to speak replies aloud, and whether
 * incoming-call polling is enabled. Tokens live only in TokenStore, never here.
 */
public final class Prefs {
    private static final String FILE = "zenitsu_prefs";
    private static final String KEY_SPEAK_REPLIES = "speak_replies";
    private static final String KEY_SPEAK_CHAT = "speak_chat";
    private static final String KEY_POLL_RINGING = "poll_ringing";
    private static final String KEY_PLAY_BRIEFING_AUDIO = "play_briefing_audio";
    private static final String KEY_UPDATE_OFFERED = "update_offered_version";

    private Prefs() {}

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    public static boolean speakReplies(Context context) {
        return prefs(context).getBoolean(KEY_SPEAK_REPLIES, true);
    }

    public static void setSpeakReplies(Context context, boolean value) {
        prefs(context).edit().putBoolean(KEY_SPEAK_REPLIES, value).apply();
    }

    public static boolean speakChat(Context context) {
        return prefs(context).getBoolean(KEY_SPEAK_CHAT, false);
    }

    public static void setSpeakChat(Context context, boolean value) {
        prefs(context).edit().putBoolean(KEY_SPEAK_CHAT, value).apply();
    }

    /** True while the app should look for a ringing call on the server. Default on. */
    public static boolean pollRinging(Context context) {
        return prefs(context).getBoolean(KEY_POLL_RINGING, true);
    }

    public static void setPollRinging(Context context, boolean value) {
        prefs(context).edit().putBoolean(KEY_POLL_RINGING, value).apply();
    }

    /**
     * The newest version this phone has already been told about. An update prompt is
     * shown once per release, not once per launch.
     */
    public static String updateOfferedVersion(Context context) {
        return prefs(context).getString(KEY_UPDATE_OFFERED, "");
    }

    public static void setUpdateOfferedVersion(Context context, String version) {
        prefs(context).edit().putString(KEY_UPDATE_OFFERED, version == null ? "" : version).apply();
    }

    public static boolean playBriefingAudio(Context context) {
        return prefs(context).getBoolean(KEY_PLAY_BRIEFING_AUDIO, false);
    }

    public static void setPlayBriefingAudio(Context context, boolean value) {
        prefs(context).edit().putBoolean(KEY_PLAY_BRIEFING_AUDIO, value).apply();
    }
}
