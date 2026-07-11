plugins { id("akasha.android.library") }

dependencies {
    api(project(":core:model"))
    implementation(project(":core:common"))
    implementation(project(":core:database"))
    implementation(project(":provider:api"))
    implementation(project(":engine:translation"))
    implementation(project(":engine:explanation"))
    implementation(project(":audio:route"))
    implementation(libs.coroutines.core)
    implementation(libs.okhttp)

    testImplementation(libs.coroutines.test)
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.mockwebserver)
    testImplementation(libs.turbine)
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
}
