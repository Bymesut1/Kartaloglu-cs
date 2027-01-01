package com.bymesut1

import com.bymesut1.common.DomainAyar

import android.util.Base64
import android.util.Log
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.LoadResponse.Companion.addTrailer
import com.lagradost.cloudstream3.utils.*
import okhttp3.Interceptor
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.io.IOException
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit

class FilmizleKing : MainAPI() {
    override var mainUrl = DomainAyar.url("FilmizleKing", "https://filmizleking.com")
    override var name = "FilmizleKing"
    override val hasMainPage = true
    override var lang = "tr"
    override val hasQuickSearch = false
    override val hasChromecastSupport = true
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    private val tmdbApiKey = "000316508321ce461cf81e7c6815eec7"
    private val tmdbApi = "https://api.themoviedb.org/3"
    private val tmdbImg = "https://image.tmdb.org/t/p"

    private val userAgent =
        "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/124.0.0.0 Mobile Safari/537.36"

    private val siteHeaders = mapOf(
        "User-Agent" to userAgent,
        "Referer" to "$mainUrl/"
    )

    override val mainPage = mainPageOf(
        "$mainUrl/sayfa/yeni-cikan-filmler/" to "Yeni Çıkan Filmler",
        "$mainUrl/sayfa/populer-filmler/" to "Popüler Filmler",
        "$mainUrl/sayfa/en-cok-izlenen-filmler/" to "En Çok İzlenen Filmler",
        "$mainUrl/sayfa/imdb-puanina-gore-filmler/" to "IMDb Puanına Göre",
        "$mainUrl/sayfa/site-puanina-gore-filmler/" to "Site Puanına Göre",
        "$mainUrl/kesfet/" to "Tüm Filmler",
        "$mainUrl/turkce-dublaj-film-izle/" to "Türkçe Dublaj",
        "$mainUrl/turkce-altyazili-film-izle/" to "Türkçe Altyazılı",
        "$mainUrl/seri-filmler/" to "Seriler / Koleksiyonlar",
        "$mainUrl/tur/aksiyon-filmleri-003/" to "Aksiyon",
        "$mainUrl/tur/macera-filmleri/" to "Macera",
        "$mainUrl/tur/animasyon-filmleri/" to "Animasyon",
        "$mainUrl/tur/aile-filmleri/" to "Aile",
        "$mainUrl/tur/belgesel-filmleri/" to "Belgesel",
        "$mainUrl/tur/bilim-kurgu-filmleri/" to "Bilim Kurgu",
        "$mainUrl/tur/dram-filmleri/" to "Dram",
        "$mainUrl/tur/fantastik-filmleri/" to "Fantastik",
        "$mainUrl/tur/gerilim-filmleri-001/" to "Gerilim",
        "$mainUrl/tur/gizem-filmleri/" to "Gizem",
        "$mainUrl/tur/komedi-filmleri/" to "Komedi",
        "$mainUrl/tur/korku-filmleri/" to "Korku",
        "$mainUrl/tur/muzik-filmleri/" to "Müzik",
        "$mainUrl/tur/romantik-filmleri-145/" to "Romantik",
        "$mainUrl/tur/savas-filmleri/" to "Savaş",
        "$mainUrl/tur/suc-filmleri/" to "Suç",
        "$mainUrl/tur/tv-filmleri/" to "TV Filmleri",
        "$mainUrl/tur/vahsi-bati-filmleri/" to "Vahşi Batı",
        "$mainUrl/tur/yerli-filmleri-pa1/" to "Yerli Filmler"
    )

    // ------------------------------------------------------------------
    // Ana sayfa / kategoriler
    // ------------------------------------------------------------------
    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val url = if (page <= 1) request.data
        else request.data + (if (request.data.contains("?")) "&" else "?") + "page=$page"

        val doc = app.get(url, headers = siteHeaders).document
        val items = doc.select("article.film-card")
            .mapNotNull { it.toSearchResult() }
            .distinctBy { it.url }
        val hasNext = items.isNotEmpty() && doc.selectFirst("a.pagination__link[rel=next]") != null
        return newHomePageResponse(request.name, items, hasNext)
    }

    private suspend fun Element.toSearchResult(): SearchResponse? {
        val a = selectFirst("a.film-card__link") ?: selectFirst("a[href]") ?: return null
        val href = fixUrlNull(a.attr("href")) ?: return null
        val title = selectFirst("h3.film-card__title")?.text()?.trim()
        if (title.isNullOrBlank()) return null
        val poster = fixUrlNull(
            selectFirst("div.film-card__poster-container img, div.film-card__poster img")?.attr("src")
        )
        val year = selectFirst("span.film-card__year")?.text()?.trim()?.toIntOrNull()

        return if (href.contains("/seri/")) {
            newTvSeriesSearchResponse(title, href, TvType.TvSeries) {
                this.posterUrl = poster
            }
        } else {
            newMovieSearchResponse(title, href, TvType.Movie) {
                this.posterUrl = poster
                this.year = year
            }
        }
    }

    // ------------------------------------------------------------------
    // Arama
    // ------------------------------------------------------------------
    override suspend fun search(query: String): List<SearchResponse> {
        val q = URLEncoder.encode(query, "UTF-8")
        val doc = app.get("$mainUrl/arama/?q=$q", headers = siteHeaders).document
        return doc.select("article.film-card")
            .mapNotNull { it.toSearchResult() }
            .distinctBy { it.url }
    }

    // ------------------------------------------------------------------
    // İçerik sayfası
    // ------------------------------------------------------------------
    override suspend fun load(url: String): LoadResponse? {
        val fixed = fixUrl(url)
        val doc = app.get(fixed, headers = siteHeaders).document
        return if (fixed.contains("/seri/")) loadCollection(fixed, doc) else loadMovie(fixed, doc)
    }

    private suspend fun loadCollection(url: String, doc: Document): LoadResponse? {
        val title = doc.selectFirst("section.collection-header h1")?.text()?.trim()
        if (title.isNullOrBlank()) return null
        val poster = fixUrlNull(doc.selectFirst("div.collection-header__poster img")?.attr("src"))
        val backdrop = fixUrlNull(doc.selectFirst("div.collection-header__backdrop img")?.attr("src"))
        val plot = doc.selectFirst("div.collection-header__info p")?.text()?.trim()

        val rows = doc.select("article.film-card").mapNotNull { el ->
            val href = fixUrlNull(el.selectFirst("a.film-card__link")?.attr("href")) ?: return@mapNotNull null
            val epTitle = el.selectFirst("h3.film-card__title")?.text()?.trim()
            val epPoster = fixUrlNull(el.selectFirst("div.film-card__poster-container img")?.attr("src"))
            val year = el.selectFirst("span.film-card__year")?.text()?.trim()?.toIntOrNull()
            Triple(year, href, Pair(epTitle, epPoster))
        }.sortedBy { it.first ?: Int.MAX_VALUE }

        val episodes = rows.mapIndexed { i, r ->
            newEpisode(r.second) {
                this.name = r.third.first
                this.season = 1
                this.episode = i + 1
                this.posterUrl = r.third.second
            }
        }

        return newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodes) {
            this.posterUrl = poster
            this.backgroundPosterUrl = backdrop
            this.plot = plot
        }
    }

    private suspend fun loadMovie(url: String, doc: Document): LoadResponse? {
        val ld = parseLd(doc)

        val h1 = doc.selectFirst("h1.watch-header__title")?.text()?.trim().orEmpty()
        val title = ld?.str("name")
            ?: doc.selectFirst("h2.player-facade__title")?.text()?.trim()
            ?: h1.substringBefore(" (").trim().ifBlank { null }
            ?: return null

        // "Rambo: İlk Kan (First Blood – 1982) izle"  ->  orijinal ad + yıl
        val m = Regex("""\((.+?)\s*[–-]\s*(\d{4})\)""").find(h1)
        val originalTitle = m?.groupValues?.get(1)?.trim()
        val year = m?.groupValues?.get(2)?.toIntOrNull()
            ?: ld?.str("datePublished")?.take(4)?.toIntOrNull()

        val sitePoster = fixUrlNull(doc.selectFirst("meta[property=og:image]")?.attr("content"))
            ?: fixUrlNull(doc.selectFirst("div.player-facade__poster img")?.attr("src"))
        val siteBackdrop = fixUrlNull(
            doc.selectFirst("link[rel=preload][as=image][href*=backdrops]")?.attr("href")
        )
        val sitePlot = doc.selectFirst("div.movie-info__plot")?.text()?.trim()
            ?: ld?.str("description")
        val siteGenres = doc.select("div.movie-info__meta a[href*=/tur/]").map { it.text().trim() }
            .filter { it.isNotBlank() }
        val siteDuration = parseIsoDuration(ld?.str("duration"))

        // ---- TMDB ----
        val tmdb = fetchTmdb(originalTitle, title, year)

        val poster = tmdb?.str("poster_path")?.let { "$tmdbImg/w500$it" } ?: sitePoster
        val backdrop = tmdb?.str("backdrop_path")?.let { "$tmdbImg/w1280$it" } ?: siteBackdrop
        val plot = tmdb?.str("overview") ?: sitePlot
        val finalYear = tmdb?.str("release_date")?.take(4)?.toIntOrNull() ?: year
        val duration = tmdb?.optInt("runtime", 0)?.takeIf { it > 0 } ?: siteDuration

        val tmdbGenres = mutableListOf<String>()
        tmdb?.optJSONArray("genres")?.let { g ->
            for (i in 0 until g.length()) g.optJSONObject(i)?.str("name")?.let { tmdbGenres.add(it) }
        }
        val tags = if (tmdbGenres.isNotEmpty()) tmdbGenres else siteGenres

        // ---- Oyuncular (isim + görsel) ----
        val actorList = mutableListOf<ActorData>()
        val cast = tmdb?.optJSONObject("credits")?.optJSONArray("cast")
        if (cast != null) {
            for (i in 0 until minOf(cast.length(), 25)) {
                val c = cast.optJSONObject(i) ?: continue
                val n = c.str("name") ?: continue
                val img = c.str("profile_path")?.let { "$tmdbImg/w185$it" }
                actorList.add(ActorData(Actor(n, img), roleString = c.str("character")))
            }
        }
        if (actorList.isEmpty()) {
            val arr = ld?.optJSONArray("actor")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val n = arr.optJSONObject(i)?.str("name") ?: continue
                    actorList.add(ActorData(Actor(n)))
                }
            }
        }

        // ---- Fragman ----
        var ytKey: String? = null
        val vids = tmdb?.optJSONObject("videos")?.optJSONArray("results")
        if (vids != null) {
            for (i in 0 until vids.length()) {
                val v = vids.optJSONObject(i) ?: continue
                if (v.optString("site") == "YouTube" && v.optString("type") == "Trailer") {
                    ytKey = v.str("key")
                    if (ytKey != null) break
                }
            }
        }
        if (ytKey == null) {
            ytKey = ld?.optJSONObject("trailer")?.str("embedUrl")?.substringAfterLast("/")
        }

        // ---- Öneriler + koleksiyon filmleri ----
        val recs = mutableListOf<SearchResponse>()
        for (a in doc.select("section.series-section a.series-card")) {
            val href = fixUrlNull(a.attr("href")) ?: continue
            if (href.trimEnd('/') == url.trimEnd('/')) continue
            val t = a.selectFirst("span.series-card__title")?.text()?.trim() ?: continue
            val p = fixUrlNull(a.selectFirst("img")?.attr("src"))
            recs.add(newMovieSearchResponse(t, href, TvType.Movie) { this.posterUrl = p })
        }
        for (el in doc.select("section.related-section article.film-card")) {
            el.toSearchResult()?.let { recs.add(it) }
        }
        val recList = recs.distinctBy { it.url }
        val trailerUrl = ytKey?.let { "https://www.youtube.com/watch?v=$it" }

        return newMovieLoadResponse(title, url, TvType.Movie, url) {
            this.posterUrl = poster
            this.backgroundPosterUrl = backdrop
            this.year = finalYear
            this.plot = plot
            this.tags = tags
            this.duration = duration
            this.actors = actorList
            this.recommendations = recList
            if (trailerUrl != null) addTrailer(trailerUrl)
        }
    }

    // ------------------------------------------------------------------
    // Video bağlantıları
    // ------------------------------------------------------------------
    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val html = app.get(data, headers = siteHeaders).text

        // kaynak url -> dil kodu
        val sources = LinkedHashMap<String, String>()
        Regex("""changeSource\('([^']+)',\s*\d+,\s*'([^']*)'""").findAll(html).forEach {
            sources.putIfAbsent(it.groupValues[1], it.groupValues[2])
        }
        if (sources.isEmpty()) {
            val src = Regex("""initialSource:\s*'([^']+)'""").find(html)?.groupValues?.get(1)
                ?.replace("\\/", "/")
            val lng = Regex("""initialLanguage:\s*'([^']+)'""").find(html)?.groupValues?.get(1) ?: "tr-dub"
            if (src != null) sources[src] = lng
        }

        var found = false
        for ((src, langCode) in sources) {
            val label = langLabel(langCode)

            if (!src.contains("#")) {
                loadExtractor(src, "$mainUrl/", subtitleCallback, callback)
                found = true
                continue
            }

            val id = src.substringAfter("#")
            val base = src.substringBefore("#").trimEnd('/')
            val apiUrl = "$base/api/video-url?id=$id&parent_domain=${DomainAyar.host("FilmizleKing", "https://filmizleking.com")}"

            val raw = try {
                app.get(
                    apiUrl,
                    headers = mapOf(
                        "User-Agent" to userAgent,
                        "Referer" to "$base/",
                        "Origin" to base
                    )
                ).text
            } catch (e: Exception) {
                continue
            }

            val json = decodePlayer(raw)
                ?: runCatching { JSONObject(raw) }.getOrNull()
                ?: continue
            val files = json.optJSONObject("files") ?: continue
            val master = files.str("masterUrl") ?: continue

            // Altyazılar (obje ise; boşsa [] gelir)
            val subs = files.optJSONObject("subtitles")
            if (subs != null) {
                val keys = subs.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val u = subs.str(k) ?: continue
                    subtitleCallback.invoke(SubtitleFile(subLabel(k), u))
                }
            }

            callback.invoke(
                newExtractorLink(
                    source = name,
                    name = "$name $label",
                    url = master,
                    type = ExtractorLinkType.M3U8
                ) {
                    this.referer = "$base/"
                    this.quality = Qualities.Unknown.value
                    this.headers = mapOf(
                        "User-Agent" to userAgent,
                        "Origin" to base
                    )
                }
            )
            found = true
        }
        return found
    }

    // ------------------------------------------------------------------
    // Video parçaları: her parça yalnızca listede yazan sunucudan istenir.
    // Sunucu adresi DEĞİŞTİRİLMEZ; zaman aşımında aynı adres tekrar denenir.
    // ------------------------------------------------------------------
    override fun getVideoInterceptor(extractorLink: ExtractorLink): Interceptor {
        return Interceptor { chain -> fetchSegment(chain) }
    }

    private fun fetchSegment(chain: Interceptor.Chain): Response {
        val request = chain.request()
        // Ana listede erişilemeyen ses parçaları ayıklanır
        if (request.url.encodedPath.endsWith("/master.m3u8")) return filterMaster(chain)
        // diğer m3u8 ve altyazı istekleri olduğu gibi geçer
        if (!request.url.encodedPath.contains("/p2p/videos/")) return chain.proceed(request)

        val tag = request.url.host + request.url.encodedPath.substringAfter("/p2p/videos")
        var lastError: IOException? = null

        for (attempt in 1..SEGMENT_TRIES) {
            if (chain.call().isCanceled()) throw IOException("Canceled")
            val start = System.currentTimeMillis()
            try {
                val response = chain
                    .withConnectTimeout(10, TimeUnit.SECONDS)
                    .withReadTimeout(20, TimeUnit.SECONDS)
                    .proceed(request)

                val type = response.header("Content-Type").orEmpty()
                val body = response.body
                if (!response.isSuccessful || type.contains("text/html") || body == null) {
                    response.close()
                    throw IOException("HTTP ${response.code} $type")
                }

                // Parçanın tamamı burada indirilir; yarıda koparsa yeniden denenir
                val mediaType = body.contentType()
                val bytes = body.bytes()
                Log.d("FKing", "OK $tag ${bytes.size}B ${System.currentTimeMillis() - start}ms")
                return response.newBuilder()
                    .body(bytes.toResponseBody(mediaType))
                    .build()
            } catch (e: IOException) {
                if (chain.call().isCanceled()) throw e
                lastError = e
                Log.e(
                    "FKing",
                    "HATA($attempt) $tag ${System.currentTimeMillis() - start}ms " +
                            "${e.javaClass.simpleName}: ${e.message}"
                )
            }
        }
        throw lastError ?: IOException("Segment indirilemedi")
    }

    // Sunucusu yanıt vermeyen ses parçası oynatıcının tamamını bekletiyor.
    // Her ses parçası denenir, açılmayan ana listeden çıkarılır.
    private fun filterMaster(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val response = chain.proceed(request)
        val body = response.body
        if (!response.isSuccessful || body == null) return response

        val mediaType = body.contentType()
        val text = body.string()
        val lines = text.lines()
        val audioLines = lines.filter {
            it.startsWith("#EXT-X-MEDIA:") && it.contains("TYPE=AUDIO")
        }

        var result = text
        if (audioLines.size > 1) {
            val working = audioLines.filter { isAudioReachable(chain, it) }
            if (working.isNotEmpty() && working.size < audioLines.size) {
                val hasDefault = working.any { it.contains("DEFAULT=YES") }
                result = lines
                    .filter { it !in audioLines || it in working }
                    .joinToString("\n") {
                        if (!hasDefault && it == working.first()) {
                            it.replace("DEFAULT=NO", "DEFAULT=YES")
                        } else it
                    }
            }
        }

        return response.newBuilder()
            .body(result.toByteArray().toResponseBody(mediaType))
            .build()
    }

    private fun isAudioReachable(chain: Interceptor.Chain, mediaLine: String): Boolean {
        val request = chain.request()
        val uriRegex = Regex("URI=\"([^\"]+)\"")
        val uri = uriRegex.find(mediaLine)?.groupValues?.get(1) ?: return true
        val playlistUrl = request.url.resolve(uri) ?: return true

        fun fetch(url: okhttp3.HttpUrl): ByteArray? = try {
            chain.withConnectTimeout(5, TimeUnit.SECONDS)
                .withReadTimeout(5, TimeUnit.SECONDS)
                .proceed(request.newBuilder().url(url).build())
                .use { if (it.isSuccessful) it.body?.bytes() else null }
        } catch (e: IOException) {
            Log.e("FKing", "SES YOK ${url.host}${url.encodedPath}: ${e.message}")
            null
        }

        val playlist = fetch(playlistUrl)?.decodeToString() ?: return false
        val initUri = playlist.lines()
            .firstOrNull { it.startsWith("#EXT-X-MAP:") }
            ?.let { uriRegex.find(it)?.groupValues?.get(1) }
            ?: return true
        val initUrl = playlistUrl.resolve(initUri) ?: return true
        return fetch(initUrl) != null
    }

    // ------------------------------------------------------------------
    // Yardımcılar
    // ------------------------------------------------------------------

    /** Oynatıcı yanıtı: harf (A<->Z), rakam (+5), + - / _ takasları, sonra base64 -> JSON */
    private fun decodePlayer(raw: String): JSONObject? {
        return try {
            val sb = StringBuilder()
            for (c in raw.trim()) {
                sb.append(
                    when (c) {
                        in 'A'..'Z' -> 'Z' - (c - 'A')
                        in 'a'..'z' -> 'z' - (c - 'a')
                        in '0'..'9' -> '0' + ((c - '0' + 5) % 10)
                        '+' -> '-'
                        '-' -> '+'
                        '/' -> '_'
                        '_' -> '/'
                        else -> c
                    }
                )
            }
            val pad = "=".repeat((4 - sb.length % 4) % 4)
            val bytes = Base64.decode(sb.toString() + pad, Base64.DEFAULT)
            JSONObject(String(bytes, Charsets.UTF_8))
        } catch (e: Exception) {
            null
        }
    }

    private fun langLabel(code: String): String = when (code) {
        "tr-dub" -> "Türkçe Dublaj"
        "tr-sub" -> "Türkçe Altyazılı"
        "en" -> "İngilizce"
        "tr" -> "Türkçe"
        "other" -> "Diğer"
        else -> code
    }

    private fun subLabel(code: String): String {
        val base = code.substringBefore("_")
        val suffix = code.substringAfter("_", "")
        val n = if (base == "tr") "Türkçe"
        else Locale.forLanguageTag(base).getDisplayLanguage(Locale("tr"))
            .replaceFirstChar { it.uppercase() }
            .ifBlank { base }
        return if (suffix.isNotEmpty()) "$n $suffix" else n
    }

    private fun parseLd(doc: Document): JSONObject? {
        for (s in doc.select("script[type=application/ld+json]")) {
            val txt = s.data().trim()
            if (txt.contains("\"Movie\"")) {
                try {
                    return JSONObject(txt)
                } catch (_: Exception) {
                }
            }
        }
        return null
    }

    private fun parseIsoDuration(s: String?): Int? {
        if (s.isNullOrBlank()) return null
        val h = Regex("(\\d+)H").find(s)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val mi = Regex("(\\d+)M").find(s)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        return (h * 60 + mi).takeIf { it > 0 }
    }

    private fun JSONObject.str(key: String): String? {
        if (!has(key) || isNull(key)) return null
        return optString(key).trim().takeIf { it.isNotBlank() }
    }

    private suspend fun safeJson(url: String): JSONObject? = try {
        JSONObject(app.get(url).text)
    } catch (e: Exception) {
        null
    }

    private fun pickResult(arr: JSONArray, year: Int?): JSONObject? {
        for (i in 0 until minOf(arr.length(), 8)) {
            val o = arr.optJSONObject(i) ?: continue
            val ry = o.optString("release_date").take(4).toIntOrNull()
            if (year == null || ry == null || kotlin.math.abs(ry - year) <= 1) return o
        }
        return null
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    /** Önce site yılıyla, olmazsa yılsız arar; sadece içerik sayfasında çağrılır. */
    private suspend fun fetchTmdb(original: String?, local: String, year: Int?): JSONObject? {
        val queries = listOfNotNull(original, local).distinct()
        for (q in queries) {
            for (y in listOf(year, null).distinct()) {
                val url = buildString {
                    append("$tmdbApi/search/movie?api_key=$tmdbApiKey&language=tr-TR&include_adult=false")
                    append("&query=${enc(q)}")
                    if (y != null) append("&year=$y")
                }
                val results = safeJson(url)?.optJSONArray("results") ?: continue
                val hit = pickResult(results, year) ?: continue
                val id = hit.optInt("id", 0)
                if (id <= 0) continue
                return safeJson(
                    "$tmdbApi/movie/$id?api_key=$tmdbApiKey&language=tr-TR" +
                            "&append_to_response=credits,videos&include_video_language=tr,en,null"
                )
            }
        }
        return null
    }

    companion object {
        private const val SEGMENT_TRIES = 3
    }
}
