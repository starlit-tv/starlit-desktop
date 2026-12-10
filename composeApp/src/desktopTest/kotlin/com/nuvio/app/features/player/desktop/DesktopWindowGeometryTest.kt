package com.nuvio.app.features.player.desktop

import java.awt.Rectangle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopWindowGeometryTest {
    @Test
    fun rejectsDegenerateAndNonFiniteGeometry() {
        assertFalse(DesktopWindowGeometry(0f, 0f, 1f, 38f).hasUsableSize)
        assertFalse(DesktopWindowGeometry(Float.NaN, 0f, 800f, 600f).hasUsableSize)
        assertFalse(DesktopWindowGeometry(0f, 0f, Float.POSITIVE_INFINITY, 600f).hasUsableSize)
        assertTrue(DesktopWindowGeometry(0f, 0f, 200f, 200f).hasUsableSize)
    }

    @Test
    fun recognizesNegativeMonitorCoordinatesAndRejectsDisconnectedMonitors() {
        val main = Rectangle(0, 0, 1920, 1080)
        val second = Rectangle(-1280, 0, 1280, 720)
        val saved = DesktopWindowGeometry(-1000f, 40f, 800f, 600f)
        assertTrue(saved.isVisibleOn(listOf(main, second)))
        assertFalse(saved.isVisibleOn(listOf(main)))
        assertFalse(DesktopWindowGeometry(1919f, 1079f, 800f, 600f).isVisibleOn(listOf(main)))
        assertTrue(DesktopWindowGeometry(1820f, 900f, 800f, 600f).isVisibleOn(listOf(main)))
    }

    @Test
    fun saveWindowedGeometryPersistsAndReloadsAllDimensions() {
        val geometry = DesktopWindowGeometry(x = 120f, y = 80f, width = 1440f, height = 900f)
        DesktopWindowModeStorage.saveWindowedGeometry(geometry)
        assertEquals(geometry, DesktopWindowModeStorage.loadWindowedGeometry())
    }
}
