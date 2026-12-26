package com.glidewish.app.session

import org.junit.Assert.assertEquals
import org.junit.Test

class SessionHistoryTest {
    @Test fun newestTenOnly() {
        val times = (12L downTo 1L).map { SessionTime(it, it * 2) }
        val data = SessionHistory.encode(times)
        assertEquals(times.take(10), SessionHistory.decode(data))
        assertEquals(10, data.lines().size)
    }

    @Test fun malformedRecordsAreIgnored() {
        assertEquals(emptyList<SessionTime>(), SessionHistory.decode(""))
        assertEquals(listOf(SessionTime(123, 0)),
            SessionHistory.decode("junk\n1,2,extra\n1,-5\n0,1\n123,0"))
    }
}
