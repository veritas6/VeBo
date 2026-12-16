package com.weiboreopen.app

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.SigningInfo
import android.net.Uri
import android.provider.Settings
import androidx.annotation.WorkerThread
import androidx.core.content.FileProvider
import java.io.File
import java.util.concurrent.atomic.AtomicReference

internal class ApkInstallLauncher(
    private val context: Context,
) : UpdateInstaller {
    private data class VerifiedApk(
        val file: File,
        val uri: Uri,
    )

    private val verified = AtomicReference<VerifiedApk?>()

    // Resolve the path, inspect the archive and prepare the provider URI only on the IO thread.
    @WorkerThread
    override fun verify(file: File): Boolean {
        verified.set(null)
        val candidate =
            runCatching {
                val directory = context.cacheDir.canonicalFile.resolve("updates")
                val apk = file.canonicalFile
                require(file.absoluteFile == context.cacheDir.resolve("updates").resolve(file.name))
                require(apk == directory.resolve(file.name) && apk.extension.equals("apk", ignoreCase = true))
                require(apk.isFile && apk.length() > 0)
                require(isCompatible(apk))
                val uri = FileProvider.getUriForFile(context, "${BuildConfig.APPLICATION_ID}.updatefileprovider", apk)
                VerifiedApk(file, uri)
            }.getOrNull() ?: return false
        verified.set(candidate)
        return true
    }

    private fun isCompatible(apk: File): Boolean {
        val manager = context.packageManager
        // Android 13's archive parser gates certificate collection on GET_SIGNATURES.
        // Compare SigningInfo only, including when the compatibility flag is needed.
        val flags = PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES
        val archive = manager.getPackageArchiveInfo(apk.path, flags)
        if (archive?.packageName != BuildConfig.APPLICATION_ID) return false
        val installedFlags = PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
        val installed = manager.getPackageInfo(BuildConfig.APPLICATION_ID, installedFlags)
        return compatibleSigners(installed.signingInfo, archive.signingInfo)
    }

    private fun compatibleSigners(
        installed: SigningInfo?,
        candidate: SigningInfo?,
    ): Boolean {
        val current = installed?.apkContentsSigners.orEmpty()
        val incoming = candidate?.apkContentsSigners.orEmpty()
        val history = candidate?.signingCertificateHistory.orEmpty()
        return when {
            current.isEmpty() || incoming.isEmpty() -> false
            current.size > 1 || incoming.size > 1 ->
                current.size == incoming.size &&
                    current.toSet() == incoming.toSet()
            else -> current.single() == incoming.single() || current.single() in history
        }
    }

    override fun canInstall(): Boolean =
        runCatching {
            context.packageManager.canRequestPackageInstalls()
        }.getOrDefault(false)

    override fun openPermission(): Boolean {
        val packageUri = Uri.fromParts("package", BuildConfig.APPLICATION_ID, null)
        return launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, packageUri))
    }

    override fun install(file: File): Boolean {
        val apk = verified.getAndSet(null)
        if (apk?.file != file || !canInstall()) return false
        val intent =
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(apk.uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return launch(intent)
    }

    private fun launch(intent: Intent): Boolean =
        runCatching {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        }.getOrDefault(false)
}
