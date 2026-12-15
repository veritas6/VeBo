package com.weiboreopen.app

import android.content.Intent
import android.content.pm.PackageManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class LauncherIconTest {
    @Test
    fun ordinaryLauncherUsesDefaultAlias() {
        val app = RuntimeEnvironment.getApplication()
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(app.packageName)
        val entries = app.packageManager.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0))
        assertEquals(
            listOf("${app.packageName}.DefaultLauncher"),
            entries.map { it.activityInfo.name }.filterNot { it.endsWith(".StartupTrialActivity") },
        )
    }

    @Test
    fun alternateAndRestoreKeepOneOrdinaryLauncherAndShares() {
        val app = RuntimeEnvironment.getApplication()
        val pm = app.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(app.packageName)
        val flags = PackageManager.ResolveInfoFlags.of(0)
        for (icon in listOf(LauncherIcon.Alternate, LauncherIcon.Default)) {
            icon.select(app)
            assertEquals(icon, LauncherIcon.current(app))
            val entries = pm.queryIntentActivities(intent, flags)
            val ordinary = entries.filterNot { it.activityInfo.name.endsWith(".StartupTrialActivity") }.single()
            assertEquals(icon.drawable, ordinary.activityInfo.icon)
            assertTrue(entries.any { it.activityInfo.name.endsWith(".StartupTrialActivity") })
            val shares =
                listOf(
                    Intent.ACTION_SEND to "text/plain",
                    Intent.ACTION_SEND to "image/png",
                    Intent.ACTION_SEND_MULTIPLE to "image/png",
                )
            for ((action, type) in shares) {
                val share = Intent(action).setType(type).setPackage(app.packageName)
                assertEquals("${app.packageName}.MainActivity", pm.resolveActivity(share, flags)?.activityInfo?.name)
            }
        }
    }
}
