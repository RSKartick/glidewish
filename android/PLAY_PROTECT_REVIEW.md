# Glidewish full app · Play Protect review

This is a draft for the developer. No APK has been uploaded and no appeal has been submitted.

## Identify the affected file

The local full APK inspected was `app/build/outputs/apk/debug/app-debug.apk`, signed with the Android debug certificate. The screenshot does not identify the file hash. Compare the original file shared with the tester before using this information.

- Package `com.glidewish.app`
- Version `0.1.0` (1)
- Local APK SHA-256 `3b5754a3b18e4606317ca4989e32392791a12c13244d69a6feddf1ce42f97d88`

From PowerShell, run `Get-FileHash -Algorithm SHA256 -LiteralPath 'path-to-original.apk'` with the original file path. If the hash differs, review the original APK and update the draft for that version.

## Draft for the additional information field

Please review the Google Play Protect sensitive-data installation block for Glidewish. A tester encountered the block when opening an APK shared through WhatsApp. Glidewish is a general-purpose Android assistant. Users start a session and give spoken or typed instructions. Android requests screen capture consent. Microphone audio, screen images, and accessible UI information can be transmitted to Google Gemini during the session. Gemini can plan multiple steps, and the app uses Android Accessibility to inspect windows, tap, type, and scroll across apps. These features are central to the product.

The app includes a foreground notification, floating controls, a stop action, private-screen filtering and configurable confirmation prompts for sensitive actions. These safeguards do not require manual review of every step. The app does not declare SMS read or receive permissions or a notification listener. We request review of the classification of the submitted build.

## Before submitting

Review [Google's warning guidance](https://developers.google.com/android/play-protect/warning-dev-guidance) and [Accessibility policy](https://support.google.com/googleplay/android-developer/answer/10964491?hl=en). The [appeals form](https://support.google.com/googleplay/android-developer/contact/protectappeals) asks for the SHA-256 of the APK uploaded to VirusTotal. Only submit if you are authorized to disclose that binary and believe the classification is mistaken. A Play Protect appeal does not constitute Play Store approval.
