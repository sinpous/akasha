plugins {
    id("akasha.android.library")
    alias(libs.plugins.kotlin.serialization)
}

dependencies {
    api(project(":provider:api"))
    implementation(project(":core:model"))
    implementation(libs.coroutines.core)
    implementation(libs.serialization.json)

    testImplementation(project(":provider:fake"))
    testImplementation(libs.coroutines.test)
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.turbine)
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
}
