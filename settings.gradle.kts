pluginManagement {
    includeBuild("build-logic")
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
        // Aliyun mirrors last: faster for CN local builds, but flaky from GitHub runners.
        maven("https://maven.aliyun.com/repository/google")
        maven("https://maven.aliyun.com/repository/public")
        maven("https://maven.aliyun.com/repository/gradle-plugin")
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // Aliyun mirrors last: faster for CN local builds, but flaky from GitHub runners.
        maven("https://maven.aliyun.com/repository/google")
        maven("https://maven.aliyun.com/repository/public")
    }
}

rootProject.name = "akasha"

include(
    ":app",
    ":core:common",
    ":core:model",
    ":core:designsystem",
    ":core:datastore",
    ":core:database",
    ":audio:capture",
    ":audio:route",
    ":audio:vad",
    ":audio:player",
    ":provider:api",
    ":provider:openai",
    ":provider:s2s",
    ":provider:local-asr",
    ":provider:local-tts",
    ":provider:system-tts",
    ":provider:fake",
    ":engine:pipeline",
    ":engine:bidirectional",
    ":engine:translation",
    ":engine:explanation",
    ":feature:session",
    ":feature:settings",
    ":feature:pairing",
    ":feature:diagnostics",
    ":benchmark",
)
