package com.bymesut1

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.LoadResponse.Companion.addActors
import com.lagradost.cloudstream3.LoadResponse.Companion.addTrailer
import com.lagradost.cloudstream3.utils.*
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.json.JSONObject
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale

class Dizibol : MainAPI() {
    override var mainUrl = "https://dizibol.org"
    override var name = "Dizibol"
    override val hasMainPage = true
    override var lang = "tr"
    override val hasQuickSearch = false
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries, TvType.Anime)

    private val tmdbKey = "000316508321ce461cf81e7c6815eec7"
    private val tmdbApi = "https://api.themoviedb.org/3"
    private val tmdbImg = "https://image.tmdb.org/t/p"
    private val ua =
        "Mozilla/5.0 (Linux; Android 13; 21081111RG Build/TP1A.220624.014; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/158.0.8127.46 Mobile Safari/537.36"
    private val hdrs = mapOf("User-Agent" to ua, "Accept-Language" to "tr-TR,tr;q=0.9")

    // ---------- KATEGORİLER ----------
    private val homeRows = listOf(
        "home:Trend Diziler" to "Trend Diziler",
        "home:Son Eklenen Bölümler" to "Son Eklenen Bölümler",
        "home:Son Eklenen Diziler" to "Son Eklenen Diziler",
        "home:Trend Filmler" to "Trend Filmler",
        "home:Son Eklenen Filmler" to "Son Eklenen Filmler",
        "home:Trend Animeler" to "Trend Animeler"
    )
    private val listRows = listOf(
        "$mainUrl/diziler" to "Tüm Diziler",
        "$mainUrl/filmler" to "Tüm Filmler",
        "$mainUrl/animes" to "Tüm Animeler"
    )
    private val filmGenres = listOf(
        "aksiyon" to "Aksiyon", "macera" to "Macera", "animasyon" to "Animasyon",
        "belgesel" to "Belgesel", "bilim-kurgu" to "Bilim-Kurgu", "biyografi" to "Biyografi",
        "cocuklar" to "Çocuklar", "dram" to "Dram", "fantastik" to "Fantastik",
        "gerilim" to "Gerilim", "gizem" to "Gizem", "komedi" to "Komedi", "korku" to "Korku",
        "muzik" to "Müzik", "romantik" to "Romantik", "savas" to "Savaş", "suc" to "Suç",
        "tarih" to "Tarih", "western" to "Vahşi Batı", "aile" to "Aile"
    )
    private val diziGenres = listOf(
        "aksiyon-macera" to "Aksiyon & Macera", "animasyon" to "Animasyon", "belgesel" to "Belgesel",
        "bilim-kurgu-fantastik" to "Bilim Kurgu & Fantazi", "cocuklar" to "Çocuklar", "dram" to "Dram",
        "gerilim" to "Gerilim", "gizem" to "Gizem", "komedi" to "Komedi", "korku" to "Korku",
        "pembe-dizi" to "Pembe Dizi", "reality" to "Gerçeklik", "romantik" to "Romantik",
        "savas-politika" to "Savaş & Politik", "suc" to "Suç", "tarih" to "Tarih",
        "aile" to "Aile", "muzik" to "Müzik", "western" to "Vahşi Batı"
    )
    private val platforms = listOf(
        "netflix" to "Netflix", "amazon-prime" to "Amazon Prime", "disney" to "Disney+",
        "hbo-max" to "HBO Max", "exxen" to "Exxen", "blutv" to "BluTV", "gain" to "Gain",
        "tabii" to "tabii", "tod" to "TOD", "puhutv" to "puhutv", "show-tv" to "Show TV",
        "atv" to "ATV", "kanal-d" to "Kanal D", "star-tv" to "Star TV", "trt-1" to "TRT 1",
        "tv8" to "TV8", "now" to "Now", "apple-tv" to "Apple TV+", "paramount-plus" to "Paramount+"
    )

    override val mainPage = mainPageOf(
        *(homeRows +
                listRows +
                filmGenres.map { "$mainUrl/filmler?tur=${it.first}" to "Film • ${it.second}" } +
                diziGenres.map { "$mainUrl/diziler?tur=${it.first}" to "Dizi • ${it.second}" } +
                platforms.map { "$mainUrl/diziler?platform=${it.first}" to "Platform • ${it.second}" }
                ).toTypedArray()
    )

    // ---------- YARDIMCILAR ----------
    private val itemRegex =
        Regex("^https?://[^/]+/(series|movie|anime)/([^/?#]+)(?:/season/\\d+/episode/\\d+)?/?$")

    private fun JSONObject.str(key: String): String? =
        if (isNull(key)) null else optString(key).trim().takeIf { it.isNotBlank() }

    private fun pageUrl(base: String, page: Int): String {
        if (page <= 1) return base
        return base + (if (base.contains("?")) "&" else "?") + "page=$page"
    }

    private fun parseDate(s: String?): Long? =
        try {
            if (s.isNullOrBlank()) null
            else SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(s)?.time
        } catch (e: Exception) {
            null
        }

    private fun cleanAlt(s: String): String =
        s.replace(Regex("\\s+(Dizi|Film|Anime)\\s+izle$", RegexOption.IGNORE_CASE), "").trim()

    private fun Element.toCard(): SearchResponse? {
        val href = fixUrl(attr("href"))
        val m = itemRegex.find(href) ?: return null
        val kind = m.groupValues[1]
        val url = "$mainUrl/$kind/${m.groupValues[2]}"
        val img = selectFirst("img")
        val title = selectFirst("h3")?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: img?.attr("alt")?.let { cleanAlt(it) }?.takeIf { it.isNotBlank() }
            ?: return null
        val posterSrc = img?.let { it.attr("src").ifBlank { it.attr("data-src") } }
            ?.takeIf { it.isNotBlank() }?.let { fixUrl(it) }
        val yr = select("p").map { it.text().trim() }.firstOrNull { it.matches(Regex("\\d{4}")) }
            ?.toIntOrNull()
        return when (kind) {
            "movie" -> newMovieSearchResponse(title, url, TvType.Movie) {
                this.posterUrl = posterSrc
                this.year = yr
            }
            "anime" -> newAnimeSearchResponse(title, url, TvType.Anime) {
                this.posterUrl = posterSrc
                this.year = yr
            }
            else -> newTvSeriesSearchResponse(title, url, TvType.TvSeries) {
                this.posterUrl = posterSrc
                this.year = yr
            }
        }
    }

    private fun Document.ld(vararg types: String): JSONObject? {
        for (s in select("script[type=application/ld+json]")) {
            val txt = s.data().ifBlank { s.html() }
            try {
                val root = JSONObject(txt)
                val graph = root.optJSONArray("@graph")
                if (graph != null) {
                    for (i in 0 until graph.length()) {
                        val o = graph.optJSONObject(i) ?: continue
                        if (o.optString("@type") in types) return o
                    }
                } else if (root.optString("@type") in types) return root
            } catch (_: Exception) {
            }
        }
        return null
    }

    private fun Document.siteCast(): List<Pair<Actor, String?>> =
        select("a[href*=/oyuncu/]").mapNotNull { a ->
            val img = a.selectFirst("img")
            val ps = a.select("p")
            val nm = ps.firstOrNull()?.text()?.trim()?.takeIf { it.isNotBlank() }
                ?: img?.attr("alt")?.trim()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val role = ps.getOrNull(1)?.text()?.trim()?.takeIf { it.isNotBlank() }
            val pic = img?.attr("src")?.takeIf { it.isNotBlank() }?.let { fixUrl(it) }
            Actor(nm, pic) to role
        }.distinctBy { it.first.name }

    private suspend fun tmdbGet(url: String): JSONObject? =
        try {
            JSONObject(app.get(url).text)
        } catch (e: Exception) {
            null
        }

    // ---------- ANA SAYFA ----------
    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val data = request.data
        if (data.startsWith("home:")) {
            if (page > 1) return newHomePageResponse(HomePageList(request.name, emptyList()), false)
            val title = data.removePrefix("home:")
            val doc = app.get(mainUrl, headers = hdrs).document
            val section = doc.select("section").firstOrNull { s ->
                s.selectFirst("h2")?.text()?.trim() == title
            }
            val items = section?.select("a[href]")?.mapNotNull { it.toCard() }
                ?.distinctBy { it.url } ?: emptyList()
            return newHomePageResponse(HomePageList(request.name, items), false)
        }
        val doc = app.get(pageUrl(data, page), headers = hdrs).document
        val items = doc.select("a.group.block").mapNotNull { it.toCard() }.distinctBy { it.url }
        return newHomePageResponse(HomePageList(request.name, items), items.isNotEmpty())
    }

    // ---------- ARAMA ----------
    override suspend fun search(query: String): List<SearchResponse> {
        val q = URLEncoder.encode(query, "UTF-8")
        val doc = app.get("$mainUrl/ara?q=$q", headers = hdrs).document
        return doc.select("a[href]").mapNotNull { it.toCard() }.distinctBy { it.url }
    }

    // ---------- DETAY ----------
    override suspend fun load(url: String): LoadResponse? {
        val clean = url.substringBefore("#").substringBefore("?")
        val kind = Regex("/(series|movie|anime)/").find(clean)?.groupValues?.get(1) ?: return null
        val doc = app.get(clean, headers = hdrs).document
        return if (kind == "movie") loadMovie(clean, doc) else loadSeries(clean, doc, kind == "anime")
    }

    private suspend fun loadMovie(url: String, doc: Document): LoadResponse {
        val ld = doc.ld("Movie")
        val title = doc.selectFirst("h1")?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: ld?.str("name") ?: "Film"
        val og = doc.selectFirst("meta[property=og:image]")?.attr("content")
        val poster = ld?.str("image") ?: og
        val plot = doc.selectFirst("p.whitespace-pre-line")?.text()?.trim()
            ?.takeIf { it.length > 20 } ?: ld?.str("description")
        val yr = ld?.str("datePublished")?.take(4)?.toIntOrNull()
        val dur = ld?.str("duration")?.let { d ->
            val h = Regex("(\\d+)H").find(d)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val mn = Regex("(\\d+)M").find(d)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            (h * 60 + mn).takeIf { it > 0 }
        }
        val tags = ld?.optJSONArray("genre")?.let { a -> (0 until a.length()).map { a.getString(it) } }
            ?: doc.select("a[href*=/tur/]").map { it.text().trim() }.distinct()
        val rating = ld?.optJSONObject("aggregateRating")?.str("ratingValue")?.toDoubleOrNull()
        val cast = doc.siteCast()
        val yt = Regex("youtube\\.com/embed/([\\w-]{11})").find(doc.html())?.groupValues?.get(1)

        return newMovieLoadResponse(title, url, TvType.Movie, url) {
            this.posterUrl = poster
            this.backgroundPosterUrl = og
            this.plot = plot
            this.year = yr
            this.duration = dur
            this.tags = tags
            if (rating != null) this.score = Score.from10(rating)
            addActors(cast)
            if (yt != null) addTrailer("https://www.youtube.com/watch?v=$yt")
        }
    }

    private data class SiteEp(
        val url: String, val season: Int, val episode: Int, val title: String?, val still: String?
    )

    private fun Document.siteEpisodes(): List<SiteEp> {
        val scope = selectFirst("#bolumler") ?: this
        return scope.select("a[href*=/episode/]").mapNotNull { a ->
            val href = fixUrl(a.attr("href"))
            val m = Regex("/season/(\\d+)/episode/(\\d+)").find(href) ?: return@mapNotNull null
            SiteEp(
                href.substringBefore("#"),
                m.groupValues[1].toInt(),
                m.groupValues[2].toInt(),
                a.selectFirst("p")?.text()?.trim()?.takeIf { it.isNotBlank() },
                a.selectFirst("img")?.attr("src")?.takeIf { it.isNotBlank() }?.let { fixUrl(it) }
            )
        }
    }

    private suspend fun findTmdbTv(titles: List<String>, year: Int?, posterFile: String?): Int? {
        var fallback: Int? = null
        for (t in titles.filter { it.isNotBlank() }.distinct()) {
            for (withYear in listOf(true, false)) {
                if (withYear && year == null) continue
                val q = URLEncoder.encode(t, "UTF-8")
                val u = "$tmdbApi/search/tv?api_key=$tmdbKey&language=tr-TR&query=$q" +
                        (if (withYear) "&first_air_date_year=$year" else "")
                val res = tmdbGet(u)?.optJSONArray("results") ?: continue
                if (res.length() == 0) continue
                for (i in 0 until res.length()) {
                    val o = res.getJSONObject(i)
                    val pp = o.str("poster_path")?.trimStart('/')?.substringBeforeLast('.')
                    if (posterFile != null && pp == posterFile) return o.getInt("id")
                }
                if (fallback == null) fallback = res.getJSONObject(0).getInt("id")
            }
        }
        return fallback
    }

    private suspend fun loadSeries(url: String, doc: Document, isAnime: Boolean): LoadResponse {
        val ld = doc.ld("TVSeries")
        val siteTitle = doc.selectFirst("h1")?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: ld?.str("name") ?: "Dizi"
        val altTitle = ld?.str("alternateName") ?: ""
        val og = doc.selectFirst("meta[property=og:image]")?.attr("content")
        val sitePoster = ld?.str("image") ?: og
        val siteYear = ld?.str("startDate")?.take(4)?.toIntOrNull()
        val sitePlot = doc.selectFirst("p.whitespace-pre-line")?.text()?.trim()
            ?.takeIf { it.length > 20 } ?: ld?.str("description")

        // Sitedeki sezonlar ve bölümler (sadece sitede olanlar)
        val seasonNums = doc.select("#bolumler a[href*=sezon=]").mapNotNull {
            Regex("sezon=(\\d+)").find(it.attr("href"))?.groupValues?.get(1)?.toIntOrNull()
        }.distinct().sorted()
        val siteEps: List<SiteEp> =
            if (seasonNums.isEmpty()) doc.siteEpisodes()
            else coroutineScope {
                seasonNums.map { n ->
                    async {
                        try {
                            app.get("$url?sezon=$n", headers = hdrs).document.siteEpisodes()
                        } catch (e: Exception) {
                            emptyList<SiteEp>()
                        }
                    }
                }.awaitAll()
            }.flatten()
        val eps = siteEps.distinctBy { it.season to it.episode }
            .sortedWith(compareBy({ it.season }, { it.episode }))

        // TMDB
        val posterFile = sitePoster?.substringAfterLast('/')?.substringBeforeLast('.')
        val tmdbId = findTmdbTv(listOf(altTitle, siteTitle), siteYear, posterFile)
        val tv = tmdbId?.let {
            tmdbGet(
                "$tmdbApi/tv/$it?api_key=$tmdbKey&language=tr-TR" +
                        "&append_to_response=credits,videos&include_video_language=tr,en,null"
            )
        }
        val seasonJson: Map<Int, JSONObject?> =
            if (tmdbId == null) emptyMap()
            else coroutineScope {
                eps.map { it.season }.distinct().map { s ->
                    async {
                        s to tmdbGet("$tmdbApi/tv/$tmdbId/season/$s?api_key=$tmdbKey&language=tr-TR")
                    }
                }.awaitAll()
            }.toMap()

        val episodes = eps.map { e ->
            val t = seasonJson[e.season]?.optJSONArray("episodes")?.let { arr ->
                (0 until arr.length()).map { arr.getJSONObject(it) }
                    .firstOrNull { it.optInt("episode_number") == e.episode }
            }
            newEpisode(e.url) {
                this.name = t?.str("name") ?: e.title
                this.season = e.season
                this.episode = e.episode
                this.posterUrl = t?.str("still_path")?.let { "$tmdbImg/w500$it" } ?: e.still
                this.description = t?.str("overview")
                this.date = parseDate(t?.str("air_date"))
                this.runTime = t?.optInt("runtime")?.takeIf { it > 0 }
            }
        }

        val poster = tv?.str("poster_path")?.let { "$tmdbImg/w500$it" } ?: sitePoster
        val backdrop = tv?.str("backdrop_path")?.let { "$tmdbImg/w1280$it" } ?: og
        val plot = tv?.str("overview") ?: sitePlot
        val year = tv?.str("first_air_date")?.take(4)?.toIntOrNull() ?: siteYear
        val tags = tv?.optJSONArray("genres")?.let { a ->
            (0 until a.length()).mapNotNull { a.getJSONObject(it).str("name") }
        } ?: doc.select("a[href*=/tur/]").map { it.text().trim() }.distinct()
        val rating = tv?.optDouble("vote_average")?.takeIf { it > 0 }
            ?: ld?.optJSONObject("aggregateRating")?.str("ratingValue")?.toDoubleOrNull()
        val tmdbCast: List<Pair<Actor, String?>>? =
            tv?.optJSONObject("credits")?.optJSONArray("cast")?.let { a ->
                (0 until minOf(a.length(), 25)).mapNotNull { i ->
                    val o = a.getJSONObject(i)
                    val nm = o.str("name") ?: return@mapNotNull null
                    Actor(nm, o.str("profile_path")?.let { "$tmdbImg/w185$it" }) to o.str("character")
                }
            }
        val cast: List<Pair<Actor, String?>> =
            tmdbCast?.takeIf { it.isNotEmpty() } ?: doc.siteCast()
        val trailerKey = tv?.optJSONObject("videos")?.optJSONArray("results")?.let { a ->
            (0 until a.length()).map { a.getJSONObject(it) }
                .firstOrNull { it.optString("site") == "YouTube" && it.optString("type") == "Trailer" }
                ?.str("key")
        } ?: Regex("youtube\\.com/embed/([\\w-]{11})").find(doc.html())?.groupValues?.get(1)
        val runtime = tv?.optJSONArray("episode_run_time")?.optInt(0)?.takeIf { it > 0 }

        return if (isAnime) {
            newAnimeLoadResponse(siteTitle, url, TvType.Anime) {
                this.posterUrl = poster
                this.backgroundPosterUrl = backdrop
                this.plot = plot
                this.year = year
                this.tags = tags
                this.duration = runtime
                if (rating != null) this.score = Score.from10(rating)
                addEpisodes(DubStatus.Subbed, episodes)
                addActors(cast)
                if (trailerKey != null) addTrailer("https://www.youtube.com/watch?v=$trailerKey")
            }
        } else {
            newTvSeriesLoadResponse(siteTitle, url, TvType.TvSeries, episodes) {
                this.posterUrl = poster
                this.backgroundPosterUrl = backdrop
                this.plot = plot
                this.year = year
                this.tags = tags
                this.duration = runtime
                if (rating != null) this.score = Score.from10(rating)
                addActors(cast)
                if (trailerKey != null) addTrailer("https://www.youtube.com/watch?v=$trailerKey")
            }
        }
    }

    // ---------- LİNKLER ----------
    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val pageUrl = data.substringBefore("#")
        val html = app.get(pageUrl, headers = hdrs, referer = "$mainUrl/").text
        var found = false

        // 1) pilavyerplay gömülü oynatıcı
        val pv = Regex("data-pv=\"([^\"]+)\"").find(html)?.groupValues?.get(1)
        val origin = Regex("src=\"(https?://[^\"/]+)/assets/js/core\\.js").find(html)?.groupValues?.get(1)
        if (pv != null && origin != null) {
            if (extractPlayer("$origin/assets/js/s.php?s=$pv", subtitleCallback, callback)) found = true
        }

        // 2) doğrudan video (anime bölümleri)
        val direct = Regex("data-src=\"(https?://[^\"]+/video/[^\"]+)\"").find(html)?.groupValues?.get(1)
        if (direct != null) {
            callback(
                newExtractorLink(name, "$name Direkt", direct, ExtractorLinkType.VIDEO) {
                    this.referer = pageUrl
                    this.quality = Qualities.Unknown.value
                    this.headers = mapOf("Referer" to pageUrl, "User-Agent" to ua)
                }
            )
            found = true
        }
        return found
    }

    private suspend fun extractPlayer(
        playerUrl: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val origin = Regex("^(https?://[^/]+)").find(playerUrl)?.groupValues?.get(1) ?: return false
        val html = app.get(
            playerUrl,
            headers = hdrs + mapOf("Referer" to "$mainUrl/"),
            referer = "$mainUrl/"
        ).text
        val raw = Regex("window\\.__PLAYER__\\s*=\\s*(\\{.*?\\});\\s*</script>", RegexOption.DOT_MATCHES_ALL)
            .find(html)?.groupValues?.get(1) ?: return false
        val json = try {
            JSONObject(raw)
        } catch (e: Exception) {
            return false
        }
        val stream = json.str("stream") ?: return false
        val h = mapOf("Referer" to playerUrl, "Origin" to origin, "User-Agent" to ua)
        callback(
            newExtractorLink(name, name, stream, ExtractorLinkType.M3U8) {
                this.referer = playerUrl
                this.quality = Qualities.Unknown.value
                this.headers = h
            }
        )
        val subs = json.optJSONArray("subs")
        if (subs != null) {
            for (i in 0 until subs.length()) {
                val s = subs.optJSONObject(i) ?: continue
                val src = s.str("src") ?: continue
                subtitleCallback(newSubtitleFile(s.str("label") ?: s.str("lang") ?: "Türkçe", src))
            }
        }
        return true
    }
}
