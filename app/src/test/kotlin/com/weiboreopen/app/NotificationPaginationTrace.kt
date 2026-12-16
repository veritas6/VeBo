package com.weiboreopen.app

import com.weiboreopen.core.WeiboAjaxClient
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.IOException

internal class NotificationPaginationTrace {
    private val events = ArrayDeque<String>()

    @Synchronized
    fun record(event: String) {
        if (events.size == MAX_EVENTS) events.removeFirst()
        events.addLast("${System.nanoTime()} $event")
    }

    @Synchronized
    fun describe(): String = events.joinToString("\n")

    fun observeClient(api: WeiboAjaxClient) {
        // Keep the real client configuration and add the listener only to this test's loopback instance.
        val transport =
            api.javaClass
                .getDeclaredField("transport")
                .apply { isAccessible = true }
                .get(api)
        val scheduler =
            transport.javaClass
                .getDeclaredField("scheduler")
                .apply { isAccessible = true }
                .get(transport)
        val field = scheduler.javaClass.getDeclaredField("client").apply { isAccessible = true }
        val client = field.get(scheduler) as OkHttpClient
        val observed =
            client
                .newBuilder()
                .eventListener(
                    object : EventListener() {
                        override fun callStart(call: Call) = recordCall("request", call)

                        override fun responseHeadersEnd(
                            call: Call,
                            response: Response,
                        ) = recordCall("client headers ${response.code}", call)

                        override fun responseBodyEnd(
                            call: Call,
                            byteCount: Long,
                        ) = recordCall("client body $byteCount bytes", call)

                        override fun callFailed(
                            call: Call,
                            ioe: IOException,
                        ) = recordCall("client failure ${ioe.javaClass.simpleName}", call)
                    },
                ).build()
        field.set(scheduler, observed)
    }

    private fun recordCall(
        event: String,
        call: Call,
    ) {
        val url = call.request().url
        check(url.host == "127.0.0.1" || url.host == "localhost")
        record("$event ${url.encodedPath} cursor=${url.queryParameter("max_id")}")
    }

    private companion object {
        const val MAX_EVENTS = 32
    }
}
