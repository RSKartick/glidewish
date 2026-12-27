package com.glidewish.app.agent

internal object TodayChatScope {
    data class Row(val key: String, val top: Int)
    data class Divider(val top: Int, val bottom: Int, val today: Boolean, val knownOlder: Boolean = false)

    fun outgoingStatus(labels: List<String>): Boolean = labels.any {
        it in setOf("read", "sent", "delivered", "sending") ||
            it.startsWith("read at ") || it.startsWith("delivered at ")
    }

    /** Only a genuine day divider or a unique overlap from the preceding viewport establishes the date. */
    fun verifiedRows(rows: List<Row>, dividers: List<Divider>, previousKeys: Set<String>): List<Row> {
        val ordered = rows.sortedBy { it.top }
        val unique = ordered.groupingBy { it.key }.eachCount()
        val anchor = ordered.firstOrNull { it.key in previousKeys && unique[it.key] == 1 }
        return ordered.filter { row ->
            val preceding = dividers.filter { it.bottom <= row.top }.maxByOrNull { it.bottom }
            preceding?.today ?: (anchor != null && row.top >= anchor.top &&
                dividers.none { it.top in anchor.top..row.top })
        }
    }

    fun uniqueKeys(rows: List<Row>): Set<String> =
        rows.groupingBy { it.key }.eachCount().filterValues { it == 1 }.keys
}
