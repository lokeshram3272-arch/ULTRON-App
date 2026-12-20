# UltronApp (Android Kotlin)

Clean LIA-style Android voice assistant that builds a **debug APK via GitHub Actions**. No local Android SDK/Gradle setup is needed on the phone.

## Features

- Dark purple/black UI: ULTRON title, Settings icon, Accessibility status badge, large glowing Tap to Talk mic, `Ask me anything...` input, and bottom nav with a center glowing Orb.
- Full-screen call mode: animated glowing sphere, `Ultron is listening...`, `Keeps listening if you leave this screen.`, and only Mute / End / Minimize buttons.
- Minimize keeps listening through a foreground service notification only — no floating popup window.
- Stable background recognition: no tight restart loop. On `ERROR_NO_MATCH` / `ERROR_SPEECH_TIMEOUT` it waits 1500 ms, retries at most twice, then idles until Listen is tapped again. Errors never auto-launch Home.
- Natural TTS: prefers the best available `en-IN` / `hi-IN` device voice (`QUALITY_HIGH` / very-high where exposed), pitch `1.0`, rate `0.98`. Male/Female toggle in Settings.
- Hindi/Hinglish/English device control: Home, Back, Recents, torch via `CameraManager`, volume, lock, battery.
- Dynamic installed-app launcher via `PackageManager` + fuzzy matching.
- Direct YouTube search/play: targeted to `com.google.android.youtube`; play requests tap the first result through Accessibility when available.
- Accessibility automation with a safety blocklist for banking, payment and password apps. No root / ADB / Shizuku.
- Gemini REST with compact JSON actions; API key and memory are stored locally.

## Build APK (GitHub Actions)

1. Push to `main`.
2. Open GitHub → Actions → **Build Ultron Debug APK**.
3. Download artifact `UltronApp-debug-apk` containing `app-debug.apk`.

The workflow uses JDK 17, Gradle 8.7 and `gradle assembleDebug --stacktrace` (no deprecated `setup-android` step).

## After install

- Open Settings and paste a Gemini API key.
- Grant microphone and notification permissions.
- Enable **Settings > Accessibility > Ultron Android Automation** for screen actions.
- On Android 15/Funtouch, allow restricted settings if prompted and relax battery restrictions for stable background listening.

## Termux bridge

`CommandReceiver.kt` keeps the existing broadcast contract:

```sh
am broadcast -a com.ultron.app.CMD -n com.ultron.app/.CommandReceiver --es action ping
```
