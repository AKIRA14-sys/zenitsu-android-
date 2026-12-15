package com.nextvo.zenitsu.util;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;

import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;

import com.nextvo.zenitsu.R;
import com.nextvo.zenitsu.ui.CallActivity;

/**
 * Notification channels and posts.
 *
 * Three channels, each for a different kind of interruption so the owner can silence one
 * without silencing the others:
 *   - {@code zenitsu_calls}  incoming calls (high importance, full-screen intent)
 *   - {@code zenitsu_briefing} morning/evening briefing ready
 *   - {@code zenitsu_general} anything else
 *
 * The full-screen intent is the OS's choice: on some devices and OEM skins it opens the
 * call screen over the lock screen, on others it shows a heads-up notification the owner
 * taps. The app never claims it will always take over the screen.
 */
public final class Notifier {
    public static final String CHANNEL_CALLS = "zenitsu_calls";
    public static final String CHANNEL_BRIEFING = "zenitsu_briefing";
    public static final String CHANNEL_GENERAL = "zenitsu_general";

    public static final int NOTIFICATION_CALL = 4201;
    public static final int NOTIFICATION_GENERAL = 4202;
    public static final int NOTIFICATION_BRIEFING = 4203;

    private Notifier() {}

    public static void ensureChannels(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null) return;

        NotificationChannel calls = new NotificationChannel(
                CHANNEL_CALLS,
                "Incoming calls",
                NotificationManager.IMPORTANCE_HIGH);
        calls.setDescription("Zenitsu calling — a briefing or an event that needs your attention.");
        calls.enableVibration(true);
        calls.setLockscreenVisibility(Notification.VISIBILITY_PRIVATE);
        manager.createNotificationChannel(calls);

        NotificationChannel briefing = new NotificationChannel(
                CHANNEL_BRIEFING,
                "Briefings",
                NotificationManager.IMPORTANCE_DEFAULT);
        briefing.setDescription("Morning and evening briefing notifications.");
        manager.createNotificationChannel(briefing);

        NotificationChannel general = new NotificationChannel(
                CHANNEL_GENERAL,
                "General",
                NotificationManager.IMPORTANCE_DEFAULT);
        general.setDescription("Other Zenitsu messages.");
        manager.createNotificationChannel(general);
    }

    public static boolean canNotify(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                    == PackageManager.PERMISSION_GRANTED;
        }
        return NotificationManagerCompat.from(context).areNotificationsEnabled();
    }

    /** Posts the incoming-call notification, with a full-screen intent to the call screen. */
    public static void showIncomingCall(Context context, String callId, String reason, String expiresAt) {
        if (!canNotify(context)) return;
        ensureChannels(context);

        Intent open = CallActivity.incomingIntent(context, callId);
        PendingIntent fullScreen = PendingIntent.getActivity(
                context,
                callId.hashCode(),
                open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Intent decline = new Intent(context, CallActivity.class)
                .setAction(CallActivity.ACTION_DECLINE)
                .putExtra(CallActivity.EXTRA_CALL_ID, callId);
        PendingIntent declinePending = PendingIntent.getActivity(
                context,
                callId.hashCode() + 1,
                decline,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        String title = reason == null || reason.trim().isEmpty() ? "Zenitsu is calling" : reason;
        Notification notification = new NotificationCompat.Builder(context, CHANNEL_CALLS)
                .setSmallIcon(R.drawable.ic_stat_zenitsu)
                .setContentTitle(title)
                .setContentText("Tap to answer, or dismiss to decline.")
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setOngoing(true)
                .setAutoCancel(false)
                .setFullScreenIntent(fullScreen, true)
                .setContentIntent(fullScreen)
                .addAction(0, "Decline", declinePending)
                .build();

        try {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_CALL, notification);
        } catch (SecurityException ignored) {
            // POST_NOTIFICATIONS not granted; the in-app poll still finds the call while open.
        }
    }

    public static void cancelIncomingCall(Context context) {
        NotificationManagerCompat.from(context).cancel(NOTIFICATION_CALL);
    }

    public static void showBriefing(Context context, String title, String text) {
        if (!canNotify(context)) return;
        ensureChannels(context);
        Intent open = new Intent(context, com.nextvo.zenitsu.ui.MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra("open_tab", "home");
        PendingIntent contentIntent = PendingIntent.getActivity(
                context,
                NOTIFICATION_BRIEFING,
                open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification notification = new NotificationCompat.Builder(context, CHANNEL_BRIEFING)
                .setSmallIcon(R.drawable.ic_stat_zenitsu)
                .setContentTitle(title == null ? "Briefing ready" : title)
                .setContentText(text == null ? "Open Zenitsu to read it." : text)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(text == null ? "" : text))
                .setAutoCancel(true)
                .setContentIntent(contentIntent)
                .build();
        try {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_BRIEFING, notification);
        } catch (SecurityException ignored) {
            // Not permitted; the briefing is still on the Home screen.
        }
    }
}
