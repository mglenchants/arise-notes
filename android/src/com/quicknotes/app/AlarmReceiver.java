package com.quicknotes.app;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/**
 * Receives exact AlarmManager broadcasts even when Arise Notes is completely closed,
 * starting AlarmService for 1-minute alarm playback (with deduplication and fallback).
 */
public class AlarmReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) return;

        String noteId = intent.getStringExtra(AlarmScheduler.EXTRA_NOTE_ID);
        String title = intent.getStringExtra(AlarmScheduler.EXTRA_TITLE);
        String body = intent.getStringExtra(AlarmScheduler.EXTRA_BODY);

        // Skip duplicate trigger if AlarmService is already ringing or just fired this note
        if (AlarmService.wasRecentlyStartedFor(noteId)) {
            return;
        }

        Intent serviceIntent = new Intent(context, AlarmService.class);
        serviceIntent.setAction(AlarmService.ACTION_START_ALARM);
        serviceIntent.putExtra(AlarmScheduler.EXTRA_NOTE_ID, noteId);
        serviceIntent.putExtra(AlarmScheduler.EXTRA_TITLE, title);
        serviceIntent.putExtra(AlarmScheduler.EXTRA_BODY, body);

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(serviceIntent);
            } else {
                context.startService(serviceIntent);
            }
        } catch (Throwable fgsBlocked) {
            postFallbackNotification(context, noteId, title, body);
        }
    }

    private void postFallbackNotification(Context ctx, String noteId, String title, String body) {
        try {
            AlarmStore.ensureNotificationChannel(ctx);
            NotificationManager manager = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (manager == null) return;

            Intent openIntent = new Intent(ctx, MainActivity.class);
            openIntent.putExtra(AlarmScheduler.EXTRA_NOTE_ID, noteId);
            openIntent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);

            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                flags |= PendingIntent.FLAG_IMMUTABLE;
            }
            int notifId = AlarmScheduler.requestCodeForNote(noteId);
            PendingIntent openPi = PendingIntent.getActivity(ctx, notifId, openIntent, flags);

            String displayTitle = (title != null && !title.trim().isEmpty())
                    ? title.trim()
                    : "Arise Notes Reminder";
            String displayBody = (body != null && !body.trim().isEmpty())
                    ? body.trim()
                    : "Your scheduled reminder is due now.";

            Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new Notification.Builder(ctx, AlarmStore.CHANNEL_ID)
                    : new Notification.Builder(ctx);

            Notification notification = builder
                    .setSmallIcon(R.drawable.ic_notification)
                    .setContentTitle(displayTitle)
                    .setContentText(displayBody)
                    .setStyle(new Notification.BigTextStyle().bigText(displayBody))
                    .setAutoCancel(true)
                    .setContentIntent(openPi)
                    .build();

            manager.notify(notifId, notification);
        } catch (Throwable ignored) {}
    }
}
