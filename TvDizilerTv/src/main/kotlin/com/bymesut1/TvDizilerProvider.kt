package com.bymesut1

import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import com.lagradost.cloudstream3.utils.AppUtils.tryParseJson
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLEncoder
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Locale

class TvDizilerProvider : MainAPI() {
    override var mainUrl = "https://tvdiziler.tv"
    override var name = "TvDiziler"
    override var lang = "tr"
    override val hasMainPage = true
    override val hasQuickSearch = false
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(TvType.TvSeries, TvType.Movie)

    private val tmdbKey = "000316508321ce461cf81e7c6815eec7"
    private val tmdbApi = "https://api.themoviedb.org/3"
    private val tmdbImg = "https://image.tmdb.org/t/p"

    private val ua =
        "Mozilla/5.0 (Linux; Android 13; 21081111RG Build/TP1A.220624.014; wv) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Version/4.0 Chrome/158.0.8127.92 Mobile Safari/537.36"
    private val hdr = mapOf("User-Agent" to ua, "Accept-Language" to "tr-TR,tr;q=0.9")

    private val turler = listOf(
        "aile" to "Aile",
        "aksiyon" to "Aksiyon",
        "aksiyon-macera" to "Aksiyon & Macera",
        "animasyon" to "Animasyon",
        "belgesel" to "Belgesel",
        "bilim-kurgu" to "Bilim Kurgu",
        "bilim-kurgu-fantazi" to "Bilim Kurgu & Fantazi",
        "cocuklar" to "Çocuklar",
        "dram" to "Dram",
        "fantastik" to "Fantastik",
        "gerceklik" to "Gerçeklik",
        "gerilim" to "Gerilim",
        "gizem" to "Gizem",
        "haber" to "Haber",
        "komedi" to "Komedi",
        "korku" to "Korku",
        "macera" to "Macera",
        "muzik" to "Müzik",
        "pembe-dizi" to "Pembe Dizi",
        "romantik" to "Romantik",
        "savas" to "Savaş",
        "savas-politik" to "Savaş & Politik",
        "suc" to "Suç",
        "talk" to "Talk",
        "tarih" to "Tarih",
        "tv-film" to "TV Film",
        "vahsi-bati" to "Vahşi Batı",
        "yarisma" to "Yarışma"
    )

    private val mainPairs: List<Pair<String, String>> = listOf(
        "$mainUrl/#featured" to "Öne Çıkan Diziler",
        "$mainUrl/#latest" to "Son Bölümler",
        "$mainUrl/dizi-izle" to "Tüm Diziler (A-Z)",
        "$mainUrl/film-izle" to "Tüm Filmler"
    ) + turler.map { "$mainUrl/dizi/tur/${it.first}" to "Dizi • ${it.second}" } +
        turler.map { "$mainUrl/film/tur/${it.first}" to "Film • ${it.second}" }

    override val mainPage = mainPageOf(*mainPairs.toTypedArray())

    // ------------------------------------------------------------------ ANA SAYFA

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        if (page > 1) return newHomePageResponse(request.name, emptyList(), false)

        val key = request.data.substringAfter("#", "")
        val url = request.data.substringBefore("#")
        val doc = app.get(url, headers = hdr, referer = "$mainUrl/").document

        val elements = when (key) {
            "featured" -> doc.select(".poster-media")
            "latest" -> doc.select(".poster-xs")
            else -> doc.select(".poster-md, .movies-list li:has(a[href])")
        }

        var items = elements.mapNotNull { it.toCard() }
        items = if (key == "latest") items.distinctBy { it.name } else items.distinctBy { it.url }

        return newHomePageResponse(HomePageList(request.name, items), false)
    }

    // ------------------------------------------------------------------ ARAMA

    override suspend fun search(query: String): List<SearchResponse> {
        val q = URLEncoder.encode(query, "UTF-8")
        val res = app.post(
            "$mainUrl/search?qr=$q",
            headers = hdr + mapOf("X-Requested-With" to "XMLHttpRequest"),
            referer = "$mainUrl/"
        ).parsedSafe<SiteSearch>() ?: return emptyList()

        val html = res.data ?: return emptyList()
        return Jsoup.parse(html, mainUrl).select(".poster-md")
            .mapNotNull { it.toCard() }
            .distinctBy { it.url }
    }

    // ------------------------------------------------------------------ DETAY

    override suspend fun load(url: String): LoadResponse? {
        val doc = app.get(url, headers = hdr, referer = "$mainUrl/").document

        if (isMovieUrl(url)) return loadMovie(url, doc)

        if (!url.contains("/dizi/")) {
            val seriesHref = doc.select(".breadcrumb a[href]").firstOrNull {
                it.attr("href").startsWith("dizi/")
            }?.attr("href")
                ?: doc.select("a[href]").firstOrNull {
                    val h = it.attr("href")
                    h.startsWith("dizi/") && !h.startsWith("dizi/tur") && !h.contains("tartisma")
                }?.attr("href")
                ?: return null
            return load(fixUrl(seriesHref))
        }

        return loadSeries(url, doc)
    }

    private suspend fun loadSeries(url: String, doc: Document): LoadResponse? {
        val h1 = doc.selectFirst("h1")
        val rawTitle = (h1?.ownText()?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("[itemprop=name]")?.text()
            ?: return null).cleanTitle()

        val siteYear = Regex("(\\d{4})").find(h1?.selectFirst("span")?.text().orEmpty())
            ?.value?.toIntOrNull()
            ?: doc.select(".series-profile-info li")
                .firstOrNull { it.selectFirst("span")?.text()?.contains("Yapım") == true }
                ?.selectFirst("p")?.text()?.trim()?.toIntOrNull()

        val sitePoster = doc.selectFirst(".series-profile-image img")?.imgUrl()
        val sitePlot = doc.selectFirst("[itemprop=description]")?.text()?.trim()
        val siteTags = doc.select(".series-profile-type a").map { it.text().trim() }
        val siteTrailer = doc.selectFirst("[data-yt]")?.attr("data-yt")?.takeIf { it.isNotBlank() }

        // Sitedeki bölümler (sadece bunlar listelenir)
        val epLinks = doc.select(".series-profile-episode-buttons a[href]").map { fixUrl(it.attr("href")) }
        var siteEps: List<SiteEp> = emptyList()
        for (link in epLinks) {
            siteEps = try {
                parseSiteEpisodes(app.get(link, headers = hdr, referer = url).document)
            } catch (e: Exception) {
                emptyList()
            }
            if (siteEps.isNotEmpty()) break
        }

        // TMDB
        val tmdbId = findTmdb("tv", rawTitle, siteYear)
        val det = tmdbId?.let {
            tryParseJson<TmdbDetails>(
                tmdb("tv/$it", "&append_to_response=credits,videos&include_video_language=tr,en,null")
            )
        }

        val epMeta = HashMap<Pair<Int, Int>, TmdbEpisode>()
        if (tmdbId != null && siteEps.isNotEmpty()) {
            val tmdbSeasons = det?.seasons.orEmpty()
                .filter { (it.seasonNumber ?: 0) > 0 }
                .sortedBy { it.seasonNumber }
            val siteSeasonNums = siteEps.map { it.season }.distinct()

            val firstSeasonCount = tmdbSeasons.firstOrNull { it.seasonNumber == siteSeasonNums[0] }?.episodeCount
            val absolute = siteSeasonNums.size == 1 && tmdbSeasons.size > 1 &&
                siteEps.maxOf { it.number } > (firstSeasonCount ?: Int.MAX_VALUE)

            if (absolute) {
                val flat = ArrayList<TmdbEpisode>()
                for (s in tmdbSeasons) {
                    val sn = s.seasonNumber ?: continue
                    tryParseJson<TmdbSeason>(tmdb("tv/$tmdbId/season/$sn"))?.episodes
                        ?.sortedBy { it.episodeNumber ?: 0 }
                        ?.let { flat.addAll(it) }
                }
                siteEps.forEach { e ->
                    flat.getOrNull(e.number - 1)?.let { epMeta[e.season to e.number] = it }
                }
            } else {
                for (sn in siteSeasonNums) {
                    tryParseJson<TmdbSeason>(tmdb("tv/$tmdbId/season/$sn"))?.episodes?.forEach { t ->
                        t.episodeNumber?.let { epMeta[sn to it] = t }
                    }
                }
            }
        }

        val episodes = siteEps.map { e ->
            val m = epMeta[e.season to e.number]
            newEpisode(e.url) {
                this.name = m?.name?.takeIf { it.isNotBlank() } ?: "${e.number}. Bölüm"
                this.season = e.season
                this.episode = e.number
                this.posterUrl = m?.stillPath?.let { "$tmdbImg/w300$it" }
                this.description = m?.overview?.takeIf { it.isNotBlank() }
                this.runTime = m?.runtime
                this.date = parseDate(m?.airDate ?: e.date)
            }
        }

        val siteCast = doc.select(".series-profile-cast li").mapNotNull { li ->
            val n = li.selectFirst("h5")?.text()?.trim()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val img = li.selectFirst("img")?.imgUrl()?.takeIf { !it.contains("avatar") }
            ActorData(Actor(n, img), roleString = li.selectFirst("p")?.text()?.takeIf { it.isNotBlank() })
        }

        return newTvSeriesLoadResponse(det?.name ?: rawTitle, url, TvType.TvSeries, episodes) {
            this.posterUrl = det?.posterPath?.let { "$tmdbImg/w500$it" } ?: sitePoster
            this.backgroundPosterUrl = det?.backdropPath?.let { "$tmdbImg/original$it" }
            this.plot = det?.overview?.takeIf { it.isNotBlank() } ?: sitePlot
            this.year = det?.firstAirDate?.take(4)?.toIntOrNull() ?: siteYear
            this.tags = det?.genres?.mapNotNull { it.name }?.takeIf { it.isNotEmpty() } ?: siteTags
            this.duration = det?.episodeRunTime?.firstOrNull()
            this.score = det?.voteAverage?.takeIf { it > 0 }?.let { Score.from10(it) }
            this.actors = det?.credits.toActors() ?: siteCast.takeIf { it.isNotEmpty() }
            val yt = det?.videos.youtubeTrailer() ?: siteTrailer
            if (yt != null) addTrailer("https://www.youtube.com/watch?v=$yt")
        }
    }

    private suspend fun loadMovie(url: String, doc: Document): LoadResponse? {
        val h1 = doc.selectFirst("h1")
        val rawTitle = (h1?.ownText()?.takeIf { it.isNotBlank() }
            ?: h1?.text()
            ?: doc.selectFirst("[itemprop=name]")?.text()
            ?: return null).cleanTitle()

        val siteYear = Regex("(\\d{4})").find(h1?.selectFirst("span")?.text().orEmpty())
            ?.value?.toIntOrNull()
        val sitePoster = doc.selectFirst("img.lazy-wc")?.imgUrl()
            ?: doc.selectFirst("meta[property=og:image]")?.attr("content")
        val sitePlot = doc.selectFirst("[itemprop=description]")?.text()?.trim()
        val siteTags = doc.select("a[href*=film/tur/]").map { it.text().trim() }.distinct()

        val tmdbId = findTmdb("movie", rawTitle, siteYear)
        val det = tmdbId?.let {
            tryParseJson<TmdbDetails>(
                tmdb("movie/$it", "&append_to_response=credits,videos&include_video_language=tr,en,null")
            )
        }

        return newMovieLoadResponse(det?.title ?: rawTitle, url, TvType.Movie, url) {
            this.posterUrl = det?.posterPath?.let { "$tmdbImg/w500$it" } ?: sitePoster
            this.backgroundPosterUrl = det?.backdropPath?.let { "$tmdbImg/original$it" }
            this.plot = det?.overview?.takeIf { it.isNotBlank() } ?: sitePlot
            this.year = det?.releaseDate?.take(4)?.toIntOrNull() ?: siteYear
            this.tags = det?.genres?.mapNotNull { it.name }?.takeIf { it.isNotEmpty() } ?: siteTags
            this.duration = det?.runtime
            this.score = det?.voteAverage?.takeIf { it > 0 }?.let { Score.from10(it) }
            this.actors = det?.credits.toActors()
            val yt = det?.videos.youtubeTrailer()
            if (yt != null) addTrailer("https://www.youtube.com/watch?v=$yt")
        }
    }

    // ------------------------------------------------------------------ VİDEO LİNKLERİ

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val doc = app.get(data, headers = hdr, referer = "$mainUrl/").document
        var found = false
        val seen = HashSet<String>()

        val tabNames = doc.select("ul.tab li[data-number]")
            .associate { it.attr("data-number") to it.text().trim() }

        val srcRegex = Regex("""file\s*:\s*"([^"]+)"(?:\s*,\s*label\s*:\s*"([^"]*)")?""")

        for (box in doc.select(".series-watch-alternatives")) {
            val tab = tabNames[box.id()].orEmpty()
            for (btn in box.select("button[data-hhs]")) {
                val hhs = btn.attr("data-hhs")
                if (hhs.isBlank() || hhs.contains("404")) continue

                val btnLabel = btn.attr("title").ifBlank { btn.text() }.trim()
                val sourceName = listOf(tab, btnLabel).filter { it.isNotBlank() }.joinToString(" - ")

                val html = try {
                    app.get(fixUrl(hhs), headers = hdr, referer = data).text
                } catch (e: Exception) {
                    continue
                }

                for (m in srcRegex.findAll(html)) {
                    val link = m.groupValues[1].replace("\\/", "/")
                    if (!link.startsWith("http") || !seen.add(link)) continue
                    val label = m.groupValues.getOrNull(2).orEmpty()
                    val isHls = link.contains(".m3u8")

                    callback(
                        newExtractorLink(
                            source = name,
                            name = if (sourceName.isNotBlank()) "$name $sourceName" else name,
                            url = link,
                            type = if (isHls) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                        ) {
                            this.referer = data
                            this.quality = getQualityFromName(label)
                            this.headers = mapOf("Origin" to mainUrl, "User-Agent" to ua)
                        }
                    )
                    found = true
                }
            }
        }

        if (!found) {
            for (f in doc.select("iframe[src]")) {
                val src = fixUrl(f.attr("src"))
                if (src.contains("recaptcha") || src.contains("404")) continue
                if (loadExtractor(src, data, subtitleCallback, callback)) found = true
            }
        }
        return found
    }

    // ------------------------------------------------------------------ YARDIMCILAR

    private data class SiteEp(val season: Int, val number: Int, val url: String, val date: String?)

    private fun parseSiteEpisodes(doc: Document): List<SiteEp> =
        doc.select(".swiper-slide[data-season]").mapNotNull { s ->
            val a = s.selectFirst("a[href]") ?: return@mapNotNull null
            val season = s.attr("data-season").toIntOrNull() ?: 1
            val num = s.selectFirst("[itemprop=episodeNumber]")?.text()?.trim()?.toIntOrNull()
                ?: Regex("(\\d+)").find(a.selectFirst("h3")?.text().orEmpty())?.value?.toIntOrNull()
                ?: return@mapNotNull null
            SiteEp(
                season, num, fixUrl(a.attr("href")),
                s.selectFirst("meta[itemprop=datePublished]")?.attr("content")
            )
        }.distinctBy { it.url }.sortedWith(compareBy({ it.season }, { it.number }))

    private fun isMovieUrl(url: String) = url.contains("/film/") && !url.contains("/film/tur/")

    private fun Element.imgUrl(): String? {
        val raw = attr("data-src").ifBlank { attr("src") }
        return if (raw.isBlank()) null else fixUrl(raw)
    }

    private fun Element.toCard(): SearchResponse? {
        val a = (if (tagName() == "a") this else selectFirst("a[href]")) ?: return null
        val href = a.attr("href")
        if (href.isBlank() || href.startsWith("javascript") || href == "#") return null

        val title = (selectFirst("h3, h2, h4")?.text()?.takeIf { it.isNotBlank() }
            ?: a.selectFirst("img")?.attr("alt")?.takeIf { it.isNotBlank() }
            ?: return null).cleanTitle()
        val poster = a.selectFirst("img")?.imgUrl()
        val url = fixUrl(href)

        return if (isMovieUrl(url)) {
            newMovieSearchResponse(title, url, TvType.Movie) { this.posterUrl = poster }
        } else {
            newTvSeriesSearchResponse(title, url, TvType.TvSeries) { this.posterUrl = poster }
        }
    }

    private fun String.cleanTitle(): String {
        var t = this.replace("&amp;", "&").trim()
        val re = Regex("(?i)\\s+(izle|full|hd)$")
        while (re.containsMatchIn(t)) t = t.replace(re, "").trim()
        return t
    }

    private fun norm(s: String?): String =
        Normalizer.normalize((s ?: "").lowercase(Locale.forLanguageTag("tr")), Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
            .replace('ı', 'i')
            .replace(Regex("[^a-z0-9]"), "")

    private fun parseDate(s: String?): Long? = try {
        s?.takeIf { it.length >= 10 }
            ?.let { SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(it.take(10))?.time }
    } catch (e: Exception) {
        null
    }

    // ------------------------------------------------------------------ TMDB

    private suspend fun tmdb(path: String, extra: String = ""): String? = try {
        app.get("$tmdbApi/$path?api_key=$tmdbKey&language=tr-TR$extra").text
    } catch (e: Exception) {
        null
    }

    private suspend fun findTmdb(kind: String, title: String, year: Int?): Int? {
        val q = URLEncoder.encode(title, "UTF-8")
        val yearParam = when {
            year == null -> ""
            kind == "tv" -> "&first_air_date_year=$year"
            else -> "&year=$year"
        }
        var list = tryParseJson<TmdbSearch>(tmdb("search/$kind", "&query=$q$yearParam"))?.results
        if (list.isNullOrEmpty() && year != null) {
            list = tryParseJson<TmdbSearch>(tmdb("search/$kind", "&query=$q"))?.results
        }
        if (list.isNullOrEmpty()) return null

        val n = norm(title)
        val exact = list.filter {
            norm(it.name ?: it.title) == n || norm(it.originalName ?: it.originalTitle) == n
        }
        return (exact.firstOrNull { it.originCountry?.contains("TR") == true }
            ?: exact.firstOrNull()
            ?: list.firstOrNull())?.id
    }

    private fun TmdbCredits?.toActors(): List<ActorData>? =
        this?.cast.orEmpty()
            .filter { !it.name.isNullOrBlank() }
            .take(25)
            .map {
                ActorData(
                    Actor(it.name!!, it.profilePath?.let { p -> "$tmdbImg/w185$p" }),
                    roleString = it.character?.takeIf { c -> c.isNotBlank() }
                )
            }.takeIf { it.isNotEmpty() }

    private fun TmdbVideos?.youtubeTrailer(): String? =
        this?.results.orEmpty()
            .firstOrNull { it.site == "YouTube" && it.type == "Trailer" }?.key
            ?: this?.results.orEmpty().firstOrNull { it.site == "YouTube" }?.key

    // ------------------------------------------------------------------ VERİ SINIFLARI

    data class SiteSearch(
        @JsonProperty("success") val success: Int? = null,
        @JsonProperty("data") val data: String? = null
    )

    data class TmdbSearch(@JsonProperty("results") val results: List<TmdbItem>? = null)

    data class TmdbItem(
        @JsonProperty("id") val id: Int? = null,
        @JsonProperty("name") val name: String? = null,
        @JsonProperty("title") val title: String? = null,
        @JsonProperty("original_name") val originalName: String? = null,
        @JsonProperty("original_title") val originalTitle: String? = null,
        @JsonProperty("origin_country") val originCountry: List<String>? = null
    )

    data class TmdbGenre(@JsonProperty("name") val name: String? = null)

    data class TmdbSeasonInfo(
        @JsonProperty("season_number") val seasonNumber: Int? = null,
        @JsonProperty("episode_count") val episodeCount: Int? = null
    )

    data class TmdbCast(
        @JsonProperty("name") val name: String? = null,
        @JsonProperty("character") val character: String? = null,
        @JsonProperty("profile_path") val profilePath: String? = null
    )

    data class TmdbCredits(@JsonProperty("cast") val cast: List<TmdbCast>? = null)

    data class TmdbVideo(
        @JsonProperty("key") val key: String? = null,
        @JsonProperty("site") val site: String? = null,
        @JsonProperty("type") val type: String? = null
    )

    data class TmdbVideos(@JsonProperty("results") val results: List<TmdbVideo>? = null)

    data class TmdbDetails(
        @JsonProperty("id") val id: Int? = null,
        @JsonProperty("name") val name: String? = null,
        @JsonProperty("title") val title: String? = null,
        @JsonProperty("overview") val overview: String? = null,
        @JsonProperty("poster_path") val posterPath: String? = null,
        @JsonProperty("backdrop_path") val backdropPath: String? = null,
        @JsonProperty("first_air_date") val firstAirDate: String? = null,
        @JsonProperty("release_date") val releaseDate: String? = null,
        @JsonProperty("vote_average") val voteAverage: Double? = null,
        @JsonProperty("runtime") val runtime: Int? = null,
        @JsonProperty("episode_run_time") val episodeRunTime: List<Int>? = null,
        @JsonProperty("genres") val genres: List<TmdbGenre>? = null,
        @JsonProperty("seasons") val seasons: List<TmdbSeasonInfo>? = null,
        @JsonProperty("credits") val credits: TmdbCredits? = null,
        @JsonProperty("videos") val videos: TmdbVideos? = null
    )

    data class TmdbEpisode(
        @JsonProperty("episode_number") val episodeNumber: Int? = null,
        @JsonProperty("name") val name: String? = null,
        @JsonProperty("overview") val overview: String? = null,
        @JsonProperty("still_path") val stillPath: String? = null,
        @JsonProperty("air_date") val airDate: String? = null,
        @JsonProperty("runtime") val runtime: Int? = null
    )

    data class TmdbSeason(@JsonProperty("episodes") val episodes: List<TmdbEpisode>? = null)
}
