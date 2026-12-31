# Arise Notes

A sleek, Solo Leveling–inspired **Liquid Glass** Quick Notes & Multiple Reminders app—available as a **zero-dependency single-file web app** (`index.html`) and a lightweight **native Android APK** with background alarms, custom trimmed ringtones, and customizable Liquid Glass home-screen widgets.

## Features

- **Liquid Glass UI (Dark & Crystal Light):** Translucent frosted panels, specular edge highlights, drifting ambient depth, and a 1-click **Dark Glass / Light Glass** toggle.
- **Fast Note Composer:** Optional title, main note textarea, `Ctrl + Enter` / `Cmd + Enter` shortcut, live search across titles & bodies, **All / With Reminders** filter toggle, **Copy** with feedback, and **Delete**.
- **Multiple Reminders per Task:** Queue multiple reminder times on the same note via `+ Add` (or `+ Remind` on any saved card), manage or reschedule each reminder individually, and mark individual reminders **Done** without deleting the note or its remaining alarms.
- **1-Minute Continuous Alarms & Custom Audio Trimmer:**
  - Choose from **5 built-in synthesized ringtones** (*System Arise*, *Shadow Pulse*, *Classic Alarm*, *Crystal Chime*, *Urgent Radar*) or pick any **downloaded audio file** (`MP3`, `WAV`, `M4A`, `OGG`) from your device.
  - Select the exact **Start → End** clip of your downloaded track to loop continuously for **1 minute** with a live countdown, **Stop Alarm**, and **Mark Done** controls.
- **Native Android Enhancements (`android/`):**
  - **True Background Alarms (`AlarmManager` + `AlarmService`):** Fires exact alarms and lock-screen notifications (with **Stop Alarm** & **Mark Done** actions) even when the app is closed or the phone is locked, and reschedules automatically after reboots (`BootReceiver`).
  - **Smart Earbuds-Only Audio Routing:** Plays exclusively in wired/USB/Bluetooth earbuds when connected (`USAGE_MEDIA`), and on speaker (`USAGE_ALARM`) when unplugged.
  - **Custom Liquid Glass Home Screen Widget (`AriseWidgetProvider`):** Resizable widget with 4 glass styles (*Liquid Glass Dark*, *Crystal*, *Pure Glass*, *Obsidian*), opacity slider, 5 accent glow tints, corner roundness, note filters, and 1-tap **Add to Home Screen**.

## Quick Start

### Web App (Zero Setup)
Download or open [`index.html`](index.html) directly in any modern desktop or mobile browser—everything is self-contained in a single file with `localStorage` and `IndexedDB` persistence.

### Android App (APK)
Download the signed **[AriseNotes-v2.0.apk](releases/AriseNotes-v2.0.apk)** directly from this repository (or the [v2.0 Release](https://github.com/mglenchants/arise-notes/releases/tag/v2.0)) and install it on Android 7.0+ (API 24–35).

### Build Android APK from Source
Requires OpenJDK 11+ and Android SDK (`build-tools/35.0.0` & `platforms/android-35`):

```bash
chmod +x android/build-apk.sh
./android/build-apk.sh
```

## Project Structure

```text
.
├── index.html                    # Standalone single-file Liquid Glass web app
└── android/
    ├── AndroidManifest.xml       # Permissions, receivers, foreground service & widget
    ├── build-apk.sh              # Offline Android SDK build & sign script
    ├── assets/index.html         # Web app wired to native AndroidBridge hooks
    ├── res/                      # Adaptive icons, widget layouts & drawables
    └── src/com/quicknotes/app/
        ├── MainActivity.java     # WebView host, safe-area insets & AndroidBridge
        ├── AlarmStore.java       # Shared preferences, audio probing & headset check
        ├── AlarmScheduler.java   # Exact AlarmManager scheduling
        ├── AlarmReceiver.java    # Background alarm receiver
        ├── BootReceiver.java     # Reboot/time-change rescheduler
        ├── AlarmService.java     # 1-minute foreground alarm service
        ├── BuiltinToneSynth.java # Native PCM synthesizer for built-in ringtones
        └── AriseWidgetProvider.java # Customizable Liquid Glass home-screen widget
```
