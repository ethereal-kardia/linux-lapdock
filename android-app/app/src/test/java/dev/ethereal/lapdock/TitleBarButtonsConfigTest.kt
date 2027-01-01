package dev.ethereal.lapdock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TitleBarButtonsConfigTest {

    @Test
    fun parseNullReturnsStandardPreset() {
        assertEquals(TitleBarButtonPreset.STANDARD.buttons, TitleBarButtonConfig.parse(null))
    }

    @Test
    fun parseBlankReturnsEmptyList() {
        assertEquals(emptyList<TitleBarButton>(), TitleBarButtonConfig.parse(""))
        assertEquals(emptyList<TitleBarButton>(), TitleBarButtonConfig.parse("   "))
    }

    @Test
    fun parseIgnoresUnknownAndDuplicates() {
        val parsed = TitleBarButtonConfig.parse("CLOSE, unknown, MINIMIZE, close, MAXIMIZE")
        assertEquals(
            listOf(TitleBarButton.CLOSE, TitleBarButton.MINIMIZE, TitleBarButton.MAXIMIZE),
            parsed,
        )
    }

    @Test
    fun serializeRoundTripsOrder() {
        val list = listOf(TitleBarButton.CLOSE, TitleBarButton.SNAP_LEFT, TitleBarButton.MINIMIZE)
        val raw = TitleBarButtonConfig.serialize(list)
        assertEquals("CLOSE,SNAP_LEFT,MINIMIZE", raw)
        assertEquals(list, TitleBarButtonConfig.parse(raw))
    }

    @Test
    fun toggleRemovesExistingAndAppendsMissing() {
        val start = listOf(TitleBarButton.MINIMIZE, TitleBarButton.CLOSE)
        val removed = TitleBarButtonConfig.toggle(start, TitleBarButton.MINIMIZE)
        assertEquals(listOf(TitleBarButton.CLOSE), removed)
        val added = TitleBarButtonConfig.toggle(removed, TitleBarButton.MAXIMIZE)
        assertEquals(listOf(TitleBarButton.CLOSE, TitleBarButton.MAXIMIZE), added)
    }

    @Test
    fun moveLeftAndRightSwapWithinBounds() {
        val start = listOf(TitleBarButton.MINIMIZE, TitleBarButton.MAXIMIZE, TitleBarButton.CLOSE)
        assertEquals(
            listOf(TitleBarButton.MAXIMIZE, TitleBarButton.MINIMIZE, TitleBarButton.CLOSE),
            TitleBarButtonConfig.moveLeft(start, TitleBarButton.MAXIMIZE),
        )
        assertEquals(start, TitleBarButtonConfig.moveLeft(start, TitleBarButton.MINIMIZE))
        assertEquals(
            listOf(TitleBarButton.MINIMIZE, TitleBarButton.CLOSE, TitleBarButton.MAXIMIZE),
            TitleBarButtonConfig.moveRight(start, TitleBarButton.MAXIMIZE),
        )
        assertEquals(start, TitleBarButtonConfig.moveRight(start, TitleBarButton.CLOSE))
    }

    @Test
    fun detectPresetMatchesKnownOrReturnsNullForCustom() {
        assertEquals(TitleBarButtonPreset.STANDARD, TitleBarButtonConfig.detectPreset(TitleBarButtonPreset.STANDARD.buttons))
        assertEquals(TitleBarButtonPreset.SIMPLE, TitleBarButtonConfig.detectPreset(TitleBarButtonPreset.SIMPLE.buttons))
        assertEquals(TitleBarButtonPreset.MINIMAL, TitleBarButtonConfig.detectPreset(TitleBarButtonPreset.MINIMAL.buttons))
        assertNull(TitleBarButtonConfig.detectPreset(listOf(TitleBarButton.CLOSE, TitleBarButton.MINIMIZE)))
    }
}