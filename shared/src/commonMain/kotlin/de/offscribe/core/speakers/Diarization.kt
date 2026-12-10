package de.offscribe.core.speakers

import de.offscribe.core.asr.TranscriptFormat
import de.offscribe.core.asr.TranscriptSegment

/**
 * Settings for finding the speakers of a recording with sherpa-onnx: the segmentation of pyannote community-1
 * (E-026) finds who speaks when, CAM++ turns speech into embeddings, FastClustering groups them. Values from
 * bench/offbench/diarize.py (docs/benchmark.md, "Sprechertrennung"), E-013.
 */
object DiarizationSettings {
    const val SAMPLE_RATE = 16_000

    /** Embedding model of the speaker database (E-011): voice prints of other models cannot be compared. */
    const val EMBEDDING_MODEL_ID = "3dspeaker-campplus-zh_en-advanced"

    /**
     * Embedding length of that model (sherpa-onnx reports 192, see the apps' `SpeakerDiarizer`). Only used to create
     * an empty speaker database before any embedding was seen; the apps compare it with the extractor's value.
     */
    const val EMBEDDING_DIMENSION = 192

    /**
     * sherpa-onnx FastClustering threshold (larger → fewer clusters). 0.8 with segmentation-3.0 (E-013); with the
     * segmentation of community-1 (E-026) 0.75: synthetic clean / room / CallHome DER 3.1 / 8.3 / 8.9 % with
     * [RecordingSpeakers.result]'s joining (0.7: 4.7 / 8.3 / 9.0 %, 0.8: 2.3 / 7.6 / 15.5 %), docs/benchmark.md.
     */
    const val CLUSTER_THRESHOLD = 0.75f

    /**
     * Speakers with less speech than this join the most similar larger speaker ([RecordingSpeakers.result]), like
     * pyannote's minimum cluster size (E-026). Benchmark: surplus speakers in the synthetic room 19 → 2, no harm on
     * CallHome; 20 s starts to swallow real speakers. Someone who says less than 10 s in total ends up with the most
     * similar voice and cannot be split off in the app. Unconfirmed for real meetings.
     */
    const val MIN_SPEAKER_SECONDS = 10.0
    const val MIN_DURATION_ON = 0.3f
    const val MIN_DURATION_OFF = 0.5f

    /** Turns shorter than this are not embedded for the cluster's embedding (benchmark: `if e - s < 0.5: continue`). */
    const val MIN_EMBEDDING_SECONDS = 0.5

    /**
     * sherpa-onnx diarizes an array in one go, so long recordings are cut into pieces of this length and their
     * clusters merged afterwards ([RecordingSpeakers]). 10 min = 38 MB of 16-kHz floats. Most meetings of the
     * benchmark's length (3–5 min) stay in one piece, exactly like the benchmark.
     */
    const val CHUNK_SECONDS = 600
}

/** One stretch of speech: [speaker] numbers speakers within one chunk (sherpa-onnx) or the recording. */
class SpeakerTurn(val startSeconds: Double, val endSeconds: Double, val speaker: Int) {
    val seconds: Double get() = endSeconds - startSeconds

    override fun equals(other: Any?) =
        other is SpeakerTurn && other.startSeconds == startSeconds && other.endSeconds == endSeconds && other.speaker == speaker

    override fun hashCode() = (startSeconds.hashCode() * 31 + endSeconds.hashCode()) * 31 + speaker

    override fun toString() = "SpeakerTurn($startSeconds–$endSeconds, $speaker)"
}

/**
 * A cluster's embedding from the embeddings of its turns, like the benchmark's pipeline mode
 * (`bench/offbench/diarize.py`): every turn of at least [DiarizationSettings.MIN_EMBEDDING_SECONDS] is embedded,
 * the unit-length embeddings are averaged weighted by the turn's length.
 */
class ClusterEmbedding {
    private var sum: FloatArray? = null
    private var weight = 0.0

    fun add(embedding: FloatArray, seconds: Double) {
        require(seconds > 0 && seconds.isFinite()) { "Turn length must be positive" }
        val unit = normalized(embedding)
        val s = sum ?: FloatArray(unit.size).also { sum = it }
        require(s.size == unit.size) { "Embedding has ${unit.size} values, expected ${s.size}" }
        for (i in s.indices) s[i] += (unit[i] * seconds).toFloat()
        weight += seconds
    }

    /** Adds everything [other] collected, as if its turns had been added here. */
    fun addAll(other: ClusterEmbedding) {
        val o = other.sum ?: return
        val s = sum ?: FloatArray(o.size).also { sum = it }
        require(s.size == o.size) { "Embedding has ${o.size} values, expected ${s.size}" }
        for (i in s.indices) s[i] += o[i]
        weight += other.weight
    }

    /** Weighted mean, or null if nothing was added. */
    fun result(): FloatArray? {
        val s = sum ?: return null
        return FloatArray(s.size) { (s[it] / weight).toFloat() }
    }
}

/** What diarization found in one chunk: turns with chunk-local speaker numbers, and an embedding per speaker. */
class ChunkSpeakers(
    /** Start of the chunk in the recording. Turn times are relative to it. */
    val offsetSeconds: Double,
    val turns: List<SpeakerTurn>,
    /** Cluster embedding per local speaker (see [ClusterEmbedding]); missing if none of its turns was long enough. */
    val embeddings: Map<Int, FloatArray>,
) {
    companion object {
        /**
         * Builds a chunk's result from the diarization's turns: [embed] is called for every turn of at least
         * [DiarizationSettings.MIN_EMBEDDING_SECONDS] (times relative to the chunk) and returns its embedding.
         * An embedding that cannot be used (null, empty, zero, not finite, or of another length) is skipped.
         */
        @Throws(IllegalArgumentException::class)
        fun compute(offsetSeconds: Double, turns: List<SpeakerTurn>, embed: (SpeakerTurn) -> FloatArray?): ChunkSpeakers {
            val clusters = mutableMapOf<Int, ClusterEmbedding>()
            var dimension = -1
            for (t in turns) {
                if (t.seconds < DiarizationSettings.MIN_EMBEDDING_SECONDS) continue
                val e = embed(t) ?: continue
                if (!usable(e) || (dimension >= 0 && e.size != dimension)) continue
                dimension = e.size
                clusters.getOrPut(t.speaker) { ClusterEmbedding() }.add(e, t.seconds)
            }
            return ChunkSpeakers(offsetSeconds, turns, clusters.mapValues { it.value.result()!! })
        }

        private fun usable(e: FloatArray): Boolean {
            if (e.isEmpty()) return false
            var squares = 0.0
            for (v in e) {
                if (!v.isFinite()) return false
                squares += v.toDouble() * v
            }
            return squares > 0.0
        }
    }
}

/** The speakers of a whole recording. */
class RecordingDiarization(
    /** In the recording's time, sorted by start; [SpeakerTurn.speaker] is an index into [speakers]. */
    val turns: List<SpeakerTurn>,
    val speakers: List<RecordingSpeaker>,
) {
    /** Clusters for [SpeakerDatabase.suggest]: every speaker with an embedding. */
    val voiceClusters: List<VoiceCluster>
        get() = speakers.mapNotNull { s -> s.embedding?.let { VoiceCluster(s.key, it, s.speechSeconds) } }
}

class RecordingSpeaker(
    /** "S1", "S2", … in order of first appearance; the cluster key for [SpeakerDatabase]. */
    val key: String,
    val speechSeconds: Double,
    /** Null when the speaker has no turn long enough to embed; such a speaker cannot be recognized. */
    val embedding: FloatArray?,
)

/**
 * Collects the speakers of a recording that is diarized chunk by chunk ([DiarizationSettings.CHUNK_SECONDS]).
 *
 * Within a chunk, sherpa-onnx's clustering decides first; [result] then joins speakers with very similar
 * embeddings (same rule as across chunks). Across chunks, a chunk's speaker joins an earlier speaker of the
 * recording when the cosine of their embeddings reaches [RecognitionPolicy.threshold] for the shorter of the two,
 * the same rule as recognizing a speaker from an earlier recording (E-011). Two speakers of one chunk never join
 * the same speaker (the diarization separated them), assigned greedily by similarity like [SpeakerDatabase.suggest].
 * The merge is not in the benchmark: **unconfirmed**, to be checked with long real recordings.
 *
 * Pure logic; the platform runs sherpa-onnx and feeds [add] in order.
 */
class RecordingSpeakers {
    private class Global(var embedding: ClusterEmbedding?, var speech: Double, var firstStart: Double)

    private val globals = mutableListOf<Global>()
    private val turns = mutableListOf<SpeakerTurn>()

    @Throws(IllegalArgumentException::class)
    fun add(chunk: ChunkSpeakers) {
        val local = chunk.turns.groupBy { it.speaker }
        val speech = local.mapValues { (_, t) -> t.sumOf { it.seconds } }
        val mapping = assign(local.keys, speech, chunk.embeddings)
        for ((speaker, ts) in local) {
            val index = mapping.getValue(speaker)
            val g = globals[index]
            val s = speech.getValue(speaker)
            chunk.embeddings[speaker]?.let { e ->
                (g.embedding ?: ClusterEmbedding().also { g.embedding = it }).add(e, s)
            }
            g.speech += s
            g.firstStart = minOf(g.firstStart, chunk.offsetSeconds + ts.minOf { it.startSeconds })
            for (t in ts) turns += SpeakerTurn(chunk.offsetSeconds + t.startSeconds, chunk.offsetSeconds + t.endSeconds, index)
        }
    }

    private fun assign(speakers: Set<Int>, speech: Map<Int, Double>, embeddings: Map<Int, FloatArray>): Map<Int, Int> {
        class Candidate(val local: Int, val global: Int, val similarity: Double)
        val candidates = mutableListOf<Candidate>()
        for (local in speakers) {
            val e = embeddings[local] ?: continue
            for ((gi, g) in globals.withIndex()) {
                val ge = g.embedding?.result() ?: continue
                val threshold = RecognitionPolicy.threshold(minOf(speech.getValue(local), g.speech)) ?: continue
                val sim = cosineSimilarity(e, ge)
                if (sim >= threshold) candidates += Candidate(local, gi, sim)
            }
        }
        val mapping = mutableMapOf<Int, Int>()
        val taken = mutableSetOf<Int>()
        for (c in candidates.sortedByDescending { it.similarity }) {
            if (c.local in mapping || c.global in taken) continue
            mapping[c.local] = c.global
            taken += c.global
        }
        for (local in speakers.sorted()) {
            if (local !in mapping) {
                mapping[local] = globals.size
                globals += Global(null, 0.0, Double.MAX_VALUE)
            }
        }
        return mapping
    }

    /**
     * Like pyannote's minimum cluster size: a speaker with less than [DiarizationSettings.MIN_SPEAKER_SECONDS] of speech
     * joins the most similar larger speaker (cosine, no threshold), or the one nearest in time if it has no embedding
     * or no larger speaker has one. Nothing happens when no speaker is that large. All targets are chosen before any
     * speaker is joined, so the order does not matter (as in bench `absorb_small`). The larger speaker keeps its own
     * embedding: a voiceprint never takes in speech of a possibly different person (as `RecordingSpeakerData.merged`).
     */
    private fun absorbSmall(groups: MutableMap<Int, Global>, target: MutableMap<Int, Int>) {
        val large = groups.filterValues { it.speech >= DiarizationSettings.MIN_SPEAKER_SECONDS }.keys
        if (large.isEmpty()) return
        val into = groups.keys.filter { it !in large }.associateWith { k ->
            groups.getValue(k).embedding?.result()?.let { mine ->
                large.mapNotNull { l ->
                    groups.getValue(l).embedding?.result()?.takeIf { it.size == mine.size }?.let { l to cosineSimilarity(mine, it) }
                }.maxByOrNull { it.second }?.first
            } ?: nearestInTime(k, large, target)
        }
        for ((k, l) in into) {
            val g = groups.remove(k)!!
            val gl = groups.getValue(l)
            gl.speech += g.speech
            gl.firstStart = minOf(gl.firstStart, g.firstStart)
        }
        for ((t, v) in target) into[v]?.let { target[t] = it }
    }

    private fun nearestInTime(group: Int, candidates: Set<Int>, target: Map<Int, Int>): Int {
        val mine = turns.filter { target.getValue(it.speaker) == group }
        return candidates.minBy { c ->
            turns.filter { target.getValue(it.speaker) == c }.minOfOrNull { t ->
                mine.minOfOrNull { m -> maxOf(t.startSeconds - m.endSeconds, m.startSeconds - t.endSeconds, 0.0) } ?: Double.MAX_VALUE
            } ?: Double.MAX_VALUE
        }
    }

    /**
     * All speakers so far, numbered by first appearance. Before that, two speakers are joined when their embeddings
     * reach [RecognitionPolicy.threshold] for the shorter of the two, most similar pair first; the joined embedding is
     * the speech-weighted mean. That is the rule across chunks, now also within one: FastClustering splits one voice
     * into several speakers in a reverberant room (iPhone, 2026-12-09: 7 instead of 4 people). Benchmark
     * (`bench/offbench/diarize_room.py`, docs/benchmark.md "Zu viele Sprecher im Raum"): synthetic room DER 16.0 →
     * 15.1 %, 12 → 9 surplus speakers, clean meetings and CallHome not worse. A fixed threshold of 0.6 helped more in
     * the synthetic room but joined real people in 6 of 8 phone calls. Speakers without an embedding stay apart here.
     *
     * Then speakers with less than [DiarizationSettings.MIN_SPEAKER_SECONDS] of speech join the most similar larger
     * one, without an embedding the nearest in time (E-026, like pyannote's minimum cluster size). With the
     * community-1 segmentation this brought the room to 8.3 % and CallHome from 19.4 to 8.9 % (docs/benchmark.md
     * "Sprechertrennung: community-1"). Trade-off: a person who says less than 10 s in total becomes part of another
     * speaker.
     */
    fun result(): RecordingDiarization {
        val used = turns.map { it.speaker }.toSet()
        // Joined copies, so that more chunks can still be added afterwards.
        val groups = globals.indices.filter { it in used }.associateWith { i ->
            val g = globals[i]
            Global(g.embedding?.let { e -> ClusterEmbedding().also { it.addAll(e) } }, g.speech, g.firstStart)
        }.toMutableMap()
        val target = groups.keys.associateWith { it }.toMutableMap()
        while (true) {
            var best: Pair<Int, Int>? = null
            var bestSimilarity = Double.NEGATIVE_INFINITY
            val keys = groups.keys.sorted()
            for ((n, a) in keys.withIndex()) {
                val ga = groups.getValue(a)
                val ea = ga.embedding?.result() ?: continue
                for (b in keys.subList(n + 1, keys.size)) {
                    val gb = groups.getValue(b)
                    val eb = gb.embedding?.result() ?: continue
                    if (eb.size != ea.size) continue
                    val threshold = RecognitionPolicy.threshold(minOf(ga.speech, gb.speech)) ?: continue
                    val sim = cosineSimilarity(ea, eb)
                    if (sim >= threshold && sim > bestSimilarity) {
                        bestSimilarity = sim
                        best = a to b
                    }
                }
            }
            val (a, b) = best ?: break
            val ga = groups.getValue(a)
            val gb = groups.remove(b)!!
            ga.embedding!!.addAll(gb.embedding!!)
            ga.speech += gb.speech // overlapping turns of both count twice, as across chunks
            ga.firstStart = minOf(ga.firstStart, gb.firstStart)
            for ((k, v) in target) if (v == b) target[k] = a
        }
        absorbSmall(groups, target)
        val order = groups.keys.sortedBy { groups.getValue(it).firstStart }
        val renumber = order.withIndex().associate { (newIndex, old) -> old to newIndex }
        val speakers = order.mapIndexed { i, old ->
            val g = groups.getValue(old)
            RecordingSpeaker("S${i + 1}", g.speech, g.embedding?.result())
        }
        val sorted = turns.map { SpeakerTurn(it.startSeconds, it.endSeconds, renumber.getValue(target.getValue(it.speaker))) }
            .sortedWith(compareBy({ it.startSeconds }, { it.endSeconds }))
        return RecordingDiarization(sorted, speakers)
    }
}

/** Which speaker says a transcript piece: the one with the most overlap in time, or null if no turn overlaps. */
object SpeakerAttribution {
    fun speakerOf(segment: TranscriptSegment, turns: List<SpeakerTurn>): Int? = speakerOf(segment.startSeconds, segment.endSeconds, turns)

    fun speakerOf(startSeconds: Double, endSeconds: Double, turns: List<SpeakerTurn>): Int? {
        val overlap = mutableMapOf<Int, Double>()
        for (t in turns) {
            val o = minOf(endSeconds, t.endSeconds) - maxOf(startSeconds, t.startSeconds)
            if (o > 0) overlap[t.speaker] = (overlap[t.speaker] ?: 0.0) + o
        }
        return overlap.maxByOrNull { it.value }?.key
    }

    /**
     * Plain text with start time and speaker label per piece, e.g. "[0:05] S1: Hallo." [label] maps a speaker index
     * to its shown name (cluster key or a confirmed name).
     */
    fun format(segments: List<TranscriptSegment>, turns: List<SpeakerTurn>, label: (Int) -> String): String =
        segments.filter { it.text.isNotBlank() }.joinToString("\n") { s ->
            val speaker = speakerOf(s, turns)
            val prefix = if (speaker != null) "${label(speaker)}: " else ""
            "[${TranscriptFormat.timestamp(s.startSeconds)}] $prefix${s.text}"
        }
}

/** Texts for showing a recording's speakers before the user has confirmed anything. */
object SpeakerLabels {
    /**
     * Label per speaker of [diarization]: the cluster key, plus a suggested name with "?" (not yet confirmed); a
     * confident match of the user's own voice shows the name alone, as in [SpeakerReview.label] (E-028).
     */
    fun of(diarization: RecordingDiarization, suggestions: List<Suggestion>, db: SpeakerDatabase): List<String> {
        val byKey = suggestions.associateBy { it.clusterKey }
        return diarization.speakers.map { s ->
            val known = byKey[s.key] as? Suggestion.Known
            val name = known?.let { db.speaker(it.speakerId)?.name }
            when {
                name == null -> s.key
                OwnVoice.isRecognized(known, db) -> name
                else -> "${s.key} ($name?)"
            }
        }
    }

    /** One line per speaker, e.g. "S1: 42 s Sprache, Vorschlag Anna (Ähnlichkeit 0,83, vorläufig)". */
    fun describe(diarization: RecordingDiarization, suggestions: List<Suggestion>, db: SpeakerDatabase): String {
        val byKey = suggestions.associateBy { it.clusterKey }
        return diarization.speakers.joinToString("\n") { s ->
            val what = when (val sug = byKey[s.key]) {
                is Suggestion.Known -> {
                    val name = db.speaker(sug.speakerId)?.name ?: "?"
                    val tentative = if (sug.strength == MatchStrength.TENTATIVE) ", vorläufig" else ""
                    "Vorschlag $name (Ähnlichkeit ${decimal(sug.similarity)}$tentative)"
                }
                is Suggestion.Unknown -> "unbekannt" + (sug.bestSimilarity?.let { " (beste Ähnlichkeit ${decimal(it)})" } ?: "")
                is Suggestion.TooShort, null -> "zu wenig Sprache für einen Vorschlag"
            }
            "${s.key}: ${s.speechSeconds.toLong()} s Sprache, $what"
        }
    }

    private fun decimal(v: Double): String {
        val hundredths = kotlin.math.round(v * 100).toLong()
        val sign = if (hundredths < 0) "-" else ""
        val a = kotlin.math.abs(hundredths)
        return "$sign${a / 100},${(a % 100).toString().padStart(2, '0')}"
    }
}
