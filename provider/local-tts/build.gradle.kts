plugins { id("akasha.android.library") }

dependencies {
    api(project(":provider:api"))
    implementation(project(":core:model"))
    implementation(project(":core:common"))
    implementation(libs.commons.compress)
    implementation(libs.coroutines.core)
    implementation(libs.okhttp)
    runtimeOnly(project(":audio:vad"))

    testImplementation(libs.coroutines.test)
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.mockwebserver)
    testImplementation(libs.turbine)
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
}
