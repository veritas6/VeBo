package com.weiboreopen.core

import okhttp3.Interceptor

/** Instrumentation keeps the production URL checks and replaces only the final HTTP transport. */
fun fixtureReleaseChecker(port: Int): GitHubReleaseChecker =
    GitHubReleaseChecker(
        Interceptor { chain ->
            val request = chain.request()
            val local =
                request.url
                    .newBuilder()
                    .scheme("http")
                    .host("127.0.0.1")
                    .port(port)
                    .build()
            chain.proceed(request.newBuilder().url(local).build())
        },
    )
