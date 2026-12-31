package dev.ethereal.lapdock

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.hardware.usb.UsbManager
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Surface
import androidx.core.app.NotificationCompat

class ScreenCaptureService : Service() {

    companion object {
        const val ACTION_START = "dev.ethereal.lapdock.action.START"
        const val ACTION_STOP = "dev.ethereal.lapdock.action.STOP"
        const val ACTION_REFRESH_AOA = "dev.ethereal.lapdock.action.REFRESH_AOA"

        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_MAX_LONG_SIDE = "max_long_side"
        const val EXTRA_FPS = "fps"
        const val EXTRA_BITRATE_MBPS = "bitrate_mbps"
        const val EXTRA_PORT = "port"

        private const val CHANNEL_ID = "ethereal_lapdock_stream"
        private const val NOTIF_ID = 1001
        private const val NOTIF_STOP_REQUEST = 1002
    }

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var codec: MediaCodec? = null
    private var inputSurface: Surface? = null
    private var server: H264StreamServer? = null
    private var aoaSink: UsbAccessoryStreamSink? = null
    private var usbDetachReceiver: BroadcastReceiver? = null
    private var readThread: Thread? = null

    @Volatile
    private var running = false

    private var width = 0
    private var height = 0
    private var configMaxLongSide = 0
    private var configFps = 60
    private var configBitrateMbps = 12
    private var configPort = 8080
    private var hostWidth = 0
    private var hostHeight = 0

    private val encoderLock = Any()
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> handleStart(intent)
            ACTION_REFRESH_AOA -> {
                if (running) {
                    aoaSink?.openIfAvailable()
                }
            }
            ACTION_STOP -> {
                stopStreaming()
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun handleStart(intent: Intent) {
        if (running) {
            stopStreaming()
        }

        createNotificationChannel()
        val notification = buildNotification()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIF_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION,
            )
        } else {
            startForeground(NOTIF_ID, notification)
        }

        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
        @Suppress("DEPRECATION")
        val resultData = intent.getParcelableExtra<Intent>(EXTRA_RESULT_DATA)
        configMaxLongSide = intent.getIntExtra(EXTRA_MAX_LONG_SIDE, 0)
        configFps = intent.getIntExtra(EXTRA_FPS, 60)
        configBitrateMbps = intent.getIntExtra(EXTRA_BITRATE_MBPS, 12)
        configPort = intent.getIntExtra(EXTRA_PORT, 8080)
        val prevState = StreamStateHolder.state.value
        hostWidth = prevState.hostWidth
        hostHeight = prevState.hostHeight

        if (resultData == null) {
            StreamStateHolder.setError("No media projection data")
            stopStreaming()
            stopSelf()
            return
        }

        try {
            val projectionManager =
                getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager

            val projection = projectionManager.getMediaProjection(resultCode, resultData)
                ?: run {
                    StreamStateHolder.setError("MediaProjection could not be obtained")
                    stopSelf()
                    return
                }
            mediaProjection = projection
            projection.registerCallback(
                object : MediaProjection.Callback() {
                    override fun onStop() {
                        stopStreaming()
                        stopSelf()
                    }
                },
                mainHandler,
            )

            val requestKeyFrame: () -> Unit = {
                try {
                    codec?.setParameters(
                        Bundle().apply {
                            putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
                        },
                    )
                } catch (_: Exception) {
                    // Encoder may not be ready yet.
                }
            }

            val streamServer = H264StreamServer(
                port = configPort,
                onClientChanged = { connected, addr ->
                    StreamStateHolder.setClient(connected, addr)
                },
                onRequestKeyFrame = requestKeyFrame,
            )
            streamServer.start()
            server = streamServer

            val usbManager = getSystemService(Context.USB_SERVICE) as UsbManager
            val sink = UsbAccessoryStreamSink(
                usbManager = usbManager,
                onConnectionChanged = { connected, label ->
                    StreamStateHolder.update {
                        it.copy(aoaConnected = connected, aoaLabel = label)
                    }
                },
                onRequestKeyFrame = requestKeyFrame,
                onHostResolution = { hw, hh ->
                    if (hw != hostWidth || hh != hostHeight) {
                        hostWidth = hw
                        hostHeight = hh
                        StreamStateHolder.update {
                            it.copy(hostWidth = hw, hostHeight = hh)
                        }
                        mainHandler.post { reconfigureIfNeeded() }
                    }
                },
            )
            aoaSink = sink
            sink.openIfAvailable()

            val detachReceiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, recvIntent: Intent?) {
                    if (recvIntent?.action == UsbManager.ACTION_USB_ACCESSORY_DETACHED) {
                        aoaSink?.stop()
                    }
                }
            }
            val detachFilter = IntentFilter(UsbManager.ACTION_USB_ACCESSORY_DETACHED)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(detachReceiver, detachFilter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(detachReceiver, detachFilter)
            }
            usbDetachReceiver = detachReceiver

            running = true
            val (w, h) = resolveCurrentTargetSize()
            startEncoderPipeline(projection, w, h)
        } catch (e: Exception) {
            StreamStateHolder.setError(e.message ?: "Failed to start streaming")
            stopStreaming()
            stopSelf()
        }
    }

    private fun resolveCurrentTargetSize(): Pair<Int, Int> {
        return computeTargetCaptureSize(
            maxLongSide = configMaxLongSide,
            hostWidth = hostWidth,
            hostHeight = hostHeight,
        )
    }

    private fun startEncoderPipeline(projection: MediaProjection, w: Int, h: Int) {
        synchronized(encoderLock) {
            releaseEncoderOnlyLocked(releaseVirtualDisplay = false)
            width = w
            height = h

            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h)
            format.setInteger(
                MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface,
            )
            format.setInteger(MediaFormat.KEY_BIT_RATE, configBitrateMbps * 1_000_000)
            format.setInteger(MediaFormat.KEY_FRAME_RATE, configFps)
            format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            format.setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 33_333L)
            try {
                format.setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
            } catch (_: Exception) {
                // Ignore.
            }
            try {
                format.setInteger(MediaFormat.KEY_LATENCY, 0)
            } catch (_: Exception) {
                // Ignore.
            }
            try {
                format.setInteger(MediaFormat.KEY_PRIORITY, 0)
            } catch (_: Exception) {
                // Ignore.
            }

            val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val surface = encoder.createInputSurface()
            encoder.start()
            codec = encoder
            inputSurface = surface

            val dpi = resources.displayMetrics.densityDpi
            val existingVd = virtualDisplay
            if (existingVd != null) {
                existingVd.resize(w, h, dpi)
                existingVd.setSurface(surface)
            } else {
                virtualDisplay = projection.createVirtualDisplay(
                    "EtherealLapdock",
                    w,
                    h,
                    dpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    surface,
                    null,
                    null,
                )
            }

            StreamStateHolder.update {
                it.copy(
                    isStreaming = true,
                    width = w,
                    height = h,
                    port = configPort,
                    hostWidth = hostWidth,
                    hostHeight = hostHeight,
                    localAddresses = listLocalIpv4Addresses(),
                    lastError = null,
                )
            }

            startReadLoop(encoder)
        }
    }

    private fun reconfigureIfNeeded() {
        if (!running) return
        val projection = mediaProjection ?: return
        val (newW, newH) = resolveCurrentTargetSize()
        if (newW == width && newH == height) return
        try {
            startEncoderPipeline(projection, newW, newH)
        } catch (e: Exception) {
            StreamStateHolder.setError(e.message ?: "Failed to reconfigure encoder")
        }
    }

    private fun releaseEncoderOnlyLocked(releaseVirtualDisplay: Boolean) {
        val oldThread = readThread
        readThread = null
        try {
            oldThread?.interrupt()
        } catch (_: Exception) {
            // Ignore.
        }
        if (releaseVirtualDisplay) {
            try {
                virtualDisplay?.release()
            } catch (_: Exception) {
                // Ignore.
            }
            virtualDisplay = null
        } else {
            try {
                virtualDisplay?.setSurface(null)
            } catch (_: Exception) {
                // Ignore.
            }
        }
        try {
            inputSurface?.release()
        } catch (_: Exception) {
            // Ignore.
        }
        inputSurface = null
        try {
            codec?.stop()
        } catch (_: Exception) {
            // Ignore.
        }
        try {
            codec?.release()
        } catch (_: Exception) {
            // Ignore.
        }
        codec = null
    }

    private fun startReadLoop(encoder: MediaCodec) {
        val thread = Thread {
            val info = MediaCodec.BufferInfo()
            val buffer = ByteArray(2 * 1024 * 1024)
            while (running && codec === encoder && !Thread.currentThread().isInterrupted) {
                val outIndex = try {
                    encoder.dequeueOutputBuffer(info, 10_000L)
                } catch (_: IllegalStateException) {
                    break
                } catch (_: Exception) {
                    break
                }

                if (outIndex >= 0) {
                    try {
                        val codecBuffer = encoder.getOutputBuffer(outIndex)
                        if (codecBuffer != null && info.size > 0) {
                            codecBuffer.position(info.offset)
                            codecBuffer.limit(info.offset + info.size)
                            val size = minOf(info.size, buffer.size)
                            codecBuffer.get(buffer, 0, size)
                            val data =
                                if (size == buffer.size) buffer.copyOf() else buffer.copyOf(size)
                            val isConfig =
                                (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                            server?.sendFrame(data, isConfig)
                            aoaSink?.sendFrame(data, isConfig)
                        }
                        encoder.releaseOutputBuffer(outIndex, false)
                    } catch (_: Exception) {
                        break
                    }
                }
            }
        }
        thread.isDaemon = true
        thread.name = "H264StreamServer-read"
        readThread = thread
        thread.start()
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "EtherealLapdock",
            NotificationManager.IMPORTANCE_LOW,
        )
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val stopIntent = Intent(this, ScreenCaptureService::class.java).apply {
            action = ACTION_STOP
        }
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val stopPending = PendingIntent.getService(this, NOTIF_STOP_REQUEST, stopIntent, flags)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("EtherealLapdock")
            .setContentText("Screen streaming is active")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(true)
            .addAction(0, "停止", stopPending)
            .build()
    }

    private fun stopStreaming() {
        running = false

        synchronized(encoderLock) {
            releaseEncoderOnlyLocked(releaseVirtualDisplay = true)
        }

        try {
            usbDetachReceiver?.let { unregisterReceiver(it) }
        } catch (_: Exception) {
            // Ignore.
        }
        usbDetachReceiver = null

        try {
            aoaSink?.stop()
        } catch (_: Exception) {
            // Ignore.
        }
        aoaSink = null

        try {
            server?.stop()
        } catch (_: Exception) {
            // Ignore.
        }
        server = null

        try {
            mediaProjection?.stop()
        } catch (_: Exception) {
            // Ignore.
        }
        mediaProjection = null

        try {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.cancel(NOTIF_ID)
        } catch (_: Exception) {
            // Ignore.
        }

        StreamStateHolder.update {
            it.copy(
                isStreaming = false,
                clientConnected = false,
                clientAddress = null,
                aoaConnected = false,
                aoaLabel = null,
                width = 0,
                height = 0,
            )
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        stopStreaming()
    }
}
