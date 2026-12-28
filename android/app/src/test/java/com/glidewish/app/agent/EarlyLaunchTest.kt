package com.glidewish.app.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EarlyLaunchTest {
    private val brave = EarlyLaunch.App("Brave", "com.brave.browser", browser = true)
    private val beta = EarlyLaunch.App("Brave Beta", "com.brave.browser_beta", browser = true)
    private val apps = listOf(brave, beta, EarlyLaunch.App("Notes", "demo.notes"))

    @Test fun launchesFromAClauseBeforeTheTaskIsComplete() {
        assertEquals(brave, EarlyLaunch.match("Open Brave browser and find", apps))
        assertEquals(brave, EarlyLaunch.match("Brave browser, open it and look", apps))
        assertEquals(beta, EarlyLaunch.match("Please open Brave Beta, then", apps))
    }

    @Test fun waitsOnAmbiguousAndRevisedSpeech() {
        assertNull(EarlyLaunch.match("Open Brave", apps))
        assertNull(EarlyLaunch.match("Open Brave browser, no, don't open it", apps))
        assertNull(EarlyLaunch.match("If you open Brave browser and", apps))
        assertNull(EarlyLaunch.match("Open Brave browser settings", apps))
        assertNull(EarlyLaunch.match("Send a note in Brave browser", apps))
        assertNull(EarlyLaunch.match("Open Brave browser and", apps + brave.copy(packageName = "other.brave")))
    }
}
