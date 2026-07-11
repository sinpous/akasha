plugins { id("akasha.android.library") }

dependencies {
    api(project(":provider:api"))
    implementation(project(":core:model"))
    implementation(libs.coroutines.core)

    testImplementation(project(":provider:fake"))
    testImplementation(libs.coroutines.test)
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.turbine)
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
}
