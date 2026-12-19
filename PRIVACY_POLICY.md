# Privacy Policy — DynamicLand

**Last Updated:** December 20, 2026  
**Developer:** Huzeyfe Berkez (`com.hberkez.island`)

DynamicLand ("the App") fully respects your privacy. This policy explains what permissions the App uses, why they are required, and how your data is protected.

## 1. Data Collection & Processing
DynamicLand **does not collect, transmit to remote servers, sell, or share any personal data.** All notification, media, and preference data is processed strictly on-device in local memory.

## 2. Permissions & Purpose
* **Notification Access (`BIND_NOTIFICATION_LISTENER_SERVICE`):** Used to display incoming notifications, active media playback controls, timers, downloads, and call cards inside the dynamic island.
* **Accessibility Service (`BIND_ACCESSIBILITY_SERVICE`):** Used to render the dynamic island in the status bar layer and execute user-triggered touch shortcuts (lock screen, take screenshot, expand notifications/quick settings). Window content is never read or recorded (`canRetrieveWindowContent="false"`).
* **Display Over Other Apps (`SYSTEM_ALERT_WINDOW`):** Required to draw the floating dynamic island overlay above other apps.
* **Installed Apps Query (`QUERY_ALL_PACKAGES`):** Used strictly on-device so you can filter which apps appear in the island and assign installed apps to Quick Shortcut slots.
* **Internet Access (`INTERNET`):** Used only when you enable the optional Weather idle widget to fetch current weather conditions (Open-Meteo / IP geolocation when no city is entered).
* **Activity Recognition (`ACTIVITY_RECOGNITION`):** Used only when you enable the optional Step Counter idle widget to read step count from your device's hardware sensor.

## 3. Data Storage & Security
Your preferences are stored locally on your device (`SharedPreferences`). Uninstalling the App permanently removes all local data.

## 4. Contact
For questions or feedback, please open an issue on the [DynamicLand GitHub repository](https://github.com/HuzeyfeBerkez/DynamicLand).
