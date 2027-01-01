package dev.ethereal.lapdock.window

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShortcutLogicTest {

    private fun down(keyCode: Int, repeatCount: Int = 0) = KeyInput(
        keyCode = keyCode,
        actionDown = true,
        repeatCount = repeatCount,
        metaPressed = false,
        altPressed = false,
        ctrlPressed = false,
    )

    private fun metaDown(keyCode: Int) = down(keyCode).copy(metaPressed = true)

    @Test
    fun `Win + DPAD_LEFT resolves to SNAP_LEFT`() {
        val result = ShortcutLogic.resolveShortcut(metaDown(ShortcutLogic.KEYCODE_DPAD_LEFT), ModifierKey.META)
        assertEquals(ShortcutAction.SNAP_LEFT, result)
    }

    @Test
    fun `Win + DPAD_RIGHT resolves to SNAP_RIGHT`() {
        val result = ShortcutLogic.resolveShortcut(metaDown(ShortcutLogic.KEYCODE_DPAD_RIGHT), ModifierKey.META)
        assertEquals(ShortcutAction.SNAP_RIGHT, result)
    }

    @Test
    fun `Win + DPAD_UP resolves to MAXIMIZE`() {
        val result = ShortcutLogic.resolveShortcut(metaDown(ShortcutLogic.KEYCODE_DPAD_UP), ModifierKey.META)
        assertEquals(ShortcutAction.MAXIMIZE, result)
    }

    @Test
    fun `Win + DPAD_DOWN resolves to DOWN_ACTION`() {
        val result = ShortcutLogic.resolveShortcut(metaDown(ShortcutLogic.KEYCODE_DPAD_DOWN), ModifierKey.META)
        assertEquals(ShortcutAction.DOWN_ACTION, result)
    }

    @Test
    fun `Win + R resolves to TOGGLE_LANDSCAPE`() {
        val result = ShortcutLogic.resolveShortcut(metaDown(ShortcutLogic.KEYCODE_R), ModifierKey.META)
        assertEquals(ShortcutAction.TOGGLE_LANDSCAPE, result)
    }

    @Test
    fun `key up event resolves to null`() {
        val input = down(ShortcutLogic.KEYCODE_DPAD_LEFT).copy(actionDown = false, metaPressed = true)
        assertNull(ShortcutLogic.resolveShortcut(input, ModifierKey.META))
    }

    @Test
    fun `repeat event resolves to null`() {
        val input = metaDown(ShortcutLogic.KEYCODE_DPAD_LEFT).copy(repeatCount = 1)
        assertNull(ShortcutLogic.resolveShortcut(input, ModifierKey.META))
    }

    @Test
    fun `ALT modifier resolves with alt key only`() {
        val input = down(ShortcutLogic.KEYCODE_DPAD_RIGHT).copy(altPressed = true)
        val result = ShortcutLogic.resolveShortcut(input, ModifierKey.ALT)
        assertEquals(ShortcutAction.SNAP_RIGHT, result)
    }

    @Test
    fun `META modifier does not resolve when alt pressed instead`() {
        val input = down(ShortcutLogic.KEYCODE_DPAD_LEFT).copy(altPressed = true)
        assertNull(ShortcutLogic.resolveShortcut(input, ModifierKey.META))
    }

    @Test
    fun `ALT modifier does not resolve when meta pressed instead`() {
        val input = metaDown(ShortcutLogic.KEYCODE_DPAD_LEFT)
        assertNull(ShortcutLogic.resolveShortcut(input, ModifierKey.ALT))
    }

    @Test
    fun `CTRL_ALT modifier resolves when ctrl and alt both pressed`() {
        val input = down(ShortcutLogic.KEYCODE_DPAD_UP).copy(ctrlPressed = true, altPressed = true)
        val result = ShortcutLogic.resolveShortcut(input, ModifierKey.CTRL_ALT)
        assertEquals(ShortcutAction.MAXIMIZE, result)
    }

    @Test
    fun `CTRL_ALT modifier does not resolve when only ctrl pressed`() {
        val input = down(ShortcutLogic.KEYCODE_DPAD_LEFT).copy(ctrlPressed = true)
        assertNull(ShortcutLogic.resolveShortcut(input, ModifierKey.CTRL_ALT))
    }

    @Test
    fun `CTRL_ALT modifier does not resolve when meta also pressed`() {
        val input = down(ShortcutLogic.KEYCODE_DPAD_LEFT)
            .copy(ctrlPressed = true, altPressed = true, metaPressed = true)
        assertNull(ShortcutLogic.resolveShortcut(input, ModifierKey.CTRL_ALT))
    }

    @Test
    fun `unknown key code resolves to null`() {
        val input = metaDown(12345)
        assertNull(ShortcutLogic.resolveShortcut(input, ModifierKey.META))
    }

    @Test
    fun `no modifier pressed resolves to null`() {
        val input = down(ShortcutLogic.KEYCODE_DPAD_LEFT)
        assertNull(ShortcutLogic.resolveShortcut(input, ModifierKey.META))
    }
}