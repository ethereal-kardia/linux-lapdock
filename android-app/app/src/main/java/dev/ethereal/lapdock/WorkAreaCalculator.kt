package dev.ethereal.lapdock

enum class TaskbarPosition {
    BOTTOM,
    TOP,
    LEFT,
}

data class WorkAreaRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
}

object WorkAreaCalculator {

    fun compute(
        displayWidth: Int,
        displayHeight: Int,
        position: TaskbarPosition,
        taskbarSizePx: Int,
        autoHide: Boolean,
    ): WorkAreaRect {
        val w = displayWidth.coerceAtLeast(1)
        val h = displayHeight.coerceAtLeast(1)
        if (autoHide) {
            return WorkAreaRect(0, 0, w, h)
        }
        val bar = taskbarSizePx.coerceIn(0, minOf(w, h) / 3)
        return when (position) {
            TaskbarPosition.BOTTOM -> WorkAreaRect(0, 0, w, (h - bar).coerceAtLeast(1))
            TaskbarPosition.TOP -> WorkAreaRect(0, bar.coerceAtMost(h - 1), w, h)
            TaskbarPosition.LEFT -> WorkAreaRect(bar.coerceAtMost(w - 1), 0, w, h)
        }
    }
}