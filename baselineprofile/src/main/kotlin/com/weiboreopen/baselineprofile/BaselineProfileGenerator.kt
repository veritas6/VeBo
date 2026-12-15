package com.weiboreopen.baselineprofile

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {
    @get:Rule
    val rule = BaselineProfileRule()

    private val timeline = OfflineTimeline()

    @Before
    fun resetFixtureState() = timeline.clearData()

    @Test
    fun coldStartupIntoTimeline() {
        rule.collect(packageName = timeline.packageName, includeInStartupProfile = true) {
            pressHome()
            startActivityAndWait()
            timeline.waitUntilRendered()
        }
    }

    @Test
    fun scrollAndSwitchFeeds() {
        rule.collect(packageName = timeline.packageName) {
            startActivityAndWait()
            timeline.waitUntilRendered()
            timeline.scrollDownAndBack()
            timeline.switchGroupsAndTabs()
        }
    }
}

internal class OfflineTimeline {
    val packageName: String =
        InstrumentationRegistry.getArguments().getString("androidx.benchmark.targetPackageName", BENCHMARK_PACKAGE)
    private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

    init {
        check(packageName == BENCHMARK_PACKAGE) { "Benchmark requires the isolated fixture APK." }
    }

    fun clearData() {
        check(device.executeShellCommand("pm clear $packageName").trim() == "Success") {
            "Unable to reset the isolated fixture APK."
        }
    }

    fun warmUp() {
        device.executeShellCommand("am start -W -n $packageName/com.weiboreopen.app.MainActivity")
        waitUntilRendered()
    }

    fun waitUntilRendered() {
        requireNode(By.textContains("模拟性能样本"), "timeline fixture")
    }

    fun scrollDownAndBack() {
        val bounds = feedList().visibleBounds
        val x = bounds.centerX()
        val distance = bounds.height() / SWIPE_DISTANCE_DIVISOR
        val top = bounds.centerY() - distance
        val bottom = bounds.centerY() + distance
        val initial = firstVisibleSample()
        repeat(SCROLL_ROUNDS) { check(device.swipe(x, bottom, x, top, SWIPE_STEPS)) }
        check(device.wait(Until.gone(By.text(initial).pkg(packageName)), UI_TIMEOUT_MS)) {
            "Fixture posts did not move after swiping down."
        }
        repeat(SCROLL_ROUNDS) { check(device.swipe(x, top, x, bottom, SWIPE_STEPS)) }
    }

    private fun firstVisibleSample(): String =
        checkNotNull(
            device.wait(
                { active ->
                    try {
                        active.findObject(By.textContains("模拟性能样本").pkg(packageName))?.text
                    } catch (_: StaleObjectException) {
                        null
                    }
                },
                UI_TIMEOUT_MS,
            ),
        ) { "Could not read a visible fixture post." }

    fun switchGroupsAndTabs() {
        requireNode(By.text("数码研发"), "fixture group").click()
        requireNode(By.textContains("两段 AVC 测试画面"), "group post")
        requireNode(By.text("全部关注"), "all follows group").click()
        waitUntilRendered()
        requireNode(By.text("发现"), "discovery tab").click()
        requireNode(By.text("热搜榜"), "discovery page")
        requireNode(By.text("信息流"), "feed tab").click()
        waitUntilRendered()
    }

    private fun feedList(): UiObject2 =
        checkNotNull(
            device.findObjects(By.scrollable(true).pkg(packageName)).maxByOrNull { node ->
                val bounds = node.visibleBounds
                bounds.width() * bounds.height()
            },
        ) { "Fixture timeline is not scrollable." }

    private fun requireNode(
        selector: BySelector,
        description: String,
    ): UiObject2 =
        checkNotNull(device.wait(Until.findObject(selector.pkg(packageName)), UI_TIMEOUT_MS)) {
            "Could not find $description in the fixture APK."
        }

    private companion object {
        const val BENCHMARK_PACKAGE = "com.weiboreopen.app.benchmark"
        const val UI_TIMEOUT_MS = 15_000L
        const val SCROLL_ROUNDS = 2
        const val SWIPE_DISTANCE_DIVISOR = 3
        const val SWIPE_STEPS = 28
    }
}
