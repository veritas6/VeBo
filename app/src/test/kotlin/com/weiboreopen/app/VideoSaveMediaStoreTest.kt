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
import com.weiboreopen.core.engine.MediaStoreSaver
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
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
                    collectMediaSave(saver.saveVideo("$origin/a.mp4", preventDuplicate = true), {}, sound::completed)
                    assertEquals(1, sounds)
                    assertEquals(1, provider.inserts)
                    assertEquals(1, server.requestCount)
                    server.enqueue(MockResponse().setResponseCode(503))
                    collectMediaSave(saver.saveVideo("$origin/fail.mp4", preventDuplicate = true), {}, sound::completed)
                    assertEquals(1, sounds)
                    assertEquals(1, provider.inserts)
                    assertEquals(2, server.requestCount)
                }
            } finally {
                provider.file.delete()
            }
        }
}

internal class SaveProvider(
    val file: File,
) : ContentProvider() {
    var pending = 1
        private set
    var inserts = 0
        private set
    private var name: String? = null

    override fun onCreate() = true

    override fun getType(uri: Uri) = "video/mp4"

    override fun insert(
        uri: Uri,
        values: ContentValues?,
    ): Uri {
        val row = requireNotNull(values)
        inserts++
        name = row.getAsString(MediaStore.MediaColumns.DISPLAY_NAME)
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
            if (pending == 0 && name in selectionArgs.orEmpty()) addRow(arrayOf(1L, name))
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
