package com.mochyy.modules.deezer

import com.mochyy.mochymusic.module.AccountState
import com.mochyy.mochymusic.module.DiagnosticStep
import com.mochyy.mochymusic.module.FieldKind
import com.mochyy.mochymusic.module.ModuleChoice
import com.mochyy.mochymusic.module.ModuleField
import com.mochyy.mochymusic.module.ModuleFields
import com.mochyy.mochymusic.module.ModuleHost
import com.mochyy.mochymusic.module.ModuleInfo
import com.mochyy.mochymusic.module.ResolveResult
import com.mochyy.mochymusic.module.SourceModule
import com.mochyy.mochymusic.module.StreamOption
import com.mochyy.mochymusic.module.TrackQuery

/**
 * Deezer as a Mochy source module ([SourceModule], `:modules:api`, MODULE_API_VERSION 3).
 *
 * - Sign-in: the `arl` cookie of a signed-in deezer.com, typed into the module's field ([ModuleFields]).
 *   It is kept in the module's private storage ([ModuleHost.storage], sealed by Mochy).
 * - Quality: a chip ([choices]) – FLAC, MP3 320 or MP3 128 – as a ceiling; the plan and the
 *   track decide what actually plays, and the player's label says which.
 * - Playback: [DeezerStreamProvider] finds the song, fetches the licence's file, decrypts the
 *   Blowfish-CBC stripes and hands Mochy a `file://` URI in [ModuleHost.folder].
 *
 * Mochy-side requirement (see docs/MOCHY_INTEGRATION.md): Mochy's ModuleUrlGuard.sanitizeStream
 * currently accepts only http(s) stream URLs, so the module's `file://` stream is dropped until the
 * app accepts files from the module's own folder (patch in docs/mochy-app.patch).
 */
class DeezerModule : SourceModule, ModuleFields {

    override val info = ModuleInfo(
        id = Id,
        name = "Deezer",
        version = "1.1.0",
        description = "Deezer from your own account (ARL): MP3 128/320, FLAC on a HiFi plan",
        sourceUrl = "https://github.com/windex-paster/test",
    )

    private lateinit var host: ModuleHost
    private var api: DeezerApi? = null
    private var cache: DeezerCache? = null

    private val provider = DeezerStreamProvider(
        apiFor = ::currentApi,
        cache = ::currentCache,
        onAuthRefused = { reason -> host.storage.set(KeyExpired, reason) },
    )

    override fun attach(host: ModuleHost) {
        this.host = host
        api = null
        cache = null
    }

    // ── Settings ─────────────────────────────────────────────────

    override val fields = listOf(
        ModuleField(
            id = FieldArl,
            label = "Deezer ARL",
            kind = FieldKind.Text,
            hint = "The arl cookie of a signed-in deezer.com",
            description = "deezer.com in a desktop browser → developer tools → Application → Cookies → " +
                "www.deezer.com → copy the value of arl here. It stays on this phone.",
        ),
    )

    /**
     * Mochy hands every field value over once at load and again on each change. Only a value that
     * differs from the last one seen counts, so signing out isn't undone by the unchanged field at
     * the next start.
     */
    override fun onFields(values: Map<String, String>) {
        val typed = values[FieldArl]?.trim() ?: return
        if (typed == host.storage.get(KeyLastField)) return
        host.storage.set(KeyLastField, typed)
        setArl(typed.ifEmpty { null })
    }

    override val choices = listOf(
        ModuleChoice(
            id = ChoiceQuality,
            label = "Stream",
            options = listOf(
                StreamOption(OptionFlac, "FLAC", "Lossless on a HiFi plan; MP3 where the plan or track has no FLAC"),
                StreamOption(Option320, "MP3 320", "Premium; 128 where the plan or track has no 320"),
                StreamOption(Option128, "MP3 128", "Least data"),
            ),
        ),
    )

    // ── Account ──────────────────────────────────────────────────

    override fun accountState(): AccountState {
        if (arl().isNullOrBlank()) return AccountState.SignedOut
        host.storage.get(KeyExpired)?.let { return AccountState.Expired(it) }
        return AccountState.SignedIn(label(host.storage.get(KeyWho), host.storage.get(KeyPlan)))
    }

    /** asks Deezer whose ARL it is and on what plan; a guest answer is an expired sign-in */
    override suspend fun verifyAccount(): AccountState {
        val api = currentApi() ?: return AccountState.SignedOut
        api.reset()
        return try {
            val session = api.login()
            host.storage.set(KeyWho, session.userName.ifBlank { null })
            host.storage.set(KeyPlan, session.plan)
            host.storage.set(KeyExpired, null)
            AccountState.SignedIn(label(session.userName, session.plan))
        } catch (e: DeezerAuthException) {
            val reason = e.message ?: "Deezer refused the ARL"
            host.storage.set(KeyExpired, reason)
            AccountState.Expired(reason)
        } catch (e: Exception) {
            // offline or Deezer down: not the ARL's fault, so the saved state stands
            AccountState.Expired("Deezer couldn't be reached: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    override fun signOut() {
        setArl(null)
        currentCache().clear()
    }

    // ── Playback ─────────────────────────────────────────────────

    override suspend fun resolve(track: TrackQuery, picks: Map<String, String>): ResolveResult =
        diagnose(track, picks) {}

    override suspend fun diagnose(
        track: TrackQuery,
        picks: Map<String, String>,
        report: (DiagnosticStep) -> Unit,
    ): ResolveResult {
        val result = provider.resolve(track, qualityOf(picks), report)
        // a working session refreshes the page's line (an ARL Deezer refused is marked by onAuthRefused)
        if (result is ResolveResult.Found) {
            currentApi()?.current?.let {
                host.storage.set(KeyWho, it.userName.ifBlank { null })
                host.storage.set(KeyPlan, it.plan)
            }
            host.storage.set(KeyExpired, null)
        }
        return result
    }

    // ── Internals ────────────────────────────────────────────────

    private fun arl(): String? = host.storage.get(KeyArl)

    private fun setArl(value: String?) {
        host.storage.set(KeyArl, value)
        listOf(KeyWho, KeyPlan, KeyExpired).forEach { host.storage.set(it, null) }
        api = null
    }

    private fun currentApi(): DeezerApi? {
        val arl = arl()?.takeIf { it.isNotBlank() } ?: return null
        return api ?: DeezerApi(host, arl).also { api = it }
    }

    private fun currentCache(): DeezerCache = cache ?: DeezerCache(host.folder).also { cache = it }

    private fun label(who: String?, plan: String?): String =
        listOfNotNull(who?.takeIf { it.isNotBlank() }, plan?.takeIf { it.isNotBlank() }).joinToString(" · ").ifBlank { "Deezer account" }

    companion object {
        const val Id = "deezer"
        const val FieldArl = "arl"
        const val ChoiceQuality = "quality"
        const val OptionFlac = "flac"
        const val Option320 = "320"
        const val Option128 = "128"

        private const val KeyArl = "arl"
        private const val KeyLastField = "arl_field_seen"
        private const val KeyWho = "who"
        private const val KeyPlan = "plan"
        private const val KeyExpired = "expired"

        internal fun qualityOf(picks: Map<String, String>): DeezerApi.Quality = when (picks[ChoiceQuality]) {
            Option320 -> DeezerApi.Quality.MP3_320
            Option128 -> DeezerApi.Quality.MP3_128
            else -> DeezerApi.Quality.FLAC
        }
    }
}
