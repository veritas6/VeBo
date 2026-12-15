package com.weiboreopen.app

import android.content.Intent
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class PipDiagnosticsTest {
    @Test
    fun explicitIsolatedFixtureOnly() {
        val launch =
            Intent()
                .putExtra("loopback", true)
                .putExtra("isolated_loopback", true)
                .putExtra("pip_diagnostics", true)
        assertTrue(launch.pipDiagnosticsEnabled("loopback-isolated"))
        assertFalse(launch.pipDiagnosticsEnabled("weibo-online"))
        assertFalse(launch.pipDiagnosticsEnabled("loopback"))
        listOf("loopback", "isolated_loopback", "pip_diagnostics").forEach { missing ->
            assertFalse(Intent(launch).apply { removeExtra(missing) }.pipDiagnosticsEnabled("loopback-isolated"))
        }
        assertFalse(Intent().pipDiagnosticsEnabled("loopback-isolated"))
        val storageId = "19850000000000000000000000000001"
        val persistentLaunch = Intent(launch).putExtra("fixture_storage_id", storageId)
        assertTrue(persistentLaunch.pipDiagnosticsEnabled("loopback-isolated-$storageId"))
        assertFalse(launch.pipDiagnosticsEnabled("loopback-isolated-$storageId"))
        assertFalse(persistentLaunch.pipDiagnosticsEnabled("loopback-isolated-${"0".repeat(32)}"))
    }
}
