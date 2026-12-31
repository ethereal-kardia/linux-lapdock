package dev.ethereal.lapdock

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import java.net.Inet4Address
import java.net.NetworkInterface

data class UsbTetheringStatus(
    val active: Boolean,
    val interfaceName: String? = null,
    val ipAddress: String? = null,
)

fun isUsbTetheringInterfaceName(name: String): Boolean {
    val lower = name.lowercase()
    return lower.startsWith("rndis") || lower.startsWith("usb") || lower.startsWith("ncm")
}

fun detectUsbTetheringFromEntries(entries: List<Pair<String, String>>): UsbTetheringStatus {
    val match = entries.firstOrNull { (iface, ip) ->
        isUsbTetheringInterfaceName(iface) && ip.isNotBlank()
    }
    return if (match != null) {
        UsbTetheringStatus(
            active = true,
            interfaceName = match.first,
            ipAddress = match.second,
        )
    } else {
        UsbTetheringStatus(active = false)
    }
}

fun detectUsbTethering(): UsbTetheringStatus {
    val entries = mutableListOf<Pair<String, String>>()
    try {
        val interfaces = NetworkInterface.getNetworkInterfaces()
        if (interfaces != null) {
            for (ni in interfaces) {
                if (!ni.isUp || ni.isLoopback) continue
                val name = ni.name ?: continue
                for (addr in ni.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress
                        if (!ip.isNullOrBlank()) {
                            entries.add(name to ip)
                        }
                    }
                }
            }
        }
    } catch (_: Exception) {
        return UsbTetheringStatus(active = false)
    }
    return detectUsbTetheringFromEntries(entries)
}

fun openTetheringSettings(context: Context): Boolean {
    val candidates = listOf(
        Intent().setClassName("com.android.settings", "com.android.settings.TetherSettings"),
        Intent("android.settings.TETHER_SETTINGS"),
        Intent(Settings.ACTION_WIRELESS_SETTINGS),
        Intent(Settings.ACTION_SETTINGS),
    )
    for (intent in candidates) {
        try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            return true
        } catch (_: ActivityNotFoundException) {
            // Try next fallback intent.
        } catch (_: SecurityException) {
            // Try next fallback intent.
        }
    }
    return false
}