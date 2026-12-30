package com.weiboreopen.core

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaRefreshContractTest {
    private val post = requireNotNull(WeiboPayloads().status(Json.parseToJsonElement("""{"id":42}""")))
    private val original = PostMedia.Video(null, listOf(Playback("a?old", "hd", 1280, 720)), "a")
    private val fresh = original.copy(variants = listOf(original.variants.single().copy(url = "a?new")))
    private val other = fresh.copy(objectId = "b", variants = listOf(fresh.variants.single().copy(url = "b")))

    private fun replacement(vararg videos: PostMedia.Video): String? {
        val previous = post.copy(media = listOf(original))
        val updated = post.copy(media = videos.toList())
        return previous.refreshedUrl(updated, 0, original.variants.single())
    }

    @Test
    fun rawPlaylistCannotInheritAnotherClipsAddress() {
        val urls = listOf("a?old", "b")
        assertNull(urls.resolveRefresh(0, listOf("b")))
        assertEquals("a?new", urls.resolveRefresh(0, listOf("b", "a?new")))
        assertNull(urls.resolveRefresh(0, listOf("a?new", "a?duplicate")))
        assertEquals("new", listOf("old").resolveRefresh(0, listOf("new")))
    }

    @Test
    fun reorderedPlaylistFollowsObject() {
        assertEquals("a?new", replacement(other, fresh))
    }

    @Test
    fun removedObjectDoesNotInheritItsIndex() {
        assertNull(replacement(other))
    }

    @Test
    fun uniqueFallbackRequiresCoverOrMediaPathWithoutSignature() {
        val old = original.copy(objectId = null)
        val next = fresh.copy(objectId = null)
        assertEquals(next, old.refreshedIn(listOf(other, next)))
        assertNull(old.refreshedIn(listOf(other)))
        assertNull(old.refreshedIn(listOf(next, next)))
        val covered = old.copy(cover = "a.jpg?old")
        val changed = other.copy(cover = "a.jpg?new")
        assertEquals(changed, covered.refreshedIn(listOf(other, changed)))
        assertNull(original.copy(cover = changed.cover).refreshedIn(listOf(changed)))
    }

    @Test
    fun livePhotoMatchesUniqueCoverAndOnlySignedWrapperCanReuseAddress() {
        val picture = PostMedia.Picture("a.jpg?old", "wrapper", null)
        val updated = picture.copy(url = "a.jpg?new")
        val unrelated = picture.copy(url = "b.jpg")
        assertEquals(updated, picture.refreshedIn(listOf(unrelated, updated)))
        assertNull(picture.refreshedIn(listOf(unrelated)))
        assertNull(picture.refreshedIn(listOf(updated, updated)))
        val wrapper = PlaybackUrls(requireNotNull(picture.livePhoto))
        val retry = VideoUrlRecovery()
        assertTrue(retry.start(403, signedUrl = true, allowSameUrl = true))
        assertTrue(retry.accepts(wrapper, wrapper))
        assertFalse(retry.start(403, signedUrl = true, allowSameUrl = true))
        assertFalse(VideoUrlRecovery().accepts(wrapper, wrapper))
    }

    @Test
    fun pairedTracksRequireBothUrlsAndOnlyOneAttempt() {
        val pair = PlaybackUrls("a", "sound")
        val retry = VideoUrlRecovery()
        assertTrue(retry.start(410))
        assertFalse(retry.accepts(pair, pair))
        assertFalse(retry.accepts(PlaybackUrls("new"), pair))
        assertFalse(retry.accepts(pair.copy(audio = ""), pair))
        assertTrue(retry.accepts(pair.copy(audio = "fresh"), pair))
        assertTrue(retry.accepts(pair.copy(video = "fresh"), pair))
        assertFalse(retry.start(410))
    }
}
