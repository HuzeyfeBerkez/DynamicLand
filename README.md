# DynamicLand

A lightweight, 120Hz-optimized Dynamic Island overlay for Android (tailored for Xiaomi / Redmi HyperOS 1 & Android 13+, compatible with Android 8.0+).

English is the default language, with automatic Turkish localization based on device locale.

## Download

Grab the ready-to-install APK directly from the [Latest Release](https://github.com/HuzeyfeBerkez/DynamicLand/releases/latest).

## Features

- **120Hz Butter-Smooth Animations**: Two-window overlay architecture (fixed visual canvas + invisible touch proxy) eliminates per-frame `WindowManager.relayoutWindow()` calls, SurfaceFlinger jitter, and sideways jump glitches.
- **Notifications & Stacking**: Expandable notification cards with action buttons, multi-notification swipe navigation, privacy mode, per-app filter, and interactive drag-to-dismiss.
- **Media Player Pill**: Album art with vinyl spin, live equalizer, wavy interactive seekbar, dynamic color extraction, quick app launch, and favorite toggle.
- **Live Activities & Calls**: Incoming/ongoing call controls, timers, stopwatches, alarms, navigation directions, screen recording timer, and download progress ring.
- **Smart System HUD**: Interactive volume and brightness sliders, charging wattage indicator, battery full/low/overheat alerts, flashlight, hotspot, GPS, power saver, Bluetooth, ringer mode, DND, airplane mode, headset, and camera/mic privacy dots.
- **Idle Widgets & Always-Visible Mode**: Customizable always-visible width & height plus split cutout widgets (Clock, Battery, Steps, Weather).
- **Quick Shortcuts & Gestures**: Configurable 3-slot quick panel (flashlight, screenshot, lock screen, notifications, quick settings, ringer toggle, camera, calculator, or any installed app) and custom tap/double-tap/long-press/swipe actions.
- **Themes & Profiles**: Classic, Liquid Glass, Neon Border, and Smoked Glass themes with dynamic or preset palettes and clipboard backup/restore.
- **HyperOS Background Reliability**: Persistent foreground service, automatic overlay health recovery, notification listener auto-rebind, screen-off animation suspension, and lightweight accessibility configuration (`canRetrieveWindowContent="false"`).

## Setup (HyperOS / MIUI & Android 13+)

1. Install the APK from [Releases](https://github.com/HuzeyfeBerkez/DynamicLand/releases/latest).
2. Open **DynamicLand** and grant the required permissions:
   - **Display over other apps**
   - **Notification access** (on Android 13+, tap *App Info (Restricted Settings)* → top-right menu → *Allow restricted settings* first if greyed out)
   - **Accessibility** (optional, recommended for status bar layering and lock/screenshot shortcuts)
   - **Battery optimization exemption** & **Autostart** (recommended on HyperOS/MIUI so the OS keeps the island alive in the background)
3. Tap **Start**.

## Build from Source

Requires Android Studio (or Android SDK 34 + JDK 17+):

```bash
git clone https://github.com/HuzeyfeBerkez/DynamicLand.git
cd DynamicLand
./gradlew assembleDebug
```

The debug APK will be generated at `app/build/outputs/apk/debug/app-debug.apk`.

## Privacy

DynamicLand processes all notifications, media metadata, and settings locally on your device. No personal data is collected or transmitted. See [PRIVACY_POLICY.md](PRIVACY_POLICY.md) for full details.

## License

MIT License — see [LICENSE](LICENSE).
