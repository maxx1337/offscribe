package de.offscribe.core.recording

import de.offscribe.core.asr.TranscriptSegment
import kotlin.math.roundToLong
import kotlin.random.Random

/** Where a recording came from. Phone, Plaud and imported recordings share one folder and one list. */
enum class RecordingSource(val code: String) {
    PHONE("telefon"),
    PLAUD("plaud"),
    /** An audio file the user picked or shared to the app, converted to `audio.wav` ([AudioImport], E-021). */
    IMPORTED("import"),
    /** Several recordings joined into one (E-033): `audio.wav` of all parts, `teile.txt` lists them. */
    JOINED("verbunden"),
    ;

    companion object {
        fun fromCode(code: String): RecordingSource? = entries.firstOrNull { it.code == code }
    }
}

/** Metadata of one recording. Duration and transcript come from the files next to it. */
class RecordingInfo(
    val id: String,
    val source: RecordingSource,
    val title: String,
    val startedAtMillis: Long,
    /** Plaud recordings: the recorder's serial (16 hex digits) and session ID, to find them again. */
    val plaudSerial: String?,
    val plaudSessionId: Long?,
) {
    /** A phone recording (Swift does not see Kotlin default arguments). */
    constructor(id: String, source: RecordingSource, title: String, startedAtMillis: Long) :
        this(id, source, title, startedAtMillis, null, null)

    init {
        require((plaudSerial == null) == (plaudSessionId == null)) { "Plaud serial and session go together" }
        require((source == RecordingSource.PLAUD) == (plaudSerial != null)) { "Plaud recordings need serial and session" }
        require(plaudSerial == null || PLAUD_SERIAL.matches(plaudSerial)) { "Invalid Plaud serial" }
        require(plaudSessionId == null || plaudSessionId in 0..0xffffffffL) { "Invalid Plaud session" }
    }

    override fun equals(other: Any?) = other is RecordingInfo && other.id == id && other.source == source &&
        other.title == title && other.startedAtMillis == startedAtMillis &&
        other.plaudSerial == plaudSerial && other.plaudSessionId == plaudSessionId
    override fun hashCode() = id.hashCode()
    override fun toString() = "RecordingInfo($id, $source, $title, $startedAtMillis, $plaudSerial, $plaudSessionId)"

    private companion object {
        val PLAUD_SERIAL = Regex("^[0-9A-F]{16}$")
    }
}

/**
 * Layout of the recording folder, the same on Android and iOS:
 *
 * ```
 * recordings/<id>/info.txt        RecordingInfoCodec
 *                /audio.wav       PCM 16 bit mono 16 kHz (phone recordings, imported files, joined recordings)
 *                /plaud.bin.part  Plaud: download in progress, resumed at its length (PlaudSync)
 *                /plaud.bin       Plaud: the original "PLAUD.AI" file, kept as downloaded
 *                /audio.ogg       Plaud: decrypted and checked Ogg Opus (PlaudAudioConverter)
 *                /transkript.tsv  TranscriptCodec, once transcribed (with the user's corrections)
 *                /transkript-original.tsv  the recognized version, kept at the first correction
 *                /sprecher.tsv    RecordingSpeakersCodec, when speakers were recognized (E-015)
 *                /transkription-status.txt  TranscriptionStatusCodec: running, failed or cancelled (gone on success)
 *                /markierungen.txt  RecordingMarksCodec: marks set with the Plaud recorder's button (Plaud, joined)
 *                /teile.txt       RecordingPartsCodec, joined recordings only: the parts in order (E-033)
 * ```
 *
 * Everything stays in the app container, excluded from backups (hard rule 1).
 */
object RecordingFiles {
    const val FOLDER = "recordings"
    const val INFO = "info.txt"
    const val AUDIO = "audio.wav"
    const val TRANSCRIPT = "transkript.tsv"
    const val TRANSCRIPT_ORIGINAL = "transkript-original.tsv"
    const val SPEAKERS = "sprecher.tsv"
    const val PLAUD_PARTIAL = "plaud.bin.part"
    const val PLAUD_ORIGINAL = "plaud.bin"
    const val PLAUD_AUDIO = "audio.ogg"
    const val TRANSCRIPTION_STATUS = "transkription-status.txt"
    const val MARKS = "markierungen.txt"
    const val PARTS = "teile.txt"

    /** Recorder sample rate: the ASR input format, so no resampling is needed later. */
    const val PHONE_SAMPLE_RATE = 16_000

    private val ID = Regex("^[0-9]{8}-[0-9]{6}-[0-9a-f]{4}$")

    /**
     * New id like "20261207-211530-3fa2": local start time (sortable) plus a random suffix.
     * The time parts come from the platform, which knows the time zone.
     */
    // Not "newId": Objective-C reserves the "new" prefix, Swift would see "doNewId".
    fun createId(year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int): String =
        createId(year, month, day, hour, minute, second, Random.Default)

    fun createId(year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int, random: Random): String {
        fun pad(v: Int, n: Int = 2) = v.toString().padStart(n, '0')
        val suffix = random.nextInt(0x10000).toString(16).padStart(4, '0')
        return "${pad(year, 4)}${pad(month)}${pad(day)}-${pad(hour)}${pad(minute)}${pad(second)}-$suffix"
    }

    /** Only ids made by [createId] become folder names; nothing else reaches the file system. */
    fun isValidId(id: String): Boolean = ID.matches(id)
}

object RecordingTitles {
    /** Default title of a phone recording, e.g. "Aufnahme 07.12.2026, 21:15". */
    fun phone(year: Int, month: Int, day: Int, hour: Int, minute: Int): String {
        fun two(v: Int) = v.toString().padStart(2, '0')
        return "Aufnahme ${two(day)}.${two(month)}.$year, ${two(hour)}:${two(minute)}"
    }

    /** Default title of a Plaud recording, e.g. "Plaud 07.12.2026, 21:15" (start time on the recorder). */
    fun plaud(year: Int, month: Int, day: Int, hour: Int, minute: Int): String {
        fun two(v: Int) = v.toString().padStart(2, '0')
        return "Plaud ${two(day)}.${two(month)}.$year, ${two(hour)}:${two(minute)}"
    }

    /** Title of an imported file without a usable name, e.g. "Import 08.12.2026, 13:05" (time of the import). */
    fun imported(year: Int, month: Int, day: Int, hour: Int, minute: Int): String {
        fun two(v: Int) = v.toString().padStart(2, '0')
        return "Import ${two(day)}.${two(month)}.$year, ${two(hour)}:${two(minute)}"
    }
}

/**
 * `info.txt`: a version line, then `key=value` lines. Values are escaped like [TranscriptCodec] text.
 * Unknown keys are ignored, so later versions can add fields.
 */
object RecordingInfoCodec {
    private const val HEADER = "offscribe-aufnahme 1"

    fun encode(info: RecordingInfo): String = buildString {
        appendLine(HEADER)
        appendLine("id=${Escaping.escape(info.id)}")
        appendLine("quelle=${info.source.code}")
        appendLine("titel=${Escaping.escape(info.title)}")
        appendLine("beginn=${info.startedAtMillis}")
        if (info.plaudSerial != null) appendLine("plaud-geraet=${info.plaudSerial}")
        if (info.plaudSessionId != null) appendLine("plaud-sitzung=${info.plaudSessionId}")
    }

    /** @throws IllegalArgumentException if [text] is not a valid info file. */
    @Throws(IllegalArgumentException::class) // Swift: `try`, instead of a crash on a broken file
    fun decode(text: String): RecordingInfo {
        val lines = text.lines()
        require(lines.firstOrNull() == HEADER) { "Not a recording info file" }
        val values = lines.drop(1).filter { it.isNotEmpty() }.associate {
            val at = it.indexOf('=')
            require(at > 0) { "Malformed line" }
            it.substring(0, at) to it.substring(at + 1)
        }
        fun value(key: String) = requireNotNull(values[key]) { "Missing $key" }
        val id = Escaping.unescape(value("id"))
        require(RecordingFiles.isValidId(id)) { "Invalid id" }
        return RecordingInfo(
            id = id,
            source = requireNotNull(RecordingSource.fromCode(value("quelle"))) { "Unknown source" },
            title = Escaping.unescape(value("titel")),
            startedAtMillis = requireNotNull(value("beginn").toLongOrNull()) { "Invalid start" },
            plaudSerial = values["plaud-geraet"],
            plaudSessionId = values["plaud-sitzung"]?.let { requireNotNull(it.toLongOrNull()) { "Invalid Plaud session" } },
        )
    }
}

/**
 * `transkript.tsv`: a version line, then one line per segment: start seconds, end seconds, text, separated by
 * tabs. Keeps the times, which the speaker assignment (E-011) needs later; the readable text comes from
 * [de.offscribe.core.asr.TranscriptFormat]. An optional fourth column holds the word start times
 * ([TranscriptSegment.wordStarts]) as whole milliseconds after the segment start, separated by commas; lines
 * without it (older files, models without token times) stay valid.
 */
object TranscriptCodec {
    private const val HEADER = "offscribe-transkript 1"

    fun encode(segments: List<TranscriptSegment>): String = buildString {
        appendLine(HEADER)
        for (s in segments) {
            append(s.startSeconds.toString()).append('\t')
            append(s.endSeconds.toString()).append('\t')
            append(Escaping.escape(s.text))
            if (s.wordStarts.isNotEmpty()) {
                append('\t')
                append(s.wordStarts.joinToString(",") { ((it - s.startSeconds) * 1000).roundToLong().toString() })
            }
            appendLine()
        }
    }

    /** @throws IllegalArgumentException if [text] is not a valid transcript file. */
    @Throws(IllegalArgumentException::class)
    fun decode(text: String): List<TranscriptSegment> {
        val lines = text.lines()
        require(lines.firstOrNull() == HEADER) { "Not a transcript file" }
        return lines.drop(1).filter { it.isNotEmpty() }.map { line ->
            val parts = line.split('\t')
            require(parts.size == 3 || parts.size == 4) { "Malformed line" }
            val start = requireNotNull(parts[0].toDoubleOrNull()) { "Invalid start" }
            val words = parts.getOrNull(3)?.takeIf { it.isNotEmpty() }?.split(',')?.map {
                start + requireNotNull(it.toLongOrNull()) { "Invalid word time" } / 1000.0
            }
            TranscriptSegment(
                start,
                requireNotNull(parts[1].toDoubleOrNull()) { "Invalid end" },
                Escaping.unescape(parts[2]),
                words.orEmpty(),
            )
        }
    }
}

/** Backslash escaping of tab, line breaks and backslash, so a value stays on one line. */
internal object Escaping {
    fun escape(value: String): String = buildString(value.length) {
        for (c in value) when (c) {
            '\\' -> append("\\\\")
            '\t' -> append("\\t")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            else -> append(c)
        }
    }

    fun unescape(value: String): String = buildString(value.length) {
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if (c == '\\') {
                require(i + 1 < value.length) { "Dangling escape" }
                append(
                    when (val n = value[i + 1]) {
                        '\\' -> '\\'
                        't' -> '\t'
                        'n' -> '\n'
                        'r' -> '\r'
                        else -> throw IllegalArgumentException("Unknown escape \\$n")
                    },
                )
                i += 2
            } else {
                append(c)
                i++
            }
        }
    }
}
