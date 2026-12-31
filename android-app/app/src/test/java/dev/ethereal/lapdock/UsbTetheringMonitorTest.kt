package dev.ethereal.lapdock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbTetheringMonitorTest {

    @Test
    fun recognizesUsbTetheringInterfacePrefixes() {
        assertTrue(isUsbTetheringInterfaceName("rndis0"))
        assertTrue(isUsbTetheringInterfaceName("usb0"))
        assertTrue(isUsbTetheringInterfaceName("ncm0"))
        assertTrue(isUsbTetheringInterfaceName("RNDIS1"))
        assertFalse(isUsbTetheringInterfaceName("wlan0"))
        assertFalse(isUsbTetheringInterfaceName("rmnet_data0"))
        assertFalse(isUsbTetheringInterfaceName("lo"))
    }

    @Test
    fun detectsActiveUsbTetheringAmongInterfaces() {
        val status = detectUsbTetheringFromEntries(
            listOf(
                "wlan0" to "192.168.0.25",
                "rndis0" to "10.114.186.69",
            ),
        )
        assertTrue(status.active)
        assertEquals("rndis0", status.interfaceName)
        assertEquals("10.114.186.69", status.ipAddress)
    }

    @Test
    fun returnsInactiveWhenNoUsbTetheringPresent() {
        val status = detectUsbTetheringFromEntries(
            listOf(
                "wlan0" to "192.168.0.25",
                "rmnet_data0" to "10.20.30.40",
            ),
        )
        assertFalse(status.active)
        assertNull(status.interfaceName)
        assertNull(status.ipAddress)
    }

    @Test
    fun ignoresBlankIpEntries() {
        val status = detectUsbTetheringFromEntries(listOf("rndis0" to ""))
        assertFalse(status.active)
    }
}