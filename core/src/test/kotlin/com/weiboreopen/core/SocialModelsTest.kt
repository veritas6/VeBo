package com.weiboreopen.core

import org.junit.Assert.assertEquals
import org.junit.Test

class SocialModelsTest {
    @Test
    fun `all visibility selections survive draft persistence and defaults remain public`() {
        for (visibility in PostVisibility.entries) {
            val draft =
                DraftPost(
                    "draft",
                    DraftMode.Publish,
                    text = "sample",
                    imageUris = listOf("content://sample/image"),
                    alsoRepost = true,
                    alsoComment = true,
                    visibility = visibility,
                    videoUri = "file:///sample/video.mp4",
                    declaration = ContentDeclaration.AiGenerated,
                    videoDisplayName = "sample-video.mp4",
                )
            assertEquals(draft, draft.toEntity().toDraft())
        }
        val old = DraftEntity("old", "Publish", null, null, "sample", 0)
        assertEquals(PostVisibility.Public, old.toDraft()?.visibility)
        val v3 = old.copy(optionsJson = """{"images":["content://sample/image"],"repost":true}""")
        assertEquals(PostVisibility.Public, v3.toDraft()?.visibility)
        assertEquals(true, v3.toDraft()?.alsoRepost)
        assertEquals(null, v3.toDraft()?.videoUri)
        assertEquals(ContentDeclaration.Unselected, v3.toDraft()?.declaration)
        assertEquals(null, v3.toDraft()?.videoDisplayName)
    }

    @Test
    fun `declaration choices preserve separate optional warning and legacy AI intent`() {
        val old = DraftEntity("old", "Publish", null, null, "sample", 0)
        assertEquals(
            ContentDeclaration.Unselected,
            old.copy(optionsJson = """{"aiGenerated":false}""").toDraft()?.declaration,
        )
        assertEquals(
            ContentDeclaration.AiGenerated,
            old.copy(optionsJson = """{"aiGenerated":true}""").toDraft()?.declaration,
        )
        for (choice in ContentDeclaration.entries) {
            for (warning in listOf(false, true)) {
                val draft =
                    DraftPost("id", DraftMode.Publish, text = "keep", declaration = choice, contentWarning = warning)
                assertEquals(draft, draft.toEntity().toDraft())
            }
        }
        for (value in listOf("\"FutureDeclaration\"", "null", "{}", "[]", "1", "true")) {
            val input = old.copy(optionsJson = """{"declaration":$value,"contentWarning":true}""")
            val draft = requireNotNull(input.toDraft())
            assertEquals("sample", draft.text)
            assertEquals(ContentDeclaration.Unrecognized, draft.declaration)
            assertEquals(true, draft.contentWarning)
            assertEquals(draft, draft.toEntity().toDraft())
        }
    }

    @Test
    fun `damaged options never restore as public or unselected`() {
        val legacy = DraftEntity("old", "Publish", null, null, "keep", 0)
        assertEquals(PostVisibility.Public, legacy.toDraft()?.visibility)
        assertEquals(ContentDeclaration.Unselected, legacy.toDraft()?.declaration)
        for (options in listOf("[]", "\"text\"", "null", "{", "", """{"images":{}}""")) {
            val restored = requireNotNull(legacy.copy(optionsJson = options).toDraft())
            assertEquals("old", restored.id)
            assertEquals("keep", restored.text)
            assertEquals(null, restored.visibility)
            assertEquals(ContentDeclaration.Unrecognized, restored.declaration)
            assertEquals(restored, restored.toEntity().toDraft())
        }
    }

    @Test
    fun `explicit unsupported audience never restores as public`() {
        for (value in listOf("\"Group\"", "\"FutureAudience\"", "null", "{}", "[]", "1", "true")) {
            val entity = DraftEntity("unknown", "Publish", null, null, "keep", 0, """{"visibility":$value}""")
            val draft = requireNotNull(entity.toDraft())
            assertEquals("keep", draft.text)
            assertEquals(null, draft.visibility)
            assertEquals(draft, draft.toEntity().toDraft())
        }
    }

    @Test
    fun `unread summary includes every category`() {
        assertEquals(0, UnreadSummary().total)
        assertEquals(15, UnreadSummary(1, 2, 3, 4, 5).total)
    }
}
