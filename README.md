# Aether

Cinematic holographic AI Core Android app (`com.aether.app`, minSdk 26, targetSdk 34) built with Kotlin, custom Canvas HUD views, OkHttp, native `SpeechRecognizer`, and ElevenLabs / Android TTS.

## Highlights
- **Full-Screen Holographic AI Core (`#03060E`)**: Centered rotating holographic orb (`AetherOrbView`) with counter-rotating telemetry rings, radial HUD ticks, live voice amplitude reaction, Electric Blue/Cyan (`SYSTEM ONLINE`) glow, and Fiery Orange/Gold (`LISTENING...`, `THINKING...`, `SPEAKING...`) energy mode.
- **On-Demand Hidden Slide-Up Chat Sheet**: Minimal dock with centered glowing Mic and Keyboard/Chat toggle. Opens via the Chat button or voice (`"chat box open karo"`, `"chat kholo"`, `"open chat"`), and closes via swipe-down or voice (`"chat band karo"`).
- **Gemini Brain + ElevenLabs TTS**:
  - Gemini REST: `https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash-lite:generateContent?key=API_KEY`
  - ElevenLabs TTS: `https://api.elevenlabs.io/v1/text-to-speech/{voice_id}` (`eleven_flash_v2_5`), with automatic fallback to Android `TextToSpeech`.
- **Permanent Key Persistence**: Enter Gemini API Key, ElevenLabs API Key, and Voice ID once in Settings (saved permanently in `SharedPreferences`), or pre-fill `DEFAULT_GEMINI_API_KEY`, `DEFAULT_ELEVENLABS_API_KEY`, and `DEFAULT_VOICE_ID` at the top of `app/src/main/java/com/aether/app/MainActivity.kt` before building.

## Build
Push to `main` to trigger `.github/workflows/build.yml` (artifact: `aether-debug-apk`), or run locally:
```bash
gradle assembleDebug
```
