package de.offscribe.core.speakers

/**
 * One speaker of a recording as the diarization found it: its averaged embedding and how much speech it has.
 * [key] identifies the cluster within the recording (e.g. "SPEAKER_00").
 * Embeddings of a recording are only held while it is processed; the database keeps nothing but [VoicePrint]s.
 */
class VoiceCluster(val key: String, embedding: FloatArray, val speechSeconds: Double) {
    val embedding: FloatArray = embedding.copyOf()
}

/**
 * The person's consent to storing their voice print (GDPR Art. 9(2)(a)). [note] says how and by whom it was
 * given, e.g. "mündlich im Teammeeting, eingetragen von Maxim". Without consent no voice print is stored.
 */
data class Consent @Throws(IllegalArgumentException::class) constructor(val givenAtMillis: Long, val note: String) {
    init {
        require(note.length <= MAX_NOTE_LENGTH) { "Consent note is too long" }
    }

    companion object {
        const val MAX_NOTE_LENGTH = 1000
    }
}

class SpeakerProfile internal constructor(
    val id: Long,
    val name: String,
    val consent: Consent?,
    /** Null when there is no consent, or before the first confirmed cluster. */
    val voicePrint: VoicePrint?,
    val createdAtMillis: Long,
    val updatedAtMillis: Long,
) {
    /** Only speakers with consent and a voice print take part in recognition. */
    val recognizable: Boolean get() = consent != null && voicePrint != null

    internal fun copy(
        name: String = this.name,
        consent: Consent? = this.consent,
        voicePrint: VoicePrint? = this.voicePrint,
        updatedAtMillis: Long = this.updatedAtMillis,
    ) = SpeakerProfile(id, name, consent, voicePrint, createdAtMillis, updatedAtMillis)
}

enum class MatchStrength {
    /** Enough speech and above the threshold. Still shown to the user for confirmation, never applied silently. */
    CONFIDENT,
    /** Above the threshold, but under [RecognitionPolicy.CONFIDENT_SPEECH_SECONDS] of speech. */
    TENTATIVE,
}

/** What the database proposes for one cluster. The user confirms or corrects it ([SpeakerDatabase.confirm]). */
sealed interface Suggestion {
    val clusterKey: String

    data class Known(override val clusterKey: String, val speakerId: Long, val similarity: Double, val strength: MatchStrength) : Suggestion

    /** No known speaker is similar enough. [bestSimilarity] is null when no speaker can be compared. */
    data class Unknown(override val clusterKey: String, val bestSimilarity: Double?) : Suggestion

    /** Under [RecognitionPolicy.MIN_SPEECH_SECONDS]: no statement possible. */
    data class TooShort(override val clusterKey: String) : Suggestion
}

enum class ConfirmResult {
    /** The cluster's embedding was added to the speaker's voice print. */
    VOICE_PRINT_UPDATED,
    /** The speaker has no consent: the name may be used in the transcript, but nothing biometric was stored. */
    NO_CONSENT_NOTHING_STORED,
    /** Too little speech to be useful: the voice print was left unchanged. */
    TOO_SHORT_NOTHING_STORED,
}

/**
 * Local speaker database: names, consent and voice prints, and the matching of a recording's clusters to them.
 * Pure logic without I/O; the platform stores it with [SpeakerDatabaseCodec] in the app container (no backup).
 *
 * Voice prints of different embedding models cannot be compared, so a database belongs to one [embeddingModelId].
 * Not thread-safe: use it from one thread or guard it.
 */
class SpeakerDatabase(val embeddingModelId: String, val dimension: Int) {
    private val profiles = linkedMapOf<Long, SpeakerProfile>()
    private var nextId = 1L

    init {
        require(embeddingModelId.isNotBlank() && embeddingModelId.length <= 200) { "Embedding model ID must not be blank or too long" }
        require(dimension in 1..MAX_DIMENSION) { "Dimension $dimension out of range" }
    }

    val speakers: List<SpeakerProfile> get() = profiles.values.toList()

    /**
     * The person who is the user ("you", E-028), set by [OwnVoice.enroll]. Null when the user has not recorded their
     * voice. Cleared when that person is deleted.
     */
    var ownSpeakerId: Long? = null
        set(value) {
            require(value == null || value in profiles) { "No speaker with ID $value" }
            field = value
        }

    /** The user's own person, or null. */
    val ownSpeaker: SpeakerProfile? get() = ownSpeakerId?.let { profiles[it] }

    fun speaker(id: Long): SpeakerProfile? = profiles[id]

    @Throws(IllegalArgumentException::class, NoSuchElementException::class)
    fun addSpeaker(name: String, consent: Consent?, nowMillis: Long): SpeakerProfile {
        val profile = SpeakerProfile(nextId++, checkedName(name), consent, null, nowMillis, nowMillis)
        profiles[profile.id] = profile
        return profile
    }

    @Throws(IllegalArgumentException::class, NoSuchElementException::class)
    fun rename(id: Long, name: String, nowMillis: Long): SpeakerProfile =
        update(id) { it.copy(name = checkedName(name), updatedAtMillis = nowMillis) }

    @Throws(IllegalArgumentException::class, NoSuchElementException::class)
    fun giveConsent(id: Long, consent: Consent, nowMillis: Long): SpeakerProfile =
        update(id) { it.copy(consent = consent, updatedAtMillis = nowMillis) }

    /** Withdrawal of consent: the voice print is deleted at once; name and ID stay for existing transcripts. */
    @Throws(IllegalArgumentException::class, NoSuchElementException::class)
    fun revokeConsent(id: Long, nowMillis: Long): SpeakerProfile =
        update(id) { it.copy(consent = null, voicePrint = null, updatedAtMillis = nowMillis) }

    /** Deletes the voice print but keeps consent, e.g. to start over after wrong confirmations. */
    @Throws(IllegalArgumentException::class, NoSuchElementException::class)
    fun resetVoicePrint(id: Long, nowMillis: Long): SpeakerProfile =
        update(id) { it.copy(voicePrint = null, updatedAtMillis = nowMillis) }

    /** Removes the speaker entirely. Returns false if there was none with this ID. */
    fun deleteSpeaker(id: Long): Boolean {
        if (ownSpeakerId == id) ownSpeakerId = null
        return profiles.remove(id) != null
    }

    /** Deletes every voice print (e.g. "alle Stimmabdrücke löschen"); names and consents stay. */
    fun deleteAllVoicePrints(nowMillis: Long) {
        for (id in profiles.keys.toList()) {
            if (profiles.getValue(id).voicePrint != null) resetVoicePrint(id, nowMillis)
        }
    }

    /**
     * Proposes a known speaker for each cluster of one recording. Two clusters of the same recording are different
     * people (that is what the diarization decided), so each speaker is proposed for at most one cluster: pairs are
     * taken greedily by similarity, best first. Results are in the order of [clusters].
     */
    @Throws(IllegalArgumentException::class)
    fun suggest(clusters: List<VoiceCluster>): List<Suggestion> = suggest(clusters, emptySet())

    /**
     * Like [suggest], without the speakers in [excludeSpeakerIds], e.g. those the user already confirmed for other
     * clusters of the same recording (a person is at most one cluster of a recording).
     */
    @Throws(IllegalArgumentException::class)
    fun suggest(clusters: List<VoiceCluster>, excludeSpeakerIds: Set<Long>): List<Suggestion> {
        require(clusters.map { it.key }.toSet().size == clusters.size) { "Cluster keys must be unique" }
        clusters.forEach { checkDimension(it.embedding) }
        val candidates = profiles.values.filter { it.recognizable && it.id !in excludeSpeakerIds }
        val centroids = candidates.associate { it.id to it.voicePrint!!.centroid }

        class Candidate(val cluster: VoiceCluster, val speakerId: Long, val similarity: Double)
        val similarities = mutableMapOf<String, List<Candidate>>()
        for (cluster in clusters) {
            if (RecognitionPolicy.threshold(cluster.speechSeconds) == null) continue
            similarities[cluster.key] = candidates.map { Candidate(cluster, it.id, cosineSimilarity(cluster.embedding, centroids.getValue(it.id))) }
        }

        val assigned = mutableMapOf<String, Candidate>()
        val takenSpeakers = mutableSetOf<Long>()
        val ordered = similarities.values.flatten().sortedWith(compareByDescending<Candidate> { it.similarity }.thenBy { it.speakerId })
        for (pair in ordered) {
            if (pair.cluster.key in assigned || pair.speakerId in takenSpeakers) continue
            if (pair.similarity < RecognitionPolicy.threshold(pair.cluster.speechSeconds)!!) continue
            assigned[pair.cluster.key] = pair
            takenSpeakers += pair.speakerId
        }

        return clusters.map { cluster ->
            val match = assigned[cluster.key]
            when {
                RecognitionPolicy.threshold(cluster.speechSeconds) == null -> Suggestion.TooShort(cluster.key)
                match != null -> Suggestion.Known(
                    cluster.key,
                    match.speakerId,
                    match.similarity,
                    if (cluster.speechSeconds >= RecognitionPolicy.CONFIDENT_SPEECH_SECONDS) MatchStrength.CONFIDENT else MatchStrength.TENTATIVE,
                )
                else -> Suggestion.Unknown(cluster.key, similarities[cluster.key]?.maxOfOrNull { it.similarity })
            }
        }
    }

    /**
     * The user says [cluster] is speaker [speakerId] (accepting a suggestion, correcting it, or naming a new
     * speaker created with [addSpeaker]). Learns the voice only with consent and enough speech.
     */
    @Throws(IllegalArgumentException::class, NoSuchElementException::class)
    fun confirm(cluster: VoiceCluster, speakerId: Long, nowMillis: Long): ConfirmResult {
        checkDimension(cluster.embedding)
        val profile = profiles[speakerId] ?: throw NoSuchElementException("No speaker with ID $speakerId")
        if (profile.consent == null) return ConfirmResult.NO_CONSENT_NOTHING_STORED
        if (RecognitionPolicy.threshold(cluster.speechSeconds) == null) return ConfirmResult.TOO_SHORT_NOTHING_STORED
        val print = profile.voicePrint?.plus(cluster.embedding) ?: VoicePrint.of(cluster.embedding)
        profiles[speakerId] = profile.copy(voicePrint = print, updatedAtMillis = nowMillis)
        return ConfirmResult.VOICE_PRINT_UPDATED
    }

    internal fun restore(profile: SpeakerProfile) {
        require(profile.id !in profiles) { "Duplicate speaker ID ${profile.id}" }
        profile.voicePrint?.let { require(it.dimension == dimension) { "Voice print of speaker ${profile.id} has the wrong dimension" } }
        require(profile.voicePrint == null || profile.consent != null) { "Speaker ${profile.id} has a voice print without consent" }
        profiles[profile.id] = profile
        nextId = maxOf(nextId, profile.id + 1)
    }

    internal var nextSpeakerId: Long
        get() = nextId
        set(value) {
            require(value >= nextId) { "Next ID would reuse an existing one" }
            nextId = value
        }

    private fun update(id: Long, change: (SpeakerProfile) -> SpeakerProfile): SpeakerProfile {
        val profile = profiles[id] ?: throw NoSuchElementException("No speaker with ID $id")
        return change(profile).also { profiles[id] = it }
    }

    private fun checkDimension(embedding: FloatArray) {
        require(embedding.size == dimension) { "Embedding has ${embedding.size} values, the database expects $dimension" }
    }

    private fun checkedName(name: String): String {
        val trimmed = name.trim()
        require(trimmed.isNotEmpty()) { "Name must not be empty" }
        require(trimmed.length <= MAX_NAME_LENGTH) { "Name is too long" }
        return trimmed
    }

    companion object {
        const val MAX_DIMENSION = 4096
        const val MAX_NAME_LENGTH = 200
    }
}
