package com.quicknotes.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Re-schedules all pending reminders automatically after phone reboot,
 * clock/timezone change, or app update.
 */
public class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null) return;
        try {
            AlarmScheduler.rescheduleAllSaved(context);
        } catch (Throwable ignored) {}
    }
}
