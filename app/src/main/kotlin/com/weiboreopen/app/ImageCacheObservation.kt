package com.weiboreopen.app

import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.weiboreopen.app.design.findActivity
import java.security.MessageDigest

/** A fixed synthetic asset, never an account's media URL. Called only in the explicit isolated Debug trial. */
internal fun observeTargetImageCache(
    model: WeiboAppViewModel,
    stage: String,
) {
    if (!BuildConfig.DEBUG || !model.imageCacheObservation || model.state.value.online) return
    val target = "${requireNotNull(model.fixtureOrigin)}/media/quality-original.jpg"
    val evidence =
        runCatching {
            val loader = model.images
            val entries = loader.memoryCache?.keys?.count { it.key == target } ?: 0
            val disk = loader.diskCache
            val bytes =
                disk?.openSnapshot(target)?.use { snapshot ->
                    disk.fileSystem.read(snapshot.data) { readByteArray() }
                }
            val sha = bytes?.let { digestImageBytes(it) }
            "memory=$entries disk_bytes=${bytes?.size ?: 0} disk_sha256=${sha ?: "none"}"
        }.getOrDefault("unavailable")
    Log.d("WeiboFixture", "image_cache_target stage=$stage $evidence")
}

@Composable
internal fun observedFixtureImage(url: String?): String? {
    if (!BuildConfig.DEBUG || url !in OBSERVED_FIXTURE_IMAGES) return null
    val intent = LocalContext.current.findActivity()?.intent
    return remember(intent, url) {
        if (intent == null) return@remember null
        val isolated = intent.getBooleanExtra("loopback", false) && intent.getBooleanExtra("isolated_loopback", false)
        url?.substringAfter(LOOPBACK_ASSET_ORIGIN)?.takeIf {
            intent.getStringExtra("fixture_fail_once") == "image-cache-observation" &&
                persistentFixtureScope(isolated, intent.getStringExtra("fixture_storage_id")) != null
        }
    }
}

internal inline fun logFixtureImage(
    asset: String?,
    phase: String,
    detail: () -> String,
) {
    if (asset != null) {
        val fields = "asset=$asset mono_ns=${System.nanoTime()} ${detail()}"
        Log.d("WeiboFixture", "image_request_$phase $fields")
    }
}

private fun digestImageBytes(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

private const val LOOPBACK_ASSET_ORIGIN = "http://127.0.0.1:18765"
private const val CACHE_TRIAL_TARGET = "$LOOPBACK_ASSET_ORIGIN/media/quality-original.jpg"
private val OBSERVED_FIXTURE_IMAGES =
    setOf(
        CACHE_TRIAL_TARGET,
        "$LOOPBACK_ASSET_ORIGIN/media/avatar.jpg",
        "$LOOPBACK_ASSET_ORIGIN/media/quality-preview.jpg",
        "$LOOPBACK_ASSET_ORIGIN/media/cover.jpg",
        "$LOOPBACK_ASSET_ORIGIN/media/portrait.jpg",
    )
