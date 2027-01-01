package dev.ethereal.lapdock.window

import android.content.pm.ActivityInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RotationModeTest {

    @Test
    fun `FOLLOW_USER maps to SCREEN_ORIENTATION_USER`() {
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_USER, RotationMode.FOLLOW_USER.screenOrientation)
        assertEquals(RotationMode.FOLLOW_USER, RotationMode.fromKey("follow_user"))
    }

    @Test
    fun `all modes round-trip via key`() {
        RotationMode.entries.forEach { mode ->
            assertEquals(mode, RotationMode.fromKey(mode.key))
        }
        assertNull(RotationMode.OFF.screenOrientation)
        assertEquals(RotationMode.OFF, RotationMode.fromKey("unknown_key"))
    }

    @Test
    fun `nextToggleMode turns ON to FOLLOW_USER when last active is OFF`() {
        assertEquals(
            RotationMode.FOLLOW_USER,
            RotationMode.nextToggleMode(current = RotationMode.OFF, lastActiveMode = RotationMode.OFF),
        )
    }

    @Test
    fun `nextToggleMode restores last active mode when turning ON`() {
        assertEquals(
            RotationMode.SENSOR_LANDSCAPE,
            RotationMode.nextToggleMode(current = RotationMode.OFF, lastActiveMode = RotationMode.SENSOR_LANDSCAPE),
        )
    }

    @Test
    fun `nextToggleMode turns OFF from any active mode`() {
        listOf(
            RotationMode.FOLLOW_USER,
            RotationMode.SENSOR_LANDSCAPE,
            RotationMode.LANDSCAPE,
            RotationMode.PORTRAIT,
        ).forEach { active ->
            assertEquals(
                RotationMode.OFF,
                RotationMode.nextToggleMode(current = active, lastActiveMode = active),
            )
        }
    }
}