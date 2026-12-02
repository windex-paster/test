package com.mochyy.modules.deezer

import com.mochyy.mochymusic.module.HttpRequest
import com.mochyy.mochymusic.module.HttpResponse
import com.mochyy.mochymusic.module.ModuleHost
import com.mochyy.mochymusic.module.ModuleStorage
import java.io.File
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.io.path.createTempDirectory

/** A Mochy host whose network is a function: the module's every request goes through [routes]. */
class FakeHost(var routes: (HttpRequest) -> HttpResponse) : ModuleHost {
    val requests = ArrayList<HttpRequest>()
    val map = HashMap<String, String>()
    override val storage = object : ModuleStorage {
        override fun get(key: String) = map[key]
        override fun set(key: String, value: String?) {
            if (value == null) map.remove(key) else map[key] = value
        }
    }

    override fun http(request: HttpRequest): HttpResponse {
        requests += request
        return routes(request)
    }

    override fun log(message: String) = Unit
    override val folder: File = createTempDirectory("deezer").toFile()
}

/**
 * A fake Deezer: gw-light, media.deezer.com, the CDN and the public API, with the shapes the module
 * reads. The CDN serves [plain] encrypted the way Deezer's BF_CBC_STRIPE files are (every third
 * 2048-byte chunk, Blowfish-CBC, IV 0..7), written here independently of DeezerDecryptor's loop.
 */
class FakeDeezer(
    val plain: ByteArray,
    val trackId: Long = 3135556,
    var userId: Long = 1234,
    var plan: String = "Deezer Premium",
    var lossless: Boolean = false,
    var hq: Boolean = true,
    var streaming: Boolean = true,
    var format: String = "MP3_320",
    var fallbackId: Long? = null,
    var honorRange: Boolean = true,
    var csrfOnce: Boolean = false,
    var search: String = searchJson(3135556, "Harder, Better, Faster, Stronger", "Daft Punk", 224),
    var isrcAnswer: String = """{"error":{"type":"DataException","message":"no data","code":800}}""",
) {
    val cdnHits = ArrayList<String>()
    val mediaBodies = ArrayList<String>()
    val gwCookies = ArrayList<String>()

    /** the file as the CDN holds it: encrypted under the id of the copy that is served */
    val encrypted: ByteArray get() = stripeEncrypt(plain, DeezerDecryptor.deriveKey(fallbackId ?: trackId))

    fun route(request: HttpRequest): HttpResponse {
        val url = request.url
        return when {
            url.startsWith("https://www.deezer.com/ajax/gw-light.php") -> gw(request)
            url == "https://media.deezer.com/v1/get_url" -> media(request)
            url.startsWith("https://cdn.example.dzcdn.net/") -> cdn(request)
            url.startsWith("https://api.deezer.com/search") -> ok(search)
            url.startsWith("https://api.deezer.com/track/isrc:") -> ok(isrcAnswer)
            else -> HttpResponse(404, ByteArray(0))
        }
    }

    private fun gw(request: HttpRequest): HttpResponse {
        val method = Regex("method=([^&]+)").find(request.url)!!.groupValues[1]
        gwCookies += request.headers["Cookie"].orEmpty()
        return when (method) {
            "deezer.getUserData" -> ok(
                """{"error":[],"results":{"USER":{"USER_ID":$userId,"BLOG_NAME":"tester","OPTIONS":{"license_token":"LIC",
                   "web_streaming":$streaming,"web_hq":$hq,"web_lossless":$lossless}},"checkForm":"TOKEN1",
                   "SESSION_ID":"SID1","OFFER_NAME":"$plan","COUNTRY":"FR"}}"""
            )
            "song.getData" -> {
                if (csrfOnce) {
                    csrfOnce = false
                    return ok("""{"error":{"VALID_TOKEN_REQUIRED":"Invalid CSRF token"},"results":[]}""")
                }
                val fallback = fallbackId?.let { ""","FALLBACK":{"SNG_ID":"$it","SNG_TITLE":"x","TRACK_TOKEN":"TT$it","FILESIZE_MP3_320":"${plain.size}"}""" }.orEmpty()
                ok(
                    """{"error":[],"results":{"SNG_ID":"$trackId","SNG_TITLE":"Harder, Better, Faster, Stronger","ART_NAME":"Daft Punk",
                       "DURATION":"224","TRACK_TOKEN":"TT$trackId","FILESIZE_MP3_320":"${plain.size}","FILESIZE_FLAC":"${plain.size}"$fallback}}"""
                )
            }
            else -> ok("""{"error":{"METHOD":"unknown"},"results":[]}""")
        }
    }

    private fun media(request: HttpRequest): HttpResponse {
        val body = request.body!!.decodeToString()
        mediaBodies += body
        val token = Regex("\"track_tokens\":\\[\"([^\"]+)\"").find(body)!!.groupValues[1]
        val served = fallbackId ?: trackId
        if (token != "TT$served") return ok("""{"data":[{"errors":[{"code":2002,"message":"Invalid track token"}]}]}""")
        if (!body.contains("\"format\":\"$format\"")) {
            return ok("""{"data":[{"errors":[{"code":2000,"message":"Track token has no sufficient rights on requested media"}]}]}""")
        }
        return ok(
            """{"data":[{"media":[{"media_type":"FULL","cipher":{"type":"BF_CBC_STRIPE"},"format":"$format",
               "sources":[{"url":"https://cdn.example.dzcdn.net/media/1/abc","provider":"ak"}]}]}]}"""
        )
    }

    private fun cdn(request: HttpRequest): HttpResponse {
        val range = request.headers["Range"]
        cdnHits += range.orEmpty()
        val file = encrypted
        if (!honorRange || range == null) return HttpResponse(200, file)
        val (from, to) = Regex("bytes=(\\d+)-(\\d+)").find(range)!!.destructured
        val start = from.toInt()
        if (start >= file.size) return HttpResponse(416, ByteArray(0))
        val end = minOf(to.toInt(), file.size - 1)
        return HttpResponse(206, file.copyOfRange(start, end + 1), mapOf("content-range" to "bytes $start-$end/${file.size}"))
    }

    companion object {
        fun ok(text: String) = HttpResponse(200, text.toByteArray(), mapOf("content-type" to "application/json"))

        fun searchJson(id: Long, title: String, artist: String, duration: Int) =
            """{"data":[{"id":$id,"title":"$title","duration":$duration,"artist":{"id":27,"name":"$artist"},
               "album":{"id":302127,"title":"Discovery","cover_big":"https://e-cdns-images.dzcdn.net/x.jpg"}}],"total":1}"""

        /** Deezer's striping: of every three 2048-byte chunks the first is Blowfish-CBC, a short tail is plain */
        fun stripeEncrypt(plain: ByteArray, key: ByteArray): ByteArray {
            val out = plain.copyOf()
            var chunk = 0
            var pos = 0
            while (pos < out.size) {
                val len = minOf(2048, out.size - pos)
                if (chunk % 3 == 0 && len == 2048) {
                    val cipher = Cipher.getInstance("Blowfish/CBC/NoPadding")
                    cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "Blowfish"), IvParameterSpec(byteArrayOf(0, 1, 2, 3, 4, 5, 6, 7)))
                    System.arraycopy(cipher.doFinal(plain, pos, 2048), 0, out, pos, 2048)
                }
                pos += len
                chunk++
            }
            return out
        }

        /** an "mp3": an ID3 header then noise, [size] bytes */
        fun fakeMp3(size: Int): ByteArray = ByteArray(size) { i ->
            when (i) {
                0 -> 'I'.code.toByte(); 1 -> 'D'.code.toByte(); 2 -> '3'.code.toByte()
                else -> ((i * 31 + 7) xor (i ushr 3)).toByte()
            }
        }

        /** a "flac": fLaC + a STREAMINFO block saying 44.1 kHz, then noise */
        fun fakeFlac(size: Int): ByteArray {
            val b = fakeMp3(size)
            "fLaC".forEachIndexed { i, c -> b[i] = c.code.toByte() }
            // 44100 = 0x0AC44, 20 bits from byte 18
            b[18] = 0x0A; b[19] = 0xC4.toByte(); b[20] = 0x42
            return b
        }
    }
}
