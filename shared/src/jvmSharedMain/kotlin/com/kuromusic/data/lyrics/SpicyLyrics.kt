package com.kuromusic.data.lyrics

import com.kuromusic.data.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Spicy Lyrics' community database, word by word.
 *
 * Ported from Spicy Lyrics Mobile (AGPLv3, https://github.com/spicylyrics/mobile). The API is keyed
 * by Spotify track id, so a song is first matched on Spotify's anonymous web-player search and then
 * asked for. The answer is rewritten as Apple-style TTML and handed to [TtmlLyrics], so it is drawn
 * by the same lyrics screen as every other source; only the timing comes from Spicy.
 *
 * Needs a publishable client key (`sl_pk_...`), supplied at build time as SPICY_LYRICS_CLIENT_KEY and
 * set on [clientKey] when the app starts. Without it this source answers nothing, instantly.
 */
object SpicyLyrics {

    /** Set once at startup from the build's key. Blank disables the source. */
    @Volatile var clientKey: String = ""

    private const val API = "https://api.spicylyrics.org/v1/lyrics"

    /** After a refusal (rate limit, outage) the API is left alone for a while. */
    @Volatile private var restUntilMs = 0L

    private val client by lazy {
        Http.client.newBuilder()
            .callTimeout(12, TimeUnit.SECONDS)
            .connectTimeout(4, TimeUnit.SECONDS)
            .build()
    }

    suspend fun lyrics(
        title: String,
        artist: String,
        durationMs: Long,
        album: String? = null,
    ): List<LyricLine>? = withContext(Dispatchers.IO) {
        val key = clientKey.trim()
        if (key.isEmpty() || System.currentTimeMillis() < restUntilMs) return@withContext null
        val ids = runCatching { Spotify.match(title, artist, album.orEmpty(), durationMs) }
            .getOrNull().orEmpty()
        if (ids.isEmpty()) return@withContext null
        // The best id first; a later one only when that one has nothing.
        var fallback: List<LyricLine>? = null
        for (id in ids) {
            val lines = fetchId(id, key) ?: continue
            // A word-timed answer wins at once; a line-timed one is kept in case a later id has better.
            if (lines.any { it.words.isNotEmpty() }) return@withContext lines
            if (fallback == null) fallback = lines
        }
        fallback
    }

    private fun fetchId(id: String, key: String): List<LyricLine>? {
        val url = API.toHttpUrl().newBuilder().addPathSegment(id).build()
        val request = Request.Builder().url(url)
            .header("User-Agent", LYRICS_AGENT)
            .header("Authorization", "Bearer $key")
            .build()
        return try {
            client.newCall(request).execute().use { response ->
                when {
                    response.code == 404 -> null
                    response.isSuccessful -> parse(response.body?.string().orEmpty())
                    else -> {
                        if (response.code in REFUSED) {
                            val wait = response.header("Retry-After")?.toLongOrNull()?.times(1000) ?: 60_000L
                            restUntilMs = System.currentTimeMillis() + wait.coerceIn(10_000L, 600_000L)
                        }
                        null
                    }
                }
            }
        } catch (e: java.io.IOException) {
            restUntilMs = System.currentTimeMillis() + 20_000L
            null
        } catch (e: Exception) {
            null
        }
    }

    private val REFUSED = setOf(403, 408, 425, 429, 500, 502, 503, 504)

    /** The API's answer as lyric lines, or null when it has nothing usable. */
    fun parse(json: String): List<LyricLine>? {
        val root = runCatching { lyricsJson.parseToJsonElement(json).jsonObject }.getOrNull() ?: return null
        if (root["Status"].int() != 200) return null
        val body = root["Body"] as? JsonObject ?: return null
        val content = body["Content"] as? JsonArray
        val ttml = content?.let { Ttml.convert(body, it) }
        if (ttml != null) TtmlLyrics.parse(ttml).takeIf { it.isNotEmpty() }?.let { return it }
        // Static lyrics: no timing, one line each, stamped zero like every unsynced source here.
        val lines = (body["Lines"] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.str("Text")?.trim() }
            ?.filter { it.isNotEmpty() }.orEmpty()
        return lines.map { LyricLine(timeMs = 0, text = it) }.takeIf { it.isNotEmpty() }
    }

    // ---------------------------------------------------------------- Spotify

    /** Spotify's anonymous web-player search, only to learn a song's track id. Fails soft. */
    private object Spotify {
        private const val BOOTSTRAP = "https://open.spotify.com/embed/track/4uLU6hMCjMI75M1A2tKUQC"
        private const val PATHFINDER = "https://api-partner.spotify.com/pathfinder/v1/query"

        // A persisted-query hash is not stable API: when Spotify rotates it the search stops
        // answering and this source quietly goes silent until it is refreshed.
        private const val SEARCH_HASH = "eff59fa0a3d026b88b56fddbcf4bdfa16a186b8175a5c1a358c072e053c2e5b0"

        private data class Session(val token: String, val expiresMs: Long)
        private data class Candidate(val id: String, val title: String, val artists: List<String>, val durationMs: Long)

        @Volatile private var session: Session? = null
        private val mutex = Mutex()
        private val memo = ConcurrentHashMap<String, List<String>>()
        private val nextData = Regex(
            """<script[^>]*id=["']__NEXT_DATA__["'][^>]*>(.*?)</script>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )

        suspend fun match(title: String, artist: String, album: String, durationMs: Long): List<String> {
            val t = title.forLyricsSearch()
            val a = artist.artistForLyricsSearch()
            val memoKey = "$t|$a|${durationMs / 2000}"
            memo[memoKey]?.let { return it }
            val queries = linkedSetOf("$t $a".trim(), "$t $album".trim()).filter { it.isNotBlank() }
            val found = LinkedHashMap<String, Candidate>()
            for (q in queries) {
                runCatching { search(q) }.getOrNull()?.forEach { found.putIfAbsent(it.id, it) }
                if (found.values.any { score(t, a, durationMs, it) >= STRONG }) break
            }
            val ranked = found.values
                .map { it to score(t, a, durationMs, it) }
                .filter { it.second >= MIN }
                .sortedByDescending { it.second }
                .take(3)
                .map { it.first.id }
            if (ranked.isNotEmpty()) memo[memoKey] = ranked
            return ranked
        }

        private const val STRONG = 80
        private const val MIN = 55

        private fun norm(s: String) = s.lowercase(Locale.ROOT)
            .replace(Regex("""[\(\[].*?[\)\]]"""), " ")
            .replace(Regex("""[^\p{L}\p{N}]+"""), " ").trim()

        private fun score(title: String, artist: String, durationMs: Long, c: Candidate): Int {
            var s = 0
            val wantT = norm(title)
            val gotT = norm(c.title)
            s += when {
                wantT.isEmpty() || gotT.isEmpty() -> 0
                wantT == gotT -> 50
                gotT.startsWith(wantT) || wantT.startsWith(gotT) -> 30
                else -> -40
            }
            val wantA = norm(artist)
            if (wantA.isNotEmpty() && c.artists.any { val n = norm(it); n.isNotEmpty() && (wantA.contains(n) || n.contains(wantA)) }) s += 30
            else s -= 20
            if (durationMs > 0 && c.durationMs > 0) {
                val d = abs(durationMs - c.durationMs)
                s += when {
                    d <= 2_000 -> 25
                    d <= 5_000 -> 10
                    d <= 12_000 -> -10
                    else -> -40
                }
            }
            return s
        }

        private suspend fun token(force: Boolean = false): String {
            val now = System.currentTimeMillis()
            if (!force) session?.takeIf { it.expiresMs - 60_000 > now }?.let { return it.token }
            return mutex.withLock {
                val again = System.currentTimeMillis()
                session?.takeIf { !force && it.expiresMs - 60_000 > again }?.let { return@withLock it.token }
                val html = withContext(Dispatchers.IO) {
                    client.newCall(Request.Builder().url(BOOTSTRAP).header("User-Agent", BROWSER).build())
                        .execute().use { if (it.isSuccessful) it.body?.string() else null }
                } ?: error("spotify bootstrap")
                val raw = nextData.find(html)?.groupValues?.get(1) ?: error("spotify page changed")
                val s = lyricsJson.parseToJsonElement(raw).jsonObject
                    .path("props", "pageProps", "state", "settings", "session") ?: error("spotify session shape")
                val tok = s.str("accessToken") ?: error("spotify token")
                val exp = (s["accessTokenExpirationTimestampMs"] as? JsonPrimitive)?.doubleOrNull?.toLong()
                    ?: (now + 30 * 60_000L)
                session = Session(tok, exp)
                tok
            }
        }

        private suspend fun search(query: String): List<Candidate> {
            var tok = token()
            repeat(2) { attempt ->
                val variables = """{"searchTerm":${JsonPrimitive(query)},"offset":0,"limit":20,"numberOfTopResults":5,""" +
                    """"includeAudiobooks":false,"includePreReleases":true,"includeAlbumPreReleases":false,""" +
                    """"includeAuthors":false,"includeEpisodeContentRatingsV2":false}"""
                val extensions = """{"persistedQuery":{"version":1,"sha256Hash":"$SEARCH_HASH"}}"""
                val url = PATHFINDER.toHttpUrl().newBuilder()
                    .addQueryParameter("operationName", "searchDesktop")
                    .addQueryParameter("variables", variables)
                    .addQueryParameter("extensions", extensions)
                    .build()
                val (code, body) = withContext(Dispatchers.IO) {
                    client.newCall(
                        Request.Builder().url(url)
                            .header("Authorization", "Bearer $tok")
                            .header("app-platform", "WebPlayer")
                            .header("User-Agent", BROWSER)
                            .build(),
                    ).execute().use { it.code to it.body?.string().orEmpty() }
                }
                if (code == 401 && attempt == 0) {
                    tok = token(force = true)
                    return@repeat
                }
                if (code !in 200..299) error("spotify search $code")
                return parseSearch(body)
            }
            return emptyList()
        }

        private fun parseSearch(json: String): List<Candidate> {
            val root = lyricsJson.parseToJsonElement(json).jsonObject
            val items = (root.path("data", "searchV2", "tracksV2")?.get("items") as? JsonArray)
                ?: error("spotify search shape")
            return items.mapNotNull { item ->
                val data = (item as? JsonObject)?.path("item", "data") ?: return@mapNotNull null
                val uri = data.str("uri") ?: return@mapNotNull null
                val id = data.str("id") ?: uri.substringAfterLast(':')
                val name = data.str("name") ?: return@mapNotNull null
                val dur = (data.path("duration")?.get("totalMilliseconds") as? JsonPrimitive)?.doubleOrNull?.toLong()
                    ?: return@mapNotNull null
                val artists = (data.path("artists")?.get("items") as? JsonArray)
                    ?.mapNotNull { (it as? JsonObject)?.path("profile")?.str("name") }.orEmpty()
                if (artists.isEmpty() || id.length != 22) return@mapNotNull null
                Candidate(id, name, artists, dur)
            }
        }

        private const val BROWSER =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"
    }

    // ------------------------------------------------------- API -> TTML

    /** Rewrites the API's Content as Apple-style TTML, which [TtmlLyrics] already reads. */
    internal object Ttml {
        fun convert(body: JsonObject, content: JsonArray): String? {
            val items = content.mapNotNull { it as? JsonObject }
            val defaultAgent = items.firstNotNullOfOrNull { it.str("Agent") ?: (it["Lead"] as? JsonObject)?.str("Agent") }
            var wordTimed = false
            val paragraphs = ArrayList<String>()
            for (item in items) {
                if (item.str("Type").equals("Interlude", ignoreCase = true)) continue
                val lead = item["Lead"] as? JsonObject
                val agent = item.str("Agent") ?: lead?.str("Agent")
                val opposite = (item["OppositeAligned"] as? JsonPrimitive)?.booleanOrNull
                    ?: (agent != null && defaultAgent != null && agent != defaultAgent)
                val key = "L${paragraphs.size + 1}"
                if (lead == null) {
                    linePara(key, item, agent, opposite)?.let(paragraphs::add)
                    continue
                }
                wordTimed = true
                wordPara(key, item, lead, item["Background"] as? JsonArray, agent, opposite)?.let(paragraphs::add)
            }
            if (paragraphs.isEmpty()) return null
            val writers = (body["SongWriters"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
                .joinToString("") { "<songwriter>${xml(it)}</songwriter>" }
            return """<?xml version="1.0" encoding="UTF-8"?><tt xmlns="http://www.w3.org/ns/ttml" xmlns:ttm="http://www.w3.org/ns/ttml#metadata" xmlns:itunes="http://music.apple.com/lyric-ttml-internal" itunes:timing="${if (wordTimed) "Word" else "Line"}"><head><metadata><iTunesMetadata xmlns="http://music.apple.com/lyric-ttml-internal"><songwriters>$writers</songwriters></iTunesMetadata></metadata></head><body><div>${paragraphs.joinToString("")}</div></body></tt>"""
        }

        private fun linePara(key: String, item: JsonObject, agent: String?, opposite: Boolean): String? {
            val text = item.str("Text")?.takeIf { it.isNotBlank() } ?: return null
            val start = item.num("StartTime") ?: return null
            val end = item.num("EndTime") ?: return null
            return "<p begin=\"${sec(start)}\" end=\"${sec(end)}\" itunes:key=\"$key\"${agentAttr(agent)}>${xml(text)}${translation(item)}</p>"
        }

        private class Span(val text: String, val start: Double, val end: Double, val attached: Boolean) {
            fun render() = "<span begin=\"${sec(start)}\" end=\"${sec(end)}\">${if (!attached) " " else ""}${xml(text)}</span>"
        }

        private fun spans(array: JsonArray?): List<Span> = array?.mapIndexedNotNull { i, el ->
            val w = el as? JsonObject ?: return@mapIndexedNotNull null
            val text = w.str("Text") ?: return@mapIndexedNotNull null
            val start = w.num("StartTime") ?: return@mapIndexedNotNull null
            val end = w.num("EndTime") ?: return@mapIndexedNotNull null
            // Spicy marks whether a syllable joins the NEXT one; TTML spaces before the current span.
            val attached = i > 0 && ((array[i - 1] as? JsonObject)?.get("IsPartOfWord") as? JsonPrimitive)?.booleanOrNull == true
            Span(text, start, end, attached)
        }.orEmpty()

        private fun wordPara(key: String, item: JsonObject, lead: JsonObject, bgs: JsonArray?, agent: String?, opposite: Boolean): String? {
            val leadSpans = spans(lead["Syllables"] as? JsonArray)
            val groups = bgs?.mapNotNull { (it as? JsonObject) }?.mapNotNull { g ->
                spans(g["Syllables"] as? JsonArray).takeIf { it.isNotEmpty() }?.let { it to translation(g) }
            }.orEmpty()
            if (leadSpans.isEmpty() && groups.isEmpty()) return null
            val all = leadSpans + groups.flatMap { it.first }
            val start = lead.num("StartTime") ?: all.minOf { it.start }
            val end = lead.num("EndTime") ?: all.maxOf { it.end }
            val bg = groups.joinToString("") { (g, tr) -> "<span ttm:role=\"x-bg\">${g.joinToString("") { it.render() }}$tr</span>" }
            return "<p begin=\"${sec(start)}\" end=\"${sec(end)}\" itunes:key=\"$key\"${agentAttr(agent)}>${leadSpans.joinToString("") { it.render() }}$bg${translation(lead).ifEmpty { translation(item) }}</p>"
        }

        private fun translation(src: JsonObject): String =
            src.str("TranslatedText")?.trim()?.takeIf { it.isNotEmpty() }
                ?.let { "<span ttm:role=\"x-translation\">${xml(it)}</span>" }.orEmpty()

        private fun agentAttr(agent: String?) = agent?.let { " ttm:agent=\"${xml(it)}\"" }.orEmpty()
        private fun sec(v: Double) = "${"%.3f".format(Locale.ROOT, v)}s"
        private fun xml(v: String) = v.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            .replace("\"", "&quot;").replace("'", "&apos;")
    }
}

// ---------------------------------------------------------------- helpers

private fun JsonElement?.int(): Int? = (this as? JsonPrimitive)?.intOrNull
private fun JsonObject.str(name: String): String? =
    (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotBlank() }
private fun JsonObject.num(name: String): Double? = (this[name] as? JsonPrimitive)?.doubleOrNull
private fun JsonObject.path(vararg keys: String): JsonObject? {
    var cur: JsonObject = this
    for (k in keys) cur = cur[k] as? JsonObject ?: return null
    return cur
}
