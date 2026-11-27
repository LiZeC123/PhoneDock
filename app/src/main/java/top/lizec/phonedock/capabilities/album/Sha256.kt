package top.lizec.phonedock.capabilities.album

import java.io.InputStream
import java.security.MessageDigest

/**
 * 与 Android 无关的流式 SHA-256 实现，便于在 JVM 单测里覆盖摘要算法与十六进制格式。
 * 内部会关闭传入的 [input]。
 */
internal object Sha256 {

    private const val BUFFER_BYTES = 64 * 1024
    private const val HEX_DIGITS = "0123456789abcdef"

    fun of(input: InputStream): MediaDigest {
        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        input.use { stream ->
            val buffer = ByteArray(BUFFER_BYTES)
            while (true) {
                val read = stream.read(buffer)
                if (read < 0) break
                if (read == 0) continue
                digest.update(buffer, 0, read)
                size += read
            }
        }
        return MediaDigest(sha256 = digest.digest().toHex(), size = size)
    }

    private fun ByteArray.toHex(): String = buildString(size * 2) {
        for (byte in this@toHex) {
            val value = byte.toInt() and 0xFF
            append(HEX_DIGITS[value ushr 4])
            append(HEX_DIGITS[value and 0x0F])
        }
    }
}
