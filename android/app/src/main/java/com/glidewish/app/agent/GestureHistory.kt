package com.glidewish.app.agent

import kotlin.math.abs

internal data class HoldTarget(val app: String, val label: String, val x: Float, val y: Float) {
    // Normalized coordinates of the resolved control, independent of window recreation.
    fun matches(other: HoldTarget) = app == other.app && label.equals(other.label, true) &&
        abs(x - other.x) <= 24f && abs(y - other.y) <= 24f
}

/** Lives until fresh user input starts a request, including across model follow-up calls. */
internal class GestureHistory {
    var playStoreSearch: String? = null

    var localDeleteFinished = false
        private set

    fun finishLocalDelete() { localDeleteFinished = true }

    // An attempt consumes this request's prompt, never grants a subsequent input.
    private val chatActions = mutableSetOf<Pair<String, String>>()
    fun attemptedChatAction(owner: String, label: String): Boolean =
        (owner to ChatChecks.actionName(label)) in chatActions

    fun beginChatAction(owner: String, label: String) =
        chatActions.add(owner to ChatChecks.actionName(label))

    private data class Conversation(val owner: String, val window: Int, val header: String?)
    private val sentDrafts = mutableMapOf<Conversation, MutableSet<String>>()
    var quote: ChatChecks.VerifiedQuote? = null
    var quotedReplySent = false
        private set

    fun finishQuotedReply() {
        quote = null
        quotedReplySent = true
    }

    fun beginTextSend(target: ChatChecks.PendingSend, request: String): Boolean {
        val drafts = sentDrafts.getOrPut(Conversation(target.owner, target.window, target.header)) { linkedSetOf() }
        if (target.draft in drafts || (drafts.isNotEmpty() &&
                !ChatConfirmation.allowsAdditionalSend(request, drafts, target.draft))) return false
        return drafts.add(target.draft)
    }

    private val unverified = mutableSetOf<String>()
    private var paused = false

    fun rememberUnverified(key: String) { unverified.add(key) }
    fun pauseForVerification() { paused = true }
    fun blocks(key: String?) = paused || (key != null && key in unverified)

    private val holds = mutableListOf<HoldTarget>()
    private val followedByScroll = mutableSetOf<HoldTarget>()
    var replayDetected = false
        private set

    fun held(target: HoldTarget) { holds.add(target) }

    fun scrolled(app: String) {
        holds.filterTo(followedByScroll) { it.app == app }
    }

    fun blockHold(target: HoldTarget): Boolean {
        val previous = holds.firstOrNull { it.matches(target) } ?: return false
        if (previous in followedByScroll) replayDetected = true
        return true
    }
}
