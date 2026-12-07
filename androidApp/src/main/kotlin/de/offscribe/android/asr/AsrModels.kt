package de.offscribe.android.asr

import android.content.Context
import de.offscribe.core.asr.AsrModelSpec
import de.offscribe.core.asr.ModelCheck
import de.offscribe.core.asr.ModelInstaller
import java.io.File

/** Where the speech model lives on this phone, shared by the test screen and the recordings. */
object AsrModels {
    val spec: AsrModelSpec = AsrModelSpec.FASTCONFORMER_DE

    /** Where imports go: app-internal storage, removed with the app. */
    fun internalDir(context: Context): File = File(context.filesDir, "models/${spec.id}")

    /** Developer shortcut: `adb push` into the app's external files directory (docs/transkription-test.md). */
    fun adbDir(context: Context): File = File(context.getExternalFilesDir("models"), spec.id)

    /** The folder with a complete, checked model, or null. Hashes every file: call off the main thread. */
    fun readyDir(context: Context): File? = listOf(internalDir(context), adbDir(context))
        .firstOrNull { ModelInstaller.check(spec, it) == ModelCheck.Ready }
}
