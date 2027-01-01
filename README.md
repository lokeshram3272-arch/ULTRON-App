# Aether

Cinematic Red Cybernetic AI HUD Android app (`com.aether.app`, minSdk 26, targetSdk 34) built with Kotlin, custom Canvas cybernetic HUD views, OkHttp, native `SpeechRecognizer`, and ElevenLabs / Android TTS.

## Highlights
- **AMOLED Red Cybernetic HUD (`#050507`)**: Pitch-black AMOLED theme with crimson/scarlet neon (`#FF1E2D`, `#FF4D4D`) and amber (`#FF9100`) highlights, edge HUD telemetry (Clock, Battery %, `AETHER // ONLINE`), and `VISION MODE` / `PILOT MODE` toggle pills.
- **Animated Talking Cybernetic Mask & Live ECG Waveform**: Custom Canvas cybernetic mask (`AetherCyberFaceView`) with glowing red/amber visor eyes that breathe softly when online and pulse intensely when listening/speaking, paired with a live dancing red ECG audio waveform (`AetherWaveformView`).
- **On-Demand Hidden Slide-Up Chat Sheet**: Minimal bottom dock with centered glowing red Mic and Chat/Keyboard toggle. Slides up via button tap or voice (`"chat box open karo"`, `"chat kholo"`, `"open chat"`), and dismisses via swipe-down or `"chat band karo"`.
- **Gemini Brain + ElevenLabs TTS + Permanent Keys**:
  - Gemini REST (`gemini-3.5-flash-lite`) + ElevenLabs TTS (`eleven_flash_v2_5`) with Android `TextToSpeech` fallback.
  - Permanent `SharedPreferences` storage via Settings dialog or pre-filled `DEFAULT_GEMINI_API_KEY`, `DEFAULT_ELEVENLABS_API_KEY`, and `DEFAULT_VOICE_ID` constants at the top of `MainActivity.kt`.

## Build
Push to `main` to trigger `.github/workflows/build.yml` (artifact: `aether-debug-apk`), or run locally:
```bash
gradle assembleDebug
```
