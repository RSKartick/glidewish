# Glidewish for Android

Glidewish connects microphone audio, screen frames and Android accessibility actions to Gemini 4 Live. The phone needs internet access during a session. A computer is only needed to build the APK.

The [Gradle settings](settings.gradle.kts) include only `:app`. The experimental `voice/` directory is outside the active build. See the [repository guide](../README.md) for local checks and the earlier Python experiment.

## What you need

- A Windows/Mac/Linux PC with Android Studio only to **build** the APK.
- Android 8.0+ phone (Android 13+ recommended). The app runs entirely on the phone after install.
- A Gemini API key from [Google AI Studio](https://aistudio.google.com/) with `gemini-4-live` access. Enter it in the app; it is encrypted with Android Keystore on the device. It is never in this folder.

## Build and install

Install Android SDK Platform 37. From PowerShell in the `android` directory, adjust these paths for your installation.

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
.\gradlew.bat assembleDebug
```

APK output: `app\build\outputs\apk\debug\app-debug.apk`

With a phone connected over USB (debugging only — the app does not need USB at runtime):

```powershell
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

Or open the `android` folder in Android Studio and press Run.

Run unit tests with `.\gradlew.bat testDebugUnitTest`.

## First run on the phone

1. Open **Glidewish**.
2. Paste your Gemini API key and tap **Save key**.
3. Tap **Enable** on **Screen control** and turn on **Glidewish screen control** in Accessibility settings.
4. Allow **Microphone**.
5. Enable **Floating controls** for the session controls, captions, gesture pointer and local confirmation prompts. Allow **Notifications** for the notification controls.
6. Under **Voice & visual feedback**, choose **Show gesture pointer**, **Show captions** and **Speak replies** as desired.
7. Review **Privacy & safety** before starting. Leave **See private screens** off and **Confirm risky actions** on for the default safeguards.
8. Tap **Start voice session** and follow Android's screen-sharing prompts. Try asking Glidewish to open Calculator and work out 18 percent of 240.

Use **Stop session** in the app, the floating controls or the notification's **Stop** action to end the session.

## Floating controls

Use **Preview controls** to try the overlay without recording. Tap the square to stop, drag it to move it, or hold it for microphone and typing controls. The extra controls close after five seconds. Captions move toward the most recent gesture and prefer open space away from text, controls and the keyboard. They may disappear when there is no room.

## Troubleshooting connection errors

- The client connects to `https://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent` and lets OkHttp upgrade it to a WebSocket (`wss`). OkHttp's `HttpUrl` rejects literal `wss://` URLs with `null` — the earlier "Invalid API endpoint" error was caused by that, before any request was sent.
- `API key rejected by Gemini (HTTP 400/403): ...` — the key is invalid, restricted or lacks the Generative Language API; make a fresh key in Google AI Studio and paste it again (spaces, line breaks, quotes and zero-width characters are stripped automatically).
- `Gemini 4 Live (models/gemini-4-live) was not found for this key (HTTP 404): ...` — the key's project does not have access to `gemini-4-live`.
- `Gemini rate limit reached (HTTP 429)` — wait and retry.
- `Session closed (code ...): ...` or `Gemini error: ...` — the server closed the session after setup; the reason is shown in the Session card.

## Source guide

Start in the [app package](app/src/main/java/com/glidewish/app).

| Area | Responsibility |
| --- | --- |
| `MainActivity.kt`, `settings/` | Compose setup, permissions, preferences and API key storage |
| `service/` | Session lifecycle, screen capture and action coordination |
| `audio/`, `live/` | Microphone input, playback and Gemini Live communication |
| `agent/` | Tool definitions, prompts, navigation, risk checks and duplicate detection |
| `access/` | Reading visible controls and performing accessibility actions |
| `overlay/` | Floating controls, gesture pointer, captions and confirmation prompts |

## Privacy and safety

During a session, microphone audio, screen frames and requested UI information can reach Gemini. Stop the session before handling sensitive information.

- **Always protected** blocks detected credentials, authentication and banking screens. Glidewish masks the keyboard and sensitive notification cards before JPEG encoding and omits protected nodes from the UI tree. When it detects sensitive content that cannot be isolated, it withholds the screen.
- **Allow private browsing** defaults to off. It only applies to detected private tabs. The old blanket opt-in has no effect.
- A local approval can cover one matching final dialog in the same app. Changed details, expired approvals and ambiguous prompts do not inherit it. Android and other apps retain their own confirmations.
- **Confirm risky actions** defaults to on. Check the target and scope in the local prompt before allowing an action. If a required prompt cannot be displayed, the action is blocked.
- The device stores the API key using Android Keystore. Keep keys out of source files, builds and bug reports.

## Limits

- The local privacy screen classifier is heuristic (accessibility signals + package-name hints + keywords). It errs toward hiding; anything it cannot inspect is treated as private. A screen with none of those signals could still be seen unless the user leaves it.
- Rapidly tapping through a sensitive screen may briefly show a page before the next frame refresh; the local action block applies at the moment the tool runs.
- The risky-action list is keyword based; novel button labels may not trigger the overlay, though the model is instructed to confirm verbally.
- Some apps block screenshots (`FLAG_SECURE`); those frames appear black.
- `type_text` uses Accessibility `ACTION_SET_TEXT` first and clipboard paste as fallback; some custom text fields may reject both.
- The API key is stored on the device only, but it is a client-side key. For a public release, use a backend proxy/ephemeral token instead.
