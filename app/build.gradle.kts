import com.android.build.api.variant.BuildConfigField

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.androidx.baselineprofile)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "dev.latent"

    // Compile-time only: current AndroidX requires API 37.1. Runtime behaviour follows targetSdk.
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        applicationId = "io.github.peanutbutte7.latent"
        minSdk = 31
        targetSdk = 36
        versionCode = 1
        versionName = "0.1"
        // The phone and the emulator. Filament's native code is 7 MB for each.
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }

    buildTypes {
        debug {
            buildConfigField("boolean", "DEV_SWITCHES", "true")
        }
        release {
            // Signed with the debug key: the app is personal and never published, and this way every
            // build installs over any other without losing the pairing.
            signingConfig = signingConfigs.getByName("debug")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            buildConfigField("boolean", "DEV_SWITCHES", "false")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// The baseline profile plugin derives these from release: one to measure, one to record the profile
// from. Unlike release they can be driven without a camera and watched over USB.
androidComponents {
    for (buildType in listOf("benchmarkRelease", "nonMinifiedRelease")) {
        onVariants(selector().withBuildType(buildType)) { variant ->
            variant.buildConfigFields?.put("DEV_SWITCHES", BuildConfigField("boolean", "true", null))
        }
    }
    // Only for the phone.
    onVariants(selector().withBuildType("release")) { it.packaging.jniLibs.excludes.add("lib/x86_64/**") }
}

dependencies {
    implementation(project(":protocol"))
    baselineProfile(project(":baselineprofile"))

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.datastore.preferences)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.coil.compose)
    implementation(libs.androidx.exifinterface)
    implementation(libs.androidx.profileinstaller)

    // The model of the camera on Home.
    implementation(libs.filament.android)
    implementation(libs.filament.gltfio)
    implementation(libs.filament.utils)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
