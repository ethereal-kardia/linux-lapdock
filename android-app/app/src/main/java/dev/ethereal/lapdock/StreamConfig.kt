package dev.ethereal.lapdock

import java.net.Inet4Address
import java.net.NetworkInterface
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class StreamConfig(
    val maxLongSide: Int = 0,
    val fps: Int = 60,
    val bitrateMbps: Int = 12,
    val port: Int = 8080,
)

data class StreamUiState(
    val isStreaming: Boolean = false,
    val clientConnected: Boolean = false,
    val clientAddress: String? = null,
    val aoaDetected: Boolean = false,
    val aoaConnected: Boolean = false,
    val aoaLabel: String? = null,
    val hostWidth: Int = 0,
    val hostHeight: Int = 0,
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

/**
 * ホスト（ノートPC）の横向き解像度・アスペクト比を基準に配信解像度を 16 の倍数で算出する。
 * スマホ本体の縦横回転には追従せず、常に横向き (width >= height) で出力する。
 * - hostWidth / hostHeight が未通知 (<= 0) の場合はフォールバックとして横 1920x1080 を基準にする。
 * - maxLongSide == 0 (自動) の場合はホスト解像度そのまま（長辺上限 3840）を 16 の倍数で返す。
 * - maxLongSide > 0 (4K/2.5K/1080p/720p) の場合はホストのアスペクト比を維持して長辺を合わせる。
 */
fun computeTargetCaptureSize(
    maxLongSide: Int,
    hostWidth: Int = 0,
    hostHeight: Int = 0,
): Pair<Int, Int> {
    val hasHost = hostWidth > 0 && hostHeight > 0
    val baseW = if (hasHost) maxOf(hostWidth, hostHeight) else 1920
    val baseH = if (hasHost) minOf(hostWidth, hostHeight) else 1080

    val targetLongSide = if (maxLongSide > 0) {
        minOf(maxLongSide, 3840)
    } else {
        minOf(baseW, 3840)
    }

    val scale = targetLongSide.toDouble() / baseW.toDouble()
    var w = ((baseW * scale).toInt() / 16) * 16
    var h = ((baseH * scale).toInt() / 16) * 16
    if (w < 16) w = 16
    if (h < 16) h = 16
    return w to h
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