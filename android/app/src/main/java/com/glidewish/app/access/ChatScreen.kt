package com.glidewish.app.access

import com.glidewish.app.agent.matchingDialog
import com.glidewish.app.agent.ChatStage
import com.glidewish.app.agent.chatStage
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo as Node
import com.glidewish.app.agent.DocumentTarget
import com.glidewish.app.agent.Bubble
import com.glidewish.app.agent.ChatChecks

/** A local snapshot of the active window. Never serialize the conversation into action logs. */
internal class ChatScreen(root: Node, nodes: List<Node>) {
    val owner = root.packageName?.toString().orEmpty()
    val window = root.windowId
    val whatsapp = owner == "com.whatsapp" || owner == "com.whatsapp.w4b"
    private val visible = nodes.filter { it.isVisibleToUser && !it.isPassword && it.windowId == window }
    private val field = visible.singleOrNull { it.isEditable }
    val draft = field?.let {
        if (it.isShowingHintText) "" else it.text?.toString().orEmpty()
    }
    private val search = field?.let {
        listOf(it.viewIdResourceName, it.contentDescription, it.hintText)
            .any { value -> value?.contains("search", true) == true }
    } == true

    private fun Node.labels() = listOfNotNull(text, contentDescription).map { it.toString().trim().lowercase() }
    private fun Node.chain() = generateSequence(this) { it.parent }.take(8)
        .takeWhile { it.isVisibleToUser && !it.isEditable && !it.isPassword && !it.isScrollable }
    private val sendLabels = setOf("send", "send message")
    private val sendVisible by lazy {
        visible.any { node ->
            !node.isEditable && node.labels().any(sendLabels::contains) && node.chain().any { it.isClickable }
        }
    }
    private val stage by lazy {
        chatStage(labels + listOfNotNull(field?.hintText?.toString()), field != null, search, sendVisible)
    }
    val messageField get() = stage == ChatStage.COMPOSE || stage == ChatStage.REVIEW
    val loading get() = visible.any { node ->
        !node.isEditable && ((node.className == "android.widget.ProgressBar" && node.rangeInfo == null) ||
            node.labels().any { it.trimEnd('.', '…') in setOf("loading", "loading more", "loading posts", "refreshing", "please wait") })
    }
    val canEnter get() = ChatChecks.allowEnter(whatsapp || messageField, search, sendVisible)
    val hasDelete by lazy {
        visible.any { it.isClickable && it.labels().any { label -> label.startsWith("delete") } }
    }

    fun button(label: String): Node? {
        val names = if (label in sendLabels) sendLabels else setOf(label)
        return visible.filter { !it.isEditable && it.labels().any(names::contains) }
            .mapNotNull { it.chain().firstOrNull { n -> n.isClickable && n.isEnabled } }
            .distinct().singleOrNull()
    }

    private val filesApp = owner.endsWith(".documentsui") || owner == "com.google.android.apps.nbu.files"
    private val labels by lazy {
        visible.filterNot { it.isEditable }.flatMap { n ->
            listOfNotNull(n.text, n.contentDescription).map { it.toString().trim() }.distinct()
        }
    }

    fun contextLabels() = labels.map { it.lowercase() }.toSet()

    fun confirmation(action: String, prior: Set<String>): String? {
        if (visible.any { it.isEditable || it.isCheckable }) return null
        val target = matchingDialog(action, prior, contextLabels()) ?: return null
        val cancel = button("cancel") ?: return null
        val confirm = button(target) ?: return null
        if (cancel == confirm || visible.any { it.isEnabled && it.isClickable && it != cancel && it != confirm }) return null
        return target
    }

    fun navigation(): String = when {
        (filesApp || whatsapp) && labels.any { it.equals("Downloads", true) } ->
            "Downloads visible. Verify the current folder. Use choose_document for a requested file."
        filesApp -> "File picker. Use its location menu for Downloads. Back exits a folder or cancels the picker at its root."
        whatsapp && labels.any { it.equals("Document", true) } ->
            "Attachment menu. Document opens the file picker. Back dismisses this menu."
        whatsapp && labels.any { it.contains("Browse other", true) } ->
            "Use Browse other documents to reach Android Downloads."
        whatsapp && sendVisible -> "WhatsApp send control visible. Check recipient and draft or document preview."
        whatsapp && field != null -> "WhatsApp text field. Back may hide the keyboard or leave this chat. Use Attach for files."
        else -> stage.hint
    }

    fun fileRow(name: String): Node? {
        if (!filesApp && !whatsapp) return null
        if (whatsapp && (sendVisible || labels.none { it.equals("Downloads", true) || it.equals("Documents", true) })) return null
        val node = visible.singleOrNull {
            !it.isEditable && it.isEnabled && (it.text?.toString() == name || it.contentDescription?.toString() == name)
        } ?: return null
        return node.chain().firstOrNull { it.isEnabled && it.isClickable && it.labels().none(sendLabels::contains) }
    }

    fun documentSend(doc: DocumentTarget): Node? {
        if (!whatsapp || !doc.preview(labels) || !draft.isNullOrBlank()) return null
        if (targets.any { it.first.text == doc.filename }) return null
        return button("send")
    }

    private val targets by lazy {
        visible.mapNotNull { node ->
            val text = node.text?.toString()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val row = node.chain().firstOrNull { it.isLongClickable && it.isEnabled } ?: return@mapNotNull null
            val bounds = Rect().also(row::getBoundsInScreen)
            if (bounds.isEmpty) return@mapNotNull null
            val selected = node.chain().takeWhile { it != row }.plus(row).any { it.isSelected || it.checkedOnDevice() }
            Bubble(text, bounds.top, bounds.bottom, selected) to row
        }.distinct()
    }
    fun rows(text: String) = targets.map { it.first }.filter { it.text == text }
    fun pick(text: String, order: String): Pair<Bubble, Node>? {
        if (hasDelete || targets.any { it.first.selected }) return null
        val chosen = ChatChecks.pick(rows(text), text, order) ?: return null
        return targets.singleOrNull { it.first == chosen }
    }
    fun verified(target: Bubble): Boolean {
        val selected = targets.filter { it.first.selected }.map { it.second }.distinct()
        return selected.size == 1 && ChatChecks.verified(rows(target.text), target)
    }
}

internal fun Node.checkedOnDevice(): Boolean {
    if (android.os.Build.VERSION.SDK_INT >= 36) return checked == Node.CHECKED_STATE_TRUE
    @Suppress("DEPRECATION") // API 26-35 only expose the Boolean getter.
    return isChecked
}
