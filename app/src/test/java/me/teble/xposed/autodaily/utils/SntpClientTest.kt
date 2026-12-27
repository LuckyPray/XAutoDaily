package me.teble.xposed.autodaily.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SntpClientTest {

    private fun buildServerReply(
        request: ByteArray,
        t2Ms: Long,
        t3Ms: Long,
        leap: Int = 0,
        mode: Int = 4,
        stratum: Int = 2,
        originateOverride: ByteArray? = null,
    ): ByteArray {
        val resp = ByteArray(SntpClient.NTP_PACKET_SIZE)
        resp[0] = ((leap shl 6) or (4 shl 3) or mode).toByte()
        resp[1] = stratum.toByte()
        val orig = originateOverride ?: request.copyOfRange(40, 48)
        System.arraycopy(orig, 0, resp, 24, 8)
        val t2Req = SntpClient.buildRequest(t2Ms)
        val t3Req = SntpClient.buildRequest(t3Ms)
        System.arraycopy(t2Req, 40, resp, 32, 8)
        System.arraycopy(t3Req, 40, resp, 40, 8)
        return resp
    }

    @Test
    fun `parseResponse computes exact RTT and clock offset across millisecond fractions`() {
        val base = 1_798_300_800_000L
        for (ms in listOf(0L, 1L, 123L, 500L, 801L, 999L)) {
            val t1 = base + ms
            val request = SntpClient.buildRequest(t1)
            val t2 = t1 + 65L
            val t3 = t2 + 1L
            val t4 = t1 + 31L
            val response = buildServerReply(request, t2Ms = t2, t3Ms = t3)

            val sample = SntpClient.parseResponse("ntp.aliyun.com", request, response, t1, t4)
            assertNotNull("Expected valid sample for ms=$ms", sample)
            assertEquals("ntp.aliyun.com", sample!!.server)
            assertEquals(30L, sample.rttMs)
            assertEquals(50L, sample.offsetMs)
            assertEquals(2, sample.stratum)
        }
    }

    @Test
    fun `parseResponse rejects negative offset accurately and rejects invalid packets`() {
        val t1 = 1_798_300_800_500L
        val request = SntpClient.buildRequest(t1)
        val validNeg = buildServerReply(request, t2Ms = t1 - 65L, t3Ms = t1 - 63L)
        val parsed = SntpClient.parseResponse("ntp.tencent.com", request, validNeg, t1, t1 + 42L)!!
        assertEquals(40L, parsed.rttMs)
        assertEquals(-85L, parsed.offsetMs)

        assertNull(SntpClient.parseResponse("s", request, ByteArray(16), t1, t1 + 20L))
        assertNull(SntpClient.parseResponse("s", request, buildServerReply(request, t1, t1, leap = 3), t1, t1 + 20L))
        assertNull(SntpClient.parseResponse("s", request, buildServerReply(request, t1, t1, mode = 3), t1, t1 + 20L))
        assertNull(SntpClient.parseResponse("s", request, buildServerReply(request, t1, t1, stratum = 0), t1, t1 + 20L))
        assertNull(SntpClient.parseResponse("s", request, buildServerReply(request, t1, t1, stratum = 16), t1, t1 + 20L))
        assertNull(
            SntpClient.parseResponse(
                "s",
                request,
                buildServerReply(request, t1, t1, originateOverride = ByteArray(8)),
                t1,
                t1 + 20L,
            )
        )
        assertNull(
            SntpClient.parseResponse(
                "s",
                request,
                buildServerReply(request, t2Ms = t1, t3Ms = t1 + 100L),
                t1,
                t1 + 10L,
            )
        )
        assertNull(
            SntpClient.parseResponse(
                "s",
                request,
                buildServerReply(request, t2Ms = t1, t3Ms = t1),
                t1,
                t1 + SntpClient.MAX_ACCEPTABLE_RTT_MS + 1L,
            )
        )
    }

    @Test
    fun `selectBestSample prefers lowest RTT and filters outlier when three samples exist`() {
        assertNull(SntpClient.selectBestSample(emptyList()))

        val fast = SntpSample("ntp.aliyun.com", offsetMs = -12L, rttMs = 18L, stratum = 2)
        val slow = SntpSample("ntp.tencent.com", offsetMs = -20L, rttMs = 60L, stratum = 2)
        assertEquals(fast, SntpClient.selectBestSample(listOf(slow, fast)))

        val outlier = SntpSample("ntp.bad", offsetMs = -900L, rttMs = 10L, stratum = 2)
        val secondary = SntpSample("ntp.ntsc.ac.cn", offsetMs = -14L, rttMs = 45L, stratum = 1)
        assertEquals(fast, SntpClient.selectBestSample(listOf(outlier, slow, secondary, fast)))

        assertTrue(SntpClient.shouldQuerySecondary(listOf(fast)))
        assertFalse(SntpClient.shouldQuerySecondary(listOf(fast, slow)))
        assertTrue(SntpClient.shouldQuerySecondary(listOf(fast, outlier)))
    }

    @Test
    fun `filterHttpFallbackOffset suppresses small noisy offsets and preserves large skew`() {
        assertEquals(0L, SntpClient.filterHttpFallbackOffset(-800L))
        assertEquals(0L, SntpClient.filterHttpFallbackOffset(1_500L))
        assertEquals(-1_501L, SntpClient.filterHttpFallbackOffset(-1_501L))
        assertEquals(60_000L, SntpClient.filterHttpFallbackOffset(60_000L))
    }
}
