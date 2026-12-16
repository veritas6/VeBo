package com.weiboreopen.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

private const val CONNECT_SECONDS = 8L
private const val CHECK_SECONDS = 15L
private const val DOWNLOAD_SECONDS = 30L
private const val REDIRECT_LIMIT = 5
private const val MAX_METADATA_BYTES = 2L * 1024 * 1024
private const val MAX_APK_BYTES = 256L * 1024 * 1024
private val redirects = setOf(301, 302, 303, 307, 308)
private val updateLock = Mutex()

class ReleaseHttpException(
    val status: Int,
) : IOException("GitHub HTTP $status")

class NoPublishedRelease : IOException("No published release")

class GitHubReleaseChecker internal constructor(
    transport: Interceptor?,
) {
    constructor() : this(null)

    private val client =
        OkHttpClient
            .Builder()
            .cookieJar(CookieJar.NO_COOKIES)
            .connectTimeout(CONNECT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(CHECK_SECONDS, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .apply { transport?.let(::addInterceptor) }
            .build()
    private val downloads = client.newBuilder().readTimeout(DOWNLOAD_SECONDS, TimeUnit.SECONDS).build()

    suspend fun check(
        currentVersion: String,
        supportedAbis: List<String>,
    ): ProjectRelease? =
        withContext(Dispatchers.IO) {
            val request = request(ProjectLinks.RELEASES_API_URL, currentVersion, "application/vnd.github+json")
            val json =
                try {
                    client.fetch(request) { it.metadata() }
                } catch (error: ReleaseHttpException) {
                    if (error.status != HttpURLConnection.HTTP_NOT_FOUND) throw error
                    val url = ProjectLinks.RELEASES_API_URL.removeSuffix("/releases/latest")
                    val repository = request.newBuilder().url(url).build()
                    client.fetch(repository) { validateRepository(it.metadata()) }
                    throw NoPublishedRelease()
                }
            parseRelease(json, currentVersion, supportedAbis)
        }

    suspend fun download(
        asset: ReleaseApk,
        versionName: String,
        directory: File,
        onProgress: (Long, Long?) -> Unit,
    ): File =
        withContext(Dispatchers.IO) {
            if (!asset.isCandidate()) throw IOException("Invalid release asset")
            asset.size?.let(::validateSize)
            val request = request(asset.url, versionName, "application/octet-stream")
            updateLock.withLock {
                prepareDirectory(directory)
                val part = File.createTempFile("update-", ".part", directory)
                try {
                    downloads.fetch(request) { body -> body.writeVerified(part, asset, onProgress) }
                    ensureActive()
                    val target = File(directory, asset.name)
                    Files.move(part.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE).toFile()
                } finally {
                    Files.deleteIfExists(part.toPath())
                }
            }
        }

    private fun request(
        url: String,
        version: String,
        accept: String,
    ): Request {
        if (version.any { it !in '!'..'~' }) throw IOException("Invalid version header")
        return Request
            .Builder()
            .url(url.toHttpUrl())
            .header("User-Agent", "VeBo/$version")
            .header("Accept", accept)
            .build()
    }
}

private suspend fun <T : Any> OkHttpClient.fetch(
    initial: Request,
    read: (ResponseBody) -> T,
): T {
    var request = initial
    repeat(REDIRECT_LIMIT + 1) {
        val result =
            newCall(request).readResponse { response ->
                when (response.code) {
                    HttpURLConnection.HTTP_OK -> read(response.releaseBody())
                    in redirects -> {
                        val url = request.url.releaseRedirect(response.header("Location"))
                        request = request.newBuilder().url(url).build()
                        null
                    }
                    else -> throw ReleaseHttpException(response.code)
                }
            }
        if (result != null) return result
    }
    throw IOException("Too many release redirects")
}

private fun ResponseBody.metadata(): String {
    if (source().request(MAX_METADATA_BYTES + 1)) throw IOException("GitHub metadata too large")
    return string()
}

private fun Response.releaseBody(): ResponseBody = body ?: throw IOException("Empty GitHub response")

// Keep cancellation attached through the last blocking read, including a stalled response body.
private suspend fun <T> Call.readResponse(read: (Response) -> T): T =
    suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        continuation.resumeWith(runCatching { execute().use(read) })
    }

private fun prepareDirectory(directory: File) {
    Files.createDirectories(directory.toPath())
    val files = directory.listFiles() ?: throw IOException("Cannot list updates directory")
    files.filter { it.isFile }.forEach { Files.delete(it.toPath()) }
}

private fun validateSize(size: Long) {
    if (size !in 1..MAX_APK_BYTES) throw IOException("Invalid APK size")
}

private fun ResponseBody.writeVerified(
    part: File,
    asset: ReleaseApk,
    onProgress: (Long, Long?) -> Unit,
) {
    val total = expectedLength(asset.size)
    val digest = MessageDigest.getInstance("SHA-256")
    val done = copyToPart(part, total, digest, onProgress)
    validateSize(done)
    if (total != null && done != total) throw IOException("Incomplete APK")
    val actual = digest.digest().joinToString("") { "%02x".format(it) }
    if (asset.digest != null && !asset.digest.equals("sha256:$actual", ignoreCase = true)) {
        throw IOException("APK digest mismatch")
    }
}

private fun ResponseBody.expectedLength(size: Long?): Long? {
    val length = contentLength().takeIf { it >= 0 }?.also(::validateSize)
    if (length != null && size != null && length != size) throw IOException("APK size mismatch")
    return size ?: length
}

private fun ResponseBody.copyToPart(
    part: File,
    total: Long?,
    digest: MessageDigest,
    onProgress: (Long, Long?) -> Unit,
): Long {
    val input = byteStream()
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    var done = 0L
    part.outputStream().buffered().use { output ->
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            done += count
            if (done > (total ?: MAX_APK_BYTES)) throw IOException("APK exceeds expected size")
            digest.update(buffer, 0, count)
            output.write(buffer, 0, count)
            onProgress(done, total)
        }
    }
    return done
}
