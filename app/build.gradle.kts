import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import javax.inject.Inject

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.baselineprofile)
}

val appVersion = "0.3.0"
val numericVersion = appVersion.split('.').map(String::toInt)
require(numericVersion.size == 3 && numericVersion.all { it in 0..999 })

android {
    namespace = "com.weiboreopen.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.weiboreopen.app"
        minSdk = 33
        targetSdk = 35
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        versionName = appVersion
        versionCode = numericVersion.fold(0) { code, part -> code * 1000 + part }
        ndk.abiFilters += listOf("arm64-v8a", "x86_64")
    }
    buildFeatures.compose = true
    buildFeatures.buildConfig = true
    packaging.jniLibs.useLegacyPackaging = false
    sourceSets.getByName("debug").assets.srcDir(rootProject.file("fixtures"))
    sourceSets.getByName("test").kotlin.srcDir(rootProject.file("core/src/test/property-support"))
    buildTypes {
        val release = getByName("release")
        release.apply {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        // AndroidX consumes these variants when benchmarking and collecting profiles, respectively.
        for (name in listOf("benchmarkRelease", "nonMinifiedRelease")) {
            create(name) {
                initWith(release)
                applicationIdSuffix = ".benchmark"
                signingConfig = signingConfigs.getByName("debug")
                isDebuggable = false
                matchingFallbacks += "benchmark"
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions.unitTests.isIncludeAndroidResources = true
    testOptions.unitTests.all {
        it.maxHeapSize = "1536m"
        it.systemProperty("com.weiboreopen.test.ephemeralFixtures", "true")
    }
}

val prepareBenchmarkFixtures by tasks.registering(PrepareBenchmarkFixtures::class) {
    fixtures.set(rootProject.layout.projectDirectory.dir("fixtures/sanitized"))
    output.set(layout.buildDirectory.dir("generated/benchmarkFixtures"))
}

val offlineBuildTypes = setOf("benchmarkRelease", "nonMinifiedRelease")
androidComponents {
    // The profile plugin initially copies the release source sets. Replace the fixture stub here.
    finalizeDsl { extension ->
        offlineBuildTypes.forEach { name ->
            extension.sourceSets.getByName(name).apply {
                kotlin.setSrcDirs(listOf("src/debug/kotlin"))
                res.srcDir("src/benchmark/res")
                manifest.srcFile("src/benchmark/AndroidManifest.xml")
            }
        }
    }
    onVariants { variant ->
        if (variant.buildType in offlineBuildTypes) {
            variant.sources.assets
                ?.addGeneratedSourceDirectory(prepareBenchmarkFixtures, PrepareBenchmarkFixtures::output)
        }
    }
}

tasks.register("assembleBenchmark") {
    group = "build"
    description = "Assemble the R8-optimized offline benchmark target."
    dependsOn("assembleBenchmarkRelease")
}

baselineProfile {
    automaticGenerationDuringBuild = false
    mergeIntoMain = true
}

val generatedProfile = layout.projectDirectory.file("src/main/generated/baselineProfiles/baseline-prof.txt")
val checkedInProfile = layout.projectDirectory.file("src/main/baseline-prof.txt")
tasks.register("refreshBaselineProfile") {
    group = "verification"
    description = "Generate profiles on the connected device and refresh the checked-in Baseline Profile."
    dependsOn("generateBaselineProfile")
    inputs.file(generatedProfile)
    outputs.file(checkedInProfile)
    doLast {
        checkedInProfile.asFile.writeText(generatedProfile.asFile.readLines().joinToString("\n", postfix = "\n"))
    }
}

kotlin.compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)

dependencies {
    implementation(project(":core"))
    implementation(platform(libs.compose.bom))
    implementation(libs.activity.compose)
    implementation(libs.browser)
    implementation(libs.compose.material3)
    implementation(libs.coroutines.android)
    implementation(libs.coil.compose)
    implementation(libs.media3.ui)
    implementation(libs.profileinstaller)
    baselineProfile(project(":baselineprofile"))
    lintChecks(libs.compose.lint)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.mockwebserver)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.uiautomator)
    androidTestImplementation("androidx.test:runner:1.5.2")
    androidTestImplementation(libs.mockwebserver)
}

abstract class PrepareBenchmarkFixtures : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val fixtures: DirectoryProperty

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @get:Inject
    abstract val fileSystem: FileSystemOperations

    @TaskAction
    fun prepare() {
        val sanitized = output.dir("sanitized").get().asFile
        fileSystem.sync {
            from(fixtures)
            into(sanitized)
            exclude("friends-1.json")
        }
        val document = JsonSlurper().parse(fixtures.file("friends-1.json").get().asFile, "UTF-8") as Map<*, *>
        val data = document["data"] as Map<*, *>
        val originals = (data["statuses"] as List<*>).map { it as Map<*, *> }
        val templates = originals.filterNot { "ad_marked" in it }
        val lastId = originals.maxOf { (it["id"] as Number).toLong() }
        val postCount = 120
        val synthetic =
            (0 until postCount).map { index ->
                val post = templates[index % templates.size]
                val id = lastId + postCount - index
                val text = "模拟性能样本 $id · " + (post["text_raw"] ?: post["text"])
                post + mapOf("id" to id, "mblogid" to id.toString(), "text_raw" to text)
            }
        val timeline = document + ("data" to (data + ("statuses" to (synthetic + originals))))
        sanitized.resolve("friends-1.json").writeText(JsonOutput.toJson(timeline), Charsets.UTF_8)
    }
}
