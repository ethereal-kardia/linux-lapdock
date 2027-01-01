package dev.ethereal.lapdock.window

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SnapPlannerTest {

    private val screenWidth = 1080
    private val screenHeight = 1920

    private fun fullscreen(focused: Boolean = true) =
        AppWindowRect(left = 0, top = 0, right = screenWidth, bottom = screenHeight, focused = focused)

    private fun leftSplit(focused: Boolean) =
        AppWindowRect(left = 0, top = 0, right = 540, bottom = screenHeight, focused = focused)

    private fun rightSplit(focused: Boolean) =
        AppWindowRect(left = 540, top = 0, right = screenWidth, bottom = screenHeight, focused = focused)

    private fun splitLayout(leftFocused: Boolean): LayoutSnapshot =
        SnapPlanner.analyzeLayout(
            listOf(leftSplit(leftFocused), rightSplit(!leftFocused)),
            screenWidth,
            screenHeight,
        )

    private val fullscreenLayout = SnapPlanner.analyzeLayout(
        listOf(fullscreen()),
        screenWidth,
        screenHeight,
    )

    @Test
    fun `shouldHandleDisplay0Shortcut returns true when focus list is empty or includes display 0`() {
        assertTrue(SnapPlanner.shouldHandleDisplay0Shortcut(emptyList()))
        assertTrue(SnapPlanner.shouldHandleDisplay0Shortcut(listOf(0)))
        assertTrue(SnapPlanner.shouldHandleDisplay0Shortcut(listOf(0, 16)))
    }

    @Test
    fun `shouldHandleDisplay0Shortcut returns false when only virtual display is focused`() {
        assertFalse(SnapPlanner.shouldHandleDisplay0Shortcut(listOf(16)))
        assertFalse(SnapPlanner.shouldHandleDisplay0Shortcut(listOf(16, 17)))
    }

    @Test
    fun `analyzeLayout detects fullscreen window`() {
        assertEquals(SplitPosition.FULLSCREEN, fullscreenLayout.position)
    }

    @Test
    fun `analyzeLayout detects left focused split with divider at boundary`() {
        val layout = splitLayout(leftFocused = true)
        assertEquals(SplitPosition.SPLIT_LEFT_FOCUSED, layout.position)
        assertEquals(540, layout.dividerX)
        assertEquals(screenHeight / 2, layout.dividerY)
    }

    @Test
    fun `analyzeLayout detects right focused split`() {
        val layout = splitLayout(leftFocused = false)
        assertEquals(SplitPosition.SPLIT_RIGHT_FOCUSED, layout.position)
        assertEquals(540, layout.dividerX)
    }

    @Test
    fun `analyzeLayout with single window below fullscreen threshold is fullscreen`() {
        val half = AppWindowRect(0, 0, screenWidth / 2, screenHeight, focused = true)
        val layout = SnapPlanner.analyzeLayout(listOf(half), screenWidth, screenHeight)
        assertEquals(SplitPosition.FULLSCREEN, layout.position)
    }

    @Test
    fun `snap left from fullscreen toggles split screen`() {
        assertEquals(SnapCommand.ToggleSplitScreen, SnapPlanner.planSnap(ShortcutAction.SNAP_LEFT, fullscreenLayout, gestureEnabled = true))
    }

    @Test
    fun `snap right from fullscreen toggles split then swaps right`() {
        assertEquals(SnapCommand.ToggleSplitThenSwapRight, SnapPlanner.planSnap(ShortcutAction.SNAP_RIGHT, fullscreenLayout, gestureEnabled = true))
    }

    @Test
    fun `snap left while right focused double taps divider`() {
        val layout = splitLayout(leftFocused = false)
        assertEquals(
            SnapCommand.DoubleTapDivider(layout.dividerX, layout.dividerY),
            SnapPlanner.planSnap(ShortcutAction.SNAP_LEFT, layout, gestureEnabled = true),
        )
    }

    @Test
    fun `snap right while left focused double taps divider`() {
        val layout = splitLayout(leftFocused = true)
        assertEquals(
            SnapCommand.DoubleTapDivider(layout.dividerX, layout.dividerY),
            SnapPlanner.planSnap(ShortcutAction.SNAP_RIGHT, layout, gestureEnabled = true),
        )
    }

    @Test
    fun `snap left while already left focused is no-op`() {
        val layout = splitLayout(leftFocused = true)
        assertEquals(SnapCommand.NoOp, SnapPlanner.planSnap(ShortcutAction.SNAP_LEFT, layout, gestureEnabled = true))
    }

    @Test
    fun `snap right while already right focused is no-op`() {
        val layout = splitLayout(leftFocused = false)
        assertEquals(SnapCommand.NoOp, SnapPlanner.planSnap(ShortcutAction.SNAP_RIGHT, layout, gestureEnabled = true))
    }

    @Test
    fun `maximize from left focused swipes divider to right edge`() {
        val layout = splitLayout(leftFocused = true)
        val expected = SnapCommand.SwipeDividerToMaximize(
            startX = layout.dividerX,
            startY = layout.dividerY,
            endX = screenWidth - 16,
            endY = layout.dividerY,
        )
        assertEquals(expected, SnapPlanner.planSnap(ShortcutAction.MAXIMIZE, layout, gestureEnabled = true))
    }

    @Test
    fun `maximize from right focused swipes divider to left edge`() {
        val layout = splitLayout(leftFocused = false)
        val expected = SnapCommand.SwipeDividerToMaximize(
            startX = layout.dividerX,
            startY = layout.dividerY,
            endX = 16,
            endY = layout.dividerY,
        )
        assertEquals(expected, SnapPlanner.planSnap(ShortcutAction.MAXIMIZE, layout, gestureEnabled = true))
    }

    @Test
    fun `snap right with gestures disabled falls back to toggle split screen`() {
        assertEquals(SnapCommand.ToggleSplitScreen, SnapPlanner.planSnap(ShortcutAction.SNAP_RIGHT, fullscreenLayout, gestureEnabled = false))
    }

    @Test
    fun `snap left with gestures disabled from right focused falls back to toggle`() {
        val layout = splitLayout(leftFocused = false)
        assertEquals(SnapCommand.ToggleSplitScreen, SnapPlanner.planSnap(ShortcutAction.SNAP_LEFT, layout, gestureEnabled = false))
    }

    @Test
    fun `maximize with gestures disabled falls back to toggle`() {
        val layout = splitLayout(leftFocused = true)
        assertEquals(SnapCommand.ToggleSplitScreen, SnapPlanner.planSnap(ShortcutAction.MAXIMIZE, layout, gestureEnabled = false))
    }

    @Test
    fun `down action and toggle landscape never produce snap commands`() {
        assertEquals(SnapCommand.NoOp, SnapPlanner.planSnap(ShortcutAction.DOWN_ACTION, fullscreenLayout, gestureEnabled = true))
        assertEquals(SnapCommand.NoOp, SnapPlanner.planSnap(ShortcutAction.TOGGLE_LANDSCAPE, fullscreenLayout, gestureEnabled = true))
    }
}