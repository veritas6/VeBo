package com.weiboreopen.app.ui.detail

import androidx.compose.ui.graphics.ColorMatrixColorFilter
import com.weiboreopen.app.design.ReaderStyle
import com.weiboreopen.app.design.WeiboTypography
import com.weiboreopen.app.design.oledThumbnailDimColorFilter
import com.weiboreopen.app.design.scaledBodyPrimary
import com.weiboreopen.app.design.scaledBodySecondary
import com.weiboreopen.app.ui.components.StatusCardItem
import com.weiboreopen.core.Author
import com.weiboreopen.core.FontScale
import com.weiboreopen.core.LineSpacing
import com.weiboreopen.core.StatusEditRevision
import com.weiboreopen.core.TextSpan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class DetailTabsAndStyleTest {
    @Test
    fun `reader styles scale font and line height independently for every preference combination`() {
        for (font in FontScale.entries) {
            for (spacing in LineSpacing.entries) {
                val reader = ReaderStyle(font, spacing)
                val styles =
                    listOf(
                        WeiboTypography.bodyPrimary to reader.scaledBodyPrimary(),
                        WeiboTypography.bodySecondary to reader.scaledBodySecondary(),
                    )
                styles.forEach { (base, scaled) ->
                    assertEquals(base.fontSize.value * font.multiplier, scaled.fontSize.value, 0.001f)
                    val height = base.lineHeight.value * font.multiplier * spacing.multiplier
                    assertEquals(height, scaled.lineHeight.value, 0.001f)
                    assertEquals(base.fontFamily, scaled.fontFamily)
                    assertEquals(base.fontWeight, scaled.fontWeight)
                }
            }
        }
    }

    @Test
    fun `reader defaults preserve the original typography and tap like behavior`() {
        val defaults = ReaderStyle()
        assertEquals(WeiboTypography.bodyPrimary, defaults.scaledBodyPrimary())
        assertEquals(WeiboTypography.bodySecondary, defaults.scaledBodySecondary())
        assertFalse(defaults.longPressToLike)
    }

    @Test
    fun `only dark thumbnails get an RGB dim filter that keeps alpha unchanged`() {
        assertNull(oledThumbnailDimColorFilter(false))
        val filter = oledThumbnailDimColorFilter(true) as ColorMatrixColorFilter
        val matrix = filter.copyColorMatrix()
        assertEquals(0.86f, matrix[0, 0], 0.001f)
        assertEquals(0.86f, matrix[1, 1], 0.001f)
        assertEquals(0.86f, matrix[2, 2], 0.001f)
        assertEquals(1f, matrix[3, 3], 0.001f)
    }

    @Test
    fun `detail starts on comments with no pending secondary tab state`() {
        val defaults = DetailUiState()
        assertEquals(listOf("评论", "转发", "赞"), DetailTab.entries.map { it.label })
        assertEquals(DetailTab.Comments, defaults.activeTab)
        assertEquals(CommentSort.Hot, defaults.sort)
        assertTrue(defaults.reposts.isEmpty())
        assertTrue(defaults.likes.isEmpty())
        assertFalse(defaults.repostsLoading)
        assertFalse(defaults.likesLoading)
        assertFalse(defaults.hasMoreLikes)
        assertFalse(defaults.hasMoreReposts)
        assertNull(defaults.repostsError)
        assertNull(defaults.likesError)
        assertNull(defaults.editHistory)
        assertFalse(defaults.editHistoryLoading)
    }

    @Test
    fun `switching tabs preserves other tab contents and independent pagination and history`() {
        val author = Author("u1", "合成作者", null)
        val spans = listOf(TextSpan.Plain("正文"))
        val status = StatusCardItem("s1", author, "刚刚", spans)
        val comment = CommentItem("c1", author, spans, "刚刚")
        val revision = StatusEditRevision(1, "初稿", null)
        val state =
            DetailUiState(
                status = StatusDetailItem(status),
                comments = listOf(comment),
                sort = CommentSort.Latest,
                reposts = listOf(status.copy(id = "r1")),
                likes = listOf(author),
                likesLoading = true,
                repostsError = "暂时无法加载转发",
                hasMoreReposts = true,
                editHistory = listOf(revision),
            )
        for (tab in DetailTab.entries) {
            val switched = state.copy(activeTab = tab)
            assertEquals(tab, switched.activeTab)
            assertEquals(state, switched.copy(activeTab = state.activeTab))
        }
    }
}
