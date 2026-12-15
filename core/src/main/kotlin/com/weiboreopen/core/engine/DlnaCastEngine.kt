package com.weiboreopen.core.engine

import androidx.compose.runtime.Immutable
import com.weiboreopen.core.mediaUrl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.w3c.dom.Element
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler
import java.io.IOException
import java.io.StringReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.time.TimeSource

@Immutable
data class DlnaDevice(
    val name: String,
    val controlUrl: String,
    val serviceType: String = AV_TRANSPORT_V1,
)

/** Discovers local UPnP media renderers and controls a selected device via AVTransport. */
class DlnaCastEngine internal constructor(
    private val http: DlnaHttp,
) {
    constructor() : this(DlnaHttp())

    suspend fun discover(timeoutMs: Long = DEFAULT_DISCOVERY_TIMEOUT_MS): List<DlnaDevice> =
        withContext(Dispatchers.IO) {
            require(timeoutMs in 1..MAX_DISCOVERY_TIMEOUT_MS) {
                "SSDP discovery timeout must be in 1..$MAX_DISCOVERY_TIMEOUT_MS ms"
            }
            val start = TimeSource.Monotonic.markNow()
            val ssdpWindow = (timeoutMs * SSDP_WINDOW_FRACTION).toLong().coerceIn(1, SSDP_REPLY_WINDOW_MS)
            val locations = runInterruptible { discoverLocations(ssdpWindow) }
            locations
                .map { location ->
                    async {
                        val remaining = timeoutMs - start.elapsedNow().inWholeMilliseconds
                        if (remaining > 0) readDeviceDescription(location, remaining) else null
                    }
                }.awaitAll()
                .filterNotNull()
                .distinctBy(DlnaDevice::controlUrl)
        }

    /** Cast receivers fetch the media directly, so URL-only playback requires a self-contained video URL. */
    suspend fun cast(
        device: DlnaDevice,
        videoUrl: String,
    ): Result<Unit> =
        withContext(Dispatchers.IO) {
            val url = mediaUrl(videoUrl)
            if (url == null) {
                Result.failure(IllegalArgumentException("不支持此视频地址"))
            } else {
                try {
                    sendAction(DlnaProtocol.buildSetAvTransportUriRequest(device, url))
                    sendAction(DlnaProtocol.buildPlayRequest(device))
                    Result.success(Unit)
                } catch (error: IOException) {
                    Result.failure(error)
                } catch (error: IllegalArgumentException) {
                    Result.failure(error)
                }
            }
        }

    private suspend fun sendAction(request: Request) {
        runInterruptible { http.execute(request) }
    }

    private suspend fun readDeviceDescription(
        location: String,
        timeoutMs: Long,
    ): DlnaDevice? =
        try {
            val request = Request.Builder().url(location).build()
            val xml = runInterruptible { http.execute(request, timeoutMs, description = true) }
            xml?.let { DlnaProtocol.parseDeviceDescription(it, location) }
        } catch (_: IOException) {
            null
        }
}

const val AV_TRANSPORT_V1 = "urn:schemas-upnp-org:service:AVTransport:1"
private const val TRANSPORT_PREFIX = "urn:schemas-upnp-org:service:AVTransport:"
private const val SSDP_HOST = "239.255.255.250"
private const val SSDP_PORT = 1900
private const val DEFAULT_DISCOVERY_TIMEOUT_MS = 2_000L
private const val MAX_DISCOVERY_TIMEOUT_MS = 2_400L
private const val SSDP_REPLY_WINDOW_MS = 1_150L
private const val SSDP_WINDOW_FRACTION = 0.6
private const val MAX_SSDP_REPLIES = 32
private const val MAX_SSDP_PACKET_BYTES = 4096
private const val MAX_DESCRIPTION_BYTES = 256L * 1024
private val ssdpSuccess = Regex("HTTP/1\\.[01] +200(?: +.*)?", RegexOption.IGNORE_CASE)
private val soapContentType = "text/xml; charset=utf-8".toMediaType()

private fun discoverLocations(timeoutMs: Long): Set<String> {
    val discover =
        "M-SEARCH * HTTP/1.1\r\nHOST: $SSDP_HOST:$SSDP_PORT\r\n" +
            "MAN: \"ssdp:discover\"\r\nMX: 1\r\nST: $AV_TRANSPORT_V1\r\n\r\n"
    val request = discover.toByteArray(Charsets.US_ASCII)
    val locations = linkedSetOf<String>()
    DatagramSocket().use { socket ->
        val start = TimeSource.Monotonic.markNow()
        socket.send(DatagramPacket(request, request.size, InetAddress.getByName(SSDP_HOST), SSDP_PORT))
        val buffer = ByteArray(MAX_SSDP_PACKET_BYTES)
        var remaining = timeoutMs - start.elapsedNow().inWholeMilliseconds
        while (locations.size < MAX_SSDP_REPLIES && remaining > 0) {
            socket.soTimeout = remaining.toInt()
            val packet = socket.receiveResponse(buffer) ?: break
            val response = String(packet.data, packet.offset, packet.length, Charsets.US_ASCII)
            val location = DlnaProtocol.parseSsdpResponse(response)?.toHttpUrlOrNull()
            // SSDP replies on this IPv4 multicast group advertise the responding device by IP.
            if (location != null && location.host == packet.address.hostAddress) locations += location.toString()
            remaining = timeoutMs - start.elapsedNow().inWholeMilliseconds
        }
    }
    return locations
}

private fun DatagramSocket.receiveResponse(buffer: ByteArray): DatagramPacket? =
    try {
        DatagramPacket(buffer, buffer.size).also(::receive)
    } catch (_: SocketTimeoutException) {
        null
    }

/** Network-free builders and parsers for SSDP and UPnP AVTransport. */
object DlnaProtocol {
    fun parseSsdpResponse(response: String): String? {
        val lines = response.lineSequence().iterator()
        if (!lines.hasNext() || !ssdpSuccess.matches(lines.next().trim())) return null
        val headers =
            lines
                .asSequence()
                .takeWhile(String::isNotBlank)
                .filter { ':' in it }
                .associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
        return headers["location"]
            ?.let(::deviceHttpUrl)
            ?.takeIf { it.isPrivateDevice && headers["st"]?.isAvTransport() == true }
            ?.toString()
    }

    fun parseDeviceDescription(
        xml: String,
        location: String,
    ): DlnaDevice? {
        val description = deviceHttpUrl(location)?.takeIf { it.isPrivateDevice } ?: return null
        return parseDeviceXml(xml)?.findTransportDevice(description)
    }

    fun buildSetAvTransportUriRequest(
        device: DlnaDevice,
        videoUrl: String,
    ): Request =
        buildRequest(
            device,
            "SetAVTransportURI",
            "<CurrentURI>${videoUrl.escapeXml()}</CurrentURI><CurrentURIMetaData></CurrentURIMetaData>",
        )

    fun buildPlayRequest(device: DlnaDevice): Request = buildRequest(device, "Play", "<Speed>1</Speed>")

    private fun buildRequest(
        device: DlnaDevice,
        action: String,
        arguments: String,
    ): Request {
        val endpoint = requireNotNull(deviceHttpUrl(device.controlUrl)) { "投屏地址无效" }
        val service = device.serviceType
        require(service.isAvTransport()) { "设备不支持 AVTransport" }
        val envelope =
            """
            <?xml version="1.0" encoding="utf-8"?>
            <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"
                s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
              <s:Body>
                <u:$action xmlns:u="$service"><InstanceID>0</InstanceID>$arguments</u:$action>
              </s:Body>
            </s:Envelope>
            """.trimIndent()
        return Request
            .Builder()
            .url(endpoint)
            .header("SOAPACTION", "\"$service#$action\"")
            .post(envelope.toRequestBody(soapContentType))
            .build()
    }
}

private fun parseDeviceXml(xml: String): Element? {
    // UPnP descriptions need no DTD. Reject declarations before handing text to the platform parser.
    if (xml.length > MAX_DESCRIPTION_BYTES || "<!DOCTYPE" in xml) return null
    val builder = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder()
    builder.setErrorHandler(DefaultHandler())
    builder.setEntityResolver { _, _ -> InputSource(StringReader("")) }
    return try {
        builder.parse(InputSource(StringReader(xml))).documentElement
    } catch (_: SAXException) {
        null
    }
}

private fun Element.findTransportDevice(description: HttpUrl): DlnaDevice? {
    val base = childText("URLBase")?.let(description::resolveOnDevice) ?: description
    val services = getElementsByTagNameNS("*", "service")
    return (0 until services.length).firstNotNullOfOrNull { index ->
        (services.item(index) as Element).toTransportDevice(base)
    }
}

private fun Element.toTransportDevice(base: HttpUrl): DlnaDevice? {
    val type = childText("serviceType")?.takeIf(String::isAvTransport) ?: return null
    return childText("controlURL")?.let(base::resolveOnDevice)?.let { url ->
        val device = parentNode.parentNode as? Element
        DlnaDevice(device?.childText("friendlyName") ?: url.host, url.toString(), type)
    }
}

private fun Element.childText(name: String): String? =
    (0 until childNodes.length)
        .asSequence()
        .map { childNodes.item(it) }
        .firstOrNull { it is Element && it.localName == name }
        ?.textContent
        ?.trim()
        ?.takeIf(String::isNotEmpty)

private fun String.isAvTransport(): Boolean =
    startsWith(TRANSPORT_PREFIX) && removePrefix(TRANSPORT_PREFIX).toIntOrNull()?.let { it > 0 } == true

private fun HttpUrl.resolveOnDevice(path: String): HttpUrl? =
    resolve(path)?.takeIf { it.host == host && it.isPrivateDevice }

private fun deviceHttpUrl(raw: String): HttpUrl? =
    raw.toHttpUrlOrNull()?.takeIf { it.username.isEmpty() && it.password.isEmpty() }

private fun String.escapeXml(): String =
    replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")
