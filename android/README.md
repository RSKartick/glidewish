# Glidewish for Android

A standalone, on-phone voice assistant inspired by OpenAI Skydive and the Android ports (Joyride, Droiddive, Skyphone).

No PC, ADB, Shizuku or root is needed to use the app. The Android app:

- listens to you through the microphone and works mostly silently, with optional short captions and an optional "Speak replies" voice (Gemini 4 Live audio),
- sees the phone screen through MediaProjection (JPEG frames at up to ~1.5 FPS, 1440 px long side, `MEDIA_RESOLUTION_HIGH`, with private screens hidden by default),
- asks for local Allow once / Cancel confirmation before risky taps (Send, Buy, Pay, Delete, Call, …),
- reads the accessibility tree on demand across visible windows (app, notification shade, quick settings, dialogs, toolbars above the keyboard; password values redacted),
- acts through an Android AccessibilityService: tap, long press, double tap, pinch zoom, swipe/drag, scroll (repeatable), scroll to edge (TOP/BOTTOM/START/END), tap text, set quick-settings toggles ON/OFF reliably (`set_toggle`), type/clear text, system/status keys (Back, Home, Recents, Notifications, Quick settings, Dismiss shade, Power menu, Split screen, Lock screen, Screenshot, Media play/pause, Enter), media volume, open app, open URL.

The old Python/ADB agent in the repository root is still there as the earlier Phase 0 experiment. This `android/` app is the standalone direction.

## What you need

- A Windows/Mac/Linux PC with Android Studio (already installed on this PC) only to **build** the APK.
- Android 8.0+ phone (Android 13+ recommended). The app runs entirely on the phone after install.
- A Gemini API key from [Google AI Studio](https://aistudio.google.com/) with `gemini-4-live` access. Enter it in the app; it is encrypted with Android Keystore on the device. It is never in this folder.

## Build and install

From PowerShell in this folder:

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
5. Optionally allow **Floating stop pill** (quick stop overlay + risky-action confirmation + captions) and **Notifications**. For hard local safety confirmations, captions and the stop pill, allow "Display over other apps".
6. Review **Voice & captions**: "Show captions" shows a small two-line caption only while Glidewish replies and hides it after ~2 seconds; "Speak replies" can be turned off for silent mode where replies appear only as captions. "Speak replies" is on by default, but the assistant only speaks one short sentence (6 words or fewer) when a task is done.
7. Review **Privacy & safety**: "See private screens" is off by default; turn it on only if you want Glidewish to see password/banking/authenticator/private-browsing screens. "Confirm risky actions" is on by default.
8. Tap **Start voice session** and accept Android's screen-sharing prompt.
9. Switch to any app and talk, for example:
   - "Open Chrome and search for Skydive"
   - "Open the calculator and work out 18 percent of 240"
   - "Open Settings and turn on dark mode"
   - "Open WhatsApp and draft a message to..." (it asks before sending)
   - "Scroll to the top and refresh", "Open quick settings and turn on the flashlight"
   - "Go to the last home page", "Open notifications and clear them"
   - "Close this tab", "Play/pause the music", "Zoom in on the map"
   - "Open recents and close all apps"

Tap the floating pill, the notification's **Stop** action, or **Stop session** in the app to end the session. A session ends automatically if screen sharing stops.

## Troubleshooting connection errors

- The client connects to `https://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent` and lets OkHttp upgrade it to a WebSocket (`wss`). OkHttp's `HttpUrl` rejects literal `wss://` URLs with `null` — the earlier "Invalid API endpoint" error was caused by that, before any request was sent.
- `API key rejected by Gemini (HTTP 400/403): ...` — the key is invalid, restricted or lacks the Generative Language API; make a fresh key in Google AI Studio and paste it again (spaces, line breaks, quotes and zero-width characters are stripped automatically).
- `Gemini 4 Live (models/gemini-4-live) was not found for this key (HTTP 404): ...` — the key's project does not have access to `gemini-4-live`.
- `Gemini rate limit reached (HTTP 429)` — wait and retry.
- `Session closed (code ...): ...` or `Gemini error: ...` — the server closed the session after setup; the reason is shown in the Session card.

## How it works

- `service/VoiceAgentService.kt` — foreground service that owns the session (MediaProjection + microphone foreground service types).
- `live/GeminiLiveClient.kt` - raw WebSocket client for the Gemini Live API (`models/gemini-4-live`, `BidiGenerateContent` v1beta): setup with `mediaResolution: MEDIA_RESOLUTION_HIGH` and sliding-window context compression, 16 kHz PCM mic input, 24 kHz PCM audio playback chunks, JPEG video frames, input/output transcription, tool calls and tool responses.
- `access/GlidewishAccessibilityService.kt` — executes tools using accessibility nodes and `dispatchGesture`.
- `service/ScreenCapture.kt` - MediaProjection + ImageReader, downscaled to max 1440 px long side, JPEG quality 66, fresh frame min interval 650 ms.
- `audio/AudioIo.kt` — AudioRecord (16 kHz mono PCM, echo cancellation when available) and AudioTrack (24 kHz mono PCM, barge-in flush).
- `agent/ActionModels.kt` / `Prompts.kt` — tools declared to Gemini and safety-aware system prompt (including a guide for common phone tasks: scrolling/refresh, home pages, notification shade/quick settings, closing tabs, recents, dialogs, toggles, text actions and more).
- `agent/RiskyActions.kt` — keyword classifier for risky tap labels.
- `agent/ToolRepeatGuard.kt` — short-window duplicate guard so one voice command cannot run the same screen-changing action twice.
- `overlay/ConfirmOverlay.kt` — local Allow once / Cancel confirmation overlay for risky taps.
- `overlay/CaptionOverlay.kt` — small non-touchable live caption chip shown only while Glidewish replies; sits at the top-left when the keyboard is open (clear of the formatting toolbar) and just above the app's bottom tab area otherwise; auto-hides.
- `settings/AppSettings.kt` — private-screen opt-in, risky-action confirmation, caption and spoken-reply preferences.
- `MainActivity.kt` — Compose setup, permissions, screen-capture consent and live transcript/activity view.
- `settings/SecureStore.kt` — Android Keystore AES-GCM storage for the API key.

## Privacy and safety

Privacy-first defaults, with explicit opt-ins in the app under **Privacy & safety**:

- **Private screens are hidden by default.** While the session is running, Glidewish inspects the accessibility tree on-device and treats a screen as private when it contains a password/PIN/OTP/CVV/card-number/seed-phrase field, is from a known banking/wallet/password-manager/authenticator package (package name hints such as `bank`, `wallet`, `vault`, `authenticator`, `paypal`, `phonepe`, …), shows incognito/private-browsing indicators, or cannot be inspected. On a private screen:
  - Gemini receives only a black placeholder frame plus a one-time privacy notice — no screenshot, no UI text, and password values are never included in `get_ui_tree`.
  - Local actions (`tap`, `long_press`, `double_tap`, `pinch`, `swipe`, `scroll`, `scroll_to`, `tap_text`, `set_toggle`, `type_text`, `clear_text`, `get_ui_tree`, and content keys such as Enter) are blocked locally and return an explanation to the model. The privacy check covers every visible window (so an open shade cannot reveal a private app underneath). `open_app`, `open_url`, `press_key HOME` and system navigation/status keys (Back, Recents, Notifications, Quick settings, Dismiss shade, Power menu, Split screen, Lock screen, Screenshot, Media play/pause) still work so the assistant can move away from the private screen.
  - The app UI shows "Private screen hidden — screen not shared" in the session card.
- **See private screens** (off by default): the user can flip this switch to let Glidewish see and operate private screens too. The switch is highlighted as a warning when enabled, and the change takes effect immediately, even mid-session. Password field values are still redacted from `get_ui_tree`.
- **Confirm risky actions** (on by default): before a `tap` or `tap_text` whose visible label contains risky words (Send, Buy, Pay, Purchase, Checkout, Delete, Erase, Call, Dial, Transfer, Publish, Tweet, Uninstall, Place order, Log out, Sign out, …), a full-screen local overlay pauses the action and asks the user to tap **Allow once** or **Cancel**. Cancelled actions are reported back to the model with instructions not to retry. If the overlay permission is missing, the risky action is refused rather than silently allowed. The prompt still asks the assistant to get verbal confirmation first, so the user gets both a spoken and a local check. This toggle can be turned off by the user.
- **Model-level guardrails:** the system prompt requires verbal confirmation before sending messages, paying, deleting, calling, or changing account/security settings, forbids reading or repeating passwords/verification codes, and forbids guessing at hidden private screens.
- **Session transparency:** an ongoing notification with a Stop action, an optional floating stop pill, and the in-app Session card show when Glidewish is live. The process ends when screen sharing stops.
- **Local storage:** the Gemini API key is stored only on-device with Android Keystore AES-GCM. Transcripts/logs live in memory only and are not persisted.
- **Network:** while a session is active, microphone audio and visible screen frames go directly to Google's Gemini Live API. When private screens are hidden, those frames are replaced by a black placeholder before leaving the phone.

## Speed

- Microphone audio is streamed in 32 ms PCM chunks at 16 kHz with echo cancellation / noise suppression when available.
- Spoken replies use AudioTrack low-latency mode at 24 kHz, with immediate flush on barge-in.
- Screen frames refresh up to ~1.5 per second (650 ms minimum interval, 1440 px long side, JPEG quality 66) and the model is configured with `MEDIA_RESOLUTION_HIGH` so small icons and text are readable.
- After every action the service waits for the UI to settle (tap ~420 ms, swipe ~450 ms, app launch ~900 ms), pushes a fresh frame 320 ms later, and attaches grounded screen feedback to the tool result: foreground app, `screen_changed` (based on the accessibility UI tree and keyboard visibility), `visible_controls` (compact list of tap targets), and an explicit warning when the UI did not change so the model cannot claim a failed tap worked.
- **Typing works even when accessibility focus sits on a wrapper:** `type_text`/`clear_text` resolve the focused text field across every visible window, prefer a genuinely editable node over a focused container (for example vivo Notes focuses its `CustomScrollView` wrapping the `LinedEditText`), ignore extra non-app keyboard helper windows, and fall back to the visible editable field when the keyboard is open. Text is entered with `ACTION_SET_TEXT`, then `ACTION_PASTE`; `type_text` logs which field and method succeeded (`setText=true` / `paste=true`) for diagnosis.
- `get_ui_tree` returns visible labels, editables and clickable elements with normalized (0..1000) tap coordinates, including toolbars above the keyboard.
- The system prompt makes the assistant work first and talk second: it calls tools immediately with no spoken preamble (verified against the live API: the model emits the tool call with zero speech, then speaks only after the result), stays silent between tool calls while a multi-step task is in progress, and ends with one tiny sentence of at most 6 words (e.g. "Done." / "Opened Settings."). It prefers `tap_text` with exact labels over raw coordinates, steers away from the system navigation strip (app tabs like YouTube's Home are tapped via `tap_text("Home")`, not the phone's Recents/Home button), and forbids claiming success unless the fresh screenshot/tool feedback confirms it.
- **One action, once (no double execution):** a main-thread mic gate mutes the microphone locally (`MicCapture.muted`) while Glidewish is executing tool actions, while reply audio is streaming/queued, and for a short tail after each audio chunk and turn completion. Listening resumes only when acting is finished, the speaker queue has drained and no audio has arrived for ~0.35 s. This stops the tail of a voice command or Glidewish's own voice from being buffered and re-triggering the same request. Tool batches are serialized with a mutex and **at most one screen-changing action runs per model step**; any additional actions in the same batch are skipped with a note so the model sees the first result before deciding further. An identical screen-changing tool call (`tap`, `long_press`, `double_tap`, `pinch`, `swipe`, `scroll`, `scroll_to`, `tap_text`, `type_text`, `clear_text`, `press_key`, `open_app`, `open_url`) that arrives within 0.7 s of the previous identical action is skipped and answered with the cached result plus a "duplicate skipped" note (short enough that intentional repeated swipes, e.g. scrolling back to the top, still work).
- **Loop prevention (camera flip, toggles, adjacent buttons):** a per-turn `ActionLoopGuard` remembers each tapped control/text/point for 8 s and blocks a second tap on the same control (e.g. camera flip tapped again and flipping back, flashlight/play-pause toggled repeatedly) with a clear "loop prevented" tool result. It resets on turn completion, interruption and new session; scrolling and swiping remain repeatable. `tap_text` now strongly prefers compact clickable controls over large containers/static labels and taps the clickable item's own bounds (falling back to the label bounds for huge wrappers), which avoids hitting adjacent bottom-nav items such as Account when Cart was requested.
- **Fresh, truthful screen feedback:** after every screen-changing action Glidewish waits for a genuinely new MediaProjection frame and for either the accessibility UI or a 16x16 luma visual fingerprint to change (up to ~0.9 s), then adds a little settle time and pushes that final frame to the model. This catches visual-only changes the accessibility tree misses (camera preview switching to front/back, canvas/video updates) via `visual_changed` and sets `screen_changed` accordingly, so the model no longer thinks a successful flip "missed" and taps the switch again. If neither accessibility nor visuals changed, the result says so and tells the model not to repeat the same tap.
- `adb logcat -s GlidewishService GlidewishLive` shows each `toolCall`, `Skipped duplicate tool call`, loop prevention, and extra-action skip lines for diagnosis. The system prompt also tells the model to understand the whole request first, perform each action exactly once, never tap the same toggle/control twice in one request, verify camera/flip state from the fresh preview, and prefer exact `tap_text` labels on crowded screens.
- **Reliable quick-settings toggles (`set_toggle`):** for on/off requests like Bluetooth, Wi-Fi/Internet, flashlight, airplane mode, auto-rotate, mobile data, hotspot or Do Not Disturb, the `set_toggle` tool opens quick settings if needed, finds the matching switch tile by its own label (ignoring punctuation and "Expand … list" helpers), reads whether it is On or Off, and taps it at most once only when a change is needed. It then re-reads the tile to verify the new state. If the tile is already in the requested state it does nothing and reports that, and it never navigates into Settings rows or touches unrelated options such as OTG. After verifying, the prompt tells the model to stop instead of reopening quick settings to re-check. Switch entries in `visible_controls`/`get_ui_tree` show both name and state (e.g. `Bluetooth. = Off`), and `tap_text` scores checkable switch tiles above static label text and "Expand" buttons so a manual fallback still hits the actual tile.
- **Full phone action set:** `scroll` repeats a directional finger swipe (`times` 1..10) and `scroll_to` runs to the TOP/BOTTOM (vertical feeds/pages) or START/END (home-screen pages/carousels), preferring accessibility scroll actions that never trigger pull-to-refresh and falling back to repeated swipes that stop when the screen stops changing. `press_key` covers Back, Home, Recents, Notifications, Quick settings, Dismiss shade, Power menu, Split screen, Lock screen, Screenshot, Media play/pause and Enter; `volume` adjusts/mutes media volume and reports the new level. `double_tap`, `pinch` (zoom in/out), `long_press` and `swipe` (long duration for drag) cover touch gestures. `tap_text` searches the topmost window first (app, shade, quick settings, dialog) and then other visible windows; `get_ui_tree` lists each window separately, marks the keyboard, `[scrollable]` containers and toggle states (`checked`, `selected`, `state`). `screenSignature` includes the window stack and node states so opening the shade/quick settings or toggling a switch counts as a visible change. The system prompt includes a practical guide for home pages (first/middle/last), notification/status bar, quick settings tiles and dialogs, closing browser tabs, recents, settings, text actions and more.
- **Smarter scrolling and refresh:** the prompt explains that a downward swipe in the middle of a page only scrolls back up, not refreshes. To refresh, Glidewish must first scroll to the very top (repeated downward swipes until the screen stops changing), then pull down once more and check the fresh screenshot/feedback for a spinner or new content; if there's a refresh/reload button it taps that instead; if the app has no pull-to-refresh (e.g. YouTube's Home feed) it switches to the Home tab or reopens the app. It is told not to claim a refresh happened unless the fresh screenshot or feedback confirms it.
- **Self-awareness and closing the right background task:** the system prompt now explicitly tells the model that it *is* Glidewish (`com.glidewish.app`) and that "your tab/app/task" or "close Glidewish" means Glidewish's own task card in Recents, not the most recent card or a browser tab. A dedicated `close_recent_task` tool opens Recents, reads the visible task-card labels (ignoring clipped edge slivers), finds the card matching the requested app (including scrolling the horizontal Recents carousel in both directions), brings it to the center if needed, swipes only that card up, and verifies the label is gone before reporting `"Closed '<App>' from Recents."`; if the requested card is not found it closes nothing and says so. The prompt also tells the model to trust successful tool results and never claim it "could not" do something when the tool returned ok.
- **Small replies are caption-only (with optional spoken answers):** replies are buffered briefly and classified by `ReplySpeechPolicy`. Tiny action confirmations such as "Done.", "Opened Chrome.", "Closed Glidewish from Recents.", "Bluetooth is now on." or "Already on." are shown only in the floating caption and are never played aloud, so small tasks no longer speak "Done." after every action. Real answers (e.g. "what's in my cart?", "what time is it?"), clarifications ("Which app do you mean?"), failures ("Couldn't find your task.") and longer explanations are spoken normally (or shown only as captions in silent mode). Audio arriving before the transcript is complete is buffered; caption-only replies discard it, spoken replies flush it in order as soon as a complete spoken sentence is detected, keeping spoken-answer latency low. The caption is a solid-black pill with white text.
- **Stop pill never blocks app controls:** Glidewish's floating stop pill is a touchable overlay, so it is hidden automatically while any tap, long press, double tap, pinch, swipe, scroll, `tap_text`, `type_text` or `press_key` action runs (with a 50 ms settle before the gesture), then restored immediately afterwards. That means a button under the pill still receives the tap. The prompt also tells the model never to tap the pill, and that `get_ui_tree` reads the app window underneath the pill so hidden controls can still be found.
- **Captions and silent mode:** with **Show captions** on, each short reply is shown in a small two-line chip that is non-touchable, never intercepts taps, moves to the top-left while the keyboard is open so it does not cover the toolbar above the keyboard, and auto-hides ~1.8 seconds after the reply finishes. Turning **Speak replies** off discards the audio replies (still requesting transcription for captions), so Glidewish works silently and communicates only through captions.
- The session goes live immediately without a scripted greeting turn, so the user can speak right away.
- The start button does not block: MediaProjection consent is requested directly, and the foreground service connects in parallel.

## Limits

- The local privacy screen classifier is heuristic (accessibility signals + package-name hints + keywords). It errs toward hiding; anything it cannot inspect is treated as private. A screen with none of those signals could still be seen unless the user leaves it.
- Rapidly tapping through a sensitive screen may briefly show a page before the next frame refresh; the local action block applies at the moment the tool runs.
- The risky-action list is keyword based; novel button labels may not trigger the overlay, though the model is instructed to confirm verbally.
- Some apps block screenshots (`FLAG_SECURE`); those frames appear black.
- `type_text` uses Accessibility `ACTION_SET_TEXT` first and clipboard paste as fallback; some custom text fields may reject both.
- The API key is stored on the device only, but it is a client-side key. For a public release, use a backend proxy/ephemeral token instead.
