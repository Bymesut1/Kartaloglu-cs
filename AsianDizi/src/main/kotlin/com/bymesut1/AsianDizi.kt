package com.bymesut1

import com.bymesut1.common.DomainAyar

import android.util.Base64
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.LoadResponse.Companion.addTrailer
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLEncoder

class AsianDizi : MainAPI() {
    override var mainUrl = DomainAyar.url("AsianDizi", "https://asiandizi.com")
    override var name = "AsianDizi"
    override val hasMainPage = true
    override var lang = "tr"
    override val hasQuickSearch = false
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(TvType.TvSeries, TvType.Movie)

    private val tmdbKey = "000316508321ce461cf81e7c6815eec7"
    private val tmdbApi = "https://api.themoviedb.org/3"
    private val img185 = "https://image.tmdb.org/t/p/w185"
    private val img300 = "https://image.tmdb.org/t/p/w300"
    private val img500 = "https://image.tmdb.org/t/p/w500"
    private val img1280 = "https://image.tmdb.org/t/p/w1280"

    private val embedReferer = "https://embedplyr.xyz/"
    private val ua =
        "Mozilla/5.0 (Linux; Android 13; 21081111RG Build/TP1A.220624.014; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/158.0.8127.92 Mobile Safari/537.36"
    private val siteHeaders = mapOf(
        "User-Agent" to ua,
        "Accept-Language" to "tr-TR,tr;q=0.9,en;q=0.8"
    )

    // ------------------------------------------------------------------
    // KATEGORİLER
    // ------------------------------------------------------------------
    override val mainPage = mainPageOf(
        "$mainUrl/diziler" to "Tüm Diziler",
        "$mainUrl/filmler" to "Tüm Filmler",

        "$mainUrl/netflix-dizileri" to "Netflix Dizileri",
        "$mainUrl/hbo-dizileri" to "HBO Dizileri",
        "$mainUrl/disney-dizileri" to "Disney+ Dizileri",
        "$mainUrl/prime-video-dizileri" to "Prime Video Dizileri",
        "$mainUrl/apple-tv-dizileri" to "Apple TV Dizileri",

        "$mainUrl/diziler/dram" to "Dizi: Dram",
        "$mainUrl/diziler/romantik" to "Dizi: Romantik",
        "$mainUrl/diziler/komedi" to "Dizi: Komedi",
        "$mainUrl/diziler/aksiyon-macera" to "Dizi: Aksiyon & Macera",
        "$mainUrl/diziler/suc" to "Dizi: Suç",
        "$mainUrl/diziler/gizem" to "Dizi: Gizem",
        "$mainUrl/diziler/bilim-kurgu-fantazi" to "Dizi: Bilim Kurgu & Fantazi",
        "$mainUrl/diziler/tarih" to "Dizi: Tarih",
        "$mainUrl/diziler/savas-politik" to "Dizi: Savaş & Politik",
        "$mainUrl/diziler/aile" to "Dizi: Aile",
        "$mainUrl/diziler/animasyon" to "Dizi: Animasyon",
        "$mainUrl/diziler/anime" to "Dizi: Anime",
        "$mainUrl/diziler/belgesel" to "Dizi: Belgesel",
        "$mainUrl/diziler/gerceklik" to "Dizi: Gerçeklik",

        "$mainUrl/filmler/dram" to "Film: Dram",
        "$mainUrl/filmler/romantik" to "Film: Romantik",
        "$mainUrl/filmler/komedi" to "Film: Komedi",
        "$mainUrl/filmler/aksiyon" to "Film: Aksiyon",
        "$mainUrl/filmler/gerilim" to "Film: Gerilim",
        "$mainUrl/filmler/korku" to "Film: Korku",
        "$mainUrl/filmler/gizem" to "Film: Gizem",
        "$mainUrl/filmler/suc" to "Film: Suç",
        "$mainUrl/filmler/macera" to "Film: Macera",
        "$mainUrl/filmler/fantastik" to "Film: Fantastik",
        "$mainUrl/filmler/bilim-kurgu" to "Film: Bilim Kurgu",
        "$mainUrl/filmler/tarih" to "Film: Tarih",
        "$mainUrl/filmler/savas" to "Film: Savaş",
        "$mainUrl/filmler/aile" to "Film: Aile",
        "$mainUrl/filmler/animasyon" to "Film: Animasyon",
        "$mainUrl/filmler/belgesel" to "Film: Belgesel",
        "$mainUrl/filmler/muzik" to "Film: Müzik"
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val url = if (page <= 1) request.data else "${request.data}/sayfa/$page"
        val doc = app.get(url, headers = siteHeaders).document
        val items = parseCards(doc)
        val hasNext = items.isNotEmpty() && doc.select("a[href]").any {
            it.attr("href").endsWith("/sayfa/${page + 1}")
        }
        return newHomePageResponse(HomePageList(request.name, items), hasNext)
    }

    // ------------------------------------------------------------------
    // KART / LİSTE AYRIŞTIRMA
    // ------------------------------------------------------------------
    private fun fixImg(raw: String?, tmdbSize: String = "w500"): String? {
        var s = raw?.trim()?.replace("&amp;", "&")
        if (s.isNullOrBlank()) return null
        if (s.startsWith("//")) s = "https:$s"
        val wp = Regex("^https?://i\\d\\.wp\\.com/(.+)$").find(s)
        if (wp != null) {
            s = "https://" + wp.groupValues[1].substringBefore("?")
        }
        s = s.replace(Regex("image\\.tmdb\\.org/t/p/(original|w\\d+)/"), "image.tmdb.org/t/p/$tmdbSize/")
        return if (s.startsWith("http")) s else fixUrl(s)
    }

    private fun Element.toCard(): SearchResponse? {
        val href = this.attr("href").trim()
        if (href.isBlank()) return null
        val cardUrl = fixUrl(href)
        val title = (this.selectFirst("h3")?.text() ?: this.selectFirst("img")?.attr("alt"))?.trim()
        if (title.isNullOrBlank()) return null
        val poster = fixImg(this.selectFirst("img")?.attr("src"))
        val cardYear = this.select("span").map { it.text().trim() }
            .firstOrNull { it.matches(Regex("\\d{4}")) }?.toIntOrNull()
        return if (href.contains("/film/")) {
            newMovieSearchResponse(title, cardUrl, TvType.Movie) {
                this.posterUrl = poster
                this.year = cardYear
            }
        } else {
            newTvSeriesSearchResponse(title, cardUrl, TvType.TvSeries) {
                this.posterUrl = poster
                this.year = cardYear
            }
        }
    }

    private fun parseCards(doc: Document): List<SearchResponse> {
        val scope: Element = doc.selectFirst("main") ?: doc
        return scope.select("a[href^=/dizi/], a[href^=/film/]")
            .filter { it.selectFirst("h3") != null }
            .mapNotNull { it.toCard() }
            .distinctBy { it.url }
    }

    // ------------------------------------------------------------------
    // ARAMA
    // ------------------------------------------------------------------
    override suspend fun search(query: String): List<SearchResponse> {
        val q = URLEncoder.encode(query, "UTF-8")
        val fromHtml = runCatching {
            parseCards(app.get("$mainUrl/search?q=$q", headers = siteHeaders).document)
        }.getOrNull().orEmpty()
        if (fromHtml.isNotEmpty()) return fromHtml

        val json = runCatching {
            app.get(
                "$mainUrl/api/search/suggestions?q=$q",
                headers = siteHeaders + mapOf("Accept" to "application/json")
            ).parsedSafe<AdSuggestResp>()
        }.getOrNull()

        return json?.results.orEmpty().mapNotNull { r ->
            val title = r.title ?: return@mapNotNull null
            val slug = r.slug ?: return@mapNotNull null
            val poster = fixImg(r.poster)
            val y = r.year?.toIntOrNull()
            if (r.type == "movie") {
                newMovieSearchResponse(title, "$mainUrl/film/$slug", TvType.Movie) {
                    this.posterUrl = poster
                    this.year = y
                }
            } else {
                newTvSeriesSearchResponse(title, "$mainUrl/dizi/$slug", TvType.TvSeries) {
                    this.posterUrl = poster
                    this.year = y
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // TMDB
    // ------------------------------------------------------------------
    private fun norm(s: String?): String =
        (s ?: "").lowercase().replace(Regex("\\(\\d{4}\\)"), "").replace(Regex("[^\\p{L}\\p{N}]"), "")

    private fun nameKey(s: String): String =
        s.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotBlank() }.sorted().joinToString("")

    private fun toScore(v: Double?): Score? = v?.takeIf { it > 0.0 }?.let { Score.from10(it) }

    private suspend fun findTmdbId(isTv: Boolean, title: String, year: Int?, orig: String?): Int? {
        val clean = title.replace(Regex("\\s*\\(\\d{4}\\)\\s*$"), "").trim()
        val queries = listOfNotNull(clean, orig?.trim()?.takeIf { it.isNotBlank() }).distinct()
        val wanted = queries.map { norm(it) }.toSet()
        val kind = if (isTv) "tv" else "movie"

        for (q in queries) {
            for (withYear in listOf(true, false)) {
                val yearParam = when {
                    year == null || !withYear -> ""
                    isTv -> "&first_air_date_year=$year"
                    else -> "&year=$year"
                }
                val res = runCatching {
                    app.get(
                        "$tmdbApi/search/$kind?api_key=$tmdbKey&language=tr-TR&query=" +
                                URLEncoder.encode(q, "UTF-8") + yearParam
                    ).parsedSafe<AdTmdbSearch>()
                }.getOrNull()?.results.orEmpty()
                if (res.isEmpty()) continue

                val exact = res.firstOrNull { r ->
                    val names = listOf(r.name, r.original_name, r.title, r.original_title).map { norm(it) }
                    names.any { it.isNotBlank() && it in wanted }
                }
                if (exact?.id != null) return exact.id
                if (withYear && yearParam.isNotEmpty() && res.first().id != null) return res.first().id
            }
        }
        return null
    }

    private suspend fun tmdbDetail(isTv: Boolean, id: Int): AdTmdbDetail? {
        val kind = if (isTv) "tv" else "movie"
        val d = runCatching {
            app.get(
                "$tmdbApi/$kind/$id?api_key=$tmdbKey&language=tr-TR" +
                        "&append_to_response=credits,videos&include_video_language=tr,en,null"
            ).parsedSafe<AdTmdbDetail>()
        }.getOrNull() ?: return null

        if (d.overview.isNullOrBlank()) {
            val en = runCatching {
                app.get("$tmdbApi/$kind/$id?api_key=$tmdbKey&language=en-US").parsedSafe<AdTmdbDetail>()
            }.getOrNull()
            if (!en?.overview.isNullOrBlank()) return d.copy(overview = en?.overview)
        }
        return d
    }

    private suspend fun tmdbSeason(tvId: Int, season: Int): Map<Int, AdTmdbEpisode> {
        val tr = runCatching {
            app.get("$tmdbApi/tv/$tvId/season/$season?api_key=$tmdbKey&language=tr-TR")
                .parsedSafe<AdTmdbSeason>()
        }.getOrNull()?.episodes.orEmpty()

        var en: List<AdTmdbEpisode> = emptyList()
        if (tr.any { it.overview.isNullOrBlank() || it.name.isNullOrBlank() }) {
            en = runCatching {
                app.get("$tmdbApi/tv/$tvId/season/$season?api_key=$tmdbKey&language=en-US")
                    .parsedSafe<AdTmdbSeason>()
            }.getOrNull()?.episodes.orEmpty()
        }
        val enMap = en.filter { it.episode_number != null }.associateBy { it.episode_number!! }

        val out = LinkedHashMap<Int, AdTmdbEpisode>()
        for (e in tr) {
            val n = e.episode_number ?: continue
            val fb = enMap[n]
            out[n] = e.copy(
                overview = e.overview?.takeIf { it.isNotBlank() } ?: fb?.overview,
                name = e.name?.takeIf { it.isNotBlank() } ?: fb?.name
            )
        }
        return out
    }

    private fun isGenericEpName(s: String?): Boolean =
        s.isNullOrBlank() || Regex("^(bölüm|bolum|episode|chapter|ep\\.?)\\s*\\d+$", RegexOption.IGNORE_CASE)
            .matches(s.trim())

    private fun trailerOf(d: AdTmdbDetail?): String? {
        val v = d?.videos?.results.orEmpty()
        val pick = v.firstOrNull { it.site == "YouTube" && it.type == "Trailer" }
            ?: v.firstOrNull { it.site == "YouTube" }
        return pick?.key?.let { "https://www.youtube.com/watch?v=$it" }
    }

    // ------------------------------------------------------------------
    // SİTE SAYFASI AYRIŞTIRMA (dizi + film ortak)
    // ------------------------------------------------------------------
    private class SiteInfo(
        val title: String,
        val year: Int?,
        val plot: String?,
        val poster: String?,
        val backdrop: String?,
        val genres: List<String>,
        val rating: Double?,
        val cast: List<String>,
        val recs: List<SearchResponse>,
        val trailer: String?,
        val original: String?
    )

    private fun parseSite(doc: Document): SiteInfo {
        val main: Element = doc.selectFirst("main") ?: doc
        val title = main.selectFirst("h1")?.text()?.trim().orEmpty()
        val spans = main.select("span").map { it.text().trim() }

        val year = spans.firstOrNull { it.matches(Regex("\\d{4}")) }?.toIntOrNull()
        val rating = spans.firstNotNullOfOrNull {
            Regex("^(\\d+(?:\\.\\d+)?)\\s*/\\s*10").find(it)?.groupValues?.get(1)?.toDoubleOrNull()
        }

        val genres = main.select("a[href^=/diziler/], a[href^=/filmler/]")
            .filter { it.attr("href").trim('/').split("/").size == 2 }
            .map { it.text().trim() }
            .filter { it.isNotBlank() }
            .distinct()

        val plot = main.select("p").map { it.text().trim() }.firstOrNull { it.length > 25 }

        val imgs = main.select("img")
        val backdrop = fixImg(imgs.firstOrNull()?.attr("src"), "w1280")
        val poster = fixImg(imgs.getOrNull(1)?.attr("src"))
            ?: fixImg(doc.selectFirst("meta[property=og:image]")?.attr("content"))

        val original = main.selectFirst("h2")?.text()
            ?.takeIf { it.contains("Orijinal Başlık", true) }
            ?.substringAfter(":")?.trim()

        val castHeader = main.select("h2").firstOrNull { it.text().contains("Oyuncular", true) }
        val castSection = castHeader?.closest("section")
        val cast: List<String> = if (castSection != null) {
            val fromH3 = castSection.select("h3").map { it.text().trim() }.filter { it.isNotBlank() }
            if (fromH3.isNotEmpty()) fromH3
            else castSection.selectFirst("p")?.text()?.split(",")
                ?.map { it.trim() }?.filter { it.isNotBlank() }.orEmpty()
        } else emptyList()

        val recs = main.select("section a[href^=/dizi/], section a[href^=/film/]")
            .filter { it.selectFirst("h3") != null }
            .mapNotNull { it.toCard() }
            .distinctBy { it.url }

        val trailer = doc.selectFirst("iframe#trailer-iframe")?.attr("data-src")
            ?.let { Regex("embed/([A-Za-z0-9_-]{6,})").find(it)?.groupValues?.get(1) }
            ?.let { "https://www.youtube.com/watch?v=$it" }

        return SiteInfo(title, year, plot, poster, backdrop, genres, rating, cast, recs, trailer, original)
    }

    // ------------------------------------------------------------------
    // LOAD
    // ------------------------------------------------------------------
    override suspend fun load(url: String): LoadResponse? {
        var realUrl = url
        if (realUrl.contains("/izle/")) {
            val slug = realUrl.substringAfter("/izle/").substringBefore("/")
            realUrl = "$mainUrl/dizi/$slug"
        }
        val doc = app.get(realUrl, headers = siteHeaders).document
        return if (realUrl.contains("/film/")) loadMovie(realUrl, doc) else loadSeries(realUrl, doc)
    }

    private suspend fun loadMovie(url: String, doc: Document): LoadResponse? {
        val s = parseSite(doc)
        if (s.title.isBlank()) return null

        val tmdbId = findTmdbId(false, s.title, s.year, s.original)
        val d = tmdbId?.let { tmdbDetail(false, it) }

        val tmdbCast = d?.credits?.cast.orEmpty()
        val byKey = tmdbCast.associateBy { nameKey(it.name ?: "") }
        val actorList: List<ActorData> = if (s.cast.isNotEmpty()) {
            s.cast.map { n ->
                val c = byKey[nameKey(n)]
                ActorData(
                    Actor(n, c?.profile_path?.let { "$img185$it" }),
                    roleString = c?.character?.takeIf { it.isNotBlank() }
                )
            }
        } else {
            tmdbCast.take(15).mapNotNull { c ->
                val n = c.name ?: return@mapNotNull null
                ActorData(
                    Actor(n, c.profile_path?.let { "$img185$it" }),
                    roleString = c.character?.takeIf { it.isNotBlank() }
                )
            }
        }

        return newMovieLoadResponse(s.title, url, TvType.Movie, url) {
            this.posterUrl = s.poster ?: d?.poster_path?.let { "$img500$it" }
            this.backgroundPosterUrl = s.backdrop ?: d?.backdrop_path?.let { "$img1280$it" }
            this.year = s.year ?: d?.release_date?.take(4)?.toIntOrNull()
            this.plot = s.plot ?: d?.overview
            this.tags = s.genres.ifEmpty { d?.genres?.mapNotNull { it.name } ?: emptyList() }
            this.score = toScore(s.rating) ?: toScore(d?.vote_average)
            this.duration = d?.runtime
            this.actors = actorList
            this.recommendations = s.recs
            addTrailer(trailerOf(d) ?: s.trailer)
        }
    }

    private suspend fun loadSeries(url: String, doc: Document): LoadResponse? {
        val s = parseSite(doc)
        if (s.title.isBlank()) return null

        val tmdbId = findTmdbId(true, s.title, s.year, s.original)
        val d = tmdbId?.let { tmdbDetail(true, it) }

        // Sadece sitede bulunan bölümler
        data class SiteEp(val href: String, val season: Int, val episode: Int, val name: String?)

        val siteEps = doc.select("a[href^=/izle/][data-episode-no]").mapNotNull { a ->
            val href = a.attr("href").trim()
            val m = Regex("-(\\d+)-sezon-(\\d+)-bolum").find(href) ?: return@mapNotNull null
            SiteEp(
                href,
                m.groupValues[1].toInt(),
                m.groupValues[2].toInt(),
                a.selectFirst("p")?.text()?.trim()
            )
        }.distinctBy { it.href }.sortedWith(compareBy({ it.season }, { it.episode }))

        val seasonMaps = HashMap<Int, Map<Int, AdTmdbEpisode>>()
        if (tmdbId != null) {
            for (sn in siteEps.map { it.season }.distinct()) {
                seasonMaps[sn] = tmdbSeason(tmdbId, sn)
            }
        }

        val episodes = siteEps.map { e ->
            val te = seasonMaps[e.season]?.get(e.episode)
            newEpisode(fixUrl(e.href)) {
                this.name = te?.name?.takeIf { !isGenericEpName(it) }
                    ?: e.name?.takeIf { it.isNotBlank() }
                    ?: te?.name
                this.season = e.season
                this.episode = e.episode
                this.posterUrl = te?.still_path?.let { "$img300$it" }
                this.description = te?.overview?.takeIf { it.isNotBlank() }
                this.runTime = te?.runtime
                addDate(te?.air_date)
            }
        }

        val tmdbCast = d?.credits?.cast.orEmpty()
        val actorList: List<ActorData> = if (tmdbCast.isNotEmpty()) {
            tmdbCast.take(20).mapNotNull { c ->
                val n = c.name ?: return@mapNotNull null
                ActorData(
                    Actor(n, c.profile_path?.let { "$img185$it" }),
                    roleString = c.character?.takeIf { it.isNotBlank() }
                )
            }
        } else {
            s.cast.map { ActorData(Actor(it)) }
        }

        return newTvSeriesLoadResponse(s.title, url, TvType.TvSeries, episodes) {
            this.posterUrl = d?.poster_path?.let { "$img500$it" } ?: s.poster
            this.backgroundPosterUrl = d?.backdrop_path?.let { "$img1280$it" } ?: s.backdrop
            this.year = d?.first_air_date?.take(4)?.toIntOrNull() ?: s.year
            this.plot = d?.overview?.takeIf { it.isNotBlank() } ?: s.plot
            this.tags = d?.genres?.mapNotNull { it.name }?.takeIf { it.isNotEmpty() } ?: s.genres
            this.score = toScore(d?.vote_average) ?: toScore(s.rating)
            this.actors = actorList
            this.recommendations = s.recs
            addTrailer(trailerOf(d) ?: s.trailer)
        }
    }

    // ------------------------------------------------------------------
    // LİNKLER (embed bulma -> m3u8 / extractor)
    // ------------------------------------------------------------------
    private fun b64(raw: String): String? = runCatching {
        val s = raw.trim().replace('-', '+').replace('_', '/').trimEnd('=')
        val padded = s + "=".repeat((4 - s.length % 4) % 4)
        String(Base64.decode(padded, Base64.DEFAULT)).trim()
    }.getOrNull()

    // Hem ters çevrilmiş hem düz base64 dener
    private fun decodeEmbed(raw: String): String? {
        val r = raw.trim()
        if (r.startsWith("http")) return r
        if (r.startsWith("//")) return "https:$r"
        val rev = b64(r.reversed())
        if (rev != null && rev.startsWith("http")) return rev
        val plain = b64(r)
        if (plain != null && plain.startsWith("http")) return plain
        return null
    }

    private fun isJunkUrl(u: String): Boolean {
        val l = u.lowercase()
        return l.contains("youtube.com") || l.contains("youtu.be") || l.contains("google") ||
                l.contains("facebook") || l.contains("twitter") || l.contains("t.me/") ||
                l.contains("wp.com") || l.contains("tmdb.org") || l.endsWith(".jpg") ||
                l.endsWith(".png") || l.endsWith(".webp") || l.endsWith(".css") || l.endsWith(".js")
    }

    private fun collectEmbeds(html: String, doc: Document): LinkedHashSet<String> {
        val out = LinkedHashSet<String>()
        val norm = html.replace("\\/", "/").replace("\\u0026", "&").replace("&amp;", "&")

        // 1) Herhangi bir elementin data-* / src özelliklerindeki embed
        for (el in doc.getAllElements()) {
            for (attr in el.attributes()) {
                val k = attr.key.lowercase()
                if (k == "data-embed" || k == "data-src" || k == "data-url" || k == "data-iframe" ||
                    k == "data-player" || k == "data-video" || k == "data-source" || k == "data-link" ||
                    (k == "src" && el.tagName() == "iframe")
                ) {
                    decodeEmbed(attr.value)?.let { if (!isJunkUrl(it)) out.add(it) }
                }
            }
        }

        // 2) HTML / script içinde açık embedplyr adresleri
        Regex("https?://[^\"'\\s<>\\\\]*embedplyr[^\"'\\s<>\\\\]*").findAll(norm)
            .forEach { out.add(it.value) }

        // 3) Script içindeki tırnaklı base64 benzeri dizeler
        var tried = 0
        for (m in Regex("[\"']([A-Za-z0-9+/=_-]{24,})[\"']").findAll(norm)) {
            if (tried++ > 400) break
            decodeEmbed(m.groupValues[1])?.let { if (!isJunkUrl(it)) out.add(it) }
        }

        // 4) JSON içinde embed/iframe/player anahtarları
        Regex("\"(?:embed|embedUrl|embed_url|iframe|player|playerUrl|url|src)\"\\s*:\\s*\"(https?://[^\"]+)\"")
            .findAll(norm).forEach { m ->
                val u = m.groupValues[1]
                if (!isJunkUrl(u) && !u.startsWith(mainUrl)) out.add(u)
            }

        return out
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val res = app.get(data, headers = siteHeaders)
        val html = res.text
        val doc = res.document

        val allEmbeds = collectEmbeds(html, doc)
        val embeds = allEmbeds.filter { it.contains("embedplyr") }.ifEmpty { allEmbeds.toList() }

        val dbg = mutableListOf<String>()
        var found = false
        for (embed in embeds) {
            val ok = try {
                extractEmbed(embed, data, subtitleCallback, callback, dbg)
            } catch (e: Throwable) {
                dbg.add("EMBED $embed ERR ${e.javaClass.simpleName}: ${e.message?.take(120)}")
                false
            }
            if (ok) found = true
        }

        if (!found) {
            // DEBUG: ne bulunduğunu göster ki sorun anlaşılsın
            val iframes = doc.select("iframe").size
            val dataEmbed = doc.select("[data-embed]").size
            val info = "html=${html.length} iframe=$iframes data-embed=$dataEmbed embeds=${embeds.size}"
            val lines = listOf(info) + dbg
            for (l in lines) {
                callback.invoke(
                    newExtractorLink(name, "DEBUG $l", "https://debug.invalid/", ExtractorLinkType.VIDEO) {
                        this.referer = mainUrl
                        this.quality = Qualities.Unknown.value
                    }
                )
            }
            return true
        }
        return found
    }

    private suspend fun extractEmbed(
        embedUrl: String,
        referer: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
        dbg: MutableList<String>
    ): Boolean {
        val resp = app.get(
            embedUrl,
            referer = referer,
            headers = mapOf("User-Agent" to ua)
        )
        val html = resp.text

        val unpacked = runCatching { getAndUnpack(html) }.getOrNull().orEmpty()
        var blob = (unpacked + "\n" + html).replace("\\/", "/").replace("\\", "")

        // atob("...") ile gizlenmiş adresler
        Regex("atob\\([\"']([A-Za-z0-9+/=]+)[\"']\\)").findAll(blob).forEach { m ->
            b64(m.groupValues[1])?.let { blob += "\n$it" }
        }

        // Altyazı (varsa)
        Regex("\\{[^{}]*\"kind\"\\s*:\\s*\"captions\"[^{}]*\\}").findAll(blob).forEach { m ->
            val obj = m.value
            val file = Regex("\"file\"\\s*:\\s*\"([^\"]+)\"").find(obj)?.groupValues?.get(1)
            val label = Regex("\"label\"\\s*:\\s*\"([^\"]+)\"").find(obj)?.groupValues?.get(1) ?: "Türkçe"
            if (file != null) subtitleCallback.invoke(newSubtitleFile(label, file))
        }

        val hdrs = mapOf(
            "Origin" to (Regex("^(https?://[^/]+)").find(embedUrl)?.groupValues?.get(1) ?: "https://embedplyr.xyz"),
            "User-Agent" to ua
        )
        val ref = Regex("^(https?://[^/]+)").find(embedUrl)?.groupValues?.get(1)?.plus("/") ?: embedReferer

        val m3u8s = Regex("https?://[^\"'\\s<>\\\\]+?\\.m3u8[^\"'\\s<>\\\\]*")
            .findAll(blob).map { it.value }.distinct().toList()

        var ok = false
        for (link in m3u8s) {
            val q = Regex("-(\\d{3,4})\\.mp4").find(link)?.groupValues?.get(1)?.toIntOrNull()
                ?: Qualities.Unknown.value
            callback.invoke(
                newExtractorLink(name, name, link, ExtractorLinkType.M3U8) {
                    this.referer = ref
                    this.quality = q
                    this.headers = hdrs
                }
            )
            ok = true
        }

        // mp4 doğrudan dosyalar
        if (!ok) {
            val mp4s = Regex("https?://[^\"'\\s<>\\\\]+?\\.mp4[^\"'\\s<>\\\\]*")
                .findAll(blob).map { it.value }.distinct().toList()
            for (link in mp4s) {
                callback.invoke(
                    newExtractorLink(name, name, link, ExtractorLinkType.VIDEO) {
                        this.referer = ref
                        this.quality = Qualities.Unknown.value
                        this.headers = hdrs
                    }
                )
                ok = true
            }
        }

        // Hiçbiri yoksa CloudStream'in hazır extractor'larına bırak
        if (!ok) {
            ok = runCatching {
                var any = false
                loadExtractor(embedUrl, referer, subtitleCallback) { l -> any = true; callback.invoke(l) }
                any
            }.getOrDefault(false)
        }
        if (!ok) {
            val head = html.replace(Regex("\\s+"), " ").take(250)
            val hints = mutableListOf<String>()
            Regex("(?:fetch|axios\\.get|\\$\\.get|\\$\\.ajax|url)\\s*[(:]\\s*[\"'`]([^\"'`]+)[\"'`]")
                .findAll(blob).take(6).forEach { hints.add(it.groupValues[1]) }
            Regex("[\"']file[\"']\\s*:\\s*[\"']([^\"']+)[\"']")
                .findAll(blob).take(4).forEach { hints.add("file=" + it.groupValues[1]) }
            Regex("<script[^>]+src=[\"']([^\"']+)[\"']")
                .findAll(html).take(4).forEach { hints.add("script=" + it.groupValues[1]) }
            dbg.add("EMBED $embedUrl code=${resp.code} len=${html.length} hints=$hints head=$head")
        }
        return ok
    }
}

// ----------------------------------------------------------------------
// VERİ SINIFLARI (JsonProperty yok; alan adları JSON ile birebir aynı)
// ----------------------------------------------------------------------
data class AdSuggestResp(
    val results: List<AdSuggestItem>? = null
)

data class AdSuggestItem(
    val title: String? = null,
    val slug: String? = null,
    val type: String? = null,
    val year: String? = null,
    val poster: String? = null
)

data class AdTmdbSearch(
    val results: List<AdTmdbSearchItem>? = null
)

data class AdTmdbSearchItem(
    val id: Int? = null,
    val name: String? = null,
    val original_name: String? = null,
    val title: String? = null,
    val original_title: String? = null,
    val first_air_date: String? = null,
    val release_date: String? = null
)

data class AdTmdbDetail(
    val id: Int? = null,
    val name: String? = null,
    val title: String? = null,
    val overview: String? = null,
    val poster_path: String? = null,
    val backdrop_path: String? = null,
    val vote_average: Double? = null,
    val first_air_date: String? = null,
    val release_date: String? = null,
    val runtime: Int? = null,
    val genres: List<AdTmdbGenre>? = null,
    val credits: AdTmdbCredits? = null,
    val videos: AdTmdbVideos? = null
)

data class AdTmdbGenre(
    val id: Int? = null,
    val name: String? = null
)

data class AdTmdbCredits(
    val cast: List<AdTmdbCast>? = null
)

data class AdTmdbCast(
    val name: String? = null,
    val character: String? = null,
    val profile_path: String? = null
)

data class AdTmdbVideos(
    val results: List<AdTmdbVideo>? = null
)

data class AdTmdbVideo(
    val key: String? = null,
    val site: String? = null,
    val type: String? = null
)

data class AdTmdbSeason(
    val episodes: List<AdTmdbEpisode>? = null
)

data class AdTmdbEpisode(
    val episode_number: Int? = null,
    val name: String? = null,
    val overview: String? = null,
    val still_path: String? = null,
    val air_date: String? = null,
    val runtime: Int? = null
)
