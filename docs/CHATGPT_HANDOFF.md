# ChatGPT work brief — branch `improve/verified-action-loop`

Read this whole file before changing anything. Work on **one task at a time**, in the order given. Stop and ask the user if anything in this file is unclear or conflicts with the code.

## Project in one paragraph

Glidewish is a standalone Android voice/computer-use agent written in Kotlin/Jetpack Compose. It streams microphone audio and privacy-filtered MediaProjection screen frames to Gemini Live, reads the Accessibility UI tree, and runs tools through a local Kotlin security gate (`SecurityPolicy.kt`, `ActionRisk.kt`) that requires risk, effect, user request and scope on every action. It must work entirely on the phone at runtime with standard OEM-neutral Android APIs. Do not add PC, ADB, Shizuku, root or OEM-specific dependencies.

Useful background files: `README.md`, `android/README.md`, `android/CONTROL_DESIGN.md`, `CONTRIBUTING.md`, and the tests under `android/app/src/test`.

## Hard rules — do not violate

1. **Branch:** work only on `improve/verified-action-loop`. Never checkout, commit, merge, rebase or push to `master` (or `main`). Never force-push, never run `git reset --hard`, never delete or rename existing files. If `git status` is dirty or the branch is not `improve/verified-action-loop`, stop and ask the user.
2. **Start each session with:**
   ```powershell
   git checkout improve/verified-action-loop
   git status --short
   git pull --ff-only
   ```
   (Run from the repository root. If `git pull` fails, stop and report; do not merge or rebase by hand.)
3. **Build and test command** (run from the repository root in PowerShell):
   ```powershell
   $env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
   .\android\gradlew.bat -p android :app:testDebugUnitTest :app:assembleDebug :app:lintDebug --offline
   ```
   All three tasks must finish with `BUILD SUCCESSFUL` before you commit. If the build cannot run because of a missing JDK/SDK or another environment error, stop and show the exact error output. Never claim tests passed without running them.
4. **Never weaken tests.** Do not edit or delete existing assertions or expected values in any test file. You may append new `@Test` functions. If an existing test fails after your change, fix the production code. If you believe an existing test is wrong, stop and ask the user.
5. **Security and privacy invariants:** keep the local tool gate, risk declarations, confirmation prompts, permission review and privacy blocking working exactly as they do now. Do not add new tools or Android permissions. Do not make the gate, privacy rules, or confirmations more permissive. Do not change timing constants unless a task explicitly says to.
6. **No new dependencies.** Do not edit `build.gradle.kts`, settings files, the Gradle wrapper or `AndroidManifest.xml` unless a task explicitly lists them. Do not add network calls; the only backend remains Gemini Live.
7. **No secrets or junk in git:** no API keys, signing files, `.idea/`, `local.properties`, `build/`, APKs or device identifiers. `.idea/` is ignored on purpose — do not add it back.
8. **Scope discipline:** touch only the files listed for the task and the direct call sites needed. Do not reformat whole files or rewrite unrelated code/comments. When unsure, stop and ask.
9. **One task = one commit.** Commit message must start with `improve: `, for example `improve: CJK label matching`. Do not push unless the user asks.
10. **Final report after each task:** list files changed, what you changed, tests you added, the exact build/test result, and anything left uncertain.

## Baseline

At the time of writing, `master` and `improve/verified-action-loop` both pass all unit tests, debug build and lint. Do not regress that.

## Task 1 (do first) — CJK two-character label matching

**Problem:** `LabelMatch.score` rejects short queries before substring matching (`nq.length < 3` and `q.length >= 4` checks). This protects Latin words (`"in"` must not match `"Invite"` or `"Sign in"`), but it also makes common 2-character Chinese/Japanese labels fail, for example `score("系统设置", "设置")` currently returns `0`.

**Files to change:**
- `android/app/src/main/java/com/glidewish/app/access/LabelMatch.kt`
- `android/app/src/test/java/com/glidewish/app/access/LabelMatchTest.kt` (append tests only)

**Required behavior:**
- Keep all current scoring exactly as-is for Latin queries, exact matches, accent folding, and Devanagari/non-CJK scripts.
- Detect CJK scripts in the query: Han (`\u3400..\u9FFF`, `\uF900..\uFAFF`), Hiragana/Katakana (`\u3040..\u30FF`), Hangul (`\uAC00..\uD7AF`). Use `java.lang.Character.UnicodeScript` or explicit ranges; keep it pure Kotlin/JVM.
- For a CJK query of 2 or more characters, allow the existing substring/normalized-substring match path (score > 0). Do not allow a 2-character CJK query to outrank an exact match or a Latin whole-word prefix.
- `score("系统设置", "设置") > 0` and `< 1000`.
- `score("设置", "设置") == 1000`.
- `score("高级设置", "设置") > 0`.
- `score("メッセージ", "メッセージ") == 1000`.
- Existing invariants must stay true: `score("Invite", "in") == 0`, `score("Send to all", "Send to Alex") == 0`, `score("Pay", "Pay later") == 0`, `score("कल", "कील") == 0`, `score("Send", "send") > score("Send message", "send")`.
- Keep the early `if (nq.length < 3) return 0` guard for non-CJK queries; only relax it for CJK queries.

**Tests to add (minimum):** the five CJK assertions above, plus one test proving `"in"` still does not match `"Sign in"` or `"Invite"`.

**Done when:** full build/test/lint command passes and you commit `improve: CJK short label matching`.

## Task 2 — Localized (Hindi) quick-settings toggle names

**Problem:** `toggleQueryAliases` in `GlidewishAccessibilityService.kt` only knows English toggle names. On a Hindi system UI the accessibility labels are Hindi (`वाई-फ़ाई`, `ब्लूटूथ`, `टॉर्च`, `फ़्लैशलाइट`, `हवाई जहाज़ मोड`, `हॉटस्पॉट`, `मोबाइल डेटा`, `ऑटो-रोटेट`), so `set_toggle` with `wifi`/`torch` fails to find the tile.

**Files to change:**
- New: `android/app/src/main/java/com/glidewish/app/access/ToggleNames.kt`
- `android/app/src/main/java/com/glidewish/app/access/GlidewishAccessibilityService.kt` (only replace `toggleQueryAliases`/`toggleLabelScore` bodies with calls to the new object; do not change `setToggle`, `findToggleCandidate`, timing or approval logic)
- New: `android/app/src/test/java/com/glidewish/app/access/ToggleNamesTest.kt`

**Required API (pure Kotlin, no Android imports, testable on JVM):**
```kotlin
internal object ToggleNames {
    /** Normalized aliases for a toggle query, including English and Hindi variants. */
    fun aliases(query: String): Set<String>
    /** 1000 exact, 800 startsWith alias (alias length >= 4), 600 contains alias (alias length >= 5), else 0. */
    fun labelScore(label: String, aliases: Set<String>): Int
}
```
- Use `LabelMatch.normalize` for case/accent/punctuation-insensitive comparison (for example `Wi‑Fi` and `WiFi` both normalize to `wifi`).
- Existing English alias behavior must be preserved exactly:
  - `wifi`/`wi`/`internet`/`wlan`/`wifiinternet` → `wifi`, `internet`, `wlan`
  - `torch` ↔ `flashlight`
  - `dnd`/`donotdisturb`/`donotdisturbmode` → `dnd`, `donotdisturb`
  - `airplane`/`airplanemode`/`flightmode` → those three
  - `autorotate`/`autoorientation`/`rotate` → `autorotate`, `autoorientation`
  - `mobiledata`/`cellular`/`celldata`/`data` → `mobiledata`, `cellular`
  - `hotspot`/`wifihotspot`/`personaphotspot`/`tethering` → `hotspot`, `tethering`
  - `bluetooth` → `bluetooth`
  - unknown non-empty query → set containing its normalized form (and never an empty string).
- Add Hindi labels to the matching canonical groups. Include both nukta and non-nukta spellings where relevant (the existing fold preserves Indic combining marks, so `फ़` and `फ` normalize differently):
  - wifi: `वाईफ़ाई`, `वाईफाई`, `वाई-फ़ाई`, `वाई-फाई`, `इंटरनेट`, `वाईफाइ`
  - torch/flashlight: `टॉर्च`, `फ़्लैशलाइट`, `फ्लैशलाइट`
  - bluetooth: `ब्लूटूथ`
  - dnd: `डीएनडी`, `परेशान न करें`
  - airplane: `हवाई जहाज़ मोड`, `हवाई जहाज मोड`, `फ्लाइट मोड`
  - hotspot: `हॉटस्पॉट`, `वाईफ़ाई हॉटस्पॉट`, `वाईफाई हॉटस्पॉट`
  - mobile data: `मोबाइल डेटा`, `सेलुलर डेटा`
  - autorotate: `ऑटो-रोटेट`, `ऑटो रोटेट`
  A query in any variant (English or Hindi) must return all aliases for that group, including both English and Hindi forms, so a Hindi query matches an English-label tile and vice versa.

**Tests to add (minimum):**
- English behavior for `wifi`, `torch`, `bluetooth`.
- `aliases("Wi‑Fi")` contains `wifi` and `internet`; `aliases("वाईफ़ाई")` contains `wifi` and `वाईफ़ाई` (or the normalized form used by `LabelMatch.normalize`).
- `labelScore()` exact/prefix/contains thresholds using `LabelMatch.normalize(label)`.
- `aliases("")` is empty and does not contain `""`.
- Unknown query `"nfc"` returns a set containing `"nfc"` only (no unrelated aliases).

**Do not change:** `setToggle` verification, `set_toggle` gate behavior, timing constants, `RuntimePermission`, or any security policy test.

**Done when:** full build/test/lint command passes and you commit `improve: localized toggle names`.

## Task 3 — Marks geometry helper, tests, and clearing marks on cancel/pause

**Files to change:**
- New: `android/app/src/main/java/com/glidewish/app/access/MarkGeometry.kt` (pure Kotlin, no Android imports)
- `android/app/src/main/java/com/glidewish/app/access/GlidewishAccessibilityService.kt` (only the arrow/note candidate selection inside `markControl`)
- `android/app/src/main/java/com/glidewish/app/service/VoiceAgentService.kt` (only `cancelCurrentRequest`)
- New: `android/app/src/test/java/com/glidewish/app/access/MarkGeometryTest.kt`

**Required behavior:**
1. Extract the candidate selection currently inline in `markControl` into pure functions:
   ```kotlin
   internal object MarkGeometry {
       /** First candidate inside [screen] for which [visible] is true, in priority order. */
       fun arrowApproach(
           bounds: Box, screen: Box, pad: Int, visible: (Int, Int) -> Boolean,
       ): ScreenPoint?
       /** First candidate inside [screen] for which [visible] is true, in priority order. */
       fun noteAnchor(
           bounds: Box, screen: Box, gap: Int, visible: (Int, Int) -> Boolean,
       ): ScreenPoint?
   }
   ```
   Use the existing `ScreenPoint` (in `access/StrokePlan.kt`) and `Box` (in `access/UiGeometry.kt`).
   - `arrowApproach` candidates in order: `(bounds.centerX, bounds.top - pad)`, `(bounds.left - pad, bounds.centerY)`, `(bounds.right + pad, bounds.centerY)`, `(bounds.centerX, bounds.bottom + pad)`. Return the first candidate where `screen.contains(x, y) && visible(x, y)`; otherwise `null`.
   - `noteAnchor` candidates in order: `(bounds.left, bounds.top - gap)`, `(bounds.left, bounds.bottom + gap / 4)`, `(bounds.left, bounds.top)`. Same `screen.contains && visible` rule; otherwise `null`.
   - Guard against negative/zero sizes as the existing code does; never throw.
2. In `markControl`, use these functions for the default arrow start and note start (keep the user-supplied `origin` overriding the default, keep conversion through `normalizedPoint`/`at`, keep the final fallbacks unchanged).
3. In `VoiceAgentService.cancelCurrentRequest()`, clear screen marks: add `GlidewishAccessibilityService.instance?.clearMarks()` near the start of the function (before returning). This makes pause/user-takeover remove annotations; `stopSession` already clears them — do not add a second call there.

**Tests to add (minimum):**
- Arrow picks top-center when visible; skips an off-screen top candidate and picks left; returns null when `visible` is always false.
- Note picks above-control candidate; falls back to below-control when top is off-screen; returns null when none visible.
- A candidate at the exact screen edge behaves according to `Box.contains` (check both inside and outside cases).

**Do not change:** `ScreenMarks` overlay behavior, mark expiry (10s), max marks (6), `annotate` validation, or drawing/canvas code.

**Done when:** full build/test/lint command passes and you commit `improve: mark geometry helper and clear on cancel`.

## Task 4 — Documentation sync (after Tasks 1–3 are merged/committed)

**Files to change:** `android/README.md`, `android/CONTROL_DESIGN.md` (and only if needed by the tasks above, the root `README.md`). Do not change code in this task.

Update the docs to accurately match the current code and the work above:
- Add the newer tools to the capability/tool descriptions: `handle_permission`, `annotate_screen`, `clear_annotations`, `point_at`, `draw_on_canvas`, `tap_control`. Explain briefly when each is used and that annotation/highlight tools never dispatch a tap.
- Document the permission flow: an explicit matching permission choice in the user's request skips the extra local review question; otherwise one-time visible options are reviewed; the Android dialog must advance before success is reported; no input is sent if the request/screen changes.
- Document that one confirmation of the 40-action request limit extends the budget for the same request instead of prompting again for every action.
- Document label matching improvements: case/accent/diacritic/compatibility folding, CJK short-label matching, clickable/switch/compact preference, ambiguity marking, and match confidence.
- Document screen marks: CIRCLE/ARROW/UNDERLINE/NOTE, max 6 marks, 10-second expiry, touch-through overlay, cleared on navigation, scroll, privacy block, pause/cancel and session stop.
- Update the unit-test list/source guide if new files (`ToggleNames.kt`, `MarkGeometry.kt`, tests) were added. Keep line endings/UTF-8 consistent with each file and do not rewrite unrelated sections.

**Done when:** full build/test/lint command passes and you commit `improve: document tools, permissions and marks`. Report any mismatch you notice between docs and code instead of guessing.

## Task 5 (optional/stretch, only after Tasks 1–4) — Hindi credential privacy terms

**Problem:** `PrivacyRules` has some Hindi OTP/Aadhaar coverage, but not Hindi password/PIN/CVV/card/bank-account wording in `screenSecret`, `fieldStrong`/`fieldAuth`, or `protectedCommand`.

**Files to change:**
- `android/app/src/main/java/com/glidewish/app/agent/PrivacyRules.kt`
- `android/app/src/test/java/com/glidewish/app/agent/PrivacyRulesTest.kt` (append tests only)

**Required behavior:**
- Add Hindi terms conservatively: `पासवर्ड`, `एमपिन`, `यूपीआई पिन`, `सीवीवी`, `सीवीसी`, `कार्ड नंबर`, `बैंक खाता`, `खाता संख्या`, and related obvious credential phrases for `screenSensitive`, `secretField`, `secretInput` and `protectedCommand` as appropriate.
- **Critical false-positive guard:** do not match the postal term `पिन कोड` / `पिनकोड` or `पोस्टल कोड` as a secret. `screenSensitive` checks `screenSecret` before `benignCode`, so do not add a bare `पिन` to `screenSecret`. Use explicit phrases like `UPI पिन`/`यूपीआई पिन`/`एमपिन` instead. Verify `पिन कोड 400001` and `पोस्टल कोड 400001` remain visible.
- Keep every existing PrivacyRulesTest assertion passing unchanged.
- Add tests for at least: `screenSensitive("अपना पासवर्ड दर्ज करें") == true`, `screenSensitive("कार्ड नंबर दर्ज करें") == true`, `secretField("पासवर्ड") == true`, `secretInput("मेरा पासवर्ड है")` (only if you add it to `secrets`/`screenSecret` consistently; otherwise skip), and the `पिन कोड`/`पोस्टल कोड` false cases. Make sure ordinary Hindi text with none of these terms returns false.

**Done when:** full build/test/lint command passes and you commit `improve: Hindi privacy terms`.

## What to send back

For each completed task, reply with:

1. Task number and commit hash.
2. Files changed (exact paths).
3. Short summary of behavior changes.
4. New tests added and what they cover.
5. Exact output tail of the build/test/lint command, including `BUILD SUCCESSFUL`.
6. Any open questions or things you could not verify on a device.
