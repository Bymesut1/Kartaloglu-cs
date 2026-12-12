package com.bymesut1

import android.util.Log
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.LoadResponse.Companion.addActors
import com.lagradost.cloudstream3.LoadResponse.Companion.addTrailer
import com.lagradost.cloudstream3.utils.*
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import com.lagradost.nicehttp.NiceResponse
import java.net.URLEncoder

private const val WDT_TAG = "WebDramaTurkey2"

/**
 * Jsoup'un attr() fonksiyonu yeni sürümlerde jspecify @Nullable ile işaretli.
 * Kotlin bu işareti çıkarım yapılan tipe taşıyınca derleme hatası veriyor
 * ("Type annotation class 'org.jspecify.annotations.Nullable' ... inaccessible").
 * Tipleri açıkça String olarak belirterek bunu önlüyoruz.
 */
private fun Element.firstAttr(vararg names: String): String {
    for (n in names) {
        val v: String = this.attr(n)
        if (v.isNotBlank()) return v
    }
    return ""
}

// ---- Site istek sınırlayıcı: site arka arkaya gelen isteklere Turnstile/embed-lock ile cevap veriyor ----
private val siteLock = java.util.concurrent.Semaphore(1)
private var lastSiteCall = 0L

private suspend fun <T> throttled(minGapMs: Long, block: suspend () -> T): T {
    siteLock.acquire()
    try {
        val wait = minGapMs - (System.currentTimeMillis() - lastSiteCall)
        if (wait > 0) Thread.sleep(wait)
        return block()
    } finally {
        lastSiteCall = System.currentTimeMillis()
        siteLock.release()
    }
}

private class EmbedChallengeException(val turnstile: Boolean) : Exception("embed challenge")

private fun looksChallengedPage(text: String): Boolean =
    text.length < 20000 &&
        (text.contains("challenges.cloudflare.com", true) || text.contains("Just a moment", true))

private fun sourcePriority(label: String): Int = when {
    label.contains("WDT", true) -> 0
    label.contains("Odnoklassniki", true) -> 1
    label.contains("VK", true) -> 2
    label.contains("Moly", true) -> 3
    label.contains("Moon", true) -> 4
    label.contains("Abstream", true) -> 5
    label.contains("Abyss", true) -> 6
    label.contains("Turbovio", true) -> 7
    label.contains("Mate", true) -> 8
    label.contains("P2P", true) -> 9
    else -> 10
}

class WebDramaTurkey2 : MainAPI() {

    override var mainUrl = "https://webdramaturkey2.com"
    override var name = "WebDramaTurkey2"
    override var lang = "tr"
    override val hasMainPage = true
    override val hasQuickSearch = true

    override val supportedTypes = setOf(
        TvType.AsianDrama,
        TvType.Movie,
        TvType.Anime,
        TvType.Others
    )

    override val mainPage = mainPageOf(
        "$mainUrl/" to "Son Bölümler",
        "$mainUrl/diziler?page=" to "Diziler",
        "$mainUrl/filmler?page=" to "Filmler",
        "$mainUrl/animeler?page=" to "Animeler",
        "$mainUrl/diziler?filter=%7B%22country%22%3A%221%22%2C%22sorting%22%3A%22newest%22%7D&page=" to "Kore Dizileri",
        "$mainUrl/diziler?filter=%7B%22country%22%3A%222%22%2C%22sorting%22%3A%22newest%22%7D&page=" to "Çin Dizileri",
        "$mainUrl/diziler?filter=%7B%22country%22%3A%223%22%2C%22sorting%22%3A%22newest%22%7D&page=" to "Japon Dizileri",
        "$mainUrl/tur/romantik?page=" to "Romantik",
        "$mainUrl/tur/dram?page=" to "Dram",
        "$mainUrl/tur/fantastik?page=" to "Fantastik",
        "$mainUrl/tur/komedi?page=" to "Komedi",
        "$mainUrl/tur/gerilim?page=" to "Gerilim",
        "$mainUrl/tur/korku?page=" to "Korku",
        "$mainUrl/tur/aksiyon?page=" to "Aksiyon",
        "$mainUrl/tur/gizem?page=" to "Gizem",
        "$mainUrl/tur/bilim-kurgu?page=" to "BilimKurgu",
    )

    private val pageHeaders = mapOf(
        "User-Agent" to USER_AGENT,
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/webp,*/*;q=0.8",
        "Accept-Language" to "tr-TR,tr;q=0.9,en-US;q=0.8,en;q=0.7",
        "Referer" to "$mainUrl/",
    )

    private suspend fun fetchPage(url: String, referer: String = "$mainUrl/"): NiceResponse? {
        for (attempt in 0 until 3) {
            val r = runCatching {
                throttled(450) {
                    app.get(
                        url,
                        headers = pageHeaders,
                        referer = referer,
                        allowRedirects = true,
                    )
                }
            }.getOrNull()
            if (r != null && r.isSuccessful && !looksChallengedPage(r.text)) return r
            Log.d(WDT_TAG, "fetchPage tekrar ($attempt): $url")
            Thread.sleep(1500L * (attempt + 1))
        }
        return null
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val data = request.data
        val url = if (data == "$mainUrl/") {
            data
        } else {
            "$data${page.coerceAtLeast(1)}"
        }

        Log.d(WDT_TAG, "getMainPage: $url")

        val document = fetchPage(url)?.document ?: return newHomePageResponse(
            request.name,
            emptyList(),
            false,
        )

        val items = if (data == "$mainUrl/") {
            document.select("div.col.sonyuklemeler")
                .mapNotNull { it.toLatestEpisodeResult() }
        } else {
            document.select("div.col")
                .mapNotNull { it.toMainPageResult() }
        }.distinctBy { it.url }

        return newHomePageResponse(
            request.name,
            items,
            hasNext = data != "$mainUrl/" && items.isNotEmpty() && page < 100,
        )
    }

    private fun Element.toMainPageResult(): SearchResponse? {
        val link = selectFirst(
            "a.list-title, a[href*='/dizi/'], a[href*='/film/'], " +
                "a[href*='/anime/'], a[href*='/program/']"
        ) ?: return null

        val title = selectFirst("a.list-title")?.text()?.trim()
            ?: attr("title").trim().takeIf { it.isNotBlank() }
            ?: selectFirst("h2, h3, h4")?.text()?.trim()
            ?: link.text().trim().takeIf { it.isNotBlank() }
            ?: return null

        val href = fixUrlNull(link.attr("href").replace("&amp;", "&")) ?: return null
        if (!isContentUrl(href)) return null

        return makeSearchResponse(title, href, posterFromCard(this))
    }

    private fun Element.toLatestEpisodeResult(): SearchResponse? {
        val titleBase = selectFirst("div.list-title")?.text()?.trim()
            ?: selectFirst("h2, h3, h4")?.text()?.trim()
            ?: return null

        val episodeText = selectFirst("div.list-category")?.text()?.trim().orEmpty()
        val link = selectFirst("a[href]") ?: return null
        val originalHref = link.attr("href").trim()
        if (originalHref.isBlank()) return null

        val cleanHref = originalHref.replace(
            Regex("""/\d+-sezon/\d+-bolum/?$"""),
            "/",
        )
        val href = fixUrlNull(cleanHref) ?: return null
        if (!isContentUrl(href)) return null

        val title = if (episodeText.isNotBlank()) "$titleBase - $episodeText" else titleBase
        return makeSearchResponse(title, href, episodePoster(this))
    }

    private fun posterFromCard(element: Element): String? {
        val cover = element.selectFirst("div.media.media-cover")
        val raw = sequenceOf(
            cover?.attr("data-src"),
            cover?.attr("data-background"),
            cover?.attr("data-image"),
            cover?.selectFirst("img")?.attr("data-src"),
            cover?.selectFirst("img")?.attr("src"),
            element.selectFirst("img")?.attr("data-src"),
            element.selectFirst("img")?.attr("src"),
        ).firstOrNull { !it.isNullOrBlank() }.orEmpty()

        if (raw.isNotBlank()) return fixUrlNull(raw)

        val style = cover?.attr("style").orEmpty()
        return Regex(
            """url\((?:&quot;|["']?)([^)"']+)(?:&quot;|["']?)\)"""
        ).find(style)?.groupValues?.getOrNull(1)?.let(::fixUrlNull)
    }

    private fun episodePoster(element: Element): String? {
        val ep = element.selectFirst("div.media.media-episode")
        val raw = sequenceOf(
            ep?.attr("data-src"),
            ep?.attr("data-background"),
            ep?.selectFirst("img")?.attr("data-src"),
            ep?.selectFirst("img")?.attr("src"),
        ).firstOrNull { !it.isNullOrBlank() }

        if (!raw.isNullOrBlank()) return fixUrlNull(raw)

        val style = ep?.attr("style").orEmpty()
        return Regex(
            """url\((?:&quot;|["']?)([^)"']+)(?:&quot;|["']?)\)"""
        ).find(style)?.groupValues?.getOrNull(1)
            ?.replace("&quot;", "")
            ?.let(::fixUrlNull)
    }

    private fun makeSearchResponse(
        title: String,
        href: String,
        poster: String?,
    ): SearchResponse {
        val type = when {
            href.contains("/film/", true) -> TvType.Movie
            href.contains("/anime/", true) -> TvType.Anime
            href.contains("/program/", true) -> TvType.Others
            else -> TvType.AsianDrama
        }

        return newMovieSearchResponse(title, href, type) {
            posterUrl = poster
            posterHeaders = mapOf(
                "User-Agent" to USER_AGENT,
                "Referer" to "$mainUrl/",
            )
        }
    }

    private fun matchesSearchQuery(query: String, title: String): Boolean {
        fun normalize(value: String): String {
            val lowered = value.lowercase(java.util.Locale.ROOT).replace('ı', 'i')
            val decomposed = java.text.Normalizer.normalize(lowered, java.text.Normalizer.Form.NFD)
            return decomposed.replace(Regex("\\p{M}+"), "")
                .replace(Regex("[^a-z0-9]+"), " ").trim().replace(Regex("\\s+"), " ")
        }
        val q = normalize(query)
        val t = normalize(title)
        if (q.isBlank() || t.isBlank()) return false
        val ignored = setOf("the", "a", "an", "of", "and", "or", "ve")
        val year = Regex("(?:18|19|20|21)\\d{2}")
        val words = q.split(' ').filterNot { it in ignored || year.matches(it) }
        if (words.isEmpty()) return q == t
        val titleWords = t.split(' ').toSet()
        val numberWords = mapOf("0" to "zero", "1" to "one", "2" to "two", "3" to "three",
            "4" to "four", "5" to "five", "6" to "six", "7" to "seven", "8" to "eight",
            "9" to "nine", "10" to "ten")
        return words.all { word ->
            val mapped = numberWords[word]
            titleWords.any { candidate ->
                candidate == word || (mapped != null && candidate == mapped) ||
                    (candidate.length >= 4 && word.length >= 4 &&
                        kotlin.math.abs(candidate.length - word.length) <= 2 &&
                        (candidate.startsWith(word) || word.startsWith(candidate)))
            }
        }
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val q = query.trim()
        if (q.isBlank()) return emptyList()
        val encoded = URLEncoder.encode(q, "UTF-8")
        val urls = listOf(
            "$mainUrl/arama/$encoded",
            "$mainUrl/arama?q=$encoded",
            "$mainUrl/search?q=$encoded",
            "$mainUrl/?s=$encoded",
            "$mainUrl/?search=$encoded",
        ).distinct()

        val merged = LinkedHashMap<String, SearchResponse>()
        for (url in urls) {
            val document = fetchPage(url)?.document ?: continue

            val items = document.select("div.tab-pane:not(#actors) div.col, div.col")
                .mapNotNull { it.toSearchResult() }
                .distinctBy { it.url }
                .filter { matchesSearchQuery(q, it.name) }
            Log.d(WDT_TAG, "Arama: $url -> ${items.size} sonuç")
            items.forEach { merged.putIfAbsent(it.url, it) }
            if (merged.isNotEmpty()) break
        }
        return merged.values.toList()
    }

    private fun Element.toSearchResult(): SearchResponse? {
        val link = selectFirst(
            "a[href*='/dizi/'], a[href*='/film/'], " +
                "a[href*='/anime/'], a[href*='/program/']"
        ) ?: return null

        val href = fixUrlNull(link.attr("href")) ?: return null
        if (!isContentUrl(href)) return null

        val title = selectFirst("a.list-title")?.text()?.trim()
            ?: selectFirst("h2, h3, h4, span.title, .title")?.text()?.trim()
            ?: link.text().trim().takeIf { it.isNotBlank() }
            ?: return null

        return makeSearchResponse(title, href, posterFromCard(this))
    }

    override suspend fun load(url: String): LoadResponse? {
        val pageUrl = fixUrlNull(url) ?: return null
        val document = fetchPage(pageUrl)?.document ?: return null

        val title = document.selectFirst("h1")?.text()?.trim()
            ?: document.title().substringBefore("İzle").trim()
        if (title.isBlank()) return null

        val poster = fixUrlNull(
            listOf(
                document.selectFirst("meta[property='og:image']")?.attr("content"),
                document.selectFirst("div.app-detail-poster img")?.attr("data-src"),
                document.selectFirst("div.app-detail-poster img")?.attr("src"),
                document.selectFirst("div.media-cover img")?.attr("data-src"),
                document.selectFirst("div.media-cover img")?.attr("src"),
                document.selectFirst("div.cover img")?.attr("data-src"),
                document.selectFirst("div.cover img")?.attr("src"),
                document.selectFirst("div.poster img")?.attr("src"),
            ).firstOrNull { !it.isNullOrBlank() }
        )

        val plot = document.select("div.detail-attr").firstOrNull { block ->
            block.selectFirst(".attr")?.text()?.trim()?.equals("Genel Bakış", true) == true
        }?.selectFirst(".text-content, .text")?.text()?.trim()
            ?: document.selectFirst(
                "div.app-detail-overview, div.desc, div.description, div.plot, p.desc"
            )?.text()?.trim()
            ?: document.selectFirst("meta[property='og:description']")?.attr("content")?.trim()

        val tags = document.select("a[href*='/tur/']")
            .map { it.text().trim() }
            .filter { it.isNotBlank() }
            .distinct()

        val yearText = document.selectFirst(
            "div.app-detail-info, div.info, div.metadata, .detail-info"
        )?.text().orEmpty()

        val year = Regex("""(?<!\d)(?:19|20)\d{2}(?!\d)""")
            .find(yearText)?.value?.toIntOrNull()
            ?: Regex("""(?<!\d)(?:19|20)\d{2}(?!\d)""")
                .find(document.text())?.value?.toIntOrNull()

        val statusText = document.selectFirst(
            "span[class*='status'], div[class*='status'], span[class*='durum']"
        )?.text()?.trim()

        val duration = document.selectFirst(
            "span[class*='time'], div[class*='duration'], span[class*='sure']"
        )?.text()?.trim()?.let { getDurationFromString(it) }

        val actors = document.select(
            "a[href*='/oyuncu/'], div.actor, div.oyuncu, .actors a[href]"
        ).mapNotNull { element ->
            val img = element.selectFirst("img, .media")
            val actorName = sequenceOf(
                element.selectFirst("div.list-title, div.name, span.name")?.text()?.trim(),
                img?.attr("alt")?.trim(),
                element.text().trim(),
            ).firstOrNull { !it.isNullOrBlank() } ?: return@mapNotNull null

            val imgSrc: String = img?.firstAttr("data-src", "src") ?: ""
            val styleAttr: String = element.attr("style")
            val imageUrl: String? = if (imgSrc.isNotBlank()) {
                imgSrc
            } else {
                Regex("""url\((?:&quot;|["']?)([^)"']+)(?:&quot;|["']?)\)""")
                    .find(styleAttr)
                    ?.groupValues?.getOrNull(1)
            }

            Actor(actorName, fixUrlNull(imageUrl))
        }.distinctBy { it.name }

        val trailer = document.select("iframe[src], iframe[data-src], a[href], button[data-remote]")
            .mapNotNull { element ->
                val rawAttr: String = element.firstAttr("data-src", "src", "href", "data-remote")
                val raw: String = Regex(
                    """(?:trailer=)(https?%3A%2F%2F[^&]+)""",
                    RegexOption.IGNORE_CASE,
                ).find(rawAttr)?.groupValues?.getOrNull(1)
                    ?.let { java.net.URLDecoder.decode(it, "UTF-8") }
                    ?: rawAttr

                fixUrlNull(raw)?.takeIf {
                    it.contains("youtube.com", true) || it.contains("youtu.be", true)
                }
            }.firstOrNull()

        val isMovie = pageUrl.contains("/film/", true)
        val isAnime = pageUrl.contains("/anime/", true)
        val isProgram = pageUrl.contains("/program/", true)

        if (isMovie) {
            return newMovieLoadResponse(title, pageUrl, TvType.Movie, pageUrl) {
                posterUrl = poster
                posterHeaders = mapOf("User-Agent" to USER_AGENT, "Referer" to "$mainUrl/")
                this.plot = plot
                this.year = year
                this.tags = tags
                this.duration = duration
                this.contentRating = statusText
                addActors(actors)
                addTrailer(trailer)
            }
        }

        val episodeElements = document.select(
            "a[href*='-sezon/'][href*='-bolum'], a[href*='/sezon/'][href*='/bolum']"
        )

        val episodes = episodeElements.mapNotNull { element ->
            val href = fixUrlNull(element.attr("href")) ?: return@mapNotNull null

            val match = Regex("""/(\d+)-sezon/(\d+)-bolum""").find(href)
                ?: Regex("""/(\d+)/sezon/(\d+)/bolum""").find(href)

            val season = match?.groupValues?.getOrNull(1)?.toIntOrNull()
            val episode = match?.groupValues?.getOrNull(2)?.toIntOrNull()

            val name = element.text().trim().ifBlank {
                if (season != null && episode != null) {
                    "$season. Sezon $episode. Bölüm"
                } else {
                    "Bölüm"
                }
            }

            newEpisode(href) {
                this.name = name
                this.season = season ?: 1
                this.episode = episode
            }
        }.distinctBy { it.data }

        if (isAnime) {
            return newAnimeLoadResponse(title, pageUrl, TvType.Anime) {
                posterUrl = poster
                posterHeaders = mapOf("User-Agent" to USER_AGENT, "Referer" to "$mainUrl/")
                this.plot = plot
                this.year = year
                this.tags = tags
                this.contentRating = statusText
                addEpisodes(DubStatus.Subbed, episodes)
                addActors(actors)
                addTrailer(trailer)
            }
        }

        if (isProgram) {
            return newTvSeriesLoadResponse(title, pageUrl, TvType.Others, episodes) {
                posterUrl = poster
                posterHeaders = mapOf("User-Agent" to USER_AGENT, "Referer" to "$mainUrl/")
                this.plot = plot
                this.year = year
                this.tags = tags
                this.contentRating = statusText
                this.duration = duration
                addActors(actors)
                addTrailer(trailer)
            }
        }

        return newTvSeriesLoadResponse(title, pageUrl, TvType.AsianDrama, episodes) {
            posterUrl = poster
            posterHeaders = mapOf("User-Agent" to USER_AGENT, "Referer" to "$mainUrl/")
            this.plot = plot
            this.year = year
            this.tags = tags
            this.contentRating = statusText
            this.duration = duration
            addActors(actors)
            addTrailer(trailer)
        }
    }

    // ------------------------------------------------------------------
    //  LINKLER: sitedeki TÜM kaynakları (VK, Moly, Moon, Abstream, Abyss, Mate,
    //  Diğer, WDT, Turbovio, P2P, Odnoklassniki ...) tek tek dener.
    // ------------------------------------------------------------------
    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        Log.d(WDT_TAG, "loadLinks: $data")

        val pageResp = fetchPage(data) ?: return false
        val document = pageResp.document
        val pageCookies: Map<String, String> = pageResp.cookies
        val csrfEl = document.selectFirst("meta[name=csrf-token]")
        val csrf: String = if (csrfEl != null) csrfEl.attr("content") else ""

        val seen = HashSet<String>()
        var total = 0
        val emit: (ExtractorLink) -> Unit = { link ->
            if (seen.add(link.url)) {
                total++
                callback(link)
            }
        }

        // Sayfadaki bütün kaynak düğmeleri (id -> ad)
        val sources = LinkedHashMap<String, String>()
        for (el in document.select("[data-embed]")) {
            val id = el.attr("data-embed").trim()
            if (id.isBlank()) continue
            val label = el.selectFirst("span.name")?.text()?.trim()?.takeIf { it.isNotBlank() }
            if (!sources.containsKey(id) || sources[id] == "Kaynak") {
                sources[id] = cleanLabel(label ?: sources[id] ?: "Kaynak")
            }
        }
        Log.d(WDT_TAG, "Bulunan kaynak sayısı: ${sources.size}")

        var blocked = false
        var consecutiveLocks = 0
        for ((embedId, label) in sources.entries.sortedBy { sourcePriority(it.value) }) {
            if (blocked) break
            var tries = 0
            while (tries < 2) {
                tries++
                Log.d(WDT_TAG, "Kaynak deneniyor: $label | embedId=$embedId (deneme $tries)")
                val ex = runCatching {
                    resolveSource(embedId, label, data, pageCookies, csrf, subtitleCallback, emit)
                }.exceptionOrNull()
                if (ex is EmbedChallengeException) {
                    if (tries < 2) {
                        Thread.sleep(3500L)
                        continue
                    }
                    consecutiveLocks++
                    if (ex.turnstile || consecutiveLocks >= 3) {
                        Log.w(WDT_TAG, "Site doğrulaması/kilit devrede, kalan kaynaklar atlandı")
                        blocked = true
                    }
                } else {
                    consecutiveLocks = 0
                    if (ex != null) Log.w(WDT_TAG, "Kaynak hatası ($label): ${ex.message}")
                }
                break
            }
        }

        // Düğme yoksa / hiçbir şey çıkmadıysa sayfadaki iframe'leri dene.
        if (total == 0) {
            for (iframe in document.select("iframe[src], iframe[data-src]")) {
                val raw: String = iframe.firstAttr("data-src", "src")
                val iframeUrl = fixUrlNull(raw) ?: continue
                if (iframeUrl.startsWith("about:")) continue
                runCatching {
                    resolveHost(iframeUrl, "$mainUrl/", "Alternatif", subtitleCallback, emit, 0)
                }
            }
        }

        Log.d(WDT_TAG, "loadLinks sonucu link sayısı=$total")
        return total > 0
    }

    private fun cleanLabel(raw: String): String =
        raw.replace(Regex("""\s*\(.*?\)"""), "")
            .replace("ARIZALI:", "")
            .trim()
            .ifBlank { "Kaynak" }

    // ajax/embed -> video.php -> gerçek player adresi
    private suspend fun resolveSource(
        embedId: String,
        label: String,
        pageUrl: String,
        pageCookies: Map<String, String>,
        csrf: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        emit: (ExtractorLink) -> Unit,
    ): Boolean {
        val ajaxHeaders = HashMap<String, String>()
        ajaxHeaders["User-Agent"] = USER_AGENT
        ajaxHeaders["X-Requested-With"] = "XMLHttpRequest"
        ajaxHeaders["Referer"] = pageUrl
        ajaxHeaders["Accept"] = "*/*"
        val ajax = throttled(1100) {
            app.post(
                "$mainUrl/ajax/embed",
                headers = ajaxHeaders,
                referer = pageUrl,
                data = mapOf("id" to embedId),
                cacheTime = 0,
            )
        }
        val body = ajax.text
        if (body.contains("challenges.cloudflare.com", true) ||
            body.contains("cf-turnstile", true)
        ) {
            Log.d(WDT_TAG, "Turnstile doğrulaması istendi: $label")
            throw EmbedChallengeException(true)
        }
        if (!ajax.isSuccessful) {
            Log.d(WDT_TAG, "ajax/embed HTTP ${ajax.code} | $label | ${body.take(120)}")
            return false
        }
        Log.d(WDT_TAG, "ajax/embed ok | $label | ${body.take(160).replace("\n", " ")}")

        // Kilitli kaynak: gövdede iframe yoksa kilit say (kısa süre sonra tekrar denenir)
        if (body.contains("embed-lock", true) && !body.contains("<iframe", true)) {
            val snippet = Jsoup.parse(body).text().take(160)
            Log.d(WDT_TAG, "Kaynak kilitli/kapalı: $label | $snippet")
            throw EmbedChallengeException(false)
        }

        // DÜZELTME: jspecify @Nullable hatası için tipler açıkça String yapıldı.
        val frameEl = Jsoup.parse(body).selectFirst("iframe[src], iframe[data-src]")
        val frameSrc: String? = if (frameEl != null) {
            val s: String = frameEl.firstAttr("data-src", "src")
            s.replace("&amp;", "&")
        } else {
            Regex("""src\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                .find(body)?.groupValues?.getOrNull(1)
        }
        val first = fixUrlNull(frameSrc?.replace("\\/", "/")) ?: return false

        if (!first.contains("video.php", true)) {
            return resolveHost(first, "$mainUrl/", label, subtitleCallback, emit, 0)
        }

        val videoResponse = throttled(500) {
            app.get(
                first,
                headers = mapOf("User-Agent" to USER_AGENT, "Referer" to pageUrl),
                referer = pageUrl,
                allowRedirects = true,
                cacheTime = 0,
            )
        }
        if (!videoResponse.isSuccessful) return false
        val videoHtml = videoResponse.text

        val innerEl = Jsoup.parse(videoHtml).selectFirst("iframe#main-iframe, iframe[src]")
        val inner: String? = if (innerEl != null) {
            val s: String = innerEl.attr("src")
            s.replace("&amp;", "&")
        } else {
            Regex("""src=["'](https?://[^"']+)["']""", RegexOption.IGNORE_CASE)
                .find(videoHtml)?.groupValues?.getOrNull(1)
        }
        val innerUrl = fixUrlNull(inner)
        Log.d(WDT_TAG, "iframe=$innerUrl | source=$label")

        if (!innerUrl.isNullOrBlank() && !innerUrl.startsWith("about:")) {
            return resolveHost(innerUrl, "$mainUrl/", label, subtitleCallback, emit, 0)
        }
        // video.php içinde doğrudan medya varsa
        return scrapeMedia(videoHtml, first, label, subtitleCallback, emit)
    }

    // Player adresine göre doğru çözücüyü seç
    private suspend fun resolveHost(
        url: String,
        referer: String,
        label: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        emit: (ExtractorLink) -> Unit,
        depth: Int,
    ): Boolean {
        if (depth > 2) return false
        val u = fixUrlNull(url.trim().replace("\\/", "/").replace("&amp;", "&")) ?: return false
        if (u.startsWith("about:") || u.contains("/yok.html", true)) return false
        if (u.contains("cloudflare.com", true)) return false

        val host = runCatching { java.net.URI(u).host.orEmpty().lowercase() }.getOrDefault("")
        if (host.isBlank()) return false
        Log.d(WDT_TAG, "resolveHost: $host | $u")

        // 1) Log analizinden çıkarılan özel çözücüler
        val own = runCatching {
            when {
                host.contains("dtpasn") -> resolveFirePlayer(u, label, emit)
                host.contains("streamcash") -> resolveStreamCash(u, label, emit)
                host.contains("bulgu.net") -> resolveBulgu(u, label, emit)
                host.endsWith("upns.online") || host.contains("playerp2p") ->
                    resolveP2p(u, label, emit)
                host.contains("vidmoly") -> resolveVidmoly(u, label, emit)
                host.contains("vk.com") || host.contains("vkvideo") ->
                    resolveVk(u, label, emit)
                else -> false
            }
        }.getOrDefault(false)
        if (own) return true

        // 2) CloudStream yerleşik extractor'ları (VK, Vidmoly, Filemoon, Odnoklassniki ...)
        if (tryBuiltin(u, referer, subtitleCallback, emit)) return true

        // 3) Yedek domain denemeleri
        if (host.contains("bysetayico")) {
            val id = u.substringAfterLast('/').substringBefore('?')
            if (tryBuiltin("https://filemoon.sx/e/$id", referer, subtitleCallback, emit)) return true
        }
        if (host.contains("vk.com") && u.contains("video_ext.php")) {
            val alt = u.replace("vk.com/video_ext.php", "vkvideo.ru/video_ext.php")
            if (tryBuiltin(alt, referer, subtitleCallback, emit)) return true
        }

        // 4) Genel sayfa tarama (packed JS, m3u8/mp4/mpd, iç içe iframe)
        return resolveGeneric(u, referer, label, subtitleCallback, emit, depth)
    }

    private suspend fun tryBuiltin(
        url: String,
        referer: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        emit: (ExtractorLink) -> Unit,
    ): Boolean {
        var got = false
        runCatching {
            loadExtractor(url, referer, subtitleCallback) { link ->
                got = true
                emit(link)
            }
        }.onFailure { Log.d(WDT_TAG, "extractor hata: ${it.message}") }
        return got
    }

    // ---------------- WDT (dtpasn.asia FirePlayer) ----------------
    private suspend fun resolveFirePlayer(
        playerUrl: String,
        label: String,
        emit: (ExtractorLink) -> Unit,
    ): Boolean {
        val uri = java.net.URI(playerUrl)
        val base = "${uri.scheme}://${uri.host}"
        val hash = Regex("""/video/([0-9a-fA-F]+)""").find(playerUrl)
            ?.groupValues?.getOrNull(1) ?: return false

        val resp = app.post(
            "$base/player/index.php?data=$hash&do=getVideo",
            headers = mapOf(
                "User-Agent" to USER_AGENT,
                "X-Requested-With" to "XMLHttpRequest",
                "Referer" to playerUrl,
                "Origin" to base,
                "Accept" to "*/*",
            ),
            referer = playerUrl,
            data = mapOf("hash" to hash, "r" to "$mainUrl/"),
            cacheTime = 0,
        )
        if (!resp.isSuccessful) return false

        val json = JSONObject(resp.text)
        val hls = json.optBoolean("hls", true)
        val candidates = listOf(
            json.optString("videoSource"),
            json.optString("securedLink"),
        ).map { it.replace("\\/", "/") }.filter { it.startsWith("http") }

        for (candidate in candidates) {
            Log.d(WDT_TAG, "FirePlayer medya: $candidate")
            emitStream(candidate, "$base/", label, mediaType(candidate, hls), emit)
            return true
        }
        return false
    }

    // ---------------- streamcash.to ("Diğer") ----------------
    private suspend fun resolveStreamCash(
        embedUrl: String,
        label: String,
        emit: (ExtractorLink) -> Unit,
    ): Boolean {
        val html = app.get(
            embedUrl,
            headers = mapOf("User-Agent" to USER_AGENT, "Referer" to "$mainUrl/"),
            referer = "$mainUrl/",
        ).text

        val b64 = Regex("""window\.__PCr\s*=\s*['"]([^'"]+)['"]""").find(html)
            ?.groupValues?.getOrNull(1) ?: return false
        val padded = b64 + "=".repeat((4 - b64.length % 4) % 4)
        val decoded = String(
            android.util.Base64.decode(padded, android.util.Base64.DEFAULT),
            Charsets.UTF_8,
        )
        val stream = Regex(""""src"\s*:\s*"([^"]+)"""").find(decoded)
            ?.groupValues?.getOrNull(1)?.replace("\\/", "/") ?: return false

        emitStream(stream, embedUrl, label, mediaType(stream, true), emit)
        return true
    }

    // ---------------- bulgu.net/ok (Odnoklassniki) ----------------
    private suspend fun resolveBulgu(
        embedUrl: String,
        label: String,
        emit: (ExtractorLink) -> Unit,
    ): Boolean {
        val html = app.get(
            embedUrl,
            headers = mapOf("User-Agent" to USER_AGENT, "Referer" to "$mainUrl/"),
            referer = "$mainUrl/",
        ).text
        if (html.contains("yok.html", true)) return false

        val block = Regex(
            """const\s+qualities\s*=\s*(\[.*?\])\s*;""",
            RegexOption.DOT_MATCHES_ALL,
        ).find(html)?.groupValues?.getOrNull(1) ?: return false

        val arr = JSONArray(block)
        var got = false
        for (i in arr.length() - 1 downTo 0) {
            val q = arr.optJSONObject(i) ?: continue
            val raw = q.optString("url").replace("\\/", "/")
            val abs = absolutizePlayerUrl(raw, embedUrl) ?: continue

            val redirect = runCatching {
                app.get(
                    abs,
                    headers = mapOf("User-Agent" to USER_AGENT, "Referer" to embedUrl),
                    referer = embedUrl,
                    allowRedirects = false,
                )
            }.getOrNull()
            val location = redirect?.headers?.get("Location")
            val finalUrl = if (!location.isNullOrBlank()) {
                absolutizePlayerUrl(location, abs) ?: continue
            } else abs

            val qName = q.optString("name").takeIf { it.isNotBlank() }
            val shown = if (qName != null) "$label $qName" else label
            emitStream(finalUrl, embedUrl, shown, mediaType(finalUrl), emit)
            got = true
        }
        return got
    }

    // ---------------- upns.online / playerp2p.online (P2P, Turbovio) ----------------
    private suspend fun resolveP2p(
        playerUrl: String,
        label: String,
        emit: (ExtractorLink) -> Unit,
    ): Boolean {
        val uri = java.net.URI(playerUrl)
        val id = uri.fragment?.takeIf { it.isNotBlank() } ?: return false
        val host = uri.host
        val resp = app.get(
            "https://$host/api/public/resolve?file1=$id&host=$host",
            headers = mapOf("User-Agent" to USER_AGENT, "Referer" to playerUrl),
            referer = playerUrl,
            cacheTime = 0,
        )
        if (!resp.isSuccessful) return false

        val text = resp.text.replace("\\/", "/").replace("\\u0026", "&")
        var got = false
        Regex("""https?://[^\s"'<>\\]+?\.(?:m3u8|mp4|mpd|txt)(?:\?[^\s"'<>\\]*)?""",
            RegexOption.IGNORE_CASE)
            .findAll(text).map { it.value }.distinct().forEach { media ->
                emitStream(media, playerUrl, label, mediaType(media), emit)
                got = true
            }
        return got
    }

    // Kaçışlı JS/JSON metnini düzleştir
    private fun unescapeJs(raw: String): String =
        raw.replace("\\/", "/")
            .replace("\\u002F", "/", true)
            .replace("\\u0026", "&", true)
            .replace("\\x26", "&", true)
            .replace("&amp;", "&")

    private val mediaRegex = Regex(
        """https?://[^\s"'<>\\]+?\.(?:m3u8|mp4)(?:\?[^\s"'<>\\]*)?""",
        RegexOption.IGNORE_CASE,
    )

    // ---------------- Vidmoly ----------------
    private suspend fun resolveVidmoly(
        embedUrl: String,
        label: String,
        emit: (ExtractorLink) -> Unit,
    ): Boolean {
        val streamReferer = "https://vidmoly.biz/"
        val id = Regex("""embed-([A-Za-z0-9]+)""").find(embedUrl)?.groupValues?.getOrNull(1)
        val candidates = LinkedHashSet<String>()
        candidates += embedUrl
        if (id != null) {
            for (d in listOf("vidmoly.biz", "vidmoly.net", "vidmoly.to", "vidmoly.me")) {
                candidates += "https://$d/embed-$id.html"
                candidates += "https://$d/w/$id"
            }
        }

        var got = false
        for (candidate in candidates) {
            val html = runCatching {
                app.get(
                    candidate,
                    headers = mapOf(
                        "User-Agent" to USER_AGENT,
                        "Referer" to "$mainUrl/",
                        "Accept" to "text/html,application/xhtml+xml,*/*;q=0.8",
                    ),
                    referer = "$mainUrl/",
                    allowRedirects = true,
                ).text
            }.getOrNull() ?: continue

            var text = unescapeJs(html)
            if (text.contains("eval(function(p,a,c,k,e", true)) {
                text += "\n" + unescapeJs(runCatching { getAndUnpack(html) }.getOrDefault(""))
            }
            val found = linkedSetOf<String>()
            mediaRegex.findAll(text).forEach { found += it.value }
            Regex("""["']?file["']?\s*:\s*["']([^"']+?\.(?:m3u8|mp4)[^"']*)["']""",
                RegexOption.IGNORE_CASE)
                .findAll(text).forEach { m ->
                    absolutizePlayerUrl(m.groupValues[1], candidate)?.let { found += it }
                }

            Log.d(WDT_TAG, "Vidmoly: $candidate -> html=${html.length} medya=${found.size}")
            if (found.isEmpty()) {
                if (html.length < 1500) Log.d(WDT_TAG, "Vidmoly gövde: ${html.take(300)}")
                continue
            }
            for (m in found) {
                emitStream(m, streamReferer, label, mediaType(m), emit)
                got = true
            }
            if (got) break
        }
        return got
    }

    // ---------------- VK video_ext ----------------
    private suspend fun resolveVk(
        embedUrl: String,
        label: String,
        emit: (ExtractorLink) -> Unit,
    ): Boolean {
        val candidates = LinkedHashSet<String>()
        candidates += embedUrl
        candidates += embedUrl.replace("vk.com/video_ext.php", "vkvideo.ru/video_ext.php")
        val agents = listOf(
            USER_AGENT,
            "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/124.0.0.0 Mobile Safari/537.36",
        )

        var got = false
        for (candidate in candidates) {
            for (ua in agents) {
                val html = runCatching {
                    app.get(
                        candidate,
                        headers = mapOf(
                            "User-Agent" to ua,
                            "Referer" to "https://vk.com/",
                            "Accept-Language" to "tr-TR,tr;q=0.9,en;q=0.8",
                            "Accept" to "text/html,application/xhtml+xml,*/*;q=0.8",
                        ),
                        referer = "https://vk.com/",
                        allowRedirects = true,
                    ).text
                }.getOrNull() ?: continue

                val text = unescapeJs(html)
                val hlsList = linkedSetOf<String>()
                Regex(""""(?:hls|hls_ondemand|hls_live|hls_fmp4)"\s*:\s*"(https?://[^"]+)"""")
                    .findAll(text).forEach { hlsList += it.groupValues[1] }
                val mp4List = linkedMapOf<String, String>()
                Regex(""""url(\d{3,4})"\s*:\s*"(https?://[^"]+)"""")
                    .findAll(text).forEach { mp4List[it.groupValues[2]] = it.groupValues[1] }
                if (hlsList.isEmpty() && mp4List.isEmpty()) {
                    mediaRegex.findAll(text).forEach { m ->
                        if (m.value.contains(".m3u8", true)) hlsList += m.value
                        else mp4List[m.value] = ""
                    }
                }

                Log.d(WDT_TAG, "VK: $candidate -> html=${html.length} hls=${hlsList.size} mp4=${mp4List.size}")
                if (hlsList.isEmpty() && mp4List.isEmpty()) {
                    Log.d(WDT_TAG, "VK gövde: ${html.take(300).replace("\n", " ")}")
                    continue
                }
                for (h in hlsList) {
                    emitStream(h, "https://vk.com/", "$label HLS", ExtractorLinkType.M3U8, emit)
                    got = true
                }
                for ((u, q) in mp4List) {
                    emitStream(u, "https://vk.com/", if (q.isBlank()) label else "$label ${q}p",
                        ExtractorLinkType.VIDEO, emit)
                    got = true
                }
                if (got) return true
            }
        }
        return got
    }

    // ---------------- Genel çözücü (Abstream, Mate, Turbovio, vb. yedek) ----------------
    private suspend fun resolveGeneric(
        url: String,
        referer: String,
        label: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        emit: (ExtractorLink) -> Unit,
        depth: Int,
    ): Boolean {
        val response = runCatching {
            app.get(
                url,
                headers = mapOf(
                    "User-Agent" to USER_AGENT,
                    "Referer" to referer,
                    "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
                ),
                referer = referer,
                allowRedirects = true,
            )
        }.getOrNull() ?: return false
        if (!response.isSuccessful) return false

        val html = response.text
        if (
            html.contains("no longer available", true) ||
            html.contains("video not found", true) ||
            html.contains("file not found", true)
        ) {
            Log.d(WDT_TAG, "Dosya silinmiş/süresi dolmuş: $url")
            return false
        }

        if (scrapeMedia(html, url, label, subtitleCallback, emit)) return true

        val frames = response.document.select("iframe[src], iframe[data-src]")
            .mapNotNull {
                val raw: String = it.firstAttr("data-src", "src")
                fixUrlNull(raw)
            }
            .filter { it != url && !it.startsWith("about:") }
            .distinct()
        for (frame in frames) {
            if (resolveHost(frame, url, label, subtitleCallback, emit, depth + 1)) return true
        }
        return false
    }

    private suspend fun scrapeMedia(
        html: String,
        pageUrl: String,
        label: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        emit: (ExtractorLink) -> Unit,
    ): Boolean {
        var text = html
        if (text.contains("eval(function(p,a,c,k,e", true)) {
            text += "\n" + runCatching { getAndUnpack(html) }.getOrDefault("")
        }
        text = text.replace("\\/", "/").replace("\\u0026", "&").replace("&amp;", "&")

        val medias = linkedSetOf<String>()
        Regex("""https?://[^\s"'<>\\]+?\.(?:m3u8|mp4|mpd)(?:\?[^\s"'<>\\]*)?""",
            RegexOption.IGNORE_CASE)
            .findAll(text).forEach { medias += it.value }
        Regex("""["'](?:file|src|url|source|videoSource)["']?\s*[:=]\s*["']([^"']+\.(?:m3u8|mp4|mpd)[^"']*)["']""",
            RegexOption.IGNORE_CASE)
            .findAll(text).forEach { m ->
                absolutizePlayerUrl(m.groupValues[1], pageUrl)?.let { medias += it }
            }

        var got = false
        for (media in medias) {
            emitStream(media, pageUrl, label, mediaType(media), emit)
            got = true
        }

        Regex("""https?://[^\s"'<>\\]+?\.(?:vtt|srt)(?:\?[^\s"'<>\\]*)?""", RegexOption.IGNORE_CASE)
            .findAll(text).map { it.value }.distinct().forEach { sub ->
                runCatching { subtitleCallback(SubtitleFile("Türkçe", sub)) }
            }
        return got
    }

    private fun mediaType(url: String, hlsHint: Boolean = false): ExtractorLinkType = when {
        url.contains(".mpd", true) -> ExtractorLinkType.DASH
        hlsHint || url.contains(".m3u8", true) || url.contains("master.txt", true) ->
            ExtractorLinkType.M3U8
        else -> ExtractorLinkType.VIDEO
    }

    private suspend fun emitStream(
        url: String,
        referer: String,
        label: String,
        type: ExtractorLinkType,
        emit: (ExtractorLink) -> Unit,
    ) {
        val effRef = if (url.contains("vmpx.online", true) || url.contains("vidmoly", true))
            "https://vidmoly.biz/" else referer
        emit(
            newExtractorLink(
                source = name,
                name = "$name - $label",
                url = url,
                type = type,
            ) {
                quality = Qualities.Unknown.value
                this.referer = effRef
                headers = mapOf(
                    "User-Agent" to USER_AGENT,
                    "Referer" to effRef,
                    "Origin" to effRef.trimEnd('/'),
                )
            }
        )
    }

    private fun absolutizePlayerUrl(raw: String, base: String): String? {
        val value = raw.trim()
        if (value.isBlank()) return null

        if (value.startsWith("http://", true) || value.startsWith("https://", true)) {
            return value
        }

        if (value.startsWith("//")) return "https:$value"

        return runCatching {
            java.net.URI(base).resolve(value).toString()
        }.getOrNull()
    }

    private fun isContentUrl(url: String): Boolean {
        val value = url.lowercase()
        return value.contains("$mainUrl/dizi/") ||
            value.contains("$mainUrl/film/") ||
            value.contains("$mainUrl/anime/") ||
            value.contains("$mainUrl/program/")
    }
}
