import com.android.build.api.variant.BuildConfigField
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.androidx.baselineprofile)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// The key releases are signed with: from keystore.properties at the root of the repository, which git ignores, or from
// the environment. Read through providers, so that the configuration cache notices when either changes.
val keystoreProperties = Properties().apply {
    providers.fileContents(rootProject.layout.projectDirectory.file("keystore.properties")).asText.orNull
        ?.let { load(it.reader()) }
}

fun uploadKey(property: String, variable: String): String? =
    (keystoreProperties.getProperty(property) ?: providers.environmentVariable(variable).orNull)?.takeIf { it.isNotBlank() }

val uploadStoreFile = uploadKey("storeFile", "LATENT_STORE_FILE")
val uploadStorePassword = uploadKey("storePassword", "LATENT_STORE_PASSWORD")
val uploadKeyAlias = uploadKey("keyAlias", "LATENT_KEY_ALIAS")
val uploadKeyPassword = uploadKey("keyPassword", "LATENT_KEY_PASSWORD")
val hasUploadKey = listOf(uploadStoreFile, uploadStorePassword, uploadKeyAlias, uploadKeyPassword).all { it != null }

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
        versionName = "1.0.0"
        // Phones, older small phones with a 32-bit Android, and emulators and Chromebooks. Filament's native code is 5 to
        // 7 MB for each. Google Play sends a phone only its own; an APK carries all three.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
    }

    signingConfigs {
        if (hasUploadKey) {
            create("upload") {
                storeFile = rootProject.file(uploadStoreFile!!)
                storePassword = uploadStorePassword
                keyAlias = uploadKeyAlias
                keyPassword = uploadKeyPassword
            }
        }
    }

    buildTypes {
        debug {
            buildConfigField("boolean", "DEV_SWITCHES", "true")
        }
        release {
            // Without an upload key the debug key does, so that anybody can build and install a release.
            signingConfig = signingConfigs.getByName(if (hasUploadKey) "upload" else "debug")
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
}

// With the task and not while configuring, so that it is said with a configuration cache too, and only for a release.
if (!hasUploadKey) {
    tasks.named { it == "assembleRelease" || it == "bundleRelease" }.configureEach {
        doLast {
            logger.warn(
                "WARNING: this release is signed with the debug key, because keystore.properties or the LATENT_* " +
                    "variables are missing or incomplete. Google Play does not accept it. See docs/PLAY_STORE.md.",
            )
        }
    }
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
