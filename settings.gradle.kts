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
            url = uri("https://huggingface.co/csukuangfj2/sherpa-onnx-libs/resolve/211ea017bb074571dc03aa134e5f334e9bc5a696/android/aar")
            patternLayout { artifact("[module]-[revision].[ext]") }
            metadataSources { artifact() }
            content { includeModule("k2fsa", "sherpa-onnx") }
        }
    }
}

include(":shared")
include(":androidApp")
