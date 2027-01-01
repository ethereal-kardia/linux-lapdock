package dev.ethereal.lapdock

import org.junit.Assert.assertEquals
import org.junit.Test

class TaskbarLayoutModelTest {

    // --- clampHorizontalSizeDp (40..96) ---

    @Test
    fun clampHorizontal_zero_isClampedToMin() {
        assertEquals(40, TaskbarLayoutModel.clampHorizontalSizeDp(0))
    }

    @Test
    fun clampHorizontal_negative_isClampedToMin() {
        assertEquals(40, TaskbarLayoutModel.clampHorizontalSizeDp(-100))
    }

    @Test
    fun clampHorizontal_justBelowMin_isClampedToMin() {
        assertEquals(40, TaskbarLayoutModel.clampHorizontalSizeDp(39))
    }

    @Test
    fun clampHorizontal_atMin_isUnchanged() {
        assertEquals(40, TaskbarLayoutModel.clampHorizontalSizeDp(40))
    }

    @Test
    fun clampHorizontal_midRange_isUnchanged() {
        assertEquals(68, TaskbarLayoutModel.clampHorizontalSizeDp(68))
    }

    @Test
    fun clampHorizontal_atMax_isUnchanged() {
        assertEquals(96, TaskbarLayoutModel.clampHorizontalSizeDp(96))
    }

    @Test
    fun clampHorizontal_aboveMax_isClampedToMax() {
        assertEquals(96, TaskbarLayoutModel.clampHorizontalSizeDp(97))
        assertEquals(96, TaskbarLayoutModel.clampHorizontalSizeDp(5000))
    }

    // --- clampVerticalSizeDp (44..280) ---

    @Test
    fun clampVertical_zero_isClampedToMin() {
        assertEquals(44, TaskbarLayoutModel.clampVerticalSizeDp(0))
    }

    @Test
    fun clampVertical_negative_isClampedToMin() {
        assertEquals(44, TaskbarLayoutModel.clampVerticalSizeDp(-50))
    }

    @Test
    fun clampVertical_justBelowMin_isClampedToMin() {
        assertEquals(44, TaskbarLayoutModel.clampVerticalSizeDp(43))
    }

    @Test
    fun clampVertical_midRange_isUnchanged() {
        assertEquals(150, TaskbarLayoutModel.clampVerticalSizeDp(150))
    }

    @Test
    fun clampVertical_atMax_isUnchanged() {
        assertEquals(280, TaskbarLayoutModel.clampVerticalSizeDp(280))
    }

    @Test
    fun clampVertical_aboveMax_isClampedToMax() {
        assertEquals(280, TaskbarLayoutModel.clampVerticalSizeDp(281))
        assertEquals(280, TaskbarLayoutModel.clampVerticalSizeDp(9999))
    }

    // --- clampToolbarLengthDp (0 or 48..900) ---

    @Test
    fun clampToolbarLength_zero_meansAutoFit() {
        assertEquals(0, TaskbarLayoutModel.clampToolbarLengthDp(0))
    }

    @Test
    fun clampToolbarLength_negative_meansAutoFit() {
        assertEquals(0, TaskbarLayoutModel.clampToolbarLengthDp(-10))
    }

    @Test
    fun clampToolbarLength_smallPositive_isRaisedToMin() {
        assertEquals(48, TaskbarLayoutModel.clampToolbarLengthDp(1))
        assertEquals(48, TaskbarLayoutModel.clampToolbarLengthDp(47))
    }

    @Test
    fun clampToolbarLength_atMin_isUnchanged() {
        assertEquals(48, TaskbarLayoutModel.clampToolbarLengthDp(48))
    }

    @Test
    fun clampToolbarLength_midRange_isUnchanged() {
        assertEquals(500, TaskbarLayoutModel.clampToolbarLengthDp(500))
    }

    @Test
    fun clampToolbarLength_atMax_isUnchanged() {
        assertEquals(900, TaskbarLayoutModel.clampToolbarLengthDp(900))
    }

    @Test
    fun clampToolbarLength_aboveMax_isClampedToMax() {
        assertEquals(900, TaskbarLayoutModel.clampToolbarLengthDp(901))
        assertEquals(900, TaskbarLayoutModel.clampToolbarLengthDp(10000))
    }

    // --- shouldRenderLabel ---

    @Test
    fun shouldRenderLabel_prefOff_isAlwaysFalse() {
        assertEquals(false, TaskbarLayoutModel.shouldRenderLabel(false, TaskbarPosition.BOTTOM, 52))
        assertEquals(false, TaskbarLayoutModel.shouldRenderLabel(false, TaskbarPosition.TOP, 96))
        assertEquals(false, TaskbarLayoutModel.shouldRenderLabel(false, TaskbarPosition.LEFT, 200))
    }

    @Test
    fun shouldRenderLabel_horizontalBars_isTrueWhenPrefOn() {
        assertEquals(true, TaskbarLayoutModel.shouldRenderLabel(true, TaskbarPosition.BOTTOM, 52))
        assertEquals(true, TaskbarLayoutModel.shouldRenderLabel(true, TaskbarPosition.TOP, 96))
    }

    @Test
    fun shouldRenderLabel_verticalBar_narrowWidth_stillTrueWhenPrefOn() {
        assertEquals(true, TaskbarLayoutModel.shouldRenderLabel(true, TaskbarPosition.LEFT, 44))
        assertEquals(true, TaskbarLayoutModel.shouldRenderLabel(true, TaskbarPosition.LEFT, 107))
    }

    @Test
    fun shouldRenderLabel_verticalBar_atMinWidth_isTrue() {
        assertEquals(true, TaskbarLayoutModel.shouldRenderLabel(true, TaskbarPosition.LEFT, 108))
    }

    @Test
    fun shouldRenderLabel_verticalBar_aboveMinWidth_isTrue() {
        assertEquals(true, TaskbarLayoutModel.shouldRenderLabel(true, TaskbarPosition.LEFT, 200))
    }

    // --- partitionToolbarItems ---

    @Test
    fun partition_emptyItems_returnsEmptyPartition() {
        val result = TaskbarLayoutModel.partitionToolbarItems(
            items = emptyList<String>(),
            maxLengthPx = 100,
            itemLengthsPx = emptyList(),
            overflowButtonPx = 20,
        )
        assertEquals(emptyList<String>(), result.visible)
        assertEquals(emptyList<String>(), result.overflow)
    }

    @Test
    fun partition_zeroMaxLength_isAutoFitEverythingVisible() {
        val items = listOf("a", "b", "c")
        val result = TaskbarLayoutModel.partitionToolbarItems(
            items = items,
            maxLengthPx = 0,
            itemLengthsPx = listOf(30, 30, 30),
            overflowButtonPx = 20,
        )
        assertEquals(items, result.visible)
        assertEquals(emptyList<String>(), result.overflow)
    }

    @Test
    fun partition_negativeMaxLength_isAutoFitEverythingVisible() {
        val items = listOf("a", "b")
        val result = TaskbarLayoutModel.partitionToolbarItems(
            items = items,
            maxLengthPx = -10,
            itemLengthsPx = listOf(30, 30),
            overflowButtonPx = 20,
        )
        assertEquals(items, result.visible)
        assertEquals(emptyList<String>(), result.overflow)
    }

    @Test
    fun partition_allItemsFit_returnsAllVisible() {
        val items = listOf("a", "b", "c")
        val result = TaskbarLayoutModel.partitionToolbarItems(
            items = items,
            maxLengthPx = 100,
            itemLengthsPx = listOf(30, 30, 30),
            overflowButtonPx = 20,
        )
        assertEquals(items, result.visible)
        assertEquals(emptyList<String>(), result.overflow)
    }

    @Test
    fun partition_overflow_splitsAfterReservingOverflowButton() {
        val result = TaskbarLayoutModel.partitionToolbarItems(
            items = listOf("a", "b", "c", "d"),
            maxLengthPx = 100,
            itemLengthsPx = listOf(30, 30, 30, 30),
            overflowButtonPx = 20,
        )
        // budget = 100 - 20 = 80 -> a(30) + b(30) fit, c/d overflow
        assertEquals(listOf("a", "b"), result.visible)
        assertEquals(listOf("c", "d"), result.overflow)
    }

    @Test
    fun partition_overflowButtonConsumesAllBudget_nothingVisible() {
        val result = TaskbarLayoutModel.partitionToolbarItems(
            items = listOf("a", "b"),
            maxLengthPx = 50,
            itemLengthsPx = listOf(30, 30),
            overflowButtonPx = 60,
        )
        assertEquals(emptyList<String>(), result.visible)
        assertEquals(listOf("a", "b"), result.overflow)
    }

    @Test
    fun partition_missingItemLengths_fallBackToLastKnownLength() {
        val result = TaskbarLayoutModel.partitionToolbarItems(
            items = listOf("a", "b", "c"),
            maxLengthPx = 25,
            itemLengthsPx = listOf(10),
            overflowButtonPx = 0,
        )
        // lengths fallback -> [10, 10, 10]; budget = 25 -> a + b visible, c overflow
        assertEquals(listOf("a", "b"), result.visible)
        assertEquals(listOf("c"), result.overflow)
    }

    // --- reorderItem ---

    @Test
    fun reorder_normalMove_shiftsItems() {
        val result = TaskbarLayoutModel.reorderItem(listOf("a", "b", "c", "d"), fromIndex = 0, toIndex = 2)
        assertEquals(listOf("b", "c", "a", "d"), result)
    }

    @Test
    fun reorder_fromEndToStart_movesToEndOfList() {
        val result = TaskbarLayoutModel.reorderItem(listOf("a", "b", "c", "d"), fromIndex = 3, toIndex = 0)
        assertEquals(listOf("d", "a", "b", "c"), result)
    }

    @Test
    fun reorder_fromStartToEnd() {
        val result = TaskbarLayoutModel.reorderItem(listOf("a", "b", "c"), fromIndex = 0, toIndex = 2)
        assertEquals(listOf("b", "c", "a"), result)
    }

    @Test
    fun reorder_sameIndex_isNoOp() {
        val items = listOf("a", "b", "c")
        assertEquals(items, TaskbarLayoutModel.reorderItem(items, fromIndex = 1, toIndex = 1))
    }

    @Test
    fun reorder_outOfRangeFrom_isNoOp() {
        val items = listOf("a", "b", "c")
        assertEquals(items, TaskbarLayoutModel.reorderItem(items, fromIndex = -1, toIndex = 2))
        assertEquals(items, TaskbarLayoutModel.reorderItem(items, fromIndex = 3, toIndex = 0))
    }

    @Test
    fun reorder_outOfRangeTo_isNoOp() {
        val items = listOf("a", "b", "c")
        assertEquals(items, TaskbarLayoutModel.reorderItem(items, fromIndex = 0, toIndex = -1))
        assertEquals(items, TaskbarLayoutModel.reorderItem(items, fromIndex = 0, toIndex = 3))
    }

    // --- moveItemBy ---

    @Test
    fun moveItemBy_positiveDelta_movesRight() {
        val result = TaskbarLayoutModel.moveItemBy(listOf("a", "b", "c"), "a", 1)
        assertEquals(listOf("b", "a", "c"), result)
    }

    @Test
    fun moveItemBy_negativeDelta_movesLeft() {
        val result = TaskbarLayoutModel.moveItemBy(listOf("a", "b", "c"), "c", -1)
        assertEquals(listOf("a", "c", "b"), result)
    }

    @Test
    fun moveItemBy_itemNotPresent_isNoOp() {
        val items = listOf("a", "b", "c")
        assertEquals(items, TaskbarLayoutModel.moveItemBy(items, "z", 1))
    }

    @Test
    fun moveItemBy_zeroDelta_isNoOp() {
        val items = listOf("a", "b", "c")
        assertEquals(items, TaskbarLayoutModel.moveItemBy(items, "a", 0))
    }

    @Test
    fun moveItemBy_deltaBeyondEnd_isClampedToLastIndex() {
        val result = TaskbarLayoutModel.moveItemBy(listOf("a", "b", "c"), "a", 10)
        assertEquals(listOf("b", "c", "a"), result)
    }

    @Test
    fun moveItemBy_deltaBeforeStart_isClampedToFirstIndex() {
        val result = TaskbarLayoutModel.moveItemBy(listOf("a", "b", "c"), "c", -10)
        assertEquals(listOf("c", "a", "b"), result)
    }

    // --- mergeManualOrder ---

    @Test
    fun mergeManualOrder_emptyManualOrder_preservesCurrentOrder() {
        val current = listOf("A", "B", "C")
        assertEquals(current, TaskbarLayoutModel.mergeManualOrder(current, emptyList()))
    }

    @Test
    fun mergeManualOrder_manualOrderTakesPrecedence() {
        val current = listOf("A", "B", "C")
        val result = TaskbarLayoutModel.mergeManualOrder(current, listOf("C", "A"))
        assertEquals(listOf("C", "A", "B"), result)
    }

    @Test
    fun mergeManualOrder_terminatedTaskInManualOrder_isRemoved() {
        val current = listOf("A", "B", "C")
        val result = TaskbarLayoutModel.mergeManualOrder(current, listOf("C", "X", "A"))
        assertEquals(listOf("C", "A", "B"), result)
    }

    @Test
    fun mergeManualOrder_newTaskNotInManualOrder_appendedAtEnd() {
        val current = listOf("A", "B", "C", "D")
        // X = terminated task (gone from current), D reordered to front, A/C appended in current order
        val result = TaskbarLayoutModel.mergeManualOrder(current, listOf("D", "X", "B"))
        assertEquals(listOf("D", "B", "A", "C"), result)
    }

    @Test
    fun mergeManualOrder_emptyCurrent_returnsEmpty() {
        assertEquals(emptyList<String>(), TaskbarLayoutModel.mergeManualOrder(emptyList(), listOf("A", "B")))
    }

    @Test
    fun mergeManualOrder_duplicateEntriesInManualOrder_areDeduplicated() {
        val current = listOf("A", "B")
        val result = TaskbarLayoutModel.mergeManualOrder(current, listOf("A", "A", "B"))
        assertEquals(listOf("A", "B"), result)
    }

    // --- computeDropIndex ---

    @Test
    fun computeDropIndex_emptyList_returnsZero() {
        assertEquals(0, TaskbarLayoutModel.computeDropIndex(123, emptyList()))
    }

    @Test
    fun computeDropIndex_beforeFirstItem_returnsZero() {
        assertEquals(0, TaskbarLayoutModel.computeDropIndex(50, listOf(100, 200, 300)))
    }

    @Test
    fun computeDropIndex_betweenItems_returnsFollowingIndex() {
        assertEquals(1, TaskbarLayoutModel.computeDropIndex(150, listOf(100, 200, 300)))
        assertEquals(2, TaskbarLayoutModel.computeDropIndex(250, listOf(100, 200, 300)))
    }

    @Test
    fun computeDropIndex_atItemCenter_dropsAfterThatItem() {
        assertEquals(2, TaskbarLayoutModel.computeDropIndex(200, listOf(100, 200, 300)))
    }

    @Test
    fun computeDropIndex_afterLastItem_returnsLastIndex() {
        assertEquals(2, TaskbarLayoutModel.computeDropIndex(350, listOf(100, 200, 300)))
    }

    // --- computeResizedBarDp ---

    @Test
    fun computeResizedBar_bottomDragUp_growsBar() {
        // drag up = negative deltaPx on a bottom bar
        assertEquals(64, TaskbarLayoutModel.computeResizedBarDp(TaskbarPosition.BOTTOM, 52, -12, 1f))
    }

    @Test
    fun computeResizedBar_bottomDragDown_shrinksBar() {
        assertEquals(46, TaskbarLayoutModel.computeResizedBarDp(TaskbarPosition.BOTTOM, 52, 6, 1f))
    }

    @Test
    fun computeResizedBar_topDragDown_growsBar() {
        // drag down = positive deltaPx on a top bar
        assertEquals(64, TaskbarLayoutModel.computeResizedBarDp(TaskbarPosition.TOP, 52, 12, 1f))
    }

    @Test
    fun computeResizedBar_leftDragRight_growsBar() {
        // drag right = positive deltaPx on a left bar
        assertEquals(76, TaskbarLayoutModel.computeResizedBarDp(TaskbarPosition.LEFT, 64, 12, 1f))
    }

    @Test
    fun computeResizedBar_densityScalesDelta() {
        // 24px at density 2f = 12dp
        assertEquals(92, TaskbarLayoutModel.computeResizedBarDp(TaskbarPosition.BOTTOM, 80, -24, 2f))
    }

    @Test
    fun computeResizedBar_nonPositiveDensity_fallsBackTo1() {
        assertEquals(64, TaskbarLayoutModel.computeResizedBarDp(TaskbarPosition.BOTTOM, 52, -12, 0f))
        assertEquals(64, TaskbarLayoutModel.computeResizedBarDp(TaskbarPosition.BOTTOM, 52, -12, -1f))
    }

    @Test
    fun computeResizedBar_bottomGrowth_isClampedToMax() {
        assertEquals(96, TaskbarLayoutModel.computeResizedBarDp(TaskbarPosition.BOTTOM, 52, -100, 1f))
    }

    @Test
    fun computeResizedBar_topGrowth_isClampedToMin() {
        assertEquals(40, TaskbarLayoutModel.computeResizedBarDp(TaskbarPosition.TOP, 52, -200, 1f))
    }

    @Test
    fun computeResizedBar_leftGrowth_isClampedToVerticalMax() {
        assertEquals(280, TaskbarLayoutModel.computeResizedBarDp(TaskbarPosition.LEFT, 64, 500, 1f))
    }
}