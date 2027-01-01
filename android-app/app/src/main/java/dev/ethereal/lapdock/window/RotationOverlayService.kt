package dev.ethereal.lapdock.window

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import dev.ethereal.lapdock.MainActivity
import dev.ethereal.lapdock.R

class RotationOverlayService : Service() {

    private var overlayView: View? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_SET_FOLLOW_USER -> WindowPrefs.setRotationMode(this, RotationMode.FOLLOW_USER)
            ACTION_SET_LANDSCAPE -> WindowPrefs.setRotationMode(this, RotationMode.SENSOR_LANDSCAPE)
            ACTION_SET_OFF -> WindowPrefs.setRotationMode(this, RotationMode.OFF)
        }

        val mode = WindowPrefs.rotationMode(this)
        ServiceStatusBus.activeMode.value = mode

        if (mode == RotationMode.OFF || !Settings.canDrawOverlays(this)) {
            removeOverlay()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            RotationTileService.requestSync(this)
            return START_NOT_STICKY
        }

        val notification = buildNotification(mode)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        addOrUpdateOverlay(mode)
        RotationTileService.requestSync(this)
        return START_STICKY
    }

    override fun onDestroy() {
        removeOverlay()
        super.onDestroy()
    }

    private fun addOrUpdateOverlay(mode: RotationMode) {
        runCatching {
            val windowManager = getSystemService(WindowManager::class.java)
            val view = overlayView ?: View(this).also {
                it.setBackgroundColor(Color.TRANSPARENT)
            }
            val params = WindowManager.LayoutParams(
                0,
                0,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT,
            )
            params.screenOrientation = mode.screenOrientation!!
            if (view.isAttachedToWindow) {
                windowManager.updateViewLayout(view, params)
            } else {
                windowManager.addView(view, params)
            }
            overlayView = view
        }
    }

    private fun removeOverlay() {
        runCatching {
            overlayView?.let { view ->
                getSystemService(WindowManager::class.java).removeViewImmediate(view)
            }
        }
        overlayView = null
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "画面回転ガード",
            NotificationManager.IMPORTANCE_LOW,
        )
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(mode: RotationMode): Notification {
        val contentIntent = PendingIntent.getActivity(
            this,
            101,
            Intent(this, MainActivity::class.java).putExtra(EXTRA_INITIAL_TAB, TAB_WINDOW),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val followUserIntent = serviceAction(ACTION_SET_FOLLOW_USER, 104)
        val landscapeIntent = serviceAction(ACTION_SET_LANDSCAPE, 102)
        val offIntent = serviceAction(ACTION_SET_OFF, 103)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.app_name))
            .setContentText("回転ガード: ${mode.label}")
            .setSmallIcon(R.drawable.ic_tile_rotation)
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .addAction(0, "画面向き維持", followUserIntent)
            .addAction(0, "横固定", landscapeIntent)
            .addAction(0, "OFF", offIntent)
            .build()
    }

    private fun serviceAction(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, RotationOverlayService::class.java).setAction(action)
        return PendingIntent.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    companion object {
        const val EXTRA_INITIAL_TAB = "initial_tab"
        const val TAB_LAPDOCK = "lapdock"
        const val TAB_WINDOW = "window"
        const val ACTION_SET_FOLLOW_USER = "dev.ethereal.lapdock.action.SET_FOLLOW_USER"
        const val ACTION_SET_LANDSCAPE = "dev.ethereal.lapdock.action.SET_LANDSCAPE"
        const val ACTION_SET_OFF = "dev.ethereal.lapdock.action.SET_OFF"
        private const val CHANNEL_ID = "ethereal_lapdock_rotation"
        private const val NOTIFICATION_ID = 3001

        fun applyMode(ctx: Context, mode: RotationMode) {
            WindowPrefs.setRotationMode(ctx, mode)
            ServiceStatusBus.activeMode.value = mode
            if (mode == RotationMode.OFF) {
                ctx.stopService(Intent(ctx, RotationOverlayService::class.java))
                RotationTileService.requestSync(ctx)
            } else if (Settings.canDrawOverlays(ctx)) {
                ContextCompat.startForegroundService(
                    ctx,
                    Intent(ctx, RotationOverlayService::class.java),
                )
            }
        }

        fun toggleLandscape(ctx: Context): RotationMode {
            val next = WindowPrefs.toggleLandscape(ctx)
            applyMode(ctx, next)
            return next
        }
    }
}