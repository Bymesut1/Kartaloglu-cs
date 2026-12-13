package com.bymesut1

import com.bymesut1.common.DomainAyar

import android.util.Base64
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.LoadResponse.Companion.addTrailer
import com.lagradost.cloudstream3.utils.*
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.random.Random

class HDFilmizle : MainAPI() {
    override var mainUrl = DomainAyar.url("HDFilmizle", "https://www.hdfilmizle.ink")
    override var name = "HDFilmizle"
    override var lang = "tr"
    override val hasMainPage = true
    override val hasQuickSearch = false
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    private val tmdbKey = "000316508321ce461cf81e7c6815eec7"
    private val tmdbDetailExtra =
        "&language=tr-TR&append_to_response=credits,videos&include_video_language=tr,en,null"

    private val ua =
        "Mozilla/5.0 (Linux; Android 13; 21081111RG Build/TP1A.220624.014; wv) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Version/4.0 Chrome/158.0.8127.92 Mobile Safari/537.36"

    private val siteHeaders: Map<String, String>
        get() = mapOf(
            "User-Agent" to ua,
            "Accept-Language" to "tr-TR,tr;q=0.9,en-US;q=0.8,en;q=0.7",
            "Referer" to "$mainUrl/"
        )

    override val mainPage = mainPageOf(
        "$mainUrl/film/" to "Filmler",
        "$mainUrl/turkce-dublaj-filmler/" to "Türkçe Dublaj Filmler",
        "$mainUrl/turkce-altyazili-filmler/" to "Türkçe Altyazılı Filmler",
        "$mainUrl/yerli-filmler/" to "Yerli Filmler",
        "$mainUrl/dizi/" to "Diziler",
        "$mainUrl/turkce-dublaj-diziler/" to "Türkçe Dublaj Diziler",
        "$mainUrl/turkce-altyazili-diziler/" to "Türkçe Altyazılı Diziler",
        "$mainUrl/yerli-diziler-izle/" to "Yerli Diziler",
        "$mainUrl/tur/aile/" to "Aile",
        "$mainUrl/tur/aksiyon/" to "Aksiyon",
        "$mainUrl/tur/animasyon/" to "Animasyon",
        "$mainUrl/tur/belgesel/" to "Belgesel",
        "$mainUrl/tur/bilim-kurgu/" to "Bilim-Kurgu",
        "$mainUrl/tur/biyografi/" to "Biyografi",
        "$mainUrl/tur/dini/" to "Dini",
        "$mainUrl/tur/dram/" to "Dram",
        "$mainUrl/tur/fantastik/" to "Fantastik",
        "$mainUrl/tur/genclik/" to "Gençlik",
        "$mainUrl/tur/gerilim/" to "Gerilim",
        "$mainUrl/tur/gizem/" to "Gizem",
        "$mainUrl/tur/komedi/" to "Komedi",
        "$mainUrl/tur/korku/" to "Korku",
        "$mainUrl/tur/macera/" to "Macera",
        "$mainUrl/tur/mini-dizi/" to "Mini Dizi",
        "$mainUrl/tur/muzik/" to "Müzik",
        "$mainUrl/tur/program/" to "Program",
        "$mainUrl/tur/romantik/" to "Romantik",
        "$mainUrl/tur/savas/" to "Savaş",
        "$mainUrl/tur/suc/" to "Suç",
        "$mainUrl/tur/tarih/" to "Tarih",
        "$mainUrl/tur/western/" to "Western"
    )

    // ───────────────────────── Ana sayfa / Arama ─────────────────────────

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val url = if (page <= 1) request.data else "${request.data}page/$page/"
        val doc = app.get(url, headers = siteHeaders).document
        val items = doc.select("article.item.dortlu")
            .mapNotNull { it.toSearchResult() }
            .distinctBy { it.url }
        return newHomePageResponse(request.name, items, hasNext = items.isNotEmpty())
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val q = URLEncoder.encode(query, "UTF-8")
        val doc = app.get("$mainUrl/?s=$q", headers = siteHeaders).document
        return doc.select("article.item.dortlu")
            .mapNotNull { it.toSearchResult() }
            .distinctBy { it.url }
    }

    private fun imgUrl(img: Element): String? {
        for (attr in listOf("data-src", "data-lazy-src", "src")) {
            val raw: String = img.attr(attr)
            if (raw.isNotBlank() && !raw.startsWith("data:")) {
                return fixUrlNull(raw)
            }
        }
        return null
    }

    private fun Element.toSearchResult(): SearchResponse? {
        val a: Element = this.selectFirst(".poster a[href]")
            ?: this.selectFirst("a[href]")
            ?: return null
        val href = fixUrl(a.attr("href"))
        val isSeries = href.contains("/dizi/")
        val isMovie = href.contains("/film/")
        if (!isSeries && !isMovie) return null

        val h2Text: String? = this.selectFirst(".poster h2")?.text()
            ?: this.selectFirst("h2")?.text()
        val title: String = (h2Text ?: a.attr("aria-label").substringBefore(" - ")).trim()
        if (title.isBlank()) return null

        val imgEl: Element? = this.selectFirst(".poster img") ?: this.selectFirst("img")
        val poster: String? = if (imgEl != null) imgUrl(imgEl) else null

        return if (isSeries) {
            newTvSeriesSearchResponse(title, href, TvType.TvSeries) { this.posterUrl = poster }
        } else {
            newMovieSearchResponse(title, href, TvType.Movie) { this.posterUrl = poster }
        }
    }

    // ───────────────────────── TMDB yardımcıları ─────────────────────────

    private suspend fun tmdbGet(path: String, extra: String = ""): JSONObject? {
        return try {
            val text = app.get("https://api.themoviedb.org/3$path?api_key=$tmdbKey$extra").text
            JSONObject(text)
        } catch (e: Exception) {
            null
        }
    }

    private fun tmdbImg(path: String?, size: String): String? {
        if (path.isNullOrBlank() || path == "null") return null
        return "https://image.tmdb.org/t/p/$size$path"
    }

    private suspend fun findTmdbId(
        isTv: Boolean,
        imdbId: String?,
        title: String,
        original: String?,
        year: Int?
    ): Int? {
        if (!imdbId.isNullOrBlank()) {
            val r = tmdbGet("/find/$imdbId", "&external_source=imdb_id")
            val arr = r?.optJSONArray(if (isTv) "tv_results" else "movie_results")
            if (arr != null && arr.length() > 0) {
                val id = arr.getJSONObject(0).optInt("id")
                if (id > 0) return id
            }
        }
        for (q in listOfNotNull(original, title).filter { it.isNotBlank() }.distinct()) {
            val enc = URLEncoder.encode(q, "UTF-8")
            val yearParam = when {
                year == null -> ""
                isTv -> "&first_air_date_year=$year"
                else -> "&year=$year"
            }
            val r = tmdbGet(if (isTv) "/search/tv" else "/search/movie", "&query=$enc$yearParam")
            val arr = r?.optJSONArray("results")
            if (arr != null && arr.length() > 0) {
                val id = arr.getJSONObject(0).optInt("id")
                if (id > 0) return id
            }
        }
        return null
    }

    private fun parseActors(d: JSONObject?): List<ActorData> {
        val cast = d?.optJSONObject("credits")?.optJSONArray("cast") ?: return emptyList()
        val out = mutableListOf<ActorData>()
        for (i in 0 until minOf(cast.length(), 25)) {
            val c = cast.getJSONObject(i)
            val n = c.optString("name")
            if (n.isBlank() || n == "null") continue
            val img = tmdbImg(c.optString("profile_path"), "w185")
            val role = c.optString("character").takeIf { it.isNotBlank() && it != "null" }
            out.add(ActorData(Actor(n, img), roleString = role))
        }
        return out
    }

    private fun parseGenres(d: JSONObject?): List<String> {
        val arr = d?.optJSONArray("genres") ?: return emptyList()
        val out = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            val n = arr.getJSONObject(i).optString("name")
            if (n.isNotBlank()) out.add(n)
        }
        return out
    }

    private fun trailerOf(d: JSONObject?): String? {
        val arr = d?.optJSONObject("videos")?.optJSONArray("results") ?: return null
        var fallback: String? = null
        for (i in 0 until arr.length()) {
            val v = arr.getJSONObject(i)
            if (v.optString("site") != "YouTube") continue
            val link = "https://www.youtube.com/watch?v=${v.optString("key")}"
            if (v.optString("type") == "Trailer") return link
            if (fallback == null) fallback = link
        }
        return fallback
    }

    private data class EpInfo(
        val name: String?,
        val overview: String?,
        val still: String?,
        val air: String?
    )

    private suspend fun loadSeason(tvId: Int, season: Int): Map<Int, EpInfo> {
        val result = mutableMapOf<Int, EpInfo>()
        val generic = Regex("^\\d+\\.\\s*B(ö|o)l(ü|u)m$", RegexOption.IGNORE_CASE)
        for (lng in listOf("en-US", "tr-TR")) {
            val arr = tmdbGet("/tv/$tvId/season/$season", "&language=$lng")
                ?.optJSONArray("episodes") ?: continue
            for (i in 0 until arr.length()) {
                val e = arr.getJSONObject(i)
                val n = e.optInt("episode_number", -1)
                if (n < 0) continue
                val old = result[n]
                fun s(key: String): String? =
                    e.optString(key).takeIf { it.isNotBlank() && it != "null" }

                val newName = s("name")?.takeUnless { generic.matches(it) && old?.name != null }
                result[n] = EpInfo(
                    name = newName ?: old?.name,
                    overview = s("overview") ?: old?.overview,
                    still = s("still_path") ?: old?.still,
                    air = s("air_date") ?: old?.air
                )
            }
        }
        return result
    }

    private fun parseDate(s: String?): Long? {
        if (s.isNullOrBlank()) return null
        return try {
            SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(s)?.time
        } catch (e: Exception) {
            null
        }
    }

    // ───────────────────────── Site yardımcıları ─────────────────────────

    private fun fieldValue(doc: Document, label: String): String? {
        for (row in doc.select(".custom_fields")) {
            val v: String? = row.selectFirst(".variante")?.text()
            if (v != null && v.trim() == label) {
                val t: String? = row.selectFirst(".valor")?.text()
                if (t != null && t.isNotBlank()) return t.trim()
            }
        }
        return null
    }

    private fun fieldLinks(doc: Document, label: String): List<String> {
        for (row in doc.select(".custom_fields")) {
            val v: String? = row.selectFirst(".variante")?.text()
            if (v != null && v.trim() == label) {
                return row.select(".valor a").map { it.text().trim() }.filter { it.isNotBlank() }
            }
        }
        return emptyList()
    }

    private data class SiteEp(val season: Int, val episode: Int, val url: String)

    private fun parseSiteEpisodes(doc: Document): List<SiteEp> {
        val list = mutableListOf<SiteEp>()
        var idx = 0
        for (se in doc.select("#seasons .se-c")) {
            idx++
            val seTitle: String = se.selectFirst(".se-q .title")?.text().orEmpty()
            val seasonNo: Int = se.selectFirst(".se-t")?.text()?.trim()?.toIntOrNull()
                ?: Regex("(\\d+)").find(seTitle)?.value?.toIntOrNull()
                ?: idx
            var counter = 0
            for (li in se.select("ul.episodios li")) {
                val a: Element = li.selectFirst(".episodiotitle a[href]")
                    ?: li.selectFirst("a[href]")
                    ?: continue
                counter++
                val epUrl = fixUrl(a.attr("href"))
                val byHref = Regex("(\\d+)-sezon-(\\d+)-bolum").find(epUrl)
                val byText = Regex("(\\d+)\\.\\s*Sezon\\s*(\\d+)\\.\\s*B", RegexOption.IGNORE_CASE)
                    .find(a.text())
                val s = byHref?.groupValues?.get(1)?.toIntOrNull()
                    ?: byText?.groupValues?.get(1)?.toIntOrNull()
                    ?: seasonNo
                val e = byHref?.groupValues?.get(2)?.toIntOrNull()
                    ?: byText?.groupValues?.get(2)?.toIntOrNull()
                    ?: counter
                list.add(SiteEp(s, e, epUrl))
            }
        }
        return list.distinctBy { it.url }.sortedWith(compareBy({ it.season }, { it.episode }))
    }

    // ───────────────────────── Detay sayfası ─────────────────────────

    override suspend fun load(url: String): LoadResponse? {
        val doc = app.get(url, headers = siteHeaders).document
        val isSeries = url.contains("/dizi/")

        val rawTitle: String = doc.selectFirst("h1")?.text().orEmpty()
        val title = rawTitle.replace(Regex("(?i)\\s+(filmi\\s+|dizisi\\s+)?izle.*$"), "").trim()
        if (title.isBlank()) return null

        val siteYear: Int? = Regex("\\((\\d{4})\\)").find(rawTitle)?.groupValues?.get(1)?.toIntOrNull()
            ?: doc.selectFirst("h1 a[href*=/yil/]")?.text()?.trim()?.toIntOrNull()
        val sitePoster: String? = doc.selectFirst("meta[property=og:image]")?.attr("content")
        val sitePlot: String? = doc.selectFirst(".wp-content p")?.text()?.trim()
            ?: doc.selectFirst("meta[property=og:description]")?.attr("content")
        val imdbId: String? = doc.selectFirst("a[data-id^=tt]")?.attr("data-id")
        val original = fieldValue(doc, "Orjinal Adı")
        val siteActors = fieldLinks(doc, "Oyuncular").map { ActorData(Actor(it)) }

        if (!isSeries) {
            val tmdbId = findTmdbId(false, imdbId, title, original, siteYear)
            val d: JSONObject? = if (tmdbId != null) tmdbGet("/movie/$tmdbId", tmdbDetailExtra) else null
            val tmdbActors = parseActors(d)
            val runtime = d?.optInt("runtime", 0)?.takeIf { it > 0 }
            val tmdbYear = d?.optString("release_date")?.take(4)?.toIntOrNull()
            val tmdbPlot = d?.optString("overview")?.takeIf { it.isNotBlank() && it != "null" }
            val trailer = trailerOf(d)
            val tmdbPoster = tmdbImg(d?.optString("poster_path"), "w500")
            val tmdbBack = tmdbImg(d?.optString("backdrop_path"), "w1280")
            val genres = parseGenres(d)

            return newMovieLoadResponse(title, url, TvType.Movie, url) {
                this.posterUrl = tmdbPoster ?: sitePoster
                this.backgroundPosterUrl = tmdbBack
                this.year = tmdbYear ?: siteYear
                this.plot = tmdbPlot ?: sitePlot
                this.tags = genres
                this.duration = runtime
                this.actors = if (tmdbActors.isNotEmpty()) tmdbActors else siteActors
                if (trailer != null) addTrailer(trailer)
            }
        }

        // ── Dizi: bölümler sitede olanlar, bilgiler TMDB'den ──
        val siteEpisodes = parseSiteEpisodes(doc)
        val tmdbId = findTmdbId(true, imdbId, title, original, siteYear)
        val d: JSONObject? = if (tmdbId != null) tmdbGet("/tv/$tmdbId", tmdbDetailExtra) else null

        val seasonInfo = mutableMapOf<Int, Map<Int, EpInfo>>()
        if (tmdbId != null) {
            for (s in siteEpisodes.map { it.season }.distinct()) {
                seasonInfo[s] = loadSeason(tmdbId, s)
            }
        }

        val episodes = siteEpisodes.map { se ->
            val info = seasonInfo[se.season]?.get(se.episode)
            newEpisode(se.url) {
                this.name = info?.name ?: "${se.episode}. Bölüm"
                this.season = se.season
                this.episode = se.episode
                this.posterUrl = tmdbImg(info?.still, "w500")
                this.description = info?.overview
                this.date = parseDate(info?.air)
            }
        }

        val tmdbActors = parseActors(d)
        val tmdbYear = d?.optString("first_air_date")?.take(4)?.toIntOrNull()
        val tmdbPlot = d?.optString("overview")?.takeIf { it.isNotBlank() && it != "null" }
        val trailer = trailerOf(d)
        val tmdbPoster = tmdbImg(d?.optString("poster_path"), "w500")
        val tmdbBack = tmdbImg(d?.optString("backdrop_path"), "w1280")
        val genres = parseGenres(d)

        return newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodes) {
            this.posterUrl = tmdbPoster ?: sitePoster
            this.backgroundPosterUrl = tmdbBack
            this.year = tmdbYear ?: siteYear
            this.plot = tmdbPlot ?: sitePlot
            this.tags = genres
            this.actors = if (tmdbActors.isNotEmpty()) tmdbActors else siteActors
            if (trailer != null) addTrailer(trailer)
        }
    }

    // ───────────────────────── Video linkleri ─────────────────────────

    private suspend fun fetchNonce(): String {
        return try {
            val t = app.get(
                "$mainUrl/wp-admin/admin-ajax.php?action=dt_refresh_nonces",
                headers = siteHeaders
            ).text
            JSONObject(t).optString("video")
        } catch (e: Exception) {
            ""
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val page = app.get(data, headers = siteHeaders)
        val doc = page.document
        val html = page.text

        var nonce: String = doc.selectFirst("#playex")?.attr("data-nonce").orEmpty()
        if (nonce.isBlank()) {
            nonce = Regex("\"nonce\":\"([a-f0-9]+)\"").find(html)?.groupValues?.get(1).orEmpty()
        }
        if (nonce.isBlank()) nonce = fetchNonce()

        val partKey: String = doc.selectFirst("#fimcnt")?.attr("data-part-key").orEmpty()
        val sources = doc.select("a.options[data-post-id][data-player-name]")
            .map { it.attr("data-post-id") to it.attr("data-player-name") }
            .distinct()
            .toMutableList()
        if (sources.isEmpty()) {
            val pid: String = doc.selectFirst("#fimcnt")?.attr("data-post-id").orEmpty()
            if (pid.isNotBlank()) sources.add(pid to "SetPlay")
        }

        var found = false
        for ((postId, playerName) in sources) {
            try {
                val resp = app.post(
                    "$mainUrl/wp-admin/admin-ajax.php",
                    data = mapOf(
                        "action" to "get_video_url",
                        "nonce" to nonce,
                        "post_id" to postId,
                        "player_name" to playerName,
                        "part_key" to partKey
                    ),
                    headers = siteHeaders + mapOf(
                        "Referer" to data,
                        "Origin" to mainUrl,
                        "X-Requested-With" to "XMLHttpRequest"
                    )
                ).text
                val embed: String = JSONObject(resp).optJSONObject("data")?.optString("url").orEmpty()
                if (embed.isBlank()) continue
                if (resolveEmbed(embed, subtitleCallback, callback)) found = true
            } catch (e: Exception) {
                // sıradaki kaynağa geç
            }
        }
        return found
    }

    private suspend fun resolveEmbed(
        embedUrl: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val firstHtml = app.get(
            embedUrl,
            headers = mapOf("User-Agent" to ua, "Referer" to "$mainUrl/")
        ).text

        val fastUrl: String
        val fastHtml: String
        if (firstHtml.contains("window.FSP")) {
            fastUrl = embedUrl
            fastHtml = firstHtml
        } else {
            val decoded = decodeCerceve(firstHtml)
                ?: Regex("https://[A-Za-z0-9.\\-]+/video/[A-Za-z0-9]+").find(firstHtml)?.value
                ?: return false
            fastUrl = decoded
            val setOrigin = Regex("^(https?://[^/]+)").find(embedUrl)?.groupValues?.get(1)
                ?: "https://setplay.sbs"
            fastHtml = app.get(
                fastUrl,
                headers = mapOf("User-Agent" to ua, "Referer" to "$setOrigin/")
            ).text
        }

        val origin = Regex("^(https?://[^/]+)").find(fastUrl)?.groupValues?.get(1)
            ?: "https://fastplay.mom"

        val sp = Regex("\"sp\"\\s*:\\s*\"([^\"]*)\"").find(fastHtml)?.groupValues?.get(1).orEmpty()
        val spT = Regex("\"spT\"\\s*:\\s*(\\d+)").find(fastHtml)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        val stream = Regex("stream:\\s*\"([^\"]+)\"").find(fastHtml)?.groupValues?.get(1)
            ?.replace("\\/", "/") ?: return false
        val streamUrl = if (stream.startsWith("http")) stream else origin + stream

        val streamHeaders = mapOf(
            "User-Agent" to ua,
            "Accept" to "*/*",
            "Referer" to fastUrl,
            "Origin" to origin,
            "X-Sp" to makeXsp(sp, spT)
        )

        callback(
            newExtractorLink(
                source = name,
                name = "$name SetPlay",
                url = streamUrl,
                type = ExtractorLinkType.M3U8
            ) {
                this.referer = fastUrl
                this.quality = Qualities.Unknown.value
                this.headers = streamHeaders
            }
        )

        // Altyazılar (zorunlu/forced olmayanlar)
        val tIdx = fastHtml.indexOf("tracks:")
        if (tIdx >= 0) {
            val arrText = sliceJsonArray(fastHtml, fastHtml.indexOf('[', tIdx))
            if (arrText != null) {
                try {
                    val arr = JSONArray(arrText)
                    for (i in 0 until arr.length()) {
                        val t = arr.getJSONObject(i)
                        if (t.optString("kind") != "captions") continue
                        if (t.optBoolean("forced", false)) continue
                        val file = t.optString("file")
                        if (file.isBlank()) continue
                        val label = t.optString("label").ifBlank { t.optString("lang") }
                        subtitleCallback(
                            newSubtitleFile(label, file) {
                                this.headers = mapOf("Origin" to origin, "Referer" to "$origin/")
                            }
                        )
                    }
                } catch (e: Exception) {
                    // altyazı okunamadı, video yine çalışır
                }
            }
        }
        return true
    }

    /** setplay sayfasındaki SPG.cerceve("b2","<veri>","<anahtar>") -> XOR ile fastplay adresi */
    private fun decodeCerceve(html: String): String? {
        val m = Regex("""SPG\.cerceve\(\s*"[^"]*"\s*,\s*"([^"]+)"\s*,\s*"([^"]+)"\s*\)""").find(html)
            ?: return null
        return try {
            val a = Base64.decode(m.groupValues[1].replace("\\/", "/"), Base64.DEFAULT)
            val b = Base64.decode(m.groupValues[2].replace("\\/", "/"), Base64.DEFAULT)
            val sb = StringBuilder()
            for (i in a.indices) {
                sb.append(((a[i].toInt() xor b[i % b.size].toInt()) and 0xFF).toChar())
            }
            sb.toString().split("|").firstOrNull()?.takeIf { it.startsWith("http") }
        } catch (e: Exception) {
            null
        }
    }

    /** Oynatıcının her manifest isteğine eklediği X-Sp başlığı: n.rastgele.fnv1a(sp|n|rastgele) */
    private fun makeXsp(sp: String, spT: Long): String {
        val r = Random.nextLong(0L, 2176782336L).toString(36)
        val n = spT
        var h = 2166136261L
        for (ch in "$sp|$n|$r") {
            h = h xor ch.code.toLong()
            h = (h * 16777619L) and 0xFFFFFFFFL
        }
        return "$n.$r.${h.toString(16)}"
    }

    private fun sliceJsonArray(text: String, start: Int): String? {
        if (start < 0 || start >= text.length || text[start] != '[') return null
        var depth = 0
        var inStr = false
        var esc = false
        for (i in start until text.length) {
            val c = text[i]
            if (inStr) {
                if (esc) esc = false
                else if (c == '\\') esc = true
                else if (c == '"') inStr = false
            } else {
                when (c) {
                    '"' -> inStr = true
                    '[' -> depth++
                    ']' -> {
                        depth--
                        if (depth == 0) return text.substring(start, i + 1)
                    }
                }
            }
        }
        return null
    }
}
