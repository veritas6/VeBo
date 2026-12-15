package com.weiboreopen.app

import android.app.Application
import com.weiboreopen.core.SessionStore

internal suspend fun prepareFixtureAccounts(
    app: Application,
    scope: String,
): SessionStore = error("Synthetic account trials are unavailable in release: ${app.packageName}, ${scope.length}")
