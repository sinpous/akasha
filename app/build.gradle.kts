import java.net.URI
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

fun String.asBuildConfigString(): String {
    check(none(Char::isISOControl)) { "BuildConfig values cannot contain control characters." }
    return "\"${replace("\\", "\\\\").replace("\"", "\\\"")}\""
}

fun validateOptionalPinnedEndpoint(label: String, endpointValue: String?, pinValue: String?) {
    val values = listOf(endpointValue, pinValue)
    val configured = values.all { !it.isNullOrBlank() }
    check(values.none { !it.isNullOrBlank() } || configured) {
        "Configure both Akasha $label values or leave both of them unset."
    }
    if (!configured) return
    val endpoint = URI(requireNotNull(endpointValue))
    check(
        endpoint.scheme.equals("https", ignoreCase = true) &&
            !endpoint.host.isNullOrBlank() &&
            endpoint.rawUserInfo == null
    ) {
        "Akasha $label requires an absolute HTTPS endpoint without user credentials."
    }
    check(requireNotNull(pinValue).matches(Regex("sha256/[A-Za-z0-9+/]{43}="))) {
        "Akasha $label certificate pin must be a sha256/ Base64 digest."
    }
}

val releaseStoreFile = providers.gradleProperty("akashaReleaseStoreFile")
    .orElse(providers.environmentVariable("AKASHA_RELEASE_STORE_FILE"))
    .orNull
val releaseStorePassword = providers.gradleProperty("akashaReleaseStorePassword")
    .orElse(providers.environmentVariable("AKASHA_RELEASE_STORE_PASSWORD"))
    .orNull
val releaseKeyAlias = providers.gradleProperty("akashaReleaseKeyAlias")
    .orElse(providers.environmentVariable("AKASHA_RELEASE_KEY_ALIAS"))
    .orNull
val releaseKeyPassword = providers.gradleProperty("akashaReleaseKeyPassword")
    .orElse(providers.environmentVariable("AKASHA_RELEASE_KEY_PASSWORD"))
    .orNull
val releaseSigningValues = listOf(
    releaseStoreFile,
    releaseStorePassword,
    releaseKeyAlias,
    releaseKeyPassword,
)
val hasProtectedReleaseSigning = releaseSigningValues.all { !it.isNullOrBlank() }
check(releaseSigningValues.none { !it.isNullOrBlank() } || hasProtectedReleaseSigning) {
    "Configure all four Akasha release-signing values or leave all of them unset."
}
val telemetryEndpoint = providers.gradleProperty("akashaTelemetryEndpoint")
    .orElse(providers.environmentVariable("AKASHA_TELEMETRY_ENDPOINT"))
    .orNull
val telemetryCertificatePin = providers.gradleProperty("akashaTelemetryCertificatePin")
    .orElse(providers.environmentVariable("AKASHA_TELEMETRY_CERTIFICATE_PIN"))
    .orNull
val glossarySyncEndpoint = providers.gradleProperty("akashaGlossarySyncEndpoint")
    .orElse(providers.environmentVariable("AKASHA_GLOSSARY_SYNC_ENDPOINT"))
    .orNull
val glossarySyncCertificatePin = providers.gradleProperty("akashaGlossarySyncCertificatePin")
    .orElse(providers.environmentVariable("AKASHA_GLOSSARY_SYNC_CERTIFICATE_PIN"))
    .orNull
validateOptionalPinnedEndpoint("telemetry", telemetryEndpoint, telemetryCertificatePin)
validateOptionalPinnedEndpoint("glossary sync", glossarySyncEndpoint, glossarySyncCertificatePin)

android {
    namespace = "dev.akasha.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "dev.akasha"
        minSdk = 29
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "DISTRIBUTION_CHANNEL", "\"${providers.gradleProperty("distributionChannel").orElse("direct").get()}\"")
        buildConfigField(
            "String",
            "ANONYMOUS_TELEMETRY_ENDPOINT",
            telemetryEndpoint.orEmpty().asBuildConfigString(),
        )
        buildConfigField(
            "String",
            "ANONYMOUS_TELEMETRY_CERTIFICATE_PIN",
            telemetryCertificatePin.orEmpty().asBuildConfigString(),
        )
        buildConfigField(
            "String",
            "GLOSSARY_SYNC_ENDPOINT",
            glossarySyncEndpoint.orEmpty().asBuildConfigString(),
        )
        buildConfigField(
            "String",
            "GLOSSARY_SYNC_CERTIFICATE_PIN",
            glossarySyncCertificatePin.orEmpty().asBuildConfigString(),
        )
    }

    bundle {
        abi { enableSplit = true }
        density { enableSplit = true }
        language { enableSplit = true }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    val selectedReleaseSigningConfig = if (hasProtectedReleaseSigning) {
        signingConfigs.create("protectedRelease") {
            storeFile = file(requireNotNull(releaseStoreFile))
            storePassword = requireNotNull(releaseStorePassword)
            keyAlias = requireNotNull(releaseKeyAlias)
            keyPassword = requireNotNull(releaseKeyPassword)
        }
    } else {
        signingConfigs.getByName("debug")
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = selectedReleaseSigningConfig
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        create("benchmark") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
            isDebuggable = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":audio:capture"))
    implementation(project(":audio:player"))
    implementation(project(":audio:route"))
    implementation(project(":audio:vad"))
    implementation(project(":core:datastore"))
    implementation(project(":core:common"))
    implementation(project(":core:database"))
    implementation(project(":feature:settings"))
    implementation(project(":feature:diagnostics"))
    implementation(project(":feature:session"))
    implementation(project(":feature:pairing"))
    implementation(project(":engine:pipeline"))
    implementation(project(":engine:bidirectional"))
    implementation(project(":engine:translation"))
    implementation(project(":engine:explanation"))
    implementation(project(":provider:openai"))
    implementation(project(":provider:s2s"))
    implementation(project(":provider:local-asr"))
    implementation(project(":provider:local-tts"))
    implementation(project(":provider:system-tts"))
    implementation(platform(libs.compose.bom))
    implementation(libs.activity.compose)
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.okhttp)
    implementation(libs.serialization.json)
    implementation(libs.profileinstaller)
    debugImplementation(libs.compose.ui.tooling)
    testImplementation(libs.coroutines.test)
    testImplementation(project(":provider:fake"))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.mockwebserver)
    testImplementation(libs.okhttp.tls)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
}
