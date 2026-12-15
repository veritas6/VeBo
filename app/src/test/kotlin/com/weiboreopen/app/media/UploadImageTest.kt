package com.weiboreopen.app.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.room.Room
import com.weiboreopen.app.DraftEditor
import com.weiboreopen.app.awaitHydration
import com.weiboreopen.app.effectiveDraftId
import com.weiboreopen.app.publishDraft
import com.weiboreopen.app.ui.compose.ComposeUiState
import com.weiboreopen.core.DraftEntity
import com.weiboreopen.core.PostVisibility
import com.weiboreopen.core.ReaderPreferencesStore
import com.weiboreopen.core.WeiboAjaxClient
import com.weiboreopen.core.WeiboDatabase
import com.weiboreopen.core.WeiboPayloads
import com.weiboreopen.core.WeiboRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.ByteString.Companion.encodeUtf8
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UploadImageTest {
    @Test
    fun jpegUploadBoundsLongestEdgeWithoutEnlargingOrDistorting() {
        assertEquals(2048 to 1024, compressedDimensions(3000, 1500))
        assertEquals(1024 to 2048, compressedDimensions(1500, 3000))
        assertEquals(480 to 640, compressedDimensions(480, 640))
    }

    @Test
    fun invalidImageDoesNotProduceAnUpload() {
        assertNull(compressJpegForUpload(byteArrayOf(1, 2, 3)))
    }

    @Test
    fun persistedCompressionPreferenceChangesActualMultipartAndPublishesUploadedId() =
        runBlocking {
            val context = RuntimeEnvironment.getApplication()
            val source = Uri.parse("content://synthetic-upload/fixture.jpg")
            val original = jpeg(3000, 1500)
            Shadows.shadowOf(context.contentResolver).registerInputStreamSupplier(source) { original.inputStream() }
            val preferences = ReaderPreferencesStore(context).awaitHydration()
            val room = Room.inMemoryDatabaseBuilder(context, WeiboDatabase::class.java).build()
            try {
                MockWebServer().use { server ->
                    val origin = server.url("/").toString().trimEnd('/')
                    val repository =
                        WeiboRepository(WeiboAjaxClient(origin, allowLoopback = true), room, WeiboPayloads(origin))
                    for (compress in listOf(false, true)) {
                        preferences.update {
                            val pictures = it.mediaReading.pictures.copy(compressJpegUploads = compress)
                            it.copy(mediaReading = it.mediaReading.copy(pictures = pictures))
                        }
                        val storedPreferences = ReaderPreferencesStore(context).awaitHydration().preferences.value
                        val stored = storedPreferences.mediaReading.pictures.compressJpegUploads
                        server.enqueue(MockResponse().setBody("""{"ok":1,"data":{"pid":"synthetic-picture"}}"""))
                        server.enqueue(MockResponse().setBody("""{"ok":1,"data":{"id":"7001"}}"""))
                        val draft =
                            ComposeUiState(text = "synthetic post", imageUris = listOf(source.toString()))
                        assertTrue(publishDraft(context, repository, draft, "upload-$compress", stored).success)
                        val request = requireNotNull(server.takeRequest(5, TimeUnit.SECONDS))
                        assertEquals("/ajax/statuses/uploadPic", request.path)
                        val sent = multipartImage(request)
                        if (compress) {
                            assertEquals(2048 to 1024, dimensions(sent))
                        } else {
                            assertArrayEquals(original, sent)
                        }
                        val publish = requireNotNull(server.takeRequest(5, TimeUnit.SECONDS))
                        assertEquals("/ajax/statuses/update", publish.path)
                        assertEquals(
                            """{"status":"synthetic post","pic_id":"synthetic-picture"}""",
                            publish.body.readUtf8(),
                        )
                    }
                }
            } finally {
                room.close()
            }
        }

    @Test
    fun recoveredImageDraftUploadsOriginalAndPublishesOnlyToReselectedAudience() =
        runBlocking {
            val context = RuntimeEnvironment.getApplication()
            val uri = Uri.parse("content://synthetic-upload/recovered.jpg")
            val original = jpeg(64, 32)
            Shadows.shadowOf(context.contentResolver).registerInputStreamSupplier(uri) { original.inputStream() }
            val options = """{"visibility":{"groupId":"fixture"},"images":["$uri"]}"""
            val room = Room.inMemoryDatabaseBuilder(context, WeiboDatabase::class.java).build()
            try {
                room.drafts().putDraft(DraftEntity("recovered", "Publish", null, null, "private image", 1, options))
                MockWebServer().use { server ->
                    val origin = server.url("/").toString().trimEnd('/')
                    val repository =
                        WeiboRepository(WeiboAjaxClient(origin, allowLoopback = true), room, WeiboPayloads(origin))
                    val editor = DraftEditor(this, repository)
                    val storedDraft = repository.observeDrafts().first().single()
                    editor.openDraft(storedDraft.id)
                    val restored = requireNotNull(editor.state.value)
                    assertNull(restored.visibility)
                    server.enqueue(MockResponse().setBody("""{"ok":1,"data":{"pid":"recovered-image"}}"""))
                    server.enqueue(MockResponse().setBody("""{"ok":1,"data":{"id":"7001"}}"""))
                    assertFalse(publishDraft(context, repository, restored, restored.effectiveDraftId, false).success)
                    assertEquals(0, server.requestCount)

                    editor.update(restored.setVisibility(PostVisibility.OnlyMe))
                    val selected = requireNotNull(editor.state.value)
                    assertTrue(publishDraft(context, repository, selected, selected.effectiveDraftId, false).success)
                    assertEquals(2, server.requestCount)
                    val upload = requireNotNull(server.takeRequest(1, TimeUnit.SECONDS))
                    assertEquals("POST", upload.method)
                    assertEquals("/ajax/statuses/uploadPic", upload.path)
                    assertArrayEquals(original, multipartImage(upload))
                    val publish = requireNotNull(server.takeRequest(1, TimeUnit.SECONDS))
                    assertEquals("POST", publish.method)
                    assertEquals("/ajax/statuses/update", publish.path)
                    assertEquals(
                        """{"status":"private image","pic_id":"recovered-image","visible":"1"}""",
                        publish.body.readUtf8(),
                    )
                }
            } finally {
                room.close()
            }
        }

    private fun multipartImage(request: RecordedRequest): ByteArray {
        val boundary = requireNotNull(request.getHeader("Content-Type")).substringAfter("boundary=")
        val body = request.body
        val separator = "\r\n\r\n".encodeUtf8()
        val headerEnd = body.indexOf(separator)
        check(headerEnd >= 0)
        val headers = body.readUtf8(headerEnd)
        assertTrue(headers.contains("name=\"pic\""))
        assertTrue(headers.contains("Content-Type: image/jpeg"))
        body.skip(separator.size.toLong())
        return body.readByteArray(body.indexOf("\r\n--$boundary".encodeUtf8()))
    }

    private fun compressedDimensions(
        width: Int,
        height: Int,
    ): Pair<Int, Int> = dimensions(requireNotNull(compressJpegForUpload(jpeg(width, height))))

    private fun jpeg(
        width: Int,
        height: Int,
    ): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        return try {
            ByteArrayOutputStream().use { stream ->
                check(bitmap.compress(Bitmap.CompressFormat.JPEG, 100, stream))
                stream.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun dimensions(compressed: ByteArray): Pair<Int, Int> {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(compressed, 0, compressed.size, bounds)
        assertEquals("image/jpeg", bounds.outMimeType)
        return bounds.outWidth to bounds.outHeight
    }
}
