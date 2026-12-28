# Security Policy

Glidewish controls Android apps through Accessibility and sends privacy-filtered screen frames and microphone audio to Gemini Live during a session. Security and privacy problems are taken seriously.

## Supported versions

Security fixes are applied to the `master` branch. Releases are not yet versioned; use the latest `master` commit or debug build when reporting an issue.

## Reporting a vulnerability

**Do not open a public GitHub issue for security or privacy problems.**

Please use GitHub's private vulnerability reporting:

1. Open the repository's **Security** tab.
2. Click **Report a vulnerability**.
3. Describe the issue, affected commit or version, Android version/device if relevant, and reproduction steps.

If GitHub private reporting is unavailable, contact the maintainer privately through the email listed on their GitHub profile. Do not send API keys, typed passwords, OTPs, personal data or screenshots containing private content.

Useful reports include:

- a prompt-injection or model-output path that bypasses the local tool gate or a confirmation prompt;
- a way to expose private screens, passwords, OTPs, notifications or masked content to Gemini or logs;
- an unintended action (send, pay, delete, install, settings change) performed without the required user request or approval;
- API key leakage or insecure local storage;
- an accessibility or gesture path that touches Glidewish's own controls or a protected screen.

## What to expect

- Reports are acknowledged as soon as possible.
- Valid issues are fixed on `master` and, when appropriate, documented after users can update.
- Please allow time for a fix before public disclosure.

## Known design limits

- The Gemini API key is stored on the phone with Android Keystore, but it is still a client-side key. For a public production deployment, use a backend proxy or ephemeral token instead.
- The privacy classifier is heuristic and fails closed for unreadable windows, but a sensitive screen with no recognizable signal can still be visible unless the app is listed under **Private apps**.
- Voice approval does not authenticate the speaker. Use Glidewish in a private environment and pause media playback when approving sensitive actions.
- The local gate checks tool calls on the phone; it is not a substitute for Android's own confirmations or OS permissions.
