package com.kaitaz.app

import com.kaitaz.app.data.secure.CryptoUtil
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Random
import javax.crypto.spec.SecretKeySpec

class CryptoTest {
    private fun enc(b: ByteArray, p: String) = ByteArrayOutputStream().also { CryptoUtil.encryptStream(ByteArrayInputStream(b), it, p) }.toByteArray()
    private fun dec(b: ByteArray, p: String) = ByteArrayOutputStream().also { CryptoUtil.decryptStream(ByteArrayInputStream(b, 4, b.size - 4), it, p) }.toByteArray()

    @Test fun bolakBalikSemuaUkuran() {
        for (n in listOf(0, 1, 1000, (1 shl 20) - 1, 1 shl 20, (1 shl 20) + 1, 3 * (1 shl 20))) {
            val b = ByteArray(n).also { Random(n.toLong()).nextBytes(it) }
            assertArrayEquals("ukuran $n", b, dec(enc(b, "rahasia"), "rahasia"))
        }
    }
    @Test fun sandiSalahDanTerpotongKetahuan() {
        val e = enc(ByteArray(2 * (1 shl 20) + 5), "a")
        assertThrows(Exception::class.java) { dec(e, "b") }
        assertThrows(Exception::class.java) { dec(e.copyOf(e.size - 21), "a") }                 // potongan terakhir hilang
        assertThrows(Exception::class.java) { dec(e.copyOf(32 + (1 shl 20) + 16), "a") }        // berhenti tepat di batas potongan
    }
    @Test fun kunciLangsung() {
        val k = SecretKeySpec(ByteArray(32) { it.toByte() }, "AES")
        assertEquals("halo", String(CryptoUtil.openWithKey(CryptoUtil.sealWithKey("halo".toByteArray(), k), k)))
    }
}
