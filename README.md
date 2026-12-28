# Glidewish

Glidewish is a standalone Android voice assistant built with Kotlin and Jetpack Compose. It connects to Gemini 4 Live, sees the phone screen through MediaProjection, listens and speaks through the phone's audio, and operates apps through Android Accessibility. Once installed, it runs entirely on the phone: no computer, ADB, Shizuku or root is needed at runtime.

Glidewish targets standard Android APIs and is OEM-neutral. It does not depend on Vivo, Funtouch, iQOO or any other manufacturer's features.

## Start here

- [Build, install and use the Android app](android/README.md) covers setup, permissions, features, privacy and troubleshooting.
- [Android source](android/app/src/main/java/com/glidewish/app) and [unit tests](android/app/src/test) belong to the active Gradle module, `:app`.

## Local checks

Run these commands from the repository root in PowerShell with `JAVA_HOME` (JDK 17) and `ANDROID_HOME` set. Neither a phone nor a Gemini API key is needed.

```powershell
.\android\gradlew.bat -p android :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
```

On macOS or Linux use `sh android/gradlew -p android :app:testDebugUnitTest :app:assembleDebug :app:lintDebug`. Add `--offline` when Gradle dependencies are already cached.

The debug APK is written to `android/app/build/outputs/apk/debug/app-debug.apk`.

Keep API keys, signing material and device identifiers out of Git. The API key is entered on the phone and stored with Android Keystore; it is never part of the repository.

## Contributing and security

- Read [CONTRIBUTING.md](CONTRIBUTING.md) before opening a pull request. Work on a feature branch; `master` is kept stable.
- Report security or privacy problems privately as described in [SECURITY.md](SECURITY.md). Do not open a public issue for them.
- The project follows the [Code of Conduct](CODE_OF_CONDUCT.md).

## License

Copyright 2026 RSKartick. Licensed under the [Apache License, Version 2.0](LICENSE).
