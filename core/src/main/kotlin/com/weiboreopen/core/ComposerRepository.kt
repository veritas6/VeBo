package com.weiboreopen.core

import android.graphics.BitmapFactory
import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

interface WeiboDrafts {
    fun observeDrafts(): Flow<List<DraftPost>>

    fun observeDraft(id: String): Flow<DraftPost?>

    suspend fun readDraft(id: String): DraftPost?

    suspend fun saveDraft(draft: DraftPost)

    suspend fun deleteDraft(id: String)
}

interface WeiboComposer : WeiboDrafts {
    suspend fun cachedStatus(id: String): Status?

    suspend fun createComment(
        statusId: String,
        text: String,
        isRepost: Boolean = false,
        draftId: String? = null,
        commentImageBytes: ByteArray? = null,
        picId: String? = null,
    ): WeiboWriteResult

    suspend fun replyComment(
        statusId: String,
        commentId: String,
        text: String,
        draftId: String? = null,
    ): WeiboWriteResult

    suspend fun repost(
        statusId: String,
        text: String,
        draftId: String? = null,
        alsoComment: Boolean = false,
    ): WeiboWriteResult

    suspend fun uploadPicture(
        bytes: ByteArray,
        mimeType: String,
    ): WeiboWriteResult

    suspend fun publishStatus(
        text: String,
        picIds: List<String> = emptyList(),
        draftId: String? = null,
        visibility: PostVisibility = PostVisibility.Public,
    ): WeiboWriteResult
}

private class RoomDrafts(
    private val dao: DraftDao,
) : WeiboDrafts {
    override fun observeDrafts(): Flow<List<DraftPost>> =
        dao
            .observeDrafts()
            .map { rows -> rows.mapNotNull(DraftEntity::toDraft) }
            .flowOn(Dispatchers.Default)

    override fun observeDraft(id: String): Flow<DraftPost?> =
        dao
            .observeDraft(id)
            .distinctUntilChanged()
            .map { it?.toDraft() }
            .flowOn(Dispatchers.Default)

    override suspend fun readDraft(id: String): DraftPost? =
        withContext(Dispatchers.Default) { dao.readDraft(id)?.toDraft() }

    override suspend fun saveDraft(draft: DraftPost) {
        val updated = if (draft.updatedAtMs == 0L) draft.copy(updatedAtMs = System.currentTimeMillis()) else draft
        val entity = withContext(Dispatchers.Default) { updated.toEntity() }
        dao.putDraft(entity)
    }

    override suspend fun deleteDraft(id: String) = dao.deleteDraft(id)
}

internal class ComposerRepository(
    private val api: WeiboAjaxClient,
    private val payloads: WeiboPayloads,
    private val database: WeiboDatabase,
) : WeiboComposer,
    WeiboDrafts by RoomDrafts(database.drafts()) {
    private val dao get() = database.drafts()

    override suspend fun cachedStatus(id: String): Status? =
        withContext(Dispatchers.Default) { database.timelineRows().readStatus(id)?.toStatus() }

    override suspend fun createComment(
        statusId: String,
        text: String,
        isRepost: Boolean,
        draftId: String?,
        commentImageBytes: ByteArray?,
        picId: String?,
    ): WeiboWriteResult =
        submit(
            DraftPost(draftId ?: "comment:$statusId", DraftMode.Comment, statusId, text = text, alsoRepost = isRepost),
        ) submitComment@{
            var imageId = picId?.takeUnless(String::isBlank)
            if (imageId == null && commentImageBytes != null) {
                val mimeType =
                    commentImageMimeType(commentImageBytes)
                        ?: return@submitComment WeiboWriteResult(false, reason = "无法识别评论图片格式")
                val upload = uploadPicture(commentImageBytes, mimeType)
                if (!upload.success) return@submitComment upload
                imageId = upload.id
            }
            api.createComment(statusId, text, isRepost, picId = imageId).toWriteResult()
        }

    override suspend fun replyComment(
        statusId: String,
        commentId: String,
        text: String,
        draftId: String?,
    ): WeiboWriteResult =
        submit(DraftPost(draftId ?: "reply:$statusId:$commentId", DraftMode.Reply, statusId, commentId, text)) {
            api.replyComment(statusId, commentId, text).toWriteResult()
        }

    override suspend fun repost(
        statusId: String,
        text: String,
        draftId: String?,
        alsoComment: Boolean,
    ): WeiboWriteResult =
        submit(
            DraftPost(
                draftId ?: "repost:$statusId",
                DraftMode.Repost,
                statusId,
                text = text,
                alsoComment = alsoComment,
            ),
        ) { api.repost(statusId, text, alsoComment).toWriteResult() }

    override suspend fun uploadPicture(
        bytes: ByteArray,
        mimeType: String,
    ): WeiboWriteResult {
        val reply = api.uploadPicture(bytes, mimeType)
        val result = withContext(Dispatchers.Default) { payloads.writeResult(reply, upload = true) }
        return if (result.success && result.id == null) WeiboWriteResult(false, reason = "上传响应缺少图片 ID") else result
    }

    override suspend fun publishStatus(
        text: String,
        picIds: List<String>,
        draftId: String?,
        visibility: PostVisibility,
    ): WeiboWriteResult =
        submit(DraftPost(draftId ?: "publish", DraftMode.Publish, text = text, visibility = visibility)) {
            api.publishStatus(text, picIds, visibility).toWriteResult()
        }

    private suspend fun submit(
        draft: DraftPost,
        request: suspend () -> WeiboWriteResult,
    ): WeiboWriteResult {
        val pending =
            database.withTransaction {
                val existing = dao.readDraft(draft.id)?.toDraft()
                val sameTarget = existing?.mode == draft.mode && existing.targetStatusId == draft.targetStatusId
                val summary = existing?.repostTargetSummary.takeIf { sameTarget && draft.mode == DraftMode.Repost }
                val saved =
                    draft
                        .copy(
                            imageUris = existing?.imageUris.orEmpty(),
                            updatedAtMs = System.currentTimeMillis(),
                            repostTargetSummary = summary,
                        ).toEntity()
                dao.putDraft(saved)
                saved
            }
        val result = request()
        if (result.success) {
            database.withTransaction {
                if (draft.mode == DraftMode.Comment || draft.mode == DraftMode.Reply) {
                    draft.targetStatusId?.let { statusId ->
                        val id =
                            result.comment?.id ?: result.id ?: java.util.UUID
                                .randomUUID()
                                .toString()
                        database.sentComments().upsert(
                            SentCommentEntity(id, statusId, draft.text, System.currentTimeMillis()),
                        )
                    }
                }
                if (dao.readDraft(pending.id) == pending) dao.deleteDraft(pending.id)
            }
        }
        return result
    }

    private suspend fun ApiResult.toWriteResult(): WeiboWriteResult =
        withContext(Dispatchers.Default) { payloads.writeResult(this@toWriteResult) }
}

private suspend fun commentImageMimeType(bytes: ByteArray): String? =
    withContext(Dispatchers.Default) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        bounds.outMimeType?.takeIf { it.startsWith("image/") }
    }
