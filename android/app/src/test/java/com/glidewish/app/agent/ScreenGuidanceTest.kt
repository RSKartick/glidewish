package com.glidewish.app.agent

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ScreenGuidanceTest {
    @Test fun recognizesConversationStepsWithoutPackageNames() {
        assertEquals(ChatStage.INBOX, chatStage(listOf("Direct messages"), false, false, false))
        assertEquals(ChatStage.SEARCH, chatStage(listOf("Messages"), true, true, false))
        assertEquals(ChatStage.COMPOSE, chatStage(listOf("Message…"), true, false, false))
        assertEquals(ChatStage.REVIEW, chatStage(emptyList(), true, false, true))
        assertEquals(ChatStage.OTHER, chatStage(listOf("Send"), false, false, false))
    }

    @Test fun ignoresSpinnerAndWaitsForNewRows() = runBlocking {
        val frames = listOf(FeedFrame("a"), FeedFrame("a"), FeedFrame("spinner", true),
            FeedFrame("a"), FeedFrame("b"))
        var reads = 0
        val result = awaitFeed("a", pause = {}) { frames[reads++] }
        assertEquals(FeedState.MOVED, result)
        assertEquals(5, reads)
    }

    @Test fun waitsForAnExistingLoaderBeforeInput() = runBlocking {
        var reads = 0
        val result = awaitFeed(null, pause = {}) { FeedFrame("same", ++reads < 4) }
        assertEquals(FeedState.MOVED, result)
        assertEquals(4, reads)
    }

    @Test fun disappearingSpinnerAloneDoesNotCountAsProgress() = runBlocking {
        var reads = 0
        val result = awaitFeed("same", pause = {}) {
            if (++reads == 1) FeedFrame("spinner", true) else FeedFrame("same")
        }
        assertEquals(FeedState.STALLED, result)
    }

    @Test fun boundedWaitNeverProvesEnd() = runBlocking {
        for ((sample, expected) in listOf(FeedFrame("a") to FeedState.STALLED,
            FeedFrame("b", true) to FeedState.LOADING, null to FeedState.STOP)) {
            var elapsed = 0L
            assertEquals(expected, awaitFeed("a", pause = { elapsed += it }) { sample })
            assertTrue(elapsed <= 5000)
            if (sample != null) assertTrue(elapsed >= 2000)
        }
    }
}
