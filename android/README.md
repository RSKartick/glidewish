# Glidewish for Android

Glidewish is a standalone Android voice and text assistant. During a session it streams microphone audio and privacy-filtered screen frames to Gemini 4 Live and uses Android Accessibility to tap, swipe, type and navigate on the user's behalf. The phone needs internet access during a session. A computer is only needed to build and install the APK; at runtime there is no ADB, Shizuku, root or PC dependency.

Glidewish uses standard Android APIs and is not tied to a specific phone brand. The [Gradle settings](settings.gradle.kts) include only the active `:app` module.

The [control design](CONTROL_DESIGN.md) describes early app opening from speech, screen annotations, the floating status capsule, and how Glidewish verifies Android controls.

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
5. Allow **Floating controls** (Display over other apps). This enables the movable Stop pill, captions and gesture pointer. Allow **Notifications** (Android 13+) for the live session notification with its **Stop** action.
6. Under **Voice & visual feedback**, choose **Show gesture pointer**, **Show captions** and **Speak replies** as desired.
7. Review **Privacy & safety** before starting. Keep **Allow private browsing** off for the default safeguards. Optionally list private app package names under **Private apps**; they are hidden from Gemini and cannot be opened by tools. Set **End session after idle minutes** if you want sessions to end automatically (default 5, 0 disables).
8. Tap **Start voice session** and follow Android's screen-sharing prompts. Try asking Glidewish to open Calculator and work out 18 percent of 240, or ask "What's on my screen?".

Screen sharing is requested again each time a session starts. End a session with **Stop session** in the app, the floating controls, or the notification's **Stop** action. Turning the screen off and the optional idle timeout end the session automatically.

## Using Glidewish

- **Floating controls:** Tap the floating pill to stop the session or drag it to move it. Hold it for **Pause**, **Mic**, and **Aa**. Pause stops new controls and suspends screen sharing and listening. Resume waits for a new request. Open **Aa** to stop the current task and type a new command without ending the session. Pause and Stop are also available in the session notification when the pill moves out of the way. **Preview controls** lets you try the overlay without recording or sending anything.
- **Gesture pointer:** A rounded white arrow points to taps and follows swipes and scrolling. Use **Preview pointer** to check it before a session.
- **Captions:** Optional small black pills with white text. They show near the last action, move away from controls and the keyboard, are not touchable, and disappear automatically. A caption can be hidden when the screen has no clear space.
- **Speech behavior** - Speak replies controls normal replies. Gemini always speaks approval questions.
- **Session panels:** **Chat** shows the current conversation text, **Activity** shows session events, and **History** can optionally keep the start time and duration of the last 10 sessions on this device. History is off by default, stores no chats or recordings, and turning it off clears the saved entries.
- **Capabilities:** Glidewish can operate ordinary apps, Settings, quick settings tiles, the notification shade, text fields and formatting toolbars, and browser or app screens. It uses `get_ui_tree` for crowded screens and labeled controls, verifies results from fresh screenshots and tool feedback, avoids duplicate taps and toggle flips, and can remove a named app from Android Recents with `close_recent_task`. `set_toggle` matches quick-settings tile names in English and Hindi (for example `वाईफ़ाई` finds a Wi-Fi tile and `wifi` finds `वाईफ़ाई`), and `tap_text` allows two-character CJK queries (Han, Hiragana/Katakana, Hangul) to match as substrings.
- **Observed control IDs:** `get_ui_tree` numbers the visible, actionable controls it can see. `tap_control` taps one exact ID from that list; an ID is valid only for the latest observation, and the same window, node, label and bounds must still resolve before input. Use it for duplicate labels, unlabeled icons or when a text tap failed; read the tree again if the screen changed.
- **Permission dialogs:** `handle_permission` chooses a visible option in an Android runtime-permission dialog (`ONCE`, `WHILE_USING`, `ALLOW` or `DENY`). When the user's request explicitly names a matching visible choice, that request authorizes the choice and the extra local review question is skipped; the proposed choice must match the named one. Otherwise the visible choice is reviewed with the user first; when a one-time option is offered, only that option or Deny passes that review. The Android dialog must advance and stay changed before success is reported; no input is sent if the request or screen changes while the choice is pending. Screen sharing and device security settings are outside this tool.
- **Screen guidance:** `annotate_screen` draws temporary `CIRCLE`, `ARROW`, `UNDERLINE` or `NOTE` marks, anchored either to a current observed `control_id` or to normalized coordinates on the fresh screenshot. `point_at` shows a brief highlight at a normalized point, and `clear_annotations` removes marks immediately. These tools only draw on a touch-through overlay and never dispatch a tap.
- **Screen marks:** at most 6 marks are kept at once and a batch expires 10 seconds after the last new mark. Marks are cleared on navigation, scrolling, a privacy block, pause/cancel and session stop.
- **Drawing on a canvas:** for an explicit drawing request, `draw_on_canvas` dispatches up to 8 pen strokes of 2 to 48 normalized points each to a clearly identifiable accessible drawing canvas. Each stroke is checked against the canvas bounds, visible controls, covering windows and privacy masks before input, and Glidewish inspects the new image before reporting success. It does not tap controls.
- **Label matching:** `tap_text` compares labels after case, accent, diacritic and Unicode compatibility folding, so `Café` matches `cafe` and full-width text matches ASCII. Short CJK queries of two or more characters can match as substrings, while short Latin queries such as `in` still do not match `Sign in` or `Invite`. Real clickable controls rank above static text, self-clickable controls above labelled containers, switches above helper rows and compact controls above large containers. Equally ranked matches are flagged as ambiguous rather than guessed, and each match carries a coarse confidence score.

## Connection errors

- The client connects to `https://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent` and lets OkHttp upgrade it to a WebSocket. OkHttp rejects literal `wss://` URLs; the client therefore builds an `https` URL. The API key is sent in the `x-goog-api-key` request header, never in the URL or logs.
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
| `agent/` | Tool declarations, system prompt, speech policy, navigation, task safety, loop guards, privacy rules and the local `SecurityPolicy.kt` tool gate |
| `access/` | Reading visible controls, performing accessibility actions, label matching (`LabelMatch.kt`), localized toggle names (`ToggleNames.kt`), mark geometry (`MarkGeometry.kt`) and inspecting screen privacy |
| `overlay/` | Floating controls, gesture pointer, captions and caption placement |
| `session/` | In-app session state bus and optional on-device session time history |
| `util/` | Normalized coordinate conversion and visual frame difference checks |

Unit tests live in [app/src/test](app/src/test) and cover the pure logic: loop/duplicate guards, reply speech policy, privacy rules, the local security policy and tool gate, risky-action detection, capture privacy transitions, navigation and task safety, chat checks, caption placement, pointer strokes, label matching (`LabelMatchTest`), localized toggle names (`ToggleNamesTest`), mark geometry (`MarkGeometryTest`), session handoff/history, coordinate conversion, visual diffing and the Gemini Live URL builder.

## Privacy and safety

During a session, microphone audio, screen frames and requested UI information can reach Gemini. Stop the session before handling sensitive information.

- **Always protected:** Glidewish blocks detected password, banking and verification screens, plus Aadhaar/PAN numbers, Luhn-valid card numbers, API keys and OTP wording. It masks the keyboard and sensitive notification cards before JPEG encoding, omits protected content (and any node touching a mask) from the UI tree, and pauses screen sharing when it detects sensitive content it cannot isolate. If the active app window cannot be read, if a privacy scan is truncated, or if the screen geometry changes, the screen is withheld (a black frame is sent instead). User-listed private apps are always protected and blocked from opening. The Gemini API key field uses a password keyboard with autocorrect off, and typed text uses a sensitive clipboard entry that is cleared after pasting.
- **Local tool gate (prompt-injection defense):** No prompt wording can make a model injection-proof, so every tool call is also checked in Kotlin on the phone before it runs. Screenshots, UI trees, notifications and tool results are treated as untrusted data; only the user's voice or typed command authorizes action. A tool call with no active user request is blocked (read-only `wait`/`get_ui_tree` stay available). The gate resolves the real control, focused field, toggle or URL and checks:
  - **Hard blocks:** gestures, typing or Enter inside Glidewish's own UI; fuzzy `tap_text` that lands on a risky control (for example `sen` matching Send); ambiguous risky or sensitive-screen targets.
  - **Confirm chat actions** in Privacy & safety defaults to off. Direct requests to send a verified text draft or delete a selected WhatsApp message for me can run immediately. Turn it on to require voice approval. Attachments, deletion for everyone, ambiguous requests and additional risk checks still need confirmation.
  - **Local confirmation:** apart from those chat exceptions, risky controls (Send, Buy, Pay, Delete, Call, Transfer, Uninstall, Allow, Continue, Share, Book, Reset and similar, including Hindi labels); double taps, long presses and tap-like swipes on risky controls; sliders starting on Pay/Send; unlabeled icon buttons in banking, payment, wallet, installer, vending or permission apps; URLs or address-bar typing whose host/query was not spoken by the user (search queries must use only words from the request); Enter outside a search field; `set_toggle` for anything other than known SystemUI quick tiles; more than 40 screen-changing actions in one request (one confirmation grants a fresh batch for the same request instead of prompting again for every later action); and outbound actions while speaker media is playing without headphones. Glidewish reads the request and pending action aloud. After approval the same resolved target is verified again before acting.
  - **Voice response** - After the question ends, say **yes**, **go ahead**, or **do it** to approve or **no** or **cancel** to stop. Ambiguous replies and silence cancel.
- **Allow private browsing** defaults to off. It applies only to detected browser incognito/private tabs; regular browsing stays available. Credential and banking protections remain on.
- **Ordinary content is not treated as private:** A whole screen is hidden only for protected apps, password/OTP/PIN fields, explicit credential or verification prompts, or a browser's actual incognito/private state. Ordinary labels such as "New Private tab" shortcuts (including Brave's home-screen widget and Chrome's normal New Tab Page button), "Postal/PIN code 400001", "Error code 404", "Promo code", order numbers or lone 5–8 digit numbers do not hide the screen. Sensitive notification cards and notification text are masked individually instead of hiding the entire notification shade. Inactive system windows without a readable accessibility root are ignored; a null active app root still fails closed.
- **Returning from a private screen:** When a real private screen closes, Glidewish tells the model that screen sharing resumed so it does not keep describing the next normal screen as private.
- **Local approvals:** A local approval covers one matching final dialog in the same app. Changed details, expired approvals and ambiguous prompts do not inherit it. Android and other apps retain their own confirmations.
- Gemini Live asks the question and transcribes the answer in the current session. Glidewish checks the spoken reply locally and revalidates the target. Voice approval does not authenticate the speaker.
- **Key storage:** The Gemini API key is encrypted with Android Keystore, and app backup/device transfer is disabled. Keep keys out of source files, builds and bug reports.

## Limits

- The local privacy classifier is heuristic (accessibility signals, package-name hints and keywords). It fails closed for the active app window when it cannot inspect it, but a sensitive screen with none of those signals can still be seen unless the user leaves it or lists the app under **Private apps**.
- Browser private-tab detection depends on what the browser exposes to Accessibility. Chrome's normal New Tab Page shortcut is ignored, but Chrome may not expose an incognito indicator on arbitrary pages inside a private tab, so private browsing detection is best-effort there.
- Rapidly tapping through a sensitive screen may briefly show a page before the next frame refresh; the local action block applies at the moment a tool runs. A screen rotation sends a black frame and realigns capture, masks and coordinates.
- Detection of risky controls depends on their exposed labels and context. New or ambiguous labels can be missed.
- Nearby voices and recordings can imitate a spoken reply. Voice approval does not identify the speaker. Use a private environment and pause media playback.
- The Live connection does not auto-reconnect after the server ends or drops a session; Glidewish shows the reason and you can start a new session.
- Some apps block screenshots (`FLAG_SECURE`); those frames appear black.
- `type_text` uses Accessibility `ACTION_SET_TEXT` first and clipboard paste as a fallback; some custom text fields may reject both.
- The API key is stored on the device only, but it is still a client-side key. For a public release, use a backend proxy or ephemeral token instead.
