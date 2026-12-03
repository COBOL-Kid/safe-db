package com.safedb.viewmodel

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CanvasViewportStateTest {
    @Test
    fun zoomKeepsTheRequestedScreenAnchorStable() {
        val viewport = CanvasViewportState()
        viewport.updatePan(Offset(-120f, -80f))
        val anchor = Offset(420f, 280f)
        val contentPointBefore = (anchor - viewport.pan) / viewport.zoom

        viewport.setZoom(1.6f, anchor)

        val contentPointAfter = (anchor - viewport.pan) / viewport.zoom
        assertEquals(contentPointBefore.x, contentPointAfter.x, 0.001f)
        assertEquals(contentPointBefore.y, contentPointAfter.y, 0.001f)
    }

    @Test
    fun zoomIsClampedToTheCanvasRange() {
        val viewport = CanvasViewportState()

        viewport.setZoom(10f)
        assertEquals(CANVAS_MAX_ZOOM, viewport.zoom)

        viewport.setZoom(0f)
        assertEquals(CANVAS_MIN_ZOOM, viewport.zoom)
    }

    @Test
    fun fitKeepsContentInsideThePaddedViewport() {
        val viewport = CanvasViewportState()
        val content = Rect(100f, 50f, 900f, 450f)
        val window = Size(1_000f, 500f)
        val padding = 40f

        viewport.fit(content, window, padding)

        val left = content.left * viewport.zoom + viewport.pan.x
        val top = content.top * viewport.zoom + viewport.pan.y
        val right = content.right * viewport.zoom + viewport.pan.x
        val bottom = content.bottom * viewport.zoom + viewport.pan.y
        assertTrue(left >= padding - 0.001f)
        assertTrue(top >= padding - 0.001f)
        assertTrue(right <= window.width - padding + 0.001f)
        assertTrue(bottom <= window.height - padding + 0.001f)
    }

    @Test
    fun fitSupportsAsymmetricTopAndBottomPadding() {
        val viewport = CanvasViewportState()
        val window = Size(1_000f, 500f)

        val wide = Rect(0f, 0f, 800f, 400f)
        viewport.fit(wide, window, padding = 36f, topPadding = 62f, bottomPadding = 56f)
        val wideLeft = wide.left * viewport.zoom + viewport.pan.x
        val wideRight = wide.right * viewport.zoom + viewport.pan.x
        val wideTop = wide.top * viewport.zoom + viewport.pan.y
        val wideBottom = wide.bottom * viewport.zoom + viewport.pan.y
        assertTrue(wideLeft >= 36f - 0.001f)
        assertTrue(wideRight <= 964f + 0.001f)
        assertTrue(wideTop >= 62f - 0.001f)
        assertTrue(wideBottom <= 444f + 0.001f)

        val tall = Rect(0f, 0f, 400f, 600f)
        viewport.fit(tall, window, padding = 36f, topPadding = 62f, bottomPadding = 56f)
        val tallTop = tall.top * viewport.zoom + viewport.pan.y
        val tallBottom = tall.bottom * viewport.zoom + viewport.pan.y
        assertEquals(62f, tallTop, 0.001f)
        assertEquals(444f, tallBottom, 0.001f)
    }

    @Test
    fun resetRestoresTheDefaultViewWithoutTouchingContent() {
        val viewport = CanvasViewportState()
        viewport.setZoom(1.5f, Offset(300f, 200f))
        viewport.updatePan(Offset(-80f, -40f))

        viewport.reset()

        assertEquals(1f, viewport.zoom)
        assertEquals(Offset.Zero, viewport.pan)
    }
}
