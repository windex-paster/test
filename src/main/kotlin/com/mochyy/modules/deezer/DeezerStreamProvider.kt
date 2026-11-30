package com.mochyy.modules.deezer

import com.mochyy.modules.deezer.models.DeezerTrackData
import com.mochyy.modules.deezer.models.SearchTrack
import com.mochyy.mochymusic.providers.MediaTrack
import com.mochyy.mochymusic.providers.StreamInfo
import com.mochyy.mochymusic.providers.StreamProvider

/**
 * Deezer [StreamProvider] implementation for Mochy.
 *
 * Bridges the Deezer private API into Mochy's unified provider interface,
 * enabling Deezer as a first-class audio source alongside InnerTube/JioSaavn/etc.
 *
 * Authentication requires a Deezer ARL cookie token stored in the module's
 * preferences via [DeezerModule].
 */
class DeezerStreamProvider : StreamProvider {

    override val id: String = "deezer"
    override val name: String = "Deezer"

    private var api: DeezerApi? = null

    /**
     * Initialize with an authenticated API instance.
     * Called by [DeezerModule] after successful ARL login.
     */
    internal fun attachApi(deezerApi: DeezerApi) {
        api = deezerApi
    }

    private fun requireApi(): DeezerApi =
        api ?: throw DeezerAuthException("Deezer not authenticated. Set ARL token in settings.")

    // ── StreamProvider interface ─────────────────────────────────

    override suspend fun search(query: String): Result<List<MediaTrack>> = runCatching {
        requireApi().search(query).map { it.toMediaTrack() }
    }

    override suspend fun getSongDetails(songId: String): Result<MediaTrack> = runCatching {
        val trackId = songId.toLongOrNull()
            ?: throw IllegalArgumentException("Invalid Deezer track ID: $songId")
        val info = requireApi().getTrackInfo(trackId)
        info.toMediaTrack()
    }

    override suspend fun getStreamUrl(
        songId: String,
        quality: String?
    ): Result<StreamInfo> = runCatching {
        val api = requireApi()
        val trackId = songId.toLongOrNull()
            ?: throw IllegalArgumentException("Invalid Deezer track ID: $songId")

        val trackData = api.getTrackInfo(trackId)
        val requestedQuality = parseQuality(quality)

        // Get the encrypted stream URL and actual format
        val (cdnUrl, actualQuality) = api.getStreamUrl(trackData.trackToken, requestedQuality)

        // Download & decrypt the full track
        val encrypted = api.downloadEncryptedStream(cdnUrl)
        val decrypted = DeezerDecryptor.decryptStream(encrypted, trackData.trackId)

        // Write to a temp cache file and return its URI
        val cacheFile = DeezerCache.writeTrack(
            trackId = trackData.trackId,
            data = decrypted,
            extension = actualQuality.extension
        )

        val bitrate = when (actualQuality) {
            DeezerApi.Quality.FLAC    -> 1411
            DeezerApi.Quality.MP3_320 -> 320
            DeezerApi.Quality.MP3_128 -> 128
        }

        StreamInfo(
            url = cacheFile.toURI().toString(),
            format = actualQuality.apiFormat,
            bitrate = bitrate,
            contentLength = decrypted.size.toLong()
        )
    }

    // ── Helpers ──────────────────────────────────────────────────

    private fun parseQuality(quality: String?): DeezerApi.Quality = when {
        quality == null                        -> DeezerApi.Quality.MP3_320
        quality.contains("flac", true)         -> DeezerApi.Quality.FLAC
        quality.contains("320", true)          -> DeezerApi.Quality.MP3_320
        quality.contains("128", true)          -> DeezerApi.Quality.MP3_128
        quality.contains("high", true)         -> DeezerApi.Quality.MP3_320
        quality.contains("lossless", true)     -> DeezerApi.Quality.FLAC
        else                                   -> DeezerApi.Quality.MP3_320
    }
}

// ── Extension mappers ────────────────────────────────────────────

internal fun DeezerTrackData.toMediaTrack() = MediaTrack(
    id = sngId,
    title = title,
    artist = artistName,
    duration = durationSeconds.toLong() * 1000,  // ms
    thumbnailUrl = albumArtUrl(500)
)

internal fun SearchTrack.toMediaTrack() = MediaTrack(
    id = id.toString(),
    title = title,
    artist = artist.name,
    duration = duration.toLong() * 1000,  // ms
    thumbnailUrl = album.cover_big
)
