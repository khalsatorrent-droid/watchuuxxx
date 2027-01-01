package com.watchuu.kiss18

import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.newTvSeriesSearchResponse
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import com.watchuu.common.WatchuuLinks
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * Kiss18 (kiss18.vip) - adult short dramas.
 *
 *  - /catalogue-browse.mjs holds every story with its episodes as one JSON object (10 MB, 1 MB on the wire).
 *    It is read one story at a time and only the little that is shown is kept.
 *  - Each episode names a "playback chunk"; /playback/{chunk}.json has the streams of that story's episodes,
 *    found by the episode's id. Nearly all are plain HLS playlists on the site's own CDN.
 */
class Kiss18Provider : MainAPI() {
    override var mainUrl = "https://kiss18.vip"
    override var name = "Kiss18"
    override var lang = "en"
    override val hasMainPage = true
    override val hasQuickSearch = false
    override val supportedTypes = setOf(TvType.NSFW)

    override val mainPage = mainPageOf(
        "new" to "Newest",
        "/collections/featured" to "Featured",
        "/genres/mafia-romance" to "Mafia Romance",
        "/collections/short-films" to "Short Films",
        "all" to "All Stories",
    )

    /** [episodes]: number, id and playback chunk of every episode that can be played. */
    private class Story(
        val slugs: List<String>, val title: String, val cover: String?, val plot: String?, val added: Double,
        val clip: Boolean, val episodes: List<Triple<Int, String, String>>,
    )

    private val lock = Mutex()
    @Volatile private var stories: List<Story> = emptyList()
    @Volatile private var readAt = 0L

    private val headers = mapOf("User-Agent" to UA, "Referer" to "https://kiss18.vip/")

    // ------------------------------------------------------------------ catalogue

    private suspend fun catalogue(): List<Story> {
        fun fresh() = stories.takeIf { it.isNotEmpty() && System.currentTimeMillis() - readAt < KEEP_MS }
        fresh()?.let { return it }
        return lock.withLock {
            fresh()?.let { return@withLock it }
            val read = runCatching {
                // (.text refuses a page this long)
                parse(app.get("$mainUrl/catalogue-browse.mjs", headers = headers, timeout = 60L).body.string())
            }.getOrDefault(emptyList())
            if (read.isNotEmpty()) {
                stories = read
                readAt = System.currentTimeMillis()
            }
            stories
        }
    }

    private fun parse(text: String): List<Story> {
        val out = ArrayList<Story>(800)
        var i = text.indexOf("\"items\":[")
        if (i < 0) return out
        i += 9
        while (i < text.length && text[i] != ']') {
            if (text[i] != '{') { i++; continue }
            val end = objectEnd(text, i)
            if (end < 0) break
            runCatching { story(JSONObject(text.substring(i, end))) }.getOrNull()?.let { out.add(it) }
            i = end
        }
        // the same story is sometimes there twice, from two sources: the fuller one is shown
        return out.groupBy { it.title.lowercase() }.values.map { same ->
            val best = same.maxByOrNull { it.episodes.size }!!
            if (same.size == 1) best
            else Story((best.slugs + same.flatMap { it.slugs }).distinct(), best.title, best.cover, best.plot, same.maxOf { it.added }, best.clip, best.episodes)
        }.sortedByDescending { it.added }
    }

    /** Where the JSON object that starts at [start] ends (the place after its last bracket). */
    private fun objectEnd(t: String, start: Int): Int {
        var depth = 0
        var quoted = false
        var i = start
        while (i < t.length) {
            val c = t[i]
            if (quoted) {
                if (c == '\\') i++ else if (c == '"') quoted = false
            } else when (c) {
                '"' -> quoted = true
                '{' -> depth++
                '}' -> if (--depth == 0) return i + 1
            }
            i++
        }
        return -1
    }

    private fun JSONObject.str(key: String): String = if (isNull(key)) "" else optString(key).trim()
    private fun JSONArray?.objects(): List<JSONObject> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

    private fun story(o: JSONObject): Story? {
        val title = o.str("title")
        val slug = o.str("public_slug")
        val category = o.str("category")
        if (title.isEmpty() || slug.isEmpty() || category == "Test media") return null
        val chunks = HashMap<String, String>() // one text for all episodes that share a chunk
        val episodes = o.optJSONArray("episodes").objects().mapNotNull { e ->
            val chunk = e.str("playbackChunk")
            // "chartdrama" alone goes through a look-up of the site that only answers with an error
            val sources = e.optJSONArray("sources").objects().map { it.str("source") }
            if (!e.optBoolean("playable") || chunk.isEmpty() || sources.all { it == "chartdrama" }) null
            else Triple(e.optInt("ordinal", 1), e.str("id"), chunks.getOrPut(chunk) { chunk })
        }.distinctBy { it.first }.sortedBy { it.first }
        if (episodes.isEmpty()) return null
        val cover = o.str("cover").takeIf { it.isNotEmpty() && !it.endsWith(".svg") }?.let { if (it.startsWith("/")) mainUrl + it else it }
        val aliases = o.optJSONArray("public_slug_aliases")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
        return Story(
            listOf(slug) + aliases.filter { it.isNotBlank() }, title, cover, o.str("synopsis").ifEmpty { null },
            o.optDouble("catalogue_added_at", 0.0).takeIf { !it.isNaN() } ?: 0.0, category == "Standalone clip", episodes,
        )
    }

    private fun Story.card(): SearchResponse =
        newTvSeriesSearchResponse(title, "$mainUrl/title/${slugs.first()}", TvType.NSFW) { this.posterUrl = cover }

    // ------------------------------------------------------------------ home, search

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val all = catalogue()
        if (request.data.startsWith("/")) {
            val bySlug = HashMap<String, Story>()
            all.forEach { s -> s.slugs.forEach { bySlug.putIfAbsent(it, s) } }
            val html = if (page > 1) "" else app.get(mainUrl + request.data, headers = headers, timeout = 30L).text
            val list = Regex("href=\"/title/([^\"/?#]+)\"").findAll(html).mapNotNull { bySlug[it.groupValues[1]] }.distinct().toList()
            return newHomePageResponse(request.name, list.map { it.card() }, false)
        }
        val list = if (request.data == "all") all.sortedBy { it.title.lowercase() } else all
        val from = (page - 1) * PAGE
        return newHomePageResponse(request.name, list.drop(from).take(PAGE).map { it.card() }, list.size > from + PAGE)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val words = query.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        fun has(text: String?) = text != null && text.lowercase().replace("'", "").let { t -> words.all { it in t } }
        val (byTitle, rest) = catalogue().partition { has(it.title) || has(it.title.replace("'", " ")) }
        return (byTitle + rest.filter { has(it.plot) }).take(60).map { it.card() }
    }

    // ------------------------------------------------------------------ one story

    override suspend fun load(url: String): LoadResponse? {
        val slug = url.substringAfter("/title/").substringBefore("/").substringBefore("?").substringBefore("#")
        val s = catalogue().firstOrNull { slug in it.slugs } ?: return null
        val page = "$mainUrl/title/${s.slugs.first()}"
        fun data(e: Triple<Int, String, String>) = JSONObject().put("id", e.second).put("chunk", e.third).toString()
        if (s.clip && s.episodes.size == 1) return newMovieLoadResponse(s.title, page, TvType.NSFW, data(s.episodes.first())) {
            this.posterUrl = s.cover
            this.plot = s.plot
        }
        return newTvSeriesLoadResponse(s.title, page, TvType.NSFW, s.episodes.map { e ->
            newEpisode(data(e)) {
                this.name = "Episode ${e.first}"
                this.season = 1
                this.episode = e.first
                this.posterUrl = s.cover
            }
        }) {
            this.posterUrl = s.cover
            this.plot = s.plot
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean = WatchuuLinks.process(data, subtitleCallback, callback) { cb ->
        val o = runCatching { JSONObject(data) }.getOrNull() ?: return@process false
        val id = o.str("id")
        val playback = runCatching {
            JSONObject(app.get("$mainUrl/playback/${o.str("chunk")}.json", headers = headers, timeout = 30L).text).optJSONObject("playback")
        }.getOrNull() ?: return@process false
        val urls = LinkedHashSet<String>()
        for (key in playback.keys()) {
            val p = playback.optJSONObject(key) ?: continue
            if (p.str("episodeId") != id) continue
            val url = p.str("url").ifEmpty {
                if (p.optBoolean("gateway") && p.optJSONObject("resolver") == null)
                    "$mainUrl/api/media?candidate=" + URLEncoder.encode(p.str("candidateId"), "UTF-8") else ""
            }
            if (url.startsWith("http")) urls.add(url)
        }
        urls.forEachIndexed { n, url ->
            cb.invoke(
                newExtractorLink(name, if (n == 0) name else "$name ${n + 1}", url, if (url.contains(".mp4")) ExtractorLinkType.VIDEO else ExtractorLinkType.M3U8) {
                    this.quality = Qualities.Unknown.value
                    this.referer = "$mainUrl/"
                    this.headers = mapOf("User-Agent" to UA)
                }
            )
        }
        urls.isNotEmpty()
    }

    private companion object {
        const val PAGE = 40
        const val KEEP_MS = 3 * 60 * 60_000L
        const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/137.0.0.0 Safari/537.36"
    }
}
