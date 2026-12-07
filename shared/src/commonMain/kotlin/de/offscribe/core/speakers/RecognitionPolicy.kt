package de.offscribe.core.speakers

import kotlin.math.ln

/**
 * When a voice cluster counts as a known speaker. Cosine similarity of the cluster's embedding to a speaker's
 * centroid, with a threshold that depends on how much speech the cluster has.
 *
 * Values from docs/benchmark.md ("Wiedererkennung über Meetings", CAM++ zh_en advanced, sherpa-onnx 2.0.3):
 * clusters from the diarization of whole meetings were all assigned correctly at 0.8 (plateau 0.73–0.89),
 * clusters with only 3 s of speech at 0.41–0.49. In between, the threshold is interpolated over log(duration).
 * That curve is an assumption, and both end points were measured on synthetic meetings from audiobook speech:
 * **unconfirmed for real Plaud recordings**, to be recalibrated with them (roadmap Phase 3).
 */
object RecognitionPolicy {
    /** Below this, an embedding says too little: no suggestion, and it does not change a voice print. */
    const val MIN_SPEECH_SECONDS = 2.0

    /** Below this, a match is only offered as tentative (benchmark: "kurze Cluster (< ~10 s) nur vorschlagen"). */
    const val CONFIDENT_SPEECH_SECONDS = 10.0

    const val SHORT_SPEECH_SECONDS = 3.0
    const val SHORT_SPEECH_THRESHOLD = 0.45
    const val LONG_SPEECH_SECONDS = 30.0
    const val LONG_SPEECH_THRESHOLD = 0.80

    /** Similarity a cluster with [speechSeconds] of speech needs to match a speaker, or null if it is too short. */
    fun threshold(speechSeconds: Double): Double? {
        if (speechSeconds.isNaN() || speechSeconds < MIN_SPEECH_SECONDS) return null
        if (speechSeconds <= SHORT_SPEECH_SECONDS) return SHORT_SPEECH_THRESHOLD
        if (speechSeconds >= LONG_SPEECH_SECONDS) return LONG_SPEECH_THRESHOLD
        val t = (ln(speechSeconds) - ln(SHORT_SPEECH_SECONDS)) / (ln(LONG_SPEECH_SECONDS) - ln(SHORT_SPEECH_SECONDS))
        return SHORT_SPEECH_THRESHOLD + t * (LONG_SPEECH_THRESHOLD - SHORT_SPEECH_THRESHOLD)
    }
}
