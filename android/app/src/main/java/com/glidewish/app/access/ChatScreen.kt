package com.glidewish.app.access

import com.glidewish.app.agent.matchingDialog
import com.glidewish.app.agent.ChatStage
import com.glidewish.app.agent.chatStage
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo as Node
import com.glidewish.app.agent.DocumentTarget
import com.glidewish.app.agent.Bubble
import com.glidewish.app.agent.ChatChecks
import com.glidewish.app.agent.TodayChatScope
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** A local snapshot of the active window. Never serialize the conversation into action logs. */
internal class ChatScreen(root: Node, nodes: List<Node>) {
    val owner = root.packageName?.toString().orEmpty()
    val window = root.windowId
    val whatsapp = owner == "com.whatsapp" || owner == "com.whatsapp.w4b"
    val signal = owner == "org.thoughtcrime.securesms"
    val fixtureChat = owner == "com.glidewish.accuracylab"
    private val visible = nodes.filter { it.isVisibleToUser && !it.isPassword && it.windowId == window }
    private fun Node.id() = viewIdResourceName?.substringAfterLast('/')
    private fun Node.ancestors() = generateSequence(parent) { it.parent }.take(12)
    private val signalPanel = visible.singleOrNull { signal && it.id() == "bottom_panel" }
    private val signalField = signalPanel?.let { panel ->
        visible.singleOrNull { it.isEditable && it.id() == "embedded_text_editor" &&
            it.ancestors().any { parent -> parent == panel } }
    }
    private val field = signalField ?: visible.singleOrNull { it.isEditable }
    val draft: String? by lazy {
        val node = field ?: return@lazy null
        // Some composers report the placeholder as text after Send disappears.
        ChatChecks.draft(node.text?.toString().orEmpty(), node.isShowingHintText,
            node.hintText?.toString(), node.contentDescription?.toString(), sendVisible)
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
            node.isEnabled && !node.isEditable && node.labels().any(sendLabels::contains) &&
                node.chain().any { it.isClickable && it.isEnabled }
        }
    }
    private val stage by lazy {
        chatStage(labels + listOfNotNull(field?.hintText?.toString()), field != null, search, sendVisible)
    }
    val messageField get() = signalField != null || stage == ChatStage.COMPOSE || stage == ChatStage.REVIEW
    val hasChatComposer get() = !search && (messageField ||
        (whatsapp && field?.viewIdResourceName?.substringAfterLast('/') == "entry"))
    val conversationHeader: String? get() = visible
        .filter { it.viewIdResourceName?.substringAfterLast('/') in setOf("conversation_contact_name", "conversation_title") }
        .mapNotNull { it.text?.toString()?.trim()?.takeIf(String::isNotEmpty) }
        .distinct().singleOrNull()
    // An editable field next to Send alone can also be a form or an attachment preview.
    // Accept common composer hints across messaging apps (WhatsApp, Telegram, Instagram,
    // Messenger, Signal, Slack, Google Messages) plus the WhatsApp entry field.
    val textChat: Boolean get() {
        val composer = this.field
        if (!messageField || composer == null || search) return false
        if (signal) return signalField == composer && visible.none {
            it.id() == "edit_message_title" ||
                it.id()?.startsWith("attachment_preview") == true
        }
        if (whatsapp && composer.viewIdResourceName?.substringAfterLast('/') == "entry") return true
        return listOf(composer.hintText, composer.contentDescription, composer.viewIdResourceName).any { raw ->
            val hint = raw?.toString()?.trim()?.lowercase().orEmpty()
            val clean = hint.trimEnd('.', ' ', '…')
            clean in setOf(
                "message", "type a message", "write a message", "chat message", "text message",
                "send a message", "aa", "write message"
            ) || clean.startsWith("message ") || clean.contains("message_input") ||
                clean.contains("messageinput") || clean.contains("message_field") ||
                clean.contains("composer") ||
                (clean.length <= 32 && clean.contains("message") &&
                    (clean.contains("type") || clean.contains("write") || clean.contains("chat") ||
                        clean.contains("text") || clean.contains("send")))
        }
    }
    val loading get() = visible.any { node ->
        !node.isEditable && ((node.className == "android.widget.ProgressBar" && node.rangeInfo == null) ||
            node.labels().any { it.trimEnd('.', '…') in setOf("loading", "loading more", "loading posts", "refreshing", "please wait") })
    }
    val canEnter get() = ChatChecks.allowEnter(whatsapp || messageField, search, sendVisible)
    val hasDelete by lazy {
        visible.any { node -> node.labels().any { it.startsWith("delete") } && node.chain().any { it.isClickable } }
    }

    fun button(label: String): Node? {
        return visible.filter { node ->
            node.isEnabled && !node.isEditable && node.labels().any { actual ->
                if (whatsapp || label in sendLabels) ChatChecks.sameButton(label, actual)
                else actual == label
            }
        }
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
        whatsapp && hasDelete && button("delete") != null ->
            "Delete available. For a verified selected message use tap_text Delete. Never long-press again."
        signal && signalQuote() != null -> "Quoted message attached in Signal. Verify the original before sending."
        messageField && !draft.isNullOrBlank() && button("send") != null ->
            "Draft present. Verify recipient and text. Use tap_text Send, never Enter."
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

    // Target Lab bubbles display "Author · time\nbody" in one long-clickable TextView.
    private val fixtureMessages by lazy {
        if (!fixtureChat) return@lazy emptyList()
        visible.mapNotNull { node ->
            if (!node.isLongClickable || !node.isEnabled || node.isEditable) return@mapNotNull null
            val raw = node.text?.toString() ?: return@mapNotNull null
            val split = raw.indexOf('\n')
            if (split <= 0 || !raw.substring(0, split).contains(" · ")) return@mapNotNull null
            val text = raw.substring(split + 1).trimEnd().takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val bounds = Rect().also(node::getBoundsInScreen)
            if (bounds.isEmpty) return@mapNotNull null
            Bubble(text, bounds.top, bounds.bottom) to node
        }.distinct().sortedBy { it.first.top }
    }

    private val targets by lazy {
        if (fixtureChat) return@lazy fixtureMessages
        visible.mapNotNull { node ->
            val text = node.text?.toString()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val row = node.chain().firstOrNull { it.isLongClickable && it.isEnabled } ?: return@mapNotNull null
            val bounds = Rect().also(row::getBoundsInScreen)
            if (bounds.isEmpty) return@mapNotNull null
            val selected = node.chain().takeWhile { it != row }.plus(row).any {
                it.isSelected || it.checkedOnDevice() ||
                    (whatsapp && android.os.Build.VERSION.SDK_INT >= 30 &&
                        it.stateDescription?.toString()?.trim()?.equals("selected", true) == true)
            }
            Bubble(text, bounds.top, bounds.bottom, selected) to row
        }.distinct()
    }

    fun messageRows(): List<Pair<Bubble, Node>> =
        if (fixtureChat) fixtureMessages else targets.sortedBy { it.first.top }

    fun allMessages(): List<Bubble> = messageRows().map { it.first }

    fun hasTitle(title: String): Boolean =
        visible.any { node -> !node.isEditable && node.labels().any { it.equals(title.trim().lowercase(), true) } }

    /** Match only the quote preview inside the composer, never quotes in chat history. */
    fun signalQuote(): String? {
        val panel = signalPanel ?: return null
        val quote = visible.singleOrNull { it.id() == "quote_view" && it.ancestors().any { node -> node == panel } }
            ?: return null
        return visible.singleOrNull { it.id() == "quote_text" && it.ancestors().any { node -> node == quote } }
            ?.text?.toString()?.takeIf(String::isNotBlank)
    }

    private val signalMessages by lazy {
        if (!signal) return@lazy emptyList()
        visible.filter { it.id() == "conversation_item_body" && !it.isEditable }.mapNotNull { body ->
            val text = body.text?.toString()?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            val row = generateSequence(body) { it.parent }.take(12).firstOrNull {
                val parent = it.parent
                parent?.isScrollable == true || parent?.className?.toString()?.endsWith("RecyclerView") == true
            } ?: return@mapNotNull null
            val bounds = Rect().also(row::getBoundsInScreen)
            if (bounds.isEmpty) return@mapNotNull null
            Bubble(text, bounds.top, bounds.bottom) to row
        }.distinct()
    }

    fun signalMessage(text: String, order: String): Pair<Bubble, Node>? {
        val chosen = ChatChecks.pick(signalMessages.map { it.first }, text, order) ?: return null
        return signalMessages.singleOrNull { it.first == chosen }
    }

    fun signalSentWithQuote(draft: String, original: String): Boolean {
        val latest = signalMessages.filter { it.first.text == draft }.maxByOrNull { it.first.bottom }?.second
            ?: return false
        return visible.any { node ->
            node.id() == "quote_text" && node.text?.toString() == original && node.ancestors().any { it == latest }
        }
    }
    private fun fixtureBody(text: String): String {
        if (!fixtureChat) return text
        val trimmed = text.trimEnd()
        val split = trimmed.indexOf('\n')
        return if (split > 0 && trimmed.substring(0, split).contains(" · ")) trimmed.substring(split + 1).trimEnd()
        else trimmed
    }

    fun rows(text: String) = (if (signal) signalMessages else targets).map { it.first }
        .filter { it.text == fixtureBody(text) }
    fun rowNodes(text: String) = targets.filter { it.first.text == fixtureBody(text) }.map { it.second }.toSet()

    private val historyList by lazy {
        if (!whatsapp) return@lazy null
        visible.filter { it.viewIdResourceName?.substringAfterLast('/') in setOf("date_divider", "date", "message_text") }
            .mapNotNull { item ->
                generateSequence(item.parent) { it.parent }.take(10).firstOrNull { ancestor ->
                    ancestor.className?.toString()?.let { it.contains("RecyclerView") || it.contains("ListView") } == true ||
                        ancestor.isScrollable
                }
            }.distinct().singleOrNull()
    }

    /** null means the accessibility tree cannot establish an edge for the message list. */
    fun historyAtEdge(towardLatest: Boolean): Boolean? {
        val list = historyList ?: return null
        val forwards = list.actionList.any { it.id == Node.ACTION_SCROLL_FORWARD }
        val backwards = list.actionList.any { it.id == Node.ACTION_SCROLL_BACKWARD }
        return if (forwards || backwards || !list.isScrollable) {
            if (towardLatest) !forwards else !backwards
        } else null
    }

    fun moveHistory(towardLatest: Boolean): Boolean {
        val list = historyList ?: return false
        val action = if (towardLatest) Node.ACTION_SCROLL_FORWARD else Node.ACTION_SCROLL_BACKWARD
        return list.refresh() && list.isEnabled && list.windowId == window &&
            list.actionList.any { it.id == action } && list.performAction(action)
    }

    fun dayDividers(today: LocalDate): List<TodayChatScope.Divider> = visible.mapNotNull { node ->
        if (node.viewIdResourceName?.substringAfterLast('/') != "date_divider") return@mapNotNull null
        val text = node.text?.toString()?.trim().orEmpty()
            .ifBlank { node.contentDescription?.toString()?.trim().orEmpty() }
        val bounds = Rect().also(node::getBoundsInScreen)
        if (text.isBlank() || bounds.isEmpty) return@mapNotNull null
        val formats = listOf(FormatStyle.MEDIUM, FormatStyle.LONG).map(DateTimeFormatter::ofLocalizedDate)
        val date = formats.firstNotNullOfOrNull { runCatching { LocalDate.parse(text, it) }.getOrNull() }
        TodayChatScope.Divider(
            bounds.top, bounds.bottom, today = text.equals("today", true) || date == today,
            knownOlder = text.equals("yesterday", true) || date?.isBefore(today) == true,
        )
    }

    data class DayMessage(
        val position: TodayChatScope.Row, val outgoing: Boolean,
        val textTarget: Pair<Bubble, Node>?,
    )

    fun dayMessages(): List<DayMessage> {
        val list = historyList ?: return emptyList()
        val datedRows = visible.filter { item ->
            item.viewIdResourceName?.substringAfterLast('/') == "date" &&
                generateSequence(item.parent) { it.parent }.take(12).any { it == list }
        }.mapNotNull { date ->
            val row = date.chain().firstOrNull { it.isLongClickable && it.isEnabled } ?: return@mapNotNull null
            date to row
        }.groupBy({ it.second }, { it.first })
        return datedRows.mapNotNull { (row, dates) ->
            val time = dates.mapNotNull { it.text?.toString()?.trim()?.takeIf(String::isNotEmpty) }
                .distinct().singleOrNull() ?: return@mapNotNull null
            val children = visible.filter { it == row || it.chain().any { ancestor -> ancestor == row } }
            val status = children.filter { it.viewIdResourceName?.substringAfterLast('/') == "status" }
            val outgoing = TodayChatScope.outgoingStatus(status.flatMap { it.labels() })
            val body = children.filter { it.viewIdResourceName?.substringAfterLast('/') == "message_text" }
                .mapNotNull { it.text?.toString()?.takeIf(String::isNotBlank) }.distinct().singleOrNull()
            val target = targets.singleOrNull { it.second == row && it.first.text == body }
            val bounds = Rect().also(row::getBoundsInScreen)
            if (bounds.isEmpty) return@mapNotNull null
            val author = children.filter { it.viewIdResourceName?.substringAfterLast('/') == "msg_from_tv" }
                .mapNotNull { it.text?.toString() }.distinct().joinToString("|")
            val key = listOf(row.hashCode().toString(), time, outgoing.toString(), author, body.orEmpty()).joinToString("|")
            DayMessage(TodayChatScope.Row(key, bounds.top), outgoing, target)
        }
    }
    fun pick(text: String, order: String): Pair<Bubble, Node>? {
        if (hasDelete || targets.any { it.first.selected }) return null
        val wanted = fixtureBody(text)
        val chosen = ChatChecks.pick(rows(wanted), wanted, order) ?: return null
        return targets.singleOrNull { it.first == chosen }
    }
    fun pickKnownRow(text: String, row: Node): Pair<Bubble, Node>? {
        if (hasDelete || targets.any { it.first.selected }) return null
        return targets.singleOrNull { it.first.text == fixtureBody(text) && it.second == row }
    }
    fun selectionAfter(before: List<Bubble>, target: Bubble, row: Node): Bubble? {
        val selected = targets.filter { it.first.selected }.map { it.second }.distinct().singleOrNull()
        return ChatChecks.selectionAfter(before, rows(target.text), target, selected == row)
    }

    /** Used only during the same tool call that opened the selection toolbar. */
    fun toolbarSelection(before: List<Bubble>, target: Bubble, row: Node): Bubble? {
        if (!whatsapp || targets.any { it.first.selected }) return null
        val delete = button("delete") ?: return null
        val region = Rect().also(delete::getBoundsInScreen)
        if (region.isEmpty) return null
        // The count can be in action_mode_title or a custom view alongside the Delete icon.
        // Only consider nodes in the compact toolbar band which share a container with Delete.
        val containers = delete.chain().drop(1).filter { parent ->
            val bounds = Rect().also(parent::getBoundsInScreen)
            bounds.height() in 1..(region.height() * 3)
        }.toSet()
        val labels = visible.filter { node ->
            !node.isEditable && node.chain().drop(1).any { it in containers } &&
                Rect().also(node::getBoundsInScreen).let { !it.isEmpty && it.centerY() in region.top until region.bottom }
        }.flatMap { it.labels() }
        val exact = targets.filter { it.first.text == target.text }
        return ChatChecks.toolbarSelection(
            before, exact.map { it.first }, exact.singleOrNull()?.second == row,
            ChatChecks.hasSingleSelectionCount(labels),
        )
    }

    fun selectedRow(target: Bubble): Node? {
        val match = targets.singleOrNull { it.first == target.copy(selected = true) } ?: return null
        return match.second.takeIf { row -> targets.none { it.first.selected && it.second != row } }
    }

    fun stillSelected(text: String, row: Node): Boolean {
        val selected = targets.filter { it.first.selected }
        val currentRow = selected.map { it.second }.distinct().singleOrNull()
        val bubble = selected.singleOrNull { it.first.text == text }?.first
        return ChatChecks.sameSelectedMessage(text, bubble, currentRow == row)
    }

    fun verified(target: Bubble) = selectedRow(target) != null
}

internal fun Node.checkedOnDevice(): Boolean {
    if (android.os.Build.VERSION.SDK_INT >= 36) return checked == Node.CHECKED_STATE_TRUE
    @Suppress("DEPRECATION") // API 26-35 only expose the Boolean getter.
    return isChecked
}
