package com.glidewish.app.service

import org.junit.Assert.*
import org.junit.Test

class PendingReviewTest {
    @Test fun phonePanelCanAuthorizeWhileVoiceQuestionIsStillUnverified() = kotlinx.coroutines.runBlocking {
        val review = PendingReview<String>("Lock the phone", "Approve locking the phone?")
        assertFalse(review.chooseLocally(true))
        review.enableLocalChoice()
        assertFalse(review.resolve("approved=true"))
        assertTrue(review.chooseLocally(true))
        assertTrue(review.answered)
        assertTrue(review.questionDismissed)
        assertFalse(review.asking)
        assertTrue(review.turnDone.not())
        assertEquals(true, review.resolution.await()?.local)
        assertNull(review.resolution.await()?.call)
        // A late spoken resolve_approval or question transcript cannot reopen or change it.
        review.audioSent = true
        review.transcribe("no", 100L)
        assertFalse(review.resolve("approved=false"))
        assertFalse(review.finishReplyTurn())
        assertFalse(review.chooseLocally(false))
        assertFalse(review.endQuestion())
        assertFalse(review.enableMic(true))
        review.markTurnDone()
        assertTrue(review.turnDone)
        assertFalse(review.allows(true, 2_000L))
    }

    @Test fun panelDenialIsFinalAndKeepsTheLocalAnswer() = kotlinx.coroutines.runBlocking {
        val review = question()
        review.enableLocalChoice()
        assertTrue(review.chooseLocally(false))
        val response = review.resolution.await()
        assertEquals(false, response?.local)
        assertNull(response?.call)
        assertTrue(review.questionDismissed)
        assertFalse(review.chooseLocally(true))
        assertFalse(review.resolve("approved=true"))
    }

    @Test fun noAnswerAndModelApprovalCannotReleaseLocalReview() = kotlinx.coroutines.runBlocking {
        val review = PendingReview<String>("Pay the order", localOnly = true)
        assertFalse(review.resolve("approved=true"))
        assertFalse(review.enableMic(true))
        assertNull(kotlinx.coroutines.withTimeoutOrNull(20L) { review.resolution.await() })
        assertTrue(review.chooseLocally(false))
        assertEquals(false, review.resolution.await()?.local)
        assertFalse(review.chooseLocally(true))
    }

    private fun question() = PendingReview<String>("Send Hi to Sam").apply {
        spoken.append("You asked me to send ‘Hi’ to Sam. Allow Send once? Should I proceed?")
        played = true
    }

    @Test fun requiresReadbackPlaybackAndFreshInput() {
        val review = question()
        assertFalse(review.enableMic(true))
        assertFalse(review.resolve("early"))
        review.transcribe("yes", 100)
        assertTrue(review.endQuestion())
        assertFalse(review.enableMic(false))
        assertTrue(review.enableMic(true))
        assertFalse(review.resolve("missing audio"))
        review.audioSent = true
        assertTrue(review.resolve("answer"))
        assertFalse(review.allows(true, 1000))
        assertFalse(review.resolve("duplicate"))
    }

    @Test fun partialOrContradictoryReplyNeverAuthorizes() {
        val review = question()
        assertTrue(review.endQuestion())
        assertTrue(review.enableMic(true))
        review.audioSent = true
        review.transcribe("go", 100)
        review.transcribe(" ahead.", 200)
        assertTrue(review.resolve("answer"))
        assertFalse(review.allows(true, 210))
        assertFalse(review.allows(false, 500))
        assertTrue(review.allows(true, 500))
        review.transcribe(" no", 510)
        assertFalse(review.allows(true, 900))
    }

    @Test fun spokenYesWithoutToolResumesOnlyOnce() {
        val review = question()
        assertTrue(review.endQuestion())
        assertTrue(review.enableMic(true))
        review.audioSent = true
        review.transcribe("Yes.", 200)
        assertFalse(review.allows(true, 600))
        assertTrue(review.finishReplyTurn())
        assertTrue(review.allows(true, 600))
        assertFalse(review.finishReplyTurn())
        assertFalse(review.resolve("repeat"))
    }

    @Test fun lateTranscriptAndReversal() {
        val review = question()
        assertTrue(review.endQuestion())
        assertTrue(review.enableMic(true))
        review.audioSent = true
        assertTrue(review.finishReplyTurn())
        assertFalse(review.allows(true, 600))
        review.transcribe("Yes", 650)
        assertTrue(review.allows(true, 950))
        review.transcribe(", cancel", 960)
        assertFalse(review.allows(true, 1250))
    }

    @Test fun noReplyFallbackOnSilenceOrCancellation() {
        val review = question()
        assertTrue(review.endQuestion())
        assertTrue(review.enableMic(true))
        assertFalse(review.finishReplyTurn())
        review.audioSent = true
        review.transcribe("Yes", 100)
        review.resolution.complete(null)
        assertFalse(review.finishReplyTurn())
        assertFalse(review.allows(true, 600))
    }

    @Test fun wrongTaskOrMissingAudioCancels() {
        assertFalse(question().apply { played = false }.endQuestion())
        assertFalse(question().apply { spoken.clear().append("Delete Hi? Should I proceed?") }.endQuestion())
    }
}
