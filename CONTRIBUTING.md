# Contributing to Glidewish

Thanks for helping improve Glidewish. The `master` branch is the stable branch; please do feature work on a separate branch and open a pull request.

## Workflow

1. Fork the repository (or create a branch if you have write access).
2. Branch from `master`, for example `improve/short-description`.
3. Keep each pull request focused on one change.
4. Make sure the local checks below pass before opening the pull request.
5. Describe what changed, why, how it was tested, and any security or privacy impact.

Do not force-push shared branches or commit directly to `master` on the upstream repository.

## Local checks

You need JDK 17 and Android SDK Platform 37 (`compileSdk = 37`). From the repository root in PowerShell:

```powershell
$env:JAVA_HOME = "C:\Program Files\Eclipse Adoptium\jdk-17..."
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
.\android\gradlew.bat -p android :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
```

On macOS or Linux:

```sh
sh android/gradlew -p android :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
```

Add `--offline` when the Gradle dependencies are already cached. The debug APK is written to `android/app/build/outputs/apk/debug/app-debug.apk`.

A phone and a Gemini API key are not needed for unit tests, the debug build or lint. The tests cover pure logic on the JVM; manual checks on a real device are described in [android/README.md](android/README.md) and [android/CONTROL_DESIGN.md](android/CONTROL_DESIGN.md).

## Code guidelines

- Keep Glidewish standalone on the phone at runtime. Do not add a PC, ADB, Shizuku or root dependency, and use standard OEM-neutral Android APIs.
- Preserve the local Kotlin security gate in `android/app/src/main/java/com/glidewish/app/agent/SecurityPolicy.kt`. Every action tool needs a risk, effect, user request and scope; wording from a model must never bypass the gate.
- Keep privacy protection fail-closed. Never expand what is sent to Gemini without a privacy review, and never log API keys, typed secrets or personal data.
- Extract pure logic when fixing behavior so it can be covered by JVM unit tests in `android/app/src/test`. Do not weaken existing test assertions to make a change pass; fix the code instead.
- Avoid new third-party dependencies unless they are clearly necessary. Discuss them in an issue first.
- Follow the existing Kotlin style and `.editorconfig` (4-space indentation, final newline).
- Never commit `.idea/`, `local.properties`, build outputs, signing files, device identifiers or API keys.

## Manual testing

If your change affects accessibility actions, permissions, privacy, screen marks or drawing, test on an Android device and note the Android version and device model in the pull request. Do not include screenshots containing private information.

## Commit messages

Use short imperative messages that explain the change, for example `Fix accent matching for multi-word labels`.
