package com.bymesut1.hdfilmcehennemi2

import com.bymesut1.common.DomainAyar

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.LoadResponse.Companion.addTrailer
import com.lagradost.cloudstream3.utils.*
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

class HDFilmCehennemi2 : MainAPI() {
    override var mainUrl = DomainAyar.url("HDFilmCehennemi2", "https://www.hdfilmcehennemi2.biz")
    override var name = "HDFilmCehennemi2"
    override var lang = "tr"
    override val hasMainPage = true
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    // ------------------------------------------------------------------ TMDB
    private val tmdbKey = "000316508321ce461cf81e7c6815eec7"
    private val tmdbApi = "https://api.themoviedb.org/3"
    private val tmdbImg = "https://image.tmdb.org/t/p"

    private val ua =
        "Mozilla/5.0 (Linux; Android 13; 21081111RG Build/TP1A.220624.014; wv) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Version/4.0 Chrome/158.0.8127.92 Mobile Safari/537.36"
    private val baseHeaders = mapOf(
        "User-Agent" to ua,
        "Accept-Language" to "tr-TR,tr;q=0.9,en;q=0.8"
    )

    // ------------------------------------------------------------- KATEGORİLER
    override val mainPage = mainPageOf(
        "$mainUrl/" to "Yeni Eklenenler",
        "$mainUrl/filmler/" to "Filmler",
        "$mainUrl/dizi-izle/" to "Diziler",
        "$mainUrl/seri-filmler/" to "Seri Filmler",
        "$mainUrl/imdb-puani/" to "IMDb 250",
        "$mainUrl/kategori/en-iyi-filmler/" to "En İyi Filmler",
        "$mainUrl/kategori/tavsiye-filmleri-izle/" to "Tavsiye Filmler",
        "$mainUrl/en-cok-izlenen-filmler/" to "En Çok İzlenenler",
        "$mainUrl/en-cok-yorumlananlar" to "En Çok Yorumlananlar",
        "$mainUrl/en-cok-begenilenler" to "En Çok Beğenilenler",
        "$mainUrl/tur/aile-filmleri/" to "Aile Filmleri",
        "$mainUrl/tur/aksiyon-filmleri-izle/" to "Aksiyon Filmleri",
        "$mainUrl/tur/animasyon-film-izle/" to "Animasyon Filmleri",
        "$mainUrl/tur/belgesel-filmleri/" to "Belgesel",
        "$mainUrl/tur/bilim-kurgu-filmleri-izle/" to "Bilim Kurgu Filmleri",
        "$mainUrl/tur/biyografi-filmleri/" to "Biyografi Filmleri",
        "$mainUrl/tur/dram-filmleri/" to "Dram Filmleri",
        "$mainUrl/tur/fantastik-filmleri/" to "Fantastik Filmleri",
        "$mainUrl/tur/gerilim-filmleri/" to "Gerilim Filmleri",
        "$mainUrl/tur/gizem-filmleri/" to "Gizem Filmleri",
        "$mainUrl/tur/komedi-filmleri/" to "Komedi Filmleri",
        "$mainUrl/tur/korku-filmleri/" to "Korku Filmleri",
        "$mainUrl/tur/macera-filmleri/" to "Macera Filmleri",
        "$mainUrl/tur/muzik-filmleri/" to "Müzik Filmleri",
        "$mainUrl/tur/romantik-filmler/" to "Romantik Filmleri",
        "$mainUrl/tur/savas-filmleri/" to "Savaş Filmleri",
        "$mainUrl/tur/spor-filmleri/" to "Spor Filmleri",
        "$mainUrl/tur/suc-filmleri/" to "Suç Filmleri",
        "$mainUrl/tur/tarih-filmleri/" to "Tarih Filmleri",
        "$mainUrl/tur/western-filmleri/" to "Western Filmleri",
        "$mainUrl/yil/2026/" to "2026 Filmleri",
        "$mainUrl/yil/2025/" to "2025 Filmleri",
        "$mainUrl/yil/2024/" to "2024 Filmleri",
        "$mainUrl/yil/2023/" to "2023 Filmleri",
        "$mainUrl/yil/2022/" to "2022 Filmleri",
        "$mainUrl/yil/2021/" to "2021 Filmleri",
        "$mainUrl/yil/2020/" to "2020 Filmleri"
    )

    // ---------------------------------------------------- KATALOG (liste sayfaları)
    private class GridCfg(
        val url: String,
        val offset: Int,
        val params: JSONObject,
        val sort: String?,
        val contentType: String?
    )

    /** Sayfadaki loadMoreGrid({...}) ayarını okur ("Daha fazla yükle" için). */
    private fun gridConfig(html: String): GridCfg? {
        val m = Regex("loadMoreGrid\\(\\{(.*?)\\}\\)", RegexOption.DOT_MATCHES_ALL).find(html)
            ?: return null
        val body = m.groupValues[1]
        val url = Regex("url:\\s*'([^']+)'").find(body)?.groupValues?.get(1)
            ?.replace("\\/", "/") ?: return null
        val offset = Regex("offset:\\s*(\\d+)").find(body)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val params = JSONObject()
        val pBlock = Regex("params:\\s*\\{([^}]*)\\}").find(body)?.groupValues?.get(1)
        if (pBlock != null) {
            val pairRe = Regex("(\\w+):\\s*(?:'([^']*)'|(true|false)|(\\d+))")
            for (p in pairRe.findAll(pBlock)) {
                val key = p.groupValues[1]
                when {
                    p.groupValues[2].isNotEmpty() -> params.put(key, p.groupValues[2])
                    p.groupValues[3].isNotEmpty() -> params.put(key, p.groupValues[3] == "true")
                    p.groupValues[4].isNotEmpty() -> params.put(key, p.groupValues[4].toInt())
                }
            }
        }
        val sort = Regex("sort:\\s*'([^']*)'").find(body)?.groupValues?.get(1)
        val ctype = Regex("contentType:\\s*'([^']*)'").find(body)?.groupValues?.get(1)
        return GridCfg(url, offset, params, sort, ctype)
    }

    private fun parseCards(doc: Document): List<SearchResponse> =
        doc.select("a[href]:has(article)")
            .mapNotNull { it.toCard() }
            .distinctBy { it.url }

    private fun Element.toCard(): SearchResponse? {
        val href = fixUrl(attr("href"))
        if (!href.startsWith(mainUrl)) return null
        val h3 = selectFirst("h3") ?: return null
        val title = h3.attr("title").ifBlank { h3.text() }.trim()
        if (title.isBlank()) return null
        val poster = fixUrlNull(selectFirst("img")?.attr("src"))
        return if ("/dizi/" in href) {
            newTvSeriesSearchResponse(title, href, TvType.TvSeries) { this.posterUrl = poster }
        } else {
            newMovieSearchResponse(title, href, TvType.Movie) { this.posterUrl = poster }
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val first = app.get(request.data, headers = baseHeaders)
        val doc = first.document
        val cfg = gridConfig(first.text)

        if (page <= 1) {
            return newHomePageResponse(request.name, parseCards(doc), cfg != null)
        }
        if (cfg == null) return newHomePageResponse(request.name, emptyList(), false)

        val csrf = doc.selectFirst("meta[name=csrf-token]")?.attr("content").orEmpty()
        val jar = HashMap<String, String>()
        jar.putAll(first.cookies)

        var offset = cfg.offset
        var html = ""
        var hasMore = true
        var step = 1
        while (step < page && hasMore && step <= 25) {
            val payload = JSONObject()
            payload.put("offset", offset)
            val keys = cfg.params.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                payload.put(k, cfg.params.get(k))
            }
            if (cfg.sort != null) payload.put("sort", cfg.sort)
            if (cfg.contentType != null) payload.put("content_type", cfg.contentType)

            val res = app.post(
                cfg.url,
                headers = baseHeaders + mapOf(
                    "X-CSRF-TOKEN" to csrf,
                    "X-Requested-With" to "XMLHttpRequest",
                    "Accept" to "application/json",
                    "Origin" to mainUrl
                ),
                referer = request.data,
                cookies = jar,
                requestBody = payload.toString()
                    .toRequestBody("application/json".toMediaTypeOrNull())
            )
            jar.putAll(res.cookies)
            val json = JSONObject(res.text)
            html = json.optString("html")
            offset = json.optInt("nextOffset", offset + cfg.offset)
            hasMore = json.optBoolean("hasMore", false)
            step++
        }
        val items = parseCards(Jsoup.parse(html, mainUrl))
        return newHomePageResponse(request.name, items, hasMore)
    }

    // ------------------------------------------------------------------- ARAMA
    override suspend fun search(query: String): List<SearchResponse> {
        val text = app.get(
            "$mainUrl/api/search?q=${java.net.URLEncoder.encode(query, "UTF-8")}",
            headers = baseHeaders + mapOf("Accept" to "application/json"),
            referer = "$mainUrl/"
        ).text
        val data = JSONObject(text).optJSONArray("data") ?: return emptyList()
        val out = ArrayList<SearchResponse>()
        for (i in 0 until data.length()) {
            val o = data.optJSONObject(i) ?: continue
            val slug = o.optString("slug").trim('/')
            val title = o.optString("title")
            if (slug.isBlank() || title.isBlank()) continue
            val url = "$mainUrl/$slug/"
            val poster = fixUrlNull(o.optString("posterUrl").ifBlank { null })
            val isMovie = o.optString("contentableType").lowercase().contains("movie")
            out.add(
                if (isMovie && "dizi/" !in slug) {
                    newMovieSearchResponse(title, url, TvType.Movie) { this.posterUrl = poster }
                } else {
                    newTvSeriesSearchResponse(title, url, TvType.TvSeries) { this.posterUrl = poster }
                }
            )
        }
        return out
    }

    // ---------------------------------------------------------------------- LOAD
    override suspend fun load(url: String): LoadResponse? {
        val pageUrl = if ("/dizi/" in url && "/sezon-" in url) url.substringBefore("/sezon-") else url
        val res = app.get(pageUrl, headers = baseHeaders)
        return if ("/dizi/" in pageUrl) loadSeries(pageUrl, res.document, res.text)
        else loadMovie(pageUrl, res.document, res.text)
    }

    private fun cleanTitle(t: String) = t.trim().replace(Regex("\\s+izle$", RegexOption.IGNORE_CASE), "")

    private fun jsonLd(doc: Document): JSONObject? {
        for (s in doc.select("script[type=application/ld+json]")) {
            try {
                val o = JSONObject(s.data().trim())
                if (o.has("name")) return o
            } catch (_: Throwable) {
            }
        }
        return null
    }

    private fun isoMinutes(d: String?): Int? {
        if (d.isNullOrBlank()) return null
        val m = Regex("PT(?:(\\d+)H)?(?:(\\d+)M)?").find(d) ?: return null
        val h = m.groupValues[1].toIntOrNull() ?: 0
        val mi = m.groupValues[2].toIntOrNull() ?: 0
        return (h * 60 + mi).takeIf { it > 0 }
    }

    // ------------------------------------------------------------------- FİLM
    private suspend fun loadMovie(url: String, doc: Document, raw: String): LoadResponse? {
        val ld = jsonLd(doc)
        val title = cleanTitle(doc.selectFirst("h1")?.text() ?: return null)
        val poster = fixUrlNull(
            ld?.optString("image")?.ifBlank { null }
                ?: doc.selectFirst(".hdf-detail-poster img")?.attr("src")
        )
        val backdrop = fixUrlNull(doc.selectFirst("img[src*=/uploads/backdrops/]")?.attr("src"))
        val plot = ld?.optString("description")?.ifBlank { null }
        val year = doc.selectFirst("a[href*=/yil/]")?.text()?.trim()?.toIntOrNull()
            ?: ld?.optString("dateCreated")?.take(4)?.toIntOrNull()
        val minutes = isoMinutes(ld?.optString("duration"))

        val tags = ArrayList<String>()
        val genres = ld?.optJSONArray("genre")
        if (genres != null) for (i in 0 until genres.length()) tags.add(genres.optString(i))

        val imdbText = doc.selectFirst("a[href*=imdb.com/title]")?.text()
        val imdb = imdbText?.let { Regex("([0-9]+(?:\\.[0-9]+)?)\\s*/\\s*10").find(it)?.groupValues?.get(1) }

        // Oyuncular: isim + görsel + rol (siteden)
        val actors = ArrayList<ActorData>()
        val actorBlock = doc.select("h3").firstOrNull { it.text().trim() == "Oyuncular" }?.parent()
        actorBlock?.select("div.flex-none")?.forEach { d ->
            val an = d.selectFirst("h4")?.text()?.trim().orEmpty()
            if (an.isNotBlank()) {
                val img = fixUrlNull(d.selectFirst("img")?.attr("src"))
                val role = d.selectFirst("p")?.text()?.trim()?.ifBlank { null }
                actors.add(ActorData(Actor(an, img), roleString = role))
            }
        }

        val yt = Regex("youtube\\.com/embed/([\\w-]{6,})").find(raw)?.groupValues?.get(1)

        return newMovieLoadResponse(title, url, TvType.Movie, url) {
            this.posterUrl = poster
            this.backgroundPosterUrl = backdrop
            this.plot = plot
            this.year = year
            this.duration = minutes
            this.tags = tags
            this.score = Score.from10(imdb)
            this.actors = actors
            if (yt != null) addTrailer("https://www.youtube.com/watch?v=$yt")
        }
    }

    // ------------------------------------------------------------------- DİZİ
    private class SiteEp(val season: Int, val episode: Int, val url: String, val name: String)

    private suspend fun tmdb(path: String, query: String = ""): JSONObject? {
        return try {
            val extra = if (query.isBlank()) "" else "&$query"
            JSONObject(app.get("$tmdbApi$path?api_key=$tmdbKey$extra").text)
        } catch (_: Throwable) {
            null
        }
    }

    private suspend fun findTmdbTvId(imdbId: String?, title: String, year: Int?): Int? {
        if (!imdbId.isNullOrBlank()) {
            val f = tmdb("/find/$imdbId", "external_source=imdb_id&language=tr-TR")
            val id = f?.optJSONArray("tv_results")?.optJSONObject(0)?.optInt("id", 0) ?: 0
            if (id > 0) return id
        }
        val q = java.net.URLEncoder.encode(title, "UTF-8")
        val yq = if (year != null) "&first_air_date_year=$year" else ""
        val s = tmdb("/search/tv", "query=$q&language=tr-TR$yq")
        val id = s?.optJSONArray("results")?.optJSONObject(0)?.optInt("id", 0) ?: 0
        return if (id > 0) id else null
    }

    private suspend fun loadSeries(url: String, doc: Document, raw: String): LoadResponse? {
        val ld = jsonLd(doc)
        val siteTitle = cleanTitle(doc.selectFirst("h1")?.text() ?: return null)
        val siteYear = doc.selectFirst("a[href*=/yil/]")?.text()?.trim()?.toIntOrNull()
        val imdbId = Regex("imdb\\.com/title/(tt\\d+)").find(raw)?.groupValues?.get(1)
        val sitePoster = fixUrlNull(
            ld?.optString("image")?.ifBlank { null }
                ?: doc.selectFirst(".hdf-detail-poster img")?.attr("src")
        )
        val sitePlot = ld?.optString("description")?.ifBlank { null }

        // Sitedeki bölümler (sadece bunlar listelenecek)
        val epRe = Regex("/sezon-(\\d+)/bolum-(\\d+)")
        val seen = HashMap<String, SiteEp>()
        for (a in doc.select("a[href*=/sezon-]")) {
            val href = fixUrl(a.attr("href"))
            val m = epRe.find(href) ?: continue
            val s = m.groupValues[1].toInt()
            val e = m.groupValues[2].toInt()
            val key = "$s-$e"
            val nm = a.text().trim()
            val old = seen[key]
            if (old == null || (old.name.isBlank() && nm.isNotBlank())) {
                seen[key] = SiteEp(s, e, href, nm)
            }
        }
        val siteEps = seen.values.sortedWith(compareBy({ it.season }, { it.episode }))

        // TMDB
        val tmdbId = findTmdbTvId(imdbId, siteTitle, siteYear)
        var tName: String? = null
        var tPlot: String? = null
        var tPoster: String? = null
        var tBackdrop: String? = null
        var tYear: Int? = null
        var tScore: String? = null
        val tTags = ArrayList<String>()
        val tActors = ArrayList<ActorData>()
        var tTrailer: String? = null
        val seasonMap = HashMap<Int, JSONObject>()

        if (tmdbId != null) {
            val d = tmdb(
                "/tv/$tmdbId",
                "language=tr-TR&append_to_response=credits,videos&include_video_language=tr,en,null"
            )
            if (d != null) {
                tName = d.optString("name").ifBlank { null }
                tPlot = d.optString("overview").ifBlank { null }
                if (tPlot == null) {
                    tPlot = tmdb("/tv/$tmdbId", "language=en-US")?.optString("overview")?.ifBlank { null }
                }
                d.optString("poster_path").takeIf { it.isNotBlank() && it != "null" }
                    ?.let { tPoster = "$tmdbImg/w500$it" }
                d.optString("backdrop_path").takeIf { it.isNotBlank() && it != "null" }
                    ?.let { tBackdrop = "$tmdbImg/original$it" }
                tYear = d.optString("first_air_date").take(4).toIntOrNull()
                val va = d.optDouble("vote_average", 0.0)
                if (va > 0) tScore = va.toString()
                val g = d.optJSONArray("genres")
                if (g != null) for (i in 0 until g.length()) {
                    g.optJSONObject(i)?.optString("name")?.takeIf { it.isNotBlank() }?.let { tTags.add(it) }
                }
                val cast = d.optJSONObject("credits")?.optJSONArray("cast")
                if (cast != null) {
                    for (i in 0 until minOf(cast.length(), 25)) {
                        val c = cast.optJSONObject(i) ?: continue
                        val an = c.optString("name")
                        if (an.isBlank()) continue
                        val pp = c.optString("profile_path")
                        val img = if (pp.isNotBlank() && pp != "null") "$tmdbImg/w185$pp" else null
                        val role = c.optString("character").ifBlank { null }
                        tActors.add(ActorData(Actor(an, img), roleString = role))
                    }
                }
                val vids = d.optJSONObject("videos")?.optJSONArray("results")
                if (vids != null) {
                    for (i in 0 until vids.length()) {
                        val v = vids.optJSONObject(i) ?: continue
                        if (v.optString("site") == "YouTube" && v.optString("type") == "Trailer") {
                            tTrailer = "https://www.youtube.com/watch?v=" + v.optString("key")
                            break
                        }
                    }
                }
            }
            // Sezon bilgileri (sadece sitede olan sezonlar) — paralel
            val seasonNums = siteEps.map { it.season }.distinct()
            val results = seasonNums.amap { n -> n to tmdb("/tv/$tmdbId/season/$n", "language=tr-TR") }
            for (r in results) {
                val j = r.second
                if (j != null) seasonMap[r.first] = j
            }
        }

        // Bölüm listesi: sadece sitedekiler, bilgiler TMDB'den
        val episodes = ArrayList<Episode>()
        for (se in siteEps) {
            var epName: String? = null
            var epPlot: String? = null
            var epStill: String? = null
            val arr = seasonMap[se.season]?.optJSONArray("episodes")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    if (o.optInt("episode_number", -1) == se.episode) {
                        epName = o.optString("name").ifBlank { null }
                        epPlot = o.optString("overview").ifBlank { null }
                        val sp = o.optString("still_path")
                        if (sp.isNotBlank() && sp != "null") epStill = "$tmdbImg/w300$sp"
                        break
                    }
                }
            }
            val finalName = epName ?: se.name.ifBlank { "${se.episode}. Bölüm" }
            episodes.add(newEpisode(se.url) {
                this.name = finalName
                this.season = se.season
                this.episode = se.episode
                this.posterUrl = epStill
                this.description = epPlot
            })
        }

        val title = tName ?: siteTitle
        val poster = tPoster ?: sitePoster
        val plot = tPlot ?: sitePlot
        val year = tYear ?: siteYear

        return newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodes) {
            this.posterUrl = poster
            this.backgroundPosterUrl = tBackdrop
            this.plot = plot
            this.year = year
            this.tags = tTags
            this.score = Score.from10(tScore)
            this.actors = tActors
            if (tTrailer != null) addTrailer(tTrailer)
        }
    }

    // ------------------------------------------------------------ VİDEO KAYNAKLARI
    private fun langLabel(code: String): String = when (code) {
        "dual" -> "Dublaj & Altyazı"
        "tr" -> "Türkçe Dublaj"
        "en" -> "Türkçe Altyazı"
        else -> code.uppercase()
    }

    private class Src(val src: String, val label: String)

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val text = app.get(data, headers = baseHeaders, referer = "$mainUrl/").text
        val m = Regex(
            "videoPlayerData\\(JSON\\.parse\\('(.*?)'\\),",
            RegexOption.DOT_MATCHES_ALL
        ).find(text) ?: return false

        val s = m.groupValues[1]
            .replace("\\u0022", "\"")
            .replace("\\/", "/")
            .replace("\\\\", "\\")
        val obj = try {
            JSONObject(s)
        } catch (_: Throwable) {
            return false
        }

        // Önce tüm kaynak adreslerini topla
        val sources = ArrayList<Src>()
        val done = HashSet<String>()
        val langs = obj.keys()
        while (langs.hasNext()) {
            val code = langs.next()
            val arr = obj.optJSONArray(code) ?: continue
            for (i in 0 until arr.length()) {
                val v = arr.optJSONObject(i) ?: continue
                val link = v.optString("link")
                val tpl = v.optString("template")
                if (link.isBlank() || tpl.isBlank()) continue
                val html = try {
                    String(android.util.Base64.decode(tpl, android.util.Base64.DEFAULT), Charsets.UTF_8)
                } catch (_: Throwable) {
                    continue
                }
                var src = Regex("data-src=\"([^\"]+)\"").find(html)?.groupValues?.get(1) ?: continue
                src = src.replace("{url}", link)
                if (src.startsWith("//")) src = "https:$src"
                if (!done.add("$code|$src")) continue

                val note = v.optString("note").let { if (it == "null") "" else it }
                val label = langLabel(code) + (if (note.isNotBlank()) " $note" else "")
                sources.add(Src(src, label))
            }
        }
        if (sources.isEmpty()) return false

        // Hepsini AYNI ANDA çöz (hızlı açılış)
        sources.amap { s2 ->
            try {
                when {
                    "vidload" in s2.src -> vidload(s2.src, s2.label, subtitleCallback, callback)
                    "vidmoly" in s2.src -> vidmoly(s2.src, s2.label, callback)
                    else -> loadExtractor(s2.src, "$mainUrl/", subtitleCallback, callback)
                }
            } catch (_: Throwable) {
            }
        }
        return true
    }

    /**
     * VIP = vidload.top (JWPlayer, açık HLS + altyazılar).
     * Sadece MASTER playlist verilir: ses grubu + otomatik kalite içinde kalır.
     * (Önceden kalitelere bölünüyordu, bu yüzden 1080p/480p linklerinde ses yoktu.)
     */
    private suspend fun vidload(
        embedUrl: String,
        label: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val res = app.get(embedUrl, headers = mapOf("User-Agent" to ua), referer = "$mainUrl/")
        val t = res.text
            .replace("\\\\\\/", "/")
            .replace("\\\\u0026", "&")
            .replace("\\u0022", "\"")
            .replace("\\u0026", "&")
            .replace("\\/", "/")

        val m3u8 = Regex("\"file\":\"(https?://[^\"]+\\.m3u8[^\"]*)\"").find(t)?.groupValues?.get(1)
            ?: return

        // Tarayıcıdaki istekle aynı başlıklar (Referer/Origin vidload.top, UA Android WebView)
        val streamHeaders = mapOf(
            "User-Agent" to ua,
            "Origin" to "https://vidload.top",
            "Referer" to "https://vidload.top/",
            "Accept" to "*/*"
        )

        // Doğrulama/indirme yok: master doğrudan oynatıcıya gider (hızlı başlar)
        callback(
            newExtractorLink("VIP", "$label VIP", m3u8, ExtractorLinkType.M3U8) {
                this.referer = "https://vidload.top/"
                this.quality = Qualities.Unknown.value
                this.headers = streamHeaders
            }
        )

        // Altyazılar (Türkçe / İngilizce) — Referer + Origin başlıklarıyla
        val trackRe = Regex("\"file\":\"(https?://[^\"]+\\.vtt[^\"]*)\",\"kind\":\"captions\",\"label\":\"([^\"]*)\"")
        for (tr in trackRe.findAll(t)) {
            subtitleCallback(
                newSubtitleFile(tr.groupValues[2], tr.groupValues[1]) {
                    this.headers = streamHeaders
                }
            )
        }
    }

    /** Moly = vidmoly (JWPlayer, sources:[{file:'...m3u8'}]) — master doğrudan verilir. */
    private suspend fun vidmoly(embedUrl: String, label: String, callback: (ExtractorLink) -> Unit) {
        val res = app.get(embedUrl, headers = mapOf("User-Agent" to ua), referer = "$mainUrl/")
        val fileRe = Regex("""file\s*:\s*["']([^"']+\.m3u8[^"']*)["']""")
        var m3u8 = fileRe.find(res.text)?.groupValues?.get(1)
        if (m3u8 == null && res.text.contains("eval(function(p,a,c,k,e,d)")) {
            m3u8 = fileRe.find(getAndUnpack(res.text))?.groupValues?.get(1)
        }
        if (m3u8 == null) return
        m3u8 = m3u8.replace("\\/", "/").replace("&amp;", "&")

        val base = Regex("^(https?://[^/]+)").find(res.url)?.value
            ?: Regex("^(https?://[^/]+)").find(embedUrl)?.value ?: mainUrl

        callback(
            newExtractorLink("Moly", "$label Moly", m3u8, ExtractorLinkType.M3U8) {
                this.referer = "$base/"
                this.quality = Qualities.Unknown.value
                this.headers = mapOf("Origin" to base)
            }
        )
    }
}
