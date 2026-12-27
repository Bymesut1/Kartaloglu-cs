package com.bymesut1

import com.bymesut1.common.DomainAyar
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
import org.json.JSONObject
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
            val tmdb = tmdbEpisodes[site.season]?.firstOrNull { it.optInt("episode_number") == site.episode }
            newEpisode(site.watchUrl) {
                this.season = site.season
                this.episode = site.episode
                this.name = tmdb?.str("name") ?: site.name
                this.description = tmdb?.str("overview") ?: site.overview
                this.posterUrl = tmdb?.str("still_path")?.let { "$tmdbImg/w500$it" } ?: site.poster
                this.runTime = tmdb?.optInt("runtime")?.takeIf { it > 0 }
                this.score = tmdb?.optDouble("vote_average")?.takeIf { it > 0 }?.let { Score.from10(it) }
                addDate(tmdb?.str("air_date"))
            }
        }

        val tmdbActors = show?.optJSONObject("aggregate_credits")?.objects("cast").orEmpty()
            .take(30)
            .mapNotNull { cast ->
                val actorName = cast.str("name") ?: return@mapNotNull null
                ActorData(
                    Actor(actorName, cast.str("profile_path")?.let { "$tmdbImg/w185$it" }),
                    roleString = cast.objects("roles").firstOrNull()?.str("character")
                )
            }

        return newTvSeriesLoadResponse(
            show?.str("name") ?: title,
            pageUrl,
            TvType.TvSeries,
            episodes
        ) {
            this.posterUrl = show?.str("poster_path")?.let { "$tmdbImg/w500$it" } ?: poster
            this.backgroundPosterUrl = show?.str("backdrop_path")?.let { "$tmdbImg/w1280$it" } ?: backdrop
            this.plot = show?.str("overview") ?: plot
            this.year = show?.str("first_air_date")?.take(4)?.toIntOrNull() ?: year
            this.tags = show?.objects("genres")?.mapNotNull { it.str("name") }?.takeIf { it.isNotEmpty() } ?: tags
            this.score = show?.optDouble("vote_average")?.takeIf { it > 0 }?.let { Score.from10(it) } ?: Score.from10(rating)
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

    private suspend fun tmdbGet(path: String, params: Map<String, String>): JSONObject? {
        val text = app.get("$tmdbApi$path", params = params + ("api_key" to tmdbKey)).text
        return runCatching { JSONObject(text) }.getOrNull()
    }

    private suspend fun findTmdbId(imdbId: String?, title: String, year: Int?): Int? {
        if (imdbId != null) {
            val found = tmdbGet("/find/$imdbId", mapOf("external_source" to "imdb_id"))
                ?.objects("tv_results")?.firstOrNull()?.optInt("id")?.takeIf { it > 0 }
            if (found != null) return found
        }

        val params = mutableMapOf("language" to "tr-TR", "query" to title)
        if (year != null) params["first_air_date_year"] = year.toString()

        // Yanlış diziyle eşleşmemek için yalnızca adı birebir tutan sonuç alınır
        return tmdbGet("/search/tv", params)?.objects("results")
            ?.firstOrNull {
                it.str("name").equals(title, ignoreCase = true) ||
                    it.str("original_name").equals(title, ignoreCase = true)
            }?.optInt("id")?.takeIf { it > 0 }
    }

    private suspend fun tmdbShow(id: Int): JSONObject? {
        return tmdbGet(
            "/tv/$id",
            mapOf("language" to "tr-TR", "append_to_response" to "aggregate_credits")
        )
    }

    private suspend fun tmdbSeason(id: Int, season: Int): List<JSONObject> {
        return tmdbGet("/tv/$id/season/$season", mapOf("language" to "tr-TR"))
            ?.objects("episodes").orEmpty()
    }

    private fun JSONObject.str(key: String): String? {
        return if (isNull(key)) null else optString(key).takeIf { it.isNotBlank() }
    }

    private fun JSONObject.objects(key: String): List<JSONObject> {
        val array = optJSONArray(key) ?: return emptyList()
        return (0 until array.length()).mapNotNull { array.optJSONObject(it) }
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

        val response = app.post(
            "$mainUrl/api/catalog/playback/$assetId",
            headers = mapOf("Origin" to mainUrl.trimEnd('/')),
            referer = watchUrl,
            cookies = cookies,
            requestBody = "".toRequestBody("application/json".toMediaType())
        ).text

        val playback = runCatching { JSONObject(response) }.getOrNull() ?: return false
        val source = playback.str("src") ?: return false

        playback.objects("subtitles").forEach { subtitle ->
            val subtitleUrl = subtitle.str("src") ?: return@forEach
            val label = subtitle.str("label") ?: subtitle.str("language") ?: "Altyazı"
            subtitleCallback(newSubtitleFile(label, fixUrl(subtitleUrl)))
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
}
