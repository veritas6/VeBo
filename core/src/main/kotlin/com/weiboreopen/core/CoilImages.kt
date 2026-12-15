package com.weiboreopen.core

import android.content.Context
import coil3.ImageLoader
import coil3.Uri
import coil3.annotation.ExperimentalCoilApi
import coil3.fetch.Fetcher
import coil3.gif.AnimatedImageDecoder
import coil3.network.ConnectivityChecker
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import okhttp3.EventListener
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

fun weiboImageLoader(
    context: Context,
    loopbackOrigin: String?,
    userAgent: () -> String,
): ImageLoader = weiboImageLoader(context, loopbackOrigin, null, userAgent = userAgent)

fun weiboImageLoader(
    context: Context,
    loopbackOrigin: String?,
    readingNeighborTrial: ReadingNeighborTrial?,
    eventListener: EventListener? = null,
    userAgent: () -> String,
): ImageLoader {
    val http =
        OkHttpClient
            .Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .addInterceptor(SinaRefererInterceptor(userAgent, loopbackOrigin))
            .apply {
                if (eventListener != null) eventListener(eventListener)
                if (readingNeighborTrial != null && loopbackOrigin != null) {
                    addInterceptor { chain ->
                        val request = chain.request()
                        val exactPreview = "$loopbackOrigin/media/cover.jpg?${readingNeighborTrial.previewQuery}"
                        val connection =
                            if (request.url.toString() == exactPreview) {
                                chain.withReadTimeout(HELD_PREVIEW_READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                            } else {
                                chain
                            }
                        connection.proceed(request)
                    }
                }
            }.build()
    return ImageLoader
        .Builder(context)
        .components {
            fixtureImageFetcher(http, loopbackOrigin)?.let { add(it) }
            add(OkHttpNetworkFetcherFactory(callFactory = { http }))
            add(AnimatedImageDecoder.Factory())
        }.build()
}

@OptIn(ExperimentalCoilApi::class)
private fun fixtureImageFetcher(
    http: OkHttpClient,
    loopbackOrigin: String?,
): Fetcher.Factory<Uri>? {
    val origin =
        loopbackOrigin?.toHttpUrlOrNull()?.takeIf { it.scheme == "http" && it.host == "127.0.0.1" }
            ?: return null
    // The in-process fixture server is reachable even without an internet-capable network.
    val factory =
        OkHttpNetworkFetcherFactory(
            callFactory = { http },
            connectivityChecker = { ConnectivityChecker.ONLINE },
        )
    return Fetcher.Factory { data, options, loader ->
        val url = data.toString().toHttpUrlOrNull()
        val matchesOrigin = url?.scheme == origin.scheme && url.host == origin.host && url.port == origin.port
        val hasNoCredentials = url?.username == "" && url.password.isEmpty()
        if (matchesOrigin && hasNoCredentials) {
            factory.create(data, options, loader)
        } else {
            null
        }
    }
}

private const val HELD_PREVIEW_READ_TIMEOUT_SECONDS = 60
