import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// The Samsung Health Sensor SDK is a manual download (developer.samsung.com/health/sensor).
// Drop samsung-health-sensor-api-*.aar into wear/libs/ and resync; until then a stub
// sensor source is compiled so the rest of the app still builds and records audio.
val samsungAar = file("libs").listFiles()?.firstOrNull {
    it.name.startsWith("samsung-health-sensor-api") && it.name.endsWith(".aar")
}

// Release signing: signing/keystore.properties (not in git). Without it, release builds use the debug key.
val signingProps = Properties().apply {
    rootProject.file("signing/keystore.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}

android {
    namespace = "app.convrec.wear"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        // Must match the phone app: the Data Layer only connects apps with the same
        // package name and signing key.
        applicationId = "app.jnana"
        minSdk = 30
        targetSdk = 35
        versionCode = 2
        versionName = "1.1"
    }

    sourceSets.getByName("main").kotlin.directories += if (samsungAar != null) "src/samsung/kotlin" else "src/nosamsung/kotlin"

    signingConfigs {
        if (signingProps.isNotEmpty()) create("release") {
            storeFile = rootProject.file(signingProps.getProperty("storeFile"))
            storePassword = signingProps.getProperty("storePassword")
            keyAlias = signingProps.getProperty("keyAlias")
            keyPassword = signingProps.getProperty("keyPassword")
        }
    }

    buildTypes {
        // Dev builds install beside the release app instead of clashing with its signature.
        debug { applicationIdSuffix = ".dev" }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }
}

dependencies {
    implementation(project(":shared"))
    if (samsungAar != null) implementation(files(samsungAar))

    implementation(libs.core.ktx)
    implementation(libs.coroutines.android)
    implementation(libs.coroutines.play.services)
    implementation(libs.play.wearable)
    implementation(libs.lifecycle.service)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.activity.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.wear.compose.material)
    implementation(libs.wear.compose.foundation)
    implementation(libs.wear.ongoing)
    implementation(libs.wear.tiles)
    implementation(libs.wear.protolayout)
    implementation(libs.guava)
    // A transitive dependency pulls Fragment 1.1, which breaks registerForActivityResult.
    implementation(libs.fragment)
    implementation(libs.health.services)
}
