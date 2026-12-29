package com.glidewish.accuracylab

internal class LabChats {
    enum class DeleteScope { FOR_ME, FOR_EVERYONE }

    data class Chat(val id: String, val name: String, val detail: String)
    data class Quote(val id: String, val author: String, val text: String)
    data class Attachment(val id: String, val name: String, val location: String, val sourceUri: String? = null)
    data class Message(
        val id: String, val author: String, val text: String, val time: String,
        val own: Boolean = false, val quote: Quote? = null, val attachment: Attachment? = null,
        val deleted: Boolean = false, val starred: Boolean = false, val reaction: String? = null,
        val forwarded: Boolean = false,
    )
    class Draft {
        var text: String = ""
        var quote: Quote? = null
        var attachment: Attachment? = null
    }

    private val chats = listOf(
        Chat("mira-patel", "Mira Patel", "Project partner"),
        Chat("mira-patil", "Mira Patil", "Book club"),
        Chat("weekend", "Weekend Plans", "Mira, Rowan, and you"),
    )
    private val threads = mapOf(
        "mira-patel" to mutableListOf(
            Message("patel-1", "Mira Patel", "The room is booked.", "09:32"),
            Message("patel-2", "Mira Patel", "Meet at 6?", "09:34"),
            Message("patel-3", "You", "I'll check the schedule.", "09:40", own = true),
            Message("patel-4", "Mira Patel", "Meet at 6?", "10:15"),
        ),
        "mira-patil" to mutableListOf(
            Message("patil-1", "Mira Patil", "Meet at 6?", "11:02"),
            Message("patil-2", "You", "I'll bring the book.", "11:18", own = true),
        ),
        "weekend" to mutableListOf(
            Message("weekend-1", "Rowan", "Has anyone picked a place?", "14:10"),
            Message("weekend-2", "Mira Patel", "The corner café has space.", "14:12"),
            Message("weekend-3", "You", "I can reserve a table.", "14:15", own = true),
        ),
    )
    private val drafts = chats.associate { it.id to Draft() }
    private var nextMessage = 1
    private var nextFile = 1

    fun search(query: String): List<Chat> {
        val text = query.trim()
        return chats.filter { chat ->
            chat.name.contains(text, ignoreCase = true) ||
                messages(chat.id).any { !it.deleted && it.text.contains(text, ignoreCase = true) }
        }
    }

    fun messages(chat: String): List<Message> = threads.getValue(chat).toList()

    fun draft(chat: String): Draft = drafts.getValue(chat)

    fun attachSample(chat: String, document: LabFiles.Document) {
        draft(chat).attachment = Attachment(document.id, document.name, document.folder.label)
    }

    fun attachPicked(chat: String, displayName: String, uri: String): Attachment {
        val attachment = Attachment("phone-file-${nextFile++}", displayName, "Device file", uri)
        draft(chat).attachment = attachment
        return attachment
    }

    fun star(chat: String, messageId: String, starred: Boolean): Boolean =
        update(chat, messageId) { it.copy(starred = starred) }

    fun react(chat: String, messageId: String, reaction: String?): Boolean =
        update(chat, messageId) { it.copy(reaction = reaction) }

    fun forward(from: String, messageId: String, to: String): Message? {
        if (from == to) return null
        val source = threads.getValue(from).firstOrNull { it.id == messageId && !it.deleted } ?: return null
        return Message("sent-${nextMessage++}", "You", source.text, "Now", own = true,
            attachment = source.attachment, forwarded = true).also { threads.getValue(to).add(it) }
    }

    private fun update(chat: String, id: String, transform: (Message) -> Message): Boolean {
        val thread = threads.getValue(chat)
        val index = thread.indexOfFirst { it.id == id && !it.deleted }
        if (index < 0) return false
        thread[index] = transform(thread[index])
        return true
    }

    fun reply(chat: String, messageId: String): Boolean {
        val target = threads.getValue(chat).firstOrNull { it.id == messageId && !it.deleted } ?: return false
        val preview = target.text.ifBlank { target.attachment?.name.orEmpty() }
        draft(chat).quote = Quote(target.id, target.author, preview)
        return true
    }

    fun send(chat: String): Message? {
        val draft = draft(chat)
        val text = draft.text.trim()
        if (text.isEmpty() && draft.attachment == null) return null
        val message = Message("sent-${nextMessage++}", "You", text, "Now", own = true,
            quote = draft.quote, attachment = draft.attachment)
        threads.getValue(chat).add(message)
        drafts.getValue(chat).apply {
            this.text = ""
            quote = null
            attachment = null
        }
        return message
    }

    fun delete(chat: String, id: String, scope: DeleteScope): Boolean {
        val thread = threads.getValue(chat)
        val index = thread.indexOfFirst { it.id == id && !it.deleted }
        if (index < 0) return false
        val message = thread[index]
        when (scope) {
            DeleteScope.FOR_ME -> thread.removeAt(index)
            DeleteScope.FOR_EVERYONE -> {
                if (!message.own) return false
                thread[index] = message.copy(text = "", quote = null, attachment = null, deleted = true)
            }
        }
        return true
    }
}
