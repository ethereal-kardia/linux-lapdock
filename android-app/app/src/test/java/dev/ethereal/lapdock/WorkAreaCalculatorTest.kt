package dev.ethereal.lapdock

import org.junit.Assert.assertEquals
import org.junit.Test

class WorkAreaCalculatorTest {

    @Test
    fun bottomTaskbar_shrinksHeight() {
        val result = WorkAreaCalculator.compute(3840, 2400, TaskbarPosition.BOTTOM, 78, false)
        assertEquals(WorkAreaRect(0, 0, 3840, 2322), result)
    }

    @Test
    fun topTaskbar_shrinksHeightFromTop() {
        val result = WorkAreaCalculator.compute(3840, 2400, TaskbarPosition.TOP, 78, false)
        assertEquals(WorkAreaRect(0, 78, 3840, 2400), result)
    }

    @Test
    fun leftTaskbar_shrinksWidthFromLeft() {
        val result = WorkAreaCalculator.compute(3840, 2400, TaskbarPosition.LEFT, 78, false)
        assertEquals(WorkAreaRect(78, 0, 3840, 2400), result)
    }

    @Test
    fun autoHide_returnsFullDisplay() {
        val bottom = WorkAreaCalculator.compute(3840, 2400, TaskbarPosition.BOTTOM, 78, true)
        val top = WorkAreaCalculator.compute(3840, 2400, TaskbarPosition.TOP, 78, true)
        val left = WorkAreaCalculator.compute(3840, 2400, TaskbarPosition.LEFT, 78, true)
        assertEquals(WorkAreaRect(0, 0, 3840, 2400), bottom)
        assertEquals(WorkAreaRect(0, 0, 3840, 2400), top)
        assertEquals(WorkAreaRect(0, 0, 3840, 2400), left)
    }

    @Test
    fun oversizedTaskbar_isClampedToOneThirdOfScreen() {
        val result = WorkAreaCalculator.compute(3840, 2400, TaskbarPosition.BOTTOM, 5000, false)
        assertEquals(WorkAreaRect(0, 0, 3840, 1600), result)
    }
}