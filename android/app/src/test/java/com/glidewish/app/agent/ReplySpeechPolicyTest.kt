package com.glidewish.app.agent

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplySpeechPolicyTest {
    @Test
    fun actionConfirmationsAreCaptionOnly() {
        assertFalse(ReplySpeechPolicy.shouldSpeak("Done.", "Open Chrome."))
        assertFalse(ReplySpeechPolicy.shouldSpeak("Opened Chrome.", "Open Chrome."))
        assertFalse(ReplySpeechPolicy.shouldSpeak("Closed Glidewish from Recents.", "Close your tab from background."))
        assertFalse(ReplySpeechPolicy.shouldSpeak("Bluetooth is now on.", "Turn on Bluetooth."))
        assertFalse(ReplySpeechPolicy.shouldSpeak("Bluetooth is already on.", "Turn on Bluetooth."))
        assertFalse(ReplySpeechPolicy.shouldSpeak("All done.", "Turn off Wi-Fi."))
        assertFalse(ReplySpeechPolicy.shouldSpeak("No problem.", "Open Chrome."))
        assertFalse(ReplySpeechPolicy.shouldSpeak("Your tab was closed.", "Close your tab from background."))
        assertFalse(ReplySpeechPolicy.shouldSpeak("Glidewish was closed from Recents.", "Close your tab from background."))
        assertFalse(ReplySpeechPolicy.shouldSpeak("Tap once, it worked.", "Open Chrome."))
        assertFalse(ReplySpeechPolicy.shouldSpeak("Opened Chrome.", "Can you open Chrome?"))
        assertFalse(ReplySpeechPolicy.shouldSpeak("Done.", "Could you turn on Bluetooth?"))
    }

    @Test
    fun failuresAndClarificationsAreSpoken() {
        assertTrue(ReplySpeechPolicy.shouldSpeak("Couldn't find your task in Recents.", "Close your tab from background."))
        assertTrue(ReplySpeechPolicy.shouldSpeak("Which app do you mean?", "Close the tab from background."))
        assertTrue(ReplySpeechPolicy.shouldSpeak("Bluetooth toggle not found.", "Turn on Bluetooth."))
    }

    @Test
    fun answersToQuestionsAreSpokenEvenWhenShort() {
        assertTrue(ReplySpeechPolicy.shouldSpeak("Milk, eggs and bread.", "What's in my cart?"))
        assertTrue(ReplySpeechPolicy.shouldSpeak("It's 5 PM.", "What time is it?"))
        assertTrue(ReplySpeechPolicy.isUserQuestion("Can you see this?"))
        assertFalse(ReplySpeechPolicy.isUserQuestion("Can you open Chrome?"))
    }

    @Test
    fun longerAnswersAreSpoken() {
        assertTrue(
            ReplySpeechPolicy.shouldSpeak(
                "Your cart has three items: milk, eggs and bread, with a total of 240 rupees.",
                "Tell me about my cart."
            )
        )
    }

    @Test
    fun ackDetectionAndSentenceCompletion() {
        assertTrue(ReplySpeechPolicy.looksLikeCaptionAck("Opened Chrome."))
        assertTrue(ReplySpeechPolicy.isSentenceComplete("Opened Chrome."))
        assertFalse(ReplySpeechPolicy.isSentenceComplete("Opened"))
        assertFalse(ReplySpeechPolicy.looksLikeCaptionAck("Bluetooth can't be turned on."))
        assertTrue(ReplySpeechPolicy.hasFailure("Bluetooth can't be turned on."))
        assertTrue(ReplySpeechPolicy.looksLikeCaptionAck("Your tab was closed."))
    }
}
