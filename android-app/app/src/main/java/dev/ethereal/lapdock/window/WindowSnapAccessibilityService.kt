package dev.ethereal.lapdock.window

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Display
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo

class WindowSnapAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingSwapToRightUntilMs: Long = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        ServiceStatusBus.accessibilityConnected.value = true
    }

    override fun onUnbind(intent: Intent?): Boolean {
        ServiceStatusBus.accessibilityConnected.value = false
        mainHandler.removeCallbacksAndMessages(null)
        return super.onUnbind(intent)
    }

    override fun onInterrupt() {
    }

    override fun onDestroy() {
        ServiceStatusBus.accessibilityConnected.value = false
        mainHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        val input = KeyInput(
            keyCode = event.keyCode,
            actionDown = event.action == KeyEvent.ACTION_DOWN,
            repeatCount = event.repeatCount,
            metaPressed = event.isMetaPressed,
            altPressed = event.isAltPressed,
            ctrlPressed = event.isCtrlPressed,
        )

        val shortcut = ShortcutLogic.resolveShortcut(input, WindowPrefs.modifierKey(this)) ?: return false

        // 仮想ディスプレイ上のアプリのみがフォーカスされている場合は Lapdock 側へ譲り Display 0 誤爆を防ぐ
        val focusedDisplayIds = (windows ?: emptyList())
            .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && (it.isFocused || it.isActive) }
            .map { it.displayId }
        if (!SnapPlanner.shouldHandleDisplay0Shortcut(focusedDisplayIds)) {
            return false
        }

        when (shortcut) {
            ShortcutAction.TOGGLE_LANDSCAPE -> {
                val next = RotationOverlayService.toggleLandscape(this)
                ServiceStatusBus.postEvent("回転切替 → ${next.label}")
            }

            ShortcutAction.DOWN_ACTION -> {
                val action = WindowPrefs.downAction(this)
                when (action) {
                    DownAction.HOME -> performGlobalAction(GLOBAL_ACTION_HOME)
                    DownAction.RECENTS -> performGlobalAction(GLOBAL_ACTION_RECENTS)
                }
                ServiceStatusBus.postEvent("下アクション → ${action.label}")
            }

            ShortcutAction.SNAP_LEFT,
            ShortcutAction.SNAP_RIGHT,
            ShortcutAction.MAXIMIZE,
            -> {
                val layout = captureLayoutSnapshot()
                val cmd = SnapPlanner.planSnap(shortcut, layout, WindowPrefs.gestureSnapEnabled(this))
                executeSnapCommand(shortcut, cmd)
            }
        }
        return true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        tryConsumePendingSwapToRight()
    }

    private fun captureLayoutSnapshot(): LayoutSnapshot {
        val dm = resources.displayMetrics
        val rects = (windows ?: emptyList())
            .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.displayId == Display.DEFAULT_DISPLAY }
            .mapNotNull { w ->
                val r = Rect()
                w.getBoundsInScreen(r)
                if (r.width() > 0 && r.height() > 0) {
                    AppWindowRect(r.left, r.top, r.right, r.bottom, w.isFocused || w.isActive)
                } else {
                    null
                }
            }
        return SnapPlanner.analyzeLayout(rects, dm.widthPixels, dm.heightPixels)
    }

    private fun executeSnapCommand(shortcut: ShortcutAction, cmd: SnapCommand) {
        when (cmd) {
            is SnapCommand.ToggleSplitScreen -> {
                performGlobalAction(GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN)
                ServiceStatusBus.postEvent("左スナップ / 分割開始")
            }

            is SnapCommand.ToggleSplitThenSwapRight -> {
                pendingSwapToRightUntilMs = SystemClock.uptimeMillis() + 6000L
                performGlobalAction(GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN)
                ServiceStatusBus.postEvent("右スナップ開始 (分割後に自動スワップ)")
                mainHandler.postDelayed({ tryConsumePendingSwapToRight() }, 500L)
            }

            is SnapCommand.DoubleTapDivider -> {
                dispatchDoubleTap(cmd.x.toFloat(), cmd.y.toFloat())
                val side = if (shortcut == ShortcutAction.SNAP_LEFT) "左" else "右"
                ServiceStatusBus.postEvent("${side}スナップ (中央バーダブルタップ)")
            }

            is SnapCommand.SwipeDividerToMaximize -> {
                dispatchSwipe(
                    cmd.startX.toFloat(),
                    cmd.startY.toFloat(),
                    cmd.endX.toFloat(),
                    cmd.endY.toFloat(),
                    260L,
                )
                ServiceStatusBus.postEvent("最大化 (中央バースワイプ)")
            }

            SnapCommand.NoOp -> {
                ServiceStatusBus.postEvent("既に目的の位置です")
            }
        }
    }

    private fun tryConsumePendingSwapToRight() {
        if (pendingSwapToRightUntilMs <= SystemClock.uptimeMillis()) {
            pendingSwapToRightUntilMs = 0L
            return
        }
        val layout = captureLayoutSnapshot()
        if (layout.position != SplitPosition.FULLSCREEN) {
            pendingSwapToRightUntilMs = 0L
            mainHandler.postDelayed({
                dispatchDoubleTap(layout.dividerX.toFloat(), layout.dividerY.toFloat())
                ServiceStatusBus.postEvent("右スナップ完了 (自動スワップ)")
            }, 180L)
        }
    }

    private fun dispatchDoubleTap(x: Float, y: Float) {
        runCatching {
            val path1 = Path().apply { moveTo(x, y) }
            val path2 = Path().apply { moveTo(x, y) }
            val description = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path1, 0L, 60L))
                .addStroke(GestureDescription.StrokeDescription(path2, 140L, 60L))
                .build()
            dispatchGesture(description, null, null)
        }
    }

    private fun dispatchSwipe(sx: Float, sy: Float, ex: Float, ey: Float, durationMs: Long) {
        runCatching {
            val path = Path().apply {
                moveTo(sx, sy)
                lineTo(ex, ey)
            }
            val description = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0L, durationMs))
                .build()
            dispatchGesture(description, null, null)
        }
    }
}