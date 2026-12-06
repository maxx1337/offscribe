package de.offscribe.core.plaud

/** Plaud product family, derived from the first three digits of the serial number. */
enum class PlaudModel(val serialPrefixes: Set<String>) {
    NOTE_PRO(setOf("881", "883")),
    NOTE(setOf("888")),
    NOTEPIN(setOf("880")),
    NOTEPIN_S(setOf("882")),
    PLAUD_ONE(setOf("860")),
    UNKNOWN(emptySet());

    companion object {
        fun fromSerial(serial: String): PlaudModel =
            entries.firstOrNull { model -> model.serialPrefixes.any { serial.startsWith(it) } } ?: UNKNOWN
    }
}
