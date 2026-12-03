package com.bymesut1

import android.util.Base64
import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.LoadResponse.Companion.addTrailer
import com.lagradost.cloudstream3.utils.*
import com.lagradost.cloudstream3.utils.AppUtils.parsedSafe
import com.lagradost.cloudstream3.utils.AppUtils.tryParseJson
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLEncoder

class Sine5 : MainAPI() {
    override var mainUrl = "https://sine5.tv"
    override var name = "Sine5"
    override var lang = "tr"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    private val tmdbKey = "000316508321ce461cf81e7c6815eec7"
    private val tmdbApi = "https://api.themoviedb.org/3"
    private val tmdbImg = "https://image.tmdb.org/t/p"
    private val playerHost = "https://player.filmizle.in"
    private val ua = "Mozilla/5.0 (Linux; Android 13; 21081111RG) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/158.0.0.0 Mobile Safari/537.36"
    private val hdrs get() = mapOf("User-Agent" to ua, "Referer" to "$mainUrl/")

    // ---------------- KATEGORİLER ----------------
    override val mainPage = mainPageOf(
        "$mainUrl/" to "Ana Sayfa",
        "$mainUrl/populer-filmler/" to "Popüler Filmler",
        "$mainUrl/imdb-sirali-liste/" to "IMDb Top 250",
        "$mainUrl/category/guney-kore-dizileri-izle/" to "Güney Kore Dizileri",
        "$mainUrl/category/editor-secimi-filmleri-izle/" to "Editör Seçimi",
        "$mainUrl/category/gelecek-filmler-izle/" to "Gelecek Filmler",
        "$mainUrl/category/aile-filmleri-izle/" to "Aile",
        "$mainUrl/category/aksiyon-filmleri-izle/" to "Aksiyon",
        "$mainUrl/category/animasyon-filmleri-izle/" to "Animasyon",
        "$mainUrl/category/belgesel-filmleri/" to "Belgesel",
        "$mainUrl/category/bilim-kurgu-filmleri-izle/" to "Bilim Kurgu",
        "$mainUrl/category/biyografi-filmleri-izle/" to "Biyografi",
        "$mainUrl/category/dram-filmleri-izle/" to "Dram",
        "$mainUrl/category/fantastik-filmleri-izle/" to "Fantastik",
        "$mainUrl/category/gerilim-filmleri-izle/" to "Gerilim",
        "$mainUrl/category/gizem-filmleri-izle/" to "Gizem",
        "$mainUrl/category/hint-filmleri-izle/" to "Hint Filmleri",
        "$mainUrl/category/karisikfilm-izle/" to "Karışık",
        "$mainUrl/category/komedi-filmleri-izle/" to "Komedi",
        "$mainUrl/category/korku-filmleri-izle/" to "Korku",
        "$mainUrl/category/macera-filmleri-izle/" to "Macera",
        "$mainUrl/category/muzikal-filmleri-izle/" to "Müzikal",
        "$mainUrl/category/netflix-filmleri-izle/" to "Netflix",
        "$mainUrl/category/romantik-filmler-izle/" to "Romantik",
        "$mainUrl/category/savas-filmleri-izle/" to "Savaş",
        "$mainUrl/category/spor-filmleri-izle/" to "Spor",
        "$mainUrl/category/suc-filmleri-izle/" to "Suç",
        "$mainUrl/category/tarih-filmleri-izle/" to "Tarih",
        "$mainUrl/category/unutulmaz-filmler-izle/" to "Unutulmaz",
        "$mainUrl/category/western-filmleri-izle/" to "Western",
        "$mainUrl/category/yerli-film-izle/" to "Yerli Film",
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val url = if (page <= 1) request.data else "${request.data.trimEnd('/')}/page/$page/"
        val doc = app.get(url, headers = hdrs).document
        val series = request.data.contains("dizileri")
        val items = doc.select("div.movie_box").mapNotNull { it.toCard(series) }.distinctBy { it.url }
        return newHomePageResponse(request.name, items, hasNext = items.isNotEmpty())
    }

    private fun Element.toCard(series: Boolean): SearchResponse? {
        val a = selectFirst("a.image") ?: return null
        val href = fixUrlNull(a.attr("href")) ?: return null
        val title = selectFirst("span.title h2")?.text()?.trim()?.ifBlank { null }
            ?: a.attr("title").removeSuffix(" izle").trim()
        if (title.isBlank()) return null
        val im = a.selectFirst("img")
        val poster = fixUrlNull(im?.attr("data-src")?.ifBlank { null } ?: im?.attr("src"))
        return if (series) newTvSeriesSearchResponse(title, href, TvType.TvSeries) { this.posterUrl = poster }
        else newMovieSearchResponse(title, href, TvType.Movie) { this.posterUrl = poster }
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val q = URLEncoder.encode(query, "UTF-8")
        val doc = app.get("$mainUrl/arama/?s=$q", headers = hdrs).document
        return doc.select("div.movie_box").mapNotNull { it.toCard(false) }.distinctBy { it.url }
    }

    // ---------------- DETAY ----------------
    override suspend fun load(url: String): LoadResponse? {
        val doc = app.get(url, headers = hdrs).document
        val siteTitle = doc.selectFirst("h1.watch-film-name")?.text()?.trim() ?: return null
        val sitePoster = doc.selectFirst("meta[property=og:image]")?.attr("content")
        val sitePlot = doc.selectFirst("div.desc[itemprop=description]")?.text()?.trim()
        val year = doc.selectFirst("a[href*=/yapim/]")?.text()?.trim()?.toIntOrNull()
        val genreEls = doc.select(".watch-meta-genres a")
        val genres = genreEls.map { it.text().trim() }
        val isSeries = genreEls.any { it.attr("href").contains("dizileri") }
        val duration = doc.select("dl.s5-watch-meta > div")
            .firstOrNull { it.selectFirst("dt")?.text()?.contains("Süre") == true }
            ?.selectFirst("dd")?.text()?.filter { it.isDigit() }?.toIntOrNull()
        val imdb = doc.selectFirst("span.watch-imdb b")?.text()?.replace(",", ".")?.toDoubleOrNull()
        val siteTrailer = doc.selectFirst("meta[property=og:video]")?.attr("content")
        val siteCast = doc.select(".watch-cast-names span[title]").map {
            ActorData(Actor(it.attr("title"), it.selectFirst("img[data-src]")?.attr("data-src")))
        }
        val clean = cleanTitle(siteTitle)

        if (isSeries) {
            loadSeries(url, doc, siteTitle, clean, sitePoster, sitePlot, year, genres, imdb, siteCast)
                ?.let { return it }
        }

        // ---- FİLM (TMDB ile zenginleştirme) ----
        val id = tmdbSearch("movie", clean, year)
        val tm = id?.let {
            app.get("$tmdbApi/movie/$it?api_key=$tmdbKey&language=tr-TR&append_to_response=credits,videos")
                .parsedSafe<TmdbMovie>()
        }
        val tmdbCast = tm?.credits?.cast.toActors()
        val tmdbTrailer = tm?.videos?.results?.firstOrNull { it.site == "YouTube" && it.type == "Trailer" }
            ?.key?.let { "https://www.youtube.com/watch?v=$it" }

        return newMovieLoadResponse(siteTitle, url, TvType.Movie, url) {
            this.posterUrl = tm?.poster_path?.let { "$tmdbImg/w500$it" } ?: sitePoster
            this.backgroundPosterUrl = tm?.backdrop_path?.let { "$tmdbImg/w1280$it" }
            this.plot = tm?.overview?.ifBlank { null } ?: sitePlot
            this.year = year ?: tm?.release_date?.take(4)?.toIntOrNull()
            this.duration = tm?.runtime?.takeIf { it > 0 } ?: duration
            this.tags = tm?.genres?.mapNotNull { it.name }?.ifEmpty { null } ?: genres
            (tm?.vote_average?.takeIf { it > 0 } ?: imdb)?.let { this.score = Score.from10(it) }
            this.actors = tmdbCast.ifEmpty { siteCast }
            (tmdbTrailer ?: siteTrailer)?.let { addTrailer(it) }
        }
    }

    // ---- DİZİ: bilgiler TMDB'den, sadece sitede bulunan bölümler ----
    private suspend fun loadSeries(
        url: String, doc: Document, siteTitle: String, clean: String, sitePoster: String?,
        sitePlot: String?, year: Int?, genres: List<String>, imdb: Double?, siteCast: List<ActorData>
    ): LoadResponse? {
        val siteEps = siteEpisodeLinks(doc)
        if (siteEps.isEmpty()) return null
        val id = tmdbSearch("tv", clean, year) ?: return null
        val tv = app.get("$tmdbApi/tv/$id?api_key=$tmdbKey&language=tr-TR&append_to_response=credits,videos")
            .parsedSafe<TmdbTv>() ?: return null

        val episodes = mutableListOf<Episode>()
        for (s in tv.seasons.orEmpty()) {
            val sn = s.season_number ?: continue
            if (sn <= 0) continue
            val season = app.get("$tmdbApi/tv/$id/season/$sn?api_key=$tmdbKey&language=tr-TR")
                .parsedSafe<TmdbSeason>() ?: continue
            for (e in season.episodes.orEmpty()) {
                val en = e.episode_number ?: continue
                val link = siteEps[sn to en] ?: continue // sitede yoksa gösterme
                episodes.add(newEpisode(link) {
                    this.name = e.name
                    this.season = sn
                    this.episode = en
                    this.posterUrl = e.still_path?.let { "$tmdbImg/w500$it" }
                    this.description = e.overview?.ifBlank { null }
                })
            }
        }
        if (episodes.isEmpty()) return null

        val tmdbCast = tv.credits?.cast.toActors()
        val trailer = tv.videos?.results?.firstOrNull { it.site == "YouTube" && it.type == "Trailer" }
            ?.key?.let { "https://www.youtube.com/watch?v=$it" }

        return newTvSeriesLoadResponse(tv.name ?: siteTitle, url, TvType.TvSeries, episodes) {
            this.posterUrl = tv.poster_path?.let { "$tmdbImg/w500$it" } ?: sitePoster
            this.backgroundPosterUrl = tv.backdrop_path?.let { "$tmdbImg/w1280$it" }
            this.plot = tv.overview?.ifBlank { null } ?: sitePlot
            this.year = tv.first_air_date?.take(4)?.toIntOrNull() ?: year
            this.tags = tv.genres?.mapNotNull { it.name }?.ifEmpty { null } ?: genres
            (tv.vote_average?.takeIf { it > 0 } ?: imdb)?.let { this.score = Score.from10(it) }
            this.actors = tmdbCast.ifEmpty { siteCast }
            trailer?.let { addTrailer(it) }
        }
    }

    private fun siteEpisodeLinks(doc: Document): Map<Pair<Int, Int>, String> {
        val map = LinkedHashMap<Pair<Int, Int>, String>()
        val r1 = Regex("""(\d+)[-.\s]*sezon[-/.\s]*(\d+)[-.\s]*b[oö]l[uü]m""", RegexOption.IGNORE_CASE)
        val r2 = Regex("""sezon[-.\s]*(\d+)[-/.\s]*b[oö]l[uü]m[-.\s]*(\d+)""", RegexOption.IGNORE_CASE)
        doc.select("a[href]").forEach { a ->
            val href = fixUrl(a.attr("href"))
            if (!href.startsWith(mainUrl)) return@forEach
            val key = "$href ${a.text()}"
            val m = r1.find(key) ?: r2.find(key) ?: return@forEach
            map.putIfAbsent(m.groupValues[1].toInt() to m.groupValues[2].toInt(), href)
        }
        return map
    }

    private fun cleanTitle(t: String) = t
        .replace(Regex("""\(\d{4}\)"""), "")
        .replace(Regex("""(?i)\s*\d+\.?\s*sezon.*"""), "")
        .replace(Regex("""(?i)\s+izle$"""), "")
        .trim()

    private fun List<TmdbCast>?.toActors(): List<ActorData> =
        this.orEmpty().filter { !it.name.isNullOrBlank() }.take(20).map {
            ActorData(
                Actor(it.name!!, it.profile_path?.let { p -> "$tmdbImg/w185$p" }),
                roleString = it.character
            )
        }

    private suspend fun tmdbSearch(type: String, q: String, year: Int?): Int? {
        val yp = when {
            year == null -> ""
            type == "movie" -> "&year=$year"
            else -> "&first_air_date_year=$year"
        }
        val enc = URLEncoder.encode(q, "UTF-8")
        val list = app.get("$tmdbApi/search/$type?api_key=$tmdbKey&language=tr-TR&query=$enc$yp")
            .parsedSafe<TmdbSearch>()?.results.orEmpty()
        if (list.isEmpty() && year != null) return tmdbSearch(type, q, null)
        return list.firstOrNull()?.id
    }

    // ---------------- LİNKLER ----------------
    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val html = app.get(data, headers = hdrs).text
        val labels = Jsoup.parse(html).select("li.pgrup[data-fid]").associate {
            it.attr("data-fid") to it.text().replace(Regex("\\s+"), " ").trim()
        }
        val seenHash = HashSet<String>()
        var found = false

        Regex("""pdata\['prt_([^']+)'\]\s*=\s*'([^']+)'""").findAll(html).forEach { m ->
            val key = m.groupValues[1]
            val iframe = decodePart(m.groupValues[2]) ?: return@forEach
            val src = Regex("""src=["']([^"']+)["']""").find(iframe)?.groupValues?.get(1) ?: return@forEach
            if (src.contains("youtube", true)) return@forEach // fragman
            if (!src.contains("filmizle.in", true)) return@forEach
            val label = labels[key] ?: key
            val hash = src.substringBefore("?").trimEnd('/').substringAfterLast("/")

            // Altyazılar (player JS'i packer ile sıkıştırılmış)
            if (seenHash.add(hash)) {
                try {
                    val page = app.get(src, referer = "$mainUrl/").text
                    val js = getAndUnpack(page)
                    Regex("""\{"kind":"captions","file":"([^"]+)","label":"([^"]+)"""")
                        .findAll(js).forEach { s ->
                            subtitleCallback.invoke(
                                newSubtitleFile(s.groupValues[2], s.groupValues[1].replace("\\/", "/"))
                            )
                        }
                } catch (_: Exception) {
                }
            }

            try {
                val resp = app.post(
                    "$playerHost/player/index.php?data=$hash&do=getVideo",
                    data = mapOf("hash" to hash, "r" to "$mainUrl/"),
                    referer = src,
                    headers = mapOf("X-Requested-With" to "XMLHttpRequest", "Origin" to playerHost)
                ).text
                val m3u8 = tryParseJson<FilmizleResp>(resp)?.securedLink?.replace("\\/", "/")
                if (!m3u8.isNullOrBlank()) {
                    callback.invoke(
                        newExtractorLink(name, "$name $label", m3u8, ExtractorLinkType.M3U8) {
                            this.referer = "$playerHost/"
                            this.quality = Qualities.Unknown.value
                            this.headers = mapOf("Referer" to "$playerHost/", "User-Agent" to ua)
                        }
                    )
                    found = true
                }
            } catch (_: Exception) {
            }
        }
        return found
    }

    // sitedeki pdata: "<iframe " öneki (PGlmcmFtZSB) JS'te rvali() ile eklenir
    private fun decodePart(v: String): String? {
        val full = if (v.startsWith("PGltZyB3aWR0aD0iMTAwJSIgaGVpZ2")) v else "PGlmcmFtZSB$v"
        val padded = full.padEnd((full.length + 3) / 4 * 4, '=')
        return try {
            String(Base64.decode(padded, Base64.DEFAULT))
        } catch (_: Exception) {
            null
        }
    }

    // ---------------- TMDB / Player modelleri ----------------
    data class FilmizleResp(@JsonProperty("securedLink") val securedLink: String? = null)

    data class TmdbSearch(@JsonProperty("results") val results: List<TmdbItem>? = null)
    data class TmdbItem(@JsonProperty("id") val id: Int? = null)
    data class TmdbGenre(@JsonProperty("name") val name: String? = null)
    data class TmdbCast(
        @JsonProperty("name") val name: String? = null,
        @JsonProperty("character") val character: String? = null,
        @JsonProperty("profile_path") val profile_path: String? = null
    )
    data class TmdbCredits(@JsonProperty("cast") val cast: List<TmdbCast>? = null)
    data class TmdbVideo(
        @JsonProperty("key") val key: String? = null,
        @JsonProperty("site") val site: String? = null,
        @JsonProperty("type") val type: String? = null
    )
    data class TmdbVideos(@JsonProperty("results") val results: List<TmdbVideo>? = null)
    data class TmdbMovie(
        @JsonProperty("overview") val overview: String? = null,
        @JsonProperty("poster_path") val poster_path: String? = null,
        @JsonProperty("backdrop_path") val backdrop_path: String? = null,
        @JsonProperty("release_date") val release_date: String? = null,
        @JsonProperty("runtime") val runtime: Int? = null,
        @JsonProperty("vote_average") val vote_average: Double? = null,
        @JsonProperty("genres") val genres: List<TmdbGenre>? = null,
        @JsonProperty("credits") val credits: TmdbCredits? = null,
        @JsonProperty("videos") val videos: TmdbVideos? = null
    )
    data class TmdbSeasonInfo(@JsonProperty("season_number") val season_number: Int? = null)
    data class TmdbTv(
        @JsonProperty("name") val name: String? = null,
        @JsonProperty("overview") val overview: String? = null,
        @JsonProperty("poster_path") val poster_path: String? = null,
        @JsonProperty("backdrop_path") val backdrop_path: String? = null,
        @JsonProperty("first_air_date") val first_air_date: String? = null,
        @JsonProperty("vote_average") val vote_average: Double? = null,
        @JsonProperty("genres") val genres: List<TmdbGenre>? = null,
        @JsonProperty("seasons") val seasons: List<TmdbSeasonInfo>? = null,
        @JsonProperty("credits") val credits: TmdbCredits? = null,
        @JsonProperty("videos") val videos: TmdbVideos? = null
    )
    data class TmdbEpisode(
        @JsonProperty("episode_number") val episode_number: Int? = null,
        @JsonProperty("name") val name: String? = null,
        @JsonProperty("overview") val overview: String? = null,
        @JsonProperty("still_path") val still_path: String? = null
    )
    data class TmdbSeason(@JsonProperty("episodes") val episodes: List<TmdbEpisode>? = null)
}
