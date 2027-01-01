package com.bymesut1

import com.bymesut1.common.DomainAyar
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.LoadResponse.Companion.addActors
import com.lagradost.cloudstream3.LoadResponse.Companion.addTrailer
import com.lagradost.cloudstream3.network.WebViewResolver
import com.lagradost.cloudstream3.utils.*
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URI
import java.net.URLEncoder

class FullHDFilm : MainAPI() {
    override var mainUrl = DomainAyar.url("FullHDFilm", "https://fullhdfilm.org")
    override var name = "FullHDFilm"
    override var lang = "tr"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    private val tmdbApi = "https://api.themoviedb.org/3"
    private val tmdbKey = "000316508321ce461cf81e7c6815eec7"
    private val tmdbImg = "https://image.tmdb.org/t/p"

    // Video bağlantısı tarayıcı kimliğine bağlı: WebView ve oynatıcı aynısını kullanmalı
    private val ua = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36"

    override val mainPage = mainPageOf(
        "/filmler/" to "Son Eklenen Filmler",
        "/diziler/" to "Son Eklenen Diziler",
        "/dil/turkce-dublaj/" to "Türkçe Dublaj",
        "/dil/turkce-altyazi/" to "Türkçe Altyazı",
        "/dil/yerli/" to "Yerli",
        "/platform/netflix/" to "Netflix",
        "/tur/aksiyon/?tip=film" to "Aksiyon Filmleri",
        "/tur/aile/?tip=film" to "Aile Filmleri",
        "/tur/animasyon/?tip=film" to "Animasyon Filmleri",
        "/tur/belgesel/?tip=film" to "Belgesel",
        "/tur/bilim-kurgu/?tip=film" to "Bilim-Kurgu Filmleri",
        "/tur/dram/?tip=film" to "Dram Filmleri",
        "/tur/fantastik/?tip=film" to "Fantastik Filmler",
        "/tur/gerilim/?tip=film" to "Gerilim Filmleri",
        "/tur/gizem/?tip=film" to "Gizem Filmleri",
        "/tur/komedi/?tip=film" to "Komedi Filmleri",
        "/tur/korku/?tip=film" to "Korku Filmleri",
        "/tur/macera/?tip=film" to "Macera Filmleri",
        "/tur/muzik/?tip=film" to "Müzik Filmleri",
        "/tur/romantik/?tip=film" to "Romantik Filmler",
        "/tur/savas/?tip=film" to "Savaş Filmleri",
        "/tur/suc/?tip=film" to "Suç Filmleri",
        "/tur/tarih/?tip=film" to "Tarih Filmleri",
        "/tur/tv-film/?tip=film" to "TV Filmleri",
        "/tur/vahsi-bati/?tip=film" to "Vahşi Batı Filmleri",
        "/tur/aksiyon/?tip=dizi" to "Aksiyon Dizileri",
        "/tur/bilim-kurgu/?tip=dizi" to "Bilim-Kurgu Dizileri",
        "/tur/dram/?tip=dizi" to "Dram Dizileri",
        "/tur/fantastik/?tip=dizi" to "Fantastik Diziler",
        "/tur/gizem/?tip=dizi" to "Gizem Dizileri",
        "/tur/komedi/?tip=dizi" to "Komedi Dizileri",
        "/tur/macera/?tip=dizi" to "Macera Dizileri",
        "/tur/suc/?tip=dizi" to "Suç Dizileri"
    )

    /** Eski alan adıyla kaydedilmiş bağlantıları güncel adrese taşır. */
    private fun guncel(url: String): String {
        val path = runCatching { URI(url).rawPath }.getOrNull() ?: return url
        return mainUrl + path
    }

    private fun result(href: String, title: String, poster: String?, yil: Int?, puan: String?): SearchResponse? {
        if (title.isBlank()) return null
        return when {
            href.contains("/dizi/") -> newTvSeriesSearchResponse(title, guncel(href), TvType.TvSeries) {
                posterUrl = poster
                year = yil
                score = Score.from10(puan)
            }
            href.contains("/film/") -> newMovieSearchResponse(title, guncel(href), TvType.Movie) {
                posterUrl = poster
                year = yil
                score = Score.from10(puan)
            }
            else -> null
        }
    }

    private fun Element.toResult(): SearchResponse? = result(
        attr("href"),
        selectFirst(".ad")?.text() ?: attr("title"),
        selectFirst("img")?.attr("src"),
        selectFirst(".alt-satir b")?.text()?.toIntOrNull(),
        selectFirst(".puan")?.text()
    )

    private fun Document.results(): List<SearchResponse> =
        select("a.tv-afis").mapNotNull { it.toResult() }.distinctBy { it.url }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val path = request.data.substringBefore("?")
        val query = request.data.substringAfter("?", "")
        val url = mainUrl + path +
            (if (page > 1) "page/$page/" else "") +
            (if (query.isNotEmpty()) "?$query" else "")
        val doc = app.get(url).document
        val hasNext = doc.selectFirst("nav.sayfalama a[href*=/page/${page + 1}/]") != null
        return newHomePageResponse(request.name, doc.results(), hasNext = hasNext)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val q = URLEncoder.encode(query, "UTF-8")
        val text = app.get(
            "$mainUrl/wp-admin/admin-ajax.php?action=ft_live_search&q=$q",
            referer = "$mainUrl/"
        ).text
        val data = JSONObject(text).optJSONArray("data") ?: return emptyList()
        return (0 until data.length()).mapNotNull { i ->
            val item = data.optJSONObject(i) ?: return@mapNotNull null
            result(
                item.optString("url"),
                org.jsoup.parser.Parser.unescapeEntities(item.optString("title"), false),
                item.optString("poster").replace("/w92/", "/w342/").ifBlank { null },
                item.optString("year").toIntOrNull(),
                item.optString("rating")
            )
        }
    }

    override suspend fun quickSearch(query: String): List<SearchResponse> = search(query)

    private fun siteActors(doc: Document): List<Pair<Actor, String?>> =
        doc.select(".kadro a.kisi").mapNotNull { a ->
            val actorName = a.selectFirst("strong")?.text()?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            val image = a.selectFirst("img.foto")?.attr("src")?.takeIf { it.isNotBlank() }
            Actor(actorName, image) to a.selectFirst("small")?.text()
        }

    private fun JSONObject.str(key: String): String? =
        if (isNull(key)) null else optString(key).takeIf { it.isNotBlank() }

    private suspend fun tmdb(path: String, extra: String = ""): JSONObject? = runCatching {
        JSONObject(app.get("$tmdbApi$path?api_key=$tmdbKey&language=tr-TR$extra").text)
    }.getOrNull()

    private suspend fun tmdbId(doc: Document, firstEpisode: String?): Int? {
        if (firstEpisode != null) {
            val sources = runCatching {
                app.get(firstEpisode).document.selectFirst("[data-sources]")?.attr("data-sources")
            }.getOrNull().orEmpty()
            Regex("""tmdb=(\d+)""").find(sources)?.groupValues?.get(1)?.toIntOrNull()?.let { return it }
        }
        val imdb = Regex("""tt\d+""").find(doc.selectFirst("a.rozet.puan")?.attr("href").orEmpty())?.value
            ?: return null
        return tmdb("/find/$imdb", "&external_source=imdb_id")
            ?.optJSONArray("tv_results")?.optJSONObject(0)?.optInt("id")?.takeIf { it > 0 }
    }

    override suspend fun load(url: String): LoadResponse? {
        val pageUrl = guncel(url)
        val doc = app.get(pageUrl).document

        val title = doc.selectFirst("h1")?.clone()?.apply { select(".yil").remove() }
            ?.text()?.removeSuffix(" izle")?.trim() ?: return null
        val poster = doc.selectFirst(".info-afis img")?.attr("src")
            ?: doc.selectFirst("meta[property=og:image]")?.attr("content")
        val backdrop = Regex("""url\(['"]?([^'")]+)""")
            .find(doc.select(".tv-info .arka, .oyn-ekran").attr("style"))?.groupValues?.get(1)
        val sitePlot = doc.selectFirst(".ozet")?.text()
        val rozetler = doc.select(".rozetler .rozet").map { it.text().trim() }
        val siteYear = (rozetler + doc.select("h1 .yil").text().trim('(', ')'))
            .firstOrNull { it.matches(Regex("""(19|20)\d{2}""")) }?.toIntOrNull()
        val siteTags = doc.select(".turler a").map { it.text() }
        val siteScore = doc.selectFirst("a.rozet.puan")?.ownText()
        val trailer = doc.selectFirst("[data-trailer]")?.attr("data-trailer")?.takeIf { it.isNotBlank() }
        val related = doc.results().filter { it.url != pageUrl }

        if (!pageUrl.contains("/dizi/")) {
            return newMovieLoadResponse(title, pageUrl, TvType.Movie, pageUrl) {
                posterUrl = poster
                backgroundPosterUrl = backdrop
                plot = sitePlot
                year = siteYear
                tags = siteTags
                score = Score.from10(siteScore)
                duration = rozetler.firstOrNull { it.endsWith(" dk") }?.substringBefore(" ")?.toIntOrNull()
                recommendations = related
                addActors(siteActors(doc))
                if (trailer != null) addTrailer("https://www.youtube.com/watch?v=$trailer")
            }
        }

        // Yalnızca sitede bulunan bölümler
        val regex = Regex("""-(\d+)-sezon-(\d+)-bolum""")
        val siteEpisodes = doc.select("a.ep-kart[href*=/bolum/]").mapNotNull { a ->
            val match = regex.find(a.attr("href")) ?: return@mapNotNull null
            Triple(match.groupValues[1].toInt(), match.groupValues[2].toInt(), a)
        }.distinctBy { it.first to it.second }

        val id = tmdbId(doc, siteEpisodes.firstOrNull()?.third?.attr("href")?.let { guncel(it) })
        val show = id?.let { tmdb("/tv/$it", "&append_to_response=aggregate_credits,videos") }

        val seasons = if (id == null) emptyMap() else {
            siteEpisodes.map { it.first }.distinct().amap { season ->
                val list = tmdb("/tv/$id/season/$season")?.optJSONArray("episodes") ?: JSONArray()
                season to (0 until list.length()).mapNotNull { list.optJSONObject(it) }
                    .associateBy { it.optInt("episode_number") }
            }.toMap()
        }

        val episodes = siteEpisodes.map { (s, e, a) ->
            val info = seasons[s]?.get(e)
            newEpisode(guncel(a.attr("href"))) {
                season = s
                episode = e
                name = info?.str("name") ?: a.selectFirst("em")?.text() ?: "$e. Bölüm"
                description = info?.str("overview")
                posterUrl = info?.str("still_path")?.let { "$tmdbImg/w500$it" }
                runTime = info?.optInt("runtime")?.takeIf { it > 0 }
                score = Score.from10(info?.optDouble("vote_average")?.takeIf { it > 0 }?.toString())
                addDate(info?.str("air_date"))
            }
        }.sortedWith(compareBy({ it.season }, { it.episode }))

        val cast = show?.optJSONObject("aggregate_credits")?.optJSONArray("cast")
        val actors = (0 until minOf(cast?.length() ?: 0, 30)).mapNotNull { i ->
            val person = cast?.optJSONObject(i) ?: return@mapNotNull null
            val actorName = person.str("name") ?: return@mapNotNull null
            val image = person.str("profile_path")?.let { "$tmdbImg/w185$it" }
            val role = person.optJSONArray("roles")?.optJSONObject(0)?.str("character")
            Actor(actorName, image) to role
        }.ifEmpty { siteActors(doc) }

        val genres = show?.optJSONArray("genres")
        val tmdbTags = (0 until (genres?.length() ?: 0)).mapNotNull { genres?.optJSONObject(it)?.str("name") }

        val videos = show?.optJSONObject("videos")?.optJSONArray("results")
        val tmdbTrailer = (0 until (videos?.length() ?: 0)).mapNotNull { videos?.optJSONObject(it) }
            .firstOrNull { it.optString("site") == "YouTube" && it.optString("type") == "Trailer" }
            ?.str("key")

        return newTvSeriesLoadResponse(show?.str("name") ?: title, pageUrl, TvType.TvSeries, episodes) {
            posterUrl = show?.str("poster_path")?.let { "$tmdbImg/w500$it" } ?: poster
            backgroundPosterUrl = show?.str("backdrop_path")?.let { "$tmdbImg/w1280$it" } ?: backdrop
            plot = show?.str("overview") ?: sitePlot
            year = show?.str("first_air_date")?.take(4)?.toIntOrNull() ?: siteYear
            tags = tmdbTags.ifEmpty { siteTags }
            score = Score.from10(
                show?.optDouble("vote_average")?.takeIf { it > 0 }?.toString() ?: siteScore
            )
            recommendations = related
            addActors(actors)
            (tmdbTrailer ?: trailer)?.let { addTrailer("https://www.youtube.com/watch?v=$it") }
        }
    }

    private fun subtitleName(url: String): String {
        val file = url.substringAfterLast("/").substringBefore(".vtt")
        val no = file.substringAfter("_", "")
        val dil = when {
            file.startsWith("tur") -> "Türkçe"
            file.startsWith("eng") -> "İngilizce"
            else -> "Altyazı"
        }
        return if (no.length == 1) "$dil $no" else dil
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val raw = app.get(guncel(data)).document
            .selectFirst("[data-sources]")?.attr("data-sources") ?: return false
        val sources = JSONArray(raw)
        var found = false

        for (i in 0 until sources.length()) {
            runCatching {
                val source = sources.optJSONObject(i) ?: return@runCatching
                val embed = source.optString("value").takeIf { it.startsWith("http") }
                    ?: return@runCatching

                // Gömülü oynatıcı WebView içinde açılır, istediği video adresi yakalanır
                val resolver = WebViewResolver(
                    interceptUrl = Regex("""master\.m3u8"""),
                    additionalUrls = listOf(Regex("""/subtitles/[^/?]+\.vtt""")),
                    userAgent = ua,
                    useOkhttp = false,
                    script = """
                        (function(){
                          if (window.__kur) return;
                          window.__kur = setInterval(function(){
                            var b = document.querySelector('.video-preload-container,.play-icon-wrapper');
                            if (b) b.click();
                            var v = document.querySelector('video');
                            if (v) { v.muted = true; var p = v.play(); if (p && p.catch) p.catch(function(){}); }
                          }, 1000);
                        })();
                    """.trimIndent(),
                    timeout = 30_000L
                )
                val (main, others) = resolver.resolveUsingWebView(embed, referer = "$mainUrl/")
                val video = main?.url?.toString()?.takeIf { it.contains(".m3u8") }
                    ?: return@runCatching

                val origin = URI(embed).let { "${it.scheme}://${it.authority}" }
                val videoHeaders = mapOf("Origin" to origin, "Referer" to "$origin/", "User-Agent" to ua)

                val subs = others.map { it.url.toString() }.toMutableSet()
                if (video.contains("/hls/videos/")) {
                    val base = video.substringBefore("master.m3u8")
                    listOf("tur", "eng")
                        .flatMap { l -> (0..3).map { "${base}subtitles/${l}_$it.vtt" } }
                        .amap { sub ->
                            val ok = runCatching {
                                app.get(sub, headers = videoHeaders).text
                                    .trimStart('\uFEFF').startsWith("WEBVTT")
                            }.getOrDefault(false)
                            sub.takeIf { ok }
                        }
                        .filterNotNull()
                        .forEach { subs.add(it) }
                }
                subs.forEach { sub ->
                    subtitleCallback(
                        newSubtitleFile(subtitleName(sub), sub) { headers = videoHeaders }
                    )
                }

                // Ana liste olduğu gibi verilir: ses seçenekleri korunur
                val label = listOf(name, source.optString("label"), source.optString("lang"))
                    .filter { it.isNotBlank() }.joinToString(" - ")
                callback(
                    newExtractorLink(name, label, video, ExtractorLinkType.M3U8) {
                        referer = "$origin/"
                        headers = videoHeaders
                        quality = Qualities.Unknown.value
                    }
                )
                found = true
            }
        }
        return found
    }
}
