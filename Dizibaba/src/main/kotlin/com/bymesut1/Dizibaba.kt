package com.bymesut1

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.json.JSONObject
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale

class Dizibaba : MainAPI() {
    override var mainUrl = "https://dizibaba.biz"
    override var name = "Dizibaba"
    override val hasMainPage = true
    override var lang = "tr"
    override val hasQuickSearch = false
    override val supportedTypes = setOf(TvType.TvSeries, TvType.Movie)

    // TMDB
    private val tmdbKey = "000316508321ce461cf81e7c6815eec7"
    private val tmdbApi = "https://api.themoviedb.org/3"
    private val tmdbImg = "https://image.tmdb.org/t/p"

    private val ua =
        "Mozilla/5.0 (Linux; Android 13; 21081111RG) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/158.0.8127.92 Mobile Safari/537.36"

    private val baseHeaders = mapOf(
        "User-Agent" to ua,
        "Accept-Language" to "tr-TR,tr;q=0.9,en;q=0.8"
    )

    // ------------------------------------------------------------------
    // KATEGORİLER
    // ------------------------------------------------------------------
    override val mainPage = mainPageOf(
        "$mainUrl/diziler" to "Diziler",
        "$mainUrl/filmler" to "Filmler",
        "$mainUrl/yerli-turk-dizileri" to "Yerli Diziler",
        "$mainUrl/yerli-turk-filmleri" to "Yerli Filmler",
        "$mainUrl/imdb-top-250" to "IMDB Top 250",

        "$mainUrl/platform/netflix" to "Netflix",
        "$mainUrl/platform/amazon-prime" to "Amazon Prime",
        "$mainUrl/platform/disney" to "Disney+",
        "$mainUrl/platform/hbo-max" to "HBO Max",
        "$mainUrl/platform/apple-tv" to "Apple TV+",
        "$mainUrl/platform/exxen" to "Exxen",
        "$mainUrl/platform/blutv" to "BluTV",
        "$mainUrl/platform/gain" to "Gain",
        "$mainUrl/platform/tod" to "TOD",
        "$mainUrl/platform/tabii" to "tabii",
        "$mainUrl/platform/paramount-plus" to "Paramount+",
        "$mainUrl/platform/hulu" to "Hulu",
        "$mainUrl/platform/trt-1" to "TRT 1",
        "$mainUrl/platform/show-tv" to "Show TV",
        "$mainUrl/platform/star-tv" to "Star TV",
        "$mainUrl/platform/atv" to "ATV",
        "$mainUrl/platform/kanal-d" to "Kanal D",
        "$mainUrl/platform/tv8" to "TV8",

        "$mainUrl/tur/aksiyon" to "Aksiyon",
        "$mainUrl/tur/aksiyon-macera" to "Aksiyon & Macera",
        "$mainUrl/tur/komedi" to "Komedi",
        "$mainUrl/tur/dram" to "Dram",
        "$mainUrl/tur/gerilim" to "Gerilim",
        "$mainUrl/tur/korku" to "Korku",
        "$mainUrl/tur/bilim-kurgu" to "Bilim-Kurgu",
        "$mainUrl/tur/bilim-kurgu-fantastik" to "Bilim Kurgu & Fantazi",
        "$mainUrl/tur/fantastik" to "Fantastik",
        "$mainUrl/tur/macera" to "Macera",
        "$mainUrl/tur/suc" to "Suç",
        "$mainUrl/tur/gizem" to "Gizem",
        "$mainUrl/tur/romantik" to "Romantik",
        "$mainUrl/tur/aile" to "Aile",
        "$mainUrl/tur/animasyon" to "Animasyon",
        "$mainUrl/tur/belgesel" to "Belgesel",
        "$mainUrl/tur/biyografi" to "Biyografi",
        "$mainUrl/tur/tarih" to "Tarih",
        "$mainUrl/tur/savas" to "Savaş",
        "$mainUrl/tur/savas-politika" to "Savaş & Politik",
        "$mainUrl/tur/western" to "Vahşi Batı",
        "$mainUrl/tur/muzik" to "Müzik",
        "$mainUrl/tur/cocuklar" to "Çocuklar",
        "$mainUrl/tur/reality" to "Gerçeklik",
        "$mainUrl/tur/pembe-dizi" to "Pembe Dizi",
        "$mainUrl/tur/tv-film" to "TV Film",
        "$mainUrl/tur/talk" to "Talk"
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val url = if (page <= 1) {
            request.data
        } else {
            request.data + (if (request.data.contains("?")) "&" else "?") + "page=$page"
        }
        val doc = app.get(url, headers = baseHeaders, referer = "$mainUrl/").document
        val items = parseCards(doc)
        return newHomePageResponse(request.name, items, hasNext = items.isNotEmpty())
    }

    // ------------------------------------------------------------------
    // KART PARSE (sadece /film/ ve /category/ = film ve dizi)
    // ------------------------------------------------------------------
    private fun parseCards(doc: Document): List<SearchResponse> {
        val seen = HashSet<String>()
        return doc.select("a.group.block[href]")
            .mapNotNull { it.toCard() }
            .filter { seen.add(it.url) }
    }

    private fun Element.toCard(): SearchResponse? {
        val href = fixUrl(attr("href"))
        val isMovie = href.contains("/film/")
        val isSeries = href.contains("/category/")
        if (!isMovie && !isSeries) return null

        val title = selectFirst("h3")?.text()?.trim().orEmpty()
        if (title.isBlank()) return null

        val poster = selectFirst("img")?.attr("src")
            ?.takeIf { it.isNotBlank() }
            ?.replace("/w342/", "/w500/")
        val yearVal = Regex("""\d{4}""").find(selectFirst("p")?.text().orEmpty())
            ?.value?.toIntOrNull()

        return if (isMovie) {
            newMovieSearchResponse(title, href, TvType.Movie) {
                this.posterUrl = poster
                this.year = yearVal
            }
        } else {
            newTvSeriesSearchResponse(title, href, TvType.TvSeries) {
                this.posterUrl = poster
                this.year = yearVal
            }
        }
    }

    // ------------------------------------------------------------------
    // ARAMA
    // ------------------------------------------------------------------
    override suspend fun search(query: String): List<SearchResponse> {
        val out = LinkedHashMap<String, SearchResponse>()

        // 1) JSON öneri
        try {
            val txt = app.get(
                "$mainUrl/ara/oneri?q=${enc(query)}",
                headers = baseHeaders + mapOf(
                    "Accept" to "application/json",
                    "X-Requested-With" to "XMLHttpRequest"
                ),
                referer = "$mainUrl/"
            ).text
            val root = JSONObject(txt)
            val keys = root.keys()
            while (keys.hasNext()) {
                val arr = root.optJSONArray(keys.next()) ?: continue
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val u = o.optString("url")
                    val title = o.optString("title")
                    if (u.isBlank() || title.isBlank()) continue
                    val poster = o.optString("poster").takeIf { it.isNotBlank() }
                    val yearVal = Regex("""\d{4}""").find(o.optString("meta"))
                        ?.value?.toIntOrNull()
                    val r: SearchResponse? = when {
                        u.contains("/film/") -> newMovieSearchResponse(title, u, TvType.Movie) {
                            this.posterUrl = poster
                            this.year = yearVal
                        }
                        u.contains("/category/") -> newTvSeriesSearchResponse(title, u, TvType.TvSeries) {
                            this.posterUrl = poster
                            this.year = yearVal
                        }
                        else -> null
                    }
                    if (r != null) out.putIfAbsent(u, r)
                }
            }
        } catch (_: Exception) {
        }

        // 2) HTML arama sayfası
        try {
            val doc = app.get(
                "$mainUrl/ara?q=${enc(query)}",
                headers = baseHeaders,
                referer = "$mainUrl/"
            ).document
            parseCards(doc).forEach { out.putIfAbsent(it.url, it) }
        } catch (_: Exception) {
        }

        return out.values.toList()
    }

    // ------------------------------------------------------------------
    // LOAD
    // ------------------------------------------------------------------
    override suspend fun load(url: String): LoadResponse? {
        val doc = app.get(url, headers = baseHeaders, referer = "$mainUrl/").document
        return if (url.contains("/film/")) loadMovie(url, doc) else loadSeries(url, doc)
    }

    // ---------------- FİLM (bilgi + oyuncu adı/görseli siteden) ----------------
    private suspend fun loadMovie(url: String, doc: Document): LoadResponse? {
        val ld = ldNode(doc, "Movie")
        val title = doc.selectFirst("h1")?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: ld?.optString("name")?.takeIf { it.isNotBlank() }
            ?: return null

        val poster = ld?.optString("image")?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("meta[property=og:image]")?.attr("content")
        val backdrop = doc.selectFirst("meta[property=og:image]")?.attr("content")
        val plot = doc.selectFirst("p.leading-relaxed.max-w-3xl")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: ld?.optString("description")
        val yearVal = ld?.optString("datePublished")?.take(4)?.toIntOrNull()
        val tagList = jsonStrings(ld?.optJSONArray("genre"))
        val minutes = parseIsoDuration(ld?.optString("duration"))

        // Oyuncular: isim + görsel (+ rol)
        val actorList = doc.select("#cast-grid a[href*=/oyuncu/]").mapNotNull { a ->
            val ps = a.select("p")
            val actorName = ps.firstOrNull()?.text()?.trim().orEmpty()
            if (actorName.isBlank()) return@mapNotNull null
            val img = a.selectFirst("img")?.attr("src")?.takeIf { it.isNotBlank() }
            val role = ps.getOrNull(1)?.text()?.trim()?.takeIf { it.isNotBlank() }
            ActorData(Actor(actorName, img), roleString = role)
        }

        return newMovieLoadResponse(title, url, TvType.Movie, url) {
            this.posterUrl = poster
            this.backgroundPosterUrl = backdrop
            this.year = yearVal
            this.plot = plot
            this.tags = tagList
            this.duration = minutes
            this.actors = actorList
        }
    }

    // ---------------- DİZİ (bilgi + bölüm detayı TMDB, liste siteden) ----------------
    private data class SiteEp(
        val href: String,
        val season: Int,
        val episode: Int,
        val name: String?,
        val img: String?
    )

    private suspend fun loadSeries(url: String, doc: Document): LoadResponse? {
        val ld = ldNode(doc, "TVSeries")
        val siteTitle = doc.selectFirst("h1")?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: ld?.optString("name")?.takeIf { it.isNotBlank() }
            ?: return null
        val altTitle = ld?.optString("alternateName")?.takeIf { it.isNotBlank() }
        val siteYear = ld?.optString("startDate")?.take(4)?.toIntOrNull()
        val sitePoster = ld?.optString("image")?.takeIf { it.isNotBlank() }
        val sitePlot = ld?.optString("description")?.takeIf { it.isNotBlank() }
        val siteTags = jsonStrings(ld?.optJSONArray("genre"))

        // ---- Sitedeki sezon + bölümler (sadece sitede olanlar) ----
        val base = url.substringBefore("?").trimEnd('/')
        val seasonNums = doc.select("a[href*=sezon=]").mapNotNull {
            Regex("""[?&]sezon=(\d+)""").find(it.attr("href"))?.groupValues?.get(1)?.toIntOrNull()
        }.distinct().sorted()

        val siteEps = ArrayList<SiteEp>()
        if (seasonNums.isEmpty()) {
            siteEps.addAll(parseSiteEpisodes(doc))
        } else {
            val pages = coroutineScope {
                seasonNums.map { n ->
                    async {
                        runCatching {
                            app.get(
                                "$base/?sezon=$n",
                                headers = baseHeaders,
                                referer = url
                            ).document
                        }.getOrNull()
                    }
                }.awaitAll()
            }
            pages.filterNotNull().forEach { siteEps.addAll(parseSiteEpisodes(it)) }
        }
        val uniqueEps = siteEps
            .distinctBy { it.season * 10000 + it.episode }
            .sortedWith(compareBy({ it.season }, { it.episode }))

        // ---- TMDB ----
        val tmdbId = findTmdbTv(siteTitle, altTitle, siteYear)
        var tmdbInfo: JSONObject? = null
        if (tmdbId != null) {
            tmdbInfo = runCatching {
                JSONObject(
                    app.get(
                        "$tmdbApi/tv/$tmdbId?api_key=$tmdbKey&language=tr-TR&append_to_response=credits"
                    ).text
                )
            }.getOrNull()
        }

        // sezon detayları (sadece sitede bulunan sezonlar için)
        val seasonsWanted = uniqueEps.map { it.season }.distinct()
        val tmdbSeasons = HashMap<Int, Map<Int, JSONObject>>()
        if (tmdbId != null) {
            val res = coroutineScope {
                seasonsWanted.map { sn ->
                    async {
                        sn to runCatching {
                            val j = JSONObject(
                                app.get(
                                    "$tmdbApi/tv/$tmdbId/season/$sn?api_key=$tmdbKey&language=tr-TR"
                                ).text
                            )
                            val arr = j.optJSONArray("episodes")
                            val m = HashMap<Int, JSONObject>()
                            if (arr != null) {
                                for (i in 0 until arr.length()) {
                                    val e = arr.optJSONObject(i) ?: continue
                                    m[e.optInt("episode_number")] = e
                                }
                            }
                            m as Map<Int, JSONObject>
                        }.getOrNull()
                    }
                }.awaitAll()
            }
            res.forEach { (sn, m) -> if (m != null) tmdbSeasons[sn] = m }
        }

        val episodes = uniqueEps.map { se ->
            val t = tmdbSeasons[se.season]?.get(se.episode)
            val tName = t?.optString("name")?.takeIf { it.isNotBlank() }
            val tOverview = t?.optString("overview")?.takeIf { it.isNotBlank() }
            val tStill = t?.optString("still_path")?.takeIf { it.isNotBlank() && it != "null" }
                ?.let { "$tmdbImg/w500$it" }
            val tAir = t?.optString("air_date")?.takeIf { it.isNotBlank() }
            val tRuntime = t?.optInt("runtime", 0)?.takeIf { it > 0 }

            newEpisode(se.href) {
                this.name = tName ?: se.name
                this.season = se.season
                this.episode = se.episode
                this.posterUrl = tStill ?: se.img
                this.description = tOverview
                this.runTime = tRuntime
                this.date = parseDate(tAir)
            }
        }

        // ---- Dizi bilgileri (TMDB öncelikli, yoksa site) ----
        val tTitle = tmdbInfo?.optString("name")?.takeIf { it.isNotBlank() } ?: siteTitle
        val tPoster = tmdbInfo?.optString("poster_path")?.takeIf { it.isNotBlank() && it != "null" }
            ?.let { "$tmdbImg/w500$it" } ?: sitePoster
        val tBackdrop = tmdbInfo?.optString("backdrop_path")?.takeIf { it.isNotBlank() && it != "null" }
            ?.let { "$tmdbImg/w1280$it" }
        val tPlot = tmdbInfo?.optString("overview")?.takeIf { it.isNotBlank() } ?: sitePlot
        val tYear = tmdbInfo?.optString("first_air_date")?.take(4)?.toIntOrNull() ?: siteYear
        val tTags = run {
            val arr = tmdbInfo?.optJSONArray("genres")
            val l = ArrayList<String>()
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.optString("name")?.takeIf { it.isNotBlank() }?.let { l.add(it) }
                }
            }
            if (l.isEmpty()) siteTags else l
        }
        val tRuntimeSeries = tmdbInfo?.optJSONArray("episode_run_time")?.optInt(0, 0)?.takeIf { it > 0 }

        val tActors = run {
            val arr = tmdbInfo?.optJSONObject("credits")?.optJSONArray("cast")
            val l = ArrayList<ActorData>()
            if (arr != null) {
                for (i in 0 until minOf(arr.length(), 20)) {
                    val c = arr.optJSONObject(i) ?: continue
                    val n = c.optString("name")
                    if (n.isBlank()) continue
                    val img = c.optString("profile_path").takeIf { it.isNotBlank() && it != "null" }
                        ?.let { "$tmdbImg/w185$it" }
                    val role = c.optString("character").takeIf { it.isNotBlank() }
                    l.add(ActorData(Actor(n, img), roleString = role))
                }
            }
            l
        }

        return newTvSeriesLoadResponse(tTitle, url, TvType.TvSeries, episodes) {
            this.posterUrl = tPoster
            this.backgroundPosterUrl = tBackdrop
            this.year = tYear
            this.plot = tPlot
            this.tags = tTags
            this.duration = tRuntimeSeries
            this.actors = tActors
        }
    }

    private fun parseSiteEpisodes(doc: Document): List<SiteEp> {
        val rx = Regex("""(\d+)\.\s*Sezon\s*(\d+)\.\s*B""")
        return doc.select("#bolumler a[href]").mapNotNull { a ->
            val href = a.attr("href")
            if (href.contains("sezon=")) return@mapNotNull null
            val m = rx.find(a.text()) ?: return@mapNotNull null
            val s = m.groupValues[1].toIntOrNull() ?: return@mapNotNull null
            val e = m.groupValues[2].toIntOrNull() ?: return@mapNotNull null
            SiteEp(
                href = fixUrl(href),
                season = s,
                episode = e,
                name = a.selectFirst("p")?.text()?.trim()?.takeIf { it.isNotBlank() },
                img = a.selectFirst("img")?.attr("src")?.takeIf { it.isNotBlank() }
            )
        }
    }

    private suspend fun findTmdbTv(title: String, alt: String?, year: Int?): Int? {
        val queries = listOfNotNull(title, alt).distinct()
        for (withYear in listOf(true, false)) {
            if (withYear && year == null) continue
            for (q in queries) {
                val u = "$tmdbApi/search/tv?api_key=$tmdbKey&language=tr-TR&query=${enc(q)}" +
                        (if (withYear) "&first_air_date_year=$year" else "")
                val id = runCatching {
                    val arr = JSONObject(app.get(u).text).optJSONArray("results")
                    if (arr != null && arr.length() > 0) arr.getJSONObject(0).optInt("id") else 0
                }.getOrDefault(0)
                if (id > 0) return id
            }
        }
        return null
    }

    // ------------------------------------------------------------------
    // LİNKLER (pilavyerplay embed -> window.__PLAYER__ -> master m3u8 + altyazı)
    // ------------------------------------------------------------------
    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val page = app.get(data, headers = baseHeaders, referer = "$mainUrl/").text

        val tokens = Regex("""data-pv\s*=\s*["']([^"']+)["']""")
            .findAll(page).map { it.groupValues[1] }.distinct().toList()
        if (tokens.isEmpty()) return false

        val host = Regex("""https?://([a-zA-Z0-9.\-]+)/assets/js/core\.js""")
            .find(page)?.groupValues?.get(1) ?: "pilavyerplay.top"

        var found = false
        for (tk in tokens) {
            val embed = "https://$host/assets/js/s.php?s=$tk"
            val html = runCatching {
                app.get(embed, headers = baseHeaders, referer = data).text
            }.getOrNull() ?: continue

            val json = Regex("""window\.__PLAYER__\s*=\s*(\{.*?\});\s*</script>""", RegexOption.DOT_MATCHES_ALL)
                .find(html)?.groupValues?.get(1) ?: continue

            val p = runCatching { JSONObject(json) }.getOrNull() ?: continue
            val stream = p.optString("stream")
            if (stream.isBlank()) continue

            callback.invoke(
                newExtractorLink(name, name, stream, ExtractorLinkType.M3U8) {
                    this.referer = embed
                    this.quality = Qualities.Unknown.value
                    this.headers = mapOf(
                        "Origin" to "https://$host",
                        "User-Agent" to ua
                    )
                }
            )
            found = true

            val subs = p.optJSONArray("subs")
            if (subs != null) {
                for (i in 0 until subs.length()) {
                    val s = subs.optJSONObject(i) ?: continue
                    val src = s.optString("src")
                    if (src.isBlank()) continue
                    val label = s.optString("label").ifBlank { s.optString("lang").ifBlank { "Altyazı" } }
                    subtitleCallback.invoke(SubtitleFile(label, src))
                }
            }
        }
        return found
    }

    // ------------------------------------------------------------------
    // YARDIMCILAR
    // ------------------------------------------------------------------
    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    private fun ldNode(doc: Document, type: String): JSONObject? {
        for (s in doc.select("script[type=application/ld+json]")) {
            try {
                val root = JSONObject(s.data())
                val graph = root.optJSONArray("@graph") ?: continue
                for (i in 0 until graph.length()) {
                    val o = graph.optJSONObject(i) ?: continue
                    if (o.optString("@type") == type) return o
                }
            } catch (_: Exception) {
            }
        }
        return null
    }

    private fun jsonStrings(arr: org.json.JSONArray?): List<String> {
        val l = ArrayList<String>()
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val t = arr.optString(i)
                if (t.isNotBlank()) l.add(t)
            }
        }
        return l
    }

    private fun parseIsoDuration(d: String?): Int? {
        if (d.isNullOrBlank()) return null
        val h = Regex("""(\d+)H""").find(d)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val m = Regex("""(\d+)M""").find(d)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val total = h * 60 + m
        return if (total > 0) total else null
    }

    private fun parseDate(s: String?): Long? {
        if (s.isNullOrBlank()) return null
        return runCatching {
            SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(s)?.time
        }.getOrNull()
    }
}
