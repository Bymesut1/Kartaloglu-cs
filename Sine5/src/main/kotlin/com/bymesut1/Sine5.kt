package com.bymesut1

import com.bymesut1.common.DomainAyar

import android.util.Base64
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.LoadResponse.Companion.addTrailer
import com.lagradost.cloudstream3.utils.*
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLEncoder

class Sine5 : MainAPI() {
    override var mainUrl = DomainAyar.url("Sine5", "https://sine5.tv")
    override var name = "Sine5"
    override var lang = "tr"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    private val tmdbKey = "000316508321ce461cf81e7c6815eec7"
    private val tmdbApi = "https://api.themoviedb.org/3"
    private val tmdbImg = "https://image.tmdb.org/t/p"
    private val playerHost = "https://player.filmizle.in"
    private val ua = "Mozilla/5.0 (Linux; Android 13; 21081111RG) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/158.0.0.0 Mobile Safari/537.36"
    private val hdrs get() = mapOf("User-Agent" to ua, "Referer" to "$mainUrl/")

    // ---------------- KATEGORİLER ----------------
    override val mainPage = mainPageOf(
        "$mainUrl/" to "Ana Sayfa",
        "$mainUrl/populer-filmler/" to "Popüler Filmler",
        "$mainUrl/imdb-sirali-liste/" to "IMDb Top 250",
        "$mainUrl/category/guney-kore-dizileri-izle/" to "Güney Kore Dizileri",
        "$mainUrl/category/editor-secimi-filmleri-izle/" to "Editör Seçimi",
        "$mainUrl/category/gelecek-filmler-izle/" to "Gelecek Filmler",
        "$mainUrl/category/aile-filmleri-izle/" to "Aile",
        "$mainUrl/category/aksiyon-filmleri-izle/" to "Aksiyon",
        "$mainUrl/category/animasyon-filmleri-izle/" to "Animasyon",
        "$mainUrl/category/belgesel-filmleri/" to "Belgesel",
        "$mainUrl/category/bilim-kurgu-filmleri-izle/" to "Bilim Kurgu",
        "$mainUrl/category/biyografi-filmleri-izle/" to "Biyografi",
        "$mainUrl/category/dram-filmleri-izle/" to "Dram",
        "$mainUrl/category/fantastik-filmleri-izle/" to "Fantastik",
        "$mainUrl/category/gerilim-filmleri-izle/" to "Gerilim",
        "$mainUrl/category/gizem-filmleri-izle/" to "Gizem",
        "$mainUrl/category/hint-filmleri-izle/" to "Hint Filmleri",
        "$mainUrl/category/karisikfilm-izle/" to "Karışık",
        "$mainUrl/category/komedi-filmleri-izle/" to "Komedi",
        "$mainUrl/category/korku-filmleri-izle/" to "Korku",
        "$mainUrl/category/macera-filmleri-izle/" to "Macera",
        "$mainUrl/category/muzikal-filmleri-izle/" to "Müzikal",
        "$mainUrl/category/netflix-filmleri-izle/" to "Netflix",
        "$mainUrl/category/romantik-filmler-izle/" to "Romantik",
        "$mainUrl/category/savas-filmleri-izle/" to "Savaş",
        "$mainUrl/category/spor-filmleri-izle/" to "Spor",
        "$mainUrl/category/suc-filmleri-izle/" to "Suç",
        "$mainUrl/category/tarih-filmleri-izle/" to "Tarih",
        "$mainUrl/category/unutulmaz-filmler-izle/" to "Unutulmaz",
        "$mainUrl/category/western-filmleri-izle/" to "Western",
        "$mainUrl/category/yerli-film-izle/" to "Yerli Film",
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val url = if (page <= 1) request.data else "${request.data.trimEnd('/')}/page/$page/"
        val doc = app.get(url, headers = hdrs).document
        val series = request.data.contains("dizileri")
        val items = doc.select("div.movie_box").mapNotNull { it.toCard(series) }.distinctBy { it.url }
        return newHomePageResponse(request.name, items, hasNext = items.isNotEmpty())
    }

    private fun Element.toCard(series: Boolean): SearchResponse? {
        val a = selectFirst("a.image") ?: return null
        val href = fixUrlNull(a.attr("href")) ?: return null
        val title = selectFirst("span.title h2")?.text()?.trim()?.ifBlank { null }
            ?: a.attr("title").removeSuffix(" izle").trim()
        if (title.isBlank()) return null
        val im = a.selectFirst("img")
        val poster = fixUrlNull(im?.attr("data-src")?.ifBlank { null } ?: im?.attr("src"))
        return if (series) newTvSeriesSearchResponse(title, href, TvType.TvSeries) { this.posterUrl = poster }
        else newMovieSearchResponse(title, href, TvType.Movie) { this.posterUrl = poster }
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val q = URLEncoder.encode(query, "UTF-8")
        val doc = app.get("$mainUrl/arama/?s=$q", headers = hdrs).document
        return doc.select("div.movie_box").mapNotNull { it.toCard(false) }.distinctBy { it.url }
    }

    // ---------------- JSON yardımcıları (org.json) ----------------
    private fun JSONObject.str(k: String): String? =
        optString(k, "").takeIf { it.isNotBlank() && it != "null" }

    private fun JSONObject.intOrNull(k: String): Int? =
        if (has(k) && !isNull(k)) optInt(k) else null

    private fun JSONObject.dblOrNull(k: String): Double? =
        if (has(k) && !isNull(k)) optDouble(k) else null

    private fun JSONArray?.objs(): List<JSONObject> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

    private suspend fun tmdb(path: String): JSONObject? = try {
        val sep = if (path.contains("?")) "&" else "?"
        JSONObject(app.get("$tmdbApi/$path${sep}api_key=$tmdbKey&language=tr-TR").text)
    } catch (_: Exception) {
        null
    }

    private fun JSONObject?.toActors(): List<ActorData> =
        this?.optJSONArray("cast").objs()
            .filter { it.str("name") != null }
            .take(20)
            .map {
                ActorData(
                    Actor(it.str("name")!!, it.str("profile_path")?.let { p -> "$tmdbImg/w185$p" }),
                    roleString = it.str("character")
                )
            }

    private fun JSONObject?.youtubeTrailer(): String? =
        this?.optJSONObject("videos")?.optJSONArray("results").objs()
            .firstOrNull { it.str("site") == "YouTube" && it.str("type") == "Trailer" }
            ?.str("key")?.let { "https://www.youtube.com/watch?v=$it" }

    private fun JSONObject?.genreNames(): List<String> =
        this?.optJSONArray("genres").objs().mapNotNull { it.str("name") }

    private suspend fun tmdbSearch(type: String, q: String, year: Int?): Int? {
        val yp = when {
            year == null -> ""
            type == "movie" -> "&year=$year"
            else -> "&first_air_date_year=$year"
        }
        val enc = URLEncoder.encode(q, "UTF-8")
        val res = tmdb("search/$type?query=$enc$yp")?.optJSONArray("results").objs()
        if (res.isEmpty() && year != null) return tmdbSearch(type, q, null)
        return res.firstOrNull()?.intOrNull("id")
    }

    // ---------------- DETAY ----------------
    override suspend fun load(url: String): LoadResponse? {
        val doc = app.get(url, headers = hdrs).document
        val siteTitle = doc.selectFirst("h1.watch-film-name")?.text()?.trim() ?: return null
        val sitePoster = doc.selectFirst("meta[property=og:image]")?.attr("content")
        val sitePlot = doc.selectFirst("div.desc[itemprop=description]")?.text()?.trim()
        val year = doc.selectFirst("a[href*=/yapim/]")?.text()?.trim()?.toIntOrNull()
        val genreEls = doc.select(".watch-meta-genres a")
        val genres = genreEls.map { it.text().trim() }
        val isSeries = genreEls.any { it.attr("href").contains("dizileri") }
        val duration = doc.select("dl.s5-watch-meta > div")
            .firstOrNull { it.selectFirst("dt")?.text()?.contains("Süre") == true }
            ?.selectFirst("dd")?.text()?.filter { it.isDigit() }?.toIntOrNull()
        val imdb = doc.selectFirst("span.watch-imdb b")?.text()?.replace(",", ".")?.toDoubleOrNull()
        val siteTrailer = doc.selectFirst("meta[property=og:video]")?.attr("content")
        val siteCast = doc.select(".watch-cast-names span[title]").map {
            ActorData(Actor(it.attr("title"), it.selectFirst("img[data-src]")?.attr("data-src")))
        }
        val clean = cleanTitle(siteTitle)

        if (isSeries) {
            loadSeries(url, doc, siteTitle, clean, sitePoster, sitePlot, year, genres, imdb, siteCast)
                ?.let { return it }
        }

        // ---- FİLM (TMDB ile zenginleştirme) ----
        val id = tmdbSearch("movie", clean, year)
        val tm = id?.let { tmdb("movie/$it?append_to_response=credits,videos") }
        val tmdbCast = tm?.optJSONObject("credits").toActors()
        val tmdbGenres = tm.genreNames()
        val tmdbTrailer = tm.youtubeTrailer()
        val tmdbVote = tm?.dblOrNull("vote_average")?.takeIf { it > 0 }
        val tmdbRuntime = tm?.intOrNull("runtime")?.takeIf { it > 0 }

        return newMovieLoadResponse(siteTitle, url, TvType.Movie, url) {
            this.posterUrl = tm?.str("poster_path")?.let { "$tmdbImg/w500$it" } ?: sitePoster
            this.backgroundPosterUrl = tm?.str("backdrop_path")?.let { "$tmdbImg/w1280$it" }
            this.plot = tm?.str("overview") ?: sitePlot
            this.year = year ?: tm?.str("release_date")?.take(4)?.toIntOrNull()
            this.duration = tmdbRuntime ?: duration
            this.tags = if (tmdbGenres.isNotEmpty()) tmdbGenres else genres
            (tmdbVote ?: imdb)?.let { this.score = Score.from10(it) }
            this.actors = if (tmdbCast.isNotEmpty()) tmdbCast else siteCast
            (tmdbTrailer ?: siteTrailer)?.let { addTrailer(it) }
        }
    }

    // ---- DİZİ: bilgiler TMDB'den, sadece sitede bulunan bölümler ----
    private suspend fun loadSeries(
        url: String, doc: Document, siteTitle: String, clean: String, sitePoster: String?,
        sitePlot: String?, year: Int?, genres: List<String>, imdb: Double?, siteCast: List<ActorData>
    ): LoadResponse? {
        val siteEps = siteEpisodeLinks(doc)
        if (siteEps.isEmpty()) return null
        val id = tmdbSearch("tv", clean, year) ?: return null
        val tv = tmdb("tv/$id?append_to_response=credits,videos") ?: return null

        val episodes = mutableListOf<Episode>()
        for (s in tv.optJSONArray("seasons").objs()) {
            val sn = s.intOrNull("season_number") ?: continue
            if (sn <= 0) continue
            val season = tmdb("tv/$id/season/$sn") ?: continue
            for (e in season.optJSONArray("episodes").objs()) {
                val en = e.intOrNull("episode_number") ?: continue
                val link = siteEps[sn to en] ?: continue // sitede yoksa gösterme
                val epName = e.str("name")
                val epPoster = e.str("still_path")?.let { "$tmdbImg/w500$it" }
                val epPlot = e.str("overview")
                episodes.add(newEpisode(link) {
                    this.name = epName
                    this.season = sn
                    this.episode = en
                    this.posterUrl = epPoster
                    this.description = epPlot
                })
            }
        }
        if (episodes.isEmpty()) return null

        val tmdbCast = tv.optJSONObject("credits").toActors()
        val tmdbGenres = tv.genreNames()
        val tmdbVote = tv.dblOrNull("vote_average")?.takeIf { it > 0 }
        val trailer = tv.youtubeTrailer()

        return newTvSeriesLoadResponse(tv.str("name") ?: siteTitle, url, TvType.TvSeries, episodes) {
            this.posterUrl = tv.str("poster_path")?.let { "$tmdbImg/w500$it" } ?: sitePoster
            this.backgroundPosterUrl = tv.str("backdrop_path")?.let { "$tmdbImg/w1280$it" }
            this.plot = tv.str("overview") ?: sitePlot
            this.year = tv.str("first_air_date")?.take(4)?.toIntOrNull() ?: year
            this.tags = if (tmdbGenres.isNotEmpty()) tmdbGenres else genres
            (tmdbVote ?: imdb)?.let { this.score = Score.from10(it) }
            this.actors = if (tmdbCast.isNotEmpty()) tmdbCast else siteCast
            trailer?.let { addTrailer(it) }
        }
    }

    private fun siteEpisodeLinks(doc: Document): Map<Pair<Int, Int>, String> {
        val map = LinkedHashMap<Pair<Int, Int>, String>()
        val r1 = Regex("""(\d+)[-.\s]*sezon[-/.\s]*(\d+)[-.\s]*b[oö]l[uü]m""", RegexOption.IGNORE_CASE)
        val r2 = Regex("""sezon[-.\s]*(\d+)[-/.\s]*b[oö]l[uü]m[-.\s]*(\d+)""", RegexOption.IGNORE_CASE)
        doc.select("a[href]").forEach { a ->
            val href = fixUrl(a.attr("href"))
            if (!href.startsWith(mainUrl)) return@forEach
            val key = "$href ${a.text()}"
            val m = r1.find(key) ?: r2.find(key) ?: return@forEach
            val k = m.groupValues[1].toInt() to m.groupValues[2].toInt()
            if (!map.containsKey(k)) map[k] = href
        }
        return map
    }

    private fun cleanTitle(t: String) = t
        .replace(Regex("""\(\d{4}\)"""), "")
        .replace(Regex("""(?i)\s*\d+\.?\s*sezon.*"""), "")
        .replace(Regex("""(?i)\s+izle$"""), "")
        .trim()

    // ---------------- LİNKLER ----------------

    // HLS isteklerini tarayıcıdaki gibi player sayfası (iframe) yapar: Referer/Origin = player host
    private fun playerHeaders(host: String) = mapOf(
        "User-Agent" to ua,
        "Referer" to "$host/",
        "Origin" to host,
        "Accept" to "*/*"
    )

    private fun sineHeaders() = mapOf(
        "User-Agent" to ua,
        "Referer" to "$mainUrl/",
        "Origin" to mainUrl,
        "Accept" to "*/*"
    )

    /** Linki verilen header ile dener. Başarılıysa null, değilse "kod:ilk karakterler" döner. */
    private suspend fun probeM3u8(url: String, h: Map<String, String>): String? {
        return try {
            val r = app.get(url, headers = h)
            val t = r.text.trimStart('\uFEFF', ' ', '\n', '\r', '\t')
            if (r.code in 200..299 && t.startsWith("#EXTM3U")) null
            else "${r.code}:" + t.take(40).replace(Regex("\\s+"), " ")
        } catch (e: Exception) {
            "ERR:" + (e.message ?: e.javaClass.simpleName).take(40)
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val html = app.get(data, headers = hdrs).text
        val labels = Jsoup.parse(html).select("li.pgrup[data-fid]").associate {
            it.attr("data-fid") to it.text().replace(Regex("\\s+"), " ").trim()
        }
        val seenHash = HashSet<String>()
        var found = false

        for (m in Regex("""pdata\['prt_([^']+)'\]\s*=\s*'([^']+)'""").findAll(html)) {
            val key = m.groupValues[1]
            val iframe = decodePart(m.groupValues[2]) ?: continue
            val src = Regex("""src=["']([^"']+)["']""").find(iframe)?.groupValues?.get(1) ?: continue
            if (src.contains("youtube", true)) continue // fragman
            if (!src.contains("filmizle.in", true)) continue
            val label = labels[key] ?: key
            val hash = src.substringBefore("?").trimEnd('/').substringAfterLast("/")
            if (hash.isBlank()) continue
            // /video/<md5> ve /embed/<kod> iki biçim de olabilir; host küçük harfe çevrilir (Player.filmizle.in)
            val host = Regex("""https?://[^/]+""").find(src)?.value?.lowercase() ?: playerHost
            val srcFixed = host + src.substringAfter(Regex("""https?://[^/]+""").find(src)?.value ?: "")

            // Altyazılar (player JS'i packer ile sıkıştırılmış)
            if (seenHash.add(hash)) {
                try {
                    val page = app.get(srcFixed, referer = data).text
                    val js = getAndUnpack(page)
                    for (s in Regex("""\{"kind":"captions","file":"([^"]+)","label":"([^"]+)"""").findAll(js)) {
                        subtitleCallback.invoke(
                            newSubtitleFile(s.groupValues[2], s.groupValues[1].replace("\\/", "/"))
                        )
                    }
                } catch (_: Exception) {
                }
            }

            // Tarayıcıda embed içindeki istekler Referer olarak sine5 film sayfasıyla gidiyor
            val postReferers = listOf(data, "$mainUrl/", srcFixed)
            var ok = false
            var fallbackUrl: String? = null
            var fallbackDbg = ""

            for (ref in postReferers) {
                if (ok) break
                try {
                    val resp = app.post(
                        "$host/player/index.php?data=$hash&do=getVideo",
                        data = mapOf("hash" to hash, "r" to "$mainUrl/"),
                        referer = ref,
                        headers = mapOf(
                            "X-Requested-With" to "XMLHttpRequest",
                            "Origin" to host,
                            "User-Agent" to ua
                        )
                    ).text
                    val json = JSONObject(resp)
                    val secured = json.optString("securedLink", "").replace("\\/", "/")
                    val source = json.optString("videoSource", "").replace("\\/", "/")
                    // Tarayıcı master.txt (videoSource) kullanıyor; securedLink yedek
                    val urls = listOf(source, secured).filter { it.isNotBlank() }.distinct()

                    for ((i, u) in urls.withIndex()) {
                        val tag = if (i == 0) label else "$label (yedek)"
                        // Hangi header seti gerçekten m3u8 döndürüyor? Önce player host, sonra sine5
                        var good: Map<String, String>? = null
                        var dbg = ""
                        for (h in listOf(playerHeaders(host), sineHeaders())) {
                            val err = probeM3u8(u, h)
                            if (err == null) {
                                good = h
                                break
                            } else {
                                dbg = err
                            }
                        }
                        if (good != null) {
                            callback.invoke(
                                newExtractorLink(name, "$name $tag", u, ExtractorLinkType.M3U8) {
                                    this.referer = good.getValue("Referer")
                                    this.quality = Qualities.Unknown.value
                                    this.headers = good
                                }
                            )
                            found = true
                            ok = true
                        } else if (fallbackUrl == null) {
                            fallbackUrl = u
                            fallbackDbg = dbg
                        }
                    }
                } catch (_: Exception) {
                }
            }

            // Hiçbiri doğrulanamadıysa yine de player header'ı ile ekle, hata kodunu adında göster
            if (!ok && fallbackUrl != null) {
                val h = playerHeaders(host)
                callback.invoke(
                    newExtractorLink(
                        name, "$name $label [DEBUG $fallbackDbg]", fallbackUrl, ExtractorLinkType.M3U8
                    ) {
                        this.referer = h.getValue("Referer")
                        this.quality = Qualities.Unknown.value
                        this.headers = h
                    }
                )
                found = true
            }
        }
        return found
    }

    // sitedeki pdata: "<iframe " öneki (PGlmcmFtZSB) JS'te rvali() ile eklenir
    private fun decodePart(v: String): String? {
        val full = if (v.startsWith("PGltZyB3aWR0aD0iMTAwJSIgaGVpZ2")) v else "PGlmcmFtZSB$v"
        val padded = full.padEnd((full.length + 3) / 4 * 4, '=')
        return try {
            String(Base64.decode(padded, Base64.DEFAULT))
        } catch (_: Exception) {
            null
        }
    }
}
