package com.bymesut1

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.LoadResponse.Companion.addActors
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Element

class Dizci : MainAPI() {
    override var mainUrl = "https://dizci.net"
    override var name = "Dızcı"
    override var lang = "tr"
    override val hasMainPage = true
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    // ---------------------------------------------------------------- KATALOGLAR
    override val mainPage = mainPageOf(
        "$mainUrl/filmler/?sirala=latest" to "Yeni Eklenen Filmler",
        "$mainUrl/filmler/?sirala=popular" to "Popüler Filmler",
        "$mainUrl/filmler/?sirala=imdb" to "IMDb Puanı Yüksek Filmler",
        "$mainUrl/diziler/?sirala=latest" to "Yeni Diziler",
        "$mainUrl/diziler/?sirala=popular" to "Popüler Diziler",
        "$mainUrl/diziler/?durum=1" to "Devam Eden Diziler",
        "$mainUrl/turkce-dublaj/" to "Türkçe Dublajlı Filmler",
        "$mainUrl/altyazili-filmler/" to "Türkçe Altyazılı Filmler",
        "$mainUrl/tur/aksiyon/" to "Aksiyon",
        "$mainUrl/tur/animasyon/" to "Animasyon",
        "$mainUrl/tur/aile/" to "Aile",
        "$mainUrl/tur/belgesel/" to "Belgesel",
        "$mainUrl/tur/bilim-kurgu/" to "Bilim Kurgu",
        "$mainUrl/tur/dram/" to "Dram",
        "$mainUrl/tur/fantastik/" to "Fantastik",
        "$mainUrl/tur/gerilim/" to "Gerilim",
        "$mainUrl/tur/gizem/" to "Gizem",
        "$mainUrl/tur/komedi/" to "Komedi",
        "$mainUrl/tur/korku/" to "Korku",
        "$mainUrl/tur/macera/" to "Macera",
        "$mainUrl/tur/romantik/" to "Romantik",
        "$mainUrl/tur/suc/" to "Suç",
        "$mainUrl/tur/savas/" to "Savaş",
        "$mainUrl/tur/tarih/" to "Tarih"
    )

    private fun pageUrl(base: String, page: Int): String {
        if (page <= 1) return base
        return base + (if ("?" in base) "&" else "?") + "page=$page"
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val doc = app.get(pageUrl(request.data, page)).document
        val items = doc.select("article.movie-card")
            .mapNotNull { it.toSearchResult() }
            .distinctBy { it.url }
        val hasNext = doc.selectFirst("nav.pagination a[aria-label^=Sonraki]") != null
        return newHomePageResponse(request.name, items, hasNext)
    }

    private fun Element.toSearchResult(): SearchResponse? {
        val a = selectFirst("a.movie-card-link") ?: return null
        val href = fixUrl(a.attr("href"))
        val title = selectFirst(".movie-card-title")?.text()?.trim()
        if (title.isNullOrBlank()) return null
        val poster = fixUrlNull(selectFirst("img")?.attr("src"))
        return if ("/dizi/" in href) {
            newTvSeriesSearchResponse(title, href, TvType.TvSeries) { this.posterUrl = poster }
        } else {
            newMovieSearchResponse(title, href, TvType.Movie) { this.posterUrl = poster }
        }
    }

    // ---------------------------------------------------------------------- ARAMA
    override suspend fun search(query: String): List<SearchResponse> {
        val text = app.get(
            "$mainUrl/api/search/?q=${java.net.URLEncoder.encode(query, "UTF-8")}",
            headers = mapOf("Accept" to "application/json"),
            referer = "$mainUrl/ara/"
        ).text

        val json = org.json.JSONObject(text)
        val out = ArrayList<SearchResponse>()

        val movies = json.optJSONArray("movies")
        if (movies != null) {
            for (i in 0 until movies.length()) {
                val o = movies.optJSONObject(i) ?: continue
                val href = o.optString("href")
                val title = o.optString("title")
                if (href.isBlank() || title.isBlank()) continue
                val poster = o.optString("poster")
                out.add(newMovieSearchResponse(title, fixUrl(href), TvType.Movie) {
                    this.posterUrl = fixUrlNull(poster.ifBlank { null })
                })
            }
        }

        val series = json.optJSONArray("series")
        if (series != null) {
            for (i in 0 until series.length()) {
                val o = series.optJSONObject(i) ?: continue
                val href = o.optString("href")
                val title = o.optString("title")
                if (href.isBlank() || title.isBlank()) continue
                val poster = o.optString("poster")
                out.add(newTvSeriesSearchResponse(title, fixUrl(href), TvType.TvSeries) {
                    this.posterUrl = fixUrlNull(poster.ifBlank { null })
                })
            }
        }
        return out
    }

    // ----------------------------------------------------------------------- LOAD
    private fun org.jsoup.nodes.Document.creditChips(label: String) =
        select(".credit-block").firstOrNull { it.selectFirst("strong")?.text()?.trim() == label }
            ?.select(".chip-list > *")

    override suspend fun load(url: String): LoadResponse? {
        val doc = app.get(url).document
        val isSeries = "/dizi/" in url
        val title = doc.selectFirst("h1")?.text()?.trim() ?: return null

        val poster = fixUrlNull(
            doc.selectFirst(if (isSeries) ".series-hero-poster img" else ".detail-poster img")
                ?.attr("src")
        )
        val plot = if (isSeries) doc.selectFirst(".series-description p")?.text()
        else doc.selectFirst("p.detail-lead")?.text()
        val tags = doc.creditChips("Türler")?.map { it.text() }
        val actors = doc.creditChips("Oyuncular")?.map { it.ownText().ifBlank { it.text() } }
            ?.filter { it.isNotBlank() }

        if (!isSeries) {
            val facts = doc.select("dl.movie-facts div")
            fun fact(k: String) = facts.firstOrNull { it.selectFirst("dt")?.text()?.trim() == k }
                ?.selectFirst("dd")?.text()?.trim()

            val year = fact("Yıl")?.toIntOrNull()
            val dur = fact("Süre")
            val minutes = dur?.let {
                val h = Regex("(\\d+)\\s*sa").find(it)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                val m = Regex("(\\d+)\\s*dk").find(it)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                (h * 60 + m).takeIf { total -> total > 0 }
            }
            val imdb = doc.selectFirst(".imdb-fact")?.text()?.trim()

            return newMovieLoadResponse(title, url, TvType.Movie, url) {
                this.posterUrl = poster
                this.plot = plot
                this.year = year
                this.tags = tags
                this.duration = minutes
                this.score = Score.from10(imdb)
                addActors(actors)
            }
        }

        // ---- DİZİ
        val factsText = doc.selectFirst(".series-hero-facts")?.text().orEmpty()
        val imdb = Regex("IMDb\\s*([\\d.]+)").find(factsText)?.groupValues?.get(1)
        val year = doc.select(".series-hero-facts span").map { it.text().trim() }
            .firstOrNull { Regex("^\\d{4}").containsMatchIn(it) }?.take(4)?.toIntOrNull()

        val seasonUrls = doc.select(".season-strip a[href]").map { fixUrl(it.attr("href")) }
            .ifEmpty { listOf(fixUrl(url.trimEnd('/') + "/sezon/1/")) }

        val episodes = seasonUrls.amap { seasonUrl -> fetchSeasonEpisodes(seasonUrl) }
            .flatten()
            .distinctBy { it.data }
            .sortedWith(compareBy({ it.season ?: 0 }, { it.episode ?: 0 }))

        return newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodes) {
            this.posterUrl = poster
            this.plot = plot
            this.year = year
            this.tags = tags
            this.score = Score.from10(imdb)
            addActors(actors)
        }
    }

    private suspend fun fetchSeasonEpisodes(seasonUrl: String): List<Episode> {
        val list = ArrayList<Episode>()
        var next: String? = seasonUrl
        var guard = 0
        val seen = HashSet<String>()
        while (next != null && seen.add(next) && guard++ < 80) {
            val d = app.get(next).document
            d.select("article.episode-card a[href*=/bolum/]").forEach { a ->
                val href = fixUrl(a.attr("href"))
                val m = Regex("/sezon/(\\d+)/bolum/(\\d+)").find(href)
                val s = m?.groupValues?.get(1)?.toIntOrNull()
                val e = m?.groupValues?.get(2)?.toIntOrNull()
                val epName = a.selectFirst(".episode-copy > strong")?.text()?.trim()
                list.add(newEpisode(href) {
                    this.name = epName
                    this.season = s
                    this.episode = e
                })
            }
            next = d.selectFirst("nav.pagination a[aria-label^=Sonraki]")
                ?.attr("href")?.takeIf { it.isNotBlank() }?.let { fixUrl(it) }
        }
        return list
    }

    // ------------------------------------------------------------ VİDEO KAYNAKLARI
    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val raw = app.get(data, referer = "$mainUrl/").text
        // Next.js (RSC) verisi içine kaçışlı gömülü: \"embedUrl\":\"...\"
        val text = raw.replace("\\\"", "\"").replace("\\u0026", "&").replace("\\/", "/")

        val versionRe = Regex("\"language\":\"(dub|sub)\",\"sources\":\\[(.*?)\\]")
        val objRe = Regex("\\{[^{}]*\\}")
        fun field(obj: String, key: String) =
            Regex("\"$key\":\"(.*?)\"").find(obj)?.groupValues?.get(1)

        val done = HashSet<String>()
        var found = false

        for (v in versionRe.findAll(text)) {
            val langLabel = if (v.groupValues[1] == "dub") "Dublaj" else "Altyazı"
            for (o in objRe.findAll(v.groupValues[2])) {
                val obj = o.value
                val embed = field(obj, "embedUrl") ?: continue
                if (!done.add("$langLabel|$embed")) continue
                val edition = field(obj, "edition")?.let { " $it" } ?: ""
                val label = "$langLabel$edition"
                val host = embed.lowercase()
                found = true
                try {
                    when {
                        "vidmoly" in host -> jwHls(embed, "$label VidMoly", callback)
                        "rubyvidhub" in host || "streamruby" in host || "nuvorel" in host ->
                            jwHls(embed, "$label StreamRuby", callback)
                        "dzen.ru" in host -> Unit // desteklenmiyor
                        else -> loadExtractor(embed, "$mainUrl/", subtitleCallback, callback)
                    }
                } catch (_: Throwable) {
                }
            }
        }
        return found
    }

    /** JWPlayer tabanlı embed sayfalarından (VidMoly, StreamRuby) master.m3u8 çıkarır. */
    private suspend fun jwHls(embedUrl: String, label: String, callback: (ExtractorLink) -> Unit) {
        val res = app.get(embedUrl, referer = "$mainUrl/")
        val fileRe = Regex("""file\s*:\s*["']([^"']+\.m3u8[^"']*)["']""")
        var m3u8 = fileRe.find(res.text)?.groupValues?.get(1)
        if (m3u8 == null && res.text.contains("eval(function(p,a,c,k,e,d)")) {
            m3u8 = fileRe.find(getAndUnpack(res.text))?.groupValues?.get(1)
        }
        if (m3u8 == null) return
        m3u8 = m3u8.replace("\\/", "/").replace("&amp;", "&")

        val base = Regex("^(https?://[^/]+)").find(res.url)?.value
            ?: Regex("^(https?://[^/]+)").find(embedUrl)?.value ?: mainUrl
        for (link in M3u8Helper.generateM3u8(
            source = label,
            streamUrl = m3u8,
            referer = "$base/",
            headers = mapOf("Origin" to base)
        )) {
            callback(link)
        }
    }
}
