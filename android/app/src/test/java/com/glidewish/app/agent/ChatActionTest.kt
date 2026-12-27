package com.glidewish.app.agent

import org.junit.Assert.*
import org.junit.Test

class ChatActionTest {
    @Test fun twoRequestedDraftsCanUseTheSameSendButtonOnceEach() {
        val history = GestureHistory()
        val request = "Send Hi one and Hi two"
        val first = ChatChecks.PendingSend("chat", 8, "Hi one")
        val second = first.copy(draft = "Hi 2")
        assertTrue(history.beginTextSend(first, request))
        assertFalse(history.beginTextSend(first, request))
        assertFalse(history.beginTextSend(first.copy(draft = "HI ONE!"), request))
        assertTrue(history.beginTextSend(second, request))
        assertFalse(history.beginTextSend(second, request))
        assertFalse(history.beginTextSend(first.copy(draft = "Hi three"), request))
        assertTrue(GestureHistory().beginTextSend(second, "Send Hi two again"))
    }

    @Test fun additionalDraftRequiresAMultipleMessageRequest() {
        val history = GestureHistory()
        val first = ChatChecks.PendingSend("chat", 8, "Hi")
        assertTrue(history.beginTextSend(first, "Send Hi"))
        assertFalse(history.beginTextSend(first.copy(draft = "How are you"), "Send Hi"))
    }

    @Test fun quoteMustMatchTheOriginalAndCurrentWindow() {
        val quote = ChatChecks.VerifiedQuote("signal", 3, "Meet at five")
        assertTrue(quote.matches("signal", 3, "Meet at five"))
        assertFalse(quote.matches("signal", 3, null))
        assertFalse(quote.matches("signal", 3, "Meet at six"))
        assertFalse(quote.matches("signal", 4, "Meet at five"))
    }
    @Test fun completeLocalDeletionFromEitherExactToolLabel() {
        for (label in listOf("Delete", "Delete message", "Delete for me"))
            assertTrue(label, ChatChecks.localDeleteLabel(label))
        for (label in listOf("Delete for everyone", "Delete chat", "Delete all", "Clear chat"))
            assertFalse(label, ChatChecks.localDeleteLabel(label))
    }

    @Test fun resumingDeletionCannotSwitchToAnotherMessageOrDuplicate() {
        val older = Bubble("Hi", 160, 230, selected = true)
        assertTrue(ChatChecks.resumesSelection(older, "OLDEST", "Hi", "OLDEST"))
        assertFalse(ChatChecks.resumesSelection(older, "OLDEST", "Hi", "NEWEST"))
        assertFalse(ChatChecks.resumesSelection(older, "OLDEST", "Hi there", "OLDEST"))
    }

    @Test fun modelRetriesNeverAskOrDispatchTwice() {
        val history = GestureHistory()
        assertTrue(history.beginChatAction("app", "Send"))
        assertFalse(history.beginChatAction("app", "send message"))
        assertFalse(history.beginChatAction("app", "Send"))
        assertTrue(history.beginChatAction("app", "delete messages"))
        assertFalse(history.beginChatAction("app", "Delete"))
        assertTrue(GestureHistory().beginChatAction("app", "Send"))
    }

    @Test fun exactToolbarAliasesNeverIncludeDeleteScopeOrOtherActions() {
        assertTrue(ChatChecks.sameButton("delete", "Delete message"))
        assertTrue(ChatChecks.sameButton("send message", "Send"))
        assertFalse(ChatChecks.sameButton("Delete", "Delete for everyone"))
        assertFalse(ChatChecks.sameButton("Delete for me", "Delete"))
        assertFalse(ChatChecks.sameButton("Send", "Send money"))
        assertFalse(ChatChecks.sameButton("Delete", "Delete chat"))
    }

    @Test fun refuseApprovalForMissingOrChangedDraftOrButton() {
        assertFalse(ChatChecks.readyToSend(null, null, true))
        assertFalse(ChatChecks.readyToSend("", "", true))
        assertFalse(ChatChecks.readyToSend("hello", "edited", true))
        assertFalse(ChatChecks.readyToSend("hello", "hello", false))
        assertTrue(ChatChecks.readyToSend("hello", "hello", true))
    }

    @Test fun whatsappPlaceholderIsEmptyOnlyWithSendAbsent() {
        assertEquals("", ChatChecks.draft("Message", false, null, null, false))
        assertEquals("Message", ChatChecks.draft("Message", false, null, null, true))
        assertEquals("", ChatChecks.draft("Write here", false, "Write here", null, false))
        assertEquals("Hi", ChatChecks.draft("Hi", false, null, null, false))

        val after = listOf(Bubble("Hi", 200, 260))
        val emptyComposer = ChatChecks.draft("Message", false, null, null, false)
        assertTrue(ChatChecks.appeared("Hi", emptyComposer, emptyList(), after))
        assertFalse(ChatChecks.appeared("Hi", null, emptyList(), after))
    }

    @Test fun sendCannotCarryToAnotherWindowOrEditedDraft() {
        val pending = ChatChecks.PendingSend("chat", 4, "Hi")
        assertTrue(pending.matches("chat", 4, "Hi", sameButton = true))
        assertFalse(pending.matches("chat", 5, "Hi", sameButton = true))
        assertFalse(pending.matches("other", 4, "Hi", sameButton = true))
        assertFalse(pending.matches("chat", 4, "Edited", sameButton = true))
        assertFalse(pending.matches("chat", 4, "Hi", sameButton = false))
    }
}
