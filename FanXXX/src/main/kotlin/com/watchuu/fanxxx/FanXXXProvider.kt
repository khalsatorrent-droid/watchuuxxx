package com.watchuu.fanxxx

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import kotlinx.coroutines.CancellationException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Element

class FanXXXProvider : MainAPI() {
    override var mainUrl = "https://fanxxx.org"
    override var name = "FanXXX"
    override var lang = "en"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.NSFW)

    override val mainPage = mainPageOf(
        "" to "Latest",
        "category/china-av" to "China AV",
        "category/chinese-av" to "Chinese AV",
    )

    private fun userAgent(): String = UA

    private suspend fun fetch(url: String): String? = runCatching {
        app.get(url, headers = mapOf(
            "User-Agent" to userAgent(),
            "Referer" to "$mainUrl/",
            "Accept" to "text/html,application/xhtml+xml,*/*;q=0.8"
        ), timeout = 30L).text
    }.getOrNull()

    private fun pageUrl(page: Int, path: String): String {
        val base = "$mainUrl/${path.trim('/')}".trimEnd('/')
        return if (page <= 1) "$base/" else "$base/page/$page/"
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val html = fetch(pageUrl(page, request.data)) ?: return newHomePageResponse(request.name, emptyList(), false)
        val items = cards(Jsoup.parse(html))
        return newHomePageResponse(request.name, items, hasNext = items.isNotEmpty())
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val q = java.net.URLEncoder.encode(query.trim(), "UTF-8").replace("+", "%20")
        if (q.isBlank()) return emptyList()
        val first = fetch("$mainUrl/?s=$q")?.let { Jsoup.parse(it) }?.let { cards(it) }.orEmpty()
        if (first.isEmpty()) return first
        val second = fetch("$mainUrl/page/2/?s=$q")?.let { Jsoup.parse(it) }?.let { cards(it) }.orEmpty()
        return (first + second).distinctBy { it.url }
    }

    private fun cards(doc: org.jsoup.nodes.Document): List<SearchResponse> =
        doc.select("article.thumb-block, article.video-preview-item, div.thumb-block")
            .mapNotNull { it.toSearchResult() }
            .distinctBy { it.url }

    private fun Element.toSearchResult(): SearchResponse? {
        val a = selectFirst("a[href]") ?: return null
        val href = a.attr("href").trim()
        if (href.isBlank() || href.contains("?s=") || href.contains("/page/")
            || href.contains("/categories") || href.contains("/actors")) return null
        if (!href.contains("fanxxx.org")) return null

        val title = a.attr("title").trim().ifBlank { null }
            ?: selectFirst(".title, h2, h3")?.text()?.trim()?.ifBlank { null }
            ?: selectFirst("img[alt]")?.attr("alt")?.trim()?.ifBlank { null }
            ?: return null
        if (title.startsWith("All actors") || title.startsWith("Permalink to All")) return null

        val poster = selectFirst("img[data-src]")?.attr("data-src")?.trim()?.ifBlank { null }
            ?.let { if (it.startsWith("//")) "https:$it" else if (it.startsWith("http")) it else "$mainUrl$it" }
            ?: selectFirst("img[src]")?.attr("src")?.trim()?.ifBlank { null }
                ?.takeIf { !it.endsWith("px.gif") }
                ?.let { if (it.startsWith("//")) "https:$it" else if (it.startsWith("http")) it else "$mainUrl$it" }

        return newMovieSearchResponse(title, fixUrl(href), TvType.NSFW) {
            this.posterUrl = poster
        }
    }

    override suspend fun load(url: String): LoadResponse? {
        val html = fetch(url) ?: return null
        val doc = Jsoup.parse(html)

        val title = doc.selectFirst("h1")?.text()?.trim()?.ifBlank { null }
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
            ?: "Video"
        val poster = doc.selectFirst("meta[property=og:image]")?.attr("content")?.ifBlank { null }
        val plot = doc.selectFirst("meta[name=description]")?.attr("content")?.trim()?.ifBlank { null }
        val tags = doc.select("a[href*=/category/], a[href*=/tag/]").map { it.text().trim() }
            .filter { it.isNotBlank() && it.length < 40 }.distinct().take(12)

        return newMovieLoadResponse(title, url, TvType.NSFW, url) {
            this.posterUrl = poster
            this.plot = plot
            this.tags = tags
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean =
        com.watchuu.common.WatchuuLinks.process(data, subtitleCallback, callback) { __cb ->
            loadLinksRaw(data, isCasting, subtitleCallback, __cb)
        }

    private suspend fun loadLinksRaw(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val html = fetch(data) ?: return false
        val embeds = Regex("""<iframe[^>]+src=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .findAll(html).map { it.groupValues[1] }
            .map { if (it.startsWith("//")) "https:$it" else it }
            .toList()
        val download = Regex("""id="tracking-url"[^>]*href="(https?://morencius\.com)/file/(\w+)""")
            .find(html)?.let { "${it.groupValues[1]}/v/${it.groupValues[2]}" }

        var found = false
        for (embed in (embeds + listOfNotNull(download)).distinct()) {
            try {
                found = when {
                    embed.contains("vidara.") -> vidara(embed, callback)
                    Abyss.isAbyss(embed) -> Abyss.links(embed, "$mainUrl/", name, callback)
                    embed.contains("morencius.com") -> morencius(embed, callback)
                    else -> false
                } || found
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Try the next server.
            }
        }
        return found
    }

    override fun getVideoInterceptor(extractorLink: ExtractorLink): okhttp3.Interceptor? =
        Abyss.interceptor(extractorLink)

    private suspend fun vidara(embed: String, callback: (ExtractorLink) -> Unit): Boolean {
        val filecode = embed.substringBefore('?').trimEnd('/').substringAfterLast('/')
        val origin = "https://" + embed.substringAfter("://").substringBefore('/')
        val resp = app.post(
            "$origin/api/stream",
            headers = mapOf("User-Agent" to UA, "Referer" to embed, "Origin" to origin),
            requestBody = """{"filecode":"$filecode","device":"android","codecs":[]}"""
                .toRequestBody("application/json".toMediaType()),
            timeout = 30L
        ).text
        val stream = JSONObject(resp).optString("streaming_url").ifBlank { return false }
        callback(hls("$name Vidara", stream, origin))
        return true
    }

    private suspend fun morencius(embed: String, callback: (ExtractorLink) -> Unit): Boolean {
        val origin = "https://" + embed.substringAfter("://").substringBefore('/')
        val script = getAndUnpack(app.get(embed, referer = "$mainUrl/", headers = mapOf("User-Agent" to UA), timeout = 20L).text)
        val links = Regex("""var\s+links\s*=\s*(\{.*?\})\s*;""", RegexOption.DOT_MATCHES_ALL)
            .find(script)?.groupValues?.get(1)?.let { JSONObject(it) } ?: return false
        val stream = listOf("hls4", "hls3", "hls2").firstNotNullOfOrNull { key -> links.optString(key).ifBlank { null } }
            ?: return false
        callback(hls("$name Morencius", if (stream.startsWith("/")) origin + stream else stream, origin))
        return true
    }

    private suspend fun hls(label: String, url: String, origin: String) =
        newExtractorLink(name, label, url, ExtractorLinkType.M3U8) {
            this.referer = "$origin/"
            this.quality = Qualities.Unknown.value
            this.headers = mapOf("Origin" to origin, "User-Agent" to UA)
        }

    companion object {
        const val UA = "Mozilla/5.0 (Linux; Android 16; SM-S911B Build/BP4A.251205.006) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/156.0.8078.47 Mobile Safari/537.36"
    }
}
