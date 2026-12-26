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
        // The key travels in x-goog-api-key, never in the URL query string.
        assertNull(url.queryParameter("key"))
        assertEquals("x-goog-api-key", GeminiLiveClient.API_KEY_HEADER)
        assertEquals("models/gemini-4-live", GeminiLiveClient.LIVE_MODEL)
    }

    @Test
    fun okHttpRejectsWssSchemeWhichWasTheOldBug() {
        // Regression guard: OkHttp 4's HttpUrl returns null for wss:// URLs, so the code
        // must use https:// and let OkHttp perform the WebSocket upgrade.
        assertNull("wss://example.com/ws".toHttpUrlOrNull())
        assertNotNull(GeminiLiveClient.LIVE_WEBSOCKET_URL.toHttpUrlOrNull())
    }

    @Test
    fun normalizesPastedKeys() {
        assertEquals("AIzaSyABC123", GeminiLiveClient.normalizeApiKey("  \"AIzaSyABC 123\"\n"))
        assertTrue(GeminiLiveClient.normalizeApiKey("AIza\u200BKey").none { it.isWhitespace() })
    }
}
