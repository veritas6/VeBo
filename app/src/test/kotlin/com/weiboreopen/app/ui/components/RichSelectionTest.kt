package com.weiboreopen.app.ui.components

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import com.weiboreopen.core.TextSpan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class RichSelectionTest {
    @Test
    fun underlyingSelectableTextPreservesLinksEmojiAndNewlines() {
        val spans =
            listOf(
                TextSpan.Plain("第一行\n"),
                TextSpan.InlineEmoji("[期待]", "https://example.test/emoji.png"),
                TextSpan.Plain(" "),
                TextSpan.Accent("https://example.test/article"),
                TextSpan.Plain("\n"),
                TextSpan.Accent("@离线用户"),
                TextSpan.Plain(" "),
                TextSpan.Accent("#话题#"),
            )
        val annotated = annotateStatus(spans, Color.Black, mutableStateOf(RichTextActions({}, {}, {}))) { true }
        assertEquals(spans.joinToString("") { it.text }, annotated.text)
        assertTrue(annotated.getLinkAnnotations(0, annotated.length).size == 3)
        assertEquals(
            "https://example.test/article",
            annotated.text.substring(
                annotated.text.indexOf("https:"),
                annotated.text.indexOf("\n", annotated.text.indexOf("https:")),
            ),
        )
    }
}
