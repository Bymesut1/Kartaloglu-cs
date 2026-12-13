package com.kartaloglu

import com.bymesut1.common.DomainAyar

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.LoadResponse.Companion.addTrailer
import com.lagradost.cloudstream3.utils.*
import org.json.JSONObject
import org.jsoup.nodes.Document
import java.net.URLEncoder

class FilmIzleyim : MainAPI() {
    override var mainUrl = DomainAyar.url("FilmIzleyim", "https://filmizleyim.com")
    override var name = "FilmIzleyim"
    override var lang = "tr"
    override val hasMainPage = true
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    private val tmdbKey = "000316508321ce461cf81e7c6815eec7"
    private val tmdbApi = "https://api.themoviedb.org/3"
    private val tmdbImg = "https://image.tmdb.org/t/p"
    private val imgHost = "https://img.${DomainAyar.host("FilmIzleyim", "https://filmizleyim.com")}"

    private val baseHeaders get() = mapOf("Referer" to "$mainUrl/")

    // Kategoriler (sitedeki /tur/{slug} ve /tur/{slug}/dizi)
    private val genres = listOf(
        "Aile" to "aile", "Aksiyon" to "aksiyon", "Animasyon" to "animasyon",
        "Belgesel" to "belgesel", "Bilim Kurgu" to "bilim-kurgu", "Biyografi" to "biyografi",
        "Dram" to "dram", "Fantastik" to "fantastik", "Gerilim" to "gerilim",
        "Gizem" to "gizem", "Komedi" to "komedi", "Korku" to "korku",
        "Macera" to "macera", "Müzik" to "muzik", "Müzikal" to "muzikal",
        "Romantik" to "romantik", "Savaş" to "savas", "Spor" to "spor",
        "Suç" to "suc", "Tarih" to "tarih", "TV Filmi" to "tv-filmi", "Western" to "western"
    )

    override val mainPage = mainPageOf(
        *(
            listOf(
                "$mainUrl/filmler" to "Son Filmler",
                "$mainUrl/diziler" to "Diziler",
                "$mainUrl/netflix/dizi" to "Netflix Dizileri",
                "$mainUrl/disney/dizi" to "Disney+ Dizileri",
                "$mainUrl/prime-video/dizi" to "Amazon Prime Dizileri",
                "$mainUrl/apple-tv/dizi" to "Apple TV+ Dizileri",
                "$mainUrl/hulu/dizi" to "Hulu Dizileri",
                "$mainUrl/paramount/dizi" to "Paramount+ Dizileri",
                "$mainUrl/hbo-max/dizi" to "HBO Max Dizileri",
                "$mainUrl/peacock/dizi" to "Peacock Dizileri"
            ) +
                listOf("2026", "2025", "2024", "2023").map { "$mainUrl/yil/$it" to "$it Filmleri" } +
                listOf("2026", "2025", "2024", "2023").map { "$mainUrl/yil/$it/dizi" to "$it Dizileri" } +
                genres.map { (n, s) -> "$mainUrl/tur/$s" to "$n Filmleri" } +
                genres.map { (n, s) -> "$mainUrl/tur/$s/dizi" to "$n Dizileri" }
            ).toTypedArray()
    )

    // ---------------------------------------------------------------- Ana sayfa / Arama

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val base = request.data
        val url = when {
            page <= 1 -> base
            base.contains("?") -> "$base&page=$page"
            else -> "$base?page=$page"
        }
        val doc = app.get(url, headers = baseHeaders).document
        val items = parseCards(doc)
        return newHomePageResponse(request.name, items, hasNext = items.isNotEmpty())
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val q = URLEncoder.encode(query, "UTF-8")
        val doc = app.get("$mainUrl/arama?q=$q", headers = baseHeaders).document
        return parseCards(doc)
    }

    private val filmRe = Regex("""/film/[^/?#]+/?$""")
    private val diziRe = Regex("""/dizi/[^/?#]+/?$""")

    private fun parseCards(doc: Document): List<SearchResponse> {
        val seen = HashSet<String>()
        val out = ArrayList<SearchResponse>()
        for (a in doc.select("a[href]")) {
            val href = a.attr("abs:href").substringBefore("?").substringBefore("#").trimEnd('/')
            val isFilm = filmRe.containsMatchIn(href)
            val isDizi = diziRe.containsMatchIn(href)
            if (!isFilm && !isDizi) continue
            val title = a.selectFirst("h3")?.text()?.trim()?.takeIf { it.isNotBlank() } ?: continue
            if (!seen.add(href)) continue

            var poster = a.selectFirst("img")?.attr("src")?.takeIf { it.startsWith("http") }
            if (isDizi) poster = poster?.replace("/dizi/bg/", "/dizi/poster/")

            out.add(
                if (isFilm) newMovieSearchResponse(title, href, TvType.Movie) { this.posterUrl = poster }
                else newTvSeriesSearchResponse(title, href, TvType.TvSeries) { this.posterUrl = poster }
            )
        }
        return out
    }

    // ---------------------------------------------------------------- Load

    override suspend fun load(url: String): LoadResponse? {
        val clean = url.substringBefore("?").substringBefore("#").trimEnd('/')
        val doc = app.get(clean, headers = baseHeaders).document
        return if (clean.contains("/dizi/")) loadSeries(clean, doc) else loadMovie(clean, doc)
    }

    private fun ldJson(doc: Document): JSONObject? {
        for (s in doc.select("script[type=application/ld+json]")) {
            try {
                val o = JSONObject(s.data())
                val t = o.optString("@type")
                if (t == "Movie" || t == "TVSeries") return o
            } catch (_: Exception) {
            }
        }
        return null
    }

    private fun JSONObject.str(key: String): String? =
        optString(key).takeIf { it.isNotBlank() && it != "null" }

    // ----- FİLM: her şey siteden (oyuncu adı + görseli dahil)
    private suspend fun loadMovie(url: String, doc: Document): LoadResponse? {
        val ld = ldJson(doc)
        val slug = url.substringAfterLast("/")
        val title = doc.selectFirst("h1")?.text()?.trim()
            ?: ld?.str("name") ?: return null

        val poster = doc.selectFirst("meta[property=og:image]")?.attr("content")
            ?: ld?.str("image")
        val plot = ld?.str("description")
            ?: doc.selectFirst("meta[name=description]")?.attr("content")

        val year = Regex("""Film Yılı:</span>\s*<a[^>]*>(\d{4})""")
            .find(doc.html())?.groupValues?.get(1)?.toIntOrNull()

        val tags = ld?.optJSONArray("genre")?.let { arr ->
            (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }
        } ?: emptyList()

        val duration = ld?.str("duration")?.let {
            Regex("""PT(\d+)M""").find(it)?.groupValues?.get(1)?.toIntOrNull()
        }
        val rating = ld?.optJSONObject("aggregateRating")?.optDouble("ratingValue", 0.0) ?: 0.0

        // Oyuncular: isim + görsel + rol
        val actorList = doc.select("a.shrink-0[href*=/oyuncu/]").mapNotNull { a ->
            val ps = a.select("p")
            val name = ps.getOrNull(0)?.text()?.trim()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val img = a.selectFirst("img")?.attr("src")?.takeIf { it.startsWith("http") }
            val role = ps.getOrNull(1)?.text()?.trim()?.takeIf { it.isNotBlank() }
            ActorData(Actor(name, img), roleString = role)
        }

        return newMovieLoadResponse(title, url, TvType.Movie, url) {
            this.posterUrl = poster
            this.backgroundPosterUrl = "$imgHost/film/bg/$slug.webp"
            this.year = year
            this.plot = plot
            this.tags = tags
            this.duration = duration
            if (rating > 0) this.score = Score.from10(rating)
            this.actors = actorList
        }
    }

    // ----- DİZİ: bölüm listesi siteden, içerik/bölüm bilgileri TMDB'den
    private suspend fun loadSeries(url: String, doc: Document): LoadResponse? {
        val ld = ldJson(doc)
        val slug = url.substringAfterLast("/")
        val siteTitle = doc.selectFirst("h1")?.text()?.trim() ?: ld?.str("name") ?: return null
        val origTitle = ld?.str("alternateName")
        val sitePoster = doc.selectFirst("meta[property=og:image]")?.attr("content") ?: ld?.str("image")

        // Sitede bulunan bölümler: (sezon, bölüm) -> (url, site adı)
        val epRe = Regex("""/dizi/([^/]+)/sezon-(\d+)/bolum-(\d+)""")
        val siteEps = LinkedHashMap<Pair<Int, Int>, Pair<String, String?>>()
        for (a in doc.select("a[href]")) {
            val href = a.attr("abs:href").substringBefore("?").substringBefore("#")
            val m = epRe.find(href) ?: continue
            if (m.groupValues[1] != slug) continue
            val key = m.groupValues[2].toInt() to m.groupValues[3].toInt()
            val nm = a.selectFirst("p")?.text()?.trim()?.takeIf { it.isNotBlank() }
            val prev = siteEps[key]
            if (prev == null || (prev.second == null && nm != null)) siteEps[key] = href to nm
        }
        if (siteEps.isEmpty()) return null
        val sorted = siteEps.entries.sortedWith(compareBy({ it.key.first }, { it.key.second }))

        // TMDB
        val tvId = findTv(listOfNotNull(origTitle, siteTitle).distinct())
        val detail = tvId?.let {
            tmdb("/tv/$it", "&append_to_response=credits,videos&include_video_language=tr,en,null")
        }

        var plot = detail?.str("overview")
        if (plot == null && tvId != null) plot = tmdb("/tv/$tvId", lang = "en-US")?.str("overview")
        if (plot == null) plot = ld?.str("description")

        val poster = detail?.str("poster_path")?.let { "$tmdbImg/w500$it" } ?: sitePoster
        val backdrop = detail?.str("backdrop_path")?.let { "$tmdbImg/original$it" }
            ?: "$imgHost/dizi/bg/$slug.webp"
        val year = detail?.str("first_air_date")?.take(4)?.toIntOrNull()

        val tags = (detail?.optJSONArray("genres")?.let { arr ->
            (0 until arr.length()).mapNotNull { arr.getJSONObject(it).str("name") }
        } ?: emptyList()).ifEmpty {
            ld?.optJSONArray("genre")?.let { arr ->
                (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }
            } ?: emptyList()
        }

        val rating = detail?.optDouble("vote_average", 0.0)
            ?: ld?.optJSONObject("aggregateRating")?.optDouble("ratingValue", 0.0) ?: 0.0

        val cast = detail?.optJSONObject("credits")?.optJSONArray("cast")
        val actorList = if (cast != null) {
            (0 until minOf(cast.length(), 20)).mapNotNull { i ->
                val c = cast.getJSONObject(i)
                val n = c.str("name") ?: return@mapNotNull null
                val img = c.str("profile_path")?.let { "$tmdbImg/w185$it" }
                ActorData(Actor(n, img), roleString = c.str("character"))
            }
        } else emptyList()

        val trailer = detail?.optJSONObject("videos")?.optJSONArray("results")?.let { arr ->
            (0 until arr.length()).map { arr.getJSONObject(it) }
                .firstOrNull { it.optString("site") == "YouTube" && it.optString("type") == "Trailer" }
                ?.str("key")?.let { "https://www.youtube.com/watch?v=$it" }
        }

        // TMDB sezon bilgileri (sadece sitede olan sezonlar)
        val seasonMap = HashMap<Int, Map<Int, JSONObject>>()
        if (tvId != null) {
            for (s in sorted.map { it.key.first }.distinct()) {
                val arr = tmdb("/tv/$tvId/season/$s")?.optJSONArray("episodes") ?: continue
                seasonMap[s] = (0 until arr.length()).map { arr.getJSONObject(it) }
                    .associateBy { it.optInt("episode_number") }
            }
        }

        // Sadece sitede olan bölümler listelenir
        val episodes = sorted.map { (key, v) ->
            val (s, e) = key
            val t = seasonMap[s]?.get(e)
            newEpisode(v.first) {
                this.name = t?.str("name") ?: v.second ?: "$e. Bölüm"
                this.season = s
                this.episode = e
                this.posterUrl = t?.str("still_path")?.let { "$tmdbImg/w500$it" }
                this.description = t?.str("overview")
                val rt = t?.optInt("runtime", 0) ?: 0
                if (rt > 0) this.runTime = rt
                addDate(t?.str("air_date"))
            }
        }

        return newTvSeriesLoadResponse(siteTitle, url, TvType.TvSeries, episodes) {
            this.posterUrl = poster
            this.backgroundPosterUrl = backdrop
            this.year = year
            this.plot = plot
            this.tags = tags
            if (rating > 0) this.score = Score.from10(rating)
            this.actors = actorList
            addTrailer(trailer)
        }
    }

    // ---------------------------------------------------------------- TMDB yardımcıları

    private suspend fun tmdb(path: String, params: String = "", lang: String = "tr-TR"): JSONObject? =
        try {
            JSONObject(app.get("$tmdbApi$path?api_key=$tmdbKey&language=$lang$params").text)
        } catch (e: Exception) {
            null
        }

    private suspend fun findTv(names: List<String>): Int? {
        var first: Int? = null
        for (n in names) {
            val q = URLEncoder.encode(n, "UTF-8")
            val res = tmdb("/search/tv", "&query=$q")?.optJSONArray("results") ?: continue
            for (i in 0 until res.length()) {
                val o = res.getJSONObject(i)
                val id = o.optInt("id")
                if (first == null) first = id
                val hit = names.any {
                    it.equals(o.optString("name"), true) || it.equals(o.optString("original_name"), true)
                }
                if (hit) return id
            }
        }
        return first
    }

    // ---------------------------------------------------------------- Video linkleri

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val res = app.get(data, headers = baseHeaders)
        val doc = res.document
        val csrf = doc.selectFirst("meta[name=csrf-token]")?.attr("content") ?: return false

        // x-data="bx(JSON.parse('[{\u0022i\u0022:123,\u0022s\u0022:\u0022token\u0022}]'))"
        val rx = Regex("\"i\":(\\d+),\\s*\"s\":\"([^\"]+)\"")
        val sources = LinkedHashMap<String, String>()
        doc.select("[x-data^=bx]").forEach { el ->
            val txt = el.attr("x-data").replace(Regex("\\\\+u0022"), "\"")
            rx.findAll(txt).forEach { sources[it.groupValues[1]] = it.groupValues[2] }
        }

        var found = false
        for ((i, s) in sources) {
            val px = try {
                app.post(
                    "$mainUrl/px",
                    data = mapOf("i" to i, "s" to s),
                    headers = mapOf(
                        "X-CSRF-TOKEN" to csrf,
                        "X-Requested-With" to "XMLHttpRequest",
                        "Accept" to "application/json",
                        "Referer" to data,
                        "Origin" to mainUrl
                    ),
                    cookies = res.cookies
                )
            } catch (e: Exception) {
                null
            } ?: continue

            val embed = try {
                JSONObject(px.text).optString("u")
            } catch (e: Exception) {
                ""
            }
            if (embed.isBlank()) continue
            if (loadExtractor(embed, "$mainUrl/", subtitleCallback, callback)) found = true
        }
        return found
    }
}
