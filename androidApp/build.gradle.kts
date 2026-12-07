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
