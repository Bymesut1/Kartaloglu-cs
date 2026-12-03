package com.bymesut1

import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.LoadResponse.Companion.addActors
import com.lagradost.cloudstream3.LoadResponse.Companion.addTrailer
import com.lagradost.cloudstream3.utils.*
import com.lagradost.cloudstream3.utils.AppUtils.tryParseJson
import org.jsoup.nodes.Element
import java.net.URLEncoder

class SinemaCC : MainAPI() {
    override var mainUrl = "https://sinemacc.com"
    override var name = "SinemaCC"
    override var lang = "tr"
    override val hasMainPage = true
    override val hasQuickSearch = false
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    private val tmdbKey = "000316508321ce461cf81e7c6815eec7"
    private val tmdbApi = "https://api.themoviedb.org/3"
    private val tmdbImg = "https://image.tmdb.org/t/p"

    // ---------------------------------------------------------------- KATEGORİLER
    override val mainPage = mainPageOf(
        "/" to "Son Eklenen Filmler",
        "/populer-filmler/" to "Popüler Filmler",
        "/imdb-top-250/" to "IMDb Top 250",
        "/en-cok-yorumlanan-filmler/" to "En Çok Yorumlananlar",
        "/film-listesi/" to "Öneriler",
        "/yil/2026/" to "2026 Filmleri",

        // Dil
        "/dil/turkce-dublaj/" to "Türkçe Dublaj",
        "/dil/turkce-altyazi/" to "Türkçe Altyazı",
        "/dil/yerli-film/" to "Yerli Filmler",

        // Türler
        "/tur/aile-filmleri/" to "Aile",
        "/tur/aksiyon-filmleri/" to "Aksiyon",
        "/tur/animasyon-filmleri/" to "Animasyon",
        "/tur/belgesel/" to "Belgesel",
        "/tur/bilim-kurgu-filmleri/" to "Bilim Kurgu",
        "/tur/biyografi/" to "Biyografi",
        "/tur/dram-filmleri/" to "Dram",
        "/tur/fantastik-filmler/" to "Fantastik",
        "/tur/gerilim-filmleri/" to "Gerilim",
        "/tur/gizem-filmleri/" to "Gizem",
        "/tur/komedi-filmleri/" to "Komedi",
        "/tur/korku-filmleri/" to "Korku",
        "/tur/macera-filmleri/" to "Macera",
        "/tur/muzikal-filmler/" to "Müzikal",
        "/tur/romantik-filmler/" to "Romantik",
        "/tur/savas-filmleri/" to "Savaş",
        "/tur/spor-filmleri/" to "Spor",
        "/tur/suc-filmleri/" to "Suç",
        "/tur/tarihi-filmler/" to "Tarih",
        "/tur/western-filmleri/" to "Western",
        // "/tur/yetiskin-filmler/" to "Yetişkin +18",

        // Yapımcı / platform
        "/kanal/netflix/" to "Netflix",
        "/kanal/amazon/" to "Amazon",
        "/kanal/disney/" to "Disney",
        "/kanal/hbo/" to "HBO",
        "/kanal/universal-pictures/" to "Universal Pictures",
        "/kanal/warner-bros/" to "Warner Bros",

        // Ülke
        "/ulke/abd/" to "ABD",
        "/ulke/japonya/" to "Japonya",
        "/ulke/guney-kore/" to "Güney Kore",
        "/ulke/hindistan/" to "Hindistan",
        "/ulke/cin/" to "Çin",
        "/ulke/iran/" to "İran",
        "/ulke/ingiltere/" to "İngiltere",
        "/ulke/fransa/" to "Fransa",
        "/ulke/italya/" to "İtalya",
        "/ulke/rusya/" to "Rusya",

        // Diziler (TMDB)
        "tmdb:trending/tv/week" to "Diziler • Haftanın Trendleri",
        "tmdb:tv/popular" to "Diziler • Popüler",
        "tmdb:tv/top_rated" to "Diziler • En Yüksek Puanlı",
        "tmdb:tv/on_the_air" to "Diziler • Yayında"
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val items: List<SearchResponse> = if (request.data.startsWith("tmdb:")) {
            tmdbTvList(request.data.removePrefix("tmdb:"), page)
        } else {
            val url = if (page <= 1) "$mainUrl${request.data}"
            else "$mainUrl${request.data.trimEnd('/')}/page/$page/"
            app.get(url, referer = "$mainUrl/").document
                .select("div.film_kutusu")
                .mapNotNull { it.toSearchResult() }
        }
        return newHomePageResponse(request.name, items, hasNext = items.isNotEmpty())
    }

    // ---------------------------------------------------------------- KART / ARAMA
    private fun Element.toSearchResult(): SearchResponse? {
        val a = selectFirst("a[href*=/film/]") ?: return null
        val href = fixUrl(a.attr("href"))
        val title = selectFirst("span.title span.text")?.text()?.trim()
            ?: a.attr("title").removeSuffix(" İzle").trim()
        if (title.isBlank()) return null
        val img = selectFirst("img")
        val poster = img?.attr("data-src")?.takeIf { it.startsWith("http") }
            ?: img?.attr("src")?.takeIf { it.startsWith("http") }
        return newMovieSearchResponse(title, href, TvType.Movie) {
            this.posterUrl = poster
        }
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val q = URLEncoder.encode(query, "UTF-8")
        val site = app.get("$mainUrl/arama/?s=$q", referer = "$mainUrl/").document
            .select("div.film_kutusu").mapNotNull { it.toSearchResult() }
        val tv = runCatching {
            app.get("$tmdbApi/search/tv?api_key=$tmdbKey&language=tr-TR&query=$q")
                .parsedSafe<TmdbTvList>()?.results.orEmpty().mapNotNull { it.toSearch() }
        }.getOrDefault(emptyList())
        return site + tv
    }

    // ---------------------------------------------------------------- TMDB DİZİ LİSTESİ
    private suspend fun tmdbTvList(path: String, page: Int): List<SearchResponse> {
        return app.get("$tmdbApi/$path?api_key=$tmdbKey&language=tr-TR&page=$page")
            .parsedSafe<TmdbTvList>()?.results.orEmpty().mapNotNull { it.toSearch() }
    }

    private fun TmdbTvItem.toSearch(): SearchResponse? {
        val n = name ?: return null
        val tvId = id ?: return null
        val poster = posterPath?.let { "$tmdbImg/w500$it" }
        return newTvSeriesSearchResponse(n, "tmdbtv:$tvId", TvType.TvSeries) {
            this.posterUrl = poster
        }
    }

    // ---------------------------------------------------------------- LOAD
    override suspend fun load(url: String): LoadResponse? {
        if (url.startsWith("tmdbtv:")) {
            return loadSeries(url.removePrefix("tmdbtv:").toIntOrNull() ?: return null)
        }

        val doc = app.get(url, referer = "$mainUrl/").document
        val title = doc.selectFirst("h1.baslik")?.text()?.trim()?.removeSuffix(" İzle")?.trim()
            ?: return null
        val poster = doc.selectFirst("meta[property=og:image]")?.attr("content")
        val sitePlot = doc.selectFirst("#yazi_icerik")?.text()?.trim()
        val yearV = doc.selectFirst("a[href*=/yil/]")?.text()?.trim()?.toIntOrNull()
        val genres = doc.select("a[href*=/tur/]")
            .filter { it.closest(".film_kutusu") == null }
            .map { it.text().trim() }.filter { it.isNotBlank() }.distinct()
        val durationV = Regex("""(\d+)\s*Dk""").find(doc.select("ul.detay li").text())
            ?.groupValues?.get(1)?.toIntOrNull()
        val ratingV = doc.selectFirst("#sitepuan")?.text()?.trim()?.toDoubleOrNull()
        val siteTrailerId = doc.selectFirst("#fragman_id")?.attr("rel")?.takeIf { it.isNotBlank() }

        // TMDB eşleştirme (sayfadaki tmdb_link / imdb_link)
        val tmdbHref = doc.selectFirst("a.tmdb_link")?.attr("href").orEmpty()
        var tmdbId = Regex("""/movie/(\d+)""").find(tmdbHref)?.groupValues?.get(1)
        val imdbId = Regex("""tt\d+""").find(doc.selectFirst("a.imdb_link")?.attr("href").orEmpty())?.value
        if (tmdbId == null && imdbId != null) {
            tmdbId = runCatching {
                app.get("$tmdbApi/find/$imdbId?api_key=$tmdbKey&external_source=imdb_id")
                    .parsedSafe<TmdbFind>()?.movieResults?.firstOrNull()?.id?.toString()
            }.getOrNull()
        }
        val tmdb = tmdbId?.let {
            runCatching {
                app.get("$tmdbApi/movie/$it?api_key=$tmdbKey&language=tr-TR&append_to_response=credits,videos")
                    .parsedSafe<TmdbMovie>()
            }.getOrNull()
        }

        // Oyuncular: TMDB (isim + foto + rol), yoksa site
        val actors: List<ActorData> = tmdb?.credits?.cast.orEmpty().take(30).mapNotNull { c ->
            val n = c.name ?: return@mapNotNull null
            ActorData(Actor(n, c.profilePath?.let { "$tmdbImg/w185$it" }), roleString = c.character)
        }.ifEmpty {
            doc.select("div.oyuncu_kutusu:not(.genis)").mapNotNull { box ->
                val img = box.selectFirst("img") ?: return@mapNotNull null
                val n = img.attr("alt").removeSuffix(" Fotoğrafı").trim()
                if (n.isBlank()) return@mapNotNull null
                ActorData(Actor(n, img.attr("src").takeIf { it.startsWith("http") }))
            }
        }

        val trailerUrl = (siteTrailerId
            ?: tmdb?.videos?.results.orEmpty()
                .firstOrNull { it.site == "YouTube" && it.type == "Trailer" }?.key)
            ?.let { "https://www.youtube.com/watch?v=$it" }

        return newMovieLoadResponse(title, url, TvType.Movie, url) {
            this.posterUrl = poster ?: tmdb?.posterPath?.let { "$tmdbImg/w500$it" }
            this.backgroundPosterUrl = tmdb?.backdropPath?.let { "$tmdbImg/w1280$it" }
            this.year = yearV
            this.plot = if (!sitePlot.isNullOrBlank()) sitePlot else tmdb?.overview
            this.tags = genres
            this.duration = durationV
            this.score = Score.from10(ratingV)
            addActors(actors)
            trailerUrl?.let { addTrailer(it) }
        }
    }

    // ---------------------------------------------------------------- TMDB DİZİ DETAYI + BÖLÜMLER
    private suspend fun loadSeries(id: Int): LoadResponse? {
        val tv = app.get("$tmdbApi/tv/$id?api_key=$tmdbKey&language=tr-TR&append_to_response=credits,videos")
            .parsedSafe<TmdbTv>() ?: return null
        val title = tv.name ?: return null

        val episodes: List<Episode> = tv.seasons.orEmpty()
            .filter { (it.seasonNumber ?: 0) > 0 }
            .amap { s ->
                val sn = s.seasonNumber ?: return@amap emptyList<Episode>()
                val season = app.get("$tmdbApi/tv/$id/season/$sn?api_key=$tmdbKey&language=tr-TR")
                    .parsedSafe<TmdbSeason>()
                season?.episodes.orEmpty().mapNotNull { e ->
                    val en = e.episodeNumber ?: return@mapNotNull null
                    val epName = e.name
                    val epDesc = e.overview
                    val epStill = e.stillPath?.let { "$tmdbImg/w300$it" }
                    val epRuntime = e.runtime
                    val epDate = e.airDate
                    newEpisode("tmdbep:$id:$sn:$en") {
                        this.name = epName
                        this.season = sn
                        this.episode = en
                        this.posterUrl = epStill
                        this.description = epDesc
                        this.runTime = epRuntime
                        addDate(epDate)
                    }
                }
            }.flatten()

        val actors = tv.credits?.cast.orEmpty().take(30).mapNotNull { c ->
            val n = c.name ?: return@mapNotNull null
            ActorData(Actor(n, c.profilePath?.let { "$tmdbImg/w185$it" }), roleString = c.character)
        }
        val trailerUrl = tv.videos?.results.orEmpty()
            .firstOrNull { it.site == "YouTube" && it.type == "Trailer" }?.key
            ?.let { "https://www.youtube.com/watch?v=$it" }
        val poster = tv.posterPath?.let { "$tmdbImg/w500$it" }
        val backdrop = tv.backdropPath?.let { "$tmdbImg/w1280$it" }
        val plotV = tv.overview
        val yearV = tv.firstAirDate?.take(4)?.toIntOrNull()
        val tagsV = tv.genres.orEmpty().mapNotNull { it.name }
        val ratingV = tv.voteAverage

        return newTvSeriesLoadResponse(title, "tmdbtv:$id", TvType.TvSeries, episodes) {
            this.posterUrl = poster
            this.backgroundPosterUrl = backdrop
            this.plot = plotV
            this.year = yearV
            this.tags = tagsV
            this.score = Score.from10(ratingV)
            addActors(actors)
            trailerUrl?.let { addTrailer(it) }
        }
    }

    // ---------------------------------------------------------------- LINKLER
    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        // sinemacc.com'da dizi kaynağı yok; TMDB bölümleri için burada link üretilmiyor.
        if (data.startsWith("tmdbep:")) return false

        val doc = app.get(data, referer = "$mainUrl/").document
        var found = false
        for (fr in doc.select("iframe[data-vsrc]")) {
            val playerUrl = runCatching { base64Decode(fr.attr("data-vsrc")) }.getOrNull() ?: continue
            if (extractFirePlayer(playerUrl, subtitleCallback, callback)) found = true
        }
        return found
    }

    private suspend fun extractFirePlayer(
        playerUrl: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val origin = "https://" + playerUrl.substringAfter("://").substringBefore("/")
        val html = app.get(playerUrl, referer = "$mainUrl/").text
        val js = runCatching { getAndUnpack(html) }.getOrNull().orEmpty()

        // Hash büyük/küçük harf duyarlı: embed URL'sinde küçültülmüş geliyor, doğrusu packed JS'te
        val hash = Regex("""FirePlayer\(\s*"([^"]+)"""").find(js)?.groupValues?.get(1)
            ?: playerUrl.substringAfterLast("/")

        // Altyazılar
        Regex(""""file"\s*:\s*"([^"]+)"\s*,\s*"label"\s*:\s*"([^"]+)"""").findAll(js).forEach { m ->
            val subUrl = m.groupValues[1].replace(Regex("""\\+/"""), "/")
            val label = when (m.groupValues[2]) {
                "Turkish" -> "Türkçe"
                else -> m.groupValues[2]
            }
            subtitleCallback.invoke(SubtitleFile(label, subUrl))
        }

        val resp = app.post(
            "$origin/player/index.php?data=$hash&do=getVideo",
            data = mapOf("hash" to hash, "r" to "$mainUrl/"),
            referer = playerUrl,
            headers = mapOf("X-Requested-With" to "XMLHttpRequest")
        ).text
        val json = tryParseJson<FirePlayerResp>(resp) ?: return false
        val m3u8 = json.securedLink ?: json.videoSource ?: return false

        // Ses ayrı grupta geldiği için master'ı olduğu gibi veriyoruz
        callback.invoke(
            newExtractorLink(name, name, m3u8, ExtractorLinkType.M3U8) {
                this.referer = "$origin/"
                this.quality = Qualities.Unknown.value
            }
        )
        return true
    }

    // ---------------------------------------------------------------- VERİ SINIFLARI
    data class FirePlayerResp(
        @JsonProperty("securedLink") val securedLink: String? = null,
        @JsonProperty("videoSource") val videoSource: String? = null
    )

    data class TmdbFind(@JsonProperty("movie_results") val movieResults: List<TmdbIdItem>? = null)
    data class TmdbIdItem(@JsonProperty("id") val id: Int? = null)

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

    data class TmdbMovie(
        @JsonProperty("overview") val overview: String? = null,
        @JsonProperty("poster_path") val posterPath: String? = null,
        @JsonProperty("backdrop_path") val backdropPath: String? = null,
        @JsonProperty("credits") val credits: TmdbCredits? = null,
        @JsonProperty("videos") val videos: TmdbVideos? = null
    )

    data class TmdbTvItem(
        @JsonProperty("id") val id: Int? = null,
        @JsonProperty("name") val name: String? = null,
        @JsonProperty("poster_path") val posterPath: String? = null
    )
    data class TmdbTvList(@JsonProperty("results") val results: List<TmdbTvItem>? = null)

    data class TmdbGenre(@JsonProperty("name") val name: String? = null)
    data class TmdbSeasonInfo(@JsonProperty("season_number") val seasonNumber: Int? = null)
    data class TmdbTv(
        @JsonProperty("name") val name: String? = null,
        @JsonProperty("overview") val overview: String? = null,
        @JsonProperty("poster_path") val posterPath: String? = null,
        @JsonProperty("backdrop_path") val backdropPath: String? = null,
        @JsonProperty("first_air_date") val firstAirDate: String? = null,
        @JsonProperty("vote_average") val voteAverage: Double? = null,
        @JsonProperty("genres") val genres: List<TmdbGenre>? = null,
        @JsonProperty("seasons") val seasons: List<TmdbSeasonInfo>? = null,
        @JsonProperty("credits") val credits: TmdbCredits? = null,
        @JsonProperty("videos") val videos: TmdbVideos? = null
    )

    data class TmdbEpisode(
        @JsonProperty("name") val name: String? = null,
        @JsonProperty("overview") val overview: String? = null,
        @JsonProperty("episode_number") val episodeNumber: Int? = null,
        @JsonProperty("season_number") val seasonNumber: Int? = null,
        @JsonProperty("still_path") val stillPath: String? = null,
        @JsonProperty("air_date") val airDate: String? = null,
        @JsonProperty("runtime") val runtime: Int? = null
    )
    data class TmdbSeason(@JsonProperty("episodes") val episodes: List<TmdbEpisode>? = null)
}
