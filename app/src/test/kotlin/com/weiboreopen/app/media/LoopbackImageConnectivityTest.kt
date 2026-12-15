package com.weiboreopen.app.media

import android.Manifest.permission.ACCESS_NETWORK_STATE
import android.app.Application
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.graphics.Color
import android.net.ConnectivityManager
import coil3.BitmapImage
import coil3.ImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.decode.DataSource
import coil3.network.ConnectivityChecker
import coil3.request.CachePolicy
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Size
import com.weiboreopen.core.weiboImageLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.HttpUrl
import okhttp3.Response
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalCoilApi::class)
class LoopbackImageConnectivityTest {
    @Test
    fun offlineAndroidStillDecodesItsConfiguredLoopbackImage() {
        val app = RuntimeEnvironment.getApplication()
        disconnectAndroid(app)
        val path = "/media/quality-original.jpg"
        val bytes = app.assets.open("sanitized$path").use { it.readBytes() }
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setHeader("Content-Type", "image/jpeg").setBody(Buffer().write(bytes)))
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            val origin = "http://127.0.0.1:${server.port}"
            var externalOfflineStatus: Int? = null
            val noExternalRoute =
                object : EventListener() {
                    override fun proxySelectStart(
                        call: Call,
                        url: HttpUrl,
                    ) {
                        if (url.host != "127.0.0.1") {
                            call.cancel()
                            throw IOException("Unexpected external route selection")
                        }
                    }

                    override fun satisfactionFailure(
                        call: Call,
                        response: Response,
                    ) {
                        if (call.request().url.host != "127.0.0.1") externalOfflineStatus = response.code
                    }
                }
            val loader = weiboImageLoader(app, origin, null, noExternalRoute) { "test" }
            try {
                val request =
                    ImageRequest
                        .Builder(app)
                        .data("$origin$path")
                        .size(Size.ORIGINAL)
                        .allowHardware(false)
                        .memoryCachePolicy(CachePolicy.DISABLED)
                        .diskCachePolicy(CachePolicy.DISABLED)
                        .build()
                val cacheOnly = request.newBuilder().networkCachePolicy(CachePolicy.DISABLED).build()
                assertTrue(loader.load(cacheOnly) is ErrorResult)
                assertEquals(0, server.requestCount)
                val external = request.newBuilder().data("https://wx1.sinaimg.cn/fixture.jpg").build()
                assertTrue(loader.load(external) is ErrorResult)
                assertEquals(504, externalOfflineStatus)
                val credentialed = request.newBuilder().data("http://fixture@127.0.0.1:${server.port}$path").build()
                val rejected = loader.load(credentialed)
                assertTrue(rejected is ErrorResult)
                assertEquals(0, server.requestCount)
                val result = loader.load(request)
                if (result is ErrorResult) {
                    throw AssertionError(
                        "Loopback image failed after ${server.requestCount} HTTP requests",
                        result.throwable,
                    )
                }
                assertTrue(result is SuccessResult)
                assertEquals(DataSource.NETWORK, (result as SuccessResult).dataSource)
                assertEquals(480, result.image.width)
                assertEquals(960, result.image.height)
                val bitmap = (result.image as BitmapImage).bitmap
                val top = bitmap.getPixel(240, 120)
                val center = bitmap.getPixel(240, 480)
                assertTrue(Color.red(top) + 15 < Color.red(center))
                assertEquals(path, server.takeRequest(2, TimeUnit.SECONDS)?.path)
            } finally {
                loader.shutdown()
            }
        }
    }

    private fun disconnectAndroid(app: Application) {
        shadowOf(app).grantPermissions(ACCESS_NETWORK_STATE)
        assertEquals(PERMISSION_GRANTED, app.checkSelfPermission(ACCESS_NETWORK_STATE))
        val connectivity = app.getSystemService(ConnectivityManager::class.java)
        shadowOf(connectivity).setDefaultNetworkActive(false)
        assertNull(connectivity.activeNetwork)
        assertFalse(ConnectivityChecker(app).isOnline())
    }

    private fun ImageLoader.load(request: ImageRequest) =
        runBlocking(Dispatchers.IO) { withTimeout(10_000) { execute(request) } }
}
