package dev.ethereal.lapdock

import org.junit.Assert.assertEquals
import org.junit.Test

class StreamConfigTest {

    @Test
    fun landscapeIsScaledDownAndAligned() {
        // 3840x2160 with max 1920 -> scale 0.5 -> 1920x1080, then floor to 16.
        val (w, h) = computeAlignedSize(3840, 2160, 1920)
        assertEquals(1920, w)
        assertEquals(1072, h) // 1080 floored to multiple of 16
    }

    @Test
    fun portraitIsScaledDownAndAligned() {
        val (w, h) = computeAlignedSize(2160, 3840, 1920)
        assertEquals(1072, w)
        assertEquals(1920, h)
    }

    @Test
    fun noScalingNeededWhenWithinLimit() {
        val (w, h) = computeAlignedSize(1280, 720, 1920)
        assertEquals(1280, w)
        assertEquals(720, h)
    }

    @Test
    fun floorsToMultipleOf16() {
        // 1000 is not a multiple of 16; 1000/16 = 62.5 -> 62*16 = 992.
        val (w, h) = computeAlignedSize(1000, 1000, 1920)
        assertEquals(992, w)
        assertEquals(992, h)
    }

    @Test
    fun guardsAgainstNonPositiveDimensions() {
        assertEquals(16 to 16, computeAlignedSize(0, 0, 1920))
        assertEquals(16 to 16, computeAlignedSize(-1, 100, 1920))
        assertEquals(16 to 16, computeAlignedSize(100, -1, 1920))
    }

    @Test
    fun enforcesMinimumSizeAfterScaling() {
        // Extreme downscale should still yield at least 16 on each side.
        val (w, h) = computeAlignedSize(100, 100, 1)
        assertEquals(16, w)
        assertEquals(16, h)
    }
}