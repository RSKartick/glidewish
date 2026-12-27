package com.glidewish.app.agent

import org.junit.Assert.*
import org.junit.Test

class VoiceApprovalTest {
    @Test fun exactFinalReplyOnly() {
        assertTrue(VoiceApproval.accepts(" I confirm. "))
        assertTrue(VoiceApproval.accepts("YES, I CONFIRM!"))
        for (reply in listOf(null, "", "yes?", "yes but wait", "yes no", "please say yes", "no", "cancel", "don't confirm", "I confirm?",
            "I confirm but wait", "I confirm cancel", "say I confirm", "I confirm and send again")) {
            assertFalse(reply, VoiceApproval.accepts(reply))
        }
    }

    @Test fun naturalQuestionStillRequiresTheTask() {
        val request = "Please send Hi to Sam"
        assertTrue(VoiceApproval.readBack(request, "Should I send Hi to Sam?"))
        assertTrue(VoiceApproval.readBack(request, "Send Hi to Sam. Do you want me to proceed?"))
        assertFalse(VoiceApproval.readBack(request, "Should I send Hi to Dan?"))
        assertFalse(VoiceApproval.readBack(request, "Should I delete Hi to Sam?"))
        assertFalse(VoiceApproval.readBack(request, "Send Hi to Sam."))
    }

    @Test fun directAnswers() {
        for (reply in listOf("Yes!", "yes please", "Go ahead.", "do it", "Yeah", "Sure", "okay", "Yes, do it.")) {
            assertTrue(reply, VoiceApproval.accepts(reply))
        }
    }

    @Test fun speaksRequestAndActionWithoutScreenDump() {
        val prompt = requireNotNull(VoiceApproval.prompt("Send hello to Sam", "Allow Send in Chat?\nApp: Chat\nTarget: unrelated text"))
        assertTrue(prompt.contains("Send hello to Sam"))
        assertTrue(prompt.contains("Send in Chat"))
        assertFalse(prompt.contains("unrelated text"))
        assertTrue(prompt.endsWith("?"))
    }

    @Test fun noIncompleteOrProtectedReadback() {
        assertNull(VoiceApproval.prompt("", "Send"))
        assertNull(VoiceApproval.prompt("Send this", ""))
        assertNull(VoiceApproval.prompt("Send OTP 123456", "Send"))
        assertNull(VoiceApproval.prompt("x".repeat(400), "Send"))
        assertNull(VoiceApproval.prompt("Send this", "password: test"))
    }
}
