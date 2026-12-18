# UltronApp (Android Kotlin)

Lightweight Android voice assistant app project (Ultron) designed to build a **debug APK via GitHub Actions** (no local Android Studio/Gradle build required on phone).

## Features
- Dark mode UI with mic button, text command box, Male/Female voice switch, response log, and Settings.
- Gemini API key saved locally with `SharedPreferences` (never hardcoded).
- Voice input via Android `SpeechRecognizer` (hi-IN / mr-IN / en-IN / ta-IN).
- Voice output via Android `TextToSpeech` with male/female pitch/voice selection.
- Gemini REST (auto-detects available models; `gemini-2.0-flash` is retired) for Hinglish/Hindi/Marathi/English chat + compact JSON actions.
- Memory: remembers facts and serious/friendly/normal mode locally in SharedPreferences.
- Multi-step commands: e.g. "Spotify par Man of Steel bajao" opens Spotify, searches, then tries to tap the result (no root/adb).
- Direct app launching for installed apps (`PackageManager` + fuzzy match, no browser redirect).
- Hardware/media: torch, volume, battery status, YouTube/Spotify search intents, WhatsApp draft intent.
- Built-in `AccessibilityService` for lock/back/home/recents/tap/scroll (no root/ADB/Shizuku).

## Build APK (GitHub Actions)
1. Push this project to a GitHub repo (branch `main`).
2. Open GitHub → Actions → **Build Ultron Debug APK**.
3. Download artifact `UltronApp-debug-apk` containing `app-debug.apk`.

## After install
- Open app → Settings → paste your Gemini API key.
- Grant microphone permission.
- For screen actions (lock/tap/scroll/back/home), enable: **Settings > Accessibility > Ultron Android Automation**.
