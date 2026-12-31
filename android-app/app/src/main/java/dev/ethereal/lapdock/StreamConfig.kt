package dev.ethereal.lapdock

import java.net.Inet4Address
import java.net.NetworkInterface
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class StreamConfig(
    val maxLongSide: Int = 1920,
    val fps: Int = 60,
    val bitrateMbps: Int = 8,
    val port: Int = 8080,
)

data class StreamUiState(
    val isStreaming: Boolean = false,
    val clientConnected: Boolean = false,
    val clientAddress: String? = null,
    val aoaDetected: Boolean = false,
    val aoaConnected: Boolean = false,
    val aoaLabel: String? = null,
    val localAddresses: List<String> = emptyList(),
    val usbTethering: UsbTetheringStatus = UsbTetheringStatus(active = false),
    val width: Int = 0,
    val height: Int = 0,
    val port: Int = 8080,
    val lastError: String? = null,
)

object StreamStateHolder {
    private val _state = MutableStateFlow(StreamUiState())
    val state: StateFlow<StreamUiState> = _state.asStateFlow()

    fun update(transform: (StreamUiState) -> StreamUiState) {
        _state.value = transform(_state.value)
    }

    fun setStreaming(streaming: Boolean) {
        update { it.copy(isStreaming = streaming) }
    }

    fun setClient(connected: Boolean, address: String?) {
        update { it.copy(clientConnected = connected, clientAddress = address) }
    }

    fun setError(error: String?) {
        update { it.copy(lastError = error) }
    }
}

fun computeAlignedSize(displayWidth: Int, displayHeight: Int, maxLongSide: Int): Pair<Int, Int> {
    if (displayWidth <= 0 || displayHeight <= 0) {
        return 16 to 16
    }

    val longSide = maxOf(displayWidth, displayHeight)
    val scale = if (longSide > maxLongSide) {
        maxLongSide.toDouble() / longSide.toDouble()
    } else {
        1.0
    }

    var width = (displayWidth * scale).toInt()
    var height = (displayHeight * scale).toInt()

    width = (width / 16) * 16
    height = (height / 16) * 16

    if (width < 16) width = 16
    if (height < 16) height = 16

    return width to height
}

fun listLocalIpv4Addresses(): List<String> {
    val result = mutableListOf<String>()
    try {
        val interfaces = NetworkInterface.getNetworkInterfaces()
        for (ni in interfaces) {
            if (!ni.isUp || ni.isLoopback) continue
            val addresses = ni.inetAddresses
            for (addr in addresses) {
                if (addr is Inet4Address && !addr.isLoopbackAddress) {
                    addr.hostAddress?.let { result.add(it) }
                }
            }
        }
    } catch (_: Exception) {
        // Network interface enumeration is best-effort.
    }

    return result.sortedWith(
        compareBy<String> { ip ->
            when {
                ip.startsWith("10.") -> 0
                ip.startsWith("192.168.") -> 1
                else -> 2
            }
        }.thenBy { it }
    )
}