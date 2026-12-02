package com.mochyy.modules.deezer

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.security.MessageDigest

class DeezerDecryptorTest {

    @Test
    fun `key is md5 halves xored with the secret`() {
        // computed here from the documented recipe, independently of deriveKey's loop
        val id = 3135556L
        val hex = MessageDigest.getInstance("MD5").digest(id.toString().toByteArray()).joinToString("") { "%02x".format(it) }
        val secret = "g4el58wc0zvf9na1"
        val expected = ByteArray(16) { (hex[it].code xor hex[it + 16].code xor secret[it].code).toByte() }
        assertArrayEquals(expected, DeezerDecryptor.deriveKey(id))
    }

    @Test
    fun `undoes the stripe pattern and leaves plain chunks and the tail alone`() {
        val plain = FakeDeezer.fakeMp3(2048 * 9 + 777)
        val key = DeezerDecryptor.deriveKey(42)
        val encrypted = FakeDeezer.stripeEncrypt(plain, key)
        // chunk 0, 3, 6 changed; 1, 2, 4, 5, 7, 8 and the tail untouched
        assertFalse(plain.copyOfRange(0, 2048).contentEquals(encrypted.copyOfRange(0, 2048)))
        assertArrayEquals(plain.copyOfRange(2048, 6144), encrypted.copyOfRange(2048, 6144))
        assertArrayEquals(plain.copyOfRange(2048 * 9, plain.size), encrypted.copyOfRange(2048 * 9, plain.size))
        assertArrayEquals(plain, DeezerDecryptor.decryptStream(encrypted, 42))
    }

    @Test
    fun `a file shorter than one chunk is passed through`() {
        val plain = FakeDeezer.fakeMp3(1000)
        assertArrayEquals(plain, DeezerDecryptor.decryptStream(plain, 1))
        assertEquals(0, DeezerDecryptor.decryptStream(ByteArray(0), 1).size)
    }
}
