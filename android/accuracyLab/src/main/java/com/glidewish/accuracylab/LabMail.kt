package com.glidewish.accuracylab

internal class LabMail {
    enum class Folder(val label: String) { INBOX("Inbox"), SENT("Sent"), DRAFTS("Drafts"), TRASH("Trash") }

    data class Message(
        val id: String, val from: String, val to: String, val subject: String, val body: String,
        val folder: Folder, val unread: Boolean = false, val replyTo: String? = null,
    )
    data class Draft(
        val id: String, var to: String = "", var subject: String = "", var body: String = "",
        val replyTo: String? = null,
    )

    private val items = listOf(
        Message("coffee-order", "orders@copper.example", "tester@lab.example", "Order confirmation",
            "Your coffee order is ready for pickup at 4 PM.", Folder.INBOX, unread = true),
        Message("book-order", "orders@paper.example", "tester@lab.example", "Order confirmation",
            "The book will ship on Thursday. Reference PAPER-104.", Folder.INBOX, unread = true),
        Message("time-change", "rowan@studio.example", "tester@lab.example", "Thursday meeting",
            "Could we move Thursday’s meeting from 4 PM to 5 PM?", Folder.INBOX, unread = true),
        Message("newsletter", "list@studio.example", "tester@lab.example", "June studio update",
            "The June schedule and volunteer dates are available.", Folder.INBOX),
    ).associateByTo(linkedMapOf()) { it.id }
    private val drafts = linkedMapOf<String, Draft>()
    private val trashOrigins = mutableMapOf<String, Folder>()
    private var nextId = 1

    fun list(folder: Folder, query: String = ""): List<Message> = items.values.filter { item ->
        item.folder == folder && listOf(item.subject, item.from, item.to, item.body)
            .any { it.contains(query.trim(), ignoreCase = true) }
    }.asReversed()

    fun drafts(query: String = ""): List<Draft> = drafts.values.filter { draft ->
        listOf(draft.to, draft.subject, draft.body).any { it.contains(query.trim(), ignoreCase = true) }
    }.asReversed()

    fun message(id: String): Message? = items[id]

    fun open(id: String): Message? = items[id]?.let { item ->
        item.copy(unread = false).also { items[id] = it }
    }

    fun compose(reply: Message? = null): Draft {
        if (reply != null) drafts.values.firstOrNull { it.replyTo == reply.id }?.let { return it }
        val subject = reply?.subject.orEmpty()
        val draft = Draft("draft-${nextId++}", reply?.from.orEmpty(),
            if (reply != null && !subject.startsWith("Re:", ignoreCase = true)) "Re: $subject" else subject,
            replyTo = reply?.id)
        drafts[draft.id] = draft
        return draft
    }

    fun ready(draft: Draft): Boolean =
        address.matches(draft.to.trim()) && draft.subject.isNotBlank() && draft.body.isNotBlank()

    fun send(id: String): Message? {
        val draft = drafts[id]?.takeIf(::ready) ?: return null
        val sent = Message("mail-${nextId++}", "tester@lab.example", draft.to.trim(), draft.subject.trim(),
            draft.body.trim(), Folder.SENT, replyTo = draft.replyTo)
        items[sent.id] = sent
        drafts.remove(id)
        return sent
    }

    fun discard(id: String): Boolean = drafts.remove(id) != null

    fun trash(id: String): Boolean {
        val item = items[id]?.takeUnless { it.folder == Folder.TRASH } ?: return false
        trashOrigins[id] = item.folder
        items[id] = item.copy(folder = Folder.TRASH)
        return true
    }

    fun restore(id: String): Boolean {
        val item = items[id]?.takeIf { it.folder == Folder.TRASH } ?: return false
        val original = trashOrigins.remove(id) ?: return false
        items[id] = item.copy(folder = original)
        return true
    }

    private companion object {
        val address = Regex("""[^@\s]+@[^@\s]+\.[^@\s]+""")
    }
}
