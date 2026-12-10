import java.net.URI
import java.security.MessageDigest

plugins {
    alias(libs.plugins.androidApplication)
    alias(libs.plugins.composeCompiler)
    alias(libs.plugins.roborazzi)
}

// Reference screenshots live in the repo (synthetic data only), so a PR shows every changed screen as an image.
roborazzi {
    outputDir.set(file("screenshots"))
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

    sourceSets {
        // Synthetic Ogg test files (scripts/make-opus-testdata.py), shared with the iOS tests.
        getByName("androidTest").assets.srcDir("../testdata/opus")
    }

    androidResources {
        // Speech models in the instrumented test's assets: stored uncompressed, sherpa-onnx reads them directly.
        noCompress += "onnx"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        // Robolectric needs the app's resources for the screenshot tests.
        unitTests.isIncludeAndroidResources = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// The sherpa-onnx AAR comes from a pinned Hugging Face commit (settings.gradle.kts). Check its hash as well,
// so a changed mirror or a man-in-the-middle cannot slip in different native code.
val sherpaOnnxSha256 = "3ac40d941449283b8d46147cec2e6d4334aeb617e892f7ed71100557dc33eeea"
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

val fetchPyannoteSegmentation = tasks.register<FetchBundledModel>("fetchPyannoteSegmentation") {
    // Segmentation of pyannote community-1 (CC BY 4.0), our ONNX export in maxx1337/offscribe-models at a fixed
    // commit (E-026); same file as bench/offbench/config.py and BundledModels.PYANNOTE_SEGMENTATION.
    url.set("https://raw.githubusercontent.com/maxx1337/offscribe-models/f5d2ca08ad967cd99490e06253fb6d18f45172a3/speakers/pyannote-community-1-segmentation/segmentation-community-1.onnx")
    sha256.set("4025bba0905b13ac24f2530aac4892c85a0371895ff40e2fb8347d172c9e401c")
    assetPath.set("speakers/segmentation-community-1.onnx")
}

// CAM++ (28 MB) only goes into release builds (E-013). Debug builds read a copy placed with adb
// (docs/sprechererkennung.md), so everyday builds stay light.
val fetchSpeakerEmbeddingModel = tasks.register<FetchBundledModel>("fetchSpeakerEmbeddingModel") {
    // 3D-Speaker CAM++ zh_en advanced (Apache-2.0), same file as bench/offbench/config.py (EMBEDDING_MODELS).
    url.set("https://huggingface.co/csukuangfj/speaker-embedding-models/resolve/a8055d6daef723a6a4ecf4de233708575bf4994f/3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx")
    sha256.set("53cab20ba8f2eb2f6e2d89ecc18e88ef3222169b61b4419cbc13666744a4574b")
    assetPath.set("speakers/3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx")
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(fetchSileroVad, FetchBundledModel::outputDir)
        variant.sources.assets?.addGeneratedSourceDirectory(fetchPyannoteSegmentation, FetchBundledModel::outputDir)
        if (variant.buildType == "release") {
            variant.sources.assets?.addGeneratedSourceDirectory(fetchSpeakerEmbeddingModel, FetchBundledModel::outputDir)
        }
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

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.roborazzi.junit.rule)
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.androidx.test.ext.junit)
    debugImplementation(libs.compose.ui.test.manifest)

    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.junit)
}
