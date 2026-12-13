package com.bymesut1

import com.bymesut1.common.DomainAyar

import android.util.Base64
import android.util.Log
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.LoadResponse.Companion.addTrailer
import com.lagradost.cloudstream3.network.CloudflareKiller
import com.lagradost.cloudstream3.utils.*
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.parser.Parser
import java.io.ByteArrayOutputStream
import java.net.URLEncoder
import java.security.MessageDigest
import java.text.Normalizer
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

// ---------------- TMDB veri sınıfları ----------------
data class PzTmdbList(val results: List<PzTmdbItem>? = null)

data class PzTmdbItem(
    val id: Int? = null,
    val title: String? = null,
    val name: String? = null,
    val original_title: String? = null,
    val original_name: String? = null,
    val release_date: String? = null,
    val first_air_date: String? = null
)

data class PzGenre(val name: String? = null)
data class PzCast(val name: String? = null, val character: String? = null, val profile_path: String? = null)
data class PzCredits(val cast: List<PzCast>? = null)
data class PzVideo(val key: String? = null, val site: String? = null, val type: String? = null)
data class PzVideos(val results: List<PzVideo>? = null)

data class PzDetail(
    val overview: String? = null,
    val poster_path: String? = null,
    val backdrop_path: String? = null,
    val genres: List<PzGenre>? = null,
    val runtime: Int? = null,
    val episode_run_time: List<Int>? = null,
    val release_date: String? = null,
    val first_air_date: String? = null,
    val credits: PzCredits? = null,
    val videos: PzVideos? = null
)

data class PzEpisode(
    val episode_number: Int? = null,
    val name: String? = null,
    val overview: String? = null,
    val still_path: String? = null,
    val air_date: String? = null,
    val runtime: Int? = null
)

data class PzSeason(
    val overview: String? = null,
    val poster_path: String? = null,
    val episodes: List<PzEpisode>? = null
)

class Pizle720 : MainAPI() {
    override var mainUrl = DomainAyar.url("Pizle720", "https://720pizle.click")
    override var name = "720pizle"
    override var lang = "tr"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    private val tmdbKey = "000316508321ce461cf81e7c6815eec7"
    private val tmdbApi = "https://api.themoviedb.org/3"
    private val imgBase = "https://image.tmdb.org/t/p"
    private val ua =
        "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
    private val cf by lazy { CloudflareKiller() }

    private fun log(msg: String) {
        try {
            Log.d("Pizle720", msg)
        } catch (_: Throwable) {
        }
    }

    // ---------------- Kategoriler ----------------
    override val mainPage = mainPageOf(
        "/" to "Son Eklenen Filmler",
        "/kategori/dizi/" to "Diziler",
        "/yil/2026/" to "2026 Filmleri",
        "/yil/2025/" to "2025 Filmleri",
        "/yil/2024/" to "2024 Filmleri",
        "/kategori/aile/" to "Aile",
        "/kategori/aksiyon/" to "Aksiyon",
        "/kategori/animasyon/" to "Animasyon",
        "/kategori/belgesel/" to "Belgesel",
        "/kategori/bilim-kurgu/" to "Bilim Kurgu",
        "/kategori/dram/" to "Dram",
        "/kategori/fantastik/" to "Fantastik",
        "/kategori/gerilim/" to "Gerilim",
        "/kategori/gizem/" to "Gizem",
        "/kategori/komedi/" to "Komedi",
        "/kategori/korku/" to "Korku",
        "/kategori/macera/" to "Macera",
        "/kategori/muzik/" to "Müzik",
        "/kategori/romantik/" to "Romantik",
        "/kategori/savas/" to "Savaş",
        "/kategori/suc/" to "Suç",
        "/kategori/tarih/" to "Tarih",
        "/kategori/tv-film/" to "TV Film",
        "/kategori/vahsi-bati/" to "Vahşi Batı"
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val path = request.data
        val url = if (page <= 1) "$mainUrl$path" else "$mainUrl${path.trimEnd('/')}/page/$page/"
        val doc = fetchDoc(url)
        val list = if (doc != null) parseCards(doc) else emptyList()
        log("anasayfa ${request.name} p=$page kart=${list.size}")
        return newHomePageResponse(request.name, list, hasNext = list.isNotEmpty())
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val q = URLEncoder.encode(query, "UTF-8")
        val doc = fetchDoc("$mainUrl/?s=$q") ?: return emptyList()
        return parseCards(doc)
    }

    // ---------------- HTTP ----------------
    private fun headersFor(referer: String?): Map<String, String> {
        val h = HashMap<String, String>()
        h["User-Agent"] = ua
        h["Accept"] = "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"
        h["Accept-Language"] = "tr-TR,tr;q=0.9,en;q=0.8"
        if (referer != null) h["Referer"] = referer
        return h
    }

    private suspend fun fetchText(url: String, referer: String? = null): String? {
        val h = headersFor(referer ?: "$mainUrl/")
        return try {
            val r = app.get(url, headers = h)
            if (r.code == 403 || r.code == 503) {
                app.get(url, headers = h, interceptor = cf).text
            } else if (r.code in 200..299) {
                r.text
            } else {
                log("HTTP ${r.code} $url")
                null
            }
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (e: Exception) {
            log("istek hata ${e.message?.take(80)} $url")
            null
        }
    }

    private suspend fun fetchDoc(url: String, referer: String? = null): Document? =
        fetchText(url, referer)?.let { Jsoup.parse(it, url) }

    // ---------------- Yardımcılar ----------------
    private val yearTail = Regex("""\s*[\(\[]?\s*(19|20)\d{2}\s*[\)\]]?\s*$""")
    private val seasonRe = Regex("""(\d+)\s*\.?\s*sezon|sezon\s*(\d+)""", RegexOption.IGNORE_CASE)
    private val episodeRe = Regex("""(\d+)\s*\.?\s*b[öÖoO]l[üÜuU]m""", RegexOption.IGNORE_CASE)

    private fun cleanTitle(t: String): String = t.replace(yearTail, "").trim()

    private fun isSeriesText(t: String): Boolean =
        seasonRe.containsMatchIn(t) || t.contains("dizi", true)

    private fun isEpisodeLabel(l: String): Boolean =
        episodeRe.containsMatchIn(l) || l.contains("bölüm", true) || l.contains("bolum", true)

    private fun seasonOf(t: String): Int? {
        val m = seasonRe.find(t) ?: return null
        return (m.groupValues[1].ifBlank { m.groupValues[2] }).toIntOrNull()
    }

    private fun seriesBaseName(t: String): String {
        val noYear = cleanTitle(t)
        val m = seasonRe.find(noYear)
        val cut = if (m != null) noYear.substring(0, m.range.first) else noYear
        return cut.trim().trim('-', '–', '—', ':', ' ')
    }

    // /filmlers/slug/2/ -> /filmlers/slug
    private fun normUrl(u: String): String =
        u.replace(Regex("""(/filmlers/[^/]+)/\d+/?$"""), "$1").trimEnd('/')

    private fun norm(s: String): String {
        val n = Normalizer.normalize(s.lowercase().replace('ı', 'i'), Normalizer.Form.NFD)
        return n.replace(Regex("""\p{M}+"""), "").replace(Regex("""[^a-z0-9]"""), "")
    }

    // TMDB araması için ad varyantları: tam ad, parantezsiz ad, parantez içi ad, tire/uzun tire ile bölünmüş parçalar
    private fun nameVariants(s: String): List<String> {
        val out = LinkedHashSet<String>()
        val t = s.trim()
        if (t.length >= 2) out.add(t)
        val noParen = t.replace(Regex("""\s*\([^)]*\)"""), "").trim()
        if (noParen.length >= 2) out.add(noParen)
        Regex("""\(([^)]{2,})\)""").findAll(t).forEach { m ->
            val inner = m.groupValues[1].trim()
            if (inner.length >= 2 && !Regex("""^(19|20)\d{2}$""").matches(inner)) out.add(inner)
        }
        t.split(Regex("""\s*[–—]\s*|\s+-\s+""")).map { it.trim() }.filter { it.length >= 2 }.forEach { out.add(it) }
        return out.toList()
    }

    private fun ytWatch(src: String): String? {
        val id = Regex("""youtube(?:-nocookie)?\.com/embed/([\w-]{6,})""").find(src)?.groupValues?.get(1)
            ?: return null
        return "https://www.youtube.com/watch?v=$id"
    }

    // ---------------- Kart ayrıştırma ----------------
    private fun parseCards(doc: Document): List<SearchResponse> {
        val seen = HashSet<String>()
        val out = ArrayList<SearchResponse>()
        for (box in doc.select("div.movie-box")) {
            val a = box.selectFirst(".poster a[href]") ?: box.selectFirst("a[href]") ?: continue
            val href = fixUrl(a.attr("href"))
            if (!href.contains("/filmlers/")) continue
            if (!seen.add(normUrl(href))) continue

            val rawTitle = (box.selectFirst(".film-ismi a")?.text()
                ?: a.selectFirst("img")?.attr("alt") ?: "").trim()
            if (rawTitle.isBlank()) continue

            val img = box.selectFirst("img")
            val poster = fixUrlNull(
                img?.attr("data-src")?.takeIf { it.isNotBlank() } ?: img?.attr("src")
            )
            val year = Regex("""(19|20)\d{2}""")
                .find(box.selectFirst(".film-yil")?.text() ?: "")?.value?.toIntOrNull()
            val title = cleanTitle(rawTitle).ifBlank { rawTitle }

            if (isSeriesText(rawTitle) || href.contains("-sezon", true)) {
                out.add(newTvSeriesSearchResponse(title, href, TvType.TvSeries) {
                    this.posterUrl = poster
                    this.year = year
                })
            } else {
                out.add(newMovieSearchResponse(title, href, TvType.Movie) {
                    this.posterUrl = poster
                    this.year = year
                })
            }
        }
        return out
    }

    // Sayfadaki kaynak/bölüm düğmeleri: (etiket, sayfa adresi)
    private fun parseSources(doc: Document, pageUrl: String): List<Pair<String, String>> {
        val box = doc.selectFirst(".filmplus_sources .sources") ?: return emptyList()
        val out = ArrayList<Pair<String, String>>()
        for (el in box.children()) {
            if (el.tagName() == "span" && el.hasClass("current_dil")) {
                out.add(Pair(el.text().trim(), pageUrl))
            } else if (el.tagName() == "a" && el.hasClass("post-page-numbers")) {
                val h = el.attr("href")
                if (h.isNotBlank()) out.add(Pair(el.text().trim(), fixUrl(h)))
            }
        }
        return out
    }

    // ---------------- TMDB ----------------
    private suspend fun tmdbFindId(candidates: List<String>, year: Int?, tv: Boolean): Int? {
        val kind = if (tv) "tv" else "movie"
        for (c in candidates) {
            val q = URLEncoder.encode(c, "UTF-8")
            val want = norm(c)
            for (withYear in listOf(true, false)) {
                if (withYear && (year == null || tv)) continue
                try {
                    val y = if (withYear) "&year=$year" else ""
                    val res = app.get("$tmdbApi/search/$kind?api_key=$tmdbKey&language=tr-TR&include_adult=false&query=$q$y")
                        .parsedSafe<PzTmdbList>()?.results.orEmpty()
                    if (res.isEmpty()) continue
                    val exact = res.firstOrNull {
                        norm(it.title ?: it.name ?: "") == want ||
                            norm(it.original_title ?: it.original_name ?: "") == want
                    }
                    val id = (exact ?: res.first()).id
                    if (id != null) return id
                } catch (e: java.util.concurrent.CancellationException) {
                    throw e
                } catch (_: Exception) {
                }
            }
        }
        return null
    }

    private suspend fun tmdbDetail(id: Int, tv: Boolean): PzDetail? {
        val kind = if (tv) "tv" else "movie"
        return try {
            val base = "$tmdbApi/$kind/$id?api_key=$tmdbKey&append_to_response=credits,videos&include_video_language=tr,en,null"
            var d = app.get("$base&language=tr-TR").parsedSafe<PzDetail>()
            if (d != null && d.overview.isNullOrBlank()) {
                val en = app.get("$base&language=en-US").parsedSafe<PzDetail>()
                if (en != null && !en.overview.isNullOrBlank()) d = d.copy(overview = en.overview)
            }
            d
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun tmdbSeason(id: Int, season: Int): PzSeason? = try {
        app.get("$tmdbApi/tv/$id/season/$season?api_key=$tmdbKey&language=tr-TR").parsedSafe<PzSeason>()
    } catch (e: java.util.concurrent.CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private fun castOf(d: PzDetail?, siteActors: List<String>): List<ActorData> {
        val fromTmdb = d?.credits?.cast.orEmpty().take(24).mapNotNull { c ->
            val n = c.name?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            ActorData(
                Actor(n, c.profile_path?.let { "$imgBase/w185$it" }),
                roleString = c.character?.takeIf { it.isNotBlank() }
            )
        }
        return if (fromTmdb.isNotEmpty()) fromTmdb else siteActors.map { ActorData(Actor(it)) }
    }

    private fun trailerOf(siteTrailer: String?, d: PzDetail?): String? {
        if (!siteTrailer.isNullOrBlank()) return siteTrailer
        val v = d?.videos?.results.orEmpty().firstOrNull { it.site == "YouTube" && it.type == "Trailer" }
            ?: d?.videos?.results.orEmpty().firstOrNull { it.site == "YouTube" }
        return v?.key?.let { "https://www.youtube.com/watch?v=$it" }
    }

    // ---------------- Detay ----------------
    override suspend fun load(url: String): LoadResponse? {
        val base = normUrl(url) + "/"
        val doc = fetchDoc(base) ?: return null

        val rawTitle = doc.selectFirst("h1.title-border")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content")
                ?.substringBefore(" - 720p")?.trim()
            ?: return null
        val title = cleanTitle(rawTitle).ifBlank { rawTitle }
        val origName = doc.selectFirst(".bolum-ismi")?.text()?.trim().orEmpty()
        val year = Regex("""\((\d{4})\)""").find(rawTitle)?.groupValues?.get(1)?.toIntOrNull()
            ?: Regex("""(19|20)\d{2}""").findAll(rawTitle).lastOrNull()?.value?.toIntOrNull()

        val sitePoster = fixUrlNull(
            doc.selectFirst(".film-afis img")?.attr("src")
                ?: doc.selectFirst("meta[property=og:image]")?.attr("content")
        )
        val sitePlot = doc.selectFirst("#film-aciklama")?.text()?.trim()?.takeIf { it.isNotBlank() }
        val siteGenres = doc.select("#listelements .elements a").map { it.text().trim() }
            .filter { it.isNotBlank() }
        val siteActors = doc.select(".list-item").firstOrNull { it.text().contains("Oyuncular") }
            ?.select("a")?.map { it.text().trim() }?.filter { it.isNotBlank() }.orEmpty()
        val siteTrailer = doc.selectFirst("iframe.trailer-video")?.attr("src")?.let { ytWatch(it) }
        val siteBackdrop = doc.selectFirst(".gallery-item a")?.attr("href")
            ?.takeIf { it.contains("image.tmdb.org") }
        val recs = parseCards(doc).filter { normUrl(it.url) != base.trimEnd('/') }

        val sources = parseSources(doc, base)
        val isSeries = isSeriesText(rawTitle) ||
            sources.any { isEpisodeLabel(it.first) } ||
            siteGenres.any { it.equals("Dizi", true) }

        // ---------- DİZİ ----------
        if (isSeries) {
            val seriesName = seriesBaseName(rawTitle).ifBlank { title }
            val seasonNum = seasonOf(rawTitle) ?: 1
            val cands = ArrayList<String>()
            nameVariants(seriesName).forEach { if (!cands.contains(it)) cands.add(it) }
            if (origName.isNotBlank()) {
                nameVariants(seriesBaseName(origName)).forEach { if (!cands.contains(it)) cands.add(it) }
            }
            val tmdbId = tmdbFindId(cands, null, true)
            val det = if (tmdbId != null) tmdbDetail(tmdbId, true) else null
            val season = if (tmdbId != null) tmdbSeason(tmdbId, seasonNum) else null
            val epInfo = HashMap<Int, PzEpisode>()
            season?.episodes.orEmpty().forEach { e ->
                val n = e.episode_number
                if (n != null) epInfo[n] = e
            }

            val list = if (sources.isNotEmpty()) sources else listOf(Pair("1.BÖLÜM", base))
            val episodes = ArrayList<Episode>()
            list.forEachIndexed { idx, (label, epUrl) ->
                val epNo = episodeRe.find(label)?.groupValues?.get(1)?.toIntOrNull()
                    ?: Regex("""\d+""").find(label)?.value?.toIntOrNull()
                    ?: (idx + 1)
                val info = epInfo[epNo]
                episodes.add(newEpisode(epUrl) {
                    this.season = seasonNum
                    this.episode = epNo
                    this.name = info?.name?.takeIf { it.isNotBlank() } ?: "$epNo. Bölüm"
                    this.description = info?.overview?.takeIf { it.isNotBlank() }
                    this.posterUrl = info?.still_path?.let { "$imgBase/w300$it" }
                    this.runTime = info?.runtime
                    addDate(info?.air_date)
                })
            }
            episodes.sortBy { it.episode }

            val plot = det?.overview?.trim()?.takeIf { it.isNotBlank() }
                ?: season?.overview?.trim()?.takeIf { it.isNotBlank() }
                ?: sitePlot
            val poster = season?.poster_path?.let { "$imgBase/w500$it" }
                ?: det?.poster_path?.let { "$imgBase/w500$it" }
                ?: sitePoster
            val genres = det?.genres.orEmpty().mapNotNull { it.name }.ifEmpty { siteGenres }
            val trailer = trailerOf(siteTrailer, det)

            return newTvSeriesLoadResponse(title, base, TvType.TvSeries, episodes) {
                this.posterUrl = poster
                this.backgroundPosterUrl = det?.backdrop_path?.let { "$imgBase/original$it" } ?: siteBackdrop
                this.year = year ?: det?.first_air_date?.take(4)?.toIntOrNull()
                this.plot = plot
                this.tags = genres
                this.actors = castOf(det, siteActors)
                this.recommendations = recs
                this.seasonNames = listOf(SeasonData(seasonNum, "$seasonNum. Sezon"))
                this.duration = det?.episode_run_time?.firstOrNull()
                if (!trailer.isNullOrBlank()) addTrailer(trailer)
            }
        }

        // ---------- FİLM ----------
        val cands = ArrayList<String>()
        if (origName.isNotBlank()) cands.add(origName)
        nameVariants(title).forEach { if (!cands.contains(it)) cands.add(it) }

        val tmdbId = tmdbFindId(cands, year, false)
        val det = if (tmdbId != null) tmdbDetail(tmdbId, false) else null
        val plot = det?.overview?.trim()?.takeIf { it.isNotBlank() } ?: sitePlot
        val genres = det?.genres.orEmpty().mapNotNull { it.name }.ifEmpty { siteGenres }
        val trailer = trailerOf(siteTrailer, det)

        return newMovieLoadResponse(title, base, TvType.Movie, base) {
            this.posterUrl = det?.poster_path?.let { "$imgBase/w500$it" } ?: sitePoster
            this.backgroundPosterUrl = det?.backdrop_path?.let { "$imgBase/original$it" } ?: siteBackdrop
            this.year = year ?: det?.release_date?.take(4)?.toIntOrNull()
            this.plot = plot
            this.tags = genres
            this.duration = det?.runtime
            this.actors = castOf(det, siteActors)
            this.recommendations = recs
            if (!trailer.isNullOrBlank()) addTrailer(trailer)
        }
    }

    // ---------------- Linkler ----------------
    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val doc = fetchDoc(data) ?: return false

        // Bu sayfa + (film ise) diğer dil sayfaları (TR Dublaj / Altyazılı). Bölüm sayfaları atlanır.
        val targets = ArrayList<Pair<String, String>>()
        val sources = parseSources(doc, data)
        val current = sources.firstOrNull { it.second == data }?.first.orEmpty()
        targets.add(Pair(current, data))
        for ((label, href) in sources) {
            if (href == data || isEpisodeLabel(label)) continue
            if (targets.none { it.second == href }) targets.add(Pair(label, href))
        }

        var found = false
        val seen = HashSet<String>()
        for ((label, pageUrl) in targets) {
            val d = if (pageUrl == data) doc else fetchDoc(pageUrl) ?: continue
            val labelName = if (label.isBlank() || isEpisodeLabel(label)) "" else label
            val frames = d.select(".video-container iframe[src], .filmalani iframe[src]")
                .map { fixUrl(it.attr("src")) }
                .filter { !it.contains("facebook.com") && !it.contains("youtube") && !it.contains("twitter") }
            for (f in frames) {
                if (!seen.add(f)) continue
                try {
                    if (resolveBePlayer(f, pageUrl, labelName, callback)) {
                        found = true
                    } else if (loadExtractor(f, pageUrl, subtitleCallback, callback)) {
                        found = true
                    }
                } catch (e: java.util.concurrent.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log("embed hata ${e.message?.take(80)} $f")
                }
            }
        }
        return found
    }

    // hotstream.club (beHLS) oynatıcısı: sayfadaki şifreli ayar -> AES çöz -> video_location (HLS)
    private suspend fun resolveBePlayer(
        embedUrl: String,
        pageUrl: String,
        label: String,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val eh = headersFor(pageUrl)
        var er = try {
            app.get(embedUrl, headers = eh)
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (e: Exception) {
            log("embed hata ${e.message?.take(60)}")
            return false
        }
        if (er.code == 403 || er.code == 503) {
            er = try {
                app.get(embedUrl, headers = eh, interceptor = cf)
            } catch (e: java.util.concurrent.CancellationException) {
                throw e
            } catch (e: Exception) {
                return false
            }
        }
        if (er.code !in 200..299) {
            log("embed kod=${er.code}")
            return false
        }
        val html = er.text
        // Oynatıcı oturum çerezi (PHPSESSID) veriyor; liste/segment adresleri buna bağlı olabilir
        val cookieStr = er.cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }
        log("embed çerez: ${er.cookies.keys}")
        val raw = Regex("""id="be-player-config"[^>]*data-config="([^"]+)"""")
            .find(html)?.groupValues?.get(1) ?: return false

        val cfg = JSONObject(Parser.unescapeEntities(raw, true))
        val videoId = cfg.optString("videoId")
        val settings = cfg.optString("settings")
        if (videoId.isBlank() || settings.isBlank()) return false

        val plain = decryptBe(videoId, settings) ?: return false
        val loc = JSONObject(plain).optString("video_location")
        if (loc.isBlank()) return false
        log("be-player video: ${loc.take(70)}")

        val hdr = HashMap<String, String>()
        hdr["Referer"] = embedUrl
        hdr["Origin"] = "https://" + embedUrl.substringAfter("://").substringBefore("/")
        hdr["User-Agent"] = ua
        hdr["Accept"] = "*/*"
        if (cookieStr.isNotBlank()) hdr["Cookie"] = cookieStr

        // Ana liste (/list/...) tek kullanımlık olabiliyor: BİR KEZ biz okuyup içindeki video listelerini (/m3u/...)
        // doğrudan oynatıcıya veriyoruz. Böylece oynatıcı/önizleme aynı ana listeyi tekrar çekip 404 almaz.
        val variants = ArrayList<Pair<String, Int>>()
        var masterText = ""
        try {
            val r = app.get(loc, headers = hdr)
            masterText = r.text
            log("master kod=${r.code} len=${masterText.length}")
            if (r.code != 200) log("master gövde: ${masterText.replace("\n", " ").take(160)}")
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (e: Exception) {
            log("master hata ${e.message?.take(60)}")
        }
        if (masterText.contains("#EXT-X-STREAM-INF")) {
            val lines = masterText.lines().map { it.trim() }
            for (i in lines.indices) {
                if (!lines[i].startsWith("#EXT-X-STREAM-INF")) continue
                val h = Regex("""RESOLUTION=\d+x(\d+)""").find(lines[i])?.groupValues?.get(1)?.toIntOrNull()
                val u = lines.drop(i + 1).firstOrNull { it.isNotBlank() && !it.startsWith("#") } ?: continue
                val abs = if (u.startsWith("http")) u else try {
                    java.net.URI(loc).resolve(u).toString()
                } catch (_: Exception) {
                    continue
                }
                variants.add(Pair(abs, h ?: Qualities.Unknown.value))
            }
        }
        log("varyant sayısı=${variants.size}")

        val linkName = if (label.isBlank()) name else "$name - $label"
        if (variants.isNotEmpty()) {
            for ((vu, q) in variants.distinctBy { it.first }) {
                val qn = if (q > 0) " ${q}p" else ""
                callback(
                    newExtractorLink(name, "$linkName$qn", vu, ExtractorLinkType.M3U8) {
                        this.referer = embedUrl
                        this.quality = q
                        this.headers = hdr
                    }
                )
            }
        } else {
            // Ana liste okunamadıysa eski yöntem: ana liste adresini olduğu gibi ver
            callback(
                newExtractorLink(name, linkName, loc, ExtractorLinkType.M3U8) {
                    this.referer = embedUrl
                    this.quality = Qualities.Unknown.value
                    this.headers = hdr
                }
            )
        }
        return true
    }

    // CryptoJS (OpenSSL uyumlu) AES-256-CBC: parola = videoId, tuz = s, iv = iv
    private fun decryptBe(videoId: String, settingsJson: String): String? {
        return try {
            val j = JSONObject(settingsJson)
            val salt = hex(j.getString("s"))
            val iv = hex(j.getString("iv"))
            val ct = Base64.decode(j.getString("ct"), Base64.DEFAULT)

            val pass = videoId.toByteArray(Charsets.UTF_8)
            val md = MessageDigest.getInstance("MD5")
            val buf = ByteArrayOutputStream()
            var prev = ByteArray(0)
            while (buf.size() < 32) {
                md.reset()
                md.update(prev)
                md.update(pass)
                md.update(salt)
                prev = md.digest()
                buf.write(prev)
            }
            val key = buf.toByteArray().copyOf(32)

            val c = Cipher.getInstance("AES/CBC/PKCS5Padding")
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
            String(c.doFinal(ct), Charsets.UTF_8)
        } catch (e: Exception) {
            log("çözme hatası ${e.message?.take(60)}")
            null
        }
    }

    private fun hex(s: String): ByteArray {
        val out = ByteArray(s.length / 2)
        for (i in out.indices) {
            out[i] = s.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return out
    }
}
