plugins { id("akasha.android.library") }

dependencies {
    api(project(":provider:api"))
    implementation(project(":core:database"))
    implementation(project(":core:model"))
    implementation(libs.coroutines.core)
    implementation(libs.serialization.json)

    testImplementation(libs.coroutines.test)
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.turbine)
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
}
