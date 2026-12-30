plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.android.test) apply false
    alias(libs.plugins.baselineprofile) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.ktlint) apply false
    alias(libs.plugins.detekt) apply false
}

subprojects {
    apply(plugin = "org.jlleitschuh.gradle.ktlint")
    apply(plugin = "io.gitlab.arturbosch.detekt")
    configure<io.gitlab.arturbosch.detekt.extensions.DetektExtension> {
        buildUponDefaultConfig = true
        config.setFrom(rootProject.file("config/detekt/detekt.yml"))
        source.setFrom(file("src"))
    }
}

// Only the profile collection and benchmark APKs consume this release-based library variant.
project(":core") {
    pluginManager.withPlugin("com.android.library") {
        extensions.configure<com.android.build.api.dsl.LibraryExtension> {
            buildTypes.create("benchmark") { initWith(buildTypes.getByName("release")) }
        }
        extensions.configure<com.android.build.api.variant.LibraryAndroidComponentsExtension> {
            finalizeDsl { it.sourceSets.getByName("benchmark").kotlin.srcDir("src/debug/kotlin") }
        }
    }
}

val checkGuardrails by tasks.registering(Exec::class) {
    group = "verification"
    commandLine(providers.environmentVariable("PYTHON").getOrElse("python"), "scripts/check_guardrails.py")
}

val testGuardrails by tasks.registering(Exec::class) {
    group = "verification"
    commandLine(providers.environmentVariable("PYTHON").getOrElse("python"), "-B", "-m", "unittest", "discover", "-s", "scripts", "-p", "test_check_guardrails.py")
}

val pbtCaseSeed = providers.environmentVariable("VEBO_PBT_CASE_SEED")
subprojects {
    tasks.withType<Test>().configureEach {
        inputs.property("pbtCaseSeed", pbtCaseSeed.orElse(""))
    }
}

val checkNoPbtSeedReplay by tasks.registering {
    group = "verification"
    doLast {
        check(pbtCaseSeed.orNull.isNullOrBlank()) {
            "Unset VEBO_PBT_CASE_SEED before verifyGate. Use :core:testDebugUnitTest or :app:testDebugUnitTest for replay."
        }
    }
}

tasks.register("verifyGate") {
    dependsOn(checkNoPbtSeedReplay)
    group = "verification"
    dependsOn(checkGuardrails, testGuardrails, ":app:assembleDebug", ":baselineprofile:ktlintCheck", ":baselineprofile:detekt")
    for (module in listOf("app", "core")) {
        dependsOn(listOf("ktlintCheck", "detekt", "lintDebug", "testDebugUnitTest").map { ":$module:$it" })
    }
}

val testUiJourneyHarness by tasks.registering(Exec::class) {
    group = "verification"
    commandLine(providers.environmentVariable("PYTHON").getOrElse("python"), "-B", "-m", "unittest", "discover", "-s", "scripts", "-p", "test_verify_ui_journeys.py")
}

val testEmulatorMatrixHarness by tasks.registering(Exec::class) {
    group = "verification"
    commandLine(providers.environmentVariable("PYTHON").getOrElse("python"), "-B", "-m", "unittest", "discover", "-s", "scripts", "-p", "test_verify_emulator_matrix.py")
}

tasks.named("verifyGate") { dependsOn(testUiJourneyHarness, testEmulatorMatrixHarness) }

tasks.register<Exec>("verifyUiJourneys") {
    group = "verification"
    description = "Run phone UI journeys on the installed Debug app, using the dedicated fixture emulator."
    dependsOn(testUiJourneyHarness)
    commandLine(providers.environmentVariable("PYTHON").getOrElse("python"), "-B", "scripts/verify_ui_journeys.py")
}
