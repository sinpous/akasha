plugins {
    id("akasha.android.library")
    id("org.jetbrains.kotlin.kapt")
}

android {
    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

dependencies {
    api(project(":core:model"))
    implementation(project(":core:common"))
    implementation(libs.coroutines.core)
    implementation(libs.room.ktx)
    implementation(libs.room.runtime)
    implementation(libs.serialization.json)
    kapt(libs.room.compiler)

    testImplementation(libs.androidx.test.core)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.junit4)
    testImplementation(libs.junit.vintage)
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.robolectric)
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    systemProperty("robolectric.dependency.repo.id", "aliyun")
    systemProperty("robolectric.dependency.repo.url", "https://maven.aliyun.com/repository/public")
}
