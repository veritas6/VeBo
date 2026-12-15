plugins {
    alias(libs.plugins.android.test)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.baselineprofile)
}

android {
    namespace = "com.weiboreopen.baselineprofile"
    compileSdk = 36
    targetProjectPath = ":app"

    defaultConfig {
        minSdk = 33
        targetSdk = 35
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // The designated emulator supports functional smoke tests of the benchmark flows.
        testInstrumentationRunnerArguments["androidx.benchmark.suppressErrors"] = "EMULATOR"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

baselineProfile {
    skipBenchmarksOnEmulator = false
}

kotlin.compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)

dependencies {
    implementation(libs.androidx.test.junit)
    implementation(libs.benchmark.macro)
    implementation(libs.uiautomator)
}

tasks.register("assembleBenchmarkAndroidTest") {
    group = "build"
    description = "Assemble the self-instrumenting macrobenchmark APK."
    dependsOn("assembleBenchmarkRelease")
}
