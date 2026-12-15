package com.weiboreopen.app

import com.weiboreopen.core.MediaMeta
import com.weiboreopen.core.PostMedia
import com.weiboreopen.core.UserProfile
import com.weiboreopen.core.WeiboPayloads
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

class AppIntegrationMappingTest {
    @Test
    fun picturePreviewKeepsPayloadDimensions() {
        val post =
            requireNotNull(WeiboPayloads().status(Json.parseToJsonElement("""{"id":1,"user":{"id":2}}""")))
                .copy(
                    media = listOf(PostMedia.Picture("https://example.test/picture.jpg", null, null)),
                    mediaMeta = listOf(MediaMeta(width = 640, height = 960)),
                )

        val preview = runBlocking { post.toCardItem(emptyMap()) }.mediaMetadata.getValue(0)
        assertEquals(640 to 960, preview.width to preview.height)
    }

    @Test
    fun profileKeepsPersonalAndOrganizationVerificationTypes() {
        for (type in listOf(0, 2)) {
            val profile = UserProfile("2", "Synthetic profile", verified = true, verificationType = type)
            assertEquals(type, profile.toUi(isSelf = false).verificationType)
        }
    }
}
