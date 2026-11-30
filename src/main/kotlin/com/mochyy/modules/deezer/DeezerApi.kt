package com.mochyy.modules.deezer

import com.mochyy.modules.deezer.models.*
import io.ktor.client.*
import io.ktor.client.call.*
import io.ktor.client.engine.okhttp.*
import io.ktor.client.plugins.*
import io.ktor.client.plugins.contentnegotiation.*
import io.ktor.client.plugins.cookies.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/**
 * Deezer private API client.
 *
 * Authenticates using an ARL cookie and talks to:
 *   - gw-light.php   (private metadata API)
 *   - media.deezer.com  (encrypted stream URLs)
 *   - api.deezer.com    (public search)
 */
class DeezerApi private constructor(
    private val client: HttpClient,
    private val apiToken: String,
    val licenseToken: String,
    val userId: Long,
    val userName: String
) {

    companion object {
        private const val GW_URL = "https://www.deezer.com/ajax/gw-light.php"
        private const val MEDIA_URL = "https://media.deezer.com/v1/get_url"
        private const val PUBLIC_API = "https://api.deezer.com"

        private val json = Json {
            ignoreUnknownKeys = true
            isLenient = true
            coerceInputValues = true
        }

        /**
         * Create an authenticated API instance from an ARL token.
         *
         * @throws DeezerAuthException if the ARL is invalid or expired.
         */
        suspend fun login(arl: String): DeezerApi {
            val client = buildClient(arl)

            // Bootstrap — get api_token and license_token
            val resp: GwResponse<UserData> = client.post(GW_URL) {
                parameter("method", "deezer.getUserData")
                parameter("input", "3")
                parameter("api_version", "1.0")
                parameter("api_token", "")
                contentType(ContentType.Application.Json)
                setBody(JsonObject(emptyMap()))
            }.body()

            val user = resp.results.user
            if (user.userId == 0L) {
                client.close()
                throw DeezerAuthException("ARL token is invalid or expired")
            }

            return DeezerApi(
                client = client,
                apiToken = resp.results.checkForm,
                licenseToken = user.options.licenseToken,
                userId = user.userId,
                userName = user.blogName
            )
        }

        private fun buildClient(arl: String): HttpClient = HttpClient(OkHttp) {
            install(ContentNegotiation) {
                json(json)
            }
            install(HttpCookies) {
                default {
                    addCookie(
                        "https://www.deezer.com",
                        Cookie(name = "arl", value = arl, domain = ".deezer.com")
                    )
                }
            }
            install(HttpTimeout) {
                requestTimeoutMillis = 30_000
                connectTimeoutMillis = 10_000
            }
            defaultRequest {
                header(HttpHeaders.UserAgent, "Mozilla/5.0 (Windows NT 10.0; Win64; x64) " +
                        "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
                header(HttpHeaders.AcceptLanguage, "en-US,en;q=0.9")
            }
        }
    }

    // ── Private API (gw-light) ───────────────────────────────────

    private suspend inline fun <reified T> gwCall(
        method: String,
        params: Map<String, Any> = emptyMap()
    ): T {
        val resp: GwResponse<T> = client.post(GW_URL) {
            parameter("method", method)
            parameter("input", "3")
            parameter("api_version", "1.0")
            parameter("api_token", apiToken)
            contentType(ContentType.Application.Json)
            setBody(params)
        }.body()
        return resp.results
    }

    /**
     * Fetch full track metadata from the private API.
     */
    suspend fun getTrackInfo(trackId: Long): DeezerTrackData {
        return gwCall("song.getData", mapOf("SNG_ID" to trackId))
    }

    /**
     * Fetch metadata for multiple tracks at once.
     */
    suspend fun getTracksInfo(trackIds: List<Long>): List<DeezerTrackData> {
        val result: JsonObject = gwCall(
            "song.getListData",
            mapOf("SNG_IDS" to trackIds)
        )
        // Parse "data" array from results
        val dataArray = result["data"]?.let {
            json.decodeFromJsonElement(
                kotlinx.serialization.builtins.ListSerializer(DeezerTrackData.serializer()),
                it
            )
        } ?: emptyList()
        return dataArray
    }

    // ── Media URL Resolution ─────────────────────────────────────

    /**
     * Quality tiers in descending preference order.
     */
    enum class Quality(val apiFormat: String, val extension: String) {
        FLAC("FLAC", "flac"),
        MP3_320("MP3_320", "mp3"),
        MP3_128("MP3_128", "mp3");
    }

    /**
     * Resolve the CDN streaming URL for a track.
     *
     * @param trackToken  The TRACK_TOKEN from [getTrackInfo].
     * @param quality     Requested quality; falls back to lower tiers if unavailable.
     * @return            Pair of (CDN URL, actual quality).
     */
    suspend fun getStreamUrl(
        trackToken: String,
        quality: Quality = Quality.MP3_320
    ): Pair<String, Quality> {
        val formatList = when (quality) {
            Quality.FLAC    -> listOf(Quality.FLAC, Quality.MP3_320, Quality.MP3_128)
            Quality.MP3_320 -> listOf(Quality.MP3_320, Quality.MP3_128)
            Quality.MP3_128 -> listOf(Quality.MP3_128)
        }

        val request = MediaRequest(
            licenseToken = licenseToken,
            media = listOf(
                MediaRequestItem(
                    type = "FULL",
                    formats = formatList.map { MediaFormat(format = it.apiFormat) }
                )
            ),
            trackTokens = listOf(trackToken)
        )

        val response: MediaResponse = client.post(MEDIA_URL) {
            contentType(ContentType.Application.Json)
            setBody(request)
        }.body()

        val mediaData = response.data.firstOrNull()
            ?: throw DeezerStreamException("No media data in response")

        if (mediaData.errors.isNotEmpty()) {
            throw DeezerStreamException(
                "Media error: ${mediaData.errors.first().message} (code ${mediaData.errors.first().code})"
            )
        }

        val source = mediaData.media.firstOrNull()
            ?: throw DeezerStreamException("No media sources available (check subscription tier)")

        val url = source.sources.firstOrNull()?.url
            ?: throw DeezerStreamException("No source URLs in media response")

        val actualQuality = formatList.firstOrNull { it.apiFormat == source.format }
            ?: Quality.MP3_128

        return url to actualQuality
    }

    // ── Encrypted Stream Download ────────────────────────────────

    /**
     * Download the raw (encrypted) audio bytes from the CDN.
     */
    suspend fun downloadEncryptedStream(url: String): ByteArray {
        return client.get(url).body()
    }

    /**
     * Full pipeline: resolve URL → download → decrypt → return raw audio.
     */
    suspend fun getDecryptedAudio(
        trackData: DeezerTrackData,
        quality: Quality = Quality.MP3_320
    ): DecryptedAudio {
        val (url, actualQuality) = getStreamUrl(trackData.trackToken, quality)
        val encrypted = downloadEncryptedStream(url)
        val decrypted = DeezerDecryptor.decryptStream(encrypted, trackData.trackId)
        return DecryptedAudio(
            data = decrypted,
            quality = actualQuality,
            track = trackData
        )
    }

    // ── Public API (search) ──────────────────────────────────────

    /**
     * Search tracks via the public Deezer API.
     */
    suspend fun search(query: String, limit: Int = 25): List<SearchTrack> {
        val response: SearchResponse = client.get("$PUBLIC_API/search") {
            parameter("q", query)
            parameter("limit", limit)
        }.body()
        return response.data
    }

    // ── Cleanup ──────────────────────────────────────────────────

    fun close() {
        client.close()
    }
}

/**
 * Fully decrypted audio payload ready for playback or caching.
 */
data class DecryptedAudio(
    val data: ByteArray,
    val quality: DeezerApi.Quality,
    val track: DeezerTrackData
) {
    val extension: String get() = quality.extension
    val mimeType: String get() = when (quality) {
        DeezerApi.Quality.FLAC -> "audio/flac"
        else -> "audio/mpeg"
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DecryptedAudio) return false
        return data.contentEquals(other.data) && quality == other.quality && track == other.track
    }

    override fun hashCode(): Int {
        var result = data.contentHashCode()
        result = 31 * result + quality.hashCode()
        result = 31 * result + track.hashCode()
        return result
    }
}

// ── Exceptions ───────────────────────────────────────────────────

class DeezerAuthException(message: String) : Exception(message)
class DeezerStreamException(message: String) : Exception(message)
