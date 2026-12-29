package com.glidewish.app.agent

import org.junit.Assert.*
import org.junit.Test

class ChatConfirmationTest {
    @Test fun signalFollowupIsDirectAndAReplyToAMessageRequiresAQuote() {
        assertTrue(ChatConfirmation.direct("In the same chat send another message", "send", textChat = true))
        assertTrue(ChatConfirmation.direct("Reply to that message saying yes", "send", textChat = true))
        assertTrue(ChatConfirmation.needsQuotedReply("Reply to that message saying yes"))
        assertTrue(ChatConfirmation.needsQuotedReply("Reply on a message in Signal"))
        assertTrue(ChatConfirmation.needsQuotedReply("Reply to \"Meet at five\" with okay"))
        assertFalse(ChatConfirmation.needsQuotedReply("Send another message in the same chat"))
        assertFalse(ChatConfirmation.direct("Send another message", "send", textChat = true, enabled = true))
    }
    @Test fun todayScopeRequiresTheUsersSentMessagesInThisChat() {
        assertTrue(ChatConfirmation.allowsMyMessagesToday("Delete all the messages that I sent today"))
        assertTrue(ChatConfirmation.allowsMyMessagesToday("Please delete the messages I sent today in this chat"))
        assertFalse(ChatConfirmation.allowsMyMessagesToday("Delete all messages today"))
        assertFalse(ChatConfirmation.allowsMyMessagesToday("Delete all messages that I sent yesterday"))
        assertFalse(ChatConfirmation.allowsMyMessagesToday("Delete all the messages that I sent today for everyone"))
        assertFalse(ChatConfirmation.allowsMyMessagesToday("Delete all messages I sent today across all chats"))
        assertFalse(ChatConfirmation.allowsMyMessagesToday("Delete all messages that I sent today except the first"))
        assertFalse(ChatConfirmation.allowsMyMessagesToday("Don't delete all messages that I sent today"))
    }
    @Test fun pluralOrCountedRequestsAuthorizeOnlyTheRequestedBatch() {
        assertTrue(ChatConfirmation.allowsLocalDeleteCount("Delete the last three messages", 3))
        assertFalse(ChatConfirmation.allowsLocalDeleteCount("Delete the last three messages", 1))
        assertTrue(ChatConfirmation.allowsLocalDeleteCount("Delete both messages", 2))
        assertTrue(ChatConfirmation.allowsLocalDeleteCount("Delete the last two", 2))
        assertFalse(ChatConfirmation.allowsLocalDeleteCount("Delete the last two", 1))
        assertFalse(ChatConfirmation.allowsLocalDeleteCount("Delete both messages", 3))
        assertTrue(ChatConfirmation.allowsLocalDeleteCount("Delete these older messages", 2))
        assertFalse(ChatConfirmation.allowsLocalDeleteCount("Delete the older message", 2))
        assertTrue(ChatConfirmation.allowsLocalDeleteCount("Delete the older message again", 1))
        assertFalse(ChatConfirmation.allowsLocalDeleteCount("Delete all messages", 2))
        assertFalse(ChatConfirmation.allowsLocalDeleteCount("Delete both messages for everyone", 2))
    }

    @Test fun defaultsToDirectMessageActions() {
        assertFalse(ChatConfirmation.DEFAULT)
        assertTrue(ChatConfirmation.direct("Open WhatsApp, then please send Hi", "send", textChat = true))
        assertTrue(ChatConfirmation.direct("Send Hi to Sam", "send", textChat = true))
        assertTrue(ChatConfirmation.direct("Message Sam I'll be late", "send", textChat = true))
        assertTrue(ChatConfirmation.direct("DM Sam that I'm on my way", "send", textChat = true))
        assertTrue(ChatConfirmation.direct("Open WhatsApp and delete the latest Hi", "delete", localDelete = true))
    }

    @Test fun explicitPreferenceAndOtherRisksWin() {
        assertFalse(ChatConfirmation.direct("Send Hi", "send", textChat = true, enabled = true))
        assertFalse(ChatConfirmation.direct("Delete Hi", "delete", localDelete = true, enabled = true))
        assertFalse(ChatConfirmation.direct("Send Hi", "send", textChat = true, extraRisk = true))
        assertFalse(ChatConfirmation.direct("Send a file", "send"))
        assertFalse(ChatConfirmation.direct("Delete the chat", "delete"))
        assertFalse(ChatConfirmation.direct("Delete for everyone", "delete", localDelete = true))
        assertFalse(ChatConfirmation.direct("Pay Sam", "pay", textChat = true))
    }

    @Test fun draftOrSelectionAloneDoesNotAuthorize() {
        for (request in listOf("", "Type Hi", "Read the text", "Type send", "Don't send", "do not send it", "Can you see the send button?", "Read this message", "Message from Sam", "DM list", "Show message history")) {
            assertFalse(request, ChatConfirmation.direct(request, "send", textChat = true))
        }
        assertFalse(ChatConfirmation.direct("Select Hi", "delete", localDelete = true))
        assertFalse(ChatConfirmation.direct("Send hi", "delete", localDelete = true))
    }

    @Test fun quotedMessageDoesNotControlApproval() {
        assertTrue(ChatConfirmation.direct("""Send "No, wait for me" to Sam""", "send", textChat = true))
        assertTrue(ChatConfirmation.direct("Send “I can’t stop by” to Sam", "send", textChat = true))
        assertFalse(ChatConfirmation.direct("""Don't send "Yes" to Sam""", "send", textChat = true))
        assertFalse(ChatConfirmation.direct("""Type "Hi then send it" """, "send", textChat = true))
    }

    @Test fun aSelectedBubbleDoesNotAuthorizeDeletingAConversation() {
        assertFalse(ChatConfirmation.direct("Delete this chat", "delete", localDelete = true))
        assertFalse(ChatConfirmation.direct("Delete all messages", "delete", localDelete = true))
    }

    @Test fun temporalBeforeReferenceIsDirectButPauseBeforeDeletingIsNot() {
        val request = "delete the message that was sent before the hi message"
        assertTrue(ChatConfirmation.direct(request, "delete", localDelete = true))
        assertTrue(ChatConfirmation.allowsLocalDeleteCount(request, 1))
        assertFalse(ChatConfirmation.allowsLocalDeleteCount(request, 2))
        assertFalse(ChatConfirmation.direct("Wait before deleting the hi message", "delete", localDelete = true))
        assertFalse(ChatConfirmation.direct("Delete the hi message before I change my mind", "delete", localDelete = true))
        assertFalse(ChatConfirmation.direct("Think before deleting the hi message", "delete", localDelete = true))
        assertFalse(ChatConfirmation.direct("Don't delete the message before the hi message", "delete", localDelete = true))
        assertFalse(ChatConfirmation.direct("Delete the message before the meeting", "delete", localDelete = true))
        assertFalse(ChatConfirmation.direct("Wait before deleting the message before the hi message", "delete", localDelete = true))
    }
}
