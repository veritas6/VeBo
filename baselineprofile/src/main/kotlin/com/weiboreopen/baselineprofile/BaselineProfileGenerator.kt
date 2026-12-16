package com.weiboreopen.baselineprofile

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Direction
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
            timeline.swipeBetweenTabs()
            timeline.openDetailAndSwipeBack()
            timeline.openImageAndDismiss()
            timeline.openAndCloseGroupPicker()
            timeline.switchGroupsAndTabs()
            timeline.scrollDownAndBack()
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

    fun swipeBetweenTabs() {
        swipeHorizontally(toRight = false, insetDivisor = SWIPE_DISTANCE_DIVISOR)
        requireNode(By.text("私信"), "message inbox")
        swipeHorizontally(toRight = true, insetDivisor = SWIPE_DISTANCE_DIVISOR)
        waitUntilGone(By.text("私信"), "message inbox")
        waitUntilRendered()
    }

    fun openDetailAndSwipeBack() {
        // The middle of a wrapped post can land on its topic link. The synthetic prefix is plain text.
        val body = requireNode(By.textContains("模拟性能样本"), "fixture post").visibleBounds
        val inset = minOf(body.width(), body.height()) / SWIPE_INSET_DIVISOR
        check(device.click(body.left + inset, body.top + inset))
        requireNode(By.text("微博正文"), "post detail")
        swipeHorizontally(toRight = true)
        waitUntilGone(By.text("微博正文"), "post detail")
        waitUntilRendered()
    }

    fun openImageAndDismiss() {
        requireNode(By.desc("查看图片 1"), "fixture thumbnail").click()
        requireNode(By.desc("更多图片选项"), "image viewer")
        val x = device.displayWidth / 2
        val height = device.displayHeight
        check(device.swipe(x, height / 2, x, height - height / SWIPE_INSET_DIVISOR, SWIPE_STEPS))
        waitUntilGone(By.desc("全屏图片"), "fullscreen image")
        waitUntilGone(By.desc("更多图片选项"), "image viewer")
        waitUntilRendered()
    }

    fun openAndCloseGroupPicker() {
        openGroupPicker("全部关注")
        requireNode(By.desc("关闭分组列表"), "close group picker").click()
        waitUntilGone(By.desc("信息流选择面板"), "group picker")
        waitUntilRendered()
    }

    fun switchGroupsAndTabs() {
        selectGroup("全部关注", "数码研发")
        requireNode(By.textContains("两段 AVC 测试画面"), "group post")
        selectGroup("数码研发", "全部关注")
        waitUntilRendered()
        requireNode(By.text("热门"), "discovery tab").click()
        requireNode(By.text("热搜榜"), "discovery page")
        requireNode(By.text("微博"), "feed tab").click()
        waitUntilRendered()
    }

    private fun openGroupPicker(current: String) {
        requireNode(By.text("$current ▾"), "current group").click()
        requireNode(By.desc("信息流选择面板"), "group picker")
    }

    private fun selectGroup(
        current: String,
        target: String,
    ) {
        openGroupPicker(current)
        // The sheet opens at the selected row. The first system group may be above the viewport.
        if (target == "全部关注" && !device.hasObject(By.text(target).pkg(packageName))) {
            val sheet = requireNode(By.desc("信息流选择面板"), "group picker")
            checkNotNull(sheet.findObject(By.scrollable(true))).scroll(Direction.UP, 1f)
        }
        requireNode(By.text(target), "group option $target").click()
        waitUntilGone(By.desc("信息流选择面板"), "group picker")
        requireNode(By.text("$target ▾"), "selected group")
    }

    private fun swipeHorizontally(
        toRight: Boolean,
        insetDivisor: Int = SWIPE_INSET_DIVISOR,
    ) {
        val width = device.displayWidth
        val left = width / insetDivisor
        val right = width - left
        val y = device.displayHeight / 2
        val start = if (toRight) left else right
        check(device.swipe(start, y, width - start, y, SWIPE_STEPS))
    }

    private fun waitUntilGone(
        selector: BySelector,
        description: String,
    ) {
        check(device.wait(Until.gone(selector.pkg(packageName)), UI_TIMEOUT_MS)) {
            "Still showing $description in the fixture APK."
        }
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
        const val SWIPE_INSET_DIVISOR = 4
        const val SWIPE_STEPS = 28
    }
}
