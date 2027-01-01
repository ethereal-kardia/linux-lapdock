package dev.ethereal.lapdock.window

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import dev.ethereal.lapdock.MainActivity
import dev.ethereal.lapdock.R

class RotationTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        syncTile()
    }

    override fun onClick() {
        if (!Settings.canDrawOverlays(this)) {
            val intent = Intent(this, MainActivity::class.java)
                .putExtra(RotationOverlayService.EXTRA_INITIAL_TAB, RotationOverlayService.TAB_WINDOW)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val pendingIntent = PendingIntent.getActivity(
                    this,
                    201,
                    intent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
                startActivityAndCollapse(pendingIntent)
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(intent)
            }
            return
        }
        RotationOverlayService.toggleLandscape(this)
        syncTile()
    }

    private fun syncTile() {
        val tile = qsTile ?: return
        val mode = WindowPrefs.rotationMode(this)
        tile.state = if (mode == RotationMode.OFF) Tile.STATE_INACTIVE else Tile.STATE_ACTIVE
        tile.label = getString(R.string.tile_label)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = mode.label
        }
        tile.updateTile()
    }

    companion object {
        fun requestSync(ctx: Context) {
            runCatching {
                requestListeningState(ctx, ComponentName(ctx, RotationTileService::class.java))
            }
        }
    }
}