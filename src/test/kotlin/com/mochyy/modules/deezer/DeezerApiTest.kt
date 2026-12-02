package com.mochyy.modules.deezer

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class DeezerApiTest {

    @Test
    fun `downloads a big file in ranged pieces under the cap`() {
        val deezer = FakeDeezer(FakeDeezer.fakeMp3(25_000))
        val host = FakeHost(deezer::route)
        val api = DeezerApi(host, "ARL", pieceBytes = 6144)
        val bytes = api.downloadEncryptedStream("https://cdn.example.dzcdn.net/media/1/abc", expectedSize = null)
        assertArrayEquals(deezer.encrypted, bytes)
        assertEquals(listOf("bytes=0-6143", "bytes=6144-12287", "bytes=12288-18431", "bytes=18432-24575", "bytes=24576-30719"), deezer.cdnHits)
    }

    @Test
    fun `a cdn that ignores the range is taken whole`() {
        val deezer = FakeDeezer(FakeDeezer.fakeMp3(10_000), honorRange = false)
        val api = DeezerApi(FakeHost(deezer::route), "ARL", pieceBytes = 4096)
        assertArrayEquals(deezer.encrypted, api.downloadEncryptedStream("https://cdn.example.dzcdn.net/media/1/abc", null))
        assertEquals(1, deezer.cdnHits.size)
    }

    @Test
    fun `an expected size a little too big is corrected by content-range`() {
        val deezer = FakeDeezer(FakeDeezer.fakeMp3(8192))
        val api = DeezerApi(FakeHost(deezer::route), "ARL", pieceBytes = 4096)
        // Content-Range corrects the total after the first piece, so no 416 is even needed
        assertArrayEquals(deezer.encrypted, api.downloadEncryptedStream("https://cdn.example.dzcdn.net/media/1/abc", 9000))
    }

    @Test
    fun `a csrf refusal signs in again once`() {
        val deezer = FakeDeezer(FakeDeezer.fakeMp3(100), csrfOnce = true)
        val host = FakeHost(deezer::route)
        val api = DeezerApi(host, "ARL")
        val track = api.getTrackInfo(3135556)
        assertEquals("TT3135556", track.trackToken)
        assertEquals(2, host.requests.count { it.url.contains("deezer.getUserData") })
    }

    @Test
    fun `getUserData goes out with the null token the web player uses`() {
        val deezer = FakeDeezer(FakeDeezer.fakeMp3(100))
        val host = FakeHost(deezer::route)
        DeezerApi(host, "ARL").login()
        val first = host.requests.first()
        assertTrue(first.url, first.url.contains("api_token=null") && first.url.contains("method=deezer.getUserData"))
        assertEquals("POST", first.method)
        assertEquals("arl=ARL", first.headers["Cookie"])
    }

    @Test
    fun `a blank arl never reaches the network`() {
        val host = FakeHost { fail("no request expected"); throw IllegalStateException() }
        try {
            DeezerApi(host, " ").login()
            fail("expected DeezerAuthException")
        } catch (e: DeezerAuthException) {
            assertTrue(host.requests.isEmpty())
        }
    }

    @Test
    fun `gw errors come back as deezer's words`() {
        val host = FakeHost { FakeDeezer.ok("""{"error":{"DATA_ERROR":"song not found"},"results":[]}""") }
        val api = DeezerApi(host, "ARL")
        try {
            api.gw("song.getData", kotlinx.serialization.json.JsonObject(emptyMap()), token = "T")
            fail("expected DeezerApiException")
        } catch (e: DeezerApiException) {
            assertTrue(e.message!!, e.message!!.contains("song not found"))
        }
    }
}
