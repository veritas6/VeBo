package com.weiboreopen.app

import android.content.Context
import android.os.Build
import com.weiboreopen.app.ui.settings.ProjectUi
import com.weiboreopen.app.ui.settings.UpdatePhase
import com.weiboreopen.core.GitHubReleaseChecker
import com.weiboreopen.core.ProjectLinks
import com.weiboreopen.core.ProjectRelease
import com.weiboreopen.core.ReleaseApk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.SocketException
import java.net.UnknownHostException

private const val TOO_MANY_REQUESTS = 429

internal fun IOException.updateMessage(): String =
    when (this) {
        is com.weiboreopen.core.NoPublishedRelease -> "暂无可用发布版本"
        is com.weiboreopen.core.ReleaseHttpException ->
            when (status) {
                HttpURLConnection.HTTP_UNAUTHORIZED, HttpURLConnection.HTTP_FORBIDDEN -> "GitHub 访问受限，请稍后重试"
                HttpURLConnection.HTTP_NOT_FOUND -> "仓库未公开或无法访问"
                TOO_MANY_REQUESTS -> "检查更新过于频繁，请稍后重试"
                else -> "GitHub 暂时无法提供更新信息"
            }
        is UnknownHostException, is SocketException, is InterruptedIOException -> "网络连接失败，请检查网络后重试"
        is javax.net.ssl.SSLException -> "无法与 GitHub 建立安全连接"
        else -> "暂时无法检查更新，请稍后重试"
    }

internal interface ProjectDownloads {
    suspend fun latest(): ProjectRelease?

    suspend fun fetch(
        asset: ReleaseApk,
        progress: (Long, Long?) -> Unit,
    ): File
}

internal class GitHubDownloads(
    private val context: Context,
    checkerFactory: () -> GitHubReleaseChecker = { GitHubReleaseChecker() },
) : ProjectDownloads {
    private val checker by lazy(checkerFactory)

    override suspend fun latest(): ProjectRelease? =
        checker.check(BuildConfig.VERSION_NAME, Build.SUPPORTED_ABIS.toList())

    override suspend fun fetch(
        asset: ReleaseApk,
        progress: (Long, Long?) -> Unit,
    ): File = checker.download(asset, BuildConfig.VERSION_NAME, File(context.cacheDir, "updates"), progress)
}

internal class ProjectUpdates(
    private val scope: CoroutineScope,
    private val downloads: ProjectDownloads,
    private val installer: UpdateInstaller,
    private val notice: (String) -> Unit,
    private val foreground: () -> Boolean,
) {
    private var job: Job? = null
    private var release: ProjectRelease? = null
    private var verified: File? = null
    private val state = MutableStateFlow(ProjectUi())
    val ui = state.asStateFlow()
    val page: String get() = release?.pageUrl ?: ProjectLinks.RELEASES_URL

    fun check() {
        if (state.value.phase !in listOf(UpdatePhase.Idle, UpdatePhase.Current, UpdatePhase.Failed)) return
        state.value = ProjectUi(phase = UpdatePhase.Checking)
        job =
            scope.launch {
                try {
                    val next = withContext(Dispatchers.IO) { downloads.latest() }
                    release = next
                    if (next == null) {
                        state.value = ProjectUi(phase = UpdatePhase.Current)
                        if (foreground()) notice("当前已是最新版本（v${BuildConfig.VERSION_NAME}）")
                    } else {
                        state.value =
                            ProjectUi(
                                phase = UpdatePhase.Available,
                                version = next.version,
                                notes = next.notes.ifBlank { next.name },
                                hasApk = next.apk != null,
                                total = next.apk?.size,
                            )
                    }
                } catch (error: IOException) {
                    currentCoroutineContext().ensureActive()
                    val message = error.updateMessage()
                    state.value = ProjectUi(phase = UpdatePhase.Failed, reason = message)
                    if (foreground()) notice(message)
                }
            }
    }

    fun download() {
        val asset = release?.apk ?: return
        if (state.value.phase !in listOf(UpdatePhase.Available, UpdatePhase.DownloadFailed)) return
        state.update { it.copy(phase = UpdatePhase.Downloading, downloaded = 0, reason = "") }
        job =
            scope.launch {
                try {
                    val file = withContext(Dispatchers.IO) { downloadLock.withLock { fetchAndVerify(asset) } }
                    if (file == null) {
                        fail("安装包损坏、包名或签名不匹配，请检查安装来源")
                    } else {
                        verified = file
                        permissionChanged()
                        if (state.value.phase == UpdatePhase.Ready && foreground()) install()
                    }
                } catch (_: IOException) {
                    currentCoroutineContext().ensureActive()
                    fail("下载中断或文件校验失败，请检查网络和可用空间后重试")
                }
            }
    }

    private suspend fun fetchAndVerify(asset: ReleaseApk): File? {
        val owner = currentCoroutineContext()
        val file =
            downloads.fetch(asset) { bytes, total ->
                state.update {
                    if (owner[Job]?.isActive == true && it.phase == UpdatePhase.Downloading) {
                        it.copy(downloaded = bytes, total = total ?: asset.size)
                    } else {
                        it
                    }
                }
            }
        if (installer.verify(file)) return file
        file.delete()
        return null
    }

    private fun fail(reason: String) {
        verified = null
        state.update { it.copy(phase = UpdatePhase.DownloadFailed, reason = reason) }
    }

    fun permissionChanged() {
        if (verified != null) {
            val phase = if (installer.canInstall()) UpdatePhase.Ready else UpdatePhase.Permission
            state.update { it.copy(phase = phase) }
        }
    }

    fun authorize() {
        if (state.value.phase == UpdatePhase.Permission && !installer.openPermission()) {
            notice("无法打开授权页面，请在系统设置中允许 VeBo 安装未知应用")
        }
    }

    fun install() {
        val file = verified ?: return
        permissionChanged()
        if (state.value.phase != UpdatePhase.Ready) return
        if (installer.install(file)) {
            dismiss()
        } else {
            fail("无法打开安装包，请重新下载或从 Releases 页面安装")
        }
    }

    fun dismiss() {
        job?.cancel()
        release = null
        verified = null
        state.value = ProjectUi()
    }
}

private val downloadLock = Mutex()

internal interface UpdateInstaller {
    fun verify(file: File): Boolean

    fun canInstall(): Boolean

    fun openPermission(): Boolean

    fun install(file: File): Boolean
}
