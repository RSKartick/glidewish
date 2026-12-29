package com.glidewish.app.service

import com.glidewish.app.agent.VoiceApproval
import kotlinx.coroutines.CompletableDeferred

/** One suspended action. Only the microphone thread can mark fresh audio as sent. */
internal class PendingReview<T>(
    private val request: String, private val question: String? = null, val localOnly: Boolean = false,
) {
    // A completed spoken turn can have no function call. A null resolution always means cancellation.
    data class Response<T>(val call: T?, val local: Boolean? = null)
    val resolution = CompletableDeferred<Response<T>?>()
    private var received = false
    var pendingSend = false
    val spoken = StringBuilder()
    private val reply = StringBuilder()
    var answered = false
    var confirmed = false
    var played = false
    var localAvailable = false
        private set
    private var questionEnded = false
    val asking get() = !questionEnded
    @Volatile var questionDismissed = false
        private set
    @Volatile var turnDone = false
        private set
    @Volatile var listening = false
        private set
    @Volatile var audioSent = false
    var lastTextAt = 0L
        private set

    fun endQuestion(): Boolean {
        if (questionEnded || !played || !VoiceApproval.readBack(request, spoken.toString()) ||
            (question != null && !VoiceApproval.sameQuestion(question, spoken.toString()))) return false
        questionEnded = true
        return true
    }

    fun enableMic(ready: Boolean): Boolean {
        listening = !localOnly && ready && questionEnded && !resolution.isCompleted
        return listening
    }

    fun transcribe(text: String, now: Long) {
        if (questionDismissed || !audioSent || !questionEnded || text.isEmpty()) return
        lastTextAt = now
        if (reply.length < 128) reply.append(text.take(128))
    }

    fun finishReplyTurn() = finish(null)

    fun resolve(answer: T) = finish(answer)

    fun enableLocalChoice() { localAvailable = true }

    fun chooseLocally(approved: Boolean): Boolean {
        if ((!localOnly && !localAvailable) || resolution.isCompleted) return false
        // Mark the panel answer before complete(), because the awaiting main-thread review can
        // resume inline and must already see the question as answered and dismissed.
        answered = true
        dismissQuestion()
        return resolution.complete(Response(null, local = approved))
    }

    /**
     * The on-screen panel already answered. Drop any remaining spoken question and
     * ignore late question audio/transcript chunks for this same review.
     */
    fun dismissQuestion() {
        questionDismissed = true
        questionEnded = true
    }

    fun markTurnDone() { turnDone = true }

    private fun finish(call: T?): Boolean {
        if (!listening || !audioSent || resolution.isCompleted) return false
        // Set before complete() because the suspended main-thread action can resume inline.
        received = true
        return resolution.complete(Response(call))
    }

    fun allows(modelAgrees: Boolean, now: Long) = modelAgrees && received && resolution.isCompleted &&
        audioSent && now - lastTextAt >= 220L && VoiceApproval.accepts(reply.toString())
}
