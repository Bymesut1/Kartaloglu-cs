package com.bymesut1

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.LoadResponse.Companion.addTrailer
import com.lagradost.cloudstream3.utils.*
import com.lagradost.cloudstream3.utils.AppUtils.tryParseJson
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLEncoder

class HDFilmizleBest : MainAPI() {
    override var mainUrl = "https://www.hdfilmizle.best"
    override var name = "HDFilmizle Best"
    override val hasMainPage = true
    override var lang = "tr"
    override val hasQuickSearch = false
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    private val tmdbKey = "000316508321ce461cf81e7c6815eec7"
    private val tmdbApi = "https://api.themoviedb.org/3"
    private val tmdbImg = "https://image.tmdb.org/t/p"
    private val nonceRegex = Regex("_hdfNonce_\\s*=\\s*\"([^\"]+)\"")
    private val epRegex = Regex("-(\\d+)-sezon-(\\d+)-bolum")
    private val genericEpName =
        Regex("^(\\d+\\. ?Bölüm|Bölüm ?\\d+|Episode ?\\d+)$", RegexOption.IGNORE_CASE)
    private var nonceCache: String? = null

    // ---------------------------------------------------------------- KATEGORİLER
    private val genres = listOf(
        "aksiyon" to "Aksiyon", "aile" to "Aile", "animasyon" to "Animasyon",
        "belgesel" to "Belgesel", "bilim-kurgu" to "Bilim Kurgu", "biyografi" to "Biyografi",
        "dram" to "Dram", "fantastik" to "Fantastik", "gerilim" to "Gerilim",
        "gizem" to "Gizem", "komedi" to "Komedi", "korku" to "Korku",
        "macera" to "Macera", "muzik" to "Müzik", "romantik" to "Romantik",
        "savas" to "Savaş", "spor" to "Spor", "suc" to "Suç",
        "tarih" to "Tarih", "western" to "Western"
    )
    private val years = (2026 downTo 2015).map { it.toString() }
    private val countries = listOf(
        "turkiye" to "Türkiye", "abd" to "ABD", "ingiltere" to "İngiltere",
        "guney-kore" to "Güney Kore", "japonya" to "Japonya", "fransa" to "Fransa",
        "ispanya" to "İspanya", "italya" to "İtalya", "almanya" to "Almanya",
        "hindistan" to "Hindistan", "kanada" to "Kanada", "cin" to "Çin"
    )

    override val mainPage = mainPageOf(
        "$mainUrl/film/" to "Son Eklenen Filmler",
        "$mainUrl/dizi/" to "Son Eklenen Diziler",
        "$mainUrl/imdb-top-250/" to "IMDb Top 250",
        "$mainUrl/yerli-filmler/" to "Yerli Filmler",
        "$mainUrl/olmeden-izle/" to "Ölmeden İzle",
        "$mainUrl/seri-filmler/" to "Seri Filmler",
        "$mainUrl/eski-filmler/" to "Eski Filmler"
    ) + genres.map { (slug, ad) ->
        MainPageData("$ad Filmleri", "$mainUrl/tur/$slug/")
    } + genres.map { (slug, ad) ->
        MainPageData("$ad Dizileri", "$mainUrl/tur/$slug/?tip=dizi")
    } + years.map { y ->
        MainPageData("$y Filmleri", "$mainUrl/yil/$y/")
    } + countries.map { (slug, ad) ->
        MainPageData("$ad Filmleri", "$mainUrl/ulke/$slug/")
    }

    // ---------------------------------------------------------------- ANA SAYFA
    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val base = request.data.substringBefore("?")
        val query = request.data.substringAfter("?", "")
        val url = buildString {
            append(base.trimEnd('/')).append('/')
            if (page > 1) append("page/$page/")
            if (query.isNotEmpty()) append("?$query")
        }
        val doc = app.get(url, referer = "$mainUrl/").document
        val items = doc.parseCards()
        val hasNext = doc.select("ul.pagination a.page-link")
            .any { it.attr("href").contains("/page/${page + 1}/") }
        return newHomePageResponse(request.name, items, hasNext = items.isNotEmpty() && hasNext)
    }

    // ---------------------------------------------------------------- KART PARSE
    private fun fixPoster(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val url = fixUrl(raw.trim())
        if (url.contains("/arka-plan/")) {
            val base = url.substringAfterLast("/").replace(Regex("-\\d+x\\d+(?=\\.\\w+$)"), "")
            return "$mainUrl/wp-content/uploads/afis/" +
                base.replace(Regex("(\\.\\w+)$"), "-200x300$1")
        }
        return url
    }

    private fun Document.parseCards(): List<SearchResponse> =
        select("a.item[href]").mapNotNull { it.toSearchResult() }.distinctBy { it.url }

    private fun Element.toSearchResult(): SearchResponse? {
        if (hasClass("soon")) return null
        val href = fixUrlNull(attr("href")) ?: return null
        val isSeries = href.contains("/dizi/")
        if (!isSeries && !href.contains("/film/")) return null

        val img = selectFirst("img")
        val title = attr("data-title").ifBlank {
            selectFirst(".hdf-item-footer .title, .hdf-item-title")?.text().orEmpty()
        }.ifBlank { img?.attr("alt").orEmpty() }.trim()
        if (title.isBlank()) return null

        val rawPoster = img?.attr("src")?.takeIf { it.isNotBlank() }
            ?: img?.attr("data-src")?.takeIf { it.isNotBlank() }
            ?: img?.attr("srcset")?.substringBefore(" ")?.takeIf { it.isNotBlank() }
        val poster = fixPoster(rawPoster)

        return if (isSeries) {
            newTvSeriesSearchResponse(title, href, TvType.TvSeries) { this.posterUrl = poster }
        } else {
            newMovieSearchResponse(title, href, TvType.Movie) { this.posterUrl = poster }
        }
    }

    // ---------------------------------------------------------------- ARAMA
    override suspend fun search(query: String): List<SearchResponse> {
        val q = URLEncoder.encode(query, "UTF-8")
        val doc = app.get("$mainUrl/?s=$q", referer = "$mainUrl/").document
        val items = doc.parseCards()
        if (items.isNotEmpty()) return items
        return autocomplete(query)
    }

    private suspend fun autocomplete(query: String): List<SearchResponse> {
        val nonce = nonceCache ?: nonceRegex.find(app.get("$mainUrl/").text)
            ?.groupValues?.get(1).also { nonceCache = it }
        val q = URLEncoder.encode(query, "UTF-8")
        val txt = app.get(
            "$mainUrl/ajax/autocomplete/?s=$q&lang=tr",
            headers = mapOf(
                "X-HDF-Nonce" to nonce.orEmpty(),
                "X-Requested-With" to "XMLHttpRequest"
            ),
            referer = "$mainUrl/"
        ).text
        val html = tryParseJson<AutoResp>(txt)?.kayitlar ?: return emptyList()
        return Jsoup.parse(html).select("a[href]").mapNotNull { a ->
            val href = fixUrlNull(a.attr("href")) ?: return@mapNotNull null
            val isSeries = href.contains("/dizi/")
            if (!isSeries && !href.contains("/film/")) return@mapNotNull null
            val title = a.selectFirst(".title")?.text()?.trim().orEmpty()
            if (title.isBlank()) return@mapNotNull null
            val poster = fixPoster(a.selectFirst("img")?.attr("src"))
            if (isSeries) newTvSeriesSearchResponse(title, href, TvType.TvSeries) { this.posterUrl = poster }
            else newMovieSearchResponse(title, href, TvType.Movie) { this.posterUrl = poster }
        }
    }

    // ---------------------------------------------------------------- SİTE BİLGİSİ
    private fun Document.siteTitle(): String? =
        selectFirst("#hdf-kunye-kutusu h1.title")?.ownText()
            ?.replace(Regex("\\s*izle\\s*$", RegexOption.IGNORE_CASE), "")
            ?.trim()?.ifBlank { null }

    private fun Document.siteYear(): Int? =
        selectFirst("#hdf-kunye-kutusu h1.title .date a")?.text()?.trim()?.toIntOrNull()

    private fun Document.sitePoster(): String? =
        selectFirst("#hdf-kunye-kutusu img.hdf-cover-img")?.attr("src")
            ?.takeIf { it.isNotBlank() }
            ?.let { fixUrl(it).replace(Regex("-\\d+x\\d+(?=\\.\\w+$)"), "") }

    private fun Document.siteBackdrop(): String? =
        selectFirst("meta[property=og:image]")?.attr("content")?.takeIf { it.isNotBlank() }

    private fun Document.sitePlot(): String? =
        selectFirst(".hdf-info-description p")?.text()?.trim()?.ifBlank { null }

    private fun Document.siteTags(): List<String> =
        select("#hdf-kunye-kutusu .info .type a").map { it.text().trim() }.filter { it.isNotBlank() }

    private fun Document.siteDuration(): Int? =
        selectFirst("#hdf-kunye-kutusu .info .time")?.text()
            ?.let { Regex("(\\d+)").find(it)?.value?.toIntOrNull() }

    private fun Document.siteScore(): Double? =
        selectFirst("#hdf-kunye-kutusu .imdb-link b")?.text()?.trim()?.toDoubleOrNull()
            ?.takeIf { it > 0 }

    private fun Document.siteTrailer(): String? =
        selectFirst("a.hdf-fragman-btn")?.attr("data-video_url")?.takeIf { it.isNotBlank() }

    private fun Document.siteActors(): List<ActorData> =
        select(".hdf-oyuncu-list a.cast").mapNotNull { a ->
            val img = a.selectFirst("img")
            val name = a.selectFirst(".hdf-cast-name")?.text()?.trim()?.ifBlank { null }
                ?: img?.attr("alt")?.trim()?.ifBlank { null }
                ?: return@mapNotNull null
            val image = img?.attr("src")?.takeIf { it.isNotBlank() }?.let { fixUrl(it) }
            val role = a.attr("title").substringAfter("—", "").trim().ifBlank { null }
            ActorData(Actor(name, image), roleString = role)
        }

    private data class SiteEp(val url: String, val season: Int, val episode: Int, val name: String?)

    private fun Document.siteEpisodes(): List<SiteEp> {
        var links = select("#seasons a.hdf-item-ep[href]")
        if (links.isEmpty()) links = select("a.hdf-item-ep[href]")
        return links.mapNotNull { a ->
            val href = fixUrlNull(a.attr("href")) ?: return@mapNotNull null
            val m = epRegex.find(href)
            var season = m?.groupValues?.get(1)?.toIntOrNull()
            var episode = m?.groupValues?.get(2)?.toIntOrNull()
            if (season == null || episode == null) {
                val t = Regex("(\\d+)\\. Sezon\\s*/\\s*(\\d+)\\. Bölüm")
                    .find(a.selectFirst(".hdf-ep-title")?.text().orEmpty())
                season = t?.groupValues?.get(1)?.toIntOrNull()
                episode = t?.groupValues?.get(2)?.toIntOrNull()
            }
            if (season == null || episode == null) return@mapNotNull null
            SiteEp(href, season, episode, a.selectFirst(".hdf-ep-details")?.text()?.trim())
        }.distinctBy { it.url }.sortedWith(compareBy({ it.season }, { it.episode }))
    }

    // ---------------------------------------------------------------- LOAD
    override suspend fun load(url: String): LoadResponse? {
        var pageUrl = url
        if (pageUrl.contains("/bolum/")) {
            val epDoc = app.get(pageUrl, referer = "$mainUrl/").document
            pageUrl = epDoc.selectFirst("a.hdf-btn-home")?.attr("href")
                ?.takeIf { it.isNotBlank() }?.let { fixUrl(it) } ?: return null
        }
        val doc = app.get(pageUrl, referer = "$mainUrl/").document
        return if (pageUrl.contains("/dizi/")) loadSeries(pageUrl, doc) else loadMovie(pageUrl, doc)
    }

    private suspend fun loadMovie(url: String, doc: Document): LoadResponse? {
        val title = doc.siteTitle() ?: return null
        val recs = doc.select(".related a.item[href]").mapNotNull { it.toSearchResult() }
            .distinctBy { it.url }
        return newMovieLoadResponse(title, url, TvType.Movie, url) {
            this.posterUrl = doc.sitePoster()
            this.backgroundPosterUrl = doc.siteBackdrop()
            this.year = doc.siteYear()
            this.plot = doc.sitePlot()
            this.tags = doc.siteTags()
            this.duration = doc.siteDuration()
            doc.siteScore()?.let { this.score = Score.from10(it) }
            this.actors = doc.siteActors()
            this.recommendations = recs
            addTrailer(doc.siteTrailer())
        }
    }

    private suspend fun loadSeries(url: String, doc: Document): LoadResponse? {
        val title = doc.siteTitle() ?: return null
        val siteYear = doc.siteYear()
        val siteEps = doc.siteEpisodes()
        val imdbId = doc.selectFirst(".imdb-link")?.attr("data-id")?.takeIf { it.startsWith("tt") }

        val tvId = findTmdbTv(imdbId, title, siteYear)
        val tv = tvId?.let { fetchTmdbTv(it) }
        val tmdbEps = if (tvId != null) tmdbEpisodes(tvId, siteEps.map { it.season }.toSet())
        else emptyMap()

        val sitePoster = doc.sitePoster()
        val poster = tv?.poster_path?.let { "$tmdbImg/w500$it" } ?: sitePoster

        val episodes = siteEps.map { se ->
            val tm = tmdbEps[se.season to se.episode]
            newEpisode(se.url) {
                this.name = tm?.name?.takeIf { it.isNotBlank() } ?: se.name
                this.season = se.season
                this.episode = se.episode
                this.posterUrl = tm?.still_path?.let { "$tmdbImg/w300$it" } ?: poster
                this.description = tm?.overview?.takeIf { it.isNotBlank() }
                addDate(tm?.air_date)
            }
        }

        val recs = doc.select(".related a.item[href]").mapNotNull { it.toSearchResult() }
            .distinctBy { it.url }

        val tmdbActors = tv?.credits?.cast.orEmpty().filter { !it.name.isNullOrBlank() }.take(25)
            .map { c ->
                ActorData(
                    Actor(c.name.orEmpty(), c.profile_path?.let { "$tmdbImg/w185$it" }),
                    roleString = c.character?.takeIf { it.isNotBlank() }
                )
            }

        return newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodes) {
            this.posterUrl = poster
            this.backgroundPosterUrl = tv?.backdrop_path?.let { "$tmdbImg/w1280$it" } ?: doc.siteBackdrop()
            this.year = tv?.first_air_date?.take(4)?.toIntOrNull() ?: siteYear
            this.plot = tv?.overview?.takeIf { it.isNotBlank() } ?: doc.sitePlot()
            this.tags = tv?.genres?.mapNotNull { it.name }?.takeIf { it.isNotEmpty() } ?: doc.siteTags()
            (tv?.vote_average?.takeIf { it > 0 } ?: doc.siteScore())?.let { this.score = Score.from10(it) }
            this.actors = if (tmdbActors.isNotEmpty()) tmdbActors else doc.siteActors()
            this.recommendations = recs
            addTrailer(doc.siteTrailer())
        }
    }

    // ---------------------------------------------------------------- TMDB
    private suspend fun findTmdbTv(imdbId: String?, title: String, year: Int?): Int? {
        if (!imdbId.isNullOrBlank()) {
            val r = runCatching {
                tryParseJson<TmdbFind>(
                    app.get("$tmdbApi/find/$imdbId?api_key=$tmdbKey&external_source=imdb_id&language=tr-TR").text
                )
            }.getOrNull()
            r?.tv_results?.firstOrNull()?.id?.let { return it }
        }
        val q = URLEncoder.encode(title, "UTF-8")
        if (year != null) {
            val r = runCatching {
                tryParseJson<TmdbSearch>(
                    app.get("$tmdbApi/search/tv?api_key=$tmdbKey&language=tr-TR&query=$q&first_air_date_year=$year").text
                )
            }.getOrNull()
            r?.results?.firstOrNull()?.id?.let { return it }
        }
        val r = runCatching {
            tryParseJson<TmdbSearch>(
                app.get("$tmdbApi/search/tv?api_key=$tmdbKey&language=tr-TR&query=$q").text
            )
        }.getOrNull()
        return r?.results?.firstOrNull()?.id
    }

    private suspend fun fetchTmdbTv(id: Int): TmdbTv? {
        val tr = runCatching {
            tryParseJson<TmdbTv>(
                app.get("$tmdbApi/tv/$id?api_key=$tmdbKey&language=tr-TR&append_to_response=credits").text
            )
        }.getOrNull() ?: return null
        if (!tr.overview.isNullOrBlank()) return tr
        val en = runCatching {
            tryParseJson<TmdbTv>(app.get("$tmdbApi/tv/$id?api_key=$tmdbKey&language=en-US").text)
        }.getOrNull()
        return tr.copy(overview = en?.overview, poster_path = tr.poster_path ?: en?.poster_path)
    }

    private suspend fun tmdbEpisodes(
        tvId: Int,
        seasons: Set<Int>
    ): Map<Pair<Int, Int>, TmdbEpisode> = coroutineScope {
        seasons.map { s ->
            async {
                var eps = runCatching {
                    tryParseJson<TmdbSeason>(
                        app.get("$tmdbApi/tv/$tvId/season/$s?api_key=$tmdbKey&language=tr-TR").text
                    )?.episodes
                }.getOrNull().orEmpty()
                if (eps.any { it.overview.isNullOrBlank() || isGeneric(it.name) }) {
                    val en = runCatching {
                        tryParseJson<TmdbSeason>(
                            app.get("$tmdbApi/tv/$tvId/season/$s?api_key=$tmdbKey&language=en-US").text
                        )?.episodes
                    }.getOrNull().orEmpty().associateBy { it.episode_number }
                    eps = eps.map { e ->
                        val o = en[e.episode_number]
                        e.copy(
                            name = if (isGeneric(e.name)) (o?.name ?: e.name) else e.name,
                            overview = e.overview?.takeIf { it.isNotBlank() } ?: o?.overview,
                            still_path = e.still_path ?: o?.still_path
                        )
                    }
                }
                eps.mapNotNull { e -> e.episode_number?.let { (s to it) to e } }
            }
        }.awaitAll().flatten().toMap()
    }

    private fun isGeneric(name: String?): Boolean =
        name.isNullOrBlank() || genericEpName.matches(name.trim())

    // ---------------------------------------------------------------- LİNKLER
    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val html = app.get(data, referer = "$mainUrl/").text
        val postId = Regex("id=\"hdf-pjs-(\\d+)\"").find(html)?.groupValues?.get(1)
            ?: Regex("data-post=\"(\\d+)\"").find(html)?.groupValues?.get(1)
            ?: return false
        val nonce = nonceRegex.find(html)?.groupValues?.get(1) ?: nonceCache.orEmpty()
        if (nonce.isNotBlank()) nonceCache = nonce

        var found: VideoSrcResp? = null
        for (mr in 0..1) {
            val text = app.post(
                "$mainUrl/ajax/videosrc/?id=$postId&lang=tr&mr=$mr",
                headers = mapOf(
                    "X-HDF-Nonce" to nonce,
                    "X-Requested-With" to "XMLHttpRequest",
                    "Accept" to "application/json",
                    "Origin" to mainUrl
                ),
                referer = data
            ).text
            val r = tryParseJson<VideoSrcResp>(text)
            if (r != null && r.sonuc == "ok" && !r.src.isNullOrBlank()) {
                found = r
                break
            }
        }
        val resp = found ?: return false
        val src = resp.src ?: return false

        resp.tracks.orEmpty().forEach { t ->
            val u = t.src ?: return@forEach
            subtitleCallback.invoke(newSubtitleFile(t.label ?: t.srclang ?: "Altyazı", u))
        }

        callback.invoke(
            newExtractorLink(name, name, src, ExtractorLinkType.M3U8) {
                this.referer = "$mainUrl/"
                this.quality = Qualities.P1080.value
                this.headers = mapOf("Referer" to "$mainUrl/")
            }
        )
        return true
    }

    // ---------------------------------------------------------------- MODELLER
    data class VideoSrcResp(
        val sonuc: String? = null,
        val src: String? = null,
        val tracks: List<TrackItem>? = null
    )

    data class TrackItem(
        val src: String? = null,
        val srclang: String? = null,
        val label: String? = null,
        val forced: Boolean? = null
    )

    data class AutoResp(val sonuc_kodu: String? = null, val kayitlar: String? = null)

    data class TmdbFind(val tv_results: List<TmdbIdItem>? = null)
    data class TmdbSearch(val results: List<TmdbIdItem>? = null)
    data class TmdbIdItem(val id: Int? = null)
    data class TmdbGenre(val name: String? = null)
    data class TmdbCast(
        val name: String? = null,
        val character: String? = null,
        val profile_path: String? = null
    )
    data class TmdbCredits(val cast: List<TmdbCast>? = null)
    data class TmdbTv(
        val id: Int? = null,
        val name: String? = null,
        val overview: String? = null,
        val poster_path: String? = null,
        val backdrop_path: String? = null,
        val first_air_date: String? = null,
        val vote_average: Double? = null,
        val genres: List<TmdbGenre>? = null,
        val credits: TmdbCredits? = null
    )
    data class TmdbSeason(val episodes: List<TmdbEpisode>? = null)
    data class TmdbEpisode(
        val episode_number: Int? = null,
        val name: String? = null,
        val overview: String? = null,
        val still_path: String? = null,
        val air_date: String? = null
    )
}
