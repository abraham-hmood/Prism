package com.prism.core

import com.prism.launcher.DesktopItem
import com.prism.launcher.DesktopShortcutStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Pins the grid rewrite that makes resizing a widget safe.
 *
 * A widget owns every cell in its rectangle, not just its top-left. If a resize grew it by writing
 * its new span alone, two owners would exist for the same cell and the next drag would move one of
 * them through the other. These tests check the whole page is still a valid one-owner grid, that
 * neighbours and icons survive, and that the resized widget wins the cells it asked for.
 */
class WidgetReflowTest {

    @Test
    fun resizingPushesNeighbourAndKeepsItsIcons() {
        val grid = MutableList<DesktopItem?>(DesktopShortcutStore.GRID_SIZE) { null }
        DesktopShortcutStore.placeWidget(grid, 0, DesktopItem.Widget(41, 2, 2))
        grid[2] = DesktopItem.App("test/Notes")
        DesktopShortcutStore.placeWidget(grid, 6, DesktopItem.Widget(42, 2, 2))
        grid[8] = DesktopItem.App("test/Camera")

        val result = DesktopShortcutStore.reflowWidget(grid, 0, 0, 3, 3)
        assertNotNull(result)

        assertEquals(DesktopItem.Widget(41, 3, 3), result[0])
        // A 3x3 widget at column 0 covers columns 0..2, not column 3. Those are the nine cells.
        for (cell in listOf(1, 2, 4, 5, 6, 8, 9, 10)) {
            val occupied = result[cell] as? DesktopItem.Occupied
            assertEquals(0, occupied?.ownerIndex, "cell $cell should belong to the resized widget")
        }

        val widgets = result.filterIsInstance<DesktopItem.Widget>()
        assertEquals(listOf(41, 42).sorted(), widgets.map { it.appWidgetId }.sorted())
        val other = widgets.first { it.appWidgetId == 42 }
        assertEquals(2, other.spanX)
        assertEquals(2, other.spanY)
        assertTrue(result.any { it == DesktopItem.App("test/Notes") })
        assertTrue(result.any { it == DesktopItem.App("test/Camera") })
        // Every covered cell points at an actual widget, never at an icon or another covered cell.
        result.filterIsInstance<DesktopItem.Occupied>().forEach { occupied ->
            assertTrue(result[occupied.ownerIndex] is DesktopItem.Widget)
        }
    }

    @Test
    fun movingKeepsBrowserIconAndLeavesNoDuplicateOwner() {
        val grid = MutableList<DesktopItem?>(DesktopShortcutStore.GRID_SIZE) { null }
        DesktopShortcutStore.placeWidget(grid, 0, DesktopItem.Widget(7, 2, 2))
        grid[1] = DesktopItem.App("test/Browser")

        val result = DesktopShortcutStore.reflowWidget(grid, 0, 8, 2, 2)
        assertNotNull(result)

        assertEquals(DesktopItem.Widget(7, 2, 2), result[8])
        assertTrue(result.any { it == DesktopItem.App("test/Browser") })
        val owners = result.filterIsInstance<DesktopItem.Occupied>().map { it.ownerIndex }
        assertTrue(owners.all { it == 8 }, "all coverage should belong to the moved widget")
    }
}
