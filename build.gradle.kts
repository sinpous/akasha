import org.gradle.api.artifacts.ProjectDependency

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.android.test) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.hilt) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.protobuf) apply false
}

tasks.register("checkModuleBoundaries") {
    group = "verification"
    description = "Checks that core and engine modules only depend on allowed layers."

    doLast {
        val violations = allprojects.flatMap { sourceProject ->
            sourceProject.configurations.flatMap { configuration ->
                configuration.dependencies
                    .withType(ProjectDependency::class.java)
                    .mapNotNull { dependency ->
                        val targetPath = dependency.dependencyProject.path
                        when {
                            sourceProject.path.startsWith(":core:") &&
                                (targetPath.startsWith(":engine:") || targetPath.startsWith(":feature:")) ->
                                "${sourceProject.path} -> $targetPath (${configuration.name})"

                            sourceProject.path.startsWith(":engine:") && targetPath.startsWith(":feature:") ->
                                "${sourceProject.path} -> $targetPath (${configuration.name})"

                            else -> null
                        }
                    }
            }
        }

        check(violations.isEmpty()) {
            "Module boundary violations:\n${violations.sorted().joinToString("\n")}"
        }
    }
}
