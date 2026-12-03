package com.bymesut1

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.LoadResponse.Companion.addActors
import com.lagradost.cloudstream3.LoadResponse.Companion.addTrailer
import com.lagradost.cloudstream3.utils.*
import org.json.JSONObject
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLEncoder
import kotlin.math.abs

private data class SiteEp(
    val season: Int,
    val episode: Int,
    val url: String,
    val name: String?,
    val image: String?
)

private class TmdbSeason(
    val tr: Map<Int, JSONObject>,
    val en: Map<Int, JSONObject>
)

class Dizibal : MainAPI() {
    override var mainUrl = "https://dizibal.org"
    override var name = "Dizibal"
    override val hasMainPage = true
    override var lang = "tr"
    override val hasQuickSearch = false
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    private val tmdbKey = "000316508321ce461cf81e7c6815eec7"
    private val tmdbApi = "https://api.themoviedb.org/3"
    private val tmdbImg = "https://image.tmdb.org/t/p"

    private val ua =
        "Mozilla/5.0 (Linux; Android 13; 21081111RG Build/TP1A.220624.014; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/158.0.8127.46 Mobile Safari/537.36"

    private val siteHeaders = mapOf(
        "User-Agent" to ua,
        "Accept-Language" to "tr-TR,tr;q=0.9"
    )

    private val cardRegex = Regex("""^https?://[^/]+/(series|movie)/[^/?#]+$""")

    // ------------------------------------------------------------------
    // KATEGORİLER
    // ------------------------------------------------------------------
    override val mainPage = mainPageOf(
        "$mainUrl/filmler" to "Filmler",
        "$mainUrl/diziler" to "Diziler",
        "$mainUrl/animes" to "Animeler",
        "$mainUrl/imdb-top-250" to "IMDB Top 250",

        // Türler
        "$mainUrl/tur/aksiyon" to "Tür: Aksiyon",
        "$mainUrl/tur/aksiyon-macera" to "Tür: Aksiyon & Macera",
        "$mainUrl/tur/action-adventure" to "Tür: Action & Adventure",
        "$mainUrl/tur/adventure" to "Tür: Adventure",
        "$mainUrl/tur/aile" to "Tür: Aile",
        "$mainUrl/tur/animasyon" to "Tür: Animasyon",
        "$mainUrl/tur/animation" to "Tür: Animation",
        "$mainUrl/tur/anime" to "Tür: Anime",
        "$mainUrl/tur/belgesel" to "Tür: Belgesel",
        "$mainUrl/tur/bilim-kurgu" to "Tür: Bilim-Kurgu",
        "$mainUrl/tur/bilim-kurgu-fantastik" to "Tür: Bilim Kurgu & Fantazi",
        "$mainUrl/tur/sci-fi-fantasy" to "Tür: Sci-Fi & Fantasy",
        "$mainUrl/tur/biyografi" to "Tür: Biyografi",
        "$mainUrl/tur/cocuklar" to "Tür: Çocuklar",
        "$mainUrl/tur/comedy" to "Tür: Comedy",
        "$mainUrl/tur/komedi" to "Tür: Komedi",
        "$mainUrl/tur/dram" to "Tür: Dram",
        "$mainUrl/tur/drama" to "Tür: Drama",
        "$mainUrl/tur/fantastik" to "Tür: Fantastik",
        "$mainUrl/tur/fantasy" to "Tür: Fantasy",
        "$mainUrl/tur/reality" to "Tür: Gerçeklik",
        "$mainUrl/tur/gerilim" to "Tür: Gerilim",
        "$mainUrl/tur/thriller" to "Tür: Thriller",
        "$mainUrl/tur/gizem" to "Tür: Gizem",
        "$mainUrl/tur/mystery" to "Tür: Mystery",
        "$mainUrl/tur/haber" to "Tür: Haber",
        "$mainUrl/tur/korku" to "Tür: Korku",
        "$mainUrl/tur/horror" to "Tür: Horror",
        "$mainUrl/tur/macera" to "Tür: Macera",
        "$mainUrl/tur/muzik" to "Tür: Müzik",
        "$mainUrl/tur/olmeden-once-izle" to "Tür: Ölmeden Önce İzle",
        "$mainUrl/tur/pembe-dizi" to "Tür: Pembe Dizi",
        "$mainUrl/tur/romantik" to "Tür: Romantik",
        "$mainUrl/tur/savas" to "Tür: Savaş",
        "$mainUrl/tur/savas-politika" to "Tür: Savaş & Politik",
        "$mainUrl/tur/suc" to "Tür: Suç",
        "$mainUrl/tur/talk" to "Tür: Talk",
        "$mainUrl/tur/tarih" to "Tür: Tarih",
        "$mainUrl/tur/tv-film" to "Tür: TV film",
        "$mainUrl/tur/western" to "Tür: Vahşi Batı",

        // Platformlar
        "$mainUrl/platform/amazon-prime" to "Platform: Amazon Prime",
        "$mainUrl/platform/apple-tv" to "Platform: Apple TV+",
        "$mainUrl/platform/atv" to "Platform: ATV",
        "$mainUrl/platform/blutv" to "Platform: BluTV",
        "$mainUrl/platform/crunchyroll" to "Platform: Crunchyroll",
        "$mainUrl/platform/disney" to "Platform: Disney+",
        "$mainUrl/platform/exxen" to "Platform: Exxen",
        "$mainUrl/platform/gain" to "Platform: Gain",
        "$mainUrl/platform/hbo-max" to "Platform: HBO Max",
        "$mainUrl/platform/hulu" to "Platform: Hulu",
        "$mainUrl/platform/kanal-d" to "Platform: Kanal D",
        "$mainUrl/platform/lionsgate-plus" to "Platform: Lionsgate+",
        "$mainUrl/platform/mgm-plus" to "Platform: MGM+",
        "$mainUrl/platform/mubi" to "Platform: MUBI",
        "$mainUrl/platform/netflix" to "Platform: Netflix",
        "$mainUrl/platform/now" to "Platform: Now",
        "$mainUrl/platform/paramount-plus" to "Platform: Paramount+",
        "$mainUrl/platform/peacock" to "Platform: Peacock",
        "$mainUrl/platform/puhutv" to "Platform: puhutv",
        "$mainUrl/platform/show-tv" to "Platform: Show TV",
        "$mainUrl/platform/star-tv" to "Platform: Star TV",
        "$mainUrl/platform/tabii" to "Platform: tabii",
        "$mainUrl/platform/tod" to "Platform: TOD",
        "$mainUrl/platform/trt-1" to "Platform: TRT 1",
        "$mainUrl/platform/tv-plus" to "Platform: TV+",
        "$mainUrl/platform/tv8" to "Platform: TV8"
    )

    // ------------------------------------------------------------------
    // YARDIMCILAR
    // ------------------------------------------------------------------
    private fun JSONObject.str(key: String): String? =
        if (isNull(key)) null else optString(key).trim().takeIf { it.isNotBlank() }

    private fun norm(s: String?): String =
        (s ?: "").lowercase().replace(Regex("[^\\p{L}\\p{N}]"), "")

    private fun cleanUrl(u: String): String =
        fixUrl(u).substringBefore("#").substringBefore("?")

    private fun ldJson(doc: Document, type: String): JSONObject? {
        val scripts = doc.select("script[type=application/ld+json]")
        for (idx in 0 until scripts.size) {
            val s: Element = scripts[idx]
            val data: String = s.data().trim()
            if (data.isBlank()) continue
            try {
                val root = JSONObject(data)
                val graph = root.optJSONArray("@graph")
                if (graph != null) {
                    for (i in 0 until graph.length()) {
                        val o = graph.optJSONObject(i) ?: continue
                        if (o.optString("@type") == type) return o
                    }
                }
                if (root.optString("@type") == type) return root
            } catch (_: Exception) {
            }
        }
        return null
    }

    private fun parseDurationMinutes(iso: String?): Int? {
        if (iso.isNullOrBlank()) return null
        val m = Regex("""PT(?:(\d+)H)?(?:(\d+)M)?""").find(iso) ?: return null
        val h = m.groupValues[1].toIntOrNull() ?: 0
        val min = m.groupValues[2].toIntOrNull() ?: 0
        val total = h * 60 + min
        return if (total > 0) total else null
    }

    // ------------------------------------------------------------------
    // KARTLAR (ana sayfa / liste / kategori)
    // ------------------------------------------------------------------
    private fun Element.toCard(): SearchResponse? {
        val href = cleanUrl(attr("href"))
        if (!cardRegex.matches(href)) return null
        val title = selectFirst("h3")?.text()?.trim()?.takeIf { it.isNotBlank() } ?: return null
        val imgEl: Element? = selectFirst("img")
        val imgSrc: String? = imgEl?.attr("src")
        val imgLazy: String? = imgEl?.attr("data-src")
        val poster: String? = if (!imgSrc.isNullOrBlank()) imgSrc
        else if (!imgLazy.isNullOrBlank()) imgLazy
        else null
        val yearText: String? = selectFirst("p")?.text()
        val year = yearText?.let { Regex("""\d{4}""").find(it)?.value?.toIntOrNull() }

        return if (href.contains("/movie/")) {
            newMovieSearchResponse(title, href, TvType.Movie) {
                this.posterUrl = poster
                this.year = year
            }
        } else {
            newTvSeriesSearchResponse(title, href, TvType.TvSeries) {
                this.posterUrl = poster
                this.year = year
            }
        }
    }

    private fun Document.toCards(): List<SearchResponse> =
        select("a.group.block[href]").mapNotNull { it.toCard() }.distinctBy { it.url }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val url = if (page <= 1) request.data else "${request.data}?page=$page"
        val doc = app.get(url, headers = siteHeaders, referer = "$mainUrl/").document
        val items = doc.toCards()
        val hasNext = doc.selectFirst("link[rel=next], a[rel=next]") != null
        return newHomePageResponse(request.name, items, hasNext)
    }

    // ------------------------------------------------------------------
    // ARAMA
    // ------------------------------------------------------------------
    override suspend fun search(query: String): List<SearchResponse> {
        val q = URLEncoder.encode(query, "UTF-8")
        val results = LinkedHashMap<String, SearchResponse>()

        try {
            val txt = app.get(
                "$mainUrl/ara/oneri?q=$q",
                headers = siteHeaders + mapOf(
                    "Accept" to "application/json",
                    "X-Requested-With" to "XMLHttpRequest"
                ),
                referer = "$mainUrl/"
            ).text
            val json = JSONObject(txt)
            for (key in listOf("movies", "series")) {
                val arr = json.optJSONArray(key) ?: continue
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val rawUrl = o.str("url") ?: continue
                    val title = o.str("title") ?: continue
                    val url = cleanUrl(rawUrl)
                    val poster = o.str("poster")
                    val year = o.str("meta")?.let { Regex("""\d{4}""").find(it)?.value?.toIntOrNull() }
                    results[url] = if (key == "movies") {
                        newMovieSearchResponse(title, url, TvType.Movie) {
                            this.posterUrl = poster
                            this.year = year
                        }
                    } else {
                        newTvSeriesSearchResponse(title, url, TvType.TvSeries) {
                            this.posterUrl = poster
                            this.year = year
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }

        try {
            val doc = app.get("$mainUrl/ara?q=$q", headers = siteHeaders, referer = "$mainUrl/").document
            doc.toCards().forEach { results.putIfAbsent(it.url, it) }
        } catch (_: Exception) {
        }

        return results.values.toList()
    }

    // ------------------------------------------------------------------
    // İÇERİK SAYFASI
    // ------------------------------------------------------------------
    override suspend fun load(url: String): LoadResponse? {
        val clean = cleanUrl(url)
        val doc = app.get(clean, headers = siteHeaders, referer = "$mainUrl/").document
        return if (clean.contains("/series/")) loadSeries(clean, doc) else loadMovie(clean, doc)
    }

    // ------------------------- FİLM (site verisi + oyuncular) -------------------------
    private suspend fun loadMovie(url: String, doc: Document): LoadResponse? {
        val ld = ldJson(doc, "Movie")
        val title = doc.selectFirst("h1")?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: ld?.str("name") ?: return null

        val poster = ld?.str("image")
            ?: doc.selectFirst("img[alt=$title]")?.attr("src")
        val backdrop = doc.selectFirst("meta[property=og:image]")?.attr("content")
        val plot = doc.selectFirst("p.whitespace-pre-line")?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: ld?.str("description")
        val year = ld?.str("datePublished")?.take(4)?.toIntOrNull()
        val duration = parseDurationMinutes(ld?.str("duration"))

        val tags = ArrayList<String>()
        ld?.optJSONArray("genre")?.let { arr ->
            for (i in 0 until arr.length()) arr.optString(i)?.takeIf { it.isNotBlank() }?.let { tags.add(it) }
        }

        // Oyuncu kadrosu: isim + görsel + rol
        val actors = ArrayList<Pair<Actor, String?>>()
        val seen = HashSet<String>()
        val castLinks = doc.select("#cast-grid a[href*=/oyuncu/]")
        for (ci in 0 until castLinks.size) {
            val a: Element = castLinks[ci]
            val ps = a.select("p")
            val pName: String? = if (ps.size > 0) ps[0].text().trim() else null
            val pRole: String? = if (ps.size > 1) ps[1].text().trim() else null
            val imgEl: Element? = a.selectFirst("img")
            val imgAlt: String? = imgEl?.attr("alt")
            val name: String? = if (!pName.isNullOrBlank()) pName
            else if (!imgAlt.isNullOrBlank()) imgAlt
            else null
            if (name != null && seen.add(name)) {
                val imgSrc: String? = imgEl?.attr("src")
                val image: String? = if (!imgSrc.isNullOrBlank()) imgSrc else null
                val role: String? = if (!pRole.isNullOrBlank()) pRole else null
                actors.add(Pair(Actor(name, image), role))
            }
        }

        val trailerId = Regex("""youtube\.com/(?:embed/|watch\?v=)([\w-]{11})""")
            .find(doc.html())?.groupValues?.get(1)

        return newMovieLoadResponse(title, url, TvType.Movie, url) {
            this.posterUrl = poster
            this.backgroundPosterUrl = backdrop
            this.year = year
            this.plot = plot
            this.tags = tags
            this.duration = duration
            if (actors.isNotEmpty()) addActors(actors)
            if (trailerId != null) addTrailer("https://www.youtube.com/watch?v=$trailerId")
        }
    }

    // ------------------------- DİZİ (TMDB bilgisi, sadece sitedeki bölümler) -------------------------
    private suspend fun tmdb(path: String, params: String = ""): JSONObject? = try {
        JSONObject(app.get("$tmdbApi/$path?api_key=$tmdbKey$params").text)
    } catch (e: Exception) {
        null
    }

    private suspend fun findTmdbTv(titles: List<String>, year: Int?): JSONObject? {
        var fallback: JSONObject? = null
        for (t in titles.filter { it.isNotBlank() }.distinct()) {
            val q = URLEncoder.encode(t, "UTF-8")
            val attempts = listOfNotNull(
                year?.let { "&query=$q&language=tr-TR&first_air_date_year=$it" },
                "&query=$q&language=tr-TR"
            )
            for (p in attempts) {
                val arr = tmdb("search/tv", p)?.optJSONArray("results") ?: continue
                val list = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
                val exact = list.firstOrNull {
                    norm(it.optString("name")) == norm(t) || norm(it.optString("original_name")) == norm(t)
                }
                if (exact != null) return exact
                if (fallback == null) fallback = list.firstOrNull()
            }
        }
        return fallback?.takeIf { f ->
            year == null || f.optString("first_air_date").take(4).toIntOrNull()
                ?.let { abs(it - year) <= 1 } == true
        }
    }

    private fun episodeMap(season: JSONObject?): Map<Int, JSONObject> {
        val arr = season?.optJSONArray("episodes") ?: return emptyMap()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
            .associateBy { it.optInt("episode_number") }
    }

    private suspend fun loadTmdbSeason(tvId: Int, season: Int): TmdbSeason {
        val tr = episodeMap(tmdb("tv/$tvId/season/$season", "&language=tr-TR"))
        val needEn = tr.isEmpty() || tr.values.any { it.str("overview") == null || it.str("name") == null }
        val en = if (needEn) episodeMap(tmdb("tv/$tvId/season/$season", "&language=en-US")) else emptyMap()
        return TmdbSeason(tr, en)
    }

    private fun parseSiteEpisodes(doc: Document): List<SiteEp> {
        val re = Regex("""/season/(\d+)/episode/(\d+)""")
        val out = ArrayList<SiteEp>()
        val links = doc.select("a.group[href*=/episode/]")
        for (li in 0 until links.size) {
            val a: Element = links[li]
            val href = cleanUrl(a.attr("href"))
            val m = re.find(href) ?: continue
            val nameText: String? = a.selectFirst("p")?.text()?.trim()
            val imgEl: Element? = a.selectFirst("img")
            val imgSrc: String? = imgEl?.attr("src")
            out.add(
                SiteEp(
                    season = m.groupValues[1].toInt(),
                    episode = m.groupValues[2].toInt(),
                    url = href,
                    name = if (!nameText.isNullOrBlank()) nameText else null,
                    image = if (!imgSrc.isNullOrBlank()) imgSrc else null
                )
            )
        }
        return out
    }

    private suspend fun loadSeries(url: String, doc: Document): LoadResponse? {
        val ld = ldJson(doc, "TVSeries")
        val siteTitle = doc.selectFirst("h1")?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: ld?.str("name") ?: return null
        val altTitle = ld?.str("alternateName")
        val sitePoster = ld?.str("image")
        val siteBackdrop = doc.selectFirst("meta[property=og:image]")?.attr("content")
        val sitePlot = doc.selectFirst("p.whitespace-pre-line")?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: ld?.str("description")
        val siteYear = ld?.str("startDate")?.take(4)?.toIntOrNull()

        // Sitedeki sezonlar ve bölümler (sadece sitede olanlar)
        val seasonSet = java.util.TreeSet<Int>()
        val seasonLinks = doc.select("a[href*=sezon=]")
        for (si in 0 until seasonLinks.size) {
            val a: Element = seasonLinks[si]
            Regex("""sezon=(\d+)""").find(a.attr("href"))?.groupValues?.get(1)?.toIntOrNull()
                ?.let { seasonSet.add(it) }
        }
        val seasonNums = seasonSet.toList()

        val seasonDocs = seasonNums.amap { n ->
            try {
                app.get("$url?sezon=$n", headers = siteHeaders, referer = "$mainUrl/").document
            } catch (_: Exception) {
                null
            }
        }.filterNotNull()

        val siteEps = (listOf(doc) + seasonDocs).flatMap { parseSiteEpisodes(it) }
            .groupBy { it.season to it.episode }
            .map { (_, v) -> v.firstOrNull { !it.name.isNullOrBlank() } ?: v.first() }
            .sortedWith(compareBy({ it.season }, { it.episode }))

        // TMDB: dizi bilgisi
        val found = findTmdbTv(listOfNotNull(siteTitle, altTitle), siteYear)
        val tvId = found?.optInt("id")?.takeIf { it > 0 }
        val tv = if (tvId != null) {
            tmdb(
                "tv/$tvId",
                "&language=tr-TR&append_to_response=credits,videos&include_video_language=tr,en,null"
            )
        } else null

        val tmdbSeasons: Map<Int, TmdbSeason> = if (tvId != null) {
            siteEps.map { it.season }.distinct().amap { s -> s to loadTmdbSeason(tvId, s) }.toMap()
        } else emptyMap()

        val episodes = siteEps.map { se ->
            val ts = tmdbSeasons[se.season]
            val tr = ts?.tr?.get(se.episode)
            val en = ts?.en?.get(se.episode)
            val epName = tr?.str("name") ?: en?.str("name") ?: se.name
            val overview = tr?.str("overview") ?: en?.str("overview")
            val still = (tr?.str("still_path") ?: en?.str("still_path"))?.let { "$tmdbImg/w300$it" }
                ?: se.image
            val air = tr?.str("air_date") ?: en?.str("air_date")

            newEpisode(se.url) {
                this.name = epName
                this.season = se.season
                this.episode = se.episode
                this.posterUrl = still
                this.description = overview
                addDate(air)
            }
        }

        val title = tv?.str("name") ?: siteTitle
        val poster = tv?.str("poster_path")?.let { "$tmdbImg/w500$it" } ?: sitePoster
        val backdrop = tv?.str("backdrop_path")?.let { "$tmdbImg/w1280$it" } ?: siteBackdrop
        val plot = tv?.str("overview") ?: sitePlot
        val year = tv?.str("first_air_date")?.take(4)?.toIntOrNull() ?: siteYear

        val tags = ArrayList<String>()
        tv?.optJSONArray("genres")?.let { arr ->
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.str("name")?.let { tags.add(it) }
        }
        if (tags.isEmpty()) {
            ld?.optJSONArray("genre")?.let { arr ->
                for (i in 0 until arr.length()) arr.optString(i)?.takeIf { it.isNotBlank() }?.let { tags.add(it) }
            }
        }

        val actors = ArrayList<Pair<Actor, String?>>()
        tv?.optJSONObject("credits")?.optJSONArray("cast")?.let { arr ->
            for (i in 0 until minOf(arr.length(), 25)) {
                val c = arr.optJSONObject(i) ?: continue
                val n = c.str("name") ?: continue
                val image = c.str("profile_path")?.let { "$tmdbImg/w185$it" }
                actors.add(Pair(Actor(n, image), c.str("character")))
            }
        }
        if (actors.isEmpty()) {
            ld?.optJSONArray("actor")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val n = arr.optJSONObject(i)?.str("name") ?: continue
                    actors.add(Pair(Actor(n), null))
                }
            }
        }

        var trailer: String? = null
        tv?.optJSONObject("videos")?.optJSONArray("results")?.let { arr ->
            val list = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
                .filter { it.optString("site") == "YouTube" }
            val pick = list.firstOrNull { it.optString("type") == "Trailer" } ?: list.firstOrNull()
            pick?.str("key")?.let { trailer = "https://www.youtube.com/watch?v=$it" }
        }
        if (trailer == null) {
            ld?.optJSONObject("trailer")?.str("embedUrl")?.let { e ->
                Regex("""embed/([\w-]{11})""").find(e)?.groupValues?.get(1)?.let {
                    trailer = "https://www.youtube.com/watch?v=$it"
                }
            }
        }
        val trailerUrl = trailer

        return newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodes) {
            this.posterUrl = poster
            this.backgroundPosterUrl = backdrop
            this.year = year
            this.plot = plot
            this.tags = tags
            if (actors.isNotEmpty()) addActors(actors)
            if (trailerUrl != null) addTrailer(trailerUrl)
        }
    }

    // ------------------------------------------------------------------
    // VİDEO LİNKLERİ (Pilavyer oynatıcı -> HLS)
    // ------------------------------------------------------------------
    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val page = app.get(data, headers = siteHeaders, referer = "$mainUrl/").text

        var embedUrl = Regex(
            """https?://[a-z0-9.\-]*pilavyerplay\.top/assets/js/s\.php\?s=[A-Za-z0-9_\-]+"""
        ).find(page)?.value

        if (embedUrl == null) {
            val id = Regex("""data-pv=["']([A-Za-z0-9_\-]+)["']""").find(page)?.groupValues?.get(1)
                ?: return false
            val host = Regex("""https?://([a-z0-9.\-]*pilavyerplay\.top)/assets/js/core\.js""")
                .find(page)?.groupValues?.get(1) ?: "pilavyerplay.top"
            embedUrl = "https://$host/assets/js/s.php?s=$id"
        }

        val html = app.get(embedUrl, headers = siteHeaders, referer = "$mainUrl/").text

        val playerJson = Regex(
            """window\.__PLAYER__\s*=\s*(\{.*?\});\s*</script>""",
            RegexOption.DOT_MATCHES_ALL
        ).find(html)?.groupValues?.get(1)

        var stream: String? = null
        var player: JSONObject? = null
        if (playerJson != null) {
            try {
                player = JSONObject(playerJson)
                stream = player.str("stream")
            } catch (_: Exception) {
            }
        }
        if (stream == null) {
            stream = Regex(""""stream"\s*:\s*"([^"]+)"""").find(html)?.groupValues?.get(1)
                ?.replace("\\u0026", "&")?.replace("\\/", "/")
        }
        if (stream.isNullOrBlank()) return false

        // Altyazılar (varsa)
        player?.optJSONArray("subs")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val subUrl = o.str("url") ?: o.str("src") ?: o.str("file") ?: continue
                val label = o.str("label") ?: o.str("lang") ?: "Altyazı"
                subtitleCallback.invoke(SubtitleFile(label, fixUrl(subUrl)))
            }
        }

        val origin = embedUrl.substringBefore("/assets")
        callback.invoke(
            newExtractorLink(
                source = name,
                name = name,
                url = stream,
                type = ExtractorLinkType.M3U8
            ) {
                this.referer = embedUrl
                this.quality = Qualities.Unknown.value
                this.headers = mapOf(
                    "User-Agent" to ua,
                    "Origin" to origin
                )
            }
        )
        return true
    }
}
