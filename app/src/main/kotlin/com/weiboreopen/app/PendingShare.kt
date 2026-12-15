package com.weiboreopen.app

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.compose.runtime.Immutable
import androidx.core.net.toUri
import com.weiboreopen.app.ui.compose.MAX_POST_IMAGES
import com.weiboreopen.app.ui.compose.PickedImagesResult
import com.weiboreopen.app.ui.compose.PickedVideoResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID

private const val MAX_SHARED_IMAGE_BYTES = 20 * 1024 * 1024
private const val SHARED_DRAFTS_DIR = "shared_drafts"
private const val PENDING_SHARE_SUBDIR = "pending"
private const val PENDING_QUEUE_FILE = "pending_queue.json"

@Immutable
internal data class PendingShare(
    val id: String = UUID.randomUUID().toString(),
    val text: String = "",
    val imageUris: List<String> = emptyList(),
    val ready: Boolean = true,
    val targetAccountScope: String? = null,
    val failedImageCount: Int = 0,
) {
    fun isClaimableBy(accountScope: String): Boolean = ready && targetAccountScope == accountScope
}

internal data class RawPendingShare(
    val text: String,
    val imageUris: List<Uri>,
)

internal data class ClaimedShare(
    val text: String,
    val imageUris: List<String>,
    val failedImageCount: Int = 0,
)

internal fun hasIncomingShare(intent: Intent?): Boolean =
    intent?.action == Intent.ACTION_SEND || intent?.action == Intent.ACTION_SEND_MULTIPLE

internal fun extractRawPendingShare(intent: Intent?): RawPendingShare? {
    if (intent == null || !hasIncomingShare(intent)) return null
    val action = intent.action
    val text = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()
    val uris =
        when (action) {
            Intent.ACTION_SEND ->
                listOfNotNull(intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE ->
                intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> emptyList()
        }.distinct().take(MAX_POST_IMAGES)
    return RawPendingShare(text, uris).takeIf { text.isNotEmpty() || uris.isNotEmpty() }
}

internal object PendingShareStorage {
    fun encode(shares: List<PendingShare>): String =
        buildJsonArray {
            shares.forEach { share ->
                add(
                    buildJsonObject {
                        put("id", share.id)
                        put("text", share.text)
                        put("imageUris", JsonArray(share.imageUris.map(::JsonPrimitive)))
                        put("ready", share.ready)
                        put("targetAccountScope", share.targetAccountScope?.let(::JsonPrimitive) ?: JsonNull)
                        put("failedImageCount", share.failedImageCount)
                    },
                )
            }
        }.toString()

    fun decode(raw: String): List<PendingShare> {
        val array = Json.parseToJsonElement(raw).jsonArray
        return array.mapNotNull { element ->
            val obj = element.jsonObject
            val id =
                obj["id"]?.jsonPrimitive?.contentOrNull?.takeIf(String::isNotBlank)
                    ?: throw IOException("Missing share identity")
            val text = obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val images =
                obj["imageUris"]
                    ?.jsonArray
                    ?.mapNotNull { it.jsonPrimitive.contentOrNull?.takeIf(String::isNotBlank) }
                    .orEmpty()
            val ready = obj["ready"]?.jsonPrimitive?.booleanOrNull ?: true
            val scope = obj["targetAccountScope"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.contentOrNull
            val failed = obj["failedImageCount"]?.jsonPrimitive?.intOrNull ?: 0
            PendingShare(id, text, images, ready, scope, failed).takeIf { it.ready }
        }
    }

    fun load(file: File): List<PendingShare> = runCatching { loadStrict(file) }.getOrDefault(emptyList())

    fun loadStrict(file: File): List<PendingShare> {
        if (Files.notExists(file.toPath())) return emptyList()
        val raw = file.readText()
        return try {
            decode(raw)
        } catch (error: IllegalArgumentException) {
            throw IOException("Invalid pending share queue", error)
        }
    }

    fun save(
        file: File,
        shares: List<PendingShare>,
    ) {
        val ready = shares.filter { it.ready }
        if (ready.isEmpty()) {
            if (file.exists() && !file.delete() && file.exists()) {
                throw IOException("Failed to delete empty pending share queue")
            }
            return
        }
        file.parentFile?.mkdirs()
        val encoded = encode(ready)
        val temp = File(file.parentFile, "${file.name}.tmp")
        try {
            temp.writeText(encoded)
            if (!temp.renameTo(file)) {
                temp.copyTo(file, overwrite = true)
                temp.delete()
            }
        } catch (error: IOException) {
            temp.delete()
            throw error
        }
    }
}

/** Copies shared images into a staging folder immediately while the incoming Intent URI grant is valid. */
private fun pendingQueueFile(context: Context): File =
    File(File(context.noBackupFilesDir, SHARED_DRAFTS_DIR), PENDING_QUEUE_FILE)

private fun pendingShareRoot(context: Context): File =
    File(File(context.noBackupFilesDir, SHARED_DRAFTS_DIR), PENDING_SHARE_SUBDIR)

internal fun stageSharedImages(
    context: Context,
    shareId: String,
    uris: List<Uri>,
    stagingRoot: File = pendingShareRoot(context),
): PickedImagesResult {
    val stagingDir = File(stagingRoot, shareId)
    val copied = uris.mapNotNull { uri -> ShareImageCopier.copyToDir(context, uri, stagingDir) }
    return PickedImagesResult(uris = copied, failedCount = uris.size - copied.size)
}

/** Copies picker-selected draft images into the account's private directory so no persistable URI grant is needed. */
internal fun copyDraftImagesToAccount(
    context: Context,
    accountScope: String,
    uris: List<Uri>,
): PickedImagesResult {
    val accountDir = File(File(context.noBackupFilesDir, SHARED_DRAFTS_DIR), accountScope)
    val copied = uris.mapNotNull { uri -> ShareImageCopier.copyToDir(context, uri, accountDir) }
    return PickedImagesResult(uris = copied, failedCount = uris.size - copied.size)
}

/** Copy while the system picker grant is live; the draft owns the resulting private file. */
internal fun copyDraftVideoToAccount(
    context: Context,
    accountScope: String,
    uri: Uri,
): PickedVideoResult? {
    val resolver = context.contentResolver
    val mime = resolver.accessibleMimeType(uri)?.takeIf { it.startsWith("video/") } ?: return null
    val displayName = draftVideoDisplayName(context, uri)
    val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "video"
    val directory = File(File(context.noBackupFilesDir, SHARED_DRAFTS_DIR), accountScope)
    val target = File(directory, "${UUID.randomUUID()}.$extension")
    var complete = false
    return try {
        directory.mkdirs()
        resolver.openInputStream(uri)?.use { input -> target.outputStream().use { input.copyTo(it) } }
        complete = target.isFile && target.length() > 0
        if (complete) PickedVideoResult(target.toUri().toString(), displayName) else null
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    } finally {
        if (!complete) target.delete()
    }
}

private fun draftVideoDisplayName(
    context: Context,
    uri: Uri,
): String? =
    try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (index >= 0 && cursor.moveToFirst()) {
                cursor
                    .getString(index)
                    ?.filterNot(Char::isISOControl)
                    ?.trim()
                    ?.takeIf(String::isNotBlank)
            } else {
                null
            }
        }
    } catch (_: RuntimeException) {
        null
    }

/** Copies staged attachments into the target account directory; staging dir stays until commit. */
internal fun claimStagedShareImages(
    context: Context,
    shareId: String,
    stagedUris: List<String>,
    accountScope: String,
    stagingRoot: File = pendingShareRoot(context),
): List<String> {
    if (stagedUris.isEmpty()) return emptyList()
    val shareRoot = File(stagingRoot, shareId).canonicalFile
    val accountDir = File(File(context.noBackupFilesDir, SHARED_DRAFTS_DIR), accountScope).apply { mkdirs() }
    val claimed =
        stagedUris.mapNotNull { raw ->
            val source =
                raw
                    .toUri()
                    .path
                    ?.let(::File)
                    ?.takeIf { it.isFile && it.canonicalFile.parentFile == shareRoot } ?: return@mapNotNull null
            val target = File(accountDir, "${shareId}_${source.name}")
            val copied =
                if (target.isFile && target.length() == source.length()) {
                    true
                } else {
                    runCatching {
                        source.copyTo(target, overwrite = true)
                        true
                    }.getOrDefault(false)
                }
            if (copied) target.toUri().toString() else null
        }
    if (claimed.size != stagedUris.size) throw IOException("Incomplete share attachment claim")
    return claimed
}

internal fun deleteStagedShareDir(
    context: Context,
    shareId: String,
    stagingRoot: File = pendingShareRoot(context),
) {
    val directory = File(stagingRoot, shareId)
    if (!directory.deleteRecursively()) throw IOException("Failed to clear staged share attachments")
}

internal fun clearAccountSharedDraftFiles(
    context: Context,
    accountScope: String,
) {
    val dir = File(File(context.noBackupFilesDir, SHARED_DRAFTS_DIR), accountScope)
    if (!dir.deleteRecursively()) throw IOException("Failed to clear account attachments")
}

internal fun clearAllSharedDraftFiles(context: Context) {
    File(context.noBackupFilesDir, SHARED_DRAFTS_DIR).deleteRecursively()
    runCatching {
        context.contentResolver.persistedUriPermissions.forEach { grant ->
            runCatching {
                context.contentResolver.releasePersistableUriPermission(
                    grant.uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
        }
    }
}

/** Deletes private shared-draft files belonging to this account that are no longer referenced by any draft. */
internal fun releaseUnusedAccountDraftFiles(
    context: Context,
    accountScope: String,
    removedUris: Collection<String>,
    remainingUris: Set<String>,
) {
    val scopeRoot = File(File(context.noBackupFilesDir, SHARED_DRAFTS_DIR), accountScope).canonicalFile
    removedUris.filter { it.isNotBlank() && it !in remainingUris }.distinct().forEach { raw ->
        val uri = raw.toUri()
        if (uri.scheme == "file") {
            val file = uri.path?.let(::File)?.canonicalFile
            if (file != null && file.path.startsWith(scopeRoot.path + File.separator)) file.delete()
        }
    }
}

private fun stagedShareIds(root: File): Set<String> {
    if (Files.notExists(root.toPath())) return emptySet()
    val directories = root.listFiles() ?: throw IOException("Failed to read staged share directories")
    val canonicalRoot = root.canonicalFile
    return directories
        .filter { file ->
            file.isDirectory &&
                file.canonicalFile.parentFile == canonicalRoot &&
                runCatching { UUID.fromString(file.name).toString() == file.name }.getOrDefault(false)
        }.mapTo(linkedSetOf(), File::getName)
}

@Suppress("LongParameterList", "TooManyFunctions") // Single serialized queue coordinates staging, recovery, and IO.
internal class PendingShareQueue internal constructor(
    queueFile: File?,
    private val scope: CoroutineScope,
    private val stageImages: (String, List<Uri>) -> PickedImagesResult,
    private val claimStaged: (PendingShare, String) -> List<String>,
    private val deleteStaging: (String) -> Unit,
    private val loadDisk: () -> List<PendingShare> = { PendingShareStorage.loadStrict(requireNotNull(queueFile)) },
    private val saveDisk: (List<PendingShare>) -> Unit = { PendingShareStorage.save(requireNotNull(queueFile), it) },
    private val stagedIds: () -> Set<String> = { emptySet() },
    private val deleteQueue: () -> Boolean = { requireNotNull(queueFile).delete() },
) {
    constructor(
        context: Context,
        scope: CoroutineScope,
        queuePath: File? = null,
        stagingRoot: File? = null,
    ) : this(
        queueFile = queuePath,
        scope = scope,
        loadDisk = { PendingShareStorage.loadStrict(queuePath ?: pendingQueueFile(context)) },
        saveDisk = { PendingShareStorage.save(queuePath ?: pendingQueueFile(context), it) },
        deleteQueue = { (queuePath ?: pendingQueueFile(context)).delete() },
        stageImages = { shareId, uris ->
            stageSharedImages(
                context,
                shareId,
                uris,
                stagingRoot ?: pendingShareRoot(context),
            )
        },
        claimStaged = {
            share,
            accountScope,
            ->
            claimStagedShareImages(
                context,
                share.id,
                share.imageUris,
                accountScope,
                stagingRoot ?: pendingShareRoot(context),
            )
        },
        deleteStaging = { shareId -> deleteStagedShareDir(context, shareId, stagingRoot ?: pendingShareRoot(context)) },
        stagedIds = { stagedShareIds(stagingRoot ?: pendingShareRoot(context)) },
    )

    private val io = Dispatchers.IO.limitedParallelism(1)
    private val mutable = MutableStateFlow<List<PendingShare>>(emptyList())
    val shares: StateFlow<List<PendingShare>> = mutable.asStateFlow()
    private var diskLoaded = false
    private var quarantineBoundPending = false
    private var recoveryBlocked = false
    private var activeAccountScope: String? = null
    private val items = mutableListOf<PendingShare>()
    private val bufferedBeforeLoad = mutableListOf<PendingShare>()
    private val pendingStagingDeletes = mutableSetOf<String>()

    fun enqueue(
        intent: Intent?,
        targetAccountScope: String?,
    ) {
        val raw = extractRawPendingShare(intent) ?: return
        enqueueRaw(raw, targetAccountScope)
    }

    internal fun enqueueRaw(
        raw: RawPendingShare,
        targetAccountScope: String?,
    ) {
        val shareId = UUID.randomUUID().toString()
        scope.launch(io) {
            val loaded = ensureLoadedOnIo()
            val staged =
                if (raw.imageUris.isNotEmpty()) {
                    stageImages(shareId, raw.imageUris)
                } else {
                    PickedImagesResult(emptyList())
                }
            if (raw.text.isEmpty() && staged.uris.isEmpty() && staged.failedCount == 0) return@launch
            val resolvedScope =
                targetAccountScope ?: activeAccountScope.takeUnless { quarantineBoundPending || recoveryBlocked }
            val entry =
                PendingShare(
                    id = shareId,
                    text = raw.text,
                    imageUris = staged.uris,
                    ready = true,
                    targetAccountScope = resolvedScope,
                    failedImageCount = staged.failedCount,
                )
            if (loaded) {
                items += entry
                publishOnIo()
                persistAndFlushDeletesOnIo()
            } else {
                bufferedBeforeLoad += entry
            }
        }
    }

    suspend fun claimShare(
        shareId: String,
        accountScope: String,
    ): ClaimedShare? =
        withContext(io) {
            val live =
                if (ensureLoadedOnIo() && !recoveryBlocked && !quarantineBoundPending) {
                    items.firstOrNull { it.id == shareId && it.isClaimableBy(accountScope) }
                } else {
                    null
                } ?: return@withContext null
            val claimedImages = withContext(Dispatchers.IO) { claimStaged(live, accountScope) }
            ClaimedShare(live.text, claimedImages, live.failedImageCount)
        }

    fun consume(id: String) {
        scope.launch(io) {
            if (!ensureLoadedOnIo()) return@launch
            items.removeAll { it.id == id }
            publishOnIo()
            pendingStagingDeletes += id
            persistAndFlushDeletesOnIo()
        }
    }

    suspend fun setRecoveryBlocked(blocked: Boolean) =
        withContext(io) {
            recoveryBlocked = blocked
            if (blocked) activeAccountScope = null
            publishOnIo()
        }

    suspend fun setActiveAccountScope(accountScope: String?) =
        withContext(io) {
            activeAccountScope = accountScope.takeUnless { quarantineBoundPending || recoveryBlocked }
        }

    suspend fun restoreAndBind(accountScope: String?) =
        withContext(io) {
            if (quarantineBoundPending || recoveryBlocked) return@withContext
            activeAccountScope = accountScope
            if (accountScope != null) {
                bufferedBeforeLoad.replaceAll { share ->
                    if (share.targetAccountScope == null) share.copy(targetAccountScope = accountScope) else share
                }
            }
            if (!ensureLoadedOnIo()) return@withContext
            if (accountScope != null) {
                items.replaceAll { share ->
                    if (share.targetAccountScope == null) share.copy(targetAccountScope = accountScope) else share
                }
            }
            publishOnIo()
            persistAndFlushDeletesOnIo()
        }

    /** Clears previously account-bound shares after vault corruption; returns true once persisted cleanly. */
    suspend fun clearBoundShares(): Boolean =
        withContext(io) {
            quarantineBoundPending = true
            activeAccountScope = null
            publishOnIo()
            if (!ensureLoadedOnIo()) return@withContext false
            stripBoundSharesOnIo()
            val persisted = persistAndFlushDeletesOnIo()
            if (persisted) quarantineBoundPending = false
            publishOnIo()
            persisted
        }

    suspend fun dropAccount(accountScope: String): Boolean =
        withContext(io) {
            if (!ensureLoadedOnIo()) return@withContext false
            if (activeAccountScope == accountScope) activeAccountScope = null
            val dropped = items.filter { it.targetAccountScope == accountScope }.map { it.id }
            dropped.forEach(deleteStaging)
            items.removeAll { it.targetAccountScope == accountScope }
            publishOnIo()
            persistAndFlushDeletesOnIo()
        }

    suspend fun unboundIds(): Set<String> =
        withContext(io) {
            if (!ensureLoadedOnIo()) throw IOException("Failed to read pending share queue")
            val registered = items.mapTo(hashSetOf()) { it.id }
            val unbound = items.filter { it.targetAccountScope == null }.mapTo(linkedSetOf()) { it.id }
            unbound + (stagedIds() - registered)
        }

    suspend fun dropRecordedShares(ids: Set<String>): Boolean =
        withContext(io) {
            if (!ensureLoadedOnIo()) return@withContext false
            ids.forEach(deleteStaging)
            items.removeAll { it.id in ids }
            publishOnIo()
            persistAndFlushDeletesOnIo()
        }

    suspend fun clear() =
        withContext(io) {
            diskLoaded = true
            quarantineBoundPending = false
            recoveryBlocked = false
            activeAccountScope = null
            items.clear()
            bufferedBeforeLoad.clear()
            pendingStagingDeletes.clear()
            mutable.value = emptyList()
            deleteQueue()
        }

    internal suspend fun awaitIdle() = withContext(io) {}

    private fun ensureLoadedOnIo(): Boolean {
        if (!diskLoaded) {
            val persisted =
                try {
                    loadDisk()
                } catch (_: IOException) {
                    return false
                }
            diskLoaded = true
            val persistedIds = persisted.mapTo(mutableSetOf()) { it.id }
            val scope = activeAccountScope.takeUnless { quarantineBoundPending || recoveryBlocked }
            items.clear()
            items.addAll(persisted)
            items.addAll(
                bufferedBeforeLoad.filterNot { it.id in persistedIds }.map { share ->
                    if (share.targetAccountScope == null && scope != null) {
                        share.copy(targetAccountScope = scope)
                    } else {
                        share
                    }
                },
            )
            bufferedBeforeLoad.clear()
            if (quarantineBoundPending) stripBoundSharesOnIo()
            publishOnIo()
        }
        return true
    }

    private fun stripBoundSharesOnIo() {
        val boundIds = items.filter { it.targetAccountScope != null }.map { it.id }
        if (boundIds.isNotEmpty()) {
            items.removeAll { it.targetAccountScope != null }
            pendingStagingDeletes += boundIds
            publishOnIo()
        }
    }

    private fun publishOnIo() {
        mutable.value =
            if (diskLoaded && !quarantineBoundPending && !recoveryBlocked) {
                items.toList()
            } else {
                emptyList()
            }
    }

    private fun persistAndFlushDeletesOnIo(): Boolean {
        if (!diskLoaded) return false
        return try {
            saveDisk(items.toList())
            if (pendingStagingDeletes.isNotEmpty()) {
                pendingStagingDeletes.toList().forEach { id ->
                    deleteStaging(id)
                    pendingStagingDeletes.remove(id)
                }
            }
            true
        } catch (_: IOException) {
            false
        }
    }
}

/** A picker/share grant can disappear before the MIME query, not only while opening its stream. */
private fun ContentResolver.accessibleMimeType(uri: Uri): String? =
    try {
        getType(uri)
    } catch (_: SecurityException) {
        null
    }

private object ShareImageCopier {
    fun copyToDir(
        context: Context,
        uri: Uri,
        targetDir: File,
    ): String? {
        val resolver = context.contentResolver
        val mime = resolver.accessibleMimeType(uri)?.takeIf { it.startsWith("image/") }
        val bytes =
            mime?.let {
                try {
                    resolver.openInputStream(uri)?.use { it.readNBytes(MAX_SHARED_IMAGE_BYTES + 1) }
                } catch (_: IOException) {
                    null
                } catch (_: SecurityException) {
                    null
                }
            }
        val validBytes = bytes?.takeIf { it.size in 1..MAX_SHARED_IMAGE_BYTES }
        return if (mime != null && validBytes != null) {
            writeFile(targetDir, mime, validBytes)
        } else {
            null
        }
    }

    private fun writeFile(
        targetDir: File,
        mime: String,
        bytes: ByteArray,
    ): String? {
        val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "jpg"
        targetDir.mkdirs()
        val target = File(targetDir, "${UUID.randomUUID()}.$ext")
        return try {
            target.writeBytes(bytes)
            target.toUri().toString()
        } catch (_: IOException) {
            target.delete()
            null
        }
    }
}
