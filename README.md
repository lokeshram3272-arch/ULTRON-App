# Aether

Sleek, futuristic dark-mode Android AI HUD & Assistant (`com.aether.app`, minSdk 26, targetSdk 34) built with Kotlin, Views/XML, and OkHttp.

## Features
- **Interactive AI Core HUD**: Deep `#050811` space-dark backdrop (`AetherHudBackdropView`), interactive 3D-like counter-rotating orb (`AetherOrbView`) that speeds up while thinking, status chips (`AETHER CORE`, `NEURAL LINK • ONLINE`), and cyan-to-violet `"AETHER"` gradient title.
- **Quick Action Dashboard**: Dark glassmorphism quick-command cards with glowing cyan/blue/violet borders (`Ask Anything`, `Code Helper`, `Daily Planner`, `Store Manager`) when starting a session.
- **In-App Settings (`SharedPreferences`)**: Tap the Settings gear icon in the top bar to paste and save your Gemini API key locally — no hardcoded key needed.
- **Floating Glassmorphism Input Dock**: Focus-reactive neon border glow and pulsing Send button.
- **Direct Gemini REST Brain**: Connects asynchronously via OkHttp to:
  `https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash-lite:generateContent?key=API_KEY`
  with smooth slide+fade message animations, `"Soch raha hoon..."` loading indicator, and clear error bubbles.

## Build
Push to `main` to build automatically via `.github/workflows/build.yml` (artifact: `aether-debug-apk`), or run locally with Gradle:
```bash
gradle assembleDebug
```
