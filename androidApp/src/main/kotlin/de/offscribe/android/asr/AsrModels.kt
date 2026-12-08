package de.offscribe.android.asr

import android.content.Context
import de.offscribe.android.recording.ReadyModel
import de.offscribe.core.asr.AsrModelSpec
import de.offscribe.core.asr.ModelCheck
import de.offscribe.core.asr.ModelInstaller
import java.io.File

/**
 * Which speech model the app uses and where it lives on this phone, shared by the test screen and the recordings.
 * Several models can be installed side by side (E-022); one is selected, the others stay until deleted.
 */
object AsrModels {
    private const val PREFS = "asr"
    private const val KEY_SELECTED = "modell"

    /** The selected model; [AsrModelSpec.DEFAULT] until the user picks another one. */
    fun selected(context: Context): AsrModelSpec =
        AsrModelSpec.byId(prefs(context).getString(KEY_SELECTED, null)) ?: AsrModelSpec.DEFAULT

    fun select(context: Context, spec: AsrModelSpec) {
        prefs(context).edit().putString(KEY_SELECTED, spec.id).apply()
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Where imports go: app-internal storage, removed with the app. */
    fun internalDir(context: Context, spec: AsrModelSpec): File = File(context.filesDir, "models/${spec.id}")

    /** Developer shortcut: `adb push` into the app's external files directory (docs/transkription-test.md). */
    fun adbDir(context: Context, spec: AsrModelSpec): File = File(context.getExternalFilesDir("models"), spec.id)

    /** The folder with a complete, checked copy of [spec], or null. Hashes every file: call off the main thread. */
    fun readyDir(context: Context, spec: AsrModelSpec = selected(context)): File? =
        listOf(internalDir(context, spec), adbDir(context, spec))
            .firstOrNull { ModelInstaller.check(spec, it) == ModelCheck.Ready }

    /** The selected model with its checked folder, or null. Hashes every file: call off the main thread. */
    fun ready(context: Context): ReadyModel? {
        val spec = selected(context)
        return readyDir(context, spec)?.let { ReadyModel(spec, it) }
    }

    /** Cheap check without hashing (sizes only), for the list of models. */
    fun looksInstalled(context: Context, spec: AsrModelSpec): Boolean =
        listOf(internalDir(context, spec), adbDir(context, spec)).any { dir ->
            spec.files.all { File(dir, it.name).let { f -> f.isFile && f.length() == it.size } }
        }

    /** Removes the imported copy of [spec] (not a copy placed by adb). Call on [TranscriptionJob.worker]. */
    fun delete(context: Context, spec: AsrModelSpec): Boolean = internalDir(context, spec).deleteRecursively()
}
