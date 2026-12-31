package com.quicknotes.app;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.MediaMetadataRetriever;
import android.media.MediaPlayer;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Shared persistent storage for native background alarms, ringtone settings,
 * and lock-screen "Mark Done" completions so background services and MainActivity stay in sync.
 */
public final class AlarmStore {

    public static final String CHANNEL_ID = "arise_notes_alarms_v2";
    public static final String PREFS_NAME = "arise_notes_prefs";
    public static final String CUSTOM_RINGTONE_FILENAME = "custom_ringtone.audio";

    private static final String PREF_CUSTOM_RINGTONE_NAME = "custom_ringtone_name";
    private static final String PREF_CUSTOM_DURATION_MS = "custom_ringtone_duration_ms";
    private static final String PREF_CUSTOM_CLIP_START_MS = "custom_ringtone_clip_start_ms";
    private static final String PREF_CUSTOM_CLIP_END_MS = "custom_ringtone_clip_end_ms";
    private static final String PREF_RINGTONE_MODE = "ringtone_mode";
    private static final String PREF_RINGTONE_PRESET_ID = "ringtone_preset_id";
    private static final String PREF_SCHEDULED_REMINDERS = "scheduled_reminders_json";
    private static final String PREF_COMPLETED_IDS = "completed_reminder_ids_json";
    private static final String PREF_FIRED_IDS = "fired_reminder_ids_json";
    private static final String PREF_WIDGET_NOTES = "widget_notes_json";
    private static final String PREF_WIDGET_CONFIG = "widget_config_json";

    public static final class ReminderRecord {
        public final String id;
        public final String title;
        public final String body;
        public final long reminderAt;

        public ReminderRecord(String id, String title, String body, long reminderAt) {
            this.id = id;
            this.title = title;
            this.body = body;
            this.reminderAt = reminderAt;
        }
    }

    private AlarmStore() {}

    public static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public static File getCustomRingtoneFile(Context ctx) {
        return new File(ctx.getApplicationContext().getFilesDir(), CUSTOM_RINGTONE_FILENAME);
    }

    public static void ensureNotificationChannel(Context ctx) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                NotificationChannel channel = new NotificationChannel(
                        CHANNEL_ID,
                        "Arise Notes Alarms",
                        NotificationManager.IMPORTANCE_HIGH
                );
                channel.setDescription("Scheduled reminder notifications and 1-minute alarms");
                channel.enableVibration(true);
                // AlarmService plays the user's chosen built-in or custom trimmed ringtone directly
                // so the channel itself stays silent to avoid overlapping default notification beeps.
                channel.setSound(null, null);

                NotificationManager manager = ctx.getSystemService(NotificationManager.class);
                if (manager != null) {
                    manager.createNotificationChannel(channel);
                }
            }
        } catch (Throwable ignored) {}
    }

    public static boolean isHeadsetOrEarbudsConnected(Context ctx) {
        try {
            AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return false;
            AudioDeviceInfo[] outputs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS);
            if (outputs == null) return false;

            for (AudioDeviceInfo device : outputs) {
                int type = device.getType();
                if (type == AudioDeviceInfo.TYPE_WIRED_HEADSET
                        || type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES
                        || type == AudioDeviceInfo.TYPE_USB_HEADSET
                        || type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                        || type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                        || type == AudioDeviceInfo.TYPE_HEARING_AID
                        || type == 26 /* TYPE_BLE_HEADSET */
                        || type == 27 /* TYPE_BLE_SPEAKER */) {
                    return true;
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    public static int probeAudioDurationMs(File audioFile) {
        if (audioFile == null || !audioFile.exists() || audioFile.length() <= 0) {
            return 0;
        }
        MediaMetadataRetriever retriever = null;
        try {
            retriever = new MediaMetadataRetriever();
            retriever.setDataSource(audioFile.getAbsolutePath());
            String durStr = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            if (durStr != null) {
                int parsed = Integer.parseInt(durStr.trim());
                if (parsed > 0) return parsed;
            }
        } catch (Throwable ignored) {
        } finally {
            if (retriever != null) {
                try {
                    retriever.release();
                } catch (Throwable ignored) {}
            }
        }

        MediaPlayer mp = null;
        try {
            mp = new MediaPlayer();
            mp.setDataSource(audioFile.getAbsolutePath());
            mp.prepare();
            return Math.max(0, mp.getDuration());
        } catch (Throwable ignored) {
            return 0;
        } finally {
            if (mp != null) {
                try {
                    mp.release();
                } catch (Throwable ignored) {}
            }
        }
    }

    public static void saveRingtoneConfig(Context ctx, String mode, String presetId) {
        try {
            String safeMode = "custom".equals(mode) ? "custom" : "preset";
            String safePreset = (presetId != null && !presetId.isEmpty()) ? presetId : "system-arise";
            prefs(ctx).edit()
                    .putString(PREF_RINGTONE_MODE, safeMode)
                    .putString(PREF_RINGTONE_PRESET_ID, safePreset)
                    .apply();
        } catch (Throwable ignored) {}
    }

    public static String getRingtoneMode(Context ctx) {
        try {
            return prefs(ctx).getString(PREF_RINGTONE_MODE, "preset");
        } catch (Throwable ignored) {
            return "preset";
        }
    }

    public static String getRingtonePresetId(Context ctx) {
        try {
            return prefs(ctx).getString(PREF_RINGTONE_PRESET_ID, "system-arise");
        } catch (Throwable ignored) {
            return "system-arise";
        }
    }

    public static void saveCustomRingtoneMeta(Context ctx, String name, int durationMs, int startMs, int endMs) {
        try {
            prefs(ctx).edit()
                    .putString(PREF_CUSTOM_RINGTONE_NAME, name != null ? name : "Custom Audio")
                    .putInt(PREF_CUSTOM_DURATION_MS, Math.max(0, durationMs))
                    .putInt(PREF_CUSTOM_CLIP_START_MS, Math.max(0, startMs))
                    .putInt(PREF_CUSTOM_CLIP_END_MS, Math.max(0, endMs))
                    .putString(PREF_RINGTONE_MODE, "custom")
                    .apply();
        } catch (Throwable ignored) {}
    }

    public static void saveCustomClipRange(Context ctx, int startMs, int endMs) {
        try {
            prefs(ctx).edit()
                    .putInt(PREF_CUSTOM_CLIP_START_MS, Math.max(0, startMs))
                    .putInt(PREF_CUSTOM_CLIP_END_MS, Math.max(0, endMs))
                    .apply();
        } catch (Throwable ignored) {}
    }

    public static int getCustomClipStartMs(Context ctx) {
        try {
            return Math.max(0, prefs(ctx).getInt(PREF_CUSTOM_CLIP_START_MS, 0));
        } catch (Throwable ignored) {
            return 0;
        }
    }

    public static int getCustomClipEndMs(Context ctx) {
        try {
            int dur = prefs(ctx).getInt(PREF_CUSTOM_DURATION_MS, 0);
            int end = prefs(ctx).getInt(PREF_CUSTOM_CLIP_END_MS, dur);
            return end > 0 ? end : dur;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    public static String getCustomRingtoneName(Context ctx) {
        try {
            File f = getCustomRingtoneFile(ctx);
            if (!f.exists() || f.length() <= 0) return "";
            return prefs(ctx).getString(PREF_CUSTOM_RINGTONE_NAME, "Custom Audio");
        } catch (Throwable ignored) {
            return "";
        }
    }

    public static String getCustomRingtoneInfoJson(Context ctx) {
        try {
            JSONObject json = new JSONObject();
            File f = getCustomRingtoneFile(ctx);
            if (!f.exists() || f.length() <= 0) {
                json.put("name", "");
                json.put("durationMs", 0);
                json.put("startMs", 0);
                json.put("endMs", 0);
                return json.toString();
            }

            SharedPreferences p = prefs(ctx);
            String name = p.getString(PREF_CUSTOM_RINGTONE_NAME, "Custom Audio");
            int durationMs = p.getInt(PREF_CUSTOM_DURATION_MS, 0);
            if (durationMs <= 0) {
                durationMs = probeAudioDurationMs(f);
                if (durationMs > 0) {
                    p.edit().putInt(PREF_CUSTOM_DURATION_MS, durationMs).apply();
                }
            }
            int startMs = p.getInt(PREF_CUSTOM_CLIP_START_MS, 0);
            int endMs = p.getInt(PREF_CUSTOM_CLIP_END_MS, durationMs);
            if (endMs <= 0 || (durationMs > 0 && endMs > durationMs)) endMs = durationMs;
            if (startMs < 0 || (endMs > 0 && startMs >= endMs)) startMs = 0;

            json.put("name", name);
            json.put("durationMs", durationMs);
            json.put("startMs", startMs);
            json.put("endMs", endMs);
            return json.toString();
        } catch (Throwable ignored) {
            return "{}";
        }
    }

    public static void clearCustomRingtone(Context ctx) {
        try {
            File f = getCustomRingtoneFile(ctx);
            if (f.exists()) f.delete();
            prefs(ctx).edit()
                    .remove(PREF_CUSTOM_RINGTONE_NAME)
                    .remove(PREF_CUSTOM_DURATION_MS)
                    .remove(PREF_CUSTOM_CLIP_START_MS)
                    .remove(PREF_CUSTOM_CLIP_END_MS)
                    .putString(PREF_RINGTONE_MODE, "preset")
                    .apply();
        } catch (Throwable ignored) {}
    }

    public static List<ReminderRecord> loadScheduledReminders(Context ctx) {
        List<ReminderRecord> list = new ArrayList<>();
        try {
            String raw = prefs(ctx).getString(PREF_SCHEDULED_REMINDERS, "[]");
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String id = o.optString("id", "");
                long reminderAt = o.optLong("reminderAt", 0L);
                if (!id.isEmpty() && reminderAt > 0L) {
                    list.add(new ReminderRecord(
                            id,
                            o.optString("title", ""),
                            o.optString("body", ""),
                            reminderAt
                    ));
                }
            }
        } catch (Throwable ignored) {}
        return list;
    }

    public static void saveScheduledReminders(Context ctx, List<ReminderRecord> records) {
        try {
            JSONArray arr = new JSONArray();
            for (ReminderRecord r : records) {
                JSONObject o = new JSONObject();
                o.put("id", r.id);
                o.put("title", r.title != null ? r.title : "");
                o.put("body", r.body != null ? r.body : "");
                o.put("reminderAt", r.reminderAt);
                arr.put(o);
            }
            prefs(ctx).edit().putString(PREF_SCHEDULED_REMINDERS, arr.toString()).apply();
        } catch (Throwable ignored) {}
    }

    public static void removeScheduledReminder(Context ctx, String noteId) {
        if (noteId == null || noteId.isEmpty()) return;
        List<ReminderRecord> current = loadScheduledReminders(ctx);
        List<ReminderRecord> kept = new ArrayList<>();
        for (ReminderRecord r : current) {
            if (!noteId.equals(r.id)) {
                kept.add(r);
            }
        }
        saveScheduledReminders(ctx, kept);
    }

    public static void addCompletedNoteId(Context ctx, String noteId) {
        if (noteId == null || noteId.isEmpty()) return;
        try {
            Set<String> ids = new HashSet<>();
            JSONArray arr = new JSONArray(prefs(ctx).getString(PREF_COMPLETED_IDS, "[]"));
            for (int i = 0; i < arr.length(); i++) {
                String v = arr.optString(i, "");
                if (!v.isEmpty()) ids.add(v);
            }
            ids.add(noteId);
            JSONArray out = new JSONArray();
            for (String v : ids) out.put(v);
            prefs(ctx).edit().putString(PREF_COMPLETED_IDS, out.toString()).apply();
        } catch (Throwable ignored) {}
    }

    public static String consumeCompletedNoteIdsJson(Context ctx) {
        try {
            SharedPreferences p = prefs(ctx);
            String raw = p.getString(PREF_COMPLETED_IDS, "[]");
            p.edit().remove(PREF_COMPLETED_IDS).apply();
            return raw;
        } catch (Throwable ignored) {
            return "[]";
        }
    }

    public static void addFiredNoteId(Context ctx, String noteId) {
        if (noteId == null || noteId.isEmpty()) return;
        try {
            Set<String> ids = new HashSet<>();
            JSONArray arr = new JSONArray(prefs(ctx).getString(PREF_FIRED_IDS, "[]"));
            for (int i = 0; i < arr.length(); i++) {
                String v = arr.optString(i, "");
                if (!v.isEmpty()) ids.add(v);
            }
            ids.add(noteId);
            JSONArray out = new JSONArray();
            for (String v : ids) out.put(v);
            prefs(ctx).edit().putString(PREF_FIRED_IDS, out.toString()).apply();
        } catch (Throwable ignored) {}
    }

    public static String consumeFiredNoteIdsJson(Context ctx) {
        try {
            SharedPreferences p = prefs(ctx);
            String raw = p.getString(PREF_FIRED_IDS, "[]");
            p.edit().remove(PREF_FIRED_IDS).apply();
            return raw;
        } catch (Throwable ignored) {
            return "[]";
        }
    }

    public static void saveWidgetNotesJson(Context ctx, String notesJson) {
        try {
            prefs(ctx).edit().putString(PREF_WIDGET_NOTES, notesJson != null ? notesJson : "[]").apply();
        } catch (Throwable ignored) {}
    }

    public static String loadWidgetNotesJson(Context ctx) {
        try {
            return prefs(ctx).getString(PREF_WIDGET_NOTES, "[]");
        } catch (Throwable ignored) {
            return "[]";
        }
    }

    public static void saveWidgetConfigJson(Context ctx, String configJson) {
        try {
            prefs(ctx).edit().putString(PREF_WIDGET_CONFIG, configJson != null ? configJson : "{}").apply();
        } catch (Throwable ignored) {}
    }

    public static String loadWidgetConfigJson(Context ctx) {
        try {
            return prefs(ctx).getString(PREF_WIDGET_CONFIG, "{}");
        } catch (Throwable ignored) {
            return "{}";
        }
    }
}
