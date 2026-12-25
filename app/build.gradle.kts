// AGP 9 compiles Kotlin itself (built-in Kotlin), so no kotlin-android plugin here.
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Release signing key lives outside the repo. Without it, release builds are unsigned.
val keystoreProps = File(System.getProperty("user.home"), ".android/guitar-tuner/keystore.properties")
    .takeIf { it.exists() }
    ?.let { f -> Properties().apply { f.inputStream().use(::load) } }

android {
    namespace = "com.vathsa.tuner"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.vathsa.tuner"
        minSdk = 26
        targetSdk = 37
        versionCode = 2
        versionName = "0.2.0"

        ndk {
            // Phones (64- and 32-bit ARM) and the x86_64 emulator.
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }
        externalNativeBuild {
            cmake {
                // Oboe's Prefab package is built against the shared C++ runtime.
                arguments += "-DANDROID_STL=c++_shared"
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    signingConfigs {
        if (keystoreProps != null) {
            create("release") {
                storeFile = file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            // Separate app ("Tuner (dev)") so it installs alongside the release build.
            applicationIdSuffix = ".debug"
        }
        release {
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        // Release-speed build for timing (`--ez bench true`): not debuggable, debug-signed,
        // installs alongside the others.
        create("benchmark") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            applicationIdSuffix = ".bench"
            matchingFallbacks += "release"
        }
    }

    packaging {
        jniLibs {
            // Stem separation is 64-bit ARM only (StemSeparator.supported); it's ~28 MB per ABI.
            excludes += listOf("lib/armeabi-v7a/libonnxruntime*.so", "lib/x86_64/libonnxruntime*.so")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true // for BuildConfig.DEBUG (debug-only screens and settings)
        prefab = true // native packages from AARs (Oboe)
    }
}

dependencies {
    implementation(project(":dsp"))
    implementation(libs.oboe)
    implementation(libs.onnxruntime)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.kotlinx.coroutines.android)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
    // The Film screen (src/debug).
    debugImplementation(libs.camera.camera2)
    debugImplementation(libs.camera.lifecycle)
    debugImplementation(libs.camera.video)
    debugImplementation(libs.camera.view)
}
