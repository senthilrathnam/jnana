import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

// whisper.cpp is cloned into third_party/whisper.cpp (see README). Without it the app
// still builds, stores audio and shows HR; segments wait as "no model" until it's added.
val whisperDir = rootProject.file("third_party/whisper.cpp")
val hasWhisper = whisperDir.resolve("CMakeLists.txt").exists()

// Release signing: signing/keystore.properties (not in git). Without it, release builds use the debug key.
val signingProps = Properties().apply {
    rootProject.file("signing/keystore.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}

android {
    namespace = "app.convrec.mobile"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }
    ndkVersion = "30.0.16248370"

    defaultConfig {
        applicationId = "app.jnana" // same as the watch app (Data Layer requirement)
        minSdk = 30
        targetSdk = 35
        versionCode = 3
        versionName = "1.2"
        ndk { abiFilters += "arm64-v8a" }
        if (hasWhisper) {
            externalNativeBuild {
                cmake {
                    // ggml is unusably slow unoptimised, so build it Release even in debug APKs.
                    arguments += listOf(
                        "-DWHISPER_DIR=${whisperDir.absolutePath.replace('\\', '/')}",
                        "-DCMAKE_BUILD_TYPE=Release",
                    )
                    cFlags += "-O3"
                    cppFlags += "-O3"
                }
            }
        }
    }

    if (hasWhisper) {
        externalNativeBuild {
            cmake {
                path = file("src/main/cpp/CMakeLists.txt")
                version = "4.1.2"
            }
        }
    }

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
    testImplementation(libs.junit)
    // A transitive dependency pulls Fragment 1.1, which breaks registerForActivityResult.
    implementation(libs.fragment)
    implementation(project(":shared"))
    implementation(libs.core.ktx)
    implementation(libs.coroutines.android)
    implementation(libs.coroutines.play.services)
    implementation(libs.play.wearable)
    implementation(libs.lifecycle.service)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.activity.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
}
