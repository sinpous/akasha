plugins { id("akasha.android.library") }

android { buildFeatures { buildConfig = true } }

dependencies {
    api(project(":core:model"))
    implementation(libs.okhttp)
    implementation(libs.timber)

    testImplementation(libs.junit.jupiter)
    testImplementation(libs.mockwebserver)
}

tasks.withType<Test>().configureEach { useJUnitPlatform() }
