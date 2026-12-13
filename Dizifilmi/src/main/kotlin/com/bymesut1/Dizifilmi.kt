package com.bymesut1

import com.bymesut1.common.DomainAyar

import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.LoadResponse.Companion.addActors
import com.lagradost.cloudstream3.LoadResponse.Companion.addTrailer
import com.lagradost.cloudstream3.utils.*
import com.lagradost.cloudstream3.utils.AppUtils.tryParseJson
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URI
import java.net.URLEncoder

class Dizifilmi : MainAPI() {
    override var mainUrl = DomainAyar.url("Dizifilmi", "https://dizifilmi.com")
    override var name = "Dizifilmi"
    override val hasMainPage = true
    override var lang = "tr"
    override val hasQuickSearch = false
    override val hasChromecastSupport = true
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(TvType.AsianDrama, TvType.TvSeries, TvType.Movie)

    private val tmdbKey = "000316508321ce461cf81e7c6815eec7"
    private val tmdbApi = "https://api.themoviedb.org/3"
    private val tmdbImg = "https://image.tmdb.org/t/p"

    private val firstHref = HashMap<String, String>()

    override val mainPage = mainPageOf(
        "home|Son Eklenen Diziler" to "Son Eklenen Diziler",
        "home|Son Eklenen Bölümler" to "Son Eklenen Bölümler",
        "home|Popüler Diziler" to "Popüler Diziler",
        "home|Popüler Filmler" to "Popüler Filmler",
        "$mainUrl/diziler" to "Tüm Diziler",
        "$mainUrl/filmler" to "Tüm Filmler",
        "$mainUrl/netflix-dizileri" to "Netflix Dizileri",
        "$mainUrl/hbo-dizileri" to "HBO Dizileri",
        "$mainUrl/disney-dizileri" to "Disney+ Dizileri",
        "$mainUrl/prime-video-dizileri" to "Prime Video Dizileri",
        "$mainUrl/apple-tv-dizileri" to "Apple TV Dizileri",
        "$mainUrl/diziler/komedi" to "Dizi • Komedi",
        "$mainUrl/diziler/romantik" to "Dizi • Romantik",
        "$mainUrl/diziler/dram" to "Dizi • Dram",
        "$mainUrl/diziler/fantastik" to "Dizi • Fantastik",
        "$mainUrl/diziler/aksiyon" to "Dizi • Aksiyon",
        "$mainUrl/diziler/gerilim" to "Dizi • Gerilim",
        "$mainUrl/diziler/gizem" to "Dizi • Gizem",
        "$mainUrl/diziler/suc" to "Dizi • Suç",
        "$mainUrl/diziler/tarih" to "Dizi • Tarih",
        "$mainUrl/filmler/dram" to "Film • Dram",
        "$mainUrl/filmler/komedi" to "Film • Komedi",
        "$mainUrl/filmler/romantik" to "Film • Romantik",
        "$mainUrl/filmler/aksiyon" to "Film • Aksiyon",
        "$mainUrl/filmler/gerilim" to "Film • Gerilim",
        "$mainUrl/filmler/korku" to "Film • Korku"
    )

    // ------------------------------------------------------------------ Ana sayfa

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val data = request.data

        if (data.startsWith("home|")) {
            if (page > 1) return newHomePageResponse(request.name, emptyList(), false)
            val title = data.removePrefix("home|")
            val doc = app.get("$mainUrl/", referer = "$mainUrl/").document
            val section = doc.select("section").firstOrNull {
                it.selectFirst("h2")?.text()?.contains(title, true) == true
            }
            val items = when {
                section == null -> emptyList()
                title.contains("Bölüm") -> parseEpisodeCards(section)
                else -> parseCards(section)
            }
            return newHomePageResponse(request.name, items, false)
        }

        val url = if (page <= 1) data else "$data?page=$page"
        val items = runCatching {
            parseCards(app.get(url, referer = "$mainUrl/").document)
        }.getOrDefault(emptyList())

        val first = items.firstOrNull()?.url
        if (page <= 1) {
            if (first != null) firstHref[data] = first
        } else if (first == null || first == firstHref[data]) {
            return newHomePageResponse(request.name, emptyList(), false)
        }
        return newHomePageResponse(request.name, items, items.isNotEmpty())
    }

    // ------------------------------------------------------------------ Kart ayrıştırma

    private class Card(var title: String? = null, var poster: String? = null)

    private fun toSearch(title: String, url: String, poster: String?): SearchResponse =
        if (url.contains("/dizi/")) {
            newTvSeriesSearchResponse(title, url, TvType.AsianDrama) { this.posterUrl = poster }
        } else {
            newMovieSearchResponse(title, url, TvType.Movie) { this.posterUrl = poster }
        }

    private fun parseCards(root: Element): List<SearchResponse> {
        val cards = LinkedHashMap<String, Card>()
        root.select("a[href*=/dizi/], a[href*=/film/]").forEach { a ->
            val path = a.attr("href").substringAfter(mainUrl, a.attr("href"))
                .substringBefore("?").trimEnd('/')
            if (!(path.startsWith("/dizi/") || path.startsWith("/film/"))) return@forEach
            if (path.split("/").size != 3) return@forEach
            val c = cards.getOrPut(path) { Card() }
            if (c.poster == null) {
                val img = a.selectFirst("img")
                val src = img?.attr("src")?.ifBlank { img.attr("data-src") }
                if (!src.isNullOrBlank()) c.poster = fixUrl(src)
            }
            if (c.title == null) {
                c.title = (a.selectFirst("h3")?.text() ?: a.selectFirst("img")?.attr("alt"))
                    ?.trim()?.takeIf { it.isNotBlank() }
            }
        }
        return cards.mapNotNull { (path, c) ->
            val t = c.title ?: return@mapNotNull null
            toSearch(t, fixUrl(path), c.poster)
        }
    }

    private fun parseEpisodeCards(root: Element): List<SearchResponse> {
        val list = ArrayList<SearchResponse>()
        root.select("a[href*=/izle/]").forEach { a ->
            val path = a.attr("href").substringAfter(mainUrl, a.attr("href"))
            val m = Regex("^/izle/([^/]+)/[^/]+-(\\d+)-sezon/[^/]+-(\\d+)-bolum").find(path)
                ?: return@forEach
            val slug = m.groupValues[1]
            val title = a.selectFirst("h3")?.text()?.trim() ?: return@forEach
            val poster = a.selectFirst("img")?.attr("src")?.takeIf { it.isNotBlank() }?.let { fixUrl(it) }
            list.add(
                toSearch(
                    "$title S${m.groupValues[2]} B${m.groupValues[3]}",
                    "$mainUrl/dizi/$slug",
                    poster
                )
            )
        }
        return list
    }

    // ------------------------------------------------------------------ Arama

    data class DfmSuggestResponse(
        @JsonProperty("results") val results: List<DfmSuggestItem>? = null
    )

    data class DfmSuggestItem(
        @JsonProperty("title") val title: String? = null,
        @JsonProperty("slug") val slug: String? = null,
        @JsonProperty("type") val type: String? = null,
        @JsonProperty("poster") val poster: String? = null
    )

    override suspend fun search(query: String): List<SearchResponse> {
        val results = LinkedHashMap<String, SearchResponse>()
        val q = URLEncoder.encode(query, "UTF-8")

        runCatching {
            val json = app.get(
                "$mainUrl/api/search/suggestions?q=$q",
                headers = mapOf("Accept" to "application/json"),
                referer = "$mainUrl/"
            ).text
            tryParseJson<DfmSuggestResponse>(json)?.results?.forEach { r ->
                val title = r.title ?: return@forEach
                val slug = r.slug ?: return@forEach
                val isSeries = r.type?.contains("series", true) == true ||
                        r.type?.contains("dizi", true) == true
                val url = if (isSeries) "$mainUrl/dizi/$slug" else "$mainUrl/film/$slug"
                results[url] = toSearch(title, url, r.poster)
            }
        }

        runCatching {
            parseCards(app.get("$mainUrl/search?q=$q", referer = "$mainUrl/").document).forEach {
                if (!results.containsKey(it.url)) results[it.url] = it
            }
        }

        return results.values.toList()
    }

    // ------------------------------------------------------------------ TMDB

    data class DfmTmdbSearch(@JsonProperty("results") val results: List<DfmTmdbItem>? = null)

    data class DfmTmdbItem(
        @JsonProperty("id") val id: Int? = null,
        @JsonProperty("name") val name: String? = null,
        @JsonProperty("original_name") val originalName: String? = null
    )

    data class DfmTmdbGenre(@JsonProperty("name") val name: String? = null)

    data class DfmTmdbCast(
        @JsonProperty("name") val name: String? = null,
        @JsonProperty("profile_path") val profilePath: String? = null
    )

    data class DfmTmdbCredits(@JsonProperty("cast") val cast: List<DfmTmdbCast>? = null)

    data class DfmTmdbVideo(
        @JsonProperty("key") val key: String? = null,
        @JsonProperty("site") val site: String? = null,
        @JsonProperty("type") val type: String? = null
    )

    data class DfmTmdbVideos(@JsonProperty("results") val results: List<DfmTmdbVideo>? = null)

    data class DfmTmdbTv(
        @JsonProperty("id") val id: Int? = null,
        @JsonProperty("name") val name: String? = null,
        @JsonProperty("overview") val overview: String? = null,
        @JsonProperty("poster_path") val posterPath: String? = null,
        @JsonProperty("backdrop_path") val backdropPath: String? = null,
        @JsonProperty("first_air_date") val firstAirDate: String? = null,
        @JsonProperty("genres") val genres: List<DfmTmdbGenre>? = null,
        @JsonProperty("credits") val credits: DfmTmdbCredits? = null,
        @JsonProperty("videos") val videos: DfmTmdbVideos? = null
    )

    data class DfmTmdbEp(
        @JsonProperty("episode_number") val episodeNumber: Int? = null,
        @JsonProperty("name") val name: String? = null,
        @JsonProperty("overview") val overview: String? = null,
        @JsonProperty("still_path") val stillPath: String? = null,
        @JsonProperty("air_date") val airDate: String? = null
    )

    data class DfmTmdbSeason(@JsonProperty("episodes") val episodes: List<DfmTmdbEp>? = null)

    private fun norm(s: String?): String =
        (s ?: "").lowercase().replace(Regex("[^\\p{L}\\p{N}]"), "")

    private suspend fun findTmdbId(title: String, year: Int?): Int? {
        val q = URLEncoder.encode(title, "UTF-8")
        suspend fun search(withYear: Boolean): List<DfmTmdbItem> {
            val y = if (withYear && year != null) "&first_air_date_year=$year" else ""
            val txt = app.get("$tmdbApi/search/tv?api_key=$tmdbKey&language=tr-TR&query=$q$y").text
            return tryParseJson<DfmTmdbSearch>(txt)?.results ?: emptyList()
        }
        var list = search(true)
        if (list.isEmpty()) list = search(false)
        if (list.isEmpty()) return null
        val n = norm(title)
        return (list.firstOrNull { norm(it.name) == n || norm(it.originalName) == n } ?: list.first()).id
    }

    private suspend fun getTmdbTv(id: Int): DfmTmdbTv? {
        val txt = app.get(
            "$tmdbApi/tv/$id?api_key=$tmdbKey&language=tr-TR&append_to_response=credits,videos&include_video_language=tr,en,null"
        ).text
        var tv = tryParseJson<DfmTmdbTv>(txt) ?: return null
        if (tv.overview.isNullOrBlank()) {
            val en = runCatching {
                tryParseJson<DfmTmdbTv>(app.get("$tmdbApi/tv/$id?api_key=$tmdbKey&language=en-US").text)
            }.getOrNull()
            if (!en?.overview.isNullOrBlank()) tv = tv.copy(overview = en?.overview)
        }
        return tv
    }

    private suspend fun getTmdbSeason(id: Int, season: Int): Map<Pair<Int, Int>, DfmTmdbEp> {
        val tr = tryParseJson<DfmTmdbSeason>(
            app.get("$tmdbApi/tv/$id/season/$season?api_key=$tmdbKey&language=tr-TR").text
        )?.episodes ?: emptyList()
        val map = LinkedHashMap<Pair<Int, Int>, DfmTmdbEp>()
        tr.forEach { e -> e.episodeNumber?.let { map[season to it] = e } }

        if (tr.any { it.overview.isNullOrBlank() }) {
            val en = runCatching {
                tryParseJson<DfmTmdbSeason>(
                    app.get("$tmdbApi/tv/$id/season/$season?api_key=$tmdbKey&language=en-US").text
                )?.episodes
            }.getOrNull() ?: emptyList()
            en.forEach { e ->
                val n = e.episodeNumber ?: return@forEach
                val cur = map[season to n]
                if (cur == null) {
                    map[season to n] = e
                } else if (cur.overview.isNullOrBlank() && !e.overview.isNullOrBlank()) {
                    map[season to n] = cur.copy(overview = e.overview)
                }
            }
        }
        return map
    }

    // ------------------------------------------------------------------ Yükleme

    private data class SiteEp(val href: String, val season: Int, val episode: Int, val name: String?)

    private fun findYear(doc: Document): Int? =
        Regex("\"datePublished\"\\s*:\\s*\"(\\d{4})").find(doc.html())
            ?.groupValues?.get(1)?.toIntOrNull()

    private fun findDescription(doc: Document): String? =
        doc.selectFirst("main p.text-base.leading-relaxed")?.text()?.trim()?.takeIf { it.isNotBlank() }

    override suspend fun load(url: String): LoadResponse? {
        val doc = app.get(url, referer = "$mainUrl/").document
        return if (url.contains("/dizi/")) loadSeries(url, doc) else loadMovie(url, doc)
    }

    private suspend fun loadSeries(url: String, doc: Document): LoadResponse? {
        val title = doc.selectFirst("main h1")?.text()?.trim() ?: return null
        val siteYear = findYear(doc)
        val sitePoster = doc.selectFirst("meta[property=og:image]")?.attr("content")
        val siteBackdrop = doc.selectFirst("main img")?.attr("src")
        val siteDesc = findDescription(doc)
        val siteTags = doc.select("main a[href^=/diziler/]").map { it.text().trim() }
            .filter { it.isNotBlank() }.distinct()

        val siteEps = doc.select("a[data-episode-no]").mapNotNull { a ->
            val href = fixUrl(a.attr("href"))
            val m = Regex("-(\\d+)-sezon-(\\d+)-bolum").find(href)
            val season = a.parents().firstOrNull { it.hasAttr("data-season-no") }
                ?.attr("data-season-no")?.toIntOrNull()
                ?: m?.groupValues?.get(1)?.toIntOrNull() ?: 1
            val ep = a.attr("data-episode-no").toIntOrNull()
                ?: m?.groupValues?.get(2)?.toIntOrNull() ?: return@mapNotNull null
            SiteEp(href, season, ep, a.selectFirst("p")?.text()?.trim())
        }

        val tmdbId = runCatching { findTmdbId(title, siteYear) }.getOrNull()
        val tv = tmdbId?.let { runCatching { getTmdbTv(it) }.getOrNull() }

        val epInfo = HashMap<Pair<Int, Int>, DfmTmdbEp>()
        if (tmdbId != null) {
            siteEps.map { it.season }.distinct().forEach { s ->
                runCatching { epInfo.putAll(getTmdbSeason(tmdbId, s)) }
            }
        }

        val episodes = siteEps.sortedWith(compareBy({ it.season }, { it.episode })).map { se ->
            val info = epInfo[se.season to se.episode]
            newEpisode(se.href) {
                this.name = info?.name?.takeIf { it.isNotBlank() } ?: se.name
                this.season = se.season
                this.episode = se.episode
                this.posterUrl = info?.stillPath?.let { "$tmdbImg/w500$it" }
                this.description = info?.overview?.takeIf { it.isNotBlank() }
                addDate(info?.airDate)
            }
        }

        val poster = tv?.posterPath?.let { "$tmdbImg/w500$it" } ?: sitePoster
        val backdrop = tv?.backdropPath?.let { "$tmdbImg/original$it" } ?: siteBackdrop
        val plot = tv?.overview?.takeIf { it.isNotBlank() } ?: siteDesc
        val year = tv?.firstAirDate?.take(4)?.toIntOrNull() ?: siteYear
        val tags = tv?.genres?.mapNotNull { it.name }?.takeIf { it.isNotEmpty() } ?: siteTags
        val actors = tv?.credits?.cast?.take(15)?.mapNotNull { c ->
            val n = c.name ?: return@mapNotNull null
            Actor(n, c.profilePath?.let { "$tmdbImg/w185$it" })
        }

        val tmdbTrailer = tv?.videos?.results
            ?.firstOrNull { it.site.equals("YouTube", true) && it.type.equals("Trailer", true) }
            ?.key?.let { "https://www.youtube.com/watch?v=$it" }
        val siteTrailer = doc.selectFirst("iframe#trailer-iframe")?.attr("data-src")
            ?.let { Regex("embed/([\\w-]+)").find(it)?.groupValues?.get(1) }
            ?.let { "https://www.youtube.com/watch?v=$it" }

        val recSection = doc.select("section").firstOrNull {
            it.selectFirst("h2")?.text()?.contains("Benzer", true) == true
        }
        val recs = recSection?.let { parseCards(it) }

        return newTvSeriesLoadResponse(title, url, TvType.AsianDrama, episodes) {
            this.posterUrl = poster
            this.backgroundPosterUrl = backdrop
            this.plot = plot
            this.year = year
            this.tags = tags
            if (!actors.isNullOrEmpty()) addActors(actors)
            addTrailer(tmdbTrailer ?: siteTrailer)
            if (!recs.isNullOrEmpty()) this.recommendations = recs
        }
    }

    private suspend fun loadMovie(url: String, doc: Document): LoadResponse? {
        val title = doc.selectFirst("main h1")?.text()?.trim() ?: return null
        val poster = doc.selectFirst("meta[property=og:image]")?.attr("content")
        val backdrop = doc.selectFirst("main img")?.attr("src")
        val plot = findDescription(doc)
        val year = findYear(doc)
        val tags = doc.select("main a[href^=/filmler/]").map { it.text().trim() }
            .filter { it.isNotBlank() }.distinct()

        val html = doc.html()
        val hm = Regex("\"duration\"\\s*:\\s*\"PT(?:(\\d+)H)?(?:(\\d+)M)?").find(html)
        val duration = hm?.let {
            (it.groupValues[1].toIntOrNull() ?: 0) * 60 + (it.groupValues[2].toIntOrNull() ?: 0)
        }?.takeIf { it > 0 }

        val recSection = doc.select("section").firstOrNull {
            it.selectFirst("h2")?.text()?.contains("Benzer", true) == true
        }
        val recs = recSection?.let { parseCards(it) }

        return newMovieLoadResponse(title, url, TvType.Movie, url) {
            this.posterUrl = poster
            this.backgroundPosterUrl = backdrop
            this.plot = plot
            this.year = year
            this.tags = tags
            this.duration = duration
            if (!recs.isNullOrEmpty()) this.recommendations = recs
        }
    }

    // ------------------------------------------------------------------ Linkler

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val doc = app.get(data, referer = "$mainUrl/").document
        val label = doc.selectFirst(".sub-actions-container .text-emerald-400")?.text()?.trim().orEmpty()

        // data-embed = ters çevrilmiş base64
        val embedUrl = doc.selectFirst("iframe[data-embed]")?.attr("data-embed")
            ?.takeIf { it.isNotBlank() }
            ?.let { runCatching { base64Decode(it.trim().reversed()).trim() }.getOrNull() }
            ?: doc.select("iframe").map { it.attr("src").ifBlank { it.attr("data-src") } }
                .firstOrNull { it.startsWith("http") && !it.contains("youtube") }
            ?: return false

        val html = app.get(embedUrl, referer = data).text
        val unpacked = runCatching { getAndUnpack(html) }.getOrNull().orEmpty()
        val text = (unpacked + "\n" + html).replace("\\/", "/")

        val files = (
                Regex("\"file\"\\s*:\\s*\"([^\"]+)\"").findAll(text).map { it.groupValues[1] } +
                        Regex("https?://[^\"'\\s\\\\]+\\.m3u8[^\"'\\s\\\\]*").findAll(text).map { it.value }
                ).filter { it.startsWith("http") }.distinct().toList()

        if (files.isEmpty()) {
            return loadExtractor(embedUrl, data, subtitleCallback, callback)
        }

        val origin = runCatching { URI(embedUrl).let { "${it.scheme}://${it.host}" } }
            .getOrDefault("https://embedplyr.xyz")
        val quality = Regex("\"label\"\\s*:\\s*\"(\\d+)").find(text)?.groupValues?.get(1)?.toIntOrNull()
            ?: Qualities.Unknown.value

        val hdrs = mapOf(
            "Origin" to origin,
            "Referer" to "$origin/",
            "User-Agent" to UA,
            "Accept" to "*/*"
        )

        files.forEach { file ->
            val isHls = file.contains(".m3u8")
            val type = if (isHls) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
            // Bazı CDN sunucuları (örn. didy) 400 dönüyor; çalışan aynı yol başka sunucuda aranır.
            val finalUrl = if (isHls) pickWorkingUrl(file, hdrs, "$origin/") else file
            callback.invoke(
                newExtractorLink(
                    name,
                    if (label.isNotBlank()) "$name $label" else name,
                    finalUrl,
                    type
                ) {
                    this.referer = "$origin/"
                    this.quality = quality
                    this.headers = hdrs
                }
            )
        }
        return true
    }

    // ------------------------------------------------------------------ CDN yedekleme

    private val cdnMirrors = listOf("sam", "lisa", "elly", "zico", "didy")

    private suspend fun isPlayable(url: String, hdrs: Map<String, String>, ref: String): Boolean =
        runCatching {
            val r = app.get(url, headers = hdrs, referer = ref, timeout = 15)
            r.code == 200 && r.text.contains("#EXTM3U")
        }.getOrDefault(false)

    private suspend fun pickWorkingUrl(url: String, hdrs: Map<String, String>, ref: String): String {
        if (isPlayable(url, hdrs, ref)) return url
        val m = Regex("^(https?://)([a-z0-9-]+)(\\.tyuopix\\.com/.*)$").find(url) ?: return url
        for (host in cdnMirrors) {
            if (host == m.groupValues[2]) continue
            val alt = m.groupValues[1] + host + m.groupValues[3]
            if (isPlayable(alt, hdrs, ref)) return alt
        }
        return url
    }

    companion object {
        private const val UA =
            "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"
    }
}
