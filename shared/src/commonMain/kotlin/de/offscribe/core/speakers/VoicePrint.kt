package de.offscribe.core.speakers

import kotlin.math.sqrt

/**
 * A speaker's voice print: the sum of the L2-normalised embeddings of all confirmed clusters and their count.
 * The centroid is the normalised sum, exactly like the benchmark (`bench/offbench/diarize.py`, `_id_trials`).
 * Only this aggregate is kept, not the individual embeddings (data minimisation, GDPR Art. 9).
 */
class VoicePrint internal constructor(sum: FloatArray, val count: Int) {
    private val sum: FloatArray = sum.copyOf()

    init {
        require(count > 0) { "A voice print needs at least one embedding" }
    }

    val dimension: Int get() = sum.size

    /** Unit-length centroid. */
    val centroid: FloatArray get() = normalized(sum)

    internal fun sumCopy(): FloatArray = sum.copyOf()

    internal fun plus(embedding: FloatArray): VoicePrint {
        require(embedding.size == sum.size) { "Embedding has ${embedding.size} values, the voice print ${sum.size}" }
        val unit = normalized(embedding)
        return VoicePrint(FloatArray(sum.size) { sum[it] + unit[it] }, count + 1)
    }

    companion object {
        internal fun of(embedding: FloatArray): VoicePrint = VoicePrint(normalized(embedding), 1)

        internal fun restore(sum: FloatArray, count: Int): VoicePrint = VoicePrint(sum, count)
    }
}

/** Unit vector in the same direction. Rejects zero, NaN and infinite vectors: they cannot be compared. */
internal fun normalized(vector: FloatArray): FloatArray {
    var squares = 0.0
    for (v in vector) squares += v.toDouble() * v
    val norm = sqrt(squares)
    require(vector.isNotEmpty() && norm > 0.0 && norm.isFinite()) { "Embedding must be a finite, non-zero vector" }
    return FloatArray(vector.size) { (vector[it] / norm).toFloat() }
}

/** Cosine similarity of two vectors of equal length. */
fun cosineSimilarity(a: FloatArray, b: FloatArray): Double {
    require(a.size == b.size) { "Vectors differ in length: ${a.size} vs ${b.size}" }
    val ua = normalized(a)
    val ub = normalized(b)
    var dot = 0.0
    for (i in ua.indices) dot += ua[i].toDouble() * ub[i]
    return dot.coerceIn(-1.0, 1.0)
}
