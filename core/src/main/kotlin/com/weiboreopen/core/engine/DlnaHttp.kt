package com.weiboreopen.core.engine

import okhttp3.HttpUrl
import okhttp3.Request
import okio.Buffer
import okio.BufferedSource
import okio.buffer
import okio.sink
import okio.source
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit

private const val MAX_HTTP_LINE = 8192L
private const val MAX_HTTP_HEADERS = 48
private const val MAX_DESCRIPTION_BYTES = 256L * 1024
private const val SOCKET_TIMEOUT_MS = 5_000L
private const val IPV4_OCTET_COUNT = 4
private const val MAX_OCTET = 255
private const val HEX_RADIX = 16
private val SuccessfulStatus = 200..299
private val PrivateBSecondOctets = 16..31
private const val PRIVATE_A_PREFIX = 10
private const val PRIVATE_B_PREFIX = 172
private const val PRIVATE_C_PREFIX = 192
private const val PRIVATE_C_SECOND = 168

/** Direct HTTP for UPnP renderers addressed by a literal private IPv4 address. */
internal class DlnaHttp(
    private val testLoopback: Boolean = false,
) {
    fun execute(
        request: Request,
        timeoutMs: Long = SOCKET_TIMEOUT_MS,
        description: Boolean = false,
    ): String? {
        val url = request.url
        val ip = url.host.ipv4Bytes()
        require(
            url.scheme == "http" && ip != null && (url.isPrivateDevice || (testLoopback && url.host == "127.0.0.1")),
        ) {
            "投屏设备必须使用局域网地址"
        }
        val address = InetAddress.getByAddress(ip)
        Socket().use { socket ->
            socket.connect(InetSocketAddress(address, url.port), timeoutMs.toInt())
            val target = url.encodedPath + url.encodedQuery?.let { "?$it" }.orEmpty()
            val outbound = socket.sink().buffer()
            outbound.timeout().deadline(timeoutMs, TimeUnit.MILLISECONDS)
            outbound.writeUtf8(
                "${request.method} $target HTTP/1.1\r\nHost: ${url.host}:${url.port}\r\nConnection: close\r\n",
            )
            for ((name, value) in request.headers) outbound.writeUtf8("$name: $value\r\n")
            val body = request.body
            if (body != null) {
                outbound.writeUtf8("Content-Type: ${body.contentType()}\r\nContent-Length: ${body.contentLength()}\r\n")
            }
            outbound.writeUtf8("\r\n")
            body?.writeTo(outbound)
            outbound.flush()
            val response = socket.source().buffer()
            response.timeout().deadline(timeoutMs, TimeUnit.MILLISECONDS)
            val status = response.readUtf8LineStrict(MAX_HTTP_LINE).split(' ', limit = 3)
            val code = status.getOrNull(1)?.toIntOrNull()
            if (status.firstOrNull() !in setOf("HTTP/1.0", "HTTP/1.1") || code !in SuccessfulStatus) {
                throw IOException("投屏设备拒绝了请求")
            }
            return if (description) response.readDescription() else null
        }
    }
}

internal val HttpUrl.isPrivateDevice: Boolean
    get() {
        if (scheme != "http" || username.isNotEmpty() || password.isNotEmpty()) return false
        val parts = host.ipv4Bytes() ?: return false
        val first = parts[0].toInt() and MAX_OCTET
        val second = parts[1].toInt() and MAX_OCTET
        return when (first) {
            PRIVATE_A_PREFIX -> true
            PRIVATE_B_PREFIX -> second in PrivateBSecondOctets
            PRIVATE_C_PREFIX -> second == PRIVATE_C_SECOND
            else -> false
        }
    }

private fun String.ipv4Bytes(): ByteArray? {
    val octets = split('.')
    if (octets.size != IPV4_OCTET_COUNT) return null
    return octets
        .mapNotNull { part -> part.toIntOrNull()?.takeIf { it in 0..MAX_OCTET }?.toByte() }
        .takeIf { it.size == IPV4_OCTET_COUNT }
        ?.toByteArray()
}

private fun BufferedSource.readDescription(): String {
    val headers = readHeaders()
    return when {
        headers["transfer-encoding"].equals("chunked", ignoreCase = true) -> readChunkedDescription()
        "content-length" in headers -> {
            val length =
                headers["content-length"]?.toLongOrNull()?.takeIf { it in 0..MAX_DESCRIPTION_BYTES }
                    ?: throw IOException("无效投屏设备响应")
            readUtf8(length)
        }
        request(MAX_DESCRIPTION_BYTES + 1) -> throw IOException("投屏设备描述超出限制")
        else -> readUtf8()
    }
}

private fun BufferedSource.readHeaders(): Map<String, String> =
    buildMap {
        repeat(MAX_HTTP_HEADERS) {
            val line = readUtf8LineStrict(MAX_HTTP_LINE)
            if (line.isEmpty()) return@buildMap
            val name = line.substringBefore(':').lowercase()
            put(name, line.substringAfter(':', "").trim())
        }
        throw IOException("无效投屏设备响应头")
    }

private fun BufferedSource.readChunkedDescription(): String {
    val result = Buffer()
    while (true) {
        val size =
            readUtf8LineStrict(MAX_HTTP_LINE)
                .substringBefore(';')
                .trim()
                .toLongOrNull(HEX_RADIX)
                ?.takeIf { it in 0..(MAX_DESCRIPTION_BYTES - result.size) }
                ?: throw IOException("无效投屏设备响应块")
        if (size == 0L) return result.readUtf8()
        readFully(result, size)
        if (readUtf8LineStrict(0).isNotEmpty()) throw IOException("无效投屏设备响应块")
    }
}
