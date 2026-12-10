package de.offscribe.core.speakers

import de.offscribe.core.asr.TranscriptFormat
import de.offscribe.core.asr.TranscriptSegment

/**
 * One speaker of a stored recording ("S1", "S2", …): how much they speak, whom the user confirmed them as, and the
 * cluster embedding while it is still needed.
 *
 * The embedding is kept only until the user decides who the speaker is (E-015): with the decision it is either added
 * to the person's voice print (with consent) or dropped (without consent, or too little speech). So a recording never
 * keeps a biometric vector of a known person, and a cluster cannot be learned twice.
 */
class StoredSpeaker(
    val key: String,
    val speechSeconds: Double,
    /** ID in the [SpeakerDatabase] of the confirmed person, or null while undecided. */
    val personId: Long?,
    embedding: FloatArray?,
) {
    private val vector: FloatArray? = embedding?.copyOf()

    val embedding: FloatArray? get() = vector?.copyOf()
    val hasEmbedding: Boolean get() = vector != null

    internal fun with(personId: Long? = this.personId, keepEmbedding: Boolean = true) =
        StoredSpeaker(key, speechSeconds, personId, if (keepEmbedding) vector else null)

    override fun equals(other: Any?) = other is StoredSpeaker && other.key == key && other.speechSeconds == speechSeconds &&
        other.personId == personId && other.vector.contentEqualsNullable(vector)

    override fun hashCode() = key.hashCode()

    override fun toString() = "StoredSpeaker($key, $speechSeconds s, person=$personId, embedding=${vector != null})"
}

private fun FloatArray?.contentEqualsNullable(other: FloatArray?) =
    if (this == null || other == null) this == null && other == null else contentEquals(other)

/**
 * The speakers of one stored recording (`sprecher.tsv` next to the transcript, E-015): who speaks when, and who
 * each speaker is. Immutable; every change returns a new value that the platform saves.
 */
class RecordingSpeakerData(
    /** Embedding model the embeddings come from; embeddings of another model are not used for suggestions. */
    val modelId: String,
    val speakers: List<StoredSpeaker>,
    /** Recording time, sorted by start; [SpeakerTurn.speaker] is an index into [speakers]. */
    val turns: List<SpeakerTurn>,
) {
    init {
        require(speakers.map { it.key }.toSet().size == speakers.size) { "Speaker keys must be unique" }
        require(turns.all { it.speaker in speakers.indices }) { "Turn refers to an unknown speaker" }
        val people = speakers.mapNotNull { it.personId }
        require(people.toSet().size == people.size) { "A person can be only one speaker of a recording" }
    }

    /** Index of the speaker who says the piece from [startSeconds] to [endSeconds] (most overlap), or null. */
    fun speakerOf(startSeconds: Double, endSeconds: Double): Int? = SpeakerAttribution.speakerOf(startSeconds, endSeconds, turns)

    val hasEmbeddings: Boolean get() = speakers.any { it.hasEmbedding }

    /** The same speakers and names without any embedding ("alle Stimmdaten löschen"). */
    fun withoutEmbeddings() = RecordingSpeakerData(modelId, speakers.map { it.with(keepEmbedding = false) }, turns)

    /** Nobody confirmed and no embeddings, e.g. after the speaker database itself was deleted (its IDs restart). */
    fun cleared() = RecordingSpeakerData(modelId, speakers.map { StoredSpeaker(it.key, it.speechSeconds, null, null) }, turns)

    /**
     * This (fresh) result of transcribing a recording again, with the decisions of the [previous] result of the same
     * recording carried over: each new speaker is matched to the previous speaker it overlaps most in time (greedy,
     * largest overlap first, one to one). A match inherits the confirmed person, and when the previous speaker's
     * embedding was already used or dropped, the new one is dropped too, so the same voice is never learned twice.
     */
    fun carryOver(previous: RecordingSpeakerData): RecordingSpeakerData {
        class Overlap(val new: Int, val old: Int, val seconds: Double)
        val pairs = mutableListOf<Overlap>()
        for (n in speakers.indices) {
            val mine = turns.filter { it.speaker == n }
            for (o in previous.speakers.indices) {
                var overlap = 0.0
                for (a in mine) for (b in previous.turns) {
                    if (b.speaker != o) continue
                    overlap += (minOf(a.endSeconds, b.endSeconds) - maxOf(a.startSeconds, b.startSeconds)).coerceAtLeast(0.0)
                }
                if (overlap > 0) pairs += Overlap(n, o, overlap)
            }
        }
        val match = mutableMapOf<Int, Int>()
        val taken = mutableSetOf<Int>()
        for (p in pairs.sortedByDescending { it.seconds }) {
            if (p.new in match || p.old in taken) continue
            match[p.new] = p.old
            taken += p.old
        }
        return RecordingSpeakerData(
            modelId,
            speakers.mapIndexed { n, s ->
                val old = match[n]?.let { previous.speakers[it] }
                if (old != null) return@mapIndexed s.with(personId = old.personId, keepEmbedding = old.hasEmbedding)
                // Unmatched, e.g. two speakers the user had joined by hand and the new diarization splits again: if it
                // mostly overlaps a speaker whose embedding was already used or dropped, its voice must not be learned again.
                val main = pairs.filter { it.new == n }.maxByOrNull { it.seconds }
                val mine = turns.filter { it.speaker == n }.sumOf { it.seconds }
                val learned = main != null && main.seconds >= mine / 2 && !previous.speakers[main.old].hasEmbedding &&
                    (previous.speakers[main.old].personId != null ||
                        previous.speakers[main.old].speechSeconds >= RecognitionPolicy.MIN_SPEECH_SECONDS)
                if (learned) s.with(keepEmbedding = false) else s
            },
            turns,
        )
    }

    /** Whether "Zu viele?" can change anything: some two speakers may be joined. */
    val canReduce: Boolean
        get() = speakers.indices.any { a -> (a + 1 until speakers.size).any { b -> canMerge(a, b) } }

    /** Whether speakers [a] and [b] may be one person: not two different confirmed people. */
    fun canMerge(a: Int, b: Int): Boolean {
        if (a == b || a !in speakers.indices || b !in speakers.indices) return false
        val pa = speakers[a].personId
        val pb = speakers[b].personId
        return pa == null || pb == null || pa == pb
    }

    /**
     * Speakers [a] and [b] are one person (the user says so, or [reducedTo] decides): their turns become one speaker.
     * A confirmed person carries over. Both undecided: the embeddings are averaged weighted by speech, like a cluster
     * embedding. When one of them is decided, the result has no embedding, because a decided speaker's embedding was
     * already used or dropped and the same voice must never be learned twice (E-015). The same when only one has an
     * embedding and the other has real speech without one (embedding dropped earlier): the kept embedding would stand
     * for speech it does not contain. Speech adds up; overlapping turns of both count twice. Keys are renumbered
     * "S1", "S2", … by first appearance.
     */
    @Throws(IllegalArgumentException::class)
    fun merged(a: Int, b: Int): RecordingSpeakerData {
        require(canMerge(a, b)) { "Speakers $a and $b cannot be merged" }
        val sa = speakers[a]
        val sb = speakers[b]
        val decided = sa.personId != null || sb.personId != null
        val embedding = if (decided) null else when {
            sa.hasEmbedding && sb.hasEmbedding && sa.embedding!!.size == sb.embedding!!.size &&
                sa.speechSeconds > 0 && sb.speechSeconds > 0 ->
                ClusterEmbedding().apply {
                    add(sa.embedding!!, sa.speechSeconds)
                    add(sb.embedding!!, sb.speechSeconds)
                }.result()
            sa.hasEmbedding && sb.speechSeconds < RecognitionPolicy.MIN_SPEECH_SECONDS -> sa.embedding
            sb.hasEmbedding && sa.speechSeconds < RecognitionPolicy.MIN_SPEECH_SECONDS -> sb.embedding
            else -> null
        }
        val keep = minOf(a, b)
        val drop = maxOf(a, b)
        val joined = StoredSpeaker(sa.key, sa.speechSeconds + sb.speechSeconds, sa.personId ?: sb.personId, embedding)
        val rest = speakers.mapIndexedNotNull { i, s -> if (i == drop) null else if (i == keep) joined else s }
        val index = { old: Int -> if (old == drop) keep else if (old > drop) old - 1 else old }
        return renumbered(rest, turns.map { SpeakerTurn(it.startSeconds, it.endSeconds, index(it.speaker)) })
    }

    /**
     * At most [count] speakers, for when the user knows how many people spoke and the diarization found more.
     * Merges step by step: first undecided speakers with too little speech to compare (no embedding, under
     * [RecognitionPolicy.MIN_SPEECH_SECONDS]) into the speaker nearest in time; then the two most similar embeddings;
     * speakers that cannot be compared (decided or with a dropped embedding) last, the one with the least speech into
     * the speaker nearest in time. Two different
     * confirmed people are never merged, so the result can have more than [count] speakers.
     */
    @Throws(IllegalArgumentException::class)
    fun reducedTo(count: Int): RecordingSpeakerData {
        require(count >= 1) { "At least one speaker" }
        var data = this
        while (data.speakers.size > count) data = data.mergeStep() ?: break
        return data
    }

    private fun mergeStep(): RecordingSpeakerData? {
        val n = speakers.size
        val tiny = speakers.indices.filter {
            speakers[it].personId == null && !speakers[it].hasEmbedding && speakers[it].speechSeconds < RecognitionPolicy.MIN_SPEECH_SECONDS
        }.minByOrNull { speakers[it].speechSeconds }
        if (tiny != null) nearestInTime(tiny)?.let { return merged(tiny, it) }
        var best: Pair<Int, Int>? = null
        var bestSimilarity = Double.NEGATIVE_INFINITY
        for (a in 0 until n) for (b in a + 1 until n) {
            if (!canMerge(a, b)) continue
            val ea = speakers[a].embedding ?: continue
            val eb = speakers[b].embedding ?: continue
            if (ea.size != eb.size) continue
            val sim = cosineSimilarity(ea, eb)
            if (sim > bestSimilarity) {
                bestSimilarity = sim
                best = a to b
            }
        }
        best?.let { return merged(it.first, it.second) }
        for (s in speakers.indices.sortedBy { speakers[it].speechSeconds }) {
            nearestInTime(s)?.let { return merged(s, it) }
        }
        return null
    }

    /** The speaker that [index] may merge with whose turns come closest in time to one of [index]'s turns. */
    private fun nearestInTime(index: Int): Int? {
        val mine = turns.filter { it.speaker == index }
        var best: Int? = null
        var bestGap = Double.POSITIVE_INFINITY
        for (t in turns) {
            if (t.speaker == index || !canMerge(index, t.speaker)) continue
            for (m in mine) {
                val gap = maxOf(t.startSeconds - m.endSeconds, m.startSeconds - t.endSeconds, 0.0)
                if (gap < bestGap || (gap == bestGap && speakers[t.speaker].speechSeconds > speakers[best!!].speechSeconds)) {
                    bestGap = gap
                    best = t.speaker
                }
            }
        }
        if (best != null) return best
        // No turns to compare: the speaker with the most speech that it may merge with.
        return speakers.indices.filter { canMerge(index, it) }.maxByOrNull { speakers[it].speechSeconds }
    }

    private fun renumbered(list: List<StoredSpeaker>, newTurns: List<SpeakerTurn>): RecordingSpeakerData {
        val first = list.indices.associateWith { i -> newTurns.filter { it.speaker == i }.minOfOrNull { it.startSeconds } ?: Double.MAX_VALUE }
        val order = list.indices.sortedWith(compareBy({ first.getValue(it) }, { it }))
        val position = order.withIndex().associate { (pos, old) -> old to pos }
        val ordered = order.mapIndexed { pos, old -> list[old].let { StoredSpeaker("S${pos + 1}", it.speechSeconds, it.personId, it.embedding) } }
        val sorted = newTurns.map { SpeakerTurn(it.startSeconds, it.endSeconds, position.getValue(it.speaker)) }
            .sortedWith(compareBy({ it.startSeconds }, { it.endSeconds }))
        return RecordingSpeakerData(modelId, ordered, sorted)
    }

    internal fun replace(index: Int, speaker: StoredSpeaker) =
        RecordingSpeakerData(modelId, speakers.mapIndexed { i, s -> if (i == index) speaker else s }, turns)

    override fun equals(other: Any?) =
        other is RecordingSpeakerData && other.modelId == modelId && other.speakers == speakers && other.turns == turns

    override fun hashCode() = speakers.hashCode()

    companion object {
        /** A freshly diarized recording: nobody confirmed yet, embeddings kept for suggestions. */
        fun of(diarization: RecordingDiarization, modelId: String) = RecordingSpeakerData(
            modelId,
            diarization.speakers.map { StoredSpeaker(it.key, it.speechSeconds, null, it.embedding) },
            diarization.turns,
        )
    }
}

/**
 * `sprecher.tsv`: a version line, `modell=<id>`, then tab-separated lines
 *
 * ```
 * s  <key>  <speech seconds>  <person id or empty>  <embedding: 8 hex digits per float (IEEE 754 bits), or empty>
 * t  <start seconds>  <end seconds>  <speaker index>
 * ```
 *
 * Hex keeps every float exact on all platforms. Malformed files are rejected, not repaired.
 */
object RecordingSpeakersCodec {
    private const val HEADER = "offscribe-sprecher 1"
    private const val MAX_DIMENSION = SpeakerDatabase.MAX_DIMENSION

    fun encode(data: RecordingSpeakerData): String = buildString {
        appendLine(HEADER)
        appendLine("modell=${data.modelId}")
        for (s in data.speakers) {
            append("s\t").append(s.key).append('\t').append(s.speechSeconds.toString()).append('\t')
            append(s.personId?.toString() ?: "").append('\t')
            s.embedding?.forEach { append((it.toRawBits().toLong() and 0xffffffffL).toString(16).padStart(8, '0')) }
            appendLine()
        }
        for (t in data.turns) {
            append("t\t").append(t.startSeconds.toString()).append('\t').append(t.endSeconds.toString()).append('\t')
            appendLine(t.speaker.toString())
        }
    }

    /** File for a freshly diarized recording (shortcut for Swift). */
    fun encode(diarization: RecordingDiarization, modelId: String): String = encode(RecordingSpeakerData.of(diarization, modelId))

    /** @throws IllegalArgumentException if [text] is not a valid speaker file. */
    @Throws(IllegalArgumentException::class)
    fun decode(text: String): RecordingSpeakerData {
        val lines = text.lines().filter { it.isNotEmpty() }
        require(lines.firstOrNull() == HEADER) { "Not a speaker file" }
        val modelLine = lines.getOrNull(1)
        require(modelLine != null && modelLine.startsWith("modell=")) { "Missing model" }
        val modelId = modelLine.removePrefix("modell=")
        require(modelId.isNotBlank() && '\t' !in modelId) { "Invalid model" }
        val speakers = mutableListOf<StoredSpeaker>()
        val turns = mutableListOf<SpeakerTurn>()
        for (line in lines.drop(2)) {
            val parts = line.split('\t')
            when (parts.first()) {
                "s" -> {
                    require(parts.size == 5) { "Malformed speaker line" }
                    require(turns.isEmpty()) { "Speaker after turns" }
                    val key = parts[1]
                    require(key.isNotEmpty() && key.length <= 50) { "Invalid speaker key" }
                    val seconds = requireNotNull(parts[2].toDoubleOrNull()) { "Invalid speech seconds" }
                    require(seconds >= 0 && seconds.isFinite()) { "Invalid speech seconds" }
                    val person = if (parts[3].isEmpty()) null else requireNotNull(parts[3].toLongOrNull()?.takeIf { it > 0 }) { "Invalid person" }
                    speakers += StoredSpeaker(key, seconds, person, hexFloats(parts[4]))
                }
                "t" -> {
                    require(parts.size == 4) { "Malformed turn line" }
                    val start = requireNotNull(parts[1].toDoubleOrNull()) { "Invalid start" }
                    val end = requireNotNull(parts[2].toDoubleOrNull()) { "Invalid end" }
                    require(start.isFinite() && end.isFinite() && end >= start) { "Invalid turn" }
                    turns += SpeakerTurn(start, end, requireNotNull(parts[3].toIntOrNull()) { "Invalid speaker index" })
                }
                else -> throw IllegalArgumentException("Unknown line")
            }
        }
        val dims = speakers.mapNotNull { it.embedding?.size }.toSet()
        require(dims.size <= 1) { "Embeddings differ in length" }
        return RecordingSpeakerData(modelId, speakers, turns)
    }

    private fun hexFloats(hex: String): FloatArray? {
        if (hex.isEmpty()) return null
        require(hex.length % 8 == 0 && hex.length / 8 <= MAX_DIMENSION) { "Invalid embedding" }
        val values = FloatArray(hex.length / 8) { i ->
            val bits = requireNotNull(hex.substring(i * 8, i * 8 + 8).toLongOrNull(16)) { "Invalid embedding" }
            Float.fromBits(bits.toInt())
        }
        require(values.all { it.isFinite() } && values.any { it != 0f }) { "Invalid embedding" }
        return values
    }
}

/** What the user sees for one speaker of a recording. */
class SpeakerRow(
    val index: Int,
    val key: String,
    val speechSeconds: Double,
    /** ID of the confirmed person (also when that person was deleted meanwhile). */
    val personId: Long?,
    /** Name of the confirmed person; null while undecided, or when that person was deleted. */
    val confirmedName: String?,
    /** Person the database proposes, only while undecided. */
    val suggestedPersonId: Long?,
    val suggestedName: String?,
    /** Line under the key, e.g. "Vorschlag: Anna (Ähnlichkeit 0,83, vorläufig)". */
    val status: String,
    /** True when confirming would add the voice to the person's voice print (the embedding is still there). */
    val canLearn: Boolean,
)

/**
 * A recording's speakers together with the speaker database: labels for the transcript, suggestions, and the
 * user's decisions. Pure logic; the platform loads both files, calls this and saves what comes back.
 */
class SpeakerReview @Throws(IllegalArgumentException::class) constructor(val data: RecordingSpeakerData, val db: SpeakerDatabase) {
    /** Embeddings are comparable with the database: same model and length. */
    private val comparable = data.modelId == db.embeddingModelId

    private fun usableEmbedding(s: StoredSpeaker): FloatArray? =
        s.embedding?.takeIf { comparable && it.size == db.dimension }

    /** Suggestion per speaker index; null for confirmed speakers and those without a usable embedding. */
    val suggestions: List<Suggestion?> = run {
        val confirmed = data.speakers.mapNotNull { it.personId }.toSet()
        val open = data.speakers.filter { it.personId == null }
            .mapNotNull { s -> usableEmbedding(s)?.let { VoiceCluster(s.key, it, s.speechSeconds) } }
        val byKey = db.suggest(open, confirmed).associateBy { it.clusterKey }
        data.speakers.map { byKey[it.key] }
    }

    private fun personName(id: Long?): String? = id?.let { db.speaker(it)?.name }

    /**
     * Shown label: the confirmed name, "S1 (Anna?)" for a suggestion, else the key. A confident suggestion of the
     * user's own voice (E-028) shows the name alone: the user recorded it on purpose and wants to be recognized
     * without confirming each recording. It is still only a suggestion (not saved, not learned, not exported).
     */
    fun label(index: Int): String {
        val s = data.speakers[index]
        personName(s.personId)?.let { return it }
        val known = suggestions[index] as? Suggestion.Known
        val name = known?.let { personName(it.speakerId) }
        if (name != null && isOwnRecognized(known)) return name
        return if (name != null) "${s.key} ($name?)" else s.key
    }

    private fun isOwnRecognized(known: Suggestion.Known): Boolean =
        known.speakerId == db.ownSpeakerId && known.strength == MatchStrength.CONFIDENT

    val labels: List<String> get() = data.speakers.indices.map { label(it) }

    fun rows(): List<SpeakerRow> = data.speakers.mapIndexed { i, s ->
        val confirmed = personName(s.personId)
        val suggestion = suggestions[i]
        val known = suggestion as? Suggestion.Known
        val status = when {
            confirmed != null -> "bestätigt"
            s.personId != null -> "Person gelöscht"
            known != null && isOwnRecognized(known) -> "an deiner Stimme erkannt (Ähnlichkeit ${decimal(known.similarity)})"
            known != null -> {
                val tentative = if (known.strength == MatchStrength.TENTATIVE) ", vorläufig" else ""
                "Vorschlag: ${personName(known.speakerId)} (Ähnlichkeit ${decimal(known.similarity)}$tentative)"
            }
            suggestion is Suggestion.TooShort -> "zu wenig Sprache für einen Vorschlag"
            !s.hasEmbedding -> "unbekannt"
            !comparable -> "unbekannt (anderes Sprechermodell)"
            else -> "unbekannt"
        }
        SpeakerRow(
            index = i,
            key = s.key,
            speechSeconds = s.speechSeconds,
            personId = s.personId,
            confirmedName = confirmed,
            suggestedPersonId = known?.speakerId,
            suggestedName = known?.let { personName(it.speakerId) },
            status = status,
            canLearn = usableEmbedding(s) != null,
        )
    }

    /** Readable transcript with a label per piece, e.g. "[0:05] Anna: Hallo." */
    fun format(segments: List<TranscriptSegment>): String {
        val labels = labels
        return SpeakerAttribution.format(segments, data.turns) { labels[it] }
    }

    /** Label per transcript piece (null where nobody speaks), for screens that lay out pieces themselves. */
    fun pieceLabels(segments: List<TranscriptSegment>): List<String?> {
        val labels = labels
        return segments.map { s -> data.speakerOf(s.startSeconds, s.endSeconds)?.let { labels[it] } }
    }

    /**
     * Label per piece for export (E-018): only confirmed names, otherwise the neutral key ("S1"); suggestions are
     * guesses and do not leave the app.
     */
    fun exportLabels(segments: List<TranscriptSegment>): List<String?> {
        val names = data.speakers.map { personName(it.personId) ?: it.key }
        return segments.map { s -> data.speakerOf(s.startSeconds, s.endSeconds)?.let { names[it] } }
    }

    private fun decimal(v: Double): String {
        val hundredths = kotlin.math.round(v * 100).toLong()
        return "${hundredths / 100},${(hundredths % 100).toString().padStart(2, '0')}"
    }
}

/** The result of a decision: the recording's new speaker data, and what happened to the voice print. */
class AssignResult(val data: RecordingSpeakerData, val confirm: ConfirmResult?, val personId: Long) {
    /** Short German note for the user, or null when nothing needs saying. */
    val note: String?
        get() = when (confirm) {
            ConfirmResult.VOICE_PRINT_UPDATED -> "Stimmabdruck ergänzt"
            ConfirmResult.NO_CONSENT_NOTHING_STORED -> "Ohne Einwilligung: nur der Name wird verwendet, kein Stimmabdruck gespeichert"
            ConfirmResult.TOO_SHORT_NOTHING_STORED -> "Zu wenig Sprache: Stimmabdruck nicht geändert"
            null -> null
        }
}

/**
 * The user's decisions about a recording's speakers (E-015). Each changes [SpeakerDatabase] in place and returns the
 * new [RecordingSpeakerData]; the platform saves both. The cluster's embedding leaves the recording with the first
 * decision (see [StoredSpeaker]).
 */
object SpeakerAssignment {
    /**
     * Speaker [index] of the recording is person [personId] (accepting a suggestion or correcting it). If another
     * speaker of the recording was this person, that one becomes undecided: a person is one speaker per recording.
     */
    @Throws(IllegalArgumentException::class, NoSuchElementException::class)
    fun assign(data: RecordingSpeakerData, index: Int, personId: Long, db: SpeakerDatabase, nowMillis: Long): AssignResult {
        require(index in data.speakers.indices) { "No speaker $index" }
        if (db.speaker(personId) == null) throw NoSuchElementException("No speaker with ID $personId")
        val speaker = data.speakers[index]
        val embedding = speaker.embedding?.takeIf { data.modelId == db.embeddingModelId && it.size == db.dimension }
        val result = embedding?.let { db.confirm(VoiceCluster(speaker.key, it, speaker.speechSeconds), personId, nowMillis) }
        var next = data
        val previous = data.speakers.indexOfFirst { it.personId == personId }
        if (previous >= 0 && previous != index) next = next.replace(previous, next.speakers[previous].with(personId = null))
        next = next.replace(index, speaker.with(personId = personId, keepEmbedding = false))
        return AssignResult(next, result, personId)
    }

    /** Speaker [index] is a new person [name], with [consent] if the person agreed to a voice print. */
    @Throws(IllegalArgumentException::class, NoSuchElementException::class)
    fun assignNew(data: RecordingSpeakerData, index: Int, name: String, consent: Consent?, db: SpeakerDatabase, nowMillis: Long): AssignResult {
        require(index in data.speakers.indices) { "No speaker $index" }
        val person = db.addSpeaker(name, consent, nowMillis)
        return assign(data, index, person.id, db, nowMillis)
    }

    /** Takes back the decision: the speaker shows as "S1" again. A learned voice print stays (reset it if wrong). */
    @Throws(IllegalArgumentException::class)
    fun unassign(data: RecordingSpeakerData, index: Int): RecordingSpeakerData {
        require(index in data.speakers.indices) { "No speaker $index" }
        return data.replace(index, data.speakers[index].with(personId = null))
    }
}

/** Texts for a person in the speaker list. */
object PersonTexts {
    fun consent(p: SpeakerProfile, formatDate: (Long) -> String): String =
        p.consent?.let { c -> "Einwilligung vom ${formatDate(c.givenAtMillis)}" + (if (c.note.isNotBlank()) ": ${c.note}" else "") }
            ?: "Keine Einwilligung: kein Stimmabdruck, wird nicht wiedererkannt"

    fun voicePrint(p: SpeakerProfile): String {
        val print = p.voicePrint
        return when {
            print == null && p.consent != null -> "Noch kein Stimmabdruck (entsteht beim nächsten Bestätigen)"
            print == null -> "Kein Stimmabdruck"
            print.count == 1 -> "Stimmabdruck aus 1 Aufnahme"
            else -> "Stimmabdruck aus ${print.count} Aufnahmen"
        }
    }
}

/** Plain text with labels; [TranscriptFormat.withTimestamps] when there are no speakers. */
object SpeakerTranscript {
    fun text(segments: List<TranscriptSegment>, review: SpeakerReview?): String =
        review?.format(segments) ?: TranscriptFormat.withTimestamps(segments)
}
