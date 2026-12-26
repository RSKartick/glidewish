package com.glidewish.app.agent

import org.junit.Assert.*
import org.junit.Test

class RecentsRequestTest {
    @Test fun explicitVoiceRequestsMatchOnlyTheNamedCard() {
        for (phrase in listOf("Remove WhatsApp from background tabs.",
            "Remove Whats App, from the background tabs.",
            "Remove WhatsApp from my recent apps.",
            "Swipe away WhatsApp from the app switcher.",
            "Remove WhatsApp from the back ground tabs.")) {
            assertEquals(phrase, "WhatsApp", TaskSafety.resolve(phrase, "WhatsApp", null, 100))
            assertNull(TaskSafety.resolve(phrase, "WhatsApp Business", null, 100))
            assertNull(TaskSafety.resolve(phrase, "Glidewish", null, 100))
        }
    }

    @Test fun unrelatedOrNegativeSpeechCannotRemoveACard() {
        for (phrase in listOf("Close WhatsApp", "Open WhatsApp from background tabs",
            "Don't remove WhatsApp from background tabs", "Remove WhatsApp Business from Recents",
            "Remove WhatsApp from background tabs? No, cancel", "Remove WhatsApp from background settings")) {
            assertNull(phrase, TaskSafety.resolve(phrase, "WhatsApp", null, 100))
        }
    }
}
