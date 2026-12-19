plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.weiboreopen.core"
    compileSdk = 36
    defaultConfig.minSdk = 33
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    sourceSets.getByName("test").kotlin.srcDir(rootProject.file("core/src/test/property-support"))
}

kotlin.compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)

ksp { arg("room.schemaLocation", file("schemas").path) }

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.runtime)
    implementation(libs.coroutines.android)
    api(libs.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.jsoup)
    api(libs.coil.okhttp)
    implementation(libs.coil.gif)
    api(libs.media3.player)
    implementation(libs.media3.hls)
    implementation(libs.media3.okhttp)
    api(libs.room.runtime)
    ksp(libs.room.compiler)
    lintChecks(libs.compose.lint)
    testImplementation(libs.junit)
    testImplementation(libs.mockwebserver)
}
