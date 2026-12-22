# UltronApp

Modular Android Kotlin assistant skeleton (package `com.ultron.app`, minSdk 26, targetSdk 34).

## Modules
1. `AppLauncher.kt` - scans/opens installed launcher apps.
2. `DeviceController.kt` - torch/brightness/volume controls.
3. `MemoryManager.kt` - local JSON/SharedPreferences memory.
4. `MediaEditor.kt` - media editing pipeline hook.
5. `FreeMediaModels.kt` - Pollinations image URL + video hook.
6. `CallHandler.kt` - call state awareness + SMS/WhatsApp helper.
7. `FileManager.kt` - list/search/rename files.
8. `SocialAutomation.kt` - NotificationListenerService skeleton.
9. `UltronVoiceService.kt` - foreground SpeechRecognizer service (continuous loop).
10. `CodingAgent.kt` - Gemini REST coding assistant interface.
11. `ProjectBuilder.kt` - local template generator + GitHub push hook.
12. `MeetingManager.kt` - alarm/timer/calendar helpers.

All modules are wired through `CommandRouter.kt`.

## Build locally
```bash
cd UltronApp
gradle assembleDebug
```

## GitHub Actions
Workflow: `.github/workflows/build.yml` builds debug APK and uploads artifact `ultron-debug-apk`.

## Notes
- Grant microphone + notification permissions for voice mode.
- Enable notification access manually for `SocialAutomation`.
- `WRITE_SETTINGS` is requested via system settings when brightness is changed.
- `SpeechRecognizer` availability/behavior depends on device speech services.
