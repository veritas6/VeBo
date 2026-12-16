package com.weiboreopen.core

import android.content.SharedPreferences
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ReaderPreferencesTest {
    @Test
    fun `stalled hydration allows preference reads and preserves queued edits`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val storage =
            preferences(mutableMapOf("preferences" to """{"fontScale":"Large"}""")) {
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS))
            }
        val store = ReaderPreferencesStore(storage)
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            assertEquals(ReaderPreferences(), store.preferences.value)
            store.update { it.copy(fabOnLeft = true) }
        } finally {
            release.countDown()
        }
        runBlocking { store.hydrate() }
        assertEquals(ReaderPreferences(fontScale = FontScale.Large, fabOnLeft = true), store.preferences.value)
    }

    @Test
    fun `preferences update persists and old values reload`() {
        val values = mutableMapOf<String, String>()
        val storage = preferences(values)
        val store = hydrated(storage)
        assertEquals(ReaderPreferences(), store.preferences.value)
        val expected =
            ReaderPreferences(
                FontScale.ExtraLarge,
                LineSpacing.Relaxed,
                true,
                true,
                true,
                useCustomTabs = false,
            )
        store.update { expected }
        assertEquals(expected, store.preferences.value)
        assertEquals(expected, hydrated(storage).preferences.value)
        values["preferences"] = """{"fontScale":"Large","futureField":true}"""
        assertEquals(ReaderPreferences(fontScale = FontScale.Large), hydrated(storage).preferences.value)
        values["preferences"] = "bad json"
        assertEquals(ReaderPreferences(), hydrated(storage).preferences.value)
    }

    @Test
    fun `upgrading a landscape preference keeps other settings and drops the old orientation on update`() {
        val values =
            mutableMapOf(
                "preferences" to
                    """
                    {"readingOrientation":"Landscape","fontScale":"Large","mediaReading":{"videoFullscreen":true}}
                    """.trimIndent(),
            )
        val storage = preferences(values)
        val store = hydrated(storage)
        val expected =
            ReaderPreferences(
                fontScale = FontScale.Large,
                mediaReading = MediaReadingPreferences(videoFullscreen = true),
            )
        assertEquals(expected, store.preferences.value)

        store.update { it.copy(keepDockVisible = true) }

        assertEquals(expected.copy(keepDockVisible = true), hydrated(storage).preferences.value)
        assertFalse(values.getValue("preferences").contains("readingOrientation"))
    }

    @Test
    fun `legacy feed preferences keep previews until full text is explicitly enabled`() {
        val storage = preferences(mutableMapOf("preferences" to """{"feedReading":{"fastScroll":true}}"""))
        val store = hydrated(storage)
        assertFalse(store.preferences.value.feedReading.expandFullText)
        store.update { it.copy(feedReading = it.feedReading.copy(expandFullText = true)) }
        val restored = hydrated(storage).preferences.value.feedReading
        assertTrue(restored.expandFullText)
        assertTrue(restored.fastScroll)
    }

    @Test
    fun `media and interaction choices survive store recreation`() {
        val storage = preferences(mutableMapOf())
        val store = hydrated(storage)
        val media =
            MediaReadingPreferences(
                videoFullscreen = true,
                closeVideoOnEnd = true,
                videoGestures = false,
                videoQuality = VideoQualityPreference.DataSaver,
                showCommentPictures = false,
                showAvatars = false,
                showReplyPreviews = false,
                directMessageEnterSends = true,
                hapticsEnabled = false,
                pictures =
                    PictureReadingPreferences(
                        true,
                        false,
                        "合成图片",
                        "合成视频",
                        compressJpegUploads = true,
                        animateFeedImages = true,
                        loadImagesWhenIdle = true,
                        longImageMediaMode = LongImageMediaMode.Expanded,
                        viewOriginal = false,
                    ),
            )
        store.update { it.copy(mediaReading = media) }
        assertEquals(media, hydrated(storage).preferences.value.mediaReading)
        val legacy =
            preferences(
                mutableMapOf(
                    "preferences" to """{"mediaReading":{"pictures":{"saveOriginal":false}}}""",
                ),
            )
        val legacyPictures =
            hydrated(legacy)
                .preferences.value.mediaReading.pictures
        assertEquals("VeBo", legacyPictures.pictureAlbum)
        assertEquals("VeBo", legacyPictures.videoAlbum)
        assertTrue(legacyPictures.viewOriginal)
        assertFalse(legacyPictures.saveOriginal)
        assertEquals(LongImageMediaMode.Thumbnail, legacyPictures.longImageMediaMode)
    }

    @Test
    fun `migrate each old default once and keep later explicit choices`() {
        val defaults = PictureReadingPreferences()
        assertEquals("VeBo", defaults.pictureAlbum)
        assertEquals("VeBo", defaults.videoAlbum)
        val choices = listOf("WeiboReopen" to "剪辑", "旅行" to "WeiboReopen", "WeiboReopen" to "WeiboReopen")
        for ((picture, video) in choices) {
            val values =
                mutableMapOf(
                    "preferences" to
                        """
                        {"fontScale":"Large","mediaReading":{"pictures":{
                            "pictureAlbum":"$picture","videoAlbum":"$video"
                        }}}
                        """.trimIndent(),
                )
            val storage = preferences(values)
            val store = hydrated(storage)
            val migrated = store.preferences.value.mediaReading.pictures
            assertEquals(if (picture == "旅行") picture else "VeBo", migrated.pictureAlbum)
            assertEquals(if (video == "剪辑") video else "VeBo", migrated.videoAlbum)
            assertFalse(values.getValue("preferences").contains("WeiboReopen"))
            assertEquals(store.preferences.value, hydrated(storage).preferences.value)
            store.update {
                val chosen = migrated.copy(pictureAlbum = "WeiboReopen", videoAlbum = "WeiboReopen")
                it.copy(mediaReading = it.mediaReading.copy(pictures = chosen))
            }
            val restored = hydrated(storage).preferences.value
            assertEquals(FontScale.Large, restored.fontScale)
            assertEquals("WeiboReopen", restored.mediaReading.pictures.pictureAlbum)
            assertEquals("WeiboReopen", restored.mediaReading.pictures.videoAlbum)
        }
    }

    @Test
    fun `first edit after omitted album fields may select the former default`() {
        val old = """{"mediaReading":{"pictures":{"viewOriginal":false}}}"""
        val storage = preferences(mutableMapOf("preferences" to old))
        hydrated(storage).update {
            val pictures = it.mediaReading.pictures.copy(videoAlbum = "WeiboReopen")
            it.copy(mediaReading = it.mediaReading.copy(pictures = pictures))
        }
        val restored =
            hydrated(storage)
                .preferences.value.mediaReading.pictures
        assertEquals("VeBo", restored.pictureAlbum)
        assertEquals("WeiboReopen", restored.videoAlbum)
        assertFalse(restored.viewOriginal)
    }

    @Test
    fun `feed choices and album names persist without changing actual unread counts`() {
        val storage = preferences(mutableMapOf())
        val feed =
            FeedReadingPreferences(
                false,
                false,
                false,
                true,
                UnreadBadgePreferences(likes = false),
                hotCommentPreview = true,
            )
        hydrated(storage).update { it.copy(feedReading = feed) }
        assertEquals(feed, hydrated(storage).preferences.value.feedReading)
        val summary = UnreadSummary(comments = 2, likes = 5, directMessages = 1)
        assertEquals(3, feed.unreadBadges.apply(summary).total)
        assertEquals(8, summary.total)
        assertEquals(
            "合成相册",
            com.weiboreopen.core.engine
                .normalizedAlbumName(" 合成相册 "),
        )
        listOf("../other", "a/b", "..", "").forEach {
            assertEquals(
                "VeBo",
                com.weiboreopen.core.engine
                    .normalizedAlbumName(it),
            )
        }
    }

    @Test
    fun `explicit video quality overrides metering and uses supplied resolution labels`() {
        val variants =
            listOf(
                Playback("a", "720p", null, null),
                Playback("b", "1080p", null, null),
                Playback("c", "480p", null, null),
                Playback("d", null, null, null),
            )
        assertEquals(1, NetworkQualityAdvisor.choosePreferredVideoIndex(variants, false, VideoQualityPreference.Clear))
        assertEquals(
            2,
            NetworkQualityAdvisor.choosePreferredVideoIndex(variants, true, VideoQualityPreference.DataSaver),
        )
        assertEquals(0, NetworkQualityAdvisor.choosePreferredVideoIndex(variants, false))
        assertEquals(1, NetworkQualityAdvisor.choosePreferredVideoIndex(variants, true))
        assertEquals(
            0,
            NetworkQualityAdvisor.choosePreferredVideoIndex(
                listOf(variants.last()),
                true,
                VideoQualityPreference.DataSaver,
            ),
        )
        assertEquals(
            0,
            NetworkQualityAdvisor.choosePreferredVideoIndex(emptyList(), false, VideoQualityPreference.Clear),
        )
    }

    @Test
    fun `video resolution adapts to metering regardless of order and orientation`() {
        val variants =
            listOf(
                Playback("a", "HD", 1280, 720),
                Playback("b", "FHD", 1080, 1920),
                Playback("c", "SD", 640, 360),
                Playback("d", null, null, null),
            )
        assertEquals(1, NetworkQualityAdvisor.choosePreferredVideoIndex(variants, true))
        assertEquals(0, NetworkQualityAdvisor.choosePreferredVideoIndex(variants, false))
        assertEquals(
            1,
            NetworkQualityAdvisor.choosePreferredVideoIndex(listOf(variants[1], Playback("e", null, 800, 900)), false),
        )
        assertEquals(0, NetworkQualityAdvisor.choosePreferredVideoIndex(emptyList(), true))
        assertEquals(0, NetworkQualityAdvisor.choosePreferredVideoIndex(listOf(variants.last()), false))
    }

    private fun hydrated(storage: SharedPreferences): ReaderPreferencesStore =
        ReaderPreferencesStore(storage).also { runBlocking { it.hydrate() } }

    private fun preferences(
        values: MutableMap<String, String>,
        beforeRead: () -> Unit = {},
    ): SharedPreferences {
        val editor =
            Proxy.newProxyInstance(
                javaClass.classLoader,
                arrayOf(SharedPreferences.Editor::class.java),
            ) { proxy, method, args ->
                when (method.name) {
                    "putString" -> {
                        values[args[0] as String] = args[1] as String
                        proxy
                    }
                    "apply" -> null
                    else -> error(method.name)
                }
            } as SharedPreferences.Editor
        return Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(SharedPreferences::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getString" -> {
                    beforeRead()
                    values[args[0] as String] ?: args[1]
                }
                "edit" -> editor
                else -> error(method.name)
            }
        } as SharedPreferences
    }
}
