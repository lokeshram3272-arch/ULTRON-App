# Ultron

Cinematic Red Cybernetic AI HUD Android app (`com.aether.app`, minSdk 26, targetSdk 34) built with Kotlin, high-res animated `ultron.png` portrait, live crimson ECG waveform, OkHttp, native `SpeechRecognizer`, and ElevenLabs / Android TTS.

## Highlights
- **AMOLED Pitch-Black & Crimson HUD (`#000000` / `#050507`)**: Centered high-res `ultron.png` blended seamlessly with a soft dark radial vignette, faint idle breathing (`1.0x -> 1.03x`), and intense pulsing crimson/amber aura & bright eye pulse during Listening, Thinking, and Speaking.
- **Live ECG Waveform & Mode Pills**: Dancing red ECG/heartbeat audio waveform directly below the portrait, live status/subtitle line, `VISION MODE` and `PILOT MODE` toggles, and edge HUD stats (Clock, Battery %, `ULTRON // ONLINE`).
- **On-Demand Slide-Up Chat Sheet**: Minimal bottom dock with glowing red Mic and Chat/Keyboard toggle. Opens via icon tap or voice (`"chat box open karo"`, `"chat kholo"`, `"open chat"`), and closes via swipe-down or `"chat band karo"`.
- **Gemini Brain + ElevenLabs TTS + Permanent Keys**:
  - Gemini REST (`gemini-3.5-flash-lite`) + ElevenLabs TTS (`eleven_flash_v2_5`) with Android `TextToSpeech` fallback.
  - Permanent `SharedPreferences` storage via Settings dialog or pre-filled `DEFAULT_GEMINI_API_KEY`, `DEFAULT_ELEVENLABS_API_KEY`, and `DEFAULT_VOICE_ID` constants at the top of `MainActivity.kt`.

## Build
Push to `main` to trigger `.github/workflows/build.yml` (artifact: `ultron-debug-apk`), or run locally:
```bash
gradle assembleDebug
```
