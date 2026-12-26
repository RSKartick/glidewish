# Glidewish

Glidewish is an Android voice assistant built with Kotlin and Jetpack Compose. It connects to Gemini 4 Live, shares screen frames through MediaProjection and performs actions through Android Accessibility. Once installed, it runs without a computer or ADB.

## Start here

- [Build and run the Android app](android/README.md) covers setup, permissions, privacy and troubleshooting.
- [Android source](android/app/src/main) and [unit tests](android/app/src/test) belong to the active Gradle module, `:app`.
- [Phase 0 setup and benchmark guide](docs/phase-0/README.md) covers the earlier Python experiment, including `Glidewish.cmd`. The Python scripts and benchmark resume files remain in the repository root.

## Local checks

Run these commands in PowerShell from the repository root with the Android SDK, JDK and Python environment configured.

```powershell
.\.venv\Scripts\python.exe -m unittest discover -s tests
.\android\gradlew.bat -p android :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
```

On macOS or Linux use `python -m unittest discover -s tests` in your virtual environment and `sh android/gradlew -p android :app:testDebugUnitTest :app:assembleDebug :app:lintDebug`. Add `--offline` to Gradle when dependencies are already cached. These checks require neither a phone nor a Gemini key.

Keep API keys, signing material, device identifiers and local confirmation logs out of Git. Review changes to `results.csv` and `offline-results.csv` before committing because the benchmark updates these tracked files in place.
