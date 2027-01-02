package dev.ethereal.lapdock.window

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Settings
import dev.ethereal.lapdock.DesktopPrefs
import dev.ethereal.lapdock.MainDisplayOverlayService

class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }
        if (DesktopPrefs.mainDisplayOverlay(context) && Settings.canDrawOverlays(context)) {
            MainDisplayOverlayService.sync(context)
        }
        if (!WindowPrefs.autoStartOnBoot(context)) return
        val mode = WindowPrefs.rotationMode(context)
        if (mode == RotationMode.OFF) return
        if (!Settings.canDrawOverlays(context)) return
        RotationOverlayService.applyMode(context, mode)
    }
}