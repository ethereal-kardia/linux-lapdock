package dev.ethereal.lapdock

import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket

class H264StreamServer(
    private val port: Int,
    private val onClientChanged: (connected: Boolean, addr: String?) -> Unit,
    private val onRequestKeyFrame: () -> Unit,
) {
    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var clientSocket: Socket? = null

    @Volatile
    private var running: Boolean = false

    private var acceptThread: Thread? = null

    private val lock = Any()

    @Volatile
    private var codecConfigNal: ByteArray? = null

    fun start() {
        if (running) return
        val socket = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress("0.0.0.0", port))
        }
        serverSocket = socket
        running = true

        val thread = Thread {
            while (running) {
                try {
                    val client = socket.accept()
                    handleClient(client)
                } catch (_: IOException) {
                    // Socket closed or transient accept error; loop continues while running.
                } catch (_: Exception) {
                    // Ignore unexpected errors to keep the server alive.
                }
            }
        }
        thread.isDaemon = true
        thread.name = "H264StreamServer-accept"
        acceptThread = thread
        thread.start()
    }

    private fun handleClient(client: Socket) {
        synchronized(lock) {
            // Replace any existing client with the newest connection.
            closeClientLocked()
            client.tcpNoDelay = true
            clientSocket = client
        }

        val remote = client.remoteSocketAddress as? InetSocketAddress
        val remoteIp = remote?.address?.hostAddress
        onClientChanged(true, remoteIp)

        // Immediately push any cached codec config (SPS/PPS) to the new client.
        val config = codecConfigNal
        if (config != null) {
            sendFrame(config, true)
        }

        // Request a fresh key frame so the client can start decoding.
        onRequestKeyFrame()
    }

    fun sendFrame(data: ByteArray, isConfig: Boolean) {
        if (isConfig) {
            codecConfigNal = data.copyOf()
        }

        val socket = synchronized(lock) { clientSocket } ?: return

        try {
            socket.outputStream.write(data)
            socket.outputStream.flush()
        } catch (_: IOException) {
            // Client disconnected; drop only the client, keep the server running.
            synchronized(lock) {
                if (clientSocket === socket) {
                    closeClientLocked()
                }
            }
            onClientChanged(false, null)
        }
    }

    private fun closeClientLocked() {
        try {
            clientSocket?.close()
        } catch (_: IOException) {
            // Ignore.
        }
        clientSocket = null
    }

    fun stop() {
        running = false
        try {
            serverSocket?.close()
        } catch (_: IOException) {
            // Ignore.
        }
        serverSocket = null

        synchronized(lock) {
            closeClientLocked()
        }

        try {
            acceptThread?.interrupt()
        } catch (_: Exception) {
            // Ignore.
        }
        acceptThread = null
    }
}