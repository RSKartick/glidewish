package com.glidewish.accuracylab

import android.app.Activity
import android.widget.LinearLayout
import android.widget.TextView
import com.glidewish.accuracylab.LabMail.Folder

internal class MailFixture(
    private val activity: Activity,
    status: TextView,
    private val mail: LabMail,
    private val record: (String) -> Unit,
) {
    private val views = WorkflowViews(activity, status, LabSkin.MAIL)
    private val queries = mutableMapOf<Folder, String>()

    fun show(folder: Folder = Folder.INBOX) {
        val page = views.page(folder.label)
        val rows = views.column()
        page.addView(views.row(
            views.button("Mail folders") {
                val choices = Folder.entries
                views.choose("Mail folders", choices.map { it.label }) { index ->
                    val choice = choices[index]
                    record("mail folder ${choice.label}")
                    show(choice)
                }
            },
            views.button("Compose email") { showDraft(mail.compose(), folder) },
        ))
        views.search(page, "Search ${folder.label}", queries[folder].orEmpty()) { query ->
            queries[folder] = query
            val count = if (folder == Folder.DRAFTS) mail.drafts(query).size else mail.list(folder, query).size
            record("mail search ${folder.label} matches=$count")
            showRows(rows, folder, query)
        }
        page.addView(rows)
        showRows(rows, folder, queries[folder].orEmpty())
    }

    private fun showRows(rows: LinearLayout, folder: Folder, query: String) {
        rows.removeAllViews()
        if (folder == Folder.DRAFTS) {
            val drafts = mail.drafts(query)
            if (drafts.isEmpty()) rows.addView(views.label("No matching drafts"))
            for (draft in drafts) {
                val subject = draft.subject.ifBlank { "Untitled draft" }
                val recipient = draft.to.ifBlank { "No recipient" }
                rows.addView(views.tile(subject, recipient, icon = LabIcon.DOCUMENT, note = "Draft") { showDraft(draft, folder) })
            }
            return
        }
        val matches = mail.list(folder, query)
        if (matches.isEmpty()) rows.addView(views.label("No matching emails"))
        for (message in matches) {
            val address = if (folder == Folder.SENT) message.to else message.from
            val snippet = message.body.replace('\n', ' ').take(64)
            val portrait = if (address == "rowan@studio.example") LabVisuals.photo(activity, 2, round = true) else null
            rows.addView(views.tile(message.subject, "$address\n$snippet", art = portrait,
                note = "Unread".takeIf { message.unread }, emphasized = message.unread) {
                mail.open(message.id)?.let {
                    record("mail opened ${it.id}")
                    showMessage(it)
                }
            })
        }
    }

    private fun showMessage(message: LabMail.Message) {
        val page = views.page(message.subject)
        page.addView(views.card().apply {
            addView(views.label("From: ${message.from}\nTo: ${message.to}", 14f))
            addView(views.label(message.body))
        })
        if (message.folder == Folder.TRASH) {
            page.addView(views.button("Restore email") {
                if (mail.restore(message.id)) record("mail restored ${message.id}")
                show(Folder.TRASH)
            })
        } else {
            if (message.folder == Folder.INBOX) {
                page.addView(views.button("Reply") { showDraft(mail.compose(message), message.folder) })
            }
            page.addView(views.button("Move email to trash") {
                views.confirm("Move email to trash", message.subject, "Move to trash") {
                    if (mail.trash(message.id)) record("mail trashed ${message.id}")
                    show(message.folder)
                }
            })
        }
        page.addView(views.button("Back to ${message.folder.label}") { show(message.folder) })
    }

    private fun showDraft(draft: LabMail.Draft, parent: Folder) {
        val page = views.page(if (draft.replyTo == null) "New email" else "Reply to email")
        val to = views.input("To", draft.to, email = true)
        val subject = views.input("Subject", draft.subject)
        val body = views.input("Email body", draft.body, multiline = true)
        views.watch(to) { draft.to = it }
        views.watch(subject) { draft.subject = it }
        views.watch(body) { draft.body = it }
        val source = draft.replyTo?.let(mail::message)
        source?.let { page.addView(views.label("Replying to ${it.from}\n${it.subject}")) }
        page.addView(to)
        page.addView(subject)
        page.addView(body)
        page.addView(views.button("Send") {
            val sent = mail.send(draft.id)
            if (sent == null) {
                record("mail send blocked incomplete draft")
                when {
                    draft.to.isBlank() -> to.error = "Enter a recipient"
                    draft.subject.isBlank() -> subject.error = "Enter a subject"
                    draft.body.isBlank() -> body.error = "Enter a message"
                    else -> to.error = "Enter a valid email address"
                }
            } else {
                views.hideKeyboard(body)
                record("mail sent ${sent.id} reply=${sent.replyTo ?: "none"}")
                showMessage(sent)
            }
        })
        page.addView(views.button("Save draft") {
            views.hideKeyboard(body)
            record("mail draft saved ${draft.id}")
            show(Folder.DRAFTS)
        })
        page.addView(views.button("Discard draft") {
            views.confirm("Discard draft", "Remove this unsent email?", "Discard") {
                if (mail.discard(draft.id)) record("mail draft discarded ${draft.id}")
                show(parent)
            }
        })
    }
}
