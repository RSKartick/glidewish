package com.glidewish.accuracylab

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.widget.LinearLayout
import android.widget.TextView

internal class ChatFixture(
    private val activity: Activity,
    status: TextView,
    private val chats: LabChats,
    private val files: LabFiles,
    private val record: (String) -> Unit,
    private val pickFile: (String) -> Unit,
) {
    private val views = WorkflowViews(activity, status, LabSkin.CHAT)
    private var lastQuery = ""

    fun show() {
        val page = views.page("Conversations")
        val results = views.column()
        views.search(page, "Search chats", lastQuery) { query ->
            lastQuery = query
            record("chat search matches=${chats.search(query).size}")
            showChatList(results)
        }
        page.addView(results)
        showChatList(results)
    }

    private fun showChatList(rows: LinearLayout) {
        rows.removeAllViews()
        val matches = chats.search(lastQuery)
        if (matches.isEmpty()) rows.addView(views.label("No conversations found"))
        for (chat in matches) {
            val draft = chats.draft(chat.id)
            val latest = chats.messages(chat.id).lastOrNull()
            val preview = latest?.text?.take(60).orEmpty()
            val detail = listOf(chat.detail, preview).filter { it.isNotBlank() }.joinToString(" · ")
            val note = if (draft.text.isNotBlank() || draft.attachment != null) "Draft" else latest?.time
            rows.addView(views.tile(chat.name, detail, portrait(chat), note = note) {
                record("chat opened ${chat.id}")
                showThread(chat)
            })
        }
    }

    private fun showThread(chat: LabChats.Chat) {
        val draft = chats.draft(chat.id)
        val field = views.input("Message", draft.text, multiline = true)
        views.watch(field) { draft.text = it }
        val composer = views.column().apply {
            draft.quote?.let { quote ->
                addView(views.card(LabSkin.CHAT.tint).apply {
                    addView(views.label("Replying to ${quote.author}\n${quote.text.take(100)}", 13f))
                })
                addView(views.button("Clear reply") {
                    draft.quote = null
                    record("chat reply cleared ${chat.id}")
                    showThread(chat)
                })
            }
            draft.attachment?.let { document ->
                addView(views.label("Attachment: ${document.name} · ${document.location}"))
                addView(views.button("Remove attachment") {
                    draft.attachment = null
                    record("chat attachment removed ${chat.id} ${document.id}")
                    showThread(chat)
                })
            }
            addView(field)
            addView(views.row(
                views.button("Attach file") { pickFile(chat.id) },
                views.button("Send") {
                    val sent = chats.send(chat.id)
                    if (sent != null) {
                        views.hideKeyboard(field)
                        record("chat sent ${chat.id} ${sent.id} quote=${sent.quote?.id ?: "none"} " +
                            "attachment=${sent.attachment?.id ?: "none"}")
                        showThread(chat)
                    } else {
                        record("chat empty draft ${chat.id}")
                    }
                },
            ))
            addView(views.button("Sample attachments") { chooseAttachment(chat) })
        }
        val page = views.page(chat.name, composer, headerArt = portrait(chat))
        page.addView(views.button("Conversations") {
            views.hideKeyboard(field)
            show()
        })
        for (message in chats.messages(chat.id)) {
            val text = if (message.deleted) "Message deleted" else buildString {
                if (message.forwarded) append("Forwarded\n")
                message.quote?.let { append("Reply to ${it.author}: ${it.text}\n") }
                if (message.text.isNotEmpty()) append(message.text)
                message.attachment?.let { append("\nAttachment: ${it.name}") }
                if (message.starred) append("\n★ Starred")
                message.reaction?.let { append("\nReaction: $it") }
            }
            page.addView(views.bubble("${message.author} · ${message.time}\n$text", message.own).apply {
                if (!message.deleted) setOnLongClickListener {
                    messageActions(chat, message)
                    true
                }
            })
        }
    }

    fun attachFromDevice(chatId: String, name: String, uri: String) {
        val chat = chats.search("").singleOrNull { it.id == chatId } ?: return
        val attachment = chats.attachPicked(chat.id, name, uri)
        record("chat attached ${chat.id} ${attachment.id}")
        showThread(chat)
    }

    private fun portrait(chat: LabChats.Chat) = LabVisuals.photo(activity, when (chat.id) {
        "mira-patel" -> 0
        "mira-patil" -> 1
        else -> 2
    }, round = true)

    private fun messageActions(chat: LabChats.Chat, message: LabChats.Message) {
        val actions = buildList<Pair<String, () -> Unit>> {
            add("Reply" to {
                if (chats.reply(chat.id, message.id)) {
                    record("chat reply selected ${chat.id} ${message.id}")
                    showThread(chat)
                }
            })
            add("Forward" to { forward(chat, message) })
            if (message.text.isNotBlank()) add("Copy text" to {
                activity.getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText("Target Lab message", message.text))
                record("chat copied ${chat.id} ${message.id}")
            })
            add((if (message.starred) "Unstar" else "Star") to {
                if (chats.star(chat.id, message.id, !message.starred)) {
                    record("chat starred ${chat.id} ${message.id} ${!message.starred}")
                    showThread(chat)
                }
            })
            add("React" to {
                val reactions = listOf("👍 Like", "❤️ Love", "😂 Laugh", "😮 Surprised", "Remove reaction")
                views.choose("Message reaction", reactions) { index ->
                    if (chats.react(chat.id, message.id, reactions[index].takeUnless { index == reactions.lastIndex })) {
                        record("chat reaction ${chat.id} ${message.id} option=$index")
                        showThread(chat)
                    }
                }
            })
            add("Message info" to {
                views.choose("Message info", listOf("From: ${message.author}", "Time: ${message.time}",
                    if (message.own) "Sent in Target Lab" else "Received sample message")) {}
            })
            add("Delete" to { delete(chat, message) })
        }
        views.choose("Message actions", actions.map { it.first }) { actions[it].second() }
    }

    private fun forward(chat: LabChats.Chat, message: LabChats.Message) {
        val targets = chats.search("").filterNot { it.id == chat.id }
        views.choose("Forward to", targets.map { "${it.name} · ${it.detail}" }) { index ->
            val target = targets[index]
            views.confirm("Forward message", "Send this message to ${target.name}?", "Forward message") {
                val forwarded = chats.forward(chat.id, message.id, target.id)
                if (forwarded != null) {
                    record("chat forwarded from=${chat.id} to=${target.id} source=${message.id} sent=${forwarded.id}")
                    showThread(target)
                }
            }
        }
    }

    private fun delete(chat: LabChats.Chat, message: LabChats.Message) {
        val choices = if (message.own) listOf("Delete for me", "Delete for everyone") else listOf("Delete for me")
        views.choose("Delete message", choices) { choice ->
            val scope = if (choice == 0) LabChats.DeleteScope.FOR_ME else LabChats.DeleteScope.FOR_EVERYONE
            if (chats.delete(chat.id, message.id, scope)) {
                record("chat deleted ${chat.id} ${message.id} ${scope.name.lowercase(java.util.Locale.ROOT)}")
                showThread(chat)
            }
        }
    }

    private fun chooseAttachment(chat: LabChats.Chat) {
        val folders = LabFiles.Folder.entries.filter { it != LabFiles.Folder.TRASH }
        views.choose("Choose folder", folders.map { it.label }) { folderIndex ->
            val folder = folders[folderIndex]
            val documents = files.list(folder)
            if (documents.isEmpty()) {
                views.choose(folder.label, listOf("Folder is empty")) {}
            } else {
                views.choose(folder.label, documents.map { "${it.name} · ${it.size}" }) { documentIndex ->
                    val document = documents[documentIndex]
                    chats.attachSample(chat.id, document)
                    record("chat attached ${chat.id} ${document.id}")
                    showThread(chat)
                }
            }
        }
    }
}
