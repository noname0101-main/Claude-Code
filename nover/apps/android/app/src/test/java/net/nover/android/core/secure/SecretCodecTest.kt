package net.nover.android.core.secure

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import java.security.GeneralSecurityException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

class SecretCodecTest {
    private fun newKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    private val key = newKey()
    private val secret = "session-token-value".toByteArray()
    private val aad = "session_token".toByteArray()

    @Test
    fun `seal then open round-trips`() {
        val sealed = SecretCodec.seal(key, secret, aad)
        assertEquals(1, sealed[0].toInt())
        assertEquals(1 + 12 + secret.size + 16, sealed.size)
        assertArrayEquals(secret, SecretCodec.open(key, sealed, aad))
    }

    @Test
    fun `every seal uses a fresh IV`() {
        val a = SecretCodec.seal(key, secret, aad)
        val b = SecretCodec.seal(key, secret, aad)
        assertFalse(a.copyOfRange(1, 13).contentEquals(b.copyOfRange(1, 13)))
    }

    @Test
    fun `tampering is detected`() {
        val sealed = SecretCodec.seal(key, secret, aad)
        sealed[sealed.size - 1] = (sealed[sealed.size - 1].toInt() xor 1).toByte()
        assertThrows(GeneralSecurityException::class.java) { SecretCodec.open(key, sealed, aad) }
    }

    @Test
    fun `a ciphertext moved to another entry does not open`() {
        val sealed = SecretCodec.seal(key, secret, aad)
        assertThrows(GeneralSecurityException::class.java) { SecretCodec.open(key, sealed, "device_private_key".toByteArray()) }
    }

    @Test
    fun `another key does not open it`() {
        val sealed = SecretCodec.seal(key, secret, aad)
        assertThrows(GeneralSecurityException::class.java) { SecretCodec.open(newKey(), sealed, aad) }
    }

    @Test
    fun `unknown format versions and truncated data are rejected`() {
        val sealed = SecretCodec.seal(key, secret, aad)
        val wrongVersion = sealed.copyOf().also { it[0] = 2 }
        assertThrows(SecretFormatException::class.java) { SecretCodec.open(key, wrongVersion, aad) }
        assertThrows(SecretFormatException::class.java) { SecretCodec.open(key, sealed.copyOf(20), aad) }
        assertThrows(SecretFormatException::class.java) { SecretCodec.open(key, ByteArray(0), aad) }
    }
}
