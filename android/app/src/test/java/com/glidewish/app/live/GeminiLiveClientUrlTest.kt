package com.glidewish.app.live

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiLiveClientUrlTest {
    @Test
    fun buildsHttpsUrlThatOkHttpCanParseForGemini4Live() {
        val url = GeminiLiveClient.buildWebSocketUrl("AIzaTestKey123")
        assertNotNull(url)
        assertEquals("https", url!!.scheme)
        assertEquals("generativelanguage.googleapis.com", url.host)
        assertEquals(
            "/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent",
            url.encodedPath
        )
        assertEquals("AIzaTestKey123", url.queryParameter("key"))
        assertEquals("models/gemini-4-live", GeminiLiveClient.LIVE_MODEL)
    }

    @Test
    fun okHttpRejectsWssSchemeWhichWasTheOldBug() {
        // Regression guard: OkHttp 4's HttpUrl returns null for wss:// URLs, so the client
        // must use https:// and let OkHttp perform the WebSocket upgrade.
        assertNull("wss://generativelanguage.googleapis.com/ws/x".toHttpUrlOrNull())
        assertNotNull(GeminiLiveClient.LIVE_WEBSOCKET_URL.toHttpUrlOrNull())
    }

    @Test
    fun stripsWhitespaceQuotesAndZeroWidthCharactersFromPastedKey() {
        val pasted = "  \"AIzaTest\u200BKey\n123\"  "
        val url = GeminiLiveClient.buildWebSocketUrl(pasted)
        assertEquals("AIzaTestKey123", url!!.queryParameter("key"))
        assertTrue(url.isHttps)
    }
}
