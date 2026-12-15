package com.weiboreopen.baselineprofile

import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StartupBenchmarks {
    @get:Rule
    val rule = MacrobenchmarkRule()

    private val timeline = OfflineTimeline()

    @Before
    fun prepareCachedFeed() {
        timeline.clearData()
        timeline.warmUp()
    }

    @Test
    fun coldStartupWithoutPrecompilation() = coldStartup(CompilationMode.None())

    @Test
    fun coldStartupWithBaselineProfile() = coldStartup(CompilationMode.Partial(BaselineProfileMode.Require))

    @Test
    fun timelineFramesWithoutPrecompilation() = timelineFrames(CompilationMode.None())

    @Test
    fun timelineFramesWithBaselineProfile() = timelineFrames(CompilationMode.Partial(BaselineProfileMode.Require))

    private fun coldStartup(compilationMode: CompilationMode) =
        rule.measureRepeated(
            packageName = timeline.packageName,
            metrics = listOf(StartupTimingMetric()),
            compilationMode = compilationMode,
            startupMode = StartupMode.COLD,
            iterations = ITERATIONS,
            setupBlock = { pressHome() },
        ) {
            startActivityAndWait()
            timeline.waitUntilRendered()
        }

    private fun timelineFrames(compilationMode: CompilationMode) =
        rule.measureRepeated(
            packageName = timeline.packageName,
            metrics = listOf(FrameTimingMetric()),
            compilationMode = compilationMode,
            iterations = ITERATIONS,
            setupBlock = {
                killProcess()
                startActivityAndWait()
                timeline.waitUntilRendered()
            },
        ) {
            timeline.scrollDownAndBack()
        }

    private companion object {
        const val ITERATIONS = 8
    }
}
