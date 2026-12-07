rootProject.name = "offscribe"

pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // sherpa-onnx publishes no Maven artifact. Its maintainer mirrors the release AARs on Hugging Face.
        // The URL is pinned to a commit of that repository, so the bytes cannot change underneath us
        // (SHA-256 in docs/entscheidungen.md, E-007).
        ivy {
            name = "sherpaOnnxHuggingFace"
            url = uri("https://huggingface.co/csukuangfj/sherpa-onnx-libs/resolve/da78432ea90a1fda33002e933825e3cbf3a5ac78/android/aar")
            patternLayout { artifact("[module]-[revision].[ext]") }
            metadataSources { artifact() }
            content { includeModule("k2fsa", "sherpa-onnx") }
        }
    }
}

include(":shared")
include(":androidApp")
