package dev.ethereal.lapdock

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.ExecutorService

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
        var lastFocused: Boolean,
    )

    private val entries = LinkedHashMap<Int, BarEntry>()

    fun update(state: DesktopState?, enabled: Boolean, titleBarHeightPx: Int) {
        if (!enabled || state == null || titleBarHeightPx <= 0) {
            clear()
            return
        }
        val activeIds = HashSet<Int>()
        for (task in state.tasks) {
            if (task.packageName == serviceContext.packageName) continue
            val barRect = TitleBarLayout.computeBarRect(
                taskBounds = task.bounds,
                workArea = state.workArea,
                titleBarHeightPx = titleBarHeightPx,
                windowingMode = task.windowingMode,
                visible = task.visible,
            ) ?: continue
            activeIds.add(task.taskId)

            val existing = entries[task.taskId]
            if (existing == null) {
                val created = createEntry(task, barRect)
                if (created != null) {
                    entries[task.taskId] = created
                }
            } else {
                if (existing.lastRect != barRect) {
                    val lp = buildLayoutParams(barRect)
                    runCatching { windowManager.updateViewLayout(existing.view, lp) }
                    existing.lastRect = barRect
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

    fun clear() {
        for (entry in entries.values) {
            runCatching { windowManager.removeView(entry.view) }
        }
        entries.clear()
    }

    private fun createEntry(task: DesktopTask, rect: WorkAreaRect): BarEntry? {
        val density = displayContext.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt().coerceAtLeast(1)

        val root = LinearLayout(displayContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), 0, dp(4), 0)
        }

        val labelText = resolveAppLabel(task.packageName)
        val titleView = TextView(displayContext).apply {
            text = labelText
            textSize = 12f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            gravity = Gravity.CENTER_VERTICAL
            setOnClickListener {
                ioExecutor.execute { client.focusTask(task.taskId) }
            }
        }
        root.addView(titleView)

        fun addBtn(symbol: String, textColor: Int, onClick: () -> Unit) {
            val btn = TextView(displayContext).apply {
                text = symbol
                textSize = 13f
                setTextColor(textColor)
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(dp(28), ViewGroup.LayoutParams.MATCH_PARENT)
                setOnClickListener { onClick() }
            }
            root.addView(btn)
        }

        val btnColor = Color.parseColor("#CBD5DF")
        addBtn("◧", btnColor) {
            client.requestSnapViaEtherealWindow(serviceContext, displayId, task.taskId, "LEFT")
        }
        addBtn("◨", btnColor) {
            client.requestSnapViaEtherealWindow(serviceContext, displayId, task.taskId, "RIGHT")
        }
        addBtn("—", btnColor) {
            ioExecutor.execute { client.minimizeTask(task.taskId) }
        }
        addBtn("□", btnColor) {
            client.requestSnapViaEtherealWindow(serviceContext, displayId, task.taskId, "MAXIMIZE")
        }
        addBtn("✕", Color.parseColor("#F08080")) {
            ioExecutor.execute { client.closeTask(task.taskId) }
        }

        applyFocusStyle(root, titleView, task.focused)

        val added = runCatching {
            windowManager.addView(root, buildLayoutParams(rect))
            true
        }.getOrDefault(false)
        if (!added) return null
        return BarEntry(root, titleView, rect, task.focused)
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
}