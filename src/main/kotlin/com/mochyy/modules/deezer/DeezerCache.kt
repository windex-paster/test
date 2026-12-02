package com.mochyy.modules.deezer

import java.io.File

/**
 * Disk cache for decrypted Deezer tracks, in the folder Mochy gives this module
 * ([com.mochyy.mochymusic.module.ModuleHost.folder], `files/module_data/deezer` in the app).
 *
 * Keyed by track id and format, so a replay or a seek back doesn't download and decrypt again.
 * Kept under [maxBytes] by dropping the least recently used files.
 */
class DeezerCache(root: File, private val maxBytes: Long = DEFAULT_MAX_BYTES) {

    val dir: File = File(root, DIR_NAME)

    /**
     * Writes decrypted bytes and returns the file. Written to a temp name first and renamed, so a
     * half-written file is never mistaken for a cached track.
     */
    fun writeTrack(trackId: Long, data: ByteArray, extension: String): File {
        dir.mkdirs()
        val file = fileFor(trackId, extension)
        val temp = File(dir, "${file.name}.part")
        temp.writeBytes(data)
        if (!temp.renameTo(file)) {
            file.delete()
            if (!temp.renameTo(file)) {
                temp.delete()
                throw java.io.IOException("Couldn't save ${file.name} in the module folder")
            }
        }
        trimIfNeeded(keep = file)
        return file
    }

    /** the cached file, touched as just used; null when it isn't there */
    fun getCached(trackId: Long, extension: String): File? {
        val file = fileFor(trackId, extension)
        if (!file.isFile || file.length() == 0L) return null
        file.setLastModified(System.currentTimeMillis())
        return file
    }

    /** removes every cached track */
    fun clear() {
        dir.listFiles()?.forEach { it.delete() }
    }

    fun sizeBytes(): Long = dir.listFiles()?.sumOf { it.length() } ?: 0L

    private fun fileFor(trackId: Long, extension: String) = File(dir, "$trackId.$extension")

    /** drops the oldest files (least recently written or used) until under [maxBytes] */
    private fun trimIfNeeded(keep: File) {
        val files = dir.listFiles()?.filter { it.isFile && it != keep } ?: return
        var total = files.sumOf { it.length() } + keep.length()
        if (total <= maxBytes) return
        for (file in files.sortedBy { it.lastModified() }) {
            if (total <= maxBytes) break
            total -= file.length()
            file.delete()
        }
    }

    companion object {
        const val DIR_NAME = "deezer_audio"
        const val DEFAULT_MAX_BYTES = 500L * 1024 * 1024
    }
}
