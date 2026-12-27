# Target Lab

This opt-in Android fixture builds separately from Glidewish. It uses the app's label, coordinate and geometry helpers. It requests no permissions. Run from the android directory with one authorized test device connected.

```powershell
.\gradlew.bat -PaccuracyLab :accuracyLab:assembleDebug
adb install -r accuracyLab/build/outputs/apk/debug/accuracyLab-debug.apk
adb shell am start -W -S -n com.glidewish.accuracylab/.LabActivity --ez benchmark true
adb shell run-as com.glidewish.accuracylab cat files/results.txt
```

Wait for the status to show complete before reading results. Leave the app in focus and avoid touching the screen. The benchmark dispatches generated events inside its own view hierarchy. It checks callbacks on eight adjacent buttons and movement in a scroll view. It uses known labels, coordinates sampled inside known targets, and vertical gestures. A refusal, missing callback, extra callback or wrong target counts as a failure.

For voice testing, open Target Lab through Glidewish without the benchmark flag. Ask for a specific tap, long press and scroll. Compare the intended order with the recorded local events before relaunching the fixture.

```powershell
adb shell run-as com.glidewish.accuracylab cat files/manual.txt
adb uninstall com.glidewish.accuracylab
```

The manual log contains only activity creation markers, fixture button events and changes in scroll direction. Each creation starts a new sequence and preserves earlier events. Consecutive movements in the same direction are combined. Record failed launches and unperformed requests separately.

A repeated fixed layout cannot establish real-world accuracy. To evaluate a 99.9% target, predefine representative tasks and measure first-attempt outcomes across independent sessions, devices, apps, languages and layouts. Report wrong actions separately from safe refusals and misses. With independent representative trials and zero failures, 2,995 successes yield a one-sided 95% lower confidence bound of at least 99.9% (0.05 raised to the power 1/2995). Use separate samples for separate gesture claims.
