package dev.ethereal.lapdock

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.ExecutorService
import kotlin.math.abs

object TitleBarLayout {
    fun computeBarRect(
        taskBounds: WorkAreaRect,
        workArea: WorkAreaRect,
        titleBarHeightPx: Int,
        windowingMode: Int,
        visible: Boolean,
    ): WorkAreaRect? {
        if (!visible || windowingMode != 5 || titleBarHeightPx <= 0) return null
        val left = taskBounds.left.coerceAtLeast(workArea.left)
        val right = taskBounds.right.coerceAtMost(workArea.right)
        if (right - left < 120) return null
        val top = (taskBounds.top - titleBarHeightPx).coerceAtLeast(workArea.top)
        val bottom = (top + titleBarHeightPx).coerceAtMost(workArea.bottom)
        if (bottom <= top) return null
        return WorkAreaRect(left, top, right, bottom)
    }

    fun isOccludedByFront(
        barRect: WorkAreaRect,
        frontRects: List<WorkAreaRect>,
    ): Boolean {
        for (front in frontRects) {
            if (barRect.left < front.right &&
                barRect.right > front.left &&
                barRect.top < front.bottom &&
                barRect.bottom > front.top
            ) {
                return true
            }
        }
        return false
    }

    fun isWithinTolerance(
        a: WorkAreaRect,
        b: WorkAreaRect,
        tolerancePx: Int = 48,
    ): Boolean =
        abs(a.left - b.left) <= tolerancePx &&
            abs(a.top - b.top) <= tolerancePx &&
            abs(a.right - b.right) <= tolerancePx &&
            abs(a.bottom - b.bottom) <= tolerancePx
}

sealed class DragDropOutcome {
    data class Snap(val action: String) : DragDropOutcome()
    data class Move(val newBounds: WorkAreaRect) : DragDropOutcome()
}

object TitleBarDragPlanner {
    fun planDrop(
        dropX: Int,
        dropY: Int,
        startBounds: WorkAreaRect,
        dx: Int,
        dy: Int,
        workArea: WorkAreaRect,
        titleBarHeightPx: Int,
        edgeThresholdPx: Int = 48,
        restoreBounds: WorkAreaRect? = null,
        grabRatioX: Float = 0.5f,
        grabOffsetY: Int = titleBarHeightPx.coerceAtLeast(0) / 2,
    ): DragDropOutcome {
        val cornerZone = (workArea.height / 4).coerceAtLeast(160)
        if (dropX <= workArea.left + edgeThresholdPx) {
            return when {
                dropY <= workArea.top + cornerZone -> DragDropOutcome.Snap("TOP_LEFT")
                dropY >= workArea.bottom - cornerZone -> DragDropOutcome.Snap("BOTTOM_LEFT")
                else -> DragDropOutcome.Snap("LEFT")
            }
        }
        if (dropX >= workArea.right - edgeThresholdPx) {
            return when {
                dropY <= workArea.top + cornerZone -> DragDropOutcome.Snap("TOP_RIGHT")
                dropY >= workArea.bottom - cornerZone -> DragDropOutcome.Snap("BOTTOM_RIGHT")
                else -> DragDropOutcome.Snap("RIGHT")
            }
        }
        if (dropY <= workArea.top + (edgeThresholdPx / 2).coerceAtLeast(16)) {
            return DragDropOutcome.Snap("MAXIMIZE")
        }

        val tb = titleBarHeightPx.coerceAtLeast(0)
        val safeTop = (workArea.top + tb).coerceAtMost(workArea.bottom - 1)
        val maxH = (workArea.bottom - safeTop).coerceAtLeast(160)
        val snapped = detectSnapState(startBounds, workArea, titleBarHeightPx) != null ||
            isMaximized(startBounds, workArea, titleBarHeightPx) ||
            isFullHeightSnapped(startBounds, workArea, titleBarHeightPx)
        if (snapped) {
            val base = restoreBounds ?: computeDefaultRestoreBounds(workArea, titleBarHeightPx)
            val w = base.width.coerceAtMost(workArea.width).coerceAtLeast(240)
            val h = base.height.coerceAtMost(maxH).coerceAtLeast(160)
            val ratio = grabRatioX.coerceIn(0.05f, 0.95f)
            val newLeft = (dropX - (w * ratio).toInt()).coerceIn(workArea.left, (workArea.right - w).coerceAtLeast(workArea.left))
            val newTop = (dropY - grabOffsetY + tb).coerceIn(safeTop, (workArea.bottom - h).coerceAtLeast(safeTop))
            return DragDropOutcome.Move(WorkAreaRect(newLeft, newTop, newLeft + w, newTop + h))
        }

        val w = startBounds.width.coerceAtMost(workArea.width).coerceAtLeast(240)
        val h = startBounds.height.coerceAtMost(maxH).coerceAtLeast(160)

        val newLeft = (startBounds.left + dx).coerceIn(workArea.left, (workArea.right - w).coerceAtLeast(workArea.left))
        val newTop = (startBounds.top + dy).coerceIn(safeTop, (workArea.bottom - h).coerceAtLeast(safeTop))
        return DragDropOutcome.Move(WorkAreaRect(newLeft, newTop, newLeft + w, newTop + h))
    }

    fun clampToWorkArea(
        bounds: WorkAreaRect,
        workArea: WorkAreaRect,
        titleBarHeightPx: Int,
    ): WorkAreaRect {
        val tb = titleBarHeightPx.coerceAtLeast(0)
        val safeTop = (workArea.top + tb).coerceAtMost(workArea.bottom - 1)
        val maxH = (workArea.bottom - safeTop).coerceAtLeast(160)
        val w = bounds.width.coerceAtMost(workArea.width).coerceAtLeast(240)
        val h = bounds.height.coerceAtMost(maxH).coerceAtLeast(160)
        val left = bounds.left.coerceIn(workArea.left, (workArea.right - w).coerceAtLeast(workArea.left))
        val top = bounds.top.coerceIn(safeTop, (workArea.bottom - h).coerceAtLeast(safeTop))
        return WorkAreaRect(left, top, left + w, top + h)
    }

    fun isMaximized(bounds: WorkAreaRect, workArea: WorkAreaRect, titleBarHeightPx: Int, tolerancePx: Int = 48): Boolean {
        val safeTop = workArea.top + titleBarHeightPx.coerceAtLeast(0)
        return abs(bounds.left - workArea.left) <= tolerancePx &&
            abs(bounds.top - safeTop) <= tolerancePx &&
            abs(bounds.right - workArea.right) <= tolerancePx &&
            abs(bounds.bottom - workArea.bottom) <= tolerancePx
    }

    fun isFullHeightSnapped(bounds: WorkAreaRect, workArea: WorkAreaRect, titleBarHeightPx: Int, tolerancePx: Int = 48): Boolean {
        val safeTop = workArea.top + titleBarHeightPx.coerceAtLeast(0)
        return abs(bounds.top - safeTop) <= tolerancePx &&
            abs(bounds.bottom - workArea.bottom) <= tolerancePx
    }

    fun computeSnapBounds(
        action: String,
        workArea: WorkAreaRect,
        titleBarHeightPx: Int,
    ): WorkAreaRect? {
        val tb = titleBarHeightPx.coerceAtLeast(0)
        val safeTop = (workArea.top + tb).coerceAtMost(workArea.bottom - 1)
        val midX = workArea.left + workArea.width / 2
        val midY = workArea.top + workArea.height / 2
        val bottomSafeTop = (midY + tb).coerceAtMost(workArea.bottom - 1)
        val leftRightEdge = midX.coerceAtLeast(workArea.left + 1)
        val rightLeftEdge = midX.coerceAtMost(workArea.right - 1)
        val topBottomEdge = midY.coerceAtLeast(safeTop + 1)
        return when (action) {
            "MAXIMIZE" -> WorkAreaRect(workArea.left, safeTop, workArea.right, workArea.bottom)
            "LEFT" -> WorkAreaRect(workArea.left, safeTop, leftRightEdge, workArea.bottom)
            "RIGHT" -> WorkAreaRect(rightLeftEdge, safeTop, workArea.right, workArea.bottom)
            "TOP_LEFT" -> WorkAreaRect(workArea.left, safeTop, leftRightEdge, topBottomEdge)
            "BOTTOM_LEFT" -> WorkAreaRect(workArea.left, bottomSafeTop, leftRightEdge, workArea.bottom)
            "TOP_RIGHT" -> WorkAreaRect(rightLeftEdge, safeTop, workArea.right, topBottomEdge)
            "BOTTOM_RIGHT" -> WorkAreaRect(rightLeftEdge, bottomSafeTop, workArea.right, workArea.bottom)
            else -> null
        }
    }

    fun detectSnapState(
        bounds: WorkAreaRect,
        workArea: WorkAreaRect,
        titleBarHeightPx: Int,
        tolerancePx: Int = 48,
    ): String? {
        val candidates = listOf(
            "MAXIMIZE",
            "LEFT",
            "RIGHT",
            "TOP_LEFT",
            "BOTTOM_LEFT",
            "TOP_RIGHT",
            "BOTTOM_RIGHT",
        )
        for (state in candidates) {
            val target = computeSnapBounds(state, workArea, titleBarHeightPx) ?: continue
            if (abs(bounds.left - target.left) <= tolerancePx &&
                abs(bounds.top - target.top) <= tolerancePx &&
                abs(bounds.right - target.right) <= tolerancePx &&
                abs(bounds.bottom - target.bottom) <= tolerancePx
            ) {
                return state
            }
        }
        return null
    }

    fun resolveKeyboardSnapAction(currentState: String?, keyAction: String): String? =
        when (keyAction.uppercase()) {
            "LEFT" -> when (currentState) {
                "TOP_RIGHT" -> "TOP_LEFT"
                "BOTTOM_RIGHT" -> "BOTTOM_LEFT"
                else -> "LEFT"
            }
            "RIGHT" -> when (currentState) {
                "TOP_LEFT" -> "TOP_RIGHT"
                "BOTTOM_LEFT" -> "BOTTOM_RIGHT"
                else -> "RIGHT"
            }
            "UP", "MAXIMIZE" -> when (currentState) {
                "LEFT" -> "TOP_LEFT"
                "RIGHT" -> "TOP_RIGHT"
                "BOTTOM_LEFT" -> "LEFT"
                "BOTTOM_RIGHT" -> "RIGHT"
                else -> "MAXIMIZE"
            }
            "DOWN" -> when (currentState) {
                "MAXIMIZE" -> "RESTORE"
                "LEFT" -> "BOTTOM_LEFT"
                "RIGHT" -> "BOTTOM_RIGHT"
                "TOP_LEFT" -> "LEFT"
                "TOP_RIGHT" -> "RIGHT"
                else -> "MINIMIZE"
            }
            else -> null
        }

    fun nextButtonSnapAction(currentState: String?, side: String): String =
        when (side.uppercase()) {
            "LEFT" -> when (currentState) {
                "LEFT" -> "TOP_LEFT"
                "TOP_LEFT" -> "BOTTOM_LEFT"
                else -> "LEFT"
            }
            "RIGHT" -> when (currentState) {
                "RIGHT" -> "TOP_RIGHT"
                "TOP_RIGHT" -> "BOTTOM_RIGHT"
                else -> "RIGHT"
            }
            else -> side.uppercase()
        }

    fun computeDefaultRestoreBounds(
        workArea: WorkAreaRect,
        titleBarHeightPx: Int,
    ): WorkAreaRect {
        val safeTop = (workArea.top + titleBarHeightPx.coerceAtLeast(0)).coerceAtMost(workArea.bottom - 1)
        val availH = (workArea.bottom - safeTop).coerceAtLeast(160)
        val w = (workArea.width * 0.65f).toInt().coerceIn(240, workArea.width.coerceAtLeast(240))
        val h = (availH * 0.75f).toInt().coerceIn(160, availH)
        val left = workArea.left + (workArea.width - w) / 2
        val top = safeTop + (availH - h) / 2
        return WorkAreaRect(left, top, left + w, top + h)
    }
}

class TitleBarOverlayManager(
    private val serviceContext: Context,
    private val displayContext: Context,
    private val windowManager: WindowManager,
    private val client: LapdockWindowMgrClient,
    private val ioExecutor: ExecutorService,
    private val displayId: Int,
) {
    private data class BarEntry(
        val view: LinearLayout,
        val titleView: TextView,
        var lastRect: WorkAreaRect,
        var lastTaskBounds: WorkAreaRect,
        var lastWorkArea: WorkAreaRect,
        var lastTitleBarHeightPx: Int,
        var lastFocused: Boolean,
        var isDragging: Boolean = false,
        var lastTapMs: Long = 0L,
        var optimisticBounds: WorkAreaRect? = null,
        var optimisticUntilMs: Long = 0L,
    )

    private val entries = LinkedHashMap<Int, BarEntry>()
    private val savedRestoreBounds = HashMap<Int, WorkAreaRect>()
    private val suppressedUntilMs = HashMap<Int, Long>()
    private val liveDragLock = Any()
    private var liveDragPendingTaskId = -1
    private var liveDragPendingBounds: WorkAreaRect? = null
    private var liveDragInFlight = false
    private var lastLiveDragSentMs = 0L

    private fun scheduleLiveDragResize(taskId: Int, bounds: WorkAreaRect) {
        val now = SystemClock.uptimeMillis()
        var shouldDispatch = false
        synchronized(liveDragLock) {
            liveDragPendingTaskId = taskId
            liveDragPendingBounds = bounds
            if (!liveDragInFlight && now - lastLiveDragSentMs >= 25L) {
                liveDragInFlight = true
                shouldDispatch = true
            }
        }
        if (shouldDispatch) {
            dispatchLiveDragLoop()
        }
    }

    private fun dispatchLiveDragLoop() {
        ioExecutor.execute {
            while (true) {
                val tid: Int
                val rect: WorkAreaRect
                synchronized(liveDragLock) {
                    val pending = liveDragPendingBounds
                    val pendingId = liveDragPendingTaskId
                    if (pending == null || pendingId < 0) {
                        liveDragInFlight = false
                        return@execute
                    }
                    tid = pendingId
                    rect = pending
                    liveDragPendingBounds = null
                    lastLiveDragSentMs = SystemClock.uptimeMillis()
                }
                client.resizeTask(tid, rect)
            }
        }
    }

    private fun clearPendingLiveDrag(taskId: Int) {
        synchronized(liveDragLock) {
            if (liveDragPendingTaskId == taskId) {
                liveDragPendingTaskId = -1
                liveDragPendingBounds = null
            }
        }
    }

    fun update(state: DesktopState?, enabled: Boolean, titleBarHeightPx: Int) {
        if (!enabled || state == null || titleBarHeightPx <= 0) {
            clear()
            return
        }
        val now = SystemClock.uptimeMillis()
        suppressedUntilMs.entries.removeIf { it.value <= now }
        val activeIds = HashSet<Int>()
        val existingTaskIds = state.tasks.mapTo(HashSet()) { it.taskId }
        savedRestoreBounds.keys.retainAll(existingTaskIds)

        val homePkg = DesktopPrefs.resolveActiveHomePackage(serviceContext)
        val frontOccludingRects = ArrayList<WorkAreaRect>()
        for (task in state.tasks) {
            if (!homePkg.isNullOrEmpty() && task.packageName == homePkg) {
                break
            }
            if ((suppressedUntilMs[task.taskId] ?: 0L) > now) {
                continue
            }
            val barRect = TitleBarLayout.computeBarRect(
                taskBounds = task.bounds,
                workArea = state.workArea,
                titleBarHeightPx = titleBarHeightPx,
                windowingMode = task.windowingMode,
                visible = task.visible,
            )
            if (barRect == null) {
                if (task.visible) frontOccludingRects.add(task.bounds)
                continue
            }
            val occluded = TitleBarLayout.isOccludedByFront(barRect, frontOccludingRects)
            frontOccludingRects.add(task.bounds)
            frontOccludingRects.add(barRect)
            if (occluded) {
                continue
            }
            activeIds.add(task.taskId)

            val existing = entries[task.taskId]
            if (existing == null) {
                val created = createEntry(task, barRect, state.workArea, titleBarHeightPx)
                if (created != null) {
                    entries[task.taskId] = created
                }
            } else {
                existing.lastWorkArea = state.workArea
                existing.lastTitleBarHeightPx = titleBarHeightPx
                val optBounds = existing.optimisticBounds
                val holdOptimistic = optBounds != null && existing.optimisticUntilMs > now &&
                    !TitleBarLayout.isWithinTolerance(task.bounds, optBounds)
                if (!holdOptimistic) {
                    existing.optimisticBounds = null
                    existing.optimisticUntilMs = 0L
                    existing.lastTaskBounds = task.bounds
                    if (!existing.isDragging && existing.lastRect != barRect) {
                        val lp = buildLayoutParams(barRect)
                        runCatching { windowManager.updateViewLayout(existing.view, lp) }
                        existing.lastRect = barRect
                    }
                }
                if (existing.lastFocused != task.focused) {
                    applyFocusStyle(existing.view, existing.titleView, task.focused)
                    existing.lastFocused = task.focused
                }
            }
        }

        val toRemove = entries.keys.filter { it !in activeIds }
        for (tid in toRemove) {
            entries.remove(tid)?.let { entry ->
                runCatching { windowManager.removeView(entry.view) }
            }
        }
    }

    fun invalidateBars() {
        for (entry in entries.values) {
            runCatching { windowManager.removeView(entry.view) }
        }
        entries.clear()
    }

    fun clear() {
        invalidateBars()
        savedRestoreBounds.clear()
        suppressedUntilMs.clear()
    }

    private fun applyOptimisticMove(
        entry: BarEntry,
        targetBounds: WorkAreaRect,
        workArea: WorkAreaRect,
        titleBarHeightPx: Int,
    ) {
        val targetBarRect = TitleBarLayout.computeBarRect(
            taskBounds = targetBounds,
            workArea = workArea,
            titleBarHeightPx = titleBarHeightPx,
            windowingMode = 5,
            visible = true,
        )
        if (targetBarRect != null) {
            runCatching { windowManager.updateViewLayout(entry.view, buildLayoutParams(targetBarRect)) }
            entry.lastRect = targetBarRect
        }
        entry.lastTaskBounds = targetBounds
        entry.optimisticBounds = targetBounds
        entry.optimisticUntilMs = SystemClock.uptimeMillis() + 850L
    }

    private fun suppressBar(taskId: Int, durationMs: Long = 700L) {
        suppressedUntilMs[taskId] = SystemClock.uptimeMillis() + durationMs
        entries.remove(taskId)?.let { entry ->
            runCatching { windowManager.removeView(entry.view) }
        }
    }

    fun snapTaskByKeyboard(
        task: DesktopTask,
        workArea: WorkAreaRect,
        titleBarHeightPx: Int,
        action: String,
        homePackage: String?,
    ) {
        val currentBounds = entries[task.taskId]?.lastTaskBounds ?: task.bounds
        val currentState = TitleBarDragPlanner.detectSnapState(currentBounds, workArea, titleBarHeightPx)
        val resolved = TitleBarDragPlanner.resolveKeyboardSnapAction(currentState, action) ?: return
        when (resolved) {
            "MINIMIZE" -> {
                suppressBar(task.taskId)
                ioExecutor.execute {
                    client.minimizeTask(task.taskId, homePackage, displayId)
                }
            }
            "RESTORE" -> {
                val rawTarget = savedRestoreBounds.remove(task.taskId)
                    ?: TitleBarDragPlanner.computeDefaultRestoreBounds(workArea, titleBarHeightPx)
                val target = TitleBarDragPlanner.clampToWorkArea(rawTarget, workArea, titleBarHeightPx)
                entries[task.taskId]?.let { applyOptimisticMove(it, target, workArea, titleBarHeightPx) }
                ioExecutor.execute {
                    client.focusTask(task.taskId)
                    client.resizeTask(task.taskId, target)
                }
            }
            else -> {
                if (currentState == null) {
                    savedRestoreBounds[task.taskId] = currentBounds
                }
                val target = TitleBarDragPlanner.computeSnapBounds(resolved, workArea, titleBarHeightPx) ?: return
                entries[task.taskId]?.let { applyOptimisticMove(it, target, workArea, titleBarHeightPx) }
                ioExecutor.execute {
                    client.focusTask(task.taskId)
                    client.resizeTask(task.taskId, target)
                }
            }
        }
    }

    private fun performSnap(taskId: Int, entry: BarEntry, action: String) {
        val targetBounds = if (action == "RESTORE") {
            val rawTarget = savedRestoreBounds.remove(taskId)
                ?: TitleBarDragPlanner.computeDefaultRestoreBounds(
                    entry.lastWorkArea,
                    entry.lastTitleBarHeightPx,
                )
            TitleBarDragPlanner.clampToWorkArea(
                rawTarget,
                entry.lastWorkArea,
                entry.lastTitleBarHeightPx,
            )
        } else {
            val currentState = TitleBarDragPlanner.detectSnapState(
                entry.lastTaskBounds,
                entry.lastWorkArea,
                entry.lastTitleBarHeightPx,
            )
            if (currentState == null) {
                savedRestoreBounds[taskId] = entry.lastTaskBounds
            }
            TitleBarDragPlanner.computeSnapBounds(
                action = action,
                workArea = entry.lastWorkArea,
                titleBarHeightPx = entry.lastTitleBarHeightPx,
            )
        } ?: return

        applyOptimisticMove(entry, targetBounds, entry.lastWorkArea, entry.lastTitleBarHeightPx)
        ioExecutor.execute {
            client.focusTask(taskId)
            client.resizeTask(taskId, targetBounds)
        }
    }

    private fun createEntry(
        task: DesktopTask,
        rect: WorkAreaRect,
        workArea: WorkAreaRect,
        titleBarHeightPx: Int,
    ): BarEntry? {
        val density = displayContext.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt().coerceAtLeast(1)

        val root = LinearLayout(displayContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), 0, dp(4), 0)
        }

        val dragArea = LinearLayout(displayContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }

        val appIcon = resolveAppIcon(task.packageName)
        if (appIcon != null) {
            val iconSize = dp(16)
            val iconView = ImageView(displayContext).apply {
                setImageDrawable(appIcon)
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = LinearLayout.LayoutParams(iconSize, iconSize).apply {
                    marginEnd = dp(6)
                }
            }
            dragArea.addView(iconView)
        }

        val labelText = resolveAppLabel(task.packageName)
        val titleView = TextView(displayContext).apply {
            text = labelText
            textSize = 12f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            gravity = Gravity.CENTER_VERTICAL
        }
        dragArea.addView(titleView)
        root.addView(dragArea)

        val entry = BarEntry(
            view = root,
            titleView = titleView,
            lastRect = rect,
            lastTaskBounds = task.bounds,
            lastWorkArea = workArea,
            lastTitleBarHeightPx = titleBarHeightPx,
            lastFocused = task.focused,
        )

        var downRawX = 0f
        var downRawY = 0f
        var startBarRect = rect
        var startTaskBounds = task.bounds
        var dragWasSnapped = false
        var dragGrabRatioX = 0.5f
        var dragGrabOffsetY = titleBarHeightPx / 2
        var dragPreviewWidth = rect.width
        var dragPreviewHeight = task.bounds.height

        dragArea.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startBarRect = entry.lastRect
                    startTaskBounds = entry.lastTaskBounds
                    dragWasSnapped = TitleBarDragPlanner.detectSnapState(
                        startTaskBounds,
                        entry.lastWorkArea,
                        entry.lastTitleBarHeightPx,
                    ) != null || TitleBarDragPlanner.isMaximized(
                        startTaskBounds,
                        entry.lastWorkArea,
                        entry.lastTitleBarHeightPx,
                    ) || TitleBarDragPlanner.isFullHeightSnapped(
                        startTaskBounds,
                        entry.lastWorkArea,
                        entry.lastTitleBarHeightPx,
                    )
                    dragGrabRatioX = if (startBarRect.width > 0) {
                        ((downRawX - startBarRect.left) / startBarRect.width.toFloat()).coerceIn(0.05f, 0.95f)
                    } else {
                        0.5f
                    }
                    dragGrabOffsetY = (downRawY - startBarRect.top).toInt().coerceIn(0, startBarRect.height.coerceAtLeast(1))
                    val safeTop = (entry.lastWorkArea.top + entry.lastTitleBarHeightPx.coerceAtLeast(0))
                        .coerceAtMost(entry.lastWorkArea.bottom - 1)
                    val maxH = (entry.lastWorkArea.bottom - safeTop).coerceAtLeast(160)
                    if (dragWasSnapped) {
                        val base = savedRestoreBounds[task.taskId]
                            ?: TitleBarDragPlanner.computeDefaultRestoreBounds(entry.lastWorkArea, entry.lastTitleBarHeightPx)
                        dragPreviewWidth = base.width.coerceAtMost(entry.lastWorkArea.width).coerceAtLeast(240)
                        dragPreviewHeight = base.height.coerceAtMost(maxH).coerceAtLeast(160)
                    } else {
                        dragPreviewWidth = startTaskBounds.width.coerceAtMost(entry.lastWorkArea.width).coerceAtLeast(240)
                        dragPreviewHeight = startTaskBounds.height.coerceAtMost(maxH).coerceAtLeast(160)
                    }
                    entry.isDragging = false
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downRawX).toInt()
                    val dy = (event.rawY - downRawY).toInt()
                    if (!entry.isDragging && (abs(dx) > 10 || abs(dy) > 10)) {
                        entry.isDragging = true
                        ioExecutor.execute { client.focusTask(task.taskId) }
                    }
                    if (entry.isDragging) {
                        val wa = entry.lastWorkArea
                        val tb = entry.lastTitleBarHeightPx.coerceAtLeast(0)
                        val safeTop = (wa.top + tb).coerceAtMost(wa.bottom - 1)
                        val rawLeft = if (dragWasSnapped) {
                            event.rawX.toInt() - (dragPreviewWidth * dragGrabRatioX).toInt()
                        } else {
                            startTaskBounds.left + dx
                        }
                        val rawTaskTop = if (dragWasSnapped) {
                            event.rawY.toInt() - dragGrabOffsetY + tb
                        } else {
                            startTaskBounds.top + dy
                        }
                        val liveLeft = rawLeft.coerceIn(wa.left, (wa.right - dragPreviewWidth).coerceAtLeast(wa.left))
                        val liveTaskTop = rawTaskTop.coerceIn(safeTop, (wa.bottom - dragPreviewHeight).coerceAtLeast(safeTop))
                        val liveBounds = WorkAreaRect(
                            left = liveLeft,
                            top = liveTaskTop,
                            right = liveLeft + dragPreviewWidth,
                            bottom = liveTaskTop + dragPreviewHeight,
                        )
                        val previewBarTop = (liveTaskTop - tb).coerceAtLeast(wa.top)
                        val previewRect = WorkAreaRect(
                            left = liveLeft,
                            top = previewBarTop,
                            right = liveLeft + dragPreviewWidth,
                            bottom = previewBarTop + startBarRect.height,
                        )
                        runCatching { windowManager.updateViewLayout(root, buildLayoutParams(previewRect)) }
                        entry.lastRect = previewRect
                        entry.lastTaskBounds = liveBounds
                        entry.optimisticBounds = liveBounds
                        entry.optimisticUntilMs = SystemClock.uptimeMillis() + 500L
                        scheduleLiveDragResize(task.taskId, liveBounds)
                    }
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    if (entry.isDragging) {
                        entry.isDragging = false
                        clearPendingLiveDrag(task.taskId)
                        applyOptimisticMove(entry, startTaskBounds, entry.lastWorkArea, entry.lastTitleBarHeightPx)
                        ioExecutor.execute { client.resizeTask(task.taskId, startTaskBounds) }
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    val dx = (event.rawX - downRawX).toInt()
                    val dy = (event.rawY - downRawY).toInt()
                    if (entry.isDragging) {
                        entry.isDragging = false
                        clearPendingLiveDrag(task.taskId)
                        val outcome = TitleBarDragPlanner.planDrop(
                            dropX = event.rawX.toInt(),
                            dropY = event.rawY.toInt(),
                            startBounds = startTaskBounds,
                            dx = dx,
                            dy = dy,
                            workArea = entry.lastWorkArea,
                            titleBarHeightPx = entry.lastTitleBarHeightPx,
                            restoreBounds = if (dragWasSnapped) savedRestoreBounds[task.taskId] else null,
                            grabRatioX = dragGrabRatioX,
                            grabOffsetY = dragGrabOffsetY,
                        )
                        when (outcome) {
                            is DragDropOutcome.Snap -> {
                                performSnap(task.taskId, entry, outcome.action)
                            }
                            is DragDropOutcome.Move -> {
                                if (dragWasSnapped) {
                                    savedRestoreBounds.remove(task.taskId)
                                }
                                applyOptimisticMove(
                                    entry = entry,
                                    targetBounds = outcome.newBounds,
                                    workArea = entry.lastWorkArea,
                                    titleBarHeightPx = entry.lastTitleBarHeightPx,
                                )
                                ioExecutor.execute {
                                    client.focusTask(task.taskId)
                                    client.resizeTask(task.taskId, outcome.newBounds)
                                }
                            }
                        }
                    } else {
                        val now = SystemClock.uptimeMillis()
                        if (now - entry.lastTapMs <= 350L) {
                            entry.lastTapMs = 0L
                            val isMax = TitleBarDragPlanner.isMaximized(
                                entry.lastTaskBounds,
                                entry.lastWorkArea,
                                entry.lastTitleBarHeightPx,
                            )
                            performSnap(task.taskId, entry, if (isMax) "RESTORE" else "MAXIMIZE")
                        } else {
                            entry.lastTapMs = now
                            ioExecutor.execute { client.focusTask(task.taskId) }
                        }
                    }
                    true
                }

                else -> false
            }
        }

        fun addBtn(symbol: String, textColor: Int, widthDp: Int = 28, onClick: () -> Unit) {
            val btn = TextView(displayContext).apply {
                text = symbol
                textSize = 13f
                setTextColor(textColor)
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(dp(widthDp), ViewGroup.LayoutParams.MATCH_PARENT)
                setOnClickListener { onClick() }
            }
            root.addView(btn)
        }

        fun addSnapBtn(button: TitleBarButton, iconColor: Int, onClick: () -> Unit) {
            val btn = ImageView(displayContext).apply {
                setImageDrawable(TitleBarSnapIconDrawable(button, iconColor, density))
                scaleType = ImageView.ScaleType.FIT_XY
                layoutParams = LinearLayout.LayoutParams(dp(button.defaultWidthDp), ViewGroup.LayoutParams.MATCH_PARENT)
                setOnClickListener { onClick() }
            }
            root.addView(btn)
        }

        val btnColor = Color.parseColor("#CBD5DF")
        val quarterBtnColor = Color.parseColor("#9FB8CC")
        val closeBtnColor = Color.parseColor("#F08080")
        for (button in DesktopPrefs.titleBarButtons(serviceContext)) {
            when (button) {
                TitleBarButton.SNAP_LEFT -> addSnapBtn(button, btnColor) {
                    performSnap(task.taskId, entry, "LEFT")
                }
                TitleBarButton.SNAP_RIGHT -> addSnapBtn(button, btnColor) {
                    performSnap(task.taskId, entry, "RIGHT")
                }
                TitleBarButton.SNAP_TOP_LEFT -> addSnapBtn(button, quarterBtnColor) {
                    performSnap(task.taskId, entry, "TOP_LEFT")
                }
                TitleBarButton.SNAP_BOTTOM_LEFT -> addSnapBtn(button, quarterBtnColor) {
                    performSnap(task.taskId, entry, "BOTTOM_LEFT")
                }
                TitleBarButton.SNAP_TOP_RIGHT -> addSnapBtn(button, quarterBtnColor) {
                    performSnap(task.taskId, entry, "TOP_RIGHT")
                }
                TitleBarButton.SNAP_BOTTOM_RIGHT -> addSnapBtn(button, quarterBtnColor) {
                    performSnap(task.taskId, entry, "BOTTOM_RIGHT")
                }
                TitleBarButton.MINIMIZE -> addBtn(button.symbol, btnColor, widthDp = button.defaultWidthDp) {
                    suppressBar(task.taskId)
                    val homePkg = DesktopPrefs.resolveActiveHomePackage(serviceContext)
                    ioExecutor.execute { client.minimizeTask(task.taskId, homePkg, displayId) }
                }
                TitleBarButton.MAXIMIZE -> addBtn(button.symbol, btnColor, widthDp = button.defaultWidthDp) {
                    val isMax = TitleBarDragPlanner.isMaximized(
                        entry.lastTaskBounds,
                        entry.lastWorkArea,
                        entry.lastTitleBarHeightPx,
                    )
                    performSnap(task.taskId, entry, if (isMax) "RESTORE" else "MAXIMIZE")
                }
                TitleBarButton.CLOSE -> addBtn(button.symbol, closeBtnColor, widthDp = button.defaultWidthDp) {
                    suppressBar(task.taskId)
                    ioExecutor.execute { client.closeTask(task.taskId) }
                }
            }
        }

        applyFocusStyle(root, titleView, task.focused)

        val added = runCatching {
            windowManager.addView(root, buildLayoutParams(rect))
            true
        }.getOrDefault(false)
        if (!added) return null
        return entry
    }

    private fun applyFocusStyle(root: View, titleView: TextView, focused: Boolean) {
        val bg = GradientDrawable().apply {
            setColor(if (focused) Color.argb(240, 28, 38, 48) else Color.argb(220, 20, 25, 31))
            setStroke(2, if (focused) Color.parseColor("#3FB8C9") else Color.parseColor("#2B3640"))
        }
        root.background = bg
        titleView.setTextColor(if (focused) Color.WHITE else Color.parseColor("#9BA8B5"))
    }

    private fun buildLayoutParams(rect: WorkAreaRect): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
            rect.width,
            rect.height,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = rect.left
            y = rect.top
        }

    private fun resolveAppLabel(pkg: String): String = runCatching {
        val pm = serviceContext.packageManager
        val info = pm.getApplicationInfo(pkg, 0)
        pm.getApplicationLabel(info).toString()
    }.getOrDefault(pkg.substringAfterLast('.'))

    private fun resolveAppIcon(pkg: String): Drawable? = runCatching {
        serviceContext.packageManager.getApplicationIcon(pkg)
    }.getOrNull()
}