package com.mochyy.modules.deezer

import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Handles Blowfish CBC decryption of Deezer audio streams.
 *
 * Deezer encrypts full-track streams using Blowfish in CBC mode with a
 * per-track key derived from the track ID. The encryption pattern is striped:
 * every 3rd chunk (2048 bytes) is encrypted, the rest are plaintext.
 */
object DeezerDecryptor {

    private const val CHUNK_SIZE = 2048
    private val BF_SECRET = "g4el58wc0zvf9na1".toByteArray(Charsets.US_ASCII)
    private val BF_IV = IvParameterSpec(byteArrayOf(0, 1, 2, 3, 4, 5, 6, 7))

    /**
     * Derive the 16-byte Blowfish key for a given track.
     *
     * Algorithm:
     *   h = MD5(trackId.toString())     → 32-char hex string
     *   key[i] = h[i] XOR h[i+16] XOR SECRET[i]   for i in 0..15
     */
    fun deriveKey(trackId: Long): ByteArray {
        val md5hex = trackId.toString().md5Hex()
        return ByteArray(16) { i ->
            (md5hex[i].code xor md5hex[i + 16].code xor BF_SECRET[i].toInt()).toByte()
        }
    }

    /**
     * Decrypt a single 2048-byte chunk with Blowfish/CBC/NoPadding.
     */
    fun decryptChunk(data: ByteArray, key: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("Blowfish/CBC/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "Blowfish"), BF_IV)
        return cipher.doFinal(data)
    }

    /**
     * Decrypt an entire encrypted stream in-place using the striped pattern.
     *
     * Pattern: chunk index % 3 == 0 && chunk.size == 2048 → encrypted
     *          otherwise → plaintext
     *
     * @param encrypted  The raw encrypted byte stream from Deezer CDN.
     * @param trackId    Track ID used to derive the Blowfish key.
     * @return           Fully decrypted audio bytes (MP3 or FLAC).
     */
    fun decryptStream(encrypted: ByteArray, trackId: Long): ByteArray {
        val key = deriveKey(trackId)
        val output = ByteArray(encrypted.size)
        var readPos = 0
        var chunkIndex = 0

        while (readPos < encrypted.size) {
            val remaining = encrypted.size - readPos
            val chunkLen = minOf(CHUNK_SIZE, remaining)

            if (chunkIndex % 3 == 0 && chunkLen == CHUNK_SIZE) {
                // Encrypted chunk — decrypt
                val decrypted = decryptChunk(
                    encrypted.copyOfRange(readPos, readPos + CHUNK_SIZE),
                    key
                )
                System.arraycopy(decrypted, 0, output, readPos, CHUNK_SIZE)
            } else {
                // Plaintext chunk — copy directly
                System.arraycopy(encrypted, readPos, output, readPos, chunkLen)
            }

            readPos += chunkLen
            chunkIndex++
        }

        return output
    }

    private fun String.md5Hex(): String {
        val digest = MessageDigest.getInstance("MD5")
        val bytes = digest.digest(this.toByteArray(Charsets.US_ASCII))
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
