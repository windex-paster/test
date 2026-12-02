package com.mochyy.modules.deezer

import com.mochyy.mochymusic.module.CatalogTrack
import com.mochyy.mochymusic.module.DiagnosticStep
import com.mochyy.mochymusic.module.MatchedTrack
import com.mochyy.mochymusic.module.ResolveResult
import com.mochyy.mochymusic.module.SourceStream
import com.mochyy.mochymusic.module.StreamFormat
import com.mochyy.mochymusic.module.TrackMatcher
import com.mochyy.mochymusic.module.TrackQuery
import com.mochyy.modules.deezer.models.SearchTrack

/**
 * The song flow behind [DeezerModule.resolve]: find the recording Mochy is playing in Deezer's
 * catalog, get its file from the account's licence, decrypt it, and hand Mochy one plain file.
 *
 * Steps (each reported to the module's test button through [DiagnosticStep]):
 *   1. Account  – the ARL session ([DeezerApi.login])
 *   2. Find     – ISRC lookup when Mochy knows the ISRC, else search + [TrackMatcher]
 *   3. Stream   – song.getData → media.deezer.com/v1/get_url → ranged download →
 *                 [DeezerDecryptor.decryptStream] → [DeezerCache] → `file://` URI
 *
 * Nothing here throws: every failure is a [ResolveResult.NotFound] (Deezer doesn't have it) or
 * [ResolveResult.Unavailable] (signed out, refused, offline) with a sentence saying which call refused.
 */
class DeezerStreamProvider(
    private val apiFor: () -> DeezerApi?,
    private val cache: () -> DeezerCache,
    /** told when Deezer refuses the ARL itself (guest answer, no token), so the page can say expired */
    private val onAuthRefused: (String) -> Unit = {},
) {

    suspend fun resolve(
        track: TrackQuery,
        requested: DeezerApi.Quality,
        report: (DiagnosticStep) -> Unit,
    ): ResolveResult {
        val api = apiFor() ?: run {
            report(DiagnosticStep(STEP_ACCOUNT, false, "No ARL set on the module page"))
            return ResolveResult.Unavailable("Deezer: not signed in (no ARL)")
        }

        report(DiagnosticStep(STEP_ACCOUNT, null, "Signing in…"))
        val session = try {
            api.login()
        } catch (e: DeezerAuthException) {
            val reason = e.message ?: "Deezer refused the ARL"
            onAuthRefused(reason)
            report(DiagnosticStep(STEP_ACCOUNT, false, reason))
            return ResolveResult.Unavailable("Deezer: $reason")
        } catch (e: Exception) {
            val reason = e.message ?: e.javaClass.simpleName
            report(DiagnosticStep(STEP_ACCOUNT, false, reason))
            return ResolveResult.Unavailable("Deezer: $reason")
        }
        if (!session.canStream) {
            report(DiagnosticStep(STEP_ACCOUNT, false, "This Deezer account has no full-track streaming (${session.plan})"))
            return ResolveResult.Unavailable("Deezer: the ${session.plan} plan has no full-track streaming")
        }
        report(DiagnosticStep(STEP_ACCOUNT, true, "${session.userName.ifBlank { "Signed in" }} · ${session.plan}"))

        report(DiagnosticStep(STEP_FIND, null, "Searching Deezer…"))
        val candidates = try {
            candidates(api, track)
        } catch (e: Exception) {
            val reason = e.message ?: e.javaClass.simpleName
            report(DiagnosticStep(STEP_FIND, false, reason))
            return ResolveResult.Unavailable("Deezer: $reason")
        }
        if (candidates.isEmpty()) {
            report(DiagnosticStep(STEP_FIND, false, "No matching recording of “${track.title}”"))
            return ResolveResult.NotFound("No matching recording on Deezer")
        }
        val first = candidates.first().track
        report(DiagnosticStep(STEP_FIND, true, "${first.title} · ${first.artist}"))

        // the same recording often sits in the catalog several times with different rights: try the near-equal ones in turn
        report(DiagnosticStep(STEP_STREAM, null, "Opening the stream…"))
        var lastProblem = "Deezer gave no file"
        for (candidate in candidates.take(MAX_TRIES)) {
            val opened = try {
                open(api, session, candidate.track.id.toLong(), requested)
            } catch (e: DeezerAuthException) {
                val reason = e.message ?: "refused"
                report(DiagnosticStep(STEP_STREAM, false, reason))
                return ResolveResult.Unavailable("Deezer: $reason")
            } catch (e: Exception) {
                lastProblem = e.message ?: e.javaClass.simpleName
                continue
            }
            report(DiagnosticStep(STEP_STREAM, true, opened.quality.label + if (opened.fromCache) " · cached" else ""))
            return ResolveResult.Found(
                SourceStream(
                    url = fileUri(opened.file),
                    format = StreamFormat.Progressive,
                    sourceLabel = "Deezer",
                    qualityLabel = opened.quality.label,
                    codec = opened.quality.codec,
                    sampleRateHz = opened.sampleRateHz,
                    matched = MatchedTrack(
                        id = candidate.track.id,
                        title = candidate.track.title,
                        artist = candidate.track.artist,
                        album = candidate.track.album,
                        durationMs = candidate.track.durationMs,
                        confidence = candidate.score,
                    ),
                )
            )
        }
        report(DiagnosticStep(STEP_STREAM, false, lastProblem))
        return ResolveResult.Unavailable("Deezer: $lastProblem")
    }

    /** a decrypted file ready to play */
    class Opened(val file: java.io.File, val quality: DeezerApi.Quality, val sampleRateHz: Int?, val fromCache: Boolean)

    /**
     * Gets one track's file: from the cache when an acceptable format is there, else from the
     * licence (download + decrypt + save).
     */
    fun open(api: DeezerApi, session: DeezerApi.Session, trackId: Long, requested: DeezerApi.Quality): Opened {
        val ladder = api.ladder(requested, session)
        if (ladder.isEmpty()) throw DeezerStreamException("The ${session.plan} plan can't stream ${requested.label}")
        val store = cache()
        for (quality in ladder) {
            store.getCached(trackId, quality.extension)?.takeIf { cachedFormatMatches(it, quality) }?.let {
                return Opened(it, quality, sampleRateOf(head(it, 32), quality), fromCache = true)
            }
        }

        val info = api.getTrackInfo(trackId).playable
        if (info.trackToken.isBlank()) throw DeezerStreamException("Deezer has no file for this track (region or rights)")
        val (url, actual) = api.getStreamUrl(info.trackToken, ladder)
        val expected = when (actual) {
            DeezerApi.Quality.FLAC -> info.filesizeFlac
            DeezerApi.Quality.MP3_320 -> info.filesizeMp3320
            DeezerApi.Quality.MP3_128 -> info.filesizeMp3128
        }.toLongOrNull()?.takeIf { it > 0 }
        val encrypted = api.downloadEncryptedStream(url, expected)
        // the file belongs to the copy whose token fetched it (the FALLBACK when there was one), so its id is the key
        val decrypted = DeezerDecryptor.decryptStream(encrypted, info.trackId)
        if (!looksLike(decrypted, actual)) {
            throw DeezerStreamException("The decrypted file isn't ${actual.codec} (wrong key or a damaged download)")
        }
        // stored under the id Mochy matched, so the next lookup for the same song finds it
        val file = store.writeTrack(trackId, decrypted, actual.extension)
        return Opened(file, actual, sampleRateOf(decrypted, actual), fromCache = false)
    }

    // ── Matching ─────────────────────────────────────────────────

    internal fun candidates(api: DeezerApi, track: TrackQuery): List<TrackMatcher.Scored> {
        val byIsrc = track.isrc?.takeIf { it.isNotBlank() }?.let { api.trackByIsrc(it) }?.toCatalog()
        val query = "${track.artists.firstOrNull().orEmpty()} ${TrackMatcher.core(track.title)}".trim()
        val searched = api.search(query, SEARCH_LIMIT).map { it.toCatalog() }
        val all = listOfNotNull(byIsrc) + searched.filter { it.id != byIsrc?.id }
        return TrackMatcher.ranked(track, all)
    }

    companion object {
        const val STEP_ACCOUNT = "Account"
        const val STEP_FIND = "Find the song"
        const val STEP_STREAM = "Stream"
        private const val MAX_TRIES = 3
        private const val SEARCH_LIMIT = 15

        /** `file:///data/...`: three slashes, the form Android players read as a plain path */
        internal fun fileUri(file: java.io.File): String = "file://" + file.absolutePath

        /** the first [count] bytes of a file (InputStream.readNBytes is API 33+ on Android) */
        internal fun head(file: java.io.File, count: Int): ByteArray = file.inputStream().use { input ->
            val buffer = ByteArray(count)
            var read = 0
            while (read < count) {
                val n = input.read(buffer, read, count - read)
                if (n < 0) break
                read += n
            }
            buffer.copyOf(read)
        }

        /** a FLAC starts with "fLaC"; an MP3 with an ID3 tag or an MPEG frame sync */
        internal fun looksLike(bytes: ByteArray, quality: DeezerApi.Quality): Boolean {
            if (bytes.size < 4) return false
            return if (quality == DeezerApi.Quality.FLAC) {
                bytes[0] == 'f'.code.toByte() && bytes[1] == 'L'.code.toByte() && bytes[2] == 'a'.code.toByte() && bytes[3] == 'C'.code.toByte()
            } else {
                (bytes[0] == 'I'.code.toByte() && bytes[1] == 'D'.code.toByte() && bytes[2] == '3'.code.toByte()) ||
                    ((bytes[0].toInt() and 0xff) == 0xff && (bytes[1].toInt() and 0xe0) == 0xe0)
            }
        }

        private fun cachedFormatMatches(file: java.io.File, quality: DeezerApi.Quality): Boolean =
            looksLike(head(file, 4), quality)

        /**
         * The sample rate from a FLAC's STREAMINFO (bytes 18..20, 20 bits), so Mochy's decoder check
         * and badge use the real value. Null for MP3: not read, rather than guessed.
         */
        internal fun sampleRateOf(head: ByteArray, quality: DeezerApi.Quality): Int? {
            if (quality != DeezerApi.Quality.FLAC || head.size < 21 || !looksLike(head, quality)) return null
            val a = head[18].toInt() and 0xff
            val b = head[19].toInt() and 0xff
            val c = head[20].toInt() and 0xff
            return ((a shl 12) or (b shl 4) or (c shr 4)).takeIf { it in 8_000..768_000 }
        }

        internal fun SearchTrack.toCatalog() = CatalogTrack(
            id = id.toString(),
            title = title,
            artist = artist.name,
            album = album.title.ifBlank { null },
            durationMs = duration.toLong() * 1000,
            isrc = isrc,
        )
    }
}
