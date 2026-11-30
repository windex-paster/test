package com.mochyy.modules.deezer

import java.io.File

/**
 * Simple disk cache for decrypted Deezer tracks.
 *
 * Stores decrypted audio in the app's internal cache directory, keyed by track ID.
 * Prevents redundant downloads & re-decryption during a listening session.
 */
object DeezerCache {

    private var cacheDir: File? = null
    private const val MAX_CACHE_MB = 500L
    private const val DIR_NAME = "deezer_audio"

    /**
     * Initialize with the application's cache directory.
     * Called once by [DeezerModule] on startup.
     */
    fun init(appCacheDir: File) {
        cacheDir = File(appCacheDir, DIR_NAME).also { it.mkdirs() }
    }

    /**
     * Write decrypted track bytes to cache. Returns the cache File.
     */
    fun writeTrack(trackId: Long, data: ByteArray, extension: String): File {
        val dir = requireDir()
        val file = File(dir, "${trackId}.$extension")
        file.writeBytes(data)
        trimIfNeeded()
        return file
    }

    /**
     * Check if a track is already cached.
     */
    fun getCached(trackId: Long, extension: String): File? {
        val dir = cacheDir ?: return null
        val file = File(dir, "${trackId}.$extension")
        return if (file.exists() && file.length() > 0) file else null
    }

    /**
     * Clear all cached audio files.
     */
    fun clear() {
        cacheDir?.listFiles()?.forEach { it.delete() }
    }

    /**
     * Evict oldest files when cache exceeds MAX_CACHE_MB.
     */
    private fun trimIfNeeded() {
        val dir = cacheDir ?: return
        val files = dir.listFiles() ?: return
        val totalBytes = files.sumOf { it.length() }
        val maxBytes = MAX_CACHE_MB * 1024 * 1024

        if (totalBytes <= maxBytes) return

        // Sort by last-modified ascending (oldest first) and delete until under limit
        val sorted = files.sortedBy { it.lastModified() }
        var freed = 0L
        val excess = totalBytes - maxBytes

        for (file in sorted) {
            if (freed >= excess) break
            freed += file.length()
            file.delete()
        }
    }

    private fun requireDir(): File =
        cacheDir ?: throw IllegalStateException("DeezerCache not initialized. Call init() first.")
}
