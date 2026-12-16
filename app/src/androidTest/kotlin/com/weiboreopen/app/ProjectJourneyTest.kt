package com.weiboreopen.app

import android.app.Instrumentation
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.weiboreopen.app.design.WeiboDesignTheme
import com.weiboreopen.core.ProjectLinks
import com.weiboreopen.core.fixtureReleaseChecker
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import okio.source
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.InetAddress
import java.time.LocalDate
import java.util.concurrent.TimeUnit

private const val WAIT_MS = 20_000L
private const val CHUNK_BYTES = 1_048_576L
private const val CHUNK_DELAY_MS = 100L
private const val SCROLL_STEPS = 25
private const val SCROLL_INSET_DIVISOR = 4
private const val INSTALL_AGE = 7L * 86_400_000L
private const val DAYS = 3

@RunWith(AndroidJUnit4::class)
class ProjectJourneyTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val directory = File(context.cacheDir, "project-evidence")
    private val apk = File(context.applicationInfo.sourceDir)

    @Test
    fun projectSettingsUseLocalReleaseAndRealArchive() {
        check(Build.MODEL.contains("sdk_gphone") && BuildConfig.DEBUG)
        check(InstrumentationRegistry.getArguments().getString("readOnlyFixture") == "true")
        directory.mkdirs()
        val prefs = context.getSharedPreferences("community_prompt", 0)
        check(!prefs.contains("days") && !prefs.contains("dismissed")) { "Use a fresh read-only AVD" }
        check(!context.packageManager.canRequestPackageInstalls())
        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            val intent =
                Intent(context, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .putExtra("loopback", true)
                    .putExtra("isolated_loopback", true)
            ActivityScenario.launch<MainActivity>(intent).use { scenario ->
                bindSettings(scenario, server.port)
                scrollToBottom()
                node("喜欢 VeBo 吗？")
                capture("invite")
                node("关于与帮助").click()
                node("在 GitHub 上支持 VeBo")
                capture("about")
                verifyExternalLink()
                assertEquals(0, server.requestCount)
                exerciseDownload(server)
                assertEquals(2, server.requestCount)
                assertEquals("/repos/veritas6/VeBo/releases/latest", server.takeRequest().path)
                assertEquals("/veritas6/VeBo/releases/download/v9.0.0/VeBo.apk", server.takeRequest().path)
            }
        }
    }

    private fun bindSettings(
        scenario: ActivityScenario<MainActivity>,
        port: Int,
    ) {
        lateinit var model: WeiboAppViewModel
        scenario.onActivity { model = ViewModelProvider(it)[WeiboAppViewModel::class.java] }
        val source = runBlocking { withTimeout(WAIT_MS) { model.source.filterNotNull().first() } }
        check(!model.state.value.online && model.fixtureOrigin != null)
        scenario.onActivity { activity ->
            activity.projectModel.downloads = GitHubDownloads(context) { fixtureReleaseChecker(port) }
            val today = LocalDate.now()
            repeat(DAYS) { activity.projectModel.communityPrompt.record(today.minusDays(2L - it), INSTALL_AGE) }
            val workspace = AppWorkspace(source, model, SnackbarHostState(), activity) {}
            activity.setContent {
                WeiboDesignTheme(false) {
                    CompositionLocalProvider(LocalAppWorkspace provides workspace) {
                        Box(Modifier.systemBarsPadding()) {
                            SettingsPane(M0State(online = false, hasFixtures = true, loggedIn = true), onBack = {}) {}
                        }
                    }
                }
            }
        }
    }

    private fun verifyExternalLink() {
        val filter =
            IntentFilter(Intent.ACTION_VIEW).apply {
                addDataScheme("https")
                addDataAuthority("github.com", null)
                addDataPath("/veritas6/VeBo", android.os.PatternMatcher.PATTERN_LITERAL)
            }
        val monitor = instrumentation.addMonitor(filter, Instrumentation.ActivityResult(0, null), true)
        try {
            node("在 GitHub 上支持 VeBo").click()
            device.waitForIdle()
            assertEquals(1, monitor.hits)
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }

    private fun exerciseDownload(server: MockWebServer) {
        val url = "${ProjectLinks.RELEASES_URL}/download/v9.0.0/VeBo.apk"
        val metadata =
            """{"tag_name":"v9.0.0","body":"本地模拟版本，仅供验收。",
                "assets":[{"name":"VeBo.apk","size":${apk.length()},"browser_download_url":"$url"}]}"""
        server.enqueue(MockResponse().setBody(metadata))
        server.enqueue(
            MockResponse()
                .setBody(
                    Buffer().apply { apk.source().use { writeAll(it) } },
                ).throttleBody(CHUNK_BYTES, CHUNK_DELAY_MS, TimeUnit.MILLISECONDS),
        )
        node("检查更新").click()
        node("直接下载更新")
        capture("available")
        node("直接下载更新").click()
        node("取消下载")
        capture("downloading")
        node("前往系统授权")
        capture("permission")
        node("前往系统授权").click()
        check(device.wait(Until.hasObject(By.pkg("com.android.settings")), WAIT_MS))
        capture("permission-system")
        val mode = "appops set ${BuildConfig.APPLICATION_ID} REQUEST_INSTALL_PACKAGES"
        // Revoking this app-op kills the target UID. The host restores it after instrumentation exits.
        device.executeShellCommand("$mode allow")
        device.pressBack()
        node("立即安装")
        capture("ready")
        node("立即安装").click()
        check(
            device.wait(Until.hasObject(By.pkg("com.google.android.packageinstaller")), WAIT_MS) ||
                device.hasObject(By.pkg("com.android.packageinstaller")),
        )
        capture("installer")
        device.pressBack()
        node("检查更新")
        device.pressBack()
        scrollToBottom()
        node("关于与帮助")
        check(!device.hasObject(By.text("喜欢 VeBo 吗？")))
        check(context.getSharedPreferences("community_prompt", 0).getBoolean("dismissed", false))
        capture("dismissed")
    }

    private fun scrollToBottom() {
        device.waitForIdle()
        repeat(2) {
            val x = device.displayWidth / 2
            val inset = device.displayHeight / SCROLL_INSET_DIVISOR
            device.swipe(x, device.displayHeight - inset, x, inset, SCROLL_STEPS)
            device.waitForIdle()
        }
    }

    private fun node(label: String) =
        checkNotNull(device.wait(Until.findObject(By.text(label)), WAIT_MS)) { "Missing $label" }

    private fun capture(name: String) {
        device.waitForIdle()
        device.dumpWindowHierarchy(File(directory, "$name.xml"))
        check(device.takeScreenshot(File(directory, "$name.png")))
    }
}
