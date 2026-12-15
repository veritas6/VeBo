package com.weiboreopen.app

import android.net.Uri
import com.weiboreopen.core.engine.SaveProgress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class VideoSaveFeedbackTest {
    private val uri = Uri.parse("content://media/external/video/media/1")

    @Test
    fun onlyNewCompletedVideoRequestsOneSound() =
        runBlocking {
            val emitted = mutableListOf<String>()
            collectMediaSave(
                flowOf(
                    SaveProgress.Downloading(100),
                    SaveProgress.Saved(uri, "sample.mp4"),
                    SaveProgress.Saved(uri, "sample.mp4"),
                ),
                { emitted.add(it) },
            ) { if (it == MediaSaveOutcome.New) emitted.add("sound") }
            assertEquals(1, emitted.count { it == "sound" })
        }

    @Test
    fun repeatFailureAndImageAreSilentWithTextFeedback() =
        runBlocking {
            val emitted = mutableListOf<String>()
            collectMediaSave(flowOf(SaveProgress.Saved(uri, "sample.mp4", true)), { emitted.add(it) }) {
                if (it == MediaSaveOutcome.New) emitted.add("sound")
            }
            collectMediaSave(flowOf(SaveProgress.Failed("下载失败")), { emitted.add(it) }) {
                if (it == MediaSaveOutcome.New) emitted.add("sound")
            }
            collectMediaSave(flowOf(SaveProgress.Saved(uri, "sample.jpg")), { emitted.add(it) })
            assertEquals(listOf("相册中已存在，未重复保存", "下载失败", "已保存到系统相册"), emitted)
        }

    @Test
    fun mixedImageSaveReportsEveryTerminalResult() =
        runBlocking {
            val emitted = mutableListOf<String>()
            collectMediaSave(
                flowOf(
                    SaveProgress.Saved(uri, "new.jpg"),
                    SaveProgress.Saved(uri, "existing.jpg", true),
                    SaveProgress.Failed("下载失败"),
                    SaveProgress.Failed("下载失败"),
                ),
                { emitted.add(it) },
            )
            assertEquals(listOf("已保存 1 项，已有 1 项，失败 2 项"), emitted)
        }

    @Test
    fun cancelledSaveDoesNotRequestSound() =
        runBlocking {
            val emitted = mutableListOf<String>()
            try {
                collectMediaSave(
                    flow {
                        emit(SaveProgress.Downloading(100))
                        throw CancellationException("cancelled save")
                    },
                    { emitted.add(it) },
                ) { emitted.add("sound") }
            } catch (_: CancellationException) {
                assertEquals(emptyList<String>(), emitted)
                return@runBlocking
            }
            error("Cancellation must propagate")
        }
}
