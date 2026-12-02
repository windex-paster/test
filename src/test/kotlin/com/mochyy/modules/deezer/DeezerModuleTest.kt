package com.mochyy.modules.deezer

import com.mochyy.mochymusic.module.AccountState
import com.mochyy.mochymusic.module.DiagnosticStep
import com.mochyy.mochymusic.module.ModuleFeature
import com.mochyy.mochymusic.module.MODULE_API_VERSION
import com.mochyy.mochymusic.module.ResolveResult
import com.mochyy.mochymusic.module.SourceModule
import com.mochyy.mochymusic.module.StreamFormat
import com.mochyy.mochymusic.module.TrackQuery
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.URI

class DeezerModuleTest {

    private val song = TrackQuery("Harder, Better, Faster, Stronger", listOf("Daft Punk"), durationMs = 224_000)

    private fun module(deezer: FakeDeezer, arl: String? = "ARL123"): Pair<DeezerModule, FakeHost> {
        val host = FakeHost(deezer::route)
        val module = DeezerModule()
        module.attach(host)
        if (arl != null) module.onFields(mapOf(DeezerModule.FieldArl to arl))
        return module to host
    }

    private fun fileOf(url: String) = File(URI(url))

    @Test
    fun `is a source module on the current api`() {
        val module: SourceModule = DeezerModule()
        assertEquals(MODULE_API_VERSION, module.info.apiVersion)
        assertEquals(setOf(ModuleFeature.AudioSource), module.adds)
        assertEquals("deezer", module.info.id)
        assertEquals(listOf("flac", "320", "128"), (module as DeezerModule).choices.single().options.map { it.id })
    }

    @Test
    fun `plays the decrypted file and labels what actually came`() = runBlocking {
        val plain = FakeDeezer.fakeMp3(2048 * 7 + 100)
        val deezer = FakeDeezer(plain)
        val (module, host) = module(deezer)

        val found = module.resolve(song, emptyMap()) as ResolveResult.Found
        val stream = found.stream
        assertTrue(stream.url, stream.url.startsWith("file:///"))
        assertArrayEquals(plain, fileOf(stream.url).readBytes())
        assertTrue(fileOf(stream.url).canonicalPath.startsWith(host.folder.canonicalPath))
        assertEquals(StreamFormat.Progressive, stream.format)
        assertEquals("MP3 320", stream.qualityLabel)
        assertEquals("MP3", stream.codec)
        assertNull(stream.sampleRateHz)
        assertEquals("3135556", stream.matched.id)
        assertTrue(stream.matched.confidence >= 0.7f)
        // the session's sid rides along with the arl after sign-in
        assertTrue(deezer.gwCookies.last(), deezer.gwCookies.last() == "arl=ARL123; sid=SID1")
        assertTrue(host.requests.any { it.url.contains("api_token=TOKEN1") && it.url.contains("song.getData") })
        assertEquals(AccountState.SignedIn("tester · Premium"), module.accountState())
    }

    @Test
    fun `a premium account isn't asked for flac even on the flac chip`() = runBlocking {
        val deezer = FakeDeezer(FakeDeezer.fakeMp3(5000), lossless = false)
        val (module, _) = module(deezer)
        module.resolve(song, mapOf(DeezerModule.ChoiceQuality to DeezerModule.OptionFlac)) as ResolveResult.Found
        val asked = deezer.mediaBodies.single()
        assertFalse(asked, asked.contains("\"FLAC\""))
        assertTrue(asked.indexOf("MP3_320") < asked.indexOf("MP3_128"))
    }

    @Test
    fun `a hifi account gets flac with its real sample rate`() = runBlocking {
        val deezer = FakeDeezer(FakeDeezer.fakeFlac(2048 * 4), lossless = true, format = "FLAC")
        val (module, _) = module(deezer)
        val stream = (module.resolve(song, emptyMap()) as ResolveResult.Found).stream
        assertEquals("FLAC", stream.qualityLabel)
        assertEquals("FLAC", stream.codec)
        assertEquals(44_100, stream.sampleRateHz)
        assertTrue(stream.url.endsWith(".flac"))
        assertTrue(deezer.mediaBodies.single().contains("\"FLAC\""))
    }

    @Test
    fun `the 128 chip asks for 128 only`() = runBlocking {
        val deezer = FakeDeezer(FakeDeezer.fakeMp3(3000), format = "MP3_128")
        val (module, _) = module(deezer)
        val stream = (module.resolve(song, mapOf(DeezerModule.ChoiceQuality to DeezerModule.Option128)) as ResolveResult.Found).stream
        assertEquals("MP3 128", stream.qualityLabel)
        assertFalse(deezer.mediaBodies.single().contains("MP3_320"))
    }

    @Test
    fun `a replayed song comes from the cache without a second download`() = runBlocking {
        val deezer = FakeDeezer(FakeDeezer.fakeMp3(9000))
        val (module, _) = module(deezer)
        module.resolve(song, emptyMap()) as ResolveResult.Found
        val hits = deezer.cdnHits.size
        val steps = ArrayList<DiagnosticStep>()
        val again = module.diagnose(song, emptyMap()) { steps += it } as ResolveResult.Found
        assertEquals(hits, deezer.cdnHits.size)
        assertEquals(1, deezer.mediaBodies.size)
        assertTrue(steps.last().detail.contains("cached"))
        assertArrayEquals(deezer.plain, fileOf(again.stream.url).readBytes())
    }

    @Test
    fun `a replaced track plays its fallback copy decrypted under the fallback id`() = runBlocking {
        val deezer = FakeDeezer(FakeDeezer.fakeMp3(2048 * 6), fallbackId = 999_001)
        val (module, _) = module(deezer)
        val stream = (module.resolve(song, emptyMap()) as ResolveResult.Found).stream
        assertTrue(deezer.mediaBodies.single().contains("TT999001"))
        assertArrayEquals(deezer.plain, fileOf(stream.url).readBytes())
    }

    @Test
    fun `an isrc match wins over the search`() = runBlocking {
        val deezer = FakeDeezer(
            FakeDeezer.fakeMp3(4000),
            search = FakeDeezer.searchJson(1, "Harder Better Faster Stronger (Live)", "Daft Punk", 230),
            isrcAnswer = """{"id":3135556,"title":"Harder, Better, Faster, Stronger","isrc":"GBDUW0000059","duration":224,
                "artist":{"id":27,"name":"Daft Punk"},"album":{"id":302127,"title":"Discovery"}}""",
        )
        val (module, _) = module(deezer)
        val found = module.resolve(song.copy(isrc = "GBDUW0000059"), emptyMap()) as ResolveResult.Found
        assertEquals("3135556", found.stream.matched.id)
        assertEquals(1f, found.stream.matched.confidence)
    }

    @Test
    fun `a song deezer doesn't have is not found`() = runBlocking {
        val deezer = FakeDeezer(FakeDeezer.fakeMp3(4000), search = """{"data":[],"total":0}""")
        val (module, _) = module(deezer)
        assertTrue(module.resolve(song, emptyMap()) is ResolveResult.NotFound)
        assertTrue(deezer.mediaBodies.isEmpty())
    }

    @Test
    fun `no arl means signed out and nothing is asked`() = runBlocking {
        val deezer = FakeDeezer(FakeDeezer.fakeMp3(4000))
        val (module, host) = module(deezer, arl = null)
        assertEquals(AccountState.SignedOut, module.accountState())
        assertTrue(module.resolve(song, emptyMap()) is ResolveResult.Unavailable)
        assertTrue(host.requests.isEmpty())
    }

    @Test
    fun `a guest answer marks the arl expired`() = runBlocking {
        val deezer = FakeDeezer(FakeDeezer.fakeMp3(4000), userId = 0, plan = "Deezer Free")
        val (module, _) = module(deezer)
        val result = module.resolve(song, emptyMap()) as ResolveResult.Unavailable
        assertTrue(result.reason, result.reason.contains("guest"))
        assertTrue(module.accountState() is AccountState.Expired)
        assertTrue(module.verifyAccount() is AccountState.Expired)
    }

    @Test
    fun `a plan without streaming says so instead of playing a preview`() = runBlocking {
        val deezer = FakeDeezer(FakeDeezer.fakeMp3(4000), streaming = false, hq = false, plan = "Deezer Free")
        val (module, _) = module(deezer)
        val result = module.resolve(song, emptyMap()) as ResolveResult.Unavailable
        assertTrue(result.reason, result.reason.contains("no full-track streaming"))
        assertTrue(deezer.cdnHits.isEmpty())
    }

    @Test
    fun `deezer's refusal reaches the test button`() = runBlocking {
        val deezer = FakeDeezer(FakeDeezer.fakeMp3(4000), format = "FLAC") // offers only FLAC, account can't have it
        val (module, _) = module(deezer)
        val steps = ArrayList<DiagnosticStep>()
        val result = module.diagnose(song, emptyMap()) { steps += it } as ResolveResult.Unavailable
        assertTrue(result.reason, result.reason.contains("no sufficient rights"))
        assertEquals(listOf("Account", "Account", "Find the song", "Find the song", "Stream", "Stream"), steps.map { it.name })
        assertEquals(false, steps.last().ok)
    }

    @Test
    fun `verify reports who and the plan`() = runBlocking {
        val deezer = FakeDeezer(FakeDeezer.fakeMp3(4000), plan = "Deezer HiFi", lossless = true)
        val (module, _) = module(deezer)
        assertEquals(AccountState.SignedIn("tester · HiFi"), module.verifyAccount())
    }

    @Test
    fun `sign out forgets the arl and the files, and the unchanged field doesn't sign back in`() = runBlocking {
        val deezer = FakeDeezer(FakeDeezer.fakeMp3(4000))
        val (module, host) = module(deezer)
        val file = fileOf((module.resolve(song, emptyMap()) as ResolveResult.Found).stream.url)
        module.signOut()
        assertFalse(file.exists())
        assertEquals(AccountState.SignedOut, module.accountState())
        module.onFields(mapOf(DeezerModule.FieldArl to "ARL123"))
        assertEquals(AccountState.SignedOut, module.accountState())
        module.onFields(mapOf(DeezerModule.FieldArl to "NEWARL"))
        assertEquals("NEWARL", host.map["arl"])
    }
}
