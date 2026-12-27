package me.teble.xposed.autodaily.utils

import me.teble.xposed.autodaily.task.util.millisecond
import me.teble.xposed.autodaily.ui.ConfUnit
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Date

object TimeUtil {

    @Volatile
    private var timeDiff: Long = 0

    private val diff: Long
        get() = timeDiff

    private val cnZoneId by lazy { ZoneId.of("+8") }

    private val defaultZoneOffset by lazy { OffsetDateTime.now().offset }

    val offsetTime by lazy {
        (ZonedDateTime.now(cnZoneId).offset.totalSeconds - ZonedDateTime.now(defaultZoneOffset).offset.totalSeconds) * 1000
    }

    fun init() {
        val sntpSample = SntpClient.queryBestSample()
        if (sntpSample != null) {
            timeDiff = sntpSample.offsetMs
            ConfUnit.cnTimeDiff = timeDiff
            LogUtil.i(
                "时间校准完成 [SNTP ${sntpSample.server}] " +
                    "stratum=${sntpSample.stratum} rtt=${sntpSample.rttMs}ms offset=${timeDiff}ms"
            )
            return
        }
        val httpFallback = queryHttpFallbackOffset()
        if (httpFallback != null) {
            val (rawOffset, rttMs) = httpFallback
            timeDiff = SntpClient.filterHttpFallbackOffset(rawOffset)
            ConfUnit.cnTimeDiff = timeDiff
            LogUtil.i(
                "时间校准完成 [HTTP fallback] rawOffset=${rawOffset}ms rtt=${rttMs}ms applied=${timeDiff}ms"
            )
            return
        }
        timeDiff = ConfUnit.cnTimeDiff
        LogUtil.w("时间校准失败，沿用缓存偏移 offset=${timeDiff}ms")
    }

    private fun queryHttpFallbackOffset(): Pair<Long, Long>? {
        return runRetry(2) {
            val uc = URL("http://www.baidu.com").openConnection() as HttpURLConnection
            try {
                uc.requestMethod = "HEAD"
                uc.connectTimeout = 2_000
                uc.readTimeout = 2_000
                val tStartWall = System.currentTimeMillis()
                val tStartMono = System.nanoTime()
                uc.connect()
                val serverDate = uc.date
                val rttMs = ((System.nanoTime() - tStartMono) + 500_000L) / 1_000_000L
                if (serverDate == 0L || rttMs < 0L) null
                else (serverDate + 500L - (tStartWall + rttMs / 2L)) to rttMs
            } finally {
                uc.disconnect()
            }
        }
    }

    private fun getCNTime(): Long {
        val time: LocalDateTime = LocalDateTime.now(cnZoneId)
        return time.millisecond
    }

    private fun getLocalTime(): Long {
        val time: LocalDateTime = LocalDateTime.now()
        return time.toInstant(defaultZoneOffset).toEpochMilli()
    }

    fun cnTimeMillis(): Long {
        return getCNTime() + diff
    }

    fun localTimeMillis(): Long {
        return getLocalTime() + diff
    }

    fun getCNDate(): Date {
        return Date(localTimeMillis() + offsetTime)
    }
}