# Glidewish for Android

Glidewish is a standalone Android voice and text assistant. During a session it streams microphone audio and privacy-filtered screen frames to Gemini 4 Live and uses Android Accessibility to tap, swipe, type and navigate on the user's behalf. The phone needs internet access during a session. A computer is only needed to build and install the APK; at runtime there is no ADB, Shizuku, root or PC dependency.

Glidewish uses standard Android APIs and is not tied to a specific phone brand. The [Gradle settings](settings.gradle.kts) include only the active `:app` module.

## What you need

- A Windows, macOS or Linux PC with Android Studio (or Android SDK Platform 37 and JDK 17) only to **build** the APK.
- Android 8.0+ phone (API 26+; Android 13+ recommended for the notification Stop action and current permission prompts).
- A Gemini API key from [Google AI Studio](https://aistudio.google.com/) with access to `gemini-4-live`. Enter it in the app; it is encrypted with Android Keystore on the device and is never in this folder.

## Build and install

Install Android SDK Platform 37. From PowerShell in the `android` directory, adjust these paths for your installation:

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

Run unit tests with:

```powershell
.\gradlew.bat testDebugUnitTest
```

Run the Android lint checks with `.\gradlew.bat lintDebug`.

## First run on the phone

1. Open **Glidewish**.
2. Paste your Gemini API key and tap **Save key**.
3. Tap **Enable** on **Screen control** and turn on **Glidewish screen control** in Accessibility settings.
4. Allow **Microphone**.
5. Allow **Floating controls** (Display over other apps). This enables the movable Stop pill, captions, gesture pointer and local confirmation prompts. Allow **Notifications** (Android 13+) for the live session notification with its **Stop** action.
6. Under **Voice & visual feedback**, choose **Show gesture pointer**, **Show captions** and **Speak replies** as desired.
7. Review **Privacy & safety** before starting. Keep **Allow private browsing** off and **Confirm risky actions** on for the default safeguards.
8. Tap **Start voice session** and follow Android's screen-sharing prompts. Try asking Glidewish to open Calculator and work out 18 percent of 240, or ask "What's on my screen?".

Screen sharing is requested again each time a session starts. End a session with **Stop session** in the app, the floating controls, or the notification's **Stop** action.

## Using Glidewish

- **Floating controls:** The floating pill sits over other apps. Tap it to stop the session, drag it to move it, or hold it for **Mic** (mute/unmute) and **Aa** (type a command). The extra controls close after five seconds. The pill moves out of the way while Glidewish acts so it does not intercept taps meant for app controls underneath. **Preview controls** lets you try the overlay without recording or sending anything.
- **Gesture pointer:** A rounded white arrow points to taps and follows swipes and scrolling. Use **Preview pointer** to check it before a session.
- **Captions:** Optional small black pills with white text. They show near the last action, move away from controls and the keyboard, are not touchable, and disappear automatically. A caption can be hidden when the screen has no clear space.
- **Speech behavior:** Glidewish stays silent while executing steps. Tiny action confirmations such as "Done." or "Opened Chrome." are shown as captions only. Real answers to questions, clarifications, safety confirmations and failures are spoken when **Speak replies** is on. Turn **Speak replies** off for silent mode, where replies appear only as captions if captions are on.
- **Session panels:** **Chat** shows the current conversation text, **Activity** shows session events, and **History** can optionally keep the start time and duration of the last 10 sessions on this device. History is off by default, stores no chats or recordings, and turning it off clears the saved entries.
- **Capabilities:** Glidewish can operate ordinary apps, Settings, quick settings tiles, the notification shade, text fields and formatting toolbars, and browser or app screens. It uses `get_ui_tree` for crowded screens and labeled controls, verifies results from fresh screenshots and tool feedback, avoids duplicate taps and toggle flips, and can remove a named app from Android Recents with `close_recent_task`.

## Connection errors

- The client connects to `https://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent` and lets OkHttp upgrade it to a WebSocket. OkHttp rejects literal `wss://` URLs; the client therefore builds an `https` URL.
- `API key rejected by Gemini (HTTP 400/401/403): ...` — the key is invalid, restricted or lacks the Generative Language API. Make a fresh key in Google AI Studio and paste it again (spaces, line breaks, quotes and zero-width characters are stripped automatically).
- `Gemini 4 Live (models/gemini-4-live) was not found for this key (HTTP 404): ...` — the key's project does not have access to `gemini-4-live`.
- `Gemini rate limit reached (HTTP 429). Wait a moment and try again.` — wait and retry.
- `Session closed (code ...): ...`, `Gemini error: ...` or `Connection failed (HTTP ...)` — the server closed the connection or the network failed; the reason appears in the Session card and Activity panel.

## Source guide

Start in the [app package](app/src/main/java/com/glidewish/app).

| Area | Responsibility |
| --- | --- |
| `MainActivity.kt`, `SessionDetails.kt`, `settings/` | Compose setup, permissions, preferences, encrypted API key storage and session panels |
| `service/` | Session lifecycle, MediaProjection screen capture, frame privacy gate and tool execution |
| `audio/`, `live/` | Microphone input, playback and Gemini Live WebSocket communication |
| `agent/` | Tool declarations, system prompt, speech policy, navigation, task safety, loop guards and privacy rules |
| `access/` | Reading visible controls, performing accessibility actions and inspecting screen privacy |
| `overlay/` | Floating controls, gesture pointer, captions, caption placement and local confirmation prompts |
| `session/` | In-app session state bus and optional on-device session time history |
| `util/` | Normalized coordinate conversion and visual frame difference checks |

Unit tests live in [app/src/test](app/src/test) and cover the pure logic: loop/duplicate guards, reply speech policy, privacy rules, capture privacy transitions, navigation and task safety, chat checks, caption placement, pointer strokes, session handoff/history, coordinate conversion, visual diffing and the Gemini Live URL builder.

## Privacy and safety

During a session, microphone audio, screen frames and requested UI information can reach Gemini. Stop the session before handling sensitive information.

- **Always protected:** Glidewish blocks detected password, banking and verification screens. It masks the keyboard and sensitive notification cards before JPEG encoding, omits protected content from the UI tree, and pauses screen sharing when it detects sensitive content it cannot isolate. If the active app window cannot be read, the screen is withheld.
- **Allow private browsing** defaults to off. It applies only to detected browser incognito/private tabs; regular browsing stays available. Credential and banking protections remain on.
- **Ordinary content is not treated as private:** A whole screen is hidden only for protected apps, password/OTP/PIN fields, explicit credential or verification prompts, or a browser's actual incognito/private state. Ordinary labels such as "New Private tab" shortcuts (including Brave's home-screen widget and Chrome's normal New Tab Page button), "Postal/PIN code 400001", "Error code 404", "Promo code", order numbers or lone 5–8 digit numbers do not hide the screen. Sensitive notification cards and notification text are masked individually instead of hiding the entire notification shade. Inactive system windows without a readable accessibility root are ignored; a null active app root still fails closed.
- **Returning from a private screen:** When a real private screen closes, Glidewish tells the model that screen sharing resumed so it does not keep describing the next normal screen as private.
- **Local approvals:** A local approval covers one matching final dialog in the same app. Changed details, expired approvals and ambiguous prompts do not inherit it. Android and other apps retain their own confirmations.
- **Confirm risky actions** defaults to on. Taps on Send, Buy, Pay, Delete, Call, Transfer, Uninstall and similar buttons ask once per action. Check the target and scope in the local prompt before allowing it. If the prompt cannot be displayed, the action is blocked.
- **Key storage:** The Gemini API key is encrypted with Android Keystore, and app backup/device transfer is disabled. Keep keys out of source files, builds and bug reports.

## Limits

- The local privacy classifier is heuristic (accessibility signals, package-name hints and keywords). It fails closed for the active app window when it cannot inspect it, but a sensitive screen with none of those signals can still be seen unless the user leaves it.
- Browser private-tab detection depends on what the browser exposes to Accessibility. Chrome's normal New Tab Page shortcut is ignored, but Chrome may not expose an incognito indicator on arbitrary pages inside a private tab, so private browsing detection is best-effort there.
- Rapidly tapping through a sensitive screen may briefly show a page before the next frame refresh; the local action block applies at the moment a tool runs.
- The risky-action list is keyword based; novel button labels may not trigger the overlay, though the model is instructed to confirm verbally.
- Some apps block screenshots (`FLAG_SECURE`); those frames appear black.
- `type_text` uses Accessibility `ACTION_SET_TEXT` first and clipboard paste as a fallback; some custom text fields may reject both.
- The API key is stored on the device only, but it is still a client-side key. For a public release, use a backend proxy or ephemeral token instead.
