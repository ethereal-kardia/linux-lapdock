package dev.ethereal.lapdock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TitleBarLayoutTest {

    @Test
    fun freeformTask_producesTitleBarAboveTaskBounds() {
        val taskBounds = WorkAreaRect(0, 48, 1920, 2320)
        val workArea = WorkAreaRect(0, 0, 3840, 2320)
        val result = TitleBarLayout.computeBarRect(
            taskBounds = taskBounds,
            workArea = workArea,
            titleBarHeightPx = 48,
            windowingMode = 5,
            visible = true,
        )
        assertEquals(WorkAreaRect(0, 0, 1920, 48), result)
    }

    @Test
    fun taskOverflowingIntoLeftTaskbar_isClampedToWorkAreaLeft() {
        val taskBounds = WorkAreaRect(0, 48, 1920, 2320)
        val workArea = WorkAreaRect(96, 0, 3840, 2400)
        val result = TitleBarLayout.computeBarRect(
            taskBounds = taskBounds,
            workArea = workArea,
            titleBarHeightPx = 48,
            windowingMode = 5,
            visible = true,
        )
        assertEquals(WorkAreaRect(96, 0, 1920, 48), result)
    }

    @Test
    fun fullscreenTask_returnsNull() {
        val result = TitleBarLayout.computeBarRect(
            taskBounds = WorkAreaRect(0, 0, 3840, 2400),
            workArea = WorkAreaRect(0, 0, 3840, 2400),
            titleBarHeightPx = 48,
            windowingMode = 1,
            visible = true,
        )
        assertNull(result)
    }

    @Test
    fun invisibleTask_returnsNull() {
        val result = TitleBarLayout.computeBarRect(
            taskBounds = WorkAreaRect(0, 48, 1920, 2320),
            workArea = WorkAreaRect(0, 0, 3840, 2320),
            titleBarHeightPx = 48,
            windowingMode = 5,
            visible = false,
        )
        assertNull(result)
    }

    @Test
    fun tooNarrowTask_returnsNull() {
        val result = TitleBarLayout.computeBarRect(
            taskBounds = WorkAreaRect(0, 48, 100, 2320),
            workArea = WorkAreaRect(0, 0, 3840, 2320),
            titleBarHeightPx = 48,
            windowingMode = 5,
            visible = true,
        )
        assertNull(result)
    }

    @Test
    fun nonPositiveTitleBarHeight_returnsNull() {
        val result = TitleBarLayout.computeBarRect(
            taskBounds = WorkAreaRect(0, 48, 1920, 2320),
            workArea = WorkAreaRect(0, 0, 3840, 2320),
            titleBarHeightPx = 0,
            windowingMode = 5,
            visible = true,
        )
        assertNull(result)
    }
}