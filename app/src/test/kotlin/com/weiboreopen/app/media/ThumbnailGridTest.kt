package com.weiboreopen.app.media

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ThumbnailGridTest {
    private val viewport = IntSize(400, 800)
    private val tile = Rect(10f, 30f, 110f, 130f)

    @Test fun currentPageLookupAndOwnerSafeDisposal() {
        val grid = ThumbnailGrid()
        val first = ThumbnailTile("one")
        val third = ThumbnailTile("three")
        grid.register(0, first)
        grid.register(2, third)
        first.place(tile, viewport)
        val target = Rect(220f, 30f, 320f, 130f)
        third.place(target, viewport)
        assertEquals(tile, grid.find(0, "one", viewport, false)?.bounds)
        assertEquals(target, grid.find(2, "three", viewport, false)?.bounds)
        assertNull(grid.find(2, "new", viewport, false))
        val replacement = ThumbnailTile("three")
        replacement.place(tile, viewport)
        grid.register(2, replacement)
        grid.remove(2, third)
        assertEquals(tile, grid.find(2, "three", viewport, false)?.bounds)
        grid.remove(2, replacement)
        assertNull(grid.find(2, "three", viewport, false))
    }

    @Test fun noReturnWhenOffscreenResizedRotatedOrReduced() {
        val grid = ThumbnailGrid()
        val first = ThumbnailTile("one")
        grid.register(0, first)
        first.place(tile, viewport)
        assertNull(grid.find(0, "one", viewport, true))
        assertNull(grid.find(0, "one", IntSize(800, 400), false))
        assertNull(grid.find(0, "one", IntSize(320, 800), false))
        first.place(Rect(10f, 810f, 110f, 910f), viewport)
        assertNull(grid.find(0, "one", viewport, false))
        first.place(Rect.Zero, viewport)
        assertNull(grid.find(0, "one", viewport, false))
    }

    @Test fun tallPictureFillsWidthAndReturnsToTheSameTileFromEitherDragDirection() {
        val picture = ThumbnailTile("long")
        picture.place(tile, viewport)
        val size = Size(400f, 800f)
        val full = picture.frame(size, 0.25f, 1f)
        assertEquals(Rect(Offset.Zero, size), full.clip)
        assertEquals(2f, full.scale, 0.001f)
        for (travel in listOf(-160f, 160f)) {
            val drag = ImageDrag(Offset(30f, travel), 0.8f, 8f)
            val release = picture.frame(size, 0.25f, 1f, drag = drag)
            assertEquals(Offset(230f, 400f + travel), release.clip.center)
            assertEquals(1.6f, release.scale, 0.001f)
            assertEquals(picture.frame(size, 0.25f, 0f), picture.frame(size, 0.25f, 0f, drag = drag))
        }
    }

    @Test fun cropToFitAndReverseUseIdenticalFrames() {
        val size = Size(400f, 800f)
        val picture = ThumbnailTile("one")
        picture.place(tile, viewport)
        val open = listOf(0f, .5f, 1f).map { picture.frame(size, 2f, it) }
        assertEquals(tile, open.first().clip)
        assertEquals(0.5f, open.first().scale)
        assertEquals(Rect(0f, 300f, 400f, 500f), open.last().clip)
        assertEquals(1f, open.last().scale)
        assertEquals(listOf(3f, 1.5f, 0f), open.map { it.cornerDp })
        assertEquals(Rect(5f, 165f, 255f, 315f), open[1].clip)
        assertEquals(open.reversed(), listOf(1f, .5f, 0f).map { picture.frame(size, 2f, it) })
    }
}
