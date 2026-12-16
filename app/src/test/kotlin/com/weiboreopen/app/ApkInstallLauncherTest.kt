package com.weiboreopen.app

import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.util.ReflectionHelpers.ClassParameter
import org.robolectric.util.ReflectionHelpers.callInstanceMethod
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], shadows = [HostPathStrategy::class], instrumentedPackages = ["androidx.core.content"])
class ApkInstallLauncherTest {
    private val app = RuntimeEnvironment.getApplication()
    private val packages = shadowOf(app.packageManager)
    private val launcher = ApkInstallLauncher(app)
    private val apk = app.cacheDir.resolve("updates/release.apk")
    private val original = Signature("abcd")
    private val other = Signature("1234")

    @Before
    fun attachProviderToCurrentCacheDirectory() {
        val authority = "${BuildConfig.APPLICATION_ID}.updatefileprovider"
        requireNotNull(app.contentResolver.acquireContentProviderClient(authority)).close()
    }

    @Test
    fun permissionIsRequestedForThisPackageAndNeverStartsAnInstallByItself() {
        packages.setCanRequestPackageInstalls(false)
        assertFalse(launcher.canInstall())
        assertTrue(launcher.openPermission())
        val intent = requireNotNull(shadowOf(app).nextStartedActivity)
        assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, intent.action)
        assertEquals("package:${BuildConfig.APPLICATION_ID}", intent.dataString)
        assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK, intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK)
        packages.setCanRequestPackageInstalls(true)
        assertTrue(launcher.canInstall())
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test
    fun onlyVerifiedApkGetsReadAccessAndAnInteractiveInstaller() {
        prepare()
        packages.setCanRequestPackageInstalls(true)
        assertFalse(launcher.install(apk))
        assertTrue(launcher.verify(apk))
        assertFalse(launcher.install(apk.resolveSibling("other.apk")))
        assertTrue(launcher.verify(apk))
        assertTrue(launcher.install(apk))
        val intent = requireNotNull(shadowOf(app).nextStartedActivity)
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals("application/vnd.android.package-archive", intent.type)
        val uri = requireNotNull(intent.data)
        assertEquals("content", uri.scheme)
        assertEquals("${BuildConfig.APPLICATION_ID}.updatefileprovider", uri.authority)
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK, intent.flags)
        // Resolve through FileProvider without Robolectric's JDK-internal descriptor close hook.
        requireNotNull(app.contentResolver.acquireContentProviderClient(uri)).use { client ->
            val provider = requireNotNull(client.localContentProvider) as FileProvider
            val strategy = callInstanceMethod<Any>(provider, "getLocalPathStrategy")
            val uriArgument = ClassParameter.from(Uri::class.java, uri)
            val resolved = callInstanceMethod<File>(strategy, "getFileForUri", uriArgument)
            assertEquals(apk.canonicalFile, resolved)
            assertEquals("fixture", resolved.readText())
        }
        assertFalse(launcher.install(apk))
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test
    fun rejectsWrongPackageMissingSignersMismatchedSignersAndUnreadableArchives() {
        prepare()
        assertTrue(launcher.verify(apk))
        prepare(name = "com.example.other")
        assertFalse(launcher.verify(apk))
        packages.setCanRequestPackageInstalls(true)
        assertFalse(launcher.install(apk))
        prepare(signing = null)
        assertFalse(launcher.verify(apk))
        prepare(signing = signingInfo(other))
        assertFalse(launcher.verify(apk))
        prepare(signing = signingInfo(original, other))
        assertFalse(launcher.verify(apk))
        val broken = apk.resolveSibling("broken.apk").apply { writeText("invalid") }
        assertFalse(launcher.verify(broken))
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test
    fun acceptsForwardRotationAndExactMultipleSignersOnly() {
        val rotated = signingInfo(other)
        shadowOf(rotated).setPastSigningCertificates(arrayOf(original, other))
        prepare(signing = rotated)
        assertTrue(launcher.verify(apk))
        prepare(installed = rotated)
        assertFalse(launcher.verify(apk))
        prepare(installed = signingInfo(other, original), signing = signingInfo(original, other))
        assertTrue(launcher.verify(apk))
    }

    @Test
    fun rejectsPartialEmptyAndEscapedFilesEvenWithMatchingMetadata() {
        prepare()
        val outside = app.cacheDir.resolve("updates-old/release.apk")
        val traversal = app.cacheDir.resolve("updates/../updates-old/release.apk")
        for (invalid in listOf(outside, traversal, apk.resolveSibling("release.apk.part"))) {
            prepare(invalid)
            assertFalse(launcher.verify(invalid))
        }
        apk.writeText("")
        assertFalse(launcher.verify(apk))
        assertThrows(IllegalArgumentException::class.java) {
            FileProvider.getUriForFile(app, "${BuildConfig.APPLICATION_ID}.updatefileprovider", outside)
        }
    }

    @Test
    fun deniedPermissionAndUnavailableActivitiesFailClosed() {
        prepare()
        packages.setCanRequestPackageInstalls(false)
        assertTrue(launcher.verify(apk))
        assertFalse(launcher.install(apk))
        val context =
            object : ContextWrapper(app) {
                override fun startActivity(intent: Intent) = throw ActivityNotFoundException()
            }
        val unavailable = ApkInstallLauncher(context)
        assertFalse(unavailable.openPermission())
        packages.setCanRequestPackageInstalls(true)
        assertTrue(unavailable.verify(apk))
        assertFalse(unavailable.install(apk))
        assertNull(shadowOf(app).nextStartedActivity)
    }

    private fun prepare(
        file: File = apk,
        name: String = BuildConfig.APPLICATION_ID,
        installed: SigningInfo = signingInfo(original),
        signing: SigningInfo? = signingInfo(original),
    ) {
        packages.getInternalMutablePackageInfo(BuildConfig.APPLICATION_ID).signingInfo = installed
        file.parentFile?.mkdirs()
        file.writeText("fixture")
        val archive =
            PackageInfo().apply {
                packageName = name
                signingInfo = signing
            }
        packages.setPackageArchiveInfo(file.canonicalPath, archive)
    }

    private fun signingInfo(vararg certificates: Signature): SigningInfo {
        val info = SigningInfo()
        shadowOf(info).setSignatures(certificates)
        return info
    }
}

// FileProvider 1.15 compares canonical paths using a literal '/', even on Windows hosts.
@Implements(className = "androidx.core.content.FileProvider\$SimplePathStrategy", isInAndroidSdk = false)
open class HostPathStrategy {
    @Implementation
    protected fun belongsToRoot(
        path: String,
        root: String,
    ): Boolean = path.startsWith(root + File.separator)
}
