# Glidewish

## Standalone Android app (current direction)

The new Skydive-style Android app lives in [`android/`](android/README.md). It is a standalone on-phone voice assistant built with Kotlin + Jetpack Compose: Gemini 4 Live audio in/out, screen frames via MediaProjection, and actions through Android AccessibilityService. It does **not** need a PC, ADB, Shizuku or root to run. See [android/README.md](android/README.md) for build and phone setup.

The Python/ADB material below is the earlier Phase 0 experiment and is kept for history.

---

# Glidewish · Phase 0 (legacy Python ADB)

Double-click **Glidewish.cmd** in this folder. The app runs in a foreground terminal on Windows. Use Ctrl+C to stop. No background controller runs on the phone.

| Menu | What runs | Device access |
| --- | --- | --- |
| 1 | Offline planner on five simulated tasks | None |
| 2 | Gemini 4 Live on the same synthetic screens | None |
| 3 | One Gemini proposal for the phrase “Gemini Live test” | Pinned Vivo phone, focused blank Notes body only |
| 4 | Verify the fixed test phrase locally | Read only, no model |
| 5 | View saved live benchmark results | None |
| 6 | Gemini navigates to a new note and writes its own sentence | Pinned phone, approved Notes app |

For 1 and 2, choose a task number or enter the exact goal from [tasks.json](tasks.json). These are simulations. Real accounts, alarms, playback and navigation do not change. Review any local prompt before approving it. The unattended benchmark uses simulated responses to a narrow set of fixture prompts.

## Screen-driven Notes

Option 6 uses the Android launcher and accessibility hierarchy. Gemini chooses each navigation gesture and writes the sentence. The local executor exposes eligible controls such as a visible Notes icon, a new-note button and a blank body. It verifies the foreground and rechecks screen targets before acting. Only those controls and a fixed task description reach Gemini. App and note lists stay local.

The installed Notes package is selected locally. This device uses `.notes-package.local`. Another installation can enter its approved Notes package at startup or call `python screen_note.py --package PACKAGE`. Acceptance depends on visible, unambiguous accessibility controls. The live test used the iQOO phone and verified the new text in the editor. Other phone and app combinations still need testing.

## Vivo-specific Notes demos

Options 3 and 4 rely on Vivo activity names and field IDs. The earlier `new_note.py` demo used Vivo's public widget entry point. The original widget test constrained the first proposal to OPEN_APP Notes.

The tested installation advertised neither android.intent.action.CREATE_NOTE nor com.google.android.gms.actions.CREATE_NOTE. The device-specific demos are separate from the screen-driven path.


Use a new blank note in Vivo Notes. Place the cursor in the body and dismiss the keyboard without leaving the editor. Select 3 once. The device must be online and USB debugging authorized. The launcher uses the local device pin in `.phone.local` and never chooses another connected phone. Keep the phone unlocked and do not switch apps during input.

Only the test goal, observation ID, field ID and fixed empty-field description go to the model. Existing labels, titles, XML and other note contents stay out of the request. ADB reads the active editor hierarchy into local memory. The executor checks the proposed phrase and target twice. Android may autosave the draft. Glidewish does not delete it.

**If the keyboard reappears or the status is unverified, do not repeat option 3.** Dismiss the keyboard and use 4. This only checks the current editor for an exact match. A missing focus, keyboard overlay, lock screen, different app or changed field can prevent verification. Android cannot make the final focus check and keystrokes atomic.

## Setup and diagnostics

The additional live Notes sequence check uses `.\.venv\Scripts\python.exe notes_numbers.py` with ADB available through the launcher's device lookup. It accepts only the focused test body containing “Gemini Live test” or an exact partial sequence after it. Each Gemini call solves a different arithmetic question. A completed sequence requires no further input. See [device results](Notes-run.md).

The current workspace already has a Python environment. To rebuild it on Windows with Python 3.11 or newer, run these commands in PowerShell.

```powershell
python -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r requirements.txt
.\.venv\Scripts\python.exe -m unittest discover -s tests -v
```

Gemini uses the Windows user environment variable `GEMINI_API_KEY`. Never put the key in this folder. Keep the key tied to a free project. The project setting records the user's free-tier confirmation and cannot detect billing changes. Check [Google's limits](https://ai.google.dev/gemini-api/docs/rate-limits#gemini-4-live) before changing projects. One proposal opens one Live session with text input. Audio output is discarded. No microphone or audio playback is used.

Use one instance at a time. Local quota reservations use estimated bytes plus overhead, a rolling minute and optionally a rolling day. They cannot account for other clients. The model can pause if the local budget is exhausted. Check [config.json](config.json) for the 20-step and 120-second limits. A terminal response can take longer, but an expired response cannot authorize a subsequent action.

## Reproduce the synthetic benchmark

```powershell
.\.venv\Scripts\python.exe bench.py --runs 1
.\.venv\Scripts\python.exe bench.py --live --runs 10 --new
```

Each task starts with a new fixture and session. The first five runs must pass before repetitions begin. The first successful smoke round is included in the ten. Without --new the runner uses existing results in the current directory and resumes incomplete, paused or cancelled work. To resume a timestamped run, change to that run's directory and invoke the same Python executable and bench.py by absolute path without --new. Preserve failed results and start a new folder after changing the implementation. No raw model responses, screen text, headers or credentials are written to CSV.

[Results and limitations](M4.md) · [Test transcript](M4-tests.txt) · [Baseline procedure](BASELINE.md)

## Isolated Android work

The CLI's --emulator mode is separate from Notes. It requires an explicitly selected test emulator, the matching supported package in the user's allowlist, a clean foreground and a passing probe. The default allowlist still contains fixtures only. Native Amazon, YouTube and Maps are unverified. The clock fixture exercises a preset time. Native clock control is blocked pending verified controls.

For a manual mock-chat transport check on a clean emulator, run `.\.venv\Scripts\python.exe chat_fixture.py --emulator emulator-5554` with the correct emulator serial. This exposes just one randomized loopback route over a non-replacing ADB reverse mapping. Stop with Ctrl+C. The fixture contains no submit handler or working send button. Browser automation stays blocked until the origin can be verified before reading any browser content. The benchmark consumes the fixture's HTML messages locally and simulates the draft input. It does not claim a live browser run.
