package com.mochyy.modules.deezer.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// Shapes of Deezer's answers. Every field has a default because Deezer leaves fields out freely
// (a guest session has no OPTIONS, a track without a FLAC file has FILESIZE_FLAC "0", and so on);
// the gw-light envelope itself ("error" is [] or an object, "results" is [] on failure) is read by
// hand in DeezerApi, so a refusal becomes a sentence instead of a parse exception.

// ─────────────────────────────────────────────────────────────────
//  User data (gw-light deezer.getUserData)
// ─────────────────────────────────────────────────────────────────

@Serializable
data class UserData(
    @SerialName("USER") val user: UserInfo = UserInfo(),
    val checkForm: String = "",
    /** the sid cookie the CSRF token (checkForm) is bound to */
    @SerialName("SESSION_ID") val sessionId: String = "",
    @SerialName("OFFER_NAME") val offerName: String = "",
    @SerialName("COUNTRY") val country: String = "",
)

@Serializable
data class UserInfo(
    @SerialName("USER_ID") val userId: Long = 0,
    @SerialName("BLOG_NAME") val blogName: String = "",
    @SerialName("OPTIONS") val options: UserOptions = UserOptions(),
)

@Serializable
data class UserOptions(
    @SerialName("license_token") val licenseToken: String = "",
    @SerialName("web_streaming") val webStreaming: Boolean = false,
    @SerialName("mobile_streaming") val mobileStreaming: Boolean = false,
    @SerialName("web_hq") val webHq: Boolean = false,
    @SerialName("mobile_hq") val mobileHq: Boolean = false,
    @SerialName("web_lossless") val webLossless: Boolean = false,
    @SerialName("mobile_lossless") val mobileLossless: Boolean = false,
) {
    val canStream: Boolean get() = webStreaming || mobileStreaming || webHq || mobileHq
    val canHq: Boolean get() = webHq || mobileHq
    val canLossless: Boolean get() = webLossless || mobileLossless
}

// ─────────────────────────────────────────────────────────────────
//  Track data (gw-light song.getData)
// ─────────────────────────────────────────────────────────────────

@Serializable
data class DeezerTrackData(
    @SerialName("SNG_ID") val sngId: String = "",
    @SerialName("SNG_TITLE") val title: String = "",
    @SerialName("VERSION") val version: String = "",
    @SerialName("ART_ID") val artistId: String = "",
    @SerialName("ART_NAME") val artistName: String = "",
    @SerialName("ALB_ID") val albumId: String = "",
    @SerialName("ALB_TITLE") val albumTitle: String = "",
    @SerialName("ALB_PICTURE") val albumPicture: String = "",
    @SerialName("DURATION") val duration: String = "0",
    @SerialName("TRACK_TOKEN") val trackToken: String = "",
    @SerialName("TRACK_TOKEN_EXPIRE") val trackTokenExpire: Long = 0,
    @SerialName("MD5_ORIGIN") val md5Origin: String = "",
    @SerialName("MEDIA_VERSION") val mediaVersion: String = "",
    @SerialName("ISRC") val isrc: String = "",
    @SerialName("EXPLICIT_LYRICS") val explicit: String = "0",
    @SerialName("FILESIZE_MP3_128") val filesizeMp3128: String = "0",
    @SerialName("FILESIZE_MP3_320") val filesizeMp3320: String = "0",
    @SerialName("FILESIZE_FLAC") val filesizeFlac: String = "0",
    /** a replaced track answers with its newer copy here; that copy's token is the one its file is served under */
    @SerialName("FALLBACK") val fallback: DeezerTrackData? = null,
) {
    val trackId: Long get() = sngId.toLongOrNull() ?: 0L
    val durationSeconds: Int get() = duration.toIntOrNull() ?: 0
    val isExplicit: Boolean get() = explicit == "1"

    /** the copy whose file can actually be fetched: the fallback when Deezer gives one */
    val playable: DeezerTrackData get() = fallback?.takeIf { it.sngId.isNotBlank() && it.trackToken.isNotBlank() } ?: this

    fun albumArtUrl(size: Int = 500): String =
        "https://e-cdns-images.dzcdn.net/images/cover/$albumPicture/${size}x${size}-000000-80-0-0.jpg"
}

// ─────────────────────────────────────────────────────────────────
//  Media URL endpoint (media.deezer.com/v1/get_url)
// ─────────────────────────────────────────────────────────────────

@Serializable
data class MediaRequest(
    @SerialName("license_token") val licenseToken: String,
    val media: List<MediaRequestItem>,
    @SerialName("track_tokens") val trackTokens: List<String>,
)

@Serializable
data class MediaRequestItem(
    val type: String = "FULL",
    val formats: List<MediaFormat>,
)

@Serializable
data class MediaFormat(
    val cipher: String = "BF_CBC_STRIPE",
    val format: String,
)

@Serializable
data class MediaResponse(
    val data: List<MediaResponseData> = emptyList(),
    val errors: List<MediaError> = emptyList(),
)

@Serializable
data class MediaResponseData(
    val media: List<MediaSource> = emptyList(),
    val errors: List<MediaError> = emptyList(),
)

@Serializable
data class MediaError(
    val code: Int = 0,
    val message: String = "",
)

@Serializable
data class MediaSource(
    val format: String = "",
    val cipher: MediaCipher = MediaCipher(),
    val sources: List<MediaSourceUrl> = emptyList(),
)

@Serializable
data class MediaCipher(
    val type: String = "",
)

@Serializable
data class MediaSourceUrl(
    val url: String = "",
    val provider: String = "",
)

// ─────────────────────────────────────────────────────────────────
//  Public API (api.deezer.com): search and ISRC lookup
// ─────────────────────────────────────────────────────────────────

@Serializable
data class SearchResponse(
    val data: List<SearchTrack> = emptyList(),
    val total: Int = 0,
)

@Serializable
data class SearchTrack(
    val id: Long = 0,
    val title: String = "",
    val duration: Int = 0,
    /** only the single-track endpoints (track/<id>, track/isrc:<code>) carry it */
    val isrc: String? = null,
    val artist: SearchArtist = SearchArtist(),
    val album: SearchAlbum = SearchAlbum(),
    @SerialName("explicit_lyrics") val explicit: Boolean = false,
    /** public-API error object ({"error":{"type":..,"message":..,"code":800}}) on a miss */
    val error: PublicApiError? = null,
)

@Serializable
data class PublicApiError(
    val type: String = "",
    val message: String = "",
    val code: Int = 0,
)

@Serializable
data class SearchArtist(
    val id: Long = 0,
    val name: String = "",
)

@Serializable
data class SearchAlbum(
    val id: Long = 0,
    val title: String = "",
    @SerialName("cover_big") val coverBig: String = "",
)
