package com.weiboreopen.app.media

import android.graphics.BitmapFactory
import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.request.CachePolicy
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import com.weiboreopen.core.avatarRequest
import com.weiboreopen.core.weiboImageLoader
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.net.InetAddress

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AvatarCacheTest {
    private val app = RuntimeEnvironment.getApplication()

    @Test
    fun renewedSignatureUsesLocalAvatarAfterLoaderRestart() {
        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            val origin = "http://127.0.0.1:${server.port}"
            val first = "$origin/media/avatar.jpg?version=a&Expires=10&ssig=first"
            val renewed = "$origin/media/avatar.jpg?version=a&Expires=20&ssig=second"
            val bytes = app.assets.open("sanitized/media/quality-original.jpg").use { it.readBytes() }
            repeat(5) {
                val response = MockResponse().setHeader("Content-Type", "image/jpeg")
                server.enqueue(response.setBody(Buffer().write(bytes)))
            }
            requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size)).recycle()
            val control = weiboImageLoader(app, origin) { "test" }
            try {
                assertEquals(DataSource.NETWORK, control.load(first, raw = true))
                assertEquals(DataSource.MEMORY_CACHE, control.load(first, raw = true))
                assertEquals(DataSource.NETWORK, control.load(renewed, raw = true))
                assertEquals(2, server.requestCount)
                control.diskCache?.clear()
            } finally {
                control.shutdown()
            }
            val loader = weiboImageLoader(app, origin) { "test" }
            try {
                assertEquals(DataSource.NETWORK, loader.load(first))
                assertEquals(DataSource.MEMORY_CACHE, loader.load(first))
                assertEquals(DataSource.MEMORY_CACHE, loader.load(renewed))
                assertEquals(3, server.requestCount)
            } finally {
                loader.shutdown()
            }
            val restarted = weiboImageLoader(app, origin) { "test" }
            try {
                assertEquals(DataSource.DISK, restarted.load(renewed, offline = true))
                assertEquals(3, server.requestCount)
                assertEquals(DataSource.NETWORK, restarted.load(renewed.replace("version=a", "version=b")))
                assertEquals(4, server.requestCount)
                restarted.memoryCache?.clear()
                restarted.diskCache?.clear()
                assertEquals(null, restarted.load(renewed, offline = true))
                assertEquals(4, server.requestCount)
                assertEquals(DataSource.NETWORK, restarted.load(renewed))
                assertEquals(5, server.requestCount)
            } finally {
                restarted.shutdown()
            }
        }
    }

    private fun ImageLoader.load(
        url: String,
        offline: Boolean = false,
        raw: Boolean = false,
    ): DataSource? {
        val builder = if (raw) ImageRequest.Builder(app).data(url) else avatarRequest(app, url).newBuilder()
        if (offline) builder.networkCachePolicy(CachePolicy.DISABLED)
        val request = builder.size(96).build()
        val result = runBlocking { withTimeout(10_000) { execute(request) } }
        println("raw=$raw offline=$offline source=${(result as? SuccessResult)?.dataSource}")
        if (result is ErrorResult) assertTrue(result.throwable.toString(), offline)
        return (result as? SuccessResult)?.dataSource
    }
}
