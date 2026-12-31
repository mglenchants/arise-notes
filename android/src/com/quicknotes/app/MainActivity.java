package com.quicknotes.app;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.appwidget.AppWidgetManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Insets;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;

public class MainActivity extends Activity {

    private static final int REQ_POST_NOTIFICATIONS = 1001;
    private static final int REQ_PICK_AUDIO = 1002;

    private static final int COLOR_DARK_BG = Color.parseColor("#06101F");
    private static final int COLOR_LIGHT_BG = Color.parseColor("#EAF2FB");

    private static volatile WeakReference<MainActivity> activeInstance = new WeakReference<>(null);

    private FrameLayout rootContainer;
    private WebView webView;
    private String pendingFocusNoteId = null;
    private boolean pendingOpenComposer = false;

    // Local MediaPlayer used ONLY for short Ringtone Modal previews (USAGE_MEDIA)
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private MediaPlayer previewPlayer = null;
    private Runnable stopPreviewRunnable = null;
    private Runnable previewLoopRunnable = null;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        activeInstance = new WeakReference<>(this);

        AlarmStore.ensureNotificationChannel(this);

        rootContainer = new FrameLayout(this);
        rootContainer.setBackgroundColor(COLOR_DARK_BG);

        webView = new WebView(this);
        webView.setBackgroundColor(COLOR_DARK_BG);

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(true);
        settings.setSupportZoom(false);
        settings.setBuiltInZoomControls(false);

        webView.addJavascriptInterface(new AndroidBridge(), "AndroidBridge");
        webView.setWebChromeClient(new WebChromeClient());
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                if (pendingFocusNoteId != null) {
                    focusNoteInWebView(pendingFocusNoteId);
                    pendingFocusNoteId = null;
                } else if (pendingOpenComposer) {
                    focusComposerInWebView();
                    pendingOpenComposer = false;
                }
            }
        });

        rootContainer.addView(
                webView,
                new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                )
        );

        // Attach root view FIRST before touching any window insets
        setContentView(rootContainer);

        // Safely pad rootContainer below status bar / cutout and above nav bar / keyboard
        try {
            rootContainer.setOnApplyWindowInsetsListener((view, insets) -> {
                try {
                    int left = 0;
                    int top = 0;
                    int right = 0;
                    int bottom = 0;

                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        Insets bars = insets.getInsets(
                                WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()
                        );
                        Insets ime = insets.getInsets(WindowInsets.Type.ime());
                        left = bars.left;
                        top = bars.top;
                        right = bars.right;
                        bottom = Math.max(bars.bottom, ime.bottom);
                    } else {
                        left = insets.getSystemWindowInsetLeft();
                        top = insets.getSystemWindowInsetTop();
                        right = insets.getSystemWindowInsetRight();
                        bottom = insets.getSystemWindowInsetBottom();
                    }

                    if (view.getPaddingLeft() != left
                            || view.getPaddingTop() != top
                            || view.getPaddingRight() != right
                            || view.getPaddingBottom() != bottom) {
                        view.setPadding(left, top, right, bottom);
                    }
                } catch (Throwable ignored) {}
                return insets;
            });
        } catch (Throwable ignored) {}

        if (getIntent() != null) {
            pendingFocusNoteId = getIntent().getStringExtra(AlarmScheduler.EXTRA_NOTE_ID);
            pendingOpenComposer = getIntent().getBooleanExtra(AriseWidgetProvider.EXTRA_OPEN_COMPOSER, false);
        }

        String html = readAssetText("index.html");
        webView.loadDataWithBaseURL(
                "https://quicknotes.local/",
                html,
                "text/html",
                "UTF-8",
                null
        );
    }

    @Override
    protected void onResume() {
        super.onResume();
        activeInstance = new WeakReference<>(this);
        if (webView != null) {
            webView.post(() -> webView.evaluateJavascript(
                    "window.onAndroidAppResume && window.onAndroidAppResume();",
                    null
            ));
        }
    }

    @Override
    protected void onDestroy() {
        stopPreviewPlayer();
        MainActivity current = activeInstance.get();
        if (current == this) {
            activeInstance = new WeakReference<>(null);
        }
        super.onDestroy();
    }

    // Static callbacks invoked by AlarmService when the app happens to be open
    public static void notifyAlarmStartedFromService(String noteId, String title, long endsAt) {
        MainActivity act = activeInstance.get();
        if (act == null || act.webView == null) return;
        String js = "window.onAndroidServiceAlarmStarted && window.onAndroidServiceAlarmStarted("
                + JSONObject.quote(noteId != null ? noteId : "") + ","
                + JSONObject.quote(title != null ? title : "Reminder Due") + ","
                + endsAt + ");";
        act.runOnUiThread(() -> {
            if (act.webView != null) {
                act.webView.evaluateJavascript(js, null);
            }
        });
    }

    public static void notifyAlarmStoppedFromService() {
        MainActivity act = activeInstance.get();
        if (act == null || act.webView == null) return;
        act.runOnUiThread(() -> {
            if (act.webView != null) {
                act.webView.evaluateJavascript(
                        "window.onAndroidServiceAlarmStopped && window.onAndroidServiceAlarmStopped();",
                        null
                );
            }
        });
    }

    public static void notifyNoteMarkedDoneFromBackground(String noteId) {
        MainActivity act = activeInstance.get();
        if (act == null || act.webView == null || noteId == null) return;
        String js = "window.onAndroidNoteMarkedDone && window.onAndroidNoteMarkedDone("
                + JSONObject.quote(noteId) + ");";
        act.runOnUiThread(() -> {
            if (act.webView != null) {
                act.webView.evaluateJavascript(js, null);
            }
        });
    }

    private String queryDisplayName(Uri uri) {
        if (uri == null) return "Custom Audio";
        try (Cursor cursor = getContentResolver().query(
                uri,
                new String[]{OpenableColumns.DISPLAY_NAME},
                null,
                null,
                null
        )) {
            if (cursor != null && cursor.moveToFirst()) {
                int idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) {
                    String name = cursor.getString(idx);
                    if (name != null && !name.trim().isEmpty()) {
                        return name.trim();
                    }
                }
            }
        } catch (Throwable ignored) {}
        String lastSegment = uri.getLastPathSegment();
        return (lastSegment != null && !lastSegment.isEmpty()) ? lastSegment : "Custom Audio";
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_AUDIO && resultCode == RESULT_OK && data != null && data.getData() != null) {
            final Uri audioUri = data.getData();
            final String displayName = queryDisplayName(audioUri);

            new Thread(() -> {
                boolean copied = false;
                File outFile = AlarmStore.getCustomRingtoneFile(MainActivity.this);
                File tempFile = new File(getFilesDir(), AlarmStore.CUSTOM_RINGTONE_FILENAME + ".tmp");
                try (InputStream is = getContentResolver().openInputStream(audioUri);
                     FileOutputStream fos = new FileOutputStream(tempFile)) {
                    if (is != null) {
                        byte[] buffer = new byte[16384];
                        int bytesRead;
                        while ((bytesRead = is.read(buffer)) != -1) {
                            fos.write(buffer, 0, bytesRead);
                        }
                        fos.flush();
                        copied = tempFile.length() > 0;
                    }
                } catch (Throwable ignored) {
                    copied = false;
                }

                int durationMs = 0;
                if (copied) {
                    stopPreviewPlayer();
                    if (outFile.exists()) outFile.delete();
                    copied = tempFile.renameTo(outFile);
                    if (copied) {
                        durationMs = AlarmStore.probeAudioDurationMs(outFile);
                    }
                } else if (tempFile.exists()) {
                    tempFile.delete();
                }

                final boolean finalCopied = copied;
                final int finalDurationMs = durationMs;
                if (finalCopied) {
                    AlarmStore.saveCustomRingtoneMeta(
                            MainActivity.this,
                            displayName,
                            finalDurationMs,
                            0,
                            finalDurationMs
                    );
                }

                runOnUiThread(() -> {
                    if (webView != null) {
                        String js = finalCopied
                                ? "window.onAndroidCustomRingtonePicked && window.onAndroidCustomRingtonePicked("
                                    + JSONObject.quote(displayName) + "," + finalDurationMs + ");"
                                : "window.onAndroidCustomRingtoneError && window.onAndroidCustomRingtoneError();";
                        webView.evaluateJavascript(js, null);
                    }
                });
            }).start();
        }
    }

    /**
     * Play a trimmed preview of the custom audio inside the Ringtone modal (always USAGE_MEDIA).
     */
    private synchronized boolean startPreviewPlayer(int durationMs, int requestedStartMs, int requestedEndMs) {
        stopPreviewPlayer();

        File audioFile = AlarmStore.getCustomRingtoneFile(this);
        if (!audioFile.exists() || audioFile.length() <= 0) {
            return false;
        }

        try {
            MediaPlayer mp = new MediaPlayer();
            AudioAttributes attrs = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build();
            mp.setAudioAttributes(attrs);
            mp.setDataSource(audioFile.getAbsolutePath());
            mp.prepare();

            int totalMs = Math.max(0, mp.getDuration());
            int safeStart = Math.max(0, requestedStartMs);
            int safeEnd = requestedEndMs;

            if (totalMs > 0) {
                if (safeStart >= totalMs - 500) safeStart = 0;
                if (safeEnd <= safeStart + 500 || safeEnd > totalMs) safeEnd = totalMs;
            }

            final boolean isTrimmed = totalMs > 0 && (safeStart > 0 || safeEnd < totalMs - 250);
            final int loopStartMs = safeStart;
            final int loopEndMs = safeEnd;

            mp.setLooping(!isTrimmed);
            if (isTrimmed) {
                mp.setOnCompletionListener(player -> {
                    try {
                        if (previewPlayer == player) {
                            player.seekTo(loopStartMs);
                            player.start();
                        }
                    } catch (Throwable ignored) {}
                });
            }
            mp.setOnErrorListener((player, what, extra) -> {
                stopPreviewPlayer();
                return true;
            });

            previewPlayer = mp;
            final long[] lastSeekTime = {0L};

            if (loopStartMs > 0) {
                mp.setOnSeekCompleteListener(player -> {
                    player.setOnSeekCompleteListener(null);
                    try {
                        if (previewPlayer == player && !player.isPlaying()) {
                            player.start();
                        }
                    } catch (Throwable ignored) {}
                });
                lastSeekTime[0] = System.currentTimeMillis();
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    mp.seekTo(loopStartMs, MediaPlayer.SEEK_CLOSEST);
                } else {
                    mp.seekTo(loopStartMs);
                }
            } else {
                mp.start();
            }

            if (isTrimmed) {
                previewLoopRunnable = new Runnable() {
                    @Override
                    public void run() {
                        MediaPlayer current = previewPlayer;
                        if (current == null) return;
                        try {
                            long now = System.currentTimeMillis();
                            if (current.isPlaying()
                                    && (now - lastSeekTime[0]) > 350L
                                    && current.getCurrentPosition() >= loopEndMs) {
                                lastSeekTime[0] = now;
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                    current.seekTo(loopStartMs, MediaPlayer.SEEK_CLOSEST);
                                } else {
                                    current.seekTo(loopStartMs);
                                }
                            }
                            mainHandler.postDelayed(this, 80);
                        } catch (Throwable ignored) {}
                    }
                };
                mainHandler.postDelayed(previewLoopRunnable, 200);
            }

            int safeDuration = Math.max(1000, Math.min(durationMs, 30000));
            stopPreviewRunnable = this::stopPreviewPlayer;
            mainHandler.postDelayed(stopPreviewRunnable, safeDuration);
            return true;
        } catch (Throwable ignored) {
            stopPreviewPlayer();
            return false;
        }
    }

    private synchronized void stopPreviewPlayer() {
        try {
            if (previewLoopRunnable != null) {
                mainHandler.removeCallbacks(previewLoopRunnable);
                previewLoopRunnable = null;
            }
            if (stopPreviewRunnable != null) {
                mainHandler.removeCallbacks(stopPreviewRunnable);
                stopPreviewRunnable = null;
            }
            if (previewPlayer != null) {
                try {
                    if (previewPlayer.isPlaying()) previewPlayer.stop();
                } catch (Throwable ignored) {}
                try {
                    previewPlayer.release();
                } catch (Throwable ignored) {}
                previewPlayer = null;
            }
        } catch (Throwable ignored) {}
    }

    private void startAlarmForegroundService(String noteId, String title, String body) {
        try {
            // Avoid double-triggering if AlarmService already started for this exact note
            if (AlarmService.wasRecentlyStartedFor(noteId)) {
                if (AlarmService.activeNoteId != null
                        && AlarmService.activeNoteId.equals(noteId)
                        && AlarmService.activeEndsAt > System.currentTimeMillis()) {
                    notifyAlarmStartedFromService(
                            AlarmService.activeNoteId,
                            AlarmService.activeTitle,
                            AlarmService.activeEndsAt
                    );
                }
                return;
            }
            Intent serviceIntent = new Intent(this, AlarmService.class);
            serviceIntent.setAction(AlarmService.ACTION_START_ALARM);
            serviceIntent.putExtra(AlarmScheduler.EXTRA_NOTE_ID, noteId != null ? noteId : "");
            serviceIntent.putExtra(AlarmScheduler.EXTRA_TITLE, title != null ? title : "");
            serviceIntent.putExtra(AlarmScheduler.EXTRA_BODY, body != null ? body : "");
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(serviceIntent);
            } else {
                startService(serviceIntent);
            }
        } catch (Throwable ignored) {}
    }

    private void stopAlarmForegroundService() {
        try {
            Intent stopIntent = new Intent(this, AlarmService.class);
            stopIntent.setAction(AlarmService.ACTION_STOP_ALARM);
            startService(stopIntent);
        } catch (Throwable ignored) {}
    }

    private void applySystemBarThemeSafely(boolean isLight) {
        if (rootContainer == null) return;
        rootContainer.post(() -> {
            try {
                int bg = isLight ? COLOR_LIGHT_BG : COLOR_DARK_BG;
                rootContainer.setBackgroundColor(bg);
                if (webView != null) {
                    webView.setBackgroundColor(bg);
                }

                Window window = getWindow();
                if (window == null) return;

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    WindowInsetsController controller = window.getInsetsController();
                    if (controller != null) {
                        int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                                | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                        controller.setSystemBarsAppearance(isLight ? mask : 0, mask);
                    }
                } else {
                    View decor = window.getDecorView();
                    if (decor != null) {
                        int flags = decor.getSystemUiVisibility();
                        if (isLight) {
                            flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                        } else {
                            flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                        }
                        decor.setSystemUiVisibility(flags);
                    }
                }
            } catch (Throwable ignored) {}
        });
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null) {
            String noteId = intent.getStringExtra(AlarmScheduler.EXTRA_NOTE_ID);
            if (noteId != null && !noteId.isEmpty()) {
                focusNoteInWebView(noteId);
            } else if (intent.getBooleanExtra(AriseWidgetProvider.EXTRA_OPEN_COMPOSER, false)) {
                focusComposerInWebView();
            }
        }
    }

    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_POST_NOTIFICATIONS) {
            final boolean granted = grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            if (webView != null) {
                webView.post(() -> webView.evaluateJavascript(
                        "window.onAndroidNotificationPermissionResult && window.onAndroidNotificationPermissionResult(" + granted + ");",
                        null
                ));
            }
        }
    }

    private void focusNoteInWebView(String noteId) {
        if (webView == null || noteId == null) return;
        String safeJson = JSONObject.quote(noteId);
        webView.post(() -> webView.evaluateJavascript(
                "window.focusNoteFromAndroid && window.focusNoteFromAndroid(" + safeJson + ");",
                null
        ));
    }

    private void focusComposerInWebView() {
        if (webView == null) return;
        webView.post(() -> webView.evaluateJavascript(
                "window.focusComposerFromAndroid && window.focusComposerFromAndroid();",
                null
        ));
    }

    private String readAssetText(String filename) {
        StringBuilder sb = new StringBuilder();
        try (InputStream is = getAssets().open(filename);
             BufferedReader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line).append('\n');
            }
        } catch (Exception e) {
            return "<!DOCTYPE html><html><body style='background:#06101f;color:#fff;font-family:sans-serif;padding:24px;'><h2>Failed to load Arise Notes</h2></body></html>";
        }
        return sb.toString();
    }

    private class AndroidBridge {

        @JavascriptInterface
        public void setLightSystemBars(boolean isLight) {
            applySystemBarThemeSafely(isLight);
        }

        @JavascriptInterface
        public void syncNotesForWidget(String notesJson) {
            AlarmStore.saveWidgetNotesJson(MainActivity.this, notesJson);
            AriseWidgetProvider.updateAllWidgets(MainActivity.this);
        }

        @JavascriptInterface
        public void saveWidgetConfig(String configJson) {
            AlarmStore.saveWidgetConfigJson(MainActivity.this, configJson);
            AriseWidgetProvider.updateAllWidgets(MainActivity.this);
        }

        @JavascriptInterface
        public String getWidgetConfig() {
            return AlarmStore.loadWidgetConfigJson(MainActivity.this);
        }

        @JavascriptInterface
        public boolean requestPinWidget() {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    AppWidgetManager manager = AppWidgetManager.getInstance(MainActivity.this);
                    if (manager != null && manager.isRequestPinAppWidgetSupported()) {
                        ComponentName provider = new ComponentName(MainActivity.this, AriseWidgetProvider.class);
                        return manager.requestPinAppWidget(provider, null, null);
                    }
                }
            } catch (Throwable ignored) {}
            return false;
        }

        @JavascriptInterface
        public void syncScheduledReminders(String remindersJson) {
            AlarmScheduler.syncFromJson(MainActivity.this, remindersJson);
        }

        @JavascriptInterface
        public void setRingtoneConfig(String mode, String presetId) {
            AlarmStore.saveRingtoneConfig(MainActivity.this, mode, presetId);
        }

        @JavascriptInterface
        public void triggerAlarmService(String noteId, String title, String body) {
            runOnUiThread(() -> {
                stopPreviewPlayer();
                startAlarmForegroundService(noteId, title, body);
            });
        }

        @JavascriptInterface
        public void stopAlarmService() {
            stopPreviewPlayer();
            stopAlarmForegroundService();
        }

        @JavascriptInterface
        public String getActiveAlarmJson() {
            try {
                if (AlarmService.activeNoteId != null
                        && AlarmService.activeEndsAt > System.currentTimeMillis()) {
                    JSONObject o = new JSONObject();
                    o.put("noteId", AlarmService.activeNoteId);
                    o.put("title", AlarmService.activeTitle != null ? AlarmService.activeTitle : "Reminder Due");
                    o.put("endsAt", AlarmService.activeEndsAt);
                    return o.toString();
                }
            } catch (Throwable ignored) {}
            return "";
        }

        @JavascriptInterface
        public String consumeCompletedNoteIds() {
            return AlarmStore.consumeCompletedNoteIdsJson(MainActivity.this);
        }

        @JavascriptInterface
        public String consumeFiredNoteIds() {
            return AlarmStore.consumeFiredNoteIdsJson(MainActivity.this);
        }

        @JavascriptInterface
        public void pickCustomRingtone() {
            runOnUiThread(() -> {
                try {
                    Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    intent.addCategory(Intent.CATEGORY_OPENABLE);
                    intent.setType("audio/*");
                    startActivityForResult(intent, REQ_PICK_AUDIO);
                } catch (Throwable firstError) {
                    try {
                        Intent fallback = new Intent(Intent.ACTION_GET_CONTENT);
                        fallback.addCategory(Intent.CATEGORY_OPENABLE);
                        fallback.setType("audio/*");
                        startActivityForResult(fallback, REQ_PICK_AUDIO);
                    } catch (Throwable ignored) {}
                }
            });
        }

        @JavascriptInterface
        public String getCustomRingtoneName() {
            return AlarmStore.getCustomRingtoneName(MainActivity.this);
        }

        @JavascriptInterface
        public String getCustomRingtoneInfo() {
            return AlarmStore.getCustomRingtoneInfoJson(MainActivity.this);
        }

        @JavascriptInterface
        public void setCustomRingtoneClip(int startMs, int endMs) {
            AlarmStore.saveCustomClipRange(MainActivity.this, startMs, endMs);
        }

        @JavascriptInterface
        public int getCurrentAlarmPositionMs() {
            try {
                MediaPlayer mp = previewPlayer;
                if (mp != null && mp.isPlaying()) {
                    return mp.getCurrentPosition();
                }
            } catch (Throwable ignored) {}
            return -1;
        }

        @JavascriptInterface
        public void clearCustomRingtone() {
            stopPreviewPlayer();
            AlarmStore.clearCustomRingtone(MainActivity.this);
        }

        @JavascriptInterface
        public boolean startCustomAlarm(int durationMs, int startMs, int endMs, boolean isPreview) {
            if (isPreview) {
                return startPreviewPlayer(durationMs, startMs, endMs);
            }
            return false;
        }

        @JavascriptInterface
        public void stopCustomAlarm() {
            stopPreviewPlayer();
            stopAlarmForegroundService();
        }

        @JavascriptInterface
        public String getNotificationStatus() {
            try {
                if (Build.VERSION.SDK_INT >= 33) {
                    int perm = checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS);
                    return perm == PackageManager.PERMISSION_GRANTED ? "granted" : "default";
                }
            } catch (Throwable ignored) {}
            return "granted";
        }

        @JavascriptInterface
        public void requestNotificationPermission() {
            runOnUiThread(() -> {
                try {
                    if (Build.VERSION.SDK_INT >= 33) {
                        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                                != PackageManager.PERMISSION_GRANTED) {
                            requestPermissions(
                                    new String[]{Manifest.permission.POST_NOTIFICATIONS},
                                    REQ_POST_NOTIFICATIONS
                            );
                        } else if (webView != null) {
                            webView.evaluateJavascript(
                                    "window.onAndroidNotificationPermissionResult && window.onAndroidNotificationPermissionResult(true);",
                                    null
                            );
                        }
                    } else if (webView != null) {
                        webView.evaluateJavascript(
                                "window.onAndroidNotificationPermissionResult && window.onAndroidNotificationPermissionResult(true);",
                                null
                        );
                    }
                } catch (Throwable ignored) {}
            });
        }

        @JavascriptInterface
        public boolean copyToClipboard(String text) {
            try {
                ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (clipboard != null) {
                    clipboard.setPrimaryClip(ClipData.newPlainText("Arise Note", text != null ? text : ""));
                    return true;
                }
            } catch (Exception ignored) {}
            return false;
        }
    }
}
