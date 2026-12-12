package de.offscribe.core.plaud

/**
 * Plaud recordings the user deleted in Offscribe (E-025, Nachtrag 2026-12-12), by recorder serial and `session_id`.
 * The recorder keeps them (hard rule 2), so without this list automatic transfer would load them again with the
 * next list: a deleted recording would never go away. Automatic transfer skips them ([AutoSyncPolicy.toLoad]);
 * loading one by hand still works and takes it off the list ([removing]).
 *
 * Kept as [FILE] next to the recording folders, on the phone only. Immutable; the platform reads, changes and
 * writes the file.
 */
class DeletedPlaudRecordings private constructor(private val entries: Set<Entry>) {
    private data class Entry(val serial: String, val sessionId: Long)

    val size: Int get() = entries.size

    fun contains(serial: String, sessionId: Long): Boolean = Entry(serial, sessionId) in entries

    fun adding(serial: String, sessionId: Long): DeletedPlaudRecordings =
        if (serial.isEmpty() || serial.any { it == '\t' || it == '\n' }) this else DeletedPlaudRecordings(entries + Entry(serial, sessionId))

    fun removing(serial: String, sessionId: Long): DeletedPlaudRecordings = DeletedPlaudRecordings(entries - Entry(serial, sessionId))

    /** Text for [FILE]; [decode] reads it back. Sorted, so the same list always gives the same file. */
    fun encode(): String = buildString {
        append(HEADER).append('\n')
        entries.sortedWith(compareBy({ it.serial }, { it.sessionId })).forEach { append(it.serial).append('\t').append(it.sessionId).append('\n') }
    }

    override fun equals(other: Any?): Boolean = other is DeletedPlaudRecordings && other.entries == entries

    override fun hashCode(): Int = entries.hashCode()

    companion object {
        /** File in the recordings folder (not a recording: its name is no valid recording ID). */
        const val FILE = "plaud-geloescht.txt"

        private const val HEADER = "offscribe-plaud-geloescht 1"

        val EMPTY = DeletedPlaudRecordings(emptySet())

        /** Reads [FILE]. Null, empty or another format gives an empty list; broken lines are skipped. */
        fun decode(text: String?): DeletedPlaudRecordings {
            val lines = text?.lines() ?: return EMPTY
            if (lines.firstOrNull()?.trim() != HEADER) return EMPTY
            val entries = lines.drop(1).mapNotNull { line ->
                val parts = line.split('\t')
                val sessionId = parts.getOrNull(1)?.trim()?.toLongOrNull()
                if (parts.size == 2 && parts[0].isNotEmpty() && sessionId != null) Entry(parts[0], sessionId) else null
            }
            return DeletedPlaudRecordings(entries.toSet())
        }
    }
}
