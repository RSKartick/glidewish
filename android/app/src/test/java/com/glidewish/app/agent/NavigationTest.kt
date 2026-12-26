package com.glidewish.app.agent

import com.glidewish.app.service.LiveInput
import org.junit.Assert.*
import org.junit.Test

class NavigationTest {
    @Test fun spokenStopAndCorrectionsInterruptPendingWork() {
        assertTrue(VoiceOverride.detect("Stop. Cancel that task right now."))
        assertTrue(VoiceOverride.detect("Wait, wrong file"))
        assertTrue(VoiceOverride.detect("actually use the other chat"))
        assertTrue(VoiceOverride.detect(" don't send that"))
        assertFalse(VoiceOverride.detect("from Downloads"))
        assertFalse(VoiceOverride.detect("stopping.pdf"))
    }

    @Test fun userCanInterruptWhileActing() {
        val input = LiveInput()
        assertTrue(input.listen(acting = true, playback = false, echoCancelled = false, tail = true))
        assertTrue(input.listen(true, true, true, false))
        assertFalse(input.listen(false, true, false, false))
        input.muted = true
        assertFalse(input.listen(true, false, true, false))
        input.muted = false
        input.typing = true
        assertFalse(input.listen(true, false, true, false))
    }

    @Test fun backCanDismissKeyboardThenLeaveWrongFolder() {
        val back = BackGuard()
        assertTrue(back.allow("Photos keyboard"))
        back.record("Photos keyboard")
        assertFalse(back.allow("Photos keyboard"))
        assertTrue(back.allow("Photos"))
        back.record("Photos")
        assertFalse(back.allow("Photos"))
        back.clear()
        assertTrue(back.allow("Photos"))
    }

    @Test fun downloadsToWhatsAppNoCaptionRequired() {
        val doc = DocumentTarget("Plan.pdf", "Test Chat")
        assertTrue(doc.preview(listOf("Test Chat", "Plan.pdf", "Send")))
        assertFalse(doc.preview(listOf("Other Chat", "Plan.pdf", "Send")))
        assertFalse(doc.preview(listOf("Test Chat", "Plan.pdf.exe", "Send")))
        assertFalse(doc.preview(listOf("Test Chat", "Plan.pdf", "More.pdf", "Send")))
        assertFalse(doc.preview(listOf("Test Chat", "Plan.pdf", "Plan.pdf", "Send")))
        assertFalse(DocumentTarget("../Plan.pdf", "Test Chat").valid())
    }
}
