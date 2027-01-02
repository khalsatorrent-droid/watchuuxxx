package com.watchuu.hypnoporn

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.Jsoup
import org.jsoup.nodes.Element

class HypnoPornProvider : MainAPI() {
    override var mainUrl = "https://hypnoporn.net"
    override var name = "HypnoPorn"
    override var lang = "en"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.NSFW)

    override val mainPage = mainPageOf(
        "" to "Latest",
        "category/girls-gone-hypnotized" to "Girls Gone Hypnotized",
        "category/primal-fetish" to "Primal Fetish",
        "category/entrancement" to "Entrancement",
        "category/hypnolust" to "Hypnolust",
        "category/superheroine" to "Superheroine",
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
        doc.select("a.clip-link[data-id]")
            .mapNotNull { it.toSearchResult() }
            .distinctBy { it.url }

    private fun Element.toSearchResult(): SearchResponse? {
        val href = attr("href").trim()
        if (href.isBlank() || !href.contains("hypnoporn.net")) return null

        val title = attr("title").trim().ifBlank { null }
            ?: selectFirst("img[alt]")?.attr("alt")?.trim()?.ifBlank { null }
            ?: return null

        val poster = selectFirst("img[src]")?.attr("src")?.trim()?.ifBlank { null }
            ?.let { if (it.startsWith("http")) it else "$mainUrl$it" }

        return newMovieSearchResponse(title, fixUrl(href), TvType.NSFW) {
            this.posterUrl = poster
        }
    }

    override suspend fun load(url: String): LoadResponse? {
        val html = fetch(url) ?: return null
        val doc = Jsoup.parse(html)

        val title = doc.selectFirst("h1.entry-title")?.text()?.trim()?.ifBlank { null }
            ?: doc.selectFirst("h1")?.text()?.trim()?.ifBlank { null }
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
            ?: "Video"
        val poster = doc.selectFirst("meta[property=og:image]")?.attr("content")?.ifBlank { null }
        val plot = doc.selectFirst("meta[name=description]")?.attr("content")?.trim()?.ifBlank { null }
        val tags = doc.select("a[href*=/category/]").map { it.text().trim() }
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

        val iframes = Regex("""<iframe[^>]+src=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .findAll(html)
            .map { it.groupValues[1] }
            .map { if (it.startsWith("//")) "https:$it" else it }
            .filter { it.startsWith("http") }
            .filter { !isSkipped(it) }
            .toList()

        if (iframes.isEmpty()) return false

        var found = false
        for (embedUrl in iframes) {
            val got = mutableListOf<ExtractorLink>()
            runCatching { loadExtractor(embedUrl, "$mainUrl/", subtitleCallback) { got.add(it) } }
            if (got.isNotEmpty()) {
                got.forEach { callback.invoke(it) }
                found = true
                continue
            }

            val embedHtml = runCatching {
                app.get(embedUrl, headers = mapOf(
                    "User-Agent" to userAgent(),
                    "Referer" to "$mainUrl/",
                    "Accept" to "*/*"
                ), timeout = 30L).text
            }.getOrNull() ?: continue

            Regex("""https?://[^\s"'<>\\]+\.(?:m3u8|mp4)[^\s"'<>\\]*""")
                .findAll(embedHtml)
                .map { it.value.replace("&amp;", "&") }
                .filter { !isAdHost(it) }
                .distinct()
                .forEach { url ->
                    callback.invoke(
                        newExtractorLink(
                            source = name,
                            name = name,
                            url = url,
                            type = if (url.contains(".m3u8", true)) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                        ) {
                            this.referer = embedUrl
                            this.quality = Qualities.Unknown.value
                            this.headers = mapOf(
                                "Referer" to embedUrl,
                                "User-Agent" to userAgent(),
                                "Accept" to "*/*"
                            )
                        }
                    )
                    found = true
                }
        }
        return found
    }

    private fun isSkipped(url: String): Boolean {
        val u = url.lowercase()
        return listOf("chaturbate.com", "sheeme.com").any { u.contains(it) }
    }

    private fun isAdHost(url: String): Boolean {
        val u = url.lowercase()
        return listOf(
            "doubleclick", "googlesyndication", "exoclick", "juicyads",
            "popads", "onclickads", "cloudflareinsights"
        ).any { u.contains(it) }
    }

    companion object {
        const val UA = "Mozilla/5.0 (Linux; Android 16; SM-S911B Build/BP4A.251205.006) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/156.0.8078.47 Mobile Safari/537.36"
    }
}
