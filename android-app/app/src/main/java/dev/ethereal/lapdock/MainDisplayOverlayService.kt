package dev.ethereal.lapdock

import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.provider.Settings
import android.view.Display
import androidx.core.content.ContextCompat

/**
 * メイン画面（Display 0）用のデスクトップオーバーレイ。
 * DesktopOverlayService を継承し、別プロセス (:mainoverlay) で常駐する。
 */
class MainDisplayOverlayService : DesktopOverlayService() {

    override val isMainDisplayInstance: Boolean get() = true
    override val notificationId: Int get() = NOTIF_ID_MAIN

    override fun resolveTargetDisplay(dm: DisplayManager, requestedDisplayId: Int): Display? =
        dm.getDisplay(Display.DEFAULT_DISPLAY)

    companion object {
        const val NOTIF_ID_MAIN = 2003

        /** 設定と権限に応じてメイン画面オーバーレイを起動/停止する。 */
        fun sync(context: Context) {
            val want = DesktopPrefs.mainDisplayOverlay(context) && Settings.canDrawOverlays(context)
            val intent = Intent(context, MainDisplayOverlayService::class.java)
            if (want) {
                runCatching { ContextCompat.startForegroundService(context, intent) }
            } else {
                runCatching { context.stopService(intent) }
            }
        }
    }
}