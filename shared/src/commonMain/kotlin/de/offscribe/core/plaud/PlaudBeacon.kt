package de.offscribe.core.plaud

/**
 * The iBeacon a Plaud recorder sends when "Autom. App-Übertragung" is on in the Plaud app (observed at the user's own
 * recorder, 2026-12-10, docs/plaud-protokoll.md; not in [PA] or [OP]): about every 10 s, UUID = the first 15 characters
 * of the serial as ASCII, then one counter byte 0..9 that equals the major value. Offscribe watches these UUIDs to be
 * woken when the recorder is near (E-027, iOS region monitoring); it never sends anything because of them.
 *
 * Unconfirmed: whether the counter always runs 0..9 and whether the beacon is sent only while recording.
 */
object PlaudBeacon {
    const val SERIAL_CHARS = 15
    const val COUNTER_VALUES = 10

    /** The UUIDs to watch (uppercase, 8-4-4-4-12), one per counter value; empty if the serial is too short or not ASCII. */
    fun uuids(serial: String): List<String> {
        if (serial.length < SERIAL_CHARS || serial.take(SERIAL_CHARS).any { it.code !in 0x21..0x7E }) return emptyList()
        val prefix = serial.take(SERIAL_CHARS).map { it.code }
        return (0 until COUNTER_VALUES).map { counter -> format(prefix + counter) }
    }

    private fun format(bytes: List<Int>): String {
        val hex = bytes.joinToString("") { it.toString(16).padStart(2, '0').uppercase() }
        return listOf(hex.substring(0, 8), hex.substring(8, 12), hex.substring(12, 16), hex.substring(16, 20), hex.substring(20))
            .joinToString("-")
    }
}
