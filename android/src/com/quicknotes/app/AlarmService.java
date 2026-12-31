package com.quicknotes.app;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.media.MediaPlayer;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

import java.io.File;

/**
 * Foreground alarm service that rings for 1 minute (60s) even when the app is closed
 * or the screen is locked. Deduplicates alarm triggers and waits for seek completion
 * before starting playback so trimmed audio starts smoothly with zero flicker/stutter.
 */
public class AlarmService extends Service {

    public static final String ACTION_START_ALARM = "com.quicknotes.app.ACTION_START_ALARM";
    public static final String ACTION_STOP_ALARM = "com.quicknotes.app.ACTION_STOP_ALARM";
    public static final String ACTION_MARK_DONE = "com.quicknotes.app.ACTION_MARK_DONE";

    private static final int FOREGROUND_NOTIF_ID = 7001;
    private static final int ALARM_DURATION_MS = 60000;
    private static final long DEDUP_WINDOW_MS = 90000L;

    // Live state inspected by MainActivity & AlarmReceiver to prevent duplicate triggers
    public static volatile String activeNoteId = null;
    public static volatile String activeTitle = null;
    public static volatile long activeEndsAt = 0L;

    private static volatile String lastFiredNoteId = null;
    private static volatile long lastFiredAtMs = 0L;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private MediaPlayer mediaPlayer = null;
    private AudioTrack audioTrack = null;
    private Thread toneThread = null;
    private volatile boolean toneRunning = false;
    private volatile long lastClipSeekMs = 0L;
    private Runnable stopAlarmRunnable = null;
    private Runnable clipLoopRunnable = null;
    private PowerManager.WakeLock wakeLock = null;

    public static boolean wasRecentlyStartedFor(String noteId) {
        if (noteId == null || noteId.isEmpty()) return false;
        long now = System.currentTimeMillis();
        if (noteId.equals(activeNoteId) && activeEndsAt > now) {
            return true;
        }
        return noteId.equals(lastFiredNoteId) && (now - lastFiredAtMs) < DEDUP_WINDOW_MS;
    }

    public static void clearFiredHistory(String noteId) {
        if (noteId != null && noteId.equals(lastFiredNoteId)) {
            lastFiredNoteId = null;
            lastFiredAtMs = 0L;
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : ACTION_START_ALARM;

        if (ACTION_STOP_ALARM.equals(action)) {
            stopAlarmAndFinish();
            return START_NOT_STICKY;
        }

        if (ACTION_MARK_DONE.equals(action)) {
            String doneId = intent.getStringExtra(AlarmScheduler.EXTRA_NOTE_ID);
            if (doneId == null || doneId.isEmpty()) {
                doneId = activeNoteId;
            }
            if (doneId != null && !doneId.isEmpty()) {
                AlarmScheduler.cancelOne(this, doneId);
                AlarmStore.removeScheduledReminder(this, doneId);
                AlarmStore.addCompletedNoteId(this, doneId);
                MainActivity.notifyNoteMarkedDoneFromBackground(doneId);
                AriseWidgetProvider.updateAllWidgets(this);
            }
            stopAlarmAndFinish();
            return START_NOT_STICKY;
        }

        // ACTION_START_ALARM: promote to foreground IMMEDIATELY to satisfy Android 14/15 FGS timing
        AlarmStore.ensureNotificationChannel(this);

        String noteId = intent != null ? intent.getStringExtra(AlarmScheduler.EXTRA_NOTE_ID) : "";
        String title = intent != null ? intent.getStringExtra(AlarmScheduler.EXTRA_TITLE) : "";
        String body = intent != null ? intent.getStringExtra(AlarmScheduler.EXTRA_BODY) : "";

        // Deduplicate: if this exact reminder is ALREADY ringing (e.g. AlarmReceiver + WebView both fired),
        // do NOT restart audio playback (prevents the 1st-line double-start flicker!).
        boolean alreadyRingingThisNote = noteId != null
                && !noteId.isEmpty()
                && noteId.equals(activeNoteId)
                && activeEndsAt > System.currentTimeMillis();

        String cleanTitle = (title != null && !title.trim().isEmpty())
                ? title.trim()
                : "Arise Notes Reminder";
        String cleanBody = (body != null && !body.trim().isEmpty())
                ? body.trim()
                : "Your scheduled reminder is due now.";

        Notification notification = buildAlarmNotification(noteId, cleanTitle, cleanBody);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                        FOREGROUND_NOTIF_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                );
            } else {
                startForeground(FOREGROUND_NOTIF_ID, notification);
            }
        } catch (Throwable ignored) {
            stopSelf();
            return START_NOT_STICKY;
        }

        if (alreadyRingingThisNote) {
            MainActivity.notifyAlarmStartedFromService(activeNoteId, activeTitle, activeEndsAt);
            return START_NOT_STICKY;
        }

        // Mark fired immediately so any racing trigger or later app open won't replay audio
        if (noteId != null && !noteId.isEmpty()) {
            lastFiredNoteId = noteId;
            lastFiredAtMs = System.currentTimeMillis();
            AlarmStore.removeScheduledReminder(this, noteId);
            AlarmStore.addFiredNoteId(this, noteId);
        }
        AriseWidgetProvider.updateAllWidgets(this);

        acquireBriefWakeLock();
        stopAudioOnly();

        activeNoteId = noteId;
        activeTitle = (title != null && !title.trim().isEmpty()) ? title.trim() : "Reminder Due";
        activeEndsAt = System.currentTimeMillis() + ALARM_DURATION_MS;

        startSelectedRingtoneForOneMinute();

        MainActivity.notifyAlarmStartedFromService(activeNoteId, activeTitle, activeEndsAt);

        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        stopAudioOnly();
        releaseWakeLock();
        activeNoteId = null;
        activeTitle = null;
        activeEndsAt = 0L;
        super.onDestroy();
    }

    private Notification buildAlarmNotification(String noteId, String title, String body) {
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            piFlags |= PendingIntent.FLAG_IMMUTABLE;
        }

        Intent openIntent = new Intent(this, MainActivity.class);
        openIntent.putExtra(AlarmScheduler.EXTRA_NOTE_ID, noteId);
        openIntent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent openPi = PendingIntent.getActivity(this, 10, openIntent, piFlags);

        Intent stopIntent = new Intent(this, AlarmService.class);
        stopIntent.setAction(ACTION_STOP_ALARM);
        PendingIntent stopPi = PendingIntent.getService(this, 11, stopIntent, piFlags);

        Intent doneIntent = new Intent(this, AlarmService.class);
        doneIntent.setAction(ACTION_MARK_DONE);
        doneIntent.putExtra(AlarmScheduler.EXTRA_NOTE_ID, noteId);
        PendingIntent donePi = PendingIntent.getService(this, 12, doneIntent, piFlags);

        Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, AlarmStore.CHANNEL_ID)
                : new Notification.Builder(this);

        builder.setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(new Notification.BigTextStyle().bigText(body))
                .setCategory(Notification.CATEGORY_ALARM)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOngoing(true)
                .setContentIntent(openPi)
                .addAction(new Notification.Action.Builder(0, "Stop Alarm", stopPi).build())
                .addAction(new Notification.Action.Builder(0, "Mark Done", donePi).build());

        return builder.build();
    }

    private AudioAttributes buildRoutedAudioAttributes() {
        boolean headsetConnected = AlarmStore.isHeadsetOrEarbudsConnected(this);
        int usage = headsetConnected ? AudioAttributes.USAGE_MEDIA : AudioAttributes.USAGE_ALARM;
        return new AudioAttributes.Builder()
                .setUsage(usage)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build();
    }

    private void startSelectedRingtoneForOneMinute() {
        String mode = AlarmStore.getRingtoneMode(this);
        boolean started = false;

        if ("custom".equals(mode)) {
            started = startCustomMediaPlayer();
        }
        if (!started) {
            startBuiltinAudioTrack(AlarmStore.getRingtonePresetId(this));
        }

        stopAlarmRunnable = this::stopAlarmAndFinish;
        mainHandler.postDelayed(stopAlarmRunnable, ALARM_DURATION_MS);
    }

    private void seekAccurately(MediaPlayer mp, int targetMs) {
        lastClipSeekMs = System.currentTimeMillis();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            mp.seekTo(targetMs, MediaPlayer.SEEK_CLOSEST);
        } else {
            mp.seekTo(targetMs);
        }
    }

    private boolean startCustomMediaPlayer() {
        File audioFile = AlarmStore.getCustomRingtoneFile(this);
        if (!audioFile.exists() || audioFile.length() <= 0) {
            return false;
        }

        try {
            final MediaPlayer mp = new MediaPlayer();
            mp.setAudioAttributes(buildRoutedAudioAttributes());
            mp.setDataSource(audioFile.getAbsolutePath());
            mp.prepare();

            int totalMs = Math.max(0, mp.getDuration());
            int safeStart = AlarmStore.getCustomClipStartMs(this);
            int safeEnd = AlarmStore.getCustomClipEndMs(this);

            if (totalMs > 0) {
                if (safeStart >= totalMs - 500) safeStart = 0;
                if (safeEnd <= safeStart + 500 || safeEnd > totalMs) safeEnd = totalMs;
            }

            final boolean isTrimmed = totalMs > 0 && (safeStart > 0 || safeEnd < totalMs - 250);
            final int loopStart = safeStart;
            final int loopEnd = safeEnd;

            mp.setLooping(!isTrimmed);
            if (isTrimmed) {
                mp.setOnCompletionListener(player -> {
                    try {
                        if (mediaPlayer == player) {
                            seekAccurately(player, loopStart);
                            player.start();
                        }
                    } catch (Throwable ignored) {}
                });
            }
            mp.setOnErrorListener((player, what, extra) -> {
                stopAudioOnly();
                startBuiltinAudioTrack(AlarmStore.getRingtonePresetId(AlarmService.this));
                return true;
            });

            mediaPlayer = mp;

            // Wait for accurate seek completion BEFORE calling start() so the beginning never flickers!
            if (loopStart > 0) {
                mp.setOnSeekCompleteListener(player -> {
                    player.setOnSeekCompleteListener(null);
                    try {
                        if (mediaPlayer == player && !player.isPlaying()) {
                            player.start();
                        }
                    } catch (Throwable ignored) {}
                });
                seekAccurately(mp, loopStart);
            } else {
                mp.start();
            }

            if (isTrimmed) {
                clipLoopRunnable = new Runnable() {
                    @Override
                    public void run() {
                        MediaPlayer current = mediaPlayer;
                        if (current == null) return;
                        try {
                            long now = System.currentTimeMillis();
                            if (current.isPlaying()
                                    && (now - lastClipSeekMs) > 350L
                                    && current.getCurrentPosition() >= loopEnd) {
                                seekAccurately(current, loopStart);
                            }
                            mainHandler.postDelayed(this, 80);
                        } catch (Throwable ignored) {}
                    }
                };
                mainHandler.postDelayed(clipLoopRunnable, 200);
            }
            return true;
        } catch (Throwable ignored) {
            stopAudioOnly();
            return false;
        }
    }

    private void startBuiltinAudioTrack(String presetId) {
        try {
            final short[] loopPcm = BuiltinToneSynth.generateLoopPcm(presetId);
            int minBuf = AudioTrack.getMinBufferSize(
                    BuiltinToneSynth.SAMPLE_RATE,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
            );
            int bufferBytes = Math.max(minBuf * 2, 4096);

            AudioFormat format = new AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(BuiltinToneSynth.SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build();

            final AudioTrack track = new AudioTrack.Builder()
                    .setAudioAttributes(buildRoutedAudioAttributes())
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(bufferBytes)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build();

            audioTrack = track;
            toneRunning = true;
            track.play();

            toneThread = new Thread(() -> {
                try {
                    while (toneRunning) {
                        int written = track.write(loopPcm, 0, loopPcm.length);
                        if (written <= 0) break;
                    }
                } catch (Throwable ignored) {}
            }, "AriseAlarmToneThread");
            toneThread.start();
        } catch (Throwable ignored) {}
    }

    private synchronized void stopAudioOnly() {
        try {
            if (clipLoopRunnable != null) {
                mainHandler.removeCallbacks(clipLoopRunnable);
                clipLoopRunnable = null;
            }
            if (stopAlarmRunnable != null) {
                mainHandler.removeCallbacks(stopAlarmRunnable);
                stopAlarmRunnable = null;
            }
            toneRunning = false;
            if (audioTrack != null) {
                try {
                    audioTrack.pause();
                    audioTrack.flush();
                    audioTrack.stop();
                } catch (Throwable ignored) {}
                try {
                    audioTrack.release();
                } catch (Throwable ignored) {}
                audioTrack = null;
            }
            if (toneThread != null) {
                try {
                    toneThread.interrupt();
                } catch (Throwable ignored) {}
                toneThread = null;
            }
            if (mediaPlayer != null) {
                try {
                    if (mediaPlayer.isPlaying()) mediaPlayer.stop();
                } catch (Throwable ignored) {}
                try {
                    mediaPlayer.release();
                } catch (Throwable ignored) {}
                mediaPlayer = null;
            }
        } catch (Throwable ignored) {}
    }

    private void stopAlarmAndFinish() {
        stopAudioOnly();
        releaseWakeLock();
        activeNoteId = null;
        activeTitle = null;
        activeEndsAt = 0L;
        MainActivity.notifyAlarmStoppedFromService();
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE);
            } else {
                stopForeground(true);
            }
        } catch (Throwable ignored) {}
        stopSelf();
    }

    private void acquireBriefWakeLock() {
        try {
            releaseWakeLock();
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AriseNotes:AlarmWakeLock");
                wakeLock.acquire(ALARM_DURATION_MS + 5000L);
            }
        } catch (Throwable ignored) {}
    }

    private void releaseWakeLock() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) {
                wakeLock.release();
            }
            wakeLock = null;
        } catch (Throwable ignored) {}
    }
}
