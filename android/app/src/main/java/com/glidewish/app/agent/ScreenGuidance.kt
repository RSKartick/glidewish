package com.glidewish.app.agent

import kotlinx.coroutines.delay

internal enum class ChatStage(val hint: String) {
    INBOX("Messaging entry visible. Open the inbox or find the requested conversation. Check the exact name or handle."),
    SEARCH("Search field active. Find the requested account here. Open the exact match and check the conversation header before typing a message."),
    COMPOSE("Possible message composer. Verify the chat header and use the message field. Inspect Send after typing."),
    REVIEW("Send control visible. Verify recipient and exact draft. After approval use tap_text on Send once, then check the outgoing bubble."),
    OTHER("Back dismisses the top layer or goes up one screen. Reinspect after each Back.")
}

internal fun chatStage(labels: List<String>, editable: Boolean, search: Boolean, send: Boolean): ChatStage {
    if (search) return ChatStage.SEARCH
    if (editable && send) return ChatStage.REVIEW
    val names = labels.map { it.lowercase().trimEnd('.', '…', ' ') }
    if (editable && names.any { it in setOf("message", "type a message", "write a message", "chat message") })
        return ChatStage.COMPOSE
    if (names.any { it in setOf("messages", "direct messages", "inbox", "chats", "new message", "direct") })
        return ChatStage.INBOX
    return ChatStage.OTHER
}

internal data class FeedFrame(val signature: String, val loading: Boolean = false)
internal enum class FeedState { MOVED, LOADING, STALLED, STOP }

// A spinner disappearing without new content is still an inconclusive result.
internal suspend fun awaitFeed(
    before: String?,
    pause: suspend (Long) -> Unit = { delay(it) },
    read: () -> FeedFrame?
): FeedState {
    // A null baseline means we are waiting for an existing loader before the first input.
    var sawLoader = before == null
    repeat(12) { index ->
        pause(if (index == 0) 220L else 400L)
        val frame = read() ?: return FeedState.STOP
        if (frame.loading) sawLoader = true
        else if (frame.signature != before) return FeedState.MOVED
        if (!sawLoader && index >= 6) return FeedState.STALLED
        if (index == 11 && frame.loading) return FeedState.LOADING
    }
    return FeedState.STALLED
}
