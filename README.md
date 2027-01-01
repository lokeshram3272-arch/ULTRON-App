# Aether

Sleek, futuristic dark-mode Android AI assistant (`com.aether.app`, minSdk 26, targetSdk 34) built with Kotlin, Views/XML, and OkHttp.

## Features
- **Futuristic Dark UI**: Deep `#070B14` dark background, animated glowing cyan-blue `AetherOrbView` header orb, cyan-to-indigo gradient `"AETHER"` title, blue-indigo user bubbles, `#131C31` bordered bot bubbles, and rounded bottom input bar.
- **Direct Gemini API Brain**: Connects directly via OkHttp to:
  `https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash-lite:generateContent?key=API_KEY`
- **Multi-turn Async Chat**: Executes network calls on background threads, updates the chat UI smoothly on the main thread with an animated `"Soch raha hoon..."` loading indicator, and shows clear error messages in chat if an API call fails.

## Setup
1. Open `app/src/main/java/com/aether/app/MainActivity.kt`.
2. Replace `"PASTE_YOUR_GEMINI_API_KEY_HERE"` in `GEMINI_API_KEY` at the top of the file with your Gemini API key.
3. Build locally:
   ```bash
   gradle assembleDebug
   ```
   Or push to `main` to build the debug APK automatically via `.github/workflows/build.yml` (artifact: `aether-debug-apk`).
