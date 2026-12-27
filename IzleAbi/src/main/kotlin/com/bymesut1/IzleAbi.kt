package com.bymesut1

import com.bymesut1.common.DomainAyar
import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.LoadResponse.Companion.addImdbId
import com.lagradost.cloudstream3.LoadResponse.Companion.addTMDbId
import com.lagradost.cloudstream3.LoadResponse.Companion.addTrailer
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

class IzleAbi : MainAPI() {
    override var mainUrl = DomainAyar.url("IzleAbi", "https://izleabi52.com")
    override var name = "IzleAbi"
    override var lang = "tr"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    private val tmdbKey = "000316508321ce461cf81e7c6815eec7"
    private val tmdbApi = "https://api.themoviedb.org/3"
    private val tmdbImg = "https://image.tmdb.org/t/p"

    private val genres = listOf(
        "aksiyon" to "Aksiyon", "dram" to "Dram", "komedi" to "Komedi",
        "gerilim" to "Gerilim", "korku" to "Korku", "bilim-kurgu" to "Bilim Kurgu",
        "fantastik" to "Fantastik", "romantik" to "Romantik", "macera" to "Macera",
        "animasyon" to "Animasyon", "belgesel" to "Belgesel", "suc" to "Suç",
        "gizem" to "Gizem", "savas" to "Savaş", "tarih" to "Tarih", "aile" to "Aile",
        "anime" to "Anime", "yerli" to "Yerli Yapım", "muzik" to "Müzik",
        "vahsi-bati" to "Vahşi Batı"
    )

    private val platforms = listOf(
        "netflix" to "Netflix", "amazon-prime-video" to "Amazon Prime Video",
        "disney-plus" to "Disney Plus", "hbo-max" to "HBO Max",
        "apple-tv-store" to "Apple TV", "exxen" to "Exxen", "gain" to "GAİN",
        "tabii" to "tabii", "tv" to "TV+", "tod-tv" to "TOD TV",
        "puhutv" to "puhutv", "mubi" to "MUBI", "crunchyroll" to "Crunchyroll"
    )

    override val mainPage = mainPageOf(
        *(listOf("/filmler" to "Filmler", "/diziler" to "Diziler") +
            genres.map { "/tur/${it.first}?tur=${it.first}" to it.second } +
            platforms.map { "/platform/${it.first}?platform=${it.first}" to it.second })
            .toTypedArray()
    )

    // ---------------- Listeleme ve arama ----------------

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val separator = if (request.data.contains("?")) "&" else "?"
        val path = if (page > 1) "${request.data}${separator}sayfa=$page" else request.data
        val document = app.get("$mainUrl$path").document
        val items = document.select(".iz-title-card").mapNotNull { it.toSearchResult() }
        val hasNext = document.selectFirst("a[href$=sayfa=${page + 1}]") != null
        return newHomePageResponse(request.name, items, hasNext)
    }

    private fun Element.toSearchResult(): SearchResponse? {
        val link = selectFirst("h5.iq-title a") ?: return null
        val href = fixUrl(link.attr("href"))
        val title = link.text().removeSuffix(" izle").trim()
        val poster = fixUrlNull(selectFirst("img")?.attr("src"))
        val year = select("small").firstNotNullOfOrNull { small ->
            small.text().trim().takeIf { it.matches(Regex("(19|20)\\d{2}")) }?.toIntOrNull()
        }
        return if (href.contains("/dizi/")) {
            newTvSeriesSearchResponse(title, href, TvType.TvSeries) {
                this.posterUrl = poster
                this.year = year
            }
        } else {
            newMovieSearchResponse(title, href, TvType.Movie) {
                this.posterUrl = poster
                this.year = year
            }
        }
    }

    override suspend fun search(query: String): List<SearchResponse> {
        return app.get("$mainUrl/ara", params = mapOf("q" to query)).document
            .select(".iz-title-card")
            .mapNotNull { it.toSearchResult() }
    }

    override suspend fun quickSearch(query: String): List<SearchResponse> = search(query)

    // ---------------- Detay ----------------

    // Alan adı değişse de eski kayıtlar güncel adrese yönlensin
    private fun currentUrl(url: String): String {
        return mainUrl.trimEnd('/') + url.replace(Regex("^https?://[^/]+"), "")
    }

    override suspend fun load(url: String): LoadResponse? {
        val pageUrl = currentUrl(url)
        val document = app.get(pageUrl).document
        val hero = document.selectFirst("section.izleabi-hero") ?: return null

        val title = hero.selectFirst("h1")?.text()?.removeSuffix(" izle")?.trim() ?: return null
        val poster = fixUrlNull(hero.selectFirst("img.shadow")?.attr("src"))
        val backdrop = fixUrlNull(hero.selectFirst("img.iz-hero-art")?.attr("src"))
        val plot = document.selectFirst("h2:contains(Konusu) + p")?.text()
        val tags = hero.select("a[href^=/tur/]").map { it.text() }
        val spans = hero.select("span").map { it.text().trim() }
        val year = spans.firstOrNull { it.matches(Regex("(19|20)\\d{2}")) }?.toIntOrNull()
        val rating = spans.firstOrNull { it.startsWith("TMDB puanı") }
            ?.substringAfter("puanı")?.trim()
        val imdbId = hero.selectFirst("a[href*=imdb.com/title/]")?.attr("href")
            ?.let { Regex("tt\\d+").find(it)?.value }
        val trailer = document.selectFirst("a[href*=youtube.com/watch]")?.attr("href")
        val actors = siteActors(document)
        val recommendations = document.select(".iz-title-card").mapNotNull { it.toSearchResult() }

        if (!pageUrl.contains("/dizi/")) {
            val watchUrl = hero.selectFirst("a[href^=/izle/]")?.attr("href") ?: return null
            val duration = spans.firstOrNull { it.matches(Regex("(\\d+ sa)? ?(\\d+ dk)?")) && it.isNotBlank() }

            return newMovieLoadResponse(title, pageUrl, TvType.Movie, fixUrl(watchUrl)) {
                this.posterUrl = poster
                this.backgroundPosterUrl = backdrop
                this.plot = plot
                this.year = year
                this.tags = tags
                this.score = Score.from10(rating)
                this.duration = duration?.let { parseMinutes(it) }
                this.actors = actors
                this.recommendations = recommendations
                addImdbId(imdbId)
                addTrailer(trailer)
            }
        }

        val siteEpisodes = siteEpisodes(document)
        val tmdbId = findTmdbId(imdbId, title, year)
        val show = tmdbId?.let { tmdbShow(it) }

        // Yalnızca sitede bulunan sezonlar TMDB'den çekilir
        val tmdbEpisodes = if (tmdbId == null) emptyMap() else {
            siteEpisodes.map { it.season }.distinct()
                .amap { season -> season to tmdbSeason(tmdbId, season) }
                .toMap()
        }

        val episodes = siteEpisodes.map { site ->
            val tmdb = tmdbEpisodes[site.season]?.firstOrNull { it.number == site.episode }
            newEpisode(site.watchUrl) {
                this.season = site.season
                this.episode = site.episode
                this.name = tmdb?.name?.takeIf { it.isNotBlank() } ?: site.name
                this.description = tmdb?.overview?.takeIf { it.isNotBlank() } ?: site.overview
                this.posterUrl = tmdb?.still?.let { "$tmdbImg/w500$it" } ?: site.poster
                this.runTime = tmdb?.runtime
                this.score = tmdb?.vote?.takeIf { it > 0 }?.let { Score.from10(it) }
                addDate(tmdb?.airDate)
            }
        }

        val tmdbActors = show?.credits?.cast.orEmpty().take(30).mapNotNull { cast ->
            val actorName = cast.name ?: return@mapNotNull null
            ActorData(
                Actor(actorName, cast.profile?.let { "$tmdbImg/w185$it" }),
                roleString = cast.roles?.firstOrNull()?.character
            )
        }

        return newTvSeriesLoadResponse(
            show?.name?.takeIf { it.isNotBlank() } ?: title,
            pageUrl,
            TvType.TvSeries,
            episodes
        ) {
            this.posterUrl = show?.poster?.let { "$tmdbImg/w500$it" } ?: poster
            this.backgroundPosterUrl = show?.backdrop?.let { "$tmdbImg/w1280$it" } ?: backdrop
            this.plot = show?.overview?.takeIf { it.isNotBlank() } ?: plot
            this.year = show?.firstAirDate?.take(4)?.toIntOrNull() ?: year
            this.tags = show?.genres?.mapNotNull { it.name }?.takeIf { it.isNotEmpty() } ?: tags
            this.score = show?.vote?.takeIf { it > 0 }?.let { Score.from10(it) } ?: Score.from10(rating)
            this.actors = tmdbActors.ifEmpty { actors }
            this.recommendations = recommendations
            addImdbId(imdbId)
            addTMDbId(tmdbId?.toString())
            addTrailer(trailer)
        }
    }

    private fun parseMinutes(text: String): Int? {
        val hours = Regex("(\\d+) sa").find(text)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val minutes = Regex("(\\d+) dk").find(text)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        return (hours * 60 + minutes).takeIf { it > 0 }
    }

    private fun siteActors(document: Document): List<ActorData> {
        return document.select("h2:contains(Oyuncuları) + ul > li").mapNotNull { item ->
            val image = item.selectFirst("img")
            val actorName = image?.attr("alt")?.takeIf { it.isNotBlank() }
                ?: item.selectFirst("a div")?.text()
                ?: return@mapNotNull null
            val role = item.children().firstOrNull { it.tagName() == "div" }?.text()
            ActorData(Actor(actorName, fixUrlNull(image?.attr("src"))), roleString = role)
        }
    }

    private data class SiteEpisode(
        val season: Int,
        val episode: Int,
        val watchUrl: String,
        val name: String?,
        val overview: String?,
        val poster: String?
    )

    private fun parseEpisodes(document: Document): List<SiteEpisode> {
        return document.select("#bolumler .episode-row").mapNotNull { row ->
            val link = row.selectFirst("h6 a") ?: return@mapNotNull null
            val match = Regex("/(\\d+)-sezon-(\\d+)-bolum").find(link.attr("href"))
                ?: return@mapNotNull null
            val watchUrl = row.selectFirst("a[href^=/izle/]")?.attr("href")
                ?: return@mapNotNull null
            SiteEpisode(
                season = match.groupValues[1].toInt(),
                episode = match.groupValues[2].toInt(),
                watchUrl = fixUrl(watchUrl),
                name = row.selectFirst("h6 span")?.text()?.removePrefix("·")?.trim(),
                overview = row.selectFirst("p")?.text(),
                poster = fixUrlNull(row.selectFirst("img")?.attr("src"))
            )
        }
    }

    private suspend fun siteEpisodes(document: Document): List<SiteEpisode> {
        val episodes = parseEpisodes(document).toMutableList()
        val declared = document.selectFirst("#bolumler p")?.text()
            ?.let { Regex("(\\d+) bölüm").find(it)?.groupValues?.get(1)?.toIntOrNull() } ?: 0

        // Ana sayfada eksik bölüm varsa sezon sayfalarından tamamla
        if (episodes.size < declared) {
            document.select("#bolumler a.iq-view-all")
                .map { fixUrl(it.attr("href")) }
                .amap { parseEpisodes(app.get(it).document) }
                .forEach { episodes.addAll(it) }
        }

        return episodes.distinctBy { it.season to it.episode }
            .sortedWith(compareBy({ it.season }, { it.episode }))
    }

    // ---------------- TMDB ----------------

    private suspend fun findTmdbId(imdbId: String?, title: String, year: Int?): Int? {
        if (imdbId != null) {
            val found = app.get(
                "$tmdbApi/find/$imdbId",
                params = mapOf("api_key" to tmdbKey, "external_source" to "imdb_id")
            ).parsedSafe<TmdbFind>()?.tv?.firstOrNull()?.id
            if (found != null) return found
        }

        val params = mutableMapOf("api_key" to tmdbKey, "language" to "tr-TR", "query" to title)
        if (year != null) params["first_air_date_year"] = year.toString()

        // Yanlış diziyle eşleşmemek için yalnızca adı birebir tutan sonuç alınır
        return app.get("$tmdbApi/search/tv", params = params)
            .parsedSafe<TmdbSearch>()?.results
            ?.firstOrNull {
                it.name.equals(title, ignoreCase = true) ||
                    it.originalName.equals(title, ignoreCase = true)
            }?.id
    }

    private suspend fun tmdbShow(id: Int): TmdbShow? {
        return app.get(
            "$tmdbApi/tv/$id",
            params = mapOf(
                "api_key" to tmdbKey,
                "language" to "tr-TR",
                "append_to_response" to "aggregate_credits"
            )
        ).parsedSafe<TmdbShow>()
    }

    private suspend fun tmdbSeason(id: Int, season: Int): List<TmdbEpisode> {
        return app.get(
            "$tmdbApi/tv/$id/season/$season",
            params = mapOf("api_key" to tmdbKey, "language" to "tr-TR")
        ).parsedSafe<TmdbSeason>()?.episodes.orEmpty()
    }

    // ---------------- Oynatma ----------------

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val watchUrl = currentUrl(data)
        val assetId = watchUrl.substringAfter("/izle/").substringBefore("?").substringBefore("#")
        val cookies = app.get(watchUrl).cookies

        val playback = app.post(
            "$mainUrl/api/catalog/playback/$assetId",
            headers = mapOf("Origin" to mainUrl.trimEnd('/')),
            referer = watchUrl,
            cookies = cookies,
            requestBody = "".toRequestBody("application/json".toMediaType())
        ).parsedSafe<Playback>() ?: return false

        val source = playback.src?.takeIf { it.isNotBlank() } ?: return false

        playback.subtitles.orEmpty().forEach { subtitle ->
            val subtitleUrl = subtitle.src ?: return@forEach
            subtitleCallback(
                newSubtitleFile(subtitle.label ?: subtitle.language ?: "Altyazı", fixUrl(subtitleUrl))
            )
        }

        // Master liste verilir: ses seçenekleri (dublaj / orijinal) ve kaliteler korunur
        callback(
            newExtractorLink(name, name, source, ExtractorLinkType.M3U8) {
                this.referer = "${mainUrl.trimEnd('/')}/"
                this.quality = Qualities.Unknown.value
            }
        )
        return true
    }

    // ---------------- JSON modelleri ----------------

    data class Playback(
        @JsonProperty("src") val src: String? = null,
        @JsonProperty("subtitles") val subtitles: List<PlaybackSubtitle>? = null
    )

    data class PlaybackSubtitle(
        @JsonProperty("label") val label: String? = null,
        @JsonProperty("language") val language: String? = null,
        @JsonProperty("src") val src: String? = null
    )

    data class TmdbFind(@JsonProperty("tv_results") val tv: List<TmdbResult>? = null)

    data class TmdbSearch(@JsonProperty("results") val results: List<TmdbResult>? = null)

    data class TmdbResult(
        @JsonProperty("id") val id: Int? = null,
        @JsonProperty("name") val name: String? = null,
        @JsonProperty("original_name") val originalName: String? = null
    )

    data class TmdbShow(
        @JsonProperty("name") val name: String? = null,
        @JsonProperty("overview") val overview: String? = null,
        @JsonProperty("poster_path") val poster: String? = null,
        @JsonProperty("backdrop_path") val backdrop: String? = null,
        @JsonProperty("first_air_date") val firstAirDate: String? = null,
        @JsonProperty("vote_average") val vote: Double? = null,
        @JsonProperty("genres") val genres: List<TmdbGenre>? = null,
        @JsonProperty("aggregate_credits") val credits: TmdbCredits? = null
    )

    data class TmdbGenre(@JsonProperty("name") val name: String? = null)

    data class TmdbCredits(@JsonProperty("cast") val cast: List<TmdbCast>? = null)

    data class TmdbCast(
        @JsonProperty("name") val name: String? = null,
        @JsonProperty("profile_path") val profile: String? = null,
        @JsonProperty("roles") val roles: List<TmdbRole>? = null
    )

    data class TmdbRole(@JsonProperty("character") val character: String? = null)

    data class TmdbSeason(@JsonProperty("episodes") val episodes: List<TmdbEpisode>? = null)

    data class TmdbEpisode(
        @JsonProperty("episode_number") val number: Int? = null,
        @JsonProperty("name") val name: String? = null,
        @JsonProperty("overview") val overview: String? = null,
        @JsonProperty("still_path") val still: String? = null,
        @JsonProperty("runtime") val runtime: Int? = null,
        @JsonProperty("vote_average") val vote: Double? = null,
        @JsonProperty("air_date") val airDate: String? = null
    )
}
