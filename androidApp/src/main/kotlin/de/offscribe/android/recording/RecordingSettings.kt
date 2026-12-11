package de.offscribe.android.recording

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Settings for recordings with the phone microphone. [noiseReduction]: `AudioEnhancer` (high-pass, noise
 * reduction, level) while recording, E-031. On by default; takes effect with the next recording.
 */
object RecordingSettings {
    private const val PREFS = "aufnahme"
    private const val KEY_NOISE_REDUCTION = "rauschunterdrueckung"

    var noiseReduction by mutableStateOf(true)
        private set

    fun load(context: Context) {
        noiseReduction = noiseReductionOn(context)
    }

    /** Read from the stored setting, also where nothing has called [load] yet. */
    fun noiseReductionOn(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_NOISE_REDUCTION, true)

    fun setNoiseReduction(context: Context, value: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_NOISE_REDUCTION, value).apply()
        noiseReduction = value
    }
}
