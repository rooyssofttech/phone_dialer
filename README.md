# Smart Phone Dialer (`com.amitbharat.phonedialer`)

A fast, modern **Jetpack Compose** & **Material 3 Indigo** default phone dialer, SMS manager, and in-call UI built with **Kotlin**, **Coroutines**, **Room**, and Android **TelecomManager (`InCallService`)**.

## ✨ Key Functionality
- **Default Dialer & Telecom In-Call UI** (`DialerInCallService`, `InCallActivity`, `InCallScreen`): Full-screen incoming/ongoing call UI, SIM selection (`SimHelper`), speaker/mute/hold/DTMF controls, call recording (`CallRecorder`), and flip-to-silence accelerometer support.
- **System-Grade Call Notifications (No Persistent Idle Notification)**:
  - Runs automatically via Android's `TelecomManager` binding when calls occur—no permanent "running in background" notification when idle.
  - Posts high-priority incoming & ongoing call notifications (`NotificationCompat.CallStyle`) with Answer, Decline, End, Speaker, and Mute actions.
- **Fast Cold-Start Performance**: Asynchronous Room `Flow` loading in `MainActivity` (`initial = emptyList()` on `Dispatchers.IO`) and deferred SMS preloading so the dialer renders immediately.
- **T9 Smart Search & Contacts** (`T9SearchEngine`, `ContactsScreen`, `FavoritesScreen`, `MessagesScreen`): Instant T9 keypad contact matching, favorites, speed dial, and integrated SMS/MMS threads.
- **100% On-Device Call AI (`LocalCallAiEngine`)**:
  - Locally scores unknown numbers using deterministic heuristics (`140`/`160` telemarketing prefixes, short codes, low-entropy spam patterns) without uploading caller IDs to third-party APIs.
  - Generates time-of-day aware smart quick-reply SMS suggestions offline.

## 🎨 Theme & Compatibility
- **Unified Material 3 Indigo Theme**: Day/Night Compose & XML themes (`#3B50DF` light / `#8C9EFF` dark) matching Gallery.
- **Android Compatibility**: `minSdk 26` (Android 8.0) to `targetSdk 35` (Android 15), signed with **v1** and **v2** APK schemes.

## 🛠️ Build & Test
```bash
./gradlew assembleDebug testDebugUnitTest
```
- Debug APK: `app/build/outputs/apk/debug/phone-dialer-amit-bharat.apk`
