package dev.ethereal.lapdock.window

data class AppWindowRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val focused: Boolean,
)

enum class SplitPosition {
    FULLSCREEN,
    SPLIT_LEFT_FOCUSED,
    SPLIT_RIGHT_FOCUSED,
    SPLIT_UNFOCUSED,
}

data class LayoutSnapshot(
    val position: SplitPosition,
    val dividerX: Int,
    val dividerY: Int,
    val screenWidth: Int,
    val screenHeight: Int,
)

sealed class SnapCommand {
    data object ToggleSplitScreen : SnapCommand()
    data object ToggleSplitThenSwapRight : SnapCommand()
    data class DoubleTapDivider(val x: Int, val y: Int) : SnapCommand()
    data class SwipeDividerToMaximize(
        val startX: Int,
        val startY: Int,
        val endX: Int,
        val endY: Int,
    ) : SnapCommand()

    data object NoOp : SnapCommand()
}

object SnapPlanner {

    const val DEFAULT_DISPLAY_ID = 0

    /**
     * フォーカス中のアプリウィンドウの displayId 一覧から、Display 0 のキーボードショートカットを
     * 処理すべきかを判定する。
     * - フォーカス情報が空、または Display 0 が含まれる場合は true（Display 0 操作として処理）。
     * - 仮想ディスプレイ（displayId != 0）のみがフォーカスされている場合は false（Lapdock 側へ譲る）。
     */
    fun shouldHandleDisplay0Shortcut(focusedDisplayIds: Collection<Int>): Boolean {
        if (focusedDisplayIds.isEmpty()) return true
        return focusedDisplayIds.any { it == DEFAULT_DISPLAY_ID }
    }

    fun analyzeLayout(windows: List<AppWindowRect>, screenWidth: Int, screenHeight: Int): LayoutSnapshot {
        if (screenWidth <= 0 || screenHeight <= 0) {
            return LayoutSnapshot(SplitPosition.FULLSCREEN, 0, 0, screenWidth, screenHeight)
        }

        val valid = windows.filter {
            (it.right - it.left) > screenWidth * 0.2f &&
                (it.bottom - it.top) > screenHeight * 0.4f
        }

        if (valid.any { (it.right - it.left) >= screenWidth * 0.85f }) {
            return LayoutSnapshot(SplitPosition.FULLSCREEN, screenWidth / 2, screenHeight / 2, screenWidth, screenHeight)
        }

        if (valid.size >= 2) {
            val sorted = valid.sortedBy { it.left }
            val leftWin = sorted.first()
            val rightWin = sorted.last()
            if (leftWin.left < rightWin.left && leftWin.right <= rightWin.left + (screenWidth * 0.1f)) {
                val dividerX = ((leftWin.right + rightWin.left) / 2)
                    .coerceIn(screenWidth / 4, screenWidth * 3 / 4)
                val dividerY = screenHeight / 2
                val pos = when {
                    leftWin.focused -> SplitPosition.SPLIT_LEFT_FOCUSED
                    rightWin.focused -> SplitPosition.SPLIT_RIGHT_FOCUSED
                    else -> SplitPosition.SPLIT_UNFOCUSED
                }
                return LayoutSnapshot(pos, dividerX, dividerY, screenWidth, screenHeight)
            }
        }

        return LayoutSnapshot(SplitPosition.FULLSCREEN, screenWidth / 2, screenHeight / 2, screenWidth, screenHeight)
    }

    fun planSnap(action: ShortcutAction, layout: LayoutSnapshot, gestureEnabled: Boolean): SnapCommand =
        when (action) {
            ShortcutAction.SNAP_LEFT -> when (layout.position) {
                SplitPosition.FULLSCREEN -> SnapCommand.ToggleSplitScreen
                SplitPosition.SPLIT_RIGHT_FOCUSED ->
                    if (gestureEnabled) {
                        SnapCommand.DoubleTapDivider(layout.dividerX, layout.dividerY)
                    } else {
                        SnapCommand.ToggleSplitScreen
                    }

                SplitPosition.SPLIT_LEFT_FOCUSED -> SnapCommand.NoOp
                SplitPosition.SPLIT_UNFOCUSED ->
                    if (gestureEnabled) {
                        SnapCommand.DoubleTapDivider(layout.dividerX, layout.dividerY)
                    } else {
                        SnapCommand.ToggleSplitScreen
                    }
            }

            ShortcutAction.SNAP_RIGHT -> when (layout.position) {
                SplitPosition.FULLSCREEN ->
                    if (gestureEnabled) {
                        SnapCommand.ToggleSplitThenSwapRight
                    } else {
                        SnapCommand.ToggleSplitScreen
                    }

                SplitPosition.SPLIT_LEFT_FOCUSED ->
                    if (gestureEnabled) {
                        SnapCommand.DoubleTapDivider(layout.dividerX, layout.dividerY)
                    } else {
                        SnapCommand.ToggleSplitScreen
                    }

                SplitPosition.SPLIT_RIGHT_FOCUSED -> SnapCommand.NoOp
                SplitPosition.SPLIT_UNFOCUSED ->
                    if (gestureEnabled) {
                        SnapCommand.DoubleTapDivider(layout.dividerX, layout.dividerY)
                    } else {
                        SnapCommand.ToggleSplitScreen
                    }
            }

            ShortcutAction.MAXIMIZE -> when (layout.position) {
                SplitPosition.SPLIT_LEFT_FOCUSED ->
                    if (gestureEnabled) {
                        SnapCommand.SwipeDividerToMaximize(
                            layout.dividerX,
                            layout.dividerY,
                            (layout.screenWidth - 16).coerceAtLeast(layout.dividerX + 100),
                            layout.dividerY,
                        )
                    } else {
                        SnapCommand.ToggleSplitScreen
                    }

                SplitPosition.SPLIT_RIGHT_FOCUSED ->
                    if (gestureEnabled) {
                        SnapCommand.SwipeDividerToMaximize(
                            layout.dividerX,
                            layout.dividerY,
                            16,
                            layout.dividerY,
                        )
                    } else {
                        SnapCommand.ToggleSplitScreen
                    }

                SplitPosition.SPLIT_UNFOCUSED -> SnapCommand.ToggleSplitScreen
                SplitPosition.FULLSCREEN -> SnapCommand.NoOp
            }

            ShortcutAction.DOWN_ACTION,
            ShortcutAction.TOGGLE_LANDSCAPE,
            -> SnapCommand.NoOp
        }
}