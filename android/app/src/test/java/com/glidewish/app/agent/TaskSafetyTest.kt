package com.glidewish.app.agent

import org.junit.Assert.*
import org.junit.Test

class TaskSafetyTest {
    @Test fun removeThatAppUsesOnlyTheAppJustLeft() {
        val last = LastHomeApp("Notes", 1000)
        for (phrase in listOf("remove that app from the background tabs", "remove it from phone tabs",
            "remove that app from the background tabs or the phone tabs")) {
            assertEquals("Notes", TaskSafety.resolve(phrase, "that app", last, 1500))
            assertEquals("Notes", TaskSafety.resolve(phrase, "Notes", last, 1500))
            assertNull(TaskSafety.resolve(phrase, "WhatsApp", last, 1500))
            assertNull(TaskSafety.resolve(phrase, "it", null, 1500))
            assertNull(TaskSafety.resolve(phrase, "it", last, 200000))
        }
        assertNull(TaskSafety.resolve("close that app", "Notes", last, 1200))
        assertNull(TaskSafety.resolve("don't remove that app from recents", "Notes", last, 1200))
        assertTrue(TaskSafety.removalRequested("remove WhatsApp from phone tabs", "WhatsApp"))
    }

    @Test fun oneApprovalHandlesDelayedWhatsAppDialog() = kotlinx.coroutines.runBlocking {
        var prompts = 0
        var reads = 0
        val clicks = mutableListOf<String>()
        val result = LocalDeleteFlow.run(
            approve = { prompts++; true },
            open = { clicks.add("delete") },
            read = { if (++reads < 4) null else DeleteDialog("com.whatsapp", 42, "stable") },
            clickLocal = { clicks.add("delete for me") },
            pause = {}
        )
        assertTrue(result)
        assertEquals(1, prompts)
        assertEquals(listOf("delete", "delete for me"), clicks)
    }

    @Test fun cancellationAndUnstableDialogCannotDelete() = kotlinx.coroutines.runBlocking {
        var reads = 0
        for (allowed in listOf(false, true)) {
            assertFalse(LocalDeleteFlow.run({ allowed }, { check(allowed); true },
                { DeleteDialog("com.whatsapp", ++reads, "moving") },
                { error("unexpected click") }, {}))
        }
    }

    @Test fun failedSelectionLeavesDeleteAvailableButATapConsumesIt() = kotlinx.coroutines.runBlocking {
        val history = GestureHistory()
        val owner = "com.whatsapp"
        val dialog = DeleteDialog(owner, 42, "stable")
        var toolbarTaps = 0
        var localTaps = 0
        suspend fun attempt(selectionReady: Boolean) = LocalDeleteFlow.run(
            approve = { selectionReady },
            open = {
                history.beginChatAction(owner, "delete").also { if (it) toolbarTaps++ }
            },
            read = { dialog },
            clickLocal = { localTaps++; true },
            pause = {},
        )
        assertFalse(attempt(selectionReady = false))
        assertFalse(history.attemptedChatAction(owner, "delete"))
        assertTrue(attempt(selectionReady = true))
        assertTrue(history.attemptedChatAction(owner, "delete message"))
        assertFalse(attempt(selectionReady = true))
        assertEquals(1, toolbarTaps)
        assertEquals(1, localTaps)
    }

    @Test fun ordinaryCloseNeverDismissesTask() {
        for (request in listOf("", "close the app", "close Notes", "close this app",
            "close Notes and keep it in the background", "close Notes but don't remove it from Recents",
            "close Notes then show recent apps", "close the browser tab", "do not close Notes from Recents",
            "remove WhatsApp from Recents", "close Notes and remove WhatsApp from background tabs")) {
            assertFalse(request, TaskSafety.removalRequested(request, "Notes"))
        }
    }

    @Test fun explicitRemovalIsLimitedToNamedApps() {
        assertTrue(TaskSafety.removalRequested("remove Notes from the background tabs", "Notes"))
        assertTrue(TaskSafety.removalRequested("close Notes from Recent Apps", "Notes"))
        assertTrue(TaskSafety.removalRequested("dismiss the Notes card from Recents", "Notes"))
        assertTrue(TaskSafety.removalRequested("close Flip kart and WhatsApp from the background", "Flipkart"))
        assertTrue(TaskSafety.removalRequested("close Flip kart and WhatsApp from the background", "WhatsApp"))
        assertTrue(TaskSafety.removalRequested("close yourself from recents", "Glidewish"))
        assertFalse(TaskSafety.removalRequested("close Glidewish", "Glidewish"))
    }

    @Test fun multipleAppsAcrossCarouselWithOneStalledFrame() = kotlinx.coroutines.runBlocking {
        val pages = mutableListOf("WhatsApp", "Glidewish", "Flipkart", "Notes", "Settings")
        var page = 2
        var stalled = true
        val dismissed = mutableListOf<String>()
        for (query in listOf("Flipkart", "WhatsApp", "Notes")) {
            val found = TaskSafety.scan(
                { TaskSafety.matches(pages[page], query) },
                { listOf(pages[page] to 500) }
            ) { right ->
                if (stalled) stalled = false
                else page = (page + if (right) 1 else -1).coerceIn(0, pages.lastIndex)
                true
            }
            assertTrue(found)
            dismissed.add(pages.removeAt(page))
            page = minOf(page, pages.lastIndex)
        }
        assertEquals(listOf("Flipkart", "WhatsApp", "Notes"), dismissed)
        assertEquals(listOf("Glidewish", "Settings"), pages)
    }

    @Test fun exactLabelsOnly() {
        assertTrue(TaskSafety.matches("WhatsApp", "WhatsApp"))
        assertTrue(TaskSafety.matches("Flipkart", "Flip kart app"))
        assertFalse(TaskSafety.matches("WhatsApp Business", "WhatsApp"))
        assertFalse(TaskSafety.matches("Whats", "WhatsApp"))
        assertFalse(TaskSafety.matches("Glidewish", "your Notes app"))
    }

    @Test fun selfRequiresExplicitRequest() {
        assertFalse(TaskSafety.selfRequested("close Notes from background tabs"))
        assertFalse(TaskSafety.selfRequested("Glidewish close WhatsApp"))
        assertTrue(TaskSafety.selfRequested("please close Glidewish from recents"))
    }

    @Test fun neverSwipeStaleOrAmbiguousCard() {
        val current = listOf("Notes", "Glidewish")
        assertEquals(0, TaskSafety.index(current, "Notes"))
        assertNull(TaskSafety.index(current.reversed(), "WhatsApp"))
        assertNull(TaskSafety.index(current + "Notes", "Notes"))
        assertNull(TaskSafety.index(listOf("Glidewish"), "Notes"))
    }

    @Test fun localApprovalCannotExpandOrOutliveDialog() {
        val approval = LocalDeleteApproval("com.whatsapp", 42, "dialog", 500)
        assertTrue(approval.covers("delete for me", "com.whatsapp", 42, "dialog", 499))
        assertFalse(approval.covers("delete for everyone", "com.whatsapp", 42, "dialog", 499))
        assertFalse(approval.covers("delete for me", "com.whatsapp", 43, "dialog", 499))
        assertFalse(approval.covers("delete for me", "com.whatsapp", 42, "changed", 499))
        assertFalse(approval.covers("delete for me", "com.whatsapp", 42, "dialog", 501))
    }
}
