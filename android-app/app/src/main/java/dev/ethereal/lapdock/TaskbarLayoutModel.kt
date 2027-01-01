package dev.ethereal.lapdock

import kotlin.math.roundToInt

data class ToolbarPartition<T>(
    val visible: List<T>,
    val overflow: List<T>,
)

object TaskbarLayoutModel {
    const val MIN_HORIZONTAL_SIZE_DP = 40
    const val MAX_HORIZONTAL_SIZE_DP = 96
    const val MIN_VERTICAL_SIZE_DP = 44
    const val MAX_VERTICAL_SIZE_DP = 280
    const val MIN_MANUAL_TOOLBAR_LENGTH_DP = 48
    const val MAX_TOOLBAR_LENGTH_DP = 900
    const val VERTICAL_LABEL_MIN_WIDTH_DP = 108

    fun clampHorizontalSizeDp(dp: Int): Int =
        dp.coerceIn(MIN_HORIZONTAL_SIZE_DP, MAX_HORIZONTAL_SIZE_DP)

    fun clampVerticalSizeDp(dp: Int): Int =
        dp.coerceIn(MIN_VERTICAL_SIZE_DP, MAX_VERTICAL_SIZE_DP)

    fun clampToolbarLengthDp(dp: Int): Int =
        if (dp <= 0) 0 else dp.coerceIn(MIN_MANUAL_TOOLBAR_LENGTH_DP, MAX_TOOLBAR_LENGTH_DP)

    fun shouldRenderLabel(
        showLabelPref: Boolean,
        position: TaskbarPosition,
        barSizeDp: Int,
    ): Boolean {
        if (!showLabelPref) return false
        return if (position == TaskbarPosition.LEFT) {
            barSizeDp >= VERTICAL_LABEL_MIN_WIDTH_DP
        } else {
            true
        }
    }

    fun <T> partitionToolbarItems(
        items: List<T>,
        maxLengthPx: Int,
        itemLengthsPx: List<Int>,
        overflowButtonPx: Int,
    ): ToolbarPartition<T> {
        if (items.isEmpty() || maxLengthPx <= 0) {
            return ToolbarPartition(visible = items, overflow = emptyList())
        }
        val lengths = items.indices.map { idx ->
            itemLengthsPx.getOrElse(idx) { itemLengthsPx.lastOrNull() ?: 0 }.coerceAtLeast(0)
        }
        if (lengths.sum() <= maxLengthPx) {
            return ToolbarPartition(visible = items, overflow = emptyList())
        }
        val budget = (maxLengthPx - overflowButtonPx.coerceAtLeast(0)).coerceAtLeast(0)
        val visible = ArrayList<T>(items.size)
        val overflow = ArrayList<T>()
        var used = 0
        for (i in items.indices) {
            val len = lengths[i]
            if (overflow.isEmpty() && used + len <= budget) {
                visible.add(items[i])
                used += len
            } else {
                overflow.add(items[i])
            }
        }
        return ToolbarPartition(visible = visible, overflow = overflow)
    }

    fun <T> reorderItem(items: List<T>, fromIndex: Int, toIndex: Int): List<T> {
        if (fromIndex !in items.indices || toIndex !in items.indices || fromIndex == toIndex) {
            return items
        }
        val mutable = items.toMutableList()
        val moved = mutable.removeAt(fromIndex)
        mutable.add(toIndex, moved)
        return mutable
    }

    fun <T> moveItemBy(items: List<T>, item: T, delta: Int): List<T> {
        val idx = items.indexOf(item)
        if (idx < 0 || delta == 0) return items
        val target = (idx + delta).coerceIn(0, items.lastIndex)
        return reorderItem(items, idx, target)
    }

    fun <T> mergeManualOrder(currentItems: List<T>, manualOrder: List<T>): List<T> {
        if (currentItems.isEmpty()) return emptyList()
        val currentSet = currentItems.toSet()
        val result = ArrayList<T>(currentItems.size)
        val seen = HashSet<T>(currentItems.size)
        for (item in manualOrder) {
            if (item in currentSet && seen.add(item)) {
                result.add(item)
            }
        }
        for (item in currentItems) {
            if (seen.add(item)) {
                result.add(item)
            }
        }
        return result
    }

    fun computeDropIndex(pointerCoordPx: Int, itemCentersPx: List<Int>): Int {
        if (itemCentersPx.isEmpty()) return 0
        for (i in itemCentersPx.indices) {
            if (pointerCoordPx < itemCentersPx[i]) {
                return i
            }
        }
        return itemCentersPx.lastIndex
    }

    fun computeResizedBarDp(
        position: TaskbarPosition,
        startSizeDp: Int,
        deltaPx: Int,
        density: Float,
    ): Int {
        val safeDensity = if (density > 0f) density else 1f
        val deltaDp = (deltaPx / safeDensity).roundToInt()
        return when (position) {
            TaskbarPosition.BOTTOM -> clampHorizontalSizeDp(startSizeDp - deltaDp)
            TaskbarPosition.TOP -> clampHorizontalSizeDp(startSizeDp + deltaDp)
            TaskbarPosition.LEFT -> clampVerticalSizeDp(startSizeDp + deltaDp)
        }
    }
}