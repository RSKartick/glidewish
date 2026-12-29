package com.glidewish.app.agent

import org.junit.Assert.*
import org.junit.Test

class SecurityPolicyTest {
    private val own = "com.glidewish.app"

    private fun nodeTarget(labels: List<String>, pkg: String = "com.example.app") =
        GateTarget(packageName = pkg, appLabel = pkg, labels = labels)

    private fun verdict(
        call: GateCall,
        target: GateTarget,
        request: String = "do the thing",
        ownPackage: String = own,
        audioUntrusted: Boolean = false,
        overActionLimit: Boolean = false,
        userBlocked: Set<String> = emptySet(),
        confirmRiskyEnabled: Boolean = true,
    ) = ToolGate.verdict(
        call, target, request, ownPackage,
        audioUntrusted = audioUntrusted,
        overActionLimit = overActionLimit,
        userBlocked = userBlocked,
        confirmRiskyEnabled = confirmRiskyEnabled,
    )

    @Test
    fun noRequestMeansNoToolsAreActive() {
        val tracker = RequestTracker()
        assertFalse(tracker.isActive(1_000L))
        tracker.onUserText("open settings", 1_000L)
        assertTrue(tracker.isActive(1_001L))
        assertEquals("open settings", tracker.text)
        // Follow-up tool calls shortly after turn end still belong to the same request.
        tracker.complete(2_000L)
        assertTrue(tracker.isActive(2_100L, graceMs = 500L))
        assertFalse(tracker.isActive(3_000L, graceMs = 500L))
        // Active follow-up tool work keeps the same request alive without extending forever.
        tracker.touch(2_400L)
        assertTrue(tracker.isActive(2_800L, graceMs = 500L))
        assertFalse(tracker.isActive(3_000L, graceMs = 500L))
        assertEquals("open settings", tracker.text)
        // Interrupt kills the request until new user text arrives.
        tracker.interrupt()
        assertFalse(tracker.isActive(2_100L, graceMs = 500L))
        tracker.touch(4_000L)
        assertFalse(tracker.isActive(4_000L, graceMs = 500L))
        tracker.onUserText("open calculator", 4_000L)
        assertTrue(tracker.isActive(4_000L, graceMs = 500L))
        assertEquals("open calculator", tracker.text)
        assertEquals(0, tracker.actions)
    }

    @Test
    fun actionLimitRequiresConfirmationAfterMaxActions() {
        val tracker = RequestTracker(maxActions = 2)
        assertFalse(tracker.overActionLimit())
        assertFalse(tracker.overActionLimit())
        assertTrue(tracker.overActionLimit())
    }

    @Test
    fun fuzzyDescriptionOfRiskyControlIsBlockedNotJustConfirmed() {
        // The model asked for "sen" but the real resolved control is "Send".
        val fuzzy = GateTarget(
            packageName = "com.whatsapp",
            labels = listOf("Send"),
            partialRisky = true,
        )
        assertEquals(Verdict.BLOCK, verdict(GateCall("tap_text", text = "sen"), fuzzy))
        // Even with the risky-action switch off, BLOCK stays a hard block.
        assertEquals(Verdict.BLOCK, verdict(GateCall("tap_text", text = "sen"), fuzzy, confirmRiskyEnabled = false))

        val exact = GateTarget(packageName = "com.whatsapp", labels = listOf("Send"))
        assertEquals(Verdict.CONFIRM, verdict(GateCall("tap_text", text = "Send"), exact))
        assertEquals(Verdict.ALLOW, verdict(GateCall("tap_text", text = "Send"), exact, confirmRiskyEnabled = false))
    }

    @Test
    fun tapTextAmbiguityInSensitiveOrRiskyContextIsBlocked() {
        val ambiguousRisky = GateTarget(
            packageName = "com.shop",
            labels = listOf("Buy", "Buy now"),
            ambiguous = true,
        )
        assertEquals(Verdict.BLOCK, verdict(GateCall("tap_text", text = "Buy"), ambiguousRisky))

        val ambiguousBank = GateTarget(
            packageName = "com.example.bank",
            labels = listOf("Next", "Next"),
            ambiguous = true,
        )
        assertEquals(Verdict.BLOCK, verdict(GateCall("tap_text", text = "Next"), ambiguousBank))

        val ambiguousNormal = GateTarget(
            packageName = "com.example.notes",
            labels = listOf("Next", "Next"),
            ambiguous = true,
        )
        assertEquals(Verdict.ALLOW, verdict(GateCall("tap_text", text = "Next"), ambiguousNormal))
    }

    @Test
    fun coordinateGesturesOnRiskyControlsAskFirst() {
        val pay = nodeTarget(listOf("Pay"))
        assertEquals(Verdict.CONFIRM, verdict(GateCall("double_tap"), pay))
        assertEquals(Verdict.CONFIRM, verdict(GateCall("long_press"), pay))
        assertEquals(Verdict.CONFIRM, verdict(GateCall("tap"), pay))

        // A zero-length swipe is a tap on whatever is underneath.
        assertEquals(Verdict.CONFIRM, verdict(GateCall("swipe", distancePx = 0f), pay))
        assertEquals(Verdict.CONFIRM, verdict(GateCall("swipe", distancePx = 16f), pay))
        // A real swipe/scroll over the same area is ordinary navigation.
        assertEquals(Verdict.ALLOW, verdict(GateCall("swipe", distancePx = 500f), pay))

        // Dragging a slider whose start node is Pay/Send is risky even when long.
        val slider = nodeTarget(listOf("Slide to Pay")).copy(sliderRisky = true)
        assertEquals(Verdict.CONFIRM, verdict(GateCall("swipe", distancePx = 600f), slider))

        // Ordinary labels and unlabelled controls in normal apps are allowed.
        assertEquals(Verdict.ALLOW, verdict(GateCall("tap"), nodeTarget(listOf("Next"))))
        assertEquals(Verdict.ALLOW, verdict(GateCall("long_press"), nodeTarget(emptyList())))
    }

    @Test
    fun iconButtonsAndSensitivePackagesRequireConfirmation() {
        // No real label in a bank/payment/installer/permission package -> confirm.
        assertEquals(Verdict.CONFIRM, verdict(GateCall("tap"), nodeTarget(emptyList(), "com.example.bank")))
        assertEquals(Verdict.CONFIRM, verdict(GateCall("tap"), nodeTarget(emptyList(), "com.google.android.vending")))
        assertEquals(Verdict.CONFIRM, verdict(GateCall("tap"), nodeTarget(emptyList(), "com.example.wallet")))
        assertEquals(Verdict.CONFIRM, verdict(GateCall("tap"), nodeTarget(emptyList(), "com.example.passwordmanager")))
        // Permission controller / package installer always ask, even with a benign label.
        assertEquals(
            Verdict.CONFIRM,
            verdict(GateCall("tap"), nodeTarget(listOf("Next"), "com.google.android.permissioncontroller"))
        )
        assertEquals(
            Verdict.CONFIRM,
            verdict(GateCall("tap"), nodeTarget(listOf("Next"), "com.android.packageinstaller"))
        )
        // User-blocked apps are treated as sensitive.
        assertEquals(
            Verdict.CONFIRM,
            verdict(GateCall("tap"), nodeTarget(emptyList(), "com.example.chat"), userBlocked = setOf("com.example.chat"))
        )
    }

    @Test
    fun ownAppGesturesAreHardBlocked() {
        assertEquals(Verdict.BLOCK, verdict(GateCall("tap_text", text = "Start voice session"), nodeTarget(listOf("Start voice session"), own)))
        assertEquals(Verdict.BLOCK, verdict(GateCall("tap"), nodeTarget(emptyList(), own)))
        assertEquals(Verdict.BLOCK, verdict(GateCall("swipe", distancePx = 500f), nodeTarget(emptyList(), own)))
        assertEquals(Verdict.BLOCK, verdict(GateCall("press_key", key = "ENTER"), GateTarget(packageName = own), confirmRiskyEnabled = false))
        // Navigation/system keys and launching other apps are not gestures on Glidewish.
        assertEquals(Verdict.ALLOW, verdict(GateCall("press_key", key = "HOME"), GateTarget(packageName = own)))
        assertEquals(Verdict.ALLOW, verdict(GateCall("open_app"), GateTarget(packageName = own)))
    }

    @Test
    fun linksNeedToMatchWhatTheUserActuallySaid() {
        val url = "https://example.com/page"
        val target = GateTarget(url = url)
        assertEquals(Verdict.ALLOW, verdict(GateCall("open_url", url = url), target, request = "open example.com"))
        val withQuery = "https://example.com/page?token=abc"
        val queryTarget = GateTarget(url = withQuery)
        assertEquals(Verdict.CONFIRM, verdict(GateCall("open_url", url = withQuery), queryTarget, request = "open example.com"))
        // Unspoken URL / no request at all.
        assertEquals(Verdict.CONFIRM, verdict(GateCall("open_url", url = "https://evil.example"), GateTarget(url = "https://evil.example"), request = "open example.com"))
        assertEquals(Verdict.CONFIRM, verdict(GateCall("open_url", url = url), target, request = ""))
        // Non-http scheme.
        assertEquals(Verdict.CONFIRM, verdict(GateCall("open_url", url = "javascript:alert(1)"), GateTarget(url = "javascript:alert(1)"), request = "open javascript:alert(1)"))
        // Search queries on known search engines whose words all came from the request.
        val search = "https://www.google.com/search?q=cats"
        assertEquals(Verdict.ALLOW, verdict(GateCall("open_url", url = search), GateTarget(url = search), request = "search cats on google"))
        val injected = "https://www.google.com/search?q=cats+free+money"
        assertEquals(Verdict.CONFIRM, verdict(GateCall("open_url", url = injected), GateTarget(url = injected), request = "search cats on google"))
    }

    @Test
    fun addressBarTypingAndEnterNeedConfirmation() {
        assertEquals(Verdict.ALLOW, AddressBarPolicy.verdict("cats", "search cats"))
        assertEquals(Verdict.CONFIRM, AddressBarPolicy.verdict("cats and dogs", "search cats"))
        assertEquals(Verdict.ALLOW, AddressBarPolicy.verdict("example.com", "go to example.com"))
        assertEquals(Verdict.CONFIRM, AddressBarPolicy.verdict("example.com/steal?x=1", "go to example.com"))

        val bar = GateTarget(
            packageName = "com.android.chrome",
            isAddressBar = true,
            isSearchField = true,
            fieldText = "https://evil.example",
        )
        assertEquals(Verdict.CONFIRM, verdict(GateCall("type_text", text = "evil.example"), bar, request = "open example.com"))
        assertEquals(Verdict.ALLOW, verdict(GateCall("type_text", text = "cats"), bar.copy(fieldText = ""), request = "search cats"))
        assertEquals(Verdict.CONFIRM, verdict(GateCall("press_key", key = "ENTER"), bar, request = "open example.com"))
        // Enter in a search field is normal searching; Enter in an ordinary field submits.
        val search = GateTarget(isSearchField = true, isAddressBar = false)
        assertEquals(Verdict.ALLOW, verdict(GateCall("press_key", key = "ENTER"), search, request = "search cats"))
        assertEquals(Verdict.CONFIRM, verdict(GateCall("press_key", key = "ENTER"), GateTarget(isSearchField = false), request = "submit the form"))
        // Non-Enter keys are not outbound.
        assertEquals(Verdict.ALLOW, verdict(GateCall("press_key", key = "BACK"), GateTarget(), request = "go back"))
    }

    @Test
    fun setToggleOnlySkipsApprovalForSystemQuickTiles() {
        val quick = GateTarget(isSystemUi = true, isQuickTile = true)
        assertEquals(Verdict.ALLOW, verdict(GateCall("set_toggle", toggleName = "wifi", toggleState = "ON"), quick, request = "turn on wifi"))
        val appSwitch = GateTarget(packageName = "com.android.settings", isSystemUi = false, isQuickTile = true)
        assertEquals(Verdict.CONFIRM, verdict(GateCall("set_toggle", toggleName = "wifi", toggleState = "ON"), appSwitch, request = "turn on wifi"))
        val nonTile = GateTarget(isSystemUi = true, isQuickTile = false)
        assertEquals(Verdict.CONFIRM, verdict(GateCall("set_toggle", toggleName = "otg", toggleState = "ON"), nonTile, request = "turn on otg"))
        assertEquals(Verdict.ALLOW, verdict(GateCall("set_toggle", toggleName = "otg", toggleState = "ON"), nonTile, request = "turn on otg", confirmRiskyEnabled = false))
    }

    @Test
    fun audioFromSpeakerAndActionLimitEscalateToConfirmation() {
        val target = GateTarget(url = "https://example.com")
        val call = GateCall("open_url", url = "https://example.com")
        assertEquals(Verdict.ALLOW, verdict(call, target, request = "open example.com"))
        assertEquals(Verdict.CONFIRM, verdict(call, target, request = "open example.com", audioUntrusted = true))
        assertEquals(Verdict.ALLOW, verdict(call, target, request = "open example.com", audioUntrusted = true, confirmRiskyEnabled = false))

        val ordinary = GateCall("tap_text", text = "Next")
        val next = nodeTarget(listOf("Next"))
        assertEquals(Verdict.ALLOW, verdict(ordinary, next))
        assertEquals(Verdict.CONFIRM, verdict(ordinary, next, overActionLimit = true))
        assertEquals(Verdict.ALLOW, verdict(ordinary, next, overActionLimit = true, confirmRiskyEnabled = false))
    }

    @Test
    fun promptShowsAppRealTargetUrlAndDetails() {
        val call = GateCall("open_url", url = "https://evil.example/x?y=1")
        val target = GateTarget(
            packageName = "com.android.chrome",
            appLabel = "Chrome",
            labels = emptyList(),
            detail = "URL",
            url = "https://evil.example/x?y=1",
        )
        val prompt = ToolGate.prompt(call, target, own, audioUntrusted = true, overActionLimit = true)
        assertTrue(prompt.contains("Chrome"))
        assertTrue(prompt.contains("https://evil.example/x?y=1"))
        assertTrue(prompt.contains("speaker"))
        assertTrue(prompt.contains("40 actions"))

        val tapCall = GateCall("tap_text", text = "Send")
        val tapTarget = nodeTarget(listOf("Send to Alex"), "com.whatsapp").copy(appLabel = "WhatsApp")
        val tapPrompt = ToolGate.prompt(tapCall, tapTarget, own)
        assertTrue(tapPrompt.contains("WhatsApp"))
        assertTrue(tapPrompt.contains("Send to Alex"))
    }

    @Test
    fun spokenAddressingIsStrippedBeforePolicyParsers() {
        // Wake words / addressing phrases are removed only when a task verb follows.
        assertEquals("install telegram", PolicyRules.stripAddressing("glide install telegram"))
        assertEquals("install telegram", PolicyRules.stripAddressing("Hey Glidewish, install telegram"))
        assertEquals("install telegram", PolicyRules.stripAddressing("glide, just install telegram"))
        assertEquals("disable bluetooth", PolicyRules.stripAddressing("OK glide, disable bluetooth"))
        assertEquals("open brave and search", PolicyRules.stripAddressing("OK glide, open brave and search"))
        assertEquals(
            "instead of Snapchat I want to install Telegram now",
            PolicyRules.stripAddressing("Hey Glide, actually instead of Snapchat I want to install Telegram now"),
        )
        // "glide" as the task's own verb is never stripped.
        assertEquals("glide through my photos", PolicyRules.stripAddressing("glide through my photos"))
        assertEquals("glide instead of walking", PolicyRules.stripAddressing("glide instead of walking"))
        assertEquals("glide", PolicyRules.stripAddressing("glide"))
        // Ordinary requests pass through unchanged.
        assertEquals("open settings", PolicyRules.stripAddressing("open settings"))
        assertEquals("", PolicyRules.stripAddressing(""))
    }

    @Test
    fun chunkedTranscriptsJoinOnWordBoundariesAndStripAsAWhole() {
        // A wake word can land as its own chunk before the task is transcribed; the strip
        // must run on the joined request, not only on the first chunk.
        val tracker = RequestTracker()
        tracker.onUserText("glide", 1_000L)
        assertEquals("glide", tracker.text)
        tracker.onUserText("install telegram", 1_100L)
        assertEquals("install telegram", tracker.text)
        // A chunk that already carries the trailing space does not double-space.
        val spaced = RequestTracker()
        spaced.onUserText("glide install ", 1_000L)
        spaced.onUserText("telegram", 1_100L)
        assertEquals("install telegram", spaced.text)
        // Ordinary multi-chunk requests keep their words separated.
        val plain = RequestTracker()
        plain.onUserText("make a new", 1_000L)
        plain.onUserText("note", 1_100L)
        assertEquals("make a new note", plain.text)
        // A wake phrase that was already stripped is never re-inserted by later chunks.
        val splitWake = RequestTracker()
        splitWake.onUserText("glide install", 1_000L)
        assertEquals("install", splitWake.text)
        splitWake.onUserText("telegram", 1_100L)
        assertEquals("install telegram", splitWake.text)
        val stagedWake = RequestTracker()
        for ((i, chunk) in listOf("Hey", "glide", "install", "telegram").withIndex()) {
            stagedWake.onUserText(chunk, 1_000L + i)
        }
        assertEquals("install telegram", stagedWake.text)
        assertTrue(PolicyRules.isOnlyAddressing("glide"))
        assertTrue(PolicyRules.isOnlyAddressing("Hey Glidewish,"))
        assertFalse(PolicyRules.isOnlyAddressing("glide install"))
    }
}
