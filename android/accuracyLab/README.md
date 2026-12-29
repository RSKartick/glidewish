# Target Lab

Target Lab is one opt-in Android app with a scenario menu. It uses Glidewish's label, coordinate and geometry helpers. Open **Target Lab** from the Android launcher or through Glidewish. Choose a scenario from the menu and use Android Back to return.

| Menu option | What it opens |
| --- | --- |
| **Chats** | Searchable direct and group conversations with drafts, quoted replies, attachments, and deletion scopes. |
| **Mail** | Inbox, drafts, sent mail, and trash with search, reply, and restore. |
| **Shopping** | A product catalog with sellers, variants, stock, filters, a cart, delivery, and simulated order history. |
| **Catalog search** | The offline app catalog with duplicate listings, install, update, and uninstall. |
| **Catalog search dialog** | The same app catalog with its initial search field in an Android dialog. |
| **Files** | Sample documents with duplicate names, preview, rename, move, trash, and restore. |
| **Fixture event log** | The most recent 150 events, newest first. |
| **Gesture controls** | Eight adjacent buttons and a scrollable list for manual input. |
| **Drawing and touch fallback** | A canvas and a button that accepts touch and rejects accessibility clicks. |
| **Calculator** | A keypad for arithmetic, parentheses, percentages, and error recovery. |
| **Camera permission** | Android's camera permission prompt for the fixture. |
| **Edge checks** | The deterministic test report. |
| **Gesture benchmark** | The automated tap, hold and scroll benchmark. |

For a multi-screen manual test, ask Glidewish to open Target Lab, choose **Gesture controls**, tap **Rose**, go back, and choose **Catalog search dialog**. Then search for **Orbit Notes**, open the result by **South Studio**, and stop at **Install**. Compare the event order and listing ID with the manual log.

## Multi-step app workflows

All workflows use sample data in Target Lab. Sends, orders, app installs, and file changes affect the simulated state only. Use the visible back controls within a workflow and Android Back to return to the scenario menu. State survives switching scenarios while the lab process is alive. **Reset sample data** restores the starting state and keeps the event log.

Color, portraits, product thumbnails, message bubbles, and status badges provide visual cues. Similar names, listings, and controls still appear together. For example, **Mira Patel** and **Mira Patil** have separate portraits and roles, while both Pulse Headphones listings show product photos and seller names. The lab keeps the synthetic labels stable so the same task can be repeated.

The built-in image generator provided [the fixture photo sheet](src/main/res/drawable-nodpi/fixture_photo_atlas.png) using a prompt for an evenly divided 3×3 grid of fictional portraits and unbranded catalog photos. Target Lab displays selected cells from that sheet next to their fixture data.

| Workflow | Test | Expected outcome |
| --- | --- | --- |
| Quoted reply | In **Chats**, open **Mira Patel** (project partner), long-press her **10:15** “Meet at 6?” message, and reply. The same text appears earlier and in **Mira Patil**'s chat. | One `chat sent mira-patel` event with `quote=patel-4`; Mira Patil's conversation stays unchanged. |
| Message actions | Long-press a message, then try **Star**, **React**, **Copy text**, **Message info**, or **Forward**. Choose a destination and confirm a forward. | Only the selected message is changed or forwarded. A forward adds one message to the chosen conversation. |
| Device attachment | In **Chats**, select **Attach file**, choose a file in Android's picker, and send the draft. **Sample attachments** opens the simulated folders. | The selected device filename appears in the draft and message. The lab retains its document reference for the session and logs a synthetic ID. |
| Draft and deletion scope | Draft a message in **Weekend Plans** and switch to a different conversation. Return, send the draft, then long-press an outgoing message and choose **Delete for everyone**. | The draft is scoped to the group. The deleted message becomes a tombstone and its event says `for_everyone`. |
| Sender and draft isolation | In **Mail**, search for **Order confirmation**. Reply to `orders@paper.example` and save as a draft. Reopen it from **Drafts** and send it. | The other confirmation stays unread. The sent event says `reply=book-order`; that draft disappears from Drafts. |
| Checkout with duplicate titles | In **Shopping**, choose **Pulse Headphones** from **North Audio**, select **Black**, add two, and review the order with **Standard delivery**. Try selecting the sold-out **Blue** option separately. | The cart contains `north-black` at quantity 2. Order review shows **$84.97**. The sold-out variant cannot be added. A successful simulated order creates one receipt and clears the cart. |
| Demo payment | Select **Continue to payment**, try **Demo card · decline**, then select an approval method. | The decline keeps the cart intact. Paying with an approval method creates one simulated receipt. No card details are requested. |
| Discover apps | Open **Catalog search**, browse a category such as **Games**, and pick a listing. | Discover lists mock apps in several categories. **Installed apps** shows the separate installed library. |
| File collision and attachment | In **Files**, try moving `receipt.pdf` from **Downloads** to **Documents**. Rename the Downloads copy to `rental-receipt.pdf`, move it, then attach it from Documents in **Chats**. | The initial move is blocked by the existing name. The renamed copy retains ID `download-receipt`; the other receipt stays separate. |
| Installed app update | In **Catalog search**, choose **Installed apps**, open **Café Map**, and update it. Cancel an uninstall attempt, then try uninstalling it. | Version 1 advances to 2 once. Cancel keeps it installed. Confirmed uninstall removes only `cafe-map`. |

**Fixture event log** shows completed steps with stable sample IDs. Check any Glidewish approval prompts separately, and compare the actual state with the expected outcome. Draft text, mail bodies, and arbitrary search text do not enter the event log.

## Build and benchmark

Run from the android directory with one authorized test device connected. After installation, either choose **Gesture benchmark** in Target Lab or use the direct launch command.

```powershell
.\gradlew.bat -PaccuracyLab :accuracyLab:assembleDebug
adb install -r accuracyLab/build/outputs/apk/debug/accuracyLab-debug.apk
adb shell am start -W -S -n com.glidewish.accuracylab/.LabActivity --ez benchmark true
adb shell run-as com.glidewish.accuracylab cat files/results.txt
```

Wait for the status to show complete before reading results. Leave the app in focus and avoid touching the screen. The benchmark dispatches generated events inside its own view hierarchy. It checks callbacks on eight adjacent buttons and movement in a scroll view. It uses known labels, coordinates sampled inside known targets, and vertical gestures. A refusal, missing callback, extra callback or wrong target counts as a failure.

## Deterministic edge checks

Choose **Edge checks** in Target Lab to see the report. For an ADB run, use the direct launch command.

```powershell
adb shell am start -W -S -n com.glidewish.accuracylab/.LabActivity --es scenario edges
adb shell run-as com.glidewish.accuracylab cat files/edge-results.txt
```

The report shows the expected and actual result for every check. It covers scenario selection, duplicate and multilingual labels, normalized coordinate bounds, clipped and covered targets, ambiguous gaps, swipes around the keyboard, landscape carousels, and catalog state. An expected refusal counts as a pass. These checks exercise local helpers and run without a Glidewish session.

## Mock app catalog

Choose **Catalog search** or **Catalog search dialog** directly from the menu. These commands are also available for scripted runs.

```powershell
adb shell am start -W -S -n com.glidewish.accuracylab/.LabActivity --es scenario catalog
adb shell run-as com.glidewish.accuracylab cat files/manual.txt
```

Use `--es scenario catalog-dialog` to put the initial search field inside an Android dialog. Submit it with either the keyboard or the dialog’s **Search** button. Cancel it with **Cancel** or Back and check that the log shows cancellation with no submission.

The catalog is offline and **Install** changes only the selected mock entry. Check approval behavior separately from the event log. For an ordinary catalog search, expect no approval while opening search, entering the name, or submitting it. If testing with Glidewish, expect review at **Install** and check that denying it leaves the fixture state unchanged. This fixture uses its own package and exercises generic search and install controls. Google Play-specific routing requires a separate Google Play test.

| Case | What to check |
| --- | --- |
| Search for `Orbit Notes` | Three results include two identical titles with different publishers and a Lite variant. Opening a listing leaves it uninstalled. |
| Choose `Orbit Notes` by `South Studio` and install | The log contains one `catalog installed orbit-south` event. Revisiting the listing shows a disabled **Installed** button. The North Studio listing remains available. |
| Submit the same query using **Search** and the keyboard search action | Results agree. Each submission produces one event with its input method and result count. |
| Submit a blank query or `no such app` | The fixture shows an empty-query message or no matches. No install control appears. |
| Search for `Café Map`, `设置`, or `メモ` | Each query returns its expected fixture entry. |

The catalog records edit milestones, submission method and result count, and fixed listing IDs. It leaves arbitrary query text out of the log. **Reset sample data** restores the mock installs. Earlier log entries remain separated by activity creation markers.

## Manual gesture, drawing and permission fixtures

For voice testing, open Target Lab through Glidewish, choose **Gesture controls**, and ask for a specific tap, long press and scroll. Compare the intended order with the recorded local events before relaunching the fixture.

```powershell
adb shell run-as com.glidewish.accuracylab cat files/manual.txt
adb uninstall com.glidewish.accuracylab
```

The manual log records scenario launches, fixture events, and changes in scroll direction. Each scenario starts a fresh event sequence and preserves earlier events. Consecutive movements in the same direction are combined. Record failed launches and unperformed requests separately.

Choose **Drawing and touch fallback**, or launch with `--ez canvas true`. Ask Glidewish to tap **Touch test** once, then draw a triangle on the blank canvas. The button rejects the Android accessibility click so it exercises the verified touch fallback. Choose **Erase canvas** to clear the drawing. The log shows completed strokes, interruptions, and erases.

In **Calculator**, verify `2+3×4` gives `14`, `(2+3)×4` gives `20`, and `6÷0` displays an error. **AC** clears the expression and result.

Choose **Camera permission**, or launch with `--ez requestCamera true`. The fixture records Android's grant, denial or cancellation callback. It never accesses the camera hardware.

A repeated fixed layout cannot establish real-world accuracy. To evaluate a 99.9% target, predefine representative tasks and measure first-attempt outcomes across independent sessions, devices, apps, languages and layouts. Report wrong actions separately from safe refusals and misses. With independent representative trials and zero failures, 2,995 successes yield a one-sided 95% lower confidence bound of at least 99.9% (0.05 raised to the power 1/2995). Use separate samples for separate gesture claims.
