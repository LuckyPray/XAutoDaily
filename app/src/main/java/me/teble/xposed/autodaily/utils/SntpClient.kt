package me.teble.xposed.autodaily.utils

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs

internal data class SntpSample(
    val server: String,
    val offsetMs: Long,
    val rttMs: Long,
    val stratum: Int,
)

internal object SntpClient {
    internal const val NTP_PORT = 123
    internal const val NTP_PACKET_SIZE = 48
    internal const val SNTP_TIMEOUT_MS = 1_500
    internal const val MAX_ACCEPTABLE_RTT_MS = 2_000L
    internal const val PRIMARY_DIVERGENCE_THRESHOLD_MS = 100L
    internal const val HTTP_FALLBACK_APPLY_THRESHOLD_MS = 1_500L

    private const val PRIMARY_WAIT_TIMEOUT_MS = 2_000L
    private const val NTP_VERSION = 4
    private const val NTP_MODE_CLIENT = 3
    private const val NTP_MODE_SERVER = 4
    private const val NTP_MODE_BROADCAST = 5
    private const val NTP_LEAP_UNSYNC = 3
    private const val OFFSET_1900_TO_1970 = 2_208_988_800L
    private const val FRACTION_SCALE = 0x100000000L

    // 阿里云与腾讯云公共 NTP 为全国低延迟冗余主源；国家授时中心作为分歧或缺失时的权威备源。
    val PRIMARY_SERVERS = listOf("ntp.aliyun.com", "ntp.tencent.com")
    const val SECONDARY_SERVER = "ntp.ntsc.ac.cn"

    internal fun buildRequest(requestTimeMs: Long): ByteArray {
        val buffer = ByteArray(NTP_PACKET_SIZE)
        buffer[0] = ((NTP_VERSION shl 3) or NTP_MODE_CLIENT).toByte()
        writeTimestamp(buffer, 40, requestTimeMs)
        return buffer
    }

    internal fun parseResponse(
        server: String,
        request: ByteArray,
        response: ByteArray,
        t1WallMs: Long,
        t4WallMs: Long,
    ): SntpSample? {
        if (request.size < NTP_PACKET_SIZE || response.size < NTP_PACKET_SIZE) return null
        val first = response[0].toInt() and 0xFF
        val leap = (first ushr 6) and 0x03
        val mode = first and 0x07
        val stratum = response[1].toInt() and 0xFF
        if (leap == NTP_LEAP_UNSYNC) return null
        if (mode != NTP_MODE_SERVER && mode != NTP_MODE_BROADCAST) return null
        if (stratum !in 1..15) return null
        for (i in 0 until 8) {
            if (response[24 + i] != request[40 + i]) return null
        }
        val t2 = readTimestamp(response, 32) ?: return null
        val t3 = readTimestamp(response, 40) ?: return null
        val rtt = (t4WallMs - t1WallMs) - (t3 - t2)
        if (rtt < 0L || rtt > MAX_ACCEPTABLE_RTT_MS) return null
        val offset = ((t2 - t1WallMs) + (t3 - t4WallMs)) / 2L
        return SntpSample(server = server, offsetMs = offset, rttMs = rtt, stratum = stratum)
    }

    internal fun selectBestSample(samples: List<SntpSample>): SntpSample? {
        if (samples.isEmpty()) return null
        if (samples.size <= 2) return samples.minByOrNull { it.rttMs }
        val sortedOffsets = samples.map { it.offsetMs }.sorted()
        val median = sortedOffsets[sortedOffsets.size / 2]
        val minRtt = samples.minOf { it.rttMs }
        val tolerance = maxOf(PRIMARY_DIVERGENCE_THRESHOLD_MS, minRtt)
        val inliers = samples.filter { abs(it.offsetMs - median) <= tolerance }
        return (if (inliers.isNotEmpty()) inliers else samples).minByOrNull { it.rttMs }
    }

    internal fun shouldQuerySecondary(primarySamples: List<SntpSample>): Boolean {
        if (primarySamples.size < 2) return true
        return abs(primarySamples[0].offsetMs - primarySamples[1].offsetMs) > PRIMARY_DIVERGENCE_THRESHOLD_MS
    }

    internal fun filterHttpFallbackOffset(offsetMs: Long): Long =
        if (abs(offsetMs) > HTTP_FALLBACK_APPLY_THRESHOLD_MS) offsetMs else 0L

    fun queryBestSample(
        primaryServers: List<String> = PRIMARY_SERVERS,
        secondaryServer: String = SECONDARY_SERVER,
    ): SntpSample? {
        val samples = queryParallel(primaryServers)
        if (shouldQuerySecondary(samples)) {
            querySingle(secondaryServer)?.let { samples.add(it) }
        }
        return selectBestSample(samples)
    }

    private fun queryParallel(servers: List<String>): MutableList<SntpSample> {
        val results = CopyOnWriteArrayList<SntpSample>()
        if (servers.isEmpty()) return results
        val latch = CountDownLatch(servers.size)
        val executor = Executors.newFixedThreadPool(servers.size) { runnable ->
            Thread(runnable, "xa-sntp-probe").apply { isDaemon = true }
        }
        try {
            servers.forEach { host ->
                executor.execute {
                    try {
                        querySingle(host)?.let { results.add(it) }
                    } finally {
                        latch.countDown()
                    }
                }
            }
            latch.await(PRIMARY_WAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        } finally {
            executor.shutdownNow()
        }
        return ArrayList(results)
    }

    private fun querySingle(host: String): SntpSample? = runCatching {
        val address = InetAddress.getByName(host)
        DatagramSocket().use { socket ->
            socket.soTimeout = SNTP_TIMEOUT_MS
            val t1WallMs = System.currentTimeMillis()
            val request = buildRequest(t1WallMs)
            val requestPacket = DatagramPacket(request, request.size, address, NTP_PORT)
            val response = ByteArray(NTP_PACKET_SIZE)
            val responsePacket = DatagramPacket(response, response.size)
            val t1MonoNanos = System.nanoTime()
            socket.send(requestPacket)
            socket.receive(responsePacket)
            val elapsedMs = ((System.nanoTime() - t1MonoNanos) + 500_000L) / 1_000_000L
            if (elapsedMs < 0L) return@runCatching null
            parseResponse(
                server = host,
                request = request,
                response = responsePacket.data.copyOf(responsePacket.length),
                t1WallMs = t1WallMs,
                t4WallMs = t1WallMs + elapsedMs,
            )
        }
    }.getOrNull()

    private fun writeTimestamp(buffer: ByteArray, offset: Int, timeMs: Long) {
        val seconds = (timeMs / 1_000L) + OFFSET_1900_TO_1970
        val ms = timeMs % 1_000L
        val fraction = (ms * FRACTION_SCALE) / 1_000L
        writeUnsignedInt32(buffer, offset, seconds)
        writeUnsignedInt32(buffer, offset + 4, fraction)
    }

    private fun readTimestamp(buffer: ByteArray, offset: Int): Long? {
        val seconds = readUnsignedInt32(buffer, offset)
        val fraction = readUnsignedInt32(buffer, offset + 4)
        if (seconds == 0L && fraction == 0L) return null
        if (seconds < OFFSET_1900_TO_1970) return null
        val ms = ((fraction * 1_000L) + 0x80000000L) ushr 32
        return (seconds - OFFSET_1900_TO_1970) * 1_000L + ms
    }

    private fun writeUnsignedInt32(buffer: ByteArray, offset: Int, value: Long) {
        buffer[offset] = ((value ushr 24) and 0xFFL).toByte()
        buffer[offset + 1] = ((value ushr 16) and 0xFFL).toByte()
        buffer[offset + 2] = ((value ushr 8) and 0xFFL).toByte()
        buffer[offset + 3] = (value and 0xFFL).toByte()
    }

    private fun readUnsignedInt32(buffer: ByteArray, offset: Int): Long =
        ((buffer[offset].toLong() and 0xFFL) shl 24) or
            ((buffer[offset + 1].toLong() and 0xFFL) shl 16) or
            ((buffer[offset + 2].toLong() and 0xFFL) shl 8) or
            (buffer[offset + 3].toLong() and 0xFFL)
}
