package top.lizec.phonedock.capabilities.album

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayInputStream

/** 纯 JVM 覆盖：摘要算法、十六进制格式、跨缓冲区读取与字节计数。 */
class Sha256Test {

    @Test
    fun `digest matches known sha256 for short input`() {
        val digest = Sha256.of(ByteArrayInputStream("abc".toByteArray()))

        assertEquals(SHA256_ABC, digest.sha256)
        assertEquals(3, digest.size)
    }

    @Test
    fun `digest of empty input matches known sha256`() {
        val digest = Sha256.of(ByteArrayInputStream(ByteArray(0)))

        assertEquals(SHA256_EMPTY, digest.sha256)
        assertEquals(0, digest.size)
    }

    @Test
    fun `digest streams across buffer boundaries`() {
        val bytes = ByteArray(100_000) { 'a'.code.toByte() }

        val digest = Sha256.of(ByteArrayInputStream(bytes))

        assertEquals(SHA256_100K_A, digest.sha256)
        assertEquals(100_000, digest.size)
    }

    private companion object {
        const val SHA256_EMPTY = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
        const val SHA256_ABC = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        const val SHA256_100K_A = "6d1cf22d7cc09b085dfc25ee1a1f3ae0265804c607bc2074ad253bcc82fd81ee"
    }
}
