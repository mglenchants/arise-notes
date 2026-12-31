package com.quicknotes.app;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Schedules exact Android AlarmManager alarms so reminders fire reliably
 * even when the app is completely closed, swiped away, or the screen is locked.
 */
public final class AlarmScheduler {

    public static final String ACTION_FIRE_REMINDER = "com.quicknotes.app.ACTION_FIRE_REMINDER";
    public static final String EXTRA_NOTE_ID = "extra_note_id";
    public static final String EXTRA_TITLE = "extra_title";
    public static final String EXTRA_BODY = "extra_body";
    public static final String EXTRA_REMINDER_AT = "extra_reminder_at";

    private AlarmScheduler() {}

    public static int requestCodeForNote(String noteId) {
        return noteId != null ? (noteId.hashCode() & 0x7fffffff) : 1000;
    }

    private static PendingIntent buildAlarmPendingIntent(
            Context ctx,
            String noteId,
            String title,
            String body,
            long reminderAt
    ) {
        Intent intent = new Intent(ctx.getApplicationContext(), AlarmReceiver.class);
        intent.setAction(ACTION_FIRE_REMINDER);
        intent.putExtra(EXTRA_NOTE_ID, noteId);
        intent.putExtra(EXTRA_TITLE, title != null ? title : "");
        intent.putExtra(EXTRA_BODY, body != null ? body : "");
        intent.putExtra(EXTRA_REMINDER_AT, reminderAt);

        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        return PendingIntent.getBroadcast(
                ctx.getApplicationContext(),
                requestCodeForNote(noteId),
                intent,
                flags
        );
    }

    public static void scheduleOne(Context ctx, AlarmStore.ReminderRecord record) {
        if (record == null || record.id == null || record.id.isEmpty()) return;
        long now = System.currentTimeMillis();
        if (record.reminderAt <= now - 1500L) return; // Already passed

        // Allow a newly scheduled or rescheduled note to fire cleanly
        AlarmService.clearFiredHistory(record.id);

        long triggerAt = Math.max(now + 500L, record.reminderAt);
        try {
            AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;

            PendingIntent alarmPi = buildAlarmPendingIntent(
                    ctx, record.id, record.title, record.body, record.reminderAt
            );

            boolean canExact = true;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                try {
                    canExact = am.canScheduleExactAlarms();
                } catch (Throwable ignored) {
                    canExact = false;
                }
            }

            if (canExact) {
                // setAlarmClock wakes out of Deep Doze on the exact second and grants FGS exemption
                Intent showIntent = new Intent(ctx.getApplicationContext(), MainActivity.class);
                showIntent.putExtra(EXTRA_NOTE_ID, record.id);
                int showFlags = PendingIntent.FLAG_UPDATE_CURRENT;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    showFlags |= PendingIntent.FLAG_IMMUTABLE;
                }
                PendingIntent showPi = PendingIntent.getActivity(
                        ctx.getApplicationContext(),
                        requestCodeForNote(record.id),
                        showIntent,
                        showFlags
                );
                AlarmManager.AlarmClockInfo info = new AlarmManager.AlarmClockInfo(triggerAt, showPi);
                am.setAlarmClock(info, alarmPi);
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, alarmPi);
            } else {
                am.set(AlarmManager.RTC_WAKEUP, triggerAt, alarmPi);
            }
        } catch (Throwable ignored) {
            // Safe fallback if an OEM restricts setAlarmClock
            try {
                AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
                if (am != null) {
                    PendingIntent alarmPi = buildAlarmPendingIntent(
                            ctx, record.id, record.title, record.body, record.reminderAt
                    );
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, alarmPi);
                    } else {
                        am.set(AlarmManager.RTC_WAKEUP, triggerAt, alarmPi);
                    }
                }
            } catch (Throwable ignored2) {}
        }
    }

    public static void cancelOne(Context ctx, String noteId) {
        if (noteId == null || noteId.isEmpty()) return;
        try {
            AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            PendingIntent pi = buildAlarmPendingIntent(ctx, noteId, "", "", 0L);
            am.cancel(pi);
            pi.cancel();
        } catch (Throwable ignored) {}
    }

    /**
     * Sync full list of upcoming reminders from the WebView JSON array:
     * cancels removed/completed alarms and schedules all active future alarms.
     */
    public static void syncFromJson(Context ctx, String remindersJson) {
        List<AlarmStore.ReminderRecord> previous = AlarmStore.loadScheduledReminders(ctx);
        List<AlarmStore.ReminderRecord> next = new ArrayList<>();
        Set<String> nextIds = new HashSet<>();

        long now = System.currentTimeMillis();
        try {
            JSONArray arr = new JSONArray(remindersJson != null ? remindersJson : "[]");
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String id = o.optString("id", "");
                long reminderAt = o.optLong("reminderAt", 0L);
                if (!id.isEmpty() && reminderAt > now - 1500L) {
                    AlarmStore.ReminderRecord rec = new AlarmStore.ReminderRecord(
                            id,
                            o.optString("title", ""),
                            o.optString("body", ""),
                            reminderAt
                    );
                    next.add(rec);
                    nextIds.add(id);
                }
            }
        } catch (Throwable ignored) {}

        // Cancel any previously scheduled alarms that were deleted or marked done
        for (AlarmStore.ReminderRecord old : previous) {
            if (!nextIds.contains(old.id)) {
                cancelOne(ctx, old.id);
            }
        }

        AlarmStore.saveScheduledReminders(ctx, next);
        for (AlarmStore.ReminderRecord rec : next) {
            scheduleOne(ctx, rec);
        }
    }

    /**
     * Re-schedule all saved future reminders (called after device reboot or time change).
     */
    public static void rescheduleAllSaved(Context ctx) {
        List<AlarmStore.ReminderRecord> saved = AlarmStore.loadScheduledReminders(ctx);
        List<AlarmStore.ReminderRecord> stillFuture = new ArrayList<>();
        long now = System.currentTimeMillis();
        for (AlarmStore.ReminderRecord rec : saved) {
            if (rec.reminderAt > now - 1500L) {
                stillFuture.add(rec);
                scheduleOne(ctx, rec);
            }
        }
        AlarmStore.saveScheduledReminders(ctx, stillFuture);
    }
}
