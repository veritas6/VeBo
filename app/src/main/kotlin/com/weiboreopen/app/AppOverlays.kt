package com.weiboreopen.app

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.net.toUri
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.SyncDialogSystemBars
import com.weiboreopen.app.design.WeiboAdaptiveContainer
import com.weiboreopen.app.design.WeiboButton
import com.weiboreopen.app.design.WeiboButtonVariant
import com.weiboreopen.app.design.findActivity
import com.weiboreopen.app.media.FullScreenImageViewer
import com.weiboreopen.app.media.ImageViewerActions
import com.weiboreopen.app.media.compressJpegForUpload
import com.weiboreopen.app.ui.components.CastDeviceItem
import com.weiboreopen.app.ui.components.CastDeviceSheet
import com.weiboreopen.app.ui.components.CastDeviceUiState
import com.weiboreopen.app.ui.components.StatusMoreCapabilities
import com.weiboreopen.app.ui.components.StatusSheetActions
import com.weiboreopen.app.ui.components.StatusSheetHost
import com.weiboreopen.app.ui.components.systemPlayerAvailable
import com.weiboreopen.app.ui.compose.ComposeMode
import com.weiboreopen.app.ui.compose.ComposeSheet
import com.weiboreopen.app.ui.compose.ComposeSheetActions
import com.weiboreopen.app.ui.compose.ComposeUiState
import com.weiboreopen.core.Playback
import com.weiboreopen.core.PostMedia
import com.weiboreopen.core.Status
import com.weiboreopen.core.WRITE_RESULT_UNCONFIRMED
import com.weiboreopen.core.WeiboComposer
import com.weiboreopen.core.WeiboResult
import com.weiboreopen.core.WeiboWriteResult
import com.weiboreopen.core.engine.DlnaDevice
import com.weiboreopen.core.engine.MuteRuleType
import com.weiboreopen.core.engine.SaveProgress
import com.weiboreopen.core.engine.buildSystemCastIntent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

@Composable
internal fun AppOverlays() {
    val app = LocalAppWorkspace.current
    val media = app.media
    if (media != null) {
        Box(Modifier.fillMaxSize()) {
            MediaOverlay(media)
            SnackbarHost(app.snackbar, Modifier.align(Alignment.BottomCenter))
        }
    }
    val editor by app.source.editor.state
        .collectAsState()
    editor?.let { key(it.effectiveDraftId) { EditorPane(it) } }
    (app.shareSheetPost ?: app.moreSheetPost)?.let { key(it.id) { StatusSheetOverlay(it) } }
    if (app.keywordPost != null) KeywordDialog()
}

@Composable
private fun StatusSheetOverlay(post: Status) {
    val app = LocalAppWorkspace.current
    val current = app.displayedStatus(post)
    val item = rememberCardItem(current) ?: return
    val darkTheme = LocalWeiboColors.current.isDark
    val capabilities =
        StatusMoreCapabilities(
            ownership = app.postOwnership(current),
            isFavorited = current.details.favorited == true,
            isSpecialFollow = app.specialFollows[current.author.id] == true,
            canGenerateLongImage = true,
            sourceLabel = current.sourceLabel,
            hasEditHistory = current.editCount > 0,
            messagesMuted = current.id in app.messageFilter.ids,
        )
    StatusSheetHost(
        item,
        capabilities,
        current.webPermalink(),
        app.shareSheetPost != null,
        StatusSheetActions(
            onMore = { app.handleStatusMoreAction(current, item, darkTheme, it) },
            onShare = { app.handleStatusShareAction(current, item, darkTheme, it) },
            onDismiss = {
                app.shareSheetPost = null
                app.moreSheetPost = null
            },
            onBack = { app.shareSheetPost = null },
        ),
    )
}

@Composable
private fun MediaOverlay(route: MediaPage.Images) {
    val app = LocalAppWorkspace.current
    val repository = app.repository
    val activity = LocalContext.current.findActivity()
    DisposableEffect(activity) {
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_FULL_USER
        onDispose { activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
    }
    FullScreenImageViewer(
        pictures = route.pictures,
        initialIndex = route.index,
        playerManager = app.model.player,
        tapToDismiss = true,
        onRefreshLivePhoto =
            route.owningPostId?.let { postId ->
                { index ->
                    val target = route.pictures.getOrNull(index)
                    target?.let {
                        app.source.request {
                            (repository.refreshLivePhotoUrl(postId, it) as? WeiboResult.Success)?.value
                        }
                    }
                }
            },
        actions =
            ImageViewerActions(
                onClose = { app.media = null },
                onSaveOriginal = { app.save(repository.saveImage(it, preventDuplicate = true)) },
                onShare = { app.shareImage(it) },
                onSaveAllImages = { app.save(repository.saveImages(it, preventDuplicate = true)) },
                onOfficialLogin = {
                    app.media = null
                    app.navigate(AppPage.Login())
                },
            ),
    )
}

private fun AppWorkspace.save(progress: Flow<SaveProgress>) = saveMedia(source, progress, ::notice)

internal fun saveMedia(
    source: AppSource,
    progress: Flow<SaveProgress>,
    notice: (String) -> Unit,
    onCompleted: ((MediaSaveOutcome) -> Unit)? = null,
) {
    source.scope.launch { collectMediaSave(progress, notice, onCompleted) }
}

internal enum class MediaSaveOutcome { New, Existing, Failed }

private fun mediaSaveOutcome(
    saved: Int,
    existed: Int,
    failed: Boolean,
): MediaSaveOutcome? =
    when {
        saved > 0 -> MediaSaveOutcome.New
        existed > 0 -> MediaSaveOutcome.Existing
        failed -> MediaSaveOutcome.Failed
        else -> null
    }

private fun mediaSaveMessage(
    saved: Int,
    existed: Int,
    failed: Int,
    lastError: String?,
): String? =
    when {
        saved + existed + failed > 1 && (failed > 0 || existed > 0) ->
            "已保存 $saved 项，已有 $existed 项，失败 $failed 项"
        lastError != null && saved == 0 && existed == 0 -> lastError
        saved > 1 -> "已保存 $saved 张图片到系统相册"
        saved == 1 -> "已保存到系统相册"
        existed > 0 -> "相册中已存在，未重复保存"
        else -> null
    }

internal suspend fun collectMediaSave(
    progress: Flow<SaveProgress>,
    notice: (String) -> Unit,
    onCompleted: ((MediaSaveOutcome) -> Unit)? = null,
) {
    var saved = 0
    var existed = 0
    var failed = 0
    var lastError: String? = null
    progress.collect { state ->
        when (state) {
            is SaveProgress.Saved -> if (state.alreadyExisted) existed++ else saved++
            is SaveProgress.Failed -> {
                failed++
                lastError = state.reason
            }
            is SaveProgress.Downloading -> Unit
        }
    }
    mediaSaveMessage(saved, existed, failed, lastError)?.let(notice)
    if (onCompleted != null) mediaSaveOutcome(saved, existed, failed > 0)?.let(onCompleted)
}

private fun AppWorkspace.shareImage(picture: PostMedia.Picture) {
    scope.launch {
        repository.saveImage(picture, preventDuplicate = true).collect { state ->
            when (state) {
                is SaveProgress.Saved -> {
                    val send =
                        Intent(Intent.ACTION_SEND)
                            .setType("image/*")
                            .putExtra(Intent.EXTRA_STREAM, state.uri)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    context.startActivity(context.buildShareChooserIntent(send, "分享原图"))
                }
                is SaveProgress.Failed -> notice(state.reason)
                is SaveProgress.Downloading -> Unit
            }
        }
    }
}

@Composable
internal fun CastPane(
    video: Playback,
    source: AppSource,
    pause: () -> Unit,
    notice: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var devices by remember(video) { mutableStateOf(emptyList<DlnaDevice>()) }
    var state by remember(video) { mutableStateOf(CastDeviceUiState()) }
    LaunchedEffect(video) {
        try {
            devices = source.request { source.repository.discoverCastDevices() }
            state =
                CastDeviceUiState(
                    devices.mapIndexed { index, device ->
                        CastDeviceItem(index.toString(), device.name)
                    },
                    discovering = false,
                )
        } catch (_: IOException) {
            state = CastDeviceUiState(discovering = false, error = "暂时无法查找投屏设备")
        }
    }
    CastDeviceSheet(
        state.copy(systemPlayerEnabled = systemPlayerAvailable(video.url)),
        onDeviceClick = { device ->
            if (state.connectingId == null) {
                state = state.copy(connectingId = device.id)
                scope.launch {
                    val result = source.request { source.repository.castVideo(devices[device.id.toInt()], video.url) }
                    if (result.isSuccess) {
                        pause()
                        onDismiss()
                        notice("已发送到投屏设备")
                    } else {
                        state = state.copy(connectingId = null, error = "投屏连接失败，请重试")
                    }
                }
            }
        },
        onSystemPlayer = {
            try {
                context.startActivity(buildSystemCastIntent(video.url))
            } catch (_: ActivityNotFoundException) {
                state = state.copy(error = "没有可播放此视频的应用")
            } catch (_: IllegalArgumentException) {
                state = state.copy(error = "此视频无法通过系统播放器打开")
            }
        },
        onDismiss = onDismiss,
    )
}

@Composable
private fun EditorPane(state: ComposeUiState) {
    val app = LocalAppWorkspace.current
    val editor = app.source.editor
    var showingDraftBox by remember { mutableStateOf(false) }
    var restoreDraftInput by remember { mutableStateOf(false) }
    val editorState = rememberSaveableStateHolder()
    if (showingDraftBox) {
        EditorDraftBox(editor, state.effectiveDraftId, back = { showingDraftBox = false })
        return
    }
    editorState.SaveableStateProvider(state.effectiveDraftId) {
        EditorContent(
            state,
            onOpenDraftBox = { resumeInput ->
                restoreDraftInput = resumeInput
                showingDraftBox = true
            },
            restoreDraftInput = restoreDraftInput,
            onDraftInputRestored = { restoreDraftInput = false },
        )
    }
}

@Composable
private fun EditorContent(
    state: ComposeUiState,
    onOpenDraftBox: (Boolean) -> Unit,
    restoreDraftInput: Boolean,
    onDraftInputRestored: () -> Unit,
) {
    val app = LocalAppWorkspace.current
    val editor = app.source.editor
    val repository = app.repository
    val context = app.context.applicationContext
    val catalog = rememberEmojiCatalog(app)
    val emojis =
        remember(catalog) {
            catalog
                ?.entries
                ?.values
                ?.toList()
                .orEmpty()
        }
    val mentions = remember(app, state.mode) { app.knownAuthorNames() }
    ComposeSheet(
        state = state,
        actions =
            ComposeSheetActions(
                onStateChange = editor::update,
                onDismiss = { editor.close() },
                onSubmit = {
                    val compress = app.model.readerPreferences.value.mediaReading.pictures.compressJpegUploads
                    editor.submit { sendDraft(context, repository, it, compress) }
                },
                onEmojiUsed = { shortcode ->
                    app.recentEmoji.remove(shortcode)
                    app.recentEmoji.add(0, shortcode)
                },
                onOpenDraftBox = onOpenDraftBox,
                restoreDraftInput = restoreDraftInput,
                onDraftInputRestored = onDraftInputRestored,
            ),
        emojiCatalog = emojis,
        recentEmoji = app.recentEmoji,
        mentionSuggestions = mentions,
        importPickedImages = { uris ->
            withContext(Dispatchers.IO) { copyDraftImagesToAccount(context, app.source.accountScope, uris) }
        },
        importPickedVideo = { uri ->
            withContext(Dispatchers.IO) { copyDraftVideoToAccount(context, app.source.accountScope, uri) }
        },
    )
}

@Composable
private fun EditorDraftBox(
    editor: DraftEditor,
    activeDraftId: String,
    back: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var switching by remember { mutableStateOf(false) }
    val dismiss = { if (!switching) back() }
    Dialog(
        onDismissRequest = dismiss,
        properties =
            DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
                dismissOnClickOutside = false,
            ),
    ) {
        SyncDialogSystemBars(darkBackground = LocalWeiboColors.current.isDark)
        WeiboAdaptiveContainer(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
            DraftBoxPane(dismiss, activeDraftId) { draft ->
                if (!switching) {
                    switching = true
                    scope.launch {
                        editor.switchFromDraftBox(draft)
                        back()
                    }
                }
            }
        }
    }
}

internal suspend fun sendDraft(
    context: Context,
    composer: WeiboComposer,
    state: ComposeUiState,
    compressJpegUploads: Boolean,
): String? {
    val id = state.toDraft().id
    val result =
        when (val mode = state.mode) {
            ComposeMode.NewPost -> publishDraft(context, composer, state, id, compressJpegUploads)
            is ComposeMode.Comment ->
                composer.createCommentFromDraft(state) { source ->
                    uploadDraftImage(context, composer, source, compressJpegUploads)
                }
            is ComposeMode.Reply -> composer.replyComment(mode.statusId, mode.commentId, state.text, id)
            is ComposeMode.Repost -> composer.repost(mode.statusId, state.text, id, state.alsoComment)
        }
    return when {
        result.success -> {
            Toast.makeText(context, "已发送", Toast.LENGTH_SHORT).show()
            null
        }
        result.sessionChallenge -> "登录状态已过期，请重新验证"
        result.reason == WRITE_RESULT_UNCONFIRMED -> WRITE_RESULT_UNCONFIRMED
        else -> "发送失败，草稿已保留"
    }
}

internal suspend fun publishDraft(
    context: Context,
    composer: WeiboComposer,
    state: ComposeUiState,
    draftId: String,
    compressJpegUploads: Boolean,
): WeiboWriteResult {
    val blocked = state.unsupportedPublishReason
    val visibility = state.visibility
    return if (blocked != null || visibility == null) {
        WeiboWriteResult(false, reason = blocked ?: "请重新选择阅读权限后再发布。")
    } else {
        val ids = mutableListOf<String>()
        for (source in state.imageUris) {
            val uploaded = uploadDraftImage(context, composer, source, compressJpegUploads)
            val id = uploaded.id
            if (!uploaded.success || id == null) return uploaded
            ids += id
        }
        composer.publishStatus(state.text, ids, draftId, visibility)
    }
}

private const val MAX_UPLOAD_BYTES = 20 * 1024 * 1024

private suspend fun uploadDraftImage(
    context: Context,
    composer: WeiboComposer,
    source: String,
    compressJpegUploads: Boolean,
): WeiboWriteResult {
    val uri = source.toUri()
    val (bytes, type) =
        withContext(Dispatchers.IO) {
            val resolver = context.contentResolver
            val detected =
                resolver.getType(uri)
                    ?: MimeTypeMap
                        .getFileExtensionFromUrl(source)
                        ?.lowercase()
                        ?.let(MimeTypeMap.getSingleton()::getMimeTypeFromExtension)
            val type = detected.orEmpty()
            val bytes = resolver.openInputStream(uri)?.use { it.readNBytes(MAX_UPLOAD_BYTES + 1) }
            val prepared =
                if (bytes == null || bytes.isEmpty() || bytes.size > MAX_UPLOAD_BYTES) {
                    null
                } else if (compressJpegUploads && type == "image/jpeg") {
                    compressJpegForUpload(bytes)
                } else {
                    bytes
                }
            prepared to type
        }
    return if (bytes == null || bytes.size > MAX_UPLOAD_BYTES || !type.startsWith("image/")) {
        WeiboWriteResult(false)
    } else {
        composer.uploadPicture(bytes, type)
    }
}

@Composable
private fun KeywordDialog() {
    val app = LocalAppWorkspace.current
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = { app.keywordPost = null },
        title = { Text("按关键词屏蔽") },
        text = { OutlinedTextField(text, { text = it }, label = { Text("关键词") }, singleLine = true) },
        confirmButton = {
            WeiboButton("屏蔽", enabled = text.isNotBlank(), onClick = {
                app.addRule(MuteRuleType.KEYWORD, text)
                app.keywordPost = null
            })
        },
        dismissButton = { WeiboButton("取消", { app.keywordPost = null }, variant = WeiboButtonVariant.Ghost) },
    )
}
