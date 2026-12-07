import java.net.URI
import java.security.MessageDigest

plugins {
    alias(libs.plugins.androidApplication)
    alias(libs.plugins.composeCompiler)
}

android {
    namespace = "de.offscribe.android"
    compileSdk {
        // Current Compose libraries need API 37.1+ to compile against.
        version = release(libs.versions.androidCompileSdk.get().toInt()) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "de.offscribe.android"
        minSdk = libs.versions.androidMinSdk.get().toInt()
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk {
            // Phones (arm64) and the x86_64 emulator. Drops ~35 MB of 32-bit sherpa-onnx/onnxruntime libraries.
            abiFilters += setOf("arm64-v8a", "x86_64")
        }
    }

    androidResources {
        // Speech models in the instrumented test's assets: stored uncompressed, sherpa-onnx reads them directly.
        noCompress += "onnx"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// The sherpa-onnx AAR comes from a pinned Hugging Face commit (settings.gradle.kts). Check its hash as well,
// so a changed mirror or a man-in-the-middle cannot slip in different native code.
val sherpaOnnxSha256 = "4ce353cda9ab9e4c2e398dfd45aeb43cca1b5f97279051d354ebcdbd043e74ef"
val sherpaOnnxAar: Configuration = configurations.create("sherpaOnnxAar") {
    isCanBeConsumed = false
    isTransitive = false
}
val verifySherpaOnnxAar = tasks.register("verifySherpaOnnxAar") {
    val aar: FileCollection = sherpaOnnxAar
    val expected = sherpaOnnxSha256
    inputs.files(aar)
    doLast {
        val file = aar.singleFile
        val actual = MessageDigest.getInstance("SHA-256").digest(file.readBytes())
            .joinToString("") { "%02x".format(it) }
        check(actual == expected) { "SHA-256 of ${file.name} is $actual, expected $expected" }
    }
}
tasks.named("preBuild") { dependsOn(verifySherpaOnnxAar) }

// Small models ship inside the APK (E-009). They are fetched at build time from a pinned Hugging Face revision
// and checked against SHA-256 here and again at runtime (BundledModels in shared); never committed.
abstract class FetchBundledModel : DefaultTask() {
    @get:Input abstract val url: Property<String>
    @get:Input abstract val sha256: Property<String>
    @get:Input abstract val assetPath: Property<String>
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun fetch() {
        val target = outputDir.get().file(assetPath.get()).asFile
        target.parentFile.mkdirs()
        if (target.isFile && sha256(target) == sha256.get()) return
        val part = File(target.path + ".part")
        URI(url.get()).toURL().openStream().use { input -> part.outputStream().use { input.copyTo(it) } }
        val actual = sha256(part)
        check(actual == sha256.get()) { "SHA-256 of ${url.get()} is $actual, expected ${sha256.get()}" }
        check(part.renameTo(target)) { "Cannot move ${part.path}" }
    }

    private fun sha256(file: File) = MessageDigest.getInstance("SHA-256").digest(file.readBytes())
        .joinToString("") { "%02x".format(it) }
}

val fetchSileroVad = tasks.register<FetchBundledModel>("fetchSileroVad") {
    // Silero VAD (MIT), same file as bench/offbench/config.py (VAD_MODEL).
    url.set("https://huggingface.co/csukuangfj/vad/resolve/fba88cd2e921609e7675c3aaf51e0b9b295da4bc/silero_vad.onnx")
    sha256.set("a35ebf52fd3ce5f1469b2a36158dba761bc47b973ea3382b3186ca15b1f5af28")
    assetPath.set("vad/silero_vad.onnx")
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(fetchSileroVad, FetchBundledModel::outputDir)
    }
}

dependencies {
    implementation(project(":shared"))
    implementation(libs.sherpa.onnx) { artifact { type = "aar"; extension = "aar" } }
    sherpaOnnxAar(libs.sherpa.onnx) { artifact { type = "aar"; extension = "aar" } }
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.kotlinx.coroutines.android)

    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.junit)
}
