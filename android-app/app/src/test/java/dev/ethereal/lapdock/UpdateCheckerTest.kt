package dev.ethereal.lapdock

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCheckerTest {

    @Test
    fun `newer minor version detected`() {
        assertTrue(UpdateChecker.isNewer("0.1.0", "0.2.0"))
    }

    @Test
    fun `same version is not newer`() {
        assertFalse(UpdateChecker.isNewer("0.1.0", "0.1.0"))
    }

    @Test
    fun `older latest version is not newer`() {
        assertFalse(UpdateChecker.isNewer("0.2.0", "0.1.9"))
    }

    @Test
    fun `v prefix stripped and multi digit compared numerically`() {
        assertTrue(UpdateChecker.isNewer("v0.2.0", "v0.10.0"))
    }

    @Test
    fun `longer version with trailing component is newer`() {
        assertTrue(UpdateChecker.isNewer("0.1.0", "0.1.0.1"))
    }

    @Test
    fun `empty latest version is not newer`() {
        assertFalse(UpdateChecker.isNewer("0.1.0", ""))
    }
}