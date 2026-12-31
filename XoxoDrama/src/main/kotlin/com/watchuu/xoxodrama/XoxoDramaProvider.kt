package com.watchuu.xoxodrama

import com.lagradost.cloudstream3.Episode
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
import com.lagradost.cloudstream3.newSubtitleFile
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.newTvSeriesSearchResponse
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.net.URI
import java.net.URLEncoder

/**
 * XOXOdrama (xoxodrama.com) - an adult short-drama site on Next.js.
 *
 *  - Home rows come from the encrypted API: drama/home -> hero + blocks (Hot Picks, Fresh Desires, ...).
 *  - Categories (/en/category/{slug}) and search (/en/search?keyword=) are server-rendered; the
 *    drama links sit in the HTML and their covers are embedded in the RSC payload.
 *  - drama/detail {slug} -> drama + episodes[{ep_num,title,duration,playable}].
 *  - drama/play {slug,ep} -> lines[{code,name,url}] (signed /api/drama/m3u8/... HLS playlists) + subtitles.
 * The encrypted API is handled by XoxoDramaApi.
 */
class XoxoDramaProvider : MainAPI() {
    override var mainUrl = XoxoDramaApi.BASE
    override var name = "XoxoDrama"
    override var lang = "en"
    override val hasMainPage = true
    override val hasQuickSearch = false
    override val supportedTypes = setOf(TvType.NSFW)

    override val mainPage = mainPageOf(
        "home:0" to "Hot Picks",
        "home:1" to "Fresh Desires",
        "home:2" to "Naughty Quickies",
        "home:3" to "Guilty Pleasures",
        "home:4" to "Binge After Dark",
        "cat:fantasy" to "Fantasy",
        "cat:western" to "Western",
        "cat:harem-chronicles" to "Harem Chronicles",
        "cat:time-travel" to "Time Travel",
        "cat:office-life" to "Office Life",
        "cat:ai-drama" to "AI Dramas",
    )

    private val homeTitles = listOf(
        "Hot Picks", "Fresh Desires", "Naughty Quickies", "Guilty Pleasures", "Binge After Dark",
    )

    @Volatile
    private var homeCache: Pair<Long, JSONObject>? = null

    private fun headers(): Map<String, String> = mapOf(
        "User-Agent" to XoxoDramaApi.UA,
        "Accept" to "text/html,application/xhtml+xml,application/json;q=0.9,*/*;q=0.8",
        "Referer" to "$mainUrl/",
    )

    private fun JSONObject.str(key: String): String = if (isNull(key)) "" else optString(key).trim()

    private fun JSONArray?.items(): List<JSONObject> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

    private fun dramaUrl(slug: String) = "$mainUrl/en/drama/$slug"

    private fun dramaFromJson(o: JSONObject): SearchResponse? {
        val slug = o.str("url_slug").ifBlank { o.str("slug") }
        val title = o.str("title")
        if (slug.isEmpty() || title.isEmpty()) return null
        val poster = o.str("cover").ifBlank { o.str("banner") }.ifBlank { null }
        return newTvSeriesSearchResponse(title, dramaUrl(slug), TvType.NSFW) {
            this.posterUrl = XoxoDramaPosters.address(poster)
        }
    }

    /** Covers in the Next.js RSC payload are escaped: \"href\":\"/drama/slug\",...,\"cover\":\"https://...\" */
    private fun rscCovers(html: String): Map<String, String> {
        val flat = html.replace("\\\"", "\"")
        val re = Regex("\"href\":\"/drama/([^\"]+)\"[^{}]*?\"cover\":\"([^\"]+)\"")
        return re.findAll(flat).associate { it.groupValues[1] to it.groupValues[2] }
    }

    private suspend fun homeData(): JSONObject? {
        val c = homeCache
        if (c != null && System.currentTimeMillis() - c.first < 180_000L) return c.second
        val r = XoxoDramaApi.call("drama/home", JSONObject().put("lang", "en")) ?: return null
        if (r.optString("status") != "y") return null
        val d = r.optJSONObject("data") ?: return null
        homeCache = System.currentTimeMillis() to d
        return d
    }

    private suspend fun homeRow(index: Int): List<SearchResponse> {
        val d = homeData() ?: return emptyList()
        val blocks = d.optJSONArray("blocks").items()
        if (blocks.isEmpty()) return emptyList()
        val wanted = homeTitles.getOrNull(index)
        val block = blocks.firstOrNull { it.str("title") == wanted } ?: blocks.getOrNull(index) ?: return emptyList()
        val out = mutableListOf<SearchResponse>()
        val seen = HashSet<String>()
        for (raw in block.optJSONArray("items").items()) {
            val o = raw.optJSONObject("drama") ?: raw
            val sr = dramaFromJson(o) ?: continue
            if (seen.add(sr.url)) out.add(sr)
        }
        return out
    }

    private suspend fun categoryRow(slug: String): List<SearchResponse> {
        val url = "$mainUrl/en/category/$slug"
        val html = app.get(url, headers = headers(), timeout = 30L).text
        val covers = rscCovers(html)
        val doc = Jsoup.parse(html, url)
        val out = mutableListOf<SearchResponse>()
        val seen = HashSet<String>()
        for (a in doc.select("a[href*=/drama/]")) {
            val href = a.attr("href")
            val rest = href.substringAfter("/drama/", "")
            val s = rest.substringBefore("/").substringBefore("?").substringBefore("#")
            if (s.isEmpty() || !seen.add(s)) continue
            val title = a.attr("title").trim()
                .ifBlank { a.selectFirst("img")?.attr("alt")?.trim().orEmpty() }
                .ifBlank { s.replace('-', ' ') }
            val poster = covers[s]?.takeIf { it.isNotBlank() }
            out.add(newTvSeriesSearchResponse(title, dramaUrl(s), TvType.NSFW) {
                this.posterUrl = XoxoDramaPosters.address(poster)
            })
        }
        return out
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        if (page > 1) return newHomePageResponse(request.name, emptyList(), false)
        val items = try {
            if (request.data.startsWith("home:")) homeRow(request.data.substringAfter("home:").toIntOrNull() ?: 0)
            else categoryRow(request.data.substringAfter("cat:"))
        } catch (e: Throwable) {
            emptyList()
        }
        return newHomePageResponse(request.name, items, false)
    }

    private suspend fun searchHtml(query: String): List<SearchResponse> {
        val enc = URLEncoder.encode(query, "UTF-8").replace("+", "%20")
        val url = "$mainUrl/en/search?keyword=$enc"
        val html = app.get(url, headers = headers(), timeout = 30L).text
        val covers = rscCovers(html)
        val doc = Jsoup.parse(html, url)
        val out = mutableListOf<SearchResponse>()
        val seen = HashSet<String>()
        fun add(slug: String, title: String, poster: String?, plot: String?) {
            if (slug.isEmpty() || !seen.add(slug)) return
            out.add(newTvSeriesSearchResponse(title.ifBlank { slug.replace('-', ' ') }, dramaUrl(slug), TvType.NSFW) {
                this.posterUrl = XoxoDramaPosters.address(poster?.takeIf { it.isNotBlank() } ?: covers[slug])
            })
        }
        // Each result is an <li> with a poster/title link and a synopsis <p>.
        for (li in doc.select("li")) {
            val a = li.selectFirst("a[href*=/drama/]") ?: continue
            val s = a.attr("href").substringAfter("/drama/", "").substringBefore("/").substringBefore("?")
            val title = li.selectFirst("h2")?.text()?.trim().orEmpty()
                .ifBlank { a.attr("title").trim() }
                .ifBlank { li.selectFirst("img")?.attr("alt")?.trim().orEmpty() }
            add(s, title, covers[s], li.selectFirst("p")?.text()?.trim())
        }
        if (out.isEmpty()) {
            for (a in doc.select("a[href*=/drama/]")) {
                val s = a.attr("href").substringAfter("/drama/", "").substringBefore("/").substringBefore("?")
                val title = a.attr("title").trim().ifBlank { a.selectFirst("img")?.attr("alt")?.trim().orEmpty() }
                add(s, title, covers[s], null)
            }
        }
        return out
    }

    private suspend fun searchSuggest(query: String): List<SearchResponse> {
        val r = XoxoDramaApi.call(
            "drama/suggest", JSONObject().put("q", query).put("lang", "en")
        ) ?: return emptyList()
        val arr = r.optJSONObject("data")?.optJSONArray("dramas") ?: return emptyList()
        return arr.items().mapNotNull { dramaFromJson(it) }
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        return try {
            val items = searchHtml(q)
            if (items.isNotEmpty()) items else searchSuggest(q)
        } catch (e: Throwable) {
            try {
                searchSuggest(q)
            } catch (_: Throwable) {
                emptyList()
            }
        }
    }

    override suspend fun load(url: String): LoadResponse {
        val slug = url.substringAfter("/drama/", url).substringBefore("/").substringBefore("?").substringBefore("#").trim('/')
        val resp = XoxoDramaApi.call(
            "drama/detail", JSONObject().put("slug", slug).put("lang", "en")
        )
        val data = resp?.takeIf { it.optString("status") == "y" }?.optJSONObject("data")
        if (data != null) {
            val dr = data.optJSONObject("drama") ?: JSONObject()
            val title = dr.str("title").ifBlank { slug.replace('-', ' ') }
            val poster = dr.str("cover").ifBlank { dr.str("banner") }.ifBlank { null }
            val plot = dr.str("synopsis").ifBlank { null }
            val tags = mutableListOf<String>()
            dr.optJSONArray("tags")?.let { t ->
                for (i in 0 until t.length()) t.optString(i).trim().takeIf { it.isNotEmpty() }?.let { tags.add(it) }
            }
            dr.optJSONArray("categories")?.items()?.forEach { c ->
                c.str("name").takeIf { it.isNotEmpty() }?.let { tags.add(it) }
            }
            val episodes = mutableListOf<Episode>()
            data.optJSONArray("episodes")?.items()?.forEachIndexed { idx, e ->
                val epNum = e.optInt("ep_num", idx + 1).let { if (it > 0) it else idx + 1 }
                if (!e.optBoolean("playable", true)) return@forEachIndexed
                val epTitle = e.str("title")
                val payload = JSONObject().put("slug", slug).put("ep", epNum).toString()
                episodes.add(newEpisode(payload) {
                    this.name = if (epTitle.isNotBlank()) "EP $epNum: $epTitle" else "Episode $epNum"
                    this.season = 1
                    this.episode = epNum
                    this.posterUrl = XoxoDramaPosters.address(poster)
                })
            }
            if (episodes.isEmpty()) {
                val total = dr.optInt("total_eps", 0)
                for (n in 1..maxOf(total, 1)) {
                    val payload = JSONObject().put("slug", slug).put("ep", n).toString()
                    episodes.add(newEpisode(payload) {
                        this.name = "Episode $n"
                        this.season = 1
                        this.episode = n
                        this.posterUrl = XoxoDramaPosters.address(poster)
                    })
                }
            }
            return newTvSeriesLoadResponse(title, dramaUrl(slug), TvType.NSFW, episodes) {
                this.posterUrl = XoxoDramaPosters.address(poster)
                this.plot = plot
                this.tags = tags.distinct().take(14)
            }
        }

        // Fallback: read what the server-rendered page exposes.
        val html = app.get(dramaUrl(slug), headers = headers(), timeout = 30L).text
        val doc = Jsoup.parse(html, dramaUrl(slug))
        val title = doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim().orEmpty()
            .ifBlank { doc.selectFirst("h1")?.text()?.trim().orEmpty() }
            .ifBlank { slug.replace('-', ' ') }
        val poster = doc.selectFirst("meta[property=og:image]")?.attr("content")?.trim()?.takeIf { it.isNotBlank() }
        val plot = doc.selectFirst("meta[name=description]")?.attr("content")?.trim()?.takeIf { it.isNotBlank() }
        val nums = Regex("\"ep_num\"\\s*:\\s*(\\d+)").findAll(html.replace("\\\"", "\""))
            .mapNotNull { it.groupValues[1].toIntOrNull() }.distinct().sorted().toList()
        val list = nums.ifEmpty { listOf(1) }
        val episodes = list.map { n ->
            val payload = JSONObject().put("slug", slug).put("ep", n).toString()
            newEpisode(payload) {
                this.name = "Episode $n"
                this.season = 1
                this.episode = n
                this.posterUrl = XoxoDramaPosters.address(poster)
            }
        }
        return newTvSeriesLoadResponse(title, dramaUrl(slug), TvType.NSFW, episodes) {
            this.posterUrl = XoxoDramaPosters.address(poster)
            this.plot = plot
        }
    }

    private fun playUrl(raw: String): String? {
        val u = raw.trim()
        if (u.isEmpty()) return null
        val uri = runCatching { URI(u) }.getOrNull()
        val path = if (u.startsWith("/")) u.substringBefore("?").substringBefore("#") else uri?.path ?: ""
        if (path.startsWith("/m3f/") || path.startsWith("/m3m/")) return null
        val prefix = path.startsWith("/m3c/") || path.startsWith("/m3v/") || path.startsWith("/api/drama/m3u8/")
        if (prefix) {
            val q = if (u.startsWith("/")) {
                val s = u.substringBefore("#")
                if (s.contains("?")) "?" + s.substringAfter("?") else ""
            } else {
                uri?.rawQuery?.let { "?$it" } ?: ""
            }
            return mainUrl + path + q
        }
        return if (u.startsWith("http://") || u.startsWith("https://")) u else null
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean = com.watchuu.common.WatchuuLinks.process(data, subtitleCallback, callback) { cb ->
        val o = runCatching { JSONObject(data) }.getOrNull() ?: return@process false
        val slug = o.str("slug")
        val ep = o.optInt("ep", 1).coerceAtLeast(1)
        if (slug.isEmpty()) return@process false
        val r = XoxoDramaApi.call(
            "drama/play", JSONObject().put("slug", slug).put("ep", ep).put("lang", "en")
        ) ?: return@process false
        val d = r.takeIf { it.optString("status") == "y" }?.optJSONObject("data") ?: return@process false

        d.optJSONArray("subtitles")?.items()?.forEach { s ->
            val raw = s.str("url").ifBlank { s.str("srt_url") }
            if (raw.isNotEmpty()) {
                val full = if (raw.startsWith("http")) raw else mainUrl + (if (raw.startsWith("/")) raw else "/$raw")
                val label = s.str("label").ifBlank { s.str("lang") }.ifBlank { "English" }
                subtitleCallback.invoke(newSubtitleFile(label, full))
            }
        }

        var emitted = false
        d.optJSONArray("lines")?.items()?.forEachIndexed { idx, line ->
            val url = playUrl(line.str("url")) ?: return@forEachIndexed
            val lineName = line.str("name").ifBlank { "Line ${idx + 1}" }
            val type = if (url.contains(".m3u8", true)) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
            cb.invoke(
                newExtractorLink(name, "$name $lineName", url, type) {
                    this.quality = Qualities.Unknown.value
                    this.referer = "$mainUrl/"
                    this.headers = mapOf("User-Agent" to XoxoDramaApi.UA, "Referer" to "$mainUrl/")
                }
            )
            emitted = true
        }
        emitted
    }
}
