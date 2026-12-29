package com.glidewish.accuracylab

import android.app.Activity
import android.app.AlertDialog
import android.widget.LinearLayout
import android.widget.TextView
import com.glidewish.accuracylab.LabFiles.Folder

internal class FilesFixture(
    private val activity: Activity,
    status: TextView,
    private val files: LabFiles,
    private val record: (String) -> Unit,
) {
    private val views = WorkflowViews(activity, status, LabSkin.FILES)

    fun show() {
        val page = views.page("Files and folders")
        for (folder in Folder.entries) {
            val count = files.list(folder).size
            page.addView(views.tile(folder.label, "$count files", icon = LabIcon.FOLDER) {
                record("files opened ${folder.label}")
                showFolder(folder)
            })
        }
    }

    private fun showFolder(folder: Folder, initialQuery: String = "") {
        val page = views.page(folder.label)
        val rows = views.column()
        page.addView(views.button("Folders", ::show))
        views.search(page, "Search ${folder.label}", initialQuery) { query ->
            record("files search ${folder.label} matches=${files.list(folder, query).size}")
            showDocuments(rows, folder, query)
        }
        page.addView(rows)
        showDocuments(rows, folder, initialQuery)
    }

    private fun showDocuments(rows: LinearLayout, folder: Folder, query: String) {
        rows.removeAllViews()
        val documents = files.list(folder, query)
        if (documents.isEmpty()) rows.addView(views.label("No matching files"))
        for (document in documents) {
            rows.addView(views.tile(document.name, "${document.folder.label} · ${document.size}",
                icon = LabIcon.DOCUMENT, note = document.name.substringAfterLast('.').uppercase(java.util.Locale.ROOT)) {
                record("files preview ${document.id}")
                showPreview(document, query)
            })
        }
    }

    private fun showPreview(document: LabFiles.Document, query: String) {
        val page = views.page(document.name)
        page.addView(views.card().apply {
            addView(views.label("${document.folder.label} · ${document.size}", 13f))
            addView(views.label(document.preview, 18f))
        })
        if (document.folder == Folder.TRASH) {
            page.addView(views.button("Restore file") {
                if (files.restore(document.id)) {
                    record("files restored ${document.id}")
                    showFolder(Folder.TRASH, query)
                } else record("files restore blocked ${document.id} name conflict")
            })
        } else {
            page.addView(views.button("Rename file") { rename(document, query) })
            page.addView(views.button("Move file") {
                val folders = Folder.entries.filter { it != Folder.TRASH && it != document.folder }
                views.choose("Move to folder", folders.map { it.label }) { index ->
                    val folder = folders[index]
                    if (files.move(document.id, folder)) {
                        record("files moved ${document.id} to ${folder.label}")
                        showFolder(folder)
                    } else record("files move blocked ${document.id} name conflict")
                }
            })
            page.addView(views.button("Move to trash") {
                views.confirm("Move to trash", "Move ${document.name} from ${document.folder.label}?", "Move to trash") {
                    if (files.trash(document.id)) record("files trashed ${document.id}")
                    showFolder(document.folder, query)
                }
            })
        }
        page.addView(views.button("Back to ${document.folder.label}") { showFolder(document.folder, query) })
    }

    private fun rename(document: LabFiles.Document, query: String) {
        val field = views.input("File name", document.name)
        val dialog = AlertDialog.Builder(activity).setTitle("Rename file").setView(field)
            .setPositiveButton("Rename", null).setNegativeButton("Cancel", null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (files.rename(document.id, field.text.toString())) {
                    views.hideKeyboard(field)
                    dialog.dismiss()
                    record("files renamed ${document.id}")
                    files.find(document.id)?.let { showPreview(it, query) }
                } else field.error = "Use a unique file name"
            }
        }
        dialog.show()
    }
}
