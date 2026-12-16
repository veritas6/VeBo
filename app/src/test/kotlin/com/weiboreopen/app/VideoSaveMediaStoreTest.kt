package com.weiboreopen.app

import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import com.weiboreopen.core.PictureReadingPreferences
import com.weiboreopen.core.engine.MediaStoreSaver
import com.weiboreopen.core.engine.SaveProgress
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class VideoSaveMediaStoreTest {
    @Test
    fun publishedFileSoundsOnceAndDuplicateDoesNotDownload() =
        runBlocking {
            val app = RuntimeEnvironment.getApplication()
            val bytes = app.assets.open("sanitized/media/a.mp4").use { it.readBytes() }
            val provider = SaveProvider(File(app.cacheDir, "saved-video.mp4"))
            ShadowContentResolver.registerProviderInternal("media", provider)
            provider.attachInfo(
                app,
                ProviderInfo().apply {
                    authority = "media"
                    exported = true
                },
            )
            try {
                MockWebServer().use { server ->
                    server.enqueue(MockResponse().setHeader("Content-Type", "video/mp4").setBody(Buffer().write(bytes)))
                    server.start()
                    val origin = "http://127.0.0.1:${server.port}"
                    val saver = MediaStoreSaver(app, loopbackOrigin = origin)
                    var sounds = 0
                    val sound =
                        VideoSaveSound({ true }, { true }, { true }, {
                            assertEquals(0, provider.pending)
                            assertArrayEquals(bytes, provider.file.readBytes())
                            sounds++
                        }, {})
                    sound.loaded(true)
                    val notices = mutableListOf<String>()
                    collectMediaSave(
                        saver.saveVideo("$origin/a.mp4", preventDuplicate = true),
                        notices::add,
                        sound::completed,
                    )
                    assertEquals("notices=$notices inserted=${provider.inserts} pending=${provider.pending}", 1, sounds)
                    assertEquals(1, provider.inserts)
                    assertEquals("Movies/VeBo", provider.relativePath)
                    collectMediaSave(saver.saveVideo("$origin/a.mp4", preventDuplicate = true), {}, sound::completed)
                    assertEquals(1, sounds)
                    assertEquals(1, provider.inserts)
                    assertEquals(1, server.requestCount)
                    server.enqueue(MockResponse().setResponseCode(503))
                    collectMediaSave(saver.saveVideo("$origin/fail.mp4", preventDuplicate = true), {}, sound::completed)
                    assertEquals(1, sounds)
                    assertEquals(1, provider.inserts)
                    assertEquals(2, server.requestCount)
                    verifyAlbumScope(server, provider)
                }
            } finally {
                provider.file.delete()
            }
        }

    private suspend fun verifyAlbumScope(
        server: MockWebServer,
        provider: SaveProvider,
    ) {
        val app = RuntimeEnvironment.getApplication()
        val origin = "http://127.0.0.1:${server.port}"

        suspend fun saveTo(album: String): SaveProgress.Saved {
            val saver = MediaStoreSaver(app, loopbackOrigin = origin) { PictureReadingPreferences(videoAlbum = album) }
            return saver.saveVideo("$origin/a.mp4", preventDuplicate = true).last() as SaveProgress.Saved
        }

        repeat(2) { server.enqueue(MockResponse().setHeader("Content-Type", "video/mp4").setBody("sample")) }
        // The existing VeBo row must not block an explicit save to the old folder.
        assertFalse(saveTo("WeiboReopen").alreadyExisted)
        assertEquals("Movies/WeiboReopen", provider.relativePath)
        assertTrue(saveTo("VeBo").alreadyExisted)
        assertEquals(2, provider.inserts)
        assertFalse(saveTo("剪辑").alreadyExisted)
        assertEquals("Movies/剪辑", provider.relativePath)
        assertEquals(3, provider.inserts)
        assertEquals(4, server.requestCount)
    }
}

internal class SaveProvider(
    val file: File,
) : ContentProvider() {
    var pending = 1
        private set
    var inserts = 0
        private set
    var name: String? = null
        private set
    var relativePath: String? = null
        private set

    override fun onCreate() = true

    override fun getType(uri: Uri) = "video/mp4"

    override fun insert(
        uri: Uri,
        values: ContentValues?,
    ): Uri {
        val row = requireNotNull(values)
        inserts++
        name = row.getAsString(MediaStore.MediaColumns.DISPLAY_NAME)
        relativePath = row.getAsString(MediaStore.MediaColumns.RELATIVE_PATH)
        pending = row.getAsInteger(MediaStore.MediaColumns.IS_PENDING)
        return ContentUris.withAppendedId(uri, 1)
    }

    override fun openFile(
        uri: Uri,
        mode: String,
    ): ParcelFileDescriptor =
        ParcelFileDescriptor.open(
            file,
            ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_WRITE_ONLY or
                ParcelFileDescriptor.MODE_TRUNCATE,
        )

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor =
        MatrixCursor(arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME)).apply {
            val args = selectionArgs.orEmpty()
            if (pending == 0 && "$relativePath/" in args && name in args) addRow(arrayOf(1L, name))
        }

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int {
        pending = requireNotNull(values).getAsInteger(MediaStore.MediaColumns.IS_PENDING)
        return 1
    }

    override fun delete(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int {
        file.delete()
        pending = 1
        name = null
        return 1
    }
}
