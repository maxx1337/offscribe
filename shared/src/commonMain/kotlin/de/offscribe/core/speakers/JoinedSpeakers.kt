package de.offscribe.core.speakers

/**
 * Speakers of recordings that are joined into one (E-033) and split again. Pure logic, see
 * [de.offscribe.core.recording.RecordingMerge].
 */
object JoinedSpeakers {
    /** One recording's speakers and where it starts in the joined recording. */
    class Part(val data: RecordingSpeakerData?, val offsetSeconds: Double)

    private class Joined(
        var speech: Double,
        var personId: Long?,
        var embedding: ClusterEmbedding?,
        /** The embedding is gone (decided, dropped or never there) for part of the speech: no embedding at all then. */
        var lostEmbedding: Boolean,
        val parts: MutableSet<Int>,
    )

    /**
     * The speakers of the joined recording, or null when no part has speakers.
     *
     * - Turns move by the part's offset.
     * - The same confirmed person in several parts becomes one speaker.
     * - Undecided speakers of different parts become one when their embeddings reach [RecognitionPolicy.threshold]
     *   for the shorter of the two, most similar pair first (the rule for joining speakers across the 10-min chunks
     *   of one recording, E-013). Two speakers of the same part are never joined: the diarization separated them.
     *   The joined embedding is the speech-weighted mean.
     * - Embeddings of another embedding model than the most common one are dropped (not comparable).
     * - Keys are renumbered "S1", "S2", … by first appearance.
     *
     * The parts keep their own files unchanged: an undecided embedding then exists twice, in the part and in the
     * joined recording. [splitBack] makes sure that a voice learned in the joined recording is not learned again in
     * a part.
     */
    fun join(parts: List<Part>): RecordingSpeakerData? {
        val present = parts.mapNotNull { it.data }
        if (present.isEmpty()) return null
        val modelId = present.groupingBy { it.modelId }.eachCount().entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key }).first().key
        val dimension = present.filter { it.modelId == modelId }.flatMap { d -> d.speakers.mapNotNull { it.embedding?.size } }
            .groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
        val joined = mutableListOf<Joined>()
        val turns = mutableListOf<SpeakerTurn>()
        for ((p, part) in parts.withIndex()) {
            val data = part.data ?: continue
            val index = data.speakers.map { s ->
                val existing = s.personId?.let { person -> joined.indexOfFirst { it.personId == person } }?.takeIf { it >= 0 }
                if (existing != null) {
                    joined[existing].speech += s.speechSeconds
                    joined[existing].parts += p
                    existing
                } else {
                    val e = s.embedding?.takeIf { data.modelId == modelId && it.size == dimension }
                    val cluster = if (e != null && s.speechSeconds > 0) ClusterEmbedding().apply { add(e, s.speechSeconds) } else null
                    joined += Joined(s.speechSeconds, s.personId, cluster, cluster == null && s.speechSeconds > 0, mutableSetOf(p))
                    joined.size - 1
                }
            }
            for (t in data.turns) {
                turns += SpeakerTurn(t.startSeconds + part.offsetSeconds, t.endSeconds + part.offsetSeconds, index[t.speaker])
            }
        }
        val alive = joined.indices.toMutableSet()
        val target = joined.indices.associateWith { it }.toMutableMap()
        while (true) {
            var best: Pair<Int, Int>? = null
            var bestSimilarity = Double.NEGATIVE_INFINITY
            val keys = alive.sorted()
            for ((n, a) in keys.withIndex()) {
                val ja = joined[a]
                if (ja.personId != null || ja.lostEmbedding) continue
                val ea = ja.embedding?.result() ?: continue
                for (b in keys.subList(n + 1, keys.size)) {
                    val jb = joined[b]
                    if (jb.personId != null || jb.lostEmbedding || ja.parts.any { it in jb.parts }) continue
                    val eb = jb.embedding?.result() ?: continue
                    val threshold = RecognitionPolicy.threshold(minOf(ja.speech, jb.speech)) ?: continue
                    val sim = cosineSimilarity(ea, eb)
                    if (sim >= threshold && sim > bestSimilarity) {
                        bestSimilarity = sim
                        best = a to b
                    }
                }
            }
            val (a, b) = best ?: break
            val ja = joined[a]
            val jb = joined[b]
            ja.embedding!!.addAll(jb.embedding!!)
            ja.speech += jb.speech
            ja.parts += jb.parts
            alive -= b
            for ((k, v) in target) if (v == b) target[k] = a
        }
        val first = alive.associateWith { s -> turns.filter { target.getValue(it.speaker) == s }.minOfOrNull { it.startSeconds } ?: Double.MAX_VALUE }
        val order = alive.sortedWith(compareBy({ first.getValue(it) }, { it }))
        val position = order.withIndex().associate { (pos, old) -> old to pos }
        val speakers = order.mapIndexed { pos, old ->
            val j = joined[old]
            val embedding = if (j.personId == null && !j.lostEmbedding) j.embedding?.result() else null
            StoredSpeaker("S${pos + 1}", j.speech, j.personId, embedding)
        }
        val sorted = turns.map { SpeakerTurn(it.startSeconds, it.endSeconds, position.getValue(target.getValue(it.speaker))) }
            .sortedWith(compareBy({ it.startSeconds }, { it.endSeconds }))
        return RecordingSpeakerData(modelId, speakers, sorted)
    }

    /**
     * The part's speakers after splitting the joined recording [joined] again, with the decisions made there: the
     * part's own speakers when it has them ([own]), otherwise the joined recording's speakers within the part.
     *
     * With own speakers, each is matched to the joined speaker it overlaps most within the part. It takes over that
     * speaker's person (the newer decision, also "no person" after removing an assignment). Its embedding stays only
     * while the joined speaker is still undecided and has its embedding; otherwise the voice was learned or dropped
     * there and must not be learned again (E-015). Own speakers that the user joined in the joined recording
     * ("dieselbe Stimme") are joined here too.
     *
     * Without own speakers (the part had no transcript and the joined recording was transcribed as a whole), the
     * slice of the joined speakers is used. An embedding then stays only in the one part where that speaker speaks
     * most ([keepEmbedding] says per joined speaker index whether this part is that part), so it cannot be learned
     * twice from two parts.
     *
     * [startSeconds] and [endSeconds]: the part's place in the joined recording. Returns null when there is nothing
     * to store (no speakers in this part).
     */
    fun splitBack(
        joined: RecordingSpeakerData,
        startSeconds: Double,
        endSeconds: Double,
        own: RecordingSpeakerData?,
        keepEmbedding: (Int) -> Boolean,
    ): RecordingSpeakerData? {
        val window = joined.turns.mapNotNull { t ->
            val s = maxOf(t.startSeconds, startSeconds)
            val e = minOf(t.endSeconds, endSeconds)
            if (e > s) SpeakerTurn(s - startSeconds, e - startSeconds, t.speaker) else null
        }
        if (own == null) return slice(joined, window, keepEmbedding)
        // Own speaker -> joined speaker with the most overlap.
        val match = own.speakers.indices.associateWith { o ->
            val mine = own.turns.filter { it.speaker == o }
            joined.speakers.indices.map { j ->
                j to mine.sumOf { a ->
                    window.filter { it.speaker == j }.sumOf { b ->
                        (minOf(a.endSeconds, b.endSeconds) - maxOf(a.startSeconds, b.startSeconds)).coerceAtLeast(0.0)
                    }
                }
            }.filter { it.second > 0 }.maxByOrNull { it.second }?.first
        }
        // Own speakers that map to the same joined speaker become one; unmatched ones stay on their own.
        class Group(val members: List<Int>, val joinedIndex: Int?)
        val groups = mutableListOf<Group>()
        for (o in own.speakers.indices) {
            val j = match[o]
            if (j != null && groups.any { it.joinedIndex == j }) continue
            groups += if (j == null) Group(listOf(o), null) else Group(own.speakers.indices.filter { match[it] == j }, j)
        }
        val assigned = groups.mapNotNull { g -> g.joinedIndex?.let { joined.speakers[it].personId } }.toSet()
        val built = groups.map { g ->
            val members = g.members.map { own.speakers[it] }
            val speech = members.sumOf { it.speechSeconds }
            val j = g.joinedIndex
            if (j == null) {
                // Not in the joined recording's turns: keep, unless its person now belongs to a matched speaker.
                val s = members.single()
                if (s.personId != null && s.personId in assigned) StoredSpeaker(s.key, speech, null, null) else s
            } else {
                val js = joined.speakers[j]
                // Still undecided in the joined recording, with its embedding: the part's embeddings stay (averaged
                // like a cluster when the user said there that several were one voice).
                val keep = js.personId == null && js.hasEmbedding && members.all { it.hasEmbedding && it.speechSeconds > 0 } &&
                    members.map { it.embedding!!.size }.toSet().size == 1
                val embedding = if (!keep) null else if (members.size == 1) members[0].embedding else
                    ClusterEmbedding().apply { members.forEach { add(it.embedding!!, it.speechSeconds) } }.result()
                StoredSpeaker(members[0].key, speech, js.personId, embedding)
            }
        }
        val groupOf = own.speakers.indices.associateWith { o -> groups.indexOfFirst { o in it.members } }
        return renumbered(own.modelId, built, own.turns.map { SpeakerTurn(it.startSeconds, it.endSeconds, groupOf.getValue(it.speaker)) })
    }

    /** Keys "S1", "S2", … by first appearance; speakers without turns keep their order at the end. */
    private fun renumbered(modelId: String, list: List<StoredSpeaker>, turns: List<SpeakerTurn>): RecordingSpeakerData {
        val first = list.indices.associateWith { i -> turns.filter { it.speaker == i }.minOfOrNull { it.startSeconds } ?: Double.MAX_VALUE }
        val order = list.indices.sortedWith(compareBy({ first.getValue(it) }, { it }))
        val position = order.withIndex().associate { (pos, old) -> old to pos }
        val speakers = order.mapIndexed { pos, old -> list[old].let { StoredSpeaker("S${pos + 1}", it.speechSeconds, it.personId, it.embedding) } }
        val sorted = turns.map { SpeakerTurn(it.startSeconds, it.endSeconds, position.getValue(it.speaker)) }
            .sortedWith(compareBy({ it.startSeconds }, { it.endSeconds }))
        return RecordingSpeakerData(modelId, speakers, sorted)
    }

    private fun slice(joined: RecordingSpeakerData, window: List<SpeakerTurn>, keepEmbedding: (Int) -> Boolean): RecordingSpeakerData? {
        val used = window.map { it.speaker }.distinct().sortedBy { j -> window.filter { it.speaker == j }.minOf { it.startSeconds } }
        if (used.isEmpty()) return null
        val position = used.withIndex().associate { (pos, j) -> j to pos }
        val speakers = used.mapIndexed { pos, j ->
            val s = joined.speakers[j]
            val speech = window.filter { it.speaker == j }.sumOf { it.seconds }
            StoredSpeaker("S${pos + 1}", speech, s.personId, if (s.personId == null && keepEmbedding(j)) s.embedding else null)
        }
        return RecordingSpeakerData(joined.modelId, speakers, window.map { SpeakerTurn(it.startSeconds, it.endSeconds, position.getValue(it.speaker)) })
    }
}
