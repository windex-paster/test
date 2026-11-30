package com.mochyy.modules.deezer.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

// ─────────────────────────────────────────────────────────────────
//  Private API (gw-light) response wrappers
// ─────────────────────────────────────────────────────────────────

@Serializable
data class GwResponse<T>(
    val error: Map<String, JsonElement> = emptyMap(),
    val results: T
)

// ─────────────────────────────────────────────────────────────────
//  User data (from deezer.getUserData)
// ─────────────────────────────────────────────────────────────────

@Serializable
data class UserData(
    @SerialName("USER") val user: UserInfo,
    val checkForm: String
)

@Serializable
data class UserInfo(
    @SerialName("USER_ID") val userId: Long,
    @SerialName("BLOG_NAME") val blogName: String = "",
    @SerialName("OPTIONS") val options: UserOptions
)

@Serializable
data class UserOptions(
    @SerialName("license_token") val licenseToken: String,
    @SerialName("web_streaming") val webStreaming: Boolean = false,
    @SerialName("mobile_streaming") val mobileStreaming: Boolean = false
)

// ─────────────────────────────────────────────────────────────────
//  Track data (from song.getData / song.getListData)
// ─────────────────────────────────────────────────────────────────

@Serializable
data class DeezerTrackData(
    @SerialName("SNG_ID") val sngId: String,
    @SerialName("SNG_TITLE") val title: String = "",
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
    @SerialName("FILESIZE_FLAC") val filesizeFlac: String = "0"
) {
    val trackId: Long get() = sngId.toLongOrNull() ?: 0L
    val durationSeconds: Int get() = duration.toIntOrNull() ?: 0
    val isExplicit: Boolean get() = explicit == "1"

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
    @SerialName("track_tokens") val trackTokens: List<String>
)

@Serializable
data class MediaRequestItem(
    val type: String = "FULL",
    val formats: List<MediaFormat>
)

@Serializable
data class MediaFormat(
    val cipher: String = "BF_CBC_STRIPE",
    val format: String
)

@Serializable
data class MediaResponse(
    val data: List<MediaResponseData>
)

@Serializable
data class MediaResponseData(
    val media: List<MediaSource> = emptyList(),
    val errors: List<MediaError> = emptyList()
)

@Serializable
data class MediaError(
    val code: Int = 0,
    val message: String = ""
)

@Serializable
data class MediaSource(
    val format: String,
    val cipher: MediaCipher = MediaCipher(),
    val sources: List<MediaSourceUrl> = emptyList()
)

@Serializable
data class MediaCipher(
    val type: String = ""
)

@Serializable
data class MediaSourceUrl(
    val url: String,
    val provider: String = ""
)

// ─────────────────────────────────────────────────────────────────
//  Public API search results
// ─────────────────────────────────────────────────────────────────

@Serializable
data class SearchResponse(
    val data: List<SearchTrack> = emptyList(),
    val total: Int = 0
)

@Serializable
data class SearchTrack(
    val id: Long,
    val title: String,
    val duration: Int = 0,
    val artist: SearchArtist = SearchArtist(),
    val album: SearchAlbum = SearchAlbum(),
    @SerialName("explicit_lyrics") val explicit: Boolean = false
)

@Serializable
data class SearchArtist(
    val id: Long = 0,
    val name: String = ""
)

@Serializable
data class SearchAlbum(
    val id: Long = 0,
    val title: String = "",
    val cover_big: String = ""
)
