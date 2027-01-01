package me.teble.xposed.autodaily.buildlogic

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

internal object ZygiskSeal {
    private val ALLOWED_NATIVE_EXTENSIONS = setOf("cpp", "h", "hpp", "S", "inc", "cmake")

    fun sha256Bytes(file: File): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(8192)
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
        }
        return digest.digest()
    }

    fun computeInjectorSha256(zygiskCppDir: File, topCmakeFile: File, ndkVersion: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update("XAD_INJ_INPUTS_V1\nndk=$ndkVersion\n".toByteArray(StandardCharsets.UTF_8))
        val inputs = mutableListOf<Pair<String, File>>()
        zygiskCppDir.walkTopDown()
            .filter { it.isFile && (it.name == "CMakeLists.txt" || it.extension in ALLOWED_NATIVE_EXTENSIONS) }
            .forEach { file ->
                inputs.add("src/zygisk/cpp/${file.relativeTo(zygiskCppDir).invariantSeparatorsPath}" to file)
            }
        check(topCmakeFile.isFile) { "Missing ${topCmakeFile.absolutePath}" }
        inputs.add("src/main/cpp/CMakeLists.txt" to topCmakeFile)
        inputs.sortBy { it.first }
        check(inputs.size > 1) { "No Zygisk native inputs found under ${zygiskCppDir.absolutePath}" }
        inputs.forEach { (relPath, file) ->
            val normalized = file.readText(StandardCharsets.UTF_8).replace("\r\n", "\n").toByteArray(StandardCharsets.UTF_8)
            digest.update("$relPath\n${normalized.size}\n".toByteArray(StandardCharsets.UTF_8))
            digest.update(normalized)
            digest.update('\n'.code.toByte())
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun sealZygiskInjector(soFile: File, apkFile: File, injectorHex: String): String {
        require(injectorHex.length == 64 && injectorHex.all { it in '0'..'9' || it in 'a'..'f' }) {
            "Invalid injector SHA-256 hex: $injectorHex"
        }
        val bytes = soFile.readBytes()
        val slotMagic = "XAD_SEAL_SLOT_V1".toByteArray(StandardCharsets.US_ASCII)
        val boundMagic = "XAD_SEAL_BOUNDV1".toByteArray(StandardCharsets.US_ASCII)
        require(slotMagic.size == 16 && boundMagic.size == 16)

        val offset = findUniqueBytes(bytes, slotMagic)
        check(offset % 8 == 0) { "Seal slot is not 8-byte aligned: offset=$offset" }
        check(offset + 64 <= bytes.size) { "Truncated seal slot at offset=$offset" }

        val buf = ByteBuffer.wrap(bytes, offset, 64).slice().order(ByteOrder.LITTLE_ENDIAN)
        buf.position(16)
        check(buf.getInt() == 1) { "Unexpected PayloadSeal version" }
        check(buf.getInt() == 0) { "PayloadSeal flags already set" }
        check(buf.getLong() == 0L) { "PayloadSeal apk_size already set" }
        val emptyHash = ByteArray(32)
        buf.get(emptyHash)
        check(emptyHash.all { it.toInt() == 0 }) { "PayloadSeal apk_sha256 already populated" }

        val apkSize = apkFile.length()
        check(apkSize > 0L) { "Empty Zygisk payload APK: ${apkFile.absolutePath}" }
        val apkDigest = sha256Bytes(apkFile)
        check(apkDigest.size == 32)

        buf.position(0)
        buf.put(boundMagic)
        buf.putInt(1)
        buf.putInt(1)
        buf.putLong(apkSize)
        buf.put(apkDigest)

        val injSlotMagic = ("XAD_INJ_SLOT_V1=" + "0".repeat(64)).toByteArray(StandardCharsets.US_ASCII)
        val injBoundBytes = ("XAD_INJ_BOUNDV1=$injectorHex").toByteArray(StandardCharsets.US_ASCII)
        require(injSlotMagic.size == 80 && injBoundBytes.size == 80)
        val injOffset = findUniqueBytes(bytes, injSlotMagic)
        check(injOffset % 8 == 0) { "InjectorSeal slot is not 8-byte aligned: offset=$injOffset" }
        check(injOffset + 80 <= bytes.size) { "Truncated InjectorSeal slot at offset=$injOffset" }
        System.arraycopy(injBoundBytes, 0, bytes, injOffset, injBoundBytes.size)

        soFile.writeBytes(bytes)
        return apkDigest.joinToString("") { "%02x".format(it) }
    }

    private fun findUniqueBytes(haystack: ByteArray, needle: ByteArray): Int {
        var found = -1
        val limit = haystack.size - needle.size
        var i = 0
        while (i <= limit) {
            var match = true
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) {
                    match = false
                    break
                }
            }
            if (match) {
                check(found < 0) { "Seal slot marker appears multiple times in injector ELF" }
                found = i
            }
            i++
        }
        check(found >= 0) { "Seal slot marker not found in injector ELF" }
        return found
    }
}
