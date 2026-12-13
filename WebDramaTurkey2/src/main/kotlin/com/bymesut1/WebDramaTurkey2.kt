package com.bymesut1

import com.bymesut1.common.DomainAyar

import android.util.Log
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.LoadResponse.Companion.addActors
import com.lagradost.cloudstream3.LoadResponse.Companion.addTrailer
import com.lagradost.cloudstream3.utils.*
import com.lagradost.nicehttp.NiceResponse
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.net.URLEncoder

private const val WDT_TAG = "WebDramaTurkey2"

/**
 * Jsoup'un attr() fonksiyonu yeni sürümlerde jspecify @Nullable ile işaretli.
 * Tipleri açıkça String olarak belirterek derleme hatasını önlüyoruz.
 */
private fun Element.firstAttr(vararg names: String): String {
    for (n in names) {
        val v: String = this.attr(n)
        if (v.isNotBlank()) return v
    }
    return ""
}

// ---- Site istek sınırlayıcı: arka arkaya gelen isteklere site kilit/doğrulama ile cevap veriyor ----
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

// Hedef 4 kaynak
private enum class WantedKind { OK, ABSTREAM, STREAMCASH, MOLY }

private fun kindTitle(k: WantedKind): String = when (k) {
    WantedKind.OK -> "Odnoklassniki"
    WantedKind.ABSTREAM -> "Abstream"
    WantedKind.STREAMCASH -> "Streamcash"
    WantedKind.MOLY -> "Moly"
}

private fun hostOf(u: String): String =
    runCatching { java.net.URI(u).host.orEmpty().lowercase() }.getOrDefault("")

private fun wantedKind(host: String): WantedKind? = when {
    host.contains("bulgu.net") -> WantedKind.OK
    host.contains("abstream") -> WantedKind.ABSTREAM
    host.contains("streamcash") -> WantedKind.STREAMCASH
    host.contains("moly") -> WantedKind.MOLY
    else -> null
}

// Bu etiketler hedef 4 kaynak değil: önce atlanır, hiçbir hedef kaynak çıkmazsa yedek olarak denenir.
private fun isExcludedLabel(label: String): Boolean =
    label.contains("WDT", true) ||
        label.contains("VK", true) ||
        label.contains("Moon", true) ||
        label.contains("Abyss", true) ||
        label.contains("Turbovio", true) ||
        label.contains("Mate", true) ||
        label.contains("P2P", true)

private fun labelRank(label: String): Int = when {
    label.contains("Odnoklassniki", true) -> 0
    label.contains("Abstream", true) -> 1
    label.contains("Moly", true) -> 2
    label.contains("Diğer", true) || label.contains("Diger", true) -> 3
    else -> 9
}

class WebDramaTurkey2 : MainAPI() {

    override var mainUrl = DomainAyar.url("WebDramaTurkey2", "https://webdramaturkey2.com")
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
    //  LINKLER: Odnoklassniki, Abstream, Streamcash ("Diğer") ve Moly.
    //  Sayfadaki kaynak düğmeleri tek tek açılır; adres bu 4 sunucudan
    //  birine çıkıyorsa kendi çözücüsüyle oynatılır. Hiçbiri çıkmazsa
    //  diğer kaynaklar yedek olarak denenir.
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
        Log.d(WDT_TAG, "Sayfa çerezleri: ${pageCookies.keys} | csrf=${csrf.isNotBlank()}")
        val blocked = BooleanArray(1)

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
                ?: el.text().trim().takeIf { it.isNotBlank() }
            if (!sources.containsKey(id) || sources[id] == "Kaynak") {
                sources[id] = cleanLabel(label ?: sources[id] ?: "Kaynak")
            }
        }
        Log.d(WDT_TAG, "Bulunan kaynak sayısı: ${sources.size} -> $sources")

        val primary = sources.entries
            .filter { !isExcludedLabel(it.value) }
            .sortedBy { labelRank(it.value) }
        val secondary = sources.entries.filter { isExcludedLabel(it.value) }

        val leftovers = ArrayList<Pair<String, String>>()
        val counts = HashMap<WantedKind, Int>()

        // 1) Hedef 4 kaynak
        for ((embedId, label) in primary) {
            if (blocked[0]) break
            Log.d(WDT_TAG, "Kaynak deneniyor: $label | embedId=$embedId")
            val iframeUrl = fetchIframeWithRetry(embedId, label, data, pageCookies, csrf, blocked) ?: continue
            val host = hostOf(iframeUrl)
            val kind = wantedKind(host)
            Log.d(WDT_TAG, "Kaynak adresi: $label -> $iframeUrl (kind=$kind)")
            if (kind == null) {
                leftovers.add(label to iframeUrl)
                continue
            }
            val n = (counts[kind] ?: 0) + 1
            val shown = if (n > 1) "${kindTitle(kind)} $n" else kindTitle(kind)
            if (resolveWanted(kind, iframeUrl, shown, subtitleCallback, emit)) {
                counts[kind] = n
            } else {
                Log.d(WDT_TAG, "Çözülemedi: $shown | $iframeUrl")
            }
        }

        // 2) Yedek: hedef kaynaklardan hiçbiri çıkmadıysa diğerlerini dene
        if (total == 0) {
            for ((label, url) in leftovers) {
                if (total > 0) break
                runCatching { resolveFallback(url, "$mainUrl/", label, subtitleCallback, emit, 0) }
            }
            for ((embedId, label) in secondary) {
                if (total > 0 || blocked[0]) break
                val iframeUrl = fetchIframeWithRetry(embedId, label, data, pageCookies, csrf, blocked) ?: continue
                runCatching { resolveFallback(iframeUrl, "$mainUrl/", label, subtitleCallback, emit, 0) }
            }
        }

        // 3) Düğme yoksa / hiçbir şey çıkmadıysa sayfadaki iframe'leri dene.
        if (total == 0) {
            for (iframe in document.select("iframe[src], iframe[data-src]")) {
                val raw: String = iframe.firstAttr("data-src", "src")
                val iframeUrl = fixUrlNull(raw) ?: continue
                if (iframeUrl.startsWith("about:")) continue
                runCatching {
                    resolveFallback(iframeUrl, "$mainUrl/", "Alternatif", subtitleCallback, emit, 0)
                }
            }
        }

        Log.d(WDT_TAG, "loadLinks sonucu link sayısı=$total")
        return total > 0
    }

    private fun cleanLabel(raw: String): String =
        raw.replace(Regex("""\s*\(.*?\)"""), "")
            .replace("ARIZALI:", "")
            .replace("Kaynak:", "")
            .trim()
            .ifBlank { "Kaynak" }

    private suspend fun fetchIframeWithRetry(
        embedId: String,
        label: String,
        pageUrl: String,
        pageCookies: Map<String, String>,
        csrf: String,
        blocked: BooleanArray,
    ): String? {
        for (attempt in 1..2) {
            try {
                return fetchIframeUrl(embedId, label, pageUrl, pageCookies, csrf)
            } catch (e: EmbedChallengeException) {
                Log.d(WDT_TAG, "Kilit/doğrulama ($label) deneme $attempt")
                if (attempt < 2) {
                    Thread.sleep(6000L)
                } else {
                    // Site doğrulama istiyor: istek yağdırmayı bırak
                    blocked[0] = true
                    Log.w(WDT_TAG, "Site doğrulaması devrede, kalan kaynaklar atlandı")
                }
            } catch (e: kotlin.coroutines.cancellation.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(WDT_TAG, "Kaynak hatası ($label): ${e.message}")
                return null
            }
        }
        return null
    }

    // ajax/embed -> video.php -> gerçek player adresi
    private suspend fun fetchIframeUrl(
        embedId: String,
        label: String,
        pageUrl: String,
        pageCookies: Map<String, String>,
        csrf: String,
    ): String? {
        val ajaxHeaders = HashMap<String, String>()
        ajaxHeaders["User-Agent"] = USER_AGENT
        ajaxHeaders["X-Requested-With"] = "XMLHttpRequest"
        ajaxHeaders["Referer"] = pageUrl
        ajaxHeaders["Accept"] = "*/*"
        if (csrf.isNotBlank()) ajaxHeaders["X-CSRF-TOKEN"] = csrf
        val ajax = throttled(700) {
            app.post(
                "$mainUrl/ajax/embed",
                headers = ajaxHeaders,
                referer = pageUrl,
                cookies = pageCookies,
                data = mapOf("id" to embedId),
                cacheTime = 0,
            )
        }
        val body = ajax.text
        if (body.contains("challenges.cloudflare.com", true) ||
            body.contains("cf-turnstile", true)
        ) {
            Log.d(WDT_TAG, "Turnstile doğrulaması istendi: $label | HTTP ${ajax.code} | ${body.take(300).replace("\n", " ")}")
            throw EmbedChallengeException(true)
        }
        if (!ajax.isSuccessful) {
            Log.d(WDT_TAG, "ajax/embed HTTP ${ajax.code} | $label | ${body.take(120)}")
            return null
        }

        // Kilitli kaynak: gövdede iframe yoksa kilit say (kısa süre sonra tekrar denenir)
        if (body.contains("embed-lock", true) && !body.contains("<iframe", true)) {
            Log.d(WDT_TAG, "Kaynak kilitli: $label | ${Jsoup.parse(body).text().take(120)}")
            throw EmbedChallengeException(false)
        }

        val frameEl = Jsoup.parse(body).selectFirst("iframe[src], iframe[data-src]")
        val frameSrc: String? = if (frameEl != null) {
            val s: String = frameEl.firstAttr("data-src", "src")
            s.replace("&amp;", "&")
        } else {
            Regex("""src\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                .find(body)?.groupValues?.getOrNull(1)
        }
        val first = fixUrlNull(frameSrc?.replace("\\/", "/")) ?: return null

        if (!first.contains("video.php", true)) return first

        val videoResponse = throttled(450) {
            app.get(
                first,
                headers = mapOf("User-Agent" to USER_AGENT, "Referer" to pageUrl),
                referer = pageUrl,
                cookies = pageCookies,
                allowRedirects = true,
                cacheTime = 0,
            )
        }
        val videoHtml = videoResponse.text
        if (looksChallengedPage(videoHtml)) throw EmbedChallengeException(true)
        if (!videoResponse.isSuccessful) return null

        val innerEl = Jsoup.parse(videoHtml).selectFirst("iframe#main-iframe, iframe[src]")
        val inner: String? = if (innerEl != null) {
            val s: String = innerEl.attr("src")
            s.replace("&amp;", "&")
        } else {
            Regex("""src=["'](https?://[^"']+)["']""", RegexOption.IGNORE_CASE)
                .find(videoHtml)?.groupValues?.getOrNull(1)
        }
        val innerUrl = fixUrlNull(inner) ?: return null
        return if (innerUrl.startsWith("about:")) null else innerUrl
    }

    private suspend fun resolveWanted(
        kind: WantedKind,
        url: String,
        label: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        emit: (ExtractorLink) -> Unit,
    ): Boolean {
        val ok = runCatching {
            when (kind) {
                WantedKind.OK -> resolveBulgu(url, label, emit)
                WantedKind.ABSTREAM -> resolveAbstream(url, label, subtitleCallback, emit)
                WantedKind.STREAMCASH -> resolveStreamCash(url, label, emit)
                WantedKind.MOLY -> resolveVidmoly(url, label, subtitleCallback, emit)
            }
        }.getOrElse {
            Log.w(WDT_TAG, "$label çözücü hatası: ${it.message}")
            false
        }
        if (ok) return true
        return resolveFallback(url, "$mainUrl/", label, subtitleCallback, emit, 0)
    }

    // Hedef dışı / yedek sunucular: yerleşik extractor'lar + genel tarama
    private suspend fun resolveFallback(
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
        val host = hostOf(u)
        if (host.isBlank()) return false

        if (host.contains("dtpasn")) {
            if (runCatching { resolveFirePlayer(u, label, emit) }.getOrDefault(false)) return true
        }
        if (tryBuiltin(u, referer, subtitleCallback, emit)) return true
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

    // ---------------- yardımcılar ----------------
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

    private fun scrapeSubs(text: String, subtitleCallback: (SubtitleFile) -> Unit) {
        Regex("""https?://[^\s"'<>\\]+?\.(?:vtt|srt)(?:\?[^\s"'<>\\]*)?""", RegexOption.IGNORE_CASE)
            .findAll(text).map { it.value }.distinct()
            .filterNot { sub ->
                sub.contains("slides", true) || sub.contains("_sli", true) ||
                    sub.contains("empty.srt", true) || sub.contains("thumb", true)
            }
            .forEach { sub ->
                runCatching { subtitleCallback(SubtitleFile("Türkçe", sub)) }
            }
    }

    private suspend fun emitLink(
        url: String,
        label: String,
        type: ExtractorLinkType,
        emit: (ExtractorLink) -> Unit,
        referer: String = "",
        extraHeaders: Map<String, String> = emptyMap(),
        qualityValue: Int = Qualities.Unknown.value,
    ) {
        val hdr = HashMap<String, String>()
        hdr.putAll(extraHeaders)
        if (referer.isNotBlank()) hdr["Referer"] = referer
        emit(
            newExtractorLink(
                source = name,
                name = "$name - $label",
                url = url,
                type = type,
            ) {
                this.quality = qualityValue
                this.referer = referer
                this.headers = hdr
            }
        )
    }

    // ---------------- 1) Odnoklassniki (bulgu.net/ok) ----------------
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
        val text = unescapeJs(html)

        val entries = ArrayList<Pair<String, String?>>()
        val blockRegex = Regex("""\{[^{}]*?/ok/redirect[^{}]*?\}""", RegexOption.DOT_MATCHES_ALL)
        for (block in blockRegex.findAll(text)) {
            val path = Regex("""["']?(?:url|file|src)["']?\s*:\s*["']([^"']*?/ok/redirect[^"']*)["']""")
                .find(block.value)?.groupValues?.getOrNull(1) ?: continue
            val qn = Regex("""["']?name["']?\s*:\s*["']([^"']+)["']""")
                .find(block.value)?.groupValues?.getOrNull(1)
            entries.add(path to qn)
        }
        if (entries.isEmpty()) {
            for (m in Regex("""["']([^"']*?/ok/redirect[^"']*)["']""").findAll(text)) {
                entries.add(m.groupValues[1] to null)
            }
        }
        if (entries.isEmpty()) return false

        val distinct = entries.distinctBy { it.first }
        var got = false
        for ((path, qn) in distinct.asReversed()) {
            val abs = absolutizePlayerUrl(path, embedUrl) ?: continue
            val shown = if (distinct.size > 1 && !qn.isNullOrBlank()) "$label $qn" else label
            emitLink(
                abs, shown, ExtractorLinkType.VIDEO, emit,
                referer = mainUrl,
                qualityValue = getQualityFromName(qn),
            )
            got = true
        }
        return got
    }

    // ---------------- 2) Abstream ----------------
    private suspend fun resolveAbstream(
        embedUrl: String,
        label: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        emit: (ExtractorLink) -> Unit,
    ): Boolean {
        val html = app.get(
            embedUrl,
            headers = mapOf("User-Agent" to USER_AGENT, "Referer" to "$mainUrl/"),
            referer = "$mainUrl/",
        ).text

        var text = html
        if (text.contains("eval(function(p,a,c,k,e", true)) {
            text += "\n" + runCatching { getAndUnpack(html) }.getOrDefault("")
        }
        text = unescapeJs(text)

        val m3u8s = Regex("""["'](https?://[^"'\s<>]+\.m3u8[^"'\s<>]*)["']""", RegexOption.IGNORE_CASE)
            .findAll(text).map { it.groupValues[1] }.distinct().toList()
        if (m3u8s.isEmpty()) {
            Log.d(WDT_TAG, "Abstream m3u8 yok | len=${html.length} | ${html.take(200).replace("\n", " ")}")
            return false
        }

        var got = false
        for (m in m3u8s) {
            emitLink(
                m, label, ExtractorLinkType.M3U8, emit,
                referer = "https://abstream.to",
            )
            got = true
        }
        scrapeSubs(text, subtitleCallback)
        return got
    }

    // ---------------- 3) Streamcash ("Diğer") ----------------
    private suspend fun resolveStreamCash(
        embedUrl: String,
        label: String,
        emit: (ExtractorLink) -> Unit,
    ): Boolean {
        val html = runCatching {
            app.get(
                embedUrl,
                headers = mapOf("User-Agent" to USER_AGENT, "Referer" to "$mainUrl/"),
                referer = "$mainUrl/",
            ).text
        }.getOrNull().orEmpty()

        var stream: String? = null

        val b64 = Regex("""window\.__PCr\s*=\s*['"]([^'"]+)['"]""").find(html)
            ?.groupValues?.getOrNull(1)
        if (b64 != null) {
            stream = runCatching {
                val clean = b64.replace('-', '+').replace('_', '/')
                val padded = clean + "=".repeat((4 - clean.length % 4) % 4)
                val decoded = String(
                    android.util.Base64.decode(padded, android.util.Base64.DEFAULT),
                    Charsets.UTF_8,
                )
                Regex(""""src"\s*:\s*"([^"]+)"""").find(decoded)
                    ?.groupValues?.getOrNull(1)?.replace("\\/", "/")
            }.getOrNull()
        }

        if (stream.isNullOrBlank()) {
            stream = mediaRegex.find(unescapeJs(html))?.value
        }

        if (stream.isNullOrBlank()) {
            // Bilinen düzen: embed/<id> -> cdn.streamcash.to/videos/<id>/index.m3u8
            val id = embedUrl.substringAfterLast('/').substringBefore('?').substringBefore('#')
            val dead = html.contains("not found", true) || html.contains("deleted", true)
            if (id.isNotBlank() && !dead) {
                stream = "https://cdn.streamcash.to/videos/$id/index.m3u8"
            }
        }

        val s = stream ?: return false
        emitLink(s, label, mediaType(s, true), emit)
        return true
    }

    // ---------------- 4) Moly (Vidmoly) ----------------
    private suspend fun resolveVidmoly(
        embedUrl: String,
        label: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        emit: (ExtractorLink) -> Unit,
    ): Boolean {
        val id = Regex("""embed-([A-Za-z0-9]+)""").find(embedUrl)?.groupValues?.getOrNull(1)
        val candidates = LinkedHashSet<String>()
        candidates.add(embedUrl)
        if (id != null) {
            for (d in listOf("vidmoly.biz", "vidmoly.to", "vidmoly.net")) {
                candidates.add("https://$d/embed-$id.html")
            }
        }

        for (candidate in candidates) {
            val html = runCatching {
                app.get(
                    candidate,
                    headers = mapOf(
                        "User-Agent" to USER_AGENT,
                        "Referer" to "$mainUrl/",
                        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
                        "Accept-Language" to "tr-TR,tr;q=0.9,en-US;q=0.8,en;q=0.7",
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
            mediaRegex.findAll(text).forEach { found.add(it.value) }
            Regex("""["']?file["']?\s*:\s*["']([^"']+?\.(?:m3u8|mp4)[^"']*)["']""", RegexOption.IGNORE_CASE)
                .findAll(text).forEach { m ->
                    absolutizePlayerUrl(m.groupValues[1], candidate)?.let { found.add(it) }
                }

            Log.d(WDT_TAG, "Vidmoly: $candidate -> html=${html.length} medya=${found.size}")
            if (found.isEmpty()) {
                if (html.length < 3000) Log.d(WDT_TAG, "Vidmoly gövde: ${html.take(250).replace("\n", " ")}")
                continue
            }

            var got = false
            for (m in found) {
                emitLink(
                    m, label, mediaType(m), emit,
                    referer = candidate,
                    extraHeaders = mapOf("User-Agent" to USER_AGENT),
                )
                got = true
            }
            scrapeSubs(text, subtitleCallback)
            if (got) return true
        }
        return false
    }

    // ---------------- Yedek: dtpasn.asia FirePlayer (WDT) ----------------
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

    // ---------------- Yedek: genel çözücü ----------------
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
            if (resolveFallback(frame, url, label, subtitleCallback, emit, depth + 1)) return true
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
            .findAll(text).forEach { medias.add(it.value) }
        Regex("""["'](?:file|src|url|source|videoSource)["']?\s*[:=]\s*["']([^"']+\.(?:m3u8|mp4|mpd)[^"']*)["']""",
            RegexOption.IGNORE_CASE)
            .findAll(text).forEach { m ->
                absolutizePlayerUrl(m.groupValues[1], pageUrl)?.let { medias.add(it) }
            }

        var got = false
        for (media in medias) {
            emitStream(media, pageUrl, label, mediaType(media), emit)
            got = true
        }
        scrapeSubs(text, subtitleCallback)
        return got
    }

    private fun mediaType(url: String, hlsHint: Boolean = false): ExtractorLinkType = when {
        url.contains(".mpd", true) -> ExtractorLinkType.DASH
        hlsHint || url.contains(".m3u8", true) || url.contains("master.txt", true) ||
            url.contains("/play-tt/", true) ||
            Regex("""\.txt(?:\?|$)""", RegexOption.IGNORE_CASE).containsMatchIn(url) ->
            ExtractorLinkType.M3U8
        else -> ExtractorLinkType.VIDEO
    }

    private suspend fun emitStream(
        url: String,
        referer: String,
        label: String,
        type: ExtractorLinkType,
        emit: (ExtractorLink) -> Unit,
        userAgent: String = USER_AGENT,
    ) {
        val h = hostOf(url)
        val effRef: String = when {
            h.endsWith("vmpx.online") || h.contains("vidmoly") -> "https://vidmoly.biz/"
            h.endsWith("streambucket.xyz") -> "https://abstream.to/"
            h.endsWith("turboembed.com") -> "https://turboembed.com/"
            h.startsWith("vkvd") -> "https://vk.com/"
            h.endsWith("googleapis.com") -> ""
            else -> referer
        }
        val hdr = HashMap<String, String>()
        hdr["User-Agent"] = userAgent
        if (effRef.isNotBlank()) {
            hdr["Referer"] = effRef
            val origin = runCatching {
                java.net.URI(effRef).let { "${it.scheme}://${it.host}" }
            }.getOrDefault("")
            if (origin.startsWith("http")) hdr["Origin"] = origin
        }
        emit(
            newExtractorLink(
                source = name,
                name = "$name - $label",
                url = url,
                type = type,
            ) {
                quality = Qualities.Unknown.value
                this.referer = effRef
                headers = hdr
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
