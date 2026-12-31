package dev.ethereal.lapdock

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbAccessoryStreamSinkTest {

    @Test
    fun writeChunkedSplitsLargePayloadInto16KbChunks() {
        val chunkSizes = mutableListOf<Int>()
        val combined = ByteArrayOutputStream()
        val recordingOut = object : OutputStream() {
            override fun write(b: Int) {
                chunkSizes.add(1)
                combined.write(b)
            }

            override fun write(b: ByteArray, off: Int, len: Int) {
                chunkSizes.add(len)
                combined.write(b, off, len)
            }
        }

        val payload = ByteArray(40_000) { (it % 251).toByte() }
        writeChunked(recordingOut, payload, maxChunkBytes = MAX_AOA_CHUNK_BYTES)

        assertEquals(listOf(16384, 16384, 7232), chunkSizes)
        assertArrayEquals(payload, combined.toByteArray())
    }

    @Test
    fun sessionPipesFramesAndRespondsToKeyframeCommand() {
        val outLatch = CountDownLatch(1)
        val received = ByteArrayOutputStream()
        val outStream = object : OutputStream() {
            override fun write(b: Int) {
                synchronized(received) { received.write(b) }
            }

            override fun write(b: ByteArray, off: Int, len: Int) {
                synchronized(received) {
                    received.write(b, off, len)
                    if (received.size() >= 12) {
                        outLatch.countDown()
                    }
                }
            }
        }

        val hostToAppOut = PipedOutputStream()
        val appIn = PipedInputStream(hostToAppOut)
        val keyframeCount = AtomicInteger(0)
        val keyframeLatch = CountDownLatch(1)

        val session = AoaBulkStreamSession(
            output = outStream,
            input = appIn,
            onRequestKeyFrame = {
                keyframeCount.incrementAndGet()
                keyframeLatch.countDown()
            },
        )
        session.start()

        val sps = byteArrayOf(0, 0, 0, 1, 0x67, 0x42)
        session.sendFrame(sps, isConfig = true)

        // ホストから 'K' を送信して SPS 再送 + キーフレーム要求が走ることを確認
        hostToAppOut.write(byteArrayOf(CMD_REQUEST_KEYFRAME))
        hostToAppOut.flush()

        assertTrue("keyframe callback timed out", keyframeLatch.await(3, TimeUnit.SECONDS))
        assertTrue("output bytes timed out", outLatch.await(3, TimeUnit.SECONDS))
        assertEquals(1, keyframeCount.get())

        session.close()
        hostToAppOut.close()

        val allBytes = synchronized(received) { received.toByteArray() }
        // 初回 SPS (6B) + 'K' 応答の再送 SPS (6B) = 12B
        assertArrayEquals(sps + sps, allBytes)
    }

    @Test
    fun parseHostResolutionAndComputeTargetSizeMatchesHardware() {
        assertEquals(3840 to 2400, parseHostResolutionCommand("R3840x2400"))
        assertEquals(null, parseHostResolutionCommand("invalid"))

        // 16:10 ホスト (3840x2400): 自動 / 2.5K / 1080p / 720p
        assertEquals(3840 to 2400, computeTargetCaptureSize(0, 3840, 2400))
        assertEquals(2560 to 1600, computeTargetCaptureSize(2560, 3840, 2400))
        assertEquals(1920 to 1200, computeTargetCaptureSize(1920, 3840, 2400))
        assertEquals(1280 to 800, computeTargetCaptureSize(1280, 3840, 2400))

        // 16:9 ホスト (1920x1080): 自動 / 2.5K / 720p
        assertEquals(1920 to 1072, computeTargetCaptureSize(0, 1920, 1080))
        assertEquals(2560 to 1440, computeTargetCaptureSize(2560, 1920, 1080))
        assertEquals(1280 to 720, computeTargetCaptureSize(1280, 1920, 1080))

        // 3:2 ホスト (2880x1920): 自動 / 1080p
        assertEquals(2880 to 1920, computeTargetCaptureSize(0, 2880, 1920))
        assertEquals(1920 to 1280, computeTargetCaptureSize(1920, 2880, 1920))

        // ホスト未通知時のフォールバック (横 1920x1080 -> 16倍数 1920x1072)
        assertEquals(1920 to 1072, computeTargetCaptureSize(0, 0, 0))
        // 万一ホスト値が縦で届いても横固定で出力する
        assertEquals(3840 to 2400, computeTargetCaptureSize(0, 2400, 3840))
    }
}