package dev.ethereal.lapdock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    @Test
    fun dragDrop_nearLeftEdge_snapsLeft() {
        val outcome = TitleBarDragPlanner.planDrop(
            dropX = 20,
            dropY = 800,
            startBounds = WorkAreaRect(100, 300, 1300, 1500),
            dx = -80,
            dy = 500,
            workArea = WorkAreaRect(0, 0, 3840, 2400),
            titleBarHeightPx = 48,
        )
        assertEquals(DragDropOutcome.Snap("LEFT"), outcome)
    }

    @Test
    fun dragDrop_nearRightEdge_snapsRight() {
        val outcome = TitleBarDragPlanner.planDrop(
            dropX = 3810,
            dropY = 800,
            startBounds = WorkAreaRect(2000, 300, 3200, 1500),
            dx = 80,
            dy = 500,
            workArea = WorkAreaRect(0, 0, 3840, 2400),
            titleBarHeightPx = 48,
        )
        assertEquals(DragDropOutcome.Snap("RIGHT"), outcome)
    }

    @Test
    fun dragDrop_nearTopEdge_snapsMaximize() {
        val outcome = TitleBarDragPlanner.planDrop(
            dropX = 1500,
            dropY = 10,
            startBounds = WorkAreaRect(500, 300, 1700, 1500),
            dx = 0,
            dy = -290,
            workArea = WorkAreaRect(0, 0, 3840, 2400),
            titleBarHeightPx = 48,
        )
        assertEquals(DragDropOutcome.Snap("MAXIMIZE"), outcome)
    }

    @Test
    fun dragDrop_center_movesByDeltaAndClampsToWorkArea() {
        val outcome = TitleBarDragPlanner.planDrop(
            dropX = 1200,
            dropY = 900,
            startBounds = WorkAreaRect(500, 300, 1700, 1500),
            dx = 120,
            dy = 80,
            workArea = WorkAreaRect(0, 0, 3840, 2400),
            titleBarHeightPx = 48,
        )
        assertEquals(DragDropOutcome.Move(WorkAreaRect(620, 380, 1820, 1580)), outcome)

        val clamped = TitleBarDragPlanner.planDrop(
            dropX = 3700,
            dropY = 2350,
            startBounds = WorkAreaRect(3000, 1800, 3800, 2300),
            dx = 900,
            dy = 600,
            workArea = WorkAreaRect(0, 0, 3840, 2400),
            titleBarHeightPx = 48,
        )
        assertEquals(
            DragDropOutcome.Move(WorkAreaRect(3040, 1900, 3840, 2400)),
            clamped,
        )
    }

    @Test
    fun isMaximized_trueForFullBounds_falseForHalfWidth() {
        val workArea = WorkAreaRect(0, 0, 3840, 2400)
        assertTrue(
            TitleBarDragPlanner.isMaximized(
                bounds = WorkAreaRect(0, 48, 3840, 2400),
                workArea = workArea,
                titleBarHeightPx = 48,
            )
        )
        assertFalse(
            TitleBarDragPlanner.isMaximized(
                bounds = WorkAreaRect(0, 48, 1920, 2400),
                workArea = workArea,
                titleBarHeightPx = 48,
            )
        )
    }

    @Test
    fun computeSnapBounds_returnsLeftRightMaximizeInsideWorkArea() {
        val workArea = WorkAreaRect(0, 78, 3840, 2400)
        assertEquals(
            WorkAreaRect(0, 126, 3840, 2400),
            TitleBarDragPlanner.computeSnapBounds("MAXIMIZE", workArea, 48),
        )
        assertEquals(
            WorkAreaRect(0, 126, 1920, 2400),
            TitleBarDragPlanner.computeSnapBounds("LEFT", workArea, 48),
        )
        assertEquals(
            WorkAreaRect(1920, 126, 3840, 2400),
            TitleBarDragPlanner.computeSnapBounds("RIGHT", workArea, 48),
        )
    }

    @Test
    fun isOccludedByFront_detectsOverlappingBarAndAllowsSideBySide() {
        val leftBar = WorkAreaRect(0, 0, 1920, 48)
        val rightBar = WorkAreaRect(1920, 0, 3840, 48)
        val overlappingBar = WorkAreaRect(100, 0, 2000, 48)
        val frontWindowBody = WorkAreaRect(0, 48, 1920, 2320)

        assertFalse(TitleBarLayout.isOccludedByFront(rightBar, listOf(frontWindowBody, leftBar)))
        assertTrue(TitleBarLayout.isOccludedByFront(overlappingBar, listOf(frontWindowBody, leftBar)))
        assertTrue(
            TitleBarLayout.isOccludedByFront(
                WorkAreaRect(200, 200, 1400, 248),
                listOf(frontWindowBody, leftBar),
            )
        )
    }

    @Test
    fun dragDrop_maximizedWindow_autoRestoresAndFollowsDropPoint() {
        val workArea = WorkAreaRect(0, 0, 3840, 2400)
        val maximizedBounds = WorkAreaRect(0, 48, 3840, 2400)
        val savedRestore = WorkAreaRect(200, 200, 1400, 1400) // 1200x1200
        val outcome = TitleBarDragPlanner.planDrop(
            dropX = 2000,
            dropY = 400,
            startBounds = maximizedBounds,
            dx = 200,
            dy = 376,
            workArea = workArea,
            titleBarHeightPx = 48,
            restoreBounds = savedRestore,
        )
        assertEquals(
            DragDropOutcome.Move(WorkAreaRect(1400, 424, 2600, 1624)),
            outcome,
        )
    }

    @Test
    fun dragDrop_halfSnappedWindow_pulledDown_autoRestoresAndMovesFreely() {
        val workArea = WorkAreaRect(96, 0, 3840, 2400)
        val rightHalfBounds = WorkAreaRect(1968, 48, 3840, 2400)
        val outcome = TitleBarDragPlanner.planDrop(
            dropX = 2400,
            dropY = 500,
            startBounds = rightHalfBounds,
            dx = -100,
            dy = 476,
            workArea = workArea,
            titleBarHeightPx = 48,
            restoreBounds = null,
        )
        assertTrue(outcome is DragDropOutcome.Move)
        val moved = (outcome as DragDropOutcome.Move).newBounds
        assertTrue(moved.top > 400)
        assertTrue(moved.height < workArea.height - 48)
    }

    @Test
    fun computeSnapBounds_quarterSnapsTileCleanlyWithoutTitleBarOverlap() {
        val workArea = WorkAreaRect(0, 78, 3840, 2400)
        val midY = 78 + (2400 - 78) / 2 // 1239
        assertEquals(
            WorkAreaRect(0, 126, 1920, midY),
            TitleBarDragPlanner.computeSnapBounds("TOP_LEFT", workArea, 48),
        )
        assertEquals(
            WorkAreaRect(0, midY + 48, 1920, 2400),
            TitleBarDragPlanner.computeSnapBounds("BOTTOM_LEFT", workArea, 48),
        )
        assertEquals(
            WorkAreaRect(1920, 126, 3840, midY),
            TitleBarDragPlanner.computeSnapBounds("TOP_RIGHT", workArea, 48),
        )
        assertEquals(
            WorkAreaRect(1920, midY + 48, 3840, 2400),
            TitleBarDragPlanner.computeSnapBounds("BOTTOM_RIGHT", workArea, 48),
        )
    }

    @Test
    fun dragDrop_fourCorners_snapsToQuarters() {
        val workArea = WorkAreaRect(0, 0, 3840, 2400)
        val start = WorkAreaRect(500, 300, 1700, 1500)
        assertEquals(
            DragDropOutcome.Snap("TOP_LEFT"),
            TitleBarDragPlanner.planDrop(20, 100, start, -480, -200, workArea, 48),
        )
        assertEquals(
            DragDropOutcome.Snap("BOTTOM_LEFT"),
            TitleBarDragPlanner.planDrop(20, 2200, start, -480, 1900, workArea, 48),
        )
        assertEquals(
            DragDropOutcome.Snap("TOP_RIGHT"),
            TitleBarDragPlanner.planDrop(3820, 100, start, 2120, -200, workArea, 48),
        )
        assertEquals(
            DragDropOutcome.Snap("BOTTOM_RIGHT"),
            TitleBarDragPlanner.planDrop(3820, 2200, start, 2120, 1900, workArea, 48),
        )
    }

    @Test
    fun keyboardAndButtonSnap_supportsQuarterTransitions() {
        assertEquals("TOP_LEFT", TitleBarDragPlanner.resolveKeyboardSnapAction("LEFT", "UP"))
        assertEquals("BOTTOM_LEFT", TitleBarDragPlanner.resolveKeyboardSnapAction("LEFT", "DOWN"))
        assertEquals("TOP_RIGHT", TitleBarDragPlanner.resolveKeyboardSnapAction("RIGHT", "UP"))
        assertEquals("BOTTOM_RIGHT", TitleBarDragPlanner.resolveKeyboardSnapAction("RIGHT", "DOWN"))
        assertEquals("TOP_RIGHT", TitleBarDragPlanner.resolveKeyboardSnapAction("TOP_LEFT", "RIGHT"))
        assertEquals("LEFT", TitleBarDragPlanner.resolveKeyboardSnapAction("TOP_LEFT", "DOWN"))
        assertEquals("LEFT", TitleBarDragPlanner.resolveKeyboardSnapAction("BOTTOM_LEFT", "UP"))
        assertEquals("MINIMIZE", TitleBarDragPlanner.resolveKeyboardSnapAction("BOTTOM_LEFT", "DOWN"))

        assertEquals("LEFT", TitleBarDragPlanner.nextButtonSnapAction(null, "LEFT"))
        assertEquals("TOP_LEFT", TitleBarDragPlanner.nextButtonSnapAction("LEFT", "LEFT"))
        assertEquals("BOTTOM_LEFT", TitleBarDragPlanner.nextButtonSnapAction("TOP_LEFT", "LEFT"))
        assertEquals("LEFT", TitleBarDragPlanner.nextButtonSnapAction("BOTTOM_LEFT", "LEFT"))

        assertEquals("RIGHT", TitleBarDragPlanner.nextButtonSnapAction(null, "RIGHT"))
        assertEquals("TOP_RIGHT", TitleBarDragPlanner.nextButtonSnapAction("RIGHT", "RIGHT"))
        assertEquals("BOTTOM_RIGHT", TitleBarDragPlanner.nextButtonSnapAction("TOP_RIGHT", "RIGHT"))
        assertEquals("RIGHT", TitleBarDragPlanner.nextButtonSnapAction("BOTTOM_RIGHT", "RIGHT"))
    }

    @Test
    fun dragDrop_quarterSnappedWindow_autoRestoresWithGrabRatioAndOffset() {
        val workArea = WorkAreaRect(96, 0, 3840, 2400)
        val topLeftBounds = TitleBarDragPlanner.computeSnapBounds("TOP_LEFT", workArea, 48)!!
        val savedRestore = WorkAreaRect(300, 300, 1500, 1300) // 1200x1000
        val outcome = TitleBarDragPlanner.planDrop(
            dropX = 1200,
            dropY = 600,
            startBounds = topLeftBounds,
            dx = 600,
            dy = 580,
            workArea = workArea,
            titleBarHeightPx = 48,
            restoreBounds = savedRestore,
            grabRatioX = 0.25f,
            grabOffsetY = 10,
        )
        assertEquals(
            DragDropOutcome.Move(WorkAreaRect(900, 638, 2100, 1638)),
            outcome,
        )
    }

    @Test
    fun clampToWorkArea_preventsOverlapWithLeftTaskbar() {
        val workArea = WorkAreaRect(96, 0, 3840, 2400)
        val overlapping = WorkAreaRect(41, 41, 997, 1065)
        val clamped = TitleBarDragPlanner.clampToWorkArea(overlapping, workArea, 48)
        assertEquals(WorkAreaRect(96, 48, 1052, 1072), clamped)
    }

    @Test
    fun isWithinTolerance_detectsMatchingAndDivergentBounds() {
        val target = WorkAreaRect(0, 48, 1920, 2400)
        assertEquals(true, TitleBarLayout.isWithinTolerance(WorkAreaRect(4, 52, 1916, 2396), target))
        assertEquals(false, TitleBarLayout.isWithinTolerance(WorkAreaRect(500, 300, 1700, 1500), target))
    }
}