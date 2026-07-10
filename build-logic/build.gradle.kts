plugins {
    `kotlin-dsl`
}

group = "dev.akasha.buildlogic"

dependencies {
    implementation("com.android.tools.build:gradle:8.7.3")
    implementation("org.jetbrains.kotlin:kotlin-gradle-plugin:2.0.21")
    implementation("org.jetbrains.kotlin:compose-compiler-gradle-plugin:2.0.21")
    implementation("com.google.dagger:hilt-android-gradle-plugin:2.52")
}

gradlePlugin {
    plugins {
        register("androidLibrary") {
            id = "akasha.android.library"
            implementationClass = "AkashaAndroidLibraryPlugin"
        }
        register("androidCompose") {
            id = "akasha.android.compose"
            implementationClass = "AkashaAndroidComposePlugin"
        }
        register("hilt") {
            id = "akasha.hilt"
            implementationClass = "AkashaHiltPlugin"
        }
    }
}
