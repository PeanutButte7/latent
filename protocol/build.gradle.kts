plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    api(libs.kotlinx.coroutines.core)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

tasks.test {
    // AwtJpegEncoder uses java.awt; keep it from opening a window server connection.
    systemProperty("java.awt.headless", "true")
    // The tests against the fake camera server wait on real time, so run test classes side by side.
    maxParallelForks = 4
}
