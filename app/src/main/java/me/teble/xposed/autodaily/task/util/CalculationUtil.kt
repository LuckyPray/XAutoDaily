package me.teble.xposed.autodaily.task.util

import cn.hutool.core.codec.Base64
import cn.hutool.core.util.HexUtil
import cn.hutool.core.util.StrUtil
import me.teble.xposed.autodaily.utils.TimeUtil
import java.security.MessageDigest
import java.util.Locale
import java.util.Random

object CalculationUtil {

    private const val CSRF_TOKEN_END_STR = "tencentQQVIP123443safde&!%^%1282"

    fun getBkn(sKey: String): Int {
        var base = 5381
        for (element in sKey) {
            base += (base shl 5) + element.code
        }
        return base and 2147483647
    }

    /**
     * 计算 musics.fcg 的 zzc 签名：正文 SHA-1、固定位置取值 和 摘要字节 异或后组合。
     */
    fun getQQMusicSign(body: String): String {
        val hash = MessageDigest.getInstance("SHA-1").digest(body.toByteArray(Charsets.UTF_8))
        val hex = HexUtil.encodeHexStr(hash, false)
        val front = intArrayOf(23, 14, 6, 36, 16, 7, 19)
        val back = intArrayOf(16, 1, 32, 12, 19, 27, 8, 5)
        val mask = intArrayOf(89, 39, 179, 150, 218, 82, 58, 252, 177, 52, 186, 123, 120, 64, 242, 133, 143, 161, 121, 179)
        val mixed = ByteArray(hash.size) { (hash[it].toInt() xor mask[it]).toByte() }
        val middle = StrUtil.removeAll(Base64.encode(mixed), '/', '+', '=')
        return ("zzc" + front.map { hex[it] }.joinToString("") + middle + back.map { hex[it] }.joinToString("")).lowercase(Locale.ROOT)
    }

    fun getPsToken(pskey: String): Int {
        var base = 5381
        for (element in pskey) {
            base += (base shl 5) + element.code
        }
        return base and 2147483647
    }

    fun getCSRFToken(sKey: String): String {
        var cnt = 5381
        val stringBuilder = StringBuilder()
        stringBuilder.append(cnt shl 5)
        for (element in sKey) {
            stringBuilder.append((cnt shl 5) + element.code)
            cnt = element.code
        }
        stringBuilder.append(CSRF_TOKEN_END_STR)
        return ConfigUtil.getMd5Hex(stringBuilder.toString()).lowercase(Locale.getDefault())
    }

    fun getMicrosecondTime(): Long {
        return TimeUtil.cnTimeMillis()
    }

    fun getSecondTime(): Int {
        return (TimeUtil.cnTimeMillis() / 1000).toInt()
    }

    fun getRandom(): Double {
        return Random().nextDouble()
    }
}