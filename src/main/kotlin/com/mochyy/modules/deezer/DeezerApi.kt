package com.mochyy.modules.deezer

import com.mochyy.mochymusic.module.HttpRequest
import com.mochyy.mochymusic.module.HttpResponse
import com.mochyy.mochymusic.module.ModuleHost
import com.mochyy.modules.deezer.models.DeezerTrackData
import com.mochyy.modules.deezer.models.MediaFormat
import com.mochyy.modules.deezer.models.MediaRequest
import com.mochyy.modules.deezer.models.MediaRequestItem
import com.mochyy.modules.deezer.models.MediaResponse
import com.mochyy.modules.deezer.models.SearchResponse
import com.mochyy.modules.deezer.models.SearchTrack
import com.mochyy.modules.deezer.models.UserData
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import java.net.URLEncoder

/**
 * Deezer's private API, spoken through Mochy's own HTTP client ([ModuleHost.http]).
 *
 * Authenticates with the ARL cookie a signed-in deezer.com keeps, and talks to:
 *   - www.deezer.com/ajax/gw-light.php  (private metadata API: user, track tokens)
 *   - media.deezer.com/v1/get_url       (the licence's stream URL, encrypted file)
 *   - api.deezer.com                     (public search and ISRC lookup)
 *
 * [ModuleHost.http] is blocking and caps one response at 10 MB in Mochy's ModuleUrlGuard, so the
 * file is fetched in ranged pieces below that cap ([downloadEncryptedStream]).
 */
class DeezerApi(
    private val host: ModuleHost,
    private val arl: String,
    /** size of one ranged download; below Mochy's 10 MB response cap */
    private val pieceBytes: Int = PIECE_BYTES,
) {

    /** what [login] learned about the account */
    class Session(
        val apiToken: String,
        val licenseToken: String,
        val userId: Long,
        val userName: String,
        val plan: String,
        val canStream: Boolean,
        val canHq: Boolean,
        val canLossless: Boolean,
    )

    /**
     * Quality tiers, best first. [apiFormat] is the name media.deezer.com takes and answers with.
     */
    enum class Quality(val apiFormat: String, val extension: String, val codec: String, val label: String) {
        FLAC("FLAC", "flac", "FLAC", "FLAC"),
        MP3_320("MP3_320", "mp3", "MP3", "MP3 320"),
        MP3_128("MP3_128", "mp3", "MP3", "MP3 128");

        val mimeType: String get() = if (this == FLAC) "audio/flac" else "audio/mpeg"

        companion object {
            fun fromApi(format: String): Quality? = entries.firstOrNull { it.apiFormat == format }
        }
    }

    private var session: Session? = null

    /** sid cookie: the CSRF token (checkForm) only works under the sid it was minted with */
    private var sid: String? = null

    val current: Session? get() = session

    // ── Session ──────────────────────────────────────────────────

    /**
     * Opens (or reuses) the session for this ARL.
     *
     * @throws DeezerAuthException when the ARL is blank, refused, or Deezer answers as a guest.
     */
    fun login(): Session {
        session?.let { return it }
        if (arl.isBlank()) throw DeezerAuthException("No ARL set")
        sid = null
        val results = gw("deezer.getUserData", JsonObject(emptyMap()), token = "null")
        val user = json.decodeFromJsonElement<UserData>(objectOf(results, "deezer.getUserData"))
        user.sessionId.takeIf { it.isNotBlank() }?.let { sid = it }
        // Deezer answers a rejected ARL with its anonymous user (USER_ID 0) and a usable token
        if (user.user.userId == 0L) {
            throw DeezerAuthException(
                "Deezer treats this session as a guest (user 0" +
                    (user.offerName.takeIf { it.isNotBlank() }?.let { ", $it" } ?: "") +
                    "): the ARL is invalid or expired"
            )
        }
        if (user.checkForm.isBlank()) throw DeezerAuthException("Deezer gave no API token for this ARL")
        val options = user.user.options
        return Session(
            apiToken = user.checkForm,
            licenseToken = options.licenseToken,
            userId = user.user.userId,
            userName = user.user.blogName,
            plan = user.offerName.removePrefix("Deezer ").ifBlank { "Deezer" },
            canStream = options.canStream,
            canHq = options.canHq,
            canLossless = options.canLossless,
        ).also { session = it }
    }

    /** forgets the session; the next call signs in again */
    fun reset() {
        session = null
        sid = null
    }

    // ── Private API (gw-light) ───────────────────────────────────

    /**
     * One gw-light call. Returns its "results"; a non-empty "error" throws [DeezerApiException]
     * with Deezer's own words. A CSRF refusal (token minted for another session) re-signs once.
     */
    internal fun gw(method: String, body: JsonElement, token: String? = null, retried: Boolean = false): JsonElement {
        val apiToken = token ?: login().apiToken
        val url = "$GW_URL?api_version=1.0&api_token=${enc(apiToken)}&input=3&method=${enc(method)}"
        val response = host.http(
            HttpRequest(
                url = url,
                method = "POST",
                headers = webHeaders + mapOf("Cookie" to cookieHeader()),
                body = body.toString().toByteArray(),
                contentType = "application/json",
            )
        )
        if (!response.ok) throw DeezerApiException("$method: HTTP ${response.code}")
        rememberSid(response)
        val root = runCatching { json.parseToJsonElement(response.text) as? JsonObject }.getOrNull()
            ?: throw DeezerApiException("$method: Deezer's answer wasn't JSON")
        val error = errorText(root["error"])
        if (error != null) {
            if (!retried && token == null && error.contains("CSRF", ignoreCase = true)) {
                reset()
                return gw(method, body, null, retried = true)
            }
            throw DeezerApiException("$method: $error")
        }
        return root["results"] ?: throw DeezerApiException("$method: no results")
    }

    /**
     * Full track metadata from the private API (TRACK_TOKEN, sizes per format, FALLBACK).
     */
    fun getTrackInfo(trackId: Long): DeezerTrackData {
        val results = gw("song.getData", JsonObject(mapOf("SNG_ID" to JsonPrimitive(trackId.toString()))))
        val track = json.decodeFromJsonElement<DeezerTrackData>(objectOf(results, "song.getData"))
        if (track.sngId.isBlank()) throw DeezerApiException("song.getData: no track $trackId")
        return track
    }

    // ── Media URL resolution ─────────────────────────────────────

    /**
     * The formats to ask for, best first, within what [requested] allows and the plan can get.
     */
    fun ladder(requested: Quality, session: Session): List<Quality> {
        val all = when (requested) {
            Quality.FLAC -> listOf(Quality.FLAC, Quality.MP3_320, Quality.MP3_128)
            Quality.MP3_320 -> listOf(Quality.MP3_320, Quality.MP3_128)
            Quality.MP3_128 -> listOf(Quality.MP3_128)
        }
        return all.filter {
            when (it) {
                Quality.FLAC -> session.canLossless
                Quality.MP3_320 -> session.canHq
                Quality.MP3_128 -> true
            }
        }
    }

    /**
     * Resolves the CDN URL of the encrypted file for a track.
     *
     * @param trackToken TRACK_TOKEN from [getTrackInfo].
     * @param formats    formats to accept, best first; Deezer answers with the best it has.
     * @return           (CDN URL, the format Deezer actually gave)
     * @throws DeezerStreamException with Deezer's reason when no format can be had.
     */
    fun getStreamUrl(trackToken: String, formats: List<Quality>): Pair<String, Quality> {
        val session = login()
        if (formats.isEmpty()) throw DeezerStreamException("This plan can't stream the requested quality")
        if (session.licenseToken.isBlank()) throw DeezerStreamException("Deezer gave no licence token for this account")
        val request = MediaRequest(
            licenseToken = session.licenseToken,
            media = listOf(MediaRequestItem(type = "FULL", formats = formats.map { MediaFormat(format = it.apiFormat) })),
            trackTokens = listOf(trackToken),
        )
        val response = host.http(
            HttpRequest(
                url = MEDIA_URL,
                method = "POST",
                headers = webHeaders,
                body = json.encodeToString(MediaRequest.serializer(), request).toByteArray(),
                contentType = "application/json",
            )
        )
        if (!response.ok) throw DeezerStreamException("media api: HTTP ${response.code}")
        val media = runCatching { json.decodeFromString(MediaResponse.serializer(), response.text) }.getOrElse {
            throw DeezerStreamException("media api: unreadable answer")
        }
        val data = media.data.firstOrNull()
        val error = data?.errors?.firstOrNull() ?: media.errors.firstOrNull()
        val source = data?.media?.firstOrNull()
        val url = source?.sources?.firstOrNull { it.url.isNotBlank() }?.url
        if (source == null || url == null) {
            throw DeezerStreamException(
                error?.let { "Deezer refused the file: ${it.message} (code ${it.code})" }
                    ?: "Deezer gave no source for this track (check the plan or region)"
            )
        }
        val actual = Quality.fromApi(source.format)
            ?: throw DeezerStreamException("Deezer answered with an unknown format \"${source.format}\"")
        return url to actual
    }

    // ── Encrypted stream download ────────────────────────────────

    /**
     * Downloads the raw (encrypted) file in ranged pieces of [pieceBytes], each below Mochy's
     * 10 MB response cap. A server that ignores Range and answers 200 with the whole file is
     * accepted as is.
     */
    fun downloadEncryptedStream(url: String, expectedSize: Long? = null): ByteArray {
        val out = java.io.ByteArrayOutputStream(expectedSize?.toInt()?.coerceAtLeast(0) ?: pieceBytes)
        var offset = 0L
        var total: Long? = expectedSize?.takeIf { it > 0 }
        while (total == null || offset < total) {
            val end = offset + pieceBytes - 1
            val response = host.http(
                HttpRequest(url, headers = mapOf("User-Agent" to USER_AGENT, "Range" to "bytes=$offset-$end"))
            )
            when (response.code) {
                206 -> {
                    out.write(response.body)
                    offset += response.body.size
                    total = contentRangeTotal(response) ?: total
                    if (response.body.isEmpty()) break
                    // no total known and a short piece: that was the last one
                    if (total == null && response.body.size < pieceBytes) break
                }
                200 -> {
                    // the whole file in one answer (range ignored): only valid as the first piece
                    if (offset != 0L) throw DeezerStreamException("CDN ignored the range mid-file")
                    return response.body
                }
                416 -> break // asked past the end: the expected size was a little high
                else -> throw DeezerStreamException("CDN answered ${response.code}")
            }
        }
        if (out.size() == 0) throw DeezerStreamException("CDN sent an empty file")
        return out.toByteArray()
    }

    // ── Public API ───────────────────────────────────────────────

    /** track search via the public API */
    fun search(query: String, limit: Int = 25): List<SearchTrack> {
        val response = host.http(
            HttpRequest("$PUBLIC_API/search?q=${enc(query)}&limit=$limit", headers = mapOf("User-Agent" to USER_AGENT))
        )
        if (!response.ok) throw DeezerApiException("search: HTTP ${response.code}")
        return runCatching { json.decodeFromString(SearchResponse.serializer(), response.text).data }.getOrElse {
            throw DeezerApiException("search: unreadable answer")
        }
    }

    /** the one track with this ISRC, null when the public API has none */
    fun trackByIsrc(isrc: String): SearchTrack? {
        val response = host.http(
            HttpRequest("$PUBLIC_API/track/isrc:${enc(isrc.trim())}", headers = mapOf("User-Agent" to USER_AGENT))
        )
        if (!response.ok) return null
        val track = runCatching { json.decodeFromString(SearchTrack.serializer(), response.text) }.getOrNull() ?: return null
        return track.takeIf { it.error == null && it.id != 0L }
    }

    // ── Helpers ──────────────────────────────────────────────────

    /** gw-light answers a refusal with "results": [] rather than an object */
    private fun objectOf(results: JsonElement, method: String): JsonObject =
        results as? JsonObject ?: throw DeezerApiException("$method: Deezer returned no data")

    private fun cookieHeader(): String = "arl=$arl" + (sid?.let { "; sid=$it" } ?: "")

    /** Mochy hands over one Set-Cookie line at most; when it is the sid, keep it */
    private fun rememberSid(response: HttpResponse) {
        val line = response.header("set-cookie") ?: return
        SID_COOKIE.find(line)?.groupValues?.get(1)?.takeIf { it.isNotBlank() }?.let { sid = it }
    }

    private fun errorText(error: JsonElement?): String? = when (error) {
        null -> null
        is JsonArray -> error.takeIf { it.isNotEmpty() }?.joinToString("; ") { it.flat() }
        is JsonObject -> error.takeIf { it.isNotEmpty() }?.entries?.joinToString("; ") { (k, v) -> "$k: ${v.flat()}" }
        is JsonPrimitive -> error.contentOrNull?.takeIf { it.isNotBlank() }
    }

    private fun JsonElement.flat(): String = (this as? JsonPrimitive)?.contentOrNull ?: toString()

    private fun contentRangeTotal(response: HttpResponse): Long? =
        response.header("content-range")?.substringAfterLast('/')?.trim()?.toLongOrNull()

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")

    companion object {
        private const val GW_URL = "https://www.deezer.com/ajax/gw-light.php"
        private const val MEDIA_URL = "https://media.deezer.com/v1/get_url"
        private const val PUBLIC_API = "https://api.deezer.com"

        /** 1600 × 6144 bytes ≈ 9.4 MB: under ModuleUrlGuard's 10 MB cap, and whole stripes */
        const val PIECE_BYTES = 6144 * 1600

        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

        private val webHeaders = mapOf(
            "User-Agent" to USER_AGENT,
            "Accept-Language" to "en-US,en;q=0.9",
            "Origin" to "https://www.deezer.com",
            "Referer" to "https://www.deezer.com/",
        )

        private val SID_COOKIE = Regex("""(?:^|[;,\s])sid=([^;,\s]+)""")

        internal val json = Json {
            ignoreUnknownKeys = true
            isLenient = true
            coerceInputValues = true
        }
    }
}

// ── Exceptions ───────────────────────────────────────────────────

/** the ARL is missing, refused or a guest's */
class DeezerAuthException(message: String) : Exception(message)

/** a gw-light or public API call failed */
class DeezerApiException(message: String) : Exception(message)

/** no file could be had for the track */
class DeezerStreamException(message: String) : Exception(message)
