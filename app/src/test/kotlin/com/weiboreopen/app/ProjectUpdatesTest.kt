package com.weiboreopen.app

import com.weiboreopen.app.ui.settings.UpdatePhase
import com.weiboreopen.core.ProjectLinks
import com.weiboreopen.core.ProjectRelease
import com.weiboreopen.core.ReleaseApk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException

class ProjectUpdatesTest {
    private val downloads = FakeReleases()
    private val installer = TestInstaller()
    private val messages = mutableListOf<String>()
    private var visible = true

    private fun CoroutineScope.controller() =
        ProjectUpdates(this, downloads, installer, { messages.add(it) }) { visible }

    private suspend fun ProjectUpdates.await(phase: UpdatePhase) {
        withTimeout(5_000) { ui.first { it.phase == phase } }
    }

    @Test
    fun updateFailuresExplainTheCauseWithoutLeakingResponseDetails() {
        assertEquals(
            "暂无可用发布版本",
            com.weiboreopen.core
                .NoPublishedRelease()
                .updateMessage(),
        )
        assertTrue(
            java.net
                .UnknownHostException()
                .updateMessage()
                .contains("网络连接失败"),
        )
        assertTrue(
            com.weiboreopen.core
                .ReleaseHttpException(403)
                .updateMessage()
                .contains("访问受限"),
        )
        assertTrue(
            com.weiboreopen.core
                .ReleaseHttpException(404)
                .updateMessage()
                .contains("仓库"),
        )
        assertTrue(
            com.weiboreopen.core
                .ReleaseHttpException(429)
                .updateMessage()
                .contains("过于频繁"),
        )
    }

    @Test
    fun manualOnlyAndGrantReturnsToReadyWithoutRefetch() =
        runBlocking {
            val updates = controller()
            assertEquals(0, downloads.requests)
            updates.check()
            updates.check()
            updates.await(UpdatePhase.Available)
            assertEquals(1, downloads.requests)
            updates.download()
            updates.download()
            updates.await(UpdatePhase.Permission)
            updates.authorize()
            assertTrue(installer.openedSettings)
            installer.granted = true
            updates.permissionChanged()
            updates.await(UpdatePhase.Ready)
            assertEquals(0, installer.launches)
            updates.install()
            assertEquals(1, installer.launches)
            assertEquals(1, downloads.fetches)
            updates.dismiss()
            updates.permissionChanged()
            assertEquals(UpdatePhase.Idle, updates.ui.value.phase)
        }

    @Test
    fun failedVerificationCanRetryAndNeverTriggersBackgroundInstall() =
        runBlocking {
            val updates = controller()
            installer.granted = true
            installer.valid = false
            updates.check()
            updates.await(UpdatePhase.Available)
            updates.download()
            updates.await(UpdatePhase.DownloadFailed)
            assertEquals(0, installer.launches)
            visible = false
            installer.valid = true
            updates.download()
            updates.await(UpdatePhase.Ready)
            assertEquals(0, installer.launches)
            visible = true
            updates.install()
            assertEquals(1, installer.launches)
        }

    @Test
    fun foregroundDownloadLaunchesInstallerOnlyAfterVerification() =
        runBlocking {
            val updates = controller()
            installer.granted = true
            updates.check()
            updates.await(UpdatePhase.Available)
            updates.download()
            updates.await(UpdatePhase.Idle)
            assertEquals(1, installer.launches)
        }

    @Test
    fun cancelledTransferCannotResurrectSheet() =
        runBlocking {
            val updates = controller()
            installer.granted = true
            downloads.hold = CompletableDeferred()
            updates.check()
            updates.await(UpdatePhase.Available)
            updates.download()
            withTimeout(5_000) { updates.ui.first { it.downloaded > 0 } }
            updates.dismiss()
            downloads.hold?.complete(Unit)
            assertEquals(UpdatePhase.Idle, updates.ui.value.phase)
            assertEquals(0, installer.launches)
        }

    @Test
    fun errorsOfferReleasesAndCurrentVersionShowsConfirmation() =
        runBlocking {
            val updates = controller()
            downloads.failure = true
            updates.check()
            updates.await(UpdatePhase.Failed)
            assertEquals(ProjectLinks.RELEASES_URL, updates.page)
            assertTrue(messages.single().startsWith("暂时无法检查更新"))
            downloads.failure = false
            downloads.current = true
            updates.check()
            updates.await(UpdatePhase.Current)
            assertTrue(messages.last().contains(BuildConfig.VERSION_NAME))
        }
}

private class FakeReleases : ProjectDownloads {
    var requests = 0
    var fetches = 0
    var failure = false
    var current = false
    var hold: CompletableDeferred<Unit>? = null

    override suspend fun latest(): ProjectRelease? {
        requests++
        if (failure) throw IOException()
        val apk = ReleaseApk("VeBo.apk", "${ProjectLinks.RELEASES_URL}/download/v1/VeBo.apk", 2L, null)
        return if (current) null else ProjectRelease("v1.0.0", "Test", "Offline", ProjectLinks.RELEASES_URL, apk)
    }

    override suspend fun fetch(
        asset: ReleaseApk,
        progress: (Long, Long?) -> Unit,
    ): File {
        fetches++
        progress(1, asset.size)
        hold?.await()
        return File.createTempFile("update-test-", ".apk").apply { deleteOnExit() }
    }
}

private class TestInstaller : UpdateInstaller {
    var valid = true
    var granted = false
    var openedSettings = false
    var launches = 0

    override fun verify(file: File) = valid

    override fun canInstall() = granted

    override fun openPermission(): Boolean {
        openedSettings = true
        return true
    }

    override fun install(file: File): Boolean {
        launches++
        return true
    }
}
