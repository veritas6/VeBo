package com.weiboreopen.app

import com.weiboreopen.core.ReaderPreferencesStore
import kotlinx.coroutines.runBlocking

internal fun ReaderPreferencesStore.awaitHydration(): ReaderPreferencesStore = apply { runBlocking { hydrate() } }
