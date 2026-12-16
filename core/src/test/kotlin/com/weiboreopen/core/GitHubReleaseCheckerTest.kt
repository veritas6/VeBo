package com.weiboreopen.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Interceptor
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

class GitHubReleaseCheckerTest {
    @get:Rule
    val folder = TemporaryFolder()
    private val server = MockWebServer()
    private val page = "https://github.com/veritas6/VeBo/releases/tag/v1.10.0"
    private val base = "https://github.com/veritas6/VeBo/releases/download/v1.10.0"
    private val asset = ReleaseApk("demo.apk", "$base/demo.apk", null, null)
    private val requests = mutableListOf<String>()
    private val checker =
        GitHubReleaseChecker(
            Interceptor { chain ->
                val request = chain.request()
                requests.add(request.url.toString())
                chain.proceed(request.newBuilder().url(server.url(request.url.encodedPath)).build())
            },
        )

    @Test
    fun distinguishesMissingReleaseFromHiddenRepository() =
        runBlocking {
            server.enqueue(MockResponse().setResponseCode(404))
            server.enqueue(MockResponse().setBody("""{"full_name":"veritas6/VeBo"}"""))
            val missing = runCatching { checker.check("0.1.0", emptyList()) }.exceptionOrNull()
            assertTrue(missing is NoPublishedRelease)
            assertEquals("https://api.github.com/repos/veritas6/VeBo", requests.last())
            for (status in listOf(403, 404, 429, 503)) {
                if (status == 404) server.enqueue(MockResponse().setResponseCode(404))
                server.enqueue(MockResponse().setResponseCode(status))
                val error = runCatching { checker.check("0.1.0", emptyList()) }.exceptionOrNull()
                assertEquals(status, (error as ReleaseHttpException).status)
            }
            assertEquals(7, requests.size)
        }

    @After
    fun closeServer() = server.shutdown()

    @Test
    fun `compares numeric versions and skips nonstable or already installed releases`() =
        runBlocking {
            server.enqueue(release())
            val update = checkNotNull(checker.check("V1.9.99+local", emptyList()))
            assertEquals("1.10.0", update.version)
            assertEquals("Title", update.name)
            assertEquals("Notes", update.notes)
            assertEquals(page, update.pageUrl)
            assertNull(update.apk)
            server.enqueue(release(tag = "V1.10.0+ci"))
            assertNull(checker.check("1.10.0+other", emptyList()))
            server.enqueue(release())
            assertNull(checker.check("2.0.0", emptyList()))
            server.enqueue(release())
            assertTrue(checker.check("1.10.0-rc.1", emptyList()) != null)
            val hidden = listOf(release("v2.0.0-beta"), release(flag = "draft"), release(flag = "prerelease"))
            for (ignored in hidden) {
                server.enqueue(ignored)
                assertNull(checker.check("1.0.0", emptyList()))
            }
        }

    @Test
    fun `prefers supported ABI order then universal then a sole unspecified apk`() =
        runBlocking {
            val arm = "VeBo-arm64-v8a.apk"
            val x64 = "VeBo-x86_64.apk"
            val universal = "VeBo-universal.apk"
            val unsigned = "VeBo-arm64-v8a-unsigned.apk"
            val other = "VeBo.apk"
            assertEquals(arm, pick(unsigned, universal, x64, arm)?.name)
            assertEquals(x64, pick(universal, arm, x64, abis = listOf("x86_64"))?.name)
            assertEquals(universal, pick(x64, universal, abis = listOf("arm64-v8a"))?.name)
            assertEquals(other, pick(unsigned, "source.zip", other)?.name)
            assertNull(pick(x64, abis = listOf("x86")))
            assertNull(pick("VeBo-armeabi-v7a.apk"))
            assertNull(pick(other, "second.apk"))
            assertNull(pick(unsigned))
        }

    @Test
    fun `invalid release or HTTP error differs from no update and untrusted links are never returned`() =
        runBlocking {
            for (response in listOf(MockResponse().setResponseCode(403), MockResponse().setBody("{"), release("bad"))) {
                server.enqueue(response)
                expectIo { checker.check("1.0.0", emptyList()) }
            }
            val outside = page.replace("VeBo/", "VeBo-fork/")
            server.enqueue(release(pageUrl = outside, assets = apk("test.apk", "https://example.org/test.apk")))
            val update = checkNotNull(checker.check("1.0.0", emptyList()))
            assertEquals(ProjectLinks.RELEASES_URL, update.pageUrl)
            assertNull(update.apk)
        }

    @Test
    fun `only project downloads start and every redirect is checked before sending`() =
        runBlocking {
            val invalid =
                listOf(
                    "http://github.com/a",
                    "https://evilgithubusercontent.com/a",
                    "https://github.com.example.org/a",
                    "https://github.com:8443/a",
                    "https://u@github.com/a",
                    "https://@github.com/a",
                    "//example.org/a",
                )
            val outside =
                listOf(
                    asset.url.replace("VeBo/", "fork/"),
                    asset.url.replace("https://", "http://"),
                    asset.url.replace("github.com", "github.com:8443"),
                    asset.url.replace("github.com", "@github.com"),
                    asset.url.replace("github.com", "account@github.com"),
                    asset.url.replace("demo.apk", "..%2Fdemo.apk"),
                    page,
                    "https://a.githubusercontent.com/x",
                )
            for (url in invalid + outside) {
                expectIo { download(asset.copy(url = url)) }
            }
            assertTrue(requests.isEmpty())
            for (url in invalid) {
                server.enqueue(redirect("https://release-assets.githubusercontent.com/a"))
                server.enqueue(redirect(url))
                expectIo { download() }
            }
            assertEquals(invalid.size * 2, server.requestCount)
            assertClean()
        }

    @Test
    fun `streams verified apk without retaining cookies or sending device details`() =
        runBlocking {
            val digest = "sha256:ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
            val json = apk(asset.name).dropLast(1) + """, "size":3,"digest":"$digest"}"""
            server.enqueue(release(assets = json))
            val apk = checkNotNull(checker.check("1.0.0", listOf("arm64-v8a"))?.apk)
            assertEquals(asset.copy(size = 3L, digest = digest), apk)
            folder.newFile("old.apk")
            folder.newFile("stale.part")
            server.enqueue(redirect("/second").addHeader("Set-Cookie", "fixture=local; Path=/"))
            server.enqueue(redirect("https://release-assets.githubusercontent.com/object?key=value"))
            server.enqueue(MockResponse().setChunkedBody("abc", 1))
            val progress = mutableListOf<Pair<Long, Long?>>()
            val file =
                checker.download(apk, "1.0.0", folder.root) { done, total ->
                    assertFalse(File(folder.root, apk.name).exists())
                    progress.add(done to total)
                }
            assertEquals("abc", file.readText())
            assertEquals(listOf(file), folder.root.listFiles()?.toList())
            assertEquals(3L to 3L, progress.last())
            assertTrue(ProjectLinks.enabled)
            assertEquals("https://api.github.com/repos/veritas6/VeBo/releases/latest", requests.first())
            assertEquals("https://release-assets.githubusercontent.com/object?key=value", requests.last())
            repeat(4) { index ->
                val request = checkNotNull(server.takeRequest(1, TimeUnit.SECONDS))
                assertEquals("VeBo/1.0.0", request.getHeader("User-Agent"))
                val accept = if (index == 0) "application/vnd.github+json" else "application/octet-stream"
                assertEquals(accept, request.getHeader("Accept"))
                val allowed = setOf("Host", "Connection", "Accept-Encoding", "User-Agent", "Accept")
                assertTrue(allowed.containsAll(request.headers.names()))
            }
        }

    @Test
    fun `rejects size and digest mismatch truncated body and oversized declarations without leftovers`() =
        runBlocking {
            expectIo { download(asset.copy(size = Long.MAX_VALUE)) }
            expectIo { download(asset.copy(name = "../outside.apk")) }
            assertTrue(requests.isEmpty())
            server.enqueue(MockResponse().setBody("abc"))
            expectIo { download(asset.copy(size = 4)) }
            assertClean()
            server.enqueue(MockResponse().setHeader("Content-Length", Long.MAX_VALUE))
            expectIo { download() }
            assertClean()
            val wrongDigest = asset.copy(digest = "sha256:" + "0".repeat(64))
            for (bad in listOf(asset.copy(size = 2), asset.copy(size = 4), wrongDigest)) {
                server.enqueue(MockResponse().setChunkedBody("abc", 1))
                expectIo { download(bad) }
                assertClean()
            }
            server.enqueue(MockResponse().setBody("abc").setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
            expectIo { download() }
            assertClean()
        }

    @Test
    fun `unknown total streams to disk and a redirect loop stops without publishing another apk`() =
        runBlocking {
            server.enqueue(MockResponse().setChunkedBody("abc", 1))
            val progress = mutableListOf<Pair<Long, Long?>>()
            val file = checker.download(asset, "1.0.0", folder.root) { n, total -> progress.add(n to total) }
            assertTrue(file.isFile)
            assertEquals(3L to null, progress.last())
            repeat(6) { server.enqueue(redirect(asset.url)) }
            expectIo { download() }
            assertEquals(7, server.requestCount)
            assertClean()
        }

    @Test
    fun `cancelling during blocked read cancels call promptly and removes partial file`() =
        runBlocking {
            server.enqueue(MockResponse().setBody("abcdef").throttleBody(1, 4, TimeUnit.SECONDS))
            val started = CompletableDeferred<Unit>()
            val task =
                async {
                    checker.download(asset, "1.0.0", folder.root) { n, _ ->
                        if (n > 0) started.complete(Unit)
                    }
                }
            withTimeout(2000) { started.await() }
            withTimeout(1500) { task.cancelAndJoin() }
            assertClean()
        }

    private suspend fun pick(
        vararg names: String,
        abis: List<String> = listOf("arm64-v8a", "x86_64"),
    ): ReleaseApk? {
        server.enqueue(release(assets = names.joinToString { apk(it) }))
        return checkNotNull(checker.check("1.0.0", abis)).apk
    }

    private fun release(
        tag: String = "v1.10.0",
        flag: String = "other",
        pageUrl: String = page,
        assets: String = "",
    ) = MockResponse().setBody(
        """{"tag_name":"$tag","$flag":true,"name":"Title","body":"Notes","html_url":"$pageUrl","assets":[$assets]}""",
    )

    private fun apk(
        name: String,
        url: String = "$base/$name",
    ) = """{"name":"$name","browser_download_url":"$url"}"""

    private fun redirect(url: String) = MockResponse().setResponseCode(302).addHeader("Location", url)

    private suspend fun download(apk: ReleaseApk = asset) = checker.download(apk, "1.0.0", folder.root) { _, _ -> }

    private suspend fun expectIo(block: suspend () -> Unit) {
        assertTrue(runCatching { block() }.exceptionOrNull() is IOException)
    }

    private fun assertClean() = assertTrue(folder.root.listFiles()?.isEmpty() == true)
}
