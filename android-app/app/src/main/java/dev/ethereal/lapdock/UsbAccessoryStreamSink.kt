package dev.ethereal.lapdock

import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbManager
import android.os.ParcelFileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean

const val AOA_TARGET_MANUFACTURER = "Ethereal"
const val AOA_TARGET_MODEL = "EtherealLapdock"
const val MAX_AOA_CHUNK_BYTES = 16384
const val CMD_REQUEST_KEYFRAME: Byte = 'K'.code.toByte()

private val HOST_RES_REGEX = Regex("""R(\d{3,5})[xX](\d{3,5})""")

/**
 * ホストから AOA Bulk OUT で届く解像度通知 ("R3840x2400") をパースする。
 */
fun parseHostResolutionCommand(text: String): Pair<Int, Int>? {
    val match = HOST_RES_REGEX.find(text) ?: return null
    val w = match.groupValues[1].toIntOrNull() ?: return null
    val h = match.groupValues[2].toIntOrNull() ?: return null
    if (w < 320 || h < 240) return null
    return w to h
}

internal data class OutboundFrame(
    val data: ByteArray,
    val isConfig: Boolean,
)

/**
 * 16KB チャンク分割して OutputStream へ書き込むヘルパー。
 */
fun writeChunked(output: OutputStream, data: ByteArray, maxChunkBytes: Int = MAX_AOA_CHUNK_BYTES) {
    require(maxChunkBytes > 0) { "maxChunkBytes must be > 0" }
    var offset = 0
    while (offset < data.size) {
        val len = minOf(maxChunkBytes, data.size - offset)
        output.write(data, offset, len)
        offset += len
    }
    output.flush()
}

/**
 * 純粋な InputStream / OutputStream 上で AOA Bulk H.264 送信と
 * キーフレーム要求 ('K') 受信を行うスレッドセーフセッション。
 */
class AoaBulkStreamSession(
    private val output: OutputStream,
    private val input: InputStream?,
    private val onRequestKeyFrame: () -> Unit,
    private val onHostResolution: (width: Int, height: Int) -> Unit = { _, _ -> },
    private val onClosed: (Throwable?) -> Unit = {},
    private val maxChunkBytes: Int = MAX_AOA_CHUNK_BYTES,
    maxQueueFrames: Int = 30,
) {
    private val queue = ArrayBlockingQueue<OutboundFrame>(maxQueueFrames.coerceAtLeast(2))
    private val closed = AtomicBoolean(false)

    @Volatile
    private var running = false

    @Volatile
    private var codecConfigNal: ByteArray? = null

    private var writeThread: Thread? = null
    private var readThread: Thread? = null

    val isOpen: Boolean
        get() = running && !closed.get()

    fun start() {
        if (closed.get() || running) return
        running = true

        val writer = Thread {
            try {
                while (running && !closed.get()) {
                    val frame = queue.take()
                    writeChunked(output, frame.data, maxChunkBytes)
                }
            } catch (_: InterruptedException) {
                // Normal shutdown.
            } catch (e: IOException) {
                close(e)
            } catch (e: Exception) {
                close(e)
            }
        }
        writer.isDaemon = true
        writer.name = "AoaBulk-write"
        writeThread = writer
        writer.start()

        if (input != null) {
            val reader = Thread {
                val buf = ByteArray(256)
                val lineBuf = StringBuilder()
                try {
                    while (running && !closed.get()) {
                        val n = input.read(buf)
                        if (n < 0) break
                        var requested = false
                        for (i in 0 until n) {
                            val b = buf[i]
                            if (b == CMD_REQUEST_KEYFRAME) {
                                requested = true
                            } else if (b == '\n'.code.toByte() || b == '\r'.code.toByte()) {
                                val parsed = parseHostResolutionCommand(lineBuf.toString())
                                lineBuf.setLength(0)
                                if (parsed != null) {
                                    onHostResolution(parsed.first, parsed.second)
                                }
                            } else if (lineBuf.length < 32) {
                                lineBuf.append(b.toInt().toChar())
                            }
                        }
                        if (requested) {
                            codecConfigNal?.let { cfg -> sendFrame(cfg, true) }
                            onRequestKeyFrame()
                        }
                    }
                } catch (_: InterruptedException) {
                    // Normal shutdown.
                } catch (_: IOException) {
                    // Host closed or cable unplugged.
                } catch (_: Exception) {
                    // Ignore unexpected errors on shutdown.
                }
            }
            reader.isDaemon = true
            reader.name = "AoaBulk-read"
            readThread = reader
            reader.start()
        }
    }

    fun sendFrame(data: ByteArray, isConfig: Boolean) {
        if (isConfig) {
            codecConfigNal = data.copyOf()
        }
        if (closed.get()) return
        val frame = OutboundFrame(data.copyOf(), isConfig)
        if (!queue.offer(frame)) {
            // Drop oldest frame to prevent blocking the MediaCodec encoder thread.
            queue.poll()
            queue.offer(frame)
        }
    }

    fun close(error: Throwable? = null) {
        if (!closed.compareAndSet(false, true)) return
        running = false
        try {
            writeThread?.interrupt()
        } catch (_: Exception) {
            // Ignore.
        }
        try {
            readThread?.interrupt()
        } catch (_: Exception) {
            // Ignore.
        }
        try {
            output.close()
        } catch (_: Exception) {
            // Ignore.
        }
        try {
            input?.close()
        } catch (_: Exception) {
            // Ignore.
        }
        onClosed(error)
    }
}

fun isLapdockAccessory(accessory: UsbAccessory?): Boolean {
    if (accessory == null) return false
    return accessory.manufacturer == AOA_TARGET_MANUFACTURER &&
        accessory.model == AOA_TARGET_MODEL
}

fun findLapdockAccessory(usbManager: UsbManager): UsbAccessory? {
    return try {
        usbManager.accessoryList?.firstOrNull { isLapdockAccessory(it) }
    } catch (_: Exception) {
        null
    }
}

/**
 * Android UsbManager 経由で UsbAccessory をオープンし、AoaBulkStreamSession を管理するシンク。
 */
class UsbAccessoryStreamSink(
    private val usbManager: UsbManager,
    private val onConnectionChanged: (connected: Boolean, label: String?) -> Unit,
    private val onRequestKeyFrame: () -> Unit,
    private val onHostResolution: (width: Int, height: Int) -> Unit = { _, _ -> },
) {
    private val lock = Any()

    @Volatile
    private var pfd: ParcelFileDescriptor? = null

    @Volatile
    private var session: AoaBulkStreamSession? = null

    @Volatile
    private var codecConfigNal: ByteArray? = null

    val isConnected: Boolean
        get() = session?.isOpen == true

    /**
     * 許可済みの EtherealLapdock アクセサリーがあればオープンして送信開始する。
     */
    fun openIfAvailable(): Boolean {
        synchronized(lock) {
            if (session?.isOpen == true) return true
            val accessory = findLapdockAccessory(usbManager) ?: return false
            if (!usbManager.hasPermission(accessory)) return false
            val descriptor = try {
                usbManager.openAccessory(accessory)
            } catch (_: Exception) {
                null
            } ?: return false

            val fd = descriptor.fileDescriptor
            val outStream = FileOutputStream(fd)
            val inStream = FileInputStream(fd)
            val newSession = AoaBulkStreamSession(
                output = outStream,
                input = inStream,
                onRequestKeyFrame = onRequestKeyFrame,
                onHostResolution = onHostResolution,
                onClosed = {
                    synchronized(lock) {
                        if (pfd === descriptor) {
                            closeDescriptorLocked()
                            session = null
                        }
                    }
                    onConnectionChanged(false, null)
                },
            )
            pfd = descriptor
            session = newSession
            newSession.start()

            codecConfigNal?.let { cfg -> newSession.sendFrame(cfg, true) }
            onConnectionChanged(true, "${accessory.manufacturer} ${accessory.model}")
            onRequestKeyFrame()
            return true
        }
    }

    fun sendFrame(data: ByteArray, isConfig: Boolean) {
        if (isConfig) {
            codecConfigNal = data.copyOf()
        }
        session?.sendFrame(data, isConfig)
    }

    fun stop() {
        val currentSession: AoaBulkStreamSession?
        synchronized(lock) {
            currentSession = session
            session = null
            closeDescriptorLocked()
        }
        currentSession?.close(null)
    }

    private fun closeDescriptorLocked() {
        try {
            pfd?.close()
        } catch (_: Exception) {
            // Ignore.
        }
        pfd = null
    }
}