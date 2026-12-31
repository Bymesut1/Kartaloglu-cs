package com.bymesut1

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.WebView
import android.webkit.WebViewClient
import com.bymesut1.common.DomainAyar
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.LoadResponse.Companion.addActors
import com.lagradost.cloudstream3.LoadResponse.Companion.addImdbId
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.network.WebViewResolver
import com.lagradost.cloudstream3.utils.*
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.jsoup.Jsoup
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

// Gizli tek bir WebView siteyi açık tutar; istekler sayfanın içinden fetch() ile yapılır
object SflixBrowser {
    var context: Context? = null

    private val main = Handler(Looper.getMainLooper())
    private var web: WebView? = null
    private var origin = ""
    private var counter = 0

    /** (HTTP kodu, gövde). Kod 0 ise istek hiç tamamlanmadı. */
    suspend fun get(url: String): Pair<Int, String> = suspendCoroutine { cont ->
        main.post {
            try {
                start(url, cont)
            } catch (e: Exception) {
                cont.resume(0 to e.toString())
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun start(url: String, cont: Continuation<Pair<Int, String>>) {
        val ctx = context ?: return cont.resume(0 to "context yok")
        val parsed = URL(url)
        val target = "${parsed.protocol}://${parsed.authority}"
        val view = web ?: WebView(ctx).also {
            it.settings.javaScriptEnabled = true
            it.settings.domStorageEnabled = true
            it.webViewClient = WebViewClient()
            web = it
        }
        if (origin != target) {
            origin = target
            view.loadUrl("$target/tr")
        }

        val id = JSONObject.quote("r${counter++}")
        val path = JSONObject.quote(parsed.file)
        val script = """(function(){
            if (location.protocol !== 'https:' || document.readyState === 'loading'
                || document.title.indexOf('Just a moment') >= 0) return '';
            window.__sf = window.__sf || {};
            if (!($id in window.__sf)) {
                window.__sf[$id] = '';
                fetch($path, {credentials: 'include'}).then(function(r) {
                    return r.text().then(function(t) { window.__sf[$id] = r.status + '\n' + t; });
                }).catch(function(e) { window.__sf[$id] = '0\n' + e; });
            }
            var v = window.__sf[$id];
            if (v) delete window.__sf[$id];
            return v;
        })()"""

        fun poll(tries: Int) {
            view.evaluateJavascript(script) { raw ->
                val value = runCatching { JSONTokener(raw).nextValue() as? String }.getOrNull()
                when {
                    !value.isNullOrEmpty() -> cont.resume(
                        (value.substringBefore("\n").toIntOrNull() ?: 0) to value.substringAfter("\n")
                    )
                    tries >= 150 -> {
                        origin = "" // sonraki istekte sayfayı yeniden aç
                        cont.resume(0 to "zaman aşımı")
                    }
                    else -> main.postDelayed({ poll(tries + 1) }, 300)
                }
            }
        }
        poll(0)
    }
}

class Sflix : MainAPI() {
    override var mainUrl = DomainAyar.url("Sflix", "https://sflix.rocks")
    override var name = "Sflix"
    override var lang = "tr"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    private val tmdbKey = "000316508321ce461cf81e7c6815eec7"
    private val tmdb = "https://api.themoviedb.org/3"
    private val img = "https://image.tmdb.org/t/p"
    private val adultCache = ConcurrentHashMap<String, Boolean>()
    private val cardCache = ConcurrentHashMap<String, SearchResponse>()
    private val firstPages = ConcurrentHashMap<String, Set<Triple<String, String, String>>>()
    private val adultWords = setOf(
        "softcore", "erotic movie", "erotica", "pornography", "porn",
        "pink film", "hentai", "sexploitation", "adult animation porn"
    )

    override val mainPage = mainPageOf(
        "/tr/movies?sort=trending" to "Trend Filmler",
        "/tr/movies?sort=newest" to "Yeni Filmler",
        "/tr/movies?sort=top_rated" to "En Yüksek Puanlı Filmler",
        "/tr/tv" to "TV Dizileri",
        "/tr/top-imdb" to "Top IMDb",
        "/tr/genre/action" to "Aksiyon Filmleri",
        "/tr/genre/adventure" to "Macera Filmleri",
        "/tr/genre/animation" to "Animasyon Filmleri",
        "/tr/genre/comedy" to "Komedi Filmleri",
        "/tr/genre/crime" to "Suç Filmleri",
        "/tr/genre/documentary" to "Belgeseller",
        "/tr/genre/drama" to "Dram Filmleri",
        "/tr/genre/family" to "Aile Filmleri",
        "/tr/genre/fantasy" to "Fantastik Filmler",
        "/tr/genre/history" to "Tarih Filmleri",
        "/tr/genre/horror" to "Korku Filmleri",
        "/tr/genre/mystery" to "Gizem Filmleri",
        "/tr/genre/romance" to "Romantik Filmler",
        "/tr/genre/science-fiction" to "Bilim Kurgu Filmleri",
        "/tr/genre/thriller" to "Gerilim Filmleri",
        "/tr/genre/war" to "Savaş Filmleri",
        "/tr/genre/western" to "Western Filmleri",
        "/tr/tv/genre/action-adventure" to "Aksiyon ve Macera Dizileri",
        "/tr/tv/genre/animation" to "Animasyon Dizileri",
        "/tr/tv/genre/comedy" to "Komedi Dizileri",
        "/tr/tv/genre/crime" to "Suç Dizileri",
        "/tr/tv/genre/documentary" to "Belgesel Dizileri"
    )

    // ---------------- Yardımcılar ----------------

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun JSONObject.str(key: String): String? =
        if (isNull(key)) null else optString(key).takeIf { it.isNotBlank() }

    private fun JSONArray?.objects(): List<JSONObject> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

    private suspend fun getJson(url: String): JSONObject? = try {
        JSONObject(app.get(url).text)
    } catch (e: Exception) {
        null
    }

    // Siteye giden istekler Cloudflare yüzünden WebView içinden yapılır
    private suspend fun siteJson(url: String): JSONObject? = try {
        JSONObject(SflixBrowser.get(url).second)
    } catch (e: Exception) {
        null
    }

    private suspend fun tmdbJson(path: String, language: String = "tr-TR", extra: String = "") =
        getJson("$tmdb/$path?api_key=$tmdbKey&language=$language$extra")

    private fun adultByDetail(o: JSONObject): Boolean {
        if (o.optBoolean("adult") || o.optBoolean("softcore")) return true
        val kw = o.optJSONObject("keywords")
        val list = (kw?.optJSONArray("keywords") ?: kw?.optJSONArray("results")).objects()
        return list.any { it.optString("name").lowercase(Locale.US) in adultWords }
    }

    private suspend fun isAdult(kind: String, id: String): Boolean {
        adultCache["$kind$id"]?.let { return it }
        val o = tmdbJson("$kind/$id", extra = "&append_to_response=keywords") ?: return false
        return adultByDetail(o).also { adultCache["$kind$id"] = it }
    }

    private fun card(url: String, title: String, poster: String?, year: Int?): SearchResponse =
        if (url.contains("/tv/watch-")) {
            newTvSeriesSearchResponse(title, url, TvType.TvSeries) {
                this.posterUrl = poster
                this.year = year
            }
        } else {
            newMovieSearchResponse(title, url, TvType.Movie) {
                this.posterUrl = poster
                this.year = year
            }
        }

    private suspend fun safeOnly(list: List<SearchResponse>): List<SearchResponse> =
        list.amap { item ->
            val kind = if (item.url.contains("/tv/watch-")) "tv" else "movie"
            if (isAdult(kind, item.url.substringAfterLast("-"))) null else item
        }.filterNotNull()

    // ---------------- Ana sayfa ve arama ----------------

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val sep = if (request.data.contains("?")) "&" else "?"
        val url = mainUrl + request.data + if (page > 1) "${sep}page=$page" else ""
        val (code, html) = SflixBrowser.get(url)
        val defaultKind = if (request.data.startsWith("/tr/tv")) "tv" else "movie"
        var refs = findTitles(html, defaultKind)

        if (page == 1) {
            firstPages[request.data] = refs.toSet()
            if (refs.isEmpty()) {
                Log.d("Sflix", "BOS $url kod=$code ${html.take(1500)}")
                throw ErrorLoadingException(
                    "Sflix: sayfada içerik yok (HTTP $code, ${html.length} karakter)"
                )
            }
        } else {
            // Site sayfa numarasını yok sayarsa aynı listeyi tekrar ekleme
            val first = firstPages[request.data].orEmpty()
            refs = refs.filterNot { it in first }
        }

        val items = refs.take(24).amap { tmdbCard(it) }.filterNotNull()
        if (page == 1 && items.isEmpty()) {
            throw ErrorLoadingException("Sflix: ${refs.size} içerik bulundu ama TMDB bilgisi alınamadı")
        }
        return newHomePageResponse(request.name, items, hasNext = items.isNotEmpty() && page < 50)
    }

    // Hem HTML bağlantılarından hem de sayfaya gömülü veriden (tür, slug, TMDB id) çıkarır
    private fun findTitles(html: String, defaultKind: String): List<Triple<String, String, String>> {
        val text = html.replace("\\\"", "\"").replace("\\/", "/")
        val links = Regex("""/(movie|tv)/watch-([^"'?#\s\\<>/]+)-(\d+)(?=["'?#\\<\s])""")
            .findAll(text)
            .map { Triple(it.groupValues[1], it.groupValues[2], it.groupValues[3]) }
            .toList()

        val embedded = Regex("""\{[^{}]*"tmdb_id":\s*\d+[^{}]*\}""").findAll(text).mapNotNull { m ->
            val slug = Regex(""""slug":"([^"]+)"""").find(m.value)?.groupValues?.get(1)
                ?: return@mapNotNull null
            val id = Regex(""""tmdb_id":\s*(\d+)""").find(m.value)?.groupValues?.get(1)
                ?: return@mapNotNull null
            val kind = Regex(""""kind":"(movie|tv)"""").find(m.value)?.groupValues?.get(1) ?: defaultKind
            Triple(kind, slug, id)
        }.toList()

        return (links + embedded).distinctBy { it.first + it.third }
    }

    private suspend fun tmdbCard(ref: Triple<String, String, String>): SearchResponse? {
        val (kind, slug, id) = ref
        val key = "$kind$id"
        cardCache[key]?.let { return it }
        val o = tmdbJson("$kind/$id", extra = "&append_to_response=keywords") ?: return null
        if (adultByDetail(o)) return null
        val title = o.str(if (kind == "tv") "name" else "title") ?: return null
        val year = o.str(if (kind == "tv") "first_air_date" else "release_date")
            ?.take(4)?.toIntOrNull()
        return card(
            "$mainUrl/tr/$kind/watch-$slug-$id",
            title,
            o.str("poster_path")?.let { "$img/w500$it" },
            year
        ).also { cardCache[key] = it }
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val results = listOf("movie", "tv").amap { kind ->
            val json = siteJson(
                "$mainUrl/v2/search/q?q=${enc(query)}&kinds=$kind&page=1&hits_per_page=30&locale=tr"
            )
            val key = if (kind == "movie") "movies" else "tv"
            json?.optJSONObject(key)?.optJSONArray("items").objects().mapNotNull { o ->
                if (o.optBoolean("is_nsfw")) return@mapNotNull null
                val id = o.optInt("tmdb_id")
                val slug = o.str("slug") ?: return@mapNotNull null
                val title = o.str("title") ?: return@mapNotNull null
                if (id == 0) return@mapNotNull null
                card(
                    "$mainUrl/tr/$kind/watch-$slug-$id",
                    title,
                    o.str("poster_path")?.let { "$img/w500$it" },
                    o.optInt("year").takeIf { it > 0 }
                )
            }
        }.flatten()
        return safeOnly(results)
    }

    // ---------------- Detay ----------------

    override suspend fun load(url: String): LoadResponse? {
        val clean = url.substringBefore("?")
        val kind = if (clean.contains("/tv/watch-")) "tv" else "movie"
        val id = clean.substringAfterLast("-")
        val extra = "&append_to_response=keywords,external_ids," +
            if (kind == "tv") "aggregate_credits" else "credits"
        val d = tmdbJson("$kind/$id", extra = extra) ?: return null
        if (adultByDetail(d)) return null

        val title = d.str(if (kind == "tv") "name" else "title") ?: return null
        val overview = d.str("overview") ?: tmdbJson("$kind/$id", "en-US")?.str("overview")
        val poster = d.str("poster_path")?.let { "$img/w500$it" }
        val backdrop = d.str("backdrop_path")?.let { "$img/w1280$it" }
        val year = d.str(if (kind == "tv") "first_air_date" else "release_date")
            ?.take(4)?.toIntOrNull()
        val genres = d.optJSONArray("genres").objects().mapNotNull { it.str("name") }
        val rating = d.optDouble("vote_average", 0.0).takeIf { it > 0 }
        val imdb = d.optJSONObject("external_ids")?.str("imdb_id")

        val credits = d.optJSONObject(if (kind == "tv") "aggregate_credits" else "credits")
        val actors = credits?.optJSONArray("cast").objects().take(25).mapNotNull { c ->
            val actorName = c.str("name") ?: return@mapNotNull null
            val role = c.str("character")
                ?: c.optJSONArray("roles").objects().firstOrNull()?.str("character")
            Actor(actorName, c.str("profile_path")?.let { "$img/w185$it" }) to role
        }

        if (kind == "movie") {
            return newMovieLoadResponse(title, clean, TvType.Movie, clean) {
                this.posterUrl = poster
                this.backgroundPosterUrl = backdrop
                this.plot = overview
                this.year = year
                this.tags = genres
                this.duration = d.optInt("runtime").takeIf { it > 0 }
                this.score = Score.from10(rating)
                addActors(actors)
                addImdbId(imdb)
            }
        }

        val episodes = siteEpisodes(clean, id, d)
        return newTvSeriesLoadResponse(title, clean, TvType.TvSeries, episodes) {
            this.posterUrl = poster
            this.backgroundPosterUrl = backdrop
            this.plot = overview
            this.year = year
            this.tags = genres
            this.score = Score.from10(rating)
            addActors(actors)
            addImdbId(imdb)
        }
    }

    // Sezon/bölüm sayısı önce site sayfasından okunur; okunamazsa yayınlanmış TMDB bölümleri
    private suspend fun siteEpisodes(url: String, id: String, detail: JSONObject): List<Episode> {
        val html = try {
            SflixBrowser.get("$url?s=1&e=1").second.replace("\\\"", "\"").replace("&amp;", "&")
        } catch (e: Exception) {
            ""
        }

        val counts = mutableMapOf<Int, Int>()
        Regex("""\{[^{}]*"season_number":\s*\d+[^{}]*\}""").findAll(html).forEach { m ->
            val s = Regex(""""season_number":\s*(\d+)""").find(m.value)?.groupValues?.get(1)?.toIntOrNull()
            val c = Regex(""""episode_count":\s*(\d+)""").find(m.value)?.groupValues?.get(1)?.toIntOrNull()
            if (s != null && c != null && s > 0 && c > 0) counts[s] = c
        }

        val path = url.substringAfter("/tr/")
        val links = Regex(Regex.escape(path) + """\?s=(\d+)&e=(\d+)""").findAll(html)
            .map { it.groupValues[1].toInt() to it.groupValues[2].toInt() }
            .toSet()
        // Sayfada yalnızca ?s=1&e=1 düğmesi varsa bunu bölüm listesi sayma
        val useLinks = counts.isEmpty() && links.size > 1

        val tmdbSeasons = detail.optJSONArray("seasons").objects()
            .map { it.optInt("season_number") }.filter { it > 0 }
        val seasons = when {
            counts.isNotEmpty() -> counts.keys.sorted()
            useLinks -> links.map { it.first }.distinct().sorted()
            else -> tmdbSeasons
        }
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

        return seasons.amap { s ->
            val list = tmdbJson("tv/$id/season/$s")?.optJSONArray("episodes").objects()
            list.mapNotNull { ep ->
                val e = ep.optInt("episode_number")
                val air = ep.str("air_date")
                val onSite = when {
                    counts.isNotEmpty() -> e <= (counts[s] ?: 0)
                    useLinks -> (s to e) in links
                    else -> air != null && air <= today
                }
                if (!onSite) return@mapNotNull null
                newEpisode("$url?s=$s&e=$e") {
                    this.name = ep.str("name")
                    this.season = s
                    this.episode = e
                    this.description = ep.str("overview")
                    this.posterUrl = ep.str("still_path")?.let { "$img/w500$it" }
                    this.score = Score.from10(ep.optDouble("vote_average", 0.0).takeIf { it > 0 })
                    this.runTime = ep.optInt("runtime").takeIf { it > 0 }
                    addDate(air)
                }
            }
        }.flatten()
    }

    // ---------------- Bağlantılar ----------------

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val clean = data.substringBefore("?")
        val isTv = clean.contains("/tv/watch-")
        val id = clean.substringAfterLast("-")
        val season = if (isTv) Regex("""[?&]s=(\d+)""").find(data)?.groupValues?.get(1)?.toIntOrNull() ?: 1 else null
        val episode = if (isTv) Regex("""[?&]e=(\d+)""").find(data)?.groupValues?.get(1)?.toIntOrNull() ?: 1 else null

        val meta = tmdbJson("${if (isTv) "tv" else "movie"}/$id", "en-US", "&append_to_response=external_ids")
        val imdb = meta?.optJSONObject("external_ids")?.str("imdb_id")
        val title = meta?.str(if (isTv) "name" else "title")
        val year = meta?.str(if (isTv) "first_air_date" else "release_date")?.take(4)

        listOf("opensubtitles", "subtitlecat").amap { source ->
            try {
                if (source == "opensubtitles") openSubtitles(imdb, season, episode, subtitleCallback)
                else subtitleCat(title, year, season, episode, subtitleCallback)
            } catch (e: Exception) {
                logError(e)
            }
        }

        var found = 0

        if (!isTv) {
            // 1) Doğrudan HLS
            if (imdb != null) {
                try {
                    val hls = "https://vedge.cursed.st/movie/$imdb/master.m3u8"
                    if (app.get(hls, referer = "https://vidrock.net/").text.startsWith("#EXTM3U")) {
                        callback(
                            newExtractorLink(name, "$name HLS", hls, ExtractorLinkType.M3U8) {
                                this.referer = "https://vidrock.net/"
                                this.quality = Qualities.P1080.value
                            }
                        )
                        found++
                    }
                } catch (e: Exception) {
                    logError(e)
                }
            }
            // 2) MP4 kaynağı
            try {
                val src = getJson("https://proxy.yenime.net/movie?id=$id&mode=json&sources=zendaya&hevc=1")
                    ?.optJSONObject("source")
                val file = src?.str("url")
                if (file != null) {
                    callback(
                        newExtractorLink(name, "$name MP4", file, ExtractorLinkType.VIDEO) {
                            this.referer = "https://player.vidcine.net/"
                        }
                    )
                    found++
                }
            } catch (e: Exception) {
                logError(e)
            }
        }

        // 3) Sitedeki sunucular: WebView ile m3u8 yakala
        val query = if (isTv) "kind=tv&id=$id&s=$season&e=$episode" else "kind=movie&id=$id"
        val sources = siteJson("$mainUrl/api/sources?$query")
            ?.optJSONArray("sources").objects()
        val order = listOf("vidsrc-pm", "vidapi", "111movies", "vidrock", "atlantic", "vidfast-pro", "vidrift", "vidly")
        val ordered = order.mapNotNull { slug -> sources.firstOrNull { it.optString("slug") == slug } }

        var webFound = 0
        for (source in ordered) {
            if (webFound >= 2) break
            val embed = source.str("url") ?: continue
            try {
                val stream = app.get(
                    embed,
                    referer = "$mainUrl/",
                    interceptor = WebViewResolver(
                        interceptUrl = Regex("""\.m3u8"""),
                        useOkhttp = false,
                        timeout = 15000L
                    )
                ).url
                if (!stream.contains(".m3u8")) continue
                val origin = Regex("""^https?://[^/]+""").find(embed)?.value ?: continue
                callback(
                    newExtractorLink(
                        name,
                        "$name ${source.optString("name")}",
                        stream,
                        ExtractorLinkType.M3U8
                    ) {
                        this.referer = "$origin/"
                        this.headers = mapOf("Origin" to origin)
                    }
                )
                webFound++
                found++
            } catch (e: Exception) {
                logError(e)
            }
        }
        return found > 0
    }

    // ---------------- Türkçe altyazı ----------------

    // OpenSubtitles verisi (Stremio OpenSubtitles v3 servisi üzerinden, düz SRT)
    private suspend fun openSubtitles(
        imdb: String?,
        season: Int?,
        episode: Int?,
        callback: (SubtitleFile) -> Unit
    ) {
        if (imdb == null) return
        val path = if (season != null) "series/$imdb:$season:$episode" else "movie/$imdb"
        val json = getJson("https://opensubtitles-v3.strem.io/subtitles/$path.json") ?: return
        json.optJSONArray("subtitles").objects()
            .filter { it.optString("lang") == "tur" }
            .take(6)
            .forEachIndexed { i, s ->
                val file = s.str("url") ?: return@forEachIndexed
                callback(newSubtitleFile("Türkçe OpenSubtitles ${i + 1}", file))
            }
    }

    private fun normalize(s: String) =
        s.lowercase(Locale.US).replace(Regex("""[^\p{L}\p{N}]+"""), " ").trim()

    private fun catUrl(href: String): String {
        val full = if (href.startsWith("http")) href
        else "https://www.subtitlecat.com/" + href.trimStart('/')
        return full.replace(" ", "%20").replace("[", "%5B").replace("]", "%5D")
    }

    private suspend fun subtitleCat(
        title: String?,
        year: String?,
        season: Int?,
        episode: Int?,
        callback: (SubtitleFile) -> Unit
    ) {
        if (title == null) return
        val tag = if (season != null) String.format(Locale.US, "S%02dE%02d", season, episode) else year.orEmpty()
        val words = normalize(title).split(" ")
        val search = app.get("https://www.subtitlecat.com/index.php?search=${enc("$title $tag".trim())}").text
        val pages = Jsoup.parse(search).select("a[href*=subs/]").toList().filter { a ->
            val text = " " + normalize(a.text()) + " "
            words.all { text.contains(" $it ") } && text.contains(" ${tag.lowercase(Locale.US)}")
        }.map { catUrl(it.attr("href")) }.distinct().take(8)

        pages.amap { page ->
            try {
                Jsoup.parse(app.get(page).text)
                    .selectFirst("a[href$=-tr.srt]")?.attr("href")?.let { catUrl(it) }
            } catch (e: Exception) {
                null
            }
        }.filterNotNull().distinct().take(5).forEachIndexed { i, file ->
            callback(newSubtitleFile("Türkçe SubtitleCat ${i + 1}", file))
        }
    }
}
