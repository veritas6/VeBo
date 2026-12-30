package com.weiboreopen.core.engine

import com.weiboreopen.core.DESKTOP_USER_AGENT
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream

class MediaSaverAndCastTest {
    @Test
    fun `SSDP response requires success and a valid transport location with case insensitive headers`() {
        val reply = "HTTP/1.1 200 OK\r\nsT: $AV_TRANSPORT_V1\r\nLoCaTiOn: http://192.168.1.2:8090/root.xml\r\n\r\n"
        assertEquals("http://192.168.1.2:8090/root.xml", DlnaProtocol.parseSsdpResponse(reply))
        assertNull(DlnaProtocol.parseSsdpResponse(reply.replace("200 OK", "503 unavailable")))
        assertNull(DlnaProtocol.parseSsdpResponse(reply.replace(AV_TRANSPORT_V1, "upnp:rootdevice")))
        assertNull(DlnaProtocol.parseSsdpResponse(reply.replace("http://", "file://")))
        assertNull(DlnaProtocol.parseSsdpResponse(reply.replace("http://", "http://sample-user@")))
        assertNull(DlnaProtocol.parseSsdpResponse(reply.replace("192.168.1.2", "203.0.113.2")))
        assertNull(DlnaProtocol.parseSsdpResponse(reply.replace("192.168.1.2", "127.0.0.1")))
    }

    @Test
    fun `device description resolves namespaced embedded transport against URLBase`() {
        val xml = deviceXml("/control.avt").replace("/control.avt", "transport/control")
        val device = DlnaProtocol.parseDeviceDescription(xml, "http://192.168.1.2:8090/sub/root.xml")
        assertEquals(DlnaDevice("电视 & 客厅", "http://192.168.1.2:8090/upnp/transport/control", AV_TRANSPORT_V1), device)
    }

    @Test
    fun `device description rejects malformed XML DTDs and a control URL on another host`() {
        val location = "http://192.168.1.2:8090/root.xml"
        assertNull(DlnaProtocol.parseDeviceDescription("<root>", location))
        assertNull(DlnaProtocol.parseDeviceDescription("<!DOCTYPE root []>${deviceXml("/transport")}", location))
        assertNull(DlnaProtocol.parseDeviceDescription(deviceXml("http://192.168.1.3/transport"), location))
        val unsupported = deviceXml("/transport").replace(AV_TRANSPORT_V1, "other")
        assertNull(DlnaProtocol.parseDeviceDescription(unsupported, location))
    }

    @Test
    fun `SOAP quotes action headers and escapes media URI XML characters`() {
        val device = DlnaDevice("电视", "http://192.168.1.2/control", AV_TRANSPORT_V1)
        val media = "https://video.weibocdn.com/clip?a=1&b=<tag>\"'"
        val setUri = DlnaProtocol.buildSetAvTransportUriRequest(device, media)
        val play = DlnaProtocol.buildPlayRequest(device)
        assertEquals("POST", setUri.method)
        assertEquals("\"$AV_TRANSPORT_V1#SetAVTransportURI\"", setUri.header("SOAPACTION"))
        assertEquals("\"$AV_TRANSPORT_V1#Play\"", play.header("SOAPACTION"))
        assertTrue(setUri.bodyText().contains("a=1&amp;b=&lt;tag&gt;&quot;&apos;"))
        assertTrue(setUri.bodyText().contains("<InstanceID>0</InstanceID>"))
        assertTrue(play.bodyText().contains("<Speed>1</Speed>"))
    }

    @Test
    fun `casting sends SetAVTransportURI before Play and stops when the device rejects it`() =
        runBlocking {
            MockWebServer().use { server ->
                val device = DlnaDevice("电视", server.loopback() + "/transport", AV_TRANSPORT_V1)
                val engine = DlnaCastEngine(DlnaHttp(testLoopback = true))
                assertTrue(DlnaCastEngine().cast(device, "https://video.weibocdn.com/video.mp4").isFailure)
                assertEquals(0, server.requestCount)
                val video = "//video.weibocdn.com/video.mp4?one=1&two=2"
                server.enqueue(MockResponse().setResponseCode(500))
                assertTrue(engine.cast(device, video).isFailure)
                assertEquals(1, server.requestCount)
                server.takeRequest()
                server.enqueue(MockResponse())
                server.enqueue(MockResponse())
                assertTrue(engine.cast(device, video).isSuccess)
                val setUri = server.takeRequest()
                assertEquals("\"$AV_TRANSPORT_V1#SetAVTransportURI\"", setUri.getHeader("SOAPACTION"))
                assertTrue(setUri.body.readUtf8().contains("https://video.weibocdn.com/video.mp4?one=1&amp;two=2"))
                assertEquals("\"$AV_TRANSPORT_V1#Play\"", server.takeRequest().getHeader("SOAPACTION"))
            }
        }

    @Test
    fun `media saver streams known length content with referer and user agent before publishing`() =
        runBlocking {
            MockWebServer().use { server ->
                val payload = ByteArray(64 * 1024) { it.toByte() }
                val response = MockResponse().setHeader("Content-Type", "image/png").setBody(Buffer().write(payload))
                server.enqueue(response)
                val target = MemoryPendingMedia()
                val progress = mutableListOf<Int?>()
                val transfer = MediaTransfer(loopbackOrigin = server.loopback())
                val saved =
                    transfer.save(
                        "/original.png?signature=sample",
                        MediaKind.Image,
                        displayName = null,
                        createPending = { file ->
                            assertEquals(MediaFile(MediaKind.Image, "original.png", "image/png"), file)
                            target
                        },
                    ) { progress += it }
                val request = server.takeRequest()
                assertEquals("https://weibo.com/", request.getHeader("Referer"))
                assertEquals(DESKTOP_USER_AGENT, request.getHeader("User-Agent"))
                assertEquals("/original.png?signature=sample", request.path)
                assertEquals("saved-id" to "original.png", saved)
                assertArrayEquals(payload, target.bytes.toByteArray())
                assertEquals(0, progress.first())
                assertTrue(progress.any { it != null && it in 1..99 })
                assertEquals(100, progress.last())
                assertTrue(target.published)
                assertFalse(target.discarded)
            }
        }

    @Test
    fun `chunked video streams to pending row and a write failure discards it`() =
        runBlocking {
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setHeader("Content-Type", "video/mp4").setChunkedBody("video", 2))
                val target = MemoryPendingMedia(failWrite = true)
                val progress = mutableListOf<Int?>()
                val transfer = MediaTransfer(userAgent = "sample-agent", loopbackOrigin = server.loopback())
                val result =
                    runCatching {
                        transfer.save("/clip", MediaKind.Video, "live", { target }) { progress += it }
                    }
                assertTrue(result.exceptionOrNull() is IOException)
                assertEquals(listOf<Int?>(null), progress)
                assertFalse(target.published)
                assertTrue(target.discarded)
                assertEquals("sample-agent", server.takeRequest().getHeader("User-Agent"))
            }
        }

    @Test
    fun `cancelling a save discards the pending file instead of publishing`() =
        runBlocking {
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setHeader("Content-Type", "image/png").setBody("content"))
                val target = MemoryPendingMedia()
                val transfer = MediaTransfer(loopbackOrigin = server.loopback())
                val save =
                    launch(Dispatchers.IO) {
                        transfer.save("/original.png", MediaKind.Image, null, { target }) {
                            currentCoroutineContext().cancel()
                        }
                    }
                save.join()
                assertTrue(save.isCancelled)
                assertTrue(target.discarded)
                assertFalse(target.published)
            }
        }

    @Test
    fun `empty content and publish errors discard rows while non media opens none`() =
        runBlocking {
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setHeader("Content-Type", "image/jpeg"))
                server.enqueue(MockResponse().setHeader("Content-Type", "image/jpeg").setBody("content"))
                server.enqueue(MockResponse().setHeader("Content-Type", "text/html").setBody("login page"))
                val transfer = MediaTransfer(loopbackOrigin = server.loopback())
                val empty = MemoryPendingMedia()
                val failedPublish = MemoryPendingMedia(failPublish = true)
                assertTrue(runCatching { transfer.save("/image", MediaKind.Image, null, { empty }, {}) }.isFailure)
                val publish = runCatching { transfer.save("/image", MediaKind.Image, null, { failedPublish }, {}) }
                assertTrue(publish.isFailure)
                assertEquals(0, empty.publishCalls)
                assertTrue(empty.discarded)
                assertEquals(1, failedPublish.publishCalls)
                assertArrayEquals("content".toByteArray(), failedPublish.bytesAtPublish)
                val thrown = requireNotNull(publish.exceptionOrNull())
                assertTrue(thrown is IOException)
                assertEquals(failedPublish.publishFailure.message, thrown.message)
                // Coroutine stack recovery may copy the IOException and retain the original as its cause.
                assertSame(failedPublish.publishFailure, thrown.cause ?: thrown)
                assertFalse(failedPublish.published)
                assertTrue(failedPublish.discarded)
                var pendingCalls = 0
                val wrongType =
                    runCatching {
                        transfer.save<String>("/image", MediaKind.Image, null, {
                            pendingCalls++
                            error("opened pending row")
                        }, {})
                    }
                assertTrue(wrongType.exceptionOrNull() is IOException)
                assertEquals(0, pendingCalls)
            }
        }

    @Test
    fun `media saver follows safe mov redirect and rejects unsafe targets and partial content`(): Unit =
        runBlocking {
            MockWebServer().use { server ->
                val origin = server.loopback()
                val transfer = MediaTransfer(loopbackOrigin = origin)

                server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/signed/0015.mov?Expires=1"))
                server.enqueue(MockResponse().setHeader("Content-Type", "application/octet-stream").setBody("mov-data"))
                val target = MemoryPendingMedia()
                val saved =
                    transfer.save("/media/play", MediaKind.Video, null, { file ->
                        assertEquals(MediaFile(MediaKind.Video, "0015.mov", "video/quicktime"), file)
                        target
                    }) {}
                assertEquals("saved-id" to "0015.mov", saved)
                assertTrue(target.published)
                assertEquals("/media/play", server.takeRequest().path)
                assertEquals("/signed/0015.mov?Expires=1", server.takeRequest().path)

                server.enqueue(
                    MockResponse().setResponseCode(206).setHeader("Content-Type", "video/mp4").setBody("part"),
                )
                val partial =
                    runCatching {
                        transfer.save<String>(
                            "/partial.mp4",
                            MediaKind.Video,
                            null,
                            { error("opened pending row") },
                            {},
                        )
                    }
                assertTrue(partial.exceptionOrNull() is IOException)
                server.takeRequest()

                server.enqueue(
                    MockResponse().setResponseCode(302).setHeader("Location", "https://example.org/evil.mp4"),
                )
                val unsafeHost =
                    runCatching {
                        transfer.save<String>("/media/play", MediaKind.Video, null, { error("opened pending row") }, {})
                    }
                assertTrue(unsafeHost.exceptionOrNull() is IOException)
                server.takeRequest()

                server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/visitor/verify"))
                val challenge =
                    runCatching {
                        transfer.save<String>("/media/play", MediaKind.Video, null, { error("opened pending row") }, {})
                    }
                assertTrue(challenge.exceptionOrNull() is IOException)
                assertEquals("/media/play", server.takeRequest().path)
            }
        }
}

private fun MockWebServer.loopback(): String = "http://127.0.0.1:$port"

private fun Request.bodyText(): String = Buffer().apply { body?.writeTo(this) }.readUtf8()

private fun deviceXml(controlUrl: String): String =
    """
    <d:root xmlns:d="urn:schemas-upnp-org:device-1-0">
      <d:URLBase>http://192.168.1.2:8090/upnp/</d:URLBase>
      <d:device>
        <d:friendlyName>播放器</d:friendlyName>
        <d:deviceList><d:device>
          <d:friendlyName>电视 &amp; 客厅</d:friendlyName>
          <d:serviceList>
            <d:service><d:serviceType>urn:schemas-upnp-org:service:RenderingControl:1</d:serviceType></d:service>
            <d:service>
              <d:serviceType>$AV_TRANSPORT_V1</d:serviceType><d:controlURL>$controlUrl</d:controlURL>
            </d:service>
          </d:serviceList>
        </d:device></d:deviceList>
      </d:device>
    </d:root>
    """.trimIndent()

private class MemoryPendingMedia(
    private val failWrite: Boolean = false,
    private val failPublish: Boolean = false,
) : PendingMedia<String> {
    val bytes = ByteArrayOutputStream()
    var publishCalls = 0
        private set
    var bytesAtPublish = byteArrayOf()
        private set
    val publishFailure = IOException("publish failed")
    var published = false
        private set
    var discarded = false
        private set

    override fun open(): OutputStream =
        if (failWrite) {
            object : OutputStream() {
                override fun write(value: Int): Unit = throw IOException("write failed")
            }
        } else {
            bytes
        }

    override fun publish(): String {
        publishCalls++
        bytesAtPublish = bytes.toByteArray()
        if (failPublish) throw publishFailure
        published = true
        return "saved-id"
    }

    override fun discard() {
        discarded = true
    }
}
