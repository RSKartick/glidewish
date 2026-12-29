package com.glidewish.accuracylab

internal class LabFiles {
    enum class Folder(val label: String) { DOWNLOADS("Downloads"), DOCUMENTS("Documents"), ARCHIVE("Archive"), TRASH("Trash") }

    data class Document(
        val id: String, val name: String, val folder: Folder, val size: String, val preview: String,
    )

    private val documents = listOf(
        Document("download-receipt", "receipt.pdf", Folder.DOWNLOADS, "42 KB", "Bicycle rental · June 14 · $24.00"),
        Document("document-receipt", "receipt.pdf", Folder.DOCUMENTS, "68 KB", "Studio supplies · June 18 · $31.50"),
        Document("schedule", "schedule.txt", Folder.DOWNLOADS, "2 KB", "Community room · Thursday · 6 PM"),
        Document("notes", "meeting-notes.txt", Folder.DOCUMENTS, "4 KB", "Bring a sketch and two spare pens."),
        Document("old-invoice", "invoice.pdf", Folder.ARCHIVE, "55 KB", "Blue Harbor Books · May 3 · $19.95"),
    ).associateByTo(linkedMapOf()) { it.id }
    private val origins = mutableMapOf<String, Folder>()

    fun list(folder: Folder, query: String = ""): List<Document> =
        documents.values.filter { it.folder == folder && it.name.contains(query.trim(), ignoreCase = true) }

    fun find(id: String): Document? = documents[id]

    fun rename(id: String, name: String): Boolean {
        val document = documents[id] ?: return false
        val trimmed = name.trim()
        if (document.folder == Folder.TRASH || trimmed.isEmpty() || trimmed.length > 80 ||
            trimmed in setOf(".", "..") || trimmed.any { it.isISOControl() || it in "\\/" } ||
            conflicts(id, document.folder, trimmed)) return false
        documents[id] = document.copy(name = trimmed)
        return true
    }

    fun move(id: String, folder: Folder): Boolean {
        val document = documents[id] ?: return false
        if (folder == Folder.TRASH || document.folder == Folder.TRASH || folder == document.folder ||
            conflicts(id, folder, document.name)) return false
        documents[id] = document.copy(folder = folder)
        return true
    }

    fun trash(id: String): Boolean {
        val document = documents[id] ?: return false
        if (document.folder == Folder.TRASH) return false
        origins[id] = document.folder
        documents[id] = document.copy(folder = Folder.TRASH)
        return true
    }

    fun restore(id: String): Boolean {
        val document = documents[id] ?: return false
        val origin = origins[id] ?: return false
        if (conflicts(id, origin, document.name)) return false
        documents[id] = document.copy(folder = origin)
        origins.remove(id)
        return true
    }

    private fun conflicts(id: String, folder: Folder, name: String) =
        documents.values.any { it.id != id && it.folder == folder && it.name.equals(name, ignoreCase = true) }
}
